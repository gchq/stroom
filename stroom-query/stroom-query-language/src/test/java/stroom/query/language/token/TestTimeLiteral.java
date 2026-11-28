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

package stroom.query.language.token;

import stroom.query.language.types.TextReader;
import stroom.util.shared.time.SimpleDuration;
import stroom.util.shared.time.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Period;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestTimeLiteral {

    @ParameterizedTest
    @CsvSource({
            "1ns,NANOSECONDS",
            "1ms,MILLISECONDS",
            "1s,SECONDS",
            "1m,MINUTES",
            "1h,HOURS",
            "1d,DAYS",
            "1w,WEEKS",
            "1M,MONTHS",
            "1y,YEARS"})
    void testParse(final String text, final TimeUnit timeUnit) {
        assertThat(TimeLiteral.parse(text)).isEqualTo(new SimpleDuration(1L, timeUnit));
        assertThat(text).matches(TimeLiteral.REGEX);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1H", "1D", "1W", "1Y", "1MS", "1mo", "1x"})
    void testUnknownUnit(final String text) {
        assertThatThrownBy(() -> TimeLiteral.parse(text))
                .isInstanceOf(DateTimeException.class)
                .hasMessageContaining("Unknown unit '" + text.substring(1) + "' in '" + text + "'");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "1", "d", "-1d", "1.h", ".5h", "1 d", "1d 2h", "1d2", "P1D"})
    void testNotALiteral(final String text) {
        assertThatThrownBy(() -> TimeLiteral.parse(text))
                .isInstanceOf(DateTimeException.class)
                .hasMessageContaining("is not a number and a unit");
    }

    // A microsecond is held in nanoseconds, and a month can be written as in Splunk.
    @ParameterizedTest
    @CsvSource({
            "1us,1000,NANOSECONDS",
            "250us,250000,NANOSECONDS",
            "3mon,3,MONTHS",
            "1.5h,90,MINUTES",
            "0.5s,500,MILLISECONDS",
            "1.25m,75,SECONDS",
            "1.5us,1500,NANOSECONDS",
            "2.000h,2,HOURS",
            "0.001ms,1000,NANOSECONDS"})
    void testNewForms(final String text, final long time, final TimeUnit timeUnit) {
        assertThat(TimeLiteral.parse(text)).isEqualTo(new SimpleDuration(time, timeUnit));
        assertThat(text).matches(TimeLiteral.REGEX);
    }

    @ParameterizedTest
    @CsvSource(quoteCharacter = '"', value = {
            "1.5d,can't have a fraction",
            "1.5w,can't have a fraction",
            "1.5M,can't have a fraction",
            "1.5mon,can't have a fraction",
            "1.5y,can't have a fraction",
            "1.5ns,has a fraction of a nanosecond",
            "0.0001us,has a fraction of a nanosecond"})
    void testBadFraction(final String text, final String message) {
        assertThatThrownBy(() -> TimeLiteral.parse(text))
                .isInstanceOf(DateTimeException.class)
                .hasMessageContaining("'" + text + "' in '" + text + "' " + message);
    }

    // As it is written, and not as it is held.
    @ParameterizedTest
    @CsvSource(quoteCharacter = '"', value = {
            "1.5ms,'1.5ms' is not a period",
            "250us,'250us' is not a period",
            "5ns,'5ns' is not a period",
            "1500.5us,'1.5005ms' is not a period"})
    void testMessagesShowTheLiteralAsWritten(final String text, final String message) {
        assertThatThrownBy(() -> TimeLiteral.toPeriod(TimeLiteral.parse(text)))
                .isInstanceOf(DateTimeException.class)
                .hasMessageStartingWith(message);
    }

    @Test
    void testCompoundWithNewForms() {
        assertThat(TimeLiteral.parseCompound("1mon2d"))
                .containsExactly(new SimpleDuration(1L, TimeUnit.MONTHS), new SimpleDuration(2L, TimeUnit.DAYS));
        assertThat(TimeLiteral.parseCompoundDuration("1.5h 30s")).isEqualTo(Duration.ofMillis(5_430_000L));
        assertThat("1h30.5s").matches(TimeLiteral.COMPOUND_REGEX);
    }

    @Test
    void testTooLarge() {
        assertThatThrownBy(() -> TimeLiteral.parse("99999999999999999999s"))
                .isInstanceOf(DateTimeException.class)
                .hasMessageContaining("too large");
    }

    @Test
    void testCompound() {
        assertThat(TimeLiteral.parseCompound("1d2h3ms")).containsExactly(
                new SimpleDuration(1L, TimeUnit.DAYS),
                new SimpleDuration(2L, TimeUnit.HOURS),
                new SimpleDuration(3L, TimeUnit.MILLISECONDS));
        assertThatThrownBy(() -> TimeLiteral.parse("1d2h"))
                .isInstanceOf(DateTimeException.class)
                .hasMessageContaining("is not one number and one unit");
    }

    @ParameterizedTest
    @CsvSource({
            "1ns,PT0.000000001S",
            "250us,PT0.00025S",
            "1.5ms,PT0.0015S",
            "2000000ns,PT0.002S",
            "5ms,PT0.005S",
            "1s,PT1S",
            "1m,PT1M",
            "1h,PT1H",
            "1d,PT24H",
            "1w,PT168H"})
    void testToExactDuration(final String text, final String expected) {
        assertThat(TimeLiteral.toExactDuration(TimeLiteral.parse(text))).isEqualTo(Duration.parse(expected));
    }

    @ParameterizedTest
    @CsvSource({
            "1d,P1D,1d",
            "2w,P14D,14d",
            "18M,P18M,18M",
            "1y,P1Y,1y",
            "0d,P0D,0d",
            "0M,P0D,0d"})
    void testToPeriod(final String text, final String expected, final String expectedLiteral) {
        assertThat(TimeLiteral.isPeriod(TimeLiteral.parse(text))).isTrue();
        final Period period = TimeLiteral.toPeriod(TimeLiteral.parse(text));
        assertThat(period).isEqualTo(Period.parse(expected));
        assertThat(TimeLiteral.formatPeriod(period)).isEqualTo(expectedLiteral);
    }

    @Test
    void testFormatMixedPeriod() {
        assertThat(TimeLiteral.formatPeriod(Period.of(1, 2, 0))).isNull();
        assertThat(TimeLiteral.formatPeriod(Period.of(0, 2, 3))).isNull();
        assertThat(TimeLiteral.formatPeriod(Period.of(1, 0, 3))).isNull();
        assertThat(TimeLiteral.formatPeriod(Period.ofMonths(-3))).isEqualTo("-3M");
    }

    @ParameterizedTest
    @ValueSource(strings = {"1ns", "1ms", "1s", "1m", "1h"})
    void testNotAPeriod(final String text) {
        assertThat(TimeLiteral.isPeriod(TimeLiteral.parse(text))).isFalse();
        assertThatThrownBy(() -> TimeLiteral.toPeriod(TimeLiteral.parse(text)))
                .isInstanceOf(DateTimeException.class)
                .hasMessageContaining("'" + text + "' is not a period");
    }

    @ParameterizedTest
    @ValueSource(strings = {"2147483648d", "2147483647w", "2147483648M", "2147483648y"})
    void testPeriodTooLong(final String text) {
        assertThatThrownBy(() -> TimeLiteral.toPeriod(TimeLiteral.parse(text)))
                .isInstanceOf(DateTimeException.class)
                .hasMessageContaining("too long");
    }

    @ParameterizedTest
    @CsvSource({
            "PT0S,0ms",
            "PT1M1S,1m1s",
            "PT-12H,-12h",
            "PT-25H-1M-1.001S,-1d1h1m1s1ms",
            "PT168H,7d",
            "PT0.0015S,1ms500us",
            "PT-0.000000001S,-1ns",
            "PT1.001001001S,1s1ms1us1ns",
            "PT87649977H,3652082d9h"})
    void testFormatCompound(final String duration, final String expected) {
        assertThat(TimeLiteral.formatCompound(Duration.parse(duration))).isEqualTo(expected);
        assertThat(TimeLiteral.parseCompoundDuration(expected)).isEqualTo(Duration.parse(duration));
    }

    // A clock has days only if there are any, and a fraction of a second only if there is one, of 3, 6 or 9 digits.
    // The reader reads it back.
    @ParameterizedTest
    @CsvSource({
            "PT0S,00:00:00",
            "PT1M1S,00:01:01",
            "PT26H30M,1.02:30:00",
            "PT23H59M59S,23:59:59",
            "PT-1.5S,-00:00:01.500",
            "PT0.000001S,00:00:00.000001",
            "PT0.000000001S,00:00:00.000000001",
            "PT-25H-0.12345678S,-1.01:00:00.123456780",
            "PT87649401H,3652058.09:00:00"})
    void testFormatClock(final String duration, final String expected) {
        assertThat(TimeLiteral.formatClock(Duration.parse(duration))).isEqualTo(expected);
        assertThat(TextReader.readDuration(expected)).isEqualTo(Duration.parse(duration));
    }

    // The digits of a clock are the same whatever the locale.
    @Test
    void testFormatClockInLocaleWithOtherDigits() {
        final Locale locale = Locale.getDefault(Locale.Category.FORMAT);
        try {
            Locale.setDefault(Locale.Category.FORMAT, Locale.forLanguageTag("ar-EG"));
            assertThat(TimeLiteral.formatClock(Duration.parse("PT26H30M1.5S"))).isEqualTo("1.02:30:01.500");
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, locale);
        }
    }

    @ParameterizedTest
    @CsvSource({
            "1h 30m,PT1H30M",
            "' - 1h  30m ',PT-1H-30M",
            "1w1d,PT192H",
            "1s1s,PT2S",
            "1ms 500us,PT0.0015S"})
    void testParseCompoundDuration(final String text, final String expected) {
        assertThat(TimeLiteral.parseCompoundDuration(text)).isEqualTo(Duration.parse(expected));
    }

    @ParameterizedTest
    @CsvSource({
            "1M2d,months and years vary",
            "9223372036854775807h,too long",
            "1h-2m,is not a number and a unit",
            "1 5m,is not a number and a unit",
            "1m s,is not a number and a unit"})
    void testBadCompoundDuration(final String text, final String message) {
        assertThatThrownBy(() -> TimeLiteral.parseCompoundDuration(text))
                .isInstanceOf(DateTimeException.class)
                .hasMessageContaining(message);
    }

    @ParameterizedTest
    @CsvSource({
            "PT0S,0ms",
            "PT0.005S,5ms",
            "PT1.5S,1500ms",
            "PT61S,61s",
            "PT90M,90m",
            "PT1H,1h",
            "PT36H,36h",
            "PT168H,168h",
            "PT0.0015S,1500us",
            "PT-0.000000001S,-1ns",
            "PT1.000000001S,1000000001ns",
            "PT87649977H,87649977h"})
    void testFormatExact(final String duration, final String expected) {
        assertThat(TimeLiteral.formatExact(Duration.parse(duration))).isEqualTo(expected);
        if (!expected.startsWith("-")) {
            assertThat(TimeLiteral.toExactDuration(TimeLiteral.parse(expected)))
                    .isEqualTo(Duration.parse(duration));
        }
    }

    @ParameterizedTest
    @CsvSource({
            "1M,months and years vary",
            "1y,months and years vary",
            "9223372036854775807h,too long",
            "9223372036854775807w,too long"})
    void testNoExactDuration(final String text, final String message) {
        assertThatThrownBy(() -> TimeLiteral.toExactDuration(TimeLiteral.parse(text)))
                .isInstanceOf(DateTimeException.class)
                .hasMessageContaining(message);
    }
}
