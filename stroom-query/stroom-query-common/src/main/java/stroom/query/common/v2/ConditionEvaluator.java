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

import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionCondition;
import stroom.query.language.functions.Expression;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.ExpressionParser;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Generator;
import stroom.query.language.functions.ParamFactory;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValBoolean;
import stroom.query.language.functions.ref.StoredValues;
import stroom.query.language.functions.ref.ValueReferenceIndex;

import java.text.ParseException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/// Works out a condition item for a row, from the values of the fields that it uses, for a source that tests each
/// row itself. A row matches only if the condition is true for it, so not if it is false, null or an error, as in
/// `where` of SQL.
///
/// The condition is read once. It is worked out with a new generator for each row, so one evaluator can be used by
/// many threads.
public final class ConditionEvaluator {

    private final ExpressionCondition condition;
    private final Expression expression;
    private final List<String> fields;
    private final ValueReferenceIndex valueReferenceIndex;

    private ConditionEvaluator(final ExpressionCondition condition,
                               final Expression expression,
                               final List<String> fields,
                               final ValueReferenceIndex valueReferenceIndex) {
        this.condition = condition;
        this.expression = expression;
        this.fields = fields;
        this.valueReferenceIndex = valueReferenceIndex;
    }

    /// Reads a condition.
    ///
    /// @param condition        The condition.
    /// @param dateTimeSettings The time zone and the time that `now()` is, which a datetime written with no offset
    ///                         is read in.
    /// @return What works it out.
    /// @throws IllegalArgumentException If it can't be read, or it has an aggregate, such as `count()`, which isn't
    ///                                  worked out for a row.
    public static ConditionEvaluator create(final ExpressionCondition condition,
                                            final DateTimeSettings dateTimeSettings) {
        final FieldIndex fieldIndex = new FieldIndex();
        final Expression expression;
        try {
            expression = new ExpressionParser(new ParamFactory(Map.of())).parse(
                    ExpressionContext.builder()
                            .dateTimeSettings(dateTimeSettings == null
                                    ? DateTimeSettings.builder().build()
                                    : dateTimeSettings)
                            .build(),
                    fieldIndex,
                    condition.getExpression());
        } catch (final ParseException | RuntimeException e) {
            throw new IllegalArgumentException("The condition '" + condition.getExpression() + "' can't be read: "
                                               + e.getMessage(), e);
        }
        if (expression == null) {
            throw new IllegalArgumentException("A condition has nothing written in it");
        } else if (expression.hasAggregate()) {
            throw new IllegalArgumentException("The condition '" + condition.getExpression() + "' is worked out for "
                                               + "each row, so it can't have an aggregate, such as count()");
        }
        // A parameter that the search didn't give a value for, as one that isn't a search, is null.
        expression.setStaticMappedValues(Map.of());
        final ValueReferenceIndex valueReferenceIndex = new ValueReferenceIndex();
        expression.addValueReferences(valueReferenceIndex);
        return new ConditionEvaluator(condition, expression, List.copyOf(Arrays.asList(fieldIndex.getFields())),
                valueReferenceIndex);
    }

    /// Gives the fields that the condition uses, in the order that [#test] is given their values.
    ///
    /// @return The fields.
    public List<String> getFields() {
        return fields;
    }

    /// Works out the condition for a row.
    ///
    /// @param values The value of each field of [#getFields], in that order.
    /// @return True only if the condition is true.
    public boolean test(final Val[] values) {
        final Val result = evaluate(values);
        return result instanceof ValBoolean && Boolean.TRUE.equals(result.toBoolean());
    }

    /// Works out the condition for a row, as true, false, null or an error.
    ///
    /// @param values The value of each field of [#getFields], in that order.
    /// @return What the condition is for the row.
    public Val evaluate(final Val[] values) {
        final Generator generator = expression.createGenerator();
        final StoredValues storedValues = valueReferenceIndex.createStoredValues();
        generator.set(values, storedValues);
        return generator.eval(storedValues, null);
    }

    @Override
    public String toString() {
        return condition.getExpression();
    }
}
