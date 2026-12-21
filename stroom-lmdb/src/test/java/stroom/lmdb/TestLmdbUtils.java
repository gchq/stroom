/*
 * Copyright 2025 Crown Copyright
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
import stroom.lmdb.segment.Segments;
import stroom.util.io.ByteSize;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lmdbjava.CursorIterable;
import org.lmdbjava.CursorIterable.KeyVal;
import org.lmdbjava.Dbi;
import org.lmdbjava.DbiFlags;
import org.lmdbjava.Env;
import org.lmdbjava.KeyRange;
import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class TestLmdbUtils {

    @Test
    void copyDirectBuffer() {
        final ByteBuffer sourceBuffer = ByteBuffer.allocateDirect(Integer.BYTES);
        sourceBuffer.putInt(5);
        sourceBuffer.flip();
        final ByteBuffer outputBuffer = ByteBufferUtils.copyToDirectBuffer(sourceBuffer);
        assertThat(outputBuffer.getInt()).isEqualTo(5);
    }

    @Test
    void testIterator(@TempDir final Path path) {
        final int iterations = 100;
        try (final Env env = Env.builder()
                .mapSize(ByteSize.ofMebibytes(1).getBytes())
                .open(path)) {
            final Dbi dbi = setupDb(env, iterations);

            final AtomicInteger count = new AtomicInteger();
            try (final Txn txn = env.txnRead()) {
                LmdbIteration.forEach(txn, dbi, KeyRange.all(), (key, val) -> {
                    count.incrementAndGet();
                });
            }

            assertThat(count.get()).isEqualTo(iterations * iterations);
        }
    }

    @Test
    void testNativeIterator(@TempDir final Path path) {
        final int iterations = 100;
        try (final Env env = Env.builder()
                .mapSize(ByteSize.ofMebibytes(1).getBytes())
                .open(path)) {
            final Dbi dbi = setupDb(env, iterations);

            final AtomicInteger count = new AtomicInteger();
            try (final Txn txn = env.txnRead();
                    final CursorIterable iterable = dbi.iterate(txn)) {
                for (final KeyVal kv : iterable) {
                    count.incrementAndGet();
                }
            }

            assertThat(count.get()).isEqualTo(iterations * iterations);
        }
    }

    private Dbi setupDb(final Env env,
                        final int iterations) {
        final Dbi dbi = env.dbiBuilder()
                .name("test")
                .defaultComparator()
                .flags(DbiFlags.MDB_CREATE)
                .open();
        try (final Txn txn = env.txnWrite()) {
            final MemorySegment key = MemorySegment.ofArray(new byte[Integer.BYTES + Integer.BYTES]);
            final MemorySegment value = MemorySegment.ofArray(new byte[0]);
            for (int i = 0; i < iterations; i++) {
                for (int j = 0; j < iterations; j++) {
                    key.set(Segments.BE_INT, 0, i);
                    key.set(Segments.BE_INT, Integer.BYTES, j);
                    dbi.put(txn, key, value);
                }
            }
            txn.commit();
        }
        return dbi;
    }
}
