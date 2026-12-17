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

import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema;
import stroom.ai.impl.tools.generation.MappingFacts;
import stroom.ai.impl.tools.sample.StroomInput;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.docref.DocRef;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.TextConverterDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.pipeline.shared.data.PipelineDataBuilder;
import stroom.pipeline.shared.data.PipelineElement;
import stroom.pipeline.shared.data.PipelineLink;
import stroom.pipeline.shared.data.PipelineProperty;
import stroom.pipeline.shared.data.PipelinePropertyValue;
import stroom.pipeline.shared.data.PipelineReference;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/// create_pipeline: pipelines made from a template in a build, a production pipeline's next version, and standalone
/// pipelines.
class TestCreatePipelineTool {

    private static final String BUILD = PipelineWorld.BUILD;
    private static final String TEMPLATE = PipelineWorld.TEMPLATE_UUID;

    // NUL-separated fields, values holding spaces.
    private static final String NUL_CONVERTER = "6a1f0c2e-1b3d-4c5e-8f70-9a0b1c2d3e4f";
    private static final String CSV_CONVERTER = "7b2e1d3f-2c4e-4d6f-9a81-0b1c2d3e4f50";
    private static final String NUL_FIELDS = "2026-11-30 10:00\u0000alice smith\u0000LOGIN\n"
                                             + "2026-11-30 10:05\u0000bob jones\u0000PAY RUN\n";

    private final PipelineWorld pipelines = new PipelineWorld();
    private final CreatePipelineTool tool = pipelines.createTool();

    @Test
    void theUserConfirmsTheTemplateAndNameAndTheChildTakesTheBuildsDocuments() {
        textTemplate();
        pipelines.textConverter("tc", "Acme-Splitter");
        pipelines.xslt("x1", "Acme-Events", Map.of());
        final String arguments = "{\"build\": \"acme-v1\", \"name\": \"Acme-V1-Events\", \"template\": "
                                 + "\"Event Data (Text)\", \"description\": \"Acme's events\"}";

        // Nothing made until the user agrees, which they can't without a form.
        assertThat(call(arguments, BuildToolCalls.context()).text())
                .startsWith("Not done: Create pipeline 'Acme-V1-Events' from template 'Event Data (Text)'.");
        assertThat(pipelines.pipelineNamed("Acme-V1-Events")).isNull();

        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of());
        final Map<String, Object> made = PipelineWorld.json(call(arguments, user.context()));

        assertThat(user.forms()).singleElement().satisfies(form -> {
            assertThat(form.get("summary")).isEqualTo("Create pipeline 'Acme-V1-Events' from template 'Event Data "
                                                      + "(Text)'");
            assertThat(form.get("details")).isEqualTo(Map.of("build", BUILD, "pipeline name", "Acme-V1-Events",
                    "template", "Event Data (Text)", "sets", "dsParser.textConverter, translationFilter.xslt",
                    "filled from the build", "dsParser.textConverter = Acme-Splitter (the build's only "
                                             + "TextConverter), translationFilter.xslt = Acme-Events (the build's "
                                             + "only XSLT)"));
        });

        final PipelineDoc doc = pipelines.pipelineNamed("Acme-V1-Events");
        assertThat(doc.getParentPipeline()).isEqualTo(new DocRef(PipelineDoc.TYPE, TEMPLATE, "Event Data (Text)"));
        assertThat(doc.getDescription()).isEqualTo("Acme's events");
        assertThat(PipelineDocs.addedProperties(doc)).containsExactly(
                new PipelineProperty("dsParser", "textConverter", new PipelinePropertyValue(new DocRef(
                        "TextConverter", "tc", "Acme-Splitter"))),
                new PipelineProperty("translationFilter", "xslt", new PipelinePropertyValue(new DocRef("XSLT", "x1",
                        "Acme-Events"))));
        // Inherited, not copied: the child adds no elements of its own.
        assertThat(doc.getPipelineData().getAddedElements()).isEmpty();
        // In the build's Events folder, with the converter and XSLT it runs.
        final DocRef ref = doc.asDocRef();
        assertThat(pipelines.world.guard().buildOf(ref)).contains(BUILD);
        assertThat(pipelines.world.tags(doc.getUuid())).contains(WriteGuard.MANAGED, WriteGuard.GENERATED);
        assertThat(pipelines.world.documentAccess.path(ref)).endsWith("/" + BUILD + "/Events");
        assertThat(pipelines.world.documentAccess.path(new DocRef("XSLT", "x1"))).endsWith("/Events");
        assertThat(made).containsEntry("type", "Pipeline").containsEntry("uuid", doc.getUuid())
                .containsEntry("template", "Event Data (Text)")
                .containsEntry("sets", List.of("dsParser.textConverter", "translationFilter.xslt"))
                .containsKey("filled_from_build").containsKey("next").doesNotContainKey("still_to_set");
    }

    @Test
    void theNameTheUserCorrectsInTheFormIsTheOneMade() {
        textTemplate();
        pipelines.textConverter("tc", "Acme-Splitter");

        final Map<String, Object> made = PipelineWorld.json(call("{\"build\": \"acme-v1\", \"name\": "
                                                                 + "\"Acme-Events\", \"template_uuid\": \""
                                                                 + TEMPLATE + "\"}",
                BuildToolCalls.answering(Map.of("name", "ACME-V1-Events"))));

        assertThat(made).containsEntry("name", "ACME-V1-Events")
                .containsEntry("changed_by_user", Map.of("name", "ACME-V1-Events"));
        assertThat(pipelines.pipelineNamed("ACME-V1-Events")).isNotNull();
        // No XSLT yet: made, with what it still needs said.
        assertThat(made).containsEntry("still_to_set", List.of("translationFilter.xslt"));
        assertThat(String.valueOf(made.get("hint"))).startsWith("The pipeline cannot run until "
                                                                + "['translationFilter.xslt'] is set");
    }

    @Test
    void anElementTheTemplateLacksOrItsValidationIsRefusedBeforeTheUserIsAsked() {
        textTemplate();

        final ToolResult unknown = call("{\"build\": \"acme-v1\", \"name\": \"P\", \"template_uuid\": \"" + TEMPLATE
                                        + "\", \"set_properties\": \"xsltFilter.xslt=x\"}", BuildToolCalls.context());
        final ToolResult validation = call("{\"build\": \"acme-v1\", \"name\": \"P\", \"template_uuid\": \""
                                           + TEMPLATE + "\", \"set_properties\": [{\"element\": \"schemaFilter\", "
                                           + "\"name\": \"schemaGroup\", \"value\": \"OTHER\"}]}",
                BuildToolCalls.context());

        assertThat(unknown.isError()).isTrue();
        assertThat(unknown.text()).isEqualTo("The pipeline has no element(s) ['xsltFilter']; its elements are "
                                             + "['dsParser', 'schemaFilter', 'streamAppender', "
                                             + "'translationFilter']");
        assertThat(validation.text()).contains("Fix the output instead");
        assertThat(pipelines.world.created).isEmpty();
    }

    @Test
    void anotherSourcesXsltIsRefused() {
        textTemplate();
        pipelines.textConverter("tc", "Acme-Splitter");
        pipelines.world.add("XSLT", "Other-Events", pipelines.world.folder("System/XSLT").uuid, "other");

        final ToolResult refused = call("{\"build\": \"acme-v1\", \"name\": \"P\", \"template_uuid\": \"" + TEMPLATE
                                        + "\", \"set_properties\": [{\"element\": \"translationFilter\", \"name\": "
                                        + "\"xslt\", \"doc_uuid\": \"other\", \"doc_type\": \"XSLT\"}]}",
                BuildToolCalls.context());

        assertThat(refused.text()).startsWith("translationFilter.xslt: XSLT other is not a document of build "
                                              + "'acme-v1'.")
                .endsWith("call again with reuse_existing_docs=true.");
    }

    @Test
    void aSecondParserIsRefusedWithWhereHeldXmlIsRead() {
        // Seen in testing: the agent pushed for an XMLFragmentParser after the splitter, to read the XML a syslog
        // message held.
        textTemplate();
        pipelines.feeds.facts.ownRaw = List.of(7L);
        pipelines.feeds.facts.profiler = text -> FakeBuildFacts.profileOf("syslog rfc3164");

        final ToolResult added = call("{\"build\": \"acme-v1\", \"name\": \"P\", \"template_uuid\": \"" + TEMPLATE
                                      + "\", \"set_properties\": \"xmlFragmentParser.textConverter=tc\"}",
                BuildToolCalls.context());
        final ToolResult replaced = call("{\"build\": \"acme-v1\", \"name\": \"P\", \"template_uuid\": \""
                                         + TEMPLATE + "\", \"replace_parser\": \"XMLFragmentParser\"}",
                BuildToolCalls.context());

        assertThat(added.isError()).isTrue();
        assertThat(added.text()).startsWith("The pipeline already has its parser ['dsParser'], so it can't have "
                                            + "['xmlFragmentParser'] too.")
                .endsWith(PipelineWrites.ONE_PARSER);
        assertThat(replaced.isError()).isTrue();
        assertThat(replaced.text()).contains("text that only DSParser reads, not XMLFragmentParser")
                .endsWith(PipelineWrites.ONE_PARSER);
        assertThat(pipelines.world.created).isEmpty();
    }

    @Test
    void theParserIsSwappedForXmlFragmentsAndFedFromSource() {
        pipelines.template(TEMPLATE, "Event Data (XML)", PipelineLayers.layer(TEMPLATE).chain("Source", "Source",
                        "xmlParser", "XMLParser", "translationFilter", "XSLTFilter", "streamAppender", "StreamAppender")
                .property("streamAppender", "streamType", "Events"));
        pipelines.textConverter("tc", "Acme-Wrapper");
        pipelines.xslt("x1", "Acme-Events", Map.of());

        final Map<String, Object> made = PipelineWorld.json(call("{\"build\": \"acme-v1\", \"name\": \"P\", "
                                                                 + "\"template_uuid\": \"" + TEMPLATE + "\", "
                                                                 + "\"replace_parser\": \"XMLFragmentParser\"}",
                BuildToolCalls.answering(Map.of())));

        final PipelineDoc doc = pipelines.pipelineNamed("P");
        assertThat(doc.getPipelineData().getAddedElements()).containsExactly(
                new PipelineElement("xmlFragmentParser", "XMLFragmentParser"));
        assertThat(doc.getPipelineData().getRemovedElements()).containsExactly(
                new PipelineElement("xmlParser", "XMLParser"));
        assertThat(doc.getPipelineData().getAddedLinks()).containsExactly(
                new PipelineLink("Source", "xmlFragmentParser"),
                new PipelineLink("xmlFragmentParser", "translationFilter"));
        assertThat(made.get("sets")).isEqualTo(List.of("translationFilter.xslt",
                "xmlFragmentParser.textConverter"));
    }

    @Test
    void aJsonArraySampleIsReadItemByItem() {
        pipelines.template(TEMPLATE, "Event Data (JSON)", PipelineLayers.layer(TEMPLATE).chain("jsonParser",
                        "JSONParser", "translationFilter", "XSLTFilter", "streamAppender", "StreamAppender")
                .property("streamAppender", "streamType", "Events"));
        pipelines.xslt("x1", "Acme-Events", null);
        pipelines.feeds.facts.ownRaw = List.of(7L);
        pipelines.feeds.facts.profiler = text -> FakeBuildFacts.profileOf("json array");

        final Map<String, Object> made = PipelineWorld.json(call("{\"build\": \"acme-v1\", \"name\": \"P\", "
                                                                 + "\"template_uuid\": \"" + TEMPLATE + "\"}",
                BuildToolCalls.answering(Map.of())));

        assertThat(made.get("filled_from_build")).isEqualTo(List.of(
                "translationFilter.xslt = Acme-Events (the build's only XSLT)",
                "jsonParser.addRootObject = false (the sample is a JSON array: each item is a record)"));
        assertThat(PipelineDocs.addedProperties(pipelines.pipelineNamed("P"))).contains(
                new PipelineProperty("jsonParser", "addRootObject", new PipelinePropertyValue(false)));
    }

    @Test
    void theJsonParserKeepsLongValuesWholeWhereTheUserChoseThat() {
        // The user chose to keep long values whole (draft_translation_mapping long_values=whole): the JSON parser's
        // limit raised past them, rather than the agent having to remember to.
        pipelines.template(TEMPLATE, "Event Data (JSON)", PipelineLayers.layer(TEMPLATE).chain("jsonParser",
                        "JSONParser", "translationFilter", "XSLTFilter", "streamAppender", "StreamAppender")
                .property("streamAppender", "streamType", "Events"));
        pipelines.xslt("x1", "Acme-Events", null);
        pipelines.world.records().rememberLongValues(PipelineWorld.BUILD, Map.of("choice", "whole", "limit", 60_000,
                "longest", 25_486, "fields", List.of("body"), "recorded", "2026-11-22"));

        final Map<String, Object> made = PipelineWorld.json(call("{\"build\": \"acme-v1\", \"name\": \"P\", "
                                                                 + "\"template_uuid\": \"" + TEMPLATE + "\"}",
                BuildToolCalls.answering(Map.of())));

        assertThat(String.valueOf(made.get("filled_from_build"))).contains("jsonParser.stringTruncateLength = 60000 "
                                                                          + "(the user chose to keep string values");
        assertThat(PipelineDocs.addedProperties(pipelines.pipelineNamed("P"))).contains(
                new PipelineProperty("jsonParser", "stringTruncateLength", new PipelinePropertyValue(60_000)));

        // Set by the agent, it is the agent's.
        final Map<String, Object> given = PipelineWorld.json(call("{\"build\": \"acme-v1\", \"name\": \"Q\", "
                                                                  + "\"template_uuid\": \"" + TEMPLATE + "\", "
                                                                  + "\"set_properties\": "
                                                                  + "\"jsonParser.stringTruncateLength=90000\"}",
                BuildToolCalls.answering(Map.of())));
        assertThat(String.valueOf(given.get("filled_from_build"))).doesNotContain("stringTruncateLength");
        assertThat(PipelineDocs.addedProperties(pipelines.pipelineNamed("Q"))).contains(
                new PipelineProperty("jsonParser", "stringTruncateLength", new PipelinePropertyValue(90_000)));
    }

    @Test
    void theJsonParserIsLeftAsItIsWhereTheUserChoseToCutLongValues() {
        pipelines.template(TEMPLATE, "Event Data (JSON)", PipelineLayers.layer(TEMPLATE).chain("jsonParser",
                        "JSONParser", "translationFilter", "XSLTFilter", "streamAppender", "StreamAppender")
                .property("streamAppender", "streamType", "Events"));
        pipelines.xslt("x1", "Acme-Events", null);
        pipelines.world.records().rememberLongValues(PipelineWorld.BUILD, Map.of("choice", "cut", "longest", 25_486,
                "recorded", "2026-11-22"));

        final Map<String, Object> made = PipelineWorld.json(call("{\"build\": \"acme-v1\", \"name\": \"P\", "
                                                                 + "\"template_uuid\": \"" + TEMPLATE + "\"}",
                BuildToolCalls.answering(Map.of())));

        assertThat(String.valueOf(made.get("filled_from_build"))).doesNotContain("stringTruncateLength");
    }

    @Test
    void referenceDataIsAttachedForTheTranslationsLookups() {
        textTemplate();
        pipelines.textConverter("tc", "Acme-Splitter");
        pipelines.xslt("x1", "Acme-Events", Map.of());
        pipelines.productionPipeline(PipelineWorld.LOADER, "Reference Loader", null,
                PipelineLayers.layer(PipelineWorld.LOADER));
        pipelines.feeds.feedAt("System/Feeds", "ACME-USERS", "f-users");
        Mockito.when(pipelines.referenceData.resolveLoader("ACME-USERS")).thenReturn(PipelineWorld.LOADER);

        final Map<String, Object> made = PipelineWorld.json(call("{\"build\": \"acme-v1\", \"name\": \"P\", "
                                                                 + "\"template_uuid\": \"" + TEMPLATE + "\", "
                                                                 + "\"references\": [{\"feed\": \"ACME-USERS\"}]}",
                BuildToolCalls.answering(Map.of())));

        assertThat(made.get("reference_data")).isEqualTo(List.of("ACME-USERS via Reference Loader"));
        assertThat(pipelines.pipelineNamed("P").getPipelineData().getAddedPipelineReferences()).singleElement()
                .satisfies(reference -> assertThat(reference.getElement()).isEqualTo("translationFilter"));
    }

    @Test
    void anAggregatedFeedsGroupIsItsPipelinesXsltAndItsCommonModuleNever() {
        textTemplate();
        pipelines.textConverter("tc", "Acme-Splitter");
        // A group and the feed's common module, each keeping a mapping, as the generator marks them.
        pipelines.xslt("g1", "ACME mail", Map.of());
        pipelines.world.docs.put("g1", ((XsltDoc) pipelines.world.docs.get("g1")).copy()
                .data(module("group", "acme_mail")).build());
        pipelines.xslt("c1", "ACME common", Map.of());
        pipelines.world.docs.put("c1", ((XsltDoc) pipelines.world.docs.get("c1")).copy()
                .data(module("common", "acme_common")).build());

        // The common module is imported by the groups, never a pipeline's XSLT.
        final ToolResult refused = call("{\"build\": \"acme-v1\", \"name\": \"P\", \"template_uuid\": \""
                                        + TEMPLATE + "\", \"set_properties\": [{\"element\": "
                                        + "\"translationFilter\", \"name\": \"xslt\", \"doc_uuid\": \"c1\", "
                                        + "\"doc_type\": \"XSLT\"}]}", BuildToolCalls.answering(Map.of()));
        assertThat(refused.text()).contains("common module, which its source type groups import");

        // Left unset, the build's group is filled in (not the common module, though it keeps a mapping).
        final Map<String, Object> made = PipelineWorld.json(call("{\"build\": \"acme-v1\", \"name\": \"P\", "
                                                                 + "\"template_uuid\": \"" + TEMPLATE + "\"}",
                BuildToolCalls.answering(Map.of())));

        assertThat(String.valueOf(made.get("filled_from_build"))).contains("translationFilter.xslt = ACME mail");
    }

    @Test
    void aGroupsPipelineIsNamedForItRunsItsXsltWritesToItsOutputFeedAndLoadsItsReferenceData() {
        textTemplate();
        pipelines.textConverter("tc", "Acme-Splitter");
        pipelines.xslt("g1", "ACME mail", Map.of());
        pipelines.xslt("g2", "ACME web", Map.of());
        pipelines.productionPipeline(PipelineWorld.LOADER, "Reference Loader", null,
                PipelineLayers.layer(PipelineWorld.LOADER));
        pipelines.feeds.feedAt("System/Feeds", "ACME-USERS", "f-users");
        pipelines.feeds.feedAt("System/Feeds", "ACME-MAIL-EVENTS", "f-mail");
        Mockito.when(pipelines.referenceData.resolveLoader("ACME-USERS")).thenReturn(PipelineWorld.LOADER);
        final SourceTypeGroups groups = Mockito.mock(SourceTypeGroups.class);
        tool.setGroups(() -> groups);
        final Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("name", "MailIn");
        row.put("group", "ACME mail");
        row.put("output_feed", "ACME-MAIL-EVENTS");
        row.put("references", List.of(Map.of("feed", "ACME-USERS")));
        final SourceTypeGroups.GroupRun mail = new SourceTypeGroups.GroupRun("ACME", "ACME mail", "g1",
                List.of(row));
        Mockito.when(groups.groupNamed(BUILD, "ACME mail")).thenReturn(mail);
        Mockito.when(groups.groupOf(BUILD, "g1")).thenReturn(Optional.of(mail));
        Mockito.when(groups.pipelineMade(Mockito.any(), Mockito.eq(BUILD), Mockito.eq("ACME mail"), Mockito.any(),
                Mockito.any()))
                .thenReturn(List.of("MailIn"));

        // No name, no XSLT given: the group's, named for it (two group XSLTs in the build, so none is guessed).
        final Map<String, Object> made = PipelineWorld.json(call("{\"build\": \"acme-v1\", \"group\": "
                                                                 + "\"ACME mail\", \"template_uuid\": \""
                                                                 + TEMPLATE + "\"}",
                BuildToolCalls.answering(Map.of())));

        assertThat(made).containsEntry("name", "ACME ACME mail V1.0").containsEntry("group", "ACME mail")
                .containsEntry("source_types", List.of("MailIn"));
        assertThat(made.get("reference_data")).isEqualTo(List.of("ACME-USERS via Reference Loader"));
        assertThat(String.valueOf(made.get("filled_from_build"))).contains("streamAppender.feed = ACME-MAIL-EVENTS");
        final PipelineDoc doc = pipelines.pipelineNamed("ACME ACME mail V1.0");
        assertThat(PipelineDocs.addedProperties(doc)).contains(
                new PipelineProperty("translationFilter", "xslt", new PipelinePropertyValue(new DocRef("XSLT", "g1",
                        "ACME mail"))));
        assertThat(PipelineDocs.addedProperties(doc)).anySatisfy(property -> {
            assertThat(property.getElement()).isEqualTo("streamAppender");
            assertThat(property.getName()).isEqualTo("feed");
            assertThat(property.getValue().getEntity().getUuid()).isEqualTo("f-mail");
        });
        Mockito.verify(groups).pipelineMade(Mockito.any(), Mockito.eq(BUILD), Mockito.eq("ACME mail"),
                Mockito.eq(new DocRef(PipelineDoc.TYPE, doc.getUuid(), "ACME ACME mail V1.0")), Mockito.any());

        // One pipeline a group: a second running its XSLT is refused.
        final ToolResult again = call("{\"build\": \"acme-v1\", \"name\": \"Another\", \"group\": \"ACME mail\", "
                                      + "\"template_uuid\": \"" + TEMPLATE + "\"}", BuildToolCalls.answering(Map.of()));
        assertThat(again.text()).contains("runs group 'ACME mail''s XSLT already", "a group has one pipeline");
    }

    @Test
    void aGroupsPipelineIsProposedWithTheGroupsNameWhateverNameTheAgentPasses() {
        // Seen in chat 184: build_translation_xslt named the group's pipeline '<feed> <group> V1.0', the agent
        // passed a name of its own with no group=, and the tool found the group by its XSLT but kept the agent's
        // name.
        textTemplate();
        pipelines.textConverter("tc", "Acme-Splitter");
        pipelines.xslt("g1", "ACME mail", Map.of());
        final SourceTypeGroups groups = Mockito.mock(SourceTypeGroups.class);
        tool.setGroups(() -> groups);
        final Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("name", "MailIn");
        row.put("group", "ACME mail");
        row.put("pipeline", Map.of("name", "ACME ACME mail V1.0"));
        final SourceTypeGroups.GroupRun mail = new SourceTypeGroups.GroupRun("ACME", "ACME mail", "g1",
                List.of(row));
        Mockito.when(groups.groupOf(BUILD, "g1")).thenReturn(Optional.of(mail));
        Mockito.when(groups.pipelineMade(Mockito.any(), Mockito.eq(BUILD), Mockito.eq("ACME mail"), Mockito.any(),
                Mockito.any()))
                .thenReturn(List.of("MailIn"));
        final String arguments = "{\"build\": \"acme-v1\", \"name\": \"Acme-V1-Events\", \"template_uuid\": \""
                                 + TEMPLATE + "\"}";

        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of());
        final Map<String, Object> made = PipelineWorld.json(call(arguments, user.context()));

        assertThat(user.forms()).singleElement().satisfies(form -> {
            assertThat(form.get("summary")).isEqualTo("Create pipeline 'ACME ACME mail V1.0' from template 'Event "
                                                      + "Data (Text)'");
            assertThat(String.valueOf(((Map<?, ?>) form.get("details")).get("pipeline name")))
                    .isEqualTo("ACME ACME mail V1.0 (group 'ACME mail''s pipeline name, in place of "
                               + "'Acme-V1-Events')");
        });
        assertThat(made).containsEntry("name", "ACME ACME mail V1.0").containsEntry("group", "ACME mail");
        assertThat(String.valueOf(made.get("name_note"))).contains("'ACME ACME mail V1.0'", "group 'ACME mail'",
                "not 'Acme-V1-Events'");
        assertThat(pipelines.pipelineNamed("Acme-V1-Events")).isNull();
    }

    @Test
    void theUserCanStillNameAGroupsPipelineInTheForm() {
        textTemplate();
        pipelines.textConverter("tc", "Acme-Splitter");
        pipelines.xslt("g1", "ACME mail", Map.of());
        final SourceTypeGroups groups = Mockito.mock(SourceTypeGroups.class);
        tool.setGroups(() -> groups);
        final Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("name", "MailIn");
        row.put("group", "ACME mail");
        final SourceTypeGroups.GroupRun mail = new SourceTypeGroups.GroupRun("ACME", "ACME mail", "g1",
                List.of(row));
        Mockito.when(groups.groupOf(BUILD, "g1")).thenReturn(Optional.of(mail));
        Mockito.when(groups.pipelineMade(Mockito.any(), Mockito.eq(BUILD), Mockito.eq("ACME mail"), Mockito.any(),
                Mockito.any()))
                .thenReturn(List.of("MailIn"));

        // No pipeline in the registry yet: named as build_translation_xslt names it, then changed by the user.
        final Map<String, Object> made = PipelineWorld.json(call("{\"build\": \"acme-v1\", \"name\": "
                                                                 + "\"Acme-V1-Events\", \"template_uuid\": \""
                                                                 + TEMPLATE + "\"}",
                BuildToolCalls.answering(Map.of("name", "Mail-V1.0-Events"))));

        assertThat(made).containsEntry("name", "Mail-V1.0-Events").doesNotContainKey("name_note");
        assertThat(pipelines.pipelineNamed("Mail-V1.0-Events")).isNotNull();
    }

    @Test
    void aGroupsPipelineIsRefusedUntilItsOutputFeedIsMade() {
        textTemplate();
        pipelines.textConverter("tc", "Acme-Splitter");
        pipelines.xslt("g1", "ACME mail", Map.of());
        final SourceTypeGroups groups = Mockito.mock(SourceTypeGroups.class);
        tool.setGroups(() -> groups);
        final Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("name", "MailIn");
        row.put("group", "ACME mail");
        row.put("output_feed", "");
        final SourceTypeGroups.GroupRun mail = new SourceTypeGroups.GroupRun("ACME", "ACME mail", "g1",
                List.of(row));
        Mockito.when(groups.groupOf(BUILD, "g1")).thenReturn(Optional.of(mail));

        // Its XSLT given in set_properties: the group is found by its XSLT.
        final ToolResult refused = call("{\"build\": \"acme-v1\", \"template_uuid\": \"" + TEMPLATE + "\", "
                                        + "\"set_properties\": [{\"element\": \"translationFilter\", \"name\": "
                                        + "\"xslt\", \"doc_uuid\": \"g1\", \"doc_type\": \"XSLT\"}]}",
                BuildToolCalls.answering(Map.of()));

        assertThat(refused.text()).contains("output feed of its own, not made yet", "create_feed",
                "group='ACME mail'");
        Mockito.verify(groups, Mockito.never()).pipelineMade(Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any());
    }

    // An XSLT as the generator writes an aggregated feed's module: its marker.
    private static String module(final String kind, final String mode) {
        return "<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" "
               + "xmlns:mcp=\"" + MappingFacts.MCP_NS + "\" version=\"3.0\"><mcp:module kind=\"" + kind
               + "\" name=\"ACME\" mode=\"" + mode + "\"/></xsl:stylesheet>";
    }

    @Test
    void aStandaloneKafkaPipelineIsAChainOfItsOwnWithOneEventARecord() {
        final DocRef kafka = pipelines.world.add("KafkaConfig", "Kafka-Dev",
                pipelines.world.folder("System/Kafka").uuid, "k1").docRef();
        pipelines.xslt("cef", "Acme-CEF", null);

        final ToolResult missing = call("{\"build\": \"acme-v1\", \"name\": \"Acme-CEF\", \"standalone\": "
                                        + "\"kafka\", \"set_properties\": \"xsltFilter.xslt=cef\"}",
                BuildToolCalls.context());
        final ToolResult both = call("{\"build\": \"acme-v1\", \"name\": \"Acme-CEF\", \"standalone\": \"kafka\", "
                                     + "\"template\": \"T\"}", BuildToolCalls.context());
        final Map<String, Object> made = PipelineWorld.json(call("{\"build\": \"acme-v1\", \"name\": \"Acme-CEF\", "
                                                                 + "\"standalone\": \"kafka\", \"set_properties\": "
                                                                 + "[{\"element\": \"xsltFilter\", \"name\": \"xslt\", "
                                                                 + "\"doc_uuid\": \"cef\", \"doc_type\": \"XSLT\"}, "
                                                                 + "{\"element\": \"standardKafkaProducer\", "
                                                                 + "\"name\": \"kafkaConfig\", \"doc_uuid\": \"k1\", "
                                                                 + "\"doc_type\": \"KafkaConfig\"}]}",
                BuildToolCalls.answering(Map.of())));

        assertThat(missing.text()).isEqualTo("set_properties needs ['standardKafkaProducer.kafkaConfig']: the CEF "
                                             + "XSLT draft_cef_mapping saved, and the KafkaConfig the user picks "
                                             + "(draft_cef_mapping lists them as kafka_configs)");
        assertThat(both.text()).isEqualTo("standalone is for when there is no template: give it, or a template, "
                                          + "not both");
        assertThat(made).containsEntry("chain", "Source -> xmlParser -> splitFilter -> xsltFilter -> schemaFilter "
                                                + "-> standardKafkaProducer")
                .containsEntry("sets", List.of("splitFilter.splitCount", "schemaFilter.namespaceURI",
                        "xsltFilter.xslt", "standardKafkaProducer.kafkaConfig"));
        final PipelineDoc doc = pipelines.pipelineNamed("Acme-CEF");
        assertThat(doc.getParentPipeline()).isNull();
        assertThat(doc.getPipelineData().getAddedElements()).hasSize(6);
        assertThat(doc.getPipelineData().getAddedLinks()).hasSize(5);
        assertThat(PipelineDocs.addedProperties(doc)).containsExactly(
                new PipelineProperty("splitFilter", "splitCount", new PipelinePropertyValue(1)),
                new PipelineProperty("schemaFilter", "namespaceURI", new PipelinePropertyValue("kafka-records:1")),
                new PipelineProperty("xsltFilter", "xslt", new PipelinePropertyValue(new DocRef("XSLT", "cef",
                        "Acme-CEF"))),
                new PipelineProperty("standardKafkaProducer", "kafkaConfig", new PipelinePropertyValue(kafka)));
        assertThat(pipelines.world.documentAccess.path(doc.asDocRef())).endsWith("/" + BUILD + "/CEF");
    }

    @Test
    void aTemplateOfNoRoleSubfolderIsAChildAllTheSame() {
        // Seen in TestE2eCef: a CEF pipeline written by hand, writing lines of text (XMLParser, XSLTFilter,
        // TextWriter), used as the template the AGENTS doc named. Its stage gives no role subfolder, and
        // create_pipeline failed with a NullPointerException.
        pipelines.template(TEMPLATE, "CEF to file", PipelineLayers.layer(TEMPLATE).chain("Source", "Source",
                "xmlParser", "XMLParser", "xsltFilter", "XSLTFilter", "textWriter", "TextWriter", "streamAppender",
                "StreamAppender"));
        pipelines.xslt("cef", "Acme-CEF-Text", null);

        final ToolResult made = call("{\"build\": \"acme-v1\", \"name\": \"Acme-CEF-Text\", \"template_uuid\": \""
                                     + TEMPLATE + "\", \"set_properties\": [{\"element\": \"xsltFilter\", "
                                     + "\"name\": \"xslt\", \"doc_uuid\": \"cef\", \"doc_type\": \"XSLT\"}]}",
                BuildToolCalls.answering(Map.of()));

        assertThat(made.isError()).as(made.text()).isFalse();
        assertThat(pipelines.pipelineNamed("Acme-CEF-Text").getParentPipeline())
                .isEqualTo(new DocRef(PipelineDoc.TYPE, TEMPLATE, "CEF to file"));
    }

    @Test
    void theBuildIsTheSessionsWhenTheCallNamesNone() {
        final ToolResult refused = call("{\"name\": \"P\", \"template_uuid\": \"" + TEMPLATE + "\"}",
                BuildToolCalls.context());

        assertThat(refused.text()).startsWith("create_pipeline needs build: the build this work belongs to");
    }

    @Test
    void itConfirmsItselfAndNoParameterIsNamedAfterASchemaKeyword() {
        // VS Code read a create_pipeline parameter called `properties` as the JSON Schema keyword and refused every
        // call with "must have required property 'properties'", although the schema required only `name`.
        final Set<String> keywords = Set.of("properties", "patternProperties", "additionalProperties", "required",
                "items", "anyOf", "oneOf", "allOf", "not", "$ref", "$defs", "definitions");
        for (final ToolSchema.ObjectSchema parameters : List.of(tool.definition().parameters(),
                pipelines.copyTool().definition().parameters(), pipelines.updateTool().definition().parameters())) {
            assertThat(parameters.properties().keySet()).doesNotContainAnyElementsOf(keywords);
        }
        assertThat(tool.confirmsItself()).isTrue();
        assertThat(pipelines.copyTool().confirmsItself()).isTrue();
        assertThat(pipelines.updateTool().confirmsItself()).isFalse();
        assertThat(tool.definition().description()).startsWith("Onboarding step 7 of 18 (pipeline): ");
    }

    @Test
    void aVersionOfAPipelineWithReferenceDataAsksWhetherToKeepThem() {
        // Seen in testing: V1.3 of a Fortigate feed drafted from the sample lost V1.2's IP lookups, and nothing said
        // so.
        textTemplate();
        previousVersion(new DocRef(PipelineDoc.TYPE, TEMPLATE, "Event Data (Text)"));

        final ToolResult asked = call("{\"build\": \"acme-v1\", \"name\": \"FG-V1.3\", \"version_of\": "
                                      + "\"v12\"}", BuildToolCalls.context());
        final ToolResult stray = call("{\"build\": \"acme-v1\", \"name\": \"FG-V1.3\", \"template\": \""
                                      + TEMPLATE + "\", \"keep_references\": true}", BuildToolCalls.context());

        assertThat(asked.isError()).isTrue();
        assertThat(asked.text()).isEqualTo("'FG-V1.2' loads reference data for its lookups: ['GEO-IP via Reference "
                                           + "Loader on translationFilter']. Ask the user whether the new version "
                                           + "keeps them (its XSLT looks them up only if its mapping does), then "
                                           + "call again with keep_references=true or false.");
        assertThat(stray.text()).isEqualTo("keep_references is for a new version (version_of=): other reference "
                                           + "data go in references");
        assertThat(pipelines.world.created).isEmpty();
    }

    @Test
    void aVersionOfAPipelineOfNoTemplateIsACopy() {
        previousVersion(null);

        final ToolResult refused = call("{\"build\": \"acme-v1\", \"name\": \"FG-V1.3\", \"version_of\": "
                                        + "\"v12\", \"keep_references\": false}", BuildToolCalls.context());

        assertThat(refused.text()).isEqualTo("'FG-V1.2' inherits from no template, so a new version can't be its "
                                             + "template's child: copy_pipeline source_uuid='v12' copies it as it is "
                                             + "(with set_properties for the build's XSLT), or give template.");
    }

    @Test
    void aNextVersionIsAChildOfTheSameTemplateWithThePreviousConverterSettingsAndReferenceData() {
        textTemplate();
        previousVersion(new DocRef(PipelineDoc.TYPE, TEMPLATE, "Event Data (Text)"));
        pipelines.xslt("x13", "FG-Events-V1.3", Map.of());

        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of());
        final Map<String, Object> made = PipelineWorld.json(call("{\"build\": \"acme-v1\", \"name\": "
                                                                 + "\"FG-V1.3\", \"version_of\": \"v12\", "
                                                                 + "\"keep_references\": true}", user.context()));

        assertThat(user.forms()).singleElement().satisfies(form -> assertThat((Map<Object, Object>) form.get("details"))
                .containsEntry("new version of", "FG-V1.2")
                .containsEntry("set in FG-V1.2, not here", "element extraFilter (XSLTFilter) added")
                .containsEntry("reference data", "GEO-IP via Reference Loader on translationFilter"));
        assertThat(made).containsEntry("version_of", "FG-V1.2")
                .containsEntry("template", "Event Data (Text)")
                .containsEntry("set_in_FG-V1.2_not_here", List.of("element extraFilter (XSLTFilter) added"))
                .containsEntry("filled_from_build", List.of(
                        "dsParser.textConverter = FG-V1.2 (as FG-V1.2 has it)",
                        "translationFilter.xslt = FG-Events-V1.3 (the build's only XSLT)",
                        "streamAppender.streamType = Events-V2 (as FG-V1.2 has it)"))
                .containsEntry("reference_data", List.of("GEO-IP via Reference Loader"));
        final PipelineDoc doc = pipelines.pipelineNamed("FG-V1.3");
        assertThat(doc.getParentPipeline()).isEqualTo(new DocRef(PipelineDoc.TYPE, TEMPLATE, "Event Data (Text)"));
        assertThat(PipelineDocs.addedProperties(doc)).contains(
                new PipelineProperty("dsParser", "textConverter", new PipelinePropertyValue(new DocRef(
                        "TextConverter", "tc12", "FG-V1.2"))),
                new PipelineProperty("streamAppender", "streamType", new PipelinePropertyValue("Events-V2")));
        assertThat(doc.getPipelineData().getAddedPipelineReferences()).singleElement()
                .satisfies(reference -> assertThat(reference.getElement()).isEqualTo("translationFilter"));
        // Recorded as the next version, its XSLT of the previous XSLT, so promotion puts them beside them; the
        // previous version's converter runs where it is, in production.
        assertThat(pipelines.world.records().entry(BUILD, doc.getUuid())).containsEntry("version_of", "v12");
        assertThat(pipelines.world.records().entry(BUILD, "x13")).containsEntry("version_of", "x12");
        assertThat(pipelines.world.documentAccess.path(new DocRef("TextConverter", "tc12")))
                .contains("/Feeds/FG").doesNotContain(BUILD);
    }

    @Test
    void aNextVersionLeavesOutTheReferenceDataTheUserDrops() {
        textTemplate();
        previousVersion(new DocRef(PipelineDoc.TYPE, TEMPLATE, "Event Data (Text)"));
        pipelines.xslt("x13", "FG-Events-V1.3", Map.of());

        final Map<String, Object> made = PipelineWorld.json(call("{\"build\": \"acme-v1\", \"name\": "
                                                                 + "\"FG-V1.3\", \"version_of\": \"v12\", "
                                                                 + "\"keep_references\": false}",
                BuildToolCalls.answering(Map.of())));

        assertThat(made).doesNotContainKey("reference_data").containsEntry("version_of", "FG-V1.2");
        assertThat(pipelines.pipelineNamed("FG-V1.3").getPipelineData().getAddedPipelineReferences()).isEmpty();
    }

    @Test
    void aNextVersionRenamesTheBuildsXsltNamedForThePreviousVersion() {
        // Seen in chat 192: the Messaging group's XSLT was saved under its promoted V1.0 pipeline's name,
        // 'Azure-Audit-V1.0-EVENTS Messaging V1.0', production's XSLT's too; create_pipeline version_of= made
        // 'Messaging V1.1', and promotion filed an XSLT named V1.0 in the V1.1 folder beside production's.
        textTemplate();
        final String folder = pipelines.world.folder("System/Feeds/Azure").uuid;
        pipelines.world.add("TextConverter", "Azure-Audit splitter", folder, "tc10");
        pipelines.world.add("XSLT", "Azure-Audit-V1.0-EVENTS Messaging V1.0", folder, "x10");
        pipelines.world.add(PipelineDoc.TYPE, "Azure-Audit-V1.0-EVENTS Messaging V1.0", folder, "p10");
        pipelines.world.docs.put("p10", PipelineDoc.builder().uuid("p10").name("Azure-Audit-V1.0-EVENTS Messaging "
                                                                               + "V1.0").version("v0")
                .parentPipeline(new DocRef(PipelineDoc.TYPE, TEMPLATE, "Event Data (Text)"))
                .pipelineData(new PipelineDataBuilder(PipelineLayers.layer("p10")
                        .property("dsParser", "textConverter", new DocRef("TextConverter", "tc10",
                                "Azure-Audit splitter"))
                        .property("translationFilter", "xslt", new DocRef("XSLT", "x10",
                                "Azure-Audit-V1.0-EVENTS Messaging V1.0"))
                        .data()).build())
                .build());
        pipelines.xslt("x11", "Azure-Audit-V1.0-EVENTS Messaging V1.0", Map.of());

        final Map<String, Object> made = PipelineWorld.json(call("{\"build\": \"acme-v1\", \"name\": "
                                                                 + "\"Azure-Audit-V1.0-EVENTS Messaging V1.1\", "
                                                                 + "\"version_of\": \"p10\"}",
                BuildToolCalls.answering(Map.of())));

        assertThat(made).containsEntry("version_of", "Azure-Audit-V1.0-EVENTS Messaging V1.0");
        // The build's XSLT takes the new version's name; the feed's own V1.0 is the feed's, left as it is.
        assertThat(pipelines.world.documentAccess.findDocRef("x11")).map(DocRef::getName)
                .contains("Azure-Audit-V1.0-EVENTS Messaging V1.1");
        assertThat(made.get("renamed")).asString().contains("Azure-Audit-V1.0-EVENTS Messaging V1.1");
        // Production's is left as it is.
        assertThat(pipelines.world.documentAccess.findDocRef("x10")).map(DocRef::getName)
                .contains("Azure-Audit-V1.0-EVENTS Messaging V1.0");
    }

    // FG-V1.2 in production, a child of the template given (or of none): its own converter, XSLT and stream type,
    // reference data for its lookups, and an element of its own.
    private void previousVersion(final DocRef template) {
        final String folder = pipelines.world.folder("System/Feeds/FG").uuid;
        pipelines.world.add("TextConverter", "FG-V1.2", folder, "tc12");
        pipelines.world.add("XSLT", "FG-Events-V1.2", folder, "x12");
        pipelines.world.add("Feed", "GEO-IP", folder, "geo");
        pipelines.world.add(PipelineDoc.TYPE, "FG-V1.2", folder, "v12");
        final PipelineLayers layer = PipelineLayers.layer("v12")
                .element("extraFilter", "XSLTFilter")
                .property("dsParser", "textConverter", new DocRef("TextConverter", "tc12", "FG-V1.2"))
                .property("translationFilter", "xslt", new DocRef("XSLT", "x12", "FG-Events-V1.2"))
                .property("streamAppender", "streamType", "Events-V2");
        final PipelineDoc doc = PipelineDoc.builder().uuid("v12").name("FG-V1.2").version("v0")
                .parentPipeline(template)
                .pipelineData(new PipelineDataBuilder(layer.data())
                        .addPipelineReference(new PipelineReference("translationFilter", "pipelineReference",
                                new DocRef(PipelineDoc.TYPE, PipelineWorld.LOADER, "Reference Loader"),
                                new DocRef("Feed", "geo", "GEO-IP"), "Reference"))
                        .build())
                .build();
        pipelines.world.docs.put("v12", doc);
    }

    @Test
    void theSchemaFilterIsGivenTheSchemaGroupOfTheEventLoggingDocumentTheUserChose() {
        // Event-logging held in two documents of different content: only a schema group makes Stroom's schema
        // filter take the one the user chose.
        textTemplate();
        pipelines.textConverter("tc", "Acme-Splitter");
        pipelines.xslt("x1", "Acme-Events", Map.of());
        Mockito.when(pipelines.eventVersions.schemaGroupFor(Mockito.any(), Mockito.eq(BUILD)))
                .thenReturn(Optional.of("ACME"));
        final String arguments = "{\"build\": \"acme-v1\", \"name\": \"Acme-V1-Events\", \"template\": "
                                 + "\"Event Data (Text)\"}";

        final Map<String, Object> made = PipelineWorld.json(call(arguments,
                BuildToolCalls.user(Map.of()).context()));

        assertThat((List<?>) made.get("filled_from_build")).anySatisfy(filled -> assertThat(filled).asString()
                .startsWith("schemaFilter.schemaGroup = ACME"));
        assertThat(PipelineDocs.addedProperties(pipelines.pipelineNamed("Acme-V1-Events")))
                .contains(new PipelineProperty("schemaFilter", "schemaGroup", new PipelinePropertyValue("ACME")));
    }

    @Test
    void aChosenDocumentStroomCantTellApartIsRefusedBeforeThePipelineIsMade() {
        textTemplate();
        pipelines.textConverter("tc", "Acme-Splitter");
        pipelines.xslt("x1", "Acme-Events", Map.of());
        Mockito.when(pipelines.eventVersions.schemaGroupFor(Mockito.any(), Mockito.eq(BUILD)))
                .thenThrow(new ToolRefusal("shares its schema group"));
        final String arguments = "{\"build\": \"acme-v1\", \"name\": \"Acme-V1-Events\", \"template\": "
                                 + "\"Event Data (Text)\"}";

        assertThat(call(arguments, BuildToolCalls.user(Map.of()).context()).text())
                .contains("shares its schema group");
        assertThat(pipelines.pipelineNamed("Acme-V1-Events")).isNull();
    }

    @Test
    void aReaderChainBeforeTheParserIsConfirmedAndWrittenInTheChildOnly() {
        // The external bug report (2026-12-02): an ERP feed's NUL-delimited fields, fused by Stroom's parser; the
        // only fix, a FindReplaceFilter before the parser, was one no tool could make.
        sourcedTextTemplate();
        nulSeparatedSample();
        pipelines.textConverter("tc", "ERP-Splitter");
        pipelines.xslt("x1", "ERP-Events", Map.of());
        final String arguments = "{\"build\": \"acme-v1\", \"name\": \"ERP-V1-Events\", \"template_uuid\": \""
                                 + TEMPLATE + "\", \"readers\": [{\"type\": \"FindReplaceFilter\", \"find\": "
                                 + "\"\\\\u0000\", \"replacement\": \"\\u2400\", \"why\": \"NUL separates the "
                                 + "fields\"}]}";

        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of());
        final Map<String, Object> made = PipelineWorld.json(call(arguments, user.context()));

        assertThat(user.forms()).singleElement().satisfies(form -> assertThat(
                (Map<Object, Object>) form.get("details")).containsEntry("readers before the parser",
                "findReplaceFilter (FindReplaceFilter) \\u0000 -> \\u2400 (\u2400): NUL separates the fields"));
        final PipelineDoc doc = pipelines.pipelineNamed("ERP-V1-Events");
        assertThat(doc.getParentPipeline().getUuid()).isEqualTo(TEMPLATE);
        assertThat(doc.getPipelineData().getAddedElements()).containsExactly(
                new PipelineElement("findReplaceFilter", "FindReplaceFilter"));
        assertThat(doc.getPipelineData().getRemovedLinks()).containsExactly(new PipelineLink("Source", "dsParser"));
        assertThat(doc.getPipelineData().getAddedLinks()).containsExactly(
                new PipelineLink("Source", "findReplaceFilter"), new PipelineLink("findReplaceFilter", "dsParser"));
        assertThat(PipelineDocs.addedProperties(doc)).contains(
                new PipelineProperty("findReplaceFilter", "find", new PipelinePropertyValue("\\u0000")),
                new PipelineProperty("findReplaceFilter", "replacement", new PipelinePropertyValue("\\u2400")));
        // The template is untouched.
        assertThat(pipelines.pipelineDoc(TEMPLATE).getPipelineData().getAddedElements())
                .extracting(PipelineElement::getId).doesNotContain("findReplaceFilter");
        assertThat(made).containsKey("readers");
    }

    @Test
    void aSampleWhoseFieldsAControlCharacterSeparatesNeedsItsReader() {
        textTemplate();
        nulSeparatedSample();
        pipelines.textConverter("tc", "ERP-Splitter");

        final ToolResult refused = call("{\"build\": \"acme-v1\", \"name\": \"P\", \"template_uuid\": \""
                                        + TEMPLATE + "\"}", BuildToolCalls.context());

        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).startsWith("The build's sample separates its fields with a control character")
                .contains("readers=[{\"type\": \"FindReplaceFilter\"");
        assertThat(pipelines.world.created).isEmpty();
    }

    @Test
    void aBuildWithNoSampleReadersOfItsOwnNeedsThoseOfTheSentinelsItRecorded() {
        // Seen in a SAP onboarding test (2026-12-11): a build on an existing feed has no sample stream of its own,
        // its format the survey's, which gives no readers, and the pipeline was made without them.
        textTemplate();
        pipelines.feeds.facts.separatorSentinelsByFeed = Map.of("ERP", Map.of(0x00, 0x2400));
        pipelines.textConverter("tc", "ERP-Splitter");

        final ToolResult refused = call("{\"build\": \"acme-v1\", \"name\": \"P\", \"template_uuid\": \""
                                        + TEMPLATE + "\"}", BuildToolCalls.context());

        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).startsWith("The build's sample separates its fields with a control character")
                .contains("(␀ (U+2400))", "readers=[{\"type\": \"FindReplaceFilter\"");
        assertThat(pipelines.world.created).isEmpty();
    }

    @Test
    void inABuildOfSeveralFeedsOnlyAPipelineWhoseSplitterReadsTheSentinelNeedsItsReader() {
        // The lead's review (2026-12-11): the sentinels are recorded by feed, so a plain CSV feed's pipeline in a
        // build with a NUL-separated feed is never held to the other feed's reader.
        textTemplate();
        pipelines.feeds.facts.sources = List.of("ERP", "CSV");
        pipelines.feeds.facts.separatorSentinelsByFeed = Map.of("ERP", Map.of(0x00, 0x2400));
        converter(NUL_CONVERTER, "ERP-Splitter", "<dataSplitter><split delimiter=\"␀\"/></dataSplitter>");
        converter(CSV_CONVERTER, "CSV-Splitter", "<dataSplitter><split delimiter=\",\"/></dataSplitter>");

        final ToolResult nul = call("{\"build\": \"acme-v1\", \"name\": \"ERP-Events\", \"template_uuid\": \""
                                    + TEMPLATE + "\", \"set_properties\": \"dsParser.textConverter="
                                    + NUL_CONVERTER + "\"}", BuildToolCalls.answering(Map.of()));
        final ToolResult csv = call("{\"build\": \"acme-v1\", \"name\": \"CSV-Events\", \"template_uuid\": \""
                                    + TEMPLATE + "\", \"set_properties\": \"dsParser.textConverter="
                                    + CSV_CONVERTER + "\"}", BuildToolCalls.answering(Map.of()));

        assertThat(nul.isError()).isTrue();
        assertThat(nul.text()).startsWith("The build's sample separates its fields with a control character");
        assertThat(csv.isError()).as(csv.text()).isFalse();
    }

    private void converter(final String uuid, final String name, final String data) {
        pipelines.textConverter(uuid, name);
        pipelines.world.docs.put(uuid, TextConverterDoc.builder().uuid(uuid).name(name).version("v0").data(data)
                .build());
    }

    @Test
    void aReaderWritingAnotherReplacementIsNotTheSamplesReader() {
        // Seen in a SAP onboarding test (2026-12-11): a FindReplaceFilter making noise a space passed as the reader.
        textTemplate();
        nulSeparatedSample();
        pipelines.textConverter("tc", "ERP-Splitter");

        final ToolResult refused = call("{\"build\": \"acme-v1\", \"name\": \"P\", \"template_uuid\": \""
                                        + TEMPLATE + "\", \"readers\": [{\"type\": \"FindReplaceFilter\", \"find\": "
                                        + "\"\\\\u0000\", \"replacement\": \"#\", \"why\": \"noise\"}]}",
                BuildToolCalls.answering(Map.of()));

        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).startsWith("The build's sample separates its fields with a control character")
                .contains("which findReplaceFilter doesn't write");
        assertThat(pipelines.world.created).isEmpty();
    }

    @Test
    void fixInvalidCharsOnASeparatedSampleIsWarnedOf() {
        // The bug report's sibling pipeline set the CombinedParser's fixInvalidChars: it takes the NULs out too.
        pipelines.template(TEMPLATE, "Event Data (Combined)", PipelineLayers.layer(TEMPLATE).chain("Source",
                        "Source", "combinedParser", "CombinedParser", "translationFilter", "XSLTFilter",
                        "streamAppender", "StreamAppender")
                .property("combinedParser", "fixInvalidChars", "true")
                .property("streamAppender", "streamType", "Events"));
        nulSeparatedSample();
        pipelines.textConverter("tc", "ERP-Splitter");

        final String readers = ToolJson.dumps(StroomInput.readers(List.of(NUL_FIELDS)));
        final Map<String, Object> made = PipelineWorld.json(call("{\"build\": \"acme-v1\", \"name\": \"P\", "
                                                                 + "\"template_uuid\": \"" + TEMPLATE + "\", "
                                                                 + "\"accept_parser_mismatch\": true, "
                                                                 + "\"readers\": " + readers + "}",
                BuildToolCalls.answering(Map.of())));

        assertThat(String.valueOf(made.get("warnings"))).contains("combinedParser.fixInvalidChars is true");
    }

    @Test
    void acceptingAParserMismatchStillNeedsTheSamplesReader() {
        // Decided by the user 2026-12-12: accept_parser_mismatch overrides only the parser's fit; without the reader
        // a NUL-separated sample's text all lands in its first column.
        pipelines.template(TEMPLATE, "Event Data (Combined)", PipelineLayers.layer(TEMPLATE).chain("Source",
                        "Source", "combinedParser", "CombinedParser", "translationFilter", "XSLTFilter",
                        "streamAppender", "StreamAppender")
                .property("streamAppender", "streamType", "Events"));
        nulSeparatedSample();
        pipelines.textConverter("tc", "ERP-Splitter");

        final ToolResult refused = call("{\"build\": \"acme-v1\", \"name\": \"P\", \"template_uuid\": \""
                                        + TEMPLATE + "\", \"accept_parser_mismatch\": true}",
                BuildToolCalls.answering(Map.of()));

        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).startsWith("The build's sample separates its fields with a control character")
                .contains("readers=[{\"type\": \"FindReplaceFilter\"");
        assertThat(pipelines.world.created).isEmpty();
    }

    @Test
    void aSplitFilterIsAddedWhereTheTemplateHasNoneAndAnUnknownElementSaysHow() {
        pipelines.template(TEMPLATE, "Event Data (JSON)", PipelineLayers.layer(TEMPLATE).chain("Source", "Source",
                        "jsonParser", "JSONParser", "translationFilter", "XSLTFilter", "streamAppender",
                        "StreamAppender")
                .property("streamAppender", "streamType", "Events"));
        pipelines.xslt("x1", "Acme-Events", null);

        final ToolResult unknown = call("{\"build\": \"acme-v1\", \"name\": \"P\", \"template_uuid\": \""
                                        + TEMPLATE + "\", \"set_properties\": \"splitFilter.splitDepth=4\"}",
                BuildToolCalls.context());
        PipelineWorld.json(call("{\"build\": \"acme-v1\", \"name\": \"P\", \"template_uuid\": \"" + TEMPLATE
                                + "\", \"split\": {\"depth\": 4, \"count\": 100}}",
                BuildToolCalls.answering(Map.of())));

        assertThat(unknown.text()).contains("split={depth:");
        final PipelineDoc doc = pipelines.pipelineNamed("P");
        assertThat(doc.getPipelineData().getAddedLinks()).containsExactly(new PipelineLink("jsonParser",
                "splitFilter"), new PipelineLink("splitFilter", "translationFilter"));
        assertThat(PipelineDocs.addedProperties(doc)).contains(
                new PipelineProperty("splitFilter", "splitDepth", new PipelinePropertyValue(4)),
                new PipelineProperty("splitFilter", "splitCount", new PipelinePropertyValue(100)));
    }

    @Test
    void aNextVersionCarriesTheReadersThePreviousVersionAdded() {
        sourcedTextTemplate();
        previousVersion(new DocRef(PipelineDoc.TYPE, TEMPLATE, "Event Data (Text)"));
        final PipelineDoc v12 = pipelines.pipelineDoc("v12");
        final PipelineDataBuilder data = new PipelineDataBuilder(v12.getPipelineData());
        data.addElement(new PipelineElement("findReplaceFilter", "FindReplaceFilter"));
        data.removeLink(new PipelineLink("Source", "dsParser"));
        data.addLink(new PipelineLink("Source", "findReplaceFilter"));
        data.addLink(new PipelineLink("findReplaceFilter", "dsParser"));
        PipelineDoc withReader = v12.copy().pipelineData(data.build()).build();
        withReader = PipelineDocs.withProperty(withReader, "findReplaceFilter", "find",
                new PipelinePropertyValue("\\u0000"));
        withReader = PipelineDocs.withProperty(withReader, "findReplaceFilter", "replacement",
                new PipelinePropertyValue("\\u2400"));
        pipelines.world.docs.put("v12", withReader);
        pipelines.xslt("x13", "FG-Events-V1.3", Map.of());

        final Map<String, Object> made = PipelineWorld.json(call("{\"build\": \"acme-v1\", \"name\": "
                                                                 + "\"FG-V1.3\", \"version_of\": \"v12\", "
                                                                 + "\"keep_references\": false}",
                BuildToolCalls.answering(Map.of())));

        final PipelineDoc doc = pipelines.pipelineNamed("FG-V1.3");
        assertThat(doc.getPipelineData().getAddedElements()).contains(
                new PipelineElement("findReplaceFilter", "FindReplaceFilter"));
        assertThat(PipelineDocs.addedProperties(doc)).contains(
                new PipelineProperty("findReplaceFilter", "find", new PipelinePropertyValue("\\u0000")));
        assertThat(String.valueOf(made.get("readers"))).contains("as FG-V1.2 has it");
        assertThat(String.valueOf(made.get("set_in_FG-V1.2_not_here"))).doesNotContain("findReplaceFilter");
    }

    // The build's sample: NUL-separated fields, as profile_sample reads them, with the readers it gives.
    private void nulSeparatedSample() {
        pipelines.feeds.facts.ownRaw = List.of(7L);
        pipelines.feeds.facts.profiler = text -> {
            final Map<String, Object> profile = new java.util.LinkedHashMap<>(FakeBuildFacts.profileOf("delimited"));
            profile.put("readers", StroomInput.readers(List.of(NUL_FIELDS)));
            return profile;
        };
    }

    private void sourcedTextTemplate() {
        pipelines.template(TEMPLATE, "Event Data (Text)", PipelineLayers.layer(TEMPLATE).chain("Source", "Source",
                        "dsParser", "DSParser", "translationFilter", "XSLTFilter", "schemaFilter", "SchemaFilter",
                        "streamAppender", "StreamAppender")
                .property("schemaFilter", "schemaGroup", "EVENTS")
                .property("streamAppender", "streamType", "Events"));
    }

    private void textTemplate() {
        pipelines.template(TEMPLATE, "Event Data (Text)", PipelineLayers.layer(TEMPLATE).chain("dsParser",
                        "DSParser", "translationFilter", "XSLTFilter", "schemaFilter", "SchemaFilter", "streamAppender",
                        "StreamAppender")
                .property("schemaFilter", "schemaGroup", "EVENTS")
                .property("streamAppender", "streamType", "Events"));
    }

    private ToolResult call(final String arguments, final ToolCallContext context) {
        return ShownFirst.execute(tool, BuildToolCalls.call(CreatePipelineTool.NAME, arguments), context);
    }

    @Test
    void anEventsPipelineOfItsOwnIsALastResortWithNoTranslationTemplate() {
        // Asked in testing: what if this Stroom has no template at all?
        pipelines.feeds.facts.ownRaw = List.of(7L);
        pipelines.feeds.facts.profiler = text -> FakeBuildFacts.profileOf("delimited");
        pipelines.textConverter("tc", "Acme-Splitter");
        pipelines.xslt("x1", "Acme-Events", Map.of());
        final String arguments = "{\"build\": \"acme-v1\", \"name\": \"Acme-V1-Events\", \"standalone\": "
                                 + "\"events\", \"set_properties\": [{\"element\": \"translationFilter\", "
                                 + "\"name\": \"xslt\", \"doc_uuid\": \"x1\", \"doc_type\": \"XSLT\"}, "
                                 + "{\"element\": \"dsParser\", \"name\": \"textConverter\", \"doc_uuid\": "
                                 + "\"tc\", \"doc_type\": \"TextConverter\"}]}";

        final Map<String, Object> made = PipelineWorld.json(call(arguments, BuildToolCalls.answering(Map.of())));

        assertThat(made).containsEntry("chain", "Source -> dsParser -> readRecordCountFilter -> splitFilter -> "
                                                + "translationFilter -> schemaFilter -> recordOutputFilter -> "
                                                + "writeRecordCountFilter -> streamAppender");
        assertThat((String) made.get("note")).contains("inherits nothing");
        final PipelineDoc doc = pipelines.pipelineNamed("Acme-V1-Events");
        assertThat(doc.getParentPipeline()).isNull();
        assertThat(doc.getPipelineData().getAddedElements()).hasSize(9);
        assertThat(doc.getPipelineData().getAddedLinks()).hasSize(8);
        // Validation kept, Events written.
        assertThat(PipelineDocs.addedProperties(doc)).contains(
                new PipelineProperty("schemaFilter", "schemaGroup", new PipelinePropertyValue("EVENTS")),
                new PipelineProperty("streamAppender", "streamType", new PipelinePropertyValue("Events")),
                new PipelineProperty("translationFilter", "xslt", new PipelinePropertyValue(new DocRef("XSLT",
                        "x1", "Acme-Events"))),
                new PipelineProperty("dsParser", "textConverter", new PipelinePropertyValue(new DocRef(
                        "TextConverter", "tc", "Acme-Splitter"))));
        // Read as an events pipeline, as one from a template is.
        assertThat(pipelines.world.pipelineShapes.shape(doc.getUuid()).stage()).isEqualTo("translation");
    }

    @Test
    void anEventsPipelineOfItsOwnTakesTheParserTheSampleNeeds() {
        pipelines.feeds.facts.ownRaw = List.of(7L);
        pipelines.feeds.facts.profiler = text -> FakeBuildFacts.profileOf("json lines");
        pipelines.xslt("x1", "Acme-Events", Map.of());

        final Map<String, Object> made = PipelineWorld.json(call("{\"build\": \"acme-v1\", \"name\": "
                                                                 + "\"Acme-V1-Events\", \"standalone\": \"events\", "
                                                                 + "\"set_properties\": \"translationFilter.xslt=x1\"}",
                BuildToolCalls.answering(Map.of())));

        assertThat((String) made.get("chain")).startsWith("Source -> jsonParser -> ");
    }

    @Test
    void anEventsPipelineOfItsOwnKeepsLongValuesWholeWhereTheUserChoseThat() {
        // The user chose to keep long values whole (draft_translation_mapping long_values=whole): the last-resort
        // pipeline's JSON parser takes the build's limit too, as one from a template does.
        pipelines.feeds.facts.ownRaw = List.of(7L);
        pipelines.feeds.facts.profiler = text -> FakeBuildFacts.profileOf("json lines");
        pipelines.xslt("x1", "Acme-Events", Map.of());
        pipelines.world.records().rememberLongValues(PipelineWorld.BUILD, Map.of("choice", "whole", "limit", 60_000,
                "longest", 25_486, "fields", List.of("body"), "recorded", "2026-11-22"));

        final Map<String, Object> made = PipelineWorld.json(call("{\"build\": \"acme-v1\", \"name\": "
                                                                 + "\"Acme-V1-Events\", \"standalone\": \"events\", "
                                                                 + "\"set_properties\": \"translationFilter.xslt=x1\"}",
                BuildToolCalls.answering(Map.of())));

        assertThat(String.valueOf(made.get("sets"))).contains("jsonParser.stringTruncateLength");
        assertThat(PipelineDocs.addedProperties(pipelines.pipelineNamed("Acme-V1-Events"))).contains(
                new PipelineProperty("jsonParser", "stringTruncateLength", new PipelinePropertyValue(60_000)));

        // Set by the agent, it is the agent's.
        PipelineWorld.json(call("{\"build\": \"acme-v1\", \"name\": \"Acme-V2-Events\", \"standalone\": "
                                + "\"events\", \"set_properties\": [\"translationFilter.xslt=x1\", "
                                + "\"jsonParser.stringTruncateLength=90000\"]}",
                BuildToolCalls.answering(Map.of())));
        assertThat(PipelineDocs.addedProperties(pipelines.pipelineNamed("Acme-V2-Events")))
                .contains(new PipelineProperty("jsonParser", "stringTruncateLength",
                        new PipelinePropertyValue(90_000)))
                .doesNotContain(new PipelineProperty("jsonParser", "stringTruncateLength",
                        new PipelinePropertyValue(60_000)));
    }

    @Test
    void anEventsPipelineOfItsOwnIsRefusedWhileATemplateCanBeInherited() {
        pipelines.feeds.facts.ownRaw = List.of(7L);
        pipelines.feeds.facts.profiler = text -> FakeBuildFacts.profileOf("delimited");
        final String arguments = "{\"build\": \"acme-v1\", \"name\": \"Acme-V1-Events\", \"standalone\": "
                                 + "\"events\", \"set_properties\": \"translationFilter.xslt=x1\"}";
        Mockito.when(pipelines.templates.find("translation")).thenReturn(Map.of("candidates", List.of(
                Map.of("name", "json-in v3", "parser", "JSONParser"))));

        assertThat(call(arguments, BuildToolCalls.answering(Map.of())).text())
                .contains("only for a Stroom with no translation template, and this one has ['json-in v3']")
                .contains("replace_parser=");

        Mockito.when(pipelines.templates.find("translation")).thenReturn(Map.of("candidates", List.of()));
        // The converter the Data Splitter needs is given too.
        assertThat(call(arguments, BuildToolCalls.answering(Map.of())).text())
                .startsWith("set_properties needs ['dsParser.textConverter']");
        // No sample: no parser to choose.
        pipelines.feeds.facts.ownRaw = List.of();
        assertThat(call(arguments, BuildToolCalls.answering(Map.of())).text())
                .contains("reads its parser from the build's sample");
        assertThat(pipelines.pipelineNamed("Acme-V1-Events")).isNull();
    }
}
