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

/// A file offered for download, as the offer records it.
///
/// @param path      The file's path in the chat's workspace, under `/outputs/`.
/// @param name      The name it downloads as, with its extension.
/// @param kind      How it is served.
/// @param sizeBytes The size of the file as it downloads (after conversion, uncompressed).
/// @param rows      For a table, how many rows of data it holds (not its header); else null.
/// @param sections  For a document, how many headings it has; else null.
/// @param hash      The SHA-256 hash of the stored file ([DownloadConversion#hash]): a download is refused if the
///                  file has changed since.
/// @param sources   The Stroom documents its content came from, checked again at each download; empty if none
///                  (e.g. a file the agent wrote itself).
public record DownloadFile(String path,
                           String name,
                           DownloadKind kind,
                           long sizeBytes,
                           Long rows,
                           Integer sections,
                           String hash,
                           List<DownloadSource> sources) {

    public DownloadFile {
        sources = sources == null
                ? List.of()
                : List.copyOf(sources);
    }
}
