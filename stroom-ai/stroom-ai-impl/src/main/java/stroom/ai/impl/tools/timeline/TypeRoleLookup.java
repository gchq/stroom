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

package stroom.ai.impl.tools.timeline;

import stroom.ai.impl.tools.catalogue.TimelinePeriod;
import stroom.ai.impl.tools.catalogue.TimelineRole;
import stroom.ai.impl.tools.catalogue.TimelineRoles;
import stroom.ai.impl.tools.instructions.InstructionRules.TypeRoleRule;
import stroom.ai.impl.tools.timeline.EventXmlClassifier.Classified;
import stroom.ai.impl.tools.timeline.EventXmlClassifier.Route;
import stroom.ai.impl.tools.timeline.TimelineClassification.RoleOverride;
import stroom.ai.impl.tools.timeline.TimelineSessions.Role;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/// An event type's timeline role, decided once per type (never per event; decided with the user 2026-11-25), the
/// first of: the call's or the skill's (`type_roles`, Event chains); the catalogue in the source notes of the
/// translation that produced the event's stream ([stroom.ai.impl.tools.streams.StreamProvenance#timelineRoles]), by
/// its TypeId; an AGENTS doc's `## Event types` line; else the type's own, as classified (the schema's table by its
/// element and Action, from the index's fields or the Events XML; else its event code, as classified once). Each
/// type's origin is counted, per source.
final class TypeRoleLookup {

    /// From the call.
    static final String FROM_CALL = "call";
    /// From the skill's Event chains.
    static final String FROM_SKILL = "skill";
    /// From the catalogue of the stream's translation.
    static final String FROM_CATALOGUE = "catalogue";
    /// From an AGENTS doc's `## Event types`.
    static final String FROM_AGENTS = "AGENTS doc";
    /// From the schema's table, by the element and Action.
    static final String FROM_SCHEMA = "schema";
    /// From the event code, as classified.
    static final String FROM_CODE = "event code";
    /// Not classified: an action of the source.
    static final String FROM_NONE = "not classified";

    private final Map<Integer, Map<String, RoleOverride>> overrides;
    private final Function<String, Map<String, TimelineRoles.Role>> catalogue;
    private final Map<Integer, Map<String, TypeRoleRule>> agents;
    private final Map<String, Decision> decided = new HashMap<>();
    private final Map<Integer, Map<String, Set<String>>> origins = new LinkedHashMap<>();
    private final Map<String, Replaced> replaced = new LinkedHashMap<>();

    /// @param overrides Each source's types given a role by the call or the skill, by its place.
    /// @param catalogue The catalogue's roles of the translation that produced a stream, by the stream's id (as
    ///                  text); empty where there are none. The same map for every stream of one translation: a type
    ///                  is decided once per source and translation.
    /// @param agents    Each source's types given a role by an AGENTS doc, by its place.
    TypeRoleLookup(final Map<Integer, Map<String, RoleOverride>> overrides,
                   final Function<String, Map<String, TimelineRoles.Role>> catalogue,
                   final Map<Integer, Map<String, TypeRoleRule>> agents) {
        this.overrides = NullSafe.map(overrides);
        this.catalogue = catalogue == null
                ? streamId -> Map.of()
                : catalogue;
        this.agents = NullSafe.map(agents);
    }

    /// @param overrides Each source's types given a role by the call or the skill, by its place.
    /// @return A lookup of those alone, no catalogue or AGENTS doc.
    static TypeRoleLookup of(final Map<Integer, Map<String, RoleOverride>> overrides) {
        return new TypeRoleLookup(overrides, null, Map.of());
    }

    /// @param source   The event's source, by its place.
    /// @param streamId The event's stream, or null.
    /// @param c        The event as classified.
    /// @return It with its type's role, decided once per type; empty if the type is ignored.
    Optional<Classified> decide(final int source, final String streamId, final Classified c) {
        final Map<String, TimelineRoles.Role> fromCatalogue = streamId == null
                ? Map.of()
                : NullSafe.map(catalogue.apply(streamId));
        // The catalogue's roles are a translation's: types are decided again for another translation.
        final String key = source + "\n" + System.identityHashCode(fromCatalogue) + "\n" + c.typeId() + "\n"
                           + c.element() + "\n" + c.action() + "\n" + c.route();
        final Decision decision = decided.computeIfAbsent(key, k -> decision(source, c, fromCatalogue));
        origins.computeIfAbsent(source, k -> new LinkedHashMap<>())
                .computeIfAbsent(decision.from(), k -> new LinkedHashSet<>())
                .add(NullSafe.nonBlankStringElse(c.type(), c.kind()));
        if (decision.ignored()) {
            return Optional.empty();
        }
        if (decision.role() == null) {
            return Optional.of(c);
        }
        return Optional.of(c.withRole(decision.role(), decision.kind(), decision.period()));
    }

    /// @param source   A source, by its place.
    /// @param streamId An event's stream, or null.
    /// @param type     A type, e.g. an event code.
    /// @return True if the call, the skill, the catalogue of the stream's translation or an AGENTS doc gives the
    /// type a role: its events need no other classification (no side call for their code).
    boolean settles(final int source, final String streamId, final String type) {
        if (type == null) {
            return false;
        }
        if (overrides.getOrDefault(source, Map.of()).keySet().stream().anyMatch(type::equalsIgnoreCase)
            || agents.getOrDefault(source, Map.of()).keySet().stream().anyMatch(type::equalsIgnoreCase)) {
            return true;
        }
        return streamId != null && NullSafe.map(catalogue.apply(streamId)).keySet().stream()
                .anyMatch(type::equalsIgnoreCase);
    }

    /// @return For each source, by its place, each origin's types decided by it, in order.
    Map<Integer, Map<String, Set<String>>> origins() {
        return Collections.unmodifiableMap(origins);
    }

    /// @return The period roles (a start or end) the schema, the catalogue or an AGENTS doc gave a type that the
    /// call's or the skill's role for it replaced (decided with the user 2026-11-30: the call runs as given and the
    /// result says so), once per type and origin, in the order decided.
    List<Replaced> replaced() {
        return List.copyOf(replaced.values());
    }

    /// The one line the result gives for the period roles replaced (decided with the user 2026-11-30), e.g.
    /// "Your type_roles replaced the schema's period roles for Authenticate/Connect and Authenticate/Disconnect (start
    /// and end of remote_session): no remote_session periods were made. Leave them out of type_roles to keep the
    /// periods."
    ///
    /// @param replaced  The period roles replaced ([#replaced]).
    /// @param kindsMade The kinds of period the run made.
    /// @return The line; null if none was replaced.
    static String replacedText(final List<Replaced> replaced, final Set<String> kindsMade) {
        if (NullSafe.isEmptyCollection(replaced)) {
            return null;
        }
        final List<String> sentences = new ArrayList<>();
        for (final String by : List.of(FROM_CALL, FROM_SKILL)) {
            final Map<String, List<Replaced>> byGroup = new LinkedHashMap<>();
            replaced.stream()
                    .filter(one -> by.equals(one.by()))
                    .forEach(one -> byGroup.computeIfAbsent(one.of() + "\n" + one.kind(), k -> new ArrayList<>())
                            .add(one));
            if (byGroup.isEmpty()) {
                continue;
            }
            final Set<String> kinds = new LinkedHashSet<>();
            final List<String> groups = new ArrayList<>();
            byGroup.values().forEach(group -> {
                final Replaced first = group.getFirst();
                final String kind = Objects.requireNonNullElse(first.kind(), "period");
                kinds.add(kind);
                groups.add(originText(first.of()) + " period roles for " + inWords(group.stream()
                        .map(Replaced::type).distinct().toList()) + " (" + endsText(group) + " of " + kind + ")");
            });
            final boolean noneMade = kinds.stream().noneMatch(NullSafe.set(kindsMade)::contains);
            final String where = FROM_CALL.equals(by)
                    ? "type_roles"
                    : "the skill's Event chains";
            sentences.add((FROM_CALL.equals(by)
                    ? "Your type_roles"
                    : "The skill's Event chains") + " replaced " + inWords(groups) + ": " + (noneMade
                    ? "no " + orWords(kinds) + " periods were made"
                    : "their events made no " + orWords(kinds) + " periods") + ". Leave them out of " + where
                          + " to keep the periods.");
        }
        return sentences.isEmpty()
                ? null
                : String.join(" ", sentences);
    }

    private static String originText(final String of) {
        return switch (of) {
            case FROM_CATALOGUE -> "the catalogue's";
            case FROM_AGENTS -> "the AGENTS doc's";
            default -> "the schema's";
        };
    }

    private static String endsText(final List<Replaced> group) {
        final boolean start = group.stream().anyMatch(one -> one.role() == Role.PERIOD_START);
        final boolean end = group.stream().anyMatch(one -> one.role() == Role.PERIOD_END);
        if (start && end) {
            return "start and end";
        }
        return start
                ? "start"
                : "end";
    }

    private static String inWords(final List<String> items) {
        return joined(items, " and ");
    }

    private static String orWords(final Set<String> items) {
        return joined(List.copyOf(items), " or ");
    }

    private static String joined(final List<String> items, final String last) {
        if (items.size() <= 1) {
            return String.join("", items);
        }
        return String.join(", ", items.subList(0, items.size() - 1)) + last + items.getLast();
    }

    private Decision decision(final int source,
                              final Classified c,
                              final Map<String, TimelineRoles.Role> fromCatalogue) {
        for (final Map.Entry<String, RoleOverride> entry : overrides.getOrDefault(source, Map.of()).entrySet()) {
            if (c.isType(entry.getKey())) {
                noteReplaced(entry.getKey(), entry.getValue(), c, beneath(source, c, fromCatalogue));
                return entry.getValue().role() == null
                        ? Decision.ignore(entry.getValue().from())
                        : new Decision(entry.getValue().role(), null, entry.getValue().from(), false,
                                entry.getValue().period());
            }
        }
        return beneath(source, c, fromCatalogue);
    }

    // What decides a type's role where the call and the skill give none.
    private Decision beneath(final int source,
                             final Classified c,
                             final Map<String, TimelineRoles.Role> fromCatalogue) {
        if (c.typeId() != null) {
            for (final Map.Entry<String, TimelineRoles.Role> entry : fromCatalogue.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(c.typeId())) {
                    return of(entry.getValue().role(), entry.getValue().role() == TimelineRole.ACTION
                            ? entry.getValue().kind()
                            : null, FROM_CATALOGUE, entry.getValue().period());
                }
            }
        }
        for (final Map.Entry<String, TypeRoleRule> entry : agents.getOrDefault(source, Map.of()).entrySet()) {
            if (c.isType(entry.getKey())) {
                return of(entry.getValue().role(), null, FROM_AGENTS, entry.getValue().period());
            }
        }
        final String own = switch (c.route()) {
            case EVENT_CODE -> FROM_CODE;
            case NONE, TYPE_FIELD -> FROM_NONE;
            default -> c.role() == null
                    ? FROM_NONE
                    : FROM_SCHEMA;
        };
        return c.role() == null && c.route() != Route.NONE && c.route() != Route.TYPE_FIELD
                ? Decision.ignore(own)
                : new Decision(null, null, own, false, null);
    }

    // Notes a period role the schema, the catalogue or an AGENTS doc gave the type that the call's or the skill's
    // role replaces: another role, ignored, or a period of another kind. A role from an event code is no schema's.
    private void noteReplaced(final String type,
                              final RoleOverride given,
                              final Classified c,
                              final Decision beneath) {
        if (beneath.ignored()) {
            return;
        }
        final Role role;
        final TimelinePeriod period;
        final String of;
        if (beneath.role() != null) {
            role = beneath.role();
            period = beneath.period();
            of = beneath.from();
        } else if (FROM_SCHEMA.equals(beneath.from())) {
            role = c.role();
            period = c.period();
            of = FROM_SCHEMA;
        } else {
            return;
        }
        if (role == null || !role.isPeriod() || period == null) {
            return;
        }
        final TimelinePeriod givenPeriod = given.period() == null
                ? period
                : given.period();
        if (given.role() == role && Objects.equals(givenPeriod.kind(), period.kind())) {
            return;
        }
        replaced.putIfAbsent(given.from() + "\n" + of + "\n" + type.toLowerCase(Locale.ROOT),
                new Replaced(type, given.from(), of, role, period.kind()));
    }

    private static Decision of(final TimelineRole role,
                               final String kind,
                               final String from,
                               final TimelinePeriod period) {
        if (role == TimelineRole.IGNORE) {
            return Decision.ignore(from);
        }
        if (role.isPeriod()) {
            // A period role with no kind is none: the type's own is kept.
            return period == null
                    ? new Decision(null, null, from, false, null)
                    : new Decision(EventCodes.role(period.text(role)), null, from, false, period);
        }
        return new Decision(EventCodes.role(role.label()), kind, from, false, null);
    }


    // --------------------------------------------------------------------------------


    /// A period role a type was given that the call's or the skill's role for it replaced.
    ///
    /// @param type The type, as the call or the skill names it.
    /// @param by   Who replaced it: [#FROM_CALL] or [#FROM_SKILL].
    /// @param of   Whose role it replaced: [#FROM_SCHEMA], [#FROM_CATALOGUE] or [#FROM_AGENTS].
    /// @param role The role replaced: a period's start or end.
    /// @param kind The kind of period it started or ended, e.g. `remote_session`, or null if none.
    record Replaced(String type, String by, String of, Role role, String kind) {

    }

    // A type's role: null to keep its own; ignored to leave its events out; a period role's period.
    private record Decision(Role role, String kind, String from, boolean ignored, TimelinePeriod period) {

        static Decision ignore(final String from) {
            return new Decision(null, null, from, true, null);
        }
    }
}
