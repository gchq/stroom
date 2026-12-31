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

import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.ExpressionParser;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.ParamFactory;
import stroom.query.language.functions.SourceText;
import stroom.query.language.grammar.StroomQLParser.ExpressionSelectItemContext;
import stroom.query.language.grammar.StroomQLParser.SelectClauseContext;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class TestStroomQLTextFixes {

    /// Text that needs no fix, or doesn't read, is given back as the same object, and no fix is told.
    @Test
    void testNothingToFix() {
        final List<String> fixes = new ArrayList<>();
        // `and` and `or` with no brackets between them are not given brackets, and text that is the multiple of a
        // rounding function is not cast, as those fixes are no longer made.
        for (final String expression : List.of("(a and b) or c", "a and (b or c)", "a and b or c", "x is null",
                "floorTime(t, 1h)", "floorTime(t, 'PT1H')", "floorTime(t, P1D)", "count((", "")) {
            assertThat(StroomQLTextFixes.fixExpression(expression, (was, now) -> fixes.add(now)))
                    .isSameAs(expression);
        }
        assertThat(StroomQLTextFixes.fixExpression(null, (was, now) -> fixes.add(now))).isNull();
        final String unreadable = "from Events where a = 1 and b = 2 or c = 3 selec a";
        assertThat(StroomQLTextFixes.fixQuery(unreadable, (was, now) -> fixes.add(now))).isSameAs(unreadable);
        assertThat(fixes).isEmpty();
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
        })).isEqualTo("from Events where a = null() and b = 1 or c = 2 eval y = if(a is null, 1, 2) "
                      + "filter b != null() having c = null() select y");
    }

    /// A select item with no name, which is named by its text, keeps its old text as its name when it is fixed, so
    /// that its column keeps its name and ID; one with a name, or that isn't fixed, is left as it is.
    @Test
    void testSelectItemKeepsName() {
        final List<String> fixes = new ArrayList<>();

        final String fixed = StroomQLTextFixes.fixQuery(
                "from Events select if(x = null(), '-', 'x'), y = null() as Missing, c or a and b, t + 1d",
                (was, now) -> fixes.add(was + " -> " + now));

        assertThat(fixed).isEqualTo("from Events select if(x is null, '-', 'x') "
                                    + "as 'if(x = null(), \\'-\\', \\'x\\')', y is null as Missing, "
                                    + "c or a and b, t + 1d");
        assertThat(fixes).containsExactly(
                "if(x = null(), '-', 'x') -> if(x = null(), '-', 'x') as 'if(x = null(), \\'-\\', \\'x\\')'",
                "x = null() -> x is null",
                "y = null() -> y is null");

        final SourceText source = SourceText.of(fixed);
        final SelectClauseContext select = (SelectClauseContext) source.parser().queryEntry().query().clause(1);
        final ExpressionSelectItemContext first = (ExpressionSelectItemContext) select.selectItem(0);
        assertThat(ExpressionParser.quotedText(source, first.getStop())).isEqualTo("if(x = null(), '-', 'x')");
    }

    /// Fixes inside one another are all made, and text before them whose chars are more than one code unit, as an
    /// emoji, doesn't move them.
    @Test
    void testFixesTogether() {
        final List<String> fixes = new ArrayList<>();

        final String fixed = StroomQLTextFixes.fixExpression(
                "'😀' = s and if(floorTime(t, 1h) = null(), x, y) = null() or null() != floorTime(t, P1D) and b",
                (was, now) -> fixes.add(now));

        assertThat(fixed).isEqualTo("'😀' = s and if(floorTime(t, 1h) is null, x, y) is null "
                                    + "or floorTime(t, P1D) is not null and b");
        assertThat(fixes).containsExactly(
                "if(floorTime(t, 1h) = null(), x, y) is null",
                "floorTime(t, 1h) is null",
                "floorTime(t, P1D) is not null");
    }

    /// A guard of the fixes: every rewrite that a fix can write is read by the language as it is in this build, so
    /// that a fix never writes a form that the language has since taken out.
    ///
    /// @param query A query that each fix that there is changes.
    @ParameterizedTest
    @ValueSource(strings = {
            "from Events eval y = if(a = null(), 1, 2) select y",
            "from Events select if(x = null(), '-', 'x'), null() != y as Present, t + 1d, t - P1M",
            "from Events eval d = date('2024-07-01') select d = null(), datetime('2024-07-01T09:30Z') != null()"})
    void testWhatAFixWritesCompiles(final String query) {
        final List<String> fixes = new ArrayList<>();

        final String fixed = StroomQLTextFixes.fixQuery(query, (was, now) -> fixes.add(now));

        assertThat(fixes).isNotEmpty();
        assertThat(fixed).isNotEqualTo(query);
        final SourceText source = SourceText.of(fixed);
        assertThatCode(() -> source.parser().queryEntry()).as(fixed).doesNotThrowAnyException();
        // Each expression that was rewritten is compiled too.
        final SelectClauseContext select = (SelectClauseContext) SourceText.of(fixed).parser().queryEntry()
                .query().clause().getLast();
        for (int i = 0; i < select.selectItem().size(); i++) {
            if (select.selectItem(i) instanceof final ExpressionSelectItemContext item) {
                final String expression = fixed.substring(item.expression().getStart().getStartIndex(),
                        item.expression().getStop().getStopIndex() + 1);
                assertThatCode(() -> new ExpressionParser(new ParamFactory(Map.of()))
                        .parse(ExpressionContext.builder().build(), new FieldIndex(), expression))
                        .as(expression)
                        .doesNotThrowAnyException();
            }
        }
    }

    private static String fix(final String expression) {
        return StroomQLTextFixes.fixExpression(expression, (was, now) -> {
        });
    }
}
