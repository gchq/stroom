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

package stroom.ai.impl.tools.streams;

import stroom.ai.impl.tools.ToolSession;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.IntSupplier;
import java.util.function.Predicate;

/// Stepping sessions kept between the calls of a chat or MCP session, so a later call carries on in Stroom's capture
/// of a stream rather than capturing it again from its first part: Stroom's stepping session goes on capturing the
/// stream on its own thread after the call has returned, and a step in the same session waits on that capture (or
/// reads what it has stored) rather than starting another.
///
/// A session is kept for one place, a tool session's walk of one stream through one pipeline (and child stream),
/// after every walk of it, whether the walk found its records or was cut by the call's time, and whatever code it
/// stepped with: each step sends its code, and Stroom reprocesses a changed element's records from the capture it
/// has (measured 2026-12-04: 43 ms for an XSLT edit to a record in part 29 of a large stream). It is taken back by
/// the next walk of the same place. One not taken back within [#IDLE_EXPIRY] is ended, a tool session keeps at most
/// [#MAX_PER_SESSION] and the node at most its [SteppingNodeCap] (from the stepping store's free temp space, read at
/// each keep), the oldest ended first, so captures don't pile up; with no room for one, none is kept.
///
/// Each session is kept with what ends it, as the user whose session it is: Stroom ends only the user's own stepping
/// sessions (keyed by the very identity that made them), and reaps any left idle itself. A kept session's capture runs
/// as one of Stroom's own tasks (`Stepping capture`, `Stepping reprocess`), shown in Server Tasks, where it can be
/// terminated too.
@Singleton
public class KeptSteppingSessions {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(KeptSteppingSessions.class);

    /// How long a kept session waits to be taken back before it is ended: as long as Stroom keeps an idle stepping
    /// session by default.
    public static final Duration IDLE_EXPIRY = Duration.ofMinutes(10);
    /// The most sessions one chat or MCP session keeps.
    public static final int MAX_PER_SESSION = 2;
    /// What a stepping call says when the node has too little temp space to keep its sessions.
    public static final String LOW_TEMP_SPACE = "Low temp space on this node: stepping sessions aren't kept between "
                                                + "calls.";

    private final InstantSource clock;
    // The most sessions kept on this node now.
    private final IntSupplier nodeCap;
    // Each kept session, by its place.
    private final Map<Place, Kept> kept = new LinkedHashMap<>();

    /// Kept by the system clock, at most as many on the node as there is temp space for.
    ///
    /// @param nodeCap The most sessions kept on this node, read at each keep.
    @Inject
    public KeptSteppingSessions(final SteppingNodeCap nodeCap) {
        this(InstantSource.system(), nodeCap::get);
    }

    /// @param clock   The clock idle sessions are timed by, for tests.
    /// @param nodeCap The most sessions kept on this node, read at each keep.
    KeptSteppingSessions(final InstantSource clock, final IntSupplier nodeCap) {
        this.clock = clock;
        this.nodeCap = nodeCap;
    }

    /// Takes back the session kept for a place, and ends any kept past [#IDLE_EXPIRY].
    ///
    /// @param place Where the walk is.
    /// @return The kept session, now the walk's to end or keep again, or empty to start a session.
    public Optional<Kept> take(final Place place) {
        final List<Kept> ended = new ArrayList<>();
        final Optional<Kept> taken;
        synchronized (this) {
            ended.addAll(expire());
            taken = Optional.ofNullable(kept.remove(place));
        }
        endAll(ended);
        return taken;
    }

    /// Keeps a walk's session for the next walk of the same place, ending the oldest past [#MAX_PER_SESSION] for the
    /// tool session and past the node's cap in all (the walk's own too where the cap is 0), and any kept past
    /// [#IDLE_EXPIRY].
    ///
    /// @param place       Where the walk was.
    /// @param sessionUuid Its stepping session.
    /// @param end         Ends the stepping session, as the user whose session it is.
    /// @return True if the session is kept; false if it was ended at once, the node having no room for one.
    public boolean keep(final Place place,
                        final String sessionUuid,
                        final Runnable end) {
        Objects.requireNonNull(sessionUuid, "sessionUuid");
        Objects.requireNonNull(end, "end");
        final int onNode = Math.max(0, nodeCap.getAsInt());
        final List<Kept> ended = new ArrayList<>();
        final boolean keptNow;
        synchronized (this) {
            ended.addAll(expire());
            final Kept replaced = kept.remove(place);
            if (replaced != null && !replaced.sessionUuid().equals(sessionUuid)) {
                ended.add(replaced);
            }
            kept.put(place, new Kept(sessionUuid, clock.instant(), end));
            ended.addAll(oldestPast(MAX_PER_SESSION, other -> other.toolSession().equals(place.toolSession())));
            ended.addAll(oldestPast(onNode, other -> true));
            keptNow = kept.containsKey(place);
        }
        endAll(ended);
        return keptNow;
    }

    /// @return True if the node has too little temp space to keep any session now ([#LOW_TEMP_SPACE]).
    public boolean keepsNone() {
        return nodeCap.getAsInt() <= 0;
    }

    /// @return The places with a session kept, for tests.
    synchronized List<Place> places() {
        return List.copyOf(kept.keySet());
    }

    // Removes those kept too long, returning them to end.
    private List<Kept> expire() {
        final Instant oldest = clock.instant().minus(IDLE_EXPIRY);
        final List<Kept> expired = new ArrayList<>();
        kept.entrySet().removeIf(entry -> {
            if (entry.getValue().keptAt().isBefore(oldest)) {
                expired.add(entry.getValue());
                return true;
            }
            return false;
        });
        return expired;
    }

    // Removes the oldest of those at the places chosen past the most kept, returning them to end.
    private List<Kept> oldestPast(final int most, final Predicate<Place> chosen) {
        final List<Place> oldestFirst = kept.entrySet().stream()
                .filter(entry -> chosen.test(entry.getKey()))
                .sorted(Comparator.comparing(entry -> entry.getValue().keptAt()))
                .map(Map.Entry::getKey)
                .toList();
        final List<Kept> removed = new ArrayList<>();
        for (int i = 0; i < oldestFirst.size() - most; i++) {
            removed.add(kept.remove(oldestFirst.get(i)));
        }
        return removed;
    }

    private static void endAll(final List<Kept> ended) {
        for (final Kept one : ended) {
            one.endSession();
        }
    }


    // --------------------------------------------------------------------------------


    /// Where a walk is.
    ///
    /// @param toolSession     The chat or MCP session making the calls.
    /// @param pipelineUuid    The pipeline stepped.
    /// @param streamId        The stream walked.
    /// @param childStreamType The child stream stepped in place of the data, or null.
    public record Place(ToolSession toolSession, String pipelineUuid, long streamId, String childStreamType) {

        /// @param toolSession     The chat or MCP session making the calls.
        /// @param pipelineUuid    The pipeline stepped.
        /// @param streamId        The stream walked.
        /// @param childStreamType The child stream stepped in place of the data, or null.
        public Place {
            Objects.requireNonNull(toolSession, "toolSession");
        }
    }

    /// A kept session.
    ///
    /// @param sessionUuid The stepping session's id.
    /// @param keptAt      When it was kept.
    /// @param end         Ends it, as the user whose session it is.
    public record Kept(String sessionUuid, Instant keptAt, Runnable end) {

        /// Ends the stepping session, logging, not throwing, a failure: Stroom reaps it once idle.
        public void endSession() {
            try {
                end.run();
            } catch (final RuntimeException e) {
                LOGGER.debug("Unable to end kept stepping session {}", sessionUuid, e);
            }
        }
    }
}
