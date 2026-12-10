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

package stroom.ai.impl.workspace;

import stroom.util.shared.NullSafe;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;

import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/// The findings convention: a skill's indicators, one row each, in a file named `skill-findings.csv` with exactly the
/// columns [#COLUMNS] (in any order). Findings are indicators for an analyst to weigh, never conclusions about a
/// person, so the columns hold no verdict or score. `write_file` and `table` (its `out`) refuse a `skill-findings.csv`
/// that doesn't keep to it, and `check_skill` checks a skill whose output names it writes these columns.
public final class Findings {

    /// The file's name, wherever it is in the workspace.
    public static final String FILE_NAME = "skill-findings.csv";
    /// The column of a finding's indicator, e.g. `staging_chain`.
    public static final String INDICATOR = "indicator";
    /// The column of the events a finding rests on: `StreamId:EventId`, `;`-separated, or for a finding of an absence
    /// a timeline's folder ([#TIMELINE]); never empty.
    public static final String EVIDENCE = "evidence";
    /// The prefix of a timeline cited as evidence, for a finding of an absence (no event to cite), e.g.
    /// `timeline:/outputs/timelines/akhan`.
    public static final String TIMELINE = "timeline:";
    /// The column of a finding's confidence.
    public static final String CONFIDENCE = "confidence";
    /// The column saying why, in one line.
    public static final String WHY = "why";
    /// The columns, in the order a finding is read.
    public static final List<String> COLUMNS = List.of(INDICATOR, "person", "time", "end", "source", EVIDENCE, WHY,
            CONFIDENCE, "skill");
    /// The confidences a finding may have.
    public static final List<String> CONFIDENCES = List.of("high", "medium", "low");
    /// The most events a finding's evidence lists.
    public static final int MAX_EVIDENCE = 50;

    // One event, as the evidence lists it.
    private static final Pattern EVENT = Pattern.compile("\\d+:\\d+");
    // How a row with no evidence is told to cite it.
    private static final String HOW_TO_CITE = "cite at least one event as StreamId:EventId (from the table's StreamId "
                                              + "and EventId columns, e.g. joining(concat(${StreamId}, ':', "
                                              + "${EventId}), ';', 50)), or for a finding of an absence the "
                                              + "timeline it rests on as " + TIMELINE + "<folder> (e.g. " + TIMELINE
                                              + "/outputs/timelines/akhan)";
    // The most problems with rows said, so a long file's refusal stays short.
    private static final int PROBLEMS_SAID = 5;

    private Findings() {
        // Static only.
    }

    /// @param path A workspace file's path.
    /// @return True if it is a findings file: its name is [#FILE_NAME], ignoring case.
    public static boolean isFindings(final WorkspacePath path) {
        return path != null && path.isFile() && FILE_NAME.equalsIgnoreCase(path.segments().getLast());
    }

    /// @param path A path as a call gives it, e.g. `/outputs/run/skill-findings.csv`.
    /// @return True if it names a findings file.
    public static boolean isFindings(final String path) {
        final String name = NullSafe.string(path).strip();
        final int slash = name.lastIndexOf('/');
        return FILE_NAME.equalsIgnoreCase(name.substring(slash + 1));
    }

    /// @param columns A table's columns.
    /// @return What is wrong with them as findings' columns (missing, or more than the convention has), or empty.
    public static Optional<String> columnProblem(final List<String> columns) {
        final Set<String> given = new LinkedHashSet<>();
        NullSafe.list(columns).forEach(column -> given.add(NullSafe.string(column).strip().toLowerCase(Locale.ROOT)));
        final List<String> missing = COLUMNS.stream().filter(column -> !given.contains(column)).toList();
        final List<String> extra = given.stream().filter(column -> !COLUMNS.contains(column)).toList();
        if (missing.isEmpty() && extra.isEmpty()) {
            return Optional.empty();
        }
        final List<String> said = new ArrayList<>();
        if (!missing.isEmpty()) {
            said.add("it lacks " + String.join(", ", missing));
        }
        if (!extra.isEmpty()) {
            said.add("it has columns the convention hasn't (" + String.join(", ", extra) + "; put what they say in "
                     + WHY + " or " + EVIDENCE + ")");
        }
        return Optional.of(String.join("; ", said));
    }

    /// Checks a findings table: its columns, then each row's confidence, evidence and why.
    ///
    /// @param columns The table's columns.
    /// @param rows    Its rows, a cell per column.
    /// @throws NotKept saying what is wrong and what the convention is.
    public static void check(final List<String> columns, final List<List<String>> rows) {
        final Optional<String> columnProblem = columnProblem(columns);
        if (columnProblem.isPresent()) {
            throw new NotKept(refusal(columnProblem.get()));
        }
        final int evidence = index(columns, EVIDENCE);
        final int confidence = index(columns, CONFIDENCE);
        final int why = index(columns, WHY);
        final int indicator = index(columns, INDICATOR);
        final List<String> problems = new ArrayList<>();
        final List<List<String>> all = NullSafe.list(rows);
        for (int i = 0; i < all.size() && problems.size() < PROBLEMS_SAID; i++) {
            final int row = i + 1;
            rowProblem(all.get(i), indicator, evidence, confidence, why)
                    .ifPresent(problem -> problems.add("row " + row + ": " + problem));
        }
        if (!problems.isEmpty()) {
            throw new NotKept(refusal(String.join("; ", problems)));
        }
    }

    /// Checks CSV text as a findings file holds it.
    ///
    /// @param csv The file's content.
    /// @return The text read, its columns and rows.
    /// @throws NotKept saying what is wrong.
    public static Table checkCsv(final String csv) {
        final List<String> columns = new ArrayList<>();
        final List<List<String>> rows = new ArrayList<>();
        try (final CSVParser parser = CSVParser.parse(new StringReader(NullSafe.string(csv)), CSVFormat.DEFAULT)) {
            for (final CSVRecord record : parser) {
                if (columns.isEmpty()) {
                    record.forEach(columns::add);
                } else {
                    rows.add(record.toList());
                }
            }
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        } catch (final RuntimeException e) {
            throw new NotKept(refusal("it can't be read as CSV (" + e.getMessage() + ")"));
        }
        check(columns, rows);
        return new Table(columns, rows);
    }

    /// @param columns A findings table's columns.
    /// @param rows    Its rows, a cell per column.
    /// @return It as CSV text, as a findings file holds it.
    public static String csv(final List<String> columns, final List<List<String>> rows) {
        final StringBuilder out = new StringBuilder();
        try (final CSVPrinter printer = new CSVPrinter(out, CSVFormat.DEFAULT)) {
            printer.printRecord(NullSafe.list(columns));
            for (final List<String> row : NullSafe.list(rows)) {
                printer.printRecord(row);
            }
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toString();
    }

    /// @param cell A findings row's evidence cell.
    /// @return The events it lists, as `StreamId:EventId`, in order (the timelines it cites left out).
    public static List<String> events(final String cell) {
        return parts(cell).stream().filter(part -> !isTimeline(part)).toList();
    }

    /// @param cell A findings row's evidence cell.
    /// @return The timelines' folders it cites ([#TIMELINE]), each ending in `/`, in order.
    public static List<String> timelines(final String cell) {
        return parts(cell).stream()
                .filter(Findings::isTimeline)
                .map(part -> part.substring(TIMELINE.length()).strip())
                .map(folder -> folder.endsWith("/")
                        ? folder
                        : folder + "/")
                .toList();
    }

    // The cell's parts, `;`-separated, blanks left out.
    private static List<String> parts(final String cell) {
        final List<String> parts = new ArrayList<>();
        for (final String part : NullSafe.string(cell).split(";")) {
            final String one = part.strip();
            if (!one.isEmpty()) {
                parts.add(one);
            }
        }
        return parts;
    }

    private static boolean isTimeline(final String part) {
        return part.regionMatches(true, 0, TIMELINE, 0, TIMELINE.length());
    }

    // What is wrong with one row, or empty.
    private static Optional<String> rowProblem(final List<String> row,
                                               final int indicator,
                                               final int evidence,
                                               final int confidence,
                                               final int why) {
        if (NullSafe.string(cell(row, indicator)).isBlank()) {
            return Optional.of("no " + INDICATOR);
        }
        final String given = NullSafe.string(cell(row, confidence)).strip().toLowerCase(Locale.ROOT);
        if (!CONFIDENCES.contains(given)) {
            return Optional.of(CONFIDENCE + " '" + given + "' isn't one of " + String.join(", ", CONFIDENCES));
        }
        final List<String> parts = parts(cell(row, evidence));
        if (parts.isEmpty()) {
            return Optional.of("no " + EVIDENCE + ": " + HOW_TO_CITE);
        }
        if (parts.size() > MAX_EVIDENCE) {
            return Optional.of(parts.size() + " events in " + EVIDENCE + ", more than " + MAX_EVIDENCE);
        }
        final Optional<String> notEvent = parts.stream()
                .filter(part -> isTimeline(part)
                        ? !part.substring(TIMELINE.length()).strip().startsWith("/")
                        : !EVENT.matcher(part).matches())
                .findFirst();
        if (notEvent.isPresent()) {
            return Optional.of(EVIDENCE + " '" + notEvent.get() + "' isn't StreamId:EventId or " + TIMELINE
                               + "<folder>");
        }
        if (NullSafe.string(cell(row, why)).contains("\n")) {
            return Optional.of(WHY + " runs to more than one line");
        }
        return Optional.empty();
    }

    private static String cell(final List<String> row, final int index) {
        return index < 0 || index >= NullSafe.list(row).size()
                ? null
                : row.get(index);
    }

    private static int index(final List<String> columns, final String column) {
        for (int i = 0; i < columns.size(); i++) {
            if (column.equalsIgnoreCase(NullSafe.string(columns.get(i)).strip())) {
                return i;
            }
        }
        return -1;
    }

    private static String refusal(final String problem) {
        return "Not written: a " + FILE_NAME + " keeps to the findings convention, and " + problem + ". Its columns "
               + "are " + String.join(", ", COLUMNS) + " (a row an indicator; " + EVIDENCE + " as StreamId:EventId, "
               + "';'-separated, at most " + MAX_EVIDENCE + ", never empty (" + TIMELINE + "<folder> for an "
               + "absence); " + WHY + " one line; " + CONFIDENCE + " "
               + String.join(", ", CONFIDENCES) + "). Findings are indicators for an analyst to weigh, never "
               + "conclusions, so there is no verdict or score.";
    }


    // --------------------------------------------------------------------------------


    /// A findings table read from CSV text.
    ///
    /// @param columns Its columns.
    /// @param rows    Its rows, a cell per column.
    public record Table(List<String> columns, List<List<String>> rows) {

        /// Copies the lists.
        public Table {
            columns = List.copyOf(columns);
            rows = List.copyOf(rows);
        }
    }


    // --------------------------------------------------------------------------------


    /// A findings table that doesn't keep to the convention: refused, never written, and never taken for a query
    /// that failed.
    public static final class NotKept extends WorkspaceException {

        /// @param message What is wrong, and what the convention is.
        public NotKept(final String message) {
            super(message);
        }
    }
}
