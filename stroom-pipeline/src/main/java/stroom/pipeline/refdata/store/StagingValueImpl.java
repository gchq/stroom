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

package stroom.pipeline.refdata.store;

import stroom.lmdb.segment.Segments;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Objects;

/**
 * A staging value held in byte form
 * <pre>{@code
 * <type ID byte><hash code long><value bytes................>
 * }</pre>
 */
public class StagingValueImpl implements StagingValue {

    private final MemorySegment fullBytes;
    private final MemorySegment valueBytes;

    /// @param fullBytes The type, hash and value. Kept, not copied, so its lifetime is this value's.
    public StagingValueImpl(final MemorySegment fullBytes) {
        this.fullBytes = Objects.requireNonNull(fullBytes);
        this.valueBytes = fullBytes.asSlice(VALUE_OFFSET);
    }

    @Override
    public long getValueHashCode() {
        return fullBytes.get(Segments.BE_LONG, VALUE_HASH_OFFSET);
    }

    @Override
    public long getValueHashCode(final ValueStoreHashAlgorithm valueStoreHashAlgorithm) {
        return valueStoreHashAlgorithm.hash(valueBytes);
    }

    @Override
    public byte getTypeId() {
        return fullBytes.get(ValueLayout.JAVA_BYTE, TYPE_ID_OFFSET);
    }

    @Override
    public boolean isNullValue() {
        return NullValue.TYPE_ID == getTypeId()
                || valueBytes.byteSize() == 0;
    }

    @Override
    public MemorySegment getValueBytes() {
        return valueBytes;
    }

    @Override
    public MemorySegment getFullBytes() {
        return fullBytes;
    }

    @Override
    public int size() {
        return Math.toIntExact(fullBytes.byteSize());
    }

    @Override
    public StagingValue copy() {
        return new StagingValueImpl(MemorySegment.ofArray(Segments.toBytes(fullBytes)));
    }

    @Override
    public String toString() {
        return "StagingValueImpl{" +
                "typeId=" + getTypeId() +
                ", valueHash=" + getValueHashCode() +
                ", bytes=" + Segments.info(fullBytes) +
                '}';
    }
}
