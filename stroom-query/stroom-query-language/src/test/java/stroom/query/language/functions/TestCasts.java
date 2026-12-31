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
import stroom.query.language.types.TextReader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// The casts, as the table of casts in the record of types and comparisons gives them, of values in a field, in a
/// query whose time zone is Europe/London.
class TestCasts {

    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "", value = {
            // Anything to its own type is the same value.
            "toLong|long:5|long 5",
            "toDouble|double:5.5|double 5.5",
            "toDecimal|decimal:0.1|decimal 0.1",
            "toBoolean|boolean:true|boolean true",
            "toString|string: a |string  a ",
            "toDate|date:2024-07-01|date 2024-07-01",
            "toDateTime|datetime:2024-07-01T09:00:00Z|datetime 2024-07-01T09:00:00.000Z",
            "toDuration|duration:PT1H|duration 1h",
            "toPeriod|period:P1D|period P1D",
            "toIp|ip:10.0.0.1|ip 10.0.0.1",

            // Text is read, and is null if it can't be.
            "toLong|string: 12 |long 12",
            "toLong|string:1e3|long 1000",
            "toLong|string:5.0|long 5",
            "toLong|string:5.7|null",
            "toLong|string:1h|null",
            "toLong|string:1M|null",
            "toLong|string:|null",
            "toLong|string:abc|null",
            "toLong|string:9223372036854775808|null",
            "toLong|string:2024-07-01T00:00:00Z|null",
            "toDouble|string:1.5E-3|double 0.0015",
            "toDouble|string:1e999|null",
            "toDouble|string:abc|null",
            "toDecimal|string:0.10|decimal 0.1",
            "toDecimal|string:123456789012345678901234567890123456789|null",
            "toBoolean|string:TRUE|boolean true",
            "toBoolean|string:0|boolean false",
            "toBoolean|string:a|null",
            "toBoolean|string:yes|null",
            "toDate|string:2024-07-01|date 2024-07-01",
            "toDate|string:2024-02-30|null",
            "toDate|string:2024-07-01T09:00:00Z|null",
            "toDateTime|string:2024-07-01T09:00:00Z|datetime 2024-07-01T09:00:00.000Z",
            "toDateTime|string:2024-07-01T09:00:00|datetime 2024-07-01T09:00:00.000Z",
            "toDateTime|string:1719824400000|null",
            "toDuration|string:1h30m|duration 1h30m",
            "toDuration|string:1.02:30:00|null",
            "toDuration|string:1000|null",
            "toDuration|string:1M|null",
            "toPeriod|string:P1Y2M|period P1Y2M",
            "toPeriod|string:2h|null",
            "toIp|string:::ffff:10.0.0.1|ip 10.0.0.1",
            "toIp|string:fe80::1%eth0|null",
            "toIp|string:example.com|null",

            // A boolean is 1 or 0.
            "toLong|boolean:true|long 1",
            "toDouble|boolean:false|double 0",
            "toDecimal|boolean:true|decimal 1",

            // 0 is false, and any other number is true.
            "toBoolean|long:0|boolean false",
            "toBoolean|long:-2|boolean true",
            "toBoolean|double:0.5|boolean true",
            "toBoolean|decimal:0|boolean false",

            // A fraction is dropped towards zero, and a number that doesn't fit is null.
            "toLong|double:5.7|long 5",
            "toLong|double:-5.7|long -5",
            "toLong|double:1e10|long 10000000000",
            "toLong|double:1e19|null",
            "toLong|decimal:-5.7|long -5",
            "toLong|decimal:12345678901234567890|null",
            "toInteger|double:1e10|null",
            "toInteger|long:-2147483648|integer -2147483648",
            "toInteger|string:9223372036854775808|null",

            // A long is exact as a decimal, and a double is its shortest text.
            "toDecimal|long:9007199254740993|decimal 9007199254740993",
            "toDecimal|double:0.1|decimal 0.1",
            "toDecimal|float:0.1|decimal 0.1",
            "toDecimal|double:1e300|null",
            "toDouble|float:0.1|double 0.1",
            "toDouble|decimal:0.1|double 0.1",
            // The nearest double.
            "toDouble|long:9007199254740993|double 9007199254740992",

            // A day and a datetime, in the time zone of the query.
            "toDateTime|date:2024-07-01|datetime 2024-06-30T23:00:00.000Z",
            "toDate|datetime:2024-06-30T23:30:00Z|date 2024-07-01",

            // A period of days is 24 hours a day, and one with months has no fixed length.
            "toDuration|period:P2D|error A period has no fixed length, so can't be made a duration",
            "toDuration|period:P1M|error A period has no fixed length, so can't be made a duration",

            // Null is null, and an error is that error.
            "toLong|null|null",
            "toDate|null|null",
            "toIp|error:bad|error bad",
            "toDateTime|error:bad|error bad",

            // Anything else is refused.
            "toLong|datetime:2024-07-01T00:00:00Z|error A datetime is not a number. Use toEpoch(x, 'ms')",
            "toDouble|duration:PT1H|error A duration is not a number. Divide it by a unit",
            "toLong|period:P1D|error A period is not a number",
            "toBoolean|duration:PT1H|error A duration can't be cast to a boolean",
            "toLong|date:2024-07-01|error A date can't be cast to a long",
            "toLong|ip:10.0.0.1|error An IP address can't be cast to a long",
            "toDateTime|long:5|error A long is not a datetime. Use fromEpoch(x, 'ms')",
            "toDuration|long:5|error A long is not a duration. Multiply it by a unit, as in x * 1ms",
            "toDuration|datetime:2024-07-01T00:00:00Z|error A datetime can't be cast to a duration",
            "toDate|long:5|error A long can't be cast to a date",
            "toPeriod|duration:PT24H|error A duration can't be cast to a period",
            "toIp|long:167772161|error A long can't be cast to an IP address",
            "toDecimal|ip:10.0.0.1|error An IP address can't be cast to a decimal",
            // A value is named as typeOf() names it, so a narrower number is a long or a double.
            "toDateTime|integer:5|error A long is not a datetime",
            "toDate|float:5.5|error A double can't be cast to a date"})
    void casts(final String function, final String field, final String expected) throws ParseException {
        final String actual = describe(eval(function + "(${field})", field(field)));
        // An error is given by the start of its message.
        if (expected.startsWith("error ")) {
            assertThat(actual).startsWith(expected);
        } else {
            assertThat(actual).isEqualTo(expected);
        }
    }

    // Anything is shown as text.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "long:5|5",
            "boolean:false|false",
            "date:2024-07-01|2024-07-01",
            "period:P1Y2M3D|P1Y2M3D",
            "ip:10.0.0.1|10.0.0.1"})
    void toText(final String field, final String expected) throws ParseException {
        assertThat(eval("toString(${field})", field(field))).isEqualTo(ValString.create(expected));
    }

    // Casting the text that a value is shown as gives the same value back, for every type but a list, JSON, XML or an
    // error.
    @Test
    void shownTextCastsBack() {
        final Supplier<ZoneId> utc = () -> ZoneOffset.UTC;
        final List<Val> values = List.of(
                ValLong.create(-5),
                ValDouble.create(0.1),
                ValDouble.create(1e-7),
                ValDouble.create(-1.5e300),
                ValFloat.create(0.1F),
                ValFloat.create(3.4e38F),
                ValDecimal.create(new BigDecimal("-12345678901234567890.123456789")),
                ValBoolean.TRUE,
                ValDate.create(LocalDate.of(2024, 7, 1)),
                ValDateTime.create(Instant.parse("2024-07-01T09:30:00.123456789Z")),
                ValDuration.create(Duration.parse("-PT26H30M0.001500001S")),
                ValDuration.create(Duration.ZERO),
                ValPeriod.create(Period.of(1, 2, 3)),
                ValIp.create(new byte[]{32, 1, 13, -72, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1}));
        for (final Val value : values) {
            final Val text = ValString.create(value.toString());
            final Val cast = switch (value.type()) {
                case LONG -> Casts.toLong(text);
                case DOUBLE -> Casts.toDouble(text);
                case FLOAT -> Casts.toFloat(text);
                case DECIMAL -> Casts.toDecimal(text);
                case BOOLEAN -> Casts.toBoolean(text);
                case DATE -> Casts.toDate(text, utc);
                case DATETIME -> Casts.toDateTime(text, utc, utc);
                case DURATION -> Casts.toDuration(text);
                case PERIOD -> Casts.toPeriod(text);
                case IP -> Casts.toIp(text);
                default -> throw new IllegalStateException(value.type().toString());
            };
            assertThat(cast).as(value.type() + " " + value).isEqualTo(value);
        }
    }

    // A constant that can't be cast is reported when the expression is parsed, other than null, rather than being
    // an error or a null in every row.
    @ParameterizedTest
    @CsvSource(quoteCharacter = '"', delimiter = '|', value = {
            "toLong('abc')|'abc' can't be read as a long",
            "toLong('5.7')|'5.7' can't be read as a long",
            "toLong('')|'' can't be read as a long",
            "toInteger(1e10)|'10000000000' doesn't fit an integer",
            "toLong(1e300)|doesn't fit a long",
            "toDecimal(1e300)|doesn't fit a decimal",
            "toBoolean('yes')|'yes' can't be read as a boolean",
            "toDecimal('a')|'a' can't be read as a decimal",
            "toIp('10.0.0.256')|'10.0.0.256' can't be read as an IP address",
            "toIp(5)|A long can't be cast to an IP address",
            "toDate('2024-07-01T09:00:00Z')|has a time, so isn't a date. Use toDateTime() for it",
            "toDate('soon')|'soon' can't be read as a date",
            "toDate(5)|A long can't be cast to a date",
            "toDate('')|'' can't be read as a date",
            "toDateTime(5)|A long is not a datetime",
            "toPeriod('1d2h')|is read by parseDuration()",
            "toDuration('P1M')|so is a period and not a duration",
            "toLong(1h)|A duration is not a number"})
    void constantsThatCantBeCast(final String expression, final String message) {
        assertThatThrownBy(() -> eval(expression, ValNull.INSTANCE))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining(message);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "toLong(null())",
            "toDate(null())",
            "toIp(null())"})
    void nullConstantIsNull(final String expression) throws ParseException {
        assertThat(eval(expression, ValNull.INSTANCE)).isEqualTo(ValNull.INSTANCE);
    }

    // The day of a datetime, or the midnight of a day, is in a time zone that is given.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "toDate(${field}, 'Asia/Tokyo')|datetime:2024-06-30T20:00:00Z|date 2024-07-01",
            "toDate(${field}, 'UTC')|datetime:2024-06-30T23:30:00Z|date 2024-06-30",
            "toDateTime(${field}, 'Asia/Tokyo')|date:2024-07-01|datetime 2024-06-30T15:00:00.000Z",
            "toDateTime(${field}, 'Asia/Tokyo')|string:2024-07-01T09:00:00|datetime 2024-07-01T00:00:00.000Z"})
    void zoneGiven(final String expression, final String field, final String expected) throws ParseException {
        assertThat(describe(eval(expression, field(field)))).isEqualTo(expected);
    }

    private static Val eval(final String expression, final Val field) throws ParseException {
        return DateFunctionTestUtil.eval(DateFunctionTestUtil.LONDON, expression, field);
    }

    // A field of a type, as `type:value`, or `null`.
    private static Val field(final String spec) {
        if (spec == null || spec.equals("null")) {
            return ValNull.INSTANCE;
        }
        final int colon = spec.indexOf(':');
        final String type = spec.substring(0, colon);
        final String value = spec.substring(colon + 1);
        return switch (type) {
            case "long" -> ValLong.create(Long.parseLong(value));
            case "integer" -> ValInteger.create(Integer.parseInt(value));
            case "double" -> ValDouble.create(Double.parseDouble(value));
            case "float" -> ValFloat.create(Float.parseFloat(value));
            case "decimal" -> ValDecimal.create(new BigDecimal(value));
            case "boolean" -> ValBoolean.create(Boolean.parseBoolean(value));
            case "string" -> ValString.create(value);
            case "date" -> ValDate.create(LocalDate.parse(value));
            case "datetime" -> ValDateTime.create(Instant.parse(value));
            case "duration" -> ValDuration.create(Duration.parse(value));
            case "period" -> ValPeriod.create(Period.parse(value));
            case "ip" -> ValIp.create(TextReader.readIp(value));
            case "error" -> ValErr.create(value);
            default -> throw new IllegalArgumentException(type);
        };
    }

    // The type and text of a value, `null` or `error` and its message.
    private static String describe(final Val val) {
        if (val.type().isNull()) {
            return "null";
        } else if (val instanceof final ValErr err) {
            return "error " + err.getMessage();
        }
        return val.type().getName() + " " + val;
    }
}
