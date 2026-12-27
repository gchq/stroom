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

import stroom.ai.api.ElasticIndexPresence.Presence;
import stroom.ai.api.ElasticIndexPresence.State;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.IndexVariable;
import stroom.docref.DocRef;
import stroom.index.shared.LuceneIndexDoc;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.TextConverterDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.pipeline.shared.data.PipelineProperty;
import stroom.pipeline.shared.data.PipelinePropertyValue;
import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.search.elastic.shared.ElasticDenseVectorSettings;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.search.elastic.shared.ElasticIndexFieldSettings;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/// copy_pipeline, the tool.
class TestCopyPipelineTool {

    private static final String BUILD = PipelineWorld.BUILD;
    private static final String ELASTIC_PIPELINE = "Acme-Events-V1.0-Indexing";
    private static final String LUCENE_PIPELINE = "Azure-Audit-V1.0-Indexing";
    private static final DocRef CLUSTER = new DocRef("ElasticCluster", "c", "ES_DEV");
    private static final DocRef TEMPLATE = new DocRef(PipelineDoc.TYPE, PipelineWorld.TEMPLATE_UUID,
            "Event Data (Text)");

    private final PipelineWorld pipelines = new PipelineWorld();
    private final CopyPipelineTool tool = pipelines.copyTool();
    private final IndexFields luceneFields = Mockito.mock(IndexFields.class);

    @Test
    void copyingATemplateIsRefusedInFavourOfInheriting() {
        pipelines.template(TEMPLATE.getUuid(), TEMPLATE.getName(), PipelineLayers.layer("t"));
        Mockito.when(pipelines.templates.templateReason(TEMPLATE.getUuid()))
                .thenReturn("it is one of the template pipelines");

        final ToolResult refused = call("{\"build\": \"acme-v2\", \"source_uuid\": \"" + TEMPLATE.getUuid()
                                        + "\", \"new_name\": \"Copy of template\"}", BuildToolCalls.context());

        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).startsWith("'Event Data (Text)' is a template (it is one of the template "
                                              + "pipelines): templates are inherited, not copied.")
                .contains("create_pipeline(name=..., template_uuid='" + TEMPLATE.getUuid() + "')");
        assertNothingCopied();
    }

    @Test
    void aPipelineCopyLeavesOutTheDocumentsSetPropertiesReplaces() {
        // v2's XSLT can be made first; v1's must not then be copied and renamed to the same name, which the build
        // refuses.
        source();

        final BuildToolCalls.FormUser user = BuildToolCalls.declining();
        call("{\"build\": \"acme-v2\", \"source_uuid\": "
                                                                  + "\"p1\", \"new_name\": \"ACME-V2 - Indexing\", "
                                                                  + "\"rename\": {\"V1\": \"V2\"}, "
                                                                  + "\"set_properties\": [{\"element\": "
                                                                  + "\"xsltFilter\", \"name\": \"xslt\", "
                                                                  + "\"doc_uuid\": \"x2\", \"doc_type\": "
                                                                  + "\"XSLT\"}]}", user.context());

        assertThat(user.seen()).singleElement().asString()
                .containsPattern("- \\*\\*Copied documents:\\*\\* ACME-V2(\n|$)");
    }

    @Test
    void aPipelineNamingItsDocumentsByUuidAloneIsCopiedTheirNamesReadFromStroom() {
        // A hand-written pipeline whose properties name their XSLT by UUID alone (no name in the reference) must not
        // fail copy_pipeline with a NullPointerException.
        source();
        final PipelineDoc doc = pipelines.productionPipeline("p1", "ACME-V1 - Indexing", TEMPLATE,
                PipelineLayers.layer("p1")
                        .element("extraFilter", "XSLTFilter")
                        .link("xsltFilter", "extraFilter")
                        .property("xsltFilter", "xslt", new DocRef(XsltDoc.TYPE, "x1"))
                        .property("dsParser", "textConverter", new DocRef(TextConverterDoc.TYPE, "t1")));
        pipelines.world.docs.put("p1", doc.copy().description("Indexes Acme.").build());
        final ToolCallContext context = BuildToolCalls.answering(Map.of("value", true));

        final ToolResult made = call("{\"build\": \"" + BUILD + "\", \"source_uuid\": \"p1\", \"new_name\": "
                                     + "\"ACME-V2 - Indexing\", \"rename\": {\"V1\": \"V2\"}}", context);

        assertThat(made.isError()).as(made.text()).isFalse();
        assertThat(docNamed("ACME-V2-XSLT")).isInstanceOf(XsltDoc.class);
    }

    @Test
    void aNewVersionIsTheOriginalWithItsOwnDocumentsCopiedAndRewired() {
        source();
        final ToolCallContext context = BuildToolCalls.answering(Map.of("value", true));

        final Map<String, Object> made = PipelineWorld.json(call("{\"build\": \"" + BUILD + "\", \"source_uuid\": "
                                                                 + "\"p1\", \"new_name\": \"ACME-V2 - Indexing\", "
                                                                 + "\"rename\": {\"V1\": \"V2\"}, "
                                                                 + "\"set_properties\": \"splitFilter.splitCount=5\"}",
                context));

        final PipelineDoc copy = pipelines.pipelineNamed("ACME-V2 - Indexing");
        final PipelineDoc source = pipelines.pipelineDoc("p1");
        assertThat(copy.getParentPipeline()).isEqualTo(TEMPLATE);
        assertThat(copy.getDescription()).isEqualTo("Indexes Acme.");
        // The same element changes as the original's.
        assertThat(copy.getPipelineData().getAddedElements()).isEqualTo(source.getPipelineData()
                .getAddedElements());
        final XsltDoc xslt = (XsltDoc) docNamed("ACME-V2-XSLT");
        final TextConverterDoc converter = (TextConverterDoc) docNamed("ACME-V2");
        assertThat(xslt.getData()).isEqualTo("<xsl:stylesheet/>");
        assertThat(converter.getData()).isEqualTo("<dataSplitter/>");
        assertThat(PipelineDocs.addedProperties(copy)).containsExactly(
                new PipelineProperty("xsltFilter", "xslt", new PipelinePropertyValue(new DocRef(XsltDoc.TYPE,
                        xslt.getUuid(), "ACME-V2-XSLT"))),
                new PipelineProperty("dsParser", "textConverter", new PipelinePropertyValue(new DocRef(
                        TextConverterDoc.TYPE, converter.getUuid(), "ACME-V2"))),
                new PipelineProperty("splitFilter", "splitCount", new PipelinePropertyValue(5)));
        // A new version, promoted alongside the original.
        assertThat(pipelines.world.records().entry(BUILD, copy.getUuid())).containsEntry("version_of", "p1");
        assertThat(pipelines.world.records().entry(BUILD, xslt.getUuid())).containsEntry("version_of", "x1");
        assertThat(made).containsEntry("copy_of", "ACME-V1 - Indexing").containsKey("next");
        assertThat(made.get("copied_documents")).isEqualTo(List.of(
                Map.of("type", "XSLT", "uuid", xslt.getUuid(), "name", "ACME-V2-XSLT"),
                Map.of("type", "TextConverter", "uuid", converter.getUuid(), "name", "ACME-V2")));
    }

    @Test
    void anIndexPlanSavedUnderTheCopysXsltNameBeforeTheCopyIsTheCopysXslt() {
        // The plan can be saved as '<group> Indexing V1.1' before the copy; copy_pipeline
        // must not then refuse the name, leaving the agent to copy the original's code under another name, unused and
        // promoted. Saved from the plan and run by no pipeline of the build, it is the copy's XSLT.
        source();
        pipelines.world.inBuild(BUILD, XsltDoc.TYPE, "ACME-V2-XSLT", "saved");
        pipelines.world.docs.put("saved", XsltDoc.builder().uuid("saved").name("ACME-V2-XSLT").version("v0")
                .data("<xsl:stylesheet version=\"2.0\"/>")
                .description(KeptMapping.withMapping("", "index", Map.of("index_name", "ACME-INDEX")))
                .build());

        final Map<String, Object> made = PipelineWorld.json(call("{\"build\": \"" + BUILD + "\", \"source_uuid\": "
                                                                 + "\"p1\", \"new_name\": \"ACME-V2 - Indexing\", "
                                                                 + "\"rename\": {\"V1\": \"V2\"}}",
                BuildToolCalls.answering(Map.of("value", true))));

        final PipelineDoc copy = pipelines.pipelineNamed("ACME-V2 - Indexing");
        assertThat(PipelineDocs.addedProperties(copy)).contains(new PipelineProperty("xsltFilter", "xslt",
                new PipelinePropertyValue(new DocRef(XsltDoc.TYPE, "saved", "ACME-V2-XSLT"))));
        assertThat(((XsltDoc) pipelines.world.docs.get("saved")).getData()).isEqualTo("<xsl:stylesheet "
                                                                                      + "version=\"2.0\"/>");
        assertThat(String.valueOf(made.get("note"))).contains("the build's XSLT 'ACME-V2-XSLT', saved from its "
                                                             + "index plan under this name, is the new version's "
                                                             + "XSLT");
        assertThat(made.get("copied_documents")).asList().first().isEqualTo(Map.of("type", "XSLT", "uuid", "saved",
                "name", "ACME-V2-XSLT"));
    }

    @Test
    void aCopyWritingToAProductionLuceneIndexWritesToTheBuildsTestIndexMadeNow() {
        // A copy of the group's production indexing pipeline saying nothing of a test index (one made only once it
        // processed) leads the agent to make test indexes of its own, and promotion takes them to production.
        source();
        final BuildTestIndexes testIndexes = Mockito.mock(BuildTestIndexes.class);
        Mockito.when(testIndexes.redirect(Mockito.any())).thenReturn(List.of(new BuildTestIndexes.TestIndex(
                "ACME-INDEX-MCP-TEST", "ti", true, "ACME-INDEX", "ix", List.of(), false)));
        tool.setTestIndexes(() -> testIndexes);

        final Map<String, Object> made = PipelineWorld.json(call("{\"build\": \"" + BUILD + "\", \"source_uuid\": "
                                                                 + "\"p1\", \"new_name\": \"ACME-V2 - Indexing\", "
                                                                 + "\"rename\": {\"V1\": \"V2\"}}",
                BuildToolCalls.answering(Map.of("value", true))));

        final PipelineDoc copy = pipelines.pipelineNamed("ACME-V2 - Indexing");
        final ArgumentCaptor<DocRef> redirected = ArgumentCaptor.forClass(DocRef.class);
        Mockito.verify(testIndexes).redirect(redirected.capture());
        assertThat(redirected.getValue().getUuid()).isEqualTo(copy.getUuid());
        assertThat(made.get("test_index")).isEqualTo(List.of(Map.of("name", "ACME-INDEX-MCP-TEST", "uuid", "ti",
                "made", true, "stands_in_for", Map.of("name", "ACME-INDEX", "uuid", "ix"))));
        assertThat(String.valueOf(made.get("test_index_note"))).contains("build's test index ACME-INDEX-MCP-TEST",
                "Make no test index of your own");
    }

    @Test
    void aPromotedPipelineIsAlwaysCopiedAsANewVersionWithoutAsking() {
        // No change in place of a promoted pipeline, so nothing to choose; the names are proposed and confirmed in
        // the one form.
        source();
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final Map<String, Object> made = PipelineWorld.json(call("{\"build\": \"" + BUILD + "\", \"source_uuid\": "
                                                                 + "\"p1\", \"new_name\": \"ACME-V1 - Indexing\"}",
                user.context()));

        assertThat(user.shown()).singleElement().asString().startsWith("Copy pipeline 'ACME-V1 - Indexing' as a "
                                                                       + "new version, 'ACME-V2 - Indexing'");
        assertThat(made).containsEntry("name", "ACME-V2 - Indexing");
        assertThat(pipelines.world.records().entry(BUILD, String.valueOf(made.get("uuid"))))
                .containsEntry("version_of", "p1");
    }

    @Test
    void aPipelineDescribedInPlaceIsNotCopied() {
        // Not copied as V1.1 once the user has chosen to describe it in place.
        source();
        describedInPlace("p1", "x9");
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final ToolResult refused = call("{\"build\": \"" + BUILD + "\", \"source_uuid\": \"p1\", \"new_name\": "
                                        + "\"ACME-V2 - Indexing\"}", user.context());

        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).contains("describes 'ACME-V1 - Indexing' in place", "no new version",
                "catalogue_event_types build=" + BUILD, "Nothing was copied");
        assertThat(user.shown()).isEmpty();
        assertNothingCopied();
    }

    @Test
    void aPipelineRunningTheXsltDescribedInPlaceIsNotCopiedEither() {
        // Another pipeline the described translation serves: copying it is a new version of that translation.
        source();
        describedInPlace("other", "x1");
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final ToolResult refused = call("{\"build\": \"" + BUILD + "\", \"source_uuid\": \"p1\", \"new_name\": "
                                        + "\"ACME-V2 - Indexing\"}", user.context());

        assertThat(refused.text()).contains("in place", "'ACME-V1 - Indexing' isn't copied");
        assertNothingCopied();
    }

    @Test
    void anotherPipelineIsCopiedInABuildDescribingOneInPlace() {
        // The gate is on what is described: a pipeline running other code is copied as before.
        source();
        describedInPlace("other", "x9");
        final ToolCallContext context = BuildToolCalls.answering(Map.of("value", true));

        final Map<String, Object> made = PipelineWorld.json(call("{\"build\": \"" + BUILD + "\", \"source_uuid\": "
                                                                 + "\"p1\", \"new_name\": \"ACME-V2 - Indexing\"}",
                context));

        assertThat(made).containsEntry("name", "ACME-V2 - Indexing");
    }

    @Test
    void aCopyOfTheHandWrittenPipelineOfferedIsRefusedUntilTheUserChoosesHowTheBuildStarts() {
        // Copied straight after the survey, before catalogue_event_types offered the start, the user would never
        // choose how the build starts.
        source();
        pipelines.feeds.facts.existing = Map.of("name", "ACME-V1 - Indexing", "uuid", "p1");
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final ToolResult refused = call("{\"build\": \"" + BUILD + "\", \"source_uuid\": \"p1\", \"new_name\": "
                                        + "\"ACME-V2 - Indexing\"}", user.context());

        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).contains("'ACME-V1 - Indexing'", "catalogue_event_types build=" + BUILD,
                "the user chooses how the build starts", "Nothing was copied");
        assertThat(user.shown()).isEmpty();
        assertThat(pipelines.world.records().startFrom(BUILD)).isEmpty();
        assertNothingCopied();
    }

    @Test
    void aCopyOfAHandWrittenOfferDescribedInPlaceIsRefusedUntilTheUserChoosesHowTheBuildStarts() {
        // A hand-written XSLT described in place keeps the mapping read back from it, which the start question still
        // tells as hand-written, offering to describe it in place again.
        source();
        pipelines.feeds.facts.existing = Map.of("name", "ACME-V1 - Indexing", "uuid", "p1");
        pipelines.feeds.facts.keptXslt = "x1";
        pipelines.feeds.facts.translationBuiltByTools = false;

        final ToolResult refused = call("{\"build\": \"" + BUILD + "\", \"source_uuid\": \"p1\", \"new_name\": "
                                        + "\"ACME-V2 - Indexing\"}", BuildToolCalls.answering(Map.of("value", true)));

        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).contains("'ACME-V1 - Indexing'", "the user chooses how the build starts");
        assertNothingCopied();
    }

    @Test
    void aCopyOfAnotherPipelineRunningTheOfferedTranslationIsRefusedToo() {
        // Another pipeline running the offered translation's XSLT: copying it is a new version of that translation.
        source();
        pipelines.productionPipeline("p2", "ACME-V1 - Events", TEMPLATE, PipelineLayers.layer("p2")
                .property("xsltFilter", "xslt", new DocRef(XsltDoc.TYPE, "x1", "ACME-V1-XSLT")));
        pipelines.feeds.facts.existing = Map.of("name", "ACME-V1 - Events", "uuid", "p2");

        final ToolResult refused = call("{\"build\": \"" + BUILD + "\", \"source_uuid\": \"p1\", \"new_name\": "
                                        + "\"ACME-V2 - Indexing\"}", BuildToolCalls.answering(Map.of("value", true)));

        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).contains("'ACME-V1 - Events'", "catalogue_event_types build=" + BUILD);
        assertNothingCopied();
    }

    @Test
    void anIndexingPipelineIsCopiedBeforeTheStartIsChosen() {
        // The gate is on the offered translation: a pipeline running other code (an indexing pipeline) is copied.
        source();
        pipelines.world.add(XsltDoc.TYPE, "ACME-V1-Indexing-XSLT", pipelines.world.folder("System/Feeds/Acme").uuid,
                "xi");
        pipelines.world.docs.put("xi", XsltDoc.builder().uuid("xi").name("ACME-V1-Indexing-XSLT").version("v0")
                .data("<xsl:stylesheet/>").build());
        pipelines.productionPipeline("pi", "ACME-V1 - Search", TEMPLATE, PipelineLayers.layer("pi")
                .property("xsltFilter", "xslt", new DocRef(XsltDoc.TYPE, "xi", "ACME-V1-Indexing-XSLT")));
        pipelines.feeds.facts.existing = Map.of("name", "ACME-V1 - Indexing", "uuid", "p1");

        final ToolResult made = call("{\"build\": \"" + BUILD + "\", \"source_uuid\": \"pi\", \"new_name\": "
                                     + "\"ACME-V2 - Search\"}", BuildToolCalls.answering(Map.of("value", true)));

        assertThat(made.isError()).as(made.text()).isFalse();
        assertThat(PipelineWorld.json(made)).containsEntry("name", "ACME-V2 - Search");
    }

    @Test
    void aCopyOfTheOfferIsMadeOnceTheUserChoseToStartFromIt() {
        // The copy the user chose: the start recorded by catalogue_event_types, left as it is.
        source();
        pipelines.feeds.facts.existing = Map.of("name", "ACME-V1 - Indexing", "uuid", "p1");
        pipelines.feeds.facts.startFrom = Map.of("choice", ExistingTranslations.EXISTING, "pipeline",
                Map.of("name", "ACME-V1 - Indexing", "uuid", "p1"));

        final ToolResult made = call("{\"build\": \"" + BUILD + "\", \"source_uuid\": \"p1\", \"new_name\": "
                                     + "\"ACME-V2 - Indexing\"}", BuildToolCalls.answering(Map.of("value", true)));

        assertThat(made.isError()).as(made.text()).isFalse();
        assertThat(pipelines.world.records().startFrom(BUILD)).isEmpty();
    }

    @Test
    void aCopyOfATranslationTheToolsBuiltIsMadeBeforeTheStartIsChosen() {
        // A new version of a pipeline the tools built carries its mapping and catalogue: nothing to choose.
        source();
        pipelines.feeds.facts.existing = Map.of("name", "ACME-V1 - Indexing", "uuid", "p1");
        pipelines.feeds.facts.keptXslt = "x1";

        final ToolResult made = call("{\"build\": \"" + BUILD + "\", \"source_uuid\": \"p1\", \"new_name\": "
                                     + "\"ACME-V2 - Indexing\"}", BuildToolCalls.answering(Map.of("value", true)));

        assertThat(made.isError()).as(made.text()).isFalse();
        assertThat(pipelines.world.records().startFrom(BUILD)).isEmpty();
    }

    @Test
    void aCopyOfAHandWrittenTranslationWithNoStartRecordedStartsTheBuildFromIt() {
        // A copy of a translation whose XSLT keeps no mapping, made with no start recorded (none offered), starts the
        // build from it as the user's choice would, so every tool reads the copy back as an existing pipeline's (its
        // catalogue put to the user, its TypeIds kept). Otherwise such a copy is held for its read-back, its catalogue
        // confirmed unasked or its TypeIds refused.
        source();
        pipelines.feeds.facts.stages.put("p1", "translation");

        final ToolResult made = call("{\"build\": \"" + BUILD + "\", \"source_uuid\": \"p1\", \"new_name\": "
                                     + "\"ACME-V2 - Indexing\"}", BuildToolCalls.answering(Map.of("value", true)));

        assertThat(made.isError()).as(made.text()).isFalse();
        assertThat(pipelines.world.records().startFrom(BUILD)).hasValueSatisfying(startFrom -> {
            assertThat(startFrom).containsEntry("choice", ExistingTranslations.EXISTING)
                    .containsEntry("by", ToolName.COPY_PIPELINE.id());
            assertThat(startFrom.get("pipeline")).isEqualTo(Map.of("name", "ACME-V1 - Indexing", "uuid", "p1"));
        });
    }

    @Test
    void aCopyOfAHandWrittenTranslationDescribedInPlaceWithNoStartRecordedStartsTheBuildFromIt() {
        source();
        pipelines.feeds.facts.stages.put("p1", "translation");
        pipelines.feeds.facts.keptXslt = "x1";
        pipelines.feeds.facts.translationBuiltByTools = false;

        final ToolResult made = call("{\"build\": \"" + BUILD + "\", \"source_uuid\": \"p1\", \"new_name\": "
                                     + "\"ACME-V2 - Indexing\"}", BuildToolCalls.answering(Map.of("value", true)));

        assertThat(made.isError()).as(made.text()).isFalse();
        assertThat(pipelines.world.records().startFrom(BUILD)).hasValueSatisfying(startFrom ->
                assertThat(startFrom).containsEntry("choice", ExistingTranslations.EXISTING));
    }

    @Test
    void aCopyOfATranslationTheToolsWroteAsCodeWithNoStartRecordedStartsTheBuildFromIt() {
        // Its XSLT tagged as generated but keeping no mapping (onboard, or save_xslt with code): read back as an
        // existing pipeline's, as a hand-written one is, so its TypeIds are kept.
        source();
        pipelines.feeds.facts.stages.put("p1", "translation");
        pipelines.feeds.facts.translationBuiltByTools = true;
        pipelines.feeds.facts.translationKeepsGeneratedMapping = false;

        final ToolResult made = call("{\"build\": \"" + BUILD + "\", \"source_uuid\": \"p1\", \"new_name\": "
                                     + "\"ACME-V2 - Indexing\"}", BuildToolCalls.answering(Map.of("value", true)));

        assertThat(made.isError()).as(made.text()).isFalse();
        assertThat(pipelines.world.records().startFrom(BUILD)).hasValueSatisfying(startFrom ->
                assertThat(startFrom).containsEntry("choice", ExistingTranslations.EXISTING));
    }

    @Test
    void aCopyOfATranslationTheToolsBuiltRecordsNoStart() {
        source();
        pipelines.feeds.facts.stages.put("p1", "translation");
        pipelines.feeds.facts.keptXslt = "x1";

        final ToolResult made = call("{\"build\": \"" + BUILD + "\", \"source_uuid\": \"p1\", \"new_name\": "
                                     + "\"ACME-V2 - Indexing\"}", BuildToolCalls.answering(Map.of("value", true)));

        assertThat(made.isError()).as(made.text()).isFalse();
        assertThat(pipelines.world.records().startFrom(BUILD)).isEmpty();
    }

    @Test
    void aCopyOfAnotherPipelineThanTheOfferIsMade() {
        // An offer Stroom can't read is compared by its UUID alone.
        source();
        pipelines.feeds.facts.existing = Map.of("name", "Other-Events", "uuid", "other");

        final ToolResult made = call("{\"build\": \"" + BUILD + "\", \"source_uuid\": \"p1\", \"new_name\": "
                                     + "\"ACME-V2 - Indexing\"}", BuildToolCalls.answering(Map.of("value", true)));

        assertThat(made.isError()).as(made.text()).isFalse();
        assertThat(pipelines.world.records().startFrom(BUILD)).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("misplacedVersions")
    void aNewVersionNamedWithItsVersionElsewhereIsRefusedSayingTheNameExpected(final String given) {
        // E.g. 'EVAL-102-V1.1-Events' and 'EVAL-103-Events V1.1' for 'EVAL-102-Events-V1.1'.
        source();
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final ToolResult refused = call("{\"build\": \"" + BUILD + "\", \"source_uuid\": \"p1\", \"new_name\": \""
                                        + given + "\"}", user.context());

        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).contains("'" + given + "' doesn't name a new version of 'ACME-V1 - Indexing'",
                "new_name='ACME-V2 - Indexing'", "Nothing was copied");
        assertThat(user.shown()).isEmpty();
        assertNothingCopied();
    }

    @Test
    void aVersionAfterASpaceOnANameWithNoneIsRefusedSayingTheHyphenedName() {
        // E.g. '<name> V1.1' for a name with no version of its own: the rule (a hyphen, as the documents'
        // names follow it) stands, said plainly.
        source();
        pipelines.world.docs.put("p1", pipelines.pipelineDoc("p1").copy().name("ACME - Events").build());
        pipelines.world.nodes.get("p1").name = "ACME - Events";
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final ToolResult refused = call("{\"build\": \"" + BUILD + "\", \"source_uuid\": \"p1\", \"new_name\": "
                                        + "\"ACME - Events V1.1\"}", user.context());

        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).isEqualTo("'ACME - Events V1.1' puts the version after a space: a name with no "
                                             + "version of its own takes it after a hyphen, as its documents' names "
                                             + "do. Call again with new_name='ACME - Events-V1.1'. Nothing was "
                                             + "copied.");
        assertNothingCopied();
    }

    private static Stream<String> misplacedVersions() {
        return Stream.of("ACME - Indexing V2", "ACME-V1 - Indexing V2", "ACME-V1 - Indexing-V1.1", "ACME-V0 - Indexing",
                "Something else");
    }

    @Test
    void aWorkingCopyOfAPromotedPipelineIsRefused() {
        source();
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final ToolResult refused = call("{\"build\": \"" + BUILD + "\", \"source_uuid\": \"p1\", \"new_name\": "
                                        + "\"ACME-V1 - Indexing\", \"working_copy\": true}", user.context());

        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).contains("is promoted", "only a new version of it is copied", "Nothing was copied");
        assertThat(user.shown()).isEmpty();
        assertThat(pipelines.pipelineNamed("ACME-V2 - Indexing")).isNull();
    }

    @Test
    void aNewVersionTheBuildMadeAlreadyUnderTheOriginalsNameIsRefused() {
        // An aggregated feed's group XSLT made by build_translation_xslt before its new versions were named for
        // them: run, not copied again, so its name would be the original's in the new version.
        source();
        final DocRef made = pipelines.world.inBuild(BUILD, XsltDoc.TYPE, "ACME-V1-XSLT", "x1-version");
        pipelines.world.docs.put("x1-version", XsltDoc.builder().uuid("x1-version").name("ACME-V1-XSLT")
                .version("v0").data("<xsl:stylesheet/>").build());
        pipelines.world.records().update(BUILD, made, entry -> entry.put("version_of", "x1"));
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final ToolResult refused = call("{\"build\": \"" + BUILD + "\", \"source_uuid\": \"p1\", \"new_name\": "
                                        + "\"ACME-V2 - Indexing\"}", user.context());

        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).startsWith("A new version of ACME-V1 - Indexing needs names of its own")
                .contains("'ACME-V1-XSLT' (x1-version)", "have the original's", "Rename each in Stroom",
                        "Nothing was copied");
        assertThat(user.shown()).isEmpty();
        assertThat(pipelines.pipelineNamed("ACME-V2 - Indexing")).isNull();
    }

    @Test
    void withoutFormsTheAgentIsGivenTheProposedNamesToPutToTheUser() {
        source();

        final Map<String, Object> asked = PipelineWorld.json(call("{\"build\": \"" + BUILD + "\", \"source_uuid\": "
                                                                  + "\"p1\", \"new_name\": \"ACME-V1 - Indexing\"}",
                BuildToolCalls.context()));

        assertThat(asked).containsEntry("status", "needs_names");
        @SuppressWarnings("unchecked") final Map<String, Object> names = (Map<String, Object>) asked.get(
                "new_version_names");
        assertThat(names).containsEntry("pipeline", "ACME-V2 - Indexing");
        assertThat(String.valueOf(asked.get("hint"))).contains("Nothing was copied");
        assertThat(pipelines.pipelineNamed("ACME-V2 - Indexing")).isNull();
    }

    @Test
    void aVersionTokenOfTheFeedsOwnNameIsLeftAndTheNewVersionIsV11() {
        // CISCO-ASA-V9-EVENTS of feed CISCO-ASA-V9 must not be taken as V9, its next version V10, renaming the feed's
        // part.
        elasticSource("cisco-asa-v9-events", "CISCO-ASA-V9-EVENTS-Indexing", "CISCO-ASA-V9-EVENTS-XSLT",
                "CISCO-ASA-V9-Events");
        pipelines.world.records().addSourceFeeds(BUILD, List.of("CISCO-ASA-V9"));

        final Map<String, Object> asked = PipelineWorld.json(call("{\"build\": \"" + BUILD + "\", \"source_uuid\": "
                                                                  + "\"p1\", \"new_name\": "
                                                                  + "\"CISCO-ASA-V9-EVENTS-Indexing\"}",
                BuildToolCalls.context()));

        assertThat(asked).containsEntry("status", "needs_names");
        @SuppressWarnings("unchecked") final Map<String, Object> names = (Map<String, Object>) asked.get(
                "new_version_names");
        assertThat(names).containsEntry("pipeline", "CISCO-ASA-V9-EVENTS-Indexing-V1.1")
                .containsEntry("major_version_instead", "CISCO-ASA-V9-EVENTS-Indexing-V2.0")
                .containsEntry("index_name", "cisco-asa-v9-events-v2")
                .containsEntry("documents", List.of(Map.of("was", "CISCO-ASA-V9-EVENTS-XSLT",
                        "name", "CISCO-ASA-V9-EVENTS-XSLT-V1.1")));
    }

    @Test
    void aPromotedPipelineWithNoVersionInItsNameIsProposedV11AndItsIndexV2() {
        // Promotion files a pipeline with no version token in V1.0, so its next version is not '-V2'. It is V1.1 (V2.0
        // for a major change), its index's next version -v2.
        elasticSource("acme-events", "Acme-Events-Indexing", "Acme-Events-Indexing-XSLT", "Acme-Events");

        final Map<String, Object> asked = PipelineWorld.json(call("{\"build\": \"" + BUILD + "\", \"source_uuid\": "
                                                                  + "\"p1\", \"new_name\": \"Acme-Events-Indexing\"}",
                BuildToolCalls.context()));

        assertThat(asked).containsEntry("status", "needs_names");
        @SuppressWarnings("unchecked") final Map<String, Object> names = (Map<String, Object>) asked.get(
                "new_version_names");
        assertThat(names).containsEntry("pipeline", "Acme-Events-Indexing-V1.1")
                .containsEntry("major_version_instead", "Acme-Events-Indexing-V2.0")
                .containsEntry("index_name", "acme-events-v2")
                .containsEntry("documents", List.of(Map.of("was", "Acme-Events-Indexing-XSLT",
                        "name", "Acme-Events-Indexing-XSLT-V1.1")))
                .containsEntry("elastic_index_docs", List.of(Map.of("beside", "Acme-Events",
                        "name", "Acme-Events-V1.1")));
        assertNothingCopied();
    }

    @ParameterizedTest
    @MethodSource("originalNames")
    void aNewVersionUnderAnyOfTheOriginalsNamesIsRefused(final String key, final String name, final String said) {
        elasticSource("acme-events-v1");
        final Map<String, Object> answer = new LinkedHashMap<>(Map.of("value", true));
        answer.put(key, name);

        final ToolResult refused = call("{\"build\": \"" + BUILD + "\", \"source_uuid\": \"p1\", \"new_name\": \""
                                        + ELASTIC_PIPELINE + "\"}", BuildToolCalls.answering(answer));

        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).startsWith("A new version of " + ELASTIC_PIPELINE + " needs names of its own")
                .contains(said)
                .contains("Nothing was copied");
        assertNothingCopied();
    }

    @Test
    void aNewVersionOfAnElasticsearchIndexingPipelineGetsAnIndexOfItsOwnCheckedFree() {
        elasticSource("acme-events-v1");
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final Map<String, Object> made = PipelineWorld.json(call("{\"build\": \"" + BUILD + "\", \"source_uuid\": "
                                                                 + "\"p1\", \"new_name\": \"" + ELASTIC_PIPELINE
                                                                 + "\"}", user.context()));

        assertThat(user.seen().getLast()).contains("- **Index:** its own, 'acme-events-v2' (was 'acme-events-v1')")
                .contains("Acme-Events-V2.0-Indexing instead");
        final PipelineDoc copy = pipelines.pipelineNamed("Acme-Events-V1.1-Indexing");
        assertThat(made).containsEntry("name", "Acme-Events-V1.1-Indexing")
                .containsEntry("index_name", "acme-events-v2");
        assertThat(PipelineDocs.addedProperties(copy)).contains(new PipelineProperty("elasticIndexingFilter",
                "indexName", new PipelinePropertyValue("acme-events-v2")));
        assertThat(docNamed("Acme-Events-V1.1-Indexing-XSLT")).isNotNull();
        // An Elastic Index doc for the new index, beside the old one.
        final ElasticIndexDoc indexDoc = (ElasticIndexDoc) docNamed("Acme-Events-V1.1");
        assertThat(indexDoc.getIndexName()).isEqualTo("acme-events-v2");
        assertThat(indexDoc.getClusterRef()).isEqualTo(CLUSTER);
        assertThat(pipelines.world.records().entry(BUILD, indexDoc.getUuid())).containsEntry("version_of", "es1");
        assertThat(((ElasticIndexDoc) pipelines.world.docs.get("es1")).getIndexName()).isEqualTo("acme-events-v1");
        // Looked up before anything was copied.
        assertThat(pipelines.lookedUp).containsExactly("acme-events-v2");
    }

    @Test
    void aNewVersionOfAPipelineWhoseIndexNameHoldsVariablesGetsAnElasticIndexDocForItsPattern() {
        // The pipeline writes to the index its variable gives; the doc names the pattern covering them all.
        elasticSource("acme-events{_suffix}-v1");
        pipelines.world.docs.put("es1", ((ElasticIndexDoc) pipelines.world.docs.get("es1")).copy()
                .indexName("acme-events*-v1").build());

        final Map<String, Object> made = PipelineWorld.json(call("{\"build\": \"" + BUILD + "\", \"source_uuid\": "
                                                                 + "\"p1\", \"new_name\": \"" + ELASTIC_PIPELINE
                                                                 + "\"}", BuildToolCalls.user(Map.of("value", true))
                .context()));

        assertThat(made).containsEntry("index_name", "acme-events{_suffix}-v2");
        assertThat(PipelineDocs.addedProperties(pipelines.pipelineNamed("Acme-Events-V1.1-Indexing")))
                .contains(new PipelineProperty("elasticIndexingFilter", "indexName",
                        new PipelinePropertyValue("acme-events{_suffix}-v2")));
        // The doc copied for the next version's pattern, beside the old one.
        final ElasticIndexDoc indexDoc = (ElasticIndexDoc) docNamed("Acme-Events-V1.1");
        assertThat(indexDoc.getIndexName()).isEqualTo("acme-events*-v2");
        assertThat(indexDoc.getClusterRef()).isEqualTo(CLUSTER);
        assertThat(pipelines.world.records().entry(BUILD, indexDoc.getUuid())).containsEntry("version_of", "es1");
        assertThat(((ElasticIndexDoc) pipelines.world.docs.get("es1")).getIndexName()).isEqualTo("acme-events*-v1");
    }

    @Test
    void aNewVersionsIndexingXsltKeepsAPlanNamingTheNewVersionsOwnIndex() {
        // The copy writes to acme-events-v2: its kept plan names that index, so the checks reading the plan
        // (templates, verify_index, the index names its variables give) read the index the copy writes to.
        elasticSource("acme-events-v1");
        pipelines.world.docs.put("x1", ((XsltDoc) pipelines.world.docs.get("x1")).copy()
                .description(KeptMapping.withMapping("", "index", plan("acme-events-v1").toJson()))
                .build());

        call("{\"build\": \"" + BUILD + "\", \"source_uuid\": \"p1\", \"new_name\": \"" + ELASTIC_PIPELINE + "\"}",
                BuildToolCalls.user(Map.of("value", true)).context());

        final XsltDoc copied = (XsltDoc) docNamed("Acme-Events-V1.1-Indexing-XSLT");
        assertThat(FieldPlan.fromJson(KeptMapping.readMapping(copied.getDescription()).orElseThrow().payload())
                .indexName()).isEqualTo("acme-events-v2");
        // The original's plan is untouched.
        assertThat(FieldPlan.fromJson(KeptMapping.readMapping(((XsltDoc) pipelines.world.docs.get("x1"))
                .getDescription()).orElseThrow().payload()).indexName()).isEqualTo("acme-events-v1");
    }

    @Test
    void aCopiedDescriptionIsLeftAsItIsWhereThereIsNoPlanOfTheOldIndexToRename() {
        final String otherIndex = KeptMapping.withMapping("", "index", plan("other-v1").toJson());
        final String translation = KeptMapping.withMapping("", "translation", Map.of("input", "json"));

        assertThat(CopyPipelineTool.withNewIndexName(otherIndex, "acme-v1", "acme-v2")).isEqualTo(otherIndex);
        assertThat(CopyPipelineTool.withNewIndexName(translation, "acme-v1", "acme-v2")).isEqualTo(translation);
        assertThat(CopyPipelineTool.withNewIndexName("", "acme-v1", "acme-v2")).isEmpty();
        final String own = KeptMapping.withMapping("", "index", plan("acme-v1").toJson());
        assertThat(CopyPipelineTool.withNewIndexName(own, "acme-v1", null)).isEqualTo(own);
        assertThat(CopyPipelineTool.withNewIndexName(own, "acme-v1", "acme-v1")).isEqualTo(own);
        // A name with variables is renamed as it is, variables and all.
        final Map<String, Object> withVariable = new LinkedHashMap<>(plan("acme-v1").toJson());
        withVariable.put("index_name", "acme{_suffix}-v1");
        withVariable.put("index_variables", List.of(Map.of("name", "_suffix", "value", "'x'", "otherwise", "std")));
        final String variable = KeptMapping.withMapping("", "index", FieldPlan.fromJson(withVariable).toJson());
        final FieldPlan renamed = FieldPlan.fromJson(KeptMapping.readMapping(CopyPipelineTool.withNewIndexName(
                variable, "acme{_suffix}-v1", "acme{_suffix}-v2")).orElseThrow().payload());
        assertThat(renamed.indexName()).isEqualTo("acme{_suffix}-v2");
        assertThat(renamed.indexVariables()).extracting(IndexVariable::name).containsExactly("_suffix");
    }

    @Test
    void aNewVersionsElasticIndexDocKeepsTheSitesVectorSearchSettings() {
        elasticSource("acme-events-v1");
        // A dense vector field the site set up by hand: its embedding model, kNN count and rerank settings.
        final DenseVectorFieldConfig config = new DenseVectorFieldConfig(new DocRef("OpenAIModel", "m1", "Embed"),
                null, null, null, 5, null, null, null, null);
        final List<ElasticIndexFieldSettings> settings = List.of(ElasticIndexFieldSettings.builder("message")
                .denseVector(new ElasticDenseVectorSettings(config, "message_text", "message_score"))
                .build());
        final DocRef rerankModel = new DocRef("OpenAIModel", "m2", "Rerank");
        pipelines.world.docs.put("es1", ((ElasticIndexDoc) pipelines.world.docs.get("es1")).copy()
                .fieldSettings(settings)
                .rerankModelRef(rerankModel)
                .rerankTextFieldSuffix("_text")
                .rerankScoreFieldSuffix("_score")
                .rerankScoreMinimum(0.5F)
                .build());

        call("{\"build\": \"" + BUILD + "\", \"source_uuid\": \"p1\", \"new_name\": \"" + ELASTIC_PIPELINE + "\"}",
                BuildToolCalls.user(Map.of("value", true)).context());

        final ElasticIndexDoc indexDoc = (ElasticIndexDoc) docNamed("Acme-Events-V1.1");
        assertThat(indexDoc.getIndexName()).isEqualTo("acme-events-v2");
        assertThat(indexDoc.getFieldSettings()).isEqualTo(settings);
        assertThat(indexDoc.getRerankModelRef()).isEqualTo(rerankModel);
        assertThat(indexDoc.getRerankTextFieldSuffix()).isEqualTo("_text");
        assertThat(indexDoc.getRerankScoreFieldSuffix()).isEqualTo("_score");
        assertThat(indexDoc.getRerankScoreMinimum()).isEqualTo(0.5F);
    }

    @ParameterizedTest
    @MethodSource("takenIndexes")
    void aNewVersionsIndexNameMatchingAnythingIsRefusedBeforeAnythingIsCopied(final String index,
                                                                             final String lookedUp,
                                                                             final Presence presence,
                                                                             final boolean otherPipeline,
                                                                             final String said,
                                                                             final String free) {
        elasticSource(index);
        if (presence != null) {
            pipelines.presences.put(lookedUp, presence);
        }
        if (otherPipeline) {
            pipelines.productionPipeline("other", "Other-Indexing", TEMPLATE, PipelineLayers.layer("other")
                    .property("elasticIndexingFilter", "indexName", "acme-events-v2"));
        }

        final ToolResult refused = call("{\"build\": \"" + BUILD + "\", \"source_uuid\": \"p1\", \"new_name\": \""
                                        + ELASTIC_PIPELINE + "\"}", BuildToolCalls.answering(Map.of("value", true)));

        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).contains("(looked up as '" + lookedUp + "') is not free")
                .contains(said)
                .contains("Nothing was copied")
                .contains("'" + free + "' is free")
                .doesNotContain("DELETE");
        assertNothingCopied();
    }

    @Test
    void aNewVersionOfALuceneIndexingPipelineWritesToANewIndexDocBesideTheOld() {
        luceneSource();
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final Map<String, Object> made = PipelineWorld.json(call("{\"build\": \"" + BUILD + "\", \"source_uuid\": "
                                                                 + "\"p1\", \"new_name\": \"" + LUCENE_PIPELINE
                                                                 + "\"}", user.context()));

        // Proposed with the version's other names, in the one form.
        assertThat(user.seen().getLast()).contains("- **Index doc:** a new Lucene Index doc of its own, 'Azure "
                                                   + "Audit V1.1' beside 'Azure Audit V1.0', which stays as it is");
        final PipelineDoc copy = pipelines.pipelineNamed("Azure-Audit-V1.1-Indexing");
        final LuceneIndexDoc indexDoc = (LuceneIndexDoc) docNamed("Azure Audit V1.1");
        // The copy writes to the new doc, made in the build beside the old with its settings and the plan's fields.
        assertThat(PipelineDocs.addedProperties(copy)).contains(new PipelineProperty("indexingFilter", "index",
                new PipelinePropertyValue(new DocRef(LuceneIndexDoc.TYPE, indexDoc.getUuid(), "Azure Audit V1.1"))));
        assertThat(indexDoc.getVolumeGroupName()).isEqualTo("Fast");
        assertThat(pipelines.world.records().entry(BUILD, indexDoc.getUuid())).containsEntry("version_of", "ix1");
        final ArgumentCaptor<FieldPlan> planned = ArgumentCaptor.forClass(FieldPlan.class);
        Mockito.verify(luceneFields).addPromotedLuceneFields(Mockito.eq(new DocRef(LuceneIndexDoc.TYPE,
                indexDoc.getUuid(), "Azure Audit V1.1")), planned.capture());
        // The copied XSLT's plan names the new doc.
        assertThat(planned.getValue().indexName()).isEqualTo("Azure Audit V1.1");
        assertThat(KeptMapping.readMapping(((XsltDoc) docNamed("Azure-Audit-V1.1-Indexing-XSLT")).getDescription())
                .map(kept -> FieldPlan.fromJson(kept.payload()).indexName())).contains("Azure Audit V1.1");
        assertThat(made.get("lucene_index_docs")).asList().singleElement().asString().contains("Azure Audit V1.1");
        assertThat(String.valueOf(made.get("note"))).contains("its own Lucene Index doc 'Azure Audit V1.1'",
                "the old one unchanged");
        // The old doc is left as it is.
        assertThat(((LuceneIndexDoc) pipelines.world.docs.get("ix1")).getName()).isEqualTo("Azure Audit V1.0");
        Mockito.verify(luceneFields, Mockito.never()).addPromotedLuceneFields(Mockito.eq(new DocRef(
                LuceneIndexDoc.TYPE, "ix1", "Azure Audit V1.0")), Mockito.any());
    }

    @Test
    void aNewVersionsIndexDocNameIsProposedFreeAndAnotherDocsNameIsRefused() {
        luceneSource();
        // An earlier build left an Index doc of the next version's name: the next free one is proposed.
        pipelines.world.add(LuceneIndexDoc.TYPE, "Azure Audit V1.1", pipelines.world.folder("System/Feeds/Azure")
                .uuid, "ix-taken");

        final Map<String, Object> asked = PipelineWorld.json(call("{\"build\": \"" + BUILD + "\", \"source_uuid\": "
                                                                  + "\"p1\", \"new_name\": \"" + LUCENE_PIPELINE
                                                                  + "\"}", BuildToolCalls.context()));

        assertThat(asked).containsEntry("status", "needs_names");
        assertThat(String.valueOf(asked.get("new_version_names"))).contains("lucene_index_docs=[{",
                "beside=Azure Audit V1.0", "name=Azure Audit V1.2");

        // The user edits the name to one an Index doc has: refused, nothing copied.
        final Map<String, Object> answer = new LinkedHashMap<>(Map.of("value", true));
        answer.put("lucene_doc:ix1", "Azure Audit V1.1");
        final ToolResult refused = call("{\"build\": \"" + BUILD + "\", \"source_uuid\": \"p1\", \"new_name\": \""
                                        + LUCENE_PIPELINE + "\"}", BuildToolCalls.answering(answer));

        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).contains("Lucene Index doc(s) 'Azure Audit V1.1' (ix-taken) exist already",
                "Nothing was copied", "'Azure Audit V1.2' is free");
        assertNothingCopied();
        assertThat(pipelines.world.created).noneMatch(made -> made.startsWith(LuceneIndexDoc.TYPE + ":"));

        // The old doc's own name: refused as any of the original's names are.
        answer.put("lucene_doc:ix1", "Azure Audit V1.0");
        final ToolResult same = call("{\"build\": \"" + BUILD + "\", \"source_uuid\": \"p1\", \"new_name\": \""
                                     + LUCENE_PIPELINE + "\"}", BuildToolCalls.answering(answer));
        assertThat(same.text()).contains("Lucene Index doc name 'Azure Audit V1.0'");
    }

    static Stream<Arguments> originalNames() {
        return Stream.of(
                Arguments.of(CopyPipelineTool.NEW_NAME_ARG, ELASTIC_PIPELINE, "pipeline name '" + ELASTIC_PIPELINE
                                                                              + "'"),
                Arguments.of("doc:x1", "Acme-Events-V1.0-Indexing-XSLT", "document name "
                                                                         + "'Acme-Events-V1.0-Indexing-XSLT'"),
                Arguments.of("index_name", "acme-events-v1", "index name 'acme-events-v1'"),
                Arguments.of("index_doc:es1", "Acme-Events-V1.0", "Elastic Index doc name 'Acme-Events-V1.0'"));
    }

    static Stream<Arguments> takenIndexes() {
        return Stream.of(
                // Even an empty index.
                Arguments.of("acme-events-v1", "acme-events-v2", new Presence(State.PRESENT, List.of(),
                        List.of("acme-events-v2"), List.of(), 0L, null), false, "it matches an index "
                                                                                + "(acme-events-v2), holding 0 "
                                                                                + "document(s)", "acme-events-v3"),
                // A data stream, through the name's variable.
                Arguments.of("acme-{type}-v1", "acme-*-v2", new Presence(State.PRESENT, List.of("acme-web-v2"),
                        List.of(), List.of(), 12L, null), false, "it matches a data stream (acme-web-v2), holding "
                                                                 + "12 document(s)", "acme-{type}-v3"),
                Arguments.of("acme-events-v1", "acme-events-v2", new Presence(State.PRESENT, List.of(), List.of(),
                        List.of("acme-events-v2"), null, null), false, "it matches an alias (acme-events-v2), "
                                                                       + "holding a number of documents that "
                                                                       + "couldn't be counted", "acme-events-v3"),
                // Another Stroom pipeline's index, though nothing is on the cluster yet.
                Arguments.of("acme-events-v1", "acme-events-v2", null, true, "pipeline 'Other-Indexing' writes to "
                                                                             + "'acme-events-v2'", "acme-events-v3"),
                // Not known is never free.
                Arguments.of("acme-events-v1", "acme-events-v2", Presence.unknown("unauthorized"), false,
                        "couldn't be looked up on cluster ES_DEV (unauthorized)", "acme-events-v3"));
    }

    // p1, a promoted Lucene indexing pipeline writing to the Index doc 'Azure Audit V1.0' with its own XSLT keeping
    // its index plan, the tool given the new versions' Lucene Index docs.
    private void luceneSource() {
        pipelines.template(TEMPLATE.getUuid(), TEMPLATE.getName(), PipelineLayers.layer(TEMPLATE.getUuid())
                .chain("xsltFilter", "XSLTFilter", "indexingFilter", "IndexingFilter"));
        final String folder = pipelines.world.folder("System/Feeds/Azure").uuid;
        final String xsltName = "Azure-Audit-V1.0-Indexing-XSLT";
        final FieldPlan plan = FieldPlan.fromJson(Map.of("backend", "lucene", "index_name", "Azure Audit V1.0",
                "time_field", "EventTime", "fields", List.of(
                        Map.of("name", "EventTime", "type", "date", "source", "EventTime/TimeCreated"),
                        Map.of("name", "FileName", "type", "keyword", "source", "EventDetail/View/File/Name"))));
        pipelines.world.add(XsltDoc.TYPE, xsltName, folder, "x1");
        pipelines.world.docs.put("x1", XsltDoc.builder().uuid("x1").name(xsltName).version("v0")
                .description(KeptMapping.withMapping("Indexes Azure audit.", "index", plan.toJson()))
                .data("<xsl:stylesheet/>").build());
        pipelines.world.add(LuceneIndexDoc.TYPE, "Azure Audit V1.0", folder, "ix1");
        pipelines.world.docs.put("ix1", LuceneIndexDoc.builder().uuid("ix1").name("Azure Audit V1.0").version("v0")
                .volumeGroupName("Fast").timeField("EventTime").build());
        pipelines.productionPipeline("p1", LUCENE_PIPELINE, TEMPLATE, PipelineLayers.layer("p1")
                .property("xsltFilter", "xslt", new DocRef(XsltDoc.TYPE, "x1", xsltName))
                .property("indexingFilter", "index", new DocRef(LuceneIndexDoc.TYPE, "ix1", "Azure Audit V1.0")));
        tool.setLuceneVersions(() -> new LuceneIndexVersions(pipelines.world.guard(), pipelines.world.records(),
                pipelines.world.documentAccess, luceneFields, new PipelineIndex(() -> pipelines.feeds.docFinder,
                pipelines.world.documentAccess)));
    }

    // p1, a promoted Elasticsearch indexing pipeline writing to the index on ES_DEV with its own XSLT, and the
    // promoted Elastic Index doc naming the index.
    private void elasticSource(final String index) {
        elasticSource(index, ELASTIC_PIPELINE, "Acme-Events-V1.0-Indexing-XSLT", "Acme-Events-V1.0");
    }

    // p1 as above, under the names given.
    private void elasticSource(final String index,
                               final String pipeline,
                               final String xsltName,
                               final String indexDocName) {
        pipelines.template(TEMPLATE.getUuid(), TEMPLATE.getName(), PipelineLayers.layer(TEMPLATE.getUuid())
                .chain("xsltFilter", "XSLTFilter", "elasticIndexingFilter", "ElasticIndexingFilter"));
        final String folder = pipelines.world.folder("System/Feeds/Acme").uuid;
        pipelines.world.add(XsltDoc.TYPE, xsltName, folder, "x1");
        pipelines.world.docs.put("x1", XsltDoc.builder().uuid("x1").name(xsltName)
                .version("v0").data("<xsl:stylesheet/>").build());
        pipelines.productionPipeline("p1", pipeline, TEMPLATE, PipelineLayers.layer("p1")
                .property("xsltFilter", "xslt", new DocRef(XsltDoc.TYPE, "x1", xsltName))
                .property("elasticIndexingFilter", "indexName", index)
                .property("elasticIndexingFilter", "cluster", CLUSTER));
        pipelines.world.add(ElasticIndexDoc.TYPE, indexDocName, folder, "es1");
        pipelines.world.docs.put("es1", ElasticIndexDoc.builder().uuid("es1").name(indexDocName)
                .version("v0").indexName(index).clusterRef(CLUSTER).build());
    }

    // A small Elasticsearch plan writing to the index given.
    private static FieldPlan plan(final String index) {
        return FieldPlan.fromJson(Map.of("backend", "elasticsearch", "index_name", index, "time_field", "@timestamp",
                "fields", List.of(
                        Map.of("name", "StreamId", "type", "id", "source", "@StreamId"),
                        Map.of("name", "EventId", "type", "id", "source", "@EventId"),
                        Map.of("name", "@timestamp", "type", "date", "source", "EventTime/TimeCreated"))));
    }

    // No pipeline, XSLT or Elastic Index doc made (the build's record may be).
    private void assertNothingCopied() {
        assertThat(pipelines.world.created).noneMatch(made -> made.startsWith(PipelineDoc.TYPE + ":")
                                                              || made.startsWith(XsltDoc.TYPE + ":")
                                                              || made.startsWith(ElasticIndexDoc.TYPE + ":"));
    }


    // The build's start: a pipeline described in place, with the XSLT it described.
    private void describedInPlace(final String pipeline, final String xslt) {
        pipelines.feeds.facts.startFrom = Map.of("choice", InPlaceInduction.IN_PLACE, "pipeline", Map.of("name",
                "ACME-V1 - Indexing", "uuid", pipeline), InPlaceInduction.IN_PLACE, Map.of(InPlaceInduction.XSLT,
                Map.of("type", XsltDoc.TYPE, "uuid", xslt, "name", "ACME-V1-XSLT")));
    }

    private void source() {
        pipelines.template(TEMPLATE.getUuid(), TEMPLATE.getName(), PipelineLayers.layer(TEMPLATE.getUuid())
                .chain("dsParser", "DSParser", "splitFilter", "SplitFilter", "xsltFilter", "XSLTFilter"));
        pipelines.world.add(XsltDoc.TYPE, "ACME-V1-XSLT", pipelines.world.folder("System/Feeds/Acme").uuid, "x1");
        pipelines.world.docs.put("x1", XsltDoc.builder().uuid("x1").name("ACME-V1-XSLT").version("v0")
                .data("<xsl:stylesheet/>").build());
        pipelines.world.add(TextConverterDoc.TYPE, "ACME-V1", pipelines.world.folder("System/Feeds/Acme").uuid, "t1");
        pipelines.world.docs.put("t1", TextConverterDoc.builder().uuid("t1").name("ACME-V1").version("v0")
                .data("<dataSplitter/>").build());
        final PipelineDoc doc = pipelines.productionPipeline("p1", "ACME-V1 - Indexing", TEMPLATE,
                PipelineLayers.layer("p1")
                        .element("extraFilter", "XSLTFilter")
                        .link("xsltFilter", "extraFilter")
                        .property("xsltFilter", "xslt", new DocRef(XsltDoc.TYPE, "x1", "ACME-V1-XSLT"))
                        .property("dsParser", "textConverter", new DocRef(TextConverterDoc.TYPE, "t1", "ACME-V1")));
        pipelines.world.docs.put("p1", doc.copy().description("Indexes Acme.").build());
    }

    private Object docNamed(final String name) {
        return pipelines.world.nodes.values().stream()
                .filter(node -> name.equals(node.name) && pipelines.world.tags(node.uuid).contains(WriteGuard.MANAGED))
                .map(node -> pipelines.world.docs.get(node.uuid))
                .findFirst()
                .orElseThrow();
    }

    private ToolResult call(final String arguments, final ToolCallContext context) {
        return ShownFirst.execute(tool, BuildToolCalls.call(ToolName.COPY_PIPELINE.id(), arguments), context);
    }
}
