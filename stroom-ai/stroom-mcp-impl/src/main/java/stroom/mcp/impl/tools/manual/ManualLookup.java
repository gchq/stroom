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

package stroom.mcp.impl.tools.manual;

import java.util.Map;

/// Finds the manual a build's documented event types come from, where Stroom holds one.
@FunctionalInterface
public interface ManualLookup {

    /// No manual for any build: the documented step pages by count alone.
    ManualLookup NONE = (build, notes) -> DocumentedManual.NONE;

    /// @param build The build.
    /// @param notes The build's source notes as they are now, or null.
    /// @return The manual its documented event types come from; [DocumentedManual#NONE] where Stroom holds none.
    DocumentedManual manual(String build, Map<String, Object> notes);
}
