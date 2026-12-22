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

import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolRefusal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// The plan for a build on data already in Stroom: an existing feed's records, a production pipeline's new version
/// or working copy. `next` must not say create_feed and upload_sample whatever the build is, or the agent uploads a
/// workspace file though the user chose production streams, and makes a new feed to build an indexing pipeline's
/// next version.
class TestBuildPlanOnExistingData {

    private final FakeBuildFacts facts = new FakeBuildFacts();
    private final BuildPlan plan = new BuildPlan(facts, new BuildWorld().guard(),
            new Consent(() -> Mockito.mock(AiAuditLog.class)), new BuildMemory());

    @Test
    void anExistingFeedNeedsNoFeedOrUploadBeforeAnyPipeline() {
        facts.sources = List.of("ACME");
        final Map<String, Object> result = status();
        assertThat(next(result).get("step")).isEqualTo("existing data");
        assertThat(result.get("works_from")).isEqualTo(List.of("ACME"));
        assertThat(next(result).get("call")).isEqualTo(Map.of("tool", "stream_meta", "arguments",
                Map.of("feeds", List.of("ACME"))));
        assertThat(String.valueOf(next(result).get("then"))).contains("create no feed and upload nothing");
        assertThat(state(result, "feed")).isEqualTo("not needed");
        assertThat(state(result, "samples")).isEqualTo("not needed");
    }

    @Test
    void aSurveyedFeedGoesOnToTheTranslationNotAFeed() {
        facts.docs = List.of(FakeBuildFacts.doc("Documentation", "s", "ACME - Survey"));
        facts.sources = List.of("ACME");
        final Map<String, Object> result = status();
        assertThat(next(result).get("step")).isEqualTo("translation");
        // Processed where it is, into a test feed the server makes; then indexed, as a new source is.
        assertThat(state(result, "processed")).isEqualTo("to do");
        assertThat(state(result, "index")).isEqualTo("to do");
    }

    @Test
    void aNewVersionOfAnEventsPipelineStepsProductionRecords() {
        facts.docs = List.of(FakeBuildFacts.doc("Pipeline", "ev2", "ACME-V1.1-Events", "version_of", "prod-ev"),
                FakeBuildFacts.doc("XSLT", "x2", "ACME-V1.1-Events"));
        facts.sources = List.of("ACME");
        facts.stages = Map.of("ev2", "translation");
        facts.mappings = Map.of("x2", FakeBuildFacts.kept("translation", Map.of()));
        final Map<String, Object> result = status();
        assertThat(next(result).get("step")).isEqualTo("stepped");
        assertThat(call(result).get("tool")).isEqualTo("step_sample");
        assertThat(arguments(result).get("stream_ids"))
                .isEqualTo("<recent raw streams of ACME (stream_meta feeds=['ACME'])>");
        // Stepped clean: documented next, then promotion; nothing about processing a feed of its own or indexing.
        facts.stepped = true;
        final Map<String, Object> done = status();
        assertThat(next(done).get("step")).isEqualTo("documented");
        assertThat(state(done, "index_documented")).isEqualTo("not needed");
    }

    // The vendor documentation the user gave, which the new event types rest on, may not have been kept; promotion
    // waits for it, and the plan's promotion step says so first.
    @Test
    void thePromotionStepSaysWhatPromotionWaitsFor() {
        facts.docs = List.of(FakeBuildFacts.doc("Pipeline", "wc", "ACME-V1.0-Events copy", "working_copy_of",
                        "prod-ev"), FakeBuildFacts.doc("XSLT", "x", "X"),
                FakeBuildFacts.doc("Documentation", "d", "ACME-V1.0-Events"));
        facts.names = Map.of("prod-ev", "ACME-V1.0-Events");
        facts.stages = Map.of("wc", "translation");
        facts.stepped = true;
        final String warning = "Pipeline 'ACME-V1.0-Events copy': a warning promotion shows, not one it waits for";
        final String notKept = "Source notes 'ACME - Source notes': event type(s) Authenticate-ForcedLogoff rest on "
                               + "vendor documentation ... record_source_notes ..." + BuildChecks.BLOCKS;
        facts.checks = List.of(warning, notKept);

        final Map<String, Object> result = status();

        assertThat(next(result).get("step")).isEqualTo("promoted");
        assertThat(next(result).get(BuildPlan.PROMOTION_WAITS_FOR)).isEqualTo(List.of(notKept));
        assertThat(result.get("before_promotion")).isEqualTo(List.of(warning, notKept));
        // Nothing it waits for: not said.
        facts.checks = List.of(warning);
        assertThat(next(status()).containsKey(BuildPlan.PROMOTION_WAITS_FOR)).isFalse();
    }

    @Test
    void aWorkingCopyIsDocumentedUnderTheProductionPipelinesName() {
        facts.docs = List.of(FakeBuildFacts.doc("Pipeline", "wc", "ACME-V1.0-Events copy", "working_copy_of",
                        "prod-ev"), FakeBuildFacts.doc("XSLT", "x", "X"),
                FakeBuildFacts.doc("Documentation", "d", "ACME-V1.0-Events"));
        facts.names = Map.of("prod-ev", "ACME-V1.0-Events");
        facts.stages = Map.of("wc", "translation");
        facts.stepped = true;
        assertThat(next(status()).get("step")).isEqualTo("promoted");
    }

    @Test
    void aNewIndexingVersionNeedsNoFeedAndNoEventsPipeline() {
        facts.docs = List.of(FakeBuildFacts.doc("Pipeline", "ix2", "ACME-Indexing-v2", "version_of", "ix1"),
                FakeBuildFacts.doc("XSLT", "ix2-x", "ACME-v2-XSLT"));
        facts.stages = Map.of("ix2", "indexing");
        facts.mappings = Map.of("ix2-x", FakeBuildFacts.kept("index", Map.of()));
        facts.stepped = true;
        final Map<String, Object> result = status();
        assertThat(state(result, "feed")).isEqualTo("not needed");
        assertThat(state(result, "translation")).isEqualTo("not needed");
        assertThat(state(result, "documented")).isEqualTo("not needed");
        assertThat(state(result, "index")).isEqualTo("done");
        assertThat(next(result).get("step")).isEqualTo("indexed");
        assertThat(call(result).get("tool")).isEqualTo("create_processor_filter");
        assertThat(String.valueOf(arguments(result).get("stream_ids"))).startsWith("<recent Events streams from");
    }

    @Test
    void aTestFeedInSuchABuildBringsProcessingBack() {
        facts.docs = List.of(FakeBuildFacts.doc("Feed", "f", "ACME-COPY"),
                FakeBuildFacts.doc("Pipeline", "ev2", "ACME-V1.1-Events", "version_of", "prod-ev"),
                FakeBuildFacts.doc("XSLT", "x2", "X"));
        facts.sources = List.of("ACME");
        facts.stages = Map.of("ev2", "translation");
        facts.mappings = Map.of("x2", FakeBuildFacts.kept("translation", Map.of()));
        facts.stepped = true;
        facts.ownRaw = List.of(7L);
        assertThat(next(status()).get("step")).isEqualTo("processed");
    }

    @Test
    void aNewSourceStillStartsWithItsFeed() {
        assertThat(next(status()).get("step")).isEqualTo("feed");
    }

    @Test
    void anOnboardedExistingFeedGoesOnToIndexingAfterItsDocumentation() {
        // The user asked for an index: after the events pipeline's documentation, and again after save_xslt
        // index_plan=, next mustn't say "step 9 of 9, promoted", as it would were a build on an existing feed to count
        // indexing only once it held an index doc or an indexing pipeline.
        final List<Map<String, Object>> docs = List.of(FakeBuildFacts.doc("Documentation", "s", "ACME - Survey"),
                FakeBuildFacts.doc("Pipeline", "ev", "ACME-Events"), FakeBuildFacts.doc("XSLT", "x", "ACME-Events"),
                FakeBuildFacts.doc("Documentation", "d", "ACME-Events"));
        facts.docs = docs;
        facts.sources = List.of("ACME");
        facts.stages = Map.of("ev", "translation");
        facts.stepped = true;
        facts.survey = survey(true, null, List.of(5L), null, null);
        facts.mappings = Map.of("x", FakeBuildFacts.kept("translation", Map.of()));
        final Map<String, Object> result = status();
        for (final String step : List.of("index", "indexing_pipeline", "indexed", "index_documented")) {
            assertThat(state(result, step)).as(step).isEqualTo("to do");
        }
        // Until the backend is known to be Elasticsearch.
        assertThat(state(result, "index_template")).isEqualTo("not needed");
        assertThat(String.valueOf(next(result).get("progress"))).startsWith("step 7 of 15, processed");
        final List<Map<String, Object>> withPlan = new ArrayList<>(docs);
        withPlan.add(FakeBuildFacts.doc("XSLT", "ixx", "ACME - Indexing"));
        facts.docs = withPlan;
        facts.mappings = Map.of("x", FakeBuildFacts.kept("translation", Map.of()),
                "ixx", FakeBuildFacts.kept("index", Map.of()));
        assertThat(state(status(), "index")).isEqualTo("to do");
    }

    @Test
    void indexingAnExistingFeedsEventsCountsFromItsIndexingXslt() {
        // save_xslt index_plan= before the index doc (as the agent did): the indexing steps are counted from then.
        facts.docs = List.of(FakeBuildFacts.doc("XSLT", "ixx", "ACME - Indexing"));
        facts.sources = List.of("ACME-EVENTS");
        facts.mappings = Map.of("ixx", FakeBuildFacts.kept("index", Map.of()));
        final Map<String, Object> result = status();
        assertThat(next(result).get("step")).isEqualTo("index");
        assertThat(state(result, "indexed")).isEqualTo("to do");
    }

    @Test
    void onceTheBackendAndNamingAreSettledTheIndexStepDrafts() {
        // With the backend and naming recorded with the build, build_status mustn't still say get_field_conventions,
        // which says both are settled, or the model goes between the two.
        facts.docs = List.of(FakeBuildFacts.doc("XSLT", "ixx", "ACME - Indexing"));
        facts.sources = List.of("ACME-EVENTS");
        facts.mappings = Map.of("ixx", FakeBuildFacts.kept("index", Map.of()));
        assertThat(call(status()).get("tool")).isEqualTo("get_field_conventions");

        // Only the backend: still the conventions' question.
        facts.indexingChoices = Map.of("backend", "elasticsearch");
        assertThat(call(status()).get("tool")).isEqualTo("get_field_conventions");

        facts.indexingChoices = Map.of("backend", "elasticsearch", "naming", Map.of("convention", "ecs"));
        final Map<String, Object> result = status();
        assertThat(next(result).get("step")).isEqualTo("index");
        assertThat(call(result).get("tool")).isEqualTo("draft_index_mapping");
        final Map<?, ?> arguments = arguments(result);
        assertThat(arguments.get("backend")).isEqualTo("elasticsearch");
        assertThat(arguments.get("convention")).isEqualTo("ecs");
        assertThat(arguments.containsKey("index_name")).isTrue();
        assertThat(arguments.containsKey("events_stream_ids")).isTrue();
        assertThat(String.valueOf(next(result).get("then"))).contains("don't ask about either again");

        facts.indexingChoices = Map.of("backend", "elasticsearch", "naming", Map.of("like_index", "k1"));
        final Map<?, ?> following = arguments(status());
        assertThat(following.get("like_index")).isEqualTo("k1");
        assertThat(following.containsKey("convention")).isFalse();
    }

    @Test
    void aDraftedPlanIsConfirmedInItsFormBeforeTheIndexDocIsMade() {
        // The plan's own form, and create_index_doc after it.
        facts.docs = List.of(FakeBuildFacts.doc("XSLT", "ixx", "ACME - Indexing"));
        facts.sources = List.of("ACME-EVENTS");
        facts.mappings = Map.of("ixx", FakeBuildFacts.kept("index", Map.of()));
        facts.indexingChoices = Map.of("backend", "elasticsearch", "naming", Map.of("convention", "ecs"));
        final Map<String, Object> planned = new LinkedHashMap<>(Map.of("index_name", "stroom-acme-v1", "backend",
                "elasticsearch", "time_field", "@timestamp", "confirmed", false));
        facts.indexPlanState = planned;

        final Map<String, Object> unconfirmed = status();
        assertThat(call(unconfirmed).get("tool")).isEqualTo("draft_index_mapping");
        assertThat(arguments(unconfirmed).get("confirm")).isEqualTo(true);
        assertThat(arguments(unconfirmed).get("index_name")).isEqualTo("stroom-acme-v1");

        planned.put("confirmed", true);
        final Map<String, Object> confirmed = status();
        assertThat(call(confirmed).get("tool")).isEqualTo("create_index_doc");
        assertThat(arguments(confirmed).get("index_name")).isEqualTo("stroom-acme-v1");
        assertThat(arguments(confirmed).get("time_field")).isEqualTo("@timestamp");
    }

    @Test
    void aBuildJoiningAGroupsIndexCopiesTheIndexingPipelineWritingToItNotANewIndexDoc() {
        // The confirmed plan names the Messaging group's index an earlier build made; next mustn't say
        // create_index_doc, which refuses it, nor save_xslt's next say create_index_doc again.
        facts.sources = List.of("ACME-EVENTS");
        facts.docs = List.of(FakeBuildFacts.doc("Documentation", "s", "ACME - Survey"));
        facts.indexingChoices = Map.of("backend", "lucene", "naming", Map.of("convention", "stroom-flat"));
        facts.indexPlanState = Map.of("index_name", "ACME-INDEX", "backend", "lucene", "time_field", "EventTime",
                "confirmed", true);
        facts.joinedGroupIndexing = Map.of("index_name", "ACME-INDEX", "uuid", "ix-v10", "name",
                "ACME Messaging Indexing V1.0", "new_name", "ACME Messaging Indexing V1.1");

        final Map<String, Object> joining = status();

        assertThat(state(joining, "index")).isEqualTo("done");
        assertThat(state(joining, "indexing_pipeline")).isEqualTo("to do");
        // Its call, once it is next: the indexing pipeline writing to the index copied as its next version.
        final BuildPlan.NextCall copy = BuildPlan.nextCall("indexing_pipeline", new BuildPlan.CallArgs("b",
                List.of(), List.of(7L), List.of(9L), "ev", null, "joined", null, List.of(), false, null, null, null,
                facts.joinedGroupIndexing, null, null, null));
        assertThat(copy.call()).isEqualTo(Map.of("tool", "copy_pipeline", "arguments", Map.of("build", "b",
                "source_uuid", "ix-v10", "new_name", "ACME Messaging Indexing V1.1")));
        assertThat(copy.then()).contains("is there already",
                "Then save_xslt uuid=<the copy's XSLT, from copied_documents> index_plan=<the plan>");

        // The plan saved first, under the copy's name: the index still there, never made.
        facts.docs = List.of(FakeBuildFacts.doc("Documentation", "s", "ACME - Survey"),
                FakeBuildFacts.doc("XSLT", "ixx", "ACME Messaging Indexing V1.1"));
        facts.mappings = Map.of("ixx", FakeBuildFacts.kept("index", Map.of()));
        assertThat(state(status(), "index")).isEqualTo("done");
    }

    @Test
    void anIndexingXsltSavedFromThePlanIsFollowedByItsPipelineNotSavedAgain() {
        // save_xslt's next mustn't repeat save_xslt.
        facts.sources = List.of("ACME-EVENTS");
        facts.docs = List.of(FakeBuildFacts.doc("Index", "i", "ACME Messaging V1.0"),
                FakeBuildFacts.doc("XSLT", "ixx", "ACME Messaging Indexing V1.0"));
        facts.mappings = Map.of("ixx", FakeBuildFacts.kept("index", Map.of()));

        final Map<String, Object> saved = status();

        assertThat(next(saved).get("step")).isEqualTo("indexing_pipeline");
        assertThat(call(saved).get("tool")).isEqualTo("create_indexing_pipeline");
        assertThat(arguments(saved).get("xslt_uuid")).isEqualTo("ixx");
        assertThat(arguments(saved).get("index_uuid")).isEqualTo("i");
    }

    @Test
    void aTranslationSavedIntoAnExistingFeedsBuildBeforeItsEventsStageNeedsTheCatalogue() {
        // A next version written anew, saved before the build held a survey or translation, would pass the catalogue
        // gate, as the events stage (and its catalogue) starts only once it does.
        facts.sources = List.of("ACME");
        facts.catalogued = false;
        assertThat(state(status(), BuildPlan.CATALOGUE)).isEqualTo("not needed");

        assertThat(plan.uncatalogued("b")).hasValueSatisfying(said -> assertThat(said)
                .startsWith("Nothing saved: build 'b' has no catalogue of event types"));
        facts.catalogued = true;
        assertThat(plan.uncatalogued("b")).isEmpty();
    }

    @Test
    void aConfirmedCatalogueKeepingNoEventTypeIsRefusedForTheUsersAnswerNotAsNoCatalogue() {
        // A new version's build copied a confirmed catalogue of no event type: the refusal mustn't say it has none the
        // user had confirmed; the one thing missing is their answer to going on with it.
        facts.sources = List.of("ACME");
        facts.catalogued = false;
        facts.awaitingGoOn = true;

        assertThat(plan.uncatalogued("b")).hasValueSatisfying(said -> assertThat(said)
                .startsWith("Nothing saved: build 'b''s catalogue is confirmed but keeps no event type (every record "
                            + "is dropped or becomes the catch-all), and the user hasn't agreed to go on with it. "
                            + "Call catalogue_event_types build=b confirm=true: a short form asks them.")
                .doesNotContain("has no catalogue"));
    }

    @Test
    void aStageTheUserSaidNotToDoIsSkipped() {
        // Told "no indexing at this stage", the plan's next mustn't still say to go straight on to indexing.
        facts.docs = List.of(FakeBuildFacts.doc("Documentation", "s", "ACME - Survey"));
        facts.sources = List.of("ACME");
        assertThat(state(status(), "index")).isEqualTo("to do");

        plan.skipStage("b", "indexing");

        final Map<String, Object> result = status();
        for (final String step : List.of("index", "indexing_pipeline", "indexed", "index_documented")) {
            assertThat(state(result, step)).as(step).isEqualTo("not needed");
        }
        assertThat(plan.skippedByUser("b")).containsExactly("indexing");
        assertThatThrownBy(() -> plan.skipStage("b", "events")).isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("'cef_output', 'indexing'");
        // Kept in the build's record, not this node's memory: another node, or this one restarted, skips it too.
        final BuildPlan elsewhere = new BuildPlan(facts, new BuildWorld().guard(),
                new Consent(() -> Mockito.mock(AiAuditLog.class)), new BuildMemory());
        assertThat(elsewhere.skippedByUser("b")).containsExactly("indexing");
        assertThat(facts.skippedStages("b")).containsExactly(BuildPlan.STAGE_INDEXING);
    }

    @Test
    void aSkippedStagesPipelinesAreNotCheckedBeforePromotion() {
        // Told to skip indexing after its pipeline was made: before_promotion mustn't still ask for it to be indexed
        // and verified, as it isn't promoted.
        facts.docs = List.of(FakeBuildFacts.doc("Documentation", "s", "ACME - Survey"),
                FakeBuildFacts.doc("Pipeline", "ip", "ACME - Indexing"),
                FakeBuildFacts.doc("Pipeline", "cef", "ACME - CEF"));
        facts.stages.put("ip", "indexing");
        facts.stages.put("cef", "forwarding");
        facts.sources = List.of("ACME");
        status();
        assertThat(facts.checkedDocs).extracting(doc -> doc.get("uuid")).contains("ip", "cef");

        plan.skipStage("b", "indexing");
        status();

        assertThat(facts.checkedDocs).extracting(doc -> doc.get("uuid")).contains("s", "cef")
                .doesNotContain("ip");
        plan.skipStage("b", "cef_output");
        status();
        assertThat(facts.checkedDocs).extracting(doc -> doc.get("uuid")).doesNotContain("ip", "cef");
    }

    @Test
    void aSurveyedFeedWithMoreLocationsThanNextCanGiveIsSteppedOverItsStreams() {
        // With 66 locations, create_pipeline's next mustn't say step_records with a placeholder for them, while the
        // plan's step says step_sample.
        surveyedFeed();
        facts.survey = survey(true, null, List.of(5L), null, null);
        assertThat(call(status())).isEqualTo(Map.of("tool", "step_sample", "arguments", Map.of("pipeline_uuid",
                "ev", "stream_ids", List.of(5L))));
    }

    @Test
    void theStreamsHoldingTheRecordsTheDocumentedSearchFoundAreSteppedWithTheSample() {
        // Records of documented event types found further back in the feed join
        // the build's sample, so stepping steps them.
        surveyedFeed();
        facts.survey = survey(true, null, List.of(5L), null, null);
        facts.documentedStreams = List.of(2L, 5L);

        assertThat(call(status())).isEqualTo(Map.of("tool", "step_sample", "arguments", Map.of("pipeline_uuid",
                "ev", "stream_ids", List.of(5L, 2L))));
    }

    @Test
    void aNewSourcesSurveyOfItsOwnFeedKeepsIndexingToDo() {
        // Onboarding surveys its sample with the build, and the plan must not take that for an existing feed and skip
        // indexing. sourceFeeds leaves the build's own feed out, so nothing makes this build one on existing data.
        facts.docs = List.of(FakeBuildFacts.doc("Feed", "f", "ACME"),
                FakeBuildFacts.doc("Documentation", "s", "ACME - Survey"),
                FakeBuildFacts.doc("Pipeline", "ev", "ACME-Events"), FakeBuildFacts.doc("XSLT", "x", "ACME-Events"),
                FakeBuildFacts.doc("Documentation", "d", "ACME-Events"));
        facts.stages = Map.of("ev", "translation");
        facts.mappings = Map.of("x", FakeBuildFacts.kept("translation", Map.of()));
        facts.stepped = true;
        facts.ownRaw = List.of(7L);
        final Map<String, Object> result = status();
        for (final String step : List.of("index", "indexing_pipeline", "indexed")) {
            assertThat(state(result, step)).as(step).isEqualTo("to do");
        }
        assertThat(state(result, "covered")).isEqualTo("not needed");
        assertThat(state(result, "cef_pipeline")).isEqualTo("not needed");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aCefBuildGoesFromItsMappingToItsPipelineAndPromotion(final boolean fromFeed) {
        // CEF output had no steps: next never reached promotion, and without start_build feeds= it said create_feed.
        facts.sources = fromFeed
                ? List.of("ACME-EVENTS")
                : List.of();
        facts.docs = List.of(FakeBuildFacts.doc("XSLT", "c", "ACME-CEF"));
        facts.mappings = Map.of("c", FakeBuildFacts.kept("cef", Map.of()));
        final Map<String, Object> result = status();
        assertThat(state(result, "cef_mapping")).isEqualTo("done");
        assertThat(next(result).get("step")).isEqualTo("cef_pipeline");
        for (final String step : List.of("feed", "translation", "index")) {
            assertThat(state(result, step)).as(step).isEqualTo("not needed");
        }
        facts.docs = List.of(FakeBuildFacts.doc("XSLT", "c", "ACME-CEF"),
                FakeBuildFacts.doc("Pipeline", "cp", "ACME-CEF"), FakeBuildFacts.doc("Documentation", "d", "ACME-CEF"));
        facts.stages = Map.of("cp", "forwarding");
        facts.stepped = true;
        assertThat(next(status()).get("step")).isEqualTo("promoted");
    }

    @Test
    void aDiscoveryBuildIsKnownByItsPlanWhateverItsParser() {
        // An XML discovery pipeline from an XMLParser indexing template reads as indexing: its plan says discovery.
        facts.docs = List.of(FakeBuildFacts.doc("Feed", "f", "RAW"), FakeBuildFacts.doc("Pipeline", "dp",
                "RAW-Discovery"), FakeBuildFacts.doc("XSLT", "dx", "RAW-Discovery"));
        facts.stages = Map.of("dp", "indexing");
        facts.mappings = Map.of("dx", FakeBuildFacts.kept("index", Map.of("discovery", Map.of("input", "xml"))));
        facts.stepped = true;
        facts.ownRaw = List.of(7L);
        final Map<String, Object> result = status();
        assertThat(state(result, "translation")).isEqualTo("not needed");
        assertThat(state(result, "processed")).isEqualTo("not needed");
        assertThat(next(result).get("step")).isEqualTo("index_template");
        // Raw streams: refused with one.
        final BuildPlan.NextCall call = BuildPlan.nextCall("indexed", new BuildPlan.CallArgs("b", List.of("RAW"),
                List.of(1L), List.of(1L), null, "dp", null, null, List.of(), true, null, null, null, null, null,
                null, null));
        assertThat(((Map<?, ?>) call.call().get("arguments")).containsKey("source_pipeline_uuid")).isFalse();
    }

    @Test
    void anExistingFeedIsSteppedWhereItIsThenSurveyedUntilCovered() {
        final List<Map<String, Object>> locations = List.of(Map.of("stream", 5, "part", 0, "record", 3));
        surveyedFeed();
        facts.survey = survey(false, locations, null, null, null);
        assertThat(call(status())).isEqualTo(Map.of("tool", "step_records", "arguments", Map.of("pipeline_uuid",
                "ev", "locations", locations)));
        facts.stepped = true;
        final Map<String, Object> stepped = status();
        assertThat(next(stepped).get("step")).isEqualTo("covered");
        assertThat(call(stepped)).isEqualTo(Map.of("tool", "survey_feed", "arguments", Map.of("feed", "ACME",
                "build", "b")));
        // Not processed until covered (otherwise a feed can be processed and called complete while its survey says NOT
        // COVERED): create_processor_filter refuses, saying why.
        assertThat(plan.uncovered("b")).hasValueSatisfying(why -> assertThat(why).startsWith("The survey of the "
                                                                                            + "feed build 'b' works "
                                                                                            + "from isn't covered yet")
                .contains("survey_feed build=b", "or they choose to stop there"));
        facts.survey = survey(true, locations, List.of(5L), null, null);
        assertThat(plan.uncovered("b")).isEmpty();
        final Map<String, Object> covered = status();
        // Then the surveyed streams are processed where they are (their Events go to the build's test feed).
        assertThat(next(covered).get("step")).isEqualTo("processed");
        assertThat(call(covered)).isEqualTo(Map.of("tool", "create_processor_filter", "arguments",
                Map.of("pipeline_uuid", "ev", "stream_ids", List.of(5L))));
    }

    @Test
    void indexingAnExistingFeedsEventsNamesThemAndTheirPipeline() {
        facts.docs = List.of(FakeBuildFacts.doc("Index", "i", "acme-v1"));
        facts.sources = List.of("ACME-EVENTS");
        final Map<String, Object> result = status();
        assertThat(next(result).get("step")).isEqualTo("indexing_pipeline");
        assertThat(String.valueOf(next(result).get("then"))).contains("events_stream_ids=");
        facts.docs = List.of(FakeBuildFacts.doc("Index", "i", "acme-v1"),
                FakeBuildFacts.doc("Pipeline", "ix", "ACME-Indexing"), FakeBuildFacts.doc("XSLT", "ixx",
                        "ACME-Indexing"));
        facts.stages = Map.of("ix", "indexing");
        facts.mappings = Map.of("ixx", FakeBuildFacts.kept("index", Map.of()));
        facts.stepped = true;
        final Map<String, Object> indexed = status();
        assertThat(next(indexed).get("step")).isEqualTo("indexed");
        assertThat(String.valueOf(arguments(indexed).get("source_pipeline_uuid")))
                .startsWith("<the events pipeline that wrote");
    }

    @Test
    void aWorkingCopyOfAnIndexingPipelineIsNotIndexedInTheBuild() {
        // A change upstream reaches it: stepped clean in the build; indexing production Events is the user's. Its
        // documentation is the production pipeline's, under its name.
        facts.docs = List.of(FakeBuildFacts.doc("Pipeline", "wc", "ACME-Indexing copy", "working_copy_of", "prod-ix"),
                FakeBuildFacts.doc("XSLT", "x", "X"), FakeBuildFacts.doc("Documentation", "d", "prod-ix"));
        facts.sources = List.of("ACME");
        facts.stages = Map.of("wc", "indexing");
        facts.mappings = Map.of("x", FakeBuildFacts.kept("index", Map.of()));
        facts.stepped = true;
        final Map<String, Object> result = status();
        assertThat(state(result, "indexed")).isEqualTo("done");
        assertThat(state(result, "index_documented")).isEqualTo("done");
    }

    @Test
    void aHandEditedTranslationIsReadBackBeforeItIsDocumented() {
        // Code a mapping can't express, saved with save_xslt: the docs stayed stale and next said write_documentation
        // again and again.
        facts.docs = List.of(FakeBuildFacts.doc("Pipeline", "ev", "ACME-V1.1-Events", "version_of", "prod-ev"),
                FakeBuildFacts.doc("XSLT", "x", "X"));
        facts.sources = List.of("ACME");
        facts.stages = Map.of("ev", "translation");
        facts.mappings = Map.of("x", FakeBuildFacts.kept("translation", Map.of()));
        facts.stepped = true;
        facts.keptXslt = "x";
        facts.checks = List.of("Pipeline 'ACME-V1.1-Events': its XSLT differs from what its mapping generates: ...");
        final Map<String, Object> result = status();
        assertThat(next(result).get("step")).isEqualTo("documented");
        assertThat(call(result)).isEqualTo(Map.of("tool", "rebuild_mapping", "arguments", Map.of("uuid", "x",
                "pipeline_uuid", "ev")));
    }

    @Test
    void aCopiedTranslationWhoseXsltKeepsNoMappingIsReadBackBeforeItIsStepped() {
        // A hand-written pipeline copied straight from start_build's advice: were next to say step_sample, the agent
        // would rewrite the copy's XSLT by hand with save_xslt, as build_translation_xslt changes= has no mapping to
        // change.
        facts.docs = List.of(FakeBuildFacts.doc("Pipeline", "ev", "ACME-Events-V1.1", "version_of", "prod-ev"),
                FakeBuildFacts.doc("XSLT", "x", "ACME-Events-V1.1"));
        facts.sources = List.of("ACME");
        facts.stages = Map.of("ev", "translation");
        facts.catalogued = false;
        // Copied without the start offer answered, it starts from the existing pipeline all the same (the
        // catalogue is never skipped for a build on an existing translation): read back first, as
        // the catalogue step.
        Map<String, Object> result = status();
        assertThat(next(result).get("step")).isEqualTo(BuildPlan.CATALOGUE);
        assertThat(call(result).get("tool")).isEqualTo("rebuild_mapping");
        assertThat(((Map<?, ?>) call(result).get("arguments")).get("uuid")).isEqualTo("x");
        // Once read back, its catalogue confirmed, then the copy is stepped as any translation is.
        facts.mappings = Map.of("x", FakeBuildFacts.kept("translation", Map.of()));
        result = status();
        assertThat(call(result).get("tool")).isEqualTo(ToolName.CATALOGUE_EVENT_TYPES.id());
        facts.catalogued = true;
        result = status();
        assertThat(call(result).get("tool")).isEqualTo("step_sample");
    }

    @Test
    void anExistingFeedsFormatIsReadFromItsSurvey() {
        // With no raw stream of its own, the plan profiles the survey's examples, and mustn't fail on a key the
        // profile doesn't have.
        surveyedFeed();
        facts.survey = survey(false, null, List.of(5L), "time,user,action\n10:00,alice,login\n", null);
        facts.profiler = text -> FakeBuildFacts.profileOf("delimited");
        // Delimited text needs a Data Splitter.
        assertThat(state(status(), "converter")).isEqualTo("to do");
    }

    @Test
    void theNextVersionOfAFeedsTranslationNeedsNoConverterOfItsOwn() {
        // Surveyed first, as the catalogue needs, a next version's plan mustn't ask for a Data Splitter, as the new
        // version runs its predecessor's converter where it is (create_pipeline
        // version_of leaves it in production).
        facts.docs = List.of(FakeBuildFacts.doc("Documentation", "s", "ACME - Survey"));
        facts.sources = List.of("ACME");
        facts.survey = survey(false, null, List.of(5L), "time,user,action\n10:00,alice,login\n", null);
        facts.profiler = text -> FakeBuildFacts.profileOf("delimited");
        facts.translating = List.of(Map.of("name", "ACME-V1.0-Events", "uuid", "prod-ev"));

        assertThat(state(status(), "converter")).isEqualTo("not needed");
        // Its own converter, made in the build, counts as ever.
        facts.docs = List.of(FakeBuildFacts.doc("Documentation", "s", "ACME - Survey"),
                FakeBuildFacts.doc("TextConverter", "tc", "ACME-CSV"));
        assertThat(state(status(), "converter")).isEqualTo("done");
    }

    @Test
    void anExistingFeedsSampleFormatIsTheOneItsSurveyFound() {
        // survey_feed finds XML fragments, but with no raw stream of its own the build would have no sample format, and
        // create_pipeline would let an XMLParser template through.
        facts.docs = List.of(FakeBuildFacts.doc("Documentation", "s", "ACME - Survey"));
        facts.sources = List.of("ACME");
        facts.survey = survey(false, null, List.of(5L), "<Event><System/></Event>\n<Event><System/></Event>\n",
                "xml fragments");
        facts.profiler = text -> FakeBuildFacts.profileOf("xml fragments");

        final Map<String, Object> format = plan.sampleFormat("b").orElseThrow();

        assertThat(format)
                .containsEntry("format", "xml fragments")
                .containsEntry("feed", "ACME")
                .containsEntry("stream_id", "5")
                .containsEntry("suggested_parser", "XMLFragmentParser");
    }

    @Test
    void aBuildWithNeitherASampleNorASurveyHasNoSampleFormat() {
        facts.sources = List.of("ACME");
        assertThat(plan.sampleFormat("b")).isEmpty();
        // Surveyed, but a new source's own feed (no feed outside the build): its sample streams say, not the survey.
        facts.sources = List.of();
        facts.docs = List.of(FakeBuildFacts.doc("Documentation", "s", "ACME - Survey"));
        facts.survey = survey(false, null, List.of(5L), null, "xml fragments");
        assertThat(plan.sampleFormat("b")).isEmpty();
    }

    @Test
    void aBuildWithEventsIsPastTheStepsBeforeThemWhateverIsLeftToDo() {
        // A new source with only its feed: its next step comes before any Events.
        facts.docs = List.of(FakeBuildFacts.doc("Feed", "f", "ACME"));
        assertThat(plan.nextBeforeEvents("b")).hasValueSatisfying(next ->
                assertThat(BuildPlan.isBeforeEvents(next.get("step"))).isTrue());
        // An XSLT written by hand mustn't leave the translation to do once the build's Events are processed.
        facts.events = List.of(9L);
        assertThat(plan.nextBeforeEvents("b")).isEmpty();
        assertThat(plan.nextBeforeEvents(null)).isEmpty();
    }

    @Test
    void aReferenceBuildHasItsOwnStepsAndNoTranslation() {
        // A table to look values up in isn't planned as an events onboarding.
        facts.kind = "reference";
        facts.docs = List.of(FakeBuildFacts.doc("Feed", "f", "REF"));
        Map<String, Object> result = status();
        assertThat(next(result).get("step")).isEqualTo("samples");
        assertThat(argumentMap(result)).as("uploaded as Raw Reference").containsEntry("stream_type", "Raw Reference");
        assertThat(TestBuildPlan.states(result)).as("no translation, Events or index")
                .containsEntry("translation", "not needed")
                .containsEntry("processed", "not needed")
                .containsEntry("index", "not needed")
                .containsEntry("reference_pipeline", "to do");

        // The table uploaded, as text: its converter, then the reference-data pipeline.
        facts.ownRawReference = List.of(7L);
        facts.profiler = text -> FakeBuildFacts.profileOf("delimited");
        assertThat(next(status()).get("step")).isEqualTo("converter");
        facts.docs = List.of(FakeBuildFacts.doc("Feed", "f", "REF"), FakeBuildFacts.doc("TextConverter", "c",
                "REF-SPLITTER"));
        result = status();
        assertThat(next(result).get("step")).isEqualTo("reference_pipeline");
        assertThat(call(result).get("tool")).isEqualTo("build_reference_xslt");

        // The pipeline, stepped, processed (its filter enabled by the user), documented.
        facts.docs = List.of(FakeBuildFacts.doc("Feed", "f", "REF"), FakeBuildFacts.doc("TextConverter", "c",
                "REF-SPLITTER"), FakeBuildFacts.doc("Pipeline", "rp", "REF-Reference"));
        facts.stages = Map.of("rp", "reference");
        result = status();
        assertThat(next(result).get("step")).isEqualTo("reference_stepped");
        assertThat(argumentMap(result)).containsEntry("pipeline_uuid", "rp").containsEntry("stream_ids", List.of(7L));
        facts.stepped = true;
        result = status();
        assertThat(next(result).get("step")).isEqualTo("reference_processed");
        assertThat(call(result).get("tool")).isEqualTo("create_processor_filter");
        assertThat(String.valueOf(next(result).get("then"))).contains("created disabled");
        facts.filters = List.of(Map.of("enabled", false));
        assertThat(String.valueOf(next(status()).get("then"))).as("waits for the user to enable it")
                .contains("only once the user says they enabled its filter");
        facts.referenceStreams = Map.of("REF", List.of(9L));
        result = status();
        assertThat(next(result).get("step")).isEqualTo("reference_documented");
        assertThat(call(result).get("tool")).isEqualTo("write_documentation");
        facts.docs = List.of(FakeBuildFacts.doc("Feed", "f", "REF"), FakeBuildFacts.doc("TextConverter", "c",
                "REF-SPLITTER"), FakeBuildFacts.doc("Pipeline", "rp", "REF-Reference"),
                FakeBuildFacts.doc("Documentation", "d", "REF-Reference"));
        assertThat(next(status()).get("step")).isEqualTo("promoted");
    }

    @Test
    void aReferenceBuildIsKnownByWhatItHoldsWithNoKindNamed() {
        facts.docs = List.of(FakeBuildFacts.doc("Feed", "f", "REF"));
        // Before anything tells it: a new source's onboarding.
        assertThat(state(status(), "reference_pipeline")).isEqualTo("not needed");
        facts.ownRawReference = List.of(7L);
        facts.profiler = text -> FakeBuildFacts.profileOf("json lines");
        final Map<String, Object> result = status();
        assertThat(next(result).get("step")).isEqualTo("reference_pipeline");
        assertThat(state(result, "translation")).isEqualTo("not needed");
        // Its steps aren't an onboarding's: the onboarding checklist leaves them out.
        assertThat(BuildPlan.onboardingChecklist()).noneMatch(step -> String.valueOf(step.get("step"))
                .startsWith("reference_"));
    }

    @Test
    void aDiscoveryBuildIsLedFromTheStart() {
        // A new sample, the kind named: no events pipeline, the discovery plan next.
        facts.kind = "discovery";
        facts.docs = List.of(FakeBuildFacts.doc("Feed", "f", "RAW"));
        facts.ownRaw = List.of(7L);
        Map<String, Object> result = status();
        assertThat(state(result, "translation")).isEqualTo("not needed");
        assertThat(next(result).get("step")).isEqualTo("index");
        assertThat(call(result).get("tool")).isEqualTo("draft_index_mapping");
        assertThat(argumentMap(result)).containsEntry("backend", "elasticsearch")
                .containsEntry("events_stream_ids", List.of(7L))
                .containsKey("discovery");
        assertThat(String.valueOf(next(result).get("then"))).contains("find_pipeline_templates stage=discovery");

        // An existing feed, the kind named: led the same way, not left to choose the work.
        facts.docs = List.of();
        facts.ownRaw = List.of();
        facts.sources = List.of("ACME");
        result = status();
        assertThat(next(result).get("step")).isEqualTo("index");
        assertThat(call(result).get("tool")).isEqualTo("draft_index_mapping");
    }

    @Test
    void anExistingFeedsStartOffersADiscoveryIndexAndReferenceData() {
        facts.sources = List.of("ACME");
        final Map<String, Object> result = status();
        assertThat(next(result).get("step")).isEqualTo("existing data");
        assertThat(String.valueOf(next(result).get("then")))
                .contains("indexing its raw data as it is, for exploration (a discovery index), start_build "
                          + "kind=discovery")
                .contains("(reference data), start_build kind=reference");
    }

    @Test
    void anEventsPipelineIsSteppedOnlyOnceTheTablesItLooksUpAreLoaded() {
        // Lookups made before their reference feed has a Reference stream find nothing, and Stroom remembers that
        // for 10 minutes: the reference data is processed first.
        facts.docs = List.of(FakeBuildFacts.doc("Feed", "f", "ACME"), FakeBuildFacts.doc("Pipeline", "ev",
                "ACME-Events"), FakeBuildFacts.doc("XSLT", "x", "ACME-Events"));
        facts.stages = Map.of("ev", "translation");
        facts.mappings = Map.of("x", FakeBuildFacts.kept("translation", Map.of()));
        facts.ownRaw = List.of(7L);
        facts.referencedFeeds = Map.of("ev", List.of("USERS"));
        Map<String, Object> result = status();
        assertThat(next(result).get("step")).isEqualTo("stepped");
        assertThat(call(result).get("tool")).isEqualTo("find_reference_data");
        assertThat(String.valueOf(next(result).get("then"))).contains("['USERS']").contains("10 minutes");

        facts.referenceStreams = Map.of("USERS", List.of(5L));
        result = status();
        assertThat(call(result).get("tool")).as("loaded: stepped").isEqualTo("step_sample");
    }

    @Test
    void onlyTheStepsBeforeProcessingComeBeforeTheBuildsEvents() {
        assertThat(BuildPlan.isBeforeEvents("feed")).isTrue();
        assertThat(BuildPlan.isBeforeEvents("stepped")).isTrue();
        assertThat(BuildPlan.isBeforeEvents("covered")).isTrue();
        // Processing as the next step hasn't run; once it has, indexing may be asked about.
        assertThat(BuildPlan.isBeforeEvents("processed")).isTrue();
        assertThat(BuildPlan.isBeforeEvents("validated")).isFalse();
        assertThat(BuildPlan.isBeforeEvents("documented")).isFalse();
        assertThat(BuildPlan.isBeforeEvents("index")).isFalse();
        assertThat(BuildPlan.isBeforeEvents(null)).isFalse();
    }

    @Test
    void aJsonFeedsLongRecordsCutInItsSurveyDocNeedNoConverter() {
        // JSON lines of 4,720 characters, kept cut at 4,000 in the survey doc, mustn't be read as text with the others
        // and have build_status ask for a Data Splitter (step 1 of 14) all through the build.
        final String cut = jsonLine(2, 4720).substring(0, StroomBuildFacts.MAX_EXAMPLE_CHARS);
        final Map<String, Object> kept = new LinkedHashMap<>();
        kept.put("saturated", true);
        kept.put("format", "json lines");
        kept.put("shapes", Map.of("a", Map.of("examples", List.of(
                Map.of("text", jsonLine(1, 0), "location", Map.of("stream", 5, "part", 0, "record", 1)),
                Map.of("text", cut, "location", Map.of("stream", 5, "part", 0, "record", 2)),
                Map.of("text", jsonLine(3, 0), "location", Map.of("stream", 5, "part", 0, "record", 3))))));
        final Map<String, Object> survey = StroomBuildFacts.combine(List.of(kept), null).orElseThrow();
        assertThat(String.valueOf(survey.get("sample"))).doesNotContain(cut);
        assertThat(String.valueOf(survey.get("sample")).lines()).hasSize(2);
        surveyedFeed();
        facts.survey = survey;
        facts.profiler = text -> FakeBuildFacts.profileOf(text.startsWith("{")
                ? "json lines"
                : "unknown text");
        final Map<String, Object> result = status();
        assertThat(((Map<?, ?>) result.get("sample")).get("format")).isEqualTo("json lines");
        assertThat(state(result, "converter")).isEqualTo("not needed");
        assertThat(next(result).get("step")).isNotEqualTo("converter");
    }

    @Test
    void withoutWholeExamplesTheSurveysOwnFormatStands() {
        // Every example cut (none left), or examples that don't profile together: build_status failed on them.
        for (final String sample : new String[]{null, "{\"id\": 1, \"detail\": \"cut sh\n{\"id\": 2}"}) {
            surveyedFeed();
            facts.survey = survey(true, null, List.of(5L), sample, "json lines");
            facts.profiler = text -> {
                throw new ToolRefusal("The samples don't profile together");
            };
            final Map<String, Object> result = status();
            assertThat(((Map<?, ?>) result.get("sample")).get("format")).isEqualTo("json lines");
            assertThat(state(result, "converter")).isEqualTo("not needed");
        }
    }

    @Test
    void anEventsPipelineReadingJsonItselfNeedsNoConverter() {
        // Whatever the examples read as: the pipeline's JSON parser, stepped clean, is what reads the feed.
        surveyedFeed();
        facts.survey = survey(false, null, List.of(5L), "time,user,action\n10:00,alice,login\n", null);
        facts.profiler = text -> FakeBuildFacts.profileOf("delimited");
        facts.parsers = Map.of("ev", "JSONParser");
        assertThat(state(status(), "converter")).isEqualTo("not needed");
        facts.parsers = Map.of("ev", "DSParser");
        assertThat(state(status(), "converter")).isEqualTo("to do");
    }

    @Test
    void anExistingFeedsCurrentTranslationIsSurveyedBeforeAnyCopy() {
        // A feed translated by a hand-written pipeline, asked to add a field: were this advice to offer copy_pipeline,
        // the agent would copy at once, and the survey and the catalogue's offer to start from that pipeline (and its
        // confirmation) would be skipped. Every existing translation, hand-written or built by Stroom AI, goes through
        // the survey first.
        facts.sources = List.of("FG");
        facts.translating = List.of(Map.of("name", "FG-V1.2-Events", "uuid", "prod-ev"));
        Map<String, Object> result = status();
        assertThat(next(result).get("translated_by")).isEqualTo(List.of(Map.of("name", "FG-V1.2-Events", "uuid",
                "prod-ev")));
        final String then = String.valueOf(next(result).get("then"));
        assertThat(then).startsWith("FG is translated now by 'FG-V1.2-Events' (prod-ev). For any change to its "
                                    + "translation")
                .contains("survey_feed build=b feed=FG first")
                .contains("catalogue_event_types' first call asks the user how the build starts")
                .contains("create no feed and upload nothing")
                .doesNotContain("rebuild_mapping", "build_translation_xslt", "copy_pipeline source_uuid");
        // copy_pipeline only for an indexing pipeline's new version, never the translation's.
        assertThat(then.split("copy_pipeline", -1)).hasSize(2);
        assertThat(then).contains("an indexing pipeline's new version, copy_pipeline of that indexing pipeline only");
        // Once surveyed, the catalogue's first call makes the offer.
        facts.docs = List.of(FakeBuildFacts.doc("Documentation", "s", "FG - Survey"));
        facts.catalogued = false;
        facts.existing = Map.of("name", "FG-V1.2-Events", "uuid", "prod-ev");
        assertThat(next(status()).get("step")).isEqualTo(BuildPlan.CATALOGUE);
        assertThat(String.valueOf(next(status()).get("then"))).contains("how the build starts");
        facts.docs = List.of();
        facts.existing = null;
        // A feed nothing translates yet: the plan as it was.
        facts.translating = List.of();
        result = status();
        assertThat(next(result).containsKey("translated_by")).isFalse();
        assertThat(String.valueOf(next(result).get("then"))).startsWith("this build works from");
    }

    @Test
    void aTranslationXsltSavedFromItsMappingStartsTheEventsStageWithoutASurvey() {
        // A translation XSLT saved from a mapping counts as starting the events stage, with no survey first, so with
        // the XSLT saved, the plan doesn't still say to choose the work (stream_meta) and never reach its pipeline.
        facts.docs = List.of(FakeBuildFacts.doc("XSLT", "x", "ACME-Events"));
        facts.sources = List.of("ACME");
        facts.mappings = Map.of("x", FakeBuildFacts.kept("translation", Map.of()));
        final Map<String, Object> result = status();
        assertThat(state(result, "translation")).isEqualTo("done");
        assertThat(next(result).get("step")).isEqualTo("pipeline");
        // A feed nothing translates: the best template, as for a new source.
        assertThat(call(result)).isEqualTo(Map.of("tool", "find_pipeline_templates", "arguments",
                Map.of("stage", "translation")));
        assertThat(state(result, "stepped")).isEqualTo("to do");
        assertThat(state(result, "feed")).isEqualTo("not needed");
    }

    @Test
    void anExistingFeedsNextVersionIsMadeFromThePipelineTranslatingIt() {
        // V1.3 of a Fortigate feed, its XSLT saved: the plan's pipeline step mustn't say to find the best template, or
        // the agent offers copying V1.2 or a pipeline unlike it.
        facts.docs = List.of(FakeBuildFacts.doc("Documentation", "s", "FG - Survey"),
                FakeBuildFacts.doc("XSLT", "x13", "FG-Events-V1.3"));
        facts.sources = List.of("FG");
        facts.survey = survey(true, null, List.of(5L), null, "json array");
        facts.mappings = Map.of("x13", FakeBuildFacts.kept("translation", Map.of()));
        facts.translating = List.of(Map.of("name", "FG-V1.2", "uuid", "v12"));
        Map<String, Object> result = status();
        assertThat(next(result).get("step")).isEqualTo("pipeline");
        assertThat(call(result)).isEqualTo(Map.of("tool", "create_pipeline", "arguments", Map.of("build", "b",
                "version_of", "v12", "name", "<the new version's name ('FG-V1.2' with its new version)>")));
        assertThat(String.valueOf(next(result).get("then"))).contains("keep_references");

        // Not surveyed first: the XSLT saved from its mapping is what starts the events stage.
        facts.docs = List.of(FakeBuildFacts.doc("XSLT", "x13", "FG-Events-V1.3"));
        facts.survey = null;
        result = status();
        assertThat(next(result).get("step")).isEqualTo("pipeline");
        assertThat(call(result).get("tool")).isEqualTo("create_pipeline");

        // A feed nothing translates: the best template, as for a new source.
        facts.docs = List.of(FakeBuildFacts.doc("Documentation", "s", "FG - Survey"),
                FakeBuildFacts.doc("XSLT", "x13", "FG-Events-V1.3"));
        facts.survey = survey(true, null, List.of(5L), null, "json array");
        facts.translating = List.of();
        assertThat(call(status()).get("tool")).isEqualTo("find_pipeline_templates");
    }

    @Test
    void theExistingDataAdviceSaysBothRoutesToANextVersionComeAfterTheSurvey() {
        // The copy for a change of parts, and the next version written anew through create_pipeline version_of=: both
        // are offered after the survey, by the catalogue.
        facts.sources = List.of("FG");
        facts.translating = List.of(Map.of("name", "FG-V1.2-Events", "uuid", "prod-ev"));
        assertThat(String.valueOf(next(status()).get("then")))
                .contains("from the existing pipeline (recommended: copied as a new version, its XSLT read back into "
                          + "a mapping and catalogue, its lookups and all; the original isn't touched)")
                .contains("or a translation drafted anew (a new schema version, say: a child of the same template "
                          + "with the new XSLT, and its reference data if the user keeps them)")
                .contains("This build works from data already in Stroom")
                .doesNotContain("are for an events pipeline written anew");
    }

    @Test
    void anExistingFeedWithoutItsSurveyRecordIsStillToSurvey() {
        // An agent deleting the build's survey record to get past the gate on processing mustn't take the plan's
        // covered step with it.
        surveyedFeed();
        facts.docs = facts.docs.stream().filter(doc -> !"s".equals(doc.get("uuid"))).toList();
        facts.survey = null;
        facts.stepped = true;

        assertThat(state(status(), "covered")).isEqualTo("to do");
        assertThat(plan.uncovered("b")).isPresent();
    }

    @Test
    void streamsTheSurveyReadWholeMayBeProcessedBeforeItIsCovered() {
        // Processing the streams the survey read whole isn't refused as the whole feed is.
        surveyedFeed();
        facts.stepped = true;
        facts.survey = survey(false, List.of(), List.of(5L), null, null);
        facts.survey.put(StroomBuildFacts.READ_WHOLE, List.of(5L, 6L));

        assertThat(plan.uncovered("b", List.of(5L, 6L))).isEmpty();
        assertThat(plan.uncovered("b", List.of(5L, 9L))).isPresent();
        assertThat(plan.uncovered("b", List.of())).hasValueSatisfying(why -> assertThat(why)
                .contains("accept_as_is=true"));
    }

    // Processing waits for the build's sample read as sampled, not the survey's saturation (otherwise accept_as_is
    // opens the gate, then reading on, or a stream deleted, shuts it again, and the refusal names no way on).
    @Test
    void theBuildsSampleReadAsSampledOpensProcessingWhateverTheSurveysSaturation() {
        surveyedFeed();
        facts.stepped = true;
        facts.survey = survey(false, List.of(), List.of(5L), null, null);
        facts.sampleVerdict = new SampleGate.Verdict(true, null, Set.of(5L, 6L));

        assertThat(state(status(), "covered")).isEqualTo("done");
        assertThat(plan.uncovered("b")).isEmpty();
    }

    @Test
    void aSampleNotReadAsSampledShutsProcessingSayingWhatIsLeftAndHowToStopEarly() {
        surveyedFeed();
        facts.stepped = true;
        facts.survey = survey(true, List.of(), List.of(5L), null, null);
        facts.sampleVerdict = new SampleGate.Verdict(false, "The survey sample of build 'b' isn't read as sampled "
                                                            + "yet: feed ACME: 1 of the 2 stream(s) ... accept_as_is"
                                                            + "=true (they confirm it).", Set.of(5L));

        assertThat(state(status(), "covered")).isEqualTo("to do");
        assertThat(plan.uncovered("b")).hasValueSatisfying(why -> assertThat(why)
                .startsWith("The survey sample of build 'b' isn't read as sampled yet")
                .contains("accept_as_is=true")
                .endsWith("would go through the mapping's catch-all rules unseen."));
        // A filter over the streams read as sampled goes ahead.
        assertThat(plan.uncovered("b", List.of(5L))).isEmpty();
        assertThat(plan.uncovered("b", List.of(5L, 6L))).isPresent();
    }

    private void surveyedFeed() {
        facts.docs = List.of(FakeBuildFacts.doc("Documentation", "s", "ACME - Survey"),
                FakeBuildFacts.doc("Pipeline", "ev", "ACME-Events"), FakeBuildFacts.doc("XSLT", "x", "X"));
        facts.sources = List.of("ACME");
        facts.stages = Map.of("ev", "translation");
        facts.mappings = Map.of("x", FakeBuildFacts.kept("translation", Map.of()));
    }

    private static Map<String, Object> survey(final boolean saturated,
                                              final Object locations,
                                              final List<Long> streams,
                                              final String sample,
                                              final String format) {
        final Map<String, Object> survey = new LinkedHashMap<>();
        survey.put("saturated", saturated);
        survey.put("locations", locations);
        survey.put("streams", streams);
        survey.put("sample", sample);
        survey.put("format", format);
        return survey;
    }

    private static String jsonLine(final int n, final int size) {
        return "{\"id\": " + n + ", \"action\": \"login\", \"detail\": \"" + "x".repeat(size) + "\"}";
    }

    private Map<String, Object> status() {
        return plan.status("b", null);
    }

    private static Map<?, ?> next(final Map<String, Object> result) {
        return (Map<?, ?>) result.get("next");
    }

    private static Map<?, ?> call(final Map<String, Object> result) {
        return (Map<?, ?>) next(result).get("call");
    }

    private static Map<?, ?> arguments(final Map<String, Object> result) {
        return (Map<?, ?>) call(result).get("arguments");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> argumentMap(final Map<String, Object> result) {
        return (Map<String, Object>) arguments(result);
    }

    private static Object state(final Map<String, Object> result, final String step) {
        return TestBuildPlan.states(result).get(step);
    }
}
