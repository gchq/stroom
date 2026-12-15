/*
 * Copyright 2016-2025 Crown Copyright
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package stroom.pipeline.stepping.read;

import stroom.pipeline.shared.SharedElementData;
import stroom.pipeline.shared.stepping.PipelineStepRequest;
import stroom.pipeline.shared.stepping.SharedStepData;
import stroom.pipeline.shared.stepping.StepLocation;
import stroom.pipeline.shared.stepping.StepType;
import stroom.pipeline.stepping.capture.StreamSweep;
import stroom.pipeline.stepping.fingerprint.ElementFingerprints;
import stroom.pipeline.stepping.session.SteppingSession;
import stroom.pipeline.stepping.store.StorePin;
import stroom.util.shared.ElementId;
import stroom.util.shared.Indicators;

import jakarta.inject.Inject;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * Resolves a step against a whole {@link SteppingSession} - the entry point the service uses.
 * <p>
 * Everything asynchronous about stepping lives here. {@link StoreStepResolver} answers from one stream's
 * captured data and nothing else; this class decides <b>which</b> stream to ask, <b>waits</b> when the
 * answer has not been captured yet, and <b>crosses</b> into neighbouring streams when a step runs off the
 * end of one. Streams are swept on demand, never all up front.
 * <p>
 * The subtle part is telling "not captured yet" apart from "no such record". Both look like an empty result
 * from the store, and they are distinguished by whether the sweep is fully captured:
 * <ul>
 *   <li><b>Still capturing</b> - wait for progress and re-scan. Concluding "no match" here would step over
 *       records that are merely late, and they would never be reachable again.</li>
 *   <li><b>Fully captured</b> - the range is final, so empty really does mean the end of the stream: cross
 *       into the neighbour (except REFRESH, which is exact and never crosses).</li>
 * </ul>
 * The version is read <b>before</b> scanning and re-checked after, so a record landing mid-scan is never
 * mistaken for the end of a stream.
 */
public class SessionStepResolver {

    private final StoreStepResolver storeStepResolver;

    @Inject
    public SessionStepResolver(final StoreStepResolver storeStepResolver) {
        this.storeStepResolver = storeStepResolver;
    }

    /**
     * Resolve a step across a whole {@link SteppingSession}, waiting for records to be captured and
     * lazily sweeping neighbouring streams as navigation crosses stream boundaries. Streams are swept on
     * demand (never all up front): FORWARD/FIRST that exhaust a completed stream continue into the next
     * stream; BACKWARD/LAST into the previous. LAST waits for the target stream to finish so it can find
     * the true last record. REFRESH is exact and never crosses.
     *
     * @param fingerprints the configuration to serve this step under; an edit changes these, which starts a
     *                     new sweep while leaving the pre-edit one cached for a revert.
     * @param timeoutMs    how long to wait for the requested record before returning an "incomplete" result
     *                     (the client then polls again).
     */
    public SessionStepResult resolve(final SteppingSession session,
                                     final PipelineStepRequest request,
                                     final ElementFingerprints fingerprints,
                                     final long timeoutMs) {
        // Saturate rather than overflow: callers legitimately pass Long.MAX_VALUE to mean "wait as long as it
        // takes", and a wrapped deadline lands in the past, which would abandon every step immediately.
        final long now = System.currentTimeMillis();
        final long deadline = timeoutMs >= Long.MAX_VALUE - now
                ? Long.MAX_VALUE
                : now + timeoutMs;
        final StepType stepType = request.getStepType();
        final boolean forward = stepType == StepType.FIRST || stepType == StepType.FORWARD;
        final StepLocation ref = request.getStepLocation();

        final OptionalLong initial = initialStream(session, stepType, ref);
        if (initial.isEmpty()) {
            return SessionStepResult.notFound();
        }
        long currentStream = initial.getAsLong();
        // A FORWARD/BACKWARD whose reference is not in the stream it starts from - none at all, or one outside
        // the session - is a FIRST/LAST of that stream, just as a step that crosses into the next stream is.
        // Resolving it as one is what makes a BACKWARD wait for the stream to finish before taking its last
        // record, rather than landing on the last record captured so far.
        final boolean anchored = ref != null && ref.getMetaId() == currentStream;
        boolean fromStreamEdge = (stepType == StepType.FORWARD || stepType == StepType.BACKWARD) && !anchored;
        boolean firstPass = true;
        StreamSweep lastSweep = null;

        while (true) {
            // The first pass always runs - planning is what LAUNCHES the producer, so a caller with a
            // zero/absent timeout must still make progress (and often resolves outright from the store);
            // without this exemption such a caller polls forever and nothing is ever launched.
            if (!firstPass && System.currentTimeMillis() >= deadline) {
                // Report how far the sweep got, so the UI's progress indicator keeps advancing rather than
                // blanking out when a step's budget expires mid-sweep.
                return SessionStepResult.incomplete(
                        lastSweep == null ? null : lastSweep.getLastCapturedLocation());
            }
            firstPass = false;

            // On the first stream use the requested step; after crossing a boundary (or with no reference in
            // the first stream), take the first (forward) or last (backward) record of the stream, preserving
            // any filters. The launcher plans this per-stream step too: the original one's reference is not in
            // this stream, so it names no record here.
            final PipelineStepRequest streamRequest = fromStreamEdge
                    ? request.copy()
                            .stepType(forward ? StepType.FIRST : StepType.LAST)
                            .stepLocation(null)
                            .build()
                    : request;

            final StreamSweep sweep = session.sweepFor(currentStream, streamRequest, fingerprints);
            lastSweep = sweep;
            final long version = sweep.getVersion();

            // LAST needs the stream fully captured to know the true last record.
            if (streamRequest.getStepType() == StepType.LAST && !sweep.hasEnded()) {
                final long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0 || !sweep.awaitEnd(remaining)) {
                    return SessionStepResult.incomplete(sweep.getLastCapturedLocation());
                }
                continue;
            }

            // Navigate within THIS sweep's captured range, not the store's: a reprocess writes into a store
            // that already holds the reused upstream at the full range, so gating on the store would let a
            // step reach a record before the reprocess has written its changed element. For a full sweep the
            // two coincide.
            // Claim the versions this scan reads for as long as it reads them. A scan is many store calls -
            // a record's elements, and for a filtered step many records - and a producer writing new
            // fingerprints concurrently could otherwise retire one of them part way through, which reads
            // back as "never captured" rather than as an error.
            final Optional<StoreStepResolver.ResolvedStep> resolved;
            try (final StorePin pin = sweep.getStore().pin(fingerprints.getCumulativeFingerprints())) {
                resolved = storeStepResolver.resolve(
                        sweep.getStore(), currentStream, fingerprints, streamRequest,
                        StoreStepResolver.CapturedRange.of(sweep.coverage()));
            }
            if (resolved.isPresent()) {
                final StepLocation found = resolved.get().foundLocation();
                return SessionStepResult.resolved(
                        found,
                        // Indicators raised during pipeline startup belong to the stream, so they are folded
                        // into whichever record the step lands on - exactly as the live path does.
                        mergeStartProcessIndicators(resolved.get().stepData(), sweep.getStartProcessIndicators()),
                        sweep.isSegmented(found.getPartIndex()));
            }

            if (sweep.getError() != null) {
                final String message = sweep.getError().getMessage();
                return SessionStepResult.error(
                        message != null ? message : "Stepping capture error",
                        startProcessStepData(sweep.getStartProcessIndicators()));
            }

            if (sweep.isWaitHandle() && sweep.hasEnded()) {
                // We were waiting on a capture launched under a different configuration and it has now
                // finished. Its records are in the store, so the next pass plans this step against them.
                // Concluding "nothing in this stream" here would be reading a handle that never served
                // anything as though it had searched.
                continue;
            }

            if (sweep.isOnDemand() && sweep.hasEnded()) {
                // A completed materialisation produced only the records it was asked for; finding no match
                // among them says nothing about the rest of the stream. Re-plan: the next pass launches the
                // next window of a filtered scan (or, once the scan has exhausted the stream, the
                // whole-stream reprocess whose completion IS the authority to conclude "no match here").
                // Reading this sweep's completion as the end of the stream would cross over records no scan
                // has evaluated - they would never be reachable again.
                continue;
            }

            if (!sweep.hasEnded()) {
                // The target record may still be captured in this stream; wait for progress.
                final long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0 || !sweep.awaitChangeSince(version, remaining)) {
                    return SessionStepResult.incomplete(sweep.getLastCapturedLocation());
                }
                continue;
            }

            if (sweep.getVersion() != version) {
                // Records landed while we were scanning, and the sweep has since completed. Our scan is
                // stale, so concluding "no match in this stream" here would step straight over them into the
                // next stream - and they would never be reachable again. Re-scan against the final store.
                continue;
            }

            // Stream fully captured with no match in the required direction. REFRESH is exact - no cross.
            if (stepType == StepType.REFRESH) {
                return notFound(sweep);
            }
            final OptionalLong neighbour = forward
                    ? session.nextStreamId(currentStream)
                    : session.prevStreamId(currentStream);
            if (neighbour.isEmpty()) {
                return notFound(sweep);
            }
            currentStream = neighbour.getAsLong();
            fromStreamEdge = true;
        }
    }

    /**
     * Pick the stream a step starts from. The reference location comes from the client, so its stream is
     * only honoured if it is one of the session's candidate streams - that list is resolved as the
     * requesting user, and sweeping a stream outside it would both read data the session was never scoped
     * to and capture a stream the user may have no permission to see.
     * <p>
     * FORWARD falls back to the first stream when the reference is unusable, mirroring the live path
     * (which resets to {@code StepLocation.first} when the stream is not in its filtered list).
     */
    private OptionalLong initialStream(final SteppingSession session,
                                       final StepType stepType,
                                       final StepLocation ref) {
        final OptionalLong refStream = ref != null && session.containsStream(ref.getMetaId())
                ? OptionalLong.of(ref.getMetaId())
                : OptionalLong.empty();
        return switch (stepType) {
            case FIRST -> session.firstStreamId();
            case LAST -> session.lastStreamId();
            case FORWARD -> refStream.isPresent() ? refStream : session.firstStreamId();
            case BACKWARD -> refStream.isPresent() ? refStream : session.lastStreamId();
            case REFRESH -> refStream;
        };
    }

    /// The result for a step that found no record in a fully captured stream.
    ///
    /// When the stream yielded no records at all, the errors raised while the pipeline started up are what
    /// stopped it stepping (e.g. a data splitter that doesn't compile leaves the parser with nothing to read),
    /// so they are returned as the step data. Otherwise the step has simply run out of records and nothing
    /// is returned, so the client keeps showing the last record.
    private SessionStepResult notFound(final StreamSweep sweep) {
        if (sweep.getLastCapturedLocation() == null) {
            return SessionStepResult.notFound(startProcessStepData(sweep.getStartProcessIndicators()));
        }
        return SessionStepResult.notFound();
    }

    /// Step data holding only the indicators the pipeline raised while starting up, for a step with no
    /// record to fold them into. With no record there is nothing an element could have produced, so the
    /// entries are not marked as not produced: the UI shows their errors and leaves the panes blank.
    ///
    /// @param startProcessIndicators The indicators each element raised while the pipeline started up.
    /// @return The step data, or null if there are no indicators.
    static SharedStepData startProcessStepData(final Map<ElementId, Indicators> startProcessIndicators) {
        if (startProcessIndicators.isEmpty()) {
            return null;
        }
        final Map<String, SharedElementData> elementMap = new HashMap<>();
        startProcessIndicators.forEach((elementId, indicators) -> elementMap.put(
                elementId.getId(),
                new SharedElementData(null, null, indicators, false, false, false)));
        return new SharedStepData(null, elementMap);
    }

    /// Fold a stream's startup indicators into the step data for a found record. The live path merges these
    /// into the element data it is about to return; here the data has been read back from the store, so the
    /// (immutable) element data is rebuilt with the combined indicators. An element that raised indicators
    /// while starting up but captured no IO for the record still gets an entry, or its errors would be
    /// invisible; the entry is marked as not produced, so it is not mistaken for an element that ran and
    /// produced nothing.
    ///
    /// @param stepData               The step data read back from the store for the record. May be null.
    /// @param startProcessIndicators The indicators each element raised while the pipeline started up.
    /// @return The step data with the indicators folded in, or `stepData` itself if there are none.
    static SharedStepData mergeStartProcessIndicators(final SharedStepData stepData,
                                                      final Map<ElementId, Indicators> startProcessIndicators) {
        if (stepData == null || startProcessIndicators.isEmpty()) {
            return stepData;
        }
        final Map<String, SharedElementData> merged = new HashMap<>(stepData.getElementMap());
        startProcessIndicators.forEach((elementId, indicators) -> {
            final SharedElementData existing = merged.get(elementId.getId());
            merged.put(elementId.getId(), existing == null
                    ? SharedElementData.notProduced(indicators)
                    : new SharedElementData(
                            existing.getInput(),
                            existing.getOutput(),
                            Indicators.combine(indicators, existing.getIndicators()),
                            existing.isFormatInput(),
                            existing.isFormatOutput(),
                            existing.isHasOutput(),
                            existing.isIndicativeCounts(),
                            existing.isProduced()));
        });
        return new SharedStepData(stepData.getSourceLocation(), merged);
    }

    // --------------------------------------------------------------------------------

    /**
     * The outcome of a whole-session step resolution.
     *
     * @param foundRecord      whether a matching record was found.
     * @param complete         whether the step query resolved (true) or is still waiting on capture (false).
     * @param foundLocation    the resolved record (when found).
     * @param stepData         the assembled per-element data (when found), or the indicators raised while the
     *                         pipeline started up (when no record was found because of them, or the capture
     *                         failed).
     * @param progressLocation the furthest-captured record while still sweeping (for progress display).
     * @param generalError     a capture error message, if the sweep failed.
     * @param segmentedData    whether the found record's part holds segmented data.
     */
    public record SessionStepResult(boolean foundRecord,
                                    boolean complete,
                                    StepLocation foundLocation,
                                    SharedStepData stepData,
                                    StepLocation progressLocation,
                                    String generalError,
                                    boolean segmentedData) {

        static SessionStepResult resolved(final StepLocation location,
                                          final SharedStepData stepData,
                                          final boolean segmentedData) {
            return new SessionStepResult(true, true, location, stepData, null, null, segmentedData);
        }

        static SessionStepResult notFound() {
            return notFound(null);
        }

        static SessionStepResult notFound(final SharedStepData stepData) {
            return new SessionStepResult(false, true, null, stepData, null, null, false);
        }

        /// A step that has not resolved yet; the client polls again.
        ///
        /// @param progressLocation The furthest-captured record, for progress display, or null if unknown.
        /// @return The unfinished result.
        public static SessionStepResult incomplete(final StepLocation progressLocation) {
            return new SessionStepResult(false, false, null, null, progressLocation, null, false);
        }

        static SessionStepResult error(final String message, final SharedStepData stepData) {
            return new SessionStepResult(false, true, null, stepData, null, message, false);
        }
    }
}
