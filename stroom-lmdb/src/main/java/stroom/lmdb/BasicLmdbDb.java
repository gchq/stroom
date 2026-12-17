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

package stroom.lmdb;

import stroom.bytebuffer.ByteBufferPool;
import stroom.lmdb.serde.Serde;

import org.lmdbjava.DbiFlagSet;
import org.lmdbjava.DbiFlags;

public class BasicLmdbDb<K, V> extends AbstractLmdbDb<K, V> {

    private final String name;

    /// Opens the DB, creating it if it doesn't exist.
    ///
    /// @param lmdbEnvironment The LMDB environment to add this DB to.
    /// @param byteBufferPool  A self loading pool of reusable ByteBuffers.
    /// @param keySerde        The [Serde] to use for the keys.
    /// @param valueSerde      The [Serde] to use for the values.
    /// @param dbName          The name of the database.
    public BasicLmdbDb(final LmdbEnv lmdbEnvironment,
                       final ByteBufferPool byteBufferPool,
                       final Serde<K> keySerde,
                       final Serde<V> valueSerde,
                       final String dbName) {
        this(lmdbEnvironment, byteBufferPool, keySerde, valueSerde, dbName, DbiFlags.MDB_CREATE);
    }

    /// Opens the DB with the supplied flags.
    ///
    /// @param lmdbEnvironment The LMDB environment to add this DB to.
    /// @param byteBufferPool  A self loading pool of reusable ByteBuffers.
    /// @param keySerde        The [Serde] to use for the keys.
    /// @param valueSerde      The [Serde] to use for the values.
    /// @param dbName          The name of the database.
    /// @param dbiFlags        The flags to open it with. Include [DbiFlags#MDB_CREATE] to create the
    ///                        database if it doesn't exist.
    public BasicLmdbDb(final LmdbEnv lmdbEnvironment,
                       final ByteBufferPool byteBufferPool,
                       final Serde<K> keySerde,
                       final Serde<V> valueSerde,
                       final String dbName,
                       final DbiFlagSet dbiFlags) {
        super(lmdbEnvironment, byteBufferPool, keySerde, valueSerde, dbName, dbiFlags);
        this.name = dbName;
    }

    @Override
    public String getDbName() {
        return name;
    }
}
