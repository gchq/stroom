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

package stroom.ai.client;

import stroom.ai.client.AiGanttTooltips.Line;
import stroom.ai.shared.MermaidGantt;
import stroom.ai.shared.MermaidGantt.Task;
import stroom.ai.shared.MermaidGanttParser;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The tooltips of the chat's charts: a task's name and colour, when and how long, then what it is, its events and
/// what it contains (a task with children) or the events it starts and ends at and what they were of (any other),
/// in a few short lines, every text escaped.
class TestAiGanttTooltips {

    private static final MermaidGantt GANTT = MermaidGanttParser.parse("""
            gantt
                dateFormat YYYY-MM-DD HH:mm:ss
                section Finance proposal
                Finance proposal :a1, 2026-11-23 09:00:00, 2026-11-23 12:00:00
                %% level 1 |
                %% about month-end work | 20 |  |
                Searching :m1, 2026-11-23 09:10:00, 2026-11-23 09:40:00
                %% level 2 | a1
                %% about the same domain: search.example | 12 |  |
                one.example :s1, 2026-11-23 09:10:00, 2026-11-23 09:12:00
                %% level 3 | m1
                two.example :s2, 2026-11-23 09:12:00, 2026-11-23 09:14:00
                %% level 3 | m1
                three.example :s3, 2026-11-23 09:14:00, 2026-11-23 09:16:00
                %% level 3 | m1
                two.example :s4, 2026-11-23 09:16:00, 2026-11-23 09:18:00
                %% level 3 | m1
                four.example :s5, 2026-11-23 09:18:00, 2026-11-23 09:20:00
                %% level 3 | m1
                five.example :s6, 2026-11-23 09:20:00, 2026-11-23 09:22:00
                %% events Open-File | Close-File
                %% level 3 | m1
                %% about pair | 2 | Q3 report.docx | Q3 report.docx - Word
                Overnight :s7, 2026-11-23 23:00:00, 2026-11-24 01:30:00
                %% level 3 | m1
                Copy :milestone, 2026-11-23 09:30:00, 0d
                %% events Copy-File |
                VPN :active, 2026-11-23 10:00:00, 2026-11-23 11:00:00
            """);

    private static final MermaidGantt WITH_REFS = MermaidGanttParser.parse("""
            gantt
                dateFormat YYYY-MM-DD HH:mm:ss
                Word :2026-11-23 09:00:00, 2026-11-23 09:30:00
                %% events Open-File | Close-File
                %% refs 10:1 | 10:9
                Chrome :2026-11-23 10:00:00, 2026-11-23 10:30:00
                %% refs | 12:2
                Copy :milestone, 2026-11-23 11:00:00, 0d
                %% events Copy-File |
                %% refs 11:4 |
                Paste :milestone, 2026-11-23 12:00:00, 0d
                Excel :2026-11-23 13:00:00, 2026-11-23 13:30:00
            """);

    @Test
    void aMarkerAClickPinsSaysNothingOfOpeningAndItsPinnedTooltipLinksItsEvent() {
        // Markers pin like bars (decided by the user, 2026-11-28): in a chart with levels a click on a marker with an
        // id pins it, its pinned tooltip linking its event, rather than opening it.
        final MermaidGantt levels = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    Finance :a1, 2026-11-23 09:00:00, 2026-11-23 12:00:00
                    %% refs 10:1 | 10:9
                    %% level 1 |
                    Copy :milestone, s1, 2026-11-23 11:00:00, 0d
                    %% events Copy-File |
                    %% refs 11:4 |
                    %% level 2 | a1
                """);
        final Task marker = levels.getSections().getFirst().tasks().get(1);

        assertThat(AiGanttChart.pins(marker, levels)).isTrue();
        assertThat(AiGanttTooltips.hint(marker, null, levels)).isNull();
        assertThat(AiGanttTooltips.task(marker, levels, "ai-gantt-c1").asString())
                .doesNotContain(AiGanttTooltips.OPEN_HINT);
        assertThat(AiGanttTooltips.pinned(marker, levels, "ai-gantt-c1").asString())
                .contains(">Event<")
                .contains("<a href=\"?action=open-stream&amp;id=11&amp;recordNo=4\" class=\""
                          + AiGanttTooltips.LINK_CLASS + "\">Copy-File</a>");
        // A bar's end still opens its event on a click.
        assertThat(AiGanttTooltips.hint(levels.getSections().getFirst().tasks().get(0), true, levels))
                .isEqualTo(AiGanttTooltips.OPEN_HINT);
        // The help says so.
        assertThat(AiGanttTooltips.helpLines(3)).extracting(Line::value)
                .anyMatch(value -> value.contains("a marker's is a link in its tooltip once clicked"));
    }

    @Test
    void aPinnedTooltipsTitleAndCopyAreTheWholeNameAndAHoversTheNameAsShown() {
        // Decided by the user 2026-11-29: a bar's name cut on the server is carried whole (`%% name`).
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    Execute/Termin…16 OUTLOOK.EXE :a1, 2026-11-23 09:00:00, 2026-11-23 10:00:00
                    %% refs 10:1 | 10:2
                    %% level 1 | | theme
                    %% name Execute/Terminate C:\\Program Files\\Office16\\OUTLOOK.EXE
                    Short :a2, 2026-11-23 11:00:00, 2026-11-23 12:00:00
                    %% refs 10:3 | 10:4
                    %% level 1 | | theme
                """);
        final Task cut = gantt.getSections().getFirst().tasks().get(0);
        final Task whole = gantt.getSections().getFirst().tasks().get(1);
        final String full = "Execute/Terminate C:\\Program Files\\Office16\\OUTLOOK.EXE";

        assertThat(AiGanttTooltips.pinnedTitle(cut)).isEqualTo(full);
        assertThat(AiGanttTooltips.pinnedTitle(whole)).isEqualTo("Short");
        assertThat(AiGanttTooltips.pinned(cut, gantt, "ai-gantt-c1").asString())
                .contains("<b>" + full + "</b>", AiGanttTooltips.COPY_TEXT_ATTRIBUTE + "=\"" + full + "\"");
        assertThat(AiGanttTooltips.pinned(whole, gantt, "ai-gantt-c1").asString())
                .contains(AiGanttTooltips.COPY_TEXT_ATTRIBUTE + "=\"Short\"");
        assertThat(AiGanttTooltips.task(cut, gantt, "ai-gantt-c1").asString())
                .contains("Execute/Termin…16 OUTLOOK.EXE").doesNotContain("Program Files");
    }

    @Test
    void anEndOrAMarkerWhoseEventIsInStroomSaysAClickOpensIt() {
        final List<Task> tasks = WITH_REFS.getSections().getFirst().tasks();

        assertThat(AiGanttTooltips.hint(tasks.get(0), true, WITH_REFS)).isEqualTo(AiGanttTooltips.OPEN_HINT)
                .isEqualTo("Click to open the event");
        assertThat(AiGanttTooltips.hint(tasks.get(0), false, WITH_REFS)).isEqualTo(AiGanttTooltips.OPEN_HINT);
        assertThat(AiGanttTooltips.hint(tasks.get(1), true, WITH_REFS)).isNull();
        assertThat(AiGanttTooltips.hint(tasks.get(1), false, WITH_REFS)).isEqualTo(AiGanttTooltips.OPEN_HINT);
        // A bar itself pins its hierarchy; a marker in a chart without levels (nothing to pin) opens its event.
        assertThat(AiGanttTooltips.hint(tasks.get(0), null, WITH_REFS)).isNull();
        assertThat(AiGanttTooltips.hint(tasks.get(2), null, WITH_REFS)).isEqualTo(AiGanttTooltips.OPEN_HINT);
        // Nothing to open, no hint.
        assertThat(AiGanttTooltips.hint(tasks.get(3), null, WITH_REFS)).isNull();
        assertThat(AiGanttTooltips.hint(tasks.get(4), true, WITH_REFS)).isNull();
        assertThat(AiGanttTooltips.hint(tasks.get(4), false, WITH_REFS)).isNull();
        assertThat(AiGanttTooltips.edge(tasks.get(0), true, "ai-gantt-c1").asString())
                .contains("Click to open the event");
        assertThat(AiGanttTooltips.edge(tasks.get(4), true, "ai-gantt-c1").asString())
                .doesNotContain("Click to open the event");
        assertThat(AiGanttTooltips.task(tasks.get(2), WITH_REFS, "ai-gantt-c3").asString())
                .contains("Click to open the event");
    }

    @Test
    void aPinnedTasksTooltipListsTheEventsItStartsAndEndsAtAsLinksOpeningThem() {
        final List<Task> tasks = WITH_REFS.getSections().getFirst().tasks();

        assertThat(AiGanttTooltips.eventLinks(tasks.get(0))).containsExactly(
                new AiGanttTooltips.EventLink("Start event", "Open-File", "?action=open-stream&id=10&recordNo=1"),
                new AiGanttTooltips.EventLink("End event", "Close-File", "?action=open-stream&id=10&recordNo=9"));
        // An end with no event named is called by which end it is.
        assertThat(AiGanttTooltips.eventLinks(tasks.get(1))).containsExactly(
                new AiGanttTooltips.EventLink("End event", "End", "?action=open-stream&id=12&recordNo=2"));
        assertThat(AiGanttTooltips.eventLinks(tasks.get(2))).containsExactly(
                new AiGanttTooltips.EventLink("Event", "Copy-File", "?action=open-stream&id=11&recordNo=4"));
        assertThat(AiGanttTooltips.eventLinks(tasks.get(4))).isEmpty();
        // An event the chart has a label of is named by it (the headless checks of 2026-11-29: a pinned marker's
        // link read "record.view").
        final MermaidGantt labelled = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    View CUST-00739 (1 event) :milestone, 2026-11-23 11:00:00, 0d
                    %% events record.view |
                    %% refs 9:9914 |
                    %% about  | 1 | View CUST-00739 |
                """);
        assertThat(AiGanttTooltips.eventLinks(labelled.getSections().getFirst().tasks().getFirst()))
                .containsExactly(new AiGanttTooltips.EventLink("Event", "View CUST-00739",
                        "?action=open-stream&id=9&recordNo=9914"));

        final String pinned = AiGanttTooltips.pinned(tasks.get(0), WITH_REFS, "ai-gantt-c1").asString();
        // Its links, escaped, and it can take the focus so Tab reaches them.
        assertThat(pinned).contains("<a href=\"?action=open-stream&amp;id=10&amp;recordNo=1\" class=\""
                                    + AiGanttTooltips.LINK_CLASS + "\">Open-File</a>")
                .contains("<a href=\"?action=open-stream&amp;id=10&amp;recordNo=9\" class=\""
                          + AiGanttTooltips.LINK_CLASS + "\">Close-File</a>")
                .contains("tabindex=\"-1\"")
                .contains("From")
                .doesNotContain("Click to open the event");
        // No links, but (its chart naming no zone, so UTC) its times' copy buttons, so it still takes the focus.
        assertThat(AiGanttTooltips.pinned(tasks.get(4), WITH_REFS, "ai-gantt-c1").asString())
                .doesNotContain("<a ")
                .contains(AiGanttTooltips.COPY_UTC_LABEL, "tabindex=\"-1\"");
        // A hover tooltip has no links: it closes as the pointer leaves.
        assertThat(AiGanttTooltips.task(tasks.get(0), WITH_REFS, "ai-gantt-c1").asString()).doesNotContain("<a ");
    }

    @Test
    void aTaskWithChildrenSaysWhenWhatItIsItsEventsAndWhatItContains() {
        assertThat(AiGanttTooltips.lines(task("m1"), GANTT)).containsExactly(
                new Line("From", "Mon 23 Nov 2026 09:10:00 UTC"),
                new Line("To", "Mon 23 Nov 2026 09:40:00 UTC"),
                new Line("Duration", "30 min"),
                new Line(AiGanttTooltips.MADE_OF, "12 events"));
        // What it contains a list of its own: its first three children, one a line, and how many more.
        assertThat(AiGanttTooltips.contained(task("m1"), GANTT, false)).extracting(AiGanttTooltips::text)
                .containsExactly("one.example", "two.example", "three.example", "and 4 more");
        assertThat(AiGanttTooltips.contained(task("a1"), GANTT, false)).extracting(AiGanttTooltips::text)
                .containsExactly("Searching (12 events)");
        // Never why it was named so (the block's about text; dropped by the user 2026-11-30), hovered or pinned.
        assertThat(AiGanttTooltips.lines(task("a1"), GANTT)).extracting(Line::label).doesNotContain("About");
        assertThat(AiGanttTooltips.task(task("a1"), GANTT, "ai-gantt-c1").asString()).doesNotContain("month-end");
        assertThat(AiGanttTooltips.pinned(task("m1"), GANTT, "ai-gantt-c1").asString())
                .doesNotContain("About", "the same domain");
    }

    @Test
    void fromAndToAreInFullEachWithItsOwnOffsetInTheChartsZone() {
        // Asked for by the user 2026-11-30: To dropped to the clock on the same day, and neither said its zone.
        final long before = MermaidGantt.wallClock(2026, 4, 5, 1, 30, 0, 0);
        final long after = MermaidGantt.wallClock(2026, 4, 5, 3, 30, 0, 0);
        // The user's zone (Sydney): daylight saving ends at 03:00 on 5 April 2026, +11:00 before, +10:00 after.
        final AiGanttTooltips.Offsets sydney = new AiGanttTooltips.Offsets() {
            @Override
            public String ofZone(final String zoneId, final long wallClock) {
                return "Australia/Sydney".equals(zoneId)
                        ? ofUser(wallClock)
                        : null;
            }

            @Override
            public String ofUser(final long wallClock) {
                return wallClock < MermaidGantt.wallClock(2026, 4, 5, 2, 0, 0, 0)
                        ? "+11:00"
                        : "+10:00";
            }
        };

        assertThat(AiGanttTooltips.zoned(before, "UTC", sydney)).isEqualTo("Sun 05 Apr 2026 01:30:00 UTC");
        assertThat(AiGanttTooltips.zoned(before, "GMT +11:00", sydney))
                .isEqualTo("Sun 05 Apr 2026 01:30:00 GMT+11:00");
        // Across a change of clocks: each its own offset, by the user's zone, which has the chart's offsets.
        assertThat(AiGanttTooltips.zoned(before, "GMT +11:00 / +10:00", sydney))
                .isEqualTo("Sun 05 Apr 2026 01:30:00 GMT+11:00");
        assertThat(AiGanttTooltips.zoned(after, "GMT +11:00 / +10:00", sydney))
                .isEqualTo("Sun 05 Apr 2026 03:30:00 GMT+10:00");
        // A user's zone without them (or none known): the chart's offsets as they are.
        assertThat(AiGanttTooltips.zoned(after, "GMT -05:00 / -04:00", sydney))
                .isEqualTo("Sun 05 Apr 2026 03:30:00 GMT-05:00/-04:00");
        assertThat(AiGanttTooltips.zoned(after, "GMT +11:00 / +10:00", AiGanttTooltips.NO_OFFSETS))
                .isEqualTo("Sun 05 Apr 2026 03:30:00 GMT+11:00/+10:00");
        // An older chart's zone id: its offset then, else the id.
        assertThat(AiGanttTooltips.zoned(after, "Australia/Sydney", sydney))
                .isEqualTo("Sun 05 Apr 2026 03:30:00 GMT+10:00");
        assertThat(AiGanttTooltips.zoned(after, "Mars/Olympus", sydney))
                .isEqualTo("Sun 05 Apr 2026 03:30:00 Mars/Olympus");
        // No zone said: UTC, as its table of events takes it (decided by the user 2026-11-30).
        assertThat(AiGanttTooltips.zoned(after, null, sydney)).isEqualTo("Sun 05 Apr 2026 03:30:00 UTC");

        // In a chart's tooltip, From and To alike, a marker's At and a bar's end's too.
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    title Night shift (2026-04-05 00:00 \u2013 2026-04-05 06:00 (GMT +11:00 / +10:00))
                    Copying :a1, 2026-04-05 01:30:00, 2026-04-05 03:30:00
                    Paste :milestone, 2026-04-05 03:40:00, 0d
                """);
        final Task bar = gantt.getSections().getFirst().tasks().get(0);
        assertThat(AiGanttChart.zoneOf(gantt.getTitle())).isEqualTo("GMT +11:00 / +10:00");
        assertThat(AiGanttTooltips.lines(bar, gantt, false, sydney)).startsWith(
                new Line("From", "Sun 05 Apr 2026 01:30:00 GMT+11:00"),
                new Line("To", "Sun 05 Apr 2026 03:30:00 GMT+10:00"),
                new Line("Duration", "2 h"));
        assertThat(AiGanttTooltips.lines(gantt.getSections().getFirst().tasks().get(1), gantt, false, sydney))
                .startsWith(new Line("At", "Sun 05 Apr 2026 03:40:00 GMT+10:00"));
        assertThat(AiGanttTooltips.edgeLines(bar, false, AiGanttChart.zoneOf(gantt.getTitle()), sydney))
                .startsWith(new Line("At", "Sun 05 Apr 2026 03:30:00 GMT+10:00"));
        assertThat(AiGanttTooltips.pinned(bar, gantt, "ai-gantt-c1", sydney).asString())
                .contains("Sun 05 Apr 2026 01:30:00 GMT+11:00", "Sun 05 Apr 2026 03:30:00 GMT+10:00");
        // Stroom's own offsets, as the browser's are written.
        assertThat(AiGanttZoneOffsets.offset(660)).isEqualTo("+11:00");
        assertThat(AiGanttZoneOffsets.offset(-330)).isEqualTo("-05:30");
        assertThat(AiGanttZoneOffsets.offset(0)).isEqualTo("+00:00");
    }

    @Test
    void aPinnedTooltipsTimesEachHaveAButtonCopyingThemInUtcInStroomsOwnFormat() {
        // Asked for by the user 2026-11-30: to paste into a dashboard's expression filter.
        final AiGanttTooltips.Offsets sydney = new AiGanttTooltips.Offsets() {
            @Override
            public String ofZone(final String zoneId, final long wallClock) {
                return null;
            }

            @Override
            public String ofUser(final long wallClock) {
                return wallClock < MermaidGantt.wallClock(2026, 4, 5, 2, 0, 0, 0)
                        ? "+11:00"
                        : "+10:00";
            }
        };
        // Stroom's DateUtil.createNormalDateTimeString: milliseconds and Z, in UTC.
        assertThat(AiGanttTooltips.utcCopy(MermaidGantt.wallClock(2026, 11, 12, 14, 3, 22, 7), "GMT +11:00",
                sydney)).isEqualTo("2026-11-12T03:03:22.007Z");
        assertThat(AiGanttTooltips.utcCopy(MermaidGantt.wallClock(2026, 11, 12, 14, 3, 22, 0), "UTC", sydney))
                .isEqualTo("2026-11-12T14:03:22.000Z");
        assertThat(AiGanttTooltips.utcCopy(MermaidGantt.wallClock(2026, 1, 1, 1, 0, 0, 0), "GMT -05:30", sydney))
                .isEqualTo("2026-01-01T06:30:00.000Z");
        // Across a change of clocks: each by its own offset; a day back over midnight.
        assertThat(AiGanttTooltips.utcCopy(MermaidGantt.wallClock(2026, 4, 5, 1, 30, 0, 0), "GMT +11:00 / +10:00",
                sydney)).isEqualTo("2026-04-04T14:30:00.000Z");
        assertThat(AiGanttTooltips.utcCopy(MermaidGantt.wallClock(2026, 4, 5, 3, 30, 0, 0), "GMT +11:00 / +10:00",
                sydney)).isEqualTo("2026-04-04T17:30:00.000Z");
        // Its offset not known: none.
        assertThat(AiGanttTooltips.utcCopy(0, "GMT +11:00 / +10:00", AiGanttTooltips.NO_OFFSETS)).isNull();
        assertThat(AiGanttTooltips.utcCopy(0, "Mars/Olympus", sydney)).isNull();
        // No zone said: UTC.
        assertThat(AiGanttTooltips.utcCopy(MermaidGantt.wallClock(2026, 4, 5, 3, 30, 0, 0), null, sydney))
                .isEqualTo("2026-04-05T03:30:00.000Z");

        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    title Night shift (2026-04-05 00:00 \u2013 2026-04-05 06:00 (GMT +11:00 / +10:00))
                    Copying :a1, 2026-04-05 01:30:00, 2026-04-05 03:30:00
                    Paste :milestone, 2026-04-05 03:40:00, 0d
                """);
        final Task bar = gantt.getSections().getFirst().tasks().get(0);
        final Task marker = gantt.getSections().getFirst().tasks().get(1);
        final String button = "<button type=\"button\" class=\"" + AiGanttTooltips.COPY_CLASS + "\" "
                              + AiGanttTooltips.COPY_TEXT_ATTRIBUTE + "=\"";
        final String label = "\" title=\"" + AiGanttTooltips.COPY_UTC_LABEL + "\" aria-label=\""
                             + AiGanttTooltips.COPY_UTC_LABEL + "\"";
        // Pinned: the time shown in the chart's zone, its button just after it, copying it in UTC.
        final String pinned = AiGanttTooltips.pinned(bar, gantt, "ai-gantt-c1", sydney).asString();
        assertThat(pinned).contains(
                "Sun 05 Apr 2026 01:30:00 GMT+11:00&#8288;" + button + "2026-04-04T14:30:00.000Z" + label,
                "Sun 05 Apr 2026 03:30:00 GMT+10:00&#8288;" + button + "2026-04-04T17:30:00.000Z" + label);
        // The name's own button too, with no links, so the tooltip takes the focus for Tab to reach them.
        assertThat(pinned).contains("<b>Copying</b>&#8288;" + button + "Copying\" title=\""
                                    + AiGanttTooltips.COPY_LABEL + "\"", "tabindex=\"-1\"");
        assertThat(AiGanttTooltips.pinned(marker, gantt, "ai-gantt-c1", sydney).asString())
                .contains("Sun 05 Apr 2026 03:40:00 GMT+10:00&#8288;" + button + "2026-04-04T17:40:00.000Z");
        // Hovered: none.
        assertThat(AiGanttTooltips.task(bar, gantt, "ai-gantt-c1", sydney).asString())
                .doesNotContain(AiGanttTooltips.COPY_CLASS, "<button", AiGanttTooltips.COPYABLE_CLASS);
        // Where the offset isn't known: the time without a button.
        assertThat(AiGanttTooltips.pinned(bar, gantt, "ai-gantt-c1", AiGanttTooltips.NO_OFFSETS).asString())
                .doesNotContain(AiGanttTooltips.COPY_UTC_LABEL);
        assertThat(AiGanttTooltips.copies(task("s7"), GANTT, AiGanttTooltips.NO_OFFSETS)).containsOnlyKeys("From",
                "To");
    }

    @Test
    void aPinnedTooltipsCopyButtonsAreEachInALineThatShowsThemOnlyWhilePointedAtOrFocused() {
        // Asked for by the user 2026-11-30: each button shows only while the pointer is over its line (the name, or
        // that time's row) or the focus is in it (ask-stroom-ai.css), so each line holding one is marked.
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    title Night shift (2026-11-23 00:00 \u2013 2026-11-23 06:00 (UTC))
                    Copying :a1, 2026-11-23 01:30:00, 2026-11-23 03:30:00
                """);
        final Task bar = gantt.getSections().getFirst().tasks().getFirst();
        final String pinned = AiGanttTooltips.pinned(bar, gantt, "ai-gantt-c1", AiGanttTooltips.NO_OFFSETS)
                .asString();
        final String button = "&#8288;<button type=\"button\" class=\"" + AiGanttTooltips.COPY_CLASS + "\"";

        assertThat(pinned).contains("<div class=\"ai-gantt-tooltip-name " + AiGanttTooltips.COPYABLE_CLASS + "\">")
                .contains(AiGanttTooltips.COPYABLE_CLASS + "\">Mon 23 Nov 2026 01:30:00 UTC" + button)
                .contains(AiGanttTooltips.COPYABLE_CLASS + "\">Mon 23 Nov 2026 03:30:00 UTC" + button);
        // The name and its two times; not its duration, which has no button.
        assertThat(pinned.split(AiGanttTooltips.COPYABLE_CLASS, -1)).hasSize(4);
        assertThat(pinned.split("<button", -1)).hasSize(4);
    }

    @Test
    void aChartsOwnOffsetsGiveEachTimeItsOffsetAndItsUtcCopyWhateverTheViewersZone() {
        // Decided by the user 2026-11-30: the block carries each task's offsets across a change of clocks, so a
        // time in the repeated hour (02:00 to 03:00 on 2026-04-05 in Sydney) has its own, whoever views it.
        final AiGanttTooltips.Offsets london = new AiGanttTooltips.Offsets() {
            @Override
            public String ofZone(final String zoneId, final long wallClock) {
                return null;
            }

            @Override
            public String ofUser(final long wallClock) {
                return "+01:00";
            }
        };
        final AiGanttTooltips.Offsets sydneyGuess = new AiGanttTooltips.Offsets() {
            @Override
            public String ofZone(final String zoneId, final long wallClock) {
                return null;
            }

            @Override
            public String ofUser(final long wallClock) {
                // What the browser would guess for the repeated hour: the later offset.
                return "+10:00";
            }
        };
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    title Night shift (2026-04-05 00:00 \u2013 2026-04-05 06:00 (GMT +11:00 / +10:00))
                    Copying :a1, 2026-04-05 02:30:00, 2026-04-05 02:45:00
                    %% offset +11:00 +10:00
                    Paste :milestone, m1, 2026-04-05 02:35:00, 0d
                    %% offset +11:00
                    Old :o1, 2026-04-05 02:30:00, 2026-04-05 02:45:00
                """);
        final Task bar = gantt.getSections().getFirst().tasks().get(0);
        final Task marker = gantt.getSections().getFirst().tasks().get(1);
        final Task old = gantt.getSections().getFirst().tasks().get(2);
        for (final AiGanttTooltips.Offsets viewer : List.of(london, sydneyGuess, AiGanttTooltips.NO_OFFSETS)) {
            assertThat(AiGanttTooltips.lines(bar, gantt, false, viewer)).startsWith(
                    new Line("From", "Sun 05 Apr 2026 02:30:00 GMT+11:00"),
                    new Line("To", "Sun 05 Apr 2026 02:45:00 GMT+10:00"));
            assertThat(AiGanttTooltips.copies(bar, gantt, viewer)).containsOnly(
                    Map.entry("From", "2026-04-04T15:30:00.000Z"),
                    Map.entry("To", "2026-04-04T16:45:00.000Z"));
            assertThat(AiGanttTooltips.edgeLines(bar, false, AiGanttChart.zoneOf(gantt.getTitle()), viewer))
                    .startsWith(new Line("At", "Sun 05 Apr 2026 02:45:00 GMT+10:00"));
            assertThat(AiGanttTooltips.lines(marker, gantt, false, viewer))
                    .startsWith(new Line("At", "Sun 05 Apr 2026 02:35:00 GMT+11:00"));
            assertThat(AiGanttTooltips.copies(marker, gantt, viewer))
                    .containsOnly(Map.entry("At", "2026-04-04T15:35:00.000Z"));
        }
        // An older block's task, without them: as before, the viewer's zone's offset where it is one of the
        // chart's, else the chart's offsets and no copy.
        assertThat(AiGanttTooltips.lines(old, gantt, false, sydneyGuess))
                .startsWith(new Line("From", "Sun 05 Apr 2026 02:30:00 GMT+10:00"));
        assertThat(AiGanttTooltips.lines(old, gantt, false, london))
                .startsWith(new Line("From", "Sun 05 Apr 2026 02:30:00 GMT+11:00/+10:00"));
        assertThat(AiGanttTooltips.copies(old, gantt, london)).isEmpty();
    }

    @Test
    void aBarWhoseEndReadsEarlierOnTheClockGivesEachTimeItsOwnOffsetAndItsRealDuration() {
        // Decided by the user 2026-11-30: 02:45 +11:00 to 02:30 +10:00 as Sydney's clocks go back is 45 minutes.
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    title Night shift (2026-04-05 00:00 \u2013 2026-04-05 06:00 (GMT +11:00 / +10:00))
                    Across :a1, 2026-04-05 02:45:00, 2026-04-05 02:30:00
                    %% offset +11:00 +10:00
                """);
        final Task bar = gantt.getSections().getFirst().tasks().getFirst();

        assertThat(AiGanttTooltips.lines(bar, gantt, false, AiGanttTooltips.NO_OFFSETS)).startsWith(
                new Line("From", "Sun 05 Apr 2026 02:45:00 GMT+11:00"),
                new Line("To", "Sun 05 Apr 2026 02:30:00 GMT+10:00"),
                new Line("Duration", "45 min"));
        assertThat(AiGanttTooltips.copies(bar, gantt, AiGanttTooltips.NO_OFFSETS)).containsOnly(
                Map.entry("From", "2026-04-04T15:45:00.000Z"),
                Map.entry("To", "2026-04-04T16:30:00.000Z"));
        assertThat(AiGanttTooltips.lasted(bar, false)).isEqualTo("45 min");
    }

    @Test
    void aChartNamingNoZoneIsUtcInItsTooltipsWithItsTimesCopied() {
        // Decided by the user 2026-11-30, as the events table takes it.
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    title Night shift
                    Copying :a1, 2026-04-05 02:30:00, 2026-04-05 02:45:00
                """);
        final Task bar = gantt.getSections().getFirst().tasks().getFirst();
        assertThat(AiGanttTooltips.lines(bar, gantt, false, AiGanttTooltips.NO_OFFSETS)).startsWith(
                new Line("From", "Sun 05 Apr 2026 02:30:00 UTC"),
                new Line("To", "Sun 05 Apr 2026 02:45:00 UTC"));
        assertThat(AiGanttTooltips.copies(bar, gantt, AiGanttTooltips.NO_OFFSETS)).containsOnly(
                Map.entry("From", "2026-04-05T02:30:00.000Z"),
                Map.entry("To", "2026-04-05T02:45:00.000Z"));
        assertThat(AiGanttTooltips.pinned(bar, gantt, "ai-gantt-c1", AiGanttTooltips.NO_OFFSETS).asString())
                .contains(AiGanttTooltips.COPY_UTC_LABEL);
    }

    @Test
    void aDetailSaysTheEventsItStartsAndEndsAtAndWhatTheyWereOf() {
        assertThat(AiGanttTooltips.lines(task("s6"), GANTT)).containsExactly(
                new Line("From", "Mon 23 Nov 2026 09:20:00 UTC"),
                new Line("To", "Mon 23 Nov 2026 09:22:00 UTC"),
                new Line("Duration", "2 min"),
                new Line("Starts at", "Open-File \u00b7 Q3 report.docx"),
                new Line("Ends at", "Close-File \u00b7 Q3 report.docx - Word"),
                new Line(AiGanttTooltips.MADE_OF, "2 events"));
        // With nothing more known: when and how long only (chat 197, 2026-11-29: From and To on rows of their own),
        // both in full (the user, 2026-11-30); no zone where the chart says none.
        assertThat(AiGanttTooltips.lines(task("s7"), GANTT)).containsExactly(
                new Line("From", "Mon 23 Nov 2026 23:00:00 UTC"),
                new Line("To", "Tue 24 Nov 2026 01:30:00 UTC"),
                new Line("Duration", "2 h 30 min"));
    }

    @Test
    void aMarkerSaysWhenAndItsEventAndABarStillOpenSaysSo() {
        final List<Task> tasks = GANTT.getSections().getFirst().tasks();

        assertThat(AiGanttTooltips.lines(tasks.get(tasks.size() - 2), GANTT)).containsExactly(
                new Line("At", "Mon 23 Nov 2026 09:30:00 UTC"),
                new Line("Event", "Copy-File"));
        assertThat(AiGanttTooltips.lines(tasks.getLast(), GANTT)).contains(
                new Line("Duration", "no end, still open: at least 1 h"));
    }

    @Test
    void aBarsEndSaysItsEventWhenWhatItWasOfAndItsBar() {
        final Task detail = task("s6");

        assertThat(AiGanttTooltips.edgeLines(detail, true)).containsExactly(
                new Line("At", "Mon 23 Nov 2026 09:20:00 UTC"),
                new Line("Of", "Q3 report.docx"),
                new Line("Starts", "five.example"));
        assertThat(AiGanttTooltips.edge(detail, false, "ai-gantt-c2").asString())
                .contains("<b>Close-File</b>", "Q3 report.docx - Word", "Ends");
        // Where the block names no event, which end it is.
        assertThat(AiGanttTooltips.edge(task("s7"), true, "ai-gantt-c1").asString()).contains("<b>Start</b>");
    }

    @Test
    void theTooltipIsStroomsInfoTableWithASwatchOfItsColourAndEveryTextEscaped() {
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    R&D review :r1, 2026-11-23, 1d
                    %% level 1 |
                    %% about made by Q&A | 3 |  |
                """);
        final Task task = gantt.getSections().getFirst().tasks().getFirst();

        final String html = AiGanttTooltips.task(task, gantt, "ai-gantt-c3").asString();

        // A hover one: see-through, the pointer passing through it (chat 197, 2026-11-29).
        assertThat(html).startsWith("<div class=\"infoTable " + AiGanttTooltips.TOOLTIP_CLASS + " "
                                    + AiGanttTooltips.HOVER_CLASS + "\">")
                .contains("<rect class=\"ai-gantt-c3\"", "<b>R&amp;D review</b>",
                        "<td class=\"ai-gantt-tooltip-label\">Made of</td><td class=\"wrap\">3 events</td>")
                .doesNotContain("R&D", "Q&A", "About");
        // A colour's class can't break out of its attribute.
        assertThat(AiGanttTooltips.legend("a <b>", "\"><script>").asString())
                .contains("<b>a &lt;b&gt;</b>", "class=\"&quot;&gt;&lt;script&gt;\"").doesNotContain("<script>");
        // A legend item's: its whole text alone.
        assertThat(AiGanttTooltips.legend("Reviewing the quarterly finance mail archive", "ai-gantt-c1")
                .asString()).contains("<b>Reviewing the quarterly finance mail archive</b>")
                .doesNotContain("<table>");
    }

    @Test
    void aSpanWithChildrenSaysItsStretchAndItsActiveTimeAndHowItWasMadeInPlainWords() {
        // Chat 197 (2026-11-28): "Lasted 7 h 9 min" read as time spent, and "About: code: sharing pull request".
        final MermaidGantt gantt = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    Reviewing mailbox archive :a1, 2026-10-26 00:00:00, 2026-10-26 07:09:00
                    %% level 1 | | activity
                    %% about mail.pst accounts for all active time | 26 |  |  | 2520
                    pull request :m1, 2026-10-26 00:10:00, 2026-10-26 03:01:00
                    %% level 2 | a1 | theme
                    %% about Grouped in code: spans sharing pull request | 10 |  |  | 600
                    Outlook :s1, 2026-10-26 00:10:00, 2026-10-26 00:20:00
                    %% level 3 | m1 | focus session
                    %% about A window in focus | 2 |  |  | 600
                """);
        final List<Task> tasks = gantt.getSections().getFirst().tasks();

        assertThat(AiGanttTooltips.lines(tasks.get(0), gantt)).contains(new Line("Duration",
                "7 h 9 min (active 42 min)"));
        assertThat(AiGanttTooltips.lines(tasks.get(1), gantt)).contains(new Line("Duration",
                "2 h 51 min (active 10 min)"));
        // A span with no children: its length alone, its active time being all of it.
        assertThat(AiGanttTooltips.lines(tasks.get(2), gantt)).contains(new Line("Duration", "10 min"));
        // Its active time not known: its length alone.
        assertThat(AiGanttTooltips.lasted(tasks.get(0).withAbout(null), true)).isEqualTo("7 h 9 min");
    }

    @Test
    void aPinnedTooltipSaysEachLinkedEventOnceAsItsLinkAndAPlainLineWhereThereIsNone() {
        // Chat 197 (2026-11-29): "Start at" and "Start event" said the same thing.
        final List<Task> tasks = WITH_REFS.getSections().getFirst().tasks();

        final List<Line> pinned = AiGanttTooltips.lines(tasks.get(0), WITH_REFS, true);
        assertThat(pinned).extracting(Line::label).doesNotContain("Starts at", "Ends at");
        assertThat(AiGanttTooltips.pinned(tasks.get(0), WITH_REFS, "ai-gantt-c1").asString())
                .contains(">Start event<", ">End event<").doesNotContain(">Starts at<", ">Ends at<");
        // Only its end linked: its start a plain line, once.
        final List<Line> endOnly = AiGanttTooltips.lines(tasks.get(1), WITH_REFS, true);
        assertThat(endOnly).extracting(Line::label).doesNotContain("Ends at");
        // A marker linked: no plain Event line.
        assertThat(AiGanttTooltips.lines(tasks.get(2), WITH_REFS, true)).extracting(Line::label)
                .doesNotContain("Event");
    }

    @Test
    void aPinnedBarsCountOfEventsIsALinkToATableOfThemWhereTheChartNamesItsTable() {
        // Chat 197 (2026-11-29): "Events 11" became "11 events", opening the bar's events.
        final MermaidGantt withTable = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    %% table /outputs/timelines/pat/spans.csv
                    View mail (11 events) :s4, 2026-11-23 09:00:00, 2026-11-23 10:00:00
                    %% about  | 11 |  |
                    No id (1 event) :2026-11-23 09:00:00, 2026-11-23 10:00:00
                    %% about  | 1 |  |
                """);
        final List<Task> tasks = withTable.getSections().getFirst().tasks();

        assertThat(AiGanttTooltips.eventsLink(tasks.get(0), withTable)).isEqualTo(new AiGanttTooltips.EventLink(
                AiGanttTooltips.MADE_OF, "11 events", "?action=span-events&id=s4&count=11"));
        assertThat(AiGanttTooltips.pinned(tasks.get(0), withTable, "ai-gantt-c1").asString())
                .contains(">11 events</a>").doesNotContain("<td class=\"wrap\">11 events</td>");
        assertThat(AiGanttTooltips.lines(tasks.get(0), withTable, true)).extracting(Line::label)
                .doesNotContain(AiGanttTooltips.MADE_OF);
        // Hovering: plain.
        assertThat(AiGanttTooltips.lines(tasks.get(0), withTable)).contains(new Line(AiGanttTooltips.MADE_OF,
                "11 events"));
        // No id, or no table: plain too.
        assertThat(AiGanttTooltips.eventsLink(tasks.get(1), withTable)).isNull();
        assertThat(AiGanttTooltips.eventsLink(task("m1"), GANTT)).isNull();
        assertThat(AiGanttTooltips.eventCount(1)).isEqualTo("1 event");
    }

    @Test
    void containsSaysAChildsCountOnceWhereItsNameEndsInIt() {
        // Seen 2026-12-01: a bar's name ends in its count, as a chart draws it, and Contains added it again.
        final MermaidGantt counted = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    Mail & files (60 events) :a1, 2026-11-23 09:00:00, 2026-11-23 12:00:00
                    %% level 1 |
                    %% about  | 60 |  |
                    Outlook (42 events) :s1, 2026-11-23 09:00:00, 2026-11-23 09:30:00
                    %% level 2 | a1
                    %% about  | 42 |  |
                    Word (1 event) :s2, 2026-11-23 09:30:00, 2026-11-23 10:00:00
                    %% level 2 | a1
                """);
        final Task parent = counted.getSections().getFirst().tasks().getFirst();

        // Its count from the chart's about line; without one, the name's own count stays.
        assertThat(AiGanttTooltips.contained(parent, counted, false)).extracting(AiGanttTooltips::text)
                .containsExactly("Outlook (42 events)", "Word (1 event)");
        assertThat(AiGanttTooltips.contained(parent, counted, false)).extracting(AiGanttTooltips.Contained::name)
                .containsExactly("Outlook", "Word (1 event)");
    }

    @Test
    void containsListsEachChildOnALineWithItsCountOfEventsALinkToThemOnceItIsPinned() {
        // Asked for by the user 2026-11-30: in place of the children's names on one line.
        final MermaidGantt withTable = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    %% table /outputs/timelines/pat/spans.csv
                    Mail & files :a1, 2026-11-23 09:00:00, 2026-11-23 12:00:00
                    %% level 1 |
                    %% about  | 60 |  |
                    Outlook & inbox :s1, 2026-11-23 09:00:00, 2026-11-23 09:30:00
                    %% level 2 | a1
                    %% about  | 42 |  |
                    Word :s2, 2026-11-23 09:30:00, 2026-11-23 10:00:00
                    %% level 2 | a1
                    %% about  | 1 |  |
                    VPN :s3, 2026-11-23 10:00:00, 2026-11-23 11:00:00
                    %% level 2 | a1
                    %% about A period | 2 | Connect | Disconnect | | 17
                    Explorer :s4, 2026-11-23 11:00:00, 2026-11-23 11:30:00
                    %% level 2 | a1
                    Excel :s5, 2026-11-23 11:30:00, 2026-11-23 12:00:00
                    %% level 2 | a1
                    %% about  | 3 |  |
                """);
        final Task parent = withTable.getSections().getFirst().tasks().getFirst();

        // Hovered: each child's name and count, a period's of the events during it; past three, how many more.
        assertThat(AiGanttTooltips.contained(parent, withTable, false)).containsExactly(
                new AiGanttTooltips.Contained("Outlook & inbox", "(42 events)", null),
                new AiGanttTooltips.Contained("Word", "(1 event)", null),
                new AiGanttTooltips.Contained("VPN", "(17 events)", null),
                new AiGanttTooltips.Contained("and 2 more", null, null));
        final String hovered = AiGanttTooltips.task(parent, withTable, "ai-gantt-c1").asString();
        final String line = "<div class=\"" + AiGanttTooltips.CONTAINED_CLASS + "\">";
        assertThat(hovered).contains(">" + AiGanttTooltips.CONTAINS + "<",
                        line + "Outlook &amp; inbox (42 events)</div>", line + "and 2 more</div>")
                .doesNotContain("<a ", "Outlook & inbox");
        // Pinned: each count a link to that child's own events, as its own pinned tooltip's is.
        assertThat(AiGanttTooltips.contained(parent, withTable, true)).extracting(AiGanttTooltips.Contained::href)
                .containsExactly(AiGanttTooltips.eventsLink(withTable.getSections().getFirst().tasks().get(1),
                        withTable).href(), "?action=span-events&id=s2&count=1", "?action=span-events&id=s3&count=17",
                        null);
        assertThat(AiGanttTooltips.pinned(parent, withTable, "ai-gantt-c1").asString())
                .contains("Outlook &amp; inbox <a href=\"?action=span-events&amp;id=s1&amp;count=42\" class=\""
                          + AiGanttTooltips.LINK_CLASS + "\">(42 events)</a>");
        // A child with no count: its name alone; with a count but no link (no table): the count as text.
        assertThat(AiGanttTooltips.contained(task("a1"), GANTT, true)).containsExactly(
                new AiGanttTooltips.Contained("Searching", "(12 events)", null));
        final Task explorer = withTable.getSections().getFirst().tasks().get(4);
        assertThat(AiGanttTooltips.contained(AiGanttHierarchy.byId("a1", withTable), withTable, true))
                .extracting(AiGanttTooltips.Contained::name).doesNotContain(explorer.name());
        // A task with no children lists none; a pinned one with only its children's links can still take the focus.
        assertThat(AiGanttTooltips.contained(explorer, withTable, true)).isEmpty();
        final MermaidGantt linkedChild = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    %% table /outputs/timelines/pat/spans.csv
                    Parent :a1, 2026-11-23 09:00:00, 2026-11-23 12:00:00
                    %% level 1 |
                    Child :s1, 2026-11-23 09:00:00, 2026-11-23 09:30:00
                    %% level 2 | a1
                    %% about  | 4 |  |
                """);
        assertThat(AiGanttTooltips.pinned(linkedChild.getSections().getFirst().tasks().getFirst(), linkedChild,
                "ai-gantt-c1").asString()).contains("tabindex=\"-1\"", AiGanttTooltips.COPY_CLASS);
        // Its list of events is shown under the child's name, the pinned task's for its own.
        final Task pinned = linkedChild.getSections().getFirst().tasks().getFirst();
        assertThat(AiGanttInteraction.eventsName("s1", pinned, linkedChild)).isEqualTo("Child");
        assertThat(AiGanttInteraction.eventsName("a1", pinned, linkedChild)).isEqualTo("Parent");
        assertThat(AiGanttInteraction.eventsName("gone", pinned, linkedChild)).isEqualTo("Parent");
    }

    @Test
    void aPeriodsTooltipCountsTheEventsDuringItAndLinksToThem() {
        // Decided by the user 2026-11-29: a period (a VPN connect to its disconnect) is made of its start and end
        // events, linked as any bar's are, then a row of the events during it, as a link to the table of them all
        // (it said "Made of: 2 events" while the table listed 193).
        final MermaidGantt withTable = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    %% table /outputs/timelines/pat/spans.csv
                    Remote session on ns-gw01 :pr1, 2026-11-23 09:00:00, 2026-11-23 17:00:00
                    %% refs 7:1 | 7:9
                    %% about A period | 2 | Connect | Disconnect | | 193
                """);
        final Task period = withTable.getSections().getFirst().tasks().getFirst();

        assertThat(period.about().during()).isEqualTo(193);
        assertThat(AiGanttTooltips.eventsLink(period, withTable)).isEqualTo(new AiGanttTooltips.EventLink(
                AiGanttTooltips.DURING, "193 events during it", "?action=span-events&id=pr1&count=193"));
        final String pinned = AiGanttTooltips.pinned(period, withTable, "ai-gantt-c1").asString();
        assertThat(pinned).contains(">193 events during it</a>").doesNotContain(AiGanttTooltips.MADE_OF);
        assertThat(pinned.indexOf("Start event")).isLessThan(pinned.indexOf("193 events during it"));
        assertThat(pinned.indexOf("End event")).isLessThan(pinned.indexOf("193 events during it"));
        // Hovering: plain, in place of Made of.
        assertThat(AiGanttTooltips.lines(period, withTable)).contains(new Line(AiGanttTooltips.DURING,
                "193 events during it")).extracting(Line::label).doesNotContain(AiGanttTooltips.MADE_OF);
        assertThat(AiGanttTooltips.eventsDuring(1)).isEqualTo("1 event during it");
    }

    @Test
    void aPinnedTooltipHasAButtonCopyingItsWholeNameAndAHoverOneNone() {
        final List<Task> tasks = WITH_REFS.getSections().getFirst().tasks();

        assertThat(AiGanttTooltips.pinned(tasks.get(0), WITH_REFS, "ai-gantt-c1").asString())
                .contains("<button type=\"button\" class=\"" + AiGanttTooltips.COPY_CLASS + "\" "
                          + AiGanttTooltips.COPY_TEXT_ATTRIBUTE + "=\"")
                .contains("aria-label=\"Copy label\"")
                .doesNotContain(AiGanttTooltips.HOVER_CLASS);
        assertThat(AiGanttTooltips.task(tasks.get(0), WITH_REFS, "ai-gantt-c1").asString())
                .doesNotContain(AiGanttTooltips.COPY_CLASS);
        // Its name escaped in the attribute.
        final MermaidGantt odd = MermaidGanttParser.parse("""
                gantt
                    dateFormat YYYY-MM-DD HH:mm:ss
                    R&D review :r1, 2026-11-23 09:00:00, 2026-11-23 10:00:00
                    %% refs 1:2 |
                """);
        assertThat(AiGanttTooltips.pinned(odd.getSections().getFirst().tasks().getFirst(), odd, "c").asString())
                .contains(AiGanttTooltips.COPY_TEXT_ATTRIBUTE + "=\"R&amp;D review\"");
    }

    @Test
    void aHoverTooltipGoesAboveOrBelowTheRowPointedAtWhereThereIsMoreRoomHeldInsideTheChart() {
        // Chat 197 (2026-11-29): the tooltip hid the bars around the one pointed at.
        final AiGanttTooltips.Box chart = new AiGanttTooltips.Box(100, 700, 50, 950);

        // Near the top: below it, clear of it by the gap.
        final AiGanttTooltips.Placement top = AiGanttTooltips.placement(new AiGanttTooltips.Box(120, 140, 300, 400),
                chart, false);
        assertThat(top.above()).isFalse();
        assertThat(top.band()).isEqualTo(new AiGanttTooltips.Box(116, 144, 300, 400));
        // Near the bottom: above it.
        assertThat(AiGanttTooltips.placement(new AiGanttTooltips.Box(660, 680, 300, 400), chart, false).above())
                .isTrue();
        // Running off the left or right (a zoomed bar): its sides held inside the chart.
        assertThat(AiGanttTooltips.placement(new AiGanttTooltips.Box(300, 320, -200, 120), chart, false).band())
                .isEqualTo(new AiGanttTooltips.Box(296, 324, 50, 120));
        assertThat(AiGanttTooltips.placement(new AiGanttTooltips.Box(300, 320, 900, 1400), chart, false).band())
                .isEqualTo(new AiGanttTooltips.Box(296, 324, 900, 950));
        // Wholly right of it: at its right edge.
        assertThat(AiGanttTooltips.placement(new AiGanttTooltips.Box(300, 320, 1000, 1100), chart, false).band())
                .isEqualTo(new AiGanttTooltips.Box(296, 324, 950, 950));
    }

    @Test
    void aClickPinnedTooltipIsClearOfTheBarOrMarkerClickedNearEachEdge() {
        // Asked for by the user 2026-11-29: a pinned tooltip, beside what was clicked, hid it and those near it; and
        // a tooltip sat 1 to 2 pixels against a marker's diamond. A pinned tooltip is placed as a hover one is.
        final AiGanttTooltips.Box chart = new AiGanttTooltips.Box(100, 700, 50, 950);
        final double gap = AiGanttTooltips.MARKER_GAP;
        assertThat(gap).isGreaterThan(AiGanttTooltips.BAR_GAP);

        // A marker near the top (its diamond 10 pixels high): below it, clear of it by the marker's gap.
        final AiGanttTooltips.Placement nearTop = AiGanttTooltips.placement(new AiGanttTooltips.Box(105, 115, 495,
                505), chart, true);
        assertThat(nearTop.above()).isFalse();
        assertThat(nearTop.band()).isEqualTo(new AiGanttTooltips.Box(105 - gap, 115 + gap, 495, 505));
        // Near the bottom: above it.
        final AiGanttTooltips.Placement nearBottom = AiGanttTooltips.placement(new AiGanttTooltips.Box(685, 695,
                495, 505), chart, true);
        assertThat(nearBottom.above()).isTrue();
        assertThat(nearBottom.band().top()).isEqualTo(685 - gap);
        // Near the left and right edges: its sides at the marker, held inside the chart.
        assertThat(AiGanttTooltips.placement(new AiGanttTooltips.Box(400, 410, 45, 55), chart, true).band())
                .isEqualTo(new AiGanttTooltips.Box(400 - gap, 410 + gap, 50, 55));
        assertThat(AiGanttTooltips.placement(new AiGanttTooltips.Box(400, 410, 945, 955), chart, true).band())
                .isEqualTo(new AiGanttTooltips.Box(400 - gap, 410 + gap, 945, 950));
        // A bar clicked in the middle row: below it (as much room either side), never over its row.
        final AiGanttTooltips.Placement middle = AiGanttTooltips.placement(new AiGanttTooltips.Box(394, 406, 200,
                800), chart, false);
        assertThat(middle.above()).isFalse();
        assertThat(middle.band().top()).isLessThan(394);
        assertThat(middle.band().bottom()).isGreaterThan(406);
    }

    private static Task task(final String id) {
        return GANTT.getSections().getFirst().tasks().stream().filter(task -> id.equals(task.id())).findFirst()
                .orElseThrow();
    }
}
