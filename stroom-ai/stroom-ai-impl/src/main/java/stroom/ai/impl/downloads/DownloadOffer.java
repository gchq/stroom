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

import java.util.List;

/// Files `offer_downloads` offered for download in a chat, kept with the tool's result (the TOOL_RESULT message's
/// `downloads`): the chat shows a card per file where the model puts the offer's marker
/// ([stroom.ai.shared.AiDownloadMarkers]), and a download is served only from what the offer recorded, never from a
/// path the browser gives.
///
/// @param id         The offer's id, as its marker gives it.
/// @param chatId     The chat it was made in.
/// @param bundleName The name of the zip that holds all the files, without its extension.
/// @param files      The files, in the order offered.
public record DownloadOffer(String id, int chatId, String bundleName, List<DownloadFile> files) {

    /// The zip's name where the offer gives none.
    public static final String DEFAULT_BUNDLE_NAME = "Stroom AI downloads";

    public DownloadOffer {
        files = files == null
                ? List.of()
                : List.copyOf(files);
    }

    /// @return The names of its files, as they download.
    public List<String> names() {
        return files.stream()
                .map(DownloadFile::name)
                .toList();
    }
}
