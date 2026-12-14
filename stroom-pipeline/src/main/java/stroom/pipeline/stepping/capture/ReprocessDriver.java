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

package stroom.pipeline.stepping.capture;

import stroom.data.store.api.InputStreamProvider;
import stroom.data.store.api.Source;
import stroom.data.store.api.Store;
import stroom.docstore.shared.DocRefUtil;
import stroom.meta.shared.Meta;
import stroom.pipeline.LocationFactoryProxy;
import stroom.pipeline.PipelineStore;
import stroom.pipeline.StreamLocationFactory;
import stroom.pipeline.errorhandler.ErrorReceiverProxy;
import stroom.pipeline.errorhandler.LoggingErrorReceiver;
import stroom.pipeline.errorhandler.ProcessException;
import stroom.pipeline.factory.Element;
import stroom.pipeline.factory.PipelineDataHolder;
import stroom.pipeline.factory.PipelineDataHolderFactory;
import stroom.pipeline.factory.PipelineFactory;
import stroom.pipeline.factory.PipelineFactory.MidPipeline;
import stroom.pipeline.factory.PipelineFactory.MidPipelineScope;
import stroom.pipeline.filter.SAXRecordDetector;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.data.PipelineData;
import stroom.pipeline.shared.stepping.PipelineStepRequest;
import stroom.pipeline.shared.stepping.StepLocation;
import stroom.pipeline.state.CurrentUserHolder;
import stroom.pipeline.state.FeedHolder;
import stroom.pipeline.state.LocationHolder;
import stroom.pipeline.state.MetaDataHolder;
import stroom.pipeline.state.MetaHolder;
import stroom.pipeline.state.PipelineContext;
import stroom.pipeline.state.PipelineHolder;
import stroom.pipeline.stepping.fingerprint.ElementFingerprints;
import stroom.pipeline.stepping.store.CapturedData;
import stroom.pipeline.stepping.store.CapturedElementData;
import stroom.pipeline.stepping.store.RecordRange;
import stroom.pipeline.stepping.store.RecordScopeState;
import stroom.pipeline.stepping.store.StepDataStore;
import stroom.pipeline.task.StreamMetaDataProvider;
import stroom.pipeline.xml.event.SaxEventReader;
import stroom.pipeline.xsltfunctions.TaskScopeMap;
import stroom.security.api.SecurityContext;
import stroom.task.api.TaskContext;
import stroom.util.shared.ElementId;
import stroom.util.shared.Indicators;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xml.sax.ContentHandler;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * Re-runs an edited element and its downstream from <b>stored upstream output</b> (SAX events) rather than
 * from the raw source, so an edit no longer pays the cost of re-running the pipeline above the edit. This is
 * the "split" half of stepping, and the producer behind every on-demand materialisation and whole-stream
 * reprocess the launch policy plans.
 * <p>
 * It builds a pipeline rooted at the start element via {@link PipelineFactory#createFrom}, then, for every
 * record the source store holds, fires that record's stored input events straight into the mid-pipeline
 * entry - exactly as {@code PersistedXPathFilterMatcher} fires events into a recorder - so the start element
 * and its downstream reprocess it and their new IO is captured into the target store. Upstream elements never
 * run.
 * <p>
 * Shares {@link StreamCaptureDriver}'s pipeline-scoped collaborators (holders, security, error receiver) and
 * is invoked the same way, so it runs in the same working pipeline scope.
 */
public class ReprocessDriver {

    private static final Logger LOGGER = LoggerFactory.getLogger(ReprocessDriver.class);

    private final Store streamStore;
    private final FeedHolder feedHolder;
    private final MetaDataHolder metaDataHolder;
    private final PipelineHolder pipelineHolder;
    private final MetaHolder metaHolder;
    private final LocationHolder locationHolder;
    private final LocationFactoryProxy locationFactory;
    private final CurrentUserHolder currentUserHolder;
    private final SteppingController controller;
    private final PipelineStore pipelineStore;
    private final PipelineFactory pipelineFactory;
    private final ErrorReceiverProxy errorReceiverProxy;
    private final PipelineDataHolderFactory pipelineDataHolderFactory;
    private final PipelineContext pipelineContext;
    private final SecurityContext securityContext;
    private final TaskScopeMap taskScopeMap;

    private TaskContext taskContext;
    // See SteppingService.abandonSweep: a superseded reprocess is stopped by a flag, not an interrupt.
    private BooleanSupplier terminateCheck = () -> false;
    private LoggingErrorReceiver loggingErrorReceiver;
    private final SweepRun sweepRun;
    // False when the parts before the materialised range have not been captured, so the store's first record
    // is not the stream's - see indicativeCountElements.
    private boolean lowerPartsHeld = true;

    @Inject
    ReprocessDriver(final Store streamStore,
                    final FeedHolder feedHolder,
                    final MetaDataHolder metaDataHolder,
                    final PipelineHolder pipelineHolder,
                    final MetaHolder metaHolder,
                    final LocationHolder locationHolder,
                    final LocationFactoryProxy locationFactory,
                    final CurrentUserHolder currentUserHolder,
                    final SteppingController controller,
                    final PipelineStore pipelineStore,
                    final PipelineFactory pipelineFactory,
                    final ErrorReceiverProxy errorReceiverProxy,
                    final PipelineDataHolderFactory pipelineDataHolderFactory,
                    final PipelineContext pipelineContext,
                    final SecurityContext securityContext,
                    final TaskScopeMap taskScopeMap) {
        this.streamStore = streamStore;
        this.feedHolder = feedHolder;
        this.metaDataHolder = metaDataHolder;
        this.pipelineHolder = pipelineHolder;
        this.metaHolder = metaHolder;
        this.locationHolder = locationHolder;
        this.locationFactory = locationFactory;
        this.currentUserHolder = currentUserHolder;
        this.controller = controller;
        this.pipelineStore = pipelineStore;
        this.pipelineFactory = pipelineFactory;
        this.errorReceiverProxy = errorReceiverProxy;
        this.pipelineDataHolderFactory = pipelineDataHolderFactory;
        this.pipelineContext = pipelineContext;
        this.securityContext = securityContext;
        this.taskScopeMap = taskScopeMap;
        this.sweepRun = new SweepRun(securityContext, currentUserHolder, errorReceiverProxy, controller);
    }

    /**
     * Reprocess {@code startElementId} and its downstream for one stream, feeding it each record's stored
     * output of {@code upstreamElementId} (the reusable upstream element immediately above the start element) and
     * capturing the reprocessed IO into {@code targetSweep}'s store. The feed's output is the start element's
     * input, and it is read under the feed's own (unchanged) fingerprint - which is why an edit that re-keys
     * the start element does not have to re-run the pipeline above the feed. Every exit path signals the
     * sweep, as readers block on it.
     * <p>
     * A null {@code onDemandRange} reprocesses the whole stream; a non-null one materialises a <b>bounded
     * range</b> instead: read those records' stored upstream output, fire it through the edited element,
     * capture the result, stop.
     * <p>
     * This is what makes an edit cheap wherever the user happens to be. Re-running the element over the whole
     * stream costs time proportional to how deep the record is - measured at roughly half a second at record
     * 1,000 and around a minute at record 100,000 - to answer a question about one record whose input is
     * already sitting in the store. See {@code stepping-design.md} §11.
     *
     * @param onDemandRange the records to materialise, or null to reprocess the whole stream.
     */
    public void reprocess(final TaskContext taskContext,
                          final PipelineStepRequest request,
                          final long metaId,
                          final String startElementId,
                          final String upstreamElementId,
                          final StepDataStore sourceStore,
                          final StreamSweep targetSweep,
                          final ElementFingerprints fingerprints,
                          final MidPipelineScope scope,
                          final RecordRange onDemandRange) {
        reprocess(taskContext, request, metaId, startElementId, upstreamElementId, sourceStore, targetSweep,
                fingerprints, scope, onDemandRange, true);
    }

    /// As [#reprocess(TaskContext, PipelineStepRequest, long, String, String, StepDataStore, StreamSweep,
    /// ElementFingerprints, MidPipelineScope, RecordRange)], saying whether every part before the
    /// materialised range has been captured.
    ///
    /// A backbone may have started at a later part (see [CapturePartRange]), in which case the first record
    /// the store holds is not the stream's first record, and a count started from zero there is not exact.
    ///
    /// @param lowerPartsHeld True if every part before `onDemandRange`'s part has been captured, so the
    ///                       store's first record is the stream's. Ignored for a whole-stream reprocess,
    ///                       which is only ever launched over a store holding the whole stream.
    public void reprocess(final TaskContext taskContext,
                          final PipelineStepRequest request,
                          final long metaId,
                          final String startElementId,
                          final String upstreamElementId,
                          final StepDataStore sourceStore,
                          final StreamSweep targetSweep,
                          final ElementFingerprints fingerprints,
                          final MidPipelineScope scope,
                          final RecordRange onDemandRange,
                          final boolean lowerPartsHeld) {
        this.lowerPartsHeld = lowerPartsHeld;
        this.taskContext = taskContext;
        // Abandoned (superseded) reprocesses are stopped by flag, not interrupt.
        this.terminateCheck = targetSweep::isTerminateRequested;
        // Pin both ends: the upstream feed's versions are read record by record while the reprocessed
        // element's are written (usually the same store; pins are reference counted, so claiming it twice
        // is exactly as safe as claiming it once).
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        sweepRun.execute(taskContext, request, targetSweep, fingerprints,
                List.of(sourceStore, targetSweep.getStore()),
                "Stepping reprocess", null,
                receiver -> loggingErrorReceiver = receiver,
                () -> {
                    try {
                        reprocessStream(request, metaId, startElementId, upstreamElementId, sourceStore,
                                targetSweep, fingerprints, scope, onDemandRange);
                    } catch (final RuntimeException e) {
                        LOGGER.debug(e.getMessage(), e);
                        failure.set(e);
                    }
                },
                failure::get);
    }

    private void reprocessStream(final PipelineStepRequest request,
                                 final long metaId,
                                 final String startElementId,
                                 final String upstreamElementId,
                                 final StepDataStore sourceStore,
                                 final StreamSweep targetSweep,
                                 final ElementFingerprints fingerprints,
                                 final MidPipelineScope scope,
                                 final RecordRange onDemandRange) {
        final Source source;
        try {
            source = streamStore.openSource(metaId);
        } catch (final Exception e) {
            throw ProcessException.wrap(e);
        }
        if (source == null) {
            throw ProcessException.create("Stream " + metaId + " is no longer available");
        }

        // The source stays open for the whole reprocess. Record data comes from the store, but the pipeline
        // still reads the stream itself for everything that is not per-record, all of it reached through
        // metaHolder.getInputStreamProvider(): stream metadata (stroom:meta, stroom:meta-keys, via
        // StreamMetaDataProvider) and context reference data (a stroom:lookup against the stream's own
        // context child stream, via ReferenceData). Both degrade SILENTLY when the provider is absent - an
        // empty attribute map, or context data that is simply never loaded - so a reprocess without this
        // would serve quietly wrong output after an edit, which is exactly what a step is trusted to show.
        try (source) {
            final Meta meta = source.getMeta();
            final String feedName = meta.getFeedName();

            controller.setStreamInfo("id=" + metaId + ", feed=" + feedName);
            metaHolder.setMeta(meta);
            metaHolder.setChildDataType(request.getChildStreamType());

            final MidPipeline midPipeline = buildMidPipeline(request, feedName, startElementId, scope);
            final Element entryElement = midPipeline.entry();
            final ContentHandler entryHandler = (ContentHandler) entryElement;
            final ElementId upstreamId = new ElementId(upstreamElementId);
            // Read the feed's OUTPUT (= the start element's input) under the feed's own, unchanged fingerprint.
            final String upstreamFingerprint = fingerprints.getCumulativeFingerprint(upstreamElementId);

            final StreamLocationFactory streamLocationFactory = new StreamLocationFactory();
            locationFactory.setLocationFactory(streamLocationFactory);

            final long maxPartIndex = source.count() - 1;
            if (onDemandRange != null) {
                // Records written under the indices they actually have - so the store must not expect them
                // to continue a sequence, and the detector must not number them from zero.
                controller.setRecordOrder(StepDataStore.RecordOrder.ON_DEMAND);
                setDetectorBase(onDemandRange.firstRecord());
                controller.setIndicativeCountElements(
                        indicativeCountElements(sourceStore, onDemandRange));
            }
            entryElement.startProcessing();
            // The reprocessed elements' startup indicators (e.g. compile errors in edited code) belong to the
            // stream, as a capture's do. Recorded on the sweep, they are merged into every record served from
            // it, rather than only the first record reprocessed.
            targetSweep.addStartProcessIndicators(startProcessIndicators());
            try {
                for (final long partIndex : onDemandRange == null
                        ? sourceStore.getPartIndices()
                        : List.of(onDemandRange.partIndex())) {
                    if (taskContext.isTerminated() || terminateCheck.getAsBoolean()) {
                        break;
                    }
                    metaHolder.setPartIndex(partIndex);
                    streamLocationFactory.setPartIndex(partIndex);
                    // The store's parts came from this same stream, so this holds; guarded rather than
                    // asserted because a missing part must not cost the user the whole reprocess.
                    if (partIndex <= maxPartIndex) {
                        try (final InputStreamProvider inputStreamProvider = source.get(partIndex)) {
                            metaHolder.setInputStreamProvider(inputStreamProvider);
                            fireRecords(entryElement, entryHandler, sourceStore, metaId, partIndex, upstreamId,
                                    upstreamFingerprint, onDemandRange);
                        }
                    } else {
                        fireRecords(entryElement, entryHandler, sourceStore, metaId, partIndex, upstreamId,
                                upstreamFingerprint, onDemandRange);
                    }
                }
            } finally {
                entryElement.endProcessing();
            }
        } catch (final IOException e) {
            throw ProcessException.wrap(e);
        }
    }

    private void fireRecords(final Element entryElement,
                             final ContentHandler entryHandler,
                             final StepDataStore sourceStore,
                             final long metaId,
                             final long partIndex,
                             final ElementId upstreamId,
                             final String upstreamFingerprint,
                             final RecordRange onDemandRange) {
        final long first = onDemandRange != null
                ? onDemandRange.firstRecord()
                : sourceStore.getFirstRecordIndex(partIndex);
        final long last = onDemandRange != null
                ? onDemandRange.lastRecord()
                : sourceStore.getLastRecordIndex(partIndex);
        if (first < 0 || last < 0 || upstreamFingerprint == null) {
            return;
        }

        // startStream resets the record detector's index to -1; firing records in order then reproduces the
        // same per-part record indices the original sweep captured under.
        entryElement.startStream();
        try {
            for (long recordIndex = first; recordIndex <= last; recordIndex++) {
                final StepLocation loc = new StepLocation(metaId, partIndex, recordIndex);
                final byte[] inputEvents = sourceStore.getElementData(loc, upstreamId, upstreamFingerprint)
                        .map(CapturedElementData::output)
                        .filter(data -> data != null && data.isSaxEvents())
                        .map(CapturedData::data)
                        .orElse(null);
                // Every record in the captured range has SAX feed output: the feed is a parser or mutator
                // (its output is events), and putRecord commits all elements of a record atomically. A gap
                // would misalign the record detector's index (which only advances on an actual replay) from
                // the source record index and silently mis-key every later record - so fail loudly. It also
                // catches a mis-planned reprocess whose feed produces text rather than events.
                if (inputEvents == null) {
                    throw ProcessException.create("Reprocess of stream " + metaId + " has no replayable SAX "
                            + "output for feed " + upstreamId + " at " + loc);
                }
                // Feed the per-record source location the original sweep captured back into the holder, so
                // downstream location functions (stroom:record-no/source/line-from...) report the
                // source-parse location rather than defaults - this reprocess runs below the SplitFilter
                // that normally populates it. Record-level; per stepping-design.md §11.
                locationHolder.setReplayLocation(sourceStore.getSourceLocation(loc).orElse(null));
                // Restore the stroom:put map the original sweep captured for this record. The elements above
                // the edit are deliberately not re-run, so their stroom:put calls never happen here; without
                // this a stroom:get below the edit would silently return nothing where the full sweep gave it
                // a value. Anything the re-run elements put themselves overwrites this as they run.
                taskScopeMap.restore(sourceStore.getScopeMap(loc));
                restoreCounts(sourceStore, loc);
                try {
                    SaxEventReader.replay(inputEvents, entryHandler);
                } catch (final Exception e) {
                    throw ProcessException.wrap(e);
                }
            }
        } finally {
            entryElement.endStream();
        }
    }


    /**
     * The counting elements whose counts this run cannot make exact, so their captured IO must be marked
     * indicative rather than served as silently wrong.
     * <p>
     * A count is exact in two cases only. The run starts at the <b>true beginning of the stream</b> - first
     * record of the first part, with no uncaptured part before it - where a fresh element's zero is genuinely
     * correct. Or the previous record's scope snapshot <b>carries a count to restore</b>
     * ({@link #restoreCounts}), which only a run that itself counted from the stream start can have written.
     * Anything else - above all a record materialised on demand over a backbone, whose snapshots exist but
     * carry no counts because the counting elements never ran - produces a count that reflects only this
     * run's records: a plausible number, wrong on exactly the field that identifies events. Records later in
     * the same run stay consistent with the first (the count runs on within the run), so one determination
     * covers the whole range.
     */
    private Set<String> indicativeCountElements(final StepDataStore sourceStore, final RecordRange range) {
        final Set<String> counters = new HashSet<>();
        for (final ElementMonitor monitor : controller.getMonitors()) {
            if (monitor.getElement() instanceof SteppingCounter) {
                counters.add(monitor.getElementId().getId());
            }
        }
        if (counters.isEmpty()) {
            return Set.of();
        }
        final List<Long> parts = sourceStore.getPartIndices();
        // The store's first part is only the stream's first part if nothing before it is missing: a backbone
        // that started at a later part leaves the earlier parts uncaptured, and their records count too.
        final boolean atStreamStart = lowerPartsHeld
                && !parts.isEmpty()
                && range.partIndex() == parts.getFirst()
                && range.firstRecord() == sourceStore.getFirstRecordIndex(range.partIndex());
        if (atStreamStart) {
            return Set.of();
        }
        final Optional<RecordScopeState> previous = range.firstRecord() > 0
                ? sourceStore.getRecordScopeState(new StepLocation(
                        metaHolder.getMeta().getId(), range.partIndex(), range.firstRecord() - 1))
                : Optional.empty();
        counters.removeIf(id -> previous.map(state -> state.countFor(id).isPresent()).orElse(false));
        return counters;
    }

    // A copy of the indicators raised so far, i.e. while the reprocessed elements started up. Copied because
    // the receiver's own indicators go on to collect (and are cleared for) each record.
    private Map<ElementId, Indicators> startProcessIndicators() {
        final Map<ElementId, Indicators> copy = new HashMap<>();
        if (loggingErrorReceiver != null) {
            NullSafe.map(loggingErrorReceiver.getIndicatorsMap()).forEach((elementId, indicators) -> {
                if (indicators != null && !indicators.isEmpty()) {
                    copy.put(elementId, new Indicators(indicators));
                }
            });
        }
        return copy;
    }

    /**
     * Resume every counting element from where the sweep left it at the end of the <b>previous</b> record.
     * <p>
     * The previous record's snapshot is the right one by definition: a count stored at the end of record
     * {@code N-1} is exactly "what this element had counted before record N". Record 0 has no predecessor and
     * needs no restore - a fresh element already starts at zero, which is correct there.
     * <p>
     * An element the snapshot says nothing about is left alone rather than zeroed. "Was not counting" and
     * "had counted nothing" are different: the first happens when a pipeline gains a counting element after
     * the sweep, and forcing it to zero would be no better than the bug this fixes.
     */
    private void restoreCounts(final StepDataStore sourceStore, final StepLocation loc) {
        final long recordIndex = loc.getRecordIndex();
        if (recordIndex <= 0) {
            return;
        }
        final Optional<RecordScopeState> previous = sourceStore.getRecordScopeState(
                new StepLocation(loc.getMetaId(), loc.getPartIndex(), recordIndex - 1));
        if (previous.isEmpty()) {
            return;
        }
        for (final ElementMonitor monitor : controller.getMonitors()) {
            if (monitor.getElement() instanceof final SteppingCounter counter) {
                previous.get().countFor(monitor.getElementId().getId())
                        .ifPresent(counter::setSteppingCount);
            }
        }
    }

    /**
     * Tell the entry record detector what index to report the record it is about to be given. Without this a
     * single replayed record is numbered 0 and would be captured under the wrong index entirely.
     */
    private void setDetectorBase(final long baseRecordIndex) {
        final RecordDetector recordDetector = controller.getRecordDetector();
        if (recordDetector instanceof final SAXRecordDetector saxRecordDetector) {
            saxRecordDetector.setBaseRecordIndex(baseRecordIndex);
        } else {
            // createFrom always forces a SAXRecordDetector at the entry, so this cannot happen - but
            // capturing the record under index 0 would be silently wrong, so say so rather than carry on.
            throw ProcessException.create("Cannot replay a single record: the entry record detector is "
                                          + (recordDetector == null ? "absent" : recordDetector.getClass()
                                                  .getSimpleName()));
        }
    }

    private MidPipeline buildMidPipeline(final PipelineStepRequest request,
                                         final String feedName,
                                         final String startElementId,
                                         final MidPipelineScope scope) {
        final PipelineDoc pipelineDoc = request.getPipelineDoc();
        feedHolder.setFeedName(feedName);
        metaDataHolder.setMetaDataProvider(new StreamMetaDataProvider(metaHolder, pipelineStore));
        pipelineHolder.setPipeline(DocRefUtil.create(pipelineDoc));
        pipelineContext.setStepping(true);

        final PipelineDataHolder pipelineDataHolder = pipelineDataHolderFactory.create(pipelineDoc);
        final PipelineData pipelineData = pipelineDataHolder.getMergedPipelineData();

        final MidPipeline midPipeline =
                pipelineFactory.createFrom(pipelineData, taskContext, controller, startElementId, scope);
        if (controller.getRecordDetector() == null
                || controller.getMonitors() == null
                || controller.getMonitors().isEmpty()) {
            throw ProcessException.create("Unable to build a reprocess pipeline from " + startElementId);
        }
        return midPipeline;
    }
}
