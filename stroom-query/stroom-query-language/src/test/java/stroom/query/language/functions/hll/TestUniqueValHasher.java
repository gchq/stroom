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

package stroom.query.language.functions.hll;

import stroom.query.language.functions.GroupValues;
import stroom.query.language.functions.Type;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValBoolean;
import stroom.query.language.functions.ValByte;
import stroom.query.language.functions.ValDate;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValDecimal;
import stroom.query.language.functions.ValDouble;
import stroom.query.language.functions.ValDuration;
import stroom.query.language.functions.ValErr;
import stroom.query.language.functions.ValFloat;
import stroom.query.language.functions.ValInteger;
import stroom.query.language.functions.ValIp;
import stroom.query.language.functions.ValJson;
import stroom.query.language.functions.ValList;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValPeriod;
import stroom.query.language.functions.ValShort;
import stroom.query.language.functions.ValString;
import stroom.query.language.functions.ValXml;

import net.openhft.hashing.LongHashFunction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntFunction;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestUniqueValHasher {

    // Hashes are stored and are sent between nodes, so a failure here means the stored format has changed.
    // These were worked out with xxhsum -H3 from the bytes each value is written as. A number is written in the
    // form a group keys it by, so equal numbers have one hash: a whole one as a long and any other as a decimal
    // where it fits one.
    static Stream<Arguments> goldenHashes() {
        return Stream.of(
                Arguments.of(ValNull.INSTANCE, 0xc44bdff4074eecdbL),
                Arguments.of(ValBoolean.create(true), 0x070d80d6a76865f3L),
                Arguments.of(ValFloat.create(1.5F), 0xb45db8966e597360L),
                Arguments.of(ValDouble.create(1.5D), 0xb45db8966e597360L),
                Arguments.of(ValInteger.create(1), 0xd8ab8df0ba7704d7L),
                Arguments.of(ValLong.create(1), 0xd8ab8df0ba7704d7L),
                Arguments.of(ValDateTime.create(1_790_000_000_000L), 0x6e5fd7499dec5ce0L),
                Arguments.of(ValString.create("1"), 0x15521b14c85d67d1L),
                Arguments.of(ValString.create("user1"), 0x98c3a7e82cf38a65L),
                Arguments.of(ValString.create("h" + Character.toString(0xE9)), 0x60cde8bda7db84bdL),
                Arguments.of(ValString.create("x".repeat(5_000)), 0xf72e5f3be4232107L),
                Arguments.of(ValErr.create("bad"), 0x7e9aa180a808cdccL),
                Arguments.of(ValDuration.create(1_000L), 0x8da8ce49a815e469L),
                Arguments.of(ValPeriod.create(1, 2, 3), 0xa8a047e43126b459L),
                Arguments.of(ValByte.create((byte) 1), 0xd8ab8df0ba7704d7L),
                Arguments.of(ValShort.create((short) 1), 0xd8ab8df0ba7704d7L),
                Arguments.of(ValXml.create(new byte[]{1, 2, 3}), 0xe9f3dcfa643c8824L),
                Arguments.of(ValDecimal.create(new BigDecimal("1.5")), 0xb45db8966e597360L),
                Arguments.of(ValIp.create(new byte[]{10, 0, 0, 1}), 0xd5893eaea4f38de3L),
                Arguments.of(ValDate.create(LocalDate.of(2024, 7, 1)), 0x514c124fa9a01f30L),
                Arguments.of(ValDateTime.create(Instant.parse("2024-07-01T10:00:00.123456789Z")), 0x6286c6d967d23c67L),
                Arguments.of(ValDuration.create(Duration.ofNanos(-1_500_000L)), 0xeb37ec9902423fdeL),
                // A list and JSON were pinned as first written, as they have no stored form before them
                Arguments.of(ValList.create(Type.STRING, List.of(ValString.create("a"), ValNull.INSTANCE)),
                        0xd0dac29a988be0d1L),
                Arguments.of(ValJson.parse("{\"a\":[1,true]}"), 0xfa3b313fcd1654b9L));
    }

    @ParameterizedTest
    @MethodSource("goldenHashes")
    void testGoldenHash(final Val val, final long expected) {
        assertThat(UniqueValHasher.hash(val))
                .as("%016x", UniqueValHasher.hash(val))
                .isEqualTo(expected);
    }

    // The hash of a duration is of the bytes that it is stored as: the type and eight bytes of milliseconds for one
    // that fits them, as it always was, and the long form of whole seconds and nanoseconds for any other.
    @Test
    void testDurationHashIsOfItsStoredBytes() {
        assertThat(UniqueValHasher.hash(ValDuration.create(1_000L)))
                .isEqualTo(hashOfHex("0ae803000000000000"));
        assertThat(UniqueValHasher.hash(ValDuration.create(Duration.ofNanos(-1_500_000L))))
                .isEqualTo(hashOfHex("41ffffffffffffffff3b83e6a0"));
        assertThat(UniqueValHasher.hash(ValDuration.create(Duration.ofSeconds(Long.MAX_VALUE, 999_999_999L))))
                .isEqualTo(hashOfHex("417fffffffffffffff3b9ac9ff"));
    }

    // A period is never a duration, so a day of the calendar and 24 hours are counted as two values, though a day
    // and 24 hours of a duration are one.
    @Test
    void testPeriodAndDurationAreTwoValues() {
        final long hours = UniqueValHasher.hash(ValDuration.create(Duration.ofHours(24)));
        assertThat(UniqueValHasher.hash(ValPeriod.create(0, 0, 1))).isNotEqualTo(hours);
        assertThat(UniqueValHasher.hash(ValDuration.create(Duration.ofDays(1)))).isEqualTo(hours);
        assertThat(UniqueValHasher.hash(ValPeriod.create(0, 0, 14)))
                .isEqualTo(UniqueValHasher.hash(ValPeriod.create(Period.ofWeeks(2))));
    }

    private static long hashOfHex(final String hex) {
        return LongHashFunction.xx3().hashBytes(HexFormat.of().parseHex(hex));
    }

    @Test
    void testGoldenHashesCoverAllTypes() {
        assertThat(goldenHashes().map(arguments -> ((Val) arguments.get()[0]).type()))
                .containsOnly(Type.values());
    }

    // Values must have the same hash if, and only if, they are equal as a group keys them, so equal numbers of
    // different types have one hash.
    @Test
    void testHashFollowsEquals() {
        final List<Val> vals = vals();
        final List<Val> sameVals = vals();
        for (int i = 0; i < vals.size(); i++) {
            for (int j = 0; j < vals.size(); j++) {
                final Val left = vals.get(i);
                final Val right = sameVals.get(j);
                assertThat(UniqueValHasher.hash(left) == UniqueValHasher.hash(right))
                        .as("%s %s and %s %s", left.type(), left, right.type(), right)
                        .isEqualTo(GroupValues.keyForm(left).equals(GroupValues.keyForm(right)));
            }
        }
    }

    @Test
    void testDifferentNaNsAreEqual() {
        final Val nan = ValDouble.create(Double.NaN);
        final Val otherNan = ValDouble.create(Double.longBitsToDouble(0x7ff8000000000001L));
        assertThat(otherNan).isEqualTo(nan);
        assertThat(UniqueValHasher.hash(otherNan)).isEqualTo(UniqueValHasher.hash(nan));

        final Val floatNan = ValFloat.create(Float.NaN);
        final Val otherFloatNan = ValFloat.create(Float.intBitsToFloat(0x7fc00001));
        assertThat(otherFloatNan).isEqualTo(floatNan);
        assertThat(UniqueValHasher.hash(otherFloatNan)).isEqualTo(UniqueValHasher.hash(floatNan));
    }

    @Test
    void testLongStringsAreNotCut() {
        final Set<Long> hashes = new HashSet<>();
        for (final int length : new int[]{63, 64, 65, 1_000, 1_001, 10_000, 1_000_000}) {
            hashes.add(UniqueValHasher.hash(ValString.create("a".repeat(length))));
            hashes.add(UniqueValHasher.hash(ValString.create("a".repeat(length - 1) + "b")));
        }
        assertThat(hashes).hasSize(14);
    }

    @Test
    void testNull() {
        assertThatThrownBy(() -> UniqueValHasher.hash(null))
                .isInstanceOf(NullPointerException.class);
    }

    // The sketch needs the hash to be evenly spread, even for values that are nearly the same.
    @Test
    void testSpread() {
        assertSpread(ValLong::create);
        assertSpread(ValInteger::create);
        assertSpread(i -> ValLong.create((long) i << 32));
        assertSpread(i -> ValDateTime.create(1_790_000_000_000L + i * 1000L));
        assertSpread(ValDouble::create);
        assertSpread(i -> ValString.create(String.valueOf(i)));
        assertSpread(i -> ValString.create("user" + i + "@example.com"));
        assertSpread(i -> ValString.create("10." + (i >> 16) + "." + ((i >> 8) & 0xFF) + "." + (i & 0xFF)));
        assertSpread(i -> ValString.create("x".repeat(2_000) + i));
    }

    private static void assertSpread(final IntFunction<Val> function) {
        final int precision = 14;
        final double standardError = 1.04 / Math.sqrt(1 << precision);
        final HyperLogLogPlusPlus sketch = new HyperLogLogPlusPlus(precision);
        // Each hash maps to the index of the value that made it, rather than to the value itself, so
        // the test doesn't hold every value (some are 2,000 characters long) in memory at once.
        final Map<Long, Integer> seen = new HashMap<>();
        int n = 0;
        for (final int limit : new int[]{1_000, 30_000, 200_000}) {
            while (n < limit) {
                final Val val = function.apply(n);
                final long hash = UniqueValHasher.hash(val);
                final Integer earlier = seen.put(hash, n);
                assertThat(earlier)
                        .as(() -> "Hash of " + val + " collides with that of " + function.apply(earlier))
                        .isNull();
                sketch.addHash(hash);
                n++;
            }
            assertThat((double) (sketch.estimate() - n) / n)
                    .as("%s n=%s", function.apply(0).type(), n)
                    .isBetween(-3 * standardError, 3 * standardError);
        }
    }

    private static List<Val> vals() {
        return Arrays.asList(
                ValNull.INSTANCE,
                ValBoolean.create(false),
                ValBoolean.create(true),
                ValByte.create((byte) 1),
                ValShort.create((short) 1),
                ValInteger.create(0),
                ValInteger.create(1),
                ValInteger.create(-1),
                ValInteger.create(Integer.MAX_VALUE),
                ValLong.create(0),
                ValLong.create(1),
                ValLong.create(-1),
                ValLong.create(Long.MIN_VALUE),
                ValFloat.create(1F),
                ValDouble.create(1D),
                ValDouble.create(0D),
                ValDouble.create(-0D),
                ValDouble.create(Double.NaN),
                ValDateTime.create(1L),
                ValDuration.create(1L),
                ValPeriod.create(0, 0, 0),
                ValPeriod.create(0, 0, 1),
                ValPeriod.create(0, 1, 0),
                ValPeriod.create(0, 0, -1),
                ValPeriod.create(1, 0, 0),
                ValPeriod.create(-1, 0, 0),
                ValString.create(""),
                ValString.create("1"),
                ValString.create("a"),
                ValString.create("A"),
                ValString.create("a "),
                ValString.create(Character.toString(0xE9)),
                ValString.create("e" + Character.toString(0x301)),
                ValString.create(Character.toString(0x1F600)),
                ValErr.create("a"),
                ValXml.create("a".getBytes(StandardCharsets.UTF_8)),
                ValList.create(Type.STRING, List.of()),
                ValList.create(Type.STRING, List.of(ValString.create("a"))),
                ValList.create(Type.LONG, List.of(ValLong.create(1))),
                ValList.ofAny(List.of(ValString.create("a"))),
                ValJson.parse("\"a\""),
                ValJson.parse("[1]"));
    }
}
