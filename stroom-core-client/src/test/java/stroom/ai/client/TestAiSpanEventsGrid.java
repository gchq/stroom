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
import stroom.ai.shared.AiSpanEventField;
import stroom.ai.shared.AiSpanEventFilter;
import stroom.ai.shared.AiSpanEvents;
import stroom.ai.shared.GetAiSpanEventsRequest;
import stroom.query.api.Column;
import stroom.query.api.ColumnFilter;
import stroom.query.api.ColumnValueSelection;
import stroom.query.api.Sort.SortDirection;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class TestAiSpanEventsGrid {

    private static final List<AiSpanEventField> FIELDS = List.of(new AiSpanEventField("TIME", "Time"),
            new AiSpanEventField("EVENT", "Event"), new AiSpanEventField("TYPE", "Type"),
            new AiSpanEventField("HOST", "Host"), new AiSpanEventField("ACCOUNT", "Account"),
            new AiSpanEventField("OBJECT", "Object"), new AiSpanEventField("source", "Source"),
            new AiSpanEventField("StreamId", "Stream Id"), new AiSpanEventField("classified_by", "Classified by"));

    private static final AiSpanEvent LINKED = new AiSpanEvent(Map.of("TIME", "2026-10-23 01:10:00", "EVENT",
            "View <mail>"), "73369", "8");
    private static final AiSpanEvent UNLINKED = new AiSpanEvent(Map.of("TIME", "2026-10-23 01:20:00"), null, null);
    private static final AiGanttInteraction.EventsOf OF = new AiGanttInteraction.EventsOf("/t.csv", "s1",
            "View mail", 3, "GMT +11:00");

    @Test
    void theColumnsAreTheEventsFieldsTheTimesHeadingNamingTheirZone() {
        final AiSpanEventsGrid grid = grid();

        assertThat(grid.columns()).extracting(column -> column.getName())
                .containsExactly("Time (UTC)", "Event", "Type", "Host", "Account", "Object");
        assertThat(grid.zone("GMT +11:00")).isTrue();
        assertThat(grid.column(AiSpanEventColumn.TIME).getName()).isEqualTo("Time (GMT +11:00)");
        assertThat(grid.zone("GMT +11:00")).isFalse();
        assertThat(grid.zone(null)).isTrue();
        assertThat(AiSpanEventsGrid.fieldOf(grid.column(AiSpanEventColumn.HOST)))
                .isEqualTo(AiSpanEventColumn.HOST.getId());
    }

    @Test
    void theFilterRowIsHiddenUntilTheButtonShowsItAndItsFiltersApplyWhileHidden() {
        final AiSpanEventsGrid grid = grid();
        assertThat(grid.showFilters()).isFalse();
        assertThat(grid.filtersTitle()).isEqualTo("Show Column Filters");

        assertThat(grid.toggleFilters()).isTrue();
        assertThat(grid.showFilters()).isTrue();
        assertThat(grid.filtersTitle()).isEqualTo("Hide Column Filters");
        grid.filter(AiSpanEventColumn.HOST.getId(), ColumnFilter.builder().filter("ws").enabled(true).build());

        // Hidden again, as a dashboard table's: the filter typed in still applies.
        assertThat(grid.toggleFilters()).isFalse();
        assertThat(grid.filtersTitle()).isEqualTo("Show Column Filters");
        assertThat(grid.request(7, OF, 0, 100).getFilters()).singleElement().satisfies(filter -> {
            assertThat(filter.getColumn()).isEqualTo(AiSpanEventColumn.HOST.getId());
            assertThat(filter.getContains()).isEqualTo("ws");
        });
        // A new bar's grid starts hidden.
        assertThat(grid().showFilters()).isFalse();
    }

    @Test
    void oneColumnIsSortedAtATimeEitherWayOrNoneForTimeOrder() {
        final AiSpanEventsGrid grid = grid();
        assertThat(grid.request(7, OF, 0, 100).getSortColumn()).isNull();

        assertThat(grid.sort(AiSpanEventColumn.HOST.getId(), SortDirection.DESCENDING)).isTrue();
        assertThat(grid.sortColumn()).isEqualTo(AiSpanEventColumn.HOST.getId());
        assertThat(grid.sortDescending()).isTrue();
        assertThat(grid.sort(AiSpanEventColumn.HOST.getId(), SortDirection.DESCENDING)).isFalse();

        assertThat(grid.sort(AiSpanEventColumn.TIME.getId(), SortDirection.ASCENDING)).isTrue();
        assertThat(grid.column(AiSpanEventColumn.HOST).getSort()).isNull();
        final GetAiSpanEventsRequest request = grid.request(7, OF, 200, 100);
        assertThat(request.getSortColumn()).isEqualTo(AiSpanEventColumn.TIME.getId());
        assertThat(request.isSortDescending()).isFalse();
        assertThat(request.getPageRequest().getOffset()).isEqualTo(200);
        assertThat(request.getPageRequest().getLength()).isEqualTo(100);
        assertThat(request.getZone()).isEqualTo("GMT +11:00");
        assertThat(request.getTable()).isEqualTo("/t.csv");

        assertThat(grid.sort(AiSpanEventColumn.TIME.getId(), null)).isTrue();
        assertThat(grid.sortColumn()).isNull();
    }

    @Test
    void theFiltersOnAreTheEnabledTextsAndTheTicksLeavingValuesOut() {
        final AiSpanEventsGrid grid = grid();
        assertThat(grid.filter(AiSpanEventColumn.EVENT.getId(), new ColumnFilter(" ledger ", true))).isTrue();
        assertThat(grid.filter(AiSpanEventColumn.EVENT.getId(), new ColumnFilter(" ledger ", true))).isFalse();
        // Turned off by its button, or blank: not a filter.
        grid.filter(AiSpanEventColumn.HOST.getId(), new ColumnFilter("ws-1", false));
        grid.filter(AiSpanEventColumn.OBJECT.getId(), new ColumnFilter("  ", true));
        final ColumnValueSelection unticked = ColumnValueSelection.builder().values(Set.of("qq")).invert(true)
                .build();
        assertThat(grid.select(AiSpanEventColumn.ACCOUNT.getId(), unticked)).isTrue();
        // Every value ticked: not a filter.
        grid.select(AiSpanEventColumn.TYPE.getId(), ColumnValueSelection.builder().invert(true).build());

        assertThat(grid.filters()).containsExactly(
                new AiSpanEventFilter(AiSpanEventColumn.EVENT.getId(), "ledger", null),
                new AiSpanEventFilter(AiSpanEventColumn.ACCOUNT.getId(), null, unticked));
        // Sorting keeps them.
        grid.sort(AiSpanEventColumn.ACCOUNT.getId(), SortDirection.ASCENDING);
        assertThat(grid.request(7, OF, 0, 100).getFilters()).hasSize(2);
    }

    @Test
    void theNoteSaysHowManyThereAreHowManyPassTheFiltersAndWhyTimesAreInUtc() {
        assertThat(AiSpanEventsGrid.note(new AiSpanEvents(List.of(LINKED), 1_204, null)))
                .isEqualTo("1204 events.");
        assertThat(AiSpanEventsGrid.note(new AiSpanEvents(List.of(LINKED), 1, null))).isEqualTo("1 event.");
        assertThat(AiSpanEventsGrid.note(new AiSpanEvents(List.of(), List.of(LINKED), 1_204, 12, 0, "UTC",
                "The chart doesn't say its time zone, so times are in UTC.", null)))
                .isEqualTo("12 of 1204 events. The chart doesn't say its time zone, so times are in UTC.");
        assertThat(AiSpanEventsGrid.note(new AiSpanEvents(List.of(), List.of(), 4, 0, 0, "UTC", null, null)))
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
        assertThat(AiSpanEventsGrid.link(new AiSpanEvent(null, "0", "x"))).isNull();
    }

    @Test
    void aPagesColumnsBecomeTheGridsTheDefaultSixShownTheOthersHidden() {
        // Decided by the user 2026-11-30: every column of the events can be shown, the six by default.
        final AiSpanEventsGrid grid = grid();
        grid.zone("GMT +11:00");

        assertThat(grid.setAvailable(FIELDS)).isTrue();
        assertThat(grid.setAvailable(FIELDS)).isFalse();
        // A bar with none (for a reason) keeps the grid's.
        assertThat(grid.setAvailable(List.of())).isFalse();
        assertThat(grid.columns()).extracting(Column::getName)
                .containsExactly("Time (GMT +11:00)", "Event", "Type", "Host", "Account", "Object");
        assertThat(grid.options()).extracting(AiSpanEventsGrid.ColumnOption::id, AiSpanEventsGrid.ColumnOption::name,
                AiSpanEventsGrid.ColumnOption::shown).containsExactly(
                tuple("TIME", "Time", true), tuple("EVENT", "Event", true), tuple("TYPE", "Type", true),
                tuple("HOST", "Host", true), tuple("ACCOUNT", "Account", true), tuple("OBJECT", "Object", true),
                tuple("source", "Source", false), tuple("StreamId", "Stream Id", false),
                tuple("classified_by", "Classified by", false));
        assertThat(grid.width("TIME")).isEqualTo(AiSpanEventsGrid.TIME_WIDTH);
        assertThat(grid.width("source")).isEqualTo(AiSpanEventsGrid.COLUMN_WIDTH);
    }

    @Test
    void anyColumnIsShownMovedSortedAndFilteredTheLastShownKept() {
        final AiSpanEventsGrid grid = grid();
        grid.setAvailable(FIELDS);

        assertThat(grid.show("source", true)).isTrue();
        assertThat(grid.show("source", true)).isFalse();
        assertThat(grid.move("source", -1)).isTrue();
        assertThat(grid.move("TIME", -1)).isFalse();
        assertThat(grid.shownIds()).containsExactly("TIME", "EVENT", "TYPE", "HOST", "ACCOUNT", "source", "OBJECT");
        assertThat(grid.sort("source", SortDirection.ASCENDING)).isTrue();
        grid.select("source", ColumnValueSelection.builder().values(Set.of("Proxy")).invert(true).build());
        final GetAiSpanEventsRequest request = grid.request(7, OF, 0, 100);
        assertThat(request.getSortColumn()).isEqualTo("source");
        assertThat(request.getFilters()).extracting(AiSpanEventFilter::getColumn).containsExactly("source");
        // A column the events don't have is none of the grid's.
        assertThat(grid.show("nowhere", true)).isFalse();
        assertThat(grid.sort("nowhere", SortDirection.ASCENDING)).isFalse();

        for (final String id : List.of("TIME", "EVENT", "TYPE", "HOST", "ACCOUNT", "source")) {
            assertThat(grid.show(id, false)).as(id).isTrue();
        }
        // At least one column stays shown, and the popup says it can't be hidden.
        assertThat(grid.show("OBJECT", false)).isFalse();
        assertThat(grid.shownIds()).containsExactly("OBJECT");
        assertThat(grid.options().get(0)).isEqualTo(new AiSpanEventsGrid.ColumnOption("OBJECT", "Object", true,
                false, false, false));
    }

    @Test
    void aColumnHiddenHasItsFiltersAndSortClearedTheOthersKept() {
        // Chosen 2026-11-30: cleared, so no filter applies unseen.
        final AiSpanEventsGrid grid = grid();
        grid.setAvailable(FIELDS);
        grid.filter(AiSpanEventColumn.HOST.getId(), new ColumnFilter("ws", true));
        grid.filter(AiSpanEventColumn.EVENT.getId(), new ColumnFilter("view", true));
        grid.sort(AiSpanEventColumn.HOST.getId(), SortDirection.DESCENDING);
        assertThat(grid.takeCleared()).isFalse();

        assertThat(grid.show(AiSpanEventColumn.HOST.getId(), false)).isTrue();

        assertThat(grid.takeCleared()).isTrue();
        assertThat(grid.takeCleared()).isFalse();
        assertThat(grid.sortColumn()).isNull();
        assertThat(grid.filters()).extracting(AiSpanEventFilter::getColumn)
                .containsExactly(AiSpanEventColumn.EVENT.getId());
        // Shown again, it has none.
        grid.show(AiSpanEventColumn.HOST.getId(), true);
        assertThat(grid.column(AiSpanEventColumn.HOST).getColumnFilter()).isNull();
    }

    @Test
    void theChoiceAndWidthsAreRememberedForTheNextDialogInAnyChatAndResetToTheDefaults() {
        final FakeStore store = new FakeStore();
        final AiSpanEventsGrid grid = new AiSpanEventsGrid(new AiSpanEventColumnChoice(store));
        grid.setAvailable(FIELDS);
        grid.show("source", true);
        grid.show(AiSpanEventColumn.TYPE.getId(), false);
        grid.move("source", -1);
        grid.resize("source", 90);
        // A width the user gives a column is kept, and only theirs.
        grid.resize("nowhere", 90);

        final AiSpanEventsGrid next = new AiSpanEventsGrid(new AiSpanEventColumnChoice(store));
        next.setAvailable(FIELDS);
        assertThat(next.shownIds()).containsExactly("TIME", "EVENT", "HOST", "ACCOUNT", "source", "OBJECT");
        assertThat(next.width("source")).isEqualTo(90);
        assertThat(next.width("nowhere")).isEqualTo(AiSpanEventsGrid.COLUMN_WIDTH);

        next.reset();
        assertThat(next.shownIds()).containsExactly("TIME", "EVENT", "TYPE", "HOST", "ACCOUNT", "OBJECT");
        assertThat(next.width("source")).isEqualTo(AiSpanEventsGrid.COLUMN_WIDTH);
        assertThat(store.values).isEmpty();
        final AiSpanEventsGrid after = new AiSpanEventsGrid(new AiSpanEventColumnChoice(store));
        after.setAvailable(FIELDS);
        assertThat(after.shownIds()).containsExactly("TIME", "EVENT", "TYPE", "HOST", "ACCOUNT", "OBJECT");
    }

    @Test
    void blockedStorageLeavesTheDefaultsAndTheGridWorking() {
        final AiSpanEventsGrid grid = new AiSpanEventsGrid(new AiSpanEventColumnChoice(new BlockedStore()));
        grid.setAvailable(FIELDS);

        assertThat(grid.shownIds()).containsExactly("TIME", "EVENT", "TYPE", "HOST", "ACCOUNT", "OBJECT");
        assertThat(grid.show("source", true)).isTrue();
        grid.resize("source", 90);
        assertThat(grid.width("source")).isEqualTo(90);
        grid.reset();
        assertThat(grid.shownIds()).containsExactly("TIME", "EVENT", "TYPE", "HOST", "ACCOUNT", "OBJECT");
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
    void anEventsValueInAColumnIsByItsId() {
        assertThat(LINKED.get("EVENT")).isEqualTo("View <mail>");
        assertThat(LINKED.get(AiSpanEventColumn.EVENT)).isEqualTo("View <mail>");
        assertThat(LINKED.getTime()).isEqualTo("2026-10-23 01:10:00");
        assertThat(LINKED.get("source")).isNull();
    }

    @Test
    void aClickOnTheChartsEmptyAreaClosesThePinnedTooltip() {
        // Chat 197 (2026-11-29).
        assertThat(AiGanttInteraction.closesPinned(false, false, true)).isTrue();
        assertThat(AiGanttInteraction.closesPinned(true, false, true)).isFalse();
        assertThat(AiGanttInteraction.closesPinned(false, true, true)).isFalse();
        assertThat(AiGanttInteraction.closesPinned(false, false, false)).isFalse();
    }

    private static AiSpanEventsGrid grid() {
        return new AiSpanEventsGrid(new AiSpanEventColumnChoice(new FakeStore()));
    }


    // --------------------------------------------------------------------------------


    // The browser's local storage, as a map.
    static final class FakeStore implements AiSpanEventColumnChoice.Store {

        final Map<String, String> values = new HashMap<>();

        @Override
        public String get(final String key) {
            return values.get(key);
        }

        @Override
        public void set(final String key, final String value) {
            if (value == null) {
                values.remove(key);
            } else {
                values.put(key, value);
            }
        }
    }


    // --------------------------------------------------------------------------------


    // Blocked local storage (e.g. a private window's): every read and write throws.
    static final class BlockedStore implements AiSpanEventColumnChoice.Store {

        @Override
        public String get(final String key) {
            throw new IllegalStateException("blocked");
        }

        @Override
        public void set(final String key, final String value) {
            throw new IllegalStateException("blocked");
        }
    }
}
