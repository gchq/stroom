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

package stroom.query.language.functions;

import java.util.Locale;
import java.util.Map;

/// The names that were functions once and are not now, each with what to write in its place, so that one is refused
/// with that and never as an unknown function. It is the one table of them.
final class RemovedFunctions {

    private static final Map<String, String> HINTS = Map.of(
            "makedate", "'makeDate' is not a function. A date is made from a year, a month and a day by "
                        + "date(y, m, d)",
            "makedatetime", "'makeDateTime' is not a function. A datetime is made from numbers by "
                            + "atTime(date(y, m, d), duration(h, m, s)), and from constant text by "
                            + "datetime('2024-07-01T09:30:00Z')",
            "makeperiod", "'makePeriod' is not a function. A period is made from years, months and days by "
                          + "period(Y, M, D)",
            "makeduration", "'makeDuration' is not a function. A duration is made from hours, minutes and "
                            + "seconds by duration(h, m, s)");

    private RemovedFunctions() {
    }

    /// Gets what to write in place of a name that was a function once.
    ///
    /// @param name The name, in any case.
    /// @return The message, which is fit to show the query's author, or `null` if the name was never a function
    ///         that has been removed.
    static String hint(final String name) {
        return HINTS.get(name.toLowerCase(Locale.ROOT));
    }
}
