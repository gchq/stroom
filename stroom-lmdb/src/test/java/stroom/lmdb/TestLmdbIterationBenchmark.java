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

package stroom.lmdb;

import stroom.lmdb.segment.Segments;
import stroom.test.common.PerformanceTest;
import stroom.test.common.TestUtil;
import stroom.test.common.TestUtil.TimedCase;
import stroom.util.io.ByteSize;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lmdbjava.CursorIterable;
import org.lmdbjava.CursorIterable.KeyVal;
import org.lmdbjava.Dbi;
import org.lmdbjava.DbiFlags;
import org.lmdbjava.Env;
import org.lmdbjava.KeyRange;
import org.lmdbjava.Txn;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;

import static org.assertj.core.api.Assertions.assertThat;

/// Times lmdbjava's range iteration, with its ending by address off, at its default and after one
/// entry, and [LmdbIteration]'s interrupt checks, for the range shapes Stroom uses. It needs
/// lmdbjava's default thresholds, so run it on its own:
/// `./gradlew :stroom-lmdb:performanceTest --tests '*TestLmdbIterationBenchmark'`.
@PerformanceTest
class TestLmdbIterationBenchmark {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TestLmdbIterationBenchmark.class);

    private static final int SIZE = 1000;
    private static final int LOOKUPS = 2000;
    private static final int DEFAULT = -1;

    private Env env;
    private Dbi dbi;

    @Test
    void testRanges(@TempDir final Path tempDir) {
        // Run on its own (see the class comment), as other tests in the same JVM can turn ending by
        // address off for every range.
        LmdbJavaThresholds.assertDefaults(TestLmdbIterationBenchmark.class.getSimpleName());
        env = Env.builder()
                .mapSize(ByteSize.ofGibibytes(1).getBytes())
                .open(tempDir);
        try {
            dbi = env.dbiBuilder()
                    .name("test")
                    .defaultComparator()
                    .flags(DbiFlags.MDB_CREATE)
                    .open();
            writeData();
            TestUtil.comparePerformance(6, 5, LOGGER::info, cases().toArray(new TimedCase[0]));
        } finally {
            env.close();
        }
    }

    private List<TimedCase> cases() {
        final Random random = new Random(42);
        final int[] outer = new int[LOOKUPS];
        for (int i = 0; i < LOOKUPS; i++) {
            outer[i] = random.nextInt(SIZE);
        }

        final List<TimedCase> cases = new ArrayList<>();

        // Whole database, one scan.
        addShape(cases, "all", false, 1, (long) SIZE * SIZE,
                (i, t) -> KeyRange.all());
        addShape(cases, "all reverse", false, 1, (long) SIZE * SIZE,
                (i, t) -> KeyRange.allBackward());

        // A long bounded range, 800,000 entries.
        addShape(cases, "long range", true, 1, 800L * SIZE,
                (i, t) -> threshold(KeyRange.builder()
                        .startInclusive(key(100, 0))
                        .stopInclusive(key(899, SIZE - 1)), t).build());
        addShape(cases, "long range reverse", true, 1, 800L * SIZE,
                (i, t) -> threshold(KeyRange.builder()
                        .startInclusive(key(899, SIZE - 1))
                        .stopInclusive(key(100, 0))
                        .reverse(), t).build());

        // Short bounded ranges, 100 entries each.
        addShape(cases, "short range", true, LOOKUPS, LOOKUPS * 100L,
                (i, t) -> threshold(KeyRange.builder()
                        .startInclusive(key(outer[i], 100))
                        .stopInclusive(key(outer[i], 199)), t).build());
        addShape(cases, "short range reverse", true, LOOKUPS, LOOKUPS * 100L,
                (i, t) -> threshold(KeyRange.builder()
                        .startInclusive(key(outer[i], 199))
                        .stopInclusive(key(outer[i], 100))
                        .reverse(), t).build());

        // Prefixes: 1,000 entries, and a whole key (1 entry).
        addShape(cases, "prefix 1000", true, LOOKUPS, LOOKUPS * (long) SIZE,
                (i, t) -> prefixThreshold(KeyRange.builder().prefix(key(outer[i])), t).build());
        addShape(cases, "prefix 1", true, LOOKUPS * 10, LOOKUPS * 10L,
                (i, t) -> prefixThreshold(
                        KeyRange.builder().prefix(key(outer[i % LOOKUPS], i % SIZE)), t).build());

        // The TemporalStateDb/SessionDb lookup: back from a seek key within a prefix, first entry only.
        addSeekFirst(cases, outer);
        return cases;
    }

    /// Adds the cases for one shape: a plain loop over lmdbjava's iterator per threshold (only if
    /// the range has an end, `hasEnd`), and lmdbjava's forEach and [LmdbIteration] at the default.
    /// `count` ranges are read per iteration, built by `range` from the range's index and threshold.
    private void addShape(final List<TimedCase> cases,
                          final String name,
                          final boolean hasEnd,
                          final int count,
                          final long expectedEntries,
                          final BiFunction<Integer, Integer, KeyRange> range) {
        final int[] thresholds = hasEnd
                ? new int[]{0, DEFAULT, 1}
                : new int[]{DEFAULT};
        for (final int threshold : thresholds) {
            final List<KeyRange> ranges = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                ranges.add(range.apply(i, threshold));
            }
            final String label = hasEnd
                    ? "lmdbjava " + name + " " + thresholdName(threshold)
                    : "lmdbjava " + name;
            cases.add(TimedCase.of(label, (round, iterations) -> {
                for (int it = 0; it < iterations; it++) {
                    long entries = 0;
                    try (final Txn txn = env.txnRead()) {
                        for (final KeyRange keyRange : ranges) {
                            try (final CursorIterable iterable = dbi.iterate(txn, keyRange)) {
                                for (final KeyVal keyVal : iterable) {
                                    final MemorySegment key = keyVal.key();
                                    final byte first = key.get(ValueLayout.JAVA_BYTE, 0);
                                    entries += first + 1 - first;
                                }
                            }
                        }
                    }
                    assertThat(entries).isEqualTo(expectedEntries);
                }
            }));
            if (threshold == DEFAULT) {
                // Same counting as LmdbIteration, so the difference is the interrupt check.
                cases.add(TimedCase.of("lmdbjava forEach " + name + " default", (round, iterations) -> {
                    for (int it = 0; it < iterations; it++) {
                        final AtomicLong entries = new AtomicLong();
                        try (final Txn txn = env.txnRead()) {
                            for (final KeyRange keyRange : ranges) {
                                dbi.forEach(txn, keyRange, (k, v) -> entries.incrementAndGet());
                            }
                        }
                        assertThat(entries.get()).isEqualTo(expectedEntries);
                    }
                }));
                cases.add(TimedCase.of("LmdbIteration " + name + " default", (round, iterations) -> {
                    for (int it = 0; it < iterations; it++) {
                        final AtomicLong entries = new AtomicLong();
                        try (final Txn txn = env.txnRead()) {
                            for (final KeyRange keyRange : ranges) {
                                LmdbIteration.forEach(txn, dbi, keyRange, (k, v) -> entries.incrementAndGet());
                            }
                        }
                        assertThat(entries.get()).isEqualTo(expectedEntries);
                    }
                }));
            }
        }
    }

    private void addSeekFirst(final List<TimedCase> cases, final int[] outer) {
        final int lookups = LOOKUPS * 10;
        final List<MemorySegment> seeks = new ArrayList<>();
        final List<MemorySegment> prefixes = new ArrayList<>();
        for (int i = 0; i < lookups; i++) {
            final int o = outer[i % LOOKUPS];
            seeks.add(key(o, i % SIZE));
            prefixes.add(key(o));
        }

        // As Stroom did before lmdbjava 0.10: no stop key, test the prefix by hand.
        cases.add(TimedCase.of("lmdbjava seek first, prefix tested by hand", (round, iterations) -> {
            for (int it = 0; it < iterations; it++) {
                long found = 0;
                try (final Txn txn = env.txnRead()) {
                    for (int i = 0; i < lookups; i++) {
                        try (final CursorIterable iterable = dbi.iterate(txn, KeyRange.builder()
                                .startInclusive(seeks.get(i))
                                .reverse()
                                .build())) {
                            for (final KeyVal keyVal : iterable) {
                                if (Segments.startsWith(keyVal.key(), prefixes.get(i))) {
                                    found++;
                                }
                                break;
                            }
                        }
                    }
                }
                assertThat(found).isEqualTo(lookups);
            }
        }));
        for (final int threshold : new int[]{0, DEFAULT, 1}) {
            cases.add(TimedCase.of("lmdbjava seek first " + thresholdName(threshold), (round, iterations) -> {
                for (int it = 0; it < iterations; it++) {
                    long found = 0;
                    try (final Txn txn = env.txnRead()) {
                        for (int i = 0; i < lookups; i++) {
                            try (final CursorIterable iterable = dbi.iterate(txn, threshold(
                                    KeyRange.builder()
                                            .startInclusive(seeks.get(i))
                                            .stopInclusive(prefixes.get(i))
                                            .reverse(), threshold).build())) {
                                for (final KeyVal ignored : iterable) {
                                    found++;
                                    break;
                                }
                            }
                        }
                    }
                    assertThat(found).isEqualTo(lookups);
                }
            }));
        }
    }

    private static KeyRange.RangeBuilder threshold(final KeyRange.RangeBuilder builder,
                                                   final int threshold) {
        return threshold == DEFAULT
                ? builder
                : builder.addressThreshold(threshold);
    }

    private static KeyRange.PrefixBuilder prefixThreshold(
            final KeyRange.PrefixBuilder builder,
            final int threshold) {
        return threshold == DEFAULT
                ? builder
                : builder.addressThreshold(threshold);
    }

    private static String thresholdName(final int threshold) {
        return switch (threshold) {
            case 0 -> "off";
            case DEFAULT -> "default";
            default -> "after " + threshold;
        };
    }

    private void writeData() {
        try (final Txn txn = env.txnWrite()) {
            final MemorySegment value = MemorySegment.ofArray(new byte[0]);
            for (int i = 0; i < SIZE; i++) {
                for (int j = 0; j < SIZE; j++) {
                    dbi.put(txn, key(i, j), value);
                }
            }
            txn.commit();
        }
    }

    /// The ints as big-endian bytes in native memory, as LMDB's own keys are.
    private static MemorySegment key(final int... ints) {
        final MemorySegment segment = Arena.ofAuto().allocate((long) ints.length * Integer.BYTES);
        for (int index = 0; index < ints.length; index++) {
            segment.set(Segments.BE_INT, (long) index * Integer.BYTES, ints[index]);
        }
        return segment;
    }
}
