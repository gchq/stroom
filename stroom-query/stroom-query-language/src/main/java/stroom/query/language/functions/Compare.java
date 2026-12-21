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

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.function.Supplier;

/// Compares two values as `=`, `<` and the like do in an expression: exactly, whatever their types, and only values
/// of one kind. A number is compared by its exact value, text by its code points, a date with a datetime as its
/// midnight in the time zone of the query, a period only for equality by its months and its days, a period of only
/// days with a duration as 24 hours a day, and an IP address by its bytes, IPv4 before IPv6.
final class Compare {

    private Compare() {
        // Static methods only.
    }

    /// Compares two values, which give an error if either is one, the first first, then null if either is null, and
    /// then an error if they can't be compared, as values of two kinds, or an order of values that have none.
    ///
    /// @param a        A value.
    /// @param b        Another.
    /// @param ordering True if which is the greater is asked, and false if only whether they are equal.
    /// @return An error or null for the comparison, or `null` if the values can be compared.
    static Val notComparable(final Val a, final Val b, final boolean ordering) {
        if (a.type().isError()) {
            return a;
        } else if (b.type().isError()) {
            return b;
        } else if (a.type().isNull() || b.type().isNull()) {
            return ValNull.INSTANCE;
        }
        final String refusal = StaticTypes.comparisonRefusal(a.type(), b.type(), ordering);
        if (refusal != null) {
            return ValErr.create(refusal);
        } else if (isMonths(a) && b instanceof ValDuration || a instanceof ValDuration && isMonths(b)) {
            // A period of months or years has no fixed length.
            return ValErr.create(StaticTypes.MONTHS_HAVE_NO_LENGTH);
        }
        return null;
    }

    /// Tells whether two values are equal, as `=` does: true or false, or null or an error as
    /// [#notComparable] gives.
    ///
    /// @param a    A value.
    /// @param b    Another.
    /// @param zone The time zone of the query, in which a date is compared with a datetime.
    /// @return True, false, null or an error, as when the time zone of the query can't be used.
    static Val equal(final Val a, final Val b, final Supplier<ZoneId> zone) {
        final Val notComparable = notComparable(a, b, false);
        if (notComparable != null) {
            return notComparable;
        }
        try {
            return ValBoolean.create(isEqual(a, b, zone));
        } catch (final DateTimeException e) {
            return ValErr.create(e.getMessage());
        }
    }

    /// Tells whether two values that can be compared for equality are equal.
    ///
    /// @param a    A value, which is not null or an error.
    /// @param b    Another, of the same kind.
    /// @param zone The time zone of the query.
    /// @return True if they are equal.
    static boolean isEqual(final Val a, final Val b, final Supplier<ZoneId> zone) {
        final Type kind = StaticTypes.kind(a.type());
        if (a instanceof final ValPeriod first && b instanceof final ValPeriod second) {
            return first.getMonths() == second.getMonths() && first.getDays() == second.getDays();
        } else if (kind == Type.BOOLEAN) {
            return a.toBoolean().equals(b.toBoolean());
        } else if (kind == Type.LIST) {
            return isListEqual((ValList) a, (ValList) b, zone);
        }
        return order(a, b, zone) == 0;
    }

    // Two lists are equal if they have the same values in the same order, with nulls in the same places
    private static boolean isListEqual(final ValList a, final ValList b, final Supplier<ZoneId> zone) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            final Val first = a.getValues().get(i);
            final Val second = b.getValues().get(i);
            if (first.type().isNull() || second.type().isNull()) {
                if (first.type().isNull() != second.type().isNull()) {
                    return false;
                }
            } else if (first.type() == second.type() && (first.type() == Type.JSON || first.type() == Type.XML)) {
                // JSON and XML can't be compared alone, but in a list are the same where their text or bytes are,
                // as grouping takes them to be
                if (!first.equals(second)) {
                    return false;
                }
            } else if (StaticTypes.comparisonRefusal(first.type(), second.type(), false) != null) {
                // Values of two kinds, as in lists of any, are not the same
                return false;
            } else if (!isEqual(first, second, zone)) {
                return false;
            }
        }
        return true;
    }

    /// Orders two values that can be compared for order.
    ///
    /// @param a    A value, which is not null or an error.
    /// @param b    Another, of the same kind.
    /// @param zone The time zone of the query.
    /// @return Less than zero if the first is the lesser, zero if they are equal, and more than zero otherwise.
    static int order(final Val a, final Val b, final Supplier<ZoneId> zone) {
        final Type kind = StaticTypes.kind(a.type());
        return switch (kind) {
            case LONG, DOUBLE, DECIMAL -> compareNumbers(a, b);
            case STRING -> compareText(a.toString(), b.toString());
            case DATE, DATETIME -> instantOf(a, zone).compareTo(instantOf(b, zone));
            // A period here is one of only days, with a duration.
            case DURATION, PERIOD -> lengthOf(a).compareTo(lengthOf(b));
            case IP -> ((ValIp) a).compareAddress((ValIp) b);
            default -> throw new IllegalArgumentException("A " + a.type() + " has no order");
        };
    }

    /// Compares two numbers by their exact values, so a long and a double are equal only if the double is that
    /// whole number, and `-0.0` is zero. A float is the double of its shortest text, so the float 1.1 is the double
    /// 1.1, as it is in arithmetic.
    ///
    /// @param a A number.
    /// @param b Another.
    /// @return The order of their values.
    static int compareNumbers(final Val a, final Val b) {
        final Type first = StaticTypes.kind(a.type());
        final Type second = StaticTypes.kind(b.type());
        if (first == Type.LONG && second == Type.LONG) {
            return Long.compare(a.toLong(), b.toLong());
        }
        if (first == Type.DOUBLE || second == Type.DOUBLE) {
            final double x = toDouble(a);
            final double y = toDouble(b);
            if (first == Type.DOUBLE && second == Type.DOUBLE || !Double.isFinite(x) || !Double.isFinite(y)) {
                // Two doubles, or one that has no exact value, which a long or a decimal can't equal.
                return x == y
                        ? 0
                        : Double.compare(x, y);
            }
        }
        return exactly(a).compareTo(exactly(b));
    }

    /// Compares text by its code points, which is the order of the bytes of its UTF-8.
    ///
    /// @param a Text.
    /// @param b Other text.
    /// @return The order of the text.
    static int compareText(final String a, final String b) {
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            final int first = a.codePointAt(i);
            final int second = b.codePointAt(j);
            if (first != second) {
                return Integer.compare(first, second);
            }
            i += Character.charCount(first);
            j += Character.charCount(second);
        }
        return Boolean.compare(i < a.length(), j < b.length());
    }

    /// Tells whether a value is a length of time: a duration, or a period of only days, which is 24 hours a day.
    ///
    /// @param value A value.
    /// @return True if it is a duration or a period of only days.
    static boolean isLength(final Val value) {
        return value instanceof ValDuration || value instanceof final ValPeriod period && period.hasOnlyDays();
    }

    private static boolean isMonths(final Val value) {
        return value instanceof final ValPeriod period && !period.hasOnlyDays();
    }

    // The length of a duration, or of a period of only days.
    private static Duration lengthOf(final Val value) {
        return value instanceof final ValDuration duration
                ? duration.toDuration()
                : Duration.ofDays(((ValPeriod) value).getDays());
    }

    private static BigDecimal exactly(final Val number) {
        return switch (StaticTypes.kind(number.type())) {
            case DECIMAL -> ((ValDecimal) number).getValue();
            case DOUBLE -> new BigDecimal(toDouble(number));
            default -> BigDecimal.valueOf(number.toLong());
        };
    }

    // A float is the double of its shortest text, so that the float 0.1 is the double 0.1.
    private static double toDouble(final Val val) {
        return val instanceof final ValFloat number
                ? Double.parseDouble(Float.toString(number.toFloat()))
                : val.toDouble();
    }

    // A date is its midnight in the time zone of the query.
    private static Instant instantOf(final Val val, final Supplier<ZoneId> zone) {
        return val instanceof final ValDate date
                ? date.getDate().atStartOfDay(zone.get()).toInstant()
                : ((ValDateTime) val).toInstant();
    }
}
