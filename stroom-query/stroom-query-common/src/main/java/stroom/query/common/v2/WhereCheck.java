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
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionUtil;
import stroom.query.api.datasource.FieldType;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/// Stroom's check of the rows that a source found for a `where` that it could only narrow, as an index with an
/// analyser narrows `=` on text to the rows with the same words, so that a `where` finds the same rows whatever
/// the source.
///
/// The `where` is split at its top-level `and`, and each part that has a condition the source narrowed is checked
/// whole, as a narrowed condition under `or` or `not` can only be checked with the rest of that part. The parts
/// that the source worked out exactly aren't checked, so their fields needn't be fetched. A source that narrows a
/// condition under `not` mustn't search by that part, as `not` of more rows is fewer, and leaves it to the check.
public final class WhereCheck {

    private final ExpressionOperator checked;
    private final List<String> fields;
    private final Predicate<Val[]> predicate;

    private WhereCheck(final ExpressionOperator checked,
                       final List<String> fields,
                       final Predicate<Val[]> predicate) {
        this.checked = checked;
        this.fields = fields;
        this.predicate = predicate;
    }

    /// Gives the parts of a `where` that Stroom checks: each part at its top-level `and` with a condition that the
    /// source narrowed.
    ///
    /// @param where    The `where`, or null for none.
    /// @param narrowed Whether the source could only narrow an item, as a term or a condition item.
    /// @return The parts, joined by `and`, or empty if the source narrowed nothing.
    public static Optional<ExpressionOperator> checkedParts(final ExpressionOperator where,
                                                            final Predicate<ExpressionItem> narrowed) {
        if (where == null || !where.enabled()) {
            return Optional.empty();
        }
        final List<ExpressionItem> parts = new ArrayList<>();
        addParts(where, parts);
        final ExpressionOperator.Builder builder = ExpressionOperator.builder().op(Op.AND);
        boolean any = false;
        for (final ExpressionItem part : parts) {
            if (hasNarrowed(part, narrowed)) {
                builder.addItem(part);
                any = true;
            }
        }
        return any
                ? Optional.of(builder.build())
                : Optional.empty();
    }

    /// Makes the check of the rows that a source found.
    ///
    /// @param where                      The `where`, or null for none.
    /// @param narrowed                   Whether the source could only narrow an item.
    /// @param fieldIndex                 The position of each field's value in a row, which must have the fields
    ///                                   of [#getFields].
    /// @param fieldTypes                 The type of each field, by its name, which a term without a literal is
    ///                                   read by.
    /// @param dateTimeSettings           The time zone of the query, and the time that `now()` is.
    /// @param expressionPredicateFactory Makes what tests a row.
    /// @param errors                     Is told of each row that is left out because the `where` was an error
    ///                                   for it.
    /// @return The check, or empty if the source narrowed nothing, when every row it finds is kept.
    public static Optional<WhereCheck> create(final ExpressionOperator where,
                                              final Predicate<ExpressionItem> narrowed,
                                              final FieldIndex fieldIndex,
                                              final Function<String, FieldType> fieldTypes,
                                              final DateTimeSettings dateTimeSettings,
                                              final ExpressionPredicateFactory expressionPredicateFactory,
                                              final ConditionErrors errors) {
        final Optional<ExpressionOperator> checked = checkedParts(where, narrowed);
        if (checked.isEmpty()) {
            return Optional.empty();
        }
        final List<String> fields = fields(checked.get(), dateTimeSettings);
        for (final String field : fields) {
            fieldIndex.create(field);
        }
        final Optional<Predicate<Val[]>> predicate = expressionPredicateFactory.createOptional(
                checked.get(),
                field -> new RowValueFunctionFactory(fieldIndex.getPos(field), fieldTypes.apply(field)),
                dateTimeSettings,
                errors);
        return predicate.map(p -> new WhereCheck(checked.get(), fields, p));
    }

    /// Gives the fields whose values the check needs, which a source must fetch for each row it finds.
    ///
    /// @return The fields.
    public List<String> getFields() {
        return fields;
    }

    /// Gives the parts of the `where` that are checked.
    ///
    /// @return The parts, joined by `and`.
    public ExpressionOperator getChecked() {
        return checked;
    }

    /// Tells whether a row that the source found is kept: only if the checked parts are true for it, so not if they
    /// are false, null or an error.
    ///
    /// @param values The values of the row, by the positions of the field index.
    /// @return True if it is kept.
    public boolean test(final Val[] values) {
        return predicate.test(values);
    }

    /// Gives the fields whose values a check of some parts of a `where` needs: those of each term, and those that the
    /// text of each condition uses, which the fields a condition holds might not all be.
    ///
    /// @param checked          The parts that are checked.
    /// @param dateTimeSettings The time zone of the query, which a condition is read in.
    /// @return The fields.
    public static List<String> fields(final ExpressionOperator checked, final DateTimeSettings dateTimeSettings) {
        final Set<String> fields = new LinkedHashSet<>(ExpressionUtil.fields(checked));
        addConditionFields(checked, dateTimeSettings, fields);
        return List.copyOf(fields);
    }

    private static void addConditionFields(final ExpressionItem item,
                                           final DateTimeSettings dateTimeSettings,
                                           final Set<String> fields) {
        if (!item.enabled()) {
            return;
        }
        if (item instanceof final ExpressionCondition condition) {
            try {
                fields.addAll(ConditionEvaluator.create(condition, dateTimeSettings).getFields());
            } catch (final IllegalArgumentException e) {
                // A condition that can't be read is refused when the check is made.
            }
        } else if (item instanceof final ExpressionOperator operator) {
            for (final ExpressionItem child : operator.getEnabledChildren()) {
                addConditionFields(child, dateTimeSettings, fields);
            }
        }
    }

    // The parts of an item at its top-level and, with an and inside an and taken apart too.
    private static void addParts(final ExpressionItem item, final List<ExpressionItem> parts) {
        if (!item.enabled()) {
            return;
        }
        if (item instanceof final ExpressionOperator operator && Op.AND.equals(operator.op())) {
            for (final ExpressionItem child : operator.getEnabledChildren()) {
                addParts(child, parts);
            }
        } else {
            parts.add(item);
        }
    }

    private static boolean hasNarrowed(final ExpressionItem item, final Predicate<ExpressionItem> narrowed) {
        if (!item.enabled()) {
            return false;
        } else if (narrowed.test(item)) {
            return true;
        } else if (item instanceof final ExpressionOperator operator) {
            for (final ExpressionItem child : operator.getEnabledChildren()) {
                if (hasNarrowed(child, narrowed)) {
                    return true;
                }
            }
        }
        return false;
    }
}
