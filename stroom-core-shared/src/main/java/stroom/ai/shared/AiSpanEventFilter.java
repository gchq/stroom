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

import stroom.query.api.ColumnValueSelection;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.Objects;

/// A filter of a column of the table of a bar's events ([GetAiSpanEventsRequest]), as a dashboard table's column
/// filter: the text its values contain (in any case), and the values ticked in its list of values; an event is
/// listed if it passes both.
@JsonInclude(Include.NON_NULL)
@JsonPropertyOrder(alphabetic = true)
public class AiSpanEventFilter {

    @JsonProperty
    private final String column;
    @JsonProperty
    private final String contains;
    @JsonProperty
    private final ColumnValueSelection selection;

    /// @param column    The column filtered, by its id ([AiSpanEventField#getId()]).
    /// @param contains  The text its values contain, in any case, or null/blank for any.
    /// @param selection The values ticked in its list of values, or null for every value.
    @JsonCreator
    public AiSpanEventFilter(@JsonProperty("column") final String column,
                             @JsonProperty("contains") final String contains,
                             @JsonProperty("selection") final ColumnValueSelection selection) {
        this.column = column;
        this.contains = contains;
        this.selection = selection;
    }

    /// @return The column filtered, by its id.
    public String getColumn() {
        return column;
    }

    /// @return The text its values contain, in any case, or null/blank for any.
    public String getContains() {
        return contains;
    }

    /// @return The values ticked in its list of values, or null for every value.
    public ColumnValueSelection getSelection() {
        return selection;
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final AiSpanEventFilter that = (AiSpanEventFilter) o;
        return Objects.equals(column, that.column)
               && Objects.equals(contains, that.contains)
               && Objects.equals(selection, that.selection);
    }

    @Override
    public int hashCode() {
        return Objects.hash(column, contains, selection);
    }

    @Override
    public String toString() {
        return column + " contains " + contains + " " + selection;
    }
}
