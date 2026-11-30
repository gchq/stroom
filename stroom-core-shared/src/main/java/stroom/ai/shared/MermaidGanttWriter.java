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

import stroom.ai.shared.MermaidGantt.About;
import stroom.ai.shared.MermaidGantt.Ref;
import stroom.ai.shared.MermaidGantt.Section;
import stroom.ai.shared.MermaidGantt.Task;

/// Writes a chart of the subset [MermaidGanttParser] reads back out as a Mermaid `gantt` block, laid out as the
/// `gantt_chart` tool writes one: its title, date format, axis format and table, then each section with its tasks, each
/// task followed by its `%% events`, `%% refs`, `%% level`, `%% series`, `%% action`, `%% name`, `%% about` and
/// `%% offset` comments where it has them.
/// What it writes reads back as the same chart. Used by the chat to copy a chart at the level of detail it is drawn at
/// ([MermaidGantt#atLevel]). Plain Java, as it runs in the browser too (GWT).
public final class MermaidGanttWriter {

    private static final String INDENT = "    ";

    private MermaidGanttWriter() {
        // Static only.
    }

    /// @param gantt A chart, as [MermaidGanttParser#parse] reads one (or one of its levels).
    /// @return Its block's text, without its fences, ending in a line break.
    public static String write(final MermaidGantt gantt) {
        final StringBuilder sb = new StringBuilder("gantt\n");
        if (gantt.getTitle() != null) {
            sb.append(INDENT).append("title ").append(gantt.getTitle()).append('\n');
        }
        sb.append(INDENT).append("dateFormat ").append(gantt.getDateFormat()).append('\n');
        if (gantt.getAxisFormat() != null) {
            sb.append(INDENT).append("axisFormat ").append(gantt.getAxisFormat()).append('\n');
        }
        if (gantt.getTable() != null) {
            sb.append(INDENT).append("%% table ").append(gantt.getTable()).append('\n');
        }
        for (final Section section : gantt.getSections()) {
            if (!section.name().isEmpty()) {
                sb.append(INDENT).append("section ").append(section.name()).append('\n');
            }
            for (final Task task : section.tasks()) {
                task(sb, task, gantt.getDateFormat());
            }
        }
        return sb.toString();
    }

    /// @param wallClock A time as [MermaidGantt#wallClock] gives it.
    /// @param format    A date format of the subset (dayjs tokens `YYYY`, `MM`, `DD`, `HH`, `mm`, `ss` and `SSS`, and
    ///                  separators).
    /// @return The time written in it.
    public static String time(final long wallClock, final String format) {
        final int[] fields = MermaidGantt.fieldsOf(wallClock);
        final StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < format.length()) {
            if (format.startsWith("YYYY", i)) {
                sb.append(padded(fields[0], 4));
                i += 4;
            } else if (format.startsWith("SSS", i)) {
                sb.append(padded(fields[6], 3));
                i += 3;
            } else if (format.startsWith("MM", i)) {
                sb.append(padded(fields[1], 2));
                i += 2;
            } else if (format.startsWith("DD", i)) {
                sb.append(padded(fields[2], 2));
                i += 2;
            } else if (format.startsWith("HH", i)) {
                sb.append(padded(fields[3], 2));
                i += 2;
            } else if (format.startsWith("mm", i)) {
                sb.append(padded(fields[4], 2));
                i += 2;
            } else if (format.startsWith("ss", i)) {
                sb.append(padded(fields[5], 2));
                i += 2;
            } else {
                sb.append(format.charAt(i));
                i++;
            }
        }
        return sb.toString();
    }

    // A task's line, then its comments: a marker of no length is written with a duration of 0d, as the tool writes
    // one.
    private static void task(final StringBuilder sb, final Task task, final String format) {
        sb.append(INDENT).append(task.name()).append(" :");
        for (final String tag : task.tags()) {
            sb.append(tag).append(", ");
        }
        if (task.id() != null) {
            sb.append(task.id()).append(", ");
        }
        // A bar whose times read the same on the clock across a change of clocks (its offsets differ) is written
        // with its end's time, not a marker's 0d.
        sb.append(time(task.start(), format)).append(", ").append(task.end() == task.start() && task.isMarker()
                ? "0d"
                : time(task.end(), format)).append('\n');
        if (task.startEvent() != null || task.endEvent() != null) {
            sb.append(INDENT).append("%% events").append(pair(task.startEvent(), task.endEvent())).append('\n');
        }
        if (task.startRef() != null || task.endRef() != null) {
            sb.append(INDENT).append("%% refs").append(pair(text(task.startRef()), text(task.endRef())))
                    .append('\n');
        }
        if (task.level() > 0) {
            sb.append(INDENT).append("%% level ").append(task.level()).append(" |");
            if (task.parent() != null) {
                sb.append(' ').append(task.parent());
            }
            if (task.kind() != null) {
                sb.append(" | ").append(task.kind());
            }
            sb.append('\n');
        }
        if (task.series() != null) {
            sb.append(INDENT).append("%% series ").append(task.series()).append('\n');
        }
        if (task.action() != null) {
            sb.append(INDENT).append("%% action ").append(task.action()).append('\n');
        }
        if (task.fullName() != null) {
            sb.append(INDENT).append("%% name ").append(task.fullName()).append('\n');
        }
        final String about = about(task.about());
        if (about != null) {
            sb.append(INDENT).append("%% about ").append(about).append('\n');
        }
        final String offsets = offsets(task);
        if (offsets != null) {
            sb.append(INDENT).append("%% offset ").append(offsets).append('\n');
        }
    }

    /// @param task A task.
    /// @return Its `%% offset` comment's text: its start's offset, then its end's where that differs (a marker's
    /// start's alone); null where it has none, or a bar has only one of them (the comment can't say one alone).
    public static String offsets(final Task task) {
        final String start = task.startOffset();
        final String end = task.isMarker()
                ? start
                : task.endOffset();
        if (start == null || end == null) {
            return null;
        }
        return start.equals(end)
                ? start
                : start + " " + end;
    }

    // ` <start> | <end>`, no space at the line's end, either may be null.
    private static String pair(final String start, final String end) {
        return (start == null
                ? " |"
                : " " + start + " |") + (end == null
                ? ""
                : " " + end);
    }

    private static String text(final Ref ref) {
        return ref == null
                ? null
                : ref.text();
    }

    // An about comment's parts, `<text> | <events> | <start> | <end>`, then `| <active seconds>` where known, then
    // `| <events during>` where known (after an empty active part where that isn't); null for nothing.
    private static String about(final About about) {
        if (about == null || about.isEmpty()) {
            return null;
        }
        final String line = nullToEmpty(about.text()) + " | " + (about.events() < 0
                ? ""
                : String.valueOf(about.events())) + " | " + nullToEmpty(about.startDetail()) + " | "
                            + nullToEmpty(about.endDetail()) + (about.activeSeconds() < 0 && about.during() < 0
                ? ""
                : " | " + (about.activeSeconds() < 0
                        ? ""
                        : String.valueOf(about.activeSeconds()))) + (about.during() < 0
                ? ""
                : " | " + about.during());
        return line.trim();
    }

    private static String nullToEmpty(final String text) {
        return text == null
                ? ""
                : text;
    }

    private static String padded(final int value, final int digits) {
        final StringBuilder sb = new StringBuilder(String.valueOf(value));
        while (sb.length() < digits) {
            sb.insert(0, '0');
        }
        return sb.toString();
    }
}
