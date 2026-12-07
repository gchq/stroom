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

import stroom.ai.impl.tools.ToolSession;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.LongSupplier;

/// The annotation proposals put to the user in each session, by the digest of the summary shown: when it was
/// shown, the call that asked its form, and the changes the user typed in the form instead of approving. A summary
/// shown long ago is shown again before its form, as the catalogue's sets are.
@Singleton
class AnnotationProposals {

    /// How long a summary shown stays in view for its form: past it, the summary is shown again first.
    static final long SHOWN_FRESH_MS = 90_000;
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
    /// @param session The session.
    /// @param digest  The summary's digest.
    synchronized void shown(final ToolSession session, final String digest) {
        marks(session).put(digest, new Mark(clock.getAsLong(), null, null));
    }

    /// @return The time now, in epoch milliseconds, by this clock: a call's start, taken before its own work.
    long now() {
        return clock.getAsLong();
    }

    /// @param session   The session.
    /// @param digest    A summary's digest.
    /// @param callId    The call about to ask its form, or null.
    /// @param startedMs When that call started ([#now]), before its own work.
    /// @return True if the summary was shown within [#SHOWN_FRESH_MS] of the call's start (however long its own
    /// work took), or this call asked its form already (the chat making the call again with the answer, however
    /// long the user took).
    synchronized boolean freshlyShown(final ToolSession session,
                                      final String digest,
                                      final String callId,
                                      final long startedMs) {
        final Mark mark = marks(session).get(digest);
        if (mark == null) {
            return false;
        }
        if (callId != null && callId.equals(mark.askedBy())) {
            return true;
        }
        return startedMs - mark.shownAt() <= SHOWN_FRESH_MS;
    }

    /// @param session   The session.
    /// @param digest    A summary's digest.
    /// @param startedMs When the call asking its form started ([#now]).
    /// @return How long before that call's start this summary was shown, in milliseconds, where that was longer
    /// ago than [#SHOWN_FRESH_MS]; else empty (never shown, or shown lately).
    synchronized Optional<Long> shownAgo(final ToolSession session, final String digest, final long startedMs) {
        final Mark mark = marks(session).get(digest);
        if (mark == null || startedMs - mark.shownAt() <= SHOWN_FRESH_MS) {
            return Optional.empty();
        }
        return Optional.of(startedMs - mark.shownAt());
    }

    /// Marks the summary's form as asked by a call.
    ///
    /// @param session The session.
    /// @param digest  The summary's digest.
    /// @param callId  The call, or null.
    synchronized void asked(final ToolSession session, final String digest, final String callId) {
        final Mark mark = marks(session).get(digest);
        if (mark != null && callId != null) {
            marks(session).put(digest, new Mark(mark.shownAt(), callId, mark.changes()));
        }
    }

    /// Keeps what the user typed in the form instead of approving it.
    ///
    /// @param session The session.
    /// @param digest  The summary's digest.
    /// @param changes Their words.
    synchronized void changesAsked(final ToolSession session, final String digest, final String changes) {
        marks(session).put(digest, new Mark(0, null, changes));
    }

    /// @param session The session.
    /// @param digest  A summary's digest.
    /// @return What the user typed in its form instead of approving it, until it is put to them again.
    synchronized Optional<String> changes(final ToolSession session, final String digest) {
        return Optional.ofNullable(marks(session).get(digest)).map(Mark::changes);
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
    /// @param shownAt When its summary was shown, in epoch milliseconds.
    /// @param askedBy The call that asked its form, or null.
    /// @param changes What the user typed in its form instead of approving it, or null.
    private record Mark(long shownAt, String askedBy, String changes) {

    }
}
