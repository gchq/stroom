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

import stroom.ai.impl.tools.timeline.EventXmlClassifier.Route;
import stroom.ai.impl.tools.timeline.TimelineFields.Origin;
import stroom.ai.impl.tools.timeline.TimelineRun.SourceNote;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// A partial timeline marked incomplete: a quarter of its events unclassified, its user field guessed, or its reading
/// cut short; whole otherwise.
class TestTimelineCompleteness {

    private static final List<String> NAMES = List.of("Endpoint", "Proxy");

    @Test
    void aQuarterOfTheEventsUnclassifiedIsIncompleteAndLessIsnt() {
        final List<String> quarter = TimelineCompleteness.reasons(Map.of(0, routes(60, 15), 1, routes(15, 10)),
                NAMES, List.of(), null);
        final List<String> less = TimelineCompleteness.reasons(Map.of(0, routes(76, 24)), NAMES, List.of(), null);

        assertThat(quarter).singleElement().asString().startsWith("25 of 100 events (25%) weren't classified ("
                                                                  + "Endpoint 15, Proxy 10)")
                .endsWith("give their types' roles (## Event types lines in the AGENTS doc where the index is, or "
                          + "roles in the call)");
        assertThat(less).isEmpty();
        assertThat(TimelineCompleteness.reasons(Map.of(), NAMES, List.of(), null)).isEmpty();
        assertThat(TimelineCompleteness.reasons(null, null, null, null)).isEmpty();
    }

    @Test
    void aUserFieldFoundByAGuessIsIncompleteAndOneFromTheSiteOrTheUserIsnt() {
        final List<SourceNote> notes = List.of(
                note("Endpoint", Origin.CONVENTION.description() + " (ecs)", null),
                note("Proxy", Origin.DOCUMENTATION.description(), null),
                note("Mail", Origin.INDEX_DOCUMENTATION.description(), null),
                note("Auth", Origin.AGENTS.description() + " (/Feeds)", null),
                note("Badge", Origin.ASKED.description(), null),
                // Left out: not part of the timeline, so not what makes it partial.
                note("Old", Origin.CONVENTION.description(), "no events of jsmith in the period"));

        final List<String> reasons = TimelineCompleteness.reasons(Map.of(), NAMES, notes, null);

        assertThat(reasons).hasSize(2);
        assertThat(reasons.getFirst()).isEqualTo("Endpoint's user field UserId was found by the field convention "
                + "(ecs), a guess no one has confirmed: confirm it with a ## Fields line in the AGENTS doc where the "
                + "index is (fields_lines_to_offer has it), or give sources [{index, user}]");
        assertThat(reasons.get(1)).startsWith("Proxy's user field UserId was found by the index's documentation");
        assertThat(TimelineCompleteness.guessed(null)).isFalse();
    }

    @Test
    void readingCutShortIsIncompleteAndEveryReasonLeadsTheResultTogether() {
        final List<String> reasons = TimelineCompleteness.reasons(Map.of(0, routes(10, 90)), NAMES,
                List.of(note("Endpoint", Origin.CONVENTION.description(), null)),
                "Reading stopped at the events cap (stroom.ai.workspace.timelineMaxEvents): narrow the period.");

        assertThat(reasons).hasSize(3);
        assertThat(reasons.getLast()).isEqualTo("not every event of the period was read (reading stopped at the "
                                                + "events cap (stroom.ai.workspace.timelineMaxEvents): narrow the "
                                                + "period)");
        assertThat(TimelineCompleteness.lead(reasons)).startsWith("Incomplete: 90 of 100 events (90%)")
                .contains("; Endpoint's user field").endsWith("narrow the period).");
        assertThat(TimelineCompleteness.lead(List.of())).isNull();
        assertThat(TimelineCompleteness.lead(null)).isNull();
        assertThat(TimelineCompleteness.reasons(Map.of(), NAMES, List.of(), " ")).isEmpty();
    }

    @Test
    void anIncompleteTimelinesChartTitlesSaySoOnce() {
        assertThat(TimelineCompleteness.title("jsmith: spans by host", List.of("x")))
                .isEqualTo("jsmith: spans by host (incomplete)");
        assertThat(TimelineCompleteness.title("jsmith: spans by host (incomplete)", List.of("x")))
                .isEqualTo("jsmith: spans by host (incomplete)");
        assertThat(TimelineCompleteness.title("jsmith: spans by host", List.of())).isEqualTo("jsmith: spans by host");
        assertThat(TimelineCompleteness.title(null, List.of("x"))).isNull();
        assertThat(new TimelineDashboardPlan("jsmith", TimelineDataConnection.SPANS, "/p", "h", 1, 0, 1, "d",
                Map.of("label", "label"), null, List.of("x")).chartTitle())
                .isEqualTo("Timeline: Spans, 1970-01-01 (UTC) (incomplete)");
        assertThat(new TimelineDashboardPlan("jsmith", TimelineDataConnection.SPANS, "/p", "h", 1, 0, 1, "d",
                Map.of("label", "label"), null).chartTitle()).isEqualTo("Timeline: Spans, 1970-01-01 (UTC)");
    }

    @Test
    void anIncompleteSnapshotAndPlanKeepTheirReasonsThroughJsonAndOldOnesReadAsWhole() {
        final TimelineSnapshot snapshot = new TimelineSnapshot("jsmith", 0, 1, "UTC", "detail", null, List.of("A"),
                false, 2, Map.of(), List.of("reading cut short"));
        final TimelineDashboardPlan plan = new TimelineDashboardPlan("jsmith", TimelineDataConnection.SPANS, "/p",
                "h", 1, 0, 1, "d", Map.of("label", "label"), null, List.of("reading cut short"));

        assertThat(JsonUtil.readValue(JsonUtil.writeValueAsString(snapshot, false),
                TimelineSnapshot.class).incomplete()).containsExactly("reading cut short");
        assertThat(TimelineDashboardPlan.fromJson(plan.toJson()).incomplete()).containsExactly("reading cut short");
        assertThat(JsonUtil.readValue("{\"entity\":\"jsmith\",\"fromMs\":0,\"toMs\":1}",
                TimelineSnapshot.class).incomplete()).isEmpty();
        assertThat(TimelineDataConnection.description(snapshot, TimelineDataConnection.SPANS))
                .startsWith("Incomplete: reading cut short. A snapshot of jsmith's activity timeline");
        assertThat(TimelineDataConnection.description(new TimelineSnapshot("jsmith", 0, 1, "UTC", "detail", null,
                List.of("A"), false, 2, Map.of()), TimelineDataConnection.SPANS)).startsWith("A snapshot of");
    }

    private static Map<Route, Integer> routes(final int classified, final int none) {
        final Map<Route, Integer> routes = new EnumMap<>(Route.class);
        routes.put(Route.XML, classified);
        routes.put(Route.NONE, none);
        return routes;
    }

    private static SourceNote note(final String name, final String from, final String leftOut) {
        return new SourceNote(name, name.toLowerCase(), "UserId", from, null, leftOut, PersonScope.By.PERSON, null,
                List.of());
    }
}
