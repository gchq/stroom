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

package stroom.lmdb.buffer;

import stroom.util.io.ByteSize;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lmdbjava.DbiFlags;
import org.lmdbjava.Env;
import org.lmdbjava.KeyRange;
import org.lmdbjava.Txn;

import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/// Checks that each [BufferKeyRange] factory and builder method passes its keys and options on to
/// lmdbjava's [KeyRange]. TestKeyRange checks the ranges themselves, shape by shape.
class TestBufferKeyRange {

    private static Env env;
    private static BufferDbi dbi;

    @BeforeAll
    static void setUp(@TempDir final Path tempDir) {
        env = Env.builder()
                .mapSize(ByteSize.ofMebibytes(4).getBytes())
                .open(tempDir);
        dbi = new BufferDbi(env.dbiBuilder()
                .name("test")
                .defaultComparator()
                .flags(DbiFlags.MDB_CREATE)
                .open());
        try (final Txn txn = env.txnWrite()) {
            for (final String key : List.of("a", "ba", "bb", "c", "d")) {
                dbi.put(txn, TestBufferDbi.direct(key), TestBufferDbi.direct(key));
            }
            txn.commit();
        }
    }

    @AfterAll
    static void tearDown() {
        env.close();
    }

    @Test
    void all() {
        assertThat(keys(BufferKeyRange.all())).containsExactly("a", "ba", "bb", "c", "d");
        assertThat(keys(BufferKeyRange.allBackward())).containsExactly("d", "c", "bb", "ba", "a");
    }

    @Test
    void prefix() {
        assertThat(keys(BufferKeyRange.prefix(TestBufferDbi.direct("b")))).containsExactly("ba", "bb");
        assertThat(keys(BufferKeyRange.prefixBackward(TestBufferDbi.direct("b")))).containsExactly("bb", "ba");
    }

    @Test
    void prefixBuilder() {
        assertThat(keys(BufferKeyRange.builder()
                .prefix(TestBufferDbi.direct("b"))
                .reverse()
                .addressThreshold(0)
                .build()))
                .containsExactly("bb", "ba");
        assertThat(keys(BufferKeyRange.builder().reverse().prefix(TestBufferDbi.direct("b")).reverse(false).build()))
                .containsExactly("ba", "bb");
    }

    @Test
    void rangeBuilderStartAndStop() {
        assertThat(keys(BufferKeyRange.builder()
                .startInclusive(TestBufferDbi.direct("ba"))
                .stopExclusive(TestBufferDbi.direct("d"))
                .build()))
                .containsExactly("ba", "bb", "c");
        assertThat(keys(BufferKeyRange.builder()
                .startExclusive(TestBufferDbi.direct("ba"))
                .stopInclusive(TestBufferDbi.direct("c"))
                .build()))
                .containsExactly("bb", "c");
        assertThat(keys(BufferKeyRange.builder()
                .start(TestBufferDbi.direct("bb"), false)
                .stop(TestBufferDbi.direct("d"), true)
                .addressThreshold(1)
                .build()))
                .containsExactly("c", "d");
    }

    @Test
    void rangeBuilderStopFirstAndReverse() {
        assertThat(keys(BufferKeyRange.builder()
                .stopInclusive(TestBufferDbi.direct("ba"))
                .build()))
                .containsExactly("a", "ba");
        assertThat(keys(BufferKeyRange.builder()
                .stopExclusive(TestBufferDbi.direct("ba"))
                .reverse()
                .startInclusive(TestBufferDbi.direct("c"))
                .build()))
                .containsExactly("c", "bb");
        assertThat(keys(BufferKeyRange.builder()
                .stop(TestBufferDbi.direct("bb"), false)
                .start(TestBufferDbi.direct("a"), false)
                .reverse(false)
                .build()))
                .containsExactly("ba");
    }

    @Test
    void builderWithNoKeys() {
        assertThat(keys(BufferKeyRange.builder().reverse(true).build()))
                .containsExactly("d", "c", "bb", "ba", "a");
    }

    @Test
    void keyIsTakenWhenGiven() {
        final ByteBuffer prefix = TestBufferDbi.direct("bx");
        prefix.limit(1);
        final BufferKeyRange range = BufferKeyRange.prefix(prefix);
        // Widening the buffer afterwards does not change the range.
        prefix.limit(2);
        assertThat(keys(range)).containsExactly("ba", "bb");
    }

    @Test
    void ofAnLmdbjavaRange() {
        final KeyRange keyRange = KeyRange.allBackward();
        final BufferKeyRange range = BufferKeyRange.of(keyRange);
        assertThat(range.keyRange()).isSameAs(keyRange);
        assertThat(keys(range)).containsExactly("d", "c", "bb", "ba", "a");
    }

    private static List<String> keys(final BufferKeyRange range) {
        final List<String> keys = new ArrayList<>();
        try (final Txn txn = env.txnRead();
                final BufferCursorIterable iterable = dbi.iterate(txn, range)) {
            for (final BufferKeyVal keyVal : iterable) {
                keys.add(TestBufferDbi.string(keyVal.key()));
            }
        }
        return keys;
    }
}
