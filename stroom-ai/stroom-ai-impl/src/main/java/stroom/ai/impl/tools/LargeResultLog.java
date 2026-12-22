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

package stroom.ai.impl.tools;

import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/// Logs a tool's result past [#LOGGED_PAST_CHARS] characters as it goes back to the agent (in Stroom AI's chat and
/// over /mcp alike, see [ToolCallGuard#run]): the tool, who called it, the result's size, whether it was outlined
/// and saved to the workspace ([LargeResults]), and its largest top-level parts. A result of a million characters and
/// more otherwise leaves no trace of which tool gave it or which of its parts made it so large.
public final class LargeResultLog {

    /// The most characters of a tool's result that go back without being logged.
    public static final int LOGGED_PAST_CHARS = 100_000;
    /// The most of a result's top-level parts logged, the largest first.
    public static final int PARTS_LOGGED = 10;

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(LargeResultLog.class);

    private LargeResultLog() {
        // Static only.
    }

    /// Logs the result at INFO where it is past [#LOGGED_PAST_CHARS] characters ([#describe]).
    ///
    /// @param tool   The tool's name.
    /// @param caller Who called it.
    /// @param result Its result, as it goes back.
    public static void logIfLarge(final String tool, final ToolCaller caller, final ToolResult result) {
        if (result == null || NullSafe.string(result.text()).length() <= LOGGED_PAST_CHARS) {
            return;
        }
        LOGGER.info(() -> describe(tool, NullSafe.get(caller, ToolCaller::kind), result.text(),
                result.structuredContent().isEmpty()
                        ? 0
                        : LargeResults.length(result.structuredContent()))
                .orElse(""));
    }

    /// @param tool            The tool's name.
    /// @param callerKind      Who called it, or null if not known.
    /// @param text            The result's text.
    /// @param structuredChars The characters of its structured content as JSON (sent beside the text over /mcp), 0
    ///                        if it has none.
    /// @return What is logged of a result past [#LOGGED_PAST_CHARS] characters: the tool, the caller, its size,
    /// whether it was outlined or saved, and its largest top-level parts ([#largestParts]); empty for one within it.
    public static Optional<String> describe(final String tool,
                                            final ToolCaller.Kind callerKind,
                                            final String text,
                                            final int structuredChars) {
        final String said = NullSafe.string(text);
        if (said.length() <= LOGGED_PAST_CHARS) {
            return Optional.empty();
        }
        final Map<String, Object> json = jsonObject(said);
        final StringBuilder sb = new StringBuilder("Large tool result: ").append(tool)
                .append(" for ").append(callerKind == null
                        ? "an unknown caller"
                        : callerKind)
                .append(", ").append(said.length()).append(" characters");
        if (structuredChars > 0) {
            sb.append(" (and ").append(structuredChars).append(" of structured content)");
        }
        sb.append(", ").append(outlining(json));
        if (json == null) {
            sb.append("; not a JSON object");
        } else {
            sb.append("; largest parts: ").append(largestParts(json, PARTS_LOGGED).stream()
                    .map(part -> part.key() + "=" + part.chars())
                    .collect(Collectors.joining(", ")));
        }
        return Optional.of(sb.toString());
    }

    /// @param json A result as a JSON object.
    /// @param most The most parts to give.
    /// @return Its top-level parts by their size as compact JSON, the largest first (in the result's order where
    /// alike), at most so many.
    public static List<Part> largestParts(final Map<String, Object> json, final int most) {
        final List<Part> parts = new ArrayList<>();
        json.forEach((key, value) -> parts.add(new Part(key, LargeResults.length(value))));
        parts.sort(Comparator.comparingInt(Part::chars).reversed());
        return List.copyOf(parts.subList(0, Math.min(most, parts.size())));
    }

    // Whether the result was outlined, given whole though saved, or neither, as its whole_result note says.
    private static String outlining(final Map<String, Object> json) {
        if (json == null || !(json.get(LargeResults.WHOLE_RESULT) instanceof final Map<?, ?> note)) {
            return "not outlined or saved";
        }
        final List<String> shortened = new ArrayList<>(JsonValues.strings(note.get("outlined")));
        shortened.addAll(JsonValues.strings(note.get("cut")));
        return shortened.isEmpty()
                ? "saved to " + note.get("saved") + " but given whole (nothing could be shortened)"
                : "outlined (" + String.join(", ", shortened) + "), saved whole to " + note.get("saved");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> jsonObject(final String text) {
        if (!text.startsWith("{")) {
            return null;
        }
        try {
            return JsonUtil.readValue(text, Map.class);
        } catch (final RuntimeException e) {
            return null;
        }
    }


    // --------------------------------------------------------------------------------


    /// A top-level part of a result and its size.
    ///
    /// @param key   The part's key.
    /// @param chars Its characters as compact JSON.
    public record Part(String key, int chars) {

    }
}
