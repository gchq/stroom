/*
 * Copyright 2025 Crown Copyright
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

package stroom.planb.impl.data.shard;

import stroom.bytebuffer.impl6.ByteBufferFactory;
import stroom.bytebuffer.impl6.ByteBuffers;
import stroom.planb.impl.PlanBConfig;
import stroom.planb.impl.PlanBConstants;
import stroom.planb.impl.PlanBPaths;
import stroom.planb.impl.dao.Db;
import stroom.planb.impl.dao.PlanBDb;
import stroom.planb.impl.dao.PlanBEnv.Usage;
import stroom.planb.shared.AbstractPlanBSettings;
import stroom.planb.shared.DurationSetting;
import stroom.planb.shared.HasCondenseSettings;
import stroom.planb.shared.PlanBDocument;
import stroom.planb.shared.RetentionSettings;
import stroom.util.concurrent.UncheckedInterruptedException;
import stroom.util.io.FileUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.ModelStringUtil;
import stroom.util.shared.NullSafe;
import stroom.util.time.SimpleDurationUtil;

import jakarta.inject.Provider;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Function;

public abstract class AbstractStoreShard implements Shard {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(AbstractStoreShard.class);

    private static final String COMPACTED_DIR_NAME = "compacted";

    protected final ByteBuffers byteBuffers;
    protected final ByteBufferFactory byteBufferFactory;
    protected final Provider<PlanBConfig> configProvider;
    protected final Path shardDir;
    protected final int shardIndex;

    protected final ReadWriteLock readWriteLock = new ReentrantReadWriteLock();
    protected final Lock readLock = readWriteLock.readLock();
    protected final Lock exclusiveReadLock = readWriteLock.writeLock();
    protected final Lock writeLock = new ReentrantLock();

    protected final PlanBDocument doc;
    protected volatile Db<?, ?> db;
    protected volatile Instant lastWriteTime;
    protected volatile Instant lastAccessTime;

    /**
     * Places the shard in {@code <shardDir>/<uuid>} and opens it. Used by subclasses whose local
     * directory is the doc's own, one per node.
     */
    protected AbstractStoreShard(final ByteBuffers byteBuffers,
                       final ByteBufferFactory byteBufferFactory,
                       final Provider<PlanBConfig> configProvider,
                       final PlanBPaths planBPaths,
                       final PlanBDocument doc) {
        this(byteBuffers, byteBufferFactory, configProvider, doc, -1,
                planBPaths.getShardDir().resolve(doc.getUuid()), true);
    }

    /**
     * Constructor taking a fully-resolved local {@code shardDir}, optionally deferring the open so the
     * caller can copy {@code data.mdb} in first — a read-only LMDB env cannot open an absent one.
     *
     * <p>Callers must give each concurrently-open shard its own directory. LMDB's {@code lock.mdb}
     * holds {@code PTHREAD_MUTEX_ROBUST | PTHREAD_PROCESS_SHARED} mutexes, and glibc records their
     * mmap'd address in the owning thread's {@code robust_list}. If two {@code mdb_env_open} calls
     * share one {@code lock.mdb}, the second remaps the file at a different address while the first
     * env's address is still on the list, and the next {@code pthread_mutex_lock} updates a stale,
     * now-unmapped entry and crashes with {@code SIGSEGV / SEGV_MAPERR}. Hence {@code HoldingShard}
     * works under {@code mergingDir}, and {@code ArchiveStoreShard} adds a per-instance generation
     * subdir so an idle-evicted instance and its replacement never overlap.
     */
    protected AbstractStoreShard(final ByteBuffers byteBuffers,
                       final ByteBufferFactory byteBufferFactory,
                       final Provider<PlanBConfig> configProvider,
                       final PlanBDocument doc,
                       final int shardIndex,
                       final Path resolvedShardDir,
                       final boolean openNow) {
        this.byteBuffers = byteBuffers;
        this.byteBufferFactory = byteBufferFactory;
        this.configProvider = configProvider;
        this.doc = doc;
        this.shardIndex = shardIndex;
        lastWriteTime = Instant.now();
        lastAccessTime = Instant.now();
        this.shardDir = resolvedShardDir;
        try {
            Files.createDirectories(shardDir);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        if (openNow) {
            open();
        }
    }

    /** Whether the LMDB env should be opened read-only. Overridden by read-only shards. */
    protected boolean isReadOnly() {
        return false;
    }

    /**
     * Whether to open the store's secondary indexes — those only sorted or filtered queries read. They cost
     * a write per indexed record, so a shard that only accumulates and gets merged or published overrides
     * this to {@code false} and neither builds nor maintains them.
     */
    protected boolean withSecondaryIndexes() {
        return true;
    }

    @Override
    public boolean isIdle() {
        // Store shards are long-lived and don't need idle cleanup.
        return false;
    }

    @Override
    public boolean delete() {
        try {
            writeLock.lockInterruptibly();
            try {
                if (exclusiveReadLock.tryLock()) {
                    try {
                        LOGGER.info(() -> "Deleting data for: " + doc);
                        closeDb();
                        FileUtil.deleteDir(shardDir);
                        return true;
                    } finally {
                        exclusiveReadLock.unlock();
                    }
                } else {
                    return false;
                }
            } finally {
                writeLock.unlock();
            }
        } catch (final InterruptedException e) {
            throw UncheckedInterruptedException.create(e);
        }
    }

    /**
     * Closes the env and deletes the local copy, but only if no reader is inside {@link #get} and no
     * writer holds the shard. Returns false and leaves the shard untouched otherwise, so the caller can
     * come back on a later cycle.
     *
     * <p>Used to close an instance that has been replaced in the shard map and is no longer reachable by
     * new readers. Unlike {@link #evict()} this never waits: a reader may hold the shard for as long as
     * its work takes, and blocking here would hand that wait to whoever is doing the cleanup.
     */
    public boolean closeIfUnused() {
        if (!writeLock.tryLock()) {
            return false;
        }
        try {
            if (!exclusiveReadLock.tryLock()) {
                return false;
            }
            try {
                LOGGER.debug(() -> "Closing replaced local shard for: " + doc.asDocRef()
                        + " (shardIndex: " + shardIndex + ")");
                closeDb();
                FileUtil.deleteDir(shardDir);
                return true;
            } finally {
                exclusiveReadLock.unlock();
            }
        } finally {
            writeLock.unlock();
        }
    }

    /** Called after a successful mutation while holding the write lock; subclasses may override. */
    protected void afterMutation() {
    }

    @Override
    public void merge(final Path sourceDir) {
        try {
            writeLock.lockInterruptibly();
            try {
                requireDb().merge(sourceDir);
                lastWriteTime = Instant.now();
                afterMutation();
            } finally {
                writeLock.unlock();
            }
        } catch (final InterruptedException e) {
            throw UncheckedInterruptedException.create(e);
        }
    }

    public void mergeComplete() {
        try {
            writeLock.lockInterruptibly();
            try {
                db.mergeComplete();
                lastWriteTime = Instant.now();
            } finally {
                writeLock.unlock();
            }
        } catch (final InterruptedException e) {
            throw UncheckedInterruptedException.create(e);
        }
    }

    @Override
    public long runRetention(final PlanBDocument doc) {
        long result = 0;

        // Find out how old data needs to be before we delete it.
        final RetentionSettings retention = getRetentionSettings(doc);
        final boolean useStateTime = NullSafe.getOrElse(retention, RetentionSettings::getUseStateTime, false);

        final Instant deleteBefore;
        if (retention != null && retention.isEnabled()) {
            deleteBefore = SimpleDurationUtil.minus(Instant.now(), retention.getDuration());
        } else {
            deleteBefore = Instant.MIN;
        }

        // If we are condensing or deleting data then do so.
        if (deleteBefore.isAfter(Instant.MIN)) {
            try {
                writeLock.lockInterruptibly();
                try {
                    result = requireDb().runRetention(deleteBefore, useStateTime);
                    lastWriteTime = Instant.now();
                } finally {
                    writeLock.unlock();
                }
            } catch (final InterruptedException e) {
                throw UncheckedInterruptedException.create(e);
            }
        }

        if (result > 0) {
            afterMutation();
        }

        return result;
    }

    protected RetentionSettings getRetentionSettings(final PlanBDocument doc) {
        return NullSafe.get(doc, PlanBDocument::getSettings, AbstractPlanBSettings::getRetention);
    }

    @Override
    public long condense(final PlanBDocument doc) {
        long result = 0;
        // Find out how old data needs to be before we condense it.
        final DurationSetting durationSetting = getCondenseDuration(doc);

        final Instant condenseBefore;
        if (durationSetting != null && durationSetting.isEnabled()) {
            condenseBefore = SimpleDurationUtil.minus(Instant.now(), durationSetting.getDuration());
        } else {
            condenseBefore = Instant.MIN;
        }

        // If we are condensing or deleting data then do so.
        if (condenseBefore.isAfter(Instant.MIN)) {
            try {
                writeLock.lockInterruptibly();
                try {
                    result = requireDb().condense(condenseBefore);
                    lastWriteTime = Instant.now();
                } finally {
                    writeLock.unlock();
                }
            } catch (final InterruptedException e) {
                throw UncheckedInterruptedException.create(e);
            }
        }

        if (result > 0) {
            afterMutation();
        }

        return result;
    }

    protected static DurationSetting getCondenseDuration(final PlanBDocument doc) {
        if (doc.getSettings() instanceof final HasCondenseSettings hasCondenseSettings) {
            return hasCondenseSettings.getCondense();
        }
        return null;
    }

    @Override
    public long deleteOldMergeStatus(final Instant deleteBefore) {
        try {
            writeLock.lockInterruptibly();
            try {
                return requireDb().deleteOldMergeStatus(deleteBefore);
            } finally {
                writeLock.unlock();
            }
        } catch (final InterruptedException e) {
            throw UncheckedInterruptedException.create(e);
        }
    }

    @Override
    public void compact() {
        final Path dataFile = shardDir.resolve(PlanBConstants.DATA_FILE_NAME);
        final Path compactedDir = shardDir.resolve(COMPACTED_DIR_NAME);
        final Path compactedFile = compactedDir.resolve(PlanBConstants.DATA_FILE_NAME);

        // Stop all other writes during the compaction process.
        try {
            writeLock.lockInterruptibly();
            try {

                // Ensure the DB is open and won't be closed. Checked before we create the
                // compacted dir below so a closed shard doesn't leave one behind.
                final Db<?, ?> openDb = requireDb();
                try {
                    // Perform compaction.
                    LOGGER.info("Running compaction");
                    LOGGER.info(() -> "Size before compaction: " + fileSize(dataFile));
                    FileUtil.deleteDir(compactedDir);
                    Files.createDirectory(compactedDir);
                    openDb.compact(compactedDir);
                    LOGGER.info(() -> "Size after compaction: " + fileSize(compactedFile));
                } catch (final IOException e) {
                    LOGGER.error(e::getMessage, e);
                    throw new UncheckedIOException(e);
                }

                // Now we want to switch out the files atomically when nobody is reading.
                exclusiveReadLock.lockInterruptibly();
                try {
                    // Close the DB.
                    closeDb();

                    // Switch files.
                    try {
                        Files.move(
                                compactedFile,
                                dataFile,
                                StandardCopyOption.REPLACE_EXISTING,
                                StandardCopyOption.ATOMIC_MOVE);
                    } catch (final IOException e) {
                        // Log any error that happens on move, we will end up reopening the old database.
                        LOGGER.error(e::getMessage, e);
                    }

                    // Cleanup.
                    FileUtil.deleteDir(compactedDir);

                    // Open the new DB.
                    // Note that if the move above fails we will end up reopening the old database.
                    // This is expected recovery behaviour.
                    open();

                    lastWriteTime = Instant.now();
                } finally {
                    exclusiveReadLock.unlock();
                }
            } catch (final InterruptedException e) {
                throw UncheckedInterruptedException.create(e);
            } finally {
                writeLock.unlock();
            }
        } catch (final InterruptedException e) {
            throw UncheckedInterruptedException.create(e);
        }
    }

    private String fileSize(final Path file) {
        try {
            return ModelStringUtil.formatMetricByteSizeString(Files.size(file));
        } catch (final IOException e) {
            LOGGER.error(e.getMessage(), e);
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public <R> R get(final Function<Db<?, ?>, R> function) {
        try {
            readLock.lockInterruptibly();
            try {
                if (db == null) {
                    // Closed by an idle eviction between lookup and use — ShardManager retries.
                    throw new ShardClosedException();
                }
                lastAccessTime = Instant.now();
                return function.apply(db);
            } finally {
                readLock.unlock();
            }
        } catch (final InterruptedException e2) {
            throw UncheckedInterruptedException.create(e2);
        }
    }

    /**
     * Idle reclamation of the local copy: waits for in-flight readers (via {@code exclusiveReadLock}),
     * closes the env and deletes the local shard dir. Safe to block here because a replacement instance
     * uses a fresh generation dir (see the generation ctor) so there is no same-{@code lock.mdb}
     * overlap. The shared/remote store remains the source of truth, so the copy is recreated on next
     * access. Subclasses whose local dir IS the authoritative data (e.g. RestStoreShard) never reach
     * here because their {@link #isIdle()} stays false.
     */
    @Override
    public void evict() {
        try {
            writeLock.lockInterruptibly();
            try {
                exclusiveReadLock.lockInterruptibly();
                try {
                    LOGGER.info(() -> "Evicting idle local shard for: " + doc.asDocRef()
                            + " (shardIndex: " + shardIndex + ")");
                    closeDb();
                    FileUtil.deleteDir(shardDir);
                } finally {
                    exclusiveReadLock.unlock();
                }
            } finally {
                writeLock.unlock();
            }
        } catch (final InterruptedException e) {
            throw UncheckedInterruptedException.create(e);
        }
    }

    /**
     * Must only be called during construction (before the object is published) or while holding
     * {@code exclusiveReadLock}.
     */
    protected void open() {
        if (db == null) {
            if (Files.exists(shardDir)) {
                LOGGER.debug(() -> "Opening local shard for '" + doc.asDocRef() + "' (shardIndex: " + shardIndex + ")");
                db = PlanBDb.open(doc, shardDir, byteBuffers, byteBufferFactory,
                        isReadOnly(), withSecondaryIndexes());
            } else {
                final String message = "Local Plan B shard directory not found for '" + doc.asDocRef() + "'";
                LOGGER.error(() -> message);
                throw new RuntimeException(message);
            }
        }
    }

    /**
     * Must only be called while holding {@code exclusiveReadLock}.
     * <p>
     * The db is only forgotten once it has closed. lmdbjava refuses to close an env with a
     * transaction open and leaves it open, so the shard keeps it: it stays usable, a later
     * close can retry, and its files are not deleted while still mapped.
     */
    protected void closeDb() {
        if (db != null) {
            db.close();
            db = null;
        }
    }

    /**
     * Closes the LMDB environment without deleting any data files.
     * Called by {@link stroom.planb.impl.fs.SharedFileStoreMergeProcessor} when discarding a
     * transient per-cycle shard instance.
     */
    public void dispose() {
        close();
    }

    @Override
    public void close() {
        // The env must be closed whatever happens, so neither wait here is interruptible.
        // Shutdown interrupts task threads, so bailing out on interrupt would routinely
        // leave envs open with their map reserved, and a later shard could then open a
        // second env on the same dir. Unlike delete(), we wait for in-flight readers rather
        // than giving up, so the env is never closed under a live read txn — that wait is
        // exactly what makes closing safe, so it cannot be skippable. The interrupt flag is
        // restored before returning.
        lockUninterruptibly(writeLock);
        try {
            lockUninterruptibly(exclusiveReadLock);
            try {
                LOGGER.debug(() -> "Closing shard for: " + doc);
                closeDb();
            } finally {
                exclusiveReadLock.unlock();
            }
        } finally {
            writeLock.unlock();
        }
    }

    /**
     * Must be called while holding {@code readLock} or {@code writeLock}, both of which
     * exclude the paths that null the db, so it stays non-null for the rest of the
     * caller's locked section.
     */
    private Db<?, ?> requireDb() {
        final Db<?, ?> db = this.db;
        if (db == null) {
            throw new ShardClosedException();
        }
        return db;
    }

    /**
     * Acquires the lock, ignoring interrupts. {@link Lock#lock()} already does exactly that,
     * restoring the interrupt flag once it has the lock, so all this adds is a log line when
     * we actually have to wait — a holder that never lets go is then visible rather than a
     * silent block.
     * <p>
     * Deliberately not a timed {@code tryLock} retry loop: a timed acquire cancels its queue
     * node on timeout, which lets arriving readers barge past a waiting writer and can starve
     * this call indefinitely, and it throws rather than times out when the caller is already
     * interrupted, so any periodic logging it did would never fire during shutdown anyway.
     */
    private void lockUninterruptibly(final Lock lock) {
        if (!lock.tryLock()) {
            LOGGER.warn(() -> "Waiting to lock shard for: " + doc);
            lock.lock();
        }
    }

    @Override
    public PlanBDocument getDoc() {
        return doc;
    }

    public Path getShardDir() {
        return shardDir;
    }

    public int getShardIndex() {
        return shardIndex;
    }

    public Usage getUsage() {
        return withOpenDb(Db::getUsage);
    }

    private <R> R withOpenDb(final Function<Db<?, ?>, R> function) {
        try {
            readLock.lockInterruptibly();
            try {
                if (db == null) {
                    throw new ShardClosedException();
                }
                return function.apply(db);
            } finally {
                readLock.unlock();
            }
        } catch (final InterruptedException e) {
            throw UncheckedInterruptedException.create(e);
        }
    }

    @Override
    public String getInfo() {
        try {
            readLock.lockInterruptibly();
            try {
                if (db == null) {
                    throw new ShardClosedException();
                }
                lastAccessTime = Instant.now();
                return db.getInfoString();
            } finally {
                readLock.unlock();
            }
        } catch (final InterruptedException e2) {
            throw UncheckedInterruptedException.create(e2);
        }
    }
}
