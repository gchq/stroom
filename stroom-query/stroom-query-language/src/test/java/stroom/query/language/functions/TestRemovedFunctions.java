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
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class TestRemovedFunctions {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "ago|now() - 1h",
            "day|startOfDay()",
            "week|startOfWeek()",
            "month|startOfMonth()",
            "year|startOfYear()",
            "hour|startOfHour()",
            "minute|floor(now(), 1m)",
            "second|floor(now(), 1s)",
            "startOfMinute|floor(x, 1m)",
            "startOfSecond|floor(x, 1s)",
            "endOfDay|startOfDay(date(x) + P1D)",
            "endOfMonth|startOfMonth() + P1M",
            "datetime_add|addPeriod(x, period[, zone])",
            "dateAdd|addPeriod(x, period[, zone])",
            "subtractPeriod|addPeriod(now(), -P1M, 'UTC')",
            "floorDay|floor(x, P1D)",
            "ceilingWeek|ceiling(x, P1W)",
            "roundMonth|round(x, P1M)",
            "floorYear|floor(x, P1Y)",
            "floorHour|startOfHour(x)",
            "ceilingHour|ceilingClock(x, 1h)",
            "roundHour|round(x, 1h)",
            "floorMinute|floor(x, 1m)",
            "ceilingSecond|ceiling(x, 1s)",
            "floorTime|floor(x, size)",
            "ceilingTime|ceiling(x, size)",
            "roundTime|round(x, size)",
            "roundClock|floorClock(x, size)",
            "bin|A date, a datetime or a duration is put in buckets by floor(x, size)",
            "makeDate|date(y, m, d)"})
    void aNameThatWasAFunctionSaysWhatToWrite(final String name, final String advice) {
        assertThat(RemovedFunctions.hint(name))
                .startsWith("'" + name + "' is not a function. ")
                .contains(advice);
    }

    // The 21 functions that rounded to a unit are all in the table.
    @Test
    void everyFunctionThatRoundedToAUnitIsListed() {
        for (final String mode : new String[]{"floor", "ceiling", "round"}) {
            for (final String unit : new String[]{"Second", "Minute", "Hour", "Day", "Week", "Month", "Year"}) {
                assertThat(RemovedFunctions.hint(mode + unit)).as(mode + unit).isNotNull();
            }
        }
    }

    // A name is found in any case, as the name of a function is, and is shown as it was spelled.
    @Test
    void aNameIsFoundInAnyCase() {
        assertThat(RemovedFunctions.hint("FLOORDAY")).isEqualTo(RemovedFunctions.hint("floorDay"));
        assertThat(RemovedFunctions.hint("floorday")).startsWith("'floorDay' is not a function");
    }

    @ParameterizedTest
    @ValueSource(strings = {"floor", "startOfDay", "today", "addPeriod", "floorClock", "now", "nothing", ""})
    void aNameThatIsAFunctionOrNeverWasHasNoHint(final String name) {
        assertThat(RemovedFunctions.hint(name)).isNull();
    }

    // No name in the table is a function, as a function is found first and its hint would never be shown.
    @ParameterizedTest
    @ValueSource(strings = {"ago", "day", "week", "month", "year", "hour", "minute", "second", "floorDay",
            "floorTime", "roundClock", "startOfMinute", "endOfDay", "datetime_add", "dateAdd", "subtractPeriod"})
    void noNameInTheTableIsAFunction(final String name) {
        assertThat(FunctionFactory.create(ExpressionContext.builder().build(), name)).isNull();
    }
}
