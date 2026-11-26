/*
 * Copyright 2024 Crown Copyright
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

import stroom.test.common.TestUtil;
import stroom.util.date.DateUtil;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestValDateTime {

    // 9999-12-31T23:59:59.999Z
    private static final long MAX_MS = 253_402_300_799_999L;

    @TestFactory
    Stream<DynamicTest> testInteger() {
        return TestUtil.buildDynamicTestStream()
                .withInputType(ValDateTime.class)
                .withOutputType(Integer.class)
                .withSingleArgTestFunction(ValDateTime::toInteger)
                .withSimpleEqualityAssertion()
                .addCase(ValDateTime.create(0L), 0)
                .addCase(ValDateTime.create(1L), 1)
                .addCase(ValDateTime.create(Integer.MAX_VALUE), Integer.MAX_VALUE)
                .build();
    }

    @TestFactory
    Stream<DynamicTest> testLong() {
        return TestUtil.buildDynamicTestStream()
                .withInputType(ValDateTime.class)
                .withOutputType(Long.class)
                .withSingleArgTestFunction(ValDateTime::toLong)
                .withSimpleEqualityAssertion()
                .addCase(ValDateTime.create(0L), 0L)
                .addCase(ValDateTime.create(1L), 1L)
                .addCase(ValDateTime.create(MAX_MS), MAX_MS)
                .build();
    }

    @TestFactory
    Stream<DynamicTest> testFloat() {
        return TestUtil.buildDynamicTestStream()
                .withInputType(ValDateTime.class)
                .withOutputType(Float.class)
                .withSingleArgTestFunction(ValDateTime::toFloat)
                .withSimpleEqualityAssertion()
                .addCase(ValDateTime.create(0L), 0f)
                .addCase(ValDateTime.create(1L), 1f)
                .addCase(ValDateTime.create(MAX_MS), (float) MAX_MS)
                .build();
    }

    @TestFactory
    Stream<DynamicTest> testBoolean() {
        return TestUtil.buildDynamicTestStream()
                .withInputType(ValDateTime.class)
                .withOutputType(Boolean.class)
                .withSingleArgTestFunction(ValDateTime::toBoolean)
                .withSimpleEqualityAssertion()
                .addCase(ValDateTime.create(0L), false)
                .addCase(ValDateTime.create(1L), true)
                .addCase(ValDateTime.create(MAX_MS), true)
                .build();
    }

    // 3 digits of a second, or 6 or 9 if it needs them.
    @TestFactory
    Stream<DynamicTest> testString() {
        return TestUtil.buildDynamicTestStream()
                .withInputType(ValDateTime.class)
                .withOutputType(String.class)
                .withSingleArgTestFunction(ValDateTime::toString)
                .withSimpleEqualityAssertion()
                .addCase(ValDateTime.create(0L), DateUtil.createNormalDateTimeString(0L))
                .addCase(instant("2024-07-01T09:30:00Z"), "2024-07-01T09:30:00.000Z")
                .addCase(instant("2024-07-01T09:30:00.180Z"), "2024-07-01T09:30:00.180Z")
                .addCase(instant("2024-07-01T09:30:00.180173Z"), "2024-07-01T09:30:00.180173Z")
                .addCase(instant("2024-07-01T09:30:00.180173197Z"), "2024-07-01T09:30:00.180173197Z")
                .addCase(instant("2024-07-01T09:30:00.000000001Z"), "2024-07-01T09:30:00.000000001Z")
                .addCase(instant("0001-01-01T00:00:00Z"), "0001-01-01T00:00:00.000Z")
                .addCase(instant("9999-12-31T23:59:59.999999999Z"), "9999-12-31T23:59:59.999999999Z")
                .build();
    }

    // The milliseconds are those it is in, so a nanosecond before 1970 is in the millisecond before it.
    @Test
    void nanoseconds() {
        final ValDateTime before1970 = instant("1969-12-31T23:59:59.999999999Z");
        assertThat(before1970.getEpochMs()).isEqualTo(-1L);
        assertThat(before1970.getNanoOfMilli()).isEqualTo(999_999);
        assertThat(before1970.toLong()).isEqualTo(-1L);
        assertThat(before1970.toInstant()).isEqualTo(Instant.parse("1969-12-31T23:59:59.999999999Z"));
        assertThat(instant("2024-07-01T09:30:00.000000001Z").toLong())
                .isEqualTo(Instant.parse("2024-07-01T09:30:00Z").toEpochMilli());
        assertThat(ValDateTime.create("2024-07-01T10:30:00.000000001+01:00"))
                .isEqualTo(instant("2024-07-01T09:30:00.000000001Z"));
    }

    @Test
    void equalOnlyToTheNanosecond() {
        final ValDateTime value = instant("2024-07-01T09:30:00.000000001Z");
        assertThat(value).isEqualTo(instant("2024-07-01T09:30:00.000000001Z"))
                .hasSameHashCodeAs(instant("2024-07-01T09:30:00.000000001Z"))
                .isNotEqualTo(instant("2024-07-01T09:30:00Z"));
        assertThat(instant("2024-07-01T09:30:00Z")).isEqualTo(ValDateTime.create(value.toLong()));
    }

    @Test
    void sortsToTheNanosecond() {
        final List<Val> values = new ArrayList<>(List.of(
                instant("2024-07-01T09:30:00.000000002Z"),
                instant("1969-12-31T23:59:59.999999999Z"),
                instant("2024-07-01T09:30:00Z"),
                instant("2024-07-01T09:30:00.000000001Z"),
                instant("1969-12-31T23:59:59.999Z")));
        values.sort(values.getFirst().getDefaultComparator(false));
        assertThat(values).containsExactly(
                instant("1969-12-31T23:59:59.999Z"),
                instant("1969-12-31T23:59:59.999999999Z"),
                instant("2024-07-01T09:30:00Z"),
                instant("2024-07-01T09:30:00.000000001Z"),
                instant("2024-07-01T09:30:00.000000002Z"));
        values.sort(ValComparators.getSortComparator(Type.DATETIME).orElseThrow().reversed());
        assertThat(values.getFirst()).isEqualTo(instant("2024-07-01T09:30:00.000000002Z"));
    }

    @Test
    void yearsOneTo9999() {
        assertThat(ValDateTime.create(MAX_MS).toInstant()).isEqualTo(Instant.parse("9999-12-31T23:59:59.999Z"));
        assertThatThrownBy(() -> ValDateTime.create(MAX_MS + 1L))
                .isInstanceOf(ArithmeticException.class)
                .hasMessage("The datetime +10000-01-01T00:00:00Z is not in the years 1 to 9999");
        assertThatThrownBy(() -> ValDateTime.create(Instant.parse("0000-12-31T23:59:59.999999999Z")))
                .isInstanceOf(ArithmeticException.class)
                .hasMessage("The datetime 0000-12-31T23:59:59.999999999Z is not in the years 1 to 9999");
    }

    // What was stored before the range was set is read as an error for that value.
    @Test
    void storedValuesOutsideTheRange() {
        assertThat(ValDateTime.ofStored(MAX_MS)).isEqualTo(ValDateTime.create(MAX_MS));
        assertThat(ValDateTime.ofStored(Long.MAX_VALUE)).isInstanceOf(ValErr.class)
                .hasToString("ERR: The datetime +292278994-08-17T07:12:55.807Z is not in the years 1 to 9999");
        assertThat(ValDateTime.ofStored(Instant.parse("2024-07-01T10:00:00.000000001Z")))
                .isEqualTo(instant("2024-07-01T10:00:00.000000001Z"));
        assertThat(ValDateTime.ofStored(Instant.parse("+10000-01-01T00:00:00Z"))).isInstanceOf(ValErr.class);
    }

    // One with a part of a millisecond was made since the range was set, so is checked however it is read.
    @Test
    void nanosecondsOutsideTheRange() {
        final long year11476 = 300_000_000_000_000L;
        assertThat(ValDateTime.ofStored(year11476, 5)).isInstanceOf(ValErr.class);
        assertThat(ValDateTime.ofStored(year11476)).isInstanceOf(ValErr.class);
        assertThatThrownBy(() -> JsonUtil.readValue(
                "{\"type\": \"date\", \"epochMs\": " + year11476 + ", \"nanoOfMilli\": 5}", Val.class))
                .hasMessageContaining("is not in the years 1 to 9999");
        // One of milliseconds is read as it was sent.
        assertThat(JsonUtil.readValue("{\"type\": \"date\", \"epochMs\": " + year11476 + "}", Val.class))
                .isInstanceOf(ValDateTime.class);
    }

    // A value of milliseconds has the JSON it always had, and one with nanoseconds adds them.
    @Test
    void json() {
        final ValDateTime millis = instant("2024-07-01T09:30:00.180Z");
        final String millisJson = JsonUtil.writeValueAsString(millis);
        assertThat(millisJson).doesNotContain("nanoOfMilli")
                .containsPattern("\"epochMs\"\\s*:\\s*1719826200180");
        assertThat(JsonUtil.readValue(millisJson, Val.class)).isEqualTo(millis);

        final ValDateTime nanos = instant("2024-07-01T09:30:00.180173197Z");
        final String nanosJson = JsonUtil.writeValueAsString(nanos);
        assertThat(nanosJson).containsPattern("\"nanoOfMilli\"\\s*:\\s*173197");
        assertThat(JsonUtil.readValue(nanosJson, Val.class)).isEqualTo(nanos);
    }

    private static ValDateTime instant(final String text) {
        return ValDateTime.create(Instant.parse(text));
    }
}
