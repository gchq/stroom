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
import stroom.query.language.types.ClockReading;

import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneId;
import java.util.function.Supplier;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = StartOfDay.NAME,
        commonCategory = FunctionCategory.DATE,
        commonSubCategories = AbstractStartOf.SUB_CATEGORY,
        commonReturnType = ValDateTime.class,
        commonReturnDescription = "The start of the day, which is always a datetime.",
        signatures = {
                @FunctionSignature(
                        description = "Gives the start of the current day, on the clock of the time zone of the "
                                      + "query.",
                        args = {}),
                @FunctionSignature(
                        description = "Gives the start of the current day, on the clock of a time zone, as in "
                                      + "startOfDay('UTC').",
                        args = @FunctionArg(
                                name = "timezone",
                                argType = ValString.class,
                                description = AbstractStartOf.ZONE_HELP)),
                @FunctionSignature(
                        description = "Gives the start of the day of a datetime, on the clock of the time "
                                      + "zone. It is floor(x, P1D). Of a date it is how a date becomes a "
                                      + "datetime: the start of that day in the time zone. The start of a day "
                                      + "is one instant: the earlier where midnight happens twice, and the "
                                      + "moment of the change where the clocks skip midnight. There is no "
                                      + "endOf: the end of a day is startOfDay(date(x) + P1D).",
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
class StartOfDay extends AbstractStartOf {

    static final String NAME = "startOfDay";
    private static final Period SIZE = Period.ofDays(1);

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression, which has the time now and the context zone.
    /// @param name              The name the function was called by.
    public StartOfDay(final ExpressionContext expressionContext, final String name) {
        super(expressionContext, name);
    }

    // The time zone picks the instant of the start of a date.
    @Override
    boolean zoneAppliesToDates() {
        return true;
    }

    @Override
    Val ofDateTime(final Instant instant, final ZoneId zone) {
        return ValDateTime.create(TimeRounder.onCalendar(Mode.FLOOR, instant, SIZE, null, zone));
    }

    @Override
    Val ofDate(final LocalDate date, final Supplier<ZoneId> zone) {
        return ValDateTime.create(of(date, zone.get()));
    }

    /// Gives the start of a day, which is how a date becomes a datetime: the instant of its midnight on the clock
    /// of a time zone, which is one instant, as every multiple is.
    ///
    /// @param date The date.
    /// @param zone The time zone of the clock.
    /// @return The start of the day.
    static Instant of(final LocalDate date, final ZoneId zone) {
        return ClockReading.multiple(date.atStartOfDay(), zone);
    }

    @Override
    Type typeOfDate() {
        return Type.DATETIME;
    }
}
