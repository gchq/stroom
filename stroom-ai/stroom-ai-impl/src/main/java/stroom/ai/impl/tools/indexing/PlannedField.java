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
import stroom.ai.impl.tools.generation.ModelReader;
import stroom.ai.impl.tools.sample.FieldNames;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/// One field of an index plan: its name in the index, its logical type, and the XPath in the event it comes from.
/// Its JSON is the form kept with a plan in an XSLT's description, field for field, so plans already kept still
/// read.
///
/// @param name        Field name in the index, e.g. `UserId` or `user.name`.
/// @param type        Its logical type: one of [FieldPlans#LOGICAL_TYPES].
/// @param source      XPath from the Event element, e.g. `EventSource/User/Id` or `@StreamId`.
/// @param description What it holds (empty by default).
/// @param transform   `outcome`: an Outcome/Success (true/false) as ECS's event.outcome (success/failure); left out
///                    with no Outcome. `hex_to_long`, for a field of type long: a hexadecimal value (`0x17a8` or
///                    `17a8`) as its decimal number (6056); left out where it isn't one. Null for none.
/// @param multiple    Set by the tools: the source can hold several values in one event (a repeatable element on its
///                    path, by the event-logging schema, e.g. Data), so they are written as an array (Elasticsearch)
///                    or each as a value (Lucene).
/// @param items       Elasticsearch, with type `object`: the fields of each object of an array of them, one object
///                    per element the source selects (each item's source read from that element), e.g. `users` from
///                    `EventSource/User | EventDetail//User` with `login` from `Id`: one field of every user an event
///                    names. Empty for a field of values.
/// @param distinctBy  `distinct_by`: with items, the XPath, from each element, of the key the objects are made
///                    distinct by: one object per key, the first element with it, in the order first met (an element
///                    without one is left out), e.g. `Id` for each user once by login name. Null for every element.
/// @param constant    `value`, with type `constant`: the one value every document holds (e.g. the organisation's
///                    name). Elasticsearch maps it `constant_keyword` with the value, and the indexing XSLT doesn't
///                    write it; Lucene indexes it as a keyword the indexing XSLT writes with the value in every
///                    document. Such a field has no source (empty). Null for any other field.
public record PlannedField(String name,
                           String type,
                           String source,
                           String description,
                           String transform,
                           boolean multiple,
                           List<PlannedField> items,
                           String distinctBy,
                           String constant) {

    /// The transform writing an Outcome/Success as ECS's event.outcome.
    public static final String OUTCOME = "outcome";
    /// The transform writing a hexadecimal value as its decimal number, for a field of type long.
    public static final String HEX_TO_LONG = "hex_to_long";
    /// The transforms a field may have.
    public static final List<String> TRANSFORMS = List.of(OUTCOME, HEX_TO_LONG);
    /// The type of a field whose values are objects ([#items()]).
    public static final String OBJECT = "object";
    /// The type of a field holding one value in every document ([#constant()]), only on the user's request.
    public static final String CONSTANT = "constant";
    /// The type of an Elasticsearch field holding a nested Data's names and values as one object, whatever its names
    /// ([NestedData]): its source is the nested Data, each name below it a field of its own (`<field>.<name>`), the
    /// object mapped with `dynamic: true` so Elasticsearch maps each name as it first arrives. Lucene has no such
    /// field.
    public static final String DYNAMIC = "dynamic";

    /// Fills in the defaults for nulls; a constant field has no source.
    public PlannedField {
        description = Objects.requireNonNullElse(description, "");
        items = List.copyOf(Objects.requireNonNullElse(items, List.of()));
        if (CONSTANT.equals(type)) {
            source = "";
        }
    }

    /// @return A builder of a field, every part at its default (null, false or empty).
    public static Builder builder() {
        return new Builder();
    }

    /// @return A builder holding this field's parts, for one that differs from it in a few.
    public Builder copy() {
        return new Builder(this);
    }

    /// A field holding one value in every document.
    ///
    /// @param name        Field name in the index.
    /// @param value       The value every document holds.
    /// @param description What it holds.
    /// @return The field, of type `constant` with no source.
    public static PlannedField constant(final String name, final String value, final String description) {
        return builder()
                .name(name)
                .type(CONSTANT)
                .source("")
                .description(description)
                .constant(value)
                .build();
    }

    /// @param name   Field name in the index.
    /// @param type   Its logical type.
    /// @param source XPath from the Event element.
    /// @return The field, with no description, transform or several values.
    public static PlannedField of(final String name, final String type, final String source) {
        return builder()
                .name(name)
                .type(type)
                .source(source)
                .description("")
                .build();
    }

    /// @param json A planned field as JSON-like values.
    /// @return It validated, with its own checks.
    /// @throws stroom.ai.impl.tools.generation.MappingValidationException if it doesn't validate.
    @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static PlannedField fromJson(final Map<String, Object> json) {
        final ModelReader reader = new ModelReader();
        return reader.orThrow("PlannedField", read(reader, json, List.of()));
    }

    /// Reads one from JSON-like values, validating it with lax types, defaults and its own checks.
    ///
    /// @param reader The reader, collecting the errors.
    /// @param input  The value given.
    /// @param loc    Where it is.
    /// @return It, or null (with the errors noted) if it doesn't validate.
    static PlannedField read(final ModelReader reader, final Object input, final List<Object> loc) {
        final ModelReader.Fields fields = reader.fields(input, loc, "PlannedField");
        if (fields == null) {
            return null;
        }
        // object, constant and dynamic only as given: any other type is one of the logical types, refused in the
        // established words, which list the logical types alone.
        final Object given = fields.input().get("type");
        final boolean constant = CONSTANT.equals(given);
        final List<String> types = OBJECT.equals(given) || constant || DYNAMIC.equals(given)
                ? List.of(String.valueOf(given))
                : FieldPlans.LOGICAL_TYPES;
        final PlannedField field = new PlannedField(
                // A field's name as the tools name fields: white space normalised (FieldNames).
                FieldNames.normalise(fields.requiredString("name")),
                fields.requiredLiteral("type", types),
                constant
                        ? fields.string("source", "")
                        : fields.requiredString("source"),
                fields.string("description", ""),
                fields.optionalLiteral("transform", TRANSFORMS),
                fields.bool("multiple", false),
                fields.models("items", (value, at) -> read(reader, value, at)),
                fields.optionalString("distinct_by"),
                constant
                        ? fields.requiredString("value")
                        : null);
        if (fields.ok() && constant) {
            final String wrong = constantProblem(fields.input(), field);
            if (wrong != null) {
                fields.valueError(wrong);
            }
        } else if (fields.ok() && fields.has("value")) {
            fields.valueError("value is for a field of type constant (one value in every document), not "
                              + field.type());
        }
        if (fields.ok() && HEX_TO_LONG.equals(field.transform()) && !"long".equals(field.type())) {
            fields.valueError("transform " + HEX_TO_LONG + " writes a number: give the field type long, not "
                              + field.type());
        }
        if (fields.ok() && field.isDynamic() && (field.transform() != null || !field.items().isEmpty())) {
            fields.valueError("a field of type dynamic holds a nested Data's names and values as they are: no "
                              + "transform or items");
        }
        if (fields.ok()) {
            final String wrong = objectProblem(field);
            if (wrong != null) {
                fields.valueError(wrong);
            }
        }
        return fields.ok()
                ? field
                : null;
    }

    // What is wrong with a constant field, or null: it holds its value, read from nowhere.
    private static String constantProblem(final Map<String, Object> input, final PlannedField field) {
        if (!JsonValues.truthy(field.constant())) {
            return "a field of type constant needs its value: the one value every document holds";
        }
        if (JsonValues.truthy(input.get("source"))) {
            return "a field of type constant holds its value in every document, read from nowhere: leave out its "
                   + "source";
        }
        if (field.transform() != null || field.multiple() || !field.items().isEmpty()) {
            return "a field of type constant is one value: no transform, multiple or items";
        }
        return null;
    }

    // What is wrong with a field's items, type and key together, or null.
    private static String objectProblem(final PlannedField field) {
        if (OBJECT.equals(field.type()) != !field.items().isEmpty()) {
            return "a field of type object has items (its objects' fields), and one with items is of type object";
        }
        if (field.distinctBy() != null && field.items().isEmpty()) {
            return "distinct_by is for a field with items: the key its objects are made distinct by";
        }
        final Set<String> names = new HashSet<>();
        for (final PlannedField item : field.items()) {
            if (!item.items().isEmpty()) {
                return "an item can't have items of its own: " + item.name();
            }
            if (!names.add(item.name())) {
                return "items " + item.name() + " is given twice";
            }
        }
        return null;
    }

    /// @return It as JSON, the form it is kept in (and as Jackson writes it).
    @JsonValue
    public Map<String, Object> toJson() {
        final Map<String, Object> json = new LinkedHashMap<>();
        json.put("name", name);
        json.put("type", type);
        json.put("source", source);
        // Only for a constant: a plan without any is kept as it always has been.
        if (constant != null) {
            json.put("value", constant);
        }
        json.put("description", description);
        json.put("transform", transform);
        json.put("multiple", multiple);
        // Only for a field of objects: a plan without any is kept as it always has been.
        if (!items.isEmpty()) {
            json.put("items", items.stream().map(PlannedField::toJson).toList());
        }
        if (distinctBy != null) {
            json.put("distinct_by", distinctBy);
        }
        return json;
    }

    /// @return True if its values are objects ([#items()]).
    public boolean isObjects() {
        return !items.isEmpty();
    }

    /// @return True for a field holding one value in every document ([#constant()]).
    public boolean isConstant() {
        return CONSTANT.equals(type);
    }

    /// @return True for a field holding a nested Data's names and values as one object mapped dynamically
    /// ([#DYNAMIC]).
    public boolean isDynamic() {
        return DYNAMIC.equals(type);
    }

    /// Each item as a field of the index on its own, as an index template maps it and a search reads it: its name
    /// under this field's (`users.login`), from each element this field selects (`EventSource/User/Id |
    /// EventDetail//User/Id`), with several values. For a field of values, itself.
    ///
    /// @return The fields.
    public List<PlannedField> leaves() {
        if (items.isEmpty()) {
            return List.of(this);
        }
        final List<String> branches = FieldPlans.branches(source);
        return items.stream()
                .map(item -> builder()
                        .name(name + "." + item.name())
                        .type(item.type())
                        .source(String.join(" | ",
                                branches.stream().map(branch -> branch + "/" + item.source()).toList()))
                        .description(item.description())
                        .transform(item.transform())
                        .multiple(true)
                        .build())
                .toList();
    }

    /// @param at The source relative to a template's element, or null for the source itself.
    /// @return The XPath for the value written.
    public String value(final String at) {
        final String path = JsonValues.truthy(at)
                ? at
                : source;
        if (OUTCOME.equals(transform)) {
            return path + " ! (if (. = 'false') then 'failure' else 'success')";
        }
        if (HEX_TO_LONG.equals(transform)) {
            // A value that isn't hexadecimal gives none (stroom:hex-to-dec warns of it); an empty one isn't tried.
            return "(" + path + ")[normalize-space(.)] ! stroom:hex-to-dec(replace(normalize-space(.), '^0[xX]', ''))";
        }
        return path;
    }

    /// @param path A path the field's values are read from (its source, or as a template reads it).
    /// @return The path's nodes (or values) the field writes a value for: with `hex_to_long`, those that read as a
    /// hexadecimal number (otherwise an empty value is written, which a number field can't take); the path itself for
    /// any other field.
    public String selected(final String path) {
        if (HEX_TO_LONG.equals(transform)) {
            return "(" + path + ")[exists(" + value(".") + ")]";
        }
        return path;
    }

    /// A value as the indexing XSLT writes it for a field's transform ([#value(String)]), as the plan's checks read
    /// the sample's events.
    ///
    /// @param transform The field's transform, or null.
    /// @param value     A value its source selects.
    /// @return The value written, or null where none is (a value `hex_to_long` can't read).
    public static String written(final String transform, final String value) {
        if (OUTCOME.equals(transform)) {
            return "false".equals(value)
                    ? "failure"
                    : "success";
        }
        if (HEX_TO_LONG.equals(transform)) {
            final String hex = value.strip().replaceFirst("^0[xX]", "");
            try {
                return Long.toString(Long.parseLong(hex, 16));
            } catch (final NumberFormatException e) {
                return null;
            }
        }
        return value;
    }

    /// @param multiple Whether the source can hold several values in one event.
    /// @return This field, marked so.
    public PlannedField withMultiple(final boolean multiple) {
        return copy()
                .multiple(multiple)
                .build();
    }

    /// @param name A new name.
    /// @return This field, under that name.
    public PlannedField withName(final String name) {
        return copy()
                .name(name)
                .build();
    }

    /// Builds a [PlannedField], each part at its default (null, false or empty) until given.
    public static final class Builder {

        private String name;
        private String type;
        private String source;
        private String description;
        private String transform;
        private boolean multiple = false;
        private List<PlannedField> items = List.of();
        private String distinctBy;
        private String constant;

        private Builder() {
        }

        private Builder(final PlannedField field) {
            this.name = field.name;
            this.type = field.type;
            this.source = field.source;
            this.description = field.description;
            this.transform = field.transform;
            this.multiple = field.multiple;
            this.items = field.items;
            this.distinctBy = field.distinctBy;
            this.constant = field.constant;
        }

        /// @param name Field name in the index.
        /// @return This builder.
        public Builder name(final String name) {
            this.name = name;
            return this;
        }

        /// @param type Its logical type, `object` or `constant`.
        /// @return This builder.
        public Builder type(final String type) {
            this.type = type;
            return this;
        }

        /// @param source XPath from the Event element.
        /// @return This builder.
        public Builder source(final String source) {
            this.source = source;
            return this;
        }

        /// @param description What it holds.
        /// @return This builder.
        public Builder description(final String description) {
            this.description = description;
            return this;
        }

        /// @param transform Its transform, or null.
        /// @return This builder.
        public Builder transform(final String transform) {
            this.transform = transform;
            return this;
        }

        /// @param multiple Whether the source can hold several values in one event.
        /// @return This builder.
        public Builder multiple(final boolean multiple) {
            this.multiple = multiple;
            return this;
        }

        /// @param items The fields of each of its objects, or empty.
        /// @return This builder.
        public Builder items(final List<PlannedField> items) {
            this.items = items;
            return this;
        }

        /// @param distinctBy The key its objects are made distinct by, or null.
        /// @return This builder.
        public Builder distinctBy(final String distinctBy) {
            this.distinctBy = distinctBy;
            return this;
        }

        /// @param constant The value every document holds, for a constant field; else null.
        /// @return This builder.
        public Builder constant(final String constant) {
            this.constant = constant;
            return this;
        }

        /// @return The field built, defaults filled in as the record's constructor fills them.
        public PlannedField build() {
            return new PlannedField(name, type, source, description, transform, multiple, items, distinctBy, constant);
        }
    }
}
