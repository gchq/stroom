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

import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.fielddoc.MappingReasons;
import stroom.ai.impl.tools.generation.FieldMapping;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.sample.ToolJson;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The Mapping reasons derived from what a build records ([RecordedReasons]): only what is recorded, nothing for what
/// isn't.
class TestRecordedReasons {

    @Test
    void nothingRecordedGivesNoReasons() {
        final MappingReasons reasons = RecordedReasons.of(null, null, null);

        assertThat(reasons.keptAsData()).isEmpty();
        assertThat(reasons.placed()).isEmpty();
        assertThat(reasons.descriptions()).isEmpty();
        assertThat(reasons.chosen()).isEmpty();
        // Notes with no catalogue, and an empty record, say nothing either.
        final MappingReasons empty = RecordedReasons.of(Map.of(), Map.of(), "");
        assertThat(empty.keptAsData()).isEmpty();
        assertThat(empty.placed()).isEmpty();
        assertThat(empty.chosen()).isEmpty();
    }

    @Test
    void theCatalogueGivesTheFieldsKeptAsDataAndTheDescriptionsConfirmed() {
        final MappingReasons reasons = RecordedReasons.of(notes(Map.of()), null, null);

        assertThat(reasons.keptAsData()).containsExactly(Map.entry("Logon", Map.of("event.Detail",
                "No element means it")));
        // The proposed event type's description isn't the user's: left out.
        assertThat(reasons.descriptions()).containsExactly(Map.entry("Logon", "A logon."));
    }

    @Test
    void thePlacementsAppliedForTheAgentAreSaidWithWhereTheyCameFrom() {
        final Map<String, Object> confirming = new LinkedHashMap<>();
        confirming.put(CatalogueEventTypesTool.APPLIED_FOR_AGENT, List.of("Logon Outcome/Description",
                "Logon User/Name", "Missing Outcome/Description", "Logoff Outcome/Reason", "nospace"));
        confirming.put(CatalogueEventTypesTool.APPLIED_ORIGIN, Map.of(
                "Logon Outcome/Description", "look and review",
                // Applied, then taken out of the catalogue since: nothing said.
                "Logon User/Name", "look",
                // An event type the catalogue no longer has.
                "Missing Outcome/Description", "review",
                // An origin not known.
                "Logoff Outcome/Reason", "something else"));

        final MappingReasons reasons = RecordedReasons.of(notes(confirming), null, null);

        assertThat(reasons.placed()).containsExactly(Map.entry("Logon", Map.of("Outcome/Description",
                RecordedReasons.BY_BOTH)));
    }

    @Test
    void eachOriginIsSaidAsItsSide() {
        assertThat(RecordedReasons.originReason("look", "A")).isEqualTo(RecordedReasons.BY_LOOK);
        assertThat(RecordedReasons.originReason("review", "A")).isEqualTo(RecordedReasons.BY_REVIEW);
        assertThat(RecordedReasons.originReason("review: fixed value", "A")).isEqualTo(RecordedReasons.BY_REVIEW);
        assertThat(RecordedReasons.originReason("look and review", "A")).isEqualTo(RecordedReasons.BY_BOTH);
        // Each placed the field at a path of its own: the placement at a path is that side's.
        assertThat(RecordedReasons.originReason("look Folder/Path, review Folder/Name", "Folder/Path"))
                .isEqualTo(RecordedReasons.BY_LOOK);
        assertThat(RecordedReasons.originReason("look Folder/Path, review Folder/Name", "Folder/Name"))
                .isEqualTo(RecordedReasons.BY_REVIEW);
        assertThat(RecordedReasons.originReason("look Folder/Path, review Folder/Name", "Other")).isNull();
        assertThat(RecordedReasons.originReason(null, "A")).isNull();
        assertThat(RecordedReasons.originReason("guessed", "A")).isNull();
    }

    @Test
    void theUsersZoneIsSaidOfTheTimesReadInIt() {
        final Map<String, Object> record = Map.of(BuildRecords.TIME_ZONE, Map.of("zone", "Europe/London",
                "how", "form"));
        final List<FieldMapping> entries = common("""
                [{"path": "EventTime/TimeCreated", "field": "ts", "time_format": "yyyy-MM-dd HH:mm:ss",
                  "timezone": "Europe/London"},
                 {"path": "EventTime/TimeCreated", "field": "ts", "time_format": "yyyy-MM-dd HH:mm:ssXXX"}]""");

        final MappingReasons reasons = RecordedReasons.of(null, record, null);

        assertThat(said(reasons, entries.get(0))).containsExactly("The user chose Europe/London for times with no "
                                                                  + "zone");
        assertThat(said(reasons, entries.get(1))).isEmpty();
    }

    @Test
    void theUsersTimeSourceIsSaidOfTheTimeTakenFromTheStream() {
        final Map<String, Object> record = Map.of(BuildRecords.DRAFT_CHOICES, Map.of(TimeSources.TIME_SOURCE_ARG,
                "received"));
        final List<FieldMapping> entries = common("""
                [{"path": "EventTime/TimeCreated", "meta": "ReceivedTime"},
                 {"path": "EventTime/TimeCreated", "field": "ts"}]""");

        final MappingReasons reasons = RecordedReasons.of(null, record, null);

        assertThat(said(reasons, entries.get(0))).containsExactly("The user chose the time the stream was received "
                                                                  + "for records with no time");
        assertThat(said(reasons, entries.get(1))).isEmpty();
    }

    @Test
    void theUsersEventSourceAnswersAreSaidWhereTheRowsStillReadThem() {
        final Map<String, Object> choices = new LinkedHashMap<>();
        choices.put(EventSourceForm.KEPT_KEY, Map.of("Generator", "Mail", "System/Name", "field:product"));
        choices.put(EventSourceAnswers.OPTIONAL_DECIDED, Map.of("Device/IPAddress", EventSourceAnswers.ACCEPTED,
                "Device/MACAddress", EventSourceAnswers.LEFT_OUT));
        final Map<String, Object> record = Map.of(BuildRecords.DRAFT_CHOICES, choices);
        final List<FieldMapping> entries = common("""
                [{"path": "EventSource/Generator", "value": "Mail"},
                 {"path": "EventSource/System/Name", "value": "Changed since"},
                 {"path": "EventSource/Device/IPAddress", "meta": "RemoteAddress"},
                 {"path": "EventSource/Device/MACAddress", "meta": "RemoteMac"}]""");

        final MappingReasons reasons = RecordedReasons.of(null, record, null);

        assertThat(said(reasons, entries.get(0))).containsExactly("The user chose the Generator");
        // The row no longer reads what the user chose: nothing said.
        assertThat(said(reasons, entries.get(1))).isEmpty();
        assertThat(said(reasons, entries.get(2))).containsExactly(RecordedReasons.OPTIONAL_ADDED
                                                                  + " from the stream's header");
        assertThat(said(reasons, entries.get(3))).isEmpty();
    }

    @Test
    void aSystemNameForEachSourceTypeIsSaidOfItsRow() {
        final Map<String, Object> record = Map.of(BuildRecords.SYSTEM, Map.of("system_name",
                "{\"a\": \"A\", \"b\": \"B\"}"));
        final List<FieldMapping> entries = common("""
                [{"path": "EventSource/System/Name", "field": "type", "map": {"a": "A", "b": "B"}}]""");

        assertThat(said(RecordedReasons.of(null, record, null), entries.getFirst()))
                .containsExactly(RecordedReasons.NAMES_EACH);
    }

    @Test
    void theDomainSplitKeptWithTheXsltIsSaidOfTheIdsAndDomains() {
        final String split = KeptMapping.withBlock("", TranslationBuilds.DOMAIN_CHOSEN,
                Map.of("user -> EventSource/User/Id", DomainSplits.SPLIT));
        final List<FieldMapping> entries = common("""
                [{"path": "EventSource/User/Id", "field": "user", "transform": "strip_domain"},
                 {"path": "EventSource/User/Domain", "field": "user", "transform": "domain"},
                 {"path": "EventDetail/Authenticate/User/Id", "field": "user", "transform": "strip_domain"}]""");

        final MappingReasons reasons = RecordedReasons.of(null, null, split);

        assertThat(said(reasons, entries.get(0))).containsExactly(RecordedReasons.SPLIT_DOMAIN);
        assertThat(said(reasons, entries.get(1))).containsExactly(RecordedReasons.SPLIT_DOMAIN);
        assertThat(said(reasons, entries.get(2))).isEmpty();

        final String kept = KeptMapping.withBlock("", TranslationBuilds.DOMAIN_CHOSEN,
                Map.of("user -> EventSource/User/Id", DomainSplits.KEEP));
        final List<FieldMapping> whole = common("""
                [{"path": "EventSource/User/Id", "field": "user"}]""");
        assertThat(said(RecordedReasons.of(null, null, kept), whole.getFirst()))
                .containsExactly(RecordedReasons.KEEP_DOMAIN);
    }

    // What the reasons say of an entry, as its row would.
    private static List<String> said(final MappingReasons reasons, final FieldMapping entry) {
        return reasons.chosen().stream()
                .filter(chosen -> chosen.appliesTo(entry.strippedPath(), entry))
                .map(MappingReasons.Chosen::reason)
                .toList();
    }

    // A mapping's common entries.
    @SuppressWarnings("unchecked")
    private static List<FieldMapping> common(final String entries) {
        final Map<String, Object> json = new LinkedHashMap<>();
        json.put("input", "data_splitter");
        json.put("common", ToolJson.loads(entries));
        json.put("events", List.of(Map.of("name", "any", "fields", List.of(Map.of("path", "EventDetail/TypeId",
                "value", "Any")))));
        return TranslationMapping.fromJson(json).common();
    }

    // Source notes with a catalogue of a confirmed Logon, keeping a field as Data, placing its Outcome/Description,
    // and a proposed Logoff; and the confirmation's marks given.
    @SuppressWarnings("unchecked")
    private static Map<String, Object> notes(final Map<String, Object> confirming) {
        final Map<String, Object> notes = new LinkedHashMap<>((Map<String, Object>) ToolJson.loads("""
                {"event_types": [
                  {"type_id": "Logon", "title": "Logon", "description": "A logon.", "event_detail": "Authenticate",
                   "action": "Logon", "basis": "agent_knowledge", "confidence": "high", "status": "confirmed",
                   "recognised_by": [{"when": [{"field": "Operation", "equals": "Logon"}], "names": []}],
                   "placements": [{"path": "Outcome/Description", "field": "why"}],
                   "kept_as_data": {"event.Detail": "No element means it"}},
                  {"type_id": "Logoff", "title": "Logoff", "description": "A logoff.", "event_detail": "Authenticate",
                   "action": "Logoff", "basis": "agent_knowledge", "confidence": "high", "status": "proposed",
                   "recognised_by": [{"when": [{"field": "Operation", "equals": "Logoff"}], "names": []}],
                   "placements": [{"path": "Outcome/Reason", "field": "reason"}]}]}"""));
        notes.put(RecordSourceNotesTool.CONFIRMING, confirming);
        return notes;
    }
}
