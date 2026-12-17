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

import stroom.util.concurrent.UncheckedInterruptedException;
import stroom.util.io.ByteSize;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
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
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestLmdbIteration {

    private static final int OUTER = 10;
    private static final int INNER = 10;

    private Env<ByteBuffer> env;
    private Dbi<ByteBuffer> dbi;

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
        try (final Txn<ByteBuffer> txn = env.txnWrite()) {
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
        for (final KeyRange<ByteBuffer> range : ranges()) {
            try (final Txn<ByteBuffer> txn = env.txnRead()) {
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
        for (final KeyRange<ByteBuffer> range : ranges()) {
            try (final Txn<ByteBuffer> txn = env.txnRead()) {
                final List<String> expected;
                try (final Stream<KeyVal<ByteBuffer>> stream = dbi.stream(txn, range)) {
                    expected = stream.map(kv -> toString(kv.key())).toList();
                }
                final List<String> actual;
                try (final Stream<KeyVal<ByteBuffer>> stream = LmdbIteration.stream(txn, dbi, range)) {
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
        try (final Txn<ByteBuffer> txn = env.txnRead()) {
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
        try (final Txn<ByteBuffer> txn = env.txnRead()) {
            try (final Stream<KeyVal<ByteBuffer>> stream = LmdbIteration.stream(txn, dbi, KeyRange.all())) {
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
        try (final Txn<ByteBuffer> txn = env.txnRead()) {
            try (final Stream<KeyVal<ByteBuffer>> stream = LmdbIteration.stream(txn, dbi, KeyRange.all())) {
                assertThat(stream.limit(3).count()).isEqualTo(3);
            }
            // The stream's cursor is closed, so a second stream in the same txn reads everything.
            try (final Stream<KeyVal<ByteBuffer>> stream = LmdbIteration.stream(txn, dbi, KeyRange.all())) {
                assertThat(stream.count()).isEqualTo(OUTER * INNER);
            }
        }
    }

    @Test
    void testForEachConsumerThrows() {
        try (final Txn<ByteBuffer> txn = env.txnRead()) {
            assertThatThrownBy(() -> LmdbIteration.forEach(txn, dbi, KeyRange.all(), (k, v) -> {
                throw new IllegalStateException("boom");
            })).isInstanceOf(IllegalStateException.class)
                    .hasMessage("boom");
        }
        assertThat(count(KeyRange.all())).isEqualTo(OUTER * INNER);
    }

    private long count(final KeyRange<ByteBuffer> range) {
        try (final Txn<ByteBuffer> txn = env.txnRead();
                final Stream<KeyVal<ByteBuffer>> stream = LmdbIteration.stream(txn, dbi, range)) {
            return stream.count();
        }
    }

    private static List<KeyRange<ByteBuffer>> ranges() {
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
}
