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
import stroom.ai.shared.AiSpanEventFilter;
import stroom.ai.shared.AiSpanEvents;
import stroom.ai.shared.GetAiSpanEventValuesRequest;
import stroom.ai.shared.GetAiSpanEventsRequest;
import stroom.dashboard.impl.ColumnValueComparator;
import stroom.dashboard.shared.ColumnValue;
import stroom.dashboard.shared.ColumnValues;
import stroom.query.api.ColumnValueSelection;
import stroom.util.shared.NullSafe;
import stroom.util.shared.PageRequest;
import stroom.util.shared.PageResponse;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;

/// A bar's events as the chat's table of them shows them (asked for by the user 2026-11-29: a paged, sortable,
/// filterable grid, as a dashboard table's): their times in the chart's zone ([SpanEventZone]), filtered by each
/// column's filter (the text its value contains, in any case, and the values ticked in its list of values), sorted
/// by a column (time order where none is asked for, and among equal values), and a page of them; any column of the
/// table (decided by the user 2026-11-30: every column of the events), the time's sorted as times; and a column's
/// distinct values for its filter's list, with how many events have each, those an event passing the other
/// columns' filters has first (as a dashboard table's list puts its available values first), at most
/// [#MAX_VALUES] of them.
public final class SpanEventsView {

    /// The most distinct values a column's list of values gives.
    public static final int MAX_VALUES = 500;

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
    private static final Comparator<String> BY_VALUE = Comparator.comparing(
            (String value) -> new ColumnValue(value, null, null), new ColumnValueComparator());

    private SpanEventsView() {
        // Static only.
    }

    /// @param all     The bar's events, in time order, their times as the events table holds them ([SpanEvents]).
    /// @return The times of the events, those that read as times (for [SpanEventZone#of]).
    public static List<Instant> times(final AiSpanEvents all) {
        return all.getEvents().stream()
                .map(event -> instant(event.getTime()))
                .filter(Objects::nonNull)
                .toList();
    }

    /// @param all     The bar's events, in time order, their times as the events table holds them ([SpanEvents]).
    /// @param request The page wanted, its sort and its filters.
    /// @param zone    The zone their times are shown in.
    /// @return The page: its events' times in the zone, with how many the bar is made of, how many pass the
    /// filters, and the zone; the reason there are none where the bar has none.
    public static AiSpanEvents page(final AiSpanEvents all,
                                    final GetAiSpanEventsRequest request,
                                    final SpanEventZone zone) {
        final List<Row> rows = rows(all, zone);
        final List<Row> passing = new ArrayList<>(rows.stream()
                .filter(row -> passes(row.shown(), request.getFilters(), null))
                .toList());
        passing.sort(order(request.getSortColumn(), request.isSortDescending()));
        final PageRequest pageRequest = request.getPageRequest();
        final int offset = Math.min(passing.size(), Math.max(0, NullSafe.getOrElse(pageRequest,
                PageRequest::getOffset, 0)));
        final int length = Math.max(0, NullSafe.getOrElse(pageRequest, PageRequest::getLength, passing.size()));
        final List<AiSpanEvent> page = passing.subList(offset, Math.min(passing.size(), offset + length)).stream()
                .map(Row::shown)
                .toList();
        return new AiSpanEvents(all.getColumns(), page, all.getTotal(), passing.size(), offset, zone.label(),
                zone.note(), all.getMessage());
    }

    /// @param all     The bar's events, in time order, their times as the events table holds them.
    /// @param request The column, the text its values contain, the page of values, and the table's filters.
    /// @param zone    The zone their times are shown in.
    /// @return The column's distinct values among the bar's events (a blank one as empty), those an event passing
    /// the other columns' filters (and the column's own text) has first, each in the order a dashboard table's
    /// list gives them; at most [#MAX_VALUES], each with how many events have it, the page asked for of them.
    public static ColumnValues values(final AiSpanEvents all,
                                      final GetAiSpanEventValuesRequest request,
                                      final SpanEventZone zone) {
        final String column = request.getColumn();
        if (NullSafe.isBlankString(column)) {
            return ColumnValues.empty();
        }
        final List<AiSpanEventFilter> filters = NullSafe.getOrElse(request.getEvents(),
                GetAiSpanEventsRequest::getFilters, List.of());
        final String nameFilter = lower(request.getNameFilter());
        final Map<String, Count> counts = new LinkedHashMap<>();
        for (final Row row : rows(all, zone)) {
            final String value = NullSafe.string(row.shown().get(column));
            if (nameFilter.isEmpty() || lower(value).contains(nameFilter)) {
                final Count count = counts.computeIfAbsent(value, ignored -> new Count());
                count.events++;
                count.available |= passes(row.shown(), filters, column);
            }
        }
        final List<String> ordered = counts.keySet().stream()
                .sorted(Comparator.comparing((String value) -> !counts.get(value).available).thenComparing(BY_VALUE))
                .limit(MAX_VALUES)
                .toList();
        final long available = ordered.stream().filter(value -> counts.get(value).available).count();
        final PageRequest pageRequest = request.getPageRequest();
        final int offset = Math.min(ordered.size(), Math.max(0, NullSafe.getOrElse(pageRequest,
                PageRequest::getOffset, 0)));
        final int length = Math.max(0, NullSafe.getOrElse(pageRequest, PageRequest::getLength, ordered.size()));
        final List<ColumnValue> page = ordered.subList(offset, Math.min(ordered.size(), offset + length)).stream()
                .map(value -> new ColumnValue(value, null, counts.get(value).available,
                        (long) counts.get(value).events))
                .toList();
        return new ColumnValues(page, new PageResponse((long) offset, page.size(), (long) ordered.size(), true),
                available);
    }

    // The events as shown, their times in the zone, each with its time as an instant to sort by.
    private static List<Row> rows(final AiSpanEvents all, final SpanEventZone zone) {
        return all.getEvents().stream()
                .map(event -> {
                    final Instant time = instant(event.getTime());
                    if (time == null) {
                        return new Row(null, event);
                    }
                    final Map<String, String> values = new LinkedHashMap<>(event.getValues());
                    values.put(AiSpanEventColumn.TIME.getId(), TIME.format(time.atZone(zone.zone())));
                    return new Row(time, new AiSpanEvent(values, event.getStreamId(), event.getEventId()));
                })
                .toList();
    }

    // True if an event passes every filter but those of a column (null for none left out); the column's own text
    // is kept, as a dashboard table's list of values is of the values its text lets through.
    private static boolean passes(final AiSpanEvent event,
                                  final List<AiSpanEventFilter> filters,
                                  final String except) {
        for (final AiSpanEventFilter filter : NullSafe.list(filters)) {
            if (filter == null || NullSafe.isBlankString(filter.getColumn())) {
                continue;
            }
            final String value = NullSafe.string(event.get(filter.getColumn()));
            final String contains = lower(filter.getContains());
            if (!contains.isEmpty() && !lower(value).contains(contains)) {
                return false;
            } else if (!filter.getColumn().equals(except) && !ticked(filter.getSelection()).test(value)) {
                return false;
            }
        }
        return true;
    }

    // The values a column's list of values lets through: those ticked (all, where none is unticked).
    private static Predicate<String> ticked(final ColumnValueSelection selection) {
        if (selection == null || !selection.isEnabled()) {
            return value -> true;
        }
        return value -> NullSafe.set(selection.getValues()).contains(value) != selection.isInvert();
    }

    // The order of the rows: by a column (its blank values last either way), then in time order; time order alone
    // where none is asked for. The time's column is sorted as times, the others as a dashboard table's values.
    private static Comparator<Row> order(final String column, final boolean descending) {
        final Comparator<Row> byTime = Comparator.comparing(Row::time, Comparator.nullsLast(Comparator.naturalOrder()));
        if (NullSafe.isBlankString(column)) {
            return byTime;
        } else if (AiSpanEventColumn.TIME.getId().equals(column)) {
            final Comparator<Instant> times = descending
                    ? Comparator.<Instant>reverseOrder()
                    : Comparator.<Instant>naturalOrder();
            return Comparator.comparing(Row::time, Comparator.nullsLast(times));
        }
        final Comparator<String> values = descending
                ? BY_VALUE.reversed()
                : BY_VALUE;
        return Comparator.comparing((Row row) -> blankAsNull(row.shown().get(column)), Comparator.nullsLast(values))
                .thenComparing(byTime);
    }

    private static Instant instant(final String time) {
        if (NullSafe.isBlankString(time)) {
            return null;
        }
        try {
            return Instant.parse(time.strip());
        } catch (final DateTimeParseException e) {
            return null;
        }
    }

    private static String blankAsNull(final String value) {
        return NullSafe.isBlankString(value)
                ? null
                : value;
    }

    private static String lower(final String text) {
        return NullSafe.trim(text).toLowerCase(Locale.ROOT);
    }


    // --------------------------------------------------------------------------------


    // An event as shown, with its time to sort by (null where it has none that reads).
    private record Row(Instant time, AiSpanEvent shown) {

    }


    // --------------------------------------------------------------------------------


    // How many events have a value, and whether one of them passes the other columns' filters.
    private static final class Count {

        private int events;
        private boolean available;
    }
}
