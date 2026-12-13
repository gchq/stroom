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

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/// The quality rules over step_sample's stepped Events: seen in a colleague's onboarding test (2026-12-11), every
/// record's Device held only empty elements, and nothing said so before processing.
class TestSteppedQuality {

    @Test
    void aDeviceOfEmptyLeavesBlocksWithCountsByEventType() {
        final SteppedQuality quality = new SteppedQuality();
        for (int i = 0; i < 3; i++) {
            quality.add("7:" + i, event(i < 2
                    ? "Logon"
                    : "Logoff", "<Device><HostName/><IPAddress/></Device>", "2026-01-01T00:00:00.000Z"));
        }
        quality.add("7:3", event("Logon", "<Device><HostName>h1</HostName></Device>", "2026-01-01T00:00:00.000Z"));

        final Map<String, Object> group = quality.blocking("translationFilter");

        assertThat(group).isNotNull();
        assertThat(group.get("reason")).isEqualTo(SteppedQuality.REASON);
        assertThat(group.get("records")).isEqualTo(List.of("7:0", "7:1", "7:2"));
        final Map<String, Object> result = new LinkedHashMap<>();
        quality.addTo(result);
        assertThat(result.get(SteppedQuality.EVENT_QUALITY)).isEqualTo(List.of(
                "EventSource/Device: no value in 3 of 4 records (Logon 2, Logoff 1)"));
        // What the next save asks a fallback for (decided by the user 2026-12-12).
        assertThat(quality.emptyEventSource()).isEqualTo(Map.of("Device", 3));
    }

    @Test
    void anEmptyTimeOrSystemNameBlocksAndOtherFindingsAreReportedOnly() {
        final SteppedQuality quality = new SteppedQuality();
        quality.add("7:0", "<Events xmlns=\"event-logging:3\"><Event><EventTime><TimeCreated/></EventTime>"
                           + "<EventSource><System><Name/><Environment>Prod</Environment></System>"
                           + "<Generator>g</Generator><Device><HostName>h</HostName></Device>"
                           + "<User><Id/></User></EventSource><EventDetail><TypeId>Logon</TypeId>"
                           + "<Authenticate/></EventDetail></Event></Events>");

        final Map<String, Object> result = new LinkedHashMap<>();
        quality.addTo(result);

        assertThat(String.valueOf(quality.blocking("x").get("examples")))
                .contains("EventTime/TimeCreated: empty_element in 1 of 1 records (Logon 1)")
                .contains("EventSource/System/Name: empty_element in 1 of 1 records (Logon 1)")
                .doesNotContain("User/Id");
        // Blocking first; an optional element's empty value reported, not blocking; an empty TimeCreated or
        // System/Name said once, as empty.
        assertThat(result.get(SteppedQuality.EVENT_QUALITY)).isEqualTo(List.of(
                "EventTime/TimeCreated: empty_element in 1 of 1 records (Logon 1)",
                "EventSource/System/Name: empty_element in 1 of 1 records (Logon 1)",
                "EventSource/User/Id: empty_element in 1 of 1 records (Logon 1)",
                "EventDetail/Authenticate: empty_element in 1 of 1 records (Logon 1)"));
        // Only the required EventSource elements: not EventTime's, nor an optional one's.
        assertThat(quality.emptyEventSource()).isEqualTo(Map.of("System/Name", 1));
    }

    @Test
    void wellFilledEventsOrNoEventsSayNothing() {
        final SteppedQuality quality = new SteppedQuality();
        quality.add("7:0", event("Logon", "<Device><HostName>h1</HostName></Device>", "2026-01-01T00:00:00.000Z"));
        quality.add("7:1", "<Events xmlns=\"event-logging:3\"/>");
        quality.add("7:2", "not xml <");

        final Map<String, Object> result = new LinkedHashMap<>();
        quality.addTo(result);

        assertThat(quality.blocking("x")).isNull();
        assertThat(result).isEmpty();
    }

    @Test
    void aRequiredEventSourceElementTheSchemaSaysIsMissingIsKeptForAFallback() {
        // The generator leaves an empty element out, so stepping blocks on the schema's error, not on an empty
        // element, and the save never asked a fallback (decided by the user 2026-12-12: read from the schema).
        final SteppedQuality quality = new SteppedQuality(output -> Optional.of(TranslationWorld.SCHEMA));
        final String noDevice = event("Logon", "", "2026-01-01T00:00:00.000Z");
        final List<String> expected = List.of("Invalid content was found starting with element '{EventDetail}'. "
                                              + "One of '{Device}' is expected.");
        quality.add("7:0", noDevice, expected);
        quality.add("7:1", noDevice, List.of("The content of element 'EventSource' is not complete. One of "
                                             + "'{\"event-logging:3\":Device}' is expected."));
        // A record with its Device, or one whose error names an element it writes: not missing.
        quality.add("7:2", event("Logon", "<Device><HostName>h1</HostName></Device>", "2026-01-01T00:00:00.000Z"),
                expected);
        quality.add("7:3", noDevice, List.of("Invalid content was found starting with element 'Junk'"));

        assertThat(quality.emptyEventSource()).isEqualTo(Map.of("Device", 2));
        // The schema's error blocks it already: no group of its own.
        assertThat(quality.blocking("x")).isNull();
    }

    @Test
    void aRequiredSystemLeftOutIsKeptAsItsRequiredChildren() {
        final SteppedQuality quality = new SteppedQuality(output -> Optional.of(TranslationWorld.SCHEMA));
        quality.add("7:0", "<Events xmlns=\"event-logging:3\"><Event><EventTime><TimeCreated>2026-01-01T00:00:00.000Z"
                           + "</TimeCreated></EventTime><EventSource><Generator>g</Generator><Device><HostName>h"
                           + "</HostName></Device></EventSource></Event></Events>",
                List.of("Invalid content was found starting with element '{Generator}'. One of '{System}' is "
                        + "expected."));

        // Each element the schema requires below it.
        assertThat(quality.emptyEventSource()).isEqualTo(Map.of("System/Name", 1, "System/Environment", 1));
    }

    @Test
    void anOutputThatIsNotEventsIsNeverReadForMissingElements() {
        // An indexing pipeline's records, a reference loader's, a CEF forwarder's lines: untouched.
        final SteppedQuality quality = new SteppedQuality(output -> Optional.of(TranslationWorld.SCHEMA));
        final List<String> expected = List.of("One of '{Device}' is expected.");
        quality.add("7:0", "<records xmlns=\"records:2\"><record><data name=\"Device\" value=\"\"/></record>"
                           + "</records>", expected);
        quality.add("7:1", "<referenceData xmlns=\"reference-data:2\"><reference><map>m</map></reference>"
                           + "</referenceData>", expected);
        quality.add("7:2", "<Line xmlns=\"event-logging:3\">CEF:0|x</Line>", expected);

        assertThat(quality.emptyEventSource()).isEmpty();
        assertThat(quality.blocking("x")).isNull();
    }

    @Test
    void theElementsEveryEventFillsAreSaidFilled() {
        // What step_records and step_pipeline clear from a build's empty findings (decided by the user 2026-12-13):
        // an element filled in every Event, by its text, a child's or an attribute.
        final SteppedQuality quality = new SteppedQuality();
        quality.add("7:0", event("Logon", "<Device><HostName>h1</HostName><IPAddress/></Device>",
                "2026-01-01T00:00:00.000Z"));
        quality.add("7:1", event("Logon", "<Device><HostName>h2</HostName><MACAddress>m</MACAddress></Device>",
                "2026-01-01T00:00:00.000Z"));

        assertThat(quality.filledEventSource()).containsExactlyInAnyOrder("System", "System/Name",
                "System/Environment", "Generator", "Device", "Device/HostName");
    }

    @Test
    void anElementOneEventLeavesEmptyIsNotSaidFilled() {
        final SteppedQuality quality = new SteppedQuality();
        quality.add("7:0", event("Logon", "<Device><HostName>h1</HostName></Device>", "2026-01-01T00:00:00.000Z"));
        quality.add("7:1", event("Logon", "<Device><HostName/></Device>", "2026-01-01T00:00:00.000Z"));

        assertThat(quality.filledEventSource()).doesNotContain("Device", "Device/HostName").contains("System/Name");
        assertThat(quality.emptyEventSource()).isEqualTo(Map.of("Device", 1));
    }

    @Test
    void nothingIsSaidFilledWhereNoEventWasChecked() {
        final SteppedQuality quality = new SteppedQuality();
        quality.add("7:0", "<records/>");

        assertThat(quality.filledEventSource()).isEmpty();
    }

    private static String event(final String typeId, final String device, final String time) {
        return "<Events xmlns=\"event-logging:3\"><Event><EventTime><TimeCreated>" + time + "</TimeCreated>"
               + "</EventTime><EventSource><System><Name>S</Name><Environment>Prod</Environment></System>"
               + "<Generator>g</Generator>" + device + "</EventSource><EventDetail><TypeId>" + typeId
               + "</TypeId><Authenticate><Action>Logon</Action></Authenticate></EventDetail></Event></Events>";
    }
}
