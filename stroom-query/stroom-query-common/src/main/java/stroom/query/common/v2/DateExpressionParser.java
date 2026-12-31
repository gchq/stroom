/*
 * Copyright 2020 Crown Copyright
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

package stroom.query.common.v2;

import stroom.query.api.DateTimeSettings;
import stroom.query.api.TimeFilter;
import stroom.query.api.TimeRange;
import stroom.query.api.UserTimeZone;
import stroom.query.api.UserTimeZone.Use;
import stroom.query.api.token.AbstractToken;
import stroom.query.api.token.TokenException;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.ExpressionParser;
import stroom.query.language.functions.UserTimeZoneUtil;
import stroom.query.language.types.TextReader;
import stroom.query.language.types.TextReading;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/// Reads date terms and the ends of time ranges, as stroom-query-language/docs/types-and-comparisons.md says: text is
/// read as a datetime by the one reader of datetimes, and is otherwise an expression of StroomQL that is worked out
/// once to a datetime, such as `day() - P1W`. A datetime with no offset is in the time zone of the query.
public class DateExpressionParser {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(DateExpressionParser.class);

    // Text that is meant as a date or a datetime and nothing more: its date, then a time, an offset and a zone in
    // brackets if it has them, whatever their digits are.
    private static final Pattern DATE_TEXT_SHAPE = Pattern.compile(
            "\\d{4}-\\d{1,2}-\\d{1,2}(?:[Tt ][0-9:.,]*(?:[Zz]|[+-][0-9:]*)?(?:\\[[^\\]]*])?)?");

    private DateExpressionParser() {
    }

    /// Reads the ends of a time range.
    ///
    /// @param timeRange        The time range.
    /// @param dateTimeSettings The time zone of the query and the time that `now()` is.
    /// @return The milliseconds of its ends, from the first to the last there is if an end is not given.
    public static TimeFilter getTimeFilter(final TimeRange timeRange,
                                           final DateTimeSettings dateTimeSettings) {
        final long from = getMs(timeRange.getFrom(), dateTimeSettings, 0);
        final long to = getMs(timeRange.getTo(), dateTimeSettings, Long.MAX_VALUE);
        return new TimeFilter(from, to);
    }

    private static long getMs(final String expression,
                              final DateTimeSettings dateTimeSettings,
                              final long defaultValue) {
        if (expression == null || expression.isBlank()) {
            return defaultValue;
        }
        return parse(expression, dateTimeSettings)
                .map(time -> time.toInstant().toEpochMilli())
                .orElse(defaultValue);
    }

    /// Reads the value of a term of a date field, in UTC.
    ///
    /// @param fieldName The name of the field, to say what is wrong.
    /// @param value     The value.
    /// @return Its milliseconds.
    public static long getMs(final String fieldName, final String value) {
        return getMs(fieldName, value, DateTimeSettings.builder().build());
    }

    /// Reads the value of a term of a date field.
    ///
    /// @param fieldName        The name of the field, to say what is wrong.
    /// @param value            The value.
    /// @param dateTimeSettings The time zone of the query and the time that `now()` is.
    /// @return Its milliseconds.
    public static long getMs(final String fieldName,
                             final String value,
                             final DateTimeSettings dateTimeSettings) {
        try {
            return parse(value, dateTimeSettings)
                    .map(dt -> dt.toInstant().toEpochMilli())
                    .orElseThrow(() -> new DateTimeException("There is no date"));
        } catch (final RuntimeException e) {
            LOGGER.debug(e::getMessage, e);
            // Only these say what is wrong with the value in words that are fit for its author.
            final String reason = e instanceof DateTimeException || e instanceof ArithmeticException
                    ? ": " + e.getMessage()
                    : "";
            throw new RuntimeException("Expected a standard date value for field \"" +
                                       fieldName +
                                       "\" but was given string \"" +
                                       value +
                                       "\"" +
                                       reason, e);
        }
    }

    /// Reads a date term, in UTC, with `now()` as the time it is read.
    ///
    /// @param expression The date term.
    /// @return The datetime, or empty if there is none.
    /// @throws DateTimeException If it is not one. The message is fit for its author.
    public static Optional<ZonedDateTime> parse(final String expression) {
        return parse(expression, DateTimeSettings.builder().build());
    }

    /// Reads a date term, in UTC.
    ///
    /// @param expression    The date term.
    /// @param referenceTime The milliseconds of the time that `now()` is.
    /// @return The datetime, or empty if there is none.
    /// @throws DateTimeException If it is not one. The message is fit for its author.
    public static Optional<ZonedDateTime> parse(final String expression,
                                                final long referenceTime) {
        return parse(expression, DateTimeSettings.builder().referenceTime(referenceTime).build());
    }

    /// Reads a date term that is written in a query, by the grammar, so that a mistake is at its place in the query.
    ///
    /// @param tokens The tokens of the date term.
    /// @param dts    The time zone of the query and the time that `now()` is, or null for UTC and now.
    /// @return The datetime, or empty if there are no tokens.
    /// @throws TokenException If it is not one.
    public static Optional<ZonedDateTime> parse(final List<AbstractToken> tokens,
                                                final DateTimeSettings dts) {
        final DateTimeSettings dateTimeSettings = withReferenceTime(dts);
        final Instant instant = ExpressionParser.parseDateTerm(toExpressionContext(dateTimeSettings), tokens);
        return Optional.ofNullable(instant)
                .map(time -> ZonedDateTime.ofInstant(time, zoneOf(dateTimeSettings)));
    }

    /// Reads a date term or an end of a time range: a datetime, as the one reader of datetimes reads it, or else an
    /// expression of StroomQL that is worked out once to a datetime, such as `day() - P1W`.
    ///
    /// @param expression The date term.
    /// @param dts        The time zone of the query and the time that `now()` is, or null for UTC and now.
    /// @return The datetime, or empty if there is none.
    /// @throws DateTimeException If it is not one. The message is fit for its author.
    public static Optional<ZonedDateTime> parse(final String expression,
                                                final DateTimeSettings dts) {
        if (expression == null || expression.isBlank()) {
            return Optional.empty();
        }
        final DateTimeSettings dateTimeSettings = withReferenceTime(dts);
        // Constant text against a field of datetimes is a datetime, or a date, which is the start of that day.
        final Instant read = readText(expression, dateTimeSettings);
        final Instant instant;
        if (read != null) {
            instant = read;
        } else {
            try {
                instant = ExpressionParser.parseDateTerm(toExpressionContext(dateTimeSettings), expression);
            } catch (final TokenException e) {
                throw new DateTimeException(e.getMessage(), e);
            }
        }
        return Optional.ofNullable(instant)
                .map(time -> ZonedDateTime.ofInstant(time, zoneOf(dateTimeSettings)));
    }

    // Reads constant text as a datetime, or a date, which is the start of that day. Text with the shape of one that
    // can't be read is refused here, with why, as the reader of expressions would only say that there is no literal
    // of a datetime. Any other text is null, for the reader of expressions to read.
    private static Instant readText(final String text, final DateTimeSettings dateTimeSettings) {
        final boolean hasShape = DATE_TEXT_SHAPE.matcher(text.trim()).matches();
        final TextReading<Instant> reading;
        try {
            reading = TextReader.dateTimeOrStartOfDay(text, () -> UserTimeZoneUtil.getZoneId(dateTimeSettings));
        } catch (final DateTimeException e) {
            // The time zone can't be got.
            if (hasShape) {
                throw e;
            }
            return null;
        }
        if (reading.value() == null && hasShape && reading.reason() != null) {
            throw new DateTimeException(reading.reason());
        }
        return reading.value();
    }

    /// Splits the value of a term for between or in into its date terms, at the commas that are not inside
    /// brackets or quotes, so that a function of more than one argument, as in `floorTime(now(), 1d), now()`, is
    /// kept whole.
    ///
    /// @param value The value, such as `day() - P1W, day()`.
    /// @return The date terms, each trimmed, as `String.split` gives them: with no empty ones at the end.
    public static String[] splitValues(final String value) {
        final List<String> parts = new ArrayList<>();
        int depth = 0;
        char quote = 0;
        int start = 0;
        for (int i = 0; i < value.length(); i++) {
            final char c = value.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '(' || c == '[') {
                depth++;
            } else if ((c == ')' || c == ']') && depth > 0) {
                depth--;
            } else if (c == ',' && depth == 0) {
                parts.add(value.substring(start, i).trim());
                start = i + 1;
            }
        }
        parts.add(value.substring(start).trim());
        while (!parts.isEmpty() && parts.getLast().isEmpty()) {
            parts.removeLast();
        }
        return parts.toArray(String[]::new);
    }

    /// Tells whether text that can't be read as a date could be if the time zone were UTC, so that it is the time zone
    /// that is the matter and not the text.
    ///
    /// @param value            The text.
    /// @param dateTimeSettings The date time settings that it can't be read with, or `null`.
    /// @return True if it could be.
    static boolean isDateInUtc(final String value, final DateTimeSettings dateTimeSettings) {
        final DateTimeSettings utc = NullSafe.getOrElseGet(
                        dateTimeSettings, DateTimeSettings::copy, DateTimeSettings::builder)
                .timeZone(UserTimeZone.builder().use(Use.UTC).build())
                .build();
        try {
            return parse(value, utc).isPresent();
        } catch (final DateTimeException | ArithmeticException e) {
            return false;
        }
    }

    // A date term is worked out at the time that the query is, or else now.
    private static DateTimeSettings withReferenceTime(final DateTimeSettings dts) {
        final DateTimeSettings dateTimeSettings = Objects.requireNonNullElseGet(
                dts, () -> DateTimeSettings.builder().build());
        return dateTimeSettings.getReferenceTime() != null
                ? dateTimeSettings
                : dateTimeSettings.copy().referenceTime(System.currentTimeMillis()).build();
    }

    private static ExpressionContext toExpressionContext(final DateTimeSettings dateTimeSettings) {
        return ExpressionContext.builder().dateTimeSettings(dateTimeSettings).build();
    }

    // The time zone of the query, for the datetime to be in, or UTC if it isn't known, as a date term with an offset
    // can be read without it.
    private static ZoneId zoneOf(final DateTimeSettings dateTimeSettings) {
        try {
            return UserTimeZoneUtil.getZoneId(dateTimeSettings);
        } catch (final DateTimeException e) {
            return ZoneOffset.UTC;
        }
    }


    // --------------------------------------------------------------------------------


    /// The functions of the current time, such as `day()`, by which a date term in a query is found until the grammar
    /// reads queries.
    public enum DatePoint {
        NOW("now()"),
        SECOND("second()"),
        MINUTE("minute()"),
        HOUR("hour()"),
        DAY("day()"),
        WEEK("week()"),
        MONTH("month()"),
        YEAR("year()");

        private final String function;

        DatePoint(final String function) {
            this.function = function;
        }

        /// @return The function as it is written, such as `day()`.
        public String getFunction() {
            return function;
        }
    }
}
