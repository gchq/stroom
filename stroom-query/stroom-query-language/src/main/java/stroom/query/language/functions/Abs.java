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
        name = Abs.NAME,
        commonCategory = FunctionCategory.MATHEMATICS,
        commonReturnType = Val.class,
        commonReturnDescription = "The value without its sign.",
        signatures = @FunctionSignature(
                description = "Gets a number or a duration without its sign, as the same type, so abs(-5) is 5 and " +
                              "abs(EndTime - StartTime) is how long apart they are. A period is refused, as its " +
                              "months and days can have different signs. abs() of the smallest long is out of range, " +
                              "so is an error.",
                args = {
                        @FunctionArg(
                                name = "value",
                                description = "A number or a duration.",
                                argType = {ValNumber.class, ValDuration.class})}))
class Abs extends NumericFunction {

    static final String NAME = "abs";
    private static final Calc CALC = new Calc();

    /// Creates the function.
    ///
    /// @param name The name the function was called by.
    public Abs(final String name) {
        super(name, 1, 1);
    }

    @Override
    public void setParams(final Param[] params) throws ParseException {
        // A period is refused with what to write, and not only with the types that are taken.
        if (params.length == 1 && StaticTypes.valueOf(params[0]) == Type.PERIOD) {
            throw new ParseException(Calc.PERIOD_REFUSED, 0);
        }
        super.setParams(params);
    }

    @Override
    protected Calculator getCalculator() {
        return CALC;
    }

    // --------------------------------------------------------------------------------

    private static final class Calc extends Calculator {

        private static final String PERIOD_REFUSED =
                "abs() of a period is refused, as a period of mixed signs has no size. The days between two dates "
                + "without their sign are abs(daysBetween(a, b))";

        @Override
        Val calc(final Val current, final Val value) {
            if (!value.type().isValue()) {
                return value;
            }
            try {
                return calc(value);
            } catch (final ArithmeticException e) {
                return ValErr.create(e.getMessage());
            }
        }

        private static Val calc(final Val value) {
            if ((value instanceof ValDouble || value instanceof ValFloat) && Double.isNaN(value.toDouble())) {
                throw new ArithmeticException("abs() of a value that is not a number is not a number");
            }
            return switch (value) {
                case final ValDuration duration -> ValDuration.create(duration.toDuration().abs());
                case final ValDecimal decimal -> ValDecimal.create(decimal.getValue().abs());
                case final ValDouble ignored -> ValDouble.create(Math.abs(value.toDouble()));
                case final ValFloat ignored -> ValFloat.create(Math.abs(value.toFloat()));
                case final ValNumber ignored -> value.toLong() == Long.MIN_VALUE
                        ? ValErr.create("abs() of " + value + " is out of the range of a long")
                        : ValLong.create(Math.abs(value.toLong()));
                default -> refuse(value);
            };
        }

        private static Val refuse(final Val value) {
            return ValErr.create(value instanceof ValPeriod
                    ? PERIOD_REFUSED
                    : "abs() is of a number or a duration, and not " + Casts.lowerArticle(value.type()));
        }
    }
}
