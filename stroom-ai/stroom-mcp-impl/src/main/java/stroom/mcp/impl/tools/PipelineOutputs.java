/*
 * Copyright 2026 Crown Copyright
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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.processing.MergedPipeline;
import stroom.ai.impl.tools.processing.MergedPipeline.ElementProperty;
import stroom.data.shared.StreamTypeNames;
import stroom.docref.DocRef;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// What processing a stream with a pipeline writes, read from its elements and properties as Stroom runs it: an output
/// stream (and of which type), Kafka messages, or an index, for the processing write tools to share.
class PipelineOutputs {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(PipelineOutputs.class);

    /// The element types that index what they are given.
    static final Set<String> INDEXING_ELEMENTS = Set.of("IndexingFilter", "ElasticIndexingFilter");
    /// The stream type a pipeline is taken to write when its stream appender doesn't say.
    static final String EVENTS = "Events";

    private final PipelineShapes pipelineShapes;

    /// @param pipelineShapes Reads a pipeline as Stroom runs it.
    @Inject
    PipelineOutputs(final PipelineShapes pipelineShapes) {
        this.pipelineShapes = pipelineShapes;
    }

    /// @param pipelineUuid A pipeline.
    /// @return It as Stroom runs it.
    /// @throws PipelineUnreadableException if Stroom can't load it, or the user may not read it.
    MergedPipeline merged(final String pipelineUuid) {
        return pipelineShapes.merged(pipelineUuid);
    }

    /// @param pipelineUuid A pipeline.
    /// @return The stream type it writes, from its stream appender (Events, Reference, Records, ...); Events when
    /// it doesn't say, or the pipeline can't be read.
    String outputStreamType(final String pipelineUuid) {
        final MergedPipeline merged;
        try {
            merged = pipelineShapes.merged(pipelineUuid);
        } catch (final RuntimeException e) {
            LOGGER.debug("Unable to read the output stream type of {}", pipelineUuid, e);
            return EVENTS;
        }
        final Map<String, String> types = merged.elements();
        for (final Map.Entry<ElementProperty, Object> entry : merged.properties().entrySet()) {
            final ElementProperty property = entry.getKey();
            if ("StreamAppender".equals(types.get(property.element()))
                && "streamType".equals(property.name())
                && entry.getValue() != null
                && !String.valueOf(entry.getValue()).isEmpty()) {
                return String.valueOf(entry.getValue());
            }
        }
        return EVENTS;
    }

    /// @param pipelineUuid A pipeline.
    /// @return The feed its stream appender writes to, by name; empty when it names none (its output goes into the
    /// input's feed), or the pipeline can't be read.
    Optional<String> outputFeed(final String pipelineUuid) {
        final MergedPipeline merged;
        try {
            merged = pipelineShapes.merged(pipelineUuid);
        } catch (final RuntimeException e) {
            LOGGER.debug("Unable to read the output feed of {}", pipelineUuid, e);
            return Optional.empty();
        }
        final Map<String, String> types = merged.elements();
        for (final Map.Entry<ElementProperty, Object> entry : merged.properties().entrySet()) {
            final ElementProperty property = entry.getKey();
            if ("StreamAppender".equals(types.get(property.element())) && "feed".equals(property.name())) {
                final Object value = entry.getValue();
                final String name = value instanceof final DocRef ref
                        ? ref.getName()
                        : value instanceof final Map<?, ?> map
                                ? NullSafe.get(map.get("name"), String::valueOf)
                                : null;
                if (NullSafe.isNonBlankString(name)) {
                    return Optional.of(name);
                }
            }
        }
        return Optional.empty();
    }

    /// Whether processing a stream gives an output stream: a StreamAppender, and no indexing. An indexing
    /// pipeline, or one that sends elsewhere (Kafka, say), writes only an Error stream, and only when something
    /// went wrong.
    ///
    /// @param pipelineUuid A pipeline.
    /// @return True if it writes an output stream, or it can't be read.
    boolean writesOutput(final String pipelineUuid) {
        final Collection<String> types;
        try {
            types = pipelineShapes.merged(pipelineUuid).elements().values();
        } catch (final RuntimeException e) {
            LOGGER.debug("Unable to read whether {} writes an output stream", pipelineUuid, e);
            return true;
        }
        return types.contains("StreamAppender") && types.stream().noneMatch(INDEXING_ELEMENTS::contains);
    }

    /// @param pipelineUuid A pipeline.
    /// @return True if it sends to Kafka; false if it doesn't, or it can't be read.
    boolean sendsToKafka(final String pipelineUuid) {
        try {
            return pipelineShapes.merged(pipelineUuid).elements().containsValue("StandardKafkaProducer");
        } catch (final RuntimeException e) {
            LOGGER.debug("Unable to read whether {} sends to Kafka", pipelineUuid, e);
            return false;
        }
    }

    /// What a pipeline processes once promoted, by its stage ([PipelineShapes]): a translation (events or discovery)
    /// reads its source feeds' Raw Events, a reference translation their Raw Reference, an indexing or forwarding
    /// (CEF, Kafka) pipeline the Events of the events pipeline it follows, and a context loader nothing (another
    /// pipeline's reference lookups run it).
    ///
    /// @param pipelineUuid A pipeline.
    /// @return What it reads; [Reads#UNKNOWN] for another stage, or one that can't be read.
    Reads reads(final String pipelineUuid) {
        final String stage;
        try {
            stage = pipelineShapes.shape(pipelineUuid).stage();
        } catch (final RuntimeException e) {
            LOGGER.debug("Unable to read what {} reads", pipelineUuid, e);
            return Reads.UNKNOWN;
        }
        return switch (NullSafe.string(stage)) {
            case "translation", "discovery" -> Reads.RAW_EVENTS;
            case "reference" -> Reads.RAW_REFERENCE;
            case "indexing", "forwarding" -> Reads.EVENTS;
            case "loader" -> Reads.NOTHING;
            default -> Reads.UNKNOWN;
        };
    }

    /// @param pipelineUuid A pipeline.
    /// @return True if it translates raw events into Events (its stage is translation); false if not, or it can't be
    /// read.
    boolean translatesEvents(final String pipelineUuid) {
        try {
            return "translation".equals(pipelineShapes.shape(pipelineUuid).stage());
        } catch (final RuntimeException e) {
            LOGGER.debug("Unable to read whether {} translates events", pipelineUuid, e);
            return false;
        }
    }

    /// @param pipelineUuid A pipeline.
    /// @return True if it indexes (Lucene or Elasticsearch).
    /// @throws PipelineUnreadableException if Stroom can't load the pipeline.
    boolean isIndexing(final String pipelineUuid) {
        return pipelineShapes.merged(pipelineUuid).elements().values().stream()
                .anyMatch(INDEXING_ELEMENTS::contains);
    }


    // --------------------------------------------------------------------------------


    /// What a pipeline processes once promoted ([#reads]).
    enum Reads {
        /// The Events of the events pipeline it follows (indexing, forwarding).
        EVENTS(PipelineOutputs.EVENTS),
        /// Its source feeds' raw events (an events or discovery translation).
        RAW_EVENTS(StreamTypeNames.RAW_EVENTS),
        /// Its source feeds' raw reference data (a reference translation).
        RAW_REFERENCE(StreamTypeNames.RAW_REFERENCE),
        /// Nothing of its own: a context loader, run by another pipeline's reference lookups.
        NOTHING(null),
        /// Not told by its stage: read from its samples as before.
        UNKNOWN(null);

        private final String streamType;

        Reads(final String streamType) {
            this.streamType = streamType;
        }

        /// @return The stream type it reads, or null for [#NOTHING] and [#UNKNOWN].
        String streamType() {
            return streamType;
        }
    }
}
