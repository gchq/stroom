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


package stroom.ai.impl.downloads;

import stroom.ai.impl.workspace.MarkdownTables;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.shared.AiChartMarkers;
import stroom.ai.shared.AiDownloadMarkers;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// Turns a file offered for download into what is downloaded ([DownloadKind]), streaming it, never holding it all
/// in memory:
///
/// * a table to CSV (RFC 4180): a Markdown table's cells (their `\|` escapes undone, as Stroom writes a `|` in a
///   cell), or a CSV or TSV file's records;
/// * a document to Markdown: each `[chart:<id>]` marker as its chart's Mermaid block (as the chat draws it, and
///   "Copy as Markdown" copies it), each Stroom link (`?action=open-doc…`, `?action=open-stream…`) on Stroom's own
///   URL, each reference to an `/outputs/` file offered with it a relative link to that file's name, other
///   `/outputs/` files left as they are and listed at the end as not included, and `[downloads:…]` markers removed;
/// * any other file as it is.
///
/// Every file is read line by line, each line ended with `\n`, as the workspace stores it, so a file reads the
/// same on every node.
public final class DownloadConversion {

    /// The extensions of files served as they are, with their own extension.
    static final Set<String> AS_IS_EXTENSIONS = Set.of("json", "jsonl", "xml", "txt", "xsl", "xslt", "xsd");
    /// What the closing note of a document starts with, listing the `/outputs/` files it names that aren't in the
    /// download.
    static final String NOT_INCLUDED = "Not included in this download: ";

    private static final String OUTPUTS = "/outputs/";
    private static final String STROOM_LINK = "](?action=";
    // A workspace path in /outputs/, as far as it can be told in text (no spaces).
    private static final Pattern OUTPUT_PATH = Pattern.compile("/outputs/[A-Za-z0-9_][A-Za-z0-9._/-]*");
    private static final Pattern HEADING = Pattern.compile("^ {0,3}#{1,6}(\\s.*)?$");

    private DownloadConversion() {
        // Static only.
    }

    /// @param as   What the agent asked the file to be served as (`table` or `document`), or null to infer it.
    /// @param path The file's workspace path.
    /// @param file The file's content.
    /// @return How the file is served: as asked; else a CSV or TSV file, or a file that is only one Markdown table,
    /// as a table; a JSON, JSON Lines, XML or text file as it is; anything else as a document.
    /// @throws WorkspaceException if `as` isn't `table` or `document`, or a table is asked for of a file that
    /// isn't one.
    public static DownloadKind kind(final String as, final String path, final Path file) {
        final String extension = DownloadNames.extensionOf(path);
        final boolean table = isDelimited(extension) || isOnlyOneMarkdownTable(file);
        if (as == null || as.isBlank()) {
            if (table) {
                return DownloadKind.TABLE;
            }
            return AS_IS_EXTENSIONS.contains(extension)
                    ? DownloadKind.FILE
                    : DownloadKind.DOCUMENT;
        }
        final String asked = as.strip().toLowerCase(Locale.ROOT);
        if ("table".equals(asked)) {
            if (!table) {
                throw new WorkspaceException(path + " is not a table (a .csv or .tsv file, or a file that is only "
                                             + "one Markdown table), so it can't be offered as one. Offer it as a "
                                             + "document, or leave as out.");
            }
            return DownloadKind.TABLE;
        } else if ("document".equals(asked)) {
            return DownloadKind.DOCUMENT;
        }
        throw new WorkspaceException("as is table (served as CSV) or document (served as Markdown), not '" + as
                                     + "'.");
    }

    /// @param file A file.
    /// @return True if it holds one Markdown table and nothing else: every line that isn't blank a row, the second
    /// the separator row between its header and its rows.
    public static boolean isOnlyOneMarkdownTable(final Path file) {
        try (final BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            int lines = 0;
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                if (!line.strip().startsWith("|")) {
                    return false;
                }
                lines++;
                if (lines == 2 && !MarkdownTables.isSeparatorRow(line)) {
                    return false;
                }
            }
            return lines >= 2;
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /// Converts a file as it is to be downloaded, writing it to a stream, which is flushed but not closed.
    ///
    /// @param kind     How the file is served.
    /// @param path     The file's workspace path, which says the format of a table.
    /// @param file     The file's content.
    /// @param document What a document's conversion needs; unused for other kinds.
    /// @param out      Where to write it.
    /// @return What was written.
    /// @throws WorkspaceException if a table can't be read as its format.
    public static Converted convert(final DownloadKind kind,
                                    final String path,
                                    final Path file,
                                    final DocumentLinks document,
                                    final OutputStream out) {
        final CountingOutputStream counting = new CountingOutputStream(out);
        try {
            final Converted converted = switch (kind) {
                case TABLE -> table(path, file, counting);
                case DOCUMENT -> document(file, document, counting);
                case FILE -> asIs(file, counting);
            };
            return new Converted(counting.count(), converted.rows(), converted.sections());
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /// @param kind     How the file is served.
    /// @param path     The file's workspace path.
    /// @param file     The file's content.
    /// @param document What a document's conversion needs.
    /// @return What the file converts to, its size counted without anything being kept.
    public static Converted measure(final DownloadKind kind,
                                    final String path,
                                    final Path file,
                                    final DocumentLinks document) {
        return convert(kind, path, file, document, OutputStream.nullOutputStream());
    }

    /// @param file A stored workspace file.
    /// @return The SHA-256 hash of its lines, each ended with `\n`, in hex: the same for the file's content on any
    /// node, so a download can tell the file has changed since it was offered.
    public static String hash(final Path file) {
        try (final BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String line;
            while ((line = reader.readLine()) != null) {
                digest.update(line.getBytes(StandardCharsets.UTF_8));
                digest.update((byte) '\n');
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        } catch (final NoSuchAlgorithmException e) {
            // Every Java has SHA-256.
            throw new IllegalStateException(e);
        }
    }

    private static boolean isDelimited(final String extension) {
        return "csv".equals(extension) || "tsv".equals(extension);
    }

    // A table as CSV, its header first.
    private static Converted table(final String path, final Path file, final OutputStream out) throws IOException {
        final Writer writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
        final CSVPrinter printer = new CSVPrinter(writer, CSVFormat.RFC4180);
        final String extension = DownloadNames.extensionOf(path);
        long rows = 0;
        if (isDelimited(extension)) {
            final CSVFormat format = "tsv".equals(extension)
                    ? CSVFormat.TDF
                    : CSVFormat.DEFAULT;
            try (final BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8);
                    final CSVParser parser = CSVParser.parse(reader, format)) {
                boolean header = true;
                for (final CSVRecord record : parser) {
                    printer.printRecord(record.toList());
                    if (header) {
                        header = false;
                    } else {
                        rows++;
                    }
                }
            } catch (final UncheckedIOException e) {
                throw new WorkspaceException(path + " can't be read as " + extension.toUpperCase(Locale.ROOT)
                                             + ": " + e.getCause().getMessage());
            }
        } else {
            try (final BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                boolean header = true;
                boolean separator = true;
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isBlank()) {
                        continue;
                    }
                    if (header) {
                        header = false;
                    } else if (separator) {
                        separator = false;
                        if (MarkdownTables.isSeparatorRow(line)) {
                            continue;
                        }
                        rows++;
                    } else {
                        rows++;
                    }
                    printer.printRecord(MarkdownTables.parseRow(line));
                }
            }
        }
        printer.flush();
        return new Converted(0, rows, null);
    }

    // A file as it is, line by line.
    private static Converted asIs(final Path file, final OutputStream out) throws IOException {
        final Writer writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
        try (final BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                writer.write(line);
                writer.write('\n');
            }
        }
        writer.flush();
        return new Converted(0, null, null);
    }

    // A document as Markdown, with its markers, links and references made to work outside the chat.
    private static Converted document(final Path file,
                                      final DocumentLinks links,
                                      final OutputStream out) throws IOException {
        final Writer writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
        final Set<String> notIncluded = new LinkedHashSet<>();
        int sections = 0;
        try (final BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String fence = null;
            String line;
            while ((line = reader.readLine()) != null) {
                final String stripped = line.strip();
                if (fence != null) {
                    if (stripped.startsWith(fence)) {
                        fence = null;
                    }
                    writer.write(line);
                    writer.write('\n');
                    continue;
                }
                if (stripped.startsWith("```") || stripped.startsWith("~~~")) {
                    fence = stripped.substring(0, 3);
                    writer.write(line);
                    writer.write('\n');
                    continue;
                }
                final String converted = convertLine(line, links, notIncluded);
                if (converted == null) {
                    continue;
                }
                if (HEADING.matcher(converted).matches()) {
                    sections++;
                }
                writer.write(converted);
                writer.write('\n');
            }
        }
        if (!notIncluded.isEmpty()) {
            writer.write("\n---\n\n_" + NOT_INCLUDED);
            writer.write(String.join(", ", notIncluded.stream().map(path -> "`" + path + "`").toList()));
            writer.write("_\n");
        }
        writer.flush();
        return new Converted(0, null, sections);
    }

    // A line of a document outside code blocks, converted; null if it was only a downloads marker.
    private static String convertLine(final String line, final DocumentLinks links, final Set<String> notIncluded) {
        String converted = line;
        if (AiDownloadMarkers.hasMarker(converted)) {
            converted = AiDownloadMarkers.replace(converted, id -> "");
            if (converted.isBlank()) {
                return null;
            }
        }
        if (AiChartMarkers.hasMarker(converted)) {
            converted = AiChartMarkers.expand(converted, links.chartOf());
        }
        if (links.stroomUrl() != null && converted.contains(STROOM_LINK)) {
            converted = converted.replace(STROOM_LINK, "](" + links.stroomUrl() + "?action=");
        }
        if (converted.contains(OUTPUTS)) {
            converted = linkOffered(converted, links.offered(), notIncluded);
        }
        return converted;
    }

    // A line with each reference to a file offered with the document made a link to it, and every other /outputs/
    // file it names added to those not included.
    private static String linkOffered(final String line,
                                      final Map<String, String> offered,
                                      final Set<String> notIncluded) {
        final List<String> paths = new ArrayList<>(offered.keySet());
        // Longest first, so /outputs/a.csv.md is never taken for /outputs/a.csv.
        paths.sort(Comparator.comparingInt(String::length).reversed());
        final StringBuilder sb = new StringBuilder();
        int from = 0;
        int at = line.indexOf(OUTPUTS);
        while (at >= 0) {
            if (at > 0 && isPathChar(line.charAt(at - 1))) {
                // Part of something else, e.g. a URL.
                at = line.indexOf(OUTPUTS, at + 1);
                continue;
            }
            final String path = offeredAt(line, at, paths);
            if (path != null) {
                final String name = offered.get(path);
                final String target = encode(name);
                int start = at;
                int end = at + path.length();
                final String replacement;
                if (line.startsWith("](", start - 2) && line.startsWith(")", end)) {
                    // A link's target.
                    replacement = target;
                } else if (start > 0 && line.charAt(start - 1) == '[' && line.startsWith("](", end)) {
                    // A link's text.
                    replacement = linkText(name);
                } else {
                    if (start > 0 && line.charAt(start - 1) == '`' && line.startsWith("`", end)) {
                        start--;
                        end++;
                    }
                    replacement = "[" + linkText(name) + "](" + target + ")";
                }
                sb.append(line, from, start).append(replacement);
                from = end;
                at = line.indexOf(OUTPUTS, end);
            } else {
                final Matcher matcher = OUTPUT_PATH.matcher(line).region(at, line.length());
                if (matcher.lookingAt()) {
                    notIncluded.add(matcher.group().replaceAll("[./]+$", ""));
                }
                at = line.indexOf(OUTPUTS, at + 1);
            }
        }
        return sb.append(line.substring(from)).toString();
    }

    // The offered path the line names at a place, if any: the whole path, not the start of a longer one.
    private static String offeredAt(final String line, final int at, final List<String> paths) {
        for (final String path : paths) {
            if (line.startsWith(path, at) && endsThere(line, at + path.length())) {
                return path;
            }
        }
        return null;
    }

    // True if a path ends at a place in a line: nothing more of a path follows (a full stop ending a sentence
    // doesn't count).
    private static boolean endsThere(final String line, final int end) {
        if (end >= line.length()) {
            return true;
        }
        final char next = line.charAt(end);
        if (next == '.') {
            return end + 1 >= line.length() || !isPathChar(line.charAt(end + 1));
        }
        return !isPathChar(next);
    }

    private static boolean isPathChar(final char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '-'
               || c == '/' || c == '.';
    }

    // A file's name as a relative link's target, every character but the unreserved ones percent-encoded.
    static String encode(final String name) {
        return URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String linkText(final String name) {
        return name.replace("[", "\\[").replace("]", "\\]");
    }

    /// What a document's conversion needs.
    ///
    /// @param chartOf   The Mermaid block of a chart's id, from the chat's tool results, or null if it isn't known.
    /// @param stroomUrl Stroom's public URL, ending with `/`, for its links; null to leave them as they are.
    /// @param offered   The files offered with the document (it too), by workspace path: the names they download
    ///                  as.
    public record DocumentLinks(Function<String, String> chartOf, String stroomUrl, Map<String, String> offered) {

        public DocumentLinks {
            offered = offered == null
                    ? Map.of()
                    : Map.copyOf(offered);
            chartOf = chartOf == null
                    ? id -> null
                    : chartOf;
        }

        /// @param stroomUrl Stroom's public URL, or null.
        /// @return It ending with `/`, or null.
        public static String withSlash(final String stroomUrl) {
            if (stroomUrl == null || stroomUrl.isBlank()) {
                return null;
            }
            final String url = stroomUrl.strip();
            return url.endsWith("/")
                    ? url
                    : url + "/";
        }
    }

    /// What a conversion wrote.
    ///
    /// @param bytes    How many bytes.
    /// @param rows     For a table, how many rows of data (not its header); else null.
    /// @param sections For a document, how many headings; else null.
    public record Converted(long bytes, Long rows, Integer sections) {

    }

    // Counts what is written through it, never closing the stream it writes to.
    private static final class CountingOutputStream extends FilterOutputStream {

        private long count;

        private CountingOutputStream(final OutputStream out) {
            super(out);
        }

        @Override
        public void write(final int b) throws IOException {
            out.write(b);
            count++;
        }

        @Override
        public void write(final byte[] b, final int off, final int len) throws IOException {
            out.write(b, off, len);
            count += len;
        }

        @Override
        public void close() throws IOException {
            flush();
        }

        private long count() {
            return count;
        }
    }
}
