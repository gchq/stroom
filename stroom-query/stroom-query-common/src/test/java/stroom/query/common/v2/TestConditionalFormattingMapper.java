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

import stroom.query.api.Column;
import stroom.query.api.ConditionalFormattingRule;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.Format;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestConditionalFormattingMapper {

    private static final List<Column> COLUMNS = List.of(
            Column.builder().id("number").name("Number").format(Format.NUMBER).build());

    // A rule that colours rows and can't be worked out matches nothing, and is reported, so that the table is shown.
    @Test
    void ruleThatCantBeWorkedOutIsReported() {
        final ErrorConsumerImpl errorConsumer = new ErrorConsumerImpl();

        final ItemMapper mapper = create(rule(false), errorConsumer);

        assertThat(mapper).isInstanceOf(ConditionalFormattingMapper.class);
        assertThat(errorConsumer.getErrorMessages())
                .singleElement()
                .satisfies(error -> assertThat(error.getMessage())
                        .contains("Error evaluating conditional formatting rule")
                        .contains("can't be read as the format of the column, Number, so can't be put in order"));
    }

    // A rule that hides rows and can't be worked out fails the table, so that a scheduled rule doesn't alert on the
    // rows that it should hide.
    @Test
    void hideRuleThatCantBeWorkedOutFailsTheTable() {
        final ErrorConsumerImpl errorConsumer = new ErrorConsumerImpl();

        assertThatThrownBy(() -> create(rule(true), errorConsumer))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("Error evaluating conditional formatting rule")
                .hasMessageContaining("can't be read as the format of the column, Number, so can't be put in order");
    }

    private static ItemMapper create(final ConditionalFormattingRule rule, final ErrorConsumerImpl errorConsumer) {
        return ConditionalFormattingMapper.create("table", "Table", COLUMNS, List.of(rule),
                DateTimeSettings.builder().build(), new ExpressionPredicateFactory(), errorConsumer,
                IdentityItemMapper.INSTANCE);
    }

    private static ConditionalFormattingRule rule(final boolean hide) {
        return ConditionalFormattingRule.builder()
                .id("rule")
                .enabled(true)
                .hide(hide)
                .expression(ExpressionOperator.builder()
                        .addTerm("Number", Condition.GREATER_THAN, "lots")
                        .build())
                .build();
    }
}
