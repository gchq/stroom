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

package stroom.ai.impl.tools.indexing;

import stroom.ai.impl.tools.ToolText;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/// What an index plan's fields mean: which event paths a plan source names (`*` for one element, `//` for any
/// between), how often a source is populated, the logical types and what each backend makes of them.
public final class FieldPlans {

    /// The logical types a planned field may have.
    public static final List<String> LOGICAL_TYPES = List.of("id", "keyword", "text", "date", "long", "double",
            "boolean", "ip");
    /// The backends.
    public static final List<String> BACKENDS = List.of("lucene", "elasticsearch");
    /// Each logical type (and `constant`, [PlannedField#CONSTANT]) as a Lucene index doc's field type and analyzer.
    /// Lucene has no working KEYWORD field type: a keyword is TEXT with the KEYWORD analyzer (found against Stroom
    /// 7.13). A constant is a keyword the indexing XSLT writes in every document.
    public static final Map<String, List<String>> LUCENE = lucene();
    /// Each logical type (and `constant`, [PlannedField#CONSTANT]) as an Elasticsearch mapping type.
    public static final Map<String, String> ELASTIC = elastic();
    /// Elasticsearch's metadata fields: a document holding one at its top level is rejected.
    public static final List<String> ES_METADATA = List.of("_id", "_index", "_source", "_routing", "_ignored",
            "_ignored_source", "_seq_no", "_primary_term", "_version", "_field_names", "_doc_count", "_tier",
            "_data_stream_timestamp", "_meta", "_nested_path", "_tsid", "_size", "_feature");
    /// Elasticsearch's built-in component template mapping ECS fields (8.13 and later): composed by an ECS plan's
    /// template.
    public static final String ECS_COMPONENT = EcsSchema.COMPONENT;
    /// The fields of a discovery plan: name, type and source (none: the discovery's timestamp field).
    public static final List<List<String>> DISCOVERY_FIELDS = List.of(
            List.of("StreamId", "id", "stroom:stream-id()"),
            List.of("EventId", "id", "stroom:record-no()"),
            List.of("@timestamp", "date", ""));

    private static final Set<String> TEXT_TYPES = Set.of("keyword", "text");
    private static final Pattern ANY_ACTION = Pattern.compile("^EventDetail/Network/[^/]+/(?=.)");

    private FieldPlans() {
        // Static only.
    }

    /// Whether a planned field of the type indexes any text as it is: a keyword or text field does, a number,
    /// date, address or boolean field refuses a value not of its kind.
    ///
    /// @param type A planned field's logical type ([#LOGICAL_TYPES]), or null.
    /// @return True for `keyword` and `text`.
    public static boolean takesText(final String type) {
        return type != null && TEXT_TYPES.contains(type);
    }

    /// @param source A plan field's source.
    /// @return True if it names several paths (`*`, `//`, or a union of paths).
    static boolean wild(final String source) {
        return source.contains("*") || source.contains("//") || branches(source).size() > 1;
    }

    /// The paths of a union (`EventSource/User | EventDetail//User`), each as it is; a source of one path is that
    /// path. A `|` inside a predicate or a quoted value is part of its path.
    ///
    /// @param source A plan field's source.
    /// @return Its paths, stripped.
    public static List<String> branches(final String source) {
        final List<String> out = new ArrayList<>();
        final StringBuilder current = new StringBuilder();
        int depth = 0;
        char quote = 0;
        for (int i = 0; i < source.length(); i++) {
            final char ch = source.charAt(i);
            if (quote != 0) {
                if (ch == quote) {
                    quote = 0;
                }
            } else if (ch == '\'' || ch == '"') {
                quote = ch;
            } else if (ch == '[' || ch == '(') {
                depth++;
            } else if (ch == ']' || ch == ')') {
                depth--;
            } else if (ch == '|' && depth == 0) {
                out.add(current.toString().strip());
                current.setLength(0);
                continue;
            }
            current.append(ch);
        }
        out.add(current.toString().strip());
        return out;
    }

    /// Whether a plan source names this event path, step by step as the XPath it is: `*` stands for one element
    /// (EventDetail/Network/*/Source/Device/IPAddress names the source address of a Permit, a Deny, a Connect...),
    /// and `//` for any elements between (EventDetail//Object/Name names View/Object/Name and
    /// Export/Source/Object/Name). Seen: an agent's EventDetail//Object/Name taken as matching nothing, its paths
    /// reported as not mapped. An absence test (`TypeId[not(...)]`, as [#orElse] writes) names the path it tests.
    /// A step's predicate is matched as it is; a step without one names the element whatever the path's predicate
    /// (`Data/Data` reads `Data[@Name='a']/Data`), and one naming a position of nested Data (`Data[@Name='2']`)
    /// names the path's pooled step (`Data`, [NestedData]).
    ///
    /// @param source A plan field's source.
    /// @param path   An event path, e.g. `EventDetail/View/Object/Name`.
    /// @return True if the source names it.
    public static boolean sourceMatches(final String source, final String path) {
        final List<String> branches = branches(source);
        if (branches.size() > 1) {
            return branches.stream().anyMatch(branch -> sourceMatches(branch, path));
        }
        final String plain = withoutAbsenceTests(source);
        if (!plain.equals(source)) {
            return sourceMatches(plain, path);
        }
        if (source.equals(path)) {
            return true;
        }
        final List<String> want = new ArrayList<>(steps(ToolText.strip(source, "/")));
        if (source.startsWith("//")) {
            want.addFirst("");
        }
        return stepsMatch(want, 0, steps(ToolText.strip(path, "/")), 0);
    }

    /// Whether a plan source reads a nested Data or anything below it: a branch, or the start of one, names its
    /// path.
    ///
    /// @param source A plan field's source.
    /// @param path   A nested Data's path, e.g. `EventDetail/Update/After/User/Data[@Name='Roles']`.
    /// @return True if it does.
    public static boolean readsWithin(final String source, final String path) {
        if (source == null || source.isEmpty() || source.startsWith("@")) {
            return false;
        }
        for (final String branch : branches(withoutAbsenceTests(source))) {
            final List<String> steps = steps(branch);
            for (int n = steps.size(); n > 0; n--) {
                final String start = String.join("/", steps.subList(0, n));
                if (!start.isEmpty() && !start.endsWith("/") && sourceMatches(start, path)) {
                    return true;
                }
            }
        }
        return false;
    }

    // The source's steps from i match the path's from j: an empty step (from //) any steps between.
    private static boolean stepsMatch(final List<String> want, final int i, final List<String> have, final int j) {
        if (i == want.size()) {
            return j == have.size();
        }
        if (want.get(i).isEmpty()) {
            for (int k = j; k <= have.size(); k++) {
                if (stepsMatch(want, i + 1, have, k)) {
                    return true;
                }
            }
            return false;
        }
        return j < have.size() && stepMatches(want.get(i), have.get(j)) && stepsMatch(want, i + 1, have, j + 1);
    }

    // One step: the element's name (or *), then the predicate if the source has one.
    private static boolean stepMatches(final String want, final String have) {
        final int wantAt = want.indexOf('[');
        final int haveAt = have.indexOf('[');
        final String wantName = wantAt < 0
                ? want
                : want.substring(0, wantAt);
        final String haveName = haveAt < 0
                ? have
                : have.substring(0, haveAt);
        if (!"*".equals(wantName) && !wantName.equals(haveName)) {
            return false;
        }
        if (wantAt < 0) {
            return true;
        }
        return want.equals(have) || NestedData.pooled(want).equals(have);
    }

    /// A source reading one path, else (for an event without it) another: a union of the first and the second
    /// where the event has no first, so each event gives one of them. Asked for by the user: ECS's event.action from
    /// an action's Action, else from the event's TypeId, as most actions have no Action element.
    ///
    /// @param path     The path read first, relative to the Event (e.g. `EventDetail/*/Action`).
    /// @param fallback The path read where the event has none of the first (e.g. `EventDetail/TypeId`).
    /// @return The source, e.g. `EventDetail/*/Action | EventDetail/TypeId[not(../../EventDetail/*/Action)]`.
    public static String orElse(final String path, final String fallback) {
        // From the fallback's element back up to the Event, where the first path starts.
        final String up = "../".repeat(steps(fallback).size());
        return path + " | " + fallback + "[not(" + up + path + ")]";
    }

    // A source with its absence tests ([not(...)], as orElse writes) left out: a test narrows which elements are
    // read, not the path they are at.
    static String withoutAbsenceTests(final String source) {
        final StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < source.length()) {
            if (source.startsWith("[not(", i)) {
                int depth = 0;
                int j = i;
                for (; j < source.length(); j++) {
                    final char ch = source.charAt(j);
                    if (ch == '[') {
                        depth++;
                    } else if (ch == ']') {
                        depth--;
                        if (depth == 0) {
                            break;
                        }
                    }
                }
                i = j + 1;
            } else {
                out.append(source.charAt(i));
                i++;
            }
        }
        return out.toString();
    }

    /// @param source     A plan field's source.
    /// @param population The % of events each path is populated in.
    /// @return How often the source is populated: its path's share, else the shares of the paths it names summed
    /// (a wildcard's: an event has one Network action), at most 100; null if none of its paths is.
    public static Double populationOf(final String source, final Map<String, ? extends Number> population) {
        final Number exact = population.get(source);
        if (exact != null && !wild(source)) {
            return exact.doubleValue();
        }
        double sum = 0;
        boolean hit = false;
        for (final Map.Entry<String, ? extends Number> entry : population.entrySet()) {
            if (sourceMatches(source, entry.getKey())) {
                sum += entry.getValue().doubleValue();
                hit = true;
            }
        }
        return hit
                ? Math.min(100.0, sum)
                : null;
    }

    /// @param path An event path.
    /// @return A Network path with its action as `*`: the field is the same whichever action the event records.
    public static String anyAction(final String path) {
        return ANY_ACTION.matcher(path).replaceFirst("EventDetail/Network/*/");
    }

    /// @param path A plain path, e.g. `EventDetail/Data[@Name='a/b']/@Value`.
    /// @return Its steps, a predicate kept with its step (`Data[@Name='a/b']` is one step).
    static List<String> steps(final String path) {
        final List<String> steps = new ArrayList<>();
        int depth = 0;
        final StringBuilder current = new StringBuilder();
        for (int i = 0; i < path.length(); i++) {
            final char ch = path.charAt(i);
            if (ch == '/' && depth == 0) {
                steps.add(current.toString());
                current.setLength(0);
                continue;
            }
            if (ch == '[') {
                depth++;
            } else if (ch == ']') {
                depth--;
            }
            current.append(ch);
        }
        steps.add(current.toString());
        return steps;
    }

    /// @param text An XPath.
    /// @return It as an attribute value written between double quotes. Seen: `Data[@Name="time"]` was written as
    /// it is, and the XSLT didn't parse.
    static String quoted(final String text) {
        return text.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;");
    }

    private static Map<String, List<String>> lucene() {
        final Map<String, List<String>> types = new LinkedHashMap<>();
        types.put("id", List.of("ID", "KEYWORD"));
        types.put("keyword", List.of("TEXT", "KEYWORD"));
        types.put("text", List.of("TEXT", "ALPHA_NUMERIC"));
        types.put("date", List.of("DATE", "KEYWORD"));
        types.put("long", List.of("LONG", "KEYWORD"));
        types.put("double", List.of("DOUBLE", "KEYWORD"));
        types.put("boolean", List.of("TEXT", "KEYWORD"));
        types.put("ip", List.of("TEXT", "KEYWORD"));
        types.put(PlannedField.CONSTANT, List.of("TEXT", "KEYWORD"));
        return Collections.unmodifiableMap(types);
    }

    private static Map<String, String> elastic() {
        final Map<String, String> types = new LinkedHashMap<>();
        types.put("id", "long");
        types.put("keyword", "keyword");
        types.put("text", "text");
        types.put("date", "date");
        types.put("long", "long");
        types.put("double", "double");
        types.put("boolean", "boolean");
        types.put("ip", "ip");
        types.put(PlannedField.CONSTANT, "constant_keyword");
        types.put(PlannedField.FLATTENED, "flattened");
        return Collections.unmodifiableMap(types);
    }
}
