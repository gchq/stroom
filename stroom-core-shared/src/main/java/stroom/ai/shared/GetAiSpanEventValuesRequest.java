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

package stroom.ai.shared;

import stroom.util.shared.PageRequest;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

/// A request for the distinct values of a column of the table of a bar's events, for its column filter's list of
/// values (as a dashboard table's): those of the bar's events, at most a cap of them, with how many events have
/// each; a value is available where an event of it passes the other columns' filters.
@JsonInclude(Include.NON_NULL)
@JsonPropertyOrder(alphabetic = true)
public class GetAiSpanEventValuesRequest {

    @JsonProperty
    private final GetAiSpanEventsRequest events;
    @JsonProperty
    private final String column;
    @JsonProperty
    private final String nameFilter;
    @JsonProperty
    private final PageRequest pageRequest;

    /// @param events      The table's request: the chat, the chart's table, the bar, the zone and the filters.
    /// @param column      The column whose values are listed, by its id ([AiSpanEventField#getId()]).
    /// @param nameFilter  The text the values listed contain, in any case, or null/blank for any.
    /// @param pageRequest The page of values, or null for the first page.
    @JsonCreator
    public GetAiSpanEventValuesRequest(@JsonProperty("events") final GetAiSpanEventsRequest events,
                                       @JsonProperty("column") final String column,
                                       @JsonProperty("nameFilter") final String nameFilter,
                                       @JsonProperty("pageRequest") final PageRequest pageRequest) {
        this.events = events;
        this.column = column;
        this.nameFilter = nameFilter;
        this.pageRequest = pageRequest;
    }

    /// @return The table's request.
    public GetAiSpanEventsRequest getEvents() {
        return events;
    }

    /// @return The column whose values are listed, by its id.
    public String getColumn() {
        return column;
    }

    /// @return The text the values listed contain, or null/blank for any.
    public String getNameFilter() {
        return nameFilter;
    }

    /// @return The page of values, or null for the first page.
    public PageRequest getPageRequest() {
        return pageRequest;
    }
}
