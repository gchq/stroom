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
import java.text.ParseException;
import java.time.ZoneId;
import java.util.function.Supplier;

/// The one type of the values that a function such as `if()`, `case()`, `coalesce()`, `max(a, b)` or `min(a, b)`
/// gives, with the widening of arithmetic: a long widens to a decimal and either to a double, and a date to a datetime
/// at midnight in the time zone of the query. Null can be any type.
///
/// The type is worked out when the expression is compiled from the types of the values that are known then, which
/// must be of one type, and a value of a row that doesn't fit it, which can only come from a field or function of
/// type `any`, is an error for the row.
final class OneType {

    /// What the help of a function says of the one type of the values it gives.
    static final String HELP = "The values are of one type, with the widening of arithmetic: a long widens to a "
                               + "decimal or a double, a decimal to a double, and a date to a datetime at midnight "
                               + "in the time zone of the query. Null can be any type. Values of other types, "
                               + "such as if(x, 1, 'none'), are refused, and a value of a row that doesn't fit the "
                               + "others is an error for the row.";

    private final String function;
    private final Type type;
    private final Supplier<ZoneId> zone;

    private OneType(final String function, final Type type, final Supplier<ZoneId> zone) {
        this.function = function;
        this.type = type;
        this.zone = zone;
    }

    /// Finds the one type of the values whose types are known when the expression is compiled.
    ///
    /// @param function The name of the function, for an error, or `null` for the values of a list.
    /// @param params   The values that the function gives, of which those whose types are known are looked at.
    /// @param zone     Gets the time zone that a date widens to a datetime in.
    /// @return The one type, which knows no type if no value's type is known.
    /// @throws ParseException If the values are not of one type.
    static OneType of(final String function, final Param[] params, final Supplier<ZoneId> zone)
            throws ParseException {
        Type type = null;
        for (final Param param : params) {
            final Type paramType = StaticTypes.valueOf(param);
            if (paramType != null) {
                final Type joined = join(type, paramType);
                if (joined == null) {
                    throw new ParseException(mixed(function, type, paramType), 0);
                }
                type = joined;
            }
        }
        return new OneType(function, type, zone);
    }

    /// Gives the one type of values, as it is known when the expression is compiled, for the type of the function that
    /// gives them.
    ///
    /// @param params The values that the function gives.
    /// @return The type, [Type#NULL] if every value is null, or `null` for `any` if a value's type isn't known or
    ///         they aren't of one type.
    static Type staticType(final Param... params) {
        Type type = null;
        for (final Param param : params) {
            final Type paramType = StaticTypes.of(param);
            if (paramType == null) {
                // A value of type any can be any type.
                return null;
            } else if (!paramType.isNull()) {
                type = join(type, paramType);
                if (type == null) {
                    return null;
                }
            }
        }
        return type == null
                ? Type.NULL
                : type;
    }

    /// Makes a constant that the function gives the one type, so that a long written in an expression is a decimal
    /// if that is the type.
    ///
    /// @param param A constant, or anything else, which is given back as it is.
    /// @return The constant of the one type, or an error if it can't be.
    Param fitConstant(final Param param) {
        return param instanceof final Val val
                ? fit(val)
                : param;
    }

    /// Makes values of a row one type, for a function that works them all out. An error among them is the result, as
    /// what is worked out from an error is that error.
    ///
    /// @param function The name of the function, for an error, or `null` for the values of a list.
    /// @param vals     The values, which are changed to the one type.
    /// @param zone     Gets the time zone that a date widens to a datetime in.
    /// @return An error if one of them is one, or they aren't of one type, otherwise `null`.
    static ValErr fitAll(final String function, final Val[] vals, final Supplier<ZoneId> zone) {
        for (final Val val : vals) {
            if (val instanceof final ValErr error) {
                return error;
            }
        }
        Type type = null;
        for (final Val val : vals) {
            if (val.type().isValue()) {
                final Type joined = join(type, val.type());
                if (joined == null) {
                    return ValErr.create(mixed(function, type, val.type()));
                }
                type = joined;
            }
        }
        final OneType fitted = new OneType(function, type, zone);
        for (int i = 0; i < vals.length; i++) {
            vals[i] = fitted.fit(vals[i]);
            if (vals[i] instanceof final ValErr error) {
                return error;
            }
        }
        return null;
    }

    /// Gets the one type.
    ///
    /// @return The type, or `null` if no value's type is known.
    Type type() {
        return type;
    }

    /// Makes a value that the function gives fit the one type, widening it if it is narrower.
    ///
    /// @param val The value.
    /// @return The value of the type, a wider value as it is, a null or an error as they are, or an error if the value
    ///         isn't of the type or can't be widened.
    Val fit(final Val val) {
        if (type == null || !val.type().isValue()) {
            return val;
        }
        final Type joined = join(type, val.type());
        if (joined == null) {
            return ValErr.create(mixed(function, type, val.type()));
        }
        try {
            return widen(val, joined);
        } catch (final RuntimeException e) {
            // Such as a time zone of the query that can't be used.
            return ValErr.create(e.getMessage());
        }
    }

    private Val widen(final Val val, final Type to) {
        final Type from = kind(val.type());
        if (from == to) {
            return val;
        } else if (to == Type.DATETIME) {
            return ValDateTime.create(((ValDate) val).getDate().atStartOfDay(zone.get()).toInstant());
        } else if (to == Type.DECIMAL) {
            return ValDecimal.create(BigDecimal.valueOf(val.toLong()));
        }
        return ValDouble.create(val instanceof final ValDecimal decimal
                ? decimal.getValue().doubleValue()
                : val.toDouble());
    }

    // The wider of two types, or null if they aren't one type.
    private static Type join(final Type first, final Type second) {
        final Type other = kind(second);
        if (first == null || first == other) {
            return other;
        } else if (first.isNumber() && other.isNumber()) {
            return rank(first) >= rank(other)
                    ? first
                    : other;
        } else if (isDay(first) && isDay(other)) {
            return Type.DATETIME;
        }
        return null;
    }

    // A narrower number is only a way to store a long or a double.
    private static Type kind(final Type type) {
        return switch (type) {
            case BYTE, SHORT, INTEGER -> Type.LONG;
            case FLOAT -> Type.DOUBLE;
            default -> type;
        };
    }

    private static int rank(final Type type) {
        return switch (type) {
            case LONG -> 0;
            case DECIMAL -> 1;
            default -> 2;
        };
    }

    private static boolean isDay(final Type type) {
        return type == Type.DATE || type == Type.DATETIME;
    }

    // The function is null for the values of a list
    private static String mixed(final String function, final Type first, final Type second) {
        final String of = function == null
                ? "The values of a list"
                : "The values that " + function + "() gives";
        return of + " must be of one type, but are " + Casts.lowerArticle(first)
               + " and " + Casts.lowerArticle(kind(second)) + ". Cast one, as in toString(x)";
    }
}
