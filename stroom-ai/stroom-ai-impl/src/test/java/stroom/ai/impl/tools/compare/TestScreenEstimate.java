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

import stroom.ai.impl.FakeTabWorkspace;
import stroom.ai.impl.tools.compare.AggregateQuery.Bucket;
import stroom.ai.impl.tools.compare.AggregateQuery.Kind;
import stroom.ai.impl.tools.compare.AggregateQuery.Metric;
import stroom.ai.impl.tools.compare.AggregateRunner.Context;
import stroom.ai.impl.tools.instructions.ScoringPolicy;
import stroom.ai.impl.workspace.SessionWorkspace;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// A population screen's estimate ([ScreenEstimate]): the pages of every aggregate by person read in pages counted,
/// the working hours' extra aggregates among them, one for each part of a period over which the zone's offset
/// changes by part of an hour.
class TestScreenEstimate {

    private static final int CHAT = 3;
    // Lord Howe Island leaves daylight saving (UTC+11:00 to +10:30) on 5 April 2026.
    private static final ZoneId LORD_HOWE = ZoneId.of("Australia/Lord_Howe");
    private static final LocalDate FROM = LocalDate.of(2026, 3, 2);
    private static final LocalDate TO = LocalDate.of(2026, 4, 27);
    private static final String ROOT = "/outputs/compare/";
    private static final String FOLDER = ROOT + "population/pages/";

    @TempDir
    Path tempDir;

    private FakeTabWorkspace files;
    private CompareFixtures fixtures;
    private final Context context = new Context(LORD_HOWE, Duration.ofMinutes(1), 1, () -> false);

    @BeforeEach
    void setUp() {
        files = new FakeTabWorkspace(tempDir);
        fixtures = new CompareFixtures(LORD_HOWE);
        for (int i = 0; i < 6; i++) {
            fixtures.workdays("p" + i, FROM, TO, 9, 17, date -> 2, date -> Map.of());
        }
    }

    @Test
    void theWorkingHoursAggregatesOfEachPartOfThePeriodAreCounted() {
        final Instant from = FROM.atStartOfDay(LORD_HOWE).toInstant();
        final Instant to = TO.atStartOfDay(LORD_HOWE).toInstant();
        final ScoringProfile profile = ScoringProfile.of(ScoringPolicy.parse("- working hours: Mon-Fri 08:15-17:45",
                "the skill 'Late work'"), 182, 365, List.of());
        final List<AggregateQuery> outside = profile.outsideHoursQueries(CompareFixtures.SOURCE, Map.of(),
                CompareFixtures.PERSON_FIELD, from, to, LORD_HOWE);
        final Map<String, AggregateQuery> daily = Map.of(PopulationScreen.DAILY, daily(from, to));
        final Map<String, AggregateQuery> withOutside = new LinkedHashMap<>(daily);
        for (int part = 0; part < outside.size(); part++) {
            withOutside.put(ScoringProfile.outsideHoursKey(part), outside.get(part));
        }

        final Map<String, AggregateQuery> withOne = new LinkedHashMap<>(daily);
        withOne.put(ScoringProfile.outsideHoursKey(0), outside.getFirst());

        final ScreenEstimate alone = estimate(daily);
        final ScreenEstimate one = estimate(withOne);
        final ScreenEstimate both = estimate(withOutside);

        // Either side of the change, each read in pages as the daily aggregate is, so each adds pages and time.
        assertThat(outside).hasSize(2);
        assertThat(alone.people(0)).isEqualTo(6);
        assertThat(one.pages()).isGreaterThan(alone.pages());
        assertThat(both.pages()).isGreaterThan(one.pages());
        assertThat(both.time()).isGreaterThan(one.time());
    }

    private ScreenEstimate estimate(final Map<String, AggregateQuery> paged) {
        return ScreenEstimate.count(List.of(CompareFixtures.SOURCE.name()), List.of(paged), pages(),
                fixtures.aggregates(), context);
    }

    private ScreenPages pages() {
        return new ScreenPages(fixtures.aggregates(), new SessionWorkspace(files.workspace(), CHAT), FOLDER, context,
                ScreenPages.PAGE_SIZE, ROOT, Long.MAX_VALUE);
    }

    private static AggregateQuery daily(final Instant from, final Instant to) {
        return new AggregateQuery(CompareFixtures.SOURCE, Map.of(), from, to, Bucket.DAY,
                List.of(CompareFixtures.PERSON_FIELD), List.of(new Metric(Kind.COUNT, null, ActivityProfiles.EVENTS)),
                ActivityProfiles.MAX_ROWS);
    }
}
