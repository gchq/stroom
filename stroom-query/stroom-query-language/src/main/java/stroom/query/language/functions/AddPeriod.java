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
import java.util.function.Supplier;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = AddPeriod.NAME,
        commonCategory = FunctionCategory.DATE,
        commonSubCategories = "Calendar",
        commonReturnType = Val.class,
        commonReturnDescription = "The datetime or the date that is the period later.",
        signatures = @FunctionSignature(
                description = "Moves a datetime by a period, which is a step of the calendar, on the clock of a "
                              + "time zone. The years and months are added to the reading of the local clock, "
                              + "where a day that the month doesn't have becomes its last day, then the days, and "
                              + "the result is made a datetime once. A time that the clocks skip moves forward by "
                              + "the length of the gap, and one that happens twice keeps the offset that the "
                              + "datetime had. Time + P1D is addPeriod(Time, P1D), in the time zone of the query, "
                              + "and a period is taken away by giving a negative one, as in "
                              + "addPeriod(now(), -P1M, 'UTC'). Of a date it gives a date, as Day + P1M does, and "
                              + "a time zone is refused. Exact time is added with a duration, as in Time + 24h.",
                args = {
                        @FunctionArg(
                                name = "value",
                                argType = {ValDateTime.class, ValDate.class},
                                description = "The datetime or the date to move."),
                        @FunctionArg(
                                name = "period",
                                argType = ValPeriod.class,
                                description = "The period to move it by, with its signs, e.g. P1M, -P1D or "
                                              + "n * P1W."),
                        @FunctionArg(
                                name = "timezone",
                                argType = ValString.class,
                                isOptional = true,
                                description = "The time zone of the clock: 'UTC', an offset such as '+01:00', or a "
                                              + "place such as 'Europe/London'. The time zone of the query if it "
                                              + "is not given.")}))
class AddPeriod extends AbstractCalendarFunction {

    static final String NAME = "addPeriod";
    private static final String DURATION_REFUSED =
            "'addPeriod' takes a period, as P1D or P1M, and not a duration. A duration is exact time, and is added "
            + "with '+', as in Time + 1h";

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression, which has the context zone.
    /// @param name              The name the function was called by.
    public AddPeriod(final ExpressionContext expressionContext, final String name) {
        super(expressionContext, name, 2, 3);
    }

    @Override
    public void setParams(final Param[] params) throws ParseException {
        // A duration is refused with what to write, and not only with the type that is taken.
        if (params.length > 1 && StaticTypes.valueOf(params[1]) == Type.DURATION) {
            throw new ParseException(DURATION_REFUSED, 0);
        }
        super.setParams(params);
    }

    @Override
    int getZonePos(final Param[] params) {
        return 2;
    }

    @Override
    void checkConstant(final int pos, final Val val) {
        if (pos == 1) {
            toPeriod(val);
        } else if (!(val instanceof ValDate) && !(val instanceof ValDateTime)) {
            throw new IllegalArgumentException(ArgTypes.notTaken(name, val, "a date or a datetime", null));
        }
    }

    private ValPeriod toPeriod(final Val val) {
        if (val instanceof final ValPeriod period) {
            return period;
        }
        throw new IllegalArgumentException(val instanceof ValDuration
                ? DURATION_REFUSED
                : ArgTypes.notTaken(name, val, "a period", null));
    }

    @Override
    Val evaluate(final Val[] vals, final Supplier<ZoneId> zone) {
        final ValPeriod period = toPeriod(vals[1]);
        return switch (vals[0]) {
            case final ValDateTime dateTime -> ValDateTime.create(
                    DateArithmetic.addPeriod(dateTime.toInstant(), period.toPeriod(), zone.get()));
            case final ValDate date -> ValDate.create(DateArithmetic.addPeriod(date.getDate(), period.toPeriod()));
            default -> throw new IllegalArgumentException(
                    ArgTypes.notTaken(name, vals[0], "a date or a datetime", null));
        };
    }

    @Override
    Type resultType() {
        final Type type = StaticTypes.valueOf(params[0]);
        return type == Type.DATE || type == Type.DATETIME
                ? type
                : null;
    }
}
