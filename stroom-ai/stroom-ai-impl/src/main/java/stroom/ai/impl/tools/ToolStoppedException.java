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

package stroom.ai.impl.tools;

import stroom.task.api.TaskTerminatedException;

import java.util.Objects;

/// A tool call stopped part way (the chat's Stop, or an MCP client's cancel), with what the tool says of how far
/// it got, so its result says so rather than giving what it had as if it were complete: e.g. "Stopped after
/// scoring 120 of 400 people: nothing was ranked.". It is taken as any [TaskTerminatedException] is (the run ends
/// stopped), with the detail added to the call's result.
public class ToolStoppedException extends TaskTerminatedException {

    private final String detail;

    /// @param detail How far the tool got, and what of its work is kept, in a sentence or two.
    public ToolStoppedException(final String detail) {
        this.detail = Objects.requireNonNull(detail, "detail");
    }

    /// @return How far the tool got, and what of its work is kept.
    public String detail() {
        return detail;
    }

    @Override
    public String getMessage() {
        return detail;
    }
}
