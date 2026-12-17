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

package stroom.index.impl;

import stroom.node.api.NodeInfo;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.inject.Singleton;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;

/// Holds the leases this process has on index shards on shared volumes.
///
/// A node must hold a shard's lease to write to it. The lease is a few columns on the shard's row: the node
/// name, the id of the process, and an expiry time in database time. Every change to it is one conditional
/// update, so two nodes that race for a shard cannot both win. This class claims and releases leases,
/// extends them all on a timer and answers the question a writer asks before it adds a document or commits:
/// does this process still hold the lease?
///
/// That question is answered without asking the database, from the time of the last renewal that succeeded
/// on this process's own monotonic clock. The answer becomes no some while before the lease would expire,
/// so that a writer stops before another node could have taken the shard over. If a renewal finds that a
/// lease has gone, the handler given to [#setLostLeaseHandler(LongConsumer)] is told, so the writer can be
/// closed without committing.
///
/// Shards on local volumes have no lease. Only their volume's node can reach them.
@Singleton
public class IndexShardLeases {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(IndexShardLeases.class);

    // The share of the lease duration for which a lease is trusted after it was last renewed. The rest is
    // the margin in which a writer has stopped but the lease has not yet expired.
    private static final double USABLE_FRACTION = 0.75;

    private final IndexShardDao indexShardDao;
    private final NodeInfo nodeInfo;
    private final Provider<IndexWriterConfig> indexWriterConfigProvider;
    private final LongSupplier nanoClock;
    private final LongSupplier millisClock;
    // Made anew each time the process starts, so a lease held by an earlier process on this node is not
    // mistaken for one held by this process.
    private final String instanceId = UUID.randomUUID().toString();
    // When each lease was last known to be held.
    private final Map<Long, Renewal> lastRenewed = new ConcurrentHashMap<>();
    // The shards whose leases are being given up, which a renewal meanwhile must not take for lost.
    private final Set<Long> releasing = ConcurrentHashMap.newKeySet();

    // Guards only the start and stop of the renewal timer. Claims and releases need no lock, as each shard's
    // slot makes them one at a time (D8).
    private final Object renewalLock = new Object();

    private volatile LongConsumer lostLeaseHandler = shardId -> {
    };
    private ScheduledExecutorService renewalExecutor;
    private volatile boolean warnedOfInterval;

    /// Creates the lease holder with the system's clocks.
    ///
    /// @param indexShardDao             Reads and writes the lease columns.
    /// @param nodeInfo                  Names this node.
    /// @param indexWriterConfigProvider Supplies the lease duration and renewal interval.
    @Inject
    IndexShardLeases(final IndexShardDao indexShardDao,
                     final NodeInfo nodeInfo,
                     final Provider<IndexWriterConfig> indexWriterConfigProvider) {
        this(indexShardDao, nodeInfo, indexWriterConfigProvider, System::nanoTime, System::currentTimeMillis);
    }

    /// Creates the lease holder with given clocks.
    ///
    /// @param indexShardDao             Reads and writes the lease columns.
    /// @param nodeInfo                  Names this node.
    /// @param indexWriterConfigProvider Supplies the lease duration and renewal interval.
    /// @param nanoClock                 A monotonic clock in nanoseconds.
    /// @param millisClock               The time of day in milliseconds, which unlike the monotonic clock
    ///                                  moves on while the host is suspended.
    IndexShardLeases(final IndexShardDao indexShardDao,
                     final NodeInfo nodeInfo,
                     final Provider<IndexWriterConfig> indexWriterConfigProvider,
                     final LongSupplier nanoClock,
                     final LongSupplier millisClock) {
        this.indexShardDao = indexShardDao;
        this.nodeInfo = nodeInfo;
        this.indexWriterConfigProvider = indexWriterConfigProvider;
        this.nanoClock = nanoClock;
        this.millisClock = millisClock;
    }

    /// Gets the id of this process, which is what tells its leases from any other's.
    ///
    /// @return The id.
    public String getInstanceId() {
        return instanceId;
    }

    /// Sets what is told when a renewal finds that a lease this process held has gone.
    ///
    /// @param lostLeaseHandler Given the id of the shard. It must stop the shard being written to.
    public void setLostLeaseHandler(final LongConsumer lostLeaseHandler) {
        this.lostLeaseHandler = lostLeaseHandler;
    }

    /// Tries to claim the lease on a shard, which also marks the shard as opening and makes this node the
    /// shard's node. The shard's node is what tells a node restarting that a lease is one its earlier process
    /// left, so a lease is never held under another node's name.
    ///
    /// @param shardId The id of the shard, which must be on a shared volume.
    /// @return True if this process now holds the lease. False if the shard is not closed or another
    /// process holds its lease.
    public boolean claim(final long shardId) {
        final boolean claimed = claim(shardId, indexShardDao::claimLease);
        LOGGER.debug("claim() - shardId: {}, claimed: {}", shardId, claimed);
        return claimed;
    }

    /// Tries to claim the lease on a closed shard to prune its replaced commits, which leaves the shard marked
    /// as closed and makes this node the shard's node. To other nodes it is a lease like any other: they
    /// neither open nor prune the shard while it is held. Given up with [#release(long, Long)].
    ///
    /// @param shardId The id of the shard, which must be on a shared volume.
    /// @return True if this process now holds the lease. False if the shard is not closed or another
    /// process holds its lease.
    public boolean claimForPrune(final long shardId) {
        final boolean claimed = claim(shardId, indexShardDao::claimPruneLease);
        LOGGER.debug("claimForPrune() - shardId: {}, claimed: {}", shardId, claimed);
        return claimed;
    }

    private boolean claim(final long shardId, final LeaseClaim leaseClaim) {
        // Taken before the claim is made, so the lease is never thought to last longer than it does.
        final long leaseDurationMs = getLeaseDuration().toMillis();
        final Renewal now = now(leaseDurationMs);
        final boolean claimed = leaseClaim.claim(
                shardId,
                nodeInfo.getThisNodeName(),
                instanceId,
                leaseDurationMs);
        if (claimed) {
            lastRenewed.put(shardId, now);
            startRenewing();
        }
        return claimed;
    }

    /// Gives up the lease on a shard, which also marks the shard as closed, so any node may claim it. Made by
    /// the shard's slot as a record, which tries again until the database answers, so the lease goes on being
    /// renewed until it is given up.
    ///
    /// @param shardId             The id of the shard.
    /// @param pruneCommitsDelayMs How long from now the shard's replaced commits must be kept for, or null
    ///                            if its writer left none behind.
    /// @throws RuntimeException If the database could not be written.
    public void release(final long shardId, final Long pruneCommitsDelayMs) {
        markReleasing(shardId);
        try {
            final boolean released = indexShardDao.releaseLease(shardId, instanceId, pruneCommitsDelayMs);
            LOGGER.debug("release() - shardId: {}, released: {}", shardId, released);
            lastRenewed.remove(shardId);
        } finally {
            releasing.remove(shardId);
        }
    }

    /// Says that the lease on a shard is about to be given up in the database by other means, e.g. as its
    /// writer's close is recorded, so that a renewal meanwhile does not take it for a lease that was lost.
    /// Ended by [#forget(long)], or by [#release(long, Long)].
    ///
    /// @param shardId The id of the shard.
    public void markReleasing(final long shardId) {
        releasing.add(shardId);
    }

    /// Stops relying on and renewing the lease on a shard, which has been given up in the database by other
    /// means, e.g. in the same transaction that closed the shard's writer.
    ///
    /// @param shardId The id of the shard.
    public void forget(final long shardId) {
        lastRenewed.remove(shardId);
        releasing.remove(shardId);
    }

    /// Says whether this process can still rely on holding the lease on a shard.
    ///
    /// @param shardId The id of the shard.
    /// @return True if the lease was claimed or renewed recently enough that it cannot have expired.
    public boolean isHeld(final long shardId) {
        return isTrusted(lastRenewed.get(shardId));
    }

    private boolean isTrusted(final Renewal renewal) {
        if (renewal == null) {
            return false;
        }
        // For as long as the lease was granted for, not the duration set now, which may since have been raised.
        final double usableMs = renewal.leaseDurationMs() * USABLE_FRACTION;
        // Both clocks, as the monotonic one stops while the host is suspended, when other nodes see the
        // lease expire, and the time of day can be put back.
        return nanoClock.getAsLong() - renewal.nanos() < usableMs * 1_000_000
               && millisClock.getAsLong() - renewal.millis() < usableMs;
    }

    private Renewal now(final long leaseDurationMs) {
        return new Renewal(nanoClock.getAsLong(), millisClock.getAsLong(), leaseDurationMs);
    }

    /// Says whether this process still has the lease on a shard but can no longer rely on it, as renewals have
    /// failed for too long, e.g. while the database is down. A lease that a renewal found gone is lost, not
    /// untrusted.
    ///
    /// @param shardId The id of the shard.
    /// @return True if the lease is too old to trust.
    public boolean isUntrusted(final long shardId) {
        // Read once, as a lease found lost meanwhile is forgotten, and is then not untrusted.
        final Renewal renewal = lastRenewed.get(shardId);
        return renewal != null && !isTrusted(renewal);
    }

    /// Makes the check a writer uses before it adds a document or commits.
    ///
    /// @param shardId The id of the shard.
    /// @return Returns true while the lease on the shard is held.
    public BooleanSupplier leaseCheck(final long shardId) {
        return () -> isHeld(shardId);
    }

    /// Extends every lease this process holds, and finds any it has lost. Run on a timer.
    public void renew() {
        final List<Long> lostShardIds = renewHeldLeases();

        for (final Long shardId : lostShardIds) {
            LOGGER.error(() -> LogUtil.message(
                    "The lease on index shard {} expired before it could be renewed. The shard will be closed " +
                    "and any documents that had not been committed to it will be discarded.", shardId));
            try {
                lostLeaseHandler.accept(shardId);
            } catch (final RuntimeException e) {
                LOGGER.error("Error closing index shard {} after losing its lease", shardId, e);
            }
        }
    }

    // A lease claimed or given up meanwhile has a different entry by the time this records anything, and that
    // entry is left as it is.
    private List<Long> renewHeldLeases() {
        final Map<Long, Renewal> held = Map.copyOf(lastRenewed);
        if (held.isEmpty()) {
            return List.of();
        }
        // Taken before the renewal is made, so a lease is never thought to last longer than it does.
        final long leaseDurationMs = getLeaseDuration().toMillis();
        final Renewal now = now(leaseDurationMs);
        final Set<Long> leasedShardIds;
        try {
            indexShardDao.renewLeases(instanceId, held.keySet(), leaseDurationMs);
            leasedShardIds = indexShardDao.findLeasedShardIds(instanceId);
        } catch (final RuntimeException e) {
            // The leases are not extended, so the writers stop of their own accord once the last renewal
            // that worked is too long ago.
            LOGGER.error(() -> LogUtil.message("Unable to renew index shard leases: {}",
                    LogUtil.exceptionMessage(e)), e);
            return List.of();
        }

        final List<Long> lostShardIds = new ArrayList<>();
        held.forEach((shardId, renewal) -> {
            if (leasedShardIds.contains(shardId)) {
                lastRenewed.replace(shardId, renewal, now);
            } else if (!releasing.contains(shardId) && lastRenewed.remove(shardId, renewal)) {
                // Not one being given up, which the database may already show as gone.
                lostShardIds.add(shardId);
            }
        });
        return lostShardIds;
    }

    /// Stops renewing leases. For use once every writer has been closed and its lease given up.
    public void stop() {
        synchronized (renewalLock) {
            if (renewalExecutor != null) {
                renewalExecutor.shutdownNow();
                renewalExecutor = null;
            }
        }
    }

    /// Gets how long to wait between renewals. This is the configured interval unless that is too long for
    /// the configured lease, when it is shortened so that two renewals fit in the time a lease is trusted
    /// for. Otherwise writers would stop between renewals, and one late renewal would lose every lease.
    ///
    /// @return The interval in milliseconds.
    long getEffectiveRenewIntervalMs() {
        final long configuredMs = getRenewInterval().toMillis();
        final long longestMs = (long) (getLeaseDuration().toMillis() * USABLE_FRACTION / 2);
        if (configuredMs > longestMs && !warnedOfInterval) {
            warnedOfInterval = true;
            LOGGER.warn("stroom.index.writer.shardLeaseRenewInterval ({}ms) is too long for " +
                        "shardLeaseDuration. Renewing index shard leases every {}ms instead.",
                    configuredMs, longestMs);
        }
        return Math.max(1, Math.min(configuredMs, longestMs));
    }

    // Renewal starts with the first lease, so that a process that never writes to a shared volume has no
    // timer, and one that does can't forget to start it.
    private void startRenewing() {
        synchronized (renewalLock) {
            if (renewalExecutor == null) {
                renewalExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
                    final Thread thread = new Thread(runnable, "Index Shard Lease Renewal");
                    thread.setDaemon(true);
                    return thread;
                });
                scheduleNextRenewal(renewalExecutor);
            }
        }
    }

    // Each renewal schedules the next, so that a change to the configured interval takes effect.
    private void scheduleNextRenewal(final ScheduledExecutorService executor) {
        try {
            executor.schedule(() -> {
                try {
                    renew();
                } catch (final RuntimeException e) {
                    LOGGER.error("Error renewing index shard leases", e);
                } finally {
                    scheduleNextRenewal(executor);
                }
            }, getEffectiveRenewIntervalMs(), TimeUnit.MILLISECONDS);
        } catch (final RejectedExecutionException e) {
            LOGGER.debug("Index shard lease renewal has been stopped");
        }
    }

    private Duration getLeaseDuration() {
        return indexWriterConfigProvider.get().getShardLeaseDuration().getDuration();
    }

    private Duration getRenewInterval() {
        return indexWriterConfigProvider.get().getShardLeaseRenewInterval().getDuration();
    }


    // --------------------------------------------------------------------------------


    // When a lease was last known to be held, on each clock, and how long it was granted for then.
    private record Renewal(long nanos, long millis, long leaseDurationMs) {

    }


    // --------------------------------------------------------------------------------


    // A claim of a lease in the database, for an open or for a prune.
    @FunctionalInterface
    private interface LeaseClaim {

        boolean claim(long shardId, String nodeName, String instanceId, long leaseDurationMs);
    }
}
