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

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.function.Supplier;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = DatePart.NAME,
        commonCategory = FunctionCategory.DATE,
        commonSubCategories = "Calendar",
        commonReturnType = ValInteger.class,
        commonReturnDescription = "The part of the date.",
        signatures = @FunctionSignature(
                description = "Gets a part of a date, as it is in a time zone.",
                args = {
                        @FunctionArg(
                                name = "time",
                                argType = ValDateTime.class,
                                description = "The date and time. " + DateReader.TEXT_HELP),
                        @FunctionArg(
                                name = "part",
                                argType = ValString.class,
                                description = "The part to get, which is one of year, quarter, month, " +
                                              "dayOfMonth, dayOfWeek, dayOfYear, weekOfYear, weekBasedYear, " +
                                              "hour, minute, second and millisecond."),
                        @FunctionArg(
                                name = "timezone",
                                argType = ValString.class,
                                isOptional = true,
                                description = "The time zone, e.g. 'Europe/London', which can be a field. The time " +
                                              "zone of the query if it is not given. Text of a date with no " +
                                              "offset is in the given time zone.")}))
class DatePart extends AbstractCalendarFunction {

    static final String NAME = "datePart";

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression, such as the time zone of the query.
    /// @param name              The name the function was called by.
    public DatePart(final ExpressionContext expressionContext, final String name) {
        super(expressionContext, name, 2, 3);
    }

    @Override
    int getZonePos(final Param[] params) {
        return 2;
    }

    @Override
    boolean isDate(final int pos) {
        return pos == 0;
    }

    @Override
    void checkConstant(final int pos, final Val val) {
        if (pos == 1) {
            DateField.fromName(val.toString());
        } else {
            DateReader.check(val);
        }
    }

    @Override
    Val evaluate(final Val[] vals, final Supplier<ZoneId> zone) {
        final ZonedDateTime time = DateReader.read(vals[0], zone);
        return DateField.fromName(vals[1].toString()).get(time);
    }
}
