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

package stroom.query.language.functions;

import stroom.query.api.DateTimeSettings;
import stroom.query.api.UserTimeZone;
import stroom.query.api.UserTimeZone.Use;

import org.junit.jupiter.api.Test;

import java.text.ParseException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestGetState {

    // The effective times that the state is looked up at.
    private final List<Long> lookups = new ArrayList<>();
    private final ExpressionContext london = ExpressionContext.builder()
            .dateTimeSettings(DateTimeSettings.builder()
                    .timeZone(UserTimeZone.builder().use(Use.ID).id("Europe/London").build())
                    .build())
            .stateProvider((map, key, effectiveTimeMs) -> {
                lookups.add(effectiveTimeMs);
                return ValString.create(map + "/" + key);
            })
            .build();

    @Test
    void dateIsItsMidnightInTheQueryZone() throws ParseException {
        // Midnight in London in summer is 11pm the day before in UTC.
        assertThat(eval("getState('map', 'key', toDate('2024-07-01'))", ValNull.INSTANCE))
                .isEqualTo(ValString.create("map/key"));
        assertThat(eval("getState('map', 'key', ${field})", ValDate.create(LocalDate.parse("2024-07-01"))))
                .isEqualTo(ValString.create("map/key"));
        assertThat(lookups)
                .containsExactly(millis("2024-06-30T23:00:00Z"), millis("2024-06-30T23:00:00Z"));
    }

    @Test
    void datetimeIsItsInstant() throws ParseException {
        assertThat(eval("getState('map', 'key', ${field})",
                ValDateTime.create(Instant.parse("2024-07-01T08:00:00Z"))))
                .isEqualTo(ValString.create("map/key"));
        assertThat(lookups)
                .containsExactly(millis("2024-07-01T08:00:00Z"));
    }

    @Test
    void otherTypesAreRefused() throws ParseException {
        assertThatThrownBy(() -> eval("getState('map', 'key', '2024-07-01')", ValNull.INSTANCE))
                .hasMessageContaining("Cast it, as in toDateTime(x)");
        assertThat(eval("getState('map', 'key', ${field})", ValLong.create(0)))
                .isEqualTo(ValErr.create(
                        "A long is not a date. Make a number a datetime with its unit, as in fromEpoch(x, 'ms')"));
        assertThat(lookups)
                .isEmpty();
    }

    private Val eval(final String expression, final Val field) throws ParseException {
        return DateFunctionTestUtil.eval(london, expression, field);
    }

    private static long millis(final String instant) {
        return Instant.parse(instant).toEpochMilli();
    }
}
