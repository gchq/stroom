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

package stroom.ai.shared;

import stroom.ai.shared.MermaidGantt.Section;
import stroom.ai.shared.MermaidGantt.Task;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/// Reads a Mermaid `gantt` chart of the subset Stroom AI writes and draws, and nothing else: one grammar for the
/// `gantt_chart` tool, which checks every block it writes reads back (a round trip), and the chat, which draws a
/// block that reads and shows any other as code, never run. Plain Java with no regular expressions or `java.time`,
/// as it runs in the browser too (GWT).
///
/// The subset, a statement a line (Mermaid's own syntax, so other apps draw it the same):
///
/// * `gantt`, first;
/// * `title <text>`, at most once;
/// * `dateFormat <format>`, before any task: dayjs tokens `YYYY`, `MM`, `DD`, `HH`, `mm`, `ss` and `SSS` (the
///   year, month and day required), separated by `-`, `/`, `:`, `.`, `T` or spaces; `YYYY-MM-DD` if not given;
/// * `axisFormat <format>`: d3 tokens `%Y`, `%y`, `%m`, `%d`, `%e`, `%b`, `%a`, `%H`, `%M` and `%S`, and text;
/// * `section <name>`;
/// * a task, `<name> : [tags,] [id,] <start>, <end or duration>`: tags `done`, `active`, `crit` and `milestone`,
///   an id of letters, digits, `_` and `-`, the start in the date format, the end in it too or a duration (a
///   number and `ms`, `s`, `m`, `h`, `d` or `w`); a milestone or a task with no length is a marker;
/// * `%% events <start> | <end>`, straight after a task, at most once: the names of the events it starts and ends
///   at, either may be empty. A Mermaid comment, so other apps draw the block as if it weren't there.
/// * `%% refs <start> | <end>`, after a task (and its events), at most once: the events it starts and ends at in
///   Stroom, each `StreamId:EventId` ([MermaidGantt.Ref]), either may be empty (a marker's end is), for the chat to
///   open. A comment too.
/// * `%% level <n> | <parent id> [| <kind>]`, after a task (and its events), at most once: its level of detail,
///   from 1 to [#MAX_LEVEL], the id of the task one level broader it belongs to, which may be empty, and,
///   optionally, what kind of span it is (letters, digits, spaces and `-`, e.g. `focus session`), which the chat
///   can colour it by. Also a comment, so other apps draw every level at once; the chat draws one level at a time.
/// * `%% series <name>`, after a task (and its events, refs and level), at most once, before its about: the series
///   it is part of (e.g. the theme a day's piece of it is of), which the chat colours it by in place of its name,
///   so the pieces of one theme share a colour while each keeps its own name. A comment too; a task without one is
///   coloured by its name.
/// * `%% action <word>`, after a task (and its events, refs, level and series), at most once, before its name and
///   about: what was done in it (e.g. `View`; a span's events' commonest action), which the chat can colour it by.
///   A comment too; a block without any is not offered that colouring.
/// * `%% name <full name>`, after a task (and its events, refs, level, series and action), at most once, before its
///   about, at most [#MAX_NAME_CHARS] characters after `name`: the task's whole name where the name on its line was
///   cut short to fit, for the chat's pinned tooltip and its copy button. A comment too.
/// * `%% about <text> | <events> | <start detail> | <end detail> [| <active seconds> [| <events during>]]`, after
///   a task (and its events and level), at most once, at most [#MAX_ABOUT_CHARS] characters after `about`: what
///   more is known of it, for the chat to show when it is pointed at: what it is or how it was made, how many events
///   it holds (digits), what the events it starts and ends at were of, and, optionally, how many seconds of its time
///   were active and how many events fell during it (a period's, digits); any may be empty. A comment too.
/// * `%% offset <start> [<end>]`, after a task and all its other comments, at most once: the offsets from UTC
///   (`+HH:MM` or `-HH:MM`) of its start and end, one where they are the same (a marker's always), for a chart whose
///   zone has more than one offset over it (across a change of clocks), where a wall-clock time alone doesn't say
///   which. A comment too; a chart without them is read as before. With both, a task's times are exact: a bar
///   whose end reads earlier on the clock than its start (02:45 +11:00 to 02:30 +10:00 as the clocks go back) is
///   read where its end is after its start by UTC, and one whose times read the same is a bar where they differ.
///
/// Anything else is outside it: other comments and directives (`%%`, so never `%%{init}%%`), `click`, `call` and
/// callbacks, `after` and `until`, `excludes`, `todayMarker` and Mermaid's other statements, front matter, and
/// the characters Mermaid reads as syntax in text (`#`, `;`, `%`, quotes, braces, angle brackets and backticks; not
/// a backslash, which a path from the data keeps). So is a task whose name Mermaid would read as a statement or a
/// date (one starting with a keyword, or with `2026-11-23`): [#startsLikeAStatement(String)] says which, for the
/// tool to avoid.
public final class MermaidGanttParser {

    /// The deepest level of detail a task may have.
    public static final int MAX_LEVEL = 9;
    /// The longest block read: past it, a block is shown as code.
    public static final int MAX_CHARS = 200_000;
    /// The most tasks a block may have.
    public static final int MAX_TASKS = 1_000;
    /// The most sections a block may have.
    public static final int MAX_SECTIONS = 200;
    /// The longest a task's `%% about` comment may be, after `about`.
    public static final int MAX_ABOUT_CHARS = 300;
    /// The longest a task's `%% name` comment may be, after `name`.
    public static final int MAX_NAME_CHARS = 100;
    /// The date format of a block that doesn't give one, as Mermaid's.
    public static final String DEFAULT_DATE_FORMAT = "YYYY-MM-DD";
    /// The tags a task may have.
    public static final List<String> TAGS = Collections.unmodifiableList(Arrays.asList(
            "done", "active", "crit", Task.MILESTONE));
    /// What Mermaid's gantt grammar reads at the start of a statement as a keyword (in any case), whatever follows
    /// it: a task's name must not start with one.
    public static final List<String> KEYWORDS = Collections.unmodifiableList(Arrays.asList(
            "gantt", "title", "dateformat", "axisformat", "section", "click", "call", "href", "excludes",
            "includes", "todaymarker", "tickinterval", "weekday", "weekend", "inclusiveenddates", "topaxis",
            "acctitle", "accdescr", "accdescription", "displaymode"));
    /// The characters Mermaid reads as syntax in text, never in a block of the subset.
    public static final String SYNTAX_CHARACTERS = "#;%\"'`{}<>";

    private static final String GANTT = "gantt";
    private static final String TITLE = "title";
    private static final String DATE_FORMAT = "dateformat";
    private static final String AXIS_FORMAT = "axisformat";
    private static final String SECTION = "section";
    private static final String COMMENT = "%%";
    private static final String EVENTS = "events";
    private static final String LEVEL = "level";
    private static final String ABOUT = "about";
    private static final String REFS = "refs";
    private static final String TABLE = "table";
    private static final String SERIES = "series";
    private static final String ACTION = "action";
    private static final String NAME = "name";
    private static final String OFFSET = "offset";
    // The parts of an about comment: its text, events, start detail and end detail.
    private static final int ABOUT_PARTS = 4;
    // Between a task's start event and its end event.
    private static final char EVENTS_SEPARATOR = '|';
    // The dayjs tokens of the subset (case matters: MM is the month, mm the minute).
    private static final List<String> DATE_TOKENS = Collections.unmodifiableList(Arrays.asList(
            "YYYY", "MM", "DD", "HH", "mm", "ss", "SSS"));
    private static final String DATE_SEPARATORS = "-/:. T";
    private static final String AXIS_TOKENS = "YymdebaHMS";

    private MermaidGanttParser() {
        // Static only.
    }

    /// @param text A block's text, e.g. a ```` ```mermaid ```` block's content.
    /// @return The chart it holds.
    /// @throws IllegalArgumentException if it isn't a gantt chart of the subset, saying where and why.
    public static MermaidGantt parse(final String text) {
        if (text == null) {
            throw new IllegalArgumentException("No text");
        } else if (text.length() > MAX_CHARS) {
            throw new IllegalArgumentException("Longer than " + MAX_CHARS + " characters");
        }
        final List<String> lines = lines(text);
        final Builder builder = new Builder();
        boolean started = false;
        for (int i = 0; i < lines.size(); i++) {
            final String line = lines.get(i).trim();
            if (line.isEmpty()) {
                continue;
            }
            if (!line.startsWith(COMMENT)) {
                builder.settle();
            }
            builder.line = i + 1;
            try {
                if (!started) {
                    if (!GANTT.equals(line.toLowerCase())) {
                        throw new IllegalArgumentException("not a gantt chart: it must start with 'gantt'");
                    }
                    started = true;
                } else {
                    statement(line, builder);
                }
            } catch (final IllegalArgumentException e) {
                throw new IllegalArgumentException("Line " + (i + 1) + ": " + e.getMessage());
            }
        }
        if (!started) {
            throw new IllegalArgumentException("Empty");
        }
        builder.settle();
        return builder.build();
    }

    /// @param text A block's text, or null.
    /// @return True if it is a gantt chart of the subset.
    public static boolean isValid(final String text) {
        try {
            parse(text);
            return true;
        } catch (final IllegalArgumentException e) {
            return false;
        }
    }

    /// @param name A task's name, as it would be written.
    /// @return True if Mermaid would read a task line starting with it as another statement or a date: it starts
    /// with a keyword ([#KEYWORDS], in any case) or a date (`dddd-dd-dd`).
    public static boolean startsLikeAStatement(final String name) {
        final String lower = name.trim().toLowerCase();
        for (final String keyword : KEYWORDS) {
            if (lower.startsWith(keyword)) {
                return true;
            }
        }
        return lower.length() >= 10
               && digits(lower, 0, 4) && lower.charAt(4) == '-'
               && digits(lower, 5, 2) && lower.charAt(7) == '-'
               && digits(lower, 8, 2);
    }

    // One statement after `gantt`.
    private static void statement(final String line, final Builder builder) {
        if (line.startsWith(COMMENT)) {
            events(line, builder);
            return;
        }
        final String keyword = firstWord(line).toLowerCase();
        final String rest = line.substring(Math.min(line.length(), keyword.length())).trim();
        final boolean followedBySpace = line.length() > keyword.length()
                                        && isSpace(line.charAt(keyword.length()));
        if (AXIS_FORMAT.equals(keyword) && followedBySpace) {
            checkCharacters(line, "%");
            builder.axisFormat(axisFormat(rest));
            return;
        }
        checkCharacters(line, "");
        if (TITLE.equals(keyword) && followedBySpace) {
            builder.title(rest);
        } else if (DATE_FORMAT.equals(keyword) && followedBySpace) {
            builder.dateFormat(dateFormat(rest));
        } else if (SECTION.equals(keyword) && followedBySpace) {
            builder.section(rest);
        } else if (startsLikeAStatement(line)) {
            throw new IllegalArgumentException("'" + keyword + "' is outside the subset");
        } else {
            builder.task(line);
        }
    }

    // A task's events, `%% events <start> | <end>`, its level, `%% level <n> | <parent>`, or what more is known of
    // it, `%% about ...`: the only comments of the subset.
    private static void events(final String line, final Builder builder) {
        final String comment = line.substring(COMMENT.length());
        final String trimmed = comment.trim();
        if (!comment.isEmpty() && isSpace(comment.charAt(0)) && isDirective(trimmed, LEVEL)) {
            level(trimmed.substring(LEVEL.length()), builder);
            return;
        }
        if (!comment.isEmpty() && isSpace(comment.charAt(0)) && isDirective(trimmed, ABOUT)) {
            about(trimmed.substring(ABOUT.length()), builder);
            return;
        }
        if (!comment.isEmpty() && isSpace(comment.charAt(0)) && isDirective(trimmed, REFS)) {
            refs(trimmed.substring(REFS.length()), builder);
            return;
        }
        if (!comment.isEmpty() && isSpace(comment.charAt(0)) && isDirective(trimmed, SERIES)) {
            final String series = trimmed.substring(SERIES.length()).trim();
            checkCharacters(series, "");
            builder.series(series);
            return;
        }
        if (!comment.isEmpty() && isSpace(comment.charAt(0)) && isDirective(trimmed, ACTION)) {
            final String action = trimmed.substring(ACTION.length()).trim();
            checkCharacters(action, "");
            builder.action(action);
            return;
        }
        if (!comment.isEmpty() && isSpace(comment.charAt(0)) && isDirective(trimmed, NAME)) {
            final String name = trimmed.substring(NAME.length()).trim();
            if (name.length() > MAX_NAME_CHARS) {
                throw new IllegalArgumentException("a name comment longer than " + MAX_NAME_CHARS + " characters");
            }
            checkCharacters(name, "");
            builder.fullName(name);
            return;
        }
        if (!comment.isEmpty() && isSpace(comment.charAt(0)) && isDirective(trimmed, OFFSET)) {
            offsets(trimmed.substring(OFFSET.length()), builder);
            return;
        }
        if (!comment.isEmpty() && isSpace(comment.charAt(0)) && isDirective(trimmed, TABLE)) {
            final String path = trimmed.substring(TABLE.length()).trim();
            checkCharacters(path, "");
            builder.table(path);
            return;
        }
        if (comment.isEmpty() || !isSpace(comment.charAt(0)) || !isDirective(trimmed, EVENTS)) {
            throw new IllegalArgumentException("a comment is outside the subset, but '%% events', '%% refs', "
                                               + "'%% level', '%% series', '%% action', '%% name', '%% about', "
                                               + "'%% offset' and '%% table'");
        }
        final String names = trimmed.substring(EVENTS.length());
        checkCharacters(names, "");
        final int separator = names.indexOf(EVENTS_SEPARATOR);
        if (separator < 0 || names.indexOf(EVENTS_SEPARATOR, separator + 1) >= 0) {
            throw new IllegalArgumentException("events need one '" + EVENTS_SEPARATOR + "' between the start's "
                                               + "and the end's");
        }
        builder.events(names.substring(0, separator).trim(), names.substring(separator + 1).trim());
    }

    // A task's events in Stroom, ` <start> | <end>`, each `StreamId:EventId` or empty.
    private static void refs(final String text, final Builder builder) {
        checkCharacters(text, "");
        final int separator = text.indexOf(EVENTS_SEPARATOR);
        if (separator < 0 || text.indexOf(EVENTS_SEPARATOR, separator + 1) >= 0) {
            throw new IllegalArgumentException("refs need one '" + EVENTS_SEPARATOR + "' between the start's and "
                                               + "the end's");
        }
        builder.refs(ref(text.substring(0, separator).trim()), ref(text.substring(separator + 1).trim()));
    }

    // A task's offsets from UTC, ` <start> [<end>]`, each `+HH:MM` or `-HH:MM`.
    private static void offsets(final String text, final Builder builder) {
        final String[] parts = text.trim().split(" +");
        if (parts.length < 1 || parts.length > 2 || parts[0].isEmpty()) {
            throw new IllegalArgumentException("an offset comment needs its start's offset, then its end's where "
                                               + "that differs");
        }
        for (final String part : parts) {
            if (!isOffset(part)) {
                throw new IllegalArgumentException("'" + part + "' isn't an offset from UTC, +HH:MM or -HH:MM");
            }
        }
        builder.offsets(parts[0], parts[parts.length - 1], parts.length == 2);
    }

    /// @param text Some text.
    /// @return True if it is an offset from UTC as a chart's `%% offset` comment holds one: `+HH:MM` or `-HH:MM`, at
    /// most 18 hours, e.g. `+11:00`, `-05:30`, `+00:00`.
    public static boolean isOffset(final String text) {
        if (text == null || text.length() != 6 || (text.charAt(0) != '+' && text.charAt(0) != '-')
            || !digits(text, 1, 2) || text.charAt(3) != ':' || !digits(text, 4, 2)) {
            return false;
        }
        final int hours = Integer.parseInt(text.substring(1, 3));
        final int minutes = Integer.parseInt(text.substring(4, 6));
        return minutes < 60 && hours * 60 + minutes <= 18 * 60;
    }

    // An event in Stroom, or null for none (empty).
    private static MermaidGantt.Ref ref(final String text) {
        if (text.isEmpty()) {
            return null;
        }
        final MermaidGantt.Ref ref = MermaidGantt.Ref.parse(text);
        if (ref == null) {
            throw new IllegalArgumentException("'" + text + "' isn't an event's StreamId:EventId");
        }
        return ref;
    }

    private static boolean isDirective(final String trimmed, final String name) {
        return trimmed.startsWith(name) && trimmed.length() > name.length() && isSpace(trimmed.charAt(name.length()));
    }

    // A task's level, ` <n> | <parent id>`.
    private static void level(final String text, final Builder builder) {
        checkCharacters(text, "");
        final int separator = text.indexOf(EVENTS_SEPARATOR);
        final int kindSeparator = separator < 0
                ? -1
                : text.indexOf(EVENTS_SEPARATOR, separator + 1);
        if (separator < 0 || (kindSeparator >= 0 && text.indexOf(EVENTS_SEPARATOR, kindSeparator + 1) >= 0)) {
            throw new IllegalArgumentException("a level needs one '" + EVENTS_SEPARATOR + "' between it and its "
                                               + "parent (and one more before its kind, if given)");
        }
        final String number = text.substring(0, separator).trim();
        final String parent = (kindSeparator < 0
                ? text.substring(separator + 1)
                : text.substring(separator + 1, kindSeparator)).trim();
        final String kind = kindSeparator < 0
                ? ""
                : text.substring(kindSeparator + 1).trim();
        if (!isKind(kind)) {
            throw new IllegalArgumentException("'" + kind + "' isn't a kind: letters, digits, spaces and '-'");
        }
        if (number.length() != 1 || number.charAt(0) < '1' || number.charAt(0) > (char) ('0' + MAX_LEVEL)) {
            throw new IllegalArgumentException("a level is a number from 1 to " + MAX_LEVEL);
        }
        if (!parent.isEmpty() && !isId(parent)) {
            throw new IllegalArgumentException("'" + parent + "' isn't an id");
        }
        builder.level(number.charAt(0) - '0', parent, kind);
    }

    // True for a kind of span: characters a kind may hold ([#isKindCharacter]), at most 40 of them; or none.
    private static boolean isKind(final String kind) {
        if (kind.length() > 40) {
            return false;
        }
        for (int i = 0; i < kind.length(); i++) {
            if (!isKindCharacter(kind.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /// A rule the same in the browser as on the server: GWT's `Character.isLetterOrDigit` knows only ASCII, so a
    /// kind of non-ASCII letters (e.g. `Überprüfung`) the server wrote and read would fail to parse in the chat.
    ///
    /// @param c A character of a kind of span (`%% level`'s third part).
    /// @return True if a kind may hold it: an ASCII letter or digit, a space, `-`, or any character from U+00C0 on
    /// (where Latin-1's letters start) but `×`, `÷`, the blocks of punctuation, spaces and symbols from U+2000 to
    /// U+2BFF (general punctuation, arrows, maths, box drawing and the like), supplemental punctuation (U+2E00 to
    /// U+2E7F), CJK symbols and punctuation (U+3000 to U+303F, the ideographic space among them), the byte order
    /// mark and surrogates (so a kind cut short never splits a pair).
    public static boolean isKindCharacter(final char c) {
        if (isLetter(c) || isDigit(c) || c == ' ' || c == '-') {
            return true;
        }
        return c >= '\u00C0'
               && c != '\u00D7'
               && c != '\u00F7'
               && (c < '\u2000' || c > '\u2BFF')
               && (c < '\u2E00' || c > '\u2E7F')
               && (c < '\u3000' || c > '\u303F')
               && c != '\uFEFF'
               && (c < '\uD800' || c > '\uDFFF');
    }

    // What more is known of a task, ` <text> | <events> | <start detail> | <end detail>`, then its active seconds
    // and its count of events during it where known (either may be empty).
    private static void about(final String text, final Builder builder) {
        checkCharacters(text, "");
        if (text.length() > MAX_ABOUT_CHARS) {
            throw new IllegalArgumentException("an about comment is longer than " + MAX_ABOUT_CHARS + " characters");
        }
        final List<String> parts = new ArrayList<>();
        int from = 0;
        for (int i = 0; i <= text.length(); i++) {
            if (i == text.length() || text.charAt(i) == EVENTS_SEPARATOR) {
                parts.add(text.substring(from, i).trim());
                from = i + 1;
            }
        }
        if (parts.size() < ABOUT_PARTS || parts.size() > ABOUT_PARTS + 2) {
            throw new IllegalArgumentException("an about comment needs " + (ABOUT_PARTS - 1) + " '"
                                               + EVENTS_SEPARATOR + "' between its text, events, start and end "
                                               + "(and one more before its active seconds, and one more before its "
                                               + "events during it, if given)");
        }
        final String events = parts.get(1);
        if (!events.isEmpty() && (events.length() > 9 || !digits(events, 0, events.length()))) {
            throw new IllegalArgumentException("an about comment's events are a count");
        }
        final String active = parts.size() > ABOUT_PARTS
                ? parts.get(ABOUT_PARTS)
                : "";
        if (!active.isEmpty() && (active.length() > 9 || !digits(active, 0, active.length()))) {
            throw new IllegalArgumentException("an about comment's active seconds are a count");
        }
        final String during = parts.size() > ABOUT_PARTS + 1
                ? parts.get(ABOUT_PARTS + 1)
                : "";
        if (!during.isEmpty() && (during.length() > 9 || !digits(during, 0, during.length()))) {
            throw new IllegalArgumentException("an about comment's events during it are a count");
        }
        builder.about(new MermaidGantt.About(parts.get(0), events.isEmpty()
                ? -1
                : Integer.parseInt(events), parts.get(2), parts.get(3), active.isEmpty()
                ? -1
                : Long.parseLong(active), during.isEmpty()
                ? -1
                : Integer.parseInt(during)));
    }

    // Refuses a line with a character Mermaid reads as syntax in text, but those allowed.
    private static void checkCharacters(final String line, final String allowed) {
        for (int i = 0; i < line.length(); i++) {
            final char c = line.charAt(i);
            if ((SYNTAX_CHARACTERS.indexOf(c) >= 0 && allowed.indexOf(c) < 0) || (c < ' ' && c != '\t')) {
                throw new IllegalArgumentException("the character '" + c + "' is outside the subset");
            }
        }
    }

    // The dayjs date format a block's times are in, checked: only the tokens and separators of the subset.
    private static String dateFormat(final String format) {
        final List<String> tokens = dateTokens(format);
        if (!tokens.contains("YYYY") || !tokens.contains("MM") || !tokens.contains("DD")) {
            throw new IllegalArgumentException("a date format needs YYYY, MM and DD");
        }
        return format;
    }

    // The date format's parts: each token, and each separator as itself.
    private static List<String> dateTokens(final String format) {
        final List<String> parts = new ArrayList<>();
        int i = 0;
        while (i < format.length()) {
            final String token = dateTokenAt(format, i);
            if (token != null) {
                if (parts.contains(token)) {
                    throw new IllegalArgumentException("the date format has " + token + " twice");
                }
                parts.add(token);
                i += token.length();
            } else if (DATE_SEPARATORS.indexOf(format.charAt(i)) >= 0) {
                parts.add(String.valueOf(format.charAt(i)));
                i++;
            } else {
                throw new IllegalArgumentException("the date format '" + format + "' is outside the subset");
            }
        }
        return parts;
    }

    private static String dateTokenAt(final String format, final int i) {
        for (final String token : DATE_TOKENS) {
            if (format.startsWith(token, i)) {
                return token;
            }
        }
        return null;
    }

    // The d3 axis format, checked: only the tokens of the subset.
    private static String axisFormat(final String format) {
        for (int i = 0; i < format.length(); i++) {
            if (format.charAt(i) == '%') {
                if (i + 1 >= format.length() || AXIS_TOKENS.indexOf(format.charAt(i + 1)) < 0) {
                    throw new IllegalArgumentException("the axis format '" + format + "' is outside the subset");
                }
                i++;
            }
        }
        return format;
    }

    /// Reads a time strictly, as Mermaid does: each number with as many digits as its token, each separator as it
    /// is, and a date there is.
    ///
    /// @param text   The time as written.
    /// @param format The date format of the subset it is in.
    /// @return It as [MermaidGantt#wallClock] gives it.
    /// @throws IllegalArgumentException if it isn't a time in the format.
    static long time(final String text, final String format) {
        final List<String> parts = dateTokens(format);
        final int[] fields = {1970, 1, 1, 0, 0, 0, 0};
        int at = 0;
        for (final String part : parts) {
            final int field = fieldOf(part);
            if (field < 0) {
                if (!text.startsWith(part, at)) {
                    throw new IllegalArgumentException("'" + text + "' isn't a time in the format " + format);
                }
                at += part.length();
            } else {
                if (!digits(text, at, part.length())) {
                    throw new IllegalArgumentException("'" + text + "' isn't a time in the format " + format);
                }
                fields[field] = Integer.parseInt(text.substring(at, at + part.length()));
                at += part.length();
            }
        }
        if (at != text.length()) {
            throw new IllegalArgumentException("'" + text + "' isn't a time in the format " + format);
        }
        if (fields[1] < 1 || fields[1] > 12
            || fields[2] < 1 || fields[2] > MermaidGantt.daysInMonth(fields[0], fields[1])
            || fields[3] > 23 || fields[4] > 59 || fields[5] > 59) {
            throw new IllegalArgumentException("'" + text + "' isn't a date and time there is");
        }
        return MermaidGantt.wallClock(fields[0], fields[1], fields[2], fields[3], fields[4], fields[5], fields[6]);
    }

    // The index of a token's field: year, month, day, hour, minute, second, millisecond.
    private static int fieldOf(final String token) {
        return switch (token) {
            case "YYYY" -> 0;
            case "MM" -> 1;
            case "DD" -> 2;
            case "HH" -> 3;
            case "mm" -> 4;
            case "ss" -> 5;
            case "SSS" -> 6;
            default -> -1;
        };
    }

    /// @param text A task's end as written.
    /// @return It as a duration (a number and `ms`, `s`, `m`, `h`, `d` or `w`) in milliseconds, or -1 if it isn't
    /// one.
    static long duration(final String text) {
        int i = 0;
        while (i < text.length() && (isDigit(text.charAt(i)) || text.charAt(i) == '.')) {
            i++;
        }
        if (i == 0 || i == text.length()) {
            return -1;
        }
        final String number = text.substring(0, i);
        if (number.startsWith(".") || number.endsWith(".") || number.indexOf('.') != number.lastIndexOf('.')
            || number.length() > 9) {
            return -1;
        }
        final long unit = switch (text.substring(i)) {
            case "ms" -> 1L;
            case "s" -> 1_000L;
            case "m" -> 60_000L;
            case "h" -> 3_600_000L;
            case "d" -> MermaidGantt.MILLIS_PER_DAY;
            case "w" -> 7 * MermaidGantt.MILLIS_PER_DAY;
            default -> -1L;
        };
        return unit < 0
                ? -1
                : Math.round(Double.parseDouble(number) * unit);
    }

    private static List<String> lines(final String text) {
        final List<String> lines = new ArrayList<>();
        int from = 0;
        for (int i = 0; i <= text.length(); i++) {
            if (i == text.length() || text.charAt(i) == '\n') {
                String line = text.substring(from, i);
                if (line.endsWith("\r")) {
                    line = line.substring(0, line.length() - 1);
                }
                lines.add(line);
                from = i + 1;
            }
        }
        return lines;
    }

    // The letters a line starts with.
    private static String firstWord(final String line) {
        int i = 0;
        while (i < line.length() && isLetter(line.charAt(i))) {
            i++;
        }
        return line.substring(0, i);
    }

    private static List<String> items(final String data) {
        final List<String> items = new ArrayList<>();
        int from = 0;
        for (int i = 0; i <= data.length(); i++) {
            if (i == data.length() || data.charAt(i) == ',') {
                items.add(data.substring(from, i).trim());
                from = i + 1;
            }
        }
        return items;
    }

    private static boolean isId(final String text) {
        if (text.isEmpty() || !isLetter(text.charAt(0))) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);
            if (!isLetter(c) && !isDigit(c) && c != '_' && c != '-') {
                return false;
            }
        }
        return true;
    }

    private static boolean digits(final String text, final int from, final int count) {
        if (from + count > text.length()) {
            return false;
        }
        for (int i = from; i < from + count; i++) {
            if (!isDigit(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isDigit(final char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isLetter(final char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static boolean isSpace(final char c) {
        return c == ' ' || c == '\t';
    }


    // --------------------------------------------------------------------------------


    // The chart as it is read.
    private static final class Builder {

        private final List<Section> sections = new ArrayList<>();
        private String title;
        private String dateFormat;
        private String axisFormat;
        private String table;
        private String sectionName = "";
        private List<Task> tasks = new ArrayList<>();
        private int taskCount;
        private boolean anyTask;
        // True while the last statement read is a task with no events yet.
        private boolean eventsMayFollow;
        // True while the last task read has no level yet.
        private boolean levelMayFollow;
        // True while the last task read has nothing more known of it yet.
        private boolean aboutMayFollow;
        // True while the last task read has no events in Stroom yet (before its level and about).
        private boolean refsMayFollow;
        // True while the last task read has no series yet (before its about).
        private boolean seriesMayFollow;
        // True while the last task read has no action yet (before its name and about).
        private boolean actionMayFollow;
        // True while the last task read has no whole name yet (before its about).
        private boolean nameMayFollow;
        // True while the last task read has no offsets yet (after all its other comments).
        private boolean offsetMayFollow;
        // The line of the statement being read, from 1.
        private int line;
        // The line of the last task read, until it is checked ([#settle]) once its comments are read; else 0.
        private int unsettledLine;

        private void title(final String text) {
            eventsMayFollow = false;
            levelMayFollow = false;
            aboutMayFollow = false;
            refsMayFollow = false;
            seriesMayFollow = false;
            actionMayFollow = false;
            nameMayFollow = false;
            offsetMayFollow = false;
            if (title != null) {
                throw new IllegalArgumentException("a second title");
            }
            title = text;
        }

        private void dateFormat(final String format) {
            eventsMayFollow = false;
            levelMayFollow = false;
            aboutMayFollow = false;
            refsMayFollow = false;
            seriesMayFollow = false;
            actionMayFollow = false;
            nameMayFollow = false;
            offsetMayFollow = false;
            if (dateFormat != null) {
                throw new IllegalArgumentException("a second date format");
            } else if (anyTask) {
                throw new IllegalArgumentException("the date format must come before the tasks");
            }
            dateFormat = format;
        }

        private void axisFormat(final String format) {
            eventsMayFollow = false;
            levelMayFollow = false;
            aboutMayFollow = false;
            refsMayFollow = false;
            seriesMayFollow = false;
            actionMayFollow = false;
            nameMayFollow = false;
            offsetMayFollow = false;
            if (axisFormat != null) {
                throw new IllegalArgumentException("a second axis format");
            }
            axisFormat = format;
        }

        private void section(final String name) {
            eventsMayFollow = false;
            levelMayFollow = false;
            aboutMayFollow = false;
            refsMayFollow = false;
            seriesMayFollow = false;
            actionMayFollow = false;
            nameMayFollow = false;
            offsetMayFollow = false;
            endSection();
            if (sections.size() >= MAX_SECTIONS) {
                throw new IllegalArgumentException("more than " + MAX_SECTIONS + " sections");
            }
            sectionName = name;
        }

        private void task(final String line) {
            final int colon = line.indexOf(':');
            if (colon < 0) {
                throw new IllegalArgumentException("a task needs ':' after its name");
            }
            final String name = line.substring(0, colon).trim();
            if (name.isEmpty()) {
                throw new IllegalArgumentException("a task needs a name");
            }
            final List<String> items = items(line.substring(colon + 1));
            final List<String> tags = new ArrayList<>();
            while (!items.isEmpty() && TAGS.contains(items.get(0))) {
                if (tags.contains(items.get(0))) {
                    throw new IllegalArgumentException("the tag " + items.get(0) + " twice");
                }
                tags.add(items.remove(0));
            }
            if (items.size() != 2 && items.size() != 3) {
                throw new IllegalArgumentException("a task needs a start and an end or duration, after an "
                                                   + "optional id");
            }
            final String id = items.size() == 3
                    ? items.remove(0)
                    : null;
            if (id != null && !isId(id)) {
                throw new IllegalArgumentException("'" + id + "' isn't an id");
            }
            final String format = dateFormat == null
                    ? DEFAULT_DATE_FORMAT
                    : dateFormat;
            final long start = time(items.get(0), format);
            final long length = duration(items.get(1));
            final long end = length >= 0
                    ? start + length
                    : time(items.get(1), format);
            if (++taskCount > MAX_TASKS) {
                throw new IllegalArgumentException("more than " + MAX_TASKS + " tasks");
            }
            anyTask = true;
            eventsMayFollow = true;
            levelMayFollow = true;
            aboutMayFollow = true;
            refsMayFollow = true;
            seriesMayFollow = true;
            actionMayFollow = true;
            nameMayFollow = true;
            offsetMayFollow = true;
            // Whether it ends before it starts, or is a marker with an end's event, is told once its comments are
            // read: across a change of clocks its offsets (after all its other comments) say.
            unsettledLine = this.line;
            tasks.add(new Task(name, id, tags, start, end));
        }

        private void events(final String startEvent, final String endEvent) {
            if (!eventsMayFollow) {
                throw new IllegalArgumentException("events must follow a task, once");
            }
            eventsMayFollow = false;
            tasks.set(tasks.size() - 1, tasks.get(tasks.size() - 1).withEvents(startEvent, endEvent));
        }

        private void level(final int level, final String parent, final String kind) {
            if (!levelMayFollow) {
                throw new IllegalArgumentException("a level must follow a task, once");
            }
            levelMayFollow = false;
            eventsMayFollow = false;
            refsMayFollow = false;
            tasks.set(tasks.size() - 1, tasks.get(tasks.size() - 1).withLevel(level, parent).withKind(kind));
        }

        // The series a task is part of: after it (and its events, refs and level), once, before its about.
        private void series(final String series) {
            if (!seriesMayFollow) {
                throw new IllegalArgumentException("a series must follow a task (and its events, refs and level), "
                                                   + "once, before its about");
            } else if (series.isEmpty()) {
                throw new IllegalArgumentException("a series needs a name");
            }
            seriesMayFollow = false;
            eventsMayFollow = false;
            levelMayFollow = false;
            refsMayFollow = false;
            tasks.set(tasks.size() - 1, tasks.get(tasks.size() - 1).withSeries(series));
        }

        // What was done in a task: after it (and its events, refs, level and series), once, before its name and
        // about.
        private void action(final String action) {
            if (!actionMayFollow) {
                throw new IllegalArgumentException("an action must follow a task (and its events, refs, level and "
                                                   + "series), once, before its name and about");
            } else if (action.isEmpty()) {
                throw new IllegalArgumentException("an action needs a word");
            }
            actionMayFollow = false;
            seriesMayFollow = false;
            eventsMayFollow = false;
            levelMayFollow = false;
            refsMayFollow = false;
            tasks.set(tasks.size() - 1, tasks.get(tasks.size() - 1).withAction(action));
        }

        // A task's whole name, where its line's was cut: after it (and its events, refs, level, series and action),
        // once, before its about.
        private void fullName(final String name) {
            if (!nameMayFollow) {
                throw new IllegalArgumentException("a name must follow a task (and its events, refs, level, series "
                                                   + "and action), once, before its about");
            } else if (name.isEmpty()) {
                throw new IllegalArgumentException("a name comment needs a name");
            }
            nameMayFollow = false;
            actionMayFollow = false;
            seriesMayFollow = false;
            eventsMayFollow = false;
            levelMayFollow = false;
            refsMayFollow = false;
            tasks.set(tasks.size() - 1, tasks.get(tasks.size() - 1).withFullName(name));
        }

        private void about(final MermaidGantt.About about) {
            if (!aboutMayFollow) {
                throw new IllegalArgumentException("an about comment must follow a task (and its events and level), "
                                                   + "once");
            }
            aboutMayFollow = false;
            eventsMayFollow = false;
            levelMayFollow = false;
            refsMayFollow = false;
            seriesMayFollow = false;
            actionMayFollow = false;
            nameMayFollow = false;
            tasks.set(tasks.size() - 1, tasks.get(tasks.size() - 1).withAbout(about));
        }

        private void refs(final MermaidGantt.Ref startRef, final MermaidGantt.Ref endRef) {
            if (!refsMayFollow) {
                throw new IllegalArgumentException("refs must follow a task (and its events), once, before its "
                                                   + "level and about");
            }
            refsMayFollow = false;
            eventsMayFollow = false;
            final Task task = tasks.get(tasks.size() - 1);
            tasks.set(tasks.size() - 1, task.withRefs(startRef, endRef));
        }

        // A task's offsets: after it and all its other comments, once.
        private void offsets(final String startOffset, final String endOffset, final boolean two) {
            if (!offsetMayFollow) {
                throw new IllegalArgumentException("an offset comment must follow a task and all its other comments, "
                                                   + "once");
            }
            final Task task = tasks.get(tasks.size() - 1);
            if (two && task.withOffsets(startOffset, endOffset).isMarker()) {
                throw new IllegalArgumentException("a marker has one offset, of its time");
            }
            offsetMayFollow = false;
            aboutMayFollow = false;
            eventsMayFollow = false;
            levelMayFollow = false;
            refsMayFollow = false;
            seriesMayFollow = false;
            actionMayFollow = false;
            nameMayFollow = false;
            tasks.set(tasks.size() - 1, task.withOffsets(startOffset, endOffset));
        }

        /// Checks the last task read, once all its comments are: it must not end before it starts (by UTC where
        /// its offsets say, else by the clock), and a marker has no end's event.
        ///
        /// @throws IllegalArgumentException if it does, saying the task's line.
        private void settle() {
            if (unsettledLine <= 0) {
                return;
            }
            final int taskLine = unsettledLine;
            unsettledLine = 0;
            final Task task = tasks.get(tasks.size() - 1);
            if (task.length() < 0) {
                throw new IllegalArgumentException("Line " + taskLine + ": the task ends before it starts"
                                                   + (task.startOffset() == null
                        ? ""
                        : ", by its offsets too"));
            } else if (task.isMarker() && task.endRef() != null) {
                throw new IllegalArgumentException("Line " + taskLine + ": a marker has no end to refer to");
            }
        }

        private void endSection() {
            if (!tasks.isEmpty() || !sectionName.isEmpty()) {
                sections.add(new Section(sectionName, tasks));
            }
            tasks = new ArrayList<>();
        }

        // The chart's table, `%% table <path>`: once, before the tasks.
        private void table(final String path) {
            eventsMayFollow = false;
            levelMayFollow = false;
            aboutMayFollow = false;
            refsMayFollow = false;
            seriesMayFollow = false;
            actionMayFollow = false;
            nameMayFollow = false;
            offsetMayFollow = false;
            if (table != null) {
                throw new IllegalArgumentException("a second table");
            } else if (anyTask) {
                throw new IllegalArgumentException("the table must come before the tasks");
            } else if (!path.startsWith("/") || path.isEmpty()) {
                throw new IllegalArgumentException("a table is a workspace path, from /");
            }
            table = path;
        }

        private MermaidGantt build() {
            endSection();
            return new MermaidGantt(title, dateFormat == null
                    ? DEFAULT_DATE_FORMAT
                    : dateFormat, axisFormat, sections, table);
        }
    }
}
