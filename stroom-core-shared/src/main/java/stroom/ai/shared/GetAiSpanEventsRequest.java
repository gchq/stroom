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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/// A request for a page of the events a bar of a chat's chart is made of: the chart's table (its `%% table`) and the
/// bar's id, its events read from the events table beside it; the zone the chart's times are in (as its title
/// says it), for the table's times; and the page wanted, sorted by a column and filtered by any (asked for by the
/// user 2026-11-29: a paged, sortable, filterable grid in place of the first 500 events).
@JsonInclude(Include.NON_NULL)
@JsonPropertyOrder(alphabetic = true)
public class GetAiSpanEventsRequest {

    @JsonProperty
    private final int chatId;
    @JsonProperty
    private final String table;
    @JsonProperty
    private final String id;
    @JsonProperty
    private final String zone;
    @JsonProperty
    private final PageRequest pageRequest;
    @JsonProperty
    private final String sortColumn;
    @JsonProperty
    private final boolean sortDescending;
    @JsonProperty
    private final List<AiSpanEventFilter> filters;

    /// @param chatId The chat.
    /// @param table  The chart's table, a workspace path.
    /// @param id     The bar's id (its row's in the table).
    public GetAiSpanEventsRequest(final Integer chatId, final String table, final String id) {
        this(chatId, table, id, null, null, null, null, null);
    }

    /// @param chatId         The chat.
    /// @param table          The chart's table, a workspace path.
    /// @param id             The bar's id (its row's in the table).
    /// @param zone           The zone the chart's times are in, as its title says it (`UTC`, `GMT +11:00`,
    ///                       `GMT +10:00 / +11:00`), or null where it doesn't say.
    /// @param pageRequest    The page wanted, or null for every event.
    /// @param sortColumn     The column sorted by, by its id ([AiSpanEventField#getId()]), or null for time order.
    /// @param sortDescending True to sort it last first.
    /// @param filters        The columns' filters, or null for none.
    @JsonCreator
    public GetAiSpanEventsRequest(@JsonProperty("chatId") final Integer chatId,
                                  @JsonProperty("table") final String table,
                                  @JsonProperty("id") final String id,
                                  @JsonProperty("zone") final String zone,
                                  @JsonProperty("pageRequest") final PageRequest pageRequest,
                                  @JsonProperty("sortColumn") final String sortColumn,
                                  @JsonProperty("sortDescending") final Boolean sortDescending,
                                  @JsonProperty("filters") final List<AiSpanEventFilter> filters) {
        this.chatId = Objects.requireNonNullElse(chatId, 0);
        this.table = table;
        this.id = id;
        this.zone = zone;
        this.pageRequest = pageRequest;
        this.sortColumn = sortColumn;
        this.sortDescending = Boolean.TRUE.equals(sortDescending);
        this.filters = filters == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(filters));
    }

    /// @return The chat.
    public int getChatId() {
        return chatId;
    }

    /// @return The chart's table.
    public String getTable() {
        return table;
    }

    /// @return The bar's id.
    public String getId() {
        return id;
    }

    /// @return The zone the chart's times are in, as its title says it, or null where it doesn't say.
    public String getZone() {
        return zone;
    }

    /// @return The page wanted, or null for every event.
    public PageRequest getPageRequest() {
        return pageRequest;
    }

    /// @return The column sorted by, by its id, or null for time order.
    public String getSortColumn() {
        return sortColumn;
    }

    /// @return True to sort it last first.
    public boolean isSortDescending() {
        return sortDescending;
    }

    /// @return The columns' filters.
    public List<AiSpanEventFilter> getFilters() {
        return filters;
    }
}
