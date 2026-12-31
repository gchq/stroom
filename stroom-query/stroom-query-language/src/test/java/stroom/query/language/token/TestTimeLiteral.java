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
            "1ns,PT0.000000001S",
            "250us,PT0.00025S",
            "5ms,PT0.005S",
            "1s,PT1S",
            "90m,PT90M",
            "1h,PT1H",
            "1d,PT24H",
            "1w,PT168H",
            "1h30m,PT1H30M",
            "1w2d3h4m5s6ms7us8ns,PT219H4M5.006007008S",
            "1_000ms,PT1S",
            "0s,PT0S"})
    void testReadDuration(final String literal, final String expected) {
        assertThat(TimeLiteral.readDuration(literal)).isEqualTo(Duration.parse(expected));
    }

    // The largest unit is first, and each unit is there once.
    @ParameterizedTest
    @ValueSource(strings = {"30m1h", "1h1h", "1s1m", "1ms1s", "1d1w", "1h30m10m"})
    void testReadDurationWithUnitsOutOfOrder(final String literal) {
        assertThatThrownBy(() -> TimeLiteral.readDuration(literal))
                .isInstanceOf(DateTimeException.class)
                .hasMessageContaining(literal);
    }

    @Test
    void testReadDurationTooLong() {
        assertThatThrownBy(() -> TimeLiteral.readDuration("99999999999999999999s"))
                .isInstanceOf(DateTimeException.class);
        assertThatThrownBy(() -> TimeLiteral.readDuration("9223372036854775807w"))
                .isInstanceOf(DateTimeException.class);
    }

    @ParameterizedTest
    @CsvSource({
            "P1D,0,1",
            "P2W,0,14",
            "P3M,3,0",
            "P1Y,12,0",
            "P1Y2M3D,14,3",
            "P1Y2M1W3D,14,10",
            "P1_000D,0,1000",
            "P0D,0,0"})
    void testReadPeriod(final String literal, final int months, final int days) {
        assertThat(TimeLiteral.readPeriod(literal)).isEqualTo(Period.of(0, months, days));
    }

    // The parts are in the order Y, M, W, D, and each is there once.
    @ParameterizedTest
    @ValueSource(strings = {"P1D1M", "P1M1Y", "P1D1D", "P1D1W", "P2147483648D", "P2147483647Y"})
    void testReadPeriodRefused(final String literal) {
        assertThatThrownBy(() -> TimeLiteral.readPeriod(literal))
                .isInstanceOf(DateTimeException.class)
                .hasMessageContaining(literal);
    }

    // Each shape that is refused says what to write.
    @ParameterizedTest
    @CsvSource(quoteCharacter = '"', value = {
            "1H,Write 1h",
            "1D,Write 1d",
            "1MS,Write 1ms",
            "1h30M,Write 1h30m for minutes",
            "1h30M,or 1h + P30M for months",
            "1d1M,or 1d + P1M for months",
            "1d2y,\"Write them apart, as in 1d + P2Y\"",
            "1Mon,which is written P1M",
            "3MON,which is written P3M",
            "1M,which is written P1M",
            "1M,\"A minute is m, as in 1m\"",
            "18M,which is written P18M",
            "3mon,which is written P3M",
            "1y,and is written P1Y",
            "1Y,and is written P1Y",
            "1y2M,P1Y2M",
            "1.5h,Write 1h30m",
            "0.5s,Write 500ms",
            "1.5d,Write 1d12h",
            "1.5ns,has a fraction",
            "007s,Write 7s",
            "010m,can't start with 0 and another digit"})
    void testRefuseDuration(final String text, final String message) {
        assertThat(TimeLiteral.refuseDuration(text)).contains("'" + text + "'").contains(message);
    }

    @ParameterizedTest
    @CsvSource(quoteCharacter = '"', value = {
            "PT1H,Write 1h",
            "PT1H,parseDuration('PT1H')",
            "pt1h30m,Write 1h30m",
            "PT1.5S,Write 1s500ms",
            "P1DT2H,Time + P1D + 2h",
            "P1YT30M,Time + P1Y + 30m",
            "p1d,Write P1D",
            "p1d,${p1d}",
            "p01d,Write P1D",
            "P1m,Write P1M",
            "P01D,Write P1D",
            "P1D1M,\"in that order, as in P1Y2M3D\"",
            "P1.5D,is not a period"})
    void testRefusePeriod(final String text, final String message) {
        assertThat(TimeLiteral.refusePeriod(text)).contains("'" + text + "'").contains(message);
    }

    @Test
    void testRefuseSignInside() {
        assertThat(TimeLiteral.refuseSignInside("P1M", "-", "3D"))
                .contains("'P1M-3D'")
                .contains("Write P1M - P3D")
                .contains("period(0, 1, -3)");
        assertThat(TimeLiteral.refuseSignInside("P1Y", "+", "2W"))
                .contains("Write P1Y + P2W");
        assertThat(TimeLiteral.isPeriodPart("3D")).isTrue();
        assertThat(TimeLiteral.isPeriodPart("12M")).isTrue();
        // What comes after the sign of P3D+1h or P1D-5 is not a part of a period, so they are arithmetic.
        assertThat(TimeLiteral.isPeriodPart("1h")).isFalse();
        assertThat(TimeLiteral.isPeriodPart("3d")).isFalse();
        assertThat(TimeLiteral.isPeriodPart("5")).isFalse();
    }

    // The size of a window or a within: a period of one part, or a duration of one unit of hours or less.
    @ParameterizedTest
    @CsvSource({
            "P1D,1,DAYS",
            "P2W,2,WEEKS",
            "P18M,18,MONTHS",
            "P1Y,1,YEARS",
            "1h,1,HOURS",
            "90m,90,MINUTES",
            "30s,30,SECONDS",
            "5ms,5,MILLISECONDS",
            "250us,250000,NANOSECONDS",
            "1ns,1,NANOSECONDS",
            "' 1h ',1,HOURS",
            "1_000ms,1000,MILLISECONDS"})
    void testParseSize(final String text, final long time, final TimeUnit timeUnit) {
        final SimpleDuration size = TimeLiteral.parseSize(text);
        assertThat(size).isEqualTo(new SimpleDuration(time, timeUnit));
        if (timeUnit != TimeUnit.NANOSECONDS || !text.contains("us")) {
            assertThat(TimeLiteral.formatSize(size)).isEqualTo(text.trim().replace("_", ""));
        }
    }

    // A duration of days or weeks is 24 hours a day, which a window can't yet count, so the period is asked for.
    @ParameterizedTest
    @CsvSource({
            "1d,Write the period P1D",
            "7d,Write the period P7D",
            "1w,Write the period P1W",
            "P1Y2M,has more than one part",
            "1h30m,has more than one unit",
            "1M,is not a period",
            "1y,is not a period",
            "1.5h,is not a period",
            "PT1H,is not a period",
            "p1d,is not a period",
            "-1h,is not a period",
            "1,is not a period",
            "'',is not a period",
            "99999999999999999999s,too large"})
    void testParseSizeRefused(final String text, final String message) {
        assertThatThrownBy(() -> TimeLiteral.parseSize(text))
                .isInstanceOf(DateTimeException.class)
                .hasMessageContaining(message);
    }

    @ParameterizedTest
    @CsvSource({
            "1ns,PT0.000000001S",
            "250us,PT0.00025S",
            "5ms,PT0.005S",
            "1s,PT1S",
            "1m,PT1M",
            "1h,PT1H",
            "P1D,PT24H",
            "P1W,PT168H"})
    void testToExactDuration(final String text, final String expected) {
        assertThat(TimeLiteral.toExactDuration(TimeLiteral.parseSize(text))).isEqualTo(Duration.parse(expected));
    }

    @ParameterizedTest
    @CsvSource({
            "P1D,P1D",
            "P2W,P14D",
            "P18M,P18M",
            "P1Y,P1Y"})
    void testToPeriod(final String text, final String expected) {
        assertThat(TimeLiteral.isPeriod(TimeLiteral.parseSize(text))).isTrue();
        assertThat(TimeLiteral.toPeriod(TimeLiteral.parseSize(text))).isEqualTo(Period.parse(expected));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1ns", "1ms", "1s", "1m", "1h"})
    void testNotAPeriod(final String text) {
        assertThat(TimeLiteral.isPeriod(TimeLiteral.parseSize(text))).isFalse();
        assertThatThrownBy(() -> TimeLiteral.toPeriod(TimeLiteral.parseSize(text)))
                .isInstanceOf(DateTimeException.class)
                .hasMessageContaining("'" + text + "' is not a period");
    }

    @ParameterizedTest
    @ValueSource(strings = {"P2147483648D", "P2147483647W", "P2147483648M", "P2147483648Y"})
    void testPeriodTooLong(final String text) {
        assertThatThrownBy(() -> TimeLiteral.toPeriod(TimeLiteral.parseSize(text)))
                .isInstanceOf(DateTimeException.class)
                .hasMessageContaining("too long");
    }

    @ParameterizedTest
    @CsvSource({
            "P1M,months and years vary",
            "P1Y,months and years vary",
            "9223372036854775807h,too long",
            "P9223372036854775807W,too long"})
    void testNoExactDuration(final String text, final String message) {
        assertThatThrownBy(() -> TimeLiteral.toExactDuration(TimeLiteral.parseSize(text)))
                .isInstanceOf(DateTimeException.class)
                .hasMessageContaining(message);
    }

    // A period is written with whole years taken out of its months, and no weeks. Its sign is an operator, before
    // it, and a period whose months and days differ in sign has no literal.
    @ParameterizedTest
    @CsvSource({
            "0,0,1,P1D",
            "0,0,14,P14D",
            "0,18,0,P1Y6M",
            "1,2,3,P1Y2M3D",
            "0,0,0,P0D",
            "0,-3,0,-P3M",
            "0,-1,-2,-P1M2D"})
    void testFormatPeriod(final int years, final int months, final int days, final String expected) {
        final Period period = Period.of(years, months, days);
        assertThat(TimeLiteral.formatPeriod(period)).isEqualTo(expected);
        assertThat(TimeLiteral.formatPeriodExpression(period)).isEqualTo(expected);
        if (!expected.startsWith("-")) {
            assertThat(TimeLiteral.readPeriod(expected)).isEqualTo(period.normalized().withDays(days)
                    .withMonths((int) period.toTotalMonths()).withYears(0));
        }
    }

    @Test
    void testFormatMixedPeriod() {
        assertThat(TimeLiteral.formatPeriod(Period.of(0, 1, -3))).isNull();
        assertThat(TimeLiteral.formatPeriod(Period.of(0, -1, 3))).isNull();
        assertThat(TimeLiteral.formatPeriodExpression(Period.of(0, 1, -3))).isEqualTo("period(0, 1, -3)");
        assertThat(TimeLiteral.formatPeriodExpression(Period.of(1, 2, -3))).isEqualTo("period(0, 14, -3)");
    }

    // A duration is written in the short form, from days down, which the literal reads back.
    @ParameterizedTest
    @CsvSource({
            "PT0S,0s",
            "PT1M1S,1m1s",
            "PT-12H,-12h",
            "PT-25H-1M-1.001S,-1d1h1m1s1ms",
            "PT168H,7d",
            "PT0.0015S,1ms500us",
            "PT-0.000000001S,-1ns",
            "PT1.001001001S,1s1ms1us1ns",
            "PT87649415H,3652058d23h"})
    void testFormatCompound(final String duration, final String expected) {
        assertThat(TimeLiteral.formatCompound(Duration.parse(duration))).isEqualTo(expected);
        if (!expected.startsWith("-")) {
            assertThat(TimeLiteral.readDuration(expected)).isEqualTo(Duration.parse(duration));
        }
    }

    // A clock has days only if there are any, and a fraction of a second only if there is one, of 3, 6 or 9 digits.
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
}
