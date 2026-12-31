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

package stroom.query.shared;

import stroom.docref.DocRef;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.List;
import java.util.Objects;

/// A condition of an expression tree, as `lowerCase(Feed) = 'x'`, written in StroomQL in the editor of an
/// expression, for the server to read, giving the fields that it uses.
@JsonPropertyOrder(alphabetic = true)
@JsonInclude(Include.NON_NULL)
public class ReadConditionRequest {

    @JsonProperty
    private final String expression;
    @JsonProperty
    private final DocRef dataSource;
    @JsonProperty
    private final List<String> fieldNames;

    /// @param expression The condition, written in StroomQL.
    /// @param dataSource The data source whose fields it may use, or null if they aren't known, when any field is
    ///                   taken, unless there are field names.
    /// @param fieldNames The names of the fields that it may use where there is no data source, as in a receipt
    ///                   rule, or null.
    @JsonCreator
    public ReadConditionRequest(@JsonProperty("expression") final String expression,
                                @JsonProperty("dataSource") final DocRef dataSource,
                                @JsonProperty("fieldNames") final List<String> fieldNames) {
        this.expression = expression;
        this.dataSource = dataSource;
        this.fieldNames = fieldNames;
    }

    /// @return The condition, written in StroomQL.
    public String getExpression() {
        return expression;
    }

    /// @return The data source whose fields it may use, or null.
    public DocRef getDataSource() {
        return dataSource;
    }

    /// @return The names of the fields that it may use where there is no data source, or null.
    public List<String> getFieldNames() {
        return fieldNames;
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final ReadConditionRequest that = (ReadConditionRequest) o;
        return Objects.equals(expression, that.expression)
               && Objects.equals(dataSource, that.dataSource)
               && Objects.equals(fieldNames, that.fieldNames);
    }

    @Override
    public int hashCode() {
        return Objects.hash(expression, dataSource, fieldNames);
    }

    @Override
    public String toString() {
        return "ReadConditionRequest{expression='" + expression + "', dataSource=" + dataSource
               + ", fieldNames=" + fieldNames + '}';
    }
}
