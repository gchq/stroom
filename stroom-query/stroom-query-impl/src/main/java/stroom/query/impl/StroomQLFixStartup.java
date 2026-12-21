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
import stroom.docstore.api.UpgradeTasks;
import stroom.query.impl.StroomQLChecker.Finding;
import stroom.query.impl.StroomQLChecker.Report;
import stroom.query.impl.StroomQLChecker.Severity;
import stroom.security.api.SecurityContext;
import stroom.util.logging.DurationTimer;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/// Fixes what is saved by the checker of StroomQL once after an upgrade whose rules change what is saved. A
/// migration of the database notes that the fixes are due; every node runs this at start-up, but only the node that
/// gets the cluster lock makes them. The others wait for it to finish, so that their scheduled jobs don't run what
/// is still to be fixed, and then go on. The fixes are noted as made only when nothing stopped them, so that a
/// part that couldn't be read or saved, or whose data source's fields couldn't be read, is fixed at a later start;
/// a fix leaves nothing to fix again, so what was fixed isn't changed again. Each fix is logged by the checker, and
/// what is still found is logged here.
public class StroomQLFixStartup implements Runnable {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(StroomQLFixStartup.class);

    /// The name of the task and of its lock.
    static final String TASK_NAME = "stroomql-fix";

    /// Its priority at start-up: after the tasks of the default priority, as the entity event bus and the cluster,
    /// and before the scheduled jobs.
    static final int PRIORITY = 4;

    private final ClusterLockService clusterLockService;
    private final SecurityContext securityContext;
    private final Optional<UpgradeTasks> upgradeTasks;
    private final Provider<StroomQLChecker> checkerProvider;

    /// @param clusterLockService The lock, so that one node fixes.
    /// @param securityContext    Runs it as the processing user.
    /// @param upgradeTasks       Tells whether the fixes are due, if there is a database that says.
    /// @param checkerProvider    The checker, which fixes.
    @Inject
    StroomQLFixStartup(final ClusterLockService clusterLockService,
                       final SecurityContext securityContext,
                       final Optional<UpgradeTasks> upgradeTasks,
                       final Provider<StroomQLChecker> checkerProvider) {
        this.clusterLockService = clusterLockService;
        this.securityContext = securityContext;
        this.upgradeTasks = upgradeTasks;
        this.checkerProvider = checkerProvider;
    }

    @Override
    public void run() {
        if (upgradeTasks.isEmpty()) {
            LOGGER.debug("No upgrade tasks are kept, so the StroomQL fixes aren't run at start-up");
            return;
        }
        final AtomicBoolean gotLock = new AtomicBoolean(false);
        securityContext.asProcessingUser(() ->
                clusterLockService.tryLock(TASK_NAME, () -> {
                    gotLock.set(true);
                    fixIfDue(upgradeTasks.get());
                }));
        if (!gotLock.get() && !upgradeTasks.get().isDue(TASK_NAME)) {
            // The lock is held by a check or fix from the Saved Query Problems screen, which this node needn't
            // wait for, as the fixes of this version have been made.
            LOGGER.debug("Lock '{}' is held, but the StroomQL fixes aren't due, so not waiting for it", TASK_NAME);
        } else if (!gotLock.get()) {
            LOGGER.info("Waiting for another node, which holds lock '{}', to fix what is saved for StroomQL",
                    TASK_NAME);
            // Taking the lock waits until the other node has finished. The fixes are made then if they are still
            // due, as when the lock was held by a check from the Saved Query Problems screen, not the fixes.
            securityContext.asProcessingUser(() -> clusterLockService.lock(TASK_NAME, () ->
                    fixIfDue(upgradeTasks.get())));
            LOGGER.info("The StroomQL fixes have been made, by this node or another");
        }
    }

    private void fixIfDue(final UpgradeTasks tasks) {
        if (!tasks.isDue(TASK_NAME)) {
            LOGGER.debug("The StroomQL fixes aren't due");
            return;
        }
        LOGGER.info("Fixing what is saved for the rules of StroomQL of this version");
        final DurationTimer timer = DurationTimer.start();
        final Report report = checkerProvider.get().fix(true);
        for (final Finding finding : report.findings()) {
            LOGGER.warn(() -> LogUtil.message("StroomQL {} in {}: {}", finding.severity() == Severity.ERROR
                            ? "error"
                            : "warning",
                    describe(finding), finding.message()));
        }
        if (report.complete()) {
            tasks.done(TASK_NAME);
        } else {
            LOGGER.warn("Some of what is saved couldn't be read or saved, as the warnings and errors above say, so "
                        + "the StroomQL fixes are still due and will be tried again at the next start; "
                        + "'stroomql --fix' tries them now");
        }
        LOGGER.info(() -> LogUtil.message("Fixed what is saved for the rules of StroomQL in {}: {} fixes made, {} "
                                          + "errors and {} warnings left, which the stroomql command lists",
                timer,
                report.fixes().size(),
                count(report, Severity.ERROR),
                count(report, Severity.WARNING)));
    }

    private static long count(final Report report, final Severity severity) {
        return report.findings().stream().filter(finding -> finding.severity() == severity).count();
    }

    private static String describe(final Finding finding) {
        if (finding.doc() == null) {
            return finding.part();
        }
        return finding.doc().getType() + " '" + finding.doc().getName() + "' (" + finding.doc().getUuid() + ")"
               + (finding.part() == null
                ? ""
                : ", " + finding.part());
    }
}
