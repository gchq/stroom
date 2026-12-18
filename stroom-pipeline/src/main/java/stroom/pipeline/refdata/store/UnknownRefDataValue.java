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

import java.lang.foreign.MemorySegment;

/// A value whose type is not known, held as bytes.
public class UnknownRefDataValue implements RefDataValue {

    public static final byte TYPE_ID = -1;

    private final MemorySegment value;

    /// @param value The value's bytes, or null.
    public UnknownRefDataValue(final MemorySegment value) {
        this.value = value;
    }

    /// @return The value's bytes, or null.
    public MemorySegment getValue() {
        return value;
    }

    @Override
    public long getValueHashCode(final ValueStoreHashAlgorithm valueStoreHashAlgorithm) {
        return 0;
    }

    @Override
    public byte getTypeId() {
        return TYPE_ID;
    }

    @Override
    public String toString() {
        return Segments.info(value);
    }

    @Override
    public boolean isNullValue() {
        return value == null || value.byteSize() == 0;
    }
}
