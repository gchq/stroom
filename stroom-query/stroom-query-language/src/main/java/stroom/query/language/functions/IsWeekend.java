/*
 * Copyright 2025 Crown Copyright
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
import java.time.DayOfWeek;
import java.time.ZonedDateTime;

@FunctionDef(
        name = IsWeekend.NAME,
        commonCategory = FunctionCategory.DATE,
        commonSubCategories = "Variable",
        commonReturnType = ValBoolean.class,
        commonReturnDescription = "Is the date a weekend day or not.",
        signatures = @FunctionSignature(
                description = "Returns whether a date is on a Saturday or Sunday, in the time zone of the query.",
                args = @FunctionArg(
                        name = "time",
                        description = "The date, a number of milliseconds since the epoch (1 Jan 1970), or text of " +
                                "either. Text that is not a date gives a null. " + DateReader.TEXT_HELP,
                        argType = Val.class)))
class IsWeekend extends AbstractDateTimeFunction {

    static final String NAME = "isWeekend";
    private Function function;

    public IsWeekend(final ExpressionContext expressionContext, final String name) {
        super(expressionContext, name, 1, 1);
    }

    @Override
    public void setParams(final Param[] params) throws ParseException {
        super.setParams(params);

        final Param param = params[0];
        if (param instanceof Function) {
            function = (Function) param;
        } else {
            function = new StaticValueFunction((Val) param);
        }
    }

    @Override
    public Generator createGenerator() {
        final Generator childGenerator = function.createGenerator();
        return new RoundGenerator(childGenerator, this::calc);
    }

    @Override
    public boolean hasAggregate() {
        return function.hasAggregate();
    }

    @Override
    public boolean requiresChildData() {
        return function.requiresChildData();
    }

    public Val calc(final Val value) {
        try {
            // Text written in the expression is in the time zone of the query, as its author wrote it.
            final ZonedDateTime dateTime = DateReader.readIfDate(value, DateReader.isWritten(params[0])
                    ? DateReader.authorZone(queryZone)
                    : queryZone);
            if (dateTime == null) {
                return ValNull.INSTANCE;
            }
            final DayOfWeek dayOfWeek = dateTime.getDayOfWeek();
            return ValBoolean.create(DayOfWeek.SATURDAY.equals(dayOfWeek) || DayOfWeek.SUNDAY.equals(dayOfWeek));
        } catch (final RuntimeException e) {
            return ValErr.create(e.getMessage());
        }
    }
}
