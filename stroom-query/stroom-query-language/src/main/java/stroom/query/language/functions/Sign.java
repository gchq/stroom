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

import java.time.Duration;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = Sign.NAME,
        commonCategory = FunctionCategory.MATHEMATICS,
        commonReturnType = Val.class,
        commonReturnDescription = "The long -1, 0 or 1.",
        signatures = @FunctionSignature(
                description = "Gets the sign of a number or a duration as the long -1 if it is negative, 0 if it is " +
                              "zero and 1 if it is positive. A period is refused, as its months and days can have " +
                              "different signs.",
                args = {
                        @FunctionArg(
                                name = "value",
                                description = "A number or a duration.",
                                argType = {ValNumber.class, ValDuration.class})}))
class Sign extends NumericFunction {

    static final String NAME = "sign";
    private static final Calc CALC = new Calc();

    /// Creates the function.
    ///
    /// @param name The name the function was called by.
    public Sign(final String name) {
        super(name, 1, 1);
    }

    @Override
    protected Calculator getCalculator() {
        return CALC;
    }

    // --------------------------------------------------------------------------------

    private static final class Calc extends Calculator {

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
                throw new ArithmeticException("sign() of a value that is not a number is not a number");
            }
            return switch (value) {
                case final ValDuration duration -> ValLong.create(duration.toDuration().compareTo(Duration.ZERO) < 0
                        ? -1
                        : duration.toDuration().isZero()
                        ? 0
                        : 1);
                case final ValDecimal decimal -> ValLong.create(decimal.getValue().signum());
                case final ValDouble ignored -> ValLong.create((long) Math.signum(value.toDouble()));
                case final ValFloat ignored -> ValLong.create((long) Math.signum(value.toDouble()));
                case final ValNumber ignored -> ValLong.create(Long.signum(value.toLong()));
                default -> refuse(value);
            };
        }

        private static Val refuse(final Val value) {
            return ValErr.create(value instanceof ValPeriod
                    ? "sign() of a period is refused, as its months and days can have different signs"
                    : "sign() is of a number or a duration, and not " + Casts.lowerArticle(value.type()));
        }
    }
}
