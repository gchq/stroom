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

package stroom.ai.impl.tools.sequence;

import stroom.ai.impl.workspace.WorkspaceException;
import stroom.docref.DocRef;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// An attached table's conditions as a step's where: plain conditions that must all hold, nested or not.
class TestAttachedSteps {

    @Test
    void conditionsThatMustAllHoldAreAStepsWhere() {
        final ExpressionOperator nested = ExpressionOperator.builder()
                .addTerm(term("host", Condition.EQUALS, "H1"))
                .addOperator(ExpressionOperator.builder()
                        .addTerm(term("action", Condition.IN, "copy,move"))
                        .build())
                .addOperator(ExpressionOperator.builder().op(Op.OR)
                        .addTerm(term("user", Condition.CONTAINS, "a"))
                        .build())
                .addTerm(ExpressionTerm.builder().field("off").condition(Condition.EQUALS).value("x").enabled(false)
                        .build())
                .build();

        assertThat(AttachedSteps.conditions(nested)).containsExactly(
                Map.of("field", "host", "condition", "EQUALS", "value", "H1"),
                Map.of("field", "action", "condition", "IN", "value", "copy,move"),
                Map.of("field", "user", "condition", "CONTAINS", "value", "a"));
        assertThat(AttachedSteps.conditions(null)).isEmpty();
    }

    @Test
    void anOrOrNotGroupOrADictionaryIsNotAStepsWhere() {
        final ExpressionOperator or = ExpressionOperator.builder().op(Op.OR)
                .addTerm(term("host", Condition.EQUALS, "H1"))
                .addTerm(term("host", Condition.EQUALS, "H2"))
                .build();
        final ExpressionOperator not = ExpressionOperator.builder().op(Op.NOT)
                .addTerm(term("host", Condition.EQUALS, "H1"))
                .build();
        final ExpressionOperator dictionary = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder().field("host").condition(Condition.IN_DICTIONARY)
                        .docRef(new DocRef("Dictionary", "d-uuid", "Hosts")).build())
                .build();

        for (final ExpressionOperator expression : List.of(or, not, dictionary)) {
            assertThatThrownBy(() -> AttachedSteps.conditions(expression))
                    .isInstanceOf(WorkspaceException.class)
                    .hasMessageContaining("the attached table's query isn't only conditions that must all hold");
        }
    }

    private static ExpressionTerm term(final String field, final Condition condition, final String value) {
        return ExpressionTerm.builder().field(field).condition(condition).value(value).build();
    }
}
