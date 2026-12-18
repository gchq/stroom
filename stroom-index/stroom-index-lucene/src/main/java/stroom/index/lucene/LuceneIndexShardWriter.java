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
import stroom.index.impl.FileCalls.InFlight;
import stroom.index.impl.IndexConfig;
import stroom.index.impl.IndexDocument;
import stroom.index.impl.IndexShardCommitListener;
import stroom.index.impl.IndexShardDao;
import stroom.index.impl.IndexShardUtil;
import stroom.index.impl.IndexShardWriter;
import stroom.index.impl.ShardBrokenException;
import stroom.index.impl.ShardCorruptException;
import stroom.index.impl.ShardFullException;
import stroom.index.impl.UncheckedLockObtainException;
import stroom.index.lucene.analyser.AnalyzerFactory;
import stroom.index.shared.IndexConstants;
import stroom.index.shared.IndexException;
import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexVolume;
import stroom.query.api.datasource.AnalyzerType;
import stroom.query.api.datasource.IndexField;
import stroom.search.extraction.FieldValue;
import stroom.util.io.FileUtil;
import stroom.util.io.PathCreator;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.logging.LoggerPrintStream;
import stroom.util.shared.ModelStringUtil;
import stroom.util.shared.NullSafe;
import stroom.util.time.StroomDuration;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.miscellaneous.PerFieldAnalyzerWrapper;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.LongPoint;
import org.apache.lucene.index.CheckIndex;
import org.apache.lucene.index.CorruptIndexException;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexFormatTooNewException;
import org.apache.lucene.index.IndexFormatTooOldException;
import org.apache.lucene.index.IndexNotFoundException;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.LiveIndexWriterConfig;
import org.apache.lucene.search.BooleanClause.Occur;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.LockObtainFailedException;
import org.apache.lucene.util.IOSupplier;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

class LuceneIndexShardWriter implements IndexShardWriter {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(LuceneIndexShardWriter.class);

    private static final int DEFAULT_RAM_BUFFER_MB_SIZE = 1024;

    /**
     * Used to manage the way fields are analysed.
     */
    private final Map<String, Analyzer> fieldAnalyzers = new ConcurrentHashMap<>();

    private final IndexShardDao indexShardDao;
    private final StroomDuration slowIndexWriteWarningThreshold;
    /**
     * When we are in debug mode we track some important info from the LUCENE
     * log so that we can report some debug info
     */
    private static final Map<String, String> LOG_WATCH_TERMS;
    private final long indexShardId;
    private final Path dir;

    static {
        LOG_WATCH_TERMS = new ConcurrentHashMap<>();
        LOG_WATCH_TERMS.put("Flush Count", "flush: now pause all indexing threads");
        LOG_WATCH_TERMS.put("Commit Count", "startCommit()");
    }

    /**
     * Lucene stuff
     */
    private final Directory directory;
    private final IndexWriter indexWriter;

    /**
     * A count of documents added to the index used to control the maximum number of documents that are added.
     * Note that due to the multi-threaded nature of document addition and how this count is used to control
     * addition this will not always be accurate.
     */
    private final AtomicInteger documentCount;

    private final long creationTime;
    // Whether the last flush failed to commit.
    private volatile boolean lastFlushFailed;
    private volatile int maxDocumentCount;

    private final AtomicBoolean open = new AtomicBoolean();
    // Null unless the shard is on a shared volume, where replaced commits are kept for readers on other nodes.
    private final RetainReplacedCommitsDeletionPolicy replacedCommitsPolicy;
    // Says whether this node still holds the lease on the shard. A shard on a local volume has no lease.
    private volatile BooleanSupplier leaseHeld = () -> true;
    // The process that holds the lease, or null if the shard has none.
    private volatile String leaseInstanceId;
    private volatile String writerId;
    // Told about each commit made while open. Null if nothing is to be told.
    private volatile IndexShardCommitListener commitListener;
    // Set once a close has committed everything it was given while the lease was held.
    private volatile boolean closedCleanly;
    // Set when documents have been deleted since the last commit, after which the document count is read again.
    private volatile boolean documentsDeleted;
    // Set once this writer has found that the lease is no longer held. It then never writes again, even if
    // a late renewal makes the lease look held once more.
    private volatile boolean leaseLost;
    // What the second look at the shard's files found, once the corruption Lucene found as it wrote to the
    // shard has been looked for again. Null until then.
    private volatile SecondLook secondLook;
    private final FieldFactory fieldFactory;
    private final FileCalls fileCalls;

    /**
     * Convenience constructor used in tests.
     */
    LuceneIndexShardWriter(final IndexShardDao indexShardDao,
                           final IndexConfig indexConfig,
                           final IndexShard indexShard,
                           final PathCreator pathCreator,
                           final int maxDocumentCount,
                           final FieldFactory fieldFactory) {
        this(indexShardDao,
                indexConfig,
                indexShard,
                pathCreator,
                maxDocumentCount,
                fieldFactory,
                new FileCalls());
    }

    LuceneIndexShardWriter(final IndexShardDao indexShardDao,
                           final IndexConfig indexConfig,
                           final IndexShard indexShard,
                           final PathCreator pathCreator,
                           final int maxDocumentCount,
                           final FieldFactory fieldFactory,
                           final FileCalls fileCalls) {
        this(indexShardDao,
                indexConfig,
                indexShard,
                DEFAULT_RAM_BUFFER_MB_SIZE,
                pathCreator,
                maxDocumentCount,
                fieldFactory,
                fileCalls);
    }

    LuceneIndexShardWriter(final IndexShardDao indexShardDao,
                           final IndexConfig indexConfig,
                           final IndexShard indexShard,
                           final int ramBufferSizeMB,
                           final PathCreator pathCreator,
                           final int maxDocumentCount,
                           final FieldFactory fieldFactory) {
        this(indexShardDao,
                indexConfig,
                indexShard,
                ramBufferSizeMB,
                pathCreator,
                maxDocumentCount,
                fieldFactory,
                new FileCalls());
    }

    // fileCalls: where every call to the shard's files is recorded while in flight, so that its slot sees one
    // that hangs.
    LuceneIndexShardWriter(final IndexShardDao indexShardDao,
                           final IndexConfig indexConfig,
                           final IndexShard indexShard,
                           final int ramBufferSizeMB,
                           final PathCreator pathCreator,
                           final int maxDocumentCount,
                           final FieldFactory fieldFactory,
                           final FileCalls fileCalls) {
        try {
            this.indexShardDao = indexShardDao;
            this.fileCalls = fileCalls;
            // Before Lucene opens, as it deletes files it doesn't know about as it does (D8).
            this.leaseHeld = fileCalls.getLeaseHeld();
            this.slowIndexWriteWarningThreshold = NullSafe.getOrElse(
                    indexConfig,
                    IndexConfig::getIndexWriterConfig,
                    stroom.index.impl.IndexWriterConfig::getSlowIndexWriteWarningThreshold,
                    StroomDuration.ZERO);
            this.indexShardId = indexShard.getId();
            this.creationTime = System.currentTimeMillis();
            this.maxDocumentCount = maxDocumentCount;
            this.fieldFactory = fieldFactory;

            final Directory directory;

            // Open the index writer.
            // If we already have a directory then this is an existing index.
            // The checks of the volume and the shard's directory, and its making, are timed like the directory's
            // own calls, so that a volume that hangs is seen.
            try (final InFlight ignored = fileCalls.begin(false)) {
                // Find the index shard dir, which fails if the volume can't be found.
                dir = IndexShardUtil.getIndexPath(indexShard, pathCreator);
                LOGGER.debug(() -> LogUtil.message("Creating index shard writer for dir {} {}", dir, this));
                final String path = FileUtil.getCanonicalPath(dir);
                if (Files.isDirectory(dir)) {
                    final long count = FileUtil.count(dir);
                    LOGGER.debug(() -> dir + " exists, file count: " + count + " " + this);
                    // The directory of a shard that nothing has been committed to can be empty, e.g. if its node
                    // died as it was being created, in which case there is nothing to find.
                    if (count == 0 && indexShard.getDocumentCount() > 0) {
                        // Not marked as corrupt, as the volume may only be missing for a while, e.g. while it is
                        // mounted again.
                        throw new ShardBrokenException("Unable to find any index shard data in directory: " + path);
                    }

                } else {
                    // Make sure the index hasn't been deleted.
                    LOGGER.debug(() ->
                            dir + " doesn't exist, doc count: " + indexShard.getDocumentCount() + " " + this);
                    if (indexShard.getDocumentCount() > 0) {
                        // Not marked as corrupt, as the volume may only be missing for a while, e.g. while it is
                        // mounted again.
                        throw new ShardBrokenException("Unable to find any index shard data in directory: " + path);
                    }

                    // Try and make all required directories.
                    try {
                        Files.createDirectories(dir);
                    } catch (final IOException e) {
                        LOGGER.error(() ->
                                        buildErrorMessage("Error creating path " + dir, e),
                                e);
                        throw new IndexException("Unable to create directories for new index in \"" + path + "\"", e);
                    }
                }
            }

            // Create the index writer config.
            // Setup the field analyzers.
            final Analyzer defaultAnalyzer = AnalyzerFactory.create(AnalyzerType.ALPHA_NUMERIC, false);
            final PerFieldAnalyzerWrapper analyzerWrapper = new PerFieldAnalyzerWrapper(defaultAnalyzer,
                    fieldAnalyzers);
            final IndexWriterConfig luceneIndexWriterConfig = new IndexWriterConfig(analyzerWrapper);

            // In trace mode we do extra trace in LUCENE and we also count
            // certain logging info like merge and flush
            // counts, so you can get this later using the trace method.
            if (LOGGER.isTraceEnabled()) {
                final LoggerPrintStream loggerPrintStream = new LoggerPrintStream(LOGGER);
                for (final String term : LOG_WATCH_TERMS.values()) {
                    loggerPrintStream.addWatchTerm(term);
                }
                luceneIndexWriterConfig.setInfoStream(loggerPrintStream);
            }

            // Other nodes may be reading a shard on a shared volume, so keep the commits this writer
            // replaces for long enough that they can finish. A shard on a local volume is only read by this
            // node, where a deleted file stays readable for as long as it is open.
            final long replacedCommitRetentionMs = NullSafe.test(indexShard.getVolume(), IndexVolume::isShared)
                    ? NullSafe.getOrElse(
                            indexConfig,
                            IndexConfig::getIndexWriterConfig,
                            stroom.index.impl.IndexWriterConfig::getReplacedCommitRetention,
                            StroomDuration.ZERO).toMillis()
                    : 0;
            if (replacedCommitRetentionMs > 0) {
                replacedCommitsPolicy = new RetainReplacedCommitsDeletionPolicy(
                        replacedCommitRetentionMs,
                        System::currentTimeMillis);
                luceneIndexWriterConfig.setIndexDeletionPolicy(replacedCommitsPolicy);
            } else {
                replacedCommitsPolicy = null;
            }

            // Create lucene directory object.
            // Lucene will refuse to change any file of the shard once the lease on it is no longer held.
            directory = new LeaseCheckedDirectory(
                    UninterruptibleFSDirectory.open(dir, LuceneLockFactory.get(), fileCalls),
                    () -> !leaseLost && leaseHeld.getAsBoolean());

            // IndexWriter to use for adding data to the index.
            IndexWriter indexWriter = null;
            final int numDocs;
            try {
                indexWriter = new IndexWriter(directory, luceneIndexWriterConfig);
                final LiveIndexWriterConfig liveIndexWriterConfig = indexWriter.getConfig();
                // Refused if it is not more than zero.
                liveIndexWriterConfig.setRAMBufferSizeMB(ramBufferSizeMB);

                // TODO : We might still want to write separate segments I'm not sure on pros/cons?
                liveIndexWriterConfig.setUseCompoundFile(false);
                liveIndexWriterConfig.setMaxBufferedDocs(Integer.MAX_VALUE);

                // Check the number of committed docs in this shard.
                numDocs = indexWriter.getDocStats().numDocs;
            } catch (final IOException | RuntimeException | Error e) {
                // Nothing else will have this writer. Left open it would keep Lucene's lock on the shard, so this
                // process could not open it again.
                closeAfterFailedOpen(indexWriter, directory, e);
                throw e;
            }
            LOGGER.debug("Marking shard writer as open. {}", this);
            open.set(true);
            final AtomicInteger documentCount = new AtomicInteger(numDocs);

            if (indexShard.getDocumentCount() != numDocs) {
                LOGGER.error(() ->
                        "Mismatch document count. Index says "
                        + numDocs
                        + " DB says "
                        + indexShard.getDocumentCount()
                        + " "
                        + this);
            }

            this.directory = directory;
            this.indexWriter = indexWriter;
            this.documentCount = documentCount;
        } catch (final LockObtainFailedException e) {
            throw new UncheckedLockObtainException(e);
        } catch (final IOException e) {
            if (hasCause(e, IndexFormatTooNewException.class)) {
                // Written by a newer version of Stroom, e.g. on another node of a cluster being upgraded, which
                // can read it.
                throw new ShardBrokenException("Unable to open index shard " + indexShard.getId()
                                               + " as it was written by a newer version: " + e.getMessage(), e);
            }
            final Throwable corruption = findCorruption(e);
            if (corruption != null) {
                // Lucene found the index itself to be unusable, which no node can put right.
                throw new ShardCorruptException("Unable to open index shard " + indexShard.getId() + ": "
                                                + corruption.getMessage(), e);
            }
            // E.g. a disk that is failing, which is no fault of the shard's.
            throw new UncheckedIOException(e);
        }
    }

    // Lucene found the index corrupt as it was written to, but a read that failed for a moment, e.g. of a
    // network volume, looks the same, and a shard marked as corrupt is never written to again. So once the
    // writer has closed, the shard's files are read again, and the shard is taken to be corrupt only if that
    // finds it so too.
    private void checkCorruptionAgain() {
        final Throwable corruption = findCorruption(indexWriter.getTragicException());
        if (corruption != null) {
            final SecondLook look = lookAgain(dir, fileCalls);
            secondLook = look;
            if (!look.read()) {
                LOGGER.warn(() -> LogUtil.message("Index shard {} was found to be corrupt as it was written to, "
                                                  + "but could not be read again, so it is neither marked as "
                                                  + "corrupt nor cleared: {}", indexShardId,
                        corruption.getMessage()));
            } else if (look.corruptReason() == null) {
                LOGGER.warn(() -> LogUtil.message("Index shard {} was found to be corrupt as it was written to, "
                                                  + "but not when it was read again, so it is not marked as "
                                                  + "corrupt: {}", indexShardId, corruption.getMessage()));
            }
        }
    }

    /// Reads every file of the index in a directory, checking their checksums, as one way of finding whether
    /// it is corrupt. The index must have no writer open.
    ///
    /// @param dir       The directory of the index.
    /// @param fileCalls Where each read is recorded while in flight, so that a read that hangs is seen.
    /// @return Why the index is corrupt, or null if it was not found to be, or if it could not be read for
    /// another reason, e.g. a failing disk, which is no fault of the index.
    static String findCorruptionAgain(final Path dir, final FileCalls fileCalls) {
        return lookAgain(dir, fileCalls).corruptReason();
    }

    /// Reads every file of the index in a directory, checking their checksums, as one way of finding whether
    /// it is corrupt. The index must have no writer open.
    ///
    /// @param dir       The directory of the index.
    /// @param fileCalls Where each read is recorded while in flight, so that a read that hangs is seen.
    /// @return Whether the files could be read, and if so why the index is corrupt, if it is.
    static SecondLook lookAgain(final Path dir, final FileCalls fileCalls) {
        try (final Directory checkDirectory = UninterruptibleFSDirectory.open(
                dir, LuceneLockFactory.get(), fileCalls);
                final CheckIndex checkIndex = new CheckIndex(checkDirectory)) {
            checkIndex.setLevel(CheckIndex.Level.MIN_LEVEL_FOR_CHECKSUM_CHECKS);
            // Throws the first failure, rather than report every failure as a fault of the index, so that a
            // read that fails, e.g. of a failing disk, is told from corruption below.
            checkIndex.setFailFast(true);
            // Read on this thread, where its file calls are timed with the slot's work.
            checkIndex.setThreadCount(1);
            final CheckIndex.Status status = checkIndex.checkIndex();
            return new SecondLook(true, status.clean
                    ? null
                    : "The checksums of its files do not match");
        } catch (final IOException | RuntimeException e) {
            final Throwable corruption = findCorruption(e);
            if (corruption != null) {
                return new SecondLook(true, corruption.getMessage());
            }
            LOGGER.error(() -> LogUtil.message("Unable to check index {} for corruption: {}",
                    dir, LogUtil.exceptionMessage(e)), e);
            // Neither corrupt nor cleared: what was found as it was written to is looked for again at the
            // next open, if found again then.
            return new SecondLook(false, null);
        }
    }

    // Closes what a constructor that failed part way had opened, without committing, adding any failure to the
    // one that stopped it.
    private static void closeAfterFailedOpen(final IndexWriter indexWriter,
                                             final Directory directory,
                                             final Throwable failure) {
        if (indexWriter != null) {
            try {
                indexWriter.rollback();
            } catch (final IOException | RuntimeException e) {
                failure.addSuppressed(e);
            }
        }
        try {
            directory.close();
        } catch (final IOException | RuntimeException e) {
            failure.addSuppressed(e);
        }
    }

    // The exception that says an index is corrupt, or of a format too old for Lucene to read, if it is that or
    // one of its causes. Other IO exceptions, e.g. of a failing disk, are no fault of the index.
    private static Throwable findCorruption(final Throwable e) {
        Throwable cause = e;
        while (cause != null) {
            if (cause instanceof CorruptIndexException || cause instanceof IndexFormatTooOldException) {
                return cause;
            }
            cause = cause.getCause();
        }
        return null;
    }

    private static boolean hasCause(final Throwable e, final Class<? extends Throwable> type) {
        Throwable cause = e;
        while (cause != null) {
            if (type.isInstance(cause)) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    @Override
    public void addDocument(final IndexDocument indexDocument) throws IndexException {
        final Document document = new Document();
        for (final FieldValue fieldValue : indexDocument.getValues()) {
            final IndexField indexField = fieldValue.field();
            if (IndexConstants.isInternalFieldName(indexField.getFldName())) {
                // Reserved for the internal fields added below, whose type a value of its own would clash with.
                LOGGER.debug(() -> "Ignoring a value for the reserved field " + indexField.getFldName());
                continue;
            }

            // Ensure analyzer is present.
            fieldAnalyzers.computeIfAbsent(indexField.getFldName(), k -> {
                LOGGER.debug(() ->
                        "Adding field analyser for: " + indexField.getFldName() + " " + this);
                // Add the field analyser.
                return AnalyzerFactory.create(indexField.getAnalyzerType(), indexField.isCaseSensitive());
            });

            final Collection<Field> fields = fieldFactory.create(fieldValue);

            // Add the fields to the document.
            for (final Field field : fields) {
                document.add(field);
            }
        }
        if (!document.getFields().isEmpty()) {
            if (indexDocument.getTaskId() != null) {
                // Indexed only, so a purge can find what the task indexed, but searches can't see them.
                document.add(new LongPoint(IndexConstants.INTERNAL_STREAM_ID, indexDocument.getStreamId()));
                document.add(new LongPoint(IndexConstants.INTERNAL_TASK_ID, indexDocument.getTaskId()));
            }
            addDocument(document);
        }
    }

    private void addDocument(final Document document) throws IndexException {
        if (leaseLost || !leaseHeld.getAsBoolean()) {
            // Another node may be about to write to the shard, so this writer must add nothing more to it.
            throw new IndexException("Unable to add to index shard " + indexShardId
                                     + " as this node no longer holds the lease on it");
        }
        try {
            // An Exception might be thrown here if the index
            // has been deleted. If this happens log the error
            // and return false so that the pool can return a
            // new index to add documents to.
            try {
                if (documentCount.getAndIncrement() >= maxDocumentCount) {
                    throw new ShardFullException("Shard is full");
                }

                final Instant startTime = Instant.now();
                withoutPendingInterrupt(() -> indexWriter.addDocument(document));

                if (!slowIndexWriteWarningThreshold.isZero()) {
                    final Duration duration = Duration.between(startTime, Instant.now());

                    if (duration.compareTo(slowIndexWriteWarningThreshold.getDuration()) > 0) {
                        LOGGER.warn(() ->
                                "addDocument() - "
                                + this
                                + " took "
                                + duration
                                + " (Warning threshold: "
                                + slowIndexWriteWarningThreshold
                                + ". Configure this with property"
                                + " stroom.index.writer.slowIndexWriteWarningThreshold)");
                    }
                }
            } catch (final IOException | RuntimeException e) {
                // Nothing was added.
                documentCount.decrementAndGet();
                throw e;
            }
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void setMaxDocumentCount(final int maxDocumentCount) {
        this.maxDocumentCount = maxDocumentCount;
    }

    @Override
    public synchronized void flush() {
        if (open.get()) {
            // Record commit start time.
            final long startTime = System.currentTimeMillis();
            LOGGER.debug(() -> "Starting flush " + this);

            try {
                final boolean committed = withoutPendingInterrupt(() -> commit("commit"));
                if (committed) {
                    // Only once committed, as the count includes every document added so far.
                    updateShardInfo(startTime);
                }
                // Not committed if the lease had gone, when the documents were given up with the writer.
                lastFlushFailed = !committed;
            } catch (final IOException | RuntimeException e) {
                // Nothing is recorded, as the shard holds no more than it did at the last commit.
                lastFlushFailed = true;
                LOGGER.error(buildErrorMessage("Error while committing writer.", e), e);
            }

            LOGGER.debug(() ->
                    "Finished flush in " +
                    ModelStringUtil.formatDurationString(System.currentTimeMillis() - startTime) +
                    ") " + this);
        }
    }

    // Commits in two steps. The first writes and syncs the files, which can be slow. The second makes the
    // commit visible and is quick. The lease is checked between the two, so that a commit never becomes
    // visible long after the lease was last known to be held. Returns false if the lease had gone, when
    // the writer has been rolled back and closed.
    private boolean commit(final String action) throws IOException {
        final Runnable afterCommit = beforeCommit();
        if (prepareCommit()) {
            indexWriter.commit();
            if (documentsDeleted) {
                documentsDeleted = false;
                documentCount.set(indexWriter.getDocStats().numDocs);
            }
            afterCommit.run();
            return true;
        } else {
            abandon(action);
            return false;
        }
    }

    // The first step of a commit. Returns false if the lease was not held, or was lost while the files
    // were being written. Lucene is stopped from changing files as soon as the lease has gone, so losing it
    // part way through shows up as a failure to write. Once the lease has been seen to be gone, the writer
    // never writes again, even if a late renewal makes it look held once more.
    private boolean prepareCommit() throws IOException {
        if (leaseLost || !leaseHeld.getAsBoolean()) {
            leaseLost = true;
            return false;
        }
        try {
            indexWriter.prepareCommit();
        } catch (final IOException | RuntimeException e) {
            if (leaseHeld.getAsBoolean()) {
                throw e;
            }
            LOGGER.debug(() -> LogUtil.message("Index shard {} not committed: {}", indexShardId, e.getMessage()), e);
            leaseLost = true;
            return false;
        }
        if (!leaseHeld.getAsBoolean()) {
            leaseLost = true;
            return false;
        }
        return true;
    }

    // Notes what the commit about to be made will make safe. A failure to note it leaves it to a later commit.
    private Runnable beforeCommit() {
        final IndexShardCommitListener listener = commitListener;
        if (listener != null) {
            try {
                final Runnable afterCommit = listener.beforeCommit();
                return () -> {
                    try {
                        afterCommit.run();
                    } catch (final RuntimeException e) {
                        // Left for a later commit, or the close, to record.
                        LOGGER.error(buildErrorMessage("Error recording what a commit made safe.", e), e);
                    }
                };
            } catch (final RuntimeException e) {
                LOGGER.error(buildErrorMessage("Error noting what a commit will make safe.", e), e);
            }
        }
        return () -> {
        };
    }

    @Override
    public void deleteTaskDocuments(final long streamId, final long taskId) throws IndexException {
        if (leaseLost || !leaseHeld.getAsBoolean()) {
            throw new IndexException("Unable to delete documents from index shard " + indexShardId
                                     + " as this node no longer holds the lease on it");
        }
        if (!open.get()) {
            throw new IndexException("Unable to delete documents from index shard " + indexShardId
                                     + " as its writer is closed");
        }
        try {
            final Query query = new BooleanQuery.Builder()
                    .add(LongPoint.newExactQuery(IndexConstants.INTERNAL_STREAM_ID, streamId), Occur.FILTER)
                    .add(LongPoint.newExactQuery(IndexConstants.INTERNAL_TASK_ID, taskId), Occur.FILTER)
                    .build();
            withoutPendingInterrupt(() -> indexWriter.deleteDocuments(query));
            documentsDeleted = true;
        } catch (final IOException | RuntimeException e) {
            throw new IndexException("Unable to delete the documents of processor task " + taskId
                                     + " from index shard " + indexShardId + ": " + e.getMessage(), e);
        }
    }

    // Runs a call to Lucene with no interrupt pending, giving any back afterwards. The writer's files are safe
    // from interrupts, but Lucene also waits in some calls, e.g. when adds stall behind a flush, and an
    // interrupt that is already pending would stop the wait with an error. One that arrives during the call
    // can still stop a wait, which fails the call but leaves the writer open.
    private static <T> T withoutPendingInterrupt(final IOSupplier<T> call) throws IOException {
        final boolean interrupted = Thread.interrupted();
        try {
            return call.get();
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public String getWriterId() {
        return writerId;
    }

    @Override
    public void setWriterId(final String writerId) {
        this.writerId = writerId;
    }

    @Override
    public void setCommitListener(final IndexShardCommitListener commitListener) {
        this.commitListener = commitListener;
    }

    @Override
    public boolean isClosedCleanly() {
        return closedCleanly;
    }

    @Override
    public boolean isUnusable() {
        return leaseLost || !open.get() || !indexWriter.isOpen();
    }

    @Override
    public boolean isLeaseLost() {
        return leaseLost || !leaseHeld.getAsBoolean();
    }

    @Override
    public boolean isLastFlushFailed() {
        return lastFlushFailed;
    }

    @Override
    public String getCorruptReason() {
        final IndexWriter writer = indexWriter;
        return writer == null
                ? null
                : corruptReason(secondLook, writer.getTragicException());
    }

    @Override
    public String getClearedCorruption() {
        final IndexWriter writer = indexWriter;
        return writer == null
                ? null
                : clearedCorruption(secondLook, writer.getTragicException());
    }

    /// Why a shard is corrupt, from what broke its writer and what a second look at its files found.
    ///
    /// @param look   What the second look found, or null if none has been taken.
    /// @param tragic What broke the writer, or null if nothing did.
    /// @return Why the shard is corrupt, or null if it is not. Only once a second look that read the files found
    /// the corruption too, or before one has been taken.
    static String corruptReason(final SecondLook look, final Throwable tragic) {
        if (look != null && look.corruptReason() == null) {
            return null;
        }
        return messageOf(findCorruption(tragic));
    }

    /// The corruption that broke a shard's writer, which a second look at its files did not find.
    ///
    /// @param look   What the second look found, or null if none has been taken.
    /// @param tragic What broke the writer, or null if nothing did.
    /// @return The corruption that was cleared, or null if none was. Only once a second look read the files and
    /// did not find it, not when it could not read them.
    static String clearedCorruption(final SecondLook look, final Throwable tragic) {
        if (look == null || !look.read() || look.corruptReason() != null) {
            return null;
        }
        return messageOf(findCorruption(tragic));
    }

    private static String messageOf(final Throwable e) {
        return e == null
                ? null
                : e.getMessage();
    }

    @Override
    public boolean isBrokenBy(final Throwable e) {
        // Lucene throws the exception that broke its writer from the call that broke it. Later calls throw an
        // exception of their own that only has it as the cause.
        // An IO exception is thrown wrapped.
        final Throwable thrown = e instanceof UncheckedIOException
                ? e.getCause()
                : e;
        return thrown != null && thrown == indexWriter.getTragicException();
    }

    @Override
    public boolean isFieldTypeClash(final Throwable e) {
        // Lucene refuses a field whose type differs from the one the shard has for it, whether in committed
        // segments ("cannot change ...") or in documents not yet flushed ("Inconsistency of field data
        // structures across documents ..."). Deleted documents leave their field types behind.
        if (!(e instanceof IllegalArgumentException) || e.getMessage() == null) {
            return false;
        }
        final String message = e.getMessage();
        return message.startsWith("cannot change ")
               || message.startsWith("Inconsistency of field data structures across documents");
    }

    @Override
    public synchronized void close() {
        if (open.get()) {
            // Record close start time.
            final long startTime = System.currentTimeMillis();
            LOGGER.debug(() -> "Starting close " + this);

            boolean interrupted = false;
            try {
                // Perform close.
                // No document is being added, as the writer's shard slot closes it only once every use has
                // ended. Any interrupt is cleared, as it would make the close fail and lose documents.
                interrupted = Thread.interrupted();

                try {
                    // Commit in two steps as when flushing, with the lease checked again after the slow
                    // one, so that the commit never becomes visible long after the lease was last known to
                    // be held.
                    final boolean held = leaseHeld.getAsBoolean() && prepareCommit();
                    if (held) {
                        // Lucene refuses to close with a commit prepared but not finished.
                        indexWriter.commit();
                        if (documentsDeleted) {
                            // So that the count recorded as the shard closes follows what was purged.
                            documentsDeleted = false;
                            documentCount.set(indexWriter.getDocStats().numDocs);
                        }
                        indexWriter.close();
                        closedCleanly = true;
                    } else {
                        discardUncommitted("close");
                    }
                } catch (final IOException | RuntimeException e) {
                    LOGGER.error(e::getMessage, e);
                    rollBackAfterFailedClose();
                } finally {
                    try {
                        if (directory != null) {
                            directory.close();
                        }
                    } catch (final IOException | RuntimeException e) {
                        LOGGER.error(buildErrorMessage("Error closing directory.", e), e);
                    }

                    open.set(false);
                }
                checkCorruptionAgain();

            } catch (final RuntimeException e) {
                LOGGER.error(buildErrorMessage("Error closing shard writer.", e), e);
            } finally {
                // Update the shard info
                updateShardInfo(startTime);
                if (interrupted) {
                    // The close is done, so give the caller back its interrupt.
                    Thread.currentThread().interrupt();
                }
            }

            LOGGER.debug(() -> "Finished close in " +
                               ModelStringUtil.formatDurationString((System.currentTimeMillis() - startTime))
                               + ") "
                               + this);
        }
    }

    @Override
    public synchronized void rollback() {
        if (open.get()) {
            final long startTime = System.currentTimeMillis();
            LOGGER.debug(() -> "Rolling back " + this);
            // Any interrupt is cleared, as it would make the rollback fail and leave Lucene's lock held.
            final boolean interrupted = Thread.interrupted();
            try {
                if (!leaseHeld.getAsBoolean()) {
                    // The directory refuses the rollback's deletes once the lease isn't held, as a close does.
                    discardUncommitted("roll back");
                } else {
                    final int documentCountBefore = documentCount.get();
                    final int committedDocumentCount = rollBack(false);
                    LOGGER.info(() -> LogUtil.message("Rolled back index shard {}, discarding about {} documents "
                                                      + "that had not been committed",
                            indexShardId, Math.max(0, documentCountBefore - committedDocumentCount)));
                }
            } catch (final IOException | RuntimeException e) {
                LOGGER.error(buildErrorMessage("Error rolling back writer.", e), e);
            } finally {
                try {
                    if (directory != null) {
                        directory.close();
                    }
                } catch (final IOException | RuntimeException e) {
                    LOGGER.error(buildErrorMessage("Error closing directory.", e), e);
                } finally {
                    open.set(false);
                    // A writer that found the shard corrupt reads its files again, as at a close (D3).
                    try {
                        checkCorruptionAgain();
                    } catch (final RuntimeException e) {
                        LOGGER.error(buildErrorMessage("Error checking the shard for corruption.", e), e);
                    }
                    updateShardInfo(startTime);
                    if (interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
        }
    }

    // Stops this writer being used once the lease on its shard is no longer held. Whatever it has not
    // committed is discarded, as another node may by now be writing to the shard.
    private void abandon(final String action) throws IOException {
        try {
            discardUncommitted(action);
        } finally {
            try {
                if (directory != null) {
                    directory.close();
                }
            } finally {
                open.set(false);
            }
        }
    }

    private void discardUncommitted(final String action) throws IOException {
        leaseLost = true;
        final int documentCountBefore = documentCount.get();
        // Rolling back also closes the Lucene writer. It would delete every file in the shard that this
        // writer does not know about, which may now include files written by another node. The directory
        // stops it, so if there is anything it wants to delete it fails, having still closed the writer.
        // The files this writer leaves behind are removed by the next writer to open the shard.
        final int committedDocumentCount = rollBack(true);
        LOGGER.error(() -> LogUtil.message("Unable to {} index shard {} as this node no longer holds the lease "
                                           + "on it. Discarded about {} documents that had not been committed. {}",
                action, indexShardId, Math.max(0, documentCountBefore - committedDocumentCount), this));
    }

    // Has Lucene let go of the shard when it could not be closed normally. Until it does it keeps its lock,
    // and this process can't open the shard again. Does nothing if Lucene has already closed its writer.
    private void rollBackAfterFailedClose() {
        try {
            rollBack(false);
        } catch (final IOException | RuntimeException e) {
            LOGGER.error(buildErrorMessage("Error rolling back writer.", e), e);
        }
    }

    // Discards whatever has not been committed and closes the Lucene writer. Returns the number of documents
    // that are left in the shard. A rollback is expected to fail once the lease has gone, as the directory
    // then refuses to delete anything.
    private int rollBack(final boolean failureExpected) throws IOException {
        try {
            indexWriter.rollback();
        } catch (final IOException | RuntimeException e) {
            if (failureExpected) {
                LOGGER.debug(() -> LogUtil.message("Index shard {} left as it is: {}", indexShardId,
                        e.getMessage()), e);
            } else {
                LOGGER.error(buildErrorMessage("Error rolling back writer.", e), e);
            }
        }
        final int committedDocumentCount = countCommittedDocuments();
        documentCount.set(committedDocumentCount);
        return committedDocumentCount;
    }

    // What is really in the shard, read from its latest commit.
    private int countCommittedDocuments() throws IOException {
        try (final DirectoryReader reader = DirectoryReader.open(directory)) {
            return reader.numDocs();
        } catch (final IndexNotFoundException e) {
            // Nothing was ever committed.
            return 0;
        }
    }

    @Override
    public void setLeaseCheck(final String leaseInstanceId, final BooleanSupplier leaseHeld) {
        this.leaseInstanceId = Objects.requireNonNull(leaseInstanceId);
        this.leaseHeld = Objects.requireNonNull(leaseHeld);
    }

    @Override
    public boolean hasReplacedCommits() {
        return replacedCommitsPolicy != null && replacedCommitsPolicy.getRetainedCommitCount() > 0;
    }

    @Override
    public synchronized void pruneReplacedCommits() {
        if (open.get() && replacedCommitsPolicy != null) {
            try {
                replacedCommitsPolicy.expireAll();
                // Makes Lucene ask the policy again which commits to keep.
                indexWriter.deleteUnusedFiles();
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    private synchronized void updateShardInfo(final long startTime) {
        if (leaseLost) {
            // The shard's row is no longer this node's to change. Otherwise the database only changes it if
            // this process still holds the lease, as the lease may have gone meanwhile.
            return;
        }
        try {
            // If the index is closed we can be sure no additional documents were added successfully.
            final Integer lastDocumentCount = documentCount.get();

            // Record when commit completed so we know how fresh the index
            // is for searching purposes.
            final Long lastCommitMs = System.currentTimeMillis();

            // Find out how many docs were committed and how long it took.
            final long timeNow = System.currentTimeMillis();
            final Long lastCommitDurationMs = (timeNow - startTime);

            // Update the size of the index.
            final Long fileSize = calcFileSize();

            update(indexShardId, lastDocumentCount, lastCommitDurationMs, lastCommitMs, fileSize);
        } catch (final RuntimeException e) {
            LOGGER.error(buildErrorMessage("Error updating shard info.", e), e);
        }
    }

    private Long calcFileSize() {
        Long fileSize = null;
        try {
            if (dir != null) {
                final AtomicLong totalSize = new AtomicLong();
                // Timed like the directory's own calls, as it runs after each commit.
                try (final InFlight ignored = fileCalls.begin(false);
                        final DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
                    stream.forEach(file -> {
                        try {
                            totalSize.getAndAdd(Files.size(file));
                        } catch (final IOException e) {
                            LOGGER.trace(buildErrorMessage("IO error getting file size.", e), e);
                        }
                    });
                } catch (final IOException e) {
                    LOGGER.trace(buildErrorMessage("IO error getting file sizes.", e), e);
                }
                fileSize = totalSize.get();
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(buildErrorMessage("Error calculating file sizes.", e), e);
        }
        return fileSize;
    }

    //    @Override
    public IndexWriter getWriter() {
        return indexWriter;
    }

    @Override
    public int getDocumentCount() {
        return documentCount.get();
    }

    private void update(final long indexShardId,
                        final Integer documentCount,
                        final Long commitDurationMs,
                        final Long commitMs,
                        final Long fileSize) {
        if (indexShardDao != null) {
            // Output some debug so we know how long commits are taking.
            LOGGER.debug(() -> String.format("Documents written %s (%s)",
                    documentCount,
                    ModelStringUtil.formatDurationString(commitDurationMs)));
            indexShardDao.update(indexShardId, documentCount, commitDurationMs, commitMs, fileSize, leaseInstanceId);
        }
    }

    @Override
    public long getIndexShardId() {
        return indexShardId;
    }

    @Override
    public long getCreationTime() {
        return creationTime;
    }

    @Override
    public String toString() {
        return "(id=" + indexShardId + ")";
    }

    private String buildErrorMessage(final String message,
                                     final Throwable throwable) {
        return message
               + " "
               + NullSafe.getOrElse(throwable, Throwable::getMessage, "null")
               + " "
               + this;
    }


    // --------------------------------------------------------------------------------


    /// What a second look at a shard's files found.
    ///
    /// @param read          True if the files could be read, false if not, e.g. as a disk is failing.
    /// @param corruptReason Why the index is corrupt, or null if it was not found to be, or could not be read.
    record SecondLook(boolean read, String corruptReason) {

    }
}
