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

package stroom.query.common.v2;

import stroom.query.api.Sort;
import stroom.query.api.Sort.SortDirection;
import stroom.query.language.functions.Val;

import java.io.Serializable;
import java.util.Comparator;
import java.util.function.Function;

public class CompiledSort implements Serializable {

    private static final long serialVersionUID = 719372020029496497L;

    private final int fieldIndex;
    private final int order;
    private final SortDirection direction;
    private final Comparator<Val> comparator;
    private final Function<Val, Val> sortValue;
    private final Comparator<Val> sortValueOrder;

    /// @param fieldIndex The index of the column sorted.
    /// @param sort       The sort.
    /// @param comparator The order of the column's values, ascending.
    public CompiledSort(final int fieldIndex,
                        final Sort sort,
                        final Comparator<Val> comparator) {
        this(fieldIndex, sort, Function.identity(), comparator);
    }

    /// @param fieldIndex     The index of the column sorted.
    /// @param sort           The sort.
    /// @param sortValue      Reads a value of the column as the sort compares it.
    /// @param sortValueOrder The order of what is read, ascending.
    public CompiledSort(final int fieldIndex,
                        final Sort sort,
                        final Function<Val, Val> sortValue,
                        final Comparator<Val> sortValueOrder) {
        this.fieldIndex = fieldIndex;
        if (sort.getOrder() != null) {
            this.order = sort.getOrder();
        } else {
            this.order = 0;
        }
        this.direction = sort.getDirection();
        this.sortValue = sortValue;
        this.sortValueOrder = sortValueOrder;
        this.comparator = (a, b) -> sortValueOrder.compare(sortValue.apply(a), sortValue.apply(b));
    }

    public int getFieldIndex() {
        return fieldIndex;
    }

    public int getOrder() {
        return order;
    }

    public SortDirection getDirection() {
        return direction;
    }

    public Comparator<Val> getComparator() {
        return comparator;
    }

    /// @return Reads a value of the column as the sort compares it, which a sort of many rows does once for each.
    public Function<Val, Val> getSortValue() {
        return sortValue;
    }

    /// @return The order of what [#getSortValue()] reads, ascending.
    public Comparator<Val> getSortValueOrder() {
        return sortValueOrder;
    }

    @Override
    public String toString() {
        return "CompiledSort{" +
                "fieldIndex=" + fieldIndex +
                ", order=" + order +
                ", direction=" + direction +
                ", comparator=" + comparator +
                '}';
    }
}
