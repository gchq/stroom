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
import stroom.query.api.token.TokenException;
import stroom.query.language.functions.ref.StoredValues;
import stroom.query.language.functions.ref.ValueReferenceIndex;
import stroom.query.language.grammar.StroomQLParser;
import stroom.query.language.grammar.StroomQLParser.DateTermEntryContext;
import stroom.query.language.types.TextReader;
import stroom.query.language.types.TextReading;

import org.antlr.v4.runtime.ParserRuleContext;

import java.text.ParseException;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/// Reads an expression of StroomQL, by its grammar, `StroomQLParser.g4`, and makes it of functions and values, as
/// stroom-query-language/docs/types-and-comparisons.md says. A mistake is a [stroom.query.api.token.TokenException]
/// at the place that it is written.
public class ExpressionParser {

    /// Why a query in brackets is refused where it is written.
    public static final String BRACKETED_QUERY_MESSAGE = "A bracketed query can only be used at the top level of "
                                                         + "where, joined to the rest by and, as in where exists "
                                                         + "(from ...), where not exists (from ...) or where X in "
                                                         + "(from ...)";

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

    /// Makes an expression that is a part of a query that has been read.
    ///
    /// @param expressionContext The context, whose time zone a datetime written with no offset is in.
    /// @param fieldIndex        The fields, to which those that the expression names are added.
    /// @param source            The text of the query.
    /// @param tree              The expression in the query, or a part of one, such as a condition.
    /// @return The expression.
    /// @throws TokenException If it can't be made, with where it is in the query.
    public Expression parse(final ExpressionContext expressionContext,
                            final FieldIndex fieldIndex,
                            final SourceText source,
                            final ParserRuleContext tree) {
        final Param param = new ExpressionBuilder(expressionContext, fieldIndex, paramFactory, source, false)
                .visit(tree);
        final Expression expression = new Expression();
        expression.setParams(new Param[]{param});
        return expression;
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

    /// Reads a date term, or an end of a time range: an expression of no fields that is worked out once to a
    /// datetime, such as `startOfDay() - P1W`, `datetime('2024-07-01T00:00:00Z')` or the text
    /// `'2024-07-01T00:00:00Z'`. A
    /// date is its midnight in the time zone of the query, as a datetime written with no offset is in it.
    ///
    /// @param expressionContext The context, with the time zone of the query and the time that `now()` is.
    /// @param input             The date term.
    /// @return The datetime, or null if there is no date term.
    /// @throws TokenException If it is not one, with where it is in the text.
    public static Instant parseDateTerm(final ExpressionContext expressionContext, final String input) {
        if (input == null || input.isBlank()) {
            return null;
        }
        return parseDateTerm(expressionContext, new SourceText(input.toCharArray(), 0, input.length()));
    }

    /// Reads a date term that is a part of a longer text, such as a query, from the first of its tokens to the
    /// last, so that a mistake is at its place in the longer text.
    ///
    /// @param expressionContext The context, with the time zone of the query and the time that `now()` is.
    /// @param tokens            The tokens of the date term, of which only the first and last are used.
    /// @return The datetime, or null if there are no tokens.
    /// @throws TokenException If it is not one, with where it is in the text.
    public static Instant parseDateTerm(final ExpressionContext expressionContext,
                                        final List<AbstractToken> tokens) {
        if (tokens == null || tokens.isEmpty()) {
            return null;
        }
        final AbstractToken first = tokens.getFirst();
        final AbstractToken last = tokens.getLast();
        return parseDateTerm(expressionContext, new SourceText(first.getChars(), first.getStart(),
                last.getEnd() + 1));
    }

    /// Works out a date term that is a part of a query that has been read, as the value of a condition in where.
    ///
    /// @param expressionContext The context, with the time zone of the query and the time that `now()` is.
    /// @param source            The text of the query.
    /// @param tree              The date term in the query.
    /// @return The datetime.
    /// @throws TokenException If it is not one, with where it is in the query.
    public static Instant parseDateTerm(final ExpressionContext expressionContext,
                                        final SourceText source,
                                        final ParserRuleContext tree) {
        final Param param = new ExpressionBuilder(expressionContext, new FieldIndex(),
                new ParamFactory(Map.of()), source, true).dateTerm(tree);
        return evaluate(expressionContext, param, source, tree);
    }

    /// The text that a quoted token of a query is written as, without its quotes and with its escapes, such as
    /// the name of a data source or an alias.
    ///
    /// @param source The text of the query.
    /// @param token  A token of text, in single, double or triple quotes.
    /// @return The text.
    /// @throws TokenException If it has an escape that isn't one, with where it is in the query.
    public static String quotedText(final SourceText source, final org.antlr.v4.runtime.Token token) {
        return ExpressionBuilder.quoted(source, token);
    }

    /// Works out a constant that is a part of a query that has been read, such as the value of a condition in where:
    /// an expression of no fields or aggregates, such as `'a'`, `-5` or `startOfDay() - P1W`.
    ///
    /// @param expressionContext The context, with the time zone of the query and the time that `now()` is.
    /// @param source            The text of the query.
    /// @param tree              The constant in the query.
    /// @param params            The values of the parameters of the query, which `param()` in it gives.
    /// @return Its value, which is an error if it can't be worked out.
    /// @throws TokenException If it is not a constant, with where it is in the query.
    public static Val evaluateConstant(final ExpressionContext expressionContext,
                                       final SourceText source,
                                       final ParserRuleContext tree,
                                       final Map<String, String> params) {
        final Param param = new ExpressionBuilder(expressionContext, new FieldIndex(),
                new ParamFactory(Map.of()), source, true).dateTerm(tree);
        if (param instanceof final Function function) {
            function.setStaticMappedValues(params);
        }
        return evaluate(param);
    }

    private static Instant parseDateTerm(final ExpressionContext expressionContext, final SourceText source) {
        final StroomQLParser parser = source.parser();
        final DateTermEntryContext tree = parser.dateTermEntry();
        final Param param = new ExpressionBuilder(expressionContext, new FieldIndex(),
                new ParamFactory(Map.of()), source, true).visit(tree);
        return evaluate(expressionContext, param, source, tree);
    }

    // The datetime of a date term that has been made, or why it isn't one.
    private static Instant evaluate(final ExpressionContext expressionContext,
                                    final Param param,
                                    final SourceText source,
                                    final ParserRuleContext tree) {
        return toInstant(expressionContext, evaluate(param), source, tree);
    }

    // The value of a constant that has been made.
    private static Val evaluate(final Param param) {
        if (param instanceof final Val val) {
            return val;
        }
        final Expression expression = new Expression();
        expression.setParams(new Param[]{param});
        final ValueReferenceIndex valueReferenceIndex = new ValueReferenceIndex();
        expression.addValueReferences(valueReferenceIndex);
        final StoredValues storedValues = valueReferenceIndex.createStoredValues();
        return expression.createGenerator().eval(storedValues, null);
    }

    // The datetime that a date term gives, or why it isn't one.
    private static Instant toInstant(final ExpressionContext expressionContext,
                                     final Val value,
                                     final SourceText source,
                                     final ParserRuleContext tree) {
        return switch (value) {
            case final ValDateTime dateTime -> dateTime.toInstant();
            case final ValDate date -> midnight(expressionContext, date, source, tree);
            case final ValErr error -> throw source.refuse(tree.getStart(), error.getMessage());
            case final ValString text -> ofText(expressionContext, text.toString(), source, tree);
            case final ValDuration ignored -> throw source.refuse(tree.getStart(), "A duration is not a date and "
                                                                                  + "time. Add it to one, as in "
                                                                                  + "now() - 1h");
            case final ValPeriod ignored -> throw source.refuse(tree.getStart(), "A period is not a date and time. "
                                                                                + "Add it to one, as in "
                                                                                + "startOfDay() - P1W");
            default -> {
                final Val cast = Casts.toDateTime(value, new QueryZone(expressionContext),
                        new QueryZone(expressionContext));
                throw source.refuse(tree.getStart(), cast instanceof final ValErr error
                        ? error.getMessage()
                        : Casts.article(value.type()) + " is not a date and time");
            }
        };
    }

    // Constant text is read as a datetime, or as a date, which is the start of that day in the time zone of the
    // query.
    private static Instant ofText(final ExpressionContext expressionContext,
                                  final String text,
                                  final SourceText source,
                                  final ParserRuleContext tree) {
        final TextReading<Instant> reading;
        try {
            reading = TextReader.dateTimeOrStartOfDay(text, new QueryZone(expressionContext));
        } catch (final DateTimeException e) {
            throw source.refuse(tree.getStart(), e.getMessage(), e);
        }
        if (reading.value() == null) {
            throw source.refuse(tree.getStart(), reading.isBad()
                    ? reading.reason()
                    : "Text with nothing in it is not a date and time");
        }
        // A reading of a clock that the clocks skip, or have twice, is told, as datetime() tells it.
        if (reading.note() != null && expressionContext != null) {
            expressionContext.getHints().add(reading.note());
        }
        return reading.value();
    }

    // The midnight that starts a date in the time zone of the query, or why there is none.
    private static Instant midnight(final ExpressionContext expressionContext,
                                    final ValDate date,
                                    final SourceText source,
                                    final ParserRuleContext tree) {
        try {
            return date.getDate().atStartOfDay(new QueryZone(expressionContext).get()).toInstant();
        } catch (final DateTimeException e) {
            throw source.refuse(tree.getStart(), e.getMessage(), e);
        }
    }

    private Expression parse(final ExpressionContext expressionContext,
                             final FieldIndex fieldIndex,
                             final SourceText source) throws ParseException {
        final StroomQLParser parser = source.parser();
        final Param param = new ExpressionBuilder(expressionContext, fieldIndex, paramFactory, source, false)
                .visit(parser.expressionEntry());
        final Expression expression = new Expression();
        expression.setParams(new Param[]{param});
        return expression;
    }
}
