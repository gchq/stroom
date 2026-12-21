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

package stroom.ai.impl.tools.catalogue;

import stroom.ai.impl.tools.generation.Condition;
import stroom.ai.impl.tools.generation.DumpMode;
import stroom.ai.impl.tools.generation.ModelReader;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// One way a record of an event type is recognised (`recognised_by`'s entries): conditions that must all hold, and
/// the names of a `matches` condition's capture groups, fields the translation may read.
///
/// @param when  The conditions, all of which must hold (an AND; never empty but for a sole event type's).
/// @param names The capture groups' names, in order; empty when none are named.
public record Way(List<Condition> when, List<String> names) {

    /// The keys a way may have.
    public static final List<String> KEYS = List.of("when", "names");
    /// What a way is, as a refusal of one given in another form says when it can't show the form it would be.
    public static final String SHAPE = "a way is an object {\"when\": [<conditions>]}";
    /// What a value of a record stands for in an example of a way.
    public static final String VALUE_PLACEHOLDER = "<a value its records have>";

    /// Fills in empty lists for null ones.
    public Way {
        when = List.copyOf(Objects.requireNonNullElse(when, List.of()));
        names = List.copyOf(Objects.requireNonNullElse(names, List.of()));
    }

    /// Reads one from JSON-like values, laxly, every error collected.
    ///
    /// @param reader The reader, collecting the errors.
    /// @param input  The value given.
    /// @param loc    Where it is.
    /// @return It, or null (with the errors noted) if it doesn't read.
    public static Way read(final ModelReader reader, final Object input, final List<Object> loc) {
        // Otherwise a local model may make the same call up to 8 times with a way written as a condition's text,
        // or as a condition alone, each refused "Input should be a valid dictionary or instance of Way".
        if (input instanceof final Map<?, ?> map && isACondition(map)) {
            reader.error(loc, "model_type", "A condition is given where a way is wanted: " + hint(input), input);
            return null;
        }
        if (!(input instanceof Map<?, ?>)) {
            reader.error(loc, "model_type", "Input should be a valid dictionary or instance of Way: "
                                            + hint(input), input);
            return null;
        }
        final ModelReader.Fields fields = reader.fields(input, loc, "Way");
        if (fields == null) {
            return null;
        }
        final List<Condition> when = fields.models("when", (value, at) -> Condition.read(reader, value, at));
        final List<String> names = fields.strings("names");
        return fields.ok()
                ? new Way(when, names)
                : null;
    }

    /// One filled-in `recognised_by`, for a refusal to show: recognised by the field the catalogue's other event
    /// types are most often recognised by, where they have one.
    ///
    /// @param types The catalogue's event types.
    /// @return E.g. `recognised_by: [{"when": [{"field": "evt", "equals": "<a value its records have>"}]}]`.
    public static String example(final List<EventType> types) {
        final Map<String, Integer> used = new LinkedHashMap<>();
        for (final EventType type : types) {
            for (final Way way : type.recognisedBy()) {
                for (final Condition condition : way.when()) {
                    if (condition.field() != null) {
                        used.merge(condition.field(), 1, Integer::sum);
                    }
                }
            }
        }
        final String field = used.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey)
                .orElse("<field>");
        final Map<String, Object> condition = new LinkedHashMap<>();
        condition.put("field", field);
        condition.put("equals", VALUE_PLACEHOLDER);
        return "recognised_by: " + ToolJson.dumps(List.of(Map.of("when", List.of(condition))));
    }

    /// @param input A way as given.
    /// @return True if it is a condition's keys with no when, given where a way is wanted (it would otherwise read as
    /// a way with no conditions).
    static boolean isACondition(final Map<?, ?> input) {
        return !input.containsKey("when") && (input.containsKey("field") || input.containsKey("xpath"));
    }

    // What a way is, with the one the input would be where it can be told: a condition's text, a condition, or a
    // list of them.
    private static String hint(final Object input) {
        final List<Object> conditions = new ArrayList<>();
        final List<?> given = input instanceof final List<?> list
                ? list
                : NullSafe.singletonList(input);
        for (final Object item : given) {
            if (item instanceof final Map<?, ?> map && (map.containsKey("field") || map.containsKey("xpath"))) {
                conditions.add(map);
            } else if (item instanceof final String text && Condition.shorthand(text).isPresent()) {
                conditions.add(Condition.shorthand(text).get());
            } else {
                return SHAPE;
            }
        }
        if (conditions.isEmpty()) {
            return SHAPE;
        }
        return SHAPE + ": " + ToolJson.dumps(input) + " is " + ToolJson.dumps(Map.of("when", conditions));
    }

    /// @return It as JSON, the conditions written compactly.
    public Map<String, Object> toJson() {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("when", when.stream().map(condition -> condition.toJson(DumpMode.COMPACT)).toList());
        out.put("names", names);
        return out;
    }
}
