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

package stroom.query.client;

import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestTerm {

    private static final String LITERAL = "('a, b', 'c')";

    @Test
    void termIsShownWithItsLiteralUntilItsValueIsEdited() {
        final Term term = term();

        assertThat(term.toString()).isEqualTo("Feed in ('a, b', 'c')");

        term.setValue("d");

        assertThat(term.getCurrentLiteral()).isNull();
        assertThat(term.toString()).isEqualTo("Feed in d");
    }

    @Test
    void literalIsDroppedWhenTheConditionIsChanged() {
        final Term term = term();

        term.setCondition(Condition.EQUALS);

        assertThat(term.getCurrentLiteral()).isNull();
        assertThat(term.toString()).isEqualTo("Feed = a, b,c");
    }

    @Test
    void literalIsDroppedWhenTheFieldIsChanged() {
        final Term term = term();

        term.setField("System");

        assertThat(term.getCurrentLiteral()).isNull();
    }

    @Test
    void literalIsKeptWhenNothingIsChanged() {
        assertThat(term().getCurrentLiteral()).isEqualTo(LITERAL);
    }

    // As the expression model makes one: the field, condition and value, then the literal.
    private static Term term() {
        final Term term = new Term();
        term.setField("Feed");
        term.setCondition(Condition.IN);
        term.setValue(ExpressionTerm.builder().literal(LITERAL).build().getValue());
        term.setLiteral(LITERAL);
        return term;
    }
}
