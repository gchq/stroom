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

import stroom.query.api.token.TokenException;
import stroom.query.language.grammar.StroomQLLexer;
import stroom.query.language.grammar.StroomQLParser;
import stroom.query.language.grammar.StroomQLParser.AdditiveContext;
import stroom.query.language.grammar.StroomQLParser.AndExpressionContext;
import stroom.query.language.grammar.StroomQLParser.BetweenConditionContext;
import stroom.query.language.grammar.StroomQLParser.BracketsPrimaryContext;
import stroom.query.language.grammar.StroomQLParser.CompareConditionContext;
import stroom.query.language.grammar.StroomQLParser.ComparisonContext;
import stroom.query.language.grammar.StroomQLParser.ConditionContext;
import stroom.query.language.grammar.StroomQLParser.DateTermEntryContext;
import stroom.query.language.grammar.StroomQLParser.DistinctConditionContext;
import stroom.query.language.grammar.StroomQLParser.ExpressionContext;
import stroom.query.language.grammar.StroomQLParser.ExpressionEntryContext;
import stroom.query.language.grammar.StroomQLParser.FunctionPrimaryContext;
import stroom.query.language.grammar.StroomQLParser.InConditionContext;
import stroom.query.language.grammar.StroomQLParser.InOperatorContext;
import stroom.query.language.grammar.StroomQLParser.IsNullConditionContext;
import stroom.query.language.grammar.StroomQLParser.ListPrimaryContext;
import stroom.query.language.grammar.StroomQLParser.LiteralPrimaryContext;
import stroom.query.language.grammar.StroomQLParser.MultiplicativeContext;
import stroom.query.language.grammar.StroomQLParser.NameContext;
import stroom.query.language.grammar.StroomQLParser.NamePrimaryContext;
import stroom.query.language.grammar.StroomQLParser.NotExpressionContext;
import stroom.query.language.grammar.StroomQLParser.OrExpressionContext;
import stroom.query.language.grammar.StroomQLParser.PostfixContext;
import stroom.query.language.grammar.StroomQLParser.PowerContext;
import stroom.query.language.grammar.StroomQLParser.QueryPrimaryContext;
import stroom.query.language.grammar.StroomQLParser.TextConditionContext;
import stroom.query.language.grammar.StroomQLParser.TextOperatorContext;
import stroom.query.language.grammar.StroomQLParser.UnaryContext;
import stroom.query.language.grammar.StroomQLParserBaseVisitor;
import stroom.query.language.token.TimeLiteral;
import stroom.query.language.types.TextReader;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;

import java.math.BigInteger;
import java.text.ParseException;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/// Makes the functions and values of an expression from what [StroomQLParser] has read of it, by the rules of
/// stroom-query-language/docs/types-and-comparisons.md. What the record refuses, such as a comparison of a
/// comparison, is refused here with the reason, at the place that it is written.
final class ExpressionBuilder extends StroomQLParserBaseVisitor<Param> {

    private static final String REMOVED_PERIOD_FUNCTION = "period";
    private static final Map<Integer, String> COMPARISONS = Map.of(
            StroomQLLexer.EQUALS, "=",
            StroomQLLexer.DOUBLE_EQUALS, "=",
            StroomQLLexer.NOT_EQUALS, "!=",
            StroomQLLexer.EQUALS_TILDE, EqualsIgnoringCase.NAME,
            StroomQLLexer.NOT_TILDE, EqualsIgnoringCase.NOT,
            StroomQLLexer.LESS, "<",
            StroomQLLexer.LESS_EQUAL, "<=",
            StroomQLLexer.GREATER, ">",
            StroomQLLexer.GREATER_EQUAL, ">=");
    // The text operators by their last token, which is the one that says whether case is ignored.
    private static final Map<Integer, String> TEXT_OPERATORS = Map.ofEntries(
            Map.entry(StroomQLLexer.LIKE, Like.NAME),
            Map.entry(StroomQLLexer.LIKE_TILDE, Like.TILDE),
            Map.entry(StroomQLLexer.REGEX, MatchesRegex.NAME),
            Map.entry(StroomQLLexer.REGEX_TILDE, MatchesRegex.TILDE),
            Map.entry(StroomQLLexer.CONTAINS, Contains.NAME),
            Map.entry(StroomQLLexer.CONTAINS_CS, Contains.CS),
            Map.entry(StroomQLLexer.BANG_CONTAINS, Contains.NAME),
            Map.entry(StroomQLLexer.BANG_CONTAINS_CS, Contains.CS),
            Map.entry(StroomQLLexer.STARTSWITH, StartsWith.NAME),
            Map.entry(StroomQLLexer.STARTSWITH_CS, StartsWith.CS),
            Map.entry(StroomQLLexer.BANG_STARTSWITH, StartsWith.NAME),
            Map.entry(StroomQLLexer.BANG_STARTSWITH_CS, StartsWith.CS),
            Map.entry(StroomQLLexer.ENDSWITH, EndsWith.NAME),
            Map.entry(StroomQLLexer.ENDSWITH_CS, EndsWith.CS),
            Map.entry(StroomQLLexer.BANG_ENDSWITH, EndsWith.NAME),
            Map.entry(StroomQLLexer.BANG_ENDSWITH_CS, EndsWith.CS),
            Map.entry(StroomQLLexer.HAS, Has.NAME),
            Map.entry(StroomQLLexer.HAS_CS, Has.CS),
            Map.entry(StroomQLLexer.BANG_HAS, Has.NAME),
            Map.entry(StroomQLLexer.BANG_HAS_CS, Has.CS));

    private final stroom.query.language.functions.ExpressionContext expressionContext;
    private final FieldIndex fieldIndex;
    private final ParamFactory paramFactory;
    private final SourceText source;
    private final boolean constant;

    /// @param expressionContext The context, whose time zone a datetime written with no offset is in.
    /// @param fieldIndex        The fields, to which those that the expression names are added.
    /// @param paramFactory      What makes the names of the expression fields, or the expressions that they name.
    /// @param source            The text, to refuse what is written in it.
    /// @param constant          Whether the expression is worked out once, so can't name a field or have an
    ///                          aggregate, as a date term is.
    ExpressionBuilder(final stroom.query.language.functions.ExpressionContext expressionContext,
                      final FieldIndex fieldIndex,
                      final ParamFactory paramFactory,
                      final SourceText source,
                      final boolean constant) {
        this.expressionContext = expressionContext;
        this.fieldIndex = fieldIndex;
        this.paramFactory = paramFactory;
        this.source = source;
        this.constant = constant;
    }

    @Override
    public Param visitExpressionEntry(final ExpressionEntryContext ctx) {
        return visit(ctx.expression());
    }

    @Override
    public Param visitDateTermEntry(final DateTermEntryContext ctx) {
        return dateTerm(ctx.expression());
    }

    /// Makes a date term, which is worked out once, so has no aggregate.
    ///
    /// @param ctx The date term.
    /// @return What it is made of.
    Param dateTerm(final ParserRuleContext ctx) {
        final Param param = visit(ctx);
        if (param instanceof final Function function && function.hasAggregate()) {
            throw refuse(ctx.getStart(), "A date is worked out once, so can't have an aggregate, such as count()");
        }
        return param;
    }

    @Override
    public Param visitExpression(final ExpressionContext ctx) {
        return visit(ctx.orExpression());
    }

    @Override
    public Param visitOrExpression(final OrExpressionContext ctx) {
        return ctx.andExpression().size() == 1
                ? visit(ctx.andExpression(0))
                : function(ctx.OR(0).getSymbol(), "or", visitAll(ctx.andExpression()));
    }

    @Override
    public Param visitAndExpression(final AndExpressionContext ctx) {
        return ctx.notExpression().size() == 1
                ? visit(ctx.notExpression(0))
                : function(ctx.AND(0).getSymbol(), "and", visitAll(ctx.notExpression()));
    }

    @Override
    public Param visitNotExpression(final NotExpressionContext ctx) {
        if (ctx.NOT() == null) {
            return visit(ctx.comparison());
        }
        return not(ctx.NOT().getSymbol(), visit(ctx.notExpression()));
    }

    @Override
    public Param visitComparison(final ComparisonContext ctx) {
        final Param left = visit(ctx.additive());
        final List<ConditionContext> conditions = ctx.condition();
        if (conditions.isEmpty()) {
            return left;
        } else if (conditions.size() > 1) {
            throw refuse(conditions.get(1).getStart(), "A comparison of a comparison, as in a < b < c, is refused. "
                                                       + "Write a < b and b < c");
        }
        return condition(left, ctx, conditions.getFirst());
    }

    private Param condition(final Param left,
                            final ComparisonContext comparison,
                            final ConditionContext condition) {
        return switch (condition) {
            case final CompareConditionContext compare -> {
                final Token operator = compare.comparisonOperator().getStart();
                yield function(operator, COMPARISONS.get(operator.getType()),
                        List.of(left, visit(compare.additive())));
            }
            case final BetweenConditionContext between -> {
                final Token operator = between.BETWEEN().getSymbol();
                final Param lower = visit(between.additive(0));
                final Param upper = visit(between.additive(1));
                // Each comparison has a tree of the value of its own, as a function, such as count(), keeps what
                // it has worked out, so can only be in one place.
                final Param both = function(operator, "and", List.of(
                        function(operator, ">=", List.of(left, lower)),
                        function(operator, "<=", List.of(visit(comparison.additive()), upper))));
                yield between.NOT() == null
                        ? both
                        : not(between.NOT().getSymbol(), both);
            }
            case final InConditionContext in -> in(left, in);
            case final IsNullConditionContext isNull -> {
                final Param test = function(isNull.IS().getSymbol(), "isNull", List.of(left));
                yield isNull.NOT() == null
                        ? test
                        : not(isNull.NOT().getSymbol(), test);
            }
            case final DistinctConditionContext distinct -> {
                final Param test = function(distinct.IS().getSymbol(), IsDistinctFrom.NAME,
                        List.of(left, visit(distinct.additive())));
                yield distinct.NOT() == null
                        ? test
                        : not(distinct.NOT().getSymbol(), test);
            }
            case final TextConditionContext text -> text(left, text);
            default -> throw new IllegalStateException("Unknown condition " + condition.getText());
        };
    }

    private Param in(final Param left, final InConditionContext ctx) {
        final InOperatorContext operator = ctx.inOperator();
        if (ctx.inValues().query() != null) {
            throw refuse(ctx.inValues().getStart(), ExpressionParser.BRACKETED_QUERY_MESSAGE);
        } else if (ctx.inValues().NAME() != null) {
            throw refuse(ctx.inValues().getStart(), "A dictionary is only used in a condition of where, filter or "
                                                    + "having that names a field, as in where Word in dictionary "
                                                    + "Words");
        }
        final boolean ignoreCase = operator.IN_TILDE() != null || operator.BANG_IN_TILDE() != null;
        final String name = ignoreCase
                ? In.TILDE
                : In.NAME;
        final Param test;
        if (ctx.inValues().LEFT_PAREN() == null) {
            // With no brackets, as in x in Groups, it looks in a list.
            test = function(operator.getStart(),
                    List.of(left, visit(ctx.inValues().additive())),
                    new In(expressionContext, name, true));
        } else {
            final List<Param> params = new ArrayList<>();
            params.add(left);
            params.addAll(visitAll(ctx.inValues().expression()));
            test = function(operator.getStart(), name, params);
        }
        final boolean negated = operator.NOT() != null
                                || operator.BANG_IN() != null
                                || operator.BANG_IN_TILDE() != null;
        return negated
                ? not(operator.getStart(), test)
                : test;
    }

    private Param text(final Param left, final TextConditionContext ctx) {
        final TextOperatorContext operator = ctx.textOperator();
        final Token last = operator.getStop();
        final String name = switch (last.getType()) {
            case StroomQLLexer.WITH -> operator.STARTS() != null
                    ? StartsWith.NAME
                    : EndsWith.NAME;
            case StroomQLLexer.WITH_CS -> operator.STARTS() != null
                    ? StartsWith.CS
                    : EndsWith.CS;
            default -> TEXT_OPERATORS.get(last.getType());
        };
        final Param test = function(operator.getStart(), name, List.of(left, visit(ctx.additive())));
        final boolean negated = operator.NOT() != null || operator.getStart().getText().startsWith("!");
        return negated
                ? not(operator.getStart(), test)
                : test;
    }

    @Override
    public Param visitAdditive(final AdditiveContext ctx) {
        return applyLeftToRight(ctx, ctx.multiplicative());
    }

    @Override
    public Param visitMultiplicative(final MultiplicativeContext ctx) {
        return applyLeftToRight(ctx, ctx.power());
    }

    @Override
    public Param visitPower(final PowerContext ctx) {
        return applyLeftToRight(ctx, ctx.unary());
    }

    // Applies the operators between the parts from left to right, so 10 - 3 + 2 is (10 - 3) + 2.
    private Param applyLeftToRight(final ParserRuleContext ctx, final List<? extends ParserRuleContext> parts) {
        Param result = visit(parts.getFirst());
        int part = 1;
        for (final ParseTree child : ctx.children) {
            if (child instanceof final TerminalNode operator) {
                final Token symbol = operator.getSymbol();
                result = function(symbol, symbol.getText(), List.of(result, visit(parts.get(part))));
                part++;
            }
        }
        return result;
    }

    @Override
    public Param visitUnary(final UnaryContext ctx) {
        if (ctx.postfix() != null) {
            return visit(ctx.postfix());
        }
        final Token sign = ctx.getStart();
        if (sign.getType() == StroomQLLexer.PLUS) {
            return visit(ctx.unary());
        }
        // The smallest long can only be written with its sign.
        final Token literal = directLiteral(ctx.unary());
        if (literal != null && literal.getType() == StroomQLLexer.LONG) {
            return ValLong.create(readLong(literal, "-"));
        }
        final Param param = visit(ctx.unary());
        if (param instanceof final Val val) {
            return negate(sign, val);
        }
        return function(sign, List.of(param), new Negate("-"));
    }

    // The literal that a part is, if it is nothing else.
    private static Token directLiteral(final UnaryContext ctx) {
        if (ctx.postfix() != null
            && ctx.postfix().LEFT_BRACKET().isEmpty()
            && ctx.postfix().primary() instanceof final LiteralPrimaryContext literal) {
            return literal.literal().getStart();
        }
        return null;
    }

    private Val negate(final Token sign, final Val val) {
        try {
            return switch (val) {
                case final ValLong number -> ValLong.create(Math.negateExact(number.toLong()));
                case final ValInteger number -> ValInteger.create(Math.negateExact(number.toInteger()));
                case final ValDouble number -> ValDouble.create(-number.toDouble());
                case final ValFloat number -> ValFloat.create(-number.toFloat());
                case final ValDecimal number -> ValDecimal.create(number.getValue().negate());
                case final ValDuration duration -> ValDuration.create(duration.toDuration().negated());
                case final ValPeriod ignored -> DateArithmetic.negate(val);
                case final ValNull ignored -> val;
                default -> throw refuse(sign, Casts.article(val.type()) + " can't be negated");
            };
        } catch (final ArithmeticException e) {
            throw refuse(sign, "-" + val + " is out of range");
        }
    }

    @Override
    public Param visitPostfix(final PostfixContext ctx) {
        if (!ctx.LEFT_BRACKET().isEmpty()
            && ctx.primary() instanceof final LiteralPrimaryContext literal
            && literal.literal().DATETIME() != null) {
            throw refuse(ctx.LEFT_BRACKET(0).getSymbol(), "A time zone is not written in brackets after a datetime. "
                                                          + "Write its offset, as in +01:00, or leave it out for the "
                                                          + "time zone of the query");
        }
        // Each pick in brackets is from what is before it, as in doc['groups'][0].
        Param param = visit(ctx.primary());
        for (int i = 0; i < ctx.LEFT_BRACKET().size(); i++) {
            param = function(ctx.LEFT_BRACKET(i).getSymbol(), List.of(param, visit(ctx.expression(i))), new Index());
        }
        return param;
    }

    @Override
    public Param visitQueryPrimary(final QueryPrimaryContext ctx) {
        throw refuse(ctx.getStart(), ExpressionParser.BRACKETED_QUERY_MESSAGE);
    }

    @Override
    public Param visitListPrimary(final ListPrimaryContext ctx) {
        final ListOf list = new ListOf(expressionContext);
        function(ctx.getStart(), visitAll(ctx.expression()), list);
        // A list of constants is a constant, so that what is worked out from it is too.
        return list.constant() != null
                ? list.constant()
                : list;
    }

    @Override
    public Param visitBracketsPrimary(final BracketsPrimaryContext ctx) {
        final Param param = visit(ctx.expression());
        if (param instanceof Val) {
            // A constant in brackets is still a constant.
            return param;
        }
        return function(ctx.getStart(), List.of(param), new Brackets());
    }

    @Override
    public Param visitNamePrimary(final NamePrimaryContext ctx) {
        if (constant) {
            throw refuse(ctx.getStart(), "A date is worked out once, so can't name a field, as '" + ctx.getText()
                                         + "' does");
        }
        // A dot is for a field of a joined source, or a field whose name has dots, as in source.geo.city.
        final StringBuilder name = new StringBuilder();
        for (final NameContext part : ctx.name()) {
            if (!name.isEmpty()) {
                name.append('.');
            }
            name.append(name(part));
        }
        return paramFactory.createRef(name.toString(), fieldIndex);
    }

    private static String name(final NameContext ctx) {
        final String text = ctx.getText();
        return ctx.BRACED_NAME() != null
                ? text.substring(2, text.length() - 1)
                : text;
    }

    @Override
    public Param visitFunctionPrimary(final FunctionPrimaryContext ctx) {
        final Token nameToken = ctx.functionName().getStart();
        final String name = nameToken.getText();
        final Function function;
        try {
            function = FunctionFactory.create(expressionContext, name);
        } catch (final DateTimeException e) {
            // The time zone of the query is not known.
            throw source.refuse(nameToken, e.getMessage(), e);
        }
        if (function == null) {
            if (REMOVED_PERIOD_FUNCTION.equalsIgnoreCase(name)) {
                throw refuse(nameToken, "The 'period' function has been removed. Use lag() for the value of an "
                                        + "earlier window, as in 'lag(count(), 1)'");
            }
            throw refuse(nameToken, "Unknown function '" + name + "'");
        }
        return function(nameToken, visitAll(ctx.expression()), function);
    }

    @Override
    public Param visitLiteralPrimary(final LiteralPrimaryContext ctx) {
        final Token token = ctx.literal().getStart();
        final String text = token.getText();
        return switch (token.getType()) {
            case StroomQLLexer.TRUE -> ValBoolean.TRUE;
            case StroomQLLexer.FALSE -> ValBoolean.FALSE;
            case StroomQLLexer.NULL -> ValNull.INSTANCE;
            case StroomQLLexer.LONG -> ValLong.create(readLong(token, ""));
            case StroomQLLexer.DOUBLE -> {
                final Double number = TextReader.readDouble(text.replace("_", ""));
                if (number == null) {
                    throw refuse(token, "'" + text + "' is out of the range of a double");
                }
                yield ValDouble.create(number);
            }
            case StroomQLLexer.TEXT -> ValString.create(unescape(text.substring(1, text.length() - 1)));
            case StroomQLLexer.TRIPLE_TEXT -> ValString.create(text.substring(3, text.length() - 3));
            case StroomQLLexer.BAD_TEXT -> throw refuse(token, badEscape(text));
            case StroomQLLexer.DATE -> {
                final LocalDate date = TextReader.readDate(text);
                if (date == null) {
                    throw refuse(token, "'" + text + "' is not a date that there is");
                }
                yield ValDate.create(date);
            }
            case StroomQLLexer.BAD_DATE -> throw refuse(token, "'" + text + "' is not a date, which is written "
                                                               + "with a 4 digit year and 2 digits of month and day, "
                                                               + "as 2024-07-01");
            case StroomQLLexer.DATETIME -> {
                // The reader makes any mistake null, so a time zone of the query that isn't known is kept to say.
                final QueryZone queryZone = new QueryZone(expressionContext);
                final DateTimeException[] unknownZone = new DateTimeException[1];
                final Instant instant = TextReader.readDateTime(text, () -> {
                    try {
                        return queryZone.get();
                    } catch (final DateTimeException e) {
                        unknownZone[0] = e;
                        throw e;
                    }
                });
                if (unknownZone[0] != null) {
                    throw source.refuse(token, unknownZone[0].getMessage(), unknownZone[0]);
                } else if (instant == null) {
                    throw refuse(token, "'" + text + "' is not a date and time that there is, from the year 1 to "
                                        + "9999");
                }
                yield ValDateTime.create(instant);
            }
            case StroomQLLexer.DURATION -> {
                try {
                    final Duration duration = TimeLiteral.parseCompoundDuration(text.replace("_", ""));
                    yield ValDuration.create(duration);
                } catch (final DateTimeException | ArithmeticException e) {
                    throw refuse(token, e.getMessage());
                }
            }
            case StroomQLLexer.PERIOD -> {
                final Period period = TextReader.readPeriod(text.replace("_", ""));
                if (period == null) {
                    throw refuse(token, "'" + text + "' is too long");
                }
                yield ValPeriod.create(period);
            }
            default -> throw refuse(token, "Unexpected '" + text + "'");
        };
    }

    private long readLong(final Token token, final String sign) {
        final String digits = token.getText().replace("_", "");
        final BigInteger number = digits.startsWith("0x") || digits.startsWith("0X")
                ? new BigInteger(sign + digits.substring(2), 16)
                : new BigInteger(sign + digits);
        try {
            return number.longValueExact();
        } catch (final ArithmeticException e) {
            throw refuse(token, "'" + sign + token.getText() + "' is too large for a long. Write it with a point, "
                                + "as " + sign + digits + ".0, for a double");
        }
    }

    /// The text that a quoted token is written as, without its quotes and with its escapes.
    ///
    /// @param source The text that the token is in.
    /// @param token  A token of text, in single, double or triple quotes.
    /// @return The text.
    /// @throws stroom.query.api.token.TokenException If it has an escape that isn't one.
    static String quoted(final SourceText source, final Token token) {
        final String text = token.getText();
        return switch (token.getType()) {
            case StroomQLLexer.TEXT -> unescape(text.substring(1, text.length() - 1));
            case StroomQLLexer.TRIPLE_TEXT -> text.substring(3, text.length() - 3);
            case StroomQLLexer.BAD_TEXT -> throw source.refuse(token, badEscape(text));
            default -> throw new IllegalArgumentException("Not quoted text: " + text);
        };
    }

    // The text between quotes, with its escapes.
    private static String unescape(final String quoted) {
        final StringBuilder sb = new StringBuilder(quoted.length());
        for (int i = 0; i < quoted.length(); i++) {
            final char c = quoted.charAt(i);
            if (c != '\\') {
                sb.append(c);
                continue;
            }
            i++;
            final char escaped = quoted.charAt(i);
            switch (escaped) {
                case 'n' -> sb.append('\n');
                case 'r' -> sb.append('\r');
                case 't' -> sb.append('\t');
                case 'u' -> {
                    sb.append((char) Integer.parseInt(quoted.substring(i + 1, i + 5), 16));
                    i += 4;
                }
                default -> sb.append(escaped);
            }
        }
        return sb.toString();
    }

    // Says which escape of text isn't one.
    private static String badEscape(final String text) {
        final int at = indexOfBadEscape(text);
        final String escape = text.substring(at, Math.min(at + 2, text.length()));
        return "'" + escape + "' is not an escape. The escapes are \\\\, \\', \\\", \\n, \\r, \\t and \\u0041. Text "
               + "with backslashes can be written in triple quotes, as \"\"\"C:\\Users\"\"\"";
    }

    private static int indexOfBadEscape(final String text) {
        for (int i = 1; i < text.length() - 1; i++) {
            if (text.charAt(i) == '\\') {
                final char next = text.charAt(i + 1);
                if ("\\'\"nrt".indexOf(next) < 0 && next != 'u') {
                    return i;
                } else if (next == 'u' && !text.substring(i + 2).matches("^[0-9a-fA-F]{4}.*")) {
                    return i;
                }
                i++;
            }
        }
        return 0;
    }

    private List<Param> visitAll(final List<? extends ParseTree> trees) {
        final List<Param> params = new ArrayList<>(trees.size());
        for (final ParseTree tree : trees) {
            params.add(visit(tree));
        }
        return params;
    }

    private Param not(final Token token, final Param param) {
        // not(x) is read as not and then (x), which is not x.
        final Param inner = param instanceof final Brackets brackets
                ? brackets.params[0]
                : param;
        return function(token, "not", List.of(inner));
    }

    private Function function(final Token token, final String name, final List<Param> params) {
        final Function function;
        try {
            function = FunctionFactory.create(expressionContext, name);
        } catch (final DateTimeException e) {
            throw source.refuse(token, e.getMessage(), e);
        }
        if (function == null) {
            throw new IllegalStateException("No function for '" + name + "'");
        } else if (function instanceof final AbstractTextOperator textOperator) {
            // It is written as an operator, as in a like b, so is written back as one.
            textOperator.setUsingOperator();
        }
        return function(token, params, function);
    }

    private Function function(final Token token, final List<Param> params, final Function function) {
        try {
            function.setParams(params.toArray(new Param[0]));
        } catch (final ParseException | DateTimeException e) {
            throw source.refuse(token, e.getMessage(), e);
        }
        return function;
    }

    private TokenException refuse(final Token token, final String message) {
        return source.refuse(token, message);
    }
}
