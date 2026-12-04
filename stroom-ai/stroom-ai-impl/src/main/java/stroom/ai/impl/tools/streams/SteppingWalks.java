/*
 * Copyright 2026 Crown Copyright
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

package stroom.ai.impl.tools.streams;

import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.processing.ErrorTriage;
import stroom.ai.impl.tools.streams.KeptSteppingSessions.Kept;
import stroom.ai.impl.tools.streams.KeptSteppingSessions.Place;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.ai.impl.workspace.ToolTimeoutException;
import stroom.meta.shared.FindMetaCriteria;
import stroom.meta.shared.MetaExpressionUtil;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.SharedElementData;
import stroom.pipeline.shared.stepping.PipelineStepRequest;
import stroom.pipeline.shared.stepping.StepLocation;
import stroom.pipeline.shared.stepping.StepType;
import stroom.pipeline.shared.stepping.SteppingResult;
import stroom.pipeline.stepping.SteppingService;
import stroom.security.api.SecurityContext;
import stroom.security.api.UserIdentity;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;
import stroom.util.shared.StoredError;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.time.Duration;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/// Walks of one stream through a pipeline, record by record, with Stroom's stepping, as the user (which needs the
/// Stepping permission).
///
/// Stroom's stepping engine captures the whole stream in a session and keeps the session, and its capture, until
/// it is ended or has been idle for a while; a step with no session starts another capture of the whole stream.
/// Seen: 500 records stepped with a fresh session a step ran 500 captures of the same stream at once and held
/// Stroom's CPU at 100%. So every step of a walk is in one session, and the session is ended when the walk ends,
/// however it ends; except that a walk of a chat or MCP session ([#open(PipelineDoc, long, Map, Duration, String,
/// ToolSession)]) keeps its session ([KeptSteppingSessions]) for the session's next walk of the same stream, whatever
/// code that steps with, whose steps then read the capture already made (or wait on it, still going) rather than
/// start another from the stream's first part (seen 2026-12-03: a record in part 29 of a large stream was never
/// reached, each call's capture starting again from part 0 and cut at the same place; seen 2026-12-04: the record
/// after a found one, or the same record with edited code, captured again from part 0). A cancelled walk ends its
/// session.
public class SteppingWalks {

    /// How long each step request waits for the step before answering, so it can be asked for again.
    static final long REQUEST_WAIT_MS = 2_000;
    /// The element given for the pipeline's own errors.
    public static final String PIPELINE = "pipeline";

    private final Provider<SteppingService> steppingServiceProvider;
    private final KeptSteppingSessions keptSessions;
    // Ends a kept session as the user whose it is; null to end it as whoever ends it (tests).
    private final Provider<SecurityContext> securityContextProvider;

    /// Keeping no session between walks, each walk ending its own.
    ///
    /// @param steppingServiceProvider Steps the pipelines, as the user.
    public SteppingWalks(final Provider<SteppingService> steppingServiceProvider) {
        this(steppingServiceProvider, new KeptSteppingSessions(InstantSource.system(), () -> 0), null);
    }

    /// @param steppingServiceProvider Steps the pipelines, as the user.
    /// @param keptSessions            The sessions kept between the calls of a chat or MCP session.
    /// @param securityContextProvider Ends a kept session as the user whose it is, whoever's call ends it.
    @Inject
    public SteppingWalks(final Provider<SteppingService> steppingServiceProvider,
                         final KeptSteppingSessions keptSessions,
                         final Provider<SecurityContext> securityContextProvider) {
        this.steppingServiceProvider = steppingServiceProvider;
        this.keptSessions = keptSessions;
        this.securityContextProvider = securityContextProvider;
    }

    /// @param pipeline  The pipeline, as saved.
    /// @param streamId  The stream to walk.
    /// @param code      Code to step with in place of some elements' saved code, by element id, or null.
    /// @param timeLimit The longest one step may take.
    /// @return A walk, to close when done.
    public Walk open(final PipelineDoc pipeline,
                     final long streamId,
                     final Map<String, String> code,
                     final Duration timeLimit) {
        return open(pipeline, streamId, code, timeLimit, null);
    }

    /// As [#open(PipelineDoc, long, Map, Duration)], stepping one of the stream's child streams in place of its
    /// data: Stroom's stepping reads that child of each part as the pipeline's input, e.g. a stream's Context
    /// through a context loader pipeline.
    ///
    /// @param pipeline        The pipeline, as saved.
    /// @param streamId        The stream to walk.
    /// @param code            Code to step with in place of some elements' saved code, by element id, or null.
    /// @param timeLimit       The longest one step may take.
    /// @param childStreamType The child stream to step (e.g. `Context`), or null for the stream's data.
    /// @return A walk, to close when done.
    public Walk open(final PipelineDoc pipeline,
                     final long streamId,
                     final Map<String, String> code,
                     final Duration timeLimit,
                     final String childStreamType) {
        return new Walk(steppingServiceProvider.get(), pipeline, streamId, code, timeLimit, childStreamType, null,
                null, null);
    }

    /// As [#open(PipelineDoc, long, Map, Duration, String)], for a call of a chat or MCP session: the walk carries on
    /// in the session kept by the session's last walk of the same stream through the same pipeline, whatever code
    /// that stepped with, if one was kept ([Walk#resumed()]), and keeps its own when it ends ([Walk#keepsSession()]),
    /// for the next, unless cancelled.
    ///
    /// @param pipeline        The pipeline, as saved.
    /// @param streamId        The stream to walk.
    /// @param code            Code to step with in place of some elements' saved code, by element id, or null.
    /// @param timeLimit       The longest one step may take.
    /// @param childStreamType The child stream to step (e.g. `Context`), or null for the stream's data.
    /// @param toolSession     The chat or MCP session making the call, or null to keep nothing.
    /// @return A walk, to close when done.
    public Walk open(final PipelineDoc pipeline,
                     final long streamId,
                     final Map<String, String> code,
                     final Duration timeLimit,
                     final String childStreamType,
                     final ToolSession toolSession) {
        final Place place = toolSession == null
                ? null
                : new Place(toolSession, pipeline.getUuid(), streamId, childStreamType);
        return new Walk(steppingServiceProvider.get(), pipeline, streamId, code, timeLimit, childStreamType,
                keptSessions, place, NullSafe.get(securityContextProvider, Provider::get));
    }

    /// @return True if this node has too little temp space to keep stepping sessions between calls now, so each
    /// walk ends its own ([KeptSteppingSessions#LOW_TEMP_SPACE]).
    public boolean keepsNone() {
        return keptSessions.keepsNone();
    }

    /// The errors one step met, each element's and the pipeline's own, as triage markers.
    ///
    /// @param result The step.
    /// @param record The record they are of, e.g. `38:4`, or null.
    /// @return The markers.
    public static List<ErrorTriage.Marker> markers(final SteppingResult result, final String record) {
        final List<ErrorTriage.Marker> markers = new ArrayList<>();
        NullSafe.map(elements(result)).forEach((element, data) -> {
            for (final StoredError error : NullSafe.set(NullSafe.get(data, SharedElementData::getIndicators,
                    indicators -> indicators.getUniqueErrorSet()))) {
                ErrorTriage.Marker marker = ErrorTriage.fromStoredError(error);
                if ("unknown".equals(marker.element())) {
                    marker = marker.withElement(element);
                }
                markers.add(marker.withRecord(record));
            }
        });
        for (final String message : NullSafe.set(result.getGeneralErrors())) {
            markers.add(ErrorTriage.marker("ERROR", PIPELINE, message, null).withRecord(record));
        }
        return markers;
    }

    /// @return Each element's data from a step, by element id.
    public static Map<String, SharedElementData> elements(final SteppingResult result) {
        return NullSafe.getOrElse(result, SteppingResult::getStepData, data -> data.getElementMap(), Map.of());
    }

    /// @return An element's output from a step, or an empty string.
    public static String output(final SteppingResult result, final String element) {
        return NullSafe.getOrElse(elements(result).get(element), SharedElementData::getOutput, "");
    }

    /// @return An element's input from a step, or null.
    public static String input(final SteppingResult result, final String element) {
        return NullSafe.get(elements(result).get(element), SharedElementData::getInput);
    }

    /// `stream:record`, or `stream:part:record` past the first part (record numbers restart in each part).
    ///
    /// @param streamId The stream.
    /// @param location Where in it.
    /// @return The record's key.
    public static String recordKey(final long streamId, final StepLocation location) {
        return location.getPartIndex() > 0
                ? streamId + ":" + location.getPartIndex() + ":" + location.getRecordIndex()
                : streamId + ":" + location.getRecordIndex();
    }


    // --------------------------------------------------------------------------------


    /// One walk of a stream, in one stepping session.
    public static final class Walk implements AutoCloseable {

        private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(Walk.class);

        private final SteppingService steppingService;
        private final PipelineDoc pipeline;
        private final long streamId;
        private final Map<String, String> code;
        private final Duration timeLimit;
        // The child stream stepped in place of the stream's data, or null.
        private final String childStreamType;
        // Where sessions are kept between calls, and the walk's place there; both null to keep none.
        private final KeptSteppingSessions keptSessions;
        private final Place place;
        // Ends a kept session as the user whose it is, or null.
        private final SecurityContext securityContext;
        // The session kept by an earlier call that the walk carries on in, or null.
        private final Kept taken;
        private String sessionUuid;
        // True to keep the session when the walk ends, rather than end it: false once the call is cancelled.
        private boolean keep = true;
        // How far Stroom's capture had got, as the last unfinished step said, or null.
        private StepLocation progress;

        private Walk(final SteppingService steppingService,
                     final PipelineDoc pipeline,
                     final long streamId,
                     final Map<String, String> code,
                     final Duration timeLimit,
                     final String childStreamType,
                     final KeptSteppingSessions keptSessions,
                     final Place place,
                     final SecurityContext securityContext) {
            this.steppingService = steppingService;
            this.pipeline = pipeline;
            this.streamId = streamId;
            this.code = NullSafe.map(code);
            this.timeLimit = timeLimit;
            this.childStreamType = childStreamType;
            this.keptSessions = keptSessions;
            this.place = place;
            this.securityContext = securityContext;
            this.taken = place == null
                    ? null
                    : keptSessions.take(place).orElse(null);
            this.sessionUuid = NullSafe.get(taken, Kept::sessionUuid);
        }

        /// @return True if the walk carries on in a session kept by an earlier call of its chat or MCP session, so
        /// its steps wait on the capture already made rather than start another.
        public boolean resumed() {
            return taken != null;
        }

        /// @return True if the walk's session is kept when it ends, for the next call of its chat or MCP session to
        /// carry on in: a walk opened for one, not cancelled, on a node with temp space to keep it
        /// ([KeptSteppingSessions#keepsNone()]).
        public boolean keepsSession() {
            return keep
                   && place != null
                   && sessionUuid != null
                   && !Thread.currentThread().isInterrupted()
                   && !keptSessions.keepsNone();
        }

        /// @return How far Stroom's capture of the stream had got when a step was last unfinished, if it said.
        public Optional<StepLocation> progress() {
            return Optional.ofNullable(progress);
        }

        /// @return The stream's first record, stepped.
        /// @throws IllegalStateException if the step doesn't finish in time.
        /// @throws stroom.ai.impl.workspace.ToolTimeoutException if the call is cancelled, or runs past its time
        /// limit ([ToolDeadline]), while the step is unfinished.
        public SteppingResult first() {
            return step(StepType.FIRST, null, code);
        }

        /// @return The stream's last record, stepped.
        /// @throws IllegalStateException if the step doesn't finish in time.
        public SteppingResult last() {
            return step(StepType.LAST, null, code);
        }

        /// @param location Where the last step was.
        /// @return The next record, stepped.
        /// @throws IllegalStateException if the step doesn't finish in time.
        public SteppingResult forward(final StepLocation location) {
            return step(StepType.FORWARD, location, code);
        }

        /// @param location A record.
        /// @return That record, stepped again.
        /// @throws IllegalStateException if the step doesn't finish in time.
        public SteppingResult refresh(final StepLocation location) {
            return step(StepType.REFRESH, location, code);
        }

        /// Steps a record again with other code than the walk's, in the same session, so the stream isn't
        /// captured again: e.g. code that finds something out about the record, then code that uses it.
        ///
        /// @param location A record.
        /// @param stepCode Code to step with in place of some elements' saved code, by element id.
        /// @return That record, stepped again with the code.
        /// @throws IllegalStateException if the step doesn't finish in time.
        public SteppingResult refresh(final StepLocation location, final Map<String, String> stepCode) {
            return step(StepType.REFRESH, location, NullSafe.map(stepCode));
        }

        private SteppingResult step(final StepType stepType,
                                    final StepLocation location,
                                    final Map<String, String> stepCode) {
            final long stopAtMs = System.currentTimeMillis() + timeLimit.toMillis();
            SteppingResult result = steppingService.step(request(stepType, location, stepCode));
            noteSession(result);
            while (result != null && !result.isComplete()) {
                // Stops at once when the call is cancelled (its thread interrupted) or past its time limit.
                try {
                    ToolDeadline.check();
                } catch (final ToolTimeoutException e) {
                    if (Thread.currentThread().isInterrupted()) {
                        // Cancelled: the session is ended. Out of the call's time, the capture goes on, for the next
                        // call to carry on from.
                        keep = false;
                    }
                    throw e;
                }
                if (System.currentTimeMillis() > stopAtMs) {
                    throw new IllegalStateException(place == null
                            ? "Stepping did not finish in time; try fewer records or a smaller stream"
                            : "Stepping did not finish in time; the stepping session is kept, so a call made again "
                              + "carries on from where Stroom's capture of the stream got to");
                }
                result = steppingService.step(request(stepType, location, stepCode));
                noteSession(result);
            }
            return result;
        }

        // The session a step was made in, and how far an unfinished one said the capture had got.
        private void noteSession(final SteppingResult result) {
            sessionUuid = NullSafe.getOrElse(result, SteppingResult::getSessionUuid, sessionUuid);
            if (result != null && !result.isComplete() && result.getProgressLocation() != null) {
                progress = result.getProgressLocation();
            }
        }

        private PipelineStepRequest request(final StepType stepType,
                                            final StepLocation location,
                                            final Map<String, String> stepCode) {
            return PipelineStepRequest.builder()
                    .sessionUuid(sessionUuid)
                    .criteria(new FindMetaCriteria(MetaExpressionUtil.createDataIdExpression(streamId)))
                    .childStreamType(childStreamType)
                    .stepLocation(location)
                    .stepType(stepType)
                    .pipelineDoc(pipeline)
                    .code(stepCode)
                    .stepSize(1)
                    .timeout(REQUEST_WAIT_MS)
                    .build();
        }

        /// Ends the session, so its capture of the stream isn't kept until it goes idle; or keeps it for the next
        /// call of the walk's chat or MCP session ([#keepsSession()]).
        @Override
        public void close() {
            if (taken != null && !taken.sessionUuid().equals(sessionUuid)) {
                // Stroom started another session in place of the one kept (one it had reaped, or one it keeps for
                // another identity of the user): the kept one is ended as its own user.
                taken.endSession();
            }
            if (sessionUuid == null) {
                return;
            }
            if (Thread.currentThread().isInterrupted()) {
                // Cancelled between steps.
                keep = false;
            }
            if (keep && place != null) {
                // Ended at once where the node has no temp space to keep it.
                keptSessions.keep(place, sessionUuid, ender(sessionUuid));
                return;
            }
            terminate(sessionUuid);
        }

        // Ends the session later, whoever's call it is then, as the user ending this walk: Stroom ends a stepping
        // session only for the identity that made it.
        private Runnable ender(final String uuid) {
            if (securityContext == null) {
                return () -> terminate(uuid);
            }
            final UserIdentity user = securityContext.getUserIdentity();
            return () -> securityContext.asUser(user, () -> terminate(uuid));
        }

        // Ends a stepping session of the user's.
        private void terminate(final String uuid) {
            try {
                steppingService.terminateStepping(PipelineStepRequest.builder().sessionUuid(uuid).build());
            } catch (final RuntimeException e) {
                LOGGER.debug("Unable to end stepping session {}", uuid, e);
            }
        }
    }
}
