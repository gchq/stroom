/*
 * Copyright 2020 Crown Copyright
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

import stroom.docref.DocRef;
import stroom.query.api.Column;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionUtil;
import stroom.query.api.Param;
import stroom.query.api.ParamUtil;
import stroom.query.api.Query;
import stroom.query.api.QueryKey;
import stroom.query.api.ResultRequest;
import stroom.query.api.SearchRequest;
import stroom.query.api.SearchRequestSource;
import stroom.query.api.TableSettings;
import stroom.query.api.datasource.QueryField;
import stroom.query.common.v2.JoinTables.Registration;
import stroom.query.language.JoinWhereSplitter;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.ref.ErrorConsumer;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class CoprocessorsFactory {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(CoprocessorsFactory.class);
    // A column expression that is one field, as in '${Host}'.
    private static final Pattern SINGLE_FIELD = Pattern.compile("^\\$\\{(.+)}$");

    private final DataStoreFactory dataStoreFactory;
    private final ExpressionContextFactory expressionContextFactory;
    private final SizesProvider sizesProvider;
    private final Provider<Executor> executorProvider;
    private final Provider<JoinTables> joinTablesProvider;
    private final Provider<DataSourceFieldTypes> dataSourceFieldTypesProvider;

    public CoprocessorsFactory(final DataStoreFactory dataStoreFactory,
                               final ExpressionContextFactory expressionContextFactory,
                               final SizesProvider sizesProvider,
                               final Provider<Executor> executorProvider,
                               final Provider<JoinTables> joinTablesProvider) {
        this(dataStoreFactory, expressionContextFactory, sizesProvider, executorProvider, joinTablesProvider, null);
    }

    /// Makes the factory, which finds the types of the fields of a data source so that the expressions of its
    /// tables are checked when they are compiled.
    ///
    /// @param dataStoreFactory                   Makes the stores of results.
    /// @param expressionContextFactory           Makes the context of expressions.
    /// @param sizesProvider                      Gives the sizes of stores.
    /// @param executorProvider                   Gives the executor of searches.
    /// @param joinTablesProvider                 Gives the tables that searches with joins are joined to.
    /// @param dataSourceFieldTypesProvider       Gives the fields of data sources, or `null` for no types of fields.
    @Inject
    public CoprocessorsFactory(final DataStoreFactory dataStoreFactory,
                               final ExpressionContextFactory expressionContextFactory,
                               final SizesProvider sizesProvider,
                               final Provider<Executor> executorProvider,
                               final Provider<JoinTables> joinTablesProvider,
                               final Provider<DataSourceFieldTypes> dataSourceFieldTypesProvider) {
        this.dataStoreFactory = dataStoreFactory;
        this.expressionContextFactory = expressionContextFactory;
        this.sizesProvider = sizesProvider;
        this.executorProvider = executorProvider;
        this.joinTablesProvider = joinTablesProvider;
        this.dataSourceFieldTypesProvider = dataSourceFieldTypesProvider;
    }

    public List<CoprocessorSettings> createSettings(final SearchRequest searchRequest) {
        return createSettings(searchRequest, null);
    }

    public List<CoprocessorSettings> createSettings(final SearchRequest searchRequest,
                                                    final DocRef defaultExtractionPipeline) {
        // Group common settings.
        final Map<TableSettings, Set<String>> groupMap = new HashMap<>();
        for (final ResultRequest resultRequest : searchRequest.getResultRequests()) {
            if (!NullSafe.isEmptyCollection(resultRequest.getMappings())) {
                final String componentId = resultRequest.getComponentId();
                TableSettings tableSettings = resultRequest.getMappings().get(0);
                if (tableSettings != null) {
                    if (tableSettings.getExtractionPipeline() == null
                        && defaultExtractionPipeline != null) {
                        LOGGER.debug("Using defaultExtractionPipeline {} on tableSettings {}",
                                defaultExtractionPipeline, tableSettings);
                        tableSettings = tableSettings.copy()
                                .extractionPipeline(defaultExtractionPipeline)
                                .build();
                    }
                    final Set<String> set = groupMap.computeIfAbsent(tableSettings, k -> new HashSet<>());
                    set.add(componentId);
                }
            }
        }

        final List<CoprocessorSettings> coprocessorSettings = new ArrayList<>(groupMap.size());
        int i = 0;
        for (final Entry<TableSettings, Set<String>> entry : groupMap.entrySet()) {
            final TableSettings tableSettings = entry.getKey();
            final Set<String> componentIds = entry.getValue();
            final String[] componentIdArray = componentIds.stream().sorted().toArray(String[]::new);
            coprocessorSettings.add(new TableCoprocessorSettings(i++, componentIdArray, tableSettings));
        }

        return coprocessorSettings;
    }

    public CoprocessorsImpl create(final SearchRequest searchRequest,
                                   final DataStoreSettings dataStoreSettings) {
        final List<CoprocessorSettings> coprocessorSettingsList = createSettings(searchRequest);
        return create(
                searchRequest.getSearchRequestSource(),
                searchRequest.getDateTimeSettings(),
                searchRequest.getKey(),
                coprocessorSettingsList,
                searchRequest.getQuery(),
                dataStoreSettings);
    }

    /// Makes the coprocessors of a query, whose expressions are checked when they are compiled against the types
    /// that its data source declares for its fields.
    ///
    /// @param searchRequestSource     Where the search comes from.
    /// @param dateTimeSettings        The settings of dates and times.
    /// @param queryKey                The key of the query.
    /// @param coprocessorSettingsList The settings of each coprocessor.
    /// @param query                   The query, whose data source declares the types of its fields and which has
    ///                                the parameters.
    /// @param dataStoreSettings       The settings of the stores of results.
    /// @return The coprocessors.
    public CoprocessorsImpl create(final SearchRequestSource searchRequestSource,
                                   final DateTimeSettings dateTimeSettings,
                                   final QueryKey queryKey,
                                   final List<CoprocessorSettings> coprocessorSettingsList,
                                   final Query query,
                                   final DataStoreSettings dataStoreSettings) {
        return create(searchRequestSource,
                dateTimeSettings,
                queryKey,
                coprocessorSettingsList,
                NullSafe.get(query, Query::getParams),
                fieldsOf(NullSafe.get(query, Query::getDataSource)),
                dataStoreSettings);
    }

    /// Gives the fields of a data source, whose types it declares.
    ///
    /// @param dataSourceRef The data source.
    /// @return The fields, or none if they can't be found.
    List<QueryField> fieldsOf(final DocRef dataSourceRef) {
        return dataSourceFieldTypesProvider == null
                ? List.of()
                : dataSourceFieldTypesProvider.get().fieldsOf(dataSourceRef);
    }

    // Makes the rows of a search with joins go through its joins, once its join tables are built.
    // Until then, as for the placeholder store a search with joins has while its joined sources are
    // searched, the coprocessors have no joins. Every provider creates its coprocessors here, by
    // whichever method, so every first source's rows are joined.
    private void addJoins(final QueryKey queryKey, final CoprocessorsImpl coprocessors) {
        if (queryKey == null || joinTablesProvider == null) {
            return;
        }
        final JoinTables joinTables = joinTablesProvider.get();
        final Optional<Registration> optionalRegistration = joinTables.acquire(queryKey);
        if (optionalRegistration.isPresent()) {
            final Registration registration = optionalRegistration.get();
            try {
                final Query query = registration.query();
                final List<JoinPlan> plans = JoinPlan.createAll(
                        query,
                        coprocessors.getFieldIndex(),
                        coprocessors.getExpressionContext(),
                        ParamUtil.createParamMap(query.getParams()),
                        this::fieldsOf);
                final JoiningCoprocessors joins = JoiningCoprocessors.create(
                        coprocessors.getUnjoined(),
                        query,
                        plans,
                        registration.tables(),
                        getFirstSourceWhereFields(query, coprocessors.getTableSettings()));
                // The tables are kept until every coprocessors using them are cleared.
                coprocessors.setJoins(
                        joins, () -> joinTables.release(queryKey, registration), !registration.copy());
            } catch (final RuntimeException e) {
                joinTables.release(queryKey, registration);
                throw e;
            }
        }
    }

    // The first source's fields that a query's where tests on the joined rows: those of the hidden
    // columns its tables' value filters name (see SearchRequestFactory), whose expressions are each
    // one field, that no join line's alias names.
    static List<String> getFirstSourceWhereFields(final Query query, final List<TableSettings> tables) {
        final List<String> aliases = JoinPlan.getAliases(query);
        final Set<String> fields = new LinkedHashSet<>();
        for (final TableSettings table : tables) {
            if (table.getValueFilter() == null) {
                continue;
            }
            final Set<String> filtered = new HashSet<>(ExpressionUtil.fields(table.getValueFilter()));
            for (final Column column : NullSafe.list(table.getColumns())) {
                final Matcher matcher = SINGLE_FIELD.matcher(NullSafe.string(column.getExpression()));
                if (filtered.contains(column.getId())
                    && column.getId().startsWith(JoinWhereSplitter.POST_JOIN_COLUMN_PREFIX)
                    && matcher.matches()) {
                    final String field = matcher.group(1);
                    final String alias = JoinWhereSplitter.findAlias(field, aliases);
                    if (alias == null || alias.equals(query.getAlias())) {
                        fields.add(field);
                    }
                }
            }
        }
        return List.copyOf(fields);
    }

    public CoprocessorsImpl create(final SearchRequestSource searchRequestSource,
                                   final DateTimeSettings dateTimeSettings,
                                   final QueryKey queryKey,
                                   final List<CoprocessorSettings> coprocessorSettingsList,
                                   final List<Param> params,
                                   final DataStoreSettings dataStoreSettings) {
        return create(searchRequestSource,
                dateTimeSettings,
                queryKey,
                coprocessorSettingsList,
                params,
                List.of(),
                dataStoreSettings);
    }

    private CoprocessorsImpl create(final SearchRequestSource searchRequestSource,
                                    final DateTimeSettings dateTimeSettings,
                                    final QueryKey queryKey,
                                    final List<CoprocessorSettings> coprocessorSettingsList,
                                    final List<Param> params,
                                    final List<QueryField> fields,
                                    final DataStoreSettings dataStoreSettings) {
        // Create a field index map, with the types that the data source declares, so that expressions are checked
        // when they are compiled.
        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.setFieldTypes(fields);

        // Create a parameter map.
        final Map<String, String> paramMap = ParamUtil.createParamMap(params);

        // Create error consumer.
        final ErrorConsumer errorConsumer = new ErrorConsumerImpl();
        final ExpressionContext expressionContext = expressionContextFactory
                .createContext(searchRequestSource, dateTimeSettings);
        final Map<Integer, Coprocessor> coprocessorMap = new HashMap<>();
        final Map<String, TableCoprocessor> componentIdCoprocessorMap = new HashMap<>();
        if (coprocessorSettingsList != null) {
            for (final CoprocessorSettings coprocessorSettings : coprocessorSettingsList) {
                final Coprocessor coprocessor = create(
                        expressionContext,
                        searchRequestSource,
                        queryKey,
                        coprocessorSettings,
                        fieldIndex,
                        paramMap,
                        errorConsumer,
                        dataStoreSettings);

                if (coprocessor != null) {
                    coprocessorMap.put(coprocessorSettings.getCoprocessorId(), coprocessor);

                    if (coprocessor instanceof final TableCoprocessor tableCoprocessor) {
                        final TableCoprocessorSettings tableCoprocessorSettings =
                                (TableCoprocessorSettings) coprocessorSettings;
                        for (final String componentId : tableCoprocessorSettings.getComponentIds()) {
                            componentIdCoprocessorMap.put(componentId, tableCoprocessor);
                        }
                    }
                }
            }
        }

        // Group coprocessors by extraction pipeline.
        final Map<DocRef, Set<Coprocessor>> extractionPipelineCoprocessorMap = new HashMap<>();
        coprocessorMap.values().forEach(coprocessor -> {
            DocRef extractionPipeline = null;

            if (coprocessor instanceof final TableCoprocessor tableCoprocessor) {
                if (tableCoprocessor.getTableSettings().extractValues()) {
                    extractionPipeline = tableCoprocessor.getTableSettings().getExtractionPipeline();
                }
            }

            extractionPipelineCoprocessorMap.computeIfAbsent(extractionPipeline, k ->
                    new HashSet<>()).add(coprocessor);
        });

        final CoprocessorsImpl coprocessors = new CoprocessorsImpl(
                Collections.unmodifiableMap(coprocessorMap),
                Collections.unmodifiableMap(componentIdCoprocessorMap),
                Collections.unmodifiableMap(extractionPipelineCoprocessorMap),
                fieldIndex,
                errorConsumer,
                expressionContext);
        addJoins(queryKey, coprocessors);
        return coprocessors;
    }

    private Coprocessor create(final ExpressionContext expressionContext,
                               final SearchRequestSource searchRequestSource,
                               final QueryKey queryKey,
                               final CoprocessorSettings settings,
                               final FieldIndex fieldIndex,
                               final Map<String, String> paramMap,
                               final ErrorConsumer errorConsumer,
                               final DataStoreSettings dataStoreSettings) {
        if (settings instanceof final TableCoprocessorSettings tableCoprocessorSettings) {
            final TableSettings tableSettings = tableCoprocessorSettings.getTableSettings();
            final DataStore dataStore = create(
                    expressionContext,
                    searchRequestSource,
                    queryKey,
                    String.valueOf(tableCoprocessorSettings.getCoprocessorId()),
                    tableSettings,
                    fieldIndex,
                    paramMap,
                    dataStoreSettings,
                    errorConsumer);
            return new TableCoprocessor(tableSettings, dataStore, errorConsumer);
        } else if (settings instanceof final EventCoprocessorSettings eventCoprocessorSettings) {
            return new EventCoprocessor(eventCoprocessorSettings, fieldIndex, errorConsumer);
        }

        return null;
    }

    private DataStore create(final ExpressionContext expressionContext,
                             final SearchRequestSource searchRequestSource,
                             final QueryKey queryKey,
                             final String componentId,
                             final TableSettings tableSettings,
                             final FieldIndex fieldIndex,
                             final Map<String, String> paramMap,
                             final DataStoreSettings dataStoreSettings,
                             final ErrorConsumer errorConsumer) {

        // Create a set of sizes that are the minimum values for the combination of user provided sizes for the table
        // and the default maximum sizes.
        final Sizes maxResults;
        if (sizesProvider != null && tableSettings.getMaxResults() == null) {
            maxResults = sizesProvider.getDefaultMaxResultsSizes();
        } else {
            maxResults = Sizes.create(tableSettings.getMaxResults());
        }

        final DataStoreSettings modifiedSettings =
                dataStoreSettings.copy()
                        .maxResults(maxResults)
                        .build();

        return dataStoreFactory.create(
                expressionContext,
                searchRequestSource,
                queryKey,
                componentId,
                tableSettings,
                fieldIndex,
                paramMap,
                modifiedSettings,
                errorConsumer,
                executorProvider);
    }
}
