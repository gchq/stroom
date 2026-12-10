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

/// A column of the table of the events a bar of a chat's chart is made of ([AiSpanEvents#getColumns()]): one of
/// those it shows by default ([AiSpanEventColumn]), or another column of the timeline's events table (decided by
/// the user 2026-11-30: every column of the events can be shown), by which an event's value is had
/// ([AiSpanEvent#get(String)]) and the table sorted and filtered.
@JsonInclude(Include.NON_NULL)
@JsonPropertyOrder(alphabetic = true)
public class AiSpanEventField {

    @JsonProperty
    private final String id;
    @JsonProperty
    private final String name;

    /// @param id   Its id: a default column's name ([AiSpanEventColumn#getId()]), else the events table's column's
    ///             name as its header has it.
    /// @param name Its heading.
    @JsonCreator
    public AiSpanEventField(@JsonProperty("id") final String id,
                            @JsonProperty("name") final String name) {
        this.id = id;
        this.name = name;
    }

    /// @return Its id.
    public String getId() {
        return id;
    }

    /// @return Its heading.
    public String getName() {
        return name;
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final AiSpanEventField that = (AiSpanEventField) o;
        return Objects.equals(id, that.id) && Objects.equals(name, that.name);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, name);
    }

    @Override
    public String toString() {
        return id + " (" + name + ")";
    }
}
