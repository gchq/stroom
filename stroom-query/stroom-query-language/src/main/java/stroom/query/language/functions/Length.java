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

/// `length(Groups)`, the number of values of a list, or of JSON that is a list.
@SuppressWarnings("unused") // Used by FunctionFactory
@FunctionDef(
        name = Length.NAME,
        commonCategory = FunctionCategory.LIST,
        commonReturnType = ValLong.class,
        commonReturnDescription = "The number of values.",
        signatures = @FunctionSignature(
                description = "Counts the values of a list, nulls included, or of JSON that is a list. JSON that "
                              + "isn't a list gives null. stringLength() counts the characters of text.",
                args = {
                        @FunctionArg(
                                name = "list",
                                description = "The list, or JSON.",
                                argType = {ValList.class, ValJson.class})}))
class Length extends AbstractValuesFunction {

    static final String NAME = "length";

    /// Creates the function.
    ///
    /// @param name The name the function was called by.
    public Length(final String name) {
        super(name, 1, 1);
    }

    @Override
    Val apply(final Val[] vals) {
        final Val val = vals[0];
        if (val instanceof final ValList list) {
            return ValLong.create(list.size());
        } else if (val instanceof final ValJson json) {
            return json.node().isArray()
                    ? ValLong.create(json.node().size())
                    : ValNull.INSTANCE;
        } else if (!val.type().isValue()) {
            return val;
        }
        return ValErr.create(ArgTypes.notTaken(NAME, val, "a list", "toList"));
    }
}
