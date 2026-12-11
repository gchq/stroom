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

import stroom.ai.impl.tools.ToolCallContext;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;

/// Why a table the user was shown is shown again, as it is, before its confirmation form. Said in the result
/// (decided with the user 2026-12-07: an explanation, no fallback; seen in an external /mcp onboarding, where the
/// agent took the same table shown again and again for forms not round-tripping in its client).
///
/// In Stroom AI's chat, a form follows its table only when the table was shown earlier in the same turn with
/// nothing said between: no answer or interim reply, no question or steer from the user, no other form (decided by
/// the user 2026-12-11; seen in chat 220: the table shown, the agent's answer, the user's next question, then the
/// form 72 s later with no table in view). No time window there. A client over /mcp, whose conversation Stroom can't
/// read, has the time window ([#SHOWN_FRESH_MS]) from the call's start.
final class ShownAgain {

    /// The key of a mark's chat: the session the table was shown in.
    static final String CHAT = "chat";
    /// The key of a mark's place in that chat ([stroom.ai.impl.tools.ChatPlace#now()]).
    static final String PLACE = "place";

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

    /// @param elapsedMs   The time from the table's showing to the confirming call's start, in milliseconds.
    /// @param freshMs     The most that time may be for the form to follow, in milliseconds.
    /// @param confirm     The confirming call to make again, e.g. `catalogue_event_types build=X confirm=true`.
    /// @param shownByChat Whether Stroom AI's chat shows the table itself (its hint then says what to call).
    /// @return One sentence, ending in a space, saying why the table is shown again, e.g. `Shown again: 4 min 10 s
    /// passed since it was shown, more than 90 s; show it and call X straight after, in the same turn. `
    static String why(final long elapsedMs, final long freshMs, final String confirm, final boolean shownByChat) {
        final String why = "Shown again: " + duration(elapsedMs) + " passed since it was shown, more than "
                           + freshMs / MS_A_SECOND + " s";
        return shownByChat
                ? why + "; call " + confirm + " now, in this same turn, before replying. "
                : why + "; show it and call " + confirm + " straight after, in the same turn. ";
    }

    /// @return Why a table is shown again in Stroom AI's chat: something was said between it and its form.
    static String movedOn() {
        return "Shown again: the chat moved on since it was shown (a reply, a message or another form came between "
               + "it and its form). ";
    }

    /// @param confirm The confirming call, e.g. `catalogue_event_types build=X confirm=true`.
    /// @return The first words of a chat table's hint: call the form now, before any reply (seen twice in chat 220:
    /// the agent ended its turn after the table, saying "the form will ask you", and the user had nothing to answer).
    static String callNow(final String confirm) {
        return "Call " + confirm + " now, in this same turn, before replying to the user: they can't answer until "
               + "its form is up. ";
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

    /// @param context The confirming call's context.
    /// @param chat    The session a table was shown in, from its mark, or null.
    /// @param place   Where that chat stood when it was shown, from its mark, or null.
    /// @param callId  The confirming call's id, or null.
    /// @return Empty where the call's chat place isn't known (a client over /mcp: the time window decides); else
    /// true if the table was shown in this chat with nothing said since, but what the agent wrote alongside this
    /// call, and false otherwise (another chat, a table shown over /mcp, or something said between).
    static Optional<Boolean> quietInChat(final ToolCallContext context,
                                         final Object chat,
                                         final Object place,
                                         final String callId) {
        if (context.chatPlace().now().isEmpty() || context.session() == null) {
            return Optional.empty();
        }
        return Optional.of(Objects.equals(context.session().id(), chat)
                           && place instanceof final Number at
                           && context.chatPlace().quietSince(at.longValue(), callId));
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
