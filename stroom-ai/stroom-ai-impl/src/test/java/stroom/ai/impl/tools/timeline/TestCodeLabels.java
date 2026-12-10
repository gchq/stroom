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

import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Activity;
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Characterised;
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Named;
import stroom.ai.impl.tools.timeline.ActivityCharacterisation.Placement;
import stroom.ai.impl.tools.timeline.ThematicSpans.Levels;
import stroom.ai.impl.tools.timeline.ThematicSpans.Unit;
import stroom.ai.impl.tools.timeline.TimelineSessions.Event;
import stroom.ai.impl.tools.timeline.TimelineSessions.Role;
import stroom.ai.impl.tools.timeline.TimelineSpans.Kind;
import stroom.ai.impl.tools.timeline.TimelineSpans.Span;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TestCodeLabels {

    private final Map<String, Event> events = new LinkedHashMap<>();

    @Test
    void childrenAreListedEachOnceWithoutCountsAsManyAsFitWithHowManyMore() {
        assertThat(CodeLabels.listed(List.of("Build agent (12 events)", "Run tests (1 event)", "build agent",
                "Deploy"))).isEqualTo("Build agent, Run tests, Deploy");
        final List<String> many = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            many.add("Edit the payment service part " + i);
        }
        assertThat(CodeLabels.listed(many)).isEqualTo("Edit the payment service part 0, Edit the payment service "
                                                       + "part 1 +10")
                .hasSizeLessThanOrEqualTo(TimelineSpans.MAX_LABEL_CHARS);
        // One too long alone: cut from the middle, the rest counted.
        assertThat(CodeLabels.listed(List.of("x".repeat(200), "Run tests")))
                .hasSizeLessThanOrEqualTo(TimelineSpans.MAX_LABEL_CHARS).endsWith("x +1");
        assertThat(CodeLabels.listed(List.of())).isEmpty();
        assertThat(CodeLabels.listed(List.of(" (3 events)"))).isEmpty();
    }

    @Test
    void aThemeCodeGroupedAndNotNamedIsLabelledByWhatWasDoneAndWhatItShares() {
        // Chat 197 (2026-11-29): themes titled by their shared value alone, e.g. "ledger redesign".
        final Span one = span(1, "e1", "e2");
        final Span two = span(2, "e3");
        final Unit coded = new Unit("m1", Unit.SPANS, "ws-01", 0L, 3L, "ledger redesign", "code: sharing ledger "
                + "redesign", List.of("s1", "s2"), List.of(), null, null);
        final Unit namedByModel = new Unit("m2", Unit.SPANS, "ws-01", 0L, 3L, "ledger", "code: sharing ledger",
                List.of("s2"), List.of(), null, null).named("Plan the ledger redesign", null);
        final Unit modelsOwn = new Unit("m3", Unit.SPANS, "ws-01", 0L, 3L, "Write tests", "model: chain",
                List.of("s1"), List.of(), null, null);

        final Levels levels = CodeLabels.themes(new Levels(List.of(coded, namedByModel, modelsOwn), 0, 0, null),
                Map.of("m2", new Named("Plan the ledger redesign", null)), EventLabels.PLAIN, Map.of("s1", one,
                        "s2", two), events);

        assertThat(levels.units()).extracting(Unit::label).containsExactly("View/Edit ledger redesign (3 events)",
                "Plan the ledger redesign", "Write tests");
    }

    @Test
    void anActivityTheModelDidntNameIsLabelledByItsChildrenElseByItsEventsAndANamedOneKeepsItsName() {
        // Chat 197 (2026-11-29): a parent titled "\\fs01\engineering\build.log" over a child "Build agent".
        final Span build = span(1, "e1", "e2");
        final Span test = span(2, "e3");
        final Span alone = span(3, "e4");
        final Span named = span(4, "e5");
        final Unit agent = new Unit("m1", Unit.SPANS, "ws-01", 0L, 3L, "Build agent", "code: x", List.of("s1"),
                List.of(), null, null);
        final Unit tests = new Unit("m2", Unit.SPANS, "ws-01", 0L, 3L, "Run tests (1 event)", "code: y",
                List.of("s2"), List.of(), null, null);
        final Characterised characterised = characterised(Set.of("a3"), activity("a1",
                "\\\\fs01\\engineering\\build.log"), activity("a2", "\\\\fs01\\engineering\\mail.pst"),
                activity("a3", "Read the mail archive"));

        final Characterised labelled = CodeLabels.activities(characterised, new Levels(List.of(tests, agent), 0, 0,
                null), List.of(build, test, alone, named), events, EventLabels.PLAIN);

        assertThat(labelled.activities()).extracting(Activity::label).containsExactly("Build agent, Run tests",
                "View \\\\fs01\\engineering\\mail.pst (1 event)", "Read the mail archive");
        // Where which were named isn't known, every name is kept.
        assertThat(CodeLabels.activities(characterised(null, activity("a1", "build.log")), Levels.NONE,
                List.of(build), events, EventLabels.PLAIN).activities()).extracting(Activity::label)
                .containsExactly("build.log");
    }

    // A span of the person's activity, its events viewing or editing the thing it is of; s1 and s2 in a1, s3 in
    // a2, s4 in a3.
    private Span span(final int number, final String... ids) {
        final String thing = number == 3
                ? "\\\\fs01\\engineering\\mail.pst"
                : "Ledger redesign.docx - Word";
        for (int i = 0; i < ids.length; i++) {
            events.put(ids[i], new Event(i, 0, ids[i], Role.ACTION, i == 1
                    ? "edit"
                    : "view", "ws-01", "winword.exe", thing, null, null, null, null, null));
        }
        return new Span(number, Kind.ACTIVITY, 0L, 3L, "winword.exe", "ws-01", "ws-01", "Endpoint",
                List.of(ids), "by: activity", "", false, Map.of(), "", null, null, null, null, null, null);
    }

    private static Activity activity(final String id, final String label) {
        return new Activity(id, label, List.of(), List.of(), List.of(), List.of(), 0L, 0, 0, false, List.of());
    }

    private static Characterised characterised(final Set<String> named, final Activity... activities) {
        final Map<String, Placement> sessions = Map.of(
                "s1", new Placement("s1", "a1", "graph", null, null),
                "s2", new Placement("s2", "a1", "graph", null, null),
                "s3", new Placement("s3", "a2", "graph", null, null),
                "s4", new Placement("s4", "a3", "graph", null, null));
        return new Characterised(List.of(activities), sessions, Map.of(), List.of(), Map.of(), 0, 0, 0, 0.0,
                List.of(), null, null, false, null, null, named);
    }
}
