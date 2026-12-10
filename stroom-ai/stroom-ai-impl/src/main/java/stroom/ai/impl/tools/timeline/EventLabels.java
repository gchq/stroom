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
import stroom.ai.impl.tools.timeline.EventXmlClassifier.Route;
import stroom.ai.impl.tools.timeline.TimelineClassification.Fields;
import stroom.ai.impl.tools.timeline.TimelineSessions.Event;
import stroom.ai.impl.tools.timeline.TimelineSpans.Built;
import stroom.ai.impl.tools.timeline.TimelineSpans.Kind;
import stroom.ai.impl.tools.timeline.TimelineSpans.Span;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/// Events and spans labelled in code, with no model call (decided by the user 2026-11-28: events read as actions, spans
/// as activities). An event's label is in the imperative: its action and what it acted on, e.g. `View Q3 board report`,
/// `Execute OUTLOOK.EXE`. The action is a `## Characterise` `by event type` line's `action` field's value where its
/// type has one (what the skill's author asked for, as the data holds it), else the model's kind where it has one
/// (decided by the user 2026-11-29: an event code's kind as the model classified it, a verb phrase such as `download
/// file`, [EventCodes]), else its Events Action (e.g. `Execute`, `Logon`), else its element (e.g. `View`, `Send`), else
/// its kind, else its TypeId, else its role: the word as the data, the schema or the model gives it, its first letter a
/// capital (no table of verbs). What it acted on is its title, else its object, else its text, else its application,
/// each from the type's `by event type` field for the role where it has one, else the source's field for the role,
/// cut from the middle when long. Each part read from a field has the field's `## Characterise` `transform`
/// operations applied (decided by the user 2026-11-29: a site fixes its own words, e.g. `CONNECT` as `Visit`), the
/// skill's lines over the AGENTS docs' ([CharacterisePolicy#transformed]): a `by event type` field, the source's
/// field for a role, its element, Action and event type fields, and an Action read from the Events XML by its path
/// (`EventDetail/Authenticate/Action`, else `EventDetail/*/Action`); a part a transform blanks gives way to the next.
/// `use` and `ignore` say only what the model is given, never hiding a part. The model's kind, an element read from
/// the XML and a role are no field's, so as they are. A span the model hasn't named is labelled by its events:
/// its commonest actions and thing with its count, e.g. `View Q3 board report (12 events)`, `View/Download Finance
/// portal (5 events)`. Only the text changes: a span's lanes, its grouping key ([Span#label()]) and what the model is
/// given are as they were.
final class EventLabels {

    /// The longest thing an event's label names; a longer one is cut from the middle.
    static final int THING_CHARS = 60;
    /// The longest action a label leads with.
    static final int ACTION_CHARS = 40;
    /// The most actions a span's label leads with.
    static final int SPAN_ACTIONS = 2;
    /// Labels with no `## Characterise` lines: each event's own action and thing.
    static final EventLabels PLAIN = new EventLabels(Map.of(), Map.of(), List.of());

    private final Map<String, Classified> classified;
    private final Map<String, Map<String, String>> extras;
    private final List<SourceFields> sources;

    private EventLabels(final Map<String, Classified> classified,
                        final Map<String, Map<String, String>> extras,
                        final List<SourceFields> sources) {
        this.classified = NullSafe.map(classified);
        this.extras = NullSafe.map(extras);
        this.sources = List.copyOf(sources);
    }

    /// @param classified Each event's classification, by its id; empty for none.
    /// @param extras     Each event's other fields read, by its id, a `by event type` line's fields and the
    ///                   classifying fields among them.
    /// @param sources    Each source's lines and fields, by its place in the run (a null for none).
    /// @return The labels.
    static EventLabels of(final Map<String, Classified> classified,
                          final Map<String, Map<String, String>> extras,
                          final List<SourceFields> sources) {
        return new EventLabels(classified, extras, NullSafe.list(sources).stream()
                .map(source -> Objects.requireNonNullElse(source, SourceFields.NONE))
                .toList());
    }

    /// @param event An event.
    /// @return Its label in the imperative, e.g. `View Q3 board report`: its action alone where it acted on
    /// nothing named, what it acted on alone where it has no action; empty for neither.
    String label(final Event event) {
        if (event == null) {
            return "";
        }
        return join(action(event), thing(event));
    }

    /// @param event An event.
    /// @return Its action, its first letter a capital, e.g. `View`, `Download file`; null for none.
    String action(final Event event) {
        final Classified c = classified.get(event.id());
        final SourceFields source = sourceOf(event);
        final CharacterisePolicy policy = source.policy();
        final Map<String, String> values = values(event);
        final String field = CharacteriseView.typeRoles(policy, event, c).get(CharacterisePolicy.ACTION);
        String action = field == null
                ? null
                : policy.transformed(field, values.get(field));
        if (NullSafe.isBlankString(action) && c != null && c.route() == Route.EVENT_CODE) {
            // The model's kind, ahead of the raw word an Events Action or element gives.
            action = c.kind();
        }
        if (NullSafe.isBlankString(action) && c != null) {
            action = firstOf(schemaAction(c, source), schemaElement(c, source));
        }
        if (NullSafe.isBlankString(action)) {
            action = firstOf(coded(event.kind(), source, values), coded(NullSafe.get(c, Classified::kind), source,
                    values));
        }
        if (NullSafe.isBlankString(action) && c != null) {
            action = coded(c.typeId(), source, values);
        }
        if (NullSafe.isBlankString(action)) {
            action = NullSafe.get(event.role(), TimelineSessions.Role::argName);
        }
        return NullSafe.isBlankString(action)
                ? null
                : capital(cutEnd(flat(action), ACTION_CHARS));
    }

    /// @param event An event.
    /// @return What it acted on: its title, else its object, else its text, else its application, cut from the
    /// middle when long; null for none.
    String thing(final Event event) {
        final Classified c = classified.get(event.id());
        final SourceFields source = sourceOf(event);
        final CharacterisePolicy policy = source.policy();
        final Map<String, String> roles = CharacteriseView.typeRoles(policy, event, c);
        final Map<String, String> values = values(event);
        final String thing = firstOf(
                role(policy, roles, values, CharacterisePolicy.TITLE, source.own(CharacterisePolicy.TITLE,
                        event.title())),
                role(policy, roles, values, CharacterisePolicy.OBJECT, firstOf(source.own(CharacterisePolicy.OBJECT,
                        event.object()), NullSafe.get(c, Classified::object))),
                role(policy, roles, values, CharacterisePolicy.TEXT, source.own(CharacterisePolicy.TEXT,
                        event.text())),
                role(policy, roles, values, CharacterisePolicy.APPLICATION, firstOf(source.own(
                        CharacterisePolicy.APPLICATION, event.process()), NullSafe.get(c,
                        Classified::application))));
        return thing == null
                ? null
                : cutMiddle(flat(thing), THING_CHARS);
    }

    /// @param events A span's events.
    /// @return Its label: its commonest actions (at most [#SPAN_ACTIONS], `/` between them and `/…` if there are
    /// more) and its commonest thing, with how many events it has, e.g. `View/Download Finance portal (5 events)`,
    /// at most [TimelineSpans#MAX_LABEL_CHARS] characters (the thing cut from the middle to fit); null for no
    /// events.
    String span(final List<Event> events) {
        return span(events, null);
    }

    /// @param events A span's events.
    /// @param own    What the span is labelled by in code (its application, a URL's domain, a key's value), named
    ///               as its thing where none of its events names one and it isn't one of their actions; or null.
    /// @return Its label, as [#span(List)] gives it.
    String span(final List<Event> events, final String own) {
        final List<Event> its = NullSafe.list(events).stream().filter(Objects::nonNull).toList();
        if (its.isEmpty()) {
            return null;
        }
        final Map<String, Count> things = new LinkedHashMap<>();
        for (final Event event : its) {
            NullSafe.consume(thing(event), thing -> count(things, thing));
        }
        final List<String> ranked = rankedActions(its);
        final String lead = ranked.isEmpty()
                ? null
                : String.join("/", ranked.subList(0, Math.min(SPAN_ACTIONS, ranked.size())))
                  + (ranked.size() > SPAN_ACTIONS
                        ? "/…"
                        : "");
        final String count = counted("", its.size());
        // The span's own label only where it isn't an action already (an activity period labelled by its kind).
        final String thing = ranked(things).stream().findFirst()
                .orElse(NullSafe.isBlankString(own) || ranked.stream().anyMatch(own.strip()::equalsIgnoreCase)
                        ? null
                        : flat(own));
        final String start = join(lead, null);
        final int room = TimelineSpans.MAX_LABEL_CHARS - count.length() - start.length() - (start.isEmpty()
                ? 0
                : 1);
        final String label = join(lead, thing == null
                ? null
                : cutMiddle(thing, Math.max(10, room)));
        return (label.isEmpty()
                ? "Activity"
                : label) + count;
    }

    /// @param events A theme's events (a thematic span's or a run's, grouped in code by what they share).
    /// @param shared What they share, e.g. `example.com` or `ledger redesign`.
    /// @return Its label: its events' commonest actions (as [#span(List)] leads with them) and what they share,
    /// with how many events it has, e.g. `View/Edit ledger redesign (50 events)`; as [#span(List, String)] gives
    /// one where it shares nothing; null for no events.
    String theme(final List<Event> events, final String shared) {
        final List<Event> its = NullSafe.list(events).stream().filter(Objects::nonNull).toList();
        if (its.isEmpty()) {
            return null;
        } else if (NullSafe.isBlankString(shared)) {
            return span(its, null);
        }
        final List<String> ranked = rankedActions(its);
        final String lead = ranked.isEmpty()
                ? null
                : String.join("/", ranked.subList(0, Math.min(SPAN_ACTIONS, ranked.size())))
                  + (ranked.size() > SPAN_ACTIONS
                        ? "/…"
                        : "");
        final String count = counted("", its.size());
        final String start = join(lead, null);
        final int room = TimelineSpans.MAX_LABEL_CHARS - count.length() - start.length() - (start.isEmpty()
                ? 0
                : 1);
        return join(lead, cutMiddle(flat(shared), Math.max(10, room))) + count;
    }

    /// @param events Some events: a span's, a task's or a theme's.
    /// @return Their commonest action, the one a span's label leads with ([#span(List)]: counted ignoring case, the
    /// first spelling kept; a tie goes to the action seen first in the events' order; a focus counted only where
    /// every event is one), for the chat's chart to colour by (decided by the user 2026-11-29); null for none.
    String leadAction(final List<Event> events) {
        final List<String> ranked = rankedActions(NullSafe.list(events).stream().filter(Objects::nonNull).toList());
        return ranked.isEmpty()
                ? null
                : ranked.getFirst();
    }

    /// @param events Some events: a theme's or a task's, as the naming call is given them.
    /// @return Their actions with how many events each, the most first (ties in the order first seen), counted as
    /// [#leadAction] counts them, so the first is its answer: what the naming call picks a named row's action from
    /// (decided by the user 2026-11-30); empty for none.
    Map<String, Integer> actionCounts(final List<Event> events) {
        final Map<String, Count> counts = countedActions(NullSafe.list(events).stream().filter(Objects::nonNull)
                .toList());
        final List<Count> all = new ArrayList<>(counts.values());
        all.sort(Comparator.comparingInt((Count count) -> count.n).reversed());
        final Map<String, Integer> out = new LinkedHashMap<>();
        all.forEach(count -> out.put(count.spelt, count.n));
        return out;
    }

    /// @param built The spans worked out.
    /// @param byId  Every event of the timeline, by id.
    /// @return Them with each span's label as shown made from its events ([#span(List, String)]), but a pair's whose
    /// label is text it was given (e.g. `logged on`), which says what happened already, and a span with none of
    /// its events known, which keep theirs.
    Built labelled(final Built built, final Map<String, Event> byId) {
        final List<Span> spans = new ArrayList<>();
        for (final Span span : built.spans()) {
            if (span.kind() == Kind.PAIR && span.lead() == null) {
                spans.add(span);
                continue;
            }
            final String shown = span(span.eventIds().stream().map(byId::get).filter(Objects::nonNull).toList(),
                    span.label());
            spans.add(shown == null
                    ? span
                    : span.withShown(shown));
        }
        return built.withSpans(spans);
    }

    /// @param label  A span's label.
    /// @param events How many events it has.
    /// @return It with its count of events, as a span's label shows it, e.g. `Edit finance spreadsheets (5 events)`.
    static String counted(final String label, final int events) {
        return NullSafe.string(label) + " (" + events + (events == 1
                ? " event)"
                : " events)");
    }

    // Some events' actions, the most first, then in the order first seen. A focus is where the user's attention was,
    // not something done: it leads only events of nothing else.
    private List<String> rankedActions(final List<Event> its) {
        return ranked(countedActions(its));
    }

    // Some events' actions, each counted ignoring case (its first spelling kept), a focus counted only where every
    // event is one, in the order first seen.
    private Map<String, Count> countedActions(final List<Event> its) {
        final Map<String, Count> actions = new LinkedHashMap<>();
        final boolean onlyFocus = its.stream().allMatch(event -> event.role() == TimelineSessions.Role.FOCUS);
        for (final Event event : its) {
            if (onlyFocus || event.role() != TimelineSessions.Role.FOCUS) {
                NullSafe.consume(action(event), action -> count(actions, action));
            }
        }
        return actions;
    }

    private SourceFields sourceOf(final Event event) {
        final int source = event.source();
        return source >= 0 && source < sources.size()
                ? sources.get(source)
                : SourceFields.NONE;
    }

    // An event's Action, transformed by the field it was read from: the index's Action field, else its Events XML
    // path (the element's own, else any element's).
    private static String schemaAction(final Classified c, final SourceFields source) {
        if (c.action() == null) {
            return null;
        }
        if (c.route() == Route.INDEX_FIELDS) {
            return source.policy().transformed(source.fields().action(), c.action());
        }
        final String path = CharacterisePolicy.actionPath(c.element());
        return source.policy().transformed(path != null && source.policy().transforms().containsKey(path)
                ? path
                : CharacterisePolicy.ANY_ACTION_PATH, c.action());
    }

    // An event's element, transformed by the index's element field where it was read from one (one read from the
    // Events XML is no field's).
    private static String schemaElement(final Classified c, final SourceFields source) {
        return c.route() == Route.INDEX_FIELDS
                ? source.policy().transformed(source.fields().element(), c.element())
                : c.element();
    }

    // A kind or type, transformed by the source's event type field where it is that field's value.
    private static String coded(final String value,
                                final SourceFields source,
                                final Map<String, String> values) {
        final String field = source.fields().eventType();
        return field != null && value != null && value.equals(values.get(field))
                ? source.policy().transformed(field, value)
                : value;
    }

    private Map<String, String> values(final Event event) {
        return NullSafe.map(extras.get(event.id()));
    }

    // A role's value: the by event type line's field's (transformed) where it names one and the event holds it, else
    // its own.
    private static String role(final CharacterisePolicy policy,
                               final Map<String, String> roles,
                               final Map<String, String> values,
                               final String role,
                               final String own) {
        final String field = roles.get(role);
        final String value = field == null
                ? null
                : policy.transformed(field, values.get(field));
        return NullSafe.isNonBlankString(value)
                ? value
                : own;
    }

    private static String firstOf(final String... values) {
        for (final String value : values) {
            if (NullSafe.isNonBlankString(value)) {
                return value;
            }
        }
        return null;
    }

    private static String join(final String action, final String thing) {
        if (NullSafe.isBlankString(action)) {
            return NullSafe.string(thing);
        }
        return NullSafe.isBlankString(thing)
                ? action
                : action + " " + thing;
    }

    private static String flat(final String text) {
        return text.replaceAll("\\s+", " ").strip();
    }

    private static String capital(final String text) {
        if (text.isEmpty()) {
            return text;
        }
        final int first = text.codePointAt(0);
        return new StringBuilder().appendCodePoint(Character.toUpperCase(first))
                .append(text.substring(Character.charCount(first))).toString();
    }

    private static String cutEnd(final String text, final int chars) {
        return text.length() <= chars
                ? text
                : text.substring(0, chars - 1).stripTrailing() + "…";
    }

    /// @param text  A text.
    /// @param chars The most characters it may have.
    /// @return It as it is if it fits, else its start and end kept with an ellipsis between.
    static String cutMiddle(final String text, final int chars) {
        if (text.length() <= chars) {
            return text;
        }
        final int end = (chars - 1) / 2;
        final int start = chars - 1 - end;
        return text.substring(0, start).stripTrailing() + "…" + text.substring(text.length() - end).stripLeading();
    }

    // Counted ignoring case, the first spelling kept.
    private static void count(final Map<String, Count> counts, final String value) {
        counts.computeIfAbsent(value.toLowerCase(Locale.ROOT), key -> new Count(value)).n++;
    }

    // The most first, then in the order first seen.
    private static List<String> ranked(final Map<String, Count> counts) {
        final List<Count> all = new ArrayList<>(counts.values());
        all.sort(Comparator.comparingInt((Count count) -> count.n).reversed());
        return all.stream().map(count -> count.spelt).toList();
    }


    // --------------------------------------------------------------------------------


    /// A source as its events are labelled.
    ///
    /// @param policy     Its `## Characterise` lines, the skill's over the AGENTS docs'; null for none.
    /// @param roleFields Its field for each role ([CharacterisePolicy#ROLES]: application, title, object, text),
    ///                   where it has one.
    /// @param fields     Its classifying fields (element, Action, event type); null for none.
    record SourceFields(CharacterisePolicy policy, Map<String, String> roleFields, Fields fields) {

        /// No lines and no fields: each part as read.
        static final SourceFields NONE = new SourceFields(null, null, null);

        /// Copies the map; a null policy or fields is none.
        SourceFields {
            final Map<String, String> copied = new LinkedHashMap<>();
            NullSafe.map(roleFields).forEach((role, field) -> {
                if (field != null) {
                    copied.put(role, field);
                }
            });
            roleFields = Collections.unmodifiableMap(copied);
            policy = Objects.requireNonNullElse(policy, CharacterisePolicy.NONE);
            fields = Objects.requireNonNullElse(fields, Fields.NONE);
        }

        // A role's own value, transformed by the source's field for the role.
        private String own(final String role, final String value) {
            return policy.transformed(roleFields.get(role), value);
        }
    }


    // --------------------------------------------------------------------------------


    // How many of a value, as first spelt.
    private static final class Count {

        private final String spelt;
        private int n;

        Count(final String spelt) {
            this.spelt = spelt;
        }
    }
}
