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

import stroom.lmdb.LmdbLibrary;
import stroom.lmdb.LmdbLibraryConfig;
import stroom.lmdb2.LmdbEnv;
import stroom.lmdb2.LmdbEnvDir;
import stroom.lmdb2.LmdbEnvDirFactory;
import stroom.lmdb2.ReadTxn;
import stroom.query.api.Column;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.Format;
import stroom.query.api.HoppingWindow;
import stroom.query.api.OffsetRange;
import stroom.query.api.ParamUtil;
import stroom.query.api.QueryKey;
import stroom.query.api.ResultRequest;
import stroom.query.api.Row;
import stroom.query.api.SearchRequestSource;
import stroom.query.api.SearchRequestSource.SourceType;
import stroom.query.api.Sort;
import stroom.query.api.Sort.SortDirection;
import stroom.query.api.TableResult;
import stroom.query.api.TableSettings;
import stroom.query.common.v2.format.FormatterFactory;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDate;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValString;
import stroom.util.io.ByteSize;
import stroom.util.io.PathCreator;
import stroom.util.io.SimplePathCreator;
import stroom.util.io.TempDirProvider;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.SimpleMetrics;

import com.esotericsoftware.kryo.io.Input;
import com.esotericsoftware.kryo.io.Output;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.lmdbjava.Env.EnvInUseException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestLmdbDataStore extends AbstractDataStoreTest {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TestLmdbDataStore.class);


    private Path tempDir;
    private ExecutorService executorService;

    @BeforeEach
    void setup(@TempDir final Path tempDir) {
        this.tempDir = tempDir;
        executorService = Executors.newCachedThreadPool();
    }

    @AfterEach
    void after() {
        // Clear the stores before closing the executor. JUnit runs subclass @AfterEach methods
        // before superclass ones, so without this explicit call the executor close would run
        // first and, for a test that failed leaving a store unterminated, await that store's
        // still-polling transfer task forever - turning a test failure into a hang. Clearing
        // terminates every store's transfer thread, so the close() below then completes, giving
        // deterministic ordering: transfer threads finished before JUnit deletes the @TempDir.
        clearCreatedStores();
        executorService.close();
    }

    @Override
    DataStore create(final SearchRequestSource searchRequestSource,
                     final QueryKey queryKey,
                     final String componentId,
                     final TableSettings tableSettings,
                     final SearchResultStoreConfig resultStoreConfig,
                     final DataStoreSettings dataStoreSettings,
                     final String subDirectory) {
        final FieldIndex fieldIndex = new FieldIndex();

        final TempDirProvider tempDirProvider = () -> tempDir;
        final PathCreator pathCreator = new SimplePathCreator(() -> tempDir, () -> tempDir);
        final LmdbLibraryConfig lmdbLibraryConfig = new LmdbLibraryConfig();
        final LmdbEnvDirFactory lmdbEnvDirFactory = new LmdbEnvDirFactory(
                new LmdbLibrary(pathCreator, tempDirProvider, () -> lmdbLibraryConfig), pathCreator);
        final LmdbEnvDir lmdbEnvDir = lmdbEnvDirFactory
                .builder()
                .config(resultStoreConfig.getLmdbConfig())
                .subDir(subDirectory)
                .build();
        final LmdbEnv.Builder lmdbEnvBuilder = LmdbEnv
                .builder()
                .config(resultStoreConfig.getLmdbConfig())
                .lmdbEnvDir(lmdbEnvDir);
        final ErrorConsumerImpl errorConsumer = new ErrorConsumerImpl();
        lastErrorConsumer = errorConsumer;
        return new LmdbDataStore(
                searchRequestSource,
                lmdbEnvBuilder,
                resultStoreConfig,
                queryKey,
                componentId,
                tableSettings,
                expressionContext,
                fieldIndex,
                Collections.emptyMap(),
                dataStoreSettings,
                () -> executorService,
                errorConsumer,
                new ExpressionPredicateFactory(),
                AnnotationMapperFactory.NO_OP,
                //TODO: DS
                null);
    }

    // Grouped rows are merged in memory until a commit, then with the row already stored. A small
    // put limit commits often, so most groups are merged with a stored row; the default merges them
    // all in memory. The results must be the same.
    @ParameterizedTest
    @CsvSource({"1", "3", "10000"})
    void groupedRowsMergeTheSameWhateverTheCommitInterval(final int maxPutsBeforeCommit) {
        final TableSettings tableSettings = TableSettings.builder()
                .addColumns(Column.builder()
                        .id("Group")
                        .name("Group")
                        .expression(ParamUtil.create("Group"))
                        .group(0)
                        .build())
                .addColumns(Column.builder()
                        .id("Count")
                        .name("Count")
                        .expression("count()")
                        .build())
                .addColumns(Column.builder()
                        .id("Sum")
                        .name("Sum")
                        .expression("sum(" + ParamUtil.create("Value") + ")")
                        .build())
                .build();
        final SearchResultStoreConfig config = new SearchResultStoreConfig(
                maxPutsBeforeCommit,
                null,
                null,
                null,
                null,
                null,
                null,
                createResultStoreConfig().getLmdbConfig(),
                null,
                null,
                null);
        final DataStore dataStore = record(create(
                SearchRequestSource.createBasic(),
                new QueryKey(UUID.randomUUID().toString()),
                "0",
                tableSettings,
                config,
                DataStoreSettings.createBasicSearchResultStoreSettings()
                        .copy()
                        .maxResults(Sizes.unlimited())
                        .build(),
                UUID.randomUUID().toString()));

        final int groups = 37;
        final int rows = 5_000;
        final long[] counts = new long[groups];
        final long[] sums = new long[groups];
        for (int i = 0; i < rows; i++) {
            final int group = (i * 7) % groups;
            counts[group]++;
            sums[group] += i;
            dataStore.accept(Val.of(ValString.create("group-" + group), ValLong.create(i)));
        }

        final List<List<String>> expected = new ArrayList<>();
        for (int group = 0; group < groups; group++) {
            expected.add(List.of("group-" + group, Long.toString(counts[group]), Long.toString(sums[group])));
        }
        assertThat(windowRows(dataStore, tableSettings, 3))
                .containsExactlyInAnyOrderElementsOf(expected);
    }

    // A page is made by sorting rows into a buffer that is trimmed to the rows that can reach it, and
    // rows that sort past the trimmed buffer are left out as they come. Paging through every row, with
    // many rows tied on the sort value, must still give each row once and in order.
    @ParameterizedTest
    @CsvSource({"ASCENDING", "DESCENDING"})
    void sortedPagesGiveEveryRowOnceInOrder(final SortDirection direction) {
        final TableSettings tableSettings = TableSettings.builder()
                .addColumns(Column.builder()
                        .id("Value")
                        .name("Value")
                        .expression(ParamUtil.create("Value"))
                        .sort(new Sort(0, direction))
                        .build())
                .addColumns(Column.builder()
                        .id("Id")
                        .name("Id")
                        .expression(ParamUtil.create("Id"))
                        .build())
                .build();
        final DataStore dataStore = createUnlimitedDataStore(tableSettings);

        final int rows = 5_000;
        final int values = 97;
        for (int i = 0; i < rows; i++) {
            dataStore.accept(Val.of(ValLong.create((i * 31L) % values), ValLong.create(i)));
        }
        try {
            dataStore.getCompletionState().signalComplete();
            dataStore.getCompletionState().awaitCompletion();
        } catch (final InterruptedException e) {
            throw new RuntimeException(e.getMessage(), e);
        }

        // Pages that start in the middle of a run of tied rows, and a deep one.
        final List<Long> pagedValues = new ArrayList<>();
        final Set<String> pagedIds = new HashSet<>();
        final int pageLength = 333;
        for (int offset = 0; offset < rows; offset += pageLength) {
            final ResultRequest request = ResultRequest.builder()
                    .componentId("componentX")
                    .addMappings(tableSettings)
                    .requestedRange(new OffsetRange(offset, pageLength))
                    .build();
            final TableResult page = (TableResult) new TableResultCreator().create(dataStore, request);
            for (final Row row : page.getRows()) {
                final long value = Long.parseLong(row.getValues().get(0));
                final long id = Long.parseLong(row.getValues().get(1));
                assertThat((id * 31L) % values).isEqualTo(value);
                pagedValues.add(value);
                assertThat(pagedIds.add(row.getValues().get(1)))
                        .as("row %s given twice", id)
                        .isTrue();
            }
        }

        assertThat(pagedIds).hasSize(rows);
        final List<Long> expected = new ArrayList<>(pagedValues);
        expected.sort(direction == SortDirection.ASCENDING
                ? Comparator.naturalOrder()
                : Comparator.reverseOrder());
        assertThat(pagedValues).isEqualTo(expected);
    }

    // Later pages come from the sorted rows of the page before. Rows added since, or a different
    // sort, must not be served from them.
    @Test
    void cachedPagesFollowNewRowsAndSortChanges() {
        final TableSettings descending = sortedValueTable(SortDirection.DESCENDING);
        final TableSettings ascending = sortedValueTable(SortDirection.ASCENDING);
        final LmdbDataStore dataStore = (LmdbDataStore) createUnlimitedDataStore(descending);

        for (int i = 0; i < 3_000; i++) {
            dataStore.accept(Val.of(ValLong.create(i), ValLong.create(i)));
        }
        dataStore.sync();
        assertThat(pageValues(dataStore, descending, 0, 3)).containsExactly(2999L, 2998L, 2997L);
        assertThat(pageValues(dataStore, descending, 10, 3)).containsExactly(2989L, 2988L, 2987L);

        // Rows added after the first pages sort first.
        dataStore.accept(Val.of(ValLong.create(5_000L), ValLong.create(5_000L)));
        dataStore.accept(Val.of(ValLong.create(4_000L), ValLong.create(4_000L)));
        dataStore.sync();
        assertThat(pageValues(dataStore, descending, 0, 3)).containsExactly(5000L, 4000L, 2999L);
        assertThat(pageValues(dataStore, descending, 10, 3)).containsExactly(2991L, 2990L, 2989L);

        // The other way round.
        assertThat(pageValues(dataStore, ascending, 0, 3)).containsExactly(0L, 1L, 2L);
        assertThat(pageValues(dataStore, descending, 0, 3)).containsExactly(5000L, 4000L, 2999L);

        // Beyond the rows cached for the pages so far.
        assertThat(pageValues(dataStore, descending, 2_990, 20)).containsExactly(
                11L, 10L, 9L, 8L, 7L, 6L, 5L, 4L, 3L, 2L, 1L, 0L);
    }

    private TableSettings sortedValueTable(final SortDirection direction) {
        return TableSettings.builder()
                .addColumns(Column.builder()
                        .id("Value")
                        .name("Value")
                        .expression(ParamUtil.create("Value"))
                        .sort(new Sort(0, direction))
                        .build())
                .addColumns(Column.builder()
                        .id("Id")
                        .name("Id")
                        .expression(ParamUtil.create("Id"))
                        .build())
                .build();
    }

    private List<Long> pageValues(final DataStore dataStore,
                                  final TableSettings tableSettings,
                                  final int offset,
                                  final int length) {
        final ResultRequest request = ResultRequest.builder()
                .componentId("componentX")
                .addMappings(tableSettings)
                .requestedRange(new OffsetRange(offset, length))
                .build();
        final TableResult page = (TableResult) new TableResultCreator().create(dataStore, request);
        return page.getRows()
                .stream()
                .map(row -> Long.parseLong(row.getValues().getFirst()))
                .toList();
    }

    // Sorted items leave out items that can't be kept once trimmed. What they keep must be what a
    // stable sort of every item would keep, ties included, whichever end is kept.
    @ParameterizedTest
    @CsvSource({
            "false, 1", "false, 10", "false, 499", "false, 2500",
            "true, 1", "true, 10", "true, 499", "true, 2500"})
    void sortedItemsKeepWhatAStableSortOfEveryItemKeeps(final boolean trimTop, final int trimmedSize) {
        final CompiledSorter<Item> sorter = new CompiledSorter<>() {
            @Override
            public int compare(final Item o1, final Item o2) {
                return Long.compare(o1.getValue(0).toLong(), o2.getValue(0).toLong());
            }
        };
        final int maxSize = Math.max(trimmedSize * 2, 1_000);
        final LmdbDataStore.SortedItems sortedItems = new LmdbDataStore.SortedItems(
                64, maxSize, trimmedSize, trimTop, sorter);

        final List<Item> all = new ArrayList<>();
        final Random random = new Random(42);
        for (int i = 0; i < 20_000; i++) {
            // Few values, so most items tie with others.
            final Item item = new TestItem(ValLong.create(random.nextInt(50)), ValLong.create(i));
            all.add(item);
            sortedItems.add(item);
        }

        final List<Item> sorted = new ArrayList<>(all);
        sorted.sort(sorter);
        final List<Item> expected = trimTop
                ? sorted.subList(sorted.size() - trimmedSize, sorted.size())
                : sorted.subList(0, trimmedSize);
        final List<Item> kept = new ArrayList<>();
        sortedItems.getIterable().forEach(kept::add);
        assertThat(kept).containsExactlyElementsOf(expected);
    }

    @Test
    void windowGroupsRowsByTheWindowTheyAreIn() {
        final TableSettings tableSettings = windowTable("1d", null);
        final DataStore dataStore = create(tableSettings);

        addEvent(dataStore, "2026-03-10T09:14:00Z", "user1");
        addEvent(dataStore, "2026-03-10T23:59:59.999Z", "user1");
        addEvent(dataStore, "2026-03-11T00:00:00Z", "user1");
        addEvent(dataStore, "2026-03-10T12:00:00Z", "user2");

        assertThat(windowRows(dataStore, tableSettings)).containsExactlyInAnyOrder(
                List.of("user1", "2026-03-10T00:00:00.000Z", "2026-03-11T00:00:00.000Z", "2"),
                List.of("user1", "2026-03-11T00:00:00.000Z", "2026-03-12T00:00:00.000Z", "1"),
                List.of("user2", "2026-03-10T00:00:00.000Z", "2026-03-11T00:00:00.000Z", "1"));
    }

    @Test
    void hoppingWindowCountsARowInEveryWindowThatCoversIt() {
        final TableSettings tableSettings = windowTable("1h", "30m");
        final DataStore dataStore = create(tableSettings);

        addEvent(dataStore, "2026-03-10T10:10:00Z", "user1");
        addEvent(dataStore, "2026-03-10T10:40:00Z", "user1");
        addEvent(dataStore, "2026-03-10T11:20:00Z", "user1");

        // The hour from 10:30 holds the events at 10:40 and 11:20, which the old window code never
        // counted together.
        assertThat(windowRows(dataStore, tableSettings)).containsExactlyInAnyOrder(
                List.of("user1", "2026-03-10T09:30:00.000Z", "2026-03-10T10:30:00.000Z", "1"),
                List.of("user1", "2026-03-10T10:00:00.000Z", "2026-03-10T11:00:00.000Z", "2"),
                List.of("user1", "2026-03-10T10:30:00.000Z", "2026-03-10T11:30:00.000Z", "2"),
                List.of("user1", "2026-03-10T11:00:00.000Z", "2026-03-10T12:00:00.000Z", "1"));
    }

    @Test
    void rowWithNoWindowTimeIsLeftOutAndReportedOnce() {
        final TableSettings tableSettings = windowTable("1d", null);
        final DataStore dataStore = create(tableSettings);

        addEvent(dataStore, "2026-03-10T09:14:00Z", "user1");
        dataStore.accept(Val.of(ValNull.INSTANCE, ValString.create("user1")));
        dataStore.accept(Val.of(ValString.create("not a time"), ValString.create("user1")));
        // A date written as text is still a time.
        dataStore.accept(Val.of(ValString.create("2026-03-10T10:00:00.000Z"), ValString.create("user1")));

        assertThat(windowRows(dataStore, tableSettings)).containsExactly(
                List.of("user1", "2026-03-10T00:00:00.000Z", "2026-03-11T00:00:00.000Z", "2"));
        assertThat(lastErrorConsumer.getErrorMessages())
                .hasSize(1)
                .first()
                .satisfies(message -> assertThat(message.getMessage())
                        .isEqualTo("2 rows with no time in the window field 'EventTime' were left out of "
                                   + "the results"));
    }

    @Test
    void lagAndLeadGiveTheCountOfTheWindowsEitherSide() {
        final TableSettings tableSettings = lagTable("1d", null);
        final DataStore dataStore = create(tableSettings);

        addEvent(dataStore, "2026-03-10T09:00:00Z", "user1");
        addEvent(dataStore, "2026-03-10T10:00:00Z", "user1");
        addEvent(dataStore, "2026-03-11T09:00:00Z", "user1");
        addEvent(dataStore, "2026-03-13T09:00:00Z", "user1");
        // Another user's events are not counted in the windows of the first.
        addEvent(dataStore, "2026-03-11T09:00:00Z", "user2");
        addEvent(dataStore, "2026-03-12T09:00:00Z", "user2");

        // The columns are the user, the start of the window, its count, the count of the window
        // before and the count of the window after. A user has a row for a day they did nothing on
        // if a day either side reads it, as user1 does for the 12th. The data runs from the 10th to
        // the 13th, so there are no rows for the 9th or the 14th, and the days outside that range
        // have no count, where an empty day inside it has a count of zero.
        assertThat(windowRows(dataStore, tableSettings, 5)).containsExactlyInAnyOrder(
                Arrays.asList("user1", "2026-03-10T00:00:00.000Z", "2", null, "1"),
                Arrays.asList("user1", "2026-03-11T00:00:00.000Z", "1", "2", "0"),
                Arrays.asList("user1", "2026-03-12T00:00:00.000Z", "0", "1", "1"),
                Arrays.asList("user1", "2026-03-13T00:00:00.000Z", "1", "0", null),
                Arrays.asList("user2", "2026-03-10T00:00:00.000Z", "0", null, "1"),
                Arrays.asList("user2", "2026-03-11T00:00:00.000Z", "1", "0", "1"),
                Arrays.asList("user2", "2026-03-12T00:00:00.000Z", "1", "1", "0"),
                Arrays.asList("user2", "2026-03-13T00:00:00.000Z", "0", "1", null));
    }

    // A search across nodes builds a store on each node and sends its rows to the node that the
    // search was started on, which merges them. The result is the same as if one store had been
    // given every event.
    @Test
    void lagAndLeadOfRowsMergedFromTwoNodes() throws InterruptedException {
        final TableSettings tableSettings = lagTable("1d", null);
        final DataStoreSettings nodeSettings = DataStoreSettings.createPayloadProducerSearchResultStoreSettings();
        final DataStore node1 = create(tableSettings, nodeSettings);
        final DataStore node2 = create(tableSettings, nodeSettings);
        final DataStore dataStore = create(tableSettings);

        // The events of the same user and day are split between the nodes.
        addEvent(node1, "2026-03-10T09:00:00Z", "user1");
        addEvent(node2, "2026-03-10T10:00:00Z", "user1");
        addEvent(node2, "2026-03-11T09:00:00Z", "user1");
        addEvent(node1, "2026-03-13T09:00:00Z", "user1");
        addEvent(node1, "2026-03-11T09:00:00Z", "user2");
        addEvent(node2, "2026-03-12T09:00:00Z", "user2");

        transferPayloads(node1, dataStore);
        transferPayloads(node2, dataStore);

        // The same rows as lagAndLeadGiveTheCountOfTheWindowsEitherSide().
        assertThat(windowRows(dataStore, tableSettings, 5)).containsExactlyInAnyOrder(
                Arrays.asList("user1", "2026-03-10T00:00:00.000Z", "2", null, "1"),
                Arrays.asList("user1", "2026-03-11T00:00:00.000Z", "1", "2", "0"),
                Arrays.asList("user1", "2026-03-12T00:00:00.000Z", "0", "1", "1"),
                Arrays.asList("user1", "2026-03-13T00:00:00.000Z", "1", "0", null),
                Arrays.asList("user2", "2026-03-10T00:00:00.000Z", "0", null, "1"),
                Arrays.asList("user2", "2026-03-11T00:00:00.000Z", "1", "0", "1"),
                Arrays.asList("user2", "2026-03-12T00:00:00.000Z", "1", "1", "0"),
                Arrays.asList("user2", "2026-03-13T00:00:00.000Z", "0", "1", null));
    }

    // A node sends the windows it holds real rows for with its rows, so the store they are merged into
    // does not read through all of its rows to find its windows.
    @Test
    void rowsMergedFromTwoNodesDoNotMakeTheStoreReadThroughItsRows() throws InterruptedException {
        final TableSettings tableSettings = lagTable("1d", null);
        final DataStoreSettings nodeSettings = DataStoreSettings.createPayloadProducerSearchResultStoreSettings();
        final DataStore node1 = create(tableSettings, nodeSettings);
        final DataStore node2 = create(tableSettings, nodeSettings);
        final DataStore dataStore = create(tableSettings);

        // Only node2 has a real row on the 13th, so the merged store must learn of it from node2.
        addEvent(node1, "2026-03-10T09:00:00Z", "user1");
        addEvent(node2, "2026-03-10T10:00:00Z", "user1");
        addEvent(node2, "2026-03-13T09:00:00Z", "user1");

        transferPayloads(node1, dataStore);
        transferPayloads(node2, dataStore);

        assertThat(windowRows(dataStore, tableSettings, 5)).containsExactlyInAnyOrder(
                Arrays.asList("user1", "2026-03-10T00:00:00.000Z", "2", null, "0"),
                Arrays.asList("user1", "2026-03-11T00:00:00.000Z", "0", "2", "0"),
                Arrays.asList("user1", "2026-03-12T00:00:00.000Z", "0", "0", "1"),
                Arrays.asList("user1", "2026-03-13T00:00:00.000Z", "1", "0", null));
        assertThat(((LmdbDataStore) dataStore).getWindowExtentScanCount()).isZero();
    }

    @Test
    void hoppingWindowRowsMergedFromTwoNodes() throws InterruptedException {
        final TableSettings tableSettings = windowTable("1h", "30m");
        final DataStoreSettings nodeSettings = DataStoreSettings.createPayloadProducerSearchResultStoreSettings();
        final DataStore node1 = create(tableSettings, nodeSettings);
        final DataStore node2 = create(tableSettings, nodeSettings);
        final DataStore single = create(tableSettings);
        final DataStore merged = create(tableSettings);

        final List<String> times = List.of(
                "2026-03-10T10:10:00Z",
                "2026-03-10T10:40:00Z",
                "2026-03-10T10:50:00Z",
                "2026-03-10T11:20:00Z");
        for (int i = 0; i < times.size(); i++) {
            addEvent(single, times.get(i), "user1");
            addEvent(i % 2 == 0
                    ? node1
                    : node2, times.get(i), "user1");
        }
        transferPayloads(node1, merged);
        transferPayloads(node2, merged);

        assertThat(windowRows(merged, tableSettings))
                .isNotEmpty()
                .containsExactlyInAnyOrderElementsOf(windowRows(single, tableSettings));
    }

    @Test
    void lagOfAHoppingWindowReadsTheWindowOneSizeBefore() {
        final TableSettings tableSettings = lagTable("1h", "30m");
        final DataStore dataStore = create(tableSettings);

        addEvent(dataStore, "2026-03-10T10:10:00Z", "user1");
        addEvent(dataStore, "2026-03-10T10:40:00Z", "user1");
        addEvent(dataStore, "2026-03-10T11:20:00Z", "user1");

        // The hour from 11:00 holds one event, and the hour before it, from 10:00, holds two. The
        // window that starts half an hour before is not the one that is read.
        assertThat(windowRows(dataStore, tableSettings, 5)).containsExactlyInAnyOrder(
                Arrays.asList("user1", "2026-03-10T09:30:00.000Z", "1", null, "2"),
                Arrays.asList("user1", "2026-03-10T10:00:00.000Z", "2", null, "1"),
                Arrays.asList("user1", "2026-03-10T10:30:00.000Z", "2", "1", null),
                Arrays.asList("user1", "2026-03-10T11:00:00.000Z", "1", "2", null));
    }

    @Test
    void rowsCopiedFromAnotherWindowAreNotAmongTheRowsOfTheWindow() {
        // Showing detail keeps every row below its group.
        final TableSettings tableSettings = lagTable("1d", null).copy().showDetail(true).build();
        final DataStore dataStore = create(tableSettings);

        addEvent(dataStore, "2026-03-10T09:00:00Z", "user1");
        addEvent(dataStore, "2026-03-10T10:00:00Z", "user1");
        addEvent(dataStore, "2026-03-11T09:00:00Z", "user1");

        // Three events give three rows below the groups, and not one more for each copy.
        final long detailRows = windowRowDepths(dataStore, tableSettings)
                .stream()
                .filter(depth -> depth > 0)
                .count();
        assertThat(detailRows).isEqualTo(3);
    }

    @Test
    void comparisonOfTwoExpressionsFiltersRows() {
        // What `having count() > lag(count(), 1)` is parsed into: a hidden column that is true or
        // false, and a filter on it.
        final TableSettings tableSettings = lagTable("1d", null)
                .copy()
                .addColumns(Column.builder()
                        .id("__having_1__")
                        .name("having_1")
                        .expression("count() > lag(count(), 1, 'window:1d|||Z')")
                        .visible(false)
                        .special(true)
                        .build())
                .aggregateFilter(ExpressionOperator.builder()
                        .addTerm(ExpressionTerm.builder()
                                .field("having_1")
                                .condition(Condition.EQUALS)
                                .value("true")
                                .build())
                        .build())
                .build();
        final DataStore dataStore = create(tableSettings);

        addEvent(dataStore, "2026-03-10T09:00:00Z", "user1");
        addEvent(dataStore, "2026-03-11T09:00:00Z", "user1");
        addEvent(dataStore, "2026-03-11T10:00:00Z", "user1");
        addEvent(dataStore, "2026-03-12T09:00:00Z", "user1");

        // Only the 11th has more events than the day before it. The 10th has no day before to compare
        // with, and the 12th has fewer.
        assertThat(windowRows(dataStore, tableSettings, 5)).containsExactly(
                Arrays.asList("user1", "2026-03-11T00:00:00.000Z", "2", "1", "1"));
    }

    @Test
    void closedWindowTimeIsTheStartOfTheLatestWindowToHaveEnded() {
        final LmdbDataStore dataStore = (LmdbDataStore) create(windowTable("1h", null));

        assertThat(Instant.ofEpochMilli(dataStore.getClosedWindowTime(
                Instant.parse("2026-03-10T10:25:00Z").toEpochMilli())))
                .isEqualTo(Instant.parse("2026-03-10T09:00:00Z"));
    }

    @Test
    void closedWindowTimeWaitsForTheWindowThatLeadReads() {
        // The table reads the window after a row's own, so a row is closed when that one has ended.
        final LmdbDataStore dataStore = (LmdbDataStore) create(lagTable("1h", null));

        assertThat(Instant.ofEpochMilli(dataStore.getClosedWindowTime(
                Instant.parse("2026-03-10T10:25:00Z").toEpochMilli())))
                .isEqualTo(Instant.parse("2026-03-10T08:00:00Z"));
    }

    @Test
    void closedWindowTimeOfATableWithNoWindowsIsTheTimeGiven() {
        final LmdbDataStore dataStore = (LmdbDataStore) create(TableSettings.builder()
                .addColumns(Column.builder()
                        .id("UserId")
                        .name("UserId")
                        .expression("${UserId}")
                        .build())
                .build());

        assertThat(dataStore.getClosedWindowTime(1_234L)).isEqualTo(1_234L);
    }

    @Test
    void windowIsKeptUntilItIsJudgedAndNoLaterWindowReadsIt() {
        // The table reads the window before a row's own. The 10th has been judged, and the 11th,
        // which is next, reads the 10th, so every day before the 9th may be deleted.
        final LmdbDataStore dataStore = (LmdbDataStore) create(lagTable("1d", null));

        assertThat(Instant.ofEpochMilli(dataStore.getDeletableWindowTime(
                Instant.parse("2026-03-10T00:00:00Z").toEpochMilli())))
                .isEqualTo(Instant.parse("2026-03-08T23:59:59.999Z"));
        // Nothing has been judged, so nothing may be deleted.
        assertThat(dataStore.getDeletableWindowTime(null)).isNegative();
    }

    @Test
    void tableWithNoWindowsDoesNotLimitWhatIsDeleted() {
        final LmdbDataStore dataStore = (LmdbDataStore) create(TableSettings.builder()
                .addColumns(Column.builder()
                        .id("UserId")
                        .name("UserId")
                        .expression("${UserId}")
                        .build())
                .build());

        assertThat(dataStore.getDeletableWindowTime(null)).isEqualTo(Long.MAX_VALUE);
    }

    @Test
    void tooManyCopiesOfEachRowIsRefused() {
        // Each row is in 60 windows, and is copied again to each for lag and for lead.
        assertThatThrownBy(() -> create(lagTable("1h", "1m")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Each event would be copied 180 times")
                .hasMessageContaining("the most allowed is 100");
    }

    @Test
    void windowFunctionInATableWithNoWindowIsRefused() {
        final TableSettings tableSettings = TableSettings.builder()
                .addColumns(Column.builder()
                        .id("Starts")
                        .name("Starts")
                        .expression("windowStart('window:1h|||Z')")
                        .build())
                .build();

        assertThatThrownBy(() -> create(tableSettings))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("can only be used in a query that has a window clause");
    }

    // A table need not come from StroomQL, which is where the limits on a window are first applied.
    @Test
    void windowThatStroomQlWouldRefuseIsRefusedByTheStore() {
        assertThatThrownBy(() -> create(windowTable("1d", "1m")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Each event would be in 1440 windows, and the most allowed is 100");

        final TableSettings notGrouped = TableSettings.builder()
                .window(new HoppingWindow("EventTime", "1h", "30m", null, "Z"))
                .addColumns(Column.builder().id("Events").name("Events").expression("count()").build())
                .build();
        assertThatThrownBy(() -> create(notGrouped))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must have a column that is grouped by windowKey()");

        final TableSettings noTimeField = windowTable("1d", null)
                .copy()
                .window(new HoppingWindow(null, "1d", null, null, "Z"))
                .build();
        assertThatThrownBy(() -> create(noTimeField))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("has no time field");
    }

    // A table of events per user per window, as `window EventTime by <size> advance <advance>` with
    // `group by UserId` and `select UserId, windowStart(), windowEnd(), count()` is parsed into.
    private TableSettings windowTable(final String size, final String advance) {
        final HoppingWindow window = new HoppingWindow("EventTime", size, advance, null, "Z");
        final String windows = "'window:" + size + "|" + (advance == null
                ? ""
                : advance) + "||Z'";
        return TableSettings.builder()
                .window(window)
                .addColumns(Column.builder()
                        .id("UserId")
                        .name("UserId")
                        .expression(ParamUtil.create("UserId"))
                        .group(0)
                        .build())
                .addColumns(Column.builder()
                        .id("Starts")
                        .name("Starts")
                        .expression("windowStart(" + windows + ")")
                        .build())
                .addColumns(Column.builder()
                        .id("Ends")
                        .name("Ends")
                        .expression("windowEnd(" + windows + ")")
                        .build())
                .addColumns(Column.builder()
                        .id("Events")
                        .name("Events")
                        .expression("count()")
                        .build())
                .addColumns(Column.builder()
                        .id("__window__")
                        .name("__window__")
                        .expression("windowKey(" + windows + ")")
                        .group(0)
                        .visible(false)
                        .special(true)
                        .build())
                .build();
    }

    // A table of the events of each user in each window, with the events of the windows before and
    // after, as `select UserId, windowStart(), count(), lag(count(), 1), lead(count(), 1)` is parsed
    // into.
    private TableSettings lagTable(final String size, final String advance) {
        final HoppingWindow window = new HoppingWindow("EventTime", size, advance, null, "Z");
        final String windows = "'window:" + size + "|" + (advance == null
                ? ""
                : advance) + "||Z'";
        return TableSettings.builder()
                .window(window)
                .addColumns(Column.builder()
                        .id("UserId")
                        .name("UserId")
                        .expression(ParamUtil.create("UserId"))
                        .group(0)
                        .build())
                .addColumns(Column.builder()
                        .id("Starts")
                        .name("Starts")
                        .expression("windowStart(" + windows + ")")
                        .build())
                .addColumns(Column.builder()
                        .id("Events")
                        .name("Events")
                        .expression("count()")
                        .build())
                .addColumns(Column.builder()
                        .id("Before")
                        .name("Before")
                        .expression("lag(count(), 1, " + windows + ")")
                        .build())
                .addColumns(Column.builder()
                        .id("After")
                        .name("After")
                        .expression("lead(count(), 1, " + windows + ")")
                        .build())
                .addColumns(Column.builder()
                        .id("__window__")
                        .name("__window__")
                        .expression("windowKey(" + windows + ")")
                        .group(0)
                        .visible(false)
                        .special(true)
                        .build())
                .build();
    }

    // The depth of every row of a table with all of its groups open.
    private List<Integer> windowRowDepths(final DataStore dataStore, final TableSettings tableSettings) {
        try {
            dataStore.getCompletionState().signalComplete();
            dataStore.getCompletionState().awaitCompletion();
        } catch (final InterruptedException e) {
            throw new RuntimeException(e.getMessage(), e);
        }
        final ResultRequest closed = ResultRequest.builder()
                .componentId("componentX")
                .addMappings(tableSettings)
                .requestedRange(new OffsetRange(0, 100))
                .build();
        final Set<String> openGroups = ((TableResult) new TableResultCreator().create(dataStore, closed))
                .getRows()
                .stream()
                .map(Row::getGroupKey)
                .collect(Collectors.toSet());
        final ResultRequest open = ResultRequest.builder()
                .componentId("componentX")
                .addMappings(tableSettings)
                .requestedRange(new OffsetRange(0, 100))
                .openGroups(openGroups)
                .build();
        return ((TableResult) new TableResultCreator().create(dataStore, open))
                .getRows()
                .stream()
                .map(Row::getDepth)
                .toList();
    }

    // The store asks for the window's time field first, so it is the first value of a row.
    // Sends the rows of a node's store to another store, as a search across nodes does.
    private void transferPayloads(final DataStore node, final DataStore destination) throws InterruptedException {
        node.getCompletionState().signalComplete();
        boolean complete = false;
        for (int i = 0; i < 1_000 && !complete; i++) {
            // The node's store is complete once its last payload has been taken.
            complete = node.getCompletionState().awaitCompletion(10, TimeUnit.MILLISECONDS);
            final ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
            try (final Output output = new Output(outputStream)) {
                node.writePayload(output);
            }
            try (final Input input = new Input(new ByteArrayInputStream(outputStream.toByteArray()))) {
                destination.readPayload(input);
            }
        }
        assertThat(complete).isTrue();
    }

    private void addEvent(final DataStore dataStore, final String time, final String userId) {
        dataStore.accept(Val.of(ValDate.create(Instant.parse(time).toEpochMilli()), ValString.create(userId)));
    }

    private List<List<String>> windowRows(final DataStore dataStore, final TableSettings tableSettings) {
        return windowRows(dataStore, tableSettings, 4);
    }

    private List<List<String>> windowRows(final DataStore dataStore,
                                          final TableSettings tableSettings,
                                          final int columns) {
        try {
            dataStore.getCompletionState().signalComplete();
            dataStore.getCompletionState().awaitCompletion();
        } catch (final InterruptedException e) {
            throw new RuntimeException(e.getMessage(), e);
        }
        final ResultRequest tableResultRequest = ResultRequest.builder()
                .componentId("componentX")
                .addMappings(tableSettings)
                .requestedRange(new OffsetRange(0, 100))
                .build();
        final TableResult tableResult = (TableResult) new TableResultCreator().create(dataStore, tableResultRequest);
        return tableResult
                .getRows()
                .stream()
                .map(row -> row.getValues().subList(0, columns))
                .toList();
    }

    @Test
    void testBigValues() {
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
                .build();

        final DataStore dataStore = create(tableSettings);

        SimpleMetrics.setEnabled(true);
        SimpleMetrics.measure("Added data", () -> {
            for (int i = 0; i < 300_000; i++) {
                final Val val = ValString.create("Text " + i + "test".repeat(1000));
                dataStore.accept(Val.of(val, val));
            }

            // Wait for all items to be added.
            try {
                dataStore.getCompletionState().signalComplete();
                dataStore.getCompletionState().awaitCompletion();
            } catch (final InterruptedException e) {
                throw new RuntimeException(e.getMessage(), e);
            }
        });
        SimpleMetrics.report();

        SimpleMetrics.measure("Retrieved data", () -> {
            // Make sure we only get 50 results.
            final ResultRequest tableResultRequest = ResultRequest.builder()
                    .componentId("componentX")
                    .addMappings(tableSettings)
                    .requestedRange(new OffsetRange(0, 3000))
                    .build();
            final TableResultCreator tableComponentResultCreator = new TableResultCreator();
            final TableResult searchResult = (TableResult) tableComponentResultCreator.create(
                    dataStore,
                    tableResultRequest);
            assertThat(searchResult.getResultRange().getLength()).isEqualTo(50);
            assertThat(searchResult.getTotalResults().intValue()).isEqualTo(50);
        });
        SimpleMetrics.report();
    }

    @Disabled
    @Test
    void testMultiThread2() {
        final int threadCount = 100;
        final Executor executor = Executors.newFixedThreadPool(threadCount * 2);
        final CompletableFuture<?>[] writers = new CompletableFuture[threadCount];
        for (int i = 0; i < threadCount; i++) {
            writers[i] = CompletableFuture.runAsync(this::testMultiThread, executor);
        }
        CompletableFuture.allOf(writers).join();
    }

    @Disabled
    @Test
    void testMultiThread() {
        final int threadCount = 100;
        final FormatterFactory formatterFactory = new FormatterFactory(null);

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
                        .group(1)
                        .build())
                .addColumns(Column.builder()
                        .id("Text2")
                        .name("Text2")
                        .expression("first(" + ParamUtil.create("Text2") + ")")
                        .format(Format.TEXT)
                        .build())
                .addColumns(Column.builder()
                        .id("count")
                        .name("count")
                        .expression("count()")
                        .format(Format.NUMBER)
                        .build())
                .addColumns(Column.builder()
                        .id("countGroups")
                        .name("countGroups")
                        .expression("countGroups()")
                        .format(Format.NUMBER)
                        .build())
                .showDetail(true)
                .build();

        final DataStore dataStore = create(tableSettings);

        // Start reading data store.
        final AtomicBoolean reading = new AtomicBoolean(true);
        final CompletableFuture<?>[] readers = new CompletableFuture[threadCount];
        final CompletableFuture<?>[] writers = new CompletableFuture[threadCount];
        final Executor executor = Executors.newFixedThreadPool(threadCount * 2);

        for (int j = 0; j < threadCount; j++) {
            final int run = j;
            readers[j] = CompletableFuture.runAsync(() -> {
                LOGGER.info(() -> "Reading " + run);
                while (reading.get()) {
                    final ResultRequest tableResultRequest = ResultRequest.builder()
                            .componentId("componentX")
                            .addMappings(tableSettings)
                            .requestedRange(new OffsetRange(0, 3000))
                            .build();
                    final TableResultCreator tableComponentResultCreator = new TableResultCreator(
                            formatterFactory,
                            new ExpressionPredicateFactory());
                    final TableResult searchResult = (TableResult) tableComponentResultCreator.create(
                            dataStore,
                            tableResultRequest);
                    final Set<String> openGroups = searchResult
                            .getRows()
                            .stream()
                            .map(Row::getGroupKey)
                            .collect(Collectors.toSet());

                    final ResultRequest tableResultRequest2 = ResultRequest.builder()
                            .componentId("componentX")
                            .addMappings(tableSettings)
                            .requestedRange(new OffsetRange(0, 3000))
                            .openGroups(openGroups)
                            .build();

//                    if (!openGroups.isEmpty()) {
//                        LOGGER.info("Open groups: " + openGroups.size());
//                    }

                    final TableResultCreator tableComponentResultCreator2 = new TableResultCreator(
                            formatterFactory,
                            new ExpressionPredicateFactory());
                    final TableResult searchResult2 = (TableResult) tableComponentResultCreator2.create(
                            dataStore,
                            tableResultRequest2);


                    final Set<String> openGroups2 = searchResult2
                            .getRows()
                            .stream()
                            .map(Row::getGroupKey)
                            .collect(Collectors.toSet());

                    final ResultRequest tableResultRequest3 = ResultRequest.builder()
                            .componentId("componentX")
                            .addMappings(tableSettings)
                            .requestedRange(new OffsetRange(0, 3000))
                            .openGroups(openGroups2)
                            .build();

//                    if (!openGroups.isEmpty()) {
//                        LOGGER.info("Open groups: " + openGroups.size());
//                    }

                    final TableResultCreator tableComponentResultCreator3 = new TableResultCreator(
                            formatterFactory,
                            new ExpressionPredicateFactory());
                    final TableResult searchResult3 = (TableResult) tableComponentResultCreator2.create(
                            dataStore,
                            tableResultRequest3);
                }
            }, executor);
        }

        for (int j = 0; j < threadCount; j++) {
            final int run = j;
            writers[j] = CompletableFuture.runAsync(() -> {
                LOGGER.info(() -> "Writing " + run);
                for (int i = 0; i < 1_000_00; i++) {
                    final Val val1 = ValString.create("Text " + run);
                    final Val val2 = ValString.create("Text " + i);
                    dataStore.accept(Val.of(val1, val2));
                }
            }, executor);
        }
        CompletableFuture.allOf(writers).join();

        // Wait for all items to be added.
        try {
            dataStore.getCompletionState().signalComplete();
            dataStore.getCompletionState().awaitCompletion();
        } catch (final InterruptedException e) {
            throw new RuntimeException(e.getMessage(), e);
        }

        reading.set(false);
        CompletableFuture.allOf(readers).join();

        SimpleMetrics.measure("Retrieved data", () -> {
            final ResultRequest tableResultRequest = ResultRequest.builder()
                    .componentId("componentX")
                    .addMappings(tableSettings)
                    .requestedRange(new OffsetRange(0, 3000))
                    .build();
            final TableResultCreator tableComponentResultCreator = new TableResultCreator(
                    formatterFactory,
                    new ExpressionPredicateFactory());
            final TableResult searchResult = (TableResult) tableComponentResultCreator.create(
                    dataStore,
                    tableResultRequest);
        });
        SimpleMetrics.report();
    }

    @Test
    void testReload() throws Exception {
        final FormatterFactory formatterFactory = new FormatterFactory(null);

        final TableSettings tableSettings = TableSettings.builder()
                .addColumns(Column.builder()
                        .id("StreamId")
                        .name("StreamId")
                        .expression(ParamUtil.create("StreamId"))
                        .format(Format.NUMBER)
                        .build())
                .addColumns(Column.builder()
                        .id("EventId")
                        .name("EventId")
                        .expression(ParamUtil.create("EventId"))
                        .format(Format.NUMBER)
                        .build())
                .addColumns(Column.builder()
                        .id("EventTime")
                        .name("EventTime")
                        .expression(ParamUtil.create("EventTime"))
                        .format(Format.DATE_TIME)
                        .build())
                .build();

        final QueryKey queryKey = new QueryKey(UUID.randomUUID().toString());
        final SearchResultStoreConfig resultStoreConfig = createResultStoreConfig();
        final DataStoreSettings dataStoreSettings = DataStoreSettings.createAnalyticStoreSettings();
        final SearchRequestSource searchRequestSource = SearchRequestSource
                .builder()
                .sourceType(SourceType.TABLE_BUILDER_ANALYTIC)
                .build();
        final LmdbDataStore dataStore = record((LmdbDataStore)
                create(
                        searchRequestSource,
                        queryKey,
                        "0",
                        tableSettings,
                        resultStoreConfig,
                        dataStoreSettings,
                        "reload"));

        for (int i = 1; i <= 100; i++) {
            for (int j = 1; j <= 100; j++) {
                final Val streamId = ValLong.create(i);
                final Val eventId = ValLong.create(j);
                final Val eventTime = ValLong.create(System.currentTimeMillis());
                dataStore.accept(Val.of(streamId, eventId, eventTime));
            }
        }

        // Wait for all items to be added.
        CurrentDbState currentDbState = dataStore.sync();
        assertThat(currentDbState.getStreamId()).isEqualTo(100);
        assertThat(currentDbState.getEventId()).isEqualTo(100);

        // Make sure we only get 50 results.
        final ResultRequest tableResultRequest = ResultRequest.builder()
                .componentId("0")
                .addMappings(tableSettings)
                .requestedRange(new OffsetRange(0, 50))
                .build();
        final TableResultCreator tableComponentResultCreator = new TableResultCreator(
                formatterFactory,
                new ExpressionPredicateFactory());
        TableResult searchResult = (TableResult) tableComponentResultCreator.create(
                dataStore,
                tableResultRequest);
        assertThat(searchResult.getResultRange().getLength()).isEqualTo(50);
        assertThat(searchResult.getTotalResults().intValue()).isEqualTo(10000);

        // Close the db.
        dataStore.getCompletionState().signalComplete();
        dataStore.getCompletionState().awaitCompletion();
        dataStore.close();

        // Try and open the datastore again. Recorded after dataStore, so teardown clears it first
        // (newest first) - it holds the "reload" env dir open that dataStore's clear() deletes.
        final LmdbDataStore dataStore2 = record((LmdbDataStore)
                create(
                        searchRequestSource,
                        queryKey,
                        "0",
                        tableSettings,
                        resultStoreConfig,
                        dataStoreSettings,
                        "reload"));

        currentDbState = dataStore2.sync();
        assertThat(currentDbState.getStreamId()).isEqualTo(100);
        assertThat(currentDbState.getEventId()).isEqualTo(100);

        // Make sure we only get 50 results.
        searchResult = (TableResult) tableComponentResultCreator.create(
                dataStore2,
                tableResultRequest);
        assertThat(searchResult.getResultRange().getLength()).isEqualTo(50);
        assertThat(searchResult.getTotalResults().intValue()).isEqualTo(10000);

        // Load some more data.
        for (int i = 101; i <= 200; i++) {
            for (int j = 101; j <= 200; j++) {
                final Val streamId = ValLong.create(i);
                final Val eventId = ValLong.create(j);
                final Val eventTime = ValLong.create(System.currentTimeMillis());
                dataStore2.accept(Val.of(streamId, eventId, eventTime));
            }
        }

        // Wait for all items to be added.
        currentDbState = dataStore2.sync();
        assertThat(currentDbState.getStreamId()).isEqualTo(200);
        assertThat(currentDbState.getEventId()).isEqualTo(200);

        // Make sure we still only get 50 results.
        searchResult = (TableResult) tableComponentResultCreator.create(
                dataStore2,
                tableResultRequest);
        assertThat(searchResult.getResultRange().getLength()).isEqualTo(50);
        assertThat(searchResult.getTotalResults().intValue()).isEqualTo(20000);

        // dataStore2 is recorded, so teardown closes it before the @TempDir is deleted.
    }

    @Test
    void testSyncAfterClose() {
        final TableSettings tableSettings = TableSettings.builder()
                .addColumns(Column.builder()
                        .id("StreamId")
                        .name("StreamId")
                        .expression(ParamUtil.create("StreamId"))
                        .format(Format.NUMBER)
                        .build())
                .addColumns(Column.builder()
                        .id("EventId")
                        .name("EventId")
                        .expression(ParamUtil.create("EventId"))
                        .format(Format.NUMBER)
                        .build())
                .addColumns(Column.builder()
                        .id("EventTime")
                        .name("EventTime")
                        .expression(ParamUtil.create("EventTime"))
                        .format(Format.DATE_TIME)
                        .build())
                .build();
        final SearchRequestSource searchRequestSource = SearchRequestSource
                .builder()
                .sourceType(SourceType.TABLE_BUILDER_ANALYTIC)
                .build();
        final LmdbDataStore dataStore = record((LmdbDataStore)
                create(
                        searchRequestSource,
                        new QueryKey(UUID.randomUUID().toString()),
                        "0",
                        tableSettings,
                        createResultStoreConfig(),
                        DataStoreSettings.createAnalyticStoreSettings(),
                        "syncAfterClose"));

        dataStore.accept(Val.of(ValLong.create(1), ValLong.create(1), ValLong.create(System.currentTimeMillis())));
        assertThat(dataStore.sync().getStreamId())
                .isEqualTo(1);

        dataStore.close();

        // The transfer has stopped so nothing will process the sync, which must fail rather
        // than wait for ever. Run it on its own thread so a regression fails the test rather
        // than hanging it.
        final CompletableFuture<CurrentDbState> future = CompletableFuture.supplyAsync(dataStore::sync);
        assertThat(future)
                .failsWithin(Duration.ofSeconds(30))
                .withThrowableOfType(ExecutionException.class)
                .withCauseInstanceOf(IllegalStateException.class)
                .withMessageContaining("transfer has stopped");
    }

    @Test
    void basicTest() {
        super.basicTest();
    }

    @Test
    void nestedTest() {
        super.nestedTest();
    }

    @Test
    void countDistinctTest() {
        super.countDistinctTest();
    }

    @Test
    void countDistinctOfRowsMergedFromTwoNodes() throws InterruptedException {
        final TableSettings tableSettings = countDistinctTable();
        final DataStoreSettings payloadSettings = DataStoreSettings.createPayloadProducerSearchResultStoreSettings();
        final DataStore node1 = create(tableSettings, payloadSettings);
        final DataStore node2 = create(tableSettings, payloadSettings);
        final DataStore merged = createUnlimitedDataStore(tableSettings);

        // Half of the values of each node are also on the other.
        addCountDistinctRows(node1, 0, 400);
        addCountDistinctRows(node2, 200, 600);
        transferPayloads(node1, merged);
        transferPayloads(node2, merged);

        assertThat(countDistinctRows(merged, tableSettings)).containsExactlyInAnyOrder(
                List.of("a", "600", "600", "1600"),
                List.of("b", "1", "1", "800"));
    }

    // Enough values that the sketch becomes dense in the store.
    @Test
    void dcountOfManyValues() {
        final TableSettings tableSettings = TableSettings.builder()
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
                .build();
        final DataStore dataStore = createUnlimitedDataStore(tableSettings);
        for (int i = 0; i < 20_000; i++) {
            dataStore.accept(Val.of(ValString.create("a"), ValString.create("value" + i)));
        }
        final List<List<String>> rows = countDistinctRows(dataStore, tableSettings);
        assertThat(rows).hasSize(1);
        // Within 3 standard errors.
        assertThat(Long.parseLong(rows.getFirst().get(1))).isBetween(19_514L, 20_486L);
    }

    @Test
    void countDistinctOfARuleAfterReopening() throws InterruptedException {
        final TableSettings tableSettings = ruleTable(countDistinctTable());
        final QueryKey queryKey = new QueryKey("rule");
        final LmdbDataStore first = createRuleStore(queryKey, tableSettings);
        addRuleRows(first, 0, 100);
        first.sync();
        first.getCompletionState().signalComplete();
        first.getCompletionState().awaitCompletion();
        first.close();

        final LmdbDataStore second = createRuleStore(queryKey, tableSettings);
        addRuleRows(second, 50, 150);
        second.sync();
        assertThat(getRowValues(second, tableSettings).stream().map(row -> row.subList(1, row.size())))
                .containsExactlyInAnyOrder(
                        List.of("a", "150", "150", "400"),
                        List.of("b", "1", "1", "200"));
    }

    // lmdbjava refuses to close an env while a txn is open and leaves it open, so a later close must retry.
    @Test
    void closeIsRetriedAfterTheEnvRefusesToClose() {
        final TableSettings tableSettings = ruleTable(countDistinctTable());
        final LmdbDataStore store = createRuleStore(new QueryKey("closeRetry"), tableSettings);
        final LmdbEnv env = store.getEnvForTesting();

        try (final ReadTxn readTxn = env.readTxn()) {
            readTxn.get();
            assertThatThrownBy(store::close)
                    .isInstanceOf(EnvInUseException.class);
        }
        assertThat(env.isClosed()).isFalse();

        store.close();
        assertThat(env.isClosed()).isTrue();
    }

    // A row that can't be stored is reported, and the store still completes.
    @Test
    void fullStoreIsReported() throws InterruptedException {
        final SearchResultStoreConfig config = new SearchResultStoreConfig(
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                ResultStoreLmdbConfig.builder()
                        .localDir("search_results")
                        .maxStoreSize(ByteSize.ofMebibytes(1))
                        .build(),
                null,
                null,
                null);
        final DataStore dataStore = record(create(
                SearchRequestSource.createBasic(),
                new QueryKey("full"),
                "0",
                uniqueValuesTable("countUnique(${Value})"),
                config,
                DataStoreSettings.createBasicSearchResultStoreSettings(),
                "full"));
        for (int i = 0; i < 2_000; i++) {
            dataStore.accept(Val.of(ValString.create("a"), ValString.create(i + "x".repeat(900))));
        }
        dataStore.getCompletionState().signalComplete();
        dataStore.getCompletionState().awaitCompletion();

        assertThat(lastErrorConsumer.getErrorMessages().toString()).contains("max capacity");
    }

    @Test
    void newCountsTakeLessSpace() throws InterruptedException {
        final long values = addUniqueValues("countUnique(${Value})", 10, 2_000);
        final long hashes = addUniqueValues("countDistinct(${Value})", 10, 2_000);
        final long estimate = addUniqueValues("dcount(${Value})", 10, 2_000);
        assertThat(hashes).isLessThan(values);
        assertThat(estimate).isLessThan(values / 2);
    }

    // For measuring by hand, as the exact counts take a long time.
    @Disabled
    @ParameterizedTest
    @CsvSource({
            "countUnique(${Value}), 100, 1000",
            "countDistinct(${Value}), 100, 1000",
            "dcount(${Value}), 100, 1000",
            "countUnique(${Value}), 10, 10000",
            "countDistinct(${Value}), 10, 10000",
            "dcount(${Value}), 10, 10000",
            "'dcount(${Value}, 0)', 10, 10000",
            "'dcount(${Value}, 2)', 10, 10000",
            "countDistinct(${Value}), 1000, 10000",
            "dcount(${Value}), 1000, 10000"})
    void compareCountDistinct(final String expression,
                            final int groups,
                            final int valuesPerGroup) throws InterruptedException {
        final long start = System.nanoTime();
        final long size = addUniqueValues(expression, groups, valuesPerGroup);
        final double micros = (System.nanoTime() - start) / 1_000D;
        LOGGER.info("{} of {} groups of {} values: {} bytes per group, {} microseconds per event",
                expression,
                groups,
                valuesPerGroup,
                size / groups,
                String.format("%.1f", micros / groups / valuesPerGroup));
    }

    private static TableSettings uniqueValuesTable(final String expression) {
        return TableSettings.builder()
                .addColumns(Column.builder()
                        .id("Group")
                        .name("Group")
                        .expression(ParamUtil.create("Group"))
                        .format(Format.TEXT)
                        .group(0)
                        .build())
                .addColumns(Column.builder()
                        .id("Count")
                        .name("Count")
                        .expression(expression)
                        .format(Format.NUMBER)
                        .build())
                .build();
    }

    // Adds each unique value to each group once and gives the size of the store.
    private long addUniqueValues(final String expression,
                                 final int groups,
                                 final int valuesPerGroup) throws InterruptedException {
        final TableSettings tableSettings = uniqueValuesTable(expression);
        final DataStore dataStore = createUnlimitedDataStore(tableSettings);
        for (int value = 0; value < valuesPerGroup; value++) {
            for (int group = 0; group < groups; group++) {
                dataStore.accept(Val.of(
                        ValString.create("group" + group),
                        ValString.create("192.168." + group + "." + value)));
            }
        }
        dataStore.getCompletionState().signalComplete();
        dataStore.getCompletionState().awaitCompletion();
        assertThat(lastErrorConsumer.getErrorMessages()).isEmpty();
        return dataStore.getByteSize();
    }

    // The grouped table of a rule must be grouped by a time, which is put first.
    private TableSettings ruleTable(final TableSettings tableSettings) {
        final List<Column> columns = new ArrayList<>();
        columns.add(Column.builder()
                .id("EventTime")
                .name("EventTime")
                .expression(ParamUtil.create("EventTime"))
                .format(Format.DATE_TIME)
                .group(0)
                .build());
        columns.addAll(tableSettings.getColumns());
        return tableSettings.copy().columns(columns).build();
    }

    // As addCountDistinctRows() but with the time of each row.
    private void addRuleRows(final DataStore dataStore, final int from, final int to) {
        final Val time = ValDate.create(Instant.parse("2026-03-10T09:14:00Z").toEpochMilli());
        for (int i = from; i < to; i++) {
            dataStore.accept(Val.of(time, ValString.create("a"), ValString.create("value" + i)));
            dataStore.accept(Val.of(time, ValString.create("a"), ValString.create("value" + i)));
            dataStore.accept(Val.of(time, ValString.create("b"), ValString.create("same")));
        }
    }

    // Any earlier store of the rule must be closed first, as only one may have the directory open.
    private LmdbDataStore createRuleStore(final QueryKey queryKey, final TableSettings tableSettings) {
        return record((LmdbDataStore) create(
                SearchRequestSource.builder().sourceType(SourceType.TABLE_BUILDER_ANALYTIC).build(),
                queryKey,
                "0",
                tableSettings,
                createResultStoreConfig(),
                // Rows here have no stream or event id.
                DataStoreSettings.createAnalyticStoreSettings().copy().storeLatestEventReference(false).build(),
                "rule"));
    }

    @Test
    void countDistinctLimitTest() {
        super.countDistinctLimitTest();
    }

    // The rows of each node are under the limit, but not once they are merged. The estimate is right for so few.
    @Test
    void countDistinctLimitOfMergedPayloads() throws InterruptedException {
        expressionContext = ExpressionContext.builder().maxCountDistinctValues(500).build();
        final TableSettings tableSettings = countDistinctTable();
        final DataStoreSettings payloadSettings = DataStoreSettings.createPayloadProducerSearchResultStoreSettings();
        final DataStore node1 = create(tableSettings, payloadSettings);
        final DataStore node2 = create(tableSettings, payloadSettings);
        final DataStore merged = createUnlimitedDataStore(tableSettings);
        addCountDistinctRows(node1, 0, 400);
        addCountDistinctRows(node2, 200, 600);
        transferPayloads(node1, merged);
        transferPayloads(node2, merged);

        assertThat(countDistinctRows(merged, tableSettings)).containsExactlyInAnyOrder(
                List.of("a", "600", "600", "1600"),
                List.of("b", "1", "1", "800"));
        assertThat(lastErrorConsumer.getErrorMessages()).isEmpty();
    }

    // A rule's store keeps working if the limit is changed.
    @Test
    void countDistinctLimitOfARuleAfterReopening() throws InterruptedException {
        final TableSettings tableSettings = ruleTable(countDistinctTable());
        final QueryKey queryKey = new QueryKey("rule");
        final LmdbDataStore first = createRuleStore(queryKey, tableSettings);
        addRuleRows(first, 0, 100);
        first.sync();
        first.getCompletionState().signalComplete();
        first.getCompletionState().awaitCompletion();
        first.close();

        expressionContext = ExpressionContext.builder().maxCountDistinctValues(50).build();
        final LmdbDataStore second = createRuleStore(queryKey, tableSettings);
        addRuleRows(second, 90, 150);
        second.sync();
        assertThat(getRowValues(second, tableSettings).stream().map(row -> row.subList(1, row.size())))
                .containsExactlyInAnyOrder(
                        List.of("a", "150", "150", "320"),
                        List.of("b", "1", "1", "160"));
    }

    @Test
    void noValuesTest() {
        super.noValuesTest();
    }

    @Test
    void sortedTextTest() {
        super.sortedTextTest();
    }

    @Test
    void sortedNumberTest() {
        super.sortedNumberTest();
    }

    @Test
    void sortedCountedTextTest1() {
        super.sortedCountedTextTest1();
    }

    @Test
    void sortedCountedTextTest2() {
        super.sortedCountedTextTest2();
    }

    @Test
    void sortedCountedTextTest3() {
        super.sortedCountedTextTest3();
    }

    @Test
    void firstLastSelectorTest() {
        super.firstLastSelectorTest();
    }


    // --------------------------------------------------------------------------------


    /// An item of fixed values, compared by identity.
    private static final class TestItem implements Item {

        private final Val[] values;

        private TestItem(final Val... values) {
            this.values = values;
        }

        @Override
        public Key getKey() {
            return null;
        }

        @Override
        public Val getValue(final int index) {
            return values[index];
        }

        @Override
        public int size() {
            return values.length;
        }

        @Override
        public Val[] toArray() {
            return values;
        }

        @Override
        public String toString() {
            return Arrays.toString(values);
        }
    }
}
