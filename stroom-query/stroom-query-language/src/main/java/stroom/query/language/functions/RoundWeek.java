/*
 * Copyright 2020 Crown Copyright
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

import java.time.Period;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = RoundWeek.NAME,
        commonCategory = FunctionCategory.DATE,
        commonSubCategories = AbstractRoundDateTime.ROUND_SUB_CATEGORY,
        commonReturnType = ValDateTime.class,
        commonReturnDescription = "The result date and time.",
        signatures = @FunctionSignature(
                description = "Rounds the supplied time up or down to the nearest start of a week, in the time zone " +
                        "of the query. Halfway is rounded up. Weeks start on a Monday.",
                args = @FunctionArg(
                        name = "time",
                        description = "The date, a number of milliseconds since the epoch (1 Jan 1970), or text of " +
                                "either. Text that is not a date gives a null. " + DateReader.TEXT_HELP,
                        argType = Val.class)))
class RoundWeek extends AbstractRoundDateTime {

    static final String NAME = "roundWeek";

    public RoundWeek(final ExpressionContext expressionContext, final String name) {
        super(expressionContext, name);
    }

    @Override
    protected DateTimeAdjuster getAdjuster() {
        final TimeRounder timeRounder = TimeRounder.ofPeriod(Mode.ROUND, Period.ofWeeks(1), null);
        return timeRounder::round;
    }
}
