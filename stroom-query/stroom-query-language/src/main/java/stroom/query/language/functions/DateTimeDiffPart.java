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

package stroom.query.language.functions;

import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.time.temporal.IsoFields;
import java.time.temporal.TemporalAdjusters;
import java.util.Arrays;
import java.util.stream.Collectors;

/// A part of the calendar or the clock whose boundaries [DateTimeDiff] counts, on the local calendar and clock of a
/// time zone, as Kusto's `datetime_diff` does.
enum DateTimeDiffPart {
    YEAR("year", null),
    QUARTER("quarter", null),
    MONTH("month", null),
    WEEK("week", null),
    DAY("day", null),
    HOUR("hour", ChronoUnit.HOURS),
    MINUTE("minute", ChronoUnit.MINUTES),
    SECOND("second", ChronoUnit.SECONDS),
    MILLISECOND("millisecond", ChronoUnit.MILLIS),
    MICROSECOND("microsecond", ChronoUnit.MICROS),
    NANOSECOND("nanosecond", ChronoUnit.NANOS);

    /// The names of the parts, for help and errors.
    static final String NAMES = Arrays.stream(values())
            .map(part -> part.name)
            .collect(Collectors.joining(", "));

    private final String name;
    private final ChronoUnit clockUnit;

    DateTimeDiffPart(final String name, final ChronoUnit clockUnit) {
        this.name = name;
        this.clockUnit = clockUnit;
    }

    /// Finds a part by its name.
    ///
    /// @param name The name, such as `month`, in any case.
    /// @return The part.
    /// @throws DateTimeException If there is no part with that name.
    static DateTimeDiffPart fromName(final String name) {
        for (final DateTimeDiffPart part : values()) {
            if (part.name.equalsIgnoreCase(name)) {
                return part;
            }
        }
        throw new DateTimeException("Unknown part '" + name + "'. Use one of " + NAMES);
    }

    /// Counts the boundaries of the part that are after one date and up to another.
    ///
    /// @param from The date to count from.
    /// @param to   The date to count to, in the same time zone. The count is negative if it is before `from`.
    /// @return The number of boundaries.
    /// @throws ArithmeticException If the number is out of the range of a long.
    long between(final ZonedDateTime from, final ZonedDateTime to) {
        final LocalDate fromDay = from.toLocalDate();
        final LocalDate toDay = to.toLocalDate();
        return switch (this) {
            case YEAR -> toDay.getYear() - fromDay.getYear();
            case QUARTER -> quarters(toDay) - quarters(fromDay);
            case MONTH -> months(toDay) - months(fromDay);
            case WEEK -> ChronoUnit.WEEKS.between(monday(fromDay), monday(toDay));
            case DAY -> ChronoUnit.DAYS.between(fromDay, toDay);
            // The clock's hours begin where the time zone's do, which in India is at half past in UTC, and an hour
            // that the clocks go back over is counted twice.
            default -> clockUnits(from, to);
        };
    }

    private long clockUnits(final ZonedDateTime from, final ZonedDateTime to) {
        final Duration between = Duration.between(from.truncatedTo(clockUnit), to.truncatedTo(clockUnit));
        try {
            return between.dividedBy(clockUnit.getDuration());
        } catch (final ArithmeticException e) {
            throw new ArithmeticException("The number of " + name + "s between them is out of the range of a long");
        }
    }

    private static long months(final LocalDate day) {
        return day.getYear() * 12L + day.getMonthValue();
    }

    private static long quarters(final LocalDate day) {
        return day.getYear() * 4L + day.get(IsoFields.QUARTER_OF_YEAR);
    }

    private static LocalDate monday(final LocalDate day) {
        return day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }
}
