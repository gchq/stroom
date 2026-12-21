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

package stroom.query.common.v2;

import stroom.query.api.ExpressionItem;
import stroom.query.language.functions.ValuesConsumer;
import stroom.query.language.functions.ref.LeftOut;

/// Is told of each row that a condition leaves out because the condition was an error for it, as a comparison of
/// two kinds of value is. A condition that is an error keeps no row, even under `not`, and is reported so that a
/// mistake isn't quietly lost.
@FunctionalInterface
public interface ConditionErrors {

    /// The clause of a query whose condition is a `where`.
    String WHERE = "where";
    /// The clause of a query whose condition is a `filter`.
    String FILTER = "filter";
    /// The clause of a query whose condition is a `having`.
    String HAVING = "having";

    /// Is told of a row that is left out.
    ///
    /// @param message The message of the error.
    void add(String message);

    /// Counts the rows that a clause of a search leaves out, for the search to report.
    ///
    /// @param leftOut The counts of the search.
    /// @param clause  The clause, as [#WHERE].
    /// @return What counts them.
    static ConditionErrors counted(final LeftOut leftOut, final String clause) {
        final String reason = "Rows left out as the " + clause + " condition was an error";
        return message -> leftOut.add(reason, message);
    }

    /// Counts the rows that `having` leaves out of a page of a table, which are only those read to make the page, so
    /// can change from one page to the next.
    ///
    /// @param leftOut The counts of the page.
    /// @return What counts them.
    static ConditionErrors countedForPage(final LeftOut leftOut) {
        final String reason = "Rows read for this page and left out as the " + HAVING + " condition was an error";
        return message -> leftOut.add(reason, message);
    }

    /// Counts the rows that a source leaves out of a search because its `where` was an error for them, if the rows
    /// are for a search, and otherwise logs them.
    ///
    /// @param consumer What the source gives the rows to.
    /// @param where    The condition, which the log names.
    /// @return What counts or logs them.
    static ConditionErrors where(final ValuesConsumer consumer, final ExpressionItem where) {
        final LeftOut leftOut = consumer == null
                ? null
                : consumer.getLeftOut();
        return leftOut == null
                ? logged(String.valueOf(where))
                : counted(leftOut, WHERE);
    }

    /// Logs the rows that a condition leaves out, for a condition that isn't part of a search, as of a rule, which
    /// has nowhere else to report them. The first is logged as a warning, and then a count once every ten minutes.
    ///
    /// @param condition The condition, as it is written, which the log names.
    /// @return What logs them.
    static ConditionErrors logged(final String condition) {
        final String reason = "Rows left out as the condition '" + condition + "' was an error";
        return message -> LeftOutLog.add(reason, message);
    }
}
