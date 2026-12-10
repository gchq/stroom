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

package stroom.ai.impl.tools.workspace;

import stroom.ai.impl.tools.time.ToolTimeZone;

import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestTableTimes {

    private static final ToolTimeZone SYDNEY = new ToolTimeZone(ZoneId.of("Australia/Sydney"),
            ToolTimeZone.Source.BROWSER, null);

    @Test
    void onlyInstantsInUtcAreShownInTheZone() {
        final TableTimes times = new TableTimes(SYDNEY);

        assertThat(times.shown("2026-09-30T23:45:00Z")).isEqualTo("2026-10-01T09:45:00+10:00");
        assertThat(times.shown("2026-11-20T14:00:00.000Z")).isEqualTo("2026-11-21T01:00:00+11:00");
        assertThat(times.shown("2026-10-01T06:24Z")).isEqualTo("2026-10-01T16:24:00+10:00");
        // A time with an offset of its own, a date, a number, text, and what only looks like an instant.
        assertThat(times.shown("2026-10-01T09:45:00+10:00")).isEqualTo("2026-10-01T09:45:00+10:00");
        assertThat(times.shown("2026-10-01")).isEqualTo("2026-10-01");
        assertThat(times.shown("1764000000000")).isEqualTo("1764000000000");
        assertThat(times.shown("built 2026-09-30T23:45:00Z")).isEqualTo("built 2026-09-30T23:45:00Z");
        assertThat(times.shown("2026-13-45T25:61:00Z")).isEqualTo("2026-13-45T25:61:00Z");
        assertThat(times.shown((String) null)).isNull();
        assertThat(times.shown(Arrays.asList("a1", "2026-09-30T23:45:00Z", null)))
                .containsExactly("a1", "2026-10-01T09:45:00+10:00", null);
        assertThat(times.said()).isEqualTo("Times (UTC in the file) are shown in Australia/Sydney (+10:00 to "
                                           + "+11:00), the user's device's time zone.");
    }

    @Test
    void inUtcOrWithNoInstantShownNothingIsChangedOrSaid() {
        final TableTimes utc = new TableTimes(ToolTimeZone.UTC);
        final List<String> row = List.of("2026-09-30T23:45:00Z");

        assertThat(utc.shown(row)).isSameAs(row);
        assertThat(utc.said()).isEmpty();
        final TableTimes sydney = new TableTimes(SYDNEY);
        sydney.shown(List.of("a1", "2026-10-01"));
        assertThat(sydney.said()).isEmpty();
    }
}
