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

package stroom.query.impl;

import stroom.cluster.lock.api.ClusterLockService;
import stroom.docref.DocRef;
import stroom.docstore.api.SavedQueryCheckStore;
import stroom.event.logging.api.DocumentEventLog;
import stroom.query.impl.StroomQLChecker.Finding;
import stroom.query.impl.StroomQLChecker.Fix;
import stroom.query.impl.StroomQLChecker.Report;
import stroom.query.impl.StroomQLChecker.Severity;
import stroom.query.shared.SavedQueryProblem;
import stroom.query.shared.SavedQueryProblem.Kind;
import stroom.query.shared.SavedQueryProblems;
import stroom.security.api.SecurityContext;
import stroom.task.api.ExecutorProvider;
import stroom.task.api.SimpleTaskContextFactory;
import stroom.task.api.TaskTerminatedException;
import stroom.util.json.JsonUtil;
import stroom.util.shared.UserRef;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TestSavedQueryProblemsService {

    private static final DocRef DASHBOARD = new DocRef("Dashboard", "dash-1", "Logins");
    private static final DocRef QUERY = new DocRef("Query", "query-1", "Hourly counts");
    private static final DocRef OTHER = new DocRef("Query", "query-2", "Other");

    private final MemoryStore store = new MemoryStore();
    private final AtomicLong clock = new AtomicLong(1_000_000L);
    private StroomQLChecker checker;
    private ClusterLockService clusterLockService;
    private DocumentEventLog documentEventLog;
    private SavedQueryProblemsService service;

    /// Runs the work at once, on the calling thread, as an administrator who gets the lock.
    @BeforeEach
    void setUp() {
        checker = Mockito.mock(StroomQLChecker.class);
        clusterLockService = Mockito.mock(ClusterLockService.class);
        Mockito.doAnswer(invocation -> {
            invocation.<Runnable>getArgument(1).run();
            return null;
        }).when(clusterLockService).tryLock(anyString(), any());
        documentEventLog = Mockito.mock(DocumentEventLog.class);
        service = service(Optional.of(store));
    }

    /// Nothing is shown as checked or running before a check.
    @Test
    void testNotChecked() {
        final SavedQueryProblems problems = service.get();

        assertThat(problems.getProblems()).isNull();
        assertThat(problems.isRunning()).isFalse();
        assertThat(problems.getError()).isNull();
    }

    /// A check keeps its fixes as rows that can be fixed and what it finds as errors and warnings, listed by kind,
    /// then type and name, with who checked, when and how long it took; nothing is running once it has ended.
    @Test
    void testRefreshKeepsWhatIsFound() {
        final Report report = new Report(
                List.of(new Fix(QUERY, null, "'day()'", "day()")),
                List.of(new Finding(DASHBOARD, "expression", Severity.WARNING, "May mean something else"),
                        new Finding(QUERY, null, Severity.ERROR, "Doesn't read")),
                true);
        when(checker.fix(eq(false), any(), any())).thenAnswer(invocation -> {
            clock.addAndGet(5_000L);
            return report;
        });

        service.refresh();

        final SavedQueryProblems problems = service.get();
        assertThat(problems.getProblems()).containsExactly(
                new SavedQueryProblem(Kind.FIX, QUERY, null, "'day()' becomes day()"),
                new SavedQueryProblem(Kind.ERROR, QUERY, null, "Doesn't read"),
                new SavedQueryProblem(Kind.WARNING, DASHBOARD, "expression", "May mean something else"));
        assertThat(problems.getCheckedBy()).isEqualTo("admin");
        assertThat(problems.getCheckedTimeMs()).isEqualTo(1_005_000L);
        assertThat(problems.getDurationMs()).isEqualTo(5_000L);
        assertThat(problems.isComplete()).isTrue();
        assertThat(problems.isRunning()).isFalse();
        assertThat(store.running).isNull();
    }

    /// Nothing more is started while a check or fix is running, and what is running is shown.
    @Test
    void testNothingStartedWhileRunning() {
        store.running = new SavedQueryCheckStore.RunningCheck("someone", 900_000L, "Checking", 990_000L);

        final SavedQueryProblems problems = service.refresh();

        verify(checker, never()).fix(anyBoolean(), any(), any());
        assertThat(problems.isRunning()).isTrue();
        assertThat(problems.getRunningBy()).isEqualTo("someone");
        assertThat(problems.getRunningInfo()).isEqualTo("Checking");
    }

    /// What is running is taken to have ended with its node when it hasn't noted what it is doing for a while.
    @Test
    void testStaleRunningIgnored() {
        store.running = new SavedQueryCheckStore.RunningCheck("someone", 0L, "Checking",
                clock.get() - SavedQueryProblemsService.STALE_MS);
        assertThat(service.get().isRunning()).isFalse();

        givenReport(false, new Report(List.of(), List.of(), true));
        service.refresh();

        verify(checker).fix(eq(false), any(), any());
    }

    /// Fixing chosen documents saves only theirs, replaces only their rows with what is found in them after the
    /// fix, and audits one event for each document fixed.
    @Test
    void testFixChosenDocuments() {
        keep(new SavedQueryProblem(Kind.FIX, QUERY, "a", "'x' becomes x"),
                new SavedQueryProblem(Kind.FIX, QUERY, "b", "'y' becomes y"),
                new SavedQueryProblem(Kind.FIX, OTHER, null, "'z' becomes z"));
        givenReport(true, new Report(
                List.of(new Fix(QUERY, "a", "'x'", "x"), new Fix(QUERY, "b", "'y'", "y")),
                List.of(new Finding(QUERY, "b", Severity.WARNING, "Still odd")),
                true));

        service.fix(List.of(QUERY));

        final ArgumentCaptor<Predicate<DocRef>> docs = predicateCaptor();
        verify(checker).fix(eq(true), docs.capture(), any());
        assertThat(docs.getValue().test(QUERY)).isTrue();
        assertThat(docs.getValue().test(OTHER)).isFalse();
        assertThat(service.get().getProblems()).containsExactly(
                new SavedQueryProblem(Kind.FIX, OTHER, null, "'z' becomes z"),
                new SavedQueryProblem(Kind.WARNING, QUERY, "b", "Still odd"));
        verify(documentEventLog).update(eq(QUERY), eq(QUERY), eq("SavedQueryFix"),
                eq("Fixed what is saved for StroomQL in Query 'Hourly counts': 2 fixes"), isNull());
        verify(documentEventLog, Mockito.times(1)).update(any(), any(), anyString(), anyString(), any());
    }

    /// Fixing everything saves every document's fixes and replaces every row, as a whole check does.
    @Test
    void testFixAll() {
        keep(new SavedQueryProblem(Kind.FIX, QUERY, null, "'x' becomes x"));
        givenReport(true, new Report(List.of(new Fix(QUERY, null, "'x'", "x")), List.of(), true));

        service.fixAll();

        final ArgumentCaptor<Predicate<DocRef>> docs = predicateCaptor();
        verify(checker).fix(eq(true), docs.capture(), any());
        assertThat(docs.getValue().test(OTHER)).isTrue();
        assertThat(service.get().getProblems()).isEmpty();
        assertThat(service.get().getCheckedTimeMs()).isNotNull();
        verify(documentEventLog).update(eq(QUERY), eq(QUERY), eq("SavedQueryFix"),
                eq("Fixed what is saved for StroomQL in Query 'Hourly counts': 1 fix"), isNull());
    }

    /// Nothing is fixed for an empty choice.
    @Test
    void testFixNothingChosen() {
        service.fix(List.of());

        verify(checker, never()).fix(anyBoolean(), any(), any());
    }

    /// When the fixes made at start-up hold the lock, nothing runs, what was kept stays, and the screen says why.
    @Test
    void testLockHeldElsewhere() {
        keep(new SavedQueryProblem(Kind.ERROR, QUERY, null, "Doesn't read"));
        Mockito.reset(clusterLockService);

        service.refresh();

        verify(checker, never()).fix(anyBoolean(), any(), any());
        final SavedQueryProblems problems = service.get();
        assertThat(problems.getProblems()).hasSize(1);
        assertThat(problems.getError()).contains("such as the fixes made at start-up, was running");
        assertThat(problems.isRunning()).isFalse();
    }

    /// A check that fails keeps what was found before, and says why it failed.
    @Test
    void testFailureKeepsLastResult() {
        keep(new SavedQueryProblem(Kind.ERROR, QUERY, null, "Doesn't read"));
        when(checker.fix(anyBoolean(), any(), any())).thenThrow(new IllegalStateException("Database gone"));

        service.refresh();

        final SavedQueryProblems problems = service.get();
        assertThat(problems.getProblems()).hasSize(1);
        assertThat(problems.getError()).isEqualTo("Checking failed: Database gone");
        assertThat(problems.isRunning()).isFalse();
    }

    /// A check stopped from Server Tasks keeps what was found before, and says it was stopped.
    @Test
    void testStoppedKeepsLastResult() {
        keep(new SavedQueryProblem(Kind.ERROR, QUERY, null, "Doesn't read"));
        when(checker.fix(anyBoolean(), any(), any())).thenThrow(new TaskTerminatedException());

        service.refresh();

        assertThat(service.get().getError()).contains("was stopped before it ended");
        assertThat(service.get().getProblems()).hasSize(1);
    }

    /// A fix stopped part way audits the documents it saved before the stop, and drops their fixes from the rows,
    /// keeping the rest.
    @Test
    void testStoppedFixAuditsWhatWasSaved() {
        keep(new SavedQueryProblem(Kind.FIX, QUERY, null, "'x' becomes x"),
                new SavedQueryProblem(Kind.FIX, OTHER, null, "'y' becomes y"));
        when(checker.fix(eq(true), any(), any())).thenThrow(new StroomQLChecker.Stopped(
                new Report(List.of(new Fix(QUERY, null, "'x'", "x")), List.of(), false)));

        service.fixAll();

        verify(documentEventLog).update(eq(QUERY), eq(QUERY), eq("SavedQueryFix"),
                eq("Fixed what is saved for StroomQL in Query 'Hourly counts': 1 fix"), isNull());
        final SavedQueryProblems problems = service.get();
        assertThat(problems.getProblems()).containsExactly(new SavedQueryProblem(Kind.FIX, OTHER, null,
                "'y' becomes y"));
        assertThat(problems.getError()).contains("was stopped").contains("fixes made in 1 document");
    }

    /// A fix merges its rows into what is kept when it ends, so a check of an import kept while it ran stays.
    @Test
    void testFixKeepsWhatChangedMeanwhile() {
        keep(new SavedQueryProblem(Kind.FIX, QUERY, null, "'x' becomes x"));
        when(checker.fix(eq(true), any(), any())).thenAnswer(invocation -> {
            // An import's check is kept while the fix runs.
            keep(new SavedQueryProblem(Kind.FIX, QUERY, null, "'x' becomes x"),
                    new SavedQueryProblem(Kind.ERROR, OTHER, null, "Imported and doesn't read"));
            return new Report(List.of(new Fix(QUERY, null, "'x'", "x")), List.of(), true);
        });

        service.fix(List.of(QUERY));

        assertThat(service.get().getProblems()).containsExactly(
                new SavedQueryProblem(Kind.ERROR, OTHER, null, "Imported and doesn't read"));
    }

    /// A document chosen that is null is left out, and nothing is started if none are left.
    @Test
    void testFixIgnoresBadChoices() {
        final List<DocRef> chosen = new ArrayList<>();
        chosen.add(null);

        service.fix(chosen);

        verify(checker, never()).fix(anyBoolean(), any(), any());
        assertThat(store.running).isNull();
    }

    /// Imports made while the check of an earlier one is queued are checked together, by one task.
    @Test
    void testImportsCheckedTogether() {
        keep();
        final List<Runnable> queued = new ArrayList<>();
        final SavedQueryProblemsService queuing = service(Optional.of(store), queued::add);
        givenReport(false, new Report(List.of(), List.of(), true));

        queuing.checkImported(Set.of(QUERY));
        queuing.checkImported(Set.of(OTHER));
        assertThat(queued).hasSize(1);
        queued.getFirst().run();

        final ArgumentCaptor<Predicate<DocRef>> docs = predicateCaptor();
        verify(checker).fix(eq(false), docs.capture(), any());
        assertThat(docs.getValue().test(QUERY)).isTrue();
        assertThat(docs.getValue().test(OTHER)).isTrue();

        // Once it has ended, the next import queues a check of its own.
        queuing.checkImported(Set.of(DASHBOARD));
        assertThat(queued).hasSize(2);
    }

    /// A check of imports that fails to start lets the next import queue one.
    @Test
    void testImportCheckQueuedAgainAfterFailure() {
        keep();
        final List<Runnable> queued = new ArrayList<>();
        final boolean[] fail = {true};
        final SavedQueryProblemsService queuing = service(Optional.of(store), runnable -> {
            if (fail[0]) {
                throw new IllegalStateException("Executor shut down");
            }
            queued.add(runnable);
        });

        assertThatThrownBy(() -> queuing.checkImported(Set.of(QUERY)))
                .hasMessage("Executor shut down");
        fail[0] = false;
        queuing.checkImported(Set.of(OTHER));

        assertThat(queued).hasSize(1);
    }

    /// What is being read is written for other nodes to show, but not more often than every two seconds.
    @Test
    void testProgressWritten() {
        final List<String> written = new ArrayList<>();
        store.onWriteRunning = running -> written.add(running.info());
        when(checker.fix(anyBoolean(), any(), any())).thenAnswer(invocation -> {
            final Consumer<String> progress = invocation.getArgument(2);
            clock.addAndGet(1_000L);
            progress.accept("Reading Query 'A', 1 parts read so far");
            clock.addAndGet(1_000L);
            progress.accept("Reading Query 'B', 2 parts read so far");
            clock.addAndGet(500L);
            progress.accept("Reading Query 'C', 3 parts read so far");
            return new Report(List.of(), List.of(), true);
        });

        service.refresh();

        // Noted when it starts, again when it runs, then at most every two seconds.
        assertThat(written).containsExactly(
                "Checking",
                "Checking",
                "Checking: Reading Query 'B', 2 parts read so far");
    }

    /// An import's documents are checked again once a check has been kept: their rows are replaced, the rest kept,
    /// and nothing is saved or noted as running.
    @Test
    void testImportChecked() {
        keep(new SavedQueryProblem(Kind.ERROR, QUERY, null, "Doesn't read"),
                new SavedQueryProblem(Kind.ERROR, OTHER, null, "Doesn't read either"));
        givenReport(false, new Report(List.of(new Fix(QUERY, null, "'x'", "x")), List.of(), true));
        store.onWriteRunning = running -> {
            throw new AssertionError("An import's check isn't noted as running");
        };

        service.checkImported(Set.of(QUERY));

        verify(checker).fix(eq(false), any(), any());
        verify(clusterLockService, never()).tryLock(anyString(), any());
        assertThat(service.get().getProblems()).containsExactly(
                new SavedQueryProblem(Kind.FIX, QUERY, null, "'x' becomes x"),
                new SavedQueryProblem(Kind.ERROR, OTHER, null, "Doesn't read either"));
    }

    /// An import isn't checked before a whole check has been kept, as its rows alone would look like one.
    @Test
    void testImportNotCheckedBeforeACheck() {
        service.checkImported(Set.of(QUERY));

        verify(checker, never()).fix(anyBoolean(), any(), any());
        assertThat(service.get().getProblems()).isNull();
    }

    /// Without a database to keep the result, nothing can be checked here, and the screen says so.
    @Test
    void testNoStore() {
        final SavedQueryProblemsService noStore = service(Optional.empty());

        assertThat(noStore.refresh().getError()).contains("no database");
        verify(checker, never()).fix(anyBoolean(), any(), any());
    }

    /// A row that is in both what was kept and what is found now is listed once, and rows of no document are
    /// kept when only some documents are replaced.
    @Test
    void testReplacedKeepsRowsOfNoDocument() {
        final SavedQueryProblem ofProvider = new SavedQueryProblem(Kind.ERROR, null, "Provider", "Couldn't read");
        final SavedQueryProblem ofQuery = new SavedQueryProblem(Kind.ERROR, QUERY, null, "Doesn't read");

        assertThat(SavedQueryProblemsService.replaced(List.of(ofProvider, ofQuery), QUERY::equals,
                List.of(ofProvider, ofQuery))).containsExactly(ofProvider, ofQuery);
        assertThat(SavedQueryProblemsService.replaced(null, QUERY::equals, List.of(ofQuery)))
                .containsExactly(ofQuery);
    }

    private SavedQueryProblemsService service(final Optional<SavedQueryCheckStore> optionalStore) {
        return service(optionalStore, Runnable::run);
    }

    private SavedQueryProblemsService service(final Optional<SavedQueryCheckStore> optionalStore,
                                              final Executor executor) {
        final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
        when(securityContext.getUserRef()).thenReturn(UserRef.builder().subjectId("admin").build());
        final ExecutorProvider executorProvider = Mockito.mock(ExecutorProvider.class);
        when(executorProvider.get()).thenReturn(executor);
        return new SavedQueryProblemsService(optionalStore, () -> checker, clusterLockService, securityContext,
                new SimpleTaskContextFactory(), executorProvider, documentEventLog, clock::get);
    }

    private void givenReport(final boolean save, final Report report) {
        when(checker.fix(eq(save), any(), any())).thenReturn(report);
    }

    private void keep(final SavedQueryProblem... problems) {
        store.result = JsonUtil.writeValueAsString(new SavedQueryProblems(List.of(problems), 1L, "admin", 1L, true,
                null, null, null, null));
    }

    @SuppressWarnings("unchecked")
    private static ArgumentCaptor<Predicate<DocRef>> predicateCaptor() {
        return ArgumentCaptor.forClass(Predicate.class);
    }

    // Keeps the result and what is running in memory.
    private static class MemoryStore implements SavedQueryCheckStore {

        private String result;
        private RunningCheck running;
        private Consumer<RunningCheck> onWriteRunning = running -> {
        };

        @Override
        public Optional<String> readResult() {
            return Optional.ofNullable(result);
        }

        @Override
        public void writeResult(final String result) {
            this.result = result;
        }

        @Override
        public Optional<RunningCheck> readRunning() {
            return Optional.ofNullable(running);
        }

        @Override
        public void updateResult(final UnaryOperator<String> update) {
            result = update.apply(result);
        }

        @Override
        public boolean claimRunning(final RunningCheck running, final long staleBeforeMs) {
            if (this.running != null && this.running.updateTimeMs() > staleBeforeMs) {
                return false;
            }
            onWriteRunning.accept(running);
            this.running = running;
            return true;
        }

        @Override
        public void updateRunning(final RunningCheck running) {
            if (this.running != null && this.running.startTimeMs() == running.startTimeMs()) {
                onWriteRunning.accept(running);
                this.running = running;
            }
        }

        @Override
        public void clearRunning(final long startTimeMs) {
            if (running != null && running.startTimeMs() == startTimeMs) {
                running = null;
            }
        }
    }
}
