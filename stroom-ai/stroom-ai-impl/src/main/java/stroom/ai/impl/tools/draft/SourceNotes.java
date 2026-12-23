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

package stroom.ai.impl.tools.draft;

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.CatalogueFromMapping;
import stroom.ai.impl.tools.catalogue.CatalogueKept;
import stroom.ai.impl.tools.catalogue.DocumentedFlags;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.catalogue.Way;
import stroom.ai.impl.tools.generation.EventRule;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.sample.PositionalColumns;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.EventSchema.Child;
import stroom.util.shared.NullSafe;

import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// Source notes: what the user's vendor or event reference documentation says about a source, kept so the tools use
/// it.
///
/// record_source_notes keeps the documents themselves verbatim (Documentation docs `<feed> - Reference - <title>`,
/// to read and search later) and the notes condensed from them: a field dictionary (each source field's meaning, its
/// codes, the event-logging element it belongs in); catalogue_event_types keeps the catalogue of event types
/// beside it (stroom-ai/DESIGN.md, Event type catalogue: each event type, how its records are recognised, and what
/// it is in event-logging terms). The notes doc carries them as a block ([#block]) the tools read back
/// ([#readNotes]):
///
/// - draft_translation_mapping builds its draft from them ([#applyToDraft]): fields where the dictionary puts them,
///   one rule per way of recognising each event type ([CatalogueTranslation]), then the catch-all's;
/// - build_translation_xslt checks a mapping against the catalogue ([#checkMapping]), so a rule that contradicts it
///   is reported;
/// - write_documentation lists each source field with the documentation's meaning and codes.
///
/// The notes are maps and lists as JSON reads them: `fields` (each `field`, `meaning`, `type`, `example`,
/// `event_logging_path`, `values`), the catalogue ([#CATALOGUE_KEYS]), `documents` and `references`.
public final class SourceNotes {


    // What a draft entry read from a field's own values, kept when a note maps the field elsewhere.
    private static final List<String> KEPT_FROM_VALUES = List.of("time_format", "timezone");
    private static final Pattern BLOCK = Pattern.compile("<!-- stroom-mcp source notes\n(.*?)\n-->", Pattern.DOTALL);
    private static final Pattern SUCCESS = Pattern.compile(
            "\\b(success|succeeded|successful|ok|allow(ed)?|accept(ed)?|granted|pass(ed)?)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern FAILURE = Pattern.compile(
            "\\b(fail(ed|ure)?|denied|den(y|ies)|reject(ed)?|block(ed)?|error|invalid|locked)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final String DATA = "Data";
    private static final Set<String> NOT_ACTIONS = Set.of("TypeId", "Description", "Classification", "Purpose",
            DATA);
    private static final Set<String> ALLOW_OR_DENY = Set.of("allow", "allowed", "accept", "permit", "deny",
            "denied", "block", "blocked", "drop", "reject", "traffic");
    private static final String UNKNOWN = "Unknown";
    /// The names of a pattern's capture groups, each a field of its records (the user, an address), read by an
    /// extract entry.
    public static final String NAMES = "names";
    /// The reason a dropped event type's drop rule gives.
    public static final String DROPPED_REASON = "the user said to leave these untranslated";
    /// The catalogue's event types (the contract's `event_types`).
    public static final String EVENT_TYPES = "event_types";
    /// The catalogue's catch-all (`catch_all`): its status, and the agreement for its records (`allow_unknown`).
    public static final String CATCH_ALL = "catch_all";
    /// The keys of the source notes' JSON block that hold the catalogue.
    public static final List<String> CATALOGUE_KEYS = List.of(EVENT_TYPES, CATCH_ALL, "scope",
            Catalogue.CHECKED_FEEDS, Catalogue.KEPT_UNKNOWN);
    /// In what [#applyToDraft] returns: true when the rules are the catalogue's.
    public static final String CATALOGUED = "catalogued";
    /// The notes' key for the user's answers of which value key of each old/new list holds the value before the change:
    /// the list's name ([NameValueLists#nestedName] for a list inside an array's items) to its key. Put there by the
    /// draft's tool from the build's record; never in the user's documentation.
    public static final String CHANGE_SIDES = "change_sides";
    /// The notes' key for the `events` rules of the build's existing mapping, whose names a re-draft from the catalogue
    /// keeps for the rules the build already has ([KeptRuleNames]). Put there by the draft's tool from the build's
    /// latest mapping ([#withExistingRules]); never in the user's documentation.
    public static final String EXISTING_RULES = "existing_rules";
    /// The notes' key for the build's existing mapping's own `drop_when` entries: neither the catalogue's
    /// ([#DROPPED_REASON]) nor a format's (a header line's, [VariantDrafts#HEADER_LINE_REASON]), which a draft writes
    /// again itself. A re-draft from the catalogue keeps them ([CatalogueTranslation]). Put there by the draft's tool
    /// with [#EXISTING_RULES]; never in the user's documentation.
    public static final String EXISTING_DROPS = "existing_drops";
    /// The notes' key for the pipeline's stringTruncateLength (the length processing cuts a JSON input's strings
    /// at): a draft from the catalogue counts the records its own drop rules drop over them cut so, as the
    /// catalogue's check does. Put there by the draft's tool ([#withStringCut]); never in the user's documentation.
    public static final String STRING_CUT = "string_cut";
    /// The notes' key for the fields the plain draft leaves out of every rule on purpose (held texts read into their
    /// parts, the other paths of held-XML nodes, a wrapped line, a record key): a draft from the catalogue leaves
    /// them out of its rules' Data too, so its note ("The text itself isn't mapped") and its mapping agree. Put
    /// there by the draft ([#withNotMapped]); never in the user's documentation.
    public static final String NOT_MAPPED = "not_mapped";
    /// The notes' key for the texts of the vendor documents kept with the build (its `<feed> - Reference - <title>`
    /// docs): a draft from the catalogue reads the fields of their example events for an event type no sampled record
    /// has ([DocumentedFields]). Put there by the draft's tool ([#withDocumentTexts]); never in the user's
    /// documentation.
    public static final String DOCUMENT_TEXTS = "document_texts";
    /// The notes' key for the record fields the documentation's field labels were aligned with (the label-to-field
    /// lookup of the catalogue's documented step): read for an event type no sampled record has ([DocumentedFields]).
    /// Put there by the draft's tool ([#withDocumented]); never in the user's documentation.
    public static final String DOCUMENTED_LABEL_FIELDS = "documented_label_fields";
    /// The notes' key for the texts of the documentation's pristine examples (each read as a record of the feed in
    /// the catalogue's documented step). Put there by the draft's tool ([#withDocumented]).
    public static final String DOCUMENTED_EXAMPLES = "documented_examples";
    /// The notes' key for the fields the documentation's pristine examples name, as the feed's records are read; there
    /// once the documentation was aligned, when a field an event type kept from it reads must be one the records or
    /// these name. Put there by the draft's tool ([#withDocumentedExampleFields]).
    public static final String DOCUMENTED_EXAMPLE_FIELDS = "documented_example_fields";
    /// The notes' key for the event types whose Description is their description as fixed text in place of their
    /// records' message: the user chose the vendor's description, or one drawing on both, over the message logged
    /// (the catalogue's documented step). Put there by the draft's tool ([#withFixedDescriptions]).
    public static final String FIXED_DESCRIPTIONS = "fixed_descriptions";
    /// The documented event types kept with a value other documented types share and no field given that tells them
    /// apart ([DocumentedFlags#sharedValues]): never translated by the shared value alone, their ways of it left out
    /// of the draft's rules (said in the result's [#SHARED_VALUES_LEFT_OUT]). Put there by the draft's tool
    /// ([#withSharedValues]).
    public static final String SHARED_VALUES = "shared_values";
    /// The documented event types whose ways by a shared value alone the draft left out.
    public static final String SHARED_VALUES_LEFT_OUT = "shared_values_left_out";
    /// The key of a field dictionary entry giving the field's column, from 1, where the columns are read by position
    /// (a positional Data Splitter): the draft names that column by the entry's field.
    public static final String COLUMN = "column";
    private static final String EVENT_DETAIL = "EventDetail/";

    private SourceNotes() {
        // Static methods only.
    }

    /// @param value A dictionary entry's column, as given or kept.
    /// @return It as a whole number from 1, or null when it isn't one.
    public static Integer column(final Object value) {
        if (value instanceof final Number number) {
            return number.doubleValue() == number.intValue() && number.intValue() >= 1
                    ? number.intValue()
                    : null;
        }
        final String text = NullSafe.string(value == null
                ? null
                : String.valueOf(value)).strip();
        if (!text.matches("[1-9][0-9]{0,8}")) {
            return null;
        }
        return Integer.parseInt(text);
    }

    /// The columns the user's or vendor's column list names (the field dictionary's entries with a [#COLUMN]), for
    /// a record whose columns are read by position.
    ///
    /// @param notes The source notes, or null.
    /// @return Each column's name by its position, from 1 (the first entry for a column given twice); empty for none.
    public static Map<Integer, String> columnNames(final Map<String, Object> notes) {
        final Map<Integer, String> names = new LinkedHashMap<>();
        if (notes == null) {
            return names;
        }
        for (final Map<String, Object> field : JsonValues.maps(notes.get("fields"))) {
            final Integer column = column(field.get(COLUMN));
            final String name = text(field.get("field"));
            if (column != null && !name.isBlank() && PositionalColumns.nameProblem(name) == null
                && !names.containsValue(name)) {
                names.putIfAbsent(column, name);
            }
        }
        return names;
    }

    /// @param notes The notes.
    /// @return The block a notes doc carries them in, for the tools to read back: an HTML comment holding them as
    /// JSON, indented by one.
    public static String block(final Map<String, Object> notes) {
        return "<!-- stroom-mcp source notes\n" + ToolJson.dumps(notes, 1) + "\n-->";
    }

    /// @param text A notes doc's text, or null.
    /// @return The notes its block holds, or null when it has none, or it isn't a JSON object.
    @SuppressWarnings("unchecked")
    public static Map<String, Object> readNotes(final String text) {
        final Matcher found = BLOCK.matcher(NullSafe.string(text));
        if (!found.find()) {
            return null;
        }
        try {
            return ToolJson.loads(found.group(1)) instanceof final Map<?, ?> notes
                    ? (Map<String, Object>) notes
                    : null;
        } catch (final RuntimeException e) {
            return null;
        }
    }

    /// @param values A field's codes and what each means, from the documentation.
    /// @return The codes as Outcome/Success values (`true` or `false`), when the meaning of every code says
    /// success or failure; else null.
    public static Map<String, String> outcomeMap(final Map<String, String> values) {
        final Map<String, String> out = new LinkedHashMap<>();
        values.forEach((code, meaning) -> {
            if (FAILURE.matcher(meaning).find()) {
                out.put(code, "false");
            } else if (SUCCESS.matcher(meaning).find()) {
                out.put(code, "true");
            }
        });
        return !out.isEmpty() && out.size() == values.size()
                ? out
                : null;
    }

    /// The fields' event-logging paths the schema doesn't have, each left out of the notes it was given in, so a draft
    /// from them maps nothing to an element that doesn't exist. Otherwise paths such as
    /// EventSource/Client/Device/IpAddress are copied into the draft, each then costing schema lookups to put right.
    ///
    /// @param schema The event-logging schema of the build's version.
    /// @param fields The field notes given; an invalid `event_logging_path` is removed from its note.
    /// @return For each path left out, the field, the path, and why (what the schema allows where it stops).
    public static List<Map<String, Object>> withoutUnknownPaths(final EventSchema schema,
                                                                final List<Map<String, Object>> fields) {
        final List<Map<String, Object>> problems = new ArrayList<>();
        for (final Map<String, Object> field : fields) {
            final String path = ToolText.strip(text(field.get("event_logging_path")).strip(), "/");
            if (path.isEmpty()) {
                continue;
            }
            try {
                schema.resolve(path);
            } catch (final IllegalArgumentException e) {
                final Map<String, Object> problem = new LinkedHashMap<>();
                problem.put("field", text(field.get("field")));
                problem.put("event_logging_path", path);
                problem.put("problem", e.getMessage());
                problems.add(problem);
                field.remove("event_logging_path");
            }
        }
        return problems;
    }

    /// What a catalogue event's `affected_as` names under its action element: the object acted on (`User`,
    /// `File`, `Document`, `Group`...), with the leaf the affected field's value goes in (its `Id`, else `Name`,
    /// `Path` or `Title`) when only the object is named.
    ///
    /// @param schema     The event-logging schema.
    /// @param detail     The event's `event_detail`, e.g. `Delete`.
    /// @param affectedAs The event's `affected_as`, e.g. `User` or `User/Name`.
    /// @return The path below the action element, e.g. `User/Id`.
    /// @throws IllegalArgumentException saying what the action element holds, when it has no such object.
    public static String affectedPath(final EventSchema schema, final String detail, final String affectedAs) {
        final String element = ToolText.strip(NullSafe.string(detail).strip(), "/");
        final String given = ToolText.strip(NullSafe.string(affectedAs).strip(), "/");
        final List<Child> chain;
        try {
            chain = schema.resolve(EVENT_DETAIL + element + "/" + given);
        } catch (final IllegalArgumentException e) {
            final List<String> holds = schema.children(schema.resolve(EVENT_DETAIL + element).getLast().decl())
                    .stream()
                    .map(Child::name)
                    .filter(name -> !"Data".equals(name))
                    .toList();
            throw new IllegalArgumentException("affected_as '" + given + "' isn't under " + element + ", which "
                                               + "holds " + String.join(", ", holds), e);
        }
        if (schema.isLeaf(chain.getLast().decl())) {
            return given;
        }
        for (final String leaf : List.of("Id", "Name", "Path", "Title")) {
            if (schema.hasPath(EVENT_DETAIL + element + "/" + given + "/" + leaf)) {
                return given + "/" + leaf;
            }
        }
        // Told only to name a leaf, an agent guesses several times before finding one.
        final List<String> leaves = new ArrayList<>();
        leaves(schema, chain.getLast().decl(), given, 3, leaves);
        throw new IllegalArgumentException("affected_as '" + given + "' under " + element + " has no Id, Name, Path "
                                           + "or Title for the affected field's value: name its leaf, one of "
                                           + String.join(", ", leaves.subList(0, Math.min(12, leaves.size()))));
    }

    // The leaf paths below an element, to a depth, Data aside.
    private static void leaves(final EventSchema schema,
                               final Element decl,
                               final String at,
                               final int depth,
                               final List<String> out) {
        for (final Child child : schema.children(decl)) {
            if ("Data".equals(child.name())) {
                continue;
            }
            final String path = at + "/" + child.name();
            if (schema.isLeaf(child.decl())) {
                out.add(path);
            } else if (depth > 1) {
                leaves(schema, child.decl(), path, depth - 1, out);
            }
        }
    }

    /// Why an event's `event_detail` can't be its action element: it must be an EventDetail action element that
    /// takes Data (where the draft puts the event's other fields), so Network needs its action (Network/Permit).
    ///
    /// @param schema The event-logging schema.
    /// @param detail The event's `event_detail`, e.g. `Authenticate` or `Network/Permit`, or null.
    /// @return Why it can't be, or null when it can (or none is given).
    public static String detailProblem(final EventSchema schema, final String detail) {
        final String given = ToolText.strip(NullSafe.string(detail).strip(), "/");
        if (given.isEmpty()) {
            return null;
        }
        final List<String> top = schema.children(schema.resolve("EventDetail").getLast().decl()).stream()
                .map(Child::name)
                .filter(name -> !NOT_ACTIONS.contains(name))
                .toList();
        List<Child> chain;
        try {
            final List<Child> resolved = schema.resolve("EventDetail/" + given);
            // Below EventDetail.
            chain = resolved.subList(1, resolved.size());
        } catch (final IllegalArgumentException e) {
            chain = null;
        }
        final List<String> steps = NullSafe.list(chain).stream().map(Child::name).toList();
        final int data = steps.indexOf(DATA);
        if (data > 0) {
            // Data below an action element (Network/Data: the schema lets an element hold Data, and Data holds Data):
            // values kept, never the action (otherwise it is refused only once the translation is built).
            final String parent = String.join("/", steps.subList(0, data));
            final String parentProblem = detailProblem(schema, parent);
            return "'" + given + "' is not an EventDetail action element: Data holds values kept as Data, not what "
                   + "happened. " + (parentProblem != null
                    ? parentProblem
                    : "Give " + parent + " as the event_detail.");
        }
        if (chain == null || chain.isEmpty() || NOT_ACTIONS.contains(chain.getFirst().name())) {
            final String hint = ALLOW_OR_DENY.contains(given.split("/")[0].toLowerCase(Locale.ROOT))
                    ? " A connection allowed or denied is Network/Permit or Network/Deny."
                    : "";
            return "'" + given + "' is not an EventDetail action element." + hint + " The action elements: "
                   + String.join(", ", top);
        }
        List<String> below = schema.children(chain.getLast().decl()).stream().map(Child::name).toList();
        if (!below.contains("Data") || chain.stream().map(Child::name).toList().equals(List.of("Network"))) {
            // Network's action is an element of its own (Permit, Deny, Connect...); v4 lets Network hold Data as
            // well.
            below = below.stream().filter(name -> !"Data".equals(name)).toList();
            return "'" + given + "' needs its action below it: " + String.join(", ", below.stream()
                    .limit(12)
                    .map(name -> given + "/" + name)
                    .toList());
        }
        return null;
    }

    /// The values the schema allows as an action element's Action, when it holds an enumeration there. Otherwise "Add
    /// member to role" and "MFA" could be confirmed as Authorise and Authenticate Actions, which the schema doesn't
    /// allow; the draft then writes Modify and the build refuses it as not what was confirmed.
    ///
    /// @param schema The event-logging schema.
    /// @param detail The event's `event_detail`, e.g. `Authorise`, or null.
    /// @return The Action values allowed, in the schema's order; null when the element has no Action, or its Action
    /// is not an enumeration (any text is allowed).
    public static List<String> allowedActions(final EventSchema schema, final String detail) {
        final String given = ToolText.strip(NullSafe.string(detail).strip(), "/");
        if (given.isEmpty() || !schema.hasPath(EVENT_DETAIL + given + "/Action")) {
            return null;
        }
        return schema.enumeration(schema.resolve(EVENT_DETAIL + given + "/Action").getLast().decl());
    }

    /// An event's Action as the schema spells it: the allowed value it names, ignoring case (`logon` is `Logon`).
    ///
    /// @param schema The event-logging schema.
    /// @param detail The event's `event_detail`.
    /// @param action The event's `action`, or null.
    /// @return The allowed value it names; the action as given when the schema allows any text there (or the element
    /// has no Action); empty when the schema's enumeration doesn't hold it.
    public static Optional<String> allowedAction(final EventSchema schema, final String detail, final String action) {
        final String given = NullSafe.string(action).strip();
        final List<String> allowed = allowedActions(schema, detail);
        if (allowed == null || given.isEmpty()) {
            return Optional.of(given);
        }
        return allowed.stream()
                .filter(value -> value.equalsIgnoreCase(given))
                .findFirst();
    }

    /// The draft mapping rebuilt from the notes where they speak: fields the dictionary places, and, when the notes
    /// hold a catalogue of event types ([#catalogue]), the rules it gives ([CatalogueTranslation]): one per way of
    /// recognising each event type, in the catalogue's order, then the catch-all's. With no catalogue the draft's
    /// own rules stay (a draft before cataloguing). For the draft mapping (draft_translation_mapping), which drafts
    /// `mapping` from the sample first.
    ///
    /// @param mapping     The draft: `common` (field entries, each `path` and `field` or `value`) and `events`
    ///                    (rules, each `name`, `when` and `fields`, the one without `when` last). Changed in place.
    /// @param names       The sample's field names.
    /// @param values      Each field's values in the sample.
    /// @param notes       The source notes ([#readNotes]).
    /// @param detailCheck Why an `event_detail` can't be an action element ([#detailProblem]), or null.
    /// @return What was applied: `fields`, and with a catalogue [#CATALOGUED], `events`, `not_in_sample`,
    /// `uncatalogued`, `dropped` and `unread_fields` ([CatalogueTranslation#apply]).
    public static Map<String, Object> applyToDraft(final Map<String, Object> mapping,
                                                   final List<String> names,
                                                   final Map<String, List<String>> values,
                                                   final Map<String, Object> notes,
                                                   final DetailCheck detailCheck) {
        return applyToDraft(mapping, names, values, notes, detailCheck, null);
    }

    /// [#applyToDraft(Map, List, Map, Map, DetailCheck)] with the sample's records, so each rule is given as Data only
    /// the fields left over that its own records hold (not, say, every NetScaler rule given every key any NetScaler
    /// message held), and starts from the draft's rule that took its records.
    ///
    /// @param mapping     The draft's mapping, changed in place.
    /// @param names       The records' fields.
    /// @param values      Each field's values.
    /// @param notes       The source notes.
    /// @param detailCheck Why an event_detail can't be an action element, or null.
    /// @param records     The sample's records, as the draft reads them, or null when not known.
    /// @return What was applied, as [#applyToDraft(Map, List, Map, Map, DetailCheck)] returns.
    public static Map<String, Object> applyToDraft(final Map<String, Object> mapping,
                                                   final List<String> names,
                                                   final Map<String, List<String>> values,
                                                   final Map<String, Object> notes,
                                                   final DetailCheck detailCheck,
                                                   final List<Map<String, Object>> records) {
        return applyToDraft(mapping, names, values, notes, detailCheck, records, PairMatches.none());
    }

    /// [#applyToDraft(Map, List, Map, Map, DetailCheck, List)] with the regex matches its call has already found (the
    /// records' pairs, say), so the catalogue's ways are placed on the records without running them again.
    ///
    /// @param mapping     The draft's mapping, changed in place.
    /// @param names       The records' fields.
    /// @param values      Each field's values.
    /// @param notes       The source notes.
    /// @param detailCheck Why an event_detail can't be an action element, or null.
    /// @param records     The sample's records, as the draft reads them, or null when not known.
    /// @param matches     The call's regex matches.
    /// @return What was applied, as [#applyToDraft(Map, List, Map, Map, DetailCheck)] returns.
    @SuppressWarnings({"unchecked", "checkstyle:ParameterNumber"})
    public static Map<String, Object> applyToDraft(final Map<String, Object> mapping,
                                                   final List<String> names,
                                                   final Map<String, List<String>> values,
                                                   final Map<String, Object> notes,
                                                   final DetailCheck detailCheck,
                                                   final List<Map<String, Object>> records,
                                                   final PairMatches matches) {
        final List<Map<String, Object>> common = (List<Map<String, Object>>) mapping.get("common");
        final Map<String, Object> applied = new LinkedHashMap<>();
        final List<String> appliedFields = new ArrayList<>();
        applied.put("fields", appliedFields);
        applied.put(CATALOGUED, false);

        final Map<String, Map<String, Object>> byField = new LinkedHashMap<>();
        for (final Map<String, Object> field : JsonValues.maps(notes.get("fields"))) {
            if (names.contains(text(field.get("field")))) {
                byField.put(text(field.get("field")), field);
            }
        }
        final List<Map<String, Object>> detailFields = new ArrayList<>();
        byField.forEach((name, note) -> {
            final String path = ToolText.strip(text(note.get("event_logging_path")).strip(), "/");
            if (path.isEmpty()) {
                return;
            }
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("path", path);
            entry.put("field", name);
            if (path.endsWith("Outcome/Success") && note.get("values") instanceof final Map<?, ?> codes
                && !codes.isEmpty()) {
                final Map<String, String> mapped = outcomeMap(strings(codes));
                if (mapped != null) {
                    entry.put("map", mapped);
                }
            }
            if (path.startsWith(EVENT_DETAIL) && !"EventDetail/TypeId".equals(path)) {
                detailFields.add(entry);
            } else {
                // The dictionary's word wins over a guess from the field's name; but what the draft read from the
                // field's own values stays (its time format and zone). Otherwise TimeCreated, replaced by the note's
                // entry for the same epoch field, loses its time_format, and the agent spends turns finding the syntax.
                common.stream()
                        .filter(existing -> name.equals(existing.get("field")))
                        .findFirst()
                        .ifPresent(existing -> KEPT_FROM_VALUES.forEach(key -> {
                            if (existing.get(key) != null && !entry.containsKey(key)) {
                                entry.put(key, existing.get(key));
                            }
                        }));
                common.removeIf(existing -> path.equals(existing.get("path")) || name.equals(existing.get("field")));
                common.add(entry);
            }
            appliedFields.add(name + " -> " + path);
        });
        // Where another source type group of the feed placed a field the dictionary doesn't: offered first
        // ([FieldPlacements]).
        FieldPlacements.offered(notes, names).forEach((name, paths) -> {
            if (byField.containsKey(name)
                && !ToolText.strip(text(byField.get(name).get("event_logging_path")).strip(), "/").isEmpty()) {
                return;
            }
            final String path = paths.getFirst();
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("path", path);
            entry.put("field", name);
            if (path.startsWith(EVENT_DETAIL)) {
                entry.put(FieldPlacements.OFFERED, true);
                detailFields.add(entry);
            } else if (common.stream().noneMatch(existing -> path.equals(existing.get("path"))
                                                             && !name.equals(existing.get("field")))) {
                common.stream()
                        .filter(existing -> name.equals(existing.get("field")))
                        .findFirst()
                        .ifPresent(existing -> KEPT_FROM_VALUES.forEach(key -> {
                            if (existing.get(key) != null) {
                                entry.put(key, existing.get(key));
                            }
                        }));
                common.removeIf(existing -> name.equals(existing.get("field")));
                common.add(entry);
            } else {
                return;
            }
            appliedFields.add(name + " -> " + path + " (as another source type group placed it)");
        });

        final Catalogue catalogue = withoutSharedValues(catalogue(notes), JsonValues.strings(notes == null
                ? null
                : notes.get(SHARED_VALUES)),
                applied);
        if (catalogue == null) {
            // No catalogue yet: the draft keeps its own rules, to be catalogued before building.
            return applied;
        }
        applied.put(CATALOGUED, true);
        applied.putAll(CatalogueTranslation.apply(mapping, names, values, catalogue, catchAllReason(notes, catalogue),
                detailFields, detailCheck, records, matches, changeSides(notes),
                JsonValues.maps(notes.get(EXISTING_RULES)), JsonValues.maps(notes.get(EXISTING_DROPS)),
                stringCut(notes), Set.copyOf(JsonValues.strings(notes.get(NOT_MAPPED))), DocumentedFields.of(notes),
                Set.copyOf(JsonValues.strings(notes.get(FIXED_DESCRIPTIONS)))));
        return applied;
    }

    /// @param notes The source notes, or null.
    /// @param cut   The pipeline's stringTruncateLength.
    /// @return A copy of them with it ([#STRING_CUT]), or null where there are none.
    public static Map<String, Object> withStringCut(final Map<String, Object> notes, final int cut) {
        if (notes == null) {
            return null;
        }
        final Map<String, Object> out = new LinkedHashMap<>(notes);
        out.put(STRING_CUT, cut);
        return out;
    }

    /// @param notes The source notes, or null.
    /// @param texts The texts of the vendor documents kept with the build.
    /// @return A copy of the notes with them ([#DOCUMENT_TEXTS]), or the notes as they are where there are none or no
    /// notes.
    public static Map<String, Object> withDocumentTexts(final Map<String, Object> notes,
                                                       final Collection<String> texts) {
        if (notes == null || texts.isEmpty()) {
            return notes;
        }
        final Map<String, Object> out = new LinkedHashMap<>(notes);
        out.put(DOCUMENT_TEXTS, List.copyOf(texts));
        return out;
    }

    /// @param notes       The source notes, or null.
    /// @param labelFields The record fields the documentation's labels were aligned with.
    /// @param examples    The texts of the documentation's pristine examples.
    /// @return A copy of the notes with them ([#DOCUMENTED_LABEL_FIELDS], [#DOCUMENTED_EXAMPLES]), or the notes as
    /// they are where there are none or no notes.
    public static Map<String, Object> withDocumented(final Map<String, Object> notes,
                                                     final Collection<String> labelFields,
                                                     final Collection<String> examples) {
        if (notes == null || (labelFields.isEmpty() && examples.isEmpty())) {
            return notes;
        }
        final Map<String, Object> out = new LinkedHashMap<>(notes);
        out.put(DOCUMENTED_LABEL_FIELDS, List.copyOf(labelFields));
        out.put(DOCUMENTED_EXAMPLES, List.copyOf(examples));
        return out;
    }

    /// @param notes  The source notes, or null.
    /// @param fields The fields the documentation's pristine examples name, as the feed's records are read; null
    ///               where the documentation wasn't aligned.
    /// @return A copy of the notes with them ([#DOCUMENTED_EXAMPLE_FIELDS]), or the notes as they are for null.
    public static Map<String, Object> withDocumentedExampleFields(final Map<String, Object> notes,
                                                                  final Collection<String> fields) {
        if (notes == null || fields == null) {
            return notes;
        }
        final Map<String, Object> out = new LinkedHashMap<>(notes);
        out.put(DOCUMENTED_EXAMPLE_FIELDS, List.copyOf(fields));
        return out;
    }

    /// @param notes   The source notes, or null.
    /// @param typeIds The documented event types sharing a value with no field given that tells them apart
    ///                ([DocumentedFlags#sharedValues]).
    /// @return A copy of the notes with them ([#SHARED_VALUES]), or the notes as they are where there are none or no
    /// notes.
    public static Map<String, Object> withSharedValues(final Map<String, Object> notes,
                                                       final Collection<String> typeIds) {
        if (notes == null || typeIds.isEmpty()) {
            return notes;
        }
        final Map<String, Object> out = new LinkedHashMap<>(notes);
        out.put(SHARED_VALUES, List.copyOf(typeIds));
        return out;
    }

    /// The catalogue with the shared-value types' ways by the shared value alone taken out, so no rule recognises
    /// their records by it: said in the applied result ([#SHARED_VALUES_LEFT_OUT]). A type left with no way is left
    /// out of the draft whole (a type with no way would take every record); its records fall to the other rules.
    ///
    /// @param catalogue The catalogue, or null.
    /// @param typeIds   The shared-value types ([#SHARED_VALUES]).
    /// @param applied   The draft's applied result, told which types lost a way.
    /// @return The catalogue so, or as it is where nothing is taken out.
    static Catalogue withoutSharedValues(final Catalogue catalogue,
                                                 final List<String> typeIds,
                                                 final Map<String, Object> applied) {
        if (catalogue == null || typeIds.isEmpty()) {
            return catalogue;
        }
        final List<String> leftOut = new ArrayList<>();
        final List<EventType> types = new ArrayList<>();
        for (final EventType type : catalogue.eventTypes()) {
            if (!typeIds.contains(type.typeId())
                || type.recognisedBy().stream().noneMatch(DocumentedFlags::valueAlone)) {
                types.add(type);
                continue;
            }
            leftOut.add(type.typeId());
            final List<Way> told = type.recognisedBy().stream()
                    .filter(way -> !DocumentedFlags.valueAlone(way))
                    .toList();
            // A type with no way left is left out whole: a type with no way would take every record.
            if (!told.isEmpty()) {
                types.add(type.withRecognisedBy(told));
            }
        }
        if (leftOut.isEmpty()) {
            return catalogue;
        }
        applied.put(SHARED_VALUES_LEFT_OUT, leftOut.stream()
                .map(typeId -> typeId + ": its value is shared with other documented event types and nothing "
                               + "given tells them apart, so no rule recognises its records by that value alone "
                               + "(kept, unverified: give the field that tells them apart)")
                .toList());
        return catalogue.withEventTypes(types);
    }

    /// @param notes   The source notes, or null.
    /// @param typeIds The event types whose Description is their description as fixed text in place of their records'
    ///                message.
    /// @return A copy of the notes with them ([#FIXED_DESCRIPTIONS]), or the notes as they are where there are none or
    /// no notes.
    public static Map<String, Object> withFixedDescriptions(final Map<String, Object> notes,
                                                            final Collection<String> typeIds) {
        if (notes == null || typeIds.isEmpty()) {
            return notes;
        }
        final Map<String, Object> out = new LinkedHashMap<>(notes);
        out.put(FIXED_DESCRIPTIONS, List.copyOf(typeIds));
        return out;
    }

    /// @param notes     The source notes, or null.
    /// @param notMapped The fields the draft leaves out of every rule on purpose ([#NOT_MAPPED]).
    /// @return A copy of the notes with them, or the notes as they are where there are none or no notes.
    public static Map<String, Object> withNotMapped(final Map<String, Object> notes,
                                                    final Collection<String> notMapped) {
        if (notes == null || notMapped.isEmpty()) {
            return notes;
        }
        final Map<String, Object> out = new LinkedHashMap<>(notes);
        out.put(NOT_MAPPED, List.copyOf(notMapped));
        return out;
    }

    // The stringTruncateLength the notes were given, else the JSONParser's default.
    private static int stringCut(final Map<String, Object> notes) {
        return notes.get(STRING_CUT) instanceof final Number cut
                ? cut.intValue()
                : LocalCheck.JSON_PARSER_CUT;
    }

    /// The source notes with the build's existing mapping's rules ([#EXISTING_RULES]) and own drops
    /// ([#EXISTING_DROPS]), for a draft from the catalogue to keep the names of the rules the build already has, and
    /// what it drops; and, where the catalogue records no rules kept as Unknown ([Catalogue#KEPT_UNKNOWN]: notes
    /// written before it did), the existing mapping's, so the draft keeps them too.
    ///
    /// @param notes    The source notes, or null.
    /// @param existing The build's existing mapping, or null where it has none.
    /// @return The notes as they are where there is no existing mapping or it has no rules; else a copy with them.
    public static Map<String, Object> withExistingRules(final Map<String, Object> notes,
                                                        final Map<String, Object> existing) {
        final List<Map<String, Object>> rules = existing == null
                ? List.of()
                : JsonValues.maps(existing.get("events"));
        final List<Map<String, Object>> drops = existing == null
                ? List.of()
                : JsonValues.maps(existing.get("drop_when")).stream()
                        .filter(drop -> !ToolText.str(drop.get("reason")).startsWith(DROPPED_REASON)
                                        && !VariantDrafts.HEADER_LINE_REASON.equals(drop.get("reason")))
                        .toList();
        if (rules.isEmpty() && drops.isEmpty()) {
            return notes;
        }
        final Map<String, Object> out = notes == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(notes);
        if (!rules.isEmpty()) {
            out.put(EXISTING_RULES, List.copyOf(rules));
        }
        if (!drops.isEmpty()) {
            out.put(EXISTING_DROPS, List.copyOf(drops));
        }
        if (out.get(EVENT_TYPES) instanceof List && !(out.get(Catalogue.KEPT_UNKNOWN) instanceof List)) {
            final List<Map<String, Object>> kept = keptUnknown(existing);
            if (!kept.isEmpty()) {
                out.put(Catalogue.KEPT_UNKNOWN, kept);
            }
        }
        return out;
    }

    // The existing mapping's rules kept as Unknown on purpose, as the catalogue records them; none where it doesn't
    // read.
    private static List<Map<String, Object>> keptUnknown(final Map<String, Object> existing) {
        try {
            return CatalogueFromMapping.keptUnknown(TranslationMapping.fromJson(existing)).stream()
                    .map(Catalogue.KeptUnknown::toJson)
                    .toList();
        } catch (final RuntimeException e) {
            // A mapping that no longer validates: nothing read from it.
            return List.of();
        }
    }

    /// @param notes The source notes, or null.
    /// @return The user's answers of which key of each old/new list holds the value before the change
    /// ([#CHANGE_SIDES]), by the list; none where none were given.
    public static Map<String, String> changeSides(final Map<String, Object> notes) {
        final Map<String, String> out = new LinkedHashMap<>();
        if (notes != null && notes.get(CHANGE_SIDES) instanceof final Map<?, ?> given) {
            given.forEach((list, key) -> {
                if (key instanceof final String before && !before.isBlank()) {
                    out.put(String.valueOf(list), before);
                }
            });
        }
        return out;
    }

    /// @param notes The source notes ([#readNotes], [#merged]), or null.
    /// @return Their catalogue of event types (`event_types`, `catch_all`, `scope`), or null when they have none
    /// (no `event_types`) or it doesn't read.
    public static Catalogue catalogue(final Map<String, Object> notes) {
        if (notes == null || !(notes.get(EVENT_TYPES) instanceof List)) {
            return null;
        }
        final Map<String, Object> json = new LinkedHashMap<>();
        for (final String key : CATALOGUE_KEYS) {
            if (notes.get(key) != null) {
                json.put(key, notes.get(key));
            }
        }
        return Catalogue.parse(json).catalogue();
    }

    /// @param notes     The source notes.
    /// @param catalogue Their catalogue.
    /// @return The catch-all's agreement, the uncatalogued records' allow_unknown: the reason the notes' catch-all
    /// gives (`allow_unknown`), else the catch-all's confirmation; null while the catch-all isn't confirmed.
    public static String catchAllReason(final Map<String, Object> notes, final Catalogue catalogue) {
        if (notes.get(CATCH_ALL) instanceof final Map<?, ?> catchAll
            && catchAll.get("allow_unknown") instanceof final String reason && !reason.isBlank()) {
            return reason;
        }
        return catalogue.catchAll().confirmed()
                ? CatalogueTranslation.CATCH_ALL_AGREED
                : null;
    }

    /// Several notes docs read as one: fields by name (the first of each), and the build's catalogue (the first
    /// doc holding one), with where other source type groups placed fields ([FieldPlacements]) and the group the
    /// notes were read for ([GroupCatalogues#VIEW_GROUP]).
    ///
    /// @param notes The notes of each doc.
    /// @return `fields`, and the catalogue's keys ([#CATALOGUE_KEYS]) when a doc holds one.
    public static Map<String, Object> merged(final List<Map<String, Object>> notes) {
        final Map<String, Map<String, Object>> fields = new LinkedHashMap<>();
        Map<String, Object> catalogue = null;
        final Map<String, Object> shared = new LinkedHashMap<>();
        for (final Map<String, Object> note : NullSafe.list(notes)) {
            for (final String key : List.of(FieldPlacements.KEY, GroupCatalogues.VIEW_GROUP)) {
                if (note.get(key) != null) {
                    shared.putIfAbsent(key, note.get(key));
                }
            }
            if (catalogue == null && note.get(EVENT_TYPES) instanceof List) {
                // A build's catalogue is one: the first doc holding one.
                catalogue = new LinkedHashMap<>();
                for (final String key : CATALOGUE_KEYS) {
                    if (note.get(key) != null) {
                        catalogue.put(key, note.get(key));
                    }
                }
            }
            JsonValues.maps(note.get("fields")).forEach(field -> fields.putIfAbsent(text(field.get("field")), field));
        }
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("fields", new ArrayList<>(fields.values()));
        if (catalogue != null) {
            out.putAll(catalogue);
        }
        out.putAll(shared);
        return out;
    }

    /// Where a mapping contradicts the catalogue, compared by the records rules take, not by condition text
    /// ([CatalogueKept]): an event type's sampled records taken by no rule, or by a rule writing another action
    /// element or TypeId than the catalogue gives. Of the event types not yet confirmed (documentation's, the
    /// agent's): what a mapping does with confirmed ones is put to the user apart (the confirmed-changed form).
    ///
    /// @param mapping   The mapping.
    /// @param catalogue The build's catalogue, or null.
    /// @param records   The sample's records, as [LocalCheck#sampleRecords] reads them for the mapping.
    /// @return The contradictions, each naming the event type and the rule; empty without a catalogue or records.
    public static List<String> checkMapping(final TranslationMapping mapping,
                                            final Catalogue catalogue,
                                            final List<Object> records) {
        return checkMapping(CheckedRecords.of(mapping, records), catalogue);
    }

    /// As [#checkMapping(TranslationMapping, Catalogue, List)], over records whose extracted values, rules and
    /// ways' verdicts are worked out once for the check.
    ///
    /// @param checked   The sample's records, as the mapping reads them.
    /// @param catalogue The build's catalogue, or null.
    /// @return The contradictions.
    public static List<String> checkMapping(final CheckedRecords checked, final Catalogue catalogue) {
        final TranslationMapping mapping = checked.mapping();
        if (catalogue == null || checked.size() == 0) {
            return List.of();
        }
        final Catalogue proposed = catalogue.withEventTypes(catalogue.eventTypes().stream()
                .filter(type -> !type.confirmed() && !type.drop())
                .toList());
        final List<String> problems = new ArrayList<>();
        for (final CatalogueKept.Taken taken : CatalogueKept.taken(checked, proposed, null)) {
            final String label = taken.typeId() + (NullSafe.isNonBlankString(taken.type().title())
                    ? " (" + taken.type().title() + ")"
                    : "");
            final String want = CatalogueKept.detailOf(taken.type());
            taken.byRule().forEach((name, count) -> {
                if (CatalogueKept.NO_RULE.equals(name)) {
                    problems.add(label + ": no rule takes its " + count + " sample records");
                    return;
                }
                if (name.startsWith(CatalogueKept.DROP)) {
                    problems.add(label + ": its " + count + " sample records are dropped (" + name.substring(
                            CatalogueKept.DROP.length()) + ")");
                    return;
                }
                final EventRule rule = CatalogueKept.rule(mapping, name);
                if (rule == null) {
                    return;
                }
                final CatalogueKept.Written written = CatalogueKept.written(mapping, rule);
                if (!UNKNOWN.equals(want) && !written.details().contains(want)) {
                    problems.add(label + ": the catalogue says " + want + "; rule '" + name + "' writes "
                                 + (written.details().isEmpty()
                            ? "no action element"
                            : String.join(", ", written.details())) + " (" + count + " sample records)");
                }
                if (written.typeId() != null && !written.typeId().equals(taken.typeId())) {
                    problems.add(label + ": the catalogue's TypeId is '" + taken.typeId() + "'; rule '" + name
                                 + "' writes '" + written.typeId() + "'");
                }
            });
        }
        return problems;
    }

    private static Map<String, String> strings(final Map<?, ?> map) {
        final Map<String, String> out = new LinkedHashMap<>();
        map.forEach((key, value) -> out.put(String.valueOf(key), ToolText.str(value)));
        return out;
    }

    // A value as text, "" for null.
    private static String text(final Object value) {
        return value == null
                ? ""
                : ToolText.str(value);
    }
}
