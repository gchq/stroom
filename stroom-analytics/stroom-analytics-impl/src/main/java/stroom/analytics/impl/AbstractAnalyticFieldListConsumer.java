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

import stroom.query.api.SearchRequest;
import stroom.query.common.v2.StringFieldValue;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.FieldValues;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValuesConsumer;
import stroom.search.extraction.AnalyticFieldListConsumer;
import stroom.search.extraction.FieldValue;
import stroom.search.extraction.FieldValueExtractor;
import stroom.search.extraction.FieldValueRows;
import stroom.search.extraction.MemoryIndex;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

abstract class AbstractAnalyticFieldListConsumer implements AnalyticFieldListConsumer {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(AbstractAnalyticFieldListConsumer.class);

    // The rules and fields that have been warned of, so that the log has each once until Stroom restarts, though a
    // rule makes a consumer for each stream.
    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();

    private final SearchRequest searchRequest;
    // The fields of the rows that the consumer of values is given.
    private final FieldIndex fieldIndex;
    private final FieldValueExtractor fieldValueExtractor;
    // Lays out the values of each event as a row. A rule has no search to warn of a field with more than one value
    // where it can't, so it gives the first and warns in the log.
    private final FieldValueRows fieldValueRows;
    private final ValuesConsumer valuesConsumer;
    private final MemoryIndex memoryIndex;
    private final Long minEventId;
    private final Predicate<Val[]> valFilter;

    private long eventId;

    AbstractAnalyticFieldListConsumer(final String ruleIdentity,
                                      final SearchRequest searchRequest,
                                      final FieldIndex fieldIndex,
                                      final FieldValueExtractor fieldValueExtractor,
                                      final ValuesConsumer valuesConsumer,
                                      final MemoryIndex memoryIndex,
                                      final Long minEventId,
                                      final Predicate<Val[]> valFilter) {
        this.searchRequest = searchRequest;
        this.fieldIndex = fieldIndex;
        this.fieldValueExtractor = fieldValueExtractor;
        this.fieldValueRows = new FieldValueRows(fieldIndex,
                fieldValueExtractor,
                fieldName -> warn(ruleIdentity, fieldName),
                null);
        this.valuesConsumer = valuesConsumer;
        this.memoryIndex = memoryIndex;
        this.minEventId = minEventId;
        this.valFilter = valFilter;
    }

    @Override
    public void acceptFieldValues(final List<FieldValue> fieldValues) {
        eventId++;

        // Filter events if we have already added them to LMDB.
        if (minEventId == null || minEventId <= eventId) {

            // See if this set of fields matches the rule expression.
            if (memoryIndex.match(searchRequest, fieldValues)) {
                // We have a match so pass the values on to the receiver.
                final Val[] values = fieldValueRows.row(fieldValues);

                if (valFilter.test(values)) {
                    valuesConsumer.accept(Val.of(values));
                }
            }
        }
    }

    // Before, a rule read the last value of such a field, so its owner may need to set the field as having many.
    private static void warn(final String ruleIdentity, final String fieldName) {
        if (WARNED.add(ruleIdentity + "\n" + fieldName)) {
            LOGGER.warn("Rule {}: {}", ruleIdentity, FieldValues.tooManyMessage(fieldName));
        }
    }

    @Override
    public void acceptStringValues(final List<StringFieldValue> stringValues) {
        acceptFieldValues(fieldValueExtractor.convert(stringValues));
    }
}
