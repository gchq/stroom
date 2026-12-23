/*
 * Copyright 2024 Crown Copyright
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

package stroom.index.mock;

import stroom.entity.shared.ExpressionCriteria;
import stroom.index.impl.IndexShardDao;
import stroom.index.shared.FindIndexShardCriteria;
import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexShard.IndexShardStatus;
import stroom.index.shared.IndexShardKey;
import stroom.index.shared.IndexVolume;
import stroom.index.shared.Partition;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.ValuesConsumer;
import stroom.util.shared.ResultPage;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

public class MockIndexShardDao implements IndexShardDao {

    private final Map<Long, IndexShard> map = new HashMap<>();
    private final AtomicLong generatedId = new AtomicLong();
    // The process that holds the lease on each leased shard.
    private final Map<Long, String> leases = new HashMap<>();
    // The writer that has each open shard open.
    private final Map<Long, String> writers = new HashMap<>();
    // The database's clock, for the times it records.
    private volatile LongSupplier clock = System::currentTimeMillis;

    /// Sets the clock that the times recorded, e.g. when a shard was marked as corrupt, are taken from.
    ///
    /// @param clock The time now, in epoch milliseconds.
    public void setClock(final LongSupplier clock) {
        this.clock = clock;
    }

    @Override
    public synchronized Optional<IndexShard> fetch(final long id) {
        return Optional.ofNullable(map.get(id));
    }

    @Override
    public synchronized ResultPage<IndexShard> find(final FindIndexShardCriteria criteria) {
        final List<IndexShard> results = new ArrayList<>();
        for (final IndexShard indexShard : map.values()) {
            boolean include = true;

            if (!criteria.getVolumeIdSet().isMatch(indexShard.getVolume().getId())) {
                include = false;

            } else if (!criteria.getNodeNameSet().isMatch(indexShard.getNodeName())) {
                include = false;
            } else if (!criteria.getIndexUuidSet().isMatch(indexShard.getIndexUuid())) {
                include = false;

            } else if (!criteria.getIndexShardStatusSet().isMatch(indexShard.getStatus())) {
                include = false;
            }

            if (include) {
                results.add(indexShard);
            }
        }

        return ResultPage.createUnboundedList(results);
    }

    @Override
    public void search(final ExpressionCriteria criteria,
                       final FieldIndex fieldIndex,
                       final ValuesConsumer consumer) {

    }

    @Override
    public synchronized IndexShard create(final IndexShardKey key,
                             final IndexVolume indexVolume,
                             final String ownerNodeName,
                             final String indexVersion) {
        final Partition partition = key.getPartition();
        final IndexShard indexShard = IndexShard
                .builder()
                .id(generatedId.incrementAndGet())
                .indexUuid(key.getIndexUuid())
                .nodeName(ownerNodeName)
                .partition(partition.getLabel())
                .partitionFromTime(partition.getPartitionFromTime())
                .partitionToTime(partition.getPartitionToTime())
                .volume(indexVolume)
                .indexVersion(indexVersion)
                .build();

        map.put(indexShard.getId(), indexShard);

        return indexShard;
    }

    @Override
    public synchronized boolean delete(final Long id) {
        return map.remove(id) != null;
    }

    @Override
    public synchronized boolean setStatus(final Long id, final IndexShardStatus status) {
        final IndexShard indexShard = map.get(id);
        if (indexShard == null || !canChange(indexShard.getStatus(), status)) {
            return false;
        }
        putStatus(id, status);
        return true;
    }

    // The changes of status the database makes, as IndexShardDaoImpl.setStatus allows them.
    private static boolean canChange(final IndexShardStatus from, final IndexShardStatus to) {
        return switch (to) {
            case NEW -> false;
            case OPENING -> from == IndexShardStatus.CLOSED || from == IndexShardStatus.NEW;
            case OPEN -> from == IndexShardStatus.OPENING;
            case CLOSING -> from == IndexShardStatus.OPEN;
            case CLOSED -> from == IndexShardStatus.OPENING || from == IndexShardStatus.CLOSING;
            case DELETED -> true;
            case CORRUPT -> from != IndexShardStatus.DELETED;
        };
    }

    private void putStatus(final long id, final IndexShardStatus status) {
        final IndexShard indexShard = map.get(id);
        if (indexShard != null) {
            map.put(id, indexShard.copy().status(status).build());
        }
    }

    private boolean isOpen(final long id) {
        final IndexShard indexShard = map.get(id);
        return indexShard != null
               && (IndexShardStatus.OPENING.equals(indexShard.getStatus())
                   || IndexShardStatus.OPEN.equals(indexShard.getStatus())
                   || IndexShardStatus.CLOSING.equals(indexShard.getStatus()));
    }

    @Override
    public synchronized boolean markClosing(final long id, final String leaseInstanceId) {
        final IndexShard indexShard = map.get(id);
        final String holder = leases.get(id);
        if (indexShard == null
            || !IndexShardStatus.OPEN.equals(indexShard.getStatus())
            || (holder != null && !holder.equals(leaseInstanceId))) {
            return false;
        }
        map.put(id, indexShard.copy().status(IndexShardStatus.CLOSING).build());
        return true;
    }

    @Override
    public synchronized boolean markOpen(final long id, final String writerId, final String leaseInstanceId) {
        final IndexShard indexShard = map.get(id);
        if (indexShard == null
            || !IndexShardStatus.OPENING.equals(indexShard.getStatus())
            || !Objects.equals(leaseInstanceId, leases.get(id))) {
            return false;
        }
        writers.put(id, writerId);
        map.put(id, indexShard.copy().status(IndexShardStatus.OPEN).build());
        return true;
    }

    @Override
    public synchronized Optional<Set<Long>> closeWriter(final long id,
                                                        final String writerId,
                                                        final String leaseInstanceId,
                                                        final Long pruneCommitsDelayMs,
                                                        final boolean clean,
                                                        final String corruptReason) {
        if (!writerId.equals(writers.get(id)) || !Objects.equals(leaseInstanceId, leases.get(id))) {
            return Optional.empty();
        }
        writers.remove(id);
        leases.remove(id);
        final IndexShard indexShard = map.get(id);
        if (indexShard == null) {
            return Optional.of(Set.of());
        }
        // As the database does: a corrupt shard is marked so unless deleted, and any other is closed if open.
        if (corruptReason != null) {
            if (!IndexShardStatus.DELETED.equals(indexShard.getStatus())) {
                map.put(id, indexShard.copy()
                        .status(IndexShardStatus.CORRUPT)
                        .corruptReason(corruptReason)
                        .corruptTimeMs(clock.getAsLong())
                        .build());
            }
        } else if (IndexShardStatus.OPENING.equals(indexShard.getStatus())
                   || IndexShardStatus.OPEN.equals(indexShard.getStatus())
                   || IndexShardStatus.CLOSING.equals(indexShard.getStatus())) {
            map.put(id, indexShard.copy().status(IndexShardStatus.CLOSED).build());
        }
        // No record is kept of what tasks have written.
        return Optional.of(Set.of());
    }

    @Override
    public synchronized boolean markCorrupt(final long id, final String leaseInstanceId, final String reason) {
        final IndexShard indexShard = map.get(id);
        final String lease = leases.get(id);
        if (indexShard == null
            || IndexShardStatus.DELETED.equals(indexShard.getStatus())
            || !Objects.equals(lease, leaseInstanceId)) {
            return false;
        }
        writers.remove(id);
        leases.remove(id);
        map.put(id, indexShard.copy()
                .status(IndexShardStatus.CORRUPT)
                .corruptReason(reason)
                .corruptTimeMs(clock.getAsLong())
                .build());
        return true;
    }

    @Override
    public synchronized boolean claimLease(final long id,
                                           final String nodeName,
                                           final String instanceId,
                                           final long leaseDurationMs) {
        final IndexShard indexShard = map.get(id);
        if (indexShard == null
            || leases.containsKey(id)
            || !(IndexShardStatus.CLOSED.equals(indexShard.getStatus())
                 || IndexShardStatus.NEW.equals(indexShard.getStatus()))) {
            return false;
        }
        leases.put(id, instanceId);
        map.put(id, indexShard.copy().nodeName(nodeName).status(IndexShardStatus.OPENING).build());
        return true;
    }

    @Override
    public synchronized boolean claimPruneLease(final long id,
                                                final String nodeName,
                                                final String instanceId,
                                                final long leaseDurationMs) {
        final IndexShard indexShard = map.get(id);
        if (indexShard == null
            || leases.containsKey(id)
            || !IndexShardStatus.CLOSED.equals(indexShard.getStatus())) {
            return false;
        }
        leases.put(id, instanceId);
        map.put(id, indexShard.copy().nodeName(nodeName).build());
        return true;
    }

    @Override
    public synchronized int renewLeases(final String instanceId,
                                        final Collection<Long> shardIds,
                                        final long leaseDurationMs) {
        return (int) findLeasedShardIds(instanceId).stream().filter(shardIds::contains).count();
    }

    @Override
    public synchronized Set<Long> findLeasedShardIds(final String instanceId) {
        return leases.entrySet()
                .stream()
                .filter(entry -> entry.getValue().equals(instanceId))
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet());
    }

    @Override
    public synchronized int releaseLapsedLeases(final long graceMs, final long replacedCommitRetentionMs) {
        // Leases here have no expiry time.
        return 0;
    }

    @Override
    public synchronized boolean releaseLease(final long id,
                                             final String instanceId,
                                             final Long pruneCommitsDelayMs) {
        if (!instanceId.equals(leases.get(id))) {
            return false;
        }
        leases.remove(id);
        final IndexShard indexShard = map.get(id);
        if (indexShard != null
            && (IndexShardStatus.OPENING.equals(indexShard.getStatus())
                || IndexShardStatus.OPEN.equals(indexShard.getStatus())
                || IndexShardStatus.CLOSING.equals(indexShard.getStatus()))) {
            map.put(id, indexShard.copy().status(IndexShardStatus.CLOSED).build());
        }
        return true;
    }

    @Override
    public synchronized List<IndexShard> findShardsToChoose(final String indexUuid,
                                                            final String partitionLabel,
                                                            final String nodeName) {
        return map.values()
                .stream()
                .filter(indexShard -> Objects.equals(indexShard.getIndexUuid(), indexUuid))
                .filter(indexShard -> Objects.equals(indexShard.getPartition(), partitionLabel))
                .filter(indexShard -> !IndexShardStatus.DELETED.equals(indexShard.getStatus()))
                .filter(indexShard -> Objects.equals(indexShard.getNodeName(), nodeName)
                                      || isHeldByNoNodeOnASharedVolume(indexShard))
                .sorted(Comparator.comparing(IndexShard::getId))
                .toList();
    }

    // Closed, new or corrupt, as a shard that another node last held can only be claimed then.
    private boolean isHeldByNoNodeOnASharedVolume(final IndexShard indexShard) {
        return indexShard.getVolume() != null
               && indexShard.getVolume().isShared()
               && !leases.containsKey(indexShard.getId())
               && (IndexShardStatus.CLOSED.equals(indexShard.getStatus())
                   || IndexShardStatus.NEW.equals(indexShard.getStatus())
                   || IndexShardStatus.CORRUPT.equals(indexShard.getStatus()));
    }

    @Override
    public synchronized List<IndexShard> findShardsWithCommitsToPrune(final String nodeName, final int limit) {
        return List.of();
    }

    @Override
    public synchronized void clearPruneCommitsTime(final long id, final String instanceId) {
        // Prune times are not held.
    }

    @Override
    public synchronized boolean logicalDelete(final long id, final String instanceId) {
        final String holder = leases.get(id);
        return (holder == null || holder.equals(instanceId)) && setStatus(id, IndexShardStatus.DELETED);
    }

    @Override
    public synchronized boolean isLeased(final long id) {
        return leases.containsKey(id);
    }

    @Override
    public synchronized void reset(final Long id) {
        // Only a row left open, as the database does, so that e.g. a shard deleted during an open stays so.
        if (!leases.containsKey(id) && isOpen(id)) {
            putStatus(id, IndexShardStatus.CLOSED);
        }
    }

    @Override
    public synchronized void resetAfterRestart(final Long id,
                                               final String nodeName,
                                               final String instanceId,
                                               final Long pruneCommitsDelayMs) {
        final String holder = leases.get(id);
        final IndexShard indexShard = map.get(id);
        final boolean heldUnderThisNodesName = indexShard != null && nodeName.equals(indexShard.getNodeName());
        if (holder == null || (!instanceId.equals(holder) && heldUnderThisNodesName)) {
            leases.remove(id);
            // Only a row left open, as the database does.
            if (isOpen(id)) {
                putStatus(id, IndexShardStatus.CLOSED);
            }
        }
    }

    @Override
    public synchronized int clearLeasesOfClosedShardsAfterRestart(final String nodeName,
                                                                  final String instanceId) {
        final List<Long> cleared = leases.entrySet()
                .stream()
                .filter(entry -> !entry.getValue().equals(instanceId))
                .map(Map.Entry::getKey)
                .filter(id -> {
                    final IndexShard indexShard = map.get(id);
                    return indexShard != null
                           && nodeName.equals(indexShard.getNodeName())
                           && (IndexShardStatus.CLOSED.equals(indexShard.getStatus())
                               || IndexShardStatus.DELETED.equals(indexShard.getStatus())
                               || IndexShardStatus.CORRUPT.equals(indexShard.getStatus()));
                })
                .toList();
        cleared.forEach(leases::remove);
        return cleared.size();
    }

    @Override
    public synchronized void update(final Long id,
                                    final Integer documentCount,
                                    final Long commitDurationMs,
                                    final Long commitMs,
                                    final Long fileSize,
                                    final String leaseInstanceId) {
        final IndexShard indexShard = map.get(id);
        if (indexShard != null && Objects.equals(leases.get(id), leaseInstanceId)) {
            map.put(id, indexShard
                    .copy()
                    .documentCount(documentCount)
                    .commitDurationMs(commitDurationMs)
                    .commitMs(commitMs)
                    .fileSize(fileSize)
                    .build());
        }
    }

    public synchronized long getMaxId() {
        return generatedId.get();
    }
}
