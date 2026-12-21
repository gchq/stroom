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

import static org.assertj.core.api.Assertions.assertThat;

class TestNumberText {

    // The shortest digits, with an exponent below 0.000001 and from 1e21 up, as JavaScript and JSON show them. The cast
    // of the text gives the same double back.
    @ParameterizedTest
    @CsvSource({
            "0.1,0.1",
            "5,5",
            "-0.5,-0.5",
            "123.456,123.456",
            "0.000001,0.000001",
            "0.0000015,0.0000015",
            "1e-7,1e-7",
            "-1.5e-7,-1.5e-7",
            "1e20,100000000000000000000",
            "1e21,1e+21",
            "1.2345e22,1.2345e+22",
            "1e300,1e+300",
            // Java's shortest digits of the smallest double, where JavaScript's are 5e-324.
            "4.9e-324,4.9e-324",
            "1.7976931348623157e308,1.7976931348623157e+308",
            "0.30000000000000004,0.30000000000000004"})
    void testDouble(final double value, final String expected) {
        final ValDouble val = ValDouble.create(value);
        assertThat(val.toString()).isEqualTo(expected);
        assertThat(Casts.toDouble(ValString.create(expected))).isEqualTo(val);
    }

    // A float is shown by its own shortest digits, so 0.1 is 0.1 and not the digits of its double.
    @ParameterizedTest
    @CsvSource({
            "0.1,0.1",
            "1.1,1.1",
            "5,5",
            "1e-7,1e-7",
            "3.4e38,3.4e+38",
            "16777216,16777216"})
    void testFloat(final float value, final String expected) {
        final ValFloat val = ValFloat.create(value);
        assertThat(val.toString()).isEqualTo(expected);
        assertThat(Casts.toFloat(ValString.create(expected))).isEqualTo(val);
    }

    @Test
    void testZero() {
        assertThat(ValDouble.create(0).toString()).isEqualTo("0");
        assertThat(ValDouble.create(-0.0).toString()).isEqualTo("0");
        assertThat(ValFloat.create(-0F).toString()).isEqualTo("0");
    }

    // There is no NaN or infinity, so none is shown, as with null.
    @Test
    void testNotANumber() {
        assertThat(ValDouble.create(Double.NaN).toString()).isNull();
        assertThat(ValDouble.create(Double.NEGATIVE_INFINITY).toString()).isNull();
        assertThat(ValFloat.create(Float.POSITIVE_INFINITY).toString()).isNull();
    }
}
