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

package stroom.query.common.v2;

import stroom.query.language.functions.ref.DataWriter;
import stroom.query.language.functions.ref.KryoDataWriter;
import stroom.query.language.functions.ref.StoredValues;
import stroom.query.language.functions.ref.ValueReferenceIndex;

import java.lang.foreign.MemorySegment;
import java.util.function.Consumer;

public class LmdbRowValueFactory {

    private final ValueReferenceIndex valueReferenceIndex;
    private final DataWriterFactory writerFactory;

    private static final int MIN_BUFFER_SIZE = 128;

    // The size that recent new rows have needed. Merged rows can be far larger so are not included, as there can be a
    // great many new rows waiting to be stored, each holding its whole array. This can be changed by many threads at
    // once, but it is only a guess.
    private int newRowBufferSize = MIN_BUFFER_SIZE;

    public LmdbRowValueFactory(final ValueReferenceIndex valueReferenceIndex,
                               final DataWriterFactory writerFactory) {
        this.valueReferenceIndex = valueReferenceIndex;
        this.writerFactory = writerFactory;
    }

    /// Creates a row value from what is written to an output.
    ///
    /// @param expectedSize How many bytes are expected to be written, though more can be.
    /// @param consumer     Writes to the output.
    /// @return The row value: a heap segment over the output's array, which may be larger than the value.
    public MemorySegment useOutput(final int expectedSize, final Consumer<PayloadOutput> consumer) {
        try (final PayloadOutput output = new PayloadOutput(Math.max(MIN_BUFFER_SIZE, expectedSize))) {
            consumer.accept(output);
            return output.toSegment();
        }
    }

    /// Gets how many bytes to expect two row values to take once they are merged.
    ///
    /// @param existingSize The size of the existing row value.
    /// @param newSize      The size of the new row value.
    /// @return The expected size.
    static int getMergedSize(final int existingSize, final int newSize) {
        // The merged row is no bigger than the two rows, so it never needs to grow. The array is dropped once
        // the row is stored, so the room it may not need costs little.
        return Math.addExact(existingSize, newSize);
    }

    /// Creates the value of a new row.
    ///
    /// @param storedValues The values of the row.
    /// @return The row value: a heap segment, as [#useOutput(int, Consumer)] returns.
    public MemorySegment create(final StoredValues storedValues) {
        final MemorySegment value = useOutput(newRowBufferSize, output -> {
            try (final KryoDataWriter writer = writerFactory.create(output)) {
                write(storedValues, writer);
            }
        });
        // Round up, as rows vary in size, and come back down over a few rows after a large one.
        final int size = Integer.highestOneBit(Math.toIntExact(value.byteSize())) << 1;
        newRowBufferSize = Math.max(MIN_BUFFER_SIZE, Math.max(size, newRowBufferSize / 2));
        return value;
    }

    private void write(final StoredValues storedValues,
                       final DataWriter writer) {
        valueReferenceIndex.write(storedValues, writer);
    }
}
