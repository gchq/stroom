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
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestUnaccountedData {

    @Test
    void eachTypedEventTypesFieldsAreKeptByNameAndThoseNoLongerToAccountForTakenOut() {
        final Map<String, Object> first = UnaccountedData.withChecked(Map.of("other", "kept"), check(Map.of(
                "Logon", List.of("event.Members (37/37, e.g. 'li.wei@contoso.example')", "level (2/37)"),
                "Logoff", List.of("reason (1/1)"))));

        assertThat(first).containsEntry("other", "kept");
        assertThat(first.get(UnaccountedData.KEY)).isEqualTo(Map.of("Logon", List.of("event.Members", "level"),
                "Logoff", List.of("reason")));
        // Logoff accounted for since, Logon not typed by this check: Logoff taken out, Logon kept as it was.
        final Map<String, List<String>> next = new LinkedHashMap<>();
        next.put("Logoff", null);
        final Map<String, Object> second = UnaccountedData.withChecked(first, check(next));
        assertThat(second.get(UnaccountedData.KEY)).isEqualTo(Map.of("Logon", List.of("event.Members", "level")));
        assertThat(UnaccountedData.withChecked(first, null)).isSameAs(first);
    }

    @Test
    void theDocumentationLeavesOutThosePlacedKeptWithWhySuggestedOrOfEventTypesGone() {
        final Map<String, Object> confirming = new LinkedHashMap<>();
        confirming.put(UnaccountedData.KEY, Map.of("Logon", List.of("level", "user", "reason", "attrs", "note",
                        "props"),
                "Gone", List.of("level")));
        // level doubted and suggested, not applied: listed there, not again.
        confirming.put(CatalogueEventTypesTool.PLACEMENTS_TO_CHECK, Map.of("Logon Outcome/Description", Map.of(
                DoubtedPlacements.PLACEMENT, "Logon: level -> Outcome/Description", DoubtedPlacements.WHY, "Doubtful",
                DoubtedPlacements.FIELD, "level", DoubtedPlacements.CHANGE, Map.of("op", "change", "type_id",
                        "Logon", "placements", List.of(Map.of("path", "Outcome/Description", "field", "level"))))));
        // user placed, reason kept as Data with why, a pair of attrs and a property of props placed by name.
        final Catalogue catalogue = catalogue(List.of(Map.of("path", "User/Id", "field", "user"),
                Map.of("path", "Outcome/Reason", "pair", Map.of("list", "attrs", "name", "why")),
                Map.of("path", "User/Name", "change", Map.of("list", "props", "name", "UPN"))),
                Map.of("reason", "Free text"));

        assertThat(UnaccountedData.byType(confirming, catalogue)).containsExactly(Map.entry("Logon",
                List.of("note")));
        assertThat(UnaccountedData.byType(Map.of(), catalogue)).isEmpty();
        assertThat(UnaccountedData.byType(confirming, null)).isEmpty();
    }

    @Test
    void aLinesFieldIsItsNameWithoutItsFillOrExample() {
        assertThat(UnaccountedData.fieldOfLine("event.Members (37/37, e.g. 'a (b)')")).isEqualTo("event.Members");
        assertThat(UnaccountedData.fieldOfLine("event.Members")).isEqualTo("event.Members");
    }

    private static CatalogueCheckResult check(final Map<String, List<String>> data) {
        final Map<String, CatalogueCheckResult.Typing> typing = new LinkedHashMap<>();
        data.forEach((typeId, lines) -> typing.put(typeId, new CatalogueCheckResult.Typing(0, lines == null
                ? 0
                : lines.size(), Map.of(), 0, lines == null
                ? null
                : new CatalogueCheckResult.DataToAccount(lines, List.of(), List.of(), "Authenticate", List.of(),
                        Map.of()))));
        return new CatalogueCheckResult(Map.of(), List.of(), CatalogueCheckResult.Uncatalogued.NONE,
                CatalogueCheckResult.Unparsed.NONE, List.of(), List.of(), List.of(), List.of(), List.of(), typing);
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
