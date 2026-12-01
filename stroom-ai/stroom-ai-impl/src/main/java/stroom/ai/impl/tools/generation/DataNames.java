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

import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.sample.JsonFieldNames;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The Names of Data elements (decided by the user 2026-12-01): a Data is named by the item it holds
/// (`TargetUserName`), never by the path or selector its value is read by (`EventData/Data[@Name='TargetUserName']`,
/// `EventData/Data/@Name`). A data_name that reads like one (holding `/`, `@`, `[`, `(` or `*`) is refused, with the
/// item's name offered.
public final class DataNames {

    // The characters of a selector, never of a Data's Name.
    private static final Pattern SELECTOR = Pattern.compile("[/@\\[(*]");
    // A step's predicate on an attribute's value: the item's name, where it keys its siblings.
    private static final Pattern KEYED = Pattern.compile("\\[\\s*@(?:(?:[\\w.-]+|\\*):)?[\\w.-]+\\s*=\\s*"
                                                         + "(['\"])(.*?)\\1\\s*]");
    private static final Pattern NOT_NAME = Pattern.compile("[/@\\[\\]()*]+");
    // The most rounds of telling names apart.
    private static final int MAX_ROUNDS = 8;

    private DataNames() {
        // Static only.
    }

    /// @param dataName A data_name.
    /// @return Whether it reads like a path or selector rather than a name.
    public static boolean selectorLike(final String dataName) {
        return dataName != null && SELECTOR.matcher(dataName).find();
    }

    /// @param path     The entry's path.
    /// @param dataName Its data_name.
    /// @param field    Its field, or null.
    /// @return Why the data_name is refused, with the name to give instead; null where it is a name (or the key its
    /// field names in brackets, `labels['app.kubernetes.io/name']`: a key's own spelling, not a selector).
    static String problem(final String path, final String dataName, final String field) {
        if (!selectorLike(dataName) || quotedKey(field, dataName)) {
            return null;
        }
        return "'" + path + "': data_name " + ToolText.repr(dataName) + " reads like a path or selector (it holds "
               + "/, @, [, ( or *), not a name: a Data is named by the item it holds, as a reader of the events "
               + "searches it, e.g. data_name " + ToolText.repr(itemName(dataName)) + " (the field read stays "
               + "as it is)";
    }

    /// @param field A field, as the mapping reads it.
    /// @return The name of the item it holds, as its Data is named: a path's last step (an attribute's name, a
    /// sibling keyed by an attribute that value: `EventData/Data[@Name='TargetUserName']` is `TargetUserName`), a
    /// field with no path itself; what no name holds left out.
    public static String itemName(final String field) {
        if (field == null || !selectorLike(field)) {
            return field;
        }
        if (bracketedJson(field)) {
            // A JSON key given in brackets (`labels['app.kubernetes.io/name']`): the key, as it is spelt.
            final List<String> keys = JsonFieldNames.keys(field);
            if (!keys.isEmpty()) {
                return keys.getLast();
            }
        }
        final List<String> steps = steps(field);
        final String last = steps.isEmpty()
                ? field
                : steps.getLast();
        return stepName(last, field);
    }

    /// @param fields Fields, as the mapping reads them.
    /// @return Each one's item name ([#itemName(String)]), told apart where two would be named alike by the steps
    /// before them (`Root/User` and `Root/Target/User`: `Root.User` and `Target.User`).
    public static Map<String, String> itemNames(final Collection<String> fields) {
        final List<String> distinct = new ArrayList<>(new LinkedHashSet<>(fields));
        final Map<String, Integer> depth = new HashMap<>();
        distinct.forEach(field -> depth.put(field, 1));
        Map<String, String> named = named(distinct, depth);
        for (int round = 0; round < MAX_ROUNDS; round++) {
            final Map<String, List<String>> byName = new LinkedHashMap<>();
            named.forEach((field, name) -> byName.computeIfAbsent(name, ignored -> new ArrayList<>()).add(field));
            boolean clash = false;
            for (final List<String> same : byName.values()) {
                if (same.size() > 1) {
                    for (final String field : same) {
                        if (depth.get(field) < steps(field).size()) {
                            depth.merge(field, 1, Integer::sum);
                            clash = true;
                        }
                    }
                }
            }
            if (!clash) {
                break;
            }
            named = named(distinct, depth);
        }
        return named;
    }

    private static Map<String, String> named(final List<String> fields, final Map<String, Integer> depth) {
        final Map<String, String> out = new LinkedHashMap<>();
        for (final String field : fields) {
            final List<String> steps = steps(field);
            final int take = depth.get(field);
            if (!selectorLike(field) || bracketedJson(field) || steps.size() <= 1 || take <= 1) {
                out.put(field, itemName(field));
                continue;
            }
            final List<String> names = new ArrayList<>();
            for (final String step : steps.subList(steps.size() - Math.min(take, steps.size()), steps.size())) {
                names.add(stepName(step, field));
            }
            out.put(field, String.join(".", names));
        }
        return out;
    }

    // Whether a field names a JSON key in brackets (`a['b.c']`), not an XML predicate (`a[@b='c']`).
    private static boolean bracketedJson(final String field) {
        return field.contains("['") || field.contains("[\"");
    }

    // Whether a data_name is the last key its field names in brackets.
    private static boolean quotedKey(final String field, final String dataName) {
        if (field == null || !bracketedJson(field)) {
            return false;
        }
        final List<String> keys = JsonFieldNames.keys(field);
        return !keys.isEmpty() && keys.getLast().equals(dataName);
    }

    // A step's name: an attribute's, a keyed sibling's key value, else the element's local name.
    private static String stepName(final String step, final String field) {
        final Matcher keyed = KEYED.matcher(step);
        String name;
        if (!step.startsWith("@") && keyed.find()) {
            name = keyed.group(2);
        } else {
            name = step.startsWith("@")
                    ? step.substring(1)
                    : step;
            if (name.indexOf('[') >= 0) {
                name = name.substring(0, name.indexOf('['));
            }
            // A prefix (`*:`, `e:`) is no part of the name.
            name = name.substring(name.lastIndexOf(':') + 1);
        }
        final String cleaned = ToolText.strip(NOT_NAME.matcher(name).replaceAll("_"), "_");
        return cleaned.isEmpty()
                ? ToolText.strip(NOT_NAME.matcher(field).replaceAll("_"), "_")
                : cleaned;
    }

    // A path's steps, split at slashes outside predicates and quotes, empty steps (of //) left out.
    private static List<String> steps(final String path) {
        final List<String> out = new ArrayList<>();
        int depth = 0;
        char quote = 0;
        int start = 0;
        for (int i = 0; i < path.length(); i++) {
            final char c = path.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth--;
            } else if (c == '/' && depth == 0) {
                if (i > start) {
                    out.add(path.substring(start, i));
                }
                start = i + 1;
            }
        }
        if (start < path.length()) {
            out.add(path.substring(start));
        }
        return out;
    }
}
