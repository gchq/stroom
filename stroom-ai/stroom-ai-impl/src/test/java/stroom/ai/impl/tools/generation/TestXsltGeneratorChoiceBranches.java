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

package stroom.ai.impl.tools.generation;

import stroom.ai.impl.tools.validation.EventSchema;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

// An xs:choice whose branch is a sequence of several elements: event-logging 3.0.0-3.4.2 EventSource's
// [Device, Client, Server] | [Door], and Location's Desk | [Rack, Position] in every version. Seen in a local model's
// build against 3.4.2: Device and Client refused as alternatives, the client's address then put in Data.
class TestXsltGeneratorChoiceBranches extends XsltRuns {

    private static final String XSD_342 = resource("event-logging-v3.4.2.xsd");
    private static final EventSchema SCHEMA_342 = EventSchema.parse(XSD_342);

    @Test
    void deviceClientAndServerGoTogetherInA342EventSourceAndTheEventsAreValid() {
        final XsltGenerator.Generated result = XsltGenerator.generate(withCommon(BASE, List.of(entry("""
                {"path": "EventSource/Client/IPAddress", "value": "10.0.0.1"}"""), entry("""
                {"path": "EventSource/Server/HostName", "value": "srv01"}"""))), SCHEMA_342, "3.4.2");
        assertThat(result.ok()).as(String.valueOf(result.problems())).isTrue();
        final XmlElement events = transform(result.xslt(), RECORDS);
        assertThat(children(events, "Event")).hasSize(2).allSatisfy(event -> {
            assertThat(text(event, "EventSource/Client/IPAddress")).isEqualTo("10.0.0.1");
            assertThat(text(event, "EventSource/Server/HostName")).isEqualTo("srv01");
            assertThat(find(event, "EventSource/Device")).isNotNull();
        });
        assertThat(invalid(events, XSD_342)).as(XmlSerialiser.toXml(events)).isEmpty();
    }

    @Test
    void aClientWithoutTheDeviceItsBranchRequiresIsRefusedIn342() {
        final List<Map<String, Object>> common = new ArrayList<>(BASE.stream()
                .filter(entry -> !String.valueOf(entry.get("path")).startsWith("EventSource/Device/"))
                .toList());
        final XsltGenerator.Generated result = XsltGenerator.generate(withCommon(common, List.of(entry("""
                {"path": "EventSource/Client/IPAddress", "value": "10.0.0.1"}"""))), SCHEMA_342, "3.4.2");
        assertThat(result.ok()).isFalse();
        assertThat(String.join("\n", result.problems()))
                .contains("Event/EventSource/Device is required by the schema beside ['Client']; map it")
                .doesNotContain("are alternatives")
                .doesNotContain("needs one of");
    }

    @Test
    void anEventSourceWithNoneOfItsChoiceSaysTheBranchesIn342() {
        final List<Map<String, Object>> common = new ArrayList<>(BASE.stream()
                .filter(entry -> !String.valueOf(entry.get("path")).startsWith("EventSource/Device/"))
                .toList());
        final XsltGenerator.Generated result = XsltGenerator.generate(withCommon(common), SCHEMA_342, "3.4.2");
        assertThat(result.ok()).isFalse();
        assertThat(String.join("\n", result.problems()))
                .contains("Event/EventSource needs one of [['Device', 'Client', 'Server'], 'Door']");
    }

    @Test
    void deviceAndDoorAreStillAlternativesIn342() {
        final XsltGenerator.Generated result = XsltGenerator.generate(withCommon(BASE, List.of(entry("""
                {"path": "EventSource/Door/Name", "value": "D1"}"""))), SCHEMA_342, "3.4.2");
        assertThat(result.ok()).isFalse();
        assertThat(String.join("\n", result.problems()))
                .contains("Event/EventSource: ['Device', 'Door'] are alternatives; an event has only one of them");
    }

    @Test
    void aClientAndADoorAreAlternativesIn342() {
        final XsltGenerator.Generated result = XsltGenerator.generate(withCommon(BASE, List.of(entry("""
                {"path": "EventSource/Client/IPAddress", "value": "10.0.0.1"}"""), entry("""
                {"path": "EventSource/Door/Name", "value": "D1"}"""))), SCHEMA_342, "3.4.2");
        assertThat(result.ok()).isFalse();
        assertThat(String.join("\n", result.problems()))
                .contains("Event/EventSource: ['Device', 'Client', 'Door'] are alternatives");
    }

    @Test
    void rackAndPositionGoTogetherInA410LocationAndTheEventsAreValid() {
        final XsltGenerator.Generated result = XsltGenerator.generate(withCommon(BASE, List.of(entry("""
                {"path": "EventSource/Device/Location/Rack", "value": "R1"}"""), entry("""
                {"path": "EventSource/Device/Location/Position", "value": "U12"}"""))), SCHEMA, "4.1.0");
        assertThat(result.ok()).as(String.valueOf(result.problems())).isTrue();
        final XmlElement events = transform(result.xslt(), RECORDS);
        assertThat(text(children(events, "Event").getFirst(), "EventSource/Device/Location/Position"))
                .isEqualTo("U12");
        assertThat(invalid(events, XSD)).as(XmlSerialiser.toXml(events)).isEmpty();
    }

    @Test
    void rackAndPositionGoTogetherInA352Location() {
        final XsltGenerator.Generated result = XsltGenerator.generate(withCommon(BASE, List.of(entry("""
                {"path": "EventSource/Device/Location/Rack", "value": "R1"}"""), entry("""
                {"path": "EventSource/Device/Location/Position", "value": "U12"}"""))), SCHEMA_352, "3.5.2");
        assertThat(result.ok()).as(String.valueOf(result.problems())).isTrue();
        assertThat(invalid(transform(result.xslt(), RECORDS), XSD_352)).isEmpty();
    }

    @Test
    void aDeskAndARackAreStillAlternativesIn410() {
        final XsltGenerator.Generated result = XsltGenerator.generate(withCommon(BASE, List.of(entry("""
                {"path": "EventSource/Device/Location/Desk", "value": "D7"}"""), entry("""
                {"path": "EventSource/Device/Location/Rack", "value": "R1"}"""))), SCHEMA, "4.1.0");
        assertThat(result.ok()).isFalse();
        assertThat(String.join("\n", result.problems()))
                .contains("Event/EventSource/Device/Location: ['Desk', 'Rack'] are alternatives");
    }

    private static Map<String, Object> entry(final String text) {
        return json(text);
    }

    private static TranslationMapping withCommon(final List<Map<String, Object>> base) {
        return withCommon(base, List.of());
    }

    private static TranslationMapping withCommon(final List<Map<String, Object>> base,
                                                 final List<Map<String, Object>> extra) {
        final List<Map<String, Object>> common = new ArrayList<>(base);
        common.addAll(extra);
        return mapping(with("common", common));
    }
}
