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

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.Optional;

class TestStroomQLFixStartup {

    /// The upgrade of saved queries is not in this build, so when the fixes are due nothing is read, checked or
    /// fixed, no lock is taken, and the task stays due.
    @Test
    void testNothingIsFixedAndTheTaskStaysDue() {
        final UpgradeTasks tasks = Mockito.mock(UpgradeTasks.class);
        Mockito.when(tasks.isDue(StroomQLFixStartup.TASK_NAME)).thenReturn(true);
        final StroomQLChecker checker = Mockito.mock(StroomQLChecker.class);
        final ClusterLockService lockService = Mockito.mock(ClusterLockService.class);

        startup(tasks, checker, lockService).run();

        Mockito.verify(tasks).isDue(StroomQLFixStartup.TASK_NAME);
        Mockito.verify(tasks, Mockito.never()).done(Mockito.any());
        Mockito.verifyNoInteractions(checker, lockService);
    }

    /// When the fixes aren't due nothing is read either.
    @Test
    void testNothingWhenNotDue() {
        final UpgradeTasks tasks = Mockito.mock(UpgradeTasks.class);
        final StroomQLChecker checker = Mockito.mock(StroomQLChecker.class);
        final ClusterLockService lockService = Mockito.mock(ClusterLockService.class);

        startup(tasks, checker, lockService).run();

        Mockito.verifyNoInteractions(checker, lockService);
        Mockito.verify(tasks, Mockito.never()).done(Mockito.any());
    }

    /// Where no database keeps the tasks, nothing is done at start-up.
    @Test
    void testNothingWithoutUpgradeTasks() {
        final StroomQLChecker checker = Mockito.mock(StroomQLChecker.class);
        final ClusterLockService lockService = Mockito.mock(ClusterLockService.class);

        new StroomQLFixStartup(lockService, Mockito.mock(SecurityContext.class), Optional.empty(), () -> checker)
                .run();

        Mockito.verifyNoInteractions(checker, lockService);
    }

    private static StroomQLFixStartup startup(final UpgradeTasks tasks,
                                              final StroomQLChecker checker,
                                              final ClusterLockService lockService) {
        return new StroomQLFixStartup(lockService, Mockito.mock(SecurityContext.class), Optional.of(tasks),
                () -> checker);
    }
}
