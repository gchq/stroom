/*
 * Copyright 2016 Crown Copyright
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

package stroom.index;

import stroom.docref.DocRef;
import stroom.entity.shared.ExpressionCriteria;
import stroom.index.impl.IndexDocument;
import stroom.index.impl.IndexRunTracker;
import stroom.index.impl.IndexRunTrackerFactory;
import stroom.index.impl.IndexShardCreator;
import stroom.index.impl.IndexShardDao;
import stroom.index.impl.IndexShardManager;
import stroom.index.impl.IndexShardManager.IndexShardAction;
import stroom.index.impl.IndexShardWriter;
import stroom.index.impl.IndexShardWriterCache;
import stroom.index.impl.IndexStore;
import stroom.index.impl.IndexVolumeDao;
import stroom.index.impl.Indexer;
import stroom.index.impl.ShardBusyException;
import stroom.index.shared.FindIndexShardCriteria;
import stroom.index.shared.IndexException;
import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexShard.IndexShardStatus;
import stroom.index.shared.IndexShardKey;
import stroom.index.shared.IndexVolume;
import stroom.index.shared.LuceneIndexDoc;
import stroom.index.shared.LuceneIndexField;
import stroom.node.api.NodeInfo;
import stroom.query.api.datasource.AnalyzerType;
import stroom.query.api.datasource.FieldType;
import stroom.query.language.functions.ValInteger;
import stroom.query.language.functions.ValString;
import stroom.search.extraction.FieldValue;
import stroom.test.AbstractCoreIntegrationTest;
import stroom.test.CommonTestControl;
import stroom.test.CommonTestScenarioCreator;
import stroom.test.common.PerformanceTest;
import stroom.util.concurrent.ThreadUtil;
import stroom.util.io.FileUtil;
import stroom.util.shared.ResultPage;
import stroom.util.shared.Selection;

import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestIndexShardWriterImpl extends AbstractCoreIntegrationTest {

    @Inject
    private CommonTestScenarioCreator commonTestScenarioCreator;
    @Inject
    private IndexShardDao indexShardDao;
    @Inject
    private IndexShardCreator indexShardCreator;
    @Inject
    private IndexShardManager indexShardManager;
    @Inject
    private IndexShardWriterCache indexShardWriterCache;
    @Inject
    private Indexer indexer;
    @Inject
    private CommonTestControl commonTestControl;
    @Inject
    private IndexStore indexStore;
    @Inject
    private IndexVolumeDao indexVolumeDao;
    @Inject
    private NodeInfo nodeInfo;
    @Inject
    private IndexRunTrackerFactory indexRunTrackerFactory;

    @BeforeEach
    void onBefore() {
        indexShardWriterCache.closeAll();
    }

    @Test
    void testSingle() throws InterruptedException {
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isZero();

        // Do some work.
        final IndexDocument document = new IndexDocument();
        document.add(new FieldValue(LuceneIndexField.createField("test"), ValString.create("test")));

        // Create an index
        final DocRef indexRef1 = commonTestScenarioCreator.createIndex("TEST_2010a");
        final LuceneIndexDoc index1 = indexStore.readDocument(indexRef1);
        final IndexShardKey indexShardKey1 = IndexShardKey.createKey(index1);
        final IndexShard indexShard = indexShardCreator.createIndexShard(indexShardKey1, nodeInfo.getThisNodeName());

        // Create a writer in the pool
        final IndexShardWriter writer1 = openOnceClosed(indexShard.getId());

        // Assert that there is 1 writer in the pool.
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(1);

        final FindIndexShardCriteria criteria = FindIndexShardCriteria.matchAll();
        checkDocCount(0, writer1);
        checkDocCount(0, writer1.getIndexShardId());
        writer1.addDocument(document);
        checkDocCount(1, writer1);
        checkDocCount(0, writer1.getIndexShardId());
        indexShardManager.performAction(criteria, IndexShardAction.FLUSH);
        checkDocCount(1, writer1);
        checkDocCount(1, writer1.getIndexShardId());

        // Close writer1 by removing the writer from the cache.
        indexShardWriterCache.closeIfCurrent(writer1);
        // Close indexes again.
        indexShardWriterCache.closeAll();
        // Make sure that writer1 was closed.
        assertThat(compareStatus(IndexShardStatus.OPEN, writer1.getIndexShardId())).isFalse();

        // Make sure that adding to writer1 reopens the index.
        indexer.addDocument(indexShardKey1, document);
        assertThat(compareStatus(IndexShardStatus.OPEN, writer1.getIndexShardId())).isTrue();

        // Close indexes again.
        indexShardWriterCache.closeAll();

        // Make sure that writer1 was closed.
        assertThat(compareStatus(IndexShardStatus.OPEN, writer1.getIndexShardId())).isFalse();
    }

    @Test
    void testUntrackedRun_documentsCommittedThroughTheWriterAsItEnds() {
        final IndexDocument document = new IndexDocument();
        document.add(new FieldValue(LuceneIndexField.createField("test"), ValString.create("test")));
        final DocRef indexRef = commonTestScenarioCreator.createIndex("TEST_UNTRACKED");
        final IndexShardKey indexShardKey = IndexShardKey.createKey(indexStore.readDocument(indexRef));
        // E.g. a step through an indexing pipeline, which has no processor task to put back.
        final IndexRunTracker tracker = indexRunTrackerFactory.createUntracked();
        for (int i = 0; i < 3; i++) {
            indexer.addDocument(indexShardKey, document, tracker);
        }
        final List<IndexShard> shards = indexShardDao.find(FindIndexShardCriteria.matchAll()).getValues();
        assertThat(shards).isNotEmpty();
        // Held by the open writer, not yet committed.
        assertThat(committedDocuments(shards)).isZero();

        tracker.end();

        // Committed in the background, with the writer left open for the run's next documents.
        final long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (committedDocuments(shards) < 3) {
            assertThat(System.nanoTime()).as("Not committed within 60s").isLessThan(deadline);
            ThreadUtil.sleep(10);
        }
        assertThat(committedDocuments(shards)).isEqualTo(3);
        // Recorded by a commit of the writer.
        assertThat(shards).allSatisfy(shard -> assertThat(
                indexShardDao.fetch(shard.getId()).orElseThrow().getCommitMs()).isNotNull());
        assertThat(shards).allSatisfy(shard -> assertThat(compareStatus(IndexShardStatus.OPEN, shard.getId()))
                .isTrue());
    }

    @Test
    void testSimple() throws InterruptedException {
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isZero();

        // Do some work.
        final IndexDocument document = new IndexDocument();
        document.add(new FieldValue(LuceneIndexField.createField("test"), ValString.create("test")));

        final DocRef indexRef1 = commonTestScenarioCreator.createIndex("TEST_2010");
        final LuceneIndexDoc index1 = indexStore.readDocument(indexRef1);
        final IndexShardKey indexShardKey1 = IndexShardKey.createKey(index1);
        final IndexShard indexShard1 = indexShardCreator.createIndexShard(indexShardKey1, nodeInfo.getThisNodeName());

        final DocRef indexRef2 = commonTestScenarioCreator.createIndex("TEST_2011");
        final LuceneIndexDoc index2 = indexStore.readDocument(indexRef2);
        final IndexShardKey indexShardKey2 = IndexShardKey.createKey(index2);
        final IndexShard indexShard2 = indexShardCreator.createIndexShard(indexShardKey2, nodeInfo.getThisNodeName());

        // Create 2 writers in the pool.
        final IndexShardWriter writer1 = openOnceClosed(indexShard1.getId());
        final IndexShardWriter writer2 = openOnceClosed(indexShard2.getId());

        // Assert that there are 2 writers in the pool.
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(2);

        final FindIndexShardCriteria criteria = FindIndexShardCriteria.matchAll();

        checkDocCount(0, writer1);
        checkDocCount(0, writer1.getIndexShardId());
        writer1.addDocument(document);
        checkDocCount(1, writer1);
        checkDocCount(0, writer1.getIndexShardId());
        indexShardManager.performAction(criteria, IndexShardAction.FLUSH);
        checkDocCount(1, writer1);
        checkDocCount(1, writer1.getIndexShardId());

        writer1.addDocument(document);
        checkDocCount(2, writer1);
        checkDocCount(1, writer1.getIndexShardId());
        indexShardManager.performAction(criteria, IndexShardAction.FLUSH);
        checkDocCount(2, writer1);
        checkDocCount(2, writer1.getIndexShardId());

        checkDocCount(0, writer2);
        checkDocCount(0, writer2.getIndexShardId());
        writer2.addDocument(document);
        checkDocCount(1, writer2);
        checkDocCount(0, writer2.getIndexShardId());
        indexShardManager.performAction(criteria, IndexShardAction.FLUSH);
        checkDocCount(1, writer2);
        checkDocCount(1, writer2.getIndexShardId());

        // Close writer1 by removing the writer from the cache.
        indexShardWriterCache.closeIfCurrent(writer1);
        // Close indexes again.
        indexShardWriterCache.closeAll();
        // Make sure that writer1 was closed.
        assertThat(compareStatus(IndexShardStatus.OPEN, writer1.getIndexShardId())).isFalse();

        // Make sure that adding to writer1 reopens the index.
        indexer.addDocument(indexShardKey1, document);
        assertThat(compareStatus(IndexShardStatus.OPEN, writer1.getIndexShardId())).isTrue();

        // Close indexes again.
        indexShardWriterCache.closeAll();

        // Make sure that writer1 was closed.
        assertThat(compareStatus(IndexShardStatus.OPEN, writer1.getIndexShardId())).isFalse();
        // Make sure that writer2 was closed.
        assertThat(compareStatus(IndexShardStatus.OPEN, writer2.getIndexShardId())).isFalse();
    }

    @Test
    void testSimpleRoll() throws InterruptedException {
        // Do some work.
        final IndexDocument document = new IndexDocument();
        document.add(new FieldValue(LuceneIndexField.createField("test"), ValString.create("test")));

        final DocRef indexRef1 = commonTestScenarioCreator.createIndex("TEST_2010",
                commonTestScenarioCreator.createIndexFields(),
                10);
        final LuceneIndexDoc index1 = indexStore.readDocument(indexRef1);
        final IndexShardKey indexShardKey1 = IndexShardKey.createKey(index1);

        for (int i = 0; i < 10; i++) {
            indexer.addDocument(indexShardKey1, document);
        }

        final ResultPage<IndexShard> indexShardResultPage = indexShardDao.find(FindIndexShardCriteria.matchAll());
        assertThat(indexShardResultPage.size()).isOne();
        final IndexShard indexShard1 = indexShardResultPage.getFirst();
        final IndexShardWriter writer1 = openOnceClosed(indexShard1.getId());

        // Make sure the writer is full.
        assertThatThrownBy(() -> writer1.addDocument(document)).isInstanceOf(IndexException.class);

        // Make sure the writer is still open.
        assertThat(compareStatus(IndexShardStatus.OPEN, writer1.getIndexShardId())).isTrue();

        // Now push the writer over the edge so we get a new writer.
        indexer.addDocument(indexShardKey1, document);

        // Get the new writer, once the full one has closed in the background.
        final IndexShardWriter writer2 = openOnceClosed(indexShard1.getId());

        // Make sure the writers are not the same.
        assertThat(writer2).isNotEqualTo(writer1);

        for (int i = 1; i < 10; i++) {
            assertThat(indexShardWriterCache.withWriter(indexShard1.getId(), Function.identity())).isEqualTo(writer2);
            indexer.addDocument(indexShardKey1, document);
        }

        // Make sure the writer is full.
        assertThatThrownBy(() -> writer2.addDocument(document)).isInstanceOf(IndexException.class);
    }

    // A shard is busy while its writer is opened, as the first use asks for the open, and until the close of
    // its last writer has been recorded.
    private IndexShardWriter openOnceClosed(final long indexShardId) throws InterruptedException {
        final long giveUpAtMs = System.currentTimeMillis() + 10_000;
        while (true) {
            try {
                return indexShardWriterCache.withWriter(indexShardId, Function.identity());
            } catch (final ShardBusyException e) {
                if (System.currentTimeMillis() > giveUpAtMs) {
                    throw e;
                }
                Thread.sleep(50);
            }
        }
    }

    @Test
    void testFileSystemError() throws IOException {
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isZero();

        // Make index volume paths that we cannot write to.
        final Path tempDir = Files.createTempDirectory("stroom");
        Files.setPosixFilePermissions(tempDir, Set.of(PosixFilePermission.OWNER_READ));
        final ResultPage<IndexVolume> resultPage = indexVolumeDao.find(new ExpressionCriteria());
        resultPage.forEach(indexVolume -> {
            indexVolumeDao.update(indexVolume.copy().path(tempDir + indexVolume.getPath()).build());
        });

        // Do some work.
        final IndexDocument document = new IndexDocument();
        document.add(new FieldValue(LuceneIndexField.createField("test"), ValString.create("test")));

        final DocRef indexRef1 = commonTestScenarioCreator.createIndex("TEST_2010",
                commonTestScenarioCreator.createIndexFields(),
                10);
        final LuceneIndexDoc index1 = indexStore.readDocument(indexRef1);
        final IndexShardKey indexShardKey1 = IndexShardKey.createKey(index1);

        // Found as each shard opens, as making a shard touches no file. An empty shard whose volume fails leaves,
        // so another is made, up to the cap, and then the document fails, without waiting as nothing could
        // take it.
        for (int i = 0; i < 3; i++) {
            final long startNanos = System.nanoTime();
            assertThatThrownBy(() -> indexer.addDocument(indexShardKey1, document))
                    .isInstanceOf(RuntimeException.class)
                    .hasMessageContaining("Volume path not found");
            assertThat(Duration.ofNanos(System.nanoTime() - startNanos)).isLessThan(Duration.ofSeconds(10));
        }
        // The shards made are kept, for when the volume is back, and no more than the cap, twice
        // shardsPerPartition, are made for the documents that fail.
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size())
                .isEqualTo(index1.getShardsPerPartition() * 2);
    }

    @Test
    void testChangeFieldType() {
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isZero();

        final DocRef indexRef1 = commonTestScenarioCreator.createIndex("TEST_2010",
                commonTestScenarioCreator.createIndexFields(),
                10);
        final LuceneIndexDoc index1 = indexStore.readDocument(indexRef1);
        final IndexShardKey indexShardKey1 = IndexShardKey.createKey(index1);

        final Selection<IndexShardStatus> statusSelection = Selection.selectNone();
        statusSelection.addAll(Set.of(IndexShardStatus.CLOSED, IndexShardStatus.OPEN));
        final FindIndexShardCriteria criteria = FindIndexShardCriteria
                .builder()
                .indexShardStatusSet(statusSelection)
                .build();

        final IndexDocument document1 = new IndexDocument();
        document1.add(new FieldValue(LuceneIndexField
                .builder()
                .fldName("SourcePort")
                .fldType(FieldType.TEXT)
                .analyzerType(AnalyzerType.ALPHA_NUMERIC)
                .termPositions(false)
                .indexed(true)
                .stored(false)
                .build(), ValString.create("12345")));
        indexer.addDocument(indexShardKey1, document1);
        indexer.addDocument(indexShardKey1, document1);
        assertThat(indexShardDao.find(criteria).size()).isOne();

        final IndexDocument document2 = new IndexDocument();
        document2.add(new FieldValue(LuceneIndexField
                .builder()
                .fldName("SourcePort")
                .fldType(FieldType.INTEGER)
                .analyzerType(AnalyzerType.KEYWORD)
                .termPositions(false)
                .indexed(true)
                .stored(false)
                .build(), ValInteger.create(12345)));
        indexer.addDocument(indexShardKey1, document2);
        indexer.addDocument(indexShardKey1, document2);
        assertThat(indexShardDao.find(criteria).size()).isEqualTo(2);

        final IndexDocument document3 = new IndexDocument();
        document3.add(new FieldValue(LuceneIndexField
                .builder()
                .fldName("SourcePort")
                .fldType(FieldType.TEXT)
                .analyzerType(AnalyzerType.KEYWORD)
                .termPositions(true)
                .indexed(true)
                .stored(false)
                .build(), ValString.create("12345")));
        indexer.addDocument(indexShardKey1, document3);
        indexer.addDocument(indexShardKey1, document3);
        assertThat(indexShardDao.find(criteria).size()).isEqualTo(3);
    }

    @PerformanceTest
    @Disabled
    @Test
    void testPerformance() {
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isZero();

        final DocRef indexRef1 = commonTestScenarioCreator.createIndex("TEST_2010",
                commonTestScenarioCreator.createIndexFields(),
                1000000);
        final LuceneIndexDoc index1 = indexStore.readDocument(indexRef1);
        final IndexShardKey indexShardKey1 = IndexShardKey.createKey(index1);

        final IndexDocument document1 = new IndexDocument();
        document1.add(new FieldValue(LuceneIndexField
                .builder()
                .fldName("SourcePort")
                .fldType(FieldType.TEXT)
                .analyzerType(AnalyzerType.ALPHA_NUMERIC)
                .termPositions(false)
                .indexed(true)
                .stored(false)
                .build(), ValString.create("12345")));
        for (int i = 0; i < 1000000; i++) {
            indexer.addDocument(indexShardKey1, document1);
        }
    }

    @Test
    void testDelete() {
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isZero();

        final DocRef indexRef1 = commonTestScenarioCreator.createIndex("TEST_2010",
                commonTestScenarioCreator.createIndexFields(),
                1000000);
        final LuceneIndexDoc index1 = indexStore.readDocument(indexRef1);
        final IndexShardKey indexShardKey1 = IndexShardKey.createKey(index1);

        final IndexDocument document1 = new IndexDocument();
        document1.add(new FieldValue(LuceneIndexField
                .builder()
                .fldName("SourcePort")
                .fldType(FieldType.TEXT)
                .analyzerType(AnalyzerType.ALPHA_NUMERIC)
                .termPositions(false)
                .indexed(true)
                .stored(false)
                .build(), ValString.create("12345")));

        final Selection<IndexShardStatus> deleted = Selection.selectNone();
        deleted.add(IndexShardStatus.DELETED);
        final FindIndexShardCriteria findDeleted = FindIndexShardCriteria.builder()
                .indexShardStatusSet(deleted).build();

        for (int j = 0; j < 10; j++) {
            // Delete every shard.
            indexShardManager.performAction(FindIndexShardCriteria.matchAll(), IndexShardAction.DELETE);
            assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(j);
            assertThat(indexShardDao.find(findDeleted).size()).isEqualTo(j);

            // Now add more data.
            for (int i = 0; i < 10; i++) {
                indexer.addDocument(indexShardKey1, document1);
            }
            assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(j + 1);
            assertThat(indexShardDao.find(findDeleted).size()).isEqualTo(j);
        }
    }

    @Test
    void testCorruption() {
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isZero();

        final DocRef indexRef1 = commonTestScenarioCreator.createIndex("TEST_2010",
                commonTestScenarioCreator.createIndexFields(),
                1000000);
        final LuceneIndexDoc index1 = indexStore.readDocument(indexRef1);
        final IndexShardKey indexShardKey1 = IndexShardKey.createKey(index1);

        final IndexDocument document1 = new IndexDocument();
        document1.add(new FieldValue(LuceneIndexField
                .builder()
                .fldName("SourcePort")
                .fldType(FieldType.TEXT)
                .analyzerType(AnalyzerType.ALPHA_NUMERIC)
                .termPositions(false)
                .indexed(true)
                .stored(false)
                .build(), ValString.create("12345")));

        final List<IndexVolume> volumeList = indexVolumeDao.getAll();
        // The first shard is made, then replaced once its data is found to be missing.
        for (int j = 0; j < 2; j++) {
            // Close, so that the missing data is found when the shard is opened again. Deleting the files from
            // under an open writer is a failure of the disk, which fails the task and keeps the shard.
            indexShardWriterCache.closeAll();

            // Delete every shard file.
            for (final IndexVolume indexVolume : volumeList) {
                FileUtil.deleteContents(Paths.get(indexVolume.getPath()));
            }
            assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(j);

            // Now add more data.
            for (int i = 0; i < 10; i++) {
                indexer.addDocument(indexShardKey1, document1);
            }
            assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(j + 1);
        }

        // Found broken again so soon, no more shards are made for the partition, as one is written to at once,
        // and the document fails saying why.
        indexShardWriterCache.closeAll();
        for (final IndexVolume indexVolume : volumeList) {
            FileUtil.deleteContents(Paths.get(indexVolume.getPath()));
        }
        assertThatThrownBy(() -> indexer.addDocument(indexShardKey1, document1))
                .isInstanceOf(IndexException.class)
                .hasMessageContaining("Unable to find any index shard data");
        assertThat(indexShardDao.find(FindIndexShardCriteria.matchAll()).size()).isEqualTo(2);
        // Not marked as corrupt, as the volume may only be missing for a while.
        final Selection<IndexShardStatus> corrupt = Selection.selectNone();
        corrupt.add(IndexShardStatus.CORRUPT);
        assertThat(indexShardDao.find(FindIndexShardCriteria.builder().indexShardStatusSet(corrupt).build())
                .size()).isZero();
    }

    private void checkDocCount(final int expected, final IndexShardWriter indexShardWriter) {
        assertThat(indexShardWriter.getDocumentCount()).isEqualTo(expected);
    }

    private void checkDocCount(final int expected, final long indexShardId) {
        final IndexShard loaded = indexShardDao.fetch(indexShardId).orElseThrow();
        assertThat(loaded.getDocumentCount()).isEqualTo(expected);
    }

    private int committedDocuments(final List<IndexShard> shards) {
        return shards.stream()
                .mapToInt(shard -> indexShardDao.fetch(shard.getId()).orElseThrow().getDocumentCount())
                .sum();
    }

    private boolean compareStatus(final IndexShardStatus expected, final long indexShardId) {
        final IndexShard loaded = indexShardDao.fetch(indexShardId).orElseThrow();
        return expected.equals(loaded.getStatus());
    }
}
