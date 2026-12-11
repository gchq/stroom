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
import stroom.ai.impl.tools.ToolSession;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.LongSupplier;

/// The annotation proposals put to the user in each session, by the digest of the summary shown (every row, event
/// and text the proposal writes): when it was shown and where Stroom AI's chat stood then, the call that asked its
/// form, and the changes the user typed in the form instead of approving. A summary not right above its form is
/// shown again first, as the catalogue's sets are ([ShownAgain]): in the chat, one with anything said since; over
/// /mcp, one shown long ago.
@Singleton
class AnnotationProposals {

    /// How long a summary shown stays in view for its form: past it, the summary is shown again first.
    static final long SHOWN_FRESH_MS = ShownAgain.SHOWN_FRESH_MS;
    // The most sessions kept; the oldest are dropped past it.
    private static final int SESSIONS_KEPT = 1_000;
    // The most proposals kept a session.
    private static final int PROPOSALS_KEPT = 50;

    private final LongSupplier clock;
    private final Map<String, Map<String, Mark>> sessions = new LinkedHashMap<>();

    @Inject
    AnnotationProposals() {
        this(System::currentTimeMillis);
    }

    /// @param clock The time now, in epoch milliseconds.
    AnnotationProposals(final LongSupplier clock) {
        this.clock = clock;
    }

    /// Marks a summary as shown to the user now.
    ///
    /// @param context The call showing it.
    /// @param digest  The summary's digest.
    synchronized void shown(final ToolCallContext context, final String digest) {
        marks(context.session()).put(digest, new Mark(clock.getAsLong(), ShownAgain.placeOf(context), null, null,
                Map.of()));
    }

    /// @return The time now, in epoch milliseconds, by this clock: a call's start, taken before its own work.
    long now() {
        return clock.getAsLong();
    }

    /// @param context   The call about to ask the summary's form.
    /// @param digest    A summary's digest.
    /// @param callId    That call's id, or null.
    /// @param startedMs When that call started ([#now]), before its own work.
    /// @return True if this call asked its form already (the chat making the call again with the answer, however
    /// long the user took); else, in Stroom AI's chat, if the summary was shown with nothing said since; over /mcp,
    /// if it was shown within [#SHOWN_FRESH_MS] of the call's start (however long its own work took).
    synchronized boolean freshlyShown(final ToolCallContext context,
                                      final String digest,
                                      final String callId,
                                      final long startedMs) {
        final Mark mark = marks(context.session()).get(digest);
        if (mark == null) {
            return false;
        }
        if (callId != null && callId.equals(mark.askedBy())) {
            return true;
        }
        return ShownAgain.quietInChat(context, mark.shownIn().get(ShownAgain.CHAT),
                        mark.shownIn().get(ShownAgain.PLACE), callId)
                .orElseGet(() -> ShownAgain.fresh(mark.shownAt(), startedMs));
    }

    /// @param context   The call asking the summary's form.
    /// @param digest    A summary's digest.
    /// @param callId    That call's id, or null.
    /// @param startedMs When that call started ([#now]).
    /// @param confirm   The confirming call to make again.
    /// @return Why this summary, shown before, is shown again ([ShownAgain]): in Stroom AI's chat, something said
    /// since; over /mcp, how long ago it was shown, where that was longer ago than [#SHOWN_FRESH_MS]. Empty where
    /// it was never shown, or shown lately.
    synchronized Optional<String> whyShownAgain(final ToolCallContext context,
                                                final String digest,
                                                final String callId,
                                                final long startedMs,
                                                final String confirm) {
        final Mark mark = marks(context.session()).get(digest);
        if (mark == null || mark.shownAt() == 0) {
            return Optional.empty();
        }
        if (ShownAgain.quietInChat(context, mark.shownIn().get(ShownAgain.CHAT), mark.shownIn().get(ShownAgain.PLACE),
                callId).isPresent()) {
            return Optional.of(ShownAgain.movedOn());
        }
        final boolean shownByChat = context.session() != null && context.session().isChat();
        return ShownAgain.late(mark.shownAt(), startedMs)
                .map(elapsed -> ShownAgain.why(elapsed, SHOWN_FRESH_MS, confirm, shownByChat));
    }

    /// Marks the summary's form as asked by a call.
    ///
    /// @param session The session.
    /// @param digest  The summary's digest.
    /// @param callId  The call, or null.
    synchronized void asked(final ToolSession session, final String digest, final String callId) {
        final Mark mark = marks(session).get(digest);
        if (mark != null && callId != null) {
            marks(session).put(digest, new Mark(mark.shownAt(), mark.shownIn(), callId, mark.changes(),
                    mark.changedIn()));
        }
    }

    /// Keeps what the user typed in the form instead of approving it, and where Stroom AI's chat stood then.
    ///
    /// @param context The call whose form they typed in.
    /// @param digest  The summary's digest.
    /// @param changes Their words.
    synchronized void changesAsked(final ToolCallContext context, final String digest, final String changes) {
        marks(context.session()).put(digest, new Mark(0, Map.of(), null, changes, ShownAgain.placeOf(context)));
    }

    /// @param session The session.
    /// @param digest  A summary's digest.
    /// @return What the user typed in its form instead of approving it, until it is put to them again.
    synchronized Optional<String> changes(final ToolSession session, final String digest) {
        return Optional.ofNullable(marks(session).get(digest)).map(Mark::changes);
    }

    /// @param context The call going on from what the user typed in the summary's form.
    /// @param digest  The summary's digest.
    /// @return True if the agent has to answer them in Stroom AI's chat first: they typed it there, and nothing has
    /// been written to them since (decided by the user 2026-12-11, as for the catalogue's sets).
    synchronized boolean notAnswered(final ToolCallContext context, final String digest) {
        final Mark mark = marks(context.session()).get(digest);
        return mark != null && mark.changes() != null
               && ShownAgain.notRepliedInChat(context, mark.changedIn().get(ShownAgain.CHAT),
                mark.changedIn().get(ShownAgain.PLACE));
    }

    /// Forgets a proposal: written, or to be put to the user afresh.
    ///
    /// @param session The session.
    /// @param digest  The summary's digest.
    synchronized void forget(final ToolSession session, final String digest) {
        marks(session).remove(digest);
    }

    private Map<String, Mark> marks(final ToolSession session) {
        final String key = session == null
                ? ""
                : session.kind() + ":" + session.id();
        final Map<String, Mark> marks = sessions.computeIfAbsent(key, ignored -> new LinkedHashMap<>());
        if (sessions.size() > SESSIONS_KEPT) {
            sessions.remove(sessions.keySet().iterator().next());
        }
        if (marks.size() > PROPOSALS_KEPT) {
            marks.remove(marks.keySet().iterator().next());
        }
        return marks;
    }


    // --------------------------------------------------------------------------------


    /// A proposal put to the user.
    ///
    /// @param shownAt   When its summary was shown, in epoch milliseconds; 0 when it wasn't.
    /// @param shownIn   Where Stroom AI's chat stood then ([ShownAgain#placeOf]); empty over /mcp.
    /// @param askedBy   The call that asked its form, or null.
    /// @param changes   What the user typed in its form instead of approving it, or null.
    /// @param changedIn Where Stroom AI's chat stood when they typed it; empty over /mcp.
    private record Mark(long shownAt,
                        Map<String, Object> shownIn,
                        String askedBy,
                        String changes,
                        Map<String, Object> changedIn) {

    }
}
