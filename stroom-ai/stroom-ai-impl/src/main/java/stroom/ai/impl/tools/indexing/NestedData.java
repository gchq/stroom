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
import stroom.ai.impl.tools.generation.XPathText;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// Nested Data in the Events (a Data holding Data, as a structured old/new value is written: an object a Data per
/// key, name/value items a Data per name, any other list a Data per position, 1-based) and how an index plans it
/// (decided by the user, 2026-12-02).
///
/// Paths name each Data a path passes through by its Name (`Data[@Name='StrongAuthenticationMethod']/Data/...`),
/// except a position's, whose step has no predicate: the items of a list pool, so one field holds every item's
/// value. A nested Data is planned by its shape in the sample:
///
/// * its names the same in each event (at most [#MAX_NAMED], most of them in every event that holds it): a
///   keyword field per name, several values each where a list's items pool;
/// * its names varying between events (more than [#MAX_NAMED], most of them not in every event, or a list mixing
///   single values and objects): one Elasticsearch object mapped dynamically ([PlannedField#DYNAMIC]), each name
///   below it a field of its own as it first arrives, typed by its value, searched as `<field>.<name>` (decided by
///   the user, 2026-12-02, replacing a `flattened` field, which Stroom doesn't list). A Lucene index has no dynamic
///   mapping, and Elasticsearch refuses a dynamic object in an index of `subobjects: false`, so there it is left
///   out and said.
///
/// A plan holds at most [#MAX_FIELDS] named fields of nested Data (a nested Data whose names would pass it is
/// mapped dynamically instead) and [#MAX_DYNAMIC] dynamic objects; the rest are left out and said.
public final class NestedData {

    /// The key of the summary of Events ([stroom.ai.impl.tools.streams.StreamSummaries]) holding the outermost
    /// nested Data, by path: `{share, names, keys: {relative path: share}}`.
    public static final String SUMMARY_KEY = "nested_data";
    /// The most names of a nested Data planned as fields of their own.
    public static final int MAX_NAMED = 10;
    /// The most named fields of nested Data a plan holds.
    public static final int MAX_FIELDS = 30;
    /// The most objects of nested Data mapped dynamically a plan holds: each brings a dynamic template and as many
    /// fields as its names, all within the index's field limit (`index.mapping.total_fields.limit`, 1,000 by
    /// default), past which new names go unindexed.
    public static final int MAX_DYNAMIC = 10;
    /// The most keys of a nested Data a summary keeps (the most common).
    public static final int MAX_KEYS_KEPT = 50;
    /// The key a dynamic field's object holds a list's single values under (they have no name of their own).
    public static final String VALUE_KEY = "value";

    private static final Pattern POSITIONAL = Pattern.compile("[0-9]+");
    private static final Pattern PREDICATE = Pattern.compile("\\[.*$", Pattern.DOTALL);
    private static final Pattern NAME_PREDICATE = Pattern.compile("^Data\\[@Name=(?:'((?:[^']|'')*)'|\"([^\"]*)\")]$");

    private NestedData() {
        // Static only.
    }

    /// @param name A Data element's Name.
    /// @return True if it is a position in a list (1, 2, ...), not a name.
    public static boolean positional(final String name) {
        return name != null && POSITIONAL.matcher(name).matches();
    }

    /// @param name A Data element's Name, or null.
    /// @return The step to it in a path: `Data[@Name='<name>']`, or `Data` for a position or no name (the items of
    /// a list pool).
    public static String step(final String name) {
        return name == null || name.isEmpty() || positional(name)
                ? "Data"
                : "Data[@Name=" + XPathText.literal(name) + "]";
    }

    /// @param step A path's step.
    /// @return The Name a Data step names, or null for any other step (or one naming no Name).
    public static String nameOf(final String step) {
        final Matcher matcher = NAME_PREDICATE.matcher(step);
        if (!matcher.matches()) {
            return null;
        }
        return matcher.group(1) != null
                ? matcher.group(1).replace("''", "'")
                : matcher.group(2);
    }

    /// @param step A path's step.
    /// @return True if it is a Data element's (with or without a predicate).
    public static boolean isData(final String step) {
        return "Data".equals(step) || step.startsWith("Data[");
    }

    /// @param step A path's step.
    /// @return The step as a path pools it: a Data step naming a position loses its predicate.
    public static String pooled(final String step) {
        final String name = nameOf(step);
        return name != null && positional(name)
                ? "Data"
                : step;
    }

    /// @param path A path.
    /// @return How many of its steps are Data elements (`/@Value` and other attributes aside).
    public static int dataDepth(final String path) {
        return (int) FieldPlans.steps(path).stream().filter(NestedData::isData).count();
    }

    /// @param path A path.
    /// @return True if it is a nested Data's own path ([#SUMMARY_KEY]'s): it ends at a Data step naming a Name.
    public static boolean isNestedDataPath(final String path) {
        final List<String> steps = FieldPlans.steps(path);
        return !steps.isEmpty() && nameOf(steps.getLast()) != null;
    }

    /// @param summary A summary of Events, holding [#SUMMARY_KEY].
    /// @return The nested Data it holds, most common first.
    public static List<Held> held(final Map<String, Object> summary) {
        final List<Held> out = new ArrayList<>();
        if (summary == null || !(summary.get(SUMMARY_KEY) instanceof final Map<?, ?> byPath)) {
            return out;
        }
        byPath.forEach((path, given) -> {
            if (given instanceof final Map<?, ?> one) {
                final Map<String, Double> keys = new LinkedHashMap<>();
                if (one.get("keys") instanceof final Map<?, ?> shares) {
                    shares.forEach((key, share) -> keys.put(String.valueOf(key), number(share)));
                }
                final int names = one.get("names") instanceof final Number n
                        ? n.intValue()
                        : keys.size();
                out.add(new Held(String.valueOf(path), number(one.get("share")), names, keys));
            }
        });
        out.sort(Comparator.comparingDouble(Held::share).reversed());
        return out;
    }

    /// Plans the nested Data the sample's Events hold.
    ///
    /// @param held       The nested Data ([#held(Map)]).
    /// @param backend    The plan's backend ([FieldPlan#LUCENE] or [FieldPlan#ELASTICSEARCH]).
    /// @param naming     How the plan names its fields.
    /// @param subobjects The Elasticsearch index's subobjects setting (false holds no object of any kind).
    /// @param taken      The names of the fields planned already.
    /// @param read       True for a nested Data a planned field reads already (it is left as it is).
    /// @return The fields, and a note on each nested Data.
    public static Planned plan(final List<Held> held,
                               final String backend,
                               final Naming naming,
                               final boolean subobjects,
                               final Set<String> taken,
                               final Predicate<String> read) {
        final List<PlannedField> fields = new ArrayList<>();
        final List<String> notes = new ArrayList<>();
        final Set<String> names = new HashSet<>(taken);
        final boolean dynamicMapping = FieldPlan.ELASTICSEARCH.equals(backend) && subobjects;
        int dynamic = 0;
        for (final Held one : held) {
            if (one.keys().isEmpty() || read.test(one.path())) {
                continue;
            }
            final boolean variable = one.variable();
            final int room = MAX_FIELDS - (fields.size() - dynamic);
            if (!variable && one.keys().size() <= room) {
                final List<PlannedField> named = named(one, naming, names);
                if (named != null) {
                    fields.addAll(named);
                    named.forEach(field -> names.add(field.name()));
                    notes.add(ToolText.list(named.stream().map(PlannedField::name).toList()) + " <- " + one.path()
                              + ": its names are the same in each event; a list's items pool, each field several "
                              + "values");
                    continue;
                }
            }
            final String why = variable
                    ? "its " + one.names() + " names vary between events"
                    : one.keys().size() > room
                            ? "the plan's named fields of nested Data are capped at " + MAX_FIELDS
                            : "no name of its own was free";
            if (dynamicMapping && dynamic < MAX_DYNAMIC) {
                final String name = free(naming, one, List.of(), names);
                if (name != null) {
                    fields.add(PlannedField.of(name, PlannedField.DYNAMIC, one.path()));
                    names.add(name);
                    dynamic++;
                    notes.add(name + " <- " + one.path() + ": " + why + ", so one object mapped dynamically holds "
                              + "them: each name a field of its own as it first arrives (a number long or float, a "
                              + "date date, else keyword), searched as " + name + ".<name>; Stroom lists them after a "
                              + "field refresh. A value its name's type can't take, or a name past the index's "
                              + "field limit, is left unindexed (kept in _source), not the document refused");
                    continue;
                }
            }
            notes.add("left out: " + one.path() + " (" + why + whyNotDynamic(backend, subobjects, dynamic)
                      + "): give a named field (extra_fields) for any the user wants, e.g. " + one.path() + "/"
                      + one.keys().keySet().iterator().next() + "/@Value");
        }
        return new Planned(fields, notes);
    }

    // Why a nested Data whose names vary wasn't mapped dynamically, after why it wasn't named: nothing more where
    // no name of its own was free.
    private static String whyNotDynamic(final String backend, final boolean subobjects, final int dynamic) {
        if (!FieldPlan.ELASTICSEARCH.equals(backend)) {
            return "; a Lucene index has no dynamic mapping";
        }
        if (!subobjects) {
            return "; an index of subobjects: false holds no object to map them dynamically";
        }
        return dynamic >= MAX_DYNAMIC
                ? "; the plan's objects mapped dynamically are capped at " + MAX_DYNAMIC
                : "";
    }

    // A field per key, or null where a name is taken (or can't be made).
    private static List<PlannedField> named(final Held one, final Naming naming, final Set<String> names) {
        final List<PlannedField> out = new ArrayList<>();
        final Set<String> made = new HashSet<>(names);
        for (final String key : one.keys().keySet()) {
            final String name = free(naming, one, keyNames(key), made);
            if (name == null) {
                return null;
            }
            made.add(name);
            out.add(PlannedField.of(name, "keyword", one.path() + "/" + key + "/@Value"));
        }
        return out;
    }

    // A name for a nested Data's key: its side (Before or After) if any, its Name and the key's names, else with the
    // element holding it; null if neither is free.
    private static String free(final Naming naming,
                               final Held one,
                               final List<String> key,
                               final Set<String> names) {
        final List<String> steps = FieldPlans.steps(one.path());
        final String outer = nameOf(steps.getLast());
        final String side = steps.stream()
                .filter(step -> "Before".equals(step) || "After".equals(step))
                .reduce((first, second) -> second)
                .orElse(null);
        final String element = steps.size() > 1
                ? PREDICATE.matcher(steps.get(steps.size() - 2)).replaceAll("")
                : null;
        for (final boolean withElement : List.of(false, true)) {
            final List<String> parts = new ArrayList<>();
            if (side != null) {
                parts.add(side);
            }
            if (withElement && element != null) {
                parts.add(element);
            }
            parts.add(outer);
            parts.addAll(key);
            final String name = naming.name(parts);
            if (name != null && clashFree(name, names)) {
                return name;
            }
        }
        return null;
    }

    // Neither taken, nor an object holding one taken, nor below one: Elasticsearch can hold it beside them.
    private static boolean clashFree(final String name, final Set<String> names) {
        return names.stream().noneMatch(n -> n.equals(name) || n.startsWith(name + ".") || name.startsWith(n + "."));
    }

    // The names a key's steps name, its positions left out.
    private static List<String> keyNames(final String key) {
        return FieldPlans.steps(key).stream()
                .map(NestedData::nameOf)
                .filter(Objects::nonNull)
                .toList();
    }

    private static double number(final Object value) {
        return value instanceof final Number n
                ? n.doubleValue()
                : 0.0;
    }


    // --------------------------------------------------------------------------------


    /// A nested Data the sample's Events hold.
    ///
    /// @param path  Its path, ending at its own Data step, e.g.
    ///              `EventDetail/Update/After/User/Data[@Name='StrongAuthenticationMethod']`.
    /// @param share The % of events holding it.
    /// @param names How many keys it holds in all.
    /// @param keys  The path from it of each Data holding a value (positions pooled), e.g.
    ///              `Data/Data[@Name='MethodType']`, with the % of events holding one; the most common, at most
    ///              [#MAX_KEYS_KEPT].
    public record Held(String path, double share, int names, Map<String, Double> keys) {

        /// @return True if its names vary between events: more than [#MAX_NAMED], fewer than half of them in
        /// (nearly) every event holding it, a list mixing single values and named ones, or two keys giving the same
        /// names (a key of an object and of a list's item alike).
        public boolean variable() {
            if (names > MAX_NAMED || keys.size() < names) {
                return true;
            }
            final List<List<String>> named = keys.keySet().stream().map(NestedData::keyNames).toList();
            if (named.stream().anyMatch(List::isEmpty) && named.size() > 1) {
                return true;
            }
            if (new HashSet<>(named).size() < named.size()) {
                return true;
            }
            // In (nearly) every event holding it: 90% of them, as a large sample's odd event lacks one.
            final long common = keys.values().stream().filter(share -> share * 10 >= this.share * 9).count();
            return common * 2 < keys.size();
        }
    }

    /// The fields planned for the nested Data, and a note on each.
    ///
    /// @param fields The fields.
    /// @param notes  What was planned for each nested Data, or left out and why.
    public record Planned(List<PlannedField> fields, List<String> notes) {

    }

    /// How a plan names a field from its parts, e.g. [After, StrongAuthenticationMethod, MethodType]: ECS-style
    /// `after.strong_authentication_method.method_type`, PascalCase `AfterStrongAuthenticationMethodMethodType`.
    ///
    /// @param style     One of [ExampleNames#STYLE_NAMES].
    /// @param dotted    True to join the parts with dots.
    /// @param namespace A namespace the names go under (ECS: the source's own), or null.
    public record Naming(String style, boolean dotted, String namespace) {

        /// @param parts The name's parts.
        /// @return The name, or null if a part has no word in it.
        public String name(final List<String> parts) {
            final String name = ExampleNames.styled(parts, style, dotted);
            if (name == null) {
                return null;
            }
            return namespace == null
                    ? name
                    : namespace + "." + name;
        }
    }
}
