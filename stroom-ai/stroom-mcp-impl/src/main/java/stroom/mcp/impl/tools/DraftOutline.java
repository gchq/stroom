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
import stroom.ai.impl.tools.LargeResults;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.Way;
import stroom.ai.impl.tools.draft.RuleFill;
import stroom.ai.impl.tools.draft.VendorCode;
import stroom.ai.impl.tools.generation.Condition;
import stroom.ai.impl.tools.generation.MappingFacts;
import stroom.ai.impl.tools.generation.MappingValidationException;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// A draft too large for a client to take whole: saved to the workspace, its result giving the mapping's outline.
/// Seen in eval cases 35, 36 and 56 on Haiku over Claude Code: drafts of 74,000 to 168,000 characters, past the
/// client's limit, so the agent never saw the draft (nor its hint that the server keeps it) and wrote a mapping of
/// its own, losing every event type's Description and the vendor's code.
final class DraftOutline {

    /// The folder a draft too large to give whole is saved in.
    static final String FOLDER = LargeResults.FOLDER + "drafts/";

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(DraftOutline.class);

    // The most characters of a fixed value (a Description's text) said in the outline.
    private static final int VALUE_CHARS = 80;
    // A list in the source notes longer than this is counted; so many characters of it listed.
    private static final int LISTED = 20;
    private static final int LISTED_CHARS = 1_500;
    // The most characters of a note said once the result is still too large.
    private static final int NOTE_CHARS = 600;
    private static final String MAPPING = "mapping";
    private static final String SAVED = "mapping_saved";
    private static final String OUTLINE = "mapping_outline";
    private static final String PLACEMENT = "data_placement";
    // The most rules, and Data fields, an entry of data_placement lists once it is cut.
    private static final int PLACEMENT_RULES_SHOWN = 10;
    private static final int PLACEMENT_DATA_SHOWN = 50;
    // The sample parts' stream meta headers the EventSource step lists for the agent to match: never cut, as the
    // agent acts on every one (seen in chat 236: cut to 3 of 7, the 4 others were never matched nor asked).
    private static final String META_HEADERS = "meta_headers";
    // The most values of a header of very many listed once the result is still too large: its commonest.
    private static final int META_HEADER_VALUES_SHOWN = 10;
    private static final String EVENTS = "events";
    private static final String PATH = "path";
    private static final String FIELD = "field";
    private static final String VALUE = "value";
    private static final String DATA_NAME = "data_name";
    private static final String TYPE_ID = "EventDetail/TypeId";
    private static final String DESCRIPTION = "EventDetail/Description";

    private DraftOutline() {
        // Static only.
    }

    /// Replaces a draft result's mapping by its outline when the result is past the limit. The mapping is saved
    /// whole to the workspace (`mapping_saved`, an entry a line where lists are long), and `mapping_outline` gives
    /// its input, its common entries, each event type by the name `event_types=` takes ([DraftPages]) with its rules
    /// and Data counted, and, per rule, its event type's TypeId, how
    /// its records are recognised, its Description, its vendor-code Data, the other paths it writes and how many
    /// other Data it carries. An outline itself past the limit says less of each rule (no other paths), then lists
    /// only the rules that fit, and `data_placement`'s long lists are cut (its whole in the saved result).
    /// The server keeps the draft for the session either way, so the first save sends only what changes. Given
    /// whole to Stroom AI's own chat (which keeps a large result in its workspace itself, and gives its model this
    /// outline of a copy, see [LargeResults#chatOutline]), when there is no workspace, or when the file can't be
    /// written.
    ///
    /// @param caller    Who called the tool.
    /// @param result    The draft's result, changed in place.
    /// @param workspace The session's workspace, if it has one.
    /// @param build     The build, or null.
    /// @param limit     The most characters a result is given whole in ([LargeResults#WHOLE_RESULT_CHARS]).
    /// @return True if the result was given in outline.
    static boolean outlineIfLarge(final ToolCaller caller,
                                  final Map<String, Object> result,
                                  final Optional<SessionWorkspace> workspace,
                                  final String build,
                                  final int limit) {
        return outlineIfLarge(caller, result, workspace, build, null, limit);
    }

    /// As [#outlineIfLarge(ToolCaller, Map, Optional, String, int)], the vendor's code each rule writes read as the
    /// draft writes it for the build's catalogue ([VendorCode#fields]).
    ///
    /// @param caller    Who called the tool.
    /// @param result    The draft's result, changed in place.
    /// @param workspace The session's workspace, if it has one.
    /// @param build     The build, or null.
    /// @param catalogue The build's catalogue (its scope names the source type field), or null.
    /// @param limit     The most characters a result is given whole in ([LargeResults#WHOLE_RESULT_CHARS]).
    /// @return True if the result was given in outline.
    static boolean outlineIfLarge(final ToolCaller caller,
                                  final Map<String, Object> result,
                                  final Optional<SessionWorkspace> workspace,
                                  final String build,
                                  final Catalogue catalogue,
                                  final int limit) {
        final Map<String, Object> mapping = JsonValues.map(result.get(MAPPING));
        if (!caller.takesOutlines() || mapping == null || workspace.isEmpty()) {
            return false;
        }
        fitRuleFill(result, limit);
        if (length(result) <= limit) {
            return false;
        }
        final String path = savedPath(build);
        if (!LargeResults.save(workspace, path, mapping, false)) {
            return false;
        }
        result.remove(MAPPING);
        result.put(SAVED, path);
        result.put("hint", "The draft is too large to show whole here, so mapping_outline outlines it: each event "
                           + "type's rule with its TypeId, how its records are recognised, its Description, the "
                           + "vendor's code it writes as Data and the other paths it writes. For event types' "
                           + "rules in full, call " + DraftTranslationMappingTool.NAME + " build= "
                           + DraftPages.ARG + "=[names as mapping_outline's " + DraftPages.ARG + " lists them] "
                           + "(nothing drafted again), not jq or read_file on " + path + ", where it is saved "
                           + "whole for this session. " + keptFor(build) + ", so "
                           + "build_translation_xslt build= (name=, or group= for a source type group) changes= "
                           + "sends only the rules and entries you change (changes={} builds it as drafted). Never "
                           + "write the mapping out yourself: its Descriptions and vendor-code Data would be lost. "
                           + ToolText.str(result.getOrDefault("hint", "")));
        result.put(OUTLINE, outline(mapping, true, catalogue));
        if (length(result) > limit) {
            // Still too large (seen in eval case 68, 300 event types: 58,000 characters outlined, the source
            // notes, the notes and data_placement each some 15,000 listing every event type): the rest outlined.
            final boolean outlined = LargeResults.of(DraftTranslationMappingTool.NAME, build)
                    .keep(SAVED, OUTLINE, "schema_version", "schema_version_settled", "splitter", "read_with",
                            "format", "records", "source_notes.fields", "source_notes.unread_fields",
                            EventSourceStep.WANTED_KEY, EventSourceStep.NAMES_EACH_KEY,
                            EventSourceStep.SEVERAL_VALUES_KEY, META_HEADERS,
                            EventSourceStep.OPTIONAL_TABLE_KEY, EventSourceForm.KEPT_KEY)
                    .outline("source_notes", (value, room) -> sourceNotes(value))
                    .outline("notes", (value, room) -> notes(value))
                    .outline("schema_check", (value, room) -> schemaCheck(value))
                    .outline(RuleFill.KEY, (value, room) -> RuleFill.withoutExamples(JsonValues.strings(value)))
                    .outline(PLACEMENT, (value, room) -> placementCut(value))
                    .outline(META_HEADERS, (value, room) -> metaHeadersCapped(value))
                    .step(OUTLINE, (said, room) -> {
                        said.put(OUTLINE, outline(mapping, false, catalogue));
                        return true;
                    })
                    .cutTheRest()
                    .step(OUTLINE, (said, room) -> fitRules(said, room.target()))
                    .apply(caller, workspace, result, limit);
            if (!outlined) {
                // The rest not saved: the mapping's outline alone made to fit, as before.
                result.put(OUTLINE, outline(mapping, false, catalogue));
                fitRules(result, limit);
            }
        }
        return true;
    }

    // The rules' fill never makes a draft that fits without it outlined (seen in the e2e tests, 2026-12-12: a draft
    // of 15 kinds put past the limit by its rule_fill alone, its mapping then outlined): its examples dropped first,
    // then its last rules counted, then the fill dropped, until the result fits or the fill is gone.
    private static void fitRuleFill(final Map<String, Object> result, final int limit) {
        if (!(result.get(RuleFill.KEY) instanceof final List<?> given) || length(result) <= limit) {
            return;
        }
        final List<String> all = RuleFill.withoutExamples(JsonValues.strings(given));
        result.put(RuleFill.KEY, all);
        final List<String> kept = new ArrayList<>(all);
        while (length(result) > limit && !kept.isEmpty()) {
            kept.removeLast();
            final List<String> said = new ArrayList<>(kept);
            said.add((all.size() - kept.size()) + " more rules (cut to fit the result)");
            result.put(RuleFill.KEY, said);
        }
        if (length(result) > limit) {
            result.remove(RuleFill.KEY);
        }
    }

    /// @param build The build, or null.
    /// @return Where a draft too large to give whole is saved for it.
    static String savedPath(final String build) {
        return FOLDER + LargeResults.plain(build == null
                ? "draft"
                : build) + ".json";
    }

    // The outline's rules cut to those that fit the limit, the rest counted: read from the saved file. True if any
    // were cut.
    private static boolean fitRules(final Map<String, Object> result, final int limit) {
        final Map<String, Object> outline = new LinkedHashMap<>(JsonValues.mapOrEmpty(result.get(OUTLINE)));
        final List<Map<String, Object>> rules = new ArrayList<>(JsonValues.maps(outline.get(EVENTS)));
        final int all = rules.size();
        while (length(result) > limit && rules.size() > 1) {
            rules.subList(Math.max(1, rules.size() - Math.max(1, rules.size() / 10)), rules.size()).clear();
            outline.put(EVENTS, new ArrayList<>(rules));
            outline.put("rules_not_listed", (all - rules.size()) + " more rules after these: "
                                            + DraftPages.ARG + "= gives them (saved whole in "
                                            + result.get(SAVED) + ")");
            result.put(OUTLINE, outline);
        }
        fitTypes(result, outline, limit);
        return rules.size() < all;
    }

    // The outline's event types cut to those that fit the limit, the rest counted, once its rules are cut to one.
    private static void fitTypes(final Map<String, Object> result,
                                 final Map<String, Object> outline,
                                 final int limit) {
        final Map<String, Object> types = new LinkedHashMap<>(JsonValues.mapOrEmpty(outline.get(DraftPages.ARG)));
        final int all = types.size();
        final List<String> names = new ArrayList<>(types.keySet());
        while (length(result) > limit && types.size() > 1) {
            names.subList(Math.max(1, names.size() - Math.max(1, names.size() / 10)), names.size())
                    .forEach(types::remove);
            names.retainAll(types.keySet());
            outline.put(DraftPages.ARG, new LinkedHashMap<>(types));
            outline.put("event_types_not_listed", (all - types.size()) + " more event types, in the saved "
                                                  + "draft");
            result.put(OUTLINE, outline);
        }
    }

    // Each header kept, one of very many values listing its commonest, the rest counted (whole in the saved result).
    private static Object metaHeadersCapped(final Object value) {
        if (!(value instanceof final List<?> headers)) {
            return value;
        }
        final List<Object> out = new ArrayList<>();
        for (final Object each : headers) {
            final Map<String, Object> header = JsonValues.map(each);
            if (header != null && header.get("values") instanceof final List<?> values
                && values.size() > META_HEADER_VALUES_SHOWN) {
                final Map<String, Object> capped = new LinkedHashMap<>(header);
                capped.put("values", new ArrayList<>(values.subList(0, META_HEADER_VALUES_SHOWN)));
                capped.put("more_values", "+" + (values.size() - META_HEADER_VALUES_SHOWN)
                                          + " more, in the saved file");
                out.add(capped);
            } else {
                out.add(each);
            }
        }
        return out;
    }

    // The source notes, their event types and those not in the sample counted, so far as they fit listed.
    private static Object sourceNotes(final Object value) {
        final Map<String, Object> notes = JsonValues.map(value);
        if (notes == null) {
            return value;
        }
        final Map<String, Object> outlined = new LinkedHashMap<>(notes);
        for (final String key : List.of(EVENTS, "not_in_sample")) {
            if (notes.get(key) instanceof final List<?> listed && listed.size() > LISTED) {
                final List<String> said = JsonValues.strings(listed);
                outlined.put(key, said.size() + ": " + LargeResults.head(String.join("; ", said), LISTED_CHARS));
            }
        }
        return outlined;
    }

    // Each note cut to its start, which says what it asks; the rest in the saved result.
    private static Object notes(final Object value) {
        final List<Object> notes = new ArrayList<>();
        for (final Object note : JsonValues.listOrEmpty(value)) {
            final String text = ToolText.str(note);
            notes.add(text.length() <= NOTE_CHARS
                    ? note
                    : text.substring(0, NOTE_CHARS) + "... (the rest of this note in the saved result)");
        }
        return notes;
    }

    // The schema check, its warnings in brief (the rules each names counted past the first few).
    private static Object schemaCheck(final Object value) {
        final Map<String, Object> check = JsonValues.map(value);
        if (check == null || !(check.get("warnings") instanceof List<?>)) {
            return value;
        }
        final Map<String, Object> outlined = new LinkedHashMap<>(check);
        outlined.put("warnings", BuiltRulesTrim.withoutExamples(check.get("warnings")));
        return outlined;
    }

    // data_placement with each entry's long lists cut (decided by the user, 2026-12-14): its first rules and Data
    // fields, the rest counted; every one in the saved result.
    private static Object placementCut(final Object value) {
        final Map<String, Object> placement = JsonValues.map(value);
        if (placement == null || !(placement.get(DataPlacements.RULES) instanceof List<?>)) {
            return value;
        }
        final List<Map<String, Object>> entries = new ArrayList<>();
        boolean cut = false;
        for (final Map<String, Object> entry : JsonValues.maps(placement.get(DataPlacements.RULES))) {
            final Map<String, Object> kept = new LinkedHashMap<>(entry);
            cut |= cutList(kept, DataPlacements.RULES, "more_rules", PLACEMENT_RULES_SHOWN);
            cut |= cutList(kept, "data", "more_data", PLACEMENT_DATA_SHOWN);
            entries.add(kept);
        }
        final Map<String, Object> outlined = new LinkedHashMap<>(placement);
        outlined.put(DataPlacements.RULES, entries);
        if (cut) {
            outlined.put("rules_note", "Long lists cut (more_rules, more_data: how many more); " + DraftPages.ARG
                                       + "= gives an event type's whole.");
        }
        return outlined;
    }

    // A list of an entry cut to its first, how many more said under another key; true if cut.
    private static boolean cutList(final Map<String, Object> entry,
                                   final String key,
                                   final String moreKey,
                                   final int shown) {
        final List<Object> list = JsonValues.listOrEmpty(entry.get(key));
        if (list.size() <= shown) {
            return false;
        }
        entry.put(key, List.copyOf(list.subList(0, shown)));
        entry.put(moreKey, list.size() - shown);
        return true;
    }

    /// @param build The build the draft is of, or null.
    /// @return Where the server keeps the draft, as a hint says it: with the build, for the user's later sessions
    /// too, or (with no build) for this session only ([SentMappings]).
    static String keptFor(final String build) {
        return NullSafe.isNonBlankString(build)
                ? "The server keeps the draft with the build, for your later sessions too"
                : "The server keeps the draft for this session only (draft with build= to keep it for your later "
                  + "sessions)";
    }

    // The mapping's input, common entries, and each rule in brief.
    private static Map<String, Object> outline(final Map<String, Object> mapping,
                                               final boolean withPaths,
                                               final Catalogue catalogue) {
        final Map<String, Object> outline = new LinkedHashMap<>();
        if (mapping.get("input") != null) {
            outline.put("input", mapping.get("input"));
        }
        outline.put("common", JsonValues.maps(mapping.get("common")).stream()
                .map(DraftOutline::entryWords)
                .toList());
        final String commonDescription = JsonValues.maps(mapping.get("common")).stream()
                .filter(entry -> DESCRIPTION.equals(entry.get(PATH)))
                .findFirst()
                .map(DraftOutline::sourceWords)
                .orElse(null);
        // Each event type by the name event_types= takes, its rules and Data counted (decided by the user
        // 2026-12-15).
        outline.put(DraftPages.ARG, DraftPages.listing(mapping));
        final List<Map<String, Object>> rules = new ArrayList<>();
        for (final Map<String, Object> rule : JsonValues.maps(mapping.get(EVENTS))) {
            rules.add(ruleOutline(rule, commonDescription, withPaths, catalogue));
        }
        outline.put(EVENTS, rules);
        return outline;
    }

    // One rule in brief: its name, TypeId, recognised by, Description, vendor-code Data, other paths and Data count.
    private static Map<String, Object> ruleOutline(final Map<String, Object> rule,
                                                   final String commonDescription,
                                                   final boolean withPaths,
                                                   final Catalogue catalogue) {
        final Map<String, Object> said = new LinkedHashMap<>();
        said.put("name", rule.get("name"));
        final List<Map<String, Object>> fields = JsonValues.maps(rule.get("fields"));
        fields.stream()
                .filter(field -> TYPE_ID.equals(field.get(PATH)))
                .findFirst()
                .ifPresent(field -> said.put("type_id", sourceWords(field)));
        final List<Condition> when = conditions(rule);
        if (JsonValues.truthy(rule.get("catch_all"))) {
            said.put("recognised_by", when.isEmpty()
                    ? List.of("uncatalogued records (no other rule recognises them)")
                    : List.of("uncatalogued records where " + String.join(" and ", words(when))));
        } else {
            said.put("recognised_by", when.isEmpty()
                    ? List.of("every record")
                    : words(when));
        }
        fields.stream()
                .filter(field -> DESCRIPTION.equals(field.get(PATH)))
                .findFirst()
                .ifPresent(field -> said.put("description", sourceWords(field)));
        if (!said.containsKey("description") && commonDescription != null) {
            said.put("description", "(common's) " + commonDescription);
        }
        // As the draft writes it (not the build's source type field).
        final Set<String> codeFields = new LinkedHashSet<>(VendorCode.fields(new Way(when, List.of()), catalogue));
        final List<String> vendorCode = new ArrayList<>();
        final List<String> writes = new ArrayList<>();
        int otherData = JsonValues.listOrEmpty(rule.get("data")).size();
        for (final Map<String, Object> field : fields) {
            final String path = ToolText.str(field.get(PATH));
            if (JsonValues.truthy(field.get(DATA_NAME))) {
                if (codeFields.contains(ToolText.str(field.get(FIELD)))) {
                    vendorCode.add(field.get(DATA_NAME) + " <- " + field.get(FIELD));
                } else {
                    otherData++;
                }
            } else if (!TYPE_ID.equals(path) && !DESCRIPTION.equals(path)) {
                writes.add(path + " " + sourceWords(field));
            }
        }
        if (!vendorCode.isEmpty()) {
            said.put("vendor_code_data", vendorCode);
        }
        if (withPaths) {
            said.put("writes", writes);
        }
        said.put("other_data", otherData);
        if (JsonValues.truthy(rule.get("catch_all"))) {
            said.put("catch_all", true);
        }
        return said;
    }

    // A rule's conditions; one that doesn't read as a condition is left out (a draft's always do).
    private static List<Condition> conditions(final Map<String, Object> rule) {
        final List<Condition> conditions = new ArrayList<>();
        for (final Map<String, Object> json : JsonValues.maps(rule.get("when"))) {
            try {
                conditions.add(Condition.fromJson(json));
            } catch (final MappingValidationException e) {
                LOGGER.debug(() -> LogUtil.message("A condition not outlined: {}", e.getMessage()));
            }
        }
        return conditions;
    }

    private static List<String> words(final List<Condition> conditions) {
        return conditions.stream().map(MappingFacts::conditionWords).toList();
    }

    // A common entry in brief: its path and where its value comes from.
    private static String entryWords(final Map<String, Object> entry) {
        final String dataName = entry.get(DATA_NAME) == null
                ? ""
                : " (Data " + entry.get(DATA_NAME) + ")";
        return entry.get(PATH) + dataName + " " + sourceWords(entry);
    }

    // Where an entry's value comes from: `= 'fixed'`, `<- field`, `choose from a, b` (for the agent to decide), else
    // `(xpath)` or `(computed)`.
    private static String sourceWords(final Map<String, Object> entry) {
        if (entry.get("choose_from") != null) {
            return "choose from " + String.join(", ", JsonValues.strings(entry.get("choose_from")))
                   + " (yours to decide)";
        }
        if (entry.get(FIELD) != null) {
            return "<- " + entry.get(FIELD);
        }
        if (entry.get(VALUE) != null) {
            final String value = ToolText.str(entry.get(VALUE));
            return "= '" + (value.length() > VALUE_CHARS
                    ? value.substring(0, VALUE_CHARS) + "..."
                    : value) + "'";
        }
        return entry.get("xpath") != null
                ? "(xpath)"
                : "(computed)";
    }

    private static int length(final Map<String, Object> result) {
        return LargeResults.length(result);
    }
}
