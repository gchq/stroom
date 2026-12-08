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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import net.sf.saxon.s9api.Processor;
import net.sf.saxon.s9api.QName;
import net.sf.saxon.s9api.SaxonApiException;
import net.sf.saxon.s9api.XPathCompiler;
import net.sf.saxon.s9api.XPathSelector;
import net.sf.saxon.s9api.XdmAtomicValue;
import net.sf.saxon.s9api.XdmItem;
import net.sf.saxon.s9api.XdmValue;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/// The texts the regex rewrites of 2026-12-08 are checked over, old regex against new: every sample this repository
/// holds for the tools (the eval cases', the e2e fixtures', stroom-ai's test resources), and any directory named in
/// the `testRegexSampleDirs` system property (paths separated by the path separator; e.g. the real data kept outside
/// the repository, read and never copied), with random strings over a small alphabet; and XPath run by Saxon, as the
/// generated XSLT runs it.
public final class RegexSamples {

    /// The system property naming more directories of samples.
    public static final String EXTRA_DIRS = "testRegexSampleDirs";
    // The repository's own samples, from its root.
    private static final List<String> ROOTS = List.of(
            "stroom-app/src/test/resources/stroom/mcp/impl/e2e",
            "stroom-ai/stroom-ai-impl/src/test/resources",
            "stroom-ai/stroom-mcp-impl/src/test/resources");
    private static final Set<String> TEXT_SUFFIXES = Set.of("log", "txt", "csv", "tsv", "json", "jsonl", "ndjson",
            "yaml", "yml", "xml", "xsl", "xslt", "xsd", "md", "kv", "syslog", "cef", "leef", "out", "data", "dat");
    // A file's text read: the first so many characters (more with the property's directories, real data being big).
    private static final int MOST_CHARS = 512 * 1024;
    private static final int MOST_EXTRA_CHARS = 1024 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());
    private static List<Sample> samples;

    private RegexSamples() {
    }

    /// @return Every sample text: each file's text (its start, past a size), and for JSON and YAML each string
    /// value in it too (a sample held in an eval case, a record's field).
    public static synchronized List<Sample> samples() {
        if (samples == null) {
            final List<Sample> out = new ArrayList<>();
            final Path root = repositoryRoot();
            for (final String dir : ROOTS) {
                read(root.resolve(dir), MOST_CHARS, out);
            }
            final String extra = System.getProperty(EXTRA_DIRS);
            if (extra != null && !extra.isBlank()) {
                for (final String dir : extra.split(File.pathSeparator)) {
                    read(Path.of(dir.strip()), MOST_EXTRA_CHARS, out);
                }
            }
            samples = List.copyOf(out);
        }
        return samples;
    }

    /// @return Every distinct line of every sample, without its line end.
    public static List<String> lines() {
        final Set<String> out = new LinkedHashSet<>();
        for (final Sample sample : samples()) {
            sample.text().lines().forEach(out::add);
        }
        return List.copyOf(out);
    }

    /// @param alphabet The characters.
    /// @param longest  The longest string.
    /// @param count    How many to make.
    /// @param seed     The random seed.
    /// @return Distinct random strings over the alphabet, the empty string among them.
    public static List<String> random(final String alphabet, final int longest, final int count, final long seed) {
        final Random random = new Random(seed);
        final Set<String> out = new LinkedHashSet<>();
        out.add("");
        for (int i = 0; i < count; i++) {
            final int length = random.nextInt(longest + 1);
            final StringBuilder text = new StringBuilder();
            for (int c = 0; c < length; c++) {
                text.append(alphabet.charAt(random.nextInt(alphabet.length())));
            }
            out.add(text.toString());
        }
        return List.copyOf(out);
    }

    /// @param expression An XPath 3.1 expression of `$t`.
    /// @return A function evaluating it in Saxon (as the generated XSLT runs it) for a text, its items' string values
    /// joined by `|`, or `ERROR` and the error's message.
    public static Function<String, String> saxon(final String expression) {
        final XPathSelector selector = Saxon.compile(expression);
        return text -> {
            try {
                selector.setVariable(Saxon.T, new XdmAtomicValue(text));
                final XdmValue value = selector.evaluate();
                final List<String> items = new ArrayList<>();
                for (final XdmItem item : value) {
                    items.add(item.getStringValue());
                }
                return String.join("|", items);
            } catch (final SaxonApiException | RuntimeException e) {
                return "ERROR " + e.getMessage();
            }
        };
    }

    /// @param text A text.
    /// @return It as an XPath string literal.
    public static String literal(final String text) {
        return "'" + text.replace("'", "''") + "'";
    }

    private static Path repositoryRoot() {
        Path at = Path.of("").toAbsolutePath();
        while (at != null && !Files.isDirectory(at.resolve(ROOTS.getFirst()))) {
            at = at.getParent();
        }
        if (at == null) {
            throw new IllegalStateException("No repository root above " + Path.of("").toAbsolutePath());
        }
        return at;
    }

    private static void read(final Path dir, final int mostChars, final List<Sample> out) {
        if (!Files.isDirectory(dir)) {
            throw new IllegalArgumentException("No such directory of samples: " + dir);
        }
        try (Stream<Path> files = Files.walk(dir)) {
            for (final Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                final String name = file.getFileName().toString();
                final String suffix = name.contains(".")
                        ? name.substring(name.lastIndexOf('.') + 1).toLowerCase()
                        : "";
                if (TEXT_SUFFIXES.contains(suffix)) {
                    readFile(file, suffix, mostChars, out);
                }
            }
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void readFile(final Path file, final String suffix, final int mostChars, final List<Sample> out)
            throws IOException {
        final byte[] bytes = Files.readAllBytes(file);
        final String whole = new String(bytes, StandardCharsets.UTF_8);
        if (whole.indexOf('\u0000') >= 0) {
            return;
        }
        final String text = whole.length() > mostChars
                ? whole.substring(0, whole.lastIndexOf('\n', mostChars) + 1)
                : whole;
        out.add(new Sample(file.toString(), text));
        if (whole.length() > mostChars) {
            return;
        }
        final List<String> values = new ArrayList<>();
        try {
            if (Set.of("json", "jsonl", "ndjson").contains(suffix)) {
                if ("json".equals(suffix)) {
                    strings(JSON.readTree(text), values);
                } else {
                    for (final String line : text.lines().filter(line -> !line.isBlank()).toList()) {
                        strings(JSON.readTree(line), values);
                    }
                }
            } else if (Set.of("yaml", "yml").contains(suffix)) {
                strings(YAML.readTree(text), values);
            }
        } catch (final IOException e) {
            // Not parsed: its text alone.
            return;
        }
        final Set<String> distinct = new LinkedHashSet<>(values);
        int n = 0;
        for (final String value : distinct) {
            out.add(new Sample(file + "#" + n++, value));
        }
    }

    private static void strings(final JsonNode node, final List<String> out) {
        if (node == null) {
            return;
        }
        if (node.isTextual()) {
            out.add(node.textValue());
        } else if (node.isContainerNode()) {
            node.forEach(child -> strings(child, out));
        }
    }

    /// @param samples Samples.
    /// @return How many characters they hold, for a test's report.
    public static long characters(final List<Sample> samples) {
        return samples.stream().mapToLong(sample -> sample.text().length()).sum();
    }

    /// @param differences The texts on which old and new differ, with what each gave.
    /// @return A short report of the first few.
    public static String report(final Map<String, String> differences) {
        return differences.entrySet().stream().limit(5)
                .map(entry -> "'" + head(entry.getKey()) + "': " + head(entry.getValue()))
                .collect(Collectors.joining("\n"));
    }

    private static String head(final String text) {
        final String one = text.replace("\n", "\\n");
        return one.length() > 300
                ? one.substring(0, 300) + "..."
                : one;
    }

    /// A sample text.
    ///
    /// @param source Where it came from: its file, and for a string value in it, the value's number.
    /// @param text   Its text.
    public record Sample(String source, String text) {

    }

    // A shared Saxon processor, as Stroom's pipelines run it (the default configuration), and its compiled
    // expressions.
    private static final class Saxon {

        private static final Processor PROCESSOR = new Processor(false);
        private static final QName T = new QName("t");
        private static final Map<String, XPathSelector> COMPILED = new HashMap<>();

        private static synchronized XPathSelector compile(final String expression) {
            return COMPILED.computeIfAbsent(expression, e -> {
                try {
                    final XPathCompiler compiler = PROCESSOR.newXPathCompiler();
                    compiler.setLanguageVersion("3.1");
                    compiler.declareVariable(T);
                    return compiler.compile(e).load();
                } catch (final SaxonApiException x) {
                    throw new IllegalArgumentException(x.getMessage() + ": " + e, x);
                }
            });
        }
    }
}
