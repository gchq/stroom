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

import stroom.query.language.cases.CaseTable.Case;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

class TestCaseTable {

    @Test
    void readsTheRowsOfEachTableUnderTheirHeading() throws IOException {
        final List<Case> cases = read("""
                # Cases

                Text that isn't a table.

                | Expression | Gives | Stage |
                | --- | --- | --- |
                | `1 + 2` | `3` | 3 |
                | `'a'` | a | 0 |

                ## Text

                | Expression | Gives | Stage |
                | --- | --- | --- |
                |`'b'`|b|9|
                """);

        assertThat(cases)
                .extracting(Case::heading, Case::stage, Case::cells, Case::where)
                .containsExactly(
                        tuple("Cases", 3, Map.of("Expression", "1 + 2", "Gives", "3", "Stage", "3"), "test.md:7"),
                        tuple("Cases", 0, Map.of("Expression", "'a'", "Gives", "a", "Stage", "0"), "test.md:8"),
                        tuple("Text", 9, Map.of("Expression", "'b'", "Gives", "b", "Stage", "9"), "test.md:14"));
        assertThat(cases.getFirst().name()).isEqualTo("Cases: 1 + 2");
        assertThat(cases.getFirst().get("Gives")).isEqualTo("3");
        // In the order of the table.
        assertThat(cases.getFirst().cells().keySet()).containsExactly("Expression", "Gives", "Stage");
    }

    @Test
    void cells() throws IOException {
        final List<Case> cases = read("""
                | Expression | Gives | Stage
                | --- | --- | --- |
                | `a \\| b` | | 0 |
                | `` `x` `` | `a` `b` | 0
                | a ` b | ` | 0 |
                """);

        assertThat(cases)
                .extracting(c -> c.get("Expression"), c -> c.get("Gives"))
                .containsExactly(
                        // A | in a cell, and an empty cell.
                        tuple("a | b", ""),
                        // Code that has a backtick, and cells that aren't all code.
                        tuple("`x`", "`a` `b`"),
                        tuple("a ` b", "`"));
    }

    // Two pieces of code with text between them are not one.
    @Test
    void cellOfCodeAndText() throws IOException {
        final Case c = read("| Expression | Stage |\n| :--- | ---: |\n| ``a`` or ``b`` | 0 |\n").getFirst();
        assertThat(c.get("Expression")).isEqualTo("``a`` or ``b``");
    }

    @Test
    void blockOfCodeIsNotATable() throws IOException {
        assertThat(read("""
                ```
                | a | b |
                | x |
                ```
                | Expression | Stage |
                | --- | --- |
                | a | 0 |
                """))
                .extracting(Case::where)
                .containsExactly("test.md:7");
    }

    // Or its first case would be taken for it.
    @Test
    void tableWithNoSeparator() {
        assertThatThrownBy(() -> read("| Expression | Stage |\n| a | 0 |\n| b | 0 |\n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("test.md:2: The heading of a table needs a row of `---` under it");
    }

    @Test
    void caseWithNoHeading() throws IOException {
        final Case c = read("""
                | Typed | Stage |
                | --- | --- |
                | x | 0 |
                """).getFirst();
        assertThat(c.heading()).isEmpty();
        assertThat(c.name()).isEqualTo("x");
    }

    @Test
    void readsAFileOfThisPackage() {
        assertThat(CaseTable.read("expressions.md")).isNotEmpty();
        assertThatThrownBy(() -> CaseTable.read("missing.md"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("No file of cases 'missing.md'");
    }

    @Test
    void tableWithNoStage() {
        assertThatThrownBy(() -> read("""
                Text

                | Expression | Gives |
                | --- | --- |
                """))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("test.md:3: A table of cases needs a column 'Stage'");
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "26", "two", "", "Follow-up"})
    void stageThatIsNotOne(final String stage) {
        assertThatThrownBy(() -> read("| Expression | Stage |\n| --- | --- |\n| a | " + stage + " |\n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("test.md:3: The stage");
    }

    @Test
    void rowWithTheWrongNumberOfCells() {
        assertThatThrownBy(() -> read("| Expression | Stage |\n| --- | --- |\n| a | b | 0 |\n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("test.md:3: 3 cells where the table has 2 columns");
    }

    @Test
    void columnThatTheTableDoesNotHave() throws IOException {
        final Case c = read("| Expression | Stage |\n| --- | --- |\n| a | 0 |\n").getFirst();
        assertThatThrownBy(() -> c.get("Gives"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("test.md:3: No column 'Gives'");
    }

    @Test
    void casesOfLaterStagesAreOnlyRunWhenAllAre() throws IOException {
        final List<Case> cases = read("| Expression | Stage |\n| --- | --- |\n| a | 0 |\n| b | "
                                      + CaseTable.CURRENT_STAGE + " |\n| c | " + CaseTable.LAST_STAGE + " |\n");
        final String before = System.getProperty(CaseTable.RUN_ALL_PROPERTY);
        try {
            System.clearProperty(CaseTable.RUN_ALL_PROPERTY);
            assertThat(cases)
                    .extracting(Case::isDue)
                    .containsExactly(true, true, CaseTable.CURRENT_STAGE == CaseTable.LAST_STAGE);
            assertThat(cases.getLast().due()).isEqualTo("Holds from stage " + CaseTable.LAST_STAGE);
            System.setProperty(CaseTable.RUN_ALL_PROPERTY, "true");
            assertThat(cases).extracting(Case::isDue).containsExactly(true, true, true);
        } finally {
            if (before == null) {
                System.clearProperty(CaseTable.RUN_ALL_PROPERTY);
            } else {
                System.setProperty(CaseTable.RUN_ALL_PROPERTY, before);
            }
        }
    }

    // No stage of this plan builds the rule of such a case, so running every case doesn't run it.
    @Test
    void caseOfTheFollowUpIssueIsNeverRun() throws IOException {
        final Case c = read("| Expression | Stage |\n| --- | --- |\n| a | follow-up |\n").getFirst();
        final String before = System.getProperty(CaseTable.RUN_ALL_PROPERTY);
        try {
            System.clearProperty(CaseTable.RUN_ALL_PROPERTY);
            assertThat(c.followUp()).isTrue();
            assertThat(c.stage()).isGreaterThan(CaseTable.LAST_STAGE);
            assertThat(c.isDue()).isFalse();
            assertThat(c.due()).isEqualTo("Left to the follow-up issue");
            System.setProperty(CaseTable.RUN_ALL_PROPERTY, "true");
            assertThat(c.isDue()).isFalse();
        } finally {
            if (before == null) {
                System.clearProperty(CaseTable.RUN_ALL_PROPERTY);
            } else {
                System.setProperty(CaseTable.RUN_ALL_PROPERTY, before);
            }
        }
    }

    @Test
    void caseOfAStageIsNotOfTheFollowUpIssue() throws IOException {
        final Case c = read("| Expression | Stage |\n| --- | --- |\n| a | 25 |\n").getFirst();
        assertThat(c.followUp()).isFalse();
        assertThat(c.stage()).isEqualTo(25);
    }

    @Test
    void zoneOfACase() throws IOException {
        final List<Case> cases = read("""
                | Expression | Zone | Stage |
                | --- | --- | --- |
                | a | Europe/London | 0 |
                | b | | 0 |
                | c | `+05:30` | 0 |
                """);
        assertThat(cases)
                .extracting(Case::zone)
                .containsExactly(ZoneId.of("Europe/London"), ZoneOffset.UTC, ZoneOffset.ofHoursMinutes(5, 30));
    }

    @Test
    void tableWithNoZoneIsInUtc() throws IOException {
        final Case c = read("| Expression | Stage |\n| --- | --- |\n| a | 0 |\n").getFirst();
        assertThat(c.zone()).isEqualTo(ZoneOffset.UTC);
    }

    // A runner that works every case out in UTC refuses a table that gives zones, and doesn't pass over them.
    @Test
    void runnerThatTakesNoZoneRefusesATableOfZones() throws IOException {
        final Case withZones = read("| Expression | Zone | Stage |\n| --- | --- | --- |\n| a | | 0 |\n").getFirst();
        assertThatThrownBy(withZones::requireNoZone)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("test.md:3: The cases of this table are run in UTC, so it can't have a column 'Zone'");
        read("| Expression | Stage |\n| --- | --- |\n| a | 0 |\n").getFirst().requireNoZone();
    }

    @Test
    void zoneThatIsNotOne() {
        assertThatThrownBy(() -> read("| Expression | Zone | Stage |\n| --- | --- | --- |\n| a | Mars/Base | 0 |\n"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("test.md:3: The zone 'Mars/Base' is not a time zone");
    }

    // Each new table is read, so that a row that is not well made is found before its stage is built.
    @ParameterizedTest
    @ValueSource(strings = {"windows.md", "patterns.md", "upgrade.md"})
    void tablesOfLaterStagesAreWellMade(final String fileName) {
        assertThat(CaseTable.read(fileName))
                .isNotEmpty()
                .allSatisfy(c -> assertThat(c.stage()).as(c.where()).isGreaterThan(11));
    }

    private static List<Case> read(final String text) throws IOException {
        return CaseTable.read("test.md", new BufferedReader(new StringReader(text)));
    }
}
