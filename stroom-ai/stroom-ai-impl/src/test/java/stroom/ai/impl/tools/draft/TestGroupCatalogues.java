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

package stroom.ai.impl.tools.draft;

import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.EventType;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// A feed's catalogues in its one source notes doc, one a source type group: each group's build reads and writes
/// only its own, and promotion writes back only the build's.
class TestGroupCatalogues {

    private static final String SECURITY = "Security";
    private static final String INTEGRATION = "Integration";

    @Test
    void aGroupsViewHoldsItsOwnCatalogueOnlyTheSharedNotesKept() {
        final Map<String, Object> stored = stored(entry(SECURITY, "Authenticate-Logon"));

        final Map<String, Object> security = GroupCatalogues.view(stored, SECURITY);
        final Map<String, Object> integration = GroupCatalogues.view(stored, INTEGRATION);

        assertThat(SourceNotes.catalogue(security).eventTypes()).extracting(EventType::typeId)
                .containsExactly("Authenticate-Logon");
        assertThat(security).containsEntry(GroupCatalogues.VIEW_GROUP, SECURITY).containsEntry("summary",
                "A source.");
        // A new group starts with an empty catalogue of its own, the shared notes kept.
        assertThat(SourceNotes.catalogue(integration)).isNull();
        assertThat(integration).containsEntry("summary", "A source.").containsKey("fields");
        assertThat(GroupCatalogues.others(integration)).singleElement()
                .satisfies(other -> assertThat(other.group()).isEqualTo(SECURITY));
        assertThat(GroupCatalogues.others(security)).isEmpty();
        assertThat(GroupCatalogues.view(null, SECURITY)).isNull();
    }

    @Test
    void aGroupsCatalogueIsWrittenToItsOwnEntryTheOthersAsTheyWere() {
        final Map<String, Object> view = new LinkedHashMap<>(GroupCatalogues.view(stored(entry(SECURITY,
                "Authenticate-Logon")), INTEGRATION));
        view.put(SourceNotes.EVENT_TYPES, List.of(type("Send-Message")));
        view.put(SourceNotes.CATCH_ALL, Map.of("status", "proposed"));

        final Map<String, Object> written = GroupCatalogues.stored(view);

        assertThat(written).doesNotContainKeys(SourceNotes.EVENT_TYPES, SourceNotes.CATCH_ALL,
                GroupCatalogues.VIEW_GROUP);
        assertThat(GroupCatalogues.entries(written)).extracting(entry -> entry.get(GroupCatalogues.GROUP))
                .containsExactly(SECURITY, INTEGRATION);
        assertThat(SourceNotes.catalogue(GroupCatalogues.view(written, SECURITY)).eventTypes())
                .extracting(EventType::typeId).containsExactly("Authenticate-Logon");
        assertThat(SourceNotes.catalogue(GroupCatalogues.view(written, INTEGRATION)).eventTypes())
                .extracting(EventType::typeId).containsExactly("Send-Message");
    }

    @Test
    void aFeedOfNoGroupsKeepsOneEntryNamingNone() {
        final Map<String, Object> notes = new LinkedHashMap<>();
        notes.put("source", "Acme");
        notes.put(SourceNotes.EVENT_TYPES, List.of(type("Authenticate-Logon")));

        final Map<String, Object> written = GroupCatalogues.stored(notes);

        assertThat(GroupCatalogues.entries(written)).singleElement()
                .satisfies(entry -> assertThat(entry).doesNotContainKey(GroupCatalogues.GROUP)
                        .containsKey(SourceNotes.EVENT_TYPES));
        assertThat(SourceNotes.catalogue(GroupCatalogues.view(written, null)).eventTypes()).hasSize(1);
        assertThat(SourceNotes.catalogue(GroupCatalogues.view(written, " "))).isNotNull();
        // The flat keys of notes written before catalogues were kept a group are no catalogue.
        assertThat(SourceNotes.catalogue(GroupCatalogues.view(notes, null))).isNull();
    }

    @Test
    void anEntryLeftWithNoCatalogueKeysIsRemoved() {
        final Map<String, Object> view = new LinkedHashMap<>(GroupCatalogues.view(stored(entry(SECURITY,
                "Authenticate-Logon"), entry(INTEGRATION, "Send-Message")), INTEGRATION));
        GroupCatalogues.ENTRY_KEYS.forEach(view::remove);

        assertThat(GroupCatalogues.entries(GroupCatalogues.stored(view)))
                .extracting(entry -> entry.get(GroupCatalogues.GROUP)).containsExactly(SECURITY);
        assertThat(GroupCatalogues.stored(Map.of("source", "Acme"))).doesNotContainKey(GroupCatalogues.CATALOGUES);
    }

    @Test
    void writtenBackTheBuildsGroupIsTheCopysAndEveryOtherTheOriginals() {
        final Map<String, Object> original = stored(entry(SECURITY, "Authenticate-Logon"));
        // The copy holds a stale Security entry (as carried) and its own Integration one, and new shared notes.
        final Map<String, Object> copy = stored(entry(SECURITY, "Stale-Type"), entry(INTEGRATION, "Send-Message"));
        copy.put("summary", "A source, documented further.");

        final Map<String, Object> back = GroupCatalogues.writtenBack(original, copy, INTEGRATION);

        assertThat(back).containsEntry("summary", "A source, documented further.");
        assertThat(SourceNotes.catalogue(GroupCatalogues.view(back, SECURITY)).eventTypes())
                .extracting(EventType::typeId).containsExactly("Authenticate-Logon");
        assertThat(SourceNotes.catalogue(GroupCatalogues.view(back, INTEGRATION)).eventTypes())
                .extracting(EventType::typeId).containsExactly("Send-Message");
        // A build of no group writes back the feed's one catalogue; with no original, the copy's.
        assertThat(GroupCatalogues.entries(GroupCatalogues.writtenBack(null, copy, INTEGRATION)))
                .extracting(entry -> entry.get(GroupCatalogues.GROUP)).containsExactly(INTEGRATION);
    }

    @Test
    void anotherGroupsEntryHoldingNoCatalogueIsNoneToCompare() {
        final Map<String, Object> notes = stored(Map.of(GroupCatalogues.GROUP, SECURITY, GroupCatalogues.MADE_BY,
                "catalogue_event_types"));

        final List<GroupCatalogues.Other> others = GroupCatalogues.others(GroupCatalogues.view(notes,
                INTEGRATION));

        assertThat(others).isEmpty();
        final Catalogue none = SourceNotes.catalogue(GroupCatalogues.view(notes, SECURITY));
        assertThat(none).isNull();
    }

    @SafeVarargs
    private static Map<String, Object> stored(final Map<String, Object>... entries) {
        final Map<String, Object> notes = new LinkedHashMap<>();
        notes.put("source", "Acme");
        notes.put("summary", "A source.");
        notes.put("fields", List.of(Map.of("field", "user", "meaning", "Who")));
        notes.put(GroupCatalogues.CATALOGUES, List.of(entries));
        return notes;
    }

    private static Map<String, Object> entry(final String group, final String typeId) {
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put(GroupCatalogues.GROUP, group);
        entry.put(SourceNotes.EVENT_TYPES, List.of(type(typeId)));
        entry.put(SourceNotes.CATCH_ALL, Map.of("status", "confirmed"));
        return entry;
    }

    private static Map<String, Object> type(final String typeId) {
        final Map<String, Object> type = new LinkedHashMap<>();
        type.put("type_id", typeId);
        type.put("event_detail", "Authenticate");
        type.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", "action", "equals", "x")))));
        type.put("status", "confirmed");
        return type;
    }
}
