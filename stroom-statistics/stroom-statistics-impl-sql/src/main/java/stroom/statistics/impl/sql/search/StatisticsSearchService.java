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

package stroom.statistics.impl.sql.search;

import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.ValuesConsumer;
import stroom.query.language.functions.ref.ErrorConsumer;
import stroom.statistics.impl.sql.shared.StatisticStoreDoc;
import stroom.task.api.TaskContext;

import java.util.function.LongSupplier;

public interface StatisticsSearchService {

    /// Searches a statistic, giving each row it finds to a consumer, up to the maximum number of results.
    ///
    /// @param parentTaskContext    The context of the search's task.
    /// @param statisticStoreEntity The statistic.
    /// @param criteria             What the database searches.
    /// @param fieldIndex           The fields of each row.
    /// @param valuesConsumer       What takes the rows.
    /// @param errorConsumer        What takes the errors of the search.
    /// @param kept                 Gives the number of rows that the consumer has kept, as Stroom checks each row
    ///                             for what the database doesn't search, so that the search stops at the maximum
    ///                             when that many are kept; or null if every row is kept, when the database limits
    ///                             the rows to the maximum.
    void search(TaskContext parentTaskContext,
                StatisticStoreDoc statisticStoreEntity,
                FindEventCriteria criteria,
                FieldIndex fieldIndex,
                ValuesConsumer valuesConsumer,
                ErrorConsumer errorConsumer,
                LongSupplier kept);
}
