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
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.fielddoc.Descriptions;
import stroom.ai.impl.tools.fielddoc.FieldDocs;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.processing.MergedPipeline;
import stroom.ai.impl.tools.processing.XsltStages;
import stroom.ai.impl.tools.streams.SteppingWalks;
import stroom.ai.impl.tools.streams.StreamSummaries;
import stroom.ai.impl.tools.streams.XsltLookupsTool;
import stroom.ai.impl.tools.validation.HeldSchemas;
import stroom.ai.impl.workspace.ToolTimeoutException;
import stroom.docref.DocRef;
import stroom.meta.shared.Meta;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.pipeline.shared.stepping.StepLocation;
import stroom.pipeline.shared.stepping.SteppingResult;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

/// The Field mapping section of a pipeline's documentation: what is said when no events were sampled, and the line
/// for the template the user agreed.
class TestFieldMappingSections {

    // The refusal for a stepping the call's time cut short before any record chosen was stepped.
    private static final String CUT_BEFORE_ANY_EVENT = "Field mapping not written: no record stepped gave an Event "
            + "before stepping stopped at this session's time limit for a call (0 records stepped), so it isn't "
            + "known yet whether the streams give Events: 10 of the 10 records chosen were not stepped. Stroom's "
            + "capture of stream 1 had not reached part 1 record 1. Call write_documentation again with the same "
            + "arguments to carry on: the records stepped are kept for this session, and the stepping session of "
            + "the stream it stopped in is kept, so Stroom's capture of it carries on from where it got to.";

    private final TranslationWorld world = new TranslationWorld();
    private final PipelineStepping stepping = Mockito.mock(PipelineStepping.class);
    private final StreamSummaries streamSummaries = Mockito.mock(StreamSummaries.class);
    private final PipelineShapes pipelineShapes = Mockito.mock(PipelineShapes.class);
    private final GeneratedDrift drift = Mockito.mock(GeneratedDrift.class);
    private final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
    private final IndexValues indexValues = Mockito.mock(IndexValues.class);
    private final FieldMappingSections sections = new FieldMappingSections(stepping,
            Mockito.mock(DraftCefMappingTool.class), pipelineShapes, world.eventVersions,
            drift, world.streamReader, streamSummaries, indexValues,
            Mockito.mock(ReferenceEvaluation.class), () -> documentAccess,
            new SteppedSamples(stepping, world.world.guard(), () -> documentAccess));
    private final PipelineDoc pipeline = PipelineDoc.builder().uuid("p").name("ACME-Events").build();

    @Test
    void aFieldMappingWithNoSampledEventsIsNotWrittenAndSaysWhy() {
        // A section of "(not in the sample)" was written, given an Events stream where the raw input belongs.
        Mockito.when(world.streamReader.meta(873L)).thenReturn(Meta.builder().id(873L).feedName("ACME")
                .typeName("Events").build());
        final SteppedPipeline loaded = Mockito.mock(SteppedPipeline.class);
        Mockito.when(loaded.name()).thenReturn("ACME-Events");
        Mockito.when(stepping.load("p")).thenReturn(loaded);
        Mockito.when(stepping.outputs(any(), any(), any(), anyString(), any(), anyInt()))
                .thenReturn(new PipelineStepping.Outputs(Map.of("873:0", "<Events xmlns=\"event-logging:3\"/>"),
                        false));
        final SteppingWalks.Walk walk = Mockito.mock(SteppingWalks.Walk.class);
        final SteppingResult first = Mockito.mock(SteppingResult.class);
        Mockito.when(first.isFoundRecord()).thenReturn(true);
        Mockito.when(walk.first()).thenReturn(first);
        Mockito.when(stepping.open(any(), anyLong(), any())).thenReturn(walk);
        final KeptMappings.KeptXslt kept = kept("translation", Map.of("mapping", TranslationWorld.mapping()));

        assertThatThrownBy(() -> sections.fieldMappingSection(BuildToolCalls.context(), "b", pipeline, kept,
                List.of(873L), FieldDocs.BY_EVENT_TYPE, new Descriptions()))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("no events (1 records stepped). stream 873 (ACME, Events): its records "
                                      + "produced no Event. An events pipeline's stream_ids are its raw sample "
                                      + "streams");

        // An index plan's Events streams with nothing in them are refused the same way.
        Mockito.when(streamSummaries.summariseEvents(List.of(873L), FieldMappingSections.RECORDS))
                .thenReturn(Map.of("path_population", Map.of()));
        final KeptMappings.KeptXslt plan = kept("index", plan("lucene", "acme", "EventTime"));

        assertThatThrownBy(() -> sections.fieldMappingSection(BuildToolCalls.context(), "b", pipeline, plan,
                List.of(873L), FieldDocs.BY_EVENT_TYPE, new Descriptions()))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("streams ['873 (ACME, Events)'] hold no events");
    }

    @Test
    void aTemplatesDecorationStepIsDocumentedWithItsLookupsAndThePathsItAdds() {
        // The documentation must say a template's decoration step runs after the translation, or the paths it adds are
        // documented nowhere.
        final DocRef decorator = new DocRef(XsltDoc.TYPE, "dec", "Site Decoration");
        final DocRef template = new DocRef(PipelineDoc.TYPE, "tpl", "Event Data (Decorated)");
        final SteppedPipeline loaded = decorated(new MergedPipeline.TranslationDoc("decorationFilter", "XSLTFilter",
                decorator, template.getName(), true), template);
        Mockito.when(documentAccess.findDocRef("dec")).thenReturn(Optional.of(decorator));
        Mockito.when(documentAccess.findDocRef("tpl")).thenReturn(Optional.of(template));
        final String read = events("<TypeId>login</TypeId><Authenticate/>");
        final String written = read.replace("<System>", "<Device><Location><Site>Paris</Site></Location></Device>"
                                                         + "<System>")
                .replace("<Authenticate/>", "<Authenticate/><Data Name=\"person\" Value=\"p-1\"/>");
        Mockito.when(stepping.outputs(any(), any(), any(), eq("decorationFilter"), any(), anyInt()))
                .thenReturn(new PipelineStepping.Outputs(Map.of("5:0", written), Map.of("5:0", read), false));
        final XsltLookupsTool lookups = Mockito.mock(XsltLookupsTool.class);
        Mockito.when(lookups.mapsLookedUp(any(), eq(decorator), any())).thenReturn(List.of(
                "'USER_TO_PERSON' (resolved), written by feed 'HR-REF' via 'Reference Loader'"));
        sections.setXsltLookups(lookups);

        final Optional<String> section = sections.decorationSection(BuildToolCalls.context(), "b", pipeline,
                List.of(5L));

        assertThat(section).hasValueSatisfying(text -> assertThat(text)
                .contains("[Site Decoration](?action=open-doc&docType=XSLT&docUuid=dec) (element `decorationFilter`), "
                          + "inherited from template [Event Data (Decorated)](?action=open-doc&docType=Pipeline"
                          + "&docUuid=tpl): the template's")
                .contains("- Lookups: map 'USER_TO_PERSON' (resolved), written by feed 'HR-REF' via 'Reference "
                          + "Loader'")
                .contains("- Events paths it adds: `EventDetail/Data[@Name='person']/@Value`, "
                          + "`EventSource/Device/Location/Site` (from the 1 record(s) stepped)")
                .doesNotContain("TimeCreated"));
    }

    @Test
    void aDecorationSteppingTheCallsTimeCutShortIsSaidAndKeptForTheResult() {
        final DocRef decorator = new DocRef(XsltDoc.TYPE, "dec", "Site Decoration");
        final DocRef template = new DocRef(PipelineDoc.TYPE, "tpl", "Event Data (Decorated)");
        decorated(new MergedPipeline.TranslationDoc("decorationFilter", "XSLTFilter", decorator, template.getName(),
                true), template);
        final String read = events("<TypeId>login</TypeId><Authenticate/>");
        Mockito.when(stepping.outputs(any(), any(), any(), eq("decorationFilter"), any(), anyInt()))
                .thenReturn(new PipelineStepping.Outputs(Map.of("5:0", read), Map.of("5:0", read), true));
        final ToolCallContext context = BuildToolCalls.context();

        assertThat(sections.decorationSection(context, "b", pipeline, List.of(5L)))
                .hasValueSatisfying(text -> assertThat(text).contains("none in the 1 record(s) stepped; stepping "
                                                                      + "stopped at this session's time limit for "
                                                                      + "a call"));
        assertThat(sections.takeCuts(context)).hasSize(1);
    }

    @Test
    void aDecorationStepThatAddsNothingOrThePipelinesOwnIsSaidSoOrLeftOut() {
        final DocRef decorator = new DocRef(XsltDoc.TYPE, "dec", "Site Decoration");
        final DocRef template = new DocRef(PipelineDoc.TYPE, "tpl", "Event Data (Decorated)");
        decorated(new MergedPipeline.TranslationDoc("decorationFilter", "XSLTFilter", decorator, template.getName(),
                true), template);
        final String read = events("<TypeId>login</TypeId><Authenticate/>");
        Mockito.when(stepping.outputs(any(), any(), any(), eq("decorationFilter"), any(), anyInt()))
                .thenReturn(new PipelineStepping.Outputs(Map.of("5:0", read), Map.of("5:0", read), false));

        // Documents the user can't find are named, not linked; with no lookups analysis, the lookups go unread.
        assertThat(sections.decorationSection(BuildToolCalls.context(), "b", pipeline, List.of(5L)))
                .hasValueSatisfying(text -> assertThat(text)
                        .contains("'Site Decoration' (element `decorationFilter`), inherited from template "
                                  + "'Event Data (Decorated)'")
                        .contains("- Lookups: not read")
                        .contains("- Events paths it adds: none in the 1 record(s) stepped"));

        // The pipeline's own step after its translation is its own to document, and no step at all is no section.
        decorated(new MergedPipeline.TranslationDoc("decorationFilter", "XSLTFilter", decorator, "ACME-Events",
                false), template);
        assertThat(sections.decorationSection(BuildToolCalls.context(), "b", pipeline, List.of(5L))).isEmpty();
        Mockito.when(stepping.load("p").xsltsAfterOutput()).thenReturn(List.of());
        assertThat(sections.decorationSection(BuildToolCalls.context(), "b", pipeline, List.of(5L))).isEmpty();
    }

    @Test
    void aHandWrittenPipelinesTranslationIsDocumentedNotThePreProcessorBeforeIt() {
        final MergedPipeline merged = Mockito.mock(MergedPipeline.class);
        final DocRef pre = new DocRef(XsltDoc.TYPE, "pre", "ACME-Unpack");
        final DocRef xslt = new DocRef(XsltDoc.TYPE, "x", "ACME-Events");
        Mockito.when(merged.translationDocs(Mockito.any())).thenReturn(List.of(
                new MergedPipeline.TranslationDoc("preFilter", "XSLTFilter", pre, "p", false),
                new MergedPipeline.TranslationDoc("translationFilter", "XSLTFilter", xslt, "p", false)));
        Mockito.when(merged.chain()).thenReturn(List.of("dsParser", "preFilter", "translationFilter"));
        Mockito.when(merged.elements()).thenReturn(Map.of("dsParser", "DSParser", "preFilter", "XSLTFilter",
                "translationFilter", "XSLTFilter"));
        Mockito.when(merged.pipeline()).thenReturn(new DocRef(PipelineDoc.TYPE, "p"));
        Mockito.when(pipelineShapes.merged("p")).thenReturn(merged);
        Mockito.when(documentAccess.read(pre, XsltDoc.class)).thenReturn(Optional.of(XsltDoc.builder().uuid("pre")
                .name("ACME-Unpack").data("<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" "
                                          + "xpath-default-namespace=\"records:2\" xmlns=\"records:2\" "
                                          + "version=\"3.0\"><records/></xsl:stylesheet>").build()));
        Mockito.when(documentAccess.read(xslt, XsltDoc.class)).thenReturn(Optional.of(XsltDoc.builder().uuid("x")
                .name("ACME-Events").data("<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" "
                                          + "xpath-default-namespace=\"records:2\" xmlns=\"event-logging:3\" "
                                          + "version=\"3.0\"><Events/></xsl:stylesheet>").build()));
        final HeldSchemas heldSchemas = Mockito.mock(HeldSchemas.class);
        Mockito.when(heldSchemas.forks()).thenReturn(List.of());
        sections.setXsltStages(new XsltStages(documentAccess, heldSchemas, Mockito.mock(SteppingWalks.class)));
        final SteppedPipeline loaded = Mockito.mock(SteppedPipeline.class);
        Mockito.when(stepping.load("p")).thenReturn(loaded);
        Mockito.when(stepping.outputs(any(), any(), any(), anyString(), any(), anyInt()))
                .thenReturn(new PipelineStepping.Outputs(Map.of(
                        "5:0", events("<TypeId>login</TypeId><Authenticate><Action>Logon</Action></Authenticate>")),
                        false));

        final String section = sections.writtenEventsSection(BuildToolCalls.context(), "b", "p", List.of(5L),
                FieldDocs.BY_EVENT_TYPE, new Descriptions());

        assertThat(section).contains("#### login");
        // Stepped at the translation, its Events read there: never at the pre-processor, which writes records.
        Mockito.verify(stepping).outputs(any(), any(), eq(List.of(5L)), eq("translationFilter"), eq(null),
                anyInt());
    }

    @Test
    void anXsltWrittenByHandIsDocumentedByTheEventTypesItWrites() {
        // The agent's own section for an XSLT written by hand must still list each event type's fields.
        final MergedPipeline merged = Mockito.mock(MergedPipeline.class);
        final DocRef xslt = new DocRef(XsltDoc.TYPE, "x", "ACME-Events");
        Mockito.when(merged.translationDocs("p")).thenReturn(List.of(new MergedPipeline.TranslationDoc(
                "translationFilter", "XSLTFilter", xslt, "p", false)));
        Mockito.when(pipelineShapes.merged("p")).thenReturn(merged);
        Mockito.when(documentAccess.read(xslt, XsltDoc.class)).thenReturn(Optional.of(XsltDoc.builder().uuid("x")
                .name("ACME-Events").data("<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" "
                                          + "xmlns=\"event-logging:3\" version=\"3.0\"/>").build()));
        final SteppedPipeline loaded = Mockito.mock(SteppedPipeline.class);
        Mockito.when(stepping.load("p")).thenReturn(loaded);
        Mockito.when(stepping.outputs(any(), any(), any(), anyString(), any(), anyInt()))
                .thenReturn(new PipelineStepping.Outputs(Map.of(
                        "5:0", events("<TypeId>login</TypeId><Authenticate><Action>Logon</Action></Authenticate>"),
                        "5:1", events("<TypeId>file-read</TypeId><View><Document><File><Path>/etc/hosts</Path>"
                                      + "</File></Document></View>")), false));

        final String section = sections.writtenEventsSection(BuildToolCalls.context(), "b", "p", List.of(5L),
                FieldDocs.BY_EVENT_TYPE, new Descriptions());

        assertThat(section).startsWith("Counts are of 2 sample records (2 of stream 5).")
                .contains("### Common fields", "`EventTime/TimeCreated`", "#### login", "#### file-read",
                        "`EventDetail/Authenticate/Action`", "`/etc/hosts`");
        // Stepped with the XSLT as saved, not code of the tool's own.
        Mockito.verify(stepping).outputs(any(), any(), eq(List.of(5L)), eq("translationFilter"), eq(null),
                anyInt());
    }

    @Test
    void anXsltRewrittenByHandIsDocumentedByEventTypeNotByRulesThatNoLongerWriteIt() {
        // Most of its events no longer the mapping's (each record now gives two events where the mapping gave one):
        // the mapping's rules would document what it no longer writes.
        final KeptMappings.KeptXslt kept = kept("translation", Map.of("mapping", TranslationWorld.mapping()));
        Mockito.when(drift.drift(kept)).thenReturn(Optional.of("its XSLT was saved as written by hand"));
        final SteppedPipeline loaded = Mockito.mock(SteppedPipeline.class);
        Mockito.when(stepping.load("p")).thenReturn(loaded);
        final String marked = "<Events xmlns=\"event-logging:3\"><Event><?stroom-mcp-rule login?><EventTime>"
                              + "<TimeCreated>2026-11-04T01:00:00.000Z</TimeCreated></EventTime></Event></Events>";
        final String running = events("<TypeId>logon</TypeId><Authenticate><Action>Logon</Action></Authenticate>")
                .replace("</Events>", "")
                               + events("<TypeId>logoff</TypeId><Authenticate><Action>Logoff</Action>"
                                        + "</Authenticate>").replaceFirst("^<Events[^>]*>", "");
        Mockito.when(stepping.outputs(any(), any(), any(), anyString(), Mockito.isNotNull(), anyInt()))
                .thenReturn(new PipelineStepping.Outputs(Map.of("5:0", marked), false));
        Mockito.when(stepping.outputs(any(), any(), any(), anyString(), Mockito.isNull(), anyInt()))
                .thenReturn(new PipelineStepping.Outputs(Map.of("5:0", running), false));

        final String section = sections.fieldMappingSection(BuildToolCalls.context(), "b", pipeline, kept,
                List.of(5L), FieldDocs.BY_EVENT_TYPE, new Descriptions());

        assertThat(section).contains("The XSLT was written by hand", "#### logon, logoff",
                        "`Logon`", "`Logoff`")
                .contains("Note: Its XSLT was saved as written by hand.");
    }

    @Test
    void aTranslationSectionSaysWhichRecordsWereSteppedAndWhatTheCallsTimeCutShort() {
        // The section says what was stepped, and records the call's time didn't reach are said, not silently missing.
        final SteppedSamples samples = Mockito.mock(SteppedSamples.class);
        final FieldMappingSections surveyed = new FieldMappingSections(stepping,
                Mockito.mock(DraftCefMappingTool.class), pipelineShapes, world.eventVersions, drift,
                world.streamReader, streamSummaries, indexValues, Mockito.mock(ReferenceEvaluation.class),
                () -> documentAccess, samples);
        Mockito.when(stepping.load("p")).thenReturn(Mockito.mock(SteppedPipeline.class));
        final String marked = "<Events xmlns=\"event-logging:3\"><Event><?stroom-mcp-rule login?><EventTime>"
                              + "<TimeCreated>2026-11-04T01:00:00.000Z</TimeCreated></EventTime></Event></Events>";
        final SteppedSamples.Sample cut = new SteppedSamples.Sample(new PipelineStepping.Outputs(Map.of("5:0",
                marked), Map.of(), true), "Stepped records chosen from the build's survey: 4 records.\n\n", List.of(),
                3, true, false, 4, false);
        Mockito.when(samples.stepped(any(), any(), any(), anyString(), any(), anyInt(), any(), any()))
                .thenReturn(cut);
        final KeptMappings.KeptXslt kept = kept("translation", Map.of("mapping", TranslationWorld.mapping()));
        final ToolCallContext context = BuildToolCalls.context();

        final String section = surveyed.fieldMappingSection(context, "b", pipeline, kept, List.of(5L),
                FieldDocs.BY_EVENT_TYPE, new Descriptions());

        assertThat(section).startsWith("Stepped records chosen from the build's survey: 4 records.\n\nCounts are of")
                .contains("Note: Stepping stopped at this session's time limit for a call: 3 of the 4 records "
                          + "chosen were not stepped");
        // Said once in the call's result.
        assertThat(surveyed.takeCuts(context)).containsExactly(cut);
        assertThat(surveyed.takeCuts(context)).isEmpty();
    }

    @Test
    void whyNoEventsCameIsSteppedWithinTheTimeLimit() {
        // Before, each stream was stepped again to say why, whatever time the call had left.
        Mockito.when(world.streamReader.meta(anyLong())).thenAnswer(invocation -> Meta.builder()
                .id(invocation.<Long>getArgument(0)).feedName("ACME").typeName("Raw Events").build());
        final SteppedPipeline loaded = Mockito.mock(SteppedPipeline.class);
        Mockito.when(stepping.load("p")).thenReturn(loaded);
        Mockito.when(stepping.outputs(any(), any(), any(), anyString(), any(), anyInt()))
                .thenReturn(new PipelineStepping.Outputs(Map.of("873:0", "<Events xmlns=\"event-logging:3\"/>"),
                        false));
        final SteppingWalks.Walk walk = Mockito.mock(SteppingWalks.Walk.class);
        final SteppingResult first = Mockito.mock(SteppingResult.class);
        Mockito.when(first.isFoundRecord()).thenReturn(true);
        Mockito.when(walk.first()).thenReturn(first).thenThrow(new ToolTimeoutException());
        Mockito.when(stepping.open(any(), anyLong(), any())).thenReturn(walk);
        final KeptMappings.KeptXslt kept = kept("translation", Map.of("mapping", TranslationWorld.mapping()));

        // The second stream's step runs out of time: it and the third are named, not stepped.
        assertThatThrownBy(() -> sections.fieldMappingSection(BuildToolCalls.context(), "b", pipeline, kept,
                List.of(873L, 874L, 875L), FieldDocs.BY_EVENT_TYPE, new Descriptions()))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("stream 873 (ACME, Raw Events): its records produced no Event; streams 874, "
                                      + "875 not stepped: the time for stepping ran out.");
        Mockito.verify(stepping, Mockito.times(2)).open(any(), anyLong(), any());
    }

    @Test
    void aHandWrittenXsltsSteppingCutShortBeforeAnyEventIsRefusedAsCutShortNotAsGivingNoEvents() {
        // The call's time ran out before any record chosen was stepped: refused as "gave no events (0 records
        // stepped)", the streams then stepped again to say why, though nothing said they give no Event.
        final SteppedSamples samples = Mockito.mock(SteppedSamples.class);
        final FieldMappingSections surveyed = new FieldMappingSections(stepping,
                Mockito.mock(DraftCefMappingTool.class), pipelineShapes, world.eventVersions, drift,
                world.streamReader, streamSummaries, indexValues, Mockito.mock(ReferenceEvaluation.class),
                () -> documentAccess, samples);
        final MergedPipeline merged = Mockito.mock(MergedPipeline.class);
        final DocRef xslt = new DocRef(XsltDoc.TYPE, "x", "ACME-Events");
        Mockito.when(merged.translationDocs("p")).thenReturn(List.of(new MergedPipeline.TranslationDoc(
                "translationFilter", "XSLTFilter", xslt, "p", false)));
        Mockito.when(pipelineShapes.merged("p")).thenReturn(merged);
        Mockito.when(documentAccess.read(xslt, XsltDoc.class)).thenReturn(Optional.of(XsltDoc.builder().uuid("x")
                .name("ACME-Events").data("<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" "
                                          + "xmlns=\"event-logging:3\" version=\"3.0\"/>").build()));
        Mockito.when(stepping.load("p")).thenReturn(Mockito.mock(SteppedPipeline.class));
        Mockito.when(samples.stepped(any(), any(), any(), anyString(), any(), anyInt(), any(), any()))
                .thenReturn(cutBeforeAnyRecord());

        assertThatThrownBy(() -> surveyed.writtenEventsSection(BuildToolCalls.context(), "b", "p", List.of(1L, 2L),
                FieldDocs.BY_EVENT_TYPE, new Descriptions()))
                .isInstanceOf(ToolRefusal.class)
                .hasMessage(CUT_BEFORE_ANY_EVENT);
        Mockito.verify(stepping, Mockito.never()).open(any(), anyLong(), any());
    }

    @Test
    void aMappedTranslationsSteppingCutShortBeforeAnyEventIsRefusedAsCutShortNotAsGivingNoEvents() {
        final SteppedSamples samples = Mockito.mock(SteppedSamples.class);
        final FieldMappingSections surveyed = new FieldMappingSections(stepping,
                Mockito.mock(DraftCefMappingTool.class), pipelineShapes, world.eventVersions, drift,
                world.streamReader, streamSummaries, indexValues, Mockito.mock(ReferenceEvaluation.class),
                () -> documentAccess, samples);
        Mockito.when(stepping.load("p")).thenReturn(Mockito.mock(SteppedPipeline.class));
        Mockito.when(samples.stepped(any(), any(), any(), anyString(), any(), anyInt(), any(), any()))
                .thenReturn(cutBeforeAnyRecord());
        final KeptMappings.KeptXslt kept = kept("translation", Map.of("mapping", TranslationWorld.mapping()));

        assertThatThrownBy(() -> surveyed.fieldMappingSection(BuildToolCalls.context(), "b", pipeline, kept,
                List.of(1L, 2L), FieldDocs.BY_EVENT_TYPE, new Descriptions()))
                .isInstanceOf(ToolRefusal.class)
                .hasMessage(CUT_BEFORE_ANY_EVENT);
        Mockito.verify(stepping, Mockito.never()).open(any(), anyLong(), any());
    }

    @Test
    void aSteppingThatRanItsCourseWithNoEventsIsStillRefusedAsGivingNoEvents() {
        // Not cut short: the streams' records stepped gave no Event, so the refusal still says why, stream by stream.
        final SteppedSamples samples = Mockito.mock(SteppedSamples.class);
        final FieldMappingSections surveyed = new FieldMappingSections(stepping,
                Mockito.mock(DraftCefMappingTool.class), pipelineShapes, world.eventVersions, drift,
                world.streamReader, streamSummaries, indexValues, Mockito.mock(ReferenceEvaluation.class),
                () -> documentAccess, samples);
        Mockito.when(world.streamReader.meta(1L)).thenReturn(Meta.builder().id(1L).feedName("ACME")
                .typeName("Raw Events").build());
        Mockito.when(stepping.load("p")).thenReturn(Mockito.mock(SteppedPipeline.class));
        Mockito.when(samples.stepped(any(), any(), any(), anyString(), any(), anyInt(), any(), any()))
                .thenReturn(new SteppedSamples.Sample(new PipelineStepping.Outputs(Map.of("1:0",
                        "<Events xmlns=\"event-logging:3\"/>"), Map.of(), false), null, List.of(), 0, false));
        final SteppingWalks.Walk walk = Mockito.mock(SteppingWalks.Walk.class);
        final SteppingResult first = Mockito.mock(SteppingResult.class);
        Mockito.when(first.isFoundRecord()).thenReturn(true);
        Mockito.when(walk.first()).thenReturn(first);
        Mockito.when(stepping.open(any(), anyLong(), any())).thenReturn(walk);
        final KeptMappings.KeptXslt kept = kept("translation", Map.of("mapping", TranslationWorld.mapping()));

        assertThatThrownBy(() -> surveyed.fieldMappingSection(BuildToolCalls.context(), "b", pipeline, kept,
                List.of(1L), FieldDocs.BY_EVENT_TYPE, new Descriptions()))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("gave no events (1 records stepped). stream 1 (ACME, Raw Events): its records "
                                      + "produced no Event.");
    }

    @Test
    void theIndexSectionNamesTheAgreedElasticsearchTemplate() {
        final Map<String, Object> agreed = Map.of("name", "stroom-door-v1", "index", "stroom-door-v1", "cluster",
                "ES", "component_templates", List.of("stroom-base"), "xslt", "x", "agreed", "2026-10-04T01:00:00Z",
                "dev_tools", "PUT _index_template/stroom-door-v1\n{}");
        final PipelineDoc agreedPipeline = pipeline.copy().description(KeptMapping.withAgreedTemplate("Doors.",
                agreed)).build();
        final KeptMappings.KeptXslt kept = kept("index", plan("elasticsearch", "stroom-door-v1", "@timestamp"));

        final String section = sections.fieldMappingSection(BuildToolCalls.context(), "b", agreedPipeline, kept,
                List.of(), FieldDocs.BY_EVENT_TYPE, new Descriptions());

        assertThat(section).contains("Elasticsearch index template `stroom-door-v1`, agreed with the user "
                                     + "2026-10-04, composed of `stroom-base`.")
                .endsWith(KeptMapping.DOC_MARK.replace("{digest}", BuildChecks.mappingDigest(kept)));
    }

    @Test
    void theIndexSectionCountsTheEventsSteppedAndAsksTheIndexForAFieldTheirDocumentsLack() {
        // A field must not be shown in 2.5% of events with "(none in the sample)" for its values, as it was when the
        // share was of records read spread through the first stream, the values of other records stepped, and only
        // fields in no event were looked up in the index.
        final SteppedPipeline loaded = Mockito.mock(SteppedPipeline.class);
        Mockito.when(loaded.name()).thenReturn("ACME-Index");
        Mockito.when(stepping.load("p")).thenReturn(loaded);
        final Map<String, String> outputs = new LinkedHashMap<>();
        outputs.put("5:0", luceneRecord("alice"));
        outputs.put("5:1", luceneRecord("bob"));
        final Map<String, String> inputs = new LinkedHashMap<>();
        inputs.put("5:0", indexInput("alice", "10.0.0.9"));
        inputs.put("5:1", indexInput("bob", null));
        Mockito.when(stepping.outputs(any(), any(), any(), anyString(), any(), anyInt()))
                .thenReturn(new PipelineStepping.Outputs(outputs, inputs, true));
        Mockito.when(indexValues.examples(any(), any(), any(), eq(List.of("HostIp"))))
                .thenReturn(Map.of("HostIp", List.of("10.0.0.7")));
        final KeptMappings.KeptXslt kept = kept("index", lucenePlan());

        final String section = sections.fieldMappingSection(BuildToolCalls.context(), "b", pipeline, kept,
                List.of(5L, 6L), FieldDocs.COMPACT, new Descriptions());

        // The share is of the Events behind the two documents, not of records read from the streams apart.
        Mockito.verify(streamSummaries, Mockito.never()).summariseEvents(any(), anyInt());
        assertThat(section).contains("| `EventSource/Device/IPAddress` | 50% of events | `10.0.0.7` (from the "
                                     + "index) |",
                        "| `EventSource/User/Id` | 100% of events | `alice`, `bob` |")
                // Stepping stopped at the time limit: said, not passed over.
                .contains(FieldMappingSections.stoppedNote(2));
        assertThat(FieldMappingSections.stoppedNote(2)).isEqualTo("Note: Stepping stopped at this session's time "
                                                                  + "limit for a call, so the shares and values "
                                                                  + "above come from 2 records rather than the usual "
                                                                  + "200.");
    }

    @Test
    void aFieldTheIndexWasNotSearchedForSaysSo() {
        final SteppedPipeline loaded = Mockito.mock(SteppedPipeline.class);
        Mockito.when(stepping.load("p")).thenReturn(loaded);
        Mockito.when(stepping.outputs(any(), any(), any(), anyString(), any(), anyInt()))
                .thenReturn(new PipelineStepping.Outputs(Map.of("5:0", luceneRecord("alice")), Map.of("5:0",
                        indexInput("alice", "10.0.0.9")), false));
        // The pipeline writes to no index the user can read.
        Mockito.when(indexValues.examples(any(), any(), any(), any())).thenReturn(null);

        final String section = sections.fieldMappingSection(BuildToolCalls.context(), "b", pipeline,
                kept("index", lucenePlan()), List.of(5L), FieldDocs.COMPACT, new Descriptions());

        assertThat(section).contains("| 100% of events | (none in the 1 document stepped; index not searched) |")
                .doesNotContain("Stepping stopped");
    }

    @Test
    void aTemplateTheUserCommittedThemselvesIsSaidAsTheirs() {
        final PipelineDoc theirs = pipeline.copy().description(KeptMapping.withAgreedTemplate("", Map.of(
                "by_user", true, "agreed", "2026-10-05T09:00:00Z"))).build();

        assertThat(FieldMappingSections.agreedLine(theirs)).isEqualTo("\nElasticsearch index template: the user's "
                                                                       + "own, committed to the cluster (confirmed "
                                                                       + "by them 2026-10-05, not agreed here).\n");
        assertThat(FieldMappingSections.agreedLine(pipeline)).isEmpty();
    }

    @Test
    void anAgreedTemplateMakingADataStreamSaysSoAndGivesItsKeywordLimits() {
        // A data stream's template must not be documented as an index's, its keyword limits unsaid.
        final String request = """
                PUT _index_template/mail-v1
                {"index_patterns": ["mail-v1"], "data_stream": {},
                 "template": {"mappings": {"properties": {
                   "mail": {"properties": {"body": {"type": "keyword", "ignore_above": 8191}}},
                   "size": {"type": "long"}}}}}""";
        final PipelineDoc streamed = pipeline.copy().description(KeptMapping.withAgreedTemplate("", Map.of(
                "name", "mail-v1", "index", "mail-v1", "agreed", "2026-12-04T22:47:20Z", "dev_tools",
                request))).build();
        final PipelineDoc indexed = pipeline.copy().description(KeptMapping.withAgreedTemplate("", Map.of(
                "name", "mail-v1", "index", "mail-v1", "agreed", "2026-12-04T22:47:20Z", "dev_tools",
                request.replace("\"data_stream\": {},", "")))).build();

        assertThat(FieldMappingSections.agreedLine(streamed)).contains("agreed with the user 2026-12-04.",
                "It makes `mail-v1` a data stream");
        assertThat(FieldMappingSections.agreedLine(indexed)).doesNotContain("data stream");
        assertThat(FieldMappingSections.ignoreAbove(streamed)).containsExactly(Map.entry("mail.body", 8191));
        assertThat(FieldMappingSections.ignoreAbove(pipeline)).isEmpty();
        // A request that doesn't parse: nothing said of it.
        final PipelineDoc broken = pipeline.copy().description(KeptMapping.withAgreedTemplate("", Map.of(
                "name", "mail-v1", "agreed", "2026-12-04T22:47:20Z", "dev_tools", "PUT x\n{not json"))).build();
        assertThat(FieldMappingSections.ignoreAbove(broken)).isEmpty();
        assertThat(FieldMappingSections.agreedLine(broken)).doesNotContain("data stream");
    }

    @Test
    void theFieldsTheUserChoseToCutAreSaidInTheirRows() {
        final BuildRecords records = Mockito.mock(BuildRecords.class);
        Mockito.when(records.longValues("b")).thenReturn(Optional.of(Map.of("choice", "cut", "fields",
                List.of("event.Item.Body.Content"), "recorded", "2026-12-04")));
        Mockito.when(records.longValues("whole")).thenReturn(Optional.of(Map.of("choice", "whole", "fields",
                List.of("event.Item.Body.Content"), "limit", 50_000, "recorded", "2026-12-04")));

        assertThat(FieldMappingSections.longValueNotes(records, "b")).containsExactly(Map.entry(
                "event.Item.Body.Content", "Cut to its first 10,000 characters where longer, by the user's choice "
                                           + "for long values."));
        assertThat(FieldMappingSections.longValueNotes(records, "whole")).isEmpty();
        assertThat(FieldMappingSections.longValueNotes(records, "none")).isEmpty();
        assertThat(FieldMappingSections.longValueNotes(null, "b")).isEmpty();
        assertThat(FieldMappingSections.longValueNotes(records, null)).isEmpty();
    }

    // A survey's 10 records, the call's time out before the first was stepped.
    private static SteppedSamples.Sample cutBeforeAnyRecord() {
        return new SteppedSamples.Sample(new PipelineStepping.Outputs(Map.of(), Map.of(), true),
                "Stepped records chosen from the build's survey: 10 records.\n\n",
                List.of(PipelineStepping.notReached(new StepLocation(1L, 1L, 1L), null)), 9, true, true, 10, false);
    }

    // The pipeline p, as stepping loads it: its template chain, and the XSLT after its translation.
    private SteppedPipeline decorated(final MergedPipeline.TranslationDoc after, final DocRef template) {
        final SteppedPipeline loaded = Mockito.mock(SteppedPipeline.class);
        final MergedPipeline merged = Mockito.mock(MergedPipeline.class);
        Mockito.when(merged.templateChain()).thenReturn(List.of(template, new DocRef(PipelineDoc.TYPE, "p",
                "ACME-Events")));
        Mockito.when(loaded.merged()).thenReturn(merged);
        Mockito.when(loaded.name()).thenReturn("ACME-Events");
        Mockito.when(loaded.ref()).thenReturn(new DocRef(PipelineDoc.TYPE, "p", "ACME-Events"));
        Mockito.when(loaded.xsltsAfterOutput()).thenReturn(List.of(after));
        Mockito.when(stepping.load("p")).thenReturn(loaded);
        return loaded;
    }

    private static String events(final String detail) {
        return "<Events xmlns=\"event-logging:3\"><Event><EventTime><TimeCreated>2026-11-04T01:00:00.000Z"
               + "</TimeCreated></EventTime><EventSource><System><Name>ACME</Name></System></EventSource>"
               + "<EventDetail>" + detail + "</EventDetail></Event></Events>";
    }

    // The Event an indexing XSLT gets for a record: the user's id, and the device's IP if given.
    private static String indexInput(final String user, final String ip) {
        return "<Events xmlns=\"event-logging:3\"><Event><EventTime><TimeCreated>2026-11-04T01:00:00.000Z"
               + "</TimeCreated></EventTime><EventSource>" + (ip == null
                ? ""
                : "<Device><IPAddress>" + ip + "</IPAddress></Device>") + "<User><Id>" + user + "</Id></User>"
               + "</EventSource><EventDetail><TypeId>login</TypeId></EventDetail></Event></Events>";
    }

    // A Lucene document of the user's id alone (an indexing XSLT that leaves the host's IP out).
    private static String luceneRecord(final String user) {
        return "<records xmlns=\"records:2\"><record><data name=\"UserId\" value=\"" + user + "\"/></record>"
               + "</records>";
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> lucenePlan() {
        return JsonUtil.readValue("{\"backend\": \"lucene\", \"index_name\": \"acme\", \"time_field\": "
                                  + "\"EventTime\", \"fields\": [{\"name\": \"UserId\", \"type\": \"keyword\", "
                                  + "\"source\": \"EventSource/User/Id\"}, {\"name\": \"HostIp\", \"type\": "
                                  + "\"keyword\", \"source\": \"EventSource/Device/IPAddress\"}]}", Map.class);
    }

    private static KeptMappings.KeptXslt kept(final String kind, final Map<String, Object> payload) {
        return new KeptMappings.KeptXslt(new KeptMapping.Kept(kind, payload), "xsltFilter",
                XsltDoc.builder().uuid("x").name("ACME").data("").build());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> plan(final String backend, final String index, final String time) {
        return JsonUtil.readValue("{\"backend\": \"" + backend + "\", \"index_name\": \"" + index + "\", "
                                  + "\"time_field\": \"" + time + "\", \"fields\": [{\"name\": \"User.Id\", "
                                  + "\"type\": \"keyword\", \"source\": \"EventSource/User/Id\"}]}", Map.class);
    }

    @Test
    void aGroupsCountsSayHowManyRecordsItTranslatedTheRestPassedOver() {
        // "206 sample records", "84 events" and the agent's "1,207 records" in one doc must not appear with nothing
        // saying the 206 held other source types' records the group passes over.
        final Map<String, String> outputs = new LinkedHashMap<>();
        final String event = "<Events xmlns=\"event-logging:3\"><Event><EventDetail><TypeId>x</TypeId>"
                             + "</EventDetail></Event></Events>";
        final String none = "<Events xmlns=\"event-logging:3\"/>";
        outputs.put("73274:0", event);
        outputs.put("73274:1", none);
        outputs.put("73275:0", event);
        final TranslationMapping group = TranslationMapping.fromJson(JsonUtil.readValue("""
                {"input": "json", "common": [{"path": "EventTime/TimeCreated", "field": "t"}],
                 "events": [{"name": "x", "fields": [{"path": "EventDetail/TypeId", "value": "x"},
                  {"path": "EventDetail/View/Data", "data_name": "a", "field": "a"}]}]}""", Map.class));

        assertThat(FieldMappingSections.countsLine(outputs, group)).isEqualTo("Counts are of 3 sample records (2 of "
                + "stream 73274, 1 of stream 73275), 2 of them translated by this group (the rest are of source types "
                + "it passes over).\n\n");
        // Not a group's pipeline, or every record translated: as before.
        assertThat(FieldMappingSections.countsLine(outputs, null)).isEqualTo("Counts are of 3 sample records (2 of "
                + "stream 73274, 1 of stream 73275).\n\n");
        outputs.remove("73274:1");
        assertThat(FieldMappingSections.countsLine(outputs, group)).isEqualTo("Counts are of 2 sample records (1 of "
                + "stream 73274, 1 of stream 73275).\n\n");
    }

    @Test
    void aGroupsCountsAreOfItsOwnRecordsAndSayThoseOfOtherSourceTypesSteppedPast() {
        // "Counts are of 232 sample records (128 of stream 5, 104 of stream 6), 4 of them translated by this group" is
        // wrong when the group's records are in the streams' later parts. Its own are stepped, those passed over on the
        // way left out, and said.
        final Map<String, String> outputs = new LinkedHashMap<>();
        final String event = "<Events xmlns=\"event-logging:3\"><Event><EventDetail><TypeId>x</TypeId>"
                             + "</EventDetail></Event></Events>";
        outputs.put("5:2:0", event);
        outputs.put("6:2:0", event);
        final TranslationMapping group = TranslationMapping.fromJson(JsonUtil.readValue("""
                {"input": "json", "common": [{"path": "EventTime/TimeCreated", "field": "t"}],
                 "events": [{"name": "x", "fields": [{"path": "EventDetail/TypeId", "value": "x"}]}]}""", Map.class));

        assertThat(FieldMappingSections.countsLine(outputs, group, 460)).isEqualTo("Counts are of 2 of the group's "
                + "sample records (1 of stream 5, 1 of stream 6); 460 records of other source types, which it passes "
                + "over, were stepped past and left out.\n\n");
    }

    @Test
    void aBuildOfSeveralFeedsSaysWhichFeedsStreamsWereStepped() {
        // With many feeds, the documentation must name each feed, and which feeds' streams were stepped.
        final Map<String, String> outputs = new LinkedHashMap<>();
        outputs.put("10:0", "<Events/>");
        outputs.put("10:1", "<Events/>");
        outputs.put("11:0", "<Events/>");
        final Map<String, String> feedOf = Map.of("10", "ACME-A", "11", "acme-b");

        assertThat(FieldMappingSections.feedsLine(outputs, feedOf, List.of("ACME-A", "ACME-B", "ACME-C")))
                .isEqualTo("Feeds: ACME-A, ACME-B, ACME-C. Stepped over the streams of ACME-A (1 stream, 2 records), "
                           + "acme-b (1 stream, 1 records); none of ACME-C's streams were stepped, so what they hold "
                           + "alone is not seen here.\n\n");
        // One feed: nothing said, as before.
        assertThat(FieldMappingSections.feedsLine(outputs, Map.of("10", "ACME", "11", "ACME"), List.of("ACME")))
                .isEmpty();
        // Records from two feeds with no build: both named.
        assertThat(FieldMappingSections.feedsLine(outputs, Map.of("10", "A"), List.of())).startsWith(
                "Feeds: A, a feed not known.");
    }
}
