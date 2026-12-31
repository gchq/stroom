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

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = ToDuration.NAME,
        commonCategory = FunctionCategory.CAST,
        commonReturnType = ValDuration.class,
        commonReturnDescription = "The value as a duration, or null if it can't be read as one.",
        signatures = @FunctionSignature(
                description = "Converts a value to a duration. Text is whole numbers and units in lower case, " +
                              "such as '1h30m' or '1d', or the time form of ISO 8601, such as 'PT1H30M', and null " +
                              "if it isn't one. A period is refused, as it has no fixed length: P1D is a day of " +
                              "the calendar, and 1d is 24 hours. A number is refused: multiply it by a unit, as " +
                              "in x * 1ms.",
                args = {
                        @FunctionArg(
                                name = "value",
                                argType = Val.class,
                                description = "Field, the result of another function or a constant.")}))
class ToDuration extends AbstractCast {

    static final String NAME = "toDuration";
    private static final AbstractCaster CASTER = new TypeCaster(Type.DURATION, Casts::toDuration,
            ValDurationUtil::toDuration);

    /// Creates the function.
    ///
    /// @param name The name the function was called by.
    public ToDuration(final String name) {
        super(name);
    }

    @Override
    AbstractCaster getCaster() {
        return CASTER;
    }
}
