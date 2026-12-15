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

package stroom.pipeline.stepping;

import stroom.meta.api.MetaService;
import stroom.pipeline.factory.PipelineDataHolder;
import stroom.pipeline.factory.PipelineDataHolderFactory;
import stroom.pipeline.factory.PipelineFactory.MidPipelineScope;
import stroom.pipeline.shared.SharedElementData;
import stroom.pipeline.shared.stepping.PipelineStepRequest;
import stroom.pipeline.shared.stepping.SharedStepData;
import stroom.pipeline.shared.stepping.StepLocation;
import stroom.pipeline.shared.stepping.StepType;
import stroom.pipeline.shared.stepping.SteppingResult;
import stroom.pipeline.stepping.capture.ReprocessDriver;
import stroom.pipeline.stepping.capture.StreamCaptureDriver;
import stroom.pipeline.stepping.capture.StreamSweep;
import stroom.pipeline.stepping.capture.StreamSweepTestUtil;
import stroom.pipeline.stepping.fingerprint.ElementFingerprinter;
import stroom.pipeline.stepping.fingerprint.ElementFingerprints;
import stroom.pipeline.stepping.read.SessionStepResolver;
import stroom.pipeline.stepping.read.SessionStepResolver.SessionStepResult;
import stroom.pipeline.stepping.read.StagePlanner.PlannerElement;
import stroom.pipeline.stepping.read.SteppableElements;
import stroom.pipeline.stepping.read.SteppingGraphBuilder.Graph;
import stroom.pipeline.stepping.session.SteppingSession;
import stroom.pipeline.stepping.session.SteppingSessionRegistry;
import stroom.pipeline.stepping.store.CapturedData;
import stroom.pipeline.stepping.store.CapturedElementData;
import stroom.pipeline.stepping.store.RecordRange;
import stroom.pipeline.stepping.store.StepDataStore;
import stroom.pipeline.stepping.store.StepDataStoreManager;
import stroom.pipeline.stepping.store.SteppingConfig;
import stroom.security.api.SecurityContext;
import stroom.security.shared.AppPermission;
import stroom.task.api.ExecutorProvider;
import stroom.task.api.TaskContext;
import stroom.task.api.TaskContextFactory;
import stroom.task.api.TaskManager;
import stroom.task.shared.TaskId;
import stroom.util.shared.ElementId;
import stroom.util.shared.PermissionException;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;

class TestSteppingService {

    private static final long META_ID = 123L;
    private static final String SESSION_ID = "session-1";
    // parser -> A, then A feeds both B and C.
    private static final Graph FORK = new Graph(
            List.of(new PlannerElement("parser", true),
                    new PlannerElement("A", false),
                    new PlannerElement("B", false),
                    new PlannerElement("C", false)),
            Map.of("parser", List.of(),
                    "A", List.of("parser"),
                    "B", List.of("A"),
                    "C", List.of("A")));


    private final TaskContextFactory taskContextFactory = Mockito.mock(TaskContextFactory.class);
    private final ReprocessDriver reprocessDriver = Mockito.mock(ReprocessDriver.class);
    private final ExecutorProvider executorProvider = Mockito.mock(ExecutorProvider.class);
    private final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
    private final TaskManager taskManager = Mockito.mock(TaskManager.class);
    private final StepDataStoreManager stepDataStoreManager = Mockito.mock(StepDataStoreManager.class);
    private final MetaService metaService = Mockito.mock(MetaService.class);
    private final PipelineDataHolderFactory pipelineDataHolderFactory = Mockito.mock(PipelineDataHolderFactory.class);
    private final SessionStepResolver sessionStepResolver = Mockito.mock(SessionStepResolver.class);
    private final SteppingSessionRegistry sessionRegistry = Mockito.mock(SteppingSessionRegistry.class);
    private final SteppingSession session = Mockito.mock(SteppingSession.class);
    private final SteppableElements steppableElements = Mockito.mock(SteppableElements.class);
    private final TaskContext producerTaskContext = Mockito.mock(TaskContext.class);
    private final TaskId producerTaskId = new TaskId("producer", null);

    // True only while code is running as the processing user.
    private final AtomicBoolean asProcessingUser = new AtomicBoolean(false);
    // Holds the producer task open so the synchronous wait for it times out.
    private final CountDownLatch releaseProducer = new CountDownLatch(1);

    private SteppingService steppingService;

    @BeforeEach
    void setUp() {
        Mockito.when(producerTaskContext.getTaskId()).thenReturn(producerTaskId);
        Mockito.when(stepDataStoreManager.getOrCreateStore(anyString(), anyLong()))
                .thenReturn(Mockito.mock(StepDataStore.class));

        // Mirror the real security context: asProcessingUser elevates for the duration of the runnable.
        Mockito.doAnswer(invocation -> {
            final Runnable runnable = invocation.getArgument(0);
            asProcessingUser.set(true);
            try {
                runnable.run();
            } finally {
                asProcessingUser.set(false);
            }
            return null;
        }).when(securityContext).asProcessingUser(any(Runnable.class));

        // Mirror TaskManagerImpl.terminate(), which demands MANAGE_TASKS_PERMISSION. A stepping user does
        // not have it; the processing user does.
        Mockito.doAnswer(invocation -> {
            if (!asProcessingUser.get()) {
                throw new PermissionException(null,
                        "User 'john.smith' does not have the required permissions (MANAGE_TASKS_PERMISSION)");
            }
            return null;
        }).when(taskManager).terminate(any(TaskId.class));

        Mockito.when(taskContextFactory.context(anyString(), any()))
                .thenAnswer(invocation -> {
                    final Consumer<TaskContext> work = invocation.getArgument(1);
                    return (Runnable) () -> work.accept(producerTaskContext);
                });

        // Run the producer on its own thread, but only return once it has published its task context, so
        // the caller's timed-out wait deterministically has a task to terminate.
        final CountDownLatch contextPublished = new CountDownLatch(1);
        Mockito.doAnswer(invocation -> {
            final TaskContext taskContext = invocation.getArgument(0);
            final StreamSweep sweep = invocation.getArgument(6);
            StreamSweepTestUtil.setTaskContext(sweep, taskContext);
            contextPublished.countDown();
            releaseProducer.await(10, TimeUnit.SECONDS);
            return null;
        }).when(reprocessDriver).reprocess(
                any(), any(), anyLong(), any(), any(), any(), any(), any(), any(), any());
        final Executor executor = command -> {
            new Thread(command).start();
            try {
                assertThat(contextPublished.await(10, TimeUnit.SECONDS)).isTrue();
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
            }
        };
        Mockito.when(executorProvider.get(any())).thenReturn(executor);

        steppingService = new SteppingService(
                taskContextFactory,
                () -> Mockito.mock(StreamCaptureDriver.class),
                () -> reprocessDriver,
                executorProvider,
                metaService,
                securityContext,
                taskManager,
                stepDataStoreManager,
                pipelineDataHolderFactory,
                Mockito.mock(ElementFingerprinter.class),
                Mockito.mock(SavedElementCode.class),
                SteppingConfig::new,
                sessionStepResolver,
                sessionRegistry,
                steppableElements);
    }

    @AfterEach
    void tearDown() {
        releaseProducer.countDown();
    }

    @Test
    void testTimedOutProducerIsTerminatedWithoutManageTasksPermission() {
        final PipelineStepRequest request = PipelineStepRequest.builder()
                .timeout(50L)
                .build();

        // Before the fix the producer's task was terminated as the stepping user, so the wait surfaced the
        // user's missing MANAGE_TASKS_PERMISSION instead of the timeout.
        assertThatThrownBy(() -> steppingService.reprocess(
                request,
                META_ID,
                "startElement",
                "upstreamElement",
                Mockito.mock(StepDataStore.class),
                Mockito.mock(ElementFingerprints.class),
                MidPipelineScope.ELEMENT_AND_DESCENDANTS))
                .isNotInstanceOf(PermissionException.class)
                .hasMessage("Timed out waiting for Stepping reprocess of stream " + META_ID);

        Mockito.verify(taskManager).terminate(producerTaskId);
        // The store of a failed reprocess must not be leaked.
        Mockito.verify(stepDataStoreManager).deleteSession(anyString());
    }

    @Test
    void testStepOnASessionClosedByStopIsIncomplete() {
        givenAStepCanReachTheResolver();
        // Stop closed the session while the step was waiting on it, so the resolver fails on the closed session.
        Mockito.when(session.isClosed()).thenReturn(true);
        Mockito.when(sessionStepResolver.resolve(any(), any(), any(), anyLong()))
                .thenThrow(new IllegalStateException("Stepping session " + SESSION_ID + " has been closed"));

        final SteppingResult result = steppingService.step(stepRequest());

        assertThat(result.isComplete()).isFalse();
        assertThat(result.isFoundRecord()).isFalse();
        assertThat(result.getGeneralErrors()).isEmpty();
        assertThat(result.getSessionUuid()).isEqualTo(SESSION_ID);
    }

    @Test
    void testCaptureErrorOnASessionClosedByStopIsIncomplete() {
        givenAStepCanReachTheResolver();
        // Stop terminated the capture, which reports the termination as its error.
        Mockito.when(session.isClosed()).thenReturn(true);
        Mockito.when(sessionStepResolver.resolve(any(), any(), any(), anyLong()))
                .thenReturn(captureError("Capture of stream " + META_ID + " was terminated"));

        final SteppingResult result = steppingService.step(stepRequest());

        assertThat(result.isComplete()).isFalse();
        assertThat(result.getGeneralErrors()).isEmpty();
    }

    @Test
    void testCaptureErrorOnAnOpenSessionIsReported() {
        givenAStepCanReachTheResolver();
        Mockito.when(session.isClosed()).thenReturn(false);
        Mockito.when(sessionStepResolver.resolve(any(), any(), any(), anyLong()))
                .thenReturn(captureError("Unable to create pipeline for stepping capture"));

        final SteppingResult result = steppingService.step(stepRequest());

        assertThat(result.isComplete()).isTrue();
        assertThat(result.isFoundRecord()).isFalse();
        assertThat(result.getGeneralErrors()).containsExactly("Unable to create pipeline for stepping capture");
    }

    @Test
    void testAFoundRecordMarksASteppableElementWithNoDataAsNotProduced() {
        givenAStepCanReachTheResolver();
        Mockito.when(steppableElements.in(any())).thenReturn(Set.of("parser", "xslt"));
        final SharedElementData parserData = new SharedElementData("in", "out", null, false, false, true);
        Mockito.when(sessionStepResolver.resolve(any(), any(), any(), anyLong()))
                .thenReturn(found(Map.of("parser", parserData)));

        final SharedStepData stepData = steppingService.step(stepRequest()).getStepData();

        assertThat(stepData.getElementMap()).containsOnlyKeys("parser", "xslt");
        assertThat(stepData.getElementData("parser")).isSameAs(parserData);
        assertThat(stepData.getElementData("xslt").isProduced())
                .as("a steppable element the store holds nothing for was never produced")
                .isFalse();
    }

    @Test
    void testAFoundRecordWithEveryElementProducedIsUnchanged() {
        givenAStepCanReachTheResolver();
        Mockito.when(steppableElements.in(any())).thenReturn(Set.of("parser"));
        final SharedElementData empty = new SharedElementData(null, null, null, false, false, false);
        Mockito.when(sessionStepResolver.resolve(any(), any(), any(), anyLong()))
                .thenReturn(found(Map.of("parser", empty)));

        final SharedStepData stepData = steppingService.step(stepRequest()).getStepData();

        assertThat(stepData.getElementMap()).containsOnlyKeys("parser");
        assertThat(stepData.getElementData("parser").isProduced())
                .as("an element that ran and produced nothing was still produced")
                .isTrue();
    }

    @Test
    void testAStepThatFoundNoRecordIsNotMarked() {
        givenAStepCanReachTheResolver();
        Mockito.when(steppableElements.in(any())).thenReturn(Set.of("parser", "xslt"));
        // A pipeline that failed to start: no record, only the startup errors of the element that raised them.
        final SharedStepData startupErrors = new SharedStepData(null, Map.of(
                "parser", new SharedElementData(null, null, null, false, false, false)));
        Mockito.when(sessionStepResolver.resolve(any(), any(), any(), anyLong()))
                .thenReturn(new SessionStepResult(false, true, null, startupErrors, null, "failed", false));

        final SteppingResult result = steppingService.step(stepRequest());

        assertThat(result.getStepData().getElementMap()).containsOnlyKeys("parser");
        assertThat(result.getStepData().getElementData("parser").isProduced()).isTrue();
    }

    @Test
    void testStepFailingOnAnOpenSessionStillFails() {
        givenAStepCanReachTheResolver();
        Mockito.when(session.isClosed()).thenReturn(false);
        Mockito.when(sessionStepResolver.resolve(any(), any(), any(), anyLong()))
                .thenThrow(new IllegalStateException("boom"));

        assertThatThrownBy(() -> steppingService.step(stepRequest()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("boom");
    }

    @Test
    void testAnElementWithNoFingerprintBelowTheStartDoesNotBlockAStoreAnswer(@TempDir final Path dir) {
        // "unconfigured" sits below the start but has no fingerprint, so a reprocess never writes it: it
        // has nothing to hold, and must not stop the store answering records the start and "writer" hold.
        final StepDataStore store = storeHolding(dir, 0, 4, "start", "writer");
        final ElementFingerprints fingerprints = fingerprints("start", "writer");

        final StreamSweep answered = steppingService.satisfiedFromStore(META_ID, store,
                List.of("start", "unconfigured", "writer"), fingerprints, new RecordRange(0L, 2L, 4L));

        assertThat(answered).isNotNull();
        assertThat(answered.getDemand()).isEqualTo(new RecordRange(0L, 2L, 4L));
    }

    @Test
    void testAStartWithNoFingerprintIsNeverAnsweredFromTheStore(@TempDir final Path dir) {
        final StepDataStore store = storeHolding(dir, 0, 4, "writer");

        assertThat(steppingService.satisfiedFromStore(META_ID, store, List.of("start", "writer"),
                fingerprints("writer"), new RecordRange(0L, 2L, 4L)))
                .isNull();
    }

    @Test
    void testAnElementBelowTheStartMissingARecordBlocksAStoreAnswer(@TempDir final Path dir) {
        // "writer" holds records 0..3 only, so the window 2..4 is not answered.
        final StepDataStore store = storeHolding(dir, 0, 4, "start");
        putRecords(store, 0, 3, "writer");

        assertThat(steppingService.satisfiedFromStore(META_ID, store, List.of("start", "writer"),
                fingerprints("start", "writer"), new RecordRange(0L, 2L, 4L)))
                .isNull();
    }

    @Test
    void testAnEditBelowAnElementThatHoldsTheRecordReprocessesFromIt(@TempDir final Path dir) {
        // Only B is edited, and A holds record 4: re-run B alone, fed from A.
        final StepDataStore store = forkStore(dir);

        final SteppingService.Plan plan = steppingService.planFor(FORK, store,
                forkFingerprints("fp-B-edited", "fp-C"), new RecordRange(0L, 4L, 4L), true);

        assertThat(plan.decision().startElementId()).isEqualTo("B");
        assertThat(plan.decision().upstreamElementId()).isEqualTo("A");
        assertThat(plan.forSpanOnly()).isTrue();
    }

    @Test
    void testEditsEitherSideOfAForkReprocessFromAboveItOnceTheCaptureHasCompleted(@TempDir final Path dir) {
        // B and C are both edited. Against record 4, A is reused and there are two entries (B and C), which
        // cannot be reprocessed. Against the whole stream A, which holds only records 0..5, is re-run too:
        // one entry, fed from the parser - a reprocess, not a full sweep from source.
        final StepDataStore store = forkStore(dir);
        final ElementFingerprints bothEdited = forkFingerprints("fp-B-edited", "fp-C-edited");

        final SteppingService.Plan plan = steppingService.planFor(FORK, store, bothEdited,
                new RecordRange(0L, 4L, 4L), true);

        assertThat(plan.decision().fullSweep()).isFalse();
        assertThat(plan.decision().startElementId()).isEqualTo("A");
        assertThat(plan.decision().upstreamElementId()).isEqualTo("parser");
        assertThat(plan.forSpanOnly())
                .as("the plan was made against the whole stream")
                .isFalse();
    }

    @Test
    void testEditsEitherSideOfAForkNeedAFullSweepWhileTheCaptureIsRunning(@TempDir final Path dir) {
        // Without a completed capture, a plan against the whole stream is not safe to reprocess from.
        final StepDataStore store = forkStore(dir);

        final SteppingService.Plan plan = steppingService.planFor(FORK, store,
                forkFingerprints("fp-B-edited", "fp-C-edited"), new RecordRange(0L, 4L, 4L), false);

        assertThat(plan.decision().fullSweep()).isTrue();
    }

    @Test
    void testStartAndBelowFindsElementsListedBeforeTheirParent() {
        // The graph lists the edited element before the element above it, as it can for a real pipeline.
        final Graph graph = new Graph(
                List.of(new PlannerElement("writer", false),
                        new PlannerElement("edited", false),
                        new PlannerElement("middle", false),
                        new PlannerElement("start", false),
                        new PlannerElement("parser", true)),
                Map.of("writer", List.of("edited"),
                        "edited", List.of("middle"),
                        "middle", List.of("start"),
                        "start", List.of("parser"),
                        "parser", List.of()));

        assertThat(SteppingService.startAndBelow(graph, "start"))
                .containsExactlyInAnyOrder("start", "middle", "edited", "writer")
                .first()
                .isEqualTo("start");
    }

    @Test
    void testAStepNamingItsRecordWaitsOnlyOnAProducerMakingThatRecord() {
        // A producer making records 5..14 overlaps the window 0..9 of a step to record 0, but does not make
        // record 0. Waiting on it would serve record 5 and skip records 0..4.
        final RecordRange producing = new RecordRange(0L, 5L, 14L);
        final RecordRange window = new RecordRange(0L, 0L, 9L);

        assertThat(SteppingService.answers(producing, new StepLocation(META_ID, 0L, 0L), window)).isFalse();
        assertThat(SteppingService.answers(producing, new StepLocation(META_ID, 0L, 5L), window)).isTrue();
        assertThat(SteppingService.answers(producing, new StepLocation(META_ID, 0L, 14L), window)).isTrue();
        assertThat(SteppingService.answers(producing, new StepLocation(META_ID, 0L, 15L), window)).isFalse();
        assertThat(SteppingService.answers(producing, new StepLocation(META_ID, 1L, 7L), window)).isFalse();
        assertThat(SteppingService.answers(null, new StepLocation(META_ID, 0L, 7L), window)).isFalse();
    }

    @Test
    void testAStepLaunchesOnlyTheRecordsNoRunningProducerIsMaking() {
        final RecordRange producing = new RecordRange(0L, 5L, 14L);

        assertThat(SteppingService.gapBeside(
                new RecordRange(0L, 0L, 9L), new StepLocation(META_ID, 0L, 0L), producing))
                .as("a forward window running into the producer stops before it")
                .isEqualTo(new RecordRange(0L, 0L, 4L));
        assertThat(SteppingService.gapBeside(
                new RecordRange(0L, 10L, 19L), new StepLocation(META_ID, 0L, 19L), producing))
                .as("a backward window running into the producer starts after it")
                .isEqualTo(new RecordRange(0L, 15L, 19L));
        assertThat(SteppingService.gapBeside(
                new RecordRange(0L, 20L, 29L), new StepLocation(META_ID, 0L, 20L), producing))
                .as("a window clear of the producer is unchanged")
                .isEqualTo(new RecordRange(0L, 20L, 29L));
        assertThat(SteppingService.gapBeside(
                new RecordRange(1L, 0L, 9L), new StepLocation(META_ID, 1L, 0L), producing))
                .as("a producer in another part is no concern")
                .isEqualTo(new RecordRange(1L, 0L, 9L));
        assertThat(SteppingService.gapBeside(
                new RecordRange(0L, 0L, 9L), new StepLocation(META_ID, 0L, 0L), null))
                .isEqualTo(new RecordRange(0L, 0L, 9L));
    }

    @Test
    void testAStepToARecordNoProducerMakesLaunchesTheGapBeforeIt() {
        // A FIRST (target record 0, window 0..9) while a producer makes records 5..14: it must not wait on
        // that producer, which would serve record 5, and must not make 5..9 a second time.
        final StreamSweep making5to14 = onDemandProducer(new RecordRange(0L, 5L, 14L));

        final SteppingService.RunningCheck check = SteppingService.checkRunning(
                List.of(making5to14), new StepLocation(META_ID, 0L, 0L), new RecordRange(0L, 0L, 9L));

        assertThat(check.waitOn()).isNull();
        assertThat(check.launch()).isEqualTo(new RecordRange(0L, 0L, 4L));
    }

    @Test
    void testAStepToARecordAProducerMakesWaitsOnIt() {
        final StreamSweep making5to14 = onDemandProducer(new RecordRange(0L, 5L, 14L));

        final SteppingService.RunningCheck check = SteppingService.checkRunning(
                List.of(onDemandProducer(new RecordRange(0L, 20L, 29L)), making5to14),
                new StepLocation(META_ID, 0L, 7L), new RecordRange(0L, 7L, 16L));

        assertThat(check.waitOn()).isSameAs(making5to14);
    }

    @Test
    void testAStepLaunchesBetweenTheProducersEitherSideOfIt() {
        final SteppingService.RunningCheck check = SteppingService.checkRunning(
                List.of(onDemandProducer(new RecordRange(0L, 0L, 3L)),
                        onDemandProducer(new RecordRange(0L, 8L, 20L))),
                new StepLocation(META_ID, 0L, 5L), new RecordRange(0L, 2L, 11L));

        assertThat(check.waitOn()).isNull();
        assertThat(check.launch()).isEqualTo(new RecordRange(0L, 4L, 7L));
    }

    @Test
    void testAStepIgnoresAProducerThatIsNotOnDemand() {
        // A whole-stream capture is not a bounded materialisation; waiting on it is the frontier's business.
        final StreamSweep capture = new StreamSweep(META_ID, Mockito.mock(StepDataStore.class));
        capture.setDemand(new RecordRange(0L, 0L, 9L));

        final SteppingService.RunningCheck check = SteppingService.checkRunning(
                List.of(capture), new StepLocation(META_ID, 0L, 0L), new RecordRange(0L, 0L, 9L));

        assertThat(check.waitOn()).isNull();
        assertThat(check.launch()).isEqualTo(new RecordRange(0L, 0L, 9L));
    }

    @Test
    void testAFilteredScanWaitsOnAProducerOverlappingItsWindow() {
        final StreamSweep making5to14 = onDemandProducer(new RecordRange(0L, 5L, 14L));

        final SteppingService.RunningCheck check = SteppingService.checkRunning(
                List.of(making5to14), null, new RecordRange(0L, 0L, 9L));

        assertThat(check.waitOn()).isSameAs(making5to14);
    }

    @Test
    void testAStepNamingNoRecordWaitsOnAnyOverlappingProducer() {
        // A filtered scan cannot name its record, and its window slides past the running producer's demand
        // on every poll; it waits on any producer making some of its window.
        final RecordRange producing = new RecordRange(0L, 5L, 14L);

        assertThat(SteppingService.answers(producing, null, new RecordRange(0L, 0L, 9L))).isTrue();
        assertThat(SteppingService.answers(producing, null, new RecordRange(0L, 14L, 20L))).isTrue();
        assertThat(SteppingService.answers(producing, null, new RecordRange(0L, 15L, 20L))).isFalse();
        assertThat(SteppingService.answers(producing, null, new RecordRange(1L, 5L, 14L))).isFalse();
        assertThat(SteppingService.answers(null, null, new RecordRange(0L, 0L, 9L))).isFalse();
    }

    // The parser holds the whole stream, records 0..9. A, B and C hold records 0..5, which were visited
    // before the edit.
    private static StepDataStore forkStore(final Path dir) {
        final StepDataStore store = storeHolding(dir, 0, 5, "parser", "A", "B", "C");
        putRecords(store, 6, 9, "parser");
        return store;
    }

    private static ElementFingerprints forkFingerprints(final String bFingerprint, final String cFingerprint) {
        final Map<String, String> fingerprints = Map.of(
                "parser", "fp-parser",
                "A", "fp-A",
                "B", bFingerprint,
                "C", cFingerprint);
        return new ElementFingerprints(fingerprints, fingerprints);
    }

    // A store holding records first..last for each of the elements, each under its own fingerprint.
    private static StepDataStore storeHolding(final Path dir,
                                              final long first,
                                              final long last,
                                              final String... elementIds) {
        final StepDataStore store = new StepDataStore(dir.resolve("store"), new SteppingConfig());
        putRecords(store, first, last, elementIds);
        return store;
    }

    private static void putRecords(final StepDataStore store,
                                   final long first,
                                   final long last,
                                   final String... elementIds) {
        for (long record = first; record <= last; record++) {
            final List<StepDataStore.ElementRecord> elements = new ArrayList<>();
            for (final String elementId : elementIds) {
                elements.add(new StepDataStore.ElementRecord(new ElementId(elementId), "fp-" + elementId,
                        new CapturedElementData(null, CapturedData.text(elementId + record), false, false,
                                true, null)));
            }
            store.putRecord(new StepLocation(META_ID, 0L, record), elements);
        }
    }

    // Fingerprints for the elements, matching what storeHolding writes them under.
    private static ElementFingerprints fingerprints(final String... elementIds) {
        final Map<String, String> fingerprints = new HashMap<>();
        for (final String elementId : elementIds) {
            fingerprints.put(elementId, "fp-" + elementId);
        }
        return new ElementFingerprints(fingerprints, fingerprints);
    }

    private static StreamSweep onDemandProducer(final RecordRange demand) {
        final StreamSweep producer = new StreamSweep(META_ID, Mockito.mock(StepDataStore.class));
        producer.markOnDemand();
        producer.setDemand(demand);
        return producer;
    }

    // Let step() run as far as resolving the step against a mocked session.
    @SuppressWarnings("unchecked")
    private void givenAStepCanReachTheResolver() {
        Mockito.when(securityContext.secureResult(any(AppPermission.class), any(Supplier.class)))
                .thenAnswer(invocation -> ((Supplier<?>) invocation.getArgument(1)).get());
        Mockito.when(securityContext.useAsReadResult(any(Supplier.class)))
                .thenAnswer(invocation -> ((Supplier<?>) invocation.getArgument(0)).get());
        Mockito.when(metaService.find(any())).thenReturn(ResultPage.empty());
        Mockito.when(pipelineDataHolderFactory.create(any())).thenReturn(Mockito.mock(PipelineDataHolder.class));
        Mockito.when(session.getSessionId()).thenReturn(SESSION_ID);
        Mockito.when(session.getStreamIdList()).thenReturn(List.of(META_ID));
        Mockito.when(sessionRegistry.getOrCreate(any(), any(), any(), any())).thenReturn(session);
    }

    // A step that found record 0 of the stream, with the given element data.
    private static SessionStepResult found(final Map<String, SharedElementData> elementMap) {
        final StepLocation location = new StepLocation(META_ID, 0L, 0L);
        return new SessionStepResult(
                true,
                true,
                location,
                new SharedStepData(null, elementMap),
                null,
                null,
                false);
    }

    // A completed step whose capture failed with the given message.
    private static SessionStepResult captureError(final String message) {
        return new SessionStepResult(false, true, null, null, null, message, false);
    }

    private PipelineStepRequest stepRequest() {
        return PipelineStepRequest.builder()
                .stepType(StepType.FORWARD)
                .sessionUuid(SESSION_ID)
                .timeout(40L)
                .build();
    }
}
