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

/// The events a bar of a chat's chart is made of, in time order, at most a cap of them.
@JsonInclude(Include.NON_NULL)
@JsonPropertyOrder(alphabetic = true)
public class AiSpanEvents {

    @JsonProperty
    private final List<AiSpanEvent> events;
    @JsonProperty
    private final int total;
    @JsonProperty
    private final String message;

    /// @param events  The events, in time order, at most the cap.
    /// @param total   How many it is made of in all.
    /// @param message Why there are none, where there are none for a reason (e.g. no events table), or null.
    @JsonCreator
    public AiSpanEvents(@JsonProperty("events") final List<AiSpanEvent> events,
                        @JsonProperty("total") final Integer total,
                        @JsonProperty("message") final String message) {
        this.events = events == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(events));
        this.total = Objects.requireNonNullElse(total, this.events.size());
        this.message = message;
    }

    /// @return The events, in time order.
    public List<AiSpanEvent> getEvents() {
        return events;
    }

    /// @return How many it is made of in all.
    public int getTotal() {
        return total;
    }

    /// @return Why there are none, or null.
    public String getMessage() {
        return message;
    }
}
