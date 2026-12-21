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

package stroom.pipeline.refdata.store.offheapstore.serdes;

import stroom.lmdb.segment.SegmentKryo;
import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentSerde;
import stroom.lmdb.segment.SegmentWriter;
import stroom.pipeline.refdata.store.offheapstore.KeyValueStoreKey;
import stroom.pipeline.refdata.store.offheapstore.UID;

import com.esotericsoftware.kryo.io.Input;
import com.esotericsoftware.kryo.io.Output;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.util.Objects;

/**
 * <pre>{@code
 * < mapUid ><key (Kryo string)>
 * < 4 bytes><variable length  >
 * }</pre>
 */
public class KeyValueStoreKeySerde implements SegmentSerde<KeyValueStoreKey> {

    private static final int UID_OFFSET = 0;
    private static final int KEY_OFFSET = UID_OFFSET + UID.UID_ARRAY_LENGTH;

    @Override
    public KeyValueStoreKey read(final SegmentReader reader) {
        final UID uid = UID.read(reader);
        try (final Input input = SegmentKryo.input(reader.readRest())) {
            return new KeyValueStoreKey(uid, input.readString());
        }
    }

    @Override
    public void write(final SegmentWriter writer, final KeyValueStoreKey keyValueStoreKey) {
        keyValueStoreKey.getMapUid().write(writer);
        try (final Output output = SegmentKryo.output(writer)) {
            output.writeString(keyValueStoreKey.getKey());
        }
    }

    /// @param allocator Where the bytes go.
    /// @param key       A key.
    /// @return The map UID part of the key, the prefix of every key in that map.
    public MemorySegment serializeWithoutKeyPart(final SegmentAllocator allocator, final KeyValueStoreKey key) {
        final MemorySegment bytes = allocator.allocate(UID.UID_ARRAY_LENGTH);
        key.getMapUid().write(bytes, 0);
        return bytes;
    }

    /// @param keyBytes A serialised [KeyValueStoreKey].
    /// @return Its map UID.
    public UID extractUid(final MemorySegment keyBytes) {
        return UID.read(keyBytes, UID_OFFSET);
    }

    /// @param source    A serialised [KeyValueStoreKey].
    /// @param allocator Where the copy goes.
    /// @param newUid    The map UID to give it.
    /// @return A copy of the key with the new map UID.
    public static MemorySegment copyWithNewUid(final MemorySegment source,
                                               final SegmentAllocator allocator,
                                               final UID newUid) {
        Objects.requireNonNull(source);
        Objects.requireNonNull(newUid);
        final MemorySegment copy = allocator.allocate(source.byteSize());
        newUid.write(copy, 0);
        MemorySegment.copy(source, KEY_OFFSET, copy, KEY_OFFSET, source.byteSize() - KEY_OFFSET);
        return copy;
    }
}
