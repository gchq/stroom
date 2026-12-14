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

package stroom.mcp.impl;

import stroom.ai.impl.tools.StroomTool;
import stroom.ai.impl.tools.ToolSchema;
import stroom.ai.impl.tools.ToolSchema.AnyOfSchema;
import stroom.ai.impl.tools.ToolSchema.ArraySchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/// Every tool argument name is snake_case (#5848, decided by the user 2026-12-14), at any depth of every tool's
/// arguments, but for the names listed in [RenamedArguments]; and no old name of an argument renamed so far
/// ([RenamedArguments#OLD_TO_NEW]) is left where it would tell the model to give it: in the tools' descriptions,
/// the bundled resources (server instructions, guides, conventions, skill templates, error rules) or the string
/// literals of the main code (hints, notes and results that hand arguments back for the next call).
///
/// An old name another tool still takes (e.g. `from` on propose_skill, a choice of source) is checked only in the
/// descriptions of the tools that don't take it, as text elsewhere may mean that tool's argument; one a tool not yet
/// renamed still takes ([RenamedArguments#NOT_YET_RENAMED]) is not checked in descriptions either, as another tool's
/// may name it (a propose_ tool's `edits` take `oldText`). An old name that is
/// a plain word (`since`, `timezone`) is only looked for written as an argument given a value (`since=`); one in
/// camelCase is looked for as a whole word.
class TestToolArgumentNames {

    private static final Pattern SNAKE_CASE = Pattern.compile("[a-z][a-z0-9]*(_[a-z0-9]+)*");
    private static final List<Path> RESOURCE_DIRS = List.of(
            Path.of("src/main/resources"),
            Path.of("../stroom-ai-impl/src/main/resources"));
    private static final List<Path> SOURCE_DIRS = List.of(
            Path.of("src/main/java"),
            Path.of("../stroom-ai-impl/src/main/java"));

    /// Text that has an old name in it but is not a tool argument, by file name and the literal text of the match's
    /// surroundings (see [#NOT_ARGUMENT_FORMS] for those recognised wherever they are).
    private static final Map<String, Set<String>> NOT_ARGUMENTS = Map.of(
            // A dashboard table's own setting, the most results it keeps.
            "DashboardSettings.java", Set.of("maxResults"),
            // The attribute naming each event's stream in a workspace events file.
            "EventsFile.java", Set.of("streamId"),
            // A JSON property of the extraction plan the chat keeps.
            "ExtractionPlan.java", Set.of("streamId"));

    /// Old names a tool's description names that are not arguments, by tool.
    private static final Map<String, Set<String>> NOT_ARGUMENTS_IN_DESCRIPTIONS = Map.of(
            // A dashboard table's own setting, the most results it keeps.
            "propose_dashboard_change", Set.of("maxResults"));

    /// Forms an old name takes in text that are never an argument: an XML attribute in an escaped Java string
    /// (`<stroom-event streamId=\"..\"`, a workspace events file's attribute) or in Markdown/JSON.
    private static final Pattern NOT_ARGUMENT_FORMS = Pattern.compile("^(=\\\\\"|=\")");

    private static List<StroomTool> tools;

    @BeforeAll
    static void makeTools() {
        tools = new EveryTool().tools();
    }

    @Test
    void everyArgumentNameIsSnakeCase() {
        final List<String> notSnakeCase = new ArrayList<>();
        final List<ArgumentName> names = argumentNames();
        for (final ArgumentName name : names) {
            if (!SNAKE_CASE.matcher(name.name()).matches() && !allowed(name)) {
                notSnakeCase.add(name.tool() + ": " + name.path());
            }
        }

        assertThat(names).hasSizeGreaterThan(1000);
        assertThat(notSnakeCase).isEmpty();
    }

    @Test
    void theNamesNotYetRenamedAreStillTaken() {
        // So each lane of the rename empties its part of the temporary list.
        final Map<String, Set<String>> taken = new HashMap<>();
        argumentNames().forEach(name -> taken.computeIfAbsent(name.tool(), tool -> new HashSet<>()).add(name.name()));
        final List<String> stale = new ArrayList<>();
        RenamedArguments.NOT_YET_RENAMED.forEach((tool, names) -> names.stream()
                .filter(name -> !taken.getOrDefault(tool, Set.of()).contains(name))
                .forEach(name -> stale.add(tool + ": " + name)));

        assertThat(stale).isEmpty();
    }

    @Test
    void theRenamedNamesAreNotStillTakenUnderTheirOldNames() {
        final List<String> both = new ArrayList<>();
        for (final StroomTool tool : tools) {
            final Set<String> taken = takenBy(tool);
            RenamedArguments.OLD_TO_NEW.forEach((old, renamed) -> {
                if (taken.contains(old) && taken.contains(renamed)) {
                    both.add(tool.definition().name() + ": " + old + " and " + renamed);
                }
            });
        }

        assertThat(both).isEmpty();
    }

    @Test
    void oldNamesAreNotInToolDescriptions() {
        final Set<String> notYetRenamed = new HashSet<>();
        RenamedArguments.NOT_YET_RENAMED.values().forEach(notYetRenamed::addAll);
        final List<String> found = new ArrayList<>();
        for (final StroomTool tool : tools) {
            // A tool may name another's argument not yet renamed (e.g. a propose_ tool's oldText).
            final Set<String> taken = new HashSet<>(takenBy(tool));
            taken.addAll(notYetRenamed);
            taken.addAll(NOT_ARGUMENTS_IN_DESCRIPTIONS.getOrDefault(tool.definition().name(), Set.of()));
            final List<String> texts = new ArrayList<>();
            texts.add(tool.definition().description());
            if (tool.definition().parameters() != null) {
                descriptions(tool.definition().parameters(), texts);
            }
            for (final String text : texts) {
                RenamedArguments.OLD_TO_NEW.keySet().stream()
                        .filter(old -> !taken.contains(old))
                        .filter(old -> mentions(text, old))
                        .forEach(old -> found.add(tool.definition().name() + ": " + old + " in '" + text + "'"));
            }
        }

        assertThat(found).isEmpty();
    }

    @Test
    void oldNamesAreNotInBundledResources() throws IOException {
        final Set<String> stillTaken = stillTaken();
        final List<String> found = new ArrayList<>();
        int files = 0;
        for (final Path dir : RESOURCE_DIRS) {
            assertThat(dir).isDirectory();
            for (final Path file : files(dir, path -> !path.toString().endsWith(".js"))) {
                files++;
                final String text = Files.readString(file);
                checked(file, text, stillTaken, found);
            }
        }

        assertThat(files).isPositive();
        assertThat(found).isEmpty();
    }

    @Test
    void oldNamesAreNotInStringLiterals() throws IOException {
        final Set<String> stillTaken = stillTaken();
        final List<String> found = new ArrayList<>();
        int literals = 0;
        for (final Path dir : SOURCE_DIRS) {
            assertThat(dir).isDirectory();
            for (final Path file : files(dir, path -> path.toString().endsWith(".java"))) {
                for (final String literal : JavaStrings.literals(Files.readString(file))) {
                    literals++;
                    checked(file, literal, stillTaken, found);
                }
            }
        }

        assertThat(literals).isGreaterThan(1000);
        assertThat(found).isEmpty();
    }

    @Test
    void literalsAreFoundInJavaSource() {
        final String source = String.join("\n",
                "// A comment with \"no literal\" in it.",
                "final char quote = '\"';",
                "final String text = \"streamId=\" + 'x' + \"a \\\"quoted\\\" word\";",
                "/* \"nor here\" */",
                "final String block = \"\"\"",
                "        a text block\"\"\";");

        assertThat(JavaStrings.literals(source))
                .containsExactly("streamId=", "a \\\"quoted\\\" word", "\n        a text block");
    }

    // Records each old name in the text that is still told to the model as an argument.
    private static void checked(final Path file,
                                final String text,
                                final Set<String> stillTaken,
                                final List<String> found) {
        final Set<String> notArguments = NOT_ARGUMENTS.getOrDefault(file.getFileName().toString(), Set.of());
        RenamedArguments.OLD_TO_NEW.keySet().stream()
                .filter(old -> !stillTaken.contains(old))
                .filter(old -> !notArguments.contains(old))
                .filter(old -> mentions(text, old))
                .forEach(old -> found.add(file + ": " + old + " in '" + around(text, old) + "'"));
    }

    // True if the text names the old argument: a camelCase name as a whole word, a plain word given a value.
    private static boolean mentions(final String text, final String old) {
        final boolean camelCase = !old.equals(old.toLowerCase());
        final Matcher matcher = Pattern.compile("(?<![A-Za-z0-9_])" + Pattern.quote(old) + (camelCase
                ? "(?![A-Za-z0-9_])"
                : "=")).matcher(text);
        while (matcher.find()) {
            final String after = text.substring(camelCase
                    ? matcher.end()
                    : matcher.end() - 1);
            if (!NOT_ARGUMENT_FORMS.matcher(after).find()) {
                return true;
            }
        }
        return false;
    }

    private static String around(final String text, final String old) {
        final int at = text.indexOf(old);
        return text.substring(Math.max(0, at - 40), Math.min(text.length(), at + old.length() + 40))
                .replace('\n', ' ');
    }

    private static List<Path> files(final Path dir, final Predicate<Path> wanted)
            throws IOException {
        try (final Stream<Path> paths = Files.walk(dir)) {
            return paths.filter(Files::isRegularFile).filter(wanted).sorted().toList();
        }
    }

    // The old names some tool still takes, with another meaning or not yet renamed.
    private static Set<String> stillTaken() {
        final Set<String> taken = new TreeSet<>();
        tools.forEach(tool -> taken.addAll(takenBy(tool)));
        taken.retainAll(RenamedArguments.OLD_TO_NEW.keySet());
        return taken;
    }

    private static Set<String> takenBy(final StroomTool tool) {
        final Set<String> taken = new HashSet<>();
        if (tool.definition().parameters() != null) {
            walk(tool.definition().name(), "", tool.definition().parameters(), name -> taken.add(name.name()));
        }
        return taken;
    }

    private static boolean allowed(final ArgumentName name) {
        for (final String allowed : RenamedArguments.VIS_ID_PATHS) {
            final String at = name.tool() + ":" + name.path();
            if (allowed.equals(at) || (allowed.endsWith(".*")
                                       && at.startsWith(allowed.substring(0, allowed.length() - 1)))) {
                return true;
            }
        }
        return RenamedArguments.NOT_YET_RENAMED.getOrDefault(name.tool(), Set.of()).contains(name.name());
    }

    private static List<ArgumentName> argumentNames() {
        final List<ArgumentName> names = new ArrayList<>();
        for (final StroomTool tool : tools) {
            if (tool.definition().parameters() != null) {
                walk(tool.definition().name(), "", tool.definition().parameters(), names::add);
            }
        }
        return names;
    }

    // Every argument name of a schema at any depth: object properties, array items and anyOf forms.
    private static void walk(final String tool,
                             final String at,
                             final ToolSchema schema,
                             final Consumer<ArgumentName> names) {
        switch (schema) {
            case final ObjectSchema object -> object.properties().forEach((key, property) -> {
                names.accept(new ArgumentName(tool, at + key, key));
                walk(tool, at + key + ".", property, names);
            });
            case final ArraySchema array -> {
                if (array.items() != null) {
                    walk(tool, at.isEmpty()
                            ? "[]."
                            : at.substring(0, at.length() - 1) + "[].", array.items(), names);
                }
            }
            case final AnyOfSchema anyOf -> anyOf.anyOf().forEach(form -> walk(tool, at, form, names));
            default -> {
                // No names in it.
            }
        }
    }

    // Every description in a schema, at any depth.
    private static void descriptions(final ToolSchema schema, final List<String> texts) {
        if (schema.description() != null) {
            texts.add(schema.description());
        }
        switch (schema) {
            case final ObjectSchema object -> object.properties().values().forEach(property ->
                    descriptions(property, texts));
            case final ArraySchema array -> {
                if (array.items() != null) {
                    descriptions(array.items(), texts);
                }
            }
            case final AnyOfSchema anyOf -> anyOf.anyOf().forEach(form -> descriptions(form, texts));
            default -> {
                // Described above.
            }
        }
    }


    // --------------------------------------------------------------------------------


    /// An argument's name, with its tool and where it is within the tool's arguments (e.g. `sources[].typeRoles`).
    private record ArgumentName(String tool, String path, String name) {

    }


    // --------------------------------------------------------------------------------


    /// Reads the string literals of Java source, as written (escapes left as they are): plain ones and text blocks,
    /// leaving out comments and character literals.
    static final class JavaStrings {

        private JavaStrings() {
            // Static methods only.
        }

        /// @param source Java source.
        /// @return Its string literals' contents, in order.
        static List<String> literals(final String source) {
            final List<String> literals = new ArrayList<>();
            int at = 0;
            while (at < source.length()) {
                final char c = source.charAt(at);
                if (source.startsWith("//", at)) {
                    at = end(source, source.indexOf('\n', at));
                } else if (source.startsWith("/*", at)) {
                    at = end(source, source.indexOf("*/", at + 2)) + 2;
                } else if (source.startsWith("\"\"\"", at)) {
                    final int close = source.indexOf("\"\"\"", at + 3);
                    literals.add(source.substring(at + 3, end(source, close)));
                    at = end(source, close) + 3;
                } else if (c == '"' || c == '\'') {
                    final int close = closing(source, at + 1, c);
                    if (c == '"') {
                        literals.add(source.substring(at + 1, close));
                    }
                    at = close + 1;
                } else {
                    at++;
                }
            }
            return literals;
        }

        // The index of the quote closing a literal opened just before from, past any escaped one.
        private static int closing(final String source, final int from, final char quote) {
            int at = from;
            while (at < source.length() && source.charAt(at) != quote && source.charAt(at) != '\n') {
                at += source.charAt(at) == '\\'
                        ? 2
                        : 1;
            }
            return Math.min(at, source.length());
        }

        private static int end(final String source, final int index) {
            return index < 0
                    ? source.length()
                    : index;
        }
    }
}
