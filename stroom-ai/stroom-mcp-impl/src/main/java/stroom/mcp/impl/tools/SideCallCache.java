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

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;

/// Side-call answers kept by their question, so a question asked again unchanged (an event type the agent didn't
/// change since the last check) is not asked again. Bounded: past [#MOST_KEPT] answers the whole cache is cleared.
/// No lock is held while a question is asked, so questions asked in parallel are asked in parallel (two asking the
/// same question at once may both ask it).
///
/// @param <V> The answer.
final class SideCallCache<V> {

    /// The most answers kept before the cache is cleared.
    static final int MOST_KEPT = 2_000;

    private final Map<String, V> answers = new ConcurrentHashMap<>();

    /// @param key The question, with whatever scopes it (the build).
    /// @param ask Asks it; may give null, which is not kept.
    /// @return The answer kept for the key, else the one asked now (null when there is none).
    V get(final String key, final Function<String, V> ask) {
        return get(key, ask, answer -> true);
    }

    /// @param key  The question, with whatever scopes it (the build).
    /// @param ask  Asks it; may give null, which is not kept.
    /// @param keep Whether an answer is kept: one that answers only part of the question is used once and asked
    ///             again next time, rather than kept as the whole answer.
    /// @return The answer kept for the key, else the one asked now (null when there is none).
    V get(final String key, final Function<String, V> ask, final Predicate<V> keep) {
        final V had = answers.get(key);
        if (had != null) {
            return had;
        }
        final V answer = ask.apply(key);
        if (answer != null && keep.test(answer)) {
            if (answers.size() >= MOST_KEPT) {
                answers.clear();
            }
            answers.put(key, answer);
        }
        return answer;
    }

    /// @return How many answers are kept.
    int size() {
        return answers.size();
    }
}
