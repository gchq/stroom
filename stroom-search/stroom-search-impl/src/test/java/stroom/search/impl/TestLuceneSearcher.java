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

package stroom.search.impl;

import stroom.docref.DocRef;
import stroom.index.impl.IndexShardDao;
import stroom.index.impl.IndexShardSearchConfig;
import stroom.index.impl.IndexStore;
import stroom.index.impl.LuceneProvider;
import stroom.index.impl.LuceneProviderFactory;
import stroom.index.impl.LuceneShardSearcher;
import stroom.index.shared.IndexShard;
import stroom.index.shared.LuceneIndexDoc;
import stroom.index.shared.LuceneIndexField;
import stroom.index.shared.LuceneVersion;
import stroom.index.shared.LuceneVersionUtil;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.Query;
import stroom.query.api.QueryKey;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.IndexField;
import stroom.query.api.datasource.QueryField;
import stroom.query.common.v2.ErrorConsumerImpl;
import stroom.query.common.v2.MockIndexFieldCache;
import stroom.query.language.functions.FieldIndex;
import stroom.search.extraction.StoredDataQueue;
import stroom.task.api.ExecutorProvider;
import stroom.task.api.SimpleTaskContext;
import stroom.task.api.SimpleTaskContextFactory;
import stroom.task.api.TaskContext;
import stroom.task.api.TaskTerminatedException;
import stroom.util.shared.ErrorMessage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TestLuceneSearcher {

    private static final IndexField GROUPS = LuceneIndexField.builder()
            .fldName("Groups")
            .fldType(FieldType.TEXT)
            .stored(true)
            .build();

    // The field cache can be older than the query's types, which its expressions were checked against.
    @Test
    void aStoredFieldHasManyValuesAsTheQuerysTypesSay() {
        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.setFieldTypes(List.of(QueryField.createText("Groups").copy().manyValues(true).build()));

        final IndexField marked = LuceneSearcher.withManyValuesOf(fieldIndex, GROUPS);
        assertThat(marked.isManyValues()).isTrue();
        assertThat(marked.getFldName()).isEqualTo("Groups");
        assertThat(marked.isStored()).isTrue();

        final FieldIndex unmarking = new FieldIndex();
        unmarking.setFieldTypes(List.of(QueryField.createText("Groups")));
        assertThat(LuceneSearcher.withManyValuesOf(unmarking, marked).isManyValues()).isFalse();
    }

    @Test
    void aStoredFieldIsKeptWhereTheyAgreeOrTheQueryHasNoType() {
        assertThat(LuceneSearcher.withManyValuesOf(new FieldIndex(), GROUPS)).isSameAs(GROUPS);

        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.setFieldTypes(List.of(QueryField.createText("Groups")));
        assertThat(LuceneSearcher.withManyValuesOf(fieldIndex, GROUPS)).isSameAs(GROUPS);
    }

    private static final DocRef INDEX_DOC_REF = new DocRef(LuceneIndexDoc.TYPE, "index", "index");
    private static final String FIELD = "id";
    private static final List<Long> SHARDS = List.of(1L, 2L, 3L);

    private ExecutorService executorService;

    @BeforeEach
    void beforeEach() {
        executorService = Executors.newCachedThreadPool();
    }

    @AfterEach
    void afterEach() {
        executorService.shutdownNow();
    }

    @Test
    void testQueryBuildErrorIsReportedOnce() throws Exception {
        final LuceneProvider luceneProvider = Mockito.mock(LuceneProvider.class);
        when(luceneProvider.createLuceneShardSearcher(any(), any(), any(), any(), any()))
                .thenThrow(new SearchException("Failed to build query"));

        final ErrorConsumerImpl errorConsumer = new ErrorConsumerImpl();
        final StoredDataQueue storedDataQueue = Mockito.mock(StoredDataQueue.class);

        search(luceneProvider, mockIndexShardDao(), SHARDS, storedDataQueue, errorConsumer);

        assertThat(errorConsumer.getErrorMessages())
                .extracting(ErrorMessage::getMessage)
                .singleElement()
                .asString()
                .contains("Failed to build query");
        // Built once, not once for each shard.
        verify(luceneProvider, times(1))
                .createLuceneShardSearcher(any(), any(), any(), any(), any());
        verify(storedDataQueue).complete();
    }

    @Test
    void testShardSearchErrorIsReportedAndOtherShardsSearched() throws Exception {
        final LuceneShardSearcher luceneShardSearcher = Mockito.mock(LuceneShardSearcher.class);
        Mockito.doThrow(new RuntimeException("Shard search failed"))
                .when(luceneShardSearcher)
                .searchShard(any(), Mockito.argThat((final IndexShard shard) -> shard.getId() == 1L),
                        any(), any(), any(), Mockito.anyInt(), Mockito.anyInt(), any(), any());

        final LuceneProvider luceneProvider = Mockito.mock(LuceneProvider.class);
        when(luceneProvider.createLuceneShardSearcher(any(), any(), any(), any(), any()))
                .thenReturn(luceneShardSearcher);

        final ErrorConsumerImpl errorConsumer = new ErrorConsumerImpl();
        final StoredDataQueue storedDataQueue = Mockito.mock(StoredDataQueue.class);

        search(luceneProvider, mockIndexShardDao(), SHARDS, storedDataQueue, errorConsumer);

        assertThat(errorConsumer.getErrorMessages())
                .extracting(ErrorMessage::getMessage)
                .singleElement()
                .asString()
                .contains("Shard search failed");
        // Every shard is still searched.
        verify(luceneShardSearcher, times(SHARDS.size()))
                .searchShard(any(), any(), any(), any(), any(), Mockito.anyInt(), Mockito.anyInt(), any(), any());
        verify(storedDataQueue).complete();
    }

    @Test
    void testInterruptedShardSearchStops() throws Exception {
        // An interrupt wrapped in another exception, e.g. by the database code.
        final IndexShardDao indexShardDao = Mockito.mock(IndexShardDao.class);
        when(indexShardDao.fetch(anyLong())).thenAnswer((final InvocationOnMock invocation) -> {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Interrupted");
        });
        final List<Long> shards = LongStream.rangeClosed(1, 50).boxed().toList();

        final ErrorConsumerImpl errorConsumer = new ErrorConsumerImpl();
        final StoredDataQueue storedDataQueue = Mockito.mock(StoredDataQueue.class);

        search(Mockito.mock(LuceneProvider.class), indexShardDao, shards, storedDataQueue, errorConsumer);

        // Each search thread stops after its first error rather than trying every shard.
        final int threadCount = new IndexShardSearchConfig().getMaxThreadsPerTask();
        verify(indexShardDao, times(threadCount))
                .fetch(anyLong());
        verify(storedDataQueue).complete();
    }

    @Test
    void testShardSearchThatReturnsInterruptedStops() throws Exception {
        // A shard search may catch the interruption itself and return with the flag set.
        final LuceneShardSearcher luceneShardSearcher = Mockito.mock(LuceneShardSearcher.class);
        final Answer<Void> interrupt = (final InvocationOnMock invocation) -> {
            Thread.currentThread().interrupt();
            return null;
        };
        Mockito.doAnswer(interrupt)
                .when(luceneShardSearcher)
                .searchShard(any(), any(), any(), any(), any(), Mockito.anyInt(), Mockito.anyInt(), any(), any());

        final LuceneProvider luceneProvider = Mockito.mock(LuceneProvider.class);
        when(luceneProvider.createLuceneShardSearcher(any(), any(), any(), any(), any()))
                .thenReturn(luceneShardSearcher);
        final IndexShardDao indexShardDao = mockIndexShardDao();
        final List<Long> shards = LongStream.rangeClosed(1, 50).boxed().toList();
        final StoredDataQueue storedDataQueue = Mockito.mock(StoredDataQueue.class);
        final ErrorConsumerImpl errorConsumer = new ErrorConsumerImpl();

        search(luceneProvider, indexShardDao, shards, storedDataQueue, errorConsumer);

        // Each search thread stops after its first shard rather than opening every shard.
        final int threadCount = new IndexShardSearchConfig().getMaxThreadsPerTask();
        verify(indexShardDao, times(threadCount))
                .fetch(anyLong());
        verify(storedDataQueue).complete();
        // The results are not complete, so the user is told.
        assertThat(errorConsumer.getErrorMessages())
                .extracting(ErrorMessage::getMessage)
                .singleElement()
                .asString()
                .contains("some shards were not searched");
    }

    @Test
    void testQueryBuildThatIsInterruptedWarnsThatShardsWereNotSearched() throws Exception {
        // The query builder turns an interruption while embedding into a stop, but the search was
        // not stopped, so the results are not complete.
        final LuceneProvider luceneProvider = Mockito.mock(LuceneProvider.class);
        when(luceneProvider.createLuceneShardSearcher(any(), any(), any(), any(), any()))
                .thenThrow(new TaskTerminatedException());

        final ErrorConsumerImpl errorConsumer = new ErrorConsumerImpl();
        final StoredDataQueue storedDataQueue = Mockito.mock(StoredDataQueue.class);

        // The worker ends as for a stop.
        assertThatThrownBy(() -> search(luceneProvider, mockIndexShardDao(), SHARDS, storedDataQueue, errorConsumer))
                .hasCauseInstanceOf(TaskTerminatedException.class);

        verify(storedDataQueue).complete();
        assertThat(errorConsumer.getErrorMessages())
                .extracting(ErrorMessage::getMessage)
                .singleElement()
                .isEqualTo(LuceneSearcher.INTERRUPTED_MESSAGE);
        // The other threads take the stop from the one build rather than build again.
        verify(luceneProvider, times(1))
                .createLuceneShardSearcher(any(), any(), any(), any(), any());
    }

    @Test
    void testQueryIsBuiltOnceForEveryShardAndThread() throws Exception {
        final LuceneShardSearcher luceneShardSearcher = Mockito.mock(LuceneShardSearcher.class);
        final LuceneProvider luceneProvider = Mockito.mock(LuceneProvider.class);
        when(luceneProvider.createLuceneShardSearcher(any(), any(), any(), any(), any()))
                .thenReturn(luceneShardSearcher);
        final List<Long> shards = LongStream.rangeClosed(1, 50).boxed().toList();

        search(luceneProvider, mockIndexShardDao(), shards, Mockito.mock(StoredDataQueue.class),
                new ErrorConsumerImpl());

        verify(luceneProvider, times(1))
                .createLuceneShardSearcher(any(), any(), any(), any(), any());
        verify(luceneShardSearcher, times(shards.size()))
                .searchShard(any(), any(), any(), any(), any(), Mockito.anyInt(), Mockito.anyInt(), any(), any());
    }

    @Test
    void testWaitForAnotherThreadsBuildEndsWhenTheSearchIsStopped() throws Exception {
        // The first thread's build waits, as for a slow embedding model, until the test lets it finish.
        final CountDownLatch buildStarted = new CountDownLatch(1);
        final CountDownLatch finishBuild = new CountDownLatch(1);
        final LuceneProvider luceneProvider = Mockito.mock(LuceneProvider.class);
        when(luceneProvider.createLuceneShardSearcher(any(), any(), any(), any(), any()))
                .thenAnswer((final InvocationOnMock invocation) -> {
                    buildStarted.countDown();
                    finishBuild.await();
                    return Mockito.mock(LuceneShardSearcher.class);
                });
        final LuceneSearcher luceneSearcher = newLuceneSearcher(luceneProvider, mockIndexShardDao());
        final NodeSearchTask task = mockTask(SHARDS);
        final LuceneVersion version = LuceneVersionUtil.getLuceneVersion(LuceneVersionUtil.getCurrentVersion());

        final Future<Optional<LuceneShardSearcher>> builder = executorService.submit(() ->
                luceneSearcher.getShardSearcher(version, task, ExpressionOperator.builder().build(),
                        new SimpleTaskContext(), new ErrorConsumerImpl()));
        try {
            assertThat(buildStarted.await(10, TimeUnit.SECONDS))
                    .isTrue();

            final TaskContext stoppedContext = Mockito.mock(TaskContext.class);
            when(stoppedContext.isTerminated()).thenReturn(true);
            assertThatThrownBy(() -> luceneSearcher.getShardSearcher(version, task,
                    ExpressionOperator.builder().build(), stoppedContext, new ErrorConsumerImpl()))
                    .isInstanceOf(TaskTerminatedException.class);
        } finally {
            finishBuild.countDown();
        }
        assertThat(builder.get(10, TimeUnit.SECONDS))
                .isPresent();
    }

    private IndexShardDao mockIndexShardDao() {
        final IndexShardDao indexShardDao = Mockito.mock(IndexShardDao.class);
        when(indexShardDao.fetch(anyLong())).thenAnswer((final InvocationOnMock invocation) ->
                Optional.of(IndexShard.builder()
                        .id(invocation.getArgument(0))
                        .indexVersion(LuceneVersionUtil.getCurrentVersion())
                        .build()));
        return indexShardDao;
    }

    private void search(final LuceneProvider luceneProvider,
                        final IndexShardDao indexShardDao,
                        final List<Long> shards,
                        final StoredDataQueue storedDataQueue,
                        final ErrorConsumerImpl errorConsumer) throws Exception {
        final LuceneSearcher luceneSearcher = newLuceneSearcher(luceneProvider, indexShardDao);
        final NodeSearchTask task = mockTask(shards);

        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.create(FIELD);

        luceneSearcher.search(
                        task,
                        ExpressionOperator.builder().build(),
                        fieldIndex,
                        new SimpleTaskContext(),
                        new LongAdder(),
                        storedDataQueue,
                        errorConsumer)
                .get(10, TimeUnit.SECONDS);
    }

    private LuceneSearcher newLuceneSearcher(final LuceneProvider luceneProvider,
                                             final IndexShardDao indexShardDao) {
        final IndexStore indexStore = Mockito.mock(IndexStore.class);
        when(indexStore.readDocument(INDEX_DOC_REF)).thenReturn(Mockito.mock(LuceneIndexDoc.class));

        final ExecutorProvider executorProvider = Mockito.mock(ExecutorProvider.class);
        when(executorProvider.get(any())).thenReturn(executorService);

        final LuceneProviderFactory luceneProviderFactory = Mockito.mock(LuceneProviderFactory.class);
        when(luceneProviderFactory.get(any())).thenReturn(luceneProvider);

        final MockIndexFieldCache indexFieldCache = new MockIndexFieldCache();
        indexFieldCache.put(FIELD, LuceneIndexField.builder()
                .fldName(FIELD)
                .stored(true)
                .build());

        return new LuceneSearcher(
                indexStore,
                executorProvider,
                new IndexShardSearchConfig(),
                indexShardDao,
                luceneProviderFactory,
                indexFieldCache,
                new SimpleTaskContextFactory());
    }

    private NodeSearchTask mockTask(final List<Long> shards) {
        final NodeSearchTask task = Mockito.mock(NodeSearchTask.class);
        when(task.getQuery()).thenReturn(Query.builder().dataSource(INDEX_DOC_REF).build());
        when(task.getKey()).thenReturn(new QueryKey("test"));
        when(task.getDateTimeSettings()).thenReturn(DateTimeSettings.builder().build());
        when(task.getShards()).thenReturn(shards);
        return task;
    }
}
