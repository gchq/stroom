/*
 * Copyright 2020 Crown Copyright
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

import stroom.query.api.Column;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.OffsetRange;
import stroom.query.api.TimeFilter;
import stroom.query.language.functions.ValuesConsumer;

import com.esotericsoftware.kryo.io.Input;
import com.esotericsoftware.kryo.io.Output;

import java.util.List;
import java.util.function.Consumer;

public interface DataStore extends ValuesConsumer {

    /**
     * Get the columns that this data store knows about.
     */
    List<Column> getColumns();

    /**
     * Get child items from the data for the provided parent key and time filter.
     *
     * @param key        The parent key to get child items for.
     * @param timeFilter The time filter to use to limit the data returned.
     * @return The filtered child items for the parent key.
     */
    void fetch(List<Column> columns,
               OffsetRange range,
               OpenGroups openGroups,
               TimeFilter timeFilter,
               ItemMapper mapper,
               Consumer<Item> resultConsumer,
               Consumer<Long> totalRowCountConsumer);

    /// Gets a page of items, as [#fetch(List, OffsetRange, OpenGroups, TimeFilter, ItemMapper, Consumer, Consumer)]
    /// does, letting the store keep the sorted rows for the pages after it while the data is unchanged.
    ///
    /// @param pageCacheKey Says the mapper makes one item of every row, depending on nothing but the
    ///                     columns and this key, and that it reports no errors; null if it may not.
    default void fetch(final List<Column> columns,
                       final OffsetRange range,
                       final OpenGroups openGroups,
                       final TimeFilter timeFilter,
                       final ItemMapper mapper,
                       final Consumer<Item> resultConsumer,
                       final Consumer<Long> totalRowCountConsumer,
                       final Object pageCacheKey) {
        fetch(columns, range, openGroups, timeFilter, mapper, resultConsumer, totalRowCountConsumer);
    }

    /**
     * Clear the data store.
     */
    void clear();

    /**
     * Get the completion state associated with receiving all search results and having added them to the store
     * successfully.
     *
     * @return The search completion state for the data store.
     */
    CompletionState getCompletionState();

    /**
     * Read items from the supplied input and transfer them to the data store.
     *
     * @param input The input to read.
     * @return True if we still happy to keep on receiving data, false otherwise.
     */
    void readPayload(Input input);

    /**
     * Write data from the data store to an output removing them from the datastore as we go as they will be transferred
     * to another store.
     *
     * @param output The output to write to.
     */
    void writePayload(Output output);

    long getByteSize();

    KeyFactory getKeyFactory();

    DateTimeSettings getDateTimeSettings();
}
