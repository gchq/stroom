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

package stroom.ai.impl.tools.workspace;

import stroom.ai.api.TableSummariser;
import stroom.ai.impl.FakeTabWorkspace;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCalls;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolRunContext;
import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.ai.impl.tools.time.UserTimeZones;
import stroom.ai.impl.workspace.TableEngine;
import stroom.ai.impl.workspace.TableEngine.Order;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.impl.workspace.WorkspacePath;

import dev.langchain4j.model.chat.ChatModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestTableTool {

    private static final int CHAT = 1;
    private static final String TABLE = "/outputs/logons.csv";

    @TempDir
    Path tempDir;

    private FakeTabWorkspace files;
    private TableTool tool;

    @BeforeEach
    void setUp() {
        files = new FakeTabWorkspace(tempDir);
        files.workspace().writeTabFile(CHAT, WorkspacePath.parse(TABLE),
                "user,n\nalice,3\nbob,1\nalice,5\ncarol,2\n", null);
        tool = new TableTool(files.workspace(), new ColumnSummariser(Mockito.mock(TableSummariser.class),
                () -> null));
    }

    @Test
    void aQueryWithExpressionsSaysTheZoneItsDatesAreIn() {
        final TableEngine.Query plain = TableTool.query(Map.of(), List::of);
        final TableEngine.Query computed = TableTool.query(Map.of("eval", List.of(
                Map.of("as", "h", "expression", "formatDate(${t}, 'HH')"))), List::of);
        final ToolTimeZone canberra = new ToolTimeZone(ZoneId.of("Australia/Canberra"),
                ToolTimeZone.Source.BROWSER, null);

        assertThat(TableTool.zoneNote(plain, canberra)).isEmpty();
        assertThat(TableTool.zoneNote(computed, canberra))
                .startsWith(" Its expressions' dates are in Australia/Canberra (+1");
        assertThat(TableTool.zoneNote(computed, new ToolTimeZone(ZoneOffset.UTC,
                ToolTimeZone.Source.FALLBACK, UserTimeZones.DEVICE_NOT_KNOWN)))
                .isEqualTo(" Its expressions' dates are in UTC. " + UserTimeZones.DEVICE_NOT_KNOWN);
    }

    /// A timeline's first and last times, read with table, must not be reported in UTC to a user in
    /// Australia/Sydney. The result shows each instant in UTC in the call's zone (the user's by default), the min and
    /// max of them too, the zone said once; the file keeps them as written.
    @Test
    void instantsInUtcAreShownInTheCallsZoneAndTheFileKeepsThemAsWritten() {
        files.workspace().writeTabFile(CHAT, WorkspacePath.parse("/outputs/themes.csv"), """
                theme,start,day,local
                a1,2026-09-30T23:45:00Z,2026-10-01,2026-10-01T09:45:00+10:00
                a1,2026-10-30T06:42:58Z,2026-10-30,2026-10-30T17:42:58+11:00
                a2,2026-10-01T06:24Z,2026-10-01,
                """, null);

        final String rows = run("{\"path\":\"/outputs/themes.csv\",\"time_zone\":\"Australia/Sydney\"}");
        assertThat(rows).contains("| a1 | 2026-10-01T09:45:00+10:00 | 2026-10-01 | 2026-10-01T09:45:00+10:00 |",
                        "| a1 | 2026-10-30T17:42:58+11:00 | 2026-10-30 | 2026-10-30T17:42:58+11:00 |",
                        "| a2 | 2026-10-01T16:24:00+10:00 | 2026-10-01 |  |")
                .containsOnlyOnce("Times (UTC in the file) are shown in Australia/Sydney (+10:00 to +11:00).");

        final String grouped = run("{\"path\":\"/outputs/themes.csv\",\"time_zone\":\"Australia/Sydney\","
                                   + "\"group_by\":[\"theme\"],\"aggregates\":[{\"function\":\"min\",\"column\":"
                                   + "\"start\",\"as\":\"first\"},{\"function\":\"max\",\"column\":\"start\",\"as\":"
                                   + "\"last\"}],\"out\":\"/outputs/first-last.csv\"}");
        assertThat(grouped).contains("| a1 | 2026-10-01T09:45:00+10:00 | 2026-10-30T17:42:58+11:00 |");
        assertThat(files.content("/outputs/first-last.csv").orElseThrow())
                .contains("a1,2026-09-30T23:45:00Z,2026-10-30T06:42:58Z");

        // In UTC, as written, with nothing said of it.
        assertThat(run("{\"path\":\"/outputs/themes.csv\",\"time_zone\":\"UTC\"}"))
                .contains("| a1 | 2026-09-30T23:45:00Z |")
                .doesNotContain("UTC in the file");
    }

    @Test
    void aFileOfAKindThatIsNeverATableIsNotReadAsOne() {
        // A survey's JSON given to table must not be read as CSV and refused for a stray quote on its first line.
        assertThatThrownBy(() -> TableTool.refuseUnlessATable(WorkspacePath.parse("/outputs/delinea_shapes.json")))
                .isInstanceOf(WorkspaceException.class)
                .hasMessage("/outputs/delinea_shapes.json is JSON, not a table: query it with jq. table reads .csv, "
                            + ".tsv and .md tables, and JSON Lines (.jsonl).");
        assertThatCode(() -> TableTool.refuseUnlessATable(WorkspacePath.parse("/outputs/events.jsonl")))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> TableTool.refuseUnlessATable(WorkspacePath.parse("/outputs/raw.xml")))
                .hasMessageContaining("read it with read_file or grep");
        assertThatCode(() -> TableTool.refuseUnlessATable(WorkspacePath.parse("/outputs/rows.csv")))
                .doesNotThrowAnyException();
        assertThatCode(() -> TableTool.refuseUnlessATable(WorkspacePath.parse("/attachments/12")))
                .doesNotThrowAnyException();
        assertThatCode(() -> TableTool.refuseUnlessATable(WorkspacePath.parse("/outputs/v1.2/table")))
                .doesNotThrowAnyException();
    }

    /// Aggregates given as a JSON string, with a stray trailing comma.
    @Test
    void aListGivenAsJsonTextWithATrailingCommaIsRead() {
        final String result = run("{\"path\":\"" + TABLE + "\",\"group_by\":\"[\\\"user\\\"]\","
                                  + "\"aggregates\":\"[{\\\"as\\\": \\\"n\\\", \\\"function\\\": \\\"count\\\"}],\","
                                  + "\"order_by\":\" [{\\\"column\\\": \\\"user\\\"}] \"}");

        assertThat(result)
                .startsWith("4 of 4 rows matched; the result has 3 row(s).")
                .contains("| user | n |")
                .contains("| alice | 2 |");
    }

    @Test
    void aSingleObjectWhereAListIsExpectedIsAListOfIt() {
        final String result = run("{\"path\":\"" + TABLE + "\",\"where\":{\"column\":\"user\",\"op\":\"=\","
                                  + "\"value\":\"alice\"},\"aggregates\":{\"function\":\"sum\",\"column\":\"n\","
                                  + "\"as\":\"total\"}}");

        assertThat(result)
                .startsWith("2 of 4 rows matched")
                .contains("| total |")
                .contains("| 8 |");
    }

    @Test
    void orderByMayBeGivenAsColumnNames() {
        final String result = run("{\"path\":\"" + TABLE + "\",\"order_by\":[\"-n\"],\"limit\":2}");

        assertThat(result).contains("| alice | 5 |\n| alice | 3 |");
        assertThat(run("{\"path\":\"" + TABLE + "\",\"order_by\":\"n\",\"limit\":1}")).contains("| bob | 1 |");
    }

    @Test
    void aColumnNameStartingWithAMinusIsSortedByAsItIs() {
        assertThat(TableTool.order("-n", () -> Set.of("n"))).isEqualTo(new Order("n", true));
        // A column called "-n" is sorted by, smallest first.
        assertThat(TableTool.order("-n", () -> Set.of("-n", "n"))).isEqualTo(new Order("-n", false));
        assertThat(TableTool.order("n", () -> Set.of())).isEqualTo(new Order("n", false));
        assertThat(TableTool.order("-", () -> Set.of())).isEqualTo(new Order("-", false));
    }

    @Test
    void textThatIsntAListOfObjectsIsRefusedSayingWhatWasGiven() {
        assertThat(run("{\"path\":\"" + TABLE + "\",\"aggregates\":\"count of users\"}"))
                .isEqualTo("Error: aggregates was text that isn't a JSON list of objects: 'count of users'.");
        assertThat(run("{\"path\":\"" + TABLE + "\",\"aggregates\":\"[{\\\"as\\\": \\\"n\\\"\"}"))
                .isEqualTo("Error: aggregates was text that isn't a JSON list of objects: '[{\"as\": \"n\"'.");
        assertThat(run("{\"path\":\"" + TABLE + "\",\"where\":[\"user = alice\"]}"))
                .isEqualTo("Error: where must be a list of objects, but one item was 'user = alice'.");
        assertThat(run("{\"path\":\"" + TABLE + "\",\"select\":{\"column\":\"user\"}}"))
                .isEqualTo("Error: select must be a list of column names, but was '{\"column\":\"user\"}'.");
        // Long values are shortened.
        assertThat(run("{\"path\":\"" + TABLE + "\",\"eval\":\"" + "x".repeat(200) + "\"}"))
                .contains("'" + "x".repeat(80) + "…'");
    }

    /// Arguments in the wrong shape are the model's to fix, so don't count towards summarising a column instead.
    @Test
    void argumentShapeErrorsDontFallBackToSummarising() {
        final ToolRunContext context = new ToolRunContext(Mockito.mock(ChatModel.class), null, () -> false);
        final String badShape = "{\"path\":\"" + TABLE + "\",\"group_by\":[\"user\"],\"aggregates\":\"count\"}";

        for (int i = 0; i < 3; i++) {
            assertThat(context.run(() -> run(badShape)))
                    .startsWith("Error: aggregates was text")
                    .doesNotContain("summary")
                    .doesNotContain("failed");
        }
    }

    @Test
    void failuresOfAReadableQueryStillFallBackToSummarising() {
        final ToolRunContext context = new ToolRunContext(Mockito.mock(ChatModel.class), null, () -> false);
        final String badQuery = "{\"path\":\"" + TABLE + "\",\"where\":[{\"column\":\"user\",\"op\":\"like\","
                                + "\"value\":\"a\"}]}";
        final String badShape = "{\"path\":\"" + TABLE + "\",\"where\":\"user like a\"}";

        assertThat(context.run(() -> run(badQuery))).startsWith("Error:").doesNotContain("summary");
        // A shape error in between doesn't count.
        assertThat(context.run(() -> run(badShape))).startsWith("Error:").doesNotContain("summary");
        assertThat(context.run(() -> run(badQuery)))
                .startsWith("Error:")
                .contains("failed 2 times, so here is a summary of column 'user' instead");
    }

    @Test
    void inTakesItsValuesAsAListOrSeparatedByCommas() {
        assertThat(run("{\"path\":\"" + TABLE + "\",\"where\":[{\"column\":\"user\",\"op\":\"in\","
                       + "\"value\":[\"bob\",\"carol\"]}]}"))
                .startsWith("2 of 4 rows matched");
        assertThat(run("{\"path\":\"" + TABLE + "\",\"where\":[{\"column\":\"user\",\"op\":\"not_in\","
                       + "\"value\":\"bob,carol\"}]}"))
                .startsWith("2 of 4 rows matched");
    }

    /// A result written to a .md file as CSV would otherwise be read by fetch_events as a table of one column, said
    /// to have no StreamId and EventId.
    @Test
    void aResultIsWrittenInTheFormatItsFileIsNamedFor() {
        assertThat(run("{\"path\":\"" + TABLE + "\",\"where\":[{\"column\":\"user\",\"op\":\"=\","
                       + "\"value\":\"alice\"}],\"out\":\"/outputs/alice.md\"}"))
                .startsWith("Wrote the result to /outputs/alice.md.");
        assertThat(files.content("/outputs/alice.md")).hasValue("| user | n |\n| --- | --- |\n| alice | 3 |\n"
                                                                + "| alice | 5 |\n");
        assertThat(run("{\"path\":\"/outputs/alice.md\",\"group_by\":[\"user\"]}"))
                .contains("| alice | 2 |");

        run("{\"path\":\"" + TABLE + "\",\"limit\":1,\"out\":\"/outputs/first.tsv\"}");
        assertThat(files.content("/outputs/first.tsv")).hasValue("user\tn\r\nalice\t3\r\n");
        run("{\"path\":\"" + TABLE + "\",\"limit\":1,\"out\":\"/outputs/first.csv\"}");
        assertThat(files.content("/outputs/first.csv")).hasValue("user,n\r\nalice,3\r\n");
    }

    @Test
    void anotherTableIsJoinedFirstAndTheQueryIsOfTheJoinedRows() {
        // E.g. matching mail items read then deleted, by user and message id within 5 minutes, across two files,
        // which otherwise takes many calls of grep, jq and table, the jq join failing.
        files.workspace().writeTabFile(CHAT, WorkspacePath.parse("/outputs/accesses.csv"), """
                user,msg,time
                li.wei,m1,2026-11-10T00:00:17
                li.wei,m2,2026-11-10T00:00:17
                anja,m3,2026-11-10T00:02:24
                """, null);
        files.workspace().writeTabFile(CHAT, WorkspacePath.parse("/outputs/deletes.csv"), """
                user,msg,time
                li.wei,m1,2026-11-10T00:00:26
                li.wei,m2,2026-11-10T00:09:00
                """, null);

        final String result = run("""
                {"path":"/outputs/accesses.csv","join":{"path":"/outputs/deletes.csv","on":["user","msg"],
                "within":{"column":"time","seconds":300,"after":true}},
                "select":["user","msg","right.time"]}""");

        assertThat(result)
                .startsWith("Joined 3 rows of /outputs/accesses.csv with 2 of /outputs/deletes.csv on user, msg, "
                            + "within 300 s after: 1 of the 3 rows matched, making 1 joined rows. 1 of 1 joined "
                            + "rows matched; the result has 1 row(s).")
                .contains("| user | msg | right.time |")
                .contains("| li.wei | m1 | 2026-11-10T00:00:26 |");
        // The rows nothing matches, grouped.
        assertThat(run("""
                {"path":"/outputs/accesses.csv","join":{"path":"/outputs/deletes.csv","on":"msg",
                "keep":"unmatched"},"group_by":["user"]}"""))
                .contains("2 of the 3 rows matched, so 1 are unmatched.")
                .contains("| anja | 1 |");
    }

    @Test
    void eventsAreJoinedToThePeriodsTheyFallInByDuring() {
        files.workspace().writeTabFile(CHAT, WorkspacePath.parse("/outputs/events.csv"), """
                time,host
                2026-11-10T09:30:00Z,h1
                2026-11-10T12:30:00Z,h1
                2026-11-10T13:30:00Z,h1
                """, null);
        files.workspace().writeTabFile(CHAT, WorkspacePath.parse("/outputs/periods.csv"), """
                period,kind,start,end
                p1,on_site,2026-11-10T09:00:00Z,2026-11-10T12:00:00Z
                p2,on_site,2026-11-10T13:00:00Z,
                """, null);

        assertThat(run("""
                {"path":"/outputs/events.csv","join":{"path":"/outputs/periods.csv",
                "during":{"column":"time","right_start":"start","right_end":"end"}},"select":["time","period"]}"""))
                .startsWith("Joined 3 rows of /outputs/events.csv with 2 of /outputs/periods.csv by time alone, "
                            + "time during start to end there: 2 of the 3 rows matched, making 2 joined rows. 1 "
                            + "row(s) of /outputs/periods.csv had no end, so were taken as open to the data's end.")
                .contains("| 2026-11-10T09:30:00Z | p1 |")
                // The open period runs to the data's end, so the last event is in it.
                .contains("| 2026-11-10T13:30:00Z | p2 |");
        // The events in no period.
        assertThat(run("""
                {"path":"/outputs/events.csv","join":{"path":"/outputs/periods.csv","keep":"unmatched",
                "during":{"column":"time","right_start":"start","right_end":"end"}}}"""))
                .contains("so 1 are unmatched")
                .contains("| 2026-11-10T12:30:00Z | h1 |")
                .doesNotContain("| 2026-11-10T13:30:00Z | h1 |");
        assertThat(run("""
                {"path":"/outputs/events.csv","join":{"path":"/outputs/periods.csv",
                "during":{"column":"time","right_start":"start"}}}"""))
                .isEqualTo("Error: join.during needs column (this table's time), right_start and right_end (the other "
                           + "table's start and end).");
        assertThat(run("""
                {"path":"/outputs/events.csv","join":{"path":"/outputs/periods.csv","during":"start"}}"""))
                .startsWith("Error: join.during must be an object");
    }

    @Test
    void aJoinInAShapeThatCantBeReadIsRefusedSayingWhatWasGiven() {
        assertThat(run("{\"path\":\"" + TABLE + "\",\"join\":\"the other file\"}"))
                .startsWith("Error: join must be an object");
        assertThat(run("{\"path\":\"" + TABLE + "\",\"join\":{\"on\":[\"user\"]}}"))
                .isEqualTo("Error: Give join.path: the table to join to this one.");
        assertThat(run("{\"path\":\"" + TABLE + "\",\"join\":{\"path\":\"/outputs/x.json\",\"on\":"
                       + "[\"user\"]}}"))
                .startsWith("Error: /outputs/x.json is JSON, not a table");
        assertThat(run("{\"path\":\"" + TABLE + "\",\"join\":{\"path\":\"" + TABLE + "\",\"on\":"
                       + "[\"user\"],\"keep\":\"left\"}}"))
                .isEqualTo("Error: join.keep must be both or unmatched, but was 'left'.");
        assertThat(run("{\"path\":\"" + TABLE + "\",\"join\":{\"path\":\"" + TABLE + "\",\"on\":"
                       + "[\"user\"],\"within\":{\"column\":\"n\"}}}"))
                .isEqualTo("Error: join.within needs column (this table's time) and seconds.");
    }

    @Test
    void aTableJoinedToItselfPrefixesTheOtherCopysColumns() {
        final String result = run("{\"path\":\"" + TABLE + "\",\"join\":{\"path\":\"" + TABLE + "\","
                                  + "\"on\":[\"user\"]},\"where\":[{\"column\":\"user\",\"op\":\"=\","
                                  + "\"value\":\"alice\"}]}");

        // alice has two rows, each matching both.
        assertThat(result)
                .contains("making 6 joined rows")
                .contains("4 of 6 joined rows matched")
                .contains("| user | n | right.n |");
    }

    @Test
    void aJsonLinesTableIsExplodedARowAnObjectWithItsAncestorsAndQueried() {
        files.workspace().writeTabFile(CHAT, WorkspacePath.parse("/outputs/events.jsonl"), """
                {"StreamId":"7","EventId":"1","resources":[{"name":"r1","grants":[{"role":"admin","user":"bob"},\
                {"role":"read","user":"ann"}]},{"name":"r2","grants":[{"role":"admin","user":"ann"}]}]}
                {"StreamId":"7","EventId":"2","resources":[]}
                not json
                """, null);

        final String result = run("{\"path\":\"/outputs/events.jsonl\",\"explode\":\"resources[*].grants[*]\","
                                  + "\"with\":[\"resources[*].name\"],\"where\":[{\"column\":\"role\",\"op\":\"=\","
                                  + "\"value\":\"admin\"}],\"select\":[\"EventId\",\"resources[*].name\",\"user\"]}");

        assertThat(result).startsWith("Read 3 JSON line(s) as 3 row(s), a row an object at resources[*].grants[*] "
                                      + "(1 line(s) had none). 1 line(s) weren't a JSON object, so made no row. 2 of 3 "
                                      + "rows matched")
                .contains("| 1 | r1 | bob |", "| 1 | r2 | ann |")
                .doesNotContain("| read |");
    }

    @Test
    void explodeOnATableThatIsntJsonLinesOrAJoinOfOneIsRefused() {
        files.workspace().writeTabFile(CHAT, WorkspacePath.parse("/outputs/e.jsonl"), "{\"a\":1}\n", null);

        assertThat(run("{\"path\":\"" + TABLE + "\",\"explode\":\"a[*]\"}"))
                .contains("explode and with read a JSON Lines table (.jsonl, an object a line)");
        assertThat(run("{\"path\":\"" + TABLE + "\",\"join\":{\"path\":\"/outputs/e.jsonl\",\"on\":[\"a\"]}}"))
                .contains("join.path /outputs/e.jsonl is JSON Lines");
        assertThat(run("{\"path\":\"/outputs/e.jsonl\",\"explode\":\"a[0]\"}")).contains("isn't a path");
        assertThat(run("{\"path\":\"/outputs/e.jsonl\",\"with\":[\"a\"]}")).contains("give explode too");
    }

    @Test
    void aJoinedColumnIsSplitARowAValueUnescapedAndTheRestOfTheQueryIsOfTheSplitRows() {
        // As the timeline writes a multi-valued kept field: values joined with ", ", a comma in one written \,.
        files.workspace().writeTabFile(CHAT, WorkspacePath.parse("/outputs/events.csv"), """
                EventId,to,to_count
                1,"bob, ann\\, the second, C:\\\\temp",3
                2,carol,1
                3,,0
                """, null);

        final String result = run("{\"path\":\"/outputs/events.csv\",\"split\":{\"column\":\"to\"},"
                                  + "\"group_by\":[\"to\"],\"order_by\":\"to\"}");

        assertThat(result).startsWith("Split to a row a value: 3 row(s) made 4 row(s) (1 had none, so made no "
                                      + "row).")
                .contains("| C:\\temp | 1 |", "| ann, the second | 1 |", "| bob | 1 |", "| carol | 1 |")
                .doesNotContain("may not be joined");
        // Into a new column, the joined one kept.
        assertThat(run("{\"path\":\"/outputs/events.csv\",\"split\":{\"column\":\"to\",\"into\":"
                       + "\"recipient\"},\"where\":[{\"column\":\"EventId\",\"op\":\"=\",\"value\":\"2\"}]}"))
                .contains("| EventId | to | recipient | to_count |", "| 2 | carol | carol | 1 |");
    }

    @Test
    void aSplitIsCappedInRowsAndOneNotMatchingItsCountIsSaid() {
        final StringBuilder csv = new StringBuilder("id,v,v_count\n");
        csv.append("1,\"a, b, c\",2\n");
        files.workspace().writeTabFile(CHAT, WorkspacePath.parse("/outputs/s.csv"), csv.toString(), null);

        assertThat(run("{\"path\":\"/outputs/s.csv\",\"split\":{\"column\":\"v\"}}"))
                .contains("1 row(s) held a number of values other than their v_count, so v may not be joined as "
                          + "split reads it");
        final List<List<String>> rows = List.of(List.of("1", "a, b, c"), List.of("2", "d, e"));
        final TableSplit.Split capped = TableSplit.split(List.of("id", "v"), rows, "v", null, 4);
        assertThat(capped.rows()).containsExactly(List.of("1", "a"), List.of("1", "b"), List.of("1", "c"),
                List.of("2", "d"));
        assertThat(capped.cut()).isTrue();
        assertThat(capped.said()).contains("Only the first 4 rows were made");
        assertThat(TableSplit.split(List.of("id", "v"), rows, "v", null, 5).cut()).isFalse();
    }

    @Test
    void aSplitOfAColumnTheTableLacksOrIntoAnotherOfItsColumnsIsRefused() {
        assertThat(run("{\"path\":\"" + TABLE + "\",\"split\":{\"column\":\"nope\"}}"))
                .contains("split.column 'nope' isn't a column of the table; its columns are user, n.");
        assertThat(run("{\"path\":\"" + TABLE + "\",\"split\":{\"column\":\"user\",\"into\":\"n\"}}"))
                .contains("split.into 'n' is a column of the table already");
        assertThat(run("{\"path\":\"" + TABLE + "\",\"split\":\"user\"}")).contains("split must be an object");
        assertThat(run("{\"path\":\"" + TABLE + "\",\"split\":{}}")).contains("split needs column");
    }

    private String run(final String arguments) {
        return tool.execute(new ToolCall("c1", ToolName.TABLE.id(), arguments),
                ToolCalls.inChat(CHAT, files.workspace())).text();
    }
}
