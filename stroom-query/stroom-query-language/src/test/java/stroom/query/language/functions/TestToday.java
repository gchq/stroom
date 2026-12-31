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
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestToday {

    // Half past midnight in London, which is still the day before in UTC.
    private static final ExpressionContext LONDON = DateFunctionTestUtil.at("Europe/London", "2024-07-01T23:30:00Z");

    @Test
    void theDateNowIsThatOfTheZoneOfTheQuery() throws ParseException {
        final Val val = DateFunctionTestUtil.eval(LONDON, "today()", ValNull.INSTANCE);
        assertThat(val.type()).isEqualTo(Type.DATE);
        assertThat(val).isEqualTo(ValDate.create(LocalDate.of(2024, 7, 2)));
    }

    @Test
    void theDateNowInAZoneThatIsGiven() throws ParseException {
        assertThat(DateFunctionTestUtil.eval(LONDON, "today('UTC')", ValNull.INSTANCE))
                .isEqualTo(ValDate.create(LocalDate.of(2024, 7, 1)));
        assertThat(DateFunctionTestUtil.eval(LONDON, "today('+14:00')", ValNull.INSTANCE))
                .isEqualTo(ValDate.create(LocalDate.of(2024, 7, 2)));
        assertThat(DateFunctionTestUtil.eval(LONDON, "today('America/New_York')", ValNull.INSTANCE))
                .isEqualTo(ValDate.create(LocalDate.of(2024, 7, 1)));
    }

    // A time zone of a row is data: a blank one gives null, and one that isn't read is an error.
    @Test
    void theZoneOfARow() throws ParseException {
        assertThat(DateFunctionTestUtil.eval(LONDON, "today(${field})", ValString.create("UTC")))
                .isEqualTo(ValDate.create(LocalDate.of(2024, 7, 1)));
        assertThat(DateFunctionTestUtil.eval(LONDON, "today(${field})", ValString.create("")))
                .isEqualTo(ValNull.INSTANCE);
        assertThat(DateFunctionTestUtil.eval(LONDON, "today(${field})", ValNull.INSTANCE))
                .isEqualTo(ValNull.INSTANCE);
        final Val bad = DateFunctionTestUtil.eval(LONDON, "today(${field})", ValString.create("Mars/Base"));
        assertThat(bad.type()).isEqualTo(Type.ERR);
        assertThat(bad.toString()).contains("'Mars/Base' is not a time zone");
    }

    // A date can be stepped by a period, and compared with another, with no time of day.
    @Test
    void theDateNowIsADate() throws ParseException {
        assertThat(DateFunctionTestUtil.eval(LONDON, "today() - P1D", ValNull.INSTANCE))
                .isEqualTo(ValDate.create(LocalDate.of(2024, 7, 1)));
        assertThat(DateFunctionTestUtil.eval(LONDON, "today() = date('2024-07-02')", ValNull.INSTANCE))
                .isEqualTo(ValBoolean.TRUE);
    }

    @Test
    void whatIsNotAZoneIsRefused() {
        assertThatThrownBy(() -> DateFunctionTestUtil.eval(LONDON, "today(5)", ValNull.INSTANCE))
                .hasMessageContaining("today() takes a string, but is given a long");
        assertThatThrownBy(() -> DateFunctionTestUtil.eval(LONDON, "today('Mars/Base')", ValNull.INSTANCE))
                .hasMessageContaining("'Mars/Base' is not a time zone");
        assertThatThrownBy(() -> DateFunctionTestUtil.eval(LONDON, "today('UTC', 'UTC')", ValNull.INSTANCE))
                .isInstanceOf(Exception.class);
    }
}
