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
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.CatalogueOrder;
import stroom.ai.impl.tools.catalogue.EventMeaning;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.catalogue.Placement;
import stroom.ai.impl.tools.catalogue.ProposalKeys;
import stroom.ai.impl.tools.catalogue.TimelineRole;
import stroom.ai.impl.tools.catalogue.TimelineRoles;
import stroom.ai.impl.tools.catalogue.TypeIds;
import stroom.ai.impl.tools.catalogue.Way;
import stroom.ai.impl.tools.draft.GroupCatalogues;
import stroom.ai.impl.tools.generation.MappingError;
import stroom.ai.impl.tools.generation.ModelReader;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.validation.EventSchema;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/// The agent's proposals to a catalogue of event types (`catalogue_event_types` `proposals=`), applied by TypeId:
/// `add` a new event type, `change` the keys given of one (the rest kept), `remove` one. The catalogue is never sent
/// whole (seen: 304 kinds in one build). Each proposal is read laxly ([EventType#read]), but a key no reader takes
/// is refused ([ProposalKeys]), and one that can't be applied (not read, a TypeId that isn't Verb-Object (a drop
/// rule's that isn't a short label), an add of a TypeId already there, a change or remove of one not there, the
/// user's basis claimed, a medium or low confidence with no `doubt`) is refused with why. A drop is the user's word
/// only, relayed by the agent:
/// an event type proposed with `drop: true` has the user's basis (`user_confirmed`), and is still put to the user in
/// its form. An event type proposed or changed is the agent's until
/// the user confirms it in a form: its status is `proposed` whatever the proposal says. The event types are kept in
/// the catalogue's order, more specific first ([CatalogueOrder]); a catalogue whose event types change has its
/// catch-all put to the user again, as what it takes has changed, unless the check finds no record shape uncatalogued
/// it wasn't confirmed for (kept confirmed by catalogue_event_types: decided by the user 2026-11-27).
final class CatalogueProposals {

    /// A proposal's operation.
    static final String OP = "op";
    /// Adds an event type.
    static final String ADD = "add";
    /// Changes the keys given of an event type.
    static final String CHANGE = "change";
    /// Removes an event type.
    static final String REMOVE = "remove";
    /// A proposal's TypeId.
    static final String TYPE_ID = "type_id";

    // Said of a change or remove naming a TypeId the catalogue doesn't hold: plainly not recorded, and how to send it
    // (seen in a PEGA chat, 2026-12-03: event types never recorded, sent as changes, were lost without the agent
    // knowing).
    private static final String NOT_IN_CATALOGUE_START = "'";
    // An add's refusal of a TypeId the catalogue holds already, after the TypeId.
    private static final String ALREADY_IN_CATALOGUE = "' is already in the catalogue ";
    private static final String NOT_IN_CATALOGUE_END = "' is NOT in the catalogue (it was never recorded, or was "
                                                       + "removed), so nothing of it is recorded: send it as op: add "
                                                       + "with all its keys";
    private static final List<String> OPS = List.of(ADD, CHANGE, REMOVE, CatalogueAcrossGroups.ADOPT);
    // The keys a proposal has besides an event type's.
    /// The key marking a proposal's timeline role as the one the user asked for, where the schema settles another
    /// (decided by the user 2026-12-08); never kept.
    static final String ROLE_SAID_BY_USER = "role_said_by_user";
    private static final List<String> OWN_KEYS = List.of(OP, CatalogueAcrossGroups.FROM_GROUP, ROLE_SAID_BY_USER);
    private static final String STATUS = "status";
    private static final String RECOGNISED_BY = "recognised_by";
    // The most dropped ways a note shows of one event type.
    private static final int MAX_DROPPED_SHOWN = 5;
    private static final String BASIS = "basis";
    private static final String CONFIDENCE = "confidence";
    private static final String DOUBT = "doubt";
    private static final String EVENT_DETAIL = "event_detail";
    private static final String ACTION = "action";

    private CatalogueProposals() {
        // Static only.
    }

    /// @param catalogue The catalogue so far.
    /// @param proposals The proposals, in the order given.
    /// @return The catalogue with every proposal that could be applied, and those refused with why.
    static Applied apply(final Catalogue catalogue, final List<Map<?, ?>> proposals) {
        return apply(catalogue, proposals, Set.of());
    }

    /// As [#apply(Catalogue, List)], some of the proposals left out (refused for the problems they bring, say), the
    /// others keeping their places among the proposals.
    ///
    /// @param catalogue The catalogue so far.
    /// @param proposals The proposals, in the order given.
    /// @param left      The places (from 0) of the proposals left out.
    /// @return The catalogue with every other proposal that could be applied, those refused with why, and the TypeId
    /// each applied proposal is of.
    static Applied apply(final Catalogue catalogue, final List<Map<?, ?>> proposals, final Set<Integer> left) {
        return apply(catalogue, proposals, left, List.of());
    }

    /// As [#apply(Catalogue, List, Set)], an `op: adopt` taking another source type group's event type of the feed
    /// ([CatalogueAcrossGroups#adopted]) as the add it stands for.
    ///
    /// @param catalogue The catalogue so far.
    /// @param proposals The proposals, in the order given.
    /// @param left      The places (from 0) of the proposals left out.
    /// @param others    The other source type groups' catalogues of the feed, for an adopt.
    /// @return The catalogue with every other proposal that could be applied, those refused with why, and the TypeId
    /// each applied proposal is of.
    static Applied apply(final Catalogue catalogue,
                         final List<Map<?, ?>> proposals,
                         final Set<Integer> left,
                         final List<GroupCatalogues.Other> others) {
        return apply(catalogue, proposals, left, others, true);
    }

    /// As [#apply(Catalogue, List, Set, List)], an add or change given `basis: documentation` refused where the build
    /// keeps or references no documentation (decided by the user 2026-12-05; seen in eval case 56 on Haiku: every
    /// event type proposed from documentation the model knew, none given, and promotion then held for documentation
    /// never there).
    ///
    /// @param catalogue         The catalogue so far.
    /// @param proposals         The proposals, in the order given.
    /// @param left              The places (from 0) of the proposals left out.
    /// @param others            The other source type groups' catalogues of the feed, for an adopt.
    /// @param documentationKept True if the build's source notes keep or reference documentation.
    /// @return The catalogue with every other proposal that could be applied, those refused with why, and the TypeId
    /// each applied proposal is of.
    static Applied apply(final Catalogue catalogue,
                         final List<Map<?, ?>> proposals,
                         final Set<Integer> left,
                         final List<GroupCatalogues.Other> others,
                         final boolean documentationKept) {
        final List<EventType> types = new ArrayList<>(catalogue.eventTypes());
        final List<Refused> refused = new ArrayList<>();
        final Map<Integer, String> appliedTypeIds = new LinkedHashMap<>();
        boolean changed = false;
        for (int i = 0; i < proposals.size(); i++) {
            if (left.contains(i)) {
                continue;
            }
            final Map<?, ?> proposal = proposals.get(i);
            final String op = ToolText.str(proposal.get(OP)).strip().toLowerCase(Locale.ROOT);
            final String typeId = text(proposal.get(TYPE_ID));
            final int count = types.size();
            final String undocumented = documentationKept || REMOVE.equals(op)
                    ? null
                    : undocumentedBasis(proposal);
            // A key no reader takes is refused, never dropped unsaid (decided by the user 2026-12-07).
            final List<String> unknown = ProposalKeys.unknown(proposal, OWN_KEYS);
            final String why = !unknown.isEmpty()
                    ? String.join("; ", unknown)
                    : undocumented != null
                            ? undocumented
                            : applied(types, op, typeId, proposal, others);
            if (why == null) {
                changed = true;
                // An add's TypeId as the catalogue holds it (a drop rule given none is named for it).
                appliedTypeIds.put(i, (ADD.equals(op) || CatalogueAcrossGroups.ADOPT.equals(op))
                                      && types.size() > count
                        ? types.getLast().typeId()
                        : typeId);
            } else {
                refused.add(new Refused(i, typeId, why));
            }
        }
        if (!changed) {
            return new Applied(catalogue, refused, appliedTypeIds);
        }
        final Catalogue.CatchAll catchAll = catalogue.catchAll().confirmed()
                ? new Catalogue.CatchAll(EventType.PROPOSED, catalogue.catchAll().allowUnknown(),
                catalogue.catchAll().translation())
                : catalogue.catchAll();
        return new Applied(new Catalogue(CatalogueOrder.ordered(types), catchAll, catalogue.scope(),
                catalogue.checkedFeeds(), catalogue.keptUnknown()), refused, appliedTypeIds);
    }

    // One proposal applied to the event types; why not, or null.
    private static String applied(final List<EventType> types,
                                  final String op,
                                  final String typeId,
                                  final Map<?, ?> proposal,
                                  final List<GroupCatalogues.Other> others) {
        return switch (op) {
            case ADD -> added(types, proposal, true);
            case CHANGE -> changedIn(types, typeId, proposal);
            case REMOVE -> removed(types, typeId);
            case CatalogueAcrossGroups.ADOPT -> adoptedInto(types, proposal, others);
            default -> "op is one of " + String.join(", ", OPS) + ", not '" + ToolText.str(proposal.get(OP))
                       + "'";
        };
    }

    /// The proposals with each Action left out where the event type's action element has none (chat 211: View,
    /// Send, Create and Move given an Action, each such proposal refused and the agent sending them again): an add or
    /// change giving one, and a change to an action element with none of an event type that has one. An Action the
    /// element doesn't allow is still refused by the check.
    ///
    /// @param catalogue The catalogue so far.
    /// @param proposals The proposals, in the order given.
    /// @param schema    The event-logging schema, or null (nothing left out).
    /// @return The proposals as applied, and what was left out of which, in words.
    static ActionsLeftOut withoutActions(final Catalogue catalogue,
                                        final List<Map<?, ?>> proposals,
                                        final EventSchema schema) {
        if (schema == null) {
            return new ActionsLeftOut(proposals, List.of());
        }
        final List<Map<?, ?>> out = new ArrayList<>();
        final List<String> said = new ArrayList<>();
        for (final Map<?, ?> proposal : proposals) {
            final String op = ToolText.str(proposal.get(OP)).strip().toLowerCase(Locale.ROOT);
            final String typeId = text(proposal.get(TYPE_ID));
            final int at = at(catalogue.eventTypes(), typeId);
            final EventType existing = CHANGE.equals(op) && at >= 0
                    ? catalogue.eventTypes().get(at)
                    : null;
            final boolean adding = ADD.equals(op);
            if (!adding && existing == null) {
                out.add(proposal);
                continue;
            }
            final String detail = proposal.containsKey(EVENT_DETAIL) || existing == null
                    ? text(proposal.get(EVENT_DETAIL))
                    : existing.eventDetail();
            final String action = proposal.containsKey(ACTION) || existing == null
                    ? text(proposal.get(ACTION))
                    : existing.action();
            final String why = EventMeaning.actionLeftOut(schema, ToolText.strip(Objects.requireNonNullElse(detail,
                    ""), "/"), action);
            if (why == null) {
                out.add(proposal);
                continue;
            }
            final Map<Object, Object> without = new LinkedHashMap<>(proposal);
            if (adding) {
                without.remove(ACTION);
            } else {
                without.put(ACTION, null);
            }
            out.add(without);
            said.add((typeId == null
                    ? "the event type added"
                    : typeId) + ": action '" + action + "' left out, as " + why + " (the kind stays in type_id "
                     + "and description)");
        }
        return new ActionsLeftOut(out, said);
    }

    /// The ways of recognising its records that a change's recognised_by dropped from each event type (decided by the
    /// user 2026-12-03, eval case 140): a change replaces each key it gives, recognised_by the whole list, by design;
    /// an agent sending only a new way loses the others without knowing it.
    ///
    /// @param before    The catalogue before the proposals.
    /// @param after     The catalogue they made.
    /// @param proposals The proposals.
    /// @return A note per event type whose change dropped ways (none where none did), in the proposals' order.
    static List<String> droppedWays(final Catalogue before, final Catalogue after, final List<Map<?, ?>> proposals) {
        final List<String> out = new ArrayList<>();
        final List<String> seen = new ArrayList<>();
        for (final Map<?, ?> proposal : proposals) {
            final String typeId = text(proposal.get(TYPE_ID));
            if (!CHANGE.equalsIgnoreCase(ToolText.str(proposal.get(OP)).strip()) || typeId == null
                || !proposal.containsKey(RECOGNISED_BY) || seen.contains(typeId.toLowerCase(Locale.ROOT))) {
                continue;
            }
            seen.add(typeId.toLowerCase(Locale.ROOT));
            final int was = at(before.eventTypes(), typeId);
            final int is = at(after.eventTypes(), typeId);
            if (was < 0 || is < 0) {
                continue;
            }
            final List<Way> had = before.eventTypes().get(was).recognisedBy();
            final List<Map<String, Object>> has = after.eventTypes().get(is).recognisedBy().stream()
                    .map(Way::toJson)
                    .toList();
            final List<Map<String, Object>> dropped = had.stream()
                    .map(Way::toJson)
                    .filter(way -> !has.contains(way))
                    .toList();
            if (!dropped.isEmpty()) {
                out.add(after.eventTypes().get(is).typeId() + ": " + dropped.size() + " of its " + had.size()
                        + " ways dropped by this change (send them in recognised_by to keep them): "
                        + ToolJson.dumpsCompact(dropped.stream().limit(MAX_DROPPED_SHOWN).toList())
                        + (dropped.size() > MAX_DROPPED_SHOWN
                        ? " and " + (dropped.size() - MAX_DROPPED_SHOWN) + " more"
                        : ""));
            }
        }
        return out;
    }

    // An event type added; why not, or null. Its confidence's doubt is checked where doubtChecked (an adopt's only
    // where the adopt gives the confidence).
    private static String added(final List<EventType> types, final Map<?, ?> proposal, final boolean doubtChecked) {
        final Map<String, Object> json = keys(proposal);
        final String claimed = claimedBasis(json);
        if (claimed != null) {
            return claimed;
        }
        final String undoubted = doubtChecked
                ? undoubted(json)
                : null;
        if (undoubted != null) {
            return undoubted;
        }
        json.put(STATUS, EventType.PROPOSED);
        dropsAsTheUsers(json);
        final String settled = rolesAsProposed(json);
        if (settled != null) {
            return settled;
        }
        final ModelReader reader = new ModelReader();
        final EventType read = EventType.read(reader, json, List.of());
        if (read == null || !reader.errors().isEmpty()) {
            return said(reader.errors(), types);
        }
        // A drop rule writes no event: its TypeId a plain label, its title's (or its description's first words)
        // where none is given (seen in testing: 'Drop-PEGAOperational' made up to pass as Verb-Object).
        final EventType type = read.typeId() == null || read.typeId().isBlank()
                ? read.withTypeId(TypeIds.defaultFor(read))
                : read;
        final String problem = type.drop()
                ? TypeIds.dropProblem(type.typeId())
                : TypeIds.problem(type.typeId());
        if (problem != null) {
            return problem;
        }
        if (at(types, type.typeId()) >= 0) {
            return "type_id '" + type.typeId() + ALREADY_IN_CATALOGUE + "(each event type has its own): "
                   + "op: change changes it; another event type needs another TypeId";
        }
        types.add(type);
        return null;
    }

    // Another group's event type adopted, with the proposal's own keys over it; why not, or null.
    private static String adoptedInto(final List<EventType> types,
                                      final Map<?, ?> proposal,
                                      final List<GroupCatalogues.Other> others) {
        try {
            return added(types, CatalogueAcrossGroups.adopted(proposal, others), proposal.containsKey(CONFIDENCE));
        } catch (final IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    // An event type's keys changed, those not given kept; why not, or null.
    private static String changedIn(final List<EventType> types, final String typeId, final Map<?, ?> proposal) {
        final int at = at(types, typeId);
        if (at < 0) {
            return missing(typeId);
        }
        final Map<String, Object> given = keys(proposal);
        final String claimed = claimedBasis(given);
        if (claimed != null) {
            return claimed;
        }
        given.remove(TYPE_ID);
        given.remove(STATUS);
        final EventType existing = types.get(at);
        final Map<String, Object> json = new LinkedHashMap<>(existing.toJson());
        final String merged = mergeEntries(json, given, existing.eventDetail());
        if (merged != null) {
            return merged;
        }
        json.putAll(given);
        final String undoubted = given.containsKey(CONFIDENCE) || given.containsKey(DOUBT)
                ? undoubted(json)
                : null;
        if (undoubted != null) {
            return undoubted;
        }
        dropsAsTheUsers(json);
        if (given.containsKey(EventType.TIMELINE_ROLE)) {
            final String settled = rolesAsProposed(json);
            if (settled != null) {
                return settled;
            }
        }
        json.remove(ROLE_SAID_BY_USER);
        final ModelReader reader = new ModelReader();
        final EventType read = EventType.read(reader, json, List.of());
        if (read == null || !reader.errors().isEmpty()) {
            return said(reader.errors(), types);
        }
        // Changed, it is the agent's again until the user confirms it; the same as it was, it stays as it was.
        final Map<String, Object> proposed = new LinkedHashMap<>(read.toJson());
        proposed.put(STATUS, existing.status());
        final boolean same = Objects.equals(proposed, existing.toJson());
        json.put(STATUS, same
                ? existing.status()
                : EventType.PROPOSED);
        types.set(at, EventType.read(new ModelReader(), json, List.of()));
        return null;
    }

    // A change's placements and kept_as_data merged into the event type's (chat 211: kept_as_data sent for a few
    // fields dropped those kept before, as each key given replaced its own whole): placements by their path (a
    // for_each group by its path and its source, as groups over two lists may write one element), kept_as_data by
    // field; {path, remove: true} removes the placements at a path, a field given null its kept_as_data. The merged
    // lists are put in given, over the event type's own; why a removal can't be made, or null.
    private static String mergeEntries(final Map<String, Object> json,
                                       final Map<String, Object> given,
                                       final String detailWas) {
        if (given.get(EventType.KEPT_AS_DATA) instanceof final Map<?, ?> kept) {
            final Map<String, Object> out = new LinkedHashMap<>(JsonValues.mapOrEmpty(json.get(
                    EventType.KEPT_AS_DATA)));
            kept.forEach((field, why) -> {
                final String name = String.valueOf(field).strip();
                if (why == null) {
                    out.remove(name);
                } else {
                    out.put(name, why);
                }
            });
            given.put(EventType.KEPT_AS_DATA, out);
        }
        final Object placements = given.get(EventType.PLACEMENTS);
        if (placements instanceof List<?> || placements instanceof Map<?, ?>) {
            final String detail = given.get(EVENT_DETAIL) instanceof final String newDetail
                                  && !newDetail.isBlank()
                    ? newDetail
                    : Objects.requireNonNullElse(detailWas, "");
            final List<Object> out = new ArrayList<>(JsonValues.listOrEmpty(json.get(EventType.PLACEMENTS)));
            final List<?> entries = placements instanceof final List<?> list
                    ? list
                    : List.of(placements);
            for (final Object entry : entries) {
                if (!(entry instanceof final Map<?, ?> map) || map.get(Placement.PATH) == null) {
                    // Refused by the reader, as before.
                    out.add(entry);
                    continue;
                }
                final Placement placement = new Placement(keys(map));
                if (removal(map)) {
                    final String path = placement.fullPath(detail);
                    if (!out.removeIf(had -> had instanceof final Map<?, ?> hadMap
                                             && path.equals(new Placement(keys(hadMap)).fullPath(detail)))) {
                        return "placements: nothing is placed at '" + placement.path() + "' to remove";
                    }
                    continue;
                }
                final String key = placementKey(placement, detail);
                final int same = indexOf(out, key, detail);
                if (same >= 0) {
                    out.set(same, entry);
                } else {
                    out.add(entry);
                }
            }
            given.put(EventType.PLACEMENTS, out);
        }
        return null;
    }

    // A placements entry that removes those at its path: {path, remove: true}.
    private static boolean removal(final Map<?, ?> entry) {
        final Object remove = entry.get(REMOVE);
        return Boolean.TRUE.equals(remove) || "true".equalsIgnoreCase(String.valueOf(remove));
    }

    // What a placement is merged by: its path from the event's root, and a group's source.
    private static String placementKey(final Placement placement, final String detail) {
        return placement.fullPath(detail) + (placement.group()
                ? " " + ToolJson.dumpsSortedKeys(placement.entry().get(Placement.FOR_EACH))
                : "");
    }

    // Where in the placements the one merged by the key is; -1 when none is.
    private static int indexOf(final List<Object> placements, final String key, final String detail) {
        for (int i = 0; i < placements.size(); i++) {
            if (placements.get(i) instanceof final Map<?, ?> had && had.get(Placement.PATH) != null
                && key.equals(placementKey(new Placement(keys(had)), detail))) {
                return i;
            }
        }
        return -1;
    }

    // An event type removed; why not, or null.
    private static String removed(final List<EventType> types, final String typeId) {
        final int at = at(types, typeId);
        if (at < 0) {
            return missing(typeId);
        }
        types.remove(at);
        return null;
    }

    private static String missing(final String typeId) {
        return typeId == null
                ? "give type_id: the event type the proposal is of"
                : NOT_IN_CATALOGUE_START + typeId + NOT_IN_CATALOGUE_END;
    }

    // A timeline role a proposal gives is the agent's proposal (decided by the user 2026-12-07): kept as proposed,
    // never filled in again from the schema, until the user accepts it (or leaves it) in the set's form. One for an
    // event type whose element and Action the schema's table settles is refused, unless it is ignore or the user
    // asked for it (decided by the user 2026-12-08, eval case 109: the agent's proposals displaced vpn-login's and
    // vpn-logout's roles); why, or null. The user's marker is taken out either way.
    private static String rolesAsProposed(final Map<String, Object> json) {
        final boolean saidByUser = roleSaidByUser(json);
        json.remove(ROLE_SAID_BY_USER);
        if (json.get(EventType.TIMELINE_ROLE) == null) {
            json.remove(EventType.TIMELINE_ROLE_FROM);
            return null;
        }
        final String detail = text(json.get(EVENT_DETAIL));
        final String action = text(json.get(ACTION));
        final Optional<TimelineRole> schema = TimelineRoles.bySchema(detail, action);
        // Ignore is the agent's to propose over the schema's role (decided by the user 2026-12-08: alerts and
        // operational noise were left on the timeline as actions); asked as any proposed role.
        final boolean ignored = TimelineRole.of(text(json.get(EventType.TIMELINE_ROLE)))
                .filter(TimelineRole.IGNORE::equals)
                .isPresent();
        if (schema.isPresent() && !saidByUser && !ignored) {
            final EventType bySchema = TimelineRoles.settled(EventType.builder()
                    .typeId("T-T")
                    .eventDetail(detail)
                    .action(action)
                    .build());
            return "the schema settles its timeline role (" + detail + (action == null
                    ? ""
                    : " " + action) + ": " + TimelineRoles.plain(bySchema) + "), filled in for it: propose no "
                   + EventType.TIMELINE_ROLE + " for it but " + TimelineRole.IGNORE.label() + " (for one that isn't "
                   + "a user's activity). Only where the user asked for another role for it, send it again with "
                   + ROLE_SAID_BY_USER + ": true";
        }
        json.put(EventType.TIMELINE_ROLE_FROM, TimelineRoles.FROM_PROPOSED);
        return null;
    }

    /// @param proposal A proposal.
    /// @return True if it marks its timeline role as the one the user asked for ([#ROLE_SAID_BY_USER]).
    static boolean roleSaidByUser(final Map<?, ?> proposal) {
        final Object said = proposal.get(ROLE_SAID_BY_USER);
        return Boolean.TRUE.equals(said) || "true".equalsIgnoreCase(String.valueOf(said));
    }

    // A drop is the user's word: its basis the user's.
    private static void dropsAsTheUsers(final Map<String, Object> json) {
        if (isDrop(json)) {
            json.put(BASIS, EventType.USER_CONFIRMED);
        }
    }

    private static boolean isDrop(final Map<String, Object> json) {
        return Boolean.TRUE.equals(json.get("drop")) || "true".equalsIgnoreCase(String.valueOf(json.get("drop")));
    }

    // Documentation as a basis, where the build keeps or references none: refused, saying what to do instead; null
    // for any other basis.
    private static String undocumentedBasis(final Map<?, ?> proposal) {
        if (!EventType.DOCUMENTATION.equals(text(proposal.get(BASIS)))) {
            return null;
        }
        return "basis documentation is for event types from documentation the build keeps or references, and its "
               + "source notes keep and reference none: propose it as agent_knowledge (what you know of the "
               + "product), or record the documentation first (record_source_notes documents=[{title, text}] for "
               + "text the user gave, references=[...] for a doc or link they named), then propose it again";
    }

    // The user's basis is given only by the user's form (or with the user's drop): never in another proposal.
    private static String claimedBasis(final Map<String, Object> json) {
        return EventType.USER_CONFIRMED.equals(json.get(BASIS)) && !isDrop(json)
                ? "basis user_confirmed is the user's, given when they confirm an event type in its form: propose it "
                  + "with another basis, one of " + EventType.basesSaid()
                : null;
    }

    // A medium or low confidence with no doubt saying why (decided by the user 2026-12-07; seen in chats 214 and 216:
    // plain one-to-one event types proposed as medium, each then shown to the user as doubtful with no reason): why
    // it is refused; null for a high one, one with its doubt, or a drop (the user's word).
    private static String undoubted(final Map<String, Object> json) {
        final String confidence = text(json.get(CONFIDENCE));
        if (!EventType.needsDoubt(confidence) || isDrop(json) || text(json.get(DOUBT)) != null) {
            return null;
        }
        return "confidence " + confidence + " needs a doubt: say briefly why you're unsure (e.g. the field's values "
               + "don't name the action plainly). If the field's value plainly names what happened and you know the "
               + "product, it is high.";
    }

    // The proposal's keys, as the catalogue holds them: all but op.
    private static Map<String, Object> keys(final Map<?, ?> proposal) {
        final Map<String, Object> out = new LinkedHashMap<>();
        proposal.forEach((key, value) -> {
            if (!OP.equals(String.valueOf(key))) {
                out.put(String.valueOf(key), value);
            }
        });
        return out;
    }

    // Where the event type of a TypeId is, compared ignoring case (as titles are); -1 when it isn't there.
    private static int at(final List<EventType> types, final String typeId) {
        if (typeId == null) {
            return -1;
        }
        for (int i = 0; i < types.size(); i++) {
            if (typeId.equalsIgnoreCase(types.get(i).typeId())) {
                return i;
            }
        }
        return -1;
    }

    // The errors, with one filled-in recognised_by where one of them is a way that couldn't be told what it would
    // be (seen with local models: the same wrong recognised_by sent up to 8 times, each refused with the shape only).
    private static String said(final List<MappingError> errors, final List<EventType> types) {
        final List<String> out = new ArrayList<>();
        errors.forEach(error -> out.add((error.dotted().isEmpty()
                ? ""
                : error.dotted() + ": ") + error.message()));
        if (out.isEmpty()) {
            return "it can't be read as an event type";
        }
        final boolean wayUnshown = errors.stream().anyMatch(error -> isRecognisedBy(error)
                                                                     && !error.message().contains(" is {"));
        return String.join("; ", out) + (wayUnshown
                ? ". E.g. " + Way.example(types)
                : "");
    }

    // An error in recognised_by itself or one of its ways, not in a way's conditions (which say their own form).
    private static boolean isRecognisedBy(final MappingError error) {
        return !error.loc().isEmpty()
               && "recognised_by".equals(String.valueOf(error.loc().getFirst()))
               && error.loc().size() <= 2;
    }

    private static String text(final Object value) {
        return value == null || ToolText.str(value).isBlank()
                ? null
                : ToolText.str(value).strip();
    }


    // --------------------------------------------------------------------------------


    /// The proposals applied.
    ///
    /// @param catalogue The catalogue with those that could be applied.
    /// @param refused   Those that couldn't, with why.
    /// @param typeIds   The TypeId each applied proposal is of, by its place among the proposals.
    record Applied(Catalogue catalogue, List<Refused> refused, Map<Integer, String> typeIds) {

        /// Checks the parts given.
        Applied {
            refused = List.copyOf(refused);
            typeIds = Collections.unmodifiableMap(new TreeMap<>(typeIds));
        }

        /// @param catalogue The catalogue with those that could be applied.
        /// @param refused   Those that couldn't, with why.
        Applied(final Catalogue catalogue, final List<Refused> refused) {
            this(catalogue, refused, Map.of());
        }

        /// @return The TypeIds of the change and remove proposals refused because the catalogue doesn't hold them.
        List<String> notInCatalogue() {
            return refused.stream()
                    .filter(one -> one.typeId() != null && one.why().endsWith(NOT_IN_CATALOGUE_END))
                    .map(Refused::typeId)
                    .toList();
        }

        /// @return True if an add was refused because the catalogue holds its TypeId already.
        boolean addedAgain() {
            return refused.stream().anyMatch(one -> one.why().contains(ALREADY_IN_CATALOGUE));
        }
    }


    // --------------------------------------------------------------------------------


    /// The proposals with each Action left out where the action element has none.
    ///
    /// @param proposals The proposals as applied.
    /// @param said      What was left out of which, in words; none when nothing was.
    record ActionsLeftOut(List<Map<?, ?>> proposals, List<String> said) {

        /// Copies the lists.
        ActionsLeftOut {
            proposals = List.copyOf(proposals);
            said = List.copyOf(said);
        }
    }


    // --------------------------------------------------------------------------------


    /// A proposal that couldn't be applied.
    ///
    /// @param index  Its place among the proposals, from 0.
    /// @param typeId Its TypeId, or null when it gave none.
    /// @param why    Why.
    record Refused(int index, String typeId, String why) {

        /// @return It as JSON.
        Map<String, Object> toJson() {
            final Map<String, Object> out = new LinkedHashMap<>();
            out.put("proposal", index);
            if (typeId != null) {
                out.put(TYPE_ID, typeId);
            }
            out.put("why", why);
            return out;
        }
    }
}
