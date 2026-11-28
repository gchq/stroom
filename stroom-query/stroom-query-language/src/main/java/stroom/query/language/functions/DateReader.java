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

import stroom.query.language.types.TextReader;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAccessor;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/// Reads values as dates. The time zone is only asked for if it is needed, so that a date that doesn't depend on it can
/// be read even if it is not a known time zone.
final class DateReader {

    /// An ISO 8601 date with no time.
    static final Pattern DATE_PATTERN = Pattern.compile("[+-]?\\d{4,}-\\d{2}-\\d{2}");

    private static final double MAX_LONG = 0x1p63;

    /// What the help of a function says of text it reads as a date.
    static final String TEXT_HELP = "Text with no offset is in the time zone of the query if it is written in the "
                                    + "expression, and in UTC if it comes from a field, unless a time zone is "
                                    + "given.";
    /// What the help of a function that takes a date or a datetime, other than a cast, says of them.
    static final String DAY_HELP = "A date is its midnight in the time zone that the function counts in. Text is "
                                   + "cast first, as in toDateTime(x), and a number of milliseconds is given its "
                                   + "unit, as in fromEpoch(x, 'ms').";
    /// What the help of floor, ceiling and round says of an origin.
    static final String ORIGIN_HELP = "An origin is a date or a datetime. A date is a local midnight in the time "
                                      + "zone that multiples are counted in, as a fiscal year starts on 1 April "
                                      + "wherever it is, so the origin of one is toDate('2024-04-01').";

    private DateReader() {
        // Static methods only.
    }

    /// Gets the time zone of text with no offset that a function reads from data, such as a field. Data that
    /// doesn't say its time zone is in UTC, so that its value doesn't depend on who reads it, unless the function was
    /// given a time zone.
    ///
    /// @param zone The time zone that the function counts days, hours and the like in: one that it was given, or the
    ///             time zone of the query.
    /// @return The time zone it was given, or UTC if it is the time zone of the query.
    static Supplier<ZoneId> textZone(final Supplier<ZoneId> zone) {
        return zone instanceof QueryZone
                ? () -> ZoneOffset.UTC
                : zone;
    }

    /// Tells whether a parameter is written by the query's author, as a constant or a query parameter is, rather than
    /// read from data.
    ///
    /// @param param The parameter.
    /// @return True if its value is known before any row is read.
    static boolean isWritten(final Param param) {
        return param instanceof Val || ConstantParam.getValue(param) != null;
    }

    /// Gets the time zone of text with no offset that is written in an expression, such as a constant given to a
    /// function. Its author wrote it in the time zone of the query, unless the function was given one.
    ///
    /// @param zone The time zone that the function counts in: one that it was given, or the time zone of the query.
    /// @return The same time zone, which text is read in.
    static Supplier<ZoneId> authorZone(final Supplier<ZoneId> zone) {
        // Not the query's time zone as such, which textZone() would read data in UTC for.
        return zone instanceof final QueryZone queryZone
                ? queryZone::get
                : zone;
    }

    /// Reads a value as a date, to the nanosecond. Text is only read by a cast, such as `toDateTime(x)`, and a number
    /// by a function that says its unit, such as `fromEpoch(x, 'ms')`.
    ///
    /// @param val  A datetime, or a date, which is its midnight.
    /// @param zone Gets the time zone that the function counts in, which a date is midnight in.
    /// @return The date.
    /// @throws DateTimeException If the value is not a date or a datetime. The message is fit to show the query's
    ///                           author.
    static Instant readInstant(final Val val, final Supplier<ZoneId> zone) {
        return switch (val) {
            case final ValDateTime date -> date.toInstant();
            case final ValDate date -> date.getDate().atStartOfDay(zone.get()).toInstant();
            default -> throw new DateTimeException(notADate(val));
        };
    }

    /// Says that a value is not a date, and how to make it one.
    ///
    /// @param val The value, which is not a date or a datetime.
    /// @return The message.
    static String notADate(final Val val) {
        return switch (val) {
            case final ValString ignored -> "Text is not a date. Cast it, as in toDateTime(x)";
            case final ValNumber ignored -> Casts.article(val.type()) + " is not a date. Make a number a datetime "
                                            + "with its unit, as in fromEpoch(x, 'ms')";
            default -> Casts.article(val.type()) + " is not a date";
        };
    }

    /// Reads a value as a date in a time zone.
    ///
    /// @param val  A datetime, or a date, which is its midnight.
    /// @param zone Gets the time zone that the function counts in, which is also that of the date that is returned.
    /// @return The date.
    /// @throws DateTimeException If the value is not a date. The message is fit to show the query's author.
    static ZonedDateTime read(final Val val, final Supplier<ZoneId> zone) {
        return readInstant(val, zone).atZone(zone.get());
    }

    /// Reads a value as a date in a time zone, or null.
    ///
    /// @param val  A datetime, a date, or a null.
    /// @param zone Gets the time zone that the function counts in, which is also that of the date that is returned.
    /// @return The date, or `null` if the value is null.
    /// @throws DateTimeException If the value is anything else, such as text or a duration.
    static ZonedDateTime readIfDate(final Val val, final Supplier<ZoneId> zone) {
        return val.type().isValue()
                ? read(val, zone)
                : null;
    }

    /// Tells whether a value has nothing to read.
    ///
    /// @param val The value.
    /// @return True if it is null, an error or blank text.
    static boolean isBlank(final Val val) {
        return !val.type().isValue() || (val instanceof ValString && val.toString().isBlank());
    }

    /// Tells whether a number can be turned into a long. One that is too large, is infinite or is not a number would
    /// become a long that has nothing to do with it.
    ///
    /// @param val The number.
    /// @return True if it can.
    static boolean isLong(final Val val) {
        return switch (val) {
            case final ValDouble number -> isLong(number.toDouble());
            case final ValFloat number -> isLong(number.toDouble());
            default -> true;
        };
    }

    private static boolean isLong(final double number) {
        // False for NaN too.
        return Math.abs(number) < MAX_LONG;
    }

    /// Checks that a constant can be read as a date, whatever the time zone.
    ///
    /// @param val The constant.
    /// @throws DateTimeException If it is not a date. The message is fit to show the query's author.
    static void check(final Val val) {
        readInstant(val, () -> ZoneOffset.UTC);
    }

    /// Reads text as a date, but not as a number of milliseconds.
    ///
    /// @param text An ISO 8601 date with an optional time and offset.
    /// @param zone Gets the time zone of text that has no offset.
    /// @return The date, to the nanosecond.
    /// @throws DateTimeParseException If the text is not a date.
    /// @throws DateTimeException      If the date is too large.
    static Instant parseDate(final String text, final Supplier<ZoneId> zone) {
        // A day or a time with no offset is as textZone() says.
        return DATE_PATTERN.matcher(text).matches()
                ? inRange(LocalDate.parse(text).atStartOfDay(textZone(zone).get()).toInstant(), text)
                : parseDateTime(text, textZone(zone));
    }

    /// Reads text as a date and time.
    ///
    /// @param text An ISO 8601 date and time with an optional offset.
    /// @param zone Gets the time zone of text that has no offset.
    /// @return The date and time, to the nanosecond.
    /// @throws DateTimeParseException If the text is not a date and time.
    /// @throws DateTimeException      If the date is too large.
    static Instant parseDateTime(final String text, final Supplier<ZoneId> zone) {
        final TemporalAccessor temporal = DateUtil.DEFAULT_ISO_PARSER.parseBest(
                text, ZonedDateTime::from, LocalDateTime::from);
        stroom.util.date.DateUtil.checkDay(text, DateUtil.DEFAULT_ISO_PARSER, LocalDate.from(temporal));
        return inRange(temporal instanceof final LocalDateTime local
                ? local.atZone(zone.get()).toInstant()
                : Instant.from(temporal), text);
    }

    private static Instant inRange(final Instant instant, final String text) {
        if (instant.isBefore(TextReader.MIN_DATE_TIME) || instant.isAfter(TextReader.MAX_DATE_TIME)) {
            throw new DateTimeException("'" + text + "' is not in the years 1 to 9999");
        }
        return instant;
    }

    /// Gets the milliseconds of a date.
    ///
    /// @param instant The date.
    /// @param text    The date as it is shown if it is too large.
    /// @return The milliseconds since the epoch.
    /// @throws DateTimeException If there are too many. The message is fit to show the query's author.
    static long toMillis(final Instant instant, final String text) {
        try {
            return instant.toEpochMilli();
        } catch (final ArithmeticException e) {
            throw new DateTimeException("'" + text + "' is too large to be a date", e);
        }
    }
}
