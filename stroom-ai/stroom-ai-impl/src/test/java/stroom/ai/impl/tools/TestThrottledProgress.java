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

package stroom.ai.impl.tools;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/// A call's progress at most once an interval, its latest report always sent (chat 197: a count stayed on screen
/// through the steps after it, as what they said came within the interval and was dropped).
class TestThrottledProgress {

    @Test
    void theLatestReportWithinTheIntervalIsSentOnceItIsUp() {
        final List<String> sent = new ArrayList<>();
        final AtomicLong now = new AtomicLong(1_000);
        final ScheduledExecutorService scheduler = Mockito.mock(ScheduledExecutorService.class);
        final ThrottledProgress progress = new ThrottledProgress(sent::add, 500, now::get, scheduler);

        progress.report("Read the Events XML of 100 of 200 event(s)");
        now.addAndGet(100);
        progress.report("Read the Events XML of 200 of 200 event(s)");
        now.addAndGet(100);
        progress.report("Classifying the types of 200 event(s)");
        assertThat(sent).containsExactly("Read the Events XML of 100 of 200 event(s)");

        // One send scheduled, by the first held, for the end of the interval, however many were held.
        final ArgumentCaptor<Runnable> held = ArgumentCaptor.forClass(Runnable.class);
        Mockito.verify(scheduler, Mockito.times(1)).schedule(held.capture(), Mockito.eq(400L),
                Mockito.eq(TimeUnit.MILLISECONDS));
        now.addAndGet(300);
        held.getValue().run();
        assertThat(sent).containsExactly("Read the Events XML of 100 of 200 event(s)",
                "Classifying the types of 200 event(s)");

        // Past the interval, sent at once.
        now.addAndGet(600);
        progress.report("Building sessions from 200 event(s)");
        assertThat(sent).last().isEqualTo("Building sessions from 200 event(s)");
        Mockito.verifyNoMoreInteractions(scheduler);
    }

    @Test
    void nothingIsSentOnceClosed() {
        final List<String> sent = new ArrayList<>();
        final AtomicLong now = new AtomicLong(1_000);
        final ScheduledExecutorService scheduler = Mockito.mock(ScheduledExecutorService.class);
        final ThrottledProgress progress = new ThrottledProgress(sent::add, 500, now::get, scheduler);
        progress.report("one");
        progress.report("two");
        final ArgumentCaptor<Runnable> held = ArgumentCaptor.forClass(Runnable.class);
        Mockito.verify(scheduler).schedule(held.capture(), Mockito.anyLong(), Mockito.any());

        progress.close();
        held.getValue().run();
        now.addAndGet(1_000);
        progress.report("three");
        assertThat(sent).containsExactly("one");
    }

    @Test
    void aReportThatCantBeSentNeverFailsTheCall() {
        final ThrottledProgress progress = ThrottledProgress.of(message -> {
            throw new IllegalStateException("the chat went away");
        }, 500);
        assertThatCode(() -> progress.report("still here")).doesNotThrowAnyException();
        progress.close();
    }
}
