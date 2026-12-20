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
import stroom.ai.impl.tools.ToolText;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// A mapping (as JSON) made smaller to send, meaning the same, and messages made fewer, to shrink a draft's reply.
public final class MappingCompaction {

    private static final Set<String> PLAIN_DATA_KEYS = Set.of("path", "field", "data_name");
    private static final Pattern RULE = Pattern.compile("^\\[([^\\]]+)\\] (.*)$", Pattern.DOTALL);
    private static final Pattern LIST = Pattern.compile("\\[('[^\\]]*')\\]");
    private static final Pattern QUOTED = Pattern.compile("'([^']*)'");

    private MappingCompaction() {
        // Static only.
    }

    /// The mapping with each rule's plain Data entries (a field as Data of its action element, named after itself)
    /// folded into its data list: the same mapping, a third smaller, so a draft fits the client's reply inline.
    ///
    /// @param mapping A mapping's JSON.
    /// @return The mapping's JSON with the data lists.
    public static Map<String, Object> compactRules(final Map<String, Object> mapping) {
        final Map<String, Object> out = new LinkedHashMap<>(mapping);
        final List<Object> events = new ArrayList<>();
        out.put("events", events);
        for (final Map<String, Object> given : JsonValues.maps(mapping.get("events"))) {
            Map<String, Object> rule = given;
            final List<Map<String, Object>> fields = JsonValues.maps(rule.get("fields"));
            final List<String> paths = fields.stream()
                    .map(field -> text(field.get("path")))
                    .filter(path -> !path.endsWith("/Data"))
                    .toList();
            final String home = Objects.requireNonNullElse(MappingFacts.actionHome(paths), "");
            final List<Map<String, Object>> plain = new ArrayList<>();
            for (final Map<String, Object> field : fields) {
                final String name = field.get("field") instanceof final String text
                        ? text
                        : null;
                if (!home.isEmpty() && !home.endsWith("/Unknown") && (home + "/Data").equals(field.get("path"))
                    && name != null && !name.isEmpty() && name.equals(field.get("data_name"))
                    && PLAIN_DATA_KEYS.containsAll(field.keySet())) {
                    plain.add(field);
                }
            }
            if (!plain.isEmpty()) {
                rule = new LinkedHashMap<>(rule);
                rule.put("fields", fields.stream().filter(field -> !plain.contains(field)).toList());
                final List<Object> data = new ArrayList<>(JsonValues.listOrEmpty(given.get("data")));
                plain.forEach(field -> data.add(field.get("field")));
                rule.put("data", data);
            }
            events.add(rule);
        }
        return out;
    }

    /// Messages the same but for their rule (and the list they name) as fewer, `[rule1, rule2] ...`: six rules'
    /// "required [...] are left out" warnings were a quarter of a draft's reply. The lists are merged, and an item
    /// not every rule names is followed by the rules that do (`(item: rule1 only)`; otherwise eight rules' lists
    /// merged would say a View rule left Send/Source, Move/Source and Update/After out, and the agent would ask the
    /// user about each and put 'Unknown' in all of them).
    ///
    /// @param messages Problems or warnings.
    /// @return Them grouped, in order of each group's first.
    public static List<String> grouped(final List<String> messages) {
        final Map<String, List<String[]>> groups = new LinkedHashMap<>();
        for (final String message : messages) {
            final Matcher found = RULE.matcher(message);
            final String rule;
            final String body;
            if (found.find()) {
                rule = found.group(1);
                body = found.group(2);
            } else {
                rule = "";
                body = message;
            }
            final String key = rule.isEmpty()
                    ? message
                    : LIST.matcher(body).replaceAll(Matcher.quoteReplacement("[…]"));
            groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(new String[]{rule, body});
        }
        final List<String> out = new ArrayList<>();
        for (final List<String[]> members : groups.values()) {
            if (members.size() == 1 || members.getFirst()[0].isEmpty()) {
                members.forEach(member -> out.add(member[0].isEmpty()
                        ? member[1]
                        : "[" + member[0] + "] " + member[1]));
                continue;
            }
            // Each item with the rules naming it, in order of first mention; then the items by those rules.
            final Map<String, List<String>> rulesByItem = new LinkedHashMap<>();
            for (final String[] member : members) {
                final Matcher list = LIST.matcher(member[1]);
                if (list.find()) {
                    final Matcher quoted = QUOTED.matcher(list.group(1));
                    while (quoted.find()) {
                        rulesByItem.computeIfAbsent(quoted.group(1), ignored -> new ArrayList<>()).add(member[0]);
                    }
                }
            }
            if (rulesByItem.isEmpty()) {
                out.add("[" + String.join(", ", members.stream().map(member -> member[0]).toList()) + "] "
                        + members.getFirst()[1]);
                continue;
            }
            final List<String> allRules = members.stream().map(member -> member[0]).distinct().toList();
            final List<String> only = new ArrayList<>();
            rulesByItem.forEach((item, rules) -> {
                if (!new LinkedHashSet<>(rules).containsAll(allRules)) {
                    only.add(item + ": " + String.join(", ", rules.stream().distinct().toList()) + " only");
                }
            });
            final String list = ToolText.list(List.copyOf(rulesByItem.keySet())) + (only.isEmpty()
                    ? ""
                    : " (" + String.join("; ", only) + ")");
            out.add("[" + String.join(", ", allRules) + "] "
                    + LIST.matcher(members.getFirst()[1]).replaceFirst(Matcher.quoteReplacement(list)));
        }
        return out;
    }

    private static String text(final Object value) {
        return value instanceof final String text
                ? text
                : "";
    }
}
