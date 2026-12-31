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

import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionCondition;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValString;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestConditionEvaluator {

    @Test
    void fieldsAreGivenInTheOrderThatTheConditionUsesThem() {
        final ConditionEvaluator evaluator = evaluator("b > 1 and lowerCase(a) = 'x'");

        assertThat(evaluator.getFields()).containsExactly("b", "a");
        assertThat(evaluator.test(new Val[]{ValLong.create(2), ValString.create("X")})).isTrue();
        assertThat(evaluator.test(new Val[]{ValLong.create(1), ValString.create("X")})).isFalse();
    }

    @Test
    void onlyTrueMatches() {
        // Null.
        assertThat(evaluator("lowerCase(a) = 'x'").test(new Val[]{ValNull.INSTANCE})).isFalse();
        // An error, as text that can't be a long.
        assertThat(evaluator("toLong(a) > 1").test(new Val[]{ValString.create("x")})).isFalse();
        // A value that isn't a boolean.
        assertThat(evaluator("a").test(new Val[]{ValString.create("true")})).isFalse();
    }

    @Test
    void parameterThatTheSearchDidNotGiveIsNull() {
        final ConditionEvaluator evaluator = evaluator("isNull(param('none')) and isNull(currentUser())");

        assertThat(evaluator.getFields()).isEmpty();
        assertThat(evaluator.test(new Val[0])).isTrue();
    }

    @Test
    void conditionThatCanNotBeReadIsRefused() {
        assertThatThrownBy(() -> evaluator("a = = 1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("The condition 'a = = 1' can't be read");
        assertThatThrownBy(() -> evaluator(" "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("has nothing written in it");
    }

    @Test
    void conditionWithAnAggregateIsRefused() {
        assertThatThrownBy(() -> evaluator("count() > 1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("so it can't have an aggregate");
    }

    @Test
    void oneEvaluatorWorksOutManyRows() {
        final ConditionEvaluator evaluator = evaluator("a + 1 > 2");

        assertThat(List.of(1L, 2L, 3L).stream().map(a -> evaluator.test(new Val[]{ValLong.create(a)})))
                .containsExactly(false, true, true);
    }

    private static ConditionEvaluator evaluator(final String expression) {
        return ConditionEvaluator.create(
                ExpressionCondition.builder().expression(expression).build(),
                DateTimeSettings.builder().build());
    }
}
