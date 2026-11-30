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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/// A page of the events a bar of a chat's chart is made of, sorted and filtered as asked
/// ([GetAiSpanEventsRequest]), with how many it is made of and how many pass the filters, and the zone their times
/// are shown in.
@JsonInclude(Include.NON_NULL)
@JsonPropertyOrder(alphabetic = true)
public class AiSpanEvents {

    @JsonProperty
    private final List<AiSpanEventField> columns;
    @JsonProperty
    private final List<AiSpanEvent> events;
    @JsonProperty
    private final int total;
    @JsonProperty
    private final int filtered;
    @JsonProperty
    private final int offset;
    @JsonProperty
    private final String zone;
    @JsonProperty
    private final String zoneNote;
    @JsonProperty
    private final String message;

    /// @param events  The events, in time order.
    /// @param total   How many it is made of in all.
    /// @param message Why there are none, where there are none for a reason (e.g. no events table), or null.
    public AiSpanEvents(final List<AiSpanEvent> events, final Integer total, final String message) {
        this(List.of(), events, total, total, 0, null, null, message);
    }

    /// @param columns The columns of the table of them, the default ones ([AiSpanEventColumn]) first.
    /// @param events  The events, in time order.
    /// @param total   How many it is made of in all.
    /// @param message Why there are none, where there are none for a reason (e.g. no events table), or null.
    public AiSpanEvents(final List<AiSpanEventField> columns,
                        final List<AiSpanEvent> events,
                        final Integer total,
                        final String message) {
        this(columns, events, total, total, 0, null, null, message);
    }

    /// @param columns  The columns of the table of them (decided by the user 2026-11-30: every column of the events
    ///                 table): the default ones ([AiSpanEventColumn]) first, then the events table's others, each
    ///                 event's values by their ids.
    /// @param events   The page of events, their times shown in the zone.
    /// @param total    How many the bar is made of in all.
    /// @param filtered How many of them pass the filters (the total where there are none).
    /// @param offset   Where the page starts among those.
    /// @param zone     The zone the times are shown in, as the chart says it (e.g. `UTC`, `GMT +11:00`), or null
    ///                 for UTC.
    /// @param zoneNote Why the times are in UTC though the chart's aren't, or don't say a zone; null where they are
    ///                 the chart's.
    /// @param message  Why there are none, where there are none for a reason (e.g. no events table), or null.
    @JsonCreator
    public AiSpanEvents(@JsonProperty("columns") final List<AiSpanEventField> columns,
                        @JsonProperty("events") final List<AiSpanEvent> events,
                        @JsonProperty("total") final Integer total,
                        @JsonProperty("filtered") final Integer filtered,
                        @JsonProperty("offset") final Integer offset,
                        @JsonProperty("zone") final String zone,
                        @JsonProperty("zoneNote") final String zoneNote,
                        @JsonProperty("message") final String message) {
        this.columns = columns == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(columns));
        this.events = events == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(events));
        this.total = Objects.requireNonNullElse(total, this.events.size());
        this.filtered = Objects.requireNonNullElse(filtered, this.total);
        this.offset = Objects.requireNonNullElse(offset, 0);
        this.zone = zone;
        this.zoneNote = zoneNote;
        this.message = message;
    }

    /// @return The columns of the table of them, the default ones first; none where there are no events for a
    /// reason.
    public List<AiSpanEventField> getColumns() {
        return columns;
    }

    /// @return The page of events.
    public List<AiSpanEvent> getEvents() {
        return events;
    }

    /// @return How many the bar is made of in all.
    public int getTotal() {
        return total;
    }

    /// @return How many of them pass the filters.
    public int getFiltered() {
        return filtered;
    }

    /// @return Where the page starts among those that pass the filters.
    public int getOffset() {
        return offset;
    }

    /// @return The zone the times are shown in, as the chart says it, or null for UTC.
    public String getZone() {
        return zone;
    }

    /// @return Why the times are in UTC though the chart's aren't (or it doesn't say), or null.
    public String getZoneNote() {
        return zoneNote;
    }

    /// @return Why there are none, or null.
    public String getMessage() {
        return message;
    }
}
