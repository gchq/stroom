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

import stroom.ai.impl.tools.validation.EventChecks;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.EventsNamespaces;
import stroom.ai.impl.tools.validation.XmlTrees;

import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// check_events' quality rules ([EventChecks#eventFindings(Element)]) run over the Events each record step_sample
/// stepped wrote, counted by rule and element, and by event type (decided by the user, 2026-12-11: seen in a
/// colleague's onboarding test, every record's EventSource/Device held only empty elements; the schema requires a
/// Device, so stepping catches one missing, but not one of empty leaves, and the rules ran only in check_events,
/// after processing).
///
/// An empty element where the schema requires a value (below EventTime, or EventSource's System, Generator or
/// Device) blocks the verdict, a Device with no value at all said once; every other finding is reported, not
/// blocking (missing elements are the schema check's to block).
///
/// A required EventSource element the generator left out (it writes no empty element, so the schema check blocks on
/// it, e.g. "One of '{Device}' is expected", rather than this check finding it empty) is kept as missing, read from
/// the schema validation's message against the schema the Events are written to: what a save asks a fallback for, as
/// for an empty one (decided by the user 2026-12-12).
final class SteppedQuality {

    /// The result's key for the findings, a line each.
    static final String EVENT_QUALITY = "event_quality";
    /// The blocking group's reason.
    static final String REASON = "Required EventSource or EventTime elements are empty";

    // The most lines said, and the most event types on a line.
    private static final int MOST_LINES = 8;
    private static final int MOST_TYPES = 3;
    // The parts of an event an empty element blocks in: the schema requires their values.
    private static final List<String> REQUIRED = List.of("EventTime/", "EventSource/System/",
            "EventSource/Generator", "EventSource/Device");
    private static final String DEVICE = "EventSource/Device";
    private static final String EVENT_SOURCE = "EventSource/";
    private static final String EMPTY = "empty_element";
    private static final String NO_TYPE_ID = "(no TypeId)";
    // A schema validation's message naming the elements it expected, e.g. "One of '{Device}' is expected" (a
    // namespace may be left before each name, as `"event-logging:3":Device`).
    private static final Pattern EXPECTED = Pattern.compile("One of '\\{([^}]*)}' is expected");

    // The model of the schema an output's Events are written to, where it can be read.
    private final Function<String, Optional<EventSchema>> schemas;
    // The required EventSource elements, read from the first schema found; null before.
    private List<EventSourceForm.Required> required;
    // The records that left out each required EventSource element (below EventSource), in the order first met.
    private final Map<String, Set<String>> missing = new LinkedHashMap<>();
    // The records that wrote an Event, and each finding, by its line's label, in the order first met.
    private int records;
    private final Map<String, Found> found = new LinkedHashMap<>();
    // The Events checked, and how many of them hold a value at each element below EventSource (in its text, a child's
    // or an attribute below it).
    private int eventsChecked;
    private final Map<String, Integer> withValue = new LinkedHashMap<>();

    /// No schema read: a required element left out isn't kept.
    SteppedQuality() {
        this(output -> Optional.empty());
    }

    /// @param schemas The model of the schema an output's Events are written to, where it can be read.
    SteppedQuality(final Function<String, Optional<EventSchema>> schemas) {
        this.schemas = schemas;
    }

    /// Checks the Events one record wrote.
    ///
    /// @param record The record's key, e.g. `7:3`.
    /// @param output What its step wrote at the pipeline's output element.
    void add(final String record, final String output) {
        add(record, output, List.of());
    }

    /// Checks the Events one record wrote, and keeps the required EventSource elements the schema validation's
    /// messages say are missing.
    ///
    /// @param record   The record's key, e.g. `7:3`.
    /// @param output   What its step wrote at the pipeline's output element.
    /// @param messages The messages of the errors its step met.
    void add(final String record, final String output, final List<String> messages) {
        final Optional<Element> root = XmlTrees.tryParse(output);
        if (root.isEmpty()) {
            return;
        }
        final List<Element> events = events(root.get());
        if (events.isEmpty()) {
            return;
        }
        records++;
        for (final Element event : events) {
            eventsChecked++;
            withValues(child(event, "EventSource"), "").forEach(path -> withValue.merge(path, 1, Integer::sum));
            final String typeId = typeId(event);
            final boolean deviceEmpty = deviceWithNoValue(event);
            if (deviceEmpty) {
                note(DEVICE + ": no value", true, record, typeId);
            }
            final List<EventChecks.Finding> findings = EventChecks.eventFindings(event);
            final Set<String> emptyPaths = new LinkedHashSet<>();
            findings.stream()
                    .filter(finding -> EMPTY.equals(finding.rule()))
                    .forEach(finding -> emptyPaths.add(path(finding.message())));
            for (final EventChecks.Finding finding : findings) {
                final String path = path(finding.message());
                if (deviceEmpty && EMPTY.equals(finding.rule()) && path.startsWith(DEVICE)) {
                    // Said once, as the Device's.
                    continue;
                }
                if (!EMPTY.equals(finding.rule()) && emptyPaths.contains(path)) {
                    // A required value's "missing or empty", where the element is there, empty: said as empty.
                    continue;
                }
                note(path + ": " + finding.rule(), EMPTY.equals(finding.rule()) && required(path), record,
                        typeId);
            }
        }
        final Set<String> expected = expected(messages);
        if (!expected.isEmpty()) {
            for (final Element event : events) {
                missingIn(event, expected, output).forEach(element ->
                        missing.computeIfAbsent(element, ignored -> new LinkedHashSet<>()).add(record));
            }
        }
    }

    // The element names the messages say were expected, without their namespaces.
    private static Set<String> expected(final List<String> messages) {
        final Set<String> out = new LinkedHashSet<>();
        for (final String message : messages) {
            final Matcher matcher = EXPECTED.matcher(String.valueOf(message));
            while (matcher.find()) {
                for (final String each : matcher.group(1).split(",")) {
                    final String name = each.strip();
                    final int colon = name.lastIndexOf(':');
                    out.add(colon >= 0
                            ? name.substring(colon + 1).strip()
                            : name);
                }
            }
        }
        return out;
    }

    // The required EventSource elements (below EventSource) the event leaves out where an expected element would
    // stand: the first of its path the event lacks is one the schema validation expected.
    private List<String> missingIn(final Element event, final Set<String> expected, final String output) {
        final Element eventSource = child(event, "EventSource");
        if (eventSource == null) {
            return List.of();
        }
        if (required == null) {
            final Optional<EventSchema> schema = schemas.apply(output);
            if (schema.isEmpty()) {
                return List.of();
            }
            required = EventSourceForm.required(schema.get());
        }
        final List<String> out = new ArrayList<>();
        for (final EventSourceForm.Required one : required) {
            Element at = eventSource;
            for (final String name : one.element().split("/")) {
                final Element next = child(at, name);
                if (next == null) {
                    if (expected.contains(name)) {
                        out.add(one.element());
                    }
                    break;
                }
                at = next;
            }
        }
        return out;
    }

    /// @param element The pipeline's output element.
    /// @return A blocking group of the records with an empty required element, or null where none has.
    Map<String, Object> blocking(final String element) {
        final Set<String> affected = new LinkedHashSet<>();
        found.values().stream().filter(Found::blocking).forEach(one -> affected.addAll(one.records));
        if (affected.isEmpty()) {
            return null;
        }
        return SteppingVerdicts.blocking(REASON, element, affected.size(), String.join("; ", lines(true))
                                                                          + ". The schema requires a value there: "
                                                                          + "map one from the record (or a "
                                                                          + "constant the user gives), or leave "
                                                                          + "the element out where the schema "
                                                                          + "allows. For an EventSource element, "
                                                                          + "the next build_translation_xslt save "
                                                                          + "asks the user for the value where the "
                                                                          + "records give none.",
                List.copyOf(affected));
    }

    /// @return Each EventSource element below EventSource (e.g. `Device`, `System/Name`) that a record left empty where
    /// the schema requires a value, or left out where the schema requires it, with how many records did: what a save
    /// asks a fallback for.
    Map<String, Integer> emptyEventSource() {
        final Map<String, Integer> out = new LinkedHashMap<>();
        found.forEach((label, one) -> {
            final String path = label.substring(0, Math.max(0, label.indexOf(": ")));
            if (one.blocking && path.startsWith(EVENT_SOURCE)) {
                out.merge(path.substring(EVENT_SOURCE.length()), one.records.size(), Math::max);
            }
        });
        missing.forEach((element, records) -> out.merge(element, records.size(), Math::max));
        return out;
    }

    /// The elements below EventSource (e.g. `Device`, `Device/HostName`) every Event checked holds a value at, in its
    /// text, a child's or an attribute below it: those the records stepped fill, so a kept finding that one is empty
    /// is stale (decided by the user 2026-12-13).
    ///
    /// @return The elements; none where no Event was checked.
    Set<String> filledEventSource() {
        final Set<String> out = new LinkedHashSet<>();
        if (eventsChecked > 0) {
            withValue.forEach((path, count) -> {
                if (count == eventsChecked) {
                    out.add(path);
                }
            });
        }
        return out;
    }

    /// Adds [#EVENT_QUALITY] to a result where any record's Events failed a rule: blocking lines first.
    ///
    /// @param result A step_sample result.
    void addTo(final Map<String, Object> result) {
        final List<String> lines = new ArrayList<>(lines(true));
        lines.addAll(lines(false));
        if (lines.isEmpty()) {
            return;
        }
        final List<String> said = new ArrayList<>(lines.subList(0, Math.min(MOST_LINES, lines.size())));
        if (lines.size() > MOST_LINES) {
            said.add((lines.size() - MOST_LINES) + " more");
        }
        result.put(EVENT_QUALITY, said);
    }

    // The lines of the blocking findings, or of the others.
    private List<String> lines(final boolean blocking) {
        final List<String> lines = new ArrayList<>();
        found.forEach((label, one) -> {
            if (one.blocking == blocking) {
                lines.add(label + " in " + one.records.size() + " of " + records + " records (" + types(one) + ")");
            }
        });
        return lines;
    }

    // The event types of a finding's records, the most first, at most MOST_TYPES of them.
    private static String types(final Found one) {
        final List<Map.Entry<String, Integer>> sorted = one.byType.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .toList();
        final List<String> said = new ArrayList<>();
        sorted.stream().limit(MOST_TYPES).forEach(entry -> said.add(entry.getKey() + " " + entry.getValue()));
        if (sorted.size() > MOST_TYPES) {
            said.add((sorted.size() - MOST_TYPES) + " more event types");
        }
        return String.join(", ", said);
    }

    private void note(final String label, final boolean blocking, final String record, final String typeId) {
        final Found one = found.computeIfAbsent(label, ignored -> new Found(blocking));
        if (one.records.add(record)) {
            one.byType.merge(typeId, 1, Integer::sum);
        }
    }

    // The Event elements of an Events document, or the document itself where it is one Event.
    private static List<Element> events(final Element root) {
        if ("Event".equals(root.getLocalName())) {
            return List.of(root);
        }
        if (!"Events".equals(root.getLocalName())) {
            return List.of();
        }
        return XmlTrees.children(root).stream()
                .filter(child -> EventsNamespaces.sameNamespace(child, root) && "Event".equals(child.getLocalName()))
                .toList();
    }

    private static String typeId(final Element event) {
        final Element typeId = child(child(event, "EventDetail"), "TypeId");
        final String text = XmlTrees.text(typeId);
        return text.isEmpty()
                ? NO_TYPE_ID
                : text;
    }

    // The paths (below EventSource, each with the prefix given) of the elements below parent that hold a value, once
    // each; none for a null parent.
    private static Set<String> withValues(final Element parent, final String prefix) {
        final Set<String> out = new LinkedHashSet<>();
        if (parent == null) {
            return out;
        }
        for (final Element child : XmlTrees.children(parent)) {
            if (EventsNamespaces.sameNamespace(child, parent) && hasValue(child)) {
                final String path = prefix + child.getLocalName();
                out.add(path);
                out.addAll(withValues(child, path + "/"));
            }
        }
        return out;
    }

    // True for an element that holds text or an attribute, itself or below it.
    private static boolean hasValue(final Element element) {
        return XmlTrees.descendantsAndSelf(element).stream()
                .anyMatch(node -> !XmlTrees.text(node).isEmpty() || node.getAttributes().getLength() > 0);
    }

    // True for an EventSource/Device that holds no text and no attribute anywhere.
    private static boolean deviceWithNoValue(final Element event) {
        final Element device = child(child(event, "EventSource"), "Device");
        if (device == null) {
            return false;
        }
        return !hasValue(device);
    }

    private static Element child(final Element parent, final String name) {
        if (parent == null) {
            return null;
        }
        return XmlTrees.children(parent).stream()
                .filter(child -> EventsNamespaces.sameNamespace(child, parent) && name.equals(child.getLocalName()))
                .findFirst()
                .orElse(null);
    }

    // The element a finding's message names (`Event/` left off): its text before " is " or " should".
    private static String path(final String message) {
        int end = message.length();
        for (final String stop : List.of(" is ", " should ")) {
            final int at = message.indexOf(stop);
            if (at >= 0 && at < end) {
                end = at;
            }
        }
        final String path = message.substring(0, end);
        return path.startsWith("Event/")
                ? path.substring("Event/".length())
                : path;
    }

    private static boolean required(final String path) {
        return REQUIRED.stream().anyMatch(path::startsWith);
    }


    // --------------------------------------------------------------------------------


    // One finding's records, and their event types.
    private static final class Found {

        private final boolean blocking;
        private final Set<String> records = new LinkedHashSet<>();
        private final Map<String, Integer> byType = new LinkedHashMap<>();

        private Found(final boolean blocking) {
            this.blocking = blocking;
        }

        private boolean blocking() {
            return blocking;
        }
    }
}
