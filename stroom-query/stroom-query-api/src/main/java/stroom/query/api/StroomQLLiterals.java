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

package stroom.query.api;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/// The literals of StroomQL that the value of a term is saved as, as `'text'`, `10`, `1h`, `P1M`,
/// `datetime('2024-01-01T00:00:00Z')`, `now() - 1d`, or a list of them in brackets, as `('a', 'b')` for `in`. This
/// only splits and unquotes them, for what reads the value as plain text, in the browser as well as on the server;
/// the grammar of StroomQL reads them.
public final class StroomQLLiterals {

    private static final String TRIPLE_QUOTE = "\"\"\"";
    // The units of a duration, the largest first, as a literal has them, and each with its nanoseconds.
    private static final List<String> DURATION_UNITS = List.of("w", "d", "h", "m", "s", "ms", "us", "ns");
    private static final long[] UNIT_NANOS = {
            604_800_000_000_000L, 86_400_000_000_000L, 3_600_000_000_000L, 60_000_000_000L, 1_000_000_000L,
            1_000_000L, 1_000L, 1L};
    // The parts of a period, in the order that a literal has them.
    private static final String PERIOD_PARTS = "YMWD";
    // The longest duration, in nanoseconds: the most whole seconds of 64 bits and 999,999,999 nanoseconds.
    private static final BigInteger MAX_DURATION_NANOS = new BigInteger("9223372036854775807999999999");
    private static final long DAYS_PER_WEEK = 7L;
    private static final long MONTHS_PER_YEAR = 12L;

    private StroomQLLiterals() {
        // Utility class.
    }

    /// Writes text as a literal, in single quotes.
    ///
    /// @param text The text.
    /// @return The literal.
    public static String quote(final String text) {
        final StringBuilder sb = new StringBuilder("'");
        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '\'' -> sb.append("\\'");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        return sb.append('\'').toString();
    }

    /// Writes the value of a parameter, as `${x}` is replaced by, into an expression, as StroomQL would read it if it
    /// were written there: a number, `true` or `false`, or a duration or period, as it is, and anything else as text,
    /// in quotes, so that a value such as `prod` is text and not the name of a field. One that is shaped as a
    /// literal but that StroomQL would refuse, as a whole number too large for a long, `1.5h`, `1M` or `P1DT2H`, is
    /// text, and one that is already text in quotes, as `'prod'`, is as it is. A date and a datetime have no literal,
    /// so a value with the shape of one is text too, and is written inside its constructor: `date(${p})` is
    /// `date('2024-01-01')`.
    ///
    /// @param value The value of the parameter.
    /// @return The literal.
    public static String ofParameter(final String value) {
        return isNonTextLiteral(value) || isTextLiteral(value)
                ? value
                : quote(value);
    }

    // Whether text is a literal of StroomQL that isn't text, which StroomQL would read: a number (with an optional
    // sign), a boolean, or a duration or period (with an optional sign).
    private static boolean isNonTextLiteral(final String value) {
        if (value == null || value.isEmpty()) {
            return false;
        } else if ("true".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value)) {
            return true;
        }
        final int start = value.charAt(0) == '-' || value.charAt(0) == '+'
                ? 1
                : 0;
        if (isNumber(value, start)) {
            return isNumberInRange(value, start);
        }
        return isDuration(value, start) && isDurationInRange(value, start)
               || isPeriod(value, start) && isPeriodInRange(value, start);
    }

    // Whether text is one whole literal of text in single quotes, as `'prod'` or `'it\'s'`.
    static boolean isTextLiteral(final String value) {
        if (value == null
            || value.length() < 2
            || value.charAt(0) != '\''
            || value.charAt(value.length() - 1) != '\'') {
            return false;
        }
        int i = 1;
        while (i < value.length() - 1) {
            final char c = value.charAt(i);
            if (c == '\'' || c == '\n' || c == '\r') {
                return false;
            } else if (c == '\\') {
                if (i + 1 >= value.length() - 1) {
                    return false;
                }
                final char escaped = value.charAt(i + 1);
                if (escaped == 'u') {
                    for (int j = i + 2; j < i + 6; j++) {
                        if (j >= value.length() - 1 || !isDigit(value, j, true)) {
                            return false;
                        }
                    }
                    i += 6;
                } else if ("\\'\"nrt".indexOf(escaped) >= 0) {
                    i += 2;
                } else {
                    return false;
                }
            } else {
                i++;
            }
        }
        return true;
    }

    // Whether a number that is shaped as one is one that StroomQL reads: a whole number in the range of a long, or
    // one with a point or an exponent that a double can hold.
    static boolean isNumberInRange(final String value, final int start) {
        final String sign = value.charAt(0) == '-'
                ? "-"
                : "";
        final String digits = value.substring(start).replace("_", "");
        if (digits.startsWith("0x")) {
            return fitsLong(new BigInteger(sign + digits.substring(2), 16));
        } else if (digits.indexOf('.') < 0 && digits.indexOf('e') < 0 && digits.indexOf('E') < 0) {
            return fitsLong(new BigInteger(sign + digits));
        }
        final double number = Double.parseDouble(digits);
        if (Double.isInfinite(number) || Double.isNaN(number)) {
            return false;
        }
        // A number that isn't zero, too small for a double, is refused too.
        return number != 0 || !hasNonZeroDigit(digits);
    }

    private static boolean fitsLong(final BigInteger number) {
        return number.compareTo(BigInteger.valueOf(Long.MIN_VALUE)) >= 0
               && number.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) <= 0;
    }

    // Whether the digits before any exponent have one that isn't zero.
    private static boolean hasNonZeroDigit(final String number) {
        for (int i = 0; i < number.length(); i++) {
            final char c = number.charAt(i);
            if (c == 'e' || c == 'E') {
                return false;
            } else if (c >= '1' && c <= '9') {
                return true;
            }
        }
        return false;
    }

    // Whether a duration that is shaped as one is one that StroomQL reads, as its reader works it out: at most whole
    // seconds in 64 bits and the nanoseconds of a second beside them, which is about 292 billion years.
    static boolean isDurationInRange(final String value, final int start) {
        BigInteger totalNanos = BigInteger.ZERO;
        int i = start;
        while (i < value.length()) {
            final int numberStart = i;
            while (i < value.length() && (isDigit(value, i, false) || value.charAt(i) == '_')) {
                i++;
            }
            final BigInteger amount = new BigInteger(value.substring(numberStart, i).replace("_", ""));
            final String unit = unit(value, i);
            i += unit.length();
            totalNanos = totalNanos.add(amount.multiply(BigInteger.valueOf(UNIT_NANOS[DURATION_UNITS.indexOf(unit)])));
        }
        return totalNanos.compareTo(MAX_DURATION_NANOS) <= 0;
    }

    // Whether a period that is shaped as one is one that StroomQL reads: its months, with a year as 12, and its
    // days, with a week as 7, each fit an int.
    static boolean isPeriodInRange(final String value, final int start) {
        BigInteger months = BigInteger.ZERO;
        BigInteger days = BigInteger.ZERO;
        int i = start + 1;
        while (i < value.length()) {
            final int numberStart = i;
            while (i < value.length() && (isDigit(value, i, false) || value.charAt(i) == '_')) {
                i++;
            }
            final BigInteger amount = new BigInteger(value.substring(numberStart, i).replace("_", ""));
            switch (value.charAt(i)) {
                case 'Y' -> months = months.add(amount.multiply(BigInteger.valueOf(MONTHS_PER_YEAR)));
                case 'M' -> months = months.add(amount);
                case 'W' -> days = days.add(amount.multiply(BigInteger.valueOf(DAYS_PER_WEEK)));
                default -> days = days.add(amount);
            }
            i++;
        }
        final BigInteger maxInt = BigInteger.valueOf(Integer.MAX_VALUE);
        return months.compareTo(maxInt) <= 0 && days.compareTo(maxInt) <= 0;
    }

    // Whether a date or datetime that is shaped as one is a day and time that there are: a month of the year, a
    // day of the month, in the years 1 to 9999, a time of the day, and an offset of at most 18 hours.
    static boolean isRealDate(final String value) {
        final int year = Integer.parseInt(value.substring(0, 4));
        final int month = Integer.parseInt(value.substring(5, 7));
        final int day = Integer.parseInt(value.substring(8, 10));
        if (year < 1 || month < 1 || month > 12 || day < 1 || day > daysInMonth(year, month)) {
            return false;
        } else if (value.length() == 10) {
            return true;
        }
        final int hour = Integer.parseInt(value.substring(11, 13));
        final int minute = Integer.parseInt(value.substring(14, 16));
        int i = 16;
        int second = 0;
        if (charAt(value, i, ':')) {
            second = Integer.parseInt(value.substring(i + 1, i + 3));
            i += 3;
            if (charAt(value, i, '.')) {
                i++;
                while (isDigit(value, i, false)) {
                    i++;
                }
            }
        }
        if (minute > 59 || second > 59 || hour > 23) {
            return false;
        }
        if (charAt(value, i, '+') || charAt(value, i, '-')) {
            final int offsetHours = Integer.parseInt(value.substring(i + 1, i + 3));
            final int offsetMinutes = i + 3 < value.length()
                    ? Integer.parseInt(value.substring(value.length() - 2))
                    : 0;
            return offsetHours < 18 && offsetMinutes <= 59 || offsetHours == 18 && offsetMinutes == 0;
        }
        return true;
    }

    private static int daysInMonth(final int year, final int month) {
        return switch (month) {
            case 2 -> year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
                    ? 29
                    : 28;
            case 4, 6, 9, 11 -> 30;
            default -> 31;
        };
    }

    // A long, as 5, 1_000 or 0x1F, or a double, as 1.5, .5 or 1e3, to the end of the text.
    static boolean isNumber(final String text, final int start) {
        if (text.startsWith("0x", start)) {
            final int end = digits(text, start + 2, true);
            return end > start + 2 && end == text.length();
        }
        int i = start;
        final boolean whole;
        if (i < text.length() && text.charAt(i) == '.') {
            whole = false;
        } else {
            i = integer(text, i);
            if (i < 0) {
                return false;
            }
            whole = true;
        }
        if (i < text.length() && text.charAt(i) == '.') {
            i = digits(text, i + 1, false);
            if (i < 0) {
                return false;
            }
        } else if (!whole) {
            return false;
        }
        if (i < text.length() && (text.charAt(i) == 'e' || text.charAt(i) == 'E')) {
            i++;
            if (i < text.length() && (text.charAt(i) == '+' || text.charAt(i) == '-')) {
                i++;
            }
            i = digits(text, i, false);
            if (i < 0) {
                return false;
            }
        }
        return i == text.length();
    }

    // A literal of a duration, as 90m or 1h30m, to the end of the text: whole numbers and units in lower case, the
    // largest unit first and each once.
    static boolean isDuration(final String text, final int start) {
        int i = start;
        int lastUnit = -1;
        while (i < text.length()) {
            i = integer(text, i);
            if (i < 0) {
                return false;
            }
            final String unit = unit(text, i);
            if (unit == null || DURATION_UNITS.indexOf(unit) <= lastUnit) {
                return false;
            }
            lastUnit = DURATION_UNITS.indexOf(unit);
            i += unit.length();
        }
        return i > start;
    }

    // A literal of a period, as P1M or P1Y2M3D, to the end of the text: P, and whole numbers with the parts Y, M, W
    // and D in upper case, in that order and each once.
    static boolean isPeriod(final String text, final int start) {
        if (!charAt(text, start, 'P')) {
            return false;
        }
        int i = start + 1;
        int lastPart = -1;
        while (i < text.length()) {
            i = integer(text, i);
            if (i < 0 || i >= text.length()) {
                return false;
            }
            final int part = PERIOD_PARTS.indexOf(text.charAt(i));
            if (part <= lastPart) {
                return false;
            }
            lastPart = part;
            i++;
        }
        return lastPart >= 0;
    }

    // The unit of a duration at a place in text, the longest that is there, so that `ms` isn't read as `m`, or null
    // if there is none.
    private static String unit(final String text, final int start) {
        String found = null;
        for (final String unit : DURATION_UNITS) {
            if (text.startsWith(unit, start) && (found == null || unit.length() > found.length())) {
                found = unit;
            }
        }
        return found;
    }

    // A date, as 2024-01-01, or a datetime, as 2024-01-01T10:00, 2024-01-01T10:00:00.5Z or 2024-01-01T10:00+01:00.
    static boolean isDate(final String text) {
        if (!(digitsAt(text, 0, 4) && charAt(text, 4, '-') && digitsAt(text, 5, 2) && charAt(text, 7, '-')
              && digitsAt(text, 8, 2))) {
            return false;
        } else if (text.length() == 10) {
            return true;
        } else if (!(charAt(text, 10, 'T') && digitsAt(text, 11, 2) && charAt(text, 13, ':')
                     && digitsAt(text, 14, 2))) {
            return false;
        }
        int i = 16;
        if (charAt(text, i, ':')) {
            if (!digitsAt(text, i + 1, 2)) {
                return false;
            }
            i += 3;
            if (charAt(text, i, '.')) {
                final int end = digits(text, i + 1, false);
                if (end < 0 || text.substring(i + 1, end).contains("_")) {
                    return false;
                }
                i = end;
            }
        }
        if (i == text.length()) {
            return true;
        } else if (charAt(text, i, 'Z')) {
            return i + 1 == text.length();
        } else if (charAt(text, i, '+') || charAt(text, i, '-')) {
            if (!digitsAt(text, i + 1, 2)) {
                return false;
            }
            i += 3;
            if (charAt(text, i, ':')) {
                i++;
            }
            return i == text.length() || digitsAt(text, i, 2) && i + 2 == text.length();
        }
        return false;
    }

    // The end of an integer, as 0, 5 or 1_000, from a place in text, or -1 if there is none there.
    private static int integer(final String text, final int start) {
        if (charAt(text, start, '0')) {
            return start + 1;
        } else if (start < text.length() && text.charAt(start) >= '1' && text.charAt(start) <= '9') {
            return digits(text, start, false);
        }
        return -1;
    }

    // The end of digits, with a single _ between any two, from a place in text, or -1 if there is no digit there.
    private static int digits(final String text, final int start, final boolean hex) {
        int i = start;
        if (!isDigit(text, i, hex)) {
            return -1;
        }
        i++;
        while (i < text.length()) {
            if (isDigit(text, i, hex)) {
                i++;
            } else if (text.charAt(i) == '_' && isDigit(text, i + 1, hex)) {
                i += 2;
            } else {
                break;
            }
        }
        return i;
    }

    private static boolean digitsAt(final String text, final int start, final int count) {
        for (int i = start; i < start + count; i++) {
            if (!isDigit(text, i, false)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isDigit(final String text, final int i, final boolean hex) {
        if (i >= text.length()) {
            return false;
        }
        final char c = text.charAt(i);
        return c >= '0' && c <= '9' || hex && (c >= 'a' && c <= 'f' || c >= 'A' && c <= 'F');
    }

    private static boolean charAt(final String text, final int i, final char c) {
        return i < text.length() && text.charAt(i) == c;
    }

    /// Writes values as a list, in brackets, as `('a', 'b')`.
    ///
    /// @param literals The literals of the values.
    /// @return The list.
    public static String list(final List<String> literals) {
        return "(" + String.join(", ", literals) + ")";
    }

    /// Gives the values of a literal: each of a list, or the one value.
    ///
    /// @param literal The literal.
    /// @return The literals of the values.
    public static List<String> values(final String literal) {
        final String trimmed = literal.trim();
        if (!trimmed.startsWith("(") || !trimmed.endsWith(")")) {
            return List.of(trimmed);
        }
        final List<String> values = new ArrayList<>();
        final String inner = trimmed.substring(1, trimmed.length() - 1);
        int depth = 0;
        char quote = 0;
        int start = 0;
        for (int i = 0; i < inner.length(); i++) {
            final char c = inner.charAt(i);
            if (quote != 0) {
                if (c == '\\') {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (c == ',' && depth == 0) {
                values.add(inner.substring(start, i).trim());
                start = i + 1;
            }
        }
        final String last = inner.substring(start).trim();
        if (!last.isEmpty() || !values.isEmpty()) {
            values.add(last);
        }
        return values;
    }

    /// Whether a literal of one value is text, in quotes.
    ///
    /// @param literal The literal of one value.
    /// @return Whether it is text.
    public static boolean isText(final String literal) {
        final String trimmed = literal.trim();
        return trimmed.length() >= 2
               && (trimmed.charAt(0) == '\'' || trimmed.charAt(0) == '"')
               && trimmed.charAt(trimmed.length() - 1) == trimmed.charAt(0);
    }

    /// Gives a literal with each of its values changed: one value, or each of a list. A value can become more than
    /// one, or none, in which case the literal is a list.
    ///
    /// @param literal The literal.
    /// @param change  Gives the literals that a value, as a literal, becomes.
    /// @return The changed literal.
    public static String mapValues(final String literal, final Function<String, List<String>> change) {
        final String trimmed = literal.trim();
        final boolean isList = trimmed.startsWith("(") && trimmed.endsWith(")");
        final List<String> changed = new ArrayList<>();
        for (final String value : values(trimmed)) {
            changed.addAll(change.apply(value));
        }
        return !isList && changed.size() == 1
                ? changed.get(0)
                : list(changed);
    }

    /// Gives the plain text of a literal: text without its quotes, and anything else as it is written. Text in
    /// triple quotes is as it is written, and an escape that isn't one is kept as it is written.
    ///
    /// @param literal The literal of one value.
    /// @return The plain text.
    public static String text(final String literal) {
        final String trimmed = literal.trim();
        if (trimmed.startsWith(TRIPLE_QUOTE) && trimmed.length() >= 6) {
            // Quotes straight after the closing three are part of the text, as the grammar reads it.
            final int close = trimmed.indexOf(TRIPLE_QUOTE, 3);
            if (close != -1) {
                return trimmed.substring(3, close) + trimmed.substring(close + 3);
            }
        }
        if (trimmed.length() < 2) {
            return trimmed;
        }
        final char first = trimmed.charAt(0);
        if ((first != '\'' && first != '"') || trimmed.charAt(trimmed.length() - 1) != first) {
            return trimmed;
        }
        final StringBuilder sb = new StringBuilder();
        for (int i = 1; i < trimmed.length() - 1; i++) {
            final char c = trimmed.charAt(i);
            if (c == '\\' && i + 1 < trimmed.length() - 1) {
                i++;
                final char escaped = trimmed.charAt(i);
                switch (escaped) {
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'u' -> {
                        final int code = hex(trimmed, i + 1, trimmed.length() - 1);
                        if (code == -1) {
                            sb.append('\\').append(escaped);
                        } else {
                            sb.append((char) code);
                            i += 4;
                        }
                    }
                    default -> sb.append(escaped);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    // The value of the four hex digits at a place in text, before an end, or -1 if there aren't four.
    private static int hex(final String text, final int start, final int end) {
        if (start + 4 > end) {
            return -1;
        }
        int code = 0;
        for (int i = start; i < start + 4; i++) {
            final int digit = Character.digit(text.charAt(i), 16);
            if (digit == -1) {
                return -1;
            }
            code = code * 16 + digit;
        }
        return code;
    }
}
