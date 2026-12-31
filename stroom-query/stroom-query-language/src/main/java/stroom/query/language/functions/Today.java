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

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.function.Supplier;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = Today.NAME,
        commonCategory = FunctionCategory.DATE,
        commonSubCategories = AbstractStartOf.SUB_CATEGORY,
        commonReturnType = ValDate.class,
        commonReturnDescription = "The date now.",
        signatures = @FunctionSignature(
                description = "Gives the date now, in a time zone. A search works it out once, from the time that "
                              + "it started. Yesterday is today() - P1D, and the start of today is startOfDay().",
                args = @FunctionArg(
                        name = "timezone",
                        argType = ValString.class,
                        isOptional = true,
                        description = "The time zone of the clock: 'UTC', an offset such as '+01:00', or a place "
                                      + "such as 'Europe/London'. The time zone of the query if it is not "
                                      + "given.")))
class Today extends AbstractCalendarFunction {

    static final String NAME = "today";

    private final ExpressionContext expressionContext;

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression, which has the time now and the context zone.
    /// @param name              The name the function was called by.
    public Today(final ExpressionContext expressionContext, final String name) {
        super(expressionContext, name, 0, 1);
        this.expressionContext = expressionContext;
    }

    @Override
    int getZonePos(final Param[] params) {
        return 0;
    }

    @Override
    Val evaluate(final Val[] vals, final Supplier<ZoneId> zone) {
        return ValDate.create(LocalDate.ofInstant(Now.instant(expressionContext), zone.get()));
    }
}
