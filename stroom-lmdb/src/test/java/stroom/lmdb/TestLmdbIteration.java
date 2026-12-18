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

import stroom.bytebuffer.ByteBufferUtils;
import stroom.lmdb.buffer.BufferCursorIterable;
import stroom.lmdb.buffer.BufferDbi;
import stroom.lmdb.buffer.BufferKeyRange;
import stroom.lmdb.buffer.BufferKeyVal;
import stroom.util.concurrent.UncheckedInterruptedException;
import stroom.util.io.ByteSize;
import stroom.util.io.FileUtil;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lmdbjava.DbiFlags;
import org.lmdbjava.Env;
import org.lmdbjava.Txn;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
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
    private BufferDbi dbi;

    @BeforeEach
    void setUp(@TempDir final Path tempDir) {
        env = Env.builder()
                .mapSize(ByteSize.ofMebibytes(1).getBytes())
                .open(tempDir);
        dbi = new BufferDbi(env.dbiBuilder()
                .name("test")
                .defaultComparator()
                .flags(DbiFlags.MDB_CREATE)
                .open());
        try (final Txn txn = env.txnWrite()) {
            final ByteBuffer value = ByteBuffer.allocateDirect(0);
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
        for (final BufferKeyRange range : ranges()) {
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
        for (final BufferKeyRange range : ranges()) {
            try (final Txn txn = env.txnRead()) {
                final List<String> expected;
                try (final Stream<BufferKeyVal> stream = dbi.stream(txn, range)) {
                    expected = stream.map(kv -> toString(kv.key())).toList();
                }
                final List<String> actual;
                try (final Stream<BufferKeyVal> stream = LmdbIteration.stream(txn, dbi, range)) {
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
            assertThatThrownBy(() -> LmdbIteration.forEach(txn, dbi, BufferKeyRange.all(), (k, v) -> {
                seen.add(toString(k));
                if (seen.size() == 5) {
                    Thread.currentThread().interrupt();
                }
            })).isInstanceOf(UncheckedInterruptedException.class);
        }
        assertThat(seen).hasSize(5);
        // The cursor was closed, so the env can still be read.
        Thread.interrupted();
        assertThat(count(BufferKeyRange.all())).isEqualTo(OUTER * INNER);
    }

    @Test
    void testStreamStopsWhenInterrupted() {
        final List<String> seen = new ArrayList<>();
        try (final Txn txn = env.txnRead()) {
            try (final Stream<BufferKeyVal> stream = LmdbIteration.stream(txn, dbi, BufferKeyRange.all())) {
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
        assertThat(count(BufferKeyRange.all())).isEqualTo(OUTER * INNER);
    }

    @Test
    void testStreamClosedEarly() {
        try (final Txn txn = env.txnRead()) {
            try (final Stream<BufferKeyVal> stream = LmdbIteration.stream(txn, dbi, BufferKeyRange.all())) {
                assertThat(stream.limit(3).count()).isEqualTo(3);
            }
            // The stream's cursor is closed, so a second stream in the same txn reads everything.
            try (final Stream<BufferKeyVal> stream = LmdbIteration.stream(txn, dbi, BufferKeyRange.all())) {
                assertThat(stream.count()).isEqualTo(OUTER * INNER);
            }
        }
    }

    @Test
    void testIteratorStopsWhenInterrupted() {
        final List<String> seen = new ArrayList<>();
        try (final Txn txn = env.txnRead();
                final BufferCursorIterable iterable = dbi.iterate(txn, BufferKeyRange.all())) {
            final Iterator<BufferKeyVal> iterator = LmdbIteration.iterator(iterable);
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
        assertThat(count(BufferKeyRange.all())).isEqualTo(OUTER * INNER);
    }

    @Test
    void testIteratorRemove() {
        final ByteBuffer prefix = key(3);
        try (final Txn txn = env.txnWrite()) {
            try (final BufferCursorIterable iterable = dbi.iterate(txn, BufferKeyRange.prefix(prefix))) {
                final Iterator<BufferKeyVal> iterator = LmdbIteration.iterator(iterable);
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
        assertThat(count(BufferKeyRange.prefix(key(3)))).isEqualTo(INNER / 2);
        assertThat(count(BufferKeyRange.all())).isEqualTo(OUTER * INNER - (INNER + 1) / 2);
    }

    /// LmdbDataStore deletes rows by key, through the database, while it streams the same range in
    /// the write transaction. LMDB moves the stream's cursor on past each deleted entry.
    @Test
    void testStreamWhileDeletingEachEntry() {
        final List<String> seen = new ArrayList<>();
        try (final Txn txn = env.txnWrite()) {
            try (final Stream<BufferKeyVal> stream = LmdbIteration.stream(txn, dbi, BufferKeyRange.prefix(key(3)))) {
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
        assertThat(count(BufferKeyRange.prefix(key(3)))).isZero();
        assertThat(count(BufferKeyRange.all())).isEqualTo((OUTER - 1) * INNER);
    }

    @Test
    void testForEachConsumerThrows() {
        try (final Txn txn = env.txnRead()) {
            assertThatThrownBy(() -> LmdbIteration.forEach(txn, dbi, BufferKeyRange.all(), (k, v) -> {
                throw new IllegalStateException("boom");
            })).isInstanceOf(IllegalStateException.class)
                    .hasMessage("boom");
        }
        assertThat(count(BufferKeyRange.all())).isEqualTo(OUTER * INNER);
    }

    private long count(final BufferKeyRange range) {
        try (final Txn txn = env.txnRead();
                final Stream<BufferKeyVal> stream = LmdbIteration.stream(txn, dbi, range)) {
            return stream.count();
        }
    }

    private static List<BufferKeyRange> ranges() {
        return List.of(
                BufferKeyRange.all(),
                BufferKeyRange.allBackward(),
                BufferKeyRange.prefix(key(3)),
                BufferKeyRange.prefixBackward(key(3)),
                BufferKeyRange.builder()
                        .startInclusive(key(2, 5))
                        .stopExclusive(key(7, 1))
                        .build(),
                BufferKeyRange.builder()
                        .startExclusive(key(7, 1))
                        .stopInclusive(key(2, 5))
                        .reverse()
                        .build());
    }

    private static ByteBuffer key(final int... ints) {
        final ByteBuffer byteBuffer = ByteBuffer.allocateDirect(ints.length * Integer.BYTES);
        for (final int i : ints) {
            byteBuffer.putInt(i);
        }
        return byteBuffer.flip();
    }

    private static String toString(final ByteBuffer key) {
        final ByteBuffer duplicate = key.duplicate();
        final StringBuilder sb = new StringBuilder();
        while (duplicate.remaining() >= Integer.BYTES) {
            sb.append(duplicate.getInt()).append('/');
        }
        return sb.toString();
    }

    /// The entries each range shape returns, moved from the tests of Stroom's own range classes.
    @Nested
    class Ranges {
        @Test
        void testStream() {
            final Result result = run((txn, dbi) -> LmdbIteration.stream(txn, dbi, BufferKeyRange.all()));
            assertThat(result.count).isEqualTo(10000);
            assertThat(result.first).isEqualTo(createTestBuffer(0, 0));
            assertThat(result.last).isEqualTo(createTestBuffer(99, 99));
        }

        @Test
        void testStreamReversed() {
            final Result result = run((txn, dbi) -> LmdbIteration.stream(txn, dbi, BufferKeyRange.allBackward()));
            assertThat(result.count).isEqualTo(10000);
            assertThat(result.first).isEqualTo(createTestBuffer(99, 99));
            assertThat(result.last).isEqualTo(createTestBuffer(0, 0));
        }

        @Test
        void testStreamRangeStartInclusive() {
            final ByteBuffer start = createTestBuffer(42, 42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, BufferKeyRange.builder().startInclusive(start).build()));
            assertThat(result.count).isEqualTo(5758);
            assertThat(result.first).isEqualTo(createTestBuffer(42, 42));
            assertThat(result.last).isEqualTo(createTestBuffer(99, 99));
        }

        @Test
        void testStreamRangeStartExclusive() {
            final ByteBuffer start = createTestBuffer(42, 42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, BufferKeyRange.builder().startExclusive(start).build()));
            assertThat(result.count).isEqualTo(5757);
            assertThat(result.first).isEqualTo(createTestBuffer(42, 43));
            assertThat(result.last).isEqualTo(createTestBuffer(99, 99));
        }

        @Test
        void testStreamRangeStopInclusive() {
            final ByteBuffer stop = createTestBuffer(42, 42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, BufferKeyRange.builder().stopInclusive(stop).build()));
            assertThat(result.count).isEqualTo(4243);
            assertThat(result.first).isEqualTo(createTestBuffer(0, 0));
            assertThat(result.last).isEqualTo(createTestBuffer(42, 42));
        }

        @Test
        void testStreamRangeStopExclusive() {
            final ByteBuffer stop = createTestBuffer(42, 42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, BufferKeyRange.builder().stopExclusive(stop).build()));
            assertThat(result.count).isEqualTo(4242);
            assertThat(result.first).isEqualTo(createTestBuffer(0, 0));
            assertThat(result.last).isEqualTo(createTestBuffer(42, 41));
        }


        @Test
        void testStreamRangeStartInclusiveStopInclusive() {
            final ByteBuffer start = createTestBuffer(40, 40);
            final ByteBuffer stop = createTestBuffer(42, 42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, BufferKeyRange.builder().startInclusive(start).stopInclusive(stop).build()));
            assertThat(result.count).isEqualTo(203);
            assertThat(result.first).isEqualTo(createTestBuffer(40, 40));
            assertThat(result.last).isEqualTo(createTestBuffer(42, 42));
        }

        @Test
        void testStreamRangeStartInclusiveStopExclusive() {
            final ByteBuffer start = createTestBuffer(40, 40);
            final ByteBuffer stop = createTestBuffer(42, 42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, BufferKeyRange.builder().startInclusive(start).stopExclusive(stop).build()));
            assertThat(result.count).isEqualTo(202);
            assertThat(result.first).isEqualTo(createTestBuffer(40, 40));
            assertThat(result.last).isEqualTo(createTestBuffer(42, 41));
        }

        @Test
        void testStreamRangeStartExclusiveStopInclusive() {
            final ByteBuffer start = createTestBuffer(40, 40);
            final ByteBuffer stop = createTestBuffer(42, 42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, BufferKeyRange.builder().startExclusive(start).stopInclusive(stop).build()));
            assertThat(result.count).isEqualTo(202);
            assertThat(result.first).isEqualTo(createTestBuffer(40, 41));
            assertThat(result.last).isEqualTo(createTestBuffer(42, 42));
        }

        @Test
        void testStreamRangeStartExclusiveStopExclusive() {
            final ByteBuffer start = createTestBuffer(40, 40);
            final ByteBuffer stop = createTestBuffer(42, 42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, BufferKeyRange.builder().startExclusive(start).stopExclusive(stop).build()));
            assertThat(result.count).isEqualTo(201);
            assertThat(result.first).isEqualTo(createTestBuffer(40, 41));
            assertThat(result.last).isEqualTo(createTestBuffer(42, 41));
        }


        @Test
        void testStreamRangeStartInclusiveReversed() {
            final ByteBuffer start = createTestBuffer(42, 42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, BufferKeyRange.builder().reverse().startInclusive(start).build()));
            assertThat(result.count).isEqualTo(4243);
            assertThat(result.first).isEqualTo(createTestBuffer(42, 42));
            assertThat(result.last).isEqualTo(createTestBuffer(0, 0));
        }

        @Test
        void testStreamRangeStartExclusiveReversed() {
            final ByteBuffer start = createTestBuffer(42, 42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, BufferKeyRange.builder().reverse().startExclusive(start).build()));
            assertThat(result.count).isEqualTo(4242);
            assertThat(result.first).isEqualTo(createTestBuffer(42, 41));
            assertThat(result.last).isEqualTo(createTestBuffer(0, 0));
        }

        @Test
        void testStreamRangeStopInclusiveReversed() {
            final ByteBuffer stop = createTestBuffer(42, 42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, BufferKeyRange.builder().reverse().stopInclusive(stop).build()));
            assertThat(result.count).isEqualTo(5758);
            assertThat(result.first).isEqualTo(createTestBuffer(99, 99));
            assertThat(result.last).isEqualTo(createTestBuffer(42, 42));
        }

        @Test
        void testStreamRangeStopExclusiveReversed() {
            final ByteBuffer stop = createTestBuffer(42, 42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, BufferKeyRange.builder().reverse().stopExclusive(stop).build()));
            assertThat(result.count).isEqualTo(5757);
            assertThat(result.first).isEqualTo(createTestBuffer(99, 99));
            assertThat(result.last).isEqualTo(createTestBuffer(42, 43));
        }


        @Test
        void testStreamRangeStartInclusiveStopInclusiveReversed() {
            final ByteBuffer start = createTestBuffer(42, 42);
            final ByteBuffer stop = createTestBuffer(40, 40);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, BufferKeyRange.builder()
                            .reverse()
                            .startInclusive(start)
                            .stopInclusive(stop)
                            .build()));
            assertThat(result.count).isEqualTo(203);
            assertThat(result.first).isEqualTo(createTestBuffer(42, 42));
            assertThat(result.last).isEqualTo(createTestBuffer(40, 40));
        }

        @Test
        void testStreamRangeStartInclusiveStopExclusiveReversed() {
            final ByteBuffer start = createTestBuffer(42, 42);
            final ByteBuffer stop = createTestBuffer(40, 40);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, BufferKeyRange.builder()
                            .reverse()
                            .startInclusive(start)
                            .stopExclusive(stop)
                            .build()));
            assertThat(result.count).isEqualTo(202);
            assertThat(result.first).isEqualTo(createTestBuffer(42, 42));
            assertThat(result.last).isEqualTo(createTestBuffer(40, 41));
        }

        @Test
        void testStreamRangeStartExclusiveStopInclusiveReversed() {
            final ByteBuffer start = createTestBuffer(42, 42);
            final ByteBuffer stop = createTestBuffer(40, 40);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, BufferKeyRange.builder()
                            .reverse()
                            .startExclusive(start)
                            .stopInclusive(stop)
                            .build()));
            assertThat(result.count).isEqualTo(202);
            assertThat(result.first).isEqualTo(createTestBuffer(42, 41));
            assertThat(result.last).isEqualTo(createTestBuffer(40, 40));
        }

        @Test
        void testStreamRangeStartExclusiveStopExclusiveReversed() {
            final ByteBuffer start = createTestBuffer(42, 42);
            final ByteBuffer stop = createTestBuffer(40, 40);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, BufferKeyRange.builder()
                            .reverse()
                            .startExclusive(start)
                            .stopExclusive(stop)
                            .build()));
            assertThat(result.count).isEqualTo(201);
            assertThat(result.first).isEqualTo(createTestBuffer(42, 41));
            assertThat(result.last).isEqualTo(createTestBuffer(40, 41));
        }

        @Test
        void testStreamPrefix() {
            final ByteBuffer prefix = createTestBuffer(42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, BufferKeyRange.prefix(prefix)));
            assertThat(result.count).isEqualTo(100);
            assertThat(result.first).isEqualTo(createTestBuffer(42, 0));
            assertThat(result.last).isEqualTo(createTestBuffer(42, 99));
        }

        @Test
        void testStreamPrefixReversed() {
            final ByteBuffer prefix = createTestBuffer(42);
            final Result result = run((txn, dbi) -> LmdbIteration
                    .stream(txn, dbi, BufferKeyRange.prefixBackward(prefix)));
            assertThat(result.count).isEqualTo(100);
            assertThat(result.first).isEqualTo(createTestBuffer(42, 99));
            assertThat(result.last).isEqualTo(createTestBuffer(42, 0));
        }

        private BufferDbi setupDb(final Env env) {
            final BufferDbi dbi = new BufferDbi(env.dbiBuilder()
                    .name("test")
                    .defaultComparator()
                    .flags(DbiFlags.MDB_CREATE)
                    .open());
            try (final Txn txn = env.txnWrite()) {
                final ByteBuffer key = ByteBuffer.allocateDirect(Integer.BYTES + Integer.BYTES);
                final ByteBuffer value = ByteBuffer.allocateDirect(0);
                for (int i = 0; i < 100; i++) {
                    for (int j = 0; j < 100; j++) {
                        key.putInt(i);
                        key.putInt(j);
                        key.flip();
                        dbi.put(txn, key, value);
                    }
                }
                txn.commit();
            }
            return dbi;
        }

        private ByteBuffer createTestBuffer(final int i1) {
            final ByteBuffer byteBuffer = ByteBuffer.allocateDirect(Integer.BYTES);
            byteBuffer.putInt(i1);
            byteBuffer.flip();
            return byteBuffer;
        }

        private ByteBuffer createTestBuffer(final int i1, final int i2) {
            final ByteBuffer byteBuffer = ByteBuffer.allocateDirect(Integer.BYTES + Integer.BYTES);
            byteBuffer.putInt(i1);
            byteBuffer.putInt(i2);
            byteBuffer.flip();
            return byteBuffer;
        }

        private Result run(final BiFunction<Txn, BufferDbi, Stream<BufferKeyVal>> function) {
            try {
                final Path path = Files.createTempDirectory("stroom");
                try {
                    final AtomicReference<ByteBuffer> firstItem = new AtomicReference<>();
                    final AtomicReference<ByteBuffer> lastItem = new AtomicReference<>();
                    final AtomicInteger count = new AtomicInteger();
                    try (final Env env = Env.builder()
                            .mapSize(ByteSize.ofMebibytes(1).getBytes())
                            .open(path)) {
                        final BufferDbi dbi = setupDb(env);
                        try (final Txn txn = env.txnRead()) {
                            try (final Stream<BufferKeyVal> stream = function.apply(txn, dbi)) {
                                stream.forEach(entry -> {
                                    if (firstItem.get() == null) {
                                        firstItem.set(ByteBufferUtils.copyToDirectBuffer(entry.key()));
                                    }
                                    lastItem.set(ByteBufferUtils.copyToDirectBuffer(entry.key()));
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

        private record Result(int count, ByteBuffer first, ByteBuffer last) {

        }
    }
}
