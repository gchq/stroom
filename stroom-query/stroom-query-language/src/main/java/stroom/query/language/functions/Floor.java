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
        name = Floor.NAME,
        commonCategory = FunctionCategory.MATHEMATICS,
        commonSubCategories = AbstractRoundingFunction.ROUND_SUB_CATEGORY,
        commonReturnType = Val.class,
        commonReturnDescription = "The rounded value.",
        signatures = {
                @FunctionSignature(
                        description = "Rounds the supplied number down to the next whole number. e.g. floor(1.8) " +
                                "returns 1.",
                        args = @FunctionArg(
                                name = "value",
                                argType = ValNumber.class,
                                description = "The number to round.")),
                @FunctionSignature(
                        description = "Rounds the supplied number down, keeping the specified number of " +
                                "decimal places, e.g. floor(1.22385, 3) returns 1.223, or, with a size, moves a " +
                                "date, a datetime or a " +
                                "duration onto a multiple of the size: the multiple at or before it, towards the " +
                                "past for a datetime and towards minus infinity for a duration. " +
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
                                "floor(Time, P1W, date('2024-01-07'), 'Europe/Paris').",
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
class Floor extends AbstractRoundingFunction {

    static final String NAME = "floor";

    public Floor(final ExpressionContext expressionContext, final String name) {
        super(expressionContext, name);
    }

    @Override
    Mode getMode() {
        return Mode.FLOOR;
    }

    @Override
    protected RoundCalculator createCalculator(final Double decimalPlaces) {
        if (decimalPlaces == null) {
            return new NumericFloor();
        }

        return new DecimalPlaceFloor(decimalPlaces.intValue());
    }

    // The same type as what it is given.
    @Override
    Type resultType() {
        return StaticTypes.of(params[0]);
    }

    private static class NumericFloor implements RoundCalculator {


        @Override
        public Val calc(final Val value) {
            final Double val = value.toDouble();
            if (val == null) {
                return ValNull.INSTANCE;
            }

            return ValDouble.create(Math.floor(val));
        }
    }

    private static class DecimalPlaceFloor implements RoundCalculator {


        private final int decimalPlaces;

        DecimalPlaceFloor(final int decimalPlaces) {
            this.decimalPlaces = decimalPlaces;
        }

        @Override
        public Val calc(final Val value) {
            final Double val = value.toDouble();
            if (val == null) {
                return ValNull.INSTANCE;
            }

            return ValDouble.create(Double.isFinite(val)
                    ? round(val, decimalPlaces, RoundingMode.FLOOR)
                    : val);
        }
    }
}
