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
import stroom.ai.impl.tools.timeline.TimelineSessions.Event;
import stroom.ai.impl.tools.timeline.TimelineSpans.Built;
import stroom.ai.impl.tools.timeline.TimelineSpans.Kind;
import stroom.ai.impl.tools.timeline.TimelineSpans.Span;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/// Events and spans labelled in code, with no model call (decided by the user 2026-11-28: events read as actions,
/// spans as activities). An event's label is in the imperative: its action and what it acted on, e.g. `View Q3
/// board report`, `Execute OUTLOOK.EXE`. The action is a `## Characterise` `by event type` line's `action` field's
/// value where its type has one (what the skill's author asked for, as the data holds it), else the model's kind
/// where it has one (decided by the user 2026-11-29: an event code's kind as the model classified it, a verb phrase
/// such as `download file`, [EventCodes]), else its Events Action (e.g. `Execute`, `Logon`), else its element (e.g.
/// `View`, `Send`), else its kind, else its TypeId, else its role: the word as the data, the schema or the model
/// gives it, its first letter a capital (no table of verbs). What it acted on is its title, else its object, else its text, else its
/// application, each from the type's `by event type` field for the role where it has one, read as it is (a
/// `transform` changes only what the model is given), cut from the middle when long. A span the model hasn't
/// named is labelled by its events: its commonest actions and thing with its count, e.g. `View Q3 board report
/// (12 events)`, `View/Download Finance portal (5 events)`. Only the text changes: a span's lanes, its grouping
/// key ([Span#label()]) and what the model is given are as they were.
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
    private final List<CharacterisePolicy> policies;

    private EventLabels(final Map<String, Classified> classified,
                        final Map<String, Map<String, String>> extras,
                        final List<CharacterisePolicy> policies) {
        this.classified = NullSafe.map(classified);
        this.extras = NullSafe.map(extras);
        this.policies = List.copyOf(NullSafe.list(policies));
    }

    /// @param classified Each event's classification, by its id; empty for none.
    /// @param extras     Each event's other fields read, by its id, a `by event type` line's fields among them.
    /// @param policies   Each source's `## Characterise` lines, by its place in the run (a null for none).
    /// @return The labels.
    static EventLabels of(final Map<String, Classified> classified,
                          final Map<String, Map<String, String>> extras,
                          final List<CharacterisePolicy> policies) {
        return new EventLabels(classified, extras, NullSafe.list(policies).stream()
                .map(policy -> Objects.requireNonNullElse(policy, CharacterisePolicy.NONE))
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
        final Map<String, String> roles = roles(event, c);
        final String field = roles.get(CharacterisePolicy.ACTION);
        String action = field == null
                ? null
                : values(event).get(field);
        if (NullSafe.isBlankString(action) && c != null && c.route() == Route.EVENT_CODE) {
            // The model's kind, ahead of the raw word an Events Action or element gives.
            action = c.kind();
        }
        if (NullSafe.isBlankString(action) && c != null) {
            action = firstOf(c.action(), c.element());
        }
        if (NullSafe.isBlankString(action)) {
            action = firstOf(event.kind(), NullSafe.get(c, Classified::kind));
        }
        if (NullSafe.isBlankString(action) && c != null) {
            action = c.typeId();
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
        final Map<String, String> roles = roles(event, c);
        final Map<String, String> values = values(event);
        final String thing = firstOf(
                role(roles, values, CharacterisePolicy.TITLE, event.title()),
                role(roles, values, CharacterisePolicy.OBJECT, firstOf(event.object(),
                        NullSafe.get(c, Classified::object))),
                role(roles, values, CharacterisePolicy.TEXT, event.text()),
                role(roles, values, CharacterisePolicy.APPLICATION, firstOf(event.process(),
                        NullSafe.get(c, Classified::application))));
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
        final Map<String, Count> actions = new LinkedHashMap<>();
        final Map<String, Count> things = new LinkedHashMap<>();
        // A focus is where the user's attention was, not something done: it leads only a span of nothing else.
        final boolean onlyFocus = its.stream().allMatch(event -> event.role() == TimelineSessions.Role.FOCUS);
        for (final Event event : its) {
            if (onlyFocus || event.role() != TimelineSessions.Role.FOCUS) {
                NullSafe.consume(action(event), action -> count(actions, action));
            }
            NullSafe.consume(thing(event), thing -> count(things, thing));
        }
        final List<String> ranked = ranked(actions);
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

    private Map<String, String> roles(final Event event, final Classified c) {
        final int source = event.source();
        final CharacterisePolicy policy = source >= 0 && source < policies.size()
                ? policies.get(source)
                : null;
        return CharacteriseView.typeRoles(policy, event, c);
    }

    private Map<String, String> values(final Event event) {
        return NullSafe.map(extras.get(event.id()));
    }

    // A role's value: the by event type line's field's where it names one and the event holds it, else its own.
    private static String role(final Map<String, String> roles,
                               final Map<String, String> values,
                               final String role,
                               final String own) {
        final String field = roles.get(role);
        final String value = field == null
                ? null
                : values.get(field);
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


    // How many of a value, as first spelt.
    private static final class Count {

        private final String spelt;
        private int n;

        Count(final String spelt) {
            this.spelt = spelt;
        }
    }
}
