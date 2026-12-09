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
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/// The Names of Data elements (decided by the user 2026-12-01): a Data is named by the item it holds
/// (`TargetUserName`), never by the path or selector its value is read by (`EventData/Data[@Name='TargetUserName']`,
/// `EventData/Data/@Name`). A data_name that reads like one (holding `/`, `@`, `[`, `(` or `*`) is refused, with the
/// item's name offered.
///
/// A Name has no leading underscore (decided by the user 2026-12-02): Stroom's Elasticsearch indexing drops any key
/// starting with `_` (`ElasticIndexingFilter`), so a Data named so would never reach an index. Its leading underscores
/// are dropped (`_type` is `type`), a name of underscores only is [#UNNAMED], and one that dropping makes another
/// name of the same element is numbered (`_2`, `_3`, ...) after the name already so named ([#inElement(List, int)]),
/// the same in the generated XSLT and in the tools' own view.
public final class DataNames {

    /// The Name of a Data whose source's name is underscores only.
    public static final String UNNAMED = "unnamed";
    /// The XPath expression dropping a name's leading underscores (`$name` the name), [#UNNAMED] for underscores
    /// only, as [#dataName(String)].
    public static final String DROPPED_XPATH = "(replace($name, '^_+', '')[.], '" + UNNAMED + "')[1]";

    // The characters of a selector, never of a Data's Name.
    private static final Pattern SELECTOR = Pattern.compile("[/@\\[(*]");
    // A step's predicate on an attribute's value: the item's name, where it keys its siblings.
    private static final Pattern KEYED = Pattern.compile("\\[\\s*@(?:(?:[\\w.-]+|\\*):)?[\\w.-]+\\s*=\\s*"
                                                         + "(['\"])(.*?)\\1\\s*]");
    // A run of the characters a Data's Name the tools write never holds: a selector's, and the closing bracket and
    // parenthesis paired with its opening ones.
    private static final Pattern NOT_NAME = Pattern.compile("[/@\\[\\]()*]+");
    // A run of them with the quotes beside it: a bracketed key's (`['`, `']`, `["`, `"]`) go with its brackets; an
    // apostrophe inside a word (`Author's ID`) stays.
    private static final Pattern NOT_NAME_RUN = Pattern.compile("['\"]*[/@\\[\\]()*]+['\"]*");
    private static final Pattern LEADING_UNDERSCORES = Pattern.compile("^_+");
    // The most renamed Data Names a note shows, and how deep a mapping's JSON is searched for them.
    private static final int MAX_RENAMED_SHOWN = 10;
    private static final int MAX_NOTE_DEPTH = 32;
    // The most rounds of telling names apart.
    private static final int MAX_ROUNDS = 8;

    private DataNames() {
        // Static only.
    }

    /// @param name A Data's Name as its source spells it, or null.
    /// @return It without its leading underscores; [#UNNAMED] for underscores only; null for null.
    public static String dataName(final String name) {
        if (name == null || !name.startsWith("_")) {
            return name;
        }
        final String dropped = LEADING_UNDERSCORES.matcher(name).replaceFirst("");
        return dropped.isEmpty()
                ? UNNAMED
                : dropped;
    }

    /// The one route a source's spelling of an item (a key of JSON, a path's step) takes into a Data's Name the tools
    /// write (decided by the user 2026-12-09, seen in an Azure Log Analytics feed's OData keys, `@odata.id`, drafted as
    /// Names the mapping's own validation refused): each run of the characters a selector holds (`/ @ [ ] ( ) *`) an
    /// underscore, with any quote beside it (a bracketed key's: `headers['host']` is `headers_host`), underscores then
    /// trimmed from the ends (`@odata.id` is `odata.id`, `Target@odata.type` `Target_odata.type`, `c[0]` `c_0`); an
    /// apostrophe inside a word stays (`Author's ID`). A spelling holding none of them is kept as it is, its own
    /// underscores included. Its result never reads like a selector ([#selectorLike(String)]).
    ///
    /// @param spelling A key or step as its source spells it, or null.
    /// @return It as a Name holds it; null for null; empty where it holds nothing else.
    public static String plainName(final String spelling) {
        if (spelling == null || !NOT_NAME.matcher(spelling).find()) {
            return spelling;
        }
        return ToolText.strip(NOT_NAME_RUN.matcher(spelling).replaceAll("_"), "_");
    }

    /// The Names of the Data of one JSON object's keys (an item of a list, its keys spelt from the item as
    /// [JsonFieldNames] spells them): each named as a key of JSON is below the field holding it
    /// ([#itemName(String, DataNaming)]: its path's keys joined, each through [#plainName(String)], leading
    /// underscores dropped), so `['@odata.id']` is `odata.id` and `user.name` `user_name`; names made alike by that
    /// numbered (`_2`, `_3`, ...) after the one a key already spells so, as [#inElement(List, int)] numbers them.
    ///
    /// @param keys The object's keys, as spelt from the object.
    /// @param join How a path's keys are joined into one Name; underscores for null.
    /// @return Each key's Data's Name.
    public static Map<String, String> objectKeyNames(final Collection<String> keys, final DataNameJoin join) {
        final DataNameJoin joined = Objects.requireNonNullElse(join, DataNameJoin.UNDERSCORE);
        final List<String> distinct = new ArrayList<>(new LinkedHashSet<>(keys));
        final Map<String, String> named = new LinkedHashMap<>();
        final Map<String, String> spelt = new LinkedHashMap<>();
        for (final String key : distinct) {
            final List<String> path = JsonFieldNames.keys(key);
            named.put(key, keysName(path, true, joined));
            // A key alone as its source spells it (`x.y` of `['x.y']`); a path of keys as the field spells it, a
            // Name of a path never its spelling.
            spelt.put(key, path.size() == 1
                    ? path.getFirst()
                    : key);
        }
        return apartByNumber(distinct, named, spelt);
    }

    /// The Name of one of the Data of an element, its leading underscores dropped ([#dataName(String)]): a name
    /// without one kept as it is; a name dropping makes one the element already has (`_id` beside `id`), or one an
    /// earlier name dropped to, numbered from 2 (`id_2`), the same source name always the same.
    ///
    /// @param names The Data's names in the element as their sources spell them, in order.
    /// @param at    The position of the one named.
    /// @return Its Name.
    public static String inElement(final List<String> names, final int at) {
        return numbered(names, names.stream().map(DataNames::dataName).toList(), at);
    }

    // The Name at a position: the dropped name, numbered after the names already so (an unchanged one, then the
    // earlier changed ones in order, each distinct source name counted once).
    private static String numbered(final List<String> given, final List<String> dropped, final int at) {
        final String name = given.get(at);
        final String own = dropped.get(at);
        if (Objects.equals(own, name)) {
            return name;
        }
        int clashes = given.contains(own)
                ? 1
                : 0;
        final Set<String> earlier = new LinkedHashSet<>();
        for (int i = 0; i < at; i++) {
            if (!Objects.equals(given.get(i), dropped.get(i)) && !Objects.equals(given.get(i), name)
                && Objects.equals(dropped.get(i), own)) {
                earlier.add(given.get(i));
            }
        }
        clashes += earlier.size();
        return clashes == 0
                ? own
                : own + "_" + (clashes + 1);
    }

    /// The Name of a field's Data, as every route writing a field as Data names it (decided by the user
    /// 2026-12-06): a key of JSON by its path below the field holding the JSON (from the record's top for the JSON
    /// input's own fields), its keys joined by underscores: `event.user.name`, `event` holding JSON, is `user_name`,
    /// `event.elapsedMs` is `elapsedMs`, a JSON record's `user.name` is `user_name`. Each key goes through
    /// [#plainName(String)]: kept as spelt (`['log.level']` is `log.level`), its selector characters
    /// (`/ @ [ ] ( ) *`) underscores (`['@odata.id']` is `odata.id`). Leading underscores are dropped
    /// ([#dataName(String)]: `event._timestamp` is `timestamp`). Any other field is named as [#itemName(String)]
    /// names it.
    ///
    /// @param field  A field, as the mapping reads it.
    /// @param naming What the mapping's fields are.
    /// @return Its Data's Name.
    public static String itemName(final String field, final DataNaming naming) {
        final List<String> keys = naming.keysBelowHolder(field);
        return keys == null
                ? itemName(field)
                : keysName(keys, true, naming.join());
    }

    /// The Name a key of JSON falls back to where another Data of its element would be named alike (decided by the
    /// user 2026-12-06): its whole path from the record's top, the holding field's name included, its keys joined by
    /// underscores (`event.user.name` is `event_user_name`). Any other field is named as [#itemName(String)] names
    /// it.
    ///
    /// @param field  A field, as the mapping reads it.
    /// @param naming What the mapping's fields are.
    /// @return Its Data's Name, told apart.
    public static String fullName(final String field, final DataNaming naming) {
        final List<String> keys = naming.keys(field);
        return keys == null
                ? itemName(field)
                : keysName(keys, true, naming.join());
    }

    /// The Names of fields' Data written in one element ([#itemName(String, DataNaming)]): two keys of JSON named
    /// alike, or one named as another field is, each take their whole path ([#fullName(String, DataNaming)]); any
    /// other field named as [#itemNames(Collection)] names it; names still alike because dropping leading underscores
    /// made them so numbered (`id_2`), as [#inElement(List, int)] numbers them.
    ///
    /// @param fields The fields, as the mapping reads them.
    /// @param naming What the mapping's fields are.
    /// @return Each field's Data's Name.
    public static Map<String, String> itemNames(final Collection<String> fields, final DataNaming naming) {
        final List<String> distinct = new ArrayList<>(new LinkedHashSet<>(fields));
        final List<String> others = distinct.stream().filter(field -> naming.keysBelowHolder(field) == null).toList();
        final Map<String, String> otherNames = itemNames(others);
        final Map<String, String> named = new LinkedHashMap<>();
        for (final String field : distinct) {
            named.put(field, otherNames.containsKey(field)
                    ? otherNames.get(field)
                    : itemName(field, naming));
        }
        final Map<String, Long> counts = named.values().stream()
                .collect(Collectors.groupingBy(name -> name, Collectors.counting()));
        final Map<String, String> told = new LinkedHashMap<>();
        final Map<String, String> raw = new LinkedHashMap<>();
        for (final String field : distinct) {
            if (otherNames.containsKey(field)) {
                told.put(field, named.get(field));
                raw.put(field, Objects.requireNonNullElse(rawItemName(field), named.get(field)));
            } else if (counts.get(named.get(field)) > 1) {
                told.put(field, fullName(field, naming));
                raw.put(field, keysName(naming.keys(field), false, naming.join()));
            } else {
                told.put(field, named.get(field));
                raw.put(field, keysName(naming.keysBelowHolder(field), false, naming.join()));
            }
        }
        return apartByNumber(distinct, told, raw);
    }

    /// The Names of a rule's `data` list's Data, written in its action element beside the rule's own Data entries
    /// ([#itemNames(Collection, DataNaming)]): a key of JSON named as an entry already names another field's Data
    /// of that element takes its whole path ([#fullName(String, DataNaming)]) instead; the entry, given its name, keeps
    /// it.
    ///
    /// @param data    The data list's fields.
    /// @param naming  What the mapping's fields are.
    /// @param written The Names of the Data of the action element the rule's entries write already (with no
    ///                data_parent), each with the field it reads (null for none: a value, an xpath).
    /// @return Each field's Data's Name.
    public static Map<String, String> dataListNames(final List<String> data,
                                                    final DataNaming naming,
                                                    final Map<String, String> written) {
        final Map<String, String> names = new LinkedHashMap<>(itemNames(data, naming));
        names.replaceAll((field, name) -> written.containsKey(name) && !Objects.equals(written.get(name), field)
                                          && naming.keysBelowHolder(field) != null
                ? fullName(field, naming)
                : name);
        return names;
    }

    /// Tells apart the Data of each event of a drafted mapping that would be named alike (decided by the user
    /// 2026-12-06): where two Data entries of one element (the same path and data_parent, a rule's with the common
    /// entries') name two fields alike, each named as [#itemName(String, DataNaming)] names its field, a key of JSON,
    /// takes its whole path ([#fullName(String, DataNaming)]). A Data whose name was given otherwise keeps it.
    ///
    /// @param mapping A drafted mapping, as JSON (changed in place).
    public static void apartInEvents(final Map<String, Object> mapping) {
        final DataNaming naming = DataNaming.of(mapping);
        final List<Map<String, Object>> common = entries(mapping.get("common"));
        if (!(mapping.get("events") instanceof final List<?> rules)) {
            return;
        }
        for (final Object rule : rules) {
            if (rule instanceof final Map<?, ?> map) {
                final List<Map<String, Object>> entries = new ArrayList<>(common);
                entries.addAll(entries(map.get("fields")));
                apart(entries, naming);
            }
        }
    }

    // The Data entries of one event named alike from two fields told apart by their whole paths.
    private static void apart(final List<Map<String, Object>> entries, final DataNaming naming) {
        final Map<List<Object>, Map<String, Set<String>>> byElement = new LinkedHashMap<>();
        for (final Map<String, Object> entry : entries) {
            if (entry.get("data_name") instanceof final String name && entry.get("field") instanceof final String field
                && entry.get("path") instanceof final String path) {
                byElement.computeIfAbsent(Arrays.asList(ToolText.strip(path, "/"), entry.get("data_parent")),
                                ignored -> new LinkedHashMap<>())
                        .computeIfAbsent(name, ignored -> new LinkedHashSet<>())
                        .add(field);
            }
        }
        for (final Map<String, Object> entry : entries) {
            if (entry.get("data_name") instanceof final String name && entry.get("field") instanceof final String field
                && entry.get("path") instanceof final String path
                && byElement.get(Arrays.asList(ToolText.strip(path, "/"), entry.get("data_parent")))
                           .get(name).size() > 1
                && naming.keysBelowHolder(field) != null && name.equals(itemName(field, naming))) {
                entry.put("data_name", fullName(field, naming));
            }
        }
    }

    // The entries of a fields list that are maps.
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> entries(final Object fields) {
        if (!(fields instanceof final List<?> list)) {
            return List.of();
        }
        return list.stream()
                .filter(Map.class::isInstance)
                .map(entry -> (Map<String, Object>) entry)
                .toList();
    }

    // A key of JSON's name of its keys: a key alone, or several joined as the mapping joins them (underscores, unless
    // its data_name_join says otherwise), each through plainName. With leading underscores dropped, or (a key alone)
    // as spelt.
    private static String keysName(final List<String> keys, final boolean dropped, final DataNameJoin join) {
        if (keys.size() == 1) {
            final String key = keys.getFirst();
            if (!dropped) {
                return key;
            }
            final String name = dataName(plainName(key));
            return name.isEmpty()
                    ? UNNAMED
                    : name;
        }
        final String joined = join.join(keys.stream()
                .map(DataNames::plainName)
                .filter(key -> !key.isEmpty())
                .toList());
        if (!dropped) {
            return joined;
        }
        final String name = dataName(joined);
        return name.isEmpty()
                ? UNNAMED
                : name;
    }

    /// The note saying which Data Names a mapping (as JSON: a draft's, or one sent to be built) writes without the
    /// leading underscores its sources spell them with ([#dataName(String)]): a `data_name` or `data_parent` given
    /// so, a Data named by a field whose item is so spelt, and a pairs key so spelt. Names a loop writes from the
    /// records (a Data per pair or per property, an old/new list's nested Data) drop theirs as they are written.
    ///
    /// @param mapping A mapping, as JSON.
    /// @return The note, or null where no name is changed.
    public static String renamedNote(final Object mapping) {
        final Map<String, String> renamed = new LinkedHashMap<>();
        renamed(mapping, renamed, 0, mapping instanceof final Map<?, ?> map
                ? DataNaming.of(stringKeyed(map))
                : DataNaming.NONE);
        if (renamed.isEmpty()) {
            return null;
        }
        final List<String> shown = renamed.entrySet().stream()
                .limit(MAX_RENAMED_SHOWN)
                .map(entry -> ToolText.repr(entry.getKey()) + " -> " + ToolText.repr(entry.getValue()))
                .toList();
        return "Data Names are written without leading underscores, as Stroom's Elasticsearch indexing drops any key "
               + "starting with _: " + String.join(", ", shown) + (renamed.size() > shown.size()
                ? " and " + (renamed.size() - shown.size()) + " more"
                : "") + " (a name of underscores only is '" + UNNAMED + "'; one made the same as another Data's of "
               + "its element is numbered _2, _3). Search and map them by the new names.";
    }

    private static void renamed(final Object json,
                                final Map<String, String> out,
                                final int depth,
                                final DataNaming naming) {
        if (depth > MAX_NOTE_DEPTH) {
            return;
        }
        if (json instanceof final Map<?, ?> map) {
            if (map.get("data_name") instanceof final String name && !name.isEmpty()) {
                if (name.startsWith("_")) {
                    out.putIfAbsent(name, dataName(name));
                } else if (map.get("field") instanceof final String field) {
                    final List<String> keys = naming.keysBelowHolder(field);
                    final String raw = keys == null
                            ? rawItemName(field)
                            : keysName(keys, false, naming.join());
                    if (raw != null && raw.startsWith("_") && name.equals(dataName(raw))) {
                        out.putIfAbsent(raw, name);
                    }
                }
            }
            if (map.get("data_parent") instanceof final String parent) {
                for (final String name : parent.split("/", -1)) {
                    if (name.startsWith("_")) {
                        out.putIfAbsent(name, dataName(name));
                    }
                }
            }
            if (map.get("keys") instanceof final List<?> keys) {
                keys.stream()
                        .filter(String.class::isInstance)
                        .map(key -> Pairs.pairKey((String) key))
                        .filter(key -> key != null && key.key().startsWith("_"))
                        .forEach(key -> out.putIfAbsent(key.written(), Pairs.occurrenceName(key.key(),
                                key.occurrence())));
            }
            map.values().forEach(value -> renamed(value, out, depth + 1, naming));
        } else if (json instanceof final List<?> list) {
            list.forEach(value -> renamed(value, out, depth + 1, naming));
        }
    }

    // A map's entries by their keys as text.
    private static Map<String, Object> stringKeyed(final Map<?, ?> map) {
        final Map<String, Object> out = new LinkedHashMap<>();
        map.forEach((key, value) -> out.put(String.valueOf(key), value));
        return out;
    }

    /// @param dataName A data_name.
    /// @return Whether it reads like a path or selector rather than a name.
    public static boolean selectorLike(final String dataName) {
        return dataName != null && SELECTOR.matcher(dataName).find();
    }

    /// @param path     The entry's path.
    /// @param dataName Its data_name.
    /// @param field    Its field, or null.
    /// @return Why the data_name is refused, with the name to give instead (one this check never refuses); null where
    /// it is a name, or the key its field names in brackets, `labels['app.kubernetes.io/name']`: a key's own
    /// spelling, not a selector, kept for a data_name given so (decided by the user 2026-12-02), though no tool
    /// writes one ([#plainName(String)]).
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
    /// field with no path itself; what no name holds left out, through [#plainName(String)] (a bracketed key,
    /// `['@odata.id']`, is `odata.id`).
    public static String itemName(final String field) {
        final String name = dataName(plainName(rawItemName(field)));
        // A name of no letters or digits at all (`Data[@Name='_']`) keeps a safe one.
        return name != null && name.isEmpty() && !field.isEmpty()
                ? UNNAMED
                : name;
    }

    // The item's name as its source spells it, leading underscores and all.
    private static String rawItemName(final String field) {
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
    /// before them (`Root/User` and `Root/Target/User`: `Root.User` and `Target.User`); where those don't, because
    /// dropping leading underscores named them alike (`_id` and `id`), numbered as [#inElement(List, int)] numbers
    /// them (`id_2`).
    public static Map<String, String> itemNames(final Collection<String> fields) {
        final List<String> distinct = new ArrayList<>(new LinkedHashSet<>(fields));
        final Map<String, Integer> depth = new HashMap<>();
        distinct.forEach(field -> depth.put(field, 1));
        Map<String, String> named = named(distinct, depth, true);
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
            named = named(distinct, depth, true);
        }
        return apartByNumber(distinct, named, named(distinct, depth, false));
    }

    // Names still alike, made so by dropping leading underscores, numbered: those whose source names them so keep
    // the name, the others numbered in order.
    private static Map<String, String> apartByNumber(final List<String> fields,
                                                     final Map<String, String> named,
                                                     final Map<String, String> raw) {
        final Map<String, List<String>> byName = new LinkedHashMap<>();
        named.forEach((field, name) -> byName.computeIfAbsent(name, ignored -> new ArrayList<>()).add(field));
        final Map<String, String> out = new LinkedHashMap<>();
        for (final String field : fields) {
            final List<String> same = byName.get(named.get(field));
            if (same.size() < 2) {
                out.put(field, named.get(field));
                continue;
            }
            out.put(field, numbered(same.stream().map(raw::get).toList(), same.stream().map(named::get).toList(),
                    same.indexOf(field)));
        }
        return out;
    }

    // Each field's name, of as many steps as its depth; its leading underscores dropped, or as spelt.
    private static Map<String, String> named(final List<String> fields,
                                             final Map<String, Integer> depth,
                                             final boolean dropped) {
        final Map<String, String> out = new LinkedHashMap<>();
        for (final String field : fields) {
            final List<String> steps = steps(field);
            final int take = depth.get(field);
            if (!selectorLike(field) || bracketedJson(field) || steps.size() <= 1 || take <= 1) {
                out.put(field, dropped
                        ? itemName(field)
                        : rawItemName(field));
                continue;
            }
            final List<String> names = new ArrayList<>();
            for (final String step : steps.subList(steps.size() - Math.min(take, steps.size()), steps.size())) {
                final String name = stepName(step, field);
                names.add(dropped
                        ? dataName(name)
                        : name);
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
