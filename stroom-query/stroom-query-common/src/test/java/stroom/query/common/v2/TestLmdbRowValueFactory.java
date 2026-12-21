/*
 * Copyright 2026 Crown Copyright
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

import stroom.query.language.functions.ValString;
import stroom.query.language.functions.ref.StoredValues;
import stroom.query.language.functions.ref.ValReference;
import stroom.query.language.functions.ref.ValueReferenceIndex;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.lang.foreign.MemorySegment;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestLmdbRowValueFactory {

    private static final int LARGE = 100_000;

    private final ValueReferenceIndex valueReferenceIndex = new ValueReferenceIndex();
    private final LmdbRowValueFactory lmdbRowValueFactory = new LmdbRowValueFactory(
            valueReferenceIndex,
            new DataWriterFactory(new ErrorConsumerImpl(), LARGE));

    // Many new rows can wait to be stored at once, so one large merged row must not make them all large.
    @Test
    void testLargeMergedRowDoesNotMakeNewRowsLarge() {
        valueReferenceIndex.addCount("count");
        final StoredValues storedValues = valueReferenceIndex.createStoredValues();

        final MemorySegment before = lmdbRowValueFactory.create(storedValues);
        final MemorySegment merged = lmdbRowValueFactory.useOutput(10, output -> output.write(new byte[LARGE]));
        assertThat(merged.byteSize()).isEqualTo(LARGE);

        final MemorySegment after = lmdbRowValueFactory.create(storedValues);
        assertThat(capacity(after)).isEqualTo(capacity(before)).isLessThan(1000);
        assertThat(after.mismatch(before)).isEqualTo(-1);
    }

    @Test
    void testExpectedSizeIsUsed() {
        final MemorySegment merged = lmdbRowValueFactory.useOutput(LARGE, output -> output.write(new byte[LARGE]));
        assertThat(merged.byteSize()).isEqualTo(LARGE);
        assertThat(capacity(merged)).isEqualTo(LARGE);
    }

    @Test
    void testValueIsOnTheHeap() {
        final MemorySegment value = lmdbRowValueFactory.useOutput(10, output -> output.write(new byte[]{1, 2, 3}));
        assertThat(value.isNative()).isFalse();
        assertThat(value.byteSize()).isEqualTo(3);
    }

    // One large new row must not make every row after it large.
    @Test
    void testLargeNewRowDoesNotKeepNewRowsLarge() {
        final ValReference valReference = valueReferenceIndex.addValue("value");
        final int before = createRow(valReference, 10);
        assertThat(before).isLessThan(1000);

        assertThat(createRow(valReference, LARGE)).isGreaterThanOrEqualTo(LARGE);
        int total = 0;
        for (int i = 0; i < 20; i++) {
            total += createRow(valReference, 10);
        }
        assertThat(total).isLessThan(LARGE * 3);
        assertThat(createRow(valReference, 10)).isEqualTo(before);
    }

    // Rows of about the same size should not have to grow their arrays.
    @Test
    void testArrayIsBigEnoughForRowsOfTheSameSize() {
        final ValReference valReference = valueReferenceIndex.addValue("value");
        createRow(valReference, 5_000);
        final Set<Integer> capacities = new HashSet<>();
        for (int i = 0; i < 100; i++) {
            capacities.add(createRow(valReference, 5_000 - i));
        }
        // An array that had to grow would be twice the size of the others.
        assertThat(capacities).hasSize(1);
    }

    // The merged row is no bigger than both rows together.
    @ParameterizedTest
    @CsvSource({
            "100, 100, 200",
            "700, 700, 1400",
            "1024, 1, 1025",
            "10, 12290, 12300"})
    void testMergedArrayNeverGrows(final int existingSize,
                                   final int newSize,
                                   final int expectedSize) {
        final int size = LmdbRowValueFactory.getMergedSize(existingSize, newSize);
        assertThat(size).isEqualTo(expectedSize);

        final MemorySegment merged = lmdbRowValueFactory.useOutput(size, output -> output.write(new byte[size]));
        assertThat(merged.byteSize()).isEqualTo(size);
        assertThat(capacity(merged)).isEqualTo(Math.max(size, 128));
    }

    @Test
    void testMergedSizeOverflow() {
        assertThatThrownBy(() -> LmdbRowValueFactory.getMergedSize(Integer.MAX_VALUE, 1))
                .isInstanceOf(ArithmeticException.class);
    }

    @Test
    void testWritingFailurePropagates() {
        assertThatThrownBy(() -> lmdbRowValueFactory.useOutput(10, output -> {
            output.write(new byte[LARGE]);
            throw new IllegalStateException("Unable to write");
        }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Unable to write");
    }

    private int createRow(final ValReference valReference, final int length) {
        final StoredValues storedValues = valueReferenceIndex.createStoredValues();
        valReference.set(storedValues, ValString.create("x".repeat(length)));
        return capacity(lmdbRowValueFactory.create(storedValues));
    }

    // The length of the array behind a heap segment.
    private static int capacity(final MemorySegment segment) {
        return ((byte[]) segment.heapBase().orElseThrow()).length;
    }
}
