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

import stroom.ai.api.ElasticIndexPresence;
import stroom.ai.impl.tools.StroomLinks;
import stroom.ai.impl.tools.processing.ProcessorFilterAccess;
import stroom.docref.DocRef;
import stroom.feed.shared.FeedDoc;
import stroom.meta.shared.Meta;
import stroom.meta.shared.Status;
import stroom.pipeline.shared.PipelineDoc;
import stroom.processor.shared.Processor;
import stroom.processor.shared.ProcessorFilter;
import stroom.processor.shared.QueryData;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.search.elastic.shared.ElasticIndexDoc;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/// What promoted pipelines go on processing, and the filters promotion creates.
class TestPromotionProcessing {

    private static final DocRef TP = new DocRef("Pipeline", "tp", "Acme-Events");
    private static final DocRef IP = new DocRef("Pipeline", "ip", "Acme - Indexing");
    private static final DocRef SP = new DocRef("Pipeline", "sp", "Old-Events");
    private static final DocRef ACME_EVENTS = new DocRef(PipelineDoc.TYPE, "ev1", "ACME-V1.0-Events");
    private static final DocRef ACME_CEF = new DocRef(PipelineDoc.TYPE, "cef", "ACME-V1.0-CEF");
    private static final DocRef ACME_INDEXING = new DocRef(PipelineDoc.TYPE, "ix1", "ACME-V1.0-Indexing");
    private static final DocRef ACME_REFERENCE = new DocRef(PipelineDoc.TYPE, "ref1", "ACME-V1.0-Reference");
    private static final ExpressionTerm PIPELINE_TERM = ProcessorFilterWrites.pipelineTerm(ProcessingWorld.EV);

    private ProcessingWorld w;

    @BeforeEach
    void setUp() {
        w = new ProcessingWorld();
    }

    @Test
    void aNewEventsVersionsFollowOnPipelinesGainADisabledFilterReadingItsEventsTheirOwnLeftAsTheyAre() {
        // A CEF flattener (or an indexing pipeline) reading the predecessor's Events gains a new filter, disabled, of
        // the same selection and minimum create time reading the new version's; its own filter is the user's to end,
        // disable or remove, never changed here.
        final DocRef version = new DocRef(PipelineDoc.TYPE, "ev2", "Acme-V1.1-Events");
        final DocRef cef = new DocRef(PipelineDoc.TYPE, "cef", "Acme-CEF");
        w.pipeline(cef, false, null);
        final ExpressionOperator reading = ProcessorFilterWrites.allOf(List.of(
                ProcessorFilterWrites.term("Type", "Events"), PIPELINE_TERM));
        final ProcessorFilter own = w.filter("cef", 5, true, reading, null);
        final ProcessorFilter withMin = own.copy().minMetaCreateTimeMs(ProcessingWorld.FEED_MADE).build();
        // A sample's filter (by stream id) and one reading another pipeline's Events: not followed.
        w.filter("cef", 6, true, ProcessorFilterWrites.allOf(List.of(ProcessorFilterWrites.term("Id", 8),
                PIPELINE_TERM)), null);
        w.filter("other", 7, true, ProcessorFilterWrites.allOf(List.of(ProcessorFilterWrites.term("Type",
                "Events"), ProcessorFilterWrites.pipelineTerm(SP))), null);
        final ProcessorFilters filters = Mockito.mock(ProcessorFilters.class);
        Mockito.when(filters.all()).thenAnswer(inv -> w.filters.values().stream().flatMap(List::stream).toList());
        w.promotion.setProcessorFilters(() -> filters);

        final List<PromotionProcessing.FollowOn> found = w.promotion.followOns(Map.of(version, ProcessingWorld.EV),
                pipeline -> true);
        final List<PromotionProcessing.FollowOn> following = List.of(new PromotionProcessing.FollowOn(
                found.getFirst().pipeline(), withMin, found.getFirst().predecessor(), found.getFirst().version()));

        assertThat(found).extracting(followOn -> followOn.pipeline().getUuid() + ":" + followOn.reading().getId())
                .containsExactly("cef:5");
        assertThat(found.getFirst().said()).contains("'Acme-CEF': a new filter, disabled", "'Acme-V1.1-Events'",
                "filter 5 is left as it is");
        // A pipeline in a build is passed over: its build gives it its own filters.
        assertThat(w.promotion.followOns(Map.of(version, ProcessingWorld.EV), pipeline -> false)).isEmpty();

        w.nextFilterId = 30;
        // Its pipeline's kind, from what its stages do, for the steps to name it by.
        final PipelineShapes shapes = Mockito.mock(PipelineShapes.class);
        Mockito.when(shapes.shape("cef")).thenReturn(new PipelineShapes.Shape("indexing", "lucene", List.of(), null,
                List.of(), List.of(), List.of(), Map.of()));
        w.promotion.setPipelineShapes(() -> shapes);
        final List<Map<String, Object>> made = w.promotion.createFollowOnFilters(StroomLinks.CHAT, following);
        assertThat(made.getFirst()).containsEntry(PromotionLinks.PIPELINE_KIND, "indexing pipeline");
        assertThat(PromotionLinks.filterOn(made.getFirst())).startsWith("filter 30 on the [indexing pipeline "
                                                                      + "Acme-CEF](");

        assertThat(w.created).hasSize(1);
        assertThat(w.created.getFirst().isEnabled()).isFalse();
        assertThat(w.lastExpression().getChildren()).containsExactly(ProcessorFilterWrites.term("Type", "Events"),
                ProcessorFilterWrites.pipelineTerm(version));
        assertThat(made.getFirst()).containsEntry("filter_id", 30).containsEntry("copied_from", 5)
                .containsEntry("enabled", false).containsEntry("reads", "Acme-V1.1-Events")
                .containsEntry("in_place_of", "Acme-Events");
        // The followed filter's own minimum create time, no later one: no time bound of promotion's. No button: the
        // user enables it in Stroom.
        assertThat(w.created.getFirst().getMinMetaCreateTimeMs()).isEqualTo(ProcessingWorld.FEED_MADE);
        assertThat(made.getFirst()).doesNotContainKeys("reads_from", "user_actions");
        // Its own filter as it was: enabled, reading the predecessor's Events.
        assertThat(w.filters.get("cef").getFirst()).isSameAs(own);
        assertThat(own.isEnabled()).isTrue();
        assertThat(ProcessorFilterWrites.expressionOf(own)).isEqualTo(reading);
        // Promoted again: not made twice.
        assertThat(w.promotion.createFollowOnFilters(StroomLinks.CHAT, following).getFirst())
                .containsEntry("existing", true).containsEntry("filter_id", 30);
        assertThat(w.created).hasSize(1);
    }

    @Test
    void aFollowOnIndexingTheNewEventsIntoAnIndexAPromotedPipelineIndexesThemIntoIsPassedOver() {
        // The build's indexing pipeline, made afresh rather than as a new version of the production one and promoted
        // reading the new version's Events, must not leave the production indexing pipeline gaining a follow-on filter
        // reading them too: both would index into the same index, each event twice.
        final DocRef version = new DocRef(PipelineDoc.TYPE, "ev2", "Acme-V1.1-Events");
        final DocRef production = new DocRef(PipelineDoc.TYPE, "pi", "Acme - Indexing");
        final DocRef otherIndexing = new DocRef(PipelineDoc.TYPE, "oi", "Acme-Other - Indexing");
        final DocRef cef = new DocRef(PipelineDoc.TYPE, "cef", "Acme-CEF");
        final DocRef built = new DocRef(PipelineDoc.TYPE, "ip2", "Acme - Indexing V1.1");
        final DocRef index = new DocRef("Index", "idx", "ACME-INDEX");
        final DocRef testIndex = new DocRef("Index", "tidx", "ACME-INDEX-MCP-TEST");
        w.pipeline(production, false, null);
        w.pipeline(otherIndexing, false, null);
        w.pipeline(cef, false, null);
        w.pipeline(built, true, null);
        w.lucene("pi", index);
        w.lucene("oi", new DocRef("Index", "idx-other", "ACME-OTHER"));
        w.layers("cef", w.layer("cef", "xsltFilter", "XSLTFilter"));
        // The build's pipeline writes to its test index while in the build: the production index it stands in for.
        w.lucene("ip2", testIndex);
        final ExpressionOperator reading = ProcessorFilterWrites.allOf(List.of(
                ProcessorFilterWrites.term("Type", "Events"), PIPELINE_TERM));
        final List<PromotionProcessing.FollowOn> followOns = List.of(
                new PromotionProcessing.FollowOn(production, w.filter("pi", 5, true, reading, null),
                        ProcessingWorld.EV, version),
                new PromotionProcessing.FollowOn(otherIndexing, w.filter("oi", 6, true, reading, null),
                        ProcessingWorld.EV, version),
                new PromotionProcessing.FollowOn(cef, w.filter("cef", 7, true, reading, null), ProcessingWorld.EV,
                        version));
        final List<PromotionProcessing.Entry> processing = List.of(new PromotionProcessing.Entry(built, List.of(),
                "Events", List.of(ProcessorFilterWrites.pipelineTerm(version))));

        final PromotionProcessing.Followed followed = w.promotion.withoutDoubleIndexing(followOns, processing,
                Map.of("tidx", "idx"));

        assertThat(followed.followOns()).extracting(followOn -> followOn.pipeline().getUuid())
                .containsExactly("oi", "cef");
        assertThat(followed.passedOver()).singleElement().satisfies(said -> assertThat(said).contains(
                "'Acme - Indexing': no new filter", "'Acme - Indexing V1.1' already indexes the Events of "
                                                   + "'Acme-V1.1-Events' into the same index",
                "filter 5 is left as it is"));

        // Without the build's pipeline reading the new Events, every follow-on is made.
        assertThat(w.promotion.withoutDoubleIndexing(followOns, List.of(), Map.of("tidx", "idx")).followOns())
                .hasSize(3);
        // Two follow-ons into the same index from the same new Events: only the first is made.
        w.lucene("oi", index);
        assertThat(w.promotion.withoutDoubleIndexing(followOns, List.of(), Map.of()).followOns())
                .extracting(followOn -> followOn.pipeline().getUuid())
                .containsExactly("pi", "cef");
    }

    @Test
    void promotionPlansNewDataFiltersFromSampleFiltersAndSurveys() {
        for (final DocRef pipeline : List.of(TP, IP, SP)) {
            w.pipeline(pipeline, true, null);
            w.layers(pipeline.getUuid(), w.layer(pipeline.getUuid(), "xsltFilter", "XSLTFilter"));
        }
        w.idFilter("tp", 3, 6, 7);
        w.filter("ip", 4, true, ExpressionOperator.builder().op(Op.AND)
                .addOperator(ExpressionOperator.builder().op(Op.OR).addTerm(ProcessorFilterWrites.term("Id", 8))
                        .build())
                .addTerm(PIPELINE_TERM)
                .build(), null);
        w.stream(6, "ACME", "Raw Events", null, null);
        w.stream(7, "ACME-MCP-TEST", "Raw Events", null, null);
        w.stream(8, "ACME", "Events", "ev", null);
        w.feedAt("System/Feeds", "OLD-FEED", "old-feed", "Raw Events");
        w.feedAt("System/Feeds", "ACME-PROD", "acme-prod", "Raw Events");

        final List<PromotionProcessing.Entry> plan = w.promotion.promotionProcessing(List.of(TP, IP, SP),
                List.of("OLD-FEED"), List.of());

        assertThat(plan).extracting(entry -> entry.pipeline().getName() + "|" + entry.feeds() + "|"
                                             + entry.streamType() + "|" + !entry.extraTerms().isEmpty())
                .containsExactly(
                        // The test feed is left out; the build's source feed is read beside the one sampled.
                        "Acme-Events|[ACME, OLD-FEED]|Raw Events|false",
                        // Its Pipeline condition, no feed.
                        "Acme - Indexing|[]|Events|true",
                        // Stepping-only build: the surveyed feed.
                        "Old-Events|[OLD-FEED]|Raw Events|false");
        // A build on an existing feed: its test feed, whatever it is called, gives way to the feed it works from
        // (otherwise the promoted filter selects the test feed).
        assertThat(w.promotion.promotionProcessing(List.of(TP), List.of("ACME-PROD"), List.of("ACME")))
                .extracting(entry -> entry.feeds() + "|" + entry.streamType())
                .containsExactly("[ACME-PROD]|Raw Events");

        w.nextFilterId = 21;
        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT,
                plan.subList(1, 2));

        // No minimum create time: enabled, it reads every stream of its selection, existing ones too.
        assertThat(w.created.getLast().isEnabled()).isFalse();
        assertThat(w.created.getLast().getMinMetaCreateTimeMs()).isNull();
        assertThat(w.created.getLast().getMaxProcessingTasks()).isEqualTo(2);
        final List<ExpressionItem> children = w.lastExpression().getChildren();
        assertThat(children).extracting(item -> ((ExpressionTerm) item).getField())
                .containsExactly("Type", "Pipeline");
        assertThat(children.get(1)).isEqualTo(PIPELINE_TERM);
        // What it processed in the build too (no NOT over those streams); the index starts fresh.
        assertThat(made.getFirst()).doesNotContainKey("except_processed_in_build");
        assertThat(String.valueOf(made.getFirst().get("pipeline_link"))).endsWith("docUuid=ip");
    }

    @Test
    void aBuildOfTwoSourceFeedsSampledFromOneGetsOneFilterSelectingBothByReferenceUnderAnOr() {
        // A filter covers the build's source feeds, not only those sampled; one filter per pipeline, each feed a `Feed
        // is <feed>` term under an OR (tracked dependencies), never text or dictionary terms; the Type term as before.
        w.feedAt("System/Feeds/Acme", "ACME-A", "feed-a", "Raw Events");
        w.feedAt("System/Feeds/Acme", "ACME-B", "feed-b", "Raw Events");
        w.pipeline(TP, true, null);
        w.translation("tp");
        w.idFilter("tp", 3, 6);
        w.stream(6, "ACME-A", "Raw Events", null, null);

        final List<PromotionProcessing.Entry> plan = w.promotion.promotionProcessing(List.of(TP),
                List.of("acme-a", "ACME-B"), List.of());

        // ACME-A once, as the sample spells it.
        assertThat(plan).singleElement().satisfies(entry -> {
            assertThat(entry.feeds()).containsExactly("ACME-A", "ACME-B");
            assertThat(entry.streamType()).isEqualTo("Raw Events");
        });

        w.nextFilterId = 40;
        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT, plan);

        assertThat(w.created).hasSize(1);
        final List<ExpressionItem> children = w.lastExpression().getChildren();
        assertThat(children).hasSize(2);
        assertThat(children.getFirst()).isEqualTo(ExpressionOperator.builder().op(Op.OR)
                .addTerm(ExpressionTerm.builder().field("Feed").condition(Condition.IS_DOC_REF)
                        .docRef(new DocRef("Feed", "feed-a", "ACME-A")).build())
                .addTerm(ExpressionTerm.builder().field("Feed").condition(Condition.IS_DOC_REF)
                        .docRef(new DocRef("Feed", "feed-b", "ACME-B")).build())
                .build());
        assertThat(children.get(1)).isEqualTo(ProcessorFilterWrites.term("Type", "Raw Events"));
        assertThat(made.getFirst()).containsEntry("feeds", List.of("ACME-A", "ACME-B"))
                .doesNotContainKey("feed");
        assertThat(made.getFirst()).doesNotContainKey("user_actions");
        // Both feeds' streams are selected, no other feed's.
        final ExpressionOperator expression = w.lastExpression();
        assertThat(StreamProcessing.selects(expression, Meta.builder().feedName("ACME-B").typeName("Raw Events")
                .build())).isTrue();
        assertThat(StreamProcessing.selects(expression, Meta.builder().feedName("ACME-C").typeName("Raw Events")
                .build())).isFalse();
    }

    @Test
    void aSourceFeedWithNoFeedOfThatNameIsLeftOutAndSaid() {
        w.feedAt("System/Feeds/Acme", "ACME-A", "feed-a", "Raw Events");
        w.pipeline(TP, true, null);
        w.translation("tp");

        final List<PromotionProcessing.Entry> plan = w.promotion.promotionProcessing(List.of(TP),
                List.of("ACME-A", "ACME-GONE"), List.of());

        assertThat(plan).extracting(PromotionProcessing.Entry::feeds).containsExactly(List.of("ACME-A"));
        assertThat(w.promotion.leftOut(List.of("ACME-A", "ACME-GONE", " "))).containsExactly("ACME-GONE");
        // None left out, none said.
        assertThat(w.promotion.leftOut(List.of("ACME-A"))).isEmpty();
    }

    @Test
    void aSourceFeedOfAnotherStreamTypeIsNotAddedToAPipelineSampledFromOne() {
        // A reference pipeline sampled from its Raw Reference feed doesn't gain the build's Raw Events feed.
        w.feedAt("System/Feeds/Acme", "ACME-A", "feed-a", "Raw Events");
        w.feedAt("System/Feeds/Acme", "ACME-REF", "feed-ref", "Raw Reference");
        w.pipeline(TP, true, null);
        w.reference("tp");
        w.idFilter("tp", 3, 6);
        w.stream(6, "ACME-REF", "Raw Reference", null, null);

        final List<PromotionProcessing.Entry> plan = w.promotion.promotionProcessing(List.of(TP),
                List.of("ACME-A", "ACME-REF"), List.of());

        assertThat(plan).extracting(entry -> entry.feeds() + "|" + entry.streamType())
                .containsExactly("[ACME-REF]|Raw Reference");
    }

    @Test
    void aFeedTheBuildsOwnEnabledFilterSelectsStaysInTheNewFilterAndTheBuildsFilterIsNamed() {
        // A build's own filter never counts as already selecting what arrives. Otherwise ACME-A is left out of the new
        // filter, so once the build's filter is ended or disabled nothing selects it.
        w.feedAt("System/Feeds/Acme", "ACME-A", "feed-a", "Raw Events");
        w.feedAt("System/Feeds/Acme", "ACME-B", "feed-b", "Raw Events");
        w.pipeline(TP, true, null);
        w.translation("tp");
        w.filter("tp", 5, true, ExpressionOperator.builder().op(Op.AND)
                .addTerm(ProcessorFilterWrites.term("Feed", "ACME-A"))
                .addTerm(ProcessorFilterWrites.term("Type", "Raw Events"))
                .build(), null);
        w.nextFilterId = 41;

        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(
                new PromotionProcessing.Entry(TP, List.of("ACME-A", "ACME-B"), "Raw Events", List.of())));

        assertThat(made.getFirst()).containsEntry("filter_id", 41)
                .containsEntry("feeds", List.of("ACME-A", "ACME-B"))
                .doesNotContainKey("existing")
                .doesNotContainKey("already_selected");
        assertThat(made.getFirst().get(PromotionProcessing.BUILD_FILTERS)).asList().containsExactly(
                "filter 5: enabled with no end time, it goes on processing what arrives until disabled");
        assertThat(String.valueOf(made.getFirst().get(PromotionProcessing.BUILD_FILTERS_RUNNING)))
                .startsWith("Disable the build's filter 5 on [")
                .contains("before enabling filter 41");
        // The build's filter is left as it is.
        assertThat(w.filters.get("tp").getFirst().isEnabled()).isTrue();
        // Only ACME-A: a new filter all the same.
        final List<Map<String, Object>> again = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(
                new PromotionProcessing.Entry(TP, List.of("ACME-A"), "Raw Events", List.of())));
        assertThat(again.getFirst()).containsEntry("filter_id", 42).doesNotContainKey("existing");
        assertThat(w.created).hasSize(2);
    }

    @Test
    void aBuildsBoundedFeedFilterIsNamedAsEndedAndItsSampleFiltersAsReadingTheirStreams() {
        // As create_processor_filter makes them: a feed filter of a window that ended when it was made, beside the
        // sample's filter by stream id. Neither takes what arrives; both are left and named.
        w.feedAt("System/Feeds", "ACME", "acme", "Raw Events");
        w.pipeline(TP, true, null);
        w.translation("tp");
        w.idFilter("tp", 4, 6);
        w.filters.get("tp").add(ProcessorFilter.builder().id(5).pipelineUuid("tp").enabled(true)
                .queryData(QueryData.builder().expression(ExpressionOperator.builder().op(Op.AND)
                        .addTerm(ProcessorFilterWrites.term("Feed", "ACME"))
                        .addTerm(ProcessorFilterWrites.term("Type", "Raw Events"))
                        .build()).build())
                .minMetaCreateTimeMs(ProcessingWorld.FEED_MADE)
                .maxMetaCreateTimeMs(ProcessingWorld.FEED_MADE + 1_000)
                .build());
        w.nextFilterId = 30;

        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(
                new PromotionProcessing.Entry(TP, List.of("ACME"), "Raw Events", List.of())));

        assertThat(made.getFirst()).containsEntry("filter_id", 30)
                .doesNotContainKey(PromotionProcessing.BUILD_FILTERS_RUNNING);
        assertThat(made.getFirst().get(PromotionProcessing.BUILD_FILTERS)).asList().containsExactly(
                "filter 4: by stream id, the build's samples and reprocessing, so only those streams; disabled at "
                + "promotion",
                "filter 5: streams created up to 2026-10-09T21:06:41.000Z, so it takes nothing arriving later; "
                + "disabled at promotion");
        // Disabled (otherwise a sample's filter left enabled on a promoted pipeline is refused by
        // set_processor_filter_enabled as no build's): neither takes anything more.
        Mockito.verify(w.filterService).setEnabled(4, false);
        Mockito.verify(w.filterService).setEnabled(5, false);
    }

    @Test
    void anIndexingCopysSampleFilterIsDisabledAtPromotionAndOneAlreadyDisabledIsLeft() {
        // The indexing pipeline's filter of the build's sample Events, still enabled once promotion pointed the
        // pipeline at the production index.
        w.pipeline(IP, true, null);
        w.layers("ip", w.layer("ip", "xsltFilter", "XSLTFilter"));
        w.filter("ip", 10, true, ExpressionOperator.builder().op(Op.AND)
                .addOperator(ExpressionOperator.builder().op(Op.OR).addTerm(ProcessorFilterWrites.term("Id", 9))
                        .build())
                .addTerm(PIPELINE_TERM)
                .build(), null);
        w.filter("ip", 11, false, ExpressionOperator.builder().op(Op.AND)
                .addOperator(ExpressionOperator.builder().op(Op.OR).addTerm(ProcessorFilterWrites.term("Id", 12))
                        .build())
                .addTerm(PIPELINE_TERM)
                .build(), null);
        w.nextFilterId = 30;

        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(
                new PromotionProcessing.Entry(IP, List.of(), "Events", List.of(PIPELINE_TERM))));

        assertThat(made.getFirst().get(PromotionProcessing.BUILD_FILTERS)).asList().singleElement().asString()
                .isEqualTo("filters 10, 11: by stream id, the build's samples and reprocessing, so only those "
                           + "streams; disabled at promotion");
        Mockito.verify(w.filterService).setEnabled(10, false);
        Mockito.verify(w.filterService, Mockito.never()).setEnabled(11, false);
    }

    @Test
    void everyPromotedFilterReadsEveryStreamOfItsSelectionAndHasNoEnableButton() {
        // No time bound: once the user enables it in Stroom, the filter reads the feed's existing streams too.
        // Enabling it is the user's: no button.
        w.pipeline(TP, true, null);
        w.layers(TP.getUuid(), w.layer(TP.getUuid(), "xsltFilter", "XSLTFilter"));
        w.feedAt("System/Feeds/Azure", "Azure-Audit-V1.0-EVENTS", "azure", "Raw Events");
        final PromotionProcessing.Entry entry = new PromotionProcessing.Entry(TP,
                List.of("Azure-Audit-V1.0-EVENTS"), "Raw Events", List.of());

        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(entry));

        assertThat(w.created.getLast().getMinMetaCreateTimeMs()).isNull();
        assertThat(w.created.getLast().getMaxMetaCreateTimeMs()).isNull();
        assertThat(w.created.getLast().isEnabled()).isFalse();
        assertThat(made.getFirst()).doesNotContainKeys("reads_from", "reads_from_time_zone", "user_actions");
        assertThat(String.valueOf(made.getFirst())).doesNotContain("enable_processor_filter");
    }

    @Test
    void aDormantFeedsHistoryIsReadToo() {
        // A dormant feed no filter selected, added with a live one: read whole, as any feed.
        w.pipeline(TP, true, null);
        w.layers(TP.getUuid(), w.layer(TP.getUuid(), "xsltFilter", "XSLTFilter"));
        w.feedAt("System/Feeds/Vpn", "VPN", "vpn", "Raw Events");
        w.feedAt("System/Feeds/Vpn", "VPN-OLD", "vpn-old", "Raw Events");
        final PromotionProcessing.Entry entry = new PromotionProcessing.Entry(TP, List.of("VPN", "VPN-OLD"),
                "Raw Events", List.of());

        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(entry));

        assertThat(w.created.getLast().getMinMetaCreateTimeMs()).isNull();
        final ExpressionOperator feeds = (ExpressionOperator) w.lastExpression().getChildren().getFirst();
        assertThat(feeds.op()).isEqualTo(ExpressionOperator.Op.OR);
        assertThat(feeds.getChildren()).extracting(item -> ((ExpressionTerm) item).getDocRef().getName())
                .containsExactly("VPN", "VPN-OLD");
        assertThat(made.getFirst()).doesNotContainKeys("reads_whole", "reads_from_feeds");
    }

    @Test
    void anIndexReadingAWorkingCopysEventsReadsItsOriginalsOncePromoted() {
        // An aggregated feed's group pipeline changed through a working copy: the copy is deleted at promotion and
        // the original goes on writing the group's Events, which its index alone reads.
        w.pipeline(IP, true, null);
        w.layers("ip", w.layer("ip", "xsltFilter", "XSLTFilter"));
        final DocRef copy = new DocRef("Pipeline", "wc", "Acme-Events");
        w.filter("ip", 4, true, ExpressionOperator.builder().op(Op.AND)
                .addOperator(ExpressionOperator.builder().op(Op.OR).addTerm(ProcessorFilterWrites.term("Id", 8))
                        .build())
                .addTerm(ProcessorFilterWrites.pipelineTerm(copy))
                .build(), null);
        w.stream(8, "ACME-MCP-TEST", "Events", "wc", null);

        final List<PromotionProcessing.Entry> plan = w.promotion.promotionProcessing(List.of(IP), List.of("ACME"),
                List.of("ACME-MCP-TEST"), Map.of("wc", "tp"));

        assertThat(plan).singleElement().satisfies(entry -> {
            assertThat(entry.feeds()).isEmpty();
            assertThat(entry.streamType()).isEqualTo("Events");
            assertThat(ProcessorFilterWrites.pipelineUuids(entry.extraTerms())).containsExactly("tp");
        });
        // Without a working copy, the term is kept as it was.
        assertThat(PromotionProcessing.toOriginals(List.of(PIPELINE_TERM), Map.of("wc", "tp")))
                .containsExactly(PIPELINE_TERM);
    }

    @Test
    void aPromotedIndexingPipelinesIndexStartsFreshBeforeItsFilterIsEnabled() {
        // No NOT over the streams the build indexed; the index is dropped first instead.
        w.pipeline(IP, true, ProcessingWorld.withAgreed(ProcessingWorld.agreed(
                "PUT _index_template/ecs-acme-v2\n{\"data_stream\": {}}")));
        w.elastic("ip");
        w.nextFilterId = 23;

        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(
                new PromotionProcessing.Entry(IP, List.of(), "Events", List.of(PIPELINE_TERM))));

        assertThat(String.valueOf(made.getFirst().get("before_enabling")))
                .contains("the cluster admin drops the index so it starts fresh")
                .contains("`DELETE _data_stream/ecs-acme-v2`");
        // As a button: the drop, for the cluster admin to copy; no enable button (enabling is the user's, in Stroom).
        final List<Map<String, Object>> actions = TestCreateProcessorFilterTool.actions(made.getFirst());
        assertThat(actions).hasSize(1);
        final Map<String, Object> drop = new LinkedHashMap<>();
        drop.put("id", "drop-ecs-acme-v2");
        drop.put("action", "elasticsearch_request");
        drop.put("by", "cluster admin");
        drop.put("request", "DELETE _data_stream/ecs-acme-v2");
        drop.put("summary", "Drop 'ecs-acme-v2' so it starts fresh");
        // Naming its pipeline, for a client that checks requests against the pipelines a result names.
        assertThat(actions.getFirst()).containsAllEntriesOf(drop);
        assertThat(((Map<?, ?>) actions.getFirst().get("doc")).get("type")).isEqualTo("Pipeline");
        assertThat(made.getFirst()).containsEntry("filter_id", 23);
        assertThat(w.created.getLast().isEnabled()).isFalse();
        assertThat(w.created.getLast().getMinMetaCreateTimeMs()).isNull();
    }

    @Test
    void aProductionLuceneIndexIsNeverPutUpForEmptyingOnlyAnIndexTheBuildMadeIs() {
        // The handover (e.g. a source type joining its promoted group as V1.1) must not ask the user to delete the
        // shards of the group's production index, its V1.0 history with them, before enabling the new version's
        // indexing filter.
        final DocRef version = new DocRef(PipelineDoc.TYPE, "ev2", "Acme-V1.1-Events");
        w.pipeline(IP, true, null);
        w.lucene("ip", new DocRef("Index", "idx", "ACME-INDEX"));
        final PromotionProcessing.Entry entry = new PromotionProcessing.Entry(IP, List.of(), "Events",
                List.of(ProcessorFilterWrites.pipelineTerm(version)));

        final List<Map<String, Object>> production = w.promotion.createPromotionFilters(StroomLinks.CHAT,
                List.of(entry), Set.of("ip"));

        assertThat(String.valueOf(production.getFirst().get("before_enabling")))
                .contains("'ACME-INDEX' is not emptied: it is a production index",
                        "indexes the Events of 'Acme-V1.1-Events' into it beside what it holds",
                        "none of those Events are in it yet")
                .doesNotContain("delete the shards", "indexed again", "you decide whether that is meant");
        assertThat(production.getFirst()).doesNotContainKey("user_actions");

        // The build's own index, promoted with it, holding the build's sample: emptied first, as before.
        final List<Map<String, Object>> own = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(entry),
                Set.of("ip", "idx"));

        assertThat(String.valueOf(own.getFirst().get("before_enabling"))).contains("first delete the shards of "
                                                                                   + "index 'ACME-INDEX'");
        assertThat(TestCreateProcessorFilterTool.actions(own.getFirst())).extracting(action -> action.get("action"))
                .containsExactly("open_document");
    }

    @Test
    void aNewVersionsIndexDocIsEmptyWhenPromotedSoNothingComesBeforeEnablingItsFilter() {
        // The build indexed only into a test index standing in for the new version's own Index doc: the handover
        // must not ask the user to delete its shards (it has none) nor call it a production index.
        final DocRef version = new DocRef(PipelineDoc.TYPE, "ev2", "Acme-V1.1-Events");
        w.pipeline(IP, true, null);
        w.lucene("ip", new DocRef("Index", "idx2", "ACME-INDEX V1.1"));
        final PromotionProcessing.Entry entry = new PromotionProcessing.Entry(IP, List.of(), "Events",
                List.of(ProcessorFilterWrites.pipelineTerm(version)));

        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(entry),
                Set.of("ip", "idx2"), Set.of(), Set.of(), Set.of("idx2"));

        assertThat(made.getFirst()).doesNotContainKeys("before_enabling", "user_actions",
                PromotionProcessing.BEFORE);
    }

    @Test
    void aNewVersionsOwnIndexIsDroppedOnlyWhileNothingElseClaimsIt() {
        // Its own index (the free name the build made, holding only the sample), named by the promoted pipeline and
        // the Elastic Index doc the build made for it: dropped first, as before.
        promotedElastic();
        w.world.add(ElasticIndexDoc.TYPE, "Acme-V2", w.world.folder("System/Feeds/Acme").uuid, "es-v2");
        w.world.docs.put("es-v2", ElasticIndexDoc.builder().uuid("es-v2").name("Acme-V2").version("v0")
                .indexName("ecs-acme-v2").build());
        final PromotionProcessing.Entry entry = new PromotionProcessing.Entry(IP, List.of(), "Events",
                List.of(PIPELINE_TERM));

        final List<Map<String, Object>> own = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(entry),
                Set.of("ip", "es-v2"));

        assertThat(String.valueOf(own.getFirst().get("before_enabling"))).contains("DELETE _data_stream/ecs-acme-v2");

        // Another pipeline outside the build writes to it too: production's, and not dropped.
        w.productionPipeline(new DocRef("Pipeline", "other", "Other-Indexing"), PipelineLayers.layer("other")
                .property("elasticIndexingFilter", "indexName", "ecs-acme-v2"));

        final List<Map<String, Object>> claimed = w.promotion.createPromotionFilters(StroomLinks.CHAT,
                List.of(entry), Set.of("ip", "es-v2"));

        assertThat(String.valueOf(claimed.getFirst().get("before_enabling")))
                .contains("'ecs-acme-v2' is not dropped: it is a production index")
                .contains("pipeline 'Other-Indexing' writes to 'ecs-acme-v2'")
                .doesNotContain("DELETE");
        assertThat(claimed.getFirst()).doesNotContainKey("user_actions");
    }

    // IP, a promoted Elasticsearch indexing pipeline writing to ecs-acme-v2, with an agreed data stream template.
    private void promotedElastic() {
        w.listsEveryPipelineAndIndexDoc();
        w.pipeline(IP, false, ProcessingWorld.withAgreed(ProcessingWorld.agreed(
                "PUT _index_template/ecs-acme-v2\n{\"data_stream\": {}}")));
        w.elastic("ip");
    }

    @Test
    void aFeedIsNamedByReferenceSoARenamedFeedIsStillSelected() {
        // Feed IS_DOC_REF, not EQUALS a name, so Stroom keeps the filter as a dependency of the feed.
        w.feedAt("System/Feeds", "ACME", "feed-uuid", "Raw Events");
        w.pipeline(TP, true, null);
        w.translation("tp");

        w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(
                new PromotionProcessing.Entry(TP, List.of("ACME"), "Raw Events", List.of())));

        final ExpressionTerm feed = (ExpressionTerm) w.lastExpression().getChildren().getFirst();
        assertThat(feed).isEqualTo(ExpressionTerm.builder().field("Feed").condition(Condition.IS_DOC_REF)
                .docRef(new DocRef("Feed", "feed-uuid", "ACME")).build());
        // Read back: shown by name, and matched against a stream's feed.
        final ExpressionOperator expression = ExpressionOperator.builder().op(Op.AND).addTerm(feed).build();
        assertThat(PipelineFeeds.terms(expression)).containsExactly("Feed IS_DOC_REF ACME");
        assertThat(StreamProcessing.selects(expression, Meta.builder().feedName("acme").build())).isTrue();
        assertThat(StreamProcessing.selects(expression, Meta.builder().feedName("OTHER").build())).isFalse();
    }

    @Test
    void streamsProcessedIntoATestFeedAreProcessedAgainOncePromoted() {
        // Their Events stayed in the build's test feed, in the workspace: production needs its own.
        w.pipeline(TP, true, null);
        w.translation("tp");
        w.idFilter("tp", 9, 8);
        w.stream(8, "ACME", "Raw Events", null, null);
        w.output(8, 80, "Events", "tp", 9);

        final List<PromotionProcessing.Entry> plan = w.promotion.promotionProcessing(List.of(TP), List.of("ACME"),
                List.of("ACME-MCP-TEST"));

        assertThat(plan).extracting(PromotionProcessing.Entry::feeds).containsExactly(List.of("ACME"));
    }

    @Test
    void promotionMakesItsFilterBesideTheBuildsOwnEnabledOnes() {
        // A promoted pipeline's filter is made beside the build's own, even an enabled one already selecting the feed's
        // new streams: the build's own never counts as covering the feed; each is made, and the build's own named.
        w.feedAt("System/Feeds", "ACME", "acme", "Raw Events");
        w.pipeline(TP, true, null);
        w.translation("tp");
        w.pipeline(IP, true, null);
        w.layers("ip", w.layer("ip", "xsltFilter", "XSLTFilter"));
        w.filter("tp", 5, true, ExpressionOperator.builder().op(Op.AND)
                .addTerm(ProcessorFilterWrites.term("Feed", "ACME"))
                .addTerm(ProcessorFilterWrites.term("Type", "Raw Events"))
                .build(), null);
        w.filter("ip", 6, true, ExpressionOperator.builder().op(Op.AND)
                .addOperator(ExpressionOperator.builder().op(Op.OR).addTerm(ProcessorFilterWrites.term("Id", 8))
                        .build())
                .addTerm(PIPELINE_TERM)
                .build(), null);
        w.nextFilterId = 30;

        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(
                new PromotionProcessing.Entry(TP, List.of("ACME"), "Raw Events", List.of()),
                new PromotionProcessing.Entry(IP, List.of(), "Events", List.of(PIPELINE_TERM))));

        assertThat(made.getFirst()).containsEntry("filter_id", 30).doesNotContainKey("existing");
        assertThat(made.getFirst().get(PromotionProcessing.BUILD_FILTERS)).asList().singleElement().asString()
                .startsWith("filter 5: enabled with no end time");
        assertThat(made.get(1).get("filter_id")).isEqualTo(31);
        assertThat(made.get(1)).doesNotContainKey("existing");
        assertThat(made.get(1).get(PromotionProcessing.BUILD_FILTERS)).asList().singleElement().asString()
                .startsWith("filter 6: by stream id");
        assertThat(w.created).hasSize(2);
    }

    @Test
    void anIndexReadingAPipelinePromotedWithItSaysItsEventsFilterGoesFirstButHasOnlyItsDropAsAButton() {
        // Promotion moves the Events pipeline, so a filter on its UUID selects the Events it made in the build as well
        // as those made again: the indexing filter's before_enabling says to enable it only once the Events
        // pipeline's new filter has processed what the build processed again. No filter is bounded in time, and
        // there is no enable button: only the drop.
        w.feedAt("System/Feeds", "ACME", "acme", "Raw Events");
        w.pipeline(ProcessingWorld.EV, true, null);
        w.translation("ev");
        w.pipeline(IP, true, ProcessingWorld.withAgreed(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}")));
        w.elastic("ip");
        w.nextFilterId = 31;

        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(
                new PromotionProcessing.Entry(ProcessingWorld.EV, List.of("ACME"), "Raw Events", List.of()),
                new PromotionProcessing.Entry(IP, List.of(), "Events", List.of(PIPELINE_TERM))));

        assertThat(w.created).extracting(request -> request.getMinMetaCreateTimeMs()).containsExactly(null, null);
        assertThat(made.get(1)).doesNotContainKey("reads_from");
        assertThat(String.valueOf(made.get(1).get("before_enabling")))
                .contains("the cluster admin drops the index so it starts fresh: `DELETE ecs-acme-v2`",
                        "Enable it after filter 31 on the [pipeline " + ProcessingWorld.EV.getName() + "](")
                .contains("has reprocessed the build's streams");
        // What the chat's list is built from: the filter to wait for, and what the index needs first.
        assertThat(made.get(1)).containsEntry(PromotionProcessing.WAITS_FOR, 31)
                .containsEntry(PromotionProcessing.BEFORE, PromotionProcessing.DROP)
                .containsEntry(PromotionProcessing.INDEX, "ecs-acme-v2");
        assertThat(made.getFirst()).doesNotContainKeys("before_enabling", "user_actions");
        assertThat(TestCreateProcessorFilterTool.actions(made.get(1)))
                .extracting(action -> action.get("id"))
                .containsExactly("drop-ecs-acme-v2");
        assertThat(TestCreateProcessorFilterTool.actions(made.get(1)).getFirst()).doesNotContainKey("after");
    }

    @Test
    void anIndexReadingAnEventsPipelineWhoseNewFeedsSamplesWereTidiedUpIsNotToldToWaitForThemToBeProcessedAgain() {
        // The events pipeline works from a new feed whose uploaded samples, and the Events made from them, the tidy-up
        // marked deleted: nothing of the build's is left to process again, so the indexing filter's before_enabling
        // says only the drop.
        w.feedAt("System/Feeds", "ACME", "acme", "Raw Events");
        w.pipeline(ProcessingWorld.EV, true, null);
        w.translation("ev");
        w.pipeline(IP, true, ProcessingWorld.withAgreed(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}")));
        w.elastic("ip");
        w.nextFilterId = 31;

        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(
                new PromotionProcessing.Entry(ProcessingWorld.EV, List.of("ACME"), "Raw Events", List.of()),
                new PromotionProcessing.Entry(IP, List.of(), "Events", List.of(PIPELINE_TERM))),
                Set.of(), Set.of("ACME"));

        assertThat(String.valueOf(made.get(1).get("before_enabling")))
                .contains("DELETE ecs-acme-v2")
                .doesNotContain("filter 31", "reprocessed");
    }

    @Test
    void anIndexReadingAnEventsPipelineWhoseBuildStreamsWereAllTidiedIsNotToldToWaitForIt() {
        // The build worked from an existing feed: its Events went to the build's test feed, which the tidy-up deleted
        // with the rest of what the build's filters made. The new translation filter makes the Events afresh, and the
        // index has none of the build's left to read twice.
        w.feedAt("System/Feeds", "ACME", "acme", "Raw Events");
        w.pipeline(ProcessingWorld.EV, true, null);
        w.translation("ev");
        w.pipeline(IP, true, ProcessingWorld.withAgreed(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}")));
        w.elastic("ip");
        w.nextFilterId = 31;

        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(
                new PromotionProcessing.Entry(ProcessingWorld.EV, List.of("ACME"), "Raw Events", List.of()),
                new PromotionProcessing.Entry(IP, List.of(), "Events", List.of(PIPELINE_TERM))),
                Set.of(), Set.of(), Set.of(ProcessingWorld.EV.getUuid()));

        assertThat(String.valueOf(made.get(1).get("before_enabling")))
                .contains("drops the index so it starts fresh, without the build's documents")
                .doesNotContain("filter 31", "reprocessed");
    }

    @Test
    void anIndexReadingAnEventsPipelineWhoseBuildStreamsWereKeptIsStillToldToWaitForIt() {
        w.feedAt("System/Feeds", "ACME", "acme", "Raw Events");
        w.pipeline(ProcessingWorld.EV, true, null);
        w.translation("ev");
        w.pipeline(IP, true, ProcessingWorld.withAgreed(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}")));
        w.elastic("ip");
        w.nextFilterId = 31;

        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(
                new PromotionProcessing.Entry(ProcessingWorld.EV, List.of("ACME"), "Raw Events", List.of()),
                new PromotionProcessing.Entry(IP, List.of(), "Events", List.of(PIPELINE_TERM))),
                Set.of(), Set.of(), Set.of());

        assertThat(String.valueOf(made.get(1).get("before_enabling")))
                .contains("Enable it after filter 31 on the [pipeline " + ProcessingWorld.EV.getName() + "](")
                .doesNotContain("without the build's documents");
    }

    @Test
    void anIndexReadingAnEventsPipelineWithAFeedWhoseStreamsWereKeptIsStillToldToWaitForItsFilter() {
        // Of the events pipeline's two feeds, only the new one's samples were tidied up: the other's streams the
        // build processed are still there, and the new filter processes them again.
        w.feedAt("System/Feeds", "ACME", "acme", "Raw Events");
        w.feedAt("System/Feeds", "OTHER", "other", "Raw Events");
        w.pipeline(ProcessingWorld.EV, true, null);
        w.translation("ev");
        w.pipeline(IP, true, ProcessingWorld.withAgreed(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}")));
        w.elastic("ip");
        w.nextFilterId = 31;

        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(
                new PromotionProcessing.Entry(ProcessingWorld.EV, List.of("ACME", "OTHER"), "Raw Events", List.of()),
                new PromotionProcessing.Entry(IP, List.of(), "Events", List.of(PIPELINE_TERM))),
                Set.of(), Set.of("ACME"));

        assertThat(String.valueOf(made.get(1).get("before_enabling")))
                .contains("Enable it after filter 31 on the [pipeline " + ProcessingWorld.EV.getName() + "](");
    }

    @Test
    void aLuceneIndexWhoseBuildEventsWereTidiedUpIsEmptiedOfTheBuildsDocuments() {
        // The events pipeline works from a new feed whose uploaded samples, and the Events made from them, the tidy-up
        // marked deleted: the index's documents of the build have no Events left, so emptying it removes them rather
        // than starting it with them.
        w.feedAt("System/Feeds", "ACME", "acme", "Raw Events");
        w.pipeline(ProcessingWorld.EV, true, null);
        w.translation("ev");
        w.pipeline(IP, true, null);
        w.lucene("ip", new DocRef("Index", "idx", "ACME-INDEX"));
        w.nextFilterId = 31;

        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(
                new PromotionProcessing.Entry(ProcessingWorld.EV, List.of("ACME"), "Raw Events", List.of()),
                new PromotionProcessing.Entry(IP, List.of(), "Events", List.of(PIPELINE_TERM))),
                Set.of("ip", "idx"), Set.of("ACME"));

        assertThat(String.valueOf(made.get(1).get("before_enabling")))
                .contains("first delete the shards of index 'ACME-INDEX' (its Shards tab) so it starts fresh, "
                          + "without the build's documents");
    }

    @Test
    void anElasticIndexWhoseBuildEventsWereTidiedUpIsEmptiedOfTheBuildsDocuments() {
        w.feedAt("System/Feeds", "ACME", "acme", "Raw Events");
        w.pipeline(ProcessingWorld.EV, true, null);
        w.translation("ev");
        w.pipeline(IP, true, ProcessingWorld.withAgreed(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}")));
        w.elastic("ip");
        w.nextFilterId = 31;

        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(
                new PromotionProcessing.Entry(ProcessingWorld.EV, List.of("ACME"), "Raw Events", List.of()),
                new PromotionProcessing.Entry(IP, List.of(), "Events", List.of(PIPELINE_TERM))),
                Set.of(), Set.of("ACME"));

        assertThat(String.valueOf(made.get(1).get("before_enabling")))
                .contains("drops the index so it starts fresh, without the build's documents");
    }

    @Test
    void anIndexWhoseEventsPipelineKeepsAFeedsStreamsStillStartsWithTheBuildsEvents() {
        // Only one of the events pipeline's two feeds had its samples tidied up: the other's Events are still there.
        w.feedAt("System/Feeds", "ACME", "acme", "Raw Events");
        w.feedAt("System/Feeds", "OTHER", "other", "Raw Events");
        w.pipeline(ProcessingWorld.EV, true, null);
        w.translation("ev");
        w.pipeline(IP, true, null);
        w.lucene("ip", new DocRef("Index", "idx", "ACME-INDEX"));
        w.nextFilterId = 31;

        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(
                new PromotionProcessing.Entry(ProcessingWorld.EV, List.of("ACME", "OTHER"), "Raw Events", List.of()),
                new PromotionProcessing.Entry(IP, List.of(), "Events", List.of(PIPELINE_TERM))),
                Set.of("ip", "idx"), Set.of("ACME"));

        assertThat(String.valueOf(made.get(1).get("before_enabling")))
                .contains("so it starts fresh. Enable it after filter 31")
                .doesNotContain("without the build's documents");
    }

    @Test
    void aLuceneIndexReadingAPipelinePromotedWithItIsUnboundedAndOpensItsShardsFirst() {
        w.feedAt("System/Feeds", "ACME", "acme", "Raw Events");
        w.pipeline(ProcessingWorld.EV, true, null);
        w.translation("ev");
        w.pipeline(IP, true, null);
        w.lucene("ip", new DocRef("Index", "idx", "ACME-INDEX"));
        w.nextFilterId = 31;

        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(
                new PromotionProcessing.Entry(ProcessingWorld.EV, List.of("ACME"), "Raw Events", List.of()),
                new PromotionProcessing.Entry(IP, List.of(), "Events", List.of(PIPELINE_TERM))),
                Set.of("ip", "idx"));

        assertThat(w.created.getLast().getMinMetaCreateTimeMs()).isNull();
        assertThat(String.valueOf(made.get(1).get("before_enabling"))).contains("first delete the shards of index "
                                                                                + "'ACME-INDEX'",
                "Enable it after filter 31");
        assertThat(TestCreateProcessorFilterTool.actions(made.get(1))).extracting(action -> action.get("action"))
                .containsExactly("open_document");
    }

    @Test
    void aBuildsOwnFeedFilterIsNotTakenAsCoveringTheFeed() {
        // During a next-version build a feed filter of the new version runs on the existing feed; at promotion it must
        // not be taken as "an enabled filter already selecting what arrives", or no new filter is made, though V1.0's
        // filter 12 still selects the feed. A build's filter never counts as covering. Its feed filter is the window
        // create_processor_filter made, ended when it was made.
        final LiveFeed live = new LiveFeed();
        live.buildFilter(30, ProcessingWorld.FEED_MADE + 1_000L);

        final List<Map<String, Object>> made = live.promote();

        assertThat(made.getFirst()).doesNotContainKey("existing").containsEntry("filter_id", 9)
                .containsKey(PromotionSwitchOver.OLD_FILTERS)
                .doesNotContainKey(PromotionProcessing.BUILD_FILTERS_RUNNING);
        assertThat(String.valueOf(made.getFirst().get(PromotionProcessing.BUILD_FILTERS)))
                .contains("filter 30: streams created up to 2026-10-09T21:06:41.000Z, so it takes nothing arriving "
                          + "later; disabled at promotion");
        // A stream arriving after promotion is processed by V1.0's filter while the new one is disabled.
        assertThat(live.selecting(live.raw(70, LiveFeed.PROMOTED + LiveFeed.MINUTE))).containsExactly(12);
    }

    @Test
    void aBuildsOwnFeedFilterWithNoEndIsNamedForDisablingFirst() {
        // One made before a build's feed filters were bounded (or by hand), enabled with no end: left as it is, as
        // promotion leaves a build's filters, and named for disabling before the new filter is enabled.
        final LiveFeed live = new LiveFeed();
        live.buildFilter(30, null);

        final List<Map<String, Object>> made = live.promote();

        assertThat(made.getFirst()).containsEntry("filter_id", 9);
        assertThat(String.valueOf(made.getFirst().get(PromotionProcessing.BUILD_FILTERS_RUNNING)))
                .startsWith("Disable the build's filter 30 on [")
                .contains("before enabling filter 9: with no end time, it would process what arrives beside it");
        assertThat(w.filters.get(LiveFeed.V11.getUuid()).getFirst().isEnabled()).isTrue();
    }

    @Test
    void theOldFilterSelectingTheSameFeedIsNotedAsAFactAndLeftAsItIs() {
        // No time bound and no switch-over by the tools: the old filter is named with what it selects; it isn't
        // ended or changed, and once both are enabled both process the same streams, existing ones included.
        final LiveFeed live = new LiveFeed();

        final List<Map<String, Object>> made = live.promote();

        assertThat(w.created.getLast().getMinMetaCreateTimeMs()).isNull();
        assertThat(made.getFirst().get(PromotionSwitchOver.OLD_FILTERS)).asList().containsExactly(
                "filter 12 of pipeline 'v10' selects ACME too; it selects no other feed");
        assertThat(made.getFirst()).doesNotContainKeys("switch_over", "user_actions");
        final ProcessorFilter old = w.filters.get(LiveFeed.V10.getUuid()).getFirst();
        assertThat(old.isEnabled()).isTrue();
        assertThat(old.getMaxMetaCreateTimeMs()).isNull();
        final ProcessorFilter enabled = w.filters.get(LiveFeed.V11.getUuid()).getLast().copy().enabled(true).build();
        final Meta before = live.raw(72, LiveFeed.PROMOTED - 10 * LiveFeed.MINUTE);
        assertThat(StreamProcessing.willProcess(enabled, before)).isTrue();
        assertThat(StreamProcessing.willProcess(old, before)).isTrue();
    }

    @Test
    void aForwarderOnlySteppedReadsTheEventsOfTheBuildsEventsPipelineNotTheRawFeed() {
        // A CEF pipeline the build only stepped: otherwise it is given the source feed's Raw Events, which it can't
        // read, and on a new feed nothing at all.
        w.feedAt("System/Feeds/Acme", "ACME", "acme", "Raw Events");
        w.pipeline(ACME_EVENTS, true, null);
        w.translation("ev1");
        w.idFilter("ev1", 3, 6);
        w.stream(6, "ACME", "Raw Events", null, null);
        w.pipeline(ACME_CEF, true, null);
        w.forwarding("cef");

        final List<PromotionProcessing.Entry> plan = w.promotion.promotionProcessing(List.of(ACME_EVENTS, ACME_CEF),
                List.of("ACME"), List.of());

        assertThat(said(plan)).containsExactly(
                "ACME-V1.0-Events|[ACME]|Raw Events|[]",
                "ACME-V1.0-CEF|[]|Events|[ev1]");
    }

    @Test
    void anIndexingPipelineNeverRunReadsTheEventsOfTheBuildsEventsPipeline() {
        w.feedAt("System/Feeds/Acme", "ACME", "acme", "Raw Events");
        w.pipeline(ACME_EVENTS, true, null);
        w.translation("ev1");
        w.pipeline(ACME_INDEXING, true, null);
        w.lucene("ix1", new DocRef("Index", "idx", "ACME-INDEX"));

        final List<PromotionProcessing.Entry> plan = w.promotion.promotionProcessing(
                List.of(ACME_EVENTS, ACME_INDEXING), List.of("ACME"), List.of());

        assertThat(said(plan)).containsExactly(
                "ACME-V1.0-Events|[ACME]|Raw Events|[]",
                "ACME-V1.0-Indexing|[]|Events|[ev1]");
    }

    @Test
    void anEventsReaderOfABuildWithSeveralEventsPipelinesReadsEachOnesEventsInAFilterOfItsOwn() {
        final DocRef second = new DocRef(PipelineDoc.TYPE, "ev2", "ACME-V1.0-Events-B");
        w.feedAt("System/Feeds/Acme", "ACME", "acme", "Raw Events");
        w.pipeline(ACME_EVENTS, true, null);
        w.translation("ev1");
        w.pipeline(second, true, null);
        w.translation("ev2");
        w.pipeline(ACME_INDEXING, true, null);
        w.lucene("ix1", new DocRef("Index", "idx", "ACME-INDEX"));

        final List<PromotionProcessing.Entry> plan = w.promotion.promotionProcessing(
                List.of(ACME_EVENTS, second, ACME_INDEXING), List.of("ACME"), List.of());

        assertThat(said(plan)).filteredOn(line -> line.startsWith("ACME-V1.0-Indexing")).containsExactly(
                "ACME-V1.0-Indexing|[]|Events|[ev1]",
                "ACME-V1.0-Indexing|[]|Events|[ev2]");
    }

    @Test
    void anEventsReaderOnlySteppedOnAWorkingCopysEventsReadsItsOriginals() {
        // The working copy is deleted at promotion; its original goes on writing the Events.
        w.pipeline(TP, false, null);
        w.translation("tp");
        w.pipeline(ACME_INDEXING, true, null);
        w.lucene("ix1", new DocRef("Index", "idx", "ACME-INDEX"));

        final List<PromotionProcessing.Entry> plan = w.promotion.promotionProcessing(List.of(ACME_INDEXING),
                List.of("ACME"), List.of(), Map.of("wc", "tp"));

        assertThat(said(plan)).containsExactly("ACME-V1.0-Indexing|[]|Events|[tp]");
    }

    @Test
    void anEventsReadersSampleByStreamIdIsNamedByThePipelineThatMadeItsEvents() {
        // A sample filter by stream id alone, its Events in the test feed: the Events are those of the pipeline that
        // made them, not the test feed's.
        w.pipeline(ACME_EVENTS, true, null);
        w.translation("ev1");
        w.pipeline(ACME_INDEXING, true, null);
        w.lucene("ix1", new DocRef("Index", "idx", "ACME-INDEX"));
        w.idFilter("ix1", 4, 8);
        w.stream(8, "ACME-MCP-TEST", "Events", "ev1", null);

        final List<PromotionProcessing.Entry> plan = w.promotion.promotionProcessing(List.of(ACME_INDEXING),
                List.of("ACME"), List.of("ACME-MCP-TEST"));

        assertThat(said(plan)).containsExactly("ACME-V1.0-Indexing|[]|Events|[ev1]");
    }

    @Test
    void eachTranslationReadsOnlyItsOwnKindOfSourceFeedInABuildOfEventsAndReferenceData() {
        w.feedAt("System/Feeds/Acme", "ACME", "acme", "Raw Events");
        w.feedAt("System/Feeds/Acme", "ACME-REF", "acme-ref", "Raw Reference");
        w.pipeline(ACME_EVENTS, true, null);
        w.translation("ev1");
        w.pipeline(ACME_REFERENCE, true, null);
        w.reference("ref1");

        assertThat(said(w.promotion.promotionProcessing(List.of(ACME_REFERENCE), List.of("ACME-REF"), List.of())))
                .containsExactly("ACME-V1.0-Reference|[ACME-REF]|Raw Reference|[]");
        assertThat(said(w.promotion.promotionProcessing(List.of(ACME_EVENTS, ACME_REFERENCE),
                List.of("ACME", "ACME-REF"), List.of())))
                .containsExactly(
                        "ACME-V1.0-Events|[ACME]|Raw Events|[]",
                        "ACME-V1.0-Reference|[ACME-REF]|Raw Reference|[]");
        // Sampled from the other kind's feed: still only its own kind.
        w.idFilter("ev1", 4, 7);
        w.stream(7, "ACME-REF", "Raw Reference", null, null);
        assertThat(said(w.promotion.promotionProcessing(List.of(ACME_EVENTS), List.of("ACME", "ACME-REF"),
                List.of()))).containsExactly("ACME-V1.0-Events|[ACME]|Raw Events|[]");
    }

    @Test
    void aContextLoaderIsGivenNoFilterAsAnotherPipelinesLookupsRunIt() {
        final DocRef loader = new DocRef(PipelineDoc.TYPE, "ld", "ACME-V1.0-Context");
        w.feedAt("System/Feeds/Acme", "ACME", "acme", "Raw Events");
        w.pipeline(loader, true, null);
        w.layers("ld", w.layer("ld", "xsltFilter", "XSLTFilter", "referenceDataFilter", "ReferenceDataFilter"));

        assertThat(w.promotion.promotionProcessing(List.of(loader), List.of("ACME"), List.of())).isEmpty();
    }

    @Test
    void anElasticsearchIndexLeftInTheBuildIsOfferedForDroppingOnlyWhileItIsThereAndNoOneElsesIndex() {
        // A skipped indexing stage's pipeline indexed the sample into ecs-acme-v2: the index holds the build's sample.
        w.pipeline(IP, true, null);
        w.elastic("ip");
        final Map<String, Object> destination = w.promotion.elasticDestination("ip").orElseThrow();

        // Not on the cluster: nothing to drop.
        assertThat(w.promotion.leftIndexDrop(IP, destination, Set.of("ip"))).isEmpty();

        w.presences.put("ecs-acme-v2", new ElasticIndexPresence.Presence(ElasticIndexPresence.State.PRESENT,
                List.of(), List.of("ecs-acme-v2"), List.of(), 4L, null));
        final PromotionProcessing.LeftIndex left = w.promotion.leftIndexDrop(IP, destination, Set.of("ip"))
                .orElseThrow();
        assertThat(left.said()).startsWith("'ecs-acme-v2' on cluster ES_DEV holds the build's sample: the cluster "
                                           + "admin may drop it (DELETE");
        assertThat(left.actions()).isNotEmpty().allSatisfy(action -> assertThat(action)
                .containsEntry("id", action.get("id")).containsEntry("by", "cluster admin"));
        assertThat(left.actions().getFirst()).containsEntry("id", "drop-ecs-acme-v2");

        // A production pipeline writing to it too: never offered.
        w.productionPipeline(new DocRef(PipelineDoc.TYPE, "prod", "Acme - Indexing (production)"),
                w.layer("prod", "xsltFilter", "XSLTFilter", "elasticIndexingFilter", "ElasticIndexingFilter")
                        .property("elasticIndexingFilter", "indexName", "ecs-acme-v2")
                        .property("elasticIndexingFilter", "cluster", ProcessingWorld.CLUSTER));
        w.listsEveryPipelineAndIndexDoc();
        assertThat(w.promotion.leftIndexDrop(IP, destination, Set.of("ip"))).isEmpty();
    }

    // Each entry as pipeline|feeds|stream type|the UUIDs of the source pipelines it names.
    private static List<String> said(final List<PromotionProcessing.Entry> plan) {
        return plan.stream()
                .map(entry -> entry.pipeline().getName() + "|" + entry.feeds() + "|" + entry.streamType() + "|"
                              + ProcessorFilterWrites.pipelineUuids(entry.extraTerms()))
                .toList();
    }


    // --------------------------------------------------------------------------------


    // A next version, V1.1, of ACME's translation promoted from now on while production's V1.0 translates ACME as
    // it arrives.
    private final class LiveFeed {

        static final DocRef V11 = new DocRef(PipelineDoc.TYPE, "tp", "ACME-V1.1-Events");
        static final DocRef V10 = new DocRef(PipelineDoc.TYPE, "v10", "ACME-V1.0-Events");
        static final String RAW = "Raw Events";
        // When promote_build runs (ProcessingWorld's clock).
        static final long PROMOTED = ProcessingWorld.FEED_MADE + 100_000_000L;
        static final long MINUTE = 60_000L;

        private final PromotionSwitchOver switchOver;

        LiveFeed() {
            final ProcessorFilters processorFilters = Mockito.mock(ProcessorFilters.class);
            Mockito.when(processorFilters.all()).thenAnswer(inv -> w.filters.values().stream()
                    .flatMap(List::stream)
                    .toList());
            switchOver = new PromotionSwitchOver(() -> processorFilters,
                    new PipelineFeeds(Mockito.mock(ProcessorFilterAccess.class), w.world.documentAccess, null),
                    Mockito.mock(StreamProcessing.class));
            w.feedAt("System/Feeds/Acme", "ACME", "acme", RAW);
            w.pipeline(V11, true, null);
            w.translation(V11.getUuid());
            w.filter(V10.getUuid(), 12, true, feedAndType(), null);
        }

        // The build's own feed filter of V1.1, enabled, from when the feed was made to the end given (none: open).
        void buildFilter(final int id, final Long endMs) {
            w.filters.computeIfAbsent(V11.getUuid(), uuid -> new ArrayList<>()).add(ProcessorFilter.builder().id(id)
                    .processor(Processor.builder().id(70).enabled(true).build())
                    .pipelineUuid(V11.getUuid()).enabled(true)
                    .queryData(QueryData.builder().expression(feedAndType()).build())
                    .minMetaCreateTimeMs(ProcessingWorld.FEED_MADE).maxMetaCreateTimeMs(endMs).build());
        }

        // promote_build's filter for V1.1, the old filters selecting its feed noted on it.
        List<Map<String, Object>> promote() {
            final PromotionProcessing.Entry entry = new PromotionProcessing.Entry(V11, List.of("ACME"), RAW,
                    List.of());
            final List<List<PromotionSwitchOver.OldSelection>> overlaps = switchOver.overlaps(List.of(entry),
                    uuid -> uuid.equals(V11.getUuid()));
            final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT,
                    List.of(entry), Set.of());
            PromotionSwitchOver.note(overlaps, made);
            return made;
        }

        Meta raw(final long id, final long createMs) {
            final Meta meta = Meta.builder().id(id).feedName("ACME").typeName(RAW).status(Status.UNLOCKED)
                    .createMs(createMs).build();
            w.stream(meta);
            return meta;
        }

        // The filters that process the stream.
        List<Integer> selecting(final Meta meta) {
            return w.filters.values().stream()
                    .flatMap(List::stream)
                    .filter(filter -> StreamProcessing.willProcess(filter, meta))
                    .map(ProcessorFilter::getId)
                    .toList();
        }

        private static ExpressionOperator feedAndType() {
            return ExpressionOperator.builder().op(Op.AND)
                    .addTerm(ExpressionTerm.builder().field("Feed").condition(Condition.IS_DOC_REF)
                            .docRef(new DocRef(FeedDoc.TYPE, "acme", "ACME")).build())
                    .addTerm(ProcessorFilterWrites.term("Type", RAW))
                    .build();
        }
    }
}
