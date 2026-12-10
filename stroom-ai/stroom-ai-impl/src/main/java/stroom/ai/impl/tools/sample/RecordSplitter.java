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

package stroom.ai.impl.tools.sample;

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolText;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.regex.Pattern;

/// Splits the start of one stream part into records, using the same detection as the profile of a sample
/// ([SampleProfiler]). Each record comes with its structured view where the format has one (a JSON record's flattened
/// fields, an XML record's leaf texts and attributes, a delimited row's columns, a key=value line's pairs, and, among
/// lines of no one format, a line that is one whole JSON object's fields), which [Shapes] signs it by.
///
/// The records are the items of a JSON array (or of the array one JSON object wraps them in), XML fragments
/// (several root elements, one `<Event>` a line, each keeping its namespace), the children of an XML document's
/// root, records of several lines (a log entry and its stack trace), Kubernetes CRI records (partial lines to their
/// full one), the data lines of a log whose columns a directive line names (W3C, Zeek), records of delimited text
/// whose quoted values hold new lines, or lines, with the header line of delimited text given apart.
///
/// A text cut off at the end (only the start of the part was read) loses only its cut-off last record: JSON arrays
/// and XML are read incrementally, so the complete records before the cut still count.
public final class RecordSplitter {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(RecordSplitter.class);

    /// The most records split by default.
    public static final int MAX_RECORDS = 5000;
    /// A JSON array's items.
    public static final String JSON_ARRAY = SampleProfiler.JSON_ARRAY;
    /// The items of the array one JSON object wraps them in.
    public static final String JSON_OBJECT = SampleProfiler.JSON_OBJECT;
    /// XML fragments.
    public static final String XML_FRAGMENTS = SampleProfiler.XML_FRAGMENTS;
    /// The children of an XML document's root.
    public static final String XML = SampleProfiler.XML;
    /// A JSON object a line.
    public static final String JSON_LINES = SampleProfiler.JSON_LINES;
    /// Delimited text.
    public static final String DELIMITED = SampleProfiler.DELIMITED;
    /// Text of no format known, a line a record.
    public static final String UNKNOWN_TEXT = SampleProfiler.UNKNOWN_TEXT;

    // Where a document's records go in its root's tags (Chunk.root).
    private static final String RECORDS_PLACE = "{records}";
    // The lines profiled to tell whether a part's lines read as an earlier part's did.
    private static final int PROBE_LINES = 200;
    // Fewer lines than this are too few for a profile to tell their own delimiter surely.
    private static final int SHORT_LINES = 10;
    // The settings of a line format's profile that its records are split by: those of a later part's must be the
    // same for it to be split by the earlier part's.
    private static final List<String> SPLIT_SETTINGS = List.of(SplitterSpec.CONTINUATION, "record_start",
            "record_end", "header_directive", "comment_prefix", "columns", "delimiter", "has_header",
            "quoted_newlines");
    private static final Pattern NAMESPACE_DECLARATION = ToolText.re("\\s+xmlns(:\\w+)?=\"[^\"]*\"");

    private RecordSplitter() {
        // Static methods only.
    }

    /// Splits text into at most [#MAX_RECORDS] records.
    ///
    /// @param text The start of one stream part.
    /// @return Its records.
    public static Chunk split(final String text) {
        return split(text, MAX_RECORDS, false);
    }

    /// Splits text into records.
    ///
    /// @param text       The start of one stream part.
    /// @param maxRecords The most records to return.
    /// @param truncated  True if only the start of the part was read: a cut-off last record is dropped.
    /// @return Its records.
    /// @throws RuntimeException if the part can't be split (a JSON line that doesn't parse among JSON lines, say):
    /// the caller says it couldn't split the part.
    public static Chunk split(final String text, final int maxRecords, final boolean truncated) {
        return splitFor(text, maxRecords, truncated, null).chunk();
    }

    /// Splits text into records as [#split(String, int, boolean)] does, but for text of lines read as an earlier
    /// part's were: the line format and its profile detected there are used again where the first lines of this
    /// text read the same way, rather than detected afresh over all of them (survey_feed reads many streams of one
    /// feed, and seen in testing, 2026-12-03, detecting each stream's format took most of the time it spent reading
    /// it). Where the text doesn't fit them, or is no text of lines, it is split as [#split(String, int, boolean)]
    /// splits it.
    ///
    /// @param text       The start of one stream part.
    /// @param maxRecords The most records to return.
    /// @param truncated  True if only the start of the part was read: a cut-off last record is dropped.
    /// @param known      The line format detected in an earlier part, or null to detect it.
    /// @return Its records, and the line format they were split by (null for a text not of lines).
    /// @throws RuntimeException if the part can't be split, as [#split(String, int, boolean)] does.
    public static Split splitFor(final String text,
                                 final int maxRecords,
                                 final boolean truncated,
                                 final Detected known) {
        // Read as Stroom's parsers read it (as the dry run does): the characters XML 1.0 doesn't allow taken out
        // first. Seen: JSON lines holding a raw form feed and NUL inside a string failed to parse, and the survey
        // called the feed unreadable, where Stroom processed it.
        final String trimmed = ToolText.lstrip(StroomInput.asParsed(text), "﻿\r\n ");
        final String head = trimmed.isEmpty()
                ? ""
                : trimmed.substring(0, 1);
        if ("[".equals(head)) {
            return new Split(jsonArray(trimmed, maxRecords, truncated), null);
        }
        if ("{".equals(head)) {
            final Map.Entry<String, List<Object>> wrapped = SampleProfiler.wrappedRecords(ToolText.rstrip(trimmed));
            if (wrapped != null) {
                // One object wrapping the records (CloudTrail's Records): its items are the records.
                final List<Object> items = wrapped.getValue().subList(0, Math.min(maxRecords,
                        wrapped.getValue().size()));
                // Each item's text as the stream holds it, not written again (stream-paths audit, 2026-11-30:
                // written with ToolJson.dumps, non-ASCII was escaped, numbers re-spelt and repeated keys dropped, in
                // fetch_events' records, scoped texts and survey examples).
                final List<String> raw = itemTexts(ToolText.rstrip(trimmed), wrapped.getKey());
                final List<String> records = new ArrayList<>();
                final List<Map<String, Object>> parsed = new ArrayList<>();
                for (int index = 0; index < items.size(); index++) {
                    records.add(raw.size() >= items.size()
                            ? raw.get(index)
                            : ToolJson.dumps(items.get(index)));
                    parsed.add(SampleProfiler.flatten(items.get(index)));
                }
                return new Split(new Chunk(JSON_OBJECT, records, parsed, null, null, List.of()), null);
            }
        }
        if ("<".equals(head) && !ToolText.match(SampleProfiler.SYSLOG_5424, trimmed)
            && !ToolText.match(SampleProfiler.SYSLOG_3164, trimmed)) {
            final Chunk chunk = xmlRecords(trimmed, maxRecords);
            if (chunk != null) {
                return new Split(chunk, null);
            }
        }
        List<String> lines = ToolText.nonBlankLines(trimmed);
        if (truncated && !lines.isEmpty() && !trimmed.endsWith("\n") && !trimmed.endsWith("\r")) {
            lines = lines.subList(0, lines.size() - 1);
            if (lines.isEmpty()) {
                return new Split(new Chunk(UNKNOWN_TEXT, List.of(), List.of(), null, null, List.of(),
                        longerThanRead(trimmed)), null);
            }
        }
        if (known != null && (fits(lines, known) || cellsAsKnown(lines, known))) {
            try {
                return new Split(splitLines(lines, known.info(), maxRecords, truncated), known);
            } catch (final RuntimeException e) {
                // Lines further in that don't read as the first did (a line that isn't JSON among JSON lines): the
                // format detected over all of them, as for any part.
                LOGGER.debug("Lines not split as the format detected before: {}", e.getMessage());
            }
        }
        final Map<String, Object> info = SampleProfiler.profile(String.join("\n",
                lines.subList(0, Math.min(maxRecords + 1, lines.size()))), SampleProfiler.MAX_RECORDS);
        return new Split(splitLines(lines, info, maxRecords, truncated),
                new Detected((String) info.get("format"), info));
    }

    /// Splits lines by a line format detected elsewhere (over more lines than these), whether or not they read as it
    /// on their own: a part too short to tell its format read as the format decided over a survey's lines together.
    ///
    /// @param lines      The lines, a record each.
    /// @param detected   The line format and its profile.
    /// @param maxRecords The most records to return.
    /// @return Their records.
    /// @throws RuntimeException if the lines can't be split so (a line that isn't JSON among JSON lines).
    public static Chunk splitLinesAs(final List<String> lines, final Detected detected, final int maxRecords) {
        return splitLines(lines, detected.info(), maxRecords, false);
    }

    // Whether lines read as an earlier part's did: their first PROBE_LINES profile as the same format, with the same
    // settings the split goes by.
    private static boolean fits(final List<String> lines, final Detected known) {
        final Map<String, Object> probe = SampleProfiler.profile(String.join("\n",
                lines.subList(0, Math.min(PROBE_LINES, lines.size()))), SampleProfiler.MAX_RECORDS);
        if (!Objects.equals(probe.get("format"), known.format())) {
            return false;
        }
        for (final String key : SPLIT_SETTINGS) {
            if (!Objects.equals(probe.get(key), known.info().get(key))) {
                return false;
            }
        }
        return true;
    }

    // Whether lines too few to profile surely are cells of an earlier part's headerless delimited lines: each holds
    // its delimiter between as many cells. Seen 2026-12-04: a NUL-separated part of two records profiled as ','
    // (its messages' commas), and its fields ran together.
    private static boolean cellsAsKnown(final List<String> lines, final Detected known) {
        if (lines.isEmpty() || lines.size() >= SHORT_LINES || !DELIMITED.equals(known.format())
            || Boolean.TRUE.equals(known.info().get("has_header")) || known.info().get("header_directive") != null
            || !(known.info().get("delimiter") instanceof final String delimiter) || delimiter.isEmpty()
            || !(known.info().get("columns") instanceof final List<?> columns) || columns.size() < 2) {
            return false;
        }
        return lines.stream().allMatch(line -> line.split(Pattern.quote(delimiter), -1).length == columns.size());
    }

    // Said of a head that holds no whole record: its first line runs past the read.
    private static String longerThanRead(final String text) {
        return "its first record is longer than the read (" + String.format(Locale.ROOT, "%,d", text.length())
               + " characters, with no line end): no whole record was read";
    }

    /// Splits text from further into a part as the part's start was split: lines of mixed formats a record a line,
    /// whichever formats a stretch of them happens to hold (a run of one format would otherwise read as that format,
    /// not as the part's), and other formats as [#split(String, int, boolean)] does.
    ///
    /// @param format     The format the part's start was read as.
    /// @param text       Text from further in, after any header line the part's records follow.
    /// @param maxRecords The most records to return.
    /// @param truncated  True if the text stops short of its last record's end: a cut-off last record is dropped.
    /// @return Its records.
    public static Chunk splitAs(final String format,
                                final String text,
                                final int maxRecords,
                                final boolean truncated) {
        if (!SampleProfiler.MIXED_LINES.equals(format)) {
            return split(text, maxRecords, truncated);
        }
        List<String> lines = ToolText.nonBlankLines(ToolText.lstrip(StroomInput.asParsed(text), "﻿\r\n "));
        if (truncated && !lines.isEmpty() && !text.endsWith("\n") && !text.endsWith("\r")) {
            lines = lines.subList(0, lines.size() - 1);
        }
        final List<String> records = new ArrayList<>(lines.subList(0, Math.min(maxRecords, lines.size())));
        return new Chunk(format, records, jsonViews(records), null, null, List.of());
    }

    private static Chunk splitLines(final List<String> lines,
                                    final Map<String, Object> info,
                                    final int maxRecords,
                                    final boolean truncated) {
        final String format = (String) info.get("format");
        final List<String> first = lines.subList(0, Math.min(maxRecords, lines.size()));
        if (Boolean.TRUE.equals(info.get(SplitterSpec.CONTINUATION))) {
            // An entry and the lines that continue it (a stack trace): one record, signed by its first line, not a
            // shape per frame.
            return grouped(format, SplitterDryRun.groupLines(lines, (String) info.get("record_start")), maxRecords,
                    truncated);
        }
        if (SampleProfiler.MULTI_LINE.equals(format)) {
            // Records of several lines (a stack trace under its entry): grouped from where each starts.
            return grouped(format, SplitterDryRun.groupLines(lines, (String) info.get("record_start")), maxRecords,
                    truncated);
        }
        if (SampleProfiler.CRI.equals(format)) {
            // Kubernetes CRI: a record ends at its full (F) line, its partial (P) lines before it.
            return grouped(format, SplitterDryRun.groupLinesToEnd(lines, (String) info.get("record_end")),
                    maxRecords, truncated);
        }
        if (DELIMITED.equals(format) && info.get("header_directive") != null) {
            // Columns named by a directive line (W3C, Zeek): records are the data lines, read under the columns in
            // effect.
            final SplitterSpec spec = SplitterDryRun.inferSpec(String.join("\n",
                    lines.subList(0, Math.min(maxRecords + 1, lines.size())))).spec();
            final String prefix = (String) info.get("comment_prefix");
            final List<String> data = lines.stream().filter(line -> !line.startsWith(prefix)).limit(maxRecords)
                    .toList();
            final List<Map<String, String>> records = SplitterDryRun.dryRunDirectives(spec, lines, lines.size())
                    .records();
            final List<Map<String, Object>> parsed = objects(records.subList(0,
                    Math.min(maxRecords, records.size())));
            return new Chunk(format, data, parsed, null, null, namingColumns(JsonValues.strings(info.get("columns")),
                    parsed));
        }
        if (JSON_LINES.equals(format)) {
            final List<Map<String, Object>> parsed = new ArrayList<>();
            first.forEach(line -> parsed.add(SampleProfiler.flatten(ToolJson.loads(line))));
            return new Chunk(format, first, parsed, null, null, List.of());
        }
        if (SampleProfiler.SYSLOG_3164_FORMAT.equals(format) || SampleProfiler.SYSLOG_5424_FORMAT.equals(format)) {
            final Chunk delimitedBody = delimitedSyslog(format, first);
            if (delimitedBody != null) {
                return delimitedBody;
            }
        }
        if (SampleProfiler.KEY_VALUE_FORMAT.equals(format)) {
            final List<Map<String, Object>> parsed = new ArrayList<>();
            first.forEach(line -> parsed.add(SampleProfiler.keyValues(line)));
            return new Chunk(format, first, parsed, null, null, List.of());
        }
        if (DELIMITED.equals(format)) {
            return delimited(format, lines, info, maxRecords);
        }
        if (SampleProfiler.MIXED_LINES.equals(format) || UNKNOWN_TEXT.equals(format)) {
            return new Chunk(format, first, jsonViews(first), null, null, List.of());
        }
        return new Chunk(format, first, nulls(first.size()), null, null, List.of());
    }

    private static Chunk grouped(final String format, final List<String> grouped, final int maxRecords,
                                 final boolean truncated) {
        List<String> records = grouped;
        if (truncated && records.size() > 1) {
            records = records.subList(0, records.size() - 1);
        }
        final List<String> kept = records.subList(0, Math.min(maxRecords, records.size()));
        return new Chunk(format, kept, SampleProfiler.MIXED_LINES.equals(format)
                ? jsonViews(kept)
                : nulls(kept.size()), null, null, List.of());
    }

    // A delimited body after the syslog header (Palo Alto's CSV): read by its columns, the kinds of event by their
    // low-variety ones, rather than as masked text, which made every line its own shape.
    private static Chunk delimitedSyslog(final String format, final List<String> lines) {
        final String text = String.join("\n", lines);
        final SplitterSpec spec = SplitterDryRun.inferSpec(text).spec();
        // The source's own body, inside any relay's header or collector's words.
        SplitterSpec body = spec == null
                ? null
                : spec.body();
        while (body != null && "syslog".equals(body.kind()) && body.body() != null) {
            body = body.body();
        }
        if (body == null || !"delimited".equals(body.kind())) {
            return null;
        }
        final List<Map<String, String>> records = SplitterDryRun.dryRun(spec, text).records();
        if (records.size() != lines.size()) {
            return null;
        }
        final List<Map<String, Object>> parsed = objects(records);
        return new Chunk(format, lines, parsed, null, null, namingColumns(body.columns(), parsed));
    }

    private static Chunk delimited(final String format,
                                   final List<String> allLines,
                                   final Map<String, Object> info,
                                   final int maxRecords) {
        List<String> lines = allLines;
        if (Boolean.TRUE.equals(info.get("quoted_newlines"))) {
            // Quoted values holding new lines: records end at a new line outside quotes.
            lines = SplitterDryRun.quotedLines(String.join("\n", lines), "\"");
        }
        final String header = Boolean.TRUE.equals(info.get("has_header")) && !lines.isEmpty()
                ? lines.getFirst()
                : null;
        final List<String> body = header != null
                ? lines.subList(1, lines.size())
                : lines;
        final List<String> records = body.subList(0, Math.min(maxRecords, body.size()));
        final String delimiter = (String) info.getOrDefault("delimiter", ",");
        final List<List<String>> rows = new ArrayList<>();
        if (delimiter.length() > 1) {
            records.forEach(line -> rows.add(ToolText.split(line, delimiter)));
        } else {
            rows.addAll(DelimitedText.cells(records, delimiter.charAt(0)));
        }
        final List<String> columns = JsonValues.strings(info.get("columns"));
        final List<Map<String, Object>> parsed = new ArrayList<>();
        rows.forEach(row -> parsed.add(SampleProfiler.zip(columns, row)));
        return new Chunk(format, records, parsed, header, null, namingColumns(columns, parsed));
    }

    private static List<Map<String, Object>> objects(final List<Map<String, String>> records) {
        final List<Map<String, Object>> out = new ArrayList<>();
        records.forEach(record -> out.add(new LinkedHashMap<>(record)));
        return out;
    }

    private static List<Map<String, Object>> nulls(final int size) {
        return new ArrayList<>(Collections.nCopies(size, null));
    }

    // Lines of no one format: a record that is one whole JSON object gets its fields as its view, as a JSON line's,
    // so it is signed by them and a kind field in it (a logger's name, say) tells its kinds apart; any other record
    // has none. Seen in testing (2026-12-03): a feed of log4j text and JSON lines, every JSON line with as many keys
    // signed as one masked text, its logger_name never a kind field.
    private static List<Map<String, Object>> jsonViews(final List<String> records) {
        final List<Map<String, Object>> parsed = new ArrayList<>(records.size());
        for (final String record : records) {
            parsed.add(jsonObject(record));
        }
        return parsed;
    }

    // A record's fields if it is one whole JSON object on one line; else null.
    private static Map<String, Object> jsonObject(final String record) {
        final String text = ToolText.strip(record);
        if (!text.startsWith("{") || !text.endsWith("}") || text.indexOf('\n') >= 0) {
            return null;
        }
        try {
            final Object value = ToolJson.loads(text);
            return value instanceof Map
                    ? SampleProfiler.flatten(value)
                    : null;
        } catch (final ToolJson.JsonDecodeException e) {
            return null;
        }
    }

    // Elements of a JSON array one at a time, stopping at the first that does not parse: said in the chunk's note,
    // as a cut at the read limit or as JSON that isn't valid where it is (seen in user testing: a one-line array
    // cut inside a \\u escape stopped the split silently, its part said to hold no records).
    private static Chunk jsonArray(final String text, final int maxRecords, final boolean truncated) {
        final List<String> records = new ArrayList<>();
        final List<Map<String, Object>> parsed = new ArrayList<>();
        int i = 1;
        while (records.size() < maxRecords) {
            while (i < text.length() && " \t\r\n,".indexOf(text.charAt(i)) >= 0) {
                i++;
            }
            if (i >= text.length() || text.charAt(i) == ']') {
                break;
            }
            final int start = i;
            final ToolJson.Decoded decoded;
            try {
                decoded = ToolJson.rawDecode(text, i);
            } catch (final ToolJson.JsonDecodeException e) {
                final boolean cut = JsonCut.cutShort(text, e.pos())
                                    || (truncated && JsonCut.scan(text).badEscapeAt() < 0);
                final String note = cut
                        ? "the array is cut at the read limit (" + String.format(Locale.ROOT, "%,d", text.length())
                          + " characters) inside record " + (records.size() + 1) + ": the " + records.size()
                          + " whole records before it are read"
                        : "record " + (records.size() + 1) + " isn't valid JSON (" + e.msg() + " at character "
                          + e.pos() + "): the " + records.size() + " records before it are read";
                return new Chunk(JSON_ARRAY, records, parsed, null, null, List.of(), note);
            }
            i = decoded.end();
            if (decoded.value() instanceof Map) {
                // The record's text as the stream holds it (stream-paths audit, 2026-11-30).
                records.add(text.substring(start, decoded.end()));
                parsed.add(SampleProfiler.flatten(decoded.value()));
            }
        }
        return new Chunk(JSON_ARRAY, records, parsed, null, null, List.of());
    }

    // The text of each item of the wrapping object's array under the key, as the text holds them: its last such
    // key's, as the object read keeps (json.loads); of a text cut off, the items whole before the cut. None where
    // the object's top level can't be walked.
    private static List<String> itemTexts(final String text, final String key) {
        List<String> items = List.of();
        int at = 1;
        try {
            while (true) {
                at = skipped(text, at, " \t\r\n,");
                if (at >= text.length() || text.charAt(at) == '}') {
                    return items;
                }
                final ToolJson.Decoded name = ToolJson.rawDecode(text, at);
                at = skipped(text, skipped(text, name.end(), " \t\r\n") + 1, " \t\r\n");
                if (key.equals(name.value()) && at < text.length() && text.charAt(at) == '[') {
                    final List<String> found = new ArrayList<>();
                    at = arrayItems(text, at + 1, found);
                    items = found;
                    if (at < 0) {
                        return items;
                    }
                } else {
                    at = ToolJson.rawDecode(text, at).end();
                }
            }
        } catch (final ToolJson.JsonDecodeException e) {
            return items;
        }
    }

    // The array's items from `at` (just past its '['), each as the text holds it, added to `found`; where the array
    // ends, past its ']', or -1 where the text is cut off inside it.
    private static int arrayItems(final String text, final int from, final List<String> found) {
        int at = from;
        while (true) {
            at = skipped(text, at, " \t\r\n,");
            if (at >= text.length()) {
                return -1;
            }
            if (text.charAt(at) == ']') {
                return at + 1;
            }
            final ToolJson.Decoded item;
            try {
                item = ToolJson.rawDecode(text, at);
            } catch (final ToolJson.JsonDecodeException e) {
                return -1;
            }
            found.add(text.substring(at, item.end()));
            at = item.end();
        }
    }

    private static int skipped(final String text, final int from, final String characters) {
        int at = from;
        while (at < text.length() && characters.indexOf(text.charAt(at)) >= 0) {
            at++;
        }
        return at;
    }

    // Children of the root element that are complete, even if the document is cut off; or, for XML fragments
    // (several root elements, one <Event> per line), the complete fragments themselves.
    private static Chunk xmlRecords(final String text, final int maxRecords) {
        final String wrapped = XmlFragmentWrap.wrapped(ToolText.subFirst(SampleProfiler.XML_DECL, "", text));
        final List<XmlTree.Element> fragments = XmlTree.pull(wrapped, maxRecords).records();
        if (fragments.size() > 1) {
            // A fragment's own namespace is kept in its text: seen in Ask Stroom AI, Windows events shown without
            // theirs sent the agent to read_stream to learn what its XSLT must match.
            final List<String> records = sourceTexts(fragments, XmlTree.childTexts(wrapped, fragments.size()),
                    XmlTree::toText);
            final List<Map<String, Object>> parsed = new ArrayList<>();
            fragments.forEach(fragment -> parsed.add(xmlFields(fragment)));
            return new Chunk(XML_FRAGMENTS, records, parsed, null, null, List.of());
        }
        final XmlTree.Pull pull = XmlTree.pull(text, maxRecords);
        if (pull.root() == null) {
            return null;
        }
        final XmlTree.Element root = pull.root();
        // With every namespace the root declares, which its records' own texts inherit and use.
        final String opening = "<" + root.localName + (root.namespace != null && !XmlTree.declaresDefault(root)
                ? " xmlns=\"" + root.namespace + "\""
                : "") + XmlTree.namespaceDeclarations(root) + ">";
        final List<String> records = sourceTexts(pull.records(), XmlTree.childTexts(text, pull.records().size()),
                RecordSplitter::xmlText);
        final List<Map<String, Object>> parsed = new ArrayList<>();
        pull.records().forEach(record -> parsed.add(xmlFields(record)));
        return new Chunk(XML, records, parsed, null, opening + "\n" + RECORDS_PLACE + "\n</" + root.localName + ">",
                List.of());
    }

    // The records' texts as the text holds them (a JSON array's items are too): written again, a character
    // reference came back as the character (a form feed XML 1.0 can't hold) and an attribute's &quot; as a quote,
    // so a record copied from fetch_events might not parse (stream-paths audit, 2026-11-30). Written again only
    // where the text's own couldn't be told apart, which a text XML read whole doesn't give.
    private static List<String> sourceTexts(final List<XmlTree.Element> records,
                                            final List<String> texts,
                                            final Function<XmlTree.Element, String> written) {
        if (texts.size() == records.size()) {
            return texts;
        }
        return records.stream().map(written).toList();
    }

    /// The container a part holds its records in, with [#RECORDS_PLACE] where they go: a JSON array's brackets, the
    /// object wrapping the array (its key kept), an XML document's root element; null for a part whose records stand
    /// alone (lines, XML fragments). Records split from the part and written back in it ([#inContainer]) read as the
    /// part does (2026-12-04: a JSON array's records read back bare, as JSON lines).
    ///
    /// @param text  The part's text, as split.
    /// @param chunk Its records.
    /// @return The container, or null.
    public static String container(final String text, final Chunk chunk) {
        if (JSON_ARRAY.equals(chunk.format())) {
            return "[" + RECORDS_PLACE + "]";
        }
        if (JSON_OBJECT.equals(chunk.format())) {
            final Map.Entry<String, List<Object>> wrapped = SampleProfiler.wrappedRecords(ToolText.rstrip(
                    ToolText.lstrip(StroomInput.asParsed(text), "\uFEFF\r\n ")));
            return wrapped == null
                    ? null
                    : "{" + ToolJson.dumps(wrapped.getKey()) + ": [" + RECORDS_PLACE + "]}";
        }
        return XML.equals(chunk.format())
                ? chunk.root()
                : null;
    }

    /// Records written back in their part's container ([#container]): a JSON container's items comma separated,
    /// an XML root's elements a line each.
    ///
    /// @param container The container, with [#RECORDS_PLACE] where the records go.
    /// @param records   The records' texts, as split.
    /// @return The text.
    public static String inContainer(final String container, final List<String> records) {
        final String separator = container.startsWith("<")
                ? "\n"
                : ",\n";
        final int at = container.indexOf(RECORDS_PLACE);
        return container.substring(0, at) + String.join(separator, records)
               + container.substring(at + RECORDS_PLACE.length());
    }

    /// One record of a chunk read as XML: an XML document's record inside its root's tags ([Chunk#root()]), so the
    /// namespaces it inherits are declared (its text, the stream's own, doesn't declare them); any other record
    /// read as it is.
    ///
    /// @param chunk A chunk.
    /// @param index A record's index.
    /// @return The record's element.
    /// @throws XmlTree.XmlException if the record isn't one XML element.
    public static XmlTree.Element xmlRecord(final Chunk chunk, final int index) {
        final String record = chunk.records().get(index);
        final String template = chunk.root();
        final int at = XML.equals(chunk.format()) && template != null
                ? template.indexOf(RECORDS_PLACE)
                : -1;
        if (at < 0) {
            return XmlTree.parse(record);
        }
        final List<XmlTree.Element> elements = XmlTree.parse(template.substring(0, at) + record
                                                             + template.substring(at + RECORDS_PLACE.length()))
                .elements();
        if (elements.size() != 1) {
            throw new XmlTree.XmlException("not one XML element");
        }
        return elements.getFirst();
    }

    private static String xmlText(final XmlTree.Element node) {
        final String text = XmlTree.toText(node);
        return node.hasNamespaces()
                ? ToolText.subFirst(NAMESPACE_DECLARATION, "", text)
                : text;
    }

    private static Map<String, Object> xmlFields(final XmlTree.Element node) {
        final Map<String, Object> out = new LinkedHashMap<>();
        for (final XmlTree.Element element : node.iter()) {
            for (final XmlTree.Attribute attribute : element.attributes) {
                out.put(element.localName + "@" + attribute.clarkName(), attribute.value());
            }
            // Its leading and trailing spaces kept, as Stroom's XML parser keeps them (TestE2eAwkwardCharacters).
            if (element.isLeaf() && !ToolText.isBlank(element.text())) {
                out.put(element.localName, element.text());
            }
        }
        return out;
    }

    /// @param columns The records' columns.
    /// @param rows    The records, by column.
    /// @return The columns that name the kind of event: those named so (action, event_type...), or else those of few
    /// values that each come up often and hold no digits.
    static List<String> namingColumns(final List<String> columns, final List<Map<String, Object>> rows) {
        final List<String> named = columns.stream().filter(column -> ToolText.search(Shapes.NAMING, column)).toList();
        if (!named.isEmpty() || rows.isEmpty()) {
            return named;
        }
        final List<String> out = new ArrayList<>();
        for (final String column : columns) {
            final List<Object> values = new ArrayList<>();
            rows.forEach(row -> {
                final Object value = row.get(column);
                if (value != null && !"".equals(value)) {
                    values.add(value);
                }
            });
            final List<Object> distinct = values.stream().distinct().toList();
            if (distinct.size() >= 2 && distinct.size() <= 8 && values.size() >= 4 * distinct.size()
                && distinct.stream().noneMatch(v -> ToolText.fullmatch(Shapes.TOKEN_WITH_DIGIT, ToolText.str(v)))) {
                out.add(column);
            }
        }
        return out;
    }

    /// @param text A text.
    /// @return The non-blank lines of a text.
    public static List<String> lines(final String text) {
        return ToolText.nonBlankLines(text);
    }


    // --------------------------------------------------------------------------------


    /// One stream part split into records, with what is needed to write a sample back in the same form.
    ///
    /// @param format        How it was read: a [SampleProfiler] format (`json array`, `json object`,
    ///                      `xml fragments`, `xml`, `json lines`, `delimited`, `key=value`, `cef`, `syslog rfc3164`,
    ///                      `syslog rfc5424`, `cri`, `multi-line text` or `unknown text`).
    /// @param records       Each record's text, as it would appear in a sample.
    /// @param parsed        Each record's structured view where the format has one (else null): field name to
    ///                      value.
    /// @param header        For delimited text, the header line naming the columns; else null.
    /// @param root          For an XML document, its root element's opening and closing tags round `{records}`;
    ///                      else null.
    /// @param namingColumns For delimited records, the columns that name the kind of event.
    /// @param note          What stopped the split early (a JSON array cut at the read limit, or not valid JSON
    ///                      where it is), or null.
    public record Chunk(String format,
                        List<String> records,
                        List<Map<String, Object>> parsed,
                        String header,
                        String root,
                        List<String> namingColumns,
                        String note) {

        /// A chunk split with nothing to say of it.
        ///
        /// @param format        How it was read.
        /// @param records       Each record's text.
        /// @param parsed        Each record's structured view, or null.
        /// @param header        For delimited text, the header line; else null.
        /// @param root          For an XML document, its root element's tags round `{records}`; else null.
        /// @param namingColumns For delimited records, the columns that name the kind of event.
        public Chunk(final String format,
                     final List<String> records,
                     final List<Map<String, Object>> parsed,
                     final String header,
                     final String root,
                     final List<String> namingColumns) {
            this(format, records, parsed, header, root, namingColumns, null);
        }

        /// @param index A record's index.
        /// @return Its structured view, or null if it has none.
        public Map<String, Object> parsedAt(final int index) {
            return parsed != null && index < parsed.size()
                    ? parsed.get(index)
                    : null;
        }
    }


    /// The line format a part was split by, and its profile ([SampleProfiler#profile(String, int)]), to split a
    /// later part of the same kind by ([#splitFor]).
    ///
    /// @param format The format.
    /// @param info   Its profile.
    public record Detected(String format, Map<String, Object> info) {

    }


    /// A part split into records, with the line format it was split by.
    ///
    /// @param chunk    Its records.
    /// @param detected The line format its lines were split by: detected in it, or the earlier part's it was split
    ///                 by; null for text not of lines (JSON, XML).
    public record Split(Chunk chunk, Detected detected) {

    }
}
