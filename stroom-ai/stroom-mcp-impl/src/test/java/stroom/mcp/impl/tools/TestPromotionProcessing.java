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

import stroom.ai.impl.tools.StroomLinks;
import stroom.ai.impl.tools.processing.ProcessorFilterAccess;
import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.docref.DocRef;
import stroom.docstore.api.DocDependencyService;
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
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;

/// What promoted pipelines go on processing, and the filters promotion creates.
class TestPromotionProcessing {

    private static final DocRef TP = new DocRef("Pipeline", "tp", "Acme-Events");
    private static final DocRef IP = new DocRef("Pipeline", "ip", "Acme - Indexing");
    private static final DocRef SP = new DocRef("Pipeline", "sp", "Old-Events");
    private static final ExpressionTerm PIPELINE_TERM = ProcessorFilterWrites.pipelineTerm(ProcessingWorld.EV);

    private ProcessingWorld w;

    @BeforeEach
    void setUp() {
        w = new ProcessingWorld();
    }

    @Test
    void aNewEventsVersionsFollowOnPipelinesGainADisabledFilterReadingItsEventsTheirOwnLeftAsTheyAre() {
        // Decided by the user (2026-11-17): a CEF flattener (or an indexing pipeline) reading the predecessor's
        // Events gains a new filter, disabled, of the same selection reading the new version's; its own filter is
        // the admin's to disable or remove, never changed here.
        final DocRef version = new DocRef(PipelineDoc.TYPE, "ev2", "Acme-V1.1-Events");
        final DocRef cef = new DocRef(PipelineDoc.TYPE, "cef", "Acme-CEF");
        w.pipeline(cef, false, null);
        final ExpressionOperator reading = ProcessorFilterWrites.allOf(List.of(
                ProcessorFilterWrites.term("Type", "Events"), PIPELINE_TERM));
        final ProcessorFilter own = w.filter("cef", 5, true, reading, null);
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

        assertThat(found).extracting(followOn -> followOn.pipeline().getUuid() + ":" + followOn.reading().getId())
                .containsExactly("cef:5");
        assertThat(found.getFirst().said()).contains("'Acme-CEF': a new filter, disabled", "'Acme-V1.1-Events'",
                "filter 5 is left as it is");
        // A pipeline in a build is passed over: its build gives it its own filters.
        assertThat(w.promotion.followOns(Map.of(version, ProcessingWorld.EV), pipeline -> false)).isEmpty();

        w.nextFilterId = 30;
        final List<Map<String, Object>> made = w.promotion.createFollowOnFilters(StroomLinks.CHAT, found,
                List.of(Map.of("filter_id", 29, "pipeline", "Acme-V1.1-Events", "enabled", false)));

        assertThat(w.created).hasSize(1);
        assertThat(w.created.getFirst().isEnabled()).isFalse();
        assertThat(w.lastExpression().getChildren()).containsExactly(ProcessorFilterWrites.term("Type", "Events"),
                ProcessorFilterWrites.pipelineTerm(version));
        assertThat(made.getFirst()).containsEntry("filter_id", 30).containsEntry("copied_from", 5)
                .containsEntry("enabled", false).containsEntry("reads", "Acme-V1.1-Events")
                .containsEntry("in_place_of", "Acme-Events");
        assertThat(String.valueOf(made.getFirst().get("user_actions"))).contains("enable-30", "after=[enable-29]");
        // Its own filter as it was: enabled, reading the predecessor's Events.
        assertThat(w.filters.get("cef").getFirst()).isSameAs(own);
        assertThat(own.isEnabled()).isTrue();
        assertThat(ProcessorFilterWrites.expressionOf(own)).isEqualTo(reading);
        // Promoted again: not made twice.
        assertThat(w.promotion.createFollowOnFilters(StroomLinks.CHAT, found, List.of()).getFirst())
                .containsEntry("existing", true).containsEntry("filter_id", 30);
        assertThat(w.created).hasSize(1);
    }

    @Test
    void aFollowOnIndexingTheNewEventsIntoAnIndexAPromotedPipelineIndexesThemIntoIsPassedOver() {
        // Seen in an eval (case 61): the build's indexing pipeline, made afresh rather than as a new version of the
        // production one, was promoted reading the new version's Events, and the production indexing pipeline
        // gained a follow-on filter reading them too: both indexed into the same index, each event twice.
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
        // (seen in VS Code: the promoted filter selected the test feed).
        assertThat(w.promotion.promotionProcessing(List.of(TP), List.of("ACME-PROD"), List.of("ACME")))
                .extracting(entry -> entry.feeds() + "|" + entry.streamType())
                .containsExactly("[ACME-PROD]|Raw Events");

        w.nextFilterId = 21;
        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT,
                plan.subList(1, 2));

        // No minimum creation time (asked for by the user): enabled, it processes the feed's existing data too.
        assertThat(w.created.getLast().isEnabled()).isFalse();
        assertThat(w.created.getLast().getMinMetaCreateTimeMs()).isNull();
        assertThat(w.created.getLast().getMaxProcessingTasks()).isEqualTo(2);
        final List<ExpressionItem> children = w.lastExpression().getChildren();
        assertThat(children).extracting(item -> ((ExpressionTerm) item).getField())
                .containsExactly("Type", "Pipeline");
        assertThat(children.get(1)).isEqualTo(PIPELINE_TERM);
        // What it processed in the build too (asked for by the user: no NOT over those streams); the index starts
        // fresh.
        assertThat(made.getFirst()).doesNotContainKey("except_processed_in_build");
        assertThat(String.valueOf(made.getFirst().get("pipeline_link"))).endsWith("docUuid=ip");
    }

    @Test
    void aBuildOfTwoSourceFeedsSampledFromOneGetsOneFilterSelectingBothByReferenceUnderAnOr() {
        // Decided by the user (2026-11-25): a filter covers the build's source feeds, not only those sampled; one
        // filter per pipeline, each feed a `Feed is <feed>` term under an OR (tracked dependencies), never text or
        // dictionary terms; the Type term as before.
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
        assertThat(String.valueOf(made.getFirst().get("user_actions"))).contains("processes feeds ACME-A, ACME-B "
                                                                                 + "(Raw Events)");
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
        w.translation("tp");
        w.idFilter("tp", 3, 6);
        w.stream(6, "ACME-REF", "Raw Reference", null, null);

        final List<PromotionProcessing.Entry> plan = w.promotion.promotionProcessing(List.of(TP),
                List.of("ACME-A", "ACME-REF"), List.of());

        assertThat(plan).extracting(entry -> entry.feeds() + "|" + entry.streamType())
                .containsExactly("[ACME-REF]|Raw Reference");
    }

    @Test
    void aFeedTheBuildsOwnEnabledFilterSelectsStaysInTheNewFilterAndTheBuildsFilterIsNamed() {
        // Decided by the user (2026-12-02; L-01 in a review): a build's own filter never counts as already selecting
        // what arrives. Before, ACME-A was left out of the new filter, so once the build's filter was ended or
        // disabled nothing selected it.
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
                .startsWith("Disable filter 5 (the build's, on the pipeline's Processors tab) before enabling "
                            + "filter 41");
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
        // As create_processor_filter makes them since 2026-12-02: a feed filter of a window that ended when it was
        // made, beside the sample's filter by stream id. Neither takes what arrives; both are left and named.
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
        // Disabled (decided 2026-12-05, eval case 61: a sample's filter left enabled on a promoted pipeline, which
        // set_processor_filter_enabled refuses as no build's): neither takes anything more.
        Mockito.verify(w.filterService).setEnabled(4, false);
        Mockito.verify(w.filterService).setEnabled(5, false);
    }

    @Test
    void anIndexingCopysSampleFilterIsDisabledAtPromotionAndOneAlreadyDisabledIsLeft() {
        // Eval case 61 (2026-12-05): the indexing pipeline's filter of the build's sample Events, still enabled once
        // promotion pointed the pipeline at the production index.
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
    void aNewVersionsFilterReadsOnlyStreamsCreatedFromTheTimeTheUserChose() {
        // Decided by the user (2026-11-24, after chat 192): enabled, a new version's filter reading everything
        // reprocesses the whole feed, so both versions' Events exist for old data; the user chooses each time.
        w.pipeline(TP, true, null);
        w.layers(TP.getUuid(), w.layer(TP.getUuid(), "xsltFilter", "XSLTFilter"));
        w.feedAt("System/Feeds/Azure", "Azure-Audit-V1.0-EVENTS", "azure", "Raw Events");
        final PromotionProcessing.Entry entry = new PromotionProcessing.Entry(TP,
                List.of("Azure-Audit-V1.0-EVENTS"), "Raw Events", List.of());
        final long from = Instant.parse("2026-11-24T00:00:00Z").toEpochMilli();

        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(entry),
                Set.of(), Map.of(TP.getUuid(), from));

        assertThat(w.created.getLast().getMinMetaCreateTimeMs()).isEqualTo(from);
        assertThat(w.created.getLast().isEnabled()).isFalse();
        assertThat(made.getFirst()).containsEntry("reads_from", "2026-11-24T00:00:00Z");
        assertThat(String.valueOf(made.getFirst().get("user_actions"))).contains("streams created from "
                                                                                 + "2026-11-24T00:00:00Z on")
                .doesNotContain("existing data included");
    }

    @Test
    void theTimeChosenIsSaidInTheUsersZoneAndHeldExactly() {
        // Decided by the user (2026-11-28): a backfill date is a day in the user's Stroom time zone preference.
        w.pipeline(TP, true, null);
        w.layers(TP.getUuid(), w.layer(TP.getUuid(), "xsltFilter", "XSLTFilter"));
        w.feedAt("System/Feeds/Azure", "Azure-Audit-V1.0-EVENTS", "azure", "Raw Events");
        final PromotionProcessing.Entry entry = new PromotionProcessing.Entry(TP,
                List.of("Azure-Audit-V1.0-EVENTS"), "Raw Events", List.of());
        // Sydney's midnight on 2026-11-24.
        final long from = Instant.parse("2026-11-23T13:00:00Z").toEpochMilli();
        final ToolTimeZone sydney = new ToolTimeZone(ZoneId.of("Australia/Sydney"),
                ToolTimeZone.Source.PREFERENCE, null);

        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(entry),
                Set.of(), Map.of(TP.getUuid(), from), null, sydney);

        assertThat(w.created.getLast().getMinMetaCreateTimeMs()).isEqualTo(from);
        assertThat(made.getFirst()).containsEntry("reads_from", "2026-11-24T00:00:00+11:00")
                .containsEntry("reads_from_time_zone", "Australia/Sydney (+11:00)");
        assertThat(String.valueOf(made.getFirst().get("user_actions"))).contains("streams created from "
                                                                                 + "2026-11-24T00:00:00+11:00 on");
    }

    @Test
    void theTimeChosenBoundsOnlyTheFeedsAnEarlierFilterSelects() {
        // Seen in eval case 104 on Sonnet: a dormant feed no filter selected, added to the new version with the
        // live one, its history never read by a filter bounded to streams from promotion on.
        w.pipeline(TP, true, null);
        w.layers(TP.getUuid(), w.layer(TP.getUuid(), "xsltFilter", "XSLTFilter"));
        w.feedAt("System/Feeds/Vpn", "VPN", "vpn", "Raw Events");
        w.feedAt("System/Feeds/Vpn", "VPN-OLD", "vpn-old", "Raw Events");
        final PromotionProcessing.Entry entry = new PromotionProcessing.Entry(TP, List.of("VPN", "VPN-OLD"),
                "Raw Events", List.of());
        final long from = Instant.parse("2026-11-24T00:00:00Z").toEpochMilli();

        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(entry),
                Set.of(), Map.of(TP.getUuid(), from), Map.of(TP.getUuid(), Set.of("vpn")));

        // No filter-wide bound: VPN from the time chosen, VPN-OLD whole, under one OR.
        assertThat(w.created.getLast().getMinMetaCreateTimeMs()).isNull();
        final ExpressionOperator feeds = (ExpressionOperator) w.lastExpression().getChildren().getFirst();
        assertThat(feeds.op()).isEqualTo(ExpressionOperator.Op.OR);
        final ExpressionOperator bounded = (ExpressionOperator) feeds.getChildren().getFirst();
        assertThat(bounded.getChildren()).extracting(item -> ((ExpressionTerm) item).getField())
                .containsExactly("Feed", "Create Time");
        assertThat(((ExpressionTerm) bounded.getChildren().get(1)).getCondition())
                .isEqualTo(ExpressionTerm.Condition.GREATER_THAN_OR_EQUAL_TO);
        assertThat(((ExpressionTerm) bounded.getChildren().get(1)).getValue()).isEqualTo("2026-11-24T00:00:00Z");
        assertThat(((ExpressionTerm) bounded.getChildren().getFirst()).getDocRef().getName()).isEqualTo("VPN");
        assertThat(((ExpressionTerm) feeds.getChildren().get(1)).getDocRef().getName()).isEqualTo("VPN-OLD");
        assertThat(made.getFirst()).containsEntry("reads_from", "2026-11-24T00:00:00Z")
                .containsEntry("reads_from_feeds", List.of("VPN"))
                .containsEntry("reads_whole", List.of("VPN-OLD"));
        assertThat(String.valueOf(made.getFirst().get("user_actions"))).contains(
                "streams created from 2026-11-24T00:00:00Z on for VPN; existing data included for VPN-OLD");
    }

    @Test
    void aTimeChosenBoundsNothingWhereNoEarlierFilterSelectsTheFeeds() {
        w.pipeline(TP, true, null);
        w.layers(TP.getUuid(), w.layer(TP.getUuid(), "xsltFilter", "XSLTFilter"));
        w.feedAt("System/Feeds/Vpn", "VPN-OLD", "vpn-old", "Raw Events");
        final PromotionProcessing.Entry entry = new PromotionProcessing.Entry(TP, List.of("VPN-OLD"),
                "Raw Events", List.of());
        final long from = Instant.parse("2026-11-24T00:00:00Z").toEpochMilli();

        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(entry),
                Set.of(), Map.of(TP.getUuid(), from), Map.of());

        assertThat(w.created.getLast().getMinMetaCreateTimeMs()).isNull();
        assertThat(w.lastExpression().getChildren()).extracting(item -> ((ExpressionTerm) item).getField())
                .containsExactly("Feed", "Type");
        assertThat(made.getFirst()).doesNotContainKey("reads_from").containsEntry("reads_whole", List.of("VPN-OLD"));
        assertThat(String.valueOf(made.getFirst().get("user_actions"))).contains("existing data included (no "
                                                                                 + "earlier filter selects VPN-OLD)");
    }

    @Test
    void aTimeChosenBoundsEveryFeedWhereTheEarlierFiltersSelectThemAllOrArentKnown() {
        w.pipeline(TP, true, null);
        w.layers(TP.getUuid(), w.layer(TP.getUuid(), "xsltFilter", "XSLTFilter"));
        w.feedAt("System/Feeds/Vpn", "VPN", "vpn", "Raw Events");
        final PromotionProcessing.Entry entry = new PromotionProcessing.Entry(TP, List.of("VPN"), "Raw Events",
                List.of());
        final long from = Instant.parse("2026-11-24T00:00:00Z").toEpochMilli();

        w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(entry), Set.of(), Map.of(TP.getUuid(), from),
                Map.of(TP.getUuid(), Set.of("VPN")));
        assertThat(w.created.getLast().getMinMetaCreateTimeMs()).isEqualTo(from);
        w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(entry), Set.of(), Map.of(TP.getUuid(), from),
                null);
        assertThat(w.created.getLast().getMinMetaCreateTimeMs()).isEqualTo(from);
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
        // Asked for by the user: no NOT over the streams the build indexed; the index is dropped first instead.
        w.pipeline(IP, true, ProcessingWorld.withAgreed(ProcessingWorld.agreed(
                "PUT _index_template/ecs-acme-v2\n{\"data_stream\": {}}")));
        w.elastic("ip");
        w.nextFilterId = 23;

        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(
                new PromotionProcessing.Entry(IP, List.of(), "Events", List.of(PIPELINE_TERM))));

        assertThat(String.valueOf(made.getFirst().get("before_enabling")))
                .contains("drops 'ecs-acme-v2' first")
                .contains("DELETE _data_stream/ecs-acme-v2.");
        // As buttons (asked for by the user): the drop, for the cluster admin to copy, then the enable, after it.
        final List<Map<String, Object>> actions = TestCreateProcessorFilterTool.actions(made.getFirst());
        assertThat(actions).hasSize(2);
        final Map<String, Object> drop = new LinkedHashMap<>();
        drop.put("id", "drop-ecs-acme-v2");
        drop.put("action", "elasticsearch_request");
        drop.put("by", "cluster admin");
        drop.put("request", "DELETE _data_stream/ecs-acme-v2");
        drop.put("summary", "Drop 'ecs-acme-v2' so it starts fresh");
        // Naming its pipeline, for a client that checks requests against the pipelines a result names.
        assertThat(actions.getFirst()).containsAllEntriesOf(drop);
        assertThat(((Map<?, ?>) actions.getFirst().get("doc")).get("type")).isEqualTo("Pipeline");
        assertThat(actions.getLast().get("action")).isEqualTo("enable_processor_filter");
        assertThat(actions.getLast().get("filter_id")).isEqualTo(23);
        assertThat(actions.getLast().get("after")).isEqualTo(List.of("drop-ecs-acme-v2"));
        assertThat(w.created.getLast().isEnabled()).isFalse();
    }

    @Test
    void aProductionLuceneIndexIsNeverPutUpForEmptyingOnlyAnIndexTheBuildMadeIs() {
        // Seen in an eval (case 61, a source type joining its promoted group as V1.1): the handover asked the user
        // to delete the shards of the group's production index, its V1.0 history with them, before enabling the new
        // version's indexing filter.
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
                        "none of those Events are in it yet", "the user decides")
                .doesNotContain("delete the shards");
        assertThat(TestCreateProcessorFilterTool.actions(production.getFirst())).singleElement()
                .satisfies(action -> assertThat(action.get("action")).isEqualTo("enable_processor_filter"));

        // The build's own index, promoted with it, holding the build's sample: emptied first, as before.
        final List<Map<String, Object>> own = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(entry),
                Set.of("ip", "idx"));

        assertThat(String.valueOf(own.getFirst().get("before_enabling"))).contains("delete the shards of index "
                                                                                   + "'ACME-INDEX' first");
        assertThat(TestCreateProcessorFilterTool.actions(own.getFirst())).extracting(action -> action.get("action"))
                .containsExactly("open_document", "enable_processor_filter");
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

        assertThat(String.valueOf(own.getFirst().get("before_enabling"))).contains("drops 'ecs-acme-v2' first");

        // Another pipeline outside the build writes to it too: production's, and not dropped.
        w.productionPipeline(new DocRef("Pipeline", "other", "Other-Indexing"), PipelineLayers.layer("other")
                .property("elasticIndexingFilter", "indexName", "ecs-acme-v2"));

        final List<Map<String, Object>> claimed = w.promotion.createPromotionFilters(StroomLinks.CHAT,
                List.of(entry), Set.of("ip", "es-v2"));

        assertThat(String.valueOf(claimed.getFirst().get("before_enabling")))
                .contains("'ecs-acme-v2' is not dropped: it is a production index")
                .contains("pipeline 'Other-Indexing' writes to 'ecs-acme-v2'")
                .doesNotContain("DELETE");
        assertThat(TestCreateProcessorFilterTool.actions(claimed.getFirst())).singleElement()
                .satisfies(action -> assertThat(action.get("action")).isEqualTo("enable_processor_filter"));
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
        // Asked for by the user: Feed IS_DOC_REF, not EQUALS a name, so Stroom keeps the filter as a dependency of
        // the feed.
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
        // Was: an enabled filter already selecting the feed's new streams got no twin. Decided by the user
        // (2026-12-02; L-01 in a review): every promoted pipeline's filter is the build's own, so none counts as
        // covering the feed; each is made, and the build's own named.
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
    void anIndexReadingAPipelinePromotedWithItIsEnabledAfterThatPipelinesFilter() {
        // Seen in e2e: both enabled together, the index took the build's Events and then their re-translation too.
        w.feedAt("System/Feeds", "ACME", "acme", "Raw Events");
        w.pipeline(ProcessingWorld.EV, true, null);
        w.translation("ev");
        w.pipeline(IP, true, ProcessingWorld.withAgreed(ProcessingWorld.agreed("PUT _index_template/ecs-acme-v2\n{}")));
        w.elastic("ip");
        w.nextFilterId = 31;

        final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT, List.of(
                new PromotionProcessing.Entry(ProcessingWorld.EV, List.of("ACME"), "Raw Events", List.of()),
                new PromotionProcessing.Entry(IP, List.of(), "Events", List.of(PIPELINE_TERM))));

        assertThat(String.valueOf(made.get(1).get("before_enabling")))
                .contains("only once filter 31 (pipeline 'Acme-Events') has processed what the build processed "
                          + "again");
        assertThat(made.getFirst()).doesNotContainKey("before_enabling");
        assertThat(TestCreateProcessorFilterTool.actions(made.getFirst()))
                .extracting(action -> action.get("id"))
                .containsExactly("enable-31");
        assertThat(TestCreateProcessorFilterTool.actions(made.get(1)).getLast().get("after")).isEqualTo(List.of(
                "drop-ecs-acme-v2", "enable-31", "filter 31 has processed what the build processed again"));
    }

    @Test
    void aBuildsOwnFeedFilterIsNotTakenAsTheSwitchOverDone() {
        // L-01 in a review (2026-12-02): during a next-version build a feed filter of the new version ran on the
        // existing feed; at promotion it was taken as "an enabled filter already selecting what arrives", so no new
        // filter was made and no switch-over given, though V1.0's filter 12 still selected the feed: both versions
        // processed every stream that arrived. Decided by the user: a build's filter never counts as covering. Its
        // feed filter is the window create_processor_filter made, ended when it was made.
        final LiveFeed live = new LiveFeed();
        live.buildFilter(30, ProcessingWorld.FEED_MADE + 1_000L);

        final List<Map<String, Object>> made = live.promote();

        assertThat(made.getFirst()).doesNotContainKey("existing").containsEntry("filter_id", 9)
                .containsKey("switch_over")
                .doesNotContainKey(PromotionProcessing.BUILD_FILTERS_RUNNING);
        assertThat(String.valueOf(made.getFirst().get(PromotionProcessing.BUILD_FILTERS)))
                .contains("filter 30: streams created up to 2026-10-09T21:06:41.000Z, so it takes nothing arriving "
                          + "later; disabled at promotion");
        // A stream arriving after promotion is processed by one version: V1.0's, until the switch-over.
        assertThat(live.selecting(live.raw(70, LiveFeed.PROMOTED + LiveFeed.MINUTE))).containsExactly(12);
    }

    @Test
    void aBuildsOwnFeedFilterWithNoEndIsNamedForDisablingFirstInTheSwitchOver() {
        // One made before a build's feed filters were bounded (or by hand), enabled with no end: left as it is, as
        // promotion leaves a build's filters, and named as the switch-over's first step.
        final LiveFeed live = new LiveFeed();
        live.buildFilter(30, null);

        final List<Map<String, Object>> made = live.promote();

        assertThat(made.getFirst()).containsEntry("filter_id", 9);
        assertThat(made.getFirst().get("switch_over")).asList().first().asString()
                .startsWith("Disable filter 30 (the build's, on the pipeline's Processors tab) before enabling "
                            + "filter 9: enabled with no end time, it processes each stream that arrives");
        assertThat(w.filters.get(LiveFeed.V11.getUuid()).getFirst().isEnabled()).isTrue();
    }

    @Test
    void theSwitchOverSaysTheOldFilterIsEndedJustBeforeTheNewFiltersStartAndWhatDisablingWouldCost() {
        // L-02a/L-02b in a review (2026-12-02): "From now on" bounds the new filter at promotion, T; the old filter
        // goes on until the user changes it. Disabled, streams it processed after T were processed again by the new
        // filter (L-02a), and streams created before T it had not yet taken by neither (L-02b). Decided by the user:
        // the switch-over stays the user's; its steps say both, and how to avoid them, with T.
        final LiveFeed live = new LiveFeed();

        final List<Map<String, Object>> made = live.promote();

        assertThat(w.created.getLast().getMinMetaCreateTimeMs()).isEqualTo(LiveFeed.PROMOTED);
        assertThat(made.getFirst().get("switch_over")).asList().hasSize(2).first().asString()
                .contains("Set the max create time of filter 12 of pipeline", "to 2026-10-11T00:53:19.999Z, just "
                                                                              + "before 2026-10-11T00:53:20.000Z, "
                                                                              + "when the new filter 9's streams "
                                                                              + "start",
                        "streams arriving between the promotion and the disabling would be processed by both "
                        + "versions", "those it had not taken when disabled by neither");
        // Done as said: a stream after T is the new filter's alone, one before T the old one's alone.
        final ProcessorFilter ended = w.filters.get(LiveFeed.V10.getUuid()).getFirst().copy()
                .maxMetaCreateTimeMs(LiveFeed.PROMOTED - 1).build();
        final ProcessorFilter enabled = w.filters.get(LiveFeed.V11.getUuid()).getLast().copy().enabled(true).build();
        final Meta after = live.raw(71, LiveFeed.PROMOTED + 10 * LiveFeed.MINUTE);
        final Meta before = live.raw(72, LiveFeed.PROMOTED - 10 * LiveFeed.MINUTE);
        assertThat(StreamProcessing.willProcess(ended, after)).isFalse();
        assertThat(StreamProcessing.willProcess(enabled, after)).isTrue();
        assertThat(StreamProcessing.willProcess(ended, before)).isTrue();
        assertThat(StreamProcessing.willProcess(enabled, before)).isFalse();
        assertThat(StreamProcessing.willProcess(ended, live.raw(73, LiveFeed.PROMOTED))).isFalse();
    }


    // --------------------------------------------------------------------------------


    // A next version, V1.1, of ACME's translation promoted from now on while production's V1.0 translates ACME as
    // it arrives.
    private final class LiveFeed {

        static final DocRef V11 = new DocRef(PipelineDoc.TYPE, "tp", "ACME-V1.1-Events");
        static final DocRef V10 = new DocRef(PipelineDoc.TYPE, "v10", "ACME-V1.0-Events");
        static final String RAW = "Raw Events";
        // When promote_build runs (ProcessingWorld's promotion clock): the new filter's start, T.
        static final long PROMOTED = ProcessingWorld.FEED_MADE + 100_000_000L;
        static final long MINUTE = 60_000L;

        private final PromotionSwitchOver switchOver;

        LiveFeed() {
            final ProcessorFilters processorFilters = Mockito.mock(ProcessorFilters.class);
            Mockito.when(processorFilters.all()).thenAnswer(inv -> w.filters.values().stream()
                    .flatMap(List::stream)
                    .toList());
            final DocDependencyService dependencies = Mockito.mock(DocDependencyService.class);
            Mockito.when(dependencies.fetchDependencies(any(), any())).thenReturn(new ResultPage<>(List.of()));
            switchOver = new PromotionSwitchOver(() -> processorFilters,
                    new PipelineFeeds(Mockito.mock(ProcessorFilterAccess.class), w.world.documentAccess, null),
                    () -> dependencies, Mockito.mock(StreamProcessing.class));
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

        // promote_build's filter for V1.1 from now on, and the switch-over handed over with its start.
        List<Map<String, Object>> promote() {
            final PromotionProcessing.Entry entry = new PromotionProcessing.Entry(V11, List.of("ACME"), RAW,
                    List.of());
            final List<List<PromotionSwitchOver.OldSelection>> overlaps = switchOver.overlaps(List.of(entry),
                    uuid -> uuid.equals(V11.getUuid()));
            final List<Map<String, Object>> made = w.promotion.createPromotionFilters(StroomLinks.CHAT,
                    List.of(entry), Set.of(), Map.of(V11.getUuid(), PROMOTED), Map.of(V11.getUuid(), Set.of("ACME")));
            final List<Long> starts = new ArrayList<>();
            starts.add(PROMOTED);
            switchOver.handOver(StroomLinks.CHAT, overlaps, made, starts, ToolTimeZone.UTC);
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
