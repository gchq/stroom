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
        name = ToDecimal.NAME,
        commonCategory = FunctionCategory.CAST,
        commonReturnType = ValDecimal.class,
        commonReturnDescription = "The value as a decimal, or null if it can't be read as one.",
        signatures = @FunctionSignature(
                description = "Converts a value to a decimal, an exact number of up to 38 digits. Text is read " +
                              "exactly, so '0.10' is 0.1, and is null if it isn't a number or doesn't fit. A long is " +
                              "exact, and a double is the number of its shortest text, so 0.1 is 0.1. A boolean is 1 " +
                              "or 0.",
                args = {
                        @FunctionArg(
                                name = "value",
                                argType = Val.class,
                                description = "Field, the result of another function or a constant.")}))
class ToDecimal extends AbstractCast {

    static final String NAME = "toDecimal";
    private static final AbstractCaster CASTER = new TypeCaster(Type.DECIMAL, Casts::toDecimal);

    /// Creates the function.
    ///
    /// @param name The name the function was called by.
    public ToDecimal(final String name) {
        super(name);
    }

    @Override
    AbstractCaster getCaster() {
        return CASTER;
    }
}
