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
import org.lmdbjava.Txn;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static stroom.lmdb.buffer.TestBufferDbi.direct;
import static stroom.lmdb.buffer.TestBufferDbi.string;

class TestBufferCursorIterable {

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
        try (final Txn txn = env.txnWrite()) {
            for (final String key : List.of("a", "b", "c")) {
                dbi.put(txn, direct(key), direct(key + "1"));
            }
            txn.commit();
        }
    }

    @AfterEach
    void tearDown() {
        env.close();
    }

    @Test
    void entriesStayValidAfterTheIterationMovesOn() {
        // lmdbjava's KeyVal holder is reused for every entry; BufferKeyVal is not.
        final List<BufferKeyVal> entries = new ArrayList<>();
        try (final Txn txn = env.txnRead()) {
            try (final BufferCursorIterable iterable = dbi.iterate(txn)) {
                iterable.forEach(entries::add);
            }
            assertThat(entries)
                    .extracting(keyVal -> string(keyVal.key()) + "=" + string(keyVal.val()))
                    .containsExactly("a=a1", "b=b1", "c=c1");
        }
    }

    @Test
    void emptyRange() {
        try (final Txn txn = env.txnRead();
                final BufferCursorIterable iterable = dbi.iterate(txn, BufferKeyRange.prefix(direct("x")))) {
            assertThat(iterable.iterator().hasNext()).isFalse();
        }
    }

    @Test
    void iteratorMayBeCalledOnce() {
        try (final Txn txn = env.txnRead();
                final BufferCursorIterable iterable = dbi.iterate(txn)) {
            iterable.iterator();
            assertThatThrownBy(iterable::iterator).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void underlyingIterable() {
        try (final Txn txn = env.txnRead();
                final BufferCursorIterable iterable = dbi.iterate(txn)) {
            assertThat(iterable.cursorIterable()).isNotNull();
            final Iterator<BufferKeyVal> iterator = iterable.iterator();
            assertThat(iterator.hasNext()).isTrue();
        }
    }
}
