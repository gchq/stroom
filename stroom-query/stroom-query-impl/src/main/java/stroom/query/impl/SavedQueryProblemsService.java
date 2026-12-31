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
import stroom.docstore.api.SavedQueryCheckStore.RunningCheck;
import stroom.event.logging.api.DocumentEventLog;
import stroom.query.impl.StroomQLChecker.Finding;
import stroom.query.impl.StroomQLChecker.Fix;
import stroom.query.impl.StroomQLChecker.Report;
import stroom.query.impl.StroomQLChecker.Severity;
import stroom.query.impl.StroomQLChecker.Stopped;
import stroom.query.shared.SavedQueryProblem;
import stroom.query.shared.SavedQueryProblem.Kind;
import stroom.query.shared.SavedQueryProblems;
import stroom.security.api.SecurityContext;
import stroom.task.api.ExecutorProvider;
import stroom.task.api.TaskContext;
import stroom.task.api.TaskContextFactory;
import stroom.task.api.TaskTerminatedException;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.UserRef;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/// Runs the check of what is saved for StroomQL, and its fixes, for the Saved Query Problems screen, and keeps what
/// the last check found. A check or fix runs as a server task, under the lock the fixes made at start-up hold, so
/// that no two run at once on any node; what it is doing is kept with the result, so that every node shows it.
/// After an import, the documents it read are checked again, if a check has been kept.
@Singleton
public class SavedQueryProblemsService {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(SavedQueryProblemsService.class);

    /// The name of the lock that a check or fix holds: the same as the fixes made at start-up, so that the two
    /// never run at once.
    static final String LOCK_NAME = StroomQLFixStartup.TASK_NAME;

    /// How long a check or fix that is running may go without noting what it is doing before it is taken to have
    /// ended with its node.
    static final long STALE_MS = 60_000L;

    // How often, at most, what a check or fix is doing is written for other nodes to show.
    private static final long INFO_INTERVAL_MS = 2_000L;

    // The kind of audit event each fixed document gets.
    private static final String FIX_EVENT_TYPE = "SavedQueryFix";

    private final Optional<SavedQueryCheckStore> store;
    private final Provider<StroomQLChecker> checkerProvider;
    private final ClusterLockService clusterLockService;
    private final SecurityContext securityContext;
    private final TaskContextFactory taskContextFactory;
    private final ExecutorProvider executorProvider;
    private final DocumentEventLog documentEventLog;
    private final LongSupplier clock;
    // The documents imported that are yet to be checked, and whether a check of them is queued or running, so
    // that imports made one after another are checked together, by one task at a time.
    private final Set<DocRef> importedToCheck = new HashSet<>();
    private boolean importCheckQueued;

    /// @param store              Keeps the result and what is running, if there is a database to keep them.
    /// @param checkerProvider    The checker, which checks and fixes.
    /// @param clusterLockService The lock, so that one check or fix runs at once.
    /// @param securityContext    Tells who asks.
    /// @param taskContextFactory Runs a check or fix as a server task.
    /// @param executorProvider   Runs a check or fix on another thread.
    /// @param documentEventLog   Audits each document fixed.
    @Inject
    SavedQueryProblemsService(final Optional<SavedQueryCheckStore> store,
                              final Provider<StroomQLChecker> checkerProvider,
                              final ClusterLockService clusterLockService,
                              final SecurityContext securityContext,
                              final TaskContextFactory taskContextFactory,
                              final ExecutorProvider executorProvider,
                              final DocumentEventLog documentEventLog) {
        this(store, checkerProvider, clusterLockService, securityContext, taskContextFactory, executorProvider,
                documentEventLog, System::currentTimeMillis);
    }

    /// As the injected constructor, with a clock of its own, for tests.
    ///
    /// @param store              Keeps the result and what is running, if there is a database to keep them.
    /// @param checkerProvider    The checker, which checks and fixes.
    /// @param clusterLockService The lock, so that one check or fix runs at once.
    /// @param securityContext    Tells who asks.
    /// @param taskContextFactory Runs a check or fix as a server task.
    /// @param executorProvider   Runs a check or fix on another thread.
    /// @param documentEventLog   Audits each document fixed.
    /// @param clock              Gives the time now, in milliseconds.
    SavedQueryProblemsService(final Optional<SavedQueryCheckStore> store,
                              final Provider<StroomQLChecker> checkerProvider,
                              final ClusterLockService clusterLockService,
                              final SecurityContext securityContext,
                              final TaskContextFactory taskContextFactory,
                              final ExecutorProvider executorProvider,
                              final DocumentEventLog documentEventLog,
                              final LongSupplier clock) {
        this.store = store;
        this.checkerProvider = checkerProvider;
        this.clusterLockService = clusterLockService;
        this.securityContext = securityContext;
        this.taskContextFactory = taskContextFactory;
        this.executorProvider = executorProvider;
        this.documentEventLog = documentEventLog;
        this.clock = clock;
    }

    /// Gives what the last check found, and what is running, if anything is.
    ///
    /// @return The result.
    public SavedQueryProblems get() {
        if (store.isEmpty()) {
            return SavedQueryProblems.notChecked()
                    .withError("There is no database to keep what is checked, so nothing can be checked here");
        }
        final SavedQueryProblems kept = readKept(store.get());
        return runningIn(store.get())
                .map(running -> kept.withRunning(running.user(), running.startTimeMs(), running.info()))
                .orElse(kept);
    }

    /// Starts a check of everything saved, unless a check or fix is running.
    ///
    /// @return What the last check found, and what is now running.
    public SavedQueryProblems refresh() {
        return start(Work.CHECK, null);
    }

    /// Says that the upgrade of saved queries is not in this build, as the error of what is kept, and changes
    /// nothing that is saved. The fixes of the given documents are made here once the upgrade is built.
    ///
    /// @param docRefs The documents.
    /// @return What the last check found, with that said.
    public SavedQueryProblems fix(final List<DocRef> docRefs) {
        return upgradeNotInThisBuild();
    }

    /// Says that the upgrade of saved queries is not in this build, as the error of what is kept, and changes
    /// nothing that is saved. Every fix is made here once the upgrade is built.
    ///
    /// @return What the last check found, with that said.
    public SavedQueryProblems fixAll() {
        return upgradeNotInThisBuild();
    }

    // Keeps, for every node to show, that no fix is made in this build, unless a check is running, whose result
    // would replace it.
    private SavedQueryProblems upgradeNotInThisBuild() {
        if (store.isEmpty()) {
            return get().withError(StroomQLChecker.UPGRADE_NOT_IN_THIS_BUILD);
        }
        store.get().updateResult(json -> JsonUtil.writeValueAsString(
                readKept(json).withError(StroomQLChecker.UPGRADE_NOT_IN_THIS_BUILD)));
        return get();
    }

    /// Checks the documents an import read, on another thread, and replaces what was kept of them, if a check has
    /// been kept. This changes nothing that is saved, so it doesn't hold the lock, and can't hold up the fixes made
    /// at start-up, when content packs are imported. Imports made while a check of an earlier one is queued or
    /// running are checked together, after it.
    ///
    /// @param docRefs The documents the import read.
    public void checkImported(final Set<DocRef> docRefs) {
        if (store.isEmpty() || NullSafe.isEmptyCollection(docRefs) || store.get().readResult().isEmpty()) {
            return;
        }
        synchronized (importedToCheck) {
            docRefs.stream()
                    .filter(docRef -> docRef != null && docRef.getUuid() != null)
                    .forEach(importedToCheck::add);
            if (importCheckQueued || importedToCheck.isEmpty()) {
                return;
            }
            importCheckQueued = true;
        }
        try {
            final Runnable runnable = taskContextFactory.context("Check imported saved queries", taskContext -> {
                try {
                    Set<DocRef> imported = takeImported();
                    while (!imported.isEmpty()) {
                        checkImportedNow(imported, taskContext);
                        imported = takeImported();
                    }
                } catch (final RuntimeException | Error e) {
                    importCheckEnded();
                    throw e;
                }
            });
            executorProvider.get().execute(runnable);
        } catch (final RuntimeException | Error e) {
            importCheckEnded();
            throw e;
        }
    }

    // Notes that no check of imports is queued, after one failed, so that the next import queues one.
    private void importCheckEnded() {
        synchronized (importedToCheck) {
            importCheckQueued = false;
        }
    }

    // Takes the documents imported that are yet to be checked, noting that no check is queued if there are none.
    private Set<DocRef> takeImported() {
        synchronized (importedToCheck) {
            final Set<DocRef> imported = Set.copyOf(importedToCheck);
            importedToCheck.clear();
            if (imported.isEmpty()) {
                importCheckQueued = false;
            }
            return imported;
        }
    }

    // Checks some imported documents and replaces what was kept of them.
    private void checkImportedNow(final Set<DocRef> imported, final TaskContext taskContext) {
        try {
            final Report report = checkerProvider.get().fix(false, imported::contains, info ->
                    progress(taskContext, info));
            final List<SavedQueryProblem> now = problemsOf(report, false);
            store.get().updateResult(json -> {
                final SavedQueryProblems kept = readKept(json);
                return JsonUtil.writeValueAsString(kept.withProblems(
                        replaced(kept.getProblems(), imported::contains, now)));
            });
        } catch (final RuntimeException e) {
            if (TaskTerminatedException.unwrap(e).isPresent()) {
                LOGGER.debug("The check of the saved queries of an import was stopped");
            } else {
                LOGGER.error(() -> LogUtil.message("Unable to check the saved queries of an import: {}",
                        e.getMessage()), e);
            }
        }
    }

    // Notes that the work is running and runs it on another thread, unless something is running.
    private SavedQueryProblems start(final Work work, final Set<DocRef> docRefs) {
        if (store.isEmpty()) {
            return get();
        }
        final SavedQueryCheckStore checkStore = store.get();
        final String user = NullSafe.get(securityContext.getUserRef(), UserRef::toDisplayString);
        final long startTimeMs = clock.getAsLong();
        // Noted before it starts, so that the screen shows it running at once. Noting it is one statement, so of
        // two started at once, on any nodes, only one is noted and runs.
        if (!checkStore.claimRunning(new RunningCheck(user, startTimeMs, work.doing, startTimeMs),
                startTimeMs - STALE_MS)) {
            LOGGER.debug("Not starting {} as a check or fix is running", work);
            return get();
        }
        try {
            final Runnable runnable = taskContextFactory.context(work.taskName, taskContext -> {
                final AtomicBoolean gotLock = new AtomicBoolean(false);
                try {
                    clusterLockService.tryLock(LOCK_NAME, () -> {
                        gotLock.set(true);
                        run(checkStore, work, docRefs, user, startTimeMs, taskContext);
                    });
                    if (!gotLock.get()) {
                        // Held by the fixes made at start-up, which aren't noted as running, or by work that was
                        // taken to have ended as it hadn't noted what it was doing for a while.
                        LOGGER.info("Not running {} as lock '{}' is held by other work on saved queries", work,
                                LOCK_NAME);
                        checkStore.updateResult(json -> JsonUtil.writeValueAsString(readKept(json).withError(
                                "Other work on saved queries, such as the fixes made at start-up, was running, so "
                                + "this didn't start; try again later")));
                    }
                } finally {
                    // Cleared even if the task was stopped, which interrupts the thread, so a write would fail.
                    Thread.interrupted();
                    checkStore.clearRunning(startTimeMs);
                }
            });
            executorProvider.get().execute(runnable);
        } catch (final RuntimeException | Error e) {
            checkStore.clearRunning(startTimeMs);
            throw e;
        }
        return get();
    }

    // Does the work, under the lock, and keeps what it finds.
    private void run(final SavedQueryCheckStore checkStore,
                     final Work work,
                     final Set<DocRef> docRefs,
                     final String user,
                     final long startTimeMs,
                     final TaskContext taskContext) {
        final AtomicLong lastWrittenMs = new AtomicLong(startTimeMs);
        final Consumer<String> progress = info -> {
            progress(taskContext, info);
            final long nowMs = clock.getAsLong();
            if (nowMs - lastWrittenMs.get() >= INFO_INTERVAL_MS) {
                lastWrittenMs.set(nowMs);
                checkStore.updateRunning(new RunningCheck(user, startTimeMs, work.doing + ": " + info, nowMs));
            }
        };
        // Noted at once, so that a run that waited for a thread isn't taken to have ended before it reads anything.
        checkStore.updateRunning(new RunningCheck(user, startTimeMs, work.doing, clock.getAsLong()));
        try {
            final StroomQLChecker checker = checkerProvider.get();
            switch (work) {
                case CHECK -> {
                    final SavedQueryProblems result = checked(checker.fix(false, docRef -> true, progress), false,
                            user, startTimeMs);
                    checkStore.updateResult(json -> JsonUtil.writeValueAsString(result));
                }
                case FIX_ALL -> {
                    final Report report = checker.fix(true, docRef -> true, progress);
                    audit(report.fixes());
                    final SavedQueryProblems result = checked(report, true, user, startTimeMs);
                    checkStore.updateResult(json -> JsonUtil.writeValueAsString(result));
                }
                case FIX -> {
                    final Report report = checker.fix(true, docRefs::contains, progress);
                    audit(report.fixes());
                    final List<SavedQueryProblem> now = problemsOf(report, true);
                    // Merged into what is kept as it is now, so that a check of an import made meanwhile is kept.
                    checkStore.updateResult(json -> {
                        final SavedQueryProblems kept = readKept(json);
                        return JsonUtil.writeValueAsString(kept.withProblems(
                                replaced(kept.getProblems(), docRefs::contains, now)).withError(null));
                    });
                }
            }
        } catch (final Stopped e) {
            // A stop interrupts the thread, which would fail the writes below.
            Thread.interrupted();
            // The documents saved before the stop were fixed, so are audited and their fixes are no longer rows.
            final List<Fix> made = work == Work.CHECK
                    ? List.of()
                    : e.report().fixes();
            try {
                audit(made);
            } catch (final RuntimeException auditError) {
                LOGGER.error(() -> LogUtil.message("Unable to audit the fixes made before {} was stopped: {}",
                        work.doing, auditError.getMessage()), auditError);
            }
            final Set<DocRef> fixedDocs = made.stream().map(Fix::doc).collect(Collectors.toSet());
            checkStore.updateResult(json -> {
                final SavedQueryProblems kept = readKept(json);
                return JsonUtil.writeValueAsString(kept.withProblems(withoutFixesOf(kept.getProblems(), fixedDocs))
                        .withError(work.doing + " was stopped before it ended, so what is shown is from before it"
                                   + (fixedDocs.isEmpty()
                                ? ""
                                : ", but for the fixes made in " + fixedDocs.size() + " "
                                  + (fixedDocs.size() == 1
                                ? "document"
                                : "documents"))));
            });
        } catch (final RuntimeException e) {
            // A stop interrupts the thread, which would fail the write below.
            Thread.interrupted();
            final String error = TaskTerminatedException.unwrap(e).isPresent()
                    ? work.doing + " was stopped before it ended, so what is shown is from before it"
                    : work.doing + " failed: " + e.getMessage();
            if (TaskTerminatedException.unwrap(e).isEmpty()) {
                LOGGER.error(() -> LogUtil.message("{} of saved queries failed: {}", work.doing, e.getMessage()), e);
            }
            checkStore.updateResult(json -> JsonUtil.writeValueAsString(readKept(json).withError(error)));
        }
    }

    /// Gives the rows kept without the fixes of some documents, whose fixes have been made.
    ///
    /// @param kept      The rows kept, or null if nothing was.
    /// @param fixedDocs The documents whose fixes have been made.
    /// @return The rows left.
    static List<SavedQueryProblem> withoutFixesOf(final List<SavedQueryProblem> kept, final Set<DocRef> fixedDocs) {
        return NullSafe.stream(kept)
                .filter(problem -> problem.getKind() != Kind.FIX || !fixedDocs.contains(problem.getDocRef()))
                .collect(Collectors.toCollection(ArrayList::new));
    }

    // Tells the task what is being read, and stops if the task has been stopped.
    private static void progress(final TaskContext taskContext, final String info) {
        if (taskContext.isTerminated()) {
            throw new TaskTerminatedException();
        }
        taskContext.info(() -> info);
    }

    // A whole check or fix: what is found now replaces everything kept. The fixes of a fix were made, so aren't rows.
    private SavedQueryProblems checked(final Report report,
                                       final boolean saved,
                                       final String user,
                                       final long startTimeMs) {
        final long endTimeMs = clock.getAsLong();
        return new SavedQueryProblems(problemsOf(report, saved), endTimeMs, user, endTimeMs - startTimeMs,
                report.complete(), null, null, null, null);
    }

    // Logs an update event for each document fixed, as the user who asked, as an edit in its editor would.
    private void audit(final List<Fix> fixes) {
        final Map<DocRef, Integer> partsByDoc = new LinkedHashMap<>();
        fixes.forEach(fix -> partsByDoc.merge(fix.doc(), 1, Integer::sum));
        partsByDoc.forEach((docRef, parts) -> documentEventLog.update(docRef, docRef, FIX_EVENT_TYPE,
                LogUtil.message("Fixed what is saved for StroomQL in {} '{}': {} {}", docRef.getType(),
                        docRef.getName(), parts, parts == 1
                                ? "fix"
                                : "fixes"),
                null));
    }

    /// Gives the rows of what a check or fix found: the fixes that would be made, unless they were made, and what
    /// is found, in the order they are listed.
    ///
    /// @param report The check or fix.
    /// @param saved  Whether its fixes were made, so are not rows.
    /// @return The rows.
    static List<SavedQueryProblem> problemsOf(final Report report, final boolean saved) {
        final List<SavedQueryProblem> problems = new ArrayList<>();
        if (!saved) {
            report.fixes().forEach(fix -> problems.add(new SavedQueryProblem(Kind.FIX, fix.doc(), fix.part(),
                    fix.was() + " becomes " + fix.now())));
        }
        report.findings().forEach(finding -> problems.add(problemOf(finding)));
        sort(problems);
        return problems;
    }

    /// Replaces the rows of some documents with what is found in them now, keeping the rest.
    ///
    /// @param kept    The rows kept, or null if nothing was.
    /// @param docs    Which documents' rows are replaced.
    /// @param now     What is found in those documents now, and in what couldn't be read at all.
    /// @return The rows, in the order they are listed.
    static List<SavedQueryProblem> replaced(final List<SavedQueryProblem> kept,
                                            final Predicate<DocRef> docs,
                                            final List<SavedQueryProblem> now) {
        final List<SavedQueryProblem> problems = new ArrayList<>();
        NullSafe.forEach(kept, problem -> {
            if (problem.getDocRef() == null || !docs.test(problem.getDocRef())) {
                problems.add(problem);
            }
        });
        now.stream()
                .filter(problem -> !problems.contains(problem))
                .forEach(problems::add);
        sort(problems);
        return problems;
    }

    private static SavedQueryProblem problemOf(final Finding finding) {
        return new SavedQueryProblem(finding.severity() == Severity.ERROR
                ? Kind.ERROR
                : Kind.WARNING,
                finding.doc(), finding.part(), finding.message());
    }

    private static void sort(final List<SavedQueryProblem> problems) {
        problems.sort(Comparator.comparing(SavedQueryProblem::getKind)
                .thenComparing(problem -> NullSafe.get(problem.getDocRef(), DocRef::getType),
                        Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(problem -> NullSafe.get(problem.getDocRef(), DocRef::getName),
                        Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(SavedQueryProblem::getPart, Comparator.nullsFirst(Comparator.naturalOrder())));
    }

    // What was kept, without what is running, or nothing checked if nothing was kept or it can't be read.
    private static SavedQueryProblems readKept(final SavedQueryCheckStore checkStore) {
        return readKept(checkStore.readResult().orElse(null));
    }

    // What was kept, from its JSON, without what is running, or nothing checked if nothing was kept or it can't
    // be read.
    private static SavedQueryProblems readKept(final String json) {
        if (json == null) {
            return SavedQueryProblems.notChecked();
        }
        try {
            return JsonUtil.readValue(json, SavedQueryProblems.class).withRunning(null, null, null);
        } catch (final RuntimeException e) {
            LOGGER.error(() -> LogUtil.message("Unable to read the last check of saved queries: {}",
                    e.getMessage()), e);
            return SavedQueryProblems.notChecked()
                    .withError("The last check couldn't be read, so check again");
        }
    }

    // What is running, unless it has gone too long without noting what it is doing, as when its node has ended.
    private Optional<RunningCheck> runningIn(final SavedQueryCheckStore checkStore) {
        return checkStore.readRunning()
                .filter(running -> clock.getAsLong() - running.updateTimeMs() < STALE_MS);
    }

    // The kinds of work, with what the screen says each is doing and its task's name.
    private enum Work {
        CHECK("Checking", "Check saved queries"),
        FIX("Fixing", "Fix saved queries"),
        FIX_ALL("Fixing all", "Fix all saved queries");

        private final String doing;
        private final String taskName;

        Work(final String doing, final String taskName) {
            this.doing = doing;
            this.taskName = taskName;
        }
    }
}
