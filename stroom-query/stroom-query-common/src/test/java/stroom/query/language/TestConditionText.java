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

package stroom.query.language;

import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.language.functions.ParamKeys;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestConditionText {

    // A character outside the BMP, which is two chars of a String but one code point.
    private static final String EMOJI = new String(Character.toChars(0x1F600));

    private static final Map<String, String> PARAMS = Map.of(
            "env", "it's",
            "Feed", "F",
            ParamKeys.CURRENT_USER, "jo");

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "UserId = param('env')                | UserId = 'it\\'s'",
            "UserId = PARAM(\"Feed\")              | UserId = 'F'",
            "UserId = param(Feed)                 | UserId = 'F'",
            "lowerCase(UserId) = currentUser()    | lowerCase(UserId) = 'jo'",
            "lowerCase(UserId) = CurrentUser( )   | lowerCase(UserId) = 'jo'",
            // Text that is written like them, a parameter with no value and other functions are left as they are.
            "UserId = \"param('env')\"           | UserId = \"param('env')\"",
            "UserId = param('none')               | UserId = param('none')",
            "UserId = currentUserUuid()           | UserId = currentUserUuid()",
            "UserId = upperCase('a')              | UserId = upperCase('a')"})
    void paramsOfTheSearchAreWrittenIntoConditions(final String expression, final String expected) {
        final ExpressionOperator resolved = (ExpressionOperator) ConditionText.resolveParams(
                ExpressionOperator.builder().addItem(condition(expression)).build(), PARAMS);

        assertThat(resolved.getChildren()).containsExactly(condition(expected));
    }

    @Test
    void termsAndOperatorsAreKept() {
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.equals("UserId", "${env}"))
                .addOperator(ExpressionOperator.builder().addItem(condition("UserId = param('env')")).build())
                .build();

        final ExpressionOperator resolved = (ExpressionOperator) ConditionText.resolveParams(expression, PARAMS);

        assertThat(resolved.getChildren().getFirst()).isEqualTo(ExpressionTerm.equals("UserId", "${env}"));
        assertThat(((ExpressionOperator) resolved.getChildren().get(1)).getChildren())
                .containsExactly(condition("UserId = 'it\\'s'"));
        assertThat(ConditionText.resolveParams(null, PARAMS)).isNull();
    }

    private static ExpressionCondition condition(final String expression) {
        return ExpressionCondition.builder().expression(expression).fields(List.of("UserId")).build();
    }

    @Test
    void textAfterACharacterOutsideTheBmpIsReplacedInTheRightPlace() {
        final ExpressionItem item = ConditionText.resolveParams(
                ExpressionCondition.builder()
                        .expression("Name = '" + EMOJI + "' or Size > param('min')")
                        .fields(List.of("Name", "Size"))
                        .build(),
                Map.of("min", "10"));

        assertThat(((ExpressionCondition) item).getExpression())
                .isEqualTo("Name = '" + EMOJI + "' or Size > '10'");
    }

    @Test
    void fieldAfterACharacterOutsideTheBmpIsRenamedInTheRightPlace() {
        final ExpressionItem item = ConditionText.renameFields(
                ExpressionCondition.builder()
                        .expression("Name = '" + EMOJI + "' or Size > 1")
                        .fields(List.of("Name", "Size"))
                        .build(),
                name -> "b." + name);

        assertThat(((ExpressionCondition) item).getExpression())
                .isEqualTo("${b.Name} = '" + EMOJI + "' or ${b.Size} > 1");
    }

    @Test
    void paramFunctionsAloneAreWrittenInWhenTheQueryIsRead() {
        assertThat(ConditionText.resolveParamFunctions(
                "concat(a, param('x')) = currentUser()",
                Map.of("x", "1", ParamKeys.CURRENT_USER, "jo")))
                .isEqualTo("concat(a, '1') = currentUser()");
    }
}
