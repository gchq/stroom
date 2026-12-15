/*
 * Copyright 2016-2025 Crown Copyright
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
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import jakarta.validation.constraints.NotNull;

import java.util.Objects;


@JsonPropertyOrder(alphabetic = true)
public class IndexWriterConfig extends AbstractConfig implements IsStroomConfig {

    static final StroomDuration DEFAULT_FLUSH_TIMEOUT = StroomDuration.ofMinutes(5);
    static final StroomDuration DEFAULT_SHUTDOWN_TIMEOUT = StroomDuration.ofMinutes(10);
    static final StroomDuration DEFAULT_BUSY_SHARD_WAIT = StroomDuration.ofSeconds(30);

    private final CacheConfig activeShardCache;
    private final CacheConfig indexShardWriterCache;
    @Deprecated
    private final IndexShardWriterCacheConfig indexShardWriterCacheConfig;
    private final StroomDuration slowIndexWriteWarningThreshold;
    private final StroomDuration flushTimeout;
    private final StroomDuration shutdownTimeout;
    private final StroomDuration busyShardWait;

    public IndexWriterConfig() {
        activeShardCache = CacheConfig.builder()
                .maximumSize(100L)
                .expireAfterWrite(StroomDuration.ofHours(1))
                .build();
        indexShardWriterCache = CacheConfig.builder()
                .maximumSize(100L)
                .expireAfterAccess(StroomDuration.ofHours(1))
                .build();
        indexShardWriterCacheConfig = IndexShardWriterCacheConfig.builder()
                .withCoreItems(50)
                .withMaxItems(100)
                .build();
        slowIndexWriteWarningThreshold = StroomDuration.ofSeconds(1);
        flushTimeout = DEFAULT_FLUSH_TIMEOUT;
        shutdownTimeout = DEFAULT_SHUTDOWN_TIMEOUT;
        busyShardWait = DEFAULT_BUSY_SHARD_WAIT;
    }

    @SuppressWarnings("unused")
    @JsonCreator
    public IndexWriterConfig(
            @JsonProperty("activeShardCache") final CacheConfig activeShardCache,
            @JsonProperty("indexShardWriterCache") final CacheConfig indexShardWriterCache,
            @JsonProperty("cache") final IndexShardWriterCacheConfig indexShardWriterCacheConfig,
            @JsonProperty("slowIndexWriteWarningThreshold") final StroomDuration slowIndexWriteWarningThreshold,
            @JsonProperty("flushTimeout") final StroomDuration flushTimeout,
            @JsonProperty("shutdownTimeout") final StroomDuration shutdownTimeout,
            @JsonProperty("busyShardWait") final StroomDuration busyShardWait) {
        this.activeShardCache = activeShardCache;
        this.indexShardWriterCache = indexShardWriterCache;
        this.indexShardWriterCacheConfig = indexShardWriterCacheConfig;
        this.slowIndexWriteWarningThreshold = slowIndexWriteWarningThreshold;
        this.flushTimeout = Objects.requireNonNullElse(flushTimeout, DEFAULT_FLUSH_TIMEOUT);
        this.shutdownTimeout = Objects.requireNonNullElse(shutdownTimeout, DEFAULT_SHUTDOWN_TIMEOUT);
        this.busyShardWait = Objects.requireNonNullElse(busyShardWait, DEFAULT_BUSY_SHARD_WAIT);
    }

    public CacheConfig getActiveShardCache() {
        return activeShardCache;
    }

    public CacheConfig getIndexShardWriterCache() {
        return indexShardWriterCache;
    }

    @Deprecated
    @JsonProperty("cache")
    public IndexShardWriterCacheConfig getIndexShardWriterCacheConfig() {
        return indexShardWriterCacheConfig;
    }

    @NotNull
    @JsonProperty
    @JsonPropertyDescription("A warning will be logged for any index shard writes that take longer than " +
            "this threshold to complete. A value of '0' or 'PT0' means no warnings will be logged at all.")
    public StroomDuration getSlowIndexWriteWarningThreshold() {
        return slowIndexWriteWarningThreshold;
    }

    /// The longest the 'Index Writer Flush' job waits for the open index shard writers to flush.
    ///
    /// @return The flush timeout. Zero or negative means wait without limit.
    @NotNull
    @JsonProperty
    @JsonPropertyDescription("The longest the 'Index Writer Flush' job waits for the open index shard writers " +
            "to flush. When this time is reached the job logs the shards that have not finished and ends. " +
            "Those flushes keep running, and later runs of the job skip those shards until they finish. " +
            "A value of '0', 'PT0' or less means wait without limit.")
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

    /// How long indexing waits for a busy index shard before it starts a new shard instead.
    ///
    /// @return The busy shard wait. Zero or negative means start a new shard straight away.
    @NotNull
    @JsonProperty
    @JsonPropertyDescription("How long indexing waits for an index shard to stop being busy before it starts " +
            "a new shard instead. A shard is busy while its earlier writer is still closing, which normally " +
            "takes seconds. A longer wait means fewer part filled shards when a close is slow, but indexing " +
            "into that index partition waits that long. " +
            "A value of '0', 'PT0' or less means start a new shard straight away.")
    public StroomDuration getBusyShardWait() {
        return busyShardWait;
    }

    @Override
    public String toString() {
        return "IndexWriterConfig{" +
                "activeShardCache=" + activeShardCache +
                ", indexShardWriterCache=" + indexShardWriterCache +
                ", indexShardWriterCacheConfig=" + indexShardWriterCacheConfig +
                ", slowIndexWriteWarningThreshold=" + slowIndexWriteWarningThreshold +
                ", flushTimeout=" + flushTimeout +
                ", shutdownTimeout=" + shutdownTimeout +
                ", busyShardWait=" + busyShardWait +
                '}';
    }
}
