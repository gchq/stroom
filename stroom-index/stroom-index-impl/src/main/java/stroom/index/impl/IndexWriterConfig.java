/*
 * Copyright 2018 Crown Copyright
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

import stroom.util.cache.CacheConfig;
import stroom.util.shared.AbstractConfig;
import stroom.util.shared.IsStroomConfig;
import stroom.util.time.StroomDuration;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import io.dropwizard.validation.ValidationMethod;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

import java.util.Objects;


@JsonPropertyOrder(alphabetic = true)
public class IndexWriterConfig extends AbstractConfig implements IsStroomConfig {

    private static final StroomDuration DEFAULT_REPLACED_COMMIT_RETENTION = StroomDuration.ofMinutes(30);
    private static final StroomDuration DEFAULT_SHARD_LEASE_DURATION = StroomDuration.ofMinutes(1);
    private static final StroomDuration DEFAULT_SHARD_LEASE_RENEW_INTERVAL = StroomDuration.ofSeconds(20);
    private static final StroomDuration DEFAULT_SHARD_LEASE_TAKEOVER_GRACE = StroomDuration.ofMinutes(5);
    private static final int MIN_SHARD_LEASE_DURATION_SECONDS = 10;
    private static final int MIN_SHARD_LEASE_RENEW_INTERVAL_SECONDS = 1;
    static final StroomDuration DEFAULT_FLUSH_TIMEOUT = StroomDuration.ofMinutes(5);
    static final StroomDuration DEFAULT_SHUTDOWN_TIMEOUT = StroomDuration.ofMinutes(10);
    static final StroomDuration DEFAULT_IDLE_FLUSH = StroomDuration.ofMinutes(5);
    static final StroomDuration DEFAULT_IDLE_CLOSE = StroomDuration.ofMinutes(30);
    static final StroomDuration DEFAULT_MAX_COMMIT_AGE = StroomDuration.ofMinutes(10);
    static final int DEFAULT_MAX_OPEN_WRITERS = 100;

    private final CacheConfig activeShardCache;
    private final StroomDuration slowIndexWriteWarningThreshold;
    private final StroomDuration replacedCommitRetention;
    private final StroomDuration shardLeaseDuration;
    private final StroomDuration shardLeaseRenewInterval;
    private final StroomDuration shardLeaseTakeoverGrace;
    private final StroomDuration flushTimeout;
    private final StroomDuration shutdownTimeout;
    private final StroomDuration idleFlush;
    private final StroomDuration idleClose;
    private final StroomDuration maxCommitAge;
    private final int maxOpenWriters;

    public IndexWriterConfig() {
        // Room for well over the hundreds of partitions a node may index at once, as an entry evicted while in
        // use is loaded again beside the one still in use, and each would make shards of its own.
        activeShardCache = CacheConfig.builder()
                .maximumSize(1000L)
                .expireAfterWrite(StroomDuration.ofHours(1))
                .build();
        slowIndexWriteWarningThreshold = StroomDuration.ofSeconds(1);
        replacedCommitRetention = DEFAULT_REPLACED_COMMIT_RETENTION;
        shardLeaseDuration = DEFAULT_SHARD_LEASE_DURATION;
        shardLeaseRenewInterval = DEFAULT_SHARD_LEASE_RENEW_INTERVAL;
        shardLeaseTakeoverGrace = DEFAULT_SHARD_LEASE_TAKEOVER_GRACE;
        flushTimeout = DEFAULT_FLUSH_TIMEOUT;
        shutdownTimeout = DEFAULT_SHUTDOWN_TIMEOUT;
        idleFlush = DEFAULT_IDLE_FLUSH;
        idleClose = DEFAULT_IDLE_CLOSE;
        maxCommitAge = DEFAULT_MAX_COMMIT_AGE;
        maxOpenWriters = DEFAULT_MAX_OPEN_WRITERS;
    }

    @SuppressWarnings("unused")
    @JsonCreator
    public IndexWriterConfig(
            @JsonProperty("activeShardCache") final CacheConfig activeShardCache,
            @JsonProperty("slowIndexWriteWarningThreshold") final StroomDuration slowIndexWriteWarningThreshold,
            @JsonProperty("replacedCommitRetention") final StroomDuration replacedCommitRetention,
            @JsonProperty("shardLeaseDuration") final StroomDuration shardLeaseDuration,
            @JsonProperty("shardLeaseRenewInterval") final StroomDuration shardLeaseRenewInterval,
            @JsonProperty("shardLeaseTakeoverGrace") final StroomDuration shardLeaseTakeoverGrace,
            @JsonProperty("flushTimeout") final StroomDuration flushTimeout,
            @JsonProperty("shutdownTimeout") final StroomDuration shutdownTimeout,
            @JsonProperty("idleFlush") final StroomDuration idleFlush,
            @JsonProperty("idleClose") final StroomDuration idleClose,
            @JsonProperty("maxCommitAge") final StroomDuration maxCommitAge,
            @JsonProperty("maxOpenWriters") final Integer maxOpenWriters) {
        this.activeShardCache = activeShardCache;
        this.slowIndexWriteWarningThreshold = slowIndexWriteWarningThreshold;
        this.replacedCommitRetention = Objects.requireNonNullElse(
                replacedCommitRetention,
                DEFAULT_REPLACED_COMMIT_RETENTION);
        this.shardLeaseDuration = Objects.requireNonNullElse(
                shardLeaseDuration,
                DEFAULT_SHARD_LEASE_DURATION);
        this.shardLeaseRenewInterval = Objects.requireNonNullElse(
                shardLeaseRenewInterval,
                DEFAULT_SHARD_LEASE_RENEW_INTERVAL);
        this.shardLeaseTakeoverGrace = Objects.requireNonNullElse(
                shardLeaseTakeoverGrace,
                DEFAULT_SHARD_LEASE_TAKEOVER_GRACE);
        this.flushTimeout = Objects.requireNonNullElse(flushTimeout, DEFAULT_FLUSH_TIMEOUT);
        this.shutdownTimeout = Objects.requireNonNullElse(shutdownTimeout, DEFAULT_SHUTDOWN_TIMEOUT);
        this.idleFlush = Objects.requireNonNullElse(idleFlush, DEFAULT_IDLE_FLUSH);
        this.idleClose = Objects.requireNonNullElse(idleClose, DEFAULT_IDLE_CLOSE);
        this.maxCommitAge = Objects.requireNonNullElse(maxCommitAge, DEFAULT_MAX_COMMIT_AGE);
        this.maxOpenWriters = Objects.requireNonNullElse(maxOpenWriters, DEFAULT_MAX_OPEN_WRITERS);
    }

    public CacheConfig getActiveShardCache() {
        return activeShardCache;
    }

    @NotNull
    @JsonProperty
    @JsonPropertyDescription("A warning will be logged for any index shard writes that take longer than " +
            "this threshold to complete. A value of '0' or 'PT0' means no warnings will be logged at all.")
    public StroomDuration getSlowIndexWriteWarningThreshold() {
        return slowIndexWriteWarningThreshold;
    }

    /// Gets how long a writer keeps the commits it has replaced in a shard on a shared volume.
    ///
    /// @return The retention period, never null.
    @NotNull
    @JsonProperty
    @JsonPropertyDescription("How long the writer of an index shard on a shared index volume keeps the " +
            "commits it has replaced before deleting their files. Other nodes may be reading the shard, and a " +
            "search fails if a file it is reading is deleted, so this must be longer than the longest time a " +
            "search holds a shard open. Longer periods use more disk space. A value of '0' or 'PT0' deletes " +
            "replaced commits at once. Shards on local index volumes are not affected.")
    public StroomDuration getReplacedCommitRetention() {
        return replacedCommitRetention;
    }

    /// Gets how long a node's lease on a shard on a shared volume lasts without being renewed.
    ///
    /// @return The lease duration, never null.
    @NotNull
    @JsonProperty
    @JsonPropertyDescription("How long a node's lease on an index shard on a shared index volume lasts if it " +
            "is not renewed. A node must hold the lease to write to the shard. A writer stops adding to a " +
            "shard and discards what it has not committed if it has been unable to renew the lease for three " +
            "quarters of this time. Shards on local index volumes have no lease.")
    public StroomDuration getShardLeaseDuration() {
        return shardLeaseDuration;
    }

    /// Gets how often a node renews the leases it holds on shards on shared volumes.
    ///
    /// @return The renewal interval, never null.
    @NotNull
    @JsonProperty
    @JsonPropertyDescription("How often a node renews the leases it holds on index shards on shared index " +
            "volumes. This should be about a third of shardLeaseDuration, so that one failed renewal does " +
            "not cost the node its leases.")
    public StroomDuration getShardLeaseRenewInterval() {
        return shardLeaseRenewInterval;
    }

    /// Gets how long after a lease on an index shard has expired before the shard is taken from its holder.
    ///
    /// @return The grace period, never null.
    @NotNull
    @JsonProperty
    @JsonPropertyDescription("How long after the lease on an index shard on a shared index volume has expired " +
            "before the shard is taken from the node that held it, so that other nodes can write to it. A node " +
            "that cannot renew its leases stops writing well before they expire. This period is the margin " +
            "for a node that was frozen at the moment of a commit and wakes later, so it should be much " +
            "longer than any pause a node could suffer. Until it has passed, new documents go to other shards.")
    public StroomDuration getShardLeaseTakeoverGrace() {
        return shardLeaseTakeoverGrace;
    }

    /// Says whether the lease settings are usable. Too short a lease would have every node renew its leases
    /// with the database all the time, and no lease would ever be trusted. A lease renewed no more often than
    /// it lasts would lapse between renewals, and every writer would keep throwing away what it had not
    /// committed.
    ///
    /// @return True if they are.
    @SuppressWarnings("unused") // Used by jakarta.validation
    @JsonIgnore
    @ValidationMethod(message = "shardLeaseDuration must be at least " + MIN_SHARD_LEASE_DURATION_SECONDS
                                + " seconds, shardLeaseRenewInterval at least "
                                + MIN_SHARD_LEASE_RENEW_INTERVAL_SECONDS + " second and shorter than "
                                + "shardLeaseDuration, and shardLeaseTakeoverGrace not negative")
    @Valid
    // Seems to be ignored if not prefixed with 'is'
    public boolean isValidShardLease() {
        return shardLeaseDuration != null
               && shardLeaseRenewInterval != null
               && shardLeaseTakeoverGrace != null
               && shardLeaseDuration.toMillis() >= MIN_SHARD_LEASE_DURATION_SECONDS * 1000L
               && shardLeaseRenewInterval.toMillis() >= MIN_SHARD_LEASE_RENEW_INTERVAL_SECONDS * 1000L
               && shardLeaseRenewInterval.toMillis() < shardLeaseDuration.toMillis()
               && shardLeaseTakeoverGrace.toMillis() >= 0;
    }

    /// How long a sync of an index shard's files may be in flight before its work counts as hung, which the
    /// 'Index Writer Cache Sweep' job warns of, makes the shard's volume suspect, so new shards avoid it, and
    /// lets another shard take the place of the busy one. Also how long a flush is waited for, and how long a
    /// document waits for a shard that waits for a writer or commit permit.
    ///
    /// @return The flush timeout. Zero or negative means no limit.
    @NotNull
    @JsonProperty
    @JsonPropertyDescription("How long a sync of an index shard's files, e.g. by a flush, may be in flight " +
            "before its work counts as hung. The 'Index Writer Cache Sweep' job then logs a warning naming the " +
            "shard, its volume counts as suspect, so new shards avoid it, and another shard may take its place " +
            "for new documents. The sync keeps running, and later flushes of that shard wait until it finishes. " +
            "It is also how long a flush is waited for, and how long a document waits for a shard that waits for " +
            "a writer or commit permit. A value of '0', 'PT0' or less means no limit.")
    public StroomDuration getFlushTimeout() {
        return flushTimeout;
    }

    /// The longest shutting down waits for the open index shard writers to close.
    ///
    /// @return The shutdown timeout. Zero or negative means wait without limit.
    @NotNull
    @JsonProperty
    @JsonPropertyDescription("The longest shutting down waits for the open index shard writers to close. " +
            "When this time is reached the shards that have not closed are logged and shutdown carries on. " +
            "Documents added to them since their last flush may be lost, and their status is reset when the " +
            "node next starts. " +
            "A value of '0', 'PT0' or less means wait without limit.")
    public StroomDuration getShutdownTimeout() {
        return shutdownTimeout;
    }

    /// How long an index shard writer may go unused before the sweep flushes what has been added to it.
    ///
    /// @return The idle flush period.
    @NotNull
    @JsonProperty
    @JsonPropertyDescription("How long an open index shard writer may go without documents being added " +
            "before the 'Index Writer Cache Sweep' job commits what has been added to it, so that searches " +
            "find it and it is safe on disk.")
    public StroomDuration getIdleFlush() {
        return idleFlush;
    }

    /// How long an index shard writer may go unused before the sweep closes it.
    ///
    /// @return The idle close period.
    @NotNull
    @JsonProperty
    @JsonPropertyDescription("How long an open index shard writer may go without documents being added " +
            "before the 'Index Writer Cache Sweep' job closes it, freeing its memory and, for a shard on a " +
            "shared index volume, its lease, so that other nodes can write to the shard.")
    public StroomDuration getIdleClose() {
        return idleClose;
    }

    /// How old the last commit of a busy index shard writer may get before the sweep commits again.
    ///
    /// @return The longest time between commits of a writer that is being added to.
    @NotNull
    @JsonProperty
    @JsonPropertyDescription("The longest time between commits of an index shard writer that documents are " +
            "still being added to. The 'Index Writer Cache Sweep' job commits a writer whose last commit is " +
            "older than this. Documents added since the last commit are not found by searches, and are " +
            "indexed again if the node stops before they are committed.")
    public StroomDuration getMaxCommitAge() {
        return maxCommitAge;
    }

    /// The most index shard writers that may be open at once on a node.
    ///
    /// @return The most open writers, at least one.
    @Min(1)
    @JsonProperty
    @JsonPropertyDescription("The most index shard writers that may be open at once on this node. When more " +
            "are open, the 'Index Writer Cache Sweep' job closes those that have gone longest without " +
            "documents being added. Each open writer holds memory for the documents it has not committed. " +
            "Replaces indexShardWriterCache.maximumSize.")
    public int getMaxOpenWriters() {
        return maxOpenWriters;
    }

    /// Says whether the sweep settings are usable. A writer closed or flushed as soon as it is idle would be
    /// closed or flushed every minute while in use.
    ///
    /// @return True if they are.
    @SuppressWarnings("unused") // Used by jakarta.validation
    @JsonIgnore
    @ValidationMethod(message = "idleFlush, idleClose and maxCommitAge must be longer than zero")
    @Valid
    public boolean isValidSweep() {
        return isPositive(idleFlush) && isPositive(idleClose) && isPositive(maxCommitAge);
    }

    private static boolean isPositive(final StroomDuration duration) {
        return duration != null && duration.toMillis() > 0;
    }

    @Override
    public String toString() {
        return "IndexWriterConfig{" +
                "activeShardCache=" + activeShardCache +
                ", slowIndexWriteWarningThreshold=" + slowIndexWriteWarningThreshold +
                ", replacedCommitRetention=" + replacedCommitRetention +
                ", shardLeaseDuration=" + shardLeaseDuration +
                ", shardLeaseRenewInterval=" + shardLeaseRenewInterval +
                ", shardLeaseTakeoverGrace=" + shardLeaseTakeoverGrace +
                ", flushTimeout=" + flushTimeout +
                ", shutdownTimeout=" + shutdownTimeout +
                ", idleFlush=" + idleFlush +
                ", idleClose=" + idleClose +
                ", maxCommitAge=" + maxCommitAge +
                ", maxOpenWriters=" + maxOpenWriters +
                '}';
    }
}
