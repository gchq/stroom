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

import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;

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
}
