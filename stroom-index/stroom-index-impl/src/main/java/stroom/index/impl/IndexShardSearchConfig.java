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
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import jakarta.validation.constraints.Min;

import java.util.Objects;

@JsonPropertyOrder(alphabetic = true)
public class IndexShardSearchConfig extends AbstractConfig implements IsStroomConfig {

    private static final int DEFAULT_MAX_DOC_ID_QUEUE_SIZE = 1_000_000;
    private static final int DEFAULT_MAX_THREADS_PER_TASK = 5;
    /// The default for [#getMaxVectorSimilarityChecks()].
    public static final long DEFAULT_MAX_VECTOR_SIMILARITY_CHECKS = 10_000_000L;

    private final int maxDocIdQueueSize;
    private final int maxThreadsPerTask;
    private final String nodeGroup;
    private final long maxVectorSimilarityChecks;
    private final CacheConfig remoteSearchResultCache;

    public IndexShardSearchConfig() {
        maxDocIdQueueSize = DEFAULT_MAX_DOC_ID_QUEUE_SIZE;
        maxThreadsPerTask = DEFAULT_MAX_THREADS_PER_TASK;
        nodeGroup = null;
        maxVectorSimilarityChecks = DEFAULT_MAX_VECTOR_SIMILARITY_CHECKS;
        remoteSearchResultCache = CacheConfig.builder()
                .maximumSize(100L)
                .expireAfterAccess(StroomDuration.ofMinutes(10))
                .build();
    }

    @JsonCreator
    public IndexShardSearchConfig(@JsonProperty("maxDocIdQueueSize") final Integer maxDocIdQueueSize,
                                  @JsonProperty("maxThreadsPerTask") final Integer maxThreadsPerTask,
                                  @JsonProperty("nodeGroup") final String nodeGroup,
                                  @JsonProperty("maxVectorSimilarityChecks") final Long maxVectorSimilarityChecks,
                                  @JsonProperty("remoteSearchResultCache") final CacheConfig remoteSearchResultCache) {
        this.maxDocIdQueueSize = Objects.requireNonNullElse(maxDocIdQueueSize, DEFAULT_MAX_DOC_ID_QUEUE_SIZE);
        this.maxThreadsPerTask = Objects.requireNonNullElse(maxThreadsPerTask, DEFAULT_MAX_THREADS_PER_TASK);
        this.nodeGroup = nodeGroup;
        this.maxVectorSimilarityChecks = Objects.requireNonNullElse(maxVectorSimilarityChecks,
                DEFAULT_MAX_VECTOR_SIMILARITY_CHECKS);
        this.remoteSearchResultCache = remoteSearchResultCache;
    }

    @JsonPropertyDescription("The maximum number of doc ids that will be queued ready for stored data to be " +
                             "retrieved from the index shard")
    public int getMaxDocIdQueueSize() {
        return maxDocIdQueueSize;
    }

    @JsonPropertyDescription("The maximum number of threads per search, per node, used to search Lucene index shards")
    public int getMaxThreadsPerTask() {
        return maxThreadsPerTask;
    }

    /// Gets the name of the node group whose nodes read index shards on shared volumes for a search.
    ///
    /// @return The node group name, or null or blank if any enabled and active node may read them.
    @JsonPropertyDescription("The name of the node group whose nodes read index shards that are on shared " +
                             "index volumes during a search. If not set, any enabled and active node may read " +
                             "them. Shards on local index volumes are always read by the node that owns them, " +
                             "and a shard that is still open for writing is read by its writer while it is " +
                             "running. A search fails if no node group has this name, if the group is " +
                             "disabled, or if none of its nodes is enabled and active.")
    public String getNodeGroup() {
        return nodeGroup;
    }

    /// @return The most vector similarity checks one search may make on a node, before it is stopped.
    @JsonPropertyDescription("The maximum number of vector similarity checks one search may make on a node. "
                             + "A vector term inside a NOT, or with !=, checks the similarity of every row the "
                             + "rest of the query leaves, once for each of its texts, and so does a vector "
                             + "term with a similarity threshold for its nearest matches. A search that makes "
                             + "more checks than this is stopped, with a message to narrow it.")
    @Min(1)
    public long getMaxVectorSimilarityChecks() {
        return maxVectorSimilarityChecks;
    }

    public CacheConfig getRemoteSearchResultCache() {
        return remoteSearchResultCache;
    }


    @Override
    public String toString() {
        return "IndexShardSearchConfig{" +
               "maxDocIdQueueSize=" + maxDocIdQueueSize +
               ", maxThreadsPerTask=" + maxThreadsPerTask +
               ", nodeGroup='" + nodeGroup + '\'' +
               ", maxVectorSimilarityChecks=" + maxVectorSimilarityChecks +
               ", remoteSearchResultCache=" + remoteSearchResultCache +
               '}';
    }
}
