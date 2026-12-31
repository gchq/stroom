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

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/// Gives the values that a group is keyed by, where values of more than one kind meet, as in a column of `any`:
/// numbers that are equal are one group, whatever their types. The unique counts count values by the same forms.
public final class GroupValues {

    /// The kind that [#joinKey] marks a number that grouping keys exactly with.
    public static final char NUMBER_KEY = 'n';
    /// The kind that [#joinKey] marks text with.
    public static final char TEXT_KEY = 's';

    private static final BigDecimal MIN_LONG = BigDecimal.valueOf(Long.MIN_VALUE);
    private static final BigDecimal MAX_LONG = BigDecimal.valueOf(Long.MAX_VALUE);

    private GroupValues() {
        // Static methods only.
    }

    /// Gives the form of a value that a group is keyed by: a whole number that fits a long is a long, any other
    /// number is a decimal of its exact value if that fits a decimal, and a list is of the key forms of its values.
    /// A double that doesn't fit, as one that is not finite, and any other value, is as it is: a period is never the
    /// duration of its days, so `P1D` and `24h` are two groups.
    ///
    /// @param value A value, or null.
    /// @return Its key form.
    public static Val keyForm(final Val value) {
        return switch (value) {
            case null -> null;
            case final ValLong ignored -> value;
            case final ValList list -> keyFormOfList(list);
            case final ValNumber ignored -> keyFormOfNumber(value);
            default -> value;
        };
    }

    /// Gives the text that a value is matched by as the key of a join: its kind, then its key form, so values match
    /// if they are the same as grouping says, and text `'5'` doesn't match number `5`, nor a date a datetime, nor a
    /// period a duration. Blank text is a value, so matches.
    ///
    /// @param value A value, or null.
    /// @return Its key, or `null` for a null or an error, which a join never matches.
    public static String joinKey(final Val value) {
        if (value == null || !value.type().isValue()) {
            return null;
        }
        final StringBuilder key = new StringBuilder();
        appendJoinKey(key, value);
        return key.toString();
    }

    /// Says why the keys of a join, of these types, can't match: values of different kinds never do, as a number
    /// and text, a date and a datetime, or a period and a duration. Numbers of any type are of one kind.
    ///
    /// @param first  The type of one side's key, or `null` if it isn't known until the query runs.
    /// @param second The type of the other side's key, or `null` if it isn't known.
    /// @return Why they can't match, or `null` if they can or either type isn't known.
    public static String joinRefusal(final Type first, final Type second) {
        if (first == null || second == null || first == Type.NULL || second == Type.NULL) {
            return null;
        }
        if (first.isNumber() && second.isNumber() || StaticTypes.kind(first) == StaticTypes.kind(second)) {
            return null;
        }
        final String kinds = "The keys of a join must be of one kind, but are " + Casts.lowerArticle(first) + " and "
                             + Casts.lowerArticle(second) + ", which never match. ";
        if (isPair(first, second, Type.DATE, Type.DATETIME)) {
            // Neither is a cast, as there is no cast of a time.
            return kinds + "Take the date of the datetime, as in date(x), or the start of the day of the date, as "
                   + "in startOfDay(x)";
        } else if (isPair(first, second, Type.PERIOD, Type.DURATION)) {
            // Nothing makes one of the other.
            return kinds + "A period has no fixed length";
        }
        return kinds + "Cast one, as in toString(x) or toLong(x)";
    }

    private static boolean isPair(final Type first, final Type second, final Type one, final Type other) {
        return first == one && second == other || first == other && second == one;
    }

    // Each value is its kind, the length of its text and its text, so no two lists of values make the same key.
    private static void appendJoinKey(final StringBuilder key, final Val value) {
        if (value == null || value.type().isNull()) {
            key.append("z");
            return;
        }
        final Val keyForm = keyForm(value);
        final char kind;
        final String text;
        switch (keyForm) {
            case final ValErr err -> {
                kind = 'e';
                text = err.toString();
            }
            case final ValLong number -> {
                kind = NUMBER_KEY;
                text = number.toString();
            }
            case final ValDecimal decimal -> {
                kind = NUMBER_KEY;
                text = decimal.getValue().toPlainString();
            }
            // A double that no decimal equals, which no other number is the same as
            case final ValDouble number -> {
                kind = 'f';
                text = Double.toString(number.toDouble());
            }
            case final ValDate date -> {
                kind = 'd';
                text = date.getDate().toString();
            }
            case final ValDateTime dateTime -> {
                kind = 't';
                text = dateTime.toInstant().toString();
            }
            case final ValDuration duration -> {
                kind = 'u';
                text = duration.toDuration().toString();
            }
            case final ValPeriod period -> {
                kind = 'p';
                text = period.getMonths() + "," + period.getDays();
            }
            case final ValIp ip -> {
                kind = 'i';
                text = HexFormat.of().formatHex(ip.getBytes());
            }
            case final ValBoolean bool -> {
                kind = 'b';
                text = bool.toString();
            }
            case final ValJson json -> {
                kind = 'j';
                text = json.getText();
            }
            case final ValList list -> {
                kind = 'l';
                final StringBuilder values = new StringBuilder();
                for (final Val each : list.getValues()) {
                    appendJoinKey(values, each);
                }
                text = values.toString();
            }
            case final ValXml xml -> {
                kind = 'x';
                text = xml.toString();
            }
            default -> {
                kind = TEXT_KEY;
                text = keyForm.toString();
            }
        }
        key.append(kind).append(text.length()).append(':').append(text);
    }

    private static Val keyFormOfNumber(final Val number) {
        final BigDecimal exact = exactly(number);
        if (exact == null) {
            return number;
        }
        final BigDecimal stripped = exact.signum() == 0
                ? BigDecimal.ZERO
                : exact.stripTrailingZeros();
        if (stripped.scale() <= 0 && stripped.compareTo(MIN_LONG) >= 0 && stripped.compareTo(MAX_LONG) <= 0) {
            return ValLong.create(stripped.longValueExact());
        }
        // A double too long for a decimal, as most that aren't whole are, stays a double, which no decimal equals
        final BigDecimal decimal = TextReader.toDecimal(stripped);
        if (decimal != null && decimal.compareTo(stripped) == 0) {
            return ValDecimal.create(decimal);
        }
        // A float is the double of its shortest text, as a sort compares it
        return number instanceof ValDouble
                ? number
                : ValDouble.create(stripped.doubleValue());
    }

    // The exact value of a number, as a sort compares it, or null for a double that is not finite.
    private static BigDecimal exactly(final Val number) {
        return switch (number) {
            case final ValDecimal decimal -> decimal.getValue();
            case final ValFloat ignored -> Float.isFinite(number.toDouble().floatValue())
                    ? new BigDecimal(Double.parseDouble(Float.toString(number.toDouble().floatValue())))
                    : null;
            case final ValDouble ignored -> Double.isFinite(number.toDouble())
                    ? new BigDecimal(number.toDouble())
                    : null;
            default -> BigDecimal.valueOf(number.toLong());
        };
    }

    private static Val keyFormOfList(final ValList list) {
        final List<Val> values = new ArrayList<>(list.size());
        boolean changed = false;
        for (final Val each : list.getValues()) {
            final Val keyForm = keyForm(each);
            changed |= keyForm != each;
            values.add(keyForm);
        }
        return changed
                ? ValList.ofAny(values)
                : list;
    }
}
