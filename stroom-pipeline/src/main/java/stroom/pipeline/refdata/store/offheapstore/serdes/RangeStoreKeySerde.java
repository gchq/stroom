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
import stroom.pipeline.refdata.store.offheapstore.RangeStoreKey;
import stroom.pipeline.refdata.store.offheapstore.UID;
import stroom.util.logging.LogUtil;
import stroom.util.shared.Range;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.util.Objects;

/**
 * <pre>{@code
 * < mapUid ><rangeFromInc><rangeToExc>
 * < 4 bytes>< 8 bytes    >< 8 bytes  >
 * }</pre>
 */
public class RangeStoreKeySerde implements SegmentSerde<RangeStoreKey> {

    public static final int UID_OFFSET = 0;
    public static final int RANGE_FROM_OFFSET = UID_OFFSET + UID.UID_ARRAY_LENGTH;
    public static final int RANGE_TO_OFFSET = RANGE_FROM_OFFSET + Long.BYTES;

    private static final int BUFFER_CAPACITY = UID.UID_ARRAY_LENGTH + (Long.BYTES * 2);

    @Override
    public RangeStoreKey read(final SegmentReader reader) {
        final UID mapUid = UID.read(reader);
        final long rangeFromInc = reader.readLong();
        final long rangeToExc = reader.readLong();
        return new RangeStoreKey(mapUid, new Range<>(rangeFromInc, rangeToExc));
    }

    @Override
    public void write(final SegmentWriter writer, final RangeStoreKey rangeStoreKey) {
        rangeStoreKey.getMapUid().write(writer);
        final Range<Long> range = rangeStoreKey.getKeyRange();
        writer.writeLong(range.getFrom());
        writer.writeLong(range.getTo());
    }

    /// @param keyBytes         A serialised [RangeStoreKey].
    /// @param mapDefinitionUid The map it should be in.
    /// @param key              The key to test.
    /// @return Where the key is in relation to the range.
    public static CompareResult isKeyInRange(final MemorySegment keyBytes,
                                             final UID mapDefinitionUid,
                                             final long key) {
        if (UID.read(keyBytes, UID_OFFSET).equals(mapDefinitionUid)) {
            final long rangeFromInc = keyBytes.get(Segments.BE_LONG, RANGE_FROM_OFFSET);
            if (key >= rangeFromInc) {
                final long rangeToExc = keyBytes.get(Segments.BE_LONG, RANGE_TO_OFFSET);
                if (key < rangeToExc) {
                    return CompareResult.IN_RANGE;
                } else {
                    return CompareResult.ABOVE_RANGE;
                }
            } else {
                return CompareResult.BELOW_RANGE;
            }
        } else {
            return CompareResult.MAP_UID_MISMATCH;
        }
    }

    /// @param allocator Where the bytes go.
    /// @param key       A key.
    /// @return The map UID part of the key, the prefix of every key in that map.
    public MemorySegment serializeWithoutRangePart(final SegmentAllocator allocator, final RangeStoreKey key) {
        final MemorySegment bytes = allocator.allocate(UID.UID_ARRAY_LENGTH);
        key.getMapUid().write(bytes, 0);
        return bytes;
    }

    /// @param keyBytes A serialised [RangeStoreKey].
    /// @return Its map UID.
    public UID extractUid(final MemorySegment keyBytes) {
        return UID.read(keyBytes, UID_OFFSET);
    }

    /// @param source    A serialised [RangeStoreKey].
    /// @param allocator Where the copy goes.
    /// @param newUid    The map UID to give it.
    /// @return A copy of the key with the new map UID.
    public static MemorySegment copyWithNewUid(final MemorySegment source,
                                               final SegmentAllocator allocator,
                                               final UID newUid) {
        Objects.requireNonNull(source);
        Objects.requireNonNull(newUid);
        if (source.byteSize() != BUFFER_CAPACITY) {
            throw new RuntimeException(LogUtil.message("Expecting a range key of {} bytes, found {}",
                    BUFFER_CAPACITY, Segments.info(source)));
        }
        final MemorySegment copy = allocator.allocate(BUFFER_CAPACITY);
        newUid.write(copy, 0);
        MemorySegment.copy(source, RANGE_FROM_OFFSET, copy, RANGE_FROM_OFFSET, Long.BYTES * 2);
        return copy;
    }

    @Override
    public long initialCapacity() {
        return BUFFER_CAPACITY;
    }

    public enum CompareResult {
        MAP_UID_MISMATCH,
        IN_RANGE,
        ABOVE_RANGE,
        BELOW_RANGE
    }
}
