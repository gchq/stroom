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
import stroom.ai.shared.AiSpanEvents;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.StringReader;
import java.util.List;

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
        final AiSpanEvents events = read("s1", 500);

        assertThat(events.getTotal()).isEqualTo(2);
        assertThat(events.getMessage()).isNull();
        assertThat(events.getEvents()).extracting(AiSpanEvent::getTime).containsExactly(
                "2026-10-23T01:10:00.000Z", "2026-10-23T01:20:00.000Z");
        final AiSpanEvent first = events.getEvents().getFirst();
        assertThat(first.getLabel()).isEqualTo("View mail");
        // Its type where it has one, else its kind; its title, else its object.
        assertThat(first.getType()).isEqualTo("Read-File");
        assertThat(events.getEvents().get(1).getType()).isEqualTo("edit");
        assertThat(first.getObject()).isEqualTo("\\\\fs01\\mail.pst");
        assertThat(events.getEvents().get(1).getObject()).isEqualTo("Ledger.docx - Word");
        assertThat(first.getHost()).isEqualTo("ws-1");
        assertThat(first.getAccount()).isEqualTo("qq");
        assertThat(first.getStreamId()).isEqualTo("73369");
        assertThat(first.getEventId()).isEqualTo("8");
    }

    @Test
    void everyLevelsBarHasItsEvents() throws IOException {
        // An activity's (merged), a period's, an event of a run (itself).
        assertThat(read("m1", 500).getTotal()).isEqualTo(3);
        assertThat(read("pr1", 500).getTotal()).isEqualTo(1);
        assertThat(read("73369:9", 500).getEvents()).singleElement()
                .satisfies(event -> assertThat(event.getLabel()).isEqualTo("Run build"));
        // A theme's piece: its theme's events in its time; the theme's first piece likewise.
        assertThat(read("a1_2", 500).getEvents()).singleElement()
                .satisfies(event -> assertThat(event.getLabel()).isEqualTo("View Ledger"));
        assertThat(read("a1", 500).getTotal()).isEqualTo(3);
        // No StreamId or EventId: listed with none, so without a link.
        assertThat(read("a1_2", 500).getEvents().getFirst().getStreamId()).isNull();
    }

    @Test
    void theEventsAreCappedSayingHowManyThereAreAndNoneSaysWhy() throws IOException {
        final AiSpanEvents capped = read("m1", 2);
        assertThat(capped.getEvents()).hasSize(2);
        assertThat(capped.getTotal()).isEqualTo(3);

        assertThat(read("nothing", 500).getMessage()).isEqualTo("No events of nothing are in the timeline's events "
                                                                + "table.");
        assertThat(read(" ", 500).getMessage()).isEqualTo("No bar was given.");
        // A spans table (its id column span) is read too.
        assertThat(SpanEvents.read(new StringReader("span,start,end\ns1,x,y\n"), new StringReader(EVENTS), "s1",
                500).getTotal()).isEqualTo(2);
    }

    @Test
    void anOlderStroomsTablesNamingTheThemeActivityAreReadToo() throws IOException {
        // Before the levels were renamed (2026-11-29), the theme's column was activity, in both tables, and the
        // task's (a thematic span's or run's) merged: a chat's earlier chart still lists its bars' events.
        final String levels = LEVELS.replace("parent,theme,", "parent,activity,");
        final String events = EVENTS.replace("task,theme,", "merged,activity,");

        for (final String id : List.of("a1", "a1_2", "m1", "s1", "pr1")) {
            assertThat(SpanEvents.read(new StringReader(levels), new StringReader(events), id, 500).getEvents())
                    .as(id)
                    .extracting(AiSpanEvent::getTime, AiSpanEvent::getLabel)
                    .isEqualTo(read(id, 500).getEvents().stream()
                            .map(event -> tuple(event.getTime(), event.getLabel()))
                            .toList());
        }
        assertThat(SpanEvents.read(new StringReader(levels), new StringReader(events), "a1", 500).getTotal())
                .isEqualTo(3);
    }

    @Test
    void aTasksEventsAreThoseNamingItInTheTaskColumn() throws IOException {
        // The four tiers (decided by the user 2026-11-29): a task's events name it in events.csv's task column.
        assertThat(read("m1", 500).getEvents()).extracting(AiSpanEvent::getLabel)
                .containsExactly("View mail", "Edit Ledger", "Run build");
        // Read from an older Stroom's merged column too.
        assertThat(SpanEvents.read(new StringReader(LEVELS), new StringReader(EVENTS.replace("span,task,",
                "span,merged,")), "m1", 500).getTotal()).isEqualTo(3);
    }

    private static AiSpanEvents read(final String id, final int max) throws IOException {
        return SpanEvents.read(new StringReader(LEVELS), new StringReader(EVENTS), id, max);
    }
}
