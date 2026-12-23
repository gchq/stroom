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

import stroom.ai.impl.tools.JsonValues;

import java.util.LinkedHashMap;
import java.util.Map;

/// Where an example record is in a manual, so Stroom copies the vendor's exact text rather than the model retyping it.
///
/// @param section The id of the section it is in ([ManualSection#id()]).
/// @param line    Its first line within the section, from 1.
/// @param lines   How many lines it runs to, at least 1.
public record ExamplePointer(String section, int line, int lines) {

    /// @param section The section's id.
    /// @param line    Its first line within the section, from 1.
    /// @param lines   How many lines it runs to.
    public ExamplePointer {
        if (section == null || section.isBlank()) {
            throw new IllegalArgumentException("An example's section is required");
        }
        if (line < 1 || lines < 1) {
            throw new IllegalArgumentException("An example's line and lines count from 1, not " + line + " and "
                                               + lines);
        }
    }

    /// @return The pointer as the cache's JSON keeps it.
    public Map<String, Object> toJson() {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("section", section);
        out.put("line", line);
        out.put("lines", lines);
        return out;
    }

    /// @param json A pointer as [#toJson()] writes it; `lines` defaults to 1.
    /// @return The pointer.
    public static ExamplePointer fromJson(final Map<?, ?> json) {
        final Object lines = json.get("lines");
        return new ExamplePointer(JsonValues.text(json.get("section")), number(json.get("line")),
                lines == null
                        ? 1
                        : number(lines));
    }

    private static int number(final Object value) {
        return value instanceof final Number number
                ? number.intValue()
                : Integer.parseInt(String.valueOf(value).strip());
    }
}
