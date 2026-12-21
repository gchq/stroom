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
import stroom.lmdb.serde.UnsignedBytes;
import stroom.lmdb.serde.UnsignedBytesInstances;
import stroom.pipeline.refdata.store.offheapstore.ValueStoreMeta;
import stroom.util.logging.LogUtil;
import stroom.util.shared.ModelStringUtil;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.lang.foreign.ValueLayout;

/**
 * <pre>{@code
 * <typeId><referenceCount>
 * <1 byte><3 bytes>
 * }</pre>
 */
public class ValueStoreMetaSerde implements SegmentSerde<ValueStoreMeta> {

    private static final UnsignedBytes REF_COUNT_UNSIGNED_BYTES = UnsignedBytesInstances.THREE;
    private static final int REFERENCE_COUNT_BYTES = REF_COUNT_UNSIGNED_BYTES.length();

    private static final int TYPE_ID_OFFSET = 0;
    private static final int TYPE_ID_BYTES = 1;
    private static final int REFERENCE_COUNT_OFFSET = TYPE_ID_OFFSET + TYPE_ID_BYTES;
    public static final int REFERENCE_COUNT_END_OFFSET = REFERENCE_COUNT_OFFSET + REFERENCE_COUNT_BYTES - 1;
    private static final int BUFFER_CAPACITY = TYPE_ID_BYTES + REFERENCE_COUNT_BYTES;

    @Override
    public long initialCapacity() {
        return BUFFER_CAPACITY;
    }

    @Override
    public ValueStoreMeta read(final SegmentReader reader) {
        return new ValueStoreMeta(
                reader.readByte(),
                (int) reader.readUnsigned(REFERENCE_COUNT_BYTES));
    }

    @Override
    public void write(final SegmentWriter writer, final ValueStoreMeta valueStoreMeta) {
        writer.writeByte(valueStoreMeta.getTypeId());
        writer.writeUnsigned(valueStoreMeta.getReferenceCount(), REFERENCE_COUNT_BYTES);
    }

    /// @param bytes A serialised [ValueStoreMeta].
    /// @return Its type id.
    public byte extractTypeId(final MemorySegment bytes) {
        return bytes.get(ValueLayout.JAVA_BYTE, TYPE_ID_OFFSET);
    }

    /// @param bytes A serialised [ValueStoreMeta].
    /// @return Its reference count.
    public int extractReferenceCount(final MemorySegment bytes) {
        return (int) REF_COUNT_UNSIGNED_BYTES.get(bytes, REFERENCE_COUNT_OFFSET);
    }

    /// @param bytes A serialised [ValueStoreMeta].
    /// @return Whether its reference count is 0 or 1.
    public boolean isLastReference(final MemorySegment bytes) {
        return extractReferenceCount(bytes) <= 1;
    }

    /// @param source    A serialised [ValueStoreMeta].
    /// @param allocator Where the copy goes.
    /// @return A copy with the reference count one lower.
    public MemorySegment cloneAndDecrementRefCount(final MemorySegment source, final SegmentAllocator allocator) {
        final int count = extractReferenceCount(source);
        if (count <= 0) {
            throw new RuntimeException(LogUtil.message(
                    "Error decrementing reference count. Current value {}. Can't decrement without overflowing",
                    count));
        }
        return cloneWithRefCount(source, allocator, count - 1L);
    }

    /// @param source    A serialised [ValueStoreMeta].
    /// @param allocator Where the copy goes.
    /// @return A copy with the reference count one higher.
    public MemorySegment cloneAndIncrementRefCount(final MemorySegment source, final SegmentAllocator allocator) {
        final int count = extractReferenceCount(source);
        if (count >= REF_COUNT_UNSIGNED_BYTES.getMaxVal()) {
            throw new RuntimeException(LogUtil.message(
                    "Error incrementing reference count. Current value {}. Can't increment without overflowing. "
                    + "Maximum value is {}",
                    ModelStringUtil.formatCsv(count),
                    ModelStringUtil.formatCsv(REF_COUNT_UNSIGNED_BYTES.getMaxVal())));
        }
        return cloneWithRefCount(source, allocator, count + 1L);
    }

    public static long getMaxReferenceCount() {
        return REF_COUNT_UNSIGNED_BYTES.maxValue();
    }

    private MemorySegment cloneWithRefCount(final MemorySegment source,
                                            final SegmentAllocator allocator,
                                            final long newCount) {
        final MemorySegment copy = allocator.allocate(source.byteSize());
        MemorySegment.copy(source, 0, copy, 0, source.byteSize());
        Segments.putUnsigned(copy, REFERENCE_COUNT_OFFSET, REFERENCE_COUNT_BYTES, newCount);
        return copy;
    }
}
