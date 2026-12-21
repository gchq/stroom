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

package stroom.query.language.functions.ref;

import stroom.util.shared.ErrorMessage;
import stroom.util.shared.Severity;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

class TestLeftOut {

    private static final String WHERE = "Rows left out as the where condition was an error";
    private static final String SUM = "Values left out of sum(Size) as errors";

    @Test
    void eachReasonIsCountedWithItsFirstExample() {
        final LeftOut leftOut = new LeftOut();
        leftOut.add(WHERE, "first");
        leftOut.add(WHERE, "second");
        leftOut.add(SUM, "bad size");
        leftOut.add(WHERE, "third");

        assertThat(leftOut.drain()).containsExactlyInAnyOrder(
                WHERE + ": 3, the first: first",
                SUM + ": 1, the first: bad size");
    }

    @Test
    void drainingStartsTheCountsAfresh() {
        final LeftOut leftOut = new LeftOut();
        leftOut.add(WHERE, "first");
        leftOut.drain();

        assertThat(leftOut.isEmpty()).isTrue();
        assertThat(leftOut.drain()).isEmpty();

        leftOut.add(WHERE, "later");
        assertThat(leftOut.drain()).containsExactly(WHERE + ": 1, the first: later");
    }

    @Test
    void theCountsAreReportedAsWarnings() {
        final LeftOut leftOut = new LeftOut();
        leftOut.add(WHERE, "first");
        final List<ErrorMessage> messages = new ArrayList<>();

        leftOut.report(new ListErrorConsumer(messages));

        assertThat(messages).containsExactly(new ErrorMessage(Severity.WARNING, WHERE + ": 1, the first: first"));
        assertThat(leftOut.isEmpty()).isTrue();
    }

    @Test
    void nothingLeftOutReportsNothing() {
        final List<ErrorMessage> messages = new ArrayList<>();

        new LeftOut().report(new ListErrorConsumer(messages));

        assertThat(messages).isEmpty();
    }

    // What never finishes to report its counts passes on each one at once, and counts none.
    @Test
    void eachIsPassedOnAtOnceWhenForwarded() {
        final List<String> forwarded = new ArrayList<>();
        final LeftOut leftOut = new LeftOut((reason, example) -> forwarded.add(reason + ": " + example));

        leftOut.add(WHERE, "first");
        leftOut.add(WHERE, "second");

        assertThat(forwarded).containsExactly(WHERE + ": first", WHERE + ": second");
        assertThat(leftOut.isEmpty()).isTrue();
    }

    // Rows are left out by many threads at once, and none is lost, even while the counts are taken.
    @Test
    void noRowIsLostByThreadsAtOnce() throws Exception {
        final LeftOut leftOut = new LeftOut();
        final int threads = 8;
        final int each = 10_000;
        final List<String> drained = new ArrayList<>();
        try (final ExecutorService executor = Executors.newFixedThreadPool(threads)) {
            final List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> {
                    for (int j = 0; j < each; j++) {
                        leftOut.add(WHERE, "error");
                    }
                }));
            }
            while (futures.stream().anyMatch(future -> !future.isDone())) {
                drained.addAll(leftOut.drain());
            }
            for (final Future<?> future : futures) {
                future.get();
            }
        }
        drained.addAll(leftOut.drain());

        final long total = drained.stream()
                .mapToLong(message -> Long.parseLong(
                        message.substring(WHERE.length() + 2, message.indexOf(',', WHERE.length()))))
                .sum();
        assertThat(total).isEqualTo((long) threads * each);
    }

    private record ListErrorConsumer(List<ErrorMessage> messages) implements ErrorConsumer {

        @Override
        public void add(final Severity severity, final Supplier<String> message) {
            messages.add(new ErrorMessage(severity, message.get()));
        }

        @Override
        public void add(final Severity severity, final String node, final Supplier<String> message) {
            messages.add(new ErrorMessage(severity, message.get(), node));
        }

        @Override
        public void add(final ErrorMessage errorMessage) {
            messages.add(errorMessage);
        }

        @Override
        public void add(final Supplier<String> message) {
            add(Severity.ERROR, message);
        }

        @Override
        public void add(final Throwable exception) {
            add(Severity.ERROR, exception::getMessage);
        }

        @Override
        public List<ErrorMessage> getErrorMessages() {
            return messages;
        }

        @Override
        public List<ErrorMessage> drain() {
            final List<ErrorMessage> copy = List.copyOf(messages);
            messages.clear();
            return copy;
        }

        @Override
        public void clear() {
            messages.clear();
        }

        @Override
        public boolean hasErrors() {
            return !messages.isEmpty();
        }
    }
}
