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

import stroom.query.api.Sort.SortDirection;
import stroom.query.language.functions.Val;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;

public class CompiledSorter<E extends Item> implements Comparator<E>, Function<Stream<E>, Stream<E>> {

    private final List<CompiledSort> compiledSorts = new ArrayList<>();

    public CompiledSorter() {
    }

    public List<CompiledSort> getCompiledSorts() {
        return compiledSorts;
    }

    public void add(final CompiledSort compiledSort) {
        // Add into list in sort order.
        int index = 0;
        for (final CompiledSort s : compiledSorts) {
            if (s.getOrder() > compiledSort.getOrder()) {
                break;
            }
            index++;
        }

        if (index >= compiledSorts.size()) {
            compiledSorts.add(compiledSort);
        } else {
            compiledSorts.add(index, compiledSort);
        }
    }

    /// Sorts a stream of items, reading each item's sort values once rather than at each comparison.
    ///
    /// @param stream The items.
    /// @return The items in order.
    @Override
    public Stream<E> apply(final Stream<E> stream) {
        return stream
                .map(this::keyed)
                .sorted(this::compareKeyed)
                .map(Keyed::item);
    }

    /// Sorts part of an array of items, reading each item's sort values once rather than at each comparison.
    ///
    /// @param items The items.
    /// @param from  The index of the first item sorted.
    /// @param to    The index after the last item sorted.
    public void sort(final E[] items, final int from, final int to) {
        @SuppressWarnings("unchecked") final Keyed<E>[] keyed = new Keyed[to - from];
        for (int i = from; i < to; i++) {
            keyed[i - from] = keyed(items[i]);
        }
        Arrays.sort(keyed, this::compareKeyed);
        for (int i = from; i < to; i++) {
            items[i] = keyed[i - from].item();
        }
    }

    private Keyed<E> keyed(final E item) {
        final Val[] sortValues = new Val[compiledSorts.size()];
        for (int i = 0; i < sortValues.length; i++) {
            final CompiledSort compiledSort = compiledSorts.get(i);
            final Val value = item.getValue(compiledSort.getFieldIndex());
            sortValues[i] = value == null
                    ? null
                    : compiledSort.getSortValue().apply(value);
        }
        return new Keyed<>(item, sortValues);
    }

    private int compareKeyed(final Keyed<E> first, final Keyed<E> second) {
        for (int i = 0; i < compiledSorts.size(); i++) {
            final CompiledSort compiledSort = compiledSorts.get(i);
            final int res = compare(first.sortValues()[i], second.sortValues()[i], compiledSort.getSortValueOrder());
            if (res != 0) {
                return SortDirection.DESCENDING.equals(compiledSort.getDirection())
                        ? -res
                        : res;
            }
        }
        return 0;
    }

    // A value that is missing is the least.
    private static int compare(final Val v1, final Val v2, final Comparator<Val> order) {
        if (v1 != null && v2 != null) {
            return order.compare(v1, v2);
        } else if (v1 != null) {
            return 1;
        } else if (v2 != null) {
            return -1;
        }
        return 0;
    }

    @Override
    public int compare(final E o1, final E o2) {
        for (final CompiledSort compiledSort : compiledSorts) {
            final int fieldPos = compiledSort.getFieldIndex();

            final Val v1 = o1.getValue(fieldPos);
            final Val v2 = o2.getValue(fieldPos);

            int res = 0;
            if (v1 != null && v2 != null) {
                res = compiledSort.getComparator().compare(v1, v2);
            } else if (v1 != null) {
                res = 1;
            } else if (v2 != null) {
                res = -1;
            }

            // If we already have a difference then return it rather than comparing all values.
            if (res != 0) {
                // Flip the compare direction if necessary.
                if (SortDirection.DESCENDING.equals(compiledSort.getDirection())) {
                    res = res * -1;
                }

                return res;
            }
        }
        return 0;
    }

    @Override
    public String toString() {
        return "CompiledSorter{" +
                "compiledSorts=" + compiledSorts +
                '}';
    }

    // An item with the values that a sort compares of it.
    private record Keyed<E>(E item, Val[] sortValues) {

    }
}
