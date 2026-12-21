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

package stroom.job.impl;

import stroom.docref.DocRef;
import stroom.job.api.ScheduleTimeZones;
import stroom.job.shared.GetScheduledTimesRequest;
import stroom.job.shared.ScheduledTimes;
import stroom.util.shared.UserRef;
import stroom.util.shared.scheduler.Schedule;
import stroom.util.shared.scheduler.ScheduleType;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class TestScheduleService {

    private static final Schedule NINE_DAILY = new Schedule(ScheduleType.CRON, "0 9 *");
    private static final long REFERENCE = Instant.parse("2024-07-01T00:00:00Z").toEpochMilli();
    private static final long NINE_UTC = Instant.parse("2024-07-01T09:00:00Z").toEpochMilli();
    private static final DocRef RULE = new DocRef("AnalyticRule", "rule", "rule");
    private static final UserRef USER = UserRef.builder().uuid("user").build();

    // A schedule of no document is read in UTC
    @Test
    void scheduleOfNoDocumentIsReadInUtc() {
        final ScheduleTimeZones scheduleTimeZones = Mockito.mock(ScheduleTimeZones.class);
        final ScheduledTimes times = new ScheduleService(Optional.of(scheduleTimeZones))
                .getScheduledTimes(new GetScheduledTimesRequest(NINE_DAILY, REFERENCE, null));

        assertThat(times.getNextScheduledTimeMs()).isEqualTo(NINE_UTC);
        Mockito.verifyNoInteractions(scheduleTimeZones);
    }

    // A schedule of a document is read in the document's time zone, as its user
    @Test
    void scheduleOfADocumentIsReadInItsTimeZone() {
        final ScheduleTimeZones scheduleTimeZones = Mockito.mock(ScheduleTimeZones.class);
        Mockito.when(scheduleTimeZones.zoneIdOf(RULE, USER)).thenReturn(ZoneId.of("Europe/London"));
        final ScheduledTimes times = new ScheduleService(Optional.of(scheduleTimeZones))
                .getScheduledTimes(new GetScheduledTimesRequest(NINE_DAILY, REFERENCE, null, RULE, USER));

        assertThat(times.getError()).isNull();
        assertThat(times.getNextScheduledTimeMs()).isEqualTo(Instant.parse("2024-07-01T08:00:00Z").toEpochMilli());
    }

    // A document whose zone isn't known, or with nothing to give zones, is read in UTC
    @Test
    void scheduleWithNoKnownZoneIsReadInUtc() {
        final ScheduleTimeZones scheduleTimeZones = Mockito.mock(ScheduleTimeZones.class);
        assertThat(new ScheduleService(Optional.of(scheduleTimeZones))
                .getScheduledTimes(new GetScheduledTimesRequest(NINE_DAILY, REFERENCE, null, RULE, USER))
                .getNextScheduledTimeMs())
                .isEqualTo(NINE_UTC);
        assertThat(new ScheduleService(Optional.empty())
                .getScheduledTimes(new GetScheduledTimesRequest(NINE_DAILY, REFERENCE, null, RULE, USER))
                .getNextScheduledTimeMs())
                .isEqualTo(NINE_UTC);
    }
}
