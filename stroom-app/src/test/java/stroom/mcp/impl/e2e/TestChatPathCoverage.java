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

package stroom.mcp.impl.e2e;

import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/// Which of Stroom's tools work differently in the "Ask Stroom AI" chat from over `/mcp`, and which of those no
/// chat test reaches: a test of the chat (`TestAskStroomAi*`) that names the tool, or a chat replay script (a
/// test resource in `chat-replay/` beside the e2e tests, where there are any) that calls it.
///
/// A tool works differently in the chat where its own class uses what the chat's call context gives differently from
/// `/mcp`'s: the user's forms (`userQuestions()`, [stroom.ai.impl.tools.NeedsShowing], MCP elicitations), side
/// calls to the chat's model (`sideCalls()`), the session's workspace (`workspace()`, `userWorkspace()`,
/// `requireWorkspace(...)`), links (`links()`), the chat's place (`chatPlace()`), or the user's time zone
/// (`localZoneId()`, `preferredTimeZone()`). This is read from the tools' sources.
///
/// Only a tool whose own class shows that is checked: one no chat test reaches fails the test unless it is in
/// [#UNCOVERED] (the tools known to be reached by none), and one in that list that a test now reaches fails it too,
/// so the list is kept to what is still uncovered. A tool that does so only through a class it uses (a base class
/// or a helper) is reported in the log but not checked: that reading is by class name, and too broad to fail on
/// (every workspace tool's base class reads the workspace).
class TestChatPathCoverage {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TestChatPathCoverage.class);

    /// The tools that work differently in the chat, from their own class, that no chat test reaches yet.
    static final Set<String> UNCOVERED = Set.of(
            "check_index_template",
            "compare_activity",
            "copy_pipeline",
            "create_processor_filter",
            "describe_data_source",
            "describe_feed",
            "describe_template",
            "document_info",
            "draft_index_mapping",
            "elastic_index_templates",
            "fetch_events",
            "get_instructions",
            "list_data_sources",
            "processor_tasks",
            "propose_code_change",
            "propose_index_template",
            "read_annotation",
            "read_turn",
            "record_source_notes",
            "record_source_types",
            "reprocess_streams",
            "run_skill",
            "sequence_query",
            "set_processor_filter_enabled",
            "set_shape_handling",
            "step_records",
            "verify_index",
            "wait_for_processing",
            "write_documentation");

    // The modules that hold Stroom's tools, from the repository's root.
    private static final List<String> TOOL_SOURCES = List.of(
            "stroom-ai/stroom-ai-impl/src/main/java",
            "stroom-ai/stroom-mcp-impl/src/main/java");
    private static final String TOOL_NAMES =
            "stroom-ai/stroom-ai-impl/src/main/java/stroom/ai/impl/tools/ToolName.java";
    private static final String CHAT_TESTS = "stroom-app/src/test/java/stroom/ai/impl";
    private static final String CHAT_TEST_PREFIX = "TestAskStroomAi";
    private static final String REPLAY_SCRIPTS = "stroom-app/src/test/resources/stroom/mcp/impl/e2e/chat-replay";
    private static final Pattern REPLAY_CALL = Pattern.compile("\"tool\"\\s*:\\s*\"([a-z_0-9]+)\"");
    private static final Pattern TOOL_OF_CLASS = Pattern.compile(
            "super\\(ToolName\\.([A-Z_0-9]+)|ToolDefinition\\.builder\\(ToolName\\.([A-Z_0-9]+)");
    private static final Pattern TOOL_NAME_ENTRY = Pattern.compile("^\\s+([A-Z_0-9]+)\\(\"([a-z_0-9]+)\"\\)",
            Pattern.MULTILINE);
    private static final Map<String, Pattern> DIFFERS = differs();

    @Test
    void everyToolThatWorksDifferentlyInTheChatIsReachedByAChatTest() {
        final Path root = root();
        final Map<String, String> ids = toolIds(read(root.resolve(TOOL_NAMES)));
        final Map<Path, String> sources = sources(root);
        final Map<String, Set<String>> direct = new TreeMap<>();
        final Map<String, Set<String>> through = new TreeMap<>();
        final Map<String, Set<String>> helpers = new LinkedHashMap<>();
        sources.forEach((path, text) -> {
            final Set<String> differs = differs(text);
            if (!differs.isEmpty() && toolsOf(text).isEmpty()) {
                helpers.put(path.getFileName().toString().replaceFirst("\\.java$", ""), differs);
            }
        });
        sources.forEach((path, text) -> {
            final Set<String> differs = differs(text);
            for (final String tool : toolsOf(text)) {
                final String id = ids.getOrDefault(tool, tool);
                if (!differs.isEmpty()) {
                    direct.computeIfAbsent(id, key -> new TreeSet<>()).addAll(differs);
                }
                helpers.forEach((helper, uses) -> {
                    if (Pattern.compile("\\b" + helper + "\\b").matcher(text).find()) {
                        through.computeIfAbsent(id, key -> new TreeSet<>()).add(helper + " " + uses);
                    }
                });
            }
        });
        final String chatTests = chatTests(root);
        final Set<String> replayed = replayedTools(root);
        final List<String> uncovered = new ArrayList<>();
        final List<String> report = new ArrayList<>();
        direct.forEach((id, differs) -> {
            final String by = reachedBy(id, chatTests, replayed);
            report.add(id + " " + differs + ": " + (by == null
                    ? "reached by no chat test"
                    : by));
            if (by == null) {
                uncovered.add(id);
            }
        });
        final List<String> unchecked = new ArrayList<>();
        through.forEach((id, uses) -> {
            if (!direct.containsKey(id) && reachedBy(id, chatTests, replayed) == null) {
                unchecked.add(id + " (through " + String.join(", ", uses) + ")");
            }
        });
        LOGGER.info("Tools that work differently in the chat, from their own class:\n  {}",
                String.join("\n  ", report));
        LOGGER.info("Tools that may, through a class they use, that no chat test reaches (not checked):\n  {}",
                String.join("\n  ", unchecked));

        assertThat(direct).as("the tools' sources read").isNotEmpty();
        assertThat(uncovered)
                .as("tools that work differently in the chat that no chat test (TestAskStroomAi*, or a chat replay "
                    + "script) reaches; test each in the chat, or add it to UNCOVERED")
                .allMatch(UNCOVERED::contains);
        assertThat(UNCOVERED)
                .as("tools in UNCOVERED that a chat test now reaches, or that no longer work differently: take "
                    + "them out of the list")
                .allMatch(uncovered::contains);
    }

    /// @param text A class's source.
    /// @return What of the chat's call context it uses differently from `/mcp`'s, by name.
    static Set<String> differs(final String text) {
        final Set<String> differs = new TreeSet<>();
        DIFFERS.forEach((what, pattern) -> {
            if (pattern.matcher(text).find()) {
                differs.add(what);
            }
        });
        return differs;
    }

    /// @param text A class's source.
    /// @return The tools it defines, by their entries in `ToolName`.
    static Set<String> toolsOf(final String text) {
        final Set<String> tools = new TreeSet<>();
        final Matcher matcher = TOOL_OF_CLASS.matcher(text);
        while (matcher.find()) {
            tools.add(matcher.group(1) != null
                    ? matcher.group(1)
                    : matcher.group(2));
        }
        return tools;
    }

    /// @param text `ToolName`'s source.
    /// @return Each entry's name the agent calls it by.
    static Map<String, String> toolIds(final String text) {
        final Map<String, String> ids = new LinkedHashMap<>();
        final Matcher matcher = TOOL_NAME_ENTRY.matcher(text);
        while (matcher.find()) {
            ids.put(matcher.group(1), matcher.group(2));
        }
        return ids;
    }

    // What reaches a tool: a chat test that names it, or a replay script that calls it; null if nothing does.
    private static String reachedBy(final String id, final String chatTests, final Set<String> replayed) {
        if (chatTests.contains("\"" + id + "\"") || Pattern.compile("ToolName\\." + id.toUpperCase(
                java.util.Locale.ROOT) + "\\b").matcher(chatTests).find()) {
            return "named in a chat test";
        }
        return replayed.contains(id)
                ? "called by a chat replay"
                : null;
    }

    // The tools the chat replay scripts call, read from the scripts' text; none while there are no scripts.
    private static Set<String> replayedTools(final Path root) {
        final Set<String> tools = new TreeSet<>();
        final Path folder = root.resolve(REPLAY_SCRIPTS);
        if (!Files.isDirectory(folder)) {
            return tools;
        }
        try (final Stream<Path> files = Files.list(folder)) {
            files.filter(path -> path.toString().endsWith(".json"))
                    .forEach(path -> {
                        final Matcher matcher = REPLAY_CALL.matcher(read(path));
                        while (matcher.find()) {
                            tools.add(matcher.group(1));
                        }
                    });
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        return tools;
    }

    private static String chatTests(final Path root) {
        try (final Stream<Path> files = Files.list(root.resolve(CHAT_TESTS))) {
            final StringBuilder sb = new StringBuilder();
            files.filter(path -> path.getFileName().toString().startsWith(CHAT_TEST_PREFIX))
                    .sorted()
                    .forEach(path -> sb.append(read(path)).append('\n'));
            return sb.toString();
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Map<Path, String> sources(final Path root) {
        final Map<Path, String> sources = new TreeMap<>();
        for (final String folder : TOOL_SOURCES) {
            try (final Stream<Path> files = Files.walk(root.resolve(folder))) {
                files.filter(path -> path.toString().endsWith(".java"))
                        .forEach(path -> sources.put(path, read(path)));
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return sources;
    }

    // The repository's root: the test runs in stroom-app, or in the root.
    private static Path root() {
        Path path = Path.of("").toAbsolutePath();
        while (path != null && !Files.isDirectory(path.resolve(TOOL_SOURCES.getFirst()))) {
            path = path.getParent();
        }
        assertThat(path).as("the repository's root, above " + Path.of("").toAbsolutePath()).isNotNull();
        return path;
    }

    private static String read(final Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Map<String, Pattern> differs() {
        final Map<String, Pattern> differs = new LinkedHashMap<>();
        differs.put("forms", Pattern.compile("\\.userQuestions\\(\\)|\\bNeedsShowing\\.|\\bMcpElicitations\\."));
        differs.put("side calls", Pattern.compile("\\.sideCalls\\(\\)"));
        differs.put("workspace", Pattern.compile("\\.(workspace|userWorkspace)\\(\\)|\\.requireWorkspace\\("));
        differs.put("links", Pattern.compile("\\.links\\(\\)"));
        differs.put("chat place", Pattern.compile("\\.chatPlace\\(\\)"));
        differs.put("time zone", Pattern.compile("\\.localZoneId\\(\\)|\\.preferredTimeZone\\(\\)"));
        return differs;
    }
}
