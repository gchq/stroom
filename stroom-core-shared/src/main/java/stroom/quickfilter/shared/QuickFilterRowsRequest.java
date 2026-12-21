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

package stroom.quickfilter.shared;

import stroom.util.shared.SerialisationTestConstructor;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// The rows of a list that only the browser has, with the text of its quick filter, for the server to say which
/// match, as it reads every quick filter.
@JsonInclude(Include.NON_NULL)
public class QuickFilterRowsRequest {

    @JsonProperty
    private final String filter;
    @JsonProperty
    private final List<String> defaultFields;
    @JsonProperty
    private final List<String> fields;
    @JsonProperty
    private final List<Map<String, List<String>>> rows;

    /// A request.
    ///
    /// @param filter        The text of the quick filter.
    /// @param defaultFields The fields that a term with no name looks in.
    /// @param fields        Every field that a term may name, which are text.
    /// @param rows          The rows, each the texts of its fields by name, a field having none, one or more.
    @JsonCreator
    public QuickFilterRowsRequest(@JsonProperty("filter") final String filter,
                                  @JsonProperty("defaultFields") final List<String> defaultFields,
                                  @JsonProperty("fields") final List<String> fields,
                                  @JsonProperty("rows") final List<Map<String, List<String>>> rows) {
        this.filter = filter;
        this.defaultFields = Objects.requireNonNullElse(defaultFields, Collections.emptyList());
        this.fields = Objects.requireNonNullElse(fields, Collections.emptyList());
        this.rows = Objects.requireNonNullElse(rows, Collections.emptyList());
    }

    @SerialisationTestConstructor
    private QuickFilterRowsRequest() {
        this("test", List.of("name"), List.of("name"), List.of(Map.of("name", List.of("a"))));
    }

    /// @return The text of the quick filter.
    public String getFilter() {
        return filter;
    }

    /// @return The fields that a term with no name looks in.
    public List<String> getDefaultFields() {
        return defaultFields;
    }

    /// @return Every field that a term may name.
    public List<String> getFields() {
        return fields;
    }

    /// @return The rows, each the texts of its fields by name.
    public List<Map<String, List<String>>> getRows() {
        return rows;
    }

    @Override
    public String toString() {
        return "QuickFilterRowsRequest{" +
               "filter='" + filter + '\'' +
               ", fields=" + fields +
               ", rows=" + rows.size() +
               '}';
    }
}
