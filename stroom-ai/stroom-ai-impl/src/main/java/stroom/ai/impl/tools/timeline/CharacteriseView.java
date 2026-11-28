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

import stroom.ai.impl.tools.instructions.CharacterisePolicy;
import stroom.ai.impl.tools.timeline.EventXmlClassifier.Classified;
import stroom.ai.impl.tools.timeline.TimelineSessions.Action;
import stroom.ai.impl.tools.timeline.TimelineSessions.Event;
import stroom.ai.impl.tools.timeline.TimelineSessions.Session;
import stroom.ai.impl.tools.timeline.TimelineSessions.Timeline;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/// The timeline as characterising sees it (decided by the user 2026-11-28): each source's events with the
/// `## Characterise` lines of the skill being run and the AGENTS docs where its index is ([CharacterisePolicy])
/// applied, generically, to the values the characterisation reads (an event's application, title, object and text,
/// each from its source's field for the role, or a `by event type` line's field), so the model's items, sessions,
/// activities' evidence and the text signatures that ask alike items once are of the values as the site wants them
/// given. The timeline's own events, tables and evidence are never changed (its labels take the transforms,
/// [EventLabels]). With no lines for any source it is the
/// timeline itself, exactly ([#isNone]).
final class CharacteriseView {

    /// No lines for any source: the timeline as it is.
    static final CharacteriseView NONE = new CharacteriseView(List.of(), Map.of(), Map.of(), List.of());

    private final List<SourceRules> sources;
    private final Map<String, Classified> classified;
    private final Map<String, Map<String, String>> extras;
    private final List<String> notes;
    private final Map<String, Event> seen = new HashMap<>();

    private CharacteriseView(final List<SourceRules> sources,
                             final Map<String, Classified> classified,
                             final Map<String, Map<String, String>> extras,
                             final List<String> notes) {
        this.sources = List.copyOf(sources);
        this.classified = NullSafe.map(classified);
        this.extras = NullSafe.map(extras);
        this.notes = List.copyOf(notes);
    }

    /// @param sources    Each source's rules, by its place in the run.
    /// @param classified Each event's classification, by its id, for its type.
    /// @param extras     Each event's other fields read, by its id: a `by event type` line's fields among them.
    /// @return The view; [#NONE] where no source has a line.
    static CharacteriseView of(final List<SourceRules> sources,
                               final Map<String, Classified> classified,
                               final Map<String, Map<String, String>> extras) {
        final List<SourceRules> all = NullSafe.list(sources);
        if (all.stream().allMatch(source -> source.policy().isEmpty() && source.policy().problems().isEmpty())) {
            return NONE;
        }
        return new CharacteriseView(all, classified, extras, notes(all));
    }

    /// @return True if no source has a line: characterising sees the timeline as it is.
    boolean isNone() {
        return sources.stream().allMatch(source -> source.policy().isEmpty());
    }

    /// @return What the result says of it: which lines shaped characterising, those left out, the fields passed
    /// over; empty for [#NONE].
    List<String> notes() {
        return notes;
    }

    /// @param event An event of the timeline.
    /// @return It as characterising sees it: the event itself where its source has no lines or nothing changes.
    Event event(final Event event) {
        if (event == null || isNone()) {
            return event;
        }
        return seen.computeIfAbsent(event.id(), id -> viewed(event));
    }

    /// @param events The timeline's events, by id.
    /// @return Each as characterising sees it, in the same order; the map itself for [#NONE].
    Map<String, Event> events(final Map<String, Event> events) {
        if (isNone()) {
            return events;
        }
        final Map<String, Event> out = new LinkedHashMap<>();
        events.forEach((id, event) -> out.put(id, event(event)));
        return out;
    }

    /// @param timeline The timeline.
    /// @param events   Its events, by id, as read.
    /// @return It as characterising sees it: its sessions' application and titles, and its actions' events; the
    /// timeline itself for [#NONE].
    Timeline timeline(final Timeline timeline, final Map<String, Event> events) {
        if (isNone()) {
            return timeline;
        }
        final List<Session> sessions = timeline.sessions().stream().map(session -> session(session, events))
                .toList();
        final List<Action> actions = timeline.actions().stream()
                .map(action -> new Action(event(action.event()), action.session(), action.by()))
                .toList();
        return new Timeline(sessions, timeline.windows(), actions, timeline.daily(), timeline.flags(),
                timeline.silences());
    }

    // A session as characterising sees it: its application and titles as its events' are seen.
    private Session session(final Session session, final Map<String, Event> events) {
        final List<Event> its = session.eventIds().stream().map(events::get).filter(Objects::nonNull).toList();
        if (its.isEmpty()) {
            return session;
        }
        final Event first = its.getFirst();
        final SourceRules rules = rulesOf(first.source());
        if (rules == null || rules.policy().isEmpty()) {
            return session;
        }
        final Map<String, String> titles = new HashMap<>();
        for (final Event event : its) {
            if (event.title() != null && !titles.containsKey(event.title())) {
                titles.put(event.title(), event(event).title());
            }
        }
        final Set<String> seenTitles = new LinkedHashSet<>();
        for (final String title : session.titles()) {
            final String viewed = titles.containsKey(title)
                    ? titles.get(title)
                    : rules.apply(CharacterisePolicy.TITLE, title);
            if (NullSafe.isNonBlankString(viewed)) {
                seenTitles.add(viewed);
            }
        }
        final String process = Objects.equals(first.process(), session.process())
                ? event(first).process()
                : rules.apply(CharacterisePolicy.APPLICATION, session.process());
        return new Session(session.number(), session.key(), session.host(), NullSafe.string(process),
                session.start(), session.end(), List.copyOf(seenTitles), session.actionsByKind(),
                session.actionIds(), session.eventIds(), session.startMark(), session.endMark(),
                session.endReason());
    }

    private Event viewed(final Event event) {
        final SourceRules rules = rulesOf(event.source());
        if (rules == null || rules.policy().isEmpty()) {
            return event;
        }
        final Map<String, String> typeRoles = typeRoles(rules.policy(), event);
        final Map<String, String> values = NullSafe.map(extras.get(event.id()));
        final String application = value(rules, typeRoles, values, CharacterisePolicy.APPLICATION,
                event.process());
        final String title = value(rules, typeRoles, values, CharacterisePolicy.TITLE, event.title());
        final String object = value(rules, typeRoles, values, CharacterisePolicy.OBJECT, event.object());
        final String text = value(rules, typeRoles, values, CharacterisePolicy.TEXT, event.text());
        if (Objects.equals(application, event.process()) && Objects.equals(title, event.title())
            && Objects.equals(object, event.object()) && Objects.equals(text, event.text())) {
            return event;
        }
        return new Event(event.time(), event.source(), event.id(), event.role(), event.kind(), event.host(),
                application, title, event.window(), object, text, event.streamId(), event.eventId());
    }

    // The value of a role: a by event type line's field's (null where the event has none), else the source's.
    private static String value(final SourceRules rules,
                                final Map<String, String> typeRoles,
                                final Map<String, String> values,
                                final String role,
                                final String original) {
        final String typeField = typeRoles.get(role);
        if (typeField != null) {
            return rules.policy().apply(typeField, values.get(typeField));
        }
        return rules.apply(role, original);
    }

    // The roles a by event type line gives the event's type.
    private Map<String, String> typeRoles(final CharacterisePolicy policy, final Event event) {
        return typeRoles(policy, event, classified.get(event.id()));
    }

    /// @param policy A source's lines.
    /// @param event  An event of the source.
    /// @param c      It as classified, or null.
    /// @return The roles a `by event type` line gives the event's type, each role's field: its TypeId's, else its
    /// element and Action's, else its kind's; empty for none.
    static Map<String, String> typeRoles(final CharacterisePolicy policy, final Event event, final Classified c) {
        if (policy == null || policy.byType().isEmpty()) {
            return Map.of();
        }
        if (c != null) {
            final Map<String, String> byTypeId = policy.rolesOf(c.typeId());
            if (!byTypeId.isEmpty()) {
                return byTypeId;
            }
            final Map<String, String> bySchemaType = policy.rolesOf(c.schemaType());
            if (!bySchemaType.isEmpty()) {
                return bySchemaType;
            }
        }
        return policy.rolesOf(TimelineNoise.typeOf(event, c));
    }

    private SourceRules rulesOf(final int source) {
        return source >= 0 && source < sources.size()
                ? sources.get(source)
                : null;
    }

    // What the result says: the lines that shaped characterising (with the sources they did, where not all), the
    // lines left out, and each field named that no source it applies to has, or reads for any role or label (an
    // Action's Events XML path is no index's field: a label reads it).
    private static List<String> notes(final List<SourceRules> sources) {
        final List<String> out = new ArrayList<>();
        final Map<String, List<String>> shaped = new LinkedHashMap<>();
        for (final SourceRules source : sources) {
            if (!source.policy().isEmpty()) {
                shaped.computeIfAbsent(String.join(" and ", source.policy().from()) + ": " + source.policy().text(),
                        k -> new ArrayList<>()).add(source.index());
            }
        }
        shaped.forEach((said, indexes) -> out.add("Characterising shaped by " + said + (indexes.size() == sources.size()
                ? ""
                : " (" + String.join(", ", indexes) + ")") + "."));
        final Set<String> problems = new LinkedHashSet<>();
        sources.forEach(source -> problems.addAll(source.policy().problems()));
        problems.forEach(why -> out.add("Characterise line " + why + ", so it was left out."));
        // Each field a line names, with the sources whose lines name it.
        final Map<String, List<SourceRules>> named = new LinkedHashMap<>();
        for (final SourceRules source : sources) {
            source.policy().fields().forEach(field -> named.computeIfAbsent(field, f -> new ArrayList<>())
                    .add(source));
        }
        named.forEach((field, with) -> {
            if (CharacterisePolicy.isActionPath(field)) {
                return;
            }
            final String from = with.getFirst().policy().fromOf(field);
            final boolean known = with.stream().anyMatch(source -> !source.indexFields().isEmpty());
            final boolean held = with.stream().anyMatch(source -> source.indexFields().contains(field));
            final boolean read = with.stream().anyMatch(source -> source.reads(field));
            if (known && !held) {
                out.add(field + " (" + from + "): no source it applies to has such a field, so the line passes over "
                        + "it.");
            } else if (!read && !with.getFirst().policy().ignore().contains(field)) {
                out.add(field + " (" + from + "): characterising reads no such field of "
                        + String.join(", ", with.stream().map(SourceRules::index).distinct().toList())
                        + " (it is no source's application, title, object, text, element, Action or event type field), "
                        + "so the line does nothing; a by event type line gives it a role.");
            }
        });
        return out;
    }


    // --------------------------------------------------------------------------------


    /// A source as characterising reads it.
    ///
    /// @param index       Its index's name.
    /// @param roleFields  The field it reads for each role ([CharacterisePolicy#ROLES]), where it reads one.
    /// @param indexFields Its index's fields; empty where they aren't known.
    /// @param policy      The lines that apply to it, the skill's over the AGENTS docs'.
    /// @param labelFields Its classifying fields (element, Action, event type), which its events' labels read too.
    record SourceRules(String index, Map<String, String> roleFields, Set<String> indexFields,
                       CharacterisePolicy policy, Set<String> labelFields) {

        /// Copies the collections; a null policy is none.
        SourceRules {
            final Map<String, String> fields = new LinkedHashMap<>();
            NullSafe.map(roleFields).forEach((role, field) -> {
                if (field != null) {
                    fields.put(role, field);
                }
            });
            roleFields = Map.copyOf(fields);
            indexFields = Set.copyOf(NullSafe.set(indexFields));
            policy = Objects.requireNonNullElse(policy, CharacterisePolicy.NONE);
            labelFields = Set.copyOf(NullSafe.set(labelFields));
        }

        /// A source whose labels read no classifying field.
        ///
        /// @param index       Its index's name.
        /// @param roleFields  The field it reads for each role, where it reads one.
        /// @param indexFields Its index's fields; empty where they aren't known.
        /// @param policy      The lines that apply to it.
        SourceRules(final String index,
                    final Map<String, String> roleFields,
                    final Set<String> indexFields,
                    final CharacterisePolicy policy) {
            this(index, roleFields, indexFields, policy, Set.of());
        }

        /// @param role  A role.
        /// @param value Its value, from the source's field for the role.
        /// @return The value as characterising is given it.
        String apply(final String role, final String value) {
            return policy.apply(roleFields.get(role), value);
        }

        /// @param field A field.
        /// @return True if characterising or its labels read it of this source: the field of one of its roles, of a
        /// `by event type` line's, or a classifying field its labels read.
        boolean reads(final String field) {
            return roleFields.containsValue(field) || policy.typeFields().contains(field)
                   || labelFields.contains(field);
        }
    }
}
