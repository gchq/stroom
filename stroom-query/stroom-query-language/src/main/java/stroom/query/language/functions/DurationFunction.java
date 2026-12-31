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

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.time.Duration;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = DurationFunction.NAME,
        commonCategory = FunctionCategory.DATE,
        commonSubCategories = "Duration",
        commonReturnType = ValDuration.class,
        commonReturnDescription = "The duration, an exact length of time.",
        signatures = @FunctionSignature(
                description = "Makes a duration from numbers of hours, minutes, seconds and nanoseconds, as in "
                              + "duration(1, 30), which is 1h30m. The numbers can have fractions, can be negative "
                              + "and have no limits, so duration(1.5) is 1h30m and duration(1, 90) is 2h30m. The "
                              + "result is rounded to the nanosecond. A number of one unit is a multiplication, as "
                              + "in n * 1h or n * 1ms, and the text of a field is read by parseDuration().",
                args = {
                        @FunctionArg(
                                name = "hours",
                                argType = ValNumber.class,
                                description = "The hours."),
                        @FunctionArg(
                                name = "minutes",
                                argType = ValNumber.class,
                                isOptional = true,
                                description = "The minutes."),
                        @FunctionArg(
                                name = "seconds",
                                argType = ValNumber.class,
                                isOptional = true,
                                description = "The seconds."),
                        @FunctionArg(
                                name = "nanoseconds",
                                argType = ValNumber.class,
                                isOptional = true,
                                description = "The nanoseconds.")}))
class DurationFunction extends AbstractConstructorFunction {

    static final String NAME = "duration";
    private static final String[] PART_NAMES = {"hours", "minutes", "seconds", "nanoseconds"};
    private static final BigDecimal NANOS_PER_SECOND = BigDecimal.valueOf(1_000_000_000L);
    private static final BigDecimal[] PART_NANOS = {
            NANOS_PER_SECOND.multiply(BigDecimal.valueOf(3_600L)),
            NANOS_PER_SECOND.multiply(BigDecimal.valueOf(60L)),
            NANOS_PER_SECOND,
            BigDecimal.ONE};
    private static final BigDecimal HALF = new BigDecimal("0.5");

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression.
    /// @param name              The name the function was called by.
    public DurationFunction(final ExpressionContext expressionContext, final String name) {
        super(name, 1, PART_NAMES.length);
    }

    @Override
    Val make(final Val[] vals) {
        BigDecimal nanos = BigDecimal.ZERO;
        for (int i = 0; i < vals.length; i++) {
            nanos = nanos.add(number(vals[i], PART_NAMES[i]).multiply(PART_NANOS[i]));
        }
        // Rounded to the nanosecond, a tie going up.
        final BigInteger rounded = nanos.add(HALF).setScale(0, RoundingMode.FLOOR).toBigIntegerExact();
        final BigInteger[] secondsAndNanos = rounded.divideAndRemainder(NANOS_PER_SECOND.toBigIntegerExact());
        try {
            return ValDuration.create(Duration.ofSeconds(secondsAndNanos[0].longValueExact(),
                    secondsAndNanos[1].longValueExact()));
        } catch (final ArithmeticException e) {
            throw new IllegalArgumentException("The duration is out of range, as it is longer than the time "
                                               + "between the earliest datetime and the latest");
        }
    }

    private BigDecimal number(final Val val, final String what) {
        return switch (val) {
            case final ValDecimal decimal -> decimal.getValue();
            case final ValLong number -> BigDecimal.valueOf(number.toLong());
            case final ValInteger number -> BigDecimal.valueOf(number.toInteger());
            case final ValShort number -> BigDecimal.valueOf(number.toLong());
            case final ValByte number -> BigDecimal.valueOf(number.toLong());
            case final ValDouble number -> finite(number.toDouble(), what);
            case final ValFloat number -> finite(Double.parseDouble(Float.toString(number.toFloat())), what);
            case final ValString ignored -> throw new IllegalArgumentException(
                    "The " + what + " of '" + name + "' is text, and not a number. The text of a duration is read "
                    + "by parseDuration()");
            default -> throw new IllegalArgumentException(
                    "The " + what + " of '" + name + "' is " + Casts.lowerArticle(val.type()) + ", and not a "
                    + "number");
        };
    }

    private BigDecimal finite(final double number, final String what) {
        if (!Double.isFinite(number)) {
            throw new IllegalArgumentException("The " + what + " of '" + name + "' is not a number");
        }
        return BigDecimal.valueOf(number);
    }
}
