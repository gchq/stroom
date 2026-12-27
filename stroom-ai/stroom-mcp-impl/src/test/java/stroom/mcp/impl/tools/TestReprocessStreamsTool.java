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
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolResult;
import stroom.docref.DocRef;
import stroom.index.shared.FindIndexShardCriteria;
import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexShard.IndexShardStatus;
import stroom.index.shared.LuceneIndexDoc;
import stroom.pipeline.shared.PipelineDoc;
import stroom.processor.shared.ProcessorFilter;
import stroom.processor.shared.QueryData;
import stroom.util.json.JsonUtil;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.LongStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;

/// reprocess_streams, and the wrong move refused.
class TestReprocessStreamsTool {

    private static final DocRef P1 = ProcessingWorld.P1;
    private static final DocRef EV = ProcessingWorld.EV;
    private static final DocRef LUCENE = new DocRef(LuceneIndexDoc.TYPE, "ix", "ACME-INDEX");

    private ProcessingWorld w;

    @BeforeEach
    void setUp() {
        w = new ProcessingWorld();
    }

    @Test
    void reprocessingRunsOneTaskAtATimeAndLeavesSupersedingToStroom() {
        // An events pipeline in a build: the user approves, and the filter is created enabled.
        translationInBuild();
        w.idFilter("p1", 3, 5);
        w.output(6, 99, "Events", "p1", 3);

        final Gated gated = reprocessed(Map.of("stream_ids", List.of(5, 6)));

        assertThat(gated.statuses()).containsExactly("needs_approval");
        // The action, naming the pipeline, on one line: the form's message in Stroom AI's chat.
        assertThat(String.valueOf(gated.gates().getFirst().get("summary")))
                .matches("Create processor filter and reprocess 2 stream\\(s\\) with '[^'\n]+'");
        assertThat(String.valueOf(TestCreateProcessorFilterTool.details(gated.gates().getFirst())
                .get("earlier outputs"))).contains("superseded");
        assertThat(List.copyOf(TestCreateProcessorFilterTool.details(gated.gates().getFirst()).keySet()))
                .startsWith("pipeline", "streams").doesNotContain("max tasks");
        assertThat(w.created.getLast().getMaxProcessingTasks()).isEqualTo(4);
        assertThat(w.created.getLast().isEnabled()).isTrue();
        assertThat(gated.result().get("filter_id")).isEqualTo(9);
        assertThat(gated.result().get("enabled")).isEqualTo(true);
        assertThat(String.valueOf(gated.result().get("hint"))).contains("filter_id=9");
        // Stroom's own reprocessing is left alone: a new filter on the pipeline, by stream id.
        Mockito.verify(w.filterService, Mockito.never()).reprocess(any());
        assertThat(w.created.getLast().isReprocess()).isFalse();
    }

    @Test
    void reprocessingTheEventsOfAVerifiedIndexOffersToIndexThemAgain() {
        // After an Events reprocess the index holds the Events it replaced, though the plan says indexed. The hint
        // offers indexing the new Events once processing finishes.
        translationInBuild();
        w.idFilter("p1", 3, 5);
        final DocRef indexing = new DocRef(PipelineDoc.TYPE, "ixp", "ACME-Indexing");
        w.pipeline(indexing, true, null);
        w.lucene("ixp", LUCENE);
        w.world.records().recordPassed(indexing, BuildRecords.VERIFIED, null,
                Map.of(BuildRecords.INDEXED_STREAMS, List.of(6L)));

        final Gated gated = reprocessed(Map.of("stream_ids", List.of(5)));

        assertThat(String.valueOf(gated.result().get("hint"))).contains("filter_id=9")
                .contains("The build's index (verified through ACME-Indexing) holds the Events this replaces")
                .contains("create_processor_filter on the indexing pipeline with the new Events stream ids")
                // Otherwise the agent doesn't know a search of the index finds none of the replaced Events.
                .contains("searches won't show them from now on: a search looks up each hit's stream");
        // The user is told too, before approving.
        assertThat(String.valueOf(gated.gates().getLast().get("summary")).lines().toList()).hasSize(2).last()
                .asString().contains("searches of the build's index won't show these streams' events");
    }

    @Test
    void reprocessingEventsAnIndexingFilterReadsByTheirPipelineSaysItIndexesTheNewOnes() {
        // An indexing filter reading the events pipeline's Events by their pipeline (rather than by stream ids)
        // indexes the new Events as they are written; a hint to index them with create_processor_filter, dropping
        // the index first, would drop what that filter indexed too.
        w.pipeline(EV, true, null);
        w.translation("ev");
        w.buildFeed("ACME");
        w.steppedClean(EV);
        w.stream(4, "ACME", "Raw Events", null, null);
        w.output(4, 6, "Events", "ev", 3);
        w.idFilter("ev", 3, 4);
        w.pipeline(P1, true, ProcessingWorld.withAgreed(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n"
                                                                                + "{}")));
        w.elastic("p1");
        w.steppedClean(P1);
        w.filter("p1", 31, true, ProcessorFilterWrites.allOf(List.of(
                ProcessorFilterWrites.term("Type", "Events"), ProcessorFilterWrites.pipelineTerm(EV))),
                ProcessingWorld.FEED_MADE);
        w.world.records().recordPassed(P1, BuildRecords.VERIFIED, null, null);
        final IndexingHolds holds = new IndexingHolds(w.world.records(), w.feeds.streamReader,
                w.world.documentAccess, w.world.guard(), w.world.pipelineShapes);
        holds.setFilterAccess(w.processorFilterAccess);
        final ReprocessStreamsTool tool = w.reprocessTool();
        tool.setHolds(() -> holds);

        final ToolResult result = ShownFirst.execute(tool, BuildToolCalls.call(ToolName.REPROCESS_STREAMS.id(),
                JsonUtil.writeValueAsString(Map.of("pipeline_uuid", "ev", "stream_ids", List.of(4)))),
                BuildToolCalls.user(Map.of("value", true)).context());

        assertThat(result.isError()).as(result.text()).isFalse();
        assertThat(String.valueOf(ProcessingWorld.json(result).get("hint")))
                .contains("Enabled filter 31 of 'Acme' reads this pipeline's Events by their pipeline",
                        "the new Events are indexed as they are written, with no create_processor_filter for them")
                .doesNotContain("create_processor_filter on the indexing pipeline with the new Events stream ids");
    }

    @Test
    void aFilterOutsideTheBuildTakingWhatTheReprocessWritesIsNamedInTheApproval() {
        // An older pipeline's filter selecting the input feed's Events with no Pipeline condition would take the
        // reprocess's Events too: named in the approval's details, never changed.
        translationInBuild();
        w.idFilter("p1", 3, 5);
        final DocRef old = new DocRef(PipelineDoc.TYPE, "old", "OLD-Indexing");
        w.pipeline(old, false, null);
        final ProcessorFilter legacy = ProcessorFilter.builder().id(12).pipelineUuid("old")
                .pipelineName(old.getName()).enabled(true).queryData(QueryData.builder().expression(
                        ProcessorFilterWrites.allOf(List.of(ProcessorFilterWrites.term("Feed", "ACME"),
                                ProcessorFilterWrites.term("Type", "Events")))).build()).build();
        w.filters.computeIfAbsent("old", uuid -> new ArrayList<>()).add(legacy);

        final Gated gated = reprocessed(Map.of("stream_ids", List.of(5)));

        assertThat(String.valueOf(TestCreateProcessorFilterTool.details(gated.gates().getFirst())
                .get(CreateProcessorFilterTool.LEGACY_FILTERS))).contains("filter 12 of pipeline 'OLD-Indexing' "
                                                                          + "(enabled), outside this build, has no "
                                                                          + "Pipeline condition and takes feed",
                "Events streams", "Nothing is changed");
        assertThat(legacy.isEnabled()).isTrue();
    }

    @Test
    void reprocessingWithNoVerifiedIndexSaysNothingOfIndexing() {
        translationInBuild();
        w.idFilter("p1", 3, 5);

        final Gated gated = reprocessed(Map.of("stream_ids", List.of(5)));

        assertThat(String.valueOf(gated.result().get("hint"))).doesNotContain("index");
        assertThat(String.valueOf(gated.gates().getLast().get("summary"))).doesNotContain("searches");
    }

    @ParameterizedTest
    @ValueSource(strings = {"forwarding", "reference"})
    void reprocessingAnyOtherPipelineLeavesItsFilterToTheUser(final String stage) {
        // Only events and indexing pipelines reprocess on the user's approval; a CEF output sends to Kafka.
        w.pipeline(P1, true, null);
        if ("forwarding".equals(stage)) {
            w.layers("p1", w.layer("p1", "xsltFilter", "XSLTFilter", "kafka", "StandardKafkaProducer"));
        } else {
            w.layers("p1", w.layer("p1", "xsltFilter", "XSLTFilter", "streamAppender", "StreamAppender")
                    .property("streamAppender", "streamType", "Reference"));
        }
        w.buildFeed("ACME");
        w.stream(5, "ACME", "Raw Events", null, null);
        w.idFilter("p1", 3, 5);

        w.steppedClean(P1);

        final Gated gated = reprocessed(Map.of("stream_ids", List.of(5)));

        assertThat(gated.gates()).isEmpty();
        assertThat(w.created.getLast().isEnabled()).isFalse();
        assertThat(gated.result().get("enabled")).isEqualTo(false);
        assertThat(String.valueOf(gated.result().get("hint"))).contains("enable filter 9");
    }

    @ParameterizedTest
    @MethodSource("bounds")
    void reprocessingIsBoundedToAWholeSetOfStreamsItAlreadyProcessed(final List<Long> ids, final String message) {
        translationInBuild();
        w.idFilter("p1", 3, 5);

        final ToolResult result = call(Map.of("stream_ids", ids));

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains(message);
        assertThat(w.created).isEmpty();
    }

    @Test
    void aWholeWindowOfStreamsIsReprocessedByOneFilterOnOneApproval() {
        // A survey window of 289 streams: one call, one form, one filter selecting them all, a few processed at a
        // time by its task limit (rather than about 30 calls of 10, each its own form).
        translationInBuild();
        final long[] ids = LongStream.rangeClosed(101, 389).toArray();
        for (final long id : ids) {
            w.stream(id, "ACME", "Raw Events", null, null);
        }
        w.idFilter("p1", 3, ids);

        final Gated gated = reprocessed(Map.of("stream_ids", LongStream.of(ids).boxed().toList()));

        assertThat(gated.statuses()).containsExactly("needs_approval");
        assertThat(String.valueOf(gated.gates().getFirst().get("summary")))
                .startsWith("Create processor filter and reprocess 289 stream(s) with");
        // The form says the set, not each of its ids.
        assertThat(TestCreateProcessorFilterTool.details(gated.gates().getFirst()).get("streams"))
                .isEqualTo("289 streams, ids 101 to 389 (first: 101, 102, 103, 104, 105, ...)");
        assertThat(w.created).hasSize(1);
        assertThat(ProcessorFilterWrites.selectedIds(w.lastExpression())).hasSize(289).contains(101L, 389L);
        assertThat(w.created.getLast().getMaxProcessingTasks()).isEqualTo(4);
        assertThat(w.created.getLast().isEnabled()).isTrue();
        assertThat(gated.result().get("filter_id")).isEqualTo(9);
    }

    @Test
    void theApprovalListsEachStreamOfASmallSet() {
        assertThat(ReprocessStreamsTool.streamsSaid(LongStream.rangeClosed(1, ReprocessStreamsTool.SHOWN_STREAMS)
                .boxed().toList())).isEqualTo(LongStream.rangeClosed(1, 10).boxed().toList());
        assertThat(ReprocessStreamsTool.streamsSaid(List.of(9L, 3L, 11L, 1L, 5L, 7L, 2L, 4L, 6L, 8L, 10L)))
                .isEqualTo("11 streams, ids 1 to 11 (first: 1, 2, 3, 4, 5, ...)");
    }

    @Test
    void reprocessingCodeNeverSteppedCleanIsRefused() {
        // As create_processor_filter, reprocess_streams refuses code not stepped clean, so streams aren't processed
        // again through code never proved.
        w.pipeline(P1, true, null);
        w.translation("p1");
        w.buildFeed("ACME");
        w.stream(5, "ACME", "Raw Events", null, null);
        w.idFilter("p1", 3, 5);

        final ToolResult result = call(Map.of("stream_ids", List.of(5)));

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("Pipeline 'Acme' has no clean step of its current code recorded",
                "then reprocess");
        assertThat(w.created).isEmpty();
    }

    @Test
    void reprocessWhatWasNeverProcessedSaysToCreateAFilter() {
        // The message names the call that puts it right.
        translationInBuild();

        final ToolResult result = call(Map.of("stream_ids", List.of(5)));

        assertThat(result.text()).contains("have not been processed").contains("create_processor_filter");
    }

    @Test
    void reprocessingIntoElasticsearchConfirmsTheTemplateInItsApproval() {
        w.pipeline(P1, true, ProcessingWorld.withAgreed(ProcessingWorld.agreed(
                "PUT _index_template/ecs-acme-v2\n{}")));
        w.elastic("p1");
        w.pipeline(EV, true, null);
        w.translation("ev");
        w.stream(5, "ACME-EVENTS", "Events", "ev", 4L);
        w.idFilter("p1", 3, 5);
        // What it indexed before is on the cluster.
        w.presences.put("ecs-acme-v2", new Presence(State.PRESENT, List.of(), List.of("ecs-acme-v2"), List.of(),
                40L, null));

        w.steppedClean(P1);

        final Gated gated = reprocessed(Map.of("stream_ids", List.of(5), "source_pipeline_uuid", "ev"));

        assertThat(gated.statuses()).containsExactly("drop_first", "needs_approval");
        assertThat(TestCreateProcessorFilterTool.actions(gated.gates().getFirst()))
                .extracting(action -> action.get("request"))
                .containsExactly("DELETE ecs-acme-v2");
        final Map<String, Object> details = TestCreateProcessorFilterTool.details(gated.gates().getLast());
        assertThat(String.valueOf(details.get("index template"))).contains("index 'ecs-acme-v2'");
        // Said in full in the drop_first reply, shown in the chat: the form is kept short.
        assertThat(String.valueOf(gated.gates().getFirst().get("already_indexed")))
                .contains("drops it first, so it starts fresh: DELETE ecs-acme-v2.");
        // Dropped, as the cluster now shows: the approval no longer waits on it.
        assertThat(String.valueOf(gated.gates().getLast().get("summary"))).doesNotContain("once the index is dropped");
        assertThat(w.created.getLast().isEnabled()).isTrue();
        assertThat(gated.result().get("filter_id")).isEqualTo(9);
        assertThat(w.lastExpression().getChildren().get(1)).isEqualTo(ProcessorFilterWrites.pipelineTerm(EV));
    }

    @Test
    void reprocessingStillDropsTheIndexAndRecordsItsCodeForFurtherRuns() {
        // Reprocessing indexes streams already in the index: it starts fresh whatever the code. The index is then
        // written by the current code, so a further run of new Events adds to it.
        elasticReprocess();
        w.indexingCode.record(w.pipelineDoc("p1"));

        final Gated gated = reprocessed(Map.of("stream_ids", List.of(5), "source_pipeline_uuid", "ev"));

        assertThat(gated.statuses()).containsExactly("drop_first", "needs_approval");
        assertThat(gated.gates().getFirst()).doesNotContainKey("why_not_added");
        w.elasticSettingChanged("p1");
        assertThat(w.indexingCode.changedSince(w.pipelineDoc("p1"))).isPresent();
        reprocessed(Map.of("stream_ids", List.of(5), "source_pipeline_uuid", "ev"));
        assertThat(w.indexingCode.changedSince(w.pipelineDoc("p1"))).isEmpty();
    }

    @Test
    void reprocessingIntoElasticsearchIsRefusedWhileNoMatchingTemplateIsOnTheCluster() {
        // As create_processor_filter: indexing before the template is committed makes the index with a dynamic mapping
        // the template can't change later.
        elasticReprocess();
        w.elasticIndexDoc("ecs-acme-v2", null);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final ToolResult result = call(Map.of("stream_ids", List.of(5), "source_pipeline_uuid", "ev"),
                user.context());

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("No index template matching Elasticsearch index 'ecs-acme-v2' is on "
                                           + "cluster ES_DEV (read through Elastic Index 'ecs-acme-v2')")
                .contains("the agreed index template 'ecs-acme-v2' (PUT _index_template/ecs-acme-v2,")
                .contains("then " + ToolName.REPROCESS_STREAMS.id() + " again. Nothing was processed.");
        assertThat(user.forms()).isEmpty();
        assertThat(w.created).isEmpty();
    }

    @Test
    void reprocessingIntoElasticsearchGoesOnWhenATemplateMatchingTheIndexIsOnTheCluster() {
        elasticReprocess();
        w.elasticIndexDoc("ecs-acme-v2", "ecs-acme-v2");

        final Gated gated = reprocessed(Map.of("stream_ids", List.of(5), "source_pipeline_uuid", "ev"));

        assertThat(gated.statuses()).containsExactly("drop_first", "needs_approval");
        assertThat(w.created.getLast().isEnabled()).isTrue();
    }

    @Test
    void reprocessingIntoElasticsearchWhoseTemplatesCantBeReadLeavesItToTheApproval() {
        // No Elastic Index doc names the index: the cluster's templates can't be read, and the approval asks.
        elasticReprocess();

        final Gated gated = reprocessed(Map.of("stream_ids", List.of(5), "source_pipeline_uuid", "ev"));

        assertThat(gated.statuses()).last().isEqualTo("needs_approval");
        assertThat(w.created.getLast().isEnabled()).isTrue();
    }

    @Test
    void reprocessingIntoARenamedIndexTheClusterDoesntHaveNeedsNoDrop() {
        // After rename_index the new name holds nothing: asking for it to be dropped would leave the user nothing to
        // do, and index_dropped would never be given.
        elasticReprocess();
        w.elasticRenamed("p1", "ecs-acme-v3");

        final Gated gated = reprocessed(Map.of("stream_ids", List.of(5), "source_pipeline_uuid", "ev"));

        assertThat(gated.statuses()).containsExactly("needs_approval");
        final Map<String, Object> details = TestCreateProcessorFilterTool.details(gated.gates().getFirst());
        assertThat(details).doesNotContainKey(IndexingRuns.ALREADY_INDEXED);
        assertThat(String.valueOf(details.get(ExistingIndexes.EXISTING_INDEX)))
                .contains("'ecs-acme-v3' isn't on cluster ES_DEV yet")
                .contains("nothing to drop");
        assertThat(String.valueOf(gated.gates().getFirst().get("summary"))).doesNotContain("once the index is dropped");
        assertThat(w.lookedUp).isNotEmpty().containsOnly("c:ecs-acme-v3");
        assertThat(w.created.getLast().isEnabled()).isTrue();
    }

    @ParameterizedTest
    @MethodSource("clusterStates")
    void reprocessingAsksForADropOnlyWhenTheClusterMayHoldDocuments(final Presence presence,
                                                                     final boolean dropAsked) {
        elasticReprocess();
        w.presences.put("ecs-acme-v2", presence);

        final Map<String, Object> result = ProcessingWorld.json(call(Map.of("stream_ids", List.of(5),
                "source_pipeline_uuid", "ev"), BuildToolCalls.user(Map.of("value", true)).context()));

        if (dropAsked) {
            assertThat(result).containsEntry("status", "drop_first");
            assertThat(String.valueOf(result.get("hint"))).contains("rename_index");
        } else {
            assertThat(result).containsEntry("enabled", true);
        }
    }

    static Stream<Arguments> clusterStates() {
        return Stream.of(
                // Holding documents: dropped first.
                Arguments.of(new Presence(State.PRESENT, List.of(), List.of("ecs-acme-v2"), List.of(), 7L, null),
                        true),
                // The cluster couldn't be read: asked as before.
                Arguments.of(Presence.unknown("connection refused"), true),
                // There and empty: nothing to drop.
                Arguments.of(new Presence(State.PRESENT, List.of(), List.of("ecs-acme-v2"), List.of(), 0L, null),
                        false),
                // Not there: nothing to drop.
                Arguments.of(Presence.absent(), false));
    }

    // An Elasticsearch indexing pipeline of the build, its agreed template, that indexed Events stream 5 before, its
    // documents on the cluster.
    private void elasticReprocess() {
        w.pipeline(P1, true, ProcessingWorld.withAgreed(ProcessingWorld.agreed(
                "PUT _index_template/ecs-acme-v2\n{}")));
        w.elastic("p1");
        w.pipeline(EV, true, null);
        w.translation("ev");
        w.stream(5, "ACME-EVENTS", "Events", "ev", 4L);
        w.idFilter("p1", 3, 5);
        w.steppedClean(P1);
        w.presences.put("ecs-acme-v2", new Presence(State.PRESENT, List.of(), List.of("ecs-acme-v2"), List.of(),
                40L, null));
    }

    @Test
    void anElasticsearchIndexSaidDroppedThatStillHoldsDocumentsIsNotReprocessedInto() {
        // index_dropped is checked, not taken on trust: an index still holding documents would mix the earlier
        // run's documents with the new ones.
        w.pipeline(P1, true, ProcessingWorld.withAgreed(ProcessingWorld.agreed(
                "PUT _index_template/ecs-acme-v2\n{}")));
        w.elastic("p1");
        w.pipeline(EV, true, null);
        w.translation("ev");
        w.stream(5, "ACME-EVENTS", "Events", "ev", 4L);
        w.idFilter("p1", 3, 5);
        w.steppedClean(P1);
        w.presences.put("ecs-acme-v2", new Presence(State.PRESENT, List.of(), List.of("ecs-acme-v2"), List.of(),
                7L, null));

        final Map<String, Object> result = ProcessingWorld.json(call(Map.of("stream_ids", List.of(5),
                "source_pipeline_uuid", "ev", "index_dropped", true), BuildToolCalls.user(Map.of("value", true))
                .context()));

        assertThat(result).containsEntry("status", ExistingIndexes.STATUS).containsEntry("exists_as", "an index");
        assertThat(String.valueOf(result.get("problem"))).contains("still exists").contains("holding 7 document(s)");
        assertThat(TestCreateProcessorFilterTool.actions(result)).extracting(action -> action.get("request"))
                .containsExactly("DELETE ecs-acme-v2");
        assertThat(String.valueOf(result.get("hint"))).contains(ToolName.REPROCESS_STREAMS.id() + " again");
        assertThat(w.created).isEmpty();
        // Looked up before the drop would be asked for, and again as said dropped.
        assertThat(w.lookedUp).containsExactly("c:ecs-acme-v2", "c:ecs-acme-v2");
    }

    @ParameterizedTest
    @MethodSource("luceneIndexes")
    void reprocessingIntoTheBuildsOwnLuceneIndexEmptiesItFirst(final boolean inBuild,
                                                                final boolean otherWriter,
                                                                final boolean emptied) {
        // An indexing XSLT fixed and its stream reprocessed mustn't leave each event in the index twice.
        w.pipeline(P1, true, null);
        w.lucene("p1", LUCENE);
        w.buildFeed("ACME");
        w.stream(5, "ACME", "Raw Events", null, null);
        w.stream(6, "ACME", "Raw Events", null, null);
        w.idFilter("p1", 3, 5, 6);
        if (inBuild) {
            w.world.inBuild(ProcessingWorld.BUILD, LuceneIndexDoc.TYPE, LUCENE.getName(), LUCENE.getUuid());
        } else {
            w.world.add(LuceneIndexDoc.TYPE, LUCENE.getName(), w.world.folder("System/Indexes").uuid,
                    LUCENE.getUuid());
        }
        if (otherWriter) {
            final DocRef p2 = new DocRef("Pipeline", "p2", "Acme-Other");
            w.pipeline(p2, true, null);
            w.lucene("p2", LUCENE);
        }
        Mockito.when(w.indexResource.find(any(FindIndexShardCriteria.class))).thenReturn(new ResultPage<>(List.of(
                shard(434, IndexShardStatus.OPEN, 5), shard(400, IndexShardStatus.DELETED, 3))));

        w.steppedClean(P1);

        final Gated gated = reprocessed(Map.of("stream_ids", List.of(5)));

        final Map<String, Object> details = TestCreateProcessorFilterTool.details(gated.gates().getLast());
        assertThat(gated.result().get("enabled")).isEqualTo(true);
        assertThat(w.created.getLast().isEnabled()).isTrue();
        // The server empties only its build's own index; any other is the user's, first, from its doc.
        if (emptied) {
            assertThat(gated.statuses()).containsExactly("needs_approval");
            assertThat(String.valueOf(details.get("earlier documents"))).contains("deleted first");
            assertThat(details).doesNotContainKey("already indexed");
            assertThat(w.deletedShards).containsExactly("node1a:[434]");
            final ArgumentCaptor<FindIndexShardCriteria> found = ArgumentCaptor.forClass(FindIndexShardCriteria.class);
            Mockito.verify(w.indexResource).find(found.capture());
            assertThat(found.getValue().getIndexUuidSet().getSet()).containsExactly("ix");
            assertThat(found.getValue().getIndexUuidSet().isMatchAll()).isFalse();
        } else {
            assertThat(gated.statuses()).containsExactly("drop_first", "needs_approval");
            assertThat(TestCreateProcessorFilterTool.actions(gated.gates().getFirst()))
                    .extracting(action -> action.get("action"))
                    .containsExactly("open_document");
            assertThat(String.valueOf(details.get("already indexed"))).contains("delete its shards");
            assertThat(details).doesNotContainKey("earlier documents");
            assertThat(w.deletedShards).isEmpty();
        }
    }

    static Stream<Arguments> bounds() {
        return Stream.of(
                Arguments.of(LongStream.rangeClosed(1, 1_001).boxed().toList(), "Give 1 to 1000 streams, every "
                                                                                 + "stream of the set in one call"),
                Arguments.of(List.of(5L, 7L), "[7] have not been processed"));
    }

    static Stream<Arguments> luceneIndexes() {
        return Stream.of(
                // The build's own index: emptied first, starting fresh.
                Arguments.of(true, false, true),
                // Another pipeline of the build writes to it.
                Arguments.of(true, true, false),
                // Not the build's.
                Arguments.of(false, false, false));
    }

    // p1, a translation pipeline in the build, stepped clean, reading streams 5 and 6 of its feed ACME.
    private void translationInBuild() {
        w.pipeline(P1, true, null);
        w.translation("p1");
        w.buildFeed("ACME");
        w.steppedClean(P1);
        w.stream(5, "ACME", "Raw Events", null, null);
        w.stream(6, "ACME", "Raw Events", null, null);
    }

    private static IndexShard shard(final long id, final IndexShardStatus status, final int documents) {
        return IndexShard.builder()
                .id(id)
                .status(status)
                .documentCount(documents)
                .nodeName("node1a")
                .indexUuid("ix")
                .build();
    }

    private ToolResult call(final Map<String, Object> arguments) {
        return call(arguments, ProcessingWorld.context());
    }

    private ToolResult call(final Map<String, Object> arguments, final ToolCallContext context) {
        final Map<String, Object> all = new LinkedHashMap<>(arguments);
        all.put("pipeline_uuid", "p1");
        return ShownFirst.execute(w.reprocessTool(), BuildToolCalls.call(ToolName.REPROCESS_STREAMS.id(),
                JsonUtil.writeValueAsString(all)), context);
    }

    // Calls as a user agreeing to every gate: the gates seen (each form, as the round it once was, and each
    // drop_first), and the final result.
    private Gated reprocessed(final Map<String, Object> arguments) {
        final Map<String, Object> given = new LinkedHashMap<>(arguments);
        final List<Map<String, Object>> gates = new ArrayList<>();
        // The user agrees in every form the call shows.
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        while (true) {
            final int asked = user.forms().size();
            final ToolResult called = call(given, user.context());
            gates.addAll(user.forms().subList(asked, user.forms().size()));
            assertThat(called.isError()).as(called.text()).isFalse();
            final Map<String, Object> result = ProcessingWorld.json(called);
            final String status = String.valueOf(result.get("status"));
            if ("drop_first".equals(status)) {
                gates.add(result);
                // The cluster admin drops it.
                w.presences.clear();
                given.put("index_dropped", true);
                continue;
            }
            return new Gated(gates, result);
        }
    }


    // --------------------------------------------------------------------------------


    // The gates a call went through, and its result.
    private record Gated(List<Map<String, Object>> gates, Map<String, Object> result) {

        List<String> statuses() {
            return gates.stream().map(gate -> String.valueOf(gate.get("status"))).toList();
        }
    }
}
