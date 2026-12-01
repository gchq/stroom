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
