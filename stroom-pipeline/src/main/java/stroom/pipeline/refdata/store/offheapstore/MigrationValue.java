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

package stroom.pipeline.refdata.store.offheapstore;

import stroom.lmdb.segment.Segments;
import stroom.pipeline.refdata.store.StagingValue;
import stroom.pipeline.refdata.store.ValueStoreHashAlgorithm;

import java.lang.foreign.MemorySegment;
import java.util.Objects;

/// A value read from one store to be put in another. Unlike other staging values its bytes are
/// only the value, without the type and hash.
class MigrationValue implements StagingValue {

    private final byte typeId;
    private final MemorySegment valueBytes;
    private final ValueStoreHashAlgorithm valueStoreHashAlgorithm;
    private Long valueHash;

    /// @param typeId                  The value's type.
    /// @param valueBytes              The value's bytes, kept not copied.
    /// @param valueStoreHashAlgorithm Hashes the value.
    MigrationValue(final byte typeId,
                   final MemorySegment valueBytes,
                   final ValueStoreHashAlgorithm valueStoreHashAlgorithm) {
        this(typeId, valueBytes, valueStoreHashAlgorithm, null);
    }

    private MigrationValue(final byte typeId,
                           final MemorySegment valueBytes,
                           final ValueStoreHashAlgorithm valueStoreHashAlgorithm,
                           final Long valueHash) {
        this.typeId = typeId;
        this.valueBytes = Objects.requireNonNull(valueBytes);
        this.valueStoreHashAlgorithm = Objects.requireNonNull(valueStoreHashAlgorithm);
        this.valueHash = valueHash;
    }

    @Override
    public long getValueHashCode(final ValueStoreHashAlgorithm valueStoreHashAlgorithm) {
        Objects.requireNonNull(valueStoreHashAlgorithm);
        if (valueStoreHashAlgorithm.getClass().equals(this.valueStoreHashAlgorithm.getClass())) {
            return getValueHashCode();
        } else {
            return valueStoreHashAlgorithm.hash(valueBytes);
        }
    }

    @Override
    public boolean isNullValue() {
        return false;
    }

    @Override
    public long getValueHashCode() {
        if (valueHash == null) {
            valueHash = valueStoreHashAlgorithm.hash(valueBytes);
        }
        return valueHash;
    }

    @Override
    public byte getTypeId() {
        return typeId;
    }

    @Override
    public int size() {
        return Math.toIntExact(valueBytes.byteSize());
    }

    @Override
    public MemorySegment getValueBytes() {
        return valueBytes;
    }

    @Override
    public MemorySegment getFullBytes() {
        return valueBytes;
    }

    @Override
    public StagingValue copy() {
        return new MigrationValue(
                typeId, Segments.heapCopy(valueBytes), valueStoreHashAlgorithm, valueHash);
    }

    @Override
    public String toString() {
        return "MigrationValue{typeId=" + typeId + ", valueBytes=" + Segments.info(valueBytes) + "}";
    }
}
