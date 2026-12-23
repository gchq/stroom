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

package stroom.ai.client;

import com.google.gwt.json.client.JSONArray;
import com.google.gwt.json.client.JSONObject;
import com.google.gwt.json.client.JSONParser;
import com.google.gwt.json.client.JSONValue;

import java.util.ArrayList;
import java.util.List;

/// Reads the form in an ELICITATION message: the fields an MCP server has asked the user to fill in.
final class AiElicitationForm {

    /// On a choice of a `oneOf`: where its value came from (`records`, `header` or `suggested`).
    static final String SOURCE_KEY = "x-stroom-source";
    /// On a choice of a `oneOf`: the bare value it stands for, shown beside its label.
    static final String VALUE_KEY = "x-stroom-value";
    /// On a text field: the choice it belongs to, and which of that choice's options show it.
    static final String TYPED_FOR_KEY = "x-stroom-typed-for";
    /// On a field: the name of the set it belongs to, of which at least one must be given a value.
    static final String AT_LEAST_ONE_KEY = "x-stroom-at-least-one";
    /// On a field of such a set: the value of its option that leaves it out.
    static final String LEAVE_OUT_KEY = "x-stroom-leave-out";
    /// On a text field: what it shows while empty, an example then what it is for, e.g. `Microsoft 365 (the system's
    /// name)`.
    static final String PLACEHOLDER_KEY = "x-stroom-placeholder";
    /// On a form's required tick to agree: the words of the button that agrees, e.g. `Promote`.
    static final String AGREE_KEY = "x-stroom-agree";
    /// On a form's required tick to agree: the words of the button that declines, e.g. `Don't promote`.
    static final String DECLINE_KEY = "x-stroom-decline";

    private AiElicitationForm() {
        // Static only.
    }

    /// @param json An ELICITATION message.
    /// @return The form's own title (its schema's `title`, a short name Stroom AI's own tools give each form), or
    /// null if it has none, as another server's form has none.
    static String title(final String json) {
        try {
            final JSONObject message = JSONParser.parseStrict(json).isObject();
            final JSONObject schema = object(message.get("schema"));
            final String title = schema != null
                    ? text(schema, "title")
                    : null;
            return title == null || title.isBlank()
                    ? null
                    : title.strip();
        } catch (final RuntimeException e) {
            // Not a form that can be shown.
            return null;
        }
    }

    /// @param json An ELICITATION message.
    /// @return The form's fields, in order.
    static List<Field> fields(final String json) {
        final List<Field> fields = new ArrayList<>();
        try {
            final JSONObject message = JSONParser.parseStrict(json).isObject();
            final JSONObject schema = object(message.get("schema"));
            final JSONObject properties = schema != null
                    ? object(schema.get("properties"))
                    : null;
            if (properties == null) {
                return fields;
            }
            final List<String> required = strings(schema.get("required"));
            for (final String name : properties.keySet()) {
                final JSONObject definition = object(properties.get(name));
                if (definition != null) {
                    fields.add(field(name, definition, required.contains(name)));
                }
            }
        } catch (final RuntimeException e) {
            // Not a form that can be shown.
            fields.clear();
        }
        return fields;
    }

    /// A form answered by one of two buttons, rather than a required tick to agree and Submit: one whose tick to
    /// agree names the words of both buttons ([#AGREE_KEY], [#DECLINE_KEY]), and whose other fields, if any, are
    /// ticks the user sets on the same page before pressing one.
    ///
    /// @param json An ELICITATION message.
    /// @return The form's two answers, or null if it isn't such a form.
    static Answers answers(final String json) {
        try {
            final JSONObject message = JSONParser.parseStrict(json).isObject();
            final JSONObject schema = object(message.get("schema"));
            final JSONObject properties = schema != null
                    ? object(schema.get("properties"))
                    : null;
            if (properties == null) {
                return null;
            }
            final List<String> required = strings(schema.get("required"));
            final List<Tick> ticks = new ArrayList<>();
            for (final String name : properties.keySet()) {
                final JSONObject definition = object(properties.get(name));
                if (definition == null) {
                    return null;
                }
                ticks.add(new Tick(name,
                        "boolean".equals(text(definition, "type")),
                        required.contains(name),
                        blankToNull(text(definition, AGREE_KEY)),
                        blankToNull(text(definition, DECLINE_KEY))));
            }
            return answers(ticks);
        } catch (final RuntimeException e) {
            // Not a form that can be shown.
            return null;
        }
    }

    /// @param fields A form's fields, as [#answers(String)] reads them.
    /// @return The form's two answers: when one required tick names the words of both buttons and every other field
    /// is a tick the user needn't set; otherwise null.
    static Answers answers(final List<Tick> fields) {
        Answers answers = null;
        for (final Tick field : fields) {
            if (!field.flag()) {
                return null;
            }
            if (field.required() && field.agree() != null && field.decline() != null && answers == null) {
                answers = new Answers(field.name(), field.agree(), field.decline());
            } else if (field.required()) {
                // A second tick the user must set: not a choice made beside agreeing.
                return null;
            }
        }
        return answers;
    }

    private static Field field(final String name, final JSONObject definition, final boolean required) {
        final String type = text(definition, "type");
        final boolean multi = "array".equals(type);
        final JSONObject optionSource = multi
                ? object(definition.get("items"))
                : definition;
        final List<Choice> choices = new ArrayList<>();
        options(optionSource, choices);
        // Suggested answers to a question the user may also answer in their own words.
        final boolean custom = choices.isEmpty() && definition.get("examples") != null;
        if (custom) {
            for (final String value : strings(definition.get("examples"))) {
                choices.add(choice(value, null, null, null, null));
            }
        }
        // What each choice means, shown under it: Stroom AI's own questions (ask_user) give these as a list.
        final List<String> optionDescriptions = strings(optionSource != null
                ? optionSource.get("optionDescriptions")
                : null);
        withDescriptions(choices, optionDescriptions);
        // What the server suggests, e.g. a proposed name: a list for a choice of several.
        final List<String> defaults = definition.get("default") != null
                                      && definition.get("default").isArray() != null
                ? strings(definition.get("default"))
                : text(definition, "default") != null
                        ? List.of(text(definition, "default"))
                        : List.of();
        final JSONObject typedFor = object(definition.get(TYPED_FOR_KEY));
        return new Field(name,
                text(definition, "title") != null
                        ? text(definition, "title")
                        : name,
                text(definition, "description"),
                type,
                text(definition, "format"),
                required,
                multi,
                choices,
                defaults,
                custom,
                typedFor != null
                        ? typedFor(text(typedFor, "field"), strings(typedFor.get("options")),
                                typedFor.get("required_for") != null
                                        ? strings(typedFor.get("required_for"))
                                        : null)
                        : null,
                blankToNull(text(definition, AT_LEAST_ONE_KEY)),
                blankToNull(text(definition, LEAVE_OUT_KEY)))
                .withPlaceholder(blankToNull(text(definition, PLACEHOLDER_KEY)));
    }

    private static void options(final JSONObject definition, final List<Choice> choices) {
        if (definition == null) {
            return;
        }
        final JSONArray enumValues = definition.get("enum") != null
                ? definition.get("enum").isArray()
                : null;
        if (enumValues != null) {
            for (final String value : strings(enumValues)) {
                choices.add(choice(value, null, null, null, null));
            }
            return;
        }
        final JSONValue oneOf = definition.get("oneOf") != null
                ? definition.get("oneOf")
                : definition.get("anyOf");
        final JSONArray array = oneOf != null
                ? oneOf.isArray()
                : null;
        for (int i = 0; array != null && i < array.size(); i++) {
            final JSONObject entry = object(array.get(i));
            final String value = entry != null
                    ? text(entry, "const")
                    : null;
            if (value != null) {
                choices.add(choice(value,
                        text(entry, "title"),
                        text(entry, "description"),
                        text(entry, SOURCE_KEY),
                        text(entry, VALUE_KEY)));
            }
        }
    }

    /// One option of a choice, as a `oneOf` entry gives it.
    ///
    /// @param value       What is sent back if it is chosen (its `const`).
    /// @param title       Its label, or null to show its value.
    /// @param description Why it is offered (one line), or null.
    /// @param source      Where its value came from (`records`, `header` or `suggested`), or null.
    /// @param shownValue  The bare value it stands for, to show beside its label, or null.
    /// @return The option, with blank parts left out, its source as the tag to show (e.g. "Records"; none for a
    /// source not known), and no value shown that its label already says.
    static Choice choice(final String value,
                         final String title,
                         final String description,
                         final String source,
                         final String shownValue) {
        final String label = isBlank(title)
                ? value
                : title;
        return new Choice(value,
                label,
                isBlank(description)
                        ? null
                        : description,
                sourceTag(source),
                isBlank(shownValue) || shownValue.equals(label)
                        ? null
                        : shownValue);
    }

    /// @param source A choice's [#SOURCE_KEY].
    /// @return The tag to show for it, or null for none or one not known.
    static String sourceTag(final String source) {
        if (source == null) {
            return null;
        }
        return switch (source.trim().toLowerCase()) {
            case "records" -> "Records";
            case "header" -> "Header";
            case "suggested" -> "Suggested";
            default -> null;
        };
    }

    /// @param field   The [#TYPED_FOR_KEY]'s choice field.
    /// @param options The values of that choice that show the box.
    /// @return What a text field's [#TYPED_FOR_KEY] says, or null if it names no field.
    static TypedFor typedFor(final String field, final List<String> options) {
        return typedFor(field, options, null);
    }

    /// @param field       The [#TYPED_FOR_KEY]'s choice field.
    /// @param options     The values of that choice that show the box.
    /// @param requiredFor The values of those for which text must be typed, or null if text must be typed for all.
    /// @return What a text field's [#TYPED_FOR_KEY] says, or null if it names no field.
    static TypedFor typedFor(final String field, final List<String> options, final List<String> requiredFor) {
        return isBlank(field)
                ? null
                : new TypedFor(field, List.copyOf(options), requiredFor != null
                        ? List.copyOf(requiredFor)
                        : null);
    }

    // Ask_user's descriptions, by position, for the choices without one of their own.
    private static void withDescriptions(final List<Choice> choices, final List<String> descriptions) {
        for (int i = 0; i < choices.size() && i < descriptions.size(); i++) {
            final Choice choice = choices.get(i);
            if (choice.description() == null && !isBlank(descriptions.get(i))) {
                choices.set(i, new Choice(choice.value(), choice.label(), descriptions.get(i), choice.source(),
                        choice.shownValue()));
            }
        }
    }

    private static String blankToNull(final String text) {
        return isBlank(text)
                ? null
                : text;
    }

    private static boolean isBlank(final String text) {
        return text == null || text.isBlank();
    }

    private static JSONObject object(final JSONValue value) {
        return value != null
                ? value.isObject()
                : null;
    }

    private static String text(final JSONObject object, final String name) {
        final JSONValue value = object.get(name);
        if (value == null || value.isNull() != null) {
            return null;
        }
        return value.isString() != null
                ? value.isString().stringValue()
                : value.toString();
    }

    private static List<String> strings(final JSONValue value) {
        final List<String> strings = new ArrayList<>();
        final JSONArray array = value != null
                ? value.isArray()
                : null;
        for (int i = 0; array != null && i < array.size(); i++) {
            strings.add(array.get(i).isString() != null
                    ? array.get(i).isString().stringValue()
                    : array.get(i).toString());
        }
        return strings;
    }


    // --------------------------------------------------------------------------------


    /// A field of a form.
    static final class Field {

        private final String name;
        private final String title;
        private final String description;
        private final String type;
        private final String format;
        private final boolean required;
        private final boolean multi;
        private final List<Choice> choices;
        private final List<String> values;
        private final List<String> labels;
        private final List<String> defaults;
        private final boolean custom;
        private final TypedFor typedFor;
        private final String atLeastOne;
        private final String leaveOut;
        private final String placeholder;

        /// @param name        Its name, the key its value is sent by.
        /// @param title       Its title.
        /// @param description What it asks for, or null.
        /// @param type        Its JSON type (`string`, `boolean`, `array`...).
        /// @param format      Its format (`email`, `date`...), or null.
        /// @param required    True if it must be answered.
        /// @param multi       True for a choice of several.
        /// @param choices     Its options, or none for free text.
        /// @param defaults    What the server suggests (several for a choice of several), or none.
        /// @param custom      True if the options are only suggestions, and any answer may be given.
        /// @param typedFor    For a box to type a value in that belongs to a choice: the choice, or null.
        Field(final String name,
              final String title,
              final String description,
              final String type,
              final String format,
              final boolean required,
              final boolean multi,
              final List<Choice> choices,
              final List<String> defaults,
              final boolean custom,
              final TypedFor typedFor) {
            this(name, title, description, type, format, required, multi, choices, defaults, custom, typedFor, null,
                    null);
        }

        /// @param name        Its name, the key its value is sent by.
        /// @param title       Its title.
        /// @param description What it asks for, or null.
        /// @param type        Its JSON type (`string`, `boolean`, `array`...).
        /// @param format      Its format (`email`, `date`...), or null.
        /// @param required    True if it must be answered.
        /// @param multi       True for a choice of several.
        /// @param choices     Its options, or none for free text.
        /// @param defaults    What the server suggests (several for a choice of several), or none.
        /// @param custom      True if the options are only suggestions, and any answer may be given.
        /// @param typedFor    For a box to type a value in that belongs to a choice: the choice, or null.
        /// @param atLeastOne  The set it belongs to, of which at least one must be given a value, or null.
        /// @param leaveOut    The value of its option that leaves it out, or null.
        Field(final String name,
              final String title,
              final String description,
              final String type,
              final String format,
              final boolean required,
              final boolean multi,
              final List<Choice> choices,
              final List<String> defaults,
              final boolean custom,
              final TypedFor typedFor,
              final String atLeastOne,
              final String leaveOut) {
            this(name, title, description, type, format, required, multi, choices, defaults, custom, typedFor,
                    atLeastOne, leaveOut, null);
        }

        // As above, with what its text box shows while empty.
        private Field(final String name,
                      final String title,
                      final String description,
                      final String type,
                      final String format,
                      final boolean required,
                      final boolean multi,
                      final List<Choice> choices,
                      final List<String> defaults,
                      final boolean custom,
                      final TypedFor typedFor,
                      final String atLeastOne,
                      final String leaveOut,
                      final String placeholder) {
            this.name = name;
            this.title = title;
            this.description = description;
            this.type = type;
            this.format = format;
            this.required = required;
            this.multi = multi;
            this.choices = List.copyOf(choices);
            this.values = choices.stream().map(Choice::value).toList();
            this.labels = choices.stream().map(Choice::label).toList();
            this.defaults = List.copyOf(defaults);
            this.custom = custom;
            this.typedFor = typedFor;
            this.atLeastOne = atLeastOne;
            this.leaveOut = leaveOut;
            this.placeholder = placeholder;
        }

        /// @param shown What its text box shows while empty ([#PLACEHOLDER_KEY]), or null for nothing of the server's.
        /// @return The field with it.
        Field withPlaceholder(final String shown) {
            return new Field(name, title, description, type, format, required, multi, choices, defaults, custom,
                    typedFor, atLeastOne, leaveOut, shown);
        }

        /// @return What its text box shows while empty, as the server gave it, or null.
        String getPlaceholder() {
            return placeholder;
        }

        /// A field of text, built without a form's JSON (the browser's parser), e.g. in tests.
        ///
        /// @param name   Its name.
        /// @param title  Its title.
        /// @param format Its format (`email`, `date`...), or null for free text.
        /// @param custom True for a question the user may answer in their own words.
        /// @return The field.
        static Field text(final String name, final String title, final String format, final boolean custom) {
            return new Field(name, title, null, "string", format, true, false, List.of(), List.of(), custom, null);
        }

        /// @param index A value's position in [#getValues()].
        /// @return What the value means, or null if nothing says.
        String getOptionDescription(final int index) {
            return index < choices.size()
                    ? choices.get(index).description()
                    : null;
        }

        /// @return True if the values are only suggestions, and the user may give any answer.
        boolean isCustom() {
            return custom;
        }

        String getName() {
            return name;
        }

        String getTitle() {
            return title;
        }

        String getDescription() {
            return description;
        }

        String getType() {
            return type;
        }

        String getFormat() {
            return format;
        }

        boolean isRequired() {
            return required;
        }

        /// @return True if the user may choose several values.
        boolean isMulti() {
            return multi;
        }

        /// @return True for a single true or false value, a tick box.
        boolean isFlag() {
            return "boolean".equals(type) && !multi;
        }

        /// @return The options, each with its label and what else is shown with it.
        List<Choice> getChoices() {
            return choices;
        }

        /// @return The values the user may choose from, or an empty list if they may enter anything.
        List<String> getValues() {
            return values;
        }

        /// @return A label for each value.
        List<String> getLabels() {
            return labels;
        }

        /// @return The value the server suggests (several for a choice of several), or an empty list if none.
        List<String> getDefaults() {
            return defaults;
        }

        /// @return The value the server suggests, or null if none.
        String getDefault() {
            return defaults.isEmpty()
                    ? null
                    : defaults.get(0);
        }

        /// @return For a box to type a value in that belongs to a choice, the choice and the options that show
        /// it, or null.
        TypedFor getTypedFor() {
            return typedFor;
        }

        /// @return The set it belongs to, of which at least one must be given a value, or null.
        String getAtLeastOne() {
            return atLeastOne;
        }

        /// @return The value of its option that leaves it out, or null.
        String getLeaveOut() {
            return leaveOut;
        }
    }


    // --------------------------------------------------------------------------------


    /// An option of a choice.
    ///
    /// @param value       What is sent back if it is chosen.
    /// @param label       What is shown for it.
    /// @param description Why it is offered, or null.
    /// @param source      The tag saying where its value came from (e.g. "Records"), or null.
    /// @param shownValue  The bare value it stands for, shown beside its label, or null.
    record Choice(String value, String label, String description, String source, String shownValue) {

    }


    // --------------------------------------------------------------------------------


    /// What a text field's [#TYPED_FOR_KEY] says: the choice it belongs to, and the options that show it.
    ///
    /// @param field       The choice field's name.
    /// @param options     The values of the choice that show the box.
    /// @param requiredFor The values of those for which text must be typed (e.g. "Another value", not a field whose
    ///                    box is an optional fallback), or null if text must be typed for every one.
    record TypedFor(String field, List<String> options, List<String> requiredFor) {

        /// @param value An option chosen.
        /// @return True if text must be typed in the box when it is chosen.
        boolean requiresText(final String value) {
            return options.contains(value) && (requiredFor == null || requiredFor.contains(value));
        }
    }


    // --------------------------------------------------------------------------------


    /// A form's two answers, each a button ([AiElicitationForm#answers(String)]).
    ///
    /// @param field   The name of the tick to agree, which the buttons answer `true` or `false`.
    /// @param agree   The words of the button that agrees, e.g. `Promote`.
    /// @param decline The words of the button that declines, e.g. `Don't promote`.
    record Answers(String field, String agree, String decline) {

    }


    // --------------------------------------------------------------------------------


    /// A form's field, as [AiElicitationForm#answers(List)] reads it.
    ///
    /// @param name     Its name.
    /// @param flag     True for a tick (a boolean).
    /// @param required True if the user must answer it.
    /// @param agree    The words of its button that agrees, or null.
    /// @param decline  The words of its button that declines, or null.
    record Tick(String name, boolean flag, boolean required, String agree, String decline) {

    }
}
