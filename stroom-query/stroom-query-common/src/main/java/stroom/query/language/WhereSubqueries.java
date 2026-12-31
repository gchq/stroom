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

import stroom.query.api.JoinKey;
import stroom.query.api.JoinType;
import stroom.query.language.functions.SourceText;
import stroom.query.language.grammar.StroomQLParser.AdditiveContext;
import stroom.query.language.grammar.StroomQLParser.AndExpressionContext;
import stroom.query.language.grammar.StroomQLParser.ClauseContext;
import stroom.query.language.grammar.StroomQLParser.CompareConditionContext;
import stroom.query.language.grammar.StroomQLParser.ComparisonContext;
import stroom.query.language.grammar.StroomQLParser.ExpressionContext;
import stroom.query.language.grammar.StroomQLParser.ExpressionSelectItemContext;
import stroom.query.language.grammar.StroomQLParser.FromClauseContext;
import stroom.query.language.grammar.StroomQLParser.InConditionContext;
import stroom.query.language.grammar.StroomQLParser.InOperatorContext;
import stroom.query.language.grammar.StroomQLParser.NotExpressionContext;
import stroom.query.language.grammar.StroomQLParser.QueryContext;
import stroom.query.language.grammar.StroomQLParser.QueryPrimaryContext;
import stroom.query.language.grammar.StroomQLParser.QuerySourceContext;
import stroom.query.language.grammar.StroomQLParser.SelectClauseContext;
import stroom.query.language.grammar.StroomQLParser.WhereClauseContext;

import org.antlr.v4.runtime.ParserRuleContext;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/// Finds and reads the SQL forms of semi and anti joins in a StroomQL where clause, which [SearchRequestFactory]
/// makes into join lines:
///
/// - `exists (from S where k = p.k)` is a semi join on the keys compared.
/// - `not exists (from S where k = p.k)` is an anti join on them.
/// - `X in (from S select k)` is a semi join on `X = k`.
/// - `X not in (from S select k)` is an anti join on `X = k`.
///
/// They may only be used at the top level of where, joined to the rest by `and`. The bracketed query names the first
/// source's fields by its alias, or by its data source's name if it has none. Only `=` may compare them with the
/// bracketed query's fields, and each comparison becomes a key. The bracketed query's other conditions go into its
/// own search.
final class WhereSubqueries {

    private static final String EXISTS = "exists";
    private static final String CLAUSES_MESSAGE = "An exists or in query can only have from, sql, where and "
                                                  + "select. To group or filter the joined source first, "
                                                  + "join a bracketed query instead, e.g. "
                                                  + "semi join (from ... group by ...) as x on ...";

    private WhereSubqueries() {
        // Static methods only.
    }

    /// Takes the `exists` and `in` forms out of the top level of a where clause.
    ///
    /// @param source    The text of the query.
    /// @param where     The conditions of the where clause.
    /// @param bracketed True if the where clause is in a bracketed query, which can't have them yet.
    /// @return The forms, in order, and the other conditions of where.
    static Extracted extractForms(final SourceText source, final ExpressionContext where, final boolean bracketed) {
        final List<AndExpressionContext> ors = where.orExpression().andExpression();
        if (ors.size() > 1) {
            // 'and' comes before 'or', so a form beside an 'or' isn't a condition of all the rows.
            for (final AndExpressionContext and : ors) {
                for (final NotExpressionContext part : and.notExpression()) {
                    if (readForm(part) != null) {
                        throw source.refuse(part, "where exists, where not exists and in (from ...) can't be "
                                                  + "used beside or at the top level of where; put the conditions "
                                                  + "joined by or in brackets");
                    }
                }
            }
            return new Extracted(List.of(), List.of(where));
        }

        final List<Form> forms = new ArrayList<>();
        final List<ParserRuleContext> rest = new ArrayList<>();
        for (final NotExpressionContext part : ors.getFirst().notExpression()) {
            final Form form = readForm(part);
            if (form != null) {
                forms.add(form);
            } else {
                rest.add(part);
            }
        }
        if (!forms.isEmpty() && bracketed) {
            throw source.refuse(forms.getFirst().at(), "where exists, where not exists and in (from ...) can't be "
                                                       + "used inside a bracketed query yet");
        }
        return new Extracted(forms, rest);
    }

    /// Gets the fields each key of a form compares: the field before `in` with the field its query selects, and
    /// each comparison in its query's where clause.
    ///
    /// @param source        The text of the query.
    /// @param form          The form.
    /// @param inner         The parts of its bracketed query.
    /// @param correlation   The comparisons in its bracketed query's where clause.
    /// @param alias         The alias of the join the form becomes.
    /// @param outerName     The alias of the first source, or its data source's name if it has none.
    /// @param outerHasAlias True if the first source has an alias, by which its fields stay named, as in a join
    ///                      line's keys. Otherwise they are named by their own names.
    /// @return The fields of each key, never empty.
    static List<KeyFields> getKeyFields(final SourceText source,
                                        final Form form,
                                        final InnerQuery inner,
                                        final Correlation correlation,
                                        final String alias,
                                        final String outerName,
                                        final boolean outerHasAlias) {
        final List<KeyFields> keys = new ArrayList<>();
        if (form.field() != null) {
            final String field = ConditionReader.fieldName(form.field());
            if (field == null) {
                throw source.refuse(form.field(), "Only a field of the first source can come before in "
                                                  + "(from ...), e.g. where team in (from Teams select team)");
            }
            keys.add(new KeyFields(firstSourceField(field, outerName, outerHasAlias),
                    joinedField(inner.select(), alias)));
        }
        for (final KeyPair pair : correlation.keys()) {
            keys.add(new KeyFields(firstSourceField(pair.outer(), outerName, outerHasAlias),
                    joinedField(pair.inner(), alias)));
        }
        if (keys.isEmpty()) {
            throw source.refuse(form.at(), "An exists query must compare a field of '" + alias + "' with a field "
                                           + "of '" + outerName + "', e.g. where exists (from ... as " + alias
                                           + " where " + alias + ".Field = " + outerName + ".Field)");
        }
        return keys;
    }

    // The name of a field of the bracketed query as the join names it, e.g. 't.team'.
    private static String joinedField(final String field, final String alias) {
        return alias + "." + JoinWhereSplitter.withoutAlias(field, alias);
    }

    // The name of a field of the first source as its rows name it: by its alias, as in a join line's keys, or by
    // its own name if the first source has no alias and it is written with the data source's name.
    private static String firstSourceField(final String field, final String outerName, final boolean outerHasAlias) {
        return outerHasAlias
                ? field
                : JoinWhereSplitter.withoutAlias(field, outerName);
    }

    /// Reads one condition of a where clause as an `exists` or `in` form.
    ///
    /// @param part A condition joined to the rest of where by `and`.
    /// @return The form, or `null` if the condition is not one.
    static Form readForm(final NotExpressionContext part) {
        // not exists (...)
        if (part.NOT() != null) {
            final QueryContext query = readExists(part.notExpression());
            return query != null
                    ? new Form(JoinType.ANTI, null, query, part)
                    : null;
        }
        // exists (...)
        final QueryContext existsQuery = readExists(part);
        if (existsQuery != null) {
            return new Form(JoinType.SEMI, null, existsQuery, part);
        }
        // X in (...) and X not in (...)
        final ComparisonContext comparison = part.comparison();
        if (comparison.condition().size() == 1
            && comparison.condition().getFirst() instanceof final InConditionContext in
            && in.inValues().query() != null) {
            final InOperatorContext operator = in.inOperator();
            if (operator.IN() != null) {
                return new Form(operator.NOT() != null
                        ? JoinType.ANTI
                        : JoinType.SEMI, comparison.additive(), in.inValues().query(), part);
            } else if (operator.BANG_IN() != null) {
                return new Form(JoinType.ANTI, comparison.additive(), in.inValues().query(), part);
            }
        }
        return null;
    }

    // The bracketed query of 'exists (...)', or null if the condition is not one.
    private static QueryContext readExists(final NotExpressionContext part) {
        if (part.NOT() != null || !part.comparison().condition().isEmpty()) {
            return null;
        }
        return ConditionReader.single(part.comparison().additive()) instanceof final QueryPrimaryContext query
               && EXISTS.equals(query.functionName().getText().toLowerCase(Locale.ROOT))
                ? query.query()
                : null;
    }

    /// Reads the bracketed query of a form into its parts, refusing clauses it can't have.
    ///
    /// @param source The text of the query.
    /// @param form   The form.
    /// @return The parts of its bracketed query.
    static InnerQuery readInnerQuery(final SourceText source, final Form form) {
        FromClauseContext from = null;
        ExpressionContext where = null;
        SelectClauseContext select = null;
        for (final ClauseContext clause : form.query().clause()) {
            switch (clause) {
                case final FromClauseContext fromClause -> {
                    once(source, from, clause, "from");
                    if (fromClause.source() instanceof QuerySourceContext) {
                        throw source.refuse(fromClause.source(), CLAUSES_MESSAGE);
                    }
                    from = fromClause;
                }
                case final WhereClauseContext whereClause -> {
                    once(source, where, clause, "where");
                    where = whereClause.expression();
                }
                case final SelectClauseContext selectClause -> {
                    once(source, select, clause, "select");
                    select = selectClause;
                }
                default -> throw source.refuse(clause, CLAUSES_MESSAGE);
            }
        }
        if (from == null) {
            throw source.refuse(form.query(), "A bracketed query must start with from");
        }
        String selected = null;
        if (form.field() != null) {
            if (select != null
                && select.selectItem().size() == 1
                && select.selectItem().getFirst() instanceof final ExpressionSelectItemContext item
                && item.AS() == null) {
                final AdditiveContext additive = ConditionReader.additive(item.expression());
                selected = additive == null
                        ? null
                        : ConditionReader.fieldName(additive);
            }
            if (selected == null) {
                throw source.refuse(select != null
                        ? select
                        : form.query(), "An in query must select exactly one field, e.g. where team in "
                                        + "(from Teams select team)");
            }
        }
        return new InnerQuery(from, where, selected);
    }

    private static void once(final SourceText source,
                             final Object seen,
                             final ClauseContext clause,
                             final String name) {
        if (seen != null) {
            throw source.refuse(clause, "An exists or in query can only have one " + name + " clause");
        }
    }

    /// Splits the conditions of a bracketed query's where clause into the comparisons with the first source's
    /// fields, which become keys, and the rest, which go into its own search.
    ///
    /// @param source    The text of the query.
    /// @param where     The conditions of the bracketed query's where clause, or null if it has none.
    /// @param outerName The alias of the first source, or its data source's name if it has none.
    /// @param innerName The alias of the bracketed query, or its data source's name if it has none.
    /// @return The comparisons and the other conditions.
    static Correlation splitCorrelation(final SourceText source,
                                        final ExpressionContext where,
                                        final String outerName,
                                        final String innerName) {
        if (where == null) {
            return new Correlation(List.of(), List.of());
        }
        final String example = "e.g. where " + innerName + ".Field = " + outerName + ".Field";
        final String message = "A field of '" + outerName + "' can only be compared with = to a field of '"
                               + innerName + "', joined to the rest of where by and, " + example;
        // 'and' comes before 'or', so taking the comparisons joined by and out of where beside an 'or' would change
        // what the rest means.
        final boolean anyKeyBesideOr = where.orExpression().andExpression().size() > 1
                                       && where.orExpression().andExpression().stream()
                                               .filter(and -> and.notExpression().size() > 1)
                                               .flatMap(and -> and.notExpression().stream())
                                               .anyMatch(part -> keyPair(part, outerName) != null);
        if (anyKeyBesideOr) {
            throw source.refuse(where, "An exists or in query that compares fields of '" + outerName + "' can't "
                                       + "have or at the top level of its where; put the conditions joined by or "
                                       + "in brackets");
        }
        final List<KeyPair> keys = new ArrayList<>();
        final List<ParserRuleContext> rest = new ArrayList<>();
        for (final ParserRuleContext part : ConditionReader.andParts(where)) {
            if (!JoinLineParser.namesAliasField(part, outerName)) {
                rest.add(part);
                continue;
            }
            final KeyPair key = keyPair(part, outerName);
            if (key == null) {
                throw source.refuse(part, message);
            }
            keys.add(key);
        }
        return new Correlation(keys, rest);
    }

    // The comparison with = of a field of the first source and a field of the bracketed query, or null if a
    // condition is not one.
    private static KeyPair keyPair(final ParserRuleContext part, final String outerName) {
        if (!(part instanceof final NotExpressionContext not)
            || not.NOT() != null
            || not.comparison().condition().size() != 1
            || !(not.comparison().condition().getFirst() instanceof final CompareConditionContext compare)
            || !ConditionReader.isEquals(compare)) {
            return null;
        }
        final String left = ConditionReader.fieldName(not.comparison().additive());
        final String right = ConditionReader.fieldName(compare.additive());
        if (left == null || right == null) {
            return null;
        }
        final boolean leftIsOuter = left.startsWith(outerName + ".");
        final boolean rightIsOuter = right.startsWith(outerName + ".");
        if (leftIsOuter == rightIsOuter) {
            return null;
        }
        return leftIsOuter
                ? new KeyPair(left, right)
                : new KeyPair(right, left);
    }


    // --------------------------------------------------------------------------------


    /// An `exists` or `in` form in a where clause.
    ///
    /// @param type  A semi join for `exists` and `in`, an anti join for `not exists` and `not in`.
    /// @param field The first source's field before `in`, or `null` for `exists`.
    /// @param query The bracketed query.
    /// @param at    Where the form is, to point errors at.
    record Form(JoinType type, AdditiveContext field, QueryContext query, ParserRuleContext at) {

    }

    /// The parts of the bracketed query of a form.
    ///
    /// @param from   The from clause, with the data source, any alias and any sql.
    /// @param where  The conditions of the where clause, or `null` if there is none.
    /// @param select The field selected, or `null` if there is no select.
    record InnerQuery(FromClauseContext from, ExpressionContext where, String select) {

    }

    /// One comparison of a first-source field with a field of the bracketed query.
    ///
    /// @param outer The first source's field.
    /// @param inner The bracketed query's field.
    record KeyPair(String outer, String inner) {

    }

    /// The fields a key of a form's join compares.
    ///
    /// @param first  The field of the first source, as named in its rows.
    /// @param joined The field of the joined source, named with the join's alias.
    record KeyFields(String first, String joined) {

        /// Gets the key as a join line's key is written.
        ///
        /// @return The key.
        JoinKey toJoinKey() {
            return new JoinKey("${" + first + "}", "${" + joined + "}");
        }
    }

    /// The forms taken out of a where clause.
    ///
    /// @param forms The forms, in order.
    /// @param rest  The other conditions of where, joined by `and`.
    record Extracted(List<Form> forms, List<ParserRuleContext> rest) {

    }

    /// The where clause of a bracketed query, split.
    ///
    /// @param keys The comparisons with the first source's fields.
    /// @param rest The other conditions, joined by `and`, for its own search.
    record Correlation(List<KeyPair> keys, List<ParserRuleContext> rest) {

    }
}
