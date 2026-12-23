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
import stroom.util.shared.NullSafe;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/// One section of a manual's outline: the text from a heading to the next (or a heading-less run cut at a blank
/// line), never splitting a table or an example block.
///
/// @param id          The section's id in its outline, e.g. `s12`.
/// @param headingPath The headings it is under, outermost first, its own last; empty for text before the first
///                    heading.
/// @param startLine   Its first line in the manual's text, from 0.
/// @param endLine     The line after its last, from 0.
/// @param chars       Its length in characters.
/// @param sha256      The SHA-256 of its text, lower-case hex, so a changed section is known.
/// @param kind        Its guessed kind.
public record ManualSection(String id,
                            List<String> headingPath,
                            int startLine,
                            int endLine,
                            int chars,
                            String sha256,
                            SectionKind kind) {

    /// @param id          The section's id.
    /// @param headingPath The headings it is under, its own last.
    /// @param startLine   Its first line, from 0.
    /// @param endLine     The line after its last.
    /// @param chars       Its length in characters.
    /// @param sha256      The SHA-256 of its text.
    /// @param kind        Its guessed kind.
    public ManualSection {
        Objects.requireNonNull(id, "id");
        headingPath = List.copyOf(NullSafe.list(headingPath));
        if (startLine < 0 || endLine < startLine) {
            throw new IllegalArgumentException("Section " + id + " runs from line " + startLine + " to " + endLine);
        }
        sha256 = NullSafe.string(sha256);
        kind = Objects.requireNonNullElse(kind, SectionKind.OTHER);
    }

    /// @return Its own heading, or empty for text before the first heading.
    public String title() {
        return headingPath.isEmpty()
                ? ""
                : headingPath.getLast();
    }

    /// @return The section as the outline's JSON keeps it.
    public Map<String, Object> toJson() {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("heading_path", headingPath);
        out.put("start_line", startLine);
        out.put("end_line", endLine);
        out.put("chars", chars);
        out.put("sha256", sha256);
        out.put("kind", kind.id());
        return out;
    }

    /// @param json A section as [#toJson()] writes it.
    /// @return The section; a kind no kind has is read as [SectionKind#OTHER].
    public static ManualSection fromJson(final Map<?, ?> json) {
        return new ManualSection(JsonValues.text(json.get("id")),
                JsonValues.strings(json.get("heading_path")),
                number(json.get("start_line")),
                number(json.get("end_line")),
                number(json.get("chars")),
                JsonValues.text(json.get("sha256")),
                SectionKind.fromId(JsonValues.text(json.get("kind"))).orElse(SectionKind.OTHER));
    }

    private static int number(final Object value) {
        return value instanceof final Number number
                ? number.intValue()
                : Integer.parseInt(String.valueOf(value).strip());
    }
}
