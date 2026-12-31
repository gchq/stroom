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

import stroom.util.shared.Severity;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;

/// Counts the rows and values that a search leaves out because they were an error, as a row whose `where` was an
/// error for it, or a value that an aggregate left out of its total, so that the search can report them once, with
/// the count and the first example of each reason, rather than once for each row.
///
/// It is used by many threads at once.
public final class LeftOut {

    private final Map<String, Count> counts = new ConcurrentHashMap<>();
    private final BiConsumer<String, String> forward;

    /// Makes counts for a search, which reports them when it finishes.
    public LeftOut() {
        this.forward = null;
    }

    /// Makes what passes on each row or value that is left out at once, rather than counting it, for what never
    /// finishes, as the store of a streaming rule, which logs them.
    ///
    /// @param forward Is given the reason and the message of each one left out.
    public LeftOut(final BiConsumer<String, String> forward) {
        this.forward = forward;
    }

    /// Counts one row or value that is left out.
    ///
    /// @param reason  What was left out, and of what, as `Rows left out as the where condition was an error`,
    ///                which is the same for each one left out for that reason.
    /// @param example The message of the error, which is kept for the first one only.
    public void add(final String reason, final String example) {
        if (forward != null) {
            forward.accept(reason, example);
            return;
        }
        // Counted inside compute, so that a count isn't added to one that drain has just taken.
        counts.compute(reason, (k, count) -> {
            final Count current = count == null
                    ? new Count(example)
                    : count;
            current.count.incrementAndGet();
            return current;
        });
    }

    /// Tells whether anything has been left out since the counts were last reported.
    ///
    /// @return True if nothing has.
    public boolean isEmpty() {
        return counts.isEmpty();
    }

    /// Takes the counts, so that what is left out from now on is counted afresh.
    ///
    /// @return A message for each reason, with its count and first example, in no order.
    public List<String> drain() {
        final List<String> messages = new ArrayList<>(counts.size());
        for (final String reason : List.copyOf(counts.keySet())) {
            final Count count = counts.remove(reason);
            if (count != null) {
                messages.add(message(reason, count.count.get(), count.example));
            }
        }
        return messages;
    }

    /// Reports the counts as warnings, and takes them, so that what is left out from now on is counted afresh.
    ///
    /// @param errorConsumer What the warnings are given to.
    public void report(final ErrorConsumer errorConsumer) {
        for (final String message : drain()) {
            errorConsumer.add(Severity.WARNING, () -> message);
        }
    }

    /// The message for a reason, as `Rows left out as the where condition was an error: 12, the first: Can't
    /// compare text with a long`.
    ///
    /// @param reason  The reason.
    /// @param count   How many were left out for it.
    /// @param example The message of the first.
    /// @return The message.
    public static String message(final String reason, final long count, final String example) {
        return reason + ": " + count + ", the first: " + example;
    }

    private static final class Count {

        private final String example;
        private final AtomicLong count = new AtomicLong();

        private Count(final String example) {
            this.example = example;
        }
    }
}
