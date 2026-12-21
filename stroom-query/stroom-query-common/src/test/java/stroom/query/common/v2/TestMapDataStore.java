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

package stroom.query.common.v2;

import stroom.query.api.QueryKey;
import stroom.query.api.SearchRequestSource;
import stroom.query.api.TableSettings;
import stroom.query.language.functions.FieldIndex;

import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.concurrent.Executors;

class TestMapDataStore extends AbstractDataStoreTest {

    @Override
    DataStore create(final SearchRequestSource searchRequestSource,
                     final QueryKey queryKey,
                     final String componentId,
                     final TableSettings tableSettings,
                     final SearchResultStoreConfig resultStoreConfig,
                     final DataStoreSettings dataStoreSettings,
                     final String subDir) {
        final FieldIndex fieldIndex = new FieldIndex();
        final ErrorConsumerImpl errorConsumer = new ErrorConsumerImpl();
        lastErrorConsumer = errorConsumer;
        return new MapDataStore(
                componentId,
                tableSettings,
                expressionContext,
                fieldIndex,
                Collections.emptyMap(),
                dataStoreSettings,
                errorConsumer,
                resultStoreConfig.getMapConfig(),
                resultStoreConfig.getMaxExpandedRowsPerEvent(),
                Executors::newCachedThreadPool);
    }

    @Test
    void basicTest() {
        super.basicTest();
    }

    @Test
    void nestedTest() {
        super.nestedTest();
    }

    @Test
    void expandTest() {
        super.expandTest();
    }

    @Test
    void groupedAnyTest() {
        super.groupedAnyTest();
    }

    /// Checks that a sort follows its column when a fetch asks for the columns in another order.
    @Test
    void sortedMovedColumnTest() {
        super.sortedMovedColumnTest();
    }

    /// Checks that a copied column shows the stored column's values, in the order its sort reads them.
    @Test
    void sortedCopiedColumnTest() {
        super.sortedCopiedColumnTest();
    }

    @Test
    void countDistinctTest() {
        super.countDistinctTest();
    }

    @Test
    void countDistinctLimitTest() {
        super.countDistinctLimitTest();
    }

    @Test
    void noValuesTest() {
        super.noValuesTest();
    }

    @Test
    void sortedTextTest() {
        super.sortedTextTest();
    }

    @Test
    void sortedNumberTest() {
        super.sortedNumberTest();
    }

    @Test
    void sortedCountedTextTest1() {
        super.sortedCountedTextTest1();
    }

    @Test
    void sortedCountedTextTest2() {
        super.sortedCountedTextTest2();
    }

    @Test
    void sortedCountedTextTest3() {
        super.sortedCountedTextTest3();
    }

    @Test
    void firstLastSelectorTest() {
        super.firstLastSelectorTest();
    }
}
