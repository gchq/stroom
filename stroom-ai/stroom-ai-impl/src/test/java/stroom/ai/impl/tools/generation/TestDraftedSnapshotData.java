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

/// The Events written from a catalogue's draft whose Update places its targets as a `for_each` group in After alone,
/// the targets' items holding an old/new property list (eval case 76, a directory's audit records): the list is
/// written once, as the snapshots' Data per property, its JSON-text values unwrapped (decided 2026-11-23); not again
/// as a Data group of the targets at the action element (seen in the Haiku rerun of 2026-12-06, the raw JSON-array
/// values written beside the snapshots). The targets' other keys stay Data (decided 2026-12-05).
class TestDraftedSnapshotData extends XsltRuns {

    // Directory audit records: a user renamed, a user disabled, and a member added to a group (no snapshots there).
    private static final String SAMPLE = """
            {"id": "e1", "activityDateTime": "2026-11-01T10:00:00Z", "activityDisplayName": "Update user", \
            "initiatedBy": {"user": {"id": "u0", "userPrincipalName": "admin@example.org"}}, "result": "success", \
            "targetResources": [{"id": "u1", "userPrincipalName": "sam@example.org", "type": "User", \
            "modifiedProperties": [{"displayName": "DisplayName", "oldValue": "[\\"Sam T\\"]", \
            "newValue": "[\\"Sam Taylor\\"]"}]}]}
            {"id": "e2", "activityDateTime": "2026-11-01T10:01:00Z", "activityDisplayName": "Update user", \
            "initiatedBy": {"user": {"id": "u0", "userPrincipalName": "admin@example.org"}}, "result": "success", \
            "targetResources": [{"id": "u2", "userPrincipalName": "al@example.org", "type": "User", \
            "modifiedProperties": [{"displayName": "AccountEnabled", "oldValue": "[true]", \
            "newValue": "[false]"}, {"displayName": "Department", "oldValue": "\\"Sales\\"", \
            "newValue": "\\"Finance\\""}]}]}
            {"id": "e4", "activityDateTime": "2026-11-01T10:03:00Z", "activityDisplayName": "Update user", \
            "initiatedBy": {"user": {"id": "u0", "userPrincipalName": "admin@example.org"}}, "result": "success", \
            "targetResources": [{"id": "u2", "userPrincipalName": "al@example.org", "type": "User", \
            "modifiedProperties": [{"displayName": "AccountEnabled", "oldValue": "[false]", \
            "newValue": "[true]"}, {"displayName": "DisplayName", "oldValue": "[\\"Al\\"]", \
            "newValue": "[\\"Al Jones\\"]"}]}]}
            {"id": "e5", "activityDateTime": "2026-11-01T10:04:00Z", "activityDisplayName": "Update user", \
            "initiatedBy": {"user": {"id": "u0", "userPrincipalName": "admin@example.org"}}, "result": "success", \
            "targetResources": [{"id": "u3", "userPrincipalName": "jo@example.org", "type": "User", \
            "modifiedProperties": [{"displayName": "Department", "oldValue": "[]", \
            "newValue": "[\\"Sales\\"]"}, {"displayName": "DisplayName", "oldValue": "[\\"Jo\\"]", \
            "newValue": "[\\"Jo Smith\\"]"}]}]}
            {"id": "e6", "activityDateTime": "2026-11-01T10:05:00Z", "activityDisplayName": "Update user", \
            "initiatedBy": {"user": {"id": "u0", "userPrincipalName": "admin@example.org"}}, "result": "success", \
            "targetResources": [{"id": "u3", "userPrincipalName": "jo@example.org", "type": "User", \
            "modifiedProperties": [{"displayName": "AccountEnabled", "oldValue": "[true]", \
            "newValue": "[false]"}]}]}
            {"id": "e3", "activityDateTime": "2026-11-01T10:02:00Z", "activityDisplayName": "Add member to group", \
            "initiatedBy": {"user": {"id": "u0", "userPrincipalName": "admin@example.org"}}, "result": "success", \
            "targetResources": [{"id": "u1", "userPrincipalName": "sam@example.org", "type": "User", \
            "modifiedProperties": [{"displayName": "Group.DisplayName", "oldValue": null, \
            "newValue": "\\"Admins\\""}]}]}
            """;

    private static final String UPDATE_RECORD = """
            <map xmlns="http://www.w3.org/2013/XSL/json"><map>
            <string key="id">e2</string><string key="activityDateTime">2026-11-01T10:01:00Z</string>
            <string key="activityDisplayName">Update user</string>
            <map key="initiatedBy"><map key="user"><string key="id">u0</string>
            <string key="userPrincipalName">admin@example.org</string></map></map>
            <string key="result">success</string>
            <array key="targetResources"><map><string key="id">u2</string>
            <string key="userPrincipalName">al@example.org</string><string key="type">User</string>
            <array key="modifiedProperties">
            <map><string key="displayName">AccountEnabled</string><string key="oldValue">[true]</string>
            <string key="newValue">[false]</string></map>
            <map><string key="displayName">Department</string><string key="oldValue">"Sales"</string>
            <string key="newValue">"Finance"</string></map>
            <map><string key="displayName">DisplayName</string><string key="oldValue">["Sam T"]</string>
            <string key="newValue">["Sam Taylor"]</string></map>
            </array></map></array></map></map>""";

    private static final String ADD_RECORD = """
            <map xmlns="http://www.w3.org/2013/XSL/json"><map>
            <string key="id">e3</string><string key="activityDateTime">2026-11-01T10:02:00Z</string>
            <string key="activityDisplayName">Add member to group</string>
            <map key="initiatedBy"><map key="user"><string key="id">u0</string>
            <string key="userPrincipalName">admin@example.org</string></map></map>
            <string key="result">success</string>
            <array key="targetResources"><map><string key="id">u1</string>
            <string key="userPrincipalName">sam@example.org</string><string key="type">User</string>
            <array key="modifiedProperties">
            <map><string key="displayName">Group.DisplayName</string><null key="oldValue"/>
            <string key="newValue">"Admins"</string></map>
            <map><string key="displayName">AccountEnabled</string><string key="oldValue">[false]</string>
            <string key="newValue">[true]</string></map>
            <map><string key="displayName">Licences</string><string key="oldValue">["E3"]</string>
            <string key="newValue">["E3","E5"]</string></map>
            <map><string key="displayName">Note</string><string key="oldValue">plain</string>
            <string key="newValue">text</string></map>
            </array></map></array></map></map>""";

    @Test
    void anOldNewListPlacedInTheSnapshotsIsNotWrittenAgainAsData() {
        // The targets' User takes Data: their other keys are Data inside it.
        assertWrittenOnce(drafted(DetailCheck.of(SCHEMA)));
    }

    @Test
    void anOldNewListPlacedInTheSnapshotsIsNotWrittenAgainAsDataAtTheActionElement() {
        // No element known to take Data (a check knowing only action elements): the targets' other keys are a Data
        // group over them at the Update, without the old/new list the snapshots write.
        assertWrittenOnce(drafted(detail -> null));
    }

    private static void assertWrittenOnce(final Map<String, Object> mapping) {
        final XsltGenerator.Generated result = XsltGenerator.generate(TranslationMapping.fromJson(mapping), SCHEMA,
                "4.1.0");
        assertThat(result.ok()).as("%s", result.problems()).isTrue();
        final List<String> logged = new ArrayList<>();
        final XmlElement events = transform(result.xslt(), UPDATE_RECORD, Map.of(), logged);

        assertThat(invalid(events, XSD)).isEmpty();
        final XmlElement update = find(children(events, "Event").getFirst(), "EventDetail/Update");
        final XmlElement before = find(update, "Before/User");
        final XmlElement after = find(update, "After/User");
        assertThat(text(before, "Id")).isEqualTo("u2");
        assertThat(text(after, "Id")).isEqualTo("u2");
        // Each property once, in each snapshot, its JSON text unwrapped.
        assertThat(TestListChange.dataTrees(before)).contains("AccountEnabled=true", "Department=Sales",
                "DisplayName=Sam T");
        assertThat(TestListChange.dataTrees(after)).contains("AccountEnabled=false", "Department=Finance",
                "DisplayName=Sam Taylor");
        // Not again as Data of the targets anywhere in the Update: no old or new value written raw.
        assertThat(allDataTrees(update)).noneMatch(tree -> tree.contains("modifiedProperties")
                                                           || tree.contains("oldValue")
                                                           || tree.contains("newValue")
                                                           || tree.contains("[false]")
                                                           || tree.contains("[\"Sam T\"]"));
        // The targets' other keys are still kept, as Data.
        assertThat(allDataTrees(update)).anyMatch(tree -> tree.contains("type=User"));
        assertThat(logged).noneSatisfy(line -> assertThat(line).contains(XsltGenerator.UNREAD_FIELD));
    }

    @Test
    void anOldNewListOfTargetsPlacedOutsideTheSnapshotsIsDataWithItsJsonTextUnwrapped() {
        // Decided by the user 2026-12-06: a JSON string or one-scalar array is unwrapped wherever an old/new list is
        // written as Data, not only in an Update's snapshots (case 76's Add member to group, an Authorise); a longer
        // array stays as its JSON text, and a value not JSON as it is.
        final XsltGenerator.Generated result = XsltGenerator.generate(TranslationMapping.fromJson(drafted(
                DetailCheck.of(SCHEMA))), SCHEMA, "4.1.0");
        assertThat(result.ok()).as("%s", result.problems()).isTrue();
        final List<String> logged = new ArrayList<>();
        final XmlElement events = transform(result.xslt(), ADD_RECORD, Map.of(), logged);

        assertThat(invalid(events, XSD)).isEmpty();
        final XmlElement user = find(children(events, "Event").getFirst(), "EventDetail/Authorise/User");
        assertThat(TestListChange.dataTrees(user)).containsExactly("type=User",
                "modifiedProperties{displayName=Group.DisplayName, newValue=Admins}",
                "modifiedProperties{displayName=AccountEnabled, oldValue=false, newValue=true}",
                "modifiedProperties{displayName=Licences, oldValue=E3, newValue=[\"E3\",\"E5\"]}",
                "modifiedProperties{displayName=Note, oldValue=plain, newValue=text}");
        assertThat(logged).noneSatisfy(line -> assertThat(line).contains(XsltGenerator.UNREAD_FIELD));
    }

    @Test
    void anOldNewListOfTargetsPlacedOutsideTheSnapshotsStaysData() {
        // Add-Member-To-Group places its targets as an Authorise's User: no snapshots, so the list is Data of each
        // target (decided 2026-12-05), as the change form has no place there.
        final Map<String, Object> mapping = drafted(DetailCheck.of(SCHEMA));
        final Map<String, Object> rule = JsonValues.maps(mapping.get("events")).stream()
                .filter(event -> "add_member_to_group".equals(event.get("name")))
                .findFirst()
                .orElseThrow();
        assertThat(String.valueOf(rule.get("fields"))).contains("modifiedProperties");
    }

    // Every Data below the element, as trees: its own and those of each element inside it.
    private static List<String> allDataTrees(final XmlElement in) {
        final List<String> out = new ArrayList<>(TestListChange.dataTrees(in));
        in.childElements().stream()
                .filter(child -> !"Data".equals(child.localName()))
                .forEach(child -> out.addAll(allDataTrees(child)));
        return out;
    }

    // The draft from the sample and the catalogue, with the schema's checks, and the Device the records don't name.
    private static Map<String, Object> drafted(final DetailCheck detailCheck) {
        final Map<String, Object> draft = DraftMapping.draft(List.of(SAMPLE), "Directory", "Directory", "Prod",
                notes(List.of(updateUser(), addMember())), detailCheck, (SplitterSpec) null);
        final Map<String, Object> mapping = JsonValues.map(draft.get("mapping"));
        final List<Map<String, Object>> common = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        common.add(Map.of("path", "EventSource/Device/Name", "value", "directory"));
        mapping.put("common", common);
        return mapping;
    }

    // Targets placed in After alone, as Haiku did in case 76: the snapshots are written from them.
    private static Map<String, Object> updateUser() {
        final Map<String, Object> update = type("Update-User", "Update", "Update user");
        update.put("placements", List.of(Map.of("path", "After/User", "for_each", Map.of("array", "targetResources"),
                "fields", List.of(Map.of("path", "Id", "field", "id", "item", true),
                        Map.of("path", "Name", "field", "userPrincipalName", "item", true)))));
        return update;
    }

    private static Map<String, Object> addMember() {
        final Map<String, Object> add = type("Add-Member-To-Group", "Authorise", "Add member to group");
        add.put("action", "Modify");
        add.put("placements", List.of(Map.of("path", "User", "for_each", Map.of("array", "targetResources"),
                "fields", List.of(Map.of("path", "Id", "field", "id", "item", true),
                        Map.of("path", "Name", "field", "userPrincipalName", "item", true)))));
        return add;
    }

    // A confirmed event type recognised by the records' activity.
    private static Map<String, Object> type(final String typeId, final String detail, final String activity) {
        final Map<String, Object> type = new LinkedHashMap<>();
        type.put("type_id", typeId);
        type.put("title", typeId);
        type.put("event_detail", detail);
        type.put("actor", "initiatedBy.user.id");
        type.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", "activityDisplayName", "equals",
                activity)), "names", List.of())));
        type.put("basis", "documentation");
        type.put("confidence", "high");
        type.put("status", "confirmed");
        return type;
    }

    private static Map<String, Object> notes(final List<Map<String, Object>> types) {
        final Map<String, Object> notes = new LinkedHashMap<>();
        notes.put("source", "Directory");
        notes.put("fields", new ArrayList<>());
        notes.put("event_types", types);
        notes.put("catch_all", Map.of("status", "confirmed"));
        return notes;
    }
}
