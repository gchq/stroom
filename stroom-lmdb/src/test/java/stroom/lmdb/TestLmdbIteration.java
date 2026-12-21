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
import stroom.util.concurrent.UncheckedInterruptedException;
import stroom.util.io.ByteSize;
import stroom.util.io.FileUtil;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lmdbjava.CursorIterable;
import org.lmdbjava.CursorIterable.KeyVal;
import org.lmdbjava.Dbi;
import org.lmdbjava.DbiFlags;
import org.lmdbjava.Env;
import org.lmdbjava.KeyRange;
import org.lmdbjava.Txn;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.foreign.MemorySegment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestLmdbIteration {

    private static final int OUTER = 10;
    private static final int INNER = 10;

    private Env env;
    private Dbi dbi;

    @BeforeEach
    void setUp(@TempDir final Path tempDir) {
        env = Env.builder()
                .mapSize(ByteSize.ofMebibytes(1).getBytes())
                .open(tempDir);
        dbi = env.dbiBuilder()
                .name("test")
                .defaultComparator()
                .flags(DbiFlags.MDB_CREATE)
                .open();
        try (final Txn txn = env.txnWrite()) {
            final MemorySegment value = MemorySegment.ofArray(new byte[0]);
            for (int i = 0; i < OUTER; i++) {
                for (int j = 0; j < INNER; j++) {
                    dbi.put(txn, key(i, j), value);
                }
            }
            txn.commit();
        }
    }

    @AfterEach
    void tearDown() {
        // Clear the flag in case a test left it set.
        Thread.interrupted();
        env.close();
    }

    @Test
    void testForEachMatchesDbi() {
        for (final KeyRange range : ranges()) {
            try (final Txn txn = env.txnRead()) {
                final List<String> expected = new ArrayList<>();
                dbi.forEach(txn, range, (k, v) -> expected.add(toString(k)));

                final List<String> actual = new ArrayList<>();
                LmdbIteration.forEach(txn, dbi, range, (k, v) -> actual.add(toString(k)));

                assertThat(actual)
                        .isNotEmpty()
                        .isEqualTo(expected);
            }
        }
    }

    @Test
    void testStreamMatchesDbi() {
        for (final KeyRange range : ranges()) {
            try (final Txn txn = env.txnRead()) {
                final List<String> expected;
                try (final Stream<KeyVal> stream = dbi.stream(txn, range)) {
                    expected = stream.map(kv -> toString(kv.key())).toList();
                }
                final List<String> actual;
                try (final Stream<KeyVal> stream = LmdbIteration.stream(txn, dbi, range)) {
                    actual = stream.map(kv -> toString(kv.key())).toList();
                }
                assertThat(actual)
                        .isNotEmpty()
                        .isEqualTo(expected);
            }
        }
    }

    @Test
    void testForEachStopsWhenInterrupted() {
        final List<String> seen = new ArrayList<>();
        try (final Txn txn = env.txnRead()) {
            assertThatThrownBy(() -> LmdbIteration.forEach(txn, dbi, KeyRange.all(), (k, v) -> {
                seen.add(toString(k));
                if (seen.size() == 5) {
                    Thread.currentThread().interrupt();
                }
            })).isInstanceOf(UncheckedInterruptedException.class);
        }
        assertThat(seen).hasSize(5);
        // The cursor was closed, so the env can still be read.
        Thread.interrupted();
        assertThat(count(KeyRange.all())).isEqualTo(OUTER * INNER);
    }

    @Test
    void testStreamStopsWhenInterrupted() {
        final List<String> seen = new ArrayList<>();
        try (final Txn txn = env.txnRead()) {
            try (final Stream<KeyVal> stream = LmdbIteration.stream(txn, dbi, KeyRange.all())) {
                assertThatThrownBy(() -> stream.forEach(kv -> {
                    seen.add(toString(kv.key()));
                    if (seen.size() == 5) {
                        Thread.currentThread().interrupt();
                    }
                })).isInstanceOf(UncheckedInterruptedException.class);
            }
        }
        assertThat(seen).hasSize(5);
        Thread.interrupted();
        assertThat(count(KeyRange.all())).isEqualTo(OUTER * INNER);
    }

    @Test
    void testStreamClosedEarly() {
        try (final Txn txn = env.txnRead()) {
            try (final Stream<KeyVal> stream = LmdbIteration.stream(txn, dbi, KeyRange.all())) {
                assertThat(stream.limit(3).count()).isEqualTo(3);
            }
            // The stream's cursor is closed, so a second stream in the same txn reads everything.
            try (final Stream<KeyVal> stream = LmdbIteration.stream(txn, dbi, KeyRange.all())) {
                assertThat(stream.count()).isEqualTo(OUTER * INNER);
            }
        }
    }

    @Test
    void testIteratorStopsWhenInterrupted() {
        final List<String> seen = new ArrayList<>();
        try (final Txn txn = env.txnRead();
                final CursorIterable iterable = dbi.iterate(txn, KeyRange.all())) {
            final Iterator<KeyVal> iterator = LmdbIteration.iterator(iterable);
            assertThatThrownBy(() -> {
                while (iterator.hasNext()) {
                    seen.add(toString(iterator.next().key()));
                    if (seen.size() == 5) {
                        Thread.currentThread().interrupt();
                    }
                }
            }).isInstanceOf(UncheckedInterruptedException.class);
        }
        assertThat(seen).hasSize(5);
        Thread.interrupted();
        assertThat(count(KeyRange.all())).isEqualTo(OUTER * INNER);
    }

    @Test
    void testIteratorRemove() {
        final MemorySegment prefix = key(3);
        try (final Txn txn = env.txnWrite()) {
            try (final CursorIterable iterable = dbi.iterate(txn, KeyRange.prefix(prefix))) {
                final Iterator<KeyVal> iterator = LmdbIteration.iterator(iterable);
                int index = 0;
                while (iterator.hasNext()) {
                    iterator.next();
                    // Remove every other entry.
                    if (index++ % 2 == 0) {
                        iterator.remove();
                    }
                }
                assertThat(index).isEqualTo(INNER);
            }
            txn.commit();
        }
        assertThat(count(KeyRange.prefix(key(3)))).isEqualTo(INNER / 2);
        assertThat(count(KeyRange.all())).isEqualTo(OUTER * INNER - (INNER + 1) / 2);
    }

    /// LmdbDataStore deletes rows by key, through the database, while it streams the same range in
    /// the write transaction. LMDB moves the stream's cursor on past each deleted entry.
    @Test
    void testStreamWhileDeletingEachEntry() {
        final List<String> seen = new ArrayList<>();
        try (final Txn txn = env.txnWrite()) {
            try (final Stream<KeyVal> stream = LmdbIteration.stream(txn, dbi, KeyRange.prefix(key(3)))) {
                stream.forEach(kv -> {
                    seen.add(toString(kv.key()));
                    assertThat(dbi.delete(txn, kv.key())).isTrue();
                });
            }
            txn.commit();
        }
        final List<String> expected = new ArrayList<>();
        for (int inner = 0; inner < INNER; inner++) {
            expected.add(toString(key(3, inner)));
        }
        assertThat(seen).isEqualTo(expected);
        assertThat(count(KeyRange.prefix(key(3)))).isZero();
        assertThat(count(KeyRange.all())).isEqualTo((OUTER - 1) * INNER);
    }

    @Test
    void testForEachConsumerThrows() {
        try (final Txn txn = env.txnRead()) {
            assertThatThrownBy(() -> LmdbIteration.forEach(txn, dbi, KeyRange.all(), (k, v) -> {
                throw new IllegalStateException("boom");
            })).isInstanceOf(IllegalStateException.class)
                    .hasMessage("boom");
        }
        assertThat(count(KeyRange.all())).isEqualTo(OUTER * INNER);
    }

    private long count(final KeyRange range) {
        try (final Txn txn = env.txnRead();
                final Stream<KeyVal> stream = LmdbIteration.stream(txn, dbi, range)) {
            return stream.count();
        }
    }

    private static List<KeyRange> ranges() {
        return List.of(
                KeyRange.all(),
                KeyRange.allBackward(),
                KeyRange.prefix(key(3)),
                KeyRange.prefixBackward(key(3)),
                KeyRange.builder()
                        .startInclusive(key(2, 5))
                        .stopExclusive(key(7, 1))
                        .build(),
                KeyRange.builder()
                        .startExclusive(key(7, 1))
                        .stopInclusive(key(2, 5))
                        .reverse()
                        .build());
    }

    private static MemorySegment key(final int... ints) {
        final MemorySegment segment = MemorySegment.ofArray(new byte[ints.length * Integer.BYTES]);
        for (int index = 0; index < ints.length; index++) {
            segment.set(Segments.BE_INT, (long) index * Integer.BYTES, ints[index]);
        }
        return segment;
    }

    private static String toString(final MemorySegment key) {
        final StringBuilder sb = new StringBuilder();
        for (long offset = 0; offset + Integer.BYTES <= key.byteSize(); offset += Integer.BYTES) {
            sb.append(key.get(Segments.BE_INT, offset)).append('/');
        }
        return sb.toString();
    }

    /// The entries each range shape returns, moved from the tests of Stroom's own range classes.
    @Nested
    class Ranges {
        @Test
        void testStream() {
            final Result result = run((txn, dbi) -> LmdbIteration.stream(txn, dbi, KeyRange.all()));
            assertThat(result.count).isEqualTo(10000);
            assertThat(result.first).isEqualTo(TestLmdbIteration.toString(key(0, 0)));
            assertThat(result.last).isEqualTo(TestLmdbIteration.toString(key(99, 99)));
        }

        @Test
        void testStreamReversed() {
            final Result result = run((txn, dbi) -> LmdbIteration.stream(txn, dbi, KeyRange.allBackward()));
            assertThat(result.count).isEqualTo(10000);
            assertThat(result.first).isEqualTo(TestLmdbIteration.toString(key(99, 99)));
            assertThat(result.last).isEqualTo(TestLmdbIteration.toString(key(0, 0)));
        }

        @Test
        void testStreamRangeStartInclusive() {
            final MemorySegment start = key(42, 42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, KeyRange.builder().startInclusive(start).build()));
            assertThat(result.count).isEqualTo(5758);
            assertThat(result.first).isEqualTo(TestLmdbIteration.toString(key(42, 42)));
            assertThat(result.last).isEqualTo(TestLmdbIteration.toString(key(99, 99)));
        }

        @Test
        void testStreamRangeStartExclusive() {
            final MemorySegment start = key(42, 42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, KeyRange.builder().startExclusive(start).build()));
            assertThat(result.count).isEqualTo(5757);
            assertThat(result.first).isEqualTo(TestLmdbIteration.toString(key(42, 43)));
            assertThat(result.last).isEqualTo(TestLmdbIteration.toString(key(99, 99)));
        }

        @Test
        void testStreamRangeStopInclusive() {
            final MemorySegment stop = key(42, 42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, KeyRange.builder().stopInclusive(stop).build()));
            assertThat(result.count).isEqualTo(4243);
            assertThat(result.first).isEqualTo(TestLmdbIteration.toString(key(0, 0)));
            assertThat(result.last).isEqualTo(TestLmdbIteration.toString(key(42, 42)));
        }

        @Test
        void testStreamRangeStopExclusive() {
            final MemorySegment stop = key(42, 42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, KeyRange.builder().stopExclusive(stop).build()));
            assertThat(result.count).isEqualTo(4242);
            assertThat(result.first).isEqualTo(TestLmdbIteration.toString(key(0, 0)));
            assertThat(result.last).isEqualTo(TestLmdbIteration.toString(key(42, 41)));
        }


        @Test
        void testStreamRangeStartInclusiveStopInclusive() {
            final MemorySegment start = key(40, 40);
            final MemorySegment stop = key(42, 42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, KeyRange.builder().startInclusive(start).stopInclusive(stop).build()));
            assertThat(result.count).isEqualTo(203);
            assertThat(result.first).isEqualTo(TestLmdbIteration.toString(key(40, 40)));
            assertThat(result.last).isEqualTo(TestLmdbIteration.toString(key(42, 42)));
        }

        @Test
        void testStreamRangeStartInclusiveStopExclusive() {
            final MemorySegment start = key(40, 40);
            final MemorySegment stop = key(42, 42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, KeyRange.builder().startInclusive(start).stopExclusive(stop).build()));
            assertThat(result.count).isEqualTo(202);
            assertThat(result.first).isEqualTo(TestLmdbIteration.toString(key(40, 40)));
            assertThat(result.last).isEqualTo(TestLmdbIteration.toString(key(42, 41)));
        }

        @Test
        void testStreamRangeStartExclusiveStopInclusive() {
            final MemorySegment start = key(40, 40);
            final MemorySegment stop = key(42, 42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, KeyRange.builder().startExclusive(start).stopInclusive(stop).build()));
            assertThat(result.count).isEqualTo(202);
            assertThat(result.first).isEqualTo(TestLmdbIteration.toString(key(40, 41)));
            assertThat(result.last).isEqualTo(TestLmdbIteration.toString(key(42, 42)));
        }

        @Test
        void testStreamRangeStartExclusiveStopExclusive() {
            final MemorySegment start = key(40, 40);
            final MemorySegment stop = key(42, 42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, KeyRange.builder().startExclusive(start).stopExclusive(stop).build()));
            assertThat(result.count).isEqualTo(201);
            assertThat(result.first).isEqualTo(TestLmdbIteration.toString(key(40, 41)));
            assertThat(result.last).isEqualTo(TestLmdbIteration.toString(key(42, 41)));
        }


        @Test
        void testStreamRangeStartInclusiveReversed() {
            final MemorySegment start = key(42, 42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, KeyRange.builder().reverse().startInclusive(start).build()));
            assertThat(result.count).isEqualTo(4243);
            assertThat(result.first).isEqualTo(TestLmdbIteration.toString(key(42, 42)));
            assertThat(result.last).isEqualTo(TestLmdbIteration.toString(key(0, 0)));
        }

        @Test
        void testStreamRangeStartExclusiveReversed() {
            final MemorySegment start = key(42, 42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, KeyRange.builder().reverse().startExclusive(start).build()));
            assertThat(result.count).isEqualTo(4242);
            assertThat(result.first).isEqualTo(TestLmdbIteration.toString(key(42, 41)));
            assertThat(result.last).isEqualTo(TestLmdbIteration.toString(key(0, 0)));
        }

        @Test
        void testStreamRangeStopInclusiveReversed() {
            final MemorySegment stop = key(42, 42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, KeyRange.builder().reverse().stopInclusive(stop).build()));
            assertThat(result.count).isEqualTo(5758);
            assertThat(result.first).isEqualTo(TestLmdbIteration.toString(key(99, 99)));
            assertThat(result.last).isEqualTo(TestLmdbIteration.toString(key(42, 42)));
        }

        @Test
        void testStreamRangeStopExclusiveReversed() {
            final MemorySegment stop = key(42, 42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, KeyRange.builder().reverse().stopExclusive(stop).build()));
            assertThat(result.count).isEqualTo(5757);
            assertThat(result.first).isEqualTo(TestLmdbIteration.toString(key(99, 99)));
            assertThat(result.last).isEqualTo(TestLmdbIteration.toString(key(42, 43)));
        }


        @Test
        void testStreamRangeStartInclusiveStopInclusiveReversed() {
            final MemorySegment start = key(42, 42);
            final MemorySegment stop = key(40, 40);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, KeyRange.builder()
                            .reverse()
                            .startInclusive(start)
                            .stopInclusive(stop)
                            .build()));
            assertThat(result.count).isEqualTo(203);
            assertThat(result.first).isEqualTo(TestLmdbIteration.toString(key(42, 42)));
            assertThat(result.last).isEqualTo(TestLmdbIteration.toString(key(40, 40)));
        }

        @Test
        void testStreamRangeStartInclusiveStopExclusiveReversed() {
            final MemorySegment start = key(42, 42);
            final MemorySegment stop = key(40, 40);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, KeyRange.builder()
                            .reverse()
                            .startInclusive(start)
                            .stopExclusive(stop)
                            .build()));
            assertThat(result.count).isEqualTo(202);
            assertThat(result.first).isEqualTo(TestLmdbIteration.toString(key(42, 42)));
            assertThat(result.last).isEqualTo(TestLmdbIteration.toString(key(40, 41)));
        }

        @Test
        void testStreamRangeStartExclusiveStopInclusiveReversed() {
            final MemorySegment start = key(42, 42);
            final MemorySegment stop = key(40, 40);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, KeyRange.builder()
                            .reverse()
                            .startExclusive(start)
                            .stopInclusive(stop)
                            .build()));
            assertThat(result.count).isEqualTo(202);
            assertThat(result.first).isEqualTo(TestLmdbIteration.toString(key(42, 41)));
            assertThat(result.last).isEqualTo(TestLmdbIteration.toString(key(40, 40)));
        }

        @Test
        void testStreamRangeStartExclusiveStopExclusiveReversed() {
            final MemorySegment start = key(42, 42);
            final MemorySegment stop = key(40, 40);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, KeyRange.builder()
                            .reverse()
                            .startExclusive(start)
                            .stopExclusive(stop)
                            .build()));
            assertThat(result.count).isEqualTo(201);
            assertThat(result.first).isEqualTo(TestLmdbIteration.toString(key(42, 41)));
            assertThat(result.last).isEqualTo(TestLmdbIteration.toString(key(40, 41)));
        }

        @Test
        void testStreamPrefix() {
            final MemorySegment prefix = key(42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, KeyRange.prefix(prefix)));
            assertThat(result.count).isEqualTo(100);
            assertThat(result.first).isEqualTo(TestLmdbIteration.toString(key(42, 0)));
            assertThat(result.last).isEqualTo(TestLmdbIteration.toString(key(42, 99)));
        }

        @Test
        void testStreamPrefixReversed() {
            final MemorySegment prefix = key(42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, KeyRange.prefixBackward(prefix)));
            assertThat(result.count).isEqualTo(100);
            assertThat(result.first).isEqualTo(TestLmdbIteration.toString(key(42, 99)));
            assertThat(result.last).isEqualTo(TestLmdbIteration.toString(key(42, 0)));
        }

        private Dbi setupDb(final Env env) {
            final Dbi dbi = env.dbiBuilder()
                    .name("test")
                    .defaultComparator()
                    .flags(DbiFlags.MDB_CREATE)
                    .open();
            try (final Txn txn = env.txnWrite()) {
                final MemorySegment value = MemorySegment.ofArray(new byte[0]);
                for (int i = 0; i < 100; i++) {
                    for (int j = 0; j < 100; j++) {
                        dbi.put(txn, key(i, j), value);
                    }
                }
                txn.commit();
            }
            return dbi;
        }

        private Result run(final BiFunction<Txn, Dbi, Stream<KeyVal>> function) {
            try {
                final Path path = Files.createTempDirectory("stroom");
                try {
                    final AtomicReference<String> firstItem = new AtomicReference<>();
                    final AtomicReference<String> lastItem = new AtomicReference<>();
                    final AtomicInteger count = new AtomicInteger();
                    try (final Env env = Env.builder()
                            .mapSize(ByteSize.ofMebibytes(1).getBytes())
                            .open(path)) {
                        final Dbi dbi = setupDb(env);
                        try (final Txn txn = env.txnRead()) {
                            try (final Stream<KeyVal> stream = function.apply(txn, dbi)) {
                                stream.forEach(entry -> {
                                    if (firstItem.get() == null) {
                                        firstItem.set(TestLmdbIteration.toString(entry.key()));
                                    }
                                    lastItem.set(TestLmdbIteration.toString(entry.key()));
                                    count.incrementAndGet();
                                });
                            }
                        }
                    }
                    return new Result(count.get(), firstItem.get(), lastItem.get());
                } finally {
                    // The env try-with-resources has closed by the time we get here
                    FileUtil.deleteDir(path);
                }
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        private record Result(int count, String first, String last) {

        }
    }
}
