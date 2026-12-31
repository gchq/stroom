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

package stroom.dashboard.shared;

import stroom.util.shared.NullSafe;

import java.util.Objects;

/// Checks the value of a dashboard text input against its [TextInputFormat].
///
/// This class is shared with the GWT UI so only uses [String#matches(String)] for
/// regular expressions. GWT emulates that method and, as in Java, it must match the
/// whole string.
public final class TextInputValidator {

    private static final String NUMBER_REGEX = "[+-]?(\\d+(\\.\\d*)?|\\.\\d+)([eE][+-]?\\d+)?";

    // An absolute ISO 8601 date-time, with optional seconds, fraction and offset, e.g.
    // 2026-01-31T13:45:00.000Z or 2026-01-31T13:45:00.000+10:00. An offset can also have no colon, as
    // the formatDate() function writes it, e.g. +1000, or no minutes, e.g. +10
    private static final String ISO_DATE_TIME_REGEX =
            "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}(:\\d{2}(\\.\\d{1,9})?)?(Z|[+-]\\d{2}(:?\\d{2})?)?";

    // Anything that starts with a call of a function, as now() - 1d, today(), startOfDay(today() - P1D),
    // floor(now(), 1h) or addPeriod(now(), -P1M, 'UTC'). The language of expressions is the server's to read, so
    // the rest is left to it, which answers a mistake with its own message. A copy of its rules here would refuse
    // what it takes.
    private static final String FUNCTION_CALL_REGEX = "[A-Za-z_][A-Za-z0-9_]*\\s*\\([\\s\\S]*";

    // One or more signed durations or periods after an absolute date-time, e.g. -1d, + 2h30m, - P1M. A duration
    // is whole numbers and units in lower case, each unit once and the largest first, and a period is P and whole
    // numbers with the parts Y, M, W and D in upper case, in that order.
    private static final String DURATION_REGEX =
            "(?=\\d)(\\d+w)?(\\d+d)?(\\d+h)?(\\d+m)?(\\d+s)?(\\d+ms)?(\\d+us)?(\\d+ns)?";
    private static final String PERIOD_REGEX = "P(?=\\d)(\\d+Y)?(\\d+M)?(\\d+W)?(\\d+D)?";
    private static final String DURATIONS_REGEX =
            "(\\s*[+-]\\s*(" + DURATION_REGEX + "|" + PERIOD_REGEX + "))*";

    private static final String DATE_TIME_REGEX = "\\s*("
                                                  + ISO_DATE_TIME_REGEX
                                                  + DURATIONS_REGEX
                                                  + "|"
                                                  + FUNCTION_CALL_REGEX
                                                  + ")\\s*";

    private TextInputValidator() {
        // Static utility class.
    }

    /// Tests whether a text input value conforms to a format.
    ///
    /// A blank value is always valid, as an empty text input produces no parameter.
    ///
    /// @param format  The format to test against. `null` is treated as [TextInputFormat#TEXT].
    /// @param pattern The regular expression to match when `format` is [TextInputFormat#PATTERN].
    ///                It must match the whole value. Ignored for other formats.
    /// @param value   The value entered by the user.
    /// @return `true` if `value` conforms to `format`. Always `false` for
    /// [TextInputFormat#PATTERN] when `pattern` is blank or not a valid regular expression.
    public static boolean isValid(final TextInputFormat format,
                                  final String pattern,
                                  final String value) {
        if (NullSafe.isBlankString(value)) {
            return true;
        }
        final String trimmed = value.trim();
        final TextInputFormat nonNullFormat = Objects.requireNonNullElse(format, TextInputFormat.TEXT);
        return switch (nonNullFormat) {
            case TEXT -> true;
            case NUMBER -> trimmed.matches(NUMBER_REGEX);
            case DATE_TIME -> isValidDateTime(trimmed);
            case PATTERN -> matchesPattern(pattern, trimmed);
        };
    }

    /// Says what is wrong with a text input value, for the user, as [#isValid] judges it.
    ///
    /// @param format  The format to test against. `null` is treated as [TextInputFormat#TEXT].
    /// @param pattern The regular expression to match when `format` is [TextInputFormat#PATTERN].
    /// @param value   The value entered by the user.
    /// @return What is wrong with `value`, e.g. `Must be a number`, or `null` if it conforms.
    public static String getInvalidReason(final TextInputFormat format,
                                          final String pattern,
                                          final String value) {
        if (isValid(format, pattern, value)) {
            return null;
        }
        return switch (Objects.requireNonNullElse(format, TextInputFormat.TEXT)) {
            case NUMBER -> "Must be a number";
            case DATE_TIME -> "Must be a date and time, e.g. 2026-01-31T13:45:00.000Z, "
                              + "or an expression such as now()-1d";
            case PATTERN -> isValidPattern(pattern)
                    ? "Must match the pattern " + pattern
                    : "The pattern in the settings isn't a valid regular expression";
            // Any text is valid
            case TEXT -> null;
        };
    }

    /// Tests whether a string is a usable regular expression for [TextInputFormat#PATTERN].
    ///
    /// @param pattern The regular expression to test.
    /// @return `true` if `pattern` is non-blank and compiles.
    public static boolean isValidPattern(final String pattern) {
        if (NullSafe.isBlankString(pattern)) {
            return false;
        }
        try {
            //noinspection ResultOfMethodCallIgnored // Called only to compile the pattern
            "".matches(pattern);
            return true;
        } catch (final RuntimeException e) {
            return false;
        }
    }

    /// Tests whether a value is an absolute ISO 8601 date-time, which can have durations and periods added to it,
    /// or starts with a call of a function, e.g. `now()-1d`, `today()` or `startOfDay(today() - P1D)`. What
    /// follows the name of a function is not checked here, as the server reads it and says what is wrong with it.
    ///
    /// @param value The value to test.
    /// @return `true` if `value` is a date-time, or may be an expression that gives one.
    static boolean isValidDateTime(final String value) {
        return value != null && value.matches(DATE_TIME_REGEX);
    }

    private static boolean matchesPattern(final String pattern, final String value) {
        if (!isValidPattern(pattern)) {
            return false;
        }
        return value.matches(pattern);
    }
}
