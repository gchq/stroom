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
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.draft.DraftMapping;
import stroom.ai.impl.tools.generation.DataNaming;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// Whether a top-level JSON object only wraps the source's own fields (decided by the user 2026-12-07): the user's to
/// say, never the model's. Where the draft finds one object holding most of the records' fields
/// ([DraftMapping#WRAPPER_CANDIDATE]), in a build with forms it asks the user, showing two of its keys named both
/// ways; the answer is kept in the build's record ([BuildRecords#rememberDraftChoice], as the old/new list sides are),
/// so a redraft doesn't ask again, not even one with `user_changed=true` (seen in chat 214: a redraft for
/// the System Names asked it again). Yes keeps the object in the mapping's
/// `wrapper_fields`, its keys' Data named from below it. Without forms, or a build, the draft's note tells the agent
/// to ask, and to send `wrapper_fields` with `changes=` on a yes.
final class WrapperChoice {

    /// The build record's draft choice holding the answers: each object's name to whether it only wraps.
    static final String CHOICE = "wrapper_fields";
    /// The answer naming the keys from below the object.
    static final String YES = "Yes, it only wraps them: name them from below it (recommended)";

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(WrapperChoice.class);

    private WrapperChoice() {
        // Static only.
    }

    /// @param records The build records, or null.
    /// @param build   The build, or null.
    /// @return The answers kept for the build, by the object: whether it only wraps the source's own fields; none
    /// without a build (or a record that can't be read).
    static Map<String, Boolean> kept(final BuildRecords records, final String build) {
        final Map<String, Boolean> out = new LinkedHashMap<>();
        if (records == null || NullSafe.isBlankString(build)) {
            return out;
        }
        try {
            records.draftChoice(build, CHOICE).ifPresent(choice -> JsonValues.mapOrEmpty(choice).forEach(
                    (object, wraps) -> {
                        if (wraps instanceof final Boolean answer) {
                            out.put(object, answer);
                        }
                    }));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't read build {}'s {}: {}", build, CHOICE, e.getMessage()));
        }
        return out;
    }

    /// @param kept   The answers kept for the build ([#kept]).
    /// @param latest The build's latest mapping, or null: its wrapper_fields (sent with `changes=` where the user
    ///               answered the agent) count as answered yes.
    /// @return The objects to draft as wrappers.
    static List<String> wrappers(final Map<String, Boolean> kept, final Map<String, Object> latest) {
        final Set<String> out = new LinkedHashSet<>();
        kept.forEach((object, wraps) -> {
            if (wraps) {
                out.add(object);
            }
        });
        if (latest != null) {
            JsonValues.strings(latest.get(DataNaming.WRAPPER_FIELDS)).stream()
                    .filter(object -> !Boolean.FALSE.equals(kept.get(object)))
                    .forEach(out::add);
        }
        return List.copyOf(out);
    }

    /// Asks the user, in a build with forms, whether the object the draft found only wraps the source's own fields,
    /// the answer kept for the build.
    ///
    /// @param call     The call.
    /// @param context  Its context.
    /// @param consent  Asks the user.
    /// @param action   The tool asking.
    /// @param records  The build records.
    /// @param build    The build, or null (nothing asked).
    /// @param result   The draft's result, its [DraftMapping#WRAPPER_CANDIDATE].
    /// @param answered The objects answered already for the build (not asked again).
    /// @return The object and whether the user said it only wraps; empty where nothing was asked or answered.
    @SuppressWarnings("checkstyle:ParameterNumber")
    static Optional<Map.Entry<String, Boolean>> ask(final ToolCall call,
                                final ToolCallContext context,
                                final Consent consent,
                                final String action,
                                final BuildRecords records,
                                final String build,
                                final Map<String, Object> result,
                                final Set<String> answered) {
        final Map<String, Object> candidate = JsonValues.mapOrEmpty(result.get(DraftMapping.WRAPPER_CANDIDATE));
        final String object = candidate.get("object") instanceof final String name
                ? name
                : "";
        if (object.isEmpty() || answered.contains(object) || NullSafe.isBlankString(build)
            || !context.userQuestions().canAsk()) {
            return Optional.empty();
        }
        final Optional<String> chosen = consent.choose(call, context, action, question(candidate),
                List.of(YES, no(object)), null);
        if (chosen.isEmpty()) {
            return Optional.empty();
        }
        final boolean wraps = YES.equals(chosen.get());
        final Map<String, Boolean> all = kept(records, build);
        all.put(object, wraps);
        try {
            records.rememberDraftChoice(build, CHOICE, new LinkedHashMap<>(all));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't keep {} in build {}'s record: {}", CHOICE, build,
                    e.getMessage()), e);
        }
        return Optional.of(Map.entry(object, wraps));
    }

    /// Says, in the draft's notes, an object the draft found that the user hasn't answered of (no form here, or no
    /// build): the agent asks, and sends wrapper_fields with `changes=` on a yes.
    ///
    /// @param result   The draft's result, its [DraftMapping#WRAPPER_CANDIDATE].
    /// @param answered The objects answered for the build.
    static void noted(final Map<String, Object> result, final Set<String> answered) {
        final Map<String, Object> candidate = JsonValues.mapOrEmpty(result.get(DraftMapping.WRAPPER_CANDIDATE));
        final String object = candidate.get("object") instanceof final String name
                ? name
                : "";
        if (!object.isEmpty() && !answered.contains(object)) {
            note(result, candidate);
        }
    }

    /// @param candidate The draft's [DraftMapping#WRAPPER_CANDIDATE].
    /// @return The question asked of it: its share of the fields, and its keys named both ways.
    static String question(final Map<String, Object> candidate) {
        return said(candidate) + " Does it only wrap the source's own fields? If so, its keys' Data are named from "
               + "below it: " + examples(candidate) + ". The names become the index's field names, so they are "
               + "hard to change after promotion.";
    }

    /// @param object The object.
    /// @return The answer keeping the object in its keys' Names.
    static String no(final String object) {
        return "No, keep " + ToolText.repr(object) + " in their names";
    }

    // The agent asks the user (no form here): on a yes, wrapper_fields sent with changes= renames the Data.
    private static void note(final Map<String, Object> result, final Map<String, Object> candidate) {
        final String object = candidate.get("object") instanceof final String name
                ? name
                : "";
        final List<Object> notes = new ArrayList<>(NullSafe.list((List<?>) result.get("notes")));
        notes.add(said(candidate) + " Ask the user if it only wraps the source's own fields; if so, send "
                  + "wrapper_fields: [" + ToolText.repr(object) + "] in changes=, and its keys' Data are named from "
                  + "below it: " + examples(candidate) + ".");
        result.put("notes", notes);
    }

    private static String said(final Map<String, Object> candidate) {
        return ToolText.repr(String.valueOf(candidate.get("object"))) + " holds " + candidate.get("holds")
               + " of the records' " + candidate.get("fields") + " fields.";
    }

    private static String examples(final Map<String, Object> candidate) {
        final List<String> said = new ArrayList<>();
        for (final Map<String, Object> example : JsonValues.maps(candidate.get("examples"))) {
            said.add(example.get("field") + " as " + example.get("below") + " rather than " + example.get("whole"));
        }
        return String.join(", ", said);
    }
}
