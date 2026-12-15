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
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.ExpressionUtil;
import stroom.query.api.datasource.FieldType;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValNull;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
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

    /// The reason that a source counts a row kept without the check, as its fields have so many values that the
    /// choices of them are too many to try.
    public static final String TOO_MANY_VALUES = "Rows kept without Stroom's check of the where, as their fields " +
                                                 "have too many values to check";

    // The most tests of the values of a row whose fields have more than one value.
    private static final int MAX_TESTS = 1_000;

    private final ExpressionOperator checked;
    private final List<String> fields;
    private final FieldIndex fieldIndex;
    private final Predicate<Val[]> predicate;
    private final Function<String, FieldType> fieldTypes;
    private final DateTimeSettings dateTimeSettings;
    private final ExpressionPredicateFactory expressionPredicateFactory;
    // What tests one term or condition item of the checked parts, made when it is first needed.
    private final Map<ExpressionItem, Predicate<Val[]>> itemPredicates = new ConcurrentHashMap<>();
    private final Map<ExpressionItem, List<String>> itemFields = new ConcurrentHashMap<>();

    private WhereCheck(final ExpressionOperator checked,
                       final List<String> fields,
                       final FieldIndex fieldIndex,
                       final Predicate<Val[]> predicate,
                       final Function<String, FieldType> fieldTypes,
                       final DateTimeSettings dateTimeSettings,
                       final ExpressionPredicateFactory expressionPredicateFactory) {
        this.checked = checked;
        this.fields = fields;
        this.fieldIndex = fieldIndex;
        this.predicate = predicate;
        this.fieldTypes = fieldTypes;
        this.dateTimeSettings = dateTimeSettings;
        this.expressionPredicateFactory = expressionPredicateFactory;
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
        return predicate.map(p -> new WhereCheck(
                checked.get(),
                fields,
                fieldIndex,
                p,
                fieldTypes,
                dateTimeSettings,
                expressionPredicateFactory));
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

    /// Tells whether a row that the source found is kept, where a field can have more than one value, as an index
    /// finds a row if any of them matches. A term is true if it is for any value of its field, but `!=` and
    /// `is null`, which are true only if it is for none, as `not` of any part is; a condition item is true if it is
    /// for any choice of one value of each of its fields. A term of a field with no value is null, as a row's is. A
    /// row whose fields each have at most one value is checked as by [#test].
    ///
    /// A row whose values would take more than a thousand tests isn't checked, and is kept, for the source to count
    /// as [#TOO_MANY_VALUES]. An error in a part of a row with more than one value of a field is read as false, and
    /// not reported.
    ///
    /// @param values The values of each field of [#getFields], by its name, each list empty or missing for none.
    /// @return Whether the row is kept, left out, or kept unchecked.
    public Outcome testAny(final Function<String, List<Val>> values) {
        final Map<String, List<Val>> byField = new HashMap<>();
        boolean several = false;
        for (final String field : fields) {
            final List<Val> fieldValues = NullSafe.list(values.apply(field)).stream()
                    .filter(val -> val != null && !val.type().isNull())
                    .toList();
            byField.put(field, fieldValues);
            several |= fieldValues.size() > 1;
        }
        if (!several) {
            final Val[] row = new Val[fieldIndex.size()];
            Arrays.fill(row, ValNull.INSTANCE);
            byField.forEach((field, fieldValues) -> {
                final Integer pos = fieldIndex.getPos(field);
                if (pos != null && !fieldValues.isEmpty()) {
                    row[pos] = fieldValues.getFirst();
                }
            });
            return predicate.test(row)
                    ? Outcome.KEPT
                    : Outcome.LEFT_OUT;
        }
        final int[] tests = new int[1];
        final Boolean holds = holds(checked, byField, tests);
        if (tests[0] > MAX_TESTS) {
            return Outcome.NOT_CHECKED;
        }
        return Boolean.TRUE.equals(holds)
                ? Outcome.KEPT
                : Outcome.LEFT_OUT;
    }

    // Whether a part holds for a row with more than one value of a field: true, false, or null if not known, as for
    // a term of a field with no value, read as and, or and not read null. Stops once the tests are too many.
    private Boolean holds(final ExpressionItem item, final Map<String, List<Val>> values, final int[] tests) {
        if (tests[0] > MAX_TESTS) {
            return null;
        }
        if (item instanceof final ExpressionOperator operator) {
            final List<ExpressionItem> children = operator.getEnabledChildren();
            if (children.isEmpty()) {
                return true;
            }
            final boolean and = operator.op() == null || Op.AND.equals(operator.op());
            boolean unknown = false;
            boolean any = false;
            for (final ExpressionItem child : children) {
                final Boolean holds = holds(child, values, tests);
                if (holds == null) {
                    unknown = true;
                } else if (holds != and) {
                    any = true;
                    break;
                }
            }
            // And is false if a part is, or is null if one is; or is true if a part is; not is not of or.
            final Boolean result;
            if (any) {
                result = !and;
            } else {
                result = unknown
                        ? null
                        : Boolean.valueOf(and);
            }
            if (Op.NOT.equals(operator.op()) && result != null) {
                return !result;
            }
            return result;
        }
        if (item instanceof final ExpressionTerm term) {
            final List<Val> fieldValues = NullSafe.list(values.get(NullSafe.get(term.getField(), String::trim)));
            final Condition condition = term.getCondition();
            if (Condition.IS_NULL.equals(condition)) {
                return fieldValues.isEmpty();
            } else if (Condition.IS_NOT_NULL.equals(condition)) {
                return !fieldValues.isEmpty();
            } else if (fieldValues.isEmpty()) {
                return null;
            } else if (Condition.NOT_EQUALS.equals(condition)) {
                return !anyHolds(term.copy().condition(Condition.EQUALS).build(), values, tests);
            }
            return anyHolds(term, values, tests);
        }
        return anyHolds(item, values, tests);
    }

    // Whether a term or a condition item holds for any choice of one value of each of its fields.
    private boolean anyHolds(final ExpressionItem item, final Map<String, List<Val>> values, final int[] tests) {
        final Predicate<Val[]> itemPredicate = itemPredicates.computeIfAbsent(item, this::itemPredicate);
        final List<String> itemFieldNames = itemFields.computeIfAbsent(item, k ->
                fields(ExpressionOperator.builder().addItem(k).build(), dateTimeSettings));
        final List<List<Val>> choices = new ArrayList<>(itemFieldNames.size());
        for (final String field : itemFieldNames) {
            final List<Val> fieldValues = NullSafe.list(values.get(field));
            choices.add(fieldValues.isEmpty()
                    ? List.of(ValNull.INSTANCE)
                    : fieldValues);
        }
        final int[] chosen = new int[itemFieldNames.size()];
        while (tests[0] <= MAX_TESTS) {
            tests[0]++;
            final Val[] row = new Val[fieldIndex.size()];
            Arrays.fill(row, ValNull.INSTANCE);
            for (int i = 0; i < itemFieldNames.size(); i++) {
                final Integer pos = fieldIndex.getPos(itemFieldNames.get(i));
                if (pos != null) {
                    row[pos] = choices.get(i).get(chosen[i]);
                }
            }
            if (itemPredicate.test(row)) {
                return true;
            }
            // The next choice of values, as a counter whose digits are the values of each field.
            int i = 0;
            while (i < chosen.length && ++chosen[i] == choices.get(i).size()) {
                chosen[i] = 0;
                i++;
            }
            if (i == chosen.length) {
                return false;
            }
        }
        return false;
    }

    // What tests a term or a condition item alone, an error of which is false and not reported, as another value
    // of the row can still make the part hold.
    private Predicate<Val[]> itemPredicate(final ExpressionItem item) {
        return expressionPredicateFactory.createOptional(
                        ExpressionOperator.builder().addItem(item).build(),
                        field -> new RowValueFunctionFactory(fieldIndex.getPos(field), fieldTypes.apply(field)),
                        dateTimeSettings,
                        message -> {
                        })
                .orElse(row -> true);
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
    /// Adds the parts of an item that are joined by `and`, at any depth, as Stroom checks each by itself.
    ///
    /// @param item  The item.
    /// @param parts The parts.
    static void addParts(final ExpressionItem item, final List<ExpressionItem> parts) {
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

    // --------------------------------------------------------------------------------


    /// What becomes of a row that a source found, once it is checked.
    public enum Outcome {
        /// The row passes the check.
        KEPT,
        /// The row fails the check, or the check is null or an error for it.
        LEFT_OUT,
        /// The row isn't checked, as its fields have too many values, and is kept.
        NOT_CHECKED
    }
}
