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

import stroom.ai.impl.tools.compare.ActivityProfiles.Fields;
import stroom.ai.impl.tools.compare.ActivityScoring.Finding;
import stroom.ai.impl.tools.compare.ActivityScoring.Kind;
import stroom.ai.impl.tools.compare.ActivityScoring.Scored;
import stroom.ai.impl.tools.compare.ActivityScoring.Spec;
import stroom.ai.impl.tools.compare.ActivityScoring.Unit;
import stroom.ai.impl.tools.compare.AggregateRunner.Table;
import stroom.ai.impl.tools.instructions.ScoringPolicy;
import stroom.ai.impl.tools.timeline.EventChains;

import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

class TestScoringProfile {

    private static final ZoneId ZONE = ZoneId.of("Australia/Sydney");
    private static final LocalDate BASE_FROM = LocalDate.of(2026, 1, 5);
    private static final LocalDate WINDOW_FROM = LocalDate.of(2026, 5, 4);
    private static final LocalDate WINDOW_TO = LocalDate.of(2026, 6, 1);
    private static final LocalDate STEP = LocalDate.of(2026, 5, 11);
    private static final String FROM = "the skill 'Leaver review'";
    private static final Set<DayOfWeek> WEEKDAYS = EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY);

    @Test
    void thePolicysDefaultsAreTheCodes() {
        assertThat(ScoringPolicy.DEFAULT_THRESHOLD).isEqualTo(ActivityScoring.Z_THRESHOLD);
        assertThat(ScoringPolicy.DEFAULT_TOP).isEqualTo(PopulationScreen.RANKED_FINDINGS);
        assertThat(ScoringPolicy.MAX_DAYS).isEqualTo(CompareActivityTool.MAX_DAYS);
        assertThat(ScoringProfile.DEFAULT.threshold()).isEqualTo(ActivityScoring.Z_THRESHOLD);
        assertThat(ScoringProfile.DEFAULT.isDefault()).isTrue();
    }

    @Test
    void eachFeatureIsOfAGroupAndTheGuardsOfNone() {
        assertThat(ScoringProfile.group(ActivityScoring.EVENTS)).isEqualTo(ScoringPolicy.VOLUME);
        assertThat(ScoringProfile.group(ActivityScoring.ACTIVE_HOURS)).isEqualTo(ScoringPolicy.VOLUME);
        assertThat(ScoringProfile.group(ActivityScoring.SUM + "bytes")).isEqualTo(ScoringPolicy.VOLUME);
        assertThat(ScoringProfile.group(ActivityScoring.CATEGORY + "webmail")).isEqualTo(ScoringPolicy.VOLUME);
        assertThat(ScoringProfile.group(ActivityScoring.EXTRA + "category:webmail")).isEqualTo(ScoringPolicy.VOLUME);
        assertThat(ScoringProfile.group(ActivityScoring.FIRST)).isEqualTo(ScoringPolicy.RHYTHM);
        assertThat(ScoringProfile.group(ActivityScoring.LAST)).isEqualTo(ScoringPolicy.RHYTHM);
        assertThat(ScoringProfile.group(ActivityScoring.RHYTHM)).isEqualTo(ScoringPolicy.RHYTHM);
        assertThat(ScoringProfile.group(ActivityScoring.DISTINCT + "host")).isEqualTo(ScoringPolicy.BREADTH);
        assertThat(ScoringProfile.group(ActivityScoring.NOVEL + "host")).isEqualTo(ScoringPolicy.NOVELTY);
        assertThat(ScoringProfile.group(RareValues.FEATURE + "domain")).isEqualTo(ScoringPolicy.NOVELTY);
        assertThat(ScoringProfile.group(ActivityScoring.PEERS)).isEqualTo(ScoringPolicy.PEERS);
        assertThat(ScoringProfile.group(ScreenRoles.PERIOD + "on_site hours")).isEqualTo(ScoringPolicy.PERIODS);
        assertThat(ScoringProfile.group(ActivityLocation.COUNTRY + ":new")).isEqualTo(ScoringPolicy.LOCATION);
        assertThat(ScoringProfile.group(ActivityAccess.FEATURE + ":share")).isEqualTo(ScoringPolicy.ACCESS);
        assertThat(ScoringProfile.group(TargetScoring.PREFIX + "events")).isEqualTo(ScoringPolicy.TARGETS);
        // The guards' own: never a group a skill can leave out.
        assertThat(ScoringProfile.group(SourceCoverage.FEATURE)).isNull();
        assertThat(ScoringProfile.group(ExcludedPatterns.EVENTS + "beacon: x*")).isNull();
        assertThat(ScoringProfile.group(ScreenAccounts.SHARED)).isNull();
        assertThat(ScoringProfile.group(ScreenAccounts.ORPHAN)).isNull();
    }

    @Test
    void theDefaultKeepsEveryFindingAndWeighsItAsItScored() {
        final List<Finding> findings = List.of(finding(ActivityScoring.EVENTS, 4), finding(ActivityScoring.FIRST, 6));

        assertThat(ScoringProfile.DEFAULT.kept(findings)).isEqualTo(findings);
        assertThat(ScoringProfile.DEFAULT.weighted(findings.getFirst())).isEqualTo(4);
        assertThat(ScoringProfile.DEFAULT.line()).isEqualTo("Scoring profile: the default.");
        assertThat(ScoringProfile.DEFAULT.json()).containsEntry("profile", "default")
                .containsEntry("differs", List.of()).containsEntry("threshold", ActivityScoring.Z_THRESHOLD)
                .containsEntry(ScoringProfile.NOT_SCORED_KEY, List.of())
                .containsEntry("rank", "top 3 features");
    }

    @Test
    void aProfileKeepsOnlyItsFeaturesAtItsThresholdButEveryGuardsFinding() {
        final ScoringProfile profile = profile("- features: rhythm, breadth\n- threshold: 5");

        assertThat(profile.keeps(finding(ActivityScoring.EVENTS, 20))).isFalse();
        assertThat(profile.keeps(finding(ActivityScoring.FIRST, 4))).isFalse();
        assertThat(profile.keeps(finding(ActivityScoring.FIRST, 5))).isTrue();
        assertThat(profile.keeps(finding(ActivityScoring.DISTINCT + "host", 7))).isTrue();
        // A guard's own finding: always kept, whatever its score or the groups.
        assertThat(profile.keeps(finding(SourceCoverage.FEATURE, 3.5))).isTrue();
        assertThat(profile.keeps(finding(ExcludedPatterns.EVENTS + "beacon: x*", 3.5))).isTrue();
        assertThat(profile.keeps(finding(ScreenAccounts.SHARED, 3.5))).isTrue();
        // Every person kept, with none where none is.
        final Map<String, List<Finding>> people = new LinkedHashMap<>();
        people.put("a", List.of(finding(ActivityScoring.EVENTS, 9)));
        people.put("b", List.of(finding(ActivityScoring.FIRST, 9)));
        assertThat(profile.kept(people)).containsOnlyKeys("a", "b");
        assertThat(profile.kept(people).get("a")).isEmpty();
    }

    @Test
    void weightsAndTheRankRuleDecideWhatARankSums() {
        final ScoringProfile weighted = profile("- weight rhythm: 3\n- rank: top 1 features");
        final List<Finding> own = List.of(finding(ActivityScoring.EVENTS, 10), finding(ActivityScoring.FIRST, 4));

        assertThat(weighted.weighted(own.get(1))).isEqualTo(12);
        assertThat(weighted.counted(own)).extracting(Finding::feature).containsExactly(ActivityScoring.FIRST);
        assertThat(ScoringProfile.DEFAULT.counted(own)).extracting(Finding::feature)
                .containsExactly(ActivityScoring.EVENTS, ActivityScoring.FIRST);

        final ScoringProfile over = profile("- rank: any over 8");

        assertThat(over.counted(own)).extracting(Finding::feature).containsExactly(ActivityScoring.EVENTS);
        assertThat(over.counted(List.of(finding(ActivityScoring.FIRST, 4)))).isEmpty();
        // One source and feature counted once.
        assertThat(ScoringProfile.DEFAULT.counted(List.of(finding(ActivityScoring.EVENTS, 9),
                finding(ActivityScoring.EVENTS, 8)))).hasSize(1);
    }

    @Test
    void theProfileNamesItselfAndHowItDiffers() {
        final ScoringProfile profile = ScoringProfile.of(ScoringPolicy.parse("- threshold: 4.5\n- features: volume, "
                                                                            + "breadth, novelty, peers, periods, "
                                                                            + "location, access, targets\n- leave: "
                                                                            + "off", FROM), 182, 365,
                List.of("a note"));

        assertThat(profile.isDefault()).isFalse();
        assertThat(profile.line()).isEqualTo("Scoring profile: the skill 'Leaver review' (threshold 4.5, not 3.5; "
                                             + "rhythm not scored); the guards always apply.");
        assertThat(profile.json()).containsEntry("profile", FROM).containsEntry("threshold", 4.5)
                .containsEntry(ScoringProfile.NOT_SCORED_KEY, List.of(ScoringPolicy.RHYTHM))
                .containsEntry("notes", List.of("a note"));
        assertThat(ScoringProfile.scoredBy(profile.json(), ActivityScoring.FIRST)).isFalse();
        assertThat(ScoringProfile.scoredBy(profile.json(), ActivityScoring.EVENTS)).isTrue();
        assertThat(ScoringProfile.scoredBy(null, ActivityScoring.FIRST)).isTrue();
        // A skill with a section setting nothing is named, the same as the default.
        assertThat(profile("Nothing here.").line()).isEqualTo("Scoring profile: the skill 'Leaver review' (the same "
                                                              + "as the default); the guards always apply.");
    }

    @Test
    void anExtraFeaturesDaysAreReadByValue() {
        final Table table = new Table(List.of(Map.of(AggregateQuery.BUCKET_COLUMN, "2026-05-12",
                        AggregateQuery.groupColumn(0), "webmail", ActivityProfiles.EVENTS, "3"),
                Map.of(AggregateQuery.BUCKET_COLUMN, "2026-05-12T00:00:00.000Z", AggregateQuery.groupColumn(0),
                        "webmail", ActivityProfiles.EVENTS, "2"),
                Map.of(AggregateQuery.BUCKET_COLUMN, "2026-05-13", AggregateQuery.groupColumn(0), "",
                        ActivityProfiles.EVENTS, "9")), false, 1, List.of(), null);

        assertThat(ScoringProfile.extraDays(table, "url.category")).containsOnlyKeys(ActivityScoring.EXTRA
                                                                                     + "url.category:webmail");
        assertThat(ScoringProfile.extraDays(table, "url.category").get(ActivityScoring.EXTRA + "url.category:webmail"))
                .containsEntry(LocalDate.of(2026, 5, 12), 5.0);
        assertThat(ScoringProfile.extraDays(null, "x")).isEmpty();

        final ScoringProfile profile = profile("- extra: url.category:webmail, url.category:cloud, dlp.rule:upload");

        assertThat(profile.extrasIn(List.of("url.category"))).isEqualTo(Map.of("url.category", List.of("webmail",
                "cloud")));
        assertThat(profile.extrasMissing("Proxy", List.of("url.category"))).contains("Proxy has no field for the "
                                                                                    + "scoring profile's extra "
                                                                                    + "dlp.rule:upload: not scored "
                                                                                    + "there.");
        final AggregateQuery query = ScoringProfile.extraQuery(new AggregateQuery.Source(CompareFixtures.PROXY,
                "@timestamp", true), Map.of("user.id", List.of("p1")), null, "url.category", List.of("webmail"),
                BASE_FROM.atStartOfDay(ZONE).toInstant(), WINDOW_TO.atStartOfDay(ZONE).toInstant());
        assertThat(query.filters()).containsEntry("user.id", List.of("p1"))
                .containsEntry("url.category", List.of("webmail"));
        assertThat(query.groups()).containsExactly("url.category");
    }

    @Test
    void workingHoursAreADailyFeatureOfTheEventsOutsideThemInThePersonsZone() {
        // Events at 07:00, 08:00, 17:00 and 18:00 local on a Tuesday, and at 10:00 on a Saturday: hours of
        // Mon-Fri 08:00-18:00 leave out 07:00 and 18:00 on the Tuesday and the whole Saturday.
        final LocalDate tuesday = LocalDate.of(2026, 5, 12);
        final LocalDate saturday = LocalDate.of(2026, 5, 16);
        final List<Map<String, String>> rows = new ArrayList<>();
        for (final int hour : List.of(7, 8, 17, 18)) {
            rows.add(hourRow(tuesday.atTime(hour, 0).atZone(ZONE).toInstant(), 2));
        }
        rows.add(hourRow(saturday.atTime(10, 0).atZone(ZONE).toInstant(), 5));
        // 23:00 on the Tuesday in Sydney is 13:00 UTC: the person's zone, not UTC, decides.
        rows.add(hourRow(tuesday.atTime(23, 0).atZone(ZONE).toInstant(), 1));
        final Table hourly = new Table(rows, false, 1, List.of(), null);

        final Map<String, SortedMap<LocalDate, Double>> outside = profile("- working hours: Mon-Fri 08:00-18:00")
                .outsideHours(hourly, null, ZONE);

        assertThat(outside).containsOnlyKeys(ActivityScoring.OUTSIDE_HOURS);
        assertThat(outside.get(ActivityScoring.OUTSIDE_HOURS)).containsExactly(Map.entry(tuesday, 5.0),
                Map.entry(saturday, 5.0));
        // Another line adds its days' hours; without a line there is no feature.
        assertThat(profile("- working hours: Mon-Fri 08:00-18:00\n- working hours: Sat 09:00-12:00")
                .outsideHours(hourly, null, ZONE).get(ActivityScoring.OUTSIDE_HOURS))
                .containsExactly(Map.entry(tuesday, 5.0));
        assertThat(profile("- threshold: 4").outsideHours(hourly, null, ZONE)).isEmpty();
        assertThat(ScoringProfile.group(ActivityScoring.OUTSIDE_HOURS)).isEqualTo(ScoringPolicy.RHYTHM);
        assertThat(profile("- working hours: Mon-Fri 08:00-18:00").line()).contains(
                "events outside working hours Mon-Fri 08:00-18:00 scored as rhythm");
    }

    @Test
    void timesOnTheHourNeedNoAggregateBeyondTheHourly() {
        final Instant from = BASE_FROM.atStartOfDay(ZONE).toInstant();
        final Instant to = WINDOW_TO.atStartOfDay(ZONE).toInstant();

        assertThat(profile("- working hours: Mon-Fri 08:00-18:00\n- working hours: Sat 10:00-24:00")
                .outsideHoursQueries(CompareFixtures.SOURCE, Map.of(), null, from, to, ZONE)).isEmpty();
        assertThat(profile("- threshold: 4").outsideHoursQueries(CompareFixtures.SOURCE, Map.of(), null, from, to,
                ZONE)).isEmpty();
        assertThat(profile("- working hours: Mon-Fri 08:00-18:00").line()).doesNotContain("to the minute");
    }

    @Test
    void inAHalfHourZoneTimesOnTheHourAreCountedToTheMinuteWithinTheHourlyAggregatesOwnHours() {
        // Adelaide is UTC+09:30: the hourly aggregate's hours start at half past its hours, so 08:00 falls within
        // 07:30-08:30 and 18:00 within 17:30-18:30, and each hour 23:30-00:30 spans midnight.
        final ZoneId adelaide = ZoneId.of("Australia/Adelaide");
        final ScoringProfile profile = profile("- working hours: Mon-Fri 08:00-18:00");
        final LocalDate monday = LocalDate.of(2026, 5, 11);

        final AggregateQuery query = assertExact(profile, adelaide, monday.minusDays(2), 9);

        assertThat(query.times().zone()).isEqualTo(adelaide);
        assertThat(query.times().parts()).containsExactly(
                new AggregateQuery.TimesOfDay.Part(EnumSet.allOf(DayOfWeek.class), LocalTime.of(0, 0),
                        LocalTime.of(0, 30)),
                new AggregateQuery.TimesOfDay.Part(WEEKDAYS, LocalTime.of(7, 30), LocalTime.of(8, 0)),
                new AggregateQuery.TimesOfDay.Part(WEEKDAYS, LocalTime.of(18, 0), LocalTime.of(18, 30)),
                new AggregateQuery.TimesOfDay.Part(EnumSet.allOf(DayOfWeek.class), LocalTime.of(23, 30), null));
        final Instant from = monday.atStartOfDay(adelaide).toInstant();
        final Instant to = monday.plusDays(7).atStartOfDay(adelaide).toInstant();
        assertThat(profile.outsideHoursQueries(CompareFixtures.SOURCE, Map.of(), "user.id", from, to, adelaide))
                .singleElement().satisfies(byPerson -> assertThat(byPerson.groups()).containsExactly("user.id"));
        // A time not on the hour there is counted to the minute too, within the hour it falls in there; one at half
        // past starts an hour there, so it is counted wholly.
        final AggregateQuery quarterPast = assertExact(profile("- working hours: Mon-Fri 08:15-17:30"), adelaide,
                monday, 5);
        assertThat(quarterPast.times().parts()).containsExactly(
                new AggregateQuery.TimesOfDay.Part(EnumSet.allOf(DayOfWeek.class), LocalTime.of(0, 0),
                        LocalTime.of(0, 30)),
                new AggregateQuery.TimesOfDay.Part(WEEKDAYS, LocalTime.of(7, 30), LocalTime.of(8, 15)),
                new AggregateQuery.TimesOfDay.Part(EnumSet.allOf(DayOfWeek.class), LocalTime.of(23, 30), null));
        // India (UTC+05:30) and Newfoundland (UTC-03:30) are aligned the same way.
        assertExact(profile, ZoneId.of("Asia/Kolkata"), monday, 5);
        assertExact(profile, ZoneId.of("America/St_Johns"), monday, 5);
    }

    @Test
    void inAQuarterHourZoneTheHoursAreCountedToTheMinuteWithinTheHourlyAggregatesOwnHours() {
        // Nepal is UTC+05:45: the hourly aggregate's hours start at a quarter to its hours.
        final ZoneId kathmandu = ZoneId.of("Asia/Kathmandu");
        final ScoringProfile profile = profile("""
                - working hours: Mon-Fri 08:30-17:00
                - working hours: Sat 10:00-12:00
                """);

        final AggregateQuery query = assertExact(profile, kathmandu, LocalDate.of(2026, 5, 9), 9);

        assertThat(query.times().parts()).containsExactly(
                new AggregateQuery.TimesOfDay.Part(EnumSet.allOf(DayOfWeek.class), LocalTime.of(0, 0),
                        LocalTime.of(0, 45)),
                new AggregateQuery.TimesOfDay.Part(WEEKDAYS, LocalTime.of(7, 45), LocalTime.of(8, 30)),
                new AggregateQuery.TimesOfDay.Part(Set.of(DayOfWeek.SATURDAY), LocalTime.of(9, 45),
                        LocalTime.of(10, 0)),
                new AggregateQuery.TimesOfDay.Part(Set.of(DayOfWeek.SATURDAY), LocalTime.of(12, 0),
                        LocalTime.of(12, 45)),
                new AggregateQuery.TimesOfDay.Part(WEEKDAYS, LocalTime.of(17, 0), LocalTime.of(17, 45)),
                new AggregateQuery.TimesOfDay.Part(EnumSet.allOf(DayOfWeek.class), LocalTime.of(23, 45), null));
    }

    @Test
    void daylightSavingInAHalfHourZoneKeepsTheHoursCountedToTheMinute() {
        // Adelaide leaves daylight saving (UTC+10:30 to +09:30) on Sunday 5 April 2026 and returns to it on Sunday 4
        // October 2026: its hours stay half past the hourly aggregate's either side, so a week round each change is
        // counted exactly, every event on its own day.
        final ZoneId adelaide = ZoneId.of("Australia/Adelaide");
        final ScoringProfile profile = profile("""
                - working hours: Mon-Fri 08:00-18:00
                - working hours: Sun 01:00-04:00
                """);

        // One aggregate each, as with no change.
        assertExact(profile, adelaide, LocalDate.of(2026, 4, 1), 8);
        assertExact(profile, adelaide, LocalDate.of(2026, 9, 30), 8);
        assertThat(profile.outsideHoursQueries(CompareFixtures.SOURCE, Map.of(), null,
                LocalDate.of(2026, 4, 1).atStartOfDay(adelaide).toInstant(),
                LocalDate.of(2026, 10, 8).atStartOfDay(adelaide).toInstant(), adelaide)).hasSize(1);
    }

    @Test
    void anOffsetChangingByPartOfAnHourInThePeriodIsCountedToTheMinuteEitherSide() {
        // Lord Howe Island leaves daylight saving (UTC+11:00 to +10:30) on Sunday 5 April 2026 and returns to it
        // (+10:30 to +11:00) on Sunday 4 October 2026: the hourly aggregate's hours start on its hours at +11:00 and
        // at half past at +10:30, so by the hour alone 07:30-08:30 and 17:30-18:30 are counted wholly in or out at
        // +10:30. Events every 7 minutes over a week round each change are each counted by their own time.
        final ZoneId lordHowe = ZoneId.of("Australia/Lord_Howe");
        final ScoringProfile profile = profile("- working hours: Mon-Fri 08:00-18:00");

        // At +11:00 every hour of 08:00-18:00 is counted wholly by the hour, so only the part at +10:30 has an
        // aggregate: after April's change (15:00 UTC, an hour of the hourly aggregate's start) and before October's.
        final List<AggregateQuery> april = assertExactAcross(profile, lordHowe, LocalDate.of(2026, 4, 1), 8, 1);
        assertThat(april.getFirst().from()).isEqualTo(Instant.parse("2026-04-04T15:00:00Z"));
        assertThat(april.getFirst().times().parts()).contains(
                new AggregateQuery.TimesOfDay.Part(WEEKDAYS, LocalTime.of(7, 30), LocalTime.of(8, 0)),
                new AggregateQuery.TimesOfDay.Part(WEEKDAYS, LocalTime.of(18, 0), LocalTime.of(18, 30)));
        // October's change is at 15:30 UTC, within an hour of the hourly aggregate: the part ends at that hour's
        // end, so the hour is read with the alignment of its start.
        final List<AggregateQuery> october = assertExactAcross(profile, lordHowe, LocalDate.of(2026, 9, 30), 8, 1);
        assertThat(october.getFirst().to()).isEqualTo(Instant.parse("2026-10-03T16:00:00Z"));
        // With times not on the hour, both parts have one, each with its own times of day, split at the change.
        final ScoringProfile quarters = profile("- working hours: Mon-Fri 08:15-17:45");
        final List<AggregateQuery> both = assertExactAcross(quarters, lordHowe, LocalDate.of(2026, 4, 1), 8, 2);
        assertThat(both.get(0).to()).isEqualTo(Instant.parse("2026-04-04T15:00:00Z"));
        assertThat(both.get(1).from()).isEqualTo(Instant.parse("2026-04-04T15:00:00Z"));
        assertThat(both.get(0).times().parts()).contains(
                new AggregateQuery.TimesOfDay.Part(WEEKDAYS, LocalTime.of(8, 0), LocalTime.of(8, 15)));
        assertThat(both.get(1).times().parts()).contains(
                new AggregateQuery.TimesOfDay.Part(WEEKDAYS, LocalTime.of(7, 30), LocalTime.of(8, 15)));
        assertExactAcross(quarters, lordHowe, LocalDate.of(2026, 9, 30), 8, 2);
        // With no change in the period, one aggregate, as in any zone; none where every hour at +11:00 is on the hour.
        assertExactAcross(profile, lordHowe, LocalDate.of(2026, 5, 4), 7, 1);
        assertThat(profile.outsideHoursQueries(CompareFixtures.SOURCE, Map.of(), null,
                LocalDate.of(2026, 1, 5).atStartOfDay(lordHowe).toInstant(),
                LocalDate.of(2026, 1, 12).atStartOfDay(lordHowe).toInstant(), lordHowe)).isEmpty();
        // Read by person in the screen, each part grouped by the person field.
        assertThat(quarters.outsideHoursQueries(CompareFixtures.SOURCE, Map.of(), "user.id",
                LocalDate.of(2026, 4, 1).atStartOfDay(lordHowe).toInstant(),
                LocalDate.of(2026, 4, 9).atStartOfDay(lordHowe).toInstant(), lordHowe))
                .hasSize(2).allSatisfy(byPerson -> assertThat(byPerson.groups()).containsExactly("user.id"));
    }

    @Test
    void aTimeNotOnTheHourIsCountedToTheMinuteFromTheEventsOutsideItWithinItsHour() {
        // A Tuesday: 08:30-17:30 leaves out 07:50, 08:10, 08:29, 17:30, 17:59 and 18:00, not 08:30 or 17:15.
        final LocalDate tuesday = LocalDate.of(2026, 5, 12);
        final CompareFixtures fixtures = new CompareFixtures(ZONE);
        for (final String time : List.of("07:50", "08:10", "08:29", "08:30", "12:00", "17:15", "17:29", "17:30",
                "17:59", "18:00")) {
            fixtures.add("p1", tuesday.atTime(LocalTime.parse(time)).atZone(ZONE).toInstant(), Map.of());
        }
        final ScoringProfile profile = profile("- working hours: Mon-Fri 08:30-17:30");
        final Instant from = tuesday.atStartOfDay(ZONE).toInstant();
        final Instant to = tuesday.plusDays(1).atStartOfDay(ZONE).toInstant();

        final AggregateQuery query = single(profile.outsideHoursQueries(CompareFixtures.SOURCE, Map.of(
                CompareFixtures.PERSON_FIELD, List.of("p1")), null, from, to, ZONE));
        final List<Table> tables = fixtures.aggregates().run(List.of(ActivityProfiles.hourly(CompareFixtures.SOURCE,
                new ActivityProfiles.Scope(CompareFixtures.PERSON_FIELD, List.of("p1")), from, to), query),
                fixtures.context());

        assertThat(query.bucket()).isEqualTo(AggregateQuery.Bucket.DAY);
        assertThat(query.groups()).isEmpty();
        assertThat(query.times().parts()).containsExactly(
                new AggregateQuery.TimesOfDay.Part(WEEKDAYS, LocalTime.of(8, 0), LocalTime.of(8, 30)),
                new AggregateQuery.TimesOfDay.Part(WEEKDAYS, LocalTime.of(17, 30), LocalTime.of(18, 0)));
        assertThat(profile.outsideHours(tables.get(0), List.of(tables.get(1)), ZONE).get(ActivityScoring.OUTSIDE_HOURS))
                .containsExactly(Map.entry(tuesday, 6.0));
        // By the hour alone, 08:00-09:00 is all outside (it starts before 08:30) and 17:00-18:00 all inside.
        assertThat(profile.outsideHours(tables.get(0), null, ZONE).get(ActivityScoring.OUTSIDE_HOURS))
                .containsExactly(Map.entry(tuesday, 5.0));
        assertThat(profile.line()).contains("events outside working hours Mon-Fri 08:30-17:30 scored as rhythm, the "
                                            + "hours of 08:30, 17:30 counted to the minute");
    }

    @Test
    void severalLinesAndDaysRoundTheWeekEndAreEachCountedToTheMinuteOnTheirOwnDays() {
        // Mornings Saturday to Monday from 09:15, afternoons Monday to Friday to 17:45, Wednesday evenings from
        // 20:45 to the day's end, and a quarter hour on Thursdays within one hour.
        final ScoringProfile profile = profile("""
                - working hours: Sat-Mon 09:15-12:00
                - working hours: Mon-Fri 13:00-17:45
                - working hours: Wed 20:45-24:00
                - working hours: Thu 10:15-10:30
                """);
        final LocalDate monday = LocalDate.of(2026, 5, 11);
        final CompareFixtures fixtures = new CompareFixtures(ZONE);
        final List<Instant> times = new ArrayList<>();
        for (int day = -2; day < 5; day++) {
            for (int minute = 0; minute < 24 * 60; minute += 7) {
                times.add(monday.plusDays(day).atStartOfDay(ZONE).plusMinutes(minute).toInstant());
            }
        }
        times.forEach(time -> fixtures.add("p1", time, Map.of()));
        final Instant from = monday.minusDays(2).atStartOfDay(ZONE).toInstant();
        final Instant to = monday.plusDays(5).atStartOfDay(ZONE).toInstant();

        final AggregateQuery query = single(profile.outsideHoursQueries(CompareFixtures.SOURCE, Map.of(), null, from,
                to, ZONE));
        final List<Table> tables = fixtures.aggregates().run(List.of(ActivityProfiles.hourly(CompareFixtures.SOURCE,
                new ActivityProfiles.Scope(CompareFixtures.PERSON_FIELD, List.of("p1")), from, to), query),
                fixtures.context());

        assertThat(query.times().parts()).containsExactly(
                new AggregateQuery.TimesOfDay.Part(Set.of(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY, DayOfWeek.MONDAY),
                        LocalTime.of(9, 0), LocalTime.of(9, 15)),
                new AggregateQuery.TimesOfDay.Part(Set.of(DayOfWeek.THURSDAY), LocalTime.of(10, 0),
                        LocalTime.of(10, 15)),
                new AggregateQuery.TimesOfDay.Part(Set.of(DayOfWeek.THURSDAY), LocalTime.of(10, 30),
                        LocalTime.of(11, 0)),
                new AggregateQuery.TimesOfDay.Part(WEEKDAYS, LocalTime.of(17, 45), LocalTime.of(18, 0)),
                new AggregateQuery.TimesOfDay.Part(Set.of(DayOfWeek.WEDNESDAY), LocalTime.of(20, 0),
                        LocalTime.of(20, 45)));
        // Every event's own time decides, to the minute, on its own day.
        final SortedMap<LocalDate, Double> expected = new TreeMap<>();
        times.stream().map(time -> time.atZone(ZONE)).filter(time -> !profile.policy().working(time))
                .forEach(time -> expected.merge(time.toLocalDate(), 1.0, Double::sum));
        assertThat(profile.outsideHours(tables.get(0), List.of(tables.get(1)), ZONE).get(ActivityScoring.OUTSIDE_HOURS))
                .isEqualTo(expected);
        assertThat(profile.outsideHours(tables.get(0), null, ZONE).get(ActivityScoring.OUTSIDE_HOURS))
                .isNotEqualTo(expected);
    }

    @Test
    void workOutsideTheHoursInTheWindowIsScoredAgainstThePersonsOwnBaseline() {
        final CompareFixtures fixtures = new CompareFixtures(ZONE);
        for (int i = 0; i < 10; i++) {
            fixtures.workdays("other" + i, BASE_FROM, WINDOW_TO, 9, 17, date -> 5, date -> Map.of());
        }
        fixtures.workdays("p1", BASE_FROM, WINDOW_TO, 9, 17, date -> 5, date -> Map.of());
        // From the step, two evening hours of 10 events each, outside Mon-Fri 08:00-18:00.
        fixtures.workdays("p1", STEP, WINDOW_TO, 19, 21, date -> 10, date -> Map.of());
        final ScoringProfile profile = profile("- working hours: Mon-Fri 08:00-18:00");
        final Table hourly = fixtures.aggregates().run(List.of(ActivityProfiles.hourly(CompareFixtures.SOURCE,
                new ActivityProfiles.Scope(CompareFixtures.PERSON_FIELD, List.of("p1")),
                BASE_FROM.atStartOfDay(ZONE).toInstant(), WINDOW_TO.atStartOfDay(ZONE).toInstant())),
                fixtures.context()).getFirst();
        final ActivityScoring.SourceData data = fixtures.data("p1", new Fields(List.of(), List.of()), BASE_FROM,
                WINDOW_TO, List.of());
        final Spec spec = new Spec(BASE_FROM, WINDOW_FROM, WINDOW_FROM, WINDOW_TO, Unit.WEEK, List.of(), ZONE);

        final Scored without = ActivityScoring.score(spec, data);
        final Scored with = ActivityScoring.score(spec, data.withExtra(profile.outsideHours(hourly, null, ZONE)));

        assertThat(without.findings()).noneMatch(finding -> finding.feature().equals(ActivityScoring.OUTSIDE_HOURS));
        assertThat(with.findings()).filteredOn(finding -> finding.feature().equals(ActivityScoring.OUTSIDE_HOURS))
                .isNotEmpty().allSatisfy(finding -> {
                    assertThat(finding.value()).isGreaterThan(finding.baseline());
                    assertThat(finding.score()).isGreaterThanOrEqualTo(ActivityScoring.Z_THRESHOLD);
                });
        assertThat(ActivityScoring.label(ActivityScoring.OUTSIDE_HOURS)).isEqualTo("Events outside working hours");
    }

    @Test
    void aThresholdIsAppliedInTheScoringAndNamedInTheWorkings() {
        final CompareFixtures fixtures = new CompareFixtures(ZONE);
        for (int i = 0; i < 10; i++) {
            fixtures.workdays("other" + i, BASE_FROM, WINDOW_TO, 9, 17, date -> 5, date -> Map.of());
        }
        fixtures.workdays("p1", BASE_FROM, WINDOW_TO, 9, 17, date -> date.isBefore(STEP)
                ? 5
                : 20, date -> Map.of());
        final ActivityScoring.SourceData data = fixtures.data("p1", new Fields(List.of(), List.of()), BASE_FROM,
                WINDOW_TO, List.of());
        final Spec spec = new Spec(BASE_FROM, WINDOW_FROM, WINDOW_FROM, WINDOW_TO, Unit.WEEK, List.of(), ZONE);

        final Scored byDefault = ActivityScoring.score(spec, data);
        final Scored strict = ActivityScoring.score(spec.withThreshold(ActivityScoring.MAX_Z + 1), data);
        final Scored lenient = ActivityScoring.score(spec.withThreshold(ScoringPolicy.MIN_THRESHOLD), data);

        assertThat(byDefault.findings()).isNotEmpty().allSatisfy(finding -> {
            assertThat(finding.score()).isGreaterThanOrEqualTo(ActivityScoring.Z_THRESHOLD);
            if (finding.workings() != null) {
                assertThat(finding.workings().threshold()).isEqualTo(ActivityScoring.Z_THRESHOLD);
            }
        });
        assertThat(strict.findings()).isEmpty();
        assertThat(lenient.findings().size()).isGreaterThanOrEqualTo(byDefault.findings().size());
        assertThat(lenient.findings()).filteredOn(finding -> finding.workings() != null).isNotEmpty()
                .allSatisfy(finding -> assertThat(finding.workings().threshold())
                        .isEqualTo(ScoringPolicy.MIN_THRESHOLD));
        // A guard's feature never needs more than the default.
        assertThat(spec.withThreshold(9).thresholdFor(SourceCoverage.FEATURE)).isEqualTo(ActivityScoring.Z_THRESHOLD);
        assertThat(spec.withThreshold(3).thresholdFor(SourceCoverage.FEATURE)).isEqualTo(3);
        assertThat(spec.withThreshold(9).thresholdFor(ActivityScoring.EVENTS)).isEqualTo(9);
    }

    @Test
    void aScreenRanksByTheProfilesWeightsAndRule() {
        final Map<String, List<Finding>> findings = new LinkedHashMap<>();
        findings.put("busy", List.of(new Finding("Proxy", ActivityScoring.EVENTS, "2026-05-11 to 2026-05-31", 5, 20,
                10, "Events up", "A project.", Kind.WEEK)));
        findings.put("late", List.of(new Finding("Proxy", ActivityScoring.RHYTHM, "2026-05", 0.1, 0.5, 6,
                "Rhythm changed", "A shift.", Kind.RHYTHM)));

        final PopulationScreen.Ranking byDefault = PopulationScreen.ranked(findings, WINDOW_FROM, Map.of());
        final PopulationScreen.Ranking weighted = PopulationScreen.ranked(findings, WINDOW_FROM, Map.of(),
                profile("- weight rhythm: 2"));
        final PopulationScreen.Ranking over = PopulationScreen.ranked(findings, WINDOW_FROM, Map.of(),
                profile("- rank: any over 8"));

        assertThat(byDefault.ranked()).extracting(PopulationScreen.Ranked::person).containsExactly("busy", "late");
        assertThat(weighted.ranked()).extracting(PopulationScreen.Ranked::person).containsExactly("late", "busy");
        assertThat(weighted.ranked().getFirst().score()).isEqualTo(12);
        assertThat(over.ranked()).extracting(PopulationScreen.Ranked::person).containsExactly("busy");
    }

    @Test
    void aSingleDaysCompletedChainRanksOnItsOwnWhereADaysCountDoesnt() {
        final String chain = EventChains.parse("- Endpoint: chain collect -> upload within 1h").chains().getFirst()
                .feature();
        final Map<String, List<Finding>> findings = new LinkedHashMap<>();
        findings.put("chainer", List.of(new Finding("Endpoint", chain, "2026-05-12", 0, 1, ActivityScoring.MAX_Z,
                "One chain", "A routine task.", Kind.DAY)));
        findings.put("busy", List.of(new Finding("Endpoint", ActivityScoring.EVENTS, "2026-05-12", 5, 50,
                ActivityScoring.MAX_Z, "Events up", "A deadline.", Kind.DAY)));

        final PopulationScreen.Ranking ranking = PopulationScreen.ranked(findings, WINDOW_FROM, Map.of());

        assertThat(ranking.ranked()).extracting(PopulationScreen.Ranked::person).containsExactly("chainer");
    }

    // Events every 7 minutes over the days in the zone, counted outside working hours from the hourly aggregate and
    // the extra one, as the tool does: each asserted to be exactly those whose own time is outside them, on its own
    // day, and the hourly aggregate alone asserted not to be. Returns the extra aggregate.
    private static AggregateQuery assertExact(final ScoringProfile profile,
                                              final ZoneId zone,
                                              final LocalDate first,
                                              final int days) {
        final Instant from = first.atStartOfDay(zone).toInstant();
        final Instant to = first.plusDays(days).atStartOfDay(zone).toInstant();
        final CompareFixtures fixtures = new CompareFixtures(zone);
        final List<Instant> times = new ArrayList<>();
        for (Instant time = from; time.isBefore(to); time = time.plusSeconds(7 * 60)) {
            times.add(time);
        }
        times.forEach(time -> fixtures.add("p1", time, Map.of()));

        final AggregateQuery query = single(profile.outsideHoursQueries(CompareFixtures.SOURCE, Map.of(), null, from,
                to, zone));
        final List<Table> tables = fixtures.aggregates().run(List.of(ActivityProfiles.hourly(CompareFixtures.SOURCE,
                new ActivityProfiles.Scope(CompareFixtures.PERSON_FIELD, List.of("p1")), from, to), query),
                fixtures.context());

        final SortedMap<LocalDate, Double> expected = new TreeMap<>();
        times.stream().map(time -> time.atZone(zone)).filter(time -> !profile.policy().working(time))
                .forEach(time -> expected.merge(time.toLocalDate(), 1.0, Double::sum));
        assertThat(profile.outsideHours(tables.get(0), List.of(tables.get(1)), zone).get(ActivityScoring.OUTSIDE_HOURS))
                .isEqualTo(expected);
        assertThat(profile.outsideHours(tables.get(0), null, zone).get(ActivityScoring.OUTSIDE_HOURS))
                .isNotEqualTo(expected);
        return query;
    }

    // As [#assertExact], over a period the zone's offset may change by part of an hour in: every extra aggregate
    // the profile asks for (as many as given) run and read together. Returns them.
    private static List<AggregateQuery> assertExactAcross(final ScoringProfile profile,
                                                          final ZoneId zone,
                                                          final LocalDate first,
                                                          final int days,
                                                          final int aggregates) {
        final Instant from = first.atStartOfDay(zone).toInstant();
        final Instant to = first.plusDays(days).atStartOfDay(zone).toInstant();
        final CompareFixtures fixtures = new CompareFixtures(zone);
        final List<Instant> times = new ArrayList<>();
        for (Instant time = from; time.isBefore(to); time = time.plusSeconds(7 * 60)) {
            times.add(time);
        }
        times.forEach(time -> fixtures.add("p1", time, Map.of()));

        final List<AggregateQuery> extra = profile.outsideHoursQueries(CompareFixtures.SOURCE, Map.of(), null, from,
                to, zone);
        final List<AggregateQuery> queries = new ArrayList<>();
        queries.add(ActivityProfiles.hourly(CompareFixtures.SOURCE,
                new ActivityProfiles.Scope(CompareFixtures.PERSON_FIELD, List.of("p1")), from, to));
        queries.addAll(extra);
        final List<Table> tables = fixtures.aggregates().run(queries, fixtures.context());

        final SortedMap<LocalDate, Double> expected = new TreeMap<>();
        times.stream().map(time -> time.atZone(zone)).filter(time -> !profile.policy().working(time))
                .forEach(time -> expected.merge(time.toLocalDate(), 1.0, Double::sum));
        assertThat(extra).hasSize(aggregates);
        assertThat(profile.outsideHours(tables.get(0), tables.subList(1, tables.size()), zone)
                .get(ActivityScoring.OUTSIDE_HOURS)).isEqualTo(expected);
        assertThat(profile.outsideHours(tables.get(0), null, zone).get(ActivityScoring.OUTSIDE_HOURS))
                .isNotEqualTo(expected);
        return extra;
    }

    private static AggregateQuery single(final List<AggregateQuery> queries) {
        assertThat(queries).hasSize(1);
        return queries.getFirst();
    }

    private static Map<String, String> hourRow(final Instant hour, final int events) {
        return Map.of(AggregateQuery.BUCKET_COLUMN, hour.toString(), ActivityProfiles.EVENTS, String.valueOf(events));
    }

    private static ScoringProfile profile(final String lines) {
        return ScoringProfile.of(ScoringPolicy.parse(lines, FROM), 182, 365, List.of());
    }

    private static Finding finding(final String feature, final double score) {
        return new Finding("Proxy", feature, "2026-05-12", 1, 2, score, "seen", "other", Kind.DAY);
    }
}
