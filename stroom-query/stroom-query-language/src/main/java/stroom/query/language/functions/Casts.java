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

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.net.InetAddress;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/// The casts of `toString()`, `toBoolean()`, `toLong()`, `toDouble()`, `toDecimal()`, `toDate()`, `toDateTime()`,
/// `toDuration()`, `toPeriod()` and `toIp()`, as the record of types and comparisons gives them.
///
/// - A value of the type is the same value, null is null and an error is that error.
/// - Text is read by the one reader of the type, and is null if it can't be.
/// - A value that can't be cast, as a value of its type might, such as a double that is too large for a long, is
///   null.
/// - A type that can't be cast, whatever the value, such as a datetime to a long, is an error that says why, and how
///   to do what was meant, where there is a way.
final class Casts {

    private static final double MIN_LONG = -0x1p63;
    private static final double MAX_LONG = 0x1p63;

    private Casts() {
        // Static methods only.
    }

    /// Casts a value to text, as it is shown.
    ///
    /// @param val The value.
    /// @return The text.
    static Val toText(final Val val) {
        if (!val.type().isValue() || val instanceof ValString) {
            return val;
        }
        return ValString.create(val.toString());
    }

    /// Casts a value to a boolean: 0 is false and any other number is true, and text is `true`, `false`, `1` or `0`,
    /// in any case.
    ///
    /// @param val The value.
    /// @return The boolean, null or an error.
    static Val toBoolean(final Val val) {
        final Val contained = fromListOrJson(val, Type.BOOLEAN, Casts::toBoolean);
        if (contained != null) {
            return contained;
        }
        return switch (val) {
            case final ValBoolean ignored -> val;
            case final ValString text -> read(TextReader.readBoolean(text.toString()), ValBoolean::create);
            case final ValDecimal decimal -> ValBoolean.create(decimal.getValue().signum() != 0);
            case final ValDouble ignored -> doubleToBoolean(val.toDouble());
            case final ValFloat ignored -> doubleToBoolean(val.toDouble());
            case final ValNumber ignored -> ValBoolean.create(val.toLong() != 0);
            default -> refuse(val, Type.BOOLEAN);
        };
    }

    /// Casts a value to a long. A fraction is dropped towards zero, and a number that doesn't fit is null. Text is
    /// read as a whole number, so `5.7` is null.
    ///
    /// @param val The value.
    /// @return The long, null or an error.
    static Val toLong(final Val val) {
        final Val contained = fromListOrJson(val, Type.LONG, Casts::toLong);
        if (contained != null) {
            return contained;
        }
        return switch (val) {
            case final ValLong ignored -> val;
            case final ValString text -> read(TextReader.readLong(text.toString()), ValLong::create);
            case final ValBoolean bool -> ValLong.create(bool.toBoolean() ? 1 : 0);
            // Its fraction dropped towards zero, and null if it doesn't fit.
            case final ValDecimal decimal -> read(decimal.toLong(), ValLong::create);
            case final ValDouble ignored -> read(doubleToLong(val.toDouble()), ValLong::create);
            case final ValFloat ignored -> read(doubleToLong(val.toDouble()), ValLong::create);
            case final ValNumber ignored -> ValLong.create(val.toLong());
            default -> refuse(val, Type.LONG);
        };
    }

    /// Casts a value to an integer, as to a long, and null if it doesn't fit an integer.
    ///
    /// @param val The value.
    /// @return The integer, null or an error.
    static Val toInteger(final Val val) {
        if (val instanceof ValInteger) {
            return val;
        }
        final Val cast = toLong(val);
        if (cast instanceof final ValLong number) {
            final long value = number.toLong();
            return value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE
                    ? ValInteger.create((int) value)
                    : ValNull.INSTANCE;
        }
        // A list or JSON gives its own error, which says what to do
        return cast instanceof ValErr && !(val instanceof ValList) && !(val instanceof ValJson)
                ? refuse(val, Type.INTEGER)
                : cast;
    }

    /// Casts a value to a double: the nearest double to a number. A float is the double of its shortest text, so
    /// that the float 0.1 is the double 0.1.
    ///
    /// @param val The value.
    /// @return The double, null or an error.
    static Val toDouble(final Val val) {
        final Val contained = fromListOrJson(val, Type.DOUBLE, Casts::toDouble);
        if (contained != null) {
            return contained;
        }
        return switch (val) {
            case final ValDouble ignored -> val;
            case final ValString text -> read(TextReader.readDouble(text.toString()), ValDouble::create);
            case final ValBoolean bool -> ValDouble.create(bool.toBoolean() ? 1 : 0);
            case final ValFloat number -> ValDouble.create(Double.parseDouble(Float.toString(number.toFloat())));
            case final ValDecimal decimal -> ValDouble.create(decimal.getValue().doubleValue());
            case final ValNumber ignored -> ValDouble.create(val.toLong());
            default -> refuse(val, Type.DOUBLE);
        };
    }

    /// Casts a value to a float, as to a double, and null if it is too large for a float.
    ///
    /// @param val The value.
    /// @return The float, null or an error.
    static Val toFloat(final Val val) {
        if (val instanceof ValFloat) {
            return val;
        }
        final Val cast = toDouble(val);
        if (cast instanceof final ValDouble number) {
            final float value = number.toDouble().floatValue();
            return Float.isInfinite(value)
                    ? ValNull.INSTANCE
                    : ValFloat.create(value);
        }
        // A list or JSON gives its own error, which says what to do
        return cast instanceof ValErr && !(val instanceof ValList) && !(val instanceof ValJson)
                ? refuse(val, Type.FLOAT)
                : cast;
    }

    /// Casts a value to a decimal: a long exactly, and a double as its shortest text, so that 0.1 is 0.1. A number
    /// that doesn't fit 38 digits is null.
    ///
    /// @param val The value.
    /// @return The decimal, null or an error.
    static Val toDecimal(final Val val) {
        final Val contained = fromListOrJson(val, Type.DECIMAL, Casts::toDecimal);
        if (contained != null) {
            return contained;
        }
        return switch (val) {
            case final ValDecimal ignored -> val;
            case final ValString text -> read(TextReader.readDecimal(text.toString()), ValDecimal::create);
            case final ValBoolean bool -> ValDecimal.create(bool.toBoolean() ? BigDecimal.ONE : BigDecimal.ZERO);
            case final ValFloat number -> read(Float.isFinite(number.toFloat())
                    ? TextReader.toDecimal(new BigDecimal(Float.toString(number.toFloat())))
                    : null, ValDecimal::create);
            case final ValDouble number -> read(Double.isFinite(number.toDouble())
                    ? TextReader.toDecimal(new BigDecimal(Double.toString(number.toDouble())))
                    : null, ValDecimal::create);
            case final ValNumber ignored -> ValDecimal.create(BigDecimal.valueOf(val.toLong()));
            default -> refuse(val, Type.DECIMAL);
        };
    }

    /// Casts a value to a day. A datetime is its day in a time zone.
    ///
    /// @param val  The value.
    /// @param zone Gets the time zone of the day of a datetime: the time zone of the query, or one that is given.
    /// @return The day, null or an error.
    static Val toDate(final Val val, final Supplier<ZoneId> zone) {
        final Val contained = fromListOrJson(val, Type.DATE, value -> toDate(value, zone));
        if (contained != null) {
            return contained;
        }
        return switch (val) {
            case final ValDate ignored -> val;
            case final ValString text -> read(TextReader.readDate(text.toString()), ValDate::create);
            case final ValDateTime dateTime -> read(LocalDate.ofInstant(dateTime.toInstant(), zone.get()),
                    ValDate::create);
            default -> refuse(val, Type.DATE);
        };
    }

    /// Casts a value to a datetime. A day is its midnight in a time zone.
    ///
    /// @param val      The value.
    /// @param zone     Gets the time zone of a day: the time zone of the query, or one that is given.
    /// @param textZone Gets the time zone of text that has no offset, which is only asked for if it has none.
    /// @return The datetime, null or an error.
    static Val toDateTime(final Val val, final Supplier<ZoneId> zone, final Supplier<ZoneId> textZone) {
        final Val contained = fromListOrJson(val, Type.DATETIME, value -> toDateTime(value, zone, textZone));
        if (contained != null) {
            return contained;
        }
        return switch (val) {
            case final ValDateTime ignored -> val;
            case final ValString text -> read(TextReader.readDateTime(text.toString(), textZone), ValDateTime::create);
            case final ValDate date -> read(midnight(date, zone.get()), ValDateTime::create);
            default -> refuse(val, Type.DATETIME);
        };
    }

    /// Casts a value to a duration. A period of days is 24 hours a day, and one with months is null, as it has no
    /// fixed length.
    ///
    /// @param val The value.
    /// @return The duration, null or an error.
    static Val toDuration(final Val val) {
        final Val contained = fromListOrJson(val, Type.DURATION, Casts::toDuration);
        if (contained != null) {
            return contained;
        }
        return switch (val) {
            case final ValDuration ignored -> val;
            case final ValString text -> read(TextReader.readDuration(text.toString()), ValDuration::create);
            case final ValPeriod period -> read(period.hasOnlyDays()
                    ? Duration.ofDays(period.getDays())
                    : null, ValDuration::create);
            default -> refuse(val, Type.DURATION);
        };
    }

    /// Casts a value to a period.
    ///
    /// @param val The value.
    /// @return The period, null or an error.
    static Val toPeriod(final Val val) {
        final Val contained = fromListOrJson(val, Type.PERIOD, Casts::toPeriod);
        if (contained != null) {
            return contained;
        }
        return switch (val) {
            case final ValPeriod ignored -> val;
            case final ValString text -> read(TextReader.readPeriod(text.toString()), ValPeriod::create);
            default -> refuse(val, Type.PERIOD);
        };
    }

    /// Casts a value to an IP address.
    ///
    /// @param val The value.
    /// @return The address, null or an error.
    static Val toIp(final Val val) {
        final Val contained = fromListOrJson(val, Type.IP, Casts::toIp);
        if (contained != null) {
            return contained;
        }
        return switch (val) {
            case final ValIp ignored -> val;
            case final ValString text -> read(TextReader.readIp(text.toString()), Casts::ip);
            default -> refuse(val, Type.IP);
        };
    }

    /// Reads JSON from text, and null if the text isn't JSON or is JSON's null. JSON is itself.
    ///
    /// @param val The value.
    /// @return The JSON, null or an error.
    static Val toJson(final Val val) {
        return switch (val) {
            case final ValJson ignored -> val;
            case final ValString text -> {
                try {
                    yield ValJson.parse(text.toString());
                } catch (final IllegalArgumentException e) {
                    yield ValNull.INSTANCE;
                }
            }
            default -> refuse(val, Type.JSON);
        };
    }

    /// Says why text can't be read as JSON.
    ///
    /// @param val The value.
    /// @return An error that says why, or the JSON.
    static Val explainJson(final Val val) {
        try {
            return ValJson.parse(val.toString());
        } catch (final IllegalArgumentException e) {
            return ValErr.create(e.getMessage());
        }
    }

    /// Makes a list: a list is itself, JSON that is a list is a list of its values, as JSON, JSON that isn't a list
    /// is null, and any other value is a list of one. The values are cast to a type if one is named.
    ///
    /// @param val  The value.
    /// @param cast Casts each value to the type that is named, or `null` if none is.
    /// @return The list, null or an error.
    static Val toList(final Val val, final UnaryOperator<Val> cast) {
        final List<Val> values;
        if (val instanceof final ValList list) {
            values = list.getValues();
        } else if (val instanceof final ValJson json) {
            if (!json.node().isArray()) {
                return ValNull.INSTANCE;
            }
            values = new ArrayList<>(json.node().size());
            for (final JsonNode node : json.node()) {
                values.add(ValJson.create(node));
            }
        } else if (val.type().isValue()) {
            values = List.of(val);
        } else {
            return val;
        }
        if (cast == null) {
            return ValList.ofAny(values);
        }
        final List<Val> castValues = new ArrayList<>(values.size());
        for (final Val value : values) {
            final Val castValue = cast.apply(value);
            if (castValue.type().isError()) {
                return castValue;
            }
            castValues.add(castValue);
        }
        return ValList.ofAny(castValues);
    }

    /// Gets the error for a cast of a type that can't be cast, which says how to do what was meant where there is a
    /// way, such as how to make a number of a datetime.
    ///
    /// @param val The value, which is not null or an error.
    /// @param to  The type it was to be cast to.
    /// @return The error, or the value if it is null or an error.
    static Val refuse(final Val val, final Type to) {
        if (!val.type().isValue()) {
            return val;
        }
        if (to.isNumber()) {
            final ValErr notANumber = notANumber(val);
            if (notANumber != null) {
                return notANumber;
            }
        }
        if (val.type().isNumber()) {
            if (to == Type.DATETIME) {
                return ValErr.create(article(val.type()) + " is not a datetime. Use fromEpoch(x, 'ms'), or "
                                     + "another unit, for a number of them since 1970");
            } else if (to == Type.DURATION) {
                return ValErr.create(article(val.type()) + " is not a duration. Multiply it by a unit, as in "
                                     + "x * 1ms");
            }
        }
        return ValErr.create(article(val.type()) + " can't be cast to " + targetArticle(to));
    }

    // A list is cast to the type of its values, where it has one value, and null where it hasn't; JSON is cast to a
    // boolean or a number, where it holds one, read as a decimal, and null where it doesn't. Anything else is
    // refused, and a value that is neither is left to the cast, so null.
    private static Val fromListOrJson(final Val val, final Type to, final Function<Val, Val> cast) {
        if (val instanceof final ValList list) {
            final Type elementType = list.getElementType();
            if (elementType == null || elementType == StaticTypes.kind(to)) {
                return list.size() == 1
                        ? cast.apply(list.getValues().getFirst())
                        : ValNull.INSTANCE;
            }
            return ValErr.create("A list of " + TypeOf.name(elementType) + " can't be cast to "
                                 + targetArticle(to) + ". A list is cast to the type of its values, where it has "
                                 + "one, and x[0] gives its first value");
        } else if (val instanceof final ValJson json) {
            return switch (to) {
                case BOOLEAN, LONG, INTEGER, DOUBLE, FLOAT, DECIMAL -> {
                    if (json.node().isBoolean()) {
                        yield cast.apply(ValBoolean.create(json.node().booleanValue()));
                    } else if (json.node().isNumber()) {
                        yield cast.apply(ValDecimal.create(json.node().decimalValue()));
                    }
                    yield ValNull.INSTANCE;
                }
                default -> ValErr.create("JSON can't be cast to " + targetArticle(to) + ". Cast its text, as in "
                                         + castName(to) + "(toString(x))");
            };
        }
        return null;
    }

    // The name of the cast to a type
    private static String castName(final Type to) {
        final String name = TypeOf.name(to);
        return switch (to) {
            case DATETIME -> "toDateTime";
            case IP -> "toIp";
            default -> "to" + Character.toUpperCase(name.charAt(0)) + name.substring(1);
        };
    }

    /// Gets the error for a cast of a datetime, a duration or a period to a number, which says how to make one.
    ///
    /// @param val The value.
    /// @return The error, or `null` if the value is none of these.
    static ValErr notANumber(final Val val) {
        return switch (val) {
            case final ValDateTime ignored -> ValErr.create(
                    "A datetime is not a number. Use toEpoch(x, 'ms'), or another unit, for its time since 1970");
            case final ValDuration ignored -> ValErr.create(
                    "A duration is not a number. Divide it by a unit, as in x / 1ms");
            case final ValPeriod period when period.hasOnlyDays() -> ValErr.create(
                    "A period is not a number. Make a period of days a duration with toDuration(x), and divide "
                    + "that by a unit, as in toDuration(x) / 24h");
            case final ValPeriod ignored -> ValErr.create(
                    "A period is not a number, and one of months or years has no fixed length. Add it to a "
                    + "date, or count the time between two dates with periodBetween()");
            default -> null;
        };
    }

    /// Says why a value that isn't null was cast to null: a number doesn't fit the type, and text can't be read as
    /// one.
    ///
    /// @param val The value.
    /// @param to  The type it was cast to.
    /// @return The message.
    static String cantCast(final Val val, final Type to) {
        return val.type().isNumber()
                ? "'" + val + "' doesn't fit " + targetArticle(to)
                : "'" + val + "' can't be read as " + targetArticle(to);
    }

    // The name of the type that a cast makes, which for toInteger() and toFloat() is the narrower type itself.
    private static String targetArticle(final Type to) {
        return switch (to) {
            case INTEGER -> "an integer";
            case FLOAT -> "a float";
            default -> lowerArticle(to);
        };
    }

    /// Gets the name of a type with `A` or `An` before it, to start a sentence.
    ///
    /// @param type The type.
    /// @return The name, such as `A long` or `An IP address`.
    static String article(final Type type) {
        final String name = lowerArticle(type);
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    /// Gets the name of a type with `a` or `an` before it, as [TypeOf] names it, so that a narrower number is a
    /// long or a double.
    ///
    /// @param type The type.
    /// @return The name, such as `a long`, `an IP address` or `an XML value`.
    static String lowerArticle(final Type type) {
        final String name = switch (type) {
            case IP -> "IP address";
            case XML -> "XML value";
            case JSON -> "JSON value";
            default -> TypeOf.name(type);
        };
        return "aeiouAEIOUX".indexOf(name.charAt(0)) >= 0
                ? "an " + name
                : "a " + name;
    }

    private static Val ip(final InetAddress address) {
        return ValIp.create(address);
    }

    private static Instant midnight(final ValDate date, final ZoneId zone) {
        return date.getDate().atStartOfDay(zone).toInstant();
    }

    private static Val doubleToBoolean(final double value) {
        return Double.isNaN(value)
                ? ValNull.INSTANCE
                : ValBoolean.create(value != 0);
    }

    private static Long doubleToLong(final double value) {
        // False for NaN too.
        return value >= MIN_LONG && value < MAX_LONG
                ? (long) value
                : null;
    }

    // Null if there is no value, or it is out of the range of its type.
    private static <T> Val read(final T value, final Function<T, Val> create) {
        if (value == null) {
            return ValNull.INSTANCE;
        }
        try {
            return create.apply(value);
        } catch (final ArithmeticException | IllegalArgumentException | DateTimeException e) {
            return ValNull.INSTANCE;
        }
    }
}
