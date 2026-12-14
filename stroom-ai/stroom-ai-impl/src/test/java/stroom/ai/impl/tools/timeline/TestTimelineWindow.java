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

import stroom.ai.impl.tools.timeline.TimelineRun.Period;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.query.api.TimeRange;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestTimelineWindow {

    private static final ZoneId SYDNEY = ZoneId.of("Australia/Sydney");
    private static final long DAY = 86_400_000L;

    @Test
    void aPeriodsDaysCountAPartDayWholeAndAllowForAClockChange() {
        assertThat(TimelineWindow.days(days(SYDNEY, "2026-10-01", "2026-10-31"))).isEqualTo(30);
        // Sydney's clocks go forward on 2026-10-04: those 30 days are an hour short, still 30.
        assertThat(TimelineWindow.days(days(SYDNEY, "2026-10-01", "2026-10-31")))
                .isEqualTo(TimelineWindow.MAX_UNASKED_DAYS);
        // And back on 2026-04-05: an hour long, still 30.
        assertThat(TimelineWindow.days(days(SYDNEY, "2026-03-20", "2026-04-19"))).isEqualTo(30);
        assertThat(TimelineWindow.days(0, DAY * 30 + 2 * 3_600_000L)).isEqualTo(31);
        assertThat(TimelineWindow.days(0, 3_600_000L)).isEqualTo(1);
        assertThat(TimelineWindow.days(0, 0)).isEqualTo(1);
    }

    @Test
    void upTo30DaysAreBuiltWithoutAsking() {
        assertThat(TimelineWindow.check(days(SYDNEY, "2026-10-01", "2026-10-31"), SYDNEY, () -> true)).isFalse();
        assertThat(TimelineWindow.check(days(SYDNEY, "2026-10-01", "2026-10-31"), SYDNEY, () -> false)).isFalse();
    }

    @Test
    void past30DaysTheUserIsAskedWhereAFormCanBeShownAndElseItIsRefusedOfferingTheMostRecent30() {
        final Period period = days(SYDNEY, "2026-09-01", "2026-11-01");

        assertThat(TimelineWindow.check(period, SYDNEY, () -> true)).isTrue();
        assertThatThrownBy(() -> TimelineWindow.check(period, SYDNEY, () -> false))
                .isInstanceOf(WorkspaceException.class)
                .hasMessage("The period covers 61 days; past 30 the user is asked in a chat's form, and none can be "
                            + "shown here. The most recent 30: time_from 2026-10-02, time_to 2026-10-31.");
    }

    @Test
    void past90DaysItIsRefusedEvenWithAFormOfferingTheMostRecent90() {
        final Period period = days(SYDNEY, "2026-01-01", "2026-11-01");

        assertThatThrownBy(() -> TimelineWindow.check(period, SYDNEY, () -> true))
                .isInstanceOf(WorkspaceException.class)
                .hasMessage("The period covers 304 days; a timeline covers at most 90 at a time. The most recent 90: "
                            + "time_from 2026-08-03, time_to 2026-10-31.");
        assertThat(TimelineWindow.check(days(SYDNEY, "2026-08-03", "2026-11-01"), SYDNEY, () -> true)).isTrue();
    }

    @Test
    void theFormBuildsTheWholePeriodItsLast30DaysOrNothing() {
        final Period period = days(SYDNEY, "2026-09-01", "2026-11-01");

        assertThat(TimelineWindow.question(period)).isEqualTo("This timeline would cover 61 days, more than the 30 a "
                                                              + "timeline covers unless you ask for more. Which "
                                                              + "period?");
        assertThat(TimelineWindow.options(period, SYDNEY)).containsExactly("All 61 days (1 Sep – 31 Oct)",
                "The 30 days ending Sat 31 Oct", "Cancel");
        assertThat(TimelineWindow.chosen("All 61 days (1 Sep – 31 Oct)", period, SYDNEY)).contains(period);
        assertThat(TimelineWindow.chosen("The 30 days ending Sat 31 Oct", period, SYDNEY))
                .hasValueSatisfying(shorter -> {
                    assertThat(shorter.fromMs()).isEqualTo(midnight(SYDNEY, "2026-10-02"));
                    assertThat(shorter.toMs()).isEqualTo(period.toMs());
                    assertThat(TimelineWindow.days(shorter)).isEqualTo(30);
                });
        assertThat(TimelineWindow.chosen("Cancel", period, SYDNEY)).isEmpty();
        assertThat(TimelineWindow.chosen(null, period, SYDNEY)).isEmpty();
        assertThat(TimelineWindow.chosen("something else", period, SYDNEY)).isEmpty();
    }

    @Test
    void theWholePeriodsAnswerGivesItsYearsWhereTheyDiffer() {
        final Period period = days(SYDNEY, "2025-12-15", "2026-01-20");

        assertThat(TimelineWindow.whole(period, SYDNEY)).isEqualTo("All 36 days (15 Dec 2025 – 19 Jan 2026)");
        assertThat(TimelineWindow.options(period, SYDNEY)).contains("The 30 days ending Mon 19 Jan");
        // The days are in the zone: Sydney's 1 September starts on 31 August in UTC.
        assertThat(TimelineWindow.whole(days(SYDNEY, "2026-09-01", "2026-11-01"), ZoneOffset.UTC))
                .isEqualTo("All 61 days (31 Aug – 31 Oct)");
    }

    @Test
    void theWindowsOfAUsersActivityEndTheDayOfTheirLastEventAndAreEachExactlyTheirDays() {
        // Chat 201: the last event at 2026-10-30T06:44Z, 17:44 in Sydney.
        final Instant last = Instant.parse("2026-10-30T06:44:00Z");

        assertThat(TimelineWindow.upTo(last, SYDNEY)).containsExactly(
                new TimelineWindow.ActivityWindow(7, "2026-10-24", "2026-10-30"),
                new TimelineWindow.ActivityWindow(30, "2026-10-01", "2026-10-30"),
                new TimelineWindow.ActivityWindow(90, "2026-08-02", "2026-10-30"));
        // Its day is the zone's: 2026-10-29 still in Los Angeles.
        assertThat(TimelineWindow.upTo(last, ZoneId.of("America/Los_Angeles")).get(1))
                .isEqualTo(new TimelineWindow.ActivityWindow(30, "2026-09-30", "2026-10-29"));
        // Each counts as its days when given back as the call's dates (the end date included), so 30 is built
        // without the form, Sydney's clocks going forward on 2026-10-04 inside it.
        for (final TimelineWindow.ActivityWindow window : TimelineWindow.upTo(last, SYDNEY)) {
            final Period given = days(SYDNEY, window.timeFrom(),
                    LocalDate.parse(window.timeTo()).plusDays(1).toString());
            assertThat(TimelineWindow.days(given)).isEqualTo(window.days());
        }
        assertThat(TimelineWindow.check(days(SYDNEY, "2026-10-01", "2026-10-31"), SYDNEY, () -> true)).isFalse();
    }

    @Test
    void anAggregatesTimeIsReadAsISO8601OrEpochMilliseconds() {
        assertThat(TimelineWindow.instantOf("2026-10-30T06:44:00.000Z"))
                .isEqualTo(Instant.parse("2026-10-30T06:44:00Z"));
        assertThat(TimelineWindow.instantOf(" 1000 ")).isEqualTo(Instant.ofEpochMilli(1000));
        assertThat(TimelineWindow.instantOf("not a time")).isNull();
        assertThat(TimelineWindow.instantOf(" ")).isNull();
        assertThat(TimelineWindow.instantOf(null)).isNull();
    }

    @Test
    void theLastDaysOfAShortPeriodAreTheWholeOfIt() {
        final Period period = days(SYDNEY, "2026-10-01", "2026-10-11");

        assertThat(TimelineWindow.last(period, 30, SYDNEY).fromMs()).isEqualTo(period.fromMs());
    }

    @Test
    void thePeriodsEitherSideAreTheSameLengthAndTheNextNeverPastNow() {
        final Period october = days(SYDNEY, "2026-10-01", "2026-10-31");
        final long now = midnight(SYDNEY, "2026-11-29");

        assertThat(TimelineWindow.around(october, SYDNEY, now)).isEqualTo(
                "Previous period: time_from 2026-09-01, time_to 2026-09-30; next period: time_from 2026-10-31, "
                + "time_to 2026-11-28 (the same length; for \"previous period\" or \"next period\").");
        // A next period running past now ends at now.
        final Period lastWeek = days(SYDNEY, "2026-11-20", "2026-11-27");
        assertThat(TimelineWindow.around(lastWeek, SYDNEY, now + 3_600_000L)).isEqualTo(
                "Previous period: time_from 2026-11-13, time_to 2026-11-19; next period: time_from "
                + "2026-11-27T00:00+11:00, time_to 2026-11-29T01:00+11:00 (the same length; for \"previous period\" "
                + "or \"next period\").");
        // One reaching now has none.
        assertThat(TimelineWindow.around(of(now - 7 * DAY, now), SYDNEY, now))
                .isEqualTo("Previous period: time_from 2026-11-15, time_to 2026-11-21 (the same length; for "
                           + "\"previous period\" or \"next period\").");
    }

    @Test
    void aPeriodNotOfWholeDaysMovesByItsLength() {
        final long from = midnight(ZoneOffset.UTC, "2026-11-10") + 9 * 3_600_000L;
        final Period period = of(from, from + 6 * 3_600_000L);

        assertThat(TimelineWindow.around(period, ZoneOffset.UTC, from + DAY)).isEqualTo(
                "Previous period: time_from 2026-11-10T03:00Z, time_to 2026-11-10T09:00Z; next period: time_from "
                + "2026-11-10T15:00Z, time_to 2026-11-10T21:00Z (the same length; for \"previous period\" or "
                + "\"next period\").");
    }

    @Test
    void theLevelsChartHasARowADayUpToAWeekThenARowAWeek() {
        assertThat(TimelineWindow.byWeek(days(SYDNEY, "2026-10-24", "2026-10-31"))).isFalse();
        assertThat(TimelineWindow.byWeek(days(SYDNEY, "2026-10-23", "2026-10-31"))).isTrue();
        assertThat(TimelineWindow.byWeek(days(SYDNEY, "2026-10-01", "2026-10-31"))).isTrue();
    }

    @Test
    void aWeeksRowIsNamedByItsMondayInTheZone() {
        // Monday 5 October to Sunday 11 October.
        assertThat(TimelineWindow.week(midnight(SYDNEY, "2026-10-05"), SYDNEY)).isEqualTo("Week of 2026-10-05");
        assertThat(TimelineWindow.week(midnight(SYDNEY, "2026-10-11") + 23 * 3_600_000L, SYDNEY))
                .isEqualTo("Week of 2026-10-05");
        assertThat(TimelineWindow.week(midnight(SYDNEY, "2026-10-12"), SYDNEY)).isEqualTo("Week of 2026-10-12");
        // 2026-10-04T13:00Z is Monday's first hour in Sydney, still Sunday in UTC.
        final long sydneyMonday = midnight(SYDNEY, "2026-10-05");
        assertThat(TimelineWindow.week(sydneyMonday, ZoneOffset.UTC)).isEqualTo("Week of 2026-09-28");
    }

    // The whole days from the first date to the day before the second, in the zone.
    private static Period days(final ZoneId zone, final String from, final String to) {
        return of(midnight(zone, from), midnight(zone, to));
    }

    private static long midnight(final ZoneId zone, final String date) {
        return LocalDate.parse(date).atStartOfDay(zone).toInstant().toEpochMilli();
    }

    private static Period of(final long fromMs, final long toMs) {
        return new Period(fromMs, toMs, new TimeRange(null, null, null));
    }
}
