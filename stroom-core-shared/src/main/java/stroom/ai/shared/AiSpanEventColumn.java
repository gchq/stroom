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

/// A column of the table of the events a bar of a chat's chart is made of ([AiSpanEvents]), by which it is sorted
/// and filtered: each a field of an event ([AiSpanEvent]) as the table shows it.
public enum AiSpanEventColumn {

    /// When it happened, in the zone the table's times are shown in ([AiSpanEvents#getZone()]).
    TIME("Time"),
    /// What was done: its label.
    EVENT("Event"),
    /// Its type.
    TYPE("Type"),
    /// The host it was on.
    HOST("Host"),
    /// The account it was by.
    ACCOUNT("Account"),
    /// What it acted on.
    OBJECT("Object");

    private final String heading;

    AiSpanEventColumn(final String heading) {
        this.heading = heading;
    }

    /// @return The column's heading.
    public String getHeading() {
        return heading;
    }

    /// @param event An event.
    /// @return Its value in the column, as the table shows it, or null for none.
    public String of(final AiSpanEvent event) {
        return switch (this) {
            case TIME -> event.getTime();
            case EVENT -> event.getLabel();
            case TYPE -> event.getType();
            case HOST -> event.getHost();
            case ACCOUNT -> event.getAccount();
            case OBJECT -> event.getObject();
        };
    }
}
