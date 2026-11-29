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
import stroom.dashboard.shared.ColumnValue;
import stroom.dashboard.shared.ColumnValues;
import stroom.query.api.ColumnValueSelection;
import stroom.util.shared.PageRequest;

import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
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

        assertThat(page.getEvents()).extracting(AiSpanEvent::getLabel).containsExactly("Edit Ledger", "Run build");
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
        assertThat(labels(request(null, AiSpanEventColumn.TIME, true)))
                .containsExactly("View Ledger", "Run build", "Edit Ledger", "View mail");
        // In any case, as a dashboard table's values.
        assertThat(labels(request(null, AiSpanEventColumn.HOST, false)))
                .containsExactly("View mail", "Run build", "Edit Ledger", "View Ledger");
        assertThat(labels(request(null, AiSpanEventColumn.ACCOUNT, false)))
                .containsExactly("View Ledger", "View mail", "Edit Ledger", "Run build");
        assertThat(labels(request(null, AiSpanEventColumn.ACCOUNT, true)))
                .containsExactly("View mail", "Edit Ledger", "View Ledger", "Run build");
        assertThat(labels(request(null, AiSpanEventColumn.EVENT, false)))
                .containsExactly("Edit Ledger", "Run build", "View Ledger", "View mail");
    }

    @Test
    void aColumnsTextAndTickedValuesFilterTheEventsTogether() {
        final GetAiSpanEventsRequest contains = request(null, null, false,
                new AiSpanEventFilter(AiSpanEventColumn.EVENT, "LEDGER", null));
        assertThat(labels(contains)).containsExactly("Edit Ledger", "View Ledger");
        assertThat(SpanEventsView.page(ALL, contains, UTC).getFiltered()).isEqualTo(2);

        final GetAiSpanEventsRequest both = request(null, null, false,
                new AiSpanEventFilter(AiSpanEventColumn.EVENT, "ledger", null),
                new AiSpanEventFilter(AiSpanEventColumn.TYPE, null, ColumnValueSelection.builder()
                        .values(Set.of("view")).invert(false).build()));
        assertThat(labels(both)).containsExactly("View Ledger");

        // Unticked (excluded) values; a blank value is the empty one.
        final GetAiSpanEventsRequest unticked = request(null, null, false,
                new AiSpanEventFilter(AiSpanEventColumn.ACCOUNT, " ", ColumnValueSelection.builder()
                        .values(Set.of("", "pat")).invert(true).build()));
        assertThat(labels(unticked)).containsExactly("View mail", "Edit Ledger");
        // A time as shown.
        assertThat(labels(request(null, null, false,
                new AiSpanEventFilter(AiSpanEventColumn.TIME, "02 03:", null)))).containsExactly("Run build");
    }

    @Test
    void noneLeftByTheFiltersIsAnEmptyPageOfTheBarsTotal() {
        final AiSpanEvents page = SpanEventsView.page(ALL, request(null, null, false,
                new AiSpanEventFilter(AiSpanEventColumn.HOST, "nowhere", null)), UTC);

        assertThat(page.getEvents()).isEmpty();
        assertThat(page.getFiltered()).isZero();
        assertThat(page.getTotal()).isEqualTo(4);
        assertThat(page.getMessage()).isNull();
    }

    @Test
    void aColumnsValuesAreDistinctWithTheirCountsThoseOfEventsPassingTheOtherFiltersFirst() {
        final GetAiSpanEventsRequest table = request(null, null, false,
                new AiSpanEventFilter(AiSpanEventColumn.HOST, "ws-1", null),
                // Its own ticks don't decide which are available.
                new AiSpanEventFilter(AiSpanEventColumn.TYPE, null, ColumnValueSelection.builder()
                        .values(Set.of("run")).invert(true).build()));

        final ColumnValues values = SpanEventsView.values(ALL, new GetAiSpanEventValuesRequest(table,
                AiSpanEventColumn.TYPE, null, null), UTC);

        assertThat(values.getValues()).extracting(ColumnValue::getValue, ColumnValue::isAvailable,
                ColumnValue::getCount).containsExactly(tuple("run", true, 1L), tuple("view", true, 2L),
                tuple("edit", false, 1L));
        assertThat(values.getAvailableCount()).isEqualTo(2);
        assertThat(values.getPageResponse().getTotal()).isEqualTo(3);
    }

    @Test
    void aColumnsValuesAreFilteredByTheirTextPagedAndCapped() {
        final GetAiSpanEventsRequest table = request(null, null, false);
        assertThat(SpanEventsView.values(ALL, new GetAiSpanEventValuesRequest(table, AiSpanEventColumn.HOST,
                "WS-", new PageRequest(1, 1)), UTC).getValues()).extracting(ColumnValue::getValue)
                .containsExactly("ws-2");
        // A blank value is listed as the empty one.
        assertThat(SpanEventsView.values(ALL, new GetAiSpanEventValuesRequest(table, AiSpanEventColumn.ACCOUNT,
                null, null), UTC).getValues()).extracting(ColumnValue::getValue).containsExactly("", "pat", "qq");

        final List<AiSpanEvent> many = new ArrayList<>();
        for (int i = 0; i < 600; i++) {
            many.add(event("2026-11-02T01:00:00.000Z", "Event " + i, "view", "ws-1", "qq"));
        }
        final ColumnValues capped = SpanEventsView.values(new AiSpanEvents(many, many.size(), null),
                new GetAiSpanEventValuesRequest(table, AiSpanEventColumn.EVENT, null, new PageRequest(0, 50)), UTC);
        assertThat(capped.getValues()).hasSize(50);
        assertThat(capped.getPageResponse().getTotal()).isEqualTo(SpanEventsView.MAX_VALUES);
        assertThat(SpanEventsView.values(ALL, new GetAiSpanEventValuesRequest(table, null, null, null), UTC)
                .getValues()).isEmpty();
    }

    private static List<String> labels(final GetAiSpanEventsRequest request) {
        return SpanEventsView.page(ALL, request, UTC).getEvents().stream().map(AiSpanEvent::getLabel).toList();
    }

    private static GetAiSpanEventsRequest request(final PageRequest page,
                                                  final AiSpanEventColumn sort,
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
        return new AiSpanEvent(time, label, type, host, account, null, "5", "9");
    }
}
