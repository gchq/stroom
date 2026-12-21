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
        name = ToString.NAME,
        commonCategory = FunctionCategory.CAST,
        commonReturnType = ValString.class,
        commonReturnDescription = "The value as text.",
        signatures = @FunctionSignature(
                description = "Converts a value to text, as it is shown, e.g. 1.23 becomes '1.23' and true() becomes " +
                              "'true'.",
                args = @FunctionArg(
                        name = "value",
                        description = "Field, the result of another function or a constant.",
                        argType = Val.class)))
class ToString extends AbstractCast {

    static final String NAME = "toString";
    private static final AbstractCaster CAST = new TypeCaster(Type.STRING, Casts::toText);

    /// Creates the function.
    ///
    /// @param name The name the function was called by.
    public ToString(final String name) {
        super(name);
    }

    @Override
    AbstractCaster getCaster() {
        return CAST;
    }
}
