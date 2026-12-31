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

import java.math.RoundingMode;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = Round.NAME,
        commonCategory = FunctionCategory.MATHEMATICS,
        commonSubCategories = AbstractRoundingFunction.ROUND_SUB_CATEGORY,
        commonReturnType = Val.class,
        commonReturnDescription = "The rounded value.",
        signatures = {
                @FunctionSignature(
                        description = "Rounds the supplied number to the nearest whole number. e.g. round(1.5) " +
                                "returns 2.",
                        args = @FunctionArg(
                                name = "value",
                                argType = ValNumber.class,
                                description = "The number to round.")),
                @FunctionSignature(
                        description = "Rounds the supplied number to the nearest, keeping the specified number of " +
                                "decimal places, e.g. round(1.22345, 3) returns 1.223, or, with a size, moves a " +
                                "date, a datetime or a " +
                                "duration onto a multiple of the size: the nearer of the two multiples either " +
                                "side of it, and up at a tie: by real time for a datetime, by length for a " +
                                "duration, and by days for a date. " +
                                AbstractRoundingFunction.TIME_HELP,
                        args = {
                                @FunctionArg(
                                        name = "value",
                                        argType = {ValNumber.class, ValDuration.class, ValDate.class,
                                                ValDateTime.class},
                                        description = "The number to round, or " +
                                                "the date, the datetime or the duration to move onto a multiple."),
                                @FunctionArg(
                                        name = "decimalPlacesOrSize",
                                        argType = {ValLong.class, ValDuration.class, ValPeriod.class},
                                        description = "For a number, the most decimal places to keep, which is a " +
                                                "constant. For a time, " + AbstractRoundingFunction.SIZE_HELP)}),
                @FunctionSignature(
                        description = "Moves a date, a datetime or a duration onto a multiple of a size that is " +
                                "counted from an origin, or a datetime onto a multiple of a period on the " +
                                "calendar of a time zone. The third argument is a time zone if it is text, and " +
                                "an origin if it is a date, a datetime or a duration.",
                        args = {
                                @FunctionArg(
                                        name = "value",
                                        argType = {ValDuration.class, ValDate.class, ValDateTime.class},
                                        description = AbstractRoundingFunction.VALUE_HELP),
                                @FunctionArg(
                                        name = "size",
                                        argType = {ValDuration.class, ValPeriod.class},
                                        description = AbstractRoundingFunction.SIZE_HELP),
                                @FunctionArg(
                                        name = "originOrTimezone",
                                        argType = {ValDate.class, ValDateTime.class, ValDuration.class,
                                                ValString.class},
                                        description = "An origin: " + AbstractRoundingFunction.ORIGIN_HELP +
                                                " Or a time zone: " + AbstractRoundingFunction.ZONE_HELP)}),
                @FunctionSignature(
                        description = "Moves a datetime onto a multiple of a period that is counted from an " +
                                "origin on the calendar of a time zone, as in " +
                                "round(Time, P1W, date('2024-01-07'), 'Europe/Paris').",
                        args = {
                                @FunctionArg(
                                        name = "value",
                                        argType = ValDateTime.class,
                                        description = AbstractRoundingFunction.VALUE_HELP),
                                @FunctionArg(
                                        name = "size",
                                        argType = ValPeriod.class,
                                        description = AbstractRoundingFunction.SIZE_HELP),
                                @FunctionArg(
                                        name = "origin",
                                        argType = {ValDate.class, ValDateTime.class},
                                        description = AbstractRoundingFunction.ORIGIN_HELP),
                                @FunctionArg(
                                        name = "timezone",
                                        argType = ValString.class,
                                        description = AbstractRoundingFunction.ZONE_HELP)})})
class Round extends AbstractRoundingFunction {

    static final String NAME = "round";

    public Round(final ExpressionContext expressionContext, final String name) {
        super(expressionContext, name);
    }

    @Override
    Mode getMode() {
        return Mode.ROUND;
    }

    @Override
    protected RoundCalculator createCalculator(final Double decimalPlaces) {
        if (decimalPlaces == null) {
            return new NumericRound();
        }

        final double multiplier = Math.pow(10D, decimalPlaces);
        return new DecimalPlaceRound(decimalPlaces.intValue(), multiplier);
    }

    // The same type as what it is given.
    @Override
    Type resultType() {
        return StaticTypes.of(params[0]);
    }

    private static class NumericRound implements RoundCalculator {


        @Override
        public Val calc(final Val value) {
            final Double val = value.toDouble();
            if (val == null) {
                return ValNull.INSTANCE;
            }

            return ValDouble.create(Math.round(val));
        }
    }

    private static class DecimalPlaceRound implements RoundCalculator {


        private final int decimalPlaces;
        private final double multiplier;

        DecimalPlaceRound(final int decimalPlaces, final double multiplier) {
            this.decimalPlaces = decimalPlaces;
            this.multiplier = multiplier;
        }

        @Override
        public Val calc(final Val value) {
            final Double val = value.toDouble();
            if (val == null) {
                return ValNull.INSTANCE;
            }

            if (!Double.isFinite(val)) {
                return ValDouble.create(Math.round(val * multiplier) / multiplier);
            }
            // A number halfway between two is rounded up, so one that is negative is rounded towards zero.
            final double rounded = round(val, decimalPlaces, val < 0
                    ? RoundingMode.HALF_DOWN
                    : RoundingMode.HALF_UP);
            // Adding zero makes a negative zero positive, as they are not equal to each other.
            return ValDouble.create(rounded + 0.0);
        }
    }
}
