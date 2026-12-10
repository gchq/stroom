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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.draft.DetailCheck;
import stroom.ai.impl.tools.draft.DraftMapping;
import stroom.ai.impl.tools.sample.SplitterSpec;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The Events written from a catalogue's draft whose placed `for_each` groups leave keys of their items unread: those
/// keys are Data inside each item's own element where its schema type takes Data (decided by the user 2026-12-05),
/// else a Data group over the array at the action element; either way valid against event-logging 4.1.0.
class TestDraftedItemData extends XsltRuns {

    // Mail folders read (each folder's items, tags and owner) and mail searched (each term's boost).
    private static final String SAMPLE = """
            {"host": "mx01", "time": "2026-11-01T10:00:00Z", "op": "MailItemsAccessed", "usr": "jo", \
            "event": {"Folders": [{"Id": "AAMk1", "Path": "\\\\Inbox", "Owner": "jo", "Tags": ["work", "q4"], \
            "FolderItems": [{"InternetMessageId": "<a1@x>", "SizeInBytes": 5120}, \
            {"InternetMessageId": "<a2@x>", "SizeInBytes": 300}]}, {"Id": "AAMk2", "Path": "\\\\Sent", \
            "Owner": "jo", "Tags": [], "FolderItems": [{"InternetMessageId": "<a3@x>", "SizeInBytes": 10}]}]}}
            {"host": "mx01", "time": "2026-11-01T10:01:00Z", "op": "MailItemsAccessed", "usr": "al", \
            "event": {"Folders": [{"Id": "AAMk3", "Path": "\\\\Drafts", "Owner": "al", "Tags": ["home"], \
            "FolderItems": [{"InternetMessageId": "<a4@x>", "SizeInBytes": 20}]}]}}
            {"host": "mx01", "time": "2026-11-01T10:02:00Z", "op": "SearchQueryPerformed", "usr": "jo", \
            "event": {"Terms": [{"Name": "subject", "Op": "Contains", "Value": "invoice", "Boost": 2}]}}
            {"host": "mx01", "time": "2026-11-01T10:03:00Z", "op": "SearchQueryPerformed", "usr": "al", \
            "event": {"Terms": [{"Name": "from", "Op": "Equals", "Value": "bo", "Boost": 1}]}}
            """;

    private static final String VIEW_RECORD = """
            <map xmlns="http://www.w3.org/2013/XSL/json"><map>
            <string key="host">mx01</string><string key="time">2026-11-01T10:00:00Z</string>
            <string key="op">MailItemsAccessed</string><string key="usr">jo</string>
            <map key="event"><array key="Folders">
            <map><string key="Id">AAMk1</string><string key="Path">\\Inbox</string><string key="Owner">jo</string>
            <array key="Tags"><string>work</string><string>q4</string></array>
            <array key="FolderItems"><map><string key="InternetMessageId">&lt;a1@x&gt;</string>
            <number key="SizeInBytes">5120</number></map><map><string key="InternetMessageId">&lt;a2@x&gt;</string>
            <number key="SizeInBytes">300</number></map></array></map>
            <map><string key="Id">AAMk2</string><string key="Path">\\Sent</string><string key="Owner">jo</string>
            <array key="Tags"/><array key="FolderItems"><map><string key="InternetMessageId">&lt;a3@x&gt;</string>
            <number key="SizeInBytes">10</number></map></array></map>
            </array></map></map></map>""";

    private static final String SEARCH_RECORD = """
            <map xmlns="http://www.w3.org/2013/XSL/json"><map>
            <string key="host">mx01</string><string key="time">2026-11-01T10:02:00Z</string>
            <string key="op">SearchQueryPerformed</string><string key="usr">jo</string>
            <map key="event"><array key="Terms"><map><string key="Name">subject</string>
            <string key="Op">Contains</string><string key="Value">invoice</string><number key="Boost">2</number></map>
            <map><string key="Name">to</string><string key="Op">Equals</string><string key="Value">al</string>
            <number key="Boost">3</number></map></array></map></map></map>""";

    @Test
    void anItemsOtherKeysAreDataInsideItsOwnElementAndValid() {
        final XsltGenerator.Generated result = generated();
        final List<String> logged = new ArrayList<>();
        final XmlElement events = transform(result.xslt(), VIEW_RECORD, Map.of(), logged);

        assertThat(invalid(events, XSD)).isEmpty();
        final XmlElement view = find(children(events, "Event").getFirst(), "EventDetail/View");
        final List<XmlElement> folders = children(view, "Folder");
        assertThat(folders).extracting(folder -> text(folder, "Id")).containsExactly("AAMk1", "AAMk2");
        assertThat(TestListChange.dataTrees(folders.getFirst())).containsExactly("Owner=jo", "Tags{Tag=work}",
                "Tags{Tag=q4}", "FolderItems{InternetMessageId=<a1@x>, SizeInBytes=5120}",
                "FolderItems{InternetMessageId=<a2@x>, SizeInBytes=300}");
        assertThat(TestListChange.dataTrees(folders.getLast())).containsExactly("Owner=jo",
                "FolderItems{InternetMessageId=<a3@x>, SizeInBytes=10}");
        // Nothing of the folders beside them at the View, matched only by position.
        assertThat(TestListChange.dataTrees(view)).noneMatch(tree -> tree.contains("Folder"));
        // Each nested key read where it is written: none reported as read by no rule.
        assertThat(logged).noneSatisfy(line -> assertThat(line).contains(XsltGenerator.UNREAD_FIELD));
    }

    @Test
    void anItemsElementTakingNoDataLeavesItsOtherKeysToTheActionElementAndValid() {
        final XsltGenerator.Generated result = generated();
        final List<String> logged = new ArrayList<>();
        final XmlElement events = transform(result.xslt(), SEARCH_RECORD, Map.of(), logged);

        assertThat(invalid(events, XSD)).isEmpty();
        final XmlElement search = find(children(events, "Event").getFirst(), "EventDetail/Search");
        assertThat(children(find(search, "Query/Advanced"), "Term")).extracting(term -> text(term, "Name"))
                .containsExactly("subject", "to");
        assertThat(TestListChange.dataTrees(search)).filteredOn(tree -> tree.contains("Boost"))
                // The group's Data named by the JSON record's key's whole path (2026-12-06), joined as the records'
                // TitleCase keys are (concatenated, decided by the user 2026-12-07).
                .containsExactly("eventTerms{Boost=2}", "eventTerms{Boost=3}");
        assertThat(logged).noneSatisfy(line -> assertThat(line).contains(XsltGenerator.UNREAD_FIELD));
    }

    // The draft from the sample and the catalogue, with the schema's checks, generated.
    private static XsltGenerator.Generated generated() {
        final Map<String, Object> draft = DraftMapping.draft(List.of(SAMPLE), "Mail", "Mail", "Prod",
                notes(List.of(viewFolders(), searchTerms())), DetailCheck.of(SCHEMA), (SplitterSpec) null);
        final XsltGenerator.Generated result = XsltGenerator.generate(
                TranslationMapping.fromJson(JsonValues.map(draft.get("mapping"))), SCHEMA, "4.1.0");
        assertThat(result.ok()).as("%s", result.problems()).isTrue();
        return result;
    }

    private static Map<String, Object> viewFolders() {
        final Map<String, Object> view = type("View-MailItems", "View", "MailItemsAccessed");
        view.put("placements", List.of(Map.of("path", "Folder", "for_each", Map.of("array", "event.Folders"),
                "as", "folder", "fields", List.of(Map.of("path", "Id", "field", "Id", "item", true),
                        Map.of("path", "Path", "field", "Path", "item", true)))));
        return view;
    }

    private static Map<String, Object> searchTerms() {
        final Map<String, Object> search = type("Search-Mail", "Search", "SearchQueryPerformed");
        search.put("placements", List.of(Map.of("path", "Query/Advanced/Term", "for_each",
                Map.of("array", "event.Terms"), "fields", List.of(
                        Map.of("path", "Name", "field", "Name", "item", true),
                        Map.of("path", "Condition", "field", "Op", "item", true),
                        Map.of("path", "Value", "field", "Value", "item", true)))));
        return search;
    }

    // A confirmed event type recognised by the records' op.
    private static Map<String, Object> type(final String typeId, final String detail, final String op) {
        final Map<String, Object> type = new LinkedHashMap<>();
        type.put("type_id", typeId);
        type.put("title", typeId);
        type.put("event_detail", detail);
        type.put("actor", "usr");
        type.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", "op", "equals", op)),
                "names", List.of())));
        type.put("basis", "documentation");
        type.put("confidence", "high");
        type.put("status", "confirmed");
        return type;
    }

    private static Map<String, Object> notes(final List<Map<String, Object>> types) {
        final Map<String, Object> notes = new LinkedHashMap<>();
        notes.put("source", "Mail");
        notes.put("fields", new ArrayList<>());
        notes.put("event_types", types);
        notes.put("catch_all", Map.of("status", "confirmed"));
        return notes;
    }
}
