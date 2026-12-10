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


package stroom.ai.impl.downloads;

import stroom.ai.impl.ToolResultRecord;
import stroom.ai.shared.AiChatMessage;
import stroom.ai.shared.AiMessageType;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/// Finds the files offered for download in a chat's messages: each offer is kept with the result of the
/// `offer_downloads` call that made it ([ToolResultRecord#downloads()]), and nowhere else.
public final class DownloadOffers {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(DownloadOffers.class);
    private static final String DOWNLOADS_KEY = "\"downloads\"";

    private DownloadOffers() {
        // Static only.
    }

    /// @param messages A chat's messages.
    /// @return The offers its tool results keep, in the order made.
    public static List<DownloadOffer> in(final List<AiChatMessage> messages) {
        final List<DownloadOffer> offers = new ArrayList<>();
        for (final AiChatMessage message : messages) {
            final DownloadOffer offer = offerOf(message);
            if (offer != null) {
                offers.add(offer);
            }
        }
        return offers;
    }

    /// @param messages A chat's messages.
    /// @param chatId   The chat.
    /// @param offerId  An offer's id, as its marker gives it.
    /// @return The offer of that id made in that chat, if its messages keep it.
    public static Optional<DownloadOffer> find(final List<AiChatMessage> messages,
                                               final int chatId,
                                               final String offerId) {
        if (offerId == null || offerId.isBlank()) {
            return Optional.empty();
        }
        return in(messages).stream()
                .filter(offer -> offer.chatId() == chatId && offerId.equals(offer.id()))
                .findFirst();
    }

    /// @param messages A chat's messages.
    /// @return The names of each offer's files, as they download, by the offer's id: for a copy of an answer, or a
    /// chat's history, to give an offer as a plain list ([stroom.ai.shared.AiDownloadMarkers#asList]).
    public static Map<String, List<String>> namesById(final List<AiChatMessage> messages) {
        final Map<String, List<String>> names = new LinkedHashMap<>();
        for (final DownloadOffer offer : in(messages)) {
            names.put(offer.id(), offer.names());
        }
        return names;
    }

    // The offer a message keeps, or null if it keeps none.
    private static DownloadOffer offerOf(final AiChatMessage message) {
        if (message.getMessageType() != AiMessageType.TOOL_RESULT
            || message.getMessage() == null
            || !message.getMessage().contains(DOWNLOADS_KEY)) {
            return null;
        }
        try {
            final ToolResultRecord result = JsonUtil.readValue(message.getMessage(), ToolResultRecord.class);
            return result == null
                    ? null
                    : result.downloads();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> "Unable to read the tool result of message " + message.getId(), e);
            return null;
        }
    }
}
