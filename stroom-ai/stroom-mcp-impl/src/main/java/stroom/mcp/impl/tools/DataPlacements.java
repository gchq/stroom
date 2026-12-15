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
import java.util.Collection;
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
/// and action element are one entry, each action element's elements listed once. The leaves every one of an action
/// element's object types holds by the same relative path are listed once, under a `*` step, and each object type then
/// lists only its own (decided by the user, 2026-12-15: View's 18 object types each listed the same base leaves, so
/// User, Object and Move's Destination fell past the most listed).
final class DataPlacements {

    /// The key of the elements of each action element, by the element.
    static final String ACTION_ELEMENTS = "action_elements";
    /// The key of the object types each `*` step stands for: by the root (an action element, or EventSource), then
    /// by the step's path.
    static final String OBJECT_TYPES = "object_types";
    /// The key of the note saying what a `*` step stands for.
    static final String EACH_OBJECT_KEY = "each_object";
    /// What a `*` step stands for.
    static final String EACH_OBJECT_NOTE = "A * step stands for each object type object_types lists for it: every "
                                           + "one holds the leaves listed below the * (write the type's name for the "
                                           + "*); the paths naming an object type are its own leaves.";
    // The key of EventSource's elements.
    private static final String EVENT_SOURCE_KEY = "event_source";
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
    private static final String EVENT_SOURCE = "EventSource";
    // The step standing for each of the object types a declaration holds, under which their shared leaves are listed.
    private static final String EACH_OBJECT = "*";

    private DataPlacements() {
        // Static only.
    }

    /// @param mapping A drafted mapping: `common` and `events`, each entry a `path`, a Data entry's `data_name`,
    ///                and a rule's compact `data` list ([stroom.ai.impl.tools.generation.MappingCompaction]).
    /// @param schema  The event-logging schema the mapping is for.
    /// @return `event_source` (EventSource's elements, below it), `action_elements` (each rule's action element's
    /// elements, by the element) and `rules` (an entry per Data and action element: `rules`, the rules' names,
    /// `action` and `data`, the fields kept as Data), with `object_types` (the object types each `*` step stands
    /// for, by the root and the step) and `each_object` (what a `*` step means) where a path has one; empty when
    /// nothing is carried as Data.
    static Map<String, Object> of(final Map<String, Object> mapping, final EventSchema schema) {
        final Map<List<Object>, Map<String, Object>> entries = new LinkedHashMap<>();
        final List<String> commonData = dataNames(JsonValues.maps(mapping.get("common")));
        if (!commonData.isEmpty()) {
            entry(entries, "common", commonData, null);
        }
        final Map<String, Object> elements = new LinkedHashMap<>();
        final Map<String, Object> objectTypes = new LinkedHashMap<>();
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
                if (action != null && !elements.containsKey(action)) {
                    final Listed listed = elements(schema, EVENT_DETAIL + action);
                    elements.put(action, listed.paths());
                    if (!listed.objectTypes().isEmpty()) {
                        objectTypes.put(action, listed.objectTypes());
                    }
                }
            }
        }
        if (entries.isEmpty()) {
            return Map.of();
        }
        final Map<String, Object> out = new LinkedHashMap<>();
        final Listed eventSource = elements(schema, EVENT_SOURCE);
        out.put(EVENT_SOURCE_KEY, eventSource.paths());
        out.put(ACTION_ELEMENTS, elements);
        if (!eventSource.objectTypes().isEmpty()) {
            objectTypes.put(EVENT_SOURCE, eventSource.objectTypes());
        }
        if (!objectTypes.isEmpty()) {
            out.put(OBJECT_TYPES, objectTypes);
            out.put(EACH_OBJECT_KEY, EACH_OBJECT_NOTE);
        }
        out.put(RULES, List.copyOf(entries.values()));
        return out;
    }

    /// @param placement A data placement, as [#of] gives it.
    /// @return It without EventSource's elements and their object types, the same for every event type: for a
    /// draft's page, which leaves them to the whole draft's placement.
    static Map<String, Object> withoutEventSource(final Map<String, Object> placement) {
        final Map<String, Object> out = new LinkedHashMap<>(placement);
        out.remove(EVENT_SOURCE_KEY);
        final Map<String, Object> objectTypes = new LinkedHashMap<>(JsonValues.mapOrEmpty(out.get(OBJECT_TYPES)));
        objectTypes.remove(EVENT_SOURCE);
        if (objectTypes.isEmpty()) {
            out.remove(OBJECT_TYPES);
            out.remove(EACH_OBJECT_KEY);
        } else if (out.containsKey(OBJECT_TYPES)) {
            out.put(OBJECT_TYPES, objectTypes);
        }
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
    private static Listed elements(final EventSchema schema, final String path) {
        final Leaves leaves = new Leaves();
        try {
            final List<EventSchema.Child> chain = schema.resolve(path);
            walk(schema, chain.getLast().decl(), "", 1, false, false, leaves);
        } catch (final IllegalArgumentException e) {
            // Not an element of this schema: nothing to offer.
        }
        final List<String> out = new ArrayList<>(leaves.own);
        out.addAll(leaves.decoration);
        final List<String> paths = List.copyOf(out.subList(0, Math.min(MAX_ELEMENTS, out.size())));
        // The object types of each * step listed, those cut by the most listed aside.
        final Map<String, List<String>> objectTypes = new LinkedHashMap<>();
        leaves.objectTypes.forEach((step, names) -> {
            if (paths.stream().anyMatch(listed -> listed.startsWith(step + "/"))) {
                objectTypes.put(step, names);
            }
        });
        return new Listed(paths, objectTypes);
    }

    // Puts the leaves below a declaration in the leaves' own or decoration list. From the schema alone: an
    // object's own are its leaves (Id, Name, Path, Subject...); what its elements holding elements hold
    // (Classification, Groups, Permissions, Tags, an Email's From, the objects an Association holds) decorates it.
    // Elements above the objects (Move's Source and Destination, Outcome) are the action's own. Where a declaration
    // holds several object types, the leaves every one of them holds by the same relative path (those of the base
    // type they share) are listed once, under a `*` step, where the first object type is; each object type then
    // lists only its own (decided by the user, 2026-12-15).
    private static void walk(final EventSchema schema,
                             final Element decl,
                             final String prefix,
                             final int depth,
                             final boolean inObject,
                             final boolean decoration,
                             final Leaves leaves) {
        final List<EventSchema.Child> children = schema.children(decl);
        final Map<String, Leaves> objects = depth < DEPTH
                ? objectLeaves(schema, children, depth, decoration || inObject)
                : Map.of();
        final Leaves shared = objects.size() > 1
                ? shared(objects.values())
                : new Leaves();
        boolean sharedListed = false;
        for (final EventSchema.Child child : children) {
            if (leaves.full()) {
                return;
            }
            if (DATA.equals(child.name())) {
                continue;
            }
            final String path = prefix + child.name();
            if (schema.isLeaf(child.decl())) {
                leaves.add(path, decoration);
            } else if (objects.containsKey(child.name()) && objects.size() > 1) {
                if (!sharedListed && !shared.all().isEmpty()) {
                    leaves.addAll(prefix + EACH_OBJECT + "/", shared, Set.of());
                    leaves.objectTypes.put(prefix + EACH_OBJECT, List.copyOf(objects.keySet()));
                    sharedListed = true;
                }
                leaves.addAll(path + "/", objects.get(child.name()), shared.all());
            } else if (depth < DEPTH) {
                walk(schema, child.decl(), path + "/", depth + 1, inObject || schema.isObject(child.decl()),
                        decoration || inObject, leaves);
            }
        }
    }

    // The leaves below each object type among a declaration's children, relative to it, by its name.
    private static Map<String, Leaves> objectLeaves(final EventSchema schema,
                                                    final List<EventSchema.Child> children,
                                                    final int depth,
                                                    final boolean decoration) {
        final Map<String, Leaves> objects = new LinkedHashMap<>();
        for (final EventSchema.Child child : children) {
            if (!schema.isLeaf(child.decl()) && schema.isObject(child.decl())) {
                final Leaves own = new Leaves();
                walk(schema, child.decl(), "", depth + 1, true, decoration, own);
                objects.put(child.name(), own);
            }
        }
        return objects;
    }

    // The leaves every object type holds by the same relative path, in the first one's order.
    private static Leaves shared(final Collection<Leaves> objects) {
        final Leaves shared = new Leaves();
        final Leaves first = objects.iterator().next();
        for (final String path : first.own) {
            if (objects.stream().allMatch(object -> object.own.contains(path))) {
                shared.add(path, false);
            }
        }
        for (final String path : first.decoration) {
            if (objects.stream().allMatch(object -> object.decoration.contains(path))) {
                shared.add(path, true);
            }
        }
        first.objectTypes.forEach((step, names) -> {
            if (objects.stream().allMatch(object -> names.equals(object.objectTypes.get(step)))) {
                shared.objectTypes.put(step, names);
            }
        });
        return shared;
    }

    // The leaf paths listed below a root, and the object types each * step among them stands for.
    private record Listed(List<String> paths, Map<String, List<String>> objectTypes) {

    }

    // The leaves found: the objects' own, and what decorates them, each up to the most listed.
    private static final class Leaves {

        private final List<String> own = new ArrayList<>();
        private final List<String> decoration = new ArrayList<>();
        // The object types each * step stands for, by the step's path.
        private final Map<String, List<String>> objectTypes = new LinkedHashMap<>();

        private void add(final String path, final boolean decorating) {
            final List<String> list = decorating
                    ? decoration
                    : own;
            if (list.size() < MAX_ELEMENTS) {
                list.add(path);
            }
        }

        // Adds the leaves found below one step, below a prefix, but those left out.
        private void addAll(final String prefix, final Leaves below, final Set<String> leftOut) {
            below.own.stream()
                    .filter(path -> !leftOut.contains(path))
                    .forEach(path -> add(prefix + path, false));
            below.decoration.stream()
                    .filter(path -> !leftOut.contains(path))
                    .forEach(path -> add(prefix + path, true));
            below.objectTypes.forEach((step, names) -> objectTypes.putIfAbsent(prefix + step, names));
        }

        private Set<String> all() {
            final Set<String> all = new LinkedHashSet<>(own);
            all.addAll(decoration);
            return all;
        }

        private boolean full() {
            return own.size() >= MAX_ELEMENTS;
        }
    }
}
