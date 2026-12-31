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

package stroom.query.common.v2;

import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionUtil;
import stroom.query.api.Param;
import stroom.query.api.ParamLiterals;
import stroom.query.api.ParamUtil;
import stroom.query.api.StroomQLLiterals;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDate;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.token.TimeLiteral;
import stroom.query.language.types.TextReader;

import java.math.BigDecimal;
import java.net.InetAddress;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/// Writes the value of a parameter into a typed term as a literal of the type of the term's field, as a value of
/// that type is written in a `where` of StroomQL: read by the type's one reader, and a datetime as a date term is,
/// in the time zone of the search and with `now()` as its reference time, so `startOfDay() - P1W` can be given. A value
/// that can't be read is refused with the reason. A field whose type isn't known, as one the data source doesn't
/// declare, is text, as a parameter that declares no type is.
public class FieldParamLiterals implements ParamLiterals {

    private final Map<String, FieldType> types = new HashMap<>();
    private final DateTimeSettings dateTimeSettings;

    /// @param fields           The fields of the data source.
    /// @param dateTimeSettings The time zone and reference time of the search.
    public FieldParamLiterals(final List<QueryField> fields, final DateTimeSettings dateTimeSettings) {
        for (final QueryField field : fields) {
            types.put(field.getFldName(), field.getFldType());
            types.putIfAbsent(key(field.getFldName()), field.getFldType());
        }
        this.dateTimeSettings = dateTimeSettings;
    }

    /// Writes the parameters of a dashboard into the terms of an expression, each value of a typed term that is a
    /// parameter alone read as the type of its field.
    ///
    /// @param expression       The expression, which may be null.
    /// @param params           The parameters, which may be null.
    /// @param fields           The fields of the data source.
    /// @param dateTimeSettings The time zone and reference time of the search.
    /// @return The expression with its parameters written in.
    /// @throws IllegalArgumentException If a parameter's value can't be read as the type of its field.
    public static ExpressionOperator replaceParameters(final ExpressionOperator expression,
                                                       final List<Param> params,
                                                       final List<QueryField> fields,
                                                       final DateTimeSettings dateTimeSettings) {
        if (expression == null || params == null) {
            return expression;
        }
        return ExpressionUtil.replaceExpressionParameters(expression, ParamUtil.createParamValueFunction(params),
                false, new FieldParamLiterals(fields, dateTimeSettings));
    }

    @Override
    public String literal(final String field, final String text) {
        final FieldType type = type(field);
        if (type == null || isText(type)) {
            return StroomQLLiterals.quote(text);
        }
        final String literal = read(type, text.trim());
        if (literal == null) {
            throw new IllegalArgumentException("The value '" + text + "' of a parameter can't be read as "
                                               + article(type.getDisplayValue()) + " for the field '" + field
                                               + "'");
        }
        return literal;
    }

    /// Splits the value of a parameter of `in`: a datetime's at the commas that aren't in brackets or quotes, as
    /// a date term's are, so that `floor(now(), 1d)` is one value, and any other at each comma.
    @Override
    public List<String> split(final String field, final String text) {
        return type(field) == FieldType.DATE
                ? Arrays.asList(DateExpressionParser.splitValues(text))
                : ParamLiterals.super.split(field, text);
    }

    @Override
    public boolean isText(final String field) {
        final FieldType type = type(field);
        return type == null || isText(type);
    }

    // The literal of a value of a type, written as StroomQL writes it in a term, or null if it can't be read.
    private String read(final FieldType type, final String text) {
        return switch (type) {
            case ID, INTEGER, LONG -> {
                final Long value = TextReader.readLong(text);
                yield value == null
                        ? null
                        : value.toString();
            }
            case FLOAT, DOUBLE -> {
                final Double value = TextReader.readDouble(text);
                yield value == null || !Double.isFinite(value)
                        ? null
                        : decimal(new BigDecimal(Double.toString(value)));
            }
            case DECIMAL -> {
                final BigDecimal value = TextReader.readDecimal(text);
                yield value == null
                        ? null
                        : decimal(value);
            }
            case BOOLEAN -> {
                final Boolean value = TextReader.readBoolean(text);
                yield value == null
                        ? null
                        : value.toString();
            }
            case DATE -> dateTime(text);
            case DAY -> {
                final LocalDate value = TextReader.readDate(text);
                yield value == null
                        ? null
                        : written(ValDate.create(value));
            }
            case DURATION -> {
                final Duration value = TextReader.readDuration(text);
                yield value == null
                        ? null
                        : TimeLiteral.formatCompound(value);
            }
            // There is no literal of an IP address, so it is written as text, as StroomQL writes one.
            case IPV4_ADDRESS -> {
                final InetAddress value = TextReader.readIp(text);
                yield value == null
                        ? null
                        : StroomQLLiterals.quote(text);
            }
            default -> StroomQLLiterals.quote(text);
        };
    }

    // A date or a datetime as StroomQL makes it, as date('2024-07-01'), as neither has a literal.
    private static String written(final Val val) {
        final StringBuilder sb = new StringBuilder();
        val.appendString(sb);
        return sb.toString();
    }

    // A datetime, as a date term is read, which can be relative, as `startOfDay() - P1W`, written as an instant in UTC.
    private String dateTime(final String text) {
        if (text.isEmpty()) {
            return null;
        }
        try {
            return DateExpressionParser.parse(text, dateTimeSettings)
                    .map(dateTime -> written(ValDateTime.create(dateTime.toInstant())))
                    .orElse(null);
        } catch (final RuntimeException e) {
            // What the parser of date terms can't read is refused, as any value that can't be read is.
            return null;
        }
    }

    // A number written out in full, with a point, as StroomQL writes a decimal in a term.
    private static String decimal(final BigDecimal decimal) {
        final String text = decimal.signum() == 0
                ? "0"
                : decimal.stripTrailingZeros().toPlainString();
        return text.indexOf('.') < 0
                ? text + ".0"
                : text;
    }

    private FieldType type(final String field) {
        if (field == null) {
            return null;
        }
        final FieldType type = types.get(field.trim());
        return type != null
                ? type
                : types.get(key(field));
    }

    private static boolean isText(final FieldType type) {
        return switch (type) {
            case ID, INTEGER, LONG, FLOAT, DOUBLE, DECIMAL, BOOLEAN, DATE, DAY, DURATION, IPV4_ADDRESS -> false;
            default -> true;
        };
    }

    // A name of a field in another case is found too, if no field has it in the case it is written in.
    private static String key(final String field) {
        return field.trim().toLowerCase(Locale.ROOT);
    }

    private static String article(final String type) {
        final String lower = type.toLowerCase(Locale.ROOT);
        return "aeiou".indexOf(lower.charAt(0)) >= 0
                ? "an " + lower
                : "a " + lower;
    }
}
