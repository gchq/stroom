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

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = PeriodFunction.NAME,
        commonCategory = FunctionCategory.DATE,
        commonSubCategories = "Period",
        commonReturnType = ValPeriod.class,
        commonReturnDescription = "The period, a step of the calendar.",
        signatures = @FunctionSignature(
                description = "Makes a period from whole numbers of years, months and days, which can be negative, "
                              + "as in period(0, 1, -3). It needs all three. A literal is shorter where the signs "
                              + "are the same, as in P1M or -P3D. A number of one unit is a multiplication, as in "
                              + "n * P1M or n * P1D, and the text of a field is read by parsePeriod().",
                args = {
                        @FunctionArg(
                                name = "years",
                                argType = ValLong.class,
                                description = "The years, each of 12 calendar months."),
                        @FunctionArg(
                                name = "months",
                                argType = ValLong.class,
                                description = "The calendar months."),
                        @FunctionArg(
                                name = "days",
                                argType = ValLong.class,
                                description = "The calendar days.")}))
class PeriodFunction extends AbstractConstructorFunction {

    static final String NAME = "period";
    private static final int PARTS = 3;
    private static final String[] PART_NAMES = {"years", "months", "days"};

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression.
    /// @param name              The name the function was called by.
    public PeriodFunction(final ExpressionContext expressionContext, final String name) {
        // Fewer are taken only to say that it needs all three.
        super(name, 0, PARTS);
    }

    @Override
    void check(final Param[] params) throws ParseException {
        if (params.length != PARTS) {
            // The function of this name that gave the value of an earlier window took one or two arguments.
            final String earlierWindow = params.length == 0
                    ? ""
                    : ". To get the value of an earlier window, use lag(), as in lag(count(), 1)";
            throw new ParseException("'" + name + "' needs years, months and days, all three, as period(1) "
                                     + "wouldn't say its unit. A number of one unit is a multiplication, as in "
                                     + "n * P1M" + earlierWindow, 0);
        }
    }

    @Override
    Val make(final Val[] vals) {
        final int years = AbstractCalendarFunction.toInt(vals[0], PART_NAMES[0]);
        final int months = AbstractCalendarFunction.toInt(vals[1], PART_NAMES[1]);
        final int days = AbstractCalendarFunction.toInt(vals[2], PART_NAMES[2]);
        try {
            return ValPeriod.create(years, months, days);
        } catch (final ArithmeticException e) {
            throw new IllegalArgumentException("The period has more months than a period holds");
        }
    }
}
