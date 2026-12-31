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

import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.datasource.QueryField;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestConditionFields {

    @Test
    void fieldsOfAConditionAreThoseItUses() {
        assertThat(ConditionFields.fieldsOf("lowerCase(UserId) = ${Event Time}"))
                .containsExactly("UserId", "Event Time");
    }

    @Test
    void conditionThatNamesItsFieldsPasses() {
        ConditionFields.check(operator(condition("lowerCase(UserId) = 'a'", List.of("UserId"))));
    }

    @Test
    void conditionThatDoesNotNameAFieldItUsesIsRefused() {
        assertThatThrownBy(() -> ConditionFields.check(operator(condition("Secret = 'x'", List.of()))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("uses the fields [Secret] but names []");
    }

    @Test
    void conditionThatCanNotBeReadIsRefused() {
        assertThatThrownBy(() -> ConditionFields.check(operator(condition("a = = b", List.of("a")))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("can't be read");
    }

    @Test
    void validatorRefusesAConditionWithAnUnknownOrUnnamedField() {
        final ExpressionValidator validator = new ExpressionValidator(List.of(QueryField.createText("UserId")));

        validator.validate(operator(condition("UserId = 'a'", List.of("UserId"))));
        assertThatThrownBy(() -> validator.validate(operator(condition("Other = 'a'", List.of("Other")))))
                .hasMessageContaining("unknown field 'Other'");
        assertThatThrownBy(() -> validator.validate(operator(condition("UserId = Other", List.of("UserId")))))
                .hasMessageContaining("but names [UserId]");
    }

    private static ExpressionCondition condition(final String expression, final List<String> fields) {
        return ExpressionCondition.builder().expression(expression).fields(fields).build();
    }

    private static ExpressionOperator operator(final ExpressionCondition condition) {
        return ExpressionOperator.builder().addItem(condition).build();
    }
}
