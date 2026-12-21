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

package stroom.query.impl;

import stroom.query.language.functions.SourceText;
import stroom.query.language.grammar.StroomQLParser.AndExpressionContext;
import stroom.query.language.grammar.StroomQLParser.FunctionPrimaryContext;
import stroom.query.language.grammar.StroomQLParser.OrExpressionContext;
import stroom.query.language.grammar.StroomQLParser.ParamSourceContext;

import org.antlr.v4.runtime.tree.ParseTree;

import java.util.ArrayList;
import java.util.List;

/// Finds where a query or an expression has `and` and `or` with no brackets between them, as `a and b or c`, which
/// runs, as `and` is worked out first, but may not mean what its author meant. Each is given with the brackets that
/// say what it means: `(a and b) or c`. Also tells whether a query uses `param()`.
final class AndOrWithoutBrackets {

    private static final String PARAM_FUNCTION = "param";

    private AndOrWithoutBrackets() {
        // Static methods only.
    }

    /// Finds them in a query.
    ///
    /// @param query The query.
    /// @return A warning for each, or none if there are none or the query doesn't read.
    static List<String> inQuery(final String query) {
        try {
            final SourceText source = SourceText.of(query);
            return find(source, source.parser().queryEntry());
        } catch (final RuntimeException e) {
            // The query doesn't read, which is said elsewhere.
            return List.of();
        }
    }

    /// Finds them in an expression, as the column of a table has.
    ///
    /// @param expression The expression.
    /// @return A warning for each, or none if there are none or the expression doesn't read.
    static List<String> inExpression(final String expression) {
        try {
            final SourceText source = SourceText.of(expression);
            return find(source, source.parser().expressionEntry());
        } catch (final RuntimeException e) {
            // The expression doesn't read, which is said elsewhere.
            return List.of();
        }
    }

    /// Tells whether a query gives a parameter to `param()`, in a condition or as its data source, whose value is
    /// only known when it is run, as a dashboard or a query document gives it.
    ///
    /// @param query The query.
    /// @return Whether it does, or false if the query doesn't read.
    static boolean usesParam(final String query) {
        try {
            return usesParam(SourceText.of(query).parser().queryEntry());
        } catch (final RuntimeException e) {
            // The query doesn't read, which is said elsewhere.
            return false;
        }
    }

    private static boolean usesParam(final ParseTree tree) {
        // The grammar takes any name called as a data source, and a search refuses one that isn't param.
        if ((tree instanceof final ParamSourceContext paramSource
             && PARAM_FUNCTION.equalsIgnoreCase(paramSource.NAME().getText()))
            || (tree instanceof final FunctionPrimaryContext function
                && PARAM_FUNCTION.equalsIgnoreCase(function.functionName().getText()))) {
            return true;
        }
        for (int i = 0; i < tree.getChildCount(); i++) {
            if (usesParam(tree.getChild(i))) {
                return true;
            }
        }
        return false;
    }

    private static List<String> find(final SourceText source, final ParseTree tree) {
        final List<String> warnings = new ArrayList<>();
        walk(source, tree, warnings);
        return warnings;
    }

    private static void walk(final SourceText source, final ParseTree tree, final List<String> warnings) {
        if (tree instanceof final OrExpressionContext or
            && or.andExpression().size() > 1
            && or.andExpression().stream().anyMatch(and -> and.notExpression().size() > 1)) {
            final List<String> parts = new ArrayList<>();
            for (final AndExpressionContext and : or.andExpression()) {
                parts.add(and.notExpression().size() > 1
                        ? "(" + source.text(and) + ")"
                        : source.text(and));
            }
            warnings.add("'" + source.text(or) + "' has 'and' and 'or' with no brackets between them, so is read "
                         + "as '" + String.join(" or ", parts) + "'. Add the brackets that say what it means");
        }
        for (int i = 0; i < tree.getChildCount(); i++) {
            walk(source, tree.getChild(i), warnings);
        }
    }
}
