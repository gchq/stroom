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
import stroom.ai.impl.tools.ToolResult;
import stroom.docref.DocRef;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.data.PipelineData;
import stroom.pipeline.shared.data.PipelineLink;
import stroom.pipeline.shared.data.PipelineProperty;
import stroom.pipeline.shared.data.PipelinePropertyValue;
import stroom.util.shared.NullSafe;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// update_pipeline, the tool.
class TestUpdatePipelineTool {

    private static final String XSLT_UUID = "5f0a2c1e-3b4d-4e6f-8a9b-0c1d2e3f4a5b";

    private final PipelineWorld pipelines = new PipelineWorld();
    private final UpdatePipelineTool tool = pipelines.updateTool();

    @Test
    void somethingToChangeMustBeGiven() {
        final ToolResult refused = call("{\"pipeline_uuid\": \"p\"}");

        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).isEqualTo("Give set_properties, references, or both (or readers, remove_readers, "
                                             + "split)");
    }

    @Test
    void propertiesAreSetAndReferenceDataAttached() {
        pipelines.buildPipeline("p", "Acme-Events", null, PipelineLayers.layer("p").chain("dsParser", "DSParser",
                "translationFilter", "XSLTFilter"));
        pipelines.xslt(XSLT_UUID, "Acme-Events", null);
        pipelines.productionPipeline(PipelineWorld.LOADER, "Reference Loader", null,
                PipelineLayers.layer(PipelineWorld.LOADER));
        pipelines.feeds.feedAt("System/Feeds", "F", "f");
        Mockito.when(pipelines.referenceData.resolveLoader("F")).thenReturn(PipelineWorld.LOADER);

        final Map<String, Object> result = PipelineWorld.json(call("{\"pipeline_uuid\": \"p\", \"set_properties\": "
                                                                   + "\"translationFilter.xslt=" + XSLT_UUID
                                                                   + "\", \"references\": "
                                                                   + "[{\"feed\": \"F\"}]}"));

        assertThat(result).containsEntry("uuid", "p").containsEntry("name", "Acme-Events")
                .containsEntry("type", "Pipeline")
                .containsEntry("set", List.of("translationFilter.xslt"))
                .containsEntry("reference_data", List.of("F via Reference Loader on translationFilter"))
                .doesNotContainKey("note");
        assertThat(PipelineDocs.addedProperties(pipelines.pipelineDoc("p"))).containsExactly(new PipelineProperty(
                "translationFilter", "xslt", new PipelinePropertyValue(new DocRef("XSLT", XSLT_UUID, "Acme-Events"))));
    }

    @Test
    void theResultSaysThePlansNextStep() {
        // Seen in testing: a chat stopped after update_pipeline set the JSON parser's stringTruncateLength, its
        // result giving no cue to carry on with the build.
        pipelines.buildPipeline("p", "Acme-Events", null, PipelineLayers.layer("p").chain("jsonParser",
                "JSONParser", "translationFilter", "XSLTFilter"));
        pipelines.xslt("x1", "Acme-Events", Map.of("input", "json"));

        final Map<String, Object> result = PipelineWorld.json(call("{\"pipeline_uuid\": \"p\", \"set_properties\": "
                                                                   + "[{\"element\": \"jsonParser\", \"name\": "
                                                                   + "\"stringTruncateLength\", \"value\": "
                                                                   + "60000}]}"));

        assertThat(result).containsKey("next").containsEntry("done", false);
    }

    @Test
    void aJsonParserNeverSetForTheArraySampleIsSetToo() {
        // A pipeline made before its XSLT (or with one written by hand) never had the JSON parser set for an array.
        pipelines.buildPipeline("p", "Acme-Events", null, PipelineLayers.layer("p").chain("jsonParser",
                "JSONParser", "translationFilter", "XSLTFilter"));
        pipelines.xslt("x1", "Acme-Events", Map.of("input", "json"));

        final Map<String, Object> result = PipelineWorld.json(call("{\"pipeline_uuid\": \"p\", \"set_properties\": "
                                                                   + "[{\"element\": \"translationFilter\", \"name\": "
                                                                   + "\"xslt\", \"doc_uuid\": \"x1\", \"doc_type\": "
                                                                   + "\"XSLT\"}]}"));

        assertThat(result).containsEntry("set", List.of("translationFilter.xslt", "jsonParser.addRootObject"));
        assertThat(String.valueOf(result.get("note"))).startsWith("Also set jsonParser.addRootObject false: the "
                                                                  + "build's sample is a JSON array");
        assertThat(PipelineDocs.addedProperties(pipelines.pipelineDoc("p"))).contains(new PipelineProperty(
                "jsonParser", "addRootObject", new PipelinePropertyValue(false)));
    }

    @Test
    void aPipelineMadeBeforeTheUserChoseToKeepLongValuesWholeIsRaisedToKeepThem() {
        pipelines.buildPipeline("p", "Acme-Events", null, PipelineLayers.layer("p").chain("jsonParser",
                "JSONParser", "translationFilter", "XSLTFilter"));
        pipelines.xslt("x1", "Acme-Events", Map.of("input", "json", "json_layout", "lines"));
        pipelines.world.records().rememberLongValues(PipelineWorld.BUILD, Map.of("choice", "whole", "limit", 60_000,
                "recorded", "2026-11-22"));

        final Map<String, Object> result = PipelineWorld.json(call("{\"pipeline_uuid\": \"p\", \"set_properties\": "
                                                                   + "[{\"element\": \"translationFilter\", \"name\": "
                                                                   + "\"xslt\", \"doc_uuid\": \"x1\", \"doc_type\": "
                                                                   + "\"XSLT\"}]}"));

        assertThat(result).containsEntry("set", List.of("translationFilter.xslt", "jsonParser.stringTruncateLength"));
        assertThat(String.valueOf(result.get("long_values"))).startsWith("Also set jsonParser.stringTruncateLength "
                                                                         + "60000");
        assertThat(PipelineDocs.addedProperties(pipelines.pipelineDoc("p"))).contains(new PipelineProperty(
                "jsonParser", "stringTruncateLength", new PipelinePropertyValue(60_000)));

        // Raised already: left as it is.
        final Map<String, Object> again = PipelineWorld.json(call("{\"pipeline_uuid\": \"p\", \"set_properties\": "
                                                                  + "[{\"element\": \"translationFilter\", \"name\": "
                                                                  + "\"xslt\", \"doc_uuid\": \"x1\", \"doc_type\": "
                                                                  + "\"XSLT\"}]}"));
        assertThat(again).containsEntry("set", List.of("translationFilter.xslt")).doesNotContainKey("long_values");
    }

    @Test
    void aPipelineOutsideTheBuildIsNotChanged() {
        pipelines.productionPipeline("prod", "Acme-Prod", null, PipelineLayers.layer("prod").chain("jsonParser",
                "JSONParser"));

        final ToolResult refused = call("{\"pipeline_uuid\": \"prod\", \"set_properties\": "
                                        + "\"jsonParser.addRootObject=false\"}");

        assertThat(refused.isError()).isTrue();
        assertThat(PipelineDocs.addedProperties(pipelines.pipelineDoc("prod"))).isEmpty();
    }

    @Test
    void readersAreAddedOnceTheUserConfirmsAndRemovedAgain() {
        pipelines.template(PipelineWorld.TEMPLATE_UUID, "Event Data (Text)", PipelineLayers.layer(
                PipelineWorld.TEMPLATE_UUID).chain("Source", "Source", "dsParser", "DSParser", "translationFilter",
                "XSLTFilter"));
        pipelines.buildPipeline("p", "ERP-Events", new DocRef(PipelineDoc.TYPE, PipelineWorld.TEMPLATE_UUID,
                "Event Data (Text)"), PipelineLayers.layer("p"));
        final String add = "{\"pipeline_uuid\": \"p\", \"readers\": [{\"type\": \"FindReplaceFilter\", "
                           + "\"find\": \"\\\\u0000\", \"replacement\": \"\\\\u241f\", \"why\": \"NUL "
                           + "separates the fields\"}]}";

        // Nothing changed until the user confirms.
        assertThat(call(add).text()).startsWith("Not done: Change the structure of pipeline 'ERP-Events'");
        assertThat(pipelines.pipelineDoc("p").getPipelineData().getAddedElements()).isEmpty();

        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        final Map<String, Object> added = PipelineWorld.json(call(add, user.context()));

        assertThat(user.forms()).singleElement().satisfies(form -> assertThat(String.valueOf(form.get("details")))
                .contains("findReplaceFilter (FindReplaceFilter) \\u0000 -> \\u241f (\u241f): NUL separates"));
        assertThat(added).containsKey("readers");
        final PipelineData data = pipelines.pipelineDoc("p").getPipelineData();
        assertThat(data.getAddedLinks()).containsExactly(new PipelineLink("Source", "findReplaceFilter"),
                new PipelineLink("findReplaceFilter", "dsParser"));
        assertThat(PipelineDocs.addedProperties(pipelines.pipelineDoc("p"))).contains(new PipelineProperty(
                "findReplaceFilter", "replacement", new PipelinePropertyValue("\\u241f")));

        PipelineWorld.json(call("{\"pipeline_uuid\": \"p\", \"remove_readers\": [\"findReplaceFilter\"]}",
                BuildToolCalls.answering(Map.of("value", true))));

        final PipelineData removed = pipelines.pipelineDoc("p").getPipelineData();
        assertThat(NullSafe.list(NullSafe.get(removed, PipelineData::getAddedElements))).isEmpty();
        assertThat(NullSafe.list(NullSafe.get(removed, PipelineData::getRemovedLinks))).isEmpty();
        assertThat(PipelineDocs.addedProperties(pipelines.pipelineDoc("p"))).isEmpty();
    }

    @Test
    void anUpdateOfAPipelineLackingItsSamplesReadersIsRefused() {
        // Seen in a SAP onboarding test (2026-12-11): update_pipeline checked the readers only where the pipeline
        // had a FindReplaceFilter already.
        pipelines.feeds.facts.separatorSentinelsByFeed = Map.of("ERP", Map.of(0x00, 0x2400));
        pipelines.buildPipeline("p", "ERP-Events", null, PipelineLayers.layer("p").chain("Source", "Source",
                "dsParser", "DSParser", "translationFilter", "XSLTFilter"));
        pipelines.xslt(XSLT_UUID, "ERP-Events", null);

        final ToolResult refused = call("{\"pipeline_uuid\": \"p\", \"set_properties\": \"translationFilter.xslt="
                                        + XSLT_UUID + "\"}");

        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).startsWith("The build's sample separates its fields with a control character");
        assertThat(PipelineDocs.addedProperties(pipelines.pipelineDoc("p"))).isEmpty();
        // Given with the readers, the pipeline is put right.
        final ToolResult added = call("{\"pipeline_uuid\": \"p\", \"readers\": [{\"type\": \"FindReplaceFilter\", "
                                      + "\"find\": \"\\\\u0000\", \"replacement\": \"\\\\u2400\", \"why\": \"NUL "
                                      + "separates the fields\"}]}", BuildToolCalls.answering(Map.of("value", true)));
        assertThat(added.isError()).as(added.text()).isFalse();
        assertThat(call("{\"pipeline_uuid\": \"p\", \"set_properties\": \"translationFilter.xslt=" + XSLT_UUID
                        + "\"}").isError()).isFalse();
    }

    @Test
    void theSplitFilterIsSetAndAnElementsPropertiesMayBeGivenTogether() {
        pipelines.buildPipeline("p", "Acme-Events", null, PipelineLayers.layer("p").chain("Source", "Source",
                "jsonParser", "JSONParser", "splitFilter", "SplitFilter", "translationFilter", "XSLTFilter"));

        PipelineWorld.json(call("{\"pipeline_uuid\": \"p\", \"split\": {\"depth\": 4}, \"set_properties\": "
                                + "[{\"element\": \"jsonParser\", \"properties\": {\"addRootObject\": true, "
                                + "\"stringTruncateLength\": 50000}}]}",
                BuildToolCalls.answering(Map.of("value", true))));

        assertThat(PipelineDocs.addedProperties(pipelines.pipelineDoc("p"))).contains(
                new PipelineProperty("splitFilter", "splitDepth", new PipelinePropertyValue(4)),
                new PipelineProperty("jsonParser", "addRootObject", new PipelinePropertyValue(true)),
                new PipelineProperty("jsonParser", "stringTruncateLength", new PipelinePropertyValue(50_000)));
        assertThat(pipelines.pipelineDoc("p").getPipelineData().getAddedElements()).hasSize(4);
    }

    @Test
    void propertiesOfAReaderThePipelineLacksSayToAddItWithReaders() {
        // The bug report: set_properties on a FindReplaceFilter the pipeline didn't have, refused, then refused again.
        pipelines.buildPipeline("p", "ERP-Events", null, PipelineLayers.layer("p").chain("Source", "Source",
                "dsParser", "DSParser", "translationFilter", "XSLTFilter"));

        final ToolResult refused = call("{\"pipeline_uuid\": \"p\", \"set_properties\": [{\"element\": "
                                        + "\"findReplaceFilter\", \"name\": \"find\", \"value\": \"x\"}]}");

        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).contains("Add it with readers=[{type: 'FindReplaceFilter'");
    }

    @Test
    void aFindReplaceFiltersEmptyOrUnprintableValueIsRefusedAsReadersRefuseIt() {
        // A colleague's LAW test (2026-12-04): set_properties wrote a Private Use Area replacement (U+E001) that
        // readers= never would; the tools' sentinels are printable Control Pictures since 2026-12-02.
        pipelines.buildPipeline("p", "ERP-Events", null, PipelineLayers.layer("p").chain("Source", "Source",
                "findReplaceFilter", "FindReplaceFilter", "dsParser", "DSParser", "translationFilter",
                "XSLTFilter"));

        final ToolResult emptyReplacement = call("{\"pipeline_uuid\": \"p\", \"set_properties\": [{\"element\": "
                                                 + "\"findReplaceFilter\", \"name\": \"replacement\", "
                                                 + "\"value\": \"\"}]}");
        assertThat(emptyReplacement.isError()).isTrue();
        assertThat(emptyReplacement.text()).contains("findReplaceFilter.replacement is required and not empty");
        final ToolResult emptyFind = call("{\"pipeline_uuid\": \"p\", \"set_properties\": [{\"element\": "
                                          + "\"findReplaceFilter\", \"name\": \"find\", \"value\": \"\"}]}");
        assertThat(emptyFind.isError()).isTrue();
        assertThat(emptyFind.text()).contains("findReplaceFilter.find is required");
        for (final String pua : List.of("\\ue001", "\\\\ue001", "a\\u0001")) {
            final ToolResult refused = call("{\"pipeline_uuid\": \"p\", \"set_properties\": [{\"element\": "
                                            + "\"findReplaceFilter\", \"name\": \"replacement\", \"value\": \""
                                            + pua + "\"}]}");
            assertThat(refused.isError()).as(pua).isTrue();
            assertThat(refused.text()).as(pua).contains("findReplaceFilter.replacement holds")
                    .contains("Control Picture");
        }
        assertThat(PipelineDocs.addedProperties(pipelines.pipelineDoc("p")))
                .noneMatch(property -> "replacement".equals(property.getName())
                                       || "find".equals(property.getName()));

        // A printable Control Picture, as written or escaped, and a tab, are set.
        for (final String printable : List.of("\\u2400", "\\\\u241f", "\\t")) {
            final ToolResult set = call("{\"pipeline_uuid\": \"p\", \"set_properties\": [{\"element\": "
                                        + "\"findReplaceFilter\", \"name\": \"replacement\", \"value\": \""
                                        + printable + "\"}]}");
            assertThat(set.isError()).as(printable + ": " + set.text()).isFalse();
        }
    }

    private ToolResult call(final String arguments, final ToolCallContext context) {
        return ShownFirst.execute(tool, BuildToolCalls.call(UpdatePipelineTool.NAME, arguments), context);
    }

    private ToolResult call(final String arguments) {
        return ShownFirst.execute(tool, BuildToolCalls.call(UpdatePipelineTool.NAME, arguments),
                BuildToolCalls.context());
    }
}
