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

package stroom.query.client;

import java.util.List;
import java.util.Objects;

/// A condition of an expression tree that isn't a field compared with a value, written in StroomQL, as
/// `lowerCase(Feed) = 'x'`. Its editor writes its text, which the server reads, giving the names of the fields that
/// it uses, or why it can't be read.
public final class ConditionItem extends Item {

    private String expression;
    private List<String> fields;
    private String invalidReason;
    // Whether the server is still to read its text.
    private boolean unchecked;
    // Whether the server couldn't be asked to read its text, as when it can't be reached, so it is asked again.
    private boolean readFailed;

    /// @param expression The condition, written in StroomQL.
    /// @param fields     The names of the fields that it uses, or null if it uses none.
    public ConditionItem(final String expression, final List<String> fields) {
        this.expression = expression;
        this.fields = fields;
    }

    /// @return The condition, written in StroomQL.
    public String getExpression() {
        return expression;
    }

    /// @return The names of the fields that it uses, or null if it uses none.
    public List<String> getFields() {
        return fields;
    }

    /// Sets the text of the condition, as it is typed, to be read by the server ([#checked]).
    ///
    /// @param expression The condition, written in StroomQL.
    /// @return Whether it changed, when the server is to read it.
    public boolean write(final String expression) {
        if (Objects.equals(this.expression, expression)) {
            return false;
        }
        this.expression = expression;
        invalidReason = null;
        unchecked = true;
        readFailed = false;
        return true;
    }

    /// Gives the condition what the server read of its text.
    ///
    /// @param expression    The text that it read, which the condition is checked against, as it may have changed.
    /// @param fields        The names of the fields that it uses, if it could be read.
    /// @param invalidReason Why it couldn't be read, or null if it could.
    public void checked(final String expression, final List<String> fields, final String invalidReason) {
        if (Objects.equals(this.expression, expression)) {
            this.fields = fields;
            this.invalidReason = invalidReason;
            unchecked = false;
            readFailed = false;
        }
    }

    /// Has the condition read again if the server couldn't be asked to read it ([#readFailed]).
    ///
    /// @return Whether the server is to read it again.
    public boolean retryRead() {
        if (!readFailed) {
            return false;
        }
        invalidReason = null;
        unchecked = true;
        readFailed = false;
        return true;
    }

    /// Notes that the server couldn't be asked to read the condition, as when it can't be reached. The condition
    /// can't be kept until it is read again ([#retryRead()]).
    ///
    /// @param expression The text that was to be read, which the condition is checked against.
    /// @param reason     Why it couldn't be read.
    public void readFailed(final String expression, final String reason) {
        if (Objects.equals(this.expression, expression)) {
            invalidReason = reason;
            unchecked = false;
            readFailed = true;
        }
    }

    /// @return Whether the server is still to read its text.
    public boolean isUnchecked() {
        return unchecked;
    }

    /// @return Whether the server is to read its text, as it hasn't, or couldn't be asked to.
    public boolean needsRead() {
        return unchecked || readFailed;
    }

    @Override
    public String getInvalidReason() {
        if (expression == null || expression.trim().isEmpty()) {
            return "Must have a condition, written in StroomQL, as lowerCase(Feed) = 'x'";
        } else if (invalidReason != null) {
            return invalidReason;
        } else if (unchecked) {
            // Its fields aren't yet known, and a search refuses a condition whose fields don't match its text
            return "The condition is still being read; try again";
        }
        return null;
    }

    /// @return A copy of the condition. One that the server is still to read is to be read again ([#needsRead()]),
    /// as what the server reads of the condition is given to it, not to its copy.
    public ConditionItem copy() {
        final ConditionItem copy = new ConditionItem(expression, fields);
        if (needsRead()) {
            copy.unchecked = true;
        } else {
            copy.invalidReason = invalidReason;
        }
        copy.setEnabled(isEnabled());
        return copy;
    }

    @Override
    public String toString() {
        return expression == null
                ? ""
                : expression;
    }
}
