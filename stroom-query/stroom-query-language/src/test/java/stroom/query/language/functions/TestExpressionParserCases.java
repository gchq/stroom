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

package stroom.query.language.functions;

import stroom.query.api.DateTimeSettings;
import stroom.query.api.UserTimeZone;
import stroom.query.api.token.TokenException;
import stroom.query.language.cases.CaseTable;
import stroom.query.language.cases.CaseTable.Case;
import stroom.query.language.functions.ref.StoredValues;
import stroom.query.language.functions.ref.ValueReferenceIndex;

import org.assertj.core.api.Assumptions;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.text.ParseException;
import java.time.Instant;
import java.util.HashMap;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

// Runs the table of cases of expressions.
class TestExpressionParserCases {

    private static final String REFUSED = "refused";
    private static final String ERROR = "error";

    private static final ExpressionContext EXPRESSION_CONTEXT = ExpressionContext.builder()
            .dateTimeSettings(DateTimeSettings.builder()
                    .timeZone(UserTimeZone.utc())
                    .referenceTime(Instant.parse("2024-07-01T12:00:00Z").toEpochMilli())
                    .build())
            .build();

    @TestFactory
    Stream<DynamicTest> expressions() {
        return CaseTable.read("expressions.md")
                .stream()
                .map(c -> DynamicTest.dynamicTest(c.name(), () -> test(c)));
    }

    private static void test(final Case c) {
        Assumptions.assumeThat(c.isDue()).as("Holds from stage %s", c.stage()).isTrue();
        final String expression = c.get("Expression");
        final String gives = c.get("Gives");
        final String type = c.get("Type");

        final Val val;
        try {
            val = evaluate(expression);
        } catch (final ParseException | TokenException e) {
            assertThat(REFUSED).as("%s: %s is refused: %s", c.where(), expression, e.getMessage()).isEqualTo(type);
            assertThat(e.getMessage()).as(c.where()).contains(gives);
            return;
        }

        final String actualType = typeName(val);
        assertThat(actualType)
                .as("%s: The type of %s, which gives %s", c.where(), expression, val)
                .isEqualTo(type);
        if (val instanceof final ValErr valErr) {
            assertThat(valErr.getMessage()).as(c.where()).contains(gives);
        } else {
            assertThat(shown(val)).as("%s: What %s gives", c.where(), expression).isEqualTo(gives);
        }
    }

    private static Val evaluate(final String expression) throws ParseException {
        final ExpressionParser parser = new ExpressionParser(new ParamFactory(new HashMap<>()));
        final Expression exp = parser.parse(EXPRESSION_CONTEXT, new FieldIndex(), expression);
        final ValueReferenceIndex valueReferenceIndex = new ValueReferenceIndex();
        exp.addValueReferences(valueReferenceIndex);
        final StoredValues storedValues = valueReferenceIndex.createStoredValues();
        return exp.createGenerator().eval(storedValues, null);
    }

    // The record's name of a type, where it differs from today's.
    private static String typeName(final Val val) {
        return switch (val.type()) {
            case STRING -> "text";
            case DATETIME -> "datetime";
            case ERR -> ERROR;
            default -> val.type().getName();
        };
    }

    // Null is shown as nothing.
    private static String shown(final Val val) {
        return val.type().isNull()
                ? ""
                : val.toString();
    }
}
