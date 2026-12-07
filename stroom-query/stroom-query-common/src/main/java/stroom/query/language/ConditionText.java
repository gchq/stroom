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

import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.StroomQLLiterals;
import stroom.query.api.StroomQLNames;
import stroom.query.language.functions.SourceText;
import stroom.query.language.grammar.StroomQLParser.AdditiveContext;
import stroom.query.language.grammar.StroomQLParser.FunctionPrimaryContext;
import stroom.query.language.grammar.StroomQLParser.NamePrimaryContext;
import stroom.util.shared.NullSafe;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTree;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/// Changes the StroomQL text of conditions, by the grammar of StroomQL, so that only names and functions are changed
/// and never text in quotes that looks like them.
public final class ConditionText {

    private ConditionText() {
        // Utility class.
    }

    /// Copies an expression with each field of its conditions renamed, in their text and in their fields. Terms are
    /// left as they are.
    ///
    /// @param item   The expression, or null.
    /// @param rename Gives the new name of a field from its old one.
    /// @return The copy, or null if the expression is null.
    public static ExpressionItem renameFields(final ExpressionItem item, final Function<String, String> rename) {
        return map(item, condition -> {
            final List<String> fields = new ArrayList<>();
            NullSafe.list(condition.getFields()).forEach(field -> fields.add(rename.apply(field)));
            return condition.copy()
                    .expression(replace(condition.getExpression(), tree ->
                            tree instanceof final NamePrimaryContext name
                                    ? StroomQLNames.format(rename.apply(ConditionReader.name(name.name())))
                                    : null))
                    .fields(List.copyOf(new LinkedHashSet<>(fields)))
                    .build();
        });
    }

    /// Copies an expression with each `param()` and function of the current user in its conditions written as its
    /// value, in quotes, from the parameters of a search, as a source that works out a condition for each row isn't
    /// given them. One whose value isn't among them is left as it is. Terms are left as they are.
    ///
    /// @param item   The expression, or null.
    /// @param params The parameters of the search, by name, with the current user's under the keys of
    ///               [stroom.query.language.functions.ParamKeys].
    /// @return The copy, or null if the expression is null.
    public static ExpressionItem resolveParams(final ExpressionItem item, final Map<String, String> params) {
        return map(item, condition -> condition.copy()
                .expression(resolveParams(condition.getExpression(), params, true))
                .build());
    }

    /// Writes each `param()` of the text of a condition as its value, in quotes, as the values of terms are written
    /// when a query is read. One whose value isn't among the parameters is left as it is. The functions of the current
    /// user are left as they are, to be given their values when the search starts.
    ///
    /// @param expression The text of the condition.
    /// @param params     The parameters, by name.
    /// @return The text.
    static String resolveParamFunctions(final String expression, final Map<String, String> params) {
        return resolveParams(expression, params, false);
    }

    private static String resolveParams(final String expression,
                                        final Map<String, String> params,
                                        final boolean currentUser) {
        return replace(expression, tree -> {
            if (tree instanceof final FunctionPrimaryContext function) {
                final String key = paramKey(function, currentUser);
                final String value = key == null
                        ? null
                        : params.get(key);
                return value == null
                        ? null
                        : StroomQLLiterals.quote(value);
            }
            return null;
        });
    }

    // The key of the parameter that a function gives, if it is param() or, if they are wanted, a function of the
    // current user, or null.
    private static String paramKey(final FunctionPrimaryContext function, final boolean currentUser) {
        final String name = function.functionName().getText().toLowerCase(Locale.ROOT);
        if (function.expression().isEmpty()) {
            return currentUser
                    ? ConditionReader.currentUserKey(name)
                    : null;
        } else if (!ConditionReader.PARAM_FUNCTION.equals(name) || function.expression().size() != 1) {
            return null;
        }
        final AdditiveContext arg = ConditionReader.additive(function.expression().getFirst());
        if (arg == null) {
            return null;
        }
        final String fieldName = ConditionReader.fieldName(arg);
        if (fieldName != null) {
            return fieldName;
        }
        return ConditionReader.isText(arg)
                ? StroomQLLiterals.text(arg.getText())
                : null;
    }

    private static ExpressionItem map(final ExpressionItem item,
                                      final Function<ExpressionCondition, ExpressionCondition> mapper) {
        return switch (item) {
            case null -> null;
            case final ExpressionCondition condition -> mapper.apply(condition);
            case final ExpressionOperator operator -> {
                if (operator.getChildren() == null) {
                    yield operator;
                }
                final List<ExpressionItem> children = new ArrayList<>(operator.getChildren().size());
                operator.getChildren().forEach(child -> children.add(map(child, mapper)));
                yield operator.copy().children(children).build();
            }
            default -> item;
        };
    }

    // The text with each part of it that the replacer gives new text for replaced. A part that is replaced isn't
    // looked into.
    private static String replace(final String expression, final Function<ParseTree, String> replacer) {
        final SourceText source = SourceText.of(expression);
        final List<Replacement> replacements = new ArrayList<>();
        find(source.parser().expressionEntry(), replacer, replacements);
        if (replacements.isEmpty()) {
            return expression;
        }
        replacements.sort(Comparator.comparingInt(Replacement::start));
        // The lexer counts code points, which a character outside the BMP, such as an emoji, is two chars of.
        final StringBuilder sb = new StringBuilder();
        int at = 0;
        for (final Replacement replacement : replacements) {
            sb.append(expression, at, expression.offsetByCodePoints(0, replacement.start()))
                    .append(replacement.text());
            at = expression.offsetByCodePoints(0, replacement.stop() + 1);
        }
        return sb.append(expression.substring(at)).toString();
    }

    private static void find(final ParseTree tree,
                             final Function<ParseTree, String> replacer,
                             final List<Replacement> replacements) {
        final String text = replacer.apply(tree);
        if (text != null && tree instanceof final ParserRuleContext ctx) {
            replacements.add(new Replacement(ctx.getStart().getStartIndex(), ctx.getStop().getStopIndex(), text));
            return;
        }
        // The name given to param() is the name of a parameter, and not a field.
        if (tree instanceof final FunctionPrimaryContext function
            && ConditionReader.PARAM_FUNCTION.equalsIgnoreCase(function.functionName().getText())) {
            return;
        }
        for (int i = 0; i < tree.getChildCount(); i++) {
            find(tree.getChild(i), replacer, replacements);
        }
    }


    // --------------------------------------------------------------------------------


    private record Replacement(int start, int stop, String text) {

    }
}
