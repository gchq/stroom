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

package stroom.pipeline.refdata.store;

import stroom.lmdb.segment.Segments;
import stroom.util.logging.LogUtil;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Objects;

/// A value held as FastInfoset bytes. The bytes are kept, not copied: when they come from LMDB they
/// are valid only in the transaction that read them, so use [#copy()] to keep the value longer.
public class FastInfosetValue implements RefDataValue {

    public static final byte TYPE_ID = 1;

    private final MemorySegment fastInfosetBytes;
    private volatile Long fastInfosetValueHash = null;
    private volatile ValueStoreHashAlgorithm valueStoreHashAlgorithm = null;

    /// @param fastInfosetBytes The FastInfoset bytes.
    public FastInfosetValue(final MemorySegment fastInfosetBytes) {
        this.fastInfosetBytes = Objects.requireNonNull(fastInfosetBytes);
    }

    /// @param fastInfosetBytes        The FastInfoset bytes.
    /// @param valueHash               Their hash, already known.
    /// @param valueStoreHashAlgorithm The algorithm the hash came from.
    public FastInfosetValue(final MemorySegment fastInfosetBytes,
                            final long valueHash,
                            final ValueStoreHashAlgorithm valueStoreHashAlgorithm) {
        this.fastInfosetBytes = Objects.requireNonNull(fastInfosetBytes);
        this.fastInfosetValueHash = valueHash;
        this.valueStoreHashAlgorithm = Objects.requireNonNull(valueStoreHashAlgorithm);
    }

    /// @param stagingValue A staging value of this type, whose value bytes are kept.
    public FastInfosetValue(final StagingValue stagingValue) {
        final int typeId = stagingValue.getTypeId();
        if (TYPE_ID != typeId) {
            throw new RuntimeException(LogUtil.message("Expecting type {}, got {}", FastInfosetValue.TYPE_ID, typeId));
        }
        this.fastInfosetBytes = stagingValue.getValueBytes();
        this.fastInfosetValueHash = stagingValue.getValueHashCode();
    }

    /// @param fastInfosetBytes The FastInfoset bytes, kept not copied.
    /// @return The value.
    public static FastInfosetValue wrap(final MemorySegment fastInfosetBytes) {
        return new FastInfosetValue(fastInfosetBytes);
    }

    @Override
    public byte getTypeId() {
        return TYPE_ID;
    }

    @Override
    public boolean isNullValue() {
        return fastInfosetBytes.byteSize() == 0;
    }

    @Override
    public long getValueHashCode(final ValueStoreHashAlgorithm valueStoreHashAlgorithm) {
        if (fastInfosetValueHash == null) {
            fastInfosetValueHash = valueStoreHashAlgorithm.hash(fastInfosetBytes);
            this.valueStoreHashAlgorithm = valueStoreHashAlgorithm;
            return fastInfosetValueHash;
        } else if (valueStoreHashAlgorithm != null
                   && !Objects.equals(this.valueStoreHashAlgorithm, valueStoreHashAlgorithm)) {
            return valueStoreHashAlgorithm.hash(fastInfosetBytes);
        } else {
            return fastInfosetValueHash;
        }
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final FastInfosetValue that = (FastInfosetValue) o;
        return Segments.contentEquals(fastInfosetBytes, that.fastInfosetBytes);
    }

    @Override
    public int hashCode() {
        int hash = 1;
        final long size = fastInfosetBytes.byteSize();
        for (long i = 0; i < size; i++) {
            hash = 31 * hash + fastInfosetBytes.get(ValueLayout.JAVA_BYTE, i);
        }
        return hash;
    }

    /// @return The FastInfoset bytes.
    public MemorySegment getBytes() {
        return fastInfosetBytes;
    }

    /// @return A copy on the heap, independent of this value's memory and lifetime.
    public FastInfosetValue copy() {
        final MemorySegment heapBytes = MemorySegment.ofArray(Segments.toBytes(fastInfosetBytes));
        return fastInfosetValueHash == null || valueStoreHashAlgorithm == null
                ? new FastInfosetValue(heapBytes)
                : new FastInfosetValue(heapBytes, fastInfosetValueHash, valueStoreHashAlgorithm);
    }

    /// @return The number of bytes.
    public int size() {
        return Math.toIntExact(fastInfosetBytes.byteSize());
    }

    @Override
    public String toString() {
        return "FastInfosetValue{" +
               "fastInfosetBytes=" + Segments.info(fastInfosetBytes) +
               '}';
    }
}
