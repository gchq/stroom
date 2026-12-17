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

package stroom.lmdb.stream;

import stroom.bytebuffer.ByteBufferUtils;
import stroom.util.io.ByteSize;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.io.TempDir;
import org.lmdbjava.CursorIterable;
import org.lmdbjava.CursorIterable.KeyVal;
import org.lmdbjava.Dbi;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// Checks that lmdbjava's [KeyRange] returns the right entries, in the right order, for every range
/// shape Stroom uses, and that Stroom's own [LmdbKeyRange] agrees, before the Stroom classes are
/// replaced. Both are checked against a model worked out from the sorted list of keys.
///
/// The keys are 1 to 3 bytes long and made from bytes either side of 0x80, so unsigned order,
/// shorter-key-first order and prefixes ending in 0xFF are all covered. Each lmdbjava range is read
/// with ending by address off, after one entry, after 32 entries, with no threshold of its own (so
/// lmdbjava's default applies), and in a write transaction (where it never applies). It needs
/// lmdbjava's default thresholds, so it runs in a JVM of its own: stroom-lmdb's lmdbjavaRangeTest task.
class TestLmdbKeyRange {

    private static final byte[] BYTES = {0x00, 0x01, 0x7F, (byte) 0x80, (byte) 0x81, (byte) 0xFE, (byte) 0xFF};
    private static final HexFormat HEX = HexFormat.of();
    // No threshold set on the range, so lmdbjava uses its default.
    private static final int DEFAULT = -1;

    private static Env<ByteBuffer> env;
    private static Dbi<ByteBuffer> dbi;
    private static List<byte[]> bounds;
    // Every key, in LMDB's default order (unsigned bytes, then shorter first).
    private static List<byte[]> sortedKeys;
    // Ranges where Stroom's own classes disagree with the model.
    private final List<String> stroomMismatches = new ArrayList<>();

    @BeforeAll
    static void setUp(@TempDir final Path tempDir) {
        // Runs in its own JVM (stroom-lmdb's lmdbjavaRangeTest task), as the test task turns ending
        // by address off for every range.
        LmdbJavaThresholds.assertDefaults(TestLmdbKeyRange.class.getSimpleName());
        env = Env.builder()
                .mapSize(ByteSize.ofMebibytes(4).getBytes())
                .open(tempDir);
        dbi = env.dbiBuilder()
                .name("test")
                .defaultComparator()
                .flags(DbiFlags.MDB_CREATE)
                .open();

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
        try (final Txn<ByteBuffer> txn = env.txnWrite()) {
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
        env.close();
    }

    @Test
    void testAll() {
        for (final boolean reverse : new boolean[]{false, true}) {
            final LmdbKeyRange stroomRange = reverse
                    ? LmdbKeyRange.allReverse()
                    : LmdbKeyRange.all();
            check("all reverse=" + reverse,
                    model(null, false, null, false, reverse),
                    stroomRange,
                    // A range with no end has no address threshold to set.
                    threshold -> KeyRange.builder().reverse(reverse).build());
        }
    }

    @Test
    void testStartOnly() {
        for (final byte[] start : bounds) {
            for (final boolean inclusive : new boolean[]{true, false}) {
                for (final boolean reverse : new boolean[]{false, true}) {
                    check(describe(start, inclusive, null, false, reverse),
                            model(start, inclusive, null, false, reverse),
                            LmdbKeyRange.builder()
                                    .start(direct(start), inclusive)
                                    .reverse(reverse)
                                    .build(),
                            threshold -> withThreshold(KeyRange.builder()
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
                            LmdbKeyRange.builder()
                                    .stop(direct(stop), inclusive)
                                    .reverse(reverse)
                                    .build(),
                            threshold -> withThreshold(KeyRange.builder()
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
                            final Function<Integer, KeyRange<ByteBuffer>> lmdbjavaRange = threshold ->
                                    withThreshold(KeyRange.builder()
                                            .start(direct(start), startInclusive)
                                            .stop(direct(stop), stopInclusive)
                                            .reverse(reverse), threshold).build();
                            if (isWrongWay) {
                                // Stroom refuses a wrong-way range; lmdbjava returns nothing (decision 2).
                                wrongWay++;
                                assertThatThrownBy(() -> LmdbKeyRange.builder()
                                        .start(direct(start), startInclusive)
                                        .stop(direct(stop), stopInclusive)
                                        .reverse(reverse)
                                        .build())
                                        .as(description)
                                        .isInstanceOf(IllegalStateException.class);
                                for (final int threshold : thresholds()) {
                                    assertThat(readLmdbjava(lmdbjavaRange, threshold, false))
                                            .as(description)
                                            .isEmpty();
                                }
                            } else {
                                check(description,
                                        model(start, startInclusive, stop, stopInclusive, reverse),
                                        LmdbKeyRange.builder()
                                                .start(direct(start), startInclusive)
                                                .stop(direct(stop), stopInclusive)
                                                .reverse(reverse)
                                                .build(),
                                        lmdbjavaRange);
                            }
                        }
                    }
                }
            }
        }
        assertThat(wrongWay).isPositive();
        assertThat(stroomMismatches).isEmpty();
    }

    @Test
    void testPrefix() {
        final List<byte[]> prefixes = new ArrayList<>(bounds);
        prefixes.add(new byte[0]);
        for (final byte[] prefix : prefixes) {
            for (final boolean reverse : new boolean[]{false, true}) {
                check("prefix " + HEX.formatHex(prefix) + " reverse=" + reverse,
                        prefixModel(prefix, reverse),
                        LmdbKeyRange.builder()
                                .prefix(direct(prefix))
                                .reverse(reverse)
                                .build(),
                        threshold -> withThreshold(KeyRange.builder()
                                .prefix(direct(prefix))
                                .reverse(reverse), threshold).build());
            }
        }
        // Two faults in Stroom's own prefix iterators, neither reached by Stroom code; lmdbjava gets
        // both right:
        // - In reverse it seeks to the prefix plus one but leaves trailing 0xFF bytes in place
        //   (00FF becomes 01FF, not 01), so it starts too high and can find nothing.
        // - Forward, an empty prefix is passed to LMDB as a seek key, which LMDB rejects.
        assertThat(stroomMismatches).containsExactlyInAnyOrder(
                "prefix 00ff reverse=true",
                "prefix 7fff reverse=true",
                "prefix 80ff reverse=true",
                "prefix feff reverse=true",
                "prefix  reverse=false threw BadValueSizeException");
    }

    /// The TemporalStateDb and SessionDb pattern: read backwards from a seek key and stop at the
    /// first key without the prefix, which lmdbjava does as a bounded reverse range.
    @Test
    void testReverseSeekBoundedByPrefix() {
        int count = 0;
        for (final byte[] prefix : bounds) {
            for (final byte[] suffix : bounds) {
                final byte[] seek = concat(prefix, suffix);
                count++;
                final List<String> expected = model(seek, true, prefix, true, true);
                assertThat(readStroomUntilPrefixEnds(seek, prefix))
                        .as("Stroom seek " + HEX.formatHex(seek) + " prefix " + HEX.formatHex(prefix))
                        .isEqualTo(expected);
                for (final int threshold : thresholds()) {
                    for (final boolean write : new boolean[]{false, true}) {
                        assertThat(readLmdbjava(t -> withThreshold(KeyRange.builder()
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

    @AfterEach
    void checkNoOtherMismatches(final TestInfo testInfo) {
        // testPrefix checks its own known mismatches.
        if (!testInfo.getDisplayName().startsWith("testPrefix")) {
            assertThat(stroomMismatches).isEmpty();
        }
    }

    private void check(final String description,
                       final List<String> expected,
                       final LmdbKeyRange stroomRange,
                       final Function<Integer, KeyRange<ByteBuffer>> lmdbjavaRange) {
        try {
            if (!readStroom(stroomRange).equals(expected)) {
                stroomMismatches.add(description);
            }
        } catch (final RuntimeException e) {
            stroomMismatches.add(description + " threw " + e.getClass().getSimpleName());
        }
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

    private static KeyRange.RangeBuilder<ByteBuffer> withThreshold(final KeyRange.RangeBuilder<ByteBuffer> builder,
                                                                   final int threshold) {
        return threshold == DEFAULT
                ? builder
                : builder.addressThreshold(threshold);
    }

    private static KeyRange.PrefixBuilder<ByteBuffer> withThreshold(final KeyRange.PrefixBuilder<ByteBuffer> builder,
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

    private static List<String> readStroom(final LmdbKeyRange range) {
        final List<String> keys = new ArrayList<>();
        try (final Txn<ByteBuffer> txn = env.txnRead();
                final LmdbIterable iterable = LmdbIterable.create(txn, dbi, range)) {
            for (final LmdbEntry entry : iterable) {
                keys.add(hex(entry.getKey()));
            }
        }
        return keys;
    }

    private static List<String> readStroomUntilPrefixEnds(final byte[] seek, final byte[] prefix) {
        final ByteBuffer prefixBuffer = direct(prefix);
        final List<String> keys = new ArrayList<>();
        try (final Txn<ByteBuffer> txn = env.txnRead();
                final LmdbIterable iterable = LmdbIterable.create(txn, dbi, LmdbKeyRange.builder()
                        .start(direct(seek))
                        .reverse()
                        .build())) {
            for (final LmdbEntry entry : iterable) {
                if (!ByteBufferUtils.containsPrefix(entry.getKey(), prefixBuffer)) {
                    break;
                }
                keys.add(hex(entry.getKey()));
            }
        }
        return keys;
    }

    private static List<String> readLmdbjava(final Function<Integer, KeyRange<ByteBuffer>> range,
                                             final int threshold,
                                             final boolean write) {
        final List<String> keys = new ArrayList<>();
        try (final Txn<ByteBuffer> txn = write
                ? env.txnWrite()
                : env.txnRead()) {
            try (final CursorIterable<ByteBuffer> iterable = dbi.iterate(txn, range.apply(threshold))) {
                for (final KeyVal<ByteBuffer> keyVal : iterable) {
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
