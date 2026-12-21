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

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentSerde;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.segment.Segments;
import stroom.pipeline.refdata.store.offheapstore.ValueStoreKey;

import java.lang.foreign.MemorySegment;

/**
 * <pre>{@code
 * < hashCode ><id>
 * < 8 bytes  ><2 >
 * }</pre>
 */
public class ValueStoreKeySerde implements SegmentSerde<ValueStoreKey> {

    public static final int VALUE_HASH_CODE_OFFSET = 0;
    public static final int VALUE_HASH_CODE_BYTES = Long.BYTES;
    public static final int ID_BYTES = Short.BYTES;
    public static final int ID_OFFSET = VALUE_HASH_CODE_OFFSET + VALUE_HASH_CODE_BYTES;
    private static final int BUFFER_CAPACITY = VALUE_HASH_CODE_BYTES + ID_BYTES;

    @Override
    public long initialCapacity() {
        return BUFFER_CAPACITY;
    }

    @Override
    public ValueStoreKey read(final SegmentReader reader) {
        final long hashCode = reader.readLong();
        final short uniqueId = reader.readShort();
        return new ValueStoreKey(hashCode, uniqueId);
    }

    @Override
    public void write(final SegmentWriter writer, final ValueStoreKey valueStoreKey) {
        writer.writeLong(valueStoreKey.getValueHashCode())
                .writeShort(valueStoreKey.getUniqueId());
    }

    /// @param keyBytes A serialised key, which is changed.
    public static void incrementId(final MemorySegment keyBytes) {
        updateId(keyBytes, (short) (extractId(keyBytes) + 1));
    }

    /// @param keyBytes A serialised key, which is changed.
    /// @param newId    The id to give it.
    public static void updateId(final MemorySegment keyBytes, final short newId) {
        keyBytes.set(Segments.BE_SHORT, ID_OFFSET, newId);
    }

    /// @param keyBytes A serialised key.
    /// @return Its value hash code.
    public static long extractValueHashCode(final MemorySegment keyBytes) {
        return keyBytes.get(Segments.BE_LONG, VALUE_HASH_CODE_OFFSET);
    }

    /// @param keyBytes A serialised key.
    /// @return Its id.
    public static short extractId(final MemorySegment keyBytes) {
        return keyBytes.get(Segments.BE_SHORT, ID_OFFSET);
    }

    /// Gets the valueHashCode part of a serialised key, e.g. as the prefix of every key
    /// with that valueHashCode.
    ///
    /// @param keyBytes A serialised [ValueStoreKey].
    /// @return A slice of `keyBytes` sharing its memory.
    public static MemorySegment getValueHashCodeSlice(final MemorySegment keyBytes) {
        return keyBytes.asSlice(VALUE_HASH_CODE_OFFSET, VALUE_HASH_CODE_BYTES);
    }
}
