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

package stroom.query.common.v2;

import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.ExpressionParser;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.ParamFactory;
import stroom.util.shared.NullSafe;

import java.text.ParseException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/// Checks that each condition of an expression names the fields that it uses, as a condition's fields come with it
/// from whoever made it, and what reads the expression trusts them, as in whether it uses a field that is left out.
public final class ConditionFields {

    private ConditionFields() {
        // Utility class.
    }

    /// Checks each condition of an expression, at any depth.
    ///
    /// @param item The expression, or null.
    /// @throws IllegalArgumentException If a condition can't be read, or its fields aren't those that it uses.
    public static void check(final ExpressionItem item) {
        switch (item) {
            case null -> {
            }
            case final ExpressionOperator operator -> NullSafe.list(operator.getChildren())
                    .forEach(ConditionFields::check);
            case final ExpressionCondition condition -> check(condition);
            default -> {
            }
        }
    }

    /// Gives the names of the fields that a condition, written in StroomQL, uses.
    ///
    /// @param expression The condition.
    /// @return The names of the fields, in order.
    /// @throws IllegalArgumentException If the condition can't be read.
    public static List<String> fieldsOf(final String expression) {
        if (expression == null || expression.isBlank()) {
            throw new IllegalArgumentException("A condition has nothing written in it");
        }
        final FieldIndex fieldIndex = new FieldIndex();
        try {
            new ExpressionParser(new ParamFactory(Map.of()))
                    .parse(ExpressionContext.builder().build(), fieldIndex, expression);
        } catch (final ParseException | RuntimeException e) {
            throw new IllegalArgumentException("The condition '" + expression + "' can't be read: "
                                               + e.getMessage(), e);
        }
        return Arrays.asList(fieldIndex.getFields());
    }

    private static void check(final ExpressionCondition condition) {
        final Set<String> used = new TreeSet<>(fieldsOf(condition.getExpression()));
        final Set<String> named = new TreeSet<>(NullSafe.list(condition.getFields()));
        if (!used.equals(named)) {
            throw new IllegalArgumentException("The condition '" + condition.getExpression() + "' uses the fields "
                                               + used + " but names " + named);
        }
    }
}
