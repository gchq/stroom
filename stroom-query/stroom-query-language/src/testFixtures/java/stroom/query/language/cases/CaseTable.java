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

package stroom.query.language.cases;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/// The table of cases, which is the test of the rules in `stroom-query-language/docs/types-and-comparisons.md`.
///
/// A file of cases is Markdown, so that it reads as the record does. Each table in it has a heading row, and a
/// column, `Stage`, that is the stage of the record's plan from which the case holds. Cases of a later stage than
/// [#CURRENT_STAGE] are not run, unless the system property [#RUN_ALL_PROPERTY] is `true`, which shows what is still
/// to do. A heading of the file names the cases under it.
///
/// A case of a rule that is left to the follow-up issue has [#FOLLOW_UP] as its stage. It is never run, whatever
/// the system property is, as no stage of this plan builds its rule.
///
/// A table can have a column, `Zone`, that is the time zone that a case is worked out in, for cases outside UTC. A
/// table with no such column, and a case whose cell of it is empty, is in UTC.
///
/// A cell's value is its text without the spaces around it, and without the backticks of code if all of it is code.
/// `\|` is a `|` in a cell.
public final class CaseTable {

    /// The stage of the record's plan that is built. Each stage raises it.
    public static final int CURRENT_STAGE = 12;

    /// The system property that runs the cases of every stage.
    public static final String RUN_ALL_PROPERTY = "testAllCases";

    /// The column of the stage from which a case holds.
    public static final String STAGE = "Stage";

    /// The stage of a case whose rule is left to the follow-up issue, which no stage of this plan builds.
    public static final String FOLLOW_UP = "follow-up";

    /// The column of the time zone that a case is worked out in, which a table need not have.
    public static final String ZONE = "Zone";

    /// The last stage of the record's plan.
    public static final int LAST_STAGE = 25;

    // The row under the heading of a table: `| --- | :--: |`.
    private static final Pattern SEPARATOR = Pattern.compile("\\|?\\s*:?-+:?\\s*(\\|\\s*:?-+:?\\s*)*\\|?");

    private CaseTable() {
    }

    /// Reads the cases of a file of this package's resources.
    ///
    /// @param fileName The name of the file, such as `expressions.md`.
    /// @return The cases, in the order of the file.
    /// @throws IllegalArgumentException If there is no such file, or a table in it is not well made.
    public static List<Case> read(final String fileName) {
        final InputStream inputStream = CaseTable.class.getResourceAsStream(fileName);
        if (inputStream == null) {
            throw new IllegalArgumentException("No file of cases '" + fileName + "'");
        }
        try (final BufferedReader reader = new BufferedReader(
                new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
            return read(fileName, reader);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /// Reads the cases of Markdown text.
    ///
    /// @param fileName The name of the file the text is from, for messages.
    /// @param reader   The text.
    /// @return The cases, in the order of the text.
    /// @throws IOException             If the text can't be read.
    /// @throws IllegalArgumentException If a table is not well made.
    public static List<Case> read(final String fileName, final BufferedReader reader) throws IOException {
        final List<Case> cases = new ArrayList<>();
        String heading = "";
        List<String> columns = null;
        boolean separatorRead = false;
        boolean inCode = false;
        int lineNumber = 0;
        String line;
        while ((line = reader.readLine()) != null) {
            lineNumber++;
            final String trimmed = line.strip();
            if (trimmed.startsWith("```")) {
                inCode = !inCode;
                columns = null;
            } else if (inCode) {
                // A block of code is never a table.
                continue;
            } else if (!trimmed.startsWith("|")) {
                columns = null;
                if (trimmed.startsWith("#")) {
                    heading = trimmed.replaceFirst("^#+", "").strip();
                }
            } else if (columns == null) {
                columns = cells(trimmed);
                separatorRead = false;
                if (!columns.contains(STAGE)) {
                    throw new IllegalArgumentException(
                            fileName + ":" + lineNumber + ": A table of cases needs a column '" + STAGE + "'");
                }
            } else if (!separatorRead) {
                if (!SEPARATOR.matcher(trimmed).matches()) {
                    throw new IllegalArgumentException(
                            fileName + ":" + lineNumber + ": The heading of a table needs a row of `---` under it");
                }
                separatorRead = true;
            } else {
                cases.add(createCase(fileName, lineNumber, heading, columns, cells(trimmed)));
            }
        }
        return Collections.unmodifiableList(cases);
    }

    private static Case createCase(final String fileName,
                                   final int lineNumber,
                                   final String heading,
                                   final List<String> columns,
                                   final List<String> values) {
        final String where = fileName + ":" + lineNumber;
        if (values.size() != columns.size()) {
            throw new IllegalArgumentException(where + ": " + values.size() + " cells where the table has "
                                               + columns.size() + " columns");
        }
        final Map<String, String> cells = new LinkedHashMap<>();
        for (int i = 0; i < columns.size(); i++) {
            cells.put(columns.get(i), values.get(i));
        }
        final boolean followUp = FOLLOW_UP.equals(cells.get(STAGE));
        final int stage = followUp
                ? LAST_STAGE + 1
                : stage(where, cells.get(STAGE));
        return new Case(where, heading, stage, followUp, zone(where, cells.get(ZONE)),
                Collections.unmodifiableMap(cells));
    }

    private static int stage(final String where, final String text) {
        final int stage;
        try {
            stage = Integer.parseInt(text);
        } catch (final NumberFormatException e) {
            throw new IllegalArgumentException(where + ": The stage '" + text + "' is not a number or '"
                                               + FOLLOW_UP + "'");
        }
        if (stage < 0 || stage > LAST_STAGE) {
            throw new IllegalArgumentException(where + ": The stage " + stage + " is not from 0 to " + LAST_STAGE);
        }
        return stage;
    }

    // The zone of a case, which is UTC where the table has no column of zones or the cell is empty.
    private static ZoneId zone(final String where, final String text) {
        if (text == null || text.isEmpty()) {
            return ZoneOffset.UTC;
        }
        try {
            return ZoneId.of(text);
        } catch (final DateTimeException e) {
            throw new IllegalArgumentException(where + ": The zone '" + text + "' is not a time zone", e);
        }
    }

    // The cells of a row, split at each `|` that isn't escaped.
    private static List<String> cells(final String row) {
        final List<String> cells = new ArrayList<>();
        final StringBuilder cell = new StringBuilder();
        // The row starts with a `|`, and may end with one.
        for (int i = 1; i < row.length(); i++) {
            final char c = row.charAt(i);
            if (c == '\\' && i + 1 < row.length() && row.charAt(i + 1) == '|') {
                cell.append('|');
                i++;
            } else if (c == '|') {
                cells.add(value(cell.toString()));
                cell.setLength(0);
            } else {
                cell.append(c);
            }
        }
        if (!cell.isEmpty()) {
            cells.add(value(cell.toString()));
        }
        return cells;
    }

    private static String value(final String cell) {
        final String value = cell.strip();
        if (value.length() >= 4
            && value.startsWith("``")
            && value.endsWith("``")
            && value.indexOf("``", 2) == value.length() - 2) {
            return value.substring(2, value.length() - 2).strip();
        }
        if (value.length() >= 2
            && value.startsWith("`")
            && value.endsWith("`")
            && value.indexOf('`', 1) == value.length() - 1) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }


    // --------------------------------------------------------------------------------


    /// A row of a table of cases.
    ///
    /// @param where    The file and line of the row.
    /// @param heading  The heading that the table is under, or empty if there is none.
    /// @param stage    The stage from which the case holds, which is one more than [CaseTable#LAST_STAGE] for a case of
    ///                 the follow-up issue.
    /// @param followUp True if the rule of the case is left to the follow-up issue, so that the case is never run.
    /// @param zone     The time zone that the case is worked out in, which is UTC unless the table has a column of
    ///                 zones and the case names one.
    /// @param cells    The value of each column.
    public record Case(String where,
                       String heading,
                       int stage,
                       boolean followUp,
                       ZoneId zone,
                       Map<String, String> cells) {

        /// Gets the value of a column.
        ///
        /// @param column The name of the column.
        /// @return The value.
        /// @throws IllegalArgumentException If the table has no such column.
        public String get(final String column) {
            final String value = cells.get(column);
            if (value == null) {
                throw new IllegalArgumentException(where + ": No column '" + column + "'");
            }
            return value;
        }

        /// Says whether the case is to be run: whether its stage is built, or every case is to be run. A case of
        /// the follow-up issue is never run.
        ///
        /// @return True if the case is to be run.
        public boolean isDue() {
            return !followUp && (stage <= CURRENT_STAGE || Boolean.getBoolean(RUN_ALL_PROPERTY));
        }

        /// Checks that the table of the case has no column of zones, for a runner that works every case out in UTC,
        /// so that a zone is never given to a case and passed over.
        ///
        /// @throws IllegalArgumentException If the table has a column of zones.
        public void requireNoZone() {
            if (cells.containsKey(ZONE)) {
                throw new IllegalArgumentException(where + ": The cases of this table are run in UTC, so it can't "
                                                   + "have a column '" + ZONE + "'");
            }
        }

        /// Says why the case is not run, for the message of a test that is skipped.
        ///
        /// @return The stage from which the case holds, or that it is left to the follow-up issue.
        public String due() {
            return followUp
                    ? "Left to the follow-up issue"
                    : "Holds from stage " + stage;
        }

        /// Gets the name of the case in a run of tests: its heading and the value of its first column.
        ///
        /// @return The name.
        public String name() {
            final String first = cells.values().iterator().next();
            return heading.isEmpty()
                    ? first
                    : heading + ": " + first;
        }
    }
}
