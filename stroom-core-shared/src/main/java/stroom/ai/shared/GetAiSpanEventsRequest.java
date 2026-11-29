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

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.Objects;

/// A request for the events a bar of a chat's chart is made of: the chart's table (its `%% table`) and the bar's
/// id, its events read from the events table beside it.
@JsonInclude(Include.NON_NULL)
@JsonPropertyOrder(alphabetic = true)
public class GetAiSpanEventsRequest {

    @JsonProperty
    private final int chatId;
    @JsonProperty
    private final String table;
    @JsonProperty
    private final String id;

    /// @param chatId The chat.
    /// @param table  The chart's table, a workspace path.
    /// @param id     The bar's id (its row's in the table).
    @JsonCreator
    public GetAiSpanEventsRequest(@JsonProperty("chatId") final Integer chatId,
                                  @JsonProperty("table") final String table,
                                  @JsonProperty("id") final String id) {
        this.chatId = Objects.requireNonNullElse(chatId, 0);
        this.table = table;
        this.id = id;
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
}
