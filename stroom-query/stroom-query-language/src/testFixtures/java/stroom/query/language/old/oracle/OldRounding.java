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

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.time.zone.ZoneOffsetTransition;
import java.util.Objects;

/// The test oracle of the old rounding of times, as the functions had it at commit `3d7f4ca611`, before the rules of
/// dates, datetimes, durations and periods: rounding to a unit, as `floorDay()`, `ceilingMonth()` and `roundYear()`
/// did, and rounding to a size, as `floorTime()`, `ceilingTime()` and `roundTime()` did. The upgrade of saved
/// queries is tested against it: where a rewrite is said to be exact, the new text must give what this gives.
///
/// It is on types of the JDK only, so that it does not move when the main code does, and it is never used by main
/// code. It is pinned by the expected values of that commit's own tests, in `TestOldRounding`. It must not be changed
/// to agree with the main code.
///
/// A time is epoch milliseconds, as an old datetime was, and is rounded on the wall clock of the zone of the query.
public final class OldRounding {

    private OldRounding() {
        // Only static.
    }

    /// Rounds a time down to a unit, as `floorSecond()` to `floorYear()` did. A week started on a Monday.
    ///
    /// @param unit   The unit, from seconds to years.
    /// @param timeMs The time, in epoch milliseconds.
    /// @param zoneId The time zone of the query.
    /// @return The start of the unit that the time is in, in epoch milliseconds.
    /// @throws IllegalArgumentException If no old function rounded to the unit.
    public static long floor(final OldUnit unit, final long timeMs, final ZoneId zoneId) {
        return toMillis(floor(unit, toZoned(timeMs, zoneId)));
    }

    /// Rounds a time up to a unit, as `ceilingSecond()` to `ceilingYear()` did: a time that is not at the start of
    /// a unit went to the start of the next.
    ///
    /// @param unit   The unit, from seconds to years.
    /// @param timeMs The time, in epoch milliseconds.
    /// @param zoneId The time zone of the query.
    /// @return The time if it starts a unit, or else the start of the next unit, in epoch milliseconds.
    /// @throws IllegalArgumentException If no old function rounded to the unit.
    public static long ceiling(final OldUnit unit, final long timeMs, final ZoneId zoneId) {
        final ZonedDateTime zonedDateTime = toZoned(timeMs, zoneId);
        ZonedDateTime result = floor(unit, zonedDateTime);
        if (zonedDateTime.isAfter(result)) {
            result = plusOne(unit, result);
        }
        return toMillis(result);
    }

    /// Rounds a time to the nearest unit, as `roundSecond()` to `roundYear()` did. A time went up only where it was
    /// after the old halfway point of its unit, so the point itself went down. The halfway points were fixed, and
    /// not half of the real length: 500 milliseconds, 30 seconds, 30 minutes, 12 hours, 3 days and 12 hours, 15
    /// days into a month, and 6 months into a year.
    ///
    /// @param unit   The unit, from seconds to years.
    /// @param timeMs The time, in epoch milliseconds.
    /// @param zoneId The time zone of the query.
    /// @return The start of the unit that the time is in, or of the next, in epoch milliseconds.
    /// @throws IllegalArgumentException If no old function rounded to the unit.
    public static long round(final OldUnit unit, final long timeMs, final ZoneId zoneId) {
        final ZonedDateTime zonedDateTime = toZoned(timeMs, zoneId);
        ZonedDateTime result = floor(unit, zonedDateTime);
        final ZonedDateTime halfway = switch (unit) {
            case SECONDS -> result.plusNanos(500000000);
            case MINUTES -> result.plusSeconds(30);
            case HOURS -> result.plusMinutes(30);
            case DAYS -> result.plusHours(12);
            case WEEKS -> result.plusDays(3).plusHours(12);
            case MONTHS -> result.plusDays(15);
            case YEARS -> result.plusMonths(6);
            default -> throw noSuchUnit(unit);
        };
        if (zonedDateTime.isAfter(halfway)) {
            result = plusOne(unit, result);
        }
        return toMillis(result);
    }

    /// Rounds a time down to a multiple of a size, as `floorTime()` did. Multiples were counted on the wall clock
    /// of the zone, from midnight on 1 January 1970 on that clock.
    ///
    /// @param timeMs The time, in epoch milliseconds.
    /// @param size   The text of the size, which `floorTime()` read by `Duration.parse()`, as `PT15M`.
    /// @param zoneId The time zone of the query.
    /// @return The multiple of the size at or before the time, in epoch milliseconds.
    /// @throws IllegalArgumentException If the old function gave an error for the size, with its message.
    public static long floorTime(final long timeMs, final String size, final ZoneId zoneId) {
        final long durationMillis = parseSize(size).toMillis();
        return roundToSize(timeMs, zoneId, millis -> millis - remainder(millis, durationMillis));
    }

    /// Rounds a time up to a multiple of a size, as `ceilingTime()` did.
    ///
    /// @param timeMs The time, in epoch milliseconds.
    /// @param size   The text of the size, which `ceilingTime()` read by `Duration.parse()`, as `PT15M`.
    /// @param zoneId The time zone of the query.
    /// @return The multiple of the size at or after the time, in epoch milliseconds.
    /// @throws IllegalArgumentException If the old function gave an error for the size, with its message.
    public static long ceilingTime(final long timeMs, final String size, final ZoneId zoneId) {
        final long durationMillis = parseSize(size).toMillis();
        return roundToSize(timeMs, zoneId, millis -> {
            final long remainder = remainder(millis, durationMillis);
            return remainder == 0
                    ? millis
                    : millis - remainder + durationMillis;
        });
    }

    /// Rounds a time to the nearest multiple of a size, as `roundTime()` did. Halfway went up.
    ///
    /// @param timeMs The time, in epoch milliseconds.
    /// @param size   The text of the size, which `roundTime()` read by `Duration.parse()`, as `PT15M`.
    /// @param zoneId The time zone of the query.
    /// @return The nearest multiple of the size, in epoch milliseconds.
    /// @throws IllegalArgumentException If the old function gave an error for the size, with its message.
    public static long roundTime(final long timeMs, final String size, final ZoneId zoneId) {
        final long durationMillis = parseSize(size).toMillis();
        return roundToSize(timeMs, zoneId, millis -> {
            final long remainder = remainder(millis, durationMillis);
            final long flooredMillis = millis - remainder;
            // Halfway rounds up. Comparing with half of the size would lose the half of an odd size.
            return remainder >= durationMillis - remainder
                    ? flooredMillis + durationMillis
                    : flooredMillis;
        });
    }

    /// Reads the size of `floorTime()`, `ceilingTime()` and `roundTime()` as they read it: by `Duration.parse()`,
    /// so in the form of ISO 8601, as `PT15M` and `P1D`, where a day was 24 hours.
    ///
    /// @param text The text of the size.
    /// @return The size.
    /// @throws IllegalArgumentException If the old functions gave an error for the text, with its message.
    public static Duration parseSize(final String text) {
        Objects.requireNonNull(text, "Null size");
        final Duration duration;
        try {
            duration = Duration.parse(text);
        } catch (final DateTimeParseException e) {
            throw new IllegalArgumentException("Invalid duration format: " + text, e);
        }
        // For the checks, and their messages.
        sizeMillis(duration, text);
        return duration;
    }

    // The milliseconds of a size, which the old functions needed to be at least one.
    private static long sizeMillis(final Duration size, final String text) {
        final long durationMillis;
        try {
            durationMillis = size.toMillis();
        } catch (final ArithmeticException e) {
            throw new IllegalArgumentException("Invalid duration: " + text + " - it is too long", e);
        }
        // A duration under a millisecond is zero once in milliseconds, so it was refused too.
        if (durationMillis <= 0) {
            throw new IllegalArgumentException(
                    "Invalid duration: " + text + " - it must be at least one millisecond");
        }
        return durationMillis;
    }

    private static long roundToSize(final long timeMs, final ZoneId zoneId, final LocalAdjuster adjuster) {
        final ZonedDateTime zonedDateTime = toZoned(timeMs, zoneId);
        // Local wall-clock time as milliseconds, measured as if the zone were UTC, so that multiples of a day fall
        // on local midnight and multiples of an hour on the local hour.
        final long localMillis = zonedDateTime.toLocalDateTime().toInstant(ZoneOffset.UTC).toEpochMilli();
        final long adjustedLocalMillis = adjuster.adjust(localMillis);
        final LocalDateTime adjusted = LocalDateTime.ofInstant(Instant.ofEpochMilli(adjustedLocalMillis),
                ZoneOffset.UTC);
        return toMillis(toZonedDateTime(adjusted, zonedDateTime.getOffset(), zoneId));
    }

    // Where the local time happens twice, the one with the same offset as the time being adjusted is used. Where it
    // never happens, the moment of the change is used.
    private static ZonedDateTime toZonedDateTime(final LocalDateTime localDateTime,
                                                 final ZoneOffset preferredOffset,
                                                 final ZoneId zoneId) {
        final ZoneOffsetTransition transition = zoneId.getRules().getTransition(localDateTime);
        if (transition != null && transition.isGap()) {
            return ZonedDateTime.ofInstant(transition.getInstant(), zoneId);
        }
        return ZonedDateTime.ofLocal(localDateTime, zoneId, preferredOffset);
    }

    // How far a time is past the multiple of the size at or before it, which is never negative, so that a time
    // before 1970 moves the right way.
    private static long remainder(final long millis, final long durationMillis) {
        return Math.floorMod(millis, durationMillis);
    }

    private static ZonedDateTime floor(final OldUnit unit, final ZonedDateTime zonedDateTime) {
        return switch (unit) {
            case SECONDS -> zonedDateTime
                    .withNano(0);
            case MINUTES -> zonedDateTime
                    .withSecond(0)
                    .withNano(0);
            case HOURS -> zonedDateTime
                    .withMinute(0)
                    .withSecond(0)
                    .withNano(0);
            case DAYS -> zonedDateTime
                    .withHour(0)
                    .withMinute(0)
                    .withSecond(0)
                    .withNano(0);
            case WEEKS -> {
                final DayOfWeek day = zonedDateTime.getDayOfWeek();
                yield zonedDateTime.minusDays(day.getValue() - 1)
                        .withHour(0)
                        .withMinute(0)
                        .withSecond(0)
                        .withNano(0);
            }
            case MONTHS -> zonedDateTime
                    .withDayOfMonth(1)
                    .withHour(0)
                    .withMinute(0)
                    .withSecond(0)
                    .withNano(0);
            case YEARS -> zonedDateTime
                    .withDayOfYear(1)
                    .withHour(0)
                    .withMinute(0)
                    .withSecond(0)
                    .withNano(0);
            default -> throw noSuchUnit(unit);
        };
    }

    private static ZonedDateTime plusOne(final OldUnit unit, final ZonedDateTime zonedDateTime) {
        return switch (unit) {
            case SECONDS -> zonedDateTime.plusSeconds(1);
            case MINUTES -> zonedDateTime.plusMinutes(1);
            case HOURS -> zonedDateTime.plusHours(1);
            case DAYS -> zonedDateTime.plusDays(1);
            case WEEKS -> zonedDateTime.plusWeeks(1);
            case MONTHS -> zonedDateTime.plusMonths(1);
            case YEARS -> zonedDateTime.plusYears(1);
            default -> throw noSuchUnit(unit);
        };
    }

    private static IllegalArgumentException noSuchUnit(final OldUnit unit) {
        return new IllegalArgumentException("No old function rounded to " + unit);
    }

    private static ZonedDateTime toZoned(final long timeMs, final ZoneId zoneId) {
        Objects.requireNonNull(zoneId, "Time zone is null");
        return ZonedDateTime.ofInstant(Instant.ofEpochMilli(timeMs), zoneId);
    }

    private static long toMillis(final ZonedDateTime zonedDateTime) {
        return zonedDateTime.toInstant().toEpochMilli();
    }


    // --------------------------------------------------------------------------------


    // Moves a local time, in milliseconds since the local epoch, onto a multiple of a size.
    @FunctionalInterface
    private interface LocalAdjuster {

        long adjust(long localMillis);
    }
}
