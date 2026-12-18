/*
 * Copyright 2026 Crown Copyright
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

package stroom.lmdb.segment;

import stroom.lmdb.UnSortedDupKey;
import stroom.lmdb.serde.UnsignedBytes;
import stroom.lmdb.serde.UnsignedBytesInstances;
import stroom.lmdb.serde.UnsignedLong;

import java.lang.foreign.MemorySegment;
import java.util.Objects;

/// Writes an [UnSortedDupKey] as its key followed by its id in unsigned big-endian bytes, the same
/// bytes as [stroom.lmdb.serde.UnSortedDupKeySerde], for a key serde that works only on segments.
///
/// @param <K> The type of the key.
public class UnSortedDupKeySegmentSerde<K> implements SegmentSerde<UnSortedDupKey<K>> {

    private final SegmentSerde<K> keySerde;
    private final int idByteLength;
    private final UnsignedBytes unsignedBytes;

    /// @param keySerde     Writes the key.
    /// @param idByteLength How many bytes the id takes.
    public UnSortedDupKeySegmentSerde(final SegmentSerde<K> keySerde, final int idByteLength) {
        this.keySerde = Objects.requireNonNull(keySerde);
        this.idByteLength = idByteLength;
        this.unsignedBytes = UnsignedBytesInstances.ofLength(idByteLength);
    }

    /// @param keySerde Writes the key. The id takes [UnSortedDupKey#DEFAULT_ID_BYTE_LENGTH] bytes.
    public UnSortedDupKeySegmentSerde(final SegmentSerde<K> keySerde) {
        this(keySerde, UnSortedDupKey.DEFAULT_ID_BYTE_LENGTH);
    }

    @Override
    public void write(final SegmentWriter writer, final UnSortedDupKey<K> unSortedDupKey) {
        keySerde.write(writer, unSortedDupKey.getKey());
        writer.writeUnsigned(unSortedDupKey.getId(), idByteLength);
    }

    /// Reads the key from the rest of the reader but the id at its end. The reader is then at the end.
    @Override
    public UnSortedDupKey<K> read(final SegmentReader reader) {
        final MemorySegment keyBytes = reader.readSlice(reader.remaining() - idByteLength);
        final K key = keySerde.read(keyBytes);
        final long id = reader.readUnsigned(idByteLength);
        return new UnSortedDupKey<>(key, UnsignedLong.of(id, unsignedBytes));
    }

    @Override
    public long initialCapacity() {
        return keySerde.initialCapacity() + idByteLength;
    }
}
