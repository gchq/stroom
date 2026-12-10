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

package stroom.ai.impl.workspace;

import java.util.Objects;

/// There is no file at a workspace path (and no files below it), so a session's workspace can say more of why
/// ([SessionWorkspace#earlierSessionNote]).
public class NoSuchWorkspaceFileException extends WorkspaceException {

    private final WorkspacePath path;

    /// @param path    The path with no file.
    /// @param message What is wrong, and what to do about it, for the model.
    public NoSuchWorkspaceFileException(final WorkspacePath path, final String message) {
        super(message);
        this.path = Objects.requireNonNull(path, "path");
    }

    /// @return The path with no file.
    public WorkspacePath path() {
        return path;
    }
}
