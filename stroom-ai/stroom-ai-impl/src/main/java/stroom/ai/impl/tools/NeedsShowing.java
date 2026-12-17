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

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/// Stops a call to show the user a form's detail before the form (decided by the user 2026-12-17: one short form
/// text everywhere, its detail always shown first): for a client over /mcp, whose agent shows it, the call's result
/// is the `needs_showing` result this carries, and the form follows on the call made again. Thrown from deep inside
/// a tool (where a form is asked), and taken as the call's result where the call is run ([ToolCallGuard]); kept with
/// the call's questions too ([UserQuestions#showingFirst]), so a tool's catch-all that takes it for a failure doesn't
/// lose it.
public final class NeedsShowing extends RuntimeException {

    private final transient Map<String, Object> result;

    /// @param result The `needs_showing` result: its status, table, hint and the call to make next.
    public NeedsShowing(final Map<String, Object> result) {
        super("Shown first: " + Objects.requireNonNull(result, "result").get("status"), null, false, false);
        this.result = new LinkedHashMap<>(result);
    }

    /// @return The `needs_showing` result, as the call is to return it.
    public Map<String, Object> result() {
        return new LinkedHashMap<>(result);
    }
}
