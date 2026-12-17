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

import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;

/// A table shown to the user before its form. In Stroom AI's chat, while the user is watching it, the tool shows
/// the table in the chat itself and asks the form straight after, in the same call ([#shownInChat]; decided by the
/// user 2026-12-16: seen in chats 220 and 223, the agent given the table in a `needs_showing` result told the user
/// "the form is up" and ended its turn before calling again for the form, so no form was ever shown). Elsewhere (a
/// client over /mcp, whose agent shows the table) the table comes back in the result, and the form follows on the
/// next call if it starts within [#SHOWN_FRESH_MS] of the table being shown; past it, the table is shown again
/// first, saying why ([#why]; decided with the user 2026-12-07: seen in an external /mcp onboarding, where the
/// agent took the same table shown again and again for forms not round-tripping in its client).
final class ShownAgain {

    /// The key of a mark's chat: the session a form was answered in.
    static final String CHAT = "chat";
    /// The key of a mark's place in that chat ([stroom.ai.impl.tools.ChatPlace#now()]): where a form was answered.
    static final String PLACE = "place";

    /// The key a table shown in the chat is told apart by, before its digest.
    static final String TABLE_KEY = "table";

    /// How long a table shown stays in view for the form that follows it: past it, the table is shown again first.
    static final long SHOWN_FRESH_MS = 90_000;

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ShownAgain.class);

    private static final String DIGEST = "digest";
    private static final String AT = "at";
    private static final String ASKED_BY = "asked_by";

    private static final long MS_A_SECOND = 1_000L;
    private static final long SECONDS_A_MINUTE = 60L;
    private static final long SECONDS_AN_HOUR = 3_600L;

    private ShownAgain() {
        // Static methods only.
    }

    /// @param shownAtMs When the table was shown, in epoch milliseconds (stamped just before its result returned).
    /// @param startedMs When the call that would ask the form started, before its own work.
    /// @return True if the table was shown within [#SHOWN_FRESH_MS] of the call's start, however long its work takes.
    static boolean fresh(final long shownAtMs, final long startedMs) {
        return startedMs - shownAtMs <= SHOWN_FRESH_MS;
    }

    /// @param shownAtMs When the table was shown, in epoch milliseconds.
    /// @param startedMs When the call that would ask the form started.
    /// @return How long before the call's start the table was shown, where that was longer ago than
    /// [#SHOWN_FRESH_MS]; else empty.
    static Optional<Long> late(final long shownAtMs, final long startedMs) {
        final long elapsed = startedMs - shownAtMs;
        return elapsed > SHOWN_FRESH_MS
                ? Optional.of(elapsed)
                : Optional.empty();
    }

    /// @param elapsedMs The time from the table's showing to the confirming call's start, in milliseconds.
    /// @param freshMs   The most that time may be for the form to follow, in milliseconds.
    /// @param confirm   The confirming call to make again, e.g. `catalogue_event_types build=X confirm=true`.
    /// @return One sentence, ending in a space, saying why the table is shown again, e.g. `Shown again: 4 min 10 s
    /// passed since it was shown, more than 90 s; show it and call X straight after, in the same turn. `
    static String why(final long elapsedMs, final long freshMs, final String confirm) {
        return "Shown again: " + duration(elapsedMs) + " passed since it was shown, more than "
               + freshMs / MS_A_SECOND + " s; show it and call " + confirm + " straight after, in the same turn. ";
    }

    /// Shows a table in Stroom AI's chat, as it is, right above the form the call asks next, once for the call (the
    /// chat making the call again with the form's answer, or the call asking the form again, doesn't show it twice).
    ///
    /// @param call    The call asking the form.
    /// @param context Its context.
    /// @param table   The table, as the tool built it.
    /// @return True if the chat shows it now, so the form is to be asked in this call; false where nothing can be
    /// shown (a client over /mcp, or a chat the user is away from), so the table goes back in the result.
    static boolean shownInChat(final ToolCall call, final ToolCallContext context, final String table) {
        return context.userQuestions().show(call.name(), call.id(), TABLE_KEY + "-" + Consent.reviewId(table),
                table);
    }

    /// As [#shownInChat(ToolCall, ToolCallContext, String)], the table told apart by what it is about rather than
    /// by its text, where that may differ each time the call is made (values counted as far as the call's time let
    /// them be, say): the chat making the call again with the form's answer doesn't show it twice.
    ///
    /// @param call    The call asking the form.
    /// @param context Its context.
    /// @param table   The table, as the tool built it.
    /// @param keyedBy What the table is about, the same each time the call shows it.
    /// @return True if the chat shows it now, so the form is to be asked in this call; false where nothing can be
    /// shown.
    static boolean shownInChat(final ToolCall call,
                               final ToolCallContext context,
                               final String table,
                               final String keyedBy) {
        return context.userQuestions().show(call.name(), call.id(), TABLE_KEY + "-" + Consent.reviewId(keyedBy),
                table);
    }

    /// @param context The call's context.
    /// @param records The build records, or null.
    /// @param build   The build, or null.
    /// @return True where a form's detail can be shown before it ([#showFirst]): in Stroom AI's chat, or for a client
    /// over /mcp with a build to keep the table's mark in. False elsewhere, so the form says its detail itself.
    static boolean canShowFirst(final ToolCallContext context, final BuildRecords records, final String build) {
        return context.userQuestions().canShow() || (records != null && NullSafe.isNonBlankString(build));
    }

    /// A short form's detail (the fields it is about, their values, why one option is recommended) shown before it,
    /// never inside it (decided by the user 2026-12-17: form wording short and concise, supporting detail in the
    /// chat before the form). The same mechanism as the EventSource and wrapper tables: in Stroom AI's chat the
    /// detail is shown there now and the form is asked in this call ([#shownInChat]); for a client over /mcp the
    /// detail goes back in a `needs_showing` result, and the form follows on the next call made within
    /// [#SHOWN_FRESH_MS] of it (else it is shown again first, saying why). Only where [#canShowFirst].
    ///
    /// @param call      The call asking the form.
    /// @param context   Its context.
    /// @param records   The build records, keeping the detail's mark for a client over /mcp.
    /// @param build     The build.
    /// @param key       The mark's key in the build's draft choices, one for each form, e.g. `domain_split_shown`.
    /// @param detail    The detail, as Markdown (a table, a line or two under it).
    /// @param startedMs When the call started, before its own work, in epoch milliseconds.
    /// @param form      What the call made again asks, for the agent, e.g. `a short form asks the user whether to
    ///                  split the domain off the users' Ids.`
    /// @return The result showing the detail, the call to stop there; empty where the form is to be asked now.
    @SuppressWarnings("checkstyle:ParameterNumber")
    static Optional<Map<String, Object>> showFirst(final ToolCall call,
                                                   final ToolCallContext context,
                                                   final BuildRecords records,
                                                   final String build,
                                                   final String key,
                                                   final String detail,
                                                   final long startedMs,
                                                   final String form) {
        if (context.userQuestions().canShow()) {
            shownInChat(call, context, detail);
            return Optional.empty();
        }
        if (records == null || NullSafe.isBlankString(build)) {
            return Optional.empty();
        }
        final String digest = Consent.reviewId(build + "\n" + detail);
        final Map<String, Object> mark = markOf(records, build, key);
        final boolean same = digest.equals(mark.get(DIGEST)) && mark.get(AT) instanceof Number;
        if (same && (Objects.equals(call.id(), mark.get(ASKED_BY))
                     || fresh(((Number) mark.get(AT)).longValue(), startedMs))) {
            // The call asking the form, kept with the mark: made again with the answer, the detail is in view.
            if (call.id() != null && !call.id().equals(mark.get(ASKED_BY))) {
                final Map<String, Object> asking = new LinkedHashMap<>(mark);
                asking.put(ASKED_BY, call.id());
                remember(records, build, key, asking);
            }
            return Optional.empty();
        }
        final String again = call.name() + " again with the same arguments";
        final String why = same
                ? late(((Number) mark.get(AT)).longValue(), startedMs)
                        .map(elapsed -> why(elapsed, SHOWN_FRESH_MS, again))
                        .orElse("")
                : "";
        final Map<String, Object> showing = new LinkedHashMap<>();
        showing.put("status", "needs_showing");
        showing.put("table", detail);
        showing.put("hint", why + "Show the table to the user in your reply, as it is, whole (Markdown: don't "
                            + "shorten, restyle or summarise it), then, in the same turn and without waiting for a "
                            + "reply (the form is what asks the user), call " + again + ": " + form);
        final Map<String, Object> next = new LinkedHashMap<>();
        next.put("tool", call.name());
        next.put("arguments", JsonValues.mapOrEmpty(AbstractBuiltInTool.argsMap(call)));
        next.put("then", "asks the user in a short form");
        showing.put("next", next);
        final Map<String, Object> marked = new LinkedHashMap<>();
        marked.put(DIGEST, digest);
        // Marked as late as can be, right before the result goes back.
        marked.put(AT, System.currentTimeMillis());
        remember(records, build, key, marked);
        return Optional.of(showing);
    }

    /// A short form's message, its detail shown before it ([#showFirst]) where that can be done ([#canShowFirst]),
    /// else the long message, its detail in it (decided by the user 2026-12-17: form wording short, supporting detail
    /// in the chat before the form, never inside it). With no build records given, only Stroom AI's chat shows the
    /// detail first; a client over /mcp is asked the long message.
    ///
    /// @param call         The call asking the form.
    /// @param context      Its context.
    /// @param records      The build records, keeping the detail's mark for a client over /mcp, or null.
    /// @param build        The build, or null.
    /// @param key          The mark's key in the build's draft choices, e.g. `start_shown`, or null with no records.
    /// @param detail       The detail, as Markdown.
    /// @param startedMs    When the call started, before its own work, in epoch milliseconds.
    /// @param form         What the call made again asks, for the agent.
    /// @param shortMessage The form's message where its detail is shown first.
    /// @param longMessage  The form's message with its detail in it.
    /// @return The message to ask, or the result showing the detail first (the call to stop there).
    @SuppressWarnings("checkstyle:ParameterNumber")
    static Asking asking(final ToolCall call,
                         final ToolCallContext context,
                         final BuildRecords records,
                         final String build,
                         final String key,
                         final String detail,
                         final long startedMs,
                         final String form,
                         final String shortMessage,
                         final String longMessage) {
        if (NullSafe.isBlankString(detail) || !context.userQuestions().canAsk()
            || !canShowFirst(context, records, build)) {
            return new Asking(null, longMessage);
        }
        if (context.userQuestions().canShow()) {
            return shownInChat(call, context, detail, key == null
                    ? detail
                    : key + "\n" + detail)
                    ? new Asking(null, shortMessage)
                    : new Asking(null, longMessage);
        }
        return new Asking(showFirst(call, context, records, build, key, detail, startedMs, form).orElse(null),
                shortMessage);
    }

    private static Map<String, Object> markOf(final BuildRecords records, final String build, final String key) {
        try {
            return records.draftChoice(build, key).map(JsonValues::mapOrEmpty).orElse(Map.of());
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't read build {}'s {}: {}", build, key, e.getMessage()));
            return Map.of();
        }
    }

    private static void remember(final BuildRecords records,
                                 final String build,
                                 final String key,
                                 final Map<String, Object> mark) {
        try {
            records.rememberDraftChoice(build, key, mark);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't keep build {}'s {}: {}", build, key, e.getMessage()));
        }
    }

    /// @param context The call's context.
    /// @return Where Stroom AI's chat stands at the call, to keep in a table's mark ([#CHAT], [#PLACE]); empty where
    /// it isn't known (a client over /mcp).
    static Map<String, Object> placeOf(final ToolCallContext context) {
        final OptionalLong place = context.chatPlace().now();
        final Map<String, Object> out = new LinkedHashMap<>();
        if (place.isPresent() && context.session() != null) {
            out.put(CHAT, context.session().id());
            out.put(PLACE, place.getAsLong());
        }
        return out;
    }

    /// @param context The call's context.
    /// @param chat    The session a form was answered in, from its mark, or null.
    /// @param place   Where that chat stood when it was answered, from its mark, or null.
    /// @return True if the agent has to answer in the chat before going on: the call is in Stroom AI's chat, the
    /// form was answered there, and the agent hasn't written to the user since. False where it can't be told.
    static boolean notRepliedInChat(final ToolCallContext context, final Object chat, final Object place) {
        return context.chatPlace().now().isPresent()
               && context.session() != null
               && Objects.equals(context.session().id(), chat)
               && place instanceof final Number at
               && !context.chatPlace().repliedSince(at.longValue());
    }

    /// @param ms A duration in milliseconds.
    /// @return It readably, to the second (to the minute from an hour), e.g. `4 min 10 s`, `45 s`, `1 h 5 min`.
    static String duration(final long ms) {
        final long seconds = Math.max(0L, Math.round((double) ms / MS_A_SECOND));
        final long hours = seconds / SECONDS_AN_HOUR;
        final long minutes = seconds % SECONDS_AN_HOUR / SECONDS_A_MINUTE;
        final long rest = seconds % SECONDS_A_MINUTE;
        final List<String> parts = new ArrayList<>();
        if (hours > 0) {
            parts.add(hours + " h");
        }
        if (minutes > 0) {
            parts.add(minutes + " min");
        }
        if (hours == 0 && (rest > 0 || parts.isEmpty())) {
            parts.add(rest + " s");
        }
        return String.join(" ", parts);
    }

    /// What [#asking] settled.
    ///
    /// @param showing The result showing the detail first, the call to stop there; null where the form is asked now.
    /// @param message The form's message.
    record Asking(Map<String, Object> showing, String message) {

        /// @return True where the call stops to show the detail first ([#showing]).
        boolean showsFirst() {
            return showing != null;
        }
    }
}
