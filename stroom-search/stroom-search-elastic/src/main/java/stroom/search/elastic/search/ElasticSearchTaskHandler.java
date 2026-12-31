/*
 * Copyright 2021 Crown Copyright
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

package stroom.search.elastic.search;

import stroom.ai.api.AiService;
import stroom.ai.api.OpenAIModelStore;
import stroom.openai.shared.OpenAIModelDoc;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.api.datasource.FieldType;
import stroom.query.common.v2.ConditionErrors;
import stroom.query.common.v2.Coprocessors;
import stroom.query.common.v2.ExpressionPredicateFactory;
import stroom.query.common.v2.IndexSearchPlan;
import stroom.query.common.v2.ResultStore;
import stroom.query.common.v2.WhereCheck;
import stroom.query.common.v2.WhereCheck.Outcome;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValErr;
import stroom.query.language.functions.ValIp;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValuesConsumer;
import stroom.query.language.functions.ref.ErrorConsumer;
import stroom.query.language.types.TextReader;
import stroom.search.elastic.ElasticClientCache;
import stroom.search.elastic.ElasticClusterStore;
import stroom.search.elastic.shared.ElasticClusterDoc;
import stroom.search.elastic.shared.ElasticConnectionConfig;
import stroom.search.elastic.shared.ElasticDenseVectorSettings;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.search.elastic.shared.ElasticIndexField;
import stroom.search.elastic.shared.ElasticIndexFieldSettings;
import stroom.task.api.ExecutorProvider;
import stroom.task.api.TaskContext;
import stroom.task.api.TaskContextFactory;
import stroom.task.api.TaskTerminatedException;
import stroom.task.api.TerminateHandlerFactory;
import stroom.task.api.ThreadPoolImpl;
import stroom.task.shared.ThreadPool;
import stroom.util.concurrent.UncheckedInterruptedException;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.Severity;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.SlicedScroll;
import co.elastic.clients.elasticsearch._types.Time;
import co.elastic.clients.elasticsearch._types.query_dsl.FieldAndFormat;
import co.elastic.clients.elasticsearch.core.ScrollResponse;
import co.elastic.clients.elasticsearch.core.SearchRequest;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.Highlight;
import co.elastic.clients.elasticsearch.core.search.Hit;
import co.elastic.clients.elasticsearch.core.search.SourceConfig;
import co.elastic.clients.json.JsonData;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.scoring.ScoringModel;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.ContentMetadata;
import dev.langchain4j.rag.content.aggregator.ContentAggregator;
import dev.langchain4j.rag.content.aggregator.ReRankingContentAggregator;
import dev.langchain4j.rag.query.Query;
import jakarta.inject.Inject;
import jakarta.inject.Provider;
import jakarta.json.JsonNumber;
import jakarta.json.JsonObject;
import jakarta.json.JsonString;
import jakarta.json.JsonValue;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

public class ElasticSearchTaskHandler {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ElasticSearchTaskHandler.class);
    // The format of a date that Elasticsearch gives as milliseconds since the epoch.
    private static final String EPOCH_MILLIS = "epoch_millis";
    // Each rerank text costs a model call per batch of hits, so a long dictionary is not reranked.
    static final int MAX_RERANK_TEXTS = 10;
    private static final char FIELD_PATH_SEPARATOR = '.';
    public static final ThreadPool SCROLL_REQUEST_THREAD_POOL =
            new ThreadPoolImpl("Elasticsearch Scroll Request");

    private final Provider<ElasticSearchConfig> elasticSearchConfigProvider;
    private final Provider<AiService> aiServiceProvider;
    private final ElasticClientCache elasticClientCache;
    private final ElasticClusterStore elasticClusterStore;
    private final OpenAIModelStore openAIModelStore;
    private final ExecutorProvider executorProvider;
    private final TaskContextFactory taskContextFactory;

    @Inject
    ElasticSearchTaskHandler(final Provider<ElasticSearchConfig> elasticSearchConfigProvider,
                             final Provider<AiService> aiServiceProvider,
                             final ElasticClientCache elasticClientCache,
                             final ElasticClusterStore elasticClusterStore,
                             final OpenAIModelStore openAIModelStore,
                             final ExecutorProvider executorProvider,
                             final TaskContextFactory taskContextFactory) {
        this.elasticSearchConfigProvider = elasticSearchConfigProvider;
        this.aiServiceProvider = aiServiceProvider;
        this.elasticClientCache = elasticClientCache;
        this.elasticClusterStore = elasticClusterStore;
        this.openAIModelStore = openAIModelStore;
        this.executorProvider = executorProvider;
        this.taskContextFactory = taskContextFactory;
    }

    public void search(final TaskContext taskContext,
                       final ElasticIndexDoc elasticIndex,
                       final ElasticQueryParams queryBuilder,
                       final Highlight highlightBuilder,
                       final Coprocessors coprocessors,
                       final ResultStore resultStore,
                       final ValuesConsumer valuesConsumer,
                       final ErrorConsumer errorConsumer,
                       final AtomicLong hitCount) {
        if (!taskContext.isTerminated()) {
            taskContext.reset();
            taskContext.info(() -> LogUtil.message("Searching Elasticsearch index {}", elasticIndex.getName()));
            queryBuilder.getWarnings().forEach(warning -> errorConsumer.add(Severity.WARNING, () -> warning));

            final ElasticClusterDoc elasticCluster = elasticClusterStore.readDocument(elasticIndex.getClusterRef());
            final List<RerankTarget> rerankTargets;
            // The vector fields with a rerank model that are not reranked, as they have too many texts
            final Set<String> leftOutVectorFields = new HashSet<>();
            try {
                final List<RerankTarget> allRerankTargets = createRerankTargets(elasticIndex, queryBuilder);
                rerankTargets = leaveOutTargetsSharingScoreField(
                        leaveOutTargetsWithTooManyTexts(
                                allRerankTargets,
                                queryBuilder,
                                errorConsumer),
                        errorConsumer);
                allRerankTargets.forEach(target -> leftOutVectorFields.add(target.vectorField()));
                rerankTargets.forEach(target -> leftOutVectorFields.remove(target.vectorField()));
            } catch (final RuntimeException e) {
                error(errorConsumer, e);
                return;
            }
            final ElasticConnectionConfig connectionConfig = elasticCluster.getConnection();
            try {
                queryBuilder.setCheck(createCheck(elasticIndex, queryBuilder, coprocessors), coprocessors.getLeftOut());
                if (queryBuilder.getPlan() != null) {
                    queryBuilder.getPlan().nearestMatchesWarnings(queryBuilder.getWhere()).forEach(warning ->
                            errorConsumer.add(Severity.WARNING, () -> warning));
                }
            } catch (final RuntimeException e) {
                error(errorConsumer, e);
                return;
            }
            // A failed rerank call is reported once for the whole search, not once for each batch.
            final Set<String> rerankFailureReported = ConcurrentHashMap.newKeySet();

            final CompletableFuture<Void> searchFuture = executeSearch(
                    taskContext,
                    elasticIndex,
                    rerankTargets,
                    leftOutVectorFields,
                    queryBuilder,
                    highlightBuilder,
                    coprocessors,
                    resultStore,
                    valuesConsumer,
                    errorConsumer,
                    hitCount,
                    connectionConfig,
                    rerankFailureReported);

            try {
                searchFuture.get();
            } catch (final RuntimeException | ExecutionException e) {
                error(errorConsumer, e);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                searchFuture.join();
            }
        }
    }

    /// Makes Stroom's check of each hit, of what the index only narrowed, which reads every value of a field that a
    /// hit has more than once, as Elasticsearch finds a hit if any of them matches. A field that the check needs and
    /// that has no values to give, as it is disabled or virtual, refuses the search. Package-private for testing.
    ///
    /// @param elasticIndex The index doc.
    /// @param queryParams  The query, with the plan it was built by.
    /// @param coprocessors The coprocessors of the search, told of the hits left out as the `where` was an error.
    /// @return The check, or null if every hit is kept.
    static WhereCheck createCheck(final ElasticIndexDoc elasticIndex,
                                  final ElasticQueryParams queryParams,
                                  final Coprocessors coprocessors) {
        final IndexSearchPlan plan = queryParams.getPlan();
        if (plan == null) {
            return null;
        }
        final ExpressionOperator where = queryParams.getWhere();
        final WhereCheck check = WhereCheck.create(
                        where,
                        plan::isChecked,
                        new FieldIndex(),
                        plan::fieldType,
                        coprocessors.getExpressionContext().getDateTimeSettings(),
                        new ExpressionPredicateFactory(),
                        ConditionErrors.where(coprocessors, where))
                .orElse(null);
        if (check != null) {
            final List<String> vectors = check.getFields().stream()
                    .filter(field -> FieldType.DENSE_VECTOR.equals(plan.fieldType(field)))
                    .toList();
            if (!vectors.isEmpty()) {
                throw new SearchException(LogUtil.message(
                        "A nearest neighbour search of {} can't be checked by Stroom, so can't be in an 'or' or a " +
                        "'not' with a condition that the index can only narrow",
                        vectors.stream().map(name -> "'" + name + "'").collect(Collectors.joining(", "))));
            }
            final Set<String> unavailable = getUnavailableFieldNames(elasticIndex, Set.copyOf(check.getFields()));
            if (!unavailable.isEmpty()) {
                throw new SearchException(LogUtil.message(
                        "The index can only narrow the conditions on {}, so Stroom checks each hit, but they have " +
                        "no values to give, as they are disabled or virtual",
                        unavailable.stream().sorted().map(name -> "'" + name + "'").collect(Collectors.joining(", "))));
            }
        }
        return check;
    }

    /// Gives every value of a field of a hit, as Stroom reads it, for the check.
    ///
    /// @param searchHitMap   The fields of the hit.
    /// @param fieldName      The name of the field.
    /// @param dateFieldNames The names of the fields of dates.
    /// @param ipFieldNames   The names of the fields of IP addresses.
    /// @return The values, empty if it has none, or an error for a value that no type can hold, as an
    ///         `unsigned_long` above the largest long, so that the hit's other fields and the batch's other hits
    ///         are kept.
    static List<Val> valuesOf(final Map<String, JsonData> searchHitMap,
                              final String fieldName,
                              final Set<String> dateFieldNames,
                              final Set<String> ipFieldNames) {
        final Object fieldValue;
        try {
            fieldValue = getFieldValue(searchHitMap, fieldName);
        } catch (final IllegalArgumentException e) {
            return List.of(ValErr.create(e.getMessage()));
        }
        if (fieldValue == null) {
            return List.of();
        }
        final Collection<?> values = fieldValue instanceof final Collection<?> collection
                ? collection
                : List.of(fieldValue);
        final List<Val> vals = new ArrayList<>(values.size());
        for (final Object value : values) {
            if (value == null) {
                vals.add(ValNull.INSTANCE);
            } else if (dateFieldNames.contains(fieldName)) {
                vals.add(toDateTime(fieldName, value));
            } else if (ipFieldNames.contains(fieldName)) {
                vals.add(toIp(value));
            } else {
                vals.add(Val.create(value));
            }
        }
        return vals;
    }

    /// Works out which kNN-queried `dense_vector` fields have their hits reranked, from each field's settings.
    /// Package-private for testing.
    ///
    /// @param elasticIndex the index doc, holding the field settings and the fields in the index mapping
    /// @param queryParams  the query, holding the `dense_vector` fields it queries
    /// @return a rerank target for each queried field with a rerank model
    /// @throws IllegalArgumentException if a field's rerank settings are incomplete or refer to a missing field
    List<RerankTarget> createRerankTargets(final ElasticIndexDoc elasticIndex,
                                           final ElasticQueryParams queryParams) {
        final List<RerankTarget> targets = new ArrayList<>();
        for (final String vectorFieldName : queryParams.getKnnFieldQueries().keySet()) {
            final ElasticDenseVectorSettings denseVector = NullSafe.get(
                    elasticIndex.findFieldSettings(vectorFieldName),
                    ElasticIndexFieldSettings::getDenseVector);
            final DenseVectorFieldConfig config = NullSafe.get(denseVector, ElasticDenseVectorSettings::getConfig);
            if (config == null || config.getRerankModelRef() == null) {
                continue;
            }
            final String textFieldName = denseVector.getRerankTextField();
            final String scoreFieldName = denseVector.getRerankScoreField();
            if (NullSafe.isBlankString(textFieldName)) {
                throw new IllegalArgumentException("Rerank text field is not set for dense_vector field '" +
                                                   vectorFieldName + "'");
            }
            if (NullSafe.isBlankString(scoreFieldName)) {
                throw new IllegalArgumentException("Rerank score field name is not set for dense_vector field '" +
                                                   vectorFieldName + "'");
            }
            final boolean textFieldExists = NullSafe.list(elasticIndex.getFields())
                    .stream()
                    .anyMatch(field -> field.getFldName().equals(textFieldName));
            if (!textFieldExists) {
                throw new IllegalArgumentException("Text field `" + textFieldName + "` for rerank scoring " +
                                                   "was not found");
            }
            final OpenAIModelDoc rerankModel = openAIModelStore.readDocument(config.getRerankModelRef());
            if (rerankModel == null) {
                throw new IllegalArgumentException("Rerank model for dense_vector field '" + vectorFieldName +
                                                   "' was not found");
            }
            targets.add(new RerankTarget(
                    vectorFieldName,
                    textFieldName,
                    scoreFieldName,
                    rerankModel,
                    Objects.requireNonNullElse(config.getRerankScoreMinimum(), 0F),
                    config.getRerankBatchSize()));
        }
        return targets;
    }

    /// Leaves out the rerank targets whose `dense_vector` field the query searches for more than
    /// [#MAX_RERANK_TEXTS] texts, warning the user about each. Each text costs a call to the rerank
    /// model for every batch of hits, so such a field is not reranked, and the hits its vector search
    /// found are not cut off by the rerank score minimum. Package-private for testing.
    ///
    /// @param rerankTargets the rerank targets worked out from the field settings
    /// @param queryParams   the query, holding the texts each `dense_vector` field is searched for
    /// @param errorConsumer receives a warning for each target left out
    /// @return the rerank targets whose field is searched for at most [#MAX_RERANK_TEXTS] texts
    static List<RerankTarget> leaveOutTargetsWithTooManyTexts(final List<RerankTarget> rerankTargets,
                                                              final ElasticQueryParams queryParams,
                                                              final ErrorConsumer errorConsumer) {
        final List<RerankTarget> targets = new ArrayList<>();
        for (final RerankTarget target : rerankTargets) {
            final int textCount = NullSafe.size(queryParams.getKnnFieldQueries().get(target.vectorField()));
            if (textCount > MAX_RERANK_TEXTS) {
                errorConsumer.add(Severity.WARNING, () ->
                        "Field '" + target.scoreField() + "' will not be scored because the query has "
                        + textCount + " texts for vector field '" + target.vectorField()
                        + "', and each needs a call to the rerank model for every batch of hits. "
                        + "At most " + MAX_RERANK_TEXTS + " can be reranked.");
            } else {
                targets.add(target);
            }
        }
        return targets;
    }

    /// Leaves out the rerank targets whose score field an earlier target in the list already fills,
    /// warning the user about each. Two fields filling one score field would mix their scores, so only
    /// the first is reranked, and the hits the vector search of a field left out found are not cut off
    /// by the rerank score minimum. Package-private for testing.
    ///
    /// @param rerankTargets the rerank targets, in query order
    /// @param errorConsumer receives a warning for each target left out
    /// @return the rerank targets that each fill a score field of their own
    static List<RerankTarget> leaveOutTargetsSharingScoreField(final List<RerankTarget> rerankTargets,
                                                               final ErrorConsumer errorConsumer) {
        final Map<String, String> scoreFieldToVectorField = new HashMap<>();
        final List<RerankTarget> targets = new ArrayList<>();
        for (final RerankTarget target : rerankTargets) {
            final String rerankedVectorField = scoreFieldToVectorField.putIfAbsent(
                    target.scoreField(),
                    target.vectorField());
            if (rerankedVectorField != null) {
                errorConsumer.add(Severity.WARNING, () ->
                        "Vector field '" + target.vectorField() + "' will not be reranked because its "
                        + "score field '" + target.scoreField() + "' is already used by vector field '"
                        + rerankedVectorField + "'. Every hit's '" + target.scoreField() + "' is its "
                        + "relevance to the texts searched for in '" + rerankedVectorField + "'.");
            } else {
                targets.add(target);
            }
        }
        return targets;
    }

    private CompletableFuture<Void> executeSearch(final TaskContext parentContext,
                                                  final ElasticIndexDoc elasticIndex,
                                                  final List<RerankTarget> rerankTargets,
                                                  final Set<String> leftOutVectorFields,
                                                  final ElasticQueryParams queryParams,
                                                  final Highlight highlightBuilder,
                                                  final Coprocessors coprocessors,
                                                  final ResultStore resultStore,
                                                  final ValuesConsumer valuesConsumer,
                                                  final ErrorConsumer errorConsumer,
                                                  final AtomicLong hitCount,
                                                  final ElasticConnectionConfig connectionConfig,
                                                  final Set<String> rerankFailureReported) {

        @SuppressWarnings("unchecked")
        final CompletableFuture<Void>[] futures = new CompletableFuture[elasticIndex.getSearchSlices()];
        final Executor executor = executorProvider.get(SCROLL_REQUEST_THREAD_POOL);

        try {
            elasticClientCache.context(connectionConfig, elasticClient -> {
                for (int i = 0; i < elasticIndex.getSearchSlices(); i++) {
                    final int slice = i;
                    final Runnable runnable = taskContextFactory.childContext(
                            parentContext,
                            "Elasticsearch Search Scroll Slice",
                            TerminateHandlerFactory.NOOP_FACTORY,
                            taskContext -> searchSlice(
                                    elasticIndex,
                                    rerankTargets,
                                    leftOutVectorFields,
                                    queryParams,
                                    highlightBuilder,
                                    coprocessors,
                                    resultStore,
                                    valuesConsumer,
                                    errorConsumer,
                                    hitCount,
                                    elasticClient,
                                    slice,
                                    taskContext,
                                    rerankFailureReported
                            ));

                    futures[i] = CompletableFuture.runAsync(runnable, executor);
                }
            });
        } catch (final UncheckedInterruptedException e) {
            throw e;
        } catch (final RuntimeException e) {
            error(errorConsumer, e);
        }

        return CompletableFuture.allOf(futures);
    }

    /// Runs a scrolling search for a single slice of the index, passing each batch of hits to the values
    /// consumer until the results are exhausted or the task is terminated. Package-private for testing.
    ///
    /// Errors are passed to `errorConsumer` rather than thrown.
    void searchSlice(final ElasticIndexDoc elasticIndex,
                     final List<RerankTarget> rerankTargets,
                     final Set<String> leftOutVectorFields,
                     final ElasticQueryParams queryParams,
                     final Highlight highlightBuilder,
                     final Coprocessors coprocessors,
                     final ResultStore resultStore,
                     final ValuesConsumer valuesConsumer,
                     final ErrorConsumer errorConsumer,
                     final AtomicLong hitCount,
                     final ElasticsearchClient elasticClient,
                     final int slice,
                     final TaskContext taskContext,
                     final Set<String> rerankFailureReported) {
        try {
            final long scrollSeconds = elasticSearchConfigProvider.get().getScrollDuration().getDuration().getSeconds();
            final Time scrollTime = Time.of(t -> t.time(String.format("%ds", scrollSeconds)));
            final SearchRequest.Builder searchRequestBuilder = new SearchRequest.Builder()
                    .index(elasticIndex.getIndexName())
                    .query(queryParams.getQuery())
                    .size(elasticIndex.getSearchScrollSize())
                    .scroll(scrollTime)
                    .source(SourceConfig.of(sc -> sc
                            .fetch(false)
                    ));

            // Number of slices needs to be > 1 else an exception is raised
            if (elasticIndex.getSearchSlices() > 1) {
                searchRequestBuilder.slice(SlicedScroll.of(s -> s
                        .id(String.valueOf(slice))
                        .max(elasticIndex.getSearchSlices())
                ));
            }

            // Add highlights
            if (elasticSearchConfigProvider.get().getHighlight()) {
                searchRequestBuilder.highlight(highlightBuilder);
            }

            final FieldIndex fieldIndex = coprocessors.getFieldIndex();
            final Set<String> fieldNames = new HashSet<>(Arrays.stream(fieldIndex.getFields()).toList());

            // Disabled and virtual fields have no values to return, so leave them out of the request
            final Set<String> unavailableFieldNames = getUnavailableFieldNames(elasticIndex, fieldNames);
            if (!unavailableFieldNames.isEmpty()) {
                fieldNames.removeAll(unavailableFieldNames);
                if (slice == 0 && errorConsumer != null) {
                    errorConsumer.add(Severity.WARNING, () -> LogUtil.message(
                            "No values are returned for these fields, as they are disabled or virtual: {}",
                            String.join(", ", new TreeSet<>(unavailableFieldNames))));
                }
            }

            // The fields of Stroom's check of each hit, which was refused if any of them has no values.
            if (queryParams.getCheck() != null) {
                fieldNames.addAll(queryParams.getCheck().getFields());
            }

            // Insert fields representing the rerank score, if enabled.
            // Limit the returned fields to what the values consumers require, plus any knn query text fields.
            // These need to be added, as the original text field values are needed for computing relevance scores.
            final Set<String> rerankScoreFieldNames = new HashSet<>();
            for (final RerankTarget target : rerankTargets) {
                if (target.scoreMinimum() > 0F && !fieldNames.contains(target.scoreField())) {
                    throw new UnsupportedOperationException(
                            "Missing rerank score field '" + target.scoreField() + "' in values consumer. " +
                            "Either add the field or remove the rerank score minimum in the settings of " +
                            "field '" + target.vectorField() + "'.");
                }
                fieldNames.add(target.textField());
                fieldIndex.create(target.scoreField());
                rerankScoreFieldNames.add(target.scoreField());
            }

            // Dates are asked for as milliseconds since the epoch, whatever the format of the mapping, so that
            // they can be given as datetimes.
            final ElasticHitValues hitValues = ElasticHitValues.of(elasticIndex, fieldIndex, queryParams,
                    errorConsumer);
            final Set<String> dateFieldNames = hitValues.getDateFieldNames();

            // Elasticsearch's fields hold only the leaves of an object, so a JSON field comes from the source,
            // which is cut to just those fields.
            final List<String> jsonFieldNames = fieldNames.stream()
                    .filter(hitValues::isJson)
                    .sorted()
                    .toList();
            if (!jsonFieldNames.isEmpty()) {
                fieldNames.removeAll(jsonFieldNames);
                searchRequestBuilder.source(SourceConfig.of(sc -> sc
                        .filter(f -> f.includes(jsonFieldNames))));
            }
            searchRequestBuilder.fields(fieldNames.stream().toList().stream()
                    .map(fieldName -> dateFieldNames.contains(fieldName)
                            ? FieldAndFormat.of(f -> f.field(fieldName).format(EPOCH_MILLIS))
                            : FieldAndFormat.of(f -> f.field(fieldName)))
                    .toList()
            );

            final SearchResponse<ObjectNode> searchResponse = elasticClient.search(
                    searchRequestBuilder.build(),
                    ObjectNode.class);
            // Elasticsearch may give a new scroll id with each response, and only the latest is valid.
            String scrollId = searchResponse.scrollId();
            try {
                // Retrieve the initial result batch
                List<Hit<ObjectNode>> searchHits = searchResponse.hits().hits();
                long totalHitCount = 0L;

                // Continue requesting results until we have all results
                while (!taskContext.isTerminated() && !searchHits.isEmpty()) {
                    totalHitCount += searchHits.size();
                    processResultBatch(fieldIndex, hitValues, rerankTargets, leftOutVectorFields, queryParams,
                            resultStore, valuesConsumer, errorConsumer, hitCount, searchHits,
                            rerankFailureReported);

                    final long totalHits = totalHitCount;
                    taskContext.info(() -> LogUtil.message("Processed {} hits", totalHits));

                    final String currentScrollId = scrollId;
                    final ScrollResponse<ObjectNode> scrollResponse = elasticClient.scroll(s -> s
                                    .scrollId(currentScrollId)
                                    .scroll(scrollTime),
                            ObjectNode.class
                    );

                    if (scrollResponse.scrollId() != null) {
                        scrollId = scrollResponse.scrollId();
                    }
                    searchHits = scrollResponse.hits().hits();
                }

                LOGGER.info("Search completed for index doc {}, {} hits returned", elasticIndex.getName(),
                        totalHitCount);
            } finally {
                // Close the scroll context however the slice ends, including when the search is stopped,
                // or it holds resources on the cluster until the scroll time runs out.
                clearScrollQuietly(elasticClient, scrollId);
            }
        } catch (final UncheckedInterruptedException e) {
            throw e;
        } catch (final TaskTerminatedException e) {
            // The search was stopped, which is not an error.
            LOGGER.debug("Search slice stopped");
        } catch (final IOException | RuntimeException e) {
            if (Thread.currentThread().isInterrupted()) {
                // The search was stopped, and the exception is how the client noticed.
                LOGGER.debug(() -> LogUtil.message("Search slice stopped: {}", e.getMessage()));
                return;
            }
            error(errorConsumer, e);

            // Record any inner exceptions from Elasticsearch
            for (final Throwable ex : e.getSuppressed()) {
                error(errorConsumer, ex);
            }
        }
    }

    /// Finds the requested fields that have no values to return: mapped fields that are disabled, and virtual fields,
    /// which can only be queried. Package-private for testing.
    ///
    /// @param elasticIndex the index doc, holding the field settings and the fields in the index mapping
    /// @param fieldNames   the names of the fields whose values are requested
    /// @return the names of the requested fields that have no values to return
    static Set<String> getUnavailableFieldNames(final ElasticIndexDoc elasticIndex, final Set<String> fieldNames) {
        final Map<String, ElasticIndexField> mappedFields = new HashMap<>();
        NullSafe.list(elasticIndex.getFields()).forEach(field -> mappedFields.put(field.getFldName(), field));

        final Set<String> unavailable = new HashSet<>();
        for (final String fieldName : fieldNames) {
            final ElasticIndexField mappedField = mappedFields.get(fieldName);
            if (mappedField != null) {
                if (!ElasticSearchProvider.isFieldEnabled(elasticIndex, mappedField)) {
                    unavailable.add(fieldName);
                }
            } else {
                final ElasticIndexFieldSettings settings = elasticIndex.findFieldSettings(fieldName);
                if (settings != null && (settings.isVirtual() || !settings.isEnabled())) {
                    unavailable.add(fieldName);
                }
            }
        }
        return unavailable;
    }

    /// Asks the cluster to close a scroll context, without failing if it cannot. If the thread was
    /// interrupted, as it is when the search is stopped, the interrupt is set aside for the call, so the
    /// call is still made, and set again afterwards.
    ///
    /// @param elasticClient The client to send the request with.
    /// @param scrollId The scroll context to close, or `null` to do nothing.
    static void clearScrollQuietly(final ElasticsearchClient elasticClient,
                                   final String scrollId) {
        if (scrollId == null) {
            return;
        }
        final boolean interrupted = Thread.interrupted();
        try {
            elasticClient.clearScroll(s -> s.scrollId(scrollId));
        } catch (final IOException | RuntimeException e) {
            // The scroll context expires on its own, so this is not worth telling the user about.
            LOGGER.debug(() -> LogUtil.message("Unable to clear scroll: {}", e.getMessage()), e);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Receive a batch of search hits and send each one to the values consumer
     */
    void processResultBatch(final FieldIndex fieldIndex,
                            final ElasticHitValues hitValues,
                            final List<RerankTarget> rerankTargets,
                            final Set<String> leftOutVectorFields,
                            final ElasticQueryParams queryParams,
                            final ResultStore resultStore,
                            final ValuesConsumer valuesConsumer,
                            final ErrorConsumer errorConsumer,
                            final AtomicLong hitCount,
                            final List<Hit<ObjectNode>> searchHits,
                            final Set<String> rerankFailureReported) {
        try {
            // Map rerank fields to document IDs to relevance scores, to determine whether each reranked hit
            // meets the relevance score threshold.
            final Map<String, Map<String, Double>> fieldToDocIdScores = new HashMap<>();
            // The scores of each reranked vector field, to decide which hits the score minimum cuts.
            final Map<String, FieldScores> vectorFieldScores = new HashMap<>();
            final boolean performRerank = !rerankTargets.isEmpty() && !queryParams.getKnnFieldQueries().isEmpty();
            if (performRerank) {
                for (final RerankTarget target : rerankTargets) {
                    final Map<String, Double> docIdToScoreMap = fieldToDocIdScores
                            .computeIfAbsent(target.scoreField(), k -> new HashMap<>());
                    final ScoringOutcome outcome = rerankForField(target, queryParams, searchHits, docIdToScoreMap);
                    vectorFieldScores.put(target.vectorField(),
                            new FieldScores(docIdToScoreMap, outcome.notScoredDocIds()));
                    if (outcome.firstProblem() != null && rerankFailureReported.add(target.scoreField())) {
                        // Later failures are logged at debug, or a model that is down would fill the log.
                        LOGGER.warn(() -> LogUtil.message("Rerank call to model '{}' for field '{}' failed: {}",
                                target.model().getName(), target.scoreField(), outcome.firstProblem()));
                        errorConsumer.add(Severity.WARNING, () ->
                                "Field '" + target.scoreField() + "': some hits have no rerank score because "
                                + "the rerank model '" + target.model().getName() + "' failed. They are kept, "
                                + "whatever the rerank score minimum. First problem: " + outcome.firstProblem());
                    }
                }
            }

            for (final Hit<ObjectNode> searchHit : searchHits) {
                if (performRerank && isCutByScoreMinimum(searchHit.id(),
                        NullSafe.map(searchHit.matchedQueries()).keySet(),
                        vectorFieldScores,
                        leftOutVectorFields)) {
                    continue;
                }

                hitCount.incrementAndGet();

                // Only the hits that pass Stroom's check of what the index narrowed go on.
                final WhereCheck check = queryParams.getCheck();
                if (check != null) {
                    final Outcome outcome = check.testAny(field -> hitValues.valuesOf(searchHit.fields(), field));
                    if (outcome == Outcome.LEFT_OUT) {
                        continue;
                    } else if (outcome == Outcome.NOT_CHECKED) {
                        queryParams.countNotChecked("Hit " + searchHit.id());
                    }
                }

                // Add highlights
                if (elasticSearchConfigProvider.get().getHighlight()) {
                    for (final List<String> highlightField : searchHit.highlight().values()) {
                        resultStore.addHighlights(Set.copyOf(highlightField));
                    }
                }

                final Map<String, JsonData> mapSearchHit = searchHit.fields();
                // The source holds only the JSON fields the search asked for, if it asked for any
                final ObjectNode source = searchHit.source();
                Val[] values = null;
                for (final String fieldName : fieldIndex.getFields()) {
                    final Integer insertAt = fieldIndex.getPos(fieldName);

                    final Val value;
                    if (fieldToDocIdScores.containsKey(fieldName)) {
                        // If this is a rerank score field, obtain the score from the rerank content map and insert
                        // into the values returned to the consumer.
                        final Double score = fieldToDocIdScores.get(fieldName).get(searchHit.id());
                        value = score == null
                                ? null
                                : Val.create(score);
                    } else if (hitValues.isJson(fieldName)) {
                        value = ElasticHitValues.jsonOf(source, fieldName);
                    } else {
                        // A field with many values, including those gathered from across nested objects, is a
                        // list if it can have many, and else its first value.
                        value = hitValues.valueOf(mapSearchHit, fieldName);
                    }

                    if (value != null) {
                        if (values == null) {
                            values = new Val[fieldIndex.size()];
                        }
                        values[insertAt] = value;
                    }
                }

                if (values != null) {
                    valuesConsumer.accept(Val.of(values));
                }
            }
        } catch (final TaskTerminatedException | UncheckedInterruptedException e) {
            throw e;
        } catch (final RuntimeException e) {
            if (Thread.currentThread().isInterrupted()) {
                throw e;
            }
            error(errorConsumer, e);
        }
    }

    /// Gives the names of the fields of the index that hold dates.
    ///
    /// @param elasticIndex the index doc, holding the fields in the index mapping
    /// @return the names of the date fields
    static Set<String> getDateFieldNames(final ElasticIndexDoc elasticIndex) {
        return NullSafe.list(elasticIndex.getFields())
                .stream()
                .filter(field -> FieldType.DATE.equals(field.getFldType()))
                .map(ElasticIndexField::getFldName)
                .collect(Collectors.toSet());
    }

    /// Gives the names of the fields of the index that hold IP addresses.
    ///
    /// @param elasticIndex the index doc, holding the fields in the index mapping
    /// @return the names of the IP address fields
    static Set<String> getIpFieldNames(final ElasticIndexDoc elasticIndex) {
        return NullSafe.list(elasticIndex.getFields())
                .stream()
                .filter(field -> FieldType.IPV4_ADDRESS.equals(field.getFldType()))
                .map(ElasticIndexField::getFldName)
                .collect(Collectors.toSet());
    }

    /// Makes an IP address of the text that Elasticsearch gives for one, IPv4 or IPv6.
    ///
    /// @param value the value that Elasticsearch gives
    /// @return the address, or null if it can't be read as one, as search extraction gives it
    static Val toIp(final Object value) {
        final String text = value.toString();
        return NullSafe.getOrElse(TextReader.readIp(text), ValIp::create, ValNull.INSTANCE);
    }

    /// Makes a datetime of a date that Elasticsearch gives in milliseconds since the epoch. A `date_nanos` field
    /// gives a fraction of a millisecond, as in `1704067200000.123456`.
    ///
    /// @param fieldName the name of the field, for the error
    /// @param value     the value that Elasticsearch gives, text or a number
    /// @return the datetime, or an error if the value is not a number of milliseconds
    static Val toDateTime(final String fieldName, final Object value) {
        try {
            final BigDecimal millis = new BigDecimal(value.toString());
            final BigDecimal whole = millis.setScale(0, RoundingMode.FLOOR);
            final int nanoOfMilli = millis.subtract(whole).movePointRight(6).intValue();
            return ValDateTime.ofStored(whole.longValueExact(), nanoOfMilli);
        } catch (final NumberFormatException | ArithmeticException e) {
            return ValErr.create(LogUtil.message("The value '{}' of date field '{}' is not a number of milliseconds",
                    value, fieldName));
        }
    }

    /**
     * Uses the configured LLM to generate relevance scores for the specified dense_vector field, against the user's
     * query.
     */
    private ScoringOutcome rerankForField(final RerankTarget target,
                                          final ElasticQueryParams queryParams,
                                          final List<Hit<ObjectNode>> searchHits,
                                          final Map<String, Double> docIdToScoreMap) {
        final Set<String> knnQueryTerms = queryParams.getKnnFieldQueries().get(target.vectorField());
        if (knnQueryTerms == null) {
            return new ScoringOutcome(Set.of(), null);
        }
        // Send the hits to the rerank model in batches of at most the configured size
        final int batchSize = target.batchSize() > 0
                ? target.batchSize()
                : searchHits.size();
        final Set<String> notScoredDocIds = new HashSet<>();
        String firstProblem = null;
        for (int from = 0; from < searchHits.size(); from += batchSize) {
            final List<Hit<ObjectNode>> batch = searchHits.subList(from, Math.min(from + batchSize, searchHits.size()));
            final ScoringOutcome outcome = rerankBatch(target, knnQueryTerms, batch, docIdToScoreMap);
            notScoredDocIds.addAll(outcome.notScoredDocIds());
            if (firstProblem == null) {
                firstProblem = outcome.firstProblem();
            }
        }
        return new ScoringOutcome(notScoredDocIds, firstProblem);
    }

    private ScoringOutcome rerankBatch(final RerankTarget target,
                                       final Set<String> knnQueryTerms,
                                       final List<Hit<ObjectNode>> searchHits,
                                       final Map<String, Double> docIdToScoreMap) {
        final OpenAIModelDoc rerankModel = target.model();
        final String textFieldName = target.textField();
        final ScoringModel scoringModel = aiServiceProvider.get().getJinaScoringModel(rerankModel);
        final int maxContextWindowTokens = rerankModel.getMaxContextWindowTokens();
        final ReRankingContentAggregator rerankAggregator = ReRankingContentAggregator.builder()
                .scoringModel(scoringModel)
                .minScore(toMinScore(target.scoreMinimum()))
                .build();

        final List<Content> fieldValues = new ArrayList<>();
        // Hits with no text to rank are not sent for scoring.
        final Set<String> notSentDocIds = new HashSet<>();

        for (final Hit<ObjectNode> searchHit : searchHits) {
            // The reranker source text may itself live inside a nested object, so resolve it using the
            // same nested-aware extraction used for result values rather than a flat map lookup.
            final Object rawFieldValue = getFieldValue(searchHit.fields(), textFieldName);
            if (rawFieldValue == null || searchHit.id() == null) {
                if (searchHit.id() != null) {
                    notSentDocIds.add(searchHit.id());
                }
            } else {
                try {
                    String fieldValue = firstStringValue(rawFieldValue);
                    if (fieldValue == null) {
                        notSentDocIds.add(searchHit.id());
                        continue;
                    }
                    if (maxContextWindowTokens > 0) {
                        // Model context window limit is specified, so truncate the field value to fit
                        final int charLimit = Math.min(fieldValue.length(), maxContextWindowTokens);
                        fieldValue = fieldValue.substring(0, charLimit);
                    }
                    fieldValues.add(Content.from(
                            TextSegment.from(fieldValue, Metadata.from("id", searchHit.id()))));
                } catch (final Exception e) {
                    throw new RuntimeException("Failed to parse value '" + rawFieldValue + "' for field " +
                                               textFieldName, e);
                }
            }
        }

        final ScoringOutcome outcome = scoreAgainstEveryText(rerankAggregator, knnQueryTerms, fieldValues,
                docIdToScoreMap);
        notSentDocIds.addAll(outcome.notScoredDocIds());
        return new ScoringOutcome(notSentDocIds, outcome.firstProblem());
    }

    /// Scores each hit against every text and keeps the hit's highest score. The aggregator scores
    /// one query per call, so each text is a call for each [DenseVectorFieldConfig#MAX_RERANK_BATCH_SIZE]
    /// hits. A hit below the minimum score for every text gets no entry.
    ///
    /// A call that fails does not stop the others, and the scores from the texts that worked are
    /// kept. A hit that was in a failed call and has no score after every call is in the outcome's
    /// `notScoredDocIds`, as the failed call might have scored it. A hit whose calls all worked is
    /// not, even if another call failed.
    ///
    /// @param rerankAggregator Scores the hits against one text.
    /// @param texts            The texts the vector field was searched for.
    /// @param hits             The text of each hit, with its document id in the `id` metadata.
    /// @param docIdToScoreMap  Receives the highest score of each hit that has one, by document id.
    /// @return The hits a failed call left unscored, and the first problem, or `null` if no call
    /// failed.
    static ScoringOutcome scoreAgainstEveryText(final ContentAggregator rerankAggregator,
                                                final Set<String> texts,
                                                final List<Content> hits,
                                                final Map<String, Double> docIdToScoreMap) {
        String firstProblem = null;
        final Set<String> inFailedCall = new HashSet<>();
        final int chunkSize = DenseVectorFieldConfig.MAX_RERANK_BATCH_SIZE;
        for (final String text : texts) {
            for (int start = 0; start < hits.size(); start += chunkSize) {
                final List<Content> chunk = hits.subList(start, Math.min(hits.size(), start + chunkSize));
                final Map<Query, Collection<List<Content>>> queryContentMap = new HashMap<>();
                queryContentMap.put(Query.from(text), List.of(chunk));
                final List<Content> rankedContent;
                try {
                    rankedContent = rerankAggregator.aggregate(queryContentMap);
                } catch (final TaskTerminatedException | UncheckedInterruptedException e) {
                    throw e;
                } catch (final RuntimeException e) {
                    // A stopped search can show up as any exception from the model client.
                    if (Thread.currentThread().isInterrupted()) {
                        throw e;
                    }
                    LOGGER.debug(() -> LogUtil.message("Rerank call failed: {}", e.getMessage()), e);
                    if (firstProblem == null) {
                        firstProblem = Objects.requireNonNullElse(e.getMessage(), e.getClass().getSimpleName());
                    }
                    for (final Content hit : chunk) {
                        NullSafe.consume(hit.textSegment().metadata().getString("id"), inFailedCall::add);
                    }
                    continue;
                }
                for (final Content content : rankedContent) {
                    final Object score = content.metadata().get(ContentMetadata.RERANKED_SCORE);
                    if (score instanceof final Number number) {
                        docIdToScoreMap.merge(content.textSegment().metadata().getString("id"),
                                number.doubleValue(),
                                Math::max);
                    }
                }
            }
        }

        final Set<String> notScoredDocIds = new HashSet<>();
        for (final String docId : inFailedCall) {
            if (!docIdToScoreMap.containsKey(docId)) {
                notScoredDocIds.add(docId);
            }
        }
        return new ScoringOutcome(notScoredDocIds, firstProblem);
    }

    /// Widens a rerank score minimum by its decimal value, so a minimum of 0.8 is 0.8 and not
    /// 0.800000011920929, which would leave out a score of exactly 0.8.
    ///
    /// @param rerankScoreMinimum The minimum saved in the field settings.
    /// @return The minimum as a double with the same decimal value.
    static double toMinScore(final float rerankScoreMinimum) {
        return Double.parseDouble(Float.toString(rerankScoreMinimum));
    }

    /// Decides whether the rerank score minimum removes a hit. Only a hit that a reranked field's
    /// vector search found, that every such field scored, and that scored below the minimum for
    /// every field is removed. So a hit is kept if:
    ///
    /// - it has no id;
    /// - no reranked field's vector search found it, such as a hit matched by a plain term in an OR;
    /// - the vector search of a field that was left out of reranking found it;
    /// - it has a score at or above the minimum for any field;
    /// - a reranked field whose vector search found it did not score it, as the hit has no rerank
    ///   text for that field, or a failed call left it unscored.
    ///
    /// The aggregator leaves out a hit below the minimum, so a scored hit with no score is below it.
    ///
    /// @param docId               The hit's document id.
    /// @param matchedQueryNames   The names of the queries the hit matched.
    /// @param vectorFieldScores   The scores of each reranked vector field, by vector field name.
    /// @param leftOutVectorFields The vector fields left out of reranking.
    /// @return `true` if the hit is removed.
    static boolean isCutByScoreMinimum(final String docId,
                                       final Set<String> matchedQueryNames,
                                       final Map<String, FieldScores> vectorFieldScores,
                                       final Set<String> leftOutVectorFields) {
        if (docId == null) {
            return false;
        }
        for (final String vectorField : leftOutVectorFields) {
            if (matchedQueryNames.contains(SearchExpressionQueryBuilder.getKnnQueryName(vectorField))) {
                return false;
            }
        }
        boolean foundByRerankedField = false;
        for (final Entry<String, FieldScores> entry : vectorFieldScores.entrySet()) {
            final FieldScores fieldScores = entry.getValue();
            if (fieldScores.docIdToScore().containsKey(docId)) {
                return false;
            }
            if (matchedQueryNames.contains(SearchExpressionQueryBuilder.getKnnQueryName(entry.getKey()))) {
                if (fieldScores.notScoredDocIds().contains(docId)) {
                    return false;
                }
                foundByRerankedField = true;
            }
        }
        return foundByRerankedField;
    }

    /**
     * Resolves the value of a field by its full (dot-delimited) path from a single search hit's
     * {@code fields} response.
     * <p>
     * Elasticsearch returns non-nested fields flat, keyed by their full path (e.g.
     * {@code {"user.name": ["Alice"]}}). Fields that live inside a {@code nested} object are instead
     * grouped by the nested object they belong to, with the sub-field keys expressed relative to the
     * nesting path. For a doubly-nested field {@code a.b.c} this looks like:
     * <pre>
     *   {
     *     "a": [
     *       { "b": [ { "c": ["value"] } ] }
     *     ]
     *   }
     * </pre>
     * This method handles both shapes, descending through an arbitrary number of nesting levels and
     * flattening the values collected across sibling nested objects.
     *
     * @return {@code null} if the field is absent, a single native value, or a {@link List} of native
     * values when the field (or the nested objects it spans) yields more than one value.
     * @throws IllegalArgumentException if the field has a whole number value beyond the range of a long,
     *                                  e.g. an `unsigned_long` value above {@link Long#MAX_VALUE}.
     */
    static Object getFieldValue(final Map<String, JsonData> searchHitMap, final String fieldName) {
        try {
            return resolveFieldValue(searchHitMap, fieldName);
        } catch (final ArithmeticException e) {
            throw new IllegalArgumentException(LogUtil.message(
                    "Unable to read the value of field '{}'. {}", fieldName, e.getMessage()), e);
        }
    }

    private static Object resolveFieldValue(final Map<String, JsonData> searchHitMap, final String fieldName) {
        if (fieldName == null || searchHitMap == null || searchHitMap.isEmpty()) {
            return null;
        }

        // Fast path: the field was returned flat (not nested), matching the original behaviour and
        // avoiding any conversion for the common, non-nested case.
        final JsonData directField = searchHitMap.get(fieldName);
        if (directField != null) {
            final List<Object> values = new ArrayList<>();
            addLeafValues(directField.toJson(), values);
            return toFieldResult(values);
        }

        // Nested field: values are grouped under the enclosing nested object(s). Build a JSON view of
        // the top-level fields and descend, splitting the path at each nested boundary.
        final Map<String, JsonValue> fields = new HashMap<>(searchHitMap.size());
        searchHitMap.forEach((key, data) -> fields.put(key, data.toJson()));

        final List<Object> values = new ArrayList<>();
        collectFieldValues(fields, fieldName, values);
        return toFieldResult(values);
    }

    /**
     * Recursively collects the native values for {@code fieldPath} from a map of fields that is either
     * the top-level hit fields or the contents of a single nested object.
     */
    static void collectFieldValues(final Map<String, JsonValue> fields,
                                   final String fieldPath,
                                   final List<Object> out) {
        if (fields == null || fieldPath == null) {
            return;
        }

        // The field may be present directly at this level, either because it is a plain (non-nested)
        // sub-field or because we have reached the leaf of a nested path.
        final JsonValue direct = fields.get(fieldPath);
        if (direct != null) {
            addLeafValues(direct, out);
            return;
        }

        // Otherwise the field is grouped inside a nested object. Find the longest ancestor path that is
        // present as an array of objects, then recurse into each object with the remaining relative path.
        final int splitAt = findNestedSplit(fields, fieldPath);
        if (splitAt < 0) {
            return;
        }

        final String nestedPath = fieldPath.substring(0, splitAt);
        final String remainder = fieldPath.substring(splitAt + 1);
        final JsonValue container = fields.get(nestedPath);
        for (final JsonValue element : container.asJsonArray()) {
            if (element.getValueType() == JsonValue.ValueType.OBJECT) {
                // A JsonObject is a Map<String, JsonValue>, so it can be descended into directly.
                final JsonObject nestedObject = element.asJsonObject();
                collectFieldValues(nestedObject, remainder, out);
            }
        }
    }

    /**
     * Finds the index of the {@code '.'} at which {@code fieldPath} should be split into a nested
     * container path and a relative remainder. Prefixes are tested longest-first so that nested
     * containers whose relative name spans plain-object segments (e.g. {@code b.c}) are preferred over
     * shorter matches.
     *
     * @return the split index, or {@code -1} if no nested container prefix is present
     */
    static int findNestedSplit(final Map<String, JsonValue> fields, final String fieldPath) {
        int idx = fieldPath.lastIndexOf(FIELD_PATH_SEPARATOR);
        while (idx > 0) {
            final String prefix = fieldPath.substring(0, idx);
            if (isArrayOfObjects(fields.get(prefix))) {
                return idx;
            }
            idx = fieldPath.lastIndexOf(FIELD_PATH_SEPARATOR, idx - 1);
        }
        return -1;
    }

    /**
     * @return true if the value is a non-empty array containing at least one object (the shape used by
     * Elasticsearch to group the values of a {@code nested} field).
     */
    private static boolean isArrayOfObjects(final JsonValue value) {
        if (value == null || value.getValueType() != JsonValue.ValueType.ARRAY) {
            return false;
        }
        return value.asJsonArray().stream()
                .anyMatch(element -> element.getValueType() == JsonValue.ValueType.OBJECT);
    }

    /**
     * Adds the native representation of a leaf field's value(s) to {@code out}. Elasticsearch always
     * returns field values as an array, but this also tolerates a bare scalar defensively.
     */
    private static void addLeafValues(final JsonValue value, final List<Object> out) {
        if (value == null) {
            return;
        }

        if (value.getValueType() == JsonValue.ValueType.ARRAY) {
            for (final JsonValue element : value.asJsonArray()) {
                final Object nativeValue = jsonValueToNative(element);
                if (nativeValue != null) {
                    out.add(nativeValue);
                }
            }
        } else {
            final Object nativeValue = jsonValueToNative(value);
            if (nativeValue != null) {
                out.add(nativeValue);
            }
        }
    }

    /**
     * Collapses the collected values into the shape expected by the caller: {@code null} for no values,
     * the single value, or the list itself for multiple values.
     */
    private static Object toFieldResult(final List<Object> values) {
        if (values.isEmpty()) {
            return null;
        } else if (values.size() == 1) {
            return values.getFirst();
        } else {
            return values;
        }
    }

    /**
     * Returns the first value of a resolved field as a String, whether the field yielded a single value
     * or a list of values.
     */
    static String firstStringValue(final Object fieldValue) {
        if (fieldValue == null) {
            return null;
        }
        if (fieldValue instanceof final Collection<?> collection) {
            return collection.isEmpty()
                    ? null
                    : String.valueOf(collection.iterator().next());
        }
        return String.valueOf(fieldValue);
    }

    /// Package-private for testing.
    ///
    /// @param jsonValue The JSON value to convert.
    /// @return The native Java representation of `jsonValue`, i.e. a `Boolean`, `Long`, `Double` or
    /// `String`, or `null` for a JSON null.
    /// @throws ArithmeticException if `jsonValue` is a whole number beyond the range of a long.
    static Object jsonValueToNative(final JsonValue jsonValue) {
        if (jsonValue == null) {
            return null;
        }

        switch (jsonValue.getValueType()) {
            case NULL:
                return null;
            case FALSE:
                return false;
            case TRUE:
                return true;
            case NUMBER:
                final JsonNumber jsonNumber = (JsonNumber) jsonValue;
                if (jsonNumber.isIntegral()) {
                    return toLongExact(jsonNumber);
                } else {
                    return jsonNumber.doubleValue();
                }
            case STRING:
                return ((JsonString) jsonValue).getString();
            case OBJECT:
                return jsonValue.asJsonObject().toString();
            default:
                return jsonValue.toString();
        }
    }

    /// An `unsigned_long` field may hold values beyond the range of a long, which no `Val` type can hold, so
    /// reject them rather than silently truncate them as `longValue()` would.
    private static long toLongExact(final JsonNumber jsonNumber) {
        try {
            return jsonNumber.longValueExact();
        } catch (final ArithmeticException e) {
            throw new ArithmeticException(LogUtil.message(
                    "Value {} is outside the range of a long ({} to {}). Elasticsearch unsigned_long values " +
                    "above {} are not supported.",
                    jsonNumber, Long.MIN_VALUE, Long.MAX_VALUE, Long.MAX_VALUE));
        }
    }

    private void error(final ErrorConsumer errorConsumer, final Throwable t) {
        if (!(t instanceof UncheckedInterruptedException)) {
            if (errorConsumer == null) {
                LOGGER.error(t::getMessage, t);
            } else {
                errorConsumer.add(t);
            }
        }
    }

    /// A `dense_vector` field queried by kNN whose hits are reranked.
    ///
    /// @param vectorField  the full name of the `dense_vector` field
    /// @param textField    the text field whose values are sent to the rerank model
    /// @param scoreField   the name of the output field holding each hit's rerank score
    /// @param model        the rerank model
    /// @param scoreMinimum hits scoring below this are dropped
    /// @param batchSize    the most hits sent to the rerank model in one call; 0 or less sends them all at once
    record RerankTarget(String vectorField,
                        String textField,
                        String scoreField,
                        OpenAIModelDoc model,
                        float scoreMinimum,
                        int batchSize) {

    }

    /// What came of scoring the hits for one field.
    ///
    /// @param notScoredDocIds The hits that were not sent for scoring, as they have no rerank text,
    ///                        or that a failed call left unscored.
    /// @param firstProblem    What went wrong with the first failed call, or `null` if none failed.
    record ScoringOutcome(Set<String> notScoredDocIds,
                          String firstProblem) {

    }

    /// The scores one reranked vector field gave a page of hits.
    ///
    /// @param docIdToScore    The scores at or above the minimum, by document id.
    /// @param notScoredDocIds The hits that were not sent for scoring, as they have no rerank text,
    ///                        or that a failed call left unscored.
    record FieldScores(Map<String, Double> docIdToScore,
                       Set<String> notScoredDocIds) {

    }
}
