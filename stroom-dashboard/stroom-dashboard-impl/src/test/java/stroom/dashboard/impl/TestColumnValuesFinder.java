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

package stroom.dashboard.impl;

import stroom.dashboard.shared.ColumnValue;
import stroom.dashboard.shared.ColumnValues;
import stroom.query.api.Column;
import stroom.query.api.ColumnFilter;
import stroom.query.api.ColumnValueSelection;
import stroom.query.api.ConditionalFormattingRule;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.Format;
import stroom.query.api.NumberFormatSettings;
import stroom.query.api.ResultRequest;
import stroom.query.api.TableSettings;
import stroom.query.common.v2.DataStore;
import stroom.query.common.v2.ExpressionPredicateFactory;
import stroom.query.common.v2.Item;
import stroom.query.common.v2.ItemMapper;
import stroom.query.common.v2.Key;
import stroom.query.common.v2.KeyFactory;
import stroom.query.language.functions.Type;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValList;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValString;
import stroom.util.shared.PageRequest;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;

class TestColumnValuesFinder {

    private static final String COLOUR = "colour";
    private static final String SHAPE = "shape";

    // Each row is {colour, shape}.
    private static final List<String[]> ROWS = List.of(
            new String[]{"red", "circle"},
            new String[]{"red", "square"},
            new String[]{"green", "square"},
            new String[]{"blue", "triangle"},
            new String[]{"yellow", "circle"});

    private final ExpressionPredicateFactory expressionPredicateFactory = new ExpressionPredicateFactory();
    private final ColumnValuesFinder finder = new ColumnValuesFinder(expressionPredicateFactory);

    @Test
    void allValuesAvailableWithNoFilters() {
        final ColumnValues result = find(column(COLOUR), column(SHAPE));

        assertThat(values(result)).containsExactly("blue", "green", "red", "yellow");
        assertThat(availability(result)).containsOnly(true);
        assertThat(result.getAvailableCount()).isEqualTo(4);
    }

    @Test
    void otherColumnTicksPutValuesBelowTheLine() {
        // Only circles are ticked in the shape column.
        final ColumnValues result = find(
                column(COLOUR),
                column(SHAPE, ticked("circle")));

        assertThat(values(result)).containsExactly("red", "yellow", "blue", "green");
        assertThat(availability(result)).containsExactly(true, true, false, false);
        assertThat(result.getAvailableCount()).isEqualTo(2);
    }

    @Test
    void ownTicksNeverHideOwnValues() {
        // Red is unticked in the colour column itself.
        final ColumnValues result = find(
                column(COLOUR, unticked("red")),
                column(SHAPE));

        assertThat(values(result)).containsExactly("blue", "green", "red", "yellow");
        assertThat(availability(result)).containsOnly(true);
    }

    @Test
    void valueIsAvailableIfAnyOfItsRowsPasses() {
        // Red has a circle row that passes and a square row that does not.
        final ColumnValues result = find(
                column(COLOUR),
                column(SHAPE, unticked("square")));

        assertThat(values(result)).containsExactly("blue", "red", "yellow", "green");
        assertThat(availability(result)).containsExactly(true, true, true, false);
    }

    @Test
    void otherColumnWithNothingTickedMakesEveryValueUnavailable() {
        final ColumnValues result = find(
                column(COLOUR),
                column(SHAPE, ColumnValueSelection.builder().invert(false).build()));

        assertThat(values(result)).containsExactly("blue", "green", "red", "yellow");
        assertThat(availability(result)).containsOnly(false);
        assertThat(result.getAvailableCount()).isZero();
    }

    @Test
    void otherColumnTextFilterNarrows() {
        final ColumnValues result = find(
                column(COLOUR),
                column(SHAPE).copy().columnFilter(new ColumnFilter("tri", true)).build());

        assertThat(values(result)).containsExactly("blue", "green", "red", "yellow");
        assertThat(availability(result)).containsExactly(true, false, false, false);
    }

    @Test
    void ownTextFilterNarrows() {
        final ColumnValues result = find(
                column(COLOUR).copy().columnFilter(new ColumnFilter("ree", true)).build(),
                column(SHAPE));

        assertThat(values(result)).containsExactly("green", "blue", "red", "yellow");
        assertThat(availability(result)).containsExactly(true, false, false, false);
    }

    @Test
    void disabledTextFilterIsIgnored() {
        final ColumnValues result = find(
                column(COLOUR),
                column(SHAPE).copy().columnFilter(new ColumnFilter("tri", false)).build());

        assertThat(availability(result)).containsOnly(true);
    }

    @Test
    void selectionFilterFromOtherComponentsNarrows() {
        final ExpressionOperator aggregateFilter = ExpressionOperator.builder()
                .addTerm(SHAPE, Condition.EQUALS, "square")
                .build();
        final TableSettings tableSettings = TableSettings.builder()
                .columns(List.of(column(COLOUR), column(SHAPE)))
                .aggregateFilter(aggregateFilter)
                .build();

        final ColumnValues result = find(tableSettings, null, PageRequest.unlimited());

        assertThat(values(result)).containsExactly("green", "red", "blue", "yellow");
        assertThat(availability(result)).containsExactly(true, true, false, false);
    }

    @Test
    void quickFilterComparesTheTextOfValues() {
        // Each colour is after a date in the order of text, which isn't a mistake.
        final ColumnValues result = find(
                tableSettings(column(COLOUR), column(SHAPE)),
                ">2024-01-01T00:00:00.000Z",
                PageRequest.unlimited());

        assertThat(values(result)).containsExactly("blue", "green", "red", "yellow");
        assertThat(result.getFilterError()).isNull();
    }

    // No value is one of the values, after the others, and is left out when anything is typed in the list's filter.
    @Test
    void noValueIsOneOfTheValues() {
        final List<String[]> rows = new ArrayList<>(ROWS);
        rows.add(new String[]{null, "circle"});

        final ColumnValues all = findIn(rows, null);
        assertThat(values(all)).containsExactly("blue", "green", "red", "yellow", null);

        final ColumnValues filtered = findIn(rows, "!e");
        assertThat(values(filtered)).isEmpty();
    }

    // Each value of a list is a value of its own, and an empty list is no value.
    @Test
    void eachValueOfAListIsAValue() {
        final List<TestItem> rows = List.of(
                new TestItem(new Val[]{ValList.create(Type.STRING, List.of(
                        ValString.create("blue"), ValString.create("red"))), ValString.create("circle")}),
                new TestItem(new Val[]{ValList.create(Type.STRING, List.of(
                        ValString.create("red"))), ValString.create("square")}),
                new TestItem(new Val[]{ValList.create(Type.STRING, List.of()), ValString.create("star")}));

        final ColumnValues result = finder.find(
                dataStoreOf(rows),
                resultRequest(tableSettings(column(COLOUR), column(SHAPE))),
                column(COLOUR),
                null,
                null,
                PageRequest.unlimited(),
                DateTimeSettings.builder().build());

        assertThat(values(result)).containsExactly("blue", "red", null);

        // A value is styled by the rule that it alone matches, not one that another value of its list set off
        final ConditionalFormattingRule redRule = ConditionalFormattingRule.builder()
                .id("redRule")
                .enabled(true)
                .expression(ExpressionOperator.builder()
                        .addTerm(COLOUR, Condition.EQUALS, "red")
                        .build())
                .build();
        final ColumnValues styled = finder.find(
                dataStoreOf(rows.subList(0, 1)),
                resultRequest(tableSettings(column(COLOUR), column(SHAPE))),
                column(COLOUR),
                null,
                List.of(redRule),
                PageRequest.unlimited(),
                DateTimeSettings.builder().build());
        assertThat(styled.getValues())
                .extracting(ColumnValue::getValue, ColumnValue::getMatchingRule)
                .containsExactly(tuple("blue", null), tuple("red", "redRule"));
    }

    // The values are the text that the column shows, so values that are shown alike are one.
    @Test
    void valuesAreTheTextThatIsShown() {
        final List<String[]> rows = List.of(
                new String[]{"1", "circle"},
                new String[]{"1.0", "circle"},
                new String[]{"2.75", "circle"});
        final Column number = column(COLOUR).copy()
                .format(Format.builder()
                        .type(Format.Type.NUMBER)
                        .settings(NumberFormatSettings.builder().decimalPlaces(1).build())
                        .build())
                .build();

        final ColumnValues result = finder.find(
                dataStore(rows),
                resultRequest(tableSettings(number, column(SHAPE))),
                number,
                null,
                null,
                PageRequest.unlimited(),
                DateTimeSettings.builder().build());

        assertThat(values(result)).containsExactly("1.0", "2.8");
    }

    @Test
    void mistakeInTheQuickFilterIsReturned() {
        final ColumnValues result = find(
                tableSettings(column(COLOUR), column(SHAPE)),
                "\"re",
                PageRequest.unlimited());

        assertThat(result.getValues()).isEmpty();
        assertThat(result.getFilterError()).isNotNull();
        assertThat(result.getFilterError().getText()).isNotBlank();
    }

    @Test
    void formattingRuleIsWorkedOutAsInTheTable() {
        final ConditionalFormattingRule rule = ConditionalFormattingRule.builder()
                .id("rule")
                .enabled(true)
                .expression(ExpressionOperator.builder()
                        .addTerm(COLOUR, Condition.GREATER_THAN, "2024-01-01T00:00:00.000Z")
                        .build())
                .build();

        final ColumnValues result = find(
                tableSettings(column(COLOUR), column(SHAPE)), null, List.of(rule), PageRequest.unlimited());

        // A column with no format compares text as text, as the table's rules do.
        assertThat(values(result)).containsExactly("blue", "green", "red", "yellow");
        assertThat(result.getValues()).extracting(ColumnValue::getMatchingRule).containsOnly("rule");
    }

    @Test
    void quickFilterLeavesValuesOutAltogether() {
        final ColumnValues result = find(
                tableSettings(column(COLOUR), column(SHAPE, ticked("circle"))),
                "e",
                PageRequest.unlimited());

        assertThat(values(result)).containsExactly("red", "yellow", "blue", "green");
        assertThat(result.getPageResponse().getTotal()).isEqualTo(4);

        final ColumnValues narrowed = find(
                tableSettings(column(COLOUR), column(SHAPE, ticked("circle"))),
                "low",
                PageRequest.unlimited());

        assertThat(values(narrowed)).containsExactly("yellow");
        assertThat(narrowed.getAvailableCount()).isEqualTo(1);
    }

    @Test
    void availableCountCoversAllPages() {
        final ColumnValues result = find(
                tableSettings(column(COLOUR), column(SHAPE, ticked("circle"))),
                null,
                new PageRequest(1, 2));

        assertThat(values(result)).containsExactly("yellow", "blue");
        assertThat(availability(result)).containsExactly(true, false);
        assertThat(result.getAvailableCount()).isEqualTo(2);
        assertThat(result.getPageResponse().getOffset()).isEqualTo(1);
        assertThat(result.getPageResponse().getTotal()).isEqualTo(4);
    }

    @Test
    void columnNotInTableGivesNoValues() {
        final ColumnValues result = finder.find(
                dataStore(),
                resultRequest(tableSettings(column(COLOUR), column(SHAPE))),
                column("size"),
                null,
                null,
                PageRequest.unlimited(),
                DateTimeSettings.builder().build());

        assertThat(result.getValues()).isEmpty();
        assertThat(result.getAvailableCount()).isZero();
    }

    @Test
    void noTableSettingsUsesDataStoreColumns() {
        final ColumnValues result = finder.find(
                dataStore(),
                ResultRequest.builder().componentId("table").build(),
                column(COLOUR),
                null,
                null,
                PageRequest.unlimited(),
                DateTimeSettings.builder().build());

        assertThat(values(result)).containsExactly("blue", "green", "red", "yellow");
        assertThat(availability(result)).containsOnly(true);
    }

    @Test
    void matchingConditionalFormattingRuleIsKept() {
        final ConditionalFormattingRule rule = ConditionalFormattingRule.builder()
                .id("redRule")
                .enabled(true)
                .expression(ExpressionOperator.builder()
                        .addTerm(COLOUR, Condition.EQUALS, "red")
                        .build())
                .build();

        final ColumnValues result = finder.find(
                dataStore(),
                resultRequest(tableSettings(column(COLOUR), column(SHAPE, ticked("triangle")))),
                column(COLOUR),
                null,
                List.of(rule),
                PageRequest.unlimited(),
                DateTimeSettings.builder().build());

        final ColumnValue red = result.getValues()
                .stream()
                .filter(columnValue -> columnValue.getValue().equals("red"))
                .findFirst()
                .orElseThrow();
        assertThat(red.getMatchingRule()).isEqualTo("redRule");
        assertThat(red.isAvailable()).isFalse();
    }

    private ColumnValues findIn(final List<String[]> rows, final String nameFilter) {
        return finder.find(
                dataStore(rows),
                resultRequest(tableSettings(column(COLOUR), column(SHAPE))),
                column(COLOUR),
                nameFilter,
                null,
                PageRequest.unlimited(),
                DateTimeSettings.builder().build());
    }

    private ColumnValues find(final Column... columns) {
        return find(tableSettings(columns), null, PageRequest.unlimited());
    }

    private ColumnValues find(final TableSettings tableSettings,
                              final String nameFilter,
                              final PageRequest pageRequest) {
        return find(tableSettings, nameFilter, null, pageRequest);
    }

    private ColumnValues find(final TableSettings tableSettings,
                              final String nameFilter,
                              final List<ConditionalFormattingRule> rules,
                              final PageRequest pageRequest) {
        return finder.find(
                dataStore(),
                resultRequest(tableSettings),
                column(COLOUR),
                nameFilter,
                rules,
                pageRequest,
                DateTimeSettings.builder().build());
    }

    private static TableSettings tableSettings(final Column... columns) {
        return TableSettings.builder()
                .columns(Arrays.asList(columns))
                .build();
    }

    private static ResultRequest resultRequest(final TableSettings tableSettings) {
        return ResultRequest.builder()
                .componentId("table")
                .addMappings(tableSettings)
                .build();
    }

    private static Column column(final String name) {
        return Column.builder()
                .id(name)
                .name(name)
                .expression("${" + name + "}")
                .build();
    }

    private static Column column(final String name, final ColumnValueSelection selection) {
        return column(name).copy().columnValueSelection(selection).build();
    }

    private static ColumnValueSelection ticked(final String... values) {
        return ColumnValueSelection.builder()
                .values(Set.of(values))
                .invert(false)
                .build();
    }

    private static ColumnValueSelection unticked(final String... values) {
        return ColumnValueSelection.builder()
                .values(Set.of(values))
                .invert(true)
                .build();
    }

    private static DataStore dataStore() {
        return dataStore(ROWS);
    }

    private static DataStore dataStore(final List<String[]> rows) {
        return dataStoreOf(rows.stream().map(TestItem::of).toList());
    }

    private static DataStore dataStoreOf(final List<TestItem> rows) {
        final DataStore dataStore = Mockito.mock(DataStore.class);
        Mockito.when(dataStore.getColumns()).thenReturn(List.of(column(COLOUR), column(SHAPE)));
        Mockito.when(dataStore.getKeyFactory()).thenReturn(Mockito.mock(KeyFactory.class));
        Mockito.doAnswer(invocation -> {
            final ItemMapper mapper = invocation.getArgument(4);
            for (final TestItem row : rows) {
                mapper.create(row).forEach(item -> {
                });
            }
            return null;
        }).when(dataStore).fetch(any(), any(), any(), any(), any(), any(), any());
        return dataStore;
    }

    private static List<String> values(final ColumnValues columnValues) {
        return columnValues.getValues()
                .stream()
                .map(ColumnValue::getValue)
                .toList();
    }

    private static List<Boolean> availability(final ColumnValues columnValues) {
        final List<Boolean> list = new ArrayList<>();
        for (final ColumnValue columnValue : columnValues.getValues()) {
            list.add(columnValue.isAvailable());
        }
        return list;
    }

    private record TestItem(Val[] row) implements Item {

        static TestItem of(final String[] row) {
            final Val[] vals = new Val[row.length];
            for (int i = 0; i < row.length; i++) {
                vals[i] = row[i] == null
                        ? ValNull.INSTANCE
                        : ValString.create(row[i]);
            }
            return new TestItem(vals);
        }

        @Override
        public Key getKey() {
            return null;
        }

        @Override
        public Val getValue(final int index) {
            return row[index];
        }

        @Override
        public int size() {
            return row.length;
        }

        @Override
        public Val[] toArray() {
            return row.clone();
        }
    }
}
