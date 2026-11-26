/*
 * Copyright 2024 Crown Copyright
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

package stroom.query.language.functions;

import stroom.query.language.types.TextReader;
import stroom.test.common.TestUtil;
import stroom.util.json.JsonUtil;

import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestValDuration {

    // The difference of the first and last datetimes, in milliseconds.
    private static final long MAX_MS = 315_537_897_599_999L;

    // The milliseconds are counted towards the lesser length, so the nanoseconds after them are never negative.
    @Test
    void nanoseconds() {
        final ValDuration minusOne = ValDuration.create(Duration.ofNanos(-1L));
        assertThat(minusOne.toLong()).isZero();
        assertThat(minusOne.getMilliseconds()).isEqualTo(-1L);
        assertThat(minusOne.getNanoOfMilli()).isEqualTo(999_999);
        assertThat(ValDuration.create(Duration.ofNanos(-1_500_000L)).toLong()).isEqualTo(-1L);
        assertThat(ValDuration.create(Duration.ofNanos(-1_500_000L)).toDouble()).isEqualTo(-1D);
        assertThat(minusOne.toDuration()).isEqualTo(Duration.ofNanos(-1L));
        assertThat(minusOne.toBoolean()).isTrue();
        assertThat(ValDuration.create(Duration.ofNanos(1_500_001L)).toLong()).isEqualTo(1L);
        assertThat(ValDuration.create(Duration.ofNanos(1_500_001L)).toDuration())
                .isEqualTo(Duration.ofNanos(1_500_001L));
    }

    @Test
    void equalOnlyToTheNanosecond() {
        assertThat(ValDuration.create(Duration.ofNanos(1_000_001L)))
                .isEqualTo(ValDuration.create(Duration.ofNanos(1_000_001L)))
                .hasSameHashCodeAs(ValDuration.create(Duration.ofNanos(1_000_001L)))
                .isNotEqualTo(ValDuration.create(1L));
        assertThat(ValDuration.create(Duration.ofMillis(5L))).isEqualTo(ValDuration.create(5L));
    }

    @Test
    void sortsToTheNanosecond() {
        final List<Val> values = new ArrayList<>(List.of(
                ValDuration.create(Duration.ofNanos(1_000_001L)),
                ValDuration.create(Duration.ofNanos(-1L)),
                ValDuration.create(1L),
                ValDuration.create(-1L)));
        values.sort(values.getFirst().getDefaultComparator(false));
        assertThat(values).containsExactly(
                ValDuration.create(-1L),
                ValDuration.create(Duration.ofNanos(-1L)),
                ValDuration.create(1L),
                ValDuration.create(Duration.ofNanos(1_000_001L)));
    }

    // Written as one literal, which is read again when an expression is compiled from its text.
    @Test
    void appendString() {
        assertThat(appended(ValDuration.create(Duration.ofNanos(1_500_000L)))).isEqualTo("1500us");
        assertThat(appended(ValDuration.create(Duration.ofNanos(-1L)))).isEqualTo("-1ns");
        assertThat(appended(ValDuration.create(Duration.ofMinutes(90)))).isEqualTo("90m");
    }

    @Test
    void upToTheDifferenceOfAnyTwoDatetimes() {
        assertThat(ValDuration.create(TextReader.MAX_DURATION).toDuration()).isEqualTo(TextReader.MAX_DURATION);
        assertThat(ValDuration.create(TextReader.MAX_DURATION.negated()).toDuration())
                .isEqualTo(TextReader.MAX_DURATION.negated());
        assertThatThrownBy(() -> ValDuration.create(TextReader.MAX_DURATION.plusNanos(1L)))
                .isInstanceOf(ArithmeticException.class)
                .hasMessage("The duration 3652059d is longer than any two datetimes are apart");
        assertThatThrownBy(() -> ValDuration.create(Long.MAX_VALUE))
                .isInstanceOf(ArithmeticException.class);
    }

    // A value of milliseconds has the JSON it always had, and one with nanoseconds adds them.
    @Test
    void json() {
        final ValDuration millis = ValDuration.create(1_500L);
        final String millisJson = JsonUtil.writeValueAsString(millis);
        assertThat(millisJson).doesNotContain("nanoOfMilli").containsPattern("\"milliseconds\"\\s*:\\s*1500");
        assertThat(JsonUtil.readValue(millisJson, Val.class)).isEqualTo(millis);

        final ValDuration nanos = ValDuration.create(Duration.ofNanos(-1L));
        final String nanosJson = JsonUtil.writeValueAsString(nanos);
        assertThat(nanosJson).containsPattern("\"nanoOfMilli\"\\s*:\\s*999999");
        assertThat(JsonUtil.readValue(nanosJson, Val.class)).isEqualTo(nanos);
    }

    private static String appended(final Val val) {
        final StringBuilder sb = new StringBuilder();
        val.appendString(sb);
        return sb.toString();
    }

    @Test
    void testHasNumericValue() {
        Assertions.assertThat(ValDuration.create(1000L).hasNumericValue())
                .isTrue();
    }

    @Test
    void testHasFractionalPart() {
        Assertions.assertThat(ValDuration.create(1000L).hasFractionalPart())
                .isFalse();
    }

    @TestFactory
    Stream<DynamicTest> testInteger() {
        return TestUtil.buildDynamicTestStream()
                .withInputType(ValDuration.class)
                .withOutputType(Integer.class)
                .withSingleArgTestFunction(ValDuration::toInteger)
                .withSimpleEqualityAssertion()
                .addCase(ValDuration.create(0L), 0)
                .addCase(ValDuration.create(1L), 1)
                .addCase(ValDuration.create(Integer.MAX_VALUE), Integer.MAX_VALUE)
                .build();
    }

    @TestFactory
    Stream<DynamicTest> testLong() {
        return TestUtil.buildDynamicTestStream()
                .withInputType(ValDuration.class)
                .withOutputType(Long.class)
                .withSingleArgTestFunction(ValDuration::toLong)
                .withSimpleEqualityAssertion()
                .addCase(ValDuration.create(0L), 0L)
                .addCase(ValDuration.create(1L), 1L)
                .addCase(ValDuration.create(MAX_MS), MAX_MS)
                .build();
    }

    @TestFactory
    Stream<DynamicTest> testFloat() {
        return TestUtil.buildDynamicTestStream()
                .withInputType(ValDuration.class)
                .withOutputType(Float.class)
                .withSingleArgTestFunction(ValDuration::toFloat)
                .withSimpleEqualityAssertion()
                .addCase(ValDuration.create(0L), 0f)
                .addCase(ValDuration.create(1L), 1f)
                .addCase(ValDuration.create(MAX_MS), (float) MAX_MS)
                .build();
    }

    @TestFactory
    Stream<DynamicTest> testBoolean() {
        return TestUtil.buildDynamicTestStream()
                .withInputType(ValDuration.class)
                .withOutputType(Boolean.class)
                .withSingleArgTestFunction(ValDuration::toBoolean)
                .withSimpleEqualityAssertion()
                .addCase(ValDuration.create(0L), false)
                .addCase(ValDuration.create(1L), true)
                .addCase(ValDuration.create(MAX_MS), true)
                .build();
    }

    @TestFactory
    Stream<DynamicTest> testString() {
        return TestUtil.buildDynamicTestStream()
                .withInputType(ValDuration.class)
                .withOutputType(String.class)
                .withSingleArgTestFunction(ValDuration::toString)
                .withSimpleEqualityAssertion()
                .addCase(ValDuration.create(0L), "0ms")
                .addCase(ValDuration.create(1L), "1ms")
                .addCase(ValDuration.create(1_000L), "1s")
                .addCase(ValDuration.create(60_000L), "1m")
                .addCase(ValDuration.create(Duration.ofDays(1)), "1d")
                .addCase(ValDuration.create(61_000L), "1m1s")
                .addCase(ValDuration.create(Duration.ofMinutes(329)), "5h29m")
                .addCase(ValDuration.create(Duration.ofHours(-12)), "-12h")
                .addCase(ValDuration.create(90_061_001L), "1d1h1m1s1ms")
                .addCase(ValDuration.create(-MAX_MS), "-3652058d23h59m59s999ms")
                .addCase(ValDuration.create(TextReader.MAX_DURATION), "3652058d23h59m59s999ms999us999ns")
                .addCase(ValDuration.create(Duration.ofNanos(1_500_000L)), "1ms500us")
                .addCase(ValDuration.create(Duration.ofNanos(-1L)), "-1ns")
                .build();
    }
}
