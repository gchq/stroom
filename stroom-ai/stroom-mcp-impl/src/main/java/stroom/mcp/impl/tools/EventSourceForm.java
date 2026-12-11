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
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/// The EventSource values asked in one form at draft time (decided by the user 2026-12-11): each element below
/// EventSource that a single header or record field can mean, asked once, its row holding every candidate for it
/// (the record fields the draft writes at it, the stream meta headers the agent matched to it, the value the user
/// gave), and a row only where there is a real choice. The tool matches no header to an element: the agent proposes
/// that ([#HEADERS_ARG]), told how by [#MATCHING_HINT].
final class EventSourceForm {

    /// The agent's proposal of which element each header fills.
    static final String HEADERS_ARG = "event_source_headers";
    /// The user's answers given in the chat, where no form can be shown.
    static final String CHOICES_ARG = "event_source_choices";
    /// Where the answers are kept: the build's record (a draft choice) and an aggregated feed's registry.
    static final String KEPT_KEY = "event_source";
    /// The line telling the agent how to match headers (tested on Haiku, 2026-12-11).
    static final String MATCHING_HINT = "Device is the device where the event happened: a header naming another "
                                        + "party (a client, user or server) is not it. Pick the element its value "
                                        + "fits, e.g. an IP address goes to IPAddress whatever the key says.";
    /// The form's message.
    static final String INTRO = "Where each EventSource value comes from. Choose one for each (the first is "
                                + "proposed), or type another value. A header is read from each part's metadata, "
                                + "so parts may differ.";
    /// The option taking the typed value.
    static final String OTHER = "Another value (type it below)";
    /// How an answer's sources are joined, tried in order.
    static final String OR = "|";
    static final String FIELD = "field:";
    static final String META = "meta:";

    static final String SYSTEM_NAME = "System/Name";
    static final String ENVIRONMENT = "System/Environment";
    static final String GENERATOR = "Generator";
    static final String HOST_NAME = "Device/HostName";
    private static final String EVENT_SOURCE = "EventSource/";
    private static final String DEVICE = "Device/";
    private static final String LOCATION = "Device/Location";
    // The elements a single header or field can mean, below EventSource: no catch-alls (Tags, Data).
    private static final List<String> ELEMENTS = List.of(SYSTEM_NAME, ENVIRONMENT, "System/Organisation",
            "System/SecurityDomain", "System/Version", "System/Description", "System/Classification/Text", GENERATOR,
            HOST_NAME, "Device/IPAddress", "Device/MACAddress", "Device/Name", "Device/Id",
            "Device/Classification/Text");
    // The elements whose value is the user's to give, asked where nothing in the records fills them.
    private static final Set<String> USERS_TO_GIVE = Set.of(SYSTEM_NAME, ENVIRONMENT, GENERATOR);
    private static final int VALUES_SHOWN = 3;
    private static final int VALUE_CHARS = 30;

    private EventSourceForm() {
        // Static only.
    }

    /// @param schema The build's event-logging schema, or null where it can't be read.
    /// @return The candidate elements below EventSource the schema has, as leaves (Device/Location's text children
    /// added); every candidate where there is no schema.
    static List<String> candidates(final EventSchema schema) {
        if (schema == null) {
            return ELEMENTS;
        }
        final List<String> out = new ArrayList<>();
        for (final String element : ELEMENTS) {
            if (isLeaf(schema, element)) {
                out.add(element);
            }
        }
        try {
            final List<EventSchema.Child> location = schema.resolve(EVENT_SOURCE + LOCATION);
            for (final EventSchema.Child child : schema.children(location.getLast().decl())) {
                if (schema.isLeaf(child.decl())) {
                    out.add(LOCATION + "/" + child.name());
                }
            }
        } catch (final IllegalArgumentException e) {
            // No Location in this schema version.
        }
        return List.copyOf(out);
    }

    private static boolean isLeaf(final EventSchema schema, final String element) {
        try {
            return schema.isLeaf(schema.resolve(EVENT_SOURCE + element).getLast().decl());
        } catch (final IllegalArgumentException e) {
            return false;
        }
    }

    /// @param given An element as given: below EventSource, with or without `Event/EventSource/` before it.
    /// @return It below EventSource, e.g. `System/Environment`.
    static String element(final String given) {
        String path = ToolText.strip(NullSafe.string(given), "/");
        for (final String lead : List.of("Event/", EVENT_SOURCE)) {
            if (path.startsWith(lead)) {
                path = path.substring(lead.length());
            }
        }
        return path;
    }

    /// The agent's proposal of which element each header fills, checked.
    ///
    /// @param given      The argument: header to element (blank for none).
    /// @param headers    The sample parts' headers.
    /// @param candidates The candidate elements ([#candidates]).
    /// @return Each header matched, as the parts spell it, to its element.
    /// @throws ToolRefusal for a header no part carries, or an element that isn't a candidate.
    static Map<String, String> matched(final Map<String, Object> given,
                                       final EventSourceHeaders.Headers headers,
                                       final List<String> candidates) {
        final Map<String, String> out = new LinkedHashMap<>();
        for (final Map.Entry<String, Object> entry : NullSafe.map(given).entrySet()) {
            final EventSourceHeaders.Header header = headers.named(entry.getKey()).orElseThrow(() ->
                    new ToolRefusal(HEADERS_ARG + " names header '" + entry.getKey() + "', which no sample part "
                                    + "carries (Stroom's own receipt headers aren't candidates); the parts carry "
                                    + ToolText.list(headers.headers().stream().map(EventSourceHeaders.Header::name)
                                            .toList()) + "."));
            final String element = element(JsonValues.text(entry.getValue()));
            if (element.isEmpty()) {
                continue;
            }
            if (!candidates.contains(element)) {
                throw new ToolRefusal(HEADERS_ARG + " matches '" + header.name() + "' to '" + element + "', which "
                                      + "is not an EventSource element a header can fill in this schema: give one "
                                      + "of " + ToolText.list(candidates) + ", or leave the header out.");
            }
            out.put(header.name(), element);
        }
        return out;
    }

    /// The rows to ask, and what is settled without asking.
    ///
    /// @param mapping    The draft's mapping (its `common` entries read).
    /// @param candidates The candidate elements ([#candidates]).
    /// @param headers    The sample parts' headers.
    /// @param matched    Each header matched to its element ([#matched]).
    /// @param given      Each element's value as the user gave it (System/Name and Environment given or kept for the
    ///                   build, the feed's Generator kept in its registry).
    /// @param kept       Each element's answer kept from before (the build's, the feed's), or given now: settled.
    /// @param skipped    Elements never asked here (e.g. System/Name of a group of several source types).
    /// @return The plan.
    static Plan plan(final Map<String, Object> mapping,
                     final List<String> candidates,
                     final EventSourceHeaders.Headers headers,
                     final Map<String, String> matched,
                     final Map<String, String> given,
                     final Map<String, Answer> kept,
                     final Set<String> skipped) {
        final List<Map<String, Object>> common = JsonValues.maps(mapping.get("common"));
        final boolean deviceMatched = matched.values().stream().anyMatch(element -> element.startsWith(DEVICE));
        final boolean deviceMapped = common.stream()
                .anyMatch(entry -> element(JsonValues.text(entry.get("path"))).startsWith(DEVICE))
                                     || kept.keySet().stream().anyMatch(element -> element.startsWith(DEVICE));
        final List<Row> rows = new ArrayList<>();
        final Map<String, Answer> settled = new LinkedHashMap<>();
        final List<String> fromRecords = new ArrayList<>();
        for (final String element : candidates) {
            if (kept.containsKey(element)) {
                settled.put(element, kept.get(element));
                continue;
            }
            if (skipped.contains(element)) {
                continue;
            }
            final List<String> fields = fieldsAt(common, element);
            final List<EventSourceHeaders.Header> theirs = new ArrayList<>();
            matched.forEach((name, at) -> {
                if (at.equals(element)) {
                    headers.named(name).ifPresent(theirs::add);
                }
            });
            final String givenValue = NullSafe.trim(given.get(element));
            final String drafted = valueAt(common, element);
            final int count = fields.size() + theirs.size() + (NullSafe.isBlankString(givenValue)
                    ? 0
                    : 1);
            final boolean asked = count > 1
                                  || !theirs.isEmpty()
                                  || USERS_TO_GIVE.contains(element) && fields.isEmpty()
                                     && NullSafe.isBlankString(givenValue)
                                  || HOST_NAME.equals(element) && !deviceMapped && !deviceMatched;
            if (!asked) {
                if (fields.size() == 1) {
                    fromRecords.add(element + " from '" + fields.getFirst() + "'");
                }
                continue;
            }
            rows.add(row(element, fields, theirs, headers.parts(), givenValue, drafted));
        }
        return new Plan(List.copyOf(rows), settled, List.copyOf(fromRecords));
    }

    // A row's options, the proposal first: a record field else the header, each alone, the user's value, the draft's
    // own value (not the user's), then another value.
    private static Row row(final String element,
                           final List<String> fields,
                           final List<EventSourceHeaders.Header> theirs,
                           final int parts,
                           final String givenValue,
                           final String drafted) {
        final String fallback = NullSafe.isBlankString(givenValue)
                ? null
                : givenValue;
        final List<Option> options = new ArrayList<>();
        boolean lacking = false;
        if (!fields.isEmpty() && !theirs.isEmpty()) {
            for (final String field : fields) {
                final EventSourceHeaders.Header header = theirs.getFirst();
                final boolean lacks = header.parts() < parts;
                options.add(new Option("Record field '" + field + "', else header '" + header.name() + "'"
                                       + elseValue(lacks, fallback), new Answer(field, header.name(), lacks
                        ? fallback
                        : null)));
            }
        }
        for (final String field : fields) {
            options.add(new Option("Record field '" + field + "'", new Answer(field, null, null)));
        }
        for (final EventSourceHeaders.Header header : theirs) {
            final boolean lacks = header.parts() < parts;
            lacking = lacking || lacks;
            options.add(new Option("Header '" + header.name() + "': " + shown(header, parts) + elseValue(lacks,
                    fallback), new Answer(null, header.name(), lacks
                    ? fallback
                    : null)));
        }
        if (fallback != null) {
            options.add(new Option("'" + cut(fallback) + "' (as given)", new Answer(null, null, fallback)));
        } else if (NullSafe.isNonBlankString(drafted) && !drafted.strip().startsWith("TODO")) {
            options.add(new Option("'" + cut(drafted) + "' (proposed)", new Answer(null, null, drafted.strip())));
        }
        final String typedTitle = element + (lacking
                ? ": another value, or the value for parts without the header"
                : HOST_NAME.equals(element) && options.isEmpty()
                        ? ": the host name of the device where the events happen"
                        : ": another value");
        return new Row(element, distinct(options), typedTitle);
    }

    private static List<Option> distinct(final List<Option> options) {
        final Set<String> labels = new LinkedHashSet<>();
        return options.stream().filter(option -> labels.add(option.label())).toList();
    }

    private static String elseValue(final boolean lacks, final String fallback) {
        return lacks && fallback != null
                ? ", else '" + cut(fallback) + "'"
                : "";
    }

    // A header's values with their part counts, the first few, and the parts lacking it.
    private static String shown(final EventSourceHeaders.Header header, final int parts) {
        final List<String> each = new ArrayList<>();
        header.values().entrySet().stream().limit(VALUES_SHOWN).forEach(entry ->
                each.add(cut(entry.getKey()) + " (" + entry.getValue() + " part" + (entry.getValue() == 1
                        ? ""
                        : "s") + ")"));
        final int more = header.values().size() - VALUES_SHOWN;
        return String.join(", ", each) + (more > 0
                ? " and " + more + " more"
                : "") + (header.parts() < parts
                ? "; " + (parts - header.parts()) + " of " + parts + " parts lack it"
                : "");
    }

    private static String cut(final String value) {
        final String text = value.strip();
        return text.length() <= VALUE_CHARS
                ? text
                : text.substring(0, VALUE_CHARS) + "...";
    }

    // The record fields the mapping's common entries write at the element.
    private static List<String> fieldsAt(final List<Map<String, Object>> common, final String element) {
        return common.stream()
                .filter(entry -> element.equals(element(JsonValues.text(entry.get("path")))))
                .map(entry -> JsonValues.text(entry.get("field")))
                .filter(field -> !field.isBlank())
                .distinct()
                .toList();
    }

    // The fixed value the mapping's common entries write at the element, or null.
    private static String valueAt(final List<Map<String, Object>> common, final String element) {
        return common.stream()
                .filter(entry -> element.equals(element(JsonValues.text(entry.get("path")))))
                .map(entry -> entry.get("value"))
                .filter(Objects::nonNull)
                .map(String::valueOf)
                .findFirst()
                .orElse(null);
    }

    /// @param row    The row asked.
    /// @param chosen The option the user chose (its label), or [#OTHER].
    /// @param typed  What the user typed, blank for nothing.
    /// @return The answer: the option's, with the typed text its fallback where it reads a header, else the typed
    /// text the value; null where the user chose another value and typed none.
    static Answer answered(final Row row, final String chosen, final String typed) {
        final String text = NullSafe.trim(typed);
        final Option option = row.options().stream()
                .filter(each -> each.label().equals(chosen))
                .findFirst()
                .orElse(null);
        if (option == null) {
            // Another value, or a client sending the user's words in the choice itself.
            final String value = text.isEmpty() && !OTHER.equals(chosen)
                    ? NullSafe.trim(chosen)
                    : text;
            return value.isEmpty()
                    ? null
                    : new Answer(null, null, value);
        }
        if (text.isEmpty()) {
            return option.answer();
        }
        return option.answer().header() != null
                ? new Answer(option.answer().field(), option.answer().header(), text)
                : new Answer(null, null, text);
    }

    /// Writes the answers into the mapping's common entries, each in place of what it had at the element.
    ///
    /// @param mapping The draft's mapping, changed in place.
    /// @param answers Each element's answer.
    static void apply(final Map<String, Object> mapping, final Map<String, Answer> answers) {
        final List<Map<String, Object>> common = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        answers.forEach((element, answer) -> {
            int at = -1;
            for (int i = common.size() - 1; i >= 0; i--) {
                if (element.equals(element(JsonValues.text(common.get(i).get("path"))))) {
                    common.remove(i);
                    at = i;
                }
            }
            final Map<String, Object> entry = answer.entry(EVENT_SOURCE + element);
            if (at < 0) {
                common.add(entry);
            } else {
                common.add(at, entry);
            }
        });
        mapping.put("common", common);
    }

    /// @param rows The rows left to ask.
    /// @return The note telling the agent to ask them in the chat, where no form can be shown.
    static String chatNote(final List<Row> rows) {
        final List<String> each = new ArrayList<>();
        for (final Row row : rows) {
            final List<String> labels = row.options().stream().map(Option::label).toList();
            each.add(row.element() + ": " + (labels.isEmpty()
                    ? "nothing in the records or headers"
                    : String.join(" or ", labels)));
        }
        return "EventSource values for the user to settle (no form could be shown): " + String.join("; ", each)
               + ". Ask them in the chat, one question for all, the first of each proposed, and call again with "
               + CHOICES_ARG + "={\"<element>\": \"<answer>\"}: " + FIELD + "<name>, " + META + "<Header> or a "
               + "value, joined with " + OR + " in the order tried, a last plain value the fallback (e.g. "
               + "\"System/Environment\": \"meta:Environment|Production\")." + (rows.stream()
                .anyMatch(row -> row.element().startsWith(DEVICE))
                ? " Device is the device where the event happened, required by the schema (never offer to leave it "
                  + "out): its host's name goes to " + HOST_NAME + ", a device named rather than a host (a door, a "
                  + "cloud service) to Device/Name; stroom:meta('RemoteAddress'), the sender's address, only as a "
                  + "last resort."
                : "");
    }

    /// @param given The argument: each element's answer as the user said it in the chat.
    /// @param candidates The candidate elements ([#candidates]).
    /// @return Each element's answer.
    /// @throws ToolRefusal for an element that isn't a candidate, or an answer that can't be read.
    static Map<String, Answer> choices(final Map<String, Object> given, final List<String> candidates) {
        final Map<String, Answer> out = new LinkedHashMap<>();
        for (final Map.Entry<String, Object> entry : NullSafe.map(given).entrySet()) {
            final String element = element(entry.getKey());
            if (!candidates.contains(element)) {
                throw new ToolRefusal(CHOICES_ARG + " names '" + entry.getKey() + "', which is not an EventSource "
                                      + "element asked here: give one of " + ToolText.list(candidates) + ".");
            }
            out.put(element, Answer.parse(JsonValues.text(entry.getValue())));
        }
        return out;
    }

    /// @param kept Answers as kept (each element's answer text).
    /// @return Them read; one that can't be read is left out.
    static Map<String, Answer> kept(final Map<String, Object> kept) {
        final Map<String, Answer> out = new LinkedHashMap<>();
        NullSafe.map(kept).forEach((element, text) -> {
            try {
                out.put(element(element), Answer.parse(JsonValues.text(text)));
            } catch (final ToolRefusal e) {
                // Not an answer: asked again.
            }
        });
        return out;
    }

    /// @param kept    Answers as kept (each element's answer text).
    /// @param element An element below EventSource.
    /// @return The fixed value the user gave the element (no field or header read), or null.
    static String fixedValue(final Map<String, Object> kept, final String element) {
        final Answer answer = kept(kept).get(element);
        return answer != null && answer.field() == null && answer.header() == null
                ? answer.value()
                : null;
    }

    /// @param answers Each element's answer.
    /// @return Them as kept: each element's answer text.
    static Map<String, String> toKept(final Map<String, Answer> answers) {
        final Map<String, String> out = new LinkedHashMap<>();
        answers.forEach((element, answer) -> out.put(element, answer.text()));
        return out;
    }


    // --------------------------------------------------------------------------------


    /// Where one element's value comes from: a record field, else a header, else a value (the fallback, or the fixed
    /// value where nothing else is given).
    ///
    /// @param field  A record field, or null.
    /// @param header A stream meta header, or null.
    /// @param value  The fixed value or the fallback, or null.
    record Answer(String field, String header, String value) {

        /// Reads an answer as [#CHOICES_ARG] gives it: `field:<name>`, `meta:<Header>` or a value, joined with `|` in
        /// the order tried (a field before a header), a last plain value the fallback.
        ///
        /// @param text The answer.
        /// @return It read.
        /// @throws ToolRefusal where it can't be read.
        static Answer parse(final String text) {
            final String given = NullSafe.trim(text);
            if (given.isEmpty()) {
                throw new ToolRefusal("An EventSource answer is empty: give " + FIELD + "<name>, " + META
                                      + "<Header> or a value");
            }
            String field = null;
            String header = null;
            String value = null;
            final List<String> parts = List.of(given.split("\\" + OR, -1));
            for (int i = 0; i < parts.size(); i++) {
                final String part = parts.get(i).strip();
                if (part.startsWith(FIELD) && field == null && header == null) {
                    field = part.substring(FIELD.length()).strip();
                } else if (part.startsWith(META) && header == null) {
                    header = part.substring(META.length()).strip();
                } else if (part.startsWith(FIELD) || part.startsWith(META)) {
                    throw new ToolRefusal("EventSource answer '" + given + "': at most one field and then one "
                                          + "header, in that order, before any value");
                } else {
                    // The rest is the value, whatever it holds.
                    value = String.join(OR, parts.subList(i, parts.size())).strip();
                    break;
                }
            }
            if ("".equals(field) || "".equals(header) || "".equals(value)) {
                throw new ToolRefusal("EventSource answer '" + given + "': a field, header or value is empty");
            }
            if (header != null && header.contains("'")) {
                throw new ToolRefusal("EventSource answer '" + given + "': a header's name holds no quote");
            }
            return new Answer(field, header, value);
        }

        /// @return It as [#parse] reads it.
        String text() {
            final List<String> parts = new ArrayList<>();
            if (field != null) {
                parts.add(FIELD + field);
            }
            if (header != null) {
                parts.add(META + header);
            }
            if (value != null) {
                parts.add(value);
            }
            return String.join(OR, parts);
        }

        /// @return Where it comes from, in plain words, e.g. `record field 'host', else header 'Hostname'`.
        String said() {
            final List<String> parts = new ArrayList<>();
            if (field != null) {
                parts.add("record field '" + field + "'");
            }
            if (header != null) {
                parts.add("header '" + header + "'");
            }
            if (value != null) {
                parts.add("'" + value + "'");
            }
            return String.join(", else ", parts);
        }

        /// @return True where it reads a stream meta header.
        boolean readsHeader() {
            return header != null;
        }

        /// @param path The element's path below Event.
        /// @return The mapping's common entry writing it.
        Map<String, Object> entry(final String path) {
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("path", path);
            if (field != null) {
                entry.put("field", field);
                if (header != null) {
                    entry.put("meta_fallback", List.of(header));
                }
            } else if (header != null) {
                entry.put("meta", header);
            }
            if (field == null && header == null) {
                entry.put("value", value);
            } else if (value != null) {
                entry.put("default", value);
            }
            return entry;
        }
    }


    /// One row of the form.
    ///
    /// @param element    The element below EventSource.
    /// @param options    Its candidates, the proposal first.
    /// @param typedTitle The typed box's title.
    record Row(String element, List<Option> options, String typedTitle) {

    }


    /// One candidate of a row.
    ///
    /// @param label  As the form shows it.
    /// @param answer What it writes.
    record Option(String label, Answer answer) {

    }


    /// The rows to ask and what is settled without asking.
    ///
    /// @param rows        The rows, in the candidates' order.
    /// @param settled     The answers kept from before, or given now.
    /// @param fromRecords The elements one record field alone fills, each said with its field.
    record Plan(List<Row> rows, Map<String, Answer> settled, List<String> fromRecords) {

    }
}
