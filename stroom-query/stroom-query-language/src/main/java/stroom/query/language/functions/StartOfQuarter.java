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

import stroom.query.language.functions.TimeRounder.Mode;

import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneId;
import java.util.function.Supplier;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = StartOfQuarter.NAME,
        commonCategory = FunctionCategory.DATE,
        commonSubCategories = AbstractStartOf.SUB_CATEGORY,
        commonReturnType = Val.class,
        commonReturnDescription = "The start of the quarter: a datetime for a datetime, and a date for a date.",
        signatures = {
                @FunctionSignature(
                        description = "Gives the start of the current quarter, on the clock of the time zone of the "
                                      + "query.",
                        args = {}),
                @FunctionSignature(
                        description = "Gives the start of the current quarter, on the clock of a time zone, as in "
                                      + "startOfQuarter('UTC').",
                        args = @FunctionArg(
                                name = "timezone",
                                argType = ValString.class,
                                description = AbstractStartOf.ZONE_HELP)),
                @FunctionSignature(
                        description = "Gives the start of the quarter of a datetime, on the clock of the time "
                                      + "zone, which is a datetime. Of a date it gives a date, and a time zone "
                                      + "with a date is refused. It is floor(x, P3M): a quarter starts in "
                                      + "January, April, July or October. There is no endOf: the end of a "
                                      + "quarter is the start of the next, as in startOfQuarter(x) + P3M.",
                        args = {
                                @FunctionArg(
                                        name = "value",
                                        argType = {ValDateTime.class, ValDate.class},
                                        description = AbstractStartOf.VALUE_HELP),
                                @FunctionArg(
                                        name = "timezone",
                                        argType = ValString.class,
                                        isOptional = true,
                                        description = AbstractStartOf.ZONE_HELP)})})
class StartOfQuarter extends AbstractStartOf {

    static final String NAME = "startOfQuarter";
    private static final Period SIZE = Period.ofMonths(3);

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression, which has the time now and the context zone.
    /// @param name              The name the function was called by.
    public StartOfQuarter(final ExpressionContext expressionContext, final String name) {
        super(expressionContext, name);
    }

    @Override
    Val ofDateTime(final Instant instant, final ZoneId zone) {
        return ValDateTime.create(TimeRounder.onCalendar(Mode.FLOOR, instant, SIZE, null, zone));
    }

    @Override
    Val ofDate(final LocalDate date, final Supplier<ZoneId> zone) {
        return ValDate.create(TimeRounder.onCalendar(Mode.FLOOR, date, SIZE, null));
    }
}
