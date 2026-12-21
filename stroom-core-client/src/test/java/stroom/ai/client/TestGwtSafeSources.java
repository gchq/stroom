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

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/// Scans the AI chat's client and shared sources for what GWT's compiler can't compile, or its emulation of the
/// JRE does differently from the JVM, so a slip is caught by the unit tests rather than a long `gwtCompile` (or
/// in the browser). A line is exempt where it says why, in a `// gwt-safe: <reason>` comment.
class TestGwtSafeSources {

    private static final Path CLIENT = Path.of("stroom-core-client", "src", "main", "java", "stroom", "ai",
            "client");
    private static final Path SHARED = Path.of("stroom-core-shared", "src", "main", "java", "stroom", "ai",
            "shared");
    private static final String EXEMPT = "// gwt-safe:";

    // Tokens in code (not comments) of either, each with the safe way to do it.
    private static final List<Rule> RULES = List.of(
            new Rule(Pattern.compile("\\.getFirst\\(\\)"), "GWT's List has no getFirst(): use get(0)"),
            new Rule(Pattern.compile("\\.getLast\\(\\)"), "GWT's List has no getLast(): use get(size() - 1)"),
            new Rule(Pattern.compile("\\.reversed\\(\\)"),
                    "GWT has no reversed(): copy the list and use Collections.reverse"),
            new Rule(Pattern.compile("\\.formatted\\("), "GWT has no String.formatted: concatenate"),
            new Rule(Pattern.compile("String\\.format\\("), "GWT has no String.format: concatenate"),
            new Rule(Pattern.compile("^\\s*import\\s+java\\.time\\b"),
                    "GWT has no java.time: use epoch millis (MermaidGantt.wallClock, fieldsOf)"),
            new Rule(Pattern.compile("^\\s*import\\s+java\\.util\\.regex\\b"),
                    "GWT has no java.util.regex: scan the characters (or com.google.gwt.regexp in client code)"),
            new Rule(Pattern.compile("[(,]\\s*switch\\s*\\("),
                    "GWT's compiler can't clone a switch expression passed as an argument (\"switch expression "
                    + "cannot be cloned\"): assign it to a variable first, or use ifs"));

    // Tokens in code of the shared sources only, where the browser and the server must agree.
    private static final List<Rule> SHARED_RULES = List.of(
            new Rule(Pattern.compile("Character\\.is(Letter|LetterOrDigit|Digit)\\("),
                    "GWT's Character.isLetter, isLetterOrDigit and isDigit know only ASCII, the JVM's every "
                    + "script, so the browser and the server would disagree: compare with explicit ranges"));

    // A record's name and components (which may span lines), up to its body's brace.
    private static final Pattern RECORD = Pattern.compile(
            "\\brecord\\s+(\\w+)\\s*(?:<[^>]*>)?\\s*\\(([^)]*)\\)[^{]*\\{");
    // GWT 2.13 leaves the body of a record's implicit canonical constructor null where the record declares
    // another constructor: `new` of it fails in ControlFlowAnalyzer (JConstructor.isEmpty: "body is null"), as it
    // would for a record like AiGanttChart.Settings. A record declaring its canonical constructor (compact, as
    // MermaidGantt.Task does, or in full) compiles with others beside it.
    private static final String RECORD_CONSTRUCTORS = "GWT's compiler fails on a record with another constructor "
                                                      + "but no canonical one of its own (\"body is null\"): "
                                                      + "declare the canonical constructor (a compact one will "
                                                      + "do), or drop the other";

    @Test
    void theAiSourcesUseNothingGwtCantCompileOrEmulatesDifferently() {
        final Path root = root();
        final List<String> found = new ArrayList<>();
        for (final Path file : javaFiles(root.resolve(CLIENT))) {
            found.addAll(problems(root.relativize(file).toString(), read(file), false));
        }
        for (final Path file : javaFiles(root.resolve(SHARED))) {
            found.addAll(problems(root.relativize(file).toString(), read(file), true));
        }

        assertThat(found).as("GWT-unsafe code (exempt a line with \"" + EXEMPT + " <reason>\")").isEmpty();
    }

    @Test
    void eachUnsafeTokenIsFoundWithItsLineAndTheSafeWay() {
        final String source = """
                package x;

                import java.time.Instant;
                import java.util.regex.Pattern;

                final class X {
                    // A comment naming list.getFirst() is never code.
                    String a(final List<String> list) {
                        list.getFirst();
                        list.getLast();
                        list.reversed();
                        "%s".formatted(list);
                        String.format("%s", list);
                        list.add(switch (list.size()) {
                            case 0 -> "none";
                            default -> "some";
                        });
                        list.add(0, switch (list.size()) {
                            default -> "some";
                        });
                        return switch (list.size()) {
                            default -> "fine";
                        };
                    }

                    boolean b(final char c) {
                        return Character.isLetterOrDigit(c) || Character.isDigit(c) || Character.isLetter(c);
                    }

                    record Compact(List<String> names, String name) {
                        Compact {
                            names = List.copyOf(names);
                        }

                        Compact(final String name) {
                            this(List.of(), name);
                        }
                    }

                    record Settings(long[] view,
                                    String lane) {

                        static final Settings NONE = new Settings((String) null);

                        Settings(final String lane) {
                            this(null, lane);
                        }
                    }

                    record Full(Map<String, List<String>> names, String name) {
                        Full(final Map<String, List<String>> names, final String name) {
                            this.names = names;
                            this.name = "}" + name;
                        }

                        Full(final String name) {
                            this(Map.of(), name);
                        }
                    }

                    record Plain(long[] view, String lane) {
                        Plain withLane(final String other) {
                            return new Plain(view, other);
                        }
                    }
                }
                """;

        final List<String> client = problems("X.java", source, false);
        assertThat(client).hasSize(10);
        assertThat(client.get(0)).startsWith("X.java:3: ").contains("java.time");
        assertThat(client.get(1)).startsWith("X.java:4: ").contains("java.util.regex");
        assertThat(client.get(2)).startsWith("X.java:9: ").contains("get(0)");
        assertThat(client.get(3)).startsWith("X.java:10: ").contains("get(size() - 1)");
        assertThat(client.get(4)).startsWith("X.java:11: ").contains("Collections.reverse");
        assertThat(client.get(5)).startsWith("X.java:12: ").contains("formatted");
        assertThat(client.get(6)).startsWith("X.java:13: ").contains("String.format");
        assertThat(client.get(7)).startsWith("X.java:14: ").contains("cannot be cloned");
        assertThat(client.get(8)).startsWith("X.java:18: ").contains("cannot be cloned");
        // Only the record with another constructor and no canonical one of its own.
        assertThat(client.get(9)).startsWith("X.java:40: ").contains("record Settings")
                .contains("no canonical one");

        // In the shared sources, Character's ASCII-only tests too: once a line.
        final List<String> shared = problems("X.java", source, true);
        assertThat(shared).hasSize(11).anySatisfy(problem -> assertThat(problem).startsWith("X.java:27: ")
                .contains("ASCII"));
    }

    @Test
    void aLineSayingWhyItIsGwtSafeIsExempt() {
        final String source = """
                final class X {
                    void a(final List<String> list) {
                        list.getFirst(); // gwt-safe: a server-only class, never compiled by GWT
                        list.getLast(); // gwt-safe:
                    }

                    record Span(long[] view) { // gwt-safe: never reached from the client
                        Span() {
                            this(null);
                        }
                    }
                }
                """;

        // A comment without a reason exempts nothing.
        assertThat(problems("X.java", source, true)).singleElement().satisfies(problem -> assertThat(problem)
                .startsWith("X.java:4: "));
    }

    // Each problem in a source, as `<file>:<line>: <what> - <the safe way>`, in order of line.
    private static List<String> problems(final String file, final String source, final boolean shared) {
        final List<String> found = new ArrayList<>();
        final String[] lines = source.split("\n", -1);
        final String code = blanked(source);
        final String[] codeLines = code.split("\n", -1);
        final List<Rule> rules = new ArrayList<>(RULES);
        if (shared) {
            rules.addAll(SHARED_RULES);
        }
        final List<Integer> recordLines = new ArrayList<>();
        final List<String> recordProblems = new ArrayList<>();
        final Matcher record = RECORD.matcher(code);
        while (record.find()) {
            if (lacksItsCanonicalConstructor(record.group(1), record.group(2), bodyAt(code, record.end() - 1))) {
                recordLines.add(lineOf(source, record.start()));
                recordProblems.add("record " + record.group(1) + ": " + RECORD_CONSTRUCTORS);
            }
        }
        for (int i = 0; i < lines.length; i++) {
            final int line = i + 1;
            if (isExempt(lines[i])) {
                continue;
            }
            for (final Rule rule : rules) {
                if (rule.pattern().matcher(codeLines[i]).find()) {
                    found.add(file + ":" + line + ": " + lines[i].strip() + " - " + rule.safeWay());
                }
            }
            final int at = recordLines.indexOf(line);
            if (at >= 0) {
                found.add(file + ":" + line + ": " + recordProblems.get(at));
            }
        }
        return found;
    }

    // True for a record that declares a constructor other than its canonical one, but not its canonical one:
    // compact (`Name {`), or in full (its components' types, in order).
    private static boolean lacksItsCanonicalConstructor(final String name,
                                                        final String components,
                                                        final String body) {
        if (Pattern.compile("(?<![\\w.])" + name + "\\s*\\{").matcher(body).find()) {
            return false;
        }
        final List<String> canonical = types(components);
        boolean other = false;
        final Matcher constructor = Pattern.compile("(?<![\\w.]|new\\s)" + name + "\\s*\\(([^)]*)\\)\\s*\\{")
                .matcher(body);
        while (constructor.find()) {
            if (types(constructor.group(1)).equals(canonical)) {
                return false;
            }
            other = true;
        }
        return other;
    }

    // The types of a list of parameters or components, e.g. `[Map<String,List<String>>, String]` for
    // `final Map<String, List<String>> names, final String name`.
    private static List<String> types(final String parameters) {
        final List<String> types = new ArrayList<>();
        int depth = 0;
        int from = 0;
        for (int i = 0; i <= parameters.length(); i++) {
            final char c = i < parameters.length()
                    ? parameters.charAt(i)
                    : ',';
            if (c == '<') {
                depth++;
            } else if (c == '>') {
                depth--;
            } else if (c == ',' && depth == 0) {
                final String parameter = parameters.substring(from, i).replaceAll("@\\w+(\\.\\w+)*", "")
                        .replaceAll("\\bfinal\\b", "").strip();
                if (!parameter.isEmpty()) {
                    // All but the name, without spaces.
                    types.add(parameter.substring(0, parameter.length()
                                                     - parameter.replaceAll(".*?(\\w+)$", "$1").length())
                            .replaceAll("\\s", ""));
                }
                from = i + 1;
            }
        }
        return types;
    }

    // A block's text, from its opening brace in code (as [#blanked] gives it), its nested blocks blanked: only
    // what is directly in it, so a nested record's constructors are never taken for its own.
    private static String bodyAt(final String code, final int brace) {
        final StringBuilder sb = new StringBuilder();
        int depth = 0;
        for (int i = brace; i < code.length(); i++) {
            final char c = code.charAt(i);
            if (c == '}') {
                depth--;
                if (depth == 0) {
                    break;
                }
            }
            // A nested block's own braces kept, so a constructor's `{` follows its parameters.
            sb.append(depth == 1 || c == '\n'
                    ? c
                    : ' ');
            if (c == '{') {
                depth++;
            }
        }
        return sb.toString();
    }

    // A source with its comments, strings (text blocks among them) and characters blanked, its lines kept, so its
    // braces and names are code alone.
    private static String blanked(final String source) {
        final StringBuilder sb = new StringBuilder(source.length());
        int i = 0;
        while (i < source.length()) {
            final char c = source.charAt(i);
            final int end;
            if (source.startsWith("//", i)) {
                end = indexOrEnd(source, "\n", i);
            } else if (source.startsWith("/*", i)) {
                end = indexOrEnd(source, "*/", i + 2) + 2;
            } else if (source.startsWith("\"\"\"", i)) {
                end = closing(source, "\"\"\"", i + 3) + 3;
            } else if (c == '"' || c == '\'') {
                end = closing(source, String.valueOf(c), i + 1) + 1;
            } else {
                sb.append(c);
                i++;
                continue;
            }
            final int to = Math.min(end, source.length());
            for (int j = i; j < to; j++) {
                sb.append(source.charAt(j) == '\n'
                        ? '\n'
                        : ' ');
            }
            i = to;
        }
        return sb.toString();
    }

    // Where a string or character closes: the next delimiter not escaped by a backslash.
    private static int closing(final String source, final String delimiter, final int from) {
        int i = from;
        while (i < source.length() && !source.startsWith(delimiter, i)) {
            i += source.charAt(i) == '\\'
                    ? 2
                    : 1;
        }
        return Math.min(i, source.length());
    }

    private static int indexOrEnd(final String text, final String part, final int from) {
        final int at = text.indexOf(part, from);
        return at < 0
                ? text.length()
                : at;
    }

    // True for a line with a `// gwt-safe:` comment giving a reason.
    private static boolean isExempt(final String line) {
        final int at = line.indexOf(EXEMPT);
        return at >= 0 && !line.substring(at + EXEMPT.length()).isBlank();
    }

    private static int lineOf(final String text, final int offset) {
        int line = 1;
        for (int i = 0; i < offset; i++) {
            if (text.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    // The repository's root: the nearest directory up from here holding both source trees.
    private static Path root() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            if (Files.isDirectory(dir.resolve(CLIENT)) && Files.isDirectory(dir.resolve(SHARED))) {
                return dir;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("No repository root above " + Path.of("").toAbsolutePath());
    }

    private static List<Path> javaFiles(final Path dir) {
        try (Stream<Path> paths = Files.walk(dir)) {
            final List<Path> files = paths.filter(path -> path.toString().endsWith(".java")).sorted().toList();
            assertThat(files).as("the sources under " + dir).isNotEmpty();
            return files;
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String read(final Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }


    // --------------------------------------------------------------------------------


    // A token GWT can't compile or emulates differently, and the safe way to do it.
    private record Rule(Pattern pattern, String safeWay) {

    }
}
