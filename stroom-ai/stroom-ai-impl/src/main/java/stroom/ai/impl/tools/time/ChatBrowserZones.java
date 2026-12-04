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

package stroom.ai.impl.tools.time;

import stroom.ai.impl.AiDao;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import jakarta.inject.Singleton;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/// The time zone of the browser each Stroom AI chat was last asked from, as the chat client sends it with each
/// question, for the tools' `local` time zone ([UserTimeZones]). Saved with the chat, so a run carried on after a
/// restart (e.g. from a form's or an approval's answer, which send no zone) still knows it, and held in memory on
/// the node, so a run's tools don't read it from the database on each call.
@Singleton
public class ChatBrowserZones {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(ChatBrowserZones.class);
    // The longest zone id kept: the database column's size.
    static final int MAX_LENGTH = 64;

    private final Map<Integer, String> zones = new ConcurrentHashMap<>();
    private AiDao aiDao;

    /// @param aiDao Saves each chat's zone with the chat. Optional: a module of the tools alone (e.g. in a test)
    ///              has no chat database, so its zones are held in memory only.
    @com.google.inject.Inject(optional = true)
    public void setAiDao(final AiDao aiDao) {
        this.aiDao = aiDao;
    }

    /// Records the zone a chat was asked from, saving it with the chat if it isn't the one already recorded.
    ///
    /// @param chatId The chat, or null for none (nothing is recorded).
    /// @param zoneId The browser's time zone id, or null/blank if the client didn't send one (the last one sent is
    ///               kept). One that isn't a valid zone id, or is longer than the database holds, is ignored.
    public void record(final Integer chatId, final String zoneId) {
        if (chatId == null || NullSafe.isBlankString(zoneId)) {
            return;
        }
        final String zone = zoneId.strip();
        if (!isValid(zone)) {
            LOGGER.debug("Ignoring browser time zone '{}' for chat {}: not a valid zone id", zone, chatId);
            return;
        }
        final String previous = zones.put(chatId, zone);
        if (aiDao != null && !zone.equals(previous)) {
            aiDao.setBrowserZone(chatId, zone);
        }
    }

    /// @param chatId The chat.
    /// @return The time zone id of the browser the chat was last asked from, or null if not known.
    public String get(final int chatId) {
        final String zone = zones.get(chatId);
        if (zone != null || aiDao == null) {
            return zone;
        }
        return aiDao.getBrowserZone(chatId)
                .filter(ChatBrowserZones::isValid)
                .map(saved -> {
                    zones.putIfAbsent(chatId, saved);
                    return saved;
                })
                .orElse(null);
    }

    /// Forgets the zones held in memory, as a restart of the node would; those saved with their chats are kept.
    /// For tests.
    public void clearCache() {
        zones.clear();
    }

    private static boolean isValid(final String zone) {
        if (zone.length() > MAX_LENGTH) {
            return false;
        }
        try {
            ZoneId.of(zone);
            return true;
        } catch (final DateTimeException e) {
            return false;
        }
    }
}
