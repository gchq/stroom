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

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lmdbjava.DbiFlags;
import org.lmdbjava.Env;
import org.lmdbjava.PutFlags;
import org.lmdbjava.Txn;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ReadOnlyBufferException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestBufferDbi {

    private Env env;
    private BufferDbi dbi;

    @BeforeEach
    void setUp(@TempDir final Path tempDir) {
        env = Env.builder()
                .mapSize(ByteSize.ofMebibytes(4).getBytes())
                .open(tempDir);
        dbi = new BufferDbi(env.dbiBuilder()
                .name("test")
                .defaultComparator()
                .flags(DbiFlags.MDB_CREATE)
                .open());
    }

    @AfterEach
    void tearDown() {
        env.close();
    }

    @Test
    void putThenGet() {
        try (final Txn txn = env.txnWrite()) {
            assertThat(dbi.put(txn, direct("a"), direct("1"))).isTrue();
            txn.commit();
        }
        try (final Txn txn = env.txnRead()) {
            final ByteBuffer val = dbi.get(txn, direct("a"));
            assertThat(string(val)).isEqualTo("1");
            assertThat(val.isDirect()).isTrue();
            assertThat(val.isReadOnly()).isTrue();
            assertThat(val.order()).isEqualTo(ByteOrder.BIG_ENDIAN);
        }
    }

    @Test
    void getOfMissingKeyIsNull() {
        try (final Txn txn = env.txnRead()) {
            assertThat(dbi.get(txn, direct("missing"))).isNull();
        }
    }

    @Test
    void returnedBuffersCannotBeWritten() {
        dbi.put(direct("a"), direct("1"));
        try (final Txn txn = env.txnRead()) {
            final ByteBuffer val = dbi.get(txn, direct("a"));
            assertThatThrownBy(() -> val.put(0, (byte) 'x'))
                    .isInstanceOf(ReadOnlyBufferException.class);
        }
    }

    @Test
    void keyIsTheBuffersRemainingBytes() {
        // "xab" with position 1 and limit 2 is the key "a".
        final ByteBuffer key = direct("xab");
        key.position(1).limit(2);
        dbi.put(key, direct("1"));
        try (final Txn txn = env.txnRead()) {
            assertThat(string(dbi.get(txn, direct("a")))).isEqualTo("1");
            assertThat(dbi.get(txn, direct("xab"))).isNull();
        }
        // The buffer's position and limit are left as they were.
        assertThat(key.position()).isEqualTo(1);
        assertThat(key.limit()).isEqualTo(2);
    }

    @Test
    void heapBuffersAreAccepted() {
        dbi.put(heap("a"), heap("1"));
        try (final Txn txn = env.txnRead()) {
            assertThat(string(dbi.get(txn, heap("a")))).isEqualTo("1");
        }
    }

    @Test
    void putWithNoOverwriteReturnsFalseForAnExistingKey() {
        dbi.put(direct("a"), direct("1"));
        try (final Txn txn = env.txnWrite()) {
            assertThat(dbi.put(txn, direct("a"), direct("2"), PutFlags.MDB_NOOVERWRITE)).isFalse();
            txn.commit();
        }
        try (final Txn txn = env.txnRead()) {
            assertThat(string(dbi.get(txn, direct("a")))).isEqualTo("1");
        }
    }

    @Test
    void reserveGivesAWritableBufferForTheValue() {
        try (final Txn txn = env.txnWrite()) {
            final ByteBuffer reserved = dbi.reserve(txn, direct("a"), 3, null);
            assertThat(reserved.isReadOnly()).isFalse();
            assertThat(reserved.capacity()).isEqualTo(3);
            reserved.put("xyz".getBytes(StandardCharsets.UTF_8));
            txn.commit();
        }
        try (final Txn txn = env.txnRead()) {
            assertThat(string(dbi.get(txn, direct("a")))).isEqualTo("xyz");
        }
    }

    @Test
    void delete() {
        dbi.put(direct("a"), direct("1"));
        dbi.put(direct("b"), direct("2"));
        assertThat(dbi.delete(direct("a"))).isTrue();
        assertThat(dbi.delete(direct("a"))).isFalse();
        try (final Txn txn = env.txnWrite()) {
            assertThat(dbi.delete(txn, direct("b"), null)).isTrue();
            assertThat(dbi.delete(txn, direct("b"))).isFalse();
            txn.commit();
        }
        try (final Txn txn = env.txnRead()) {
            assertThat(dbi.stat(txn).entries()).isZero();
        }
    }

    @Test
    void forEachPassesEveryEntryInOrder() {
        putAll("b", "a", "c");
        final List<String> keys = new ArrayList<>();
        try (final Txn txn = env.txnRead()) {
            dbi.forEach(txn, (key, val) -> keys.add(string(key) + "=" + string(val)));
        }
        assertThat(keys).containsExactly("a=a", "b=b", "c=c");
    }

    @Test
    void forEachOfARange() {
        putAll("a", "ba", "bb", "c");
        final List<String> keys = new ArrayList<>();
        try (final Txn txn = env.txnRead()) {
            dbi.forEach(txn, BufferKeyRange.prefixBackward(direct("b")), (key, val) -> keys.add(string(key)));
        }
        assertThat(keys).containsExactly("bb", "ba");
    }

    @Test
    void streamOfARange() {
        putAll("a", "b", "c", "d");
        final BufferKeyRange range = BufferKeyRange.builder()
                .startExclusive(direct("a"))
                .stopInclusive(direct("c"))
                .build();
        try (final Txn txn = env.txnRead();
                final Stream<BufferKeyVal> stream = dbi.stream(txn, range)) {
            assertThat(stream.map(keyVal -> string(keyVal.key())).toList())
                    .containsExactly("b", "c");
        }
    }

    @Test
    void streamOfEverything() {
        putAll("b", "a");
        try (final Txn txn = env.txnRead();
                final Stream<BufferKeyVal> stream = dbi.stream(txn)) {
            assertThat(stream.map(keyVal -> string(keyVal.key())).toList())
                    .containsExactly("a", "b");
        }
    }

    @Test
    void iterateAndRemove() {
        putAll("a", "b", "c");
        try (final Txn txn = env.txnWrite()) {
            try (final BufferCursorIterable iterable = dbi.iterate(txn)) {
                final Iterator<BufferKeyVal> iterator = iterable.iterator();
                while (iterator.hasNext()) {
                    if (string(iterator.next().key()).equals("b")) {
                        iterator.remove();
                    }
                }
            }
            txn.commit();
        }
        try (final Txn txn = env.txnRead();
                final BufferCursorIterable iterable = dbi.iterate(txn)) {
            final List<String> keys = new ArrayList<>();
            iterable.forEach(keyVal -> keys.add(string(keyVal.key())));
            assertThat(keys).containsExactly("a", "c");
        }
    }

    @Test
    void dropEmptiesTheDatabase() {
        putAll("a", "b");
        try (final Txn txn = env.txnWrite()) {
            dbi.drop(txn);
            txn.commit();
        }
        try (final Txn txn = env.txnRead()) {
            assertThat(dbi.stat(txn).entries()).isZero();
        }
    }

    @Test
    void nameAndUnderlyingDbi() {
        assertThat(new String(dbi.name(), StandardCharsets.UTF_8)).isEqualTo("test");
        assertThat(dbi.dbi()).isNotNull();
    }

    private void putAll(final String... keys) {
        try (final Txn txn = env.txnWrite()) {
            for (final String key : keys) {
                dbi.put(txn, direct(key), direct(key));
            }
            txn.commit();
        }
    }

    static ByteBuffer direct(final String string) {
        final byte[] bytes = string.getBytes(StandardCharsets.UTF_8);
        return ByteBuffer.allocateDirect(bytes.length).put(bytes).flip();
    }

    static ByteBuffer heap(final String string) {
        return ByteBuffer.wrap(string.getBytes(StandardCharsets.UTF_8));
    }

    static String string(final ByteBuffer buffer) {
        return StandardCharsets.UTF_8.decode(buffer.duplicate()).toString();
    }
}
