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

import stroom.ai.impl.vis.ChartCheck;
import stroom.ai.impl.vis.ChartKind;
import stroom.dashboard.shared.ComponentConfig;
import stroom.dashboard.shared.ComponentSelectionHandler;
import stroom.dashboard.shared.DashboardConfig;
import stroom.dashboard.shared.QueryComponentSettings;
import stroom.dashboard.shared.SplitLayoutConfig;
import stroom.dashboard.shared.TabConfig;
import stroom.dashboard.shared.TabLayoutConfig;
import stroom.dashboard.shared.TableComponentSettings;
import stroom.dashboard.shared.VisComponentSettings;
import stroom.dataconnection.shared.DataConnectionDoc;
import stroom.docref.DocRef;
import stroom.query.api.Column;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.Format.Type;
import stroom.query.api.Sort.SortDirection;
import stroom.util.json.JsonUtil;
import stroom.visualisation.shared.VisualisationDoc;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/// The dashboard of a timeline's Data Connection: the chart's columns for each table and its lanes, the query, the
/// chart wired to the table, the table typed and in time order, filtered by a bar's click to its interval.
class TestTimelineDashboardConfig {

    private static final DocRef DATA_CONNECTION = new DocRef(DataConnectionDoc.TYPE, "dc-uuid",
            "Timeline jsmith 2026-11-09 to 2026-11-13 (spans)");
    private static final DocRef VISUALISATION = new DocRef(VisualisationDoc.TYPE, "vis-uuid",
            "Timeline jsmith 2026-11-09 to 2026-11-13 (spans)");
    private static final long FROM = Instant.parse("2026-11-09T00:00:00Z").toEpochMilli();
    private static final long TO = Instant.parse("2026-11-14T00:00:00Z").toEpochMilli();

    @Test
    void theSpansAreLanedByHostOrSourceAndColouredByActivityWhereFound() {
        assertThat(TimelineDashboardConfig.mappings(TimelineDataConnection.SPANS, null, true))
                .isEqualTo(Map.of("start", "start", "end", "end", "label", "label", "lane", "lane",
                        "colour", "theme_label", "id", "span", "type", "kind", "events", "events"));
        // The lane column holds each span's lane as the run chose it (by source here).
        assertThat(TimelineDashboardConfig.mappings(TimelineDataConnection.SPANS, "source", false))
                .containsEntry("lane", "lane").containsEntry("colour", "kind");
    }

    @Test
    void theLevelsAreLanedByDayOrTheme() {
        // Each bar's children below it (id, parent, level), its kind, events and active time in its tooltip.
        assertThat(TimelineDashboardConfig.mappings(TimelineDataConnection.LEVELS, null, true))
                .isEqualTo(Map.ofEntries(Map.entry("start", "start"), Map.entry("end", "end"),
                        Map.entry("label", "bar_label"), Map.entry("lane", "day"), Map.entry("colour", "theme_label"),
                        Map.entry("id", "id"), Map.entry("parent", "parent"), Map.entry("level", "level"),
                        Map.entry("type", "kind"), Map.entry("events", "events"),
                        Map.entry("active", "active_minutes")));
        assertThat(TimelineDashboardConfig.mappings(TimelineDataConnection.LEVELS, "theme", true))
                .containsEntry("lane", "theme_label");
        // A run an older Stroom snapshotted with its lanes by activity: by theme.
        assertThat(TimelineDashboardConfig.mappings(TimelineDataConnection.LEVELS, "activity", true))
                .containsEntry("lane", "theme_label");
        // As the chat's chart lanes them: a lane a week past 7 days, one lane where the lanes are combined.
        assertThat(TimelineDashboardConfig.mappings(TimelineDataConnection.LEVELS, null, true, true))
                .containsEntry("lane", "week");
        assertThat(TimelineDashboardConfig.mappings(TimelineDataConnection.LEVELS, "theme", true, true))
                .containsEntry("lane", "theme_label");
        assertThat(TimelineDashboardConfig.mappings(TimelineDataConnection.LEVELS, "combined", false, true))
                .doesNotContainKey("lane").containsEntry("label", "bar_label").containsEntry("colour", "theme_label");
    }

    @Test
    void theTimelineChartCanBeDrawnFromTheSpansColumns() {
        final Map<String, String> mappings = TimelineDashboardConfig.mappings(TimelineDataConnection.SPANS, null,
                true);
        final List<List<String>> rows = List.of(
                List.of("s1", "2026-11-10T09:00:00Z", "2026-11-10T09:20:00Z", "WINWORD.EXE", "focus", "ws-01",
                        "focus", "a1", "Q3 finance proposal", "ws-01", "Endpoint", "4", "focus", "", "actor"),
                List.of("p1", "2026-11-10T09:05:00Z", "2026-11-10T09:05:00Z", "locked",
                        "Authenticate ScreenLock to ScreenUnlock", "ws-01", "pair", "", "", "ws-01", "Logons", "2",
                        "pair", "", "actor"));

        final ChartCheck.Result check = ChartCheck.check(ChartKind.TIMELINE, mappings, Map.of(),
                TimelineDashboardConfig.chartColumns(TimelineDataConnection.SPANS),
                new ChartCheck.Sample(TimelineTables.SPAN_COLUMNS, rows));

        assertThat(check.problems()).isEmpty();
        assertThat(check.stats()).containsEntry("bars", 1).containsEntry("markers", 1).containsEntry("lanes", 1);
        assertThat(TimelineDashboardConfig.chartColumns(TimelineDataConnection.SPANS))
                .filteredOn(column -> column.name().equals("start") || column.name().equals("end"))
                .extracting(ChartCheck.TableColumn::format)
                .containsOnly("DATE_TIME");
    }

    @Test
    void theQueryReadsTheDataConnectionOverThePeriodAndRunsWhenOpened() {
        final DashboardConfig config = build();

        assertThat(config.getTimeRange().getFrom()).isEqualTo("2026-11-09T00:00:00Z");
        assertThat(config.getTimeRange().getTo()).isEqualTo("2026-11-14T00:00:00Z");
        assertThat(config.getComponents()).extracting(ComponentConfig::getType, ComponentConfig::getId)
                .containsExactly(tuple("query", TimelineDashboardConfig.QUERY_ID),
                        tuple("vis", TimelineDashboardConfig.CHART_ID),
                        tuple("table", TimelineDashboardConfig.TABLE_ID),
                        tuple("table", TimelineDashboardConfig.CHART_TABLE_ID));
        final QueryComponentSettings query = (QueryComponentSettings) component(config, "query").getSettings();
        assertThat(query.getDataSource()).isEqualTo(DATA_CONNECTION);
        assertThat(query.getAutomate().isOpen()).isTrue();
    }

    @Test
    void theLevelsHaveNoLevelInputTheirDetailFixedWhenBuiltAndNamedInTheChartsTitle() {
        // Decided by the user 2026-11-30: the detail is chosen when the dashboard is built, its Data Connection
        // holding only those levels.
        final DashboardConfig config = TimelineDashboardConfig.build(DATA_CONNECTION, VISUALISATION,
                levelsPlan(TimelineDataConnection.TASKS));

        assertThat(config.getComponents()).extracting(ComponentConfig::getType).doesNotContain("list-input");
        assertThat(((QueryComponentSettings) component(config, "query").getSettings()).getExpression()
                .getChildren()).isNullOrEmpty();
        assertThat(component(config, "vis").getName()).isEqualTo("Timeline: Tasks, 2026-11-09 to 2026-11-14 "
                                                                 + "(Australia/Sydney)");
        assertThat(component(build(), "vis").getName()).isEqualTo("Timeline: Spans, 2026-11-09 to 2026-11-13 (UTC)");
        // A button offered before the detail was chosen: the default.
        assertThat(component(TimelineDashboardConfig.build(DATA_CONNECTION, VISUALISATION, levelsPlan(null)),
                "vis").getName()).startsWith("Timeline: Tasks,");
    }

    @Test
    void withItsEventsBesideItTheTableListsAClickedBarsEventsThatOpen() {
        final DocRef events = new DocRef(DataConnectionDoc.TYPE, "ev-uuid",
                "Timeline jsmith 2026-11-09 to 2026-11-13 (tasks, events)");

        final DashboardConfig config = TimelineDashboardConfig.build(DATA_CONNECTION, VISUALISATION, events,
                levelsPlan(TimelineDataConnection.TASKS));

        assertThat(config.getComponents()).extracting(ComponentConfig::getType, ComponentConfig::getId)
                .containsExactly(tuple("query", TimelineDashboardConfig.QUERY_ID),
                        tuple("query", TimelineDashboardConfig.EVENTS_QUERY_ID),
                        tuple("vis", TimelineDashboardConfig.CHART_ID),
                        tuple("table", TimelineDashboardConfig.TABLE_ID),
                        tuple("table", TimelineDashboardConfig.CHART_TABLE_ID));
        final QueryComponentSettings eventsQuery = (QueryComponentSettings) config.getComponents().get(1)
                .getSettings();
        assertThat(eventsQuery.getDataSource()).isEqualTo(events);
        assertThat(eventsQuery.getAutomate().isOpen()).isTrue();
        final TableComponentSettings table = (TableComponentSettings) component(config, "table").getSettings();
        assertThat(table.getQueryId()).isEqualTo(TimelineDashboardConfig.EVENTS_QUERY_ID);
        assertThat(table.getDataSourceRef()).isEqualTo(events);
        // Each event with its stream and event in Stroom, so it opens; the bars it is part of hidden.
        assertThat(table.getColumns()).extracting(Column::getName)
                .containsExactlyElementsOf(TimelineDataConnection.EVENT_COLUMNS);
        assertThat(table.getColumns()).filteredOn(column -> !column.isVisible()).extracting(Column::getName)
                .containsExactly(TimelineDataConnection.BARS_FIELD);
        assertThat(table.getColumns().getFirst().getSort().getDirection()).isEqualTo(SortDirection.ASCENDING);
        assertThat(table.getSelectionFilter()).singleElement().satisfies(filter -> {
            assertThat(filter.getComponentId()).isEqualTo(TimelineDashboardConfig.CHART_ID);
            assertThat(filter.getExpression().getChildren()).singleElement().isEqualTo(ExpressionTerm.builder()
                    .field("bars").condition(Condition.CONTAINS).value("|${component.vis-1.selection.id}|")
                    .build());
        });
        // Both queries share the pane above the chart.
        final TabLayoutConfig queries = (TabLayoutConfig) ((SplitLayoutConfig) config.getLayout()).getChildren()
                .getFirst();
        assertThat(queries.getTabs()).extracting(TabConfig::getId).containsExactly(TimelineDashboardConfig.QUERY_ID,
                TimelineDashboardConfig.EVENTS_QUERY_ID);
    }

    @Test
    void theChartDrawsItsOwnUnfilteredTableWithEachRolesColumnItsLaneAxisTitledByWhatTheLanesAre() {
        final DashboardConfig config = build();
        final VisComponentSettings chart = (VisComponentSettings) component(config, "vis").getSettings();

        // Chat 195: drawn from the filtered table, a click narrowed the chart's own data and its axis.
        assertThat(chart.getTableId()).isEqualTo(TimelineDashboardConfig.CHART_TABLE_ID);
        assertThat(chart.getVisualisation()).isEqualTo(VISUALISATION);
        assertThat(JsonUtil.readValue(chart.getJson(), Map.class)).isEqualTo(Map.ofEntries(Map.entry("start",
                        "start"), Map.entry("end", "end"), Map.entry("label", "label"), Map.entry("lane", "lane"),
                Map.entry("colour", "theme_label"), Map.entry("detail", "detail"), Map.entry("id", "span"),
                Map.entry("type", "kind"), Map.entry("events", "events"),
                Map.entry("yAxisName", "Device host name (host.name)"), Map.entry("maxCategories", "8")));

        final TableComponentSettings own = (TableComponentSettings) config.getComponents().stream()
                .filter(component -> TimelineDashboardConfig.CHART_TABLE_ID.equals(component.getId()))
                .findFirst()
                .orElseThrow()
                .getSettings();
        assertThat(own.getQueryId()).isEqualTo(TimelineDashboardConfig.QUERY_ID);
        assertThat(own.getDataSourceRef()).isEqualTo(DATA_CONNECTION);
        assertThat(own.getSelectionFilter()).isNullOrEmpty();
        // Its kind and action too, which its Colour can be set to in its settings.
        assertThat(own.getColumns()).extracting(Column::getName)
                .containsExactly("span", "start", "end", "label", "action", "lane", "kind", "theme_label", "events",
                        "detail");
        assertThat(own.getColumns().getLast().getExpression()).isEqualTo("${action}");

        // In a hidden tab behind the chart.
        final TabLayoutConfig chartPane = (TabLayoutConfig) ((SplitLayoutConfig) config.getLayout()).getChildren()
                .get(1);
        assertThat(chartPane.getTabs()).extracting(TabConfig::getId, TabConfig::getVisible)
                .containsExactly(tuple(TimelineDashboardConfig.CHART_ID, true),
                        tuple(TimelineDashboardConfig.CHART_TABLE_ID, false));
        assertThat(chartPane.getSelected()).isZero();
    }

    @Test
    void theLevelsChartsTooltipDetailIsEachRowsDescription() {
        assertThat(TimelineDashboardConfig.detailExpression(TimelineDataConnection.LEVELS))
                .isEqualTo("${description}");
        assertThat(TimelineDashboardConfig.chartStyle(new TimelineDashboardPlan("jsmith",
                TimelineDataConnection.LEVELS, "/a.csv", "hash", 1, FROM, TO, "A snapshot.",
                TimelineDashboardConfig.mappings(TimelineDataConnection.LEVELS, null, true, true), null)))
                .isEqualTo(Map.of("maxCategories", "8"));
    }

    @Test
    void theChartColoursAsManyAsTheChatsLegendShowsTheRestGreyAsOther() {
        // Decided by the user 2026-11-30: the chat's By-action legend shows 8, the top values then Other.
        final DashboardConfig config = TimelineDashboardConfig.build(DATA_CONNECTION, VISUALISATION,
                levelsPlan(TimelineDataConnection.TASKS));
        final VisComponentSettings chart = (VisComponentSettings) component(config, "vis").getSettings();
        assertThat(JsonUtil.readValue(chart.getJson(), Map.class)).containsEntry("maxCategories", "8");
        // The spans' too.
        assertThat(TimelineDashboardConfig.chartStyle(TimelineDashboardConfig.mappings(TimelineDataConnection.SPANS,
                null, true), null)).containsEntry("maxCategories", "8");
    }

    @Test
    void theLevelsDayLanesAreEachDrawnOverTheirOwnDayAsTheChatsChartDrawsThem() {
        // Decided by the user 2026-11-30: drawn on the period's time, day lanes made a staircase across the days.
        assertThat(TimelineDashboardConfig.chartStyle(TimelineDashboardConfig.mappings(TimelineDataConnection.LEVELS,
                null, false, true), "Day (Australia/Sydney)"))
                .isEqualTo(Map.of("yAxisName", "Day (Australia/Sydney)", "timeOfDay", "true", "maxCategories", "8"));
        assertThat(TimelineDashboardConfig.chartStyle(TimelineDashboardConfig.mappings(TimelineDataConnection.LEVELS,
                "day", false, true), null)).containsEntry("timeOfDay", "true");
        // Weeks, themes, hosts and one lane combined are drawn on the period's time; so are the spans' lanes.
        for (final String lanes : new String[]{"theme", "host", "combined"}) {
            assertThat(TimelineDashboardConfig.chartStyle(TimelineDashboardConfig.mappings(
                    TimelineDataConnection.LEVELS, lanes, false, true), null)).as(lanes)
                    .doesNotContainKey("timeOfDay");
        }
        assertThat(TimelineDashboardConfig.chartStyle(TimelineDashboardConfig.mappings(TimelineDataConnection.LEVELS,
                null, true, true), null)).doesNotContainKey("timeOfDay");
        assertThat(TimelineDashboardConfig.chartStyle(TimelineDashboardConfig.mappings(TimelineDataConnection.SPANS,
                null, false, true), null)).doesNotContainKey("timeOfDay");

        // The chart's settings on the dashboard say so.
        final VisComponentSettings chart = (VisComponentSettings) component(TimelineDashboardConfig.build(
                DATA_CONNECTION, VISUALISATION, levelsPlan(TimelineDataConnection.TASKS)), "vis").getSettings();
        assertThat(JsonUtil.readValue(chart.getJson(), Map.class)).containsEntry("timeOfDay", "true")
                .containsEntry("lane", "day");
    }

    @Test
    void theTableIsTypedInTimeOrderAndAClickOnABarFiltersItToTheBarsInterval() {
        final TableComponentSettings table = (TableComponentSettings) component(build(), "table").getSettings();

        assertThat(table.getQueryId()).isEqualTo(TimelineDashboardConfig.QUERY_ID);
        assertThat(table.getDataSourceRef()).isEqualTo(DATA_CONNECTION);
        assertThat(table.extractValues()).isFalse();
        // The lane column headed by what the lanes are; the rest by their names.
        assertThat(table.getColumns()).extracting(Column::getName).isEqualTo(TimelineTables.SPAN_COLUMNS.stream()
                .map(name -> "lane".equals(name)
                        ? "Device host name (host.name)"
                        : name)
                .toList());
        assertThat(table.getColumns()).filteredOn(column -> "lane".equals(column.getId()))
                .extracting(Column::getExpression).containsExactly("${lane}");
        assertThat(table.getColumns()).filteredOn(column -> column.getFormat().getType() != Type.TEXT)
                .extracting(Column::getName, column -> column.getFormat().getType())
                .containsExactly(tuple("start", Type.DATE_TIME), tuple("end", Type.DATE_TIME),
                        tuple("events", Type.NUMBER));
        assertThat(table.getColumns()).filteredOn(column -> column.getSort() != null)
                .singleElement()
                .satisfies(column -> {
                    assertThat(column.getName()).isEqualTo("start");
                    assertThat(column.getSort().getDirection()).isEqualTo(SortDirection.ASCENDING);
                });
        assertThat(table.getColumns().getFirst().getExpression()).isEqualTo("${span}");

        final ComponentSelectionHandler filter = table.getSelectionFilter().getFirst();
        assertThat(filter.getComponentId()).isEqualTo(TimelineDashboardConfig.CHART_ID);
        assertThat(filter.isEnabled()).isTrue();
        final List<ExpressionItem> terms = filter.getExpression().getChildren();
        assertThat(terms).extracting(item -> ((ExpressionTerm) item).getField(),
                        item -> ((ExpressionTerm) item).getCondition(), item -> ((ExpressionTerm) item).getValue())
                .containsExactly(
                        tuple("start", Condition.GREATER_THAN_OR_EQUAL_TO, "${component.vis-1.selection.from}"),
                        tuple("start", Condition.LESS_THAN_OR_EQUAL_TO, "${component.vis-1.selection.to}"));
    }

    @Test
    void theTableShowsEveryRowOfALargeTimeline() {
        final TimelineDashboardPlan plan = plan(150_000);

        final TableComponentSettings table = (TableComponentSettings) component(TimelineDashboardConfig.build(
                DATA_CONNECTION, VISUALISATION, plan), "table").getSettings();

        assertThat(table.getMaxResults()).containsExactly(150_000L);
    }

    private static DashboardConfig build() {
        return TimelineDashboardConfig.build(DATA_CONNECTION, VISUALISATION, plan(2));
    }

    private static TimelineDashboardPlan levelsPlan(final String detail) {
        return new TimelineDashboardPlan("jsmith", TimelineDataConnection.LEVELS, "/a.csv", "hash", 10, FROM, TO,
                "A snapshot.", TimelineDashboardConfig.mappings(TimelineDataConnection.LEVELS, null, true), null,
                List.of(), detail, "Australia/Sydney", null, null);
    }

    private static TimelineDashboardPlan plan(final int rows) {
        return new TimelineDashboardPlan("jsmith", TimelineDataConnection.SPANS,
                "/outputs/timelines/jsmith/spans.csv", "hash", rows, FROM, TO, "A snapshot.",
                TimelineDashboardConfig.mappings(TimelineDataConnection.SPANS, null, true),
                "Device host name (host.name)");
    }

    private static ComponentConfig component(final DashboardConfig config, final String type) {
        return config.getComponents().stream()
                .filter(component -> type.equals(component.getType()))
                .findFirst()
                .orElseThrow();
    }
}
