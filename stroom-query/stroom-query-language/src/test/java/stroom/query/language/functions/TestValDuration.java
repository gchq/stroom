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

    // The difference of the first and last datetimes, in milliseconds, which was once the longest duration.
    private static final long MAX_MS = 315_537_897_599_999L;

    // Any part of a millisecond is cut off towards zero.
    @Test
    void nanoseconds() {
        final ValDuration minusOne = ValDuration.create(Duration.ofNanos(-1L));
        assertThat(minusOne.toWholeMillis()).isZero();
        assertThat(minusOne.isWholeMillis()).isFalse();
        assertThat(ValDuration.create(-1L).isWholeMillis()).isTrue();
        assertThat(minusOne.toDuration()).isEqualTo(Duration.ofNanos(-1L));
        assertThat(ValDuration.create(Duration.ofNanos(1_500_001L)).toWholeMillis()).isEqualTo(1L);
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
        assertThat(appended(ValDuration.create(Duration.ofNanos(1_500_000L)))).isEqualTo("1ms500us");
        assertThat(appended(ValDuration.create(Duration.ofNanos(-1L)))).isEqualTo("-1ns");
        assertThat(appended(ValDuration.create(Duration.ofMinutes(90)))).isEqualTo("1h30m");
    }

    // Whole seconds in 64 bits and the nanoseconds of a second, either way, which is about 292 billion years.
    @Test
    void upToAbout292BillionYears() {
        assertThat(TextReader.MAX_DURATION).isEqualTo(Duration.ofSeconds(Long.MAX_VALUE, 999_999_999L));
        assertThat(TextReader.MAX_DURATION.toDays() / 365.2425 / 1e9).isBetween(292.0, 293.0);
        assertThat(ValDuration.create(TextReader.MAX_DURATION).toDuration()).isEqualTo(TextReader.MAX_DURATION);
        assertThat(ValDuration.create(TextReader.MAX_DURATION.negated()).toDuration())
                .isEqualTo(TextReader.MAX_DURATION.negated());
        // Every number of milliseconds is a duration.
        assertThat(ValDuration.create(Long.MAX_VALUE).toWholeMillis()).isEqualTo(Long.MAX_VALUE);
        assertThat(ValDuration.create(Long.MIN_VALUE).toWholeMillis()).isEqualTo(Long.MIN_VALUE);
        // The one duration of java.time that can't be negated is out of range.
        assertThatThrownBy(() -> ValDuration.create(Duration.ofSeconds(Long.MIN_VALUE)))
                .isInstanceOf(ArithmeticException.class)
                .hasMessage("The duration is out of range, as a duration is at most about 292 billion years "
                            + "either way");
    }

    // Milliseconds that don't fit 64 bits are not given, and never wrap.
    @Test
    void wholeMillisOfALongDuration() {
        final ValDuration longest = ValDuration.create(TextReader.MAX_DURATION);
        assertThat(longest.isWholeMillis()).isFalse();
        assertThat(longest.toWholeMillis()).isNull();
        assertThat(longest.unwrap()).isNull();
        assertThat(Millis.cutOff(longest)).isNull();
        assertThat(Millis.cutOffAsDouble(longest)).isNull();
        // A millisecond past 64 bits, either way, and the part of one that is cut off at the edge.
        final Duration max = Duration.ofMillis(Long.MAX_VALUE);
        final Duration min = Duration.ofMillis(Long.MIN_VALUE);
        assertThat(ValDuration.create(max.plusMillis(1)).toWholeMillis()).isNull();
        assertThat(ValDuration.create(min.minusMillis(1)).toWholeMillis()).isNull();
        assertThat(ValDuration.create(max.plusNanos(999_999)).toWholeMillis()).isEqualTo(Long.MAX_VALUE);
        assertThat(ValDuration.create(min.minusNanos(999_999)).toWholeMillis()).isEqualTo(Long.MIN_VALUE);
        assertThat(ValDuration.create(max.plusNanos(999_999)).isWholeMillis()).isFalse();
    }

    // A duration of whole milliseconds that fit 64 bits has the JSON it always had. Any other has its seconds and
    // the nanoseconds after them.
    @Test
    void json() {
        final ValDuration millis = ValDuration.create(1_500L);
        final String millisJson = JsonUtil.writeValueAsString(millis);
        assertThat(millisJson).doesNotContain("nanos").doesNotContain("\"seconds\"")
                .doesNotContain("wholeMillis")
                .containsPattern("\"milliseconds\"\\s*:\\s*1500");
        assertThat(JsonUtil.readValue(millisJson, Val.class)).isEqualTo(millis);

        for (final ValDuration other : List.of(
                ValDuration.create(Duration.ofNanos(-1L)),
                ValDuration.create(TextReader.MAX_DURATION),
                ValDuration.create(TextReader.MAX_DURATION.negated()),
                ValDuration.create(Duration.ofMillis(Long.MAX_VALUE).plusMillis(1)))) {
            final String json = JsonUtil.writeValueAsString(other);
            assertThat(json).doesNotContain("milliseconds").contains("\"seconds\"").contains("\"nanos\"");
            assertThat(JsonUtil.readValue(json, Val.class)).isEqualTo(other);
        }
        assertThat(JsonUtil.writeValueAsString(ValDuration.create(Duration.ofNanos(-1L))))
                .containsPattern("\"seconds\"\\s*:\\s*-1").containsPattern("\"nanos\"\\s*:\\s*999999999");
    }

    // JSON of the milliseconds alone, as it always was, is read.
    @Test
    void jsonOfMillisecondsIsRead() {
        final String type = JsonUtil.writeValueAsString(ValDuration.create(1L)).contains("\"type\"")
                ? "\"type\":\"duration\","
                : "";
        assertThat(JsonUtil.readValue("{" + type + "\"milliseconds\":5}", Val.class))
                .isEqualTo(ValDuration.create(5L));
    }

    private static String appended(final Val val) {
        final StringBuilder sb = new StringBuilder();
        val.appendString(sb);
        return sb.toString();
    }

    // Not a number, so it has no numeric value. A store of milliseconds asks for them by name.
    @Test
    void isNotANumber() {
        final ValDuration duration = ValDuration.create(Duration.ofNanos(-1_500_000L));
        assertThat(duration.type().isNumber()).isFalse();
        assertThat(duration.hasNumericValue()).isFalse();
        assertThat(duration.hasFractionalPart()).isFalse();
        assertThat(duration.toLong()).isNull();
        assertThat(duration.toInteger()).isNull();
        assertThat(duration.toDouble()).isNull();
        assertThat(duration.toFloat()).isNull();
        assertThat(duration.toBoolean()).isNull();
        assertThat(duration.toNumber()).isNull();
        // Any part of a millisecond is cut off towards zero.
        assertThat(duration.toWholeMillis()).isEqualTo(-1L);
        assertThat(Millis.cutOff(duration)).isEqualTo(-1L);
        assertThat(ValDuration.create(MAX_MS).toWholeMillis()).isEqualTo(MAX_MS);
    }

    @TestFactory
    Stream<DynamicTest> testString() {
        return TestUtil.buildDynamicTestStream()
                .withInputType(ValDuration.class)
                .withOutputType(String.class)
                .withSingleArgTestFunction(ValDuration::toString)
                .withSimpleEqualityAssertion()
                .addCase(ValDuration.create(0L), "0s")
                .addCase(ValDuration.create(1L), "1ms")
                .addCase(ValDuration.create(1_000L), "1s")
                .addCase(ValDuration.create(60_000L), "1m")
                .addCase(ValDuration.create(Duration.ofDays(1)), "1d")
                .addCase(ValDuration.create(61_000L), "1m1s")
                .addCase(ValDuration.create(Duration.ofMinutes(329)), "5h29m")
                .addCase(ValDuration.create(Duration.ofHours(-12)), "-12h")
                .addCase(ValDuration.create(90_061_001L), "1d1h1m1s1ms")
                .addCase(ValDuration.create(-MAX_MS), "-3652058d23h59m59s999ms")
                .addCase(ValDuration.create(Duration.ofDays(3_652_058L).plusNanos(1L)), "3652058d1ns")
                .addCase(ValDuration.create(TextReader.MAX_DURATION),
                        "106751991167300d15h30m7s999ms999us999ns")
                .addCase(ValDuration.create(Duration.ofNanos(1_500_000L)), "1ms500us")
                .addCase(ValDuration.create(Duration.ofNanos(-1L)), "-1ns")
                .build();
    }
}
