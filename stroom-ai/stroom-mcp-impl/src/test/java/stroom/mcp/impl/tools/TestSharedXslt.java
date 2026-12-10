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

import stroom.ai.impl.tools.validation.EventsNamespaces;
import stroom.ai.impl.tools.validation.XmlTrees;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TestSharedXslt {

    private static final String META = sheet("<xsl:template name=\"event-meta\"><Meta/></xsl:template>");
    private static final String SITE_LIB = sheet("<xsl:import href=\"Event Meta\"/><xsl:template "
                                                 + "name=\"site-wrapper\"><xsl:call-template name=\"event-meta\"/>"
                                                 + "</xsl:template>");

    private static final String SHARED = """
            <xsl:stylesheet xmlns="event-logging:3" xmlns:stroom="stroom" \
            xmlns:xsl="http://www.w3.org/1999/XSL/Transform" version="3.0">
              <xsl:template name="eventSourceDevice">
                <xsl:param name="ip" />
                <Device><HostName><xsl:value-of select="stroom:meta('MyHostName')" /></HostName>
                  <xsl:if test="$ip"><IPAddress><xsl:value-of select="$ip" /></IPAddress></xsl:if></Device>
              </xsl:template>
              <xsl:template name="eventMeta"><Meta><Source><Id><xsl:value-of select="stroom:meta('GUID')" /></Id>\
            </Source></Meta></xsl:template>
              <xsl:template name="unused"><xsl:param name="x" required="yes" /><Data Name="x" /></xsl:template>
              <xsl:template match="Event" mode="decorate"><xsl:copy-of select="." /></xsl:template>
            </xsl:stylesheet>""";
    private static final String CALLER = """
            <xsl:stylesheet xmlns="event-logging:3" xmlns:xsl="http://www.w3.org/1999/XSL/Transform" version="3.0">
              <xsl:import href="Common-Event-V1" />
              <xsl:import href="Missing-V1" />
              <xsl:template match="record">
                <Event>
                  <xsl:call-template name="eventMeta" />
                  <EventSource><System><Name>Acme</Name></System>
                    <xsl:call-template name="eventSourceDevice"><xsl:with-param name="ip" \
            select="data[@name='ip']/@value" /></xsl:call-template>
                  </EventSource>
                </Event>
              </xsl:template>
            </xsl:stylesheet>""";
    private static final String SHARED_JSON = """
            <xsl:stylesheet xmlns="http://www.w3.org/2005/xpath-functions" xmlns:stroom="stroom"
                xmlns:xsl="http://www.w3.org/1999/XSL/Transform" version="3.0">
              <xsl:template name="guid"><string key="guid">g-1</string></xsl:template>
              <xsl:template name="stroomMeta"><map key="stroom"><string key="feed">F</string></map></xsl:template>
            </xsl:stylesheet>""";

    @Test
    @SuppressWarnings("unchecked")
    void testASharedXsltIsReadForWhatEachTemplateWritesReadsAndTakes() {
        final Map<String, Object> found = SharedXslt.describe(SHARED);
        final Map<String, Object> templates = (Map<String, Object>) found.get("templates");
        final Map<String, Object> device = new LinkedHashMap<>();
        device.put("writes", List.of("Device"));
        device.put("paths", List.of("Device/HostName", "Device/IPAddress"));
        device.put("reads_meta", List.of("MyHostName"));
        device.put("params", Map.of("ip", "optional"));
        assertThat(templates.get("eventSourceDevice")).isEqualTo(device);
        assertThat(((Map<String, Object>) templates.get("eventMeta")).get("paths"))
                .isEqualTo(List.of("Meta/Source/Id"));
        assertThat(((Map<String, Object>) templates.get("unused")).get("params")).isEqualTo(Map.of("x", "required"));
        final Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("match", "Event");
        rule.put("mode", "decorate");
        rule.put("writes", List.of());
        assertThat(found.get("template_rules")).isEqualTo(List.of(rule));
    }

    @Test
    void testCallsArePlacedByTheElementsRoundThemWithTheParametersPassed() {
        assertThat(SharedXslt.importsOf(CALLER)).containsExactly("Common-Event-V1", "Missing-V1");
        final Map<String, String> shared = new HashMap<>();
        shared.put("Common-Event-V1", SHARED);
        shared.put("Missing-V1", null);
        final Map<Object, Map<String, Object>> by = new HashMap<>();
        SharedXslt.usage(CALLER, shared).forEach(use -> by.put(use.get("template"), use));
        assertThat(by.get("eventSourceDevice").get("at")).isEqualTo(List.of("EventSource/Device"));
        assertThat(by.get("eventMeta").get("at")).isEqualTo(List.of("Meta"));
        assertThat(by.get("eventSourceDevice").get("with_params")).isEqualTo(Map.of("ip", "data[@name='ip']/@value"));
        assertThat(by.get("eventSourceDevice").get("reads_meta")).isEqualTo(List.of("MyHostName"));
        final Map<String, Object> missing = new LinkedHashMap<>();
        missing.put("href", "Missing-V1");
        missing.put("template", null);
        missing.put("note", "not found as an XSLT document");
        assertThat(by.get(null)).isEqualTo(missing);
    }

    @Test
    @SuppressWarnings("unchecked")
    void testAnIndexingXsltsSharedTemplatesAreReadByTheirJsonKeys() {
        final Map<String, Object> templates = (Map<String, Object>) SharedXslt.describe(SHARED_JSON).get("templates");
        assertThat(((Map<String, Object>) templates.get("stroomMeta")).get("paths")).isEqualTo(List.of("stroom/feed"));
        assertThat(((Map<String, Object>) templates.get("guid")).get("writes")).isEqualTo(List.of("guid"));
    }

    @Test
    void testSharedFunctionsAreDescribedWithTheirNamespaceAndHowImportersCallThem() {
        final String shared = "<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" "
                              + "xmlns:gs=\"urn:gs\" xmlns:xs=\"http://www.w3.org/2001/XMLSchema\" version=\"3.0\">"
                              + "<xsl:function name=\"gs:isLocalIpAddress\" as=\"xs:boolean\">"
                              + "<xsl:param name=\"ipAddress\" as=\"xs:string\"/>"
                              + "<xsl:sequence select=\"starts-with($ipAddress, '10.')\"/></xsl:function>"
                              + "</xsl:stylesheet>";
        final Map<String, Object> function = new LinkedHashMap<>();
        function.put("prefix", "gs");
        function.put("namespace", "urn:gs");
        function.put("params", List.of("ipAddress as xs:string"));
        function.put("returns", "xs:boolean");
        assertThat(SharedXslt.describe(shared).get("functions")).isEqualTo(Map.of("gs:isLocalIpAddress", function));
        final String caller = "<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" "
                              + "xmlns:gs=\"urn:gs\" version=\"3.0\"><xsl:import href=\"IP Lookup\"/>"
                              + "<xsl:template match=\"record\"><xsl:if test=\"not(gs:isLocalIpAddress($sourceIp))\"/>"
                              + "</xsl:template></xsl:stylesheet>";
        final List<Map<String, Object>> uses = SharedXslt.usage(caller, Map.of("IP Lookup", shared));
        assertThat(uses).hasSize(1);
        final Map<String, Object> use = uses.getFirst();
        assertThat(use.get("function")).isEqualTo("gs:isLocalIpAddress");
        assertThat(use.get("namespace")).isEqualTo("urn:gs");
        assertThat(use.get("calls")).isEqualTo(1);
        assertThat(use.get("example")).isEqualTo("not(gs:isLocalIpAddress($sourceIp))");
        assertThat(use).doesNotContainKey("own_copy");
    }

    @Test
    void testACallInAPartTemplateIsPlacedWhereThatTemplateIsApplied() {
        // Seen live: the house style calls shared templates inside a networkSource mode, applied in
        // Network/Connect/Source.
        final String caller = "<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" "
                              + "xmlns=\"event-logging:3\" version=\"3.0\">"
                              + "<xsl:template match=\"node()\" mode=\"event\"><Event><EventDetail><Network><Connect>"
                              + "<Source><xsl:apply-templates select=\".\" mode=\"networkSource\"/></Source>"
                              + "</Connect></Network></EventDetail></Event></xsl:template>"
                              + "<xsl:template match=\"node()\" mode=\"networkSource\"><Device>"
                              + "<xsl:call-template name=\"ipAddressToLocation\"/></Device></xsl:template>"
                              + "</xsl:stylesheet>";
        final List<Map<String, Object>> calls = SharedXslt.callsOf(caller,
                Map.of("ipAddressToLocation", List.of("Location")));
        assertThat(calls).hasSize(1);
        assertThat(calls.getFirst().get("within")).isEqualTo("EventDetail/Network/Connect/Source/Device");
        assertThat(calls.getFirst().get("at")).isEqualTo(List.of("EventDetail/Network/Connect/Source/Device/Location"));
    }

    @Test
    void testASharedFunctionThatLooksUpThroughStroomIsOneOfTheCallersLookups() {
        // Asked for by the user (2026-11-25): a translation's lookups include an imported function whose body calls
        // stroom:lookup or stroom:http-call, itself or through another of the XSLT's functions.
        final String common = "<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" "
                              + "xmlns:s=\"stroom\" xmlns:ref=\"urn:ref\" version=\"3.0\">"
                              + "<xsl:function name=\"ref:fetch\"><xsl:param name=\"u\"/>"
                              + "<xsl:sequence select=\"s:http-call('svc', $u, '', '', '')\"/></xsl:function>"
                              + "<xsl:function name=\"ref:lookup\"><xsl:param name=\"id\"/>"
                              + "<xsl:sequence select=\"ref:fetch($id)\"/></xsl:function>"
                              + "<xsl:function name=\"ref:dept\"><xsl:param name=\"id\"/>"
                              + "<xsl:sequence select=\"s:lookup('USER', $id)\"/></xsl:function>"
                              + "<xsl:function name=\"ref:upper\"><xsl:param name=\"v\"/>"
                              + "<xsl:sequence select=\"upper-case($v)\"/></xsl:function>"
                              + "</xsl:stylesheet>";
        final String caller = "<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" "
                              + "xmlns:ref=\"urn:ref\" version=\"3.0\"><xsl:import href=\"COMMON\"/>"
                              + "<xsl:template match=\"/\"><x><xsl:value-of select=\"ref:lookup(@id)\"/>"
                              + "<xsl:value-of select=\"ref:upper(@id)\"/></x></xsl:template></xsl:stylesheet>";

        final Map<String, Map<String, Object>> functions = SharedXslt.functionsOf(XmlTrees.tryParse(common)
                .orElseThrow());
        assertThat(functions.get("ref:fetch").get(SharedXslt.STROOM_CALLS)).isEqualTo(List.of("stroom:http-call"));
        assertThat(functions.get("ref:lookup").get(SharedXslt.STROOM_CALLS)).isEqualTo(List.of("stroom:http-call"));
        assertThat(functions.get("ref:dept").get(SharedXslt.STROOM_CALLS)).isEqualTo(List.of("stroom:lookup"));
        assertThat(functions.get("ref:upper")).doesNotContainKey(SharedXslt.STROOM_CALLS);

        final List<Map<String, Object>> uses = SharedXslt.usage(caller, Map.of("COMMON", common));
        final Map<String, Object> lookup = uses.stream().filter(use -> "ref:lookup".equals(use.get("function")))
                .findFirst().orElseThrow();
        assertThat(SharedXslt.lookupThrough("ref:lookup", "COMMON", lookup))
                .contains("ref:lookup (in 'COMMON'), which calls stroom:http-call");
        final Map<String, Object> upper = uses.stream().filter(use -> "ref:upper".equals(use.get("function")))
                .findFirst().orElseThrow();
        assertThat(SharedXslt.lookupThrough("ref:upper", "COMMON", upper)).isEmpty();
        assertThat(SharedXslt.lookupThrough("ref:upper", "COMMON", null)).isEmpty();
    }

    @Test
    void aSharedCallInsideAPrefixedForkFragmentIsPlacedAsOneInsideADefaultNamespaceFragment() {
        // A part module writing EventSource fragments of the fork, calling a shared template inside them: with the
        // fork as the default namespace, the call is placed in EventSource; bound to a prefix, it is too, given the
        // held forks' namespaces.
        final String forkNs = "file://xml/schema/test-fork/events";
        final String xsl = "xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" version=\"3.0\"";
        final String byDefault = "<xsl:stylesheet " + xsl + " xmlns=\"" + forkNs + "\">"
                                 + "<xsl:template name=\"source\"><EventSource><Device>"
                                 + "<xsl:call-template name=\"location\"/></Device></EventSource></xsl:template>"
                                 + "</xsl:stylesheet>";
        final String byPrefix = "<xsl:stylesheet " + xsl + " xmlns:f=\"" + forkNs + "\">"
                                + "<xsl:template name=\"source\"><f:EventSource><f:Device>"
                                + "<xsl:call-template name=\"location\"/></f:Device></f:EventSource></xsl:template>"
                                + "</xsl:stylesheet>";
        final Set<String> namespaces = Set.of(EventsNamespaces.STANDARD, forkNs);
        assertThat(EventsNamespaces.writtenBy(byPrefix, namespaces)).contains(forkNs);
        assertThat(EventsNamespaces.writtenBy(byDefault, namespaces)).contains(forkNs);

        final Map<String, List<String>> shared = Map.of("location", List.of("Location"));
        final Object withinDefault = SharedXslt.callsOf(byDefault, shared, namespaces).getFirst().get("within");
        final Object withinPrefix = SharedXslt.callsOf(byPrefix, shared, namespaces).getFirst().get("within");

        assertThat(withinDefault).isEqualTo("EventSource/Device");
        assertThat(withinPrefix).isEqualTo(withinDefault);
        assertThat(SharedXslt.callsOf(byPrefix, shared).getFirst().get("within")).as("no forks held")
                .isEqualTo("");
    }

    @Test
    void testASharedXsltThatDoesntParseIsNotAFailure() {
        final String xslt = "<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" version=\"3.0\">"
                            + "<xsl:import href=\"Shared-V1\"/><xsl:template match=\"/\">"
                            + "<xsl:call-template name=\"x\"/></xsl:template></xsl:stylesheet>";
        assertThat(SharedXslt.usage(xslt, Map.of("Shared-V1", "<xsl:stylesheet not well formed")))
                .hasSize(1)
                .first()
                .satisfies(use -> assertThat(use.get("href")).isEqualTo("Shared-V1"));
        assertThat(SharedXslt.describe("<xsl:stylesheet not well formed")).isEqualTo(Map.of("unreadable", true));
    }

    @Test
    void aTemplateDefinedTwoLevelsDownIsSeen() {
        // Regression (2026-12-01): the XSLT reaches Meta through Site lib; usage read only its direct imports.
        final String hand = sheet("<xsl:import href=\"Site lib\"/><xsl:template match=\"/\"><Events><Event>"
                                  + "<xsl:call-template name=\"event-meta\"/></Event></Events></xsl:template>");

        final List<Map<String, Object>> usage = SharedXslt.usage(hand, Map.of("Site lib", SITE_LIB, "Event Meta",
                META));

        assertThat(usage).anySatisfy(use -> {
            assertThat(use.get("template")).isEqualTo("event-meta");
            assertThat(use.get("href")).isEqualTo("Event Meta");
            assertThat(use.get("at")).isEqualTo(List.of("Meta"));
        });
        // Site lib is used, through what it pulls in.
        assertThat(usage).noneMatch(use -> use.containsKey("note"));
    }

    @Test
    void aGroupsCallThroughItsCommonModuleIsPlacedWhereThePartWrites() {
        // Regression (2026-12-01): a sibling that is a source type group writes Meta with the library's template,
        // called in its common module's part; usage saw the part alone, placed nowhere.
        final String common = sheet("<xsl:import href=\"Event Meta\"/><xsl:template name=\"pega_Meta\">"
                                    + "<xsl:call-template name=\"event-meta\"/></xsl:template>"
                                    + "<xsl:template name=\"pega_Source\"><EventSource><xsl:call-template "
                                    + "name=\"device\"/></EventSource></xsl:template>");
        final String group = sheet("<xsl:import href=\"PEGA common\"/><xsl:template match=\"/\"><Events><Event>"
                                   + "<xsl:call-template name=\"pega_Meta\"/><xsl:call-template "
                                   + "name=\"pega_Source\"/></Event></Events></xsl:template>");
        final String device = sheet("<xsl:template name=\"device\"><Device><Name>x</Name></Device></xsl:template>");
        final String withDevice = META.replace("</xsl:stylesheet>", "") + device.substring(device.indexOf("<xsl:t"));

        final List<Map<String, Object>> usage = SharedXslt.usage(group, Map.of("PEGA common", common, "Event Meta",
                withDevice));

        assertThat(usage).anySatisfy(use -> {
            assertThat(use.get("href")).isEqualTo("Event Meta");
            assertThat(use.get("template")).isEqualTo("event-meta");
            assertThat(use.get("at")).isEqualTo(List.of("Meta"));
        });
        // Inside the part's own element.
        assertThat(usage).anySatisfy(use -> {
            assertThat(use.get("template")).isEqualTo("device");
            assertThat(use.get("at")).isEqualTo(List.of("EventSource/Device"));
        });
        assertThat(usage).anyMatch(use -> "pega_Meta".equals(use.get("template")));
    }

    @Test
    void aTemplateCallingItselfIsReadOnce() {
        final String looping = sheet("<xsl:template name=\"loop\"><Meta><xsl:call-template name=\"loop\"/></Meta>"
                                     + "</xsl:template>");
        final String hand = sheet("<xsl:import href=\"Loop\"/><xsl:template match=\"/\"><Events><Event>"
                                  + "<xsl:call-template name=\"loop\"/></Event></Events></xsl:template>");

        assertThat(SharedXslt.usage(hand, Map.of("Loop", looping)))
                .filteredOn(use -> "loop".equals(use.get("template")))
                .hasSize(2);
    }

    private static String sheet(final String body) {
        return "<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" xmlns=\"event-logging:3\" "
               + "version=\"3.0\">" + body + "</xsl:stylesheet>";
    }
}
