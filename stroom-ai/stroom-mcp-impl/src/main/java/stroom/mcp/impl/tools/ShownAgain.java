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
import stroom.ai.impl.tools.FormText;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.NeedsShowing;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.sample.ToolJson;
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

/// A table shown to the user before its form. In Stroom AI's chat, while the user is watching it, the tool shows the
/// table in the chat itself and asks the form straight after, in the same call ([#shownInChat]: an agent given the
/// table in a `needs_showing` result may tell the user "the form is up" and end its turn before calling again for the
/// form, so no form would ever be shown). Elsewhere (a client over /mcp, whose agent shows the table) the table comes
/// back in the result, and the form follows on the next call if it starts within [#SHOWN_FRESH_MS] of the table being
/// shown; past it, the table is shown again first, saying why ([#why]: otherwise an agent may take the same table shown
/// again and again for forms not round-tripping in its client).
final class ShownAgain {

    /// The key of a mark's chat: the session a form was answered in.
    static final String CHAT = "chat";
    /// The key of a mark's place in that chat ([stroom.ai.impl.tools.ChatPlace#now()]): where a form was answered.
    static final String PLACE = "place";

    /// The key a table shown in the chat is told apart by, before its digest.
    static final String TABLE_KEY = "table";

    /// How long a table shown stays in view for the form that follows it: past it, the table is shown again first.
    static final long SHOWN_FRESH_MS = 90_000;
    // The key part of a detail's mark where it was shown joined to another table of the same call.
    private static final String JOINED = "joined";
    // The key part of a detail's mark where it was shown first on its own.
    private static final String SHOWN = "shown";
    // An argument a needs_showing result's next leaves out: an answer given in the chat, for a call asking no form.
    private static final String USER_ANSWER = DraftIndexMappingTool.USER_ANSWER_ARG;

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ShownAgain.class);

    /// The key of a mark's digest of the detail shown.
    static final String DIGEST = "digest";
    /// The key of when a mark's detail was shown, in epoch milliseconds.
    static final String AT = "at";
    /// The key of a mark's call asking the form.
    static final String ASKED_BY = "asked_by";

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

    /// A short form's detail (the fields it is about, their values, why one option is recommended) shown before it,
    /// never inside it, everywhere (one short form text for every client, its detail always shown first). In Stroom
    /// AI's chat the detail is shown there now and the form is asked in this call ([#shownInChat]); for a client over
    /// /mcp the detail goes back in a `needs_showing` result, and the form follows on the next call made within
    /// [#SHOWN_FRESH_MS] of it (else it is shown again first, saying why). The detail's mark is kept in the build's
    /// record under `key` where one is given; else in the MCP session's own state and, where the call names a build,
    /// that build's record too ([Consent#shownMarks(ToolCall, ToolCallContext, String)]: another MCP session of the
    /// same build finds it), so every form can show first.
    ///
    /// @param call      The call asking the form.
    /// @param context   Its context.
    /// @param consent   Keeps the detail's mark in the session where there is no build.
    /// @param records   The build records, keeping the detail's mark for a client over /mcp, or null.
    /// @param build     The build, or null.
    /// @param key       The mark's key in the build's draft choices, one for each form, e.g. `domain_split_shown`, or
    ///                  null with no build.
    /// @param detail    The detail, as Markdown (a table, a line or two under it).
    /// @param startedMs When the call started, before its own work, in epoch milliseconds.
    /// @param form      What the call made again asks, for the agent, e.g. `a short form asks the user whether to
    ///                  split the domain off the users' Ids.`
    /// @return The result showing the detail, the call to stop there; empty where the form is to be asked now.
    @SuppressWarnings("checkstyle:ParameterNumber")
    static Optional<Map<String, Object>> showFirst(final ToolCall call,
                                                   final ToolCallContext context,
                                                   final Consent consent,
                                                   final BuildRecords records,
                                                   final String build,
                                                   final String key,
                                                   final String detail,
                                                   final long startedMs,
                                                   final String form) {
        return showFirst(call, context, consent, records, build, key, detail, startedMs, form, form);
    }

    // As showFirst, the session's mark told apart by what the form asks (keyedBy) as well as the detail shown, never by
    // the call's arguments: a call made again for its form with an argument added that changes nothing shown (an
    // ignored user_answer), or one dropped, would otherwise never find its mark and be stopped again and again.
    @SuppressWarnings("checkstyle:ParameterNumber")
    private static Optional<Map<String, Object>> showFirst(final ToolCall call,
                                                           final ToolCallContext context,
                                                           final Consent consent,
                                                           final BuildRecords records,
                                                           final String build,
                                                           final String key,
                                                           final String detail,
                                                           final long startedMs,
                                                           final String form,
                                                           final String keyedBy) {
        final String shown = FormText.forChat(detail);
        if (context.userQuestions().canShow()) {
            shownInChat(call, context, shown, key == null
                    ? shown
                    : key + "\n" + shown);
            return Optional.empty();
        }
        final boolean inBuild = records != null && NullSafe.isNonBlankString(build) && key != null;
        final Marks marks = inBuild
                ? buildMarks(records, build, key)
                : sessionMarks(call, context, consent, shown, keyedBy);
        final String digest = Consent.reviewId((inBuild
                ? build
                : "") + "\n" + shown);
        final Map<String, Object> mark = marks.read();
        final boolean same = digest.equals(mark.get(DIGEST)) && mark.get(AT) instanceof Number;
        if (same && (Objects.equals(call.id(), mark.get(ASKED_BY))
                     || fresh(((Number) mark.get(AT)).longValue(), startedMs))) {
            // The call asking the form, kept with the mark: made again with the answer, the detail is in view.
            if (call.id() != null && !call.id().equals(mark.get(ASKED_BY))) {
                final Map<String, Object> asking = new LinkedHashMap<>(mark);
                asking.put(ASKED_BY, call.id());
                marks.keep(asking);
            }
            return Optional.empty();
        }
        if (!inBuild && consent != null) {
            final Map<String, Object> joined = joinedMarks(call, context, consent, shown).read();
            if (digest.equals(joined.get(DIGEST)) && joined.get(AT) instanceof final Number at
                && fresh(at.longValue(), startedMs)) {
                // Shown joined to the table another stop of this call showed: the form is asked now (one stop).
                return Optional.empty();
            }
        }
        final String again = call.name() + " again with the same arguments";
        final String asks = NullSafe.nonBlankStringElse(form, "a short form asks the user.");
        final String why = same
                ? late(((Number) mark.get(AT)).longValue(), startedMs)
                        .map(elapsed -> why(elapsed, SHOWN_FRESH_MS, again))
                        .orElse("")
                : "";
        final Map<String, Object> showing = new LinkedHashMap<>();
        showing.put("status", "needs_showing");
        // Headed by what it is for, as the chat heads it (the marks are of the detail as given).
        showing.put("table", context.userQuestions().headed(shown));
        showing.put("hint", why + "Show the table to the user in your reply, as it is, whole (Markdown: don't "
                            + "shorten, restyle or summarise it), then, in the same turn and without waiting for a "
                            + "reply (the form is what asks the user), call " + again + ": " + sentence(asks) + " "
                            + noFormWaiting(call.name()));
        showing.put("next", sameCallAgain(call.name(), call));
        final Map<String, Object> marked = new LinkedHashMap<>();
        marked.put(DIGEST, digest);
        // Marked as late as can be, right before the result goes back.
        marked.put(AT, System.currentTimeMillis());
        marks.keep(marked);
        if (consent != null) {
            // The call stops here: the forms it asked are taken on the call made again, not asked again.
            consent.keepAnswers(call, context);
        }
        return Optional.of(showing);
    }

    // The text as a sentence, a full stop added where it ends without one.
    private static String sentence(final String text) {
        final String stripped = text.strip();
        return stripped.endsWith(".") || stripped.endsWith("?") || stripped.endsWith("!")
                ? stripped
                : stripped + ".";
    }

    /// @param tool The tool whose next call asks the form, e.g. `catalogue_event_types`.
    /// @return One sentence saying no form waits in Stroom, only the tool's next call in the same turn asks it (an
    /// agent told a form is asked may end its turn for the user to answer it "in Stroom").
    static String noFormWaiting(final String tool) {
        return "There is no form waiting in Stroom; only your next call of " + tool + ", in this same turn, asks it.";
    }

    /// The `next` of a `needs_showing` result: the same tool called again with the same arguments, then asking the
    /// user in a short form. A `user_answer` isn't repeated: it is only for a question asked in the chat, where no form
    /// can be, and a form follows here. An argument longer than [EventSourceStep#LONG_ARGUMENT] characters as JSON (a
    /// mapping, a sample) is given as [EventSourceStep#AS_IN_THIS_CALL], as a redraft's `next` gives it, for the agent
    /// to give again as it gave it: repeated whole, a mapping and its sample came back as a result of 397,000
    /// characters, kept whole as what the agent acts on.
    ///
    /// @param tool The tool to call again.
    /// @param call The call made.
    /// @return The `next`: `tool`, `arguments` (a long one as [EventSourceStep#AS_IN_THIS_CALL]) and `then`.
    static Map<String, Object> sameCallAgain(final String tool, final ToolCall call) {
        final Map<String, Object> arguments = new LinkedHashMap<>();
        AbstractBuiltInTool.argsMap(call).forEach((name, value) -> {
            if (!USER_ANSWER.equals(String.valueOf(name))) {
                final boolean isLong = ToolJson.dumps(value).length() > EventSourceStep.LONG_ARGUMENT;
                arguments.put(String.valueOf(name), isLong
                        ? EventSourceStep.AS_IN_THIS_CALL
                        : value);
            }
        });
        final Map<String, Object> next = new LinkedHashMap<>();
        next.put("tool", tool);
        next.put("arguments", arguments);
        next.put("then", "asks the user in a short form");
        return next;
    }

    /// Marks a detail as shown first now, over /mcp, in the MCP session (and the record of the build the call
    /// names), by the call's tool and the detail: for a detail joined to the table another stop of the same call
    /// shows, so that the call made again within [#SHOWN_FRESH_MS] asks its form at once ([#showFirst] finds the
    /// mark), the call stopping once.
    ///
    /// @param call    The call stopping to show the table the detail is joined to.
    /// @param context Its context.
    /// @param consent Keeps the mark in the session.
    /// @param detail  The detail, as Markdown, as [#showFirst] would be given it.
    static void markShown(final ToolCall call,
                          final ToolCallContext context,
                          final Consent consent,
                          final String detail) {
        final String shown = FormText.forChat(detail);
        final Map<String, Object> marked = new LinkedHashMap<>();
        marked.put(DIGEST, Consent.reviewId("\n" + shown));
        marked.put(AT, System.currentTimeMillis());
        joinedMarks(call, context, consent, shown).keep(marked);
    }

    /// Whether a detail was shown lately over /mcp ([#markShown]): within [#SHOWN_FRESH_MS] of the call's start, in
    /// the same MCP session or build, by a call of the same tool.
    ///
    /// @param call    The call.
    /// @param context Its context.
    /// @param consent Keeps the marks in the session.
    /// @param detail  The detail, as Markdown, as [#markShown] was given it.
    /// @return Whether it was shown lately.
    static boolean shownLately(final ToolCall call,
                               final ToolCallContext context,
                               final Consent consent,
                               final String detail) {
        final String shown = FormText.forChat(detail);
        final Map<String, Object> mark = joinedMarks(call, context, consent, shown).read();
        return Consent.reviewId("\n" + shown).equals(mark.get(DIGEST)) && mark.get(AT) instanceof final Number at
               && fresh(at.longValue(), context.startedMs());
    }

    // A detail's mark kept in the MCP session (and the record of the build the call names) where it was shown joined
    // to another table ([#markShown]): by the call's tool and the detail, not its arguments, as a call made again for
    // its form may add to them (the catalogue's catch-all, its reason given) and the user has seen the detail all the
    // same.
    private static Marks joinedMarks(final ToolCall call,
                                     final ToolCallContext context,
                                     final Consent consent,
                                     final String shown) {
        return consent.shownMarks(call, context, call.name() + "\n" + JOINED + "\n" + Consent.reviewId(shown));
    }

    // A detail's mark kept in the MCP session's own state (and the record of the build the call names), by the call's
    // tool, the detail and what its form asks, not by the call's arguments.
    private static Marks sessionMarks(final ToolCall call,
                                      final ToolCallContext context,
                                      final Consent consent,
                                      final String shown,
                                      final String keyedBy) {
        return consent.shownMarks(call, context, call.name() + "\n" + SHOWN + "\n"
                                                 + Consent.reviewId(shown + "\n" + NullSafe.string(keyedBy)));
    }

    /// A short form's one message, its detail shown before it ([#showFirst]). Where no form can be asked now, or
    /// there is no detail, nothing is shown and the message is given as it is.
    ///
    /// @param call      The call asking the form.
    /// @param context   Its context.
    /// @param consent   Keeps the detail's mark in the session where there is no build.
    /// @param records   The build records, keeping the detail's mark, or null.
    /// @param build     The build, or null.
    /// @param key       The mark's key in the build's draft choices, e.g. `start_shown`, or null with no build.
    /// @param detail    The detail, as Markdown.
    /// @param startedMs When the call started, before its own work, in epoch milliseconds.
    /// @param form      What the call made again asks, for the agent.
    /// @param message   The form's message, short: its detail is shown first.
    /// @return The message to ask, or the result showing the detail first (the call to stop there).
    @SuppressWarnings("checkstyle:ParameterNumber")
    static Asking asking(final ToolCall call,
                         final ToolCallContext context,
                         final Consent consent,
                         final BuildRecords records,
                         final String build,
                         final String key,
                         final String detail,
                         final long startedMs,
                         final String form,
                         final String message) {
        if (NullSafe.isBlankString(detail) || !context.userQuestions().canAsk()) {
            return new Asking(null, message);
        }
        return new Asking(showFirst(call, context, consent, records, build, key, detail, startedMs, form, message)
                .orElse(null), message);
    }

    /// As [#asking], with no build: the detail's mark kept in the session, the call's start its context's. Where
    /// the detail is to be shown first over /mcp, the call stops there: [NeedsShowing] is thrown, its result the
    /// call's.
    ///
    /// @param call    The call asking the form.
    /// @param context Its context.
    /// @param consent Keeps the detail's mark in the session.
    /// @param detail  The detail, as Markdown.
    /// @param form    What the call made again asks, for the agent, e.g. `a short form asks the user which streams
    ///                the survey reads.`
    /// @param message The form's message, short: its detail is shown first.
    /// @return The message to ask.
    /// @throws NeedsShowing where the detail goes back first, for the call made again to ask the form.
    static String message(final ToolCall call,
                          final ToolCallContext context,
                          final Consent consent,
                          final String detail,
                          final String form,
                          final String message) {
        final Asking asking = asking(call, context, consent, null, null, null, detail, context.startedMs(), form,
                message);
        if (asking.showsFirst()) {
            throw stop(context, asking.showing());
        }
        return asking.message();
    }

    /// @param context The call's context.
    /// @param showing The result showing a form's detail first.
    /// @return The stop to throw, kept with the call's questions too
    /// ([stroom.ai.impl.tools.UserQuestions#showingFirst]).
    static NeedsShowing stop(final ToolCallContext context, final Map<String, Object> showing) {
        final NeedsShowing stop = new NeedsShowing(showing);
        context.userQuestions().showingFirst(stop);
        return stop;
    }

    /// @param call The call.
    /// @return A digest of the call's arguments, the same however their keys are ordered.
    static String argumentsDigest(final ToolCall call) {
        return Consent.reviewId(ToolJson.dumpsSortedKeys(JsonValues.mapOrEmpty(AbstractBuiltInTool.argsMap(call))));
    }

    // A mark kept in the build's record, under its key in the build's draft choices.
    private static Marks buildMarks(final BuildRecords records, final String build, final String key) {
        return new Marks() {
            @Override
            public Map<String, Object> read() {
                try {
                    return records.draftChoice(build, key).map(JsonValues::mapOrEmpty).orElse(Map.of());
                } catch (final RuntimeException e) {
                    LOGGER.debug(() -> LogUtil.message("Couldn't read build {}'s {}: {}", build, key,
                            e.getMessage()));
                    return Map.of();
                }
            }

            @Override
            public void keep(final Map<String, Object> mark) {
                try {
                    records.rememberDraftChoice(build, key, mark);
                } catch (final RuntimeException e) {
                    LOGGER.debug(() -> LogUtil.message("Couldn't keep build {}'s {}: {}", build, key,
                            e.getMessage()));
                }
            }
        };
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

    /// Where a detail shown first is marked: its digest ([#DIGEST]), when it was shown ([#AT]) and the call asking
    /// its form ([#ASKED_BY]).
    interface Marks {

        /// @return The mark, empty where there is none.
        Map<String, Object> read();

        /// @param mark The mark to keep, over any kept before.
        void keep(Map<String, Object> mark);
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
