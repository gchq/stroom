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

package stroom.index.lucene;

import stroom.index.impl.FileCalls;
import stroom.index.impl.IndexConfig;
import stroom.index.impl.IndexDocument;
import stroom.index.impl.IndexShardDao;
import stroom.index.impl.IndexShardUtil;
import stroom.index.impl.IndexShardWriter;
import stroom.index.impl.ShardBrokenException;
import stroom.index.impl.ShardCorruptException;
import stroom.index.shared.IndexConstants;
import stroom.index.shared.IndexException;
import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexVolume;
import stroom.index.shared.IndexVolume.VolumeType;
import stroom.index.shared.LuceneIndexDoc;
import stroom.index.shared.LuceneIndexField;
import stroom.index.shared.LuceneVersionUtil;
import stroom.query.language.functions.ValInteger;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValString;
import stroom.search.extraction.FieldValue;
import stroom.test.common.util.test.StroomUnitTest;
import stroom.util.io.FileUtil;
import stroom.util.io.PathCreator;
import stroom.util.io.SimplePathCreator;

import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field.Store;
import org.apache.lucene.document.LongPoint;
import org.apache.lucene.document.StringField;
import org.apache.lucene.index.CorruptIndexException;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.IndexableField;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.MatchAllDocsQuery;
import org.apache.lucene.search.SearcherManager;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.NIOFSDirectory;
import org.apache.lucene.store.NoLockFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;

class TestIndexShardIO extends StroomUnitTest {

    private static final String INSTANCE = "instance";
    private static final long STREAM = 100;

    private static final int MAX_DOCS = 1000000000;

    private PathCreator pathCreator;
    private final FieldFactory fieldFactory = new FieldFactory();

    public static void main(final String[] args) {
        for (final Object s : System.getProperties().keySet()) {
            System.out.println(s + "=" + System.getProperty((String) s));
        }
    }

    private IndexDocument buildDocument(final int id) {
        final IndexDocument d = new IndexDocument();
        d.add(new FieldValue(LuceneIndexField.createIdField("Id"), ValInteger.create(id)));
        d.add(new FieldValue(LuceneIndexField.createField("Test"), ValString.create("Test")));
        d.add(new FieldValue(LuceneIndexField.createIdField("Id2"), ValInteger.create(id)));

        return d;
    }

    @BeforeEach
    void setUp(@TempDir final Path tempDir) {
        pathCreator = new SimplePathCreator(
                () -> tempDir.resolve("home"),
                () -> tempDir);
    }

    @Test
    void testLeaseHeld_documentsAreCommitted() throws IOException {
        final IndexShard indexShard = createShardOn(VolumeType.SHARED);
        final IndexShardWriter writer = createWriter(indexShard);
        writer.setLeaseCheck(INSTANCE, () -> true);

        writer.addDocument(buildDocument(1));
        writer.flush();
        writer.addDocument(buildDocument(2));
        writer.close();

        assertThat(countCommittedDocuments(indexShard)).isEqualTo(2);
    }

    @Test
    void testLeaseLost_addingIsRefused() throws IOException {
        final AtomicBoolean leaseHeld = new AtomicBoolean(true);
        final IndexShard indexShard = createShardOn(VolumeType.SHARED);
        final IndexShardWriter writer = createWriter(indexShard);
        writer.setLeaseCheck(INSTANCE, leaseHeld::get);
        writer.addDocument(buildDocument(1));

        leaseHeld.set(false);

        // An IndexException, which is what makes the caller stop using this shard and choose another.
        assertThatThrownBy(() -> writer.addDocument(buildDocument(2)))
                .isInstanceOf(IndexException.class)
                .hasMessageContaining("lease");
        assertThat(writer.getDocumentCount()).isEqualTo(1);
        writer.close();
    }

    @Test
    void testLeaseLostBeforeCommit_uncommittedDocumentsAreDiscarded() throws IOException {
        final AtomicBoolean leaseHeld = new AtomicBoolean(true);
        final IndexShard indexShard = createShardOn(VolumeType.SHARED);
        final IndexShardWriter writer = createWriter(indexShard);
        writer.setLeaseCheck(INSTANCE, leaseHeld::get);
        writer.addDocument(buildDocument(1));
        writer.flush();
        writer.addDocument(buildDocument(2));
        writer.addDocument(buildDocument(3));

        // Another node may be writing to the shard by now, so this commit must not happen.
        leaseHeld.set(false);
        writer.flush();

        assertThat(countCommittedDocuments(indexShard)).isEqualTo(1);
        // The writer's count goes back to what is really in the shard.
        assertThat(writer.getDocumentCount()).isEqualTo(1);

        // The writer is finished with. Getting the lease back does not revive it.
        leaseHeld.set(true);
        assertThatThrownBy(() -> writer.addDocument(buildDocument(4)))
                .isInstanceOf(IndexException.class);
        writer.flush();
        writer.close();
        assertThat(countCommittedDocuments(indexShard)).isEqualTo(1);
    }

    @Test
    void testLeaseLostBeforeFlush_flushReportedAsFailed() throws IOException {
        final AtomicBoolean leaseHeld = new AtomicBoolean(true);
        final IndexShard indexShard = createShardOn(VolumeType.SHARED);
        final IndexShardWriter writer = createWriter(indexShard);
        writer.setLeaseCheck(INSTANCE, leaseHeld::get);
        writer.addDocument(buildDocument(1));
        writer.flush();
        assertThat(writer.isLastFlushFailed()).isFalse();
        writer.addDocument(buildDocument(2));

        // The commit is abandoned, and the document given up with the writer, so the flush did not happen.
        leaseHeld.set(false);
        writer.flush();

        assertThat(writer.isLastFlushFailed()).isTrue();
        writer.close();
    }

    @Test
    void testLeaseNotHeldAsTheWriterOpens_noFileOfTheShardIsChanged() throws IOException {
        final IndexShard indexShard = createShardOn(VolumeType.SHARED);
        final IndexShardWriter first = createWriter(indexShard);
        first.addDocument(buildDocument(1));
        first.close();
        final Path dir = IndexShardUtil.getIndexPath(indexShard, pathCreator);
        // A file another node's writer has written and not yet committed, which Lucene deletes as it opens as
        // it is in no commit.
        final Path unreferenced = dir.resolve("_99.fdt");
        Files.writeString(unreferenced, "another node's");
        final FileCalls fileCalls = new FileCalls();
        fileCalls.setLeaseHeld(() -> false);

        final Throwable thrown = catchThrowable(() -> new LuceneIndexShardWriter(
                null, new IndexConfig(), indexShard, pathCreator, MAX_DOCS, fieldFactory, fileCalls).close());

        assertThat(unreferenced).exists();
        assertThat(countCommittedDocuments(indexShard)).isOne();
        // Whether the open is refused, or the writer opens and gives up, is Lucene's to say, but the shard is not
        // found corrupt for it.
        assertThat(thrown).isNotInstanceOf(ShardCorruptException.class);
    }

    @Test
    void testLeaseLostBeforeClose_uncommittedDocumentsAreDiscarded() throws IOException {
        final AtomicBoolean leaseHeld = new AtomicBoolean(true);
        final IndexShard indexShard = createShardOn(VolumeType.SHARED);
        final IndexShardWriter writer = createWriter(indexShard);
        writer.setLeaseCheck(INSTANCE, leaseHeld::get);
        writer.addDocument(buildDocument(1));
        writer.flush();
        writer.addDocument(buildDocument(2));

        // Closing normally commits what is outstanding.
        leaseHeld.set(false);
        writer.close();

        assertThat(countCommittedDocuments(indexShard)).isEqualTo(1);
        assertThat(writer.getDocumentCount()).isEqualTo(1);

        // The shard is intact and another writer can carry on with it.
        final IndexShardWriter nextWriter = createWriter(indexShard);
        nextWriter.addDocument(buildDocument(5));
        nextWriter.close();
        assertThat(countCommittedDocuments(indexShard)).isEqualTo(2);
    }

    @Test
    void testLeaseLost_shardWrittenToByAnotherNodeMeanwhile_itsFilesAreLeftAlone() throws IOException {
        final AtomicBoolean leaseHeld = new AtomicBoolean(true);
        final IndexShard indexShard = createShardOn(VolumeType.SHARED);
        final IndexShardWriter writer = createWriter(indexShard);
        writer.setLeaseCheck(INSTANCE, leaseHeld::get);
        writer.addDocument(buildDocument(1));
        writer.flush();
        writer.addDocument(buildDocument(2));

        // This node stops renewing its lease for so long that the shard is taken from it and written to by
        // another node. That node is played by a writer that does not see this one's lock, as a writer in
        // another process would not.
        leaseHeld.set(false);
        final Path dir = IndexShardUtil.getIndexPath(indexShard, pathCreator);
        try (final Directory directory = new NIOFSDirectory(dir, NoLockFactory.INSTANCE);
                final IndexWriter otherNode = new IndexWriter(directory, new IndexWriterConfig(null))) {
            for (int i = 0; i < 3; i++) {
                final Document document = new Document();
                document.add(new StringField("Other", "node", Store.NO));
                otherNode.addDocument(document);
            }
            otherNode.commit();
        }

        // This node comes back and closes its writer, which must not touch the files in the shard as
        // it no longer knows which of them are in use.
        writer.close();

        // The document committed here and the three committed by the other node.
        assertThat(countCommittedDocuments(indexShard)).isEqualTo(4);
        final IndexShardWriter nextWriter = createWriter(indexShard);
        nextWriter.addDocument(buildDocument(5));
        nextWriter.close();
        assertThat(countCommittedDocuments(indexShard)).isEqualTo(5);
    }

    @Test
    void testNoLeaseCheck_alwaysWrites() throws IOException {
        // As for a shard on a local volume, which has no lease.
        final IndexShard indexShard = createShardOn(VolumeType.LOCAL);
        final IndexShardWriter writer = createWriter(indexShard);

        writer.addDocument(buildDocument(1));
        writer.close();

        assertThat(countCommittedDocuments(indexShard)).isEqualTo(1);
        assertThat(writer.hasReplacedCommits()).isFalse();
    }

    @Test
    void testPruneReplacedCommits() throws IOException {
        final IndexShard indexShard = createShardOn(VolumeType.SHARED);
        final Path dir = IndexShardUtil.getIndexPath(indexShard, pathCreator);
        final IndexShardWriter writer = createWriter(indexShard);
        writer.addDocument(buildDocument(1));
        writer.flush();
        writer.addDocument(buildDocument(2));
        writer.close();

        // The writer closed while still keeping the commit it had replaced.
        assertThat(writer.hasReplacedCommits()).isTrue();
        assertThat(countCommits(dir)).isEqualTo(2);

        // Much later a writer is opened just to remove it.
        final IndexShardWriter pruningWriter = createWriter(indexShard);
        pruningWriter.pruneReplacedCommits();
        pruningWriter.close();

        assertThat(pruningWriter.hasReplacedCommits()).isFalse();
        assertThat(countCommits(dir)).isEqualTo(1);
        assertThat(countCommittedDocuments(indexShard)).isEqualTo(2);
    }

    @Test
    void testIsUnusable_onceClosed() throws IOException {
        final IndexShardWriter writer = createWriter(createShardOn(VolumeType.LOCAL));
        assertThat(writer.isUnusable()).isFalse();
        writer.addDocument(buildDocument(1));
        writer.flush();
        assertThat(writer.isUnusable()).isFalse();

        writer.close();

        assertThat(writer.isUnusable()).isTrue();
    }

    @Test
    void testIsUnusable_onceTheShardHasBeenGivenUp() throws IOException {
        final AtomicBoolean leaseHeld = new AtomicBoolean(true);
        final IndexShardWriter writer = createWriter(createShardOn(VolumeType.SHARED));
        writer.setLeaseCheck(INSTANCE, leaseHeld::get);
        writer.addDocument(buildDocument(1));

        // A lease that can't be relied on for a while may yet be renewed.
        leaseHeld.set(false);
        assertThat(writer.isUnusable()).isFalse();

        // But not once the writer has acted on it.
        writer.flush();
        leaseHeld.set(true);
        assertThat(writer.isUnusable()).isTrue();
        writer.close();
    }

    @Test
    void testIsUnusable_onceLuceneHasClosedItsWriter() throws IOException {
        final IndexShard indexShard = createShardOn(VolumeType.LOCAL);
        final IndexShardWriter writer = createWriter(indexShard);
        writer.addDocument(buildDocument(1));
        writer.flush();
        writer.addDocument(buildDocument(2));

        // As Lucene does after an error it can't recover from.
        ((LuceneIndexShardWriter) writer).getWriter().rollback();

        assertThat(writer.isUnusable()).isTrue();
        assertThatThrownBy(() -> writer.addDocument(buildDocument(3)))
                .isInstanceOf(RuntimeException.class);

        // Closing it frees the shard.
        writer.close();
        assertThat(writer.getDocumentCount()).isEqualTo(1);
        final IndexShardWriter nextWriter = createWriter(indexShard);
        nextWriter.addDocument(buildDocument(4));
        nextWriter.close();
        assertThat(countCommittedDocuments(indexShard)).isEqualTo(2);
    }

    @Test
    void testFlushFails_writerIsStillUsable() throws IOException {
        final IndexShard indexShard = createShardOn(VolumeType.LOCAL);
        final IndexShardWriter writer = createWriter(indexShard);
        writer.addDocument(buildDocument(1));
        final Path obstruction = obstructNextCommit(indexShard);

        writer.flush();
        assertThat(writer.isUnusable()).isFalse();

        // The next flush commits it.
        Files.deleteIfExists(obstruction);
        writer.flush();
        assertThat(countCommittedDocuments(indexShard)).isEqualTo(1);
        writer.close();
    }

    @Test
    void testClose_cleanClose() throws IOException {
        final IndexShardWriter writer = createWriter(createShardOn(VolumeType.LOCAL));
        writer.addDocument(buildDocument(1));
        assertThat(writer.isClosedCleanly()).isFalse();

        writer.close();

        assertThat(writer.isClosedCleanly()).isTrue();
    }

    @Test
    void testRollback_discardsWhatWasNotCommitted() throws IOException {
        final IndexShard indexShard = createShardOn(VolumeType.LOCAL);
        final IndexShardWriter writer = createWriter(indexShard);
        writer.addDocument(buildDocument(1));
        writer.flush();
        writer.addDocument(buildDocument(2));

        writer.rollback();

        assertThat(countCommittedDocuments(indexShard)).isOne();
        assertThat(writer.getDocumentCount()).isOne();
        assertThat(writer.isUnusable()).isTrue();
        assertThat(writer.isClosedCleanly()).isFalse();
        // Lucene's lock is let go, so the shard can be opened again.
        final IndexShardWriter again = createWriter(indexShard);
        again.close();
    }

    @Test
    void testRollback_leaseNotHeld_discardsAsAtAClose() throws IOException {
        final AtomicBoolean leaseHeld = new AtomicBoolean(true);
        final IndexShard indexShard = createShardOn(VolumeType.SHARED);
        final IndexShardWriter writer = createWriter(indexShard);
        writer.setLeaseCheck(INSTANCE, leaseHeld::get);
        writer.addDocument(buildDocument(1));
        writer.flush();
        writer.addDocument(buildDocument(2));
        leaseHeld.set(false);

        writer.rollback();

        assertThat(writer.isLeaseLost()).isTrue();
        assertThat(writer.isUnusable()).isTrue();
        assertThat(countCommittedDocuments(indexShard)).isOne();
    }

    @Test
    void testRollback_ofAWriterThatFoundNoCorruption_clearsNothing() throws IOException {
        final IndexShardWriter writer = createWriter(createShardOn(VolumeType.LOCAL));
        writer.addDocument(buildDocument(1));

        writer.rollback();

        assertThat(writer.getCorruptReason()).isNull();
        assertThat(writer.getClearedCorruption()).isNull();
    }

    @Test
    void testSearchAcrossAnIdleClose_readerKeepsWorking() throws IOException {
        final IndexShardWriter writer = createWriter(createShardOn(VolumeType.LOCAL));
        writer.addDocument(buildDocument(1));
        writer.flush();
        // As a search does, from the writer while it is open.
        final SearcherManager searcherManager = new SearcherManager(
                ((LuceneIndexShardWriter) writer).getWriter(), false, false, null);
        final IndexSearcher searcher = searcherManager.acquire();
        try {
            writer.close();

            assertThat(searcher.count(new MatchAllDocsQuery())).isOne();
        } finally {
            searcherManager.release(searcher);
            searcherManager.close();
        }
    }

    @Test
    void testClose_leaseLost_notClean() throws IOException {
        final AtomicBoolean leaseHeld = new AtomicBoolean(true);
        final IndexShardWriter writer = createWriter(createShardOn(VolumeType.SHARED));
        writer.setLeaseCheck(INSTANCE, leaseHeld::get);
        writer.addDocument(buildDocument(1));
        leaseHeld.set(false);

        writer.close();

        assertThat(writer.isClosedCleanly()).isFalse();
    }

    @Test
    void testClose_failedCommit_notClean() throws IOException {
        final IndexShard indexShard = createShardOn(VolumeType.LOCAL);
        final IndexShardWriter writer = createWriter(indexShard);
        writer.addDocument(buildDocument(1));
        obstructNextCommit(indexShard);

        writer.close();

        assertThat(writer.isClosedCleanly()).isFalse();
    }

    @Test
    void testClose_whileAdding_everyDocumentTakenIsCommitted() throws Exception {
        final IndexShard indexShard = createShardOn(VolumeType.LOCAL);
        final IndexShardWriter writer = createWriter(indexShard);
        final AtomicInteger added = new AtomicInteger();
        final AtomicBoolean stop = new AtomicBoolean();
        final Thread adder = new Thread(() -> {
            while (!stop.get()) {
                try {
                    writer.addDocument(buildDocument(1));
                    added.incrementAndGet();
                } catch (final RuntimeException e) {
                    // Refused once the close has begun.
                    stop.set(true);
                }
            }
        });
        adder.start();
        // Some taken, so that the close comes while adding, however slow the machine.
        final long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (added.get() < 100 && System.nanoTime() < deadlineNanos) {
            Thread.onSpinWait();
        }
        assertThat(added.get()).isGreaterThanOrEqualTo(100);

        writer.close();
        stop.set(true);
        adder.join();

        assertThat(writer.isClosedCleanly()).isTrue();
        assertThat(countCommittedDocuments(indexShard)).isEqualTo(added.get());
    }

    @Test
    void testFlush_commitListenerToldBeforeAndAfter() throws IOException {
        final IndexShard indexShard = createShardOn(VolumeType.LOCAL);
        final IndexShardWriter writer = createWriter(indexShard);
        final List<String> events = new ArrayList<>();
        writer.setCommitListener(() -> {
            events.add("before " + countCommittedDocumentsOrZero(indexShard));
            return () -> events.add("after " + countCommittedDocumentsOrZero(indexShard));
        });
        writer.addDocument(buildDocument(1));

        writer.flush();

        assertThat(events).containsExactly("before 0", "after 1");
        writer.close();
        // Not told of the close's commit, which is recorded with the close.
        assertThat(events).hasSize(2);
    }

    @Test
    void testFlush_failedCommit_listenerNotToldAfter() throws IOException {
        final IndexShard indexShard = createShardOn(VolumeType.LOCAL);
        final IndexShardWriter writer = createWriter(indexShard);
        final List<String> events = new ArrayList<>();
        writer.setCommitListener(() -> {
            events.add("before");
            return () -> events.add("after");
        });
        writer.addDocument(buildDocument(1));
        obstructNextCommit(indexShard);

        writer.flush();

        assertThat(events).containsExactly("before");
        writer.close();
    }

    @Test
    void testDeleteTaskDocuments_committedWithTheNextCommit() throws IOException {
        final IndexShard indexShard = createShardOn(VolumeType.LOCAL);
        final IndexShardWriter writer = createWriter(indexShard);
        for (long taskId = 1; taskId <= 3; taskId++) {
            for (int i = 0; i < 10; i++) {
                writer.addDocument(buildTaskDocument(STREAM, taskId));
            }
        }
        // Some of the documents to delete are committed and some are not.
        writer.flush();
        for (int i = 0; i < 5; i++) {
            writer.addDocument(buildTaskDocument(STREAM, 2));
        }

        writer.deleteTaskDocuments(STREAM, 2);
        writer.deleteTaskDocuments(STREAM, 99);
        // Not committed by itself.
        assertThat(countCommittedDocuments(indexShard)).isEqualTo(30);
        // Added after the delete, so kept.
        writer.addDocument(buildTaskDocument(STREAM, 2));
        writer.flush();

        assertThat(countCommittedDocuments(indexShard)).isEqualTo(21);
        assertThat(writer.getDocumentCount()).isEqualTo(21);
        writer.close();
    }

    @Test
    void testDeleteTaskDocuments_anotherTasksCopyOfTheStreamStays() throws IOException {
        final IndexShard indexShard = createShardOn(VolumeType.LOCAL);
        final IndexShardWriter writer = createWriter(indexShard);
        // The same stream indexed by two tasks, e.g. as it was reprocessed, and by a pipeline run without a
        // task, whose documents carry no internal fields.
        for (int i = 0; i < 10; i++) {
            writer.addDocument(buildTaskDocument(STREAM, 1));
            writer.addDocument(buildTaskDocument(STREAM, 2));
            writer.addDocument(buildStreamDocument(STREAM));
        }
        // And another stream that the task did not index.
        writer.addDocument(buildTaskDocument(STREAM + 1, 1));
        writer.flush();

        writer.deleteTaskDocuments(STREAM, 1);
        writer.flush();

        assertThat(countCommittedDocuments(indexShard)).isEqualTo(21);
        assertThat(countCommittedDocuments(indexShard, IndexConstants.INTERNAL_TASK_ID, 1)).isOne();
        assertThat(countCommittedDocuments(indexShard, IndexConstants.INTERNAL_TASK_ID, 2)).isEqualTo(10);
        writer.close();
    }

    @Test
    void testDeleteTaskDocuments_thenClose_countFollowsThePurge() throws IOException {
        final IndexShard indexShard = createShardOn(VolumeType.LOCAL);
        final IndexShardWriter writer = createWriter(indexShard);
        for (long taskId = 1; taskId <= 2; taskId++) {
            for (int i = 0; i < 10; i++) {
                writer.addDocument(buildTaskDocument(STREAM, taskId));
            }
        }
        writer.flush();

        writer.deleteTaskDocuments(STREAM, 1);
        writer.close();

        assertThat(countCommittedDocuments(indexShard)).isEqualTo(10);
        assertThat(writer.getDocumentCount()).isEqualTo(10);
    }

    @Test
    void testDeleteTaskDocuments_refusedWithoutTheLease() throws IOException {
        final AtomicBoolean leaseHeld = new AtomicBoolean(true);
        final IndexShard indexShard = createShardOn(VolumeType.SHARED);
        final IndexShardWriter writer = createWriter(indexShard);
        writer.setLeaseCheck(INSTANCE, leaseHeld::get);
        writer.addDocument(buildTaskDocument(STREAM, 1));
        writer.flush();

        leaseHeld.set(false);

        assertThatThrownBy(() -> writer.deleteTaskDocuments(STREAM, 1)).isInstanceOf(IndexException.class);
        writer.close();
    }

    @Test
    void testDeleteTaskDocuments_refusedOnceClosed() throws IOException {
        final IndexShardWriter writer = createWriter(createShardOn(VolumeType.LOCAL));
        writer.addDocument(buildTaskDocument(STREAM, 1));
        writer.close();

        assertThatThrownBy(() -> writer.deleteTaskDocuments(STREAM, 1))
                .isInstanceOf(IndexException.class)
                .hasMessageContaining("closed");
    }

    @Test
    void testInternalFields_indexedButNotStored() throws IOException {
        final IndexShard indexShard = createShardOn(VolumeType.LOCAL);
        final IndexShardWriter writer = createWriter(indexShard);
        writer.addDocument(buildTaskDocument(STREAM, 1));
        writer.close();

        assertThat(countCommittedDocuments(indexShard, IndexConstants.INTERNAL_STREAM_ID, STREAM)).isOne();
        assertThat(countCommittedDocuments(indexShard, IndexConstants.INTERNAL_TASK_ID, 1)).isOne();
        final Path dir = IndexShardUtil.getIndexPath(indexShard, pathCreator);
        try (final Directory directory = new NIOFSDirectory(dir);
                final DirectoryReader reader = DirectoryReader.open(directory)) {
            // So searches can't return them.
            assertThat(reader.storedFields().document(0).getFields())
                    .extracting(IndexableField::name)
                    .doesNotContain(IndexConstants.INTERNAL_STREAM_ID, IndexConstants.INTERNAL_TASK_ID);
        }
    }

    @Test
    void testInternalFields_aValueOfAnIndexFieldWithAReservedNameIsIgnored() throws IOException {
        final IndexShard indexShard = createShardOn(VolumeType.LOCAL);
        final IndexShardWriter writer = createWriter(indexShard);
        final IndexDocument document = buildTaskDocument(STREAM, 1);
        // Text, which would clash with the internal field's type.
        document.add(new FieldValue(LuceneIndexField.createField(IndexConstants.INTERNAL_TASK_ID),
                ValString.create("text")));

        writer.addDocument(document);
        writer.close();

        assertThat(countCommittedDocuments(indexShard, IndexConstants.INTERNAL_TASK_ID, 1)).isOne();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void testIsFieldTypeClash_fieldTypeChangedSinceTheShardHadIt(final boolean flushed) throws IOException {
        final IndexShardWriter writer = createWriter(createShardOn(VolumeType.LOCAL));
        final IndexDocument number = new IndexDocument();
        number.add(new FieldValue(LuceneIndexField.createIdField("Changed"), ValLong.create(1)));
        writer.addDocument(number);
        if (flushed) {
            writer.flush();
        }
        final IndexDocument text = new IndexDocument();
        text.add(new FieldValue(LuceneIndexField.createField("Changed"), ValString.create("text")));

        final Throwable thrown = catchThrowable(() -> writer.addDocument(text));

        assertThat(thrown).isNotNull();
        assertThat(writer.isFieldTypeClash(thrown)).isTrue();
        assertThat(writer.isUnusable()).isFalse();
        writer.close();
    }

    @Test
    void testIsFieldTypeClash_notForOtherRefusals() throws IOException {
        final IndexShardWriter writer = createWriter(createShardOn(VolumeType.LOCAL));

        assertThat(writer.isFieldTypeClash(new IllegalArgumentException(
                "Document contains at least one immense term in field=\"Test\""))).isFalse();
        assertThat(writer.isFieldTypeClash(new IllegalStateException("cannot change field"))).isFalse();
        assertThat(writer.isFieldTypeClash(new IllegalArgumentException())).isFalse();
        writer.close();
    }

    private IndexDocument buildStreamDocument(final long streamId) {
        final IndexDocument d = new IndexDocument();
        d.add(new FieldValue(LuceneIndexField.createIdField(IndexConstants.STREAM_ID), ValLong.create(streamId)));
        d.add(new FieldValue(LuceneIndexField.createField("Test"), ValString.create("Test")));
        return d;
    }

    // A document as a processor task gives it, carrying the task's stream and id.
    private IndexDocument buildTaskDocument(final long streamId, final long taskId) {
        final IndexDocument d = buildStreamDocument(streamId);
        d.setIndexedBy(streamId, taskId);
        return d;
    }

    @Test
    void testWriterId() throws IOException {
        final IndexShardWriter writer = createWriter(createShardOn(VolumeType.LOCAL));
        assertThat(writer.getWriterId()).isNull();

        writer.setWriterId("writer");

        assertThat(writer.getWriterId()).isEqualTo("writer");
        writer.close();
    }

    private int countCommittedDocumentsOrZero(final IndexShard indexShard) {
        try {
            return countCommittedDocuments(indexShard);
        } catch (final IOException | RuntimeException e) {
            return 0;
        }
    }

    @Test
    void testFlushFails_documentCountIsNotRecorded() throws IOException {
        final IndexShardDao indexShardDao = Mockito.mock(IndexShardDao.class);
        final IndexShard indexShard = createShardOn(VolumeType.LOCAL);
        final IndexShardWriter writer = createWriter(indexShardDao, indexShard);
        writer.addDocument(buildDocument(1));
        final Path obstruction = obstructNextCommit(indexShard);

        writer.flush();

        // The shard holds no more than it did at its last commit.
        Mockito.verify(indexShardDao, Mockito.never()).update(anyLong(), any(), any(), any(), any(), any());

        Files.deleteIfExists(obstruction);
        writer.flush();
        Mockito.verify(indexShardDao).update(eq(indexShard.getId()), eq(1), any(), any(), any(), any());
        writer.close();
    }

    @Test
    void testCloseFailsAndLeaseGoes_shardRowIsOnlyChangedUnderTheLease() throws IOException {
        final IndexShardDao indexShardDao = Mockito.mock(IndexShardDao.class);
        final IndexShard indexShard = createShardOn(VolumeType.SHARED);
        final IndexShardWriter writer = createWriter(indexShardDao, indexShard);
        // Held for as long as Lucene's writer is open, so it goes as the failed close rolls back. By then
        // the shard may be another node's.
        writer.setLeaseCheck(INSTANCE, () -> !writer.isUnusable());
        writer.addDocument(buildDocument(1));
        obstructNextCommit(indexShard);

        writer.close();

        // The database changes the row only if this process still holds the lease.
        Mockito.verify(indexShardDao).update(eq(indexShard.getId()), any(), any(), any(), any(), eq(INSTANCE));
    }

    @Test
    void testFlush_aShardWithNoLeaseIsChangedOnlyWhileNobodyHasALease() throws IOException {
        final IndexShardDao indexShardDao = Mockito.mock(IndexShardDao.class);
        final IndexShard indexShard = createShardOn(VolumeType.LOCAL);
        final IndexShardWriter writer = createWriter(indexShardDao, indexShard);
        writer.addDocument(buildDocument(1));

        writer.flush();

        Mockito.verify(indexShardDao).update(eq(indexShard.getId()), eq(1), any(), any(), any(), eq(null));
        writer.close();
    }

    @Test
    void testCloseFails_shardCanBeOpenedAgain() throws IOException {
        final IndexShard indexShard = createShardOn(VolumeType.LOCAL);
        final IndexShardWriter writer = createWriter(indexShard);
        writer.addDocument(buildDocument(1));
        final Path obstruction = obstructNextCommit(indexShard);

        writer.close();

        // The document is not in the shard, and is not counted as if it were.
        assertThat(writer.isUnusable()).isTrue();
        assertThat(writer.getDocumentCount()).isZero();

        // Lucene has let go of its lock on the shard.
        Files.deleteIfExists(obstruction);
        final IndexShardWriter nextWriter = createWriter(indexShard);
        nextWriter.addDocument(buildDocument(2));
        nextWriter.close();
        assertThat(countCommittedDocuments(indexShard)).isEqualTo(1);
    }

    // Puts a file where the first commit of a shard writes one, so that it fails.
    private Path obstructNextCommit(final IndexShard indexShard) throws IOException {
        final Path dir = IndexShardUtil.getIndexPath(indexShard, pathCreator);
        return Files.createDirectory(dir.resolve("pending_segments_1"));
    }

    @Test
    void testOpen_emptyDirectory() throws IOException {
        // As left by a node that died while it was creating the shard.
        final IndexShard indexShard = createShardOn(VolumeType.LOCAL);
        Files.createDirectories(IndexShardUtil.getIndexPath(indexShard, pathCreator));

        final IndexShardWriter writer = createWriter(indexShard);
        writer.addDocument(buildDocument(1));
        writer.close();

        assertThat(countCommittedDocuments(indexShard)).isEqualTo(1);
    }

    @Test
    void testOpen_emptyDirectoryOfAShardWithDocuments_isRefused() throws IOException {
        final IndexShard indexShard = createShardOn(VolumeType.LOCAL).copy().documentCount(1).build();
        Files.createDirectories(IndexShardUtil.getIndexPath(indexShard, pathCreator));

        // Its documents have gone, so it is not written to, but it is not marked as corrupt, as the volume may
        // only be missing for a while, e.g. a mount point while it is mounted again.
        assertThatThrownBy(() -> createWriter(indexShard))
                .isInstanceOf(ShardBrokenException.class)
                .isNotInstanceOf(ShardCorruptException.class)
                .hasMessageContaining("Unable to find any index shard data");
    }

    @Test
    void testOpen_missingDirectoryOfAShardWithDocuments_brokenNotCorrupt() throws IOException {
        final IndexShard indexShard = createShardOn(VolumeType.LOCAL).copy().documentCount(1).build();

        assertThatThrownBy(() -> createWriter(indexShard))
                .isInstanceOf(ShardBrokenException.class)
                .isNotInstanceOf(ShardCorruptException.class);
    }

    @Test
    void testOpen_volumeMissing_notCorrupt() throws IOException {
        final IndexShard indexShard = createShardOn(VolumeType.LOCAL).copy().documentCount(1).build();
        Files.delete(Path.of(indexShard.getVolume().getPath()));

        // E.g. a volume that is not mounted, which is no fault of the shard's.
        assertThatThrownBy(() -> createWriter(indexShard)).isNotInstanceOf(ShardCorruptException.class);
    }

    @Test
    void testOpen_corruptIndex_isCorrupt() throws IOException {
        final IndexShard indexShard = createShardOn(VolumeType.LOCAL);
        final IndexShardWriter writer = createWriter(indexShard);
        writer.addDocument(buildDocument(1));
        writer.close();
        final Path dir = IndexShardUtil.getIndexPath(indexShard, pathCreator);
        try (final Stream<Path> files = Files.list(dir)) {
            for (final Path file : files.filter(f -> f.getFileName().toString().startsWith("segments_")).toList()) {
                Files.write(file, "not a segments file".getBytes(StandardCharsets.UTF_8));
            }
        }

        assertThatThrownBy(() -> createWriter(indexShard))
                .isInstanceOf(ShardCorruptException.class)
                .hasMessageContaining(String.valueOf(indexShard.getId()));
    }

    @Test
    void testFindCorruptionAgain_healthyIndex_none() throws IOException {
        final IndexShard indexShard = createShardOn(VolumeType.LOCAL);
        final IndexShardWriter writer = createWriter(indexShard);
        writer.addDocument(buildDocument(1));
        writer.close();

        // E.g. Lucene found it corrupt as it wrote to it, but only as a read of the volume failed for a moment.
        assertThat(LuceneIndexShardWriter.findCorruptionAgain(
                IndexShardUtil.getIndexPath(indexShard, pathCreator), new FileCalls()))
                .isNull();
    }

    @Test
    void testFindCorruptionAgain_fileUnreadable_notCorrupt() throws IOException {
        final IndexShard indexShard = createShardOn(VolumeType.LOCAL);
        final IndexShardWriter writer = createWriter(indexShard);
        writer.addDocument(buildDocument(1));
        writer.close();
        final Path dir = IndexShardUtil.getIndexPath(indexShard, pathCreator);
        final Path largest;
        try (final Stream<Path> files = Files.list(dir)) {
            largest = files.filter(f -> !f.getFileName().toString().startsWith("segments_"))
                    .filter(f -> !f.getFileName().toString().endsWith(".lock"))
                    .max(Comparator.comparingLong(f -> f.toFile().length()))
                    .orElseThrow();
        }
        // E.g. a failing disk, which is no fault of the index.
        assertThat(largest.toFile().setReadable(false)).isTrue();
        try {
            assertThat(LuceneIndexShardWriter.findCorruptionAgain(dir, new FileCalls())).isNull();
            // Neither corrupt nor found clean.
            assertThat(LuceneIndexShardWriter.lookAgain(dir, new FileCalls()).read()).isFalse();
        } finally {
            assertThat(largest.toFile().setReadable(true)).isTrue();
        }
    }

    @Test
    void testFindCorruptionAgain_fileChanged_corrupt() throws IOException {
        final IndexShard indexShard = createShardOn(VolumeType.LOCAL);
        final IndexShardWriter writer = createWriter(indexShard);
        writer.addDocument(buildDocument(1));
        writer.close();
        final Path dir = IndexShardUtil.getIndexPath(indexShard, pathCreator);
        final Path largest;
        try (final Stream<Path> files = Files.list(dir)) {
            largest = files.filter(f -> !f.getFileName().toString().startsWith("segments_"))
                    .filter(f -> !f.getFileName().toString().endsWith(".lock"))
                    .max(Comparator.comparingLong(f -> f.toFile().length()))
                    .orElseThrow();
        }
        final byte[] bytes = Files.readAllBytes(largest);
        bytes[bytes.length / 2] ^= 0x5A;
        Files.write(largest, bytes);

        assertThat(LuceneIndexShardWriter.findCorruptionAgain(dir, new FileCalls())).isNotNull();
    }

    @Test
    void testSecondLook_onlyOneThatReadTheFilesClearsTheCorruption() {
        final Throwable tragic = new IllegalStateException("broken",
                new CorruptIndexException("checksum failed", "_0.fdt"));

        // Not yet looked again.
        assertThat(LuceneIndexShardWriter.corruptReason(null, tragic)).contains("checksum failed");
        assertThat(LuceneIndexShardWriter.clearedCorruption(null, tragic)).isNull();
        // Found again.
        final LuceneIndexShardWriter.SecondLook foundAgain = new LuceneIndexShardWriter.SecondLook(true, "bad");
        assertThat(LuceneIndexShardWriter.corruptReason(foundAgain, tragic)).contains("checksum failed");
        assertThat(LuceneIndexShardWriter.clearedCorruption(foundAgain, tragic)).isNull();
        // Read, and not found: cleared.
        final LuceneIndexShardWriter.SecondLook clean = new LuceneIndexShardWriter.SecondLook(true, null);
        assertThat(LuceneIndexShardWriter.corruptReason(clean, tragic)).isNull();
        assertThat(LuceneIndexShardWriter.clearedCorruption(clean, tragic)).contains("checksum failed");
        // Not read, e.g. a failing disk: neither marked nor cleared, so it isn't counted towards a marking.
        final LuceneIndexShardWriter.SecondLook unread = new LuceneIndexShardWriter.SecondLook(false, null);
        assertThat(LuceneIndexShardWriter.corruptReason(unread, tragic)).isNull();
        assertThat(LuceneIndexShardWriter.clearedCorruption(unread, tragic)).isNull();
        // Nothing broke the writer for corruption.
        assertThat(LuceneIndexShardWriter.clearedCorruption(clean, new IOException("disk"))).isNull();
    }

    @Test
    void testOpenFailsAfterLuceneOpened_shardCanBeOpenedAgain() throws IOException {
        final IndexShard indexShard = createShardOn(VolumeType.LOCAL);
        // E.g. a RAM buffer size of zero, which Lucene refuses once its writer is open.
        assertThatThrownBy(() -> new LuceneIndexShardWriter(
                null, new IndexConfig(), indexShard, 0, pathCreator, MAX_DOCS, fieldFactory, new FileCalls()))
                .isInstanceOf(IllegalArgumentException.class);

        // Lucene's lock on the shard was let go.
        final IndexShardWriter writer = createWriter(indexShard);
        writer.addDocument(buildDocument(1));
        writer.close();
        assertThat(countCommittedDocuments(indexShard)).isOne();
    }

    @Test
    void testGetCorruptReason_noneForAHealthyWriter() throws IOException {
        final IndexShardWriter writer = createWriter(createShardOn(VolumeType.LOCAL));
        writer.addDocument(buildDocument(1));

        assertThat(writer.getCorruptReason()).isNull();
        writer.close();
    }

    private IndexShard createShardOn(final VolumeType volumeType) throws IOException {
        final IndexVolume volume = IndexVolume
                .builder()
                .path(FileUtil.getCanonicalPath(Files.createTempDirectory("stroom")))
                .volumeType(volumeType)
                .build();
        final LuceneIndexDoc index = LuceneIndexDoc.builder()
                .uuid(UUID.randomUUID().toString())
                .name("Test")
                .build();
        return createShard(index, volume);
    }

    private IndexShardWriter createWriter(final IndexShard indexShard) {
        return createWriter(null, indexShard);
    }

    private IndexShardWriter createWriter(final IndexShardDao indexShardDao, final IndexShard indexShard) {
        return new LuceneIndexShardWriter(
                indexShardDao, new IndexConfig(), indexShard, pathCreator, MAX_DOCS, fieldFactory, new FileCalls());
    }

    private int countCommittedDocuments(final IndexShard indexShard) throws IOException {
        final Path dir = IndexShardUtil.getIndexPath(indexShard, pathCreator);
        try (final Directory directory = new NIOFSDirectory(dir);
                final DirectoryReader reader = DirectoryReader.open(directory)) {
            return reader.numDocs();
        }
    }

    private int countCommittedDocuments(final IndexShard indexShard,
                                        final String internalField,
                                        final long value) throws IOException {
        final Path dir = IndexShardUtil.getIndexPath(indexShard, pathCreator);
        try (final Directory directory = new NIOFSDirectory(dir);
                final DirectoryReader reader = DirectoryReader.open(directory)) {
            return new IndexSearcher(reader).count(LongPoint.newExactQuery(internalField, value));
        }
    }

    private int countCommits(final Path dir) throws IOException {
        try (final Directory directory = new NIOFSDirectory(dir)) {
            return DirectoryReader.listCommits(directory).size();
        }
    }

    @Test
    void testReplacedCommitsAreKeptOnASharedVolumeOnly() throws IOException {
        // Other nodes may be reading a shard on a shared volume, so its writer keeps the commits it replaces.
        assertThat(countCommitsAfterTwoFlushes(VolumeType.SHARED)).isEqualTo(2);
        // A shard on a local volume is only read by its own node, so nothing changes for it.
        assertThat(countCommitsAfterTwoFlushes(VolumeType.LOCAL)).isEqualTo(1);
    }

    private int countCommitsAfterTwoFlushes(final VolumeType volumeType) throws IOException {
        final IndexVolume volume = IndexVolume
                .builder()
                .path(FileUtil.getCanonicalPath(Files.createTempDirectory("stroom")))
                .volumeType(volumeType)
                .build();
        final LuceneIndexDoc index = LuceneIndexDoc.builder()
                .uuid(UUID.randomUUID().toString())
                .name("Test")
                .build();
        final IndexShard indexShard = createShard(index, volume);
        final Path dir = IndexShardUtil.getIndexPath(indexShard, pathCreator);

        final IndexShardWriter writer = new LuceneIndexShardWriter(
                null, new IndexConfig(), indexShard, pathCreator, MAX_DOCS, fieldFactory, new FileCalls());
        try {
            writer.addDocument(buildDocument(1));
            writer.flush();
            writer.addDocument(buildDocument(2));
            writer.flush();
            try (final Directory directory = new NIOFSDirectory(dir)) {
                return DirectoryReader.listCommits(directory).size();
            }
        } finally {
            writer.close();
        }
    }

    @Test
    void testOpenCloseManyWrite() throws IOException {
        final IndexVolume volume = IndexVolume
                .builder()
                .path(FileUtil.getCanonicalPath(Files.createTempDirectory("stroom")))
                .build();
        final LuceneIndexDoc index = LuceneIndexDoc.builder()
                .uuid(UUID.randomUUID().toString())
                .name("Test")
                .build();

        final IndexShard idx1 = createShard(index, volume);

        // Clean up from previous tests.
        final Path dir = IndexShardUtil.getIndexPath(idx1, pathCreator);
        FileUtil.deleteDir(dir);

        for (int i = 1; i <= 10; i++) {
            final IndexShardWriter writer = new LuceneIndexShardWriter(
                    null, new IndexConfig(), idx1, pathCreator, MAX_DOCS, fieldFactory, new FileCalls());
            writer.flush();
            writer.addDocument(buildDocument(i));
            writer.flush();
            assertThat(writer.getDocumentCount()).isEqualTo(i);
            writer.close();
        }
    }

    @Test
    void testOpenCloseManyReadWrite() throws IOException {
        final LuceneIndexDoc index = LuceneIndexDoc.builder()
                .uuid(UUID.randomUUID().toString())
                .name("Test")
                .build();

        final IndexVolume volume = IndexVolume
                .builder()
                .path(FileUtil.getCanonicalPath(Files.createTempDirectory("stroom")))
                .build();
        final IndexShard idx1 = createShard(index, volume);

        // Clean up from previous tests.
        final Path dir = IndexShardUtil.getIndexPath(idx1, pathCreator);
        FileUtil.deleteDir(dir);

        for (int i = 1; i <= 10; i++) {
            final IndexShardWriter writer = new LuceneIndexShardWriter(
                    null, new IndexConfig(), idx1, pathCreator, MAX_DOCS, fieldFactory, new FileCalls());
            writer.addDocument(buildDocument(i));
            writer.close();
            assertThat(writer.getDocumentCount()).isEqualTo(i);

            final IndexShardSearcher indexShardSearcher = new IndexShardSearcher(idx1, pathCreator);
            final SearcherManager searcherManager = indexShardSearcher.getSearcherManager();
            final IndexSearcher searcher = searcherManager.acquire();
            try {
                assertThat(searcher.getIndexReader().maxDoc()).isEqualTo(i);
            } finally {
                searcherManager.release(searcher);
            }
            indexShardSearcher.destroy();
        }
    }

    @Test
    void testShardCorruption() {
//        final Executor executor = Executors.newCachedThreadPool();
//
//        final Index index = new Index();
//        index.setName("Test");
//
//        final Volume volume = new Volume();
//        volume.setPath(getCurrentTestDir().getAbsolutePath());
//        final IndexShard idx1 = new IndexShard();
//        idx1.setIndex(index);
//        idx1.setPartition("all");
//        idx1.setId(1L);
//        idx1.setVolume(volume);
//        idx1.setIndexVersion(LuceneVersionUtil.getCurrentVersion());
//
//        final IndexShardKey indexShardKey = IndexShardKey.createTestKey(index);
//
//        // Clean up from previous tests.
//        final File dir = IndexShardUtil.getIndexDir(idx1);
//        FileUtil.deleteDir(dir);
//
//        final Map<IndexShardKey, IndexShardWriter> map = new ConcurrentHashMap<>();
//
//        final List<CompletableFuture> futures = new ArrayList<>();
//
//        final CompletableFuture writerFuture = CompletableFuture.runAsync(() -> {
//            for (int i = 1; i < 1000000; i++) {
//                try {
//                    final IndexShardWriter writer = map.compute(indexShardKey, (k, v) -> {
//                        if (v != null) {
//                            return v;
//                        }
//
//                        IndexShardWriter result = null;
//                        try {
//                            result = new IndexShardWriterImpl(null, INDEX_CONFIG, indexShardKey, idx1);
//                        } catch (final IOException e) {
//                            System.err.println(e.getMessage());
//                        }
//                        return result;
//                    });
//
//                    if (writer != null) {
//                        //                        System.out.println("Adding doc " + i);
//                        writer.addDocument(buildDocument(i));
//                        ThreadUtil.sleep(1);
//                    }
//                } catch (final AlreadyClosedException e) {
//                    System.out.println(e.getMessage());
//                } catch (final RuntimeException e) {
//                    System.err.println(e.getMessage());
//                }
//            }
//        }, executor);
//        futures.add(writerFuture);
//
//        final CompletableFuture closerFuture = CompletableFuture.runAsync(() -> {
//            while (!writerFuture.isDone()) {
//                try {
//                    map.compute(indexShardKey, (k, v) -> {
//                        if (v != null) {
//                            ThreadUtil.sleep(10);
//                            v.close();
//                        }
//                        return null;
//                    });
//                    ThreadUtil.sleep(100);
//                } catch (final RuntimeException e) {
//                    System.err.println(e.getMessage());
//                }
//            }
//        }, executor);
//        futures.add(closerFuture);

//        for (int i = 0; i < 100; i++) {
//            final CompletableFuture readerFuture = CompletableFuture.runAsync(() -> {
//                while (!writerFuture.isDone()) {
//                    try {
//                        final IndexShardWriter indexShardWriter = map.get(indexShardKey);
//                        IndexWriter writer = null;
//                        if (indexShardWriter != null) {
//                            writer = indexShardWriter.getWriter();
//                        }
//
//                        if (writer != null) {
//                            final IndexShardSearcher indexShardSearcher = new IndexShardSearcherImpl(idx1, writer);
//                            final SearcherManager searcherManager = indexShardSearcher.getSearcherManager();
//                            final IndexSearcher searcher = searcherManager.acquire();
//                            //                final Query query = NumericRangeQuery.newLongRange(
//                            "Id", 3L, 100L, true, true);
//
//                            final Query query = new TermQuery(new Term("Test", "Test"));
//
//                            final TotalHitCountCollector collector = new TotalHitCountCollector();
//                            searcher.search(query, collector);
////                        System.out.println(collector.getTotalHits());
//                            ThreadUtil.sleep(10);
//                        }
//                    } catch (final SearchException e) {
//                        System.out.println(e.getMessage());
//                    } catch (final RuntimeException e) {
//                        System.err.println(e.getMessage());
//                    }
//                }
//            }, executor);
//            futures.add(readerFuture);
//        }
//
//
//        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
//
//        final IndexShardSearcher indexShardSearcher = new IndexShardSearcherImpl(idx1, writer1.getWriter());
//        final SearcherManager searcherManager = indexShardSearcher.getSearcherManager();
//        final IndexSearcher searcher = searcherManager.acquire();
////        try {
//            assertThat(searcher.getIndexReader().maxDoc()).isEqualTo(1);
////        } finally {
////            searcherManager.release(searcher);
////        }
//
//        writer1.close();
//
//        final IndexShardWriter writer2 = new IndexShardWriterImpl(null, INDEX_CONFIG, indexShardKey, idx1);
//        writer2.addDocument(buildDocument(2));
//

//
//            final IndexShardSearcher indexShardSearcher = new IndexShardSearcherImpl(idx1);
//            final SearcherManager searcherManager = indexShardSearcher.getSearcherManager();
//            final IndexSearcher searcher = searcherManager.acquire();
//            try {
//                assertThat(searcher.getIndexReader().maxDoc()).isEqualTo(i);
//            } finally {
//                searcherManager.release(searcher);
//            }
//            indexShardSearcher.destroy();

    }

    @Test
    void testFailToCloseAndReopen() throws IOException {
        final LuceneIndexDoc index = LuceneIndexDoc.builder()
                .uuid(UUID.randomUUID().toString())
                .name("Test")
                .build();

        final IndexVolume volume = IndexVolume
                .builder()
                .path(FileUtil.getCanonicalPath(Files.createTempDirectory("stroom")))
                .build();
        final IndexShard idx1 = createShard(index, volume);

        // Clean up from previous tests.
        final Path dir = IndexShardUtil.getIndexPath(idx1, pathCreator);
        FileUtil.deleteDir(dir);

        final IndexShardWriter writer = new LuceneIndexShardWriter(
                null, new IndexConfig(), idx1, pathCreator, MAX_DOCS, fieldFactory, new FileCalls());

        for (int i = 1; i <= 10; i++) {
            writer.addDocument(buildDocument(i));
            writer.flush();
            assertThat(writer.getDocumentCount()).isEqualTo(i);
        }

        writer.close();
    }

    @Test
    void testFailToCloseFlushAndReopen() throws IOException {
        final LuceneIndexDoc index = LuceneIndexDoc.builder()
                .uuid(UUID.randomUUID().toString())
                .name("Test")
                .build();

        final IndexVolume volume = IndexVolume
                .builder()
                .path(FileUtil.getCanonicalPath(Files.createTempDirectory("stroom")))
                .build();
        final IndexShard idx1 = createShard(index, volume);

        // Clean up from previous tests.
        final Path dir = IndexShardUtil.getIndexPath(idx1, pathCreator);
        FileUtil.deleteDir(dir);

        final IndexShardWriter writer = new LuceneIndexShardWriter(
                null, new IndexConfig(), idx1, pathCreator, MAX_DOCS, fieldFactory, new FileCalls());

        for (int i = 1; i <= 10; i++) {
            writer.addDocument(buildDocument(i));
            writer.flush();
            assertThat(writer.getDocumentCount()).as("No docs flushed ").isEqualTo(i);
        }

        writer.close();
    }

    @Test
    void testWriteLoadsNoFlush() throws IOException {
        final LuceneIndexDoc index = LuceneIndexDoc.builder()
                .uuid(UUID.randomUUID().toString())
                .name("Test")
                .build();

        final Path testDir = Files.createTempDirectory("stroom");
        final IndexVolume volume = IndexVolume
                .builder()
                .path(FileUtil.getCanonicalPath(testDir))
                .build();
        final IndexShard idx1 = createShard(index, volume);

        final IndexShardWriter writer = new LuceneIndexShardWriter(
                null, new IndexConfig(), idx1, pathCreator, MAX_DOCS, fieldFactory, new FileCalls());

        Long lastSize = null;

        final Set<Integer> flushSet = new HashSet<>();

        for (int i = 1; i <= 100; i++) {
            writer.addDocument(buildDocument(i));
//            writer.sync();
            // System.out.println(writer.getIndexWriter().ramSizeInBytes());

            final Long newSize = idx1.getFileSize();

            if (newSize != null) {
                if (lastSize != null) {
                    if (!lastSize.equals(newSize)) {
                        flushSet.add(i);
                    }
                }
                lastSize = newSize;
            }

        }
        // TODO - TO Fix
        // assertThat(flushSet.size()).as("Some flush happened before we expected it "
        // + flushSet).isEqualTo(0);

        writer.close();
        assertThat(flushSet.isEmpty()).as("Expected not to flush").isTrue();
        // assertThat( // flushSet.toString()).as("Expected to flush every 2048 docs...").isEqualTo("[2048,
        // 6144, 4096, 8192]");
    }

    private IndexShard createShard(final LuceneIndexDoc index,
                                   final IndexVolume volume) {
        return IndexShard
                .builder()
                .id(1L)
                .indexUuid(index.getUuid())
                .partition("all")
                .volume(volume)
                .indexVersion(LuceneVersionUtil.getCurrentVersion())
                .build();
    }
}
