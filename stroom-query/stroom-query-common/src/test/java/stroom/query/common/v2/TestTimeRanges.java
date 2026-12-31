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

package stroom.query.common.v2;

import stroom.query.api.DateTimeSettings;
import stroom.query.api.TimeRange;
import stroom.query.api.TimeRanges;
import stroom.query.api.UserTimeZone;
import stroom.query.api.UserTimeZone.Use;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/// Tests that the preset time ranges are read by the reader of time ranges, and that a step of a day or more is a
/// step of the calendar.
class TestTimeRanges {

    @Test
    void everyPresetIsRead() {
        final DateTimeSettings settings = london("2024-07-03T10:15:30Z");
        for (final TimeRange timeRange : TimeRanges.ALL_RANGES) {
            if (timeRange.getFrom() != null) {
                assertThat(DateExpressionParser.parse(timeRange.getFrom(), settings))
                        .as(timeRange.getName())
                        .isPresent();
            }
            if (timeRange.getTo() != null) {
                assertThat(DateExpressionParser.parse(timeRange.getTo(), settings))
                        .as(timeRange.getName())
                        .isPresent();
            }
        }
    }

    // The clocks go forward in London on 31 March 2024 and back on 27 October, so the day before is 23 or 25 hours
    // long, and a step of 24 hours would not land on its midnight.
    @ParameterizedTest
    @CsvSource({
            "2024-04-01T09:00:00Z,2024-03-31T00:00:00Z,2024-03-31T23:00:00Z",
            "2024-10-28T09:00:00Z,2024-10-26T23:00:00Z,2024-10-28T00:00:00Z",
            "2024-07-03T10:15:30Z,2024-07-01T23:00:00Z,2024-07-02T23:00:00Z"})
    void yesterdayIsAWholeLocalDay(final String now, final Instant from, final Instant to) {
        assertRange(TimeRanges.YESTERDAY, london(now), from, to);
    }

    @Test
    void lastWeekMonthAndYearFollowTheCalendar() {
        // Monday 1 April 2024. The week before holds the day that the clocks go forward.
        final DateTimeSettings april = london("2024-04-01T09:00:00Z");
        assertRange(TimeRanges.LAST_WEEK, april,
                Instant.parse("2024-03-25T00:00:00Z"), Instant.parse("2024-03-31T23:00:00Z"));
        assertRange(TimeRanges.LAST_MONTH, april,
                Instant.parse("2024-03-01T00:00:00Z"), Instant.parse("2024-03-31T23:00:00Z"));
        assertRange(TimeRanges.LAST_YEAR, april,
                Instant.parse("2023-01-01T00:00:00Z"), Instant.parse("2024-01-01T00:00:00Z"));
        assertRange(TimeRanges.LAST_HOUR, april,
                Instant.parse("2024-04-01T08:00:00Z"), Instant.parse("2024-04-01T09:00:00Z"));
    }

    private static void assertRange(final TimeRange timeRange,
                                    final DateTimeSettings settings,
                                    final Instant from,
                                    final Instant to) {
        assertThat(DateExpressionParser.parse(timeRange.getFrom(), settings).orElseThrow().toInstant())
                .as("The start of " + timeRange.getName())
                .isEqualTo(from);
        assertThat(DateExpressionParser.parse(timeRange.getTo(), settings).orElseThrow().toInstant())
                .as("The end of " + timeRange.getName())
                .isEqualTo(to);
    }

    private static DateTimeSettings london(final String now) {
        return DateTimeSettings.builder()
                .referenceTime(Instant.parse(now).toEpochMilli())
                .timeZone(UserTimeZone.builder().use(Use.ID).id("Europe/London").build())
                .build();
    }
}
