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
        name = DateTimeDiff.NAME,
        aliases = DateTimeDiff.ALIAS,
        commonCategory = FunctionCategory.DATE,
        commonSubCategories = "Calendar",
        commonReturnType = ValLong.class,
        commonReturnDescription = "The number of boundaries of the part between them, negative if the first is "
                                  + "before the second.",
        signatures = @FunctionSignature(
                description = "Counts how many of a part of the calendar or the clock begin after one date and up "
                              + "to another, as Kusto's datetime_diff does, so dateTimeDiff('day', a, b) is the "
                              + "number of midnights from b to a, and dateTimeDiff('month', 2024-02-01, 2024-01-31) "
                              + "is 1. They are counted on the calendar and the clock of the time zone. A week "
                              + "begins on a Monday, as in ISO 8601 and the rest of Stroom, where Kusto's begins on "
                              + "a Sunday. dateDiff() counts whole units instead.",
                args = {
                        @FunctionArg(
                                name = "part",
                                argType = ValString.class,
                                description = "The part to count, in any case, which is one of year, quarter, " +
                                              "month, week, day, " +
                                              "hour, minute, second, millisecond, microsecond and nanosecond."),
                        @FunctionArg(
                                name = "date1",
                                argType = {ValDate.class, ValDateTime.class},
                                description = "The date or datetime to count to. A date is midnight in the time "
                                              + "zone. " + DateReader.DAY_HELP),
                        @FunctionArg(
                                name = "date2",
                                argType = {ValDate.class, ValDateTime.class},
                                description = "The date or datetime to count from. A date is midnight in the "
                                              + "time zone. " + DateReader.DAY_HELP),
                        @FunctionArg(
                                name = "timezone",
                                argType = ValString.class,
                                isOptional = true,
                                description = "The time zone, e.g. 'Europe/London', which can be a field. The time "
                                              + "zone of the query if it is not given. Text of a date with no "
                                              + "offset is in the given time zone.")}))
class DateTimeDiff extends AbstractCalendarFunction {

    static final String NAME = "dateTimeDiff";
    static final String ALIAS = "datetime_diff";

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression, such as the time zone of the query.
    /// @param name              The name the function was called by.
    public DateTimeDiff(final ExpressionContext expressionContext, final String name) {
        super(expressionContext, name, 3, 4);
    }

    @Override
    int getZonePos(final Param[] params) {
        return 3;
    }

    // A date is its midnight in the time zone, so the zone picks the instants that are counted between.
    @Override
    boolean zoneAppliesToDates() {
        return true;
    }

    @Override
    void checkConstant(final int pos, final Val val) {
        if (pos == 0) {
            DateTimeDiffPart.fromName(val.toString());
        } else {
            DateReader.check(val);
        }
    }

    @Override
    Val evaluate(final Val[] vals, final Supplier<ZoneId> zone) {
        final DateTimeDiffPart part = DateTimeDiffPart.fromName(vals[0].toString());
        final ZonedDateTime date1 = DateReader.read(vals[1], zone);
        final ZonedDateTime date2 = DateReader.read(vals[2], zone);
        return ValLong.create(part.between(date2, date1));
    }
}
