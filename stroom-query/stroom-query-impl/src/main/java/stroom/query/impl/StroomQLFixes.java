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
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.TimeRange;
import stroom.query.api.datasource.FieldType;
import stroom.query.common.v2.DateExpressionParser;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// The fixes that the checker of StroomQL makes to what is saved, each only where what is saved means the same
/// after it. Each gives what it is given, the same object, if it has nothing to fix, and tells the fixes it makes
/// to a [FixListener], in words for the author.
final class StroomQLFixes {

    // The conditions of a term of a date field whose value is read as dates, as in
    // ExpressionPredicateFactory.createDateTermPredicate; the others, as contains and matches regex, read it as text.
    static final Set<Condition> DATE_CONDITIONS = EnumSet.of(
            Condition.EQUALS,
            Condition.NOT_EQUALS,
            Condition.GREATER_THAN,
            Condition.GREATER_THAN_OR_EQUAL_TO,
            Condition.LESS_THAN,
            Condition.LESS_THAN_OR_EQUAL_TO,
            Condition.BETWEEN,
            Condition.IN);

    private StroomQLFixes() {
    }

    /// Takes the quotes off each date term of a tree that reads without them, as a date term in quotes is refused.
    /// Only the terms that the checker reads are fixed: those that are enabled, under operators that are enabled,
    /// of a date field, with a condition that reads its value as dates, and with no parameter.
    ///
    /// @param tree     The tree.
    /// @param types    The types of the fields that its terms are of.
    /// @param listener Takes each fix.
    /// @return The tree, fixed, or `tree` itself if nothing was.
    static ExpressionOperator unquoteDateTerms(final ExpressionOperator tree,
                                               final Map<String, FieldType> types,
                                               final FixListener listener) {
        return (ExpressionOperator) unquoteDateTerms((ExpressionItem) tree, types, listener);
    }

    private static ExpressionItem unquoteDateTerms(final ExpressionItem item,
                                                   final Map<String, FieldType> types,
                                                   final FixListener listener) {
        if (item == null || !item.enabled()) {
            return item;
        }
        if (item instanceof final ExpressionOperator operator) {
            final List<ExpressionItem> children = NullSafe.list(operator.getChildren());
            final List<ExpressionItem> fixed = new ArrayList<>(children.size());
            boolean changed = false;
            for (final ExpressionItem child : children) {
                final ExpressionItem fixedChild = unquoteDateTerms(child, types, listener);
                fixed.add(fixedChild);
                changed |= fixedChild != child;
            }
            return changed
                    ? operator.copy().children(fixed).build()
                    : operator;
        }
        if (item instanceof final ExpressionTerm term
            && !term.hasLiteral()
            && FieldType.DATE.equals(types.get(term.getField()))) {
            return unquoteDateTerm(term, listener);
        }
        return item;
    }

    private static ExpressionTerm unquoteDateTerm(final ExpressionTerm term, final FixListener listener) {
        final Condition condition = term.getCondition();
        final String value = term.getValue();
        if (!DATE_CONDITIONS.contains(condition) || NullSafe.isBlankString(value) || hasParam(value)) {
            return term;
        }
        final boolean many = Condition.BETWEEN.equals(condition) || Condition.IN.equals(condition);
        final String[] values = many
                ? DateExpressionParser.splitValues(value)
                : new String[]{value.trim()};
        boolean changed = false;
        for (int i = 0; i < values.length; i++) {
            final String unquoted = unquotedDate(values[i], true);
            if (unquoted != null) {
                values[i] = unquoted;
                changed = true;
            }
        }
        if (!changed) {
            return term;
        }
        final String fixed = String.join(", ", values);
        listener.fixed(describe(term, value), describe(term, fixed));
        return term.copy().value(fixed).build();
    }

    /// Takes the quotes off each end of a time range that reads without them, as an end in quotes is refused.
    ///
    /// @param timeRange The time range.
    /// @param listener  Takes each fix.
    /// @return The time range, fixed, or `timeRange` itself if nothing was.
    static TimeRange unquoteTimeRange(final TimeRange timeRange, final FixListener listener) {
        final String from = unquotedEnd(timeRange.getFrom(), "from", listener);
        final String to = unquotedEnd(timeRange.getTo(), "to", listener);
        if (from == null && to == null) {
            return timeRange;
        }
        return new TimeRange(timeRange.getName(), timeRange.getCondition(),
                from != null
                        ? from
                        : timeRange.getFrom(),
                to != null
                        ? to
                        : timeRange.getTo());
    }

    // The end of a time range without its quotes, or null if it isn't to be fixed.
    private static String unquotedEnd(final String end, final String which, final FixListener listener) {
        if (NullSafe.isBlankString(end) || hasParam(end)) {
            return null;
        }
        final String unquoted = unquotedDate(end, false);
        if (unquoted != null) {
            listener.fixed(which + " " + end.trim(), which + " " + unquoted);
        }
        return unquoted;
    }

    // A date term without its quotes, if it doesn't read but does without them, or else null.
    private static String unquotedDate(final String value, final boolean wholeMillis) {
        final String trimmed = value.trim();
        if (StroomQLChecker.readsAsDate(trimmed, wholeMillis)) {
            return null;
        }
        final String unquoted = unquote(trimmed);
        return !NullSafe.isBlankString(unquoted) && StroomQLChecker.readsAsDate(unquoted, wholeMillis)
                ? unquoted
                : null;
    }

    /// The text inside the quotes, if it is all in one pair of single or double quotes, or else null.
    ///
    /// @param text The text.
    /// @return The text inside the quotes, or null.
    static String unquote(final String text) {
        if (text.length() >= 2) {
            final char first = text.charAt(0);
            if ((first == '\'' || first == '"')
                && text.charAt(text.length() - 1) == first
                && text.indexOf(first, 1) == text.length() - 1) {
                return text.substring(1, text.length() - 1);
            }
        }
        return null;
    }

    /// Whether a value has a parameter, as `${from}`, whose value is only known when it is used.
    ///
    /// @param value The value.
    /// @return Whether it has one.
    static boolean hasParam(final String value) {
        return value.contains("${");
    }

    // A term in words, as `EventTime = 2024-01-01T00:00:00Z`.
    private static String describe(final ExpressionTerm term, final String value) {
        return term.getField() + " " + term.getCondition().getDisplayValue() + " " + value;
    }

    /// Takes the fixes that are made to one part.
    @FunctionalInterface
    interface FixListener {

        /// @param was What was saved, in words.
        /// @param now What is to be saved, in words.
        void fixed(String was, String now);
    }
}
