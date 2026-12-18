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

import stroom.bytebuffer.ByteBufferUtils;
import stroom.lmdb.LmdbConfig;
import stroom.lmdb.buffer.BufferKeyVal;
import stroom.lmdb.segment.Scratch;
import stroom.util.io.ByteSize;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.lmdbjava.DbiFlagSet;
import org.lmdbjava.Env.EnvInUseException;
import org.lmdbjava.EnvFlags;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ExtendWith(MockitoExtension.class)
class TestLmdbEnv {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TestLmdbEnv.class);

    @TempDir
    private Path tempDir;

    @Mock
    private LmdbConfig mockLmdbConfig;

    @Test
    void testGetDbNames() {
        Mockito.when(mockLmdbConfig.getMaxStoreSize())
                .thenReturn(ByteSize.ofKibibytes(512));
        Mockito.when(mockLmdbConfig.getMaxReaders())
                .thenReturn(1);

        try (final LmdbEnv lmdbEnv = createEnv()) {
            assertThat(lmdbEnv.getDbNames())
                    .isEmpty();
            assertThat(lmdbEnv.hasDb("foo"))
                    .isFalse();

            lmdbEnv.openDb("foo");
            assertThat(lmdbEnv.getDbNames())
                    .containsExactlyInAnyOrder("foo");
            assertThat(lmdbEnv.hasDb("foo"))
                    .isTrue();

            // Un-named DB exists by default
            final LmdbDb unNamedDb = lmdbEnv.openDb(null, DbiFlagSet.empty());
            lmdbEnv.read(readTxn -> {
                try (final Stream<BufferKeyVal> stream = unNamedDb.stream(readTxn)) {
                    stream.forEach(entry -> {
                        final ByteBuffer key = entry.key();
                        final ByteBuffer val = entry.val();
                        LOGGER.info("key: {}, val:{}",
                                ByteBufferUtils.byteBufferInfo(key),
                                ByteBufferUtils.byteBufferInfo(val));
                    });
                }
            });
            assertThat(lmdbEnv.getDbNames())
                    .containsExactlyInAnyOrder("foo");
        }
    }

    /// lmdbjava refuses to close an env with a transaction open, and leaves it open and usable.
    @Test
    void testCloseWithOpenReadTxn() {
        Mockito.when(mockLmdbConfig.getMaxStoreSize())
                .thenReturn(ByteSize.ofKibibytes(512));
        Mockito.when(mockLmdbConfig.getMaxReaders())
                .thenReturn(2);

        try (final LmdbEnv lmdbEnv = createEnv()) {
            lmdbEnv.openDb("foo");

            try (final ReadTxn readTxn = lmdbEnv.readTxn()) {
                readTxn.get();
                assertThatThrownBy(lmdbEnv::close)
                        .isInstanceOf(EnvInUseException.class);
            }

            assertThat(lmdbEnv.isClosed())
                    .isFalse();
            assertThat(lmdbEnv.hasDb("foo"))
                    .isTrue();

            lmdbEnv.close();
            assertThat(lmdbEnv.isClosed())
                    .isTrue();
            // A read after the close fails cleanly rather than touching unmapped memory
            assertThatThrownBy(() -> lmdbEnv.read(ReadTxn::get))
                    .hasMessageContaining("Environment is closed");
        }
    }

    @Test
    void testDelete_stillOpen() {
        Mockito.when(mockLmdbConfig.getMaxStoreSize())
                .thenReturn(ByteSize.ofKibibytes(512));
        Mockito.when(mockLmdbConfig.getMaxReaders())
                .thenReturn(1);

        try (final LmdbEnv lmdbEnv = createEnv()) {
            final String expectedPath = tempDir.toAbsolutePath().normalize().toString();
            assertThatThrownBy(lmdbEnv::delete)
                    .isInstanceOf(RuntimeException.class)
                    .hasMessage("LMDB environment at " + expectedPath + " is still open");
        }
    }

    @Test
    void testScratchClosesWithReadTxn() {
        Mockito.when(mockLmdbConfig.getMaxStoreSize())
                .thenReturn(ByteSize.ofKibibytes(512));
        Mockito.when(mockLmdbConfig.getMaxReaders())
                .thenReturn(2);

        try (final LmdbEnv lmdbEnv = createEnv()) {
            final Scratch scratch;
            try (final ReadTxn readTxn = lmdbEnv.readTxn()) {
                readTxn.get();
                scratch = readTxn.scratch();
                assertThat(readTxn.scratch())
                        .isSameAs(scratch);
                try (final Scratch.Frame frame = scratch.frame()) {
                    assertThat(frame.allocate(8).byteSize())
                            .isEqualTo(8);
                }
            }
            // The scratch's arena is closed with the transaction
            assertThatThrownBy(scratch::frame)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("closed");
        }
    }

    @Test
    void testScratchClosesWithUnopenedReadTxn() {
        Mockito.when(mockLmdbConfig.getMaxStoreSize())
                .thenReturn(ByteSize.ofKibibytes(512));
        Mockito.when(mockLmdbConfig.getMaxReaders())
                .thenReturn(2);

        try (final LmdbEnv lmdbEnv = createEnv()) {
            final Scratch scratch;
            try (final ReadTxn readTxn = lmdbEnv.readTxn()) {
                // No LMDB transaction is opened, but the scratch must still be freed
                scratch = readTxn.scratch();
            }
            assertThatThrownBy(scratch::frame)
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void testScratchClosesWithWriteTxnCommit() {
        Mockito.when(mockLmdbConfig.getMaxStoreSize())
                .thenReturn(ByteSize.ofKibibytes(512));
        Mockito.when(mockLmdbConfig.getMaxReaders())
                .thenReturn(2);

        try (final LmdbEnv lmdbEnv = createEnv()) {
            try (final WriteTxn writeTxn = lmdbEnv.writeTxn()) {
                writeTxn.get();
                final Scratch first = writeTxn.scratch();
                writeTxn.commit();
                assertThatThrownBy(first::frame)
                        .isInstanceOf(IllegalStateException.class);

                // The next transaction on the same wrapper gets a new scratch
                writeTxn.get();
                final Scratch second = writeTxn.scratch();
                assertThat(second)
                        .isNotSameAs(first);
                try (final Scratch.Frame frame = second.frame()) {
                    assertThat(frame.allocate(4).byteSize())
                            .isEqualTo(4);
                }
            }
        }
    }

    private LmdbEnv createEnv() {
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
