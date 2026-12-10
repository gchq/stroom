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

import stroom.ai.impl.tools.sample.JsonFieldNames;

import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

class TestDataNames {

    @Test
    void aDataIsNamedByTheItemItsFieldHolds() {
        assertThat(DataNames.itemName("EventData/Data[@Name='TargetUserName']")).isEqualTo("TargetUserName");
        assertThat(DataNames.itemName("event.EventData/EventData/Data[@Name=\"LogonType\"]")).isEqualTo("LogonType");
        assertThat(DataNames.itemName("System/Provider/@Name")).isEqualTo("Name");
        assertThat(DataNames.itemName("Root/Op/@*:kind")).isEqualTo("kind");
        assertThat(DataNames.itemName("payload//User")).isEqualTo("User");
        assertThat(DataNames.itemName("*:Root/*:Msg")).isEqualTo("Msg");
        // A name and a JSON key are names already.
        assertThat(DataNames.itemName("payload.op")).isEqualTo("payload.op");
        assertThat(DataNames.itemName("src_ip")).isEqualTo("src_ip");
        assertThat(DataNames.itemName(null)).isNull();
        // A bracketed key's selector characters underscores (decided by the user 2026-12-09).
        assertThat(DataNames.itemName("labels['app.kubernetes.io/name']")).isEqualTo("app.kubernetes.io_name");
        // A key value no name holds as it is.
        assertThat(DataNames.itemName("EventData/Data[@Name='a/b']")).isEqualTo("a_b");
    }

    // Decided by the user 2026-12-06: a key of JSON is named by its path below the field holding the JSON, the
    // path's delimiter an underscore.
    @Test
    void aKeyOfHeldJsonIsNamedByItsPathBelowTheFieldHoldingIt() {
        final DataNaming held = new DataNaming(true, List.of("event"), List.of());

        assertThat(DataNames.itemName("event.elapsedMs", held)).isEqualTo("elapsedMs");
        assertThat(DataNames.itemName("event.user.name", held)).isEqualTo("user_name");
        assertThat(DataNames.itemName("event.logger_name", held)).isEqualTo("logger_name");
        // Leading underscores still dropped.
        assertThat(DataNames.itemName("event._timestamp", held)).isEqualTo("timestamp");
        assertThat(DataNames.itemName("event._meta.id", held)).isEqualTo("meta_id");
        // Held by no json_fields: the JSON input's own key, by its whole path.
        assertThat(DataNames.itemName("host", held)).isEqualTo("host");
        assertThat(DataNames.itemName("source.ip", held)).isEqualTo("source_ip");
    }

    @Test
    void aKeyOfJsonHeldInAKeyOfHeldJsonIsNamedBelowTheInnermostHolder() {
        final DataNaming nested = new DataNaming(false, List.of("event", "event.original", "event.original.details"),
                List.of());

        assertThat(DataNames.itemName("event.original.details.scope", nested)).isEqualTo("scope");
        assertThat(DataNames.itemName("event.original.client.id", nested)).isEqualTo("client_id");
        assertThat(DataNames.itemName("event.kind", nested)).isEqualTo("kind");
        assertThat(DataNames.fullName("event.original.details.scope", nested))
                .isEqualTo("event_original_details_scope");
    }

    @Test
    void aJsonRecordsKeyWithNoHolderIsNamedByItsWholePath() {
        final DataNaming json = new DataNaming(true, List.of(), List.of());

        assertThat(DataNames.itemName("user.name", json)).isEqualTo("user_name");
        assertThat(DataNames.itemName("elapsedMs", json)).isEqualTo("elapsedMs");
        assertThat(DataNames.itemName("_id", json)).isEqualTo("id");
        assertThat(DataNames.fullName("user.name", json)).isEqualTo("user_name");
    }

    @Test
    void aBracketedKeyIsOneKeyItsDotsItsOwn() {
        final DataNaming json = new DataNaming(true, List.of("event"), List.of());

        // Alone, as it is spelt (as before 2026-12-06), its selector characters underscores (decided by the user
        // 2026-12-09: no Name the tools write leans on the bracketed-key exception).
        assertThat(DataNames.itemName("['log.level']", json)).isEqualTo("log.level");
        assertThat(DataNames.itemName("event['log.level']", json)).isEqualTo("log.level");
        assertThat(DataNames.itemName("['app.kubernetes.io/name']", json)).isEqualTo("app.kubernetes.io_name");
        // Joined to another key, its selector characters underscores, so the Name reads as no path.
        assertThat(DataNames.itemName("labels['app.kubernetes.io/name']", json))
                .isEqualTo("labels_app.kubernetes.io_name");
        assertThat(DataNames.itemName("event.labels['app.kubernetes.io/name']", json))
                .isEqualTo("labels_app.kubernetes.io_name");
        assertThat(DataNames.selectorLike(DataNames.itemName("labels['app.kubernetes.io/name']", json))).isFalse();
        assertThat(DataNames.fullName("event['log.level']", json)).isEqualTo("event_log.level");
    }

    // Chat 212 (2026-12-07): an audit record's `event` object wrapping each workload's own fields named its keys'
    // Data event_Item_Attachments. The model marks a wrapper (wrapper_fields, decided by the user 2026-12-07): its
    // keys named from below it, as a key of held JSON is named from below its holder.
    @Test
    void aKeyBelowAWrapperIsNamedByItsPathBelowTheWrapper() {
        final DataNaming wrapped = new DataNaming(true, List.of(), List.of(), List.of("event"));
        final DataNaming unmarked = new DataNaming(true, List.of(), List.of());

        assertThat(DataNames.itemName("event.Item.Attachments", wrapped)).isEqualTo("Item_Attachments");
        assertThat(DataNames.itemName("event.MailboxOwnerUPN", wrapped)).isEqualTo("MailboxOwnerUPN");
        assertThat(DataNames.itemName("event._Version", wrapped)).isEqualTo("Version");
        // Any other object keeps the whole path; a key outside every object is itself.
        assertThat(DataNames.itemName("user.name", wrapped)).isEqualTo("user_name");
        assertThat(DataNames.itemName("Workload", wrapped)).isEqualTo("Workload");
        // Its whole path where told apart.
        assertThat(DataNames.fullName("event.Item.Attachments", wrapped)).isEqualTo("event_Item_Attachments");
        // Unmarked, as before.
        assertThat(DataNames.itemName("event.Item.Attachments", unmarked)).isEqualTo("event_Item_Attachments");
        assertThat(new DataNaming(true, List.of(), List.of()).wrapperFields()).isEmpty();
    }

    @Test
    void theInnermostOfAWrapperAndAFieldHoldingJsonNamesTheKey() {
        // JSON text held in a key below a wrapper.
        final DataNaming heldInWrapper = new DataNaming(true, List.of("event.payload"), List.of(), List.of("event"));
        assertThat(DataNames.itemName("event.payload.user.name", heldInWrapper)).isEqualTo("user_name");
        assertThat(DataNames.itemName("event.client.ip", heldInWrapper)).isEqualTo("client_ip");
        // A wrapper inside JSON a field holds as text.
        final DataNaming wrapperInHeld = new DataNaming(false, List.of("message"), List.of(),
                List.of("message.detail"));
        assertThat(DataNames.itemName("message.detail.Item.Id", wrapperInHeld)).isEqualTo("Item_Id");
        assertThat(DataNames.itemName("message.kind", wrapperInHeld)).isEqualTo("kind");
        assertThat(DataNames.fullName("message.detail.Item.Id", wrapperInHeld))
                .isEqualTo("message_detail_Item_Id");
        // Nested wrappers: the inner one.
        final DataNaming nested = new DataNaming(true, List.of(), List.of(), List.of("data", "data.event"));
        assertThat(DataNames.itemName("data.event.Item.Id", nested)).isEqualTo("Item_Id");
        assertThat(DataNames.itemName("data.host", nested)).isEqualTo("host");
        // XML held below a wrapper is XML still.
        final DataNaming xmlBelow = new DataNaming(true, List.of(), List.of("event.payload"), List.of("event"));
        assertThat(DataNames.itemName("event.payload/Root/User", xmlBelow)).isEqualTo("User");
    }

    @Test
    void keysBelowAWrapperNamedAlikeTakeTheirWholePaths() {
        final DataNaming wrapped = new DataNaming(true, List.of(), List.of(), List.of("event"));

        final Map<String, String> names = DataNames.itemNames(List.of("event.Id", "Id", "event.Item.Id",
                "event.ClientIP"), wrapped);

        assertThat(names).containsEntry("event.Id", "event_Id")
                .containsEntry("Id", "Id")
                .containsEntry("event.Item.Id", "Item_Id")
                .containsEntry("event.ClientIP", "ClientIP");
        assertThat(DataNames.dataListNames(List.of("event.Workload"), wrapped, Map.of("Workload", "Workload")))
                .containsEntry("event.Workload", "event_Workload");
    }

    @Test
    void anAtSignKeyBelowAWrapperIsAKeyOfJson() {
        final DataNaming wrapped = new DataNaming(true, List.of(), List.of(), List.of("event"));

        assertThat(wrapped.keysBelowHolder("event.@timestamp")).containsExactly("@timestamp");
        assertThat(DataNames.itemName("event.@timestamp", wrapped)).isEqualTo("timestamp");
        assertThat(DataNames.itemName("event.meta.@version", wrapped)).isEqualTo("meta_version");
        assertThat(DataNames.fullName("event.@timestamp", wrapped)).isEqualTo("event_timestamp");
    }

    @Test
    void aMappingsWrapperFieldsAreReadForNaming() {
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("input", "json");
        mapping.put(DataNaming.WRAPPER_FIELDS, List.of("event"));

        assertThat(DataNaming.of(mapping).wrapperFields()).containsExactly("event");
        assertThat(DataNames.itemName("event.Item.Id", DataNaming.of(mapping))).isEqualTo("Item_Id");
        mapping.remove(DataNaming.WRAPPER_FIELDS);
        assertThat(DataNaming.of(mapping).wrapperFields()).isEmpty();
    }

    // Decided by the user 2026-12-07: a path's keys joined in the source's own key style, the whole-path fallback and
    // a bracketed key's name too.
    @Test
    void aPathsKeysAreJoinedAsTheMappingsDataNameJoinSays() {
        final DataNaming concatenated = new DataNaming(true, List.of(), List.of(), List.of("event"),
                DataNameJoin.CONCATENATE);
        final DataNaming dotted = new DataNaming(true, List.of(), List.of(), List.of("event"), DataNameJoin.DOT);

        assertThat(DataNames.itemName("event.Item.Attachments", concatenated)).isEqualTo("ItemAttachments");
        assertThat(DataNames.itemName("user.name", concatenated)).isEqualTo("userName");
        assertThat(DataNames.fullName("event.Item.Attachments", concatenated)).isEqualTo("eventItemAttachments");
        assertThat(DataNames.itemName("event._Version", concatenated)).isEqualTo("Version");
        assertThat(DataNames.itemName("_meta.id", concatenated)).isEqualTo("metaId");
        assertThat(DataNames.itemName("event.meta.@version", concatenated)).isEqualTo("metaVersion");
        assertThat(DataNames.itemName("event.Item.Attachments", dotted)).isEqualTo("Item.Attachments");
        assertThat(DataNames.fullName("event.Item.Attachments", dotted)).isEqualTo("event.Item.Attachments");
        assertThat(DataNames.itemName("labels['app.kubernetes.io/name']", dotted))
                .isEqualTo("labels.app.kubernetes.io_name");
        assertThat(DataNames.itemName("labels['app.kubernetes.io/name']", concatenated))
                .isEqualTo("labelsApp.kubernetes.io_name");
        // A key alone is named as it is.
        assertThat(DataNames.itemName("['log.level']", dotted)).isEqualTo("log.level");
        // Every joined name is a name, no selector.
        for (final String name : List.of("Item.Attachments", "labels.app.kubernetes.io_name", "ItemAttachments")) {
            assertThat(DataNames.problem("EventDetail/View/Data", name, null)).as(name).isNull();
        }
        // Told apart by the whole path, joined alike.
        assertThat(DataNames.itemNames(List.of("event.Id", "Id"), concatenated))
                .containsEntry("event.Id", "eventId").containsEntry("Id", "Id");
    }

    @Test
    void aMappingsDataNameJoinIsRead() {
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("input", "json");
        mapping.put("data_name_join", "concatenate");
        mapping.put("events", List.of(Map.of("name", "a", "fields", List.of(
                Map.of("path", "EventDetail/TypeId", "value", "A"),
                Map.of("path", "EventDetail/Process/Action", "value", "Execute")), "data", List.of("user.name"))));

        assertThat(DataNaming.of(mapping).join()).isEqualTo(DataNameJoin.CONCATENATE);
        assertThat(dataNamesOf(TranslationMapping.fromJson(mapping))).containsExactly("userName");
        mapping.remove("data_name_join");
        assertThat(dataNamesOf(TranslationMapping.fromJson(mapping))).containsExactly("user_name");
    }

    @Test
    void aFieldThatIsNoKeyOfJsonIsNamedAsBefore() {
        final DataNaming xmlInJson = new DataNaming(true, List.of("event"), List.of("event.payload"));

        // A path into held XML (held more closely than by the JSON): the item it holds.
        assertThat(DataNames.itemName("event.payload/Root/User", xmlInJson)).isEqualTo("User");
        assertThat(DataNames.itemName("EventData/Data[@Name='TargetUserName']", xmlInJson))
                .isEqualTo("TargetUserName");
        // A Data Splitter's field: its name as it is, dots and all.
        assertThat(DataNames.itemName("cs.uri", DataNaming.NONE)).isEqualTo("cs.uri");
        assertThat(DataNames.itemName("cs.uri", new DataNaming(false, List.of(), List.of()))).isEqualTo("cs.uri");
    }

    // Eval case 66 (Haiku, 2026-12-06): event.@timestamp, event holding JSON, was named event._timestamp, its '@'
    // read as a path into XML.
    @Test
    void aJsonKeyHoldingAnAtSignIsAKeyOfJson() {
        final DataNaming held = new DataNaming(false, List.of("event"), List.of());
        final DataNaming json = new DataNaming(true, List.of(), List.of());

        // A key of held JSON: named below its holder, its leading '@' dropped.
        assertThat(held.keysBelowHolder("event.@timestamp")).containsExactly("@timestamp");
        assertThat(DataNames.itemName("event.@timestamp", held)).isEqualTo("timestamp");
        assertThat(DataNames.fullName("event.@timestamp", held)).isEqualTo("event_timestamp");
        assertThat(DataNames.itemNames(List.of("event.@timestamp", "timestamp"), held))
                .containsEntry("event.@timestamp", "event_timestamp")
                .containsEntry("timestamp", "timestamp");
        // The JSON input's own keys.
        assertThat(DataNames.itemName("@timestamp", json)).isEqualTo("timestamp");
        assertThat(DataNames.itemName("@metadata.beat", json)).isEqualTo("metadata_beat");
        assertThat(DataNames.itemName("x.@version", json)).isEqualTo("x_version");
        assertThat(DataNames.itemName("user@host.name", json)).isEqualTo("user_host_name");
    }

    @Test
    void anAtSignInAPathIntoXmlKeepsItXml() {
        final DataNaming xmlInJson = new DataNaming(true, List.of("event"), List.of("event.payload"));
        final DataNaming xmlInput = new DataNaming(false, List.of(), List.of());

        // A path's attribute, a predicate, a path into held XML: no keys of JSON, named as before.
        assertThat(xmlInJson.keysBelowHolder("a/@b")).isNull();
        assertThat(DataNames.itemName("a/@b", xmlInJson)).isEqualTo("b");
        assertThat(xmlInJson.keysBelowHolder("event.x[@name='y']")).isNull();
        assertThat(xmlInJson.keysBelowHolder("event.payload/@id")).isNull();
        assertThat(DataNames.itemName("event.payload/Root/@id", xmlInJson)).isEqualTo("id");
        assertThat(xmlInput.keysBelowHolder("@id")).isNull();
        assertThat(DataNames.itemName("@id", xmlInput)).isEqualTo("id");
    }

    @Test
    void keysOfJsonNamedAlikeInOneElementEachTakeTheirWholePath() {
        final DataNaming held = new DataNaming(true, List.of("event"), List.of());

        final Map<String, String> names = DataNames.itemNames(List.of("event.user.name", "user.name",
                "event.elapsedMs", "event.status", "status"), held);

        assertThat(names).containsEntry("event.user.name", "event_user_name")
                .containsEntry("user.name", "user_name")
                .containsEntry("event.elapsedMs", "elapsedMs")
                .containsEntry("event.status", "event_status")
                .containsEntry("status", "status");
    }

    @Test
    void keysOfAJsonRecordNamedAlikeOnceTheirUnderscoresAreDroppedAreNumbered() {
        final Map<String, String> names = DataNames.itemNames(List.of("_id", "id"), new DataNaming(true, List.of(),
                List.of()));

        assertThat(names).containsEntry("id", "id").containsEntry("_id", "id_2");
    }

    @Test
    void aDataListsKeyNamedAsAnEntryOfTheElementNamesAnotherFieldTakesItsWholePath() {
        final DataNaming held = new DataNaming(true, List.of("event"), List.of());

        final Map<String, String> names = DataNames.dataListNames(List.of("event.user.name", "event.elapsedMs",
                "event.status"), held, Map.of("user_name", "actor", "status", "event.status"));

        assertThat(names).containsEntry("event.user.name", "event_user_name")
                .containsEntry("event.elapsedMs", "elapsedMs")
                // The entry reads the same field: the same Data, left for the rule to skip.
                .containsEntry("event.status", "status");
    }

    @Test
    void twoDataOfOneEventNamedAlikeAreToldApartByTheirWholePaths() {
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("input", "json");
        mapping.put("json_fields", List.of("event"));
        mapping.put("common", new ArrayList<>(List.of(entry("EventSource/Device/HostName", null, "host"))));
        final Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("name", "soap");
        rule.put("fields", new ArrayList<>(List.of(
                entry("EventDetail/Process/Data", "user_name", "event.user.name"),
                entry("EventDetail/Process/Data", "user_name", "user.name"),
                entry("EventDetail/Process/Data", "elapsedMs", "event.elapsedMs"),
                // Named so by hand: kept.
                entry("EventDetail/Process/Data", "status", "event.result"),
                entry("EventDetail/Process/Data", "status", "status"),
                // Another element's Data of the same name.
                entry("EventDetail/Process/Outcome/Data", "elapsedMs", "elapsedMs"))));
        final Map<String, Object> other = new LinkedHashMap<>();
        other.put("name", "rest");
        other.put("fields", new ArrayList<>(List.of(entry("EventDetail/Process/Data", "user_name",
                "event.user.name"))));
        mapping.put("events", new ArrayList<>(List.of(rule, other)));

        DataNames.apartInEvents(mapping);

        assertThat(rule.get("fields")).asInstanceOf(InstanceOfAssertFactories.LIST)
                .containsExactly(
                        entry("EventDetail/Process/Data", "event_user_name", "event.user.name"),
                        entry("EventDetail/Process/Data", "user_name", "user.name"),
                        entry("EventDetail/Process/Data", "elapsedMs", "event.elapsedMs"),
                        entry("EventDetail/Process/Data", "status", "event.result"),
                        entry("EventDetail/Process/Data", "status", "status"),
                        entry("EventDetail/Process/Outcome/Data", "elapsedMs", "elapsedMs"));
        // Per event: the other rule's Data has no other of its name.
        assertThat(other.get("fields")).asInstanceOf(InstanceOfAssertFactories.LIST)
                .containsExactly(entry("EventDetail/Process/Data", "user_name", "event.user.name"));
    }

    @Test
    void aRulesDataListNamesKeysOfHeldJsonBelowTheirHolderAndKeepsTheRulesOwnNames() {
        final Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("name", "soap");
        rule.put("fields", List.of(
                Map.of("path", "EventDetail/Process/Action", "value", "Execute"),
                // Named by hand, the old way: kept as given.
                Map.of("path", "EventDetail/Process/Data", "data_name", "event.endpoint", "field", "event.endpoint"),
                Map.of("path", "EventDetail/Process/Data", "data_name", "status", "field", "event.result")));
        rule.put("data", List.of("event.logger_name", "event.elapsedMs", "event.status", "event._timestamp"));
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("input", "json");
        mapping.put("json_fields", List.of("event"));
        mapping.put("events", List.of(rule));

        final EventRule read = TranslationMapping.fromJson(mapping).events().getFirst();

        assertThat(read.fields()).filteredOn(field -> field.dataName() != null)
                .extracting(FieldMapping::field, FieldMapping::dataName)
                .containsExactly(
                        tuple("event.endpoint", "event.endpoint"),
                        tuple("event.result", "status"),
                        tuple("event.logger_name", "logger_name"),
                        tuple("event.elapsedMs", "elapsedMs"),
                        // The rule's own status Data reads another field: this one takes its whole path.
                        tuple("event.status", "event_status"),
                        tuple("event._timestamp", "timestamp"));
    }

    @Test
    void theRenamedNoteNamesAKeyOfHeldJsonWhoseLeadingUnderscoreIsDropped() {
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("input", "json");
        mapping.put("json_fields", List.of("event"));
        mapping.put("events", List.of(Map.of("name", "x", "fields", List.of(
                entry("EventDetail/Process/Data", "timestamp", "event._timestamp"),
                entry("EventDetail/Process/Data", "elapsedMs", "event.elapsedMs")))));

        assertThat(DataNames.renamedNote(mapping)).contains("'_timestamp' -> 'timestamp'")
                .doesNotContain("elapsedMs");
    }

    @Test
    void itemsNamedAlikeAreToldApartByTheStepsBeforeThem() {
        final Map<String, String> names = DataNames.itemNames(List.of("Root/User", "Root/Target/User", "Root/Ip",
                "payload.op"));

        assertThat(names).containsEntry("Root/User", "Root.User").containsEntry("Root/Target/User", "Target.User")
                .containsEntry("Root/Ip", "Ip").containsEntry("payload.op", "payload.op");
    }

    @Test
    void anItemsNameDropsItsLeadingUnderscores() {
        // Stroom's Elasticsearch indexing drops any key starting with _ (decided by the user 2026-12-02).
        assertThat(DataNames.itemName("_type")).isEqualTo("type");
        assertThat(DataNames.itemName("__meta_")).isEqualTo("meta_");
        assertThat(DataNames.itemName("payload/_source/@_id")).isEqualTo("id");
        assertThat(DataNames.itemName("labels['_hidden']")).isEqualTo("hidden");
        assertThat(DataNames.itemName("EventData/Data[@Name='_Level']")).isEqualTo("Level");
        // A name of underscores only keeps a safe one.
        assertThat(DataNames.itemName("_")).isEqualTo("unnamed");
        assertThat(DataNames.itemName("___")).isEqualTo("unnamed");
    }

    @Test
    void itemsNamedAlikeOnceTheirUnderscoresAreDroppedAreToldApart() {
        final Map<String, String> names = DataNames.itemNames(List.of("_id", "id", "Root/_x", "Other/x", "_",
                "__"));

        // By the steps before them where they differ; else the one named so already keeps it and the others are
        // numbered in order.
        assertThat(names).containsEntry("id", "id").containsEntry("_id", "id_2")
                .containsEntry("Root/_x", "Root.x").containsEntry("Other/x", "Other.x")
                .containsEntry("_", "unnamed").containsEntry("__", "unnamed_2");
    }

    @Test
    void aDataNameDropsItsLeadingUnderscoresOnly() {
        assertThat(DataNames.dataName("_type")).isEqualTo("type");
        assertThat(DataNames.dataName("__type_")).isEqualTo("type_");
        assertThat(DataNames.dataName("a_b")).isEqualTo("a_b");
        assertThat(DataNames.dataName("_")).isEqualTo(DataNames.UNNAMED);
        assertThat(DataNames.dataName("")).isEmpty();
        assertThat(DataNames.dataName(null)).isNull();
    }

    @Test
    void aNameDroppingMakesLikeAnotherOfItsElementIsNumbered() {
        final List<String> names = List.of("_type", "type", "__", "_", "_type", "__type", "unnamed_x");

        assertThat(List.of(0, 1, 2, 3, 4, 5, 6).stream().map(at -> DataNames.inElement(names, at)).toList())
                // The name already so keeps it; each other source name numbered in order, the same one alike.
                .containsExactly("type_2", "type", "unnamed", "unnamed_2", "type_2", "type_3", "unnamed_x");
        assertThat(DataNames.inElement(List.of("_a"), 0)).isEqualTo("a");
    }

    @Test
    void theNoteSaysWhichNamesWereChanged() {
        final Map<String, Object> mapping = Map.of("events", List.of(Map.of("fields", List.of(
                Map.of("path", "EventDetail/Data", "data_name", "_type", "field", "x"),
                Map.of("path", "EventDetail/Data", "data_name", "index", "field", "_index"),
                Map.of("path", "EventDetail/Data", "data_name", "kept", "field", "kept"),
                Map.of("path", "EventDetail/Data", "data_name", "a", "data_parent", "_meta", "field", "a")))),
                "pairs", List.of(Map.of("field", "body", "style", "equals", "keys", List.of("_rule", "user"))));

        final String note = DataNames.renamedNote(mapping);

        assertThat(note).contains("without leading underscores").contains("'_type' -> 'type'")
                .contains("'_index' -> 'index'").contains("'_meta' -> 'meta'").contains("'_rule' -> 'rule'")
                .doesNotContain("kept").doesNotContain("user");
        assertThat(DataNames.renamedNote(Map.of("events", List.of()))).isNull();
        assertThat(DataNames.renamedNote(null)).isNull();
    }

    @Test
    void theMappingDropsADataNamesLeadingUnderscores() {
        final Map<String, Object> mapping = Map.of("input", "json", "events", List.of(Map.of(
                "name", "logon", "fields", List.of(
                        Map.of("path", "EventTime/TimeCreated", "field", "time"),
                        Map.of("path", "EventDetail/TypeId", "value", "Logon"),
                        Map.of("path", "EventDetail/Authenticate/Action", "value", "Logon"),
                        Map.of("path", "EventDetail/Authenticate/Data", "data_name", "_type", "field", "_type"),
                        Map.of("path", "EventDetail/Authenticate/Data", "data_name", "type", "field", "type"),
                        Map.of("path", "EventDetail/Authenticate/Data", "data_name", "_level", "field", "_level"),
                        Map.of("path", "EventDetail/Authenticate/Data", "data_name", "__", "field", "x")))));

        final TranslationMapping parsed = TranslationMapping.fromJson(mapping);

        assertThat(parsed.events().getFirst().fields().stream()
                .filter(entry -> entry.dataName() != null)
                .map(FieldMapping::dataName)
                .toList()).containsExactly("type_2", "type", "level", "unnamed");
    }

    // Chat 212 (2026-12-07): a rule's data list names a key below a wrapper the mapping marks from below it.
    @Test
    void aRulesDataListNamesKeysBelowAWrapperFromBelowIt() {
        final Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("name", "mail_access");
        rule.put("fields", List.of(
                Map.of("path", "EventDetail/TypeId", "value", "MailItemsAccessed"),
                Map.of("path", "EventDetail/Process/Action", "value", "Execute")));
        rule.put("data", List.of("event.Item.Attachments", "event.MailboxOwnerUPN", "user.name", "Workload"));
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("input", "json");
        mapping.put("events", List.of(rule));

        assertThat(dataNamesOf(TranslationMapping.fromJson(mapping)))
                .containsExactly("event_Item_Attachments", "event_MailboxOwnerUPN", "user_name", "Workload");

        mapping.put("wrapper_fields", List.of("event"));

        assertThat(dataNamesOf(TranslationMapping.fromJson(mapping)))
                .containsExactly("Item_Attachments", "MailboxOwnerUPN", "user_name", "Workload");
    }

    @Test
    void aSelectorLikeDataNameIsRefusedWithTheItemsName() {
        for (final String selector : List.of("EventData/Data/@Name", "@Name", "Data[@Name='X']", "count(x)", "a*",
                "payload//User")) {
            assertThat(DataNames.selectorLike(selector)).as(selector).isTrue();
        }
        assertThat(DataNames.selectorLike("TargetUserName")).isFalse();
        assertThat(DataNames.selectorLike("payload.op")).isFalse();
        assertThat(DataNames.problem("EventDetail/Authenticate/Data", "EventData/Data[@Name='TargetUserName']",
                "EventData/Data[@Name='TargetUserName']"))
                .contains("reads like a path or selector").contains("'TargetUserName'");
        assertThat(DataNames.problem("EventDetail/Authenticate/Data", "TargetUserName", null)).isNull();
        // A JSON key its field names in brackets is the key's own spelling, not a selector: kept for a data_name
        // given so (decided by the user 2026-12-02), though the tools never write one.
        assertThat(DataNames.problem("EventDetail/Authenticate/Data", "app.kubernetes.io/name",
                "labels['app.kubernetes.io/name']")).isNull();
        assertThat(DataNames.problem("EventDetail/Authenticate/Data", "app.kubernetes.io/name", "labels.app"))
                .isNotNull();
    }

    @Test
    void theMappingRefusesASelectorLikeDataName() {
        final Map<String, Object> mapping = Map.of("input", "xml", "record", "Event", "events", List.of(Map.of(
                "name", "logon", "fields", List.of(
                        Map.of("path", "EventTime/TimeCreated", "field", "System/TimeCreated/@SystemTime"),
                        Map.of("path", "EventDetail/TypeId", "value", "Logon"),
                        Map.of("path", "EventDetail/Authenticate/Action", "value", "Logon"),
                        Map.of("path", "EventDetail/Authenticate/Data", "data_name", "EventData/Data/@Name",
                                "field", "EventData/Data/@Name")))));

        assertThatThrownBy(() -> TranslationMapping.fromJson(mapping))
                .isInstanceOf(MappingValidationException.class)
                .hasMessageContaining("data_name 'EventData/Data/@Name' reads like a path or selector")
                .hasMessageContaining("data_name 'Name'");
    }

    // Decided by the user 2026-12-09 (an Azure Log Analytics feed's OData keys drafted as Names the mapping refused,
    // its refusal offering a name it refused too): one route for a key's spelling into a Name.
    @Test
    void aKeysRefusedCharactersAreUnderscoredAndTrimmed() {
        assertThat(DataNames.plainName("@odata.id")).isEqualTo("odata.id");
        assertThat(DataNames.plainName("Target@odata.type")).isEqualTo("Target_odata.type");
        assertThat(DataNames.plainName("a/b")).isEqualTo("a_b");
        assertThat(DataNames.plainName("c[0]")).isEqualTo("c_0");
        assertThat(DataNames.plainName("d(e)")).isEqualTo("d_e");
        assertThat(DataNames.plainName("f*")).isEqualTo("f");
        assertThat(DataNames.plainName("g]h")).isEqualTo("g_h");
        assertThat(DataNames.plainName("i)j")).isEqualTo("i_j");
        // A run is one underscore.
        assertThat(DataNames.plainName("k/@[*l")).isEqualTo("k_l");
        // A bracketed key's quotes go with its brackets; an apostrophe in a word stays.
        assertThat(DataNames.plainName("headers['host']")).isEqualTo("headers_host");
        assertThat(DataNames.plainName("headers[\"host\"]")).isEqualTo("headers_host");
        assertThat(DataNames.plainName("a['it''s']")).isEqualTo("a_it''s");
        assertThat(DataNames.plainName("Author's ID")).isEqualTo("Author's ID");
        assertThat(DataNames.plainName("Author's ID/x")).isEqualTo("Author's ID_x");
        // Nothing else: kept as spelt, its own underscores and dots included.
        assertThat(DataNames.plainName("_id_")).isEqualTo("_id_");
        assertThat(DataNames.plainName("log.level")).isEqualTo("log.level");
        assertThat(DataNames.plainName("@*")).isEmpty();
        assertThat(DataNames.plainName(null)).isNull();
    }

    @Test
    void aKeyOfJsonHoldingAnyRefusedCharacterIsNamedAsNoSelector() {
        final DataNaming json = new DataNaming(true, List.of("event"), List.of());

        for (final String key : List.of("@odata.id", "a/b", "c[0]", "d(e)", "f*", "g]h", "i)j", "@", "*")) {
            final String alone = JsonFieldNames.of(List.of(key));
            final String nested = JsonFieldNames.of(List.of("meta", key));
            final String held = JsonFieldNames.of(List.of("event", key));
            for (final String field : List.of(alone, nested, held)) {
                assertThat(DataNames.itemName(field, json)).as(field)
                        .isNotEmpty()
                        .satisfies(name -> assertThat(DataNames.selectorLike(name)).isFalse())
                        .satisfies(name -> assertThat(DataNames.problem("EventDetail/Unknown/Data", name, field))
                                .isNull());
            }
        }
        assertThat(DataNames.itemName("['@odata.id']", json)).isEqualTo("odata.id");
        assertThat(DataNames.itemName("['Target@odata.type']", json)).isEqualTo("Target_odata.type");
        assertThat(DataNames.itemName("event['@odata.id']", json)).isEqualTo("odata.id");
        assertThat(DataNames.itemName("meta['@odata.id']", json)).isEqualTo("meta_odata.id");
        assertThat(DataNames.itemName("['@']", json)).isEqualTo(DataNames.UNNAMED);
    }

    @Test
    void anObjectsKeysAreNamedAsKeysOfJsonBelowIt() {
        assertThat(DataNames.objectKeyNames(List.of("['@odata.id']", "['Target@odata.type']", "Target", "c[0]",
                "d(e)", "f*", "user.name", "_id", "plain"), null)).containsExactly(
                Map.entry("['@odata.id']", "odata.id"),
                Map.entry("['Target@odata.type']", "Target_odata.type"),
                Map.entry("Target", "Target"),
                Map.entry("c[0]", "c_0"),
                Map.entry("d(e)", "d_e"),
                Map.entry("f*", "f"),
                Map.entry("user.name", "user_name"),
                Map.entry("_id", "id"),
                Map.entry("plain", "plain"));
        assertThat(DataNames.objectKeyNames(List.of("user.name"), DataNameJoin.DOT))
                .containsEntry("user.name", "user.name");
    }

    @Test
    void anObjectsKeysNamedAlikeAreNumberedAfterTheOneSpeltSo() {
        assertThat(DataNames.objectKeyNames(List.of("['a/b']", "a_b", "@x", "x", "['@x.y']", "['x.y']"), null))
                .containsExactly(
                        Map.entry("['a/b']", "a_b_2"),
                        Map.entry("a_b", "a_b"),
                        Map.entry("@x", "x_2"),
                        Map.entry("x", "x"),
                        Map.entry("['@x.y']", "x.y_2"),
                        Map.entry("['x.y']", "x.y"));
        // Two keys alike, neither spelt so: numbered in order.
        assertThat(DataNames.objectKeyNames(List.of("@x", "*x"), null))
                .containsExactly(Map.entry("@x", "x"), Map.entry("*x", "x_2"));
    }

    @Test
    void theRefusalOnlyOffersANameItAccepts() {
        // As ToolText.repr gives it: in single quotes, or double where it holds one.
        final Pattern offered = Pattern.compile("e\\.g\\. data_name (?:'([^']*)'|\"([^\"]*)\")");
        for (final String given : List.of("['@odata.id']", "@odata.id", "['Target@odata.type']", "a/b", "c[0]",
                "d(e)", "f*", "EventData/Data[@Name='Tar@get']", "Data[@Name='*']", "@*", "x[@k='(a)']/y")) {
            final String problem = DataNames.problem("EventDetail/Unknown/Data", given, null);
            assertThat(problem).as(given).isNotNull();
            final Matcher matcher = offered.matcher(problem);
            assertThat(matcher.find()).as(problem).isTrue();
            final String offer = Objects.requireNonNullElse(matcher.group(1), matcher.group(2));
            assertThat(offer).as(given).isNotEmpty();
            assertThat(DataNames.problem("EventDetail/Unknown/Data", offer, null)).as(offer).isNull();
        }
    }

    private static List<String> dataNamesOf(final TranslationMapping mapping) {
        return mapping.events().getFirst().fields().stream()
                .map(FieldMapping::dataName)
                .filter(name -> name != null)
                .toList();
    }

    // A fields entry: a Data where named, else an element reading the field.
    private static Map<String, Object> entry(final String path, final String dataName, final String field) {
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("path", path);
        if (dataName != null) {
            entry.put("data_name", dataName);
        }
        entry.put("field", field);
        return entry;
    }
}
