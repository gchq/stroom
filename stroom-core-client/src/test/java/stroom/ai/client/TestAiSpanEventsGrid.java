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
import stroom.ai.shared.AiSpanEventColumn;
import stroom.ai.shared.AiSpanEventFilter;
import stroom.ai.shared.AiSpanEvents;
import stroom.ai.shared.GetAiSpanEventsRequest;
import stroom.query.api.ColumnFilter;
import stroom.query.api.ColumnValueSelection;
import stroom.query.api.Sort.SortDirection;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TestAiSpanEventsGrid {

    private static final AiSpanEvent LINKED = new AiSpanEvent("2026-10-23 01:10:00", "View <mail>",
            "Read-File", "ws-1", "qq", "\\\\fs01\\mail.pst", "73369", "8");
    private static final AiSpanEvent UNLINKED = new AiSpanEvent("2026-10-23 01:20:00", "Edit Ledger", null,
            "ws-1", null, null, null, null);
    private static final AiGanttInteraction.EventsOf OF = new AiGanttInteraction.EventsOf("/t.csv", "s1",
            "View mail", 3, "GMT +11:00");

    @Test
    void theColumnsAreTheEventsFieldsTheTimesHeadingNamingTheirZone() {
        final AiSpanEventsGrid grid = new AiSpanEventsGrid();

        assertThat(grid.columns()).extracting(column -> column.getName())
                .containsExactly("Time (UTC)", "Event", "Type", "Host", "Account", "Object");
        assertThat(grid.zone("GMT +11:00")).isTrue();
        assertThat(grid.column(AiSpanEventColumn.TIME).getName()).isEqualTo("Time (GMT +11:00)");
        assertThat(grid.zone("GMT +11:00")).isFalse();
        assertThat(grid.zone(null)).isTrue();
        assertThat(AiSpanEventsGrid.fieldOf(grid.column(AiSpanEventColumn.HOST))).isEqualTo(AiSpanEventColumn.HOST);
    }

    @Test
    void theFilterRowIsHiddenUntilTheButtonShowsItAndItsFiltersApplyWhileHidden() {
        final AiSpanEventsGrid grid = new AiSpanEventsGrid();
        assertThat(grid.showFilters()).isFalse();
        assertThat(grid.filtersTitle()).isEqualTo("Show Column Filters");

        assertThat(grid.toggleFilters()).isTrue();
        assertThat(grid.showFilters()).isTrue();
        assertThat(grid.filtersTitle()).isEqualTo("Hide Column Filters");
        grid.filter(AiSpanEventColumn.HOST, ColumnFilter.builder().filter("ws").enabled(true).build());

        // Hidden again, as a dashboard table's: the filter typed in still applies.
        assertThat(grid.toggleFilters()).isFalse();
        assertThat(grid.filtersTitle()).isEqualTo("Show Column Filters");
        assertThat(grid.request(7, OF, 0, 100).getFilters()).singleElement().satisfies(filter -> {
            assertThat(filter.getColumn()).isEqualTo(AiSpanEventColumn.HOST);
            assertThat(filter.getContains()).isEqualTo("ws");
        });
        // A new bar's grid starts hidden.
        assertThat(new AiSpanEventsGrid().showFilters()).isFalse();
    }

    @Test
    void oneColumnIsSortedAtATimeEitherWayOrNoneForTimeOrder() {
        final AiSpanEventsGrid grid = new AiSpanEventsGrid();
        assertThat(grid.request(7, OF, 0, 100).getSortColumn()).isNull();

        assertThat(grid.sort(AiSpanEventColumn.HOST, SortDirection.DESCENDING)).isTrue();
        assertThat(grid.sortColumn()).isEqualTo(AiSpanEventColumn.HOST);
        assertThat(grid.sortDescending()).isTrue();
        assertThat(grid.sort(AiSpanEventColumn.HOST, SortDirection.DESCENDING)).isFalse();

        assertThat(grid.sort(AiSpanEventColumn.TIME, SortDirection.ASCENDING)).isTrue();
        assertThat(grid.column(AiSpanEventColumn.HOST).getSort()).isNull();
        final GetAiSpanEventsRequest request = grid.request(7, OF, 200, 100);
        assertThat(request.getSortColumn()).isEqualTo(AiSpanEventColumn.TIME);
        assertThat(request.isSortDescending()).isFalse();
        assertThat(request.getPageRequest().getOffset()).isEqualTo(200);
        assertThat(request.getPageRequest().getLength()).isEqualTo(100);
        assertThat(request.getZone()).isEqualTo("GMT +11:00");
        assertThat(request.getTable()).isEqualTo("/t.csv");

        assertThat(grid.sort(AiSpanEventColumn.TIME, null)).isTrue();
        assertThat(grid.sortColumn()).isNull();
    }

    @Test
    void theFiltersOnAreTheEnabledTextsAndTheTicksLeavingValuesOut() {
        final AiSpanEventsGrid grid = new AiSpanEventsGrid();
        assertThat(grid.filter(AiSpanEventColumn.EVENT, new ColumnFilter(" ledger ", true))).isTrue();
        assertThat(grid.filter(AiSpanEventColumn.EVENT, new ColumnFilter(" ledger ", true))).isFalse();
        // Turned off by its button, or blank: not a filter.
        grid.filter(AiSpanEventColumn.HOST, new ColumnFilter("ws-1", false));
        grid.filter(AiSpanEventColumn.OBJECT, new ColumnFilter("  ", true));
        final ColumnValueSelection unticked = ColumnValueSelection.builder().values(Set.of("qq")).invert(true)
                .build();
        assertThat(grid.select(AiSpanEventColumn.ACCOUNT, unticked)).isTrue();
        // Every value ticked: not a filter.
        grid.select(AiSpanEventColumn.TYPE, ColumnValueSelection.builder().invert(true).build());

        assertThat(grid.filters()).containsExactly(
                new AiSpanEventFilter(AiSpanEventColumn.EVENT, "ledger", null),
                new AiSpanEventFilter(AiSpanEventColumn.ACCOUNT, null, unticked));
        // Sorting keeps them.
        grid.sort(AiSpanEventColumn.ACCOUNT, SortDirection.ASCENDING);
        assertThat(grid.request(7, OF, 0, 100).getFilters()).hasSize(2);
    }

    @Test
    void theNoteSaysHowManyThereAreHowManyPassTheFiltersAndWhyTimesAreInUtc() {
        assertThat(AiSpanEventsGrid.note(new AiSpanEvents(List.of(LINKED), 1_204, null)))
                .isEqualTo("1204 events.");
        assertThat(AiSpanEventsGrid.note(new AiSpanEvents(List.of(LINKED), 1, null))).isEqualTo("1 event.");
        assertThat(AiSpanEventsGrid.note(new AiSpanEvents(List.of(LINKED), 1_204, 12, 0, "UTC",
                "The chart doesn't say its time zone, so times are in UTC.", null)))
                .isEqualTo("12 of 1204 events. The chart doesn't say its time zone, so times are in UTC.");
        assertThat(AiSpanEventsGrid.note(new AiSpanEvents(List.of(), 4, 0, 0, "UTC", null, null)))
                .isEqualTo("0 of 4 events.");
        assertThat(AiSpanEventsGrid.note(new AiSpanEvents(List.of(), 0, "No events of s9 are in it.")))
                .isEqualTo("No events of s9 are in it.");
        assertThat(AiSpanEventsGrid.note(new AiSpanEvents(List.of(), 0, null))).isEqualTo("No events.");
        assertThat(AiSpanEventsPresenter.caption(OF)).isEqualTo("Events of View mail: 3 events");
    }

    @Test
    void anEventInStroomHasALinkOpeningIt() {
        assertThat(AiSpanEventsGrid.link(LINKED)).isEqualTo(ChatLinks.openStreamLink(73369, 8));
        assertThat(ChatLinks.openStreamTarget(AiSpanEventsGrid.link(LINKED)))
                .isEqualTo(new ChatLinks.StreamTarget(73369, 8L));
        assertThat(AiSpanEventsGrid.link(UNLINKED)).isNull();
        assertThat(AiSpanEventsGrid.link(new AiSpanEvent(null, null, null, null, null, null, "0", "x"))).isNull();
    }

    @Test
    void aChartsZoneIsReadFromItsTitlesNote() {
        assertThat(AiGanttChart.zoneOf("What pat did (2026-10-23 00:00 – 2026-10-31 00:00 (GMT +10:00 / "
                                       + "+11:00))")).isEqualTo("GMT +10:00 / +11:00");
        assertThat(AiGanttChart.zoneOf("What pat did (incomplete) (2026-10-23 00:00 – 2026-10-31 00:00 "
                                       + "(UTC))")).isEqualTo("UTC");
        assertThat(AiGanttChart.zoneOf("What pat did (times in Australia/Canberra) (incomplete)"))
                .isEqualTo("Australia/Canberra");
        assertThat(AiGanttChart.zoneOf("What pat did")).isNull();
        assertThat(AiGanttChart.zoneOf(null)).isNull();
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
