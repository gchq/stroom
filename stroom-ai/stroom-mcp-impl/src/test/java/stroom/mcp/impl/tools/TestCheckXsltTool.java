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

import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.HeldSchemas;
import stroom.ai.impl.tools.validation.XsltChecks;
import stroom.ai.impl.tools.validation.XsltCompileCheck;
import stroom.docref.DocRef;
import stroom.docstore.api.DocFinder;
import stroom.pipeline.shared.XsltDoc;
import stroom.util.json.JsonUtil;
import stroom.xmlschema.shared.XmlSchemaDoc;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

/// check_xslt, the tool: its checks wired together, its import lookup and the schemas it reads (the checks
/// themselves are [XsltChecks]'s, tested with it).
class TestCheckXsltTool {

    private static final String FORK_NS = "file://xml/schema/test-fork/events";
    private static final String XSL_ATTRIBUTES = "xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" version=\"3.0\"";
    private static final String XSLT = """
            <xsl:stylesheet xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns="event-logging:3"
             xmlns:stroom="stroom" xpath-default-namespace="records:2" version="3.0">
              <xsl:import href="IP Lookup"/>
              <xsl:template match="record">
                <Event>
                  <EventTime><TimeCreated><xsl:value-of select="stroom:format-date(data[@name='time']/@value)"/>\
            </TimeCreated></EventTime>
                  <EventSource><System><Name>ACME</Name></System>
                    <User><Id><xsl:value-of select="data[@name='user']/@value"/></Id></User></EventSource>
                  <Data Name="host" Value="{data[@name='host']/@value}"/>
                  <xsl:variable name="m" select="stroom:lookup('USER_MAP', data[@name='user']/@value)"/>
                </Event>
              </xsl:template>
            </xsl:stylesheet>""";

    private final HeldSchemas heldSchemas = Mockito.mock(HeldSchemas.class);
    private final DocFinder docFinder = Mockito.mock(DocFinder.class);
    private final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
    private final XsltCompileCheck compileCheck = Mockito.mock(XsltCompileCheck.class);
    private final EventVersions eventVersions = Mockito.mock(EventVersions.class);
    private final CheckXsltTool tool = new CheckXsltTool(heldSchemas, () -> docFinder, documentAccess,
            compileCheck, () -> eventVersions);

    @BeforeEach
    void setUp() {
        // This Stroom holds no event-logging schema.
        Mockito.when(heldSchemas.translationVersion(any(), any()))
                .thenThrow(new ToolRefusal(HeldSchemas.NO_EVENT_LOGGING));
        Mockito.when(heldSchemas.eventSchema(anyString()))
                .thenThrow(new ToolRefusal(HeldSchemas.NO_EVENT_LOGGING));
        Mockito.when(documentAccess.canView(any())).thenReturn(true);
        Mockito.when(compileCheck.compile(anyString())).thenReturn(new XsltCompileCheck.Compiled(List.of()));
    }

    @Test
    void anXsltThatPassesTheChecksIsCompiledAsStroomCompilesIt() {
        Mockito.when(docFinder.findByName(eq(XsltDoc.TYPE), eq("IP Lookup"), eq(false))).thenReturn(List.of(
                new DocRef(XsltDoc.TYPE, "x1", "IP Lookup")));
        Mockito.when(compileCheck.compile(anyString())).thenReturn(new XsltCompileCheck.Compiled(List.of(
                "XPST0008 Variable kv has not been declared")));

        final Map<String, Object> result = call(XSLT);

        assertThat(result.get("ok")).isEqualTo(false);
        assertThat(result.get("errors")).isEqualTo(List.of(
                "Does not compile: XPST0008 Variable kv has not been declared"));
    }

    @Test
    void aDnsLookupIsWarnedOfNotRefused() {
        // stroom:host-name() is saved or stepped once the user agrees, so the check passes
        // it and says so.
        Mockito.when(docFinder.findByName(eq(XsltDoc.TYPE), eq("IP Lookup"), eq(false))).thenReturn(List.of(
                new DocRef(XsltDoc.TYPE, "x1", "IP Lookup")));

        final Map<String, Object> result = call(XSLT.replace(
                "<Data Name=\"host\" Value=\"{data[@name='host']/@value}\"",
                "<Data Name=\"host\" Value=\"{stroom:host-name(data[@name='ip']/@value)}\""));

        assertThat(result.get("ok")).isEqualTo(true);
        assertThat(result.get("warnings")).asList().contains("template match='record' (line 9) calls "
                                                             + "stroom:host-name(), which looks up host names in DNS "
                                                             + "when the pipeline runs; a lookup can carry the "
                                                             + "looked-up value to the DNS server: saving the XSLT, "
                                                             + "or stepping it as draft code, asks the user to agree "
                                                             + "to it first (unless the XSLT it replaces already "
                                                             + "calls it)");
    }

    @Test
    void anXsltWithOtherErrorsIsNotCompiled() {
        // Its missing import would only be reported again.
        call(XSLT);

        Mockito.verifyNoInteractions(compileCheck);
    }

    @Test
    void checkXsltReportsMissingImportsAndUnknownFunctions() {
        final Map<String, Object> result = call(XSLT.replace("stroom:lookup", "stroom:lookp"));

        assertThat(result.get("ok")).isEqualTo(false);
        // An unknown function is an error (it would not compile), with the nearest real name.
        assertThat(result.get("errors")).isEqualTo(List.of(
                "stroom:lookp() is not a Stroom function and will not compile; did you mean stroom:lookup()?",
                "xsl:import/include targets not found as XSLT documents: IP Lookup"));
        // Stroom here has no event-logging schema, so element names go unchecked and the check says so.
        assertThat(result.get("warnings")).isEqualTo(List.of("Event-logging element names not checked: This Stroom "
                                                             + "holds no event-logging XML schema (System/XML "
                                                             + "Schemas): ask the user to import Stroom's "
                                                             + "event-logging schema pack first."));
        assertThat(result.get("imports")).isEqualTo(List.of("IP Lookup"));
        assertThat(result.get("stroom_functions")).isEqualTo(List.of("format-date", "lookp"));
    }

    @Test
    void anImportIsFoundByItsExactNameAmongTheXsltsTheUserCanView() {
        Mockito.when(docFinder.findByName(eq(XsltDoc.TYPE), eq("IP Lookup"), eq(false))).thenReturn(List.of(
                new DocRef(XsltDoc.TYPE, "x1", "IP Lookup")));
        assertThat(call(XSLT).get("errors")).isEqualTo(List.of());

        // One the user can't view isn't there, for them.
        Mockito.when(documentAccess.canView(any())).thenReturn(false);
        assertThat(call(XSLT).get("errors")).isEqualTo(List.of("xsl:import/include targets not found as XSLT "
                                                              + "documents: IP Lookup"));

        // Stroom imports by the exact name.
        Mockito.when(documentAccess.canView(any())).thenReturn(true);
        Mockito.when(docFinder.findByName(eq(XsltDoc.TYPE), eq("IP Lookup"), eq(false))).thenReturn(List.of(
                new DocRef(XsltDoc.TYPE, "x1", "ip lookup")));
        assertThat(call(XSLT).get("errors")).isEqualTo(List.of("xsl:import/include targets not found as XSLT "
                                                              + "documents: IP Lookup"));
    }

    @Test
    void aGroupsImportsByUuidAreFoundAndAModuleImportedTwiceOrANameNotItsOwnRefused() {
        // An aggregated feed's modules import each other by UUID, as Stroom resolves uuid='…', name='…': the group
        // the common module, the common module the helpers.
        final String helpersHref = "uuid='c0000000-0000-0000-0000-000000000002', name='PEGA helpers'";
        final String helpers = "<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" version=\"3.0\"/>";
        final String common = "<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" version=\"3.0\">"
                              + "<xsl:import href=\"" + helpersHref + "\"/></xsl:stylesheet>";
        Mockito.when(documentAccess.read(eq(new DocRef(XsltDoc.TYPE, "c0000000-0000-0000-0000-000000000001")),
                eq(XsltDoc.class))).thenReturn(Optional.of(XsltDoc.builder()
                .uuid("c0000000-0000-0000-0000-000000000001").name("PEGA common").data(common).build()));
        Mockito.when(documentAccess.read(eq(new DocRef(XsltDoc.TYPE, "c0000000-0000-0000-0000-000000000002")),
                eq(XsltDoc.class))).thenReturn(Optional.of(XsltDoc.builder()
                .uuid("c0000000-0000-0000-0000-000000000002").name("PEGA helpers").data(helpers).build()));
        final String group = """
                <xsl:stylesheet xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns:mcp="stroom-mcp:functions"
                                xmlns="event-logging:3" version="3.0">
                  <xsl:import href="uuid='c0000000-0000-0000-0000-000000000001', name='PEGA common'"/>
                  <mcp:module kind="group" name="PEGA security" mode="pega_security"/>
                  <xsl:template match="/"><Events/></xsl:template>
                  <xsl:template match="*" mode="pega_security"><Event/></xsl:template>
                </xsl:stylesheet>""";
        assertThat(call(group).get("errors")).isEqualTo(List.of());

        // Edited by hand: the helpers imported beside the common module (a diamond), and a name not the group's.
        final List<?> errors = (List<?>) call(group.replace("<mcp:module", "<xsl:import href=\"" + helpersHref
                                                                           + "\"/><mcp:module")
                .replace("<xsl:template match=\"/\">", "<xsl:template name=\"helper\"/><xsl:template match=\"/\">"))
                .get("errors");
        assertThat(errors).anySatisfy(error -> assertThat(String.valueOf(error)).contains("'PEGA helpers' is "
                                                                                        + "imported twice"));
        assertThat(errors).anySatisfy(error -> assertThat(String.valueOf(error)).contains("named template helper",
                "not prefixed"));
    }

    @Test
    void checkXsltRejectsMalformedXml() {
        final Map<String, Object> result = call("<xsl:stylesheet");

        assertThat(result.get("ok")).isEqualTo(false);
        assertThat(String.valueOf(((List<?>) result.get("errors")).getFirst())).contains("Not well-formed");
    }

    @Test
    void xmlSentHtmlEscapedIsReadUnescapedAndSaidSo() {
        // A client may send &lt;?xml ... and would otherwise be told only "Start tag expected, '<' not found".
        final Map<String, Object> plain = call(XSLT);
        final Map<String, Object> escaped = call(XSLT.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;"));

        assertThat(escaped.get("errors")).isEqualTo(plain.get("errors"));
        assertThat(((List<?>) escaped.get("warnings")).getFirst()).isEqualTo(XsltChecks.ESCAPED);
    }

    @Test
    void anXsltThatReadsAFileIsRefused() {
        final Map<String, Object> result = call(XSLT.replace("<xsl:import href=\"IP Lookup\"/>", "")
                .replace("<Data Name", "<xsl:value-of select=\"document('lookup.xml')/x\"/><Data Name"));

        assertThat(result.get("ok")).isEqualTo(false);
        assertThat((List<?>) result.get("errors")).anySatisfy(error ->
                assertThat(String.valueOf(error)).contains("document()"));
    }

    @Test
    void anXsltReadingItsOwnRecordsBareIsFineForXmlInNoNamespace() {
        final String hand = "<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" version=\"2.0\">"
                            + "<xsl:template match=\"records\"><xsl:apply-templates select=\"record\"/>"
                            + "</xsl:template></xsl:stylesheet>";

        final List<?> flagged = (List<?>) call(hand).get("errors");
        final List<?> fine = (List<?>) BuildToolCalls.json(ShownFirst.execute(tool,
                BuildToolCalls.call(ToolName.CHECK_XSLT.id(),
                        JsonUtil.writeValueAsString(Map.of("xslt", hand, "input_namespace", ""), false)),
                BuildToolCalls.context()).text()).get("errors");

        assertThat(flagged).anySatisfy(error -> assertThat(String.valueOf(error)).contains("namespace records:2"));
        assertThat(fine).noneSatisfy(error -> assertThat(String.valueOf(error)).contains("namespace records:2"));
    }

    @Test
    void aSchemaLocationThisStroomDoesntHoldIsRefused() {
        Mockito.when(heldSchemas.locationProblems(any())).thenReturn(List.of("xsi:schemaLocation names "
                                                                             + "file:///event-logging-v4.1.0.xsd: "
                                                                             + "write it with two slashes"));
        final String located = XSLT.replace("<Event>", "<Event xmlns:xsi=\"http://www.w3.org/2001/"
                                                       + "XMLSchema-instance\" xsi:schemaLocation=\"event-logging:3 "
                                                       + "file:///event-logging-v4.1.0.xsd\">");

        final Map<String, Object> result = call(located);

        assertThat(result.get("ok")).isEqualTo(false);
        assertThat((List<?>) result.get("errors")).anySatisfy(error ->
                assertThat(String.valueOf(error)).contains("two slashes"));

        Mockito.when(heldSchemas.locationProblems(any())).thenThrow(new ToolRefusal("no schemas"));
        assertThat(String.valueOf(call(located).get("warnings"))).contains("Schema locations not checked: no schemas");
    }

    @Test
    void theEventLoggingVersionIsTheOneAskedForElseTheOneTheXsltWrites() {
        call(XSLT.replace("<Event>", "<Events Version=\"4.1.0\"><Event>").replace("</Event>", "</Event></Events>"));
        Mockito.verify(heldSchemas).eventSchema("4.1.0");

        BuildToolCalls.json(ShownFirst.execute(tool, BuildToolCalls.call(ToolName.CHECK_XSLT.id(),
                JsonUtil.writeValueAsString(
                Map.of("xslt", XSLT, "schema_version", "3.5.2"), false)), BuildToolCalls.context()).text());
        Mockito.verify(heldSchemas).eventSchema("3.5.2");
    }

    @Test
    void theEventLoggingSchemaIsReadFromTheDocumentTheUserChoseForTheBuild() {
        // Two documents hold 4.1.0: the elements are checked against the one the user picked, not the first.
        Mockito.when(eventVersions.chosenDocs(any(), any()))
                .thenReturn(Map.of(HeldSchemas.eventLoggingSystemId("4.1.0"), "doc-b"));
        Mockito.when(heldSchemas.eventSchema("4.1.0", "doc-b"))
                .thenThrow(new ToolRefusal(HeldSchemas.NO_EVENT_LOGGING));

        BuildToolCalls.json(ShownFirst.execute(tool, BuildToolCalls.call(ToolName.CHECK_XSLT.id(),
                JsonUtil.writeValueAsString(
                Map.of("xslt", XSLT, "schema_version", "4.1.0"), false)), BuildToolCalls.context()).text());

        Mockito.verify(heldSchemas).eventSchema("4.1.0", "doc-b");
        Mockito.verify(heldSchemas, Mockito.never()).eventSchema("4.1.0");
    }

    @Test
    @SuppressWarnings("unchecked")
    void anXsltWritingTheForkIsCheckedAgainstTheForksSchema() {
        holdingFork();
        final String forked = XSLT.replace("xmlns=\"event-logging:3\"", "xmlns=\"" + FORK_NS + "\"")
                .replace("<xsl:import href=\"IP Lookup\"/>", "")
                .replace("<Data Name=\"host\" Value=\"{data[@name='host']/@value}\"/>", "")
                .replace("</EventSource>", "</EventSource><EventDetail><TypeId>t</TypeId><Charge><Account>"
                                           + "<xsl:value-of select=\"data[@name='user']/@value\"/></Account>"
                                           + "</Charge></EventDetail>");

        // The fork's own activity is in place; event-logging's schema is never read.
        assertThat(call(forked).get("errors")).isEqualTo(List.of());
        Mockito.verify(heldSchemas, Mockito.never()).eventSchema(anyString());
        // An element neither schema has is named as missing from the fork.
        assertThat((List<String>) call(forked.replace("<TypeId>t</TypeId>", "<TypeId>t</TypeId><Bogus/>"))
                .get("errors")).anySatisfy(error -> assertThat(error)
                .contains("environment's fork of the event-logging schema"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void anImportWritingTheForkIsNotMixedWithEventLogging() {
        // Otherwise an agent may move the translation to event-logging:3 and drop the environment's common
        // import, which writes its fork.
        holdingFork();
        Mockito.when(docFinder.findByName(eq(XsltDoc.TYPE), eq("IP Lookup"), eq(false))).thenReturn(List.of(
                new DocRef(XsltDoc.TYPE, "x1", "IP Lookup")));
        Mockito.when(documentAccess.read(new DocRef(XsltDoc.TYPE, "x1", "IP Lookup"), XsltDoc.class))
                .thenReturn(java.util.Optional.of(XsltDoc.builder().uuid("x1").name("IP Lookup").data("""
                        <xsl:stylesheet xmlns:xsl="http://www.w3.org/1999/XSL/Transform" version="3.0">
                          <xsl:template name="source"><EventSource xmlns="%s"><Generator>g</Generator>\
                        </EventSource></xsl:template>
                        </xsl:stylesheet>""".formatted(FORK_NS)).build()));

        final List<String> errors = (List<String>) call(XSLT).get("errors");

        assertThat(errors).anySatisfy(error -> assertThat(error)
                .contains("The import 'IP Lookup' writes Events elements in namespace " + FORK_NS)
                .contains("but this XSLT writes them in event-logging:3")
                .contains("Don't drop an import"));
        // Written in the fork as the import is: no such error.
        assertThat((List<String>) call(XSLT.replace("xmlns=\"event-logging:3\"", "xmlns=\"" + FORK_NS + "\""))
                .get("errors")).noneSatisfy(error -> assertThat(error).contains("writes Events elements"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aDecorationModuleWritingPartsOfTheForksEventsIsMixedWithEventLogging() {
        // A shared module a decoration imports: it reads the fork's Events (a template matching their EventSource)
        // and writes only parts of an Event (a Location), never Events, Event nor xsl:copy. Its parts are the
        // fork's, so an XSLT writing event-logging:3 mixes the two.
        holdingFork();
        Mockito.when(heldSchemas.eventElementNames()).thenReturn(EventSchema.parse(
                TranslationWorld.resource("test-fork-events.xsd")).elementNames());
        Mockito.when(docFinder.findByName(eq(XsltDoc.TYPE), eq("IP Lookup"), eq(false))).thenReturn(List.of(
                new DocRef(XsltDoc.TYPE, "x1", "IP Lookup")));
        Mockito.when(documentAccess.read(new DocRef(XsltDoc.TYPE, "x1", "IP Lookup"), XsltDoc.class))
                .thenReturn(Optional.of(XsltDoc.builder().uuid("x1").name("IP Lookup").data("""
                        <xsl:stylesheet xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns="%1$s"
                         xmlns:evt="%1$s" version="3.0">
                          <xsl:template match="evt:EventSource" mode="location"><Location><Country>UK</Country>\
                        </Location></xsl:template>
                        </xsl:stylesheet>""".formatted(FORK_NS)).build()));

        assertThat((List<String>) call(XSLT).get("errors")).anySatisfy(error -> assertThat(error)
                .contains("The import 'IP Lookup' writes Events elements in namespace " + FORK_NS));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aFlattenerInAnotherEventsNamespaceThanItsImportMixesNoEvents() {
        // A flattener reading the fork's Events hands its pairs on in event-logging:3, the namespace the shared
        // Kafka XSLT reads; it imports a module writing the fork. Its pairs are no Events, so nothing is mixed.
        holdingFork();
        Mockito.when(docFinder.findByName(eq(XsltDoc.TYPE), eq("IP Lookup"), eq(false))).thenReturn(List.of(
                new DocRef(XsltDoc.TYPE, "x1", "IP Lookup")));
        Mockito.when(documentAccess.read(new DocRef(XsltDoc.TYPE, "x1", "IP Lookup"), XsltDoc.class))
                .thenReturn(Optional.of(XsltDoc.builder().uuid("x1").name("IP Lookup").data("""
                        <xsl:stylesheet xmlns:xsl="http://www.w3.org/1999/XSL/Transform" version="3.0">
                          <xsl:template name="source"><EventSource xmlns="%s"><Generator>g</Generator>\
                        </EventSource></xsl:template>
                        </xsl:stylesheet>""".formatted(FORK_NS)).build()));
        final String flattener = flattener(FORK_NS)
                .replace("xmlns=\"" + FORK_NS + "\"", "xmlns=\"event-logging:3\"")
                .replace("version=\"3.0\">", "version=\"3.0\">\n  <xsl:import href=\"IP Lookup\"/>");

        assertThat((List<String>) call(flattener).get("errors"))
                .noneSatisfy(error -> assertThat(error).contains("writes Events elements"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aFlattenerOfTheEventsIsNotCheckedForEventElementNames() {
        // Seen in a reference environment: a flattener reading the fork's Events and writing data pairs in the
        // fork's namespace, a hand-off to the next XSLT, was refused once per pair: "No element 'data' exists
        // anywhere in the environment's fork of the event-logging schema".
        holdingFork();

        final Map<String, Object> forked = call(flattener(FORK_NS));

        assertThat(forked.get("errors")).isEqualTo(List.of());
        assertThat(forked.get("ok")).isEqualTo(true);
        Mockito.verify(heldSchemas, Mockito.never()).eventSchema(any(XmlSchemaDoc.class));
        // The same in event-logging:3: its schema isn't read, so nothing says its names weren't checked.
        final Map<String, Object> standard = call(flattener("event-logging:3"));
        assertThat(standard.get("errors")).isEqualTo(List.of());
        assertThat((List<String>) standard.get("warnings"))
                .noneSatisfy(warning -> assertThat(warning).contains("not checked"));
        Mockito.verify(heldSchemas, Mockito.never()).eventSchema(anyString());
        // Its other checks still run.
        assertThat((List<String>) call(flattener(FORK_NS).replace("<record>", "<record><xsl:value-of "
                                                                              + "select=\"stroom:nope()\"/>"))
                .get("errors")).isNotEmpty();
        Mockito.verify(compileCheck, Mockito.times(2)).compile(anyString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void aDecorationOfTheForkStillHasItsElementNamesChecked() {
        holdingFork();
        // Copying the Events it reads, with an element the fork doesn't have.
        final String copying = """
                <xsl:stylesheet xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns="%1$s"
                 xpath-default-namespace="%1$s" version="3.0">
                  <xsl:template match="@*|node()"><xsl:copy><xsl:apply-templates select="@*|node()"/></xsl:copy>\
                </xsl:template>
                  <xsl:template match="EventDetail"><xsl:copy><xsl:apply-templates/><Bogus/></xsl:copy>\
                </xsl:template>
                </xsl:stylesheet>""".formatted(FORK_NS);
        assertThat((List<String>) call(copying).get("errors")).anySatisfy(error -> assertThat(error)
                .contains("No element 'Bogus'", "environment's fork of the event-logging schema"));
        // Writing its Event itself, with an element out of place.
        final String writing = """
                <xsl:stylesheet xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns="%1$s"
                 xpath-default-namespace="%1$s" version="3.0">
                  <xsl:template match="Event"><Event><xsl:copy-of select="EventTime"/><EventDetail>\
                <TypeId>t</TypeId><EventTime/></EventDetail></Event></xsl:template>
                </xsl:stylesheet>""".formatted(FORK_NS);
        assertThat((List<String>) call(writing).get("errors")).anySatisfy(error -> assertThat(error)
                .contains("EventTime", "environment's fork of the event-logging schema"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aSharedModuleWritingAFragmentFromRecordsStillHasItsElementNamesChecked() {
        // A named template writing an EventSource, reading no Events: checked, its misplaced child refused.
        holdingFork();
        final String module = """
                <xsl:stylesheet xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns="%s"
                 xpath-default-namespace="records:2" version="3.0">
                  <xsl:template name="source"><EventSource><Generator>g</Generator><EventTime/></EventSource>\
                </xsl:template>
                </xsl:stylesheet>""".formatted(FORK_NS);

        assertThat((List<String>) call(module).get("errors")).anySatisfy(error -> assertThat(error)
                .contains("EventTime", "environment's fork of the event-logging schema"));
    }

    // A flattener of Events in the namespace given: data pairs in that namespace, for the next XSLT.
    private static String flattener(final String namespace) {
        return """
                <xsl:stylesheet xmlns:xsl="http://www.w3.org/1999/XSL/Transform" xmlns="%1$s"
                 xmlns:stroom="stroom" xpath-default-namespace="%1$s" version="3.0">
                  <xsl:template match="/Events"><records><xsl:apply-templates select="Event"/></records>\
                </xsl:template>
                  <xsl:template match="Event">
                    <record>
                      <data name="time" value="{EventTime/TimeCreated}"/>
                      <data name="user" value="{EventSource/User/Id}"/>
                      <data name="host" value="{EventSource/Device/HostName}"/>
                    </record>
                  </xsl:template>
                </xsl:stylesheet>""".formatted(namespace);
    }

    // The test fork of event-logging 4.1.0, in the EVENTS schema group.
    private void holdingFork() {
        final XmlSchemaDoc fork = XmlSchemaDoc.builder().uuid("fork-1").name("Test fork")
                .systemId("file://xml/schema/test-fork/events").namespaceURI(FORK_NS).schemaGroup("EVENTS")
                .data(TranslationWorld.resource("test-fork-events.xsd")).build();
        Mockito.when(heldSchemas.forks()).thenReturn(List.of(fork));
        Mockito.when(heldSchemas.eventSchema(fork)).thenReturn(EventSchema.parse(fork.getData())
                .withSystemId(fork.getSystemId()));
    }

    @Test
    void anXsltIsNeededToCheck() {
        final ToolResult result = ShownFirst.execute(tool, BuildToolCalls.call(ToolName.CHECK_XSLT.id(), "{}"),
                BuildToolCalls.context());

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).startsWith("Give xslt");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aFlattenerReadingTheForkByAPrefixedSelectPassesAsTheSameFlattenerByAPrefixedMatchDoes() {
        // The same flattener (the fork's Events in, records/record/data pairs out), told apart only by how it
        // reaches the Events: a template matching f:Events, or a for-each selecting it from /.
        holdingFork();
        final String byMatch = forkFlattener("/f:Events", "f:Event");
        final String bySelect = forkFlattener("/", "f:Events/f:Event");

        final List<String> matchErrors = (List<String>) call(byMatch).get("errors");
        final List<String> selectErrors = (List<String>) call(bySelect).get("errors");

        assertThat(matchErrors).as("by match").isEmpty();
        assertThat(selectErrors).as("by select: the same output, so the same verdict").isEqualTo(matchErrors);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aDecorationCopyingByAComputedXslElementHasItsElementNamesCheckedAsOneCopyingByXslCopyDoes() {
        // An identity decoration written with xsl:element (computed name), adding an element the fork lacks.
        holdingFork();
        final String computed = "<xsl:stylesheet " + XSL_ATTRIBUTES + " xmlns=\"" + FORK_NS
                                + "\" xpath-default-namespace=\"" + FORK_NS + "\"><xsl:template match=\"*\">"
                                + "<xsl:element name=\"{local-name()}\" namespace=\"{namespace-uri()}\">"
                                + "<xsl:copy-of select=\"@*\"/><xsl:apply-templates/></xsl:element></xsl:template>"
                                + "<xsl:template match=\"EventDetail\"><xsl:element name=\"EventDetail\" namespace=\""
                                + FORK_NS + "\"><xsl:apply-templates/><Bogus/></xsl:element></xsl:template>"
                                + "</xsl:stylesheet>";
        final String copying = computed.replace("<xsl:element name=\"{local-name()}\" "
                                                + "namespace=\"{namespace-uri()}\">", "<xsl:copy>")
                .replace("<xsl:element name=\"EventDetail\" namespace=\"" + FORK_NS + "\">", "<xsl:copy>")
                .replace("</xsl:element>", "</xsl:copy>");

        assertThat((List<String>) call(copying).get("errors")).as("by xsl:copy")
                .anySatisfy(error -> assertThat(error).contains("No element 'Bogus'"));
        assertThat((List<String>) call(computed).get("errors")).as("by xsl:element: the same output")
                .anySatisfy(error -> assertThat(error).contains("No element 'Bogus'"));
    }

    @Test
    void aStroomCallTheSavedXsltAlreadyMakesIsWarnedOfWhereTheCodeReplacesIt() {
        // A site's indexing XSLT calls stroom:http-call() for a dense vector field's
        // embeddings, written by hand. Checked as the code replacing it, that is the site's: not an error, and the
        // XSLT is compiled.
        Mockito.when(docFinder.findByName(eq(XsltDoc.TYPE), eq("IP Lookup"), eq(false))).thenReturn(List.of(
                new DocRef(XsltDoc.TYPE, "x1", "IP Lookup")));
        final String calls = XSLT.replace("<Data Name=\"host\" Value=\"{data[@name='host']/@value}\"/>",
                "<Data Name=\"v\" Value=\"{stroom:http-call('http://embed', '', 'text/plain', 'x', '')}\"/>");
        Mockito.when(documentAccess.read(eq(new DocRef(XsltDoc.TYPE, "saved")), eq(XsltDoc.class)))
                .thenReturn(Optional.of(XsltDoc.builder().uuid("saved").data(calls).build()));

        final Map<String, Object> alone = call(calls);
        assertThat(alone.get("ok")).isEqualTo(false);
        assertThat(alone.get("errors").toString()).contains("calls stroom:http-call()");

        final Map<String, Object> replacing = BuildToolCalls.json(ShownFirst.execute(tool,
                BuildToolCalls.call(ToolName.CHECK_XSLT.id(),
                JsonUtil.writeValueAsString(Map.of("xslt", calls, "replaces", "saved"), false)),
                BuildToolCalls.context()).text());
        assertThat(replacing.get("ok")).isEqualTo(true);
        assertThat(replacing.get("warnings").toString()).contains("calls stroom:http-call()",
                "kept: the XSLT it replaces already calls it");
        Mockito.verify(compileCheck).compile(anyString());
    }

    private Map<String, Object> call(final String xslt) {
        return BuildToolCalls.json(ShownFirst.execute(tool, BuildToolCalls.call(ToolName.CHECK_XSLT.id(),
                JsonUtil.writeValueAsString(Map.of("xslt", xslt), false)), BuildToolCalls.context()).text());
    }

    // A flattener of the fork's Events: the template's match, and the for-each's select of each Event.
    private static String forkFlattener(final String match, final String events) {
        return "<xsl:stylesheet " + XSL_ATTRIBUTES + " xmlns=\"" + FORK_NS + "\" xmlns:f=\"" + FORK_NS + "\">"
               + "<xsl:template match=\"" + match + "\"><records><xsl:for-each select=\"" + events + "\"><record>"
               + "<data name=\"user\" value=\"{f:EventSource/f:User/f:Id}\"/></record></xsl:for-each></records>"
               + "</xsl:template></xsl:stylesheet>";
    }
}
