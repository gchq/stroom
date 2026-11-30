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
import stroom.ai.shared.MermaidGantt.Section;
import stroom.ai.shared.MermaidGantt.Task;

import java.util.ArrayList;
import java.util.List;

/// How a chart's spans nest (`%% level <n> | <parent id>`): each task's parent, one level broader, and its
/// children, by their ids; and, with one task in focus, what each other task drawn is to it, for [AiGanttChart] to
/// outline its parent and children and fade the rest.
final class AiGanttHierarchy {

    private AiGanttHierarchy() {
        // Static only.
    }

    /// @param task  A task.
    /// @param gantt The chart it is in.
    /// @return Its parent: the first task of the id it names as its parent, or null if it names none or there is
    /// none of that id.
    static Task parentOf(final Task task, final MermaidGantt gantt) {
        return byId(task.parent(), gantt);
    }

    /// @param id    A task's id, or null.
    /// @param gantt The chart it is in.
    /// @return The first task of that id, or null if there is none (or the id is null).
    static Task byId(final String id, final MermaidGantt gantt) {
        if (id == null) {
            return null;
        }
        for (final Section section : gantt.getSections()) {
            for (final Task other : section.tasks()) {
                if (id.equals(other.id())) {
                    return other;
                }
            }
        }
        return null;
    }

    /// @param task  A task.
    /// @param gantt The chart it is in.
    /// @return Its children: the tasks naming its id as their parent, in the chart's order; none if it has no id.
    static List<Task> childrenOf(final Task task, final MermaidGantt gantt) {
        final List<Task> children = new ArrayList<>();
        if (task.id() == null) {
            return children;
        }
        for (final Section section : gantt.getSections()) {
            for (final Task other : section.tasks()) {
                if (task.id().equals(other.parent())) {
                    children.add(other);
                }
            }
        }
        return children;
    }

    /// The shades a parent's children are drawn in, of its colour.
    static final int SHADES = 3;

    /// @param task  A task.
    /// @param gantt The chart it is in.
    /// @return The shade of its parent's colour it is drawn in (asked for by the user 2026-11-29, chat 197: a parent
    /// and its children showed no relation): 1 to [#SHADES], its place among its parent's children taking them in
    /// turn, so neighbouring children differ; 0 for a task of no parent (drawn in its own colour).
    static int shadeOf(final Task task, final MermaidGantt gantt) {
        final Task parent = parentOf(task, gantt);
        if (parent == null) {
            return 0;
        }
        final List<Task> siblings = childrenOf(parent, gantt);
        final int index = siblings.indexOf(task);
        return index < 0
                ? 1
                : index % SHADES + 1;
    }

    /// @param id    A task's id, or null.
    /// @param gantt A chart, as drawn.
    /// @return True if a task of that id is in it.
    static boolean isDrawn(final String id, final MermaidGantt gantt) {
        if (id == null) {
            return false;
        }
        for (final Section section : gantt.getSections()) {
            for (final Task task : section.tasks()) {
                if (id.equals(task.id())) {
                    return true;
                }
            }
        }
        return false;
    }

    /// @param task  A task drawn.
    /// @param focus The id of the task in focus, or null for none.
    /// @param gantt The chart, as drawn.
    /// @return What it is to the task in focus, as the class it is drawn with: [AiGanttChart#CURRENT_CLASS] for it,
    /// [AiGanttChart#RELATED_CLASS] for its parent or one of its children, else [AiGanttChart#FADED_CLASS]; null
    /// with nothing in focus, or a focus not drawn.
    static String role(final Task task, final String focus, final MermaidGantt gantt) {
        if (!isDrawn(focus, gantt)) {
            return null;
        } else if (focus.equals(task.id())) {
            return AiGanttChart.CURRENT_CLASS;
        } else if (focus.equals(task.parent()) || isParentOfFocus(task, focus, gantt)) {
            return AiGanttChart.RELATED_CLASS;
        }
        return AiGanttChart.FADED_CLASS;
    }

    // True if the task in focus names this task's id as its parent.
    private static boolean isParentOfFocus(final Task task, final String focus, final MermaidGantt gantt) {
        if (task.id() == null) {
            return false;
        }
        for (final Section section : gantt.getSections()) {
            for (final Task other : section.tasks()) {
                if (focus.equals(other.id()) && task.id().equals(other.parent())) {
                    return true;
                }
            }
        }
        return false;
    }
}
