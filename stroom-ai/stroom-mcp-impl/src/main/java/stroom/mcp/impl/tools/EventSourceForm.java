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

import stroom.ai.impl.tools.FormPlaceholders;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.generation.DumpMode;
import stroom.ai.impl.tools.generation.FieldMapping;
import stroom.ai.impl.tools.sample.FieldNames;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.util.shared.NullSafe;

import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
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
import java.util.stream.Collectors;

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
    /// The agent's suggested values for the required elements the data can't fill (decided by the user 2026-12-14).
    static final String PROPOSALS_ARG = "event_source_proposals";
    /// The end of each group's form's message ([#intro(String)]): a suggested value said to be a guess, with no
    /// "assistant" named (decided by the user 2026-12-17, seen in chat 234).
    static final String INTRO = "comes from. The first option of each is proposed; choose another, or type one. A "
                                + "suggested value is a guess, not read from the data. A header is read from each "
                                + "part's metadata, so parts may differ.";
    /// The option taking the typed value.
    static final String OTHER = "Another value";
    /// The option of a group's System/Name naming each of its source types, in a form of its own after the System
    /// form ([#NAMES_EACH_INTRO], decided by the user 2026-12-16).
    static final String EACH_SOURCE_TYPE = "A name for each source type";
    /// The form of each source type's System/Name, as its title and a form put aside name it.
    static final String NAMES_EACH = "System/Name for each source type";
    /// The message of the form of each source type's System/Name: its own wording, not its title's (decided by the
    /// user 2026-12-17).
    static final String NAMES_EACH_INTRO = "What should each source type's events give as the name of their system, "
                                           + "in EventSource/System/Name? Choose the suggested name, or type another.";
    // How a source type's System/Name question's element starts.
    private static final String PER_TYPE = "System/Name for ";
    /// The optional values' form's title.
    static final String OPTIONAL_FORM_TITLE = "EventSource optional values";
    /// The optional values' form's message, in words of its own (decided by the user 2026-12-17).
    static final String OPTIONAL_INTRO = "Should the events also carry the EventSource values in the table above?";
    /// Its option keeping them all to be changed, typed.
    static final String CHANGE_SOME = "Change some";
    /// Its option leaving them all out.
    static final String LEAVE_ALL = "Leave them all out";
    /// An optional value's fallback question's option writing nothing where its source is missing (decided by the
    /// user 2026-12-17, seen in chat 238): the element left out there, as before.
    static final String NO_FALLBACK = "No value where it is missing";
    /// An optional value's fallback question's option taking a value typed for where its source is missing.
    static final String TYPE_FALLBACK = "Type a value for where it is missing";
    /// The typed box's title of an optional value's fallback question.
    static final String FALLBACK_TYPED_TITLE = "Value where it is missing";
    /// Its typed box's title.
    static final String CHANGE_TITLE = "Type what to change";
    /// The title of a typed box for a source type's own System/Name.
    static final String ANOTHER_NAME = "Type another name";
    /// How an answer's sources are joined, tried in order.
    static final String OR = "|";
    static final String FIELD = "field:";
    static final String META = "meta:";
    /// How an answer's standardised values start, kept before its sources: `written:{"<variant>": "<value>"}|`
    /// (decided by the user 2026-12-17, [EventSourceStandard]).
    static final String WRITTEN = "written:";

    static final String SYSTEM_NAME = "System/Name";
    static final String ENVIRONMENT = "System/Environment";
    static final String GENERATOR = "Generator";
    static final String HOST_NAME = "Device/HostName";
    private static final String EVENT_SOURCE = "EventSource/";
    private static final String DEVICE = "Device/";
    // The row of Device, any one of whose children will do.
    private static final String DEVICE_ROW = "Device";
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
    private static final String SAMPLED_RECORDS = " sampled records";
    // A stream meta header's read, as a mapping keeps a `meta` entry.
    private static final Pattern HEADER_READ = Pattern.compile("stroom:meta\\('([^']+)'\\)");
    // The most of a value an option shows: whole for any real value, as the paged forms' options wrap (the user,
    // 2026-12-14: options must not truncate).
    private static final int VALUE_CHARS = 120;
    // The most of a value an option's label shows.
    private static final int LABEL_VALUE_CHARS = 40;
    // How an option the tool proposes ends.
    private static final String PROPOSED = " (proposed)";
    // More than this share of the sample filled makes a set's child a question of its own.
    private static final double HALF = 0.5;
    // The most questions of a set's children.
    private static final int MOST_PER_SET = 3;
    // How a typed box's title says it takes the value for parts lacking a header.
    private static final String LACKING = " for parts without the header";
    // A typed box's title's fallback, for where the source chosen is empty.
    private static final String EMPTY_SOURCE = " for where the chosen source is empty";
    // What a value is called in a typed box's title where the element has no word of its own.
    private static final String VALUE = "value";
    // How an option the agent suggests, not from the data, ends.
    private static final String SUGGESTED = " (suggested)";
    // How a source type's own value, as its records write it, ends in the form of each source type's System/Name.
    private static final String AS_WRITTEN = " (as the records write it)";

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
    /// `Device`, any one of whose values will do) in the row of its first candidate child (`Device/HostName`), its
    /// candidate leaf children (`Device/HostName`, `Device/IPAddress`, ...) the values that fill it: never one deeper
    /// (`Device/Location/Site`), which says where the device is, not which it is (decided by the user 2026-12-16).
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
                    out.add(new Required(path, path, List.of()));
                }
                continue;
            }
            final int before = out.size();
            final boolean anyRequired = schema.children(child.decl()).stream().anyMatch(EventSchema.Child::required);
            if (anyRequired) {
                requiredBelow(schema, child.decl(), path + "/", candidates, out);
            }
            if (!anyRequired || out.size() == before) {
                final List<String> children = candidates.stream()
                        .filter(candidate -> candidate.startsWith(path + "/")
                                             && candidate.indexOf('/', path.length() + 1) < 0)
                        .toList();
                if (!children.isEmpty()) {
                    out.add(new Required(path, children.getFirst(), children));
                }
            }
        }
    }

    /// @param value A mapping entry's value, or null.
    /// @return True where it is a placeholder the draft writes until the user gives the value (`TODO ...`).
    static boolean isPlaceholder(final Object value) {
        return value != null && String.valueOf(value).strip().startsWith(PLACEHOLDER);
    }

    /// @param answer An answer, or null.
    /// @param value  A value.
    /// @return True where the answer writes just the value: a fixed value, read from no field or header.
    static boolean isValue(final Answer answer, final String value) {
        return answer != null && answer.field() == null && answer.header() == null
               && NullSafe.trim(value).equals(answer.value());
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
            if (sharedAt.stream().anyMatch(at -> writesAt(at, one.element()) || isChild(one, at))) {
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
        // Variants written as one value, every other value as read (keep_unmapped).
        final Map<String, String> written = new LinkedHashMap<>();
        if (Boolean.TRUE.equals(entry.get("keep_unmapped"))) {
            JsonValues.mapOrEmpty(entry.get("map")).forEach((variant, value) -> written.put(variant,
                    JsonValues.text(value)));
            keys.removeAll(Set.of("map", "keep_unmapped"));
        }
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
                : anyOf.subList(1, anyOf.size()), written));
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
                    return element.equals(one.element()) || isChild(one, element);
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
        return row(element, List.of(), List.of(), List.of(), 0, null, proposed, null, false, SampleFill.NONE);
    }

    /// The row a save asks for a required element with no value: as [#rowFor(String, String)]; for a set at least one
    /// of whose children will do (Device), the set's own question ([#setRow]).
    ///
    /// @param one        The required element.
    /// @param candidates The candidate elements ([#candidates]).
    /// @param proposed   A value to propose (not the user's), or null.
    /// @return The row.
    static Row rowFor(final Required one, final List<String> candidates, final String proposed) {
        if (one.isLeaf()) {
            return rowFor(one.row(), proposed);
        }
        final List<Option> options = NullSafe.isBlankString(proposed) || isPlaceholder(proposed)
                ? List.of()
                : List.of(new Option("'" + cut(proposed) + "'" + PROPOSED, new Answer(null, null, proposed.strip()))
                        .at(one.row(), true));
        return setRow(one, candidates, options, false);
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
        row.options().stream().filter(option -> !OTHER.equals(option.label())).forEach(options::add);
        return row.withOptions(options);
    }

    /// The System/Name row of a build whose scope is a group of several source types: one name, the feed's System Name
    /// proposed; [#EACH_SOURCE_TYPE] is offered with it when it is asked ([#withEachSourceType]), each source type's
    /// own then asked in a form of its own ([#typeRows]).
    ///
    /// @param proposed    The feed's System Name, or null.
    /// @param sourceTypes The group's source types.
    /// @return The row.
    static Row groupNameRow(final String proposed, final List<String> sourceTypes) {
        return groupNameRow(null, proposed, sourceTypes);
    }

    /// As [#groupNameRow(String, List)], the name the draft was given (the agent's) first, as suggested (decided by the
    /// user 2026-12-14): the form's default, unless the agent suggested each source type's own name.
    ///
    /// @param drafted     The row the plan asks System/Name in ([#plan]), whose suggested name is offered first, or
    ///                    null.
    /// @param proposed    The feed's System Name, or null.
    /// @param sourceTypes The group's source types.
    /// @return The row.
    static Row groupNameRow(final Row drafted, final String proposed, final List<String> sourceTypes) {
        final List<Option> options = new ArrayList<>();
        if (drafted != null) {
            drafted.options().stream().filter(option -> option.suggested() && option.value() != null)
                    .forEach(options::add);
        }
        if (NullSafe.isNonBlankString(proposed) && !isPlaceholder(proposed)
            && options.stream().noneMatch(option -> proposed.strip().equals(option.value()))) {
            options.add(new Option("'" + cut(proposed) + "' (the feed's System Name)", new Answer(null, null,
                    proposed.strip())));
        }
        return new Row(SYSTEM_NAME, List.copyOf(options), "Type the group's name");
    }

    /// A group's System/Name row as the System form asks it (decided by the user 2026-12-16): [#EACH_SOURCE_TYPE]
    /// first, the default, where the agent suggested each source type's own name; else after the row's names and
    /// before another value, which comes first where the row has no name to offer, so a name for each is never the
    /// default unsuggested. Its note says what the next form names each source type ([#eachNote]).
    ///
    /// @param row      The group's System/Name row, its options final.
    /// @param typeRows The rows of each source type's System/Name ([#typeRows]), in the group's order.
    /// @return The row with the option.
    static Row withEachSourceType(final Row row, final List<Row> typeRows) {
        final List<Option> options = new ArrayList<>(row.options().stream()
                .filter(option -> !EACH_SOURCE_TYPE.equals(option.label()) && !OTHER.equals(option.label()))
                .toList());
        final Option each = new Option(EACH_SOURCE_TYPE, null, null, eachNote(typeRows), false);
        if (eachSuggested(typeRows)) {
            options.addFirst(each);
        } else if (options.stream().anyMatch(option -> option.answer() != null)) {
            options.add(each);
        } else {
            options.add(new Option(OTHER, null));
            options.add(each);
        }
        return row.withOptions(options);
    }

    // The note of [#EACH_SOURCE_TYPE] (decided by the user 2026-12-16, seen in chat 225): each source type's suggested
    // name, in the group's order (`db → 'Acme DB', web → (typed in the next form)`); with none suggested, the source
    // types the next form names. Where the next form offers the records' own names, the note says so (seen in chat
    // 229).
    private static String eachNote(final List<Row> typeRows) {
        final List<String> types = typeRows.stream().map(EventSourceForm::typeOf).toList();
        final boolean anySuggested = typeRows.stream()
                .anyMatch(typeRow -> suggestedName(typeRow).isPresent());
        if (!anySuggested) {
            return "Name each of " + joinedWithAnd(types) + " in the next form" + (typeRows.stream()
                    .allMatch(EventSourceForm::offersWritten)
                    ? ", the records' own names offered."
                    : ".");
        }
        return typeRows.stream()
                .map(typeRow -> typeOf(typeRow) + " → " + suggestedName(typeRow)
                        .map(name -> "'" + cut(name) + "'")
                        .orElse(offersWritten(typeRow)
                                ? "(the records' own name offered in the next form)"
                                : "(typed in the next form)"))
                .collect(Collectors.joining(", "));
    }

    // Whether a source type's System/Name row offers its value as the records write it.
    private static boolean offersWritten(final Row typeRow) {
        return typeRow.options().stream().anyMatch(option -> option.label().endsWith(AS_WRITTEN));
    }

    // The name the agent suggested in a source type's System/Name row, if any.
    private static Optional<String> suggestedName(final Row typeRow) {
        return typeRow.options().stream()
                .filter(option -> option.suggested() && option.value() != null)
                .map(Option::value)
                .findFirst();
    }

    /// @param items The items.
    /// @return Them as a sentence lists them, e.g. `a, b and c`.
    static String joinedWithAnd(final List<String> items) {
        if (items.size() < 2) {
            return String.join("", items);
        }
        return String.join(", ", items.subList(0, items.size() - 1)) + " and " + items.getLast();
    }

    /// The System/Name of each source type of a group, a question each in a form of its own, asked where
    /// [#EACH_SOURCE_TYPE] was chosen (decided by the user 2026-12-16): the agent's suggested name first, where it
    /// suggested one, then the source type's value as the records write it (unless the same as the suggestion), then
    /// another value, typed.
    ///
    /// @param sourceTypes The group's source types, in order.
    /// @param suggested   The agent's suggested name of each, by source type.
    /// @param written     Each one's value as the records write it ([SourceTypeSystemNames#written]), by source type.
    /// @return A row each.
    static List<Row> typeRows(final List<String> sourceTypes,
                              final Map<String, String> suggested,
                              final Map<String, String> written) {
        final List<Row> out = new ArrayList<>();
        for (final String type : sourceTypes) {
            final List<Option> options = new ArrayList<>();
            final String name = suggested.get(type);
            if (NullSafe.isNonBlankString(name)) {
                options.add(new Option("'" + cut(name) + "'" + SUGGESTED, new Answer(null, null, name.strip()), null,
                        null, true));
            }
            // Seen in chat 229 (decided by the user 2026-12-16): with nothing suggested, a tab offered only another
            // value.
            final String own = written.get(type);
            if (NullSafe.isNonBlankString(own) && (name == null || !own.strip().equals(name.strip()))) {
                options.add(new Option("'" + cut(own) + "'" + AS_WRITTEN, new Answer(null, null, own.strip())));
            }
            out.add(new Row(PER_TYPE + type, List.copyOf(options), ANOTHER_NAME + " for " + type));
        }
        return out;
    }

    /// As [#typeRows(List, Map, Map)], with no source type's value as the records write it offered.
    ///
    /// @param sourceTypes The group's source types, in order.
    /// @param suggested   The agent's suggested name of each, by source type.
    /// @return A row each.
    static List<Row> typeRows(final List<String> sourceTypes, final Map<String, String> suggested) {
        return typeRows(sourceTypes, suggested, Map.of());
    }

    /// @param rows The rows of each source type's System/Name ([#typeRows]).
    /// @return True where the agent suggested a name for every one.
    static boolean eachSuggested(final List<Row> rows) {
        return !rows.isEmpty() && rows.stream().allMatch(row -> row.options().stream().anyMatch(Option::suggested));
    }

    /// @param row A row of the form.
    /// @return True where it is a source type's System/Name question ([#typeRows]).
    static boolean isPerType(final Row row) {
        return row.element().startsWith(PER_TYPE);
    }

    /// @param row A source type's System/Name question.
    /// @return Its source type.
    static String typeOf(final Row row) {
        return row.element().substring(PER_TYPE.length());
    }

    /// @param element An element below EventSource (or a row's).
    /// @return Its group: the element directly below EventSource it is in (`System`, `Generator`, `Device`).
    static String group(final String element) {
        final int slash = element.indexOf('/');
        return slash < 0
                ? element
                : element.substring(0, slash);
    }

    /// A group's form's message: its own wording, not its title's, though it names the group, as an MCP client
    /// shows no title (decided by the user 2026-12-17).
    ///
    /// @param group The group, e.g. `System`.
    /// @return A group's form's message, e.g. `Choose where each required System value of the events' EventSource
    /// comes from. ...`.
    static String intro(final String group) {
        return "Choose where each required " + group + " value of the events' EventSource " + INTRO;
    }

    /// Says up front that a set's values can't all be left out (decided by the user 2026-12-20: in chat 246 the Device
    /// form gave no warning, the rule only said once every value was left out).
    ///
    /// @param sets The sets of values the form asks, at least one of each needed, e.g. `Device`.
    /// @return A sentence for the form's message, e.g. ` Keep at least one Device value.`, or "" with none.
    static String keepOneOf(final Collection<String> sets) {
        return sets.isEmpty()
                ? ""
                : " Keep at least one " + String.join(" and one ", sets) + " value.";
    }

    /// @param form The form, e.g. `System` or [#NAMES_EACH]. No "n of m": a choice can add a form, so the count
    ///             changed as the user went (seen in chat 234; decided by the user 2026-12-17).
    /// @return An EventSource form's title, e.g. `EventSource System`.
    static String title(final String form) {
        return "EventSource " + form;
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

    /// The agent's suggested values for the required elements ([#PROPOSALS_ARG]), each checked against the sample
    /// (decided by the user 2026-12-14): a record field some sampled record fills, a header a sample part carries, a
    /// value that is no placeholder. What the sample shows of a field is said with the agent's reason.
    ///
    /// @param given      The argument: each element to a source (in [#CHOICES_ARG]'s form), an object of its
    ///                   `source` and `why`, or a list of them.
    /// @param required   The required elements ([#required]).
    /// @param candidates The candidate elements ([#candidates]).
    /// @param headers    The sample parts' headers.
    /// @param fill       What the sample's records hold in each record field.
    /// @param eachNamed  The scope of a group of several source types whose System/Name can be each one's, or null: a
    ///                   System/Name given as `type=name, ...` is then each one's proposed name.
    /// @param checked    False to read them as kept with the build: one that can't be read is left out, nothing
    ///                   refused.
    /// @return The proposals, by the row they are options of.
    /// @throws ToolRefusal (where checked) for an element not proposable, an answer that can't be read, or a source
    /// the sample doesn't hold.
    @SuppressWarnings("checkstyle:ParameterNumber")
    static Proposals proposals(final Object given,
                               final List<Required> required,
                               final List<String> candidates,
                               final EventSourceHeaders.Headers headers,
                               final SampleFill fill,
                               final SourceTypeScope eachNamed,
                               final boolean checked) {
        final Map<String, List<Proposal>> byRow = new LinkedHashMap<>();
        final Map<String, String> namesEach = new LinkedHashMap<>();
        final List<String> proposable = required.isEmpty()
                ? candidates
                : proposable(required, candidates);
        for (final Map.Entry<String, Object> entry : JsonValues.mapOrEmpty(given).entrySet()) {
            final String element = element(entry.getKey());
            if (!proposable.contains(element)) {
                if (!checked) {
                    continue;
                }
                throw new ToolRefusal(PROPOSALS_ARG + " names '" + entry.getKey() + "': suggest values only for "
                                      + "the required elements, " + ToolText.list(proposable) + ".");
            }
            final Required owner = required.stream()
                    .filter(one -> one.element().equals(element) || isChild(one, element))
                    .findFirst()
                    .orElse(null);
            final String row = owner == null
                    ? element
                    : owner.element();
            for (final Object one : entry.getValue() instanceof final List<?> list
                    ? list
                    : List.of(Objects.requireNonNullElse(entry.getValue(), ""))) {
                final Map<String, Object> each = one instanceof final Map<?, ?> map
                        ? JsonValues.mapOrEmpty(map)
                        : Map.of("source", one);
                // An object of its own in place of {"source": ..., "why": ...} is JSON given as the value too.
                final Object raw = each.containsKey("source") || Set.of("why").containsAll(each.keySet())
                        ? each.get("source")
                        : each;
                final Optional<String> json = jsonRefusal(element, raw, eachNamed);
                if (json.isPresent()) {
                    if (checked) {
                        throw new ToolRefusal(PROPOSALS_ARG + " for " + element + ": " + json.get());
                    }
                    continue;
                }
                final String source = JsonValues.text(each.get("source")).strip();
                final String why = JsonValues.text(each.get("why")).strip();
                try {
                    final Answer answer = Answer.parse(source);
                    if (eachNamed != null && SYSTEM_NAME.equals(element) && answer.field() == null
                        && answer.header() == null) {
                        final Optional<Map<String, String>> names = SourceTypeSystemNames.typed(answer.value(),
                                eachNamed);
                        if (names.isPresent()) {
                            namesEach.putAll(names.get());
                            continue;
                        }
                    }
                    final String seen = checked
                            ? seen(answer, headers, fill)
                            : "";
                    final String at = owner != null && !owner.isLeaf() && owner.element().equals(element)
                            ? unnamedAt(owner, answer)
                            : element;
                    byRow.computeIfAbsent(row, ignored -> new ArrayList<>()).add(new Proposal(at, answer,
                            joined(why, seen), answer.field() == null && answer.header() == null,
                            lacking(answer, headers, fill), headerShown(answer, headers), shown(answer, headers,
                            fill)));
                } catch (final ToolRefusal e) {
                    if (checked) {
                        throw new ToolRefusal(PROPOSALS_ARG + " for " + element + ": " + e.getMessage());
                    }
                }
            }
        }
        return new Proposals(byRow, namesEach);
    }

    // The element a suggestion for a set naming none of its values (Device) fills: a plain value its Name (seen in
    // chat 231: "Microsoft 365" was placed at Device/HostName though the agent's reason said Device/Name; decided by
    // the user 2026-12-16), a record field or header its first value (Device/HostName), as before.
    private static String unnamedAt(final Required owner, final Answer answer) {
        final String name = owner.element() + "/Name";
        return answer.field() == null && answer.header() == null && isChild(owner, name)
                ? name
                : owner.row();
    }

    /// Refuses an EventSource value given as JSON (decided by the user 2026-12-16; seen in Haiku eval 156: each source
    /// type's System/Name suggested as a string holding a JSON object was offered as one System/Name and chosen, so
    /// the JSON text would have been every event's System/Name). A JSON object or array, or a string that is one
    /// (it starts with `{` or `[` and parses), is never one value: a plain value, `field:<name>` or `meta:<Header>`
    /// is unaffected, as is one starting with a bracket that isn't JSON.
    ///
    /// @param element   The EventSource element it is given for, e.g. `System/Name`.
    /// @param given     The source as given: text, or a JSON value.
    /// @param eachNamed The scope of a group of several source types whose System/Name can be each one's, or null:
    ///                  the hint for its System/Name then shows the `type=<name>, ...` form with its source types.
    /// @return Why it is refused, with the form expected; empty where it isn't JSON.
    static Optional<String> jsonRefusal(final String element, final Object given, final SourceTypeScope eachNamed) {
        if (!isJson(given)) {
            return Optional.empty();
        }
        if (eachNamed != null && SYSTEM_NAME.equals(element)) {
            return Optional.of(SYSTEM_NAME + " for each source type is one source \"" + namesEachSource(eachNamed)
                               + "\", not JSON; one name for them all is a plain value.");
        }
        return Optional.of(element + " is one value, " + FIELD + "<name> or " + META + "<Header> a suggestion, not "
                           + "JSON: give each alternative as a suggestion of its own.");
    }

    /// @param eachNamed The scope of a group of several source types.
    /// @return Each source type's System/Name as one source gives them, e.g. `db=<name>, web=<name>`, the source
    /// types in order.
    static String namesEachSource(final SourceTypeScope eachNamed) {
        return eachNamed.names().stream()
                .sorted(ToolText::compare)
                .map(type -> type + "=<name>")
                .collect(Collectors.joining(", "));
    }

    // A JSON object or array, or text that is one.
    private static boolean isJson(final Object given) {
        return given instanceof Map<?, ?> || given instanceof Collection<?> || isJsonText(given);
    }

    /// @param given A value as given: text, or a JSON value.
    /// @return True for text holding a JSON object or array (it starts with `{` or `[` and parses as one); false for
    /// any other text, including one that only starts with a bracket, and for a value that isn't text.
    static boolean isJsonText(final Object given) {
        if (!(given instanceof final String text)) {
            return false;
        }
        final String stripped = text.strip();
        if (!stripped.startsWith("{") && !stripped.startsWith("[")) {
            return false;
        }
        try {
            final Object read = ToolJson.loads(stripped);
            return read instanceof Map<?, ?> || read instanceof Collection<?>;
        } catch (final ToolJson.JsonDecodeException e) {
            return false;
        }
    }

    private static String joined(final String why, final String seen) {
        if (seen.isEmpty()) {
            return NullSafe.isBlankString(why)
                    ? null
                    : why;
        }
        return NullSafe.isBlankString(why)
                ? seen
                : why + " (" + seen + ")";
    }

    // What a suggestion's source, with no fallback of its own, leaves without a value: a header missing from some
    // parts, or a record field (and those tried after it) empty in some sampled records; null where none, or it can't
    // be told.
    private static String lacking(final Answer answer,
                                  final EventSourceHeaders.Headers headers,
                                  final SampleFill fill) {
        if (answer.value() != null) {
            return null;
        }
        if (answer.header() != null) {
            return answer.field() != null
                    ? null
                    : headers.named(answer.header())
                            .filter(header -> header.parts() < headers.parts())
                            .map(header -> partsLacking(headers.parts() - header.parts()))
                            .orElse(null);
        }
        if (answer.field() == null) {
            return null;
        }
        final List<String> fields = new ArrayList<>(List.of(answer.field()));
        fields.addAll(answer.orFields());
        return valuesOf(fill, fields)
                .filter(values -> values.contains(null))
                .map(values -> recordsLacking((int) values.stream().filter(Objects::isNull).count(), values.size()))
                .orElse(null);
    }

    /// The agent's choice of an element's source, given before its form was shown ([#CHOICES_ARG]), as a suggestion:
    /// labelled, and said in the table shown before the form, as a suggestion of the same source is.
    ///
    /// @param element The element it fills.
    /// @param answer  What it writes.
    /// @param headers The sample's parts' headers.
    /// @param fill    What the sample's records hold.
    /// @return The suggestion, with what its source leaves without a value.
    static Proposal chosen(final String element,
                           final Answer answer,
                           final EventSourceHeaders.Headers headers,
                           final SampleFill fill) {
        return new Proposal(element, answer, null, answer.field() == null && answer.header() == null,
                lacking(answer, headers, fill), headerShown(answer, headers), shown(answer, headers, fill));
    }

    // A suggestion of a header alone labelled as the row's own header options are ([#headerLabel]: its values, and
    // the parts carrying it where some lack it); null for any other (chat 240, 2026-12-18: meta:Version, missing from
    // 1 of 15 parts, was offered as "Header 'Version'", unlike the Environment header's option beside it).
    private static String headerShown(final Answer answer, final EventSourceHeaders.Headers headers) {
        if (answer.header() == null || answer.field() != null || answer.value() != null) {
            return null;
        }
        return headers.named(answer.header())
                .map(header -> headerLabel(header, headers.parts()))
                .orElse(null);
    }

    // What the sample shows of a suggestion's source, for the table shown before the form ([#sourcesTable]): a
    // header's values and the parts lacking it, a record field's; null for a plain value, or where it can't be told.
    private static String shown(final Answer answer,
                                final EventSourceHeaders.Headers headers,
                                final SampleFill fill) {
        if (answer.field() != null) {
            final List<String> fields = new ArrayList<>(List.of(answer.field()));
            fields.addAll(answer.orFields());
            return fieldShown(fill, fields);
        }
        if (answer.header() != null) {
            return headers.named(answer.header())
                    .map(header -> shown(header, headers.parts()))
                    .orElse(null);
        }
        return null;
    }

    // What a header missing from some parts leaves without a value.
    private static String partsLacking(final int parts) {
        return "leaves " + parts + " part" + (parts == 1
                ? ""
                : "s") + " without a value";
    }

    // What a record field empty in some sampled records leaves without a value.
    private static String recordsLacking(final int empty, final int sampled) {
        return "leaves " + empty + " of " + sampled + " sampled records without a value";
    }

    // What the sample shows of a proposal's sources: a field's fill, where it isn't every record; refused where a
    // field no sampled record fills, a header no part carries, or a placeholder value.
    private static String seen(final Answer answer, final EventSourceHeaders.Headers headers, final SampleFill fill) {
        if (answer.value() != null && isPlaceholder(answer.value())) {
            throw new ToolRefusal("'" + answer.value() + "' is a placeholder, not a value");
        }
        if (answer.header() != null && headers.named(answer.header()).isEmpty()) {
            throw new ToolRefusal("header '" + answer.header() + "' is carried by no sample part"
                                  + (headers.headers().isEmpty()
                    ? ""
                    : "; they carry " + ToolText.list(headers.headers().stream()
                            .map(EventSourceHeaders.Header::name)
                            .toList())));
        }
        final List<String> fields = new ArrayList<>();
        if (answer.field() != null) {
            fields.add(answer.field());
            fields.addAll(answer.orFields());
        }
        String seen = "";
        for (final String field : fields) {
            final Optional<List<String>> values = fill.values(field);
            if (values.isEmpty() || values.get().isEmpty()) {
                continue;
            }
            final long filled = values.get().stream().filter(Objects::nonNull).count();
            if (filled == 0) {
                throw new ToolRefusal("record field '" + field + "' is filled in none of the "
                                      + values.get().size() + " sampled records");
            }
            if (filled < values.get().size() && seen.isEmpty()) {
                seen = "'" + field + "' is filled in " + filled + " of " + values.get().size() + " sampled records";
            }
        }
        return seen;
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
        return plan(mapping, candidates, headers, matched, given, kept, skipped, offered, required, fill, Set.of());
    }

    /// As [#plan(Map, List, EventSourceHeaders.Headers, Map, Map, Map, Set, List, List, SampleFill)], the elements
    /// given asked too where nothing else would ask them (one record field filling them, say): the agent's choices
    /// given before their form was shown, which are pre-selected in it rather than settled (decided by the user
    /// 2026-12-16).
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
    /// @param fill       What the sample's records hold in each record field.
    /// @param forced     The elements asked whatever else is found for them (unless kept or skipped).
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
                     final SampleFill fill,
                     final Set<String> forced) {
        final List<Map<String, Object>> common = JsonValues.maps(mapping.get("common"));
        // The rows of the sets (Device) none of whose children is mapped, matched to a header or kept: asked.
        final Set<String> setsUnheld = setRowsUnheld(candidates, required, common, matched, kept);
        final List<Row> rows = new ArrayList<>();
        final Map<String, Row> byElement = new LinkedHashMap<>();
        final Map<String, List<String>> single = new LinkedHashMap<>();
        final Map<String, ChildRow> childRows = new LinkedHashMap<>();
        final Set<String> askedElements = new LinkedHashSet<>();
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
            // A placeholder given is no value (the draft's own, until the user gives one).
            final String givenValue = isPlaceholder(given.get(element))
                    ? ""
                    : NullSafe.trim(given.get(element));
            final String drafted = valueAt(common, element);
            final Fallback fallback = fallbackFor(element, required, fallbackAsked, common, sources, theirs,
                    headers.parts(), fill);
            final int count = sources.size() + theirs.size() + (NullSafe.isBlankString(givenValue)
                    ? 0
                    : 1);
            // A System/Name given (the draft's system_name, the agent's word) is asked too, never settled unasked
            // (decided by the user 2026-12-14): offered as suggested, for the user to confirm or change.
            final boolean asked = count > 1
                                  || !theirs.isEmpty()
                                  || fallback != null
                                  || USERS_TO_GIVE.contains(element) && sources.isEmpty()
                                     && NullSafe.isBlankString(givenValue)
                                  || SYSTEM_NAME.equals(element) && NullSafe.isNonBlankString(givenValue)
                                  || forced.contains(element)
                                  || setsUnheld.contains(element);
            final boolean child = required.stream().anyMatch(one -> isChild(one, element));
            if (child && (!sources.isEmpty() || !theirs.isEmpty())) {
                // A child of a set at least one of whose children will do (Device): its own question where the set
                // is asked and the data fill it well (decided by the user 2026-12-14).
                childRows.put(element, new ChildRow(row(element, sources, theirs, offered, headers.parts(), givenValue,
                        drafted, fallback, isRequired(required, element), fill), filled(sources, theirs,
                        headers.parts(), fill)));
            }
            if (!asked) {
                if (sources.size() == 1) {
                    single.put(element, sources.getFirst());
                }
                continue;
            }
            if (fallback != null) {
                fallbackAsked.add(fallback.required());
            }
            askedElements.add(element);
            byElement.put(element, row(element, sources, theirs, offered, headers.parts(), givenValue, drafted,
                    fallback, isRequired(required, element), fill));
        }
        if (required.isEmpty()) {
            // No schema to tell what is required: every row asked, as before 2026-12-14.
            single.forEach((element, source) -> fromRecords.add(fromRecord(element, source)));
            return new Plan(List.copyOf(byElement.values()), settled, List.copyOf(fromRecords), List.of());
        }
        // Decided by the user 2026-12-14: the form asks only the required elements; the others found are shown in a
        // table and accepted, left out or changed as a whole.
        final List<Extra> optional = new ArrayList<>();
        for (final Required one : required) {
            if (one.isLeaf()) {
                NullSafe.consume(byElement.remove(one.element()), rows::add);
                continue;
            }
            final List<String> children = candidates.stream().filter(element -> isChild(one, element)).toList();
            children.forEach(byElement::remove);
            if (children.stream().noneMatch(askedElements::contains)) {
                // Nothing to ask: its children read from one record field each are used as drafted.
                continue;
            }
            // A question per child the data fill well, the best filled first, three at most; the rest of the data's
            // to the optional table, or to the set's own question where there is no such child.
            final List<ChildRow> strong = new ArrayList<>();
            final List<ChildRow> weak = new ArrayList<>();
            children.stream().map(childRows::get).filter(Objects::nonNull).forEach(child ->
                    (child.filled().share() > HALF
                            ? strong
                            : weak).add(child));
            strong.sort((first, second) -> Double.compare(second.filled().share(), first.filled().share()));
            final List<ChildRow> asked = strong.subList(0, Math.min(MOST_PER_SET, strong.size()));
            final List<ChildRow> spare = new ArrayList<>(strong.subList(asked.size(), strong.size()));
            asked.forEach(child -> {
                single.remove(child.row().element());
                rows.add(child.row().inSet(one.element(), child.filled().said()));
            });
            if (asked.isEmpty()) {
                final List<Option> options = new ArrayList<>();
                weak.forEach(child -> {
                    single.remove(child.row().element());
                    child.row().options().stream()
                            .filter(option -> option.answer() != null)
                            .forEach(option -> options.add(option.at(child.row().element(), true)));
                });
                final String why = weak.stream()
                        .map(child -> child.row().fallbackWhy())
                        .filter(Objects::nonNull)
                        .findFirst()
                        .orElse(null);
                final Row set = setRow(one, candidates, options, false);
                rows.add(why == null
                        ? set
                        : new Row(set.element(), set.options(), "Type the value, or the fallback for where the chosen "
                                                                + "source is empty", why, set.typedAt(), set.set(),
                                set.other(), null, set.typedElements()));
            } else {
                spare.addAll(weak);
            }
            spare.forEach(child -> {
                single.remove(child.row().element());
                child.row().options().stream()
                        .filter(option -> option.answer() != null)
                        .findFirst()
                        .ifPresent(option -> optional.add(new Extra(child.row().element(), option.answer(),
                                isField(option.answer()))));
            });
        }
        byElement.forEach((element, row) -> row.options().stream()
                .filter(option -> option.answer() != null)
                .findFirst()
                .ifPresent(option -> optional.add(new Extra(element, option.answer(), false))));
        single.forEach((element, source) -> {
            if (isRequired(required, element)) {
                fromRecords.add(fromRecord(element, source));
            } else {
                optional.add(new Extra(element, new Answer(source.getFirst(), null, null, source.subList(1,
                        source.size())), true));
            }
        });
        optional.sort((one, two) -> Integer.compare(candidates.indexOf(one.element()),
                candidates.indexOf(two.element())));
        return new Plan(List.copyOf(rows), settled, List.copyOf(fromRecords), List.copyOf(optional));
    }

    // The rows of the required elements any one of whose children will do (Device) none of whose children the mapping
    // writes, a header is matched to or an answer is kept for: a value deeper below the set (Device/Location/Site)
    // is not one of them (decided by the user 2026-12-16; seen in Haiku eval 156, where a header matched to
    // Device/Location/Site left Device unasked). Where there is no schema to tell, Device's direct children.
    private static Set<String> setRowsUnheld(final List<String> candidates,
                                             final List<Required> required,
                                             final List<Map<String, Object>> common,
                                             final Map<String, String> matched,
                                             final Map<String, Answer> kept) {
        final List<Required> sets = required.isEmpty()
                ? List.of(new Required(DEVICE_ROW, HOST_NAME, candidates.stream()
                        .filter(element -> element.startsWith(DEVICE) && element.indexOf('/', DEVICE.length()) < 0)
                        .toList()))
                : required.stream().filter(one -> !one.isLeaf()).toList();
        final Set<String> out = new LinkedHashSet<>();
        for (final Required one : sets) {
            final boolean held = matched.values().stream().anyMatch(element -> isChild(one, element))
                                 || common.stream().anyMatch(entry -> {
                                     final String at = element(JsonValues.text(entry.get("path")));
                                     return at.equals(one.element()) || isChild(one, at);
                                 })
                                 || kept.keySet().stream().anyMatch(element -> isChild(one, element));
            if (!held) {
                out.add(one.row());
            }
        }
        return out;
    }

    // True where the answer reads a record field alone (written as drafted).
    private static boolean isField(final Answer answer) {
        return answer.field() != null && answer.header() == null && answer.value() == null;
    }

    // How well an element's sources fill the sample: the best of its record fields (share of sampled records) and
    // headers (share of parts); a field whose fill can't be told counts as filling every record.
    private static Filled filled(final List<List<String>> sources,
                                 final List<EventSourceHeaders.Header> theirs,
                                 final int parts,
                                 final SampleFill fill) {
        Filled best = null;
        for (final List<String> source : sources) {
            final Optional<List<String>> values = valuesOf(fill, source);
            final Filled one;
            if (values.isEmpty() || values.get().isEmpty()) {
                one = new Filled(1.0, "the records' " + quotedFields(source) + " field fills it");
            } else {
                final long holding = values.get().stream().filter(Objects::nonNull).count();
                one = new Filled((double) holding / values.get().size(), "the records' " + quotedFields(source)
                                                                         + " field fills it in " + holding + " of "
                                                                         + values.get().size() + " sampled records");
            }
            if (best == null || one.share() > best.share()) {
                best = one;
            }
        }
        for (final EventSourceHeaders.Header header : theirs) {
            final Filled one = new Filled(parts == 0
                    ? 0
                    : (double) header.parts() / parts, "header '" + header.name() + "' is in " + header.parts() + " of "
                                                       + parts + " parts");
            if (best == null || one.share() > best.share()) {
                best = one;
            }
        }
        return best;
    }

    /// The question of a set at least one of whose children will do (Device) for values the data can't give well:
    /// the options given (each saying the child it fills), then one other value, typed, with a choice of which child
    /// it is beside the typed box, the set's first child proposed (decided by the user 2026-12-14, in place of an
    /// option typing a value for each child: seen in eval 56, five of them).
    ///
    /// @param one        The set.
    /// @param candidates The candidate elements ([#candidates]).
    /// @param options    Its options from the data, each at its child.
    /// @param leaveOut   True to offer leaving it out (where the set has other questions).
    /// @return The question.
    static Row setRow(final Required one,
                      final List<String> candidates,
                      final List<Option> options,
                      final boolean leaveOut) {
        final List<Option> all = new ArrayList<>(options);
        if (leaveOut) {
            all.add(new Option(Consent.LEAVE_OUT, null));
        }
        // Its first child's first.
        final List<String> children = new ArrayList<>(List.of(one.row()));
        candidates.stream()
                .filter(element -> isChild(one, element) && !element.equals(one.row()))
                .forEach(children::add);
        return new Row(one.element(), distinct(all), "Type the value", null, one.row(), one.element(), OTHER, null,
                children);
    }

    /// @param row A set's question ([#setRow]).
    /// @return What a value typed for it may be: each of the set's children it can be written at, by element, with
    /// its short label (`Device/Name`: `Name`), the first proposed; null for a row of one element.
    static Consent.Targets targets(final Row row) {
        if (row.typedElements().isEmpty()) {
            return null;
        }
        final Map<String, String> labels = new LinkedHashMap<>();
        row.typedElements().forEach(element -> labels.put(element, element.startsWith(row.set() + "/")
                ? element.substring(row.set().length() + 1)
                : element));
        return new Consent.Targets("Which " + row.set() + " value it is", labels);
    }

    private static String fromRecord(final String element, final List<String> source) {
        return element + " from '" + String.join("', else '", source) + "'";
    }

    // True where the element is a required one, or a child of a required one any one of whose children will do.
    private static boolean isRequired(final List<Required> required, final String element) {
        return required.stream().anyMatch(one -> one.element().equals(element) || isChild(one, element));
    }

    /// @param one     A required element.
    /// @param element An element below EventSource.
    /// @return True where the element is one of the children that fill a required element any one of whose children
    /// will do (e.g. Device/Name of Device); a deeper one (Device/Location/Site) never fills it (decided by the user
    /// 2026-12-16, seen in Haiku eval 156).
    static boolean isChild(final Required one, final String element) {
        return one.children().contains(element);
    }

    /// @param required   The required elements ([#required]).
    /// @param candidates The candidate elements ([#candidates]).
    /// @return The elements the agent may suggest values for ([#PROPOSALS_ARG]): each required leaf, and each
    /// required element any one of whose children will do (Device) with its direct children.
    static List<String> proposable(final List<Required> required, final List<String> candidates) {
        final List<String> out = new ArrayList<>();
        for (final Required one : required) {
            out.add(one.element());
            if (!one.isLeaf()) {
                candidates.stream().filter(element -> isChild(one, element)).forEach(out::add);
            }
        }
        return List.copyOf(out);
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
                .filter(each -> each.element().equals(element) || isChild(each, element))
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
                if (isChild(one, at) && !at.equals(element)) {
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
        final Map<List<String>, String> empties = new LinkedHashMap<>();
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
            empties.put(source, recordsLacking(empty.size(), values.get().size()));
            if (why == null) {
                // Named as the table before the form names the source ([#sourcesTable]), so it is said there once.
                why = lowerFirst(sourceLabel(source)) + " is empty" + (others.isEmpty()
                        ? ""
                        : ", as are the other " + one.element() + " values,") + " in " + empty.size() + " of "
                      + values.get().size() + SAMPLED_RECORDS;
            }
            proposalFor(source, empty, values.get(), sources, theirs, parts, fill).ifPresent(proposals::add);
        }
        if (why == null) {
            return theirs.isEmpty()
                    ? null
                    : headerFallback(one, theirs, parts);
        }
        theirs.forEach(header -> sameValue(header).ifPresent(proposals::add));
        return new Fallback(one.element(), why, proposals, empties);
    }

    // The fallback of a row whose record fields are always filled, or can't be told, but that reads a header.
    private static Fallback headerFallback(final Required one,
                                           final List<EventSourceHeaders.Header> theirs,
                                           final int parts) {
        final String why = theirs.stream()
                .filter(header -> header.parts() < parts)
                .findFirst()
                .map(header -> "header '" + header.name() + "' is missing from " + (parts - header.parts()) + " of "
                               + parts + " parts")
                .orElse("header '" + theirs.getFirst().name() + "' can be missing from a part");
        final List<Option> proposals = new ArrayList<>();
        theirs.forEach(header -> sameValue(header).ifPresent(proposals::add));
        return new Fallback(one.element(), why, proposals, Map.of());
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
    // the typed value where the row has no option of its own), then another value. For a required value, an option
    // whose source some parts or sampled records lack, with no fallback of its own, says so (Option#lacking): its
    // fallback must be typed.
    @SuppressWarnings("checkstyle:ParameterNumber")
    private static Row row(final String element,
                           final List<List<String>> sources,
                           final List<EventSourceHeaders.Header> theirs,
                           final List<EventSourceHeaders.Header> offered,
                           final int parts,
                           final String givenValue,
                           final String drafted,
                           final Fallback asked,
                           final boolean required,
                           final SampleFill fill) {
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
                // Empty only where the field is and the header is missing: said by the parts lacking the header.
                final boolean empty = required && lacks && fallback == null && asked != null
                                      && asked.empties().containsKey(source);
                options.add(new Option(sourceLabel(source) + ", else header '" + header.name() + "'"
                                       + elseValue(lacks, fallback), new Answer(source.getFirst(), header.name(),
                        lacks
                                ? fallback
                                : null, source.subList(1, source.size()))).lacks(empty
                        ? partsLacking(parts - header.parts())
                        : null));
            }
        }
        for (final List<String> source : sources) {
            options.add(new Option(sourceLabel(source), new Answer(source.getFirst(), null, null,
                    source.subList(1, source.size())), null, null, false, null, fieldShown(fill, source))
                    .lacks(required && asked != null
                    ? asked.empties().get(source)
                    : null));
        }
        for (final EventSourceHeaders.Header header : theirs) {
            final boolean lacks = header.parts() < parts;
            lacking = lacking || lacks;
            options.add(headerOption(header, parts, fallback, required));
        }
        if (fallback != null && SYSTEM_NAME.equals(element)) {
            // The draft's system_name: the agent's, so suggested (decided by the user 2026-12-14).
            options.add(new Option("'" + cut(fallback) + "'" + SUGGESTED, new Answer(null, null, fallback), null,
                    null, true));
        } else if (fallback != null) {
            options.add(new Option("'" + cut(fallback) + "' (as given)", new Answer(null, null, fallback)));
        } else if (NullSafe.isNonBlankString(drafted) && !drafted.strip().startsWith("TODO")) {
            options.add(new Option("'" + cut(drafted) + "'" + PROPOSED, new Answer(null, null, drafted.strip())));
        }
        for (final EventSourceHeaders.Header header : offered) {
            if (theirs.contains(header)) {
                continue;
            }
            if (options.isEmpty()) {
                // A row offering only headers no element was matched to (at the save): another value, typed, its
                // first option, so a header is never taken unchosen (decided by the user 2026-12-16, in place of a
                // "No header" option that showed no typed box).
                options.add(new Option(OTHER, null));
            }
            final boolean lacks = header.parts() < parts;
            lacking = lacking || lacks;
            options.add(headerOption(header, parts, fallback, required));
        }
        return new Row(element, distinct(options), typedTitle(element, asked != null, lacking), asked == null
                ? null
                : asked.why());
    }

    // A header's option: its values, the parts lacking it and the fallback given for them; for a required value with
    // none given, what the parts lacking it are left without (Option#lacking).
    private static Option headerOption(final EventSourceHeaders.Header header,
                                       final int parts,
                                       final String fallback,
                                       final boolean required) {
        final boolean lacks = header.parts() < parts;
        return new Option(headerLabel(header, parts) + elseValue(lacks, fallback),
                new Answer(null, header.name(), lacks
                        ? fallback
                        : null), null, null, false, null, shown(header, parts))
                .lacks(required && lacks && fallback == null
                        ? partsLacking(parts - header.parts())
                        : null);
    }

    /// A header's option's label, short (decided by the user 2026-12-17: option labels about 80 characters at most,
    /// each value's parts shown in the chat before the form, [#sourcesTable]): its one value, or how many and the
    /// first, and the parts carrying it where some lack it.
    ///
    /// @param header The header.
    /// @param parts  How many parts the sample has.
    /// @return The label, e.g. `Header 'LoggingHostname' (3 values, e.g. azlog-col01.contoso.example)`.
    static String headerLabel(final EventSourceHeaders.Header header, final int parts) {
        final String first = header.values().keySet().stream().findFirst().map(EventSourceForm::inLabel).orElse("");
        final String values = header.values().size() <= 1
                ? ": " + first
                : " (" + header.values().size() + " values, e.g. " + first + ")";
        return "Header '" + header.name() + "'" + values + (header.parts() < parts
                ? ", in " + header.parts() + " of " + parts + " parts"
                : "");
    }

    // A value in an option's label, cut shorter than in a table.
    private static String inLabel(final String value) {
        final String text = value.strip();
        return text.length() <= LABEL_VALUE_CHARS
                ? text
                : text.substring(0, LABEL_VALUE_CHARS) + "...";
    }

    // A row's typed box's title, in plain words (decided by the user 2026-12-14): what to type, the fallback beside a
    // source where the row asks one.
    private static String typedTitle(final String element, final boolean fallback, final boolean lacking) {
        final String noun = noun(element);
        if (fallback) {
            return "Type the " + noun + EMPTY_SOURCE + ", or another " + noun;
        }
        if (lacking) {
            return "Type the " + noun + LACKING + ", or another " + noun;
        }
        return HOST_NAME.equals(element)
                ? "Type the device's host name"
                : "Type another " + noun + (VALUE.equals(noun)
                        ? " for " + element
                        : "");
    }

    /// The placeholder of a row's typed box ([FormPlaceholders]; decided by the user 2026-12-18, from chat 240): an
    /// example from its options (a value given or suggested, else the first value its source shows), then what the
    /// box is for: where it is a fallback, what it is written where (`Office 365 Management Activity API v1.0 (written
    /// where the Version header is missing)`), else another value (`Exchange Online (another generator)`).
    ///
    /// @param row A row of the form.
    /// @return The placeholder.
    static String placeholder(final Row row) {
        final String example = example(row);
        // A fallback as its title says (the same purpose over /mcp, where a box has no placeholder).
        final String title = NullSafe.string(row.typedTitle());
        if (title.contains(LACKING) || title.contains(EMPTY_SOURCE)) {
            return FormPlaceholders.of(example, "written where " + missingSaid(row, title.contains(LACKING)));
        }
        if (isPerType(row) || SYSTEM_NAME.equals(row.element())) {
            return FormPlaceholders.of(example, "the system's name");
        }
        if (HOST_NAME.equals(row.element())) {
            return FormPlaceholders.of(example, "the device's host name");
        }
        final String noun = noun(row.element());
        return FormPlaceholders.of(example, "another " + (VALUE.equals(noun)
                ? row.element() + " value"
                : noun));
    }

    // An example of a row's value: the first value an option writes as it is, else the first value its options'
    // sources show in the sample (the start of what the table shows of it, e.g. `Production (13 parts), ...`).
    private static String example(final Row row) {
        for (final Option option : row.options()) {
            if (option.value() != null && !option.value().isBlank()) {
                return option.value();
            }
        }
        for (final Option option : row.options()) {
            if (option.detail() != null && option.answer() != null && option.answer().value() == null) {
                final int count = option.detail().indexOf(" (");
                if (count > 0) {
                    return option.detail().substring(0, count);
                }
            }
        }
        return null;
    }

    // Where a row's fallback is written: where the header its options read is missing (for parts without it), else
    // where the record field is empty.
    private static String missingSaid(final Row row, final boolean header) {
        final Map<String, String> needed = row.fallbacksNeeded();
        final List<String> revealing = row.revealing();
        for (final Option option : row.options()) {
            final Answer answer = option.answer();
            if (answer != null && answer.value() == null && (needed.containsKey(option.label())
                                                             || revealing.contains(option.label()))) {
                if (answer.header() != null && (header || answer.field() == null)) {
                    return "the " + answer.header() + " header is missing";
                }
                if (answer.field() != null) {
                    return "record field '" + answer.field() + "' is empty";
                }
            }
        }
        return "its source is missing";
    }

    /// The placeholders of the optional values' fallback boxes, one for each value [#optionalGaps] gives.
    ///
    /// @param optional The optional values ([Plan#optional]).
    /// @param headers  The sample parts' headers.
    /// @param fill     What the sample's records hold in each record field.
    /// @return Each fallback box's placeholder, by element.
    static Map<String, String> optionalFallbacks(final List<Extra> optional,
                                                 final EventSourceHeaders.Headers headers,
                                                 final SampleFill fill) {
        // An example from the source's own values (decided by the user 2026-12-18): its commonest, then where the
        // fallback is written, e.g. `OFFICIAL (written where the SecurityClassification header is missing; leave empty
        // for none)`.
        final Map<String, String> out = new LinkedHashMap<>();
        final Set<String> lacking = optionalGaps(optional, headers, fill).keySet();
        for (final Extra extra : optional) {
            if (!lacking.contains(extra.element())) {
                continue;
            }
            final Answer answer = extra.proposed();
            final String example;
            final String where;
            if (answer.field() != null) {
                final List<String> fields = new ArrayList<>(List.of(answer.field()));
                fields.addAll(answer.orFields());
                example = commonest(valuesOf(fill, fields).orElse(List.of()).stream()
                        .filter(Objects::nonNull)
                        .collect(Collectors.groupingBy(value -> value, LinkedHashMap::new, Collectors.counting())));
                where = "record field '" + answer.field() + "' is empty";
            } else {
                example = headers.named(answer.header())
                        .map(header -> commonest(header.values().entrySet().stream().collect(Collectors.toMap(
                                Map.Entry::getKey, entry -> (long) entry.getValue(), (a, b) -> a,
                                LinkedHashMap::new))))
                        .orElse(null);
                where = "the " + answer.header() + " header is missing";
            }
            out.put(extra.element(), FormPlaceholders.of(example, "written where " + where
                                                                  + "; leave empty for none"));
        }
        return out;
    }

    // The value counted most, the first counted where several tie; null for none.
    private static String commonest(final Map<String, Long> counts) {
        String best = null;
        long most = 0;
        for (final Map.Entry<String, Long> entry : counts.entrySet()) {
            if (entry.getValue() > most && entry.getKey() != null && !entry.getKey().isBlank()) {
                best = entry.getKey();
                most = entry.getValue();
            }
        }
        return best;
    }

    /// @param row A row of the form.
    /// @return Its short tab label (decided by the user 2026-12-14: forms are paged): `System/Name`, `Environment`,
    /// `Generator`, `Device`, else its element.
    static String title(final Row row) {
        if (isPerType(row)) {
            return typeOf(row);
        }
        return ENVIRONMENT.equals(row.element())
                ? "Environment"
                : row.element();
    }

    /// @param row A row of the form.
    /// @return The fuller question shown on its page, plain text: what the element is, where it is written, and what
    /// its options are based on.
    static String description(final Row row) {
        // One or two short sentences (decided by the user 2026-12-17): what the sample shows (how well a source fills
        // it, where it is empty) is said in the table shown before the form ([#sourcesTable]).
        final String typedWith = "A value typed with a source fills it where the source is empty.";
        if (row.set() != null && !row.set().equals(row.element())) {
            return "One of the " + row.set() + " values is needed. Choose how this one is filled, or leave it out."
                   + (row.asksFallback()
                    ? " " + typedWith
                    : "");
        }
        final String what = switch (row.element()) {
            case SYSTEM_NAME -> "The name of the system these events come from.";
            case ENVIRONMENT -> "Which environment the source system runs in, e.g. production or test.";
            case GENERATOR -> "The software that wrote these records, e.g. an agent or a log forwarder.";
            case DEVICE_ROW -> "The device the events happen on: a host, or a named service with no host.";
            default -> "The value written to EventSource/" + row.element() + " in every event.";
        };
        if (isPerType(row)) {
            return "The system name for the events of the " + typeOf(row) + " source type.";
        }
        final String basis;
        if (row.hasOwnOption()) {
            basis = row.asksFallback()
                    ? typedWith
                    : "The options come from the records, headers or values given.";
        } else if (row.options().stream().anyMatch(Option::suggested)) {
            basis = "Nothing in the data says, so the options are suggestions.";
        } else {
            basis = "Nothing in the data says, so type it.";
        }
        return what + " " + basis;
    }

    // What a value of the element is called in a typed box's title.
    private static String noun(final String element) {
        return switch (element) {
            case SYSTEM_NAME -> "name";
            case ENVIRONMENT -> "environment";
            case GENERATOR -> "generator";
            case HOST_NAME -> "host name";
            default -> VALUE;
        };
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

    // A header's values with their part counts, the first few, and the parts it is missing from.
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
                ? "; missing from " + (parts - header.parts()) + " of " + parts + " parts"
                : "");
    }

    // A record field's values (or the fields' tried in turn) with their record counts, the commonest first few, and
    // the sampled records it is empty in; null where they can't be told.
    private static String fieldShown(final SampleFill fill, final List<String> source) {
        final Optional<List<String>> values = valuesOf(fill, source);
        if (values.isEmpty() || values.get().isEmpty()) {
            return null;
        }
        final Map<String, Integer> counts = new LinkedHashMap<>();
        values.get().stream().filter(Objects::nonNull).forEach(value -> counts.merge(cut(value), 1, Integer::sum));
        final List<String> each = counts.entrySet().stream()
                .sorted((first, second) -> Integer.compare(second.getValue(), first.getValue()))
                .limit(VALUES_SHOWN)
                .map(entry -> entry.getKey() + " (" + entry.getValue() + " record" + (entry.getValue() == 1
                        ? ""
                        : "s") + ")")
                .toList();
        final int more = counts.size() - VALUES_SHOWN;
        final long empty = values.get().stream().filter(Objects::isNull).count();
        final String gap = empty == 0
                ? ""
                : "empty in " + empty + " of " + values.get().size() + SAMPLED_RECORDS;
        return String.join(", ", each) + (more > 0
                ? " and " + more + " more"
                : "") + (each.isEmpty() || gap.isEmpty()
                ? gap
                : "; " + gap);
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
                ? new Answer(source.field(), source.header(), text, source.orFields(), source.written())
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
        final List<String> types = rows.stream().filter(EventSourceForm::isPerType).map(EventSourceForm::typeOf)
                .toList();
        if (!types.isEmpty()) {
            // Each source type's own System/Name: given as one answer for System/Name.
            each.add("System/Name may be each source type's own, given as \"" + String.join(", ", types.stream()
                    .map(type -> type + "=<name>")
                    .toList()) + "\"");
        }
        for (final Row row : rows.stream().filter(row -> !isPerType(row)).toList()) {
            // The agent asks in the chat: each source with what the sample shows of it, where known.
            final List<String> labels = row.options().stream()
                    .filter(option -> option.answer() != null)
                    .map(option -> option.detail() == null
                            ? option.label()
                            : sourceOf(option) + ": " + option.detail())
                    .toList();
            each.add(row.element() + ": " + (labels.isEmpty()
                    ? "nothing in the records or headers"
                    : String.join(" or ", labels)) + fallbackAsk(row));
        }
        return "EventSource values for the user to settle (no form could be shown): " + String.join("; ", each)
               + ". Ask them in the chat, one question for all, the first of each proposed, and call again with "
               + CHOICES_ARG + "={\"<element>\": \"<answer>\"}: " + FIELD + "<name>, " + META + "<Header> or a "
               + "value, joined with " + OR + " in the order tried, a last plain value the fallback (e.g. "
               + "\"System/Environment\": \"meta:Environment|Production\")." + (rows.stream()
                .anyMatch(row -> row.element().startsWith(DEVICE) || DEVICE_ROW.equals(row.element()))
                ? " Device is the device where the event happened, required by the schema (never offer to leave it "
                  + "out), given by the element it fills: its host's name goes to " + HOST_NAME + ", a device named "
                  + "rather than a host (a door, a "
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

    /// @param unanswered The groups whose forms were left unanswered as one was put aside, by their short names.
    /// @param tool       The tool to call again.
    /// @return The note saying so (decided by the user 2026-12-14): the user's message answered first, the forms left
    /// shown when the tool is called again.
    static String putAside(final List<String> unanswered, final String tool) {
        return "The user wrote in the chat instead of answering the EventSource form; still unanswered: "
               + String.join(", ", unanswered) + ". Answer them, then, when they want the questions again, call " + tool
               + " again with the same arguments: only these forms are shown.";
    }

    /// @param given The argument: each element's answer as the user said it in the chat.
    /// @param candidates The candidate elements ([#candidates]).
    /// @return Each element's answer.
    /// @throws ToolRefusal for an element that isn't a candidate, or an answer that can't be read or is given as JSON
    /// ([#jsonRefusal]).
    static Map<String, Answer> choices(final Map<String, Object> given, final List<String> candidates) {
        return choices(given, candidates, null);
    }

    /// @param given      The argument: each element's answer as the user said it in the chat.
    /// @param candidates The candidate elements ([#candidates]).
    /// @param eachNamed  The scope of a group of several source types whose System/Name can be each one's, or null:
    ///                   named in the hint where its System/Name is given as JSON ([#jsonRefusal]).
    /// @return Each element's answer.
    /// @throws ToolRefusal for an element that isn't a candidate, or an answer that can't be read or is given as JSON.
    static Map<String, Answer> choices(final Map<String, Object> given,
                                       final List<String> candidates,
                                       final SourceTypeScope eachNamed) {
        final Map<String, Answer> out = new LinkedHashMap<>();
        for (final Map.Entry<String, Object> entry : NullSafe.map(given).entrySet()) {
            final String element = element(entry.getKey());
            if (!candidates.contains(element)) {
                throw new ToolRefusal(CHOICES_ARG + " names '" + entry.getKey() + "', which is not an EventSource "
                                      + "element asked here: give one of " + ToolText.list(candidates) + ".");
            }
            jsonRefusal(element, entry.getValue(), eachNamed).ifPresent(why -> {
                throw new ToolRefusal(CHOICES_ARG + " for " + element + ": " + why);
            });
            if (entry.getValue() != null && !JsonValues.text(entry.getValue()).isBlank()) {
                out.put(element, Answer.parse(JsonValues.text(entry.getValue())));
            }
        }
        return out;
    }

    /// @param given The argument: each element's answer as the user said it in the chat.
    /// @return The elements given null or a blank answer: an optional value the user left out (decided by the user
    /// 2026-12-14; blank too, as some clients drop a null).
    static Set<String> leftOut(final Map<String, Object> given) {
        final Set<String> out = new LinkedHashSet<>();
        NullSafe.map(given).forEach((element, answer) -> {
            if (answer == null || JsonValues.text(answer).isBlank()) {
                out.add(element(element));
            }
        });
        return out;
    }

    /// Takes out the mapping's common entries at the elements (optional values the user left out).
    ///
    /// @param mapping  A mapping, as JSON, changed in place.
    /// @param elements The elements below EventSource.
    static void remove(final Map<String, Object> mapping, final Collection<String> elements) {
        if (elements.isEmpty()) {
            return;
        }
        final List<Map<String, Object>> common = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        if (common.removeIf(entry -> elements.contains(element(JsonValues.text(entry.get("path")))))) {
            mapping.put("common", common);
        }
    }

    /// The table of optional values shown in the chat before the form (decided by the user 2026-12-14).
    ///
    /// @param optional The optional values ([Plan#optional]).
    /// @param headers  The sample parts' headers.
    /// @param fill     What the sample's records hold in each record field.
    /// @return The table, Markdown, with a heading line.
    static String table(final List<Extra> optional,
                        final EventSourceHeaders.Headers headers,
                        final SampleFill fill) {
        // A Written as column where a value is standardised (decided by the user 2026-12-17).
        final boolean standardised = optional.stream().anyMatch(extra -> !extra.proposed().written().isEmpty());
        final StringBuilder out = new StringBuilder("Optional EventSource values found (the schema doesn't require "
                                                    + "them):\n\n| EventSource element | From | Sample values | "
                                                    + "Filled in |"
                                                    + (standardised
                ? " Written as |\n|---|---|---|---|---|\n"
                : "\n|---|---|---|---|\n"));
        for (final Extra extra : optional) {
            final Answer answer = extra.proposed();
            final String samples;
            final String filled;
            if (answer.field() != null) {
                final Optional<List<String>> values = fill.values(answer.field());
                samples = values.map(list -> String.join(", ", list.stream()
                        .filter(Objects::nonNull)
                        .map(EventSourceForm::cut)
                        .distinct()
                        .limit(VALUES_SHOWN)
                        .toList())).orElse("");
                filled = values.map(list -> list.stream().filter(Objects::nonNull).count() + " of " + list.size()
                                            + " records").orElse("");
            } else if (answer.header() != null) {
                final Optional<EventSourceHeaders.Header> header = headers.named(answer.header());
                samples = header.map(found -> String.join(", ", found.values().keySet().stream()
                        .map(EventSourceForm::cut)
                        .limit(VALUES_SHOWN)
                        .toList())).orElse("");
                filled = header.map(found -> found.parts() + " of " + headers.parts() + " parts").orElse("");
            } else {
                samples = NullSafe.string(answer.value());
                filled = "every record";
            }
            out.append("| ").append(CatalogueTables.cell(extra.element()))
                    .append(" | ").append(CatalogueTables.cell(standardised
                            ? answer.sourceSaid()
                            : answer.said()))
                    .append(" | ").append(CatalogueTables.cell(samples))
                    .append(" | ").append(CatalogueTables.cell(filled)).append(" |");
            if (standardised) {
                out.append(" ").append(CatalogueTables.cell(answer.written().isEmpty()
                        ? "as read"
                        : String.join(", ", writtenValues(answer, headers, fill)))).append(" |");
            }
            out.append("\n");
        }
        return out.toString().stripTrailing();
    }

    /// The optional values whose source some sample parts or records lack, each asked a fallback in the optional
    /// values' form (decided by the user 2026-12-17; seen in chat 238: a classification header missing from 1 of 15
    /// parts left 151 of one stream's 515 events without one): a header missing from some parts, or a record field
    /// (and those tried after it) empty in some sampled records; not a value given, nor a source whose gaps can't be
    /// told.
    ///
    /// @param optional The optional values ([Plan#optional]).
    /// @param headers  The sample parts' headers.
    /// @param fill     What the sample's records hold in each record field.
    /// @return What each lacks, by element, e.g. `missing from 1 of 15 parts` or `empty in 3 of 40 sampled records`.
    static Map<String, String> optionalGaps(final List<Extra> optional,
                                            final EventSourceHeaders.Headers headers,
                                            final SampleFill fill) {
        final Map<String, String> out = new LinkedHashMap<>();
        for (final Extra extra : optional) {
            final Answer answer = extra.proposed();
            if (answer.value() != null) {
                continue;
            }
            if (answer.field() != null) {
                final List<String> fields = new ArrayList<>(List.of(answer.field()));
                fields.addAll(answer.orFields());
                valuesOf(fill, fields)
                        .filter(values -> values.contains(null))
                        .ifPresent(values -> out.put(extra.element(), "empty in " + values.stream()
                                .filter(Objects::isNull).count() + " of " + values.size() + SAMPLED_RECORDS));
            } else if (answer.header() != null) {
                headers.named(answer.header())
                        .filter(header -> header.parts() < headers.parts())
                        .ifPresent(header -> out.put(extra.element(), "missing from " + (headers.parts()
                                                                                         - header.parts()) + " of "
                                                                      + headers.parts() + " parts"));
            }
        }
        return out;
    }

    /// What the sample shows of the required values' sources, shown in the chat before their forms (decided by the
    /// user 2026-12-17: form wording short, the evidence said before the form, never in it). A row a source of a
    /// value (decided by the user 2026-12-17, seen in chat 237: a header's values in one row, what it was missing
    /// from in another, no source named): the element, the source as the forms' options name it (`Header
    /// 'Environment'`, `Record field 'host'`, `Header 'Org', standardised`), and its values each with its count,
    /// then where it is missing or empty, or what a standardised source writes. Why a row asks a fallback is said in
    /// its source's row, once; how well a set's child is filled ([Row#evidence]) is what its sources' rows say.
    ///
    /// @param rows The rows asked.
    /// @return The table, Markdown, with a heading line; empty where there is nothing to show.
    static Optional<String> sourcesTable(final List<Row> rows) {
        final Map<SourceRow, String> cells = new LinkedHashMap<>();
        for (final Row row : rows) {
            final String value = isPerType(row)
                    ? "System/Name (" + typeOf(row) + ")"
                    : row.element();
            final List<SourceRow> own = new ArrayList<>();
            row.options().stream()
                    .filter(option -> option.detail() != null && option.answer() != null)
                    .forEach(option -> {
                        final SourceRow key = new SourceRow(option.element() == null
                                ? value
                                : option.element(), sourceOf(option));
                        cells.putIfAbsent(key, option.detail());
                        own.add(key);
                    });
            if (row.fallbackWhy() != null) {
                foldWhy(cells, own, value, row.fallbackWhy());
            }
        }
        if (cells.isEmpty()) {
            return Optional.empty();
        }
        final List<String> lines = new ArrayList<>();
        cells.forEach((key, values) -> lines.add("| " + CatalogueTables.cell(key.element()) + " | "
                                                 + CatalogueTables.cell(key.source()) + " | "
                                                 + CatalogueTables.cell(values) + " |"));
        return Optional.of("What the sample shows of the required EventSource values:\n\n| EventSource element | "
                           + "Source | Sample values |\n|---|---|---|\n" + String.join("\n", lines));
    }

    // Why a row asks a fallback, said in the row of the source it names (e.g. `header 'Environment' is missing from 1
    // of 15 parts`), unless that row says it already; in a row of its own where it names no source of the row.
    private static void foldWhy(final Map<SourceRow, String> cells,
                                final List<SourceRow> own,
                                final String value,
                                final String why) {
        for (final SourceRow key : own) {
            final String named = lowerFirst(key.source()) + " ";
            if (why.startsWith(named)) {
                final String said = why.substring(named.length()).replaceFirst("^is ", "");
                final String values = cells.get(key);
                if (!values.contains(said)) {
                    cells.put(key, values.isEmpty()
                            ? said
                            : values + "; " + said);
                }
                return;
            }
        }
        cells.putIfAbsent(new SourceRow(value, ""), capitalised(why));
    }

    // An option's source as the table names it: where it reads its value, and whether it is standardised.
    private static String sourceOf(final Option option) {
        final String source = capitalised(option.answer().sourceSaid());
        return option.label().endsWith(EventSourceStandard.STANDARDISED)
                ? source + EventSourceStandard.STANDARDISED
                : source;
    }

    /// The table shown before the forms for a client over /mcp ([EventSourceAnswers#showing]): what the sample shows
    /// of the required values' sources, always (decided by the user 2026-12-17: every form's detail shown first, as
    /// in Stroom AI's chat), and the optional values' table where their form is asked.
    ///
    /// @param rows     The rows asked.
    /// @param optional The optional values' table, or null where their form isn't asked.
    /// @return The table; null where nothing is to be shown first.
    static String shownFirst(final List<Row> rows, final String optional) {
        final String sources = sourcesTable(rows).orElse(null);
        if (sources == null) {
            return optional;
        }
        return optional == null
                ? sources
                : sources + "\n\n" + optional;
    }

    private static String lowerFirst(final String text) {
        return text.isEmpty()
                ? text
                : Character.toLowerCase(text.charAt(0)) + text.substring(1);
    }

    private static String capitalised(final String text) {
        return text.isEmpty()
                ? text
                : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    /// @param count How many optional values the table shows.
    /// @return The form's options for them, accepting first; [#CHANGE_SOME] is the typed one.
    static List<String> optionalOptions(final int count) {
        return List.of("Accept all " + count, LEAVE_ALL);
    }

    /// @param count How many optional values the table shows.
    /// @return The form's fuller question for them.
    static String optionalDescription(final int count) {
        return "The table above lists " + count + " EventSource value" + (count == 1
                ? ""
                : "s") + " the schema doesn't require, found in the records or headers. Accept all, leave them all "
               + "out, or change some (say which and how).";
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

    /// What a standardised source writes over the sample, for the Sample values of its row in the table shown before
    /// the form ([#sourcesTable]): each value as written with its parts or records, the variants counted with their
    /// value (chat 240, 2026-12-18: the cell said the change, "'Contoso Limited' written as 'Contoso Ltd'", not the
    /// values).
    ///
    /// @param answer  The answer, its [Answer#written] the variants to their values.
    /// @param headers The sample parts' headers.
    /// @param fill    What the sample's records hold in each record field.
    /// @return The values as written, e.g. `Contoso Ltd (5 parts)`; the values written where the sample can't tell.
    static String writtenShown(final Answer answer,
                               final EventSourceHeaders.Headers headers,
                               final SampleFill fill) {
        final Map<String, String> written = answer.written();
        String out = null;
        if (answer.field() != null) {
            final List<String> fields = new ArrayList<>(List.of(answer.field()));
            fields.addAll(answer.orFields());
            out = fieldShown(writtenFill(fill, written), fields);
        } else if (answer.header() != null) {
            out = headers.named(answer.header())
                    .map(header -> {
                        final Map<String, Integer> values = new LinkedHashMap<>();
                        header.values().forEach((value, parts) -> values.merge(written.getOrDefault(value, value),
                                parts, Integer::sum));
                        return shown(new EventSourceHeaders.Header(header.name(), values, header.parts()),
                                headers.parts());
                    })
                    .orElse(null);
        }
        return out != null
                ? out
                : String.join(", ", new LinkedHashSet<>(written.values()));
    }

    /// The values a standardised source writes over the sample, for an optional value's Written as column ([#table]):
    /// each value the sample holds as written, once, in the sample's order (chat 240, 2026-12-18: "'Contoso Ltd'
    /// written as 'Contoso Limited'" doubled the column's name).
    ///
    /// @param answer  The answer, its [Answer#written] the variants to their values.
    /// @param headers The sample parts' headers.
    /// @param fill    What the sample's records hold in each record field.
    /// @return The values written; those the variants are written as where the sample can't tell.
    static List<String> writtenValues(final Answer answer,
                                      final EventSourceHeaders.Headers headers,
                                      final SampleFill fill) {
        final Map<String, String> written = answer.written();
        final Set<String> out = new LinkedHashSet<>();
        if (answer.field() != null) {
            valuesOf(fill, List.of(answer.field())).ifPresent(values -> values.stream()
                    .filter(Objects::nonNull)
                    .forEach(value -> out.add(cut(written.getOrDefault(value, value)))));
        } else if (answer.header() != null) {
            headers.named(answer.header()).ifPresent(header -> header.values().keySet()
                    .forEach(value -> out.add(cut(written.getOrDefault(value, value)))));
        }
        if (out.isEmpty()) {
            written.values().forEach(value -> out.add(cut(value)));
        }
        return List.copyOf(out);
    }

    // A record's fields as a standardised source writes them: each variant as its value.
    private static SampleFill writtenFill(final SampleFill fill, final Map<String, String> written) {
        return field -> fill.values(field).map(values -> values.stream()
                .map(value -> value == null
                        ? null
                        : written.getOrDefault(value, value))
                .toList());
    }

    /// @param written Values read, each to the value it is written as.
    /// @return Them in plain words, the variants of one value together, e.g.
    /// `'Contoso Limited' and 'CONTOSO LTD' written as 'Contoso Ltd'`.
    static String writtenSaid(final Map<String, String> written) {
        final Map<String, List<String>> byValue = new LinkedHashMap<>();
        written.forEach((variant, value) -> byValue.computeIfAbsent(value, ignored -> new ArrayList<>())
                .add("'" + cut(variant) + "'"));
        return byValue.entrySet().stream()
                .map(group -> joinedWithAnd(group.getValue()) + " written as '" + cut(group.getKey()) + "'")
                .collect(Collectors.joining("; "));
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
    /// @param written  Values read written as another (variant to the value written, [EventSourceStandard]), every
    ///                 other value written as read; none for a value written as read. Only with one record field or
    ///                 one header.
    record Answer(String field, String header, String value, List<String> orFields, Map<String, String> written) {

        /// @param field    A record field, or null.
        /// @param header   A stream meta header, or null.
        /// @param value    The fixed value or the fallback, or null.
        /// @param orFields The record fields tried after the field, or null for none.
        /// @param written  Values read written as another, or null for none.
        Answer {
            // Record fields named as the tools read them: white space normalised (FieldNames).
            field = FieldNames.normalise(field);
            orFields = NullSafe.list(orFields).stream().map(FieldNames::normalise).toList();
            written = Collections.unmodifiableMap(new LinkedHashMap<>(NullSafe.map(written)));
        }

        /// Every value written as read.
        ///
        /// @param field    A record field, or null.
        /// @param header   A stream meta header, or null.
        /// @param value    The fixed value or the fallback, or null.
        /// @param orFields The record fields tried after the field, or null for none.
        Answer(final String field, final String header, final String value, final List<String> orFields) {
            this(field, header, value, orFields, Map.of());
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
            final String whole = NullSafe.trim(text);
            final Map<String, String> written = new LinkedHashMap<>();
            final String given = writtenRead(whole, written);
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
            if (!written.isEmpty() && ((field == null) == (header == null) || !orFields.isEmpty())) {
                throw new ToolRefusal("EventSource answer '" + whole + "': " + WRITTEN + " goes with one record field "
                                      + "or one header");
            }
            return new Answer(field, header, value, orFields, written);
        }

        // The answer's text after its standardised values (WRITTEN, a JSON object of variant to value, then |), read
        // into written; the text as it is where it starts otherwise.
        private static String writtenRead(final String text, final Map<String, String> written) {
            if (!text.startsWith(WRITTEN + "{")) {
                return text;
            }
            final ToolJson.Decoded decoded;
            try {
                decoded = ToolJson.rawDecode(text, WRITTEN.length());
            } catch (final RuntimeException e) {
                throw new ToolRefusal("EventSource answer '" + text + "': " + WRITTEN + " is a JSON object of each "
                                      + "value read to the value written");
            }
            JsonValues.mapOrEmpty(decoded.value()).forEach((variant, value) -> {
                if (NullSafe.isBlankString(variant) || NullSafe.isBlankString(JsonValues.text(value))) {
                    throw new ToolRefusal("EventSource answer '" + text + "': " + WRITTEN + " holds an empty value");
                }
                written.put(variant, JsonValues.text(value));
            });
            final String rest = text.substring(decoded.end()).stripLeading();
            if (written.isEmpty() || !rest.startsWith(OR)) {
                throw new ToolRefusal("EventSource answer '" + text + "': " + WRITTEN + " is a JSON object of each "
                                      + "value read to the value written, then | and the field or header read");
            }
            return rest.substring(OR.length()).strip();
        }

        /// @return It as [#parse] reads it, a name that needs it quoted.
        String text() {
            final List<String> parts = new ArrayList<>();
            if (!written.isEmpty()) {
                parts.add(WRITTEN + ToolJson.dumps(written));
            }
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
            final String said = sourceSaid();
            return written.isEmpty()
                    ? said
                    : said + ", " + writtenSaid(written);
        }

        /// @return Where it reads its value from, in words, without what a standardised value writes.
        String sourceSaid() {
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
                    : new Answer(field, header, null, orFields, written);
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
            if (!written.isEmpty()) {
                // The variants written as their value, every other value as read (decided by the user 2026-12-17).
                entry.put("map", new LinkedHashMap<>(written));
                entry.put("keep_unmapped", true);
            }
            return entry;
        }
    }


    /// One row of the form.
    ///
    /// @param element     The element below EventSource, or a required element any one of whose children will do
    ///                    (`Device`), whose options each say the child they fill.
    /// @param options     Its candidates, the proposal first.
    /// @param typedTitle  The typed box's title.
    /// @param fallbackWhy Why the row asks a fallback with its source (e.g. `'host' is empty in 1 of 3 sampled
    ///                    records`), the typed text beside a record field its fallback; null where it asks none.
    /// @param typedAt     The element a typed value (another value) is written at: the row's element, or for
    ///                    `Device` its first child (`Device/HostName`).
    /// @param set         The set at least one of whose children will do (`Device`) this row is a question of, or
    ///                    null.
    /// @param other       The option taking a typed value (another value; for a set's own question, a value for its
    ///                    first child).
    /// @param evidence    How well the data fill a set's child, said (e.g. `the records' 'host' field fills it in 2
    ///                    of 3 sampled records`), or null; not in the table before the form, where each source's row
    ///                    says it ([EventSourceForm#sourcesTable]).
    /// @param typedElements For a set's own question, the elements a value typed for [#other] may be written at, the
    ///                    user choosing which beside the typed box ([#targets]), [#typedAt] first; none for others.
    record Row(String element,
               List<Option> options,
               String typedTitle,
               String fallbackWhy,
               String typedAt,
               String set,
               String other,
               String evidence,
               List<String> typedElements) {

        /// @param element       The element below EventSource, or a required element any one of whose children will
        ///                      do.
        /// @param options       Its candidates, the proposal first.
        /// @param typedTitle    The typed box's title.
        /// @param fallbackWhy   Why the row asks a fallback with its source, or null.
        /// @param typedAt       The element a typed value is written at, unless another of [#typedElements] is
        ///                      chosen.
        /// @param set           The set this row is a question of, or null.
        /// @param other         The option taking a typed value.
        /// @param evidence      How well the data fill a set's child, said, or null.
        /// @param typedElements The elements a typed value may be written at, or null for none.
        Row {
            typedElements = NullSafe.list(typedElements);
        }

        /// A row whose typed value is written at [#typedAt] only.
        ///
        /// @param element     The element below EventSource, or a required element any one of whose children will do.
        /// @param options     Its candidates, the proposal first.
        /// @param typedTitle  The typed box's title.
        /// @param fallbackWhy Why the row asks a fallback with its source, or null.
        /// @param typedAt     The element a typed value is written at.
        /// @param set         The set this row is a question of, or null.
        /// @param other       The option taking a typed value.
        /// @param evidence    How well the data fill a set's child, said, or null.
        Row(final String element,
            final List<Option> options,
            final String typedTitle,
            final String fallbackWhy,
            final String typedAt,
            final String set,
            final String other,
            final String evidence) {
            this(element, options, typedTitle, fallbackWhy, typedAt, set, other, evidence, List.of());
        }

        /// A row of one element, in no set.
        ///
        /// @param element     The element below EventSource.
        /// @param options     Its candidates, the proposal first.
        /// @param typedTitle  The typed box's title.
        /// @param fallbackWhy Why the row asks a fallback with its source, or null.
        /// @param typedAt     The element a typed value is written at.
        Row(final String element,
            final List<Option> options,
            final String typedTitle,
            final String fallbackWhy,
            final String typedAt) {
            this(element, options, typedTitle, fallbackWhy, typedAt, null, OTHER, null);
        }

        /// A row of one element.
        ///
        /// @param element     The element below EventSource.
        /// @param options     Its candidates, the proposal first.
        /// @param typedTitle  The typed box's title.
        /// @param fallbackWhy Why the row asks a fallback with its source, or null.
        Row(final String element, final List<Option> options, final String typedTitle, final String fallbackWhy) {
            this(element, options, typedTitle, fallbackWhy, element);
        }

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

        /// @param chosen The label of the option chosen, or another value.
        /// @return The element the answer is written at: the option's, else [#typedAt].
        String at(final String chosen) {
            return at(chosen, null);
        }

        /// @param chosen The label of the option chosen, or another value.
        /// @param target Which of [#typedElements] the user chose a typed value is for, or null.
        /// @return The element the answer is written at: the option's, else the target chosen for a value typed, else
        /// [#typedAt].
        String at(final String chosen, final String target) {
            return options.stream()
                    .filter(option -> option.label().equals(chosen) && option.element() != null)
                    .map(Option::element)
                    .findFirst()
                    .orElse(target != null && typedElements.contains(target)
                            ? target
                            : typedAt);
        }

        /// @return The options showing the typed box as well as [#other]: those whose typed text is their fallback
        /// (a header, or a record field in a row asking a fallback). One already carrying its fallback (e.g. `Header
        /// 'Environment', else 'Production'`) doesn't, where the row offers its source alone to type another beside
        /// (decided by the user 2026-12-16, seen in chat 229).
        List<String> revealing() {
            return options.stream()
                    .filter(option -> option.answer() != null
                                      && (option.answer().header() != null
                                          || asksFallback() && option.answer().field() != null)
                                      && !(option.answer().value() != null && offersAlone(option.answer())))
                    .map(Option::label)
                    .toList();
        }

        /// @return The options showing the typed box ([#revealing]) whose source some parts or sampled records lack,
        /// for a required value, by label: what typing no fallback leaves without a value (e.g. `leaves 1 part without
        /// a value`). Their fallback is required (decided by the user 2026-12-16; seen in chat 231: a header missing
        /// from 1 of 15 parts accepted with its fallback blank). One carrying its own fallback isn't among them.
        Map<String, String> fallbacksNeeded() {
            final List<String> revealing = revealing();
            final Map<String, String> out = new LinkedHashMap<>();
            options.stream()
                    .filter(option -> option.lacking() != null && revealing.contains(option.label()))
                    .forEach(option -> out.put(option.label(), option.lacking()));
            return out;
        }

        // Whether an option reads the answer's sources with no fallback.
        private boolean offersAlone(final Answer answer) {
            final Answer alone = new Answer(answer.field(), answer.header(), null, answer.orFields());
            return options.stream().anyMatch(option -> alone.equals(option.answer()));
        }

        /// @return True where an option comes from the data or the user (a record field, a header, a value given or
        /// drafted), not only the agent's suggestions or a typed value.
        boolean hasOwnOption() {
            return options.stream().anyMatch(option -> option.answer() != null && !option.suggested());
        }

        /// @param replaced Its options.
        /// @return The row with the options given.
        Row withOptions(final List<Option> replaced) {
            return new Row(element, List.copyOf(replaced), typedTitle, fallbackWhy, typedAt, set, other, evidence,
                    typedElements);
        }

        // The row as a question of a set: its leave-out option before another value, how well the data fill it.
        Row inSet(final String in, final String said) {
            final List<Option> out = new ArrayList<>(options);
            out.add(new Option(Consent.LEAVE_OUT, null));
            return new Row(element, List.copyOf(out), typedTitle, fallbackWhy, typedAt, in, other, said,
                    typedElements);
        }

        /// @param chosen The agent's choice ([#CHOICES_ARG]) given before the row's form was shown, as a suggestion
        ///               of the element it fills.
        /// @return The row with it first, its default (decided by the user 2026-12-16): labelled as the agent's
        /// suggestions are ([#withProposals]), or the row's option giving the same answer moved first.
        Row withFirst(final Proposal chosen) {
            final boolean child = !chosen.element().equals(element);
            final List<Option> out = new ArrayList<>(options);
            final Optional<Option> same = out.stream()
                    .filter(option -> option.answer() != null && option.answer().equals(chosen.answer())
                                      && Objects.equals(option.element(), child
                            ? chosen.element()
                            : option.element()))
                    .findFirst();
            if (same.isPresent()) {
                out.remove(same.get());
                out.addFirst(same.get());
            } else {
                out.addFirst(new Option((child
                        ? chosen.element() + ": "
                        : "") + chosen.label(), chosen.answer(), child
                        ? chosen.element()
                        : null, chosen.why(), chosen.suggested(), chosen.lacking(), chosen.detail()));
            }
            return withOptions(distinct(out)).fallbackTitled();
        }

        /// @param proposals The agent's suggestions for the row ([#PROPOSALS_ARG]), each with the element it fills.
        /// @return The row with them after its own options and before leaving it out or typing a value (one the same
        /// as an option of its own left out).
        Row withProposals(final List<Proposal> proposals) {
            final List<Option> out = new ArrayList<>(options);
            int at = 0;
            while (at < out.size() && out.get(at).answer() != null) {
                at++;
            }
            for (final Proposal proposal : proposals) {
                final boolean child = !proposal.element().equals(element);
                final String label = (child
                        ? proposal.element() + ": "
                        : "") + proposal.label();
                if (out.stream().noneMatch(option -> option.answer() != null
                                                     && option.answer().equals(proposal.answer())
                                                     && Objects.equals(option.element(), child
                        ? proposal.element()
                        : option.element()))) {
                    out.add(at++, new Option(label, proposal.answer(), child
                            ? proposal.element()
                            : null, proposal.why(), proposal.suggested(), proposal.lacking(),
                            proposal.detail()));
                }
            }
            return withOptions(distinct(out)).fallbackTitled();
        }

        // The row, its typed box titled as the fallback where an option it reveals needs one typed (a suggested header
        // some parts lack; chat 240, 2026-12-18: titled "Type another generator", it read as another value's box).
        private Row fallbackTitled() {
            if (set != null || asksFallback() || fallbacksNeeded().isEmpty()) {
                return this;
            }
            return new Row(element, options, EventSourceForm.typedTitle(element, false, true), fallbackWhy, typedAt,
                    set, other, evidence, typedElements);
        }
    }


    /// One candidate of a row.
    ///
    /// @param label     As the form shows it.
    /// @param answer    What it writes.
    /// @param element   The element it fills, where its row is a required element's any one of whose children will
    ///                  do (`Device/Name` of `Device`); null for its row's own.
    /// @param why       A one-line reason (the agent's for a suggestion), or null.
    /// @param suggested True where it is the agent's suggested value, not from the data.
    /// @param lacking   For a required value's source some parts or sampled records lack, with no fallback of its own,
    ///                  what it leaves without a value (e.g. `leaves 1 part without a value`); else null.
    /// @param detail    What the sample shows of its source, or what it writes, for the table shown before the form,
    ///                  not the form, its source named there ([EventSourceForm#sourcesTable]) (e.g. `a (8 parts), b
    ///                  (6 parts)`); null for none.
    record Option(String label,
                  Answer answer,
                  String element,
                  String why,
                  boolean suggested,
                  String lacking,
                  String detail) {

        /// An option with nothing for the table shown before the form.
        ///
        /// @param label     As the form shows it.
        /// @param answer    What it writes.
        /// @param element   The element it fills, or null for its row's own.
        /// @param why       A one-line reason, or null.
        /// @param suggested True where it is the agent's suggested value.
        /// @param lacking   What its source leaves without a value, or null.
        Option(final String label,
               final Answer answer,
               final String element,
               final String why,
               final boolean suggested,
               final String lacking) {
            this(label, answer, element, why, suggested, lacking, null);
        }

        /// An option lacking nothing.
        ///
        /// @param label     As the form shows it.
        /// @param answer    What it writes.
        /// @param element   The element it fills, or null for its row's own.
        /// @param why       A one-line reason, or null.
        /// @param suggested True where it is the agent's suggested value.
        Option(final String label,
               final Answer answer,
               final String element,
               final String why,
               final boolean suggested) {
            this(label, answer, element, why, suggested, null);
        }

        /// An option of the data.
        ///
        /// @param label  As the form shows it.
        /// @param answer What it writes.
        Option(final String label, final Answer answer) {
            this(label, answer, null, null, false);
        }

        // The option filling a child of its row's element, its label saying which.
        Option at(final String child, final boolean prefixed) {
            return new Option(prefixed && !label.startsWith(child + ": ")
                    ? child + ": " + label
                    : label, answer, child, why, suggested, lacking, detail);
        }

        // The option, its source lacking in some parts or records as said (null for none).
        Option lacks(final String said) {
            return new Option(label, answer, element, why, suggested, said, detail);
        }

        /// @return Where it comes from, as the form marks it: `records`, `header`, `suggested`, or null for a value
        /// given or drafted.
        String source() {
            if (answer == null) {
                return null;
            }
            if (answer.field() != null) {
                return "records";
            }
            if (answer.header() != null) {
                return "header";
            }
            return suggested
                    ? "suggested"
                    : null;
        }

        /// @return Its bare value, where it writes a fixed one; else null.
        String value() {
            return answer != null && answer.field() == null && answer.header() == null
                    ? answer.value()
                    : null;
        }
    }


    /// A value the agent suggests for a required element ([#PROPOSALS_ARG]), checked against the sample.
    ///
    /// @param element   The element it fills (for `Device`, the child named, else `Device/HostName`).
    /// @param answer    What it writes.
    /// @param why       The agent's short reason, with what the sample shows of it.
    /// @param suggested True where it is a plain value (not from the data).
    /// @param lacking   What its source, some parts or sampled records lacking it, leaves without a value; else null
    ///                  ([Option#lacking]).
    /// @param labelled  Its label where it is a header alone, as the row's own header options are labelled
    ///                  ([#headerLabel]); null to say its answer.
    /// @param detail    What the sample shows of its source, for the table shown before the form ([Option#detail]),
    ///                  or null.
    record Proposal(String element,
                    Answer answer,
                    String why,
                    boolean suggested,
                    String lacking,
                    String labelled,
                    String detail) {

        /// A suggestion with its label made from its answer and nothing for the table shown before the form.
        ///
        /// @param element   The element it fills.
        /// @param answer    What it writes.
        /// @param why       The agent's short reason, with what the sample shows of it.
        /// @param suggested True where it is a plain value (not from the data).
        /// @param lacking   What its source leaves without a value; else null.
        Proposal(final String element,
                 final Answer answer,
                 final String why,
                 final boolean suggested,
                 final String lacking) {
            this(element, answer, why, suggested, lacking, null, null);
        }

        /// A suggestion whose source lacks nothing, or can't be told to.
        ///
        /// @param element   The element it fills.
        /// @param answer    What it writes.
        /// @param why       The agent's short reason, or null.
        /// @param suggested True where it is a plain value.
        Proposal(final String element, final Answer answer, final String why, final boolean suggested) {
            this(element, answer, why, suggested, null);
        }

        /// @return The option's label: where it comes from, a plain value marked as suggested.
        String label() {
            if (labelled != null) {
                return labelled;
            }
            final String said = answer.said();
            final String text = Character.toUpperCase(said.charAt(0)) + said.substring(1);
            return suggested
                    ? "'" + cut(answer.value()) + "'" + SUGGESTED
                    : text;
        }
    }


    // A set's child's row, with how well the data fill it.
    private record ChildRow(Row row, Filled filled) {

    }


    // How well the data fill an element: the share of the sample, and said.
    private record Filled(double share, String said) {

    }


    /// The agent's suggestions, checked ([#proposals]).
    ///
    /// @param byRow     Each row's suggestions, by its element (`Device` for its children's).
    /// @param namesEach A group's System/Name suggested for each of its source types, by source type; none where not.
    record Proposals(Map<String, List<Proposal>> byRow, Map<String, String> namesEach) {

        /// No suggestions.
        static final Proposals NONE = new Proposals(Map.of(), Map.of());

        /// @return True where there is none.
        boolean isEmpty() {
            return byRow.isEmpty() && namesEach.isEmpty();
        }

        /// @param row A row's element.
        /// @return Its suggestions.
        List<Proposal> of(final String row) {
            return byRow.getOrDefault(row, List.of());
        }

        /// @param names A group's System/Name for each of its source types, by source type.
        /// @return The suggestions with those names suggested, over any suggested before.
        Proposals withNamesEach(final Map<String, String> names) {
            final Map<String, String> all = new LinkedHashMap<>(namesEach);
            all.putAll(names);
            return new Proposals(byRow, all);
        }
    }


    /// An EventSource element that isn't required, with what the draft found for it (decided by the user 2026-12-14):
    /// shown in the chat's table, accepted, left out or changed as a whole, never a row of the form.
    ///
    /// @param element     The element below EventSource.
    /// @param proposed    What accepting it writes.
    /// @param fromRecords True where a record field alone fills it, as drafted: accepted, the draft is kept; left out,
    ///                    its entries are taken out.
    record Extra(String element, Answer proposed, boolean fromRecords) {

    }


    /// An EventSource element the schema requires a value at.
    ///
    /// @param element  The element below EventSource, e.g. `System/Name` or `Device`.
    /// @param row      The element its row asks: itself, or for an element any one of whose children will do, its
    ///                 first candidate child.
    /// @param children For an element any one of whose children will do, those children that fill it (the candidate
    ///                 leaves directly below it, read from the schema); none for a leaf.
    record Required(String element, String row, List<String> children) {

        Required {
            children = List.copyOf(children);
        }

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
    /// @param optional    The elements that aren't required with something found for them, in the candidates' order:
    ///                    not rows (none where there is no schema to tell).
    record Plan(List<Row> rows, Map<String, Answer> settled, List<String> fromRecords, List<Extra> optional) {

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
    // empties: what each source read, empty in some sampled records, leaves without a value ([Option#lacking]).
    private record Fallback(String required, String why, List<Option> proposals, Map<List<String>, String> empties) {

    }


    // A row of the table of the required values' sources ([#sourcesTable]): the element, and the source as named.
    private record SourceRow(String element, String source) {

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
