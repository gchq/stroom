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
import stroom.query.api.Sort;
import stroom.query.api.Sort.SortDirection;
import stroom.util.shared.PageRequest;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// What the grid of a bar's events ([AiSpanEventsPresenter]) shows and asks for (asked for by the user 2026-11-29:
/// a paged, sortable, filterable grid, as a dashboard table): a column a column of the events ([AiSpanEventField]),
/// each as a dashboard table's column (Stroom's own [Column], its sort, its text filter and its ticked values), one
/// sorted at a time, the row of their text filters hidden until the filter button shows it; the request of a page
/// of them, the note of why there are none or why their times are in UTC, and each event's link. Every column of
/// the events can be shown (decided by the user 2026-11-30), the user choosing which with the Columns button, the
/// six default ones ([AiSpanEventColumn]) until they do, and their order by dragging their headings as a dashboard
/// table's are (asked for by the user 2026-12-01, in place of the popup's up and down); their choice, order and the
/// widths they give columns are remembered for every chat ([AiSpanEventColumnChoice]). A column hidden has its
/// filters and sort cleared, so none applies unseen. Plain Java, so it can be tested; the browser's side is the
/// presenter's.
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
    /// The Columns button's tooltip.
    static final String CHOOSE_COLUMNS = "Choose columns";
    /// The default width of the time's column.
    static final int TIME_WIDTH = 170;
    /// The default width of any other column.
    static final int COLUMN_WIDTH = 150;

    private static final String UTC = "UTC";

    private final AiSpanEventColumnChoice choice;
    // Every column the events have, by id, in the table's order.
    private final Map<String, Column> columns = new LinkedHashMap<>();
    private final List<AiSpanEventField> available = new ArrayList<>();
    // The ids of those shown, in order.
    private final List<String> shown = new ArrayList<>();
    // The widths the user gave columns, by id.
    private final Map<String, Integer> widths;
    private String zone = UTC;
    private boolean showFilters;
    // True once a hidden column's filters or sort were cleared, until told ([#takeCleared]).
    private boolean cleared;

    /// Makes the grid's columns, the default ones until a page gives the events' columns, the user's choice
    /// applied; none sorted (time order) or filtered, the times' heading in UTC until a page says its zone.
    ///
    /// @param choice The user's choice of columns, as remembered.
    AiSpanEventsGrid(final AiSpanEventColumnChoice choice) {
        this.choice = choice;
        this.widths = choice.widths();
        final List<AiSpanEventField> defaults = new ArrayList<>();
        for (final AiSpanEventColumn column : AiSpanEventColumn.values()) {
            defaults.add(new AiSpanEventField(column.getId(), column.getHeading()));
        }
        setAvailable(defaults);
    }

    /// Takes the columns a page of the events gives: where they differ from the grid's, its columns become them
    /// (those kept keep their sort and filters), the user's choice applied to them.
    ///
    /// @param fields The columns of the events, as a page gives them; none (a bar with none, for a reason) keeps
    ///               the grid's.
    /// @return True if the grid's columns changed, so it is to be drawn again.
    boolean setAvailable(final List<AiSpanEventField> fields) {
        if (fields == null || fields.isEmpty() || fields.equals(available)) {
            return false;
        }
        final Map<String, Column> before = new LinkedHashMap<>(columns);
        available.clear();
        columns.clear();
        for (final AiSpanEventField field : fields) {
            if (field == null || field.getId() == null || columns.containsKey(field.getId())) {
                continue;
            }
            available.add(field);
            final Column kept = before.get(field.getId());
            final String name = heading(field);
            columns.put(field.getId(), kept == null
                    ? Column.builder().id(field.getId()).name(name).build()
                    : copy(kept).name(name).build());
        }
        shown.clear();
        shown.addAll(choice.shown(ids()));
        clearHidden();
        return true;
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

    /// @return The columns shown, in the grid's order.
    List<Column> columns() {
        final List<Column> list = new ArrayList<>();
        for (final String id : shown) {
            list.add(columns.get(id));
        }
        return list;
    }

    /// @return The ids of the columns shown, in the grid's order.
    List<String> shownIds() {
        return new ArrayList<>(shown);
    }

    /// @param id A column's id.
    /// @return Its column as the grid holds it now, or null if the events have no such column.
    Column column(final String id) {
        return columns.get(id);
    }

    /// @param column A default column.
    /// @return Its column as the grid holds it now.
    Column column(final AiSpanEventColumn column) {
        return columns.get(column.getId());
    }

    /// @param column A column of the grid.
    /// @return The id of the events' column it shows, or null if it is none.
    static String fieldOf(final Column column) {
        return column == null
                ? null
                : column.getId();
    }

    /// @return Every column the events have, for the Columns popup: those shown first, in order, then the others
    /// in the table's order; each saying whether it may be hidden (not the last shown).
    List<ColumnOption> options() {
        final List<ColumnOption> options = new ArrayList<>();
        for (final String id : shown) {
            options.add(new ColumnOption(id, nameOf(id), true, shown.size() > 1));
        }
        for (final AiSpanEventField field : available) {
            if (!shown.contains(field.getId())) {
                options.add(new ColumnOption(field.getId(), field.getName(), false, false));
            }
        }
        return options;
    }

    /// Shows a column (after those shown) or hides it, and saves the choice; the last column shown stays shown. A
    /// column hidden has its filters and sort cleared.
    ///
    /// @param id   A column's id.
    /// @param show True to show it, false to hide it.
    /// @return True if the columns shown changed.
    boolean show(final String id, final boolean show) {
        if (!columns.containsKey(id) || show == shown.contains(id) || (!show && shown.size() <= 1)) {
            return false;
        }
        if (show) {
            shown.add(id);
        } else {
            shown.remove(id);
            clearHidden();
        }
        save();
        return true;
    }

    /// Moves a column shown to where its heading was dropped, as a dashboard table's heading is dragged
    /// ([stroom.data.grid.client.MyDataGrid#moveColumn]), and saves the choice. A column dropped past the last shown
    /// (after the events' links, which aren't a column chosen) goes last of those shown.
    ///
    /// @param from The index of the column moved, among those shown.
    /// @param to   Where it was dropped: the index of the column it goes before, counted before the move; the count
    ///             of those shown, or more, for after the last.
    /// @return True if the order of the columns shown changed.
    boolean move(final int from, final int to) {
        if (from < 0 || from >= shown.size() || to < 0) {
            return false;
        }
        final int before = Math.min(to, shown.size());
        final int at = before > from
                ? before - 1
                : before;
        if (at == from) {
            return false;
        }
        final String id = shown.remove(from);
        shown.add(at, id);
        save();
        return true;
    }

    /// Back to the default columns in their default order and widths, the choice forgotten (in every chat); the
    /// columns hidden by it have their filters and sort cleared.
    void reset() {
        choice.reset();
        widths.clear();
        shown.clear();
        shown.addAll(choice.shown(ids()));
        clearHidden();
    }

    /// @return True if a column hidden since last asked had a filter or sort, now cleared, so the events are to be
    /// read again.
    boolean takeCleared() {
        final boolean was = cleared;
        cleared = false;
        return was;
    }

    /// @param id A column's id.
    /// @return Its width: the one the user gave it, else its default.
    int width(final String id) {
        final Integer width = widths.get(id);
        if (width != null) {
            return width;
        }
        return AiSpanEventColumn.TIME.getId().equals(id)
                ? TIME_WIDTH
                : COLUMN_WIDTH;
    }

    /// Remembers the width the user gave a column, and saves the choice.
    ///
    /// @param id    A column's id.
    /// @param width Its width.
    void resize(final String id, final int width) {
        if (columns.containsKey(id) && width > 0) {
            widths.put(id, width);
            save();
        }
    }

    /// Sorts by a column, in place of the one sorted by before; or by none (time order).
    ///
    /// @param id        The column's id.
    /// @param direction The direction, or null for none.
    /// @return True if the sort changed.
    boolean sort(final String id, final SortDirection direction) {
        final Column sorted = columns.get(id);
        if (sorted == null) {
            return false;
        }
        final Sort before = sorted.getSort();
        if (direction == null
                ? before == null
                : before != null && before.getDirection() == direction) {
            return false;
        }
        for (final Map.Entry<String, Column> entry : columns.entrySet()) {
            final Column column = entry.getValue();
            final Sort sort = entry.getKey().equals(id) && direction != null
                    ? new Sort(0, direction)
                    : null;
            if (sort != null || column.getSort() != null) {
                entry.setValue(copy(column).sort(sort).build());
            }
        }
        return true;
    }

    /// @param id     A column's id.
    /// @param filter Its text filter (as a dashboard table's filter cell gives it), or null for none.
    /// @return True if it changed.
    boolean filter(final String id, final ColumnFilter filter) {
        final Column column = columns.get(id);
        if (column == null || same(column.getColumnFilter(), filter)) {
            return false;
        }
        // In place, so the filter cell typed in isn't drawn again.
        column.setColumnFilter(filter);
        return true;
    }

    /// @param id        A column's id.
    /// @param selection Its ticked values (as a dashboard table's list of values gives them), or null for all.
    /// @return True if they changed.
    boolean select(final String id, final ColumnValueSelection selection) {
        final Column column = columns.get(id);
        if (column == null || same(column.getColumnValueSelection(), selection)) {
            return false;
        }
        column.setColumnValueSelection(selection);
        return true;
    }

    /// @param zone The zone a page's times are in, as it says it (e.g. `GMT +11:00`), or null for UTC.
    /// @return True if the times' heading changed to name it.
    boolean zone(final String zone) {
        this.zone = zone == null
                ? UTC
                : zone;
        final String id = AiSpanEventColumn.TIME.getId();
        final Column time = columns.get(id);
        if (time == null) {
            return false;
        }
        final String heading = heading(AiSpanEventColumn.TIME, this.zone);
        if (heading.equals(time.getName())) {
            return false;
        }
        columns.put(id, copy(time).name(heading).build());
        return true;
    }

    /// @return The id of the column sorted by, or null for none (time order).
    String sortColumn() {
        for (final Column column : columns.values()) {
            if (column.getSort() != null) {
                return fieldOf(column);
            }
        }
        return null;
    }

    /// @return True if the column sorted by is sorted last first.
    boolean sortDescending() {
        final String sorted = sortColumn();
        return sorted != null && columns.get(sorted).getSort().getDirection() == SortDirection.DESCENDING;
    }

    /// @return The columns' filters that are on: a text filter that is enabled and not blank, and ticked values
    /// that leave some out.
    List<AiSpanEventFilter> filters() {
        final List<AiSpanEventFilter> filters = new ArrayList<>();
        for (final Column column : columns.values()) {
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

    /// @param field A default column.
    /// @param zone  The zone the times are in, as it is said.
    /// @return The column's heading: the times' with their zone, e.g. "Time (GMT +11:00)".
    static String heading(final AiSpanEventColumn field, final String zone) {
        return field == AiSpanEventColumn.TIME
                ? field.getHeading() + " (" + zone + ")"
                : field.getHeading();
    }

    /// @param events A page of a bar's events.
    /// @return Why the times are in UTC where they aren't the chart's; or why there are none; else empty, the
    /// pager saying how many there are (asked for by the user 2026-12-01: the note's count said it again).
    static String note(final AiSpanEvents events) {
        if (events.getTotal() == 0) {
            return events.getMessage() == null
                    ? "No events."
                    : events.getMessage();
        }
        return events.getZoneNote() == null
                ? ""
                : events.getZoneNote();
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

    // A column's heading: the time's with its zone.
    private String heading(final AiSpanEventField field) {
        return AiSpanEventColumn.TIME.getId().equals(field.getId())
                ? heading(AiSpanEventColumn.TIME, zone)
                : field.getName();
    }

    // A column's name as the popup lists it: its heading without the time's zone.
    private String nameOf(final String id) {
        for (final AiSpanEventField field : available) {
            if (field.getId().equals(id)) {
                return field.getName();
            }
        }
        return id;
    }

    private List<String> ids() {
        final List<String> ids = new ArrayList<>();
        for (final AiSpanEventField field : available) {
            ids.add(field.getId());
        }
        return ids;
    }

    // The filters and sort of the columns not shown cleared, so none applies unseen.
    private void clearHidden() {
        for (final Map.Entry<String, Column> entry : columns.entrySet()) {
            final Column column = entry.getValue();
            if (!shown.contains(entry.getKey()) && (column.getSort() != null || column.getColumnFilter() != null
                                                    || column.getColumnValueSelection() != null)) {
                entry.setValue(column.copy().sort(null).columnFilter(null).columnValueSelection(null).build());
                cleared = true;
            }
        }
    }

    private void save() {
        choice.save(shown, ids(), widths);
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


    // --------------------------------------------------------------------------------


    /// A column as the Columns popup lists it.
    ///
    /// @param id      Its id.
    /// @param name    Its name.
    /// @param shown   True if it is shown.
    /// @param canHide True if it may be hidden (shown, and not the last shown).
    record ColumnOption(String id,
                        String name,
                        boolean shown,
                        boolean canHide) {

    }
}
