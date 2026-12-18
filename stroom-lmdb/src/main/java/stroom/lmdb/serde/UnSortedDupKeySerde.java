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

package stroom.lmdb.serde;

import stroom.lmdb.UnSortedDupKey;
import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentSerde;
import stroom.lmdb.segment.SegmentWriter;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;

public class UnSortedDupKeySerde<K> implements Serde<UnSortedDupKey<K>>, SegmentSerde<UnSortedDupKey<K>> {

    private final UnsignedBytes unsignedBytes;
    private final Serde<K> keySerde;
    private final int idByteLength;

    public UnSortedDupKeySerde(final Serde<K> keySerde, final int idByteLength) {
        this.keySerde = keySerde;
        this.idByteLength = idByteLength;
        this.unsignedBytes = UnsignedBytesInstances.ofLength(idByteLength);
    }

    public UnSortedDupKeySerde(final Serde<K> keySerde) {
        this(keySerde, UnSortedDupKey.DEFAULT_ID_BYTE_LENGTH);
    }

    @Override
    public UnSortedDupKey<K> deserialize(final ByteBuffer byteBuffer) {
        final ByteBuffer keyBuffer = byteBuffer.slice(
                0,
                byteBuffer.remaining() - idByteLength);
        final K key = keySerde.deserialize(keyBuffer);
        final long id = unsignedBytes.get(byteBuffer, byteBuffer.remaining() - idByteLength);
        return new UnSortedDupKey<>(key, UnsignedLong.of(id, unsignedBytes));
    }

    @Override
    public void serialize(final ByteBuffer byteBuffer, final UnSortedDupKey<K> unSortedDupKey) {
        final ByteBuffer keyBuffer = byteBuffer.slice();
        keySerde.serialize(keyBuffer, unSortedDupKey.getKey());
        byteBuffer.position(keyBuffer.remaining());
        unsignedBytes.put(byteBuffer, unSortedDupKey.getId());
        byteBuffer.flip();
    }

    @Override
    public int getBufferCapacity() {
        return idByteLength + keySerde.getBufferCapacity();
    }

    @Override
    public void write(final SegmentWriter writer, final UnSortedDupKey<K> unSortedDupKey) {
        segmentKeySerde().write(writer, unSortedDupKey.getKey());
        writer.writeUnsigned(unSortedDupKey.getId(), idByteLength);
    }

    /// Reads the key from the rest of the reader but the id at its end. The reader is then at the end.
    @Override
    public UnSortedDupKey<K> read(final SegmentReader reader) {
        final MemorySegment keySegment = reader.readSlice(reader.remaining() - idByteLength);
        final K key = segmentKeySerde().read(keySegment);
        final long id = reader.readUnsigned(idByteLength);
        return new UnSortedDupKey<>(key, UnsignedLong.of(id, unsignedBytes));
    }

    @Override
    public long initialCapacity() {
        return idByteLength + (keySerde instanceof final SegmentSerde<?> segmentSerde
                ? segmentSerde.initialCapacity()
                : SegmentSerde.DEFAULT_INITIAL_CAPACITY);
    }

    @SuppressWarnings("unchecked")
    private SegmentSerde<K> segmentKeySerde() {
        if (keySerde instanceof final SegmentSerde<?> segmentSerde) {
            return (SegmentSerde<K>) segmentSerde;
        }
        throw new UnsupportedOperationException("Key serde " + keySerde.getClass().getName()
                                                + " does not implement SegmentSerde");
    }
}
