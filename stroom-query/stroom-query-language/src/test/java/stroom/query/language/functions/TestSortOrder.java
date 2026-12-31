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

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestSortOrder {

    private static final SortOrder CASE_SENSITIVE = SortOrder.of(() -> ZoneOffset.UTC, true);
    private static final SortOrder IGNORING_CASE = SortOrder.of(() -> ZoneOffset.UTC, false);

    // A column of any is in order of kind, with nulls first and errors last, by their messages.
    @Test
    void kindsAreInOrder() {
        assertSorted(CASE_SENSITIVE, Arrays.asList(
                null,
                ValBoolean.create(false),
                ValBoolean.create(true),
                ValLong.create(5),
                ValDate.create(LocalDate.of(2024, 7, 1)),
                ValDuration.create(1_000L),
                ValPeriod.create(0, 1, 0),
                ValIp.create(new byte[]{10, 0, 0, 1}),
                ValString.create("a"),
                ValList.create(Type.LONG, List.of(ValLong.create(1))),
                ValJson.parse("{\"a\":1}"),
                ValErr.create("a"),
                ValErr.create("b")));
    }

    // Text is by its code points, so 'Z' is before 'a', unless case is ignored, by Unicode's simple folding.
    @Test
    void textIsByCodePoints() {
        assertSorted(CASE_SENSITIVE, List.of(
                ValString.create("10"),
                ValString.create("9"),
                ValString.create("Z"),
                ValString.create("a"),
                ValString.create("é")));
        assertSorted(IGNORING_CASE, List.of(
                ValString.create("a"),
                ValString.create("B"),
                ValString.create("c"),
                ValString.create("Σ")));
        assertThat(IGNORING_CASE.compare(ValString.create("ς"), ValString.create("Σ"))).isZero();
        assertThat(IGNORING_CASE.compare(ValString.create("STRASSE"), ValString.create("strasse"))).isZero();
    }

    // A date is at its midnight in the time zone of the query, and in UTC where that can't be used.
    @Test
    void datesAreAtMidnightInTheZone() {
        final SortOrder sydney = SortOrder.of(() -> ZoneId.of("Australia/Sydney"), true);
        final Val date = ValDate.create(LocalDate.of(2024, 7, 1));
        final Val evening = ValDateTime.create(Instant.parse("2024-06-30T20:00:00Z"));
        assertThat(sydney.compare(date, evening)).isNegative();
        assertThat(CASE_SENSITIVE.compare(date, evening)).isPositive();
        final SortOrder broken = SortOrder.of(() -> {
            throw new java.time.DateTimeException("No zone");
        }, true);
        assertThat(broken.compare(date, evening)).isPositive();
    }

    // Lists are by their values, nulls first among them, and a list that starts another is first.
    @Test
    void listsAreByTheirValues() {
        assertSorted(CASE_SENSITIVE, List.of(
                ValList.create(Type.LONG, List.of()),
                ValList.ofAny(Arrays.asList(ValNull.INSTANCE, ValLong.create(9))),
                ValList.create(Type.LONG, List.of(ValLong.create(1))),
                ValList.create(Type.LONG, List.of(ValLong.create(1), ValLong.create(2))),
                ValList.ofAny(List.of(ValLong.create(1), ValString.create("a")))));
    }

    /// A duration and a period are two kinds, so every period is after every duration, even `-P1M` and `P1D`, and
    /// periods are by months and then days, never by an estimated length.
    @Test
    void everyPeriodIsAfterEveryDuration() {
        assertSorted(CASE_SENSITIVE, List.of(
                ValDuration.create(Duration.ofHours(23)),
                ValDuration.create(Duration.ofHours(24)),
                ValDuration.create(Duration.ofHours(25)),
                ValDuration.create(Duration.ofDays(8)),
                ValDuration.create(Duration.ofSeconds(Long.MAX_VALUE, 999_999_999L)),
                ValPeriod.create(0, -1, 0),
                ValPeriod.create(0, 0, 1),
                ValPeriod.create(0, 0, 7),
                ValPeriod.create(0, 0, 40),
                ValPeriod.create(0, 1, 0),
                ValPeriod.create(0, 1, 1),
                ValPeriod.create(0, 2, 0)));
        assertThat(CASE_SENSITIVE.compare(ValPeriod.create(0, 0, 1), ValDuration.create(Duration.ofHours(24))))
                .isPositive();
        assertThat(CASE_SENSITIVE.compare(ValDuration.create(Duration.ofDays(1)),
                ValDuration.create(Duration.ofHours(24)))).isZero();
        assertThat(CASE_SENSITIVE.compare(ValPeriod.create(1, 0, 0), ValPeriod.create(0, 12, 0))).isZero();
    }

    @Test
    void nullsAreEqual() {
        assertThat(CASE_SENSITIVE.compare(null, ValNull.INSTANCE)).isZero();
        assertThat(CASE_SENSITIVE.compare(ValNull.INSTANCE, ValLong.create(1))).isNegative();
    }

    private static void assertSorted(final SortOrder order, final List<Val> expected) {
        final List<Val> values = new ArrayList<>(expected.reversed());
        values.sort(order);
        assertThat(values).isEqualTo(expected);
    }
}
