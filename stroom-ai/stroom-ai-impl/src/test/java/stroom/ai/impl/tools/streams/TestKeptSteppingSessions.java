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
import stroom.ai.impl.tools.streams.KeptSteppingSessions.Place;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestKeptSteppingSessions {

    private static final ToolSession CHAT = ToolSession.chat(12);
    private static final ToolSession OTHER_CHAT = ToolSession.chat(13);
    private static final Place PLACE = new Place(CHAT, "p-1", 7, null);

    private Instant now = Instant.parse("2026-12-03T10:00:00Z");
    // The most sessions kept on the node, read at each keep.
    private int nodeCap = 4;
    private final KeptSteppingSessions kept = new KeptSteppingSessions(() -> now, () -> nodeCap);
    // The sessions ended, in order.
    private final List<String> ended = new ArrayList<>();

    @Test
    void aSessionKeptIsTakenBackOnceForTheSamePlace() {
        assertThat(kept.keep(PLACE, "s1", end("s1"))).isTrue();

        assertThat(uuid(kept.take(PLACE))).contains("s1");
        // The walk that took it owns it now.
        assertThat(uuid(kept.take(PLACE))).isEmpty();
        assertThat(ended).isEmpty();
    }

    @Test
    void aSessionIsNotTakenForAnotherPlace() {
        kept.keep(PLACE, "s1", end("s1"));

        assertThat(uuid(kept.take(new Place(CHAT, "p-1", 8, null)))).isEmpty();
        assertThat(uuid(kept.take(new Place(CHAT, "p-2", 7, null)))).isEmpty();
        assertThat(uuid(kept.take(new Place(CHAT, "p-1", 7, "Context")))).isEmpty();
        assertThat(uuid(kept.take(new Place(OTHER_CHAT, "p-1", 7, null)))).isEmpty();
        assertThat(ended).isEmpty();
        assertThat(uuid(kept.take(PLACE))).contains("s1");
    }

    @Test
    void aSessionNotTakenBackWithinTheIdleExpiryIsEnded() {
        kept.keep(PLACE, "s1", end("s1"));
        now = now.plus(KeptSteppingSessions.IDLE_EXPIRY).minusSeconds(1);
        assertThat(kept.places()).containsExactly(PLACE);

        now = now.plus(Duration.ofSeconds(2));

        assertThat(uuid(kept.take(PLACE))).isEmpty();
        assertThat(ended).containsExactly("s1");
    }

    @Test
    void anIdleSessionIsEndedWhenAnotherIsKept() {
        kept.keep(PLACE, "s1", end("s1"));
        now = now.plus(KeptSteppingSessions.IDLE_EXPIRY).plusSeconds(1);

        kept.keep(new Place(OTHER_CHAT, "p-1", 7, null), "s2", end("s2"));

        assertThat(ended).containsExactly("s1");
        assertThat(kept.places()).containsExactly(new Place(OTHER_CHAT, "p-1", 7, null));
    }

    @Test
    void aToolSessionKeepsAtMostItsCapTheOldestEndedFirst() {
        final Place second = new Place(CHAT, "p-1", 8, null);
        final Place third = new Place(CHAT, "p-1", 9, null);
        final Place othersOwn = new Place(OTHER_CHAT, "p-1", 7, null);
        kept.keep(PLACE, "s1", end("s1"));
        now = now.plusSeconds(1);
        kept.keep(othersOwn, "o1", end("o1"));
        now = now.plusSeconds(1);
        kept.keep(second, "s2", end("s2"));
        now = now.plusSeconds(1);

        kept.keep(third, "s3", end("s3"));

        assertThat(KeptSteppingSessions.MAX_PER_SESSION).isEqualTo(2);
        assertThat(ended).containsExactly("s1");
        assertThat(kept.places()).containsExactlyInAnyOrder(othersOwn, second, third);
    }

    @Test
    void theNodeKeepsAtMostItsCapTheOldestEndedFirstWhoeverKeptIt() {
        // Ended each by its own end, as the user whose session it is.
        final List<Place> places = new ArrayList<>();
        for (int i = 0; i < nodeCap + 1; i++) {
            final Place place = new Place(ToolSession.chat(100 + i), "p-1", 7, null);
            places.add(place);
            kept.keep(place, "n" + i, end("n" + i));
            now = now.plusSeconds(1);
        }

        assertThat(ended).containsExactly("n0");
        assertThat(kept.places()).containsExactlyInAnyOrderElementsOf(places.subList(1, places.size()));

        kept.keep(PLACE, "s1", end("s1"));
        assertThat(ended).containsExactly("n0", "n1");
    }

    @Test
    void theNodesCapIsReadAtEachKeepSoItFallsAndRisesWithTheSpace() {
        final Place second = new Place(OTHER_CHAT, "p-1", 7, null);
        kept.keep(PLACE, "s1", end("s1"));
        now = now.plusSeconds(1);
        kept.keep(second, "s2", end("s2"));
        now = now.plusSeconds(1);

        // Room for one now: the oldest is ended.
        nodeCap = 1;
        kept.keep(new Place(ToolSession.chat(100), "p-1", 7, null), "s3", end("s3"));

        assertThat(ended).containsExactly("s1", "s2");
        nodeCap = 3;
        kept.keep(PLACE, "s4", end("s4"));
        assertThat(ended).containsExactly("s1", "s2");
        assertThat(kept.places()).hasSize(2);
    }

    @Test
    void withNoRoomOnTheNodeNoSessionIsKeptNotEvenTheWalksOwn() {
        kept.keep(new Place(OTHER_CHAT, "p-1", 7, null), "o1", end("o1"));
        now = now.plusSeconds(1);
        nodeCap = 0;
        assertThat(kept.keepsNone()).isTrue();

        assertThat(kept.keep(PLACE, "s1", end("s1"))).isFalse();

        assertThat(ended).containsExactly("o1", "s1");
        assertThat(kept.places()).isEmpty();

        // Space freed: kept again.
        nodeCap = 2;
        assertThat(kept.keepsNone()).isFalse();
        assertThat(kept.keep(PLACE, "s2", end("s2"))).isTrue();
        assertThat(uuid(kept.take(PLACE))).contains("s2");
    }

    @Test
    void keepingAnotherSessionForAPlaceEndsTheOneItReplaces() {
        kept.keep(PLACE, "s1", end("s1"));

        kept.keep(PLACE, "s2", end("s2"));
        kept.keep(PLACE, "s2", end("s2"));

        assertThat(ended).containsExactly("s1");
        assertThat(uuid(kept.take(PLACE))).contains("s2");
    }

    @Test
    void aSessionThatCannotBeEndedIsStillLetGo() {
        nodeCap = 0;

        kept.keep(PLACE, "s1", () -> {
            throw new IllegalStateException("gone");
        });

        assertThat(uuid(kept.take(PLACE))).isEmpty();
        assertThat(kept.places()).isEmpty();
    }

    @Test
    void aPlaceNeedsItsToolSession() {
        assertThatThrownBy(() -> new Place(null, "p-1", 7, null)).isInstanceOf(NullPointerException.class);
    }

    // Ends a session, saying so.
    private Runnable end(final String sessionUuid) {
        return () -> ended.add(sessionUuid);
    }

    private static Optional<String> uuid(final Optional<KeptSteppingSessions.Kept> taken) {
        return taken.map(KeptSteppingSessions.Kept::sessionUuid);
    }
}
