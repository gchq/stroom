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

import stroom.query.language.functions.TimeRounder.Mode;

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = CeilingClock.NAME,
        commonCategory = FunctionCategory.DATE,
        commonSubCategories = AbstractRoundingFunction.ROUND_SUB_CATEGORY,
        commonReturnType = ValDateTime.class,
        commonReturnDescription = "The boundary, which is a datetime.",
        commonDescription = "Moves a datetime up onto a boundary that is counted by readings of the local clock: "
                            + "the first boundary at or after it. The boundaries are the start and every reading "
                            + "that is a whole number of "
                            + "the size from it, the same on every day, so ceilingClock(Time, 8h, 6h) gives "
                            + "shifts that "
                            + "start at 06:00, 14:00 and 22:00. Each boundary is one instant, so a bucket is longer "
                            + "or shorter where the clocks change. Real time is counted by floor(x, size) and "
                            + "ceiling(x, size).",
        signatures = {
                @FunctionSignature(
                        args = {
                                @FunctionArg(
                                        name = "value",
                                        argType = ValDateTime.class,
                                        description = AbstractClockFunction.VALUE_HELP),
                                @FunctionArg(
                                        name = "size",
                                        argType = ValDuration.class,
                                        description = AbstractClockFunction.SIZE_HELP)}),
                @FunctionSignature(
                        args = {
                                @FunctionArg(
                                        name = "value",
                                        argType = ValDateTime.class,
                                        description = AbstractClockFunction.VALUE_HELP),
                                @FunctionArg(
                                        name = "size",
                                        argType = ValDuration.class,
                                        description = AbstractClockFunction.SIZE_HELP),
                                @FunctionArg(
                                        name = "start",
                                        argType = ValDuration.class,
                                        description = AbstractClockFunction.START_HELP)}),
                @FunctionSignature(
                        args = {
                                @FunctionArg(
                                        name = "value",
                                        argType = ValDateTime.class,
                                        description = AbstractClockFunction.VALUE_HELP),
                                @FunctionArg(
                                        name = "size",
                                        argType = ValDuration.class,
                                        description = AbstractClockFunction.SIZE_HELP),
                                @FunctionArg(
                                        name = "timezone",
                                        argType = ValString.class,
                                        description = AbstractClockFunction.ZONE_HELP)}),
                @FunctionSignature(
                        args = {
                                @FunctionArg(
                                        name = "value",
                                        argType = ValDateTime.class,
                                        description = AbstractClockFunction.VALUE_HELP),
                                @FunctionArg(
                                        name = "size",
                                        argType = ValDuration.class,
                                        description = AbstractClockFunction.SIZE_HELP),
                                @FunctionArg(
                                        name = "start",
                                        argType = ValDuration.class,
                                        description = AbstractClockFunction.START_HELP),
                                @FunctionArg(
                                        name = "timezone",
                                        argType = ValString.class,
                                        description = AbstractClockFunction.ZONE_HELP)})})
class CeilingClock extends AbstractClockFunction {

    static final String NAME = "ceilingClock";

    /// Creates the function.
    ///
    /// @param expressionContext The context of the expression, which has the context zone.
    /// @param name              The name the function was called by.
    public CeilingClock(final ExpressionContext expressionContext, final String name) {
        super(expressionContext, name);
    }

    @Override
    Mode getMode() {
        return Mode.CEILING;
    }
}
