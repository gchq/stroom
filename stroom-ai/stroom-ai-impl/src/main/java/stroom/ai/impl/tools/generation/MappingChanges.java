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

package stroom.ai.impl.tools.generation;

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolText;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/// Changes to a translation mapping (or an index field plan), merged into the whole one: a fix sends only what it
/// changes.
///
/// Seen (Gemma 4 31B in VS Code, about 22 tokens a second): each fix resent the whole mapping, some 800 tokens and
/// 40 seconds of writing, five times over. A rule is changed by name: the keys given replace its own, except its
/// `fields`, which are changed entry by entry, as common entries are, by path (and Data name); `"replace": true`
/// replaces the rule whole. Extract entries are changed one by one, by the fields they extract. Any other key is
/// replaced whole; `{"remove": true}` removes a rule, a rule's entry, a common entry or an extract entry. Seen: with a
/// rule replaced whole, changing one entry of a rule of about 140 meant resending them
/// all, so the agent edited the mapping file by hand instead, a dozen calls, and lost an entry it left out.
public final class MappingChanges {

    // A rule or extract entry removed that the mapping from before had but the base doesn't: an earlier call removed
    // it, so it is said rather than refused. The changes build on the mapping last sent, even by a call that was
    // refused, so a removal is sent again after one is already made (seen in testing: four calls refused for rules
    // an earlier, refused call had removed). One the mapping never had is still refused: a wrong name.
    private static final String ALREADY_GONE = " was already removed, by an earlier call (changes build on the "
                                               + "mapping last sent, a refused call's changes too): nothing removed";

    // The keys an entry reads its value by, in the order a refused removal names the first it has.
    private static final List<String> SOURCE_KEYS = List.of("field", "any_of", "value", "xpath", "meta", "lookup",
            "dictionary", "join", "pair", "for_each");
    // The most of what an entry reads that a refused removal shows: an xpath can be long.
    private static final int MAX_READS_LENGTH = 80;


    private MappingChanges() {
        // Static only.
    }

    /// @param base    The mapping, as JSON-like values (left as it is).
    /// @param changes What changes: `events` (rules by name: added after the others, or before the last rule where
    ///                that takes every record left (no `when`: the catch-all), removed with `remove: true`,
    ///                replaced whole with `replace: true`, or else changed: each key given replaces the rule's own,
    ///                and its `fields` entries are each replaced, added or removed by path and Data name),
    ///                `common` (entries, each replacing the entry with its path and Data name, added, or removed),
    ///                `extract` (entries, each replacing the entry that extracts any of its names, added, or removed
    ///                with `remove: true`), `pairs` (entries, each replacing the entry reading the same text in the
    ///                same style, added, or removed with `remove: true`), any other key replacing that key whole. A
    ///                field a change writes as it is to an element takes its Data copies with it ([PlacedCopies]).
    /// @return The mapping with the changes merged in, and what each change did.
    /// @throws ToolRefusal if a change can't apply (no name, no path, removing what isn't there).
    public static Applied applyChanges(final Map<String, Object> base, final Object changes) {
        return applyChanges(base, changes, null);
    }

    /// As [#applyChanges(Map, Object)], knowing the mapping from before the changes the base holds (the saved XSLT's,
    /// or the draft): a rule or extract entry removed that the base lacks but that one had was removed by an
    /// earlier call, and is said rather than refused; one neither has is refused (a wrong name, say).
    ///
    /// @param base    The mapping, as JSON-like values (left as it is).
    /// @param changes What changes, as for [#applyChanges(Map, Object)].
    /// @param earlier The mapping from before the base's changes, or null if there is none.
    /// @return The mapping with the changes merged in, and what each change did.
    /// @throws ToolRefusal if a change can't apply.
    public static Applied applyChanges(final Map<String, Object> base,
                                       final Object changes,
                                       final Map<String, Object> earlier) {
        final Map<String, Object> given = changesOf(changes, "changes is an object holding only what changes, e.g. "
                                                             + "{\"events\": [{\"name\": ..., \"fields\": [only the "
                                                             + "entries that change]}]} or {\"common\": [{\"path\": "
                                                             + "..., \"value\": ...}]}");
        final Map<String, Object> merged = copyMap(base);
        final List<String> done = new ArrayList<>();
        for (final Map.Entry<String, Object> change : given.entrySet()) {
            switch (change.getKey()) {
                case "events" -> changeRules(listIn(merged, "events"), change.getValue(), done, earlier,
                        DataNaming.of(merged));
                case "common" -> changeCommon(listIn(merged, "common"), change.getValue(), done);
                case "extract" -> changeExtracts(listIn(merged, "extract"), change.getValue(), done, earlier);
                case "pairs" -> changePairs(listIn(merged, "pairs"), change.getValue(), done);
                default -> {
                    merged.put(change.getKey(), change.getValue());
                    done.add("'" + change.getKey() + "' replaced");
                }
            }
        }
        // A field these changes place takes its Data copies with it (chat 194: four more builds to remove them).
        done.addAll(PlacedCopies.afterChanges(merged, given));
        if (given.containsKey(DataNaming.WRAPPER_FIELDS) || given.containsKey(DataNameJoin.KEY)) {
            done.addAll(renamedForNaming(base, merged));
        }
        return new Applied(merged, done);
    }

    // The Data the mapping named as its naming then named them (a key of JSON's Name, or its whole-path Name) named
    // again as its changed wrapper_fields or data_name_join name them (decided by the user 2026-12-07: the agent sends
    // wrapper_fields with changes= where the user said an object only wraps); a Name given otherwise is kept.
    private static List<String> renamedForNaming(final Map<String, Object> base, final Map<String, Object> merged) {
        final DataNaming before = DataNaming.of(base);
        final DataNaming after = DataNaming.of(merged);
        int renamed = 0;
        final List<Object> lists = new ArrayList<>();
        lists.add(merged.get("common"));
        if (merged.get("events") instanceof final List<?> rules) {
            rules.forEach(rule -> {
                if (rule instanceof final Map<?, ?> map) {
                    lists.add(map.get("fields"));
                }
            });
        }
        for (final Object list : lists) {
            if (!(list instanceof final List<?> entries)) {
                continue;
            }
            for (final Object item : entries) {
                if (item instanceof final Map<?, ?> map && map.get("data_name") instanceof final String name
                    && map.get("field") instanceof final String field && before.keysBelowHolder(field) != null) {
                    final String now = name.equals(DataNames.itemName(field, before))
                            ? DataNames.itemName(field, after)
                            : name.equals(DataNames.fullName(field, before))
                                    ? DataNames.fullName(field, after)
                                    : name;
                    if (!now.equals(name)) {
                        @SuppressWarnings("unchecked") final Map<String, Object> entry = (Map<String, Object>) map;
                        entry.put("data_name", now);
                        renamed++;
                    }
                }
            }
        }
        DataNames.apartInEvents(merged);
        return renamed == 0
                ? List.of()
                : List.of(renamed + " Data renamed as the changed " + DataNaming.WRAPPER_FIELDS + " or "
                          + DataNameJoin.KEY + " names them");
    }

    /// Seen in Ask Stroom AI: a 50-field plan pasted inline to five tools, and drafted again whole to add a field,
    /// its earlier extra_fields lost.
    ///
    /// @param base    An index field plan, as JSON-like values (left as it is).
    /// @param changes What changes: `fields` (each replacing the field of its name whole, or added;
    ///                `{"name": ..., "remove": true}` removing one), any other key replacing that key whole.
    /// @return The plan with the changes merged in, and what each did.
    /// @throws ToolRefusal if a change can't apply.
    public static Applied applyPlanChanges(final Map<String, Object> base, final Object changes) {
        final Map<String, Object> given = changesOf(changes, "changes is an object holding only what changes, e.g. "
                                                             + "{\"fields\": [{\"name\": \"acme.ticket\", \"type\": "
                                                             + "\"keyword\", \"source\": \"...\"}]} or "
                                                             + "{\"drop_when\": [...]}");
        final Map<String, Object> merged = copyMap(base);
        final List<String> done = new ArrayList<>();
        for (final Map.Entry<String, Object> change : given.entrySet()) {
            if (!"fields".equals(change.getKey())) {
                merged.put(change.getKey(), change.getValue());
                done.add("'" + change.getKey() + "' replaced");
                continue;
            }
            final List<Object> fields = listIn(merged, "fields");
            for (final Object field : each(change.getValue())) {
                if (!(field instanceof final Map<?, ?> named) || !JsonValues.truthy(named.get("name"))) {
                    throw new ToolRefusal("Each entry in changes.fields needs its name: it replaces the "
                                          + "field of that name whole, or is added");
                }
                final Object name = named.get("name");
                final int at = indexOf(fields, "name", name);
                if (JsonValues.truthy(named.get("remove"))) {
                    if (at < 0) {
                        throw new ToolRefusal("changes.fields removes '" + str(name) + "', which the plan "
                                              + "does not have (its fields: " + names(fields) + ")");
                    }
                    fields.remove(at);
                    done.add("field '" + str(name) + "' removed");
                } else if (at < 0) {
                    fields.add(field);
                    done.add("field '" + str(name) + "' added");
                } else {
                    fields.set(at, field);
                    done.add("field '" + str(name) + "' replaced");
                }
            }
        }
        return new Applied(merged, done);
    }

    // Extract entries by the fields they extract. Seen in testing: changes.extract replaced the whole list, so an
    // agent sending its few new entries wiped the rest (26 entries cut to 2), and every record fell to the rule for
    // the rest.
    private static void changeExtracts(final List<Object> extracts,
                                       final Object value,
                                       final List<String> done,
                                       final Map<String, Object> earlier) {
        for (final Object entry : each(value)) {
            final List<String> names = entry instanceof final Map<?, ?> map
                    ? JsonValues.strings(map.get("names"))
                    : List.of();
            if (names.isEmpty()) {
                throw new ToolRefusal("Each entry in changes.extract needs its names: it replaces the entry that "
                                      + "extracts any of them, or is added; with \"remove\": true it removes that "
                                      + "entry. The extract list as it is: " + extractNames(extracts));
            }
            final List<Integer> found = new ArrayList<>();
            for (int n = 0; n < extracts.size(); n++) {
                if (extracts.get(n) instanceof final Map<?, ?> kept
                    && JsonValues.strings(kept.get("names")).stream().anyMatch(names::contains)) {
                    found.add(n);
                }
            }
            final String said = "extract " + String.join(", ", names);
            if (found.size() > 1) {
                throw new ToolRefusal("changes.extract: " + names + " are extracted by " + found.size() + " entries "
                                      + "(" + String.join("; ", found.stream()
                        .map(n -> String.join(", ", JsonValues.strings(((Map<?, ?>) extracts.get(n)).get("names"))))
                        .toList()) + "): change one entry at a time, naming only its fields");
            }
            if (JsonValues.truthy(((Map<?, ?>) entry).get("remove"))) {
                if (found.isEmpty()) {
                    final boolean hadIt = earlier != null && JsonValues.maps(earlier.get("extract")).stream()
                            .anyMatch(had -> JsonValues.strings(had.get("names")).stream().anyMatch(names::contains));
                    if (!hadIt) {
                        throw new ToolRefusal("changes.extract removes " + names + ", which no entry extracts (the "
                                              + "extract list: " + extractNames(extracts) + ")");
                    }
                    done.add(said + ALREADY_GONE);
                } else {
                    extracts.remove((int) found.getFirst());
                    done.add(said + " removed");
                }
            } else if (found.isEmpty()) {
                extracts.add(entry);
                done.add(said + " added");
            } else {
                extracts.set(found.getFirst(), entry);
                done.add(said + " replaced");
            }
        }
    }

    // Each pairs entry replaces the entry reading the same text (field or xpath, scope) in the same style, or is
    // added; with remove: true it removes that entry.
    private static void changePairs(final List<Object> pairs, final Object value, final List<String> done) {
        for (final Object entry : each(value)) {
            if (!(entry instanceof final Map<?, ?> given)) {
                throw new ToolRefusal("Each entry in changes.pairs is a pairs entry: {\"field\": ..., \"keys\": "
                                      + "[...]}, replacing the entry reading the same text in the same style");
            }
            final List<Object> reads = pairsReads(given);
            final String said = "pairs over " + ToolText.repr(String.valueOf(reads.get(0) != null
                    ? reads.get(0)
                    : reads.get(1))) + " (" + reads.get(3) + ")";
            int found = -1;
            for (int n = 0; n < pairs.size(); n++) {
                if (pairs.get(n) instanceof final Map<?, ?> kept && pairsReads(kept).equals(reads)) {
                    found = n;
                }
            }
            if (JsonValues.truthy(given.get("remove"))) {
                if (found < 0) {
                    throw new ToolRefusal("changes.pairs removes the " + said + ", which no pairs entry reads");
                }
                pairs.remove(found);
                done.add(said + " removed");
            } else if (found < 0) {
                pairs.add(entry);
                done.add(said + " added");
            } else {
                pairs.set(found, entry);
                done.add(said + " replaced");
            }
        }
    }

    // What a pairs entry reads: its text (field or xpath, and scope) and its style (mixed where none is given).
    private static List<Object> pairsReads(final Map<?, ?> entry) {
        final List<Object> out = new ArrayList<>();
        out.add(entry.get("field"));
        out.add(entry.get("xpath"));
        out.add(entry.get("scope"));
        out.add(entry.get("style") == null
                ? PairMap.MIXED
                : entry.get("style"));
        return out;
    }

    private static String extractNames(final List<Object> extracts) {
        return extracts.isEmpty()
                ? "none"
                : String.join("; ", extracts.stream()
                        .map(entry -> entry instanceof final Map<?, ?> map
                                ? String.join(", ", JsonValues.strings(map.get("names")))
                                : "?")
                        .toList());
    }

    private static void changeRules(final List<Object> rules,
                                    final Object value,
                                    final List<String> done,
                                    final Map<String, Object> earlier,
                                    final DataNaming naming) {
        for (final Object rule : each(value)) {
            if (!(rule instanceof final Map<?, ?> named) || !JsonValues.truthy(named.get("name"))) {
                throw new ToolRefusal("Each rule in changes.events needs its name: it changes the rule of that "
                                      + "name, or is added after the others");
            }
            final Object name = named.get("name");
            final int at = indexOf(rules, "name", name);
            if (JsonValues.truthy(named.get("remove"))) {
                if (at < 0) {
                    if (earlier == null || indexOf(listIn(copyMap(earlier), "events"), "name", name) < 0) {
                        throw new ToolRefusal("changes.events removes rule '" + str(name) + "', which the "
                                              + "mapping does not have (its rules: " + names(rules) + ")");
                    }
                    done.add("rule '" + str(name) + "'" + ALREADY_GONE);
                } else {
                    rules.remove(at);
                    done.add("rule '" + str(name) + "' removed");
                }
            } else if (at < 0) {
                // A change to a rule the mapping lacks is a new rule only when it is one (decided by the user
                // 2026-12-20; seen in chat 246: the agent named a rule by its catalogue TypeId, Send-TeamsMessage,
                // where the rule is send_teams_message, so its one entry removal was added as a ninth rule and
                // refused as "events[8].fields[0]: ... (none given)", which the agent read as a wrong path).
                notANewRule(named).ifPresent(why -> {
                    throw new ToolRefusal("changes.events has no rule '" + str(name) + "'"
                                          + ruleOfTypeId(rules, str(name)) + ", and " + why + ": change a rule "
                                          + "by its name (its rules: " + names(rules) + "), or add a rule with its "
                                          + "own fields");
                });
                final Object last = rules.isEmpty()
                        ? null
                        : rules.getLast();
                if (takesTheRest(last) && !takesTheRest(named)) {
                    // Added after it, the rule would never be reached (the XSLT writes no rule after one with no
                    // conditions), and a catch_all not last is refused: seen in testing, the agent removed the
                    // catch-all, added the rule, then added the catch-all back.
                    rules.add(rules.size() - 1, withoutReplace(named));
                    done.add("rule '" + str(name) + "' added before the catch-all '"
                             + str(((Map<?, ?>) last).get("name")) + "'");
                } else {
                    rules.add(withoutReplace(named));
                    done.add("rule '" + str(name) + "' added after the others");
                }
            } else if (JsonValues.truthy(named.get("replace"))) {
                final Map<?, ?> before = (Map<?, ?>) rules.get(at);
                rules.set(at, withoutReplace(named));
                done.add("rule '" + str(name) + "' replaced whole" + removed(entriesSaid(before),
                        entriesSaid(named), "entries"));
            } else {
                rules.set(at, changedRule((Map<?, ?>) rules.get(at), named, done, naming));
            }
        }
    }

    // What a replacement removed, for the change's report (seen in a SAP onboarding test, 2026-12-11: a rule replaced
    // whole with one entry dropped its other 76, said only as "replaced whole"): how many of those before are gone
    // and the first few; nothing where none is.
    private static String removed(final List<String> before, final List<String> after, final String what) {
        final Set<String> kept = new HashSet<>(after);
        final List<String> gone = before.stream().filter(entry -> !kept.contains(entry)).distinct().toList();
        if (gone.isEmpty()) {
            return "";
        }
        final int shown = 5;
        return ": " + gone.size() + " of " + before.stream().distinct().count() + " " + what + " removed ("
               + String.join(", ", gone.subList(0, Math.min(shown, gone.size()))) + (gone.size() > shown
                ? ", ..."
                : "") + ")";
    }

    // A rule's entries as a change's report names them: each of its fields by path (and Data name), each name of its
    // data list.
    private static List<String> entriesSaid(final Map<?, ?> rule) {
        final List<String> said = new ArrayList<>();
        if (rule.get("fields") instanceof final Collection<?> fields) {
            for (final Object entry : fields) {
                if (entry instanceof final Map<?, ?> map) {
                    final List<String> key = commonKey(map);
                    said.add(key.get(1).isEmpty()
                            ? key.get(0)
                            : key.get(0) + " (Data '" + key.get(1) + "')");
                }
            }
        }
        JsonValues.strings(rule.get("data")).forEach(name -> said.add("data '" + name + "'"));
        return said;
    }

    // Whether a rule takes every record the rules before it leave: one with no conditions (when), the catch-all.
    // Why a change naming no rule of the mapping isn't a new rule: it removes entries, which a new rule doesn't have.
    private static Optional<String> notANewRule(final Map<?, ?> named) {
        final List<?> fields = named.get("fields") instanceof final List<?> list
                ? list
                : List.of();
        return fields.stream().anyMatch(entry -> entry instanceof final Map<?, ?> map
                                                 && JsonValues.truthy(map.get("remove")))
                ? Optional.of("it removes entries, which a new rule doesn't have")
                : Optional.empty();
    }

    // The rules writing the name given as their event type (EventDetail/TypeId), said where it is one.
    private static String ruleOfTypeId(final List<Object> rules, final String typeId) {
        final List<String> writing = new ArrayList<>();
        for (final Object rule : rules) {
            if (rule instanceof final Map<?, ?> map && map.get("fields") instanceof final List<?> fields
                && fields.stream().anyMatch(entry -> entry instanceof final Map<?, ?> field
                                                     && "EventDetail/TypeId".equals(ToolText.strip(
                                                             str(field.get("path")), "/"))
                                                     && typeId.equalsIgnoreCase(str(field.get("value"))))) {
                writing.add("'" + str(map.get("name")) + "'");
            }
        }
        return writing.isEmpty()
                ? ""
                : " (the rule writing event type " + typeId + " is " + String.join(" or ", writing) + ")";
    }

    private static boolean takesTheRest(final Object rule) {
        return rule instanceof final Map<?, ?> map
               && (!(map.get("when") instanceof final Collection<?> when) || when.isEmpty());
    }

    // A rule with the keys given replacing its own, and its fields changed entry by entry.
    @SuppressWarnings("unchecked")
    private static Map<String, Object> changedRule(final Map<?, ?> rule,
                                                   final Map<?, ?> given,
                                                   final List<String> done,
                                                   final DataNaming naming) {
        final Map<String, Object> changed = (Map<String, Object>) copy(rule);
        final String said = "rule '" + str(given.get("name")) + "'";
        if (given.containsKey("fields")) {
            dataAsEntries(changed, naming);
        }
        for (final Map.Entry<?, ?> key : given.entrySet()) {
            final String name = String.valueOf(key.getKey());
            if ("name".equals(name)) {
                continue;
            }
            if ("fields".equals(name)) {
                final List<Object> fields = listIn(changed, "fields");
                for (final Object entry : each(key.getValue())) {
                    changeEntry(fields, entry, "changes.events", said + " entry", "Each entry in a rule's fields "
                                                                                + "needs its path (and data_name for "
                                                                                + "a Data entry): it replaces the "
                                                                                + "rule's entry with that path, or is "
                                                                                + "added, or with remove: true is "
                                                                                + "removed", done);
                }
            } else {
                changed.put(name, key.getValue());
                done.add(said + ": '" + name + "' replaced" + ("data".equals(name)
                        ? removed(JsonValues.strings(rule.get("data")), JsonValues.strings(key.getValue()), "names")
                        : ""));
            }
        }
        return changed;
    }

    // A rule's data list made the Data entries validating the rule makes of it ([EventRule]), so each can be changed
    // or removed by its path and data_name. Seen in eval case 56 (Haiku): a drafted rule's data list was Data entries
    // in the saved mapping the agent read, but not in the mapping the changes merged into, so removing one was refused
    // as one the mapping does not have, twice. A rule with no action element keeps its list, for validation to refuse
    // saying why.
    private static void dataAsEntries(final Map<String, Object> rule, final DataNaming naming) {
        final List<String> data = JsonValues.strings(rule.get("data"));
        if (data.isEmpty()) {
            return;
        }
        final List<Object> fields = listIn(rule, "fields");
        final List<String> paths = new ArrayList<>();
        final Set<List<String>> have = new HashSet<>();
        for (final Object entry : fields) {
            if (entry instanceof final Map<?, ?> map && map.get("path") instanceof final String path) {
                paths.add(path);
                have.add(List.of(ToolText.strip(path, "/"), commonKey(map).get(1)));
            }
        }
        final String home = MappingFacts.actionHome(paths);
        if (home == null) {
            return;
        }
        // Named as validating the rule names them (EventRule): beside the action element's own Data.
        final Map<String, String> written = new HashMap<>();
        for (final Object entry : fields) {
            if (entry instanceof final Map<?, ?> map && map.get("data_name") instanceof final String name
                && !JsonValues.truthy(map.get("data_parent"))
                && (home + "/Data").equals(ToolText.strip(str(map.get("path")), "/"))) {
                written.putIfAbsent(name, map.get("field") instanceof final String field
                        ? field
                        : null);
            }
        }
        final Map<String, String> dataNames = DataNames.dataListNames(data, naming, written);
        for (final String field : data) {
            final String dataName = dataNames.get(field);
            if (have.add(List.of(home + "/Data", dataName))) {
                final Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("path", home + "/Data");
                entry.put("data_name", dataName);
                entry.put("field", field);
                fields.add(entry);
            }
        }
        rule.remove("data");
    }

    // A rule as given, without the replace flag that only says how to apply it.
    @SuppressWarnings("unchecked")
    private static Map<String, Object> withoutReplace(final Map<?, ?> rule) {
        final Map<String, Object> copy = (Map<String, Object>) copy(rule);
        copy.remove("replace");
        return copy;
    }

    private static void changeCommon(final List<Object> entries, final Object value, final List<String> done) {
        for (final Object entry : each(value)) {
            changeEntry(entries, entry, "changes.common", "common", "Each entry in changes.common needs its path "
                                                                    + "(and data_name for a Data entry): it "
                                                                    + "replaces the entry with that path, or is "
                                                                    + "added", done);
        }
    }

    // One entry (of common, or of a rule's fields) replaced, added or removed by its path and Data name.
    private static void changeEntry(final List<Object> entries,
                                    final Object entry,
                                    final String changes,
                                    final String in,
                                    final String needsPath,
                                    final List<String> done) {
        if (!(entry instanceof final Map<?, ?> given) || !JsonValues.truthy(given.get("path"))) {
            throw new ToolRefusal(needsPath);
        }
        final List<String> found = commonKey(given);
        int at = -1;
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i) instanceof final Map<?, ?> other && commonKey(other).equals(found)) {
                at = i;
                break;
            }
        }
        if (JsonValues.truthy(given.get("remove"))) {
            if (at < 0) {
                // A Data entry needs its data_name too: the entries the path has are named (seen in testing: a
                // removal without it refused with no hint of why).
                final List<String> samePath = entries.stream()
                        .filter(other -> other instanceof final Map<?, ?> map && found.getFirst().equals(
                                commonKey(map).getFirst()))
                        .map(other -> told((Map<?, ?>) other, in))
                        .toList();
                throw new ToolRefusal(changes + " removes " + said(in, found) + ", which the mapping does not have"
                                      + (samePath.isEmpty()
                        ? ""
                        : " (it has " + String.join(", ", samePath) + ": remove one of these by its path and "
                          + "data_name, one with no data_name by its path alone)"));
            }
            entries.remove(at);
            done.add(said(in, found) + " removed");
        } else if (at < 0) {
            entries.add(entry);
            done.add(said(in, found) + " added");
        } else {
            entries.set(at, entry);
            done.add(said(in, found) + " replaced");
        }
    }

    // A common entry is known by its path and Data name (with the Data it is in, as FieldMapping.dataKey()).
    private static List<String> commonKey(final Map<?, ?> entry) {
        final Object dataName = entry.get("data_name");
        final Object dataParent = entry.get("data_parent");
        return List.of(str(entry.get("path")), !JsonValues.truthy(dataName)
                ? ""
                : JsonValues.truthy(dataParent)
                        ? str(dataParent) + "/" + str(dataName)
                        : str(dataName));
    }

    private static String said(final String in, final List<String> key) {
        return in + " '" + key.get(0) + "'" + (key.get(1).isEmpty()
                ? ""
                : " (Data '" + key.get(1) + "')");
    }

    // An entry as a refusal lists it, told apart from the others of its path (seen in eval case 56: several entries
    // 'EventDetail/View/Data', one with no name, listed by path alone, and the agent sent the same call again): its
    // Data name, or that it has none, and what it reads, e.g. `entry 'EventDetail/View/Data' (no data_name; pair
    // 'props')`.
    private static String told(final Map<?, ?> entry, final String in) {
        final List<String> key = commonKey(entry);
        final List<String> parts = new ArrayList<>();
        parts.add(key.get(1).isEmpty()
                ? "no data_name"
                : "Data '" + key.get(1) + "'");
        reads(entry).ifPresent(parts::add);
        return in + " '" + key.get(0) + "' (" + String.join("; ", parts) + ")";
    }

    // What an entry reads, by the first of its keys that says: `field 'user'`, `pair 'props'` (a key holding an
    // object by its first text), `any_of ['a', 'b']`; empty if none does.
    private static Optional<String> reads(final Map<?, ?> entry) {
        for (final String key : SOURCE_KEYS) {
            final Object value = entry.get(key);
            if (!JsonValues.truthy(value)) {
                continue;
            }
            if (value instanceof final Map<?, ?> map) {
                return Optional.of(map.values().stream()
                        .filter(String.class::isInstance)
                        .findFirst()
                        .map(text -> key + " '" + shortened((String) text) + "'")
                        .orElse(key));
            }
            return Optional.of(value instanceof final String text
                    ? key + " '" + shortened(text) + "'"
                    : key + " " + shortened(ToolText.repr(value)));
        }
        return Optional.empty();
    }

    private static String shortened(final String text) {
        return text.length() <= MAX_READS_LENGTH
                ? text
                : text.substring(0, MAX_READS_LENGTH) + "...";
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> changesOf(final Object changes, final String message) {
        if (!(changes instanceof final Map<?, ?> map) || map.isEmpty()) {
            throw new ToolRefusal(message);
        }
        return (Map<String, Object>) map;
    }

    // The list held at a key of the merged mapping, made if it isn't there.
    @SuppressWarnings("unchecked")
    private static List<Object> listIn(final Map<String, Object> merged, final String key) {
        if (merged.get(key) instanceof final List<?> list) {
            return (List<Object>) list;
        }
        final List<Object> made = new ArrayList<>();
        merged.put(key, made);
        return made;
    }

    // A change's value: a list of entries, or one entry on its own.
    private static List<?> each(final Object value) {
        return value instanceof final List<?> list
                ? list
                : Collections.singletonList(value);
    }

    private static int indexOf(final List<Object> items, final String key, final Object value) {
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i) instanceof final Map<?, ?> item && Objects.equals(item.get(key), value)) {
                return i;
            }
        }
        return -1;
    }

    // The items' names, as a list's text: `['a', 'b']`.
    private static String names(final List<Object> items) {
        final List<Object> names = new ArrayList<>();
        for (final Object item : items) {
            names.add(item instanceof final Map<?, ?> map
                    ? map.get("name")
                    : null);
        }
        return ToolText.repr(names);
    }

    // A JSON value as text: a string as it is, anything else as its literal.
    private static String str(final Object value) {
        return value instanceof final String text
                ? text
                : ToolText.repr(value);
    }

    // A deep copy of JSON-like values: maps and lists copied, so the base is left alone.
    private static Map<String, Object> copyMap(final Map<String, Object> map) {
        final Map<String, Object> out = new LinkedHashMap<>();
        map.forEach((key, value) -> out.put(key, copy(value)));
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Object copy(final Object value) {
        if (value instanceof final Map<?, ?> map) {
            return copyMap((Map<String, Object>) map);
        }
        if (value instanceof final List<?> list) {
            final List<Object> out = new ArrayList<>(list.size());
            list.forEach(item -> out.add(copy(item)));
            return out;
        }
        return value;
    }


    // --------------------------------------------------------------------------------


    /// The merged mapping and what each change did.
    ///
    /// @param merged The mapping (or plan) with the changes merged in.
    /// @param done   What each change did, e.g. `rule 'logon' replaced`.
    public record Applied(Map<String, Object> merged, List<String> done) {

    }
}
