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

import stroom.ai.impl.AiConfig;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.docref.DocRef;
import stroom.docstore.api.DocFinder;
import stroom.documentation.shared.DocumentationDoc;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.TextConverterDoc;
import stroom.pipeline.shared.XsltDoc;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/// What promotion checks: a clean step of the pipeline's current code (recorded in the build's record by stepping),
/// and docs.
class TestBuildChecks {

    private static final String BUILD = "acme-v1";

    private final BuildWorld world = new BuildWorld();
    private final IndexTemplateAgreements agreements = new IndexTemplateAgreements(world.pipelineShapes,
            world.documentAccess);
    private final KeptMappings keptMappings = new KeptMappings(world.pipelineShapes, world.documentAccess);

    @BeforeEach
    void setUp() {
        for (final String uuid : List.of("p", "q")) {
            PipelineLayers.given(world.pipelineService, uuid, PipelineLayers.of(
                    PipelineLayers.layer("t")
                            .chain("dsParser", "DSParser", "translationFilter", "XSLTFilter")
                            .property("dsParser", "textConverter", new DocRef(TextConverterDoc.TYPE, "tc", "shared")),
                    PipelineLayers.layer(uuid)
                            .property("translationFilter", "xslt", new DocRef(XsltDoc.TYPE, "x", "Acme"))));
        }
        world.docs.put("x", XsltDoc.builder().uuid("x").name("Acme").data("<xsl:stylesheet>v1</xsl:stylesheet>")
                .build());
        world.inBuild(BUILD, PipelineDoc.TYPE, "Acme", "p");
        world.inBuild(BUILD, PipelineDoc.TYPE, "Other", "q");
    }

    @Test
    void buildChecksNameWhatIsMissing() {
        world.records().recordPassed(new DocRef(PipelineDoc.TYPE, "p", "Acme"), BuildRecords.STEPPED, null, null);
        final List<Map<String, Object>> docs = List.of(
                FakeBuildFacts.doc(PipelineDoc.TYPE, "p", "Acme"),
                FakeBuildFacts.doc(PipelineDoc.TYPE, "q", "Other"),
                FakeBuildFacts.doc(DocumentationDoc.TYPE, "d", "Other"));
        assertThat(checks(Mockito.mock(GeneratedDrift.class)).checks(docs)).containsExactly(
                "Pipeline 'Acme': no documentation (write_documentation)",
                "Pipeline 'Other': no clean step_sample or step_records of its current code is recorded");
    }

    // Eval case 152 (2026-12-05): the user attached the vendor's event reference, the new event types were proposed
    // from it (basis documentation), and it was never kept with the source.
    @Test
    void eventTypesFromDocumentationTheNotesDontKeepHoldPromotionUntilRecorded() {
        final List<Map<String, Object>> docs = List.of(FakeBuildFacts.doc(DocumentationDoc.TYPE, "n",
                "Acme - Source notes"));
        final BuildChecks checks = checks(Mockito.mock(GeneratedDrift.class));
        notes(Map.of("event_types", List.of(type("Authenticate-Logon", "draft"),
                type("Authenticate-ForcedLogoff", "documentation"), type("Authenticate-Refused", "documentation"))));

        assertThat(checks.documentationNotKept(docs)).hasValueSatisfying(said -> assertThat(said)
                .startsWith("Source notes 'Acme - Source notes': event type(s) Authenticate-ForcedLogoff, "
                            + "Authenticate-Refused rest on vendor documentation")
                .contains("record_source_notes build=<this build> with documents=", "references=")
                .endsWith(BuildChecks.BLOCKS));
        assertThat(checks.checks(docs)).singleElement().asString().endsWith(BuildChecks.BLOCKS);

        // Kept verbatim (documents), or referenced (a Stroom doc or web link): nothing to say.
        notes(Map.of("event_types", List.of(type("Authenticate-ForcedLogoff", "documentation")), "documents",
                List.of("Acme - Reference - Event codes")));
        assertThat(checks.documentationNotKept(docs)).isEmpty();
        notes(Map.of("event_types", List.of(type("Authenticate-ForcedLogoff", "documentation")), "references",
                List.of("https://vendor.example/event-codes")));
        assertThat(checks.documentationNotKept(docs)).isEmpty();
        // No event type from documentation: nothing to keep.
        notes(Map.of("event_types", List.of(type("Authenticate-Logon", "agent_knowledge"))));
        assertThat(checks.documentationNotKept(docs)).isEmpty();
        // A source type group's catalogue's event types count too.
        notes(Map.of("catalogues", List.of(Map.of("group", "Messaging", "event_types",
                List.of(type("Send-Mail", "documentation"))))));
        assertThat(checks.documentationNotKept(docs)).hasValueSatisfying(said -> assertThat(said)
                .contains("event type(s) Send-Mail rest on"));
        // Notes without a block, or no notes doc: nothing to say.
        world.docs.put("n", DocumentationDoc.builder().uuid("n").name("Acme - Source notes").data("# Notes")
                .build());
        assertThat(checks.documentationNotKept(docs)).isEmpty();
        assertThat(checks.documentationNotKept(List.of(FakeBuildFacts.doc(PipelineDoc.TYPE, "p", "Acme"))))
                .isEmpty();
    }

    private void notes(final Map<String, Object> block) {
        world.docs.put("n", DocumentationDoc.builder().uuid("n").name("Acme - Source notes")
                .data("# Acme source notes\n\n" + SourceNotes.block(block) + "\n").build());
    }

    private static Map<String, Object> type(final String typeId, final String basis) {
        return Map.of("type_id", typeId, "basis", basis);
    }

    @Test
    void aProductionVersionImportingADeletedModuleIsSaid() {
        // Seen in chat 192: production's 'Messaging V1.0' XSLT imported the feed's common module, deleted with its
        // folder by the user; the build made a new one for V1.1 and nothing said V1.0 would fail.
        final String common = "2033ac23-1111-4222-8333-944455556666";
        final String folder = world.folder("System/Feeds/Azure").uuid;
        world.add(XsltDoc.TYPE, "Azure-Audit-V1.0-EVENTS Messaging V1.0", folder, "x10");
        world.docs.put("x10", XsltDoc.builder().uuid("x10").name("Azure-Audit-V1.0-EVENTS Messaging V1.0")
                .data("<xsl:stylesheet><xsl:import href=\"uuid='" + common + "', name='Azure-Audit-V1.0-EVENTS "
                      + "common'\"/></xsl:stylesheet>").build());
        world.add(PipelineDoc.TYPE, "Azure-Audit-V1.0-EVENTS Messaging V1.0", folder, "p10");
        PipelineLayers.given(world.pipelineService, "p10", PipelineLayers.of(
                PipelineLayers.layer("t").chain("dsParser", "DSParser", "translationFilter", "XSLTFilter"),
                PipelineLayers.layer("p10").property("translationFilter", "xslt", new DocRef(XsltDoc.TYPE, "x10",
                        "Azure-Audit-V1.0-EVENTS Messaging V1.0"))));
        world.records().recordPassed(new DocRef(PipelineDoc.TYPE, "p", "Acme"), BuildRecords.STEPPED, null, null);
        final List<Map<String, Object>> docs = List.of(FakeBuildFacts.doc(PipelineDoc.TYPE, "p", "Acme",
                "version_of", "p10"), FakeBuildFacts.doc(DocumentationDoc.TYPE, "d", "Acme"));

        // The pipelines' XSLTs read as the user reads them.
        final PipelineShapes shapes = PipelineLayers.shapes(world.pipelineService, new AiConfig(),
                world.documentAccess, Mockito.mock(DocFinder.class));
        final BuildChecks checks = new BuildChecks(world.records(), shapes, agreements, keptMappings,
                world.documentAccess, Mockito.mock(GeneratedDrift.class));

        assertThat(checks.checks(docs)).singleElement().asString()
                .contains("Production pipeline 'Azure-Audit-V1.0-EVENTS Messaging V1.0', which 'Acme' replaces",
                        "imports 'Azure-Audit-V1.0-EVENTS common' (" + common + ")",
                        "fails until it is restored")
                .doesNotEndWith(BuildChecks.BLOCKS);

        // Restored: nothing to say.
        world.add(XsltDoc.TYPE, "Azure-Audit-V1.0-EVENTS common", folder, common);
        world.docs.put(common, XsltDoc.builder().uuid(common).name("Azure-Audit-V1.0-EVENTS common")
                .data("<xsl:stylesheet/>").build());
        assertThat(checks.checks(docs)).isEmpty();
    }

    @Test
    void aWorkingCopyNeedsNoDocumentationOfItsOwn() {
        world.records().recordPassed(new DocRef(PipelineDoc.TYPE, "p", "Acme"), BuildRecords.STEPPED, null, null);
        assertThat(checks(Mockito.mock(GeneratedDrift.class)).checks(List.of(FakeBuildFacts.doc(PipelineDoc.TYPE, "p",
                "Acme", "working_copy_of", "prod")))).isEmpty();
    }

    @Test
    void aFieldMappingThatPredatesTheMappingIsSaidAndHeldUpPromotion() {
        world.records().recordPassed(new DocRef(PipelineDoc.TYPE, "p", "Acme"), BuildRecords.STEPPED, null, null);
        final String hidden = "<!-- stroom-mcp translation mapping: kept by the server, do not edit or delete\n"
                              + "{\"mapping\":{}}\n-->";
        world.docs.put("x", XsltDoc.builder().uuid("x").name("Acme").description(hidden)
                .data("<xsl:stylesheet>v1</xsl:stylesheet>").build());
        world.docs.put("d", DocumentationDoc.builder().uuid("d").name("Acme")
                .data("<!-- stroom-mcp field-mapping 0000000000000000 -->").build());
        final List<Map<String, Object>> docs = List.of(FakeBuildFacts.doc(PipelineDoc.TYPE, "p", "Acme"),
                FakeBuildFacts.doc(DocumentationDoc.TYPE, "d", "Acme"));
        assertThat(checks(Mockito.mock(GeneratedDrift.class)).checks(docs)).singleElement().satisfies(problem ->
                assertThat(problem).startsWith("Pipeline 'Acme': the documentation's Field mapping predates the "
                                               + "current mapping or XSLT (write_documentation build=<this build> "
                                               + "pipeline_uuid='p'")
                        .endsWith(BuildChecks.BLOCKS));
        // Documented from this mapping and XSLT: nothing to say.
        final KeptMappings.KeptXslt kept = keptMappings.keptXslt("p").orElseThrow();
        world.docs.put("d", DocumentationDoc.builder().uuid("d").name("Acme")
                .data("<!-- stroom-mcp field-mapping " + BuildChecks.mappingDigest(kept) + " -->").build());
        assertThat(checks(Mockito.mock(GeneratedDrift.class)).checks(docs)).isEmpty();
        // An XSLT edited by hand is said, and only warns.
        world.docs.put("d", DocumentationDoc.builder().uuid("d").name("Acme").data("").build());
        final GeneratedDrift drifted = Mockito.mock(GeneratedDrift.class);
        Mockito.when(drifted.drift(Mockito.any())).thenReturn(Optional.of("its XSLT was edited by hand"));
        assertThat(checks(drifted).checks(docs)).hasSize(2)
                .first().isEqualTo("Pipeline 'Acme': its XSLT was edited by hand");
        assertThat(checks(drifted).checks(docs).get(1)).doesNotEndWith(BuildChecks.BLOCKS);
        assertThat(kept.kept()).isEqualTo(new KeptMapping.Kept("translation", Map.of("mapping", Map.of())));
    }

    @Test
    void aModuleEditedByHandIsSaidOnceForThePipelinesImportingItAndOnlyWarns() {
        // Decided by the user (2026-11-24): promotion's checks include the drift of the modules each pipeline's XSLT
        // imports, not only its own XSLT.
        world.records().recordPassed(new DocRef(PipelineDoc.TYPE, "p", "Acme"), BuildRecords.STEPPED, null, null);
        world.records().recordPassed(new DocRef(PipelineDoc.TYPE, "q", "Other"), BuildRecords.STEPPED, null, null);
        final String hidden = "<!-- stroom-mcp translation mapping: kept by the server, do not edit or delete\n"
                              + "{\"mapping\":{}}\n-->";
        world.docs.put("x", XsltDoc.builder().uuid("x").name("Acme").description(hidden)
                .data("<xsl:stylesheet>v1</xsl:stylesheet>").build());
        final GeneratedDrift drift = Mockito.mock(GeneratedDrift.class);
        final String why = "its imported module 'ACME common' was edited by hand in Stroom since the tools saved it";
        Mockito.when(drift.moduleEdits("<xsl:stylesheet>v1</xsl:stylesheet>")).thenReturn(Map.of("m", why));
        final List<Map<String, Object>> docs = List.of(
                FakeBuildFacts.doc(PipelineDoc.TYPE, "p", "Acme", "working_copy_of", "prod"),
                FakeBuildFacts.doc(PipelineDoc.TYPE, "q", "Other", "working_copy_of", "prod"));

        assertThat(checks(drift).checks(docs)).containsExactly("Pipeline 'Acme': " + why);
    }

    @Test
    void aPipelineStroomCantLoadIsOneProblemSaid() {
        Mockito.when(world.pipelineService.fetchPipelineLayers(new DocRef(PipelineDoc.TYPE, "q")))
                .thenThrow(new IllegalStateException("Unknown property 'foo'"));
        assertThat(checks(Mockito.mock(GeneratedDrift.class)).checks(List.of(FakeBuildFacts.doc(PipelineDoc.TYPE, "q",
                "Other", "working_copy_of", "prod")))).containsExactly(
                "Pipeline 'Other': no clean step_sample or step_records of its current code is recorded",
                "Pipeline 'Other': Stroom can't load it: Unknown property 'foo'");
    }

    @Test
    void aDocumentationWrittenBeforeTheSurveyFoundNewKindsOfEventIsSaid() {
        // External test note 7 (2026-12-01): the user had the survey expanded after the documentation was written,
        // and nothing said the documentation was out of date.
        world.records().recordPassed(new DocRef(PipelineDoc.TYPE, "p", "Acme"), BuildRecords.STEPPED, null, null);
        final String survey = world.inBuild(BUILD, DocumentationDoc.TYPE, "ACME - Survey", "s").getUuid();
        surveyFound(survey, "login");
        final EventsFreshness freshness = Mockito.mock(EventsFreshness.class);
        Mockito.when(freshness.codeDigest("p")).thenReturn(Optional.of("c1"));
        final InputDigests inputs = new InputDigests(world::records, world::guard, world.documentAccess,
                () -> freshness);
        inputs.record(BUILD, InputDigests.documentation("p"), "p", List.of(InputDigests.SURVEY, InputDigests.CODE));
        inputs.record(BUILD, InputDigests.evaluation("p"), "p", List.of(InputDigests.CODE));
        final BuildChecks checks = checks(Mockito.mock(GeneratedDrift.class));
        checks.setInputs(() -> inputs);
        final List<Map<String, Object>> docs = List.of(
                FakeBuildFacts.doc(PipelineDoc.TYPE, "p", "Acme"),
                FakeBuildFacts.doc(DocumentationDoc.TYPE, "d", "Acme"),
                FakeBuildFacts.doc(DocumentationDoc.TYPE, "e", "Acme" + WriteDocumentationTool.EVALUATION));
        assertThat(checks.checks(docs)).isEmpty();

        surveyFound(survey, "login", "logout");

        assertThat(checks.checks(docs)).singleElement().asString()
                .startsWith("Pipeline 'Acme': " + BuildChecks.DOCUMENTATION_PREDATES + "the survey (it found new "
                            + "kinds of event since)")
                .endsWith(BuildChecks.BLOCKS);

        // The code changed too (by hand, say): the documentation's first changed input is said, and the evaluation
        // report's; neither holds promotion up for the code.
        Mockito.when(freshness.codeDigest("p")).thenReturn(Optional.of("c2"));
        surveyFound(survey, "login");
        assertThat(checks.checks(docs)).containsExactly(
                "Pipeline 'Acme': " + BuildChecks.DOCUMENTATION_PREDATES + "the pipeline's current code "
                + "(write_documentation build=<this build> pipeline_uuid='p' stream_ids=<its sample streams> "
                + "change=<what changed>)",
                "Pipeline 'Acme': the evaluation report predates the pipeline's current code (evaluate_pipeline "
                + "pipeline_uuid='p' again, then write_documentation evaluation=true with what it finds, if the user "
                + "wants it kept)");
    }

    // The survey doc, as having found these kinds of event.
    private void surveyFound(final String uuid, final String... kinds) {
        final Map<String, Object> shapes = new LinkedHashMap<>();
        for (final String kind : kinds) {
            shapes.put("kv:action=" + kind, Map.of("count", 1L, "streams", List.of(1L), "examples", List.of()));
        }
        world.docs.put(uuid, DocumentationDoc.builder().uuid(uuid).name("ACME - Survey").version("v0")
                .data(SurveyDoc.render(mapOf("feed", "ACME", "format", "key value", "streams_read",
                        List.of(1L), "surveys", List.of(), "saturated", true, "shapes", shapes))).build());
    }

    private BuildChecks checks(final GeneratedDrift drift) {
        return new BuildChecks(world.records(), world.pipelineShapes, agreements, keptMappings, world.documentAccess,
                drift);
    }

    private static Map<String, Object> mapOf(final Object... keysAndValues) {
        final Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return map;
    }
}
