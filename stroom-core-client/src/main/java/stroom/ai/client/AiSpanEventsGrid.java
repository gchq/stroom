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
import stroom.query.api.Column;
import stroom.query.api.ColumnFilter;
import stroom.query.api.ColumnValueSelection;
import stroom.query.api.Sort;
import stroom.query.api.Sort.SortDirection;
import stroom.util.shared.PageRequest;

import java.util.ArrayList;
import java.util.List;

/// What the grid of a bar's events ([AiSpanEventsPresenter]) shows and asks for (asked for by the user 2026-11-29:
/// a paged, sortable, filterable grid, as a dashboard table): a column an event's field ([AiSpanEventColumn]), each
/// as a dashboard table's column (Stroom's own [Column], its sort, its text filter and its ticked values), one
/// sorted at a time, the row of their text filters hidden until the filter button shows it; the request of a page
/// of them, the note of how many there are, and each event's link. Plain Java, so it can be tested; the browser's
/// side is the presenter's.
final class AiSpanEventsGrid {

    /// The events a page shows.
    static final int PAGE_SIZE = 100;
    /// The class of an event's link.
    static final String LINK_CLASS = "ai-span-events-link";
    /// The heading of the column of the events' links.
    static final String OPEN_HEADING = "Open";
    /// The filter button's tooltip while the filter row is hidden, as a dashboard table's.
    static final String SHOW_FILTERS = "Show Column Filters";
    /// The filter button's tooltip while the filter row is shown, as a dashboard table's.
    static final String HIDE_FILTERS = "Hide Column Filters";

    private static final String UTC = "UTC";

    private final List<Column> columns = new ArrayList<>();
    private boolean showFilters;

    /// Makes the grid's columns, none sorted (time order) or filtered, the times' heading in UTC until a page says
    /// its zone.
    AiSpanEventsGrid() {
        for (final AiSpanEventColumn column : AiSpanEventColumn.values()) {
            columns.add(Column.builder()
                    .id(column.name())
                    .name(heading(column, UTC))
                    .build());
        }
    }

    /// Shows the row of the columns' text filters, or hides it, as a dashboard table's filter button does: hidden,
    /// the filters typed in it still apply.
    ///
    /// @return True if the row is now shown.
    boolean toggleFilters() {
        showFilters = !showFilters;
        return showFilters;
    }

    /// @return True if the row of the columns' text filters is shown (hidden until the filter button shows it).
    boolean showFilters() {
        return showFilters;
    }

    /// @return The filter button's tooltip: what a click on it does.
    String filtersTitle() {
        return showFilters
                ? HIDE_FILTERS
                : SHOW_FILTERS;
    }

    /// @return The columns, in the grid's order.
    List<Column> columns() {
        return columns;
    }

    /// @param column An event's field.
    /// @return Its column as the grid holds it now.
    Column column(final AiSpanEventColumn column) {
        return columns.get(column.ordinal());
    }

    /// @param column A column of the grid.
    /// @return The event's field it shows, or null if it isn't one of the grid's.
    static AiSpanEventColumn fieldOf(final Column column) {
        if (column == null) {
            return null;
        }
        for (final AiSpanEventColumn field : AiSpanEventColumn.values()) {
            if (field.name().equals(column.getId())) {
                return field;
            }
        }
        return null;
    }

    /// Sorts by a column, in place of the one sorted by before; or by none (time order).
    ///
    /// @param field     The column's field.
    /// @param direction The direction, or null for none.
    /// @return True if the sort changed.
    boolean sort(final AiSpanEventColumn field, final SortDirection direction) {
        final Sort before = column(field).getSort();
        if (direction == null
                ? before == null
                : before != null && before.getDirection() == direction) {
            return false;
        }
        for (int i = 0; i < columns.size(); i++) {
            final Column column = columns.get(i);
            final Sort sort = i == field.ordinal() && direction != null
                    ? new Sort(0, direction)
                    : null;
            if (sort != null || column.getSort() != null) {
                columns.set(i, copy(column).sort(sort).build());
            }
        }
        return true;
    }

    /// @param field  A column's field.
    /// @param filter Its text filter (as a dashboard table's filter cell gives it), or null for none.
    /// @return True if it changed.
    boolean filter(final AiSpanEventColumn field, final ColumnFilter filter) {
        final Column column = column(field);
        if (same(column.getColumnFilter(), filter)) {
            return false;
        }
        // In place, so the filter cell typed in isn't drawn again.
        column.setColumnFilter(filter);
        return true;
    }

    /// @param field     A column's field.
    /// @param selection Its ticked values (as a dashboard table's list of values gives them), or null for all.
    /// @return True if they changed.
    boolean select(final AiSpanEventColumn field, final ColumnValueSelection selection) {
        final Column column = column(field);
        if (same(column.getColumnValueSelection(), selection)) {
            return false;
        }
        column.setColumnValueSelection(selection);
        return true;
    }

    /// @param zone The zone a page's times are in, as it says it (e.g. `GMT +11:00`), or null for UTC.
    /// @return True if the times' heading changed to name it.
    boolean zone(final String zone) {
        final Column time = column(AiSpanEventColumn.TIME);
        final String heading = heading(AiSpanEventColumn.TIME, zone == null
                ? UTC
                : zone);
        if (heading.equals(time.getName())) {
            return false;
        }
        columns.set(AiSpanEventColumn.TIME.ordinal(), copy(time).name(heading).build());
        return true;
    }

    /// @return The column sorted by, or null for none (time order).
    AiSpanEventColumn sortColumn() {
        for (final Column column : columns) {
            if (column.getSort() != null) {
                return fieldOf(column);
            }
        }
        return null;
    }

    /// @return True if the column sorted by is sorted last first.
    boolean sortDescending() {
        final AiSpanEventColumn sorted = sortColumn();
        return sorted != null && column(sorted).getSort().getDirection() == SortDirection.DESCENDING;
    }

    /// @return The columns' filters that are on: a text filter that is enabled and not blank, and ticked values
    /// that leave some out.
    List<AiSpanEventFilter> filters() {
        final List<AiSpanEventFilter> filters = new ArrayList<>();
        for (final Column column : columns) {
            final ColumnFilter text = column.getColumnFilter();
            final String contains = text != null && text.isEnabled() && text.getFilter() != null
                                    && !text.getFilter().trim().isEmpty()
                    ? text.getFilter().trim()
                    : null;
            final ColumnValueSelection selection = column.getColumnValueSelection() != null
                                                   && column.getColumnValueSelection().isEnabled()
                    ? column.getColumnValueSelection()
                    : null;
            if (contains != null || selection != null) {
                filters.add(new AiSpanEventFilter(fieldOf(column), contains, selection));
            }
        }
        return filters;
    }

    /// @param chatId The chat.
    /// @param of     The bar: its chart's table, id and the chart's zone.
    /// @param start  The first event of the page.
    /// @param length How many the page shows.
    /// @return The request of the page, sorted and filtered as the grid is.
    GetAiSpanEventsRequest request(final int chatId,
                                   final AiGanttInteraction.EventsOf of,
                                   final int start,
                                   final int length) {
        return new GetAiSpanEventsRequest(chatId, of.table(), of.id(), of.zone(), new PageRequest(start, length),
                sortColumn(), sortDescending(), filters());
    }

    /// @param field A column's field.
    /// @param zone  The zone the times are in, as it is said.
    /// @return The column's heading: the times' with their zone, e.g. "Time (GMT +11:00)".
    static String heading(final AiSpanEventColumn field, final String zone) {
        return field == AiSpanEventColumn.TIME
                ? field.getHeading() + " (" + zone + ")"
                : field.getHeading();
    }

    /// @param events A page of a bar's events.
    /// @return How many there are, "12 events", or how many pass the filters of them, "3 of 12 events"; then why
    /// the times are in UTC where they aren't the chart's; or why there are none.
    static String note(final AiSpanEvents events) {
        if (events.getTotal() == 0) {
            return events.getMessage() == null
                    ? "No events."
                    : events.getMessage();
        }
        final String count = events.getFiltered() < events.getTotal()
                ? events.getFiltered() + " of " + AiGanttTooltips.eventCount(events.getTotal())
                : AiGanttTooltips.eventCount(events.getTotal());
        return events.getZoneNote() == null
                ? count + "."
                : count + ". " + events.getZoneNote();
    }

    /// @param event An event.
    /// @return The chat's link opening it in Stroom's data viewer ([ChatLinks#openStreamLink]), or null where it
    /// has no stream and event in Stroom (or none that reads).
    static String link(final AiSpanEvent event) {
        final Long stream = positive(event.getStreamId());
        final Long record = positive(event.getEventId());
        return stream == null || record == null
                ? null
                : ChatLinks.openStreamLink(stream, record);
    }

    // A column's copy, its filters (set in place) kept.
    private static Column.Builder copy(final Column column) {
        return column.copy()
                .columnFilter(column.getColumnFilter())
                .columnValueSelection(column.getColumnValueSelection());
    }

    private static boolean same(final Object before, final Object after) {
        return before == null
                ? after == null
                : before.equals(after);
    }

    private static Long positive(final String value) {
        if (value == null || !value.matches("[0-9]{1,18}")) {
            return null;
        }
        final long number = Long.parseLong(value);
        return number > 0
                ? number
                : null;
    }
}
