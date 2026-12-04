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

import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.processing.MergedPipeline.ElementProperty;
import stroom.docref.DocRef;
import stroom.mcp.impl.tools.PipelineWrites.Filled;
import stroom.mcp.impl.tools.PipelineWrites.Layout;
import stroom.mcp.impl.tools.PipelineWrites.Slot;
import stroom.mcp.impl.tools.PipelineWrites.Swap;
import stroom.mcp.impl.tools.PipelineWrites.Typed;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.pipeline.shared.data.PipelineData;
import stroom.pipeline.shared.data.PipelineDataBuilder;
import stroom.pipeline.shared.data.PipelineElement;
import stroom.pipeline.shared.data.PipelineLayer;
import stroom.pipeline.shared.data.PipelineLink;
import stroom.pipeline.shared.data.PipelineProperty;
import stroom.pipeline.shared.data.PipelinePropertyValue;
import stroom.pipeline.shared.data.PipelineReference;
import stroom.search.elastic.shared.ElasticIndexDoc;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// The pipeline write tools' helpers: element ids, open slots and how they are filled, property values and types, and
/// a next version's layout.
class TestPipelineWrites {

    private static final String BUILD = PipelineWorld.BUILD;
    private static final Map<String, String> TYPES = Map.of("jsonParser", "JSONParser", "splitFilter",
            "SplitFilter", "streamAppender", "StreamAppender", "translationFilter", "XSLTFilter");
    private static final Map<String, Object> JSON_ARRAY = Map.of("input", "json", "json_layout", "array");

    private final PipelineWorld pipelines = new PipelineWorld();
    private final PipelineWrites writes = pipelines.writes;

    @Test
    void anElementsIdIsItsTypeWithALeadingAcronymLoweredWhole() {
        assertThat(PipelineWrites.elementId("XMLFragmentParser")).isEqualTo("xmlFragmentParser");
        assertThat(PipelineWrites.elementId("DSParser")).isEqualTo("dsParser");
        assertThat(PipelineWrites.elementId("CombinedParser")).isEqualTo("combinedParser");
        assertThat(PipelineWrites.elementId("XSLTFilter")).isEqualTo("xsltFilter");
    }

    @Test
    void aChildsRemovalDropsTheElementAndItsDanglingLink() {
        // Shaped like the live Keycloak-V1.2-Events pipeline: the child removes the template's empty decoration
        // step and re-links translation straight to schema validation.
        final PipelineLayer template = layer("t-1", PipelineLayers.layer("t-1").chain("jsonParser", "JSONParser",
                "translationFilter", "XSLTFilter", "decorationFilter", "XSLTFilter", "schemaFilter", "SchemaFilter",
                "streamAppender", "StreamAppender").data());
        final PipelineDataBuilder child = new PipelineDataBuilder()
                .removeElement(new PipelineElement("decorationFilter", "XSLTFilter"))
                .addLink("translationFilter", "schemaFilter")
                .removeLink("translationFilter", "decorationFilter");

        final Layout merged = Layout.of(List.of(template, layer("c-1", child.build())));

        assertThat(merged.elements()).doesNotContainKey("decorationFilter");
        assertThat(merged.links()).doesNotContain(new PipelineLink("decorationFilter", "schemaFilter"))
                .contains(new PipelineLink("translationFilter", "schemaFilter"));
        assertThat(merged.chain()).containsExactly("jsonParser", "translationFilter", "schemaFilter",
                "streamAppender");
    }

    @Test
    void openSlotsAreTheParsersConverterAndTheFirstXslt() {
        final Layout text = Layout.of(List.of(textTemplate()));
        assertThat(slots(text, null)).containsExactly("dsParser.textConverter", "translationFilter.xslt");

        final Layout xml = Layout.of(List.of(layer("x", PipelineLayers.layer("x").chain("xmlParser", "XMLParser",
                "translationFilter", "XSLTFilter").data())));
        assertThat(slots(xml, "XMLFragmentParser")).containsExactly("translationFilter.xslt",
                "xmlFragmentParser.textConverter");
    }

    @Test
    void jsonAndXmlParsersNeedNoConverter() {
        for (final String parser : List.of("JSONParser", "XMLParser")) {
            final Layout merged = Layout.of(List.of(layer("t", PipelineLayers.layer("t").chain("parser", parser,
                    "translationFilter", "XSLTFilter").data())));
            assertThat(slots(merged, null)).containsExactly("translationFilter.xslt");

            // A build with no converter at all.
            final Filled filled = writes.fillOpenSlots(BUILD, merged, null, List.of());

            assertThat(filled.properties()).isEmpty();
            assertThat(filled.filled()).isEmpty();
            assertThat(filled.stillOpen()).containsExactly("translationFilter.xslt");
        }
    }

    @Test
    void slotsAreFilledFromTheBuildsOnlyCandidates() {
        pipelines.textConverter("tc", "FW");
        pipelines.xslt("x1", "FW-Events", Map.of());
        pipelines.xslt("x2", "FW-INDEX-XSLT", null);
        final Layout merged = Layout.of(List.of(textTemplate()));

        final Filled filled = writes.fillOpenSlots(BUILD, merged, null, List.of());

        assertThat(filled.properties()).containsExactly(
                PropertyValue.document("dsParser", "textConverter", "tc", "TextConverter"),
                PropertyValue.document("translationFilter", "xslt", "x1", "XSLT"));
        assertThat(filled.filled()).containsExactly("dsParser.textConverter = FW (the build's only TextConverter)",
                "translationFilter.xslt = FW-Events (the build's only XSLT)");
        assertThat(filled.stillOpen()).isEmpty();

        // Given properties are kept; the XSLT with the mapping wins over the indexing one.
        final Filled given = writes.fillOpenSlots(BUILD, merged, null, List.of(
                PropertyValue.document("dsParser", "textConverter", "other", "TextConverter")));

        assertThat(given.properties()).extracting(PropertyValue::docUuid).containsExactly("other", "x1");
        assertThat(given.filled()).hasSize(1);
    }

    @Test
    void aParserWithNoConverterInTheBuildIsRefused() {
        pipelines.xslt("x1", "FW-Events", Map.of());

        assertThatThrownBy(() -> writes.fillOpenSlots(BUILD, Layout.of(List.of(textTemplate())), null, List.of()))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("needs a text converter and build 'acme-v1' has none");
    }

    @Test
    void withNoXsltYetThePipelineMayBeCreatedWithTheSlotStillOpen() {
        pipelines.textConverter("tc", "FW");

        final Filled filled = writes.fillOpenSlots(BUILD, Layout.of(List.of(textTemplate())), null, List.of());

        assertThat(filled.stillOpen()).containsExactly("translationFilter.xslt");
        assertThat(filled.properties()).extracting(PropertyValue::name).containsExactly("textConverter");
    }

    @Test
    void withTwoConvertersTheModelMustChoose() {
        pipelines.textConverter("tc", "FW");
        pipelines.textConverter("tc2", "FW2");
        pipelines.xslt("x1", "FW-Events", Map.of());

        assertThatThrownBy(() -> writes.fillOpenSlots(BUILD, Layout.of(List.of(textTemplate())), null, List.of()))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("has 2 TextConverter documents (FW (tc), FW2 (tc2)): pass the right one in "
                                      + "set_properties.");
    }

    @Test
    void aStringForABooleanIsWrittenAsABoolean() {
        // Seen: addRootObject given as "false" and written {'string': 'false'}; every step of the pipeline then
        // outlasted Stroom's wait, on any stream.
        final Typed typed = writes.typedProperties(TYPES, List.of(
                PropertyValue.plain("jsonParser", "addRootObject", "false"),
                PropertyValue.plain("splitFilter", "splitCount", "100"),
                PropertyValue.plain("streamAppender", "streamType", "Records")));

        assertThat(typed.properties()).extracting(PropertyValue::value).containsExactly(false, 100L, "Records");
        final List<PipelinePropertyValue> values = new ArrayList<>();
        typed.properties().forEach(property -> values.add(writes.value(property,
                typed.keys().get(property.dotted()))));
        assertThat(values).containsExactly(new PipelinePropertyValue(false), new PipelinePropertyValue(100),
                new PipelinePropertyValue("Records"));
    }

    @Test
    void aValueNotOfItsTypeOrAPropertyTheElementLacksIsRefused() {
        assertThatThrownBy(() -> writes.typedProperties(TYPES, List.of(
                PropertyValue.plain("jsonParser", "addRootObject", "no"))))
                .isInstanceOf(ToolRefusal.class)
                .hasMessage("jsonParser.addRootObject is true or false, not 'no'");
        assertThatThrownBy(() -> writes.typedProperties(TYPES, List.of(
                PropertyValue.plain("splitFilter", "splitCount", "many"))))
                .hasMessage("splitFilter.splitCount is a whole number, not 'many'");
        assertThatThrownBy(() -> writes.typedProperties(TYPES, List.of(
                PropertyValue.plain("jsonParser", "addRootObjects", false))))
                .hasMessage("jsonParser (JSONParser) has no property 'addRootObjects'; its properties are "
                            + "['addRootObject', 'stringTruncateLength']");
    }

    @Test
    void withoutDeclaredTypesValuesAreWrittenAsGiven() {
        // A Stroom that gives no property types.
        Mockito.when(pipelines.propertyTypes.declared()).thenReturn(Map.of());

        final Typed typed = writes.typedProperties(TYPES, List.of(
                PropertyValue.plain("jsonParser", "addRootObject", "x")));

        assertThat(typed.keys()).isEmpty();
        assertThat(typed.properties()).extracting(PropertyValue::value).containsExactly("x");
    }

    @Test
    void theWrapperParserCanBeSwappedInWhereTheTemplatesWas() {
        final PipelineLayer template = layer("t", PipelineLayers.layer("t").chain("Source", "Source",
                "xmlParser", "XMLParser", "splitFilter", "SplitFilter", "translationFilter", "XSLTFilter").data());

        final Swap swap = PipelineWrites.swapParser(Layout.of(List.of(template)), "XMLFragmentParser");

        assertThat(swap.newId()).isEqualTo("xmlFragmentParser");
        assertThat(swap.oldType()).isEqualTo("XMLParser");
        assertThat(swap.addedElements()).containsExactly(new PipelineElement("xmlFragmentParser",
                "XMLFragmentParser"));
        assertThat(swap.removed()).isEqualTo(new PipelineElement("xmlParser", "XMLParser"));
        assertThat(swap.addedLinks()).containsExactly(new PipelineLink("Source", "xmlFragmentParser"),
                new PipelineLink("xmlFragmentParser", "splitFilter"));
        assertThat(swap.removedLinks()).containsExactly(new PipelineLink("Source", "xmlParser"),
                new PipelineLink("xmlParser", "splitFilter"));
        // The child's layer applied over the template gives the swapped chain, fed from Source (seen: the new
        // parser was linked onwards only, so nothing fed it, the UI didn't show it and stepping failed).
        final Layout child = Layout.of(List.of(template, layer("c", swap.applyTo(new PipelineDataBuilder())
                .build())));
        assertThat(child.elements().keySet()).containsExactlyInAnyOrder("Source", "xmlFragmentParser",
                "splitFilter", "translationFilter");
        assertThat(child.chain().subList(0, 2)).containsExactly("Source", "xmlFragmentParser");
        assertThatThrownBy(() -> PipelineWrites.swapParser(Layout.of(List.of(template)), "XSLTFilter"))
                .isInstanceOf(ToolRefusal.class)
                .hasMessage("replace_parser must be one of ['CombinedParser', 'DSParser', 'JSONParser', "
                            + "'XMLFragmentParser', 'XMLParser']");
    }

    @Test
    void aTemplateWithNoSourceElementHasTheNewParserFedFromAddedSource() {
        // A template with no Source element (Event Data (XML), locally and live): the new parser is fed from a
        // Source added as Stroom's own children write it (seen: the UI showed Source linked to nothing).
        final PipelineLayer legacy = layer("t", PipelineLayers.layer("t").chain("xmlParser", "XMLParser",
                "splitFilter", "SplitFilter").data());

        final Swap swap = PipelineWrites.swapParser(Layout.of(List.of(legacy)), "XMLFragmentParser");

        assertThat(swap.addedElements()).containsExactly(new PipelineElement("Source", "Source"),
                new PipelineElement("xmlFragmentParser", "XMLFragmentParser"));
        assertThat(swap.addedLinks()).containsExactly(new PipelineLink("Source", "xmlFragmentParser"),
                new PipelineLink("xmlFragmentParser", "splitFilter"));
        final Layout child = Layout.of(List.of(legacy, layer("c", swap.applyTo(new PipelineDataBuilder())
                .build())));
        assertThat(child.chain().subList(0, 3)).containsExactly("Source", "xmlFragmentParser", "splitFilter");
    }

    @Test
    void aJsonArrayMappingSetsTheParserToReadEachItemAsARecord() {
        // Seen: four 755 KB arrays each stepped as one record of 985 events, every step outlasting Stroom's wait.
        final Map<String, String> elements = new LinkedHashMap<>();
        elements.put("jsonParser", "JSONParser");
        elements.put("translationFilter", "XSLTFilter");
        pipelines.xslt("x1", "Acme-Events", JSON_ARRAY);
        pipelines.xslt("x2", "Acme-Lines", Map.of("input", "json", "json_layout", "lines"));
        pipelines.xslt("x3", "Acme-Hand-Written", null);
        final List<PropertyValue> xslt = List.of(PropertyValue.document("translationFilter", "xslt", "x1", "XSLT"));

        assertThat(writes.jsonArrayParser(elements, xslt, false))
                .contains(PropertyValue.plain("jsonParser", "addRootObject", false));
        // JSON lines need the root map.
        assertThat(writes.jsonArrayParser(elements, List.of(PropertyValue.document("translationFilter", "xslt",
                "x2", "XSLT")), false)).isEmpty();
        // With no mapping (an XSLT written by hand, or none yet), the sample decides: seen, never set otherwise.
        final List<PropertyValue> unmapped = List.of(PropertyValue.document("translationFilter", "xslt", "x3",
                "XSLT"));
        assertThat(writes.jsonArrayParser(elements, unmapped, false)).isEmpty();
        assertThat(writes.jsonArrayParser(elements, List.of(), true))
                .contains(PropertyValue.plain("jsonParser", "addRootObject", false));
        // The agent's own choice stands.
        final List<PropertyValue> chosen = new ArrayList<>(xslt);
        chosen.add(PropertyValue.plain("jsonParser", "addRootObject", true));
        assertThat(writes.jsonArrayParser(elements, chosen, false)).isEmpty();
    }

    @Test
    void theBuildsSampleIsAJsonArrayOnlyWhenItsProfileSaysSo() {
        assertThat(writes.sampleIsArray(BUILD)).isFalse();
        pipelines.feeds.facts.ownRaw = List.of(7L);
        pipelines.feeds.facts.profiler = text -> FakeBuildFacts.profileOf("json array");

        assertThat(writes.sampleIsArray(BUILD)).isTrue();
        assertThat(writes.sampleIsArray(null)).isFalse();
    }

    @Test
    void createPipelineRefusesDocumentsFromOutsideTheBuild() {
        pipelines.xslt("x", "FortiOS-Events", null);
        final List<PropertyValue> properties = List.of(PropertyValue.document("translationFilter", "xslt", "x",
                "XSLT"));

        assertThatThrownBy(() -> writes.ownDocuments("fortios", properties, false))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("is not a document of build 'fortios'");
        // Its own build's XSLT.
        writes.ownDocuments(BUILD, properties, false);
        // The user said so.
        writes.ownDocuments("fortios", properties, true);

        // A production XSLT.
        pipelines.world.add(XsltDoc.TYPE, "Shared-Events", pipelines.world.folder("System/XSLT").uuid, "prod");
        assertThatThrownBy(() -> writes.ownDocuments(BUILD, List.of(PropertyValue.document("translationFilter",
                "xslt", "prod", "XSLT")), false))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("reuse_existing_docs=true");
    }

    @Test
    void createPipelineRefusesAParserThatCannotReadTheSample() {
        final Layout merged = Layout.of(List.of(layer("t", PipelineLayers.layer("t").chain("jsonParser",
                "JSONParser", "translationFilter", "XSLTFilter").data())));
        // No sample uploaded yet: nothing to check.
        writes.parserReadsSample(BUILD, merged, null, false, List.of());
        pipelines.feeds.facts.ownRaw = List.of(7L);
        pipelines.feeds.facts.profiler = text -> {
            final Map<String, Object> profile = new LinkedHashMap<>(FakeBuildFacts.profileOf("key=value"));
            profile.put("suggested_parser", "Data Splitter splitting on spaces then =");
            return profile;
        };

        assertThatThrownBy(() -> writes.parserReadsSample(BUILD, merged, null, false, List.of()))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("is key=value, which this template's JSONParser cannot read; it needs "
                                      + "DSParser (Data Splitter splitting on spaces then =)");
        // Reads anything.
        writes.parserReadsSample(BUILD, merged, "CombinedParser", false, List.of());
        writes.parserReadsSample(BUILD, merged, null, true, List.of());
    }

    @Test
    void aDataSplitterThatTheTranslationReadsIsTheParserWhateverTheSamplesFormat() {
        // A group of a feed of line envelopes (decided 2026-12-04): its JSON lines kept whole by the group's Data
        // Splitter and parsed in the XSLT. Seen in the e2e: refused, the build's sample read as JSON lines.
        final Layout merged = Layout.of(List.of(layer("t", PipelineLayers.layer("t").chain("dsParser",
                "DSParser", "translationFilter", "XSLTFilter").data())));
        pipelines.feeds.facts.ownRaw = List.of(7L);
        pipelines.feeds.facts.profiler = text -> FakeBuildFacts.profileOf("json lines");
        pipelines.xslt("split", "Acme-App", Map.of("input", "data_splitter", "json_fields", List.of("unparsed")));
        pipelines.xslt("json", "Acme-Json", Map.of("input", "json", "json_layout", "lines"));

        writes.parserReadsSample(BUILD, merged, null, false, List.of(PropertyValue.document("translationFilter",
                "xslt", "split", "XSLT")));
        // A translation of JSON, or none: the sample decides, as before.
        assertThatThrownBy(() -> writes.parserReadsSample(BUILD, merged, null, false, List.of(
                PropertyValue.document("translationFilter", "xslt", "json", "XSLT"))))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("is json lines, which this template's DSParser cannot read");
        assertThatThrownBy(() -> writes.parserReadsSample(BUILD, merged, null, false, List.of()))
                .isInstanceOf(ToolRefusal.class);
    }

    @Test
    void aPipelineFedEventsIsToldApartByTheXsltItSets() {
        // Seen in testing: a CEF pipeline reading the build's Events was refused for not reading its JSON sample.
        final String forkNs = "file://xml/schema/test-fork/events";
        final Set<String> events = Set.of("event-logging:3", forkNs);
        pipelines.xslt("cef", "Fork-CEF", null);
        pipelines.world.docs.put("cef", XsltDoc.builder().uuid("cef").name("Fork-CEF").version("v0")
                .data("<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" "
                      + "xpath-default-namespace=\"" + forkNs + "\" version=\"3.0\"/>").build());
        pipelines.xslt("translation", "Fork-Events", null);
        pipelines.world.docs.put("translation", XsltDoc.builder().uuid("translation").name("Fork-Events")
                .version("v0").data("<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" "
                                    + "xpath-default-namespace=\"http://www.w3.org/2013/XSL/json\" "
                                    + "version=\"3.0\"/>").build());

        assertThat(writes.readsEvents(List.of(PropertyValue.document("xsltFilter", "xslt", "cef", "XSLT")),
                events)).as("reads the fork's Events").isTrue();
        assertThat(writes.readsEvents(List.of(PropertyValue.document("xsltFilter", "xslt", "cef", "XSLT")),
                Set.of("event-logging:3"))).as("a namespace no Events schema defines").isFalse();
        assertThat(writes.readsEvents(List.of(PropertyValue.document("translationFilter", "xslt", "translation",
                "XSLT")), events)).as("a translation reads the raw sample").isFalse();
        assertThat(writes.readsEvents(List.of(), events)).isFalse();
    }

    @Test
    void aPipelineWhoseXsltReadsEventsByAPrefixedMatchReadsEvents() {
        // The stage rules (EventsNamespaces.readsEvents) take a template matching an element by a prefix bound to
        // an Events namespace as reading Events: create_pipeline does as they do.
        final String forkNs = "file://xml/schema/test-fork/events";
        final Set<String> events = Set.of("event-logging:3", forkNs);
        pipelines.xslt("flattener", "Fork-Flattener", null);
        pipelines.world.docs.put("flattener", XsltDoc.builder().uuid("flattener").name("Fork-Flattener")
                .version("v0").data("<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" "
                                    + "xmlns:f=\"" + forkNs + "\" version=\"3.0\"><xsl:template match=\"/f:Events\">"
                                    + "<records/></xsl:template></xsl:stylesheet>").build());

        assertThat(writes.readsEvents(List.of(PropertyValue.document("flattenerFilter", "xslt", "flattener",
                "XSLT")), events)).isTrue();
    }

    @Test
    void xmlFragmentsUnderAnXmlParserAreToldToReplaceIt() {
        // Seen in testing: the XMLParser template taken for XML fragments, without replace_parser, kept only each
        // record's <System> block, so no rule of the translation matched.
        final Layout merged = Layout.of(List.of(layer("t", PipelineLayers.layer("t").chain("xmlParser",
                "XMLParser", "translationFilter", "XSLTFilter").data())));
        pipelines.feeds.facts.ownRaw = List.of(7L);
        pipelines.feeds.facts.profiler = text -> FakeBuildFacts.profileOf("xml fragments");

        assertThatThrownBy(() -> writes.parserReadsSample(BUILD, merged, null, false, List.of()))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("is XML fragments")
                .hasMessageContaining("replace_parser='XMLFragmentParser'");
        writes.parserReadsSample(BUILD, merged, "XMLFragmentParser", false, List.of());
    }

    @Test
    void anExistingFeedsSurveyedFormatIsCheckedToo() {
        final Layout merged = Layout.of(List.of(layer("t", PipelineLayers.layer("t").chain("xmlParser",
                "XMLParser", "translationFilter", "XSLTFilter").data())));
        final FakeBuildFacts facts = pipelines.feeds.facts;
        facts.docs = List.of(FakeBuildFacts.doc("Documentation", "s", "ACME - Survey"));
        facts.sources = List.of("ACME");
        final Map<String, Object> survey = new LinkedHashMap<>();
        survey.put("streams", List.of(5L));
        survey.put("sample", "<Event><System/></Event>\n<Event><System/></Event>\n");
        survey.put("format", "xml fragments");
        facts.survey = survey;
        facts.profiler = text -> FakeBuildFacts.profileOf("xml fragments");

        assertThatThrownBy(() -> writes.parserReadsSample(BUILD, merged, null, false, List.of()))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("(stream 5 of feed ACME) is XML fragments")
                .hasMessageContaining("replace_parser='XMLFragmentParser'");
    }

    @Test
    void theTemplateMayBeAName() {
        pipelines.template(PipelineWorld.TEMPLATE_UUID, "Event Data (Text)", PipelineLayers.layer("t"));

        assertThat(writes.templateUuid(PipelineWorld.TEMPLATE_UUID)).isEqualTo(PipelineWorld.TEMPLATE_UUID);
        assertThat(writes.templateUuid("Event Data (Text)")).isEqualTo(PipelineWorld.TEMPLATE_UUID);
        assertThatThrownBy(() -> writes.templateUuid(null))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageStartingWith("Give template_uuid");
        assertThatThrownBy(() -> writes.templateUuid("Event Data (JSON)"))
                .hasMessage("No Pipeline document(s) named 'Event Data (JSON)' (find_reference_data lists "
                            + "loaders)");
    }

    @Test
    void weakeningValidationToGetPastAnErrorIsRefused() {
        assertThatThrownBy(() -> PipelineWrites.keepValidation(Map.of("schemaFilter", "SchemaFilter"), List.of(
                PropertyValue.plain("schemaFilter", "schemaValidation", "false"))))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageStartingWith("['schemaFilter'] validate the pipeline's output against its schema")
                .hasMessageContaining("Fix the output instead");
    }

    @Test
    void aPropertyOfAnElementTheTemplateDoesNotHaveIsNotValidation() {
        // As create_pipeline replace_parser='XMLFragmentParser' sets the new parser's text converter: seen in the
        // evaluation set's XML fragment cases, the element's missing type failed the call.
        final Map<String, String> types = Map.of("dsParser", "DSParser", "schemaFilter", "SchemaFilter");

        assertThatCode(() -> PipelineWrites.keepValidation(types, List.of(
                PropertyValue.document("xmlFragmentParser", "textConverter", "tc", "TextConverter"))))
                .doesNotThrowAnyException();
    }

    @Test
    void schemaValidationIsNeverChangedOnlyTheOutput() {
        final PipelineDoc before = pipelines.buildPipeline("p", "ACME - Indexing", null,
                PipelineLayers.layer("p").chain("xsltFilter", "XSLTFilter", "schemaFilter", "SchemaFilter"));

        assertThatThrownBy(() -> writes.setPipelineProperty(BuildToolCalls.context(), "p",
                PropertyValue.plain("schemaFilter", "schemaValidation", "false")))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("Fix the output instead");
        assertThat(pipelines.pipelineDoc("p")).isSameAs(before);
    }

    @Test
    void theIndexNameIsSetOnAPipelineOnlyAsItsDocNamesIt() {
        // Seen in testing: the doc named as the user said, the pipeline the plan's name, and the index template
        // made for the pipeline's, so for an index Stroom doesn't search.
        pipelines.world.inBuild(BUILD, ElasticIndexDoc.TYPE, "ACME-ES", "i");
        pipelines.world.docs.put("i", ElasticIndexDoc.builder().uuid("i").name("ACME-ES").indexName("acme-v1")
                .build());
        final PipelineDoc before = pipelines.buildPipeline("ix", "ACME-Indexing", null, PipelineLayers.layer("ix")
                .chain("elasticIndexingFilter", "ElasticIndexingFilter")
                .property("elasticIndexingFilter", "indexName", "acme-v1"));

        assertThatThrownBy(() -> writes.setPipelineProperty(BuildToolCalls.context(), "ix",
                PropertyValue.plain("elasticIndexingFilter", "indexName", "acme-other")))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("rename_index changes the index name in both");
        assertThat(pipelines.pipelineDoc("ix")).isSameAs(before);

        final Map<String, Object> set = writes.setPipelineProperty(BuildToolCalls.context(), "ix",
                PropertyValue.plain("elasticIndexingFilter", "indexName", "acme-v1"));

        assertThat(set).containsEntry("set", "elasticIndexingFilter.indexName").containsEntry("name",
                "ACME-Indexing");
        assertThat(pipelines.pipelineDoc("ix")).isNotSameAs(before);
    }

    @Test
    void aPropertyIsSetOnlyOnAnElementThePipelineHasAndOnlyInABuild() {
        pipelines.buildPipeline("p", "Acme-Events", null, PipelineLayers.layer("p").chain("jsonParser",
                "JSONParser", "translationFilter", "XSLTFilter"));
        pipelines.productionPipeline("prod", "Acme-Prod", null, PipelineLayers.layer("prod").chain("jsonParser",
                "JSONParser"));

        assertThatThrownBy(() -> writes.setPipelineProperty(BuildToolCalls.context(), "p",
                PropertyValue.plain("xsltFilter", "xslt", "x")))
                .hasMessage("No element 'xsltFilter' in this pipeline; elements are ['jsonParser', "
                            + "'translationFilter']");
        assertThatThrownBy(() -> writes.setPipelineProperty(BuildToolCalls.context(), "prod",
                PropertyValue.plain("jsonParser", "addRootObject", false)))
                .isInstanceOf(ToolRefusal.class);

        writes.setPipelineProperty(BuildToolCalls.context(), "p",
                PropertyValue.plain("jsonParser", "addRootObject", "false"));

        assertThat(PipelineDocs.addedProperties(pipelines.pipelineDoc("p")))
                .anySatisfy(property -> {
                    assertThat(property.getElement()).isEqualTo("jsonParser");
                    assertThat(property.getValue()).isEqualTo(new PipelinePropertyValue(false));
                });
    }

    @Test
    void referenceDataIsAttachedToTheTranslationStepOnceEach() {
        final DocRef loader = pipelines.productionPipeline(PipelineWorld.LOADER, "Reference Loader", null,
                PipelineLayers.layer(PipelineWorld.LOADER)).asDocRef();
        final DocRef feed = pipelines.feeds.feedAt("System/Feeds", "ACME-USERS", "f-users");
        Mockito.when(pipelines.referenceData.resolveLoader("ACME-USERS")).thenReturn(PipelineWorld.LOADER);
        pipelines.buildPipeline("p", "Acme-Events", null, PipelineLayers.layer("p").chain("jsonParser",
                "JSONParser", "translationFilter", "XSLTFilter", "decorationFilter", "XSLTFilter"));
        final List<PipelineWrites.ReferenceRequest> references = List.of(
                new PipelineWrites.ReferenceRequest("ACME-USERS", null, null));

        final Map<String, Object> first = writes.setPipelineReferences(BuildToolCalls.context(), "p", references);
        final Map<String, Object> again = writes.setPipelineReferences(BuildToolCalls.context(), "p", references);

        assertThat(first).containsEntry("added", 1).containsEntry("reference_data",
                List.of("ACME-USERS via Reference Loader on translationFilter"));
        assertThat(again).containsEntry("added", 0);
        assertThat(pipelines.pipelineDoc("p").getPipelineData().getAddedPipelineReferences())
                .singleElement()
                .satisfies(reference -> {
                    assertThat(reference.getFeed().getUuid()).isEqualTo(feed.getUuid());
                    assertThat(reference.getPipeline().getUuid()).isEqualTo(loader.getUuid());
                    assertThat(reference.getStreamType()).isEqualTo("Reference");
                });
    }

    @Test
    void contextDataIsAttachedWithItsLoaderAndTheBuildsFeed() {
        final DocRef loader = pipelines.productionPipeline("ctx-loader", "Context Loader", null,
                PipelineLayers.layer("ctx-loader")).asDocRef();
        pipelines.buildPipeline("p", "Acme-Events", null, PipelineLayers.layer("p").chain("xmlParser",
                "XMLParser", "translationFilter", "XSLTFilter"));
        final List<PipelineWrites.ReferenceRequest> given = PipelineWrites.ReferenceRequest.listOf(
                List.of(Map.of("stream_type", "context", "loader_pipeline", "Context Loader")), "references");
        assertThat(given).singleElement().satisfies(reference -> {
            assertThat(reference.isContext()).isTrue();
            assertThat(reference.feed()).isNull();
        });
        pipelines.feeds.feedAt("System/Feeds", "Acme-Events", "f-events");
        // The feed the build's pipelines read is named, as Stroom's lookup logs expect one.
        final List<PipelineWrites.ReferenceRequest> references = PipelineWrites.ReferenceRequest.contextFeedsFilled(
                given, List.of("Acme-Events"));

        final Map<String, Object> added = writes.setPipelineReferences(BuildToolCalls.context(), "p", references);

        assertThat(added).containsEntry("added", 1);
        assertThat(pipelines.pipelineDoc("p").getPipelineData().getAddedPipelineReferences())
                .singleElement()
                .satisfies(reference -> {
                    assertThat(reference.getFeed().getName()).isEqualTo("Acme-Events");
                    assertThat(reference.getPipeline().getUuid()).isEqualTo(loader.getUuid());
                    assertThat(reference.getStreamType()).isEqualTo("Context");
                });
        Mockito.verify(pipelines.referenceData, Mockito.never()).resolveLoader(Mockito.any());
    }

    @Test
    void aContextReferenceWithoutAFeedIsRefusedWhereTheBuildReadsNoneOrSeveral() {
        final List<PipelineWrites.ReferenceRequest> given = PipelineWrites.ReferenceRequest.listOf(
                List.of(Map.of("stream_type", "Context", "loader_pipeline", "Context Loader")), "references");
        assertThat(PipelineWrites.ReferenceRequest.contextFeedsFilled(given, List.of("A", "B")))
                .singleElement().satisfies(reference -> assertThat(reference.feed()).isNull());
        assertThat(PipelineWrites.ReferenceRequest.contextFeedsFilled(given, List.of()))
                .singleElement().satisfies(reference -> assertThat(reference.feed()).isNull());
        // A reference feed's reference is never given a feed.
        assertThat(PipelineWrites.ReferenceRequest.contextFeedsFilled(List.of(new PipelineWrites.ReferenceRequest(
                "REF", null, null)), List.of("A"))).singleElement()
                .satisfies(reference -> assertThat(reference.feed()).isEqualTo("REF"));
        pipelines.productionPipeline("ctx-loader", "Context Loader", null, PipelineLayers.layer("ctx-loader"));

        assertThatThrownBy(() -> writes.referenceEntries(Layout.of(List.of(layer("t", PipelineLayers.layer("t")
                        .chain("xmlParser", "XMLParser", "translationFilter", "XSLTFilter").data()))), given))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("A Context reference needs feed");
    }

    @Test
    void aGroupsKeptContextReferenceStaysContextAndNamesTheGroupsFeed() {
        final PipelineWrites.ReferenceRequest context = PipelineWrites.ReferenceRequest.kept(Map.of(
                "stream_type", "Context", "loader_pipeline", "Context Loader"), "translationFilter", "AGG-FEED");
        assertThat(context.isContext()).isTrue();
        assertThat(context.feed()).isEqualTo("AGG-FEED");
        assertThat(context.element()).isEqualTo("translationFilter");
        final PipelineWrites.ReferenceRequest kept = PipelineWrites.ReferenceRequest.kept(Map.of(
                "stream_type", "Context", "feed", "OTHER", "loader_pipeline", "L"), null, "AGG-FEED");
        assertThat(kept.feed()).isEqualTo("OTHER");
        final PipelineWrites.ReferenceRequest reference = PipelineWrites.ReferenceRequest.kept(Map.of(
                "feed", "REF"), null, "AGG-FEED");
        assertThat(reference.isContext()).isFalse();
        assertThat(reference.feed()).isEqualTo("REF");
    }

    @Test
    void aContextReferenceNeedsItsLoaderAndAReferenceItsFeed() {
        assertThatThrownBy(() -> writes.referenceEntries(Layout.of(List.of(layer("t", PipelineLayers.layer("t")
                        .chain("xmlParser", "XMLParser", "translationFilter", "XSLTFilter").data()))),
                PipelineWrites.ReferenceRequest.listOf(List.of(Map.of("stream_type", "Context")), "references")))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("A Context reference needs loader_pipeline");
        assertThatThrownBy(() -> PipelineWrites.ReferenceRequest.listOf(List.of(Map.of("loader_pipeline", "x")),
                "references")).isInstanceOf(ToolRefusal.class).hasMessageContaining("references[0].feed is required");
        assertThatThrownBy(() -> PipelineWrites.ReferenceRequest.listOf(List.of(Map.of("feed", "F",
                "stream_type", "Events")), "references")).isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("stream_type is 'Context'");
    }

    @Test
    void aPipelineWithNoXsltStepHasNowhereForReferenceData() {
        assertThatThrownBy(() -> writes.referenceEntries(Layout.of(List.of(layer("t", PipelineLayers.layer("t")
                        .chain("jsonParser", "JSONParser").data()))),
                List.of(new PipelineWrites.ReferenceRequest("ACME-USERS", PipelineWorld.LOADER, null))))
                .isInstanceOf(ToolRefusal.class)
                .hasMessage("The pipeline has no XSLT step to attach reference data to");
    }

    @Test
    void theOpenSlotsTheBuildPlanReadsAreTheSameSlots() {
        final Map<ElementProperty, Object> values = Map.of(new ElementProperty("dsParser", "textConverter"),
                Map.of("type", "TextConverter", "uuid", "tc"));
        final List<Slot> slots = PipelineWrites.openSlots(Map.of("dsParser", "DSParser", "translationFilter",
                "XSLTFilter"), List.of("dsParser", "translationFilter"), values, null);

        assertThat(slots).containsExactly(new Slot("translationFilter", "XSLTFilter", "xslt"));
    }

    private static List<String> slots(final Layout merged, final String replaceParser) {
        return PipelineWrites.openSlots(merged.elements(), merged.chain(), merged.properties(), replaceParser)
                .stream()
                .map(Slot::dotted)
                .toList();
    }

    @Test
    void thePreviousVersionsReferencesComeOnTheSameElementOnce() {
        // A next version, its translation written anew, loads the reference data the one it follows loads, when the
        // user keeps them.
        final Layout merged = Layout.of(List.of(textTemplate()));
        final PipelineReference reference = previousReference("translationFilter");

        assertThat(PipelineWrites.carriedReferences(merged, List.of(reference), List.of()))
                .containsExactly(reference);
        // Its element gone from the new template: the first XSLT step does the lookups.
        assertThat(PipelineWrites.carriedReferences(merged, List.of(previousReference("oldFilter")), List.of()))
                .singleElement()
                .satisfies(moved -> assertThat(moved.getElement()).isEqualTo("translationFilter"));
        // One references gives is not doubled.
        assertThat(PipelineWrites.carriedReferences(merged, List.of(reference), List.of(reference))).isEmpty();
        // Nowhere to put them: refused.
        final Layout noXslt = Layout.of(List.of(layer("x", PipelineLayers.layer("x").chain("xmlParser",
                "XMLParser", "streamAppender", "StreamAppender").data())));
        assertThatThrownBy(() -> PipelineWrites.carriedReferences(noXslt, List.of(reference), List.of()))
                .isInstanceOf(ToolRefusal.class)
                .hasMessage("The template has no XSLT step to attach the previous version's reference data to");
    }

    @Test
    void thePreviousVersionsPlainSettingsAreKeptAndTheRestNamed() {
        final Layout merged = Layout.of(List.of(textTemplate()));

        final List<PropertyValue> kept = PipelineWrites.plainSettings(previousVersion(), merged.elements(),
                List.of());

        assertThat(kept).containsExactly(PropertyValue.plain("translationFilter", "warnOnly", true));
        // What the new version sets already is not overwritten.
        assertThat(PipelineWrites.plainSettings(previousVersion(), merged.elements(), List.of(
                PropertyValue.plain("translationFilter", "warnOnly", false)))).isEmpty();
        final List<PropertyValue> properties = new ArrayList<>(kept);
        properties.add(PropertyValue.document("translationFilter", "xslt", "x13", XsltDoc.TYPE));
        properties.add(PropertyValue.document("dsParser", "textConverter", "tc12", "TextConverter"));
        assertThat(PipelineWrites.notCarried(previousVersion(), properties))
                .containsExactly("gone.flag", "element extraFilter (XSLTFilter) added");
    }

    @Test
    void aVersionWithNoConverterOfItsOwnReadsTheFeedWithThePreviousOnes() {
        pipelines.xslt("x13", "FG-Events-V1.3", null);
        final Layout merged = Layout.of(List.of(textTemplate()));

        final Filled filled = writes.fillOpenSlots(BUILD, merged, null, List.of(), previousVersion());

        assertThat(filled.properties()).containsExactly(
                PropertyValue.document("dsParser", "textConverter", "tc12", "TextConverter"),
                PropertyValue.document("translationFilter", "xslt", "x13", XsltDoc.TYPE));
        assertThat(filled.filled().getFirst()).isEqualTo("dsParser.textConverter = FG-V1.2 (as FG-V1.2 has it)");
        assertThat(filled.stillOpen()).isEmpty();
        // Not for a new source: the build needs a converter of its own.
        assertThatThrownBy(() -> writes.fillOpenSlots(BUILD, merged, null, List.of()))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("needs a text converter");
    }

    @Test
    void aVersionMayRunThePreviousVersionsConverterButNoOtherDocumentFromOutsideTheBuild() {
        pipelines.world.add("TextConverter", "FG-V1.2", pipelines.world.folder("System/Feeds/FG").uuid, "tc12");
        final List<PropertyValue> converter = List.of(PropertyValue.document("dsParser", "textConverter", "tc12",
                "TextConverter"));

        writes.ownDocuments(BUILD, converter, false, previousVersion());

        assertThatThrownBy(() -> writes.ownDocuments(BUILD, converter, false))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("is not a document of build 'acme-v1'");
    }

    // FG-V1.2, the previous version: its converter and XSLT, a plain setting, a setting on an element the template
    // lacks, reference data for its lookups, and an element of its own.
    private static PipelineDoc previousVersion() {
        final PipelineDataBuilder data = new PipelineDataBuilder()
                .addProperty(new PipelineProperty("dsParser", "textConverter", new PipelinePropertyValue(
                        new DocRef("TextConverter", "tc12", "FG-V1.2"))))
                .addProperty(new PipelineProperty("translationFilter", "xslt", new PipelinePropertyValue(
                        new DocRef(XsltDoc.TYPE, "x12", "FG-Events-V1.2"))))
                .addProperty(new PipelineProperty("translationFilter", "warnOnly", new PipelinePropertyValue(true)))
                .addProperty(new PipelineProperty("gone", "flag", new PipelinePropertyValue(true)))
                .addPipelineReference(previousReference("translationFilter"))
                .addElement(new PipelineElement("extraFilter", "XSLTFilter"));
        return PipelineDoc.builder().uuid("v12").name("FG-V1.2")
                .parentPipeline(new DocRef(PipelineDoc.TYPE, "text", "Event Data (Text)"))
                .pipelineData(data.build())
                .build();
    }

    private static PipelineReference previousReference(final String element) {
        return new PipelineReference(element, "pipelineReference", new DocRef(PipelineDoc.TYPE, "loader",
                "Reference Loader"), new DocRef("Feed", "geo", "GEO-IP"), "Reference");
    }

    private static PipelineLayer textTemplate() {
        return layer("text", PipelineLayers.layer("text").chain("dsParser", "DSParser", "translationFilter",
                "XSLTFilter", "decorationFilter", "XSLTFilter", "schemaFilter", "SchemaFilter").data());
    }

    private static PipelineLayer layer(final String uuid, final PipelineData data) {
        return new PipelineLayer(new DocRef(PipelineDoc.TYPE, uuid, uuid), data);
    }
}
