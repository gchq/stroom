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
