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

package stroom.query.language.functions;

import stroom.query.api.token.AbstractToken;
import stroom.query.language.grammar.StroomQLParser;

import java.text.ParseException;
import java.util.List;

/// Reads an expression of StroomQL, by its grammar, `StroomQLParser.g4`, and makes it of functions and values, as
/// stroom-query-language/docs/types-and-comparisons.md says. A mistake is a [stroom.query.api.token.TokenException]
/// at the place that it is written.
public class ExpressionParser {

    private final ParamFactory paramFactory;

    /// @param paramFactory What makes the names of the expression fields, or the expressions that they name.
    public ExpressionParser(final ParamFactory paramFactory) {
        this.paramFactory = paramFactory;
    }

    /// Reads an expression.
    ///
    /// @param expressionContext The context, whose time zone a datetime written with no offset is in.
    /// @param fieldIndex        The fields, to which those that the expression names are added.
    /// @param input             The expression.
    /// @return The expression, or null if there is none.
    /// @throws ParseException If it can't be made.
    public Expression parse(final ExpressionContext expressionContext,
                            final FieldIndex fieldIndex,
                            final String input) throws ParseException {
        if (input == null || input.isBlank()) {
            return null;
        }
        return parse(expressionContext, fieldIndex, new SourceText(input.toCharArray(), 0, input.length()));
    }

    /// Reads an expression that is a part of a longer text, such as a query, from the first of its tokens to the
    /// last, so that a mistake is at its place in the longer text.
    ///
    /// @param expressionContext The context, whose time zone a datetime written with no offset is in.
    /// @param fieldIndex        The fields, to which those that the expression names are added.
    /// @param tokens            The tokens of the expression, of which only the first and last are used.
    /// @return The expression, or null if there are no tokens.
    /// @throws ParseException If it can't be made.
    public Expression parse(final ExpressionContext expressionContext,
                            final FieldIndex fieldIndex,
                            final List<AbstractToken> tokens) throws ParseException {
        if (tokens == null || tokens.isEmpty()) {
            return null;
        }
        final AbstractToken first = tokens.getFirst();
        final AbstractToken last = tokens.getLast();
        return parse(expressionContext, fieldIndex, new SourceText(first.getChars(), first.getStart(),
                last.getEnd() + 1));
    }

    /// Makes the expression of a name on its own, which is the expression that it names or else a field, whatever
    /// the name is, such as one that a data source gives, with a space in it, or one that a query names in its select
    /// clause, such as `annotation:Status`. In an expression, such a name is written `${annotation:Status}`.
    ///
    /// @param fieldIndex The fields, to which the field is added if it is one.
    /// @param name       The name.
    /// @return The expression.
    /// @throws ParseException If it can't be made.
    public Expression parseName(final FieldIndex fieldIndex, final String name) throws ParseException {
        final Expression expression = new Expression();
        expression.setParams(new Param[]{paramFactory.createRef(name, fieldIndex)});
        return expression;
    }

    private Expression parse(final ExpressionContext expressionContext,
                             final FieldIndex fieldIndex,
                             final SourceText source) throws ParseException {
        final StroomQLParser parser = source.parser();
        final Param param = new ExpressionBuilder(expressionContext, fieldIndex, paramFactory, source)
                .visit(parser.expressionEntry());
        final Expression expression = new Expression();
        expression.setParams(new Param[]{param});
        return expression;
    }
}
