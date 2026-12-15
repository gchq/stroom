/*
 * Copyright 2023 Crown Copyright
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

package stroom.query.api;

import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.test.common.TestUtil;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class TestExpressionUtil {

    public static final String FIELD = "FIELD";

    @Test
    void replaceExpressionParameters_null() {

        final ExpressionOperator expressionOperator = getExpressionOperator();

        final ExpressionOperator expressionOperator2 = ExpressionUtil.replaceExpressionParameters(
                expressionOperator,
                (List<Param>) null);

        assertThat(expressionOperator2)
                .isNotEqualTo(expressionOperator);
        final ExpressionTerm term1 = (ExpressionTerm) expressionOperator2.getChildren().get(0);
        // No params so param in query gets removed
        assertThat(term1.getValue())
                .isEqualTo("");

        assertThat(expressionOperator2.getChildren().get(1))
                .isEqualTo(expressionOperator.getChildren().get(1));
    }

    @Test
    void replaceExpressionParameters_noParams() {

        final ExpressionOperator expressionOperator = getExpressionOperator();

        final ExpressionOperator expressionOperator2 = ExpressionUtil.replaceExpressionParameters(
                expressionOperator,
                Collections.emptyList());

        assertThat(expressionOperator2)
                .isNotEqualTo(expressionOperator);
        final ExpressionTerm term = (ExpressionTerm) expressionOperator2.getChildren().get(0);
        // No params so param in query gets removed
        assertThat(term.getValue())
                .isEqualTo("");

        assertThat(expressionOperator2.getChildren().get(1))
                .isEqualTo(expressionOperator.getChildren().get(1));
    }

    @Test
    void replaceExpressionParameters_hasParams() {

        final ExpressionOperator expressionOperator = getExpressionOperator();

        final ExpressionOperator expressionOperator2 = ExpressionUtil.replaceExpressionParameters(
                expressionOperator,
                List.of(
                        Param.builder()
                                .key("foo")
                                .value("1")
                                .build(),
                        Param.builder()
                                .key("bar")
                                .value("2")
                                .build()));

        assertThat(expressionOperator2)
                .isNotEqualTo(expressionOperator);
        final ExpressionTerm term = (ExpressionTerm) expressionOperator2.getChildren().get(0);
        // No params so param in query gets removed
        assertThat(term.getValue())
                .isEqualTo("1");

        assertThat(expressionOperator2.getChildren().get(1))
                .isEqualTo(expressionOperator.getChildren().get(1));
    }

    @TestFactory
    Stream<DynamicTest> testHasTerms() {
        return TestUtil.buildDynamicTestStream()
                .withInputType(ExpressionOperator.class)
                .withOutputType(boolean.class)
                .withSingleArgTestFunction(ExpressionUtil::hasTerms)
                .withSimpleEqualityAssertion()
                .addCase(null, false)
                .addCase(ExpressionOperator.builder()
                                .enabled(false)
                                .build(),
                        false)
                .addCase(ExpressionOperator.builder()
                                .enabled(true)
                                .build(),
                        false)
                .addCase(ExpressionOperator.builder()
                                .enabled(true)
                                .addOperator(ExpressionOperator.builder()
                                        .enabled(true)
                                        .build())
                                .build(),
                        false)
                .addCase(ExpressionOperator.builder()
                                .enabled(true)
                                .addTerm(ExpressionTerm.builder()
                                        .enabled(false)
                                        .build())
                                .build(),
                        false)
                .addCase(ExpressionOperator.builder()
                                .enabled(true)
                                .addTerm(ExpressionTerm.builder()
                                        .enabled(false)
                                        .build())
                                .addTerm(ExpressionTerm.builder()
                                        .enabled(true)
                                        .build())
                                .build(),
                        true)
                .build();
    }

    @Test
    void testCopyOperator() {
        final ExpressionOperator operator = ExpressionOperator.builder()
                .enabled(true)
                .addTerm(ExpressionTerm.builder()
                        .field("foo")
                        .enabled(false)
                        .condition(Condition.EQUALS)
                        .value("123")
                        .build())
                .addTerm(ExpressionTerm.builder()
                        .enabled(false)
                        .field("bar")
                        .condition(Condition.NOT_EQUALS)
                        .value("456")
                        .build())
                .addOperator(ExpressionOperator.builder()
                        .op(Op.OR)
                        .enabled(true)
                        .addTerm(ExpressionTerm.builder()
                                .field("apple")
                                .enabled(false)
                                .condition(Condition.EQUALS)
                                .value("789")
                                .build())
                        .addTerm(ExpressionTerm.builder()
                                .enabled(false)
                                .field("orange")
                                .condition(Condition.NOT_EQUALS)
                                .value("789")
                                .build())
                        .build())
                .build();

        final ExpressionOperator operator2 = ExpressionUtil.copyOperator(operator);
        assertThat(operator2)
                .isEqualTo(operator);
        assertThat(operator2)
                .isNotSameAs(operator);
    }

    @Test
    void testCopyOperator_withFilter() {
        final ExpressionOperator operator = ExpressionOperator.builder()
                .enabled(true)
                .addTerm(ExpressionTerm.builder()
                        .field("foo")
                        .enabled(false)
                        .condition(Condition.EQUALS)
                        .value("123")
                        .build())
                .addTerm(ExpressionTerm.builder()
                        .enabled(false)
                        .field("bar")
                        .condition(Condition.NOT_EQUALS)
                        .value("456")
                        .build())
                .addOperator(ExpressionOperator.builder()
                        .op(Op.OR)
                        .enabled(true)
                        .addTerm(ExpressionTerm.builder()
                                .field("apple")
                                .enabled(false)
                                .condition(Condition.EQUALS)
                                .value("789")
                                .build())
                        .addTerm(ExpressionTerm.builder()
                                .enabled(false)
                                .field("orange")
                                .condition(Condition.NOT_EQUALS)
                                .value("789")
                                .build())
                        .build())
                .build();

        final ExpressionOperator operator2 = ExpressionUtil.copyOperator(operator, item ->
                !(item instanceof final ExpressionTerm term && term.getField().equals("foo")));

        assertThat(operator2)
                .isNotEqualTo(operator);
        assertThat(operator2)
                .isNotSameAs(operator);

        assertThat(operator.containsField("foo", "bar", "apple", "orange"))
                .isTrue();

        // foo has gone
        assertThat(operator2.containsField("foo"))
                .isFalse();
        assertThat(operator2.containsField("bar", "apple", "orange"))
                .isTrue();
    }

    @Test
    void testReplaceExpressionParameters_keepsOptions() {
        final Map<String, String> options = Map.of("optionA", "true");
        final ExpressionOperator operator = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder()
                        .field(FIELD)
                        .condition(Condition.EQUALS)
                        .value("${user}*")
                        .options(options)
                        .build())
                .build();

        final ExpressionOperator replaced = ExpressionUtil.replaceExpressionParameters(
                operator,
                key -> "user".equals(key)
                        ? "admin"
                        : null,
                false);

        final ExpressionTerm term = (ExpressionTerm) replaced.getChildren().getFirst();
        assertThat(term.getValue())
                .isEqualTo("admin*");
        assertThat(term.getOptions())
                .isEqualTo(options);
    }

    @Test
    void testCopyTerm_keepsOptions() {
        final ExpressionTerm term = ExpressionTerm.builder()
                .field(FIELD)
                .condition(Condition.EQUALS)
                .value("bob")
                .options(Map.of("optionB", "1"))
                .build();

        assertThat(ExpressionUtil.copyTerm(term, null))
                .isEqualTo(term);
    }

    private static ExpressionOperator getExpressionOperator() {
        return ExpressionOperator.builder()
                .op(Op.OR)
                .addTerm(ExpressionTerm.builder()
                        .field(FIELD)
                        .condition(Condition.EQUALS)
                        .value("${foo}")
                        .build())
                .addTerm(ExpressionTerm.builder()
                        .field(FIELD)
                        .condition(Condition.EQUALS)
                        .value("bar")
                        .build())
                .build();
    }

    @Test
    void copyKeepsConditionsAndLiterals() {
        final ExpressionOperator operator = withConditionAndLiteral();

        assertThat(ExpressionUtil.copyOperator(operator)).isEqualTo(operator);
    }

    @Test
    void conditionCountsAsATerm() {
        assertThat(ExpressionUtil.hasTerms(ExpressionOperator.builder()
                .addItem(ExpressionCondition.builder().expression("a = b").build())
                .build())).isTrue();
    }

    @Test
    void replacingParametersKeepsConditionsAndLiterals() {
        final ExpressionOperator operator = withConditionAndLiteral();

        // The parameter in text is joined to it; the condition is given its parameters by param().
        final ExpressionOperator replaced = ExpressionUtil.replaceExpressionParameters(operator,
                List.of(new Param("x", "y")));
        assertThat(((ExpressionTerm) replaced.getChildren().getFirst()).getLiteral()).isEqualTo("('a, b', 'y')");
        assertThat(replaced.getChildren().get(1)).isEqualTo(operator.getChildren().get(1));
    }

    @Test
    void aLiteralThatIsAParameterIsGivenItsValueInQuotes() {
        final ExpressionOperator operator = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder()
                        .field("UserId")
                        .condition(Condition.EQUALS)
                        .literal("${currentUser()}")
                        .build())
                .build();

        final ExpressionTerm term = (ExpressionTerm) ExpressionUtil.replaceExpressionParameters(
                operator, List.of(new Param("currentUser()", "it's me"))).getChildren().getFirst();

        assertThat(term.getLiteral()).isEqualTo("'it\\'s me'");
        assertThat(term.getValue()).isEqualTo("it's me");
    }

    private static ExpressionOperator withConditionAndLiteral() {
        return ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder()
                        .field("UserId")
                        .condition(Condition.IN)
                        .literal("('a, b', '${x}')")
                        .build())
                .addItem(ExpressionCondition.builder()
                        .expression("lowerCase(UserId) = 'a'")
                        .fields(List.of("UserId"))
                        .build())
                .build();
    }

    @Test
    void eachParameterOfALiteralListIsReplaced() {
        assertThat(literalAfterParams(Condition.IN, "(${a}, 'x', ${b})", Map.of("a", "it's", "b", "B")))
                .isEqualTo("('it\\'s', 'x', 'B')");
    }

    @Test
    void aParameterOfManyValuesIsEachOfThemForIn() {
        assertThat(literalAfterParams(Condition.IN, "${feeds}", Map.of("feeds", "A, B")))
                .isEqualTo("('A', 'B')");
        assertThat(literalAfterParams(Condition.EQUALS, "${feeds}", Map.of("feeds", "A, B")))
                .isEqualTo("'A, B'");
    }

    @Test
    void aParameterInTextIsJoinedToIt() {
        assertThat(literalAfterParams(Condition.EQUALS, "'${a}'", Map.of("a", "A"))).isEqualTo("'A'");
        assertThat(literalAfterParams(Condition.EQUALS, "'host-${a}'", Map.of("a", "A"))).isEqualTo("'host-A'");
    }

    private static String literalAfterParams(final Condition condition,
                                             final String literal,
                                             final Map<String, String> params) {
        final ExpressionOperator operator = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder().field("Feed").condition(condition).literal(literal).build())
                .build();
        return ((ExpressionTerm) ExpressionUtil.replaceExpressionParameters(operator,
                params.entrySet().stream().map(e -> new Param(e.getKey(), e.getValue())).toList())
                .getChildren().getFirst()).getLiteral();
    }

    @Test
    void fieldsAreThoseOfEnabledTermsAndConditions() {
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.equals("a", "x"))
                .addItem(ExpressionCondition.builder().expression("b = c").fields(List.of("b", "c")).build())
                .addItem(ExpressionCondition.builder().expression("d = 1").fields(List.of("d")).enabled(false).build())
                .addOperator(ExpressionOperator.builder()
                        .addItem(ExpressionCondition.builder().expression("e").fields(List.of("e")).build())
                        .build())
                .build();

        assertThat(ExpressionUtil.fields(expression)).containsExactly("a", "b", "c", "e");
    }

    @Test
    void simplifyCancelsNotOfNot() {
        final ExpressionTerm term = ExpressionTerm.equals("a", "1");
        final ExpressionOperator notNot = ExpressionOperator.builder()
                .op(Op.NOT)
                .addOperator(ExpressionOperator.builder().op(Op.NOT).addTerm(term).build())
                .build();
        final ExpressionOperator notNotNot = ExpressionOperator.builder()
                .op(Op.NOT)
                .addOperator(notNot)
                .build();

        assertThat(ExpressionUtil.simplify(notNot).toString()).isEqualTo("AND {a = 1}");
        assertThat(ExpressionUtil.simplify(notNotNot).toString()).isEqualTo("NOT {a = 1}");
        assertThat(ExpressionUtil.simplify(ExpressionOperator.builder().addOperator(notNot).build()).toString())
                .isEqualTo("AND {a = 1}");
    }
}
