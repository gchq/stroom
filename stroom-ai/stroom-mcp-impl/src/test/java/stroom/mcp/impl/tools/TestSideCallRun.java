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

import stroom.ai.impl.tools.ModelSideCalls;
import stroom.task.api.TaskTerminatedException;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestSideCallRun {

    @Test
    void eachAnswerIsHadOrSaysWhyNot() {
        final Map<String, Callable<String>> asks = new LinkedHashMap<>();
        asks.put("a", () -> "answer");
        asks.put("b", () -> {
            throw new ModelSideCalls.SideCallException("the model's answer couldn't be read, twice");
        });
        asks.put("c", () -> {
            throw new IllegalStateException("broken");
        });

        final Map<String, SideCallRun.Answered<String>> answered = new SideCallRun().await(asks);

        assertThat(answered.get("a")).isEqualTo(new SideCallRun.Answered<>("answer", null));
        assertThat(answered.get("b")).isEqualTo(new SideCallRun.Answered<>(null,
                "the model's answer couldn't be read, twice"));
        assertThat(answered.get("c")).isEqualTo(new SideCallRun.Answered<>(null, "IllegalStateException: broken"));
    }

    @Test
    void aSideCallNotAnsweredWithinTheWaitIsCancelledAndNotWaitedFor() throws InterruptedException {
        // Closed by try-with-resources, the pool waited for every side call to end, past the wait.
        final CountDownLatch interrupted = new CountDownLatch(1);
        final Map<String, Callable<String>> asks = Map.of("slow", () -> {
            try {
                Thread.sleep(60_000);
            } catch (final InterruptedException e) {
                interrupted.countDown();
            }
            return "late";
        });
        final long start = System.nanoTime();

        final Map<String, SideCallRun.Answered<String>> answered = new SideCallRun(Duration.ofMillis(100))
                .await(asks);

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
        assertThat(answered.get("slow")).isEqualTo(new SideCallRun.Answered<>(null, "no answer within 100 ms"));
        assertThat(interrupted.await(10, TimeUnit.SECONDS)).as("cancelled").isTrue();
    }

    @Test
    void aStopIsNeverASideCallThatCouldntBeHad() {
        assertThatThrownBy(() -> new SideCallRun().await(Map.of("a", () -> {
            throw new TaskTerminatedException();
        }))).isInstanceOf(TaskTerminatedException.class);
        assertThatThrownBy(() -> new SideCallRun().await(Map.of("a", () -> {
            throw new CancellationException();
        }))).isInstanceOf(CancellationException.class);

        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> new SideCallRun().await(Map.of("a", () -> {
                Thread.sleep(60_000);
                return "late";
            }))).isInstanceOf(TaskTerminatedException.class);
            assertThat(Thread.currentThread().isInterrupted()).as("the interrupt kept").isTrue();
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void anAnswerHadInTheCallIsTheCallsEvenIfTheCacheLosesIt() {
        final SideCallRun run = new SideCallRun();
        final AtomicInteger asked = new AtomicInteger();

        final String first = run.answer(new SideCallCache<>(), "q", key -> "answer " + asked.incrementAndGet());
        final String second = run.answer(new SideCallCache<>(), "q", key -> "answer " + asked.incrementAndGet());

        assertThat(first).isEqualTo("answer 1");
        assertThat(second).isEqualTo("answer 1");
    }

    @Test
    void whatCouldntBeHadIsSaidByWhatItWasThenTheNotes() {
        final SideCallRun run = new SideCallRun();
        run.fail("The review", "A", "no answer within 240 s");
        run.fail("The review", "B", "the model is down");
        run.fail("The review", "A", "again");
        run.note("A note.");

        assertThat(run.failed("The review", "A")).contains("no answer within 240 s");
        assertThat(run.failed("The focused look", "A")).isEmpty();
        assertThat(run.said()).containsExactly("The review couldn't be had for 2 event type(s): A (no answer within "
                                               + "240 s); B (the model is down). Nothing of it is applied or said for "
                                               + "them this time; the next check asks again.", "A note.");
        assertThat(new SideCallRun().said()).isEmpty();
    }
}
