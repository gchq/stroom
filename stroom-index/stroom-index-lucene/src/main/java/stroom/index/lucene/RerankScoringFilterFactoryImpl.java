/*
 * Copyright 2016-2026 Crown Copyright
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

package stroom.index.lucene;

import stroom.ai.api.AiService;
import stroom.ai.api.OpenAIModelStore;
import stroom.dictionary.api.WordListProvider;
import stroom.docref.DocRef;
import stroom.openai.shared.OpenAIModelDoc;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.api.datasource.DenseVectorFieldConfig.RerankModelType;
import stroom.query.api.datasource.IndexField;
import stroom.query.common.v2.IndexFieldCache;
import stroom.query.common.v2.RerankScoringFilter;
import stroom.query.common.v2.RerankScoringFilterFactory;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValuesConsumer;
import stroom.query.language.functions.ref.ErrorConsumer;
import stroom.task.api.TaskTerminatedException;
import stroom.util.concurrent.UncheckedInterruptedException;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.Severity;

import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.scoring.ScoringModel;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.ContentMetadata;
import dev.langchain4j.rag.content.aggregator.ContentAggregator;
import dev.langchain4j.rag.content.aggregator.ReRankingContentAggregator;
import dev.langchain4j.rag.query.Query;
import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;

public class RerankScoringFilterFactoryImpl implements RerankScoringFilterFactory {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(RerankScoringFilterFactoryImpl.class);

    private static final String SCORE_FIELD_SUFFIX = "__rerank_score";
    private static final String VALUE_FIELD_SUFFIX = "__rerank_value";
    // Each text costs a model call per batch of rows, so a long dictionary is not reranked.
    static final int MAX_RERANK_TEXTS = 10;

    private final IndexFieldCache indexFieldCache;
    private final OpenAIModelStore openAIModelStore;
    private final AiService aiService;
    private final WordListProvider wordListProvider;

    @Inject
    public RerankScoringFilterFactoryImpl(final IndexFieldCache indexFieldCache,
                                          final OpenAIModelStore openAIModelStore,
                                          final AiService aiService,
                                          final WordListProvider wordListProvider) {
        this.indexFieldCache = indexFieldCache;
        this.openAIModelStore = openAIModelStore;
        this.aiService = aiService;
        this.wordListProvider = wordListProvider;
    }

    @Override
    public Optional<RerankScoringFilter> create(final DocRef indexDocRef,
                                                final ExpressionOperator expression,
                                                final FieldIndex fieldIndex,
                                                final ValuesConsumer valuesConsumer,
                                                final ErrorConsumer errorConsumer) {
        try {
            // Get score and value field sets.
            final String[] fields = fieldIndex.getFields();
            // Insertion ordered so that the field ref we pick below is deterministic when a
            // query uses more than one dense vector field.
            final Map<String, FieldRef> fieldRefMap = new LinkedHashMap<>();
            for (int i = 0; i < fields.length; i++) {
                final String field = fields[i];
                final int scoreFieldIndex = field.indexOf(SCORE_FIELD_SUFFIX);

                if (scoreFieldIndex != -1) {
                    final String denseVectorFieldName = field.substring(0, scoreFieldIndex);
                    final FieldRef fieldRef = fieldRefMap.get(denseVectorFieldName);
                    final NameAndIndex scoreField = new NameAndIndex(field, i);
                    if (fieldRef == null) {
                        fieldRefMap.put(denseVectorFieldName, new FieldRef(scoreField, null));
                    } else {
                        fieldRefMap.put(denseVectorFieldName, new FieldRef(scoreField, fieldRef.valueField));
                    }

                } else {
                    final int valueFieldIndex = field.indexOf(VALUE_FIELD_SUFFIX);
                    if (valueFieldIndex != -1) {
                        final String denseVectorFieldName = field.substring(0, valueFieldIndex);
                        final FieldRef fieldRef = fieldRefMap.get(denseVectorFieldName);
                        final NameAndIndex valueField = new NameAndIndex(field, i);
                        if (fieldRef == null) {
                            fieldRefMap.put(denseVectorFieldName, new FieldRef(null, valueField));
                        } else {
                            fieldRefMap.put(denseVectorFieldName, new FieldRef(fieldRef.scoreField, valueField));
                        }
                    }
                }
            }

            if (!fieldRefMap.isEmpty()) {
                // Just use the first complete field ref for now.
                final Optional<Entry<String, FieldRef>> optionalEntry = fieldRefMap
                        .entrySet()
                        .stream()
                        .filter(candidate -> candidate.getValue().isComplete())
                        .findFirst();

                // Tell the user about every score field we are not going to populate, and why.
                // These are reported rather than thrown so that a problem with one dense vector
                // field does not stop us reranking another one that is properly specified.
                reportUnscoredFields(fieldRefMap, optionalEntry.orElse(null), errorConsumer);

                if (optionalEntry.isPresent()) {
                    final Entry<String, FieldRef> entry = optionalEntry.get();
                    final String denseVectorFieldName = entry.getKey();
                    final FieldRef fieldRef = entry.getValue();

                    final IndexField denseVectorField = indexFieldCache.get(indexDocRef, denseVectorFieldName);
                    if (denseVectorField == null) {
                        throw new UnsupportedOperationException(
                                "Unable to find dense vector field '" +
                                denseVectorFieldName +
                                "'");
                    }

                    // Get the text of every vector term on the field.
                    final Set<String> rerankTexts = new LinkedHashSet<>();
                    collectRerankTexts(expression, denseVectorFieldName, rerankTexts);
                    if (rerankTexts.size() > MAX_RERANK_TEXTS) {
                        errorConsumer.add(Severity.WARNING, () ->
                                "Field '" + fieldRef.scoreField.name + "' will not be scored because the query has "
                                + rerankTexts.size() + " texts for vector field '" + denseVectorFieldName
                                + "', and each needs a call to the rerank model for every batch of rows. "
                                + "At most " + MAX_RERANK_TEXTS + " can be reranked.");
                        return Optional.empty();
                    }
                    if (rerankTexts.isEmpty() && holdsExistsTest(expression, denseVectorFieldName)) {
                        // A valid query, such as `vec = * and feed = x`, that just has nothing to rank by.
                        errorConsumer.add(Severity.WARNING, () ->
                                "Field '" + fieldRef.scoreField.name + "' will not be scored because the query "
                                + "only tests whether vector field '" + denseVectorFieldName
                                + "' has a value, so it has no text to rerank against.");
                        return Optional.empty();
                    }
                    if (rerankTexts.isEmpty()) {
                        throw new UnsupportedOperationException(
                                "Unable to get vector query term value for field '" +
                                denseVectorFieldName +
                                "' needed to calculate score");
                    }

                    final DenseVectorFieldConfig denseVectorFieldConfig =
                            denseVectorField.getDenseVectorFieldConfig();
                    if (denseVectorFieldConfig.getRerankModelRef() == null) {
                        throw new UnsupportedOperationException(
                                "Rerank model ref is null for vector query on field '" +
                                denseVectorFieldName +
                                "'");
                    }

                    final DocRef rerankModelRef = denseVectorFieldConfig.getRerankModelRef();
                    final OpenAIModelDoc rerankModel = openAIModelStore.readDocument(
                            rerankModelRef);

                    if (rerankModel == null) {
                        throw new UnsupportedOperationException(
                                "Unable to load rerank model for vector query on field '" +
                                denseVectorFieldName +
                                "'");
                    }

                    final ContentAggregator rerankAggregator = createContentAggregator(denseVectorFieldConfig);

                    // Create a reranking query for each text.
                    final List<Query> rerankQueries = rerankTexts.stream()
                            .map(Query::from)
                            .toList();

                    final String rerankModelName = rerankModel.getName() != null
                            ? rerankModel.getName()
                            : rerankModelRef.getName();
                    return Optional.of(new RerankScoringFilterImpl(
                            fieldRef,
                            rerankQueries,
                            rerankAggregator,
                            valuesConsumer,
                            errorConsumer,
                            rerankModelName,
                            denseVectorFieldConfig.getRerankBatchSize()));
                }
            }
        } catch (final Exception e) {
            LOGGER.debug(e::getMessage, e);
            errorConsumer.add(e);
        }

        return Optional.empty();
    }

    /// Collects the text of each vector term on the field: the value of an `=` term and each line of
    /// an `in dictionary` term. Terms that are disabled or negated are left out, as they find no rows
    /// to rank. A term is negated by `!=` and by each NOT around it, and two negations cancel, so
    /// `!=` inside a NOT is collected.
    private void collectRerankTexts(final ExpressionItem item,
                                    final String denseVectorFieldName,
                                    final Set<String> rerankTexts) {
        collectRerankTexts(item, denseVectorFieldName, rerankTexts, false);
    }

    private void collectRerankTexts(final ExpressionItem item,
                                    final String denseVectorFieldName,
                                    final Set<String> rerankTexts,
                                    final boolean negated) {
        if (item == null || !item.enabled()) {
            return;
        }
        if (item instanceof final ExpressionOperator operator) {
            final boolean childrenNegated = negated != Op.NOT.equals(operator.op());
            NullSafe.forEach(operator.getChildren(), child ->
                    collectRerankTexts(child, denseVectorFieldName, rerankTexts, childrenNegated));
        } else if (item instanceof final ExpressionTerm term
                   && denseVectorFieldName.equals(NullSafe.trim(term.getField()))) {
            final boolean notEquals = Condition.NOT_EQUALS.equals(term.getCondition());
            if (negated != notEquals) {
                return;
            }
            if (Condition.EQUALS.equals(term.getCondition()) || notEquals) {
                // `= *` only asks whether a row has a vector, so it has no text to rank against.
                if (!"*".equals(NullSafe.trim(term.getValue()))) {
                    addRerankText(term.getValue(), rerankTexts);
                }
            } else if (Condition.IN_DICTIONARY.equals(term.getCondition()) && term.getDocRef() != null) {
                final String[] lines = wordListProvider.getWords(term.getDocRef());
                if (lines != null) {
                    for (final String line : lines) {
                        addRerankText(line, rerankTexts);
                    }
                }
            }
        }
    }

    /// @return `true` if the item is, or holds outside any NOT, an enabled `= *` term on the field,
    /// which tests whether a row has a vector.
    private boolean holdsExistsTest(final ExpressionItem item,
                                    final String denseVectorFieldName) {
        if (item == null || !item.enabled()) {
            return false;
        }
        if (item instanceof final ExpressionOperator operator) {
            if (!Op.NOT.equals(operator.op()) && operator.getChildren() != null) {
                for (final ExpressionItem child : operator.getChildren()) {
                    if (holdsExistsTest(child, denseVectorFieldName)) {
                        return true;
                    }
                }
            }
            return false;
        }
        return item instanceof final ExpressionTerm term
               && denseVectorFieldName.equals(NullSafe.trim(term.getField()))
               && Condition.EQUALS.equals(term.getCondition())
               && "*".equals(NullSafe.trim(term.getValue()));
    }

    private void addRerankText(final String text,
                               final Set<String> rerankTexts) {
        final String trimmed = NullSafe.trim(text);
        if (!trimmed.isEmpty()) {
            rerankTexts.add(trimmed);
        }
    }

    /// Reports each rerank score field that will be left empty, so the user is not faced with a
    /// blank column and no explanation.
    ///
    /// A score field can only be populated by the filter created here, so one that is not part of
    /// the chosen pair will never be given a value. A value field on its own is not reported, as it
    /// is populated by extraction and needs no reranking.
    ///
    /// @param selectedEntry The field ref that will be reranked, or null if there is not one.
    private void reportUnscoredFields(final Map<String, FieldRef> fieldRefMap,
                                      final Entry<String, FieldRef> selectedEntry,
                                      final ErrorConsumer errorConsumer) {
        final String selectedFieldName = selectedEntry == null
                ? null
                : selectedEntry.getKey();

        for (final Entry<String, FieldRef> entry : fieldRefMap.entrySet()) {
            final String denseVectorFieldName = entry.getKey();
            final FieldRef fieldRef = entry.getValue();

            if (denseVectorFieldName.equals(selectedFieldName) || fieldRef.scoreField == null) {
                continue;
            }

            if (fieldRef.valueField == null) {
                final String valueFieldName = denseVectorFieldName + VALUE_FIELD_SUFFIX;
                errorConsumer.add(() ->
                        "Field '" +
                        fieldRef.scoreField.name +
                        "' cannot be scored because the query does not include '" +
                        valueFieldName +
                        "', which supplies the value to rerank. Either add '" +
                        valueFieldName +
                        "' to the query or remove '" +
                        fieldRef.scoreField.name +
                        "'.");
            } else {
                errorConsumer.add(Severity.WARNING, () ->
                        "Field '" +
                        fieldRef.scoreField.name +
                        "' will not be scored because only one dense vector field can be reranked " +
                        "per query and '" +
                        selectedFieldName +
                        "' was used. Remove one of the fields to avoid this.");
            }
        }
    }

    private ContentAggregator createContentAggregator(final DenseVectorFieldConfig denseVectorFieldConfig) {
        final DocRef rerankModelRef = denseVectorFieldConfig.getRerankModelRef();
        final OpenAIModelDoc rerankModel = openAIModelStore.readDocument(
                rerankModelRef);

        if (rerankModel == null) {
            throw new UnsupportedOperationException(
                    "Unable to load rerank model for vector query");
        }

        final RerankModelType rerankModelType = denseVectorFieldConfig.getRerankModelType();
        return switch (rerankModelType) {
            case JINA -> {
                final ScoringModel scoringModel = aiService.getJinaScoringModel(
                        rerankModel);
                yield ReRankingContentAggregator
                        .builder()
                        .scoringModel(scoringModel)
                        .minScore(toMinScore(denseVectorFieldConfig.getRerankScoreMinimum()))
                        .build();
            }
            case COHERE -> {
                final ScoringModel scoringModel = aiService.getCohereScoringModel(
                        rerankModel);
                yield ReRankingContentAggregator
                        .builder()
                        .scoringModel(scoringModel)
                        .minScore(toMinScore(denseVectorFieldConfig.getRerankScoreMinimum()))
                        .build();
            }
            case OPEN_AI -> {
                final ChatModel chatModel = aiService.getChatModel(rerankModel);
                yield new AiAdvancedReranker(chatModel,
                        toMinScore(denseVectorFieldConfig.getRerankScoreMinimum()));
            }
        };
    }

    /// Widens the saved rerank score minimum by its decimal value, so a minimum of 0.8 is 0.8 and not
    /// 0.800000011920929, which would leave out a score of exactly 0.8.
    ///
    /// @param rerankScoreMinimum The minimum saved on the field.
    /// @return The minimum as a double with the same decimal value.
    static double toMinScore(final Float rerankScoreMinimum) {
        return Double.parseDouble(Float.toString(rerankScoreMinimum));
    }

    /// Scores each row against every rerank query and keeps the row's highest score.
    ///
    /// Every row is passed on, whatever happens with the rerank model. A row the model did not score
    /// gets an empty score. If the call for one text fails, the scores from the other texts are kept.
    /// When the filter is closed, the user is told once how many rows a failed call left unscored.
    static class RerankScoringFilterImpl implements RerankScoringFilter {

        private final FieldRef fieldRef;
        private final List<Query> rerankQueries;
        private final ContentAggregator rerankAggregator;
        private final ValuesConsumer valuesConsumer;
        private final ErrorConsumer errorConsumer;
        private final String rerankModelName;
        private final BatchedBuffer<Val[]> batchedBuffer;

        // Batches are scored on several extraction threads at once.
        private final LongAdder rowCount = new LongAdder();
        private final LongAdder unscoredRowCount = new LongAdder();
        private final LongAdder callCount = new LongAdder();
        private final LongAdder failedCallCount = new LongAdder();
        private final AtomicReference<String> firstProblem = new AtomicReference<>();

        /// @param fieldRef         The field whose value is ranked, and the field that gets the score.
        /// @param rerankQueries    The texts the vector field was searched for, each scored against
        ///                         every row.
        /// @param rerankAggregator Scores the rows against one text.
        /// @param valuesConsumer   Receives every row, scored or not.
        /// @param errorConsumer    Receives the warning about rows a failure left unscored.
        /// @param rerankModelName  The name of the rerank model, for the warning.
        /// @param maxBatchSize     The batch size set on the field. Batches larger than
        ///                         [DenseVectorFieldConfig#MAX_RERANK_BATCH_SIZE] are sent in calls of
        ///                         that size.
        RerankScoringFilterImpl(final FieldRef fieldRef,
                                final List<Query> rerankQueries,
                                final ContentAggregator rerankAggregator,
                                final ValuesConsumer valuesConsumer,
                                final ErrorConsumer errorConsumer,
                                final String rerankModelName,
                                final int maxBatchSize) {
            this.fieldRef = fieldRef;
            this.rerankQueries = rerankQueries;
            this.rerankAggregator = rerankAggregator;
            this.valuesConsumer = valuesConsumer;
            this.errorConsumer = errorConsumer;
            this.rerankModelName = rerankModelName;
            this.batchedBuffer = new BatchedBuffer<>(
                    Math.max(1, Math.min(maxBatchSize, DenseVectorFieldConfig.MAX_RERANK_BATCH_SIZE)),
                    this::rerank);
        }

        @Override
        public void accept(final Val[] values) {
            batchedBuffer.receive(values);
        }

        @Override
        public void close() {
            try {
                batchedBuffer.close();
            } finally {
                reportUnscoredRows();
            }
        }

        private void rerank(final List<Val[]> values) {
            if (values.isEmpty()) {
                return;
            }
            rowCount.add(values.size());
            try {
                score(values);
            } catch (final TaskTerminatedException | UncheckedInterruptedException e) {
                throw e;
            } catch (final RuntimeException e) {
                if (Thread.currentThread().isInterrupted()) {
                    throw e;
                }
                // Not expected, as each call is caught in score(), but the rows must still go on. The
                // batch counts as one failed call, so the count the user is given is never 0 failed.
                callCount.increment();
                recordFailedCall(e);
                for (final Val[] vals : values) {
                    if (vals[fieldRef.scoreField.index] == null) {
                        unscoredRowCount.increment();
                    }
                }
            } finally {
                // Pass the values on, with an empty score for any row that was not scored.
                for (final Val[] vals : values) {
                    if (vals[fieldRef.scoreField.index] == null) {
                        vals[fieldRef.scoreField.index] = ValNull.INSTANCE;
                    }
                    valuesConsumer.accept(vals);
                }
            }
        }

        private void score(final List<Val[]> values) {
            // Group the rows by the text to rank. A row with no text gets no score.
            final Map<String, List<Val[]>> textToRows = new LinkedHashMap<>();
            for (final Val[] vals : values) {
                final Val value = vals[fieldRef.valueField.index];
                final String text = value == null
                        ? null
                        : value.toString();
                if (text != null) {
                    textToRows.computeIfAbsent(text, k -> new ArrayList<>()).add(vals);
                }
            }
            if (textToRows.isEmpty()) {
                return;
            }
            final List<List<Content>> contentList = List.of(textToRows.keySet()
                    .stream()
                    .map(text -> Content.from(TextSegment.from(text)))
                    .toList());

            // The aggregator scores one query per call, so each text is a call, and each row keeps
            // its highest score. A row below the minimum score for every text is left out by the
            // JINA and COHERE aggregators, so it gets no score, and that is not a failure.
            final Map<String, Double> bestScores = new HashMap<>();
            final Set<String> failedTexts = new HashSet<>();
            for (final Query rerankQuery : rerankQueries) {
                callCount.increment();
                List<Content> rankedContent;
                try {
                    rankedContent = rerankAggregator.aggregate(
                            Map.<Query, Collection<List<Content>>>of(rerankQuery, contentList));
                } catch (final TaskTerminatedException | UncheckedInterruptedException e) {
                    throw e;
                } catch (final PartialRerankException e) {
                    rankedContent = e.getScoredContents();
                    recordFailedCall(e);
                    for (final Content content : e.getUnscoredContents()) {
                        failedTexts.add(content.textSegment().text());
                    }
                } catch (final RuntimeException e) {
                    // A stopped search can show up as any exception from the model client.
                    if (Thread.currentThread().isInterrupted()) {
                        throw e;
                    }
                    rankedContent = List.of();
                    recordFailedCall(e);
                    failedTexts.addAll(textToRows.keySet());
                }

                for (final Content content : rankedContent) {
                    final Object score = content.metadata().get(ContentMetadata.RERANKED_SCORE);
                    if (score instanceof final Number number) {
                        bestScores.merge(content.textSegment().text(), number.doubleValue(), Math::max);
                    }
                }
            }

            // Set the scores.
            for (final Entry<String, List<Val[]>> entry : textToRows.entrySet()) {
                final Double score = bestScores.get(entry.getKey());
                if (score != null) {
                    final Val scoreVal = Val.create(score);
                    for (final Val[] vals : entry.getValue()) {
                        vals[fieldRef.scoreField.index] = scoreVal;
                    }
                } else if (failedTexts.contains(entry.getKey())) {
                    unscoredRowCount.add(entry.getValue().size());
                }
            }
        }

        private void recordFailedCall(final RuntimeException e) {
            failedCallCount.increment();
            // The first failure is logged as a warning. A model that is down fails every call, so the
            // rest are logged at debug, or they would fill the log.
            if (firstProblem.get() == null) {
                LOGGER.warn(() -> LogUtil.message("Rerank call to model '{}' for field '{}' failed: {}",
                        rerankModelName, fieldRef.scoreField.name, e.getMessage()));
            }
            LOGGER.debug(e::getMessage, e);
            recordProblem(e.getMessage());
        }

        private void recordProblem(final String problem) {
            firstProblem.compareAndSet(null, Objects.requireNonNullElse(problem, "unknown error"));
        }

        private void reportUnscoredRows() {
            final long unscored = unscoredRowCount.sum();
            if (unscored > 0) {
                errorConsumer.add(Severity.WARNING, () ->
                        "Field '" + fieldRef.scoreField.name + "': " + unscored + " of " + rowCount.sum()
                        + " rows have no rerank score because the rerank model '" + rerankModelName
                        + "' failed (" + failedCallCount.sum() + " of " + callCount.sum()
                        + " calls). First problem: " + firstProblem.get());
            }
        }
    }

    record FieldRef(NameAndIndex scoreField,
                    NameAndIndex valueField) {

        /// A dense vector field can only be reranked when the query includes both its score and
        /// its value field. The value field supplies the text to rerank and the score field
        /// receives the result, so neither is any use without the other.
        private boolean isComplete() {
            return scoreField != null && valueField != null;
        }
    }

    record NameAndIndex(String name,
                        int index) {

    }
}
