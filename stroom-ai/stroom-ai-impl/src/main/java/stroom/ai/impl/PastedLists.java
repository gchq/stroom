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

package stroom.ai.impl;

import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/// Long lists a user pastes into a chat message (e.g. thousands of host names to count events for), found by their
/// shape alone: a run of more lines than an attached table is given in full ([ContextAssembler#MAX_FULL_TABLE_ROWS]),
/// with no blank line, each line either one value (no tab, comma, semicolon or bar; all with spaces in them or all
/// without, so a sentence before or after a list of names isn't taken for one) or the same number of values split by
/// the same one of those. Stroom saves each as a table attachment, which the model joins with rather than
/// copying the values into a query; in later turns the list in the message is replaced by a short note saying where
/// it is.
public final class PastedLists {

    /// The fewest lines a pasted list has: more than an attached table given to the model in full.
    static final int MIN_ROWS = ContextAssembler.MAX_FULL_TABLE_ROWS + 1;
    /// The longest a line of a list may be.
    static final int MAX_LINE_LENGTH = 1_000;
    /// What a pasted list's attachment is described as, before its number.
    public static final String DESCRIPTION = "Pasted list";
    /// The name of a one-value list's column.
    static final String VALUE_COLUMN = "value";

    // The delimiters a line of several values may be split by, the first found in a line used.
    private static final String DELIMITERS = "\t,;|";
    private static final char NO_DELIMITER = 0;

    private PastedLists() {
        // Static only.
    }

    /// @param text A user's message.
    /// @return The long lists in it, in order; none if it has none.
    public static List<PastedList> find(final String text) {
        final List<PastedList> lists = new ArrayList<>();
        if (NullSafe.isBlankString(text)) {
            return lists;
        }
        final List<Line> run = new ArrayList<>();
        int start = 0;
        while (start <= text.length()) {
            final int newline = text.indexOf('\n', start);
            final int end = newline < 0
                    ? text.length()
                    : newline;
            final Line line = line(text, start, end);
            if (line == null || (!run.isEmpty() && !line.sameShape(run.getFirst()))) {
                addIfLong(run, lists);
                run.clear();
            }
            if (line != null) {
                run.add(line);
            }
            if (newline < 0) {
                break;
            }
            start = newline + 1;
        }
        addIfLong(run, lists);
        return lists;
    }

    /// The message as the model is given it in later turns: each long list replaced by a note of how many values it
    /// held and where it was saved, the text round it kept.
    ///
    /// @param text  A user's message.
    /// @param paths Where each of its lists was saved, in order; a list with no path is kept as it is.
    /// @return The message with its saved lists replaced.
    public static String abbreviate(final String text, final List<String> paths) {
        final List<PastedList> lists = find(text);
        if (lists.isEmpty() || NullSafe.isEmptyCollection(paths)) {
            return text;
        }
        final StringBuilder sb = new StringBuilder();
        int from = 0;
        for (int i = 0; i < lists.size() && i < paths.size(); i++) {
            final PastedList list = lists.get(i);
            sb.append(text, from, list.start()).append(list.note(paths.get(i)));
            from = list.end();
        }
        return sb.append(text, from, text.length()).toString();
    }

    /// What the model is told of a list pasted in a message that steers a run, saved as it was sent: the message
    /// follows with the list in full, and the attachment's profile comes with the next question.
    ///
    /// @param description The list's attachment's description, e.g. "Pasted list 1 from the message below".
    /// @param path        Where it was saved.
    /// @return The note.
    public static String savedNote(final String description, final String path) {
        return "[" + description + " was saved as the workspace file " + path + ": it is a list the user pasted in "
               + "the message that follows. Join with it (the table tool's join; keep: unmatched for values with no "
               + "match) rather than copying its values into a query.]";
    }

    // The line from start to end, or null if it can't be part of a list (blank, too long, or one value introducing
    // what follows, as in "these hosts:").
    private static Line line(final String text, final int start, final int end) {
        final int contentEnd = end > start && text.charAt(end - 1) == '\r'
                ? end - 1
                : end;
        final String stripped = text.substring(start, contentEnd).strip();
        if (stripped.isEmpty() || stripped.length() > MAX_LINE_LENGTH) {
            return null;
        }
        final char delimiter = delimiter(stripped);
        if (delimiter == NO_DELIMITER) {
            return stripped.endsWith(":")
                    ? null
                    : new Line(start, contentEnd, NO_DELIMITER, List.of(stripped), hasSpace(stripped));
        }
        final List<String> values = new ArrayList<>();
        for (final String value : stripped.split(Pattern.quote(String.valueOf(delimiter)), -1)) {
            values.add(unquoted(value.strip()));
        }
        return new Line(start, contentEnd, delimiter, values, false);
    }

    private static boolean hasSpace(final String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isWhitespace(value.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private static char delimiter(final String line) {
        for (int i = 0; i < DELIMITERS.length(); i++) {
            if (line.indexOf(DELIMITERS.charAt(i)) >= 0) {
                return DELIMITERS.charAt(i);
            }
        }
        return NO_DELIMITER;
    }

    // A value in double quotes, as a CSV cell may be, without them.
    private static String unquoted(final String value) {
        return value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")
                ? value.substring(1, value.length() - 1).replace("\"\"", "\"")
                : value;
    }

    private static void addIfLong(final List<Line> run, final List<PastedList> lists) {
        if (run.size() < MIN_ROWS) {
            return;
        }
        final int width = run.getFirst().values().size();
        final List<String> columns = new ArrayList<>();
        if (width == 1) {
            columns.add(VALUE_COLUMN);
        } else {
            for (int i = 1; i <= width; i++) {
                columns.add(VALUE_COLUMN + "_" + i);
            }
        }
        lists.add(new PastedList(run.getFirst().start(), run.getLast().end(), columns,
                run.stream().map(Line::values).toList()));
    }


    // --------------------------------------------------------------------------------


    /// A long list in a message.
    ///
    /// @param start   Where it starts in the message.
    /// @param end     Where it ends (its last line's end, before any line break).
    /// @param columns Its columns: `value` for a list of one value a line, else `value_1`, `value_2`...
    /// @param rows    Its rows, a line each, in order.
    public record PastedList(int start, int end, List<String> columns, List<List<String>> rows) {

        /// @param path Where the list was saved.
        /// @return The note it is replaced by in later turns, e.g. "(list of 5000 values, saved as
        /// /attachments/12.md)".
        public String note(final String path) {
            return columns.size() == 1
                    ? "(list of " + rows.size() + " values, saved as " + path + ")"
                    : "(list of " + rows.size() + " rows of " + columns.size() + " values, saved as " + path + ")";
        }
    }

    // A line that could be part of a list: where it is, its values, and for one value, whether it has a space.
    private record Line(int start, int end, char delimiter, List<String> values, boolean spaced) {

        boolean sameShape(final Line other) {
            return delimiter == other.delimiter && values.size() == other.values.size() && spaced == other.spaced;
        }
    }
}
