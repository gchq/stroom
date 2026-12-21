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
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.Objects;

/// The rows that a StroomQL `expand` clause makes of each row: one for each value of a list, as in `expand Groups`.
///
/// The value of each row is held as a field of the row that only the table reads, which the clauses after `expand`
/// read in place of the list, and so does its position if `with index` names one.
@JsonPropertyOrder({"expression", "valueField", "indexField"})
@JsonInclude(Include.NON_NULL)
public final class Expansion {

    @JsonProperty
    private final String expression;
    @JsonProperty
    private final String valueField;
    @JsonProperty
    private final String indexField;

    /// Creates the expansion of a list.
    ///
    /// @param expression The expression that gives the list of each row.
    /// @param valueField The field of the table that holds the one value of each row made.
    /// @param indexField The field of the table that holds the position of the value, from 0, or `null` if
    ///                   `with index` isn't written.
    @JsonCreator
    public Expansion(@JsonProperty("expression") final String expression,
                     @JsonProperty("valueField") final String valueField,
                     @JsonProperty("indexField") final String indexField) {
        this.expression = expression;
        this.valueField = valueField;
        this.indexField = indexField;
    }

    /// Gets the expression that gives the list of each row.
    ///
    /// @return The expression.
    public String getExpression() {
        return expression;
    }

    /// Gets the field of the table that holds the one value of each row made.
    ///
    /// @return The name of the field.
    public String getValueField() {
        return valueField;
    }

    /// Gets the field of the table that holds the position of the value, from 0.
    ///
    /// @return The name of the field, or `null` if `with index` isn't written.
    public String getIndexField() {
        return indexField;
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final Expansion that = (Expansion) o;
        return Objects.equals(expression, that.expression) &&
               Objects.equals(valueField, that.valueField) &&
               Objects.equals(indexField, that.indexField);
    }

    @Override
    public int hashCode() {
        return Objects.hash(expression, valueField, indexField);
    }

    @Override
    public String toString() {
        return "Expansion{" +
               "expression='" + expression + '\'' +
               ", valueField='" + valueField + '\'' +
               ", indexField='" + indexField + '\'' +
               '}';
    }
}
