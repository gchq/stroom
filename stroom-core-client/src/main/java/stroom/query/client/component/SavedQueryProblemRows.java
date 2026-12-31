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

package stroom.query.client.component;

import stroom.docref.DocRef;
import stroom.query.shared.SavedQueryProblem;
import stroom.query.shared.SavedQueryProblem.Kind;
import stroom.query.shared.SavedQueryProblems;
import stroom.util.shared.ModelStringUtil;
import stroom.util.shared.NullSafe;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

/// What the Saved Query Problems screen shows of a result, worked out without a browser: which rows a quick filter
/// keeps, what the status line says, and what Fix would change.
public final class SavedQueryProblemRows {

    /// The words the list shows when nothing has been checked.
    public static final String NOT_CHECKED = "Not checked yet: Check looks at every saved query";
    /// The words the list shows when a check found nothing.
    public static final String NO_PROBLEMS = "No problems found";
    /// The words the list shows while the first check runs.
    public static final String FIRST_CHECK_RUNNING = "Nothing to show until the check ends";

    // What the server puts between what a check or fix is doing and how far it has got.
    private static final String PROGRESS_SEPARATOR = ": ";

    // The columns a filter's word can name, as `column:text`.
    private static final List<String> COLUMNS = List.of("kind", "type", "document", "part", "problem");

    private SavedQueryProblemRows() {
        // Static methods only.
    }

    /// Keeps the rows that every word of a filter matches. A word matches a row if the row's kind, type, document,
    /// part or problem contains it, ignoring case; a word written `column:text` (`kind`, `type`, `document`, `part`
    /// or `problem`) must be in that column. A word of a column that isn't one of those is matched as plain text.
    ///
    /// @param problems The rows, or null for none.
    /// @param filter   The filter, or null or blank for none.
    /// @return The rows kept, in their order.
    public static List<SavedQueryProblem> filter(final List<SavedQueryProblem> problems, final String filter) {
        final List<SavedQueryProblem> kept = new ArrayList<>();
        if (problems == null) {
            return kept;
        }
        final String[] words = NullSafe.isBlankString(filter)
                ? new String[0]
                : filter.trim().toLowerCase(Locale.ROOT).split("\\s+");
        for (final SavedQueryProblem problem : problems) {
            if (matchesAll(problem, words)) {
                kept.add(problem);
            }
        }
        return kept;
    }

    /// Says what the screen has to show of what is running, or of the last check. Of what is running, it says only
    /// what is being done and who started it, so that it doesn't change while it runs, as it is announced when it
    /// changes; how far it has got is given by [#progress].
    ///
    /// @param problems   The result.
    /// @param formatTime Formats a time as the user prefers.
    /// @return The status, or null if nothing has been checked and nothing is running.
    public static String status(final SavedQueryProblems problems, final Function<Long, String> formatTime) {
        if (problems.isRunning()) {
            final String info = problems.getRunningInfo();
            final String doing = info == null || info.isEmpty()
                    ? "Working"
                    : info.contains(PROGRESS_SEPARATOR)
                            ? info.substring(0, info.indexOf(PROGRESS_SEPARATOR))
                            : info;
            return doing + " (started by " + NullSafe.getOrElse(problems.getRunningBy(), by -> by, "someone")
                   + (problems.getRunningSinceMs() == null
                    ? ""
                    : " at " + formatTime.apply(problems.getRunningSinceMs()))
                   + ")";
        }
        if (problems.getProblems() == null) {
            return null;
        }
        final StringBuilder sb = new StringBuilder();
        if (problems.getCheckedTimeMs() == null) {
            sb.append("Not checked in full yet");
        } else {
            sb.append("Last checked ").append(formatTime.apply(problems.getCheckedTimeMs()));
        }
        if (problems.getCheckedBy() != null) {
            sb.append(" by ").append(problems.getCheckedBy());
        }
        if (problems.getDurationMs() != null) {
            sb.append(", in ").append(ModelStringUtil.formatDurationString(problems.getDurationMs()));
        }
        sb.append(": ")
                .append(count(problems.getProblems(), Kind.FIX)).append(" can be fixed, ")
                .append(plural(count(problems.getProblems(), Kind.ERROR), "error")).append(" and ")
                .append(plural(count(problems.getProblems(), Kind.WARNING), "warning"));
        if (!problems.isComplete()) {
            sb.append(". Some parts couldn't be read, so more may be found once they can be");
        }
        return sb.toString();
    }

    /// Says how far what is running has got, which changes as it runs.
    ///
    /// @param problems The result.
    /// @return How far it has got, or null if nothing is running or it hasn't said.
    public static String progress(final SavedQueryProblems problems) {
        final String info = problems.getRunningInfo();
        if (!problems.isRunning() || info == null || !info.contains(PROGRESS_SEPARATOR)) {
            return null;
        }
        return info.substring(info.indexOf(PROGRESS_SEPARATOR) + PROGRESS_SEPARATOR.length());
    }

    /// Gives the rows that Fix would change if it were given some documents: every row that can be fixed in
    /// them, chosen or not, as all of a document's fixes are made together.
    ///
    /// @param problems Every row, or null for none.
    /// @param docs     The documents to be fixed.
    /// @return The rows that would be changed, in their order.
    public static List<SavedQueryProblem> fixesIn(final List<SavedQueryProblem> problems, final List<DocRef> docs) {
        final List<SavedQueryProblem> fixes = new ArrayList<>();
        NullSafe.forEach(problems, row -> {
            if (row.getKind() == Kind.FIX && row.getDocRef() != null && docs.contains(row.getDocRef())) {
                fixes.add(row);
            }
        });
        return fixes;
    }

    /// Gives a count with its noun, made plural unless the count is one.
    ///
    /// @param count The count.
    /// @param noun  The noun, for one.
    /// @return The words, e.g. `2 errors`.
    public static String plural(final int count, final String noun) {
        return count + " " + noun + (count == 1
                ? ""
                : "s");
    }

    /// Gives the documents whose fixes Fix would make: those of the rows that can be fixed.
    ///
    /// @param rows The rows chosen.
    /// @return The documents, in the order of their first row.
    public static List<DocRef> docsToFix(final List<SavedQueryProblem> rows) {
        final Set<DocRef> docs = new LinkedHashSet<>();
        NullSafe.forEach(rows, row -> {
            if (row.getKind() == Kind.FIX && row.getDocRef() != null) {
                docs.add(row.getDocRef());
            }
        });
        return new ArrayList<>(docs);
    }

    /// Counts the rows of a kind.
    ///
    /// @param rows The rows, or null for none.
    /// @param kind The kind.
    /// @return How many there are.
    public static int count(final List<SavedQueryProblem> rows, final Kind kind) {
        int count = 0;
        if (rows != null) {
            for (final SavedQueryProblem row : rows) {
                if (row.getKind() == kind) {
                    count++;
                }
            }
        }
        return count;
    }

    /// Gives a key that is the same for a row however often it is fetched, so the selection follows it.
    ///
    /// @param row The row.
    /// @return Its key.
    public static String key(final SavedQueryProblem row) {
        return row.getKind() + "|" + NullSafe.get(row.getDocRef(), DocRef::getUuid) + "|" + row.getPart() + "|"
               + row.getMessage();
    }

    private static boolean matchesAll(final SavedQueryProblem problem, final String[] words) {
        for (final String word : words) {
            if (!matches(problem, word)) {
                return false;
            }
        }
        return true;
    }

    private static boolean matches(final SavedQueryProblem problem, final String word) {
        final int colon = word.indexOf(':');
        if (colon > 0) {
            final String column = word.substring(0, colon);
            final String text = word.substring(colon + 1);
            final String value = column(problem, column);
            if (value != null) {
                return value.contains(text);
            }
        }
        for (final String column : COLUMNS) {
            if (column(problem, column).contains(word)) {
                return true;
            }
        }
        return false;
    }

    // The text of a column, in lower case, or null if there is no such column.
    private static String column(final SavedQueryProblem problem, final String column) {
        if (!COLUMNS.contains(column)) {
            return null;
        }
        final String value = switch (column) {
            case "kind" -> problem.getKind().getDisplayValue();
            case "type" -> NullSafe.get(problem.getDocRef(), DocRef::getType);
            case "document" -> NullSafe.get(problem.getDocRef(), DocRef::getName);
            case "part" -> problem.getPart();
            default -> problem.getMessage();
        };
        return value == null
                ? ""
                : value.toLowerCase(Locale.ROOT);
    }
}
