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

import stroom.ai.shared.AiSpanEvent;
import stroom.ai.shared.AiSpanEvents;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestAiSpanEventsTable {

    private static final AiSpanEvent LINKED = new AiSpanEvent("2026-10-23T01:10:00.000Z", "View <mail>",
            "Read-File", "ws-1", "qq", "\\\\fs01\\mail.pst", "73369", "8");
    private static final AiSpanEvent UNLINKED = new AiSpanEvent("2026-10-23T01:20:00Z", "Edit Ledger", null,
            "ws-1", null, null, null, null);

    @Test
    void eachEventIsARowWithItsKeyDetailsAndALinkOpeningItInStroom() {
        // Chat 197 (2026-11-29): a bar's events in a table, each opening as the chart's markers do.
        final String html = AiSpanEventsTable.html(new AiSpanEvents(List.of(LINKED, UNLINKED), 2, null)).asString();

        assertThat(html).contains("<th>Time (UTC)</th>", "<th>Event</th>", "<th>Account</th>", "<th>Open</th>")
                .contains("<td>2026-10-23 01:10:00</td><td>View &lt;mail&gt;</td><td>Read-File</td><td>ws-1</td>"
                          + "<td>qq</td><td>\\\\fs01\\mail.pst</td>")
                .contains("<a class=\"" + AiSpanEventsTable.LINK_CLASS
                          + "\" href=\"?action=open-stream&amp;id=73369&amp;recordNo=8\">73369:8</a>")
                .contains("<td>2026-10-23 01:20:00</td><td>Edit Ledger</td><td></td><td>ws-1</td><td></td><td></td>"
                          + "<td></td></tr>")
                .contains("2 events, in time order.")
                .doesNotContain("<mail>");
        assertThat(AiSpanEventsTable.link(LINKED)).isEqualTo(ChatLinks.openStreamLink(73369, 8));
        assertThat(ChatLinks.openStreamTarget(AiSpanEventsTable.link(LINKED)))
                .isEqualTo(new ChatLinks.StreamTarget(73369, 8L));
        assertThat(AiSpanEventsTable.link(UNLINKED)).isNull();
        assertThat(AiSpanEventsTable.link(new AiSpanEvent(null, null, null, null, null, null, "0", "x"))).isNull();
    }

    @Test
    void aCappedListSaysHowManyThereAreAndNoneSaysWhy() {
        assertThat(AiSpanEventsTable.note(new AiSpanEvents(List.of(LINKED), 1_204, null)))
                .isEqualTo("First 1 of 1204 events, in time order.");
        assertThat(AiSpanEventsTable.note(new AiSpanEvents(List.of(LINKED), 1, null)))
                .isEqualTo("1 event, in time order.");
        final String none = AiSpanEventsTable.html(new AiSpanEvents(List.of(), 0, "No events of s9 are in it."))
                .asString();
        assertThat(none).contains("No events of s9 are in it.").doesNotContain("<table");
        assertThat(AiSpanEventsTable.note(new AiSpanEvents(List.of(), 0, null))).isEqualTo("No events.");
        assertThat(AiSpanEventsPresenter.caption(new AiGanttInteraction.EventsOf("/t.csv", "s1", "View mail", 3),
                new AiSpanEvents(List.of(LINKED), 3, null))).isEqualTo("Events of View mail: 3 events");
    }

    @Test
    void aClickOnTheChartsEmptyAreaClosesThePinnedTooltip() {
        // Chat 197 (2026-11-29).
        assertThat(AiGanttInteraction.closesPinned(false, false, true)).isTrue();
        assertThat(AiGanttInteraction.closesPinned(true, false, true)).isFalse();
        assertThat(AiGanttInteraction.closesPinned(false, true, true)).isFalse();
        assertThat(AiGanttInteraction.closesPinned(false, false, false)).isFalse();
    }
}
