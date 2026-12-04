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

package stroom.ai.shared;

import java.util.function.Function;

/// The markers Stroom AI's chat draws a tool's chart at: a tool that draws a chart for the reply (`gantt_chart`,
/// `activity_timeline`'s ready chart) gives the model a short marker, `[chart:<id>]`, to put in its answer where the
/// chart is to go, and keeps the chart's Mermaid block with its result (the TOOL_RESULT message's `charts`, by id),
/// so the model never retypes the block (seen in chat 197: 46,000 characters, most of the time the answer took) and
/// the answer it stores, read again on every later turn, holds only the marker.
///
/// [#expand] puts each marker's block back in an answer's Markdown, as a ```` ```mermaid ```` code block, so it is
/// drawn as a block the model wrote would be, and copied or downloaded whole; a marker whose chart isn't known
/// becomes a short note, never the raw marker. Plain Java with no regular expressions, as it runs in the browser too
/// (GWT).
public final class AiChartMarkers {

    /// How a marker starts.
    public static final String PREFIX = "[chart:";
    /// How a marker ends.
    public static final String SUFFIX = "]";
    /// What a marker whose chart isn't known is shown as.
    public static final String NOT_AVAILABLE = "_(Chart not available.)_";
    /// The most characters of a marker's id.
    static final int MAX_ID_LENGTH = 64;

    private static final String FENCE = "```";

    private AiChartMarkers() {
        // Static only.
    }

    /// @param id A chart's id: letters, digits, `-` and `_` only.
    /// @return The marker the model puts in its answer to show the chart there.
    public static String marker(final String id) {
        return PREFIX + id + SUFFIX;
    }

    /// @param text An answer's Markdown, or null.
    /// @return True if it may hold a marker.
    public static boolean hasMarker(final String text) {
        return text != null && text.contains(PREFIX);
    }

    /// @param markdown An answer's Markdown, or null.
    /// @param chartOf  The Mermaid block of a chart's id (its text, without the fence), or null if it isn't known.
    /// @return The Markdown with each marker replaced by its chart as a ```` ```mermaid ```` code block, on lines of
    /// its own, or by [#NOT_AVAILABLE] where its chart isn't known; anything else as it was. A marker the model
    /// wrote as code (`` `[chart:id]` ``) is replaced, backticks and all.
    public static String expand(final String markdown, final Function<String, String> chartOf) {
        if (!hasMarker(markdown)) {
            return markdown;
        }
        final StringBuilder sb = new StringBuilder();
        int from = 0;
        int at = markdown.indexOf(PREFIX);
        while (at >= 0) {
            final int idStart = at + PREFIX.length();
            final int idEnd = idEnd(markdown, idStart);
            if (idEnd > idStart && markdown.startsWith(SUFFIX, idEnd)) {
                final String id = markdown.substring(idStart, idEnd);
                int start = at;
                int end = idEnd + SUFFIX.length();
                if (start > 0 && markdown.charAt(start - 1) == '`'
                    && end < markdown.length() && markdown.charAt(end) == '`') {
                    start--;
                    end++;
                }
                final String chart = chartOf.apply(id);
                sb.append(markdown, from, start).append(chart == null
                        ? NOT_AVAILABLE
                        : block(chart));
                from = end;
                at = markdown.indexOf(PREFIX, end);
            } else {
                at = markdown.indexOf(PREFIX, idStart);
            }
        }
        return sb.append(markdown.substring(from)).toString();
    }

    // The end of a marker's id: its last letter, digit, '-' or '_', up to the most an id has.
    private static int idEnd(final String text, final int start) {
        int i = start;
        while (i < text.length() && i - start < MAX_ID_LENGTH && isIdChar(text.charAt(i))) {
            i++;
        }
        return i;
    }

    private static boolean isIdChar(final char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '_';
    }

    // A chart's block as a Mermaid code block on lines of its own, its fence longer than any run of backticks in it.
    private static String block(final String chart) {
        String fence = FENCE;
        while (chart.contains(fence)) {
            fence = fence + "`";
        }
        return "\n\n" + fence + "mermaid\n" + chart + (chart.endsWith("\n")
                ? ""
                : "\n") + fence + "\n\n";
    }
}
