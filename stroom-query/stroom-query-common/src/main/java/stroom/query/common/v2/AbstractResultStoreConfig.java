/*
 * Copyright 2023 Crown Copyright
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

package stroom.query.common.v2;

import stroom.query.language.functions.ExpressionContext;
import stroom.util.io.ByteSize;
import stroom.util.shared.AbstractConfig;
import stroom.util.shared.NotInjectableConfig;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

@NotInjectableConfig
public abstract class AbstractResultStoreConfig extends AbstractConfig {

    static final int DEFAULT_MAX_PUTS_BEFORE_COMMIT = 10_000;
    static final boolean DEFAULT_OFF_HEAP_RESULTS = true;
    static final ByteSize DEFAULT_MIN_PAYLOAD_SIZE = ByteSize.ofMebibytes(1);
    static final ByteSize DEFAULT_MAX_PAYLOAD_SIZE = ByteSize.ofGibibytes(1);
    static final int DEFAULT_MAX_STRING_FIELD_LENGTH = 1000;
    static final int DEFAULT_VALUE_QUEUE_SIZE = 10_000;
    static final int DEFAULT_MAX_SORTED_ITEMS = 500_000;
    // The hashes of a group are read and written together, so there must be some limit.
    static final int HIGHEST_MAX_COUNT_DISTINCT_VALUES = 1_000_000;
    static final int DEFAULT_MAX_COUNT_DISTINCT_VALUES = ExpressionContext.DEFAULT_MAX_COUNT_DISTINCT_VALUES;
    static final int DEFAULT_MAX_EXPANDED_ROWS_PER_EVENT = RowExpander.DEFAULT_MAX_ROWS_PER_EVENT;

    private final int maxPutsBeforeCommit;
    private final boolean offHeapResults;
    private final int valueQueueSize;
    private final ByteSize minPayloadSize;
    private final ByteSize maxPayloadSize;
    private final int maxStringFieldLength;
    private final int maxSortedItems;
    private final int maxCountDistinctValues;
    private final int maxExpandedRowsPerEvent;

    private final ResultStoreLmdbConfig lmdbConfig;

    AbstractResultStoreConfig(final int maxPutsBeforeCommit,
                              final boolean offHeapResults,
                              final ByteSize minPayloadSize,
                              final ByteSize maxPayloadSize,
                              final int maxStringFieldLength,
                              final int valueQueueSize,
                              final int maxSortedItems,
                              final int maxCountDistinctValues,
                              final int maxExpandedRowsPerEvent,
                              final ResultStoreLmdbConfig lmdbConfig) {
        this.maxPutsBeforeCommit = maxPutsBeforeCommit;
        this.offHeapResults = offHeapResults;
        this.minPayloadSize = minPayloadSize;
        this.maxPayloadSize = maxPayloadSize;
        this.maxStringFieldLength = maxStringFieldLength;
        this.valueQueueSize = valueQueueSize;
        this.maxSortedItems = maxSortedItems;
        this.maxCountDistinctValues = maxCountDistinctValues;
        this.maxExpandedRowsPerEvent = maxExpandedRowsPerEvent;
        this.lmdbConfig = lmdbConfig;
    }


    @Min(0)
    @JsonPropertyDescription("The maximum number of puts into the store (in a single load) before the " +
            "transaction is committed. There is only one write transaction available at a time so reducing " +
            "this value allows multiple loads to potentially each load a chunk at a time. However, load times " +
            "increase rapidly with values below around 2,000. For maximum performance of a single load set this " +
            "value to 0 to only commit at the very end of the load.")
    public int getMaxPutsBeforeCommit() {
        return maxPutsBeforeCommit;
    }

    @JsonPropertyDescription("Should search results be stored off heap (experimental feature).")
    @JsonProperty("offHeapResults")
    public boolean isOffHeapResults() {
        return offHeapResults;
    }

    @JsonPropertyDescription("The minimum byte size of a payload buffer.")
    public ByteSize getMinPayloadSize() {
        return minPayloadSize;
    }

    @JsonPropertyDescription("The maximum byte size of a payload buffer.")
    public ByteSize getMaxPayloadSize() {
        return maxPayloadSize;
    }

    @JsonPropertyDescription("The maximum length of a string field value. Longer strings will be truncated.")
    public int getMaxStringFieldLength() {
        return maxStringFieldLength;
    }

    @JsonPropertyDescription("The size of the value queue.")
    @JsonProperty("valueQueueSize")
    public int getValueQueueSize() {
        return valueQueueSize;
    }

    @JsonPropertyDescription("Maximum number of results that can be returned in a single page if the results are " +
            "sorted. This will affect downloading all search results if results are sorted.")
    @JsonProperty("maxSortedItems")
    public int getMaxSortedItems() {
        return maxSortedItems;
    }

    /// Gets the most unique values that `countDistinct()` counts exactly for a row.
    ///
    /// @return The most unique values.
    @Min(1)
    @Max(HIGHEST_MAX_COUNT_DISTINCT_VALUES)
    @JsonPropertyDescription("The most unique values that countDistinct() counts exactly for each group. The count " +
            "of a group that has more is an estimate with a standard error of 0.8%. It stores 8 bytes for each value " +
            "that it counts exactly, so a higher limit can make results much larger and slower to create. A table " +
            "builder rule keeps the limit that its store was opened with until the node is restarted.")
    @JsonProperty("maxCountDistinctValues")
    public int getMaxCountDistinctValues() {
        return maxCountDistinctValues;
    }

    /// Gets the most rows that a StroomQL expand clause may make of one event.
    ///
    /// @return The most rows.
    @Min(1)
    @JsonPropertyDescription("The most rows that the expand clauses of a StroomQL query may make of one " +
            "event, one for each value of a list, counting each copy that a window clause makes. An event with " +
            "more gives its first rows, and the search warns that some were left out.")
    @JsonProperty("maxExpandedRowsPerEvent")
    public int getMaxExpandedRowsPerEvent() {
        return maxExpandedRowsPerEvent;
    }

    @JsonProperty("lmdb")
    public ResultStoreLmdbConfig getLmdbConfig() {
        return lmdbConfig;
    }

    @Override
    public String toString() {
        return "AbstractResultStoreConfig{" +
                "maxPutsBeforeCommit=" + maxPutsBeforeCommit +
                ", offHeapResults=" + offHeapResults +
                ", valueQueueSize=" + valueQueueSize +
                ", minPayloadSize=" + minPayloadSize +
                ", maxPayloadSize=" + maxPayloadSize +
                ", maxStringFieldLength=" + maxStringFieldLength +
                ", maxSortedItems=" + maxSortedItems +
                ", maxCountDistinctValues=" + maxCountDistinctValues +
                ", maxExpandedRowsPerEvent=" + maxExpandedRowsPerEvent +
                ", lmdbConfig=" + lmdbConfig +
                '}';
    }
}
