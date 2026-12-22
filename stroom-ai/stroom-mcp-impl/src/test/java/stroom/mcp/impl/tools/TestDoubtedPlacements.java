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

import stroom.ai.impl.tools.catalogue.Catalogue;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestDoubtedPlacements {

    @Test
    void onlyThoseNeitherPlacedNorKeptAsDataNorDecidedAreOpen() {
        final Map<String, Object> confirming = marks(
                entry("Logon Outcome/Description", "Logon", "level", "Outcome/Description"),
                entry("Logon User/Id", "Logon", "user", "User/Id"),
                entry("Logon Outcome/Reason", "Logon", "reason", "Outcome/Reason"),
                entry("Gone Outcome/Reason", "Gone", "reason", "Outcome/Reason"));
        // user placed elsewhere by the agent, reason kept as Data with why, Gone no longer catalogued.
        final Catalogue catalogue = catalogue(List.of(Map.of("path", "User/Name", "field", "user")),
                Map.of("reason", "Free text"));

        assertThat(DoubtedPlacements.open(confirming, catalogue))
                .extracting(DoubtedPlacements.Doubted::key)
                .containsExactly("Logon Outcome/Description");
        // Left as Data by the user, or refused when applied: not asked again.
        assertThat(DoubtedPlacements.open(DoubtedPlacements.leftAsData(confirming,
                List.of("Logon Outcome/Description")), catalogue)).isEmpty();
        assertThat(DoubtedPlacements.open(DoubtedPlacements.applied(confirming, List.of(),
                Map.of("Logon Outcome/Description", "refused")), catalogue)).isEmpty();
    }

    @Test
    void theDocumentationListsThoseNotPlacedByNowWithWhyAndAnyRefusal() {
        final Map<String, Object> confirming = DoubtedPlacements.applied(marks(
                entry("Logon Outcome/Description", "Logon", "level", "Outcome/Description"),
                entry("Logon User/Id", "Logon", "user", "User/Id"),
                entry("Logon Outcome/Reason", "Logon", "reason", "Outcome/Reason")),
                List.of(), Map.of("Logon Outcome/Reason", "the check refuses it"));
        final Catalogue catalogue = catalogue(List.of(Map.of("path", "User/Id", "field", "user")), Map.of());

        assertThat(DoubtedPlacements.notAppliedByType(confirming, catalogue)).containsExactly(Map.entry("Logon",
                List.of("level -> Outcome/Description (Doubtful)",
                        "reason -> Outcome/Reason (Doubtful; not applied: the check refuses it)")));
        assertThat(DoubtedPlacements.notAppliedByType(Map.of(), catalogue)).isEmpty();
        assertThat(DoubtedPlacements.notAppliedByType(confirming, null)).isEmpty();
    }

    @Test
    void theTableAndTheFormsWordsArePlain() {
        final List<DoubtedPlacements.Doubted> open = DoubtedPlacements.open(marks(
                entry("Logon Outcome/Description", "Logon", "level | odd", "Outcome/Description")),
                catalogue(List.of(), Map.of()));

        assertThat(DoubtedPlacements.table(open)).contains("| Event type | Field | Suggested element | Why it's "
                                                           + "doubtful |", "| `Logon` | level \\| odd | "
                                                                           + "Outcome/Description | Doubtful |");
        assertThat(DoubtedPlacements.message(1)).doesNotContain("|", "**");
        assertThat(DoubtedPlacements.answers(3)).containsExactly("Apply all 3 (recommended)", "Leave them as Data",
                "Give corrections");
        // Giving corrections shows the box they're typed in.
        assertThat(DoubtedPlacements.CORRECTIONS_BOX.option()).isEqualTo(DoubtedPlacements.CORRECTIONS);
    }

    @SafeVarargs
    private static Map<String, Object> marks(final Map<String, Object>... entries) {
        final Map<String, Object> checking = new LinkedHashMap<>();
        for (final Map<String, Object> one : entries) {
            checking.put(String.valueOf(one.get("key")), one.get("entry"));
        }
        return Map.of(CatalogueEventTypesTool.PLACEMENTS_TO_CHECK, checking);
    }

    private static Map<String, Object> entry(final String key,
                                             final String typeId,
                                             final String field,
                                             final String path) {
        return Map.of("key", key, "entry", Map.of(DoubtedPlacements.PLACEMENT, typeId + ": " + field + " -> " + path,
                DoubtedPlacements.WHY, "Doubtful", DoubtedPlacements.FIELD, field, DoubtedPlacements.CHANGE,
                Map.of("op", "change", "type_id", typeId, "placements", List.of(Map.of("path", path, "field",
                        field)))));
    }

    private static Catalogue catalogue(final List<Map<String, Object>> placements, final Map<String, String> kept) {
        final Map<String, Object> logon = new LinkedHashMap<>(Map.of("type_id", "Logon", "title", "Logon",
                "description", "A logon.", "event_detail", "Authenticate", "action", "Logon", "recognised_by",
                List.of(Map.of("when", List.of(Map.of("field", "Operation", "equals", "Logon")), "names", List.of())),
                "basis", "agent_knowledge", "confidence", "high"));
        logon.put("placements", placements);
        logon.put("kept_as_data", kept);
        return Catalogue.fromJson(Map.of("event_types", List.of(logon)));
    }
}
