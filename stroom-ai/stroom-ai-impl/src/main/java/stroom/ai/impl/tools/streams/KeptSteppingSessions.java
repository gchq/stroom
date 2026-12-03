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
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Predicate;

/// Stepping sessions kept between the calls of a chat or MCP session, so a call cut by its time limit can be made
/// again and carry on: Stroom's stepping session goes on capturing the stream on its own thread after the call has
/// returned, and a step in the same session waits on that capture rather than starting another from the stream's
/// first part.
///
/// A session is kept for one place, a tool session's walk of one stream through one pipeline (and child stream), and
/// for the code it was stepped with. It is taken back by the next walk of the same place with the same code; a walk
/// with other code ends it. One not taken back within [#IDLE_EXPIRY] is ended, a tool session keeps at most
/// [#MAX_PER_SESSION] and the node at most [#MAX_ON_NODE], the oldest ended first, so captures don't pile up.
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
    /// The most sessions kept on this node, of every chat and MCP session.
    public static final int MAX_ON_NODE = 4;

    private final InstantSource clock;
    // Each kept session, by its place.
    private final Map<Place, Kept> kept = new LinkedHashMap<>();

    /// Kept by the system clock.
    @Inject
    public KeptSteppingSessions() {
        this(InstantSource.system());
    }

    /// @param clock The clock idle sessions are timed by, for tests.
    KeptSteppingSessions(final InstantSource clock) {
        this.clock = clock;
    }

    /// Takes back the session kept for a place, if it was kept for the same code; ends one kept for other code, and
    /// any kept past [#IDLE_EXPIRY].
    ///
    /// @param place Where the walk is.
    /// @param code  The code the walk steps with, by element id, or null for the saved code.
    /// @return The kept session, now the walk's to end or keep again, or empty to start a session.
    public Optional<Kept> take(final Place place, final Map<String, String> code) {
        final List<Kept> ended = new ArrayList<>();
        final Optional<Kept> taken;
        synchronized (this) {
            ended.addAll(expire());
            final Kept found = kept.remove(place);
            if (found == null) {
                taken = Optional.empty();
            } else if (found.codeDigest().equals(digest(code))) {
                taken = Optional.of(found);
            } else {
                // Stepped with other code now: the capture kept is of no use to it.
                ended.add(found);
                taken = Optional.empty();
            }
        }
        endAll(ended);
        return taken;
    }

    /// Keeps a walk's session for the next walk of the same place with the same code, ending the oldest past
    /// [#MAX_PER_SESSION] for the tool session and past [#MAX_ON_NODE] in all, and any kept past [#IDLE_EXPIRY].
    ///
    /// @param place       Where the walk was.
    /// @param code        The code it stepped with, by element id, or null for the saved code.
    /// @param sessionUuid Its stepping session.
    /// @param end         Ends the stepping session, as the user whose session it is.
    public void keep(final Place place,
                     final Map<String, String> code,
                     final String sessionUuid,
                     final Runnable end) {
        Objects.requireNonNull(sessionUuid, "sessionUuid");
        Objects.requireNonNull(end, "end");
        final List<Kept> ended = new ArrayList<>();
        synchronized (this) {
            ended.addAll(expire());
            final Kept replaced = kept.remove(place);
            if (replaced != null && !replaced.sessionUuid().equals(sessionUuid)) {
                ended.add(replaced);
            }
            kept.put(place, new Kept(sessionUuid, digest(code), clock.instant(), end));
            ended.addAll(oldestPast(MAX_PER_SESSION, other -> other.toolSession().equals(place.toolSession())));
            ended.addAll(oldestPast(MAX_ON_NODE, other -> true));
        }
        endAll(ended);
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

    // The code's SHA-256, by element id in order; empty code is the saved code, as null is.
    private static String digest(final Map<String, String> code) {
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (final Map.Entry<String, String> entry : new TreeMap<>(NullSafe.map(code)).entrySet()) {
                digest.update(entry.getKey().getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
                digest.update(NullSafe.string(entry.getValue()).getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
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
    /// @param codeDigest  The digest of the code it stepped with.
    /// @param keptAt      When it was kept.
    /// @param end         Ends it, as the user whose session it is.
    public record Kept(String sessionUuid, String codeDigest, Instant keptAt, Runnable end) {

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
