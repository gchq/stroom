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

package stroom.pipeline.refdata.store.offheapstore.serdes;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentSerde;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.segment.Segments;
import stroom.pipeline.refdata.store.FastInfosetValue;
import stroom.pipeline.refdata.store.NullValue;
import stroom.pipeline.refdata.store.RefDataValue;
import stroom.pipeline.refdata.store.StagingValue;
import stroom.pipeline.refdata.store.StagingValueImpl;
import stroom.pipeline.refdata.store.StringValue;
import stroom.pipeline.refdata.store.ValueStoreHashAlgorithm;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Objects;

/**
 * <pre>{@code
 * <typeId><valueHash><value bytes...>
 * <1 byte><8 bytes  ><variable     >
 * }</pre>
 */
public class StagingValueSerde implements SegmentSerde<StagingValue> {

    private static final int TYPE_ID_OFFSET = 0;

    /// Reads the rest of the reader, keeping the bytes rather than copying them.
    @Override
    public StagingValue read(final SegmentReader reader) {
        return new StagingValueImpl(reader.readRest());
    }

    @Override
    public void write(final SegmentWriter writer, final StagingValue stagingValue) {
        Objects.requireNonNull(stagingValue);
        writer.writeBytes(stagingValue.getFullBytes());
    }

    /// @param bytes A serialised [StagingValue].
    /// @return Its type id.
    public static byte extractTypeId(final MemorySegment bytes) {
        return bytes.get(ValueLayout.JAVA_BYTE, TYPE_ID_OFFSET);
    }

    /// @param bytes A serialised [StagingValue].
    /// @return Its value hash.
    public static long extractValueHash(final MemorySegment bytes) {
        return bytes.get(Segments.BE_LONG, StagingValue.VALUE_HASH_OFFSET);
    }

    /// @param valueStoreHashAlgorithm Hashes the value.
    /// @param refDataValue            A string, FastInfoset or null value.
    /// @return The value as a staging value on the heap.
    public static StagingValue convert(final ValueStoreHashAlgorithm valueStoreHashAlgorithm,
                                       final RefDataValue refDataValue) {
        final MemorySegment valueBytes = switch (refDataValue) {
            case final StringValue stringValue -> MemorySegment.ofArray(StringValueSerde.toBytes(stringValue));
            case final FastInfosetValue fastInfosetValue -> fastInfosetValue.getBytes();
            case final NullValue ignored -> MemorySegment.ofArray(new byte[0]);
            default -> throw new IllegalArgumentException(
                    "Unexpected type " + refDataValue.getClass().getSimpleName());
        };
        final MemorySegment fullBytes = MemorySegment.ofArray(
                new byte[Math.toIntExact(StagingValue.META_LENGTH + valueBytes.byteSize())]);
        fullBytes.set(ValueLayout.JAVA_BYTE, StagingValue.TYPE_ID_OFFSET, refDataValue.getTypeId());
        fullBytes.set(Segments.BE_LONG,
                StagingValue.VALUE_HASH_OFFSET,
                refDataValue.getValueHashCode(valueStoreHashAlgorithm));
        MemorySegment.copy(valueBytes, 0, fullBytes, StagingValue.VALUE_OFFSET, valueBytes.byteSize());
        return new StagingValueImpl(fullBytes);
    }
}
