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

package stroom.lmdb2;

import stroom.lmdb.LmdbConfig;
import stroom.lmdb.segment.Segments;
import stroom.util.io.ByteSize;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.lmdbjava.EnvFlags;
import org.lmdbjava.PutFlags;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ExtendWith(MockitoExtension.class)
class TestLmdbKeySequence {

    private static final int HASH_LENGTH = Long.BYTES;

    private final LmdbKeySequence keySequence = new LmdbKeySequence();

    @Mock
    private LmdbConfig mockLmdbConfig;

    private LmdbEnv createEnv(final Path tempDir) {
        Mockito.when(mockLmdbConfig.getMaxStoreSize())
                .thenReturn(ByteSize.ofKibibytes(512));
        Mockito.when(mockLmdbConfig.getMaxReaders())
                .thenReturn(1);
        return LmdbEnv
                .builder()
                .config(mockLmdbConfig)
                .lmdbEnvDir(new LmdbEnvDir(tempDir, true))
                .maxDbs(1)
                .addEnvFlag(EnvFlags.MDB_NOTLS)
                .build();
    }

    @Test
    void testAddAndExtractSequenceNumber() {
        final MemorySegment hash = hashKey(42);

        // No sequence number.
        assertThat(keySequence.extractSequenceNumber(hash, HASH_LENGTH)).isZero();

        // As few bytes as the number needs, big-endian, after the hash.
        final MemorySegment key1 = keySequence.addSequenceNumber(hash, HASH_LENGTH, 1, Segments.HEAP_ALLOCATOR);
        assertThat(key1.byteSize()).isEqualTo(HASH_LENGTH + 1);
        assertThat(key1.asSlice(0, HASH_LENGTH).mismatch(hash)).isEqualTo(-1);
        assertThat(keySequence.extractSequenceNumber(key1, HASH_LENGTH)).isEqualTo(1);

        final MemorySegment key300 = keySequence.addSequenceNumber(hash, HASH_LENGTH, 300, Segments.HEAP_ALLOCATOR);
        assertThat(key300.byteSize()).isEqualTo(HASH_LENGTH + 2);
        assertThat(key300.get(ValueLayout.JAVA_BYTE, HASH_LENGTH)).isEqualTo((byte) 1);
        assertThat(key300.get(ValueLayout.JAVA_BYTE, HASH_LENGTH + 1)).isEqualTo((byte) 44);
        assertThat(keySequence.extractSequenceNumber(key300, HASH_LENGTH)).isEqualTo(300);

        final MemorySegment keyMax = keySequence.addSequenceNumber(
                hash, HASH_LENGTH, Long.MAX_VALUE, Segments.HEAP_ALLOCATOR);
        assertThat(keyMax.byteSize()).isEqualTo(HASH_LENGTH + Long.BYTES);
        assertThat(keySequence.extractSequenceNumber(keyMax, HASH_LENGTH)).isEqualTo(Long.MAX_VALUE);

        // Only the hash part of a longer key is kept.
        final MemorySegment key2 = keySequence.addSequenceNumber(key300, HASH_LENGTH, 2, Segments.HEAP_ALLOCATOR);
        assertThat(keySequence.extractSequenceNumber(key2, HASH_LENGTH)).isEqualTo(2);
        assertThat(key2.byteSize()).isEqualTo(HASH_LENGTH + 1);
    }

    @Test
    void testAddNegativeSequenceNumber() {
        assertThatThrownBy(() ->
                keySequence.addSequenceNumber(hashKey(1), HASH_LENGTH, -1, Segments.HEAP_ALLOCATOR))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void testFindAndDeleteWithHashClashes(@TempDir final Path tempDir) {
        try (final LmdbEnv lmdbEnv = createEnv(tempDir)) {
            final LmdbDb db = lmdbEnv.openDb("db");
            final MemorySegment hash = hashKey(7);

            lmdbEnv.write(writeTxn -> {
                // Nothing stored yet.
                assertThat(insert(db, writeTxn, hash, "a")).isTrue();
                // The same value again is found under the hash itself.
                assertThat(insert(db, writeTxn, hash, "a")).isFalse();
                // Different values with the same hash get sequence numbers 1 and 2.
                assertThat(insert(db, writeTxn, hash, "b")).isTrue();
                assertThat(insert(db, writeTxn, hash, "c")).isTrue();
                assertThat(insert(db, writeTxn, hash, "b")).isFalse();
                assertThat(insert(db, writeTxn, hash, "c")).isFalse();
                assertThat(sequenceNumbers(db, writeTxn, hash)).containsExactly(0L, 1L, 2L);

                // Delete the middle one; its value is then not found.
                keySequence.delete(db.getDbi(), writeTxn.get(), hash, val -> "b".equals(string(val)));
                assertThat(sequenceNumbers(db, writeTxn, hash)).containsExactly(0L, 2L);

                // A new value takes the number after the highest, not the gap.
                assertThat(insert(db, writeTxn, hash, "d")).isTrue();
                assertThat(sequenceNumbers(db, writeTxn, hash)).containsExactly(0L, 2L, 3L);

                // Deleting a value that is not there changes nothing.
                keySequence.delete(db.getDbi(), writeTxn.get(), hash, val -> "z".equals(string(val)));
                assertThat(sequenceNumbers(db, writeTxn, hash)).containsExactly(0L, 2L, 3L);

                // Another hash is not affected.
                assertThat(insert(db, writeTxn, hashKey(8), "a")).isTrue();
                assertThat(sequenceNumbers(db, writeTxn, hash)).containsExactly(0L, 2L, 3L);
                writeTxn.commit();
            });
        }
    }

    private boolean insert(final LmdbDb db, final WriteTxn writeTxn, final MemorySegment hash, final String value) {
        final MemorySegment valueSegment = MemorySegment.ofArray(value.getBytes(StandardCharsets.UTF_8));
        return keySequence.find(
                db.getDbi(),
                writeTxn.get(),
                hash,
                valueSegment,
                val -> Segments.contentEquals(val, valueSegment),
                match -> {
                    if (match.foundKey() != null) {
                        return false;
                    }
                    final MemorySegment key = match.nextSequenceNumber() == 0
                            ? hash
                            : keySequence.addSequenceNumber(
                                    hash, HASH_LENGTH, match.nextSequenceNumber(), Segments.HEAP_ALLOCATOR);
                    assertThat(db.put(writeTxn, key, valueSegment, PutFlags.MDB_NOOVERWRITE)).isTrue();
                    return true;
                });
    }

    private List<Long> sequenceNumbers(final LmdbDb db, final WriteTxn writeTxn, final MemorySegment hash) {
        final List<Long> numbers = new ArrayList<>();
        db.iterate(writeTxn, iterator -> iterator.forEachRemaining(keyVal -> {
            if (Segments.startsWith(keyVal.key(), hash)) {
                numbers.add(keySequence.extractSequenceNumber(keyVal.key(), HASH_LENGTH));
            }
        }));
        return numbers;
    }

    private static MemorySegment hashKey(final long hash) {
        final MemorySegment key = Segments.HEAP_ALLOCATOR.allocate(HASH_LENGTH);
        key.set(Segments.BE_LONG, 0, hash);
        return key;
    }

    private static String string(final MemorySegment segment) {
        return new String(segment.toArray(ValueLayout.JAVA_BYTE), StandardCharsets.UTF_8);
    }
}
