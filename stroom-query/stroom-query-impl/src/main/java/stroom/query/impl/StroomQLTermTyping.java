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

import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.TermLiterals;
import stroom.query.api.datasource.AnalyzerType;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.IndexField;
import stroom.query.common.v2.DateExpressionParser;
import stroom.query.common.v2.IndexSearchPlan;
import stroom.query.common.v2.IndexSearchPlan.Kind;
import stroom.query.impl.StroomQLFixes.FixListener;
import stroom.util.shared.NullSafe;

import java.math.BigDecimal;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/// Makes the old terms of a tree typed, where the typed term finds the rows that the old one did. An old term's value
/// is plain text, read by the type of its field when it is used, with the rules of the source that it is used in; a
/// typed term's value is a literal of StroomQL, with the same rules everywhere.
///
/// A term of a number, ID, datetime, duration, boolean or IP address field, of `=`, `<`, `<=`, `>`, `>=`,
/// `between` or `in`, whose value the old reader took and that reads as the field's type, becomes a typed term of
/// that value, where its field isn't an index's or the index searches the typed term exactly, so that a search
/// that runs is never refused for a field that it would then have to fetch.
///
/// The rest are left as they are, keeping their old meaning, and [#notes] says why where it matters:
///
/// - a term of `!=`, or under a `not`, found the rows that had no value of the field in some sources, which a typed
///   one never does;
/// - `=` on an analysed field of an index went through the index's query parser and analyser, which Stroom can't
///   run here, so its meaning as `has` isn't certain;
/// - text compared with `=`, `!=` or `in` had wildcards and ignored case, where typed text is exact, and a typed
///   `=` on text can need the value to be fetched for Stroom to check it, which an index that only narrows by it may
///   not have, so even text that would mean the same is left;
/// - a term of a day field compared any datetime with the day's midnight.
final class StroomQLTermTyping {

    // Field types whose old terms read their value as the type, as a typed term does.
    static final Set<FieldType> TYPED_FIELD_TYPES = EnumSet.of(
            FieldType.ID,
            FieldType.BOOLEAN,
            FieldType.INTEGER,
            FieldType.LONG,
            FieldType.FLOAT,
            FieldType.DOUBLE,
            FieldType.DECIMAL,
            FieldType.DATE,
            FieldType.DURATION,
            FieldType.IPV4_ADDRESS);

    // Conditions that compare the value as the field's type, which a typed term does too, other than where the row
    // has no value.
    static final Set<Condition> TYPED_CONDITIONS = EnumSet.of(
            Condition.EQUALS,
            Condition.GREATER_THAN,
            Condition.GREATER_THAN_OR_EQUAL_TO,
            Condition.LESS_THAN,
            Condition.LESS_THAN_OR_EQUAL_TO,
            Condition.BETWEEN,
            Condition.IN);

    private static final Set<FieldType> TEXT_FIELD_TYPES = EnumSet.of(FieldType.TEXT, FieldType.KEYWORD);

    private StroomQLTermTyping() {
        // Static methods only.
    }

    /// Makes the old terms of a tree typed where they would find the same rows. A term is left if it, or an
    /// operator above it, is disabled, if it is under a `not` or is `!=`, if its value is blank, has a parameter or
    /// a quote, or wasn't taken by the old reader, if it has a document or options of a source's own search, if its
    /// field's type isn't one of [#TYPED_FIELD_TYPES], or if its field is an index's and the index wouldn't search
    /// the typed term exactly.
    ///
    /// @param tree        The tree.
    /// @param types       The types of the fields that its terms are of.
    /// @param indexFields Gives the field of a name of the index that the tree searches, or null if it isn't one.
    /// @param listener    Takes each fix.
    /// @return The tree, fixed, or `tree` itself if nothing was.
    static ExpressionOperator type(final ExpressionOperator tree,
                                   final Map<String, FieldType> types,
                                   final Function<String, IndexField> indexFields,
                                   final FixListener listener) {
        final IndexSearchPlan plan = IndexSearchPlan.create(indexFields, (field, text) -> false);
        return (ExpressionOperator) type(tree, false, types, indexFields, plan, listener);
    }

    private static ExpressionItem type(final ExpressionItem item,
                                       final boolean underNot,
                                       final Map<String, FieldType> types,
                                       final Function<String, IndexField> indexFields,
                                       final IndexSearchPlan plan,
                                       final FixListener listener) {
        if (item == null || !item.enabled()) {
            return item;
        }
        if (item instanceof final ExpressionOperator operator) {
            final boolean not = underNot || Op.NOT.equals(operator.op());
            final List<ExpressionItem> children = NullSafe.list(operator.getChildren());
            final List<ExpressionItem> fixed = new ArrayList<>(children.size());
            boolean changed = false;
            for (final ExpressionItem child : children) {
                final ExpressionItem fixedChild = type(child, not, types, indexFields, plan, listener);
                fixed.add(fixedChild);
                changed |= fixedChild != child;
            }
            return changed
                    ? operator.copy().children(fixed).build()
                    : operator;
        }
        if (underNot || !(item instanceof final ExpressionTerm term) || !isOld(term)) {
            return item;
        }
        final FieldType type = types.get(term.getField());
        final ExpressionTerm typed = TYPED_FIELD_TYPES.contains(type)
                ? typedTerm(term, type)
                : null;
        if (typed == null || !searchedExactly(typed, indexFields, plan)) {
            return term;
        }
        // A typed value can be written as the old one was, so the fix says that it is typed.
        listener.fixed(describe(term.getField(), term.getCondition(), term.getValue()),
                describe(typed.getField(), typed.getCondition(), typed.getLiteral()) + " (typed)");
        return typed;
    }

    // Whether a typed term is searched exactly where it is used: anywhere but an index, and in an index if its plan
    // says so, as a term that the index only narrows, or leaves to Stroom, needs the field's value to be fetched.
    private static boolean searchedExactly(final ExpressionTerm typed,
                                           final Function<String, IndexField> indexFields,
                                           final IndexSearchPlan plan) {
        if (indexFields.apply(typed.getField()) == null) {
            return true;
        }
        try {
            return Kind.EXACT.equals(plan.kind(typed));
        } catch (final RuntimeException e) {
            return false;
        }
    }

    // Whether a term is an old one that typing could fix: one with a value of plain text, with no quotes, which
    // were read as part of the value, no parameter, whose value is only known when it is used, and nothing else
    // that a typed term would read otherwise, as a document or the options of a source's own search.
    private static boolean isOld(final ExpressionTerm term) {
        final String value = term.getValue();
        return !term.hasLiteral()
               && term.getCondition() != null
               && term.getDocRef() == null
               && NullSafe.isEmptyMap(term.getOptions())
               && !NullSafe.isBlankString(value)
               && !StroomQLFixes.hasParam(value)
               && value.indexOf('\'') < 0
               && value.indexOf('"') < 0;
    }

    // The typed term of a number, ID, datetime, duration, boolean or IP address, or null if it can't be, as its
    // condition isn't one that compares as the type, or its value isn't one that the old reader took.
    private static ExpressionTerm typedTerm(final ExpressionTerm term, final FieldType type) {
        final Condition condition = term.getCondition();
        if (!TYPED_CONDITIONS.contains(condition)) {
            return null;
        }
        final List<String> boxes = boxes(term, type);
        if (Condition.BETWEEN.equals(condition) && (boxes.size() != 2 || !ascending(type, boxes))) {
            return null;
        }
        if (!boxes.stream().allMatch(value -> takenByOldReader(type, value))) {
            return null;
        }
        try {
            final String literal = TermLiterals.write(type, condition, boxes);
            return literal == null
                    ? null
                    : term.copy().literal(literal).build();
        } catch (final RuntimeException e) {
            // It doesn't read as the type, so is left, and is listed by the check if it doesn't read at all.
            return null;
        }
    }

    // Whether the old reader of a number took a value, as the sources read one with Java's parsers, so that hex,
    // which TermLiterals takes, or an integer out of range was refused; other types are read as TermLiterals reads
    // them.
    private static boolean takenByOldReader(final FieldType type, final String value) {
        try {
            switch (type) {
                case ID, LONG -> Long.parseLong(value);
                case INTEGER -> Integer.parseInt(value);
                case FLOAT, DOUBLE -> Double.parseDouble(value);
                case DECIMAL -> new BigDecimal(value);
                default -> {
                    // Read as TermLiterals reads it.
                }
            }
            return true;
        } catch (final NumberFormatException e) {
            return false;
        }
    }

    // Whether the ends of a between are in order, as the old readers refused a between whose first end wasn't
    // before its second. Only numbers and datetimes are known to be; other types are left.
    private static boolean ascending(final FieldType type, final List<String> boxes) {
        try {
            if (type.isNumeric() || FieldType.DECIMAL.equals(type)) {
                return new BigDecimal(boxes.get(0)).compareTo(new BigDecimal(boxes.get(1))) < 0;
            } else if (FieldType.DATE.equals(type)) {
                final Optional<ZonedDateTime> from = DateExpressionParser.parse(boxes.get(0));
                final Optional<ZonedDateTime> to = DateExpressionParser.parse(boxes.get(1));
                return from.isPresent() && to.isPresent() && from.get().isBefore(to.get());
            }
            return false;
        } catch (final RuntimeException e) {
            return false;
        }
    }

    // The values of a term, one to a box: those of between and in each in its own, as the old term split them, the
    // values of dates by DateExpressionParser, as those can be expressions.
    private static List<String> boxes(final ExpressionTerm term, final FieldType type) {
        final Condition condition = term.getCondition();
        if (!Condition.BETWEEN.equals(condition) && !Condition.IN.equals(condition)) {
            return List.of(term.getValue().trim());
        }
        final List<String> values = FieldType.DATE.equals(type)
                ? Arrays.stream(DateExpressionParser.splitValues(term.getValue())).map(String::trim).toList()
                : term.getValues();
        return values.stream().filter(value -> !value.isEmpty()).toList();
    }

    /// Says why each old term of a tree that is left as it is would mean something else if it were typed, as it is
    /// once its value is edited.
    ///
    /// @param tree        The tree.
    /// @param types       The types of the fields that its terms are of.
    /// @param indexFields Gives the field of a name of the index that the tree searches, or null if it isn't one.
    /// @return A note for each.
    static List<String> notes(final ExpressionOperator tree,
                              final Map<String, FieldType> types,
                              final Function<String, IndexField> indexFields) {
        final List<String> notes = new ArrayList<>();
        notes(tree, false, types, indexFields, notes);
        return notes;
    }

    private static void notes(final ExpressionItem item,
                              final boolean underNot,
                              final Map<String, FieldType> types,
                              final Function<String, IndexField> indexFields,
                              final List<String> notes) {
        if (item == null || !item.enabled()) {
            return;
        }
        if (item instanceof final ExpressionOperator operator) {
            final boolean not = underNot || Op.NOT.equals(operator.op());
            NullSafe.list(operator.getChildren()).forEach(child -> notes(child, not, types, indexFields, notes));
            return;
        }
        if (!(item instanceof final ExpressionTerm term) || !isOld(term)) {
            return;
        }
        final FieldType type = types.get(term.getField());
        if (type == null) {
            return;
        }
        final String left = "'" + describe(term.getField(), term.getCondition(), term.getValue())
                            + "' is left as it was saved. Once its value is edited it is typed";
        final boolean notEquals = Condition.NOT_EQUALS.equals(term.getCondition());
        final boolean text = TEXT_FIELD_TYPES.contains(type) || FieldType.ANY.equals(type);
        if (FieldType.DAY.equals(type)) {
            notes.add(left + " as a day, where it compared a datetime with the midnight of the day of each row");
        } else if (Condition.EQUALS.equals(term.getCondition()) && analysed(indexFields.apply(term.getField()))) {
            notes.add(left + " as exact text, where = found the words of an analysed field, by the index's own "
                      + "search. To find the words, use has");
        } else {
            final List<String> parts = new ArrayList<>();
            if ((underNot || notEquals) && (text || readsAsType(term, type))) {
                parts.add("It then finds no row that has no value of " + term.getField() + ", as "
                          + (notEquals
                                  ? "it is !="
                                  : "it is under a not")
                          + ", where some sources found those rows before. To find them too, add is null");
            }
            final String caseNote = text
                    ? TermLiterals.noteForOldTerm(type, term.getCondition(), List.of(term.getValue()))
                    : null;
            if (caseNote != null) {
                parts.add(caseNote);
            }
            if (!parts.isEmpty()) {
                notes.add(left + ". " + String.join(". ", parts));
            }
        }
    }

    // Whether an old term of a number, ID, datetime, duration, boolean or IP address field could be typed but for
    // where it is: its value reads as the type, a != being read as = is, as its value is the same. One whose value
    // doesn't read is reported by the check, or fails when it is used, as it always did.
    private static boolean readsAsType(final ExpressionTerm term, final FieldType type) {
        if (!TYPED_FIELD_TYPES.contains(type)) {
            return false;
        }
        final ExpressionTerm read = Condition.NOT_EQUALS.equals(term.getCondition())
                ? term.copy().condition(Condition.EQUALS).build()
                : term;
        return typedTerm(read, type) != null;
    }

    // Whether a field of an index is analysed, as IndexSearchPlan tells one: text or a keyword whose analyser isn't
    // the keyword analyser.
    private static boolean analysed(final IndexField field) {
        return field != null
               && TEXT_FIELD_TYPES.contains(field.getFldType())
               && field.getAnalyzerType() != null
               && !AnalyzerType.KEYWORD.equals(field.getAnalyzerType());
    }

    // A term in words, as `Count > 10`.
    private static String describe(final String field, final Condition condition, final String value) {
        return field + " " + condition.getDisplayValue() + " " + value;
    }
}
