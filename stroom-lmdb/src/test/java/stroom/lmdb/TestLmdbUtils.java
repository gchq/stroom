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
import stroom.lmdb.buffer.BufferDbi;
import stroom.lmdb.buffer.BufferKeyRange;
import stroom.lmdb.buffer.BufferKeyVal;
import stroom.util.io.ByteSize;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lmdbjava.DbiFlags;
import org.lmdbjava.Env;
import org.lmdbjava.Txn;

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
            final BufferDbi dbi = setupDb(env, iterations);

            final AtomicInteger count = new AtomicInteger();
            try (final Txn txn = env.txnRead()) {
                LmdbIteration.forEach(txn, dbi, BufferKeyRange.all(), (key, val) -> {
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
            final BufferDbi dbi = setupDb(env, iterations);

            final AtomicInteger count = new AtomicInteger();
            try (final Txn txn = env.txnRead()) {
                for (final BufferKeyVal kv : dbi.iterate(txn)) {
                    count.incrementAndGet();
                }
            }

            assertThat(count.get()).isEqualTo(iterations * iterations);
        }
    }

//    @Test
//    void testPrefixIterator(@TempDir final Path path) {
//        final int iterations = 100;
//        try (final Env env = Env.builder()
//                .mapSize(ByteSize.ofMebibytes(1).getBytes())
//                .open(path)) {
//            final BufferDbi dbi = setupDb(env, iterations);
//
//            final AtomicInteger count = new AtomicInteger();
//            final ByteBuffer prefix = ByteBuffer.allocateDirect(Integer.BYTES);
//            for (int i = 0; i < iterations; i++) {
//                prefix.putInt(10);
//                prefix.flip();
//            }
//
//            try (final Txn txn = env.txnRead()) {
//                LmdbIterableSupport.iteratePrefix(txn, dbi, prefix, (key, val) -> {
//                    count.incrementAndGet();
//                });
//            }
//
//            assertThat(count.get()).isEqualTo(iterations);
//        }
//    }

    private BufferDbi setupDb(final Env env,
                              final int iterations) {
        final BufferDbi dbi = new BufferDbi(env.dbiBuilder()
                .name("test")
                .defaultComparator()
                .flags(DbiFlags.MDB_CREATE)
                .open());
        try (final Txn txn = env.txnWrite()) {
            final ByteBuffer key = ByteBuffer.allocateDirect(Integer.BYTES + Integer.BYTES);
            final ByteBuffer value = ByteBuffer.allocateDirect(0);
            for (int i = 0; i < iterations; i++) {
                for (int j = 0; j < iterations; j++) {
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
}
