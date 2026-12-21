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

package stroom.pipeline.refdata.store.offheapstore.databases;

import stroom.lmdb.AbstractLmdbDb;
import stroom.lmdb.LmdbEnv;
import stroom.lmdb.UnSortedDupKey;
import stroom.lmdb.segment.UnSortedDupKeySegmentSerde;
import stroom.pipeline.refdata.store.StagingValue;
import stroom.pipeline.refdata.store.offheapstore.RangeStoreKey;
import stroom.pipeline.refdata.store.offheapstore.serdes.RangeStoreKeySerde;
import stroom.pipeline.refdata.store.offheapstore.serdes.StagingValueSerde;

import com.google.inject.assistedinject.Assisted;
import jakarta.inject.Inject;
import org.lmdbjava.DbiFlags;

/// Holds the range/value entries of a load before they go to the store, in strict insert order.
public class RangeValueStagingDb
        extends AbstractLmdbDb<UnSortedDupKey<RangeStoreKey>, StagingValue> {

    public static final String DB_NAME = "RangeValueStaging";

    @Inject
    public RangeValueStagingDb(@Assisted final LmdbEnv lmdbEnvironment,
                               final RangeStoreKeySerde keySerde,
                               final StagingValueSerde valueSerde) {
        // Wrap the key in UnSortedDupKey so all entries are unique and stored
        // in strict insert order.
        super(lmdbEnvironment,
                new UnSortedDupKeySegmentSerde<>(keySerde),
                valueSerde,
                DB_NAME,
                DbiFlags.MDB_CREATE);
    }

    public interface Factory {

        RangeValueStagingDb create(final LmdbEnv lmdbEnvironment);
    }
}
