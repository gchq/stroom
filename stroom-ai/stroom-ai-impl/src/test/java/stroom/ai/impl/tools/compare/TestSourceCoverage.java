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

package stroom.ai.impl.tools.compare;

import stroom.ai.impl.tools.compare.ActivityProfiles.Day;
import stroom.ai.impl.tools.compare.ActivityProfiles.Fields;
import stroom.ai.impl.tools.compare.ActivityProfiles.Population;
import stroom.ai.impl.tools.compare.ActivityScoring.Scored;
import stroom.ai.impl.tools.compare.ActivityScoring.SourceData;
import stroom.ai.impl.tools.compare.ActivityScoring.Spec;
import stroom.ai.impl.tools.compare.ActivityScoring.Unit;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

/// A silenced sensor in compare_activity: the share of the person's active days each usual source reports them,
/// scored as any other feature, so a drop while the source still reports for others is a finding.
class TestSourceCoverage {

    private static final ZoneId ZONE = ZoneId.of("Australia/Sydney");
    private static final LocalDate FROM = LocalDate.of(2026, 1, 5);
    private static final LocalDate WINDOW_FROM = LocalDate.of(2026, 5, 4);
    private static final LocalDate WINDOW_TO = LocalDate.of(2026, 6, 1);
    private static final LocalDate STEP = LocalDate.of(2026, 5, 11);
    private static final Fields NO_FIELDS = new Fields(List.of(), List.of());
    private static final Spec SPEC = new Spec(FROM, WINDOW_FROM, WINDOW_FROM, WINDOW_TO, Unit.WEEK, List.of(), ZONE);

    @Test
    void aUsualSourceSilentOnThePersonsActiveDaysWhileReportingForOthersIsAFinding() {
        final SourceData auth = source("Auth", workday(), workday());
        // The endpoint stops reporting the person from the step, while it still reports for others.
        final SourceData endpoint = source("Endpoint", workday().and(date -> date.isBefore(STEP)), workday());

        final List<SourceData> applied = SourceCoverage.apply(SPEC, List.of(auth, endpoint));

        final SortedMap<LocalDate, Double> coverage = applied.get(1).extra().get(SourceCoverage.FEATURE);
        assertThat(coverage).containsEntry(LocalDate.of(2026, 5, 8), 1.0).containsEntry(STEP, 0.0)
                // A weekend the person was active in no other source: not counted.
                .doesNotContainKey(LocalDate.of(2026, 5, 9));
        // The auth source, reported on every day the endpoint saw them, is covered throughout.
        assertThat(applied.getFirst().extra().get(SourceCoverage.FEATURE).values()).containsOnly(1.0);
        final Scored scored = ActivityScoring.score(SPEC, applied.get(1));
        assertThat(scored.findings()).filteredOn(finding -> finding.feature().equals(SourceCoverage.FEATURE))
                .isNotEmpty().first().satisfies(finding -> {
                    assertThat(finding.value()).isZero();
                    assertThat(finding.evidence()).contains(SourceCoverage.LABEL + " 0 in the week from 2026-05-11");
                    assertThat(finding.alternative()).contains("its agent on their host stopped reporting");
                });
        assertThat(ActivityScoring.score(SPEC, applied.getFirst()).findings())
                .noneMatch(finding -> finding.feature().equals(SourceCoverage.FEATURE));
    }

    @Test
    void aSourceSilentForEveryoneIsAnOutageNotScored() {
        final SourceData auth = source("Auth", workday(), workday());
        final SourceData endpoint = source("Endpoint", workday().and(date -> date.isBefore(STEP)),
                workday().and(date -> date.isBefore(STEP)));

        final SortedMap<LocalDate, Double> coverage = SourceCoverage.apply(SPEC, List.of(auth, endpoint)).get(1)
                .extra().get(SourceCoverage.FEATURE);

        assertThat(coverage).isNotEmpty();
        assertThat(coverage.keySet()).allMatch(date -> date.isBefore(STEP));
        assertThat(coverage.values()).containsOnly(1.0);
    }

    @Test
    void aSourceThatRarelyReportsThePersonOrHasTooFewDaysOrStandsAloneIsntUsual() {
        final SourceData auth = source("Auth", workday(), workday());
        // Reports the person on Mondays only: a fifth of their active days.
        final SourceData mail = source("Mail", workday().and(date -> date.getDayOfWeek().getValue() == 1),
                workday());
        final Spec shortBaseline = new Spec(LocalDate.of(2026, 4, 27), WINDOW_FROM, WINDOW_FROM, WINDOW_TO, Unit.WEEK,
                List.of(), ZONE);

        assertThat(SourceCoverage.series(SPEC, List.of(auth, mail), 1)).isNull();
        // A week of baseline: five active days, short of ten.
        assertThat(SourceCoverage.series(shortBaseline, List.of(auth, source("Endpoint", workday(), workday())), 1))
                .isNull();
        final List<SourceData> alone = List.of(auth);
        assertThat(SourceCoverage.apply(SPEC, alone)).isSameAs(alone);
    }

    @Test
    void aSourceWithNoPopulationCountsTheDaysItHoldsThePersonsEvents() {
        final SourceData auth = source("Auth", workday(), workday());
        final SourceData bare = new SourceData("Bare", "by person id", NO_FIELDS, days(workday()), new TreeMap<>(),
                Map.of(), Set.of(), new TreeMap<>(), null);

        assertThat(SourceCoverage.series(SPEC, List.of(auth, bare), 1).values()).containsOnly(1.0);
    }

    private static Predicate<LocalDate> workday() {
        return date -> date.getDayOfWeek().getValue() <= 5;
    }

    // A source with the person's events on the days given, and data for anyone on the days held.
    private static SourceData source(final String name,
                                     final Predicate<LocalDate> person,
                                     final Predicate<LocalDate> held) {
        final SortedMap<LocalDate, Population> population = new TreeMap<>();
        for (LocalDate date = FROM; date.isBefore(WINDOW_TO); date = date.plusDays(1)) {
            if (held.test(date)) {
                population.put(date, new Population(100, 10));
            }
        }
        return new SourceData(name, "by person id", NO_FIELDS, days(person), new TreeMap<>(), Map.of(),
                Set.of(), population, null);
    }

    private static SortedMap<LocalDate, Day> days(final Predicate<LocalDate> person) {
        final SortedMap<LocalDate, Day> days = new TreeMap<>();
        for (LocalDate date = FROM; date.isBefore(WINDOW_TO); date = date.plusDays(1)) {
            if (person.test(date)) {
                days.put(date, new Day(date, 40, 8, 540, 1_020, Map.of(), Map.of()));
            }
        }
        return days;
    }
}
