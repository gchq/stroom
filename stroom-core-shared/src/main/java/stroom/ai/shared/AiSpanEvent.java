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
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/// One event of a bar of a chat's chart, as its timeline's events table holds it: its value in each column of the
/// table of them ([AiSpanEvents#getColumns()]), by the column's id, and its stream and event in Stroom.
@JsonInclude(Include.NON_NULL)
@JsonPropertyOrder(alphabetic = true)
public class AiSpanEvent {

    @JsonProperty
    private final Map<String, String> values;
    @JsonProperty
    private final String streamId;
    @JsonProperty
    private final String eventId;

    /// @param values   Its value in each column, by the column's id ([AiSpanEventField#getId()]); a column it has
    ///                 no value in left out.
    /// @param streamId Its stream in Stroom, or null.
    /// @param eventId  Its event in the stream, or null.
    @JsonCreator
    public AiSpanEvent(@JsonProperty("values") final Map<String, String> values,
                       @JsonProperty("streamId") final String streamId,
                       @JsonProperty("eventId") final String eventId) {
        this.values = values == null
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(values));
        this.streamId = streamId;
        this.eventId = eventId;
    }

    /// @return Its value in each column, by the column's id.
    public Map<String, String> getValues() {
        return values;
    }

    /// @param columnId A column's id ([AiSpanEventField#getId()]).
    /// @return Its value in the column, or null for none.
    public String get(final String columnId) {
        return values.get(columnId);
    }

    /// @param column A default column.
    /// @return Its value in the column, or null for none.
    public String get(final AiSpanEventColumn column) {
        return values.get(column.getId());
    }

    /// @return When, as the table holds it ([AiSpanEventColumn#TIME]): in UTC (ISO 8601) as the events table holds
    /// it, in the chart's zone as a page shows it.
    @JsonIgnore
    public String getTime() {
        return get(AiSpanEventColumn.TIME);
    }

    /// @return Its stream, or null.
    public String getStreamId() {
        return streamId;
    }

    /// @return Its event in the stream, or null.
    public String getEventId() {
        return eventId;
    }

    @Override
    public String toString() {
        return values + " " + streamId + ":" + eventId;
    }
}
