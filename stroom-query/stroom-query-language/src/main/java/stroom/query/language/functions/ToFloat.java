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
        name = ToFloat.NAME,
        commonCategory = FunctionCategory.CAST,
        commonReturnType = ValFloat.class,
        commonReturnDescription = "The value as a float, or null if it can't be read as one.",
        signatures = @FunctionSignature(
                description = "Deprecated: use toDouble(). Converts a value to a float, as toDouble() does, and null " +
                              "if it is too large for a float.",
                args = @FunctionArg(
                        name = "value",
                        description = "Field, the result of another function or a constant.",
                        argType = Val.class)))
class ToFloat extends AbstractCast {

    static final String NAME = "toFloat";
    private static final AbstractCaster CAST = new TypeCaster(Type.FLOAT, Casts::toFloat);

    /// Creates the function.
    ///
    /// @param name The name the function was called by.
    public ToFloat(final String name) {
        super(name);
    }

    @Override
    AbstractCaster getCaster() {
        return CAST;
    }
}
