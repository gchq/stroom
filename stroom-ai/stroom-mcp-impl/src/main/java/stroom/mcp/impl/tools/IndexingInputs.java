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

import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.fielddoc.IndexFieldDocs;
import stroom.ai.impl.tools.generation.FieldGroup;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.NestedData;
import stroom.ai.impl.tools.processing.MergedPipeline;
import stroom.ai.impl.tools.processing.MergedPipeline.ElementProperty;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.streams.StreamSummaries;
import stroom.docref.DocRef;
import stroom.meta.shared.Meta;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/// The streams the indexing tools index, and what they hold: an index holds the Events an events pipeline writes, never
/// a source's own data, unless it is a discovery index, which indexes raw data as it is. create_indexing_pipeline
/// checks its streams with [#requireEvents].
class IndexingInputs {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(IndexingInputs.class);


    /// How many events are read to see which paths a sample populates.
    static final int EVENTS_READ = 200;

    private final StreamReader streamReader;
    private final StreamSummaries streamSummaries;
    private final PipelineShapes pipelineShapes;
    private final DocumentAccess documentAccess;
    private final BuildPlan plan;
    // Tells Events made before their pipeline's code last changed; none in tests that make this themselves.
    private Provider<EventsFreshness> freshnessProvider;

    /// @param streamReader    Reads each stream's meta.
    /// @param streamSummaries Profiles Events streams.
    /// @param pipelineShapes  Says what a pipeline does.
    /// @param documentAccess  Reads a pipeline's XSLTs, as the user.
    /// @param plan            Says which build a pipeline is in.
    @Inject
    IndexingInputs(final StreamReader streamReader,
                   final StreamSummaries streamSummaries,
                   final PipelineShapes pipelineShapes,
                   final DocumentAccess documentAccess,
                   final BuildPlan plan) {
        this.streamReader = streamReader;
        this.streamSummaries = streamSummaries;
        this.pipelineShapes = pipelineShapes;
        this.documentAccess = documentAccess;
        this.plan = plan;
    }

    /// @param freshness Tells Events made before their pipeline's code last changed.
    @Inject
    void setFreshness(final Provider<EventsFreshness> freshness) {
        this.freshnessProvider = freshness;
    }

    /// @param streamIds Events streams a tool reads.
    /// @param then      What to do once they are made anew.
    /// @return What to say when a build's pipeline made any of them before its code last changed ([EventsFreshness]);
    /// else empty.
    Optional<String> oldEvents(final List<Long> streamIds, final String then) {
        return freshnessProvider == null
                ? Optional.empty()
                : freshnessProvider.get().oldSaid(streamIds, then);
    }

    /// Each stream is an Events stream: never a source's own data, whatever its content looks like (seen: a raw
    /// `<records>` stream taken as the Events to plan an index from, and a plan drafted from nothing).
    ///
    /// @param streamIds The streams.
    /// @throws ToolRefusal for a stream that isn't Events, or can't be read.
    void requireEvents(final List<Long> streamIds) {
        for (final long streamId : streamIds) {
            final Meta meta;
            try {
                meta = streamReader.meta(streamId);
            } catch (final RuntimeException e) {
                throw new ToolRefusal(StreamSummaries.reason(e));
            }
            final String type = meta.getTypeName();
            if ("Records".equals(type)) {
                throw new ToolRefusal("Stream " + streamId + " is a Records stream: records:2 records, not Events, so "
                                      + "an event-logging field plan doesn't fit it. Index records as they are: "
                                      + "draft_index_mapping discovery={'input': 'delimited', 'timestamp_field': ...} "
                                      + "(it reads records:2 data elements by name), on an indexing template with an "
                                      + "XMLParser.");
            }
            if (!"Events".equals(type)) {
                throw new ToolRefusal("Stream " + streamId + " is " + (type == null
                        ? "None"
                        : ToolText.repr(type)) + ", not Events: the source's own data, whatever its XML or "
                                      + "records look like. An index holds the Events an events pipeline writes: "
                                      + "process the sample through it (create_processor_filter, "
                                      + "wait_for_processing) and give those Events streams (stage 1 first).");
            }
        }
    }

    /// The streams an indexing pipeline is checked over: Events, unless it is a discovery pipeline, which indexes a
    /// source's own data as it is (seen in e2e: a discovery index's template refused for its raw sample).
    ///
    /// @param pipelineUuid The indexing pipeline.
    /// @param streamIds    The streams.
    /// @param given        The plan given for it, or null.
    /// @throws ToolRefusal for streams that aren't Events, of a pipeline that isn't a discovery one, or Events made
    /// before their pipeline's code last changed.
    void requireInput(final String pipelineUuid, final List<Long> streamIds, final FieldPlan given) {
        try {
            requireEvents(streamIds);
        } catch (final ToolRefusal e) {
            if (!isDiscovery(pipelineUuid, given)) {
                throw e;
            }
            return;
        }
        // The template is agreed (or checked) over the documents these Events make: never Events the translation's
        // code no longer writes (decided by the user, 2026-12-01).
        oldEvents(streamIds, "this call again over the new Events streams").ifPresent(old -> {
            throw new ToolRefusal(old);
        });
    }

    /// Whether the pipeline indexes raw data as it is: its plan says so (the one given, else the one kept with its
    /// XSLT), or its parser is a raw one. An XML discovery pipeline's XMLParser is also an indexing pipeline's.
    ///
    /// @param pipelineUuid The pipeline.
    /// @param given        The plan given for it, or null.
    /// @return True for a discovery pipeline.
    boolean isDiscovery(final String pipelineUuid, final FieldPlan given) {
        if (given != null) {
            return given.discovery() != null;
        }
        if ("discovery".equals(pipelineShapes.shape(pipelineUuid).stage())) {
            return true;
        }
        final MergedPipeline merged = pipelineShapes.merged(pipelineUuid);
        for (final Map.Entry<ElementProperty, Object> entry : merged.properties().entrySet()) {
            if ("xslt".equals(entry.getKey().name()) && entry.getValue() instanceof final Map<?, ?> doc
                && doc.get("uuid") != null) {
                final Optional<KeptMapping.Kept> kept = documentAccess.read(new DocRef(XsltDoc.TYPE,
                                String.valueOf(doc.get("uuid"))), XsltDoc.class)
                        .flatMap(xslt -> KeptMapping.readMapping(xslt.getDescription()));
                if (kept.isPresent() && "index".equals(kept.get().kind())
                    && kept.get().payload().get("discovery") != null) {
                    return true;
                }
            }
        }
        return false;
    }

    /// @param eventsStreamIds Events streams.
    /// @return Whether the translations of the pipelines that wrote them write a source path ([TranslationWrites]);
    /// false for every path when none can be read.
    Predicate<String> translationWrites(final List<Long> eventsStreamIds) {
        return TranslationWrites.of(translations(eventsStreamIds).stream()
                .map(XsltDoc::getData)
                .filter(Objects::nonNull)
                .toList());
    }

    /// The fields the translations that wrote some Events write, as the mappings kept with their XSLTs say: a
    /// group's fields with their full paths and their groups, for the index plan to keep an item's values together
    /// ([stroom.ai.impl.tools.indexing.GroupedFields]).
    ///
    /// @param eventsStreamIds Events streams.
    /// @return Each translation mapping's fields ([FieldGroup#leaves(List)]), the common ones and each rule's; none
    /// when no mapping is kept or can be read.
    List<FieldGroup.Leaf> translationFields(final List<Long> eventsStreamIds) {
        return translationFields(eventsStreamIds, List.of());
    }

    /// As [#translationFields(List)], with other translations' fields too: an aggregated feed's output feed's
    /// index holds the Events of every source type group writing to it, each group's XSLT its own pipeline's.
    ///
    /// @param eventsStreamIds Events streams.
    /// @param others          Other translation XSLTs' UUIDs whose fields the Events' index holds too.
    /// @return Each translation mapping's fields, each XSLT read once.
    List<FieldGroup.Leaf> translationFields(final List<Long> eventsStreamIds, final List<String> others) {
        final List<XsltDoc> xslts = new ArrayList<>(translations(eventsStreamIds));
        final Set<String> read = new HashSet<>();
        xslts.forEach(xslt -> read.add(xslt.getUuid()));
        for (final String uuid : NullSafe.list(others)) {
            if (read.add(uuid)) {
                documentAccess.read(new DocRef(XsltDoc.TYPE, uuid), XsltDoc.class).ifPresent(xslts::add);
            }
        }
        return mappingFields(xslts.stream()
                .map(XsltDoc::getDescription)
                .filter(Objects::nonNull)
                .toList());
    }

    /// @param descriptions Translation XSLTs' descriptions.
    /// @return The fields of the translation mappings they keep ([FieldGroup#leaves(List)]), the common ones and each
    /// rule's; a mapping that doesn't validate (or none kept) adds none.
    static List<FieldGroup.Leaf> mappingFields(final List<String> descriptions) {
        final List<FieldGroup.Leaf> out = new ArrayList<>();
        for (final String description : NullSafe.list(descriptions)) {
            final Optional<KeptMapping.Kept> kept = KeptMapping.readMapping(description)
                    .filter(mapping -> KeptMapping.TRANSLATION.equals(mapping.kind()));
            if (kept.isEmpty()) {
                continue;
            }
            try {
                final TranslationMapping mapping = TranslationMapping.parse(kept.get().payload().get("mapping"));
                out.addAll(FieldGroup.leaves(mapping.common()));
                mapping.events().forEach(rule -> out.addAll(FieldGroup.leaves(rule.fields())));
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("No translation mapping read: {}", e.getMessage()));
            }
        }
        return out;
    }

    // The translation XSLTs of the pipelines that wrote some Events, those the user may read.
    private List<XsltDoc> translations(final List<Long> eventsStreamIds) {
        final Set<String> pipelines = new LinkedHashSet<>();
        for (final Long id : NullSafe.list(eventsStreamIds)) {
            try {
                final String uuid = streamReader.meta(id).getPipelineUuid();
                if (!NullSafe.isBlankString(uuid)) {
                    pipelines.add(uuid);
                }
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("No pipeline read for stream {}: {}", id, e.getMessage()));
            }
        }
        final List<XsltDoc> out = new ArrayList<>();
        for (final String pipeline : pipelines) {
            try {
                pipelineShapes.merged(pipeline).translationDocs(pipeline).stream()
                        .map(MergedPipeline.TranslationDoc::doc)
                        .filter(doc -> XsltDoc.TYPE.equals(doc.getType()))
                        .forEach(doc -> documentAccess.read(doc, XsltDoc.class).ifPresent(out::add));
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("No translation read for pipeline {}: {}", pipeline,
                        e.getMessage()));
            }
        }
        return out;
    }

    /// @param pipelineUuid A pipeline.
    /// @return The build it is in, if any.
    Optional<String> buildOfPipeline(final String pipelineUuid) {
        try {
            return plan == null || NullSafe.isBlankString(pipelineUuid)
                    ? Optional.empty()
                    : plan.buildOf(new DocRef(PipelineDoc.TYPE, pipelineUuid));
        } catch (final RuntimeException e) {
            return Optional.empty();
        }
    }

    /// @param streamId An Events stream.
    /// @return The build whose pipeline wrote it, if any.
    Optional<String> buildOfStream(final long streamId) {
        try {
            final String pipelineUuid = streamReader.meta(streamId).getPipelineUuid();
            return NullSafe.isBlankString(pipelineUuid)
                    ? Optional.empty()
                    : plan.buildOf(new DocRef(PipelineDoc.TYPE, pipelineUuid));
        } catch (final RuntimeException e) {
            return Optional.empty();
        }
    }

    /// @param streamIds Events streams.
    /// @return Their profile, as summarise_events gives it: `path_population`, `data_names` and the rest.
    /// @throws ToolRefusal if a stream can't be read.
    Map<String, Object> summariseEvents(final List<Long> streamIds) {
        try {
            return streamSummaries.summariseEvents(streamIds, EVENTS_READ);
        } catch (final RuntimeException e) {
            throw new ToolRefusal(StreamSummaries.reason(e));
        }
    }

    /// [#population(Map)], with each Data element's share by its Name as well (`<path>[@Name='<name>']/@Value`), so a
    /// field read from one Data entry is counted. Seen in testing, when only paths were counted: the documentation said
    /// "not in the sample" for every such field (SecretServer's, read from `EventDetail//Data[@Name='...']/@Value`,
    /// though the documents written from the sample held their values).
    ///
    /// Nested Data ([NestedData]) is counted by its own path (`.../Data[@Name='<name>']`), and each value below it by
    /// its path from it, positions pooled.
    ///
    /// @param summary A profile from [#summariseEvents].
    /// @return How often each event path, and each named Data entry, is populated (%).
    static Map<String, Double> populationWithDataNames(final Map<String, Object> summary) {
        final Map<String, Double> out = population(summary);
        if (summary.get("data_names") instanceof final Map<?, ?> byPath) {
            byPath.forEach((path, names) -> {
                if (names instanceof final Map<?, ?> shares) {
                    shares.forEach((name, share) -> out.put(path + "[@Name='" + name + "']/@Value",
                            share instanceof final Number number
                                    ? number.doubleValue()
                                    : 0.0));
                }
            });
        }
        for (final NestedData.Held held : NestedData.held(summary)) {
            out.put(held.path(), held.share());
            held.keys().forEach((key, share) -> out.putIfAbsent(held.path() + "/" + key + "/@Value", share));
        }
        return out;
    }

    /// @param summary A profile from [#summariseEvents].
    /// @return How often each path (and named Data entry) is populated, as a share of all events (%), by the action
    /// element of the events that have it; empty when the profile doesn't say.
    static Map<String, Map<String, Double>> populationByAction(final Map<String, Object> summary) {
        return sharesByAction(summary, StreamSummaries.POPULATION_BY_ACTION);
    }

    /// @param summary A profile from [#summariseEvents].
    /// @return Each TypeId's share of all events (%), by the action element of its events, most first; empty when
    /// the profile doesn't say.
    static Map<String, Map<String, Double>> typeIdsByAction(final Map<String, Object> summary) {
        return sharesByAction(summary, StreamSummaries.TYPE_IDS_BY_ACTION);
    }

    /// @param summary A profile from [#summariseEvents].
    /// @return What the documentation of an index is given of the events by their action element.
    static IndexFieldDocs.ByAction byAction(final Map<String, Object> summary) {
        return new IndexFieldDocs.ByAction(populationByAction(summary), typeIdsByAction(summary));
    }

    private static Map<String, Map<String, Double>> sharesByAction(final Map<String, Object> summary,
                                                                   final String key) {
        final Map<String, Map<String, Double>> out = new LinkedHashMap<>();
        if (summary.get(key) instanceof final Map<?, ?> byAction) {
            byAction.forEach((action, paths) -> {
                final Map<String, Double> shares = new LinkedHashMap<>();
                if (paths instanceof final Map<?, ?> given) {
                    given.forEach((path, share) -> shares.put(String.valueOf(path), share instanceof final Number n
                            ? n.doubleValue()
                            : 0.0));
                }
                out.put(String.valueOf(action), shares);
            });
        }
        return out;
    }

    /// @param summary A profile from [#summariseEvents].
    /// @return How often each event path is populated (%).
    static Map<String, Double> population(final Map<String, Object> summary) {
        final Map<String, Double> out = new LinkedHashMap<>();
        if (summary.get("path_population") instanceof final Map<?, ?> population) {
            population.forEach((path, share) -> out.put(String.valueOf(path), share instanceof final Number number
                    ? number.doubleValue()
                    : 0.0));
        }
        return out;
    }
}
