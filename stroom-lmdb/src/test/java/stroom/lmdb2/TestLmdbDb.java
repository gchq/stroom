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

package stroom.lmdb2;

import stroom.bytebuffer.ByteBufferPool;
import stroom.bytebuffer.ByteBufferPoolFactory;
import stroom.bytebuffer.PooledByteBufferPair;
import stroom.lmdb.LmdbConfig;
import stroom.lmdb.stream.LmdbEntry;
import stroom.lmdb.stream.LmdbKeyRange;
import stroom.util.io.ByteSize;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.lmdbjava.EnvFlags;
import org.lmdbjava.PutFlagSet;
import org.lmdbjava.PutFlags;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(MockitoExtension.class)
public class TestLmdbDb {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TestLmdbEnv.class);
    public static final String DB_NAME = "db";

    @Mock
    private LmdbConfig mockLmdbConfig;
    private final ByteBufferPool byteBufferPool = new ByteBufferPoolFactory().getByteBufferPool();

    @Test
    void testDropDb(@TempDir final Path tempDir) {
        Mockito.when(mockLmdbConfig.getMaxStoreSize())
                .thenReturn(ByteSize.ofKibibytes(512));
        Mockito.when(mockLmdbConfig.getMaxReaders())
                .thenReturn(1);

        try (final LmdbEnv lmdbEnv = createEnv(tempDir)) {
            final LmdbDb db = lmdbEnv.openDb(DB_NAME);
            putData(lmdbEnv, db);

            assertThat(getCount(lmdbEnv, db))
                    .isEqualTo(10);

            lmdbEnv.write(writeTxn -> {
                db.drop(writeTxn);
                writeTxn.commit();
            });

            assertThat(getCount(lmdbEnv, db))
                    .isEqualTo(0);

            putData(lmdbEnv, db);

            assertThat(getCount(lmdbEnv, db))
                    .isEqualTo(10);
        }
    }

    @Test
    void testPutFlags(@TempDir final Path tempDir) {
        Mockito.when(mockLmdbConfig.getMaxStoreSize())
                .thenReturn(ByteSize.ofKibibytes(512));
        Mockito.when(mockLmdbConfig.getMaxReaders())
                .thenReturn(1);

        try (final LmdbEnv lmdbEnv = createEnv(tempDir)) {
            final LmdbDb db = lmdbEnv.openDb(DB_NAME);
            final ByteBuffer keyB = directBuffer("b");

            lmdbEnv.write(writeTxn -> {
                // No flags: put, then overwrite
                assertThat(db.put(writeTxn, keyB, directBuffer("1"))).isTrue();
                assertThat(db.put(writeTxn, keyB, directBuffer("2"))).isTrue();
                assertThat(getString(db.get(writeTxn, keyB))).isEqualTo("2");

                // MDB_NOOVERWRITE on an existing key: not put, value kept
                assertThat(db.put(writeTxn, keyB, directBuffer("3"), PutFlags.MDB_NOOVERWRITE)).isFalse();
                assertThat(getString(db.get(writeTxn, keyB))).isEqualTo("2");

                // MDB_APPEND with a key before the last key: not put
                final PutFlagSet appendFlags = PutFlagSet.of(PutFlags.MDB_NOOVERWRITE, PutFlags.MDB_APPEND);
                assertThat(db.put(writeTxn, directBuffer("a"), directBuffer("4"), appendFlags)).isFalse();
                assertThat(db.get(writeTxn, directBuffer("a"))).isNull();

                // MDB_APPEND with a key after the last key: put
                assertThat(db.put(writeTxn, directBuffer("c"), directBuffer("5"), appendFlags)).isTrue();
                assertThat(getString(db.get(writeTxn, directBuffer("c")))).isEqualTo("5");
                writeTxn.commit();
            });
        }
    }

    private static ByteBuffer directBuffer(final String value) {
        final byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        final ByteBuffer byteBuffer = ByteBuffer.allocateDirect(bytes.length);
        byteBuffer.put(bytes);
        return byteBuffer.flip();
    }

    private static String getString(final ByteBuffer byteBuffer) {
        return StandardCharsets.UTF_8.decode(byteBuffer.duplicate()).toString();
    }

    private void putData(final LmdbEnv lmdbEnv, final LmdbDb db) {
        lmdbEnv.write(writeTxn -> {
            try (final PooledByteBufferPair pair = byteBufferPool.getPooledBufferPair(
                    20, 20)) {
                final ByteBuffer keyBuf = pair.getKeyBuffer();
                final ByteBuffer valBuf = pair.getValueBuffer();

                for (int i = 0; i < 10; i++) {
                    keyBuf.clear();
                    valBuf.clear();
                    keyBuf.put(("key-" + i).getBytes(StandardCharsets.UTF_8));
                    keyBuf.flip();
                    valBuf.put(("val-" + i).getBytes(StandardCharsets.UTF_8));
                    valBuf.flip();
                    db.put(writeTxn, keyBuf, valBuf);
                }
                writeTxn.commit();
            }
        });
    }

    private static int getCount(final LmdbEnv lmdbEnv, final LmdbDb db) {
        final AtomicInteger counter = new AtomicInteger();
        lmdbEnv.read(readTxn -> {
            try (final Stream<LmdbEntry> stream  = db.stream(readTxn)) {
                counter.set((int) stream.count());
            }
        });
        return counter.get();
    }

    private LmdbEnv createEnv(final Path tempDir) {
        final LmdbEnvDir lmdbEnvDir = new LmdbEnvDir(tempDir, true);
        try {
            final LmdbEnv lmdbEnv = LmdbEnv
                    .builder()
                    .config(mockLmdbConfig)
                    .lmdbEnvDir(lmdbEnvDir)
                    .maxDbs(2)
                    .addEnvFlag(EnvFlags.MDB_NOTLS)
                    .build();
            LOGGER.debug("Created LmdbEnv in {} with config {}", lmdbEnvDir, mockLmdbConfig);
            return lmdbEnv;
        } catch (final Exception e) {
            throw new RuntimeException(LogUtil.message("Error creating/opening LMDB Env in {} with config {} - ",
                    lmdbEnvDir, mockLmdbConfig, LogUtil.exceptionMessage(e)), e);
        }
    }
}
