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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.processing.ProcessorFilterAccess;
import stroom.ai.impl.tools.sample.Shapes;
import stroom.ai.impl.tools.sample.SourceTypeProfiles;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.streams.StreamReader.RawText;
import stroom.docref.DocRef;
import stroom.docstore.api.DocFinder;
import stroom.documentation.shared.DocumentationDoc;
import stroom.feed.shared.FeedDoc;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaFields;
import stroom.meta.shared.MetaRow;
import stroom.meta.shared.Status;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.TextConverterDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.processor.shared.ProcessorFilter;
import stroom.processor.shared.QueryData;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/// What the plan reads about a build from Stroom, where it is worked out here: a pipeline's open slots, what the
/// survey docs say together, and JSON in the fixed layout the build record and its digests are written in.
class TestStroomBuildFacts {

    @Test
    void theSlotsAChildMustFillAreItsParsersConverterAndItsFirstXslt() {
        final BuildWorld world = new BuildWorld();
        PipelineLayers.given(world.pipelineService, "p", PipelineLayers.of(PipelineLayers.layer("p")
                .chain("dsParser", "DSParser", "translationFilter", "XSLTFilter", "decorationFilter", "XSLTFilter",
                        "writer", "XMLWriter")));
        // A second XSLT step (decoration) is optional.
        assertThat(StroomBuildFacts.openSlots(world.pipelineShapes.merged("p")))
                .containsExactly("dsParser.textConverter", "translationFilter.xslt");
        PipelineLayers.given(world.pipelineService, "q", PipelineLayers.of(PipelineLayers.layer("q")
                .chain("dsParser", "DSParser", "translationFilter", "XSLTFilter")
                .property("dsParser", "textConverter", new DocRef(TextConverterDoc.TYPE, "tc", "TC"))
                .property("translationFilter", "xslt", new DocRef(XsltDoc.TYPE, "x", "X"))));
        assertThat(StroomBuildFacts.openSlots(world.pipelineShapes.merged("q"))).isEmpty();
    }

    @Test
    void aReopenedCatalogueSaysConfirmAgainReChecksItAndOnlyKindsNothingRecognisesGoBackToTheUser() {
        // Decided by the user 2026-12-07: the reopen text sent the agent to list the evidence and propose again,
        // where confirm=true re-checks and asks only of the kinds nothing recognises.
        final BuildWorld world = new BuildWorld();
        final StroomBuildFacts facts = new StroomBuildFacts(null, world.records(), world.documentAccess, null, null,
                null, null, null, null, null, null, null, null);
        final InputDigests inputs = Mockito.mock(InputDigests.class);
        facts.setInputDigests(() -> inputs);
        Mockito.when(inputs.catalogueReopened("acme")).thenReturn(Optional.of(new InputDigests.Changed(
                InputDigests.SURVEY, "the survey found 1 new kind(s) of event that no event type or drop rule "
                                     + "recognises (kv:action=purge)")));

        assertThat(facts.catalogueStale("acme")).hasValue("The catalogue was confirmed before the survey found 1 new "
                                                          + "kind(s) of event that no event type or drop rule "
                                                          + "recognises (kv:action=purge): catalogue_event_types "
                                                          + "build=acme confirm=true re-checks it over the survey as "
                                                          + "it is now, and only the kinds nothing recognises go "
                                                          + "back to the user (the catch-all's form); propose event "
                                                          + "types for those that are events of their own first");

        // New kinds the catalogue recognises: not reopened.
        Mockito.when(inputs.catalogueReopened("acme")).thenReturn(Optional.empty());
        assertThat(facts.catalogueStale("acme")).isEmpty();
    }

    @Test
    void surveysSayTogetherWhetherTheFeedIsCovered() {
        final Map<String, Object> one = state(true, "json lines", 5, 3);
        final Map<String, Object> two = state(false, null, 6, 2);
        final Map<String, Object> survey = StroomBuildFacts.combine(List.of(one, two), null).orElseThrow();
        assertThat(survey.get("saturated")).isEqualTo(false);
        assertThat(survey.get("format")).isEqualTo("json lines");
        assertThat((List<?>) survey.get("locations")).hasSize(5);
        assertThat(survey.get("streams")).isEqualTo(List.of(5L, 6L));
        assertThat(String.valueOf(survey.get("sample")).lines()).hasSize(5);
        // More locations than a call can be given: left out, and stepped over the streams instead.
        assertThat(StroomBuildFacts.combine(List.of(state(true, null, 5, 61)), null).orElseThrow().get("locations"))
                .isNull();
        assertThat(StroomBuildFacts.combine(List.of(), null)).isEmpty();
    }

    @Test
    void theBuildsSurveySampleIsSaidWithItsFeedWhereOneFeedsSurveyHasOne() {
        final Map<String, Object> one = state(true, "json lines", 5, 3);
        one.put("feed", "ACME");
        one.put(SurveyDoc.SAMPLE, Map.of("chosen", "25 streams spread over the feed's life"));
        final Map<String, Object> two = state(true, "json lines", 6, 2);

        final Map<String, Object> survey = StroomBuildFacts.combine(List.of(one, two), null).orElseThrow();

        assertThat(JsonValues.mapOrEmpty(survey.get(StroomBuildFacts.SURVEY_SAMPLE)))
                .containsEntry("feed", "ACME")
                .containsEntry("chosen", "25 streams spread over the feed's life");
        // The examples' text stays the format's sample.
        assertThat(survey.get("sample")).isInstanceOf(String.class);
        final Map<String, Object> other = state(true, "json lines", 7, 1);
        other.put(SurveyDoc.SAMPLE, Map.of("chosen", "the latest 24 hours"));
        assertThat(StroomBuildFacts.combine(List.of(one, other), null).orElseThrow())
                .doesNotContainKey(StroomBuildFacts.SURVEY_SAMPLE);
    }

    @Test
    void surveysReadAtTheTranslationsInputSaySoTogether() {
        // Seen in eval case 106 on Haiku: the survey read at the translation's input, the combined state left out
        // where it read, and the plan asked for the survey again and again.
        final Map<String, Object> atInput = state(true, "json array", 5, 1);
        atInput.put(SurveyDoc.READ_AT, SurveyDoc.AT_TRANSLATION_INPUT);
        final Map<String, Object> raw = state(true, "json array", 6, 1);

        assertThat(StroomBuildFacts.combine(List.of(atInput), null).orElseThrow()).containsEntry(SurveyDoc.READ_AT,
                SurveyDoc.AT_TRANSLATION_INPUT);
        assertThat(StroomBuildFacts.combine(List.of(atInput, raw), null).orElseThrow())
                .doesNotContainKey(SurveyDoc.READ_AT);
        assertThat(StroomBuildFacts.combine(List.of(raw), null).orElseThrow()).doesNotContainKey(SurveyDoc.READ_AT);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aBuildWithAScopeStepsAndSamplesOnlyTheScopesKinds() {
        final Map<String, Object> state = new LinkedHashMap<>();
        state.put("saturated", true);
        state.put("streams_read", List.of(5L));
        final Map<String, Object> shapes = new LinkedHashMap<>();
        shapes.put("db", Map.of("count", 3L, Shapes.SOURCE_VALUES, List.of("PegaDB"), "examples", List.of(Map.of(
                "text", "{\"sourcetype\": \"PegaDB\"}", "location", Map.of("stream", 5L, "part", 0, "record", 0)))));
        shapes.put("sec", Map.of("count", 2L, Shapes.SOURCE_VALUES, List.of("PegaSecurityEvent"), "examples",
                List.of(Map.of("text", "{\"sourcetype\": \"PegaSecurityEvent\"}", "location", Map.of("stream",
                        5L, "part", 0, "record", 1)))));
        state.put("shapes", shapes);
        final Map<String, Object> values = new LinkedHashMap<>();
        values.put("PegaDB", Map.of("records", 3));
        values.put("PegaSecurityEvent", Map.of("records", 1));
        state.put(SourceTypeProfiles.STATE_KEY, Map.of("field", "sourcetype", "records", 4, "values", values,
                "scope", Map.of("build", "b", "source_types", List.of("PegaSecurityEvent"))));

        final Map<String, Object> survey = StroomBuildFacts.combine(List.of(state), null).orElseThrow();

        assertThat((List<?>) survey.get("locations")).singleElement()
                .isEqualTo(Map.of("stream", 5L, "part", 0, "record", 1));
        assertThat(String.valueOf(survey.get("sample"))).contains("PegaSecurityEvent").doesNotContain("PegaDB");
        assertThat((Map<String, Object>) ((Map<String, Object>) survey.get(SourceTypeProfiles.STATE_KEY))
                .get(StroomBuildFacts.SCOPE_SHARE)).containsEntry("share_percent", 25.0);
    }

    @Test
    void aScopesShapeHandsOnOnlyTheScopesExamples() {
        // Seen in chat 177: a shape of the messaging group's held a SharePoint record too (the same fields), and
        // the agent checked the group's translation with its address, which the group's pipeline passes over.
        final Map<String, Object> state = new LinkedHashMap<>();
        state.put("saturated", true);
        state.put("streams_read", List.of(5L));
        state.put("shapes", Map.of("audit", Map.of("count", 2L, Shapes.SOURCE_VALUES, List.of("ExchangeOnline",
                "SharePoint"), "examples", List.of(
                Map.of("text", "{\"Workload\": \"SharePoint\", \"ClientIP\": \"10.0.0.9\"}", "location",
                        Map.of("stream", 5L, "part", 0, "record", 0)),
                Map.of("text", "{\"Workload\": \"ExchangeOnline\", \"ClientIP\": \"10.0.0.1\"}", "location",
                        Map.of("stream", 5L, "part", 0, "record", 1))))));
        state.put(SourceTypeProfiles.STATE_KEY, Map.of("field", "Workload", "records", 2, "values", Map.of(),
                "scope", Map.of("build", "b", "source_types", List.of("ExchangeOnline"))));

        final Map<String, Object> survey = StroomBuildFacts.combine(List.of(state), null).orElseThrow();

        assertThat((List<?>) survey.get("locations")).singleElement()
                .isEqualTo(Map.of("stream", 5L, "part", 0, "record", 1));
        assertThat(String.valueOf(survey.get("sample"))).contains("10.0.0.1").doesNotContain("10.0.0.9");
    }

    @Test
    void thePlansStreamsAreTheCataloguesCoverWithinItsReadingBudget() {
        // Decided by the user (2026-12-04): the plan's streams were the cover of at most 20, whatever their size.
        final Map<String, Object> state = coverState(30);

        // Five streams of 10 fit the budget of 50: the rarer shapes past it are read from their examples.
        assertThat(JsonValues.listOrEmpty(StroomBuildFacts.combine(List.of(state), costs(10, 50)).orElseThrow()
                .get("streams"))).containsExactly(100L, 101L, 102L, 103L, 104L);
        // Small streams: all 30 fit, past the old 20.
        assertThat(JsonValues.listOrEmpty(StroomBuildFacts.combine(List.of(state), costs(1, 1_000)).orElseThrow()
                .get("streams"))).hasSize(30);
        // The catalogue picks the same streams with none given.
        assertThat(SampleCover.within(List.of(state), null, costs(10, 50)).streams())
                .containsExactly(100L, 101L, 102L, 103L, 104L);
    }

    // Decided by the user (2026-12-04): the plan's surveyed step waits for a feed's source type census; the state the
    // plan reads (combined over the build's surveys) says so (seen in the e2e walks: the combined state left the census
    // out, and the plan went on to the catalogue with no survey of the group).
    @Test
    void theSurveyStateThePlanReadsSaysACensusHoldsTheSurveyBack() {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("feed", "ACME");
        result.put("streams_read", List.of());
        result.put(SurveyDoc.CENSUS, Map.of("field", "src", "complete", false));
        final String text = SurveyDoc.render(SurveyDoc.merge(null, result, Map.of(), 2, "2026-12-04T00:00:00Z"));
        final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
        Mockito.when(documentAccess.read(new DocRef(DocumentationDoc.TYPE, "s1"), DocumentationDoc.class))
                .thenReturn(Optional.of(DocumentationDoc.builder().uuid("s1").name("ACME" + StroomBuildFacts.SURVEY)
                        .data(text).build()));
        final StroomBuildFacts facts = new StroomBuildFacts(null, null, documentAccess,
                Mockito.mock(StreamReader.class), null, null, null, null, null, null, null, null, null);

        assertThat(SourceTypeCensus.holdsSurveyBack(facts.surveyState(List.of(Map.of("uuid", "s1")))
                .orElseThrow())).isTrue();
    }

    @Test
    void theSurveyStateThePlanReadsPicksItsStreamsWithinTheInjectedBudget() {
        final Map<String, Map<String, Object>> shapes = new LinkedHashMap<>();
        for (int i = 0; i < 30; i++) {
            shapes.put("json:kind" + i, new LinkedHashMap<>(Map.of("signature", "json:kind" + i, "count", 1,
                    "streams", List.of(100L + i), "examples", List.of(Map.of("text", "{}", "location",
                            Map.of("stream", 100 + i, "part", 0, "record", 0))))));
        }
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("feed", "ACME");
        result.put("format", "json lines");
        result.put("streams_read", List.of(100));
        result.put("saturated", true);
        result.put("records_read", 30);
        result.put("new_shapes", 30);
        final String text = SurveyDoc.render(SurveyDoc.merge(null, result, shapes, 30, "2026-12-04T00:00:00Z"));
        final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
        Mockito.when(documentAccess.read(new DocRef(DocumentationDoc.TYPE, "s1"), DocumentationDoc.class))
                .thenReturn(Optional.of(DocumentationDoc.builder().uuid("s1").name("ACME" + StroomBuildFacts.SURVEY)
                        .data(text).build()));
        final SampleStreamTexts texts = Mockito.mock(SampleStreamTexts.class);
        Mockito.when(texts.costs()).thenReturn(costs(10, 30));
        final StroomBuildFacts facts = new StroomBuildFacts(null, null, documentAccess,
                Mockito.mock(StreamReader.class), null, null, null, null, null, null, null, null, null);
        final List<Map<String, Object>> surveys = List.of(Map.of("uuid", "s1"));

        // Without the budget (tests that make the facts themselves): the whole cover.
        assertThat(JsonValues.listOrEmpty(facts.surveyState(surveys).orElseThrow().get("streams"))).hasSize(30);

        facts.setSampleStreamTexts(() -> texts);
        assertThat(JsonValues.listOrEmpty(facts.surveyState(surveys).orElseThrow().get("streams")))
                .containsExactly(100L, 101L, 102L);
    }

    @Test
    void theSourceFeedsOfABuildWhoseDocsAreNoCopiesAreFound() {
        // Seen in an integration test: every upload_sample to a build's feed failed, as no doc in the build was a
        // working copy or a version, and requireNonNullElse refused the two nulls.
        final BuildRecords buildRecords = Mockito.mock(BuildRecords.class);
        Mockito.when(buildRecords.load("b")).thenReturn(Map.of("docs", Map.of(),
                BuildRecords.SOURCE_FEEDS, List.of("UPSTREAM", "ACME")));
        final ProcessorFilterAccess processorFilterAccess = Mockito.mock(ProcessorFilterAccess.class);
        final StroomBuildFacts facts = new StroomBuildFacts(null, buildRecords, null, null, null, null, null, null,
                processorFilterAccess, null, null, null, null);

        final List<String> feeds = facts.sourceFeeds("b", List.of(
                Map.of("type", FeedDoc.TYPE, "name", "ACME", "uuid", "f"),
                Map.of("type", PipelineDoc.TYPE, "name", "ACME-Events", "uuid", "p")));

        // The build's own feed isn't a source of it.
        assertThat(feeds).containsExactly("UPSTREAM");
        Mockito.verifyNoInteractions(processorFilterAccess);
    }

    @Test
    void theFeedsABuildIsForAreThoseItNamesNotEveryFeedItsPredecessorReads() {
        // Decided by the user (2026-11-25): a new version of a translation serving ACME-A and ACME-B, built for
        // ACME-A, moves only ACME-A; ACME-B stays with the earlier version.
        final BuildRecords buildRecords = Mockito.mock(BuildRecords.class);
        Mockito.when(buildRecords.load("b")).thenReturn(Map.of("docs", Map.of(),
                BuildRecords.SOURCE_FEEDS, List.of("acme-a")));
        final ProcessorFilterAccess processorFilterAccess = Mockito.mock(ProcessorFilterAccess.class);
        final ProcessorFilter reading = ProcessorFilter.builder().id(3).pipelineUuid("v1")
                .queryData(QueryData.builder().expression(ExpressionOperator.builder()
                        .addTextTerm(MetaFields.FEED, Condition.EQUALS, "ACME-A,ACME-B")
                        .build()).build())
                .build();
        Mockito.when(processorFilterAccess.filtersOf(Mockito.any())).thenReturn(
                new ProcessorFilterAccess.Filters(List.of(reading), null));
        final PipelineFeeds pipelineFeeds = new PipelineFeeds(processorFilterAccess, null, null);
        final StroomBuildFacts facts = new StroomBuildFacts(null, buildRecords, null, null, null, null, null, null,
                processorFilterAccess, null, pipelineFeeds, null, null);
        final List<Map<String, Object>> docs = List.of(versionOf("v1"));

        assertThat(facts.sourceFeeds("b", docs)).containsExactly("acme-a", "ACME-A", "ACME-B");
        // Each once, as first spelt.
        assertThat(facts.buildSourceFeeds("b", docs)).containsExactly("acme-a");

        // Surveyed, a feed is the build's too.
        final List<Map<String, Object>> surveyed = List.of(versionOf("v1"), Map.of("type", DocumentationDoc.TYPE,
                "name", "ACME-B" + StroomBuildFacts.SURVEY, "uuid", "s"));
        assertThat(facts.buildSourceFeeds("b", surveyed)).containsExactly("acme-a", "ACME-B");

        // A build naming no feed is for every feed its predecessor reads, as before.
        Mockito.when(buildRecords.load("b")).thenReturn(Map.of("docs", Map.of()));
        assertThat(facts.buildSourceFeeds("b", docs)).containsExactly("ACME-A", "ACME-B");
    }

    // A pipeline of the build that is a new version of another.
    private static Map<String, Object> versionOf(final String before) {
        final Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("type", PipelineDoc.TYPE);
        doc.put("name", "ACME-V1.1-Events");
        doc.put("uuid", "v2");
        doc.put("version_of", before);
        return doc;
    }

    @Test
    void theEventsStreamsTheBuildUsesAreThoseItsCurrentTranslationMadeFromRawStreamsStillThere() {
        // Seen in testing: a build's documentation step named the Events of an earlier run, whose raw stream had
        // been deleted; and a test feed collects the Events of every run, older code's too.
        final BuildWorld world = new BuildWorld();
        final DocRef xslt = new DocRef(XsltDoc.TYPE, "x1", "ACME-Translation");
        PipelineLayers.given(world.pipelineService, "events", PipelineLayers.of(PipelineLayers.layer("events")
                .chain("Source", "Source", "dsParser", "DSParser", "translationFilter", "XSLTFilter",
                        "streamAppender", "StreamAppender")
                .property("translationFilter", "xslt", xslt)
                .property("streamAppender", "streamType", "Events")));
        final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
        Mockito.when(documentAccess.read(xslt, XsltDoc.class)).thenReturn(Optional.of(XsltDoc.builder()
                .uuid("x1").name("ACME-Translation").updateTimeMs(5_000L).build()));
        final StreamReader streamReader = Mockito.mock(StreamReader.class);
        Mockito.when(streamReader.meta(1L)).thenReturn(raw(1, Status.DELETED));
        Mockito.when(streamReader.meta(2L)).thenReturn(raw(2, Status.UNLOCKED));
        Mockito.when(streamReader.find(Mockito.any(), Mockito.anyInt(), Mockito.anyBoolean()))
                .thenReturn(new ResultPage<>(List.of(
                        events(13, 2, "events", 6_000), events(12, 2, "events", 4_000),
                        events(11, 2, "other", 9_000), events(10, 1, "events", 9_000))));
        final StroomBuildFacts facts = new StroomBuildFacts(null, null, documentAccess, streamReader,
                world.pipelineShapes, null, null, null, null, null, null, null, null);

        final BuildFacts.EventsStreams found = facts.eventsStreams(Map.of("name", "ACME-TEST"), List.of("events"));

        // 10 from a deleted raw stream, 11 by another pipeline, 12 before the XSLT was last saved.
        assertThat(found.current()).containsExactly(13L);
        assertThat(found.leftOut()).containsExactly(12L, 11L, 10L);
        // None by the build's pipelines: every one from a raw stream still there.
        assertThat(facts.eventsStreams(Map.of("name", "ACME-TEST"), List.of()).current())
                .containsExactly(13L, 12L, 11L);
    }

    @Test
    void eventsMadeBeforeAnyCodeChangeAreNotCurrentAndTheirRawStreamsAreToReprocess() {
        // Seen in eval 142: the TextConverter changed after processing, the XSLT not; the old Events were taken as
        // current (only the XSLT's save was compared, and with none since, every Events of the build's pipeline
        // was used), so check_events and the documentation went on over what the old code wrote.
        final BuildWorld world = new BuildWorld();
        final DocRef xslt = new DocRef(XsltDoc.TYPE, "x1", "ACME-Translation");
        final DocRef converter = new DocRef(TextConverterDoc.TYPE, "tc1", "ACME-CSV");
        PipelineLayers.given(world.pipelineService, "events", PipelineLayers.of(PipelineLayers.layer("events")
                .chain("Source", "Source", "dsParser", "DSParser", "translationFilter", "XSLTFilter",
                        "streamAppender", "StreamAppender")
                .property("dsParser", "textConverter", converter)
                .property("translationFilter", "xslt", xslt)
                .property("streamAppender", "streamType", "Events")));
        final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
        Mockito.when(documentAccess.read(Mockito.any(DocRef.class), Mockito.eq(PipelineDoc.class)))
                .thenReturn(Optional.empty());
        Mockito.when(documentAccess.read(xslt, XsltDoc.class)).thenReturn(Optional.of(XsltDoc.builder()
                .uuid("x1").name("ACME-Translation").updateTimeMs(1_000L).build()));
        Mockito.when(documentAccess.read(converter, TextConverterDoc.class)).thenReturn(Optional.of(
                TextConverterDoc.builder()
                .uuid("tc1").name("ACME-CSV").updateTimeMs(8_000L).build()));
        final StreamReader streamReader = Mockito.mock(StreamReader.class);
        Mockito.when(streamReader.meta(Mockito.anyLong())).thenAnswer(inv -> raw(inv.getArgument(0),
                Status.UNLOCKED));
        Mockito.when(streamReader.find(Mockito.any(), Mockito.anyInt(), Mockito.anyBoolean()))
                .thenReturn(new ResultPage<>(List.of(events(13, 2, "events", 6_000), events(12, 3, "events",
                        5_000))));
        final StroomBuildFacts facts = new StroomBuildFacts(null, null, documentAccess, streamReader,
                world.pipelineShapes, null, null, null, null, null, null, null, null);

        final BuildFacts.EventsStreams found = facts.eventsStreams(Map.of("name", "ACME-TEST"), List.of("events"));

        assertThat(found.current()).isEmpty();
        assertThat(found.leftOut()).containsExactly(13L, 12L);
        assertThat(found.staleRaw()).containsExactly(2L, 3L);

        // One raw stream made anew since: its Events current, the other still to reprocess.
        Mockito.when(streamReader.find(Mockito.any(), Mockito.anyInt(), Mockito.anyBoolean()))
                .thenReturn(new ResultPage<>(List.of(events(14, 2, "events", 9_000), events(12, 3, "events",
                        5_000))));
        final BuildFacts.EventsStreams partly = facts.eventsStreams(Map.of("name", "ACME-TEST"),
                List.of("events"));
        assertThat(partly.current()).containsExactly(14L);
        assertThat(partly.staleRaw()).containsExactly(3L);
    }

    @Test
    void eventsOfTheOldCodePastTheNewestFiftyAreStillToReprocess() {
        // Found in a review (L-05, 2026-12-02): the translation's code changed at 2,000. Ten raw streams were
        // processed before it (old Events 101-110); a feed filter then processed 50 newly arrived raw streams with
        // the new code (Events 111-160). Only the feed's newest 50 Events streams were read, so the old ones were
        // missed: no raw stream to reprocess, and the plan's processing done. Now counted by their own query.
        final BuildWorld world = new BuildWorld();
        final EventsWorld events = new EventsWorld(world);
        for (long id = 101; id <= 110; id++) {
            events.add(id, id - 100, "ev", 1_000L);
        }
        for (long id = 111; id <= 160; id++) {
            events.add(id, id - 100, "ev", 2_500L + id);
        }
        // Past the newest too: another pipeline's old Events, and old Events from a raw stream since deleted.
        events.add(90, 95, "other", 900L);
        events.add(91, 96, "ev", 900L);
        Mockito.when(events.streamReader.meta(96L)).thenReturn(raw(96, Status.DELETED));

        final BuildFacts.EventsStreams found = events.facts().eventsStreams(Map.of("name", "ACME"), List.of("ev"));

        assertThat(found.staleRaw()).as("raw streams 1-10, whose Events the old code wrote")
                .containsExactlyInAnyOrder(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L);
        assertThat(found.current()).hasSize(50);
        // Their own query: Events of the pipeline, made before its code changed, as many as OLD_EVENTS.
        assertThat(events.asked).anySatisfy(asked -> assertThat(asked.limit()).isEqualTo(StroomBuildFacts.OLD_EVENTS));
    }

    @Test
    void noOldEventsLeftOnceReprocessedOrBeforeAnyCodeChangeIsKnown() {
        // Reprocessed, the old Events are marked deleted (Stroom supersedes them): none left to reprocess.
        final BuildWorld world = new BuildWorld();
        final EventsWorld events = new EventsWorld(world);
        for (long id = 111; id <= 170; id++) {
            events.add(id, id - 100, "ev", 2_500L + id);
        }
        events.add(101, 1, "ev", 1_000L);
        events.status(101, Status.DELETED);

        assertThat(events.facts().eventsStreams(Map.of("name", "ACME"), List.of("ev")).staleRaw()).isEmpty();
    }


    @Test
    void theFieldsProcessingReportedAsReadByNoRuleAreThoseTheXsltDoesNotNameNow() throws IOException {
        // Asked for by the user: a build doesn't go on with fields silently unmapped. Found from the Events streams'
        // parents, so a build working from an existing feed is covered too.
        final BuildWorld world = new BuildWorld();
        final DocRef xslt = new DocRef(XsltDoc.TYPE, "x1", "ACME-Translation");
        PipelineLayers.given(world.pipelineService, "events", PipelineLayers.of(PipelineLayers.layer("events")
                .chain("Source", "Source", "dsParser", "DSParser", "translationFilter", "XSLTFilter")
                .property("translationFilter", "xslt", xslt)));
        final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
        // The XSLT reads size now (mapped since), not dlp_policy.
        Mockito.when(documentAccess.read(xslt, XsltDoc.class)).thenReturn(Optional.of(XsltDoc.builder()
                .uuid("x1").name("ACME-Translation").data("<xsl:value-of select=\"data[@name='size']/@value\"/>")
                .build()));
        final StreamReader streamReader = Mockito.mock(StreamReader.class);
        Mockito.when(streamReader.meta(9L)).thenReturn(Meta.builder().id(9L).typeName("Events").parentDataId(7L)
                .build());
        Mockito.when(streamReader.find(Mockito.any(), Mockito.anyInt(), Mockito.anyBoolean()))
                .thenReturn(new ResultPage<>(List.of(
                        new MetaRow(Meta.builder().id(12L).typeName("Error").parentDataId(7L).pipelineUuid("events")
                                .build(), null, Map.of()),
                        new MetaRow(Meta.builder().id(13L).typeName("Error").parentDataId(7L).pipelineUuid("other")
                                .build(), null, Map.of()))));
        Mockito.when(streamReader.errorStreamText(Mockito.eq(12L), Mockito.anyInt())).thenReturn(new RawText(
                "WARN:translationFilter: Log - No rule reads field dlp_policy (map it, or list it in ignored_fields "
                + "to leave it out)\nWARN:translationFilter: Log - No rule reads field size (map it, ...)\n", false));
        Mockito.when(streamReader.errorStreamText(Mockito.eq(13L), Mockito.anyInt())).thenReturn(new RawText(
                "WARN: Log - No rule reads field other_pipelines (map it, ...)\n", false));
        final StroomBuildFacts facts = new StroomBuildFacts(null, null, documentAccess, streamReader,
                world.pipelineShapes, null, null, null, null, null, null, null, null);

        assertThat(facts.unmappedFields(List.of(9L), List.of("events")))
                .isEqualTo(Map.of("dlp_policy", List.of(7L)));
        assertThat(facts.unmappedFields(List.of(), List.of("events"))).isEmpty();
    }

    // Decided by the user (2026-12-04): the build's processing waits for its sample read as sampled.
    @Test
    void theBuildsSampleIsReadAsSampledOnceEveryOneOfItsStreamsIsRead() {
        final BuildWorld world = new BuildWorld();
        final Map<String, Object> sample = new LinkedHashMap<>();
        sample.put(SurveySamples.KIND, SurveySamples.STREAMS);
        sample.put(SurveySamples.SAID, "3 streams spread over the feed's life");
        sample.put(SurveySamples.IDS, List.of(1, 2, 3));
        world.records().rememberSurveySample("acme-v1", "ACME", sample);
        final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
        final Map<String, Object> state = new LinkedHashMap<>();
        state.put("feed", "ACME");
        state.put("streams_read", List.of(1, 2));
        state.put("surveys", List.of());
        state.put("shapes", Map.of());
        Mockito.when(documentAccess.read(new DocRef(DocumentationDoc.TYPE, "s"), DocumentationDoc.class))
                .thenAnswer(read -> Optional.of(DocumentationDoc.builder().uuid("s").name("ACME - Survey")
                        .data(SurveyDoc.render(state)).build()));
        final StreamReader streamReader = Mockito.mock(StreamReader.class);
        Mockito.when(streamReader.find(Mockito.any(), Mockito.anyInt(), Mockito.anyBoolean()))
                .thenReturn(new ResultPage<>(List.of(new MetaRow(raw(1, Status.UNLOCKED), null, Map.of()),
                        new MetaRow(raw(2, Status.UNLOCKED), null, Map.of()),
                        new MetaRow(raw(3, Status.UNLOCKED), null, Map.of()))));
        final StroomBuildFacts facts = new StroomBuildFacts(null, world.records(), documentAccess, streamReader,
                null, null, null, null, null, null, null, null, null);
        final List<Map<String, Object>> surveys = List.of(Map.of("type", DocumentationDoc.TYPE, "uuid", "s",
                "name", "ACME - Survey"));

        final SampleGate.Verdict notYet = facts.sampleVerdict("acme-v1", List.of("ACME"), surveys);

        assertThat(notYet.open()).isFalse();
        assertThat(notYet.read()).containsExactly(1L, 2L);
        assertThat(notYet.why()).contains("feed ACME: 2 of the 3 stream(s) of the build's sample", "1 left: [3]",
                "accept_as_is=true");

        state.put("streams_read", List.of(1, 2, 3));

        assertThat(facts.sampleVerdict("acme-v1", List.of("ACME"), surveys).open()).isTrue();
        // A feed's survey with no sample (begun before samples were kept): asked for one.
        assertThat(facts.sampleVerdict("acme-v1", List.of("OTHER"), surveys).why()).contains("feed OTHER isn't "
                                                                                       + "surveyed yet");
        final StroomBuildFacts noSample = new StroomBuildFacts(null, new BuildWorld().records(), documentAccess,
                streamReader, null, null, null, null, null, null, null, null, null);
        assertThat(noSample.sampleVerdict("acme-v1", List.of("ACME"), surveys).why())
                .contains("has no sample (it began before builds kept one)", "asks the user for one in a form");
    }

    private static Meta raw(final long id, final Status status) {
        return Meta.builder().id(id).feedName("ACME").typeName("Raw Events").status(status).createMs(1_000L).build();
    }

    private static MetaRow events(final long id, final long parent, final String pipeline, final long createMs) {
        return new MetaRow(Meta.builder().id(id).feedName("ACME-TEST").typeName("Events").status(Status.UNLOCKED)
                .parentDataId(parent).pipelineUuid(pipeline).createMs(createMs).build(), null, Map.of());
    }

    @Test
    void thePipelinesTranslatingAFeedAreThoseOfItsReadersThatTranslate() {
        // Seen: TWITTER's raw data was read by an archiving pipeline and by Twitter-Events; the archiver came first,
        // so the plan offered it as the pipeline a new version follows.
        final BuildWorld world = new BuildWorld();
        PipelineLayers.given(world.pipelineService, "archive", PipelineLayers.of(PipelineLayers.layer("archive")
                .chain("Source", "Source", "xmlParser", "XMLParser", "writer", "XMLWriter",
                        "rollingFileAppender", "RollingFileAppender")));
        PipelineLayers.given(world.pipelineService, "events", PipelineLayers.of(PipelineLayers.layer("events")
                .chain("Source", "Source", "xmlParser", "XMLParser", "translationFilter", "XSLTFilter",
                        "streamAppender", "StreamAppender")
                .property("streamAppender", "streamType", "Events")));
        final ProcessorFilters processorFilters = Mockito.mock(ProcessorFilters.class);
        Mockito.when(processorFilters.pipelinesReading("TWITTER")).thenReturn(List.of(
                reader("archive", "Twitter-RollingFileAppender"), reader("events", "Twitter-Events")));
        final StroomBuildFacts facts = new StroomBuildFacts(null, null, null, null, world.pipelineShapes, null,
                null, null, null, processorFilters, null, null, null);

        assertThat(facts.translating(List.of("TWITTER")))
                .containsExactly(Map.of("name", "Twitter-Events", "uuid", "events", "feeds", List.of("TWITTER")));

        // None of them seen to translate (one Stroom can't load, here): every reader is given.
        Mockito.when(processorFilters.pipelinesReading("OTHER")).thenReturn(List.of(
                reader("archive", "Twitter-RollingFileAppender"), reader("missing", "Unloadable")));
        assertThat(facts.translating(List.of("OTHER")))
                .extracting(pipeline -> pipeline.get("uuid"))
                .containsExactly("archive", "missing");
    }

    @Test
    void everyFeedIsCheckedForATranslationEachPipelineWithTheFeedsItReads() {
        // The many-feeds audit (2026-11-25): only the first 3 feeds were checked.
        final BuildWorld world = new BuildWorld();
        PipelineLayers.given(world.pipelineService, "events", PipelineLayers.of(PipelineLayers.layer("events")
                .chain("Source", "Source", "xmlParser", "XMLParser", "translationFilter", "XSLTFilter",
                        "streamAppender", "StreamAppender")
                .property("streamAppender", "streamType", "Events")));
        final ProcessorFilters processorFilters = Mockito.mock(ProcessorFilters.class);
        Mockito.when(processorFilters.pipelinesReading(Mockito.anyString())).thenReturn(List.of());
        Mockito.when(processorFilters.pipelinesReading("F2")).thenReturn(List.of(reader("events", "Events")));
        Mockito.when(processorFilters.pipelinesReading("F4")).thenReturn(List.of(reader("events", "Events")));
        final StroomBuildFacts facts = new StroomBuildFacts(null, null, null, null, world.pipelineShapes, null,
                null, null, null, processorFilters, null, null, null);

        assertThat(facts.translating(List.of("F1", "F2", "F3", "F4")))
                .containsExactly(Map.of("name", "Events", "uuid", "events", "feeds", List.of("F2", "F4")));
    }

    @Test
    void aSurveysStateIsReadFromItsFence() {
        assertThat(StroomBuildFacts.readState("# ACME - Survey\n\n```json survey-state\n{\"saturated\": true}\n```\n"))
                .contains(Map.of("saturated", true));
        assertThat(StroomBuildFacts.readState("no state")).isEmpty();
        assertThat(StroomBuildFacts.readState("```json survey-state\n[1]\n```")).isEmpty();
    }

    @Test
    void jsonIsWrittenInTheStoredForm() {
        // json.dumps(['create_feed', {'feed name': 'A', 'n': [1, True, None]}], sort_keys=True)
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put("n", Arrays.asList(1, true, null));
        details.put("feed name", "A");
        assertThat(ToolJson.dumpsSortedKeys(List.of("create_feed", details)))
                .isEqualTo("[\"create_feed\", {\"feed name\": \"A\", \"n\": [1, true, null]}]");
        // json.dumps({'copy_of': 'prod-é', 'verified': []}, indent=1, sort_keys=True)
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("verified", List.of());
        entry.put("copy_of", "prod-é");
        assertThat(ToolJson.dumpsSortedKeys(entry, 1))
                .isEqualTo("{\n \"copy_of\": \"prod-\\u00e9\",\n \"verified\": []\n}");
    }

    private static Map<String, Object> reader(final String uuid, final String name) {
        final Map<String, Object> reader = new LinkedHashMap<>();
        reader.put("uuid", uuid);
        reader.put("name", name);
        reader.put("reads_events", false);
        return reader;
    }

    // A survey state of shapes, each held by a stream of its own (100 + i).
    private static Map<String, Object> coverState(final int shapes) {
        final Map<String, Object> kept = new LinkedHashMap<>();
        final List<Long> streams = new ArrayList<>();
        for (int i = 0; i < shapes; i++) {
            streams.add(100L + i);
            kept.put("s" + i, Map.of("count", 1, Shapes.LOCATIONS, List.of(Map.of("stream", 100L + i, "part", 0,
                    "record", 0)), "examples", List.of(Map.of("text", "{\"n\": " + i + "}", "location",
                    Map.of("stream", 100L + i, "part", 0, "record", 0)))));
        }
        final Map<String, Object> state = new LinkedHashMap<>();
        state.put("feed", "ACME");
        state.put("saturated", true);
        state.put("format", "json lines");
        state.put("streams_read", streams);
        state.put("shapes", kept);
        return state;
    }

    // Each stream costing the same; the budget in characters.
    private static SampleCover.Costs costs(final long each, final long budget) {
        return new SampleCover.Costs() {
            @Override
            public long cost(final long streamId) {
                return each;
            }

            @Override
            public long budget() {
                return budget;
            }
        };
    }

    private static Map<String, Object> state(final boolean saturated,
                                             final String format,
                                             final int stream,
                                             final int examples) {
        final List<Map<String, Object>> list = new ArrayList<>();
        for (int i = 0; i < examples; i++) {
            list.add(Map.of("text", "{\"n\": " + i + "}", "location", Map.of("stream", stream, "part", 0,
                    "record", i)));
        }
        final Map<String, Object> state = new LinkedHashMap<>();
        state.put("saturated", saturated);
        state.put("format", format);
        state.put("shapes", Map.of("a", Map.of("examples", list)));
        return state;
    }


    // --------------------------------------------------------------------------------


    // A feed's Events streams of a build's events pipeline, ev, whose code last changed at 2,000, found as Stroom's
    // meta search finds them: newest (highest id) first, cut to the page size asked for.
    private static final class EventsWorld {

        private final BuildWorld world;
        private final StreamReader streamReader = Mockito.mock(StreamReader.class);
        private final DocFinder docFinder = Mockito.mock(DocFinder.class);
        private final Map<Long, Meta> metas = new LinkedHashMap<>();
        private final List<Asked> asked = new ArrayList<>();

        EventsWorld(final BuildWorld world) {
            this.world = world;
            final DocRef xslt = new DocRef(XsltDoc.TYPE, "x", "ACME-Translation");
            final DocRef converter = new DocRef(TextConverterDoc.TYPE, "tc", "ACME-CSV");
            PipelineLayers.given(world.pipelineService, "ev", PipelineLayers.of(PipelineLayers.layer("ev")
                    .chain("dsParser", "DSParser", "translationFilter", "XSLTFilter")
                    .property("dsParser", "textConverter", converter)
                    .property("translationFilter", "xslt", xslt)));
            world.inBuild("acme-v1", PipelineDoc.TYPE, "ACME-Events", "ev");
            world.docs.put("ev", PipelineDoc.builder().uuid("ev").name("ACME-Events").updateTimeMs(1_000L).build());
            world.docs.put("x", XsltDoc.builder().uuid("x").name(xslt.getName()).data("<xsl:stylesheet/>")
                    .updateTimeMs(2_000L).build());
            world.docs.put("tc", TextConverterDoc.builder().uuid("tc").name(converter.getName())
                    .updateTimeMs(1_500L).build());
            Mockito.when(streamReader.meta(Mockito.anyLong())).thenAnswer(inv -> {
                final long id = inv.getArgument(0);
                return metas.getOrDefault(id, raw(id, Status.UNLOCKED));
            });
            Mockito.when(streamReader.find(Mockito.any(), Mockito.anyInt(), Mockito.anyBoolean())).thenAnswer(inv -> {
                final int limit = inv.getArgument(1);
                asked.add(new Asked(inv.getArgument(0), limit));
                return new ResultPage<>(metas.values().stream()
                        .filter(meta -> "Events".equals(meta.getTypeName()))
                        .sorted(Comparator.comparingLong(Meta::getId).reversed())
                        .limit(limit)
                        .map(meta -> new MetaRow(meta, null, Map.of()))
                        .toList());
            });
        }

        void add(final long id, final long parent, final String pipeline, final long createMs) {
            metas.put(id, Meta.builder().id(id).feedName("ACME").typeName("Events").parentDataId(parent)
                    .pipelineUuid(pipeline).status(Status.UNLOCKED).createMs(createMs).build());
        }

        void status(final long id, final Status status) {
            metas.put(id, metas.get(id).copy().status(status).build());
        }

        StroomBuildFacts facts() {
            final StroomBuildFacts facts = new StroomBuildFacts(null, null, world.documentAccess, streamReader,
                    world.pipelineShapes, null, null, null, null, null, null, null, null);
            facts.setFreshness(new EventsFreshness(world.pipelineShapes, world.documentAccess, () -> docFinder,
                    world::guard, () -> streamReader, world::records));
            return facts;
        }
    }

    // A meta search asked for, and its page size.
    private record Asked(ExpressionOperator expression, int limit) {

    }
}
