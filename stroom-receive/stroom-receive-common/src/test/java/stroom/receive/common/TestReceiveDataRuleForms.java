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

package stroom.receive.common;

import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.receive.rules.shared.ReceiveAction;
import stroom.receive.rules.shared.ReceiveDataRule;
import stroom.receive.rules.shared.ReceiveDataRules;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class TestReceiveDataRuleForms {

    private static final ExpressionCondition CONDITION = ExpressionCondition.builder()
            .expression("lowerCase(Feed) = 'a'")
            .fields(List.of("Feed"))
            .build();
    private static final ExpressionTerm FEED_A = ExpressionTerm.builder()
            .field("Feed")
            .condition(Condition.EQUALS)
            .literal("'A'")
            .build();

    // An older proxy can't work out a condition item, so a rule that drops or rejects has each one read as whichever
    // of true or false makes it match more, so that the proxy refuses more rather than less.
    @Test
    void ruleThatRejectsMatchesMoreWithoutItsConditionItems() {
        assertThat(oldForm(ReceiveAction.REJECT, op(Op.AND, FEED_A, CONDITION))).isEqualTo("AND {Feed = A}");
        assertThat(oldForm(ReceiveAction.DROP, op(Op.OR, FEED_A, CONDITION))).isEqualTo("AND {}");
        assertThat(oldForm(ReceiveAction.REJECT, op(Op.AND, FEED_A, op(Op.NOT, CONDITION))))
                .isEqualTo("AND {Feed = A}");
        // Under a not, false matches more. A not of several children is none of them, so not (A or false) is
        // not A, and not (A and false) is every row.
        assertThat(oldForm(ReceiveAction.REJECT, op(Op.AND, op(Op.NOT, FEED_A, CONDITION))))
                .isEqualTo("AND {NOT {Feed = A}}");
        assertThat(oldForm(ReceiveAction.REJECT, op(Op.AND, op(Op.NOT, op(Op.AND, FEED_A, CONDITION)))))
                .isEqualTo("AND {}");
        // A disabled condition item changes nothing, so is left out.
        assertThat(oldForm(ReceiveAction.REJECT, op(Op.AND, FEED_A, CONDITION.copy().enabled(false).build())))
                .isEqualTo("AND {Feed = A}");
    }

    // A rule that receives would receive more, so is left out, and what it receives falls to the rules after it; a
    // rule with no expression matches everything, so is sent as one that does.
    @Test
    void ruleThatReceivesIsLeftOutAndOneWithNoExpressionMatchesEverything() {
        final ReceiveDataRules rules = ReceiveDataRuleForms.inOldForm(ReceiveDataRules.builder()
                .uuid(UUID.randomUUID().toString())
                .addRule(rule(1, ReceiveAction.RECEIVE, op(Op.AND, FEED_A, CONDITION)))
                .addRule(rule(2, ReceiveAction.REJECT, null))
                .addRule(rule(3, ReceiveAction.RECEIVE, op(Op.AND, FEED_A)))
                .build());

        assertThat(rules.getRules()).extracting(ReceiveDataRule::getRuleNumber).containsExactly(2, 3);
        assertThat(rules.getRules().getFirst().getExpression()).isEqualTo(ExpressionOperator.builder().build());
    }

    private static String oldForm(final ReceiveAction action, final ExpressionOperator expression) {
        final ReceiveDataRules rules = ReceiveDataRuleForms.inOldForm(ReceiveDataRules.builder()
                .uuid(UUID.randomUUID().toString())
                .addRule(rule(1, action, expression))
                .build());
        return rules.getRules().getFirst().getExpression().toString();
    }

    private static ReceiveDataRule rule(final int number,
                                        final ReceiveAction action,
                                        final ExpressionOperator expression) {
        return ReceiveDataRule.builder()
                .withRuleNumber(number)
                .withEnabled(true)
                .withAction(action)
                .withExpression(expression)
                .build();
    }

    private static ExpressionOperator op(final Op op, final ExpressionItem... items) {
        return ExpressionOperator.builder().op(op).add(List.of(items)).build();
    }
}
