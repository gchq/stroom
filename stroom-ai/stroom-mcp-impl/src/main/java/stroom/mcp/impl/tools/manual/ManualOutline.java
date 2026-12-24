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

package stroom.mcp.impl.tools.manual;

import stroom.ai.impl.extraction.ExtractionChange;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// A manual's outline: its text cut into sections ([ManualSection]) by its headings (Markdown, or numbered
/// headings in plain text), a heading-less run past [#RUN_CHARS] cut at a blank line, never inside a table or an
/// example block; each section's kind guessed from its headings and tables. Made from the text alone, so the same
/// text always gives the same outline.
public final class ManualOutline {

    /// About the most characters a section runs to without a heading before it is cut at a blank line.
    public static final int RUN_CHARS = 8_000;

    private static final Pattern ATX = Pattern.compile("^ {0,3}(#{1,6})\\s+(.*?)\\s*#*\\s*$");
    private static final Pattern SETEXT_ONE = Pattern.compile("^ {0,3}=+\\s*$");
    private static final Pattern SETEXT_TWO = Pattern.compile("^ {0,3}-{3,}\\s*$");
    private static final Pattern FENCE = Pattern.compile("^ {0,3}(```|~~~)");
    private static final Pattern NUMBERED = Pattern.compile(
            "^(\\d{1,3}(?:\\.\\d{1,3})*)\\.?\\s+(\\p{Lu}.{0,98})$");
    private static final Pattern NAMED = Pattern.compile(
            "^(?:Chapter|Appendix|Part)\\s+[0-9A-Z]{1,3}[.:]?\\s+\\S.{0,98}$");
    private static final Pattern NUMBERING = Pattern.compile(
            "^(?:(?:chapter|appendix|part|section)\\s+[0-9a-z]{1,3}[.:]?|\\d{1,3}(?:\\.\\d{1,3})*\\.?)\\s+",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TABLE_SEPARATOR = Pattern.compile(
            "^\\s*\\|?\\s*:?-{3,}:?\\s*(\\|\\s*:?-{3,}:?\\s*)*\\|?\\s*$");
    // A code in a heading; a dotted one is tried first, so one with an underscored part is taken whole.
    private static final Pattern CODE = Pattern.compile("\\b(?:[a-z][a-zA-Z0-9_]+(?:\\.[a-z][a-zA-Z0-9_]+)+"
                                                        + "|[A-Z]{1,4}\\d{1,4}|[A-Z][A-Z0-9]*(?:_[A-Z0-9]+)+"
                                                        + "|[a-z][a-z0-9]*(?:_[a-z0-9]+)+)\\b");
    // A code in a heading, beyond CODE: in CamelCase or capitalised parts joined by dots (InvoiceLocked, Role.Update).
    private static final Pattern HEADING_CODE = Pattern.compile(
            "\\b(?:[A-Z][a-z0-9]+(?:[A-Z][a-z0-9]+)+|[A-Z][A-Za-z0-9]*(?:\\.[A-Z][A-Za-z0-9]*)+)\\b");
    // A heading naming one event type by its id, however written: 'Message QA 12', 'Event 4625'.
    private static final Pattern NAMED_CODE = Pattern.compile(
            "^(?i:message|event|operation|activity)\\s+[A-Z0-9][A-Za-z0-9 ._-]{0,15}$");
    private static final Pattern NUMERIC_CODE = Pattern.compile("\\b\\d{3,5}\\b");
    // A year after a word naming a product, its version or a year (Windows Server 2025, release 2019): no event code.
    private static final Pattern YEAR_AFTER_WORD = Pattern.compile(
            "\\b(server|windows|version|release|year)\\s+(?:199\\d|20\\d\\d)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern GLOSSARY_TITLE = Pattern.compile(
            "\\b(glossary|abbreviations?|terms|definitions|conventions|notation)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern NOT_EVENTS_TITLE = Pattern.compile(
            "\\b(errors?|troubleshoot\\w*|system log|diagnostics?)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern EVENTS_TITLE = Pattern.compile(
            "\\b(events?|audit\\w*|messages?|activit\\w*|operations?)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern FIELDS_TITLE = Pattern.compile(
            "\\b(fields?|labels?|attributes?|propert\\w*|record layout|record format|layout|schema)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Set<String> EVENT_COLUMNS = Set.of("event", "event id", "event type", "event name", "code",
            "message", "message id", "operation", "activity", "action", "audit event");
    private static final Set<String> FIELD_FIRST_COLUMNS = Set.of("field", "field name", "label", "attribute",
            "property", "key", "column", "position", "name");
    private static final Set<String> FIELD_OTHER_COLUMNS = Set.of("meaning", "description", "what it holds", "notes",
            "type", "field", "holds");
    private static final int FEWEST_CODES = 3;

    private final List<String> lines;
    private final List<ManualSection> sections;
    private final List<Integer> levels;
    private final int chapterLevel;

    private ManualOutline(final List<String> lines,
                          final List<ManualSection> sections,
                          final List<Integer> levels,
                          final int chapterLevel) {
        this.lines = lines;
        this.sections = sections;
        this.levels = levels;
        this.chapterLevel = chapterLevel;
    }

    /// @param text A manual's text (Markdown or plain text).
    /// @return Its outline.
    public static ManualOutline of(final String text) {
        final List<String> lines = List.of(NullSafe.string(text).split("\n", -1));
        final boolean[] fenced = fenced(lines);
        List<Heading> headings = markdownHeadings(lines, fenced);
        if (headings.isEmpty()) {
            headings = plainHeadings(lines, fenced);
        }
        final List<ManualSection> sections = new ArrayList<>();
        final List<Integer> levels = new ArrayList<>();
        final List<String> path = new ArrayList<>();
        final List<Integer> pathLevels = new ArrayList<>();
        final int firstHeading = headings.isEmpty()
                ? lines.size()
                : headings.getFirst().line();
        if (hasContent(lines, 0, firstHeading)) {
            addPieces(lines, fenced, 0, firstHeading, List.of(), 0, sections, levels);
        }
        for (int i = 0; i < headings.size(); i++) {
            final Heading heading = headings.get(i);
            while (!pathLevels.isEmpty() && pathLevels.getLast() >= heading.level()) {
                pathLevels.removeLast();
                path.removeLast();
            }
            path.add(heading.title());
            pathLevels.add(heading.level());
            final int end = i + 1 < headings.size()
                    ? headings.get(i + 1).line()
                    : lines.size();
            addPieces(lines, fenced, heading.line(), end, List.copyOf(path), heading.level(), sections, levels);
        }
        return new ManualOutline(lines, List.copyOf(sections), List.copyOf(levels), chapterLevel(headings));
    }

    /// @return The sections, in the manual's order.
    public List<ManualSection> sections() {
        return sections;
    }

    /// @param section One of the outline's sections.
    /// @return Its text, verbatim.
    public String text(final ManualSection section) {
        return String.join("\n", lines.subList(section.startLine(), section.endLine()));
    }

    /// @param from The first line (from 0).
    /// @param to   The line after the last.
    /// @return The manual's lines from `from` to `to`, verbatim, each within the manual.
    public String text(final int from, final int to) {
        final int start = Math.clamp(from, 0, lines.size());
        return String.join("\n", lines.subList(start, Math.clamp(to, start, lines.size())));
    }

    /// @param section One of the outline's sections.
    /// @return The line its overlap starts at: the start of the last paragraph before it (the section's own first
    /// line for the first section), to read with it so a sentence leading into it isn't lost.
    public int contextLine(final ManualSection section) {
        int line = section.startLine() - 1;
        while (line >= 0 && lines.get(line).isBlank()) {
            line--;
        }
        while (line > 0 && !lines.get(line - 1).isBlank()) {
            line--;
        }
        return Math.max(0, Math.min(line, section.startLine()));
    }

    /// @return How many sections there are of each kind (every kind, in [SectionKind]'s order).
    public Map<SectionKind, Integer> countsByKind() {
        final Map<SectionKind, Integer> counts = new EnumMap<>(SectionKind.class);
        for (final SectionKind kind : SectionKind.values()) {
            counts.put(kind, 0);
        }
        sections.forEach(section -> counts.merge(section.kind(), 1, Integer::sum));
        return counts;
    }

    /// @return The manual's top-level chapters (headings of the shallowest level with more than one, so a
    /// document's one title isn't taken for its only chapter), each with what it holds; empty for a manual
    /// without headings.
    public List<Chapter> chapters() {
        final List<Chapter> chapters = new ArrayList<>();
        int start = -1;
        for (int i = 0; i <= sections.size(); i++) {
            // A heading's first piece carries its level; text before the first heading and later pieces 0.
            final boolean starts = i < sections.size()
                                   && levels.get(i) > 0
                                   && levels.get(i) <= chapterLevel;
            if (i == sections.size() || starts) {
                if (start >= 0) {
                    chapters.add(chapter(start, i));
                }
                start = i < sections.size() && levels.get(i) == chapterLevel
                        ? i
                        : -1;
            }
        }
        return chapters;
    }

    /// @return The outline as its saved JSON keeps it: the sections, and the chapters by their first sections' ids.
    public Map<String, Object> toJson() {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("lines", lines.size());
        out.put("chars", lines.stream().mapToInt(String::length).sum() + Math.max(0, lines.size() - 1));
        out.put("sections", sections.stream().map(ManualSection::toJson).toList());
        out.put("chapters", chapters().stream().map(Chapter::toJson).toList());
        return out;
    }

    private Chapter chapter(final int from, final int to) {
        final Map<SectionKind, Integer> kinds = new EnumMap<>(SectionKind.class);
        int chars = 0;
        for (int i = from; i < to; i++) {
            kinds.merge(sections.get(i).kind(), 1, Integer::sum);
            chars += sections.get(i).chars();
        }
        final ManualSection first = sections.get(from);
        return new Chapter(first.id(), first.title(), to - from, chars, kinds);
    }

    // The sections from a heading (or the text before the first) to the next, a run past RUN_CHARS cut at blank
    // lines outside tables and example blocks.
    private static void addPieces(final List<String> lines,
                                  final boolean[] fenced,
                                  final int start,
                                  final int end,
                                  final List<String> path,
                                  final int level,
                                  final List<ManualSection> sections,
                                  final List<Integer> levels) {
        int pieceStart = start;
        int chars = 0;
        int lastCut = -1;
        for (int line = start; line < end; line++) {
            chars += lines.get(line).length() + 1;
            if (isCut(lines, fenced, line)) {
                if (chars <= RUN_CHARS) {
                    lastCut = line;
                } else {
                    final int cut = lastCut > pieceStart
                            ? lastCut
                            : line;
                    sections.add(section(lines, sections.size(), path, pieceStart, cut + 1));
                    levels.add(pieceStart == start
                            ? level
                            : 0);
                    pieceStart = cut + 1;
                    chars = charsOf(lines, pieceStart, line + 1);
                    lastCut = line > cut && chars <= RUN_CHARS
                            ? line
                            : -1;
                }
            }
        }
        if (pieceStart < end) {
            sections.add(section(lines, sections.size(), path, pieceStart, end));
            levels.add(pieceStart == start
                    ? level
                    : 0);
        }
    }

    private static int charsOf(final List<String> lines, final int from, final int to) {
        int chars = 0;
        for (int line = from; line < to; line++) {
            chars += lines.get(line).length() + 1;
        }
        return chars;
    }

    // A blank line outside a fenced block and not between two lines of an indented block: where a run may be cut.
    private static boolean isCut(final List<String> lines, final boolean[] fenced, final int line) {
        if (!lines.get(line).isBlank() || fenced[line]) {
            return false;
        }
        int before = line - 1;
        while (before >= 0 && lines.get(before).isBlank()) {
            before--;
        }
        int after = line + 1;
        while (after < lines.size() && lines.get(after).isBlank()) {
            after++;
        }
        return before < 0 || after >= lines.size() || !(indented(lines.get(before)) && indented(lines.get(after)));
    }

    private static boolean indented(final String line) {
        return line.startsWith("    ") || line.startsWith("\t");
    }

    private static ManualSection section(final List<String> lines,
                                         final int index,
                                         final List<String> path,
                                         final int start,
                                         final int end) {
        final List<String> own = lines.subList(start, end);
        final String text = String.join("\n", own);
        return new ManualSection("s" + (index + 1), path, start, end, text.length(), ExtractionChange.sha256(text),
                guess(path, own));
    }

    /// Guesses a section's kind: a glossary by its title; error and troubleshooting sections aren't events; event
    /// types by a code in its own heading, a table with an event or code column, or an events title over a run of
    /// codes or an example block; a field reference by its title or a table of fields and what they hold.
    ///
    /// @param path  The section's heading path.
    /// @param lines Its lines.
    /// @return The kind.
    static SectionKind guess(final List<String> path, final List<String> lines) {
        final String title = path.isEmpty()
                ? ""
                : NUMBERING.matcher(path.getLast().strip()).replaceFirst("");
        if (GLOSSARY_TITLE.matcher(title).find()) {
            return SectionKind.GLOSSARY;
        }
        final boolean eventsTitle = EVENTS_TITLE.matcher(title).find();
        if (NOT_EVENTS_TITLE.matcher(title).find() && !title.toLowerCase(Locale.ROOT).contains("audit")) {
            return SectionKind.OTHER;
        }
        final List<List<String>> headers = tableHeaders(lines);
        if (CODE.matcher(title).find() || HEADING_CODE.matcher(title).find()
            || NUMERIC_CODE.matcher(withoutYears(title)).find()
            || NAMED_CODE.matcher(title).matches()
            || headers.stream().anyMatch(header -> header.stream().anyMatch(EVENT_COLUMNS::contains))) {
            return SectionKind.EVENT_REFERENCE;
        }
        final boolean fieldsTable = headers.stream().anyMatch(header -> header.size() > 1
                && FIELD_FIRST_COLUMNS.contains(header.getFirst())
                && header.subList(1, header.size()).stream().anyMatch(FIELD_OTHER_COLUMNS::contains));
        if (fieldsTable || FIELDS_TITLE.matcher(title).find() && !headers.isEmpty()) {
            return SectionKind.FIELD_REFERENCE;
        }
        if (eventsTitle && (codes(lines) >= FEWEST_CODES || lines.stream().anyMatch(ManualOutline::indented))) {
            return SectionKind.EVENT_REFERENCE;
        }
        return SectionKind.OTHER;
    }

    /// The message values an event section gives: the cells of its tables' event column (a Message, Code or Event
    /// column), or, with no such table, the code its own heading names (`6.12 QA01: Vendor created`).
    ///
    /// @param section One of the outline's sections.
    /// @return Its message values, in order; empty for a section that isn't an event reference or names none.
    public Set<String> messages(final ManualSection section) {
        if (section.kind() != SectionKind.EVENT_REFERENCE) {
            return Set.of();
        }
        final List<String> sectionLines = lines.subList(section.startLine(), section.endLine());
        final Set<String> out = new LinkedHashSet<>();
        for (int i = 0; i + 1 < sectionLines.size(); i++) {
            if (!sectionLines.get(i).contains("|") || !TABLE_SEPARATOR.matcher(sectionLines.get(i + 1)).matches()) {
                continue;
            }
            final List<String> header = cells(sectionLines.get(i));
            final int column = indexOfEventColumn(header);
            if (column < 0) {
                continue;
            }
            for (int row = i + 2; row < sectionLines.size() && sectionLines.get(row).contains("|"); row++) {
                final List<String> cells = cells(sectionLines.get(row));
                if (column < cells.size()) {
                    final String value = cells.get(column).replace("`", "").strip();
                    if (!value.isEmpty()) {
                        out.add(value);
                    }
                }
            }
        }
        if (out.isEmpty() && !section.headingPath().isEmpty()) {
            final String title = NUMBERING.matcher(section.headingPath().getLast().strip()).replaceFirst("");
            final Matcher code = CODE.matcher(title);
            if (code.find()) {
                out.add(code.group());
            } else {
                final Matcher numeric = NUMERIC_CODE.matcher(withoutYears(title));
                if (numeric.find()) {
                    out.add(numeric.group());
                }
            }
        }
        return out;
    }

    // The title without the years that follow a product's name or version, which are no event codes.
    private static String withoutYears(final String title) {
        return YEAR_AFTER_WORD.matcher(title).replaceAll("$1");
    }

    // A table row's cells, as written.
    private static List<String> cells(final String row) {
        final List<String> out = new ArrayList<>();
        for (final String cell : row.strip().replaceAll("^\\||\\|$", "").split("\\|")) {
            out.add(cell.strip());
        }
        return out;
    }

    // The index of a header's event column, or -1.
    private static int indexOfEventColumn(final List<String> header) {
        for (int i = 0; i < header.size(); i++) {
            if (EVENT_COLUMNS.contains(header.get(i).toLowerCase(Locale.ROOT))) {
                return i;
            }
        }
        return -1;
    }

    private static int codes(final List<String> lines) {
        int count = 0;
        for (final String line : lines) {
            final Matcher matcher = CODE.matcher(line);
            while (matcher.find()) {
                count++;
            }
        }
        return count;
    }

    // Each Markdown table's header cells, lower case: a row followed by a separator row.
    private static List<List<String>> tableHeaders(final List<String> lines) {
        final List<List<String>> headers = new ArrayList<>();
        for (int i = 0; i + 1 < lines.size(); i++) {
            if (lines.get(i).contains("|") && TABLE_SEPARATOR.matcher(lines.get(i + 1)).matches()) {
                final List<String> cells = new ArrayList<>();
                for (final String cell : lines.get(i).strip().replaceAll("^\\||\\|$", "").split("\\|")) {
                    cells.add(cell.strip().toLowerCase(Locale.ROOT));
                }
                headers.add(cells);
            }
        }
        return headers;
    }

    private static boolean[] fenced(final List<String> lines) {
        final boolean[] fenced = new boolean[lines.size()];
        String open = null;
        for (int i = 0; i < lines.size(); i++) {
            final Matcher matcher = FENCE.matcher(lines.get(i));
            if (open == null && matcher.find()) {
                open = matcher.group(1);
                fenced[i] = true;
            } else if (open != null) {
                fenced[i] = true;
                if (lines.get(i).strip().startsWith(open)) {
                    open = null;
                }
            }
        }
        return fenced;
    }

    private static List<Heading> markdownHeadings(final List<String> lines, final boolean[] fenced) {
        final List<Heading> headings = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            if (fenced[i] || indented(lines.get(i))) {
                continue;
            }
            final Matcher atx = ATX.matcher(lines.get(i));
            if (atx.matches() && !atx.group(2).isBlank()) {
                headings.add(new Heading(i, atx.group(1).length(), atx.group(2).strip()));
            } else if (i + 1 < lines.size() && !fenced[i + 1] && !lines.get(i).isBlank()
                       && !lines.get(i).contains("|") && (i == 0 || lines.get(i - 1).isBlank())) {
                if (SETEXT_ONE.matcher(lines.get(i + 1)).matches()) {
                    headings.add(new Heading(i, 1, lines.get(i).strip()));
                } else if (SETEXT_TWO.matcher(lines.get(i + 1)).matches()) {
                    headings.add(new Heading(i, 2, lines.get(i).strip()));
                }
            }
        }
        return headings;
    }

    // Numbered or named headings of a plain-text manual: a short line alone between blank lines, not a sentence.
    private static List<Heading> plainHeadings(final List<String> lines, final boolean[] fenced) {
        final List<Heading> headings = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            final String line = lines.get(i).strip();
            if (fenced[i] || line.isEmpty() || indented(lines.get(i)) || line.matches(".*[.,;:]$")
                || i > 0 && !lines.get(i - 1).isBlank() || i + 1 < lines.size() && !lines.get(i + 1).isBlank()) {
                continue;
            }
            final Matcher numbered = NUMBERED.matcher(line);
            if (numbered.matches()) {
                headings.add(new Heading(i, numbered.group(1).split("\\.").length, line));
            } else if (NAMED.matcher(line).matches()) {
                headings.add(new Heading(i, 1, line));
            }
        }
        return headings;
    }

    private static int chapterLevel(final List<Heading> headings) {
        final Map<Integer, Integer> byLevel = new LinkedHashMap<>();
        headings.forEach(heading -> byLevel.merge(heading.level(), 1, Integer::sum));
        return byLevel.entrySet().stream()
                .filter(entry -> entry.getValue() > 1)
                .mapToInt(Map.Entry::getKey)
                .min()
                .orElseGet(() -> byLevel.keySet().stream().mapToInt(Integer::intValue).min().orElse(1));
    }

    private static boolean hasContent(final List<String> lines, final int from, final int to) {
        return lines.subList(from, to).stream().anyMatch(line -> !line.isBlank());
    }

    /// A top-level chapter of the manual.
    ///
    /// @param id       The id of its first section (its heading's).
    /// @param title    Its heading.
    /// @param sections How many sections it has, its heading's own among them.
    /// @param chars    Its length in characters.
    /// @param kinds    How many of its sections are of each kind (only the kinds it has).
    public record Chapter(String id, String title, int sections, int chars, Map<SectionKind, Integer> kinds) {

        /// @param id       The id of its first section.
        /// @param title    Its heading.
        /// @param sections How many sections it has.
        /// @param chars    Its length.
        /// @param kinds    Its sections' kinds, counted.
        public Chapter {
            kinds = Map.copyOf(kinds);
        }

        /// @return How many of its sections hold event types.
        public int eventSections() {
            return kinds.getOrDefault(SectionKind.EVENT_REFERENCE, 0);
        }

        /// @return The chapter as the outline's JSON keeps it.
        public Map<String, Object> toJson() {
            final Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", id);
            out.put("title", title);
            out.put("sections", sections);
            out.put("chars", chars);
            final Map<String, Object> counted = new LinkedHashMap<>();
            for (final SectionKind kind : SectionKind.values()) {
                if (kinds.containsKey(kind)) {
                    counted.put(kind.id(), kinds.get(kind));
                }
            }
            out.put("kinds", counted);
            return out;
        }
    }

    // A heading: its line, level (1 outermost) and text.
    private record Heading(int line, int level, String title) {

    }
}
