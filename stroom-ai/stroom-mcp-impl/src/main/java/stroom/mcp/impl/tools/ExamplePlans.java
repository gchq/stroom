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
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.indexing.ExampleNames;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.FieldPlans;
import stroom.ai.impl.tools.indexing.PlannedField;
import stroom.ai.impl.tools.indexing.TemplateMappings;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/// A field plan drafted from the user's example index template, as the agent gives fields for it: each takes over
/// the path it reads, typed as the example types it.
final class ExamplePlans {

    private ExamplePlans() {
        // Static only.
    }

    /// A plan drafted from the user's example, amended: each field the change gives takes over the path it reads
    /// from a field the tool named (no path indexed twice), and one the example maps is typed as the example types
    /// it.
    ///
    /// @param plan    The amended plan.
    /// @param changed The names of the fields the change gives.
    /// @param example The example's body, composed with its components.
    /// @param notes   Where what was done is said.
    /// @return The plan.
    static FieldPlan pairedWithExample(final FieldPlan plan,
                                       final List<String> changed,
                                       final Map<String, Object> example,
                                       final List<String> notes) {
        final Map<String, Map<String, Object>> theirs = TemplateMappings.readMappingFields(example);
        final List<PlannedField> fields = new ArrayList<>();
        for (final PlannedField field : plan.fields()) {
            final Map<String, Object> spec = theirs.get(field.name());
            final String type = spec == null
                    ? null
                    : ExampleNames.PLAN_TYPE.get(ToolText.str(spec.get("type")));
            if (changed.contains(field.name()) && type != null && !type.equals(field.type())
                && !"id".equals(field.type())) {
                final Map<String, Object> json = new LinkedHashMap<>(field.toJson());
                json.put("type", type);
                fields.add(PlannedField.fromJson(json));
                notes.add("'" + field.name() + "' typed " + type + ", as the example maps it, not " + field.type());
            } else {
                fields.add(field);
            }
        }
        takeOverPaths(fields, changed, notes);
        return plan.withFields(fields);
    }

    /// @param changes A draft_index_mapping changes= object.
    /// @return The names of the fields it gives (not those it removes).
    static List<String> changedNames(final Object changes) {
        final List<String> names = new ArrayList<>();
        if (changes instanceof final Map<?, ?> given && given.get("fields") instanceof final List<?> fields) {
            for (final Object field : fields) {
                if (field instanceof final Map<?, ?> one && one.get("name") != null
                    && !Boolean.TRUE.equals(one.get("remove"))) {
                    names.add(String.valueOf(one.get("name")));
                }
            }
        }
        return names;
    }

    /// Each named field takes over the path it reads from every other field reading that same path.
    ///
    /// @param fields The plan's fields, changed in place.
    /// @param names  The names of the fields given.
    /// @param notes  Where what was taken over is said.
    static void takeOverPaths(final List<PlannedField> fields,
                              final List<String> names,
                              final List<String> notes) {
        for (final String name : names) {
            final Optional<PlannedField> given = fields.stream().filter(f -> f.name().equals(name)).findFirst();
            if (given.isEmpty() || !JsonValues.truthy(given.get().source())) {
                continue;
            }
            final String source = given.get().source();
            final List<PlannedField> others = fields.stream()
                    .filter(f -> !names.contains(f.name()) && source.equals(f.source()))
                    .toList();
            if (!others.isEmpty()) {
                fields.removeAll(others);
                notes.add("'" + name + "' takes over " + source + " from " + ToolText.list(others.stream()
                        .map(PlannedField::name)
                        .toList()) + ", so the path is indexed once");
            }
        }
    }

    /// The convention a plan drafted with an example is under: a convention the agent named; an example composing
    /// ecs@mappings is an ECS template, so ECS's; otherwise none. The convention profile an example's paths came from
    /// only says which paths to index: the example names the fields, so the plan is not offered the convention's index
    /// names nor checked against its field names.
    ///
    /// @param convention  The convention the paths came from, or null.
    /// @param profileOnly Whether it was taken only as the paths to index, the agent naming none.
    /// @param composed    The example's body, composed with its components, or null when there is none.
    /// @return The plan's convention, or null.
    static String planConvention(final String convention,
                                 final boolean profileOnly,
                                 final Map<String, Object> composed) {
        if (!profileOnly) {
            return convention;
        }
        final boolean ecsComposed = composed != null && composed.get("composed_of") instanceof final List<?> parts
                                    && parts.contains(FieldPlans.ECS_COMPONENT);
        return ecsComposed ? "ecs" : null;
    }

    /// @param composed An example's body, composed with its components.
    /// @return Whether its documents need @timestamp: a data stream's do, as do those of an example mapping it.
    static boolean timestamped(final Map<String, Object> composed) {
        return composed.containsKey("data_stream")
               || TemplateMappings.readMappingFields(composed).containsKey("@timestamp");
    }
}
