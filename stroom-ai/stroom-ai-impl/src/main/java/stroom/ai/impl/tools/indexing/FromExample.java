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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.indexing.ExampleTemplates.Built;
import stroom.ai.impl.tools.indexing.ExampleTemplates.ComponentsUsed;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// One template built from the user's example ([ExampleTemplates#fromExample]), step by step.
final class FromExample {

    // Elasticsearch's mapping type for a dense vector field.
    static final String DENSE_VECTOR = "dense_vector";
    private static final List<String> MAPPING_PARAMS = List.of("dynamic", "dynamic_templates", "date_detection",
            "numeric_detection", "subobjects", "_source", "_routing");

    private final Map<String, Object> planned;
    private final Map<String, Object> example;
    private final Map<String, Map<String, Object>> components;
    private final boolean discovery;
    private final List<String> include;
    private final List<String> exclude;
    private final boolean ecsBase;
    private final EcsSchema ecs;
    private final List<String> notes = new ArrayList<>();
    private final Map<String, Map<String, Object>> fields = new LinkedHashMap<>();
    private final List<String> left = new ArrayList<>();
    private final List<String> kept = new ArrayList<>();
    private final List<String> added = new ArrayList<>();
    private final List<String> styled = new ArrayList<>();
    private final List<String> aliased = new ArrayList<>();
    private final List<String> toEcs = new ArrayList<>();
    private final List<String> constants = new ArrayList<>();
    private final List<String> constantsOwn = new ArrayList<>();
    private final List<String> vectors = new ArrayList<>();
    private final List<String> vectorsTaken = new ArrayList<>();

    /// @param planned    The plan's template body.
    /// @param example    The example template's body, or an index's mapping as `{template: {mappings}}`.
    /// @param components The component templates given, by name.
    /// @param discovery  True for a discovery index.
    /// @param include    The components nominated.
    /// @param exclude    The components excluded.
    /// @param ecsBase    True for an ECS plan.
    /// @param ecs        The Elastic Common Schema.
    FromExample(final Map<String, Object> planned,
                final Map<String, Object> example,
                final Map<String, Map<String, Object>> components,
                final boolean discovery,
                final List<String> include,
                final List<String> exclude,
                final boolean ecsBase,
                final EcsSchema ecs) {
        this.planned = planned;
        this.example = example;
        this.components = components;
        this.discovery = discovery;
        this.include = include;
        this.exclude = exclude;
        this.ecsBase = ecsBase && !discovery && !exclude.contains(EcsSchema.COMPONENT);
        this.ecs = ecs;
    }

    /// @return The template and the notes.
    Built build() {
        final Map<String, Object> own = TemplateMappings.mappingsOf(example);
        final List<String> composedOf = ExampleTemplates.composition(JsonValues.strings(example.get("composed_of")),
                include, exclude);
        if (ecsBase && !composedOf.contains(EcsSchema.COMPONENT)) {
            // First, so the example's own components and the template's mappings override it.
            composedOf.addFirst(EcsSchema.COMPONENT);
            notes.add("composed of " + EcsSchema.COMPONENT + ", Elastic's base for an ECS index template (built in "
                      + "from Elasticsearch 8.13), though the example doesn't compose it: it maps the standard ECS "
                      + "fields");
        }
        final Map<String, Map<String, Object>> fromComponents = new LinkedHashMap<>();
        for (final String name : composedOf) {
            if (components.containsKey(name)) {
                fromComponents.putAll(TemplateMappings.readMappingFields(components.get(name)));
            }
        }
        // ecs@mappings is built in: known here.
        final List<String> missing = composedOf.stream()
                .filter(n -> !components.containsKey(n) && !EcsSchema.COMPONENT.equals(n))
                .toList();
        final Map<String, Map<String, Object>> inExample = TemplateMappings.readMapping(own).fields();
        // The plan's values: not its object nodes (with subobjects: false, time and time.min are both values), but its
        // objects mapped dynamically (a nested Data's varying names), each a field of the plan's.
        final Map<String, Map<String, Object>> leaves = new LinkedHashMap<>();
        TemplateMappings.readMappingFields(planned).forEach((path, spec) -> {
            if (spec.get("type") != null && (!"object".equals(spec.get("type")) || dynamicObject(spec))) {
                leaves.put(path, spec);
            }
        });
        final Map<String, Map<String, Object>> every = new LinkedHashMap<>(fromComponents);
        every.putAll(inExample);
        // A discovery index keeps the source's names and Elasticsearch's dynamic mapping: the example gives its
        // settings and components, not its field conventions.
        final Map<String, Map<String, Object>> styles = discovery
                ? Map.of()
                : TemplateMappings.typeStyles(every);
        final Map<String, Map<String, Object>> objects = new LinkedHashMap<>();
        for (final String name : composedOf) {
            if (components.containsKey(name)) {
                objects.putAll(TemplateMappings.objectNodes(TemplateMappings.mappingsOf(components.get(name))));
            }
        }
        objects.putAll(TemplateMappings.objectNodes(own));
        final boolean typed = !objects.isEmpty()
                              && objects.values().stream().filter(o -> o.containsKey("type")).count() * 2
                                 > objects.size();
        // The example composes Elastic's ECS component, mapping as documents bring them: the ECS fields it maps as ECS
        // says are left to it, as an ECS plan's own template leaves them.
        final boolean dynamicOn = "true".equals(ToolText.lower(ToolText.str(own.getOrDefault("dynamic", true))));
        // Nominated too (asked to use ecs@mappings, a template that composed it but kept the example's dynamic false
        // and mapped every field explicitly would leave the component mapping nothing).
        final boolean byComponent = composedOf.contains(EcsSchema.COMPONENT)
                                    && (dynamicOn || ecsBase || include.contains(EcsSchema.COMPONENT));
        leaves.forEach((path, spec) -> place(path, spec, fromComponents, inExample, styles, byComponent));
        if (!discovery) {
            keepConstants(inExample, leaves);
            keepVectors(inExample, leaves);
        }
        final List<String> named = every.entrySet().stream()
                .filter(entry -> !"object".equals(entry.getValue().get("type")))
                .map(Map.Entry::getKey)
                .toList();
        final String style = discovery
                ? null
                : ExampleNames.exampleNaming(named);
        final List<String> unlike = style == null
                ? List.of()
                : leaves.keySet().stream()
                        .filter(p -> !every.containsKey(p) && !(ExampleNames.fitsStyle(p, style)
                                                                && (ExampleNames.exampleDotted(named)
                                                                    || !p.contains(".")
                                                                    || ExampleNames.underExampleObject(p, named))))
                        .toList();
        final Map<String, Object> mappings = mappings(own, objects, typed, byComponent, dynamicOn);
        final Map<String, Object> template = new LinkedHashMap<>();
        final Map<String, Object> settings = settings();
        if (settings != null) {
            template.put("settings", settings);
        }
        template.put("mappings", mappings);
        final Map<String, Object> body = new LinkedHashMap<>();
        body.put("index_patterns", planned.get("index_patterns"));
        final Object priority = example.containsKey("priority")
                ? example.get("priority")
                : planned.get("priority");
        if (priority != null) {
            body.put("priority", priority);
        }
        final List<String> nominated = new ArrayList<>(include);
        if (ecsBase) {
            nominated.add(EcsSchema.COMPONENT);
        }
        final ComponentsUsed used = ExampleTemplates.componentsUsed(composedOf, components, leaves, toEcs, discovery,
                nominated);
        if (!used.used().isEmpty()) {
            body.put("composed_of", used.used());
        }
        dataStream(body, own);
        body.put("template", template);
        notes(used, missing, inExample, leaves, unlike, style, typed);
        return new Built(body, notes);
    }

    // Where a field of the plan goes: left to a component, typed as the example types it (or its alias's target),
    // in the example's style for its type, or typed from the plan.
    private void place(final String path,
                       final Map<String, Object> spec,
                       final Map<String, Map<String, Object>> fromComponents,
                       final Map<String, Map<String, Object>> inExample,
                       final Map<String, Map<String, Object>> styles,
                       final boolean byComponent) {
        final String type = spec.get("type") instanceof final String text
                ? text
                : "";
        final Map<String, Object> given = inExample.get(path);
        if (dynamicObject(spec)) {
            // The plan's object mapped dynamically, with the dynamic template and the guards that go with it.
            fields.put(path, spec);
            added.add(path);
        } else if ("constant_keyword".equals(type) && spec.get("value") != null
            && (given == null || !spec.get("value").equals(given.get("value")))) {
            // A constant the user asked for: its value is the plan's, whatever the example or a component maps
            // under its name, so the documents hold what the plan (and verify_index) says.
            fields.put(path, spec);
            if (given == null && !fromComponents.containsKey(path)) {
                added.add(path);
            } else {
                constantsOwn.add(path);
            }
        } else if (fromComponents.containsKey(path)
            || (byComponent && given == null && ecs.leftToComponent(path, type))) {
            left.add(path);
            if (!fromComponents.containsKey(path)) {
                toEcs.add(path);
            }
        } else if (given != null && DENSE_VECTOR.equals(given.get("type")) && !DENSE_VECTOR.equals(type)) {
            // The example's dense vector field is the site's (its pipeline's own code writes the embeddings, which
            // the tools don't build): kept as it is mapped, and the plan's field of that name said to need another.
            fields.put(path, given);
            vectorsTaken.add(path);
        } else if (given != null && "alias".equals(given.get("type"))) {
            // An example's field may be an alias (e.g. User.Id of User.Name). Copied, the new index would have an alias
            // of a field it lacks (Elasticsearch refuses the template), and documents can't write to an alias anyway:
            // the pipeline writes this field, so it is a field here, typed as the example types the alias's target.
            final Object targetPath = given.get("path");
            final Map<String, Object> target = JsonValues.mapOrEmpty(inExample.get(JsonValues.truthy(targetPath)
                    ? ToolText.str(targetPath)
                    : ""));
            final Object targetType = target.get("type");
            fields.put(path, targetType != null && !"alias".equals(targetType) && !"object".equals(targetType)
                    ? JsonValues.deepCopy(target)
                    : spec);
            aliased.add(path);
        } else if (byComponent && given != null && sameAsComponent(path, given) && ecs.leftToComponent(path, type)) {
            // The example maps an ECS field just as ecs@mappings does: left to the component, not copied
            // (otherwise an amended indexing pipeline's template maps the ECS base fields again, explicitly).
            left.add(path);
            toEcs.add(path);
        } else if (given != null) {
            fields.put(path, given);
            kept.add(path);
        } else if (styles.containsKey(ToolText.str(spec.get("type")))
                   && !styles.get(ToolText.str(spec.get("type"))).equals(Map.of("type", spec.get("type")))) {
            // A field new to the examples, mapped the way they map its type.
            fields.put(path, JsonValues.deepCopy(styles.get(ToolText.str(spec.get("type")))));
            styled.add(path);
        } else {
            fields.put(path, spec);
            added.add(path);
        }
    }

    // An object of the plan's mapped dynamically: no properties of its own, dynamic set.
    private static boolean dynamicObject(final Map<String, Object> spec) {
        return "object".equals(spec.get("type")) && spec.containsKey("dynamic") && !spec.containsKey("properties");
    }

    // The example's constant_keyword fields with a value, though the pipeline doesn't write them: Elasticsearch gives
    // every document the value from the mapping (e.g. an example's organisation field, which would otherwise be dropped
    // as not written by the pipeline). One without a value takes the first document's, and none writes it.
    private void keepConstants(final Map<String, Map<String, Object>> inExample,
                               final Map<String, Map<String, Object>> leaves) {
        inExample.forEach((path, spec) -> {
            if (!leaves.containsKey(path) && !fields.containsKey(path)
                && "constant_keyword".equals(spec.get("type")) && spec.get("value") != null) {
                fields.put(path, spec);
                constants.add(path);
            }
        });
    }

    // The example's dense vector fields, though the plan doesn't write them: the site's own code in the indexing
    // XSLT writes them (embeddings from a model), which the tools don't build, so the mapping (dims, similarity,
    // index options) is kept as it is, never dropped.
    private void keepVectors(final Map<String, Map<String, Object>> inExample,
                             final Map<String, Map<String, Object>> leaves) {
        inExample.forEach((path, spec) -> {
            if (!leaves.containsKey(path) && !fields.containsKey(path) && DENSE_VECTOR.equals(spec.get("type"))) {
                fields.put(path, spec);
                vectors.add(path);
            }
        });
    }

    // The example's mapping is ecs@mappings' own for the field: its type, and for a keyword ignore_above 1024.
    private boolean sameAsComponent(final String path, final Map<String, Object> given) {
        final String component = ecs.componentType(path);
        return (component == null
                ? given.get("type") == null
                : component.equals(given.get("type")))
               && Set.of("type", "ignore_above").containsAll(given.keySet())
               && JsonValues.equalsNumber(given.getOrDefault("ignore_above", 1024L), 1024);
    }

    // The example's settings, with the plan's own (a discovery index's guardrails) over them; null for none.
    private Map<String, Object> settings() {
        final Object settings = JsonValues.mapAt(example, "template").get("settings");
        final Object plannedSettings = JsonValues.mapAt(planned, "template").get("settings");
        if (JsonValues.truthy(settings)) {
            final Object keys = settings instanceof final Map<?, ?> map && map.containsKey("index")
                    ? map.get("index")
                    : settings;
            notes.add("settings from the example: " + ToolText.list(sortedKeys(keys)));
        }
        if (!JsonValues.truthy(settings) && !JsonValues.truthy(plannedSettings)) {
            return null;
        }
        return TemplateMappings.merge(JsonValues.deepCopy(JsonValues.mapOrEmpty(settings)),
                JsonValues.mapOrEmpty(plannedSettings));
    }

    // sorted(x): a map's keys, a text's characters, a list's items.
    private static List<String> sortedKeys(final Object value) {
        final List<String> out = new ArrayList<>();
        if (value instanceof final Map<?, ?> map) {
            map.keySet().forEach(key -> out.add(String.valueOf(key)));
        } else if (value instanceof final String text) {
            text.codePoints().forEach(cp -> out.add(Character.toString(cp)));
        } else {
            out.addAll(JsonValues.strings(value));
        }
        out.sort(null);
        return out;
    }

    private Map<String, Object> mappings(final Map<String, Object> own,
                                         final Map<String, Map<String, Object>> objects,
                                         final boolean typed,
                                         final boolean byComponent,
                                         final boolean dynamicOn) {
        final Map<String, Object> plannedMappings = TemplateMappings.mappingsOf(planned);
        final Map<String, Object> mappings = new LinkedHashMap<>();
        if (discovery) {
            plannedMappings.forEach((key, value) -> {
                if (!"properties".equals(key)) {
                    mappings.put(key, JsonValues.deepCopy(value));
                }
            });
            for (final String key : List.of("_source", "_routing")) {
                if (own.containsKey(key)) {
                    mappings.put(key, JsonValues.deepCopy(own.get(key)));
                }
            }
        } else {
            for (final String key : MAPPING_PARAMS) {
                if (own.containsKey(key)) {
                    mappings.put(key, JsonValues.deepCopy(own.get(key)));
                }
            }
            if (!mappings.containsKey("dynamic")) {
                mappings.put("dynamic", byComponent
                        ? Boolean.TRUE
                        : plannedMappings.getOrDefault("dynamic", false));
            }
            if (byComponent && !dynamicOn) {
                // ecs@mappings is dynamic templates: with dynamic false or strict it maps nothing.
                mappings.put("dynamic", true);
                notes.add("dynamic mapping on, though the example's is " + ToolText.str(own.get("dynamic")) + ": "
                          + EcsSchema.COMPONENT + " maps a field only as a document brings it");
            }
            withDynamicTemplates(mappings, plannedMappings);
        }
        // subobjects: false keeps each dotted name a field of its own (time beside time.min): no objects to nest.
        if (Boolean.FALSE.equals(mappings.get("subobjects"))) {
            final Map<String, Object> properties = new LinkedHashMap<>();
            fields.forEach((path, spec) -> properties.put(path, JsonValues.deepCopy(spec)));
            mappings.put("properties", properties);
        } else {
            mappings.put("properties", TemplateMappings.nest(fields, objects, typed));
        }
        return mappings;
    }

    // The plan's dynamic templates (a dynamic field's strings as keywords) ahead of the example's, so they map the
    // names below the plan's dynamic objects whatever the example's map; its date detection where the example sets
    // none.
    @SuppressWarnings("unchecked")
    private static void withDynamicTemplates(final Map<String, Object> mappings,
                                             final Map<String, Object> plannedMappings) {
        if (!(plannedMappings.get("dynamic_templates") instanceof final List<?> plannedTemplates)
            || plannedTemplates.isEmpty()) {
            return;
        }
        final List<Object> templates = new ArrayList<>(JsonValues.deepCopy(plannedTemplates));
        if (mappings.get("dynamic_templates") instanceof final List<?> own) {
            templates.addAll((List<Object>) own);
        }
        mappings.put("dynamic_templates", templates);
        if (plannedMappings.containsKey("date_detection")) {
            mappings.putIfAbsent("date_detection", plannedMappings.get("date_detection"));
        }
    }

    // A data stream, as the example is, or as its index is (a data stream's backing index).
    private void dataStream(final Map<String, Object> body, final Map<String, Object> own) {
        if (example.containsKey("data_stream")) {
            body.put("data_stream", JsonValues.deepCopy(example.get("data_stream")));
            notes.add("a data stream, as the example is");
        } else if ("true".equals(ToolText.lower(ToolText.str(JsonValues.mapAt(own, "_data_stream_timestamp")
                .getOrDefault("enabled", "")))) && !discovery) {
            // The example is a data stream's backing index (GET <data stream>/_mapping): its mapping says so.
            body.put("data_stream", new LinkedHashMap<>());
            notes.add("a data stream, as the example's index is (its mapping has _data_stream_timestamp)");
        }
    }

    private void notes(final ComponentsUsed used,
                       final List<String> missing,
                       final Map<String, Map<String, Object>> inExample,
                       final Map<String, Map<String, Object>> leaves,
                       final List<String> unlike,
                       final String style,
                       final boolean typed) {
        if (!left.isEmpty()) {
            notes.add("left to the component templates (they map them): " + ToolText.list(left));
        }
        if (!used.unused().isEmpty()) {
            notes.add("component templates of the example not referenced: none of the fields they map is written "
                      + "by this pipeline: " + ToolText.list(used.unused()));
        }
        if (!include.isEmpty()) {
            notes.add("component templates nominated (by the user or their standing instructions), referenced: "
                      + ToolText.list(new LinkedHashSet<>(include)));
        }
        final List<String> dropped = JsonValues.strings(example.get("composed_of")).stream()
                .filter(exclude::contains)
                .toList();
        if (!dropped.isEmpty()) {
            notes.add("component templates of the example excluded by standing instructions: "
                      + ToolText.list(dropped));
        }
        if (!used.unsure().isEmpty()) {
            final List<String> said = new ArrayList<>();
            used.unsure().forEach((name, why) -> said.add(name + " (" + why + ")"));
            notes.add("component templates referenced though their fields can't be weighed: "
                      + String.join("; ", said));
        }
        if (!kept.isEmpty()) {
            notes.add("typed as in the example: " + ToolText.list(kept));
        }
        if (!aliased.isEmpty()) {
            notes.add("aliases in the example, but written by this pipeline, so fields here (typed as each alias's "
                      + "target): " + ToolText.list(aliased));
        }
        if (!styled.isEmpty()) {
            notes.add("new to this index, mapped in the example's style for their type: " + ToolText.list(styled));
        }
        if (!added.isEmpty()) {
            notes.add("new to this index, typed from the field plan: " + ToolText.list(added));
        }
        if (typed) {
            notes.add("objects declared \"type\": \"object\", as the example declares them");
        }
        if (!constantsOwn.isEmpty()) {
            notes.add("constants the user asked for, with the plan's value over the example's mapping: "
                      + ToolText.list(constantsOwn));
        }
        if (!constants.isEmpty()) {
            notes.add("constant_keyword fields of the example, kept though the pipeline doesn't write them "
                      + "(Elasticsearch gives every document their value): " + ToolText.list(constants));
        }
        if (!vectors.isEmpty()) {
            notes.add("dense vector fields of the example, kept as mapped: the site's own XSLT code writes them, "
                      + "and the tools don't build vector fields: " + ToolText.list(vectors));
        }
        if (!vectorsTaken.isEmpty()) {
            notes.add("the example's dense vector fields, kept as mapped, though the plan has fields of these "
                      + "names: " + ToolText.list(vectorsTaken) + ". The site's own code writes the vectors: give "
                      + "the plan's fields other names");
        }
        final List<String> leftOut = inExample.entrySet().stream()
                .filter(entry -> !leaves.containsKey(entry.getKey()) && !constants.contains(entry.getKey())
                                 && !vectors.contains(entry.getKey())
                                 && !"object".equals(entry.getValue().get("type"))
                                 && inExample.keySet().stream().noneMatch(o -> o.startsWith(entry.getKey() + ".")))
                .map(Map.Entry::getKey)
                .toList();
        if (discovery) {
            notes.add("a discovery index: the source's fields are mapped dynamically as documents arrive (strings "
                      + "as keywords); the example's own fields and mapping rules are not copied");
        } else if (!leftOut.isEmpty()) {
            notes.add("in the example but not written by this pipeline, so not in this template: "
                      + ToolText.list(leftOut.subList(0, Math.min(15, leftOut.size())))
                      + (leftOut.size() > 15
                    ? " (+" + (leftOut.size() - 15) + ")"
                    : ""));
        }
        if (!unlike.isEmpty()) {
            notes.add("named unlike the example (" + ExampleNames.STYLE_NAMES.get(style) + "): "
                      + ToolText.list(unlike) + ". The indexing XSLT writes the plan's names: draft_index_mapping "
                      + "again with example_template (and the component templates), so the plan takes the "
                      + "example's names, save the XSLT from it, step, and build this again");
        }
        if (!missing.isEmpty()) {
            notes.add("composed_of " + ToolText.list(missing) + " not given: fields they map may be repeated here "
                      + "with the plan's types; ask the user for them (GET _component_template/<name>) and build "
                      + "again");
        }
        if (JsonValues.truthy(JsonValues.mapAt(example, "template").get("aliases"))) {
            notes.add("the example's aliases are not copied: they name its own indices");
        }
    }
}
