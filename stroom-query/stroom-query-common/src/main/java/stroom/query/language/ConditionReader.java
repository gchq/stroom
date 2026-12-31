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

package stroom.query.language;

import stroom.docref.DocRef;
import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.ExpressionUtil;
import stroom.query.api.StroomQLLiterals;
import stroom.query.common.v2.TypedTerms;
import stroom.query.language.functions.Expression;
import stroom.query.language.functions.ExpressionParser;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.HasPattern;
import stroom.query.language.functions.ParamFactory;
import stroom.query.language.functions.ParamKeys;
import stroom.query.language.functions.SourceText;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValBoolean;
import stroom.query.language.functions.ValByte;
import stroom.query.language.functions.ValDate;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValDecimal;
import stroom.query.language.functions.ValDouble;
import stroom.query.language.functions.ValDuration;
import stroom.query.language.functions.ValErr;
import stroom.query.language.functions.ValFloat;
import stroom.query.language.functions.ValInteger;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValPeriod;
import stroom.query.language.functions.ValShort;
import stroom.query.language.functions.ValString;
import stroom.query.language.grammar.StroomQLLexer;
import stroom.query.language.grammar.StroomQLParser.AdditiveContext;
import stroom.query.language.grammar.StroomQLParser.AndExpressionContext;
import stroom.query.language.grammar.StroomQLParser.BetweenConditionContext;
import stroom.query.language.grammar.StroomQLParser.BracketsPrimaryContext;
import stroom.query.language.grammar.StroomQLParser.CompareConditionContext;
import stroom.query.language.grammar.StroomQLParser.ComparisonContext;
import stroom.query.language.grammar.StroomQLParser.ConditionContext;
import stroom.query.language.grammar.StroomQLParser.ExpressionContext;
import stroom.query.language.grammar.StroomQLParser.FunctionPrimaryContext;
import stroom.query.language.grammar.StroomQLParser.InConditionContext;
import stroom.query.language.grammar.StroomQLParser.InOperatorContext;
import stroom.query.language.grammar.StroomQLParser.InValuesContext;
import stroom.query.language.grammar.StroomQLParser.IsNullConditionContext;
import stroom.query.language.grammar.StroomQLParser.LiteralPrimaryContext;
import stroom.query.language.grammar.StroomQLParser.NameContext;
import stroom.query.language.grammar.StroomQLParser.NamePrimaryContext;
import stroom.query.language.grammar.StroomQLParser.NotExpressionContext;
import stroom.query.language.grammar.StroomQLParser.OrExpressionContext;
import stroom.query.language.grammar.StroomQLParser.PostfixContext;
import stroom.query.language.grammar.StroomQLParser.PrimaryContext;
import stroom.query.language.grammar.StroomQLParser.QualifiedNameContext;
import stroom.query.language.grammar.StroomQLParser.QueryPrimaryContext;
import stroom.query.language.grammar.StroomQLParser.TextConditionContext;
import stroom.query.language.grammar.StroomQLParser.TextOperatorContext;
import stroom.query.language.grammar.StroomQLParser.UnaryContext;
import stroom.query.language.token.TimeLiteral;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/// Reads the conditions of `where`, `filter` and `having` into expression trees.
///
/// A condition that is a field compared with a value is a term, whose value is written as a StroomQL literal, so
/// that its type is kept, as `'text'`, `10`, `1h` or `('a', 'b')` for `in`. A date term, as `startOfDay() - P1W`, is
/// kept as
/// it is written, to be worked out when the query runs. A value that is a parameter, as `param('Feed')`, has no type
/// of its own, so a term with one is written as plain text, as terms were before literals, and read by the type of
/// its field. Any other condition, such as one with a text operator or a name on its right, can't be held by a term.
/// In `where` it is a condition item, which holds it as StroomQL text, for a source to work out for each row or
/// refuse. In `filter` and `having` it is worked out in a hidden column, and the term tests that column for being
/// true, as an expression on the left of a condition is worked out in a hidden column that the term tests.
final class ConditionReader {

    /// The name of the function whose value is a parameter of the request.
    static final String PARAM_FUNCTION = "param";
    // The functions that give the current user, by name in lower case, with the key of the parameter that the
    // search is given for each when it runs.
    private static final Map<String, String> CURRENT_USER_KEYS = Map.of(
            "currentuser", ParamKeys.CURRENT_USER,
            "currentuseruuid", ParamKeys.CURRENT_USER_UUID,
            "currentuserdisplayname", ParamKeys.CURRENT_USER_DISPLAY_NAME,
            "currentusersubjectid", ParamKeys.CURRENT_USER_SUBJECT_ID,
            "currentuserfullname", ParamKeys.CURRENT_USER_FULL_NAME);
    // A function whose value changes each time it is worked out.
    private static final String RANDOM_FUNCTION = "random";
    /// The word that comes between `in` and the name of a dictionary.
    static final String DICTIONARY = "dictionary";
    // The value of a term that tests a hidden column of a condition.
    private static final String TRUE = "true";
    private static final int NANOS_PER_MILLI = 1_000_000;
    // What goes between the values of a literal of in or between.
    private static final String SEPARATOR = ", ";
    /// The function that is a source's own search of a field of vectors, as `similar(Vector, 'text')`.
    static final String SIMILAR_FUNCTION = "similar";
    // How has() is written with options.
    private static final String HAS_OPTIONS_EXAMPLE = "has(Message, 'login', 'fuzziness', 'AUTO')";
    // The largest exponent, either way, of a number in a condition, which is that of a double.
    private static final int MAX_NUMBER_EXPONENT = 308;

    private final SourceText source;
    private final stroom.query.language.functions.ExpressionContext expressionContext;
    private final Map<String, String> paramMap;
    private final Function<String, DocRef> dictionaryResolver;

    /// @param source             The text of the query.
    /// @param expressionContext  The context, with the time zone of the query, that date terms are checked in.
    /// @param paramMap           The parameters of the request, by name.
    /// @param dictionaryResolver Finds a dictionary by its name, or says why it can't.
    ConditionReader(final SourceText source,
                    final stroom.query.language.functions.ExpressionContext expressionContext,
                    final Map<String, String> paramMap,
                    final Function<String, DocRef> dictionaryResolver) {
        this.source = source;
        this.expressionContext = expressionContext;
        this.paramMap = paramMap;
        this.dictionaryResolver = dictionaryResolver;
    }

    /// Reads the conditions of a clause.
    ///
    /// @param parts   The conditions, which are joined by `and`.
    /// @param clause  The clause, as `where`, for what is said of a condition it can't have.
    /// @param columns What makes the hidden columns of conditions that a term can't hold, or null if the clause
    ///                can't have them.
    /// @return The expression tree.
    ExpressionOperator read(final List<? extends ParserRuleContext> parts,
                            final String clause,
                            final Columns columns) {
        final List<ExpressionItem> items = new ArrayList<>(parts.size());
        for (final ParserRuleContext part : parts) {
            items.add(item(part, clause, columns));
        }
        final ExpressionOperator operator = items.size() == 1
                                            && items.getFirst() instanceof final ExpressionOperator only
                ? only
                : ExpressionOperator.builder().children(items).build();
        return ExpressionUtil.simplify(operator);
    }

    // A condition, or conditions joined by and, or and not.
    private ExpressionItem item(final ParserRuleContext ctx, final String clause, final Columns columns) {
        return switch (ctx) {
            case final ExpressionContext expression -> item(expression.orExpression(), clause, columns);
            case final OrExpressionContext or -> or.andExpression().size() == 1
                    ? item(or.andExpression().getFirst(), clause, columns)
                    : operator(Op.OR, or.andExpression(), clause, columns);
            case final AndExpressionContext and -> and.notExpression().size() == 1
                    ? item(and.notExpression().getFirst(), clause, columns)
                    : operator(Op.AND, and.notExpression(), clause, columns);
            case final NotExpressionContext not -> not.NOT() != null
                    ? ExpressionOperator.builder().op(Op.NOT).addItem(item(not.notExpression(), clause, columns))
                            .build()
                    : item(not.comparison(), clause, columns);
            case final ComparisonContext comparison -> comparison(comparison, clause, columns);
            default -> throw new IllegalStateException("Unexpected part of a condition: " + ctx.getClass());
        };
    }

    // A decimal written out in full, as not every field can read one with an exponent, and with a point, as 3.0, so
    // that a whole one is still read as a decimal, and not as a long.
    private static String decimalLiteral(final BigDecimal decimal) {
        final String text = decimal.signum() == 0
                ? "0"
                : decimal.stripTrailingZeros().toPlainString();
        return text.indexOf('.') < 0
                ? text + ".0"
                : text;
    }

    private ExpressionOperator operator(final Op op,
                                        final List<? extends ParserRuleContext> parts,
                                        final String clause,
                                        final Columns columns) {
        final ExpressionOperator.Builder builder = ExpressionOperator.builder().op(op);
        parts.forEach(part -> builder.addItem(item(part, clause, columns)));
        return builder.build();
    }

    private ExpressionItem comparison(final ComparisonContext ctx, final String clause, final Columns columns) {
        if (ctx.condition().isEmpty()
            && single(ctx.additive()) instanceof final BracketsPrimaryContext brackets) {
            // Conditions in brackets.
            return item(brackets.expression(), clause, columns);
        }
        // Old queries named a field in quotes, which would now be text that is compared with a value.
        if (ctx.condition().size() == 1 && isText(ctx.additive())) {
            throw source.refuse(ctx.additive(), quotedTextMessage(source.text(ctx.additive())));
        }
        // A source's own search of a field, as has(Message, 'login', 'fuzziness', 'AUTO'), is a term in where.
        if (ctx.condition().isEmpty()
            && "where".equals(clause)
            && single(ctx.additive()) instanceof final FunctionPrimaryContext function) {
            final ExpressionTerm term = functionTerm(function);
            if (term != null) {
                return term;
            }
        }
        final ExpressionItem term = ctx.condition().size() == 1
                ? term(ctx, clause, columns)
                : null;
        if (term != null) {
            return term;
        }
        if (columns == null) {
            return condition(ctx, clause);
        }
        return ExpressionTerm.builder()
                .field(columns.add(ctx))
                .condition(Condition.EQUALS)
                .literal(TRUE)
                .build();
    }

    // A condition that isn't a field compared with a value, held as it is written, for a source to work out for
    // each row. Its parameters are written in as their values, and the current user is given when the search
    // starts.
    private ExpressionCondition condition(final ParserRuleContext ctx, final String clause) {
        final FieldIndex fieldIndex = new FieldIndex();
        final Expression expression = new ExpressionParser(new ParamFactory(Map.of()))
                .parse(expressionContext, fieldIndex, source, ctx);
        if (expression.hasAggregate()) {
            throw source.refuse(ctx, clause + " is worked out for each row, so it can't have an aggregate, such as "
                                     + "count(). having can");
        }
        final String missing = missingParam(ctx);
        if (missing != null) {
            throw source.refuse(ctx, "The condition uses the parameter '" + missing + "', which has no value");
        }
        // A parameter's value is written in, as a term's is, as not every source that works out conditions is given
        // the parameters. The current user is given when the search starts.
        return ExpressionCondition.builder()
                .expression(ConditionText.resolveParamFunctions(source.text(ctx), paramMap))
                .fields(List.of(fieldIndex.getFields()))
                .build();
    }

    // The term of a field compared with a value, or null if the condition is not one. In filter and having, the
    // field may be an expression, which a hidden column holds.
    private ExpressionItem term(final ComparisonContext ctx, final String clause, final Columns columns) {
        final AdditiveContext left = ctx.additive();
        final String name = fieldName(left);
        final Supplier<String> field;
        if (name != null) {
            field = () -> {
                if (columns != null) {
                    columns.named(name);
                }
                return name;
            };
        } else if (columns != null && !hasQuery(left)) {
            field = () -> columns.add(left);
        } else {
            return null;
        }
        final ConditionContext condition = ctx.condition().getFirst();
        return switch (condition) {
            case final CompareConditionContext compare -> compare(field, compare, clause);
            case final BetweenConditionContext between -> between(field, between, clause);
            case final InConditionContext in -> in(field, in, clause);
            case final TextConditionContext text -> has(field, text, clause);
            case final IsNullConditionContext isNull -> ExpressionTerm.builder()
                    .field(field.get())
                    .condition(isNull.NOT() != null
                            ? Condition.IS_NOT_NULL
                            : Condition.IS_NULL)
                    .build();
            default -> null;
        };
    }

    private ExpressionTerm compare(final Supplier<String> field,
                                   final CompareConditionContext ctx,
                                   final String clause) {
        final Condition condition = switch (ctx.comparisonOperator().getStart().getType()) {
            case StroomQLLexer.EQUALS, StroomQLLexer.DOUBLE_EQUALS -> Condition.EQUALS;
            case StroomQLLexer.NOT_EQUALS -> Condition.NOT_EQUALS;
            case StroomQLLexer.LESS -> Condition.LESS_THAN;
            case StroomQLLexer.LESS_EQUAL -> Condition.LESS_THAN_OR_EQUAL_TO;
            case StroomQLLexer.GREATER -> Condition.GREATER_THAN;
            case StroomQLLexer.GREATER_EQUAL -> Condition.GREATER_THAN_OR_EQUAL_TO;
            default -> null;
        };
        if (condition == null) {
            return null;
        }
        final Value value = value(ctx.additive(), clause);
        return value == null
                ? null
                : value.addTo(ExpressionTerm.builder().field(field.get()).condition(condition)).build();
    }

    private ExpressionItem between(final Supplier<String> field,
                                   final BetweenConditionContext ctx,
                                   final String clause) {
        final Value from = listValue(ctx.additive(0), clause, false);
        final Value to = listValue(ctx.additive(1), clause, false);
        if (from == null || to == null) {
            return null;
        }
        return not(ctx.NOT() != null, Value.join(List.of(from, to), "(", ")")
                .addTo(ExpressionTerm.builder().field(field.get()).condition(Condition.BETWEEN))
                .build());
    }

    private ExpressionItem in(final Supplier<String> field, final InConditionContext ctx, final String clause) {
        final InOperatorContext operator = ctx.inOperator();
        // in~ ignores case, which a term can't say.
        if (operator.IN() == null && operator.BANG_IN() == null) {
            return null;
        }
        final boolean negated = operator.NOT() != null || operator.BANG_IN() != null;
        final InValuesContext values = ctx.inValues();
        if (values.query() != null) {
            throw source.refuse(values, ExpressionParser.BRACKETED_QUERY_MESSAGE);
        } else if (values.NAME() != null) {
            final DocRef dictionary = dictionary(values);
            return not(negated, ExpressionTerm.builder()
                    .field(field.get())
                    .condition(Condition.IN_DICTIONARY)
                    .docRef(dictionary)
                    .build());
        } else if (values.LEFT_PAREN() == null) {
            return null;
        }
        final List<Value> list = new ArrayList<>(values.expression().size());
        for (final ExpressionContext value : values.expression()) {
            final AdditiveContext additive = additive(value);
            final Value listValue = additive == null
                    ? null
                    : listValue(additive, clause, true);
            if (listValue == null) {
                return null;
            }
            list.add(listValue);
        }
        return not(negated, Value.join(list, "(", ")")
                .addTo(ExpressionTerm.builder().field(field.get()).condition(Condition.IN))
                .build());
    }

    // A term of has, as Message has 'failed login', or null if the operator isn't has or has_cs, or the pattern
    // isn't a value of text, so is worked out for each row.
    private ExpressionItem has(final Supplier<String> field, final TextConditionContext ctx, final String clause) {
        final TextOperatorContext operator = ctx.textOperator();
        final Condition condition;
        if (operator.HAS() != null || operator.BANG_HAS() != null) {
            condition = Condition.HAS;
        } else if (operator.HAS_CS() != null || operator.BANG_HAS_CS() != null) {
            condition = Condition.HAS_CASE_SENSITIVE;
        } else {
            return null;
        }
        final Value pattern = hasPattern(ctx.additive(), clause);
        if (pattern == null) {
            return null;
        }
        final boolean negated = operator.NOT() != null
                                || operator.BANG_HAS() != null
                                || operator.BANG_HAS_CS() != null;
        return not(negated, pattern.addTo(ExpressionTerm.builder().field(field.get()).condition(condition)).build());
    }

    // The pattern of has, which is refused if it has no word or a quote with no other, or null if it isn't a value
    // of text.
    private Value hasPattern(final AdditiveContext ctx, final String clause) {
        final Value pattern = value(ctx, clause);
        if (pattern == null || (pattern.literal() != null && !StroomQLLiterals.isText(pattern.literal()))) {
            return null;
        }
        try {
            HasPattern.of(pattern.text());
        } catch (final IllegalArgumentException e) {
            throw source.refuse(ctx, e.getMessage());
        }
        return pattern;
    }

    // A function of a where that is a source's own search of a field, as a term of the field: has() and has_cs(),
    // with any options of the search after the field and the pattern, as names and values in turn, and similar(),
    // which is the term of a field of vectors that a search of one has always had. Null if it is another function,
    // or its first argument isn't a field, when it is worked out as a function, which refuses options and similar().
    private ExpressionTerm functionTerm(final FunctionPrimaryContext ctx) {
        final String name = ctx.functionName().getText().toLowerCase(Locale.ROOT);
        final Condition condition;
        if (HasPattern.NAME.equals(name)) {
            condition = Condition.HAS;
        } else if (HasPattern.CS.equals(name)) {
            condition = Condition.HAS_CASE_SENSITIVE;
        } else if (SIMILAR_FUNCTION.equals(name)) {
            condition = Condition.EQUALS;
        } else {
            return null;
        }
        final List<ExpressionContext> args = ctx.expression();
        final AdditiveContext fieldArg = args.isEmpty()
                ? null
                : additive(args.getFirst());
        final String field = fieldArg == null
                ? null
                : fieldName(fieldArg);
        final boolean similar = Condition.EQUALS.equals(condition);
        if (similar && (field == null || args.size() != 2)) {
            throw source.refuse(ctx, "similar() takes a field of vectors and text, as in similar(Vector, 'text')");
        } else if (field == null && args.size() > 2) {
            throw source.refuse(args.getFirst(), "The first argument of has() with options is a field, which the "
                                                 + "source searches itself, as in " + HAS_OPTIONS_EXAMPLE);
        } else if (field == null || args.size() < 2) {
            return null;
        }
        final AdditiveContext textArg = additive(args.get(1));
        if (similar) {
            final Value text = textArg == null
                    ? null
                    : value(textArg, "where");
            if (text == null || (text.literal() != null && !StroomQLLiterals.isText(text.literal()))) {
                throw source.refuse(args.get(1), "The text of similar() is a value of text, as in similar(Vector, "
                                                 + "'failed login')");
            }
            // A field of vectors is searched by the text of an untyped term, as it always has been, marked so that
            // a source refuses it of any other field.
            return ExpressionTerm.builder()
                    .field(field)
                    .condition(condition)
                    .value(text.text())
                    .options(Map.of(TypedTerms.SIMILAR_OPTION, "true"))
                    .build();
        }
        final Value pattern = textArg == null
                ? null
                : hasPattern(textArg, "where");
        if (pattern == null) {
            if (args.size() > 2) {
                throw source.refuse(args.get(1), "The pattern of has() with options is a value of text, as in "
                                                 + HAS_OPTIONS_EXAMPLE);
            }
            return null;
        }
        return pattern.addTo(ExpressionTerm.builder()
                        .field(field)
                        .condition(condition)
                        .options(hasOptions(args.subList(2, args.size()))))
                .build();
    }

    // The options of has(), as names and values in turn, or null if it has none.
    private Map<String, String> hasOptions(final List<ExpressionContext> args) {
        if (args.isEmpty()) {
            return null;
        } else if (args.size() % 2 != 0) {
            throw source.refuse(args.getLast(), "The options of has() are names and values in turn, as in "
                                                + HAS_OPTIONS_EXAMPLE + ", so this name has no value");
        }
        final Map<String, String> options = new LinkedHashMap<>();
        for (int i = 0; i < args.size(); i += 2) {
            final String option = optionValue(args.get(i));
            if (option == null || options.containsKey(option)) {
                throw source.refuse(args.get(i), option == null
                        ? "The name of an option of has() is text, as in " + HAS_OPTIONS_EXAMPLE
                        : "The option '" + option + "' of has() is given more than once");
            }
            final String value = optionValue(args.get(i + 1));
            if (value == null) {
                throw source.refuse(args.get(i + 1), "The value of an option of has() is text, a number or a "
                                                     + "boolean, as in " + HAS_OPTIONS_EXAMPLE);
            }
            options.put(option, value);
        }
        return options;
    }

    // The text of a name or value of an option, which is a constant, or null if it isn't one.
    private String optionValue(final ExpressionContext ctx) {
        final AdditiveContext additive = additive(ctx);
        final Value value = additive == null
                ? null
                : value(additive, "where");
        return value == null || value.text().isBlank()
                ? null
                : value.text();
    }

    // A term, or not the term.
    private static ExpressionItem not(final boolean negated, final ExpressionTerm term) {
        return negated
                ? ExpressionOperator.builder().op(Op.NOT).addItem(term).build()
                : term;
    }

    private DocRef dictionary(final InValuesContext ctx) {
        if (!DICTIONARY.equalsIgnoreCase(ctx.NAME().getText())) {
            throw source.refuse(ctx.NAME().getSymbol(), "Expected the values of in in brackets, as in x in ('a', "
                                                        + "'b'), or a dictionary, as in x in dictionary Words");
        }
        final String name = ctx.name() != null
                ? name(ctx.name())
                : ExpressionParser.quotedText(source, ctx.getStop());
        try {
            return dictionaryResolver.apply(name.trim());
        } catch (final RuntimeException e) {
            throw source.refuse(ctx, e.getMessage());
        }
    }

    // A value of between or in. Sources read their values as text with commas between them, which they split, so
    // text can't yet have a comma, nor text of in a space, as some sources split them there too. A parameter is left
    // as it is, as it may be a list.
    private Value listValue(final AdditiveContext ctx, final String clause, final boolean in) {
        final Value listValue = value(ctx, clause);
        if (listValue == null || isParam(ctx) || !isTextValue(ctx)) {
            return listValue;
        }
        final String value = listValue.text();
        if (in && (value.isEmpty() || value.contains(",") || value.chars().anyMatch(Character::isWhitespace))) {
            throw source.refuse(ctx, "Text in the values of in can't yet be empty, or have a comma or a space");
        } else if (!in && value.contains(",")) {
            throw source.refuse(ctx, "Text in a value of between can't yet have a comma");
        }
        return listValue;
    }

    // A value, or null if it is not one, as when it names a field.
    private Value value(final AdditiveContext ctx, final String clause) {
        if (isParam(ctx)) {
            return Value.untyped(param((FunctionPrimaryContext) single(ctx)));
        }
        final String currentUserKey = currentUserKey(ctx);
        if (currentUserKey != null) {
            // The search is given the current user as a parameter when it runs, which the term names. Filter and
            // having work it out for each row, in a hidden column.
            return "where".equals(clause)
                    ? Value.untyped("${" + currentUserKey + "}")
                    : null;
        }
        // A field compared with another is a condition item in where, and a hidden column in filter and having.
        if (fieldName(ctx) != null) {
            return null;
        }
        if (!isConstant(ctx)) {
            return null;
        }
        // A number is read as it is written, as a double can't hold every number that a field can.
        final String number = number(ctx);
        if (number != null) {
            return Value.of(number);
        } else if (hasAggregate(ctx)) {
            return null;
        }
        // A function such as concat() leaves out a null, so a parameter with no value would quietly change the
        // value.
        final String missing = missingParam(ctx);
        if (missing != null) {
            throw source.refuse(ctx, "The value uses the parameter '" + missing + "', which has no value");
        }
        final Val value = ExpressionParser.evaluateConstant(expressionContext, source, ctx, paramMap);
        // A date term is worked out again when the query runs, without the parameters, so one that uses a parameter
        // is written as its value.
        final boolean usesParam = usesParam(ctx);
        return switch (value) {
            case final ValString text -> Value.text(text.toString());
            case final ValBoolean bool -> Value.of(bool.toString());
            case final ValDate ignored when usesParam -> Value.written(value);
            case final ValDateTime ignored when usesParam -> Value.written(value);
            case final ValDate ignored -> Value.of(date(ctx));
            case final ValDateTime ignored -> Value.of(date(ctx));
            case final ValDuration duration -> Value.of(duration(ctx, duration));
            case final ValPeriod period -> Value.of(period(ctx, period));
            case final ValNull ignored when usesParam -> throw source.refuse(ctx, "The value is null, as a parameter "
                                                                                + "that it uses has no value");
            case final ValNull ignored -> throw source.refuse(ctx, "Nothing is equal to null, nor less or more. A "
                                                                   + "field with no value is found by is null, as "
                                                                   + "in x is null");
            case final ValErr error -> throw source.refuse(ctx, error.getMessage());
            case final ValDouble ignored -> Value.of(decimal(ctx, value.toDouble(),
                    Double.toString(value.toDouble())));
            // A float is written with its own digits, as 0.1 and not 0.10000000149011612.
            case final ValFloat ignored -> Value.of(decimal(ctx, value.toDouble(),
                    Float.toString(value.toDouble().floatValue())));
            case final ValLong ignored -> Value.of(value.toString());
            case final ValInteger ignored -> Value.of(value.toString());
            case final ValShort ignored -> Value.of(value.toString());
            case final ValByte ignored -> Value.of(value.toString());
            case final ValDecimal decimal -> Value.of(decimalLiteral(decimal.getValue()));
            // Any other value, such as an IP address, is written as text.
            default -> Value.text(value.toString());
        };
    }

    // A number that is worked out, written out in full, as not every field can read one with an exponent.
    private String decimal(final AdditiveContext ctx, final double number, final String digits) {
        if (!Double.isFinite(number)) {
            throw source.refuse(ctx, "The value is not a number that can be compared with a field, as it is too "
                                     + "large or is not a number at all");
        } else if (number == 0) {
            return "0";
        }
        return new BigDecimal(digits).stripTrailingZeros().toPlainString();
    }

    // The key of the parameter of the current user that a value is, as currentUser() is, or null if it is not one.
    private static String currentUserKey(final AdditiveContext ctx) {
        return single(ctx) instanceof final FunctionPrimaryContext function && function.expression().isEmpty()
                ? currentUserKey(function.functionName().getText())
                : null;
    }

    /// The key of the parameter that the search is given for a function of the current user, as `currentUser()`.
    ///
    /// @param functionName The name of the function, in any case.
    /// @return The key, or null if it is not a function of the current user.
    static String currentUserKey(final String functionName) {
        return CURRENT_USER_KEYS.get(functionName.toLowerCase(Locale.ROOT));
    }

    // A duration, written in the short form, as in 1h30m, which the sources read. Sources compare whole
    // milliseconds.
    private String duration(final AdditiveContext ctx, final ValDuration duration) {
        if (duration.toDuration().getNano() % NANOS_PER_MILLI != 0) {
            throw source.refuse(ctx, "A duration with a part of a millisecond can't be compared with a field");
        }
        return TimeLiteral.formatCompound(duration.toDuration());
    }

    // A period has no fixed length, so is never compared with a duration, and no field of a source holds periods.
    private String period(final AdditiveContext ctx, final ValPeriod period) {
        throw source.refuse(ctx, "A period has no fixed length, so can't be compared with a field: " + period
                                 + " is a step of the calendar. Write a duration, as in 30d or 24h");
    }

    // The name of a parameter that a part of an expression gives to param() and that has no value, or null if
    // there is none.
    private String missingParam(final ParseTree tree) {
        if (tree instanceof final FunctionPrimaryContext function
            && PARAM_FUNCTION.equalsIgnoreCase(function.functionName().getText())
            && function.expression().size() == 1) {
            final AdditiveContext arg = additive(function.expression().getFirst());
            if (arg != null && isText(arg)) {
                final String key = ExpressionParser.quotedText(source, arg.getStart());
                return paramMap.containsKey(key)
                        ? null
                        : key;
            }
        }
        for (int i = 0; i < tree.getChildCount(); i++) {
            final String missing = missingParam(tree.getChild(i));
            if (missing != null) {
                return missing;
            }
        }
        return null;
    }

    // Whether a part of an expression has param() in it.
    private static boolean usesParam(final ParseTree tree) {
        if (tree instanceof final FunctionPrimaryContext function
            && PARAM_FUNCTION.equalsIgnoreCase(function.functionName().getText())) {
            return true;
        }
        for (int i = 0; i < tree.getChildCount(); i++) {
            if (usesParam(tree.getChild(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isParam(final AdditiveContext ctx) {
        return single(ctx) instanceof final FunctionPrimaryContext function
               && PARAM_FUNCTION.equalsIgnoreCase(function.functionName().getText());
    }

    // Whether a value, which is a constant, is text, as written in quotes or worked out, as by concat().
    private boolean isTextValue(final AdditiveContext ctx) {
        return isText(ctx)
               || (number(ctx) == null
                   && ExpressionParser.evaluateConstant(expressionContext, source, ctx, paramMap) instanceof ValString);
    }

    // A date term, which is kept as it is written, so that `now()` is the time that the query runs.
    private String date(final AdditiveContext ctx) {
        ExpressionParser.parseDateTerm(expressionContext, source, ctx);
        return source.text(ctx);
    }

    private String param(final FunctionPrimaryContext ctx) {
        if (ctx.expression().size() != 1) {
            throw source.refuse(ctx, "Expected the name of one parameter, as in param('Feed')");
        }
        final AdditiveContext arg = additive(ctx.expression().getFirst());
        final String name = arg == null
                ? null
                : fieldName(arg);
        final String key;
        if (name != null) {
            key = name;
        } else if (arg != null && isText(arg)) {
            key = ExpressionParser.quotedText(source, arg.getStart());
        } else {
            throw source.refuse(ctx.expression().getFirst(), "Expected the name of a parameter, as in "
                                                             + "param('Feed')");
        }
        final String value = paramMap.get(key);
        if (value == null) {
            throw source.refuse(ctx, "The value uses the parameter '" + key + "', which has no value");
        }
        return value;
    }

    // A number, written out in full, as not every field can read one with an exponent, or null if it is not a
    // number that is written as it is, with or without a sign.
    private String number(final AdditiveContext ctx) {
        final UnaryContext unary = singleUnary(ctx);
        if (unary == null) {
            return null;
        }
        String sign = "";
        UnaryContext inner = unary;
        if (inner.MINUS() != null || inner.PLUS() != null) {
            sign = inner.MINUS() != null
                    ? "-"
                    : "+";
            inner = inner.unary();
            if (inner.MINUS() != null || inner.PLUS() != null) {
                return null;
            }
        }
        if (!(primary(inner) instanceof final LiteralPrimaryContext literal)) {
            return null;
        }
        final Token token = literal.literal().getStart();
        if (token.getType() != StroomQLLexer.LONG && token.getType() != StroomQLLexer.DOUBLE) {
            return null;
        }
        final String text = token.getText().replace("_", "");
        if (text.startsWith("0x") || text.startsWith("0X")) {
            // A long that is too large is said by the parser of expressions.
            final Val value = ExpressionParser.evaluateConstant(expressionContext, source, literal, paramMap);
            return sign + value;
        }
        if (!text.toLowerCase(Locale.ROOT).contains("e")) {
            return sign + text;
        }
        final BigDecimal number;
        try {
            number = new BigDecimal(text);
        } catch (final NumberFormatException e) {
            throw source.refuse(literal, "Number is out of range. Put it in quotes if it is text");
        }
        if (number.signum() == 0) {
            return "0";
        }
        // Check the size before writing the number out, as its digits could be many.
        final long exponent = (long) number.precision() - number.scale() - 1;
        if (Math.abs(exponent) > MAX_NUMBER_EXPONENT || Double.isInfinite(number.doubleValue())) {
            throw source.refuse(literal, "Number is out of range. Put it in quotes if it is text");
        }
        return sign + number.toPlainString();
    }

    /// Whether a comparison is one of equality, written `=` or, as Kusto writes it, `==`.
    ///
    /// @param compare The comparison.
    /// @return True if it is `=` or `==`.
    static boolean isEquals(final CompareConditionContext compare) {
        final int type = compare.comparisonOperator().getStart().getType();
        return type == StroomQLLexer.EQUALS || type == StroomQLLexer.DOUBLE_EQUALS;
    }

    /// Says that text in quotes is text and not a name, as old queries named fields in quotes.
    ///
    /// @param written The text as it is written, with its quotes.
    /// @return The message.
    static String quotedTextMessage(final String written) {
        return written + " is text, as quotes only make a name after from, join, as and dictionary. A field whose "
               + "name has a space or a symbol is written ${...}, as ${Event Time}";
    }

    /// Whether a part of an expression is only text in quotes.
    ///
    /// @param ctx The part.
    /// @return True if it is a text literal and nothing else.
    static boolean isText(final AdditiveContext ctx) {
        return single(ctx) instanceof final LiteralPrimaryContext literal
               && (literal.literal().TEXT() != null
                   || literal.literal().TRIPLE_TEXT() != null
                   || literal.literal().BAD_TEXT() != null);
    }

    // Whether a part of an expression names no field, so has the one value whatever the row.
    private static boolean isConstant(final ParseTree tree) {
        if (tree instanceof NamePrimaryContext || tree instanceof QueryPrimaryContext) {
            return false;
        } else if (tree instanceof final FunctionPrimaryContext function) {
            // The current user is only known when the query runs, and random() changes each time.
            final String functionName = function.functionName().getText().toLowerCase(Locale.ROOT);
            if (CURRENT_USER_KEYS.containsKey(functionName) || RANDOM_FUNCTION.equals(functionName)) {
                return false;
            }
        }
        for (int i = 0; i < tree.getChildCount(); i++) {
            if (!isConstant(tree.getChild(i))) {
                return false;
            }
        }
        return true;
    }

    // Whether a part of an expression that names no field has an aggregate, as in lag(count(), 1) * 2, which is
    // worked out for each group, so is not a value.
    private boolean hasAggregate(final AdditiveContext ctx) {
        return new ExpressionParser(new ParamFactory(Map.of()))
                .parse(expressionContext, new FieldIndex(), source, ctx)
                .hasAggregate();
    }

    // Whether a part of an expression has a query in brackets, which is only read at the top of where.
    private static boolean hasQuery(final ParseTree tree) {
        if (tree instanceof QueryPrimaryContext || tree instanceof final InValuesContext in && in.query() != null) {
            return true;
        }
        for (int i = 0; i < tree.getChildCount(); i++) {
            if (hasQuery(tree.getChild(i))) {
                return true;
            }
        }
        return false;
    }

    /// The name of a field, if that is all that a part of an expression is, as `UserId`, `hr.UserId` or
    /// `${Event Time}`.
    ///
    /// @param ctx The part of an expression.
    /// @return The name, or null if it is not one.
    static String fieldName(final AdditiveContext ctx) {
        return single(ctx) instanceof final NamePrimaryContext namePrimary
                ? name(namePrimary.name())
                : null;
    }

    /// The name that a name is written as, without the `${…}` of one that has a space or a symbol.
    ///
    /// @param ctx The name.
    /// @return The name.
    static String name(final NameContext ctx) {
        final String text = ctx.getText();
        return ctx.BRACED_NAME() != null
                ? text.substring(2, text.length() - 1)
                : text;
    }

    /// The name that the parts of a name are written as, with dots between them, as `hr.UserId`.
    ///
    /// @param parts The parts.
    /// @return The name.
    static String name(final List<NameContext> parts) {
        final StringBuilder name = new StringBuilder();
        for (final NameContext part : parts) {
            if (!name.isEmpty()) {
                name.append('.');
            }
            name.append(name(part));
        }
        return name.toString();
    }

    /// The name that a qualified name is written as, as `hr.UserId`.
    ///
    /// @param ctx The qualified name.
    /// @return The name.
    static String name(final QualifiedNameContext ctx) {
        return name(ctx.name());
    }

    /// The part of an expression that is all of it, if it has no logic or condition, such as a value.
    ///
    /// @param ctx The expression.
    /// @return The part, or null if the expression has logic or a condition.
    static AdditiveContext additive(final ExpressionContext ctx) {
        final OrExpressionContext or = ctx.orExpression();
        if (or.andExpression().size() != 1) {
            return null;
        }
        final AndExpressionContext and = or.andExpression().getFirst();
        if (and.notExpression().size() != 1) {
            return null;
        }
        final NotExpressionContext not = and.notExpression().getFirst();
        if (not.NOT() != null || !not.comparison().condition().isEmpty()) {
            return null;
        }
        return not.comparison().additive();
    }

    /// The conditions of an expression that are joined by `and` at its top, as `a = 1`, `b = 2` and `(c = 3 or
    /// d = 4)` are in `a = 1 and b = 2 and (c = 3 or d = 4)`.
    ///
    /// @param ctx The expression.
    /// @return The conditions, which are the expression alone if it has `or` at its top.
    static List<ParserRuleContext> andParts(final ExpressionContext ctx) {
        final OrExpressionContext or = ctx.orExpression();
        if (or.andExpression().size() != 1) {
            return List.of(ctx);
        }
        return List.copyOf(or.andExpression().getFirst().notExpression());
    }

    // The one unary of an additive with no operators.
    private static UnaryContext singleUnary(final AdditiveContext ctx) {
        if (ctx.multiplicative().size() != 1
            || ctx.multiplicative().getFirst().power().size() != 1
            || ctx.multiplicative().getFirst().power().getFirst().unary().size() != 1) {
            return null;
        }
        return ctx.multiplicative().getFirst().power().getFirst().unary().getFirst();
    }

    /// The one primary of a part of an expression with no operators or signs, as a name, a literal or a function.
    ///
    /// @param ctx The part of an expression.
    /// @return The primary, or null if it has an operator or a sign.
    static PrimaryContext single(final AdditiveContext ctx) {
        final UnaryContext unary = singleUnary(ctx);
        return unary == null
                ? null
                : primary(unary);
    }

    private static PrimaryContext primary(final UnaryContext unary) {
        final PostfixContext postfix = unary.postfix();
        if (postfix == null || !postfix.expression().isEmpty()) {
            return null;
        }
        return postfix.primary();
    }


    // --------------------------------------------------------------------------------


    /// A value of a term: the text that a term without a literal has, and the literal, which is null if the value
    /// has no type, as a parameter has none.
    ///
    /// @param text    The text.
    /// @param literal The literal, or null.
    private record Value(String text, String literal) {

        // A value that is written as it is, as a number is.
        static Value of(final String text) {
            return new Value(text, text);
        }

        // A date or a datetime, which has no literal, so is written as StroomQL makes it, as date('2024-07-01').
        static Value written(final Val val) {
            final StringBuilder sb = new StringBuilder();
            val.appendString(sb);
            return new Value(val.toString(), sb.toString());
        }

        // Text, which is written in quotes.
        static Value text(final String text) {
            return new Value(text, StroomQLLiterals.quote(text));
        }

        // A value of no type.
        static Value untyped(final String text) {
            return new Value(text, null);
        }

        // The values of in or between, as one, which has no type if any of them has none.
        static Value join(final List<Value> values, final String open, final String close) {
            final List<String> texts = new ArrayList<>(values.size());
            final List<String> literals = new ArrayList<>(values.size());
            boolean typed = true;
            for (final Value value : values) {
                texts.add(value.text());
                literals.add(value.literal());
                typed &= value.literal() != null;
            }
            return new Value(String.join(SEPARATOR, texts), typed
                    ? open + String.join(SEPARATOR, literals) + close
                    : null);
        }

        // Gives a term the value, as its literal if it has one. Text with ${ in it is as it is written, so the term
        // takes no parameters, as a dashboard writes its parameters into the text of terms but never into
        // StroomQL's.
        ExpressionTerm.Builder addTo(final ExpressionTerm.Builder builder) {
            if (literal == null) {
                return builder.value(text);
            }
            return builder.literal(literal).takesParams(!literal.contains("${"));
        }
    }


    // --------------------------------------------------------------------------------


    /// What makes the hidden columns of a clause, which are worked out for each row so that a term can test them,
    /// and is told the names that its terms test.
    interface Columns {

        /// Adds a hidden column of an expression or a condition.
        ///
        /// @param expression The expression or condition.
        /// @return The name of the column.
        String add(ParserRuleContext expression);

        /// Is told a name that a term tests.
        ///
        /// @param name The name.
        void named(String name);
    }
}
