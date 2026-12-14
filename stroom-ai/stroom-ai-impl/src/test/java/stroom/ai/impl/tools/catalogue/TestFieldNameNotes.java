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

package stroom.ai.impl.tools.catalogue;

import stroom.ai.impl.tools.draft.LocalCheck;
import stroom.ai.impl.tools.generation.ModelReader;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.HeldSchemasWorld;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;

import static org.assertj.core.api.Assertions.assertThat;

/// Field-name notes (decided by the user 2026-12-01, decision 5; user note 5: a `SearchString` field on an event type
/// written as View): worth a look only, never refused, from the schema's own element names word for word.
class TestFieldNameNotes {

    private static final EventSchema SCHEMA = EventSchema.parse(HeldSchemasWorld.XSD_4_1_0);
    private static final TranslationMapping READING = CatalogueSample.reading("json", null, null, null, null, null,
            null);

    // Before (probe 1201FB): nothing said of any of them.
    @ParameterizedTest
    @ValueSource(strings = {"SearchString", "search_query", "ExportFormat", "PrintJob", "DeleteReason", "CopyTarget",
            "MoveDestination", "InstallPath", "event.SearchString"})
    void aDataFieldNamedWithAnotherActionElementIsWorthALook(final String field) {
        final CatalogueCheckResult check = check("View", field, n -> "value " + n, Map.of());

        assertThat(check.worthALookOf("View-Portal")).as(field).singleElement().asString()
                .contains("its Data field " + field + " is named with ", "an action element of its own",
                        "written as View");
        assertThat(check.refused()).isFalse();
    }

    // Decided by the user 2026-12-14: one note a field repeated one question 14 times over (14 Network* fields of
    // an event type written as Process), and again for each event type.
    @Test
    void theFieldsNamedWithOneOtherActionElementAreOneNote() {
        final List<String> fields = new ArrayList<>(List.of("NetworkId", "SearchString", "NetworkName"));
        for (int f = 0; f < 10; f++) {
            fields.add("NetworkPart" + (char) ('A' + f));
        }

        final List<String> notes = new FieldNameNotes(SCHEMA).dataFieldNotes("Process", fields, field -> true);

        assertThat(notes).containsExactly(
                "its Data fields NetworkId, NetworkName, NetworkPartA, NetworkPartB, NetworkPartC, NetworkPartD, "
                + "NetworkPartE, NetworkPartF, NetworkPartG, NetworkPartH and 2 others are named with Network, an "
                + "action element of its own, but its records are written as Process: worth a look whether they "
                + "are Network events",
                "its Data field SearchString is named with Search, an action element of its own, but its records "
                + "are written as Process: worth a look whether they are Search events");
        assertThat(new FieldNameNotes(SCHEMA).dataFieldNotes("Process", List.of("NetworkId", "NetworkName"),
                field -> true)).singleElement().asString().startsWith("its Data fields NetworkId and NetworkName are "
                                                                      + "named with Network");
    }

    @ParameterizedTest
    @ValueSource(strings = {"UploadName", "DownloadUrl", "LoginName", "QueryText", "ViewCount", "UpdatedAt",
            "CreatedBy", "Searcher"})
    void aNameNoActionElementIsWordForWordIsNotNoted(final String field) {
        // Upload, Download and Login are no element's names (no synonyms are read), Query is a child of Search, not of
        // View, View is its own, Updated and Created aren't Update and Create.
        assertThat(check("View", field, n -> "value " + n, Map.of()).worthALookOf("View-Portal")).as(field)
                .isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"SendBytes", "DeleteFlag", "ProcessId"})
    void aFieldOfNumbersOrFlagsIsNotNoted(final String field) {
        final IntFunction<Object> value = "DeleteFlag".equals(field)
                ? n -> n % 2 == 0
                : n -> 1000 + n;
        assertThat(check("View", field, value, Map.of()).worthALookOf("View-Portal")).as(field).isEmpty();
    }

    @Test
    void aDataFieldNamingAChildOfItsOwnActionElementFewOthersHaveIsWorthALook() {
        assertThat(check("Search", "QueryText", n -> "invoice " + n, Map.of()).worthALookOf("Search-Portal"))
                .singleElement().asString().contains("its Data field QueryText is named like Search/Query",
                        "whether that element means it");
        // User is a child of most action elements: it says nothing.
        assertThat(check("View", "UserAgent", n -> "Mozilla " + n, Map.of()).worthALookOf("View-Portal")).isEmpty();
    }

    @Test
    void aFieldKeptAsDataWithWhyIsAccountedForAndNotNoted() {
        assertThat(check("View", "SearchString", n -> "invoice " + n, Map.of("SearchString",
                "the portal's search box text: its records are page views")).worthALookOf("View-Portal")).isEmpty();
    }

    @Test
    void aConditionValueOrVerbNamingAnotherActionElementIsWorthALook() {
        // A deny written as Permit: Deny is a sibling of Permit under Network.
        final EventType denied = EventType.builder()
                .typeId("Allow-Traffic")
                .title("Traffic")
                .eventDetail("Network/Permit")
                .recognisedBy(List.of(way("kind", "deny")))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();
        final EventType verb = denied.copy().typeId("Deny-Traffic").recognisedBy(List.of(way("kind", "allow")))
                .build();

        final CatalogueCheckResult check = CatalogueCheck.check(catalogue(denied, verb), sample(List.of(
                Map.of("kind", "deny", "user", "u1"), Map.of("kind", "allow", "user", "u2"))), SCHEMA);

        // A plain reason saying how to change it (decided by the user 2026-12-11).
        assertThat(check.worthALookOf("Allow-Traffic")).containsExactly("recognised by kind 'deny', written as "
                                                                        + "Network/Permit: accept, or type "
                                                                        + "'Allow-Traffic as Deny'");
        assertThat(check.worthALookOf("Deny-Traffic")).containsExactly("named Deny, written as Network/Permit: "
                                                                       + "accept, or type 'Deny-Traffic as Deny'");
        assertThat(check.problems()).noneMatch(problem -> problem.problem().contains("written as"));
    }

    @Test
    void anEventTypeNamedAndRecognisedForAnotherActionElementHasOneReason() {
        // Seen in chat 220: Move-MailItems written as Update, recognised by Operation 'MoveToDeletedItems', had both
        // notes joined into one long cell (decided by the user 2026-12-11: one reason, saying how to change it).
        final EventType moved = EventType.builder()
                .typeId("Move-MailItems")
                .title("Mail moved")
                .eventDetail("Update")
                .recognisedBy(List.of(way("Operation", "MoveToDeletedItems")))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();

        final CatalogueCheckResult check = CatalogueCheck.check(catalogue(moved), sample(List.of(
                Map.of("Operation", "MoveToDeletedItems", "user", "u1"))), SCHEMA);

        assertThat(check.worthALookOf("Move-MailItems")).filteredOn(CatalogueCheck::isNamedOtherwise)
                .containsExactly("named Move, written as Update: accept, or type 'Move-MailItems as Move'");
    }

    // One event type, its records each holding the field (and a user, who acted).
    private static CatalogueCheckResult check(final String detail,
                                              final String field,
                                              final IntFunction<Object> value,
                                              final Map<String, String> kept) {
        final List<Map<String, Object>> records = new ArrayList<>();
        for (int n = 0; n < 4; n++) {
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("kind", "portal");
            record.put("user", "u" + n);
            if (field.startsWith("event.")) {
                record.put("event", Map.of(field.substring("event.".length()), value.apply(n)));
            } else {
                record.put(field, value.apply(n));
            }
            records.add(record);
        }
        final EventType type = EventType.builder()
                .typeId(detail + "-Portal")
                .title(detail + " portal")
                .eventDetail(detail)
                .actor("user")
                .recognisedBy(List.of(way("kind", "portal")))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .keptAsData(kept)
                .build();
        return CatalogueCheck.check(catalogue(type), sample(records), SCHEMA);
    }

    private static CatalogueSample sample(final List<Map<String, Object>> records) {
        final List<String> lines = records.stream().map(ToolJson::dumps).toList();
        return CatalogueSample.read(READING, String.join("\n", lines), null, LocalCheck.JSON_PARSER_CUT, null);
    }

    private static Catalogue catalogue(final EventType... types) {
        return new Catalogue(List.of(types), Catalogue.CatchAll.PROPOSED, Catalogue.Scope.NONE);
    }

    private static Way way(final String field, final String value) {
        return Way.read(new ModelReader(), Map.of("when", List.of(Map.of("field", field, "equals", value))),
                List.of());
    }
}
