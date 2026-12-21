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
            final int res = compare(first.sortValues()[i], second.sortValues()[i], compiledSorts.get(i));
            if (res != 0) {
                return res;
            }
        }
        return 0;
    }

    // Nulls, and values that are missing, go where the sort puts them whatever its direction, errors always go
    // last, after the nulls if they are last too, in order of their messages, and other values are in the sort's
    // order, turned round when it is descending.
    private static int compare(final Val v1, final Val v2, final CompiledSort compiledSort) {
        final boolean firstIsNull = isNull(v1);
        final boolean secondIsNull = isNull(v2);
        final boolean firstIsError = !firstIsNull && v1.type().isError();
        final boolean secondIsError = !secondIsNull && v2.type().isError();
        if (firstIsNull || secondIsNull) {
            if (firstIsNull == secondIsNull) {
                return 0;
            } else if (firstIsError || secondIsError) {
                // A null is before an error, wherever the nulls go
                return firstIsNull
                        ? -1
                        : 1;
            }
            final int nullFirst = compiledSort.isNullsFirst()
                    ? -1
                    : 1;
            return firstIsNull
                    ? nullFirst
                    : -nullFirst;
        } else if (firstIsError || secondIsError) {
            if (firstIsError == secondIsError) {
                return compiledSort.getSortValueOrder().compare(v1, v2);
            }
            return firstIsError
                    ? 1
                    : -1;
        }
        final int res = compiledSort.getSortValueOrder().compare(v1, v2);
        return SortDirection.DESCENDING.equals(compiledSort.getDirection())
                ? -res
                : res;
    }

    private static boolean isNull(final Val value) {
        return value == null || value.type().isNull();
    }

    @Override
    public int compare(final E o1, final E o2) {
        return compareKeyed(keyed(o1), keyed(o2));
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
