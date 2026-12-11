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
import stroom.ai.impl.tools.sample.StroomInput;
import stroom.mcp.impl.tools.PipelineStructure.Change;
import stroom.mcp.impl.tools.PipelineStructure.Delta;
import stroom.mcp.impl.tools.PipelineStructure.ReaderRequest;
import stroom.mcp.impl.tools.PipelineStructure.SplitRequest;
import stroom.mcp.impl.tools.PipelineWrites.Layout;
import stroom.pipeline.reader.FindReplaceFilterRuns;
import stroom.pipeline.shared.data.PipelineData;
import stroom.pipeline.shared.data.PipelineDataBuilder;
import stroom.pipeline.shared.data.PipelineElement;
import stroom.pipeline.shared.data.PipelineLink;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// The named structural changes to a build's child pipeline: readers before the parser, the SplitFilter after it.
class TestPipelineStructure {

    private static final String NUL_LINE = "2026-11-30\u0000alice smith\u0000LOGIN";

    @Test
    void readersAreLinkedInOrderBetweenSourceAndTheParser() {
        final Layout template = textTemplate();
        final PipelineDataBuilder data = new PipelineDataBuilder();

        final Change change = PipelineStructure.insertReaders(template, new Delta(data), ReaderRequest.listOf(
                List.of(reader("BOMRemovalFilterInput", Map.of()), reader("FindReplaceFilter", Map.of("find",
                        "\u0000", "replacement", "␀"))), "readers"), "P");

        final PipelineData child = data.build();
        assertThat(child.getAddedElements()).containsExactly(
                new PipelineElement("bomRemovalFilterInput", "BOMRemovalFilterInput"),
                new PipelineElement("findReplaceFilter", "FindReplaceFilter"));
        assertThat(child.getRemovedLinks()).containsExactly(new PipelineLink("Source", "dsParser"));
        assertThat(child.getAddedLinks()).containsExactly(new PipelineLink("Source", "bomRemovalFilterInput"),
                new PipelineLink("bomRemovalFilterInput", "findReplaceFilter"),
                new PipelineLink("findReplaceFilter", "dsParser"));
        assertThat(template.withLayer(child).chain()).containsExactly("Source", "bomRemovalFilterInput",
                "findReplaceFilter", "dsParser", "translationFilter");
        // The control characters kept as ASCII escapes the filter unescapes.
        assertThat(change.properties()).contains(PropertyValue.plain("findReplaceFilter", "find", "\\u0000"),
                PropertyValue.plain("findReplaceFilter", "replacement", "\\u2400"));
        assertThat(change.shown()).contains("findReplaceFilter (FindReplaceFilter) \\u0000 -> \\u2400 (␀): "
                                            + "test");
    }

    @Test
    void theSentinelReaderTheProfileGivesSplitsTheFieldsAsStroomsFilterRunsIt() {
        // The readers profile_sample gives, as create_pipeline writes them, run by Stroom's own element.
        final Map<String, Object> advised = StroomInput.readers(List.of(NUL_LINE + "\n" + NUL_LINE)).getFirst();
        final ReaderRequest reader = ReaderRequest.listOf(List.of(advised), "readers").getFirst();

        assertThat(FindReplaceFilterRuns.run(reader.properties(), NUL_LINE))
                .isEqualTo("2026-11-30␀alice smith␀LOGIN");
    }

    @Test
    void aRegexIsWrittenWithEscapeFindFalseSoStroomTakesItAsWritten() {
        // Stroom's FindReplaceFilter unescapes find with unescapeJava while escapeFind is true (its default):
        // \x00 became x00 and matched nothing (seen 2026-12-02).
        final ReaderRequest reader = ReaderRequest.listOf(List.of(reader("FindReplaceFilter", Map.of("find",
                "[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f]", "regex", true, "replacement", " "))), "readers").getFirst();

        assertThat(reader.properties()).containsEntry("escapeFind", false);
        assertThat(FindReplaceFilterRuns.run(reader.properties(), NUL_LINE)).isEqualTo("2026-11-30 alice smith LOGIN");
        // As the advice had it, with escapeFind left true: the class became [x00-x08x0bx0cx0e-x1f], so digits were
        // replaced and the control characters kept.
        final Map<String, Object> escaped = new LinkedHashMap<>(reader.properties());
        escaped.put("escapeFind", true);
        assertThat(FindReplaceFilterRuns.run(escaped, NUL_LINE)).contains("\u0000").doesNotContain("2026");
        // Asked for outright, it is refused.
        assertThatThrownBy(() -> ReaderRequest.listOf(List.of(reader("FindReplaceFilter", Map.of("find", "\\d+",
                "regex", true, "escapeFind", true, "replacement", "#"))), "readers"))
                .isInstanceOf(ToolRefusal.class).hasMessageContaining("turns \\x00 into x00");
    }

    @Test
    void aReplacementHoldingAPrivateUseOrControlCharacterIsRefused() {
        // The tools' sentinels are printable Control Pictures (2026-12-02): a Private Use Area character (U+E001)
        // was blanked on its way through Stroom.
        for (final String replacement : List.of("\uE001", "\\ue001", "\u0001")) {
            assertThatThrownBy(() -> ReaderRequest.listOf(List.of(reader("FindReplaceFilter", Map.of("find",
                    "\u0000", "replacement", replacement))), "readers"))
                    .as(replacement)
                    .isInstanceOf(ToolRefusal.class)
                    .hasMessageStartingWith("readers[0].replacement holds ")
                    .hasMessageContaining("Control Picture");
        }
        assertThat(ReaderRequest.listOf(List.of(reader("FindReplaceFilter", Map.of("find", "\u001f",
                "replacement", "\t"))), "readers").getFirst().properties()).containsEntry("replacement", "\\u0009");
    }

    @Test
    void aControlCharacterReplacementIsRefusedAsTheDataSplitterDropsIt() {
        // Seen 2026-12-04: NUL replaced by US (U+001F) still ran the fields together, as Stroom's Data Splitter
        // drops every character below a space but tab and new line before it splits (DS3Reader).
        final Map<String, String> types = Map.of("findReplaceFilter", "FindReplaceFilter");
        for (final String replacement : List.of("\u001f", "\\u001f", "\u0000", "\r", "\\u000d")) {
            assertThatThrownBy(() -> ReaderRequest.listOf(List.of(reader("FindReplaceFilter", Map.of("find",
                    "\u0000", "replacement", replacement))), "readers"))
                    .as(replacement)
                    .isInstanceOf(ToolRefusal.class)
                    .hasMessageContaining("a control character")
                    .hasMessageContaining("Stroom's Data Splitter drops it")
                    .hasMessageContaining("\\u2400 (\u2400)");
            assertThatThrownBy(() -> PipelineStructure.checkFindReplace(types, List.of(
                    PropertyValue.plain("findReplaceFilter", "replacement", replacement))))
                    .as(replacement)
                    .isInstanceOf(ToolRefusal.class)
                    .hasMessageContaining("Stroom's Data Splitter drops it");
        }
        // A tab and a new line it keeps: a record separator may become a line end.
        for (final String kept : List.of("\t", "\n", "\\u000a")) {
            PipelineStructure.checkFindReplace(types, List.of(PropertyValue.plain("findReplaceFilter",
                    "replacement", kept)));
        }
    }

    @Test
    void setPropertiesFindAndReplacementAreCheckedOnlyOnAFindReplaceFilter() {
        // create_pipeline, update_pipeline and copy_pipeline check set_properties so.
        final Map<String, String> types = Map.of("findReplaceFilter", "FindReplaceFilter", "xsltFilter",
                "XSLTFilter");
        assertThatThrownBy(() -> PipelineStructure.checkFindReplace(types, List.of(
                PropertyValue.plain("findReplaceFilter", "find", ""))))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageStartingWith("findReplaceFilter.find is required");
        assertThatThrownBy(() -> PipelineStructure.checkFindReplace(types, List.of(
                PropertyValue.plain("findReplaceFilter", "replacement", "\uE001"))))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageStartingWith("findReplaceFilter.replacement holds U+E001, a Private Use Area character")
                .hasMessageContaining("e.g. \\u2400 (\u2400)");
        // Another element's, an unknown element's and a find of a control character are not refused.
        PipelineStructure.checkFindReplace(types, List.of(PropertyValue.plain("xsltFilter", "replacement", ""),
                PropertyValue.plain("other", "replacement", "\uE001"),
                PropertyValue.plain("findReplaceFilter", "find", "\u0000"),
                PropertyValue.plain("findReplaceFilter", "regex", true)));
    }

    @Test
    void anEmptyReplacementAnUnknownTypeAndAnUnknownPropertyAreRefused() {
        assertThatThrownBy(() -> ReaderRequest.listOf(List.of(reader("FindReplaceFilter", Map.of("find", "\u0000",
                "replacement", ""))), "readers"))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageStartingWith("readers[0].replacement is required and not empty: an empty replacement "
                                        + "silently deletes");
        assertThatThrownBy(() -> ReaderRequest.listOf(List.of(reader("XSLTFilter", Map.of())), "readers"))
                .hasMessageStartingWith("readers[0].type is one of ['FindReplaceFilter', "
                                        + "'InvalidXMLCharFilterReader', 'BOMRemovalFilterInput', "
                                        + "'BadTextXMLFilterReader'], not 'XSLTFilter'");
        assertThatThrownBy(() -> ReaderRequest.listOf(List.of(reader("InvalidXMLCharFilterReader", Map.of(
                "replaceWith", "x"))), "readers"))
                .hasMessage("readers[0]: InvalidXMLCharFilterReader has no ['replaceWith']; its properties are "
                            + "['xmlVersion', 'warnOnReplacement']");
        assertThatThrownBy(() -> ReaderRequest.listOf(List.of(Map.of("type", "BOMRemovalFilterInput")), "readers"))
                .hasMessageStartingWith("readers[0].why is required");
    }

    @Test
    void aByteReaderAfterACharacterReaderIsRefused() {
        assertThatThrownBy(() -> PipelineStructure.insertReaders(textTemplate(), new Delta(new PipelineDataBuilder()),
                ReaderRequest.listOf(List.of(reader("FindReplaceFilter", Map.of("find", "a", "replacement", "b")),
                        reader("BOMRemovalFilterInput", Map.of())), "readers"), "P"))
                .hasMessageStartingWith("BOMRemovalFilterInput reads the stream's bytes, so it goes before any "
                                        + "reader of characters");
    }

    @Test
    void aParserFedByTwoElementsIsForTheUsersCanvas() {
        final Layout odd = new Layout(Map.of("Source", "Source", "other", "XSLTFilter", "dsParser", "DSParser"),
                List.of(new PipelineLink("Source", "dsParser"), new PipelineLink("other", "dsParser")), Map.of());

        assertThatThrownBy(() -> PipelineStructure.insertReaders(odd, new Delta(new PipelineDataBuilder()),
                ReaderRequest.listOf(List.of(reader("BOMRemovalFilterInput", Map.of())), "readers"), "pipeline 'P'"))
                .hasMessageContaining("which create_pipeline and update_pipeline can't build")
                .hasMessageContaining("open pipeline 'P' in Stroom, on its Structure tab")
                .hasMessageContaining("the build resumes with step_sample");
    }

    @Test
    void aSplitFilterIsAddedAfterTheParserWhereTheTemplateHasNone() {
        final PipelineDataBuilder data = new PipelineDataBuilder();

        final Change change = PipelineStructure.split(textTemplate(), new Delta(data), new SplitRequest(3, 500), "P");

        assertThat(data.build().getAddedLinks()).containsExactly(new PipelineLink("dsParser", "splitFilter"),
                new PipelineLink("splitFilter", "translationFilter"));
        assertThat(data.build().getRemovedLinks()).containsExactly(new PipelineLink("dsParser", "translationFilter"));
        assertThat(change.properties()).containsExactly(PropertyValue.plain("splitFilter", "splitDepth", 3L),
                PropertyValue.plain("splitFilter", "splitCount", 500L));
    }

    @Test
    void theTemplatesSplitFilterIsSetNotAddedAgain() {
        final Layout withSplit = Layout.of(List.of(PipelineLayers.layer("t").chain("Source", "Source", "jsonParser",
                "JSONParser", "splitFilter", "SplitFilter", "translationFilter", "XSLTFilter").build()));
        final PipelineDataBuilder data = new PipelineDataBuilder();

        final Change change = PipelineStructure.split(withSplit, new Delta(data), SplitRequest.of(Map.of("depth",
                4), "split"), "P");

        assertThat(data.build().getAddedElements()).isEmpty();
        assertThat(change.properties()).containsExactly(PropertyValue.plain("splitFilter", "splitDepth", 4L));
        assertThat(change.shown()).containsExactly("splitFilter (the pipeline's SplitFilter): splitDepth 4");
        assertThatThrownBy(() -> SplitRequest.of(Map.of("depth", 0), "split"))
                .hasMessageStartingWith("split.depth is required, a whole number of 1 or more");
    }

    @Test
    void aReaderTheBuildAddedIsRemovedAndItsLinksJoined() {
        final Layout template = textTemplate();
        final PipelineDataBuilder data = new PipelineDataBuilder();
        PipelineStructure.insertReaders(template, new Delta(data), ReaderRequest.listOf(List.of(reader(
                "FindReplaceFilter", Map.of("find", "\u0000", "replacement", "␀"))), "readers"), "P");
        final PipelineData own = data.build();
        final Layout child = template.withLayer(own);

        final PipelineDataBuilder after = new PipelineDataBuilder(own);
        PipelineStructure.removeReaders(child, own, new Delta(after), List.of("findReplaceFilter"), "P");

        // Back to the template's own chain: the child's layer holds nothing of it.
        final PipelineData removed = after.build();
        assertThat(removed.getAddedElements()).isEmpty();
        assertThat(removed.getAddedLinks()).isEmpty();
        assertThat(removed.getRemovedLinks()).isEmpty();
        assertThat(template.withLayer(removed).chain()).containsExactly("Source", "dsParser", "translationFilter");
        // The template's own element is not the build's to remove.
        assertThatThrownBy(() -> PipelineStructure.removeReaders(child, own, new Delta(new PipelineDataBuilder(own)),
                List.of("dsParser"), "P")).hasMessageContaining("which the build didn't add");
    }

    @Test
    void anElementSetPropertiesNamesThatThePipelineLacksSaysHowItIsAdded() {
        assertThatThrownBy(() -> PipelineStructure.refuseUnknownElements(List.of("findReplaceFilter"), List.of(),
                Map.of(), "P")).hasMessageContaining("Add it with readers=[{type: 'FindReplaceFilter'");
        assertThatThrownBy(() -> PipelineStructure.refuseUnknownElements(List.of("splitFilter"), List.of(),
                Map.of(), "P")).hasMessageContaining("split={depth:");
        assertThatThrownBy(() -> PipelineStructure.refuseUnknownElements(List.of("recordOutputFilter"),
                List.of("RecordOutputFilter"), Map.of(), "pipeline 'P'"))
                .hasMessageStartingWith("This needs a RecordOutputFilter element (recordOutputFilter), which "
                                        + "create_pipeline and update_pipeline can't build");
    }

    @Test
    void onlyAFindReplaceFilterWritingTheSentinelBeforeTheParserIsTheSamplesReader() {
        // Seen in a SAP onboarding test (2026-12-11): any FindReplaceFilter passed the check, whatever it wrote.
        final List<Map<String, Object>> needed = StroomInput.readers(List.of(NUL_LINE + "\n" + NUL_LINE));
        final String sentinel = String.valueOf(needed.getFirst().get("replacement"));
        assertThat(sentinel).isEqualTo("\\u2400");
        final Layout withReader = Layout.of(List.of(PipelineLayers.layer("t").chain("Source", "Source",
                "findReplaceFilter", "FindReplaceFilter", "dsParser", "DSParser", "translationFilter",
                "XSLTFilter").build()));

        assertThatThrownBy(() -> PipelineStructure.refuseMissingReaders(needed, Map.of(), List.of(
                PropertyValue.plain("findReplaceFilter", "replacement", " ")), withReader))
                .hasMessageStartingWith("The build's sample separates its fields with a control character")
                .hasMessageContaining("writing a sentinel no value holds (␀ (U+2400)), which findReplaceFilter "
                                      + "doesn't write");
        assertThatThrownBy(() -> PipelineStructure.refuseMissingReaders(needed, Map.of(), List.of(), textTemplate()))
                .hasMessageContaining("(␀ (U+2400)). Call again with readers=");
        // The sentinel, as an escape or as written, inherited or given.
        PipelineStructure.refuseMissingReaders(needed, Map.of(), List.of(PropertyValue.plain("findReplaceFilter",
                "replacement", sentinel)), withReader);
        PipelineStructure.refuseMissingReaders(needed, Map.of(new ElementProperty("findReplaceFilter",
                "replacement"), "␀"), List.of(), withReader);
        // A Data Splitter's parser reads text; a JSON parser doesn't.
        assertThat(PipelineStructure.readsText(withReader)).isTrue();
        assertThat(PipelineStructure.readsText(Layout.of(List.of(PipelineLayers.layer("j").chain("Source",
                "Source", "jsonParser", "JSONParser").build())))).isFalse();
    }

    @Test
    void whatWouldTakeTheSeparatorOutIsWarnedOf() {
        final List<Map<String, Object>> separators = StroomInput.readers(List.of(NUL_LINE + "\n" + NUL_LINE));
        final Layout combined = Layout.of(List.of(PipelineLayers.layer("t").chain("Source", "Source",
                "combinedParser", "CombinedParser", "translationFilter", "XSLTFilter").build()));

        final List<String> warnings = PipelineStructure.separatorWarnings(separators, Map.of(), List.of(
                PropertyValue.plain("combinedParser", "fixInvalidChars", true)), combined);

        assertThat(warnings).singleElement().satisfies(warning -> assertThat(warning)
                .startsWith("combinedParser.fixInvalidChars is true: the parser then takes the control characters "
                            + "out"));
        // Nothing to warn of without a separator.
        assertThat(PipelineStructure.separatorWarnings(List.of(), Map.of(), List.of(PropertyValue.plain(
                "combinedParser", "fixInvalidChars", true)), combined)).isEmpty();
    }

    private static Map<String, Object> reader(final String type, final Map<String, Object> properties) {
        final Map<String, Object> reader = new LinkedHashMap<>(properties);
        reader.put("type", type);
        reader.put("why", "test");
        return reader;
    }

    private static Layout textTemplate() {
        return Layout.of(List.of(PipelineLayers.layer("t").chain("Source", "Source", "dsParser", "DSParser",
                "translationFilter", "XSLTFilter").build()));
    }
}
