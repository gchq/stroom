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

package stroom.ai.client;

import stroom.ai.shared.MermaidGantt;
import stroom.ai.shared.MermaidGanttWriter;

import java.util.ArrayList;
import java.util.List;

/// An answer's Markdown as the chat's "Copy as Markdown" copies it: each chart with levels of detail written at the
/// level it is drawn at (its "Detail" drop-down's choice: Activities, Themes or Full detail), its bars of that level
/// and their comments as a Mermaid gantt block ([MermaidGantt#atLevel], [MermaidGanttWriter]), not the whole block
/// (decided by the user, 2026-11-28); a chart never changed from its first level is copied at that level. Zoom is
/// not applied, and every other block, and chart with no levels, is copied as it is. The chat's download keeps the
/// whole block: it is the record.
final class AiChartCopies {

    private static final String FENCE = "```";
    private static final String LANGUAGE = "mermaid";

    private AiChartCopies() {
        // Static only.
    }

    /// @param markdown An answer's Markdown, its charts as ```` ```mermaid ```` code blocks.
    /// @param charts   The charts drawn in it, in the order they are shown: each block's text and its level.
    /// @return The Markdown with each block drawn as a chart with levels written at the level it is drawn at; the
    /// rest as it was.
    static String atLevels(final String markdown, final List<Drawn> charts) {
        if (markdown == null || charts.isEmpty() || !markdown.contains(FENCE + LANGUAGE)) {
            return markdown;
        }
        final List<Drawn> unused = new ArrayList<>(charts);
        final List<String> lines = lines(markdown);
        final StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < lines.size()) {
            final String line = lines.get(i);
            final String fence = openingFence(line);
            final int close = fence == null
                    ? -1
                    : closingLine(lines, i + 1, fence);
            if (close < 0) {
                append(sb, line, i, lines.size());
                i++;
                continue;
            }
            final String block = String.join("\n", lines.subList(i + 1, close));
            final String copied = copied(block, unused);
            append(sb, line, i, lines.size());
            if (copied == null) {
                for (int j = i + 1; j <= close; j++) {
                    append(sb, lines.get(j), j, lines.size());
                }
            } else {
                sb.append(copied);
                append(sb, lines.get(close), close, lines.size());
            }
            i = close + 1;
        }
        return sb.toString();
    }

    // A block's text as it is copied, ending in a line break, if it is drawn as a chart with levels: at its level;
    // null to copy it as it is. The chart it is drawn as is used up.
    private static String copied(final String block, final List<Drawn> unused) {
        for (int i = 0; i < unused.size(); i++) {
            final Drawn drawn = unused.get(i);
            if (normalised(drawn.source()).equals(normalised(block))) {
                unused.remove(i);
                final MermaidGantt gantt = AiMermaidCharts.parse(drawn.source());
                if (gantt == null || gantt.maxLevel() == 0) {
                    return null;
                }
                return MermaidGanttWriter.write(gantt.atLevel(AiGanttChart.level(drawn.level(),
                        gantt.maxLevel())));
            }
        }
        return null;
    }

    // A code block's opening fence of a Mermaid block (three or more backticks, then `mermaid`), or null.
    private static String openingFence(final String line) {
        final String trimmed = line.trim();
        int ticks = 0;
        while (ticks < trimmed.length() && trimmed.charAt(ticks) == '`') {
            ticks++;
        }
        return ticks >= FENCE.length() && LANGUAGE.equals(trimmed.substring(ticks).trim())
                ? trimmed.substring(0, ticks)
                : null;
    }

    // The line closing a block opened by a fence, from a line on, or -1 if none does.
    private static int closingLine(final List<String> lines, final int from, final String fence) {
        for (int i = from; i < lines.size(); i++) {
            if (lines.get(i).trim().equals(fence)) {
                return i;
            }
        }
        return -1;
    }

    private static String normalised(final String text) {
        return text.replace("\r", "").trim();
    }

    // A line, with the line break after it unless it is the last.
    private static void append(final StringBuilder sb, final String line, final int index, final int count) {
        sb.append(line);
        if (index < count - 1) {
            sb.append('\n');
        }
    }

    private static List<String> lines(final String text) {
        final List<String> lines = new ArrayList<>();
        int from = 0;
        for (int i = 0; i <= text.length(); i++) {
            if (i == text.length() || text.charAt(i) == '\n') {
                lines.add(text.substring(from, i));
                from = i + 1;
            }
        }
        return lines;
    }


    // --------------------------------------------------------------------------------


    /// A chart drawn in an answer.
    ///
    /// @param source Its block's text, as its element keeps it ([AiMermaidCharts#SOURCE_ATTRIBUTE]).
    /// @param level  The level of detail it is drawn at.
    record Drawn(String source, int level) {

    }
}
