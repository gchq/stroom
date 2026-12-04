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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// A field plan's Elasticsearch index template ([FieldPlan#elasticTemplate]).
final class PlanTemplates {

    /// A planned keyword field's `ignore_above` (decided by the user 2026-12-03): Elasticsearch refuses a document
    /// whose keyword term is over 32,766 UTF-8 bytes, which 8,191 characters can't be (four bytes a character at
    /// most); a longer value (a data URI, a form body) is kept in `_source`, unindexed, rather than the document
    /// refused.
    public static final int KEYWORD_IGNORE_ABOVE = 8191;
    // A dynamic field's strings' ignore_above: as ecs@mappings' keywords.
    private static final int DYNAMIC_IGNORE_ABOVE = 1024;
    // The name of a dynamic field's template for its strings, before the field's name.
    private static final String DYNAMIC_TEMPLATE_PREFIX = "nested_data_";

    private PlanTemplates() {
        // Static only.
    }

    /// @param plan             The plan.
    /// @param templateName     The template's name.
    /// @param priority         Its priority, or null.
    /// @param leaveToComponent False to map every field here.
    /// @param ecs              The Elastic Common Schema, or null.
    /// @return `{name, body}`.
    static Map<String, Object> elasticTemplate(final FieldPlan plan,
                                               final String templateName,
                                               final Long priority,
                                               final boolean leaveToComponent,
                                               final EcsSchema ecs) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", templateName);
        if (plan.discovery() != null) {
            out.put("body", discoveryTemplate(plan, priority));
            return out;
        }
        final boolean component = "ecs".equals(plan.convention()) && leaveToComponent;
        final Map<String, Object> properties = new LinkedHashMap<>();
        // A field of objects is mapped as its items: users.login under users, an object array's own mapping.
        for (final PlannedField field : plan.leafFields()) {
            // A constant is mapped here, with its value, whatever the component would make of its name.
            if (component && ecs != null && !field.isConstant() && !field.isDynamic()
                && ecs.leftToComponent(field.name(), field.type())) {
                continue;
            }
            if (!plan.subobjects()) {
                // Each dotted name is a field of its own.
                properties.put(field.name(), typed(field));
                continue;
            }
            put(properties, field.name(), typed(field));
        }
        // ecs@mappings is dynamic templates: they map a field only as a document brings it, so dynamic mapping is
        // on. With it off, as before, the component mapped nothing, and every field had to be mapped here.
        final Map<String, Object> mappings = new LinkedHashMap<>();
        mappings.put("dynamic", component);
        if (!plan.subobjects()) {
            mappings.put("subobjects", false);
        }
        final List<PlannedField> dynamic = plan.leafFields().stream().filter(PlannedField::isDynamic).toList();
        if (!dynamic.isEmpty()) {
            // A dynamic field's names are typed as they first arrive: a date by date detection (on by default, a
            // root setting: with dynamic false at the root, it types only what a dynamic object brings), a number
            // as the indexing XSLT writes it (numeric_detection is a root setting Elasticsearch refuses on an
            // object, and on the root it would retype the ECS fields ecs@mappings maps as documents bring them,
            // event.code "4624" mapped long; seen on Elasticsearch 9.5.3, 2026-12-02), its strings as keywords, as
            // the plan's are.
            mappings.put("date_detection", true);
            mappings.put("dynamic_templates", dynamic.stream().map(PlanTemplates::dynamicStrings).toList());
        }
        mappings.put("properties", properties);
        final Map<String, Object> body = new LinkedHashMap<>();
        // The exact index name, a variable's part a wildcard (asked for by the user: acme-events-v1* also covered
        // acme-events-v10). A data stream's template matches the data stream's own name.
        body.put("index_patterns", IndexNamePatterns.templatePatterns(plan.indexName()));
        if (priority != null) {
            body.put("priority", priority);
        }
        if ("ecs".equals(plan.convention())) {
            // Elastic's recommended base for an ECS index template: its built-in component template, mapping ECS
            // fields by name. A field mapped here (not ECS's, or typed otherwise) overrides it.
            body.put("composed_of", List.of(FieldPlans.ECS_COMPONENT));
        }
        // Events are time series, written once: a data stream, as the user's indices generally are (asked for by
        // the user: a plan-only ECS template came out a plain index). Every Event has @timestamp, which a data
        // stream needs (validate requires it). A template built from the user's example follows the example
        // instead. A discovery index is decided from its documents (propose_index_template): a data stream when
        // every record has its time.
        body.put("data_stream", new LinkedHashMap<>());
        final Map<String, Object> template = new LinkedHashMap<>();
        if (!dynamic.isEmpty()) {
            template.put("settings", dynamicGuards());
        }
        template.put("mappings", mappings);
        body.put("template", template);
        out.put("body", body);
        return out;
    }

    /// The settings that keep a document whatever its dynamic fields' names bring (decided by the user,
    /// 2026-12-02; both seen on Elasticsearch 9.5.3): `ignore_malformed`, so a value its name's type can't take
    /// (a name first seen as a number, later as text) is left unindexed, listed in the document's `_ignored`,
    /// rather than the document refused; `total_fields.ignore_dynamic_beyond_limit`, so a new name past the
    /// index's field limit is left unindexed (also in `_ignored`) rather than the document refused. They are index
    /// settings: a malformed value of any field is dropped the same way.
    ///
    /// @return `{index: {mapping: {ignore_malformed: true, total_fields: {ignore_dynamic_beyond_limit: true}}}}`.
    static Map<String, Object> dynamicGuards() {
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("ignore_malformed", true);
        mapping.put("total_fields", new LinkedHashMap<>(Map.of("ignore_dynamic_beyond_limit", true)));
        final Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("index", new LinkedHashMap<>(Map.of("mapping", mapping)));
        return settings;
    }

    // A dynamic field's strings as keywords, as the plan maps its strings (without it, Elasticsearch maps a string
    // as text with a keyword sub-field: two fields of the limit for each name).
    private static Map<String, Object> dynamicStrings(final PlannedField field) {
        final Map<String, Object> keyword = new LinkedHashMap<>();
        keyword.put("type", "keyword");
        keyword.put("ignore_above", DYNAMIC_IGNORE_ABOVE);
        final Map<String, Object> strings = new LinkedHashMap<>();
        strings.put("path_match", field.name() + ".*");
        strings.put("match_mapping_type", "string");
        strings.put("mapping", keyword);
        return new LinkedHashMap<>(Map.of(DYNAMIC_TEMPLATE_PREFIX + field.name(), strings));
    }

    // A dotted name put as nested properties: user.name -> {user: {properties: {name: ...}}}.
    @SuppressWarnings("unchecked")
    private static void put(final Map<String, Object> properties, final String name, final Map<String, Object> spec) {
        Map<String, Object> node = properties;
        final String[] parts = name.split("\\.", -1);
        for (int i = 0; i < parts.length - 1; i++) {
            final Map<String, Object> object = (Map<String, Object>) node.computeIfAbsent(parts[i], key -> {
                final Map<String, Object> made = new LinkedHashMap<>();
                made.put("properties", new LinkedHashMap<String, Object>());
                return made;
            });
            node = (Map<String, Object>) object.get("properties");
        }
        node.put(parts[parts.length - 1], spec);
    }

    private static Map<String, Object> typed(final PlannedField field) {
        final Map<String, Object> spec = new LinkedHashMap<>();
        final String type = FieldPlans.ELASTIC.get(field.type());
        spec.put("type", type);
        if ("keyword".equals(type)) {
            spec.put("ignore_above", KEYWORD_IGNORE_ABOVE);
        }
        if (field.isConstant()) {
            // Elasticsearch gives every document the value: the indexing XSLT doesn't write it.
            spec.put("value", field.constant());
        }
        if (field.isDynamic()) {
            // Each name below it a field of its own, mapped as it first arrives; subobjects: false keeps a dotted
            // name (a.b, from Data below Data) a field beside a, never an object a value can clash with.
            spec.put("dynamic", true);
            spec.put("subobjects", false);
        }
        return spec;
    }

    // Permissive: dynamic mapping, strings as keywords, guardrails; explicit types only for the fields Stroom
    // needs (StreamId and EventId to find each record again, @timestamp for time).
    private static Map<String, Object> discoveryTemplate(final FieldPlan plan, final Long priority) {
        final Discovery discovery = plan.discovery();
        final Map<String, Object> body = new LinkedHashMap<>();
        body.put("index_patterns", IndexNamePatterns.templatePatterns(plan.indexName()));
        if (priority != null) {
            body.put("priority", priority);
        }
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("total_fields", new LinkedHashMap<>(Map.of("limit", discovery.totalFieldsLimit())));
        mapping.put("ignore_malformed", true);
        final Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("index", new LinkedHashMap<>(Map.of("mapping", mapping)));
        final Map<String, Object> mappings = new LinkedHashMap<>();
        mappings.put("dynamic", true);
        mappings.put("date_detection", false);
        if (!"json".equals(discovery.input())) {
            // Text formats hold every value as text: numbers are recognised (a stray "n/a" is ignored, not fatal).
            mappings.put("numeric_detection", true);
        }
        final Map<String, Object> keyword = new LinkedHashMap<>();
        keyword.put("type", "keyword");
        keyword.put("ignore_above", discovery.ignoreAbove());
        final Map<String, Object> strings = new LinkedHashMap<>();
        strings.put("match_mapping_type", "string");
        strings.put("mapping", keyword);
        mappings.put("dynamic_templates", List.of(new LinkedHashMap<>(Map.of("strings_as_keywords", strings))));
        final Map<String, Object> properties = new LinkedHashMap<>();
        plan.fields().forEach(field -> properties.put(field.name(), typed(field)));
        mappings.put("properties", properties);
        final Map<String, Object> template = new LinkedHashMap<>();
        template.put("settings", settings);
        template.put("mappings", mappings);
        body.put("template", template);
        return body;
    }
}
