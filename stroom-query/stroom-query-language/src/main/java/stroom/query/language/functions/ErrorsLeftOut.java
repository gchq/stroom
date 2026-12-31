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

import stroom.query.language.functions.ref.LeftOut;

/// Counts the values of rows that an aggregate leaves out because they were an error, so that one bad row doesn't
/// spoil a total, and the search reports how many there were.
final class ErrorsLeftOut {

    private final LeftOut leftOut;
    private final String reason;
    // The row that each thread last counted, as a store gives an aggregate the same row once for each depth of its
    // groups, and for each window a row is copied to, which is one row left out and not several.
    private final ThreadLocal<Val[]> lastCounted = new ThreadLocal<>();

    private ErrorsLeftOut(final LeftOut leftOut, final String reason) {
        this.leftOut = leftOut;
        this.reason = reason;
    }

    /// Makes what counts the errors that an aggregate leaves out.
    ///
    /// @param expressionContext The context of the expression, whose counts the errors are added to, or null if
    ///                          the aggregate wasn't given one, when they aren't reported.
    /// @param function          The aggregate, as it is written, for the message.
    /// @return What counts them.
    static ErrorsLeftOut of(final ExpressionContext expressionContext, final Function function) {
        final LeftOut leftOut = expressionContext == null
                ? new LeftOut()
                : expressionContext.getLeftOut();
        return new ErrorsLeftOut(leftOut, "Values left out of " + function + " as errors");
    }

    /// Counts a value if it is an error, which the aggregate then leaves out. A row is counted once, however many
    /// times it is given, as a store gives it once for each depth of its groups.
    ///
    /// @param row   The values of the row, the same array each time the row is given.
    /// @param value The value that the aggregate worked out from the row.
    /// @return True if it is an error.
    boolean leaveOut(final Val[] row, final Val value) {
        if (value instanceof final ValErr error) {
            if (lastCounted.get() != row) {
                lastCounted.set(row);
                leftOut.add(reason, error.getMessage());
            }
            return true;
        }
        return false;
    }
}
