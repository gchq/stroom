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
import stroom.meta.shared.FindMetaCriteria;
import stroom.meta.shared.Meta;
import stroom.pipeline.factory.PipelineDataHolder;
import stroom.pipeline.factory.PipelineDataHolderFactory;
import stroom.pipeline.factory.PipelineFactory.MidPipelineScope;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.stepping.PipelineStepRequest;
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
import stroom.pipeline.stepping.store.StepDataStore;
import stroom.pipeline.stepping.store.StepDataStoreManager;
import stroom.pipeline.stepping.store.SteppingConfig;
import stroom.security.api.SecurityContext;
import stroom.security.api.UserIdentity;
import stroom.security.shared.AppPermission;
import stroom.task.api.ExecutorProvider;
import stroom.task.api.TaskContext;
import stroom.task.api.TaskContextFactory;
import stroom.task.api.TaskManager;
import stroom.task.shared.TaskId;
import stroom.util.shared.PermissionException;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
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
                Mockito.mock(SteppableElements.class));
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

    /// A stepping session made for a step that fails is ended: its id never reaches the client, so nothing else
    /// could end it, and it would hold its capture until it went idle.
    @Nested
    class WhenAStepFails {

        private final UserIdentity user = Mockito.mock(UserIdentity.class);
        private final MetaService metaService = Mockito.mock(MetaService.class);
        private final SessionStepResolver resolver = Mockito.mock(SessionStepResolver.class);
        private final SteppingSessionRegistry registry = Mockito.mock(SteppingSessionRegistry.class);
        private final SteppingSession session = Mockito.mock(SteppingSession.class);
        private final SecurityContext stepSecurityContext = Mockito.mock(SecurityContext.class);
        private SteppingService service;

        @BeforeEach
        void setUp() {
            Mockito.when(stepSecurityContext.secureResult(Mockito.any(AppPermission.class),
                            Mockito.<Supplier<Object>>any()))
                    .thenAnswer(invocation -> invocation.<Supplier<?>>getArgument(1).get());
            Mockito.when(stepSecurityContext.useAsReadResult(Mockito.<Supplier<Object>>any()))
                    .thenAnswer(invocation -> invocation.<Supplier<?>>getArgument(0).get());
            Mockito.when(stepSecurityContext.getUserIdentity()).thenReturn(user);
            Mockito.when(metaService.find(Mockito.any(FindMetaCriteria.class)))
                    .thenReturn(new ResultPage<>(List.of(Meta.builder().id(5L).build())));
            Mockito.when(registry.getOrCreate(Mockito.eq(user), Mockito.any(), Mockito.eq(List.of(5L)),
                            Mockito.any()))
                    .thenReturn(session);
            Mockito.when(resolver.resolve(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyLong()))
                    .thenThrow(new IllegalStateException("The pipeline could not be built"));
            service = new SteppingService(Mockito.mock(TaskContextFactory.class),
                    () -> Mockito.mock(StreamCaptureDriver.class), () -> Mockito.mock(ReprocessDriver.class),
                    Mockito.mock(ExecutorProvider.class), metaService, stepSecurityContext,
                    Mockito.mock(TaskManager.class), Mockito.mock(StepDataStoreManager.class),
                    Mockito.mock(PipelineDataHolderFactory.class, Mockito.RETURNS_DEEP_STUBS),
                    Mockito.mock(ElementFingerprinter.class), Mockito.mock(SavedElementCode.class),
                    SteppingConfig::new, resolver, registry, Mockito.mock(SteppableElements.class));
        }

        @Test
        void testASessionMadeForAStepThatFailsIsEnded() {
            // Seen in review: the agent's tools never learnt such a session's id, so they couldn't end it.
            Mockito.when(session.getSessionId()).thenReturn("made-for-this-step");

            assertThatThrownBy(() -> service.step(request(null))).hasMessage("The pipeline could not be built");

            Mockito.verify(registry).terminate(user, "made-for-this-step");
        }

        @Test
        void testTheClientsOwnSessionIsKeptWhenAStepFails() {
            // A session the client already holds may step again: a failed step doesn't end it.
            Mockito.when(session.getSessionId()).thenReturn("the-clients");

            assertThatThrownBy(() -> service.step(request("the-clients"))).isInstanceOf(IllegalStateException.class);

            Mockito.verify(registry, Mockito.never()).terminate(Mockito.any(), Mockito.any());
        }

        private static PipelineStepRequest request(final String sessionUuid) {
            return PipelineStepRequest.builder()
                    .sessionUuid(sessionUuid)
                    .criteria(new FindMetaCriteria())
                    .stepType(StepType.FIRST)
                    .pipelineDoc(PipelineDoc.builder().uuid("pipeline").name("Pipeline").build())
                    .stepSize(1)
                    .timeout(100L)
                    .build();
        }
    }
}
