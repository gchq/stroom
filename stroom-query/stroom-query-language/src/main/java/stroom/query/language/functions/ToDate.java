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
import java.util.function.Supplier;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = ToDate.NAME,
        commonCategory = FunctionCategory.CAST,
        commonReturnType = ValDateTime.class,
        commonReturnDescription = "The value as the date type.",
        signatures = @FunctionSignature(
                description = "Converts the supplied value to a date (if it can be). A number is " +
                              "milliseconds since the epoch, and text is an ISO 8601 date with " +
                              "an optional time and offset. " + DateReader.TEXT_HELP + " Data that doesn't say its " +
                              "time zone is in UTC, as a cast in Kusto is, so that it doesn't depend on who reads it.",
                args = {
                        @FunctionArg(
                                name = "value",
                                argType = Val.class,
                                description = "Field, the result of another function or a constant.")}))
class ToDate extends AbstractCalendarFunction {

    static final String NAME = "toDate";

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression, such as the time zone of the query.
    /// @param name              The name the function was called by.
    public ToDate(final ExpressionContext expressionContext, final String name) {
        super(expressionContext, name, 1, 1);
    }

    @Override
    int getZonePos(final Param[] params) {
        return NO_ZONE;
    }

    @Override
    boolean isDate(final int pos) {
        return pos == 0;
    }

    @Override
    void checkConstant(final int pos, final Val val) {
        DateReader.check(val);
    }

    @Override
    Val evaluate(final Val[] vals, final Supplier<ZoneId> zone) {
        return ValDateTime.create(DateReader.readInstant(vals[0], zone));
    }
}
