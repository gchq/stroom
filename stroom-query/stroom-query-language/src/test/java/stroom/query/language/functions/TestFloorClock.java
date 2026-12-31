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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestFloorClock {

    private static final ExpressionContext LONDON = DateFunctionTestUtil.at("Europe/London", "2024-07-01T12:00:00Z");
    private static final ExpressionContext LORD_HOWE =
            DateFunctionTestUtil.at("Australia/Lord_Howe", "2024-07-01T12:00:00Z");

    private static Val time(final String text) {
        return ValDateTime.create(Instant.parse(text));
    }

    // Shifts of eight hours from 06:00 on the clock of London, which is an hour ahead of UTC in August.
    @Test
    void theLastBoundaryAtOrBefore() throws ParseException {
        assertThat(DateFunctionTestUtil.eval(LONDON, "floorClock(${field}, 8h, 6h)", time("2024-08-15T09:45:00Z")))
                .hasToString("2024-08-15T05:00:00.000Z");
        assertThat(DateFunctionTestUtil.eval(LONDON, "floorClock(${field}, 8h, 6h)", time("2024-08-15T05:00:00Z")))
                .hasToString("2024-08-15T05:00:00.000Z");
        assertThat(DateFunctionTestUtil.eval(LONDON, "floorClock(${field}, 8h, 6h)", time("2024-08-15T04:59:59Z")))
                .hasToString("2024-08-14T21:00:00.000Z");
        assertThat(DateFunctionTestUtil.eval(
                LONDON, "floorClock(${field}, 8h, 6h, 'UTC')", time("2024-08-15T09:45:00Z")))
                .hasToString("2024-08-15T06:00:00.000Z");
        assertThat(DateFunctionTestUtil.eval(LONDON, "floorClock(${field}, 8h, 'UTC')", time("2024-08-15T09:45:00Z")))
                .hasToString("2024-08-15T08:00:00.000Z");
    }

    // The clocks of London skip 01:00 to 02:00 on 31 March 2024, so the boundary at 01:30 is the moment of the
    // change.
    @Test
    void aBoundaryThatTheClocksSkipIsTheMomentOfTheChange() throws ParseException {
        assertThat(DateFunctionTestUtil.eval(LONDON, "floorClock(${field}, 90m)", time("2024-03-31T01:10:00Z")))
                .hasToString("2024-03-31T01:00:00.000Z");
    }

    // On Lord Howe Island the clocks go back by half an hour, from 02:00 to 01:30, on 7 April 2024. 15:15Z is 01:45
    // the second time, and the boundary at 01:00 is before both.
    @Test
    void clocksThatChangeByHalfAnHour() throws ParseException {
        assertThat(DateFunctionTestUtil.eval(LORD_HOWE, "floorClock(${field}, 1h)", time("2024-04-06T15:15:00Z")))
                .hasToString("2024-04-06T14:00:00.000Z");
    }

    @Test
    void whatIsNotTakenIsRefusedOrAnError() throws ParseException {
        assertThatThrownBy(() -> DateFunctionTestUtil.eval(LONDON, "floorClock(now(), 7h)", ValNull.INSTANCE))
                .hasMessageContaining("The size of 'floorClock' is a positive duration that divides 24 hours");
        assertThatThrownBy(() -> DateFunctionTestUtil.eval(LONDON, "floorClock(today(), 1h)", ValNull.INSTANCE))
                .hasMessageContaining("A date has no time of day, so 'floorClock' takes a datetime");
        assertThat(DateFunctionTestUtil.eval(LONDON, "floorClock(now(), ${field})", ValDuration.create(7 * 3_600_000L))
                .toString())
                .contains("The size of 'floorClock' is a positive duration that divides 24 hours");
        assertThat(DateFunctionTestUtil.eval(LONDON, "floorClock(${field}, 1h)", ValNull.INSTANCE))
                .isEqualTo(ValNull.INSTANCE);
    }
}
