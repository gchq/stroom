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
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestTypedTerms {

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "Name       | EQUALS                   | 'apple'           | Name = 'apple'",
            "Name       | NOT_EQUALS               | 'a''b'            | Name != 'a''b'",
            "Count      | LESS_THAN                | 5                 | Count < 5",
            "Count      | LESS_THAN_OR_EQUAL_TO    | 5                 | Count <= 5",
            "Count      | GREATER_THAN             | 5                 | Count > 5",
            "Count      | GREATER_THAN_OR_EQUAL_TO | 5                 | Count >= 5",
            "Count      | BETWEEN                  | (1, 5)            | Count between 1 and 5",
            "Time       | BETWEEN                  | (day() - 1w, now()) | Time between day() - 1w and now()",
            "Feed       | IN                       | ('a, b', 'c')     | Feed in ('a, b', 'c')",
            "Event Time | GREATER_THAN             | 2024-01-01        | ${Event Time} > 2024-01-01",
            "group      | EQUALS                   | 1                 | ${group} = 1",
            "Name       | HAS                      | 'a \"b c\"'       | Name has 'a \"b c\"'",
            "Name       | HAS_CASE_SENSITIVE       | 'A'               | Name has_cs 'A'"})
    void aTypedTermIsWrittenAsItsCondition(final String field,
                                           final Condition condition,
                                           final String literal,
                                           final String expected) {
        final ExpressionTerm term = ExpressionTerm.builder()
                .field(field)
                .condition(condition)
                .literal(literal)
                .build();

        assertThat(TypedTerms.condition(term))
                .map(ExpressionCondition::getExpression)
                .contains(expected);
    }

    // A term with no literal has no type, so keeps its own meaning, as all that was saved before literals does.
    @Test
    void anUntypedTermIsNotWritten() {
        final ExpressionTerm term = ExpressionTerm.builder()
                .field("Name")
                .condition(Condition.EQUALS)
                .value("apple*")
                .build();

        assertThat(TypedTerms.condition(term)).isEmpty();
    }

    // Conditions that StroomQL doesn't write as a term with a literal keep their own meaning.
    @Test
    void anotherConditionIsNotWritten() {
        final ExpressionTerm term = ExpressionTerm.builder()
                .field("Name")
                .condition(Condition.IS_NULL)
                .build();

        assertThat(TypedTerms.condition(term)).isEmpty();
    }

    @Test
    void aDisabledTermStaysDisabled() {
        final ExpressionTerm term = ExpressionTerm.builder()
                .field("Count")
                .condition(Condition.EQUALS)
                .literal("5")
                .enabled(false)
                .build();

        assertThat(TypedTerms.condition(term)).map(ExpressionCondition::enabled).contains(false);
    }

    @Test
    void aBetweenWithoutTwoValuesIsRefused() {
        final ExpressionTerm term = ExpressionTerm.builder()
                .field("Count")
                .condition(Condition.BETWEEN)
                .literal("(1, 2, 3)")
                .build();

        assertThatThrownBy(() -> TypedTerms.condition(term)).hasMessageContaining("two values");
    }

    // A typed term with no field is refused, as an untyped one is.
    @Test
    void aTypedTermWithNoFieldIsRefused() {
        final ExpressionTerm term = ExpressionTerm.builder()
                .condition(Condition.EQUALS)
                .literal("'a'")
                .build();

        assertThatThrownBy(() -> TypedTerms.condition(term))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Field not set");
    }
}
