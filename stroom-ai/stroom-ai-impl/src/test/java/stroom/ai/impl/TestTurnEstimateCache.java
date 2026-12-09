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

package stroom.ai.impl;

import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.AiMessageType;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class TestTurnEstimateCache {

    private static final List<AiChatMessage> TURN = List.of(
            head(2, AiMessageType.TOOL_CALL, 10),
            head(3, AiMessageType.TOOL_RESULT, 500));

    @Test
    void aTurnIsWorkedOutOnceWhileItsMessagesStandAsTheyWere() {
        final TurnEstimateCache cache = new TurnEstimateCache();
        final AtomicInteger worked = new AtomicInteger();

        assertThat(cache.toolLogTokens(1, 1, TURN, () -> worked.incrementAndGet() * 100)).isEqualTo(100);
        assertThat(cache.toolLogTokens(1, 1, TURN, () -> worked.incrementAndGet() * 100)).isEqualTo(100);
        assertThat(worked).hasValue(1);

        // Another chat's turn, or another turn, is another value.
        assertThat(cache.toolLogTokens(2, 1, TURN, () -> worked.incrementAndGet() * 100)).isEqualTo(200);
        assertThat(cache.toolLogTokens(1, 4, TURN, () -> worked.incrementAndGet() * 100)).isEqualTo(300);
    }

    @Test
    void aTurnWhoseMessagesChangedIsWorkedOutAgain() {
        final TurnEstimateCache cache = new TurnEstimateCache();
        final AtomicInteger worked = new AtomicInteger();
        cache.toolLogTokens(1, 1, TURN, worked::incrementAndGet);

        // A result's text changed, so its token count did.
        cache.toolLogTokens(1, 1, List.of(TURN.get(0), head(3, AiMessageType.TOOL_RESULT, 501)),
                worked::incrementAndGet);
        // A message added.
        cache.toolLogTokens(1, 1, List.of(TURN.get(0), TURN.get(1), head(4, AiMessageType.TOOL_CALL, 0)),
                worked::incrementAndGet);
        // A message's type changed.
        cache.toolLogTokens(1, 1, List.of(TURN.get(0), head(3, AiMessageType.ERROR, 500)),
                worked::incrementAndGet);
        assertThat(worked).hasValue(4);
    }

    @Test
    void aDigestIsKeptForTheSettingItWasBuiltWith() {
        final TurnEstimateCache cache = new TurnEstimateCache();

        assertThat(cache.digest(1, 1, 10, TURN, () -> "ten rows")).isEqualTo("ten rows");
        assertThat(cache.digest(1, 1, 10, TURN, () -> "again")).isEqualTo("ten rows");
        assertThat(cache.digest(1, 1, 20, TURN, () -> "twenty rows")).isEqualTo("twenty rows");
        // Kept apart from the record of the turn's calls.
        assertThat(cache.toolLogTokens(1, 1, TURN, () -> 7)).isEqualTo(7);
    }

    @Test
    void aTurnForgottenIsWorkedOutAgain() {
        final TurnEstimateCache cache = new TurnEstimateCache();
        cache.toolLogTokens(1, 1, TURN, () -> 1);
        cache.digest(1, 1, 10, TURN, () -> "digest");
        cache.toolLogTokens(1, 5, TURN, () -> 5);

        cache.forgetTurn(1, 1);

        assertThat(cache.toolLogTokens(1, 1, TURN, () -> 2)).isEqualTo(2);
        assertThat(cache.digest(1, 1, 10, TURN, () -> "rebuilt")).isEqualTo("rebuilt");
        // Other turns are kept.
        assertThat(cache.toolLogTokens(1, 5, TURN, () -> 6)).isEqualTo(5);
    }

    @Test
    void theLeastRecentlyUsedAreDroppedBeyondTheLimit() {
        final TurnEstimateCache cache = new TurnEstimateCache();
        cache.toolLogTokens(1, 0, TURN, () -> -1);
        for (int turn = 1; turn <= TurnEstimateCache.MAX_ENTRIES + 10; turn++) {
            final int tokens = turn;
            cache.toolLogTokens(1, turn, TURN, () -> tokens);
            // Used again and again, so never the least recently used.
            cache.toolLogTokens(1, 0, TURN, () -> -2);
        }

        assertThat(cache.size()).isEqualTo(TurnEstimateCache.MAX_ENTRIES);
        assertThat(cache.toolLogTokens(1, 0, TURN, () -> -3)).isEqualTo(-1);
        assertThat(cache.toolLogTokens(1, 1, TURN, () -> 0)).isZero();
    }

    private static AiChatMessage head(final int id, final AiMessageType type, final int tokens) {
        return new AiChatMessage(id, 1, 0L, type, null, null, 1, tokens);
    }
}
