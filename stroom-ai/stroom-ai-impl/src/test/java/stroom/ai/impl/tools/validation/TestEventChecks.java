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

package stroom.ai.impl.tools.validation;

import stroom.ai.impl.tools.ToolRefusal;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// Event XML checked against the schema this Stroom holds and against the quality rules.
class TestEventChecks {

    static final String EVENT = """
            <?xml version="1.1" encoding="UTF-8"?><Events xmlns="event-logging:3"
             xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
             xsi:schemaLocation="event-logging:3 file://event-logging-v9.9.9.xsd" Version="9.9.9"><Event>
            <EventTime><TimeCreated>2026-09-28T10:00:00.000Z</TimeCreated></EventTime>
            <EventSource><System><Name>ACME</Name><Environment>Dev</Environment></System><Generator>g</Generator>
            <Device><HostName>ws01</HostName></Device></EventSource>
            <EventDetail><TypeId>Logon</TypeId><Authenticate><Action>Logon</Action></Authenticate></EventDetail>
            </Event></Events>""";
    // A cut-down stand-in for the event-logging XSD: just enough structure to prove validation.
    static final String XSD = """
            <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema" targetNamespace="event-logging:3"
             xmlns="event-logging:3" elementFormDefault="qualified">
             <xs:element name="Events"><xs:complexType><xs:sequence>
              <xs:element name="Event" maxOccurs="unbounded"><xs:complexType><xs:sequence>
               <xs:element name="EventTime"><xs:complexType><xs:sequence>
               <xs:element name="TimeCreated" type="xs:dateTime"/>
               </xs:sequence></xs:complexType></xs:element>
               <xs:any processContents="skip" maxOccurs="unbounded"/>
              </xs:sequence></xs:complexType></xs:element>
             </xs:sequence><xs:anyAttribute processContents="skip"/></xs:complexType></xs:element>
            </xs:schema>""";

    private static final String FORK = "file://xml/schema/accounting/events";

    private final EventChecks checks = new EventChecks(new HeldSchemasWorld()
            .hold("file://event-logging-v9.9.9.xsd", "event-logging:3", XSD)
            .heldSchemas());

    @Test
    @SuppressWarnings("unchecked")
    void testValidateEventsUsesTheDeclaredSchemaFromStroom() {
        assertThat(checks.validateEvents(EVENT, null).get("valid")).isEqualTo(true);
        final Map<String, Object> bad = checks.validateEvents(EVENT.replace("2026-09-28T10:00:00.000Z", "not-a-date"),
                null);
        assertThat(bad.get("valid")).isEqualTo(false);
        assertThat(bad.get("schema")).isEqualTo("file://event-logging-v9.9.9.xsd");
        // One fault is one error, at its line and element.
        assertThat(bad.get("error_count")).isEqualTo(1);
        final Map<String, Object> error = ((List<Map<String, Object>>) bad.get("errors")).getFirst();
        assertThat((String) error.get("message")).contains("TimeCreated").contains("not-a-date");
        assertThat(error.get("path")).isEqualTo("/Events/Event/EventTime/TimeCreated");
        assertThat(error.get("line")).isEqualTo(4);
    }

    @Test
    @SuppressWarnings("unchecked")
    void testTheErrorsPathCountsRepeatedElements() {
        final String two = EVENT.replace("</Event></Events>", "</Event><Event><EventTime><TimeCreated>bad"
                                                              + "</TimeCreated></EventTime></Event></Events>");
        final Map<String, Object> result = checks.validateEvents(two, null);
        assertThat(((List<Map<String, Object>>) result.get("errors")).getFirst().get("path"))
                .isEqualTo("/Events/Event[2]/EventTime/TimeCreated");
    }

    @Test
    void testUnknownSchemaVersionListsWhatStroomHas() {
        assertThatThrownBy(() -> checks.validateEvents(EVENT, "3.5.2"))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("versions it holds, newest first: 9.9.9");
    }

    @Test
    @SuppressWarnings("unchecked")
    void testXmlThatIsNotEventsIsSaidToBeSo() {
        final Map<String, Object> result = checks.validateEvents("<records><record/></records>", null);
        assertThat(result.get("valid")).isEqualTo(false);
        assertThat(result.get("schema")).isNull();
        assertThat((String) ((List<Map<String, Object>>) result.get("errors")).getFirst().get("message"))
                .startsWith("Not an Events document: its root is <records> in no namespace");
    }

    @Test
    @SuppressWarnings("unchecked")
    void testAnIntermediateStagesOutputInAnEventsNamespaceIsSaidNotToBeEvents() {
        // A CEF forwarder's flattener writes its pairs, and the next stage its Line, in event-logging:3 (the
        // namespace the shared Kafka XSLT reads): not Events, and not a translation's input either.
        for (final String output : List.of("<records xmlns=\"event-logging:3\"><record><data name=\"cef\" "
                                           + "value=\"CEF:0|x\"/></record></records>",
                "<Line xmlns=\"event-logging:3\">CEF:0|x</Line>")) {
            final Map<String, Object> result = checks.validateEvents(output, null);

            assertThat(result.get("valid")).isEqualTo(false);
            assertThat(result.get("schema")).isNull();
            assertThat((String) ((List<Map<String, Object>>) result.get("errors")).getFirst().get("message"))
                    .contains("in namespace event-logging:3, an Events namespace, but no <Events> or <Event>")
                    .contains("Only Events and Event elements are events")
                    .doesNotContain("input to a translation");
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void testEventsInAForkedNamespaceAreValidatedAgainstTheirOwnSchema() {
        // Seen in testing: check_events refused Events in an environment's fork of the schema as "not an Events
        // document", so the agent couldn't validate them.
        final EventChecks forkChecks = new EventChecks(new HeldSchemasWorld()
                .hold("file://event-logging-v9.9.9.xsd", "event-logging:3", XSD)
                .hold("file://accounting-events-v1.0.xsd", FORK, XSD.replace("event-logging:3", FORK))
                .heldSchemas());
        final String declared = EVENT.replace("event-logging:3 file://event-logging-v9.9.9.xsd",
                FORK + " file://accounting-events-v1.0.xsd").replace("event-logging:3", FORK);

        final Map<String, Object> result = forkChecks.validateEvents(declared, null);

        assertThat(result.get("valid")).isEqualTo(true);
        assertThat(result.get("schema")).isEqualTo("file://accounting-events-v1.0.xsd");
        assertThat(result.get("namespace")).isEqualTo(FORK);
        assertThat((String) result.get("namespace_note")).contains("needs no change to the schema filter");
        // An event-logging version given names none of the fork's schemas: its own is used.
        assertThat(forkChecks.validateEvents(declared, "9.9.9").get("schema"))
                .isEqualTo("file://accounting-events-v1.0.xsd");
        // A fault is found as in standard Events.
        final Map<String, Object> bad = forkChecks.validateEvents(declared.replace("2026-09-28T10:00:00.000Z",
                "not-a-date"), null);
        assertThat(bad.get("valid")).isEqualTo(false);
        assertThat(((List<Map<String, Object>>) bad.get("errors")).getFirst().get("path"))
                .isEqualTo("/Events/Event/EventTime/TimeCreated");
    }

    @Test
    void testForkedEventsWithoutASchemaLocationUseTheOneSchemaOfTheirNamespace() {
        final EventChecks forkChecks = new EventChecks(new HeldSchemasWorld()
                .hold("file://accounting-events-v1.0.xsd", FORK, XSD.replace("event-logging:3", FORK))
                .heldSchemas());
        final String undeclared = EVENT.replace(" xsi:schemaLocation=\"event-logging:3 "
                                                + "file://event-logging-v9.9.9.xsd\"", "")
                .replace("event-logging:3", FORK);

        assertThat(forkChecks.validateEvents(undeclared, null).get("schema"))
                .isEqualTo("file://accounting-events-v1.0.xsd");
        // With no schema for the namespace, the agent is told what to do.
        assertThatThrownBy(() -> checks.validateEvents(undeclared, null))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("namespace " + FORK)
                .hasMessageContaining("no XML schema for that namespace")
                .hasMessageContaining("xsi:schemaLocation");
    }

    @Test
    @SuppressWarnings("unchecked")
    void testEventsInNoNamespaceAreStillSaidNotToBeEvents() {
        final Map<String, Object> result = checks.validateEvents("<Events><Event/></Events>", null);

        assertThat(result.get("valid")).isEqualTo(false);
        assertThat((String) ((List<Map<String, Object>>) result.get("errors")).getFirst().get("message"))
                .startsWith("Not an Events document: its root is <Events> in no namespace");
    }

    @Test
    @SuppressWarnings("unchecked")
    void testQualityRulesApplyToEventsInAForkedNamespace() {
        final String forked = EVENT.replace("event-logging:3", FORK);
        assertThat(EventChecks.checkEventQuality(forked).get("ok")).isEqualTo(true);
        assertThat(EventChecks.checkEventQuality(forked).get("events_checked")).isEqualTo(1);
        final Map<String, Object> rules = (Map<String, Object>) EventChecks.checkEventQuality(
                forked.replace("<Generator>g</Generator>", "")).get("rules");
        assertThat(rules).containsOnlyKeys("generator");
    }

    @Test
    void testXmlThatIsNotWellFormedIsRefused() {
        assertThatThrownBy(() -> checks.validateEvents("<Events", null))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageStartingWith("Events XML is not well-formed XML: ");
    }

    @Test
    @SuppressWarnings("unchecked")
    void testQualityRulesPassACompleteEventAndFlagGaps() {
        assertThat(EventChecks.checkEventQuality(EVENT).get("ok")).isEqualTo(true);
        final String gappy = EVENT.replace("<Generator>g</Generator>", "")
                .replace("2026-09-28T10:00:00.000Z", "2026-09-28 10:00");
        final Map<String, Object> rules = (Map<String, Object>) EventChecks.checkEventQuality(gappy).get("rules");
        assertThat(rules).containsOnlyKeys("generator", "time_created");
        final Map<String, Object> time = (Map<String, Object>) rules.get("time_created");
        assertThat(time.get("events_failing")).isEqualTo(1);
        assertThat(time.get("examples")).isEqualTo(List.of(Map.of("event", 0, "message",
                "EventTime/TimeCreated is '2026-09-28 10:00', not yyyy-MM-ddTHH:mm:ss.SSSZ")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void testEmptyElementsAndActionsAreFlagged() {
        final String empty = EVENT.replace("<Authenticate><Action>Logon</Action></Authenticate>",
                "<Authenticate><Action>Logon</Action></Authenticate><View/>");
        final Map<String, Object> rules = (Map<String, Object>) EventChecks.checkEventQuality(empty).get("rules");
        assertThat(rules).containsOnlyKeys("action", "empty_element");
        assertThat(rules.get("action").toString()).contains("found ['Authenticate', 'View']");
        assertThat(rules.get("empty_element").toString()).contains("Event/EventDetail/View is empty");
    }

    @Test
    @SuppressWarnings("unchecked")
    void testAnIdentifierWithStrayPunctuationIsFlagged() {
        // From the chat 163 review: every New-session user had a trailing full stop.
        final String frank = EVENT.replace("<Authenticate><Action>Logon</Action></Authenticate>",
                "<Authenticate><Action>Logon</Action><User><Id>frank.</Id></User></Authenticate>");
        final Map<String, Object> rules = (Map<String, Object>) EventChecks.checkEventQuality(frank).get("rules");
        assertThat(rules).containsOnlyKeys("stray_punctuation");
        assertThat(rules.get("stray_punctuation").toString())
                .contains("Event/EventDetail/Authenticate/User/Id is 'frank.'");
        // A name, a description or an IPv6 address may well end so: not flagged.
        assertThat(EventChecks.checkEventQuality(EVENT.replace("<HostName>ws01</HostName>",
                "<HostName>ws01</HostName><IPAddress>fe80::</IPAddress>").replace("<TypeId>Logon</TypeId>",
                "<TypeId>Logon</TypeId><Description>A user logged on.</Description>")).get("ok")).isEqualTo(true);
    }

    @Test
    @SuppressWarnings("unchecked")
    void testAValueThatRunsOnIntoTheNextFieldIsFlagged() {
        // From the chat 163 review: the logout method took the group with it, in all 1,191 logoffs.
        final String runOn = EVENT.replace("<Authenticate><Action>Logon</Action></Authenticate>",
                "<Authenticate><Action>Logoff</Action><Data Name=\"Method\" "
                + "Value=\"&quot;IdleTimeout&quot; - Group(s) &quot;Staff&quot;\"/></Authenticate>");
        final Map<String, Object> rules = (Map<String, Object>) EventChecks.checkEventQuality(runOn).get("rules");
        assertThat(rules).containsOnlyKeys("over_captured");
        assertThat(rules.get("over_captured").toString()).contains("Event/EventDetail/Authenticate/Data is")
                .contains("run on into the next field");
        // A value with a spaced dash of its own is not.
        assertThat(EventChecks.checkEventQuality(runOn.replace("&quot;IdleTimeout&quot; - Group(s) &quot;Staff"
                                                               + "&quot;", "Idle - timed out")).get("ok"))
                .isEqualTo(true);
    }

    @Test
    @SuppressWarnings("unchecked")
    void testAValueWholeAsItsRecordHeldItIsNotOverCaptured() {
        // 2026-12-04: an audit message read whole from its own field (NUL-separated), holding " - " and quotes, was
        // said to run on into the next field, and indexing was held.
        final String message = "User USER9, logged on - terminal WS-9, a, b, c - \"quoted, text\" - end";
        final String whole = EVENT.replace("<Authenticate><Action>Logon</Action></Authenticate>",
                "<Description>" + message.replace("\"", "&quot;") + "</Description><Unknown><Data Name=\"col2\" "
                + "Value=\"000000\"/></Unknown>");
        final String runOn = EVENT.replace("<Authenticate><Action>Logon</Action></Authenticate>",
                "<Authenticate><Action>Logoff</Action><Data Name=\"Method\" "
                + "Value=\"&quot;IdleTimeout&quot; - Group(s) &quot;Staff&quot;\"/></Authenticate>");
        // The records' fields as the pipeline's parser read them: the message one of them, the method not (the
        // run-on value took part of its message field).
        final Set<String> fields = Set.of(message, "000000",
                "Logout Method \"IdleTimeout\" - Group(s) \"Staff\" - Duration 00:10:00");

        assertThat(EventChecks.checkEventQuality(whole, fields).get("ok")).isEqualTo(true);
        assertThat((Map<String, Object>) EventChecks.checkEventQuality(runOn, fields).get("rules"))
                .containsOnlyKeys("over_captured");
        // With no records to judge by, the value's shape is all there is.
        assertThat((Map<String, Object>) EventChecks.checkEventQuality(whole).get("rules"))
                .containsOnlyKeys("over_captured");
    }

    @Test
    @SuppressWarnings("unchecked")
    void testUnknownEventsAreNotedWithoutFailing() {
        assertThat(EventChecks.checkEventQuality(EVENT)).doesNotContainKey("notes");
        final String unknown = EVENT.replace("<Authenticate><Action>Logon</Action></Authenticate>",
                "<Unknown><Data Name=\"a\" Value=\"b\"/></Unknown>");
        final Map<String, Object> quality = EventChecks.checkEventQuality(unknown);
        assertThat(quality.get("ok")).isEqualTo(true);
        assertThat(((List<String>) quality.get("notes")).getFirst())
                .startsWith("1 of 1 events (e.g. [0]) have EventDetail/Unknown");
    }

    @Test
    @SuppressWarnings("unchecked")
    void testAMissingDeviceIsRequiredAndPointsToTheGuidesCloudServiceFact() {
        // From a colleague's LAW test (2026-12-04): a cloud service's events (Graph calls, sign-ins) have no
        // originating device, and the 4.1.0 schema requires EventSource/Device.
        final EventChecks real = new EventChecks(new HeldSchemasWorld()
                .hold("file://event-logging-v4.1.0.xsd", "event-logging:3", HeldSchemasWorld.XSD_4_1_0)
                .heldSchemas());
        final String cloud = EVENT.replace("event-logging-v9.9.9.xsd", "event-logging-v4.1.0.xsd")
                .replace("Version=\"9.9.9\"", "Version=\"4.1.0\"")
                .replace("<Device><HostName>ws01</HostName></Device>", "")
                .replace("<Authenticate><Action>Logon</Action></Authenticate>",
                        "<View><Resource><Name>x</Name></Resource></View>");
        final Map<String, Object> schema = real.validateEvents(cloud, null);
        assertThat(schema.get("valid")).isEqualTo(false);
        assertThat(((List<Map<String, Object>>) schema.get("errors")).getFirst().get("message").toString())
                .contains("Device");
        final Map<String, Object> rules = (Map<String, Object>) EventChecks.checkEventQuality(cloud).get("rules");
        assertThat(rules).containsOnlyKeys("device");
        assertThat(rules.get("device").toString())
                .contains("EventSource/Device is missing")
                .contains("cloud service")
                .contains("stroom://guide/event-logging");

        // A Device naming the service passes both.
        final String named = cloud.replace("</Generator>",
                "</Generator><Device><Name>Microsoft Graph</Name></Device>");
        assertThat(real.validateEvents(named, null).get("valid")).isEqualTo(true);
        assertThat(EventChecks.checkEventQuality(named).get("ok")).isEqualTo(true);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aFindingTheUserAcceptedIsListedApartAndDoesNotFailTheCheck() {
        // Seen (Azure onboarding): an empty element the user called benign could not be accepted.
        final String events = EVENT.replace("<Device>", "<Device><Name/>").replace("<Generator>g</Generator>",
                "<Generator>g</Generator><Device><Location><Room/></Location></Device>");

        final Map<String, Object> failing = EventChecks.checkEventQuality(events);
        final Map<String, Object> rules = (Map<String, Object>) failing.get("rules");
        assertThat(((Map<String, Object>) rules.get("empty_element")).get("paths"))
                .isEqualTo(List.of("Event/EventSource/Device/Location/Room", "Event/EventSource/Device/Name"));

        final Map<String, Object> accepted = EventChecks.checkEventQuality(events, Set.of(), Set.of(
                EventChecks.Accepted.of("empty_element", "Event/EventSource/Device[1]/Name")));
        assertThat(accepted.get("ok")).isEqualTo(false);
        assertThat(((Map<String, Object>) ((Map<String, Object>) accepted.get("rules")).get("empty_element"))
                .get("paths")).isEqualTo(List.of("Event/EventSource/Device/Location/Room"));
        assertThat(accepted.get("accepted")).isEqualTo(Map.of("empty_element",
                Map.of("Event/EventSource/Device/Name", 1)));

        final Map<String, Object> both = EventChecks.checkEventQuality(events, Set.of(), Set.of(
                EventChecks.Accepted.of("empty_element", "Event/EventSource/Device/Name"),
                EventChecks.Accepted.of("empty_element", "Event/EventSource/Device/Location/Room")));
        assertThat(both.get("ok")).isEqualTo(true);
        assertThat((Map<String, Object>) both.get("rules")).isEmpty();

        // The same path under another rule is another finding.
        assertThat(EventChecks.checkEventQuality(events, Set.of(), Set.of(
                EventChecks.Accepted.of("stray_punctuation", "Event/EventSource/Device/Name"))).get("accepted"))
                .isNull();
    }

    @Test
    void aDataElementsFindingIsByItsName() {
        final String events = EVENT.replace("</Authenticate>",
                "<Data Name=\"Reason\" Value=\"&quot;IdleTimeout&quot; - Group(s) x\"/></Authenticate>");

        assertThat(String.valueOf(EventChecks.checkEventQuality(events).get("rules")))
                .contains("Event/EventDetail/Authenticate/Data[@Name='Reason']");
    }

    @Test
    void anAcceptedFindingsPathIsComparedWithoutPositionsOrEndSlashes() {
        assertThat(EventChecks.Accepted.of(" empty_element ", "/Event[3]/EventSource/User[12]/Id/"))
                .isEqualTo(new EventChecks.Accepted("empty_element", "Event/EventSource/User/Id"));
        assertThat(EventChecks.Accepted.of(null, null)).isEqualTo(new EventChecks.Accepted("", ""));
    }
}
