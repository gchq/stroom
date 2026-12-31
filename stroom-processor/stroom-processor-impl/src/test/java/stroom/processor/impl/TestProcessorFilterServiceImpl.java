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

package stroom.processor.impl;

import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestProcessorFilterServiceImpl {

    private static final ExpressionCondition CONDITION = ExpressionCondition.builder()
            .expression("lowerCase(Feed) = 'a'")
            .fields(List.of("Feed"))
            .build();

    // A filter chooses its streams by the database alone, which can't work out a condition item, so one is refused
    // when the filter is saved, at any depth, but a typed term is not, nor a disabled condition item.
    @Test
    void conditionItemIsRefusedButTypedTermsAreNot() {
        final ExpressionTerm typed = ExpressionTerm.builder()
                .field("Feed")
                .condition(Condition.IN)
                .literal("('A', 'B')")
                .build();

        assertThatThrownBy(() -> ProcessorFilterServiceImpl.refuseConditionItems(ExpressionOperator.builder()
                .addTerm(typed)
                .addOperator(ExpressionOperator.builder().op(ExpressionOperator.Op.OR).addItem(CONDITION).build())
                .build()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("A processor filter can't have the condition 'lowerCase(Feed) = 'a'', which isn't a "
                            + "field compared with a value, as it chooses its streams by the database alone, which "
                            + "can't work it out");
        assertThatCode(() -> ProcessorFilterServiceImpl.refuseConditionItems(ExpressionOperator.builder()
                .addTerm(typed)
                .addItem(CONDITION.copy().enabled(false).build())
                .addOperator(ExpressionOperator.builder().enabled(false).addItem(CONDITION).build())
                .build()))
                .doesNotThrowAnyException();
    }
}
