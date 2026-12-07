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

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The plan reopens only the step whose output an input changed under: the pipeline whose documentation a check
/// names, not every documentation step (seen in a probe, 2026-12-01: a stale indexing pipeline's documentation left
/// its own step done and reopened the events pipeline's), and the documentation once the survey it was made over
/// found new kinds of event (external test note 7, 2026-12-01: the user had the survey expanded after the
/// documentation, and the plan never said it was out of date).
class TestBuildPlanReopening {

    private static final String STALE_INDEXING = "Pipeline 'ACME-Indexing': the documentation's Field mapping "
                                                 + "predates the current mapping or XSLT (write_documentation ...)";
    // What BuildChecks says once the survey an events pipeline's documentation was made over found new kinds.
    private static final String SURVEY_GREW = "Pipeline 'ACME-Events': the documentation predates the survey (it "
                                              + "found new kinds of event since) (write_documentation ...)"
                                              + BuildChecks.BLOCKS;

    private final FakeBuildFacts facts = new FakeBuildFacts();
    private final Consent consent = new Consent(() -> Mockito.mock(AiAuditLog.class));
    private final BuildWorld world = new BuildWorld();
    private final BuildPlan plan = new BuildPlan(facts, world.guard(), consent, new BuildMemory());

    @Test
    void aStaleIndexingDocumentationReopensItsOwnStep() {
        indexedAndDocumentedBuild();
        assertThat(TestBuildPlan.states(plan.status("b", null))).containsEntry("index_documented", "done");

        facts.checks = List.of(STALE_INDEXING);
        final Map<String, Object> states = TestBuildPlan.states(plan.status("b", null));

        assertThat(states).containsEntry("index_documented", "to do");
    }

    @Test
    void aStaleIndexingDocumentationLeavesTheEventsPipelinesDocumentationDone() {
        indexedAndDocumentedBuild();
        facts.checks = List.of(STALE_INDEXING);

        final Map<String, Object> states = TestBuildPlan.states(plan.status("b", null));

        assertThat(states).containsEntry("documented", "done");
    }

    @Test
    void aSurveyThatFoundNewKindsOfEventReopensTheEventsPipelinesDocumentation() {
        indexedAndDocumentedBuild();
        facts.checks = List.of(SURVEY_GREW);

        final Map<String, Object> states = TestBuildPlan.states(plan.status("b", null));

        assertThat(states).containsEntry("documented", "to do").containsEntry("index_documented", "done");
    }

    @Test
    void aChangedTranslationIsReprocessedBeforeItsEventsAreCheckedAndDocumented() {
        // External test note 8 (2026-12-01): the mapping changed with the expanded survey and was stepped clean
        // again, its Events those of the XSLT before; the plan steered documentation before any reprocess.
        indexedAndDocumentedBuild();
        final List<Map<String, Object>> docs = new ArrayList<>(facts.docs);
        docs.addFirst(FakeBuildFacts.doc("Feed", "f", "ACME"));
        facts.docs = docs;
        facts.sources = List.of();
        facts.ownRaw = List.of(7L);
        // Its Events made by the XSLT before (StroomBuildFacts.eventsStreams, EventsFreshness).
        facts.staleRaw = List.of(7L);
        facts.validated = false;
        facts.verified = false;
        facts.agreementProblem = "not agreed";
        facts.checks = List.of("Pipeline 'ACME-Events': the documentation's Field mapping predates the current "
                               + "mapping or XSLT (write_documentation ...)" + BuildChecks.BLOCKS);

        final Map<?, ?> next = (Map<?, ?>) plan.status("b", null).get("next");

        // Reprocessed first, then checked, then documented (lane 5a).
        assertThat(next.get("step")).isEqualTo("processed");
        assertThat(String.valueOf(next)).contains("reprocess_streams");
    }

    @Test
    void aCatalogueConfirmedOverAnEarlierSurveyIsToDoAgainWithWhy() {
        indexedAndDocumentedBuild();
        facts.catalogueStale = "The catalogue was confirmed before the survey (it found new kinds of event since)";

        final Map<String, Object> status = plan.status("b", null);

        assertThat(TestBuildPlan.states(status)).containsEntry("catalogue", "to do")
                .containsEntry("documented", "done").containsEntry("stepped", "done");
        final Map<?, ?> next = (Map<?, ?>) status.get("next");
        assertThat(next.get("step")).isEqualTo("catalogue");
        assertThat(next.get("why")).isEqualTo(facts.catalogueStale);
        assertThat(String.valueOf(((Map<?, ?>) status.get(BuildPlan.REOPENED)).keySet())).isEqualTo("[catalogue]");
        // A translation saved now waits for it, saying why.
        assertThat(plan.uncatalogued("b")).get().asString().contains("catalogue is to do again",
                "found new kinds of event since");
    }

    @Test
    void theStepsAfterAReopenedCatalogueAreSaidToBeDoneBeforeItReopened() {
        // Decided by the user 2026-12-07: their state stays done (the plan's readers go by it), with a note.
        indexedAndDocumentedBuild();
        facts.catalogueStale = "The catalogue was confirmed before the survey (it found new kinds of event since)";

        final List<Map<String, Object>> steps = steps(plan.status("b", null));

        assertThat(steps).filteredOn(step -> "stepped".equals(step.get("step"))).singleElement()
                .satisfies(step -> assertThat(step).containsEntry("state", "done")
                        .containsEntry(BuildPlan.STATE_NOTE, BuildPlan.DONE_BEFORE_REOPENED));
        // Before the catalogue's step, and the catalogue's own: no note.
        assertThat(steps).filteredOn(step -> "catalogue".equals(step.get("step")) || "surveyed".equals(
                step.get("step"))).allSatisfy(step -> assertThat(step).doesNotContainKey(BuildPlan.STATE_NOTE));
        assertThat(plan.plannedSteps("b")).allSatisfy(step -> assertThat(step)
                .doesNotContainKey(BuildPlan.STATE_NOTE));
        // Not reopened: no note.
        facts.catalogueStale = null;
        assertThat(steps(plan.status("b", null))).allSatisfy(step -> assertThat(step)
                .doesNotContainKey(BuildPlan.STATE_NOTE));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> steps(final Map<String, Object> status) {
        return (List<Map<String, Object>>) status.get("steps");
    }

    @Test
    void documentedEventTypesTheUserHasNotSettledShowTheCatalogueStepWithWhy() {
        // Decided by the user (2026-12-05): the step shows while documented event types have no record in the
        // sample and the user hasn't chosen to search for them, keep them or leave them out.
        indexedAndDocumentedBuild();
        facts.documentedUnsettled = "2 documented event type(s) have no record in the sample and the user hasn't "
                                    + "settled them";

        final Map<String, Object> status = plan.status("b", null);

        assertThat(TestBuildPlan.states(status)).containsEntry("catalogue", "to do");
        final Map<?, ?> next = (Map<?, ?>) status.get("next");
        assertThat(next.get("step")).isEqualTo("catalogue");
        assertThat(next.get("why")).isEqualTo(facts.documentedUnsettled);

        // Settled (kept, left out or found): the step is done again, nothing blocks.
        facts.documentedUnsettled = null;
        assertThat(TestBuildPlan.states(plan.status("b", null))).containsEntry("catalogue", "done");
    }

    @Test
    void aStaleCatalogueIsSaidBeforeDocumentedEventTypesUnsettled() {
        indexedAndDocumentedBuild();
        facts.catalogueStale = "The catalogue was confirmed before the survey (it found new kinds of event since)";
        facts.documentedUnsettled = "2 documented event type(s) have no record in the sample";

        final Map<?, ?> next = (Map<?, ?>) plan.status("b", null).get("next");

        assertThat(next.get("why")).isEqualTo(facts.catalogueStale);
    }

    @Test
    void anIndexPlanMadeBeforeTheTranslationChangedReopensTheIndexingPipelineStep() {
        indexedAndDocumentedBuild();
        facts.checks = List.of("Pipeline 'ACME-Indexing': the index plan for 'acme-v1' predates the translation's "
                               + "current mapping, so the Events may hold fields it doesn't place: "
                               + "draft_index_mapping again over the current Events, then save_xslt uuid=ixx "
                               + "index_plan=<that plan>");

        final Map<String, Object> status = plan.status("b", null);

        assertThat(TestBuildPlan.states(status)).containsEntry("indexing_pipeline", "to do")
                .containsEntry("index_documented", "done").containsEntry("documented", "done");
        assertThat(String.valueOf(((Map<?, ?>) status.get(BuildPlan.REOPENED)).get("indexing_pipeline")))
                .contains("the index plan for 'acme-v1' predates");
        // Its call, once it is next: the plan drafted again over the current Events, the XSLT saved from it.
        final BuildPlan.NextCall call = BuildPlan.nextCall("indexing_pipeline", new BuildPlan.CallArgs("b",
                List.of(), List.of(7L), List.of(9L), "ev", "ix", "stale_plan", null, List.of(), false, null, null,
                "ixx", null, null, null, null));
        assertThat(String.valueOf(call.call())).contains("draft_index_mapping");
        assertThat(call.then()).contains("save_xslt uuid=ixx index_plan=");
    }

    @Test
    void aTranslationSavedBeforeTheCatalogueChangedIsToDoAgainWithWhy() {
        // Decided by the user (2026-12-02): the catalogue confirmed again with other content reopens the
        // translation; the reprocess, check and documentation follow from its code once it is saved again.
        indexedAndDocumentedBuild();
        facts.translationStale = "The translation XSLT x was saved before the catalogue was confirmed again";

        final Map<String, Object> status = plan.status("b", null);

        assertThat(facts.translationsJudged).containsExactly("x");
        assertThat(TestBuildPlan.states(status)).containsEntry("catalogue", "done")
                .containsEntry("translation", "to do").containsEntry("stepped", "done");
        final Map<?, ?> next = (Map<?, ?>) status.get("next");
        assertThat(next.get("step")).isEqualTo("translation");
        assertThat(next.get("why")).isEqualTo(facts.translationStale);
        assertThat(String.valueOf(((Map<?, ?>) status.get(BuildPlan.REOPENED)).keySet())).isEqualTo("[translation]");
    }

    @Test
    void aCatalogueToDoAgainComesBeforeTheTranslationItChanges() {
        // The catalogue reopened (the survey found new kinds): its step first, the translation judged once the
        // catalogue is confirmed again.
        indexedAndDocumentedBuild();
        facts.catalogueStale = "The catalogue was confirmed before the survey (it found new kinds of event since)";
        facts.translationStale = "The translation XSLT x was saved before the catalogue was confirmed again";

        final Map<String, Object> status = plan.status("b", null);

        assertThat(((Map<?, ?>) status.get("next")).get("step")).isEqualTo("catalogue");
        assertThat(String.valueOf(((Map<?, ?>) status.get(BuildPlan.REOPENED)).keySet())).isEqualTo("[catalogue]");
    }

    @Test
    void nothingIsReopenedWhileTheOutputsAreCurrent() {
        indexedAndDocumentedBuild();

        final Map<String, Object> status = plan.status("b", null);

        assertThat(status).doesNotContainKey(BuildPlan.REOPENED);
        assertThat(TestBuildPlan.states(status)).containsEntry("catalogue", "done")
                .containsEntry("indexing_pipeline", "done");
    }

    // An Elasticsearch build of an events pipeline for the existing feed ACME, indexed, verified, agreed and
    // documented throughout.
    private void indexedAndDocumentedBuild() {
        facts.sources = List.of("ACME");
        facts.docs = List.of(FakeBuildFacts.doc("Documentation", "s", "ACME - Survey"),
                FakeBuildFacts.doc("TextConverter", "tc", "ACME-CSV"),
                FakeBuildFacts.doc("XSLT", "x", "ACME-Translation"),
                FakeBuildFacts.doc("Pipeline", "ev", "ACME-Events"),
                FakeBuildFacts.doc("Documentation", "d", "ACME-Events"),
                FakeBuildFacts.doc("ElasticIndex", "ix-doc", "ACME-V1"),
                FakeBuildFacts.doc("Pipeline", "ix", "ACME-Indexing"),
                FakeBuildFacts.doc("Documentation", "di", "ACME-Indexing"));
        facts.mappings = Map.of("x", FakeBuildFacts.kept("translation", Map.of()));
        facts.stages = Map.of("ev", "translation", "ix", "indexing");
        facts.events = List.of(9L);
        facts.profiler = text -> FakeBuildFacts.profileOf("delimited");
        facts.stepped = true;
        facts.validated = true;
        facts.verified = true;
        facts.destinations = Map.of("ix", Map.of("index name", "acme-v1", "cluster", "ES"));
        facts.agreementProblem = null;
        facts.filters = List.of();
        final Map<String, Object> survey = new LinkedHashMap<>();
        survey.put("saturated", true);
        survey.put("streams", List.of(7L));
        facts.survey = survey;
    }
}
