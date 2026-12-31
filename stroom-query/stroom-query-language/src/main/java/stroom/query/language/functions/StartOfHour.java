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

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.function.Supplier;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = StartOfHour.NAME,
        commonCategory = FunctionCategory.DATE,
        commonSubCategories = AbstractStartOf.SUB_CATEGORY,
        commonReturnType = ValDateTime.class,
        commonReturnDescription = "The start of the local hour.",
        signatures = {
                @FunctionSignature(
                        description = "Gives the start of the current local hour, on the clock of the time zone of the "
                                      + "query.",
                        args = {}),
                @FunctionSignature(
                        description = "Gives the start of the current local hour, on the clock of a time zone, as in "
                                      + "startOfHour('UTC').",
                        args = @FunctionArg(
                                name = "timezone",
                                argType = ValString.class,
                                description = AbstractStartOf.ZONE_HELP)),
                @FunctionSignature(
                        description = "Gives the start of the local hour of a datetime, on the clock of the "
                                      + "time zone. It is floorClock(x, 1h). Real hours are floor(x, 1h), which "
                                      + "is the same wherever the offset of the time zone is a whole number of "
                                      + "hours and the clocks aren't changing. A date is refused, as it has no "
                                      + "time of day.",
                        args = {
                                @FunctionArg(
                                        name = "value",
                                        argType = ValDateTime.class,
                                        description = AbstractStartOf.VALUE_HELP),
                                @FunctionArg(
                                        name = "timezone",
                                        argType = ValString.class,
                                        isOptional = true,
                                        description = AbstractStartOf.ZONE_HELP)})})
class StartOfHour extends AbstractStartOf {

    static final String NAME = "startOfHour";
    private static final Duration SIZE = Duration.ofHours(1);

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression, which has the time now and the context zone.
    /// @param name              The name the function was called by.
    public StartOfHour(final ExpressionContext expressionContext, final String name) {
        super(expressionContext, name);
    }

    @Override
    Val ofDateTime(final Instant instant, final ZoneId zone) {
        return ValDateTime.create(TimeRounder.onClock(Mode.FLOOR, NAME, instant, SIZE, Duration.ZERO, zone));
    }

    @Override
    Val ofDate(final LocalDate date, final Supplier<ZoneId> zone) {
        throw new IllegalArgumentException(refuseDate());
    }

    @Override
    String refuseDate() {
        return "A date has no time of day, so '" + NAME + "' takes a datetime. The start of its day is "
               + "startOfDay(Day)";
    }

    @Override
    Type typeOfDate() {
        return null;
    }
}
