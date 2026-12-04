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

package stroom.ai.shared;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.Objects;

/// A request to download files Stroom AI offered in a chat (`offer_downloads`, shown as cards at its
/// `[downloads:<id>]` marker, [AiDownloadMarkers]): one file of the offer, or all of them as a zip. It names no
/// path: the server finds the offer in the chat's own messages and serves only the files it recorded.
@JsonInclude(Include.NON_NULL)
@JsonPropertyOrder(alphabetic = true)
public class DownloadAiFilesRequest {

    @JsonProperty
    private final int chatId;
    @JsonProperty
    private final String offerId;
    @JsonProperty
    private final Integer fileIndex;

    /// @param chatId    The chat the offer was made in.
    /// @param offerId   The offer's id, as its marker gives it.
    /// @param fileIndex The file of the offer to download, from 0; null for all of them as a zip.
    @JsonCreator
    public DownloadAiFilesRequest(@JsonProperty("chatId") final Integer chatId,
                                  @JsonProperty("offerId") final String offerId,
                                  @JsonProperty("fileIndex") final Integer fileIndex) {
        this.chatId = Objects.requireNonNullElse(chatId, 0);
        this.offerId = offerId;
        this.fileIndex = fileIndex;
    }

    /// @return The chat the offer was made in.
    public int getChatId() {
        return chatId;
    }

    /// @return The offer's id.
    public String getOfferId() {
        return offerId;
    }

    /// @return The file of the offer to download, from 0; null for all of them as a zip.
    public Integer getFileIndex() {
        return fileIndex;
    }

    /// @return True if all the offer's files are asked for, as a zip.
    @JsonIgnore
    public boolean isAll() {
        return fileIndex == null;
    }
}
