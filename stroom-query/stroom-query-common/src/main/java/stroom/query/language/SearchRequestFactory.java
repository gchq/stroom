/*
 * Copyright 2023 Crown Copyright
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
import stroom.query.api.Column;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.Expansion;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.GroupSelection;
import stroom.query.api.HoppingWindow;
import stroom.query.api.IncludeExcludeFilter;
import stroom.query.api.Param;
import stroom.query.api.ParamUtil;
import stroom.query.api.Query;
import stroom.query.api.ResultRequest;
import stroom.query.api.ResultRequest.Fetch;
import stroom.query.api.ResultRequest.ResultStyle;
import stroom.query.api.SearchRequest;
import stroom.query.api.SearchRequestSource;
import stroom.query.api.Sort;
import stroom.query.api.Sort.SortDirection;
import stroom.query.api.Sort.SortNulls;
import stroom.query.api.SpecialColumns;
import stroom.query.api.TableSettings;
import stroom.query.api.TimeRange;
import stroom.query.api.UserTimeZone;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.FindFieldCriteria;
import stroom.query.api.datasource.QueryField;
import stroom.query.api.datasource.QueryFieldProvider;
import stroom.query.api.token.AbstractToken;
import stroom.query.api.token.FunctionGroup;
import stroom.query.api.token.KeywordGroup;
import stroom.query.api.token.QuotedStringToken;
import stroom.query.api.token.Token;
import stroom.query.api.token.TokenException;
import stroom.query.api.token.TokenGroup;
import stroom.query.api.token.TokenType;
import stroom.query.common.v2.CompiledColumns;
import stroom.query.common.v2.SearchResultStoreConfig;
import stroom.query.language.VisualisationTokenConsumer.ShowClause;
import stroom.query.language.functions.Expression;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.ExpressionParser;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.ParamFactory;
import stroom.query.language.functions.SourceText;
import stroom.query.language.functions.TimeWindows;
import stroom.query.language.functions.UserTimeZoneUtil;
import stroom.query.language.grammar.StroomQLParser.AdditiveContext;
import stroom.query.language.grammar.StroomQLParser.AllSelectItemContext;
import stroom.query.language.grammar.StroomQLParser.ClauseContext;
import stroom.query.language.grammar.StroomQLParser.DirectionOptionContext;
import stroom.query.language.grammar.StroomQLParser.EvalClauseContext;
import stroom.query.language.grammar.StroomQLParser.ExpandClauseContext;
import stroom.query.language.grammar.StroomQLParser.ExpressionSelectItemContext;
import stroom.query.language.grammar.StroomQLParser.FilterClauseContext;
import stroom.query.language.grammar.StroomQLParser.FromClauseContext;
import stroom.query.language.grammar.StroomQLParser.GroupClauseContext;
import stroom.query.language.grammar.StroomQLParser.HavingClauseContext;
import stroom.query.language.grammar.StroomQLParser.IgnoringCaseOptionContext;
import stroom.query.language.grammar.StroomQLParser.JoinClauseContext;
import stroom.query.language.grammar.StroomQLParser.LimitClauseContext;
import stroom.query.language.grammar.StroomQLParser.NameSourceContext;
import stroom.query.language.grammar.StroomQLParser.NullsOptionContext;
import stroom.query.language.grammar.StroomQLParser.ParamSourceContext;
import stroom.query.language.grammar.StroomQLParser.ParamZoneContext;
import stroom.query.language.grammar.StroomQLParser.QualifiedNameContext;
import stroom.query.language.grammar.StroomQLParser.QueryContext;
import stroom.query.language.grammar.StroomQLParser.SelectClauseContext;
import stroom.query.language.grammar.StroomQLParser.SelectItemContext;
import stroom.query.language.grammar.StroomQLParser.ShowClauseContext;
import stroom.query.language.grammar.StroomQLParser.SortClauseContext;
import stroom.query.language.grammar.StroomQLParser.SortItemContext;
import stroom.query.language.grammar.StroomQLParser.SortOptionContext;
import stroom.query.language.grammar.StroomQLParser.SourceContext;
import stroom.query.language.grammar.StroomQLParser.SqlClauseContext;
import stroom.query.language.grammar.StroomQLParser.TextSourceContext;
import stroom.query.language.grammar.StroomQLParser.TextZoneContext;
import stroom.query.language.grammar.StroomQLParser.TimezoneClauseContext;
import stroom.query.language.grammar.StroomQLParser.WhereClauseContext;
import stroom.query.language.grammar.StroomQLParser.WindowClauseContext;
import stroom.query.language.grammar.StroomQLParser.WindowPartContext;
import stroom.query.language.token.StructureBuilder;
import stroom.query.language.token.Tokeniser;
import stroom.query.language.types.TextReading;
import stroom.query.language.types.ZoneReader;
import stroom.security.api.SecurityContext;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PageRequest;
import stroom.util.shared.ResultPage;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.TerminalNode;

import java.text.ParseException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Collectors;

public class SearchRequestFactory {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(SearchRequestFactory.class);

    public static final String TABLE_COMPONENT_ID = "table";
    /// The name of the hidden column that the rows of a query with a window clause are grouped by.
    public static final String WINDOW_COLUMN_NAME = "__window__";
    // The names of the clauses that have conditions, as messages give them.
    private static final String WHERE = "where";
    private static final String FILTER = "filter";
    private static final String HAVING = "having";
    private static final String WINDOW_KEY_FUNCTION = "windowKey()";
    private static final String WINDOW_START_FUNCTION = "windowStart()";
    private static final String TIMEZONE = "timezone";
    private static final String TIMEZONE_EXAMPLE = "as in timezone 'Europe/London' or timezone param('tz')";
    private static final String WINDOW_EXAMPLE = "as in 'window EventTime by 1h advance 15m offset 5m'";
    private static final String EXPAND_INDEX_EXAMPLE = "as in 'expand Groups with index i'";
    // The most windows one event may be in. A query that would put an event in more is refused.
    public static final String VIS_COMPONENT_ID = "vis";

    private final VisualisationTokenConsumer visualisationTokenConsumer;
    private final DataSourceResolver dataSourceResolver;
    private final Provider<QueryFieldProvider> queryFieldProviderProvider;
    private final SecurityContext securityContext;
    private final Provider<SearchResultStoreConfig> resultStoreConfigProvider;

    /// Creates the factory with the default limits on a query.
    ///
    /// @param visualisationTokenConsumer Parses the `show` clause.
    /// @param dataSourceResolver         Finds the data source that a query names.
    /// @param queryFieldProviderProvider Gives the fields of a data source.
    /// @param securityContext            The security context.
    public SearchRequestFactory(final VisualisationTokenConsumer visualisationTokenConsumer,
                                final DataSourceResolver dataSourceResolver,
                                final Provider<QueryFieldProvider> queryFieldProviderProvider,
                                final SecurityContext securityContext) {
        this(visualisationTokenConsumer,
                dataSourceResolver,
                queryFieldProviderProvider,
                securityContext,
                SearchResultStoreConfig::new);
    }

    /// Creates the factory.
    ///
    /// @param visualisationTokenConsumer Parses the `show` clause.
    /// @param dataSourceResolver         Finds the data source that a query names.
    /// @param queryFieldProviderProvider Gives the fields of a data source.
    /// @param securityContext            The security context.
    /// @param resultStoreConfigProvider  Gives the configured limits on a query.
    @Inject
    public SearchRequestFactory(final VisualisationTokenConsumer visualisationTokenConsumer,
                                final DataSourceResolver dataSourceResolver,
                                final Provider<QueryFieldProvider> queryFieldProviderProvider,
                                final SecurityContext securityContext,
                                final Provider<SearchResultStoreConfig> resultStoreConfigProvider) {
        this.visualisationTokenConsumer = visualisationTokenConsumer;
        this.dataSourceResolver = dataSourceResolver;
        this.queryFieldProviderProvider = queryFieldProviderProvider;
        this.securityContext = securityContext;
        this.resultStoreConfigProvider = resultStoreConfigProvider;
    }

    public void extractDataSourceOnly(final String string,
                                      final Consumer<DocRef> consumer) {
        newBuilder().extractDataSourceOnly(string, consumer);
    }

    /// Finds the native query, such as SQL, in the `sql` clause of a query that may be incomplete, as
    /// it is while being typed, for listing the fields it returns.
    ///
    /// @param string The query text.
    /// @return The native query, or empty if there is no complete `sql` clause.
    public Optional<String> extractNativeQuery(final String string) {
        try {
            final TokenGroup tokenGroup = StructureBuilder.create(Tokeniser.parse(string));
            // Only the sql clause straight after from is for the from source; a later one is a
            // joined source's.
            return tokenGroup.getChildren()
                    .stream()
                    .limit(2)
                    .filter(token -> TokenType.SQL.equals(token.getTokenType()))
                    .findFirst()
                    .map(token -> ((KeywordGroup) token).getChildren())
                    .filter(children -> !children.isEmpty())
                    .map(List::getFirst)
                    .filter(token -> token instanceof QuotedStringToken)
                    .map(AbstractToken::getUnescapedText)
                    .filter(sql -> !sql.isBlank());
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to find the native query in '{}'", string), e);
            return Optional.empty();
        }
    }

    /// Finds the data source of the last join line in a query that may be incomplete, as it is while
    /// being typed, for deciding what can follow it.
    ///
    /// @param string The query text.
    /// @return The data source of the last join line, or empty if there is no join line or its data
    /// source is not a name that can be found yet.
    public Optional<DocRef> extractLastJoinDataSource(final String string) {
        try {
            final TokenGroup tokenGroup = StructureBuilder.create(Tokeniser.parse(string));
            final Optional<AbstractToken> source = tokenGroup.getChildren()
                    .stream()
                    .filter(token -> TokenType.JOIN.equals(token.getTokenType()))
                    .reduce((first, second) -> second)
                    .map(token -> ((KeywordGroup) token).getChildren())
                    .filter(children -> !children.isEmpty())
                    .map(List::getFirst)
                    .filter(TokenType::isString);
            return source.map(token -> securityContext.useAsReadResult(() ->
                    dataSourceResolver.resolveDataSourceRef(token.getUnescapedText())));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to find the joined data source in '{}'", string), e);
            return Optional.empty();
        }
    }

    /// Compiles a query of StroomQL into the request of a search.
    ///
    /// A hint that is given while it is compiled, of what is probably a mistake though the query still runs, goes
    /// to the hints of the context, [ExpressionContext#getHints()], which every copy of the context that the query
    /// is compiled with shares. Whoever compiles a query reads them there once it is compiled.
    ///
    /// @param string            The text of the query.
    /// @param in                The request that the query is of, with its key, parameters and time range.
    /// @param expressionContext The context that the query is compiled with, which is given its hints.
    /// @return The request of the search that the query asks for.
    /// @throws stroom.query.api.token.TokenException If the query can't be compiled, with where the mistake is.
    public SearchRequest create(final String string,
                                final SearchRequest in,
                                final ExpressionContext expressionContext) {
        return newBuilder().create(string, in, expressionContext);
    }

    // A builder for a whole query, rather than a bracketed query inside one.
    private Builder newBuilder() {
        return new Builder(
                visualisationTokenConsumer,
                dataSourceResolver,
                queryFieldProviderProvider,
                securityContext,
                resultStoreConfigProvider.get().getMaxWindowCopiesPerEvent(),
                false);
    }


    // --------------------------------------------------------------------------------


    private static class Builder implements JoinClauses.Parser {

        private final VisualisationTokenConsumer visualisationTokenConsumer;
        private final DataSourceResolver dataSourceResolver;
        private final Provider<QueryFieldProvider> queryFieldProviderProvider;
        private final SecurityContext securityContext;
        // The most times a query with a window clause may add one event to its results.
        private final int maxWindowCopiesPerEvent;

        private ExpressionContext expressionContext;
        private final FieldIndex fieldIndex;
        private Map<String, String> paramMap;
        private final Map<String, Expression> expressionMap;
        private final Set<String> addedFields = new HashSet<>();
        // The expressions of the select clause's columns, by the names of the columns.
        private final Map<String, Expression> columnExpressions = new HashMap<>();
        private boolean hasWindow;
        // The windows of the query's window clause, which are read before any other clause so that a window
        // function can be written in a clause that comes before it.
        private HoppingWindow window;
        // The lists of the expand clauses, in order.
        private final List<Expansion> expansions = new ArrayList<>();

        // The settings of the search with the zone of the query's timezone clause, or null if the query sets no zone.
        private DateTimeSettings zonedDateTimeSettings;

        // The text of the query, which a bracketed query shares.
        private SourceText source;
        // True if this builder reads a bracketed query inside another query.
        private final boolean bracketed;
        // The params and time range of the request, which bracketed and joined queries share.
        private List<Param> params;
        private TimeRange timeRange;
        // The where and filter clauses, which are only placed once any joins are known.
        private ExpressionOperator whereExpression;
        private ExpressionOperator filterExpression;
        // The from and join lines, and how where is placed around them.
        private final JoinClauses joinClauses;

        Builder(final VisualisationTokenConsumer visualisationTokenConsumer,
                final DataSourceResolver dataSourceResolver,
                final Provider<QueryFieldProvider> queryFieldProviderProvider,
                final SecurityContext securityContext,
                final int maxWindowCopiesPerEvent,
                final boolean bracketed) {
            this.maxWindowCopiesPerEvent = maxWindowCopiesPerEvent;
            this.visualisationTokenConsumer = visualisationTokenConsumer;
            this.dataSourceResolver = dataSourceResolver;
            this.queryFieldProviderProvider = queryFieldProviderProvider;
            this.securityContext = securityContext;
            this.bracketed = bracketed;
            this.fieldIndex = new FieldIndex();
            this.paramMap = Collections.emptyMap();
            this.expressionMap = new HashMap<>();
            this.joinClauses = new JoinClauses(this, fieldIndex, bracketed);
        }

        @Override
        public SourceText source() {
            return source;
        }

        @Override
        public List<Param> getParams() {
            return params;
        }

        @Override
        public TimeRange getTimeRange() {
            return timeRange;
        }

        void extractDataSourceOnly(final String string, final Consumer<DocRef> consumer) {
            // Get a list of tokens.
            final List<Token> tokens = Tokeniser.parse(string);


            if (tokens.isEmpty()) {
                throw new TokenException(null, "No tokens");
            }

            // Create structure.
            final TokenGroup tokenGroup = StructureBuilder.create(tokens);

            // Assume we have a root bracket group.
            final List<AbstractToken> childTokens = tokenGroup.getChildren();

            // Add data source.
            addDataSource(childTokens, consumer, true);
        }

        SearchRequest create(final String string,
                             final SearchRequest in,
                             final ExpressionContext expressionContext) {
            try {
                Objects.requireNonNull(in, "Null sample request");
                Objects.requireNonNull(expressionContext, "Null expression context");
                Objects.requireNonNull(expressionContext.getDateTimeSettings(), "Null date time settings");

                // Set the expression context.
                this.expressionContext = expressionContext;

                if (NullSafe.isBlankString(string)) {
                    throw new TokenException(null, "No tokens");
                }
                source = SourceText.of(string);
                final QueryContext queryContext = source.parser().queryEntry().query();

                final Query.Builder queryBuilder = Query.builder();
                if (in.getQuery() != null) {
                    params = in.getQuery().getParams();
                    timeRange = in.getQuery().getTimeRange();
                    paramMap = ParamUtil.createParamMap(in.getQuery().getParams());
                    queryBuilder.params(in.getQuery().getParams());
                    queryBuilder.timeRange(in.getQuery().getTimeRange());
                    // A native query given by the caller is kept, unless the query has a sql clause.
                    queryBuilder.nativeQuery(in.getQuery().getNativeQuery());
                }

                // A clause that is out of its place is said to be so before the spelling of its zone is read.
                checkClauseOrder(queryContext.clause());

                // The zone that the query sets is needed before anything in it reads a clock or a calendar.
                readTimezone(queryContext.clause(), in.getDateTimeSettings());

                // Create result requests.
                final List<ResultRequest> resultRequests = addTableSettings(
                        in.getSearchRequestSource(), queryContext, queryBuilder);

                // Try to make a query.
                Query query = queryBuilder.build();
                if (query.getDataSource() == null) {
                    throw new TokenException(null, "No data source has been specified.");
                }
                checkNativeQuery(query);

                // Make sure there is a non-null expression.
                if (query.getExpression() == null) {
                    query = query.copy()
                            .expression(ExpressionOperator.builder().build())
                            .build();
                }

                return new SearchRequest(
                        in.getSearchRequestSource(),
                        in.getKey(),
                        query,
                        resultRequests,
                        // The zone that the query sets for itself is that of the search, and of all that is made
                        // of its results.
                        zonedDateTimeSettings != null
                                ? zonedDateTimeSettings
                                : in.getDateTimeSettings(),
                        in.incremental(),
                        in.getTimeout());

            } catch (final Throwable e) {
                LOGGER.debug(() -> "Error creating search request from '" + string + "'", e);
                throw e;
            }
        }

        // A data source that takes a native query must have one, and no other may.
        private void checkNativeQuery(final Query query) {
            checkNativeQuery(query, joinClauses.getSqlToken(), joinClauses.getFromToken());
        }

        @Override
        public void checkNativeQuery(final Query query, final AbstractToken sqlToken, final AbstractToken fromToken) {
            final DocRef dataSource = query.getDataSource();
            final boolean takesNativeQuery = dataSourceResolver.takesNativeQuery(dataSource);
            final boolean hasNativeQuery = NullSafe.isNonBlankString(query.getNativeQuery());
            if (hasNativeQuery && !takesNativeQuery) {
                final String what = sqlToken == null
                        // The SQL came with the request, not from a sql clause.
                        ? "The query has SQL, but SQL can only be run against a data source that runs SQL"
                        : "A sql clause can only be used with a data source that runs SQL";
                throw new TokenException(sqlToken, what + ", such as a JDBC or Amazon Athena Data Connection, "
                                                   + "or an LDAP one, which takes its search filter there. '"
                                                   + dataSource.getName() + "' does neither.");
            } else if (takesNativeQuery && !hasNativeQuery) {
                throw new TokenException(fromToken, "'" + dataSource.getName() + "' needs the SQL to run, in a sql "
                                               + "clause after from, e.g. from \"" + dataSource.getName()
                                               + "\" sql \"\"\"select * from my_table\"\"\", or for an LDAP "
                                               + "directory its search filter, e.g. sql "
                                               + "\"\"\"(objectClass=person)\"\"\"");
            }
        }

        /**
         * @param isLenient Ignores any additional child tokens found. This is to support getting just
         *                  the data source from a partially written query, which is likely to not be
         *                  a valid query. For example, you may type
         *                  <pre>{@code from View sel}</pre> and at this point do code completion on 'sel'
         *                  so if this method is called it will treat 'sel as an extra child.
         */
        private List<AbstractToken> addDataSource(final List<AbstractToken> tokens,
                                                  final Consumer<DocRef> consumer,
                                                  final boolean isLenient) {
            final AbstractToken token = tokens.getFirst();

            // The first token must be `FROM`.
            if (!TokenType.FROM.equals(token.getTokenType())) {
                throw new TokenException(token, "Expected from");
            }

            final KeywordGroup keywordGroup = (KeywordGroup) token;
            if (keywordGroup.getChildren().isEmpty()) {
                throw new TokenException(token, "Expected data source value");
            } else if (keywordGroup.getChildren().size() > 1 && !isLenient) {
                throw new TokenException(keywordGroup.getChildren().get(1),
                        "Unexpected data source child tokens: " + keywordGroup.getChildren()
                                .stream()
                                .map(token2 -> token2.getTokenType() + ":[" + token2.getText() + "]")
                                .collect(Collectors.joining(", ")));
            }

            final AbstractToken dataSourceToken = keywordGroup.getChildren().get(0);
            if (dataSourceToken instanceof final TokenGroup bracketedQuery
                && !bracketedQuery.getChildren().isEmpty()) {
                addDataSource(bracketedQuery.getChildren(), consumer, isLenient);
                return tokens.subList(1, tokens.size());
            }
            final String dataSourceName = resolveDataSourceName(dataSourceToken);
            final DocRef dataSourceDocRef = securityContext.useAsReadResult(() ->
                    dataSourceResolver.resolveDataSourceRef(dataSourceName));

            consumer.accept(dataSourceDocRef);

            return tokens.subList(1, tokens.size());
        }

        // The name of the data source of a query being typed, which is read by the tokeniser of queries until
        // completion is read by the grammar of StroomQL. It resolves a param('key') reference if that is what was
        // given.
        private String resolveDataSourceName(final AbstractToken dataSourceToken) {
            if (dataSourceToken instanceof final FunctionGroup functionGroup
                && ConditionReader.PARAM_FUNCTION.equalsIgnoreCase(functionGroup.getName())) {
                final String resolved = resolveParam(functionGroup);
                if (resolved == null) {
                    throw new TokenException(functionGroup,
                            "No value supplied for the parameter used as the data source");
                }
                return resolved;
            }

            if (!TokenType.isString(dataSourceToken)) {
                throw new TokenException(dataSourceToken, "Expected a token of type string");
            }
            return dataSourceToken.getUnescapedText();
        }

        private String resolveParam(final FunctionGroup functionGroup) {
            if (functionGroup.getChildren().isEmpty()) {
                throw new TokenException(functionGroup, "Expected param name");
            } else if (functionGroup.getChildren().size() > 1) {
                throw new TokenException(functionGroup.getChildren().get(1), "Unexpected token");
            } else {
                final AbstractToken child = functionGroup.getChildren().getFirst();
                final TokenType childType = child.getTokenType();
                if (!TokenType.STRING.equals(childType)
                    && !TokenType.SINGLE_QUOTED_STRING.equals(childType)
                    && !TokenType.DOUBLE_QUOTED_STRING.equals(childType)) {
                    throw new TokenException(child, "Expected param name");
                }
                return paramMap.get(child.getUnescapedText());
            }
        }

        // Reads the conditions of where, filter and having, with the time zone and windows of the query so far.
        private ConditionReader conditionReader() {
            return new ConditionReader(source, expressionContext, paramMap, dataSourceResolver::findDictionaryDoc);
        }

        @Override
        public ExpressionOperator readConditions(final List<ParserRuleContext> parts) {
            return conditionReader().read(parts, WHERE, null);
        }

        private List<ResultRequest> addTableSettings(final SearchRequestSource searchRequestSource,
                                                     final QueryContext queryContext,
                                                     final Query.Builder queryBuilder) {
            final List<ResultRequest> resultRequests = new ArrayList<>();
            final List<ClauseContext> clauses = queryContext.clause();
            checkClauseOrder(clauses);

            final Map<String, Sort> sortMap = new HashMap<>();
            final Map<String, Integer> groupMap = new HashMap<>();
            final Map<String, IncludeExcludeFilter> filterMap = new HashMap<>();
            int groupDepth = 0;
            final ConditionColumns filterColumns = new ConditionColumns(
                    FILTER, ConditionColumns.FILTER_PREFIX, source, expressionMap);
            final ConditionColumns havingColumns = new ConditionColumns(
                    HAVING, ConditionColumns.HAVING_PREFIX, source, expressionMap);

            final TableSettings.Builder tableSettingsBuilder = TableSettings.builder();
            TableSettings visTableSettings = null;

            // An eval clause can come before the window clause and use a window function, so the windows are
            // needed before the clauses are worked through in order.
            for (final ClauseContext clause : clauses) {
                if (window == null && clause instanceof final WindowClauseContext windowClause) {
                    window = parseWindow(windowClause);
                    expressionContext = expressionContext.copy().window(window).build();
                }
            }

            for (final ClauseContext clause : clauses) {
                switch (clause) {
                    case final FromClauseContext from -> joinClauses.processFrom(from, queryBuilder);
                    case final JoinClauseContext join -> joinClauses.processJoin(join);
                    case final WhereClauseContext where -> {
                        final List<ParserRuleContext> rest =
                                joinClauses.addWhereSubqueryJoins(where.expression(), queryBuilder);
                        whereExpression = conditionReader().read(rest, WHERE, null);
                    }
                    case final EvalClauseContext eval -> processEval(eval);
                    case final ExpandClauseContext expand -> processExpand(expand);
                    case final WindowClauseContext windowClause -> processWindow(
                            windowClause, tableSettingsBuilder, queryBuilder);
                    case final FilterClauseContext filter -> filterExpression =
                            conditionReader().read(List.of(filter.expression()), FILTER, filterColumns);
                    case final SortClauseContext sort -> processSortBy(sort, sortMap);
                    case final GroupClauseContext group -> {
                        processGroupBy(group, groupMap, groupDepth);
                        groupDepth++;
                    }
                    case final HavingClauseContext having -> tableSettingsBuilder.aggregateFilter(
                            conditionReader().read(List.of(having.expression()), HAVING, havingColumns));
                    case final SelectClauseContext select -> processSelect(
                            select,
                            sortMap,
                            groupMap,
                            filterMap,
                            tableSettingsBuilder,
                            queryBuilder);
                    case final LimitClauseContext limit -> processLimit(limit, tableSettingsBuilder);
                    case final ShowClauseContext show -> {
                        if (bracketed) {
                            throw source.refuse(show, "A bracketed query can't show a visualisation");
                        }
                        final TableSettings parentTableSettings = tableSettingsBuilder.build();
                        visTableSettings = visualisationTokenConsumer
                                .processVis(ShowClause.of(source, show), parentTableSettings);
                    }
                    case final TimezoneClauseContext ignored -> {
                        // Read before the other clauses, as the zone holds for the whole query.
                    }
                    case final SqlClauseContext ignored -> throw source.refuse(clause, "A sql clause must come "
                            + "straight after the data source it is for, after from or in a join line");
                    default -> throw source.refuse(clause, "Unexpected clause");
                }
            }

            // Place the where and filter clauses, now that any joins are known.
            joinClauses.placeConditions(queryBuilder, tableSettingsBuilder, whereExpression, filterExpression);

            // Ensure StreamId and EventId fields exist if there is no grouping. A bracketed query's rows are not
            // events, so neither it nor a query reading one has them.
            if (groupDepth == 0 && !hasWindow && !bracketed && !joinClauses.hasBracketedFrom()) {
                if (!addedFields.contains(SpecialColumns.RESERVED_STREAM_ID)) {
                    tableSettingsBuilder.addColumns(SpecialColumns.RESERVED_STREAM_ID_COLUMN);
                    addedFields.add(SpecialColumns.RESERVED_STREAM_ID);
                }
                if (!addedFields.contains(SpecialColumns.RESERVED_EVENT_ID)) {
                    tableSettingsBuilder.addColumns(SpecialColumns.RESERVED_EVENT_ID_COLUMN);
                    addedFields.add(SpecialColumns.RESERVED_EVENT_ID);
                }
                if (!addedFields.contains(SpecialColumns.RESERVED_ANNOTATION_ID)) {
                    tableSettingsBuilder.addColumns(SpecialColumns.RESERVED_ANNOTATION_ID_COLUMN);
                    addedFields.add(SpecialColumns.RESERVED_ANNOTATION_ID);
                }
            }

            // Add the hidden columns that the where conditions on joined rows test.
            joinClauses.getPostJoinColumns().forEach((field, columnName) ->
                    tableSettingsBuilder.addColumns(createFieldColumn(columnName, field)));

            // Add the hidden columns that the conditions of having and filter test: the names that they test and
            // the expressions of both. Those of having can use the names of the columns of select.
            final Map<String, Expression> filterNames = new HashMap<>(expressionMap);
            final Map<String, Expression> havingNames = new HashMap<>(expressionMap);
            havingNames.putAll(columnExpressions);
            final List<String> hiddenNames = new ArrayList<>(havingColumns.getNamed());
            hiddenNames.addAll(filterColumns.getNamed());
            hiddenNames.addAll(havingColumns.resolve(expressionContext, fieldIndex, havingNames, addedFields, true));
            hiddenNames.addAll(filterColumns.resolve(expressionContext, fieldIndex, filterNames, addedFields, false));
            final AbstractToken queryToken = source.token(queryContext);
            for (final String fieldName : hiddenNames) {
                if (!addedFields.contains(fieldName)) {
                    final String id = "__" + fieldName.replaceAll("\\s", "_") + "__";
                    tableSettingsBuilder.addColumns(createColumn(queryToken,
                            id,
                            fieldName,
                            fieldName,
                            false,
                            true,
                            sortMap,
                            groupMap,
                            filterMap));
                }
            }
            joinClauses.checkFieldlessAliasesUnused();

            final TableSettings tableSettings = tableSettingsBuilder
                    .expansions(expansions.isEmpty()
                            ? null
                            : List.copyOf(expansions))
                    .extractValues(true)
                    .build();
            if (hasWindow) {
                checkWindowCopies(source.token(clauses.getFirst()), tableSettings);
            }

            final ResultRequest tableResultRequest = ResultRequest.builder()
                    .componentId(TABLE_COMPONENT_ID)
                    .searchRequestSource(searchRequestSource)
                    .mappings(Collections.singletonList(tableSettings))
                    .resultStyle(ResultStyle.TABLE)
                    .fetch(Fetch.ALL)
                    .groupSelection(new GroupSelection())
                    .build();
            resultRequests.add(tableResultRequest);

            if (visTableSettings != null) {
                final List<TableSettings> tableSettingsList = new ArrayList<>();
                tableSettingsList.add(tableSettings);
                tableSettingsList.add(visTableSettings);
                final ResultRequest qlVisResultRequest = ResultRequest.builder()
                        .componentId(VIS_COMPONENT_ID)
                        .mappings(tableSettingsList)
                        .resultStyle(ResultStyle.QL_VIS)
                        .fetch(Fetch.ALL)
                        .groupSelection(new GroupSelection())
                        .build();
                resultRequests.add(qlVisResultRequest);
            }
            return resultRequests;
        }

        // Checks that the clauses come in the order that queries have today. The grammar of StroomQL reads them in
        // any order, so that what is said of one out of place is the same as it was.
        private void checkClauseOrder(final List<ClauseContext> clauses) {
            final List<TokenType> consumed = new ArrayList<>();
            for (final ClauseContext clause : clauses) {
                final TokenType type = switch (clause) {
                    case final FromClauseContext ignored -> TokenType.FROM;
                    case final JoinClauseContext ignored -> TokenType.JOIN;
                    case final WhereClauseContext ignored -> TokenType.WHERE;
                    case final EvalClauseContext ignored -> TokenType.EVAL;
                    case final ExpandClauseContext ignored -> TokenType.EXPAND;
                    case final WindowClauseContext ignored -> TokenType.WINDOW;
                    case final FilterClauseContext ignored -> TokenType.FILTER;
                    case final SortClauseContext ignored -> TokenType.SORT;
                    case final GroupClauseContext ignored -> TokenType.GROUP;
                    case final HavingClauseContext ignored -> TokenType.HAVING;
                    case final SelectClauseContext ignored -> TokenType.SELECT;
                    case final LimitClauseContext ignored -> TokenType.LIMIT;
                    case final ShowClauseContext ignored -> TokenType.SHOW;
                    case final TimezoneClauseContext timezone -> {
                        checkTimezonePlace(timezone, consumed);
                        yield TokenType.TIMEZONE;
                    }
                    case final SqlClauseContext sql -> {
                        if (TIMEZONE.equalsIgnoreCase(sql.NAME().getText())) {
                            throw source.refuse(sql, "A timezone clause takes one time zone, as constant text or "
                                                     + "a parameter, " + TIMEZONE_EXAMPLE);
                        }
                        if (!"sql".equalsIgnoreCase(sql.NAME().getText())) {
                            throw source.refuse(sql, "'" + source.text(sql) + "' is not expected here");
                        }
                        yield TokenType.SQL;
                    }
                    default -> throw source.refuse(clause, "Unexpected clause");
                };
                checkTokenOrder(source.token(clause), type, consumed);
                consumed.add(type);
                if (clause instanceof final FromClauseContext from && from.sql() != null) {
                    consumed.add(TokenType.SQL);
                } else if (clause instanceof final JoinClauseContext join) {
                    if (join.sql() != null) {
                        consumed.add(TokenType.SQL);
                    }
                    if (join.ON() != null) {
                        consumed.add(TokenType.ON);
                    }
                }
            }
        }

        // Refuses a timezone clause that is in a bracketed query, written twice or out of its place, with the
        // reason, before the order of the clauses is checked.
        private void checkTimezonePlace(final TimezoneClauseContext timezone, final List<TokenType> consumed) {
            if (bracketed) {
                throw source.refuse(timezone, "A bracketed query can't have a timezone clause, as one time zone "
                                              + "holds for the whole query. Write it in the outer query, after "
                                              + "its from and join lines");
            } else if (consumed.contains(TokenType.TIMEZONE)) {
                throw source.refuse(timezone, "The query already has a timezone clause, and has one time zone");
            } else if (!TokenType.getKeywordsValidBefore(TokenType.TIMEZONE).containsAll(consumed)) {
                throw source.refuse(timezone, "A timezone clause is written after from and the join lines, and "
                                              + "before where, " + TIMEZONE_EXAMPLE);
            }
        }

        // Reads the timezone clause of the query, if it has one, and makes its zone the context zone of the query,
        // of its joins and of its bracketed queries. A parameter gives the zone when the search starts. One that
        // is absent leaves the clause out, which the search reports, so that the context zone is the next that
        // there is.
        private void readTimezone(final List<ClauseContext> clauses, final DateTimeSettings requestSettings) {
            final TimezoneClauseContext timezone = clauses.stream()
                    .filter(TimezoneClauseContext.class::isInstance)
                    .map(TimezoneClauseContext.class::cast)
                    .findFirst()
                    .orElse(null);
            if (timezone == null) {
                return;
            }
            final String zoneText;
            final String parameter;
            switch (timezone.zone()) {
                case final TextZoneContext text -> {
                    parameter = null;
                    zoneText = ExpressionParser.quotedText(source, text.getStart());
                }
                case final ParamZoneContext param -> {
                    parameter = timezoneParameter(param);
                    zoneText = paramMap.get(parameter);
                    if (NullSafe.isBlankString(zoneText)) {
                        expressionContext.getHints().add(
                                "The timezone clause is left out, as the parameter '" + parameter
                                + "' has no value, so the query is not in a time zone of its own");
                        return;
                    }
                }
                default -> throw source.refuse(timezone, "Expected a time zone, " + TIMEZONE_EXAMPLE);
            }

            final TextReading<ZoneId> reading = ZoneReader.written(zoneText);
            if (reading.isBad()) {
                throw source.refuse(timezone.zone(), parameter == null
                        ? reading.reason()
                        : "The parameter '" + parameter + "' gives the time zone '" + zoneText + "'. "
                          + reading.reason());
            }
            final DateTimeSettings base = requestSettings != null
                    ? requestSettings
                    : expressionContext.getDateTimeSettings();
            // The zone is held in its one spelling, which is read back as the same zone. An offset is held as an id
            // too, as +05:30.
            final String written = ZoneReader.write(reading.value());
            zonedDateTimeSettings = new DateTimeSettings(
                    base.getDateTimePattern(),
                    "UTC".equals(written)
                            ? UserTimeZone.utc()
                            : UserTimeZone.fromId(written),
                    base.getLocalZoneId(),
                    base.getReferenceTime());
            // What is compiled needs the time that now() is, which the request may leave to the search.
            expressionContext = expressionContext
                    .copy()
                    .dateTimeSettings(new DateTimeSettings(
                            zonedDateTimeSettings.getDateTimePattern(),
                            zonedDateTimeSettings.getTimeZone(),
                            zonedDateTimeSettings.getLocalZoneId(),
                            expressionContext.getDateTimeSettings().getReferenceTime()))
                    .build();
        }

        // The name of the parameter that gives the zone of a timezone clause, as in timezone param('tz').
        private String timezoneParameter(final ParamZoneContext ctx) {
            if (!ConditionReader.PARAM_FUNCTION.equalsIgnoreCase(ctx.NAME().getText())) {
                throw source.refuse(ctx, "Expected a time zone, as constant text or a parameter, "
                                         + TIMEZONE_EXAMPLE);
            }
            if (ctx.name() != null) {
                return ConditionReader.name(ctx.name());
            } else if (ctx.TEXT() != null || ctx.BAD_TEXT() != null) {
                return ExpressionParser.quotedText(source, ctx.getChild(TerminalNode.class, 2).getSymbol());
            }
            throw source.refuse(ctx, "Expected the name of the parameter, as in timezone param('tz')");
        }

        // Adds the windows of a window clause to the table, once the clauses before it are known.
        private void processWindow(final WindowClauseContext ctx,
                                   final TableSettings.Builder builder,
                                   final Query.Builder queryBuilder) {
            if (joinClauses.hasWindowedJoin()) {
                throw source.refuse(ctx, "A window clause can't be used in a query that has a join with a time "
                                         + "window, as in 'within 10m after'");
            }
            checkWindowFieldIsDate(source.token(ctx.windowPart().getFirst()), window.getTimeField(), queryBuilder);

            // Make sure the time field is fetched.
            fieldIndex.create(window.getTimeField());
            builder.window(window);
            hasWindow = true;
        }

        // Refuses a query whose lag() and lead() functions would have each row added to its result store too many
        // times.
        private void checkWindowCopies(final AbstractToken token, final TableSettings tableSettings) {
            final int windowShifts;
            try {
                windowShifts = CompiledColumns
                        .create(expressionContext, tableSettings.getColumns(), new HashMap<>())
                        .getValueReferenceIndex()
                        .getWindowShifts()
                        .length;
            } catch (final RuntimeException e) {
                throw new TokenException(token, e.getMessage());
            }
            final int windowsPerTime = TimeWindows.create(window).getWindowsPerTime();
            if (TimeWindows.getCopiesPerTime(windowsPerTime, windowShifts) > maxWindowCopiesPerEvent) {
                throw new TokenException(token, TimeWindows.tooManyCopiesMessage(
                        windowsPerTime, windowShifts, maxWindowCopiesPerEvent));
            }
        }

        // Reads a window clause, as in `window EventTime by P1D advance 1h offset 6h`.
        private HoppingWindow parseWindow(final WindowClauseContext ctx) {
            final List<WindowPartContext> parts = new ArrayList<>(ctx.windowPart());

            // Get the time field.
            if (parts.isEmpty()) {
                throw source.refuse(ctx, "Expected the time field of the window, " + WINDOW_EXAMPLE);
            }
            final WindowPartContext fieldPart = parts.removeFirst();
            if (fieldPart.name() == null) {
                throw source.refuse(fieldPart, "Expected the time field of the window, " + WINDOW_EXAMPLE);
            }
            final StringBuilder field = new StringBuilder(ConditionReader.name(fieldPart.name()));
            while (!parts.isEmpty() && parts.getFirst().DOT() != null) {
                final WindowPartContext dot = parts.removeFirst();
                if (parts.isEmpty() || parts.getFirst().name() == null) {
                    throw source.refuse(dot, "Expected the time field of the window, " + WINDOW_EXAMPLE);
                }
                field.append('.').append(ConditionReader.name(parts.removeFirst().name()));
            }

            // Get `by` and the size.
            if (parts.isEmpty() || parts.getFirst().BY() == null) {
                throw source.refuse(parts.isEmpty()
                        ? fieldPart
                        : parts.getFirst(), "Expected 'by' and the size of the window, " + WINDOW_EXAMPLE);
            }
            final WindowPartContext byPart = parts.removeFirst();
            final String size = removeWindowDuration(parts, byPart, "the size of the window");

            // Get `advance` and `offset`, in either order.
            String advance = null;
            String offset = null;
            while (!parts.isEmpty()) {
                final WindowPartContext optionPart = parts.removeFirst();
                final String option = optionPart.name() != null
                        ? ConditionReader.name(optionPart.name()).toLowerCase(Locale.ROOT)
                        : "";
                switch (option) {
                    case "advance" -> {
                        if (advance != null) {
                            throw source.refuse(optionPart, "The window already has an advance");
                        }
                        advance = removeWindowDuration(parts, optionPart, "how far the window advances");
                    }
                    case "offset" -> {
                        if (offset != null) {
                            throw source.refuse(optionPart, "The window already has an offset");
                        }
                        final boolean earlier = !parts.isEmpty() && parts.getFirst().MINUS() != null;
                        if (earlier) {
                            parts.removeFirst();
                        }
                        offset = (earlier
                                ? "-"
                                : "") + removeWindowDuration(parts, optionPart, "the offset of the window");
                    }
                    case "using" -> throw source.refuse(optionPart, "A window clause no longer takes 'using'. "
                            + "Write the function where its value is wanted, as in 'count()', and use lag() for the "
                            + "value of an earlier window, as in 'lag(count(), 1)'");
                    default -> throw source.refuse(optionPart, "Expected 'advance' or 'offset', " + WINDOW_EXAMPLE);
                }
            }

            final ZoneId zoneId = UserTimeZoneUtil.getZoneId(expressionContext.getDateTimeSettings());
            final HoppingWindow hoppingWindow = new HoppingWindow(field.toString(), size, advance, offset,
                    zoneId.getId());
            final TimeWindows timeWindows;
            try {
                timeWindows = TimeWindows.create(hoppingWindow);
            } catch (final IllegalArgumentException e) {
                throw source.refuse(ctx, e.getMessage());
            }
            if (timeWindows.getWindowsPerTime() > maxWindowCopiesPerEvent) {
                throw source.refuse(ctx, TimeWindows.tooManyCopiesMessage(
                        timeWindows.getWindowsPerTime(), 0, maxWindowCopiesPerEvent));
            }
            return hoppingWindow;
        }

        private String removeWindowDuration(final List<WindowPartContext> parts,
                                            final WindowPartContext before,
                                            final String what) {
            if (parts.isEmpty()) {
                throw source.refuse(before, "Expected " + what + ", " + WINDOW_EXAMPLE);
            }
            final WindowPartContext part = parts.removeFirst();
            JoinLineParser.checkSize(source, part.getStart(), "Expected " + what + " as a period such as P1D or a "
                                                              + "duration such as 30m, " + WINDOW_EXAMPLE);
            return part.getText();
        }

        // Refuses a window field that the data source says is not a date. A field the data source doesn't list is
        // let through, as an extraction pipeline can add fields of its own; rows that turn out to have no time in it
        // are left out when the query runs.
        private void checkWindowFieldIsDate(final AbstractToken fieldToken,
                                            final String field,
                                            final Query.Builder queryBuilder) {
            final Query query = queryBuilder.build();
            final DocRef dataSource = query.getDataSource();
            if (dataSource == null || joinClauses.hasBracketedFrom()) {
                return;
            }
            // The filter matches any field with the name in it, so every match is asked for to be sure that the
            // field itself is among them.
            final FindFieldCriteria criteria = new FindFieldCriteria(
                    PageRequest.unlimited(),
                    FindFieldCriteria.DEFAULT_SORT_LIST,
                    dataSource,
                    field,
                    null,
                    query.getNativeQuery());
            final ResultPage<QueryField> resultPage = queryFieldProviderProvider.get().findFields(criteria);
            for (final QueryField queryField : NullSafe.list(NullSafe.get(resultPage, ResultPage::getValues))) {
                if (field.equals(queryField.getFldName())
                    && queryField.getFldType() != null
                    && !FieldType.DATE.equals(queryField.getFldType())) {
                    throw new TokenException(fieldToken, "The window field '" + field + "' is not a date field, "
                            + "it is " + queryField.getFldType().getDisplayValue());
                }
            }
        }

        // The hidden columns that the rows of a query with a window clause are grouped by. The first holds the
        // window's key, which is what tells windows apart. The second holds the window's start under the name that a
        // result store keyed by time, such as a table builder rule's, takes a row's time from.
        private List<Column> createWindowColumns(final AbstractToken token) {
            return List.of(
                    createWindowColumn(token, WINDOW_COLUMN_NAME, WINDOW_KEY_FUNCTION),
                    createWindowColumn(token, FieldIndex.DEFAULT_TIME_FIELD_NAME, WINDOW_START_FUNCTION));
        }

        private Column createWindowColumn(final AbstractToken token, final String name, final String function) {
            final ExpressionParser expressionParser = new ExpressionParser(new ParamFactory(expressionMap));
            try {
                final Expression expression = expressionParser.parse(expressionContext, fieldIndex, function);
                return Column.builder()
                        .id(name)
                        .name(name)
                        .expression(expression.toString())
                        .group(0)
                        .visible(false)
                        .special(true)
                        .build();
            } catch (final ParseException e) {
                throw new TokenException(token, e.getMessage());
            }
        }

        private void processEval(final EvalClauseContext ctx) {
            final String variable = ConditionReader.name(ctx.name());
            final ExpressionParser expressionParser = new ExpressionParser(new ParamFactory(expressionMap));
            final Expression expression = expressionParser.parse(expressionContext, fieldIndex, source,
                    ctx.expression());
            expressionMap.put(variable, expression);
        }

        // Reads an expand clause, as in `expand Groups` or `expand g = parseJson(Doc)['groups'] with index i`. The
        // value of each row it makes is held in a field of the table that only it fills, which the name then
        // stands for in the clauses after it, as an eval's name does; the clauses before it read the whole list.
        private void processExpand(final ExpandClauseContext ctx) {
            final String name = ConditionReader.name(ctx.name(0));
            final String indexName;
            if (ctx.WITH() == null) {
                indexName = null;
            } else if (!"index".equalsIgnoreCase(ctx.NAME().getText())) {
                throw source.refuse(ctx.NAME().getSymbol(), "Expected 'index' and a name for the position of each "
                                                            + "value, " + EXPAND_INDEX_EXAMPLE);
            } else {
                indexName = ConditionReader.name(ctx.name(1));
                if (indexName.equals(name)) {
                    throw source.refuse(ctx.name(1), "The position of each value needs a name of its own, "
                                                     + EXPAND_INDEX_EXAMPLE);
                }
            }

            final ExpressionParser expressionParser = new ExpressionParser(new ParamFactory(expressionMap));
            final Expression list;
            try {
                list = ctx.expression() == null
                        ? expressionParser.parseName(fieldIndex, name)
                        : expressionParser.parse(expressionContext, fieldIndex, source, ctx.expression());
            } catch (final ParseException e) {
                throw new TokenException(source.token(ctx), e.getMessage());
            }
            // A function of the window is an aggregate too, but is refused for what it reads.
            if (list.usesWindow()) {
                throw source.refuse(ctx, "expand makes rows before they are put into windows, so it can't use a "
                                         + "function of the window, such as windowStart()");
            } else if (list.hasAggregate()) {
                throw source.refuse(ctx, "expand makes rows of each row's list, so it can't use an aggregate, such "
                                         + "as count()");
            }

            final int number = expansions.size() + 1;
            final String valueField = "__expand_" + number + "__";
            final String indexField = indexName == null
                    ? null
                    : "__expand_" + number + "_index__";
            expansions.add(new Expansion(list.toString(), valueField, indexField));
            try {
                expressionMap.put(name, expressionParser.parseName(fieldIndex, valueField));
                if (indexName != null) {
                    expressionMap.put(indexName, expressionParser.parseName(fieldIndex, indexField));
                }
            } catch (final ParseException e) {
                throw new TokenException(source.token(ctx), e.getMessage());
            }
        }

        private void processSelect(final SelectClauseContext ctx,
                                   final Map<String, Sort> sortMap,
                                   final Map<String, Integer> groupMap,
                                   final Map<String, IncludeExcludeFilter> filterMap,
                                   final TableSettings.Builder tableSettingsBuilder,
                                   final Query.Builder queryBuilder) {
            final Map<String, AtomicInteger> columnCount = new HashMap<>();
            final List<Column> columns = new ArrayList<>();

            for (final SelectItemContext item : ctx.selectItem()) {
                if (item instanceof AllSelectItemContext) {
                    expandStarredField(sortMap, groupMap, filterMap, queryBuilder, columnCount, columns, "*");
                    continue;
                }
                final ExpressionSelectItemContext expressionItem = (ExpressionSelectItemContext) item;
                final String alias = expressionItem.AS() == null
                        ? null
                        : (expressionItem.name() != null
                                ? ConditionReader.name(expressionItem.name())
                                : ExpressionParser.quotedText(source, expressionItem.getStop()));
                final AdditiveContext additive = ConditionReader.additive(expressionItem.expression());
                final String fieldName = additive == null
                        ? null
                        : ConditionReader.fieldName(additive);
                if (fieldName != null && fieldName.contains("*")) {
                    if (alias != null) {
                        throw source.refuse(expressionItem, "'" + source.text(additive) + "' gives a column for "
                                                            + "each field that it matches, so it can't be given "
                                                            + "a name with as");
                    }
                    expandStarredField(sortMap, groupMap, filterMap, queryBuilder, columnCount, columns, fieldName);
                } else if (fieldName != null) {
                    final String columnName = alias != null
                            ? alias
                            : fieldName;
                    columns.add(createColumn(
                            source.token(expressionItem),
                            createColumnId(columnCount, columnName),
                            fieldName,
                            columnName,
                            true,
                            false,
                            sortMap,
                            groupMap,
                            filterMap));
                } else if (additive != null && ConditionReader.isText(additive)) {
                    // Old queries selected a field in quotes, with or without a name, which would now be a column
                    // of the text.
                    throw source.refuse(additive, ConditionReader.quotedTextMessage(source.text(additive))
                                                  + ". A column of fixed text is written with a function, as "
                                                  + "concat('text')");
                } else {
                    final ExpressionParser expressionParser = new ExpressionParser(new ParamFactory(expressionMap));
                    final Expression expression = expressionParser.parse(expressionContext, fieldIndex, source,
                            expressionItem.expression());
                    final String columnName = alias != null
                            ? alias
                            : source.text(expressionItem.expression());
                    columns.add(createColumn(
                            createColumnId(columnCount, columnName),
                            expression,
                            columnName,
                            sortMap,
                            groupMap,
                            filterMap));
                }
            }

            // Group the rows by window if we have a time window.
            if (hasWindow) {
                columns.addAll(createWindowColumns(source.token(ctx)));
            }
            tableSettingsBuilder.addColumns(columns);
        }

        private void expandStarredField(final Map<String, Sort> sortMap,
                                        final Map<String, Integer> groupMap,
                                        final Map<String, IncludeExcludeFilter> filterMap,
                                        final Query.Builder queryBuilder,
                                        final Map<String, AtomicInteger> columnCount,
                                        final List<Column> columns,
                                        final String fieldNameFilter) {
            final Query query = queryBuilder.build();
            final DocRef dataSource = query.getDataSource();
            if (dataSource != null) {
                String filter = fieldNameFilter;

                // Create a regex name filter if the user has used a *.
                if (filter.equals("*")) {
                    filter = null;
                } else if (filter.contains("*")) {
                    filter = filter.replaceAll("\\*", ".*");
                    filter = filter.replaceAll("\\?", ".?");
                    filter = "/" + filter;
                }

                // The fields of a data source that takes a native query depend on it.
                final FindFieldCriteria criteria = new FindFieldCriteria(
                        PageRequest.createDefault(),
                        FindFieldCriteria.DEFAULT_SORT_LIST,
                        dataSource,
                        filter,
                        null,
                        query.getNativeQuery());
                final ResultPage<QueryField> resultPage = queryFieldProviderProvider.get().findFields(criteria);
                final List<QueryField> fields = resultPage.getValues();
                for (final QueryField field : fields) {
                    final String fieldName = field.getFldName();
                    final String columnId = createColumnId(columnCount, fieldName);
                    columns.add(createColumn(
                            null,
                            columnId,
                            fieldName,
                            fieldName,
                            true,
                            false,
                            sortMap,
                            groupMap,
                            filterMap));
                }
            }
        }

        private String createColumnId(final Map<String, AtomicInteger> map, final String name) {
            final String cleanName = name
                    .trim()
                    .toLowerCase(Locale.ROOT)
                    .replaceAll("[^a-z0-9]", "_")
                    .replaceAll("_+", "_");
            final int id = map.computeIfAbsent(cleanName, k -> new AtomicInteger()).incrementAndGet();
            return cleanName + "-" + id;
        }

        // A column of a name, which is the expression of an eval of that name, or else the field. A name is a name,
        // whatever it is, such as one with a space that a data source gives.
        private Column createColumn(final AbstractToken token,
                                    final String id,
                                    final String fieldName,
                                    final String columnName,
                                    final boolean visible,
                                    final boolean special,
                                    final Map<String, Sort> sortMap,
                                    final Map<String, Integer> groupMap,
                                    final Map<String, IncludeExcludeFilter> filterMap) {
            // The name of the column is a name that the query has, which having and filter can test. The field is
            // not, if the column has another name, so a condition that names the field is given a column of it.
            addedFields.add(columnName);
            Expression expression = expressionMap.get(fieldName);
            if (expression == null) {
                final ExpressionParser expressionParser = new ExpressionParser(new ParamFactory(expressionMap));
                try {
                    expression = expressionParser.parseName(fieldIndex, fieldName);
                } catch (final ParseException e) {
                    throw new TokenException(token, e.getMessage());
                }
            }

            columnExpressions.put(columnName, expression);
            final String expressionString = expression.toString();
            return Column.builder()
                    .id(id)
                    .name(columnName)
                    .expression(expressionString)
                    .sort(sortMap.get(fieldName))
                    .group(groupMap.get(fieldName))
                    .filter(filterMap.get(fieldName))
                    .visible(visible)
                    .special(special)
                    .build();
        }

        private Column createColumn(final String id,
                                    final Expression expression,
                                    final String columnName,
                                    final Map<String, Sort> sortMap,
                                    final Map<String, Integer> groupMap,
                                    final Map<String, IncludeExcludeFilter> filterMap) {
            addedFields.add(columnName);
            columnExpressions.put(columnName, expression);
            final String expressionString = expression.toString();
            return Column.builder()
                    .id(id)
                    .name(columnName)
                    .expression(expressionString)
                    .sort(sortMap.get(columnName))
                    .group(groupMap.get(columnName))
                    .filter(filterMap.get(columnName))
                    .visible(true)
                    .special(false)
                    .build();
        }

        // A hidden column that holds a field as it is, for a condition to test. The field is named by its plain
        // name, so a quoted name in the where clause still names the field, not a value.
        private Column createFieldColumn(final String columnName, final String field) {
            final ExpressionParser expressionParser = new ExpressionParser(new ParamFactory(Collections.emptyMap()));
            try {
                final Expression expression = expressionParser.parseName(fieldIndex, field);
                return Column.builder()
                        .id(columnName)
                        .name(columnName)
                        .expression(expression.toString())
                        .visible(false)
                        .special(true)
                        .build();
            } catch (final ParseException e) {
                throw new TokenException(null, e.getMessage());
            }
        }

        // Makes one side of a key as an expression, to check it and to put it in the same form as the expressions
        // of columns.
        @Override
        public String parseKeyExpression(final AdditiveContext side) {
            final ExpressionParser expressionParser = new ExpressionParser(new ParamFactory(expressionMap));
            return expressionParser.parse(expressionContext, fieldIndex, source, side).toString();
        }

        @Override
        public DocRef resolveDataSource(final SourceContext sourceContext) {
            final String dataSourceName = switch (sourceContext) {
                case final NameSourceContext name -> ConditionReader.name(name.name());
                case final TextSourceContext text -> ExpressionParser.quotedText(source, text.getStart());
                case final ParamSourceContext param -> resolveParamSource(param);
                default -> throw source.refuse(sourceContext, "Expected a data source");
            };
            return securityContext.useAsReadResult(() ->
                    dataSourceResolver.resolveDataSourceRef(dataSourceName));
        }

        // The data source that a parameter of the request names, as in from param('EventStore'). The value travels
        // as an ordinary Param and never touches the query text.
        private String resolveParamSource(final ParamSourceContext ctx) {
            if (!ConditionReader.PARAM_FUNCTION.equalsIgnoreCase(ctx.NAME().getText())) {
                throw source.refuse(ctx, "Expected a data source, as a name, a quoted name or a parameter, as in "
                                         + "param('EventStore')");
            }
            final String key;
            if (ctx.name() != null) {
                key = ConditionReader.name(ctx.name());
            } else if (ctx.TEXT() != null || ctx.BAD_TEXT() != null) {
                key = ExpressionParser.quotedText(source, ctx.getChild(TerminalNode.class, 2).getSymbol());
            } else {
                throw source.refuse(ctx, "Expected param name");
            }
            final String value = paramMap.get(key);
            if (value == null) {
                // Distinguished from "no such data source", which is what a null name would otherwise present as
                // several frames later.
                throw source.refuse(ctx, "No value supplied for the parameter used as the data source");
            }
            return value;
        }

        // Reads a bracketed query, as in 'from (from X where Y group by Z select Z, count())', with its own fields
        // and eval, but the params and time range of the query it is in.
        @Override
        public ParsedQuery parseBracketedQuery(final QueryContext queryContext, final ParserRuleContext at) {
            if (!(queryContext.clause().getFirst() instanceof FromClauseContext)) {
                throw source.refuse(at, "A bracketed query must start with from");
            }

            final Builder builder = new Builder(
                    visualisationTokenConsumer,
                    dataSourceResolver,
                    queryFieldProviderProvider,
                    securityContext,
                    maxWindowCopiesPerEvent,
                    true);
            // The bracketed query has the windows of its own window clause, if any, and not this query's.
            builder.expressionContext = expressionContext.copy().window(null).build();
            builder.source = source;
            builder.paramMap = paramMap;
            builder.params = params;
            builder.timeRange = timeRange;

            final Query.Builder queryBuilder = Query.builder()
                    .params(params)
                    .timeRange(timeRange);
            final List<ResultRequest> resultRequests = builder.addTableSettings(null, queryContext, queryBuilder);
            Query query = queryBuilder.build();
            // The query it is in only takes a bracketed query's source, where and table, so its own joins, alias or
            // bracketed query would be dropped without a word.
            if (query.needsJoinSupport()) {
                throw source.refuse(at, "A bracketed query can't have joins, an alias or a bracketed query of its "
                                        + "own yet");
            }
            builder.checkNativeQuery(query);
            if (query.getExpression() == null) {
                query = query.copy().expression(ExpressionOperator.builder().build()).build();
            }
            final TableSettings tableSettings = resultRequests.getFirst().getMappings().getFirst();
            return new ParsedQuery(query, tableSettings);
        }

        private void processLimit(final LimitClauseContext ctx,
                                  final TableSettings.Builder tableSettingsBuilder) {
            for (final TerminalNode limit : ctx.LONG()) {
                try {
                    tableSettingsBuilder.addMaxResults(Long.parseLong(limit.getText().replace("_", "")));
                } catch (final NumberFormatException e) {
                    throw source.refuse(limit.getSymbol(), "Syntax exception, expected number");
                }
            }
        }

        private void processSortBy(final SortClauseContext ctx,
                                   final Map<String, Sort> sortMap) {
            for (final SortItemContext item : ctx.sortItem()) {
                SortDirection direction = item.direction == null
                        ? null
                        : directionOf(item.direction);
                // A sort made in a query says whether case matters, so text is by its characters as they are
                // unless it says `ignoring case`.
                boolean caseSensitive = true;
                SortNulls nulls = null;
                boolean ignoringGiven = false;
                for (final SortOptionContext option : item.sortOption()) {
                    if (option instanceof final NullsOptionContext nullsOption) {
                        if (nulls != null) {
                            throw source.refuse(nullsOption.NAME(0).getSymbol(), "'nulls' is given twice");
                        }
                        nulls = nullsOf(nullsOption);
                    } else if (option instanceof final DirectionOptionContext directionOption) {
                        if (direction != null) {
                            throw source.refuse(directionOption.NAME().getSymbol(),
                                    "The sort direction is given twice");
                        }
                        direction = directionOf(directionOption.NAME().getSymbol());
                    } else if (option instanceof final IgnoringCaseOptionContext ignoringOption) {
                        if (ignoringGiven) {
                            throw source.refuse(ignoringOption.NAME(0).getSymbol(), "'ignoring case' is given twice");
                        } else if (ignoringOption.caseWord == null
                                   || !"case".equalsIgnoreCase(ignoringOption.caseWord.getText())) {
                            throw source.refuse(ignoringOption.caseWord == null
                                            ? ignoringOption.NAME(0).getSymbol()
                                            : ignoringOption.caseWord,
                                    "Syntax exception, expected 'ignoring case'");
                        }
                        ignoringGiven = true;
                        caseSensitive = false;
                    }
                }
                sortMap.put(ConditionReader.name(item.qualifiedName()),
                        new Sort(sortMap.size(), Objects.requireNonNullElse(direction, SortDirection.ASCENDING),
                                caseSensitive, nulls));
            }
        }

        // A sort's direction, as `asc` or `desc`, or `ASCENDING` or `DESCENDING`.
        private SortDirection directionOf(final org.antlr.v4.runtime.Token token) {
            final String text = token.getText();
            if ("asc".equalsIgnoreCase(text)) {
                return SortDirection.ASCENDING;
            } else if ("desc".equalsIgnoreCase(text)) {
                return SortDirection.DESCENDING;
            }
            try {
                return SortDirection.valueOf(text);
            } catch (final IllegalArgumentException e) {
                throw source.refuse(token, "Syntax exception, expected sort direction 'asc' or 'desc'");
            }
        }

        // Where `nulls first` or `nulls last` puts nulls.
        private SortNulls nullsOf(final NullsOptionContext option) {
            final String place = option.place == null
                    ? null
                    : option.place.getText();
            if ("first".equalsIgnoreCase(place)) {
                return SortNulls.FIRST;
            } else if ("last".equalsIgnoreCase(place)) {
                return SortNulls.LAST;
            }
            throw source.refuse(option.place == null
                            ? option.NAME(0).getSymbol()
                            : option.place,
                    "Syntax exception, expected 'nulls first' or 'nulls last'");
        }

        private void processGroupBy(final GroupClauseContext ctx,
                                    final Map<String, Integer> groupMap,
                                    final int groupDepth) {
            for (final QualifiedNameContext name : ctx.qualifiedName()) {
                groupMap.put(ConditionReader.name(name), groupDepth);
            }
        }

        private void checkTokenOrder(final AbstractToken token,
                                     final TokenType tokenType,
                                     final List<TokenType> consumedTokens) {
            for (final TokenType requiredType : TokenType.getKeywordsRequiredBefore(tokenType)) {
                if (!consumedTokens.contains(requiredType)) {
                    throw new TokenException(token,
                            "Required token " + requiredType + " before " + tokenType);
                }
            }

            final Set<TokenType> keywordsValidBefore = TokenType.getKeywordsValidBefore(tokenType);
            for (final TokenType consumedType : consumedTokens) {
                if (!keywordsValidBefore.contains(consumedType)) {
                    throw new TokenException(token,
                            "Unexpected token " + tokenType + " after " + consumedType);
                }
            }
        }
    }
}
