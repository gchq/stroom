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

import stroom.ai.impl.tools.draft.CheckedRecords;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.HeldSchemasWorld;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The field-name notes on the Data fields a translation's rules write, at its save (decided by the user,
/// 2026-12-02): a field added after the catalogue was confirmed, noted for the agent, never refused.
class TestWrittenFieldNameNotes {

    private static final EventSchema SCHEMA = EventSchema.parse(HeldSchemasWorld.XSD_4_1_0);

    @Test
    void aSearchStringDataFieldWrittenUnderViewIsWorthALook() {
        final List<String> notes = WrittenFieldNameNotes.notes(mapping("SearchString"), SCHEMA,
                records("SearchString", "invoices 2026"), null);

        assertThat(notes).singleElement().asString().startsWith("rule 'portal': its Data field SearchString is "
                                                               + "named with Search, an action element of its own, "
                                                               + "but its records are written as View");
    }

    @Test
    void aFieldOfOnlyNumbersIsNotNoted() {
        assertThat(WrittenFieldNameNotes.notes(mapping("SearchCount"), SCHEMA, records("SearchCount", "42"), null))
                .isEmpty();
    }

    @Test
    void aFieldTheCatalogueKeepsAsDataWithAReasonIsNotNotedAgain() {
        final Catalogue catalogue = Catalogue.fromJson(Map.of("event_types", List.of(Map.of("type_id", "View-Portal",
                "title", "Portal view", "event_detail", "View", "status", "confirmed", "kept_as_data",
                Map.of("SearchString", "the portal's own filter box, not a search")))));

        assertThat(WrittenFieldNameNotes.notes(mapping("SearchString"), SCHEMA, records("SearchString",
                "invoices"), catalogue)).isEmpty();
    }

    @Test
    void nothingIsNotedWhereNoWordNamesAnotherElement() {
        assertThat(WrittenFieldNameNotes.notes(mapping("PortalTab"), SCHEMA, records("PortalTab", "billing"), null))
                .isEmpty();
        // Nor without the records or the schema.
        assertThat(WrittenFieldNameNotes.notes(mapping("SearchString"), null, records("SearchString", "x"), null))
                .isEmpty();
        assertThat(WrittenFieldNameNotes.notes(mapping("SearchString"), SCHEMA, null, null)).isEmpty();
    }

    // Decided by the user 2026-12-14: one note a field a rule, 70 notes for 14 fields over 5 rules, the same
    // question each time.
    @Test
    void aRulesFieldsNamedWithOneActionElementAreOneNoteAndRulesWithTheSameNoteOneLine() {
        final List<String> fields = new ArrayList<>();
        for (int f = 0; f < 12; f++) {
            fields.add("SearchTerm" + (char) ('A' + f));
        }
        final TranslationMapping mapping = twoRules(fields);

        final List<String> notes = WrittenFieldNameNotes.notes(mapping, SCHEMA, twoRulesRecords(mapping, fields),
                null);

        assertThat(notes).containsExactly("rules 'home', 'billing': its Data fields SearchTermA, SearchTermB, "
                                          + "SearchTermC, SearchTermD, SearchTermE, SearchTermF, SearchTermG, "
                                          + "SearchTermH, SearchTermI, SearchTermJ and 2 others are named with "
                                          + "Search, an action element of its own, but its records are written as "
                                          + "View: worth a look whether they are Search events");
    }

    @Test
    void aFieldTheConfirmedCataloguesCheckNotedIsNotNotedAgain() {
        final List<String> fields = List.of("SearchString");
        final TranslationMapping mapping = twoRules(fields);
        final Catalogue confirmed = Catalogue.fromJson(Map.of("event_types", List.of(Map.of("type_id",
                "View-Portal", "title", "Portal view", "event_detail", "View", "status", "confirmed"))));
        final Catalogue proposed = Catalogue.fromJson(Map.of("event_types", List.of(Map.of("type_id",
                "View-Portal", "title", "Portal view", "event_detail", "View", "status", "proposed"))));

        assertThat(WrittenFieldNameNotes.notes(mapping, SCHEMA, twoRulesRecords(mapping, fields), confirmed))
                .isEmpty();
        assertThat(WrittenFieldNameNotes.notes(mapping, SCHEMA, twoRulesRecords(mapping, fields), proposed))
                .hasSize(1);
    }

    // Two rules, home and billing (by page), each writing a View with the fields as Data.
    private static TranslationMapping twoRules(final List<String> fields) {
        final List<Object> rules = new ArrayList<>();
        for (final String page : List.of("home", "billing")) {
            final List<Object> entries = new ArrayList<>(List.of(Map.of("path", "EventDetail/TypeId", "value",
                    "View-Portal"), Map.of("path", "EventDetail/View/Document/Name", "field", "page")));
            fields.forEach(field -> entries.add(Map.of("path", "EventDetail/View/Data", "data_name", field, "field",
                    field)));
            rules.add(Map.of("name", page, "when", List.of(Map.of("field", "page", "equals", page)), "fields",
                    entries));
        }
        return TranslationMapping.parse(Map.of("input", "json", "common", List.of(Map.of("path",
                "EventTime/TimeCreated", "field", "ts")), "events", rules));
    }

    private static CheckedRecords twoRulesRecords(final TranslationMapping mapping, final List<String> fields) {
        final List<Object> records = new ArrayList<>();
        for (final String page : List.of("home", "billing")) {
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("ts", "2026-12-02T10:00:00Z");
            record.put("page", page);
            fields.forEach(field -> record.put(field, "invoices"));
            records.add(record);
        }
        return CheckedRecords.of(mapping, records);
    }

    // One rule, portal, writing a View with the field as Data.
    private static TranslationMapping mapping(final String field) {
        final Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("name", "portal");
        rule.put("fields", List.of(Map.of("path", "EventDetail/TypeId", "value", "View-Portal"),
                Map.of("path", "EventDetail/View/Document/Name", "field", "page"),
                Map.of("path", "EventDetail/View/Data", "data_name", field, "field", field)));
        return TranslationMapping.parse(Map.of("input", "json", "common", List.of(Map.of("path",
                "EventTime/TimeCreated", "field", "ts")), "events", List.of(rule)));
    }

    private static CheckedRecords records(final String field, final String value) {
        final List<Object> records = new ArrayList<>();
        for (int n = 0; n < 3; n++) {
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("ts", "2026-12-02T10:0" + n + ":00Z");
            record.put("page", "home");
            record.put(field, value);
            records.add(record);
        }
        return CheckedRecords.of(mapping(field), records);
    }
}
