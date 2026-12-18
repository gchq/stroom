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

package stroom.lmdb.serde;

import stroom.lmdb.segment.SegmentKryo;
import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentSerde;
import stroom.lmdb.segment.SegmentWriter;

import com.esotericsoftware.kryo.io.Input;
import com.esotericsoftware.kryo.io.Output;


public abstract class AbstractKryoSerde<T> implements SegmentSerde<T>, KryoSerializer<T> {

    public static final int VARIABLE_LENGTH_LONG_BYTES = 9;
    public static final int BOOLEAN_BYTES = 1;

    @Override
    public void write(final SegmentWriter writer, final T object) {
        try (final Output output = SegmentKryo.output(writer)) {
            write(output, object);
        }
    }

    /// Reads a value from the rest of the reader, which is then at the end.
    @Override
    public T read(final SegmentReader reader) {
        try (final Input input = SegmentKryo.input(reader.readRest())) {
            return read(input);
        }
    }
}
