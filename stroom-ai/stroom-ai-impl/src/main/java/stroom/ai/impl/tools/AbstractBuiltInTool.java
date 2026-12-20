/*
 * Copyright 2016-2026 Crown Copyright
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

import stroom.ai.impl.tools.ToolSchema.ArraySchema;
import stroom.ai.impl.tools.ToolSchema.IntegerSchema;
import stroom.ai.impl.tools.ToolSchema.StringSchema;
import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.ai.impl.tools.time.UserTimeZones;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.util.json.JsonUtil;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Convenience base for {@link StroomTool}s that need to read their call arguments.
 */
public abstract class AbstractBuiltInTool implements StroomTool {

    private final ToolName toolName;

    /// @param toolName The tool's name: the one its definition takes ([ToolDefinition#builder(ToolName)]).
    protected AbstractBuiltInTool(final ToolName toolName) {
        this.toolName = Objects.requireNonNull(toolName, "toolName");
    }

    /// @return The tool's name, as the agent calls it.
    public final ToolName toolName() {
        return toolName;
    }

    /// The time zone of a call that has times in it: its `time_zone` argument ([UserTimeZones#ARG]), else the
    /// user's Stroom time zone preference, or UTC where that zone isn't known.
    ///
    /// @param request The call.
    /// @param context The call's context.
    /// @return The zone.
    /// @throws WorkspaceException for a zone that isn't one, saying what to give.
    protected ToolTimeZone timeZone(final ToolCall request, final ToolCallContext context) {
        try {
            return UserTimeZones.resolve(stringArg(request, UserTimeZones.ARG), context);
        } catch (final ToolRefusal e) {
            throw new WorkspaceException(e.getMessage());
        }
    }

    /**
     * @return the value of the named string argument, trimmed, or null if it was absent or blank.
     */
    protected String stringArg(final ToolCall request, final String name) {
        final String json = request.arguments();
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            final Map<?, ?> args = JsonUtil.readValue(json, Map.class);
            final Object value = args == null
                    ? null
                    : args.get(name);
            if (value == null) {
                return null;
            }
            final String str = text(value).trim();
            return str.isEmpty()
                    ? null
                    : str;
        } catch (final RuntimeException e) {
            return null;
        }
    }

    /**
     * @return the value of the named string argument exactly as given (not trimmed), or null if it was absent.
     */
    protected String rawArg(final ToolCall request, final String name) {
        final String json = request.arguments();
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            final Map<?, ?> args = JsonUtil.readValue(json, Map.class);
            final Object value = args == null
                    ? null
                    : args.get(name);
            return value == null
                    ? null
                    : text(value);
        } catch (final RuntimeException e) {
            return null;
        }
    }

    // A text argument's value: JSON given where text is taken (an object, as a workspace file holding JSON is put in)
    // written out as JSON, not as Java writes a map, which no tool can read (e.g. an example index template would be
    // refused as not JSON, as "{index_patterns=[...").
    private static String text(final Object value) {
        return value instanceof Map<?, ?> || value instanceof List<?>
                ? JsonUtil.writeValueAsString(value)
                : String.valueOf(value);
    }

    /**
     * @return the value of the named whole-number argument, or null if it was absent or not a whole number.
     */
    protected Integer intArg(final ToolCall request, final String name) {
        final String value = stringArg(request, name);
        if (value == null) {
            return null;
        }
        try {
            final double number = Double.parseDouble(value);
            return number == Math.rint(number) && Math.abs(number) <= Integer.MAX_VALUE
                    ? (int) number
                    : null;
        } catch (final NumberFormatException e) {
            return null;
        }
    }

    /// Reads a list of strings argument, e.g. a list of UUIDs. The model may give it as a JSON array, or as one
    /// string with the items separated by commas, and both are accepted.
    ///
    /// @param request The model's call.
    /// @param name    The argument's name.
    /// @return The items, trimmed, without empty or repeated ones. Empty if the argument is absent.
    /// @throws WorkspaceException if the arguments are not valid JSON.
    public static List<String> stringListArg(final ToolCall request, final String name) {
        final Object value = argsMap(request).get(name);
        final List<String> items = new ArrayList<>();
        if (value instanceof final List<?> list) {
            for (final Object item : list) {
                if (item != null) {
                    items.add(String.valueOf(item));
                }
            }
        } else if (value != null) {
            items.addAll(Arrays.asList(String.valueOf(value).split(",")));
        }
        return items.stream()
                .map(String::strip)
                .filter(item -> !item.isEmpty())
                .distinct()
                .toList();
    }

    /// @param request The model's call.
    /// @return Its arguments, or an empty map if it has none.
    /// @throws WorkspaceException if they are not valid JSON.
    public static Map<?, ?> argsMap(final ToolCall request) {
        final String json = request.arguments();
        if (json == null || json.isBlank()) {
            return Collections.emptyMap();
        }
        try {
            final Map<?, ?> args = JsonUtil.readValue(json, Map.class);
            return args == null
                    ? Collections.emptyMap()
                    : args;
        } catch (final RuntimeException e) {
            throw new WorkspaceException("The arguments are not valid JSON.");
        }
    }

    /// @param toolName A tool that works on the chat itself, e.g. its history.
    /// @return What the caller is told when the tool is called in a session that isn't a chat.
    public static String onlyInAChat(final String toolName) {
        return "Error: " + toolName + " can only be used in a chat.";
    }

    /// @param description What the list holds.
    /// @return The schema of a list of strings argument.
    public static ArraySchema stringArraySchema(final String description) {
        return ArraySchema.builder()
                .items(StringSchema.builder().build())
                .description(description)
                .build();
    }

    /// A list of stream ids, as whole numbers: with string items a small model sent `[]`, blanks or `["[1, 2]"]`;
    /// with integer items it sent the ids. Read it with a lenient parser all the same, as other clients send strings.
    ///
    /// @param description What the stream ids are.
    /// @return The schema of an optional list of stream ids, which may be given empty.
    public static ArraySchema streamIdsSchema(final String description) {
        return ArraySchema.builder()
                .items(new IntegerSchema(ToolDescription.of("A stream id.")))
                .description(description)
                .build();
    }

    /// @param description What the stream ids are.
    /// @return The schema of a list of stream ids that holds at least one when given: for an argument that is
    /// required, or that means nothing when empty.
    public static ArraySchema nonEmptyStreamIdsSchema(final String description) {
        return ArraySchema.builder()
                .items(new IntegerSchema(ToolDescription.of("A stream id.")))
                .description(description)
                .minItems(1)
                .build();
    }
}
