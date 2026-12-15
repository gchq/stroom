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

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// A draft's rules a page at a time, by event type (decided by the user, 2026-12-15).
class TestDraftPages {

    @Test
    void anEventTypeIsNamedByItsFixedTypeIdElseByItsRulesName() {
        assertThat(DraftPages.typeName(rule("logon", "Authenticate-Logon", 0))).isEqualTo("Authenticate-Logon");
        final Map<String, Object> fromField = new LinkedHashMap<>();
        fromField.put("name", "command");
        fromField.put("fields", List.of(Map.of("path", "EventDetail/TypeId", "field", "event_type")));
        assertThat(DraftPages.typeName(fromField)).isEqualTo("command");
    }

    @Test
    void theListingGivesEachEventTypeOnceWithItsRulesAndDataCounted() {
        final Map<String, Object> listed = DraftPages.listing(mapping());

        assertThat(listed).containsExactly(
                Map.entry("Authenticate-Logon", "2 rules, 7 Data"),
                Map.entry("Authenticate-Logoff", "1 rule, 1 Data"),
                Map.entry("Unknown", "1 rule, 0 Data"));
    }

    @Test
    void onlyTheNamedEventTypesRulesAreGivenInTheMappingsOrder() {
        final List<Map<String, Object>> rules = DraftPages.rulesOf(mapping(), List.of("Unknown",
                "Authenticate-Logon"), "acme-v1");

        assertThat(rules).extracting(rule -> rule.get("name"))
                .containsExactly("logon", "logon_vpn", "uncatalogued");
    }

    @Test
    void aRulesOwnNameAndAnyCaseAreTakenToo() {
        assertThat(DraftPages.rulesOf(mapping(), List.of("logon_vpn"), null))
                .extracting(rule -> rule.get("name")).containsExactly("logon_vpn");
        assertThat(DraftPages.rulesOf(mapping(), List.of("authenticate-logoff"), null))
                .extracting(rule -> rule.get("name")).containsExactly("logoff");
    }

    @Test
    void anUnknownNameIsRefusedNamingTheClosest() {
        assertThatThrownBy(() -> DraftPages.rulesOf(mapping(), List.of("Authenticate-Logn"), "acme-v1"))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageStartingWith("No event type 'Authenticate-Logn' in the draft of build 'acme-v1'; "
                                        + "closest: Authenticate-Logon");
    }

    @Test
    void anUnknownNameLikeNoneIsRefusedListingTheFirstEventTypes() {
        final List<Map<String, Object>> many = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            many.add(rule("type" + i, "Process-Code" + i, 0));
        }

        assertThatThrownBy(() -> DraftPages.rulesOf(Map.of("events", many), List.of("zzzz"), null))
                .isInstanceOf(ToolRefusal.class)
                .hasMessage("No event type 'zzzz' in the draft; its event types include: Process-Code0, type0, "
                            + "Process-Code1, type1, Process-Code2.");
    }

    @Test
    void namesAreStrippedWithoutBlanksOrRepeats() {
        assertThat(DraftPages.names(List.of(" Logon ", "", "Logon", "Logoff"))).containsExactly("Logon", "Logoff");
    }

    @Test
    void withNoDraftTheRefusalSaysToDraftFirst() {
        assertThat(DraftPages.noDraft("acme-v1")).isEqualTo("No draft is held for build 'acme-v1': draft first "
                                                            + "(draft_translation_mapping without event_types).");
        assertThat(DraftPages.noDraft(null)).startsWith("No draft is held for this session: draft first");
    }

    // Two ways of logon (2 Data, then 2 + 3), logoff (1 Data), and the catch-all.
    private static Map<String, Object> mapping() {
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("common", List.of(Map.of("path", "EventTime/TimeCreated", "field", "time")));
        final Map<String, Object> vpn = rule("logon_vpn", "Authenticate-Logon", 2);
        vpn.put("data", List.of("a", "b", "c"));
        mapping.put("events", List.of(rule("logon", "Authenticate-Logon", 2), vpn,
                rule("logoff", "Authenticate-Logoff", 1), rule("uncatalogued", "Unknown", 0)));
        return mapping;
    }

    private static Map<String, Object> rule(final String name, final String typeId, final int data) {
        final List<Map<String, Object>> fields = new ArrayList<>();
        fields.add(Map.of("path", "EventDetail/TypeId", "value", typeId));
        for (int i = 0; i < data; i++) {
            fields.add(Map.of("path", "EventDetail/Authenticate/Data", "data_name", "d" + i, "field", "d" + i));
        }
        final Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("name", name);
        rule.put("fields", fields);
        return rule;
    }
}
