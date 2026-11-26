/*
 * Copyright 2021 Crown Copyright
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

import stroom.query.api.DateTimeSettings;
import stroom.query.api.UserTimeZone;

import org.junit.jupiter.api.Test;

import java.text.ParseException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class TestCeilingHour extends AbstractFunctionTest<CeilingHour> {

    @Override
    Class<CeilingHour> getFunctionType() {
        return CeilingHour.class;
    }

    @Override
    Stream<TestCase> getTestCases() {
        final Instant time = LocalDateTime.of(2021, 1, 20, 6, 30, 55)
                .toInstant(ZoneOffset.UTC);

        final Instant truncated = time.truncatedTo(ChronoUnit.HOURS)
                .plus(1, ChronoUnit.HOURS);

        final ZoneId newYorkZone = ZoneId.of("America/New_York");
        final Instant timeNY = LocalDateTime.of(2025, 4, 7, 1, 30, 30)
                .atZone(newYorkZone)
                .toInstant();
        final Instant truncatedNY = LocalDateTime.of(2025, 4, 7, 2, 0, 0)
                .atZone(newYorkZone)
                .toInstant();

        final ZoneId tokyoZone = ZoneId.of("Asia/Tokyo");
        final Instant timeTokyo = LocalDateTime.of(2025, 4, 7, 10, 30, 30)
                .atZone(tokyoZone)
                .toInstant();
        final Instant truncatedTokyo = LocalDateTime.of(2025, 4, 7, 11, 0, 0)
                .atZone(tokyoZone)
                .toInstant();

        return Stream.of(
                TestCase.of(
                        "long date",
                        ValDateTime.create(truncated.toEpochMilli()),
                        ValLong.create(time.toEpochMilli())),
                TestCase.of(
                        "string date",
                        ValDateTime.create(truncated.toEpochMilli()),
                        ValString.create(DateUtil.createNormalDateTimeString(time.toEpochMilli()))),
                TestCase.of(
                        "long date New York",
                        ValDateTime.create(truncatedNY.toEpochMilli()),
                        ValLong.create(timeNY.toEpochMilli())),

                TestCase.of(
                        "long date Tokyo",
                        ValDateTime.create(truncatedTokyo.toEpochMilli()),
                        ValLong.create(timeTokyo.toEpochMilli()))
        );
    }

    @Test
    void clocksThatChangeByHalfAnHour() throws ParseException {
        // On 7 April 2024 the clocks on Lord Howe Island went from 02:00 back to 01:30. This is 01:45 the second time.
        final ExpressionContext lordHowe = ExpressionContext.builder()
                .dateTimeSettings(DateTimeSettings.builder()
                        .timeZone(UserTimeZone.fromId("Australia/Lord_Howe"))
                        .build())
                .build();
        final Val time = ValDateTime.create(Instant.parse("2024-04-06T15:15:00Z").toEpochMilli());
        final Val one = ValDateTime.create(Instant.parse("2024-04-06T14:00:00Z").toEpochMilli());
        final Val two = ValDateTime.create(Instant.parse("2024-04-06T15:30:00Z").toEpochMilli());

        assertThat(DateFunctionTestUtil.eval(lordHowe, "floorHour(${field})", time)).isEqualTo(one);
        assertThat(DateFunctionTestUtil.eval(lordHowe, "ceilingHour(${field})", time)).isEqualTo(two);
        assertThat(DateFunctionTestUtil.eval(lordHowe, "roundHour(${field})", time)).isEqualTo(two);
    }
}
