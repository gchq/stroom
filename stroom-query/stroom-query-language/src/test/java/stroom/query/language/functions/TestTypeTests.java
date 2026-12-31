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

import stroom.query.language.types.TextReader;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The tests of type, `isString()` to `isXml()`, of a value of every type. Each tests the type that a value has, and
/// not what it could be read as, and a narrower number is a long or a double.
class TestTypeTests {

    private static final Map<String, Val> VALUES = Map.ofEntries(
            Map.entry("string", ValString.create("5")),
            Map.entry("boolean", ValBoolean.TRUE),
            Map.entry("long", ValLong.create(5)),
            Map.entry("integer", ValInteger.create(5)),
            Map.entry("short", ValShort.create((short) 5)),
            Map.entry("byte", ValByte.create((byte) 5)),
            Map.entry("double", ValDouble.create(5.5)),
            Map.entry("float", ValFloat.create(5.5F)),
            Map.entry("decimal", ValDecimal.create(new BigDecimal("5.5"))),
            Map.entry("date", ValDate.create(LocalDate.of(2024, 7, 1))),
            Map.entry("datetime", ValDateTime.create(Instant.parse("2024-07-01T00:00:00Z"))),
            Map.entry("duration", ValDuration.create(Duration.ofHours(1))),
            Map.entry("period", ValPeriod.create(Period.ofDays(1))),
            Map.entry("ip", ValIp.create(TextReader.readIp("10.0.0.1"))),
            Map.entry("xml", ValXml.create("<a/>".getBytes(StandardCharsets.UTF_8))),
            Map.entry("null", ValNull.INSTANCE),
            Map.entry("error", ValErr.create("bad")));

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "isString|string",
            "isBoolean|boolean",
            "isLong|long integer short byte",
            "isDouble|double float",
            "isDecimal|decimal",
            "isNumber|long integer short byte double float decimal",
            "isDate|date",
            "isDateTime|datetime",
            "isDuration|duration",
            "isPeriod|period",
            "isIp|ip",
            "isXml|xml",
            "isNull|null",
            "isError|error",
            "isValue|string boolean long integer short byte double float decimal date datetime duration period ip "
            + "xml"})
    void trueOnlyForItsTypes(final String function, final String types) throws ParseException {
        final List<String> trueFor = List.of(types.split(" "));
        for (final Map.Entry<String, Val> entry : VALUES.entrySet()) {
            assertThat(eval(function + "(${field})", entry.getValue()))
                    .as(function + " of a " + entry.getKey())
                    .isEqualTo(ValBoolean.create(trueFor.contains(entry.getKey())));
        }
    }

    // Text is text, whatever it could be read as.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "isLong('5')|false",
            "isDateTime('2024-07-01T00:00:00Z')|false",
            "isIp('10.0.0.1')|false",
            "isIp(toIp('10.0.0.1'))|true",
            "isDate(toDate('2024-07-01'))|true",
            "isDateTime(toDate('2024-07-01'))|false",
            "isDecimal(toDecimal('0.1'))|true",
            "isDuration(1h)|true",
            "isPeriod(P1D)|true",
            "typeOf(toDate('2024-07-01'))|date",
            "typeOf(toInteger('5'))|long",
            "typeOf(toFloat('5.5'))|double"})
    void constants(final String expression, final String expected) throws ParseException {
        assertThat(eval(expression, ValNull.INSTANCE)).hasToString(expected);
    }

    private static Val eval(final String expression, final Val field) throws ParseException {
        return DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, expression, field);
    }
}
