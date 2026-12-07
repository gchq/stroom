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

package stroom.query.api;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

/// A condition of an expression tree that isn't a field compared with a value, as `lowerCase(UserId) = 'a'`,
/// `x is distinct from y` or `Name like 'a%'`, held as the text of StroomQL that it is written in. It is read by the
/// grammar of StroomQL on the server, which also gives the names of the fields that it uses.
@JsonPropertyOrder({
        "expression",
        "fields"
})
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(name = "ExpressionCondition",
        description = "A condition in a query expression tree, written in StroomQL, that isn't a field compared " +
                      "with a value")
public final class ExpressionCondition extends ExpressionItem {

    // The operators that compare two values.
    private static final List<String> COMPARISONS = List.of("=", "==", "!=", "<", "<=", ">", ">=");

    @Schema(description = "The condition, written in StroomQL, as in lowerCase(UserId) = 'a'")
    @JsonProperty
    private final String expression;

    @Schema(description = "The names of the fields that the condition uses")
    @JsonProperty
    private final List<String> fields;

    /// Creates a condition.
    ///
    /// @param enabled    Whether the condition is enabled, or null for enabled.
    /// @param expression The condition, written in StroomQL.
    /// @param fields     The names of the fields that the condition uses.
    @JsonCreator
    public ExpressionCondition(@JsonProperty("enabled") final Boolean enabled,
                               @JsonProperty("expression") final String expression,
                               @JsonProperty("fields") final List<String> fields) {
        super(enabled);
        this.expression = expression;
        this.fields = fields == null || fields.isEmpty()
                ? null
                : Collections.unmodifiableList(new ArrayList<>(fields));
    }

    /// @return The condition, written in StroomQL.
    public String getExpression() {
        return expression;
    }

    /// @return The names of the fields that the condition uses, or null if it uses none.
    public List<String> getFields() {
        return fields;
    }

    /// The reason a source that can only search by terms gives for refusing this condition.
    ///
    /// @return The reason.
    public String notSearchableMessage() {
        final String message = "The condition '" + expression + "' isn't a field compared with a value, which this "
                               + "can't yet search by";
        final String name = comparedName();
        return name == null
                ? message
                : message + ". If '" + name + "' is text, and not a field, it is written in quotes, as '" + name + "'";
    }

    // The name that a field is compared with, as `Feed = TEST_FEED` compares Feed with TEST_FEED, which a user who
    // means text may have written without quotes, or null if the condition isn't one name compared with another.
    private String comparedName() {
        if (expression == null || fields == null || fields.size() != 2) {
            return null;
        }
        final String text = expression.trim();
        final String field = fields.get(0);
        final String name = fields.get(1);
        if (!text.startsWith(field) || !text.endsWith(name) || text.length() <= field.length() + name.length()) {
            return null;
        }
        final String operator = text.substring(field.length(), text.length() - name.length()).trim();
        return COMPARISONS.contains(operator)
                ? name
                : null;
    }

    @Override
    public boolean containsField(final String... fields) {
        if (fields != null && this.fields != null) {
            for (final String field : fields) {
                if (this.fields.contains(field)) {
                    return true;
                }
            }
        }
        return false;
    }

    /// A condition has no terms, so no term of it matches.
    @Override
    public boolean containsTerm(final Predicate<ExpressionTerm> predicate) {
        Objects.requireNonNull(predicate);
        return false;
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        if (!super.equals(o)) {
            return false;
        }
        final ExpressionCondition that = (ExpressionCondition) o;
        return Objects.equals(expression, that.expression) && Objects.equals(fields, that.fields);
    }

    @Override
    public int hashCode() {
        return Objects.hash(super.hashCode(), expression, fields);
    }

    @Override
    void append(final StringBuilder sb, final String pad, final boolean singleLine) {
        if (enabled()) {
            //noinspection SizeReplaceableByIsEmpty // Cos GWT
            if (!singleLine && sb.length() > 0) {
                sb.append("\n");
                sb.append(pad);
            }
            if (expression != null) {
                sb.append(expression);
            }
        }
    }

    /// @return A builder of a condition.
    public static Builder builder() {
        return new Builder();
    }

    /// @return A builder that starts as a copy of this condition.
    public Builder copy() {
        return new Builder(this);
    }


    // --------------------------------------------------------------------------------


    /// Builder for constructing an [ExpressionCondition].
    public static final class Builder extends ExpressionItem.Builder<ExpressionCondition, Builder> {

        private String expression;
        private List<String> fields;

        private Builder() {
        }

        private Builder(final ExpressionCondition condition) {
            super(condition);
            this.expression = condition.expression;
            this.fields = condition.fields;
        }

        /// @param expression The condition, written in StroomQL.
        /// @return This builder.
        public Builder expression(final String expression) {
            this.expression = expression;
            return this;
        }

        /// @param fields The names of the fields that the condition uses.
        /// @return This builder.
        public Builder fields(final List<String> fields) {
            this.fields = fields;
            return this;
        }

        @Override
        public ExpressionCondition build() {
            return new ExpressionCondition(enabled, expression, fields);
        }

        @Override
        Builder self() {
            return this;
        }
    }
}
