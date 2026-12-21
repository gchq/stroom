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

package stroom.query.common.v2.format;

import stroom.query.api.Column;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.Format;
import stroom.query.api.NumberFormatSettings;
import stroom.query.language.functions.Type;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValDuration;
import stroom.query.language.functions.ValList;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValString;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestFormatterFactory {

    private final FormatterFactory formatterFactory = new FormatterFactory(DateTimeSettings.builder().build());

    // A column's format applies to each value of a list, which keeps its own form.
    @Test
    void eachValueOfAListIsFormatted() {
        final Format number = Format.builder()
                .type(Format.Type.NUMBER)
                .settings(NumberFormatSettings.builder().decimalPlaces(1).build())
                .build();
        assertThat(format(number, ValList.create(Type.LONG, List.of(ValLong.create(1), ValLong.create(25)))))
                .isEqualTo("[1.0, 25.0]");

        assertThat(format(Format.DATE_TIME, ValList.create(Type.DATETIME, Arrays.asList(
                ValDateTime.create(0L), ValNull.INSTANCE))))
                .isEqualTo("[1970-01-01T00:00:00.000Z, null]");

        assertThat(format(Format.DURATION, ValList.create(Type.DURATION, List.of(
                ValDuration.create(Duration.ofMinutes(90))))))
                .isEqualTo("[1h30m]");
    }

    // A value the format can't show, as text in a column of numbers, is shown as the list shows it.
    @Test
    void aValueTheFormatCantShowIsTheListsOwn() {
        assertThat(format(Format.NUMBER, ValList.ofAny(List.of(ValString.create("a"), ValLong.create(2)))))
                .isEqualTo("['a', 2]");
        // Text is quoted in every format, as the formats of datetimes and durations show text as it is
        assertThat(format(Format.DATE_TIME, ValList.ofAny(List.of(ValDateTime.create(0L), ValString.create("a, b")))))
                .isEqualTo("[1970-01-01T00:00:00.000Z, 'a, b']");
        assertThat(format(Format.DURATION, ValList.ofAny(List.of(ValString.create("soon")))))
                .isEqualTo("['soon']");
    }

    // With no format, or a format of text, a list is shown as it always is, and a single value is as before.
    @Test
    void aListWithNoFormatIsAsItIs() {
        final ValList list = ValList.create(Type.STRING, List.of(ValString.create("a"), ValString.create("b")));
        assertThat(format(Format.GENERAL, list)).isEqualTo("['a', 'b']");
        assertThat(format(Format.TEXT, list)).isEqualTo("['a', 'b']");
        assertThat(format(Format.NUMBER, ValLong.create(7))).isEqualTo("7");
        assertThat(format(Format.NUMBER, ValList.create(Type.LONG, List.of()))).isEqualTo("[]");
    }

    private String format(final Format format, final Val value) {
        final Column column = Column.builder()
                .id("c")
                .name("c")
                .format(format)
                .build();
        return formatterFactory.create(column).format(value);
    }
}
