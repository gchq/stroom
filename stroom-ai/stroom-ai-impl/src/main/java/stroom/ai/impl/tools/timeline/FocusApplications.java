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

import stroom.ai.impl.tools.instructions.InstructionRules;
import stroom.ai.impl.tools.timeline.EventXmlClassifier.Classified;
import stroom.ai.impl.tools.timeline.TimelineReader.Source;
import stroom.ai.impl.tools.timeline.TimelineSessions.Event;
import stroom.ai.impl.tools.timeline.TimelineSessions.Role;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/// The sources whose window events (focus, open and close) have no application, all or nearly all of them
/// (chat 197: a catalogue placed the window's title and handle but not its application), each said once with how to
/// add it: a placement of the application in the source's catalogue, or a field in the index plan, named as the
/// source's application. Meanwhile its focus sessions have no application, so only their window titles tell them
/// apart. Only the schema's own names are known here; nothing of any source.
final class FocusApplications {

    /// The share of a source's window events with no application at which it is said (nearly all).
    static final double NEARLY_ALL = 0.9;
    /// The event types named, at most.
    static final int TYPES_NAMED = 3;

    private static final Set<Role> WINDOW_ROLES = Set.of(Role.FOCUS, Role.OPEN, Role.CLOSE);
    private static final String PROCESS = "Process";

    private FocusApplications() {
        // Static only.
    }

    /// @param run The run.
    /// @return Each source's note, by its place, for the sources whose window events have no application.
    static Map<Integer, String> notes(final TimelineRun run) {
        return notes(run.sources(), NullSafe.map(run.byId()).values(), NullSafe.map(run.classification() == null
                ? null
                : run.classification().byId()));
    }

    /// @param sources    The sources read, by place.
    /// @param events     The events the timeline was built from.
    /// @param classified Each event's classification from its Events XML, by event id (none for a role-given
    ///                   source).
    /// @return Each source's note, by its place, for the sources whose window events have no application.
    static Map<Integer, String> notes(final List<Source> sources,
                                      final Collection<Event> events,
                                      final Map<String, Classified> classified) {
        final Map<Integer, Counted> bySource = new LinkedHashMap<>();
        for (final Event event : NullSafe.collection(events)) {
            if (event == null || !WINDOW_ROLES.contains(event.role())) {
                continue;
            }
            final Counted counted = bySource.computeIfAbsent(event.source(), source -> new Counted());
            counted.windows++;
            if (NullSafe.isBlankString(event.process())) {
                counted.without++;
                final Classified c = NullSafe.map(classified).get(event.id());
                if (c != null) {
                    counted.add(c);
                }
            }
        }
        final Map<Integer, String> notes = new LinkedHashMap<>();
        for (int i = 0; i < NullSafe.list(sources).size(); i++) {
            final Counted counted = bySource.get(i);
            if (counted != null && counted.without > 0 && counted.without >= NEARLY_ALL * counted.windows) {
                notes.put(i, note(sources.get(i), counted));
            }
        }
        return notes;
    }

    // A source's note: how many have none, why its sessions are told apart by title, and how to add it.
    private static String note(final Source source, final Counted counted) {
        final String field = source.processField() == null
                ? ""
                : " (its application field " + source.processField() + " empty)";
        return counted.without + " of its " + counted.windows + " window focus, open or close event(s) have no "
               + "application" + field + ", so its focus sessions are keyed on window titles meanwhile, with no "
               + "application to group them by. To add it, place the application in the source's catalogue"
               + where(counted) + ", or map it to a field in the index plan, and name that field as the "
               + "application (`- " + InstructionRules.APPLICATION_FIELD + ": <field>` under `## Fields`)";
    }

    // Where the schema puts the application on the event types with none, from their Events XML: a Process's
    // Command; else, as no other element has a place for it, a Data of the element's object.
    private static String where(final Counted counted) {
        if (counted.elements.isEmpty()) {
            return "";
        }
        final List<String> places = new ArrayList<>();
        for (final String element : counted.elements) {
            if (PROCESS.equals(element)) {
                places.add("`EventDetail/Process/Command`");
            } else {
                final Set<String> objects = counted.objects.getOrDefault(element, Set.of());
                final String object = objects.size() == 1
                        ? objects.iterator().next()
                        : "<its object>";
                places.add("a Data of the " + element + "'s object (`EventDetail/" + element + "/" + object
                           + "/Data`), as the schema has no element for an application there");
            }
        }
        final List<String> types = counted.types.stream().limit(TYPES_NAMED).toList();
        return " on " + (types.isEmpty()
                ? "those event types"
                : String.join(", ", types) + (counted.types.size() > TYPES_NAMED
                        ? " and " + (counted.types.size() - TYPES_NAMED) + " more"
                        : ""))
               + ": " + String.join("; ", places);
    }

    // The object below an element its Events XML's keys name, e.g. `Object` of `Object/Name`; null if none.
    private static String objectOf(final Map<String, String> keys) {
        for (final String path : NullSafe.map(keys).keySet()) {
            final int slash = path.indexOf('/');
            if (slash > 0 && !path.startsWith("EventSource/") && !path.startsWith("EventDetail/")) {
                final String first = path.substring(0, slash);
                if (!"Data".equals(first) && !first.startsWith("Data[")) {
                    return first;
                }
            }
        }
        return null;
    }


    // --------------------------------------------------------------------------------


    // A source's window events, those with no application, and the types and elements of those.
    private static final class Counted {

        private int windows;
        private int without;
        private final Set<String> types = new TreeSet<>();
        private final Set<String> elements = new TreeSet<>();
        private final Map<String, Set<String>> objects = new LinkedHashMap<>();

        private void add(final Classified c) {
            if (NullSafe.isNonBlankString(c.typeId())) {
                types.add(c.typeId().strip());
            }
            if (NullSafe.isNonBlankString(c.element())) {
                elements.add(c.element());
                final String object = objectOf(c.keys());
                if (object != null) {
                    objects.computeIfAbsent(c.element(), element -> new TreeSet<>()).add(object);
                }
            }
        }
    }
}
