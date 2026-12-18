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

package stroom.query.impl;

import stroom.query.language.functions.ExpressionParser;
import stroom.query.language.functions.SourceText;
import stroom.query.language.grammar.StroomQLParser.ExpressionSelectItemContext;
import stroom.query.language.grammar.StroomQLParser.SelectClauseContext;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestStroomQLTextFixes {

    /// `and` and `or` with no brackets between them are given the brackets that say how they are read, and each fix
    /// is told with the text as it was and as it is.
    @Test
    void testBrackets() {
        final List<String> fixes = new ArrayList<>();

        final String fixed = StroomQLTextFixes.fixQuery(
                "from Events where a = 1 and b = 2 or c = 3 and not d = 4 or e = 5 select a",
                (was, now) -> fixes.add(was + " -> " + now));

        assertThat(fixed).isEqualTo(
                "from Events where (a = 1 and b = 2) or (c = 3 and not d = 4) or e = 5 select a");
        assertThat(fixes).containsExactly("a = 1 and b = 2 or c = 3 and not d = 4 or e = 5 -> "
                                          + "(a = 1 and b = 2) or (c = 3 and not d = 4) or e = 5");
    }

    /// Brackets are given at each level, inside brackets that are written too.
    @Test
    void testNestedBrackets() {
        assertThat(fix("if((a and b or c) and d or e, 1, 2)"))
                .isEqualTo("if((((a and b) or c) and d) or e, 1, 2)");
    }

    /// Text that needs no fix, or doesn't read, is given back as the same object, and no fix is told.
    @Test
    void testNothingToFix() {
        final List<String> fixes = new ArrayList<>();
        for (final String expression : List.of("(a and b) or c", "a and (b or c)", "x is null",
                "floorTime(t, 1h)", "count((", "")) {
            assertThat(StroomQLTextFixes.fixExpression(expression, (was, now) -> fixes.add(now)))
                    .isSameAs(expression);
        }
        assertThat(StroomQLTextFixes.fixExpression(null, (was, now) -> fixes.add(now))).isNull();
        final String unreadable = "from Events where a = 1 and b = 2 or c = 3 selec a";
        assertThat(StroomQLTextFixes.fixQuery(unreadable, (was, now) -> fixes.add(now))).isSameAs(unreadable);
        assertThat(fixes).isEmpty();
    }

    /// The multiple of `floorTime()`, `ceilingTime()` and `roundTime()` given as text is cast to the duration the
    /// text was read as, days and weeks too, and text that wasn't taken is left.
    ///
    /// @param expression The expression.
    /// @param expected   It as fixed.
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            floorTime(t, 'PT1H')         | floorTime(t, toDuration('PT1H'))
            ceilingTime(t, 'PT15M')      | ceilingTime(t, toDuration('PT15M'))
            ROUNDTIME(t, 'PT0.5S')       | ROUNDTIME(t, toDuration('PT0.5S'))
            floorTime(t, 'pt1h')         | floorTime(t, toDuration('pt1h'))
            floorTime(t, 'PT60M')        | floorTime(t, toDuration('PT60M'))
            floorTime(t, 'P1D')          | floorTime(t, toDuration('P1D'))
            floorTime(t, 'PT48H')        | floorTime(t, toDuration('PT48H'))
            floorTime(t, 'P7D')          | floorTime(t, toDuration('P7D'))
            floorTime(t, 'P1DT1H')       | floorTime(t, toDuration('P1DT1H'))
            floorTime(t, 'P3000000000D') | floorTime(t, 'P3000000000D')
            floorTime(t, 'PT0.0001S')    | floorTime(t, 'PT0.0001S')
            floorTime(t, '-PT1H')        | floorTime(t, '-PT1H')
            floorTime(t, '1h')           | floorTime(t, '1h')
            floorTime(t, 'PT1H', 'x')    | floorTime(t, 'PT1H', 'x')
            floor(t, 'PT1H')             | floor(t, 'PT1H')
            floorTime(t, concat('PT1H')) | floorTime(t, concat('PT1H'))
            """)
    void testCastMultiple(final String expression, final String expected) {
        assertThat(fix(expression)).isEqualTo(expected);
    }

    /// A comparison with `null()` is written as the test of null that it was.
    ///
    /// @param expression The expression.
    /// @param expected   It as fixed.
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            x = null()                | x is null
            x == NULL ( )             | x is null
            null() != x + 1           | x + 1 is not null
            if(x = null(), 1, 2)      | if(x is null, 1, 2)
            null() = null()           | null() = null()
            x = null                  | x = null
            x = null(1)               | x = null(1)
            x < null()                | x < null()
            x = y = null()            | x = y = null()
            x /* a */ = /* b */ null()  | x /* a */ is /* b */ null
            """)
    void testCompareWithNull(final String expression, final String expected) {
        assertThat(fix(expression)).isEqualTo(expected);
    }

    /// A comparison with `null()` in `where`, `having` or `filter`, which refused it, is left, and one elsewhere in
    /// a query is fixed.
    @Test
    void testCompareWithNullInQuery() {
        final String query = "from Events where a = null() and b = 1 or c = 2 eval y = if(a = null(), 1, 2) "
                             + "filter b != null() having c = null() select y";

        assertThat(StroomQLTextFixes.fixQuery(query, (was, now) -> {
        })).isEqualTo("from Events where (a = null() and b = 1) or c = 2 eval y = if(a is null, 1, 2) "
                      + "filter b != null() having c = null() select y");
    }

    /// A select item with no name, which is named by its text, keeps its old text as its name when it is fixed, so
    /// that its column keeps its name and ID; one with a name, or that isn't fixed, is left as it is.
    @Test
    void testSelectItemKeepsName() {
        final List<String> fixes = new ArrayList<>();

        final String fixed = StroomQLTextFixes.fixQuery(
                "from Events select floorTime(t, 'PT1H'), x = null() as Missing, c or a and b, t",
                (was, now) -> fixes.add(was + " -> " + now));

        assertThat(fixed).isEqualTo("from Events select floorTime(t, toDuration('PT1H')) "
                                    + "as 'floorTime(t, \\'PT1H\\')', x is null as Missing, "
                                    + "c or (a and b) as 'c or a and b', t");
        assertThat(fixes).containsExactly(
                "floorTime(t, 'PT1H') -> floorTime(t, 'PT1H') as 'floorTime(t, \\'PT1H\\')'",
                "floorTime(t, 'PT1H') -> floorTime(t, toDuration('PT1H'))",
                "x = null() -> x is null",
                "c or a and b -> c or a and b as 'c or a and b'",
                "c or a and b -> c or (a and b)");

        final SourceText source = SourceText.of(fixed);
        final SelectClauseContext select = (SelectClauseContext) source.parser().queryEntry().query().clause(1);
        final ExpressionSelectItemContext first = (ExpressionSelectItemContext) select.selectItem(0);
        assertThat(ExpressionParser.quotedText(source, first.getStop())).isEqualTo("floorTime(t, 'PT1H')");
    }

    /// Fixes inside one another are all made, and text before them whose chars are more than one code unit, as an
    /// emoji, doesn't move them.
    @Test
    void testFixesTogether() {
        final List<String> fixes = new ArrayList<>();

        final String fixed = StroomQLTextFixes.fixExpression(
                "'😀' = s and floorTime(t, 'PT1H') = null() or null() != floorTime(t, 'PT2H') and b",
                (was, now) -> fixes.add(now));

        assertThat(fixed).isEqualTo("('😀' = s and floorTime(t, toDuration('PT1H')) is null) "
                                    + "or (floorTime(t, toDuration('PT2H')) is not null and b)");
        assertThat(fixes).containsExactly(
                "('😀' = s and floorTime(t, 'PT1H') = null()) or (null() != floorTime(t, 'PT2H') and b)",
                "floorTime(t, 'PT1H') is null",
                "floorTime(t, toDuration('PT1H'))",
                "floorTime(t, 'PT2H') is not null",
                "floorTime(t, toDuration('PT2H'))");
    }

    private static String fix(final String expression) {
        return StroomQLTextFixes.fixExpression(expression, (was, now) -> {
        });
    }
}
