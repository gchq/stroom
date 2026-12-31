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

package stroom.analytics.impl;

import stroom.analytics.impl.AnalyticDataStores.AnalyticDataStore;
import stroom.analytics.shared.AbstractAnalyticRuleDoc;
import stroom.analytics.shared.AnalyticRuleDoc;
import stroom.annotation.shared.AnnotationDecorationFields;
import stroom.expression.matcher.ExpressionMatcher;
import stroom.query.api.Column;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.OffsetRange;
import stroom.query.api.Query;
import stroom.query.api.ResultRequest;
import stroom.query.api.Row;
import stroom.query.api.SearchRequest;
import stroom.query.api.TableResult;
import stroom.query.api.TableResultBuilder;
import stroom.query.api.TableSettings;
import stroom.query.api.TimeFilter;
import stroom.query.api.datasource.QueryField;
import stroom.query.common.v2.Coprocessors;
import stroom.query.common.v2.DateExpressionParser;
import stroom.query.common.v2.DateTermResolver;
import stroom.query.common.v2.ExpressionPredicateFactory;
import stroom.query.common.v2.LmdbDataStore;
import stroom.query.common.v2.SearchProgressLog;
import stroom.query.common.v2.SearchProgressLog.SearchPhase;
import stroom.query.common.v2.TableResultCreator;
import stroom.query.common.v2.TypedTerms;
import stroom.query.common.v2.format.FormatterFactory;
import stroom.query.language.functions.DateUtil;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValString;
import stroom.query.language.functions.ValuesConsumer;
import stroom.query.language.functions.ref.ErrorConsumer;
import stroom.query.language.types.TextReader;
import stroom.search.extraction.ExpressionFilter;
import stroom.search.impl.NodeSearchTask;
import stroom.search.impl.NodeSearchTaskHandler;
import stroom.search.impl.SearchException;
import stroom.security.api.SecurityContext;
import stroom.task.api.ExecutorProvider;
import stroom.task.api.TaskContext;
import stroom.task.api.TaskContextFactory;
import stroom.task.api.TaskTerminatedException;
import stroom.util.concurrent.UncheckedInterruptedException;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.ErrorMessage;
import stroom.util.shared.NullSafe;
import stroom.util.shared.Severity;

import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;


class AnalyticsNodeSearchTaskHandler implements NodeSearchTaskHandler {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(AnalyticsNodeSearchTaskHandler.class);

    private final SecurityContext securityContext;
    private final ExecutorProvider executorProvider;
    private final TaskContextFactory taskContextFactory;
    private final AnalyticDataStores analyticDataStores;
    private final ExpressionPredicateFactory expressionPredicateFactory;

    private final LongAdder hitCount = new LongAdder();
    private final LongAdder extractionCount = new LongAdder();

    private TaskContext parentContext;

    @Inject
    AnalyticsNodeSearchTaskHandler(final SecurityContext securityContext,
                                   final ExecutorProvider executorProvider,
                                   final TaskContextFactory taskContextFactory,
                                   final AnalyticDataStores analyticDataStores,
                                   final ExpressionPredicateFactory expressionPredicateFactory) {
        this.securityContext = securityContext;
        this.executorProvider = executorProvider;
        this.taskContextFactory = taskContextFactory;
        this.analyticDataStores = analyticDataStores;
        this.expressionPredicateFactory = expressionPredicateFactory;
    }

    @Override
    public void search(final TaskContext parentContext,
                       final NodeSearchTask task,
                       final Coprocessors coprocessors) {
        SearchProgressLog.increment(task.getKey(), SearchPhase.CLUSTER_SEARCH_TASK_HANDLER_EXEC);
        this.parentContext = parentContext;
        securityContext.useAsRead(() -> {
            if (!Thread.currentThread().isInterrupted()) {
                parentContext.info(() -> "Initialising...");

                // Start searching.
                doSearch(parentContext, task, task.getQuery(), coprocessors);
            }
        });
    }

    private void doSearch(final TaskContext parentContext,
                          final NodeSearchTask task,
                          final Query query,
                          final Coprocessors coprocessors) {
        parentContext.info(() -> "Searching...");
        LOGGER.debug(() -> "Incoming search request:\n" + query.getExpression().toString());

        // Start searching.
        SearchProgressLog.increment(task.getKey(), SearchPhase.CLUSTER_SEARCH_TASK_HANDLER_SEARCH);

        try {
            final List<CompletableFuture<Void>> futures = new ArrayList<>();
            try {
                final ExpressionOperator expression = createExpression(
                        query.getExpression(), task.getDateTimeSettings());
                final FieldIndex fieldIndex = coprocessors.getFieldIndex();
                final Map<String, QueryField> fieldMap = AnalyticFields.getFieldMap();
                final QueryField[] fieldArray = new QueryField[fieldIndex.size()];
                for (int i = 0; i < fieldArray.length; i++) {
                    final String fieldName = fieldIndex.getField(i);
                    final QueryField field = fieldMap.get(fieldName);
                    if (field == null) {
                        throw new RuntimeException("Field '" + fieldName + "' is not valid for this datasource");
                    } else {
                        fieldArray[i] = field;
                    }
                }

                final ExpressionMatcher expressionMatcher = new ExpressionMatcher(fieldMap);
                final List<AnalyticRuleDoc> currentRules = analyticDataStores.loadAll();
                currentRules.forEach(doc -> {
                    final Runnable runnable = taskContextFactory
                            .childContext(parentContext, "Analytic Search - " + doc.getName(), taskContext ->
                                    searchAnalyticDoc(
                                            task,
                                            doc,
                                            expression,
                                            taskContext,
                                            hitCount,
                                            coprocessors,
                                            coprocessors.getErrorConsumer(),
                                            fieldArray,
                                            expressionMatcher));
                    futures.add(CompletableFuture.runAsync(runnable, executorProvider.get()));
                });
            } catch (final RuntimeException e) {
                coprocessors.getErrorConsumer().add(e);
            }

            // Create a countdown latch to keep updating status until we complete.
            final CountDownLatch complete = new CountDownLatch(1);

            // Wait for all to complete.
            final CompletableFuture<Void> all = CompletableFuture
                    .allOf(futures.toArray(new CompletableFuture[0]));
            all.whenCompleteAsync((r, t) -> complete.countDown(), executorProvider.get());

            // Update status until we complete.
            while (!complete.await(1, TimeUnit.SECONDS)) {
                updateInfo();
            }

            LOGGER.debug(() -> "Complete");
        } catch (final InterruptedException e) {
            LOGGER.trace(e::getMessage, e);
            // Keep interrupting this thread.
            Thread.currentThread().interrupt();
        } catch (final RuntimeException e) {
            throw SearchException.wrap(e);
        }
    }

    /// Makes the expression that the results of rules are matched with: without terms of annotations, which the
    /// results don't have, and with date terms such as `startOfDay()` resolved with the settings of the query. Not
    /// private
    /// so that it can be tested.
    ///
    /// @param expression       The expression of the query, or null.
    /// @param dateTimeSettings The settings of the query, or null to leave date terms as they are.
    /// @return The expression to match with.
    static ExpressionOperator createExpression(final ExpressionOperator expression,
                                               final DateTimeSettings dateTimeSettings) {
        final ExpressionFilter expressionFilter = ExpressionFilter.builder()
                .addPrefixExcludeFilter(AnnotationDecorationFields.ANNOTATION_FIELD_PREFIX)
                .build();
        return DateTermResolver.resolve(
                expressionFilter.copy(expression), List.of(AnalyticFields.TIME_FIELD), dateTimeSettings);
    }

    private void searchAnalyticDoc(final NodeSearchTask task,
                                   final AnalyticRuleDoc doc,
                                   final ExpressionOperator expression,
                                   final TaskContext parentContext,
                                   final LongAdder hitCount,
                                   final ValuesConsumer valuesConsumer,
                                   final ErrorConsumer errorConsumer,
                                   final QueryField[] fieldArray,
                                   final ExpressionMatcher expressionMatcher) {
        try {

            final Optional<AnalyticDataStore> optionalAnalyticDataStore = analyticDataStores.getIfExists(doc);
            if (!parentContext.isTerminated() && optionalAnalyticDataStore.isPresent()) {
                final AnalyticDataStore analyticDataStore = optionalAnalyticDataStore.get();
                final SearchRequest searchRequest = analyticDataStore.getSearchRequest();
                final LmdbDataStore lmdbDataStore = analyticDataStore.getLmdbDataStore();

                try {
                    ResultRequest resultRequest = searchRequest.getResultRequests().getFirst();
                    TableSettings tableSettings = resultRequest.getMappings().getFirst();

                    tableSettings = tableSettings
                            .copy()
                            .maxResults(List.of(1000000L))
                            .build();
                    final List<TableSettings> mappings = List.of(tableSettings);
                    final OffsetRange requestRange = OffsetRange.ZERO_100;
                    final TimeFilter timeFilter = DateExpressionParser
                            .getTimeFilter(
                                    task.getQuery().getTimeRange(),
                                    task.getDateTimeSettings());
                    resultRequest = resultRequest
                            .copy()
                            .mappings(mappings)
                            .requestedRange(requestRange)
                            .timeFilter(timeFilter)
                            .build();

                    final TableResultConsumer tableResultConsumer = new TableResultConsumer(
                            doc, fieldArray, hitCount, valuesConsumer, expression, expressionMatcher, errorConsumer);
                    final FormatterFactory formatterFactory = new FormatterFactory(searchRequest.getDateTimeSettings());
                    final TableResultCreator resultCreator = new TableResultCreator(
                            formatterFactory,
                            expressionPredicateFactory) {
                        @Override
                        public TableResultBuilder createTableResultBuilder() {
                            return tableResultConsumer;
                        }
                    };

                    // Create result.
                    resultCreator.create(lmdbDataStore, resultRequest);
                } catch (final RuntimeException e) {
                    LOGGER.debug(e::getMessage, e);
                    errorConsumer.add(new RuntimeException(
                            "Error getting results for analytic '" +
                            doc.getName() +
                            "' (" +
                            doc.getUuid() +
                            ") - " +
                            e.getMessage(), e));
                }
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(e::getMessage, e);
        }
    }

    @Override
    public void updateInfo() {
        parentContext.info(() -> "Searching... " +
                                 "found "
                                 + hitCount.sum() +
                                 " documents" +
                                 " performed " +
                                 extractionCount.sum() +
                                 " extractions");
    }

    // Not private so that it can be tested.
    static class TableResultConsumer implements TableResultBuilder {

        private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TableResultConsumer.class);

        private final AbstractAnalyticRuleDoc analyticRuleDoc;

        private FieldIndex fieldIndex;
        private final QueryField[] requestedFields;
        private final LongAdder hitCount;
        private final ValuesConsumer consumer;

        // What always and never match.
        private static final ExpressionOperator ALWAYS = ExpressionOperator.builder().build();
        private static final ExpressionOperator NEVER = ExpressionOperator.builder()
                .op(Op.NOT)
                .addOperator(ALWAYS)
                .build();

        private final ExpressionOperator expression;
        private final ExpressionOperator expressionWithNoTime;
        // Whether a row's time is compared, so that a row whose time can't be read may be left out because of it.
        private final boolean searchesByTime;
        private final ExpressionMatcher expressionMatcher;
        private final ErrorConsumer errorConsumer;
        private boolean warnedOfTime;
        // Why the time of the row being added can't be read, if it can't.
        private String timeError;

        private List<Column> columns;

        public TableResultConsumer(final AbstractAnalyticRuleDoc analyticRuleDoc,
                                   final QueryField[] requestedFields,
                                   final LongAdder hitCount,
                                   final ValuesConsumer consumer,
                                   final ExpressionOperator expression,
                                   final ExpressionMatcher expressionMatcher,
                                   final ErrorConsumer errorConsumer) {
            this.analyticRuleDoc = analyticRuleDoc;
            this.requestedFields = requestedFields;
            this.hitCount = hitCount;
            this.consumer = consumer;
            this.expression = expression;
            this.expressionWithNoTime = NullSafe.get(expression, TableResultConsumer::removeTimes);
            this.searchesByTime = hasTimeTerm(expression);
            this.expressionMatcher = expressionMatcher;
            this.errorConsumer = errorConsumer;
        }

        // Makes the expression for a row with no time, which the matcher can't compare an untyped term with. It is not
        // equal to any time, nor is it before or after one, and as an untyped term has no unknown, `!=` and a `not`
        // above one find such a row, as data receipt rules' `!=` does. A typed term is left to the matcher, which
        // reads a missing time as null, so neither `=` nor `!=` finds the row.
        private static ExpressionOperator removeTimes(final ExpressionOperator operator) {
            final List<ExpressionItem> children = new ArrayList<>();
            for (final ExpressionItem child : NullSafe.list(operator.getChildren())) {
                if (child instanceof final ExpressionOperator childOperator) {
                    children.add(removeTimes(childOperator));
                } else if (child instanceof final ExpressionTerm term &&
                           term.enabled() &&
                           comparesTime(term) &&
                           !TypedTerms.isTyped(term)) {
                    children.add(Condition.NOT_EQUALS.equals(term.getCondition())
                            ? ALWAYS
                            : NEVER);
                } else {
                    children.add(child);
                }
            }
            return operator.copy().children(children).build();
        }

        private static boolean comparesTime(final ExpressionTerm term) {
            return AnalyticFields.TIME.equals(term.getField())
                   && !Condition.IS_NULL.equals(term.getCondition())
                   && !Condition.IS_NOT_NULL.equals(term.getCondition());
        }

        @Override
        public TableResultConsumer componentId(final String componentId) {
            return this;
        }

        @Override
        public TableResultConsumer errorMessages(final List<ErrorMessage> errorMessages) {
            for (final ErrorMessage errorMessage : errorMessages) {
                LOGGER.error(errorMessage.toString());
            }
            return this;
        }

        @Override
        public TableResultConsumer columns(final List<Column> columns) {
            this.columns = columns;
            fieldIndex = new FieldIndex();
            columns.forEach(column -> fieldIndex.create(column.getName()));
            if (fieldIndex.getTimeFieldIndex() == -1 && searchesByTime && !warnedOfTime) {
                warnedOfTime = true;
                errorConsumer.add(Severity.WARNING, () -> LogUtil.message(
                        "The results of rule '{}' have no time, as it has no column '{}' or '{}'",
                        analyticRuleDoc.getName(),
                        FieldIndex.DEFAULT_TIME_FIELD_NAME,
                        FieldIndex.FALLBACK_TIME_FIELD_NAME));
            }
            return this;
        }

        // Whether the matcher reads a time for the expression.
        private static boolean hasTimeTerm(final ExpressionItem item) {
            if (item == null || !item.enabled()) {
                return false;
            } else if (item instanceof final ExpressionOperator operator) {
                return NullSafe.list(operator.getChildren())
                        .stream()
                        .anyMatch(TableResultConsumer::hasTimeTerm);
            } else {
                return item instanceof final ExpressionTerm term && comparesTime(term);
            }
        }

        @Override
        public TableResultConsumer addRow(final Row row) {
            try {
                Long time = null;
                timeError = null;
                final int timeFieldIndex = fieldIndex.getTimeFieldIndex();
                if (timeFieldIndex != -1) {
                    time = readTime(row.getValues().get(timeFieldIndex));
                }
                final ExpressionOperator rowExpression = time == null
                        ? expressionWithNoTime
                        : expression;

                // Get value.
                final StringBuilder sb = new StringBuilder();
                for (int j = 0; j < columns.size(); j++) {
                    final Column column = columns.get(j);
                    if (!sb.isEmpty()) {
                        sb.append(", ");
                    }
                    sb.append(column.getName());
                    sb.append(": ");
                    sb.append(row.getValues().get(j));
                }
                final String value = sb.toString();

                final Map<String, Object> attributeMap = new HashMap<>();
                attributeMap.put(AnalyticFields.NAME_FIELD.getFldName(), analyticRuleDoc.getName());
                attributeMap.put(AnalyticFields.UUID_FIELD.getFldName(), analyticRuleDoc.getUuid());
                attributeMap.put(AnalyticFields.TIME_FIELD.getFldName(), time);
                attributeMap.put(AnalyticFields.VALUE_FIELD.getFldName(), value);

                final boolean matches = expressionMatcher.match(attributeMap, rowExpression);
                // A row that is found has no time, and one that isn't may be left out because it has none.
                if (timeError != null && (matches || searchesByTime)) {
                    warnOfTime(timeError);
                }
                if (matches) {
                    hitCount.increment();
                    final Val[] values = new Val[requestedFields.length];
                    for (int i = 0; i < requestedFields.length; i++) {
                        final QueryField field = requestedFields[i];
                        if (field.equals(AnalyticFields.NAME_FIELD)) {
                            values[i] = ValString.create(analyticRuleDoc.getName());
                        } else if (field.equals(AnalyticFields.UUID_FIELD)) {
                            values[i] = ValString.create(analyticRuleDoc.getUuid());
                        } else if (field.equals(AnalyticFields.TIME_FIELD)) {
                            if (time == null) {
                                values[i] = ValNull.INSTANCE;
                            } else {
                                values[i] = ValDateTime.create(time);
                            }
                        } else if (field.equals(AnalyticFields.VALUE_FIELD)) {
                            values[i] = ValString.create(value);
                        }
                    }
                    consumer.accept(values);
                }

            } catch (final TaskTerminatedException | UncheckedInterruptedException e) {
                LOGGER.debug(e::getMessage, e);
                throw e;
            } catch (final RuntimeException e) {
                LOGGER.error(e::getMessage, e);
                throw e;
            }

            return this;
        }

        // A row may have no time, or text that is not a date, but is still a result.
        private Long readTime(final String value) {
            try {
                final long time = DateUtil.parseNormalDateTimeString(value);
                if (time < TextReader.MIN_DATE_TIME.toEpochMilli() || time > TextReader.MAX_DATE_TIME.toEpochMilli()) {
                    throw new IllegalArgumentException("'" + value + "' is not in the years 1 to 9999");
                }
                return time;
            } catch (final IllegalArgumentException e) {
                LOGGER.debug(e::getMessage, e);
                if (NullSafe.isNonBlankString(value)) {
                    timeError = e.getMessage();
                }
                return null;
            }
        }

        // Only once, as it could be so in every row, such as when the column has a format of its own.
        private void warnOfTime(final String error) {
            if (!warnedOfTime) {
                warnedOfTime = true;
                errorConsumer.add(Severity.WARNING, () -> LogUtil.message(
                        "Some results of rule '{}' have no time, as their times can't be read: {}",
                        analyticRuleDoc.getName(), error));
            }
        }

        @Override
        public TableResultConsumer resultRange(final OffsetRange resultRange) {
            return this;
        }

        @Override
        public TableResultConsumer totalResults(final Long totalResults) {
            return this;
        }

        @Override
        public TableResult build() {
            return null;
        }
    }
}
