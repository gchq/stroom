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

/// One event of a bar of a chat's chart, as its timeline's events table holds it.
@JsonInclude(Include.NON_NULL)
@JsonPropertyOrder(alphabetic = true)
public class AiSpanEvent {

    @JsonProperty
    private final String time;
    @JsonProperty
    private final String label;
    @JsonProperty
    private final String type;
    @JsonProperty
    private final String host;
    @JsonProperty
    private final String account;
    @JsonProperty
    private final String object;
    @JsonProperty
    private final String streamId;
    @JsonProperty
    private final String eventId;

    /// @param time     When, as the table holds it (UTC, ISO 8601).
    /// @param label    What was done, in the imperative (e.g. `View Q3 board report`).
    /// @param type     Its type or kind.
    /// @param host     Its host.
    /// @param account  The account it was by, or null.
    /// @param object   What it acted on (its title, else its object), or null.
    /// @param streamId Its stream in Stroom, or null.
    /// @param eventId  Its event in the stream, or null.
    @JsonCreator
    public AiSpanEvent(@JsonProperty("time") final String time,
                       @JsonProperty("label") final String label,
                       @JsonProperty("type") final String type,
                       @JsonProperty("host") final String host,
                       @JsonProperty("account") final String account,
                       @JsonProperty("object") final String object,
                       @JsonProperty("streamId") final String streamId,
                       @JsonProperty("eventId") final String eventId) {
        this.time = time;
        this.label = label;
        this.type = type;
        this.host = host;
        this.account = account;
        this.object = object;
        this.streamId = streamId;
        this.eventId = eventId;
    }

    /// @return When.
    public String getTime() {
        return time;
    }

    /// @return What was done.
    public String getLabel() {
        return label;
    }

    /// @return Its type or kind.
    public String getType() {
        return type;
    }

    /// @return Its host.
    public String getHost() {
        return host;
    }

    /// @return The account it was by, or null.
    public String getAccount() {
        return account;
    }

    /// @return What it acted on, or null.
    public String getObject() {
        return object;
    }

    /// @return Its stream, or null.
    public String getStreamId() {
        return streamId;
    }

    /// @return Its event in the stream, or null.
    public String getEventId() {
        return eventId;
    }
}
