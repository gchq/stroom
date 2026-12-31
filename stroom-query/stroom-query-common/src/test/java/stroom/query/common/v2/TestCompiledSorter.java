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

package stroom.query.common.v2;

import stroom.query.api.Column;
import stroom.query.api.Format;
import stroom.query.api.Sort;
import stroom.query.api.Sort.SortDirection;
import stroom.query.api.Sort.SortNulls;
import stroom.query.common.v2.ComparatorFactory.ColumnSort;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValErr;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValString;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class TestCompiledSorter {

    private static final List<Val> VALUES = Arrays.asList(
            ValString.create("20"),
            null,
            ValString.create("lots"),
            ValLong.create(3),
            ValString.create("2.5"),
            ValLong.create(100),
            ValNull.INSTANCE);

    // A sort of an array reads each value once, and puts the items in the order that comparing them gives.
    @Test
    void arrayIsSortedReadingEachValueOnce() {
        final AtomicInteger reads = new AtomicInteger();
        final CompiledSorter<TestItem> sorter = sorter(SortDirection.ASCENDING, reads);
        final TestItem[] items = items();
        sorter.sort(items, 0, items.length);

        assertThat(reads.get()).isEqualTo(6);
        assertThat(items).containsExactly(byComparing(sorter).toArray(new TestItem[0]));
        assertThat(Arrays.stream(items).map(TestItem::value).toList()).containsExactly(
                null,
                ValString.create("lots"),
                ValNull.INSTANCE,
                ValString.create("2.5"),
                ValLong.create(3),
                ValString.create("20"),
                ValLong.create(100));
    }

    // Only the part of the array asked for is sorted.
    @Test
    void partOfAnArrayIsSorted() {
        final CompiledSorter<TestItem> sorter = sorter(SortDirection.ASCENDING, new AtomicInteger());
        final TestItem[] items = items();
        sorter.sort(items, 2, 5);

        assertThat(Arrays.stream(items).map(TestItem::value).toList()).containsExactly(
                ValString.create("20"),
                null,
                ValString.create("lots"),
                ValString.create("2.5"),
                ValLong.create(3),
                ValLong.create(100),
                ValNull.INSTANCE);
    }

    // A stream is sorted as an array is, descending here, so missing values and nulls are last.
    @Test
    void streamIsSortedAsComparingGives() {
        final CompiledSorter<TestItem> sorter = sorter(SortDirection.DESCENDING, new AtomicInteger());
        final List<TestItem> sorted = sorter.apply(Arrays.stream(items())).toList();

        assertThat(sorted).containsExactlyElementsOf(byComparing(sorter));
        assertThat(sorted.getFirst().value()).isEqualTo(ValLong.create(100));
        // Nulls are equal, so stay in the order they came in
        assertThat(sorted.getLast().value()).isEqualTo(ValNull.INSTANCE);
    }

    // Nulls, values that are missing and values that the format can't read go where the sort says, whatever its
    // direction, and by default first ascending and last descending.
    @Test
    void nullsGoWhereTheSortSays() {
        assertThat(sortedBy(new Sort(0, SortDirection.ASCENDING, null, SortNulls.LAST))).containsExactly(
                "2.5", "3", "20", "100", null, "lots", null);
        assertThat(sortedBy(new Sort(0, SortDirection.DESCENDING, null, SortNulls.FIRST))).containsExactly(
                null, "lots", null, "100", "20", "3", "2.5");
        assertThat(sortedBy(new Sort(0, SortDirection.ASCENDING, null, SortNulls.FIRST)))
                .isEqualTo(sortedBy(new Sort(0, SortDirection.ASCENDING)));
        assertThat(sortedBy(new Sort(0, SortDirection.DESCENDING, null, SortNulls.LAST)))
                .isEqualTo(sortedBy(new Sort(0, SortDirection.DESCENDING)))
                .containsExactly("100", "20", "3", "2.5", null, "lots", null);
    }

    // Errors are always last, whatever the direction or where the nulls go, after the nulls if those are last too,
    // in order of their messages.
    @Test
    void errorsAreAlwaysLast() {
        final List<TestItem> items = Stream.of(
                        ValErr.create("b"),
                        ValLong.create(5),
                        ValNull.INSTANCE,
                        ValErr.create("a"),
                        ValLong.create(3))
                .map(TestItem::new)
                .toList();
        assertThat(sorted(numberSortedBy(new Sort(0, SortDirection.ASCENDING)), items))
                .containsExactly(null, "3", "5", "ERR: a", "ERR: b");
        assertThat(sorted(numberSortedBy(new Sort(0, SortDirection.DESCENDING)), items))
                .containsExactly("5", "3", null, "ERR: a", "ERR: b");
        assertThat(sorted(numberSortedBy(new Sort(0, SortDirection.DESCENDING, null, SortNulls.FIRST)), items))
                .containsExactly(null, "5", "3", "ERR: a", "ERR: b");
        assertThat(sorted(numberSortedBy(new Sort(0, SortDirection.ASCENDING, null, SortNulls.LAST)), items))
                .containsExactly("3", "5", null, "ERR: a", "ERR: b");
    }

    private static Column numberSortedBy(final Sort sort) {
        return Column.builder().format(Format.NUMBER).sort(sort).build();
    }

    // A sort that says case matters puts 'Z' before 'a', and one that doesn't say ignores case.
    @Test
    void caseMattersWhereTheSortSays() {
        final Column column = Column.builder().format(Format.TEXT).build();
        final List<TestItem> items = Stream.of("b", "a", "Z").map(text -> new TestItem(ValString.create(text)))
                .toList();
        assertThat(sorted(column.copy().sort(new Sort(0, SortDirection.ASCENDING, true, null)).build(), items))
                .containsExactly("Z", "a", "b");
        assertThat(sorted(column.copy().sort(new Sort(0, SortDirection.ASCENDING, false, null)).build(), items))
                .containsExactly("a", "b", "Z");
        assertThat(sorted(column.copy().sort(new Sort(0, SortDirection.ASCENDING)).build(), items))
                .containsExactly("a", "b", "Z");
    }

    private static List<String> sortedBy(final Sort sort) {
        return sorted(Column.builder().format(Format.NUMBER).sort(sort).build(), Arrays.asList(items()));
    }

    // The items in the order of a column's sort, each shown as its text, or null if it has no value.
    private static List<String> sorted(final Column column, final List<TestItem> items) {
        final ColumnSort columnSort = ComparatorFactory.createColumnSort(column, null);
        final CompiledSorter<TestItem> sorter = new CompiledSorter<>();
        sorter.add(new CompiledSort(0, column.getSort(), columnSort.sortValue(), columnSort.order()));
        final TestItem[] array = items.toArray(new TestItem[0]);
        sorter.sort(array, 0, array.length);
        assertThat(sorter.apply(items.stream()).toList()).containsExactly(array);
        return Arrays.stream(array)
                .map(item -> item.value() == null
                        ? null
                        : item.value().toString())
                .toList();
    }

    private static CompiledSorter<TestItem> sorter(final SortDirection direction, final AtomicInteger reads) {
        final Column column = Column.builder().format(Format.NUMBER).build();
        final ColumnSort columnSort = ComparatorFactory.createColumnSort(column, null);
        final Function<Val, Val> counted = value -> {
            reads.incrementAndGet();
            return columnSort.sortValue().apply(value);
        };
        final CompiledSorter<TestItem> sorter = new CompiledSorter<>();
        sorter.add(new CompiledSort(0, new Sort(0, direction), counted, columnSort.order()));
        return sorter;
    }

    private static TestItem[] items() {
        return VALUES.stream().map(TestItem::new).toArray(TestItem[]::new);
    }

    // A stable sort by comparing each pair, which reads values at every comparison.
    private static List<TestItem> byComparing(final CompiledSorter<TestItem> sorter) {
        final List<TestItem> list = new ArrayList<>(Arrays.asList(items()));
        list.sort(sorter);
        return list;
    }

    private record TestItem(Val value) implements Item {

        @Override
        public Key getKey() {
            return null;
        }

        @Override
        public Val getValue(final int index) {
            return value;
        }

        @Override
        public int size() {
            return 1;
        }

        @Override
        public Val[] toArray() {
            return new Val[]{value};
        }
    }
}
