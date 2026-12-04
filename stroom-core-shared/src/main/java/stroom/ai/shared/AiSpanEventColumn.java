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

/// The columns of the table of the events a bar of a chat's chart is made of ([AiSpanEvents]) that it shows by
/// default, in their default order: each a field of an event as the table shows it, by its id
/// ([AiSpanEventField#getId()], the constant's name). The table has the events table's other columns too, hidden
/// until the user shows them (decided by the user 2026-11-30).
public enum AiSpanEventColumn {

    /// When it happened, in the zone the table's times are shown in ([AiSpanEvents#getZone()]).
    TIME("Time"),
    /// What was done: its label.
    EVENT("Event"),
    /// Its type (else its kind).
    TYPE("Type"),
    /// The host it was on.
    HOST("Host"),
    /// The account it was by.
    ACCOUNT("Account"),
    /// What it acted on (its title, else its object).
    OBJECT("Object");

    private final String heading;

    AiSpanEventColumn(final String heading) {
        this.heading = heading;
    }

    /// @return The column's heading.
    public String getHeading() {
        return heading;
    }

    /// @return The column's id in the table ([AiSpanEventField#getId()]).
    public String getId() {
        return name();
    }

    /// @param id A column's id.
    /// @return The default column of that id, or null where it is none of them.
    public static AiSpanEventColumn of(final String id) {
        for (final AiSpanEventColumn column : values()) {
            if (column.name().equals(id)) {
                return column;
            }
        }
        return null;
    }
}
