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

package stroom.mcp.impl.tools;

import java.util.List;
import java.util.Map;

/// Reads a form's fields in tests.
final class FormFields {

    private FormFields() {
    }

    /// @param field A form's field.
    /// @return The answers it offers to choose: its options but the last (e.g. [Consent#ANOTHER_ANSWER]), which
    /// shows the box for the user's own; null if it offers none.
    static List<String> offered(final Map<?, ?> field) {
        if (!(field.get("oneOf") instanceof final List<?> options)) {
            return null;
        }
        return options.stream()
                .limit(Math.max(0, options.size() - 1))
                .map(option -> String.valueOf(((Map<?, ?>) option).get("const")))
                .toList();
    }
}
