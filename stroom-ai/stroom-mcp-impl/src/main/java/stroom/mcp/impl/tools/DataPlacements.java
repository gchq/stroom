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
import stroom.ai.impl.tools.validation.EventSchema;

import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// The fields a draft carries as Data, beside the schema elements that could hold them instead: EventSource's, and
/// each rule's action element's. The agent places each where one means it, keeping Data only for those with none
/// (asked for by the user: seen in testing, Netskope's Network/Connect events carried a city, a latitude and
/// longitude, a rule name, a URL, an HTTP method and a status code as Data, though the schema has elements for each,
/// and the agent mapped them once the user asked). Generic: the schema's own element names, no list of field names.
///
/// Every field a rule keeps as Data is offered: its Data entries and its compact `data` list (decided by the user,
/// 2026-12-14: the compact list was never read, so a flat source's fields were next to never offered). The
/// catch-all and other rules writing Unknown are left out (nothing to place there), and rules with the same Data
/// and action element are one entry, each action element's elements listed once.
final class DataPlacements {

    /// The key of the elements of each action element, by the element.
    static final String ACTION_ELEMENTS = "action_elements";
    /// The key of the rules of an entry, and of the entries.
    static final String RULES = "rules";

    // How deep below EventSource or an action element the elements are listed.
    private static final int DEPTH = 4;
    // The most elements listed under one root.
    private static final int MAX_ELEMENTS = 80;
    private static final String DATA = "Data";
    private static final String EVENT_DETAIL = "EventDetail/";
    private static final String ACTION = "action";
    private static final String UNKNOWN = "Unknown";

    private DataPlacements() {
        // Static only.
    }

    /// @param mapping A drafted mapping: `common` and `events`, each entry a `path`, a Data entry's `data_name`,
    ///                and a rule's compact `data` list ([stroom.ai.impl.tools.generation.MappingCompaction]).
    /// @param schema  The event-logging schema the mapping is for.
    /// @return `event_source` (EventSource's elements, below it), `action_elements` (each rule's action element's
    /// elements, by the element) and `rules` (an entry per Data and action element: `rules`, the rules' names,
    /// `action` and `data`, the fields kept as Data); empty when nothing is carried as Data.
    static Map<String, Object> of(final Map<String, Object> mapping, final EventSchema schema) {
        final Map<List<Object>, Map<String, Object>> entries = new LinkedHashMap<>();
        final List<String> commonData = dataNames(JsonValues.maps(mapping.get("common")));
        if (!commonData.isEmpty()) {
            entry(entries, "common", commonData, null);
        }
        final Map<String, Object> elements = new LinkedHashMap<>();
        for (final Map<String, Object> rule : JsonValues.maps(mapping.get("events"))) {
            final List<Map<String, Object>> fields = JsonValues.maps(rule.get("fields"));
            final String action = action(fields, schema);
            if (Boolean.TRUE.equals(rule.get("catch_all")) || UNKNOWN.equals(action)) {
                continue;
            }
            final Set<String> data = new LinkedHashSet<>(dataNames(fields));
            data.addAll(JsonValues.strings(rule.get("data")));
            if (!data.isEmpty()) {
                entry(entries, String.valueOf(rule.get("name")), List.copyOf(data), action);
                if (action != null) {
                    elements.computeIfAbsent(action, ignored -> elements(schema, EVENT_DETAIL + action));
                }
            }
        }
        if (entries.isEmpty()) {
            return Map.of();
        }
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("event_source", elements(schema, "EventSource"));
        out.put(ACTION_ELEMENTS, elements);
        out.put(RULES, List.copyOf(entries.values()));
        return out;
    }

    // A rule's Data added to the entry of its Data and action element.
    @SuppressWarnings("unchecked")
    private static void entry(final Map<List<Object>, Map<String, Object>> entries,
                              final String name,
                              final List<String> data,
                              final String action) {
        final List<Object> key = Arrays.asList(data, action);
        final Map<String, Object> entry = entries.computeIfAbsent(key, ignored -> {
            final Map<String, Object> made = new LinkedHashMap<>();
            made.put(RULES, new ArrayList<String>());
            if (action != null) {
                made.put(ACTION, action);
            }
            made.put("data", data);
            return made;
        });
        ((List<String>) entry.get(RULES)).add(name);
    }

    // The names of the Data entries among a rule's fields.
    private static List<String> dataNames(final List<Map<String, Object>> fields) {
        final Set<String> names = new LinkedHashSet<>();
        for (final Map<String, Object> field : fields) {
            final String path = String.valueOf(field.get("path"));
            if ((path.equals(DATA) || path.endsWith("/" + DATA)) && field.get("data_name") != null) {
                names.add(String.valueOf(field.get("data_name")));
            }
        }
        return new ArrayList<>(names);
    }

    // The action element a rule's fields write (EventDetail/Network/... gives Network), or null: an element of
    // EventDetail with elements of its own, not a leaf such as TypeId or Description, which every rule writes first.
    private static String action(final List<Map<String, Object>> fields, final EventSchema schema) {
        for (final Map<String, Object> field : fields) {
            final String path = String.valueOf(field.get("path"));
            if (path.startsWith(EVENT_DETAIL)) {
                final String rest = path.substring(EVENT_DETAIL.length());
                final int slash = rest.indexOf('/');
                final String element = slash < 0
                        ? rest
                        : rest.substring(0, slash);
                if (isAction(schema, element)) {
                    return element;
                }
            }
        }
        return null;
    }

    private static boolean isAction(final EventSchema schema, final String element) {
        try {
            return !schema.isLeaf(schema.resolve(EVENT_DETAIL + element).getLast().decl());
        } catch (final IllegalArgumentException e) {
            return false;
        }
    }

    // The leaf elements below a path, as paths relative to it (Device/Location/City), Data aside; none when the
    // schema has no such path. The objects' own leaves come first, then what decorates them (decided
    // 2026-12-15; seen in Haiku eval case 141: View's first 80 were Association's classification, groups,
    // permissions, tags and the objects it holds, so Folder, File and Email never showed).
    private static List<String> elements(final EventSchema schema, final String path) {
        final Leaves leaves = new Leaves();
        try {
            final List<EventSchema.Child> chain = schema.resolve(path);
            walk(schema, chain.getLast().decl(), "", 1, false, false, leaves);
        } catch (final IllegalArgumentException e) {
            // Not an element of this schema: nothing to offer.
        }
        final List<String> out = new ArrayList<>(leaves.own);
        out.addAll(leaves.decoration);
        return out.subList(0, Math.min(MAX_ELEMENTS, out.size()));
    }

    // Puts the leaves below a declaration in the leaves' own or decoration list. From the schema alone: an
    // object's own are its leaves (Id, Name, Path, Subject...); what its elements holding elements hold
    // (Classification, Groups, Permissions, Tags, an Email's From, the objects an Association holds) decorates it.
    // Elements above the objects (Move's Source and Destination, Outcome) are the action's own.
    private static void walk(final EventSchema schema,
                             final Element decl,
                             final String prefix,
                             final int depth,
                             final boolean inObject,
                             final boolean decoration,
                             final Leaves leaves) {
        for (final EventSchema.Child child : schema.children(decl)) {
            if (leaves.full()) {
                return;
            }
            if (DATA.equals(child.name())) {
                continue;
            }
            final String path = prefix + child.name();
            if (schema.isLeaf(child.decl())) {
                leaves.add(path, decoration);
            } else if (depth < DEPTH) {
                walk(schema, child.decl(), path + "/", depth + 1, inObject || schema.isObject(child.decl()),
                        decoration || inObject, leaves);
            }
        }
    }

    // The leaves found: the objects' own, and what decorates them, each up to the most listed.
    private static final class Leaves {

        private final List<String> own = new ArrayList<>();
        private final List<String> decoration = new ArrayList<>();

        private void add(final String path, final boolean decorating) {
            final List<String> list = decorating
                    ? decoration
                    : own;
            if (list.size() < MAX_ELEMENTS) {
                list.add(path);
            }
        }

        private boolean full() {
            return own.size() >= MAX_ELEMENTS;
        }
    }
}
