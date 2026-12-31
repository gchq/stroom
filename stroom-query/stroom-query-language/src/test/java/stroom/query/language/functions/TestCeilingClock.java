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

import org.junit.jupiter.api.Test;

import java.text.ParseException;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class TestCeilingClock {

    private static final ExpressionContext LONDON = DateFunctionTestUtil.at("Europe/London", "2024-07-01T12:00:00Z");
    private static final ExpressionContext LORD_HOWE =
            DateFunctionTestUtil.at("Australia/Lord_Howe", "2024-07-01T12:00:00Z");

    private static Val time(final String text) {
        return ValDateTime.create(Instant.parse(text));
    }

    // Shifts of eight hours from 06:00 on the clock of London, which is an hour ahead of UTC in August.
    @Test
    void theFirstBoundaryAtOrAfter() throws ParseException {
        assertThat(DateFunctionTestUtil.eval(LONDON, "ceilingClock(${field}, 8h, 6h)", time("2024-08-15T09:45:00Z")))
                .hasToString("2024-08-15T13:00:00.000Z");
        // A value that is on a boundary stays there.
        assertThat(DateFunctionTestUtil.eval(LONDON, "ceilingClock(${field}, 8h, 6h)", time("2024-08-15T05:00:00Z")))
                .hasToString("2024-08-15T05:00:00.000Z");
        assertThat(DateFunctionTestUtil.eval(
                LONDON, "ceilingClock(${field}, 8h, 6h, 'UTC')", time("2024-08-15T09:45:00Z")))
                .hasToString("2024-08-15T14:00:00.000Z");
    }

    // On Lord Howe Island the clocks go back by half an hour, from 02:00 to 01:30, on 7 April 2024. 15:15Z is 01:45
    // the second time, and the next boundary, 02:00, is a quarter of an hour on.
    @Test
    void clocksThatChangeByHalfAnHour() throws ParseException {
        assertThat(DateFunctionTestUtil.eval(LORD_HOWE, "ceilingClock(${field}, 1h)", time("2024-04-06T15:15:00Z")))
                .hasToString("2024-04-06T15:30:00.000Z");
    }

    @Test
    void nullIsKept() throws ParseException {
        assertThat(DateFunctionTestUtil.eval(LONDON, "ceilingClock(${field}, 1h)", ValNull.INSTANCE))
                .isEqualTo(ValNull.INSTANCE);
    }
}
