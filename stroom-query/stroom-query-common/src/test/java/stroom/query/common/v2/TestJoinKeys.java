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

package stroom.query.common.v2;

import stroom.query.api.JoinKey;
import stroom.query.api.datasource.FieldType;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValBoolean;
import stroom.query.language.functions.ValDate;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValDecimal;
import stroom.query.language.functions.ValDouble;
import stroom.query.language.functions.ValDuration;
import stroom.query.language.functions.ValErr;
import stroom.query.language.functions.ValFloat;
import stroom.query.language.functions.ValInteger;
import stroom.query.language.functions.ValList;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValPeriod;
import stroom.query.language.functions.ValString;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestJoinKeys {

    @Test
    void keyIsTheValueOfEachExpression() {
        final FieldIndex fieldIndex = new FieldIndex();
        final JoinKeys keys = compile(List.of("lowerCase(${UserId})", "${Host}"), fieldIndex);

        assertThat(fieldIndex.getFields()).containsExactly("UserId", "Host");
        assertThat(keys.getKey(JoinTestHelper.row("JBloggs", "h1")))
                .isEqualTo(keys.getKey(JoinTestHelper.row("jbloggs", "h1")))
                .isNotEqualTo(keys.getKey(JoinTestHelper.row("jbloggs", "h2")));
    }

    @Test
    void nullOrErrorValueGivesNoKey() {
        final JoinKeys keys = compile(List.of("${UserId}", "${Host}"), new FieldIndex());

        assertThat(keys.getKey(JoinTestHelper.row("a", null))).isNull();
        assertThat(keys.getKey(new Val[]{ValString.create("a"), ValErr.create("bad")})).isNull();
        assertThat(keys.getKey(new Val[]{ValString.create("a")})).isNull();
        assertThat(keys.getKey(JoinTestHelper.row("a", "b"))).isNotNull();
    }

    @Test
    void blankTextIsAValue() {
        final JoinKeys keys = compile(List.of("${UserId}", "${Host}"), new FieldIndex());

        assertThat(keys.getKey(JoinTestHelper.row("a", "")))
                .isNotNull()
                .isEqualTo(keys.getKey(JoinTestHelper.row("a", "")))
                .isNotEqualTo(keys.getKey(JoinTestHelper.row("a", "  ")));
    }

    @Test
    void differentValuesNeverMakeTheSameKey() {
        final JoinKeys keys = compile(List.of("${A}", "${B}"), new FieldIndex());

        assertThat(keys.getKey(JoinTestHelper.row("a:1", "b")))
                .isNotEqualTo(keys.getKey(JoinTestHelper.row("a", "1:b")));
    }

    @Test
    void numberDoesNotMatchItsText() {
        final JoinKeys keys = compile(List.of("${Id}"), new FieldIndex());

        assertThat(keys.getKey(new Val[]{ValLong.create(42)}))
                .isNotEqualTo(keys.getKey(JoinTestHelper.row("42")));
    }

    @Test
    void valuesMatchAsGroupingSays() {
        final JoinKeys keys = compile(List.of("${Id}"), new FieldIndex());

        assertThat(keys.getKey(new Val[]{ValDecimal.create(new BigDecimal("5.50"))}))
                .isEqualTo(keys.getKey(new Val[]{ValDouble.create(5.5)}));
        assertThat(keys.getKey(new Val[]{ValDecimal.create(new BigDecimal("5.00"))}))
                .isEqualTo(keys.getKey(new Val[]{ValLong.create(5)}));
        // A double that no decimal equals matches no decimal.
        assertThat(keys.getKey(new Val[]{ValDouble.create(0.1)}))
                .isNotEqualTo(keys.getKey(new Val[]{ValDecimal.create(new BigDecimal("0.1"))}));
        // A date is never a datetime, as which instant it is depends on the time zone.
        assertThat(keys.getKey(new Val[]{ValDate.create(LocalDate.of(2026, 1, 2))}))
                .isNotEqualTo(keys.getKey(new Val[]{ValDateTime.create(Instant.parse("2026-01-02T00:00:00Z"))}));
        assertThat(keys.getKey(new Val[]{ValBoolean.create(true)}))
                .isNotEqualTo(keys.getKey(JoinTestHelper.row("true")));
        assertThat(keys.getKey(list(ValLong.create(1), ValString.create("a"))))
                .isEqualTo(keys.getKey(list(ValDouble.create(1.0), ValString.create("a"))))
                .isNotEqualTo(keys.getKey(list(ValString.create("1"), ValString.create("a"))));
    }

    @Test
    void kindsOfAKeyAreNamed() {
        final JoinKeys keys = compile(List.of("${A}", "${B}", "${C}"), new FieldIndex());
        final String key = keys.getKey(new Val[]{
                ValDouble.create(0.1), ValString.create("x:1"), list(ValLong.create(1))[0]});

        assertThat(JoinKeys.kindsOf(key)).isEqualTo("nsl");
        assertThat(JoinKeys.describeKinds("nsl")).isEqualTo("a number, text and a list");
        assertThat(JoinKeys.describeKinds("t")).isEqualTo("a datetime");
        assertThat(JoinKeys.kindsOf("a")).isNull();
        assertThat(JoinKeys.kindsOf("s5:ab")).isNull();
    }

    @Test
    void keysOfDifferentKindsAreRefused() {
        final FieldIndex left = new FieldIndex();
        left.setFieldType("Id", FieldType.LONG);
        left.setFieldType("Name", FieldType.TEXT);
        left.setFieldType("Day", FieldType.DAY);
        final FieldIndex right = new FieldIndex();
        right.setFieldType("b.Id", FieldType.DOUBLE);
        right.setFieldType("b.Code", FieldType.TEXT);

        // Numbers of any type are of one kind, and a key whose type isn't known is checked as the query runs.
        JoinKeys.checkKinds(compile(List.of("${Id}", "${Name}"), left),
                compile(List.of("${b.Id}", "${b.Unknown}"), right),
                List.of(new JoinKey("${Id}", "${b.Id}"), new JoinKey("${Name}", "${b.Unknown}")));
        assertThatThrownBy(() -> JoinKeys.checkKinds(compile(List.of("${Id}"), left),
                compile(List.of("${b.Code}"), right),
                List.of(new JoinKey("${Id}", "${b.Code}"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("The keys of a join must be of one kind, but are a long and a string, which never match. "
                            + "Cast one, as in toString(x) or toLong(x): Id = b.Code");
        assertThatThrownBy(() -> JoinKeys.checkKinds(compile(List.of("${Day}"), left),
                compile(List.of("toDateTime(${b.Code})"), right),
                List.of(new JoinKey("${Day}", "toDateTime(${b.Code})"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("The keys of a join must be of one kind, but are a date and a datetime, which never "
                            + "match. Take the date of the datetime, as in date(x), or the start of the day of the "
                            + "date, as in startOfDay(x): Day = toDateTime(b.Code)");
    }

    // A period is never a duration, so a key that is one is never joined with a key that is the other, and where the
    // types aren't known until the query runs a day of the calendar never matches 24 hours.
    @Test
    void periodIsNeverJoinedWithADuration() {
        final FieldIndex left = new FieldIndex();
        left.setFieldType("Elapsed", FieldType.DURATION);
        final FieldIndex right = new FieldIndex();
        assertThatThrownBy(() -> JoinKeys.checkKinds(compile(List.of("${Elapsed}"), left),
                compile(List.of("P1D"), right),
                List.of(new JoinKey("${Elapsed}", "P1D"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("The keys of a join must be of one kind, but are a duration and a period, which never "
                            + "match. A period has no fixed length: Elapsed = P1D");
        JoinKeys.checkKinds(compile(List.of("${Elapsed}"), left), compile(List.of("24h"), right),
                List.of(new JoinKey("${Elapsed}", "24h")));

        final JoinKeys keys = compile(List.of("${Id}"), new FieldIndex());
        assertThat(keys.getKey(new Val[]{ValPeriod.create(0, 0, 1)}))
                .isNotEqualTo(keys.getKey(new Val[]{ValDuration.create(Duration.ofHours(24))}));
        assertThat(keys.getKey(new Val[]{ValDuration.create(Duration.ofDays(1))}))
                .isEqualTo(keys.getKey(new Val[]{ValDuration.create(Duration.ofHours(24))}));
        assertThat(keys.getKey(new Val[]{ValPeriod.create(0, 0, 14)}))
                .isEqualTo(keys.getKey(new Val[]{ValPeriod.create(Period.ofWeeks(2))}));
    }

    @Test
    void equalNumbersOfDifferentTypesMatch() {
        final JoinKeys keys = compile(List.of("${Id}"), new FieldIndex());

        assertThat(keys.getKey(new Val[]{ValDouble.create(5.0)}))
                .isEqualTo(keys.getKey(new Val[]{ValLong.create(5)}))
                .isEqualTo(keys.getKey(new Val[]{ValFloat.create(5.0F)}))
                .isEqualTo(keys.getKey(new Val[]{ValInteger.create(5)}));
        assertThat(keys.getKey(new Val[]{ValDouble.create(5.5)}))
                .isNotEqualTo(keys.getKey(new Val[]{ValLong.create(5)}));
    }

    @Test
    void aggregateIsRefused() {
        assertThatThrownBy(() -> compile(List.of("count()"), new FieldIndex()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("aggregate");
    }

    // A row of one value, a list of the values.
    private static Val[] list(final Val... values) {
        return new Val[]{ValList.ofAny(List.of(values))};
    }

    private static JoinKeys compile(final List<String> expressions, final FieldIndex fieldIndex) {
        return JoinKeys.compile(new ExpressionContext(), expressions, fieldIndex, Map.of());
    }
}
