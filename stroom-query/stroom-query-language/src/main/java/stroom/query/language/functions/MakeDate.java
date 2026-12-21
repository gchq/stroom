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
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoField;
import java.util.function.Supplier;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = MakeDate.NAME,
        commonCategory = FunctionCategory.DATE,
        commonSubCategories = "Calendar",
        commonReturnType = ValDate.class,
        commonReturnDescription = "The date, a day with no time or time zone.",
        signatures = @FunctionSignature(
                description = "Makes a date, a day, from its year, month and day. Use makeDateTime() for a time of " +
                              "day or a time zone.",
                args = {
                        @FunctionArg(
                                name = "year",
                                argType = ValLong.class,
                                description = "The year, from 1 to 9999."),
                        @FunctionArg(
                                name = "month",
                                argType = ValLong.class,
                                description = "The month, from 1 to 12."),
                        @FunctionArg(
                                name = "day",
                                argType = ValLong.class,
                                description = "The day of the month, from 1.")}))
class MakeDate extends AbstractCalendarFunction {

    static final String NAME = "makeDate";
    private static final int PARTS = 3;
    private static final int MIN_YEAR = 1;
    private static final int MAX_YEAR = 9999;
    private static final String[] PART_NAMES = {"year", "month", "day"};
    private static final ChronoField[] PART_FIELDS = {
            ChronoField.YEAR,
            ChronoField.MONTH_OF_YEAR,
            ChronoField.DAY_OF_MONTH};

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression.
    /// @param name              The name the function was called by.
    public MakeDate(final ExpressionContext expressionContext, final String name) {
        // More parts are taken only to say that makeDateTime() is for them.
        super(expressionContext, name, PARTS, Integer.MAX_VALUE);
    }

    @Override
    public void setParams(final Param[] params) throws ParseException {
        if (params.length > PARTS) {
            throw new ParseException("'" + name + "' makes a date from a year, a month and a day. Use "
                                     + MakeDateTime.NAME + "() for a time of day or a time zone", 0);
        }
        super.setParams(params);
    }

    @Override
    int getZonePos(final Param[] params) {
        return NO_ZONE;
    }

    @Override
    void checkConstant(final int pos, final Val val) {
        final int part = toInt(val, PART_NAMES[pos]);
        PART_FIELDS[pos].checkValidIntValue(part);
        if (pos == 0 && (part < MIN_YEAR || part > MAX_YEAR)) {
            throw new DateTimeException("The year " + part + " is not in the years 1 to 9999");
        }
    }

    @Override
    Val evaluate(final Val[] vals, final Supplier<ZoneId> zone) {
        final int year = toInt(vals[0], PART_NAMES[0]);
        final int month = toInt(vals[1], PART_NAMES[1]);
        final int day = toInt(vals[2], PART_NAMES[2]);
        return ValDate.create(LocalDate.of(year, month, day));
    }
}
