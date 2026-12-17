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

import stroom.ai.impl.tools.FormPlaceholders;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolArgs;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.draft.NameClashes;
import stroom.ai.impl.tools.sample.FieldNames;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/// Record fields whose names are one name once white space is normalised (decided by the user 2026-12-13): JSON keys
/// `" user "` and `"user"`, CSV headings `Host Name` and `Host  Name`. The draft finds them
/// ([NameClashes#CLASHES]); the user decides, for each field keeping its own spelling, a new name for it (one is
/// proposed, `user_2`) or to stop, in a form; without forms the draft is refused with what to ask in the chat, and
/// the answer comes back as [#ARG] (`{" user ": "user_2"}`). A name given is kept in the build's record
/// ([BuildRecords#rememberDraftChoice], as the time source is), so later drafts read the field under it without
/// asking, and the mapping's `raw_names` carry it to the save. Stopping drafts nothing.
final class FieldNameClashes {

    /// The draft's argument carrying the user's names: each field's own spelling to the name the user gave it.
    static final String ARG = "field_renames";
    /// The form's question, its start.
    static final String QUESTION = "These record fields are one name once spaces are tidied";
    /// The option to stop.
    static final String STOP = "Stop: draft nothing";

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(FieldNameClashes.class);
    private static final String CHOICE = "field_renames";

    private FieldNameClashes() {
        // Static only.
    }

    /// @param call    The call.
    /// @param records The build records, or null.
    /// @param build   The build, or null.
    /// @return The names the user gave: kept for the build, then those the call gives ([#ARG]), each a field's own
    /// spelling to its new name (normalised).
    /// @throws ToolRefusal where the call gives a name that is blank.
    static Map<String, String> given(final ToolCall call, final BuildRecords records, final String build) {
        final Map<String, String> out = new LinkedHashMap<>(kept(records, build));
        final Object given = ToolArgs.raw(call, ARG);
        final Map<String, Object> asked = given instanceof final String text && !text.isBlank()
                ? JsonValues.mapOrEmpty(ToolJson.loads(text))
                : JsonValues.mapOrEmpty(given);
        asked.forEach((raw, name) -> {
            final String normal = FieldNames.normalise(name == null
                    ? null
                    : String.valueOf(name));
            if (NullSafe.isBlankString(normal)) {
                throw new ToolRefusal(ARG + ": give each field's new name, e.g. {" + ToolText.repr(raw) + ": "
                                      + ToolText.repr(FieldNames.normalise(raw) + "_2") + "}");
            }
            out.put(raw, normal);
        });
        if (!asked.isEmpty()) {
            remember(records, build, out);
        }
        return out;
    }

    /// Asks the user of the draft's clashes no name was given for: a new name for each field keeping its own
    /// spelling (the proposal first), or to stop.
    ///
    /// @param call    The call.
    /// @param context Its context.
    /// @param consent Asks the user.
    /// @param action  The tool asking.
    /// @param records The build records, or null.
    /// @param build   The build, or null.
    /// @param result  The draft's result ([NameClashes#CLASHES]).
    /// @return The names given now: a field's own spelling to its new name; none where every clash had one.
    /// @throws ToolRefusal where the user stops, or no form can be shown (saying what to ask in the chat).
    static Map<String, String> ask(final ToolCall call,
                                   final ToolCallContext context,
                                   final Consent consent,
                                   final String action,
                                   final BuildRecords records,
                                   final String build,
                                   final Map<String, Object> result) {
        final List<Map<String, Object>> open = JsonValues.maps(result.get(NameClashes.CLASHES)).stream()
                .filter(clash -> !JsonValues.truthy(clash.get("renamed_by_user")))
                .toList();
        if (open.isEmpty()) {
            return Map.of();
        }
        final Map<String, Consent.OpenQuestion> questions = new LinkedHashMap<>();
        final Map<String, String> proposed = new LinkedHashMap<>();
        for (final Map<String, Object> clash : open) {
            final String field = JsonValues.text(clash.get("field"));
            final String name = JsonValues.text(clash.get("read_as"));
            proposed.put(field, name);
            questions.put(field, new Consent.OpenQuestion(question(clash), List.of(renameOption(field, name), STOP),
                    "Rename it to the name typed below", "New name for " + ToolText.repr(field))
                    .withPlaceholder(FormPlaceholders.of(name, "the new name for " + ToolText.repr(field))));
        }
        final Optional<Map<String, String>> answers = consent.chooseOrTypeEach(call,
                context.formTitled("Field name clashes"), action, QUESTION
                + ": rename one of each, or stop.", questions);
        if (answers.isEmpty()) {
            throw new ToolRefusal(chatNote(open));
        }
        final Map<String, String> named = new LinkedHashMap<>();
        answers.get().forEach((field, answer) -> {
            if (STOP.equals(answer)) {
                throw new ToolRefusal(stopped(open));
            }
            final String name = answer.equals(renameOption(field, proposed.get(field)))
                                || answer.startsWith("Rename it to")
                    ? proposed.get(field)
                    : FieldNames.normalise(answer);
            named.put(field, NullSafe.isBlankString(name)
                    ? proposed.get(field)
                    : name);
        });
        final Map<String, String> all = new LinkedHashMap<>(kept(records, build));
        all.putAll(named);
        remember(records, build, all);
        return named;
    }

    /// @param clash A clash of the draft's ([NameClashes#CLASHES]).
    /// @return The question asked of it, plain text.
    static String question(final Map<String, Object> clash) {
        return "Record fields " + String.join(" and ", JsonValues.strings(clash.get("spellings")).stream()
                .map(ToolText::repr).toList()) + " are one name, " + ToolText.repr(JsonValues.text(clash.get("name")))
               + ", once spaces are tidied. Rename " + ToolText.repr(JsonValues.text(clash.get("field")))
               + ", or stop?";
    }

    /// @param open The clashes no name was given for.
    /// @return The refusal where no form can be shown: what to ask the user in the chat, and how to give the answer.
    static String chatNote(final List<Map<String, Object>> open) {
        final List<String> asked = new ArrayList<>();
        final Map<String, String> example = new LinkedHashMap<>();
        open.forEach(clash -> {
            asked.add(question(clash) + " (proposed: " + ToolText.repr(JsonValues.text(clash.get("read_as"))) + ")");
            example.put(JsonValues.text(clash.get("field")), JsonValues.text(clash.get("read_as")));
        });
        return "Nothing was drafted. " + String.join(" ", asked) + " Ask the user in the chat: a new name for each, "
               + "or to stop. Then draft again with " + ARG + "=" + ToolJson.dumps(example) + " (their names); "
               + "if they stop, draft nothing.";
    }

    // The refusal where the user stops.
    private static String stopped(final List<Map<String, Object>> open) {
        return "The user chose to stop: nothing was drafted, as record fields "
               + String.join("; ", open.stream().map(clash -> JsonValues.strings(clash.get("spellings")).stream()
                .map(ToolText::repr).toList().toString()).toList())
               + " are one name once spaces are tidied. Tell the user, and do not draft or save this translation "
               + "unless they choose to rename one.";
    }

    private static String renameOption(final String field, final String name) {
        return "Rename " + ToolText.repr(field) + " to " + ToolText.repr(name);
    }

    private static Map<String, String> kept(final BuildRecords records, final String build) {
        final Map<String, String> out = new LinkedHashMap<>();
        if (records == null || NullSafe.isBlankString(build)) {
            return out;
        }
        try {
            records.draftChoice(build, CHOICE).ifPresent(choice -> JsonValues.mapOrEmpty(choice).forEach(
                    (raw, name) -> {
                        if (name instanceof final String text && !text.isBlank()) {
                            out.put(raw, text);
                        }
                    }));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't read build {}'s {}: {}", build, CHOICE, e.getMessage()));
        }
        return out;
    }

    private static void remember(final BuildRecords records, final String build, final Map<String, String> names) {
        if (records == null || NullSafe.isBlankString(build) || names.isEmpty()) {
            return;
        }
        try {
            records.rememberDraftChoice(build, CHOICE, new LinkedHashMap<>(names));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't keep {} in build {}'s record: {}", CHOICE, build,
                    e.getMessage()), e);
        }
    }
}
