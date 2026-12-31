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

package stroom.query.language.old.oracle;

import stroom.query.language.functions.TimeWindows;
import stroom.util.shared.time.SimpleDuration;
import stroom.util.shared.time.TimeUnit;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

/// Compares the oracle of the old windows with the living `TimeWindows`, whose arithmetic is unchanged since commit
/// `3d7f4ca611`: only its reader of sizes has changed. For every window here, and many times, the two give the same
/// keys, starts and ends, or refuse it with the same message, but for how it shows a size of the calendar.
///
/// This test is deleted in the stage that changes the arithmetic of `TimeWindows`, stage 18 of
/// `stroom-query-language/docs/types-and-comparisons-plan.md`. The values that pin the oracle, in
/// `TestOldTimeWindows`, stay.
class TestOldTimeWindowsAgainstTimeWindows {

    private static final List<ZoneId> ZONES = List.of(
            ZoneOffset.UTC,
            ZoneId.of("Europe/London"),
            ZoneId.of("America/New_York"),
            ZoneId.of("Asia/Kolkata"),
            // Midnight is skipped here when the clocks go forward.
            ZoneId.of("Asia/Beirut"),
            // The clocks change by half an hour here.
            ZoneId.of("Australia/Lord_Howe"),
            // A day was skipped here at the end of 2011.
            ZoneId.of("Pacific/Apia"),
            ZoneOffset.ofHoursMinutes(5, 45));

    // Size, advance and offset, as they were written.
    private static final List<Window> WINDOWS = List.of(
            new Window("1ms", null, null),
            new Window("5m", null, null),
            new Window("45m", null, null),
            new Window("1h", null, null),
            new Window("1h", "15m", null),
            new Window("1h", "1s", "-10s"),
            new Window("1h", null, "15m"),
            new Window("7h", null, null),
            new Window("7h", null, "1h"),
            new Window("24h", null, null),
            new Window("1d", null, null),
            new Window("1d", "1h", null),
            new Window("1d", "30m", null),
            new Window("1d", "1h", "20m"),
            new Window("1d", null, "6h"),
            new Window("1d", null, "-6h"),
            new Window("1d", null, "90m"),
            new Window("2d", null, "6h"),
            new Window("3d", null, null),
            new Window("7d", null, null),
            new Window("7d", "1d", null),
            new Window("7d", null, "1h"),
            new Window("7d", null, "1d"),
            new Window("7d", "7h", null),
            new Window("6d", "3d", null),
            new Window("1w", null, null),
            new Window("1w", "1d", null),
            new Window("1w", "12h", null),
            new Window("2w", "1w", null),
            new Window("1w", null, "-1d"),
            new Window("1w", null, "30h"),
            new Window("1M", null, null),
            new Window("3M", "1M", null),
            new Window("5M", null, null),
            new Window("1M", null, "14d"),
            new Window("1M", null, "30d"),
            new Window("1M", null, "-1d"),
            new Window("1M", null, "6h"),
            new Window("1M", null, "36h"),
            new Window("1y", null, null),
            new Window("1y", "1M", null),
            new Window("1y", "1M", "30d"),
            new Window("1y", null, "3M"),
            new Window("1y", null, "-3M"),
            new Window("2y", "1y", null));

    // What both refuse, each with a message.
    private static final List<Window> REFUSED = List.of(
            new Window("0m", null, null),
            new Window("1d", "0m", null),
            new Window("30d", "1ms", null),
            new Window("9000000000000000000h", null, null),
            new Window("9000000000000000000y", null, null),
            new Window("1h", "25m", null),
            new Window("1d", "7h", null),
            new Window("1h", "2h", null),
            new Window("1M", "1d", null),
            new Window("1y", "1w", null),
            new Window("14d", "1w", null),
            new Window("48h", "1d", null),
            new Window("1h", null, "1d"),
            new Window("1d", null, "1M"),
            new Window("100ns", null, null),
            new Window("1s", "100ns", null));

    private static final Pattern CALENDAR_SIZE = Pattern.compile("(\\d+)([dwMy])");
    private static final long FROM_MS = Instant.parse("1960-01-01T00:00:00Z").toEpochMilli();
    private static final long TO_MS = Instant.parse("2040-01-01T00:00:00Z").toEpochMilli();
    private static final int RANDOM_TIMES = 500;

    @TestFactory
    Stream<DynamicTest> sameWindows() {
        final List<Long> times = times();
        return WINDOWS.stream().flatMap(window -> ZONES.stream().map(zoneId ->
                DynamicTest.dynamicTest(window + " in " + zoneId, () -> compare(window, zoneId, times))));
    }

    @TestFactory
    Stream<DynamicTest> sameRefusals() {
        return REFUSED.stream().map(window -> DynamicTest.dynamicTest(window.toString(), () -> {
            final Throwable old = catchThrowable(() ->
                    OldTimeWindows.create(window.size(), window.advance(), window.offset(), ZoneOffset.UTC));
            assertThat(old).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> living(window, ZoneOffset.UTC))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(asWritten(old.getMessage(), window));
        }));
    }

    // The message of the oracle with each size of days, weeks, months and years as the living windows show it,
    // which is as it is written in a query: P1D where the oracle has 1d.
    private static String asWritten(final String message, final Window window) {
        String written = message;
        for (final String size : new String[]{window.size(), window.advance(), window.offset()}) {
            final Matcher matcher = size == null
                    ? null
                    : CALENDAR_SIZE.matcher(size);
            if (matcher != null && matcher.matches()) {
                final String period = "P" + matcher.group(1) + matcher.group(2).toUpperCase(Locale.ROOT);
                written = written.replaceAll("\\b" + size + "\\b", period);
            }
        }
        return written;
    }

    private static void compare(final Window window, final ZoneId zoneId, final List<Long> times) {
        final OldTimeWindows old = OldTimeWindows.create(window.size(), window.advance(), window.offset(), zoneId);
        final TimeWindows living = living(window, zoneId);
        assertThat(old.getWindowsPerTime()).isEqualTo(living.getWindowsPerTime());
        for (final long timeMs : times) {
            final List<Long> livingKeys = new ArrayList<>();
            living.forEachWindow(timeMs, livingKeys::add);
            final String at = "At " + Instant.ofEpochMilli(timeMs);
            assertThat(old.keys(timeMs)).as(at).isEqualTo(livingKeys);
            assertThat(old.getLatestEndedWindow(timeMs)).as(at).isEqualTo(living.getLatestEndedWindow(timeMs));
            // The earliest and the latest of the windows of the time.
            for (final long key : List.of(livingKeys.getFirst(), livingKeys.getLast())) {
                assertThat(old.getWindowStart(key)).as(at).isEqualTo(living.getWindowStart(key));
                assertThat(old.getWindowEnd(key)).as(at).isEqualTo(living.getWindowEnd(key));
                assertThat(old.getNextWindow(key)).as(at).isEqualTo(living.getNextWindow(key));
                assertThat(old.shift(key, -3)).as(at).isEqualTo(living.shift(key, -3));
                assertThat(old.shift(key, 2)).as(at).isEqualTo(living.shift(key, 2));
            }
        }
    }

    // The living windows are made from sizes that are already read, as the reader of sizes is what has changed.
    private static TimeWindows living(final Window window, final ZoneId zoneId) {
        final String offset = window.offset();
        final boolean offsetEarlier = offset != null && offset.startsWith("-");
        final String unsignedOffset = offsetEarlier
                ? offset.substring(1)
                : offset;
        return TimeWindows.create(duration(window.size()), duration(window.advance()), duration(unsignedOffset),
                offsetEarlier, zoneId);
    }

    private static SimpleDuration duration(final String text) {
        if (text == null) {
            return null;
        }
        final OldSize size = OldSize.parse(text);
        return SimpleDuration.builder()
                .time(size.time())
                .timeUnit(TimeUnit.valueOf(size.unit().name()))
                .build();
    }

    // Times spread over 80 years, the same in every run, and every quarter of an hour of the days around changes
    // of the clocks in the zones above.
    private static List<Long> times() {
        final List<Long> times = new ArrayList<>();
        final Random random = new Random(4047);
        for (int i = 0; i < RANDOM_TIMES; i++) {
            times.add(FROM_MS + (long) (random.nextDouble() * (TO_MS - FROM_MS)));
        }
        for (final String day : List.of("1969-12-31", "1970-01-01", "2011-12-30", "2026-03-08", "2026-03-28",
                "2026-03-29", "2026-04-05", "2026-10-04", "2026-10-25", "2026-11-01")) {
            final long start = Instant.parse(day + "T00:00:00Z").toEpochMilli();
            for (int quarter = -96; quarter < 192; quarter++) {
                times.add(start + quarter * 900_000L);
                times.add(start + quarter * 900_000L - 1);
            }
        }
        return times;
    }


    // --------------------------------------------------------------------------------


    // The size, advance and offset of a window clause, as they were written.
    private record Window(String size, String advance, String offset) {

        @Override
        public String toString() {
            return "by " + size
                   + (advance == null
                    ? ""
                    : " advance " + advance)
                   + (offset == null
                    ? ""
                    : " offset " + offset);
        }
    }
}
