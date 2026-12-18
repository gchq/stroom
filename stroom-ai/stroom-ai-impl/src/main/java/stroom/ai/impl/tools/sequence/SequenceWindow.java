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

package stroom.ai.impl.tools.sequence;

import stroom.ai.impl.tools.FormPlaceholders;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.util.shared.NullSafe;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// The window (`maxspan`) a `sequence_query` call ([SequenceQueryTool]) asks the user for when the model doesn't
/// give it: the form's choices, the user's answer read as a window, and what the call is told where no form can
/// be shown.
final class SequenceWindow {

    private static final List<Duration> OTHER_WINDOWS = List.of(Duration.ofMinutes(1), Duration.ofMinutes(15),
            Duration.ofHours(1));

    // The box for the user's own interval, and its mark naming the option that shows it.
    private static final String TYPED = SequenceQueryTool.MAXSPAN_FORM + "_typed";
    private static final String TYPED_FOR = "x-stroom-typed-for";

    private SequenceWindow() {
        // Static methods only.
    }

    /// @param suggested The configured window.
    /// @return The form's choices, the suggested one first (marked the default), then a few others, then another
    /// interval, each with its window (null for another interval).
    static Map<String, Duration> maxspanOptions(final Duration suggested) {
        final Map<String, Duration> options = new LinkedHashMap<>();
        options.put(windowLabel(suggested) + " (the default)", suggested);
        for (final Duration other : OTHER_WINDOWS) {
            if (!other.equals(suggested)) {
                options.put(windowLabel(other), other);
            }
        }
        options.put(SequenceQueryTool.ANOTHER_INTERVAL, null);
        return options;
    }

    /// @param options The choices.
    /// @return The form: a choice of the windows, the first its default, the last another interval, which shows a box
    /// for the user's own (decided by the user 2026-12-18: never a box standing alone under the options).
    static Map<String, Object> maxspanForm(final Map<String, Duration> options) {
        final Map<String, Object> field = new LinkedHashMap<>();
        field.put("type", "string");
        field.put("title", SequenceQueryTool.MAXSPAN_QUESTION);
        field.put("oneOf", options.keySet().stream().map(SequenceWindow::option).toList());
        field.put("default", options.keySet().iterator().next());
        final Map<String, Object> typed = new LinkedHashMap<>();
        typed.put("type", "string");
        typed.put("title", SequenceQueryTool.ANOTHER_INTERVAL);
        typed.put("maxLength", 60);
        FormPlaceholders.put(typed, FormPlaceholders.of("10m", "another interval"));
        final Map<String, Object> typedFor = new LinkedHashMap<>();
        typedFor.put("field", SequenceQueryTool.MAXSPAN_FORM);
        typedFor.put("options", List.of(SequenceQueryTool.ANOTHER_INTERVAL));
        typed.put(TYPED_FOR, typedFor);
        final Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(SequenceQueryTool.MAXSPAN_FORM, field);
        properties.put(TYPED, typed);
        final Map<String, Object> form = new LinkedHashMap<>();
        form.put("type", "object");
        form.put("properties", properties);
        form.put("required", List.of(SequenceQueryTool.MAXSPAN_FORM));
        return form;
    }

    /// @param answer  The form's answer: a window chosen, or another interval and the user's own in its box (or, from
    ///                a client showing the choice as a box, the user's own as the choice).
    /// @param options The choices.
    /// @return The window.
    static Duration chosenMaxspan(final Map<String, Object> answer, final Map<String, Duration> options) {
        final String picked = NullSafe.trim(NullSafe.get(answer.get(SequenceQueryTool.MAXSPAN_FORM),
                String::valueOf));
        final String chosen = picked.isEmpty() || SequenceQueryTool.ANOTHER_INTERVAL.equals(picked)
                ? NullSafe.trim(NullSafe.get(answer.get(TYPED), String::valueOf))
                : picked;
        if (NullSafe.isBlankString(chosen)) {
            throw new WorkspaceException("The user chose another interval but didn't give it, so nothing was run. "
                                         + "Ask them in the chat how far apart the steps may be, then call again "
                                         + "with maxspan.");
        }
        final Duration option = options.get(chosen);
        if (option != null) {
            return option;
        }
        try {
            return EqlQueryWriter.maxspan(chosen.replaceAll("(?i)\\s*\\(the default\\)$", ""));
        } catch (final WorkspaceException e) {
            throw new WorkspaceException("The user's window '" + chosen + "' can't be read, so nothing was run. Ask "
                                         + "them in the chat how far apart the steps may be (e.g. 10m), then call "
                                         + "again with maxspan.");
        }
    }

    /// @param suggested The configured window.
    /// @return What a call without a window is told where the user can't be asked in a form.
    static String maxspanRefusal(final Duration suggested) {
        return "Give maxspan: how far apart the first and last events may be, at most 24h. Ask the user: '"
               + SequenceQueryTool.MAXSPAN_QUESTION + "' Suggest " + EqlQueryWriter.maxspanText(suggested)
               + " (the default), or " + String.join(", ", OTHER_WINDOWS.stream()
                .filter(other -> !other.equals(suggested))
                .map(EqlQueryWriter::maxspanText)
                .toList()) + ", or another interval. " + SequenceQueryTool.WIDER_NOTE
               + " Then call again with maxspan= their answer.";
    }

    // An option of the choice, its label its value.
    private static Map<String, Object> option(final String label) {
        final Map<String, Object> option = new LinkedHashMap<>();
        option.put("const", label);
        option.put("title", label);
        return option;
    }

    private static String windowLabel(final Duration duration) {
        final long ms = duration.toMillis();
        if (ms % 3_600_000 == 0) {
            return plural(ms / 3_600_000, "hour");
        } else if (ms % 60_000 == 0) {
            return plural(ms / 60_000, "minute");
        } else if (ms % 1_000 == 0) {
            return plural(ms / 1_000, "second");
        }
        return plural(ms, "millisecond");
    }

    private static String plural(final long n, final String unit) {
        return n + " " + unit + (n == 1
                ? ""
                : "s");
    }
}
