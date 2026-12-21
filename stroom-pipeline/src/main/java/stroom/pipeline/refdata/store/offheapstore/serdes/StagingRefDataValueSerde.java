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
import stroom.pipeline.refdata.store.RefDataValue;
import stroom.pipeline.refdata.store.ValueStoreHashAlgorithm;
import stroom.pipeline.refdata.store.offheapstore.StagingRefDataValue;

import jakarta.inject.Inject;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * <pre>{@code
 * <typeId><valueHash><value bytes...>
 * <1 byte><8 bytes  ><variable     >
 * }</pre>
 */
public class StagingRefDataValueSerde implements SegmentSerde<StagingRefDataValue> {

    private static final int TYPE_ID_OFFSET = 0;
    private static final int VALUE_HASH_OFFSET = TYPE_ID_OFFSET + Byte.BYTES;

    private final GenericRefDataValueSerde genericRefDataValueSerde;
    private final ValueStoreHashAlgorithm valueStoreHashAlgorithm;

    @Inject
    public StagingRefDataValueSerde(final GenericRefDataValueSerde genericRefDataValueSerde,
                                    final ValueStoreHashAlgorithm valueStoreHashAlgorithm) {
        this.genericRefDataValueSerde = genericRefDataValueSerde;
        this.valueStoreHashAlgorithm = valueStoreHashAlgorithm;
    }

    /// Reads the value from the rest of the reader, keeping its bytes rather than copying them.
    @Override
    public StagingRefDataValue read(final SegmentReader reader) {
        final byte typeId = reader.readByte();
        // The hash is not needed to build the value
        reader.readLong();
        final RefDataValue refDataValue = genericRefDataValueSerde.read(reader.readRest(), typeId);
        return new StagingRefDataValue(typeId, refDataValue);
    }

    @Override
    public void write(final SegmentWriter writer, final StagingRefDataValue stagingRefDataValue) {
        final RefDataValue refDataValue = stagingRefDataValue.getRefDataValue();
        writer.writeByte(stagingRefDataValue.getTypeId());
        writer.writeLong(refDataValue.getValueHashCode(valueStoreHashAlgorithm));
        genericRefDataValueSerde.write(writer, refDataValue);
    }

    /// @param bytes A serialised [StagingRefDataValue].
    /// @return Its type id.
    public byte extractTypeId(final MemorySegment bytes) {
        return bytes.get(ValueLayout.JAVA_BYTE, TYPE_ID_OFFSET);
    }

    /// @param bytes A serialised [StagingRefDataValue].
    /// @return Its value hash.
    public long extractValueHash(final MemorySegment bytes) {
        return bytes.get(Segments.BE_LONG, VALUE_HASH_OFFSET);
    }
}
