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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/// A feed's catalogues of event types, one a source type group, in its one source notes doc (decided by the user
/// 2026-12-03). The notes block keeps them as a list, `catalogues`, each entry a catalogue's keys ([#ENTRY_KEYS])
/// and the `group` it is for; a feed with no source type groups keeps one entry, naming no group:
///
/// ```
/// "catalogues": [{"group": "Security", "event_types": [...], "catch_all": {...}, "scope": {...}},
///                {"group": "Integration", "event_types": [...], ...}]
/// ```
///
/// The source-wide notes (the field dictionary, summary, documents, references) sit beside the list, shared by every
/// group. A build reads its notes as a view ([#view]): its own group's entry lifted to the top of the notes (as
/// [SourceNotes#catalogue] and the draft read a catalogue), the list kept for the other groups' entries, and the
/// group named ([#VIEW_GROUP]) so the notes are written back to the same entry ([#stored]). A build of one group
/// never sees or changes another group's catalogue, and promotion writes back only the build's own entry
/// ([#writtenBack]).
public final class GroupCatalogues {

    /// The notes block's key for the list of catalogues.
    public static final String CATALOGUES = "catalogues";
    /// A catalogue entry's key for the source type group it is for; none for a feed's one catalogue.
    public static final String GROUP = "group";
    /// A view's key for the group whose entry it lifted (never written to a doc).
    public static final String VIEW_GROUP = "catalogue_group";
    /// The catalogue's confirmation in progress, kept in its entry.
    public static final String CONFIRMING = "confirming";
    /// Where the catalogue came from, kept in its entry.
    public static final String MADE_BY = "made_by";
    /// The keys of a catalogue entry (besides its `group`): the catalogue's ([SourceNotes#CATALOGUE_KEYS]), its
    /// confirmation in progress and where it came from.
    public static final List<String> ENTRY_KEYS = List.of(SourceNotes.EVENT_TYPES, SourceNotes.CATCH_ALL, "scope",
            Catalogue.CHECKED_FEEDS, Catalogue.KEPT_UNKNOWN, CONFIRMING, MADE_BY);

    private GroupCatalogues() {
        // Static only.
    }

    /// A doc's notes as a build of a group reads them: the group's entry lifted to the top, the list kept.
    ///
    /// @param stored The notes as the doc holds them ([SourceNotes#readNotes]), or null.
    /// @param group  The build's source type group, or null (blank) for a build of no group.
    /// @return The view; null for null notes. With no entry for the group, the view holds no catalogue (a new
    /// group starts with an empty one).
    public static Map<String, Object> view(final Map<String, Object> stored, final String group) {
        if (stored == null) {
            return null;
        }
        final String wanted = normalised(group);
        final Map<String, Object> out = new LinkedHashMap<>(stored);
        ENTRY_KEYS.forEach(out::remove);
        out.remove(VIEW_GROUP);
        entryOf(stored, wanted).ifPresent(entry -> ENTRY_KEYS.stream()
                .filter(entry::containsKey)
                .forEach(key -> out.put(key, entry.get(key))));
        if (wanted != null) {
            out.put(VIEW_GROUP, wanted);
        }
        return out;
    }

    /// The notes as a doc holds them, from a view: the view's own catalogue keys written into its group's entry
    /// (in its place in the list, else after the others), the other entries as they were.
    ///
    /// @param view A view ([#view]), or notes holding no list (a new doc's).
    /// @return The notes to write: the shared notes and `catalogues`, no catalogue keys at the top.
    public static Map<String, Object> stored(final Map<String, Object> view) {
        final Map<String, Object> source = NullSafe.map(view);
        final String group = normalised(JsonValues.text(source.get(VIEW_GROUP)));
        final Map<String, Object> own = new LinkedHashMap<>();
        if (group != null) {
            own.put(GROUP, group);
        }
        final List<String> held = ENTRY_KEYS.stream()
                .filter(source::containsKey)
                .toList();
        held.forEach(key -> own.put(key, source.get(key)));
        // An entry with no catalogue keys left is removed.
        final List<Map<String, Object>> entries = withEntry(entries(source), group, held.isEmpty()
                ? null
                : own);
        final Map<String, Object> out = new LinkedHashMap<>(source);
        ENTRY_KEYS.forEach(out::remove);
        out.remove(VIEW_GROUP);
        out.remove(CATALOGUES);
        if (!entries.isEmpty()) {
            out.put(CATALOGUES, entries);
        }
        return out;
    }

    /// A working copy written back over the doc it was carried from: the copy's shared notes and its group's entry,
    /// every other group's entry as the original holds it (promotion never replaces another group's catalogue).
    ///
    /// @param original The original's notes, as stored, or null.
    /// @param copy     The working copy's notes, as stored.
    /// @param group    The build's source type group, or null for a build of no group.
    /// @return The notes to write back, as stored.
    public static Map<String, Object> writtenBack(final Map<String, Object> original,
                                                  final Map<String, Object> copy,
                                                  final String group) {
        final String wanted = normalised(group);
        final Map<String, Object> out = new LinkedHashMap<>(NullSafe.map(copy));
        final List<Map<String, Object>> entries = withEntry(entries(NullSafe.map(original)), wanted,
                entryOf(NullSafe.map(copy), wanted).orElse(null));
        out.remove(CATALOGUES);
        if (!entries.isEmpty()) {
            out.put(CATALOGUES, entries);
        }
        return out;
    }

    /// @param notes Notes, stored or a view.
    /// @return Each entry of the list (copies), in order.
    public static List<Map<String, Object>> entries(final Map<String, Object> notes) {
        final List<Map<String, Object>> out = new ArrayList<>();
        JsonValues.maps(NullSafe.map(notes).get(CATALOGUES)).forEach(entry -> out.add(new LinkedHashMap<>(entry)));
        return out;
    }

    /// The other groups' catalogues, for a build of one group to compare its own with.
    ///
    /// @param view A view ([#view]).
    /// @return Each other entry's group and catalogue, in the list's order; entries holding no catalogue left out.
    public static List<Other> others(final Map<String, Object> view) {
        final String own = normalised(JsonValues.text(NullSafe.map(view).get(VIEW_GROUP)));
        final List<Other> out = new ArrayList<>();
        for (final Map<String, Object> entry : entries(view)) {
            final String group = normalised(JsonValues.text(entry.get(GROUP)));
            if (Objects.equals(group, own)) {
                continue;
            }
            final Catalogue catalogue = SourceNotes.catalogue(entry);
            if (catalogue != null) {
                out.add(new Other(group, catalogue));
            }
        }
        return out;
    }

    /// @param stored The notes as a doc holds them.
    /// @param group  A group, or null for the entry naming none.
    /// @return That group's entry; empty when there is none.
    public static Optional<Map<String, Object>> entryOf(final Map<String, Object> stored, final String group) {
        final String wanted = normalised(group);
        return entries(stored).stream()
                .filter(entry -> Objects.equals(normalised(JsonValues.text(entry.get(GROUP))), wanted))
                .findFirst();
    }

    // The entries with the group's replaced by the one given (in its place, else last); removed for null.
    private static List<Map<String, Object>> withEntry(final List<Map<String, Object>> entries,
                                                       final String group,
                                                       final Map<String, Object> entry) {
        final List<Map<String, Object>> out = new ArrayList<>();
        boolean placed = false;
        for (final Map<String, Object> each : entries) {
            if (Objects.equals(normalised(JsonValues.text(each.get(GROUP))), group)) {
                if (entry != null && !placed) {
                    out.add(entry);
                }
                placed = true;
            } else {
                out.add(each);
            }
        }
        if (!placed && entry != null) {
            out.add(entry);
        }
        return out;
    }

    // A group's name, null for none (blank).
    private static String normalised(final String group) {
        return NullSafe.isBlankString(group)
                ? null
                : group.strip();
    }


    // --------------------------------------------------------------------------------


    /// Another group's catalogue.
    ///
    /// @param group     The group, or null for an entry naming none.
    /// @param catalogue Its catalogue.
    public record Other(String group, Catalogue catalogue) {

    }
}
