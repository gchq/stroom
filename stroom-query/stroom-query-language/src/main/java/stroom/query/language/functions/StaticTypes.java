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

import stroom.query.api.datasource.FieldType;

import java.math.BigDecimal;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/// The type that a part of an expression is known to give when the expression is compiled: a constant's own type, a
/// field's declared type, and the type that a function gives, as its definition says or as it works out from the
/// types of its arguments. `null` is `any`, a type that isn't known until the query runs, which nothing checks.
final class StaticTypes {

    private StaticTypes() {
        // Utility class.
    }

    /// Gives the type that a part of an expression is known to give.
    ///
    /// @param param The part.
    /// @return The type, [Type#NULL] for a null constant, or `null` for `any`, as for an error constant.
    static Type of(final Param param) {
        if (param instanceof final Val val) {
            if (val.type().isValue() || val.type().isNull()) {
                return kind(val.type());
            }
            return null;
        } else if (param instanceof final Function function) {
            return kind(function.staticType());
        }
        return null;
    }

    /// Gives the type that a part of an expression is known to give, if it is a value and not null.
    ///
    /// @param param The part.
    /// @return The type, or `null` if it is `any` or null.
    static Type valueOf(final Param param) {
        final Type type = of(param);
        return type == null || type.isNull()
                ? null
                : type;
    }

    /// Gives a value of a type, so that a function can be worked out for it when the expression is compiled to find
    /// whether it can be used with values of the type, and what it gives. A constant is worked out as a value of its
    /// type, and not as itself, and a number is whole and not zero, so that only what no value of a type can be used
    /// for is refused, and not what only some values can't, as a division by zero or a period multiplied by a double
    /// that isn't whole, which are errors for the row.
    ///
    /// @param type The type.
    /// @return The value, or `null` if the type is `any` or has no such value.
    static Val sample(final Type type) {
        if (type == null) {
            return null;
        }
        return switch (type) {
            case NULL -> ValNull.INSTANCE;
            case LONG -> ValLong.create(2);
            case DOUBLE -> ValDouble.create(2.0);
            case DECIMAL -> ValDecimal.create(new BigDecimal("2.0"));
            case STRING -> ValString.create("a");
            case DATE -> ValDate.create(LocalDate.of(2024, 1, 1));
            case DATETIME -> ValDateTime.create(Instant.parse("2024-01-01T00:00:00Z"));
            case DURATION -> ValDuration.create(Duration.ofHours(1));
            // A period of days, which can be used wherever a period of months can, and more.
            case PERIOD -> ValPeriod.create(0, 0, 1);
            case BOOLEAN -> ValBoolean.TRUE;
            case LIST -> ValList.ofAny(List.of());
            case JSON -> ValJson.parse("{}");
            default -> null;
        };
    }

    /// Gives the type of the values of a field of a data source.
    ///
    /// @param fieldType The type that the data source declares.
    /// @return The type of its values, or `null` for `any` if they can be of any type.
    static Type ofField(final FieldType fieldType) {
        if (fieldType == null) {
            return null;
        }
        return switch (fieldType) {
            case ID, INTEGER, LONG -> Type.LONG;
            case FLOAT, DOUBLE -> Type.DOUBLE;
            case DECIMAL -> Type.DECIMAL;
            case BOOLEAN -> Type.BOOLEAN;
            case DATE -> Type.DATETIME;
            case DAY -> Type.DATE;
            case DURATION -> Type.DURATION;
            case IPV4_ADDRESS -> Type.IP;
            case TEXT, KEYWORD -> Type.STRING;
            case JSON -> Type.JSON;
            // A reference to a document or a user, a vector and nested values have no type of their own here.
            default -> null;
        };
    }

    /// Gives the type of a class of value, as a function's definition names what it gives.
    ///
    /// @param valClass The class.
    /// @return The type, or `null` for `any`.
    static Type ofClass(final Class<? extends Val> valClass) {
        if (ValNull.class.equals(valClass)) {
            return Type.NULL;
        } else if (ValString.class.equals(valClass)) {
            return Type.STRING;
        } else if (ValBoolean.class.equals(valClass)) {
            return Type.BOOLEAN;
        } else if (ValLong.class.equals(valClass) || ValInteger.class.equals(valClass)
                   || ValShort.class.equals(valClass) || ValByte.class.equals(valClass)) {
            return Type.LONG;
        } else if (ValDouble.class.equals(valClass) || ValFloat.class.equals(valClass)) {
            return Type.DOUBLE;
        } else if (ValDecimal.class.equals(valClass)) {
            return Type.DECIMAL;
        } else if (ValDate.class.equals(valClass)) {
            return Type.DATE;
        } else if (ValDateTime.class.equals(valClass)) {
            return Type.DATETIME;
        } else if (ValDuration.class.equals(valClass)) {
            return Type.DURATION;
        } else if (ValPeriod.class.equals(valClass)) {
            return Type.PERIOD;
        } else if (ValIp.class.equals(valClass)) {
            return Type.IP;
        } else if (ValXml.class.equals(valClass)) {
            return Type.XML;
        } else if (ValList.class.equals(valClass)) {
            return Type.LIST;
        } else if (ValJson.class.equals(valClass)) {
            return Type.JSON;
        }
        return null;
    }

    /// Gives the type that a function gives as its definition says, if every signature that has this many arguments
    /// gives one type.
    ///
    /// @param def   The definition, or `null`.
    /// @param count The number of arguments.
    /// @return The type, or `null` for `any`.
    static Type declared(final FunctionDef def, final int count) {
        if (def == null) {
            return null;
        }
        Type type = null;
        boolean found = false;
        for (final FunctionSignature signature : def.signatures()) {
            if (takesCount(signature, count)) {
                final Class<? extends Val>[] returnType = signature.returnType().length > 0
                        ? signature.returnType()
                        : def.commonReturnType();
                if (returnType.length != 1) {
                    return null;
                }
                final Type signatureType = ofClass(returnType[0]);
                if (signatureType == null || (found && signatureType != type)) {
                    return null;
                }
                type = signatureType;
                found = true;
            }
        }
        if (!found && def.commonReturnType().length == 1) {
            return ofClass(def.commonReturnType()[0]);
        }
        return type;
    }

    /// A narrower number is only a way to store a long or a double.
    ///
    /// @param type A type.
    /// @return The kind of the type.
    static Type kind(final Type type) {
        if (type == null) {
            return null;
        }
        return switch (type) {
            case BYTE, SHORT, INTEGER -> Type.LONG;
            case FLOAT -> Type.DOUBLE;
            default -> type;
        };
    }

    /// Why a duration can't be compared with a period of months or years.
    static final String MONTHS_HAVE_NO_LENGTH = "A period of months or years has no fixed length, so can't be "
                                                + "compared with a duration. A day is 24 hours and a week 7 days";

    /// Says whether a function's argument of this type is the same as one of another type, as the kinds that `=`
    /// compares: numbers with numbers, dates with datetimes, and durations with periods of days.
    ///
    /// @param first  A type, which is a value.
    /// @param second Another, which is a value.
    /// @return True if they are of one kind.
    static boolean sameKind(final Type first, final Type second) {
        return group(first) == group(second);
    }

    /// Refuses a comparison of values of different kinds, as `Time > 1719792000000`, `Size > '5'` or `1 = true`,
    /// and an order of values that have none, as booleans, when their types are known.
    ///
    /// @param params   The values compared, of which those whose types are known are checked.
    /// @param ordering True if the comparison is of which is the greater, and false if only of equality.
    /// @throws ParseException If two values are of different kinds, or have no order and it is asked for.
    static void checkComparable(final Param[] params, final boolean ordering) throws ParseException {
        Type first = null;
        boolean duration = false;
        boolean months = false;
        for (final Param param : params) {
            final Type type = valueOf(param);
            if (type != null) {
                // A period of days may be compared with a duration, so its order is refused only with a value
                // that isn't one, but one of months has no order with anything.
                final String refusal = first != null
                        ? comparisonRefusal(first, type, ordering)
                        : type != Type.PERIOD || isMonths(param)
                                ? comparisonRefusal(type, type, ordering)
                                : null;
                if (refusal != null) {
                    throw new ParseException(refusal, 0);
                }
                if (first == null) {
                    first = type;
                }
                duration |= type == Type.DURATION;
                months |= isMonths(param);
            }
        }
        if (duration && months) {
            throw new ParseException(MONTHS_HAVE_NO_LENGTH, 0);
        }
    }

    /// Refuses a comparison with a written null, as `x = null()`, which is null whatever the other value is, so is
    /// never true. Whether a value is null is asked with `x is null` or `isNull(x)`.
    ///
    /// @param params The values compared.
    /// @throws ParseException If one is always null.
    static void checkNotComparedWithNull(final Param[] params) throws ParseException {
        for (final Param param : params) {
            if (of(param) == Type.NULL) {
                throw new ParseException("A comparison with null is null whatever the other value is, so is never "
                                         + "true. Ask whether a value is null with x is null, or isNull(x)", 0);
            }
        }
    }

    /// Says why two values can't be compared, as values of different kinds, a period with anything but a period or
    /// a duration, XML, or an order of values that have none, as booleans and a period with anything but a duration.
    /// The same reason is given when an expression is compiled and, for values whose types weren't known then, for
    /// the row. Whether a period compared with a duration is one of only days is up to the caller, which has the
    /// value.
    ///
    /// @param first    The type of a value, which is a value.
    /// @param second   The type of another, which is a value.
    /// @param ordering True if which is the greater is asked, and false if only whether they are equal.
    /// @return Why they can't be compared, or `null` if they can.
    static String comparisonRefusal(final Type first, final Type second, final boolean ordering) {
        for (final Type type : new Type[]{first, second}) {
            if (type == Type.XML) {
                return "A value of type xml can't be compared. Cast it, as in toString(x)";
            } else if (type == Type.JSON) {
                return "JSON can't be compared. Cast it to the type that it holds, as in toLong(x) or toString(x)";
            } else if (ordering && type == Type.LIST) {
                return "A list has no order, so can't be compared with '<', '>' or the like";
            } else if (ordering && type == Type.BOOLEAN) {
                return "A value of type boolean has no order, so can't be compared with '<', '>' or the like";
            }
        }
        if (ordering && (first == Type.PERIOD && second != Type.DURATION
                         || second == Type.PERIOD && first != Type.DURATION)) {
            return "A period has no order, as its length depends on the date it is added to, so can't be "
                   + "compared with '<', '>' or the like. A period of days can be made a duration, as in "
                   + "toDuration(x)";
        }
        if (!sameKind(first, second)) {
            return "Can't compare " + Casts.lowerArticle(first) + " and " + Casts.lowerArticle(second)
                   + comparisonAdvice(first, second);
        }
        return null;
    }

    // A period of months or years written in the expression, which has no fixed length.
    private static boolean isMonths(final Param param) {
        return param instanceof final ValPeriod period && !period.hasOnlyDays();
    }

    // How to make one of two values of different kinds the kind of the other.
    private static String comparisonAdvice(final Type first, final Type second) {
        final Type other = first == Type.STRING
                ? second
                : first;
        final Type number = isNumber(first)
                ? second
                : isNumber(second)
                        ? first
                        : null;
        if (first == Type.STRING || second == Type.STRING) {
            final String cast = switch (group(other)) {
                case 0 -> other == Type.LONG
                        ? "toLong"
                        : other == Type.DECIMAL
                                ? "toDecimal"
                                : "toDouble";
                case 1 -> other == Type.DATE
                        ? "toDate"
                        : "toDateTime";
                case 2 -> other == Type.PERIOD
                        ? "toPeriod"
                        : "toDuration";
                default -> switch (other) {
                    case BOOLEAN -> "toBoolean";
                    case IP -> "toIp";
                    default -> null;
                };
            };
            return cast == null
                    ? ""
                    : ". Cast the text, as in " + cast + "(x)";
        } else if (number == Type.DATETIME || number == Type.DATE) {
            return ". Make a number a datetime with its unit, as in fromEpoch(x, 'ms')";
        } else if (number == Type.DURATION) {
            return ". Make a number a duration with its unit, as in x * 1ms";
        }
        return "";
    }

    private static boolean isNumber(final Type type) {
        return type == Type.LONG || type == Type.DOUBLE || type == Type.DECIMAL;
    }

    private static int group(final Type type) {
        return switch (kind(type)) {
            case LONG, DOUBLE, DECIMAL -> 0;
            case DATE, DATETIME -> 1;
            case DURATION, PERIOD -> 2;
            default -> 3 + type.ordinal();
        };
    }

    private static boolean takesCount(final FunctionSignature signature, final int count) {
        final FunctionArg[] args = signature.args();
        int min = 0;
        int max = 0;
        for (final FunctionArg arg : args) {
            if (arg.isVarargs()) {
                min += arg.minVarargsCount();
                max = Integer.MAX_VALUE;
            } else {
                if (!arg.isOptional()) {
                    min++;
                }
                if (max != Integer.MAX_VALUE) {
                    max++;
                }
            }
        }
        return count >= min && count <= max;
    }
}
