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

package stroom.pipeline.task;

import stroom.data.store.api.Store;
import stroom.docref.DocRef;
import stroom.docstore.api.DocFinder;
import stroom.meta.shared.FindMetaCriteria;
import stroom.meta.shared.MetaFields;
import stroom.pipeline.PipelineStore;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.SharedElementData;
import stroom.pipeline.shared.data.PipelineDataBuilder;
import stroom.pipeline.shared.data.PipelineDataUtil;
import stroom.pipeline.shared.stepping.PipelineStepRequest;
import stroom.pipeline.shared.stepping.SharedStepData;
import stroom.pipeline.shared.stepping.StepLocation;
import stroom.pipeline.shared.stepping.StepType;
import stroom.pipeline.shared.stepping.SteppingResult;
import stroom.pipeline.stepping.SteppingService;
import stroom.pipeline.stepping.SteppingService.SteppingCaptureResult;
import stroom.pipeline.stepping.read.StoreStepResolver;
import stroom.pipeline.stepping.store.StepDataStoreManager;
import stroom.pipeline.stepping.store.SteppingConfig;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm.Condition;

import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/// A step deep in a many-part stream starts its capture at the part it is about (gh-6149).
///
/// Under the skeleton default a stream's first capture is a backbone, and a backbone's output for a part does
/// not depend on the parts before it, so it starts at the requested part rather than at part 0. These tests
/// pin the three things that has to get right: the deep part is served without the parts before it ever
/// being captured, stepping back across a part boundary captures the part before on demand, and what is
/// served is byte-identical to a whole-pipeline capture from part 0 - the same output processing gives.
class TestSteppingCaptureFromPart extends TranslationTest {

    private static final AtomicBoolean DONE_SETUP = new AtomicBoolean();

    private static final String FEED = "XML-EVENTS";
    private static final String COUNTER_ELEMENT_ID = "idEnrichmentFilter";
    private static final String COUNTER_PARENT_ID = "translationFilter";
    private static final Pattern EVENT_ID = Pattern.compile("EventId=\"(\\d+)\"");

    private static final int PART_COUNT = 32;
    private static final int RECORDS_PER_PART = 20;
    private static final long DEEP_PART = 29;

    @Inject
    private SteppingService steppingService;
    @Inject
    private StepDataStoreManager stepDataStoreManager;
    @Inject
    private PipelineStore pipelineStore;
    @Inject
    private DocFinder docFinder;
    @Inject
    private Store store;

    private final StoreStepResolver resolver = new StoreStepResolver();

    @BeforeEach
    void setup() {
        if (!DONE_SETUP.get()) {
            importConfig();
            loadAllRefData();
            testTranslationTask(FEED, false, false);
            DONE_SETUP.set(true);
        }
        // Skeleton capture (the default) and demand-shaped materialisation: eager promotion would materialise
        // the whole extent in one run, hiding which records each step really needed.
        setConfigValueMapper(SteppingConfig.class,
                config -> config.withSkeletonSweep(true).withEagerMaterialisationRecords(0));
    }

    @AfterEach
    void tearDown() {
        clearConfigValueMapper();
    }

    @Override
    protected boolean cleanupBetweenTests() {
        return false;
    }

    @Test
    void aDeepPartIsSteppedWithoutCapturingThePartsBeforeIt() {
        final long metaId = GeneratedEventStream.loadParts(store, FEED, PART_COUNT, RECORDS_PER_PART);
        final PipelineStepRequest base = requestFor(pipelineDoc(), metaId);

        // The reference truth: the whole pipeline from part 0, synchronously, as processing runs it.
        final SteppingCaptureResult truth = steppingService.capture(base, metaId);
        String sessionUuid = null;
        try {
            final long backbonesBefore = steppingService.getBackboneLaunchCount();
            final long fullSweepsBefore = steppingService.getFullSweepLaunchCount();

            // Straight to part 29, as the stepping screen does when opened on a record of a later part.
            final SteppingResult deep = step(base, StepType.REFRESH, location(metaId, DEEP_PART, 5), null);
            sessionUuid = deep.getSessionUuid();
            assertThat(deep.getFoundLocation()).isEqualTo(location(metaId, DEEP_PART, 5));
            assertSameAsTruth(truth, deep);
            assertThat(capturedParts(sessionUuid, metaId))
                    .as("no part before the requested one was captured")
                    .isNotEmpty()
                    .allMatch(part -> part >= DEEP_PART);
            assertThat(steppingService.getBackboneLaunchCount()).isEqualTo(backbonesBefore + 1);

            // Forward across a part boundary: off the last record of part 29 onto the first of part 30.
            final SteppingResult lastOfDeepPart = step(base, StepType.REFRESH,
                    location(metaId, DEEP_PART, RECORDS_PER_PART - 1), sessionUuid);
            sessionUuid = lastOfDeepPart.getSessionUuid();
            final SteppingResult nextPart = step(base, StepType.FORWARD,
                    lastOfDeepPart.getFoundLocation(), sessionUuid);
            sessionUuid = nextPart.getSessionUuid();
            assertThat(nextPart.getFoundLocation()).isEqualTo(location(metaId, DEEP_PART + 1, 0));
            assertSameAsTruth(truth, nextPart);

            // Backward across a part boundary: off the first record of part 29 onto the last of part 28,
            // which captures part 28 on demand - and only part 28.
            final SteppingResult firstOfDeepPart = step(base, StepType.REFRESH,
                    location(metaId, DEEP_PART, 0), sessionUuid);
            sessionUuid = firstOfDeepPart.getSessionUuid();
            final SteppingResult previousPart = step(base, StepType.BACKWARD,
                    firstOfDeepPart.getFoundLocation(), sessionUuid);
            sessionUuid = previousPart.getSessionUuid();
            assertThat(previousPart.getFoundLocation())
                    .isEqualTo(location(metaId, DEEP_PART - 1, RECORDS_PER_PART - 1));
            assertSameAsTruth(truth, previousPart);
            assertThat(capturedParts(sessionUuid, metaId))
                    .as("stepping back captured the part before, and no earlier one")
                    .contains(DEEP_PART - 1)
                    .allMatch(part -> part >= DEEP_PART - 1);
            assertThat(steppingService.getBackboneLaunchCount()).isEqualTo(backbonesBefore + 2);

            // And back the other way: forward off the last record of part 28 onto part 29's first.
            final SteppingResult returned = step(base, StepType.FORWARD,
                    previousPart.getFoundLocation(), sessionUuid);
            sessionUuid = returned.getSessionUuid();
            assertThat(returned.getFoundLocation()).isEqualTo(location(metaId, DEEP_PART, 0));
            assertSameAsTruth(truth, returned);

            // FIRST is the stream's first record, not the first record of the lowest part captured.
            final SteppingResult first = step(base, StepType.FIRST, null, sessionUuid);
            sessionUuid = first.getSessionUuid();
            assertThat(first.getFoundLocation()).isEqualTo(location(metaId, 0, 0));
            assertSameAsTruth(truth, first);

            assertThat(steppingService.getFullSweepLaunchCount())
                    .as("every step was served off the backbone, never a full sweep")
                    .isEqualTo(fullSweepsBefore);
        } finally {
            terminate(base, sessionUuid);
            steppingService.deleteCaptureSession(truth.sessionId());
        }
    }

    @Test
    void lastAfterADeepStartIsTheStreamsLastRecord() {
        final long metaId = GeneratedEventStream.loadParts(store, FEED, 6, 5);
        final PipelineStepRequest base = requestFor(pipelineDoc(), metaId);
        String sessionUuid = null;
        try {
            final SteppingResult deep = step(base, StepType.REFRESH, location(metaId, 3, 2), null);
            sessionUuid = deep.getSessionUuid();
            assertThat(deep.getFoundLocation()).isEqualTo(location(metaId, 3, 2));

            final SteppingResult last = step(base, StepType.LAST, null, sessionUuid);
            sessionUuid = last.getSessionUuid();
            assertThat(last.getFoundLocation()).isEqualTo(location(metaId, 5, 4));

            // Stepping back from part 3's first record still lands on part 2's last.
            final SteppingResult backward = step(base, StepType.BACKWARD, location(metaId, 3, 0), sessionUuid);
            sessionUuid = backward.getSessionUuid();
            assertThat(backward.getFoundLocation()).isEqualTo(location(metaId, 2, 4));
        } finally {
            terminate(base, sessionUuid);
        }
    }

    /// `EventId` numbers events across the whole stream, so a count started at the first record of a part
    /// captured on its own is not the count processing gives. It must be served marked indicative, never as
    /// though the part's first record were the stream's.
    @Test
    void aCountStartedAtADeepPartIsMarkedIndicative() {
        final long metaId = GeneratedEventStream.loadParts(store, FEED, 4, 5);
        final PipelineStepRequest base = requestFor(withIdEnrichment(pipelineDoc()), metaId);
        String sessionUuid = null;
        try {
            final SteppingResult deep = step(base, StepType.REFRESH, location(metaId, 3, 0), null);
            sessionUuid = deep.getSessionUuid();
            assertThat(deep.getFoundLocation()).isEqualTo(location(metaId, 3, 0));
            assertThat(deep.getStepData().getElementData(COUNTER_ELEMENT_ID).isIndicativeCounts())
                    .as("part 3's first record is not the stream's first record")
                    .isTrue();

            // The control: the stream's true first record counts from zero exactly, so it is not marked.
            final SteppingResult first = step(base, StepType.FIRST, null, sessionUuid);
            sessionUuid = first.getSessionUuid();
            assertThat(first.getFoundLocation()).isEqualTo(location(metaId, 0, 0));
            final SharedElementData counted = first.getStepData().getElementData(COUNTER_ELEMENT_ID);
            assertThat(counted.isIndicativeCounts()).as("a count from the stream start is exact").isFalse();
            assertThat(eventIdOf(counted)).isEqualTo(1);
        } finally {
            terminate(base, sessionUuid);
        }
    }

    private SteppingResult step(final PipelineStepRequest base,
                                final StepType stepType,
                                final StepLocation location,
                                final String sessionUuid) {
        final SteppingResult result = steppingService.step(base.copy()
                .stepType(stepType)
                .stepLocation(location)
                .sessionUuid(sessionUuid)
                .build());
        assertThat(result.isFoundRecord())
                .as("%s from %s found a record (error: %s)", stepType, location, result.getGeneralErrors())
                .isTrue();
        return result;
    }

    // The parts the session's store holds any record of, under any fingerprint.
    private List<Long> capturedParts(final String sessionUuid, final long metaId) {
        return stepDataStoreManager.getOrCreateStore(sessionUuid, metaId).getPartIndices();
    }

    private void assertSameAsTruth(final SteppingCaptureResult truth, final SteppingResult served) {
        final StepLocation loc = served.getFoundLocation();
        final SharedStepData truthData = resolver.resolve(
                        truth.store(), loc.getMetaId(), truth.fingerprints(),
                        PipelineStepRequest.builder()
                                .stepType(StepType.REFRESH)
                                .stepLocation(loc)
                                .build())
                .orElseThrow(() -> new AssertionError("truth capture has no record at " + loc))
                .stepData();

        final SharedStepData servedData = served.getStepData();
        assertThat(servedData.getElementMap().keySet())
                .as("same element set at " + loc)
                .isEqualTo(truthData.getElementMap().keySet());
        for (final String elementId : truthData.getElementMap().keySet()) {
            final SharedElementData truthElement = truthData.getElementData(elementId);
            final SharedElementData servedElement = servedData.getElementData(elementId);
            assertThat(servedElement.getInput())
                    .as("input of %s at %s", elementId, loc)
                    .isEqualTo(truthElement.getInput());
            assertThat(servedElement.getOutput())
                    .as("output of %s at %s", elementId, loc)
                    .isEqualTo(truthElement.getOutput());
        }
    }

    private PipelineDoc pipelineDoc() {
        final DocRef pipelineRef = docFinder.findByName(PipelineDoc.TYPE, FEED).getFirst();
        return pipelineStore.readDocument(pipelineRef);
    }

    // An in-memory copy of the feed's pipeline with an ID enrichment filter below the translation, so there
    // is a counting element whose count runs across parts.
    private PipelineDoc withIdEnrichment(final PipelineDoc pipelineDoc) {
        final PipelineDataBuilder builder = new PipelineDataBuilder(pipelineDoc.getPipelineData());
        builder.addElement(PipelineDataUtil.createElement(
                COUNTER_ELEMENT_ID, "IdEnrichmentFilter", null, null));
        builder.addLink(PipelineDataUtil.createLink(COUNTER_PARENT_ID, COUNTER_ELEMENT_ID));
        return pipelineDoc.copy().pipelineData(builder.build()).build();
    }

    private long eventIdOf(final SharedElementData data) {
        final Matcher matcher = EVENT_ID.matcher(data.getOutput());
        assertThat(matcher.find())
                .as("output carries an EventId attribute - it was: " + data.getOutput())
                .isTrue();
        return Long.parseLong(matcher.group(1));
    }

    private static PipelineStepRequest requestFor(final PipelineDoc pipelineDoc, final long metaId) {
        return PipelineStepRequest.builder()
                .pipelineDoc(pipelineDoc)
                .criteria(new FindMetaCriteria(ExpressionOperator.builder()
                        .addIdTerm(MetaFields.ID, Condition.EQUALS, metaId)
                        .build()))
                .timeout(Long.MAX_VALUE)
                .build();
    }

    private static StepLocation location(final long metaId, final long part, final long record) {
        return new StepLocation(metaId, part, record);
    }

    private void terminate(final PipelineStepRequest base, final String sessionUuid) {
        if (sessionUuid != null) {
            steppingService.terminateStepping(base.copy().sessionUuid(sessionUuid).build());
        }
    }
}
