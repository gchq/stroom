/*
 * Copyright 2019 Crown Copyright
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

package stroom.search.solr.search;

import stroom.docref.DocRef;
import stroom.index.shared.IndexConstants;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.IndexField;
import stroom.query.common.v2.ConditionErrors;
import stroom.query.common.v2.Coprocessors;
import stroom.query.common.v2.ExpressionPredicateFactory;
import stroom.query.common.v2.IndexFieldCache;
import stroom.query.common.v2.IndexSearchPlan;
import stroom.query.common.v2.LeftOutLog;
import stroom.query.common.v2.WhereCheck;
import stroom.query.common.v2.WhereCheck.Outcome;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValBoolean;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValDouble;
import stroom.query.language.functions.ValErr;
import stroom.query.language.functions.ValFloat;
import stroom.query.language.functions.ValInteger;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValString;
import stroom.query.language.functions.ValuesConsumer;
import stroom.query.language.functions.ref.ErrorConsumer;
import stroom.query.language.functions.ref.LeftOut;
import stroom.search.solr.SolrIndexClientCache;
import stroom.search.solr.shared.SolrConnectionConfig;
import stroom.search.solr.shared.SolrIndexDoc;
import stroom.task.api.TaskContext;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import jakarta.inject.Inject;
import org.apache.solr.client.solrj.SolrServerException;
import org.apache.solr.client.solrj.response.FastStreamingDocsCallback;
import org.apache.solr.client.solrj.response.QueryResponse;
import org.apache.solr.client.solrj.response.StreamingResponseCallback;
import org.apache.solr.common.SolrDocument;
import org.apache.solr.common.params.SolrParams;
import org.apache.solr.common.util.DataEntry;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

public class SolrSearchTaskHandler {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(SolrSearchTaskHandler.class);

    private final SolrIndexClientCache solrIndexClientCache;
    private final IndexFieldCache indexFieldCache;
    private final CountDownLatch completionLatch = new CountDownLatch(1);

    @Inject
    SolrSearchTaskHandler(final SolrIndexClientCache solrIndexClientCache,
                          final IndexFieldCache indexFieldCache) {
        this.solrIndexClientCache = solrIndexClientCache;
        this.indexFieldCache = indexFieldCache;
    }

    public void search(final TaskContext taskContext,
                       final DocRef indexDocRef,
                       final SolrIndexDoc solrIndexDoc,
                       final SolrParams solrParams,
                       final FieldIndex fieldIndex,
                       final ValuesConsumer valuesConsumer,
                       final ErrorConsumer errorConsumer,
                       final LongAdder hitCount,
                       final WhereCheck check,
                       final LeftOut leftOut) {
        if (!Thread.currentThread().isInterrupted()) {
            taskContext.reset();
            taskContext.info(() -> "Searching Solr index");

            // Start searching.
            searchIndex(indexDocRef,
                    solrIndexDoc,
                    solrParams,
                    fieldIndex,
                    valuesConsumer,
                    errorConsumer,
                    hitCount,
                    check,
                    leftOut);
        }
    }

    private void searchIndex(final DocRef indexDocRef,
                             final SolrIndexDoc solrIndexDoc,
                             final SolrParams solrParams,
                             final FieldIndex fieldIndex,
                             final ValuesConsumer valuesConsumer,
                             final ErrorConsumer errorConsumer,
                             final LongAdder hitCount,
                             final WhereCheck check,
                             final LeftOut leftOut) {
        final SolrConnectionConfig connectionConfig = solrIndexDoc.getSolrConnectionConfig();

        // If there is an error building the query then it will be null here.
        try {
            LOGGER.logDurationIfDebugEnabled(
                    () -> {
//                            try {
//                                fastStreamingDocsSearch(task, solrIndex, connectionConfig);
//                            } catch (final RuntimeException e) {
//                                complete.set(true);
//                                error(task, e.getMessage(), e);
//                            }

                        try {
                            streamingSearch(
                                    indexDocRef,
                                    solrParams,
                                    fieldIndex,
                                    valuesConsumer,
                                    errorConsumer,
                                    hitCount,
                                    solrIndexDoc,
                                    connectionConfig,
                                    check,
                                    leftOut);
                        } catch (final RuntimeException e) {
                            error(errorConsumer, e);
                        } finally {
                            completionLatch.countDown();
                        }
                    },
                    () -> "searcher.search()");
        } catch (final RuntimeException e) {
            error(errorConsumer, e);
        }
    }

    // The names of the Stroom date fields of the row and of the check, whose values Solr may give as milliseconds.
    private Set<String> dateFieldNames(final DocRef indexDocRef, final String[] fieldNames, final WhereCheck check) {
        final Set<String> names = new HashSet<>();
        for (final String fieldName : fieldNames) {
            if (fieldName != null) {
                names.add(fieldName);
            }
        }
        if (check != null) {
            names.addAll(check.getFields());
        }
        final Set<String> dateFieldNames = new HashSet<>();
        for (final String name : names) {
            final IndexField indexField = indexFieldCache.get(indexDocRef, name);
            if (indexField != null && FieldType.DATE.equals(indexField.getFldType())) {
                dateFieldNames.add(name);
            }
        }
        return dateFieldNames;
    }

    private String[] getStoredFieldNames(final DocRef indexDocRef,
                                         final FieldIndex fieldIndex) {
        final String[] storedFieldNames = new String[fieldIndex.size()];
        for (int i = 0; i < storedFieldNames.length; i++) {
            final String fieldName = fieldIndex.getField(i);
            if (fieldName != null) {
                final IndexField indexField = indexFieldCache.get(indexDocRef, fieldName);
                if (indexField != null && indexField.isStored()) {
                    storedFieldNames[i] = fieldName;
                }
            }
        }
        return storedFieldNames;
    }

//    private void fastStreamingDocsSearch(final CachedSolrIndex solrIndex,
//                                         final SolrParams solrParams,
//                                         final FieldIndex fieldIndex,
//                                         final ValuesConsumer valuesConsumer,
//                                         final ErrorConsumer errorConsumer,
//                                         final AtomicLong hitCount,
//                                         final SolrIndexDoc solrIndexDoc,
//                                         final SolrConnectionConfig connectionConfig) {
//        final String[] fieldNames = getStoredFieldNames(solrIndex.getFieldsMap(), fieldIndex);
//
//        final Callback2 callback = new Callback2(
//                hitCount,
//                fieldNames,
//                valuesConsumer,
//                errorConsumer);
//        solrIndexClientCache.context(connectionConfig, solrClient -> {
//            try {
//                final QueryResponse response = solrClient.queryAndStreamResponse(solrIndexDoc.getCollection(),
//                        solrParams,
//                        callback);
//                LOGGER.debug(() -> "fastStreamingDocsSearch() - response=" + response);
//            } catch (final SolrServerException | IOException | RuntimeException e) {
//                error(errorConsumer, e);
//            }
//        });
//    }

    private void streamingSearch(final DocRef indexDocRef,
                                 final SolrParams solrParams,
                                 final FieldIndex fieldIndex,
                                 final ValuesConsumer valuesConsumer,
                                 final ErrorConsumer errorConsumer,
                                 final LongAdder hitCount,
                                 final SolrIndexDoc solrIndexDoc,
                                 final SolrConnectionConfig connectionConfig,
                                 final WhereCheck check,
                                 final LeftOut leftOut) {

        final String[] fieldNames = getStoredFieldNames(indexDocRef, fieldIndex);

        final Callback callback = new Callback(
                hitCount,
                fieldNames,
                dateFieldNames(indexDocRef, fieldNames, check),
                valuesConsumer,
                errorConsumer,
                check,
                leftOut);
        solrIndexClientCache.context(connectionConfig, solrClient -> {
            try {
                final QueryResponse response = solrClient.queryAndStreamResponse(solrIndexDoc.getCollection(),
                        solrParams,
                        callback);
                final DocListInfo docListInfo = callback.getDocListInfo();
                LOGGER.debug(() -> "streamingSearch() - response=" + response);
                LOGGER.debug(() -> "hitCount=" + hitCount.longValue());
//                LOGGER.debug(() -> "documentCount=" + task.getTracker().getDocumentCount());

                // Make sure we got back what we expected to.
                if (docListInfo == null) {
                    throw new SolrServerException("docListInfo is null");
                }
//                else if (docListInfo.getNumFound() != task.getTracker().getDocumentCount()) {
//                    throw new SolrServerException(
//                    "Unexpected hit count - numFound=" + docListInfo.getNumFound() +
//                    " hitCount=" + task.getTracker().getHitCount());
//                }

            } catch (final SolrServerException | IOException | RuntimeException e) {
                error(errorConsumer, e);
            }
        });
    }

    private void error(final ErrorConsumer errorConsumer, final Throwable t) {
        if (errorConsumer == null) {
            LOGGER.error(t::getMessage, t);
        } else {
            errorConsumer.add(t);
        }
    }

    public void awaitCompletion() throws InterruptedException {
        completionLatch.await();
    }

    /// Makes Stroom's check of each hit, for the parts of the `where` that Solr only narrowed or left to it, which
    /// Solr gives every stored value of a field for.
    ///
    /// @param plan         What Solr searches exactly, narrows, or leaves to the check.
    /// @param where        The `where` that Solr searched.
    /// @param coprocessors The coprocessors of the search, which are given the errors of the check.
    /// @return The check, or empty if Solr searched the whole `where` exactly.
    static Optional<WhereCheck> createCheck(final IndexSearchPlan plan,
                                            final ExpressionOperator where,
                                            final Coprocessors coprocessors) {
        return WhereCheck.create(
                where,
                plan::isChecked,
                new FieldIndex(),
                plan::fieldType,
                coprocessors.getExpressionContext().getDateTimeSettings(),
                new ExpressionPredicateFactory(),
                ConditionErrors.where(coprocessors, where));
    }

    /// Gives every value of a field of a hit, as Stroom reads it, for the check.
    ///
    /// @param doc       The hit.
    /// @param fieldName The name of the field.
    /// @param date      Whether the field is a Stroom date, which Solr may give as milliseconds.
    /// @return The values, empty if it has none.
    static List<Val> valuesOf(final SolrDocument doc, final String fieldName, final boolean date) {
        final Collection<Object> values = doc.getFieldValues(fieldName);
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        final List<Val> vals = new ArrayList<>(values.size());
        for (final Object value : values) {
            vals.add(value == null
                    ? ValNull.INSTANCE
                    : toVal(value, date));
        }
        return vals;
    }

    // A value of a hit, as Stroom reads it. A float is a float, which a double would make inexact.
    private static Val toVal(final Object fieldValue, final boolean dateField) {
        if (fieldValue instanceof final Date date) {
            // Solr gives a date field as a date.
            return ValDateTime.ofStored(date.getTime());
        } else if (dateField && fieldValue instanceof final Number millis) {
            // A Stroom date that Solr holds as a number of milliseconds.
            return ValDateTime.ofStored(millis.longValue());
        } else if (fieldValue instanceof final Long l) {
            return ValLong.create(l);
        } else if (fieldValue instanceof final Integer i) {
            return ValInteger.create(i);
        } else if (fieldValue instanceof final Double d) {
            return ValDouble.create(d);
        } else if (fieldValue instanceof final Float f) {
            return ValFloat.create(f);
        } else if (fieldValue instanceof final Boolean b) {
            return ValBoolean.create(b);
        }
        return ValString.create(fieldValue.toString());
    }

    // Package-private for testing.
    static class Callback extends StreamingResponseCallback {

        private final LongAdder hitCount;
        private final String[] fieldNames;
        private final Set<String> dateFieldNames;
        private final ValuesConsumer valuesConsumer;
        private final ErrorConsumer errorConsumer;
        private final WhereCheck check;
        private final LeftOut leftOut;

        private DocListInfo docListInfo;

        Callback(final LongAdder hitCount,
                 final String[] fieldNames,
                 final Set<String> dateFieldNames,
                 final ValuesConsumer valuesConsumer,
                 final ErrorConsumer errorConsumer,
                 final WhereCheck check,
                 final LeftOut leftOut) {
            this.hitCount = hitCount;
            this.fieldNames = fieldNames;
            this.dateFieldNames = dateFieldNames;
            this.valuesConsumer = valuesConsumer;
            this.errorConsumer = errorConsumer;
            this.check = check;
            this.leftOut = leftOut;
        }

        @Override
        public void streamSolrDocument(final SolrDocument doc) {
            try {
                hitCount.increment();

                // Only the hits that pass Stroom's check of what Solr narrowed go on; one whose fields have too many
                // values to check is kept, and counted.
                if (check != null) {
                    final Outcome outcome = check.testAny(field ->
                            valuesOf(doc, field, dateFieldNames.contains(field)));
                    if (outcome == Outcome.LEFT_OUT) {
                        return;
                    } else if (outcome == Outcome.NOT_CHECKED) {
                        notChecked(doc);
                    }
                }

                Val[] values = null;
                for (int i = 0; i < fieldNames.length; i++) {
                    final String fieldName = fieldNames[i];
                    if (fieldName != null) {
                        // Get the ordinal of the field, so values can be mapped by the values receiver
                        final Object fieldValue = doc.getFirstValue(fieldName);
                        if (fieldValue != null) {
                            if (values == null) {
                                values = new Val[fieldNames.length];
                            }

                            values[i] = toVal(fieldValue, dateFieldNames.contains(fieldName));
                        }
                    }
                }

                if (values != null) {
                    valuesConsumer.accept(Val.of(values));
                }
            } catch (final RuntimeException e) {
                error(e);
            }
        }

        private void notChecked(final SolrDocument doc) {
            final String example = "Stream " + doc.getFirstValue(IndexConstants.STREAM_ID) +
                                   ", event " + doc.getFirstValue(IndexConstants.EVENT_ID);
            if (leftOut != null) {
                leftOut.add(WhereCheck.TOO_MANY_VALUES, example);
            } else {
                LeftOutLog.add(WhereCheck.TOO_MANY_VALUES, example);
            }
        }

        @Override
        public void streamDocListInfo(final long numFound, final long start, final Float maxScore) {
            docListInfo = new DocListInfo(numFound, start, maxScore);
            LOGGER.debug(() -> "streamDocListInfo() - " + docListInfo);
        }

        private void error(final Throwable t) {
            if (errorConsumer == null) {
                LOGGER.error(t::getMessage, t);
            } else {
                errorConsumer.add(t);
            }
        }

        DocListInfo getDocListInfo() {
            return docListInfo;
        }
    }

    private static class DocListInfo {

        private final long numFound;
        private final long start;
        private final Float maxScore;

        DocListInfo(final long numFound, final long start, final Float maxScore) {
            this.numFound = numFound;
            this.start = start;
            this.maxScore = maxScore;
        }

        long getNumFound() {
            return numFound;
        }

        long getStart() {
            return start;
        }

        Float getMaxScore() {
            return maxScore;
        }

        @Override
        public String toString() {
            return "DocListInfo{" +
                   "numFound=" + numFound +
                   ", start=" + start +
                   ", maxScore=" + maxScore +
                   '}';
        }
    }

    private static class Callback2 implements FastStreamingDocsCallback {

        final Map<String, Val> map = new HashMap<>();
        private final AtomicLong hitCount;
        private final String[] fieldNames;
        private final ValuesConsumer valuesConsumer;
        private final ErrorConsumer errorConsumer;

        Callback2(final AtomicLong hitCount,
                  final String[] fieldNames,
                  final ValuesConsumer valuesConsumer,
                  final ErrorConsumer errorConsumer) {
            this.hitCount = hitCount;
            this.fieldNames = fieldNames;
            this.valuesConsumer = valuesConsumer;
            this.errorConsumer = errorConsumer;
        }

        @Override
        public Object startDoc(final Object docListObj) {
            hitCount.incrementAndGet();
            LOGGER.debug(() -> "startDoc() - docListObj=" + docListObj);
            return null;
        }

        @Override
        public void field(final DataEntry entry, final Object docObj) {
            if (entry.name() != null && entry.val() != null) {
                final Val val = convertFieldValue(entry);
                map.put(entry.name().toString(), val);
            }
        }

        @Override
        public void endDoc(final Object docObj) {
            if (Thread.currentThread().isInterrupted()) {
                throw new RuntimeException("Interrupted");
            }

            getStoredData(map);
            map.clear();
        }

        private Val convertFieldValue(final DataEntry entry) {
            switch (entry.type()) {
                case BOOL:
                    return ValBoolean.create(entry.boolVal());
                case BYTEARR:
                    return ValErr.create("Byte array not supported");
                case DATE:
                    return ValDateTime.ofStored(entry.longVal());
                case DOUBLE:
                    return ValDouble.create(entry.doubleVal());
                case ENTRY_ITER:
                    final Object object = entry.val();
                    if (object instanceof Collection) {
                        final Collection collection = (Collection) object;
                        if (collection.size() > 1) {
                            return ValErr.create("Multi value");
                        } else if (collection.size() == 1) {
                            return ValString.create(collection.iterator().next().toString());
                        }
                    }
                    return ValString.create(entry.strValue());
//                return ValErr.create("Entry iterator not supported");
                case FLOAT:
                    return ValDouble.create(entry.floatVal());
                case INT:
                    return ValInteger.create(entry.intVal());
                case JAVA_OBJ:
                    return ValString.create(entry.strValue());
//                return ValErr.create("Java object not supported");
                case KEYVAL_ITER:
                    return ValString.create(entry.strValue());
//                return ValErr.create("Key value iterator not supported");
                case LONG:
                    return ValLong.create(entry.longVal());
                case NULL:
                    return ValNull.INSTANCE;
                case STR:
                    return ValString.create(entry.strValue());
            }
            return ValErr.create("Unknown type");
        }

        /**
         * This method takes a list of document id's and extracts the stored fields
         * that are required for data display. In some cases such as batch search we
         * only want to get stream and event ids, in these cases no values are
         * retrieved, only stream and event ids.
         */
        private void getStoredData(final Map<String, Val> valueMap) {
            try {
                Val[] values = null;

                for (int i = 0; i < fieldNames.length; i++) {
                    final String fieldName = fieldNames[i];
                    // If the field is not in fact stored then it will be null here.
                    if (fieldName != null) {
                        final Val value = valueMap.get(fieldName);
                        if (value != null) {
                            if (values == null) {
                                values = new Val[fieldNames.length];
                            }
                            values[i] = value;
                        }
                    }
                }

                if (values != null) {
                    valuesConsumer.accept(Val.of(values));
                }
            } catch (final RuntimeException e) {
                error(e);
            }
        }

        private void error(final Throwable t) {
            if (errorConsumer == null) {
                LOGGER.error(t::getMessage, t);
            } else {
                errorConsumer.add(t);
            }
        }
    }
}
