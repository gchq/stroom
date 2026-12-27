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

import stroom.ai.api.ElasticIndexPresence.Presence;
import stroom.ai.api.ElasticIndexPresence.State;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.processing.MergedPipeline;
import stroom.ai.impl.tools.processing.MergedPipeline.ElementProperty;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.docref.DocRef;
import stroom.index.shared.FindIndexShardCriteria;
import stroom.index.shared.IndexResource;
import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexShard.IndexShardStatus;
import stroom.index.shared.LuceneIndexDoc;
import stroom.meta.shared.Meta;
import stroom.meta.shared.Status;
import stroom.pipeline.shared.PipelineDoc;
import stroom.processor.shared.ProcessorFilter;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PageRequest;
import stroom.util.shared.ResultPage;
import stroom.util.shared.Selection;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// What indexing a build's sample needs of the index it goes into: the Lucene index an indexing pipeline writes to,
/// whether the build may empty it, and what the cluster admin drops first for Elasticsearch, for the processing tools
/// to share.
///
/// A Lucene index's shards are deleted through Stroom's own index service ([IndexResource], as its Shards tab
/// deletes them: the user needs the Manage Index Shards permission). Elasticsearch is never written to: dropping an
/// index there is a request for the cluster admin.
class IndexingRuns {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(IndexingRuns.class);

    /// The details key for an index this pipeline wrote to before, which is dropped (or emptied) by the user first.
    static final String ALREADY_INDEXED = "already indexed";
    /// The details key for a further run that adds Events streams new to the index, with nothing dropped.
    static final String ADDS = "adds to the index";
    /// The details key for why an index this pipeline wrote to starts fresh, where a further run was asked for.
    static final String WHY_FRESH = "why it starts fresh";

    // What Elasticsearch says when it refuses the writes themselves: the account, or an index it won't make.
    private static final Pattern REFUSED = Pattern.compile(
            "security_exception|is unauthorized for|index_not_found_exception|no such index",
            Pattern.CASE_INSENSITIVE);
    // The most of an Error stream read for Elasticsearch's reason.
    private static final int ERROR_BYTES = 100_000;
    // The most streams a pipeline's filters processed whose Error streams are read.
    private static final int REFUSED_STREAMS = 10;
    private static final int MAX_SHARDS = 1_000;
    private static final String EVERY = "every document goes with it, so this processes all the Events streams the "
                                        + "index should hold (reprocessing takes those this pipeline indexed "
                                        + "before)";

    private final PipelineShapes pipelineShapes;
    private final WriteGuard guard;
    private final StreamProcessing streamProcessing;
    private final Provider<IndexResource> indexResourceProvider;
    private final ErrorText errorText;
    private final ExistingIndexes existingIndexes;
    private final ProductionIndexes productionIndexes;

    /// @param pipelineShapes        Reads a pipeline as Stroom runs it.
    /// @param guard                 Says what is in a build.
    /// @param streamProcessing      Reads what a pipeline produced from a stream.
    /// @param indexResourceProvider Finds and deletes a Lucene index's shards as the user.
    /// @param streamReader          Reads Error streams as the user (with the View Data permission: without it,
    ///                              Elasticsearch's refusal of earlier writes is not read, and the index is
    ///                              taken to hold what the pipeline indexed before).
    /// @param existingIndexes       Looks an Elasticsearch index name up on its cluster.
    /// @param productionIndexes     Says which Elasticsearch index names are production's.
    @Inject
    IndexingRuns(final PipelineShapes pipelineShapes,
                 final WriteGuard guard,
                 final StreamProcessing streamProcessing,
                 final Provider<IndexResource> indexResourceProvider,
                 final StreamReader streamReader,
                 final ExistingIndexes existingIndexes,
                 final ProductionIndexes productionIndexes) {
        this(pipelineShapes, guard, streamProcessing, indexResourceProvider,
                streamId -> streamReader.errorStreamText(streamId, ERROR_BYTES).text(), existingIndexes,
                productionIndexes);
    }

    /// As the injected constructor, with how an Error stream's text is read given, for tests.
    IndexingRuns(final PipelineShapes pipelineShapes,
                 final WriteGuard guard,
                 final StreamProcessing streamProcessing,
                 final Provider<IndexResource> indexResourceProvider,
                 final ErrorText errorText,
                 final ExistingIndexes existingIndexes,
                 final ProductionIndexes productionIndexes) {
        this.pipelineShapes = pipelineShapes;
        this.guard = guard;
        this.streamProcessing = streamProcessing;
        this.indexResourceProvider = indexResourceProvider;
        this.errorText = errorText;
        this.existingIndexes = existingIndexes;
        this.productionIndexes = productionIndexes;
    }

    /// Refuses processing a build's Elasticsearch indexing pipeline into a production index ([ProductionIndexes]),
    /// and the first run of a new version into an index name already taken: called before anything is looked up,
    /// asked or processed. A new version's index name was checked free when copy_pipeline made it; checked again
    /// here in case something has made that index since.
    ///
    /// @param pipeline    The pipeline.
    /// @param destination Its Elasticsearch destination.
    /// @param newVersion  True for the first run of a new version of a promoted pipeline (its build record's
    ///                    `version_of`, and no processor filter yet).
    /// @throws ToolRefusal if the index is production's, or a new version's is taken.
    void refuseUnsafeIndex(final PipelineDoc pipeline,
                           final Map<String, Object> destination,
                           final boolean newVersion) {
        productionIndexes.refuseProduction(pipeline, destination);
        if (newVersion) {
            final Optional<String> build = guard.buildOf(new DocRef(PipelineDoc.TYPE, pipeline.getUuid()));
            final Optional<String> taken = build.flatMap(name -> productionIndexes.taken(name, pipeline.getUuid(),
                    destination, "Nothing was processed."));
            if (taken.isPresent()) {
                throw new ToolRefusal("Pipeline '" + pipeline.getName() + "' is a new version whose index name has "
                                      + "been taken since it was made. " + taken.get() + " Give the new version "
                                      + "the free name (update_pipeline, its elasticIndexingFilter's indexName, "
                                      + "and its Elastic Index doc), then propose_index_template for it.");
            }
        }
    }

    /// @param pipeline    An Elasticsearch indexing pipeline.
    /// @param destination Its destination.
    /// @return What its index name already stands for on its cluster, or why that isn't known.
    /// @throws ToolRefusal if the index is production's: what it holds is never put up for deletion.
    Presence existingIndex(final PipelineDoc pipeline, final Map<String, Object> destination) {
        productionIndexes.refuseProduction(pipeline, destination);
        return existingIndexes.check(destination);
    }

    /// @param pipelineUuid A pipeline.
    /// @return The Lucene index doc it writes to; empty for other pipelines.
    /// @throws PipelineUnreadableException if Stroom can't load the pipeline.
    Optional<DocRef> luceneIndex(final String pipelineUuid) {
        final MergedPipeline merged = pipelineShapes.merged(pipelineUuid);
        final Set<String> elements = elementsOf(merged, "IndexingFilter");
        for (final Map.Entry<ElementProperty, Object> entry : merged.properties().entrySet()) {
            if (elements.contains(entry.getKey().element()) && "index".equals(entry.getKey().name())) {
                if (entry.getValue() instanceof final Map<?, ?> ref && ref.get("uuid") != null) {
                    return Optional.of(new DocRef(NullSafe.nonBlankStringElse(
                            NullSafe.get(ref.get("type"), String::valueOf), LuceneIndexDoc.TYPE),
                            String.valueOf(ref.get("uuid")), NullSafe.get(ref.get("name"), String::valueOf)));
                }
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    /// @param pipelineUuid A pipeline.
    /// @param index        The Lucene index it writes to.
    /// @return Whether the index is the build's own and no other pipeline of the build writes to it.
    boolean ownIndex(final String pipelineUuid, final DocRef index) {
        final Optional<String> build = guard.buildOf(index);
        if (build.isEmpty()) {
            return false;
        }
        for (final WriteGuard.BuildDoc doc : guard.folderContents(build.get())) {
            if (PipelineDoc.TYPE.equals(doc.type()) && !doc.uuid().equals(pipelineUuid)) {
                final Optional<DocRef> other = luceneIndex(doc.uuid());
                if (other.isPresent() && other.get().getUuid().equals(index.getUuid())) {
                    return false;
                }
            }
        }
        return true;
    }

    /// Elasticsearch's reason, when it refused every stream this pipeline's filters processed (each has an Error stream
    /// saying so, and nothing else came of it): what it was sent is not in the index.
    ///
    /// @param pipelineUuid A pipeline.
    /// @param filters      Its processor filters.
    /// @return The reason, e.g. `security_exception`; empty otherwise, or when unsure.
    Optional<String> writesRefused(final String pipelineUuid, final List<ProcessorFilter> filters) {
        final Set<Long> processed = new TreeSet<>();
        filters.forEach(filter -> processed.addAll(ProcessorFilterWrites.selectedIds(
                ProcessorFilterWrites.expressionOf(filter))));
        if (processed.isEmpty()) {
            return Optional.empty();
        }
        String reason = null;
        for (final Long streamId : processed.stream().limit(REFUSED_STREAMS).toList()) {
            final List<Meta> errors = streamProcessing.outputs(streamId, pipelineUuid, null).stream()
                    .filter(meta -> "Error".equals(meta.getTypeName()))
                    .toList();
            if (errors.isEmpty()) {
                // Processed without an error: its documents are in the index.
                return Optional.empty();
            }
            final String text;
            try {
                text = errorText.read(errors.getFirst().getId());
            } catch (final IOException | RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("Unable to read Error stream {}", errors.getFirst().getId()), e);
                return Optional.empty();
            }
            final Optional<Matcher> hit = NullSafe.string(text).lines()
                    .map(REFUSED::matcher)
                    .filter(Matcher::find)
                    .findFirst();
            if (hit.isEmpty()) {
                return Optional.empty();
            }
            if (reason == null) {
                reason = hit.get().group();
            }
        }
        return Optional.ofNullable(reason);
    }

    /// The Dev Tools request dropping an Elasticsearch index, in words: its data stream, as the agreed template makes
    /// it, or the index; both, each saying which, when no agreed template's body says.
    ///
    /// @param pipeline  The indexing pipeline, with its agreed template.
    /// @param indexName The index.
    /// @return The request.
    static String dropRequest(final PipelineDoc pipeline, final String indexName) {
        final List<DropRequest> requests = dropRequests(pipeline, indexName);
        return requests.size() == 1
                ? requests.getFirst().request()
                : String.join(", or ", requests.stream()
                        .map(drop -> drop.request() + " (" + drop.kind() + ")")
                        .toList());
    }

    /// The Dev Tools requests dropping an Elasticsearch index, each one request of its own (so each can be shown
    /// for the cluster admin to copy): its data stream, as the agreed template makes it, or the index; when no
    /// agreed template's body says which, one of each, saying which it is for.
    ///
    /// @param pipeline  The indexing pipeline, with its agreed template.
    /// @param indexName The index.
    /// @return The requests: one, or two when which the index is isn't known.
    static List<DropRequest> dropRequests(final PipelineDoc pipeline, final String indexName) {
        final Map<String, Object> agreed = KeptMapping.readAgreedTemplate(pipeline.getDescription()).orElse(Map.of());
        final String devTools = NullSafe.string(NullSafe.get(agreed.get("dev_tools"), String::valueOf));
        final int newline = devTools.indexOf('\n');
        final DropRequest dataStream = new DropRequest("DELETE _data_stream/" + indexName, "a data stream");
        final DropRequest index = new DropRequest("DELETE " + indexName, "an index");
        final Object body;
        try {
            if (newline < 0) {
                throw new IllegalArgumentException("No body");
            }
            body = JsonUtil.readValue(devTools.substring(newline + 1), Object.class);
        } catch (final RuntimeException e) {
            return List.of(dataStream, index);
        }
        return List.of(holdsDataStream(body)
                ? dataStream
                : index);
    }

    /// The drop requests as the user's steps, for the cluster admin to copy.
    ///
    /// @param actionId  The first one's id; a second has `-2` added.
    /// @param pipeline  The indexing pipeline, with its agreed template.
    /// @param indexName The index.
    /// @return The steps, any of them null (a request not of a shape offered, e.g. for a name with a variable).
    static List<Map<String, Object>> dropActions(final String actionId,
                                                 final PipelineDoc pipeline,
                                                 final String indexName) {
        final List<DropRequest> requests = dropRequests(pipeline, indexName);
        final List<Map<String, Object>> actions = new ArrayList<>();
        for (int n = 0; n < requests.size(); n++) {
            final DropRequest drop = requests.get(n);
            actions.add(UserActionEntries.esRequest(n == 0
                            ? actionId
                            : actionId + "-" + (n + 1), drop.request(),
                    "Drop '" + indexName + "' so it starts fresh" + (requests.size() == 1
                            ? ""
                            : ", if it is " + drop.kind()), pipeline.asDocRef()));
        }
        return actions;
    }

    /// What an index this pipeline already wrote to needs before it indexes again, and whether the tools empty it once
    /// the user approves. Otherwise, with the Events translation amended and its sample processed again, indexing the
    /// new Events leaves the superseded Events' documents beside them. The whole index is dropped and starts fresh
    /// (simpler than deleting by stream, and no tracking of superseded streams, which may have aged off anyway). An
    /// Elasticsearch index is dropped only when its cluster shows it may hold documents ([ExistingIndexes], every
    /// index a name with variables could make), or can't say: a name with nothing on the cluster (after rename_index,
    /// say), or holding no documents, needs no drop.
    ///
    /// @param pipeline    The indexing pipeline.
    /// @param destination Its Elasticsearch destination, or null.
    /// @param lucene      Its Lucene index, or null.
    /// @param filters     Its processor filters.
    /// @return The details for the approval, and whether the build's own Lucene index is emptied first.
    /// @throws ToolRefusal for a production Elasticsearch index: it is never put up for dropping.
    FreshIndex freshIndex(final PipelineDoc pipeline,
                          final Map<String, Object> destination,
                          final DocRef lucene,
                          final List<ProcessorFilter> filters) {
        return freshIndex(pipeline, destination, lucene, filters, null);
    }

    /// What a further run of a pipeline that indexed before needs of its index (a build's indexing takes stream ids
    /// only, so more Events come by further runs). Events streams new to the index are added to it, nothing dropped,
    /// while the indexing code it was written with is unchanged ([IndexingCode]) and none of the Events it indexed has
    /// been superseded since (the translation processed their raw streams again, so their documents would stand beside
    /// the new Events'). Otherwise, as [#freshIndex], saying why. The streams it indexed before are refused before this
    /// ([ProcessorFilterWrites#alreadyProcessed]): reprocess_streams takes those, and starts fresh.
    ///
    /// @param pipeline    The indexing pipeline.
    /// @param destination Its Elasticsearch destination, or null.
    /// @param lucene      Its Lucene index, or null.
    /// @param filters     Its processor filters.
    /// @param streamIds   The Events streams to index, none of them indexed by it before.
    /// @param codeChanged Why its indexing code isn't the code its index was written with; empty when it is.
    /// @return The details for the approval (`adds to the index`, or what [#freshIndex] gives with why), and whether
    /// the build's own Lucene index is emptied first.
    /// @throws ToolRefusal for a production Elasticsearch index.
    FreshIndex furtherRun(final PipelineDoc pipeline,
                          final Map<String, Object> destination,
                          final DocRef lucene,
                          final List<ProcessorFilter> filters,
                          final List<Long> streamIds,
                          final Optional<String> codeChanged) {
        return freshIndex(pipeline, destination, lucene, filters, new Further(streamIds, codeChanged));
    }

    // As freshIndex, and for a further run, its streams added where nothing calls for a fresh start.
    private FreshIndex freshIndex(final PipelineDoc pipeline,
                                  final Map<String, Object> destination,
                                  final DocRef lucene,
                                  final List<ProcessorFilter> filters,
                                  final Further further) {
        if (destination != null) {
            productionIndexes.refuseProduction(pipeline, destination);
        }
        final Map<String, String> details = new LinkedHashMap<>();
        final Optional<String> refused = destination != null
                ? writesRefused(pipeline.getUuid(), filters)
                : Optional.empty();
        if (refused.isPresent()) {
            // Nothing to drop: Elasticsearch refused every run's writes (a 403, say: with the index dropped anyway, the
            // next run's auto-create would be refused again for an account that can't create it).
            details.put("earlier runs", "Elasticsearch refused what this pipeline sent '"
                                        + destination.get("index name") + "' before (" + refused.get() + "), so it "
                                        + "holds nothing of this pipeline's: nothing is dropped. Approve only once "
                                        + "what refused it is fixed, or it is refused again");
            return new FreshIndex(details, false);
        }
        if (further != null) {
            final Optional<String> why = whyFresh(filters, further);
            if (why.isEmpty()) {
                // Short: the approval form holds a few hundred characters.
                details.put(ADDS, "yes, beside what it holds; nothing dropped (indexing code unchanged)");
                return new FreshIndex(details, false);
            }
            details.put(WHY_FRESH, why.get());
        }
        if (destination != null) {
            final String index = String.valueOf(destination.get("index name"));
            // Read from the cluster rather than taken from this pipeline's runs: a name it never wrote to (after
            // rename_index, say) holds nothing to drop. Asked as before when the cluster can't be read, or the
            // documents can't be counted.
            final Presence presence = existingIndexes.check(destination);
            final Optional<String> nothingToDrop = nothingToDrop(presence, destination);
            if (nothingToDrop.isPresent()) {
                details.put(ExistingIndexes.EXISTING_INDEX, nothingToDrop.get());
                return new FreshIndex(details, false);
            }
            final String held = presence.holdsDocuments()
                    ? " holds " + presence.documents() + " document(s), what this pipeline indexed before"
                    : " holds what this pipeline indexed before";
            details.put(ALREADY_INDEXED, "'" + index + "'" + held + ": the cluster admin "
                                         + "drops it first, so it starts fresh: " + dropRequest(pipeline, index)
                                         + ". The agreed template stays on the cluster and makes the index again as "
                                         + "documents arrive, if the cluster connection's account may create it (the "
                                         + "index privilege auto_configure or create_index); if it can't, the admin "
                                         + "creates it again after the drop; " + EVERY);
            return new FreshIndex(details, false);
        }
        if (lucene != null && ownIndex(pipeline.getUuid(), lucene)) {
            details.put("earlier documents", "deleted first: '" + lucene.getName() + "' is this build's index, "
                                             + "emptied so it starts fresh (its shards are deleted); " + EVERY);
            return new FreshIndex(details, true);
        }
        if (lucene != null) {
            details.put(ALREADY_INDEXED, "'" + lucene.getName() + "' holds what this pipeline indexed before, and "
                                         + "isn't this build's own (or another pipeline writes to it), so it isn't "
                                         + "emptied: delete its shards (the index's Shards tab) first, or it holds "
                                         + "those events twice");
        }
        return new FreshIndex(details, false);
    }

    // What the approval says when the cluster shows the index holds nothing, so it isn't dropped first: nothing of the
    // name on the cluster yet, or something of it holding no documents; empty when it may hold documents or the
    // cluster couldn't say.
    private static Optional<String> nothingToDrop(final Presence presence, final Map<String, Object> destination) {
        final String index = String.valueOf(destination.get("index name"));
        if (presence.state() == State.ABSENT) {
            return Optional.of("'" + index + "' isn't on cluster " + destination.get("cluster") + " yet, so "
                               + "nothing to drop: the agreed template makes it as documents arrive");
        }
        if (presence.state() == State.PRESENT && presence.documents() != null && presence.documents() == 0) {
            return ExistingIndexes.note(presence, destination).map(note -> note + "; nothing to drop");
        }
        return Optional.empty();
    }

    /// Deletes a Lucene index's shards, and with them every document in it, through Stroom's own index service, node by
    /// node as its Shards tab does.
    ///
    /// @param indexUuid The index.
    /// @return How many documents the shards held.
    long deleteIndexShards(final String indexUuid) {
        final IndexResource indexResource = indexResourceProvider.get();
        final FindIndexShardCriteria only = FindIndexShardCriteria.builder()
                .pageRequest(new PageRequest(0, MAX_SHARDS))
                .indexUuidSet(new Selection<>(false, Set.of(indexUuid)))
                .build();
        final List<IndexShard> shards = NullSafe.list(NullSafe.get(indexResource.find(only), ResultPage::getValues))
                .stream()
                .filter(shard -> indexUuid.equals(shard.getIndexUuid())
                                 && shard.getStatus() != IndexShardStatus.DELETED)
                .toList();
        final Map<String, Set<Long>> nodes = new LinkedHashMap<>();
        shards.forEach(shard -> nodes.computeIfAbsent(NullSafe.string(shard.getNodeName()), node -> new TreeSet<>())
                .add(shard.getId()));
        nodes.forEach((node, ids) -> indexResource.deleteIndexShards(node, only.copy()
                .indexShardIdSet(new Selection<>(false, ids))
                .build()));
        return shards.stream().mapToLong(IndexShard::getDocumentCount).sum();
    }

    // Why a further run's index starts fresh, rather than taking the streams beside what it holds: the indexing code
    // changed, a filter selected Events by what they are (what it indexed can't be told), or Events it indexed were
    // superseded since. Empty when none of these.
    private Optional<String> whyFresh(final List<ProcessorFilter> filters, final Further further) {
        if (further.codeChanged().isPresent()) {
            return further.codeChanged();
        }
        final Set<Long> indexed = new TreeSet<>();
        for (final ProcessorFilter filter : filters) {
            final Set<Long> selected = ProcessorFilterWrites.selectedIds(ProcessorFilterWrites.expressionOf(filter));
            if (selected.isEmpty()) {
                return Optional.of("filter " + filter.getId() + " of this pipeline selected Events by what they are, "
                                   + "not by id, so which Events the index holds can't be told");
            }
            indexed.addAll(selected);
        }
        final List<Meta> earlier = streamProcessing.metas(List.copyOf(indexed));
        final List<Long> superseded = earlier.stream()
                .filter(meta -> meta.getStatus() == Status.DELETED)
                .map(Meta::getId)
                .toList();
        if (!superseded.isEmpty()) {
            return Optional.of("Events stream(s) " + ToolText.repr(superseded) + " this pipeline indexed were "
                               + "superseded since (their raw streams processed again), and their documents are "
                               + "still in the index");
        }
        final Set<Long> rawIndexed = new TreeSet<>();
        earlier.forEach(meta -> NullSafe.consume(meta.getParentMetaId(), rawIndexed::add));
        final List<Long> again = streamProcessing.metas(further.streamIds()).stream()
                .filter(meta -> meta.getParentMetaId() != null && rawIndexed.contains(meta.getParentMetaId()))
                .map(Meta::getId)
                .toList();
        if (!again.isEmpty()) {
            return Optional.of("Events stream(s) " + ToolText.repr(again) + " are of raw streams whose Events this "
                               + "pipeline indexed before: those documents are still in the index");
        }
        return Optional.empty();
    }

    // The ids of the pipeline's elements of a type, in order.
    private static Set<String> elementsOf(final MergedPipeline merged, final String type) {
        final Set<String> ids = new LinkedHashSet<>();
        merged.elements().forEach((id, elementType) -> {
            if (type.equals(elementType)) {
                ids.add(id);
            }
        });
        return ids;
    }

    // Whether a template's body makes a data stream: a map with a `data_stream` key, a list holding it, or text
    // containing it.
    private static boolean holdsDataStream(final Object body) {
        if (body instanceof final Map<?, ?> map) {
            return map.containsKey("data_stream");
        }
        if (body instanceof final Collection<?> items) {
            return items.contains("data_stream");
        }
        return body instanceof final String text && text.contains("data_stream");
    }


    // --------------------------------------------------------------------------------


    /// Reads an Error stream's text.
    @FunctionalInterface
    interface ErrorText {

        /// @param streamId An Error stream.
        /// @return Its text, or the start of it.
        /// @throws IOException if it can't be read.
        String read(long streamId) throws IOException;
    }

    /// What an index needs before a pipeline indexes into it again.
    ///
    /// @param details What the approval says of it, by key (`already indexed`, `earlier documents`,
    ///                `earlier runs`).
    /// @param empty   True if the build's own Lucene index is emptied (its shards deleted) once approved.
    record FreshIndex(Map<String, String> details, boolean empty) {

    }

    // A further run: its Events streams, and why the indexing code isn't the code the index was written with.
    private record Further(List<Long> streamIds, Optional<String> codeChanged) {

    }

    /// One request that drops an index.
    ///
    /// @param request The Dev Tools request, e.g. `DELETE _data_stream/ecs-acme-v1`.
    /// @param kind    What it drops, in words: `a data stream` or `an index`.
    record DropRequest(String request, String kind) {

    }
}
