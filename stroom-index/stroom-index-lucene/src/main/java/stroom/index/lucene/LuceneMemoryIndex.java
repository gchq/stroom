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

package stroom.index.lucene;

import stroom.index.lucene.SearchExpressionQueryBuilder.SearchExpressionQuery;
import stroom.index.lucene.analyser.AnalyzerFactory;
import stroom.index.shared.LuceneIndexField;
import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionUtil;
import stroom.query.api.SearchRequest;
import stroom.query.api.datasource.IndexField;
import stroom.query.common.v2.ConditionErrors;
import stroom.query.common.v2.ConditionEvaluator;
import stroom.query.common.v2.ExpressionPredicateFactory;
import stroom.query.common.v2.IndexFieldCache;
import stroom.query.common.v2.IndexSearchPlan;
import stroom.query.common.v2.LeftOutLog;
import stroom.query.common.v2.WhereCheck;
import stroom.query.common.v2.WhereCheck.Outcome;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValNull;
import stroom.search.extraction.FieldValue;
import stroom.search.impl.SearchException;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.document.Field;
import org.apache.lucene.index.memory.MemoryIndex;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.TopDocs;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

class LuceneMemoryIndex implements stroom.search.extraction.MemoryIndex {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(LuceneMemoryIndex.class);

    private final SearchExpressionQueryBuilderFactory searchExpressionQueryBuilderFactory;
    private final Map<String, Analyzer> analyzerMap = new HashMap<>();
    private Map<String, Optional<IndexField>> cachedFields;
    // The query of each part of the expression that has no condition item, made once until the fields change.
    private final Map<ExpressionItem, SearchExpressionQuery> cachedQueries = new IdentityHashMap<>();
    // What works out each condition item, which Lucene can't search by, for each event, or empty if the condition
    // can't be read, so that it is logged once.
    private final Map<ExpressionCondition, Optional<ConditionEvaluator>> conditionEvaluators =
            new IdentityHashMap<>();
    private final FieldFactory fieldFactory;
    // Stroom's check of what the index can't search exactly, made once until the fields change.
    private Optional<WhereCheck> cachedCheck;
    // Whether the check can't be made, so the rule matches no event.
    private boolean checkRefused;

    @Inject
    public LuceneMemoryIndex(final SearchExpressionQueryBuilderFactory searchExpressionQueryBuilderFactory,
                             final Provider<FieldFactory> fieldFactoryProvider) {
        this.searchExpressionQueryBuilderFactory = searchExpressionQueryBuilderFactory;
        this.fieldFactory = fieldFactoryProvider.get();
    }

    @Override
    public boolean match(final SearchRequest searchRequest, final List<FieldValue> fieldValues) {
        // Instantiate the cached fields we care about.
        if (cachedFields == null) {
            final List<String> fields = ExpressionUtil.fields(searchRequest.getQuery().getExpression());
            cachedFields = new HashMap<>();
            fields.forEach(field -> cachedFields.put(field, Optional.empty()));
            // The fields of a condition are those that its text uses, which the fields it holds might not all be.
            addConditionFields(searchRequest, searchRequest.getQuery().getExpression());
        }

        final ExpressionOperator expression = searchRequest.getQuery().getExpression();
        // The values of the event, for Stroom's check of what the index can't search exactly, each of a field that
        // the event has more than once.
        final Map<String, List<Val>> values = new HashMap<>();
        MemoryIndex memoryIndex = null;
        for (final FieldValue fieldValue : fieldValues) {
            final IndexField indexField = fieldValue.field();
            final LuceneIndexField luceneIndexField = LuceneIndexField
                    .fromIndexField(indexField);

            final Optional<IndexField> cachedField = cachedFields.get(indexField.getFldName());
            // Ignore fields we don't need.
            if (cachedField != null) {
                if (!Objects.equals(cachedField.orElse(null), indexField)) {
                    // We are adding a field.
                    cachedFields.put(indexField.getFldName(), Optional.of(indexField));
                    // Since we changed the fields we will need to recreate the query and the check.
                    cachedQueries.clear();
                    cachedCheck = null;
                    checkRefused = false;
                }
                // The check sees each value of a field that the event has more than once, as the index does, and null
                // for a value that couldn't be read as the type of the field.
                values.computeIfAbsent(indexField.getFldName(), k -> new ArrayList<>())
                        .add(Objects.requireNonNullElse(fieldValue.value(), ValNull.INSTANCE));

                // If the field is indexed then add it to the in memory index, unless its value couldn't be read.
                if (luceneIndexField.isIndexed() && fieldValue.value() != null) {
                    final Analyzer fieldAnalyzer = getAnalyser(luceneIndexField);
                    final Collection<Field> fields = fieldFactory.createForMemoryIndex(fieldValue);
                    for (final Field field : fields) {
                        // OPTIMISATION: Lazily create the memory index.
                        if (memoryIndex == null) {
                            memoryIndex = new MemoryIndex();
                        }
                        memoryIndex.addField(field, fieldAnalyzer);
                    }
                }
            }
        }

        final Optional<WhereCheck> check = getCheck(searchRequest);
        if (checkRefused) {
            return false;
        }
        // OPTIMISATION: An expression with no field and nothing to check, as none at all, matches every event.
        if (cachedFields.isEmpty() && check.isEmpty()) {
            return true;
        }
        // OPTIMISATION: With nothing indexed for the event and nothing to check, the old terms can't match.
        if (memoryIndex == null && check.isEmpty()) {
            return false;
        }

        // The index finds at least the right events, as a narrowed part, as one left to the check, finds every event.
        if (!matchQuery(searchRequest, expression, Objects.requireNonNullElseGet(memoryIndex, MemoryIndex::new))) {
            return false;
        }
        if (check.isEmpty()) {
            return true;
        }
        // An event whose fields have too many values to check is kept, and logged.
        final Outcome outcome = check.get().testAny(values::get);
        if (outcome == Outcome.NOT_CHECKED) {
            LeftOutLog.add(WhereCheck.TOO_MANY_VALUES, String.valueOf(expression));
        }
        return outcome != Outcome.LEFT_OUT;
    }

    // Stroom's check of the parts of the rule's expression that the index can't search exactly, made once until the
    // fields change, or empty if it searches them all.
    private Optional<WhereCheck> getCheck(final SearchRequest searchRequest) {
        if (cachedCheck == null && !checkRefused) {
            final ExpressionOperator expression = searchRequest.getQuery().getExpression();
            final IndexSearchPlan plan = createBuilder(searchRequest).plan();
            try {
                cachedCheck = WhereCheck.create(
                        expression,
                        plan::isChecked,
                        new FieldIndex(),
                        field -> NullSafe.get(cachedFields.get(field),
                                indexField -> indexField.map(IndexField::getFldType).orElse(null)),
                        searchRequest.getDateTimeSettings(),
                        new ExpressionPredicateFactory(),
                        ConditionErrors.logged(String.valueOf(expression)));
            } catch (final RuntimeException e) {
                LOGGER.warn(() -> LogUtil.message(
                        "The expression of rule {} can't be checked, so it matches no event: {}",
                        searchRequest.getQuery(),
                        e.getMessage()));
                cachedCheck = null;
                checkRefused = true;
            }
        }
        return Objects.requireNonNullElse(cachedCheck, Optional.empty());
    }

    // Adds the fields of the enabled condition items of a part of an expression to those collected from each event.
    private void addConditionFields(final SearchRequest searchRequest, final ExpressionItem item) {
        switch (item) {
            case final ExpressionCondition condition when condition.enabled() -> evaluator(searchRequest, condition)
                    .ifPresent(evaluator -> evaluator.getFields()
                            .forEach(field -> cachedFields.putIfAbsent(field, Optional.empty())));
            case final ExpressionOperator operator when operator.enabled() -> operator.getEnabledChildren()
                    .forEach(child -> addConditionFields(searchRequest, child));
            case null, default -> {
            }
        }
    }

    // What works out a condition item, made once, or empty if the condition can't be read.
    private Optional<ConditionEvaluator> evaluator(final SearchRequest searchRequest,
                                                   final ExpressionCondition condition) {
        return conditionEvaluators.computeIfAbsent(condition, k -> {
            try {
                return Optional.of(ConditionEvaluator.create(condition, searchRequest.getDateTimeSettings()));
            } catch (final IllegalArgumentException e) {
                LOGGER.warn(() -> LogUtil.message(
                        "The condition '{}' of rule {} can't be read, so it matches no event: {}",
                        condition.getExpression(),
                        searchRequest.getQuery(),
                        e.getMessage()));
                return Optional.empty();
            }
        });
    }

    private boolean matchQuery(final SearchRequest searchRequest,
                               final ExpressionItem item,
                               final MemoryIndex memoryIndex) {
        try {
            final SearchExpressionQuery query = getQuery(searchRequest, item);
            final IndexSearcher indexSearcher = memoryIndex.createSearcher();
            final TopDocs docs = indexSearcher.search(query.getQuery(), 100);

            if (docs.totalHits.value() == 0) {
                return false;
            } else if (docs.totalHits.value() == 1) {
                return true;
            } else {
                LOGGER.error("Unexpected number of documents {}  found by rule, should be 1 or 0.", docs.totalHits);
            }
        } catch (final SearchException | IOException se) {
            LOGGER.warn("Unable to create alerts for rule " + searchRequest.getQuery() + " due to " + se.getMessage());
        }

        return false;
    }

    private SearchExpressionQuery getQuery(final SearchRequest searchRequest, final ExpressionItem item) {
        try {
            // We will cache the query until the fields change.
            SearchExpressionQuery query = cachedQueries.get(item);
            if (query == null) {
                query = createBuilder(searchRequest).buildQuery(item instanceof final ExpressionOperator operator
                        ? operator
                        : ExpressionOperator.builder().addItem(item).build());
                cachedQueries.put(item, query);
            }
            return query;
        } catch (final RuntimeException e) {
            LOGGER.error(e::getMessage, e);
            throw e;
        }
    }

    // A builder of queries of the fields of the events seen so far.
    private SearchExpressionQueryBuilder createBuilder(final SearchRequest searchRequest) {
        final IndexFieldCache indexFieldCache = (key, fieldName) -> NullSafe.get(cachedFields.get(fieldName),
                field -> field.orElse(null));
        return searchExpressionQueryBuilderFactory.create(
                searchRequest.getQuery().getDataSource(),
                indexFieldCache,
                searchRequest.getDateTimeSettings())
                .durationKeysHeldAtLimit();
    }

    private Analyzer getAnalyser(final LuceneIndexField indexField) {
        try {
            Analyzer fieldAnalyzer = analyzerMap.get(indexField.getFldName());
            if (fieldAnalyzer == null) {
                // Add the field analyser.
                fieldAnalyzer = AnalyzerFactory.create(indexField.getAnalyzerType(),
                        indexField.isCaseSensitive());
                analyzerMap.put(indexField.getFldName(), fieldAnalyzer);
            }
            return fieldAnalyzer;
        } catch (final RuntimeException e) {
            LOGGER.error(e::getMessage, e);
            throw e;
        }
    }
}
