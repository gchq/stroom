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

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.List;
import java.util.Objects;

/// What the server read of a condition written in StroomQL: the names of the fields that it uses, or why it can't be
/// read.
@JsonPropertyOrder(alphabetic = true)
@JsonInclude(Include.NON_NULL)
public class ReadConditionResult {

    @JsonProperty
    private final List<String> fields;
    @JsonProperty
    private final String error;

    /// @param fields The names of the fields that the condition uses, in order, if it could be read.
    /// @param error  Why it can't be read, or null if it can.
    @JsonCreator
    public ReadConditionResult(@JsonProperty("fields") final List<String> fields,
                               @JsonProperty("error") final String error) {
        this.fields = fields;
        this.error = error;
    }

    /// @param fields The names of the fields that the condition uses, in order.
    /// @return A result of a condition that could be read.
    public static ReadConditionResult read(final List<String> fields) {
        return new ReadConditionResult(fields, null);
    }

    /// @param error Why the condition can't be read.
    /// @return A result of a condition that can't be read.
    public static ReadConditionResult failed(final String error) {
        return new ReadConditionResult(null, error);
    }

    /// @return The names of the fields that the condition uses, or null if it can't be read.
    public List<String> getFields() {
        return fields;
    }

    /// @return Why the condition can't be read, or null if it can.
    public String getError() {
        return error;
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final ReadConditionResult that = (ReadConditionResult) o;
        return Objects.equals(fields, that.fields) && Objects.equals(error, that.error);
    }

    @Override
    public int hashCode() {
        return Objects.hash(fields, error);
    }

    @Override
    public String toString() {
        return "ReadConditionResult{fields=" + fields + ", error='" + error + "'}";
    }
}
