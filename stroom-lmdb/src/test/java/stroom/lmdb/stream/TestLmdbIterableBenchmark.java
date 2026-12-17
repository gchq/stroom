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

package stroom.lmdb.stream;

import stroom.bytebuffer.ByteBufferUtils;
import stroom.lmdb.LmdbIteration;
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

import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

/// Times Stroom's own range iteration ([LmdbIterable]) against lmdbjava's, with lmdbjava's ending by
/// address off, at its default and after one entry, for the range shapes Stroom uses. It needs
/// lmdbjava's default thresholds, so run it on its own:
/// `./gradlew :stroom-lmdb:performanceTest --tests '*TestLmdbIterableBenchmark'`.
@PerformanceTest
class TestLmdbIterableBenchmark {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TestLmdbIterableBenchmark.class);

    private static final int SIZE = 1000;
    private static final int LOOKUPS = 2000;
    private static final int DEFAULT = -1;

    private Env<ByteBuffer> env;
    private Dbi<ByteBuffer> dbi;

    @Test
    void testRanges(@TempDir final Path tempDir) {
        // Run on its own (see the class comment), as other tests in the same JVM can turn ending by
        // address off for every range.
        LmdbJavaThresholds.assertDefaults(TestLmdbIterableBenchmark.class.getSimpleName());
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
                i -> LmdbKeyRange.all(),
                t -> KeyRange.all());
        addShape(cases, "all reverse", false, 1, (long) SIZE * SIZE,
                i -> LmdbKeyRange.allReverse(),
                t -> KeyRange.allBackward());

        // A long bounded range, 800,000 entries.
        addShape(cases, "long range", true, 1, 800L * SIZE,
                i -> LmdbKeyRange.builder().start(key(100, 0)).stop(key(899, SIZE - 1)).build(),
                t -> threshold(KeyRange.builder()
                        .startInclusive(key(100, 0))
                        .stopInclusive(key(899, SIZE - 1)), t).build());
        addShape(cases, "long range reverse", true, 1, 800L * SIZE,
                i -> LmdbKeyRange.builder().start(key(899, SIZE - 1)).stop(key(100, 0)).reverse().build(),
                t -> threshold(KeyRange.builder()
                        .startInclusive(key(899, SIZE - 1))
                        .stopInclusive(key(100, 0))
                        .reverse(), t).build());

        // Short bounded ranges, 100 entries each.
        addShape(cases, "short range", true, LOOKUPS, LOOKUPS * 100L,
                i -> LmdbKeyRange.builder().start(key(outer[i], 100)).stop(key(outer[i], 199)).build(),
                t -> null);
        addShape(cases, "short range reverse", true, LOOKUPS, LOOKUPS * 100L,
                i -> LmdbKeyRange.builder().start(key(outer[i], 199)).stop(key(outer[i], 100)).reverse().build(),
                t -> null);

        // Prefixes: 1,000 entries, and a whole key (1 entry).
        addShape(cases, "prefix 1000", true, LOOKUPS, LOOKUPS * (long) SIZE,
                i -> LmdbKeyRange.builder().prefix(key(outer[i])).build(),
                t -> null);
        addShape(cases, "prefix 1", true, LOOKUPS * 10, LOOKUPS * 10L,
                i -> LmdbKeyRange.builder().prefix(key(outer[i % LOOKUPS], i % SIZE)).build(),
                t -> null);

        // The TemporalStateDb/SessionDb lookup: back from a seek key within a prefix, first entry only.
        addSeekFirst(cases, outer);
        return cases;
    }

    /// Adds one case per implementation for a shape; lmdbjava is timed per threshold only if the
    /// range has an end (`hasEnd`). `count` ranges are read per iteration, built by
    /// `stroomRange` (Stroom) and the matching lmdbjava range. For lmdbjava the range is built from
    /// the Stroom range's fields when `lmdbjavaRange` returns null.
    private void addShape(final List<TimedCase> cases,
                          final String name,
                          final boolean hasEnd,
                          final int count,
                          final long expectedEntries,
                          final Function<Integer, LmdbKeyRange> stroomRange,
                          final Function<Integer, KeyRange<ByteBuffer>> fixedLmdbjavaRange) {
        final List<LmdbKeyRange> stroomRanges = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            stroomRanges.add(stroomRange.apply(i));
        }

        cases.add(TimedCase.of("Stroom " + name, (round, iterations) -> {
            for (int it = 0; it < iterations; it++) {
                long entries = 0;
                try (final Txn<ByteBuffer> txn = env.txnRead()) {
                    for (final LmdbKeyRange range : stroomRanges) {
                        try (final LmdbIterable iterable = LmdbIterable.create(txn, dbi, range)) {
                            for (final LmdbEntry entry : iterable) {
                                entries += entry.getKey().get(0) + 1 - entry.getKey().get(0);
                            }
                        }
                    }
                }
                assertThat(entries).isEqualTo(expectedEntries);
            }
        }));

        final int[] thresholds = hasEnd
                ? new int[]{0, DEFAULT, 1}
                : new int[]{DEFAULT};
        for (final int threshold : thresholds) {
            final List<KeyRange<ByteBuffer>> ranges = new ArrayList<>();
            for (final LmdbKeyRange range : stroomRanges) {
                final KeyRange<ByteBuffer> fixed = fixedLmdbjavaRange.apply(threshold);
                ranges.add(fixed != null
                        ? fixed
                        : toLmdbjava(range, threshold));
            }
            final String label = hasEnd
                    ? "lmdbjava " + name + " " + thresholdName(threshold)
                    : "lmdbjava " + name;
            cases.add(TimedCase.of(label, (round, iterations) -> {
                for (int it = 0; it < iterations; it++) {
                    long entries = 0;
                    try (final Txn<ByteBuffer> txn = env.txnRead()) {
                        for (final KeyRange<ByteBuffer> range : ranges) {
                            try (final CursorIterable<ByteBuffer> iterable = dbi.iterate(txn, range)) {
                                for (final KeyVal<ByteBuffer> keyVal : iterable) {
                                    entries += keyVal.key().get(0) + 1 - keyVal.key().get(0);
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
                        try (final Txn<ByteBuffer> txn = env.txnRead()) {
                            for (final KeyRange<ByteBuffer> range : ranges) {
                                dbi.forEach(txn, range, (k, v) -> entries.incrementAndGet());
                            }
                        }
                        assertThat(entries.get()).isEqualTo(expectedEntries);
                    }
                }));
                cases.add(TimedCase.of("LmdbIteration " + name + " default", (round, iterations) -> {
                    for (int it = 0; it < iterations; it++) {
                        final AtomicLong entries = new AtomicLong();
                        try (final Txn<ByteBuffer> txn = env.txnRead()) {
                            for (final KeyRange<ByteBuffer> range : ranges) {
                                LmdbIteration.forEach(txn, dbi, range, (k, v) -> entries.incrementAndGet());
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
        final List<ByteBuffer> seeks = new ArrayList<>();
        final List<ByteBuffer> prefixes = new ArrayList<>();
        for (int i = 0; i < lookups; i++) {
            final int o = outer[i % LOOKUPS];
            seeks.add(key(o, i % SIZE));
            prefixes.add(key(o));
        }

        cases.add(TimedCase.of("Stroom seek first", (round, iterations) -> {
            for (int it = 0; it < iterations; it++) {
                long found = 0;
                try (final Txn<ByteBuffer> txn = env.txnRead()) {
                    for (int i = 0; i < lookups; i++) {
                        try (final LmdbIterable iterable = LmdbIterable.create(txn, dbi,
                                LmdbKeyRange.builder().start(seeks.get(i)).reverse().build())) {
                            for (final LmdbEntry entry : iterable) {
                                if (ByteBufferUtils.containsPrefix(entry.getKey(), prefixes.get(i))) {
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
        // As Stroom does it: no stop key, test the prefix by hand.
        cases.add(TimedCase.of("lmdbjava seek first, prefix tested by hand", (round, iterations) -> {
            for (int it = 0; it < iterations; it++) {
                long found = 0;
                try (final Txn<ByteBuffer> txn = env.txnRead()) {
                    for (int i = 0; i < lookups; i++) {
                        try (final CursorIterable<ByteBuffer> iterable = dbi.iterate(txn, KeyRange.builder()
                                .startInclusive(seeks.get(i))
                                .reverse()
                                .build())) {
                            for (final KeyVal<ByteBuffer> keyVal : iterable) {
                                if (ByteBufferUtils.containsPrefix(keyVal.key(), prefixes.get(i))) {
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
                    try (final Txn<ByteBuffer> txn = env.txnRead()) {
                        for (int i = 0; i < lookups; i++) {
                            try (final CursorIterable<ByteBuffer> iterable = dbi.iterate(txn, threshold(
                                    KeyRange.builder()
                                            .startInclusive(seeks.get(i))
                                            .stopInclusive(prefixes.get(i))
                                            .reverse(), threshold).build())) {
                                for (final KeyVal<ByteBuffer> ignored : iterable) {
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

    private static KeyRange<ByteBuffer> toLmdbjava(final LmdbKeyRange range, final int threshold) {
        return switch (range) {
            case final LmdbKeyRange.Prefix prefix -> {
                final KeyRange.PrefixBuilder<ByteBuffer> builder = KeyRange.builder()
                        .prefix(prefix.prefix)
                        .reverse(prefix.reverse);
                yield (threshold == DEFAULT
                        ? builder
                        : builder.addressThreshold(threshold)).build();
            }
            case final LmdbKeyRange.Range r -> threshold(KeyRange.builder()
                    .start(r.start, r.startInclusive)
                    .stop(r.stop, r.stopInclusive)
                    .reverse(r.reverse), threshold).build();
            default -> throw new IllegalArgumentException(range.toString());
        };
    }

    private static KeyRange.RangeBuilder<ByteBuffer> threshold(final KeyRange.RangeBuilder<ByteBuffer> builder,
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
        try (final Txn<ByteBuffer> txn = env.txnWrite()) {
            final ByteBuffer value = ByteBuffer.allocateDirect(0);
            for (int i = 0; i < SIZE; i++) {
                for (int j = 0; j < SIZE; j++) {
                    dbi.put(txn, key(i, j), value);
                }
            }
            txn.commit();
        }
    }

    private static ByteBuffer key(final int... ints) {
        final ByteBuffer byteBuffer = ByteBuffer.allocateDirect(ints.length * Integer.BYTES);
        for (final int i : ints) {
            byteBuffer.putInt(i);
        }
        return byteBuffer.flip();
    }
}
