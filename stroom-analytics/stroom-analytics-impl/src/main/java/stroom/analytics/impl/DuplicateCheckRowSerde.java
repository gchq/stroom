/*
 * Copyright 2024 Crown Copyright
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

package stroom.analytics.impl;

import stroom.analytics.shared.DuplicateCheckRow;
import stroom.lmdb.segment.SegmentKryo;
import stroom.lmdb.segment.Segments;
import stroom.query.common.v2.LmdbKV;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import com.esotericsoftware.kryo.io.Input;
import com.esotericsoftware.kryo.io.Output;
import jakarta.inject.Inject;
import net.openhft.hashing.LongHashFunction;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The serialised key is of the form:
 * <pre>{@code <hash bytes (8)><seq no bytes(variable)>}</pre>
 */
public class DuplicateCheckRowSerde {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(DuplicateCheckRowSerde.class);

    private static final int HASH_BYTES = Long.BYTES;

    @Inject
    public DuplicateCheckRowSerde() {
    }

    public LmdbKV createLmdbKV(final DuplicateCheckRow row) {
        final List<String> values = row.getValues();
        final byte[] bytes = serialise(values);
        return createLmdbKV(bytes);
    }

    /**
     * Allow this to be overridden for testing with a simpler hash algo
     */
    protected long createHash(final byte[] bytes) {
        return LongHashFunction.xx3().hashBytes(bytes);
    }

    private LmdbKV createLmdbKV(final byte[] bytes) {
        // Hash the value.
        final long rowHash = createHash(bytes);
        final MemorySegment key = Segments.HEAP_ALLOCATOR.allocate(HASH_BYTES);
        key.set(Segments.BE_LONG, 0, rowHash);

        // TODO : Possibly trim bytes, although should have already happened.
        final MemorySegment value = MemorySegment.ofArray(bytes);

        LOGGER.trace(() -> "Created row (" + rowHash + ", " + Arrays.toString(bytes) + ")");
        return new LmdbKV(null, key, value);
    }

    /// Reads a row from a stored value.
    ///
    /// @param value The value, on the heap or in native memory.
    /// @return The row.
    public DuplicateCheckRow createDuplicateCheckRow(final MemorySegment value) {
        final List<String> values = new ArrayList<>();
        try (final Input input = SegmentKryo.input(value)) {
            while (!input.end()) {
                values.add(input.readString());
            }
        }
        return new DuplicateCheckRow(values);
    }

    private byte[] serialise(final List<String> values) {
        final byte[] bytes;
        try (final Output output = new Output(512, -1)) {
            for (final String value : values) {
                output.writeString(value);
            }
            bytes = output.toBytes();
        }
        return bytes;
    }

    public int getKeyLength() {
        return HASH_BYTES;
    }
}
