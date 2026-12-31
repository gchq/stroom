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

import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.FieldType;

import java.util.ArrayList;
import java.util.List;

/// The value of a term as it is typed in the boxes of an editor of terms, written as a literal of StroomQL of the
/// type of the term's field, and the literal shown again in the boxes. The browser writes it, so that saving a term
/// waits for nothing; the grammar of StroomQL reads it on the server.
///
/// A box holds one value, or the values of `in`, separated by commas. A value in single or double quotes is its
/// text, so that a value of `in` can have a comma in it, as `'a, b', c`. A parameter alone, as `${n}`, is kept,
/// for the server to read as the type of the field when the parameters are written in.
public final class TermLiterals {

    private static final String EXACT = "Now exact: ";
    private static final String DATETIME_OPEN = "datetime('";
    private static final String DATE_OPEN = "date('";
    private static final String CONSTRUCTOR_CLOSE = "')";
    private static final int DAY_LENGTH = 10;
    private static final String OTHERS = "use contains, starts with or ends with, which ignore case, or matches regex";

    private TermLiterals() {
        // Utility class.
    }

    /// Writes what is typed in the boxes of a term as a literal of the type of its field.
    ///
    /// @param type      The type of the field, or null if it isn't known.
    /// @param condition The condition.
    /// @param boxes     The text of each box: one, or two for `between`.
    /// @return The literal, or null if the condition takes no value or nothing is typed.
    /// @throws IllegalArgumentException If what is typed can't be read as the type, with the reason.
    public static String write(final FieldType type, final Condition condition, final List<String> boxes) {
        return write(type, condition, boxes, true);
    }

    /// Writes what is typed in the boxes of a term as a literal of the type of its field, with a value that is a
    /// parameter, as `${x}`, taken as one only if the term takes parameters.
    ///
    /// @param type        The type of the field, or null if it isn't known.
    /// @param condition   The condition.
    /// @param boxes       The text of each box: one, or two for `between`.
    /// @param takesParams False if a `${x}` typed is text, as in a term that StroomQL wrote, whose text is as it is
    ///                    written.
    /// @return The literal, or null if the condition takes no value or nothing is typed.
    /// @throws IllegalArgumentException If what is typed can't be read as the type, with the reason.
    public static String write(final FieldType type,
                               final Condition condition,
                               final List<String> boxes,
                               final boolean takesParams) {
        if (condition == null || !takesValue(condition)) {
            return null;
        }
        final List<String> values = new ArrayList<>();
        for (final String box : boxes) {
            if (Condition.IN.equals(condition)) {
                values.addAll(split(box));
            } else if (box != null && !box.trim().isEmpty()) {
                values.add(box.trim());
            }
        }
        if (values.isEmpty()) {
            return null;
        }
        final List<String> literals = new ArrayList<>();
        for (final String typed : values) {
            // Text, in quotes, where the term takes no parameters
            final String value = !takesParams && isParameter(typed)
                    ? StroomQLLiterals.quote(typed)
                    : typed;
            literals.add(isText(condition)
                    ? text(value)
                    : one(type, value));
        }
        if (Condition.BETWEEN.equals(condition)) {
            if (literals.size() != 2) {
                throw new IllegalArgumentException("Must have a value to start from and one to end at");
            }
            return StroomQLLiterals.list(literals);
        } else if (Condition.IN.equals(condition)) {
            return StroomQLLiterals.list(literals);
        }
        return literals.get(0);
    }

    /// Gives the reason that what is typed in the boxes of a term can't be read as the type of its field.
    ///
    /// @param type      The type of the field, or null if it isn't known.
    /// @param condition The condition.
    /// @param boxes     The text of each box.
    /// @return The reason, or null if it can be read.
    public static String reason(final FieldType type, final Condition condition, final List<String> boxes) {
        try {
            write(type, condition, boxes);
            return null;
        } catch (final IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    /// Gives the text of the boxes that show a literal: one for a single value, one for the values of `in`,
    /// separated by commas, and two for `between`. A value of text that would be read otherwise if it were shown as
    /// it is, as one with a comma in it in `in`, is shown in quotes.
    ///
    /// @param condition The condition.
    /// @param literal   The literal.
    /// @return The text of each box.
    public static List<String> boxes(final Condition condition, final String literal) {
        final List<String> shown = new ArrayList<>();
        for (final String value : StroomQLLiterals.values(literal)) {
            shown.add(shown(value, Condition.IN.equals(condition)));
        }
        return Condition.IN.equals(condition)
                ? List.of(String.join(", ", shown))
                : shown;
    }

    /// Splits the text of the box of `in` into its values, at the commas that aren't in quotes, each trimmed, a
    /// value in quotes being kept in them, and blank ones left out.
    ///
    /// @param text The text, or null.
    /// @return The values.
    public static List<String> split(final String text) {
        final List<String> values = new ArrayList<>();
        if (text == null) {
            return values;
        }
        char quote = 0;
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);
            if (quote != 0) {
                if (c == '\\') {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                }
            } else if ((c == '\'' || c == '"') && text.substring(start, i).trim().isEmpty()) {
                quote = c;
            } else if (c == ',') {
                add(values, text.substring(start, i));
                start = i + 1;
            }
        }
        add(values, text.substring(start));
        return values;
    }

    /// Gives the text of a value of the box of `in`, as [#split] gives it: without its quotes if it is in them.
    ///
    /// @param value The value.
    /// @return Its text.
    public static String textOf(final String value) {
        return unquoted(value);
    }

    /// Gives a value as the box of `in` shows it among others: in quotes if it would be read otherwise, as one with
    /// a comma or a quote in it, else as it is.
    ///
    /// @param text The text of the value.
    /// @return The value as the box shows it.
    public static String shownInList(final String text) {
        return isQuoted(text) || text.indexOf(',') >= 0 || !text.equals(text.trim())
                ? StroomQLLiterals.quote(text)
                : text;
    }

    /// Gives a note on what an old term means once its value is edited and it is typed, as an untyped `=` had
    /// wildcards and ignored case, and a typed one is exact.
    ///
    /// @param type      The type of the field, or null if it isn't known.
    /// @param condition The condition.
    /// @param boxes     The text of each box.
    /// @return The note, or null if the term means what it did.
    public static String noteForOldTerm(final FieldType type, final Condition condition, final List<String> boxes) {
        if (!(Condition.EQUALS.equals(condition)
              || Condition.NOT_EQUALS.equals(condition)
              || Condition.IN.equals(condition))
            || !isTextType(type)) {
            return null;
        }
        boolean wildcard = false;
        boolean letter = false;
        for (final String box : boxes) {
            if (box != null) {
                for (int i = 0; i < box.length(); i++) {
                    final char c = box.charAt(i);
                    wildcard |= c == '*' || c == '?';
                    letter |= Character.isLetter(c);
                }
            }
        }
        if (wildcard) {
            return EXACT + "* and ? are characters, not wildcards, and case matters; " + OTHERS;
        } else if (letter) {
            return EXACT + "case matters; " + OTHERS;
        }
        return null;
    }

    // Whether a condition takes a value typed in a box, rather than none, a document or a user.
    private static boolean takesValue(final Condition condition) {
        return switch (condition) {
            case IS_NULL, IS_NOT_NULL, IN_DICTIONARY, IN_FOLDER, IS_DOC_REF, IS_NOT_DOC_REF, OF_DOC_REF, IS_USER_REF,
                 IS_NOT_USER_REF, USER_HAS_PERM, USER_HAS_OWNER, USER_HAS_DELETE, USER_HAS_EDIT, USER_HAS_VIEW,
                 USER_HAS_USE -> false;
            default -> true;
        };
    }

    // Whether a condition compares text whatever the type of the field, as contains and has do.
    private static boolean isText(final Condition condition) {
        return switch (condition) {
            case CONTAINS, CONTAINS_CASE_SENSITIVE, STARTS_WITH, STARTS_WITH_CASE_SENSITIVE, ENDS_WITH,
                 ENDS_WITH_CASE_SENSITIVE, MATCHES_REGEX, MATCHES_REGEX_CASE_SENSITIVE, WORD_BOUNDARY, HAS,
                 HAS_CASE_SENSITIVE -> true;
            default -> false;
        };
    }

    private static boolean isTextType(final FieldType type) {
        return type == null
               || type == FieldType.TEXT
               || type == FieldType.KEYWORD
               || type == FieldType.ANY;
    }

    // A value written as text: a parameter alone kept, else in quotes.
    private static String text(final String value) {
        return isParameter(value)
                ? value
                : StroomQLLiterals.quote(unquoted(value));
    }

    // A value written as the type of a field.
    private static String one(final FieldType type, final String value) {
        if (isParameter(value)) {
            return value;
        }
        final String text = unquoted(value);
        if (type == null || type == FieldType.ANY) {
            return isQuoted(value)
                    ? StroomQLLiterals.quote(text)
                    : StroomQLLiterals.ofParameter(text);
        }
        switch (type) {
            case TEXT, KEYWORD, DOC_REF, USER_REF, DENSE_VECTOR, NESTED -> {
                return StroomQLLiterals.quote(text);
            }
            case IPV4_ADDRESS -> {
                // Written as text, as there is no literal of an IP address, but read by the server as one
                if (!isIpAddressOrNetwork(text.trim())) {
                    throw new IllegalArgumentException("Must be an IP address, as 10.0.0.1, or a network, as "
                                                       + "10.0.0.0/8");
                }
                return StroomQLLiterals.quote(text);
            }
            default -> {
                // Any other type
            }
        }
        if (text.contains("${")) {
            throw new IllegalArgumentException("A parameter in a value of " + article(type) + " must be the whole "
                                               + "value, as ${n}");
        }
        final int start = text.startsWith("-") || text.startsWith("+")
                ? 1
                : 0;
        return switch (type) {
            case ID, INTEGER, LONG -> {
                if (!StroomQLLiterals.isNumber(text, start)
                    || !isWhole(text, start)
                    || !StroomQLLiterals.isNumberInRange(text, start)) {
                    throw new IllegalArgumentException("Must be a whole number, as 10");
                }
                yield text;
            }
            case FLOAT, DOUBLE, DECIMAL -> {
                if (!StroomQLLiterals.isNumber(text, start)
                    || type != FieldType.DECIMAL && !StroomQLLiterals.isNumberInRange(text, start)) {
                    throw new IllegalArgumentException("Must be a number, as 1.5");
                }
                yield text;
            }
            case BOOLEAN -> {
                if (!"true".equalsIgnoreCase(text) && !"false".equalsIgnoreCase(text)) {
                    throw new IllegalArgumentException("Must be true or false");
                }
                yield text.toLowerCase();
            }
            case DATE -> {
                // There is no literal of a date or a datetime, so each is written inside its constructor. A date
                // against a field of datetimes is the start of that day.
                if (isDateTime(text)) {
                    yield DATETIME_OPEN + text + CONSTRUCTOR_CLOSE;
                } else if (isDay(text)) {
                    yield DATE_OPEN + text + CONSTRUCTOR_CLOSE;
                } else if (!isExpression(text)) {
                    throw new IllegalArgumentException("Must be a date and time, as 2024-01-01T00:00:00Z, or an "
                                                       + "expression, as now() - P1D");
                }
                yield text;
            }
            case DAY -> {
                if (isDay(text)) {
                    yield DATE_OPEN + text + CONSTRUCTOR_CLOSE;
                } else if (!isExpression(text)) {
                    throw new IllegalArgumentException("Must be a date, as 2024-01-01, or an expression, as "
                                                       + "date(now()) - P1D");
                }
                yield text;
            }
            case DURATION -> {
                if (!StroomQLLiterals.isDuration(text, start)
                    || !StroomQLLiterals.isDurationInRange(text, start)) {
                    throw new IllegalArgumentException("Must be a duration, as 1h30m, 90s or 2d");
                }
                yield text;
            }
            default -> StroomQLLiterals.quote(text);
        };
    }

    // Whether a number has no point or exponent, a hex number being whole.
    private static boolean isWhole(final String text, final int start) {
        return text.startsWith("0x", start)
               || text.indexOf('.') < 0 && text.indexOf('e') < 0 && text.indexOf('E') < 0;
    }

    // Whether text is a date with no time, as 2024-01-01, that the calendar has.
    private static boolean isDay(final String text) {
        return text.length() == DAY_LENGTH && StroomQLLiterals.isDate(text) && StroomQLLiterals.isRealDate(text);
    }

    // Whether text is a datetime, as 2024-01-01T00:00:00Z, that there is.
    private static boolean isDateTime(final String text) {
        return text.length() > DAY_LENGTH && StroomQLLiterals.isDate(text) && StroomQLLiterals.isRealDate(text);
    }

    // The text inside a constructor of constant text, as date('2024-01-01') has, or null if a value is not one.
    private static String constructed(final String value) {
        for (final String open : List.of(DATETIME_OPEN, DATE_OPEN)) {
            if (value.startsWith(open) && value.endsWith(CONSTRUCTOR_CLOSE)) {
                final String text = value.substring(open.length(), value.length() - CONSTRUCTOR_CLOSE.length());
                if (StroomQLLiterals.isDate(text)) {
                    return text;
                }
            }
        }
        return null;
    }

    // Whether text is an IPv4 or IPv6 address, as the server reads one, or a network of them in CIDR notation, as
    // 10.0.0.0/8.
    private static boolean isIpAddressOrNetwork(final String text) {
        final int slash = text.indexOf('/');
        if (slash < 0) {
            return isIpAddress(text);
        }
        final String address = text.substring(0, slash).trim();
        final String bits = text.substring(slash + 1).trim();
        if (!isIpAddress(address) || bits.isEmpty() || bits.length() > 3 || !isDigits(bits)) {
            return false;
        }
        final int maxBits = address.indexOf(':') < 0
                ? 32
                : 128;
        return Integer.parseInt(bits) <= maxBits;
    }

    private static boolean isIpAddress(final String text) {
        return text.indexOf(':') < 0
                ? isIpv4(text)
                : isIpv6(text);
    }

    // Four numbers from 0 to 255, without a leading 0, as the server reads them.
    private static boolean isIpv4(final String text) {
        int parts = 0;
        int start = 0;
        for (int i = 0; i <= text.length(); i++) {
            if (i == text.length() || text.charAt(i) == '.') {
                final String part = text.substring(start, i);
                if (part.isEmpty() || part.length() > 3 || !isDigits(part)
                    || part.length() > 1 && part.charAt(0) == '0' || Integer.parseInt(part) > 255) {
                    return false;
                }
                parts++;
                start = i + 1;
            }
        }
        return parts == 4;
    }

    // Eight groups of up to four hex digits, separated by colons, with :: standing for groups of 0 once at most,
    // and maybe an IPv4 address in place of the last two, as ::ffff:10.0.0.1.
    private static boolean isIpv6(final String text) {
        String groups = text;
        final int lastColon = text.lastIndexOf(':');
        if (text.indexOf('.', lastColon) >= 0) {
            if (!isIpv4(text.substring(lastColon + 1))) {
                return false;
            }
            groups = text.substring(0, lastColon + 1) + "0:0";
        }
        final int gap = groups.indexOf("::");
        if (gap < 0) {
            return countGroups(groups) == 8;
        } else if (groups.indexOf("::", gap + 1) >= 0) {
            return false;
        }
        final int before = countGroups(groups.substring(0, gap));
        final int after = countGroups(groups.substring(gap + 2));
        return before >= 0 && after >= 0 && before + after <= 7;
    }

    // The number of groups of hex digits separated by single colons, or -1 if it isn't such.
    private static int countGroups(final String text) {
        if (text.isEmpty()) {
            return 0;
        }
        int count = 0;
        int start = 0;
        for (int i = 0; i <= text.length(); i++) {
            if (i == text.length() || text.charAt(i) == ':') {
                final String group = text.substring(start, i);
                if (group.isEmpty() || group.length() > 4 || !isHex(group)) {
                    return -1;
                }
                count++;
                start = i + 1;
            }
        }
        return count;
    }

    private static boolean isDigits(final String text) {
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) < '0' || text.charAt(i) > '9') {
                return false;
            }
        }
        return true;
    }

    private static boolean isHex(final String text) {
        for (int i = 0; i < text.length(); i++) {
            final char c = Character.toLowerCase(text.charAt(i));
            if (!(c >= '0' && c <= '9' || c >= 'a' && c <= 'f')) {
                return false;
            }
        }
        return true;
    }

    // Whether text is an expression of a date, as now() or now() - P1D, which the server reads.
    private static boolean isExpression(final String text) {
        return text.indexOf('(') > 0 && text.indexOf(')') > text.indexOf('(');
    }

    private static boolean isParameter(final String value) {
        return value.startsWith("${") && value.endsWith("}") && value.indexOf("${", 2) < 0
               && value.indexOf('}') == value.length() - 1;
    }

    private static boolean isQuoted(final String value) {
        return value.length() >= 2
               && (value.charAt(0) == '\'' || value.charAt(0) == '"')
               && value.charAt(value.length() - 1) == value.charAt(0);
    }

    // A value in quotes as its text, else as it is.
    private static String unquoted(final String value) {
        return isQuoted(value)
                ? StroomQLLiterals.text(value)
                : value;
    }

    // A value of a literal as a box shows it: text without its quotes, unless it would be read otherwise without
    // them, as text in quotes, or text with a comma in a box of several values.
    private static String shown(final String value, final boolean several) {
        if (!StroomQLLiterals.isText(value)) {
            // A date or a datetime that was typed is shown as it was typed, without its constructor.
            final String constructed = constructed(value.trim());
            return constructed != null
                    ? constructed
                    : value;
        }
        final String text = StroomQLLiterals.text(value);
        return isQuoted(text) || several && text.indexOf(',') >= 0 || !text.equals(text.trim())
                ? StroomQLLiterals.quote(text)
                : text;
    }

    private static void add(final List<String> values, final String value) {
        final String trimmed = value.trim();
        if (!trimmed.isEmpty()) {
            values.add(trimmed);
        }
    }

    private static String article(final FieldType type) {
        final String name = type.getDisplayValue().toLowerCase();
        return ("aeiou".indexOf(name.charAt(0)) >= 0
                ? "an "
                : "a ") + name + " field";
    }
}
