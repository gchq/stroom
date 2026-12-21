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

import java.text.ParseException;

/// `similar(Vector, 'text')`, which finds the rows whose vector is nearest that of the text, by a source's own
/// search of a field of vectors. A `where` reads it as a term of the field; anywhere else it is refused, as only the
/// source can work it out.
@SuppressWarnings("unused") // Used by FunctionFactory
@FunctionDef(
        name = Similar.NAME,
        commonCategory = FunctionCategory.AI,
        commonReturnType = ValBoolean.class,
        commonReturnDescription = "True for the rows whose vector is among the nearest to that of the text.",
        signatures = @FunctionSignature(
                description = "Finds the rows whose vector is nearest that of the text, which the field's embedding "
                              + "model makes, as in where similar(Vector, 'failed login'). It is a source's own "
                              + "search of a field of dense vectors, so is only written in a where.",
                args = {
                        @FunctionArg(
                                name = "vector",
                                description = "The field of vectors.",
                                argType = Val.class),
                        @FunctionArg(
                                name = "text",
                                description = "The text whose vector is looked for.",
                                argType = ValString.class)}))
class Similar extends AbstractManyChildFunction {

    /// The name of the function.
    static final String NAME = "similar";
    /// Says why the function is refused outside a `where`.
    static final String WHERE_ONLY_MESSAGE = "similar() is a source's own search of a field of vectors, so it is "
                                             + "only written in a where, as in where similar(Vector, 'text')";

    /// Makes the function.
    ///
    /// @param name The name it is called by.
    public Similar(final String name) {
        super(name, 2, 2);
    }

    /// Refuses the function, as only a source can work it out, in a `where`, which reads it before any function is
    /// made.
    @Override
    public void setParams(final Param[] params) throws ParseException {
        throw new ParseException(WHERE_ONLY_MESSAGE, 0);
    }

    /// Refuses to make a generator, as the function is never made, being refused by [#setParams(Param[])].
    ///
    /// @param childGenerators The generators of the arguments.
    /// @return Never.
    @Override
    protected Generator createGenerator(final Generator[] childGenerators) {
        throw new IllegalStateException(WHERE_ONLY_MESSAGE);
    }
}
