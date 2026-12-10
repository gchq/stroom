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

package stroom.ai.impl.tools.timeline;

import stroom.ai.shared.AiSpanEvent;
import stroom.ai.shared.AiSpanEventColumn;
import stroom.ai.shared.AiSpanEventField;
import stroom.ai.shared.AiSpanEvents;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class TestSpanEvents {

    private static final String LEVELS = """
            id,level,parent,theme,start,end
            a1,1,,a1,2026-10-23T01:00:00.000Z,2026-10-23T23:59:59.000Z
            a1_2,1,,a1,2026-10-24T00:00:00.000Z,2026-10-24T05:00:00.000Z
            m1,2,a1,a1,2026-10-23T01:00:00.000Z,2026-10-23T02:00:00.000Z
            s1,3,m1,a1,2026-10-23T01:00:00.000Z,2026-10-23T01:30:00.000Z
            73369:9,3,m1,a1,2026-10-23T03:00:00.000Z,2026-10-23T03:00:00.000Z
            """;
    private static final String EVENTS = """
            time,source,role,kind,host,account,process,title,object,label,StreamId,EventId,type,classified_by,\
            span,task,theme,periods
            2026-10-23T01:20:00.000Z,Endpoint,actor,edit,ws-1,qq,winword.exe,Ledger.docx - Word,,Edit Ledger,73369,\
            7,,xml,s1 s2,m1,a1,
            2026-10-23T01:10:00.000Z,Endpoint,actor,view,ws-1,qq,winword.exe,,\\\\fs01\\mail.pst,View mail,73369,8,\
            Read-File,xml,s1,m1,a1,pr1
            2026-10-23T03:00:00.000Z,Endpoint,actor,run,ws-1,,cmd.exe,,,Run build,73369,9,,xml,,m1,a1,
            2026-10-24T01:00:00.000Z,Endpoint,actor,view,ws-1,qq,winword.exe,Ledger.docx - Word,,View Ledger,,,,xml,\
            s5,,a1,
            """;

    @Test
    void aSpansEventsAreThoseNamingItInTimeOrderEachWithItsKeyDetailsAndItsEventInStroom() throws IOException {
        // Chat 197 (2026-11-29): a bar's "11 events" opens a table of them.
        final AiSpanEvents events = read("s1");

        assertThat(events.getTotal()).isEqualTo(2);
        assertThat(events.getMessage()).isNull();
        assertThat(events.getEvents()).extracting(AiSpanEvent::getTime).containsExactly(
                "2026-10-23T01:10:00.000Z", "2026-10-23T01:20:00.000Z");
        final AiSpanEvent first = events.getEvents().getFirst();
        assertThat(first.get(AiSpanEventColumn.EVENT)).isEqualTo("View mail");
        // Its type where it has one, else its kind; its title, else its object.
        assertThat(first.get(AiSpanEventColumn.TYPE)).isEqualTo("Read-File");
        assertThat(events.getEvents().get(1).get(AiSpanEventColumn.TYPE)).isEqualTo("edit");
        assertThat(first.get(AiSpanEventColumn.OBJECT)).isEqualTo("\\\\fs01\\mail.pst");
        assertThat(events.getEvents().get(1).get(AiSpanEventColumn.OBJECT)).isEqualTo("Ledger.docx - Word");
        assertThat(first.get(AiSpanEventColumn.HOST)).isEqualTo("ws-1");
        assertThat(first.get(AiSpanEventColumn.ACCOUNT)).isEqualTo("qq");
        assertThat(first.getStreamId()).isEqualTo("73369");
        assertThat(first.getEventId()).isEqualTo("8");
    }

    @Test
    void everyLevelsBarHasItsEvents() throws IOException {
        // An activity's (merged), a period's, an event of a run (itself).
        assertThat(read("m1").getTotal()).isEqualTo(3);
        assertThat(read("pr1").getTotal()).isEqualTo(1);
        assertThat(read("73369:9").getEvents()).singleElement()
                .satisfies(event -> assertThat(event.get(AiSpanEventColumn.EVENT)).isEqualTo("Run build"));
        // A theme's piece: its theme's events in its time; the theme's first piece likewise.
        assertThat(read("a1_2").getEvents()).singleElement()
                .satisfies(event -> assertThat(event.get(AiSpanEventColumn.EVENT)).isEqualTo("View Ledger"));
        assertThat(read("a1").getTotal()).isEqualTo(3);
        // No StreamId or EventId: listed with none, so without a link.
        assertThat(read("a1_2").getEvents().getFirst().getStreamId()).isNull();
    }

    @Test
    void everyEventIsListedUncappedAndNoneSaysWhy() throws IOException {
        // The chat's grid pages them (asked for by the user 2026-11-29), so none is left out here.
        final AiSpanEvents all = read("m1");
        assertThat(all.getEvents()).hasSize(3);
        assertThat(all.getTotal()).isEqualTo(3);

        assertThat(read("nothing").getMessage()).isEqualTo("No events of nothing are in the timeline's events "
                                                                + "table.");
        assertThat(read(" ").getMessage()).isEqualTo("No bar was given.");
        // A spans table (its id column span) is read too.
        assertThat(SpanEvents.read(new StringReader("span,start,end\ns1,x,y\n"), new StringReader(EVENTS), "s1")
                .getTotal()).isEqualTo(2);
    }

    @Test
    void anOlderStroomsTablesNamingTheThemeActivityAreReadToo() throws IOException {
        // Before the levels were renamed (2026-11-29), the theme's column was activity, in both tables, and the
        // task's (a thematic span's or run's) merged: a chat's earlier chart still lists its bars' events.
        final String levels = LEVELS.replace("parent,theme,", "parent,activity,");
        final String events = EVENTS.replace("task,theme,", "merged,activity,");

        for (final String id : List.of("a1", "a1_2", "m1", "s1", "pr1")) {
            assertThat(SpanEvents.read(new StringReader(levels), new StringReader(events), id).getEvents())
                    .as(id)
                    .extracting(AiSpanEvent::getTime, TestSpanEvents::label)
                    .isEqualTo(read(id).getEvents().stream()
                            .map(event -> tuple(event.getTime(), event.get(AiSpanEventColumn.EVENT)))
                            .toList());
        }
        assertThat(SpanEvents.read(new StringReader(levels), new StringReader(events), "a1").getTotal())
                .isEqualTo(3);
    }

    @Test
    void aTasksEventsAreThoseNamingItInTheTaskColumn() throws IOException {
        // The four tiers (decided by the user 2026-11-29): a task's events name it in events.csv's task column.
        assertThat(read("m1").getEvents()).extracting(TestSpanEvents::label)
                .containsExactly("View mail", "Edit Ledger", "Run build");
        // Read from an older Stroom's merged column too.
        assertThat(SpanEvents.read(new StringReader(LEVELS), new StringReader(EVENTS.replace("span,task,",
                "span,merged,")), "m1").getTotal()).isEqualTo(3);
    }

    @Test
    void aRunsEventIsFoundByTheIdTheChartGivesIt() throws IOException {
        // The invariants audit (2026-11-30): a run's event row is `73369:9`, drawn as `t73369_9`, and its pinned
        // tooltip's "1 event" sent that, which no row had: the dialog was empty.
        assertThat(read("t73369_9").getEvents()).singleElement()
                .satisfies(event -> assertThat(event.get(AiSpanEventColumn.EVENT)).isEqualTo("Run build"));
        // An event of a run with no event in Stroom (its id the timeline's own): the run's event at its time.
        final String header = "id,level,parent,theme,start,end,kind\n";
        final String withKind = header + LEVELS.lines().skip(1).map(line -> line + ",").reduce("",
                (all, line) -> all + line + "\n") + "Codes/1/action,3,m2,a1,2026-10-24T01:00:00.000Z,"
                                + "2026-10-24T01:00:00.000Z,event\n";
        final String events = EVENTS.replace("s5,,a1,", "s5,m2,a1,");
        assertThat(SpanEvents.read(new StringReader(withKind), new StringReader(events), "Codes_1_action")
                .getEvents()).extracting(TestSpanEvents::label).containsExactly("View Ledger");
    }

    @Test
    void aSecondRowOfOneIdIsTheOneTheChartNumbersAfterIt() throws IOException {
        // A themes table's rows are a theme's a day each, all of its id: the chart draws the second `a1_2`.
        final String themes = """
                theme,start,end
                a1,2026-10-23T01:00:00.000Z,2026-10-24T00:00:00.000Z
                a1,2026-10-24T00:00:00.000Z,2026-10-24T05:00:00.000Z
                """;
        assertThat(SpanEvents.read(new StringReader(themes), new StringReader(EVENTS), "a1_2").getEvents())
                .extracting(TestSpanEvents::label).containsExactly("View Ledger");
        assertThat(SpanEvents.read(new StringReader(themes), new StringReader(EVENTS), "a1").getTotal())
                .isEqualTo(3);
    }

    @Test
    void anInstantAtACutIsTheLaterPiecesOnly() throws IOException {
        // The invariants audit (2026-11-30): pieces cut at midnight share the instant; an event at it was listed by
        // both pieces' dialogs.
        final String levels = """
                id,level,parent,theme,start,end,kind
                a1,1,,a1,2026-10-23T22:00:00.000Z,2026-10-24T00:00:00.000Z,theme
                a1_2,1,,a1,2026-10-24T00:00:00.000Z,2026-10-24T02:00:00.000Z,theme
                """;
        final String events = """
                time,label,span,task,theme,periods
                2026-10-23T23:00:00.000Z,Before,s1,,a1,
                2026-10-24T00:00:00.000Z,At midnight,s1,,a1,
                2026-10-24T02:00:00.000Z,At the end,s1,,a1,
                """;
        assertThat(SpanEvents.read(new StringReader(levels), new StringReader(events), "a1").getEvents())
                .extracting(TestSpanEvents::label).containsExactly("Before");
        assertThat(SpanEvents.read(new StringReader(levels), new StringReader(events), "a1_2").getEvents())
                .extracting(TestSpanEvents::label).containsExactly("At midnight", "At the end");
        assertThat(SpanEvents.inPiece(10, 0, 10, true)).isFalse();
        assertThat(SpanEvents.inPiece(10, 0, 10, false)).isTrue();
        assertThat(SpanEvents.inPiece(0, 0, 10, true)).isTrue();
        assertThat(SpanEvents.inPiece(-1, 0, 10, false)).isFalse();
    }

    @Test
    void onlyAThemesPieceListsItsThemesEventsInItsTime() throws IOException {
        // The invariants audit (2026-11-30): a task no event names (another task claimed its events) listed the
        // theme's events in its time, other tasks' among them; it lists none. A piece of an activity cut at
        // midnight lists its span's events; a minor part's marker its span's.
        final String levels = LEVELS + """
                m9,2,a1,a1,2026-10-23T01:00:00.000Z,2026-10-23T02:00:00.000Z
                s1_2,3,a1_2,a1,2026-10-24T00:00:00.000Z,2026-10-24T00:10:00.000Z
                """;
        assertThat(SpanEvents.read(new StringReader(levels), new StringReader(EVENTS), "m9").getTotal()).isZero();
        assertThat(SpanEvents.read(new StringReader(levels), new StringReader(EVENTS), "s1_2").getEvents())
                .extracting(TestSpanEvents::label).containsExactly("View mail", "Edit Ledger");
        final String marker = """
                id,level,parent,theme,start,end,kind,made_of
                a1,1,,a1,2026-10-23T01:00:00.000Z,2026-10-23T23:59:59.000Z,theme,s1
                a1_m1,1,a1,a1,2026-10-23T01:10:00.000Z,2026-10-23T01:10:00.000Z,minor part,s1
                """;
        assertThat(SpanEvents.read(new StringReader(marker), new StringReader(EVENTS), "a1_m1").getTotal())
                .isEqualTo(2);
    }

    @Test
    void everyBarsEventsAtOnceAreThoseItsDialogLists() throws IOException {
        // The dashboard's events table lists a clicked bar's events by the ids each event holds (2026-11-30).
        final SpanEvents.Bars bars = SpanEvents.bars(new StringReader(LEVELS), new StringReader(EVENTS));

        assertThat(bars.events()).extracting(event -> event.get("label"))
                .containsExactly("Edit Ledger", "View mail", "Run build", "View Ledger");
        assertThat(bars.ids()).containsExactly(
                List.of("a1", "m1", "s1"),
                List.of("a1", "m1", "s1"),
                List.of("a1", "m1", "73369:9"),
                List.of("a1_2"));
        for (final String id : List.of("a1", "a1_2", "m1", "s1", "73369:9")) {
            final List<String> listed = read(id).getEvents().stream().map(TestSpanEvents::label).sorted().toList();
            final List<String> holding = new ArrayList<>();
            for (int i = 0; i < bars.events().size(); i++) {
                if (bars.ids().get(i).contains(id)) {
                    holding.add(bars.events().get(i).get("label"));
                }
            }
            assertThat(holding.stream().sorted().toList()).as(id).isEqualTo(listed);
        }
    }

    @Test
    void theTableHasTheDefaultColumnsThenEveryOtherColumnOfTheEventsTableEachEventsValueInEach()
            throws IOException {
        // Decided by the user 2026-11-30: every column of the events can be shown, the six by default.
        final AiSpanEvents events = read("s1");

        assertThat(events.getColumns()).extracting(AiSpanEventField::getId).containsExactly(
                "TIME", "EVENT", "TYPE", "HOST", "ACCOUNT", "OBJECT",
                // Those a default column falls back to (Type to kind, Object to object) are columns of their own;
                // time, label, type, host, account and title, shown by a default column wherever set, aren't.
                "source", "role", "kind", "process", "object", "StreamId", "EventId", "classified_by", "span",
                "task", "theme", "periods");
        assertThat(events.getColumns()).extracting(AiSpanEventField::getName).containsSubsequence(
                "Time", "Event", "Type", "Host", "Account", "Object", "Source", "Stream Id", "Event Id",
                "Classified by", "Periods");
        final AiSpanEvent first = events.getEvents().getFirst();
        assertThat(first.get("kind")).isEqualTo("view");
        assertThat(first.get("process")).isEqualTo("winword.exe");
        assertThat(first.get("periods")).isEqualTo("pr1");
        assertThat(first.get("StreamId")).isEqualTo("73369");
        // A blank value is none.
        assertThat(events.getEvents().get(1).get("periods")).isNull();
        assertThat(events.getEvents().get(1).getValues()).doesNotContainKey("object");
    }

    @Test
    void anEventsTableColumnHeadedAsADefaultColumnIsToldApartFromItItsIdUnchanged() throws IOException {
        // Seen 2026-12-01: the events table's object, kept as a column of its own, was headed Object as the default
        // Object (its title else its object) is, so Object was listed twice in the Columns popup.
        final AiSpanEvents events = read("s1");

        assertThat(events.getColumns()).extracting(AiSpanEventField::getId, AiSpanEventField::getName)
                .contains(tuple("OBJECT", "Object"), tuple("object", "Object (raw)"), tuple("kind", "Kind"));
        assertThat(events.getColumns()).extracting(field -> field.getName().toLowerCase(Locale.ROOT))
                .doesNotHaveDuplicates();
    }

    @Test
    void everyHeadingSharedWithADefaultColumnIgnoringCaseIsToldApartAndNumberedWhereThatIsTaken() {
        final Map<String, String> others = new LinkedHashMap<>();
        others.put("host_", "HOST");
        others.put("event", "event");
        others.put("Event", "Event_");
        others.put("bytes", "bytes");

        assertThat(SpanEvents.columns(others)).extracting(AiSpanEventField::getId, AiSpanEventField::getName)
                .containsExactly(tuple("TIME", "Time"), tuple("EVENT", "Event"), tuple("TYPE", "Type"),
                        tuple("HOST", "Host"), tuple("ACCOUNT", "Account"), tuple("OBJECT", "Object"),
                        tuple("host_", "Host (raw)"), tuple("event", "Event (raw)"),
                        tuple("Event", "Event (raw 2)"),
                        tuple("bytes", "Bytes"));
        assertThat(SpanEvents.columns(Map.of())).hasSize(AiSpanEventColumn.values().length);
    }

    @Test
    void headingsOfOtherColumnsThatReadTheSameIgnoringCaseAreNumberedInTheFirstOnesCase() {
        // Asked for by the user 2026-12-01: source and SOURCE both read as Source.
        final Map<String, String> others = new LinkedHashMap<>();
        others.put("source", "source");
        others.put("SOURCE", "SOURCE");
        others.put("Source_2", "Source 2");
        others.put("Source", "Source_");
        others.put("IP", "IP");

        assertThat(SpanEvents.columns(others)).extracting(AiSpanEventField::getId, AiSpanEventField::getName)
                .endsWith(tuple("source", "Source"), tuple("SOURCE", "Source 2"), tuple("Source_2", "Source 2 2"),
                        tuple("Source", "Source 3"), tuple("IP", "IP"));
        assertThat(SpanEvents.columns(others)).extracting(field -> field.getName().toLowerCase(Locale.ROOT))
                .doesNotHaveDuplicates();
    }

    @Test
    void aKeptFieldIsAColumnTooAndANameClashingWithADefaultColumnsIdIsMadeUnique() throws IOException {
        final String events = """
                time,label,host,span,TIME,EventSource.Device.IP,bytes_out,,label
                2026-10-23T01:10:00.000Z,View mail,ws-1,s1,x,10.0.0.1,42,blank,again
                """;

        final AiSpanEvents read = SpanEvents.read(new StringReader(LEVELS), new StringReader(events), "s1");

        // A blank name and a repeated one are no columns.
        assertThat(read.getColumns()).extracting(AiSpanEventField::getId).endsWith(
                "span", "TIME_", "EventSource.Device.IP", "bytes_out");
        // TIME would read as the default Time, so is told apart from it, in its case.
        assertThat(read.getColumns()).extracting(AiSpanEventField::getName).endsWith(
                "Span", "Time (raw)", "EventSource.Device.IP", "Bytes out");
        final AiSpanEvent event = read.getEvents().getFirst();
        assertThat(event.getTime()).isEqualTo("2026-10-23T01:10:00.000Z");
        assertThat(event.get("TIME_")).isEqualTo("x");
        assertThat(event.get("EventSource.Device.IP")).isEqualTo("10.0.0.1");
        assertThat(event.get("bytes_out")).isEqualTo("42");
    }

    @Test
    void aColumnsHeadingIsItsNameMadeReadable() {
        assertThat(SpanEvents.readable("classified_by")).isEqualTo("Classified by");
        assertThat(SpanEvents.readable("StreamId")).isEqualTo("Stream Id");
        assertThat(SpanEvents.readable("source")).isEqualTo("Source");
        assertThat(SpanEvents.readable("Recipients.Name_count")).isEqualTo("Recipients.Name count");
        assertThat(SpanEvents.readable("EventSource.Device.IP")).isEqualTo("EventSource.Device.IP");
        assertThat(SpanEvents.readable("URL")).isEqualTo("URL");
        assertThat(SpanEvents.readable("_")).isEqualTo("_");
    }

    @Test
    void noBarHasNoColumnsOnlyItsReasonAndABarWithNoEventsHasTheTablesColumns() throws IOException {
        assertThat(read(" ").getColumns()).isEmpty();
        assertThat(read("nothing").getColumns()).hasSize(18);
    }

    private static String label(final AiSpanEvent event) {
        return event.get(AiSpanEventColumn.EVENT);
    }

    private static AiSpanEvents read(final String id) throws IOException {
        return SpanEvents.read(new StringReader(LEVELS), new StringReader(EVENTS), id);
    }
}
