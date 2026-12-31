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

import stroom.docref.DocRef;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionUtil;
import stroom.query.api.JoinType;
import stroom.query.api.Param;
import stroom.query.api.Query;
import stroom.query.api.QueryJoin;
import stroom.query.api.TableSettings;
import stroom.query.api.TimeRange;
import stroom.query.api.token.AbstractToken;
import stroom.query.api.token.TokenException;
import stroom.query.language.JoinWhereSplitter.JoinedSource;
import stroom.query.language.JoinWhereSplitter.Split;
import stroom.query.language.functions.ExpressionParser;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.SourceText;
import stroom.query.language.grammar.StroomQLLexer;
import stroom.query.language.grammar.StroomQLParser.AdditiveContext;
import stroom.query.language.grammar.StroomQLParser.ExpressionContext;
import stroom.query.language.grammar.StroomQLParser.FromClauseContext;
import stroom.query.language.grammar.StroomQLParser.JoinClauseContext;
import stroom.query.language.grammar.StroomQLParser.QueryContext;
import stroom.query.language.grammar.StroomQLParser.QuerySourceContext;
import stroom.query.language.grammar.StroomQLParser.SourceContext;
import stroom.query.language.grammar.StroomQLParser.SqlContext;
import stroom.util.shared.NullSafe;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.TerminalNode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// The from clause and join lines of a StroomQL query while [SearchRequestFactory] reads it, with
/// the `exists` and `in` forms of where that become joins, and the placing of where and filter once
/// the joins are known.
final class JoinClauses {

    private static final String BRACKETED_SQL_MESSAGE = "Put the sql clause of a bracketed query inside its "
                                                        + "brackets, straight after its from";

    private final Parser parser;
    private final FieldIndex fieldIndex;
    // True if the query is a bracketed query inside another query.
    private final boolean bracketed;
    // The from and sql clauses, if there are any, for pointing errors at.
    private AbstractToken fromToken;
    private AbstractToken sqlToken;
    // The hidden columns that hold the fields named by the where conditions that run on joined
    // rows, by column name. The conditions name these columns, as a filter names columns, so they
    // always see the field itself, whatever columns of the same name the query has.
    private final Map<String, String> postJoinColumns = new LinkedHashMap<>();
    // The number of fields named in the from and join lines; any later ones are named elsewhere.
    private int fieldCountInKeys;
    // The where conditions that are tested on the joined rows, once they are placed.
    private ExpressionOperator postJoinConditions;
    // The alias of the first source, and the bracketed query in from, if there is one.
    private String firstAlias;
    private ParsedQuery fromQuery;
    // The join lines read so far.
    private final List<PendingJoin> joins = new ArrayList<>();

    /// @param parser     The parser of the query, for the parts of it the joins need.
    /// @param fieldIndex The field index of the query, to which the fields of join keys are added.
    /// @param bracketed  True if the query is a bracketed query inside another query.
    JoinClauses(final Parser parser, final FieldIndex fieldIndex, final boolean bracketed) {
        this.parser = parser;
        this.fieldIndex = fieldIndex;
        this.bracketed = bracketed;
    }

    /// Gets the from clause, for pointing errors at.
    ///
    /// @return The from clause, or `null` if none has been parsed.
    AbstractToken getFromToken() {
        return fromToken;
    }

    /// Gets the sql clause of the first source, for pointing errors at.
    ///
    /// @return The sql clause, or `null` if it has none.
    AbstractToken getSqlToken() {
        return sqlToken;
    }

    /// Finds whether the first source is a bracketed query, whose rows are not events.
    ///
    /// @return True if from names a bracketed query.
    boolean hasBracketedFrom() {
        return fromQuery != null;
    }

    /// Finds whether any join line parsed so far has a time window, as in `within 10m after`.
    ///
    /// @return True if a join has a time window.
    boolean hasWindowedJoin() {
        return joins.stream().anyMatch(join -> join.window != null);
    }

    /// Gets the hidden columns that the where conditions on joined rows test, once where is placed.
    ///
    /// @return The fields they hold by column name.
    Map<String, String> getPostJoinColumns() {
        return postJoinColumns;
    }

    // The SQL is a single quoted string. A triple-quoted one is taken as written, so it can hold double quotes and
    // backslashes without escaping.
    private void processSql(final SqlContext sql, final Query.Builder queryBuilder) {
        final SourceText source = parser.source();
        // What follows the word sql.
        final List<Token> values = new ArrayList<>();
        for (int i = 1; i < sql.getChildCount(); i++) {
            values.add(((TerminalNode) sql.getChild(i)).getSymbol());
        }
        if (values.isEmpty()) {
            throw source.refuse(sql, "Expected the SQL to run after sql, as a quoted string, "
                                     + "e.g. sql \"\"\"select * from my_table\"\"\"");
        }
        final Token value = values.getFirst();
        if (value.getType() != StroomQLLexer.TEXT
            && value.getType() != StroomQLLexer.TRIPLE_TEXT
            && value.getType() != StroomQLLexer.BAD_TEXT) {
            throw source.refuse(value, "The SQL must be a quoted string, e.g. "
                                       + "sql \"\"\"select * from my_table\"\"\"");
        }
        if (values.size() > 1) {
            throw source.refuse(values.get(1), "Unexpected token after the SQL");
        }
        queryBuilder.nativeQuery(ExpressionParser.quotedText(source, value));
    }

    /// Reads the from clause: a data source or a bracketed query, then an optional alias and sql.
    ///
    /// @param ctx          The from clause.
    /// @param queryBuilder The query, which takes the data source.
    void processFrom(final FromClauseContext ctx, final Query.Builder queryBuilder) {
        final SourceText source = parser.source();
        fromToken = source.token(ctx);
        if (ctx.source() instanceof final QuerySourceContext bracketedQuery) {
            fromQuery = parser.parseBracketedQuery(bracketedQuery.query(), bracketedQuery);
        } else {
            queryBuilder.dataSource(parser.resolveDataSource(ctx.source()));
        }
        firstAlias = JoinLineParser.parseAlias(source, ctx.alias());
        if (ctx.sql() != null) {
            if (fromQuery != null) {
                throw source.refuse(ctx.sql(), BRACKETED_SQL_MESSAGE);
            }
            sqlToken = source.token(ctx.sql());
            processSql(ctx.sql(), queryBuilder);
        }
    }

    /// Reads a join line: its kind and `join`, then a data source or a bracketed query, then an optional alias and
    /// sql, then on and its keys, with an optional time window.
    ///
    /// @param ctx The join line.
    void processJoin(final JoinClauseContext ctx) {
        final SourceText source = parser.source();
        final JoinType type = JoinLineParser.getJoinType(source, ctx);
        final AbstractToken token = source.token(ctx);
        final PendingJoin join;
        if (ctx.source() instanceof final QuerySourceContext bracketedQuery) {
            final ParsedQuery parsedQuery = parser.parseBracketedQuery(bracketedQuery.query(), bracketedQuery);
            join = new PendingJoin(token, type, parsedQuery.query().copy(), parsedQuery);
        } else {
            join = new PendingJoin(token, type, createJoinedQuery(parser.resolveDataSource(ctx.source())), null);
        }

        final String givenAlias = JoinLineParser.parseAlias(source, ctx.alias());
        if (givenAlias == null && join.bracketedQuery != null) {
            throw source.refuse(ctx, "A bracketed query in a join line needs an alias for its fields, e.g. "
                                     + "( ... ) as x");
        }
        final String alias = givenAlias != null
                ? givenAlias
                : join.queryBuilder.build().getDataSource().getName();
        checkAliasUnused(alias, firstAlias, token, "Give this join line its own, e.g. as x");
        join.alias = alias;

        if (ctx.sql() != null) {
            if (join.bracketedQuery != null) {
                throw source.refuse(ctx.sql(), BRACKETED_SQL_MESSAGE);
            }
            join.sqlToken = source.token(ctx.sql());
            processSql(ctx.sql(), join.queryBuilder);
        }

        if (ctx.ON() == null) {
            throw new TokenException(token, JoinLineParser.getMissingKeysMessage(alias));
        } else if (ctx.expression() == null) {
            throw source.refuse(ctx.ON().getSymbol(), "Expected the keys to join on after on, e.g. on UserId = "
                                                      + JoinLineParser.getFieldReference(alias, "UserId"));
        }
        join.keys = JoinLineParser.parseKeys(
                source,
                ctx.expression(),
                alias,
                JoinLineParser.getFieldlessAliases(joins),
                parser::parseKeyExpression);
        if (ctx.joinWindow() != null) {
            join.window = JoinLineParser.parseWindow(source, ctx.joinWindow());
        }
        if (join.bracketedQuery == null) {
            parser.checkNativeQuery(join.queryBuilder.build(), join.sqlToken, join.token);
        }
        joins.add(join);
        // Every field named after this, by eval, select and the rest, is named outside the keys.
        fieldCountInKeys = fieldIndex.size();
    }

    // The search of a joined data source, which shares the params and time range of the query.
    private Query.Builder createJoinedQuery(final DocRef dataSource) {
        return Query.builder()
                .dataSource(dataSource)
                .params(parser.getParams())
                .timeRange(parser.getTimeRange());
    }

    // Refuses an alias that the first source or another join already uses. The first source is known by its alias,
    // or for the exists and in forms by its data source's name if it has none.
    private void checkAliasUnused(final String alias,
                                  final String firstSourceName,
                                  final AbstractToken errorToken,
                                  final String advice) {
        if (alias.equals(firstSourceName) || joins.stream().anyMatch(other -> other.alias.equals(alias))) {
            throw new TokenException(errorToken, "The alias '" + alias + "' is already used in this query. "
                                                 + advice);
        }
    }

    /// Makes the `exists` and `in` forms at the top level of where into semi and anti joins, as if they were join
    /// lines. See [WhereSubqueries].
    ///
    /// @param where        The conditions of the where clause.
    /// @param queryBuilder The query, whose data source names the first source's fields if it has no alias.
    /// @return The other conditions of where, joined by `and`.
    List<ParserRuleContext> addWhereSubqueryJoins(final ExpressionContext where, final Query.Builder queryBuilder) {
        final SourceText source = parser.source();
        final WhereSubqueries.Extracted extracted = WhereSubqueries.extractForms(source, where, bracketed);
        if (!extracted.forms().isEmpty()) {
            final String outerName = firstAlias != null
                    ? firstAlias
                    : NullSafe.get(queryBuilder.build().getDataSource(), DocRef::getName);
            if (outerName == null) {
                throw source.refuse(extracted.forms().getFirst().at(), "Give the bracketed query in from an alias "
                                                                       + "to name its fields in where exists or in "
                                                                       + "(from ...), e.g. as x");
            }
            extracted.forms().forEach(form -> addSubqueryJoin(form, outerName));
        }
        return extracted.rest();
    }

    // Adds the semi or anti join an exists or in form stands for.
    private void addSubqueryJoin(final WhereSubqueries.Form form, final String outerName) {
        final SourceText source = parser.source();
        final WhereSubqueries.InnerQuery inner = WhereSubqueries.readInnerQuery(source, form);
        final DocRef dataSource = parser.resolveDataSource(inner.from().source());
        final Query.Builder joinQueryBuilder = createJoinedQuery(dataSource);
        final AbstractToken token = source.token(form.at());
        final PendingJoin join = new PendingJoin(token, form.type(), joinQueryBuilder, null);
        if (inner.from().sql() != null) {
            join.sqlToken = source.token(inner.from().sql());
            processSql(inner.from().sql(), joinQueryBuilder);
        }
        final String givenAlias = JoinLineParser.parseAlias(source, inner.from().alias());
        final String alias = givenAlias != null
                ? givenAlias
                : dataSource.getName();
        checkAliasUnused(alias, outerName, token, "Give the bracketed query its own, e.g. (from X as x ...)");
        join.alias = alias;

        final WhereSubqueries.Correlation correlation =
                WhereSubqueries.splitCorrelation(source, inner.where(), outerName, alias);
        final List<WhereSubqueries.KeyFields> keyFields = WhereSubqueries.getKeyFields(
                source, form, inner, correlation, alias, outerName, firstAlias != null);
        keyFields.forEach(fields -> {
            fieldIndex.create(fields.first());
            fieldIndex.create(fields.joined());
        });
        join.keys = keyFields.stream().map(WhereSubqueries.KeyFields::toJoinKey).toList();

        // The bracketed query's other conditions go into its own search, as a joined source's conditions moved out
        // of where do.
        if (!correlation.rest().isEmpty()) {
            final ExpressionOperator own = parser.readConditions(correlation.rest());
            joinQueryBuilder.expression(JoinWhereSplitter.withoutAlias(own, alias));
        }
        parser.checkNativeQuery(joinQueryBuilder.build(), join.sqlToken, join.token);
        joins.add(join);
        fieldCountInKeys = fieldIndex.size();
    }

    // A right or full join gives its unmatched rows once every row has been probed, so it must be the
    // last join line, with no later join to apply to them, and can't have a time window, whose rows
    // are joined another way.
    private void checkRightAndFullJoins() {
        for (int i = 0; i < joins.size(); i++) {
            final PendingJoin join = joins.get(i);
            if (join.type.givesUnmatchedJoinedRows()) {
                final String kind = join.type.getDisplayValue();
                if (i < joins.size() - 1) {
                    throw new TokenException(join.token, "A " + kind + " must be the last join line, so it "
                                                         + "can't be followed by another, or used with where "
                                                         + "exists, where not exists or in (from ...), which "
                                                         + "become joins after it");
                }
                if (join.window != null) {
                    throw new TokenException(join.token, "A " + kind + " can't have a time window");
                }
            }
        }
    }

    /// Places the where and filter clauses. With no joins, alias or bracketed query, where is the
    /// search expression as it always has been. Otherwise where is split between the searches and the
    /// joined rows, and the joins are added to the query.
    ///
    /// @param queryBuilder         The query, which takes the first source's search and the joins.
    /// @param tableSettingsBuilder The table, whose value filter takes the conditions on joined rows.
    /// @param whereExpression      The where clause, or `null`.
    /// @param filterExpression     The filter clause, or `null`.
    void placeConditions(final Query.Builder queryBuilder,
                         final TableSettings.Builder tableSettingsBuilder,
                         final ExpressionOperator whereExpression,
                         final ExpressionOperator filterExpression) {
        if (joins.isEmpty() && fromQuery == null && firstAlias == null) {
            queryBuilder.expression(whereExpression);
            tableSettingsBuilder.valueFilter(filterExpression);
            return;
        }

        checkRightAndFullJoins();
        final List<JoinedSource> joinedSources = joins.stream()
                .map(join -> new JoinedSource(join.alias,
                        join.type.allowsJoinedConditionPushDown() && join.bracketedQuery == null))
                .toList();
        // A right or full join gives rows with blank first-source fields, which where tests too, as in
        // SQL, so the first source's conditions run on the joined rows rather than in its search.
        final boolean firstPushDownAllowed = joins.stream()
                .noneMatch(join -> join.type.givesUnmatchedJoinedRows());
        final Split split = JoinWhereSplitter.split(
                whereExpression, firstAlias, fromQuery != null, firstPushDownAllowed, joinedSources);

        if (fromQuery != null) {
            final Query innerQuery = fromQuery.query();
            queryBuilder
                    .dataSource(innerQuery.getDataSource())
                    .expression(innerQuery.getExpression())
                    .nativeQuery(innerQuery.getNativeQuery())
                    .sourceTableSettings(fromQuery.tableSettings());
        } else {
            queryBuilder.expression(split.first());
        }

        final List<QueryJoin> queryJoins = new ArrayList<>();
        for (final PendingJoin join : joins) {
            final ExpressionOperator pushedDown = split.joined().get(join.alias);
            if (pushedDown != null) {
                // An exists or in query's own conditions are already there.
                final ExpressionOperator own = join.queryBuilder.build().getExpression();
                join.queryBuilder.expression(ExpressionUtil.combine(own, pushedDown));
            }
            Query joinQuery = join.queryBuilder.build();
            if (joinQuery.getExpression() == null) {
                joinQuery = joinQuery.copy().expression(ExpressionOperator.builder().build()).build();
            }
            queryJoins.add(new QueryJoin(
                    join.type,
                    join.alias,
                    joinQuery,
                    NullSafe.get(join.bracketedQuery, ParsedQuery::tableSettings),
                    join.keys,
                    join.window));
        }
        queryBuilder
                .alias(firstAlias)
                .joins(queryJoins.isEmpty()
                        ? null
                        : queryJoins);

        postJoinConditions = split.postJoin();
        final ExpressionOperator postJoin = JoinWhereSplitter.renameFields(split.postJoin(), field ->
                postJoinColumns.computeIfAbsent(field, k ->
                        JoinWhereSplitter.POST_JOIN_COLUMN_PREFIX + (postJoinColumns.size() + 1) + "__"));
        tableSettingsBuilder.valueFilter(ExpressionUtil.combine(postJoin, filterExpression));
    }

    /// Checks that the fields of a semi or anti join, which adds no fields to the rows, are named only in its own
    /// keys or in where conditions moved into its own search. This is done once the conditions are placed and every
    /// column of the query is made, including the hidden ones of filter and having, so that it sees every field
    /// that the query uses.
    ///
    /// @throws TokenException If a field of a semi or anti join is used elsewhere.
    void checkFieldlessAliasesUnused() {
        final List<String> fieldsUsed = new ArrayList<>();
        final String[] fields = fieldIndex.getFields();
        fieldsUsed.addAll(Arrays.asList(fields).subList(fieldCountInKeys, fields.length));
        if (postJoinConditions != null) {
            fieldsUsed.addAll(ExpressionUtil.fields(postJoinConditions));
        }
        JoinLineParser.checkFieldlessFieldsUnused(fieldsUsed, joins);
    }


    // --------------------------------------------------------------------------------


    /// The parts of [SearchRequestFactory]'s reader that the from clause and join lines need.
    interface Parser {

        /// Gets the text of the query, for saying where a mistake is.
        ///
        /// @return The text of the query.
        SourceText source();

        /// Reads a bracketed query with the params and time range of the query it is in.
        ///
        /// @param query The bracketed query.
        /// @param at    The brackets and their contents, to point errors at.
        /// @return The read query.
        ParsedQuery parseBracketedQuery(QueryContext query, ParserRuleContext at);

        /// Finds a data source.
        ///
        /// @param source The data source, as written after from or join.
        /// @return The data source.
        DocRef resolveDataSource(SourceContext source);

        /// Reads conditions of where that are joined by `and` into an expression.
        ///
        /// @param parts The conditions.
        /// @return The expression.
        ExpressionOperator readConditions(List<ParserRuleContext> parts);

        /// Makes the expression text of one side of a join key.
        ///
        /// @param side The side.
        /// @return The expression text.
        String parseKeyExpression(AdditiveContext side);

        /// Checks that a data source that takes a native query has one, and no other has.
        ///
        /// @param query     The query of the data source.
        /// @param sqlToken  The sql clause, or `null`, for pointing errors at.
        /// @param fromToken The from clause or join line, for pointing errors at.
        void checkNativeQuery(Query query, AbstractToken sqlToken, AbstractToken fromToken);

        /// Gets the params of the request, which joined queries share.
        ///
        /// @return The params.
        List<Param> getParams();

        /// Gets the time range of the request, which joined queries share.
        ///
        /// @return The time range.
        TimeRange getTimeRange();
    }
}
