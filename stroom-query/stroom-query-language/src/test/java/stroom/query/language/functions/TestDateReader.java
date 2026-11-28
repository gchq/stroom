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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestDateReader {

    private static final ZoneId LONDON = ZoneId.of("Europe/London");
    private static final Supplier<ZoneId> NOT_NEEDED = () -> {
        throw new AssertionError("The time zone is not needed");
    };

    @Test
    void datesAndDatetimes() {
        assertThat(DateReader.readInstant(ValDateTime.create(5), NOT_NEEDED)).isEqualTo(Instant.ofEpochMilli(5));
        assertThat(DateReader.readInstant(ValDateTime.create(Instant.parse("2024-07-01T10:00:00.123456789Z")),
                NOT_NEEDED)).isEqualTo(Instant.parse("2024-07-01T10:00:00.123456789Z"));
        // A date is its midnight in the time zone that the function counts in.
        assertThat(DateReader.readInstant(ValDate.create(LocalDate.parse("2024-07-01")), () -> LONDON))
                .isEqualTo(Instant.parse("2024-06-30T23:00:00Z"));
        assertThat(DateReader.read(ValDate.create(LocalDate.parse("2024-07-01")), () -> LONDON))
                .isEqualTo(Instant.parse("2024-06-30T23:00:00Z").atZone(LONDON));
    }

    // Text is only read as a date by a cast, and a number by a function that says its unit.
    @Test
    void valuesThatAreNotDates() {
        assertThatThrownBy(() -> DateReader.readInstant(ValString.create("2024-07-01T09:00:00Z"), NOT_NEEDED))
                .isInstanceOf(DateTimeException.class)
                .hasMessage("Text is not a date. Cast it, as in toDateTime(x)");
        for (final Val val : List.of(ValLong.create(5), ValDouble.create(5.9), ValDouble.create(Double.NaN))) {
            assertThatThrownBy(() -> DateReader.readInstant(val, NOT_NEEDED))
                    .isInstanceOf(DateTimeException.class)
                    .hasMessage(Casts.article(val.type()) + " is not a date. Make a number a datetime with its unit, "
                                + "as in fromEpoch(x, 'ms')");
        }
        for (final Val val : List.of(ValDuration.create(5), ValPeriod.create(0, 0, 1), ValBoolean.TRUE)) {
            assertThatThrownBy(() -> DateReader.readInstant(val, NOT_NEEDED))
                    .isInstanceOf(DateTimeException.class)
                    .hasMessage(Casts.article(val.type()) + " is not a date");
        }
    }

    @Test
    void readIfDate() {
        assertThat(DateReader.readIfDate(ValDateTime.create(5), () -> LONDON))
                .isEqualTo(Instant.ofEpochMilli(5).atZone(LONDON));
        for (final Val val : List.of(ValNull.INSTANCE, ValErr.create("bad"))) {
            assertThat(DateReader.readIfDate(val, () -> LONDON)).as(val.toString()).isNull();
        }
        // Text is not read, and blank text is not null.
        for (final Val val : List.of(ValString.create(" "), ValString.create("2024-07-01"), ValDuration.create(5),
                ValBoolean.TRUE, ValDouble.create(Double.NaN))) {
            assertThatThrownBy(() -> DateReader.readIfDate(val, () -> LONDON))
                    .isInstanceOf(DateTimeException.class);
        }
    }

    // Text, as parseDate() reads it.
    @ParameterizedTest
    @CsvSource({
            "2024-07-01T09:00:00Z,2024-07-01T09:00:00Z",
            "2024-07-01T09:00:00.123+02:00,2024-07-01T07:00:00.123Z",
            "2024-07-01T09:00:00+0200,2024-07-01T07:00:00Z",
            "2024-07-01T10:00:00.123456789Z,2024-07-01T10:00:00.123456789Z",
            "0001-01-01T00:00:00Z,0001-01-01T00:00:00Z"})
    void textThatDoesNotNeedTheTimeZone(final String text, final Instant expected) {
        assertThat(DateReader.parseDate(text, NOT_NEEDED)).isEqualTo(expected);
    }

    // In the time zone that the function is given, and in UTC if it is that of the query, as data is.
    @ParameterizedTest
    @CsvSource({
            "2024-07-01T09:00:00,2024-07-01T08:00:00Z,2024-07-01T09:00:00Z",
            "2024-07-01,2024-06-30T23:00:00Z,2024-07-01T00:00:00Z"})
    void textThatNeedsTheTimeZone(final String text, final Instant inLondon, final Instant inUtc) {
        assertThat(DateReader.parseDate(text, () -> LONDON)).isEqualTo(inLondon);
        assertThat(DateReader.parseDate(text, new QueryZone(DateFunctionTestUtil.LONDON))).isEqualTo(inUtc);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "+999999999-01-01T00:00:00Z", "-999999999-01-01T00:00:00+01:00", "+999999999-01-01T00:00:00",
            "+999999999-01-01", "+10000-01-01T00:00:00Z", "0000-12-31T23:59:59.999999999Z"})
    void textOutsideTheYearsOneTo9999(final String text) {
        assertThatThrownBy(() -> DateReader.parseDate(text, () -> ZoneOffset.UTC))
                .isInstanceOf(DateTimeException.class)
                .hasMessage("'" + text + "' is not in the years 1 to 9999");
    }

    @ParameterizedTest
    @ValueSource(strings = {"soon", "", "2024-13-01", "2024-07-01T25:00:00Z", "1h", "1719824400000"})
    void textThatIsNotADate(final String text) {
        assertThatThrownBy(() -> DateReader.parseDate(text, () -> ZoneOffset.UTC))
                .isInstanceOf(DateTimeException.class);
    }
}
