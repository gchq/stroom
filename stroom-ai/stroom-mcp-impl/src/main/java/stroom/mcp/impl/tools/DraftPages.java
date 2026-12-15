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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// A draft's rules a page at a time, by event type (decided by the user, 2026-12-15): `draft_translation_mapping
/// event_types=` gives only the named event types' rules, in full, from the draft the server holds, without drafting
/// or saving anything again. Seen in a colleague's onboarding (2026-12-15): a draft of 4,845,008 characters, outlined
/// and saved, and most of the agent's helper calls spent digging single event types' rules out of the saved file with
/// jq, grep and read_file.
///
/// An event type is named by the TypeId its rules write as a fixed value, else (a TypeId read from a field) by its
/// rule's name; a rule's own name is taken too.
final class DraftPages {

    /// The argument naming the event types whose rules to give.
    static final String ARG = "event_types";

    // The most known names a refusal of an unknown one suggests.
    private static final int CLOSEST = 5;
    private static final String TYPE_ID = "EventDetail/TypeId";
    private static final String EVENTS = "events";
    private static final String NAME = "name";

    private DraftPages() {
        // Static only.
    }

    /// @param rule A rule of a drafted mapping.
    /// @return The event type it is of: the TypeId it writes as a fixed value, else its own name.
    static String typeName(final Map<String, Object> rule) {
        return JsonValues.maps(rule.get("fields")).stream()
                .filter(field -> TYPE_ID.equals(field.get("path")) && field.get("value") != null)
                .map(field -> ToolText.str(field.get("value")))
                .filter(value -> !value.isBlank())
                .findFirst()
                .orElseGet(() -> ToolText.str(rule.get(NAME)));
    }

    /// @param rule A rule of a drafted mapping.
    /// @return How many fields it carries as Data: its Data entries and its compact `data` list.
    static int dataCount(final Map<String, Object> rule) {
        final long entries = JsonValues.maps(rule.get("fields")).stream()
                .filter(field -> JsonValues.truthy(field.get("data_name")))
                .count();
        return (int) entries + JsonValues.listOrEmpty(rule.get("data")).size();
    }

    /// @param mapping A drafted mapping.
    /// @return Each event type, in the rules' order, by the name `event_types=` takes, to its rules and Data
    /// counted, e.g. `"Authenticate-Logon": "2 rules, 14 Data"`.
    static Map<String, Object> listing(final Map<String, Object> mapping) {
        final Map<String, int[]> counts = new LinkedHashMap<>();
        for (final Map<String, Object> rule : JsonValues.maps(mapping.get(EVENTS))) {
            final int[] count = counts.computeIfAbsent(typeName(rule), name -> new int[2]);
            count[0]++;
            count[1] += dataCount(rule);
        }
        final Map<String, Object> listed = new LinkedHashMap<>();
        counts.forEach((name, count) -> listed.put(name, count[0] + (count[0] == 1
                ? " rule, "
                : " rules, ") + count[1] + " Data"));
        return listed;
    }

    /// @param mapping The drafted mapping the server holds.
    /// @param asked   The event types asked for, each a TypeId or a rule's name.
    /// @param build   The build the draft is of, or null: for the refusal.
    /// @return The rules of the event types asked for, in the mapping's order.
    /// @throws ToolRefusal if a name is no event type's nor rule's in the draft, naming the closest that are.
    static List<Map<String, Object>> rulesOf(final Map<String, Object> mapping,
                                             final List<String> asked,
                                             final String build) {
        final List<Map<String, Object>> rules = JsonValues.maps(mapping.get(EVENTS));
        final boolean[] chosen = new boolean[rules.size()];
        for (final String name : asked) {
            boolean found = false;
            for (int i = 0; i < rules.size(); i++) {
                if (matches(rules.get(i), name, false)) {
                    chosen[i] = true;
                    found = true;
                }
            }
            if (!found) {
                // Any case, where none is named as given.
                for (int i = 0; i < rules.size(); i++) {
                    if (matches(rules.get(i), name, true)) {
                        chosen[i] = true;
                        found = true;
                    }
                }
            }
            if (!found) {
                throw new ToolRefusal(unknown(name, rules, build));
            }
        }
        // In the mapping's order, as the rules are tried.
        final List<Map<String, Object>> given = new ArrayList<>();
        for (int i = 0; i < rules.size(); i++) {
            if (chosen[i]) {
                given.add(rules.get(i));
            }
        }
        return given;
    }

    private static boolean matches(final Map<String, Object> rule, final String name, final boolean anyCase) {
        final String typeName = typeName(rule);
        final String ruleName = ToolText.str(rule.get(NAME));
        return anyCase
                ? name.equalsIgnoreCase(typeName) || name.equalsIgnoreCase(ruleName)
                : name.equals(typeName) || name.equals(ruleName);
    }

    /// @param asked The `event_types` argument's items.
    /// @return Them stripped, without blanks or repeats.
    static List<String> names(final List<String> asked) {
        return asked.stream()
                .map(String::strip)
                .filter(name -> !name.isEmpty())
                .distinct()
                .toList();
    }

    /// @param build The build, or null for the draft made with none.
    /// @return The refusal of event_types where the server holds no draft.
    static String noDraft(final String build) {
        return (build == null
                ? "No draft is held for this session"
                : "No draft is held for build '" + build + "'")
               + ": draft first (draft_translation_mapping without " + ARG + ").";
    }

    private static String unknown(final String name,
                                  final List<Map<String, Object>> rules,
                                  final String build) {
        final List<String> known = new ArrayList<>();
        rules.forEach(rule -> {
            known.add(typeName(rule));
            known.add(ToolText.str(rule.get(NAME)));
        });
        final List<String> distinct = known.stream().filter(text -> !text.isBlank()).distinct().toList();
        final List<String> closest = FeedNames.closest(name, distinct, CLOSEST);
        final List<String> said = closest.isEmpty()
                ? distinct.subList(0, Math.min(CLOSEST, distinct.size()))
                : closest;
        return "No event type '" + name + "' in the draft"
               + (build == null
                ? ""
                : " of build '" + build + "'")
               + (closest.isEmpty()
                ? "; its event types include: "
                : "; closest: ")
               + String.join(", ", said) + ".";
    }
}
