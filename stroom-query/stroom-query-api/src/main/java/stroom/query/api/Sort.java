/*
 * Copyright 2020 Crown Copyright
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

import stroom.docref.HasDisplayValue;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.Objects;

@JsonPropertyOrder({"order", "direction", "caseSensitive", "nulls"})
@JsonInclude(Include.NON_NULL)
@Schema(description = "Describes the sorting applied to a field")
public final class Sort {

    @Schema(description = "Where multiple fields are sorted this value describes the sort order, with 0 being the " +
            "first field to sort on",
            example = "0",
            required = true)
    @JsonProperty
    private final Integer order;

    @Schema(description = "The direction to sort in, ASCENDING or DESCENDING",
            example = "ASCENDING",
            required = true)
    @JsonProperty
    private final SortDirection direction;

    @Schema(description = "True if text is sorted by its characters as they are, so that 'Z' is before 'a', and " +
            "false or absent if case is ignored, as sorts saved before this property were")
    @JsonProperty
    private final Boolean caseSensitive;

    @Schema(description = "Where nulls go, FIRST or LAST, whatever the direction, or absent for first when " +
            "ascending and last when descending")
    @JsonProperty
    private final SortNulls nulls;

    /// Makes a sort that ignores case, with nulls where its direction puts them.
    ///
    /// @param order     Where multiple fields are sorted, the place of this one, with 0 the first.
    /// @param direction The direction.
    public Sort(final Integer order,
                final SortDirection direction) {
        this(order, direction, null, null);
    }

    /// Makes a sort.
    ///
    /// @param order         Where multiple fields are sorted, the place of this one, with 0 the first.
    /// @param direction     The direction.
    /// @param caseSensitive True if text is sorted with case as it is, and false or null if case is ignored.
    /// @param nulls         Where nulls go, or null for where the direction puts them.
    @JsonCreator
    public Sort(@JsonProperty("order") final Integer order,
                @JsonProperty("direction") final SortDirection direction,
                @JsonProperty("caseSensitive") final Boolean caseSensitive,
                @JsonProperty("nulls") final SortNulls nulls) {
        this.order = order;
        this.direction = direction;
        this.caseSensitive = caseSensitive;
        this.nulls = nulls;
    }

    public Integer getOrder() {
        return order;
    }

    public SortDirection getDirection() {
        return direction;
    }

    /// @return True if text is sorted with case as it is, false if case is ignored, or null if the sort doesn't
    ///         say, which ignores case.
    public Boolean getCaseSensitive() {
        return caseSensitive;
    }

    /// @return True if text is sorted with case as it is; a sort that doesn't say ignores case.
    @JsonIgnore
    public boolean isCaseSensitive() {
        return Boolean.TRUE.equals(caseSensitive);
    }

    /// @return Where nulls go, or null for where the direction puts them.
    public SortNulls getNulls() {
        return nulls;
    }

    /// @return True if nulls go first: where the sort says, or else when it is ascending.
    @JsonIgnore
    public boolean isNullsFirst() {
        if (nulls != null) {
            return nulls == SortNulls.FIRST;
        }
        return direction != SortDirection.DESCENDING;
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final Sort sort = (Sort) o;

//        // TODO : REMOVE - GWT DEBUG
//        final boolean b1 = Objects.equals(order, sort.order);
//        final boolean b2 = direction == sort.direction;

        return Objects.equals(order, sort.order) &&
                direction == sort.direction &&
                Objects.equals(caseSensitive, sort.caseSensitive) &&
                nulls == sort.nulls;
    }

    @Override
    public int hashCode() {
        return Objects.hash(order, direction, caseSensitive, nulls);
    }

    @Override
    public String toString() {
        return "Sort{" +
                "order=" + order +
                ", direction=" + direction +
                ", caseSensitive=" + caseSensitive +
                ", nulls=" + nulls +
                '}';
    }

    public static Builder builder() {
        return new Builder();
    }

    public Builder copy() {
        return new Builder(this);
    }

    public enum SortDirection implements HasDisplayValue {
        ASCENDING("Ascending"),
        DESCENDING("Descending");

        private final String displayValue;

        SortDirection(final String displayValue) {
            this.displayValue = displayValue;
        }

        @Override
        public String getDisplayValue() {
            return displayValue;
        }
    }

    /// Where a sort puts nulls, whatever its direction.
    public enum SortNulls implements HasDisplayValue {
        FIRST("Nulls First"),
        LAST("Nulls Last");

        private final String displayValue;

        SortNulls(final String displayValue) {
            this.displayValue = displayValue;
        }

        @Override
        public String getDisplayValue() {
            return displayValue;
        }
    }

    /**
     * Builder for constructing a {@link Sort sort}
     */
    public static final class Builder {

        private Integer order;
        private SortDirection direction;
        private Boolean caseSensitive;
        private SortNulls nulls;

        private Builder() {
        }

        private Builder(final Sort sort) {
            this.order = sort.order;
            this.direction = sort.direction;
            this.caseSensitive = sort.caseSensitive;
            this.nulls = sort.nulls;
        }

        /**
         * @param value Where multiple fields are sorted this value describes the sort order,
         *              with 0 being the first field to sort on
         * @return The {@link Builder}, enabling method chaining
         */
        public Builder order(final Integer value) {
            this.order = value;
            return this;
        }

        /**
         * @param value The direction to sort in, ASCENDING or DESCENDING
         * @return The {@link Builder}, enabling method chaining
         */
        public Builder direction(final SortDirection value) {
            this.direction = value;
            return this;
        }

        /// @param value True if text is sorted with case as it is, and false or null if case is ignored.
        /// @return The [Builder], enabling method chaining.
        public Builder caseSensitive(final Boolean value) {
            this.caseSensitive = value;
            return this;
        }

        /// @param value Where nulls go, or null for where the direction puts them.
        /// @return The [Builder], enabling method chaining.
        public Builder nulls(final SortNulls value) {
            this.nulls = value;
            return this;
        }

        public Sort build() {
            return new Sort(order, direction, caseSensitive, nulls);
        }
    }
}
