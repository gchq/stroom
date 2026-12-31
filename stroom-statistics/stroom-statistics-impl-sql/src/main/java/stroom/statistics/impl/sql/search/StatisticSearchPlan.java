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

package stroom.statistics.impl.sql.search;

import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.StroomQLLiterals;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.query.common.v2.IndexSearchPlan;
import stroom.query.common.v2.IndexSearchPlan.Kind;
import stroom.statistics.impl.sql.shared.StatisticStoreDoc;

import java.util.Collections;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/// What SQL Statistics does with each part of a `where`. The time of a row is searched exactly by the typed terms of
/// the time that every row must pass, which bound the search. A tag is found in the name of a row's key by a regular
/// expression, under a collation that ignores case, so a typed `=` or `in` of a tag is narrowed and Stroom checks it,
/// and a typed `!=` is left to Stroom's check alone. Stroom checks the rest: a condition item, a typed term of the
/// time that doesn't bound the search, and a typed term of a count, value or precision, which the key doesn't hold.
/// An untyped term is read as it always was.
final class StatisticSearchPlan {

    private static final Set<Condition> BOUNDS = EnumSet.of(Condition.BETWEEN,
            Condition.EQUALS,
            Condition.GREATER_THAN,
            Condition.GREATER_THAN_OR_EQUAL_TO,
            Condition.LESS_THAN,
            Condition.LESS_THAN_OR_EQUAL_TO);
    // A datetime written with part of a millisecond, which a time in milliseconds can't be searched by.
    private static final Pattern PART_OF_A_MILLISECOND = Pattern.compile("\\.\\d{4,}");

    private StatisticSearchPlan() {
    }

    /// Makes the plan of a search of a statistic.
    ///
    /// @param fields The fields of the statistic.
    /// @param where  The `where`, or null for none.
    /// @return The plan.
    static IndexSearchPlan create(final List<QueryField> fields, final ExpressionOperator where) {
        final Set<String> tags = fields.stream()
                .filter(field -> field.getFldType() == FieldType.TEXT)
                .map(QueryField::getFldName)
                .collect(Collectors.toSet());
        final Set<String> values = fields.stream()
                .map(QueryField::getFldName)
                .filter(name -> !tags.contains(name) && !StatisticStoreDoc.FIELD_NAME_DATE_TIME.equals(name))
                .collect(Collectors.toSet());
        final Set<ExpressionTerm> bounds = Collections.newSetFromMap(new IdentityHashMap<>());
        if (where != null && where.enabled() && Op.AND.equals(where.op())) {
            addBounds(where, bounds);
        }
        return IndexSearchPlan.exactTerms(fields, term -> kind(term, tags, values, bounds));
    }

    // The terms of the time that every row must pass, which are each a child of an `and` from the top.
    private static void addBounds(final ExpressionOperator and, final Set<ExpressionTerm> bounds) {
        for (final ExpressionItem child : and.getEnabledChildren()) {
            if (child instanceof final ExpressionTerm term &&
                StatisticStoreDoc.FIELD_NAME_DATE_TIME.equals(term.getField())) {
                bounds.add(term);
            } else if (child instanceof final ExpressionOperator operator && Op.AND.equals(operator.op())) {
                addBounds(operator, bounds);
            }
        }
    }

    private static Kind kind(final ExpressionTerm term,
                             final Set<String> tags,
                             final Set<String> values,
                             final Set<ExpressionTerm> bounds) {
        // The name as the criteria are built with it.
        final String field = term.getField();
        if (StatisticStoreDoc.FIELD_NAME_DATE_TIME.equals(field)) {
            return timeKind(term, bounds);
        } else if (tags.contains(field)) {
            return tagKind(term);
        } else if (values.contains(field) && term.getLiteral() != null) {
            // An untyped one is read as it was.
            return Kind.CHECKED;
        }
        return null;
    }

    private static Kind timeKind(final ExpressionTerm term, final Set<ExpressionTerm> bounds) {
        if (term.getLiteral() == null) {
            // An untyped term is read as it always was: the top level's own terms and those under its `and`s bound
            // the search, whatever the top level's operator, others are ignored, and a condition that can't bound
            // it is refused.
            return Kind.EXACT;
        }
        if (!BOUNDS.contains(term.getCondition())) {
            return Kind.CHECKED;
        }
        final List<String> literals = StroomQLLiterals.values(term.getLiteral());
        if (!bounds.contains(term) ||
            literals.stream().anyMatch(StroomQLLiterals::isText) ||
            literals.stream().anyMatch(literal -> PART_OF_A_MILLISECOND.matcher(literal).find())) {
            return Kind.CHECKED;
        }
        return Kind.EXACT;
    }

    private static Kind tagKind(final ExpressionTerm term) {
        if (term.getLiteral() == null || IndexSearchPlan.isNullTerm(term)) {
            // An untyped term is searched as it was, and `is null` is left to the plan.
            return null;
        }
        if (!StroomQLLiterals.values(term.getLiteral()).stream().allMatch(StroomQLLiterals::isText)) {
            return Kind.CHECKED;
        }
        return switch (term.getCondition()) {
            case EQUALS, IN -> Kind.NARROWED;
            default -> Kind.CHECKED;
        };
    }
}
