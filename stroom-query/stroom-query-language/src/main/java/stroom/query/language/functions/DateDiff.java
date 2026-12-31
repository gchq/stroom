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

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.function.Supplier;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = DateDiff.NAME,
        commonCategory = FunctionCategory.DATE,
        commonSubCategories = "Calendar",
        commonReturnType = ValLong.class,
        commonReturnDescription = "The number of whole units.",
        signatures = @FunctionSignature(
                description = "Counts the whole units from one date to another. Days and longer units are counted on " +
                        "the calendar in a time zone, and shorter units are exact. 31 January to 1 February is 0 " +
                        "whole months. To count the months that start between two dates use dateDiff('month', " +
                        "startOfMonth(start), startOfMonth(end)), or dateTimeDiff('month', end, start), which " +
                        "counts the " +
                        "boundaries between them.",
                args = {
                        @FunctionArg(
                                name = "unit",
                                argType = ValString.class,
                                description = "The unit to count, which is one of year, quarter, month, week, " +
                                              "day, hour, minute, second and millisecond."),
                        @FunctionArg(
                                name = "start",
                                argType = {ValDate.class, ValDateTime.class},
                                description = "The date to count from. " + DateReader.DAY_HELP),
                        @FunctionArg(
                                name = "end",
                                argType = {ValDate.class, ValDateTime.class},
                                description = "The date to count to. " + DateReader.DAY_HELP),
                        @FunctionArg(
                                name = "timezone",
                                argType = ValString.class,
                                isOptional = true,
                                description = "The time zone, e.g. 'Europe/London', which can be a field. The time " +
                                              "zone of the query if it is not given. Text of a date with no " +
                                              "offset is in the given time zone.")}))
class DateDiff extends AbstractCalendarFunction {

    static final String NAME = "dateDiff";

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression, such as the time zone of the query.
    /// @param name              The name the function was called by.
    public DateDiff(final ExpressionContext expressionContext, final String name) {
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
            DateDiffUnit.fromName(val.toString());
        } else {
            DateReader.check(val);
        }
    }

    @Override
    Val evaluate(final Val[] vals, final Supplier<ZoneId> zone) {
        final DateDiffUnit unit = DateDiffUnit.fromName(vals[0].toString());
        final Instant start = DateReader.readInstant(vals[1], zone);
        final Instant end = DateReader.readInstant(vals[2], zone);
        // The units that are exact are the same in every time zone.
        final ZoneId zoneId = unit.isExact()
                ? ZoneOffset.UTC
                : zone.get();
        return ValLong.create(unit.between(start.atZone(zoneId), end.atZone(zoneId)));
    }
}
