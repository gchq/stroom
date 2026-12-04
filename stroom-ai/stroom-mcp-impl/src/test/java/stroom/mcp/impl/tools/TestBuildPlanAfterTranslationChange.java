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

/// The plan after a translation change (decided by the user, 2026-12-01): step, reprocess, check_events, then the
/// documentation; and the check's failure holding the build to the translation. From external test note 8 and eval
/// 142, where the old Events were checked and documented as current.
class TestBuildPlanAfterTranslationChange {

    private final FakeBuildFacts facts = new FakeBuildFacts();
    private final Consent consent = new Consent(() -> Mockito.mock(AiAuditLog.class));
    private final BuildWorld world = new BuildWorld();
    private final BuildPlan plan = new BuildPlan(facts, world.guard(), consent, new BuildMemory());

    @Test
    void aChangedTranslationsEventsAreMadeAnewByReprocessingTheirRawStreams() {
        documentedBuild();
        // The translation changed and stepped clean again: its only Events were made before (EventsFreshness), so
        // none are current and their raw stream is to reprocess.
        facts.events = List.of();
        facts.eventsLeftOut = List.of(9L);
        facts.staleRaw = List.of(7L);
        facts.validated = false;

        final Map<String, Object> status = plan.status("b", null);
        final Map<?, ?> next = (Map<?, ?>) status.get("next");

        assertThat(TestBuildPlan.states(status)).containsEntry("processed", "to do");
        assertThat(next.get("step")).isEqualTo("processed");
        assertThat(String.valueOf(next.get("call"))).startsWith("{tool=reprocess_streams,").contains("stream_ids=[7]");
        // Checked, then documented: in that order.
        final String then = String.valueOf(next.get("then"));
        assertThat(then.indexOf("check_events")).isGreaterThan(-1).isLessThan(then.indexOf("documentation"));
    }

    @Test
    void someRawStreamsStillToReprocessKeepProcessingToDo() {
        documentedBuild();
        facts.events = List.of(10L);
        facts.staleRaw = List.of(8L);

        final Map<String, Object> status = plan.status("b", null);

        assertThat(TestBuildPlan.states(status)).containsEntry("processed", "to do");
        assertThat(String.valueOf(((Map<?, ?>) status.get("next")).get("call"))).contains("stream_ids=[8]");
    }

    @Test
    void afterSteppingADocumentedTranslationTheReprocessAndCheckComeBeforeItsDocumentation() {
        documentedBuild();
        facts.stepped = false;

        final Map<?, ?> next = (Map<?, ?>) plan.status("b", null).get("next");

        assertThat(next.get("step")).isEqualTo("stepped");
        final String then = String.valueOf(next.get("then"));
        // Before: "then update its documentation" straight after stepping.
        assertThat(then.indexOf("reprocess_streams")).isGreaterThan(-1).isLessThan(then.indexOf("check_events"));
        assertThat(then.indexOf("check_events")).isLessThan(then.indexOf("update its documentation"));
    }

    @Test
    void aFailedCheckOfTheCurrentCodeSendsTheBuildBackToTheTranslation() {
        documentedBuild();
        facts.validated = false;
        facts.checkFailed = List.of(9L);

        final Map<?, ?> next = (Map<?, ?>) plan.status("b", null).get("next");

        assertThat(next.get("step")).isEqualTo("validated");
        assertThat(String.valueOf(next.get("call"))).startsWith("{tool=build_translation_xslt,");
        assertThat(String.valueOf(next.get("then"))).contains("reprocess_streams")
                .contains("Indexing is refused until it passes");
    }

    // An Elasticsearch build of an events pipeline for a new source, processed, checked and documented, the
    // indexing stage not started.
    private void documentedBuild() {
        final List<Map<String, Object>> docs = new ArrayList<>();
        docs.add(FakeBuildFacts.doc("Feed", "f", "ACME"));
        docs.add(FakeBuildFacts.doc("Documentation", "s", "ACME - Survey"));
        docs.add(FakeBuildFacts.doc("TextConverter", "tc", "ACME-CSV"));
        docs.add(FakeBuildFacts.doc("XSLT", "x", "ACME-Translation"));
        docs.add(FakeBuildFacts.doc("Pipeline", "ev", "ACME-Events"));
        docs.add(FakeBuildFacts.doc("Documentation", "d", "ACME-Events"));
        facts.docs = docs;
        facts.ownRaw = List.of(7L, 8L);
        facts.mappings = Map.of("x", FakeBuildFacts.kept("translation", Map.of()));
        facts.stages = Map.of("ev", "translation");
        facts.events = List.of(9L);
        facts.profiler = text -> FakeBuildFacts.profileOf("delimited");
        facts.stepped = true;
        facts.validated = true;
        final Map<String, Object> survey = new LinkedHashMap<>();
        survey.put("saturated", true);
        survey.put("streams", List.of(7L));
        facts.survey = survey;
    }
}
