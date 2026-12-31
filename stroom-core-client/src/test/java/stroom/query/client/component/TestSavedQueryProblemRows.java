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

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

class TestSavedQueryProblemRows {

    private static final DocRef DASHBOARD = new DocRef("Dashboard", "dash-1", "Login failures");
    private static final DocRef QUERY = new DocRef("Query", "query-1", "Hourly counts");
    private static final SavedQueryProblem FIX = new SavedQueryProblem(Kind.FIX, DASHBOARD, "component 'Query'",
            "'startOfDay()' becomes startOfDay()");
    private static final SavedQueryProblem ERROR = new SavedQueryProblem(Kind.ERROR, QUERY, null,
            "'1M' is a period of months");
    private static final SavedQueryProblem WARNING = new SavedQueryProblem(Kind.WARNING, DASHBOARD,
            "component 'Table', selection filter", "The term of 'Size' may mean something else");
    private static final SavedQueryProblem OF_PROVIDER = new SavedQueryProblem(Kind.ERROR, null,
            "DashboardContentProvider", "Couldn't all be read");
    private static final List<SavedQueryProblem> ROWS = List.of(FIX, ERROR, WARNING, OF_PROVIDER);
    private static final Function<Long, String> TIME = ms -> "T" + ms;

    /// No filter, or a blank one, keeps every row, and no rows give none.
    @Test
    void testNoFilter() {
        assertThat(SavedQueryProblemRows.filter(ROWS, null)).isEqualTo(ROWS);
        assertThat(SavedQueryProblemRows.filter(ROWS, "  ")).isEqualTo(ROWS);
        assertThat(SavedQueryProblemRows.filter(null, "x")).isEmpty();
    }

    /// Plain words match any column, ignoring case, and every word must match.
    @Test
    void testPlainWords() {
        assertThat(SavedQueryProblemRows.filter(ROWS, "LOGIN")).containsExactly(FIX, WARNING);
        assertThat(SavedQueryProblemRows.filter(ROWS, "login size")).containsExactly(WARNING);
        assertThat(SavedQueryProblemRows.filter(ROWS, "months")).containsExactly(ERROR);
        assertThat(SavedQueryProblemRows.filter(ROWS, "nothing-matches")).isEmpty();
    }

    /// A word naming a column matches only that column, and a row with nothing there doesn't match.
    @Test
    void testColumnWords() {
        assertThat(SavedQueryProblemRows.filter(ROWS, "kind:error")).containsExactly(ERROR, OF_PROVIDER);
        assertThat(SavedQueryProblemRows.filter(ROWS, "kind:error type:query")).containsExactly(ERROR);
        assertThat(SavedQueryProblemRows.filter(ROWS, "kind:can")).containsExactly(FIX);
        assertThat(SavedQueryProblemRows.filter(ROWS, "document:hourly")).containsExactly(ERROR);
        assertThat(SavedQueryProblemRows.filter(ROWS, "part:selection")).containsExactly(WARNING);
        assertThat(SavedQueryProblemRows.filter(ROWS, "type:dashboard problem:day")).containsExactly(FIX);
        // Dashboard is a type, not a document's name.
        assertThat(SavedQueryProblemRows.filter(ROWS, "document:dashboard")).isEmpty();
    }

    /// A word whose column isn't one of the screen's is matched as plain text, so a colon in a query can be found.
    @Test
    void testUnknownColumnIsPlainText() {
        final SavedQueryProblem withColon = new SavedQueryProblem(Kind.ERROR, QUERY, null, "at 10:30 it fails");

        assertThat(SavedQueryProblemRows.filter(List.of(withColon, ERROR), "10:30")).containsExactly(withColon);
    }

    /// Nothing is said before a check, a check says when, by whom, how long and what it found, and one that
    /// couldn't read every part says so.
    @Test
    void testStatusOfCheck() {
        assertThat(SavedQueryProblemRows.status(SavedQueryProblems.notChecked(), TIME)).isNull();

        final SavedQueryProblems checked = new SavedQueryProblems(ROWS, 5_000L, "admin", 2_000L, true, null,
                null, null, null);
        assertThat(SavedQueryProblemRows.status(checked, TIME))
                .startsWith("Last checked T5000 by admin, in ")
                .endsWith(": 1 can be fixed, 2 errors and 1 warning");

        final SavedQueryProblems incomplete = new SavedQueryProblems(List.of(), 5_000L, null, null, false, null,
                null, null, null);
        assertThat(SavedQueryProblemRows.status(incomplete, TIME))
                .isEqualTo("Last checked T5000: 0 can be fixed, 0 errors and 0 warnings. Some parts couldn't be "
                           + "read, so more may be found once they can be");
    }

    /// While something runs, the status says what it is doing, who started it and when, but not how far it has
    /// got, which is given apart, as the status is announced each time it changes.
    @Test
    void testStatusWhileRunning() {
        final SavedQueryProblems running = SavedQueryProblems.notChecked()
                .withRunning("admin", 7_000L, "Checking: Reading Query 'A', 3 parts read so far");

        assertThat(SavedQueryProblemRows.status(running, TIME)).isEqualTo("Checking (started by admin at T7000)");
        assertThat(SavedQueryProblemRows.progress(running)).isEqualTo("Reading Query 'A', 3 parts read so far");
        assertThat(SavedQueryProblemRows.progress(running.withRunning("admin", 7_000L, "Checking"))).isNull();
        assertThat(SavedQueryProblemRows.progress(SavedQueryProblems.notChecked())).isNull();
    }

    /// A result with rows but no time of a whole check says so, rather than showing no time.
    @Test
    void testStatusWithoutCheckTime() {
        final SavedQueryProblems partial = new SavedQueryProblems(List.of(ERROR), null, null, null, true, null,
                null, null, null);

        assertThat(SavedQueryProblemRows.status(partial, TIME))
                .isEqualTo("Not checked in full yet: 0 can be fixed, 1 error and 0 warnings");
    }

    /// Fix counts every fix of the documents it is given, chosen or not, as they are all made.
    @Test
    void testFixesIn() {
        final SavedQueryProblem anotherFix = new SavedQueryProblem(Kind.FIX, DASHBOARD, "other", "'x' becomes x");

        assertThat(SavedQueryProblemRows.fixesIn(List.of(ERROR, FIX, anotherFix, WARNING), List.of(DASHBOARD)))
                .containsExactly(FIX, anotherFix);
        assertThat(SavedQueryProblemRows.fixesIn(null, List.of(DASHBOARD))).isEmpty();
    }

    /// Fix makes the fixes of the documents of the rows that can be fixed, each once, and of no other row.
    @Test
    void testDocsToFix() {
        final SavedQueryProblem anotherFix = new SavedQueryProblem(Kind.FIX, DASHBOARD, "other", "'x' becomes x");

        assertThat(SavedQueryProblemRows.docsToFix(List.of(ERROR, FIX, anotherFix, WARNING)))
                .containsExactly(DASHBOARD);
        assertThat(SavedQueryProblemRows.docsToFix(List.of(ERROR, WARNING))).isEmpty();
        assertThat(SavedQueryProblemRows.docsToFix(null)).isEmpty();
    }

    /// A row's key is the same however often it is fetched, and differs between rows.
    @Test
    void testKey() {
        final SavedQueryProblem again = new SavedQueryProblem(Kind.FIX, DASHBOARD, "component 'Query'",
                "'startOfDay()' becomes startOfDay()");

        assertThat(SavedQueryProblemRows.key(again)).isEqualTo(SavedQueryProblemRows.key(FIX));
        assertThat(SavedQueryProblemRows.key(WARNING)).isNotEqualTo(SavedQueryProblemRows.key(FIX));
        assertThat(SavedQueryProblemRows.key(OF_PROVIDER)).isNotNull();
    }
}
