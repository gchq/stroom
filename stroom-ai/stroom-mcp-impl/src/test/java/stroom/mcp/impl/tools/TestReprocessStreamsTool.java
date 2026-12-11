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
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.UserQuestions;
import stroom.docref.DocRef;
import stroom.index.shared.FindIndexShardCriteria;
import stroom.index.shared.IndexShard;
import stroom.index.shared.IndexShard.IndexShardStatus;
import stroom.index.shared.LuceneIndexDoc;
import stroom.pipeline.shared.PipelineDoc;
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

/// reprocess_streams, and the wrong move refused: each case was seen in testing, as its comment says.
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
        // An events pipeline in a build: the user approves, and the filter is created enabled (asked for by the
        // user).
        translationInBuild();
        w.idFilter("p1", 3, 5);
        w.output(6, 99, "Events", "p1", 3);

        final Gated gated = reprocessed(Map.of("stream_ids", List.of(5, 6)));

        assertThat(gated.statuses()).containsExactly("needs_approval");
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
        // Seen in testing: after an Events reprocess the index held the Events it replaced, and the plan said
        // indexed. The hint offers indexing the new Events once processing finishes.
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
                // Seen in testing: the agent didn't know a search of the index finds none of the replaced Events.
                .contains("searches won't show them from now on: a search looks up each hit's stream");
        // The user is told too, before approving.
        assertThat(String.valueOf(gated.gates().getLast().get("summary")))
                .contains("searches of the build's index won't show these streams' events");
    }

    @Test
    void reprocessingEventsAnIndexingFilterReadsByTheirPipelineSaysItIndexesTheNewOnes() {
        // L-06 in a review (2026-12-02): an indexing filter reading the events pipeline's Events by their pipeline
        // (made before a build's indexing took stream ids only) indexes the new Events as they are written; the
        // hint said to index them with create_processor_filter, dropping the index first, which would have dropped
        // what that filter indexed too.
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

        final ToolResult result = tool.execute(BuildToolCalls.call(ReprocessStreamsTool.NAME,
                JsonUtil.writeValueAsString(Map.of("pipeline_uuid", "ev", "stream_ids", List.of(4)))),
                BuildToolCalls.user(Map.of("value", true)).context());

        assertThat(result.isError()).as(result.text()).isFalse();
        assertThat(String.valueOf(ProcessingWorld.json(result).get("hint")))
                .contains("Enabled filter 31 of 'Acme' reads this pipeline's Events by their pipeline",
                        "the new Events are indexed as they are written, with no create_processor_filter for them")
                .doesNotContain("create_processor_filter on the indexing pipeline with the new Events stream ids");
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
    void reprocessingIsBoundedToTenStreamsItAlreadyProcessed(final List<Long> ids, final String message) {
        translationInBuild();
        w.idFilter("p1", 3, 5);

        final ToolResult result = call(Map.of("stream_ids", ids));

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains(message);
        assertThat(w.created).isEmpty();
    }

    @Test
    void reprocessingCodeNeverSteppedCleanIsRefused() {
        // Found reviewing the tools: create_processor_filter refused code not stepped clean, reprocess_streams
        // didn't, so streams were processed again through code never proved (the user asked for the same gate).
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
        assertThat(String.valueOf(gated.gates().getLast().get("summary"))).contains("once the index is dropped");
        assertThat(w.created.getLast().isEnabled()).isTrue();
        assertThat(gated.result().get("filter_id")).isEqualTo(9);
        assertThat(w.lastExpression().getChildren().get(1)).isEqualTo(ProcessorFilterWrites.pipelineTerm(EV));
    }

    @Test
    void reprocessingStillDropsTheIndexAndRecordsItsCodeForFurtherRuns() {
        // Reprocessing indexes streams already in the index: it starts fresh whatever the code (decided by the user,
        // 2026-12-02). The index is then written by the current code, so a further run of new Events adds to it.
        elasticReprocess();
        w.indexingCode.record(w.pipelineDoc("p1"));

        final Gated gated = reprocessed(Map.of("stream_ids", List.of(5), "source_pipeline_uuid", "ev"));

        assertThat(gated.statuses()).containsExactly("drop_first", "needs_approval");
        assertThat(gated.gates().getFirst()).doesNotContainKey("why_not_added");
        w.world.docs.put("p1", w.pipelineDoc("p1").copy()
                .pipelineData(w.layer("p1", "xsltFilter", "XSLTFilter").data())
                .build());
        assertThat(w.indexingCode.changedSince(w.pipelineDoc("p1"))).isPresent();
        reprocessed(Map.of("stream_ids", List.of(5), "source_pipeline_uuid", "ev"));
        assertThat(w.indexingCode.changedSince(w.pipelineDoc("p1"))).isEmpty();
    }

    @Test
    void reprocessingIntoElasticsearchIsRefusedWhileNoMatchingTemplateIsOnTheCluster() {
        // As create_processor_filter (decision 13, 2026-12-01): indexing before the template is committed makes the
        // index with a dynamic mapping the template can't change later.
        elasticReprocess();
        w.elasticIndexDoc("ecs-acme-v2", null);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final ToolResult result = call(Map.of("stream_ids", List.of(5), "source_pipeline_uuid", "ev"),
                user.context());

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).contains("No index template matching Elasticsearch index 'ecs-acme-v2' is on "
                                           + "cluster ES_DEV (read through Elastic Index 'ecs-acme-v2')")
                .contains("the agreed index template 'ecs-acme-v2' (PUT _index_template/ecs-acme-v2,")
                .contains("then " + ReprocessStreamsTool.NAME + " again. Nothing was processed.");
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

    // An Elasticsearch indexing pipeline of the build, its agreed template, that indexed Events stream 5 before.
    private void elasticReprocess() {
        w.pipeline(P1, true, ProcessingWorld.withAgreed(ProcessingWorld.agreed(
                "PUT _index_template/ecs-acme-v2\n{}")));
        w.elastic("p1");
        w.pipeline(EV, true, null);
        w.translation("ev");
        w.stream(5, "ACME-EVENTS", "Events", "ev", 4L);
        w.idFilter("p1", 3, 5);
        w.steppedClean(P1);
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
        assertThat(String.valueOf(result.get("hint"))).contains(ReprocessStreamsTool.NAME + " again");
        assertThat(w.created).isEmpty();
        assertThat(w.lookedUp).containsExactly("c:ecs-acme-v2");
    }

    @ParameterizedTest
    @MethodSource("luceneIndexes")
    void reprocessingIntoTheBuildsOwnLuceneIndexEmptiesItFirst(final boolean inBuild,
                                                                final boolean otherWriter,
                                                                final boolean emptied) {
        // Seen (eval, Haiku): an indexing XSLT fixed and its stream reprocessed left each event in the index twice.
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
                Arguments.of(LongStream.rangeClosed(1, 11).boxed().toList(), "Give 1 to 10 streams"),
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
        return w.reprocessTool().execute(BuildToolCalls.call(ReprocessStreamsTool.NAME,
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
            final String shownId = BuildToolCalls.shownId(called);
            if (shownId != null) {
                // The approval's details shown in the chat first.
                given.put(UserQuestions.SHOWN_ARG, shownId);
                continue;
            }
            assertThat(called.isError()).as(called.text()).isFalse();
            final Map<String, Object> result = ProcessingWorld.json(called);
            final String status = String.valueOf(result.get("status"));
            if ("drop_first".equals(status)) {
                gates.add(result);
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
