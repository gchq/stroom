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

import stroom.ai.impl.tools.streams.StreamReader;
import stroom.docref.DocRef;
import stroom.docstore.api.DocFinder;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaRow;
import stroom.meta.shared.Status;
import stroom.pipeline.factory.ElementRegistry;
import stroom.pipeline.factory.ElementRegistryFactory;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.TextConverterDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.pipeline.shared.data.PipelineElementType;
import stroom.pipeline.shared.data.PipelinePropertyType;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;

/// Whether Events show what their pipeline's code writes now: made after the latest save of the pipeline, its own
/// XSLTs and text converters, and the XSLTs those import.
class TestEventsFreshness {

    private static final DocRef XSLT = new DocRef(XsltDoc.TYPE, "x", "ACME-Translation");
    private static final DocRef CONVERTER = new DocRef(TextConverterDoc.TYPE, "tc", "ACME-CSV");
    private static final String COMMON = "ACME - Common";
    private static final String CODE = "<xsl:stylesheet><xsl:template match=\"/\"><Events/></xsl:template>"
                                       + "</xsl:stylesheet>";

    private final BuildWorld world = new BuildWorld();
    private final StreamReader streamReader = Mockito.mock(StreamReader.class);
    private final DocFinder docFinder = Mockito.mock(DocFinder.class);
    private final EventsFreshness freshness = new EventsFreshness(world.pipelineShapes, world.documentAccess,
            () -> docFinder, world::guard, () -> streamReader, world::records);

    @Test
    void theLastCodeChangeIsTheLatestSaveOfAnyDocumentThePipelineRuns() {
        eventsPipeline(1_000L, 2_000L, 3_000L, 0L);

        assertThat(freshness.codeChange("ev").atMs()).isEqualTo(3_000L);
        assertThat(freshness.codeChange("ev").what()).isEqualTo("TextConverter 'ACME-CSV'");
    }

    @Test
    void aSaveOfAnImportedXsltIsAChangeOfThePipelinesCode() {
        // The XSLT pulls in the group's common module: a change there changes what the pipeline writes.
        eventsPipeline(1_000L, 2_000L, 2_000L, 9_000L);

        assertThat(freshness.codeChange("ev").atMs()).isEqualTo(9_000L);
        assertThat(freshness.codeChange("ev").what()).isEqualTo("imported XSLT '" + COMMON + "'");
        // Without the import closure (the plan's facts in tests), only the pipeline's own documents count.
        assertThat(EventsFreshness.ofOwnDocuments(world.pipelineShapes, world.documentAccess).codeChange("ev")
                .atMs()).isEqualTo(2_000L);
    }

    @Test
    void eventsMadeBeforeTheLastChangeAreOldAndSayTheReprocessToRun() {
        eventsPipeline(1_000L, 2_000L, 3_000L, 0L);
        events(41L, 7L, "ev", 2_500L);
        events(42L, 8L, "ev", 3_000L);

        final List<EventsFreshness.Old> old = freshness.old(List.of(41L, 42L));

        // Made at the change: current. Made before it: old.
        assertThat(old).extracting(EventsFreshness.Old::stream).containsExactly(41L);
        assertThat(freshness.said(old, "check_events over the new Events streams")).hasValueSatisfying(said ->
                assertThat(said)
                        .contains("Events stream(s) [41] of pipeline 'ACME-Events' were made before its code last "
                                  + "changed (TextConverter 'ACME-CSV' saved 1970-01-01T00:00:03Z)")
                        .contains("reprocess_streams pipeline_uuid=ev stream_ids=[7]")
                        .endsWith("then check_events over the new Events streams."));
        assertThat(freshness.oldSaid(List.of(42L), "x")).isEmpty();
    }

    @Test
    void aSaveThatChangesNoCodeLeavesTheEventsCurrent() {
        // Asked for by the coordinator (2026-12-01): an XSLT's description (its version history, a source notes
        // link) or its version history comment written after processing is no change of the code it runs.
        eventsPipeline(1_000L, 2_000L, 1_500L, 0L);
        // Dated when processed (create_processor_filter, reprocess_streams): the code as it is, first seen now.
        assertThat(freshness.recordCodeChange("ev").atMs()).isEqualTo(2_000L);
        events(41L, 7L, "ev", 2_500L);

        world.docs.put("x", ((XsltDoc) world.docs.get("x")).copy().description("Linked to the source notes")
                .updateTimeMs(9_000L).build());
        world.docs.put("x", ((XsltDoc) world.docs.get("x")).copy().data("<!-- stroom-mcp version history\n| v2 |\n"
                                                                         + "end of version history -->\n"
                                                                         + ((XsltDoc) world.docs.get("x")).getData())
                .updateTimeMs(9_500L).build());

        assertThat(freshness.codeChange("ev").atMs()).isEqualTo(2_000L);
        assertThat(freshness.old(List.of(41L))).isEmpty();

        // A change of its code: the Events are old.
        world.docs.put("tc", ((TextConverterDoc) world.docs.get("tc")).copy().data("<dataSplitter/>")
                .updateTimeMs(10_000L).build());
        assertThat(freshness.codeChange("ev").atMs()).isEqualTo(10_000L);
        assertThat(freshness.old(List.of(41L))).extracting(EventsFreshness.Old::stream).containsExactly(41L);
    }

    @Test
    void readingOnlyOldEventsLeavesTheBuildRecordAsItIs() {
        // Seen in lane 9's review: build_status and check_events wrote code_since into the build record whenever
        // they first saw new code. Code that made no Events read is recorded only by the processing calls
        // (create_processor_filter, reprocess_streams).
        eventsPipeline(1_000L, 2_000L, 1_500L, 0L);
        events(42L, 8L, "ev", 1_000L);
        final String before = recordText();

        assertThat(freshness.codeChange("ev").atMs()).isEqualTo(2_000L);
        assertThat(freshness.old(List.of(42L))).extracting(EventsFreshness.Old::stream).containsExactly(42L);
        assertThat(freshness.oldSaid(List.of(42L), "x")).isPresent();
        assertThat(freshness.codeDigest("ev")).isPresent();

        assertThat(recordText()).isEqualTo(before);
        assertThat(world.records().entry("acme-v1", "ev")).doesNotContainKey(EventsFreshness.CODE_SINCE);

        // Processing records it: the code as it is, dated by its latest save.
        assertThat(freshness.recordCodeChange("ev").atMs()).isEqualTo(2_000L);
        assertThat(world.records().entry("acme-v1", "ev").get(EventsFreshness.CODE_SINCE)).asString()
                .contains("at=2000");
        // Read again: the record's date is used, and the record left as it is.
        final String recorded = recordText();
        world.docs.put("x", ((XsltDoc) world.docs.get("x")).copy().description("Linked to the source notes")
                .updateTimeMs(9_000L).build());
        assertThat(freshness.codeChange("ev").atMs()).isEqualTo(2_000L);
        assertThat(recordText()).isEqualTo(recorded);
        // A pipeline outside a build, or one that can't be read, records nothing.
        assertThat(freshness.recordCodeChange("missing")).isEqualTo(EventsFreshness.CodeChange.NONE);
        assertThat(recordText()).isEqualTo(recorded);
    }

    @Test
    void codeChangedSinceItWasProcessedIsDatedByItsLatestSaveUntilProcessedAgain() {
        eventsPipeline(1_000L, 2_000L, 1_500L, 0L);
        freshness.recordCodeChange("ev");
        events(41L, 7L, "ev", 2_500L);
        // The code changes after processing: read paths date it by the save, recording nothing.
        world.docs.put("tc", ((TextConverterDoc) world.docs.get("tc")).copy().data("<dataSplitter/>")
                .updateTimeMs(10_000L).build());
        final String before = recordText();

        assertThat(freshness.codeChange("ev").atMs()).isEqualTo(10_000L);
        assertThat(freshness.old(List.of(41L))).extracting(EventsFreshness.Old::stream).containsExactly(41L);
        assertThat(recordText()).isEqualTo(before);

        // Processed again: Events made since are current, and stay so after a save that changes no code.
        assertThat(freshness.recordCodeChange("ev").atMs()).isEqualTo(10_000L);
        events(43L, 7L, "ev", 11_000L);
        world.docs.put("x", ((XsltDoc) world.docs.get("x")).copy().description("v2 documented")
                .updateTimeMs(12_000L).build());
        assertThat(freshness.old(List.of(41L, 43L))).extracting(EventsFreshness.Old::stream).containsExactly(41L);
    }

    @Test
    void theBuildsFactsNoteTheCodeThatMadeTheirCurrentEvents() {
        // build_status reads the plan's facts: the build's current Events, dated by EventsFreshness. Events made
        // since the code's latest save were made by it as it is now, so it is noted: an identical re-save then
        // leaves them current.
        eventsPipeline(1_000L, 2_000L, 1_500L, 0L);
        Mockito.when(streamReader.meta(7L)).thenReturn(Meta.builder().id(7L).typeName("Raw Events")
                .status(Status.UNLOCKED).build());
        Mockito.when(streamReader.find(Mockito.any(), Mockito.anyInt(), Mockito.anyBoolean()))
                .thenReturn(new ResultPage<>(List.of(new MetaRow(Meta.builder().id(41L).feedName("ACME-TEST")
                        .typeName("Events").status(Status.UNLOCKED).parentDataId(7L).pipelineUuid("ev")
                        .createMs(2_500L).build(), null, Map.of()))));
        final StroomBuildFacts facts = new StroomBuildFacts(null, null, world.documentAccess, streamReader,
                world.pipelineShapes, null, null, null, null, null, null, null, null);
        facts.setFreshness(freshness);
        final String before = recordText();

        assertThat(world.records().entry("acme-v1", "ev")).doesNotContainKey(EventsFreshness.CODE_SINCE);

        assertThat(facts.eventsStreams(Map.of("name", "ACME-TEST"), List.of("ev")).current()).containsExactly(41L);

        assertThat(recordText()).isNotEqualTo(before);
        assertThat(world.records().entry("acme-v1", "ev").get(EventsFreshness.CODE_SINCE)).asString()
                .contains("at=2000");
        world.docs.put("x", ((XsltDoc) world.docs.get("x")).copy().updateTimeMs(9_000L).build());
        assertThat(facts.eventsStreams(Map.of("name", "ACME-TEST"), List.of("ev")).current()).containsExactly(41L);
    }

    @Test
    void aChangeOfTheTemplatesDecoratorMakesTheBuildsEventsOld() {
        // The template's decoration XSLT runs after the translation, so a change of it (or of what it imports) changes
        // what the build's pipeline writes, though the pipeline's own documents are as they were.
        final DocRef decorator = new DocRef(XsltDoc.TYPE, "dec", "Site Decoration");
        PipelineLayers.given(world.pipelineService, "ev", PipelineLayers.of(PipelineLayers.layer("tpl")
                        .chain("dsParser", "DSParser", "translationFilter", "XSLTFilter", "decorationFilter",
                                "XSLTFilter")
                        .property("decorationFilter", "xslt", decorator),
                PipelineLayers.layer("ev")
                        .property("dsParser", "textConverter", CONVERTER)
                        .property("translationFilter", "xslt", XSLT)));
        world.inBuild("acme-v1", PipelineDoc.TYPE, "ACME-Events", "ev");
        world.docs.put("ev", PipelineDoc.builder().uuid("ev").name("ACME-Events").updateTimeMs(1_000L).build());
        world.docs.put("x", XsltDoc.builder().uuid("x").name(XSLT.getName()).data("<xsl:stylesheet/>")
                .updateTimeMs(2_000L).build());
        world.docs.put("tc", TextConverterDoc.builder().uuid("tc").name(CONVERTER.getName()).updateTimeMs(1_500L)
                .build());
        final DocRef helpers = new DocRef(XsltDoc.TYPE, "helpers", "Site Helpers");
        Mockito.when(docFinder.findByName(XsltDoc.TYPE, helpers.getName(), false)).thenReturn(List.of(helpers));
        world.docs.put("dec", XsltDoc.builder().uuid("dec").name(decorator.getName())
                .data("<xsl:stylesheet><xsl:import href=\"" + helpers.getName() + "\"/></xsl:stylesheet>")
                .updateTimeMs(500L).build());
        world.docs.put("helpers", XsltDoc.builder().uuid("helpers").name(helpers.getName())
                .data("<xsl:stylesheet/>").updateTimeMs(400L).build());
        assertThat(freshness.recordCodeChange("ev").atMs()).isEqualTo(2_000L);
        events(41L, 7L, "ev", 2_500L);
        assertThat(freshness.old(List.of(41L))).isEmpty();

        // The template's decorator changes: the build's Events are old, named by it.
        world.docs.put("dec", ((XsltDoc) world.docs.get("dec")).copy()
                .data("<xsl:stylesheet><xsl:import href=\"" + helpers.getName() + "\"/><xsl:template name=\"v2\"/>"
                      + "</xsl:stylesheet>")
                .updateTimeMs(9_000L).build());
        assertThat(freshness.codeChange("ev").what()).isEqualTo("XSLT 'Site Decoration'");
        assertThat(freshness.old(List.of(41L))).extracting(EventsFreshness.Old::stream).containsExactly(41L);

        // Processed again, then what the decorator imports changes: old again.
        assertThat(freshness.recordCodeChange("ev").atMs()).isEqualTo(9_000L);
        events(42L, 7L, "ev", 9_500L);
        assertThat(freshness.old(List.of(42L))).isEmpty();
        world.docs.put("helpers", ((XsltDoc) world.docs.get("helpers")).copy()
                .data("<xsl:stylesheet><xsl:template name=\"v2\"/></xsl:stylesheet>")
                .updateTimeMs(10_000L).build());
        assertThat(freshness.codeChange("ev").what()).isEqualTo("imported XSLT 'Site Helpers'");
        assertThat(freshness.old(List.of(42L))).extracting(EventsFreshness.Old::stream).containsExactly(42L);
    }

    @Test
    void aCommentWhitespaceOrDeclarationOnlyChangeOfTheTranslationLeavesTheEventsCurrent() {
        // Seen (Azure onboarding): a comment added to the XSLT after processing made its Events old, and check_events
        // refused them until they were made again.
        translatedAt2500(CODE);

        saveXslt("<?xml version=\"1.1\" encoding=\"UTF-8\"?>\n" + CODE
                .replace("<xsl:template", "\n  <!-- Sign-in events -->\n  <xsl:template")
                .replace("</xsl:stylesheet>", "\n</xsl:stylesheet>\n"), 9_000L);

        assertThat(freshness.codeChange("ev").atMs()).isEqualTo(2_000L);
        assertThat(freshness.old(List.of(41L))).isEmpty();
    }

    @Test
    void aChangeOfWhitespaceThatIsOutputMakesTheEventsOld() {
        // An xsl:text's whitespace is written as it is.
        translatedAt2500(CODE.replace("<Events/>", "<Events><xsl:text> </xsl:text></Events>"));

        saveXslt(CODE.replace("<Events/>", "<Events><xsl:text>  </xsl:text></Events>"), 9_000L);

        assertThat(freshness.old(List.of(41L))).extracting(EventsFreshness.Old::stream).containsExactly(41L);
    }

    @Test
    void aChangeOfWhitespaceInADocumentThatPreservesWhitespaceMakesTheEventsOld() {
        final String preserved = CODE.replace("<Events/>", "<Events xml:space=\"preserve\"><A/> <B/></Events>");
        translatedAt2500(preserved);

        saveXslt(preserved.replace("<A/> <B/>", "<A/>  <B/>"), 9_000L);

        assertThat(freshness.old(List.of(41L))).extracting(EventsFreshness.Old::stream).containsExactly(41L);
    }

    @Test
    void anOutputSettingOfTheWriterLeavesTheEventsCurrentButAParsingSettingMakesThemOld() {
        // Seen (Azure onboarding): any pipeline setting (e.g. a stream appender's roll size) made its Events old.
        freshness.setPropertyTypes(propertyTypes(Map.of(
                "DSParser", PipelineElementType.Category.PARSER,
                "XSLTFilter", PipelineElementType.Category.FILTER,
                "XMLWriter", PipelineElementType.Category.WRITER,
                "StreamAppender", PipelineElementType.Category.DESTINATION)));
        writtenAt2500();

        pipelineLayer(layer -> layer
                .property("xmlWriter", "indentOutput", "true")
                .property("streamAppender", "rollSize", "100M"), 9_000L);
        assertThat(freshness.old(List.of(41L))).isEmpty();

        // A Writer's setting that names a document counts.
        pipelineLayer(layer -> layer
                .property("streamAppender", "rollSize", "100M")
                .property("xmlWriter", "schema", new DocRef("XmlSchema", "s", "Events")), 9_500L);
        assertThat(freshness.old(List.of(41L))).extracting(EventsFreshness.Old::stream).containsExactly(41L);
    }

    @Test
    void aSettingOfAnElementThatTranslatesMakesTheEventsOld() {
        freshness.setPropertyTypes(propertyTypes(Map.of(
                "XSLTFilter", PipelineElementType.Category.FILTER,
                "StreamAppender", PipelineElementType.Category.DESTINATION)));
        writtenAt2500();

        pipelineLayer(layer -> layer.property("translationFilter", "usePool", "false"), 9_000L);

        assertThat(freshness.old(List.of(41L))).extracting(EventsFreshness.Old::stream).containsExactly(41L);
    }

    @Test
    void withoutTheElementTypesEverySettingCounts() {
        writtenAt2500();

        pipelineLayer(layer -> layer.property("streamAppender", "rollSize", "100M"), 9_000L);

        assertThat(freshness.old(List.of(41L))).extracting(EventsFreshness.Old::stream).containsExactly(41L);
    }

    @Test
    void aChangeOfTheSharedCommonModuleMakesTheEventsOld() {
        // Another feed's work adds a template to the group's common module this pipeline imports: what it writes may
        // change, so it counts.
        translatedAt2500(CODE.replace("<xsl:template", "<xsl:import href=\"" + COMMON + "\"/><xsl:template"));
        final DocRef common = new DocRef(XsltDoc.TYPE, "common", COMMON);
        Mockito.when(docFinder.findByName(XsltDoc.TYPE, COMMON, false)).thenReturn(List.of(common));
        world.docs.put("common", XsltDoc.builder().uuid("common").name(COMMON).data("<xsl:stylesheet/>")
                .updateTimeMs(500L).build());
        freshness.recordCodeChange("ev");

        world.docs.put("common", XsltDoc.builder().uuid("common").name(COMMON)
                .data("<xsl:stylesheet><xsl:template name=\"other-feed-only\"/></xsl:stylesheet>")
                .updateTimeMs(9_000L).build());

        assertThat(freshness.old(List.of(41L))).extracting(EventsFreshness.Old::stream).containsExactly(41L);
    }

    @Test
    void eventsMadeSinceTheLatestSaveNoteTheCodeSoAnIdenticalResaveLeavesThemCurrent() {
        // Seen (Azure onboarding): Events made without create_processor_filter or reprocess_streams recording the
        // code (e.g. a filter enabled in Stroom) were dated by the latest save, so an identical re-save made them old.
        eventsPipeline(1_000L, 2_000L, 1_500L, 0L);
        events(41L, 7L, "ev", 2_500L);
        assertThat(world.records().entry("acme-v1", "ev")).doesNotContainKey(EventsFreshness.CODE_SINCE);

        assertThat(freshness.old(List.of(41L))).isEmpty();
        assertThat(world.records().entry("acme-v1", "ev").get(EventsFreshness.CODE_SINCE)).asString()
                .contains("at=2000");

        world.docs.put("x", ((XsltDoc) world.docs.get("x")).copy().updateTimeMs(9_000L).build());
        assertThat(freshness.old(List.of(41L))).isEmpty();
    }

    @Test
    void eventsMadeBeforeTheLatestSaveNoteNothing() {
        // The code saved after them may not be the code that made them.
        eventsPipeline(1_000L, 2_000L, 1_500L, 0L);
        events(41L, 7L, "ev", 1_800L);

        assertThat(freshness.old(List.of(41L))).extracting(EventsFreshness.Old::stream).containsExactly(41L);
        freshness.noteMade("ev", 1_800L);

        assertThat(world.records().entry("acme-v1", "ev")).doesNotContainKey(EventsFreshness.CODE_SINCE);
        // Noted once made since.
        freshness.noteMade("ev", 2_000L);
        assertThat(world.records().entry("acme-v1", "ev").get(EventsFreshness.CODE_SINCE)).asString()
                .contains("at=2000");
        // A pipeline outside a build notes nothing.
        freshness.noteMade("missing", 9_000L);
    }

    @Test
    void eventsOfAPipelineOutsideABuildAreNeverOld() {
        // A production pipeline's Events are not the build's to make again.
        PipelineLayers.given(world.pipelineService, "prod", PipelineLayers.of(PipelineLayers.layer("prod")
                .chain("translationFilter", "XSLTFilter")
                .property("translationFilter", "xslt", XSLT)));
        world.add(PipelineDoc.TYPE, "ACME-Prod", world.folder("System/Feeds").uuid, "prod");
        world.docs.put("x", XsltDoc.builder().uuid("x").name(XSLT.getName()).updateTimeMs(5_000L).build());
        events(43L, 7L, "prod", 1_000L);

        assertThat(freshness.old(List.of(43L))).isEmpty();
    }

    @Test
    void streamsThatCantBeReadOrNoPipelineMadeAreLeftOut() {
        eventsPipeline(1_000L, 2_000L, 3_000L, 0L);
        Mockito.when(streamReader.meta(50L)).thenThrow(new IllegalStateException("gone"));
        Mockito.when(streamReader.meta(51L)).thenReturn(Meta.builder().id(51L).typeName("Events").createMs(1L)
                .build());

        assertThat(freshness.old(List.of(50L, 51L))).isEmpty();
        assertThat(freshness.old(List.of())).isEmpty();
        assertThat(freshness.said(List.of(), "x")).isEmpty();
    }

    @Test
    void aPipelineThatCantBeReadHasNoKnownChange() {
        assertThat(freshness.codeChange("missing")).isEqualTo(EventsFreshness.CodeChange.NONE);
        assertThat(EventsFreshness.current(5L, 0L)).isTrue();
        assertThat(EventsFreshness.current(5L, 5L)).isTrue();
        assertThat(EventsFreshness.current(4L, 5L)).isFalse();
    }

    // The build's events pipeline, its XSLT's code given, processed (its code recorded) and Events 41 made at 2,500.
    private void translatedAt2500(final String code) {
        eventsPipeline(1_000L, 2_000L, 1_500L, 0L);
        saveXslt(code, 2_000L);
        assertThat(freshness.recordCodeChange("ev").atMs()).isEqualTo(2_000L);
        events(41L, 7L, "ev", 2_500L);
        assertThat(freshness.old(List.of(41L))).isEmpty();
    }

    // As translatedAt2500, the pipeline writing with an XML writer to a stream appender.
    private void writtenAt2500() {
        eventsPipeline(1_000L, 2_000L, 1_500L, 0L);
        pipelineLayer(layer -> layer, 1_000L);
        assertThat(freshness.recordCodeChange("ev").atMs()).isEqualTo(2_000L);
        events(41L, 7L, "ev", 2_500L);
        assertThat(freshness.old(List.of(41L))).isEmpty();
    }

    private void saveXslt(final String code, final long atMs) {
        world.docs.put("x", XsltDoc.builder().uuid("x").name(XSLT.getName()).data(code).updateTimeMs(atMs).build());
    }

    // The events pipeline with a writer and a destination, with more settings, saved at a time.
    private void pipelineLayer(final UnaryOperator<PipelineLayers> settings, final long atMs) {
        final PipelineLayers layer = settings.apply(PipelineLayers.layer("ev")
                .chain("dsParser", "DSParser", "translationFilter", "XSLTFilter", "xmlWriter", "XMLWriter",
                        "streamAppender", "StreamAppender")
                .property("dsParser", "textConverter", CONVERTER)
                .property("translationFilter", "xslt", XSLT));
        PipelineLayers.given(world.pipelineService, "ev", PipelineLayers.of(layer));
        world.docs.put("ev", ((PipelineDoc) world.docs.get("ev")).copy().pipelineData(layer.data()).updateTimeMs(atMs)
                .build());
    }

    private static PipelinePropertyTypes propertyTypes(final Map<String, PipelineElementType.Category> categories) {
        final ElementRegistry registry = Mockito.mock(ElementRegistry.class);
        final Map<PipelineElementType, Map<String, PipelinePropertyType>> types = new HashMap<>();
        categories.forEach((type, category) -> types.put(new PipelineElementType(type, type, category,
                new String[0], null), Map.of()));
        Mockito.when(registry.getPropertyTypes()).thenReturn(types);
        final ElementRegistryFactory factory = Mockito.mock(ElementRegistryFactory.class);
        Mockito.when(factory.get()).thenReturn(registry);
        return new PipelinePropertyTypes(() -> factory);
    }

    // The build's events pipeline, its documents saved at these times (an imported module only when its time isn't
    // 0).
    private void eventsPipeline(final long pipelineMs, final long xsltMs, final long converterMs, final long commonMs) {
        PipelineLayers.given(world.pipelineService, "ev", PipelineLayers.of(PipelineLayers.layer("ev")
                .chain("dsParser", "DSParser", "translationFilter", "XSLTFilter")
                .property("dsParser", "textConverter", CONVERTER)
                .property("translationFilter", "xslt", XSLT)));
        world.inBuild("acme-v1", PipelineDoc.TYPE, "ACME-Events", "ev");
        world.docs.put("ev", PipelineDoc.builder().uuid("ev").name("ACME-Events").updateTimeMs(pipelineMs).build());
        final String code = commonMs == 0L
                ? "<xsl:stylesheet/>"
                : "<xsl:stylesheet><xsl:import href=\"" + COMMON + "\"/></xsl:stylesheet>";
        world.docs.put("x", XsltDoc.builder().uuid("x").name(XSLT.getName()).data(code).updateTimeMs(xsltMs)
                .build());
        world.docs.put("tc", TextConverterDoc.builder().uuid("tc").name(CONVERTER.getName()).updateTimeMs(converterMs)
                .build());
        if (commonMs != 0L) {
            final DocRef common = new DocRef(XsltDoc.TYPE, "common", COMMON);
            Mockito.when(docFinder.findByName(XsltDoc.TYPE, COMMON, false)).thenReturn(List.of(common));
            world.docs.put("common", XsltDoc.builder().uuid("common").name(COMMON).data("<xsl:stylesheet/>")
                    .updateTimeMs(commonMs).build());
        }
    }

    // The build's record as kept (none yet: empty).
    private String recordText() {
        return String.valueOf(world.records().load("acme-v1"));
    }

    private void events(final long id, final long parent, final String pipeline, final long createMs) {
        Mockito.when(streamReader.meta(id)).thenReturn(Meta.builder().id(id).typeName("Events").parentDataId(parent)
                .pipelineUuid(pipeline).createMs(createMs).build());
    }
}
