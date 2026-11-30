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
import stroom.ai.shared.AiSpanEventFilter;
import stroom.ai.shared.AiSpanEvents;
import stroom.ai.shared.GetAiSpanEventValuesRequest;
import stroom.ai.shared.GetAiSpanEventsRequest;
import stroom.dashboard.shared.ColumnValue;
import stroom.dashboard.shared.ColumnValues;
import stroom.query.api.ColumnValueSelection;
import stroom.util.shared.PageRequest;

import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class TestSpanEventsView {

    private static final SpanEventZone UTC = new SpanEventZone(ZoneOffset.UTC, "UTC", null);
    private static final AiSpanEvents ALL = new AiSpanEvents(List.of(
            event("2026-11-02T01:00:00.000Z", "View mail", "view", "ws-1", "qq"),
            event("2026-11-02T02:00:00.000Z", "Edit Ledger", "edit", "ws-2", "qq"),
            event("2026-11-02T03:00:00.000Z", "Run build", "run", "ws-1", null),
            event("2026-11-02T04:00:00.000Z", "View Ledger", "view", "WS-3", "pat")), 4, null);

    @Test
    void aPageIsGivenWithHowManyTheBarHasAndHowManyPassTheFilters() {
        final AiSpanEvents page = SpanEventsView.page(ALL, request(new PageRequest(1, 2), null, false), UTC);

        assertThat(page.getEvents()).extracting(TestSpanEventsView::label).containsExactly("Edit Ledger", "Run build");
        assertThat(page.getTotal()).isEqualTo(4);
        assertThat(page.getFiltered()).isEqualTo(4);
        assertThat(page.getOffset()).isEqualTo(1);
        assertThat(page.getZone()).isEqualTo("UTC");
    }

    @Test
    void everyEventIsPagedThroughWithNoCapAndAPagePastTheEndIsEmpty() {
        final List<AiSpanEvent> many = new ArrayList<>();
        for (int i = 0; i < 1_234; i++) {
            many.add(event("2026-11-02T01:00:00.000Z", "Event " + i, "view", "ws-1", "qq"));
        }
        final AiSpanEvents all = new AiSpanEvents(many, many.size(), null);

        final AiSpanEvents last = SpanEventsView.page(all, request(new PageRequest(1_200, 100), null, false), UTC);
        assertThat(last.getEvents()).hasSize(34);
        assertThat(last.getFiltered()).isEqualTo(1_234);
        assertThat(SpanEventsView.page(all, request(new PageRequest(5_000, 100), null, false), UTC).getEvents())
                .isEmpty();
        assertThat(SpanEventsView.page(all, request(null, null, false), UTC).getEvents()).hasSize(1_234);
    }

    @Test
    void timesAreShownInTheZoneToTheSecond() {
        final SpanEventZone canberra = new SpanEventZone(ZoneId.of("Australia/Canberra"), "GMT +11:00", null);

        final AiSpanEvents page = SpanEventsView.page(ALL, request(null, null, false), canberra);

        assertThat(page.getEvents().getFirst().getTime()).isEqualTo("2026-11-02 12:00:00");
        assertThat(page.getZone()).isEqualTo("GMT +11:00");
    }

    @Test
    void everyColumnSortsEitherWayItsBlanksLastAndEqualValuesInTimeOrder() {
        assertThat(labels(request(null, AiSpanEventColumn.TIME.getId(), true)))
                .containsExactly("View Ledger", "Run build", "Edit Ledger", "View mail");
        // In any case, as a dashboard table's values.
        assertThat(labels(request(null, AiSpanEventColumn.HOST.getId(), false)))
                .containsExactly("View mail", "Run build", "Edit Ledger", "View Ledger");
        assertThat(labels(request(null, AiSpanEventColumn.ACCOUNT.getId(), false)))
                .containsExactly("View Ledger", "View mail", "Edit Ledger", "Run build");
        assertThat(labels(request(null, AiSpanEventColumn.ACCOUNT.getId(), true)))
                .containsExactly("View mail", "Edit Ledger", "View Ledger", "Run build");
        assertThat(labels(request(null, AiSpanEventColumn.EVENT.getId(), false)))
                .containsExactly("Edit Ledger", "Run build", "View Ledger", "View mail");
    }

    @Test
    void aColumnsTextAndTickedValuesFilterTheEventsTogether() {
        final GetAiSpanEventsRequest contains = request(null, null, false,
                new AiSpanEventFilter(AiSpanEventColumn.EVENT.getId(), "LEDGER", null));
        assertThat(labels(contains)).containsExactly("Edit Ledger", "View Ledger");
        assertThat(SpanEventsView.page(ALL, contains, UTC).getFiltered()).isEqualTo(2);

        final GetAiSpanEventsRequest both = request(null, null, false,
                new AiSpanEventFilter(AiSpanEventColumn.EVENT.getId(), "ledger", null),
                new AiSpanEventFilter(AiSpanEventColumn.TYPE.getId(), null, ColumnValueSelection.builder()
                        .values(Set.of("view")).invert(false).build()));
        assertThat(labels(both)).containsExactly("View Ledger");

        // Unticked (excluded) values; a blank value is the empty one.
        final GetAiSpanEventsRequest unticked = request(null, null, false,
                new AiSpanEventFilter(AiSpanEventColumn.ACCOUNT.getId(), " ", ColumnValueSelection.builder()
                        .values(Set.of("", "pat")).invert(true).build()));
        assertThat(labels(unticked)).containsExactly("View mail", "Edit Ledger");
        // A time as shown.
        assertThat(labels(request(null, null, false,
                new AiSpanEventFilter(AiSpanEventColumn.TIME.getId(), "02 03:", null)))).containsExactly("Run build");
    }

    @Test
    void anyColumnOfTheEventsTableIsSortedAndFilteredAndHasItsValues() {
        // Decided by the user 2026-11-30: every column of the events, not only the six shown by default.
        // As a dashboard table's values: 9 before 10; a blank last either way, equal values in time order.
        assertThat(labels(request(null, "bytes", false))).containsExactly("Run build", "View Ledger",
                "View mail", "Edit Ledger");
        assertThat(labels(request(null, "bytes", true))).containsExactly("View mail", "Run build",
                "View Ledger", "Edit Ledger");
        assertThat(labels(request(null, null, false, new AiSpanEventFilter("process", "CMD", null))))
                .containsExactly("Run build");
        assertThat(labels(request(null, null, false, new AiSpanEventFilter("bytes", null,
                ColumnValueSelection.builder().values(Set.of("")).invert(true).build()))))
                .containsExactly("View mail", "Run build", "View Ledger");

        final ColumnValues values = SpanEventsView.values(ALL, new GetAiSpanEventValuesRequest(request(null, null,
                false, new AiSpanEventFilter(AiSpanEventColumn.HOST.getId(), "ws-1", null)), "process", null,
                null), UTC);
        assertThat(values.getValues()).extracting(ColumnValue::getValue, ColumnValue::isAvailable,
                ColumnValue::getCount).containsExactly(tuple("cmd.exe", true, 1L), tuple("winword.exe", true, 3L));
        // A column the table doesn't have: every event's value is none.
        assertThat(labels(request(null, "nowhere", false))).containsExactly("View mail", "Edit Ledger",
                "Run build", "View Ledger");
        assertThat(labels(request(null, null, false, new AiSpanEventFilter("nowhere", "x", null)))).isEmpty();
    }

    @Test
    void aPageHasTheTablesColumnsAndItsEventsKeepTheirOtherValuesWithTheTimeInTheZone() {
        final List<AiSpanEventField> columns = List.of(new AiSpanEventField("TIME", "Time"),
                new AiSpanEventField("process", "Process"));
        final AiSpanEvents all = new AiSpanEvents(columns, ALL.getEvents(), 4, null);
        final SpanEventZone canberra = new SpanEventZone(ZoneId.of("Australia/Canberra"), "GMT +11:00", null);

        final AiSpanEvents page = SpanEventsView.page(all, request(new PageRequest(0, 1), null, false), canberra);

        assertThat(page.getColumns()).isEqualTo(columns);
        assertThat(page.getEvents()).singleElement().satisfies(event -> {
            assertThat(event.getTime()).isEqualTo("2026-11-02 12:00:00");
            assertThat(event.get("process")).isEqualTo("winword.exe");
            assertThat(event.getStreamId()).isEqualTo("5");
        });
    }

    @Test
    void noneLeftByTheFiltersIsAnEmptyPageOfTheBarsTotal() {
        final AiSpanEvents page = SpanEventsView.page(ALL, request(null, null, false,
                new AiSpanEventFilter(AiSpanEventColumn.HOST.getId(), "nowhere", null)), UTC);

        assertThat(page.getEvents()).isEmpty();
        assertThat(page.getFiltered()).isZero();
        assertThat(page.getTotal()).isEqualTo(4);
        assertThat(page.getMessage()).isNull();
    }

    @Test
    void aColumnsValuesAreDistinctWithTheirCountsThoseOfEventsPassingTheOtherFiltersFirst() {
        final GetAiSpanEventsRequest table = request(null, null, false,
                new AiSpanEventFilter(AiSpanEventColumn.HOST.getId(), "ws-1", null),
                // Its own ticks don't decide which are available.
                new AiSpanEventFilter(AiSpanEventColumn.TYPE.getId(), null, ColumnValueSelection.builder()
                        .values(Set.of("run")).invert(true).build()));

        final ColumnValues values = SpanEventsView.values(ALL, new GetAiSpanEventValuesRequest(table,
                AiSpanEventColumn.TYPE.getId(), null, null), UTC);

        assertThat(values.getValues()).extracting(ColumnValue::getValue, ColumnValue::isAvailable,
                ColumnValue::getCount).containsExactly(tuple("run", true, 1L), tuple("view", true, 2L),
                tuple("edit", false, 1L));
        assertThat(values.getAvailableCount()).isEqualTo(2);
        assertThat(values.getPageResponse().getTotal()).isEqualTo(3);
    }

    @Test
    void aColumnsValuesAreFilteredByTheirTextPagedAndCapped() {
        final GetAiSpanEventsRequest table = request(null, null, false);
        assertThat(SpanEventsView.values(ALL, new GetAiSpanEventValuesRequest(table, AiSpanEventColumn.HOST.getId(),
                "WS-", new PageRequest(1, 1)), UTC).getValues()).extracting(ColumnValue::getValue)
                .containsExactly("ws-2");
        // A blank value is listed as the empty one.
        assertThat(SpanEventsView.values(ALL, new GetAiSpanEventValuesRequest(table, AiSpanEventColumn.ACCOUNT.getId(),
                null, null), UTC).getValues()).extracting(ColumnValue::getValue).containsExactly("", "pat", "qq");

        final List<AiSpanEvent> many = new ArrayList<>();
        for (int i = 0; i < 600; i++) {
            many.add(event("2026-11-02T01:00:00.000Z", "Event " + i, "view", "ws-1", "qq"));
        }
        final ColumnValues capped = SpanEventsView.values(new AiSpanEvents(many, many.size(), null),
                new GetAiSpanEventValuesRequest(table, AiSpanEventColumn.EVENT.getId(), null,
                        new PageRequest(0, 50)), UTC);
        assertThat(capped.getValues()).hasSize(50);
        assertThat(capped.getPageResponse().getTotal()).isEqualTo(SpanEventsView.MAX_VALUES);
        assertThat(SpanEventsView.values(ALL, new GetAiSpanEventValuesRequest(table, null, null, null), UTC)
                .getValues()).isEmpty();
    }

    private static List<String> labels(final GetAiSpanEventsRequest request) {
        return SpanEventsView.page(ALL, request, UTC).getEvents().stream().map(TestSpanEventsView::label).toList();
    }

    private static GetAiSpanEventsRequest request(final PageRequest page,
                                                  final String sort,
                                                  final boolean descending,
                                                  final AiSpanEventFilter... filters) {
        return new GetAiSpanEventsRequest(7, "/outputs/timelines/pat/spans.csv", "s1", "UTC", page, sort,
                descending, List.of(filters));
    }

    private static AiSpanEvent event(final String time,
                                     final String label,
                                     final String type,
                                     final String host,
                                     final String account) {
        final Map<String, String> values = new LinkedHashMap<>();
        values.put(AiSpanEventColumn.TIME.getId(), time);
        values.put(AiSpanEventColumn.EVENT.getId(), label);
        values.put(AiSpanEventColumn.TYPE.getId(), type);
        values.put(AiSpanEventColumn.HOST.getId(), host);
        if (account != null) {
            values.put(AiSpanEventColumn.ACCOUNT.getId(), account);
        }
        // Two of the events table's other columns: the process, and bytes (none for an edit).
        values.put("process", label.startsWith("Run")
                ? "cmd.exe"
                : "winword.exe");
        if (!label.startsWith("Edit")) {
            values.put("bytes", label.equals("View mail")
                    ? "10"
                    : "9");
        }
        return new AiSpanEvent(values, "5", "9");
    }

    private static String label(final AiSpanEvent event) {
        return event.get(AiSpanEventColumn.EVENT);
    }
}
