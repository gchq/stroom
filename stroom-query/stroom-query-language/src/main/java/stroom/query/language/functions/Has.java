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
import java.util.function.Predicate;

/// `a has b` or `has(a, b)`, which find words and ignore case, and `a has_cs b`, where case matters, as in Kusto. A
/// word is a run of letters and digits, with the marks that combine with them, and every word of the pattern must be
/// one of the words of the text; words in double quotes in the pattern are a phrase, which must be there in that
/// order, one after another.
@SuppressWarnings("unused") // Used by FunctionFactory
@FunctionDef(
        name = Has.NAME,
        aliases = {Has.CS},
        commonCategory = FunctionCategory.STRING,
        commonReturnType = ValBoolean.class,
        commonReturnDescription = "True if the text has every word of the pattern.",
        signatures = @FunctionSignature(
                description = "Written a has b, or has(a, b). Tests that the text has every word of the pattern, "
                              + "anywhere, ignoring case, so 'Failed login' has 'LOGIN failed' is true and 'login' "
                              + "has 'log' is false. A word is a run of letters and digits. Words in double quotes "
                              + "are a phrase, which must be there in that order, as in a has '\"failed login\"'. "
                              + "a has_cs b matches case. In a where, on a field that a source analyses, as a "
                              + "text field of an index, it is the source's own search, whose analyser splits the "
                              + "words; there, the options of Elasticsearch's search follow as names and values, "
                              + "as in has(Message, 'login', 'fuzziness', 'AUTO').",
                args = {
                        @FunctionArg(
                                name = "text",
                                description = "The text to test.",
                                argType = ValString.class),
                        @FunctionArg(
                                name = "pattern",
                                description = "The words to look for.",
                                argType = ValString.class)}))
class Has extends AbstractTextOperator {

    static final String NAME = HasPattern.NAME;
    static final String CS = HasPattern.CS;
    /// Says why options are refused where a source doesn't search the field itself.
    static final String OPTIONS_MESSAGE = "The options of has() are those of a source's own search of a field, so "
                                          + "they are only given in a where, as in has(Message, 'login', "
                                          + "'fuzziness', 'AUTO')";

    /// Makes the operator of a name.
    ///
    /// @param name `has`, which ignores case, or `has_cs`, where it matters.
    public Has(final String name) {
        super(name, !lower(name).endsWith("_cs"));
    }

    /// Takes the text and the pattern. Options of a source's own search, as `has(Message, 'login', 'fuzziness',
    /// 'AUTO')`, are only read in a `where`, where the source searches the field, so are refused here.
    @Override
    public void setParams(final Param[] params) throws ParseException {
        if (params.length > 2) {
            throw new ParseException(OPTIONS_MESSAGE, 0);
        }
        super.setParams(params);
    }

    @Override
    Predicate<String> createTest(final String pattern, final boolean ignoreCase) {
        return HasPattern.of(pattern).test(ignoreCase);
    }
}
