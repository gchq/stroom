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

/// A Stroom document a file offered for download came from, as it was when the file was offered: the user's
/// access to it is checked again whenever the file is downloaded.
///
/// @param uuid The document's UUID.
/// @param type Its type, or null if it couldn't be found.
/// @param name Its name, or null if it couldn't be found.
public record DownloadSource(String uuid, String type, String name) {

    /// @return What to call it: its name, else its UUID.
    public String describe() {
        return name != null && !name.isBlank()
                ? name
                : uuid;
    }
}
