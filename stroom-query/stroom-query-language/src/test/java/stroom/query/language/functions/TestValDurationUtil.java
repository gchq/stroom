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

import stroom.test.common.TestCase;
import stroom.test.common.TestOutcome;
import stroom.test.common.TestUtil;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestValDurationUtil {

    public static final String ERR_TEXT = ValDurationUtil.PARSE_ERROR_MESSAGE;
    private static final String NOT_A_DURATION = "is not a duration, which is written as 1h30m or PT1H30M";
    private static final Val TEXT_ERROR = ValErr.create("Text is not a duration. Cast it, as in toDuration(x)");
    private static final Val LONG_ERROR = ValErr.create(
            "A long is not a duration. Make a number a duration with its unit, as in x * 1ms");
    private static final Val DOUBLE_ERROR = ValErr.create(
            "A double is not a duration. Make a number a duration with its unit, as in x * 1ms");

    // Only a duration is formatted: text is cast with toDuration(), and a number is given its unit.
    @TestFactory
    Stream<DynamicTest> formatDuration_val() {
        return TestUtil.buildDynamicTestStream()
                .withInputAndOutputType(Val.class)
                .withSingleArgTestFunction(ValDurationUtil::formatDuration)
                .withAssertions(TestValDurationUtil::getTestAssertions)
                .withNameFunction(TestValDurationUtil::getTestName)
                .addCase(Val.create(null), ValNull.INSTANCE)
                .addCase(Val.create(Duration.ofSeconds(1)), Val.create("1s"))
                .addCase(Val.create(Duration.ofMinutes(1)), Val.create("1m"))
                .addCase(Val.create(Duration.ofDays(1)), Val.create("1d"))
                .addCase(Val.create(""), TEXT_ERROR)
                .addCase(Val.create("10d"), TEXT_ERROR)
                .addCase(Val.create(1000L), LONG_ERROR)
                .addCase(Val.create(1000D), DOUBLE_ERROR)
                .build();
    }

    @TestFactory
    Stream<DynamicTest> formatISODuration_val() {
        return TestUtil.buildDynamicTestStream()
                .withInputAndOutputType(Val.class)
                .withSingleArgTestFunction(ValDurationUtil::formatISODuration)
                .withAssertions(TestValDurationUtil::getTestAssertions)
                .withNameFunction(TestValDurationUtil::getTestName)
                .addCase(Val.create(null), ValNull.INSTANCE)
                .addCase(Val.create(Duration.ofSeconds(1)), Val.create("PT1S"))
                .addCase(Val.create(Duration.ofDays(2)), Val.create("PT48H"))
                .addCase(Val.create(Duration.ofDays(10)), Val.create("PT240H")) // Durarion.toString doesn't use 'D'
                .addCase(Val.create("P1D"), TEXT_ERROR)
                .addCase(Val.create(1000L), LONG_ERROR)
                .build();
    }

    @TestFactory
    Stream<DynamicTest> parseDuration_val() {
        return TestUtil.buildDynamicTestStream()
                .withInputAndOutputType(Val.class)
                .withSingleArgTestFunction(ValDurationUtil::toDuration)
                .withAssertions(TestValDurationUtil::getTestAssertions)
                .withNameFunction(TestValDurationUtil::getTestName)
                .addCase(Val.create(null), ValNull.INSTANCE)
                .addCase(Val.create(""), ValNull.INSTANCE)
                .addCase(Val.create(1000), Val.create(Duration.ofSeconds(1)))
                .addCase(Val.create(1000L), Val.create(Duration.ofSeconds(1)))
                .addCase(Val.create(1000F), Val.create(Duration.ofSeconds(1)))
                .addCase(Val.create(1000D), Val.create(Duration.ofSeconds(1)))
                .addCase(Val.create(60_000L), Val.create(Duration.ofMinutes(1)))
                .addCase(Val.create(Duration.ofDays(1)), Val.create(Duration.ofDays(1)))
                .addCase(Val.create("10d"), Val.create(Duration.ofDays(10)))
                .addCase(Val.create("PT24H"), Val.create(Duration.ofDays(1)))
                // Text of a number has no unit, and text with a date part is a period.
                .addCase(Val.create("1000"), ValErr.create("is a number with no unit"))
                .addCase(Val.create("P1D"), ValErr.create("so is a period and not a duration"))
                .addCase(Val.create("foo"), ValErr.create(NOT_A_DURATION))
                .addCase(Val.create("P1D foo"), ValErr.create(NOT_A_DURATION))
                .build();
    }

    @TestFactory
    Stream<DynamicTest> parseISODuration_val() {
        return TestUtil.buildDynamicTestStream()
                .withInputAndOutputType(Val.class)
                .withSingleArgTestFunction(ValDurationUtil::parseISODuration)
                .withAssertions(TestValDurationUtil::getTestAssertions)
                .withNameFunction(TestValDurationUtil::getTestName)
                .addCase(Val.create(null), ValNull.INSTANCE)
                .addCase(Val.create(""), ValNull.INSTANCE)
                .addCase(Val.create(1000), Val.create(Duration.ofSeconds(1)))
                .addCase(Val.create(1000L), Val.create(Duration.ofSeconds(1)))
                .addCase(Val.create(1000F), Val.create(Duration.ofSeconds(1)))
                .addCase(Val.create(1000D), Val.create(Duration.ofSeconds(1)))
                .addCase(Val.create(60_000L), Val.create(Duration.ofMinutes(1)))
                .addCase(Val.create(Duration.ofDays(1)), Val.create(Duration.ofDays(1)))
                .addCase(Val.create(" PT1H "), Val.create(Duration.ofHours(1)))
                .addCase(Val.create("10d"), ValErr.create(ERR_TEXT))
                .addCase(Val.create("P1D"), Val.create(Duration.ofDays(1)))
                .addCase(Val.create("foo"), ValErr.create(ERR_TEXT))
                .addCase(Val.create("P1D foo"), ValErr.create(ERR_TEXT))
                .build();
    }

    @TestFactory
    Stream<DynamicTest> parseToMilliseconds() {
        return TestUtil.buildDynamicTestStream()
                .withInputType(String.class)
                .withOutputType(Long.class)
                .withSingleArgTestFunction(ValDurationUtil::parseToMilliseconds)
                .withSimpleEqualityAssertion()
                .withNameFunction(TestValDurationUtil::getTestName)
                .addCase("0", Duration.ZERO.toMillis())
                .addCase("2000", Duration.ofSeconds(2).toMillis())
                .addCase("P1D", Duration.ofDays(1).toMillis())
                .addCase("10d", Duration.ofDays(10).toMillis())
                .addThrowsCase(null, DateTimeParseException.class)
                .addThrowsCase("", DateTimeParseException.class)
                .addThrowsCase("foo", DateTimeParseException.class)
                .addThrowsCase("P1D foo", DateTimeParseException.class)
                .build();
    }

    @TestFactory
    Stream<DynamicTest> parseMilliseconds() {
        return TestUtil.buildDynamicTestStream()
                .withInputType(String.class)
                .withOutputType(Long.class)
                .withSingleArgTestFunction(ValDurationUtil::parseMilliseconds)
                .withSimpleEqualityAssertion()
                .withNameFunction(TestValDurationUtil::getTestName)
                .addCase("1h30m", 5_400_000L)
                .addCase("-2h", -7_200_000L)
                .addCase("+2h", 7_200_000L)
                // Every unit.
                .addCase("1w2d", 777_600_000L)
                .addCase("1d2h3m4s5ms", 93_784_005L)
                .addCase("1500us", 1L)
                .addCase("2000000ns", 2L)
                .addCase("1ns", 0L)
                // The time form of ISO 8601.
                .addCase(" PT1H ", 3_600_000L)
                .addCase("-PT1H", -3_600_000L)
                .addCase("PT1.5S", 1_500L)
                // Quoted text.
                .addCase("\"PT1H\"", 3_600_000L)
                .addCase(" '1h' ", 3_600_000L)
                .addThrowsCase("''", DateTimeParseException.class)
                .addThrowsCase("''1h''", DateTimeParseException.class)
                // A number has no unit.
                .addThrowsCase("2000", DateTimeParseException.class)
                .addThrowsCase("315537897599999", DateTimeParseException.class)
                .addThrowsCase("1.9", DateTimeParseException.class)
                .addThrowsCase("+5", DateTimeParseException.class)
                .addThrowsCase("-5", DateTimeParseException.class)
                .addThrowsCase("1E3", DateTimeParseException.class)
                .addThrowsCase("' 5 '", DateTimeParseException.class)
                // The number of each unit is whole.
                .addThrowsCase("0.7d", DateTimeParseException.class)
                .addThrowsCase("0.29h", DateTimeParseException.class)
                .addThrowsCase(" 4.35s ", DateTimeParseException.class)
                .addThrowsCase("-1.5h", DateTimeParseException.class)
                .addThrowsCase("1.s", DateTimeParseException.class)
                .addThrowsCase(".5s", DateTimeParseException.class)
                .addThrowsCase("1.5w", DateTimeParseException.class)
                .addThrowsCase("1.5h30m", DateTimeParseException.class)
                .addThrowsCase("'0.7d'", DateTimeParseException.class)
                // There are no spaces inside it.
                .addThrowsCase("1.4 d", DateTimeParseException.class)
                .addThrowsCase("- 0.7 d", DateTimeParseException.class)
                .addThrowsCase("- 1d 2h", DateTimeParseException.class)
                .addThrowsCase(" 1 h  30 m ", DateTimeParseException.class)
                .addThrowsCase("999us 999999ns", DateTimeParseException.class)
                // The largest unit is first, and each is there once.
                .addThrowsCase("30m1h", DateTimeParseException.class)
                .addThrowsCase("1h1h", DateTimeParseException.class)
                // ISO 8601 is in upper case, and a date part makes it a period.
                .addThrowsCase("+pt1h", DateTimeParseException.class)
                .addThrowsCase("P1D", DateTimeParseException.class)
                .addThrowsCase("P2DT3H", DateTimeParseException.class)
                .addThrowsCase("P1M", DateTimeParseException.class)
                .addThrowsCase("P1W", DateTimeParseException.class)
                // Units must be as they are in an expression.
                .addThrowsCase("1H", DateTimeParseException.class)
                .addThrowsCase("1MS", DateTimeParseException.class)
                .addThrowsCase("1M", DateTimeParseException.class)
                .addThrowsCase("1h 1M", DateTimeParseException.class)
                .addThrowsCase("1 5m", DateTimeParseException.class)
                .addThrowsCase("1h30", DateTimeParseException.class)
                .addThrowsCase("1h-30m", DateTimeParseException.class)
                .addThrowsCase("1.h.", DateTimeParseException.class)
                .addThrowsCase("١h", DateTimeParseException.class)
                .addThrowsCase("PT9999999999999H", DateTimeParseException.class)
                .addThrowsCase("99999999999999h", DateTimeParseException.class)
                .addThrowsCase("-5M", DateTimeParseException.class)
                .addThrowsCase("-1.5H", DateTimeParseException.class)
                .addThrowsCase("--1.5h", DateTimeParseException.class)
                .addThrowsCase("99999999999999999999", DateTimeParseException.class)
                .addThrowsCase("1.2.3s", DateTimeParseException.class)
                .addThrowsCase("soon", DateTimeParseException.class)
                .build();
    }

    // Each text that is not a duration says why, and what to write.
    @ParameterizedTest
    @CsvSource(quoteCharacter = '"', delimiter = '|', value = {
            "P1M|so is a period and not a duration",
            "P1Y|is read by parsePeriod()",
            "P1D|A duration of 24 hours is PT24H or 1d",
            "P1M2DT3H|so is a period and not a duration",
            "1.5h|has a fraction. The number of each unit is whole, as in 1h30m",
            "-1M|has a unit in upper case",
            "1H|has a unit in upper case. The units of a duration are in lower case: w, d, h, m, s, ms, us and ns",
            "1e300|is a number with no unit, so is not a duration",
            "1000|Write its unit, as in 1000ms",
            "1d 2h|has a space in it. A duration is written with none, as in 1h30m",
            "PT99999999999999999H|is out of range",
            "-p1y2m3w4d|is ISO 8601 in lower case, which is not read. Write it in upper case, as -P1Y2M3W4D",
            "P1MX|is not a duration, which is written as 1h30m or PT1H30M",
            "Pending|is not a duration, which is written as 1h30m or PT1H30M",
            "soon|is not a duration, which is written as 1h30m or PT1H30M"})
    void textThatIsNotADuration(final String text, final String message) {
        final Val val = ValDurationUtil.toDuration(ValString.create(text));
        assertThat(val).isInstanceOf(ValErr.class);
        assertThat(((ValErr) val).getMessage())
                .contains(message)
                .endsWith(" Text: '" + text + "'.");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "PT9999999999999999H", "PT99999999999999999H", "PT99999999999999999999999H", "-PT9999999999999999H"})
    void parseISODurationThatIsTooLong(final String text) {
        assertThat(ValDurationUtil.parseISODuration(ValString.create(text)))
                .isEqualTo(ValErr.create("The duration is too long. Text: '" + text + "'."));
    }

    @Test
    void parseISODurationOfMonths() {
        assertThat(ValDurationUtil.parseISODuration(ValString.create("P1M")))
                .isEqualTo(ValErr.create("Text cannot be parsed to a Duration. Text: 'P1M'."));
    }

    @Test
    void parseMillisecondsOfMonths() {
        // It is for whatever asked to say what to do about it.
        assertThatThrownBy(() -> ValDurationUtil.parseMilliseconds("P1M"))
                .isInstanceOf(DateTimeParseException.class);
    }

    @Test
    void toMillis() {
        assertThat(ValDurationUtil.toMillis(ValDuration.create(5))).isEqualTo(5);
        assertThat(ValDurationUtil.toMillis(ValDouble.create(5.9))).isEqualTo(5);
        // A period has no fixed length, and a duration can be more milliseconds than 64 bits hold.
        assertThat(ValDurationUtil.toMillis(ValPeriod.create(0, 0, 1))).isNull();
        assertThat(ValDurationUtil.toMillis(ValDuration.create(Duration.ofSeconds(Long.MAX_VALUE)))).isNull();
        assertThat(ValDurationUtil.toMillis(ValDuration.create(Duration.ofNanos(1_999_999)))).isEqualTo(1);
        assertThat(ValDurationUtil.toMillis(ValString.create(" 1h30m "))).isEqualTo(5_400_000);
        assertThat(ValDurationUtil.toMillis(ValString.create("-PT1H"))).isEqualTo(-3_600_000);
        for (final Val val : List.of(ValString.create("N/A"), ValString.create("Pending"), ValString.create("1M"),
                ValString.create("1h 30m"), ValString.create("1.5h"), ValString.create("5"),
                ValString.create("1H"), ValString.create("P1M"), ValString.create("1e300"), ValString.create(" "),
                ValDateTime.create(5), ValBoolean.TRUE, ValNull.INSTANCE, ValErr.create("bad"))) {
            assertThat(ValDurationUtil.toMillis(val)).as(val.toString()).isNull();
        }
    }

    @Test
    void valuesThatAreNotDurations() {
        for (final Val val : List.of(
                ValBoolean.TRUE,
                ValDateTime.create(0),
                ValPeriod.create(0, 1, 0),
                ValDouble.create(Double.NaN),
                ValDouble.create(1e300),
                ValFloat.create(Float.NEGATIVE_INFINITY))) {
            assertThat(ValDurationUtil.toDuration(val)).as(val.toString()).isInstanceOf(ValErr.class);
            assertThat(ValDurationUtil.parseISODuration(val)).as(val.toString()).isInstanceOf(ValErr.class);
            assertThat(ValDurationUtil.formatDuration(val)).as(val.toString()).isInstanceOf(ValErr.class);
            assertThat(ValDurationUtil.formatISODuration(val)).as(val.toString()).isInstanceOf(ValErr.class);
        }
        for (final Val val : List.of(ValNull.INSTANCE, ValErr.create("bad"))) {
            assertThat(ValDurationUtil.toDuration(val)).isEqualTo(val);
            assertThat(ValDurationUtil.parseISODuration(val)).isEqualTo(val);
            assertThat(ValDurationUtil.formatDuration(val)).isEqualTo(val);
            assertThat(ValDurationUtil.formatISODuration(val)).isEqualTo(val);
        }
    }

    // A period is never made a duration, of however many days.
    @Test
    void numberThatIsTooLarge() {
        assertThat(ValDurationUtil.toDuration(ValPeriod.create(0, 0, Integer.MAX_VALUE))).isInstanceOf(ValErr.class);
        assertThat(ValDurationUtil.toDuration(ValPeriod.create(0, 0, 1)))
                .isEqualTo(ValErr.create(Casts.PERIOD_IS_NO_DURATION));
    }

    // A month is of a period, however it is written.
    @Test
    void monthsAreNotADuration() {
        assertThatThrownBy(() -> ValDurationUtil.parseMilliseconds("1mon"))
                .isInstanceOf(DateTimeParseException.class);
    }

    @ParameterizedTest
    @CsvSource({
            "0,0ms",
            "-1,-1ms",
            "-1500,-1.5s",
            "-7200000,-2h",
            "-90061000,-1d",
            "315537897599999,3652059d",
            "-315537897599999,-3652059d"})
    void formatDurationOfNegatives(final long millis, final String expected) {
        assertThat(ValDurationUtil.formatDuration(ValDuration.create(millis))).isEqualTo(ValString.create(expected));
    }

    private static void getTestAssertions(final TestOutcome<?, ?> testOutcome) {
        if (testOutcome.getExpectedOutput() instanceof final ValErr valErrExpected) {
            assertThat(testOutcome.getActualOutput())
                    .isInstanceOf(ValErr.class);
            assertThat(((ValErr) testOutcome.getActualOutput()).getMessage())
                    .containsIgnoringCase(valErrExpected.getMessage());
        } else {
            assertThat(testOutcome.getActualOutput())
                    .isEqualTo(testOutcome.getExpectedOutput());
        }
    }

    private static String getTestName(final TestCase<?, ?> testCase) {
        final Object input = testCase.getInput();
        if (input == null) {
            return "null";
        } else {
            return input.getClass().getSimpleName() + "(" + input + ")";
        }
    }
}
