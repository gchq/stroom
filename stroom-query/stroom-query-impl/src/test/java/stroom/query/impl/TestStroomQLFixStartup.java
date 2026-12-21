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
import stroom.docstore.api.UpgradeTasks;
import stroom.query.impl.StroomQLChecker.Finding;
import stroom.query.impl.StroomQLChecker.Fix;
import stroom.query.impl.StroomQLChecker.Report;
import stroom.query.impl.StroomQLChecker.Severity;
import stroom.security.api.SecurityContext;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestStroomQLFixStartup {

    private static final DocRef DOC = new DocRef("Query", "q1", "Logons");

    /// When the fixes are due, the node that gets the lock makes them, saving them, and then notes that they are
    /// made, though some things are still found.
    @Test
    void testFixesWhenDue() {
        final UpgradeTasks tasks = Mockito.mock(UpgradeTasks.class);
        Mockito.when(tasks.isDue(StroomQLFixStartup.TASK_NAME)).thenReturn(true);
        final StroomQLChecker checker = Mockito.mock(StroomQLChecker.class);
        Mockito.when(checker.fix(true)).thenReturn(new Report(
                List.of(new Fix(DOC, null, "from 'day()'", "from day()")),
                List.of(new Finding(DOC, null, Severity.ERROR, "It doesn't read")),
                true));

        startup(tasks, checker, true).run();

        Mockito.verify(checker).fix(true);
        Mockito.verify(tasks).done(StroomQLFixStartup.TASK_NAME);
    }

    /// When the fixes aren't due, as they were made at an earlier start, nothing is read.
    @Test
    void testNothingWhenNotDue() {
        final UpgradeTasks tasks = Mockito.mock(UpgradeTasks.class);
        final StroomQLChecker checker = Mockito.mock(StroomQLChecker.class);

        startup(tasks, checker, true).run();

        Mockito.verifyNoInteractions(checker);
        Mockito.verify(tasks, Mockito.never()).done(Mockito.any());
    }

    /// When something couldn't be read or saved, the fixes are still due, so are tried again at the next start.
    @Test
    void testStillDueIfIncomplete() {
        final UpgradeTasks tasks = Mockito.mock(UpgradeTasks.class);
        Mockito.when(tasks.isDue(StroomQLFixStartup.TASK_NAME)).thenReturn(true);
        final StroomQLChecker checker = Mockito.mock(StroomQLChecker.class);
        Mockito.when(checker.fix(true)).thenReturn(new Report(List.of(), List.of(), false));

        startup(tasks, checker, true).run();

        Mockito.verify(checker).fix(true);
        Mockito.verify(tasks, Mockito.never()).done(Mockito.any());
    }

    /// A node that doesn't get the lock leaves the fixes to the node that has it, and waits for it to finish by
    /// taking the lock, after which they aren't due.
    @Test
    void testWaitsWithoutTheLock() {
        final UpgradeTasks tasks = Mockito.mock(UpgradeTasks.class);
        Mockito.when(tasks.isDue(StroomQLFixStartup.TASK_NAME)).thenReturn(true, false);
        final StroomQLChecker checker = Mockito.mock(StroomQLChecker.class);
        final ClusterLockService lockService = lockService(false);

        startup(tasks, checker, lockService).run();

        Mockito.verify(lockService).lock(Mockito.eq(StroomQLFixStartup.TASK_NAME), Mockito.any(Runnable.class));
        Mockito.verifyNoInteractions(checker);
        Mockito.verify(tasks, Mockito.never()).done(Mockito.any());
    }

    /// A node that waited for the lock makes the fixes if they are still due once it has it, as when the lock was
    /// held by a check from the Saved Query Problems screen rather than by the fixes.
    @Test
    void testFixesIfStillDueAfterWaiting() {
        final UpgradeTasks tasks = Mockito.mock(UpgradeTasks.class);
        Mockito.when(tasks.isDue(StroomQLFixStartup.TASK_NAME)).thenReturn(true);
        final StroomQLChecker checker = Mockito.mock(StroomQLChecker.class);
        Mockito.when(checker.fix(true)).thenReturn(new Report(List.of(), List.of(), true));

        startup(tasks, checker, lockService(false)).run();

        Mockito.verify(checker).fix(true);
        Mockito.verify(tasks).done(StroomQLFixStartup.TASK_NAME);
    }

    /// A node that doesn't get the lock when the fixes have been made doesn't wait for it, as it is held by a
    /// check or fix from the Saved Query Problems screen, which may take a long time.
    @Test
    void testDoesNotWaitWhenNotDue() {
        final UpgradeTasks tasks = Mockito.mock(UpgradeTasks.class);
        Mockito.when(tasks.isDue(StroomQLFixStartup.TASK_NAME)).thenReturn(false);
        final StroomQLChecker checker = Mockito.mock(StroomQLChecker.class);
        final ClusterLockService lockService = lockService(false);

        startup(tasks, checker, lockService).run();

        Mockito.verify(lockService, Mockito.never()).lock(Mockito.anyString(), Mockito.any(Runnable.class));
        Mockito.verifyNoInteractions(checker);
    }

    /// If the fixes fail part way, they aren't noted as made, so are made again at the next start.
    @Test
    void testNotDoneIfItFails() {
        final UpgradeTasks tasks = Mockito.mock(UpgradeTasks.class);
        Mockito.when(tasks.isDue(StroomQLFixStartup.TASK_NAME)).thenReturn(true);
        final StroomQLChecker checker = Mockito.mock(StroomQLChecker.class);
        Mockito.when(checker.fix(true)).thenThrow(new IllegalStateException("Database gone"));

        assertThatThrownBy(() -> startup(tasks, checker, true).run())
                .hasMessage("Database gone");

        Mockito.verify(tasks, Mockito.never()).done(Mockito.any());
    }

    /// Where no database keeps the tasks, nothing is fixed at start-up.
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
                                              final boolean getsLock) {
        return startup(tasks, checker, lockService(getsLock));
    }

    private static StroomQLFixStartup startup(final UpgradeTasks tasks,
                                              final StroomQLChecker checker,
                                              final ClusterLockService lockService) {
        final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
        Mockito.doAnswer(invocation -> {
            ((Runnable) invocation.getArgument(0)).run();
            return null;
        }).when(securityContext).asProcessingUser(Mockito.any(Runnable.class));
        return new StroomQLFixStartup(lockService, securityContext, Optional.of(tasks), () -> checker);
    }

    // A lock that tryLock gets or not, and that lock always gets, once the other node has finished.
    private static ClusterLockService lockService(final boolean getsLock) {
        final ClusterLockService lockService = Mockito.mock(ClusterLockService.class);
        Mockito.doAnswer(invocation -> {
            if (getsLock) {
                ((Runnable) invocation.getArgument(1)).run();
            }
            return null;
        }).when(lockService).tryLock(Mockito.eq(StroomQLFixStartup.TASK_NAME), Mockito.any(Runnable.class));
        Mockito.doAnswer(invocation -> {
            ((Runnable) invocation.getArgument(1)).run();
            return null;
        }).when(lockService).lock(Mockito.eq(StroomQLFixStartup.TASK_NAME), Mockito.any(Runnable.class));
        return lockService;
    }
}
