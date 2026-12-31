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

import stroom.query.api.token.TokenException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.text.ParseException;
import java.time.Period;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestParsePeriod {

    @ParameterizedTest
    @CsvSource({
            "P1Y2M3D,P1Y2M3D",
            "P2W,P14D",
            "-P1M,P-1M",
            "P12M,P12M",
            "P1Y2M3D,P1Y2M3D",
            "P1M-3D,P1M-3D",
            "P0D,P0D",
            "' P3M ',P3M"})
    void texts(final String text, final String expected) throws ParseException {
        final Val period = ValPeriod.create(Period.parse(expected));

        assertThat(eval(ValString.create(text))).isEqualTo(period);
        assertThat(DateFunctionTestUtil.eval(
                DateFunctionTestUtil.LONDON, "parsePeriod('" + text + "')", ValNull.INSTANCE)).isEqualTo(period);
    }

    @ParameterizedTest
    @CsvSource({
            "PT1H,has a time part",
            "P1DT1H,which parseDuration() reads",
            "1d2h,is in the short form",
            "1m,is read by parseDuration()",
            "2w,'A period is written in ISO 8601, as P1D, P1M or P1Y2M3D'",
            "1 d,is in the short form",
            "p1y,'is ISO 8601 in lower case, which is not read. Write it in upper case, as P1Y'",
            "P1X,is not a period",
            "P,is not a period",
            "P1Y P2M,is not a period",
            "soon,'is not a period, which is written in ISO 8601, as P1Y2M3D'",
            "P99999999999D,P99999999999D"})
    void badTexts(final String text, final String message) throws ParseException {
        final Val val = eval(ValString.create(text));

        assertThat(val.type()).isEqualTo(Type.ERR);
        assertThat(val.toString()).contains(message);
        assertThatThrownBy(() -> DateFunctionTestUtil.eval(
                DateFunctionTestUtil.LONDON, "parsePeriod('" + text + "')", ValNull.INSTANCE))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining(message);
    }

    @Test
    void otherTypes() throws ParseException {
        // Only text is parsed.
        assertThat(eval(ValPeriod.create(1, 2, 3)))
                .isEqualTo(ValErr.create("parsePeriod() takes text, but is given a period"));
        assertThat(eval(ValNull.INSTANCE)).isEqualTo(ValNull.INSTANCE);
        assertThat(eval(ValString.create(" "))).isEqualTo(ValNull.INSTANCE);
        assertThat(eval(ValDuration.create(1)).toString())
                .contains("parsePeriod() takes text, but is given a duration");
        assertThat(eval(ValLong.create(1)).toString()).contains("parsePeriod() takes text, but is given a long");
        assertThat(eval(ValErr.create("bad"))).isEqualTo(ValErr.create("bad"));
    }

    private static Val eval(final Val field) throws ParseException {
        return DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, "parsePeriod(${field})", field);
    }
}
