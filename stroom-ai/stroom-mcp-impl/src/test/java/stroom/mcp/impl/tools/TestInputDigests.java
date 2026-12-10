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

import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.draft.GroupCatalogues;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.documentation.shared.DocumentationDoc;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.XsltDoc;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/// The digests of what each of a build's outputs was made from, and the one check naming the input that changed.
class TestInputDigests {

    private static final String BUILD = "acme-v1";

    private final BuildWorld world = new BuildWorld();
    private final EventsFreshness freshness = Mockito.mock(EventsFreshness.class);
    private final InputDigests inputs = new InputDigests(world::records, world::guard, world.documentAccess,
            () -> freshness);

    @Test
    void theSurveysDigestIsOfTheKindsOfEventItFound() {
        final String one = InputDigests.surveyDigest(List.of(state("login")));

        // More of the same kinds (counts, examples) is the same survey; a new kind is not.
        assertThat(InputDigests.surveyDigest(List.of(state("login")))).isEqualTo(one);
        assertThat(InputDigests.surveyDigest(List.of(state("login", "logout")))).isNotEqualTo(one);
        // In any order, and over every feed's survey.
        assertThat(InputDigests.surveyDigest(List.of(state("logout"), state("login"))))
                .isEqualTo(InputDigests.surveyDigest(List.of(state("login", "logout"))));
        assertThat(InputDigests.surveyDigest(List.of())).isNotEqualTo(one);
    }

    @Test
    void aKnownKindsTemplateWidenedLeavesTheSurveyDigestAsItWas() {
        // Seen in the live-data review (2026-12-02): `user root` then `user alice` widened a text template;
        // survey_feed said no new kind, but the digest over the signatures changed and the catalogue reopened.
        final String root = "text:CRON|session opened for user root by <n>";
        final String wider = "text:CRON|session opened for user <*> by <n>";
        final Map<String, Object> before = Map.of("shapes", Map.of(root, Map.of()));
        final Map<String, Object> after = Map.of("shapes", Map.of(root, Map.of(), wider,
                Map.of(SurveyDoc.WIDENS, List.of(root))));
        final Map<String, Object> newKind = Map.of("shapes", Map.of(root, Map.of(), wider,
                Map.of(SurveyDoc.WIDENS, List.of(root)), "text:CRON|(root) CMD (run-parts <*>)", Map.of()));

        assertThat(InputDigests.surveyDigest(List.of(after))).isEqualTo(InputDigests.surveyDigest(List.of(before)));
        assertThat(InputDigests.surveyDigest(List.of(newKind))).isNotEqualTo(InputDigests.surveyDigest(
                List.of(before)));
    }

    @Test
    void theFirstInputThatChangedIsNamed() {
        assertThat(InputDigests.firstChanged(Map.of("survey", "a"), Map.of("survey", "a"))).isEmpty();
        final Map<String, String> kept = new LinkedHashMap<>();
        kept.put("survey", "a");
        kept.put("code", "c");
        assertThat(InputDigests.firstChanged(kept, Map.of("survey", "a", "code", "d"))).contains("code");
        assertThat(InputDigests.firstChanged(kept, Map.of("survey", "b", "code", "d"))).contains("survey");
        // An input that can't be read now isn't judged.
        assertThat(InputDigests.firstChanged(kept, Map.of("survey", "a"))).isEmpty();
        assertThat(InputDigests.said("survey")).contains("found new kinds of event");
    }

    @Test
    void aCatalogueConfirmedOverTheSurveyIsStaleOnceTheSurveyFindsANewKind() {
        final String survey = surveyDoc(state("login"));
        inputs.record(BUILD, InputDigests.CATALOGUE, null, List.of(InputDigests.SURVEY));
        assertThat(inputs.changed(BUILD, InputDigests.CATALOGUE, null)).isEmpty();

        // Read on, more of the same: still current.
        writeSurvey(survey, state("login"));
        assertThat(inputs.changed(BUILD, InputDigests.CATALOGUE, null)).isEmpty();

        writeSurvey(survey, state("login", "logout"));
        final Optional<InputDigests.Changed> changed = inputs.changed(BUILD, InputDigests.CATALOGUE, null);

        assertThat(changed).map(InputDigests.Changed::input).contains(InputDigests.SURVEY);
        // Confirmed again: current.
        inputs.record(BUILD, InputDigests.CATALOGUE, null, List.of(InputDigests.SURVEY));
        assertThat(inputs.changed(BUILD, InputDigests.CATALOGUE, null)).isEmpty();
    }

    @Test
    void aConfirmedCatalogueReopensOnlyForNewKindsNothingInItRecognises() {
        // Decided by the user 2026-12-07: any new kind reopened the confirmed catalogue, and build_translation_xslt
        // refused; now only the new kinds no event type or drop rule takes do (to the catch-all's form), judged from
        // the survey's examples of them, no stream read.
        final String notes = world.inBuild(BUILD, DocumentationDoc.TYPE, "ACME - Source notes", "notes").getUuid();
        final Map<String, Object> sessions = mapOf("type_id", "Authenticate-Session", "title", "Session",
                "description", "A user's session started or ended", "event_detail", "Authenticate", "action",
                "Logon", "recognised_by", List.of(Map.of("when", List.of(Map.of("field", "action", "one_of",
                        List.of("login", "logout"))))), "basis", "user_confirmed", "confidence", "high", "status",
                "confirmed");
        catalogueNotes(notes, sessions, Map.of("status", "confirmed", "caught", Map.of()), null);
        final String survey = surveyDoc(examples(state("login"), "login"));
        inputs.record(BUILD, InputDigests.CATALOGUE, null, List.of(InputDigests.SURVEY));

        // A new kind the catalogue's event type recognises: the survey changed, the catalogue stands.
        writeSurvey(survey, examples(state("login", "logout"), "login", "logout"));
        assertThat(inputs.changed(BUILD, InputDigests.CATALOGUE, null)).map(InputDigests.Changed::input)
                .contains(InputDigests.SURVEY);
        assertThat(inputs.catalogueReopened(BUILD)).isEmpty();

        // One nothing recognises: reopened, naming it.
        writeSurvey(survey, examples(state("login", "logout", "purge"), "login", "logout", "purge"));
        assertThat(inputs.catalogueReopened(BUILD)).map(InputDigests.Changed::said).hasValueSatisfying(said ->
                assertThat(said).isEqualTo("the survey found 1 new kind(s) of event that no event type or drop rule "
                                           + "recognises (kv:action=purge)"));
    }

    @Test
    void aVerdictIsJudgedOnceWhileNeitherTheSurveyNorTheCatalogueChanges() {
        // A plan status is computed on build_status and many tool results: judged again only when what it is judged
        // from changes.
        final String notes = world.inBuild(BUILD, DocumentationDoc.TYPE, "ACME - Source notes", "notes").getUuid();
        catalogueNotes(notes, eventType("login"), Map.of("status", "confirmed", "caught", Map.of()), null);
        final String survey = surveyDoc(examples(state("login"), "login"));
        inputs.record(BUILD, InputDigests.CATALOGUE, null, List.of(InputDigests.SURVEY));
        writeSurvey(survey, examples(state("login", "logout"), "login", "logout"));

        final long before = NewSurveyKinds.JUDGED.get();
        assertThat(inputs.catalogueReopened(BUILD)).isPresent();
        assertThat(inputs.catalogueReopened(BUILD)).isPresent();
        assertThat(NewSurveyKinds.JUDGED.get() - before).isOne();

        // The survey changed: judged again.
        writeSurvey(survey, examples(state("login", "logout", "purge"), "login", "logout", "purge"));
        assertThat(inputs.catalogueReopened(BUILD)).isPresent();
        assertThat(NewSurveyKinds.JUDGED.get() - before).isEqualTo(2);

        // The catalogue changed (logout now recognised, purge not): judged again.
        catalogueNotes(notes, eventType("logout"), Map.of("status", "confirmed", "caught", Map.of()), null);
        assertThat(inputs.catalogueReopened(BUILD)).isPresent();
        assertThat(NewSurveyKinds.JUDGED.get() - before).isEqualTo(3);
        assertThat(inputs.catalogueReopened(BUILD)).isPresent();
        assertThat(NewSurveyKinds.JUDGED.get() - before).isEqualTo(3);
    }

    @Test
    void aCatalogueWhoseKindsWereNotKeptReopensOnAnyNewKindAsBefore() {
        final String notes = world.inBuild(BUILD, DocumentationDoc.TYPE, "ACME - Source notes", "notes").getUuid();
        catalogueNotes(notes, eventType("login"), Map.of("status", "confirmed", "caught", Map.of()), null);
        final String survey = surveyDoc(examples(state("login"), "login"));
        world.records().rememberInputDigests(BUILD, InputDigests.CATALOGUE, Map.of(InputDigests.SURVEY,
                InputDigests.surveyDigest(List.of(examples(state("login"), "login")))));

        writeSurvey(survey, examples(state("login", "logout"), "login", "logout"));

        assertThat(inputs.catalogueReopened(BUILD)).map(InputDigests.Changed::input).contains(InputDigests.SURVEY);
    }

    @Test
    void aDocumentationIsStaleOnceItsPipelinesCodeChanges() {
        world.inBuild(BUILD, PipelineDoc.TYPE, "ACME-Events", "p");
        surveyDoc(state("login"));
        Mockito.when(freshness.codeDigest("p")).thenReturn(Optional.of("c1"));
        inputs.record(BUILD, InputDigests.documentation("p"), "p", List.of(InputDigests.SURVEY,
                InputDigests.CODE));
        assertThat(inputs.buildOf("p")).contains(BUILD);
        assertThat(inputs.changed(BUILD, InputDigests.documentation("p"), "p")).isEmpty();

        Mockito.when(freshness.codeDigest("p")).thenReturn(Optional.of("c2"));

        assertThat(inputs.changed(BUILD, InputDigests.documentation("p"), "p"))
                .map(InputDigests.Changed::input).contains(InputDigests.CODE);
        // Code that can't be read isn't judged.
        Mockito.when(freshness.codeDigest("p")).thenReturn(Optional.empty());
        assertThat(inputs.changed(BUILD, InputDigests.documentation("p"), "p")).isEmpty();
    }

    @Test
    void anIndexPlanIsStaleOnceTheTranslationMappingChanges() {
        world.inBuild(BUILD, XsltDoc.TYPE, "ACME-Translation", "x");
        translationMapping("x", Map.of("events", List.of("login")));
        inputs.record(BUILD, InputDigests.indexPlan("acme-v1"), null, List.of(InputDigests.MAPPING));
        assertThat(inputs.changed(BUILD, InputDigests.indexPlan("acme-v1"), null)).isEmpty();

        translationMapping("x", Map.of("events", List.of("login", "logout")));

        assertThat(inputs.changed(BUILD, InputDigests.indexPlan("acme-v1"), null))
                .map(InputDigests.Changed::said).contains("the translation's current mapping");
    }

    @Test
    void aTranslationIsStaleOnceTheCatalogueIsConfirmedAgainWithOtherContent() {
        final String notes = world.inBuild(BUILD, DocumentationDoc.TYPE, "ACME - Source notes", "notes").getUuid();
        catalogueNotes(notes, eventType("login"), Map.of("status", "confirmed"), null);
        inputs.record(BUILD, InputDigests.translation("x"), null, List.of(InputDigests.CATALOGUE_CONTENT));
        assertThat(inputs.changed(BUILD, InputDigests.translation("x"), null)).isEmpty();

        // Checked again over more streams: the shapes caught and the feeds checked are counts, not content.
        catalogueNotes(notes, eventType("login"), Map.of("status", "confirmed", "caught", Map.of("kv:a", 3)),
                List.of("ACME"));
        assertThat(inputs.changed(BUILD, InputDigests.translation("x"), null)).isEmpty();

        // Confirmed again with another way of recognising it.
        catalogueNotes(notes, eventType("logon"), Map.of("status", "confirmed"), null);
        assertThat(inputs.changed(BUILD, InputDigests.translation("x"), null))
                .map(InputDigests.Changed::said).contains("the catalogue was confirmed again with other event types "
                                                          + "or ways");
        // Saved again: current.
        inputs.record(BUILD, InputDigests.translation("x"), null, List.of(InputDigests.CATALOGUE_CONTENT));
        assertThat(inputs.changed(BUILD, InputDigests.translation("x"), null)).isEmpty();
    }

    @Test
    void aTranslationSavedWithNoCatalogueIsNotJudged() {
        inputs.record(BUILD, InputDigests.translation("x"), null, List.of(InputDigests.CATALOGUE_CONTENT));

        assertThat(world.records().inputDigests(BUILD, InputDigests.translation("x"))).isEmpty();
        assertThat(InputDigests.catalogueDigest(null)).isNull();
    }

    @Test
    void anOutputWithNothingKeptOrNoBuildIsNotJudged() {
        surveyDoc(state("login"));

        // Made before its inputs were kept.
        assertThat(inputs.changed(BUILD, InputDigests.CATALOGUE, null)).isEmpty();
        assertThat(inputs.changed(null, InputDigests.CATALOGUE, null)).isEmpty();
        inputs.record(null, InputDigests.CATALOGUE, null, List.of(InputDigests.SURVEY));
        assertThat(world.records().inputDigests(BUILD, InputDigests.CATALOGUE)).isEmpty();
    }

    // A survey state that found these kinds of event.
    private static Map<String, Object> state(final String... kinds) {
        final Map<String, Object> shapes = new LinkedHashMap<>();
        for (final String kind : kinds) {
            shapes.put("kv:action=" + kind, mapOf("count", 1L, "streams", new ArrayList<>(List.of(1L)),
                    "examples", new ArrayList<>()));
        }
        return mapOf("feed", "ACME", "format", "key value", "streams_read", new ArrayList<>(List.of(1L)),
                "surveys", new ArrayList<>(), "saturated", true, "shapes", shapes);
    }

    // The state with an example record of each kind, `{"action": "<kind>", "user": "bob"}`.
    @SuppressWarnings("unchecked")
    private static Map<String, Object> examples(final Map<String, Object> state, final String... kinds) {
        final Map<String, Object> shapes = (Map<String, Object>) state.get("shapes");
        for (final String kind : kinds) {
            final Map<String, Object> shape = (Map<String, Object>) shapes.get("kv:action=" + kind);
            final String text = "{\"action\": \"" + kind + "\", \"user\": \"bob\"}";
            shape.put("examples", new ArrayList<>(List.of(mapOf("text", text, "location", mapOf("stream", 1L,
                    "part", 0L, "record", 0L)))));
        }
        return state;
    }

    // The build's survey doc, holding the state.
    private String surveyDoc(final Map<String, Object> state) {
        final String uuid = world.inBuild(BUILD, DocumentationDoc.TYPE, SurveyDoc.docName("ACME"), "survey")
                .getUuid();
        writeSurvey(uuid, state);
        return uuid;
    }

    private void writeSurvey(final String uuid, final Map<String, Object> state) {
        world.docs.put(uuid, DocumentationDoc.builder().uuid(uuid).name(SurveyDoc.docName("ACME")).version("v0")
                .data(SurveyDoc.render(state)).build());
    }

    // An event type recognised by action = the value given.
    private static Map<String, Object> eventType(final String action) {
        return mapOf("type_id", "Authenticate-Logon", "title", "Logon", "description", "A user logged on",
                "event_detail", "Authenticate", "action", "Logon", "recognised_by", List.of(Map.of("when",
                        List.of(Map.of("field", "action", "equals", action)))), "basis", "user_confirmed",
                "confidence", "high", "status", "confirmed");
    }

    // The source notes doc, holding a catalogue of the one event type.
    private void catalogueNotes(final String uuid,
                                final Map<String, Object> type,
                                final Map<String, Object> catchAll,
                                final List<String> checkedFeeds) {
        final Map<String, Object> block = mapOf("source", "ACME", "fields", List.of(), "event_types", List.of(type),
                "catch_all", catchAll);
        if (checkedFeeds != null) {
            block.put("checked_feeds", checkedFeeds);
        }
        world.docs.put(uuid, DocumentationDoc.builder().uuid(uuid).name("ACME - Source notes").version("v0")
                .data("# ACME source notes\n\n" + SourceNotes.block(GroupCatalogues.stored(block)) + "\n").build());
    }

    // The XSLT, keeping this translation mapping.
    private void translationMapping(final String uuid, final Map<String, Object> mapping) {
        world.docs.put(uuid, XsltDoc.builder().uuid(uuid).name("ACME-Translation").version("v0")
                .description(KeptMapping.withMapping("", KeptMapping.TRANSLATION, Map.of("mapping", mapping)))
                .build());
    }

    private static Map<String, Object> mapOf(final Object... keysAndValues) {
        final Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return map;
    }
}
