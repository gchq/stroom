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

import stroom.query.api.Column;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.Format;
import stroom.query.api.OffsetRange;
import stroom.query.api.ParamUtil;
import stroom.query.api.Query;
import stroom.query.api.QueryKey;
import stroom.query.api.ResultRequest;
import stroom.query.api.Row;
import stroom.query.api.SearchRequest;
import stroom.query.api.SearchRequestSource;
import stroom.query.api.Sort;
import stroom.query.api.Sort.SortDirection;
import stroom.query.api.TableResult;
import stroom.query.api.TableSettings;
import stroom.query.api.datasource.QueryField;
import stroom.query.language.MockDataSourceResolver;
import stroom.query.language.SearchRequestFactory;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDecimal;
import stroom.query.language.functions.ValDouble;
import stroom.query.language.functions.ValErr;
import stroom.query.language.functions.ValList;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValString;
import stroom.security.mock.MockSecurityContext;
import stroom.util.io.ByteSize;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.SimpleMetrics;
import stroom.util.shared.ModelStringUtil;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

abstract class AbstractDataStoreTest {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(AbstractDataStoreTest.class);

    private final List<DataStore> createdStores = new CopyOnWriteArrayList<>();

    // The context of stores that are created, and the messages of the last one that was.
    ExpressionContext expressionContext = new ExpressionContext();
    ErrorConsumerImpl lastErrorConsumer;

    @BeforeAll
    static void beforeAll() {
        SimpleMetrics.setEnabled(true);
    }

    /**
     * For an LmdbDataStore clear() closes the store (waiting for its transfer thread to finish
     * with the write txn) and then deletes the env. Without this every test leaks its store's
     * env and the @TempDir it lives in is deleted under it.
     * <p>
     * Idempotent, so a subclass with its own @AfterEach that must run after this one (JUnit runs
     * subclass @AfterEach methods first) can call it directly.
     */
    @AfterEach
    final void clearCreatedStores() {
        // Newest first: a later store can reopen the env dir of an earlier, closed one (see
        // TestLmdbDataStore.testReload), and clearing the earlier one first would delete that dir
        // from under the later store's open env.
        Collections.reverse(createdStores);
        for (final DataStore dataStore : createdStores) {
            try {
                dataStore.clear();
            } catch (final RuntimeException e) {
                // Carry on so one bad store doesn't leave the rest open.
                LOGGER.error("Error clearing store: {}", e.getMessage(), e);
            }
        }
        createdStores.clear();
    }

    /**
     * Record a store so {@link #clearCreatedStores()} tears it down. Tests that create stores
     * directly via the subclass create method (rather than the recording overloads here) should
     * pass them through this.
     */
    <T extends DataStore> T record(final T dataStore) {
        createdStores.add(dataStore);
        return dataStore;
    }

    void basicTest() {
        final TableSettings tableSettings = TableSettings.builder()
                .addColumns(Column.builder()
                        .id("Text")
                        .name("Text")
                        .expression(ParamUtil.create("Text"))
                        .format(Format.TEXT)
                        .build())
                .build();

        final DataStore dataStore = create(tableSettings);

        for (int i = 0; i < 3000; i++) {
            final String text = "Text " + i;
            dataStore.accept(Val.of(ValString.create(text)));
        }

        // Wait for all items to be added.
        try {
            dataStore.getCompletionState().signalComplete();
            dataStore.getCompletionState().awaitCompletion();
        } catch (final InterruptedException e) {
            throw new RuntimeException(e.getMessage(), e);
        }

        // Make sure we only get 50 results.
        final ResultRequest tableResultRequest = ResultRequest.builder()
                .componentId("componentX")
                .addMappings(tableSettings)
                .requestedRange(new OffsetRange(0, 50))
                .build();
        final TableResultCreator tableComponentResultCreator = new TableResultCreator();
        final TableResult searchResult = (TableResult) tableComponentResultCreator.create(
                dataStore,
                tableResultRequest);
        assertThat(searchResult.getResultRange().getLength()).isEqualTo(50);
    }

    void nestedTest() {
        final TableSettings tableSettings = TableSettings.builder()
                .addColumns(Column.builder()
                        .id("Col1")
                        .name("Col1")
                        .expression(ParamUtil.create("Col1"))
                        .format(Format.NUMBER)
                        .group(0)
                        .sort(Sort.builder().order(0).build())
                        .build())
                .addColumns(Column.builder()
                        .id("Col2")
                        .name("Col2")
                        .expression(ParamUtil.create("Col2"))
                        .format(Format.NUMBER)
                        .group(1)
                        .sort(Sort.builder().order(1).build())
                        .build())
                .addColumns(Column.builder()
                        .id("Col3")
                        .name("Col3")
                        .expression(ParamUtil.create("Col3"))
                        .format(Format.NUMBER)
                        .group(2)
                        .sort(Sort.builder().order(2).build())
                        .build())
                .build();

        final DataStore dataStore = createUnlimitedDataStore(tableSettings);

        for (long i = 1; i <= 10; i++) {
            for (long j = 1; j <= 10; j++) {
                for (long k = 1; k <= 10; k++) {
                    dataStore.accept(Val.of(
                            ValLong.create(i),
                            ValLong.create(j),
                            ValLong.create(k)));
                }
            }
        }

        // Wait for all items to be added.
        try {
            dataStore.getCompletionState().signalComplete();
            dataStore.getCompletionState().awaitCompletion();
        } catch (final InterruptedException e) {
            throw new RuntimeException(e.getMessage(), e);
        }

        final TableResultCreator tableComponentResultCreator = new TableResultCreator();

        // Make sure we only get 10 results.
        ResultRequest tableResultRequest = ResultRequest.builder()
                .componentId("componentX")
                .addMappings(tableSettings)
                .requestedRange(new OffsetRange(0, 10000))
                .build();
        TableResult searchResult = (TableResult) tableComponentResultCreator.create(
                dataStore,
                tableResultRequest);

        testRows(searchResult, 1);

        // Now open all first level groups.
        Set<String> openGroups = searchResult
                .getRows()
                .stream()
                .map(Row::getGroupKey)
                .collect(Collectors.toSet());
        tableResultRequest = ResultRequest.builder()
                .componentId("componentX")
                .addMappings(tableSettings)
                .requestedRange(new OffsetRange(0, 10000))
                .openGroups(openGroups)
                .build();
        searchResult = (TableResult) tableComponentResultCreator.create(
                dataStore,
                tableResultRequest);

        testRows(searchResult, 2);

        // Now open all first and second level groups.
        openGroups = searchResult
                .getRows()
                .stream()
                .map(Row::getGroupKey)
                .collect(Collectors.toSet());
        tableResultRequest = ResultRequest.builder()
                .componentId("componentX")
                .addMappings(tableSettings)
                .requestedRange(new OffsetRange(0, 10000))
                .openGroups(openGroups)
                .build();
        searchResult = (TableResult) tableComponentResultCreator.create(
                dataStore,
                tableResultRequest);

        testRows(searchResult, 3);
    }

    private void testRows(final TableResult searchResult, final int maxDepth) {
        // Create expected test rows.
        final List<List<String>> expectedRows = new ArrayList<>();
        createRows(expectedRows, Collections.emptyList(), 1, maxDepth, 10, 3);

        // Test row count.
        assertThat(searchResult.getResultRange().getLength()).isEqualTo(expectedRows.size());

        // Test rows.
        int i = 0;
        for (final Row row : searchResult.getRows()) {
            final List<String> rowValues = row.getValues();
            assertThat(rowValues).isEqualTo(expectedRows.get(i++));
        }
    }

    private void createRows(final List<List<String>> rows,
                            final List<String> parentRow,
                            final int currentDepth,
                            final int maxDepth,
                            final int count,
                            final int columns) {
        for (long i = 1; i <= count; i++) {
            final List<String> newParentRow = new ArrayList<>(parentRow);
            newParentRow.add(Long.toString(i));

            final List<String> row = new ArrayList<>(newParentRow);
            for (int j = row.size(); j < columns; j++) {
                row.add(null);
            }
            rows.add(row);
            if (currentDepth < maxDepth) {
                createRows(rows, newParentRow, currentDepth + 1, maxDepth, count, columns);
            }
        }
    }

    /// Check that the estimated and exact counts of unique values are the same for few values.
    // In a column of any, equal numbers are one group whatever their types, and a sort puts values in order of kind,
    // nulls first and errors last.
    void groupedAnyTest() {
        final TableSettings tableSettings = TableSettings.builder()
                .addColumns(Column.builder()
                        .id("Value")
                        .name("Value")
                        .expression(ParamUtil.create("Value"))
                        .group(0)
                        .sort(new Sort(0, SortDirection.ASCENDING))
                        .build())
                .addColumns(Column.builder()
                        .id("Count")
                        .name("Count")
                        .expression("count()")
                        .build())
                .build();

        final DataStore dataStore = create(tableSettings);
        for (final Val value : List.of(
                ValErr.create("bad"),
                ValString.create("b"),
                ValLong.create(5),
                ValDouble.create(5.0),
                ValDecimal.create(new BigDecimal("5.00")),
                ValString.create("A"),
                ValDouble.create(2.5),
                ValNull.INSTANCE,
                ValString.create("5"))) {
            dataStore.accept(Val.of(value));
        }
        try {
            dataStore.getCompletionState().signalComplete();
            dataStore.getCompletionState().awaitCompletion();
        } catch (final InterruptedException e) {
            throw new RuntimeException(e.getMessage(), e);
        }

        final ResultRequest tableResultRequest = ResultRequest.builder()
                .componentId("componentX")
                .addMappings(tableSettings)
                .requestedRange(new OffsetRange(0, 50))
                .build();
        final TableResult result = (TableResult) new TableResultCreator().create(dataStore, tableResultRequest);
        assertThat(result.getRows())
                .extracting(row -> row.getValues().get(0) + " x" + row.getValues().get(1))
                .containsExactly("null x1", "2.5 x1", "5 x3", "5 x1", "A x1", "b x1", "ERR: bad x1");
    }

    /// Checks that a sort follows its column when a fetch asks for the columns in another order.
    void sortedMovedColumnTest() {
        final Column number = Column.builder()
                .id("Number")
                .name("Number")
                .expression(ParamUtil.create("Number"))
                .sort(new Sort(0, SortDirection.ASCENDING))
                .build();
        final Column text = Column.builder()
                .id("Text")
                .name("Text")
                .expression(ParamUtil.create("Text"))
                .build();
        final TableSettings tableSettings = TableSettings.builder()
                .addColumns(number)
                .addColumns(text)
                .build();

        final DataStore dataStore = create(tableSettings);
        dataStore.accept(Val.of(ValLong.create(2), ValString.create("y")));
        dataStore.accept(Val.of(ValLong.create(3), ValString.create("x")));
        dataStore.accept(Val.of(ValLong.create(1), ValString.create("z")));
        try {
            dataStore.getCompletionState().signalComplete();
            dataStore.getCompletionState().awaitCompletion();
        } catch (final InterruptedException e) {
            throw new RuntimeException(e.getMessage(), e);
        }

        // The columns are asked for in another order, still sorted by the number.
        final TableSettings moved = tableSettings.copy()
                .columns(List.of(text, number))
                .build();
        final ResultRequest tableResultRequest = ResultRequest.builder()
                .componentId("componentX")
                .addMappings(moved)
                .requestedRange(new OffsetRange(0, 50))
                .build();
        final TableResult result = (TableResult) new TableResultCreator().create(dataStore, tableResultRequest);
        assertThat(result.getRows())
                .extracting(row -> row.getValues().get(1) + " " + row.getValues().get(0))
                .containsExactly("1 z", "2 y", "3 x");
    }

    /// Checks that a column asked for with a new id and a stored column's expression shows that column's values, in
    /// the order its sort reads them.
    void sortedCopiedColumnTest() {
        final Column number = Column.builder()
                .id("Number")
                .name("Number")
                .expression(ParamUtil.create("Number"))
                .sort(new Sort(0, SortDirection.ASCENDING))
                .build();
        final Column text = Column.builder()
                .id("Text")
                .name("Text")
                .expression(ParamUtil.create("Text"))
                .build();
        final TableSettings tableSettings = TableSettings.builder()
                .addColumns(number)
                .addColumns(text)
                .build();

        final DataStore dataStore = create(tableSettings);
        dataStore.accept(Val.of(ValLong.create(2), ValString.create("y")));
        dataStore.accept(Val.of(ValLong.create(3), ValString.create("x")));
        dataStore.accept(Val.of(ValLong.create(1), ValString.create("z")));
        try {
            dataStore.getCompletionState().signalComplete();
            dataStore.getCompletionState().awaitCompletion();
        } catch (final InterruptedException e) {
            throw new RuntimeException(e.getMessage(), e);
        }

        // A copy of the number column, as a dashboard makes before the search is run again.
        final Column copy = number.copy()
                .id("Copy")
                .name("Copy")
                .build();
        final TableSettings copied = tableSettings.copy()
                .columns(List.of(copy, text))
                .build();
        final ResultRequest tableResultRequest = ResultRequest.builder()
                .componentId("componentX")
                .addMappings(copied)
                .requestedRange(new OffsetRange(0, 50))
                .build();
        final TableResult result = (TableResult) new TableResultCreator().create(dataStore, tableResultRequest);
        assertThat(result.getRows())
                .extracting(row -> row.getValues().get(0) + " " + row.getValues().get(1))
                .containsExactly("1 z", "2 y", "3 x");
    }

    void countDistinctTest() {
        final TableSettings tableSettings = countDistinctTable();
        final DataStore dataStore = createUnlimitedDataStore(tableSettings);
        addCountDistinctRows(dataStore, 0, 500);
        assertThat(countDistinctRows(dataStore, tableSettings)).containsExactlyInAnyOrder(
                List.of("a", "500", "500", "1000"),
                List.of("b", "1", "1", "500"));
    }

    /// Check that only a group with more unique values than the limit has an estimate for its exact count.
    void countDistinctLimitTest() {
        // A limit of 100 behaves as one of 10,000 does, with a hundredth of the values
        expressionContext = ExpressionContext.builder().maxCountDistinctValues(100).build();
        final TableSettings tableSettings = countDistinctTable();
        final DataStore dataStore = createUnlimitedDataStore(tableSettings);
        for (int i = 0; i < 200; i++) {
            dataStore.accept(Val.of(ValString.create("over"), ValLong.create(i)));
        }
        for (int i = 0; i < 100; i++) {
            dataStore.accept(Val.of(ValString.create("under"), ValLong.create(i)));
        }
        final List<List<String>> rows = countDistinctRows(dataStore, tableSettings);
        assertThat(rows).hasSize(2);
        for (final List<String> row : rows) {
            if (row.getFirst().equals("over")) {
                assertThat(row.get(2)).isEqualTo(row.get(1));
                // Within 3 standard errors.
                assertThat(Long.parseLong(row.get(2))).isBetween(195L, 205L);
            } else {
                assertThat(row.get(2)).isEqualTo("100");
            }
        }
        assertThat(lastErrorConsumer.getErrorMessages()).isEmpty();
    }

    /// Check that an expand clause gives a row for each value of a list, with its position, and one row with null for
    /// an empty list, so that every event is counted.
    void expandTest() {
        final TableSettings tableSettings = parseTable("""
                from events
                expand Groups with index i
                group by Groups
                select Groups, count() as Events, max(i) as Last""");
        final DataStore dataStore = createUnlimitedDataStore(tableSettings);
        dataStore.accept(Val.of(ValList.ofAny(List.of(ValString.create("a"), ValString.create("b")))));
        dataStore.accept(Val.of(ValList.ofAny(List.of(ValString.create("b")))));
        dataStore.accept(Val.of(ValList.ofAny(List.of())));

        assertThat(countDistinctRows(dataStore, tableSettings)).containsExactlyInAnyOrder(
                List.of("a", "1", "0"),
                List.of("b", "2", "1"),
                Arrays.asList(null, "1", null));
        assertThat(lastErrorConsumer.getErrorMessages()).isEmpty();
    }

    // The table of a StroomQL query.
    private static TableSettings parseTable(final String stroomQl) {
        final SearchRequestFactory factory = new SearchRequestFactory(
                (keywordGroup, parentTableSettings) -> null,
                MockDataSourceResolver.getInstance(),
                () -> criteria -> ResultPage.createUnboundedList(List.of(QueryField.createText("Groups"))),
                MockSecurityContext.getInstance());
        final DateTimeSettings dateTimeSettings = DateTimeSettings.builder().referenceTime(0L).build();
        final SearchRequest in = new SearchRequest(
                null, null, Query.builder().build(), new ArrayList<ResultRequest>(0), dateTimeSettings, false);
        final SearchRequest request = factory.create(stroomQl, in, ExpressionContext.builder()
                .dateTimeSettings(dateTimeSettings)
                .maxStringLength(100)
                .build());
        return request.getResultRequests().getFirst().getMappings().getFirst();
    }

    /// Create a table of the unique values in each group, estimated and exact, and how many rows there are.
    ///
    /// @return The settings of the table.
    TableSettings countDistinctTable() {
        return TableSettings.builder()
                .addColumns(Column.builder()
                        .id("Group")
                        .name("Group")
                        .expression(ParamUtil.create("Group"))
                        .format(Format.TEXT)
                        .group(0)
                        .build())
                .addColumns(Column.builder()
                        .id("Approx")
                        .name("Approx")
                        .expression("dcount(${Value})")
                        .format(Format.NUMBER)
                        .build())
                .addColumns(Column.builder()
                        .id("Exact")
                        .name("Exact")
                        .expression("countDistinct(${Value})")
                        .format(Format.NUMBER)
                        .build())
                .addColumns(Column.builder()
                        .id("Count")
                        .name("Count")
                        .expression("count()")
                        .format(Format.NUMBER)
                        .build())
                .build();
    }

    /// Add rows to group a with each value twice, and to group b with all the same value.
    ///
    /// @param dataStore The store to add the rows to.
    /// @param from      The first value to add to group a.
    /// @param to        One more than the last value to add to group a.
    void addCountDistinctRows(final DataStore dataStore, final int from, final int to) {
        for (int i = from; i < to; i++) {
            dataStore.accept(Val.of(ValString.create("a"), ValString.create("value" + i)));
            dataStore.accept(Val.of(ValString.create("a"), ValString.create("value" + i)));
            dataStore.accept(Val.of(ValString.create("b"), ValString.create("same")));
        }
    }

    /// Complete a store and get its rows.
    ///
    /// @param dataStore     The store to complete.
    /// @param tableSettings The settings of the table.
    /// @return The values of each row.
    List<List<String>> countDistinctRows(final DataStore dataStore, final TableSettings tableSettings) {
        try {
            dataStore.getCompletionState().signalComplete();
            dataStore.getCompletionState().awaitCompletion();
        } catch (final InterruptedException e) {
            throw new RuntimeException(e.getMessage(), e);
        }
        return getRowValues(dataStore, tableSettings);
    }

    /// Get the rows of a store.
    ///
    /// @param dataStore     The store.
    /// @param tableSettings The settings of the table.
    /// @return The values of each row.
    List<List<String>> getRowValues(final DataStore dataStore, final TableSettings tableSettings) {
        final ResultRequest tableResultRequest = ResultRequest.builder()
                .componentId("componentX")
                .addMappings(tableSettings)
                .requestedRange(new OffsetRange(0, 100))
                .build();
        return ((TableResult) new TableResultCreator().create(dataStore, tableResultRequest))
                .getRows()
                .stream()
                .map(Row::getValues)
                .toList();
    }

    void noValuesTest() {
        final TableSettings tableSettings = TableSettings.builder()
                .addColumns(Column.builder()
                        .id("currentUser")
                        .name("currentUser")
                        .expression("currentUser()")
                        .format(Format.TEXT)
                        .build())
                .build();

        final DataStore dataStore = create(tableSettings);

        for (int i = 0; i < 1; i++) {
            dataStore.accept(Val.of(ValString.create("jbloggs")));
        }

        // Wait for all items to be added.
        try {
            dataStore.getCompletionState().signalComplete();
            dataStore.getCompletionState().awaitCompletion();
        } catch (final InterruptedException e) {
            throw new RuntimeException(e.getMessage(), e);
        }

        // Make sure we only get 50 results.
        final ResultRequest tableResultRequest = ResultRequest.builder()
                .componentId("componentX")
                .addMappings(tableSettings)
                .requestedRange(new OffsetRange(0, 1))
                .build();
        final TableResultCreator tableComponentResultCreator = new TableResultCreator();
        final TableResult searchResult = (TableResult) tableComponentResultCreator.create(
                dataStore,
                tableResultRequest);
        assertThat(searchResult.getTotalResults().intValue()).isEqualTo(1);
    }

    void testBigBigResult() {
        for (int i = 0; i < 20; i++) {
            System.out.println("\n------ RUN " + (i + 1) + " -------");
            final long start = System.currentTimeMillis();
            testBigResult();
            System.out.println("Took " + ModelStringUtil.formatDurationString(System.currentTimeMillis() - start));
        }
    }

    void testBigResult() {
        final TableSettings tableSettings = TableSettings.builder()
                .addColumns(Column.builder()
                        .id("Text")
                        .name("Text")
                        .expression(ParamUtil.create("Text"))
                        .format(Format.TEXT)
                        .group(0)
                        .build())
                .addColumns(Column.builder()
                        .id("Text2")
                        .name("Text2")
                        .expression(ParamUtil.create("Text2"))
                        .format(Format.TEXT)
                        .build())
                .showDetail(true)
                .build();

        final DataStore dataStore = createUnlimitedDataStore(tableSettings);

        SimpleMetrics.measure("Loaded data", () -> {
            for (int i = 0; i < 100; i++) {
                final String key = UUID.randomUUID().toString();
                for (int j = 0; j < 100000; j++) {
                    final String value = UUID.randomUUID().toString();
                    dataStore.accept(Val.of(ValString.create(key), ValString.create(value)));
                }
            }
        });

        // Wait for all items to be added.
        try {
            dataStore.getCompletionState().signalComplete();
            dataStore.getCompletionState().awaitCompletion();
        } catch (final InterruptedException e) {
            throw new RuntimeException(e.getMessage(), e);
        }

        System.out.println("\nLoading data");
        SimpleMetrics.report();

        System.out.println("\nGetting data");
        SimpleMetrics.report();

        //Getting the runtime reference from system
        final Runtime runtime = Runtime.getRuntime();

        runtime.gc();

        //Print used memory
        System.out.println("Used Memory: "
                           + ModelStringUtil.formatIECByteSizeString(runtime.totalMemory() - runtime.freeMemory()));

        SimpleMetrics.measure("Result", () -> {
            // Make sure we only get 50 results.
            final ResultRequest tableResultRequest = ResultRequest.builder()
                    .componentId("componentX")
                    .addMappings(tableSettings)
                    .requestedRange(new OffsetRange(0, 50))
                    .build();
            final TableResultCreator tableComponentResultCreator = new TableResultCreator();
            final TableResult searchResult = (TableResult) tableComponentResultCreator.create(
                    dataStore,
                    tableResultRequest);

            assertThat(searchResult.getTotalResults().intValue()).isEqualTo(50);
        });

        System.out.println("\nGetting results");
        SimpleMetrics.report();

    }

    void sortedTextTest() {
        final Sort sort = new Sort(0, SortDirection.ASCENDING);

        final TableSettings tableSettings = TableSettings.builder()
                .addColumns(Column.builder()
                        .id("Text")
                        .name("Text")
                        .expression(ParamUtil.create("Text"))
                        .sort(sort)
                        .build())
                .build();

        final DataStore dataStore = create(tableSettings);

        for (int i = 0; i < 3000; i++) {
            final String text = "Text " + (int) (Math.random() * 100);
            dataStore.accept(Val.of(ValString.create(text)));
        }

        // Wait for all items to be added.
        try {
            dataStore.getCompletionState().signalComplete();
            dataStore.getCompletionState().awaitCompletion();
        } catch (final InterruptedException e) {
            throw new RuntimeException(e.getMessage(), e);
        }

        final ResultRequest tableResultRequest = ResultRequest.builder()
                .componentId("componentX")
                .addMappings(tableSettings)
                .requestedRange(new OffsetRange(0, 50))
                .build();
        checkResults(dataStore, tableResultRequest, 0, false);
    }

    void sortedNumberTest() {
        final Sort sort = new Sort(0, SortDirection.ASCENDING);

        final TableSettings tableSettings = TableSettings.builder()
                .addColumns(Column.builder()
                        .id("Number")
                        .name("Number")
                        .expression(ParamUtil.create("Number"))
                        .sort(sort)
                        .build())
                .build();

        final DataStore dataStore = create(tableSettings);

        for (int i = 0; i < 3000; i++) {
            final String text = String.valueOf((int) (Math.random() * 100));
            dataStore.accept(Val.of(ValString.create(text)));
        }

        // Wait for all items to be added.
        try {
            dataStore.getCompletionState().signalComplete();
            dataStore.getCompletionState().awaitCompletion();
        } catch (final InterruptedException e) {
            throw new RuntimeException(e.getMessage(), e);
        }

        final ResultRequest tableResultRequest =
                ResultRequest.builder()
                        .componentId("componentX")
                        .addMappings(tableSettings)
                        .requestedRange(new OffsetRange(0, 50))
                        .build();
        checkResults(dataStore, tableResultRequest, 0, true);
    }

    void sortedCountedTextTest1() {
        final Sort sort = new Sort(0, SortDirection.ASCENDING);

        final TableSettings tableSettings = TableSettings.builder()
                .addColumns(Column.builder()
                        .id("Count")
                        .name("Count")
                        .expression("count()")
                        .sort(sort)
                        .build())
                .addColumns(Column.builder()
                        .id("Text")
                        .name("Text")
                        .expression(ParamUtil.create("Text"))
                        .group(0)
                        .build())
                .build();

        final DataStore dataStore = create(tableSettings);

        for (int i = 0; i < 3000; i++) {
            final String text = "Text " + (int) (Math.random() * 100);
            dataStore.accept(Val.of(ValString.create(text)));
        }

        // Wait for all items to be added.
        try {
            dataStore.getCompletionState().signalComplete();
            dataStore.getCompletionState().awaitCompletion();
        } catch (final InterruptedException e) {
            throw new RuntimeException(e.getMessage(), e);
        }

        final ResultRequest tableResultRequest =
                ResultRequest.builder()
                        .componentId("componentX")
                        .addMappings(tableSettings)
                        .requestedRange(new OffsetRange(0, 50))
                        .build();
        checkResults(dataStore, tableResultRequest, 0, true);
    }

    void sortedCountedTextTest2() {
        final Sort sort = new Sort(0, SortDirection.ASCENDING);

        final TableSettings tableSettings = TableSettings.builder()
                .addColumns(Column.builder()
                        .id("Count")
                        .name("Count")
                        .expression("count()")
                        .build())
                .addColumns(Column.builder()
                        .id("Text")
                        .name("Text")
                        .expression(ParamUtil.create("Text"))
                        .sort(sort)
                        .group(0)
                        .build())
                .build();

        final DataStore dataStore = create(tableSettings);

        for (int i = 0; i < 3000; i++) {
            final String text = "Text " + (int) (Math.random() * 100);
            dataStore.accept(Val.of(ValString.create(text)));
        }

        // Wait for all items to be added.
        try {
            dataStore.getCompletionState().signalComplete();
            dataStore.getCompletionState().awaitCompletion();
        } catch (final InterruptedException e) {
            throw new RuntimeException(e.getMessage(), e);
        }

        final ResultRequest tableResultRequest =
                ResultRequest.builder()
                        .componentId("componentX")
                        .addMappings(tableSettings)
                        .requestedRange(new OffsetRange(0, 50))
                        .build();
        checkResults(dataStore, tableResultRequest, 1, false);
    }

    void sortedCountedTextTest3() {
        final Sort sort = new Sort(0, SortDirection.ASCENDING);

        final TableSettings tableSettings = TableSettings.builder()
                .addColumns(Column.builder()
                        .id("Count")
                        .name("Count")
                        .expression("count()")
                        .build())
                .addColumns(Column.builder()
                        .id("Text")
                        .name("Text")
                        .expression(ParamUtil.create("Text"))
                        .sort(sort)
                        .group(0)
                        .build())
                .build();

        final DataStore dataStore = create(tableSettings);

        for (int i = 0; i < 3000; i++) {
            final String text = "Text " + (int) (Math.random() * 100);
            dataStore.accept(Val.of(ValString.create(text)));
        }

        // Wait for all items to be added.
        try {
            dataStore.getCompletionState().signalComplete();
            dataStore.getCompletionState().awaitCompletion();
        } catch (final InterruptedException e) {
            throw new RuntimeException(e.getMessage(), e);
        }

        final ResultRequest tableResultRequest =
                ResultRequest.builder()
                        .componentId("componentX")
                        .addMappings(tableSettings)
                        .requestedRange(new OffsetRange(0, 50))
                        .build();
        checkResults(dataStore, tableResultRequest, 1, false);
    }

    void firstLastSelectorTest() {
        final Sort sort = new Sort(0, SortDirection.ASCENDING);

        final String param = ParamUtil.create("Number");
        final TableSettings tableSettings = TableSettings.builder()
                .addColumns(Column.builder()
                        .id("Group")
                        .name("Group")
                        .expression("${group}")
                        .group(0)
                        .build())
                .addColumns(Column.builder()
                        .id("Number")
                        .name("Number")
                        .expression("concat(first(" + param + "), ' ', last(" + param + "))")
                        .build())
                .addColumns(Column.builder()
                        .id("Number Sorted")
                        .name("Number Sorted")
                        .expression(param)
                        .sort(sort)
                        .build())
                .build();

        final DataStore dataStore = create(tableSettings);

        for (int i = 1; i <= 30; i++) {
            dataStore.accept(Val.of(ValString.create("group"), ValLong.create(i)));
        }

        // Wait for all items to be added.
        try {
            dataStore.getCompletionState().signalComplete();
            dataStore.getCompletionState().awaitCompletion();
        } catch (final InterruptedException e) {
            throw new RuntimeException(e.getMessage(), e);
        }

        final ResultRequest tableResultRequest =
                ResultRequest.builder()
                        .componentId("componentX")
                        .addMappings(tableSettings)
                        .requestedRange(new OffsetRange(0, 50))
                        .build();

        final TableResultCreator tableComponentResultCreator = new TableResultCreator();
        final TableResult searchResult = (TableResult) tableComponentResultCreator.create(dataStore,
                tableResultRequest);

        assertThat(searchResult.getTotalResults()).isOne();

        for (final Row result : searchResult.getRows()) {
            final String value = result.getValues().get(1);
            System.out.println(value);
            assertThat(value).isEqualTo("1 30");
        }
    }

    private void checkResults(final DataStore dataStore,
                              final ResultRequest tableResultRequest,
                              final int sortCol,
                              final boolean numeric) {
        // Make sure we only get 2000 results.
        final TableResultCreator tableComponentResultCreator = new TableResultCreator();
        final TableResult searchResult = (TableResult) tableComponentResultCreator.create(dataStore,
                tableResultRequest);

        assertThat(searchResult.getResultRange().getLength() <= 50).isTrue();
        assertThat(searchResult.getTotalResults() <= 3000).isTrue();

        String lastValue = null;
        for (final Row result : searchResult.getRows()) {
            final String value = result.getValues().get(sortCol);
            if (lastValue != null) {
                if (numeric) {
                    final double d1 = Double.parseDouble(lastValue);
                    final double d2 = Double.parseDouble(value);

                    final int diff = Double.compare(d1, d2);

                    assertThat(diff <= 0).isTrue();
                } else {
                    final int diff = lastValue.compareTo(value);
                    assertThat(diff <= 0).isTrue();
                }
            }
            lastValue = value;
        }
    }

    DataStore create(final TableSettings tableSettings) {
        // Create a set of sizes that are the minimum values for the combination of user provided sizes for the table
        // and the default maximum sizes.
        final Sizes defaultMaxResultsSizes = Sizes.create(50);
        final Sizes maxResults = Sizes.min(Sizes.create(tableSettings.getMaxResults()), defaultMaxResultsSizes);
        final DataStoreSettings dataStoreSettings = DataStoreSettings
                .createBasicSearchResultStoreSettings()
                .copy()
                .maxResults(maxResults)
                .build();
        return create(tableSettings, dataStoreSettings);
    }

    DataStore createUnlimitedDataStore(final TableSettings tableSettings) {
        final DataStoreSettings dataStoreSettings = DataStoreSettings
                .createBasicSearchResultStoreSettings()
                .copy()
                .maxResults(Sizes.unlimited())
                .build();
        return create(tableSettings, dataStoreSettings);
    }

    DataStore create(final TableSettings tableSettings, final DataStoreSettings dataStoreSettings) {
        return record(create(
                SearchRequestSource.createBasic(),
                new QueryKey(UUID.randomUUID().toString()),
                "0",
                tableSettings,
                createResultStoreConfig(),
                dataStoreSettings,
                UUID.randomUUID().toString()));
    }

    /**
     * As the production default config but with a map size fit for what these tests write, rather
     * than the production default of 10GiB of reserved address space per store.
     */
    static SearchResultStoreConfig createResultStoreConfig() {
        return new SearchResultStoreConfig(
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                ResultStoreLmdbConfig.builder()
                        .localDir("search_results")
                        .maxStoreSize(ByteSize.ofGibibytes(1))
                        .build(),
                null,
                null,
                null);
    }

    abstract DataStore create(SearchRequestSource searchRequestSource,
                              QueryKey queryKey,
                              String componentId,
                              TableSettings tableSettings,
                              SearchResultStoreConfig resultStoreConfig,
                              DataStoreSettings dataStoreSettings,
                              String subDirectory);
}
