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
import stroom.ai.impl.tools.generation.DumpMode;
import stroom.ai.impl.tools.generation.FieldMapping;
import stroom.ai.impl.tools.sample.FieldNames;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.util.shared.NullSafe;

import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The EventSource values asked in one form at draft time (decided by the user 2026-12-11): each element below
/// EventSource that a single header or record field can mean, asked once, its row holding every candidate for it
/// (the record fields the draft writes at it, the stream meta headers the agent matched to it, the value the user
/// gave), and a row only where there is a real choice. The tool matches no header to an element: the agent proposes
/// that ([#HEADERS_ARG]), told how by [#MATCHING_HINT].
///
/// A required element's row asks its fallback too, the value written where its source is empty (decided by the user
/// 2026-12-13, in place of a fallback asked at the save from what stepping found): where the sample shows a record
/// field it reads isn't always filled, and always where it reads a header (parts can differ). A fixed value needs
/// none. The row's options pair the source with a fallback the tool can soundly propose ([#plan]), and the typed text
/// beside a source is its fallback; nothing is written without the user's choice.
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
                                + "so parts may differ. Where a box asks a fallback, what you type there goes with "
                                + "the record field or header chosen.";
    /// The option taking the typed value.
    static final String OTHER = "Another value (type it below)";
    /// The first option of a row offering only headers no element was matched to (at the save): the typed value, so
    /// a header is never taken unchosen.
    static final String NO_HEADER = "No header (type the value below)";
    /// The group System/Name row's option for a name per source type, typed.
    static final String EACH_SOURCE_TYPE = "A name for each source type (type them below)";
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
    // How a placeholder value starts: the draft's, until the user gives the value.
    private static final String PLACEHOLDER = "TODO";
    private static final int VALUES_SHOWN = 3;
    // A stream meta header's read, as a mapping keeps a `meta` entry.
    private static final Pattern HEADER_READ = Pattern.compile("stroom:meta\\('([^']+)'\\)");
    private static final int VALUE_CHARS = 30;
    // How an option the tool proposes ends.
    private static final String PROPOSED = " (proposed)";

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

    /// The EventSource elements the build's schema requires a value at, each with the row it is asked in: a required
    /// leaf (e.g. `System/Name`) in a row of its own; a required element none of whose children is required (e.g.
    /// `Device`, any one of whose values will do) in the row of its first candidate child (`Device/HostName`).
    ///
    /// @param schema The build's event-logging schema, or null where it can't be read.
    /// @return The required elements a row can ask, in the schema's order; none where there is no schema.
    static List<Required> required(final EventSchema schema) {
        if (schema == null) {
            return List.of();
        }
        final List<String> candidates = candidates(schema);
        final List<Required> out = new ArrayList<>();
        try {
            requiredBelow(schema, schema.resolve("EventSource").getLast().decl(), "", candidates, out);
        } catch (final IllegalArgumentException e) {
            // No EventSource in this schema.
        }
        return List.copyOf(out);
    }

    // The required elements below an element, added to out where a row can ask them.
    private static void requiredBelow(final EventSchema schema,
                                      final Element decl,
                                      final String at,
                                      final List<String> candidates,
                                      final List<Required> out) {
        for (final EventSchema.Child child : schema.children(decl)) {
            if (!child.required()) {
                continue;
            }
            final String path = at + child.name();
            if (schema.isLeaf(child.decl())) {
                if (candidates.contains(path)) {
                    out.add(new Required(path, path));
                }
                continue;
            }
            final int before = out.size();
            final boolean anyRequired = schema.children(child.decl()).stream().anyMatch(EventSchema.Child::required);
            if (anyRequired) {
                requiredBelow(schema, child.decl(), path + "/", candidates, out);
            }
            if (!anyRequired || out.size() == before) {
                candidates.stream()
                        .filter(candidate -> candidate.startsWith(path + "/"))
                        .findFirst()
                        .ifPresent(row -> out.add(new Required(path, row)));
            }
        }
    }

    /// @param value A mapping entry's value, or null.
    /// @return True where it is a placeholder the draft writes until the user gives the value (`TODO ...`).
    static boolean isPlaceholder(final Object value) {
        return value != null && String.valueOf(value).strip().startsWith(PLACEHOLDER);
    }

    /// @param mapping  A mapping, as JSON (its `common` entries and its rules' `fields` read).
    /// @param required The required elements ([#required]).
    /// @return Those the mapping leaves without a value (no common entry writing one, nor every rule) or writes a
    /// placeholder at, anywhere.
    static List<Required> unfilled(final Map<String, Object> mapping, final List<Required> required) {
        final List<Map<String, Object>> common = JsonValues.maps(mapping.get("common"));
        final List<Map<String, Object>> rules = JsonValues.maps(mapping.get("events"));
        final List<String> sharedAt = sharedAt(mapping);
        final List<Required> out = new ArrayList<>();
        for (final Required one : required) {
            if (sharedAt.stream().anyMatch(at -> writesAt(at, one.element())
                                                 || !one.isLeaf() && at.startsWith(one.element() + "/"))) {
                continue;
            }
            final List<Map<String, Object>> commonAt = at(common, one);
            boolean placeholder = commonAt.stream().anyMatch(EventSourceForm::holdsPlaceholder);
            boolean everyRule = !rules.isEmpty();
            for (final Map<String, Object> rule : rules) {
                final List<Map<String, Object>> ruleAt = at(JsonValues.maps(rule.get("fields")), one);
                placeholder = placeholder || ruleAt.stream().anyMatch(EventSourceForm::holdsPlaceholder);
                everyRule = everyRule && !ruleAt.isEmpty();
            }
            if (placeholder || commonAt.isEmpty() && !everyRule) {
                out.add(one);
            }
        }
        return List.copyOf(out);
    }

    // The shared templates called in an element's place (e.g. the site's own EventSource/Device), each where it
    // writes.
    private static List<String> sharedAt(final Map<String, Object> mapping) {
        return JsonValues.maps(mapping.get("shared")).stream()
                .map(shared -> element(JsonValues.text(shared.get("at"))))
                .filter(at -> !at.isEmpty())
                .toList();
    }

    // True where a shared call at `at` writes the element: called in its place, or in the place of an element above
    // it (EventSource, or the whole Event).
    private static boolean writesAt(final String at, final String element) {
        return "EventSource".equals(at) || "Event".equals(at) || at.equals(element) || element.startsWith(at + "/");
    }

    /// @param mapping A mapping, as JSON (its `shared` calls read).
    /// @param element An element below EventSource.
    /// @return The site's shared template that writes it (called in its place, or in the place of an element above
    /// it), said as `<template> (<href>)`; empty where none does. The generator writes nothing else there: a mapping
    /// entry below a shared call's element is a problem (it would be written twice).
    static Optional<String> writtenByTemplate(final Map<String, Object> mapping, final String element) {
        return JsonValues.maps(mapping.get("shared")).stream()
                .filter(shared -> {
                    final String at = element(JsonValues.text(shared.get("at")));
                    return !at.isEmpty() && writesAt(at, element);
                })
                .map(shared -> JsonValues.text(shared.get("template")) + " (" + JsonValues.text(shared.get("href"))
                               + ")")
                .findFirst();
    }

    /// @param mapping A mapping, as JSON (its `common` entries and its rules' `fields` read).
    /// @param element An element below EventSource.
    /// @return How the mapping writes the element, in plain words: its first common entry at it as an answer says
    /// it (`record field 'host'`, `'Prod'`), else `the mapping's own entry` (an xpath, say), else `its rules` where a
    /// rule writes it; empty where nothing writes it.
    static Optional<String> writtenAs(final Map<String, Object> mapping, final String element) {
        final Optional<Map<String, Object>> entry = JsonValues.maps(mapping.get("common")).stream()
                .filter(one -> element.equals(element(JsonValues.text(one.get("path")))))
                .findFirst();
        if (entry.isPresent()) {
            return Optional.of(asAnswer(entry.get()).map(Answer::said).orElse("the mapping's own entry"));
        }
        final boolean byRules = JsonValues.maps(mapping.get("events")).stream()
                .anyMatch(rule -> JsonValues.maps(rule.get("fields")).stream()
                        .anyMatch(one -> element.equals(element(JsonValues.text(one.get("path"))))));
        return byRules
                ? Optional.of("its rules")
                : Optional.empty();
    }

    /// @param mapping A mapping, as JSON.
    /// @param element An element below EventSource.
    /// @param answer  An answer.
    /// @return True where a common entry at the element writes just what the answer does.
    static boolean writes(final Map<String, Object> mapping, final String element, final Answer answer) {
        final Map<String, Object> wanted = normalised(answer.entry(EVENT_SOURCE + element));
        return JsonValues.maps(mapping.get("common")).stream()
                .filter(one -> element.equals(element(JsonValues.text(one.get("path")))))
                .anyMatch(one -> wanted.equals(normalised(one)));
    }

    // An entry as a parsed mapping keeps it (a header read written as its xpath, say), without its path.
    private static Map<String, Object> normalised(final Map<String, Object> entry) {
        Map<String, Object> out;
        try {
            out = new LinkedHashMap<>(FieldMapping.fromJson(entry).toJson(DumpMode.COMPACT));
        } catch (final RuntimeException e) {
            out = new LinkedHashMap<>(entry);
        }
        out.remove("path");
        return out;
    }

    // A common entry read as the answer that writes it: a field (with a header after it), a header, a value, a
    // fallback; empty for an entry written otherwise (an xpath of its own, a join, a transform).
    private static Optional<Answer> asAnswer(final Map<String, Object> entry) {
        final Set<String> keys = new LinkedHashSet<>(entry.keySet());
        keys.removeAll(Set.of("path", "field", "any_of", "meta", "meta_fallback", "value", "default"));
        // A header read is kept as its xpath.
        final Matcher headerRead = HEADER_READ.matcher(JsonValues.text(entry.get("xpath")).strip());
        final boolean readsHeader = headerRead.matches();
        if (readsHeader) {
            keys.remove("xpath");
        }
        if (!keys.isEmpty()) {
            return Optional.empty();
        }
        final List<String> anyOf = JsonValues.strings(entry.get("any_of"));
        // A field's name as the tools read it: white space normalised (FieldNames).
        final String field = FieldNames.normalise(anyOf.isEmpty()
                ? blankToNull(JsonValues.text(entry.get("field")))
                : anyOf.getFirst());
        final List<String> fallbackHeaders = JsonValues.strings(entry.get("meta_fallback"));
        final String header = blankToNull(field != null && !fallbackHeaders.isEmpty()
                ? fallbackHeaders.getFirst()
                : readsHeader
                        ? headerRead.group(1)
                        : JsonValues.text(entry.get("meta")));
        final String value = blankToNull(JsonValues.text(entry.get("value") != null
                ? entry.get("value")
                : entry.get("default")));
        if (field == null && header == null && value == null) {
            return Optional.empty();
        }
        return Optional.of(new Answer(field, header, value, anyOf.isEmpty()
                ? List.of()
                : anyOf.subList(1, anyOf.size())));
    }

    private static String blankToNull(final String text) {
        return NullSafe.isBlankString(text)
                ? null
                : text.strip();
    }

    /// @param mapping  A mapping, as JSON (e.g. a feed's common module's).
    /// @param required The required elements ([#required]).
    /// @return Those it writes a placeholder at.
    static List<Required> placeholders(final Map<String, Object> mapping, final List<Required> required) {
        final List<Map<String, Object>> entries = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        JsonValues.maps(mapping.get("events")).forEach(rule -> entries.addAll(JsonValues.maps(rule.get("fields"))));
        return required.stream()
                .filter(one -> at(entries, one).stream().anyMatch(EventSourceForm::holdsPlaceholder))
                .toList();
    }

    // The entries at a required element: at it, or below it for an element asked by one of its children.
    private static List<Map<String, Object>> at(final List<Map<String, Object>> entries, final Required one) {
        return entries.stream()
                .filter(entry -> {
                    final String element = element(JsonValues.text(entry.get("path")));
                    return element.equals(one.element()) || !one.isLeaf() && element.startsWith(one.element() + "/");
                })
                .toList();
    }

    private static boolean holdsPlaceholder(final Map<String, Object> entry) {
        return isPlaceholder(entry.get("value")) || isPlaceholder(entry.get("default"));
    }

    /// The row a save asks for a required element with no value ([#required]): as the draft's form asks it.
    ///
    /// @param element  The element below EventSource.
    /// @param proposed A value to propose (not the user's), or null.
    /// @return The row.
    static Row rowFor(final String element, final String proposed) {
        return row(element, List.of(), List.of(), List.of(), 0, null, proposed, null);
    }

    /// @param row      A row of the form.
    /// @param proposed A value to propose (not the user's), or null.
    /// @return The row with the value proposed first, where it has no option of its own (only the headers offered on
    /// it, if any); else the row as it is.
    static Row withProposal(final Row row, final String proposed) {
        if (NullSafe.isBlankString(proposed) || isPlaceholder(proposed) || row.options().stream()
                .anyMatch(option -> option.answer() != null && option.answer().header() == null)) {
            return row;
        }
        final List<Option> options = new ArrayList<>();
        options.add(new Option("'" + cut(proposed) + "'" + PROPOSED, new Answer(null, null, proposed.strip())));
        row.options().stream().filter(option -> !NO_HEADER.equals(option.label())).forEach(options::add);
        return new Row(row.element(), List.copyOf(options), row.typedTitle(), row.fallbackWhy());
    }

    /// The System/Name row of a build whose scope is a group of several source types: one name for the group, the
    /// feed's System Name proposed, or each source type's own, typed as `type=name, ...`.
    ///
    /// @param proposed    The feed's System Name, or null.
    /// @param sourceTypes The group's source types.
    /// @return The row.
    static Row groupNameRow(final String proposed, final List<String> sourceTypes) {
        final List<Option> options = new ArrayList<>();
        if (NullSafe.isNonBlankString(proposed) && !isPlaceholder(proposed)) {
            options.add(new Option("'" + cut(proposed) + "' (the feed's System Name)", new Answer(null, null,
                    proposed.strip())));
        }
        options.add(new Option(EACH_SOURCE_TYPE, null));
        return new Row(SYSTEM_NAME, List.copyOf(options), SYSTEM_NAME + ": another name, or each source type's: "
                                                          + String.join(", ", sourceTypes.stream()
                .map(type -> type + "=...")
                .toList()));
    }

    /// Gives each element's entries a fallback, the value written where their source gives none, where they have
    /// none: the common entries at it, and the rules'.
    ///
    /// @param mapping   A mapping, as JSON, changed in place.
    /// @param fallbacks Each element's fallback.
    /// @return True where an entry was given one.
    static boolean applyFallbacks(final Map<String, Object> mapping, final Map<String, String> fallbacks) {
        boolean changed = false;
        final List<Map<String, Object>> entries = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        JsonValues.maps(mapping.get("events")).forEach(rule -> entries.addAll(JsonValues.maps(rule.get("fields"))));
        for (final Map<String, Object> entry : entries) {
            final String fallback = fallbacks.get(element(JsonValues.text(entry.get("path"))));
            if (fallback != null && entry.get("value") == null && entry.get("default") == null) {
                entry.put("default", fallback);
                changed = true;
            }
        }
        return changed;
    }

    /// @param mapping A mapping, as JSON.
    /// @param element An element below EventSource.
    /// @return The default an entry at the element holds where no entry at it can take a fallback ([#applyFallbacks]
    /// leaves an entry with a value or a default as it is); empty where one can, or none is at it.
    static Optional<String> keptDefault(final Map<String, Object> mapping, final String element) {
        final List<Map<String, Object>> entries = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        JsonValues.maps(mapping.get("events")).forEach(rule -> entries.addAll(JsonValues.maps(rule.get("fields"))));
        final List<Map<String, Object>> at = entries.stream()
                .filter(entry -> element.equals(element(JsonValues.text(entry.get("path")))))
                .toList();
        if (at.stream().anyMatch(entry -> entry.get("value") == null && entry.get("default") == null)) {
            return Optional.empty();
        }
        return at.stream()
                .map(entry -> entry.get("default"))
                .filter(Objects::nonNull)
                .map(String::valueOf)
                .findFirst();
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

    /// The rows to ask, and what is settled without asking. An element the site's shared template writes is neither
    /// (its `shared` calls read, as [#unfilled] reads them). No fallback is asked.
    ///
    /// @param mapping    The draft's mapping (its `common` entries and `shared` calls read).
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
        return plan(mapping, candidates, headers, matched, given, kept, skipped, List.of(), List.of(),
                SampleFill.NONE);
    }

    /// The rows to ask, and what is settled without asking, as [#plan(Map, List, EventSourceHeaders.Headers, Map,
    /// Map, Map, Set)] works them out, with headers no element is matched to offered on every row asked (after its
    /// own options, a header never its proposal): the save's form where the draft's step was never finished, with
    /// no proposal of the agent's to match them (decided by the user 2026-12-12).
    ///
    /// A required element's row asks its fallback too (decided by the user 2026-12-13): where a record field it reads
    /// is empty in some sampled records (an element whose row would otherwise not be asked is asked then), and always
    /// where it reads a header, as parts can differ; for a required element any one of whose children will do
    /// (Device), in the row of its first child read from a source, a record counting as empty only where every source
    /// read below it is. Its options pair a source with the fallback proposed, first: another source of the row that
    /// is filled in every sampled record where that source is empty (`any_of`, or a field else a header), else the one
    /// value the source holds in every sampled record or part that holds it; else none is proposed, and the row asks
    /// plainly. Nothing is proposed from a field's name.
    ///
    /// @param mapping    The mapping (its `common` entries read).
    /// @param candidates The candidate elements ([#candidates]).
    /// @param headers    The sample parts' headers.
    /// @param matched    Each header matched to its element ([#matched]).
    /// @param given      Each element's value as the user gave it.
    /// @param kept       Each element's answer kept from before, or given now: settled.
    /// @param skipped    Elements never asked here.
    /// @param offered    The headers offered on every row asked; they make no row of their own.
    /// @param required   The required elements ([#required]): those whose rows ask a fallback.
    /// @param fill       What the sample's records hold in each record field ([SampleFill#NONE] where they can't be
    ///                   read: only a header's fallback is asked then).
    /// @return The plan.
    @SuppressWarnings("checkstyle:ParameterNumber")
    static Plan plan(final Map<String, Object> mapping,
                     final List<String> candidates,
                     final EventSourceHeaders.Headers headers,
                     final Map<String, String> matched,
                     final Map<String, String> given,
                     final Map<String, Answer> kept,
                     final Set<String> skipped,
                     final List<EventSourceHeaders.Header> offered,
                     final List<Required> required,
                     final SampleFill fill) {
        final List<Map<String, Object>> common = JsonValues.maps(mapping.get("common"));
        final boolean deviceMatched = matched.values().stream().anyMatch(element -> element.startsWith(DEVICE));
        final boolean deviceMapped = common.stream()
                .anyMatch(entry -> element(JsonValues.text(entry.get("path"))).startsWith(DEVICE))
                                     || kept.keySet().stream().anyMatch(element -> element.startsWith(DEVICE));
        final List<Row> rows = new ArrayList<>();
        final Map<String, Answer> settled = new LinkedHashMap<>();
        final List<String> fromRecords = new ArrayList<>();
        final List<String> sharedAt = sharedAt(mapping);
        // The required elements whose fallback a row asks already.
        final Set<String> fallbackAsked = new LinkedHashSet<>();
        for (final String element : candidates) {
            // Written by the site's shared template, which the generator can't override (an entry below a shared
            // call is written twice): never asked, nor an answer kept for it settled (decided by the user 2026-12-12).
            if (sharedAt.stream().anyMatch(at -> writesAt(at, element))) {
                continue;
            }
            if (kept.containsKey(element)) {
                settled.put(element, kept.get(element));
                continue;
            }
            if (skipped.contains(element)) {
                continue;
            }
            final List<List<String>> sources = sourcesAt(common, element);
            final List<EventSourceHeaders.Header> theirs = new ArrayList<>();
            matched.forEach((name, at) -> {
                if (at.equals(element)) {
                    headers.named(name).ifPresent(theirs::add);
                }
            });
            final String givenValue = NullSafe.trim(given.get(element));
            final String drafted = valueAt(common, element);
            final Fallback fallback = fallbackFor(element, required, fallbackAsked, common, sources, theirs,
                    headers.parts(), fill);
            final int count = sources.size() + theirs.size() + (NullSafe.isBlankString(givenValue)
                    ? 0
                    : 1);
            final boolean asked = count > 1
                                  || !theirs.isEmpty()
                                  || fallback != null
                                  || USERS_TO_GIVE.contains(element) && sources.isEmpty()
                                     && NullSafe.isBlankString(givenValue)
                                  || HOST_NAME.equals(element) && !deviceMapped && !deviceMatched;
            if (!asked) {
                if (sources.size() == 1) {
                    fromRecords.add(element + " from '" + String.join("', else '", sources.getFirst()) + "'");
                }
                continue;
            }
            if (fallback != null) {
                fallbackAsked.add(fallback.required());
            }
            rows.add(row(element, sources, theirs, offered, headers.parts(), givenValue, drafted, fallback));
        }
        return new Plan(List.copyOf(rows), settled, List.copyOf(fromRecords));
    }

    // The fallback a required element's row asks, with what it proposes; null where it asks none: not required (nor
    // below a required element any of whose children will do), asked in an earlier row, a fixed value, or every
    // sampled record filling each source read (a header is never sure).
    @SuppressWarnings("checkstyle:ParameterNumber")
    private static Fallback fallbackFor(final String element,
                                        final List<Required> required,
                                        final Set<String> asked,
                                        final List<Map<String, Object>> common,
                                        final List<List<String>> sources,
                                        final List<EventSourceHeaders.Header> theirs,
                                        final int parts,
                                        final SampleFill fill) {
        final Required one = required.stream()
                .filter(each -> each.element().equals(element)
                                || !each.isLeaf() && element.startsWith(each.element() + "/"))
                .findFirst()
                .orElse(null);
        if (one == null || asked.contains(one.element()) || sources.isEmpty() && theirs.isEmpty()) {
            return null;
        }
        // For an element any one of whose children will do, the sources read at its other children fill it too.
        final List<String> others = new ArrayList<>();
        if (!one.isLeaf()) {
            common.forEach(entry -> {
                final String at = element(JsonValues.text(entry.get("path")));
                if (at.startsWith(one.element() + "/") && !at.equals(element)) {
                    others.addAll(inputs(entry));
                }
            });
        }
        final Optional<List<String>> otherValues = valuesOf(fill, others);
        if (!others.isEmpty() && otherValues.isEmpty()) {
            // Can't be told: only a header's fallback is asked.
            return theirs.isEmpty()
                    ? null
                    : headerFallback(one, theirs, parts);
        }
        final List<Option> proposals = new ArrayList<>();
        String why = null;
        for (final List<String> source : sources) {
            final Optional<List<String>> values = valuesOf(fill, source);
            if (values.isEmpty()) {
                continue;
            }
            final List<Integer> empty = new ArrayList<>();
            for (int n = 0; n < values.get().size(); n++) {
                if (values.get().get(n) == null && (others.isEmpty() || otherValues.get().get(n) == null)) {
                    empty.add(n);
                }
            }
            if (empty.isEmpty()) {
                continue;
            }
            if (why == null) {
                why = quotedFields(source) + (source.size() == 1
                        ? " is"
                        : " are") + " empty in " + empty.size() + " of " + values.get().size() + " sampled records";
            }
            proposalFor(source, empty, values.get(), sources, theirs, parts, fill).ifPresent(proposals::add);
        }
        if (why == null) {
            return theirs.isEmpty()
                    ? null
                    : headerFallback(one, theirs, parts);
        }
        theirs.forEach(header -> sameValue(header).ifPresent(proposals::add));
        return new Fallback(one.element(), why, proposals);
    }

    // The fallback of a row whose record fields are always filled, or can't be told, but that reads a header.
    private static Fallback headerFallback(final Required one,
                                           final List<EventSourceHeaders.Header> theirs,
                                           final int parts) {
        final String why = theirs.stream()
                .filter(header -> header.parts() < parts)
                .findFirst()
                .map(header -> "'" + header.name() + "' is missing from " + (parts - header.parts()) + " of " + parts
                               + " parts")
                .orElse("a header can be missing from a part");
        final List<Option> proposals = new ArrayList<>();
        theirs.forEach(header -> sameValue(header).ifPresent(proposals::add));
        return new Fallback(one.element(), why, proposals);
    }

    // The fallback proposed for a source empty in the records given: another source of the row filled in every one
    // of them (a header carried by every part fills every record), else the one value the source holds in every
    // record that holds one (two at least); empty where neither is found.
    @SuppressWarnings("checkstyle:ParameterNumber")
    private static Optional<Option> proposalFor(final List<String> source,
                                                final List<Integer> empty,
                                                final List<String> values,
                                                final List<List<String>> sources,
                                                final List<EventSourceHeaders.Header> theirs,
                                                final int parts,
                                                final SampleFill fill) {
        final String label = sourceLabel(source);
        for (final List<String> other : sources) {
            if (other.equals(source)) {
                continue;
            }
            final Optional<List<String>> otherValues = valuesOf(fill, other);
            if (otherValues.isPresent() && otherValues.get().size() == values.size()
                && empty.stream().allMatch(n -> otherValues.get().get(n) != null)) {
                final List<String> rest = new ArrayList<>(source.subList(1, source.size()));
                other.stream().filter(field -> !source.contains(field)).forEach(rest::add);
                return Optional.of(new Option(label + ", else " + sourceLabel(other).toLowerCase(Locale.ROOT)
                                              + PROPOSED, new Answer(source.getFirst(), null, null, rest)));
            }
        }
        // A field, else a header every part carries: the option offered already.
        if (theirs.stream().anyMatch(header -> header.parts() == parts)) {
            return Optional.empty();
        }
        final Set<String> held = new LinkedHashSet<>();
        int holding = 0;
        for (final String value : values) {
            if (value != null) {
                held.add(value);
                holding++;
            }
        }
        if (held.size() != 1 || holding < 2) {
            return Optional.empty();
        }
        final String value = held.iterator().next();
        return Optional.of(new Option(label + ", else '" + cut(value) + "'" + PROPOSED, new Answer(source.getFirst(),
                null, value, source.subList(1, source.size()))));
    }

    // A header holding the same value in every part that carries it (two at least), proposed as its own fallback.
    private static Optional<Option> sameValue(final EventSourceHeaders.Header header) {
        if (header.values().size() != 1 || header.parts() < 2) {
            return Optional.empty();
        }
        final String value = header.values().keySet().iterator().next();
        return Optional.of(new Option("Header '" + header.name() + "', else '" + cut(value) + "'" + PROPOSED,
                new Answer(null, header.name(), value)));
    }

    // Each sampled record's first value of the fields, null where none holds one; empty where any can't be told, and
    // for no field.
    private static Optional<List<String>> valuesOf(final SampleFill fill, final List<String> fields) {
        if (fields.isEmpty()) {
            return Optional.empty();
        }
        List<String> out = null;
        for (final String field : fields) {
            final Optional<List<String>> values = fill.values(field);
            if (values.isEmpty() || out != null && values.get().size() != out.size()) {
                return Optional.empty();
            }
            if (out == null) {
                out = new ArrayList<>(values.get());
            } else {
                for (int n = 0; n < out.size(); n++) {
                    if (out.get(n) == null) {
                        out.set(n, values.get().get(n));
                    }
                }
            }
        }
        return Optional.of(out);
    }

    // A row's options, the proposal first: the fallbacks proposed, a record field (or the fields tried in turn) else
    // the header, each alone, the user's value, the draft's own value (not the user's), the headers offered (after
    // the typed value where the row has no option of its own), then another value.
    @SuppressWarnings("checkstyle:ParameterNumber")
    private static Row row(final String element,
                           final List<List<String>> sources,
                           final List<EventSourceHeaders.Header> theirs,
                           final List<EventSourceHeaders.Header> offered,
                           final int parts,
                           final String givenValue,
                           final String drafted,
                           final Fallback asked) {
        final String fallback = NullSafe.isBlankString(givenValue)
                ? null
                : givenValue;
        final List<Option> options = new ArrayList<>();
        if (asked != null) {
            options.addAll(asked.proposals());
        }
        boolean lacking = false;
        if (!sources.isEmpty() && !theirs.isEmpty()) {
            for (final List<String> source : sources) {
                final EventSourceHeaders.Header header = theirs.getFirst();
                final boolean lacks = header.parts() < parts;
                options.add(new Option(sourceLabel(source) + ", else header '" + header.name() + "'"
                                       + elseValue(lacks, fallback), new Answer(source.getFirst(), header.name(),
                        lacks
                                ? fallback
                                : null, source.subList(1, source.size()))));
            }
        }
        for (final List<String> source : sources) {
            options.add(new Option(sourceLabel(source), new Answer(source.getFirst(), null, null,
                    source.subList(1, source.size()))));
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
            options.add(new Option("'" + cut(drafted) + "'" + PROPOSED, new Answer(null, null, drafted.strip())));
        }
        final boolean ownOptions = !options.isEmpty();
        for (final EventSourceHeaders.Header header : offered) {
            if (theirs.contains(header)) {
                continue;
            }
            if (options.isEmpty()) {
                options.add(new Option(NO_HEADER, null));
            }
            final boolean lacks = header.parts() < parts;
            lacking = lacking || lacks;
            options.add(new Option("Header '" + header.name() + "': " + shown(header, parts) + elseValue(lacks,
                    fallback), new Answer(null, header.name(), lacks
                    ? fallback
                    : null)));
        }
        final String typedTitle = element + (asked != null
                ? ": a fallback where the chosen source is empty (" + asked.why() + "), or another value"
                : lacking
                        ? ": another value, or the value for parts without the header"
                        : HOST_NAME.equals(element) && !ownOptions
                                ? ": the host name of the device where the events happen"
                                : ": another value");
        return new Row(element, distinct(options), typedTitle, asked == null
                ? null
                : asked.why());
    }

    // A source's option, e.g. `Record field 'a'` or `Record field 'a', else record field 'b'`.
    private static String sourceLabel(final List<String> source) {
        return "Record field '" + String.join("', else record field '", source) + "'";
    }

    // The fields, quoted, e.g. `'a'` or `'a' and 'b'`.
    private static String quotedFields(final List<String> fields) {
        return "'" + String.join("' and '", fields) + "'";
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

    // The sources the mapping's common entries read at the element: each entry's record field, or the fields its
    // any_of tries in turn.
    private static List<List<String>> sourcesAt(final List<Map<String, Object>> common, final String element) {
        return common.stream()
                .filter(entry -> element.equals(element(JsonValues.text(entry.get("path")))))
                .map(EventSourceForm::inputs)
                .filter(inputs -> !inputs.isEmpty())
                .distinct()
                .toList();
    }

    // The record fields an entry reads: its field, or its any_of's, each named as the tools read it (FieldNames).
    private static List<String> inputs(final Map<String, Object> entry) {
        final String field = FieldNames.normalise(JsonValues.text(entry.get("field")));
        if (!field.isEmpty()) {
            return List.of(field);
        }
        return JsonValues.strings(entry.get("any_of")).stream().filter(each -> !each.isBlank())
                .map(FieldNames::normalise).toList();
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
    /// @return The answer: the option's, with the typed text its fallback (in place of one proposed) where it reads a
    /// header, or a record field in a row asking a fallback; else the typed text the value; null where the user chose
    /// another value and typed none.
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
        if (text.isEmpty() || option.answer() == null) {
            return text.isEmpty()
                    ? option.answer()
                    : new Answer(null, null, text);
        }
        final Answer source = option.answer();
        return source.header() != null || row.asksFallback() && source.field() != null
                ? new Answer(source.field(), source.header(), text, source.orFields())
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
            // A rule's placeholder at the element (e.g. a variant's System/Name) gives way to the answer too.
            for (final Map<String, Object> rule : JsonValues.maps(mapping.get("events"))) {
                final List<Map<String, Object>> fields = new ArrayList<>(JsonValues.maps(rule.get("fields")));
                if (fields.removeIf(field -> element.equals(element(JsonValues.text(field.get("path"))))
                                             && holdsPlaceholder(field))) {
                    rule.put("fields", fields);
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
                    : String.join(" or ", labels)) + fallbackAsk(row));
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

    // What a row asking a fallback says of it in the chat note: why, the proposal's answer, and how to give one.
    private static String fallbackAsk(final Row row) {
        if (!row.asksFallback()) {
            return "";
        }
        final Optional<Answer> proposed = row.options().stream()
                .filter(option -> option.label().endsWith(PROPOSED) && option.answer() != null
                                  && (option.answer().field() != null || option.answer().header() != null))
                .map(Option::answer)
                .findFirst();
        final Optional<Answer> source = row.options().stream()
                .map(Option::answer)
                .filter(answer -> answer != null && (answer.field() != null || answer.header() != null))
                .findFirst()
                .map(answer -> new Answer(answer.field(), answer.header(), null));
        return " (a fallback is asked, as " + row.fallbackWhy() + ": " + proposed
                .map(answer -> "\"" + answer.text() + "\" takes the proposal, or give ")
                .orElse("give ") + source.map(answer -> "\"" + answer.text() + OR + "<fallback>\"")
                .orElse("the source, then " + OR + "<fallback>") + ")";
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


    /// Where one element's value comes from: a record field (else the fields after it, in turn), else a header, else
    /// a value (the fallback, or the fixed value where nothing else is given).
    ///
    /// @param field    A record field, or null.
    /// @param header   A stream meta header, or null.
    /// @param value    The fixed value or the fallback, or null.
    /// @param orFields The record fields tried in turn after the field where it is empty (written as `any_of`); none
    ///                 without a field.
    record Answer(String field, String header, String value, List<String> orFields) {

        /// @param field    A record field, or null.
        /// @param header   A stream meta header, or null.
        /// @param value    The fixed value or the fallback, or null.
        /// @param orFields The record fields tried after the field, or null for none.
        Answer {
            // Record fields named as the tools read them: white space normalised (FieldNames).
            field = FieldNames.normalise(field);
            orFields = NullSafe.list(orFields).stream().map(FieldNames::normalise).toList();
        }

        /// One record field at most.
        ///
        /// @param field  A record field, or null.
        /// @param header A stream meta header, or null.
        /// @param value  The fixed value or the fallback, or null.
        Answer(final String field, final String header, final String value) {
            this(field, header, value, List.of());
        }

        /// Reads an answer as [#CHOICES_ARG] gives it: `field:<name>` (more than one tried in turn),
        /// `meta:<Header>` or a value, joined with `|` in the order tried (fields before a header), a last plain value
        /// the fallback. A name may be quoted (`field:"a|b"`, `meta:"x"`), so it can hold `|` (decided by the user
        /// 2026-12-13): inside the quotes `\"` is a quote and `\\` a backslash, and nothing else is special. An
        /// unquoted part is read without the white space at its ends; a field's name is then normalised as the tools
        /// name a record's fields ([FieldNames]).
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
            final List<String> orFields = new ArrayList<>();
            String header = null;
            String value = null;
            int at = 0;
            while (at <= given.length()) {
                final Part part = Part.read(given, at);
                final String read = part.text();
                if (read.startsWith(FIELD) && field == null && header == null) {
                    field = part.name(FIELD.length());
                } else if (read.startsWith(FIELD) && header == null) {
                    orFields.add(part.name(FIELD.length()));
                } else if (read.startsWith(META) && header == null) {
                    header = part.name(META.length());
                } else if (read.startsWith(FIELD) || read.startsWith(META)) {
                    throw new ToolRefusal("EventSource answer '" + given + "': fields and then one header, in that "
                                          + "order, before any value");
                } else {
                    // The rest is the value, whatever it holds.
                    value = given.substring(at).strip();
                    break;
                }
                at = part.end() + 1;
            }
            if ("".equals(field) || orFields.contains("") || "".equals(header) || "".equals(value)) {
                throw new ToolRefusal("EventSource answer '" + given + "': a field, header or value is empty");
            }
            if (header != null && header.contains("'")) {
                throw new ToolRefusal("EventSource answer '" + given + "': a header's name holds no quote");
            }
            return new Answer(field, header, value, orFields);
        }

        /// @return It as [#parse] reads it, a name that needs it quoted.
        String text() {
            final List<String> parts = new ArrayList<>();
            if (field != null) {
                parts.add(FIELD + Part.quoted(field));
            }
            orFields.forEach(each -> parts.add(FIELD + Part.quoted(each)));
            if (header != null) {
                parts.add(META + Part.quoted(header));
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
            orFields.forEach(each -> parts.add("record field '" + each + "'"));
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

        /// @return The value written where its record fields and header are empty, or null where it reads none (a
        /// fixed value is no fallback) or has none.
        String fallback() {
            return field != null || header != null
                    ? value
                    : null;
        }

        /// @return It without its fallback: what it reads alone.
        Answer withoutFallback() {
            return fallback() == null
                    ? this
                    : new Answer(field, header, null, orFields);
        }

        /// @param path The element's path below Event.
        /// @return The mapping's common entry writing it.
        Map<String, Object> entry(final String path) {
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("path", path);
            if (field != null) {
                if (orFields.isEmpty()) {
                    entry.put("field", field);
                } else {
                    final List<String> anyOf = new ArrayList<>(List.of(field));
                    anyOf.addAll(orFields);
                    entry.put("any_of", anyOf);
                }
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
    /// @param element     The element below EventSource.
    /// @param options     Its candidates, the proposal first.
    /// @param typedTitle  The typed box's title.
    /// @param fallbackWhy Why the row asks a fallback with its source (e.g. `'host' is empty in 1 of 3 sampled
    ///                    records`), the typed text beside a record field its fallback; null where it asks none.
    record Row(String element, List<Option> options, String typedTitle, String fallbackWhy) {

        /// A row asking no fallback.
        ///
        /// @param element    The element below EventSource.
        /// @param options    Its candidates, the proposal first.
        /// @param typedTitle The typed box's title.
        Row(final String element, final List<Option> options, final String typedTitle) {
            this(element, options, typedTitle, null);
        }

        /// @return True where it asks a fallback with its source.
        boolean asksFallback() {
            return fallbackWhy != null;
        }
    }


    /// One candidate of a row.
    ///
    /// @param label  As the form shows it.
    /// @param answer What it writes.
    record Option(String label, Answer answer) {

    }


    /// An EventSource element the schema requires a value at.
    ///
    /// @param element The element below EventSource, e.g. `System/Name` or `Device`.
    /// @param row     The element its row asks: itself, or for an element any one of whose children will do, its
    ///                first candidate child.
    record Required(String element, String row) {

        /// @return True where it is asked in its own row (a leaf).
        boolean isLeaf() {
            return element.equals(row);
        }
    }


    /// The rows to ask and what is settled without asking.
    ///
    /// @param rows        The rows, in the candidates' order.
    /// @param settled     The answers kept from before, or given now.
    /// @param fromRecords The elements one record field alone fills, each said with its field.
    record Plan(List<Row> rows, Map<String, Answer> settled, List<String> fromRecords) {

    }


    /// What the draft's sample records hold in each record field, as the mapping reads them.
    @FunctionalInterface
    interface SampleFill {

        /// No sample read: no record field's fill can be told.
        SampleFill NONE = field -> Optional.empty();

        /// @param field A record field.
        /// @return Each sampled record's value of it, in the same order for every field, null where it has none;
        /// empty where it can't be told.
        Optional<List<String>> values(String field);
    }


    // The fallback a row asks: for which required element, why, and the options proposing one.
    private record Fallback(String required, String why, List<Option> proposals) {

    }


    // One part of an answer in the chat syntax, from where it starts to the `|` after it (or the end): a field's or
    // header's name quoted where it holds `|` (`field:"a|b"`).
    private record Part(String given, int start, int end, String quotedName) {

        private static final char QUOTE = '"';
        private static final char ESCAPE = '\\';

        // The part starting at `at`: a quoted name read to its closing quote, anything else to the next `|`.
        static Part read(final String given, final int at) {
            final String rest = given.substring(Math.min(at, given.length()));
            final String lead = rest.stripLeading();
            final int from = at + rest.length() - lead.length();
            for (final String prefix : List.of(FIELD, META)) {
                if (lead.startsWith(prefix) && lead.substring(prefix.length()).stripLeading().indexOf(QUOTE) == 0) {
                    final int open = given.indexOf(QUOTE, from + prefix.length());
                    final StringBuilder name = new StringBuilder();
                    int i = open + 1;
                    while (i < given.length() && given.charAt(i) != QUOTE) {
                        if (given.charAt(i) == ESCAPE && i + 1 < given.length()
                            && (given.charAt(i + 1) == QUOTE || given.charAt(i + 1) == ESCAPE)) {
                            i++;
                        }
                        name.append(given.charAt(i));
                        i++;
                    }
                    if (i >= given.length()) {
                        throw new ToolRefusal("EventSource answer '" + given + "': a quoted name has no closing "
                                              + "quote");
                    }
                    final int bar = given.indexOf(OR, i + 1);
                    final int end = bar < 0
                            ? given.length()
                            : bar;
                    if (!given.substring(i + 1, end).isBlank()) {
                        throw new ToolRefusal("EventSource answer '" + given + "': nothing but | after a quoted "
                                              + "name");
                    }
                    return new Part(given, from, end, name.toString());
                }
            }
            final int bar = given.indexOf(OR, from);
            return new Part(given, from, bar < 0
                    ? given.length()
                    : bar, null);
        }

        // The part's text, up to the `|` after it, without the white space at its ends.
        String text() {
            return given.substring(start, end).strip();
        }

        // The name after the prefix: the quoted one as given, else the text after the prefix without the white space
        // at its ends.
        String name(final int prefix) {
            return quotedName != null
                    ? quotedName
                    : text().substring(prefix).strip();
        }

        // A name as the chat syntax gives it: quoted (its quotes and backslashes escaped) where it holds `|`, a quote
        // or a backslash, or white space at its ends, or starts with a quote.
        static String quoted(final String name) {
            if (name.indexOf('|') < 0 && name.indexOf(QUOTE) < 0 && name.indexOf(ESCAPE) < 0
                && name.equals(name.strip())) {
                return name;
            }
            return QUOTE + name.replace("\\", "\\\\").replace("\"", "\\\"") + QUOTE;
        }
    }
}
