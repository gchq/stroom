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

import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.generation.ImportClosure;
import stroom.ai.impl.tools.instructions.InstructionRules;
import stroom.ai.impl.tools.instructions.InstructionRules.RequiredImport;
import stroom.docref.DocRef;
import stroom.pipeline.shared.XsltDoc;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

/// Shared XSLTs standing instructions require (the tools' cases; reading the section is `InstructionRules`', the
/// generator writing imports first the generators' own).
/// Asked for by the user: every Raw Events to Events translation imports a Stream-Meta-V1 translation: an AGENTS doc
/// says so per stage, the generator adds the import, and an XSLT written by hand without it is refused.
class TestRequiredImports {

    private static final String HAND = "<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" "
                                       + "xmlns=\"event-logging:3\" version=\"3.0\"><xsl:template match=\"/\"><Events/>"
                                       + "</xsl:template></xsl:stylesheet>";
    private static final String GEOIP = """
            <xsl:stylesheet xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns:geo="http://example.com/geo"
              xmlns:xs="http://www.w3.org/2001/XMLSchema" version="3.0">
              <xsl:function name="geo:lookup-ip" as="xs:string"><xsl:param name="ip" as="xs:string"/>\
            <xsl:sequence select="$ip"/></xsl:function>
              <xsl:function name="geo:document"><xsl:param name="ip"/><xsl:sequence select="$ip"/></xsl:function>
            </xsl:stylesheet>""";

    private static final String XSL = "xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\"";
    private static final String META = "Event Meta";
    private static final String META_TEXT = "<xsl:stylesheet " + XSL + " xmlns=\"event-logging:3\" version=\"3.0\">"
                                            + "<xsl:template name=\"event-meta\"><xsl:param name=\"system\"/>"
                                            + "<Meta/></xsl:template></xsl:stylesheet>";
    // A site library that imports the required Meta library and calls its template in one of its own.
    private static final String SITE_LIB = "Site lib";
    private static final String SITE_LIB_TEXT = "<xsl:stylesheet " + XSL + " xmlns=\"event-logging:3\" "
                                                + "version=\"3.0\"><xsl:import href=\"" + META + "\"/>"
                                                + "<xsl:template name=\"site-wrapper\"><xsl:call-template "
                                                + "name=\"event-meta\"><xsl:with-param name=\"system\" "
                                                + "select=\"'X'\"/></xsl:call-template></xsl:template>"
                                                + "</xsl:stylesheet>";
    private static final String DEVICE = "Event Device";

    private final TranslationWorld world = new TranslationWorld();
    private final ToolSession session = world.context().session();

    @Test
    void anXsltWrittenByHandWithoutARequiredImportIsRefused() {
        require(InstructionRules.TRANSLATION, "Stream-Meta-V1");

        assertThatThrownBy(() -> world.requiredImports.refuseWithout(session, HAND, "b", null))
                .hasMessageContaining("require every translation XSLT to import 'Stream-Meta-V1'")
                .hasMessageContaining("<xsl:import href=\"Stream-Meta-V1\"/>");
        // Has it: fine.
        world.requiredImports.refuseWithout(session, HAND.replace("version=\"3.0\">",
                "version=\"3.0\"><xsl:import href=\"Stream-Meta-V1\"/>"), "b", null);
    }

    @Test
    void eachStageIsHeldToItsOwnRequiredImports() {
        // The AGENTS doc requires an import of indexing XSLTs only.
        require(InstructionRules.INDEXING, "Common-Index-V1");

        assertThatThrownBy(() -> world.requiredImports.refuseWithout(session, "<records xmlns=\"records:2\"/>", "b",
                "Indexing")).hasMessageContaining("every indexing XSLT to import 'Common-Index-V1'");
        world.requiredImports.refuseWithout(session, "<records/>", "b", "Records");

        final ArgumentCaptor<String> stages = ArgumentCaptor.forClass(String.class);
        Mockito.verify(world.agentInstructions, Mockito.times(2)).importsRequired(any(), stages.capture(), any(),
                any());
        assertThat(stages.getAllValues()).isEqualTo(List.of("indexing", "records"));
    }

    @Test
    void aReferenceXsltBuiltForABuildGetsTheRequiredImports() {
        require(InstructionRules.REFERENCE, "Ref-Common-V1");
        final BuildReferenceXsltTool tool = new BuildReferenceXsltTool(world.heldSchemas, world.requiredImports);

        final Map<String, Object> built = world.call(tool, Map.of("mapping", Map.of("input", "json", "maps",
                List.of(Map.of("name", "HOSTS", "key", "host", "values", List.of(Map.of("field", "ip"))))),
                "schema_version", "2.0.1", "build", "b"));

        assertThat(String.valueOf(built.get("xslt"))).contains("<xsl:import href=\"Ref-Common-V1\"/>");
        assertThat((List<?>) built.get("required_imports")).hasSize(1);
        Mockito.verify(world.agentInstructions).importsRequired(any(), eq("reference"), any(), any());
    }

    @Test
    void aRequiredImportsFunctionsAreOfferedWithTheEntryThatBindsThem() {
        // An AGENTS doc can require a shared XSLT for its functions, not only its templates.
        final DocRef geo = world.inBuild("shared", XsltDoc.TYPE, "GeoIP-V1");
        world.world.docs.put(geo.getUuid(), world.xslt(geo.getUuid()).copy().data(GEOIP).build());
        Mockito.when(world.docFinder.findByName(eq(XsltDoc.TYPE), eq("GeoIP-V1"), anyBoolean()))
                .thenReturn(List.of(geo));
        final List<RequiredImport> required = List.of(new RequiredImport("GeoIP-V1", "/Feeds"));

        final Map<String, Object> note = world.requiredImports.importNotes(required, true).getFirst();
        final Map<String, Object> reference = world.requiredImports.importNotes(required, false).getFirst();

        assertThat(note.get("functions")).isEqualTo(Map.of(
                "geo:lookup-ip", Map.of("params", List.of("ip as xs:string"), "returns", "xs:string"),
                "geo:document", Map.of("params", List.of("ip"))));
        assertThat(note.get("functions_entries")).isEqualTo(List.of(Map.of("href", "GeoIP-V1", "prefix", "geo",
                "namespace", "http://example.com/geo")));
        assertThat(note).containsEntry("required_by", "the AGENTS doc in /Feeds");
        // A reference mapping has no functions entries to call them with.
        assertThat(reference).doesNotContainKey("functions");
    }

    @Test
    void aRequiredImportStroomDoesntHoldIsSaid() {
        final Map<String, Object> note = world.requiredImports.importNotes(
                List.of(new RequiredImport("Missing-V1", "/")), false).getFirst();

        assertThat(note).containsEntry("required_by", "the AGENTS doc in (root)")
                .containsEntry("problem", "no XSLT named 'Missing-V1' in Stroom: the import will fail until it "
                                          + "exists");
    }

    @Test
    void theImportsTheUserChoseWhereTheFeedsAgentsDocsDifferAreTheOnesRequired() {
        // Decided by the user (2026-11-25): a build of feeds whose folders' AGENTS docs require different imports
        // asks which applies (compare_feeds), and that is what the build's XSLTs import.
        require(InstructionRules.TRANSLATION, "Stream-Meta-V1");
        world.world.folder("System/" + BuildWorld.WORKSPACE + "/acme");
        world.world.records().rememberFeedComparison("acme", Map.of("agents", Map.of("required imports: translation",
                Map.of("value", "Stream-Meta-V2", "folder", "/Feeds/Acme/Site-B"))));
        world.requiredImports.setRecords(world.world::records);

        assertThat(world.requiredImports.requiredFor(session, InstructionRules.TRANSLATION, "acme", List.of("ACME-A",
                "ACME-B"))).containsExactly(new RequiredImport("Stream-Meta-V2", "/Feeds/Acme/Site-B"));
        // Another build, with no choice kept: as the docs merge.
        assertThat(world.requiredImports.requiredFor(session, InstructionRules.TRANSLATION, "other", List.of()))
                .containsExactly(new RequiredImport("Stream-Meta-V1", "System"));
    }

    @Test
    void aRequiredImportReachedThroughALibraryIsNotRefused() {
        // Regression (2026-12-01, eval case 143's deadlock): reached through a library the XSLT imports, it was
        // refused for not importing it, and the direct import the refusal asked for is a double import Saxon refuses.
        require(InstructionRules.TRANSLATION, META);
        libraries();
        final String hand = sheet("<xsl:import href=\"" + SITE_LIB + "\"/><xsl:template match=\"/\"><Events><Event>"
                                  + "<xsl:call-template name=\"site-wrapper\"/></Event></Events></xsl:template>");

        assertThatCode(() -> world.requiredImports.refuseWithout(session, hand, "b", null)).doesNotThrowAnyException();
    }

    @Test
    void anIndexingXsltReachingTheRequiredImportThroughALibraryIsNotRefused() {
        require(InstructionRules.INDEXING, META);
        libraries();
        final String index = sheet("<xsl:import href=\"" + SITE_LIB + "\"/><xsl:template match=\"/\">"
                                   + "<array xmlns=\"http://www.w3.org/2005/xpath-functions\"/></xsl:template>");

        assertThatCode(() -> world.requiredImports.refuseWithout(session, index, "b", "Indexing"))
                .doesNotThrowAnyException();
    }

    @Test
    void aRequiredImportByDocRefIsTheSameDocument() {
        // Regression (2026-12-01): Stroom resolves a doc ref href by the UUID in it; the check compared strings.
        require(InstructionRules.TRANSLATION, META);
        final DocRef meta = libraries();
        final String hand = sheet("<xsl:import href=\"uuid='" + meta.getUuid() + "', name='" + META + "'\"/>"
                                  + "<xsl:template match=\"/\"><Events/></xsl:template>");

        assertThatCode(() -> world.requiredImports.refuseWithout(session, hand, "b", null)).doesNotThrowAnyException();
        // Another document is still refused.
        final String other = sheet("<xsl:import href=\"" + SITE_LIB.replace("lib", "other") + "\"/>"
                                   + "<xsl:template match=\"/\"><Events/></xsl:template>");
        assertThatThrownBy(() -> world.requiredImports.refuseWithout(session, other, "b", null))
                .hasMessageContaining("import '" + META + "'")
                .hasMessageContaining("or import a module that imports it");
    }

    @Test
    void anIncludedRequiredImportIsNotRefused() {
        require(InstructionRules.TRANSLATION, META);
        final String hand = sheet("<xsl:include href=\"" + META + "\"/><xsl:template match=\"/\"><Events/>"
                                  + "</xsl:template>");

        assertThatCode(() -> world.requiredImports.refuseWithout(session, hand, "b", null)).doesNotThrowAnyException();
    }

    @Test
    void aRequiredImportsTemplateCalledThroughALibraryIsCalled() {
        // Regression (2026-12-01): uncalled read only the calls in the XSLT's own text.
        libraries();
        final String hand = sheet("<xsl:import href=\"" + SITE_LIB + "\"/><xsl:template match=\"/\"><Events><Event>"
                                  + "<xsl:call-template name=\"site-wrapper\"/></Event></Events></xsl:template>");

        assertThat(world.requiredImports.uncalled(List.of(new RequiredImport(META, "System")),
                world.requiredImports.closure(hand, Map.of()), TranslationWorld.SCHEMA, false)).isEmpty();
    }

    @Test
    void aRequiredImportNoneOfWhoseTemplatesIsCalledNamesTheEntryToAdd() {
        libraries();
        final String hand = sheet("<xsl:import href=\"" + META + "\"/><xsl:template match=\"/\"><Events/>"
                                  + "</xsl:template>");
        final ImportClosure closure = world.requiredImports.closure(hand, Map.of());

        assertThat(world.requiredImports.uncalled(List.of(new RequiredImport(META, "System")), closure,
                TranslationWorld.SCHEMA, false)).singleElement().asString()
                .contains("none of its named templates ['event-meta'] is called")
                .contains("add {\"href\": \"Event Meta\", \"template\": \"event-meta\", \"at\": \"Meta\"}");
        // No schema to place it: where it goes is said, not guessed.
        assertThat(world.requiredImports.uncalled(List.of(new RequiredImport(META, "System")), closure, null, false))
                .singleElement().asString().contains("\"at\": \"<the path of Meta below Event>\"");
        // Not pulled in at all: refuseWithout's to say, not this.
        assertThat(world.requiredImports.uncalled(List.of(new RequiredImport(META, "System")),
                world.requiredImports.closure(HAND, Map.of()), TranslationWorld.SCHEMA, false)).isEmpty();
    }

    @Test
    void aRequiredImportsModuleNotSavedYetIsReadAsItWillBeSaved() {
        libraries();
        final String common = sheet("<xsl:import href=\"" + META + "\"/><xsl:template name=\"g_Meta\">"
                                    + "<xsl:call-template name=\"event-meta\"/></xsl:template>");
        final String group = sheet("<xsl:import href=\"ACME - Common\"/><xsl:template match=\"/\"><Events><Event>"
                                   + "<xsl:call-template name=\"g_Meta\"/></Event></Events></xsl:template>");

        final ImportClosure closure = world.requiredImports.closure(group, Map.of("ACME - Common", common));

        assertThat(closure.reaches(META)).isTrue();
        assertThat(closure.called()).contains("event-meta");
    }

    @Test
    void aDraftCallsARequiredImportsTemplateWhereItsOneElementHasOnePlace() {
        require(InstructionRules.TRANSLATION, META);
        libraries();
        final DocRef device = world.inBuild("shared", XsltDoc.TYPE, DEVICE);
        world.world.docs.put(device.getUuid(), world.xslt(device.getUuid()).copy().data(sheet(
                "<xsl:template name=\"device\"><Device><Name>x</Name></Device></xsl:template>"
                + "<xsl:template name=\"both\"><Device/><User/></xsl:template>"
                + "<xsl:template name=\"needs\"><xsl:param name=\"system\" required=\"yes\"/><Meta/>"
                + "</xsl:template>")).build());
        Mockito.when(world.docFinder.findByName(eq(XsltDoc.TYPE), eq(DEVICE), anyBoolean()))
                .thenReturn(List.of(device));
        Mockito.when(world.agentInstructions.importsRequired(any(), anyString(), any(), any())).thenAnswer(inv ->
                InstructionRules.TRANSLATION.equals(inv.getArgument(1))
                        ? List.of(new RequiredImport(META, "System"), new RequiredImport(DEVICE, "/"),
                                new RequiredImport("Nowhere", "System"))
                        : List.of());
        final List<String> notes = new ArrayList<>();

        final List<SiblingSharedCalls.Call> calls = world.requiredImports.draftCalls(session,
                InstructionRules.TRANSLATION, "b", TranslationWorld.SCHEMA, notes);

        assertThat(calls).extracting(SiblingSharedCalls.Call::entry).containsExactly(
                Map.of("href", META, "template", "event-meta", "at", "Meta"),
                Map.of("href", DEVICE, "template", "device", "at", "EventSource/Device"));
        assertThat(calls.getFirst().said()).isEqualTo("the AGENTS doc in System requires 'Event Meta', whose "
                                                       + "template event-meta writes it");
        // Two elements, or a parameter to give: left to the agent, the entry named.
        assertThat(notes).hasSize(2);
        assertThat(notes.get(0)).contains("its template both writes ['Device', 'User']",
                "\"at\": \"<the element it writes, below Event>\"");
        assertThat(notes.get(1)).contains("its template needs writes ['Meta']",
                "\"with_params\": {\"system\": \"<this source's value>\"}");
    }

    private void require(final String stage, final String href) {
        Mockito.when(world.agentInstructions.importsRequired(any(), anyString(), any(), any())).thenAnswer(inv ->
                stage.equals(inv.getArgument(1))
                        ? List.of(new RequiredImport(href, "System"))
                        : List.of());
    }

    private DocRef libraries() {
        final DocRef meta = world.inBuild("shared", XsltDoc.TYPE, META);
        world.world.docs.put(meta.getUuid(), world.xslt(meta.getUuid()).copy().data(META_TEXT).build());
        final DocRef lib = world.inBuild("shared", XsltDoc.TYPE, SITE_LIB);
        world.world.docs.put(lib.getUuid(), world.xslt(lib.getUuid()).copy().data(SITE_LIB_TEXT).build());
        Mockito.when(world.docFinder.findByName(eq(XsltDoc.TYPE), eq(META), anyBoolean())).thenReturn(List.of(meta));
        Mockito.when(world.docFinder.findByName(eq(XsltDoc.TYPE), eq(SITE_LIB), anyBoolean()))
                .thenReturn(List.of(lib));
        return meta;
    }

    private static String sheet(final String body) {
        return "<xsl:stylesheet " + XSL + " xmlns=\"event-logging:3\" version=\"3.0\">" + body + "</xsl:stylesheet>";
    }
}
