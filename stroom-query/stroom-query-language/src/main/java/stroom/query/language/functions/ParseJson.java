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

/// `parseJson(text)`, which reads JSON.
@SuppressWarnings("unused") // Used by FunctionFactory
@FunctionDef(
        name = ParseJson.NAME,
        commonCategory = FunctionCategory.JSON,
        commonReturnType = ValJson.class,
        commonReturnDescription = "The JSON, or null if the text isn't JSON or is JSON's null.",
        signatures = @FunctionSignature(
                description = "Reads text as JSON, which is picked from with brackets, as in doc['user']['name'], "
                              + "or with jsonValue(), and cast to the type it holds, as in toLong(doc['size']).",
                args = {
                        @FunctionArg(
                                name = "text",
                                argType = {ValString.class, ValJson.class},
                                description = "The text of the JSON.")}))
class ParseJson extends AbstractCast {

    static final String NAME = "parseJson";
    private static final AbstractCaster CASTER = new JsonCaster();

    /// Creates the function.
    ///
    /// @param name The name the function was called by.
    public ParseJson(final String name) {
        super(name);
    }

    @Override
    AbstractCaster getCaster() {
        return CASTER;
    }


    // --------------------------------------------------------------------------------


    // Text that isn't JSON is refused where it is written, but JSON's null is null.
    private static final class JsonCaster extends AbstractCaster {

        @Override
        Val cast(final Val val) {
            return Casts.toJson(val);
        }

        @Override
        Type type() {
            return Type.JSON;
        }

        @Override
        String whyNot(final Val val) {
            return Casts.explainJson(val) instanceof final ValErr error
                    ? error.getMessage()
                    : null;
        }

        @Override
        boolean isReadAsNull(final Val val) {
            return val instanceof ValString && Casts.explainJson(val).type().isNull();
        }
    }
}
