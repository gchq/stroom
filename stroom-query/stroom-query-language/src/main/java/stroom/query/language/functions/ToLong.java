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

@SuppressWarnings("unused") //Used by FunctionFactory
@FunctionDef(
        name = ToLong.NAME,
        commonCategory = FunctionCategory.CAST,
        commonReturnType = ValLong.class,
        commonReturnDescription = "The value as a long, or null if it can't be read as one.",
        signatures = @FunctionSignature(
                description = "Converts a value to a long. A fraction is dropped towards zero, so 5.7 is 5 and -5.7 " +
                              "is -5, and a number that doesn't fit is null. Text is read as a whole number, such as " +
                              "'12' or '1e3', and is null if it isn't one, so '5.7' is null: use toLong(toDouble(x)) " +
                              "to drop its fraction, or round(). A boolean is 1 or 0. A datetime, duration or period " +
                              "is refused: use toEpoch(x, 'ms') for a datetime, and divide a duration by a unit, as " +
                              "in x / 1ms.",
                args = @FunctionArg(
                        name = "value",
                        description = "Field, the result of another function or a constant.",
                        argType = Val.class)))
class ToLong extends AbstractCast {

    static final String NAME = "toLong";
    private static final AbstractCaster CAST = new TypeCaster(Type.LONG, Casts::toLong);

    /// Creates the function.
    ///
    /// @param name The name the function was called by.
    public ToLong(final String name) {
        super(name);
    }

    @Override
    AbstractCaster getCaster() {
        return CAST;
    }
}
