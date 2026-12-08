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
import stroom.query.common.v2.ConditionEvaluator;
import stroom.query.common.v2.IndexFieldCache;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValNull;
import stroom.search.extraction.FieldValue;
import stroom.search.impl.SearchException;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import jakarta.inject.Inject;
import jakarta.inject.Provider;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.document.Field;
import org.apache.lucene.index.memory.MemoryIndex;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.TopDocs;

import java.io.IOException;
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
        // OPTIMISATION: If we have no fields in the expression then match, unless it has a condition item, which
        // need not use a field, as isWeekend(now()) doesn't.
        if (cachedFields.isEmpty() && !hasCondition(expression)) {
            return true;
        }
        // A condition item is worked out from the values of the event, so they are kept if there is one.
        final Map<String, Val> values = hasCondition(expression)
                ? new HashMap<>()
                : null;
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
                    // Since we changed the fields we will need to recreate the query.
                    cachedQueries.clear();
                }
                // A condition sees the first value of a field that the event has more than once, and null for a value
                // that couldn't be read as the type of the field.
                if (values != null && !values.containsKey(indexField.getFldName())) {
                    values.put(indexField.getFldName(),
                            Objects.requireNonNullElse(fieldValue.value(), ValNull.INSTANCE));
                }

                // If the field is indexed then add it to the in memory index, unless its value couldn't be read.
                if (luceneIndexField.isIndexed() && fieldValue.value() != null) {
                    final Analyzer fieldAnalyzer = getAnalyser(luceneIndexField);
                    final Collection<Field> fields = fieldFactory.create(fieldValue);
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

        if (values != null) {
            return matchItem(searchRequest, expression, memoryIndex, values);
        }

        // OPTIMISATION: If there was no memory index created then return false as we cannot match.
        if (memoryIndex == null) {
            return false;
        }

        // See if this set of fields matches the rule expression.
        return matchQuery(searchRequest, expression, memoryIndex);
    }

    // Matches a part of an expression that has a condition item: each part with none by its Lucene query, each
    // condition item by working it out from the values of the event, and the logic between them here.
    private boolean matchItem(final SearchRequest searchRequest,
                              final ExpressionItem item,
                              final MemoryIndex memoryIndex,
                              final Map<String, Val> values) {
        if (!hasCondition(item)) {
            // With nothing indexed for the event, a part can still match, as not Feed = 'X' does.
            return matchQuery(searchRequest, item, Objects.requireNonNullElseGet(memoryIndex, MemoryIndex::new));
        }
        return switch (item) {
            case final ExpressionCondition condition -> matchCondition(searchRequest, condition, values);
            case final ExpressionOperator operator -> {
                final List<ExpressionItem> children = operator.getEnabledChildren();
                yield switch (operator.op()) {
                    case AND -> children.stream()
                            .allMatch(child -> matchItem(searchRequest, child, memoryIndex, values));
                    case OR -> children.isEmpty() || children.stream()
                            .anyMatch(child -> matchItem(searchRequest, child, memoryIndex, values));
                    // As the Lucene query reads not, of each of its children: none of them matches.
                    case NOT -> children.stream()
                            .noneMatch(child -> matchItem(searchRequest, child, memoryIndex, values));
                };
            }
            default -> false;
        };
    }

    private boolean matchCondition(final SearchRequest searchRequest,
                                   final ExpressionCondition condition,
                                   final Map<String, Val> values) {
        final Optional<ConditionEvaluator> optionalEvaluator = evaluator(searchRequest, condition);
        if (optionalEvaluator.isEmpty()) {
            return false;
        }
        final ConditionEvaluator evaluator = optionalEvaluator.get();
        final List<String> fields = evaluator.getFields();
        final Val[] row = new Val[fields.size()];
        for (int i = 0; i < row.length; i++) {
            row[i] = values.getOrDefault(fields.get(i), ValNull.INSTANCE);
        }
        return evaluator.test(row);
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

    // Whether a part of an expression has an enabled condition item.
    private static boolean hasCondition(final ExpressionItem item) {
        return switch (item) {
            case null -> false;
            case final ExpressionCondition condition -> condition.enabled();
            case final ExpressionOperator operator -> operator.enabled()
                                                       && operator.getEnabledChildren()
                                                               .stream()
                                                               .anyMatch(LuceneMemoryIndex::hasCondition);
            default -> false;
        };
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
                final IndexFieldCache indexFieldCache = (key, fieldName) -> cachedFields.get(fieldName).orElse(null);
                final SearchExpressionQueryBuilder searchExpressionQueryBuilder =
                        searchExpressionQueryBuilderFactory.create(
                                searchRequest.getQuery().getDataSource(),
                                indexFieldCache,
                                searchRequest.getDateTimeSettings());
                query = searchExpressionQueryBuilder.buildQuery(item instanceof final ExpressionOperator operator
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
