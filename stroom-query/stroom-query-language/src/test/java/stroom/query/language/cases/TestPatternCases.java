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

package stroom.query.language.cases;

import stroom.query.api.DateTimeSettings;
import stroom.query.api.UserTimeZone;
import stroom.query.api.token.TokenException;
import stroom.query.language.cases.CaseTable.Case;
import stroom.query.language.functions.Expression;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.ExpressionParser;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.ParamFactory;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValErr;
import stroom.query.language.functions.ref.ValueReferenceIndex;

import org.assertj.core.api.Assumptions;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.text.ParseException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/// Runs the table of cases of patterns, `patterns.md`: what a pattern writes of a value, and whether it reads what
/// it wrote.
///
/// Each case is run as expressions of StroomQL, so it needs nothing but the functions that stage 16 of
/// `stroom-query-language/docs/types-and-comparisons-plan.md` builds: the text is `format…(value, pattern)`, and
/// where it reads back, `parse…(text, pattern) = value` is true.
class TestPatternCases {

    private static final String YES = "yes";
    private static final String NO = "no";
    private static final long REFERENCE_TIME = Instant.parse("2024-07-01T12:00:00Z").toEpochMilli();
    // The function that writes each type, and the one that reads it with a pattern, if there is one.
    private static final Map<String, String> FORMAT_FUNCTIONS = Map.of(
            "date", "formatDate",
            "datetime", "formatDatetime",
            "duration", "formatDuration",
            "period", "formatPeriod");
    private static final Map<String, String> PARSE_FUNCTIONS = Map.of(
            "date", "parseDate",
            "datetime", "parseDatetime");

    @TestFactory
    Stream<DynamicTest> patternCases() {
        return CaseTable.read("patterns.md")
                .stream()
                .map(c -> DynamicTest.dynamicTest(c.name() + " " + c.get("Pattern"), () -> testCase(c)));
    }

    // Every case is read, due or not, so that a mistake in the table is found when it is written.
    @Test
    void everyCaseIsWellMade() {
        assertThat(CaseTable.read("patterns.md")).isNotEmpty().allSatisfy(c -> {
            assertThat(FORMAT_FUNCTIONS).as(c.where()).containsKey(c.get("Type"));
            assertThat(c.get("Value")).as(c.where()).isNotBlank();
            // Each is written in single quotes, with no escapes.
            assertThat(c.get("Pattern")).as(c.where()).isNotBlank().doesNotContain("'", "\\");
            assertThat(c.get("Text")).as(c.where()).isNotBlank().doesNotContain("'", "\\");
            assertThat(c.get("Reads back")).as(c.where()).isIn(Set.of(YES, NO));
            if (YES.equals(c.get("Reads back"))) {
                assertThat(PARSE_FUNCTIONS).as("%s: Only a date or a datetime is read with a pattern", c.where())
                        .containsKey(c.get("Type"));
            }
        });
    }

    private static void testCase(final Case c) throws ParseException {
        Assumptions.assumeThat(c.isDue()).as(c.due()).isTrue();
        final String type = c.get("Type");
        final String value = c.get("Value");
        final String pattern = "'" + c.get("Pattern") + "'";
        final String text = c.get("Text");

        final String format = FORMAT_FUNCTIONS.get(type) + "(" + value + ", " + pattern + ")";
        assertThat(shown(evaluate(format, c.zone())))
                .as("%s: What %s gives", c.where(), format)
                .isEqualTo(text);

        if (YES.equals(c.get("Reads back"))) {
            final String readsBack = PARSE_FUNCTIONS.get(type) + "('" + text + "', " + pattern + ") = " + value;
            assertThat(shown(evaluate(readsBack, c.zone())))
                    .as("%s: What %s gives", c.where(), readsBack)
                    .isEqualTo("true");
        }
    }

    // What a value is shown as, or why it is an error.
    private static String shown(final Val val) {
        return val instanceof final ValErr valErr
                ? "An error: " + valErr.getMessage()
                : val.toString();
    }

    // Works out an expression of no fields, or says why it is refused.
    private static Val evaluate(final String expression, final ZoneId zone) throws ParseException {
        final ExpressionContext expressionContext = ExpressionContext.builder()
                .dateTimeSettings(DateTimeSettings.builder()
                        .timeZone(UserTimeZone.fromId(zone.getId()))
                        .referenceTime(REFERENCE_TIME)
                        .build())
                .build();
        final Expression exp;
        try {
            exp = new ExpressionParser(new ParamFactory(new HashMap<>()))
                    .parse(expressionContext, new FieldIndex(), expression);
        } catch (final ParseException | TokenException e) {
            throw new AssertionError(expression + " is refused: " + e.getMessage(), e);
        }
        final ValueReferenceIndex valueReferenceIndex = new ValueReferenceIndex();
        exp.addValueReferences(valueReferenceIndex);
        return exp.createGenerator().eval(valueReferenceIndex.createStoredValues(), null);
    }
}
