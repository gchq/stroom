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

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/// The hints that are given while a query or an expression is compiled: what is a near-certain mistake, though it
/// is taken and still runs, as stroom-query-language/docs/types-and-comparisons.md says. A search shows them among
/// its messages, as warnings, and the checker of saved queries lists them.
///
/// The hints are kept in the order that they are given, and a hint that is given twice is kept once, as an
/// expression can be compiled more than once for one search. It is used by many threads at once.
public final class CompileHints {

    private final Set<String> hints = Collections.synchronizedSet(new LinkedHashSet<>());

    /// Gives a hint.
    ///
    /// @param hint What is probably a mistake, and what to write in its place, in words fit to show the query's
    ///             author.
    public void add(final String hint) {
        Objects.requireNonNull(hint, "Null hint");
        hints.add(hint);
    }

    /// Tells whether no hint has been given.
    ///
    /// @return True if there is none.
    public boolean isEmpty() {
        return hints.isEmpty();
    }

    /// Gets the hints that have been given so far.
    ///
    /// @return A copy of the hints, in the order that they were given, each once.
    public List<String> list() {
        synchronized (hints) {
            return List.copyOf(hints);
        }
    }

    @Override
    public String toString() {
        return list().toString();
    }
}
