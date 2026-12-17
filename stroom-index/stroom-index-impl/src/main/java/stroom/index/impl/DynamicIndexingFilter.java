/*
 * Copyright 2016 Crown Copyright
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

package stroom.index.impl;

import stroom.docref.DocRef;
import stroom.index.shared.AllPartition;
import stroom.index.shared.IndexFieldImpl;
import stroom.index.shared.IndexShardKey;
import stroom.index.shared.LuceneIndexDoc;
import stroom.index.shared.Partition;
import stroom.index.shared.TimePartition;
import stroom.pipeline.LocationFactoryProxy;
import stroom.pipeline.errorhandler.ErrorReceiverProxy;
import stroom.pipeline.errorhandler.LoggedException;
import stroom.pipeline.factory.ConfigurableElement;
import stroom.pipeline.factory.PipelineProperty;
import stroom.pipeline.factory.PipelinePropertyDocRef;
import stroom.pipeline.shared.data.PipelineElementType;
import stroom.pipeline.shared.data.PipelineElementType.Category;
import stroom.pipeline.state.MetaHolder;
import stroom.query.api.datasource.IndexField;
import stroom.query.language.functions.Millis;
import stroom.search.extraction.AbstractFieldFilter;
import stroom.search.extraction.FieldValue;
import stroom.svg.shared.SvgImage;
import stroom.util.CharBuffer;
import stroom.util.shared.Severity;

import jakarta.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.xml.sax.Locator;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;

/**
 * The index filter... takes the index XML and builds the LUCENE documents
 */
@ConfigurableElement(
        type = "DynamicIndexingFilter",
        category = Category.FILTER,
        description = """
                A filter to send source data to an index.
                """,
        roles = {
                PipelineElementType.ROLE_TARGET,
                PipelineElementType.ROLE_HAS_TARGETS,
                PipelineElementType.VISABILITY_SIMPLE},
        icon = SvgImage.PIPELINE_INDEX)
class DynamicIndexingFilter extends AbstractFieldFilter {

    private static final Logger LOGGER = LoggerFactory.getLogger(DynamicIndexingFilter.class);

    private final MetaHolder metaHolder;
    private final LocationFactoryProxy locationFactory;
    private final Indexer indexer;
    private final ErrorReceiverProxy errorReceiverProxy;
    private final IndexFieldService indexFieldService;
    private final LuceneIndexDocCache luceneIndexDocCache;
    private final PipelinePendingStreams pipelinePendingStreams;
    private final CharBuffer debugBuffer = new CharBuffer(10);
    private DocRef indexRef;
    private LuceneIndexDoc index;
    private final TimePartitionFactory timePartitionFactory = new TimePartitionFactory();
    private final NavigableMap<Long, TimePartition> timePartitionTreeMap = new TreeMap<>();
    private final Map<Partition, IndexShardKey> indexShardKeyMap = new HashMap<>();

    private PendingStreamTracker pendingStreamTracker;
    private boolean recordingPendingStreams;

    private Locator locator;

    private Long currentEventTime;
    private Partition defaultPartition;

    private final Set<IndexField> foundFields = new HashSet<>();

    @Inject
    DynamicIndexingFilter(final MetaHolder metaHolder,
                          final LocationFactoryProxy locationFactory,
                          final Indexer indexer,
                          final ErrorReceiverProxy errorReceiverProxy,
                          final IndexFieldService indexFieldService,
                          final LuceneIndexDocCache luceneIndexDocCache,
                          final PipelinePendingStreams pipelinePendingStreams) {
        super(locationFactory, errorReceiverProxy);
        this.metaHolder = metaHolder;
        this.locationFactory = locationFactory;
        this.indexer = indexer;
        this.errorReceiverProxy = errorReceiverProxy;
        this.indexFieldService = indexFieldService;
        this.luceneIndexDocCache = luceneIndexDocCache;
        this.pipelinePendingStreams = pipelinePendingStreams;
    }

    /**
     * Initialise
     */
    @Override
    public void startProcessing() {
        try {
            if (indexRef == null) {
                log(Severity.FATAL_ERROR, "Index has not been set", null);
                throw LoggedException.create("Index has not been set");
            }

            // Get the index and index fields from the cache.
            index = luceneIndexDocCache.get(indexRef);
            if (index == null) {
                log(Severity.FATAL_ERROR, "Unable to load index", null);
                throw LoggedException.create("Unable to load index");
            }

            // Create a key to create shards with.
            if (metaHolder == null
                || metaHolder.getMeta() == null
                || !index.getPartitionBy().isTimeBased()) {
                // The index is not partitioned by time, or there is no stream (many tests don't use
                // streams), so just create a basic key.
                final Partition partition = AllPartition.INSTANCE;
                defaultPartition = partition;
                final IndexShardKey indexShardKey = IndexShardKey.createKey(index, partition);
                indexShardKeyMap.put(indexShardKey.getPartition(), indexShardKey);
            } else {
                final long metaCreateMs = metaHolder.getMeta().getCreateMs();
                final TimePartition timePartition = timePartitionFactory.create(index, metaCreateMs);
                defaultPartition = timePartition;
                final IndexShardKey indexShardKey = IndexShardKey.createKey(index, timePartition);
                indexShardKeyMap.put(indexShardKey.getPartition(), indexShardKey);
                timePartitionTreeMap.put(timePartition.getPartitionFromTime(), timePartition);
            }

            // Begin recording which shards hold documents of this stream that are not yet committed.
            try {
                pendingStreamTracker = pipelinePendingStreams.start();
                recordingPendingStreams = true;
            } catch (final RuntimeException e) {
                log(Severity.FATAL_ERROR, e.getMessage(), e);
                throw LoggedException.wrap(e);
            }
        } finally {
            super.startProcessing();
        }
    }

    @Override
    public void endProcessing() {
        try {
            flushFields();
            endPendingStream();
        } finally {
            super.endProcessing();
        }
    }

    // Ends the record of this stream's uncommitted documents. If a shard the stream was written to has
    // lost its documents the stream has not been indexed, which must be reported.
    private void endPendingStream() {
        if (recordingPendingStreams) {
            recordingPendingStreams = false;
            boolean complete;
            try {
                complete = pipelinePendingStreams.end();
            } catch (final RuntimeException e) {
                LOGGER.error(e.getMessage(), e);
                complete = false;
            }
            if (!complete) {
                final String message = "The stream has not been indexed in full as an index shard it was " +
                                       "written to failed to commit or was lost. Its documents will be " +
                                       "removed from the index and it will be indexed again.";
                log(Severity.FATAL_ERROR, message, null);
                throw LoggedException.create(message);
            }
        }
    }

    private void flushFields() {
        try {
            // Flush found fields to the index.
            indexFieldService.addFields(indexRef, foundFields);
            foundFields.clear();
        } catch (final RuntimeException e) {
            LOGGER.error("Error updating fields for: " + indexRef + " " + e.getMessage(), e);
        }
    }

    /**
     * Sets the locator to use when reporting errors.
     *
     * @param locator The locator to use.
     */
    @Override
    public void setDocumentLocator(final Locator locator) {
        this.locator = locator;
        super.setDocumentLocator(locator);
    }

    @Override
    protected void processFields(final List<FieldValue> fieldValues) {
        final IndexDocument document = new IndexDocument();
        final Set<String> repeatedNames = repeatedNames(fieldValues);
        for (final FieldValue fieldValue : fieldValues) {
            final IndexField indexField = fieldValue.field();
            // A field that a document has more than one value of is marked as having many, which is never undone.
            foundFields.add(repeatedNames.contains(indexField.getFldName()) && !indexField.isManyValues()
                    ? new IndexFieldImpl.Builder(indexField).manyValues(true).build()
                    : indexField);
            if (foundFields.size() > 10_000) {
                flushFields();
            }

            if (indexField.isIndexed() || indexField.isStored()) {
                // Set the current event time if this is a recognised event time field.
                if (currentEventTime == null && indexField.getFldName().equals(index.getTimeField())) {
                    currentEventTime = Millis.cutOff(fieldValue.value());
                }

                // Output some debug.
                if (LOGGER.isDebugEnabled()) {
                    debugBuffer.append("processIndexContent() - Adding to index indexName=");
                    debugBuffer.append(indexRef.getName());
                    debugBuffer.append(" name=");
                    debugBuffer.append(fieldValue.field().getFldName());
                    debugBuffer.append(" value=");
                    debugBuffer.append(fieldValue.value());

                    final String debug = debugBuffer.toString();
                    debugBuffer.clear();

                    LOGGER.debug(debug);
                }

                document.add(fieldValue);
            }
        }

        if (!document.getValues().isEmpty()) {
            try {
                Partition partition = defaultPartition;
                // Only choose a partition by event time if the index is partitioned by time.
                if (currentEventTime != null && index.getPartitionBy().isTimeBased()) {
                    final Entry<Long, TimePartition> entry = timePartitionTreeMap.floorEntry(currentEventTime);
                    if (entry != null &&
                        entry.getValue().getPartitionFromTime() <= currentEventTime &&
                        entry.getValue().getPartitionToTime() > currentEventTime) {
                        partition = entry.getValue();

                    } else {
                        final TimePartition timePartition = timePartitionFactory.create(index, currentEventTime);
                        timePartitionTreeMap.put(timePartition.getPartitionFromTime(), timePartition);
                        partition = timePartition;
                    }
                }

                final IndexShardKey indexShardKey =
                        indexShardKeyMap.computeIfAbsent(partition, k -> IndexShardKey.createKey(index, k));

                indexer.addDocument(indexShardKey, document, pendingStreamTracker);
            } catch (final RuntimeException e) {
                // The stream is now part indexed, so have what was indexed removed and the task run again.
                try {
                    pipelinePendingStreams.fail();
                } catch (final RuntimeException e2) {
                    LOGGER.error(e2.getMessage(), e2);
                }
                log(Severity.FATAL_ERROR, e.getMessage(), e);
                // Terminate processing as this is a fatal error.
                throw LoggedException.wrap(e);
            }
        }
    }

    /// Gives the names of the fields that a document has more than one value of.
    ///
    /// @param fieldValues The values of the document.
    /// @return The names.
    static Set<String> repeatedNames(final List<FieldValue> fieldValues) {
        final Set<String> seen = new HashSet<>();
        final Set<String> repeated = new HashSet<>();
        for (final FieldValue fieldValue : fieldValues) {
            final String name = fieldValue.field().getFldName();
            if (!seen.add(name)) {
                repeated.add(name);
            }
        }
        return repeated;
    }

    @PipelineProperty(description = "The index to send records to.", displayPriority = 1)
    @PipelinePropertyDocRef(types = stroom.index.shared.LuceneIndexDoc.TYPE)
    public void setIndex(final DocRef indexRef) {
        this.indexRef = indexRef;
    }

    private void log(final Severity severity, final String message, final Exception e) {
        errorReceiverProxy.log(severity, locationFactory.create(locator), getElementId(), message, e);
    }
}
