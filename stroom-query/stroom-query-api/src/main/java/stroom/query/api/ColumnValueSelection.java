/*
 * Copyright 2025 Crown Copyright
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

package stroom.query.api;

import stroom.util.shared.AbstractBuilder;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;

import java.util.Collections;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

@JsonInclude(Include.NON_NULL)
public class ColumnValueSelection {

    @JsonProperty
    @JsonPropertyDescription("Selected values to include unless inverted in which case these are the values to exclude")
    private final Set<String> values;
    @JsonProperty
    @JsonPropertyDescription("Is the selection inverted, " +
                             "i.e. are all values to be included except for the selected ones")
    private final boolean invert;
    @JsonProperty
    @JsonPropertyDescription("Is a row with no value in the column selected, as the values are")
    private final boolean noValue;

    /// A selection of values with no value unselected.
    ///
    /// @param values The texts of the values that are selected.
    /// @param invert Whether the values are hidden rather than shown.
    public ColumnValueSelection(final Set<String> values,
                                final Boolean invert) {
        this(values, invert, false);
    }

    @JsonCreator
    public ColumnValueSelection(@JsonProperty("values") final Set<String> values,
                                @JsonProperty("invert") final Boolean invert,
                                @JsonProperty("noValue") final Boolean noValue) {
        this.values = values;
        this.invert = Objects.requireNonNullElse(invert, false);
        this.noValue = Objects.requireNonNullElse(noValue, false);
    }

    public Set<String> getValues() {
        return values;
    }

    public boolean isInvert() {
        return invert;
    }

    /// Whether a row with no value in the column is selected, as the values are: shown if the selection isn't
    /// inverted, and hidden if it is.
    ///
    /// @return True if no value is selected.
    public boolean isNoValue() {
        return noValue;
    }

    /// Whether a value is selected, where null is no value.
    ///
    /// @param value The text of a value, or null for no value.
    /// @return True if it is one of the values, or is null and no value is selected.
    public boolean isSelected(final String value) {
        return value == null
                ? noValue
                : values != null && values.contains(value);
    }

    /**
     * This filter is enabled if any values are selected or if the filter is inverted so only the selected values are
     * included.
     *
     * @return True if this filter is enabled.
     */
    @JsonIgnore
    public boolean isEnabled() {
        return !invert || noValue || (values != null && !values.isEmpty());
    }

    @Override
    public String toString() {
        return "ColumnValueSelection{" +
               "values=" + values +
               ", invert=" + invert +
               ", noValue=" + noValue +
               '}';
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final ColumnValueSelection that = (ColumnValueSelection) o;
        return invert == that.invert && noValue == that.noValue && Objects.equals(values, that.values);
    }

    @Override
    public int hashCode() {
        return Objects.hash(values, invert, noValue);
    }

    public static Builder builder() {
        return new Builder();
    }

    public Builder copy() {
        return new Builder(this);
    }

    public static final class Builder extends AbstractBuilder<ColumnValueSelection, Builder> {

        private Set<String> values;
        private boolean invert = true;
        private boolean noValue;

        private Builder() {
            values = new HashSet<>();
        }

        private Builder(final ColumnValueSelection columnValueSelection) {
            values(columnValueSelection.values).invert(columnValueSelection.invert);
            this.noValue = columnValueSelection.noValue;
        }

        public Builder values(final Set<String> values) {
            if (values != null) {
                this.values = new HashSet<>(values);
            } else {
                this.values = new HashSet<>();
            }
            return self();
        }

        /// Selects a value.
        ///
        /// @param value The text of the value, or null for no value.
        /// @return This.
        public Builder add(final String value) {
            if (value == null) {
                noValue = true;
            } else {
                this.values.add(value);
            }
            return self();
        }

        /// Unselects a value.
        ///
        /// @param value The text of the value, or null for no value.
        /// @return This.
        public Builder remove(final String value) {
            if (value == null) {
                noValue = false;
            } else {
                this.values.remove(value);
            }
            return self();
        }

        /// Sets whether a row with no value is selected.
        ///
        /// @param noValue True if no value is selected.
        /// @return This.
        public Builder noValue(final boolean noValue) {
            this.noValue = noValue;
            return self();
        }

        public Builder invert(final boolean invert) {
            this.invert = invert;
            return self();
        }

        public Builder clear() {
            values.clear();
            noValue = false;
            return self();
        }

        /// Selects a value that isn't selected, and unselects one that is.
        ///
        /// @param value The text of the value, or null for no value.
        /// @return This.
        public Builder toggle(final String value) {
            if (value == null) {
                noValue = !noValue;
            } else {
                if (values.contains(value)) {
                    values.remove(value);
                } else {
                    values.add(value);
                }
            }
            return self();
        }

        @Override
        protected Builder self() {
            return this;
        }

        @Override
        public ColumnValueSelection build() {
            return new ColumnValueSelection(
                    values == null || values.isEmpty()
                            ? Collections.emptySet()
                            : new HashSet<>(values),
                    invert,
                    noValue
            );
        }
    }
}
