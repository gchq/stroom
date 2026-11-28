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

package stroom.ai.impl.tools.time;

import stroom.ai.impl.tools.ChatToolCallContexts;
import stroom.ai.impl.tools.ToolCalls;
import stroom.query.api.TimeRange;
import stroom.util.date.DateUtil;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

class TestToolTimeZone {

    // 2026-11-20T14:00:00.000Z, which is 2026-11-21 01:00 in Sydney (+11:00, daylight saving).
    private static final long MS = Instant.parse("2026-11-20T14:00:00Z").toEpochMilli();
    private static final ToolTimeZone SYDNEY = new ToolTimeZone(ZoneId.of("Australia/Sydney"),
            ToolTimeZone.Source.PREFERENCE, null);

    @Test
    void aTimeIsShownInTheZoneWithItsOffset() {
        assertThat(SYDNEY.dateTime(MS)).isEqualTo("2026-11-21T01:00:00.000+11:00");
        assertThat(SYDNEY.dateTime(Instant.ofEpochMilli(MS + 123))).isEqualTo("2026-11-21T01:00:00.123+11:00");
    }

    @Test
    void inUtcATimeIsShownAsStroomWritesOne() {
        assertThat(ToolTimeZone.UTC.dateTime(MS)).isEqualTo(DateUtil.createNormalDateTimeString(MS))
                .isEqualTo("2026-11-20T14:00:00.000Z");
    }

    @Test
    void aDateIsTheDayInTheZone() {
        assertThat(SYDNEY.date(Instant.ofEpochMilli(MS))).isEqualTo("2026-11-21");
        assertThat(ToolTimeZone.UTC.date(Instant.ofEpochMilli(MS))).isEqualTo("2026-11-20");
    }

    @Test
    void aResultsOwnFormatIsKeptInTheZone() {
        final DateTimeFormatter format = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT);

        assertThat(SYDNEY.format(format, Instant.ofEpochMilli(MS))).isEqualTo("2026-11-21 01:00");
        assertThat(ToolTimeZone.UTC.format(format, Instant.ofEpochMilli(MS))).isEqualTo("2026-11-20 14:00");
    }

    /// A result's times say their period's offset, not today's (seen: "Australia/Sydney (+11:00)" said for
    /// September times, which are +10:00).
    @Test
    void aPeriodsTimesSayItsOwnOffset() {
        final long september1 = Instant.parse("2026-09-01T00:00:00Z").toEpochMilli();
        final long september30 = Instant.parse("2026-09-30T00:00:00Z").toEpochMilli();

        assertThat(SYDNEY.label(september1, september30)).isEqualTo("Australia/Sydney (+10:00)");
        assertThat(SYDNEY.stated(september1, september30))
                .isEqualTo("Times are in Australia/Sydney (+10:00), the user's Stroom time zone preference.");
        assertThat(SYDNEY.label(MS, MS)).isEqualTo("Australia/Sydney (+11:00)");
    }

    @Test
    void aPeriodAcrossAChangeOfClocksSaysBothOffsets() {
        // Sydney's clocks go forward on 2026-10-04 and back on 2027-04-04.
        final long september = Instant.parse("2026-09-20T00:00:00Z").toEpochMilli();
        final long october = Instant.parse("2026-10-20T00:00:00Z").toEpochMilli();
        final long nextMay = Instant.parse("2027-05-01T00:00:00Z").toEpochMilli();

        assertThat(SYDNEY.offsets(september, october)).isEqualTo("+10:00 to +11:00");
        assertThat(SYDNEY.offsets(october, nextMay)).isEqualTo("+11:00 to +10:00");
        assertThat(SYDNEY.offsets(september, nextMay)).isEqualTo("+10:00 and +11:00");
        // An end before the start reads as the start.
        assertThat(SYDNEY.offsets(october, september)).isEqualTo("+11:00");
    }

    @Test
    void aQuerysTimeRangeSaysItsOwnOffset() {
        // Seen: a sequence over September said "Australia/Sydney (+11:00)" under "Time: ...+10:00 to ...+10:00".
        final TimeRange september = new TimeRange(null, "2026-09-01T00:00:00.000+10:00",
                "2026-10-01T00:00:00.000+10:00");

        assertThat(SYDNEY.stated(september)).startsWith("Times are in Australia/Sydney (+10:00),");
        assertThat(SYDNEY.stated(new TimeRange(null, "2026-09-01T00:00:00.000+10:00", null)))
                .startsWith("Times are in Australia/Sydney (+10:00),");
        assertThat(SYDNEY.stated(new TimeRange(null, String.valueOf(MS), "")))
                .startsWith("Times are in Australia/Sydney (+11:00),");
        // Ends that aren't times say the offset now, as a result without a period does.
        assertThat(SYDNEY.stated(new TimeRange(null, "now() - 1d", "now()"))).isEqualTo(SYDNEY.stated());
        assertThat(SYDNEY.stated((TimeRange) null)).isEqualTo(SYDNEY.stated());
    }

    @Test
    void utcAndAnOffsetSayNoOtherOffset() {
        final long from = Instant.parse("2026-09-01T00:00:00Z").toEpochMilli();
        final ToolTimeZone offset = new ToolTimeZone(ZoneId.of("+10:00"), ToolTimeZone.Source.GIVEN, null);

        assertThat(ToolTimeZone.UTC.stated(from, MS)).isEqualTo("Times are in UTC.");
        assertThat(offset.stated(from, MS)).isEqualTo("Times are in +10:00.");
    }

    @Test
    void withoutAPeriodARegionsOffsetIsSaidToBeNow() {
        assertThat(SYDNEY.label()).startsWith("Australia/Sydney (+1").endsWith(" now)");
        assertThat(ToolTimeZone.UTC.label()).isEqualTo("UTC");
    }

    @Test
    void theZoneOfAToolWithoutTimeZoneIsTheUsersPreference() {
        final ToolTimeZone zone = UserTimeZones.preference(ToolCalls.inChatInZone(1, "Australia/Sydney"));

        assertThat(zone.id()).isEqualTo("Australia/Sydney");
        assertThat(zone.stated()).startsWith("Times are in Australia/Sydney (")
                .endsWith("), the user's Stroom time zone preference.");
    }

    @Test
    void theChatsOwnLinesAreInTheUsersPreferenceToo() {
        final ChatToolCallContexts contexts = ToolCalls.chatContexts();
        contexts.setPreferredTimeZones(ToolCalls.preferring("Australia/Sydney"));

        assertThat(contexts.timeZone(1).id()).isEqualTo("Australia/Sydney");
        assertThat(ToolCalls.chatContexts().timeZone(1).isUtc()).isTrue();
    }

    @Test
    void withoutAPreferenceTheZoneIsUtcSaidSo() {
        final ToolTimeZone zone = UserTimeZones.preference(ToolCalls.inChat(1));

        assertThat(zone.isUtc()).isTrue();
        assertThat(zone.note()).isEqualTo("The user's Stroom time zone preference isn't known here, so times are in "
                                          + "UTC.");
    }
}
