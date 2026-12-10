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
import stroom.ai.impl.tools.generation.Extraction;
import stroom.ai.impl.tools.generation.ModelReader;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.HeldSchemasWorld;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// How the catalogue's typing counts an event type's fields (root cause D, external test note 6, 2026-12-01): fields
/// held in json_fields and read by extractions are the records' fields, an extraction's source text is no Data field
/// once read into its parts, and what the rule its translation starts from writes at elements of their own (the
/// build's mapping's, else the draft's) is typed.
class TestPlacementCheckTyping {

    private static final EventSchema SCHEMA = EventSchema.parse(HeldSchemasWorld.XSD_4_1_0);
    private static final Extraction BODY = new Extraction("body", null,
            "^User (\\S+) - Client_ip (\\S+) - Vserver (\\S+) - Resource (\\S+) - Group (\\S+)$",
            List.of("user", "client_ip", "vserver", "resource", "group"), "", null);
    private static final TranslationMapping READING = CatalogueSample.reading("json", null, null, null, null, null,
            List.of(BODY));

    // json_fields: a placed key inside the held JSON is typed, and the held text itself is not Data.
    @Test
    void heldJsonKeyPlacedIsTypedAndTheHeldTextIsNotData() {
        final TranslationMapping reading = CatalogueSample.reading("json", null, null, List.of("message"), null,
                null, null);
        final List<String> lines = new ArrayList<>();
        for (int n = 0; n < 4; n++) {
            final String message = ToolJson.dumps(Map.of("op", "view", "doc", "Doc" + n, "who", "u" + n));
            lines.add(ToolJson.dumps(Map.of("message", message)));
        }
        final EventType view = type("View-Doc", "View", "message.op", "view", "message.who",
                List.of(placement("Document/Title", "message.doc")));
        final CatalogueSample sample = sample(reading, lines);
        final CatalogueCheckResult check = check(sample, CatalogueCheck.Drafted.NONE, view);
        final CatalogueCheckResult.Typing typing = check.typing().get("View-Doc");
        assertThat(check.problems()).isEmpty();
        // who (actor) and doc typed; op is the vendor code; message itself is the held text, not a field.
        assertThat(typing.typed()).isEqualTo(2);
        assertThat(typing.data()).isEqualTo(1);
    }

    // extract: the source text whose parts are all extracted and placed is not itself Data.
    @Test
    void extractSourceTextIsNotDataOnceItsPartsArePlaced() {
        final Extraction body = new Extraction("body", null, "^(\\S+) opened (\\S+)$", List.of("user", "doc"), "",
                null);
        final TranslationMapping reading = CatalogueSample.reading("json", null, null, null, null, null,
                List.of(body));
        final List<String> lines = new ArrayList<>();
        for (int n = 0; n < 4; n++) {
            lines.add(ToolJson.dumps(Map.of("kind", "open", "body", "u" + n + " opened Doc" + n)));
        }
        final EventType view = type("View-Doc", "View", "kind", "open", "user",
                List.of(placement("Document/Title", "doc")));
        final CatalogueSample sample = sample(reading, lines);
        final CatalogueCheckResult.Typing typing = check(sample, CatalogueCheck.Drafted.NONE, view).typing()
                .get("View-Doc");
        assertThat(typing.typed()).isEqualTo(2);
        // Data is kind alone (the vendor code recognising it, Data by design); body is the extraction's source, read
        // in full by its parts.
        assertThat(typing.data()).as("body is the extraction's source, read in full by its parts").isEqualTo(1);
    }

    // The draft's own rule typing fields at schema elements: credited as typed.
    @Test
    void draftRuleTypedFieldsAreCreditedAsTyped() {
        final TranslationMapping reading = CatalogueSample.reading("json", null, null, null, null, null, null);
        final List<String> lines = new ArrayList<>();
        for (int n = 0; n < 4; n++) {
            lines.add(ToolJson.dumps(Map.of("kind", "open", "user", "u" + n, "doc", "Doc" + n, "ip", "192.0.2." + n,
                    "host", "h" + n, "client", "c" + n)));
        }
        final EventType view = type("View-Doc", "View", "kind", "open", null, List.of());
        final Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("name", "open");
        rule.put("when", List.of(Map.of("field", "kind", "equals", "open")));
        rule.put("fields", List.of(
                Map.of("path", "EventDetail/TypeId", "value", "View-Doc"),
                Map.of("path", "EventSource/User/Id", "field", "user"),
                Map.of("path", "EventSource/Client/IPAddress", "field", "ip"),
                Map.of("path", "EventSource/Device/HostName", "field", "host"),
                Map.of("path", "EventSource/Client/Name", "field", "client"),
                Map.of("path", "EventDetail/View/Document/Title", "field", "doc")));
        final CatalogueCheck.Drafted drafted = CatalogueCheck.Drafted.of(Map.of("events", List.of(rule)));
        final CatalogueCheckResult.Typing typing = check(sample(reading, lines), drafted, view).typing()
                .get("View-Doc");
        assertThat(typing.typed()).isEqualTo(5);
        assertThat(typing.toAccount()).isNull();
    }

    // The same fields in the draft's common entries: not counted either way (common to every event).
    @Test
    void draftCommonFieldsAreLeftOutOfTheCount() {
        final TranslationMapping reading = CatalogueSample.reading("json", null, null, null, null, null, null);
        final List<String> lines = new ArrayList<>();
        for (int n = 0; n < 4; n++) {
            lines.add(ToolJson.dumps(Map.of("kind", "open", "user", "u" + n, "ip", "192.0.2." + n, "host", "h" + n,
                    "client", "c" + n, "doc", "Doc" + n)));
        }
        final EventType view = type("View-Doc", "View", "kind", "open", null,
                List.of(placement("Document/Title", "doc")));
        final CatalogueCheck.Drafted drafted = CatalogueCheck.Drafted.of(Map.of("common", List.of(
                Map.of("path", "EventSource/User/Id", "field", "user"),
                Map.of("path", "EventSource/Client/IPAddress", "field", "ip"),
                Map.of("path", "EventSource/Device/HostName", "field", "host"),
                Map.of("path", "EventSource/Client/Name", "field", "client"))));
        final CatalogueCheckResult.Typing typing = check(sample(reading, lines), drafted, view).typing()
                .get("View-Doc");
        // kind alone, the vendor code (Data by design).
        assertThat(typing.data()).isEqualTo(1);
        assertThat(typing.typed()).isEqualTo(1);
    }

    @Test
    void extractedFieldsPlacedInTheCatalogueAreTyped() {
        final EventType launch = launch(List.of(placement("Resource/Name", "resource"),
                placement("Resource/Type", "group")), "user");

        final CatalogueCheckResult check = bodyCheck(launch, CatalogueCheck.Drafted.NONE);

        // Not refused as "a field no record has": the extraction's fields are the records' fields here.
        assertThat(check.problems()).isEmpty();
        final CatalogueCheckResult.Typing typing = check.typing().get("View-Resource");
        // user (who acted), resource and group typed.
        assertThat(typing.typed()).isEqualTo(3);
    }

    @Test
    void extractedFieldsTheDraftsRulesWriteAtSchemaElementsAreNotCountedAsData() {
        // The event type places nothing; the draft's own rule writes each extracted field at its element.
        final EventType launch = launch(List.of(), null);
        final Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("name", "launch");
        rule.put("when", List.of(Map.of("field", "body", "starts_with", "User ")));
        rule.put("fields", List.of(
                Map.of("path", "EventDetail/TypeId", "value", "View-Resource"),
                Map.of("path", "EventSource/User/Id", "field", "user"),
                Map.of("path", "EventSource/Client/IPAddress", "field", "client_ip"),
                Map.of("path", "EventSource/Device/IPAddress", "field", "vserver"),
                Map.of("path", "EventDetail/View/Resource/Name", "field", "resource"),
                Map.of("path", "EventDetail/View/Resource/Type", "field", "group")));
        final CatalogueCheck.Drafted drafted = CatalogueCheck.Drafted.of(Map.of("events", List.of(rule)));

        final CatalogueCheckResult.Typing typing = bodyCheck(launch, drafted).typing().get("View-Resource");

        // Before: typed 0, every field (the five extracted and the body itself) Data, with the note "most of its
        // fields are kept as Data (6 of 6; typed: 0)".
        assertThat(typing.typed()).isEqualTo(5);
        assertThat(typing.data()).isZero();
        assertThat(typing.toAccount()).isNull();
    }

    @Test
    void everyDataFieldIsListedToAccountForWhateverTheirShare() {
        // External test note 4 (2026-12-01): four Data fields beside two typed said nothing, under the old note's 5
        // and 80%. Each is listed with its fill rate and an example until placed or kept as Data with why.
        final TranslationMapping reading = CatalogueSample.reading("json", null, null, null, null, null, null);
        final List<String> lines = new ArrayList<>();
        for (int n = 0; n < 4; n++) {
            lines.add(ToolJson.dumps(Map.of("event", Map.of("Operation", "Launch", "User", "u" + n, "Resource",
                    "Desktop" + n, "Remote_ip_address", "192.0.2." + n, "Vserver_ip", "198.51.100." + n, "Nat_ip",
                    "203.0.113." + n, "Client_type", "Receiver"))));
        }
        final EventType launch = type("View-Resource", "View", "event.Operation", "Launch", "event.User",
                List.of(placement("Resource/Name", "event.Resource")));

        final CatalogueCheckResult check = check(sample(reading, lines), CatalogueCheck.Drafted.NONE, launch);
        final CatalogueCheckResult.Typing typing = check.typing().get("View-Resource");

        assertThat(typing.data()).as("the four and the vendor's code").isEqualTo(5);
        assertThat(typing.toAccount().data()).containsExactlyInAnyOrder("event.Remote_ip_address (4/4, e.g. "
                                                                        + "'192.0.2.0')",
                "event.Vserver_ip (4/4, e.g. '198.51.100.0')", "event.Nat_ip (4/4, e.g. '203.0.113.0')",
                "event.Client_type (4/4, e.g. 'Receiver')");
        assertThat(check.refused()).isFalse();
        assertThat(check.worthALookOf("View-Resource")).isEmpty();
    }

    @Test
    void everyDataFieldToAccountForIsListedInTheSavedListing() {
        // Chat 211: the list was cut at 12 and "... N more" in the saved listing too, and the agent read raw records
        // some 12 times to find the rest it had to place or keep as Data.
        final TranslationMapping reading = CatalogueSample.reading("json", null, null, null, null, null, null);
        final List<String> lines = new ArrayList<>();
        for (int n = 0; n < 4; n++) {
            final Map<String, Object> event = new LinkedHashMap<>();
            event.put("Operation", "Launch");
            event.put("User", "u" + n);
            for (int f = 0; f < 30; f++) {
                event.put("Field" + f, "value" + f + "x" + n);
            }
            lines.add(ToolJson.dumps(Map.of("event", event)));
        }
        final EventType launch = type("View-Resource", "View", "event.Operation", "Launch", "event.User",
                List.of(placement("Resource/Name", "event.Field0")));

        final CatalogueCheckResult check = check(sample(reading, lines), CatalogueCheck.Drafted.NONE, launch);

        assertThat(check.typing().get("View-Resource").toAccount().data()).hasSize(29)
                .noneMatch(entry -> entry.contains("more"));
        final String full = String.valueOf(check.toFullJson().get("typing"));
        for (int f = 1; f < 30; f++) {
            assertThat(full).contains("event.Field" + f + " (4/4");
        }
        final String shown = String.valueOf(check.toJson().get("typing"));
        assertThat(shown).contains("… 17 more: the saved listing")
                .contains("check.typing.View-Resource.to_account.data");
    }

    private static CatalogueCheckResult bodyCheck(final EventType type, final CatalogueCheck.Drafted drafted) {
        final List<String> lines = new ArrayList<>();
        for (int n = 0; n < 6; n++) {
            lines.add(ToolJson.dumps(Map.of("body", "User u" + n + " - Client_ip 192.0.2." + n + " - Vserver "
                                                     + "198.51.100." + n + " - Resource Desktop" + n + " - Group "
                                                     + "Staff" + n)));
        }
        final CatalogueSample sample = CatalogueSample.read(READING, String.join("\n", lines), null,
                LocalCheck.JSON_PARSER_CUT, null);
        return CatalogueCheck.check(new Catalogue(List.of(type), Catalogue.CatchAll.PROPOSED, Catalogue.Scope.NONE),
                sample, SCHEMA, drafted);
    }

    private static EventType launch(final List<Map<String, Object>> placements, final String actor) {
        return EventType.builder()
                .typeId("View-Resource")
                .title("View Resource")
                .eventDetail("View")
                .actor(actor)
                .recognisedBy(List.of(Way.read(new ModelReader(), Map.of("when", List.of(Map.of("field", "body",
                        "starts_with", "User "))), List.of())))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .placements(placements.stream().map(entry -> Placement.read(new ModelReader(), entry, List.of()))
                        .toList())
                .build();
    }

    private static CatalogueSample sample(final TranslationMapping reading, final List<String> lines) {
        return CatalogueSample.read(reading, String.join("\n", lines), null, LocalCheck.JSON_PARSER_CUT, null);
    }

    private static CatalogueCheckResult check(final CatalogueSample sample,
                                              final CatalogueCheck.Drafted drafted,
                                              final EventType... types) {
        return CatalogueCheck.check(new Catalogue(List.of(types), Catalogue.CatchAll.PROPOSED, Catalogue.Scope.NONE),
                sample, SCHEMA, drafted);
    }

    private static EventType type(final String typeId,
                                  final String detail,
                                  final String codeField,
                                  final String code,
                                  final String actor,
                                  final List<Map<String, Object>> placements) {
        return EventType.builder()
                .typeId(typeId)
                .title(typeId.replace('-', ' '))
                .eventDetail(detail)
                .actor(actor)
                .recognisedBy(List.of(Way.read(new ModelReader(), Map.of("when", List.of(Map.of("field",
                        codeField, "equals", code))), List.of())))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .placements(placements.stream().map(entry -> Placement.read(new ModelReader(), entry, List.of()))
                        .toList())
                .build();
    }

    private static Map<String, Object> placement(final String path, final String field) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("path", path);
        out.put("field", field);
        return out;
    }
}
