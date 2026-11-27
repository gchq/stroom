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
        name = ToBoolean.NAME,
        commonCategory = FunctionCategory.CAST,
        commonReturnType = ValBoolean.class,
        commonReturnDescription = "The value as a boolean, or null if it can't be read as one.",
        signatures = @FunctionSignature(
                description = "Converts a value to a boolean. A number is false if it is 0 and true otherwise. Text " +
                              "is true or false, in any case, or 1 or 0, and null if it is anything else. A " +
                              "datetime, duration or period is refused.",
                args = @FunctionArg(
                        name = "value",
                        description = "Field, the result of another function or a constant.",
                        argType = Val.class)))
class ToBoolean extends AbstractCast {

    static final String NAME = "toBoolean";
    private static final AbstractCaster CAST = new TypeCaster(Type.BOOLEAN, Casts::toBoolean);

    /// Creates the function.
    ///
    /// @param name The name the function was called by.
    public ToBoolean(final String name) {
        super(name);
    }

    @Override
    AbstractCaster getCaster() {
        return CAST;
    }
}
