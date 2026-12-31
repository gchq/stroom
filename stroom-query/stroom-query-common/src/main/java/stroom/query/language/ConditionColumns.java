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

import stroom.query.language.functions.Expression;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.ExpressionParser;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.ParamFactory;
import stroom.query.language.functions.SourceText;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;

/// The hidden columns of the conditions of a `filter` or `having` clause that a term can't hold.
///
/// A condition of either clause tests columns by name, as in `having Events > 5`. So that it can also be written
/// with expressions, as in `having count() - lag(count(), 1) > 5` or `filter lowerCase(UserId) = UserName`, each
/// expression, or each condition that a term can't hold, is given a name, and a term tests the column of that name.
/// Once the whole query has been read, [#resolve] makes the expressions and adds them to the expressions of the
/// query, where each becomes a hidden column of the table. They are made that late so that those of `having` can
/// use the names that the `select` clause gives to its columns, which comes after it.
final class ConditionColumns implements ConditionReader.Columns {

    /// The names given to the expressions of a having clause start with this, and end with a number.
    static final String HAVING_PREFIX = "having_";
    /// The names given to the expressions of a filter clause start with this, and end with a number.
    static final String FILTER_PREFIX = "filter_";

    private final String clause;
    private final String prefix;
    private final SourceText source;
    private final Map<String, Expression> expressionMap;
    // Each expression that is waiting to be made, by the name it has been given.
    private final Map<String, ParserRuleContext> pending = new LinkedHashMap<>();
    // The name given to each expression, by the text of the expression, so that an expression that is written
    // twice gets one column.
    private final Map<String, String> namesByText = new HashMap<>();
    // The names that the terms of the clause test.
    private final List<String> named = new ArrayList<>();
    private int number;

    /// @param clause        The clause, as `having`, for what is said of a mistake.
    /// @param prefix        What the names of the expressions start with.
    /// @param source        The text of the query.
    /// @param expressionMap The named expressions of the query, which the expressions of the clause are added to.
    ConditionColumns(final String clause,
                     final String prefix,
                     final SourceText source,
                     final Map<String, Expression> expressionMap) {
        this.clause = clause;
        this.prefix = prefix;
        this.source = source;
        this.expressionMap = expressionMap;
    }

    @Override
    public String add(final ParserRuleContext expression) {
        return namesByText.computeIfAbsent(key(expression), k -> {
            String name;
            do {
                number++;
                name = prefix + number;
            } while (expressionMap.containsKey(name) || pending.containsKey(name));
            pending.put(name, expression);
            return name;
        });
    }

    // The tokens of an expression, with a space between each, so that the same expression written with other spaces
    // or comments is the same, and `not Done` is not `notDone`.
    private static String key(final ParseTree tree) {
        final StringJoiner joiner = new StringJoiner(" ");
        addTokens(tree, joiner);
        return joiner.toString();
    }

    private static void addTokens(final ParseTree tree, final StringJoiner joiner) {
        if (tree instanceof final TerminalNode terminal) {
            joiner.add(terminal.getText());
        } else {
            for (int i = 0; i < tree.getChildCount(); i++) {
                addTokens(tree.getChild(i), joiner);
            }
        }
    }

    @Override
    public void named(final String name) {
        named.add(name);
    }

    /// Gets the names that the terms of the clause test.
    ///
    /// @return The names.
    List<String> getNamed() {
        return named;
    }

    /// Makes the expressions of the clause and adds them to the expressions of the query. This is done when the
    /// whole query has been read.
    ///
    /// @param expressionContext The context to make expressions in.
    /// @param fieldIndex        The fields that the query's expressions use.
    /// @param names             The expressions that names in the clause's expressions stand for, by name.
    /// @param columnNames       The names of the columns that the query has so far.
    /// @param aggregates        True if the clause's expressions may have an aggregate, such as `count()`.
    /// @return The name of each expression, for the hidden columns to be made from.
    List<String> resolve(final ExpressionContext expressionContext,
                         final FieldIndex fieldIndex,
                         final Map<String, Expression> names,
                         final Set<String> columnNames,
                         final boolean aggregates) {
        final ExpressionParser expressionParser = new ExpressionParser(new ParamFactory(names));
        final List<String> resolved = new ArrayList<>(pending.size());
        pending.forEach((name, tree) -> {
            if (columnNames.contains(name)) {
                throw source.refuse(tree, "The " + clause + " clause uses the name '" + name
                                          + "', so a column can't be called it");
            }
            final Expression expression = expressionParser.parse(expressionContext, fieldIndex, source, tree);
            if (!aggregates && expression.hasAggregate()) {
                throw source.refuse(tree, clause + " is worked out for each row, before any grouping, so it can't "
                                          + "have an aggregate, such as count(). having can");
            }
            expressionMap.put(name, expression);
            resolved.add(name);
        });
        pending.clear();
        return resolved;
    }
}
