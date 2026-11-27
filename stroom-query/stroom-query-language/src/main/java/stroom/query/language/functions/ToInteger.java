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
        name = ToInteger.NAME,
        commonCategory = FunctionCategory.CAST,
        commonReturnType = ValInteger.class,
        commonReturnDescription = "The value as an integer, or null if it can't be read as one.",
        signatures = @FunctionSignature(
                description = "Deprecated: use toLong(). Converts a value to an integer, as toLong() does, and null " +
                              "if it doesn't fit an integer.",
                args = @FunctionArg(
                        name = "value",
                        description = "Field, the result of another function or a constant.",
                        argType = Val.class)))
class ToInteger extends AbstractCast {

    static final String NAME = "toInteger";
    private static final AbstractCaster CAST = new TypeCaster(Type.INTEGER, Casts::toInteger);

    /// Creates the function.
    ///
    /// @param name The name the function was called by.
    public ToInteger(final String name) {
        super(name);
    }

    @Override
    AbstractCaster getCaster() {
        return CAST;
    }
}
