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

/// How a file offered for download (`offer_downloads`) is served.
public enum DownloadKind {
    /// A table, served as CSV (RFC 4180): a Markdown table, or a CSV or TSV file.
    TABLE("csv"),
    /// A document, served as Markdown (`.md`): its charts drawn as Mermaid blocks, its Stroom links on Stroom's
    /// own URL, and its references to other files offered with it made links to them.
    DOCUMENT("md"),
    /// A file served as it is, with its own extension (JSON, JSON Lines, XML, text).
    FILE(null);

    private final String extension;

    DownloadKind(final String extension) {
        this.extension = extension;
    }

    /// @return The extension the file is served with, without its dot, or null for [#FILE], which keeps its own.
    public String getExtension() {
        return extension;
    }
}
