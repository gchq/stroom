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

import stroom.ai.impl.tools.NeedsShowing;
import stroom.ai.impl.tools.StroomTool;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolResult;
import stroom.util.json.JsonUtil;
import stroom.util.shared.NullSafe;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/// Makes a tool's call as a client over /mcp whose agent follows the hint does: where the call stops to show a form's
/// detail first ([NeedsShowing]: every form's detail shown first), the detail is shown to a [BuildToolCalls.FormUser]
/// and the same call made again, for its form; so too a `needs_showing` result of the tables shown first, whose next
/// call is the same call, asking the user in a short form.
final class ShownFirst {

    // The most details one call shows first in turn, each followed by the call made again.
    private static final int MOST_SHOWN = 4;
    // What a needs_showing result's next call does where it is a short form's, asked on the same call made again.
    private static final String SHORT_FORM = "asks the user in a short form";
    // The starts of the tables a result shows first over /mcp (the EventSource values' table, and the users' Ids the
    // domain split asks about); the tests of the other tables shown first read them themselves.
    private static final List<String> NEWLY_SHOWN_FIRST = List.of(
            "What the sample shows of the required EventSource values", "### Users' Ids that carry a domain");

    // The message of a NeedsShowing, as a tool's catch-all gives it in an error.
    private static final String STOPPED = "Shown first: needs_showing";

    private ShownFirst() {
        // Static only.
    }

    /// @param tool    The tool.
    /// @param call    The call.
    /// @param context Its context.
    /// @return The tool's result once no detail is waiting to be shown; past [#MOST_SHOWN] details, the last
    /// `needs_showing` result.
    static ToolResult execute(final StroomTool tool, final ToolCall call, final ToolCallContext context) {
        for (int shown = 0; ; shown++) {
            final ToolResult result;
            try {
                result = tool.execute(call, context);
            } catch (final NeedsShowing stop) {
                if (shown >= MOST_SHOWN) {
                    return ToolResult.text(JsonUtil.writeValueAsString(stop.result(), false));
                }
                continue;
            }
            // A stop a tool's own catch-all turned into an error (McpTools finds it as the user's questions keep it).
            if (result.isError() && NullSafe.string(result.text()).contains(STOPPED) && shown < MOST_SHOWN) {
                continue;
            }
            final Map<String, Object> showing = shortFormDetail(call, result);
            if (showing == null || shown >= MOST_SHOWN) {
                return result;
            }
            // Shown to the user, as the agent shows it.
            context.userQuestions().showingFirst(new NeedsShowing(showing));
        }
    }

    /// Makes a tool's call once, as a client over /mcp is given its result: where the call stops to show a detail
    /// first ([NeedsShowing]), that stop's `needs_showing` result; nothing is followed.
    ///
    /// @param tool    The tool.
    /// @param call    The call.
    /// @param context Its context.
    /// @return The call's result, as JSON.
    @SuppressWarnings("unchecked")
    static Map<String, Object> once(final StroomTool tool, final ToolCall call, final ToolCallContext context) {
        final ToolResult result;
        try {
            result = tool.execute(call, context);
        } catch (final NeedsShowing stop) {
            return stop.result();
        }
        if (result.isError() && NullSafe.string(result.text()).contains(STOPPED)) {
            // A stop a tool's own catch-all turned into an error.
            return Map.of("status", "needs_showing", "stopped", result.text());
        }
        return JsonUtil.readValue(result.text(), Map.class);
    }

    /// Runs what asks the user (a tool's part, called directly) as the call made again would: where it stops to show
    /// a detail first, it is run again, for its form.
    ///
    /// @param asks What asks the user.
    /// @param <T>  What it gives.
    /// @return What it gives once no detail is waiting to be shown.
    /// @throws NeedsShowing Past [#MOST_SHOWN] details.
    static <T> T again(final Supplier<T> asks) {
        for (int shown = 0; ; shown++) {
            try {
                return asks.get();
            } catch (final NeedsShowing stop) {
                if (shown >= MOST_SHOWN) {
                    throw stop;
                }
            }
        }
    }

    /// As [#again(Supplier)], for what gives nothing.
    ///
    /// @param asks What asks the user.
    static void again(final Runnable asks) {
        again(() -> {
            asks.run();
            return null;
        });
    }

    // A needs_showing result of a table newly shown first, its form on the same call made again; else null.
    @SuppressWarnings("unchecked")
    private static Map<String, Object> shortFormDetail(final ToolCall call, final ToolResult result) {
        final String text = result.text();
        if (text == null || !text.startsWith("{") || !text.contains("\"needs_showing\"")) {
            return null;
        }
        final Map<String, Object> answer;
        try {
            answer = JsonUtil.readValue(text, Map.class);
        } catch (final RuntimeException e) {
            return null;
        }
        if (!"needs_showing".equals(answer.get("status")) || !(answer.get("next") instanceof final Map<?, ?> next)
            || !call.name().equals(next.get("tool")) || !SHORT_FORM.equals(next.get("then"))
            || NEWLY_SHOWN_FIRST.stream().noneMatch(start -> shownFirst(String.valueOf(answer.get("table")), start))) {
            return null;
        }
        final Map<String, Object> arguments = NullSafe.isBlankString(call.arguments())
                ? Map.of()
                : JsonUtil.readValue(call.arguments(), Map.class);
        return sameCall(arguments, next)
                ? answer
                : null;
    }

    // Whether a table starts as given, under the heading naming what it is for or with none.
    private static boolean shownFirst(final String table, final String start) {
        return table.startsWith(start) || (table.startsWith("#") && table.contains("\n\n" + start));
    }

    // Whether the next call is the one made: every argument it names given, as given or as too long to repeat
    // (EventSourceStep.AS_IN_THIS_CALL), and none other.
    private static boolean sameCall(final Map<String, Object> given, final Map<?, ?> next) {
        if (!(next.get("arguments") instanceof final Map<?, ?> repeated) || repeated.size() != given.size()) {
            return false;
        }
        return repeated.entrySet().stream().allMatch(entry -> {
            final String name = String.valueOf(entry.getKey());
            return given.containsKey(name) && (Objects.equals(given.get(name), entry.getValue())
                                               || EventSourceStep.AS_IN_THIS_CALL.equals(entry.getValue()));
        });
    }
}
