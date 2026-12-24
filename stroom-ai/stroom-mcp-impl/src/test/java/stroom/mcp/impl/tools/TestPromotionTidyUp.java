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

import stroom.ai.impl.tools.streams.StreamReader;
import stroom.dashboard.shared.ComponentConfig;
import stroom.dashboard.shared.DashboardConfig;
import stroom.dashboard.shared.DashboardDoc;
import stroom.dashboard.shared.QueryComponentSettings;
import stroom.docref.DocRef;
import stroom.docstore.api.DocDependencyService;
import stroom.documentation.shared.DocumentationDoc;
import stroom.feed.shared.FeedDoc;
import stroom.importexport.shared.Dependency;
import stroom.importexport.shared.DependencyCriteria;
import stroom.index.shared.IndexResource;
import stroom.index.shared.LuceneIndexDoc;
import stroom.meta.api.MetaService;
import stroom.meta.shared.FindMetaCriteria;
import stroom.meta.shared.Meta;
import stroom.meta.shared.Status;
import stroom.pipeline.shared.PipelineDoc;
import stroom.processor.shared.ProcessorFilter;
import stroom.processor.shared.QueryData;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.shared.NullSafe;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

/// The tidy-up at promotion: which of a build's documents are its test documents, which of them are proven its own
/// to tidy up, and the order it is carried out in (streams, shards, then documents), each failure kept to its item.
class TestPromotionTidyUp {

    private static final String BUILD = "bb";

    private final BuildWorld world = new BuildWorld();
    private final ProcessorFilters processorFilters = Mockito.mock(ProcessorFilters.class);
    private final MetaService metaService = Mockito.mock(MetaService.class);
    private final IndexResource indexResource = Mockito.mock(IndexResource.class);
    private final DocDependencyService dependencies = Mockito.mock(DocDependencyService.class);
    private final PromotionTidyUp tidyUp = new PromotionTidyUp(world.guard(), world.records(), world.documentAccess,
            () -> processorFilters, () -> metaService, () -> indexResource, () -> dependencies);
    private final List<Map<String, Object>> docs = new ArrayList<>();

    @BeforeEach
    void setUp() {
        Mockito.when(processorFilters.canManageProcessors()).thenReturn(true);
    }

    @Test
    void whatTheTidyUpDidIsSaidInThePastTenseWithWhatItCouldNotRemove() {
        final String shown = PromotionTidyUp.tidiedShown(List.of(
                Map.of("document", "feed 'A-MCP-TEST'", "streams_marked_deleted", 1L, "deleted", true),
                Map.of("document", "Lucene index 'IX-MCP-TEST'", "shards_deleted", 3L, "deleted", true),
                Map.of("document", "test processor filters 4, 5 of pipeline 'A-Events'", "streams_marked_deleted",
                        2L, "filters_deleted", 2L),
                Map.of("document", "feed 'A'", "streams_marked_deleted", 6L),
                Map.of("document", "dashboard 'IX-VERIFY'", "deleted", false, "skipped", "left in the workspace: "
                                                                                        + "the test index it "
                                                                                        + "searches wasn't tidied "
                                                                                        + "up"),
                Map.of("document", "Elasticsearch index 'ES-MCP-TEST'", "deleted", false, "failed", "deleting it: no "
                                                                                                    + "permission")));

        assertThat(shown).isEqualTo("#### Test data removed\n\n"
                                    + "- Deleted feed 'A-MCP-TEST', and marked its 1 stream deleted.\n"
                                    + "- Deleted Lucene index 'IX-MCP-TEST', and deleted its 3 shards.\n"
                                    + "- Deleted test processor filters 4, 5 of pipeline 'A-Events', and marked the 2 "
                                    + "streams they made deleted.\n"
                                    + "- Marked deleted the 6 streams of the build's sample on feed 'A', and what was "
                                    + "made from them.\n\n"
                                    + "#### Test data not removed, left in the workspace\n\n"
                                    + "- Dashboard 'IX-VERIFY': the test index it searches wasn't tidied up.\n"
                                    + "- Elasticsearch index 'ES-MCP-TEST': deleting it: no permission.");
        assertThat(PromotionTidyUp.tidiedShown(List.of())).isEmpty();
    }

    @Test
    void theTestDocumentsAreTheNamedOrRecordedTestFeedsTheTestIndexesAndTheirDashboards() {
        inBuild(FeedDoc.TYPE, "ACME-MCP-TEST", "named");
        final DocRef recorded = inBuild(FeedDoc.TYPE, "ACME-OUT", "recorded");
        world.records().update(BUILD, recorded, entry -> entry.put(BuildFeeds.OUTPUT_FOR, List.of("ACME")));
        // A source type group's own output feed is promoted with the build: not a test feed.
        final DocRef group = inBuild(FeedDoc.TYPE, "ACME-GROUP-EVENTS", "group");
        world.records().update(BUILD, group, entry -> {
            entry.put(BuildFeeds.OUTPUT_FOR, List.of("ACME"));
            entry.put(BuildFeeds.GROUP_OUTPUT, "Group");
        });
        inBuild(FeedDoc.TYPE, "ACME", "feed");
        inBuild(LuceneIndexDoc.TYPE, "ACME-INDEX-MCP-TEST", "ti");
        inBuild(LuceneIndexDoc.TYPE, "ACME-INDEX", "own-index");
        dashboard("on-test", "ACME-INDEX-MCP-TEST-VERIFY", "ti");
        dashboard("on-own", "ACME-INDEX-VERIFY", "own-index");
        dashboard("on-both", "BOTH-VERIFY", "ti", "own-index");
        dashboard("not-verify", "ACME overview", "ti");

        // A verification dashboard on the build's own index, or on a test index standing in for a production one, is
        // promoted (re-pointed at the production index): not a test document.
        assertThat(tidyUp.testDocs(BUILD, docs, Map.of("ti", "prod-ix")))
                .containsExactlyInAnyOrder("named", "recorded", "ti");
        assertThat(tidyUp.testDocs(BUILD, docs, Map.of()))
                .containsExactlyInAnyOrder("named", "recorded");
    }

    @Test
    void anIndexTheAgentMadeToTestWithThatNothingPromotedUsesIsATestIndexWithItsDashboard() {
        // The agent's own ACME-INDEX-TEST, and the verification dashboard on it, are not promoted beside the new
        // version's pipeline.
        inBuild(LuceneIndexDoc.TYPE, "ACME-INDEX-TEST", "own-test");
        inBuild(LuceneIndexDoc.TYPE, "ACME-INDEX", "own-index");
        dashboard("on-own-test", "ACME-INDEX-TEST-VERIFY", "own-test");
        dashboard("on-own", "ACME-INDEX-VERIFY", "own-index");

        // The dashboard on the build's own index is promoted, re-pointed at it.
        assertThat(tidyUp.testDocs(BUILD, docs, Map.of(), Set.of("own-test", "on-own-test")))
                .containsExactlyInAnyOrder("own-test", "on-own-test");
        // An Elastic Index doc the agent made to test with, the same way.
        inBuild(ElasticIndexDoc.TYPE, "ACME-ES-TEST", "own-es-test");
        assertThat(tidyUp.testDocs(BUILD, docs, Map.of(), Set.of("own-es-test"))).containsExactlyInAnyOrder(
                "own-es-test");
        // Unused alone doesn't make an index a test index: PromotionUses leaves out only one its name marks so.
        assertThat(tidyUp.testDocs(BUILD, docs, Map.of(), Set.of())).isEmpty();
    }

    @Test
    void aSampleFilterWhoseStreamsAreAllDeletedReadsNothing() {
        // An earlier build's sample filter, left on its promoted indexing pipeline, may pick a stream of that build's
        // test feed, deleted by its tidy-up; the later build's test feed, of the same name, must not then be said to be
        // read by the production pipeline and never tidied up.
        Mockito.when(metaService.getMeta(6L, true)).thenReturn(Meta.builder().id(6L).status(Status.DELETED).build());
        Mockito.when(metaService.getMeta(7L, true)).thenReturn(Meta.builder().id(7L).status(Status.UNLOCKED).build());
        final ExpressionTerm pipeline = ProcessorFilterWrites.pipelineTerm(new DocRef(PipelineDoc.TYPE, "ev"));

        assertThat(tidyUp.readsLiveStreams(filter(ProcessorFilterWrites.term("Id", 6), pipeline))).isFalse();
        // A stream gone altogether: read by nothing.
        assertThat(tidyUp.readsLiveStreams(filter(ProcessorFilterWrites.term("Id", 8)))).isFalse();
        // One of its streams still there: it reads that.
        assertThat(tidyUp.readsLiveStreams(filter(ExpressionOperator.builder().op(Op.OR)
                .addTerm(ProcessorFilterWrites.term("Id", 6))
                .addTerm(ProcessorFilterWrites.term("Id", 7))
                .build()))).isTrue();
        // A feed named, or no stream picked: what arrives in the feed is read.
        assertThat(tidyUp.readsLiveStreams(filter(ProcessorFilterWrites.term("Id", 6),
                ProcessorFilterWrites.term("Feed", "ACME-MCP-TEST")))).isTrue();
        assertThat(tidyUp.readsLiveStreams(filter(ProcessorFilterWrites.term("Type", "Events"), pipeline)))
                .isTrue();
    }

    @Test
    void onlyWhatTheBuildProvablyMadeAndNothingOutsideItUsesIsTidied() {
        final DocRef tidied = inBuild(FeedDoc.TYPE, "A-MCP-TEST", "a");
        // Not tagged as the tools': made by hand in the workspace.
        world.add(FeedDoc.TYPE, "B-MCP-TEST", world.folder("System/" + BuildWorld.WORKSPACE + "/" + BUILD).uuid, "b");
        docs.add(FakeBuildFacts.doc(FeedDoc.TYPE, "b", "B-MCP-TEST"));
        // Outside the workspace.
        world.add(FeedDoc.TYPE, "C-MCP-TEST", world.folder("System/Feeds").uuid, "c");
        docs.add(FakeBuildFacts.doc(FeedDoc.TYPE, "c", "C-MCP-TEST"));
        // A feed the build works from.
        inBuild(FeedDoc.TYPE, "D-MCP-TEST", "d");
        // Named by a pipeline outside the build.
        inBuild(FeedDoc.TYPE, "E-MCP-TEST", "e");
        world.add(PipelineDoc.TYPE, "PROD", world.folder("System/Feeds").uuid, "prod");
        Mockito.when(dependencies.fetchDependencies(any(), any())).thenAnswer(inv -> {
            final String asked = inv.getArgument(0, DependencyCriteria.class).getPartialName();
            final Dependency prod = new Dependency(new DocRef(PipelineDoc.TYPE, "prod", "PROD"),
                    new DocRef(FeedDoc.TYPE, "e", "E-MCP-TEST"), true);
            return asked.endsWith(":=e")
                    ? new ResultPage<>(List.of(prod))
                    : new ResultPage<>(List.of());
        });
        // Its streams read by the build's own pipeline: still the build's.
        world.add(PipelineDoc.TYPE, "OWN", world.folder("System/" + BuildWorld.WORKSPACE + "/" + BUILD).uuid, "own",
                WriteGuard.MANAGED);
        Mockito.when(processorFilters.pipelinesReading(eq("A-MCP-TEST"), any())).thenReturn(List.of(Map.of("uuid",
                "own", "name", "OWN")));

        final PromotionTidyUp.Plan plan = tidyUp.plan(BUILD, docs, kept(), Set.of("a", "b", "c", "d", "e"),
                List.of("D-MCP-TEST"));

        assertThat(plan.items()).extracting(PromotionTidyUp.Item::doc).containsExactly(tidied);
        assertThat(plan.passedOver()).containsExactly(
                "test feed 'B-MCP-TEST': the tools didn't make it",
                "test feed 'C-MCP-TEST': it isn't in the build's workspace",
                "test feed 'D-MCP-TEST': it is a feed the build works from",
                "test feed 'E-MCP-TEST': used outside the build, by Pipeline 'PROD'");
        // Not kept by the promotion (promoted): never tidied.
        assertThat(tidyUp.plan(BUILD, docs, List.of(), Set.of("a"), List.of()).items()).isEmpty();
    }

    @Test
    void aTestIndexADocumentThePromotionMovesSearchesIsSaidUpFrontAndKept() {
        // A dashboard of the build not named -VERIFY, searching the test index, is promoted; the test index must not be
        // tidied up from under it, as if only what was outside the build counted.
        final DocRef index = inBuild(LuceneIndexDoc.TYPE, "IX-MCP-TEST", "ti");
        world.records().update(BUILD, index, entry -> entry.put(BuildTestIndexes.TEST_INDEX_FOR, "prod-ix"));
        dashboard("overview", "ACME overview", "ti");
        dependsOn("ti", new DocRef(DashboardDoc.TYPE, "overview", "ACME overview"));
        final List<PromotionLayout.Step> steps = docs.stream()
                .map(doc -> new PromotionLayout.Step(doc, "overview".equals(doc.get("uuid"))
                        ? PromotionLayout.MOVE
                        : PromotionLayout.KEEP, "left", null))
                .toList();

        final PromotionTidyUp.Plan plan = tidyUp.plan(BUILD, docs, steps, tidyUp.testDocs(BUILD, docs,
                Map.of("ti", "prod-ix")), List.of());

        assertThat(plan.items()).isEmpty();
        assertThat(plan.passedOver()).containsExactly("test index 'IX-MCP-TEST': used outside the build, by "
                                                      + "Dashboard 'ACME overview' (the promotion moves it to "
                                                      + "production)");
    }

    @Test
    void aTestFeedAPromotedDocumentNamesIsCheckedAgainOnceItIsPromotedAndKept() {
        // A promoted pipeline naming the test feed in a property the promotion doesn't rewrite. Before the promotion it
        // is the build's (a pipeline's names may yet be rewritten): once promoted, it is outside the build, so the test
        // feed and its streams are kept.
        inBuild(FeedDoc.TYPE, "A-MCP-TEST", "a");
        final DocRef pipeline = world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-Events", "pp");
        docs.add(FakeBuildFacts.doc(PipelineDoc.TYPE, "pp", "ACME-Events"));
        dependsOn("a", pipeline);
        final List<PromotionLayout.Step> steps = docs.stream()
                .map(doc -> new PromotionLayout.Step(doc, "pp".equals(doc.get("uuid"))
                        ? PromotionLayout.MOVE
                        : PromotionLayout.KEEP, "left", null))
                .toList();
        final PromotionTidyUp.Plan plan = tidyUp.plan(BUILD, docs, steps, Set.of("a"), List.of());
        assertThat(plan.items()).extracting(PromotionTidyUp.Item::doc).extracting(DocRef::getUuid)
                .containsExactly("a");
        // Promoted.
        world.move("pp", world.folder("System/Feeds/Acme").uuid);

        final List<Map<String, Object>> done = tidyUp.apply(BUILD, plan);

        assertThat(done).containsExactly(Map.of("document", "feed 'A-MCP-TEST'", "deleted", false, "skipped",
                "left in the workspace: used outside the build since it was promoted, by Pipeline 'ACME-Events'"));
        Mockito.verify(metaService, Mockito.never()).updateStatus(any(FindMetaCriteria.class), any(), any());
        assertThat(world.nodes).containsKey("a");
    }

    @Test
    void aPromotedPipelinesOwnProcessorFilterOnTheTestFeedDoesNotKeepIt() {
        // Its filter, made in the build, read the sample's streams in the test feed for the build only.
        inBuild(FeedDoc.TYPE, "A-MCP-TEST", "a");
        world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-Indexing", "pi");
        docs.add(FakeBuildFacts.doc(PipelineDoc.TYPE, "pi", "ACME-Indexing"));
        Mockito.when(processorFilters.pipelinesReading(eq("A-MCP-TEST"), any())).thenReturn(List.of(Map.of("uuid",
                "pi", "name", "ACME-Indexing")));
        Mockito.when(metaService.updateStatus(any(FindMetaCriteria.class), Mockito.<Status>isNull(),
                Mockito.eq(Status.DELETED))).thenReturn(2);
        final List<PromotionLayout.Step> steps = docs.stream()
                .map(doc -> new PromotionLayout.Step(doc, "pi".equals(doc.get("uuid"))
                        ? PromotionLayout.MOVE
                        : PromotionLayout.KEEP, "left", null))
                .toList();
        final PromotionTidyUp.Plan plan = tidyUp.plan(BUILD, docs, steps, Set.of("a"), List.of());
        world.move("pi", world.folder("System/Feeds/Acme").uuid);

        final List<Map<String, Object>> done = tidyUp.apply(BUILD, plan);

        assertThat(done).containsExactly(Map.of("document", "feed 'A-MCP-TEST'", "streams_marked_deleted", 2L,
                "deleted", true));
    }

    @Test
    void whatReadsATestFeedUncheckedLeavesItAlone() {
        // Fail closed: without Manage Processors the filters reading it can't be read.
        inBuild(FeedDoc.TYPE, "A-MCP-TEST", "a");
        Mockito.when(processorFilters.canManageProcessors()).thenReturn(false);

        final PromotionTidyUp.Plan plan = tidyUp.plan(BUILD, docs, kept(), Set.of("a"), List.of());

        assertThat(plan.items()).isEmpty();
        assertThat(plan.passedOver()).containsExactly("test feed 'A-MCP-TEST': what uses it couldn't be checked (the "
                                                      + "processor filters reading it need Manage Processors)");
    }

    @Test
    void aPipelinesBuildStreamsAreGoneOnlyWhenItsWholeTestProcessingAndEveryTestFeedWereTidied() {
        final DocRef feed = new DocRef(FeedDoc.TYPE, "tf", "ACME-MCP-TEST");
        final DocRef events = new DocRef(PipelineDoc.TYPE, "ev", "ACME-Events");
        final DocRef indexing = new DocRef(PipelineDoc.TYPE, "ip", "ACME-Indexing");
        final PromotionTidyUp.Item feedItem = new PromotionTidyUp.Item(PromotionTidyUp.Kind.FEED, feed, 5, null, 0,
                Set.of());
        final PromotionTidyUp.Item eventsItem = new PromotionTidyUp.Item(PromotionTidyUp.Kind.TEST_PROCESSING, events,
                0, null, 0, Set.of(), null, new PromotionTidyUp.Processing(List.of(188), List.of(), Set.of("tf")));
        // A filter of the build's on the indexing pipeline kept running: what it made isn't all gone.
        final PromotionTidyUp.Item indexingItem = new PromotionTidyUp.Item(PromotionTidyUp.Kind.TEST_PROCESSING,
                indexing, 0, null, 0, Set.of(), null, new PromotionTidyUp.Processing(List.of(189), List.of(),
                Set.of("tf"), false));
        final PromotionTidyUp.Plan plan = new PromotionTidyUp.Plan(true, List.of(feedItem, eventsItem, indexingItem),
                List.of(), Set.of());
        final Map<String, Object> feedDone = Map.of("document", "feed 'ACME-MCP-TEST'", "streams_marked_deleted", 5L,
                "deleted", true);
        final Map<String, Object> eventsDone = Map.of("document", "test processor filter 188 of pipeline "
                                                                  + "'ACME-Events'", "streams_marked_deleted", 0L,
                "filters_deleted", 1L);
        final Map<String, Object> indexingDone = Map.of("document", "test processor filter 189 of pipeline "
                                                                    + "'ACME-Indexing'", "streams_marked_deleted", 0L,
                "filters_deleted", 1L);

        assertThat(PromotionTidyUp.eventsTidied(plan, List.of(feedDone, eventsDone, indexingDone)))
                .containsExactly("ev");
        // Not done: nothing is gone.
        assertThat(PromotionTidyUp.eventsTidied(plan, List.of())).isEmpty();
        // The test feed's streams, where the build's Events went, couldn't be marked deleted.
        assertThat(PromotionTidyUp.eventsTidied(plan, List.of(Map.of("document", "feed 'ACME-MCP-TEST'", "deleted",
                false, "failed", "marking its streams deleted: no"), eventsDone, indexingDone))).isEmpty();
        // The test feed was left, as something outside the build uses it.
        assertThat(PromotionTidyUp.eventsTidied(plan, List.of(Map.of("document", "feed 'ACME-MCP-TEST'", "deleted",
                false, "skipped", "left in the workspace: used"), eventsDone, indexingDone))).isEmpty();
    }

    @Test
    void aShardFailureKeepsTheIndexAndItsDashboardWhileTheRestIsTidied() {
        inBuild(FeedDoc.TYPE, "A-MCP-TEST", "a");
        final DocRef index = inBuild(LuceneIndexDoc.TYPE, "IX-MCP-TEST", "ti");
        world.records().update(BUILD, index, entry -> entry.put(BuildTestIndexes.TEST_INDEX_FOR, "prod-ix"));
        dashboard("vd", "IX-MCP-TEST-VERIFY", "ti");
        // An Elastic Index doc recorded as a test index: the doc only, never the index on the cluster.
        final DocRef elastic = inBuild(ElasticIndexDoc.TYPE, "ES-MCP-TEST", "es");
        world.records().update(BUILD, elastic, entry -> entry.put(BuildTestIndexes.TEST_INDEX_FOR, "prod-es"));
        Mockito.when(metaService.updateStatus(any(FindMetaCriteria.class), Mockito.<Status>isNull(),
                Mockito.eq(Status.DELETED))).thenReturn(4);
        Mockito.when(indexResource.reset("ti")).thenThrow(new RuntimeException("You do not have permission"));
        // The agent's own test index, standing in for none: its verification dashboard goes with it.
        final PromotionTidyUp.Plan plan = tidyUp.plan(BUILD, docs, kept(), tidyUp.testDocs(BUILD, docs,
                Map.of("es", "prod-es"), Set.of("ti")), List.of());

        final List<Map<String, Object>> done = tidyUp.apply(BUILD, plan);

        assertThat(done).containsExactly(
                Map.of("document", "feed 'A-MCP-TEST'", "streams_marked_deleted", 4L, "deleted", true),
                Map.of("document", "Lucene index 'IX-MCP-TEST'", "deleted", false, "failed", "deleting its shards: "
                                                                                       + "You do not have permission "
                                                                                       + "(its later steps were "
                                                                                       + "skipped; it is left in the "
                                                                                       + "workspace)"),
                Map.of("document", "Elasticsearch index 'ES-MCP-TEST'", "deleted", true),
                Map.of("document", "dashboard 'IX-MCP-TEST-VERIFY'", "deleted", false, "skipped", "left in the "
                       + "workspace: the test index it searches wasn't tidied up"));
        assertThat(world.nodes).containsKeys("ti", "vd").doesNotContainKeys("a", "es");
        Mockito.verify(indexResource, Mockito.never()).reset("es");
        // What the record kept of what was deleted goes with it; of what stays, it stays.
        assertThat(world.records().entry(BUILD, "es")).isEmpty();
        assertThat(world.records().entry(BUILD, "ti")).containsKey(BuildTestIndexes.TEST_INDEX_FOR);
    }

    @Test
    void aVerificationDashboardOnAPromotedIndexIsPromotedRatherThanTidied() {
        // The build verified into the index it promotes: the dashboard is promoted with it, re-pointed at every
        // stream, so the user has it to check what production indexes.
        inBuild(ElasticIndexDoc.TYPE, "ACME Index V1.0", "ix");
        dashboard("vd", "ACME Index V1.0-VERIFY", "ix");
        final List<PromotionLayout.Step> steps = docs.stream()
                .map(doc -> new PromotionLayout.Step(doc, PromotionLayout.MOVE, "System/Elastic Indices/ACME", null))
                .toList();

        assertThat(tidyUp.testDocs(BUILD, docs, Map.of())).doesNotContain("vd");
        final PromotionTidyUp.Plan plan = tidyUp.plan(BUILD, docs, steps, tidyUp.testDocs(BUILD, docs, Map.of()),
                List.of());

        assertThat(plan.items()).isEmpty();
    }

    @Test
    void theBuildsSurveyDocIsTidiedSoNothingKeepsTheBuildFolder() {
        // Left in the workspace, the survey kept the build folder and its record there for ever; a later build of the
        // feed surveys it afresh.
        inBuild(DocumentationDoc.TYPE, "ACME - Survey", "sv");
        // A document named like one, but not a survey doc's: not tidied.
        inBuild(DocumentationDoc.TYPE, "Notes on the survey", "other");

        final PromotionTidyUp.Plan plan = tidyUp.plan(BUILD, docs, kept(), Set.of(), List.of());

        assertThat(plan.said()).containsExactly("survey doc 'ACME - Survey': deleted (a later build of the feed "
                                                + "surveys it afresh)");
        assertThat(tidyUp.apply(BUILD, plan)).containsExactly(Map.of("document", "documentation 'ACME - Survey'",
                "deleted", true));
        assertThat(world.nodes).doesNotContainKey("sv").containsKey("other");
    }

    @Test
    void everyStreamTheBuildsOwnFiltersMadeGoesWithThoseFiltersOnAnyFeed() {
        // The build's sample filter 184 wrote Error streams to the source feed (its Events went to the test feed),
        // 185 a Reference stream, and something read that Error stream further. All of it is the build's test data,
        // told by the filter recorded on each stream (the promoted pipeline keeps its UUID, so never by the
        // pipeline). A build filter still processing what arrives is kept with what it made, and a stream with no
        // filter recorded can't be told apart: listed, not deleted.
        inBuild(FeedDoc.TYPE, "ACME-MCP-TEST", "tf");
        inBuild(PipelineDoc.TYPE, "ACME-Events", "pp");
        final ProcessorFilterWrites filterWrites = Mockito.mock(ProcessorFilterWrites.class);
        tidyUp.setFilterWrites(() -> filterWrites);
        tidyUp.setClock(() -> 2_000L);
        Mockito.when(filterWrites.filters(any())).thenReturn(List.of(
                processorFilter(184, false, null, ProcessorFilterWrites.term("Id", 1)),
                processorFilter(185, true, 1_000L, ProcessorFilterWrites.term("Feed", "ACME")),
                processorFilter(190, true, null, ProcessorFilterWrites.term("Feed", "ACME"))));
        Mockito.when(filterWrites.delete(Mockito.anyInt())).thenReturn(true);
        final Map<Long, Meta> metas = new LinkedHashMap<>();
        metas.put(34L, made(34L, "ACME", "Error", 184, null));
        metas.put(35L, made(35L, "ACME", "Reference", 185, null));
        metas.put(36L, made(36L, "ACME-MCP-TEST", "Events", 184, null));
        metas.put(50L, made(50L, "OTHER", "Events", 999, 34L));
        metas.put(60L, made(60L, "ACME", "Events", null, null));
        Mockito.when(metaService.find(any(FindMetaCriteria.class))).thenAnswer(inv -> {
            final Map<String, String> terms = terms(inv.getArgument(0, FindMetaCriteria.class).getExpression());
            final List<Meta> found;
            if (terms.containsKey("Processor Filter Id")) {
                found = metas.values().stream()
                        .filter(meta -> meta.getProcessorFilterId() != null
                                        && List.of(184, 185).contains(meta.getProcessorFilterId()))
                        .toList();
            } else if (terms.containsKey("Parent Id")) {
                found = metas.values().stream()
                        .filter(meta -> String.valueOf(meta.getParentMetaId()).equals(terms.get("Parent Id")))
                        .toList();
            } else if (terms.containsKey("Pipeline")) {
                found = List.of(metas.get(34L), metas.get(60L));
            } else {
                found = List.of();
            }
            return new ResultPage<>(found);
        });
        Mockito.when(metaService.updateStatus(any(FindMetaCriteria.class), Mockito.<Status>isNull(),
                eq(Status.DELETED))).thenReturn(3);

        final PromotionTidyUp.Plan plan = tidyUp.plan(BUILD, docs, kept(), Set.of("tf"), List.of());

        final PromotionTidyUp.Item processing = plan.items().stream()
                .filter(item -> item.kind() == PromotionTidyUp.Kind.TEST_PROCESSING)
                .findFirst()
                .orElseThrow();
        assertThat(processing.processing().filters()).containsExactly(184, 185);
        // Not the test feed's stream: its own item marks it deleted.
        assertThat(processing.processing().streams()).containsExactly(34L, 35L, 50L);
        assertThat(processing.said()).startsWith("the build's test processing of pipeline 'ACME-Events': the 3 "
                                                 + "streams its processor filters 184, 185 made");
        assertThat(plan.passedOver()).containsExactly(
                "the build's test processing of 'ACME-Events': filter 190 is enabled with no end time, so it goes on "
                + "processing what arrives: kept, with what it made (disable it in Stroom first)",
                "the build's test processing of 'ACME-Events': stream 60 made by it with no processor filter "
                + "recorded, so not told apart from production's: kept, to delete in Stroom's Data screen if they "
                + "are the build's");

        final List<Map<String, Object>> done = tidyUp.apply(BUILD, plan);

        assertThat(done).contains(Map.of("document", "test processor filters 184, 185 of pipeline 'ACME-Events'",
                "streams_marked_deleted", 3L, "filters_deleted", 2L));
        final ArgumentCaptor<FindMetaCriteria> deleted = ArgumentCaptor.forClass(FindMetaCriteria.class);
        Mockito.verify(metaService, Mockito.times(2)).updateStatus(deleted.capture(), Mockito.isNull(),
                eq(Status.DELETED));
        assertThat(deleted.getAllValues()).filteredOn(criteria -> terms(criteria.getExpression()).containsKey("Id"))
                .singleElement().satisfies(criteria -> assertThat(terms(criteria.getExpression()).get("Id")
                        .split(",")).containsExactlyInAnyOrder("34", "35", "50"));
        Mockito.verify(filterWrites).delete(184);
        Mockito.verify(filterWrites).delete(185);
        Mockito.verify(filterWrites, Mockito.never()).delete(190);
    }

    @Test
    void aDocumentStroomDoesntDeleteIsSaidAsAFailure() {
        final DocRef feed = inBuild(FeedDoc.TYPE, "A-MCP-TEST", "a");
        final PromotionTidyUp.Plan plan = tidyUp.plan(BUILD, docs, kept(), Set.of("a"), List.of());
        Mockito.doReturn(null).when(world.explorerService).delete(any());

        final List<Map<String, Object>> done = tidyUp.apply(BUILD, plan);

        assertThat(done).singleElement().satisfies(item -> assertThat(String.valueOf(item.get("failed")))
                .startsWith("deleting it: Stroom didn't delete it"));
        assertThat(world.guard().buildOf(feed)).contains(BUILD);
    }

    @Test
    void theTestDataKeptIsSaidByWhatItIsAndWhereItIsNotAsLeftInTheWorkspace() {
        // Unticked, the tidy-up deletes nothing: what is kept is said by what it is and where it is. The build's
        // sample is on its promoted feed and its test processing on its promoted pipelines, not in the build's
        // workspace (whose folder the promotion may have removed, nothing being left in it).
        final PromotionTidyUp.Plan off = new PromotionTidyUp.Plan(false, List.of(
                new PromotionTidyUp.Item(PromotionTidyUp.Kind.SAMPLE_STREAMS, new DocRef(FeedDoc.TYPE, "nf", "ACME"),
                        2, null, 0, Set.of(), new PromotionTidyUp.Samples(List.of(1L), Set.of("ev"), 0), null),
                new PromotionTidyUp.Item(PromotionTidyUp.Kind.TEST_PROCESSING, new DocRef(PipelineDoc.TYPE, "ev",
                        "ACME-Events"), 1, null, 0, Set.of(), null, new PromotionTidyUp.Processing(List.of(2),
                        List.of(11L), Set.of())),
                new PromotionTidyUp.Item(PromotionTidyUp.Kind.TEST_PROCESSING, new DocRef(PipelineDoc.TYPE, "ix",
                        "ACME-Indexing"), 0, null, 0, Set.of(), null, new PromotionTidyUp.Processing(List.of(3, 4),
                        List.of(), Set.of())),
                new PromotionTidyUp.Item(PromotionTidyUp.Kind.FEED, new DocRef(FeedDoc.TYPE, "t", "ACME-MCP-TEST"), 2,
                        3072L, 0, Set.of()),
                new PromotionTidyUp.Item(PromotionTidyUp.Kind.LUCENE_INDEX, new DocRef(LuceneIndexDoc.TYPE, "ti",
                        "IX-MCP-TEST"), 0, null, 3, Set.of()),
                new PromotionTidyUp.Item(PromotionTidyUp.Kind.SURVEY, new DocRef(DocumentationDoc.TYPE, "s",
                        "ACME - Survey"), 0, null, 0, Set.of())), List.of(), Set.of("ev"));

        assertThat(PromotionTidyUp.keptShown(off)).isEqualTo(
                "#### Test data kept\n\n"
                + "As you chose, none of the build's test data was deleted:\n"
                + "- The build's sample on feed 'ACME' (promoted): its 1 uploaded sample stream and 1 stream the "
                + "build's pipelines made from it.\n"
                + "- Test processor filter 2 of pipeline 'ACME-Events' (promoted), and the 1 stream its processing "
                + "made.\n"
                + "- Test processor filters 3, 4 of pipeline 'ACME-Indexing' (in the build's workspace).\n"
                + "- Test feed 'ACME-MCP-TEST' and its 2 streams, in the build's workspace.\n"
                + "- Test index 'IX-MCP-TEST' and its 3 shards, in the build's workspace.\n"
                + "- Survey doc 'ACME - Survey', in the build's workspace.");
        assertThat(PromotionTidyUp.keptShown(PromotionTidyUp.Plan.OFF)).isEmpty();
        // The result's own word on it says the same, not that it all stays in the workspace.
        final Map<String, Object> result = new LinkedHashMap<>();
        off.report(result, false, List.of());
        assertThat(result).containsEntry("tidy_up", "not done, as the user chose: the build's test data is kept, "
                                                    + "each where the table's 'Test data kept' says");
    }

    @Test
    void aNewFeedsUploadedSamplesAndTheBuildsOutputsFromThemGoWhileTheFeedIsPromoted() {
        // The build's new feed is promoted: its sample streams (those the build uploaded, or stepped as its sample)
        // and the Events and Error streams the build's pipelines made from them are marked deleted, or the promoted
        // filters, once enabled, process the samples into production; a stream received from the source (no
        // UploadedBy), a stream someone else uploaded through Stroom's Upload (real historical data, say), and what a
        // pipeline outside the build made, are left.
        final DocRef feed = inBuild(FeedDoc.TYPE, "ACME", "nf");
        final DocRef events = inBuild(PipelineDoc.TYPE, "ACME-Events", "ev");
        inBuild(PipelineDoc.TYPE, "ACME-Indexing", "ix");
        final StreamReader streamReader = Mockito.mock(StreamReader.class);
        tidyUp.setStreamReader(() -> streamReader);
        final Map<Long, Meta> metas = new LinkedHashMap<>();
        metas.put(1L, meta(1L, null, null));
        metas.put(2L, meta(2L, null, null));
        // Received from the source.
        metas.put(3L, meta(3L, null, null));
        // The build's Events from 1, and the indexing Error from those; another pipeline's Events from 2.
        metas.put(11L, meta(11L, 1L, "ev"));
        metas.put(12L, meta(12L, 11L, "ix"));
        metas.put(13L, meta(13L, 2L, "elsewhere"));
        // Uploaded through Stroom's Upload by someone else, and the build's Events from it.
        metas.put(4L, meta(4L, null, null));
        metas.put(14L, meta(14L, 4L, "ev"));
        // 1 uploaded by upload_sample; 2 uploaded by the user in Stroom, then stepped by the build as its sample.
        world.records().addUploadedStream(BUILD, feed, 1L);
        world.records().update(BUILD, events, entry -> entry.put("stepped_streams", List.of(2)));
        Mockito.when(streamReader.streamAttributes(Mockito.anyLong())).thenAnswer(inv -> {
            final long id = inv.getArgument(0);
            return Map.of("attributes", id == 3L
                    ? Map.of("Feed", "ACME")
                    : Map.of("Feed", "ACME", "UploadedBy", "admin"));
        });
        Mockito.when(metaService.find(any(FindMetaCriteria.class))).thenAnswer(inv -> {
            final Map<String, String> terms = terms(inv.getArgument(0, FindMetaCriteria.class).getExpression());
            final List<Meta> found = metas.values().stream()
                    .filter(meta -> terms.containsKey("Parent Id")
                            ? String.valueOf(meta.getParentMetaId()).equals(terms.get("Parent Id"))
                            : terms.containsKey("Feed"))
                    .toList();
            return new ResultPage<>(found);
        });
        final List<PromotionLayout.Step> moved = docs.stream()
                .map(doc -> new PromotionLayout.Step(doc, PromotionLayout.MOVE, "System/Feeds/Acme", null))
                .toList();

        final PromotionTidyUp.Plan plan = tidyUp.plan(BUILD, docs, moved, Set.of(), List.of());

        assertThat(plan.said()).containsExactly("new feed's sample streams 'ACME': its 2 uploaded sample streams "
                                                + "and 2 streams the build's pipelines made from them marked "
                                                + "deleted, as Stroom's Data screen deletes them (data retention "
                                                + "purges them later); the feed is promoted, and any other stream in "
                                                + "it is left: 1 other uploaded stream kept, not uploaded or "
                                                + "stepped by the build");
        assertThat(plan.items()).singleElement().extracting(PromotionTidyUp.Item::doc).isEqualTo(feed);

        // Once promoted: those four, and nothing else, marked deleted; the feed itself kept.
        Mockito.when(metaService.updateStatus(any(FindMetaCriteria.class), Mockito.<Status>isNull(),
                eq(Status.DELETED))).thenReturn(4);
        final List<Map<String, Object>> tidied = tidyUp.apply(BUILD, plan);

        final ArgumentCaptor<FindMetaCriteria> deleted = ArgumentCaptor.forClass(FindMetaCriteria.class);
        Mockito.verify(metaService).updateStatus(deleted.capture(), Mockito.isNull(), eq(Status.DELETED));
        assertThat(terms(deleted.getValue().getExpression()).get("Id").split(","))
                .containsExactlyInAnyOrder("1", "2", "11", "12");
        assertThat(tidied).singleElement().satisfies(result -> assertThat(result)
                .containsEntry("streams_marked_deleted", 4L).doesNotContainKey("deleted"));
        assertThat(world.nodes.get("nf")).isNotNull();
        // Nothing of the build's left in the feed for a promoted filter to process again.
        assertThat(PromotionTidyUp.samplesTidied(plan, tidied)).containsExactly("ACME");
        // Not done, or failed: the samples are still there.
        assertThat(PromotionTidyUp.samplesTidied(plan, List.of())).isEmpty();
        assertThat(PromotionTidyUp.samplesTidied(plan, List.of(Map.of("document", "feed 'ACME'", "deleted", false,
                "failed", "marking its sample streams deleted: no")))).isEmpty();
    }

    @Test
    void aNewFeedsStreamsSomeoneElseUploadedAreKeptAndSaid() {
        // Real historical files go in through the same Upload screen: a stream carrying UploadedBy that the build
        // neither uploaded nor stepped isn't its sample, so the tidy-up leaves it, and says so.
        inBuild(FeedDoc.TYPE, "ACME", "nf");
        inBuild(PipelineDoc.TYPE, "ACME-Events", "ev");
        final StreamReader streamReader = Mockito.mock(StreamReader.class);
        tidyUp.setStreamReader(() -> streamReader);
        Mockito.when(streamReader.streamAttributes(Mockito.anyLong())).thenReturn(Map.of("attributes",
                Map.of("Feed", "ACME", "UploadedBy", "bob")));
        Mockito.when(metaService.find(any(FindMetaCriteria.class))).thenAnswer(inv ->
                terms(inv.getArgument(0, FindMetaCriteria.class).getExpression()).containsKey("Parent Id")
                        ? new ResultPage<>(List.of())
                        : new ResultPage<>(List.of(meta(4L, null, null))));
        final List<PromotionLayout.Step> moved = docs.stream()
                .map(doc -> new PromotionLayout.Step(doc, PromotionLayout.MOVE, "System/Feeds/Acme", null))
                .toList();

        final PromotionTidyUp.Plan plan = tidyUp.plan(BUILD, docs, moved, Set.of(), List.of());

        assertThat(plan.items()).isEmpty();
        assertThat(plan.passedOver()).containsExactly("new feed's sample streams 'ACME': 1 other uploaded stream "
                                                      + "kept; none is one the build uploaded or stepped");
        Mockito.verify(metaService, Mockito.never()).updateStatus(any(FindMetaCriteria.class), any(), any());
    }

    @Test
    void theReviewSaysEachItemAndTheArgumentTurnsItOff() {
        final PromotionTidyUp.Item feed = new PromotionTidyUp.Item(PromotionTidyUp.Kind.FEED,
                new DocRef(FeedDoc.TYPE, "a", "A-MCP-TEST"), 3, null, 0, Set.of());

        assertThat(feed.said()).isEqualTo("test feed 'A-MCP-TEST': its 3 streams (size not known) marked deleted, "
                                          + "as Stroom's Data screen deletes them (data retention purges them "
                                          + "later), then the feed deleted");
        assertThat(PromotionTidyUp.wanted(null)).isTrue();
        assertThat(PromotionTidyUp.wanted(true)).isTrue();
        assertThat(PromotionTidyUp.wanted("true")).isTrue();
        assertThat(PromotionTidyUp.wanted(false)).isFalse();
        assertThat(PromotionTidyUp.wanted("false")).isFalse();
        assertThat(PromotionTidyUp.Plan.OFF.on()).isFalse();
        assertThat(PromotionTidyUp.Plan.OFF.offeredIn(Consent.Request.approval("promote_build", "Promote",
                Map.of())).options()).isEmpty();
    }

    // Each term of an expression, at any depth, as field to value.
    private static Map<String, String> terms(final ExpressionItem item) {
        final Map<String, String> out = new LinkedHashMap<>();
        if (item instanceof final ExpressionTerm term) {
            out.put(term.getField(), term.getValue());
        } else if (item instanceof final ExpressionOperator operator) {
            NullSafe.list(operator.getChildren()).forEach(child -> out.putAll(terms(child)));
        }
        return out;
    }

    // A stream of feed ACME, made from the parent given by the pipeline given (none for one received or uploaded).
    private static Meta meta(final long id, final Long parent, final String pipeline) {
        return Meta.builder().id(id).feedName("ACME").parentDataId(parent).pipelineUuid(pipeline)
                .status(Status.UNLOCKED).build();
    }

    // A stream of the feed and type given, made by the processor filter given (none for one with no filter
    // recorded) from the parent given.
    private static Meta made(final long id,
                             final String feed,
                             final String type,
                             final Integer filter,
                             final Long parent) {
        return Meta.builder().id(id).feedName(feed).typeName(type).processorFilterId(filter).parentDataId(parent)
                .pipelineUuid("pp").status(Status.UNLOCKED).build();
    }

    // A processor filter of the build's pipeline.
    private static ProcessorFilter processorFilter(final int id,
                                                   final boolean enabled,
                                                   final Long end,
                                                   final ExpressionItem... items) {
        return ProcessorFilter.builder().id(id).pipelineUuid("pp").enabled(enabled).maxMetaCreateTimeMs(end)
                .queryData(QueryData.builder().expression(ProcessorFilterWrites.allOf(List.of(items))).build())
                .build();
    }

    // The document named depends on the one given (only).
    private void dependsOn(final String uuid, final DocRef from) {
        Mockito.when(dependencies.fetchDependencies(any(), any())).thenAnswer(inv -> {
            final String asked = inv.getArgument(0, DependencyCriteria.class).getPartialName();
            return asked.endsWith(":=" + uuid)
                    ? new ResultPage<>(List.of(new Dependency(from, new DocRef("Any", uuid), true)))
                    : new ResultPage<>(List.of());
        });
    }

    // Everything listed, left in the workspace by the promotion.
    private List<PromotionLayout.Step> kept() {
        return docs.stream()
                .map(doc -> new PromotionLayout.Step(doc, PromotionLayout.KEEP, "left", null))
                .toList();
    }

    private DocRef inBuild(final String type, final String name, final String uuid) {
        docs.add(FakeBuildFacts.doc(type, uuid, name));
        return world.inBuild(BUILD, type, name, uuid);
    }

    // A dashboard in the build, its queries searching the indexes given.
    private static ProcessorFilter filter(final ExpressionItem... items) {
        return ProcessorFilter.builder().id(1).pipelineUuid("pi")
                .queryData(QueryData.builder().expression(ProcessorFilterWrites.allOf(List.of(items))).build())
                .build();
    }

    private void dashboard(final String uuid, final String name, final String... indexes) {
        inBuild(DashboardDoc.TYPE, name, uuid);
        final List<ComponentConfig> components = new ArrayList<>();
        for (final String index : indexes) {
            components.add(ComponentConfig.builder().type("query").id("query-" + index).name("Query")
                    .settings(QueryComponentSettings.builder()
                            .dataSource(new DocRef(LuceneIndexDoc.TYPE, index)).build())
                    .build());
        }
        world.docs.put(uuid, DashboardDoc.builder().uuid(uuid).name(name).version("v0")
                .dashboardConfig(DashboardConfig.builder().components(components).build())
                .build());
    }
}
