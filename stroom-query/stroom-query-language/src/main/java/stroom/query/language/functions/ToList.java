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

import java.text.ParseException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/// `toList(x)`, which makes a list of JSON that is one, or of another value a list of one, and
/// `toList(x, 'string')`, which casts each value to a type, as `toList(doc['groups'], 'string')`.
@SuppressWarnings("unused") // Used by FunctionFactory
@FunctionDef(
        name = ToList.NAME,
        commonCategory = FunctionCategory.CAST,
        commonReturnType = ValList.class,
        commonReturnDescription = "The list, or null if the value isn't one.",
        signatures = {
                @FunctionSignature(
                        description = "Makes a list. A list is itself, JSON that is a list is a list of its values, "
                                      + "as JSON, JSON that isn't a list is null, and any other value is a list "
                                      + "of one.",
                        args = {
                                @FunctionArg(
                                        name = "value",
                                        description = "A list, JSON or any other value.",
                                        argType = Val.class)}),
                @FunctionSignature(
                        description = "Makes a list, as toList(value) does, and casts each of its values to a type, "
                                      + "as the cast to it does, as in toList(doc['groups'], 'string'). JSON is "
                                      + "cast to a date, datetime, duration, period or IP address by its text.",
                        args = {
                                @FunctionArg(
                                        name = "value",
                                        description = "A list, JSON or any other value.",
                                        argType = Val.class),
                                @FunctionArg(
                                        name = "type",
                                        description = "The name of the type of the values, in quotes, as typeOf() "
                                                      + "gives it: string, boolean, long, double, decimal, date, "
                                                      + "datetime, duration, period, ip or json.",
                                        argType = ValString.class,
                                        allowedValues = {"string", "boolean", "long", "double", "decimal", "date",
                                                "datetime", "duration", "period", "ip", "json"})})})
class ToList extends AbstractValuesFunction {

    static final String NAME = "toList";

    private static final List<Type> TYPES = List.of(Type.STRING, Type.BOOLEAN, Type.LONG, Type.DOUBLE, Type.DECIMAL,
            Type.DATE, Type.DATETIME, Type.DURATION, Type.PERIOD, Type.IP, Type.JSON);

    private final Supplier<ZoneId> zone;
    private UnaryOperator<Val> cast;

    /// Creates the function.
    ///
    /// @param expressionContext The context, whose time zone a date or datetime is read in.
    /// @param name              The name the function was called by.
    public ToList(final ExpressionContext expressionContext, final String name) {
        super(name, 1, 2);
        zone = new QueryZone(expressionContext);
    }

    @Override
    void check(final Param[] params) throws ParseException {
        if (params.length < 2) {
            return;
        }
        if (!(params[1] instanceof final ValString typeName)) {
            throw new ParseException("The type of the values of toList() is written in quotes, as in "
                                     + "toList(x, 'string')", 0);
        }
        final Type type = typeNamed(typeName.toString());
        if (type == null) {
            final List<String> names = new ArrayList<>(TYPES.size());
            TYPES.forEach(each -> names.add(TypeOf.name(each)));
            throw new ParseException("toList() can't cast to '" + typeName + "'. Name one of " + names, 0);
        }
        cast = castTo(type);
        if (type != Type.STRING && type != Type.JSON && type != Type.BOOLEAN && !type.isNumber()) {
            // JSON is cast to a boolean or a number, and its text to other types, as in toDate(toString(x)).
            final UnaryOperator<Val> castOfText = cast;
            cast = val -> castOfText.apply(val instanceof ValJson
                    ? Casts.toText(val)
                    : val);
        }
    }

    @Override
    Val apply(final Val[] vals) {
        return Casts.toList(vals[0], cast);
    }

    private static Type typeNamed(final String name) {
        for (final Type type : TYPES) {
            if (TypeOf.name(type).equalsIgnoreCase(name)) {
                return type;
            }
        }
        return null;
    }

    // The cast to a type, as its own function casts
    private UnaryOperator<Val> castTo(final Type type) {
        return switch (type) {
            case STRING -> Casts::toText;
            case BOOLEAN -> Casts::toBoolean;
            case LONG -> Casts::toLong;
            case DOUBLE -> Casts::toDouble;
            case DECIMAL -> Casts::toDecimal;
            case DATE -> val -> Casts.toDate(val, zone);
            case DATETIME -> val -> Casts.toDateTime(val, zone, DateReader.textZone(zone));
            case DURATION -> Casts::toDuration;
            case PERIOD -> Casts::toPeriod;
            case IP -> Casts::toIp;
            case JSON -> Casts::toJson;
            default -> throw new IllegalArgumentException("No cast to " + type);
        };
    }
}
