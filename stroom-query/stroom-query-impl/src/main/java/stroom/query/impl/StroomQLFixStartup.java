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
import stroom.security.api.SecurityContext;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.Optional;

/// Runs at start-up where a migration of the database has noted that the fixes of what is saved for StroomQL are due.
/// The upgrade of saved queries is not in this build, so nothing is read or changed: this only logs that it is due,
/// and leaves the task due, so that no database is marked as upgraded and the build that has the upgrade runs it.
/// The cluster lock, the security context and the checker are kept for that build.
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
        if (!upgradeTasks.get().isDue(TASK_NAME)) {
            LOGGER.debug("The StroomQL fixes aren't due");
            return;
        }
        // The task is left due, for the build that has the upgrade to run.
        LOGGER.info("What is saved for StroomQL is due to be upgraded. {} The task '{}' stays due. The stroomql "
                    + "command lists what a check finds.",
                StroomQLChecker.UPGRADE_NOT_IN_THIS_BUILD, TASK_NAME);
    }
}
