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

import stroom.lmdb.buffer.BufferCursorIterable;
import stroom.lmdb.buffer.BufferDbi;
import stroom.lmdb.buffer.BufferKeyRange;
import stroom.lmdb.buffer.BufferKeyVal;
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
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

/// Checks that lmdbjava's [KeyRange] returns the right entries, in the right order, for every range
/// shape Stroom uses, against a model worked out from the sorted list of keys. Stroom used its own
/// range classes until lmdbjava 0.10; this test checked both before they were replaced.
///
/// The keys are 1 to 3 bytes long and made from bytes either side of 0x80, so unsigned order,
/// shorter-key-first order and prefixes ending in 0xFF are all covered. Each lmdbjava range is read
/// with ending by address off, after one entry, after 32 entries, with no threshold of its own (so
/// lmdbjava's default applies), and in a write transaction (where it never applies). It needs
/// lmdbjava's default thresholds, so it runs in a JVM of its own: stroom-lmdb's lmdbjavaRangeTest task.
class TestKeyRange {

    private static final byte[] BYTES = {0x00, 0x01, 0x7F, (byte) 0x80, (byte) 0x81, (byte) 0xFE, (byte) 0xFF};
    private static final HexFormat HEX = HexFormat.of();
    // No threshold set on the range, so lmdbjava uses its default.
    private static final int DEFAULT = -1;

    private static Env env;
    private static BufferDbi dbi;
    private static List<byte[]> bounds;
    // Every key, in LMDB's default order (unsigned bytes, then shorter first).
    private static List<byte[]> sortedKeys;

    @BeforeAll
    static void setUp(@TempDir final Path tempDir) {
        // Runs in its own JVM (stroom-lmdb's lmdbjavaRangeTest task), as the test task turns ending
        // by address off for every range. Skipped anywhere else.
        LmdbJavaThresholds.requireRangeTestTask(TestKeyRange.class.getSimpleName());
        env = Env.builder()
                .mapSize(ByteSize.ofMebibytes(4).getBytes())
                .open(tempDir);
        dbi = new BufferDbi(env.dbiBuilder()
                .name("test")
                .defaultComparator()
                .flags(DbiFlags.MDB_CREATE)
                .open());

        final List<byte[]> keys = new ArrayList<>();
        for (final byte b1 : BYTES) {
            keys.add(new byte[]{b1});
            for (final byte b2 : BYTES) {
                keys.add(new byte[]{b1, b2});
                for (final byte b3 : BYTES) {
                    keys.add(new byte[]{b1, b2, b3});
                }
            }
        }
        sortedKeys = keys.stream()
                .sorted(Arrays::compareUnsigned)
                .toList();
        try (final Txn txn = env.txnWrite()) {
            final ByteBuffer value = ByteBuffer.allocateDirect(0);
            for (final byte[] key : keys) {
                dbi.put(txn, direct(key), value);
            }
            txn.commit();
        }

        // Every 1 and 2 byte key, some 3 byte keys, and keys that are not in the database.
        bounds = new ArrayList<>();
        for (final byte[] key : keys) {
            if (key.length < 3) {
                bounds.add(key);
            }
        }
        bounds.add(new byte[]{0x00, 0x00, 0x00});
        bounds.add(new byte[]{(byte) 0x80, (byte) 0xFF, 0x00});
        bounds.add(new byte[]{(byte) 0xFF, (byte) 0xFF, (byte) 0xFF});
        bounds.add(new byte[]{0x02});
        bounds.add(new byte[]{(byte) 0x80, 0x02});
        bounds.add(new byte[]{0x7F, (byte) 0x80, (byte) 0x80, 0x01});
        bounds.add(new byte[]{(byte) 0xFF, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF});
    }

    @AfterAll
    static void tearDown() {
        // Null when the test was skipped outside the lmdbjavaRangeTest task.
        if (env != null) {
            env.close();
        }
    }

    @Test
    void testAll() {
        for (final boolean reverse : new boolean[]{false, true}) {
            check("all reverse=" + reverse,
                    model(null, false, null, false, reverse),
                    // A range with no end has no address threshold to set.
                    threshold -> BufferKeyRange.builder().reverse(reverse).build());
        }
    }

    @Test
    void testStartOnly() {
        for (final byte[] start : bounds) {
            for (final boolean inclusive : new boolean[]{true, false}) {
                for (final boolean reverse : new boolean[]{false, true}) {
                    check(describe(start, inclusive, null, false, reverse),
                            model(start, inclusive, null, false, reverse),
                            threshold -> withThreshold(BufferKeyRange.builder()
                                    .start(direct(start), inclusive)
                                    .reverse(reverse), threshold).build());
                }
            }
        }
    }

    @Test
    void testStopOnly() {
        for (final byte[] stop : bounds) {
            for (final boolean inclusive : new boolean[]{true, false}) {
                for (final boolean reverse : new boolean[]{false, true}) {
                    check(describe(null, false, stop, inclusive, reverse),
                            model(null, false, stop, inclusive, reverse),
                            threshold -> withThreshold(BufferKeyRange.builder()
                                    .stop(direct(stop), inclusive)
                                    .reverse(reverse), threshold).build());
                }
            }
        }
    }

    @Test
    void testStartAndStop() {
        int wrongWay = 0;
        for (final byte[] start : bounds) {
            for (final byte[] stop : bounds) {
                for (final boolean reverse : new boolean[]{false, true}) {
                    final int order = Arrays.compareUnsigned(start, stop);
                    final boolean isWrongWay = reverse
                            ? order < 0
                            : order > 0;
                    for (final boolean startInclusive : new boolean[]{true, false}) {
                        for (final boolean stopInclusive : new boolean[]{true, false}) {
                            final String description = describe(
                                    start, startInclusive, stop, stopInclusive, reverse);
                            final Function<Integer, BufferKeyRange> lmdbjavaRange = threshold ->
                                    withThreshold(BufferKeyRange.builder()
                                            .start(direct(start), startInclusive)
                                            .stop(direct(stop), stopInclusive)
                                            .reverse(reverse), threshold).build();
                            if (isWrongWay) {
                                // A wrong-way range returns nothing (decision 2).
                                wrongWay++;
                                for (final int threshold : thresholds()) {
                                    assertThat(readLmdbjava(lmdbjavaRange, threshold, false))
                                            .as(description)
                                            .isEmpty();
                                }
                            } else {
                                check(description,
                                        model(start, startInclusive, stop, stopInclusive, reverse),
                                        lmdbjavaRange);
                            }
                        }
                    }
                }
            }
        }
        assertThat(wrongWay).isPositive();
    }

    @Test
    void testPrefix() {
        final List<byte[]> prefixes = new ArrayList<>(bounds);
        prefixes.add(new byte[0]);
        for (final byte[] prefix : prefixes) {
            for (final boolean reverse : new boolean[]{false, true}) {
                check("prefix " + HEX.formatHex(prefix) + " reverse=" + reverse,
                        prefixModel(prefix, reverse),
                        threshold -> withThreshold(BufferKeyRange.builder()
                                .prefix(direct(prefix))
                                .reverse(reverse), threshold).build());
            }
        }
    }

    /// The TemporalStateDb and SessionDb pattern: read backwards from a seek key that starts with a
    /// prefix as far as the prefix, as a bounded reverse range. It must return what their old code
    /// did: read backwards from the seek key and stop at the first key without the prefix.
    @Test
    void testReverseSeekBoundedByPrefix() {
        int count = 0;
        for (final byte[] prefix : bounds) {
            for (final byte[] suffix : bounds) {
                final byte[] seek = concat(prefix, suffix);
                count++;
                final List<String> expected = model(seek, true, prefix, true, true);
                assertThat(untilPrefixEndsModel(seek, prefix))
                        .as("seek " + HEX.formatHex(seek) + " prefix " + HEX.formatHex(prefix))
                        .isEqualTo(expected);
                for (final int threshold : thresholds()) {
                    for (final boolean write : new boolean[]{false, true}) {
                        assertThat(readLmdbjava(t -> withThreshold(BufferKeyRange.builder()
                                        .startInclusive(direct(seek))
                                        .stopInclusive(direct(prefix))
                                        .reverse(), t).build(),
                                threshold,
                                write))
                                .as("seek " + HEX.formatHex(seek) + " prefix " + HEX.formatHex(prefix)
                                    + " threshold " + threshold + " write " + write)
                                .isEqualTo(expected);
                    }
                }
            }
        }
        assertThat(count).isPositive();
    }

    private void check(final String description,
                       final List<String> expected,
                       final Function<Integer, BufferKeyRange> lmdbjavaRange) {
        for (final int threshold : thresholds()) {
            for (final boolean write : new boolean[]{false, true}) {
                assertThat(readLmdbjava(lmdbjavaRange, threshold, write))
                        .as(description + " threshold " + threshold + " write " + write)
                        .isEqualTo(expected);
            }
        }
    }

    /// 0 is off and 1 ends by address after the first entry. 32 is set on the range itself, and
    /// DEFAULT sets nothing, so lmdbjava falls back to its default (32 for ranges, 128 for prefixes).
    private static int[] thresholds() {
        return new int[]{0, 1, 32, DEFAULT};
    }

    private static BufferKeyRange.RangeBuilder withThreshold(final BufferKeyRange.RangeBuilder builder,
                                                             final int threshold) {
        return threshold == DEFAULT
                ? builder
                : builder.addressThreshold(threshold);
    }

    private static BufferKeyRange.PrefixBuilder withThreshold(final BufferKeyRange.PrefixBuilder builder,
                                                              final int threshold) {
        return threshold == DEFAULT
                ? builder
                : builder.addressThreshold(threshold);
    }

    /// The keys a range should return, worked out from the sorted key list.
    private static List<String> model(final byte[] start,
                                      final boolean startInclusive,
                                      final byte[] stop,
                                      final boolean stopInclusive,
                                      final boolean reverse) {
        final List<String> keys = new ArrayList<>();
        for (final byte[] key : sortedKeys) {
            // In a reverse range the start is the higher key.
            final byte[] low = reverse ? stop : start;
            final boolean lowInclusive = reverse ? stopInclusive : startInclusive;
            final byte[] high = reverse ? start : stop;
            final boolean highInclusive = reverse ? startInclusive : stopInclusive;
            final boolean aboveLow = low == null
                                     || Arrays.compareUnsigned(key, low) > 0
                                     || (lowInclusive && Arrays.equals(key, low));
            final boolean belowHigh = high == null
                                      || Arrays.compareUnsigned(key, high) < 0
                                      || (highInclusive && Arrays.equals(key, high));
            if (aboveLow && belowHigh) {
                keys.add(HEX.formatHex(key));
            }
        }
        return reverse ? keys.reversed() : keys;
    }

    private static List<String> prefixModel(final byte[] prefix, final boolean reverse) {
        final List<String> keys = new ArrayList<>();
        for (final byte[] key : sortedKeys) {
            if (key.length >= prefix.length
                && Arrays.equals(key, 0, prefix.length, prefix, 0, prefix.length)) {
                keys.add(HEX.formatHex(key));
            }
        }
        return reverse ? keys.reversed() : keys;
    }

    /// The keys read backwards from `seek`, stopping at the first key that does not start with
    /// `prefix`, worked out from the sorted key list.
    private static List<String> untilPrefixEndsModel(final byte[] seek, final byte[] prefix) {
        final List<String> keys = new ArrayList<>();
        for (final byte[] key : sortedKeys.reversed()) {
            if (Arrays.compareUnsigned(key, seek) > 0) {
                continue;
            }
            if (key.length < prefix.length
                || !Arrays.equals(key, 0, prefix.length, prefix, 0, prefix.length)) {
                break;
            }
            keys.add(HEX.formatHex(key));
        }
        return keys;
    }

    private static List<String> readLmdbjava(final Function<Integer, BufferKeyRange> range,
                                             final int threshold,
                                             final boolean write) {
        final List<String> keys = new ArrayList<>();
        try (final Txn txn = write
                ? env.txnWrite()
                : env.txnRead()) {
            try (final BufferCursorIterable iterable = dbi.iterate(txn, range.apply(threshold))) {
                for (final BufferKeyVal keyVal : iterable) {
                    keys.add(hex(keyVal.key()));
                }
            }
            if (write) {
                txn.abort();
            }
        }
        return keys;
    }

    private static String describe(final byte[] start,
                                   final boolean startInclusive,
                                   final byte[] stop,
                                   final boolean stopInclusive,
                                   final boolean reverse) {
        return "start " + (start == null ? "-" : HEX.formatHex(start) + (startInclusive ? " incl" : " excl"))
               + ", stop " + (stop == null ? "-" : HEX.formatHex(stop) + (stopInclusive ? " incl" : " excl"))
               + ", reverse=" + reverse;
    }

    private static byte[] concat(final byte[] a, final byte[] b) {
        final byte[] result = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, result, a.length, b.length);
        return result;
    }

    private static ByteBuffer direct(final byte[] bytes) {
        final ByteBuffer byteBuffer = ByteBuffer.allocateDirect(bytes.length);
        byteBuffer.put(bytes);
        return byteBuffer.flip();
    }

    private static String hex(final ByteBuffer byteBuffer) {
        final byte[] bytes = new byte[byteBuffer.remaining()];
        byteBuffer.duplicate().get(bytes);
        return HEX.formatHex(bytes);
    }
}
