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
import stroom.lmdb.segment.SegmentWriter;
import stroom.pipeline.refdata.store.RefDataValue;
import stroom.pipeline.refdata.store.UnknownRefDataValue;

import jakarta.inject.Inject;

import java.lang.foreign.MemorySegment;

/// Writes any [RefDataValue] with the serde for its type. Its bytes do not say what type they are,
/// so reading needs the type, or gives an [UnknownRefDataValue].
public class GenericRefDataValueSerde implements RefDataValueSerde {

    private final RefDataValueSerdeFactory refDataValueSerdeFactory;

    @Inject
    public GenericRefDataValueSerde(final RefDataValueSerdeFactory refDataValueSerdeFactory) {
        this.refDataValueSerdeFactory = refDataValueSerdeFactory;
    }

    /// Reads the rest of the reader as a value of unknown type.
    @Override
    public RefDataValue read(final SegmentReader reader) {
        return new UnknownRefDataValue(reader.readRest());
    }

    /// @param bytes  A value's bytes.
    /// @param typeId The value's type.
    /// @return The value.
    public RefDataValue read(final MemorySegment bytes, final byte typeId) {
        return refDataValueSerdeFactory.deserialize(bytes, typeId);
    }

    @Override
    public void write(final SegmentWriter writer, final RefDataValue refDataValue) {
        refDataValueSerdeFactory.get(refDataValue).write(writer, refDataValue);
    }
}
