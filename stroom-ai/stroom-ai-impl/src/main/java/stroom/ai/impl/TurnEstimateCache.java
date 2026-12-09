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

import jakarta.inject.Singleton;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/// What the usage estimate ([ContextAssembler#estimateUsage(int)]) works out from the text of a finished turn's
/// messages, kept so that a chat polled every second reads that text once, not on every poll: the tokens of an
/// answered turn's one-line record of its tool calls, and a compacted turn's digest. Reading every tool result of a
/// chat on every poll ran a node out of memory (2026-12-09).
///
/// Each value is kept for a turn's messages as they stand (which they are, their types, and their token counts,
/// which change when a message's text does), so a turn changed, e.g. its digest written again, is worked out afresh. A
/// turn changed is also forgotten ([#forgetTurn(int, int)]), and the least recently used values are dropped beyond
/// [#MAX_ENTRIES], so the cache stays small.
@Singleton
public class TurnEstimateCache {

    /// The most values kept of each kind.
    static final int MAX_ENTRIES = 2_000;

    private final Map<TurnKey, Integer> toolLogTokens = lruMap();
    private final Map<TurnKey, String> digests = lruMap();

    /// @param chatId       The chat.
    /// @param turnId       The turn.
    /// @param turnMessages The turn's messages the value is worked out from, as they stand (text not needed).
    /// @param tokens       Works out the tokens of the turn's record of its tool calls, if they aren't kept.
    /// @return The tokens.
    public int toolLogTokens(final int chatId,
                             final int turnId,
                             final List<AiChatMessage> turnMessages,
                             final Supplier<Integer> tokens) {
        return get(toolLogTokens, TurnKey.of(chatId, turnId, 0, turnMessages), tokens);
    }

    /// @param chatId       The chat.
    /// @param turnId       The turn.
    /// @param maxRows      The digest's setting for results copied exactly, as a digest built differently is
    ///                     another value.
    /// @param turnMessages The turn's messages, as they stand (text not needed).
    /// @param digest       Reads or builds the turn's digest, if it isn't kept.
    /// @return The digest.
    public String digest(final int chatId,
                         final int turnId,
                         final int maxRows,
                         final List<AiChatMessage> turnMessages,
                         final Supplier<String> digest) {
        return get(digests, TurnKey.of(chatId, turnId, maxRows, turnMessages), digest);
    }

    /// Forgets what is kept for a turn, e.g. as one of its messages was changed or deleted.
    ///
    /// @param chatId The chat.
    /// @param turnId The turn.
    public void forgetTurn(final int chatId, final int turnId) {
        synchronized (this) {
            toolLogTokens.keySet().removeIf(key -> key.chatId() == chatId && key.turnId() == turnId);
            digests.keySet().removeIf(key -> key.chatId() == chatId && key.turnId() == turnId);
        }
    }

    /// @return How many values are kept, of both kinds.
    int size() {
        synchronized (this) {
            return toolLogTokens.size() + digests.size();
        }
    }

    private <T> T get(final Map<TurnKey, T> map, final TurnKey key, final Supplier<T> value) {
        synchronized (this) {
            final T kept = map.get(key);
            if (kept != null) {
                return kept;
            }
        }
        // Worked out outside the lock, as it reads the database: two polls at once may both work it out.
        final T worked = Objects.requireNonNull(value.get());
        synchronized (this) {
            map.put(key, worked);
        }
        return worked;
    }

    private static <T> Map<TurnKey, T> lruMap() {
        return new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(final Map.Entry<TurnKey, T> eldest) {
                return size() > MAX_ENTRIES;
            }
        };
    }


    // --------------------------------------------------------------------------------


    /// A turn, as its messages stand.
    ///
    /// @param chatId    The chat.
    /// @param turnId    The turn.
    /// @param variant   Anything else the value depends on, e.g. a setting, or 0.
    /// @param count     How many messages.
    /// @param latestId  The id of the latest of them.
    /// @param tokens    Their token counts, added up.
    /// @param shapeHash A hash of their ids and types.
    private record TurnKey(int chatId, int turnId, int variant, int count, int latestId, long tokens,
                           int shapeHash) {

        static TurnKey of(final int chatId,
                          final int turnId,
                          final int variant,
                          final List<AiChatMessage> messages) {
            int latestId = 0;
            long tokens = 0;
            int shapeHash = 1;
            for (final AiChatMessage message : messages) {
                latestId = Math.max(latestId, message.getId());
                tokens += Objects.requireNonNullElse(message.getTokenCount(), -1);
                shapeHash = 31 * (31 * shapeHash + message.getId())
                            + Objects.hashCode(message.getMessageType());
            }
            return new TurnKey(chatId, turnId, variant, messages.size(), latestId, tokens, shapeHash);
        }
    }
}
