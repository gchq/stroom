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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.catalogue.Placement;
import stroom.ai.impl.tools.draft.GroupCatalogues;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/// A source type group's catalogue beside the other groups' of its feed ([GroupCatalogues]): consistency across
/// the groups matters for search (the same event typed alike, a field in the same element), so it is offered and
/// said, never refused or asked in a form (decided by the user 2026-12-03):
///
/// - the other groups' event types are candidates ([#candidates]), and `op: adopt` takes one ([#adopted]): its
///   TypeId, description, action element and placements, with this group's own `recognised_by`;
/// - worth a look ([#notes]): an event type of a TypeId another group has, placed otherwise; a source field placed in
///   another element than another group placed it (or kept as Data where it placed it, or the other way round); an
///   event type like another group's under another name (the same action element, its fields placed at the same
///   paths), with the adopt that shares its TypeId.
///
/// Fields are compared by name as read, paths as written; nothing here knows any source.
final class CatalogueAcrossGroups {

    /// A proposal's operation taking another group's event type.
    static final String ADOPT = "adopt";
    /// An adopt's group to take the event type from, where several groups have one of that TypeId.
    static final String FROM_GROUP = "from_group";

    private static final int MAX_NOTES = 20;
    private static final int MAX_CANDIDATES = 60;
    // The keys an adopted event type takes from the other group's: what it is, in event-logging terms.
    private static final List<String> ADOPTED_KEYS = List.of("type_id", "title", "description", "event_detail",
            "action", "success", "actor", "affected", "affected_as", "confidence", EventType.PLACEMENTS,
            EventType.TIMELINE_ROLE, EventType.TIMELINE_PERIOD, EventType.TIMELINE_PERIOD_KEY);
    private static final String DATA = "Data";

    private CatalogueAcrossGroups() {
        // Static only.
    }

    /// @param own    The group's catalogue.
    /// @param others The other groups' catalogues.
    /// @return The other groups' event types the group's catalogue has no TypeId of (drop rules left out): each
    /// `group`, `type_id`, `title`, `event_detail` and the paths it places (`places`); at most a few dozen.
    static List<Map<String, Object>> candidates(final Catalogue own, final List<GroupCatalogues.Other> others) {
        final Set<String> held = typeIds(own);
        final List<Map<String, Object>> out = new ArrayList<>();
        for (final GroupCatalogues.Other other : others) {
            for (final EventType type : other.catalogue().eventTypes()) {
                if (type.drop() || held.contains(type.typeId()) || out.size() >= MAX_CANDIDATES) {
                    continue;
                }
                final Map<String, Object> candidate = new LinkedHashMap<>();
                candidate.put("group", groupSaid(other.group()));
                candidate.put("type_id", type.typeId());
                candidate.put("title", type.title());
                candidate.put("event_detail", type.eventDetail());
                candidate.put("places", List.copyOf(paths(type)));
                out.add(candidate);
            }
        }
        return out;
    }

    /// What is worth a look in the group's catalogue beside the other groups'.
    ///
    /// @param own    The group's catalogue.
    /// @param others The other groups' catalogues.
    /// @return The notes, at most a score (the rest counted).
    static List<String> notes(final Catalogue own, final List<GroupCatalogues.Other> others) {
        final List<String> out = new ArrayList<>();
        for (final EventType type : own.eventTypes()) {
            if (type.drop() || NullSafe.isBlankString(type.eventDetail())) {
                continue;
            }
            for (final GroupCatalogues.Other other : others) {
                sameTypeId(type, other).ifPresent(out::add);
                lookAlike(type, other).ifPresent(out::add);
            }
        }
        out.addAll(fieldsElsewhere(own, others));
        if (out.size() <= MAX_NOTES) {
            return out;
        }
        final List<String> cut = new ArrayList<>(out.subList(0, MAX_NOTES));
        cut.add("... and " + (out.size() - MAX_NOTES) + " more alike");
        return cut;
    }

    /// An `op: adopt` proposal as the `op: add` it stands for: the other group's event type (from `from_group`, else
    /// the one group that has the TypeId), with the proposal's own keys (its `recognised_by` above all) over it.
    ///
    /// @param proposal The adopt proposal.
    /// @param others   The other groups' catalogues.
    /// @return The event type's keys to add, as an add proposal's.
    /// @throws IllegalArgumentException saying why it can't be adopted.
    static Map<String, Object> adopted(final Map<?, ?> proposal, final List<GroupCatalogues.Other> others) {
        final String typeId = JsonValues.text(proposal.get(CatalogueProposals.TYPE_ID)).strip();
        if (typeId.isEmpty()) {
            throw new IllegalArgumentException("give type_id: the other group's event type to adopt");
        }
        final String from = JsonValues.text(proposal.get(FROM_GROUP)).strip();
        final List<GroupCatalogues.Other> having = others.stream()
                .filter(other -> from.isEmpty() || from.equalsIgnoreCase(groupSaid(other.group())))
                .filter(other -> typeOf(other.catalogue(), typeId) != null)
                .toList();
        if (having.isEmpty()) {
            final List<String> held = new ArrayList<>();
            others.forEach(other -> other.catalogue().eventTypes().stream()
                    .filter(type -> !type.drop())
                    .forEach(type -> held.add(type.typeId() + " ('" + groupSaid(other.group()) + "')")));
            throw new IllegalArgumentException("no other source type group" + (from.isEmpty()
                    ? ""
                    : " named '" + from + "'") + " has event type '" + typeId + "' to adopt" + (held.isEmpty()
                    ? " (the feed's other groups have no catalogue yet)"
                    : ": they have " + String.join(", ", held)));
        }
        final Set<Map<String, Object>> differing = new LinkedHashSet<>();
        having.forEach(other -> differing.add(adoptedKeys(typeOf(other.catalogue(), typeId))));
        if (differing.size() > 1) {
            throw new IllegalArgumentException("groups " + String.join(", ", having.stream()
                    .map(other -> "'" + groupSaid(other.group()) + "'").toList()) + " each have '" + typeId
                                               + "', described otherwise: give " + FROM_GROUP + " to say whose");
        }
        if (JsonValues.maps(proposal.get("recognised_by")).isEmpty()) {
            throw new IllegalArgumentException("give recognised_by: this group's own conditions for '" + typeId
                                               + "' (the other group's read its records, not these)");
        }
        final Map<String, Object> out = new LinkedHashMap<>(differing.iterator().next());
        proposal.forEach((key, value) -> {
            final String name = String.valueOf(key);
            if (!CatalogueProposals.OP.equals(name) && !FROM_GROUP.equals(name) && value != null) {
                out.put(name, value);
            }
        });
        out.putIfAbsent("basis", EventType.AGENT_KNOWLEDGE);
        out.put(CatalogueProposals.OP, CatalogueProposals.ADD);
        return out;
    }

    // An event type of the same TypeId in the other group, placed at other paths.
    private static Optional<String> sameTypeId(final EventType type, final GroupCatalogues.Other other) {
        final EventType theirs = typeOf(other.catalogue(), type.typeId());
        if (theirs == null || theirs.drop()) {
            return Optional.empty();
        }
        final Set<String> ours = paths(type);
        final Set<String> them = paths(theirs);
        if (ours.equals(them) && Objects.equals(type.eventDetail(), theirs.eventDetail())) {
            return Optional.empty();
        }
        return Optional.of(type.typeId() + ": group '" + groupSaid(other.group()) + "' has this TypeId "
                                     + said(theirs, them) + "; here " + said(type, ours) + ". Worth a look: one "
                                     + "TypeId typed alike searches the same way across the feed's groups.");
    }

    // An event type of another TypeId in the other group with the same action element and placed paths.
    private static Optional<String> lookAlike(final EventType type, final GroupCatalogues.Other other) {
        if (typeOf(other.catalogue(), type.typeId()) != null) {
            return Optional.empty();
        }
        final Set<String> ours = paths(type);
        if (ours.isEmpty()) {
            return Optional.empty();
        }
        return other.catalogue().eventTypes().stream()
                .filter(theirs -> !theirs.drop() && Objects.equals(theirs.eventDetail(), type.eventDetail())
                                  && paths(theirs).equals(ours))
                .findFirst()
                .map(theirs -> type.typeId() + " looks like " + theirs.typeId() + " of group '"
                               + groupSaid(other.group()) + "' (" + type.eventDetail() + ", the same paths "
                               + "placed). Worth a look: if they are one event, adopt it (proposals=[{op: adopt, "
                               + "type_id: '"
                               + theirs.typeId() + "', from_group: '" + groupSaid(other.group()) + "', "
                               + "recognised_by: <this group's>}]) in its place, so both groups' Events share "
                               + "its TypeId.");
    }

    // The source fields the group places in another element than another group placed them, or keeps as Data where
    // another group placed them (or the other way round).
    private static List<String> fieldsElsewhere(final Catalogue own, final List<GroupCatalogues.Other> others) {
        final Map<String, Set<String>> ours = fieldPaths(own);
        final List<String> out = new ArrayList<>();
        for (final GroupCatalogues.Other other : others) {
            final Map<String, Set<String>> theirs = fieldPaths(other.catalogue());
            ours.forEach((field, paths) -> {
                final Set<String> there = theirs.get(field);
                if (there == null || there.stream().anyMatch(paths::contains)) {
                    return;
                }
                out.add("Field " + field + ": " + elements(paths) + " here, " + elements(there) + " in group '"
                        + groupSaid(other.group()) + "'. Worth a look: the same field in the same element "
                        + "searches alike across the feed's groups.");
            });
        }
        return out;
    }

    // Each source field a catalogue places (its full paths), or keeps as Data ("Data").
    private static Map<String, Set<String>> fieldPaths(final Catalogue catalogue) {
        final Map<String, Set<String>> out = new LinkedHashMap<>();
        for (final EventType type : catalogue.eventTypes()) {
            if (type.drop() || NullSafe.isBlankString(type.eventDetail())) {
                continue;
            }
            for (final Placement placement : type.allPlacements()) {
                if (placement.field() != null && !placement.path().isBlank()) {
                    out.computeIfAbsent(placement.field(), ignored -> new TreeSet<>())
                            .add(placement.fullPath(type.eventDetail()));
                }
            }
            type.keptAsData().keySet().forEach(field -> out.computeIfAbsent(field, ignored -> new TreeSet<>())
                    .add(DATA));
        }
        return out;
    }

    // Paths said as where they are: kept as Data, or the elements placed in.
    private static String elements(final Set<String> paths) {
        return String.join(", ", paths.stream()
                .map(path -> DATA.equals(path)
                        ? "kept as Data"
                        : "placed at " + path)
                .toList());
    }

    // The paths an event type places, from the event's root.
    private static Set<String> paths(final EventType type) {
        final Set<String> out = new TreeSet<>();
        if (NullSafe.isBlankString(type.eventDetail())) {
            return out;
        }
        type.allPlacements().stream()
                .filter(placement -> !placement.path().isBlank())
                .forEach(placement -> out.add(placement.fullPath(type.eventDetail())));
        return out;
    }

    private static String said(final EventType type, final Set<String> paths) {
        return "as " + type.eventDetail() + (paths.isEmpty()
                ? " placing nothing"
                : " placing " + String.join(", ", paths));
    }

    // The keys an adopted event type takes, as the other group's has them.
    private static Map<String, Object> adoptedKeys(final EventType type) {
        final Map<String, Object> json = type.toJson();
        final Map<String, Object> out = new LinkedHashMap<>();
        ADOPTED_KEYS.forEach(key -> {
            if (json.get(key) != null) {
                out.put(key, json.get(key));
            }
        });
        return out;
    }

    private static EventType typeOf(final Catalogue catalogue, final String typeId) {
        return catalogue.eventTypes().stream()
                .filter(type -> Objects.equals(type.typeId(), typeId))
                .findFirst()
                .orElse(null);
    }

    private static Set<String> typeIds(final Catalogue catalogue) {
        final Set<String> out = new LinkedHashSet<>();
        catalogue.eventTypes().forEach(type -> out.add(type.typeId()));
        return out;
    }

    // A group's name as said: a feed's one catalogue names none.
    private static String groupSaid(final String group) {
        return NullSafe.nonBlankStringElse(group, "(no group)");
    }
}
