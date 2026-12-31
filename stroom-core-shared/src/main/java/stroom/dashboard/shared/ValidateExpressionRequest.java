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

package stroom.dashboard.shared;

import stroom.docref.DocRef;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Objects;

/// An expression to validate, with the data source whose fields it uses, so that it is checked against the types
/// that the data source declares for them, as a search checks it.
@JsonInclude(Include.NON_NULL)
public class ValidateExpressionRequest {

    @JsonProperty
    private final String expression;
    @JsonProperty
    private final DocRef dataSourceRef;

    /// @param expression    The expression.
    /// @param dataSourceRef The data source whose fields the expression uses, or `null` if it isn't known, when no
    ///                      field has a type.
    @JsonCreator
    public ValidateExpressionRequest(@JsonProperty("expression") final String expression,
                                     @JsonProperty("dataSourceRef") final DocRef dataSourceRef) {
        this.expression = expression;
        this.dataSourceRef = dataSourceRef;
    }

    /// @return The expression.
    public String getExpression() {
        return expression;
    }

    /// @return The data source whose fields the expression uses, or `null`.
    public DocRef getDataSourceRef() {
        return dataSourceRef;
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final ValidateExpressionRequest that = (ValidateExpressionRequest) o;
        return Objects.equals(expression, that.expression) && Objects.equals(dataSourceRef, that.dataSourceRef);
    }

    @Override
    public int hashCode() {
        return Objects.hash(expression, dataSourceRef);
    }

    @Override
    public String toString() {
        return "ValidateExpressionRequest{" +
               "expression='" + expression + '\'' +
               ", dataSourceRef=" + dataSourceRef +
               '}';
    }
}
