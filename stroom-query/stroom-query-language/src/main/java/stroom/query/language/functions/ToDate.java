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
import java.time.ZoneOffset;
import java.util.function.Supplier;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = ToDate.NAME,
        commonCategory = FunctionCategory.CAST,
        commonReturnType = ValDate.class,
        commonReturnDescription = "The value as a date, a day with no time, or null if it can't be read as one.",
        signatures = @FunctionSignature(
                description = "Converts a value to a date, a day with no time. Text is an ISO 8601 day, such as " +
                              "'2024-07-01', and null if it isn't one. A datetime is its day in a time zone. Use " +
                              "toDateTime() for text with a time, and toDate(toDateTime(x)) for the day of it.",
                args = {
                        @FunctionArg(
                                name = "value",
                                argType = Val.class,
                                description = "Field, the result of another function or a constant."),
                        @FunctionArg(
                                name = "timezone",
                                argType = ValString.class,
                                isOptional = true,
                                description = "The time zone, e.g. 'Europe/London', which can be a field. The time " +
                                              "zone of the query if it is not given. A datetime is its day " +
                                              "in it.")}))
class ToDate extends AbstractCalendarFunction {

    static final String NAME = "toDate";

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression, such as the time zone of the query.
    /// @param name              The name the function was called by.
    public ToDate(final ExpressionContext expressionContext, final String name) {
        super(expressionContext, name, 1, 2);
    }

    @Override
    public void setParams(final Param[] params) throws ParseException {
        super.setParams(params);
        ToDateTime.refuseBlank(params[0], Type.DATE);
    }

    @Override
    int getZonePos(final Param[] params) {
        return 1;
    }

    @Override
    void checkConstant(final int pos, final Val val) {
        if (pos == 0) {
            final Val cast = Casts.toDate(val, () -> ZoneOffset.UTC);
            if (cast.type().isNull() && val instanceof ValString
                && Casts.toDateTime(val, () -> ZoneOffset.UTC, () -> ZoneOffset.UTC) instanceof ValDateTime) {
                throw new IllegalArgumentException("'" + val + "' has a time, so isn't a date. Use toDateTime() "
                                                   + "for it, or toDate(toDateTime(x)) for its day");
            }
            ToDateTime.check(cast, val, Type.DATE);
        }
    }

    @Override
    Val evaluate(final Val[] vals, final Supplier<ZoneId> zone) {
        return Casts.toDate(vals[0], zone);
    }
}
