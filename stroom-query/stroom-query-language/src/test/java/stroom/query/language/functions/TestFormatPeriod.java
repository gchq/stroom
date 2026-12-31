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

import java.text.ParseException;
import java.time.Period;

import static org.assertj.core.api.Assertions.assertThat;

class TestFormatPeriod {

    @ParameterizedTest
    @CsvSource({
            "P1Y2M3D,P1Y2M3D",
            "P14D,P14D",
            "P0D,P0D"})
    void periods(final String period, final String expected) throws ParseException {
        assertThat(eval(ValPeriod.create(Period.parse(period)))).isEqualTo(ValString.create(expected));
    }

    @Test
    void otherTypes() throws ParseException {
        // Text is only read as a period by a cast.
        assertThat(eval(ValString.create("P1Y2W"))).isEqualTo(ValErr.create(
                "formatPeriod() takes a period, but is given a string. Cast it, as in toPeriod(x)"));
        assertThat(eval(ValString.create("")).type()).isEqualTo(Type.ERR);
        assertThat(eval(ValNull.INSTANCE)).isEqualTo(ValNull.INSTANCE);
        assertThat(eval(ValString.create("PT1H")).type()).isEqualTo(Type.ERR);
        assertThat(eval(ValDuration.create(1)).type()).isEqualTo(Type.ERR);
    }

    @Test
    void literal() throws ParseException {
        assertThat(DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, "formatPeriod(P18M)", ValNull.INSTANCE))
                .isEqualTo(ValString.create("P1Y6M"));
    }

    private static Val eval(final Val field) throws ParseException {
        return DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, "formatPeriod(${field})", field);
    }
}
