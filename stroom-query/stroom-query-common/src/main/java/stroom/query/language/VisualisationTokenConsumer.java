/*
 * Copyright 2023 Crown Copyright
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

package stroom.query.language;

import stroom.query.api.TableSettings;
import stroom.query.api.token.AbstractToken;
import stroom.query.api.token.TokenException;
import stroom.query.language.functions.ExpressionParser;
import stroom.query.language.functions.SourceText;
import stroom.query.language.grammar.StroomQLParser.ShowClauseContext;
import stroom.query.language.grammar.StroomQLParser.ShowParamContext;
import stroom.query.language.grammar.StroomQLParser.ShowValueContext;

import java.util.ArrayList;
import java.util.List;

/// Makes the table of the visualisation that a query's `show` clause names.
public interface VisualisationTokenConsumer {

    /// Makes the table of the visualisation that a `show` clause names, from the table of the query.
    ///
    /// @param show                The show clause.
    /// @param parentTableSettings The table of the query.
    /// @return The table of the visualisation.
    /// @throws TokenException If the visualisation or its parameters can't be found, with where in the query.
    TableSettings processVis(ShowClause show, TableSettings parentTableSettings);


    // --------------------------------------------------------------------------------


    /// A `show` clause, as in `show BarChart (x = Host, y = Count)`.
    ///
    /// @param name      The name of the visualisation.
    /// @param nameToken Where the name is in the query.
    /// @param token     Where the clause is in the query.
    /// @param params    The parameters in brackets, or null if there are no brackets.
    record ShowClause(String name, AbstractToken nameToken, AbstractToken token, List<ShowParam> params) {

        /// Reads a `show` clause on its own, as in `show BarChart (x = Host, y = Count)`.
        ///
        /// @param text The show clause.
        /// @return The clause.
        /// @throws TokenException If it is not a show clause.
        public static ShowClause parse(final String text) {
            final SourceText source = SourceText.of(text);
            if (!(source.parser().queryEntry().query().clause().getFirst() instanceof final ShowClauseContext show)) {
                throw new TokenException(null, "Expected show");
            }
            return of(source, show);
        }

        /// Gets a `show` clause from what has been read.
        ///
        /// @param source The text of the query.
        /// @param ctx    The show clause.
        /// @return The clause.
        static ShowClause of(final SourceText source, final ShowClauseContext ctx) {
            List<ShowParam> params = null;
            if (ctx.LEFT_PAREN() != null) {
                params = new ArrayList<>();
                for (final ShowParamContext param : ctx.showParam()) {
                    final ShowValueContext value = param.showValue();
                    final boolean column = value.qualifiedName() != null;
                    final String text;
                    if (column) {
                        text = ConditionReader.name(value.qualifiedName());
                    } else if (value.TEXT() != null || value.TRIPLE_TEXT() != null || value.BAD_TEXT() != null) {
                        text = ExpressionParser.quotedText(source, value.getStart());
                    } else {
                        text = value.getText();
                    }
                    params.add(new ShowParam(
                            ConditionReader.name(param.name()),
                            source.token(param.name()),
                            text,
                            column,
                            source.token(value)));
                }
            }
            return new ShowClause(ConditionReader.name(ctx.name()), source.token(ctx.name()), source.token(ctx),
                    params);
        }
    }

    /// A parameter of a `show` clause, as `x = Host`.
    ///
    /// @param id         The id of the visualisation's control.
    /// @param idToken    Where the id is in the query.
    /// @param value      The value, which is the name of a column if `column` is true.
    /// @param column     True if the value names a column, and false if it is a value, such as `'Title'` or `5`.
    /// @param valueToken Where the value is in the query.
    record ShowParam(String id, AbstractToken idToken, String value, boolean column, AbstractToken valueToken) {

    }
}
