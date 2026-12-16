/*
 * Copyright 2016-2025 Crown Copyright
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
import stroom.docref.DocRef;
import stroom.openai.shared.OpenAIModelDoc;
import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.api.datasource.FieldType;
import stroom.query.common.v2.Coprocessors;
import stroom.query.common.v2.ResultStore;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValString;
import stroom.query.language.functions.ValuesConsumer;
import stroom.query.language.functions.ref.ErrorConsumer;
import stroom.search.elastic.ElasticClientCache;
import stroom.search.elastic.ElasticClusterStore;
import stroom.search.elastic.shared.ElasticClusterDoc;
import stroom.search.elastic.shared.ElasticConnectionConfig;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.search.elastic.shared.ElasticIndexField;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public class ElasticSearchTaskHandler {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ElasticSearchTaskHandler.class);
    private static final Pattern RERANK_VECTOR_FIELD_NAME_PATTERN = Pattern.compile("^(.+)\\.[^.]+$");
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
            final DocRef rerankModelRef = elasticIndex.getRerankModelRef();
            final OpenAIModelDoc rerankModel = rerankModelRef != null
                    ?
                    openAIModelStore.readDocument(rerankModelRef)
                    : null;
            final ElasticConnectionConfig connectionConfig = elasticCluster.getConnection();
            // A failed rerank call is reported once for each score field in the search, not once for
            // each batch. This holds the score fields already reported.
            final Set<String> rerankFailureReported = ConcurrentHashMap.newKeySet();

            final CompletableFuture<Void> searchFuture = executeSearch(
                    taskContext,
                    elasticIndex,
                    rerankModel,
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

    private CompletableFuture<Void> executeSearch(final TaskContext parentContext,
                                                  final ElasticIndexDoc elasticIndex,
                                                  final OpenAIModelDoc rerankModel,
                                                  final ElasticQueryParams queryParams,
                                                  final Highlight highlightBuilder,
                                                  final Coprocessors coprocessors,
                                                  final ResultStore resultStore,
                                                  final ValuesConsumer valuesConsumer,
                                                  final ErrorConsumer errorConsumer,
                                                  final AtomicLong hitCount,
                                                  final ElasticConnectionConfig connectionConfig,
                                                  final Set<String> rerankFailureReported) {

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
                                    rerankModel,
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

    private void searchSlice(final ElasticIndexDoc elasticIndex,
                             final OpenAIModelDoc rerankModel,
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

            // Insert fields representing the rerank score, if enabled. Each score field maps to the
            // vector field it scores.
            final RerankPlan rerankPlan = rerankModel != null
                    ? planRerank(queryParams.getKnnFieldQueries(),
                    elasticIndex.getRerankTextFieldSuffix(),
                    elasticIndex.getRerankScoreFieldSuffix(),
                    errorConsumer)
                    : new RerankPlan(Map.of(), Set.of());
            final Map<String, String> rerankTargets = rerankPlan.rerankTargets();
            final Set<String> leftOutVectorFields = rerankPlan.leftOutVectorFields();
            // Limit the returned fields to what the values consumers require, plus any knn query text fields.
            // These need to be added, as the original text field values are needed for computing relevance scores.
            for (final Entry<String, String> target : rerankTargets.entrySet()) {
                final String scoreFieldName = target.getKey();
                if (Objects.requireNonNullElse(elasticIndex.getRerankScoreMinimum(), 0F) > 0F &&
                    !fieldNames.contains(scoreFieldName)) {
                    throw new UnsupportedOperationException(
                            "Missing rerank score field '" + scoreFieldName + "' in values consumer. " +
                            "Either add the field or remove the rerank score cutoff in index settings.");
                }
                fieldNames.add(getSuffixedFieldName(target.getValue(), elasticIndex.getRerankTextFieldSuffix()));
                fieldIndex.create(scoreFieldName);
            }

            searchRequestBuilder.fields(fieldNames.stream().toList().stream()
                    .map(fieldName -> FieldAndFormat.of(f -> f.field(fieldName)))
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
                    processResultBatch(fieldIndex, rerankTargets, leftOutVectorFields, elasticIndex, queryParams,
                            rerankModel, resultStore, valuesConsumer, errorConsumer, hitCount, searchHits,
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
    private void processResultBatch(final FieldIndex fieldIndex,
                                    final Map<String, String> rerankTargets,
                                    final Set<String> leftOutVectorFields,
                                    final ElasticIndexDoc elasticIndex,
                                    final ElasticQueryParams queryParams,
                                    final OpenAIModelDoc rerankModel,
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
            final boolean performRerank = rerankModel != null && !rerankTargets.isEmpty();
            if (performRerank) {
                for (final Entry<String, String> target : rerankTargets.entrySet()) {
                    final String fieldName = target.getKey();
                    final Map<String, Double> docIdToScoreMap = fieldToDocIdScores
                            .computeIfAbsent(fieldName, k -> new HashMap<>());
                    final ScoringOutcome outcome = rerankSearchHits(elasticIndex, queryParams, rerankModel,
                            searchHits, target.getValue(), docIdToScoreMap);
                    vectorFieldScores.put(target.getValue(),
                            new FieldScores(docIdToScoreMap, outcome.notScoredDocIds()));
                    if (outcome.firstProblem() != null && rerankFailureReported.add(fieldName)) {
                        // Later failures are logged at debug, or a model that is down would fill the log.
                        LOGGER.warn(() -> LogUtil.message("Rerank call to model '{}' for field '{}' failed: {}",
                                rerankModel.getName(), fieldName, outcome.firstProblem()));
                        errorConsumer.add(Severity.WARNING, () ->
                                "Field '" + fieldName + "': some hits have no rerank score because the rerank "
                                + "model '" + rerankModel.getName() + "' failed. They are kept, whatever the "
                                + "rerank score minimum. First problem: " + outcome.firstProblem());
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

                // Add highlights
                if (elasticSearchConfigProvider.get().getHighlight()) {
                    for (final List<String> highlightField : searchHit.highlight().values()) {
                        resultStore.addHighlights(Set.copyOf(highlightField));
                    }
                }

                final Map<String, JsonData> mapSearchHit = searchHit.fields();
                Val[] values = null;
                for (final String fieldName : fieldIndex.getFields()) {
                    final Integer insertAt = fieldIndex.getPos(fieldName);

                    final Object fieldValue;
                    if (rerankTargets.containsKey(fieldName)) {
                        // If this is a rerank score field, obtain the score from the rerank content map and insert
                        // into the values returned to the consumer.
                        fieldValue = fieldToDocIdScores.get(fieldName).get(searchHit.id());
                    } else {
                        fieldValue = getFieldValue(mapSearchHit, fieldName);
                    }

                    if (fieldValue != null) {
                        if (values == null) {
                            values = new Val[fieldIndex.size()];
                        }

                        if (fieldValue instanceof final Collection<?> collectionValue) {
                            // Multivalued fields (including values gathered from across nested objects) are
                            // flattened to a single, comma-delimited string.
                            values[insertAt] = ValString.create(collectionValue.stream()
                                    .map(Object::toString)
                                    .collect(Collectors.joining(", ")));
                        } else {
                            values[insertAt] = Val.create(fieldValue);
                        }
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

    /// Decides which vector fields are reranked, and which score field each fills. A vector field is
    /// left out if the query has more than [#MAX_RERANK_TEXTS] texts for it, as each costs a model call
    /// for every batch of hits, or if an earlier vector field in the same object already fills its
    /// score field, or if it is not inside an object, so it has no score field beside it. The user is
    /// warned about each field left out. The hits a left out field's vector search found are not cut
    /// off by the rerank score minimum.
    ///
    /// @param knnFieldQueries  The texts the query searches each vector field for, in query order.
    /// @param textFieldSuffix  The suffix that names the text field beside a vector field.
    /// @param scoreFieldSuffix The suffix that names the score field beside a vector field.
    /// @param errorConsumer    Receives a warning for each field left out.
    /// @return The vector field each score field scores, and the vector fields left out.
    static RerankPlan planRerank(final Map<String, Set<String>> knnFieldQueries,
                                 final String textFieldSuffix,
                                 final String scoreFieldSuffix,
                                 final ErrorConsumer errorConsumer) {
        final Map<String, String> rerankTargets = new LinkedHashMap<>();
        final Set<String> leftOutVectorFields = new HashSet<>();
        for (final Entry<String, Set<String>> entry : knnFieldQueries.entrySet()) {
            final String vectorFieldName = entry.getKey();
            final String scoreFieldName = getSuffixedFieldName(vectorFieldName, scoreFieldSuffix);
            final int textCount = entry.getValue().size();
            if (scoreFieldName == null) {
                leftOutVectorFields.add(vectorFieldName);
                errorConsumer.add(Severity.WARNING, () ->
                        "Vector field '" + vectorFieldName + "' will not be reranked because it is not inside "
                        + "an object, so it has no rerank text and score fields beside it.");
            } else if (textCount > MAX_RERANK_TEXTS) {
                leftOutVectorFields.add(vectorFieldName);
                errorConsumer.add(Severity.WARNING, () ->
                        "Field '" + scoreFieldName + "' will not be scored because the query has "
                        + textCount + " texts for vector field '" + vectorFieldName
                        + "', and each needs a call to the rerank model for every batch of hits. "
                        + "At most " + MAX_RERANK_TEXTS + " can be reranked.");
            } else if (rerankTargets.containsKey(scoreFieldName)) {
                leftOutVectorFields.add(vectorFieldName);
                final String rerankedVectorFieldName = rerankTargets.get(scoreFieldName);
                errorConsumer.add(Severity.WARNING, () ->
                        "Vector field '" + vectorFieldName + "' will not be reranked because its "
                        + "score field '" + scoreFieldName + "' is already used by vector field '"
                        + rerankedVectorFieldName + "'. Every hit's '" + scoreFieldName + "' is its "
                        + "relevance to the texts searched for in '" + rerankedVectorFieldName + "'.");
            } else {
                rerankTargets.put(scoreFieldName, vectorFieldName);
            }
        }
        return new RerankPlan(rerankTargets, leftOutVectorFields);
    }

    /// Scores the hits for one vector field, using the text field beside it.
    private ScoringOutcome rerankSearchHits(final ElasticIndexDoc elasticIndex,
                                            final ElasticQueryParams queryParams,
                                            final OpenAIModelDoc rerankModel,
                                            final List<Hit<ObjectNode>> searchHits,
                                            final String vectorFieldName,
                                            final Map<String, Double> docIdToScoreMap) {
        final String textFieldName = getSuffixedFieldName(vectorFieldName,
                elasticIndex.getRerankTextFieldSuffix());
        final boolean textFieldExists = elasticIndex.getFields().stream()
                .anyMatch(f -> f.getFldName().equals(textFieldName));
        if (!textFieldExists) {
            throw new IllegalArgumentException("Text field `" + textFieldName + "` for rerank scoring " +
                                               "was not found");
        }
        return rerankForField(vectorFieldName, textFieldName, elasticIndex, queryParams, rerankModel,
                searchHits, docIdToScoreMap);
    }

    private static String getFieldBaseName(final String fieldName) {
        final Matcher matcher = RERANK_VECTOR_FIELD_NAME_PATTERN.matcher(fieldName);
        if (matcher.matches()) {
            return matcher.group(1);
        }

        return null;
    }

    private static String getSuffixedFieldName(final String fieldName, final String targetSuffix) {
        final String baseName = getFieldBaseName(fieldName);
        if (baseName != null) {
            return baseName + targetSuffix;
        }

        return null;
    }

    /**
     * Uses the configured LLM to generate relevance scores for the specified dense_vector field, against the user's
     * query.
     */
    private ScoringOutcome rerankForField(final String vectorFieldName,
                                final String textFieldName,
                                final ElasticIndexDoc elasticIndex,
                                final ElasticQueryParams queryParams,
                                final OpenAIModelDoc rerankModel,
                                final List<Hit<ObjectNode>> searchHits,
                                final Map<String, Double> docIdToScoreMap) {
        final ScoringModel scoringModel = aiServiceProvider.get().getJinaScoringModel(rerankModel);
        final int maxContextWindowTokens = rerankModel.getMaxContextWindowTokens();
        final ReRankingContentAggregator rerankAggregator = ReRankingContentAggregator.builder()
                .scoringModel(scoringModel)
                .minScore(toMinScore(elasticIndex.getRerankScoreMinimum()))
                .build();

        final Set<String> knnQueryTerms = queryParams.getKnnFieldQueries().get(vectorFieldName);
        final List<Content> fieldValues = new ArrayList<>();
        // Hits with no text to rank are not sent for scoring.
        final Set<String> notSentDocIds = new HashSet<>();

        if (knnQueryTerms != null) {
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
        return new ScoringOutcome(notSentDocIds, null);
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

    /// Widens the saved rerank score minimum by its decimal value, so a minimum of 0.8 is 0.8 and not
    /// 0.800000011920929, which would leave out a score of exactly 0.8.
    ///
    /// @param rerankScoreMinimum The minimum saved on the index.
    /// @return The minimum as a double with the same decimal value.
    static double toMinScore(final Float rerankScoreMinimum) {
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
     */
    private Object getFieldValue(final Map<String, JsonData> searchHitMap, final String fieldName) {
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
    private void collectFieldValues(final Map<String, JsonValue> fields,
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
    private int findNestedSplit(final Map<String, JsonValue> fields, final String fieldPath) {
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
    private boolean isArrayOfObjects(final JsonValue value) {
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
    private void addLeafValues(final JsonValue value, final List<Object> out) {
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
    private Object toFieldResult(final List<Object> values) {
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
    private String firstStringValue(final Object fieldValue) {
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

    private Object jsonValueToNative(final JsonValue jsonValue) {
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
                    return jsonNumber.longValue();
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

    private void error(final ErrorConsumer errorConsumer, final Throwable t) {
        if (!(t instanceof UncheckedInterruptedException)) {
            if (errorConsumer == null) {
                LOGGER.error(t::getMessage, t);
            } else {
                errorConsumer.add(t);
            }
        }
    }

    /// What came of scoring the hits for one field.
    ///
    /// @param notScoredDocIds The hits that were not sent for scoring, as they have no rerank text,
    ///                        or that a failed call left unscored.
    /// @param firstProblem    What went wrong with the first failed call, or `null` if none failed.
    record ScoringOutcome(Set<String> notScoredDocIds,
                          String firstProblem) {

    }

    /// Which vector fields a search reranks.
    ///
    /// @param rerankTargets       The vector field each score field scores, by score field name.
    /// @param leftOutVectorFields The vector fields that are not reranked.
    record RerankPlan(Map<String, String> rerankTargets,
                      Set<String> leftOutVectorFields) {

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
