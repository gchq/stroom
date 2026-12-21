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

package stroom.mcp.impl.tools;

import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.AiConfig;
import stroom.ai.impl.AiSamplingConfig;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.sample.StroomInput;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.meta.shared.Meta;
import stroom.meta.shared.Status;
import stroom.security.api.SecurityContext;
import stroom.task.api.TaskContext;
import stroom.task.api.TaskContextFactory;
import stroom.task.api.TaskTerminatedException;
import stroom.task.shared.TaskId;
import stroom.util.json.JsonUtil;
import stroom.util.shared.ResultPage;
import stroom.util.shared.UserRef;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;

/// survey_feed reading streams on workers (ai.sampling.surveyWorkers): each read and split on a worker, as the
/// user, and merged in stream order, so the survey is the same as one read a stream at a time.
class TestSurveyFeedToolWorkers {

    private static final int STREAMS = 40;
    private static final UserRef USER = UserRef.builder().uuid("user-1").subjectId("alice").build();

    private final BuildWorld world = new BuildWorld();
    private final StreamReader streamReader = Mockito.mock(StreamReader.class);
    private final FeedNames feedNames = Mockito.mock(FeedNames.class);
    private final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
    private final AiAuditLog auditLog = Mockito.mock(AiAuditLog.class);
    private final BuildPlan plan = Mockito.mock(BuildPlan.class);
    private final SourceTypeRegistries registries = Mockito.mock(SourceTypeRegistries.class);
    // The threads each stream's head was read on, and whether as the user.
    private final Map<Long, String> readOn = new ConcurrentHashMap<>();
    private final Set<Long> readAsTheUser = ConcurrentHashMap.newKeySet();
    private final ThreadLocal<Boolean> asTheUser = ThreadLocal.withInitial(() -> false);

    TestSurveyFeedToolWorkers() {
        Mockito.when(plan.withNext(any(), any(), any())).thenAnswer(invocation -> invocation.getArgument(2));
        Mockito.when(world.documentAccess.canViewData()).thenReturn(true);
        Mockito.when(feedNames.resolve(anyString(), anyString(), any(), any()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        Mockito.when(streamReader.find(any(), anyInt(), anyBoolean())).thenReturn(ResultPage.empty());
        Mockito.when(registries.registry(any(), anyString())).thenReturn(Optional.empty());
        Mockito.when(securityContext.getUserRef()).thenReturn(USER);
        Mockito.when(securityContext.asUserResult(Mockito.eq(USER), any())).thenAnswer(invocation -> {
            asTheUser.set(true);
            try {
                return ((Supplier<?>) invocation.getArgument(1)).get();
            } finally {
                asTheUser.set(false);
            }
        });
        for (long id = 1; id <= STREAMS; id++) {
            final Meta meta = Meta.builder().id(id).feedName("APP-LOGS").typeName("Raw Events")
                    .status(Status.UNLOCKED).createMs(1_763_000_000_000L + id).build();
            Mockito.when(streamReader.meta(id)).thenReturn(meta);
        }
        Mockito.when(streamReader.readHead(anyLong(), anyInt(), anyInt())).thenAnswer(invocation -> {
            final long id = invocation.getArgument(0);
            readOn.put(id, Thread.currentThread().getName());
            if (asTheUser.get()) {
                readAsTheUser.add(id);
            }
            return new StreamReader.RawHead(mixedLines(id), false, 1);
        });
    }

    @Test
    void streamsReadOnWorkersGiveTheSurveyReadAStreamAtATime() {
        final String oneAtATime = survey(1);
        final String onWorkers = survey(4);

        assertThat(onWorkers).isEqualTo(oneAtATime);
        assertThat(JsonUtil.readValue(onWorkers, Map.class).get("records_read")).isEqualTo(STREAMS * 60);
    }

    @Test
    void streamsAfterTheFirstAreReadOnWorkersAsTheUser() {
        survey(4);

        // The first streams' heads are read on the call's own thread (to choose the kind fields, and the first to
        // tell the format); the rest on workers, as the user.
        final List<Long> onWorkers = readOn.entrySet().stream()
                .filter(entry -> entry.getValue().startsWith("Stroom AI survey reader"))
                .map(Map.Entry::getKey)
                .toList();
        assertThat(readOn.get(1L)).doesNotStartWith("Stroom AI survey reader");
        assertThat(onWorkers).hasSizeGreaterThan(STREAMS / 2);
        assertThat(readAsTheUser).containsAll(onWorkers);
    }

    @Test
    void oneWorkerReadsEveryStreamOnTheCallsThread() {
        survey(1);

        assertThat(readOn.values()).noneMatch(thread -> thread.startsWith("Stroom AI survey reader"));
    }

    @Test
    void theChatsStopEndsTheWorkersReadsAtOnceAndLeavesNoWorkerRunning() {
        // The call's thread must not wait on a worker's stream, deaf to the Stop.
        readsBlockFrom(10);
        final AtomicBoolean stop = new AtomicBoolean();
        stopAfter(Duration.ofMillis(500), () -> stop.set(true));
        final long start = System.nanoTime();

        assertThatThrownBy(() -> ToolDeadline.stoppable(stop::get, () -> survey(4)))
                .isInstanceOf(TaskTerminatedException.class);

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
        assertThat(surveyReaders()).isEmpty();
    }

    @Test
    void anInterruptEndsTheWorkersReadsAtOnceAndTheCallSaysItWasStopped() {
        readsBlockFrom(10);
        final Thread caller = Thread.currentThread();
        stopAfter(Duration.ofMillis(500), caller::interrupt);
        final long start = System.nanoTime();
        final ToolResult result;
        try {
            result = ShownFirst.execute(tool(4), call(), BuildToolCalls.context());
        } finally {
            Thread.interrupted();
        }

        assertThat(result.text()).isEqualTo("The survey was stopped: the call was cancelled.");
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
        // An interrupted reader can still be ending its last read as the call returns (seen under a loaded machine).
        assertThat(readersEndWithin(Duration.ofSeconds(2))).isTrue();
    }

    // Whether the survey's reader threads have all ended within the time given.
    private static boolean readersEndWithin(final Duration within) {
        final long until = System.nanoTime() + within.toNanos();
        while (!surveyReaders().isEmpty()) {
            if (System.nanoTime() > until) {
                return false;
            }
            try {
                Thread.sleep(20);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    @Test
    void separatorSentinelsAreChosenAsTheyWouldBeReadingAStreamAtATime() {
        // Two streams separating fields by US: the first holds US's own sentinel (␟) in a value, so it takes
        // another; read in turn, the second reads by the first's. Its worker finishing first must not change that.
        Mockito.when(streamReader.readHead(anyLong(), anyInt(), anyInt())).thenAnswer(invocation -> {
            final long id = invocation.getArgument(0);
            if (id == 11) {
                Thread.sleep(300);
            }
            return new StreamReader.RawHead(id == 11
                    ? usFields("x\u241Fy") // ␟, the Control Picture for US
                    : id == 12
                            ? usFields("plain")
                            : mixedLines(id), false, 1);
        });
        final List<Long> ids = LongStream.rangeClosed(1, 12).boxed().toList();
        final StroomInput.Sentinels oneAtATime = new StroomInput.Sentinels(Map.of());
        final StroomInput.Sentinels onWorkers = new StroomInput.Sentinels(Map.of());

        final String sequential = StroomInput.within(oneAtATime, () -> survey(1, ids));
        final String parallel = StroomInput.within(onWorkers, () -> survey(4, ids));

        assertThat(oneAtATime.chosen()).isNotEmpty();
        assertThat(onWorkers.chosen()).isEqualTo(oneAtATime.chosen());
        assertThat(parallel).isEqualTo(sequential);
    }

    @Test
    void theWorkersAreChildTasksOfTheCallsStroomTask() {
        final TaskContextFactory tasks = Mockito.mock(TaskContextFactory.class);
        final TaskContext callTask = Mockito.mock(TaskContext.class);
        Mockito.when(callTask.getTaskId()).thenReturn(TaskId.createTestTaskId());
        Mockito.when(tasks.current()).thenReturn(callTask);
        final List<String> children = new CopyOnWriteArrayList<>();
        Mockito.when(tasks.childContextResult(Mockito.eq(callTask), anyString(), any())).thenAnswer(invocation -> {
            children.add(invocation.getArgument(1));
            final Function<TaskContext, ?> work = invocation.getArgument(2);
            return (Supplier<?>) () -> work.apply(Mockito.mock(TaskContext.class));
        });
        final SurveyFeedTool tool = tool(4);
        tool.setTaskContextFactory(tasks);

        assertThat(ShownFirst.execute(tool, call(), BuildToolCalls.context()).isError()).isFalse();

        assertThat(children).hasSizeGreaterThan(STREAMS / 2).allMatch(name -> name.startsWith("Survey stream "));
    }

    @Test
    void outsideAStroomTaskTheWorkersAreNoTasks() {
        final TaskContextFactory tasks = Mockito.mock(TaskContextFactory.class);
        Mockito.when(tasks.current()).thenReturn(Mockito.mock(TaskContext.class));
        final SurveyFeedTool tool = tool(4);
        tool.setTaskContextFactory(tasks);

        assertThat(ShownFirst.execute(tool, call(), BuildToolCalls.context()).isError()).isFalse();

        Mockito.verify(tasks, Mockito.never()).childContextResult(any(), anyString(),
                Mockito.<Function<TaskContext, Object>>any());
    }

    // Reading a stream from the id on blocks until the reading thread is interrupted (or 30 s pass).
    private void readsBlockFrom(final long id) {
        Mockito.when(streamReader.readHead(anyLong(), anyInt(), anyInt())).thenAnswer(invocation -> {
            final long at = invocation.getArgument(0);
            if (at >= id) {
                Thread.sleep(30_000);
            }
            return new StreamReader.RawHead(mixedLines(at), false, 1);
        });
    }

    private static void stopAfter(final Duration delay, final Runnable stop) {
        final Thread stopper = new Thread(() -> {
            try {
                Thread.sleep(delay.toMillis());
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            stop.run();
        });
        stopper.setDaemon(true);
        stopper.start();
    }

    private static List<Thread> surveyReaders() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.getName().startsWith("Stroom AI survey reader") && thread.isAlive())
                .toList();
    }

    // Lines of three fields separated by US (the unit separator), one of them holding the value.
    private static String usFields(final String value) {
        final StringBuilder text = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            text.append("2026-12-01T10:00:").append(10 + i).append("Z\u001Flogin\u001F").append(value).append('\n');
        }
        return text.toString();
    }

    private String survey(final int workers) {
        final List<Long> ids = new ArrayList<>();
        for (long id = 1; id <= STREAMS; id++) {
            ids.add(id);
        }
        return survey(workers, ids);
    }

    private String survey(final int workers, final List<Long> ids) {
        final ToolResult result = ShownFirst.execute(tool(workers), BuildToolCalls.call(ToolName.SURVEY_FEED.id(),
                "{\"stream_ids\": " + ids + "}"), BuildToolCalls.context());
        assertThat(result.isError()).as(result.text()).isFalse();
        return result.text();
    }

    private SurveyFeedTool tool(final int workers) {
        final AiConfig config = Mockito.mock(AiConfig.class);
        Mockito.when(config.getSampling()).thenReturn(new AiSamplingConfig(null, null, workers));
        return new SurveyFeedTool(streamReader, feedNames, world.guard(),
                new SurveyDocuments(world.guard(), world.documentAccess, new DocumentWrites(world.documentAccess)),
                new Consent(() -> auditLog), new FewerStreams(securityContext), world.documentAccess, auditLog,
                registries, world::records, () -> plan, () -> config, securityContext);
    }

    private static ToolCall call() {
        final List<Long> ids = new ArrayList<>();
        for (long id = 1; id <= STREAMS; id++) {
            ids.add(id);
        }
        return BuildToolCalls.call(ToolName.SURVEY_FEED.id(), "{\"stream_ids\": " + ids + "}");
    }

    // A stream of log text and JSON lines, its kinds of event (the loggers' names, the log's words) varying from
    // stream to stream, some only in a few.
    private static String mixedLines(final long id) {
        final StringBuilder text = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            text.append("<13>Oct 11 22:14:").append(10 + i).append(" host").append(id).append(" app[42]: user=u")
                    .append(i).append(" action=").append(i % 3 == 0
                            ? "login"
                            : "logout").append('\n');
            text.append("2026-12-01 10:00:").append(10 + i).append(",123 INFO Step ").append(i).append(" of job ")
                    .append(id % 7).append(" done\n");
            text.append("{\"level\":\"INFO\",\"logger_name\":\"com.example.C").append((id * 3 + i) % 11)
                    .append("\",\"message\":\"m").append(i).append("\"}\n");
        }
        return text.toString();
    }
}
