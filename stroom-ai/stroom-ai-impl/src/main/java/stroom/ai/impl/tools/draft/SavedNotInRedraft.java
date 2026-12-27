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
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.generation.PairMap;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// What a build's saved translation mapping has that a redraft of it lacks, so the agent learns of it before the
/// redraft is saved over it. A redraft is drafted from the records again and carries over only the saved rules'
/// names and drops, so a pairs key, an extract or a field the agent added to the saved mapping is otherwise lost
/// without a word.
///
/// Only what can be compared reliably is listed:
///
/// - `pairs` keys, the entries matched by the text they read in the same style (as `changes.pairs` matches them);
/// - `extract` names that no entry of the redraft extracts;
/// - rules by name, only where the redraft keeps the saved rules' names (drafted from the catalogue);
/// - fields a rule of the same name (or `common`) writes in the saved mapping, as an entry's `field` or in its `data`
///   list, that the redraft writes nowhere.
public final class SavedNotInRedraft {

    /// The draft result's key for the section.
    public static final String KEY = "saved_not_in_redraft";

    private SavedNotInRedraft() {
        // Static only.
    }

    /// @param saved      The build's saved mapping, as JSON-like values, or null where it has none.
    /// @param redraft    The redraft's mapping, as JSON-like values.
    /// @param byRuleName True where the redraft keeps the saved rules' names (drafted from the catalogue), so a saved
    ///                   rule the redraft has no rule of that name for is missing from it; otherwise rules are not
    ///                   compared, the redraft naming them afresh.
    /// @return The section: what is missing, the `changes` that put it back, and how to send them; empty where nothing
    /// is missing.
    public static Optional<Map<String, Object>> of(final Map<String, Object> saved,
                                                   final Map<String, Object> redraft,
                                                   final boolean byRuleName) {
        if (saved == null || redraft == null) {
            return Optional.empty();
        }
        final List<String> missing = new ArrayList<>();
        final Map<String, Object> changes = new LinkedHashMap<>();
        final Set<String> written = writtenFields(redraft);
        putIfAny(changes, "pairs", missingPairs(saved, redraft, missing));
        putIfAny(changes, "extract", missingExtracts(saved, redraft, missing));
        putIfAny(changes, "events", missingInRules(saved, redraft, written, byRuleName, missing));
        putIfAny(changes, "common", missingInCommon(saved, written, missing));
        if (missing.isEmpty()) {
            return Optional.empty();
        }
        final Map<String, Object> section = new LinkedHashMap<>();
        section.put("missing", missing);
        section.put("changes", changes);
        section.put("how", "The build's saved mapping has these and this redraft doesn't. To keep them, save the "
                           + "redraft, then send these changes with " + ToolName.BUILD_TRANSLATION_XSLT.id()
                           + " changes= (leave out any you don't want).");
        return Optional.of(section);
    }

    // Each saved pairs entry's keys the redraft's entry reading the same text lacks: put back as the redraft's entry
    // with them added (changes.pairs replaces the entry whole), else the saved entry where the redraft has none.
    private static List<Object> missingPairs(final Map<String, Object> saved,
                                             final Map<String, Object> redraft,
                                             final List<String> missing) {
        final List<Object> out = new ArrayList<>();
        for (final Map<String, Object> entry : JsonValues.maps(saved.get("pairs"))) {
            final Map<String, Object> drafted = JsonValues.maps(redraft.get("pairs")).stream()
                    .filter(candidate -> reads(candidate).equals(reads(entry)))
                    .findFirst()
                    .orElse(null);
            final List<String> draftedKeys = drafted == null
                    ? List.of()
                    : JsonValues.strings(drafted.get("keys"));
            final List<String> lost = JsonValues.strings(entry.get("keys")).stream()
                    .filter(key -> !draftedKeys.contains(key))
                    .toList();
            if (lost.isEmpty()) {
                continue;
            }
            missing.add("pairs " + (lost.size() == 1
                    ? "key "
                    : "keys ") + ToolText.list(lost) + " over " + ToolText.repr(textRead(entry)));
            out.add(drafted == null
                    ? JsonValues.deepCopy(entry)
                    : withKeys(drafted, lost, JsonValues.mapOrEmpty(entry.get("names"))));
        }
        return out;
    }

    // The redraft's pairs entry with the saved keys it lacks, and their saved names.
    private static Map<String, Object> withKeys(final Map<String, Object> drafted,
                                                final List<String> lost,
                                                final Map<String, Object> savedNames) {
        final Map<String, Object> out = JsonValues.deepCopy(drafted);
        final List<String> keys = new ArrayList<>(JsonValues.strings(drafted.get("keys")));
        keys.addAll(lost);
        out.put("keys", keys);
        final Map<String, Object> names = new LinkedHashMap<>(JsonValues.mapOrEmpty(drafted.get("names")));
        for (final String key : lost) {
            if (savedNames.get(key) != null) {
                names.put(key, savedNames.get(key));
            }
        }
        if (!names.isEmpty()) {
            out.put("names", names);
        }
        return out;
    }

    // What a pairs entry reads: its text (field or xpath, and scope) and its style (mixed where none is given).
    private static List<Object> reads(final Map<String, Object> entry) {
        final List<Object> out = new ArrayList<>();
        out.add(entry.get("field"));
        out.add(entry.get("xpath"));
        out.add(entry.get("scope"));
        out.add(entry.get("style") == null
                ? PairMap.MIXED
                : entry.get("style"));
        return out;
    }

    // The field an entry reads its text from, else its xpath.
    private static Object textRead(final Map<String, Object> entry) {
        return entry.get("field") != null
                ? entry.get("field")
                : entry.get("xpath");
    }

    // Each saved extract entry with a name no entry of the redraft extracts: put back whole.
    private static List<Object> missingExtracts(final Map<String, Object> saved,
                                                final Map<String, Object> redraft,
                                                final List<String> missing) {
        final Set<String> drafted = new LinkedHashSet<>();
        JsonValues.maps(redraft.get("extract")).forEach(entry -> drafted.addAll(JsonValues.strings(
                entry.get("names"))));
        final List<Object> out = new ArrayList<>();
        for (final Map<String, Object> entry : JsonValues.maps(saved.get("extract"))) {
            final List<String> lost = JsonValues.strings(entry.get("names")).stream()
                    .filter(name -> !drafted.contains(name))
                    .toList();
            if (lost.isEmpty()) {
                continue;
            }
            missing.add("extract " + ToolText.list(lost) + " from " + ToolText.repr(textRead(entry)));
            out.add(JsonValues.deepCopy(entry));
        }
        return out;
    }

    // Saved rules the redraft lacks (only where it keeps their names), and the fields a rule of the same name writes
    // in the saved mapping that the redraft writes nowhere: changes.events items putting them back.
    private static List<Object> missingInRules(final Map<String, Object> saved,
                                               final Map<String, Object> redraft,
                                               final Set<String> written,
                                               final boolean byRuleName,
                                               final List<String> missing) {
        final Map<String, Map<String, Object>> draftedRules = new LinkedHashMap<>();
        JsonValues.maps(redraft.get("events")).forEach(rule -> draftedRules.putIfAbsent(JsonValues.text(
                rule.get("name")), rule));
        final List<Object> out = new ArrayList<>();
        for (final Map<String, Object> rule : JsonValues.maps(saved.get("events"))) {
            final String name = JsonValues.text(rule.get("name"));
            if (name.isEmpty()) {
                continue;
            }
            final Map<String, Object> drafted = draftedRules.get(name);
            if (drafted == null) {
                if (byRuleName) {
                    missing.add("rule " + ToolText.repr(name));
                    out.add(JsonValues.deepCopy(rule));
                }
                continue;
            }
            final List<Map<String, Object>> lostEntries = unwritten(JsonValues.maps(rule.get("fields")), written);
            final List<String> lostData = JsonValues.strings(rule.get("data")).stream()
                    .filter(field -> !written.contains(field))
                    .toList();
            if (lostEntries.isEmpty() && lostData.isEmpty()) {
                continue;
            }
            final Map<String, Object> change = new LinkedHashMap<>();
            change.put("name", name);
            if (!lostEntries.isEmpty()) {
                lostEntries.forEach(entry -> missing.add(placed(entry, "rule " + ToolText.repr(name))));
                change.put("fields", lostEntries);
            }
            if (!lostData.isEmpty()) {
                missing.add((lostData.size() == 1
                        ? "field "
                        : "fields ") + ToolText.list(lostData) + " as Data in rule " + ToolText.repr(name));
                // A rule's data list is replaced whole by a change: the redraft's own kept with them.
                final List<String> data = new ArrayList<>(JsonValues.strings(drafted.get("data")));
                data.addAll(lostData);
                change.put("data", data);
            }
            out.add(change);
        }
        return out;
    }

    // The saved common entries writing a field the redraft writes nowhere.
    private static List<Object> missingInCommon(final Map<String, Object> saved,
                                                final Set<String> written,
                                                final List<String> missing) {
        final List<Map<String, Object>> lost = unwritten(JsonValues.maps(saved.get("common")), written);
        lost.forEach(entry -> missing.add(placed(entry, "common")));
        return new ArrayList<>(lost);
    }

    // The entries (copied) whose field is one the redraft writes nowhere; an entry with no single field (a value, an
    // xpath, any_of, a group) is not compared.
    private static List<Map<String, Object>> unwritten(final List<Map<String, Object>> entries,
                                                       final Set<String> written) {
        return entries.stream()
                .filter(entry -> entry.get("field") instanceof final String field && !field.isEmpty()
                                 && !written.contains(field))
                .map(JsonValues::deepCopy)
                .toList();
    }

    // How a missing entry is named, e.g. "field 'reason' at Outcome/Reason in rule 'Logon'".
    private static String placed(final Map<String, Object> entry, final String where) {
        return "field " + ToolText.repr(entry.get("field")) + " at " + JsonValues.text(entry.get("path")) + " in "
               + where;
    }

    // Every field the mapping writes, in its rules' fields (groups' too) and data lists and in common: as an entry's
    // field, any_of or join. Conditions are not looked in, as a field only tested is not written.
    private static Set<String> writtenFields(final Map<String, Object> mapping) {
        final Set<String> out = new LinkedHashSet<>();
        for (final Map<String, Object> rule : JsonValues.maps(mapping.get("events"))) {
            out.addAll(JsonValues.strings(rule.get("data")));
            collect(rule.get("fields"), out);
        }
        collect(mapping.get("common"), out);
        return out;
    }

    // The fields the entries (and the entries of groups among them) write.
    private static void collect(final Object value, final Set<String> out) {
        for (final Map<String, Object> entry : JsonValues.maps(value)) {
            if (entry.get("field") instanceof final String field) {
                out.add(field);
            }
            out.addAll(JsonValues.strings(entry.get("any_of")));
            out.addAll(JsonValues.strings(entry.get("join")));
            collect(entry.get("fields"), out);
        }
    }

    private static void putIfAny(final Map<String, Object> changes, final String key, final List<Object> entries) {
        if (!entries.isEmpty()) {
            changes.put(key, entries);
        }
    }
}
