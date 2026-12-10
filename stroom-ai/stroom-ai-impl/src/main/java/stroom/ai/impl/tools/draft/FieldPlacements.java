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
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.catalogue.Placement;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/// Where each source field was placed, kept in a feed's source notes beside its field dictionary (shared by its
/// source type groups, decided by the user 2026-12-03): each `{field, path, groups}`, the path from the event's root
/// (`EventDetail/Authenticate/User/Id`, `EventSource/Client/Name`), from the confirmed event types of each group's
/// catalogue. A later group's draft and catalogue offer that placement first for a field of the same name as read
/// ([#offered]); nothing here knows any source's fields.
public final class FieldPlacements {

    /// The notes block's key.
    public static final String KEY = "field_placements";
    /// The mark on a draft's entry placing a field where another group placed it ([SourceNotes#applyToDraft]): taken
    /// only where the event type doesn't read the field itself, and never written into the mapping.
    public static final String OFFERED = "offered_placement";
    /// What a feed's one catalogue (no source type group) is kept under.
    public static final String NO_GROUP = "(no group)";

    private static final String FIELD = "field";
    private static final String PATH = "path";
    private static final String GROUPS = "groups";

    private FieldPlacements() {
        // Static only.
    }

    /// The placements kept, the group's own replaced by those its catalogue's confirmed event types make.
    ///
    /// @param kept      The notes' placements as kept, or null.
    /// @param group     The group, or null for a feed's one catalogue.
    /// @param catalogue The group's catalogue, or null for none.
    /// @return The placements to keep: other groups' as they were, the group's from its catalogue.
    public static List<Map<String, Object>> updated(final Object kept, final String group, final Catalogue catalogue) {
        final String own = said(group);
        final Map<List<String>, Set<String>> byPlacement = new LinkedHashMap<>();
        for (final Map<String, Object> entry : JsonValues.maps(kept)) {
            final Set<String> groups = new LinkedHashSet<>(JsonValues.strings(entry.get(GROUPS)));
            groups.remove(own);
            if (!groups.isEmpty()) {
                byPlacement.computeIfAbsent(List.of(JsonValues.text(entry.get(FIELD)), JsonValues.text(entry.get(
                        PATH))), ignored -> new LinkedHashSet<>()).addAll(groups);
            }
        }
        if (catalogue != null) {
            for (final EventType type : catalogue.eventTypes()) {
                if (!type.confirmed() || type.drop() || NullSafe.isBlankString(type.eventDetail())) {
                    continue;
                }
                for (final Placement placement : type.allPlacements()) {
                    if (placement.field() != null && !placement.path().isBlank()) {
                        byPlacement.computeIfAbsent(List.of(placement.field(), placement.fullPath(
                                type.eventDetail())), ignored -> new LinkedHashSet<>()).add(own);
                    }
                }
            }
        }
        final List<Map<String, Object>> out = new ArrayList<>();
        byPlacement.forEach((placed, groups) -> {
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put(FIELD, placed.get(0));
            entry.put(PATH, placed.get(1));
            entry.put(GROUPS, List.copyOf(groups));
            out.add(entry);
        });
        return out;
    }

    /// The placements other groups made, offered first for the same fields.
    ///
    /// @param notes  Source notes (a build's view, [GroupCatalogues#view]), holding [#KEY].
    /// @param fields The fields to offer for (the records' names as read); null for every one.
    /// @return For each field another group placed, the paths it was placed at, in the order kept.
    public static Map<String, List<String>> offered(final Map<String, Object> notes, final Collection<String> fields) {
        final String own = said(JsonValues.text(NullSafe.map(notes).get(GroupCatalogues.VIEW_GROUP)));
        final Map<String, List<String>> out = new LinkedHashMap<>();
        for (final Map<String, Object> entry : JsonValues.maps(NullSafe.map(notes).get(KEY))) {
            final String field = JsonValues.text(entry.get(FIELD));
            final String path = JsonValues.text(entry.get(PATH));
            final boolean others = JsonValues.strings(entry.get(GROUPS)).stream()
                    .anyMatch(group -> !Objects.equals(group, own));
            if (field.isBlank() || path.isBlank() || !others || (fields != null && !fields.contains(field))) {
                continue;
            }
            final List<String> paths = out.computeIfAbsent(field, ignored -> new ArrayList<>());
            if (!paths.contains(path)) {
                paths.add(path);
            }
        }
        return out;
    }

    /// @param notes Source notes holding [#KEY].
    /// @return The notes doc's "Where fields are placed" part, for people; none without placements.
    public static List<String> table(final Map<String, Object> notes) {
        final List<Map<String, Object>> kept = JsonValues.maps(NullSafe.map(notes).get(KEY));
        if (kept.isEmpty()) {
            return List.of();
        }
        final List<String> lines = new ArrayList<>(List.of("## Where fields are placed", "",
                "| Field | Placed at | By source type group |", "| --- | --- | --- |"));
        kept.forEach(entry -> lines.add("| " + JsonValues.text(entry.get(FIELD)) + " | "
                                        + JsonValues.text(entry.get(PATH)) + " | "
                                        + String.join(", ", JsonValues.strings(entry.get(GROUPS))) + " |"));
        lines.add("");
        return lines;
    }

    private static String said(final String group) {
        return NullSafe.isBlankString(group)
                ? NO_GROUP
                : group.strip();
    }
}
