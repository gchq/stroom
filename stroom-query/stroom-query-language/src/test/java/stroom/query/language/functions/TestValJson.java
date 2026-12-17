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

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestValJson {

    @Test
    void isHeldAsItsTextWithNoSpaces() {
        final ValJson json = (ValJson) ValJson.parse("{ \"a\" : [1, 2.50, true] }");

        assertThat(json.getText()).isEqualTo("{\"a\":[1,2.50,true]}");
        assertThat(json.toString()).isEqualTo("{\"a\":[1,2.50,true]}");
    }

    @Test
    void textIsShownWithoutItsQuotes() {
        assertThat(ValJson.parse("\"hello\"").toString()).isEqualTo("hello");
    }

    @Test
    void jsonNullIsNull() {
        assertThat(ValJson.parse("null")).isEqualTo(ValNull.INSTANCE);
    }

    @Test
    void textThatIsNotJsonIsRefused() {
        assertThatThrownBy(() -> ValJson.parse("{a"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("isn't JSON");
        assertThatThrownBy(() -> ValJson.parse(""))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ValJson.parse("{\"a\":1} junk"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ValJson.parse("null garbage"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ValJson.parse("[1]]"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void numberIsCastAsADecimalWouldBe() {
        assertThat(Casts.toDecimal(ValJson.parse("0.1"))).isEqualTo(ValDecimal.create(new BigDecimal("0.1")));
        assertThat(Casts.toLong(ValJson.parse("5.7"))).isEqualTo(ValLong.create(5));
        assertThat(Casts.toDouble(ValJson.parse("12345678901234567890")))
                .isEqualTo(ValDouble.create(1.2345678901234567e19));
        assertThat(Casts.toBoolean(ValJson.parse("true"))).isEqualTo(ValBoolean.TRUE);
    }

    @Test
    void jsonThatIsNotOfTheTypeIsNull() {
        assertThat(Casts.toLong(ValJson.parse("\"5\""))).isEqualTo(ValNull.INSTANCE);
        assertThat(Casts.toBoolean(ValJson.parse("[true]"))).isEqualTo(ValNull.INSTANCE);
    }

    @Test
    void otherTypesAreRefusedWithAdvice() {
        assertThat(Casts.toDateTime(ValJson.parse("\"2024-01-01T00:00:00Z\""), null, null).toString())
                .contains("toDateTime(toString(x))");
        assertThat(Casts.toIp(ValJson.parse("\"10.0.0.1\"")).toString()).contains("toIp(toString(x))");
    }

    @Test
    void jsonIsNotCompared() {
        assertThat(StaticTypes.comparisonRefusal(Type.JSON, Type.JSON, false)).contains("JSON can't be compared");
    }

    @Test
    void jsonIsSortedByItsText() {
        final List<Val> values = new ArrayList<>(List.of(ValJson.parse("[2]"), ValJson.parse("[1]")));

        values.sort(values.getFirst().getDefaultComparator(true));

        assertThat(values).containsExactly(ValJson.parse("[1]"), ValJson.parse("[2]"));
    }

    @Test
    void isWrittenAsAParseOfItsText() {
        final StringBuilder sb = new StringBuilder();
        ValJson.parse("{\"a\":\"it's\"}").appendString(sb);

        assertThat(sb.toString()).isEqualTo("parseJson('{\"a\":\"it\\'s\"}')");
    }

    // JSON is given as plain Java values, a number as it was read, for whatever writes it as JSON.
    @Test
    void toJavaValue() {
        final Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("b", Arrays.asList(1, new BigDecimal("2.50"), null, true));
        expected.put("a", Map.of("c", "x"));

        assertThat(((ValJson) ValJson.parse("{\"b\":[1,2.50,null,true],\"a\":{\"c\":\"x\"}}")).toJavaValue())
                .isEqualTo(expected);
        assertThat(((ValJson) ValJson.parse("\"x\"")).toJavaValue()).isEqualTo("x");
    }
}
