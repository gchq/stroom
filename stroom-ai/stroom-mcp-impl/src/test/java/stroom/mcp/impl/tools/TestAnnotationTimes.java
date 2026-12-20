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

package stroom.mcp.impl.tools;

import stroom.query.api.UserTimeZone;
import stroom.ui.config.shared.UserPreferences;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class TestAnnotationTimes {

    private static final UserPreferences CANBERRA = UserPreferences.builder()
            .dateTimePattern("dd/MM/yyyy HH:mm:ss")
            .timeZone(UserTimeZone.fromId("Australia/Canberra"))
            .build();

    @Test
    void timesAreInTheUsersPatternAndZone() {
        final AnnotationTimes times = AnnotationTimes.of(CANBERRA, Optional.empty());

        assertThat(times.format(Instant.parse("2026-11-20T22:00:00Z"))).isEqualTo("21/11/2026 09:00:00");
        assertThat(times.format(1_763_676_000_000L)).isEqualTo("21/11/2025 09:00:00");
        assertThat(times.format((Long) null)).isEmpty();
        // The times shown span a year, so both of the zone's offsets.
        assertThat(times.said()).isEqualTo("Times are in the user's preferences: dd/MM/yyyy HH:mm:ss, in "
                                           + "Australia/Canberra (+11:00 and +10:00).");
    }

    /// The zone is said with the offsets of the times shown, not today's (e.g. not September's said as +11:00).
    @Test
    void theZoneIsSaidWithTheShownTimesOffsets() {
        final AnnotationTimes none = AnnotationTimes.of(CANBERRA, Optional.empty());
        assertThat(none.zoneLabel()).startsWith("Australia/Canberra (+1").endsWith(" now)");

        final AnnotationTimes september = AnnotationTimes.of(CANBERRA, Optional.empty());
        september.format(Instant.parse("2026-09-14T00:00:00Z"));
        september.cell("2026-09-15T10:00:00.000+10:00");
        assertThat(september.zoneLabel()).isEqualTo("Australia/Canberra (+10:00)");

        september.format(Instant.parse("2026-10-20T00:00:00Z"));
        assertThat(september.zoneLabel()).isEqualTo("Australia/Canberra (+10:00 to +11:00)");
    }

    @Test
    void anIsoCellWithItsZoneIsShownAsTheUserSeesTimes() {
        final AnnotationTimes times = AnnotationTimes.of(CANBERRA, Optional.empty());

        assertThat(times.cell("2026-11-20T22:00:00.000Z")).isEqualTo("21/11/2026 09:00:00");
        assertThat(times.cell("2026-11-21T09:00:00+11:00")).isEqualTo("21/11/2026 09:00:00");
        assertThat(times.cell("2026-11-20 22:00:00+0000")).isEqualTo("21/11/2026 09:00:00");
        assertThat(times.cell("2026-11-20T22:00Z")).isEqualTo("21/11/2026 09:00:00");
        // A time without its zone can't be placed, so is left as it is; so is anything else.
        assertThat(times.cell("2026-11-20T22:00:00")).isEqualTo("2026-11-20T22:00:00");
        assertThat(times.cell("1763676000000")).isEqualTo("1763676000000");
        assertThat(times.cell("jsmith")).isEqualTo("jsmith");
        assertThat(times.cell(null)).isNull();
    }

    @Test
    void timesInTextAreShownAsTheUserSeesThem() {
        final AnnotationTimes times = AnnotationTimes.of(CANBERRA, Optional.empty());

        assertThat(times.inText("Archived at 2026-11-20T22:00:00Z, uploaded at 2026-11-20T22:05:30.250Z."))
                .isEqualTo("Archived at 21/11/2026 09:00:00, uploaded at 21/11/2026 09:05:30.");
        assertThat(times.inText("Stream 12:7, port 2026")).isEqualTo("Stream 12:7, port 2026");
    }

    @Test
    void theDevicesZoneIsUsedWhereThePreferenceSaysSoAndItIsKnown() {
        final UserPreferences local = UserPreferences.builder()
                .dateTimePattern("yyyy-MM-dd HH:mm")
                .timeZone(UserTimeZone.local())
                .build();

        assertThat(AnnotationTimes.of(local, Optional.of("Europe/London")).cell("2026-11-20T22:00:00Z"))
                .isEqualTo("2026-11-20 22:00");
        final AnnotationTimes unknown = AnnotationTimes.of(local, Optional.empty());
        assertThat(unknown.cell("2026-11-20T22:00:00Z")).isEqualTo("2026-11-20 22:00");
        assertThat(unknown.said()).endsWith("The user's preferences give their device's time zone, which isn't "
                                            + "known here, so times are in UTC.");
    }

    @Test
    void stroomsDefaultsApplyWithoutPreferences() {
        final AnnotationTimes times = AnnotationTimes.of(null, Optional.empty());

        assertThat(times.pattern()).isEqualTo(UserPreferences.DEFAULT_DATE_TIME_PATTERN);
        assertThat(times.cell("2026-11-20T22:00:00Z")).isEqualTo("2026-11-20T22:00:00.000Z");
        final AnnotationTimes offset = AnnotationTimes.of(UserPreferences.builder()
                .timeZone(UserTimeZone.fromOffset(5, 30))
                .build(), Optional.empty());
        assertThat(offset.cell("2026-11-20T22:00:00Z")).isEqualTo("2026-11-21T03:30:00.000+0530");
    }
}
