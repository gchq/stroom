/*
 * Copyright 2025 Crown Copyright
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

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.stream.Stream;

public class TestFloorTime extends AbstractFunctionTest<FloorTime> {

    @Override
    Class<FloorTime> getFunctionType() {
        return FloorTime.class;
    }

    @Override
    Stream<TestCase> getTestCases() {
        final LocalDateTime input = LocalDateTime.of(2025, 4, 7, 10, 44, 30, 550_000_000);
        final long inputMillis = input.atZone(ZoneOffset.UTC).toInstant().toEpochMilli();
        final LocalDateTime rounded = LocalDateTime.of(2025, 4, 7, 10, 30, 0);
        final long expectedMillis = rounded.atZone(ZoneOffset.UTC).toInstant().toEpochMilli();

        final LocalDateTime inputWithZone = LocalDateTime.of(2025, 4, 7, 10, 44, 30, 550_000_000);
        final long inputMillisWithZone = inputWithZone.atZone(ZoneOffset.ofHours(2)).toInstant().toEpochMilli();
        final LocalDateTime roundedWithZone = LocalDateTime.of(2025, 4, 7, 10, 30, 0);
        final long expectedMillisWithZone = roundedWithZone.atZone(ZoneOffset.ofHours(2)).toInstant().toEpochMilli();

        final LocalDateTime hourlyInput = LocalDateTime.of(2025, 4, 7, 10, 29, 30);
        final long hourlyInputMillis = hourlyInput.atZone(ZoneOffset.UTC).toInstant().toEpochMilli();
        final LocalDateTime hourlyRounded = LocalDateTime.of(2025, 4, 7, 10, 0, 0);
        final long hourlyExpectedMillis = hourlyRounded.atZone(ZoneOffset.UTC).toInstant().toEpochMilli();

        final LocalDateTime dailyInput = LocalDateTime.of(2025, 4, 7, 11, 44, 30);
        final long dailyInputMillis = dailyInput.atZone(ZoneOffset.UTC).toInstant().toEpochMilli();
        final LocalDateTime dailyRounded = LocalDateTime.of(2025, 4, 7, 0, 0, 0);
        final long dailyExpectedMillis = dailyRounded.atZone(ZoneOffset.UTC).toInstant().toEpochMilli();

        final LocalDateTime secondsInput = LocalDateTime.of(2025, 4, 7, 10, 0, 14, 750_000_000);
        final long secondsInputMillis = secondsInput.atZone(ZoneOffset.UTC).toInstant().toEpochMilli();
        final LocalDateTime secondsRounded = LocalDateTime.of(2025, 4, 7, 10, 0, 0);
        final long secondsExpectedMillis = secondsRounded.atZone(ZoneOffset.UTC).toInstant().toEpochMilli();

        final LocalDateTime exactInput = LocalDateTime.of(2025, 4, 7, 10, 30, 0);
        final long exactInputMillis = exactInput.atZone(ZoneOffset.UTC).toInstant().toEpochMilli();
        final LocalDateTime exactRounded = LocalDateTime.of(2025, 4, 7, 10, 30, 0);
        final long exactExpectedMillis = exactRounded.atZone(ZoneOffset.UTC).toInstant().toEpochMilli();

        final LocalDateTime beforeInput = LocalDateTime.of(2025, 4, 7, 10, 29, 59, 999_000_000);
        final long beforeInputMillis = beforeInput.atZone(ZoneOffset.UTC).toInstant().toEpochMilli();
        final LocalDateTime beforeRounded = LocalDateTime.of(2025, 4, 7, 10, 0, 0);
        final long beforeExpectedMillis = beforeRounded.atZone(ZoneOffset.UTC).toInstant().toEpochMilli();

        final LocalDateTime crossDayInput = LocalDateTime.of(2025, 4, 7, 23, 55, 0);
        final long crossDayInputMillis = crossDayInput.atZone(ZoneOffset.UTC).toInstant().toEpochMilli();
        final LocalDateTime crossDayRounded = LocalDateTime.of(2025, 4, 7, 23, 45, 0);
        final long crossDayExpectedMillis = crossDayRounded.atZone(ZoneOffset.UTC).toInstant().toEpochMilli();

        return Stream.of(
                TestCase.of(
                        "Floor time with valid inputs",
                        ValDateTime.create(expectedMillis),
                        ValDateTime.create(inputMillis),
                        ValString.create("PT15M")       //duration
                ),
                TestCase.of(
                        "Floor time with invalid duration",
                        ValErr.create("Invalid duration format: INVALID"),
                        ValDateTime.create(inputMillis),
                        ValString.create("INVALID")
                ),
                TestCase.of(
                        "Floor to 15 minutes",
                        ValDateTime.create(expectedMillisWithZone),
                        ValDateTime.create(inputMillisWithZone),
                        ValString.create("PT15M")
                ),
                TestCase.of(
                        "Floor to hourly",
                        ValDateTime.create(hourlyExpectedMillis),
                        ValDateTime.create(hourlyInputMillis),
                        ValString.create("PT1H")
                ),
                TestCase.of(
                        "Floor to daily",
                        ValDateTime.create(dailyExpectedMillis),
                        ValDateTime.create(dailyInputMillis),
                        ValString.create("P1D")
                ),
                TestCase.of(
                        "Floor to 15 seconds",
                        ValDateTime.create(secondsExpectedMillis),
                        ValDateTime.create(secondsInputMillis),
                        ValString.create("PT15S")
                ),
                TestCase.of(
                        "Null input value",
                        ValNull.INSTANCE,
                        ValNull.INSTANCE,
                        ValString.create("PT15M")
                ),
                TestCase.of(
                        "Exactly on boundary",
                        ValDateTime.create(exactExpectedMillis),
                        ValDateTime.create(exactInputMillis),
                        ValString.create("PT30M")
                ),
                TestCase.of(
                        "Just before boundary",
                        ValDateTime.create(beforeExpectedMillis),
                        ValDateTime.create(beforeInputMillis),
                        ValString.create("PT30M")
                ),
                TestCase.of(
                        "Cross day boundary",
                        ValDateTime.create(crossDayExpectedMillis),
                        ValDateTime.create(crossDayInputMillis),
                        ValString.create("PT15M")
                ),
                TestCase.of(
                        "Before 1970 mid bucket",
                        ValDateTime.create(utcMillis(LocalDateTime.of(1969, 12, 31, 23, 50, 0))),
                        ValDateTime.create(utcMillis(LocalDateTime.of(1969, 12, 31, 23, 52, 30))),
                        ValString.create("PT5M")
                ),
                TestCase.of(
                        "Before 1970 one milli before the epoch",
                        ValDateTime.create(utcMillis(LocalDateTime.of(1969, 12, 31, 23, 0, 0))),
                        ValDateTime.create(utcMillis(LocalDateTime.of(1969, 12, 31, 23, 59, 59, 999_000_000))),
                        ValString.create("PT1H")
                ),
                TestCase.of(
                        "Before 1970 exactly on boundary",
                        ValDateTime.create(utcMillis(LocalDateTime.of(1950, 6, 15, 8, 45, 0))),
                        ValDateTime.create(utcMillis(LocalDateTime.of(1950, 6, 15, 8, 45, 0))),
                        ValString.create("PT15M")
                ),
                TestCase.of(
                        "Before 1970 to daily",
                        ValDateTime.create(utcMillis(LocalDateTime.of(1965, 3, 10, 0, 0, 0))),
                        ValDateTime.create(utcMillis(LocalDateTime.of(1965, 3, 10, 14, 20, 0))),
                        ValString.create("P1D")
                )
        );
    }

    private static long utcMillis(final LocalDateTime localDateTime) {
        return localDateTime.toInstant(ZoneOffset.UTC).toEpochMilli();
    }
}
