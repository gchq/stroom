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

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestAndOrWithoutBrackets {

    /// `and` then `or` with no brackets is found, with the brackets that say how it reads.
    @Test
    void testAndThenOr() {
        final List<String> warnings = AndOrWithoutBrackets.inQuery(
                "from x where a = 1 and b = 2 or c = 3 select a");
        assertThat(warnings).singleElement().asString()
                .contains("'a = 1 and b = 2 or c = 3'")
                .contains("'(a = 1 and b = 2) or c = 3'");
    }

    /// `or` then `and` with no brackets is found too.
    @Test
    void testOrThenAnd() {
        assertThat(AndOrWithoutBrackets.inQuery("from x where a = 1 or b = 2 and c = 3 select a"))
                .singleElement().asString()
                .contains("'a = 1 or (b = 2 and c = 3)'");
    }

    /// Only `and`, only `or`, or brackets that say what is meant, give nothing.
    @Test
    void testNothingFound() {
        assertThat(AndOrWithoutBrackets.inQuery("from x where a = 1 and b = 2 and c = 3 select a")).isEmpty();
        assertThat(AndOrWithoutBrackets.inQuery("from x where a = 1 or b = 2 or c = 3 select a")).isEmpty();
        assertThat(AndOrWithoutBrackets.inQuery("from x where (a = 1 and b = 2) or c = 3 select a")).isEmpty();
        assertThat(AndOrWithoutBrackets.inQuery("from x where a = 1 and (b = 2 or c = 3) select a")).isEmpty();
    }

    /// Each place it happens is found, as in `where` and `having`.
    @Test
    void testEachPlace() {
        assertThat(AndOrWithoutBrackets.inQuery(
                "from x where a = 1 and b = 2 or c = 3 select a, count() as n having n > 1 or n < 5 and n != 3"))
                .hasSize(2);
    }

    /// It is found in an expression, as a column has.
    @Test
    void testExpression() {
        assertThat(AndOrWithoutBrackets.inExpression("if(${a} = 1 and ${b} = 2 or ${c} = 3, 'y', 'n')"))
                .singleElement().asString()
                .contains("'(${a} = 1 and ${b} = 2) or ${c} = 3'");
        assertThat(AndOrWithoutBrackets.inExpression("${a} + 1")).isEmpty();
    }

    /// A character outside the Basic Multilingual Plane, as an emoji, which the lexer counts as one code point but is
    /// two chars, doesn't move the text that is quoted.
    @Test
    void testCharactersOutsideTheBasicPlane() {
        assertThat(AndOrWithoutBrackets.inQuery(
                "from x where m = '😀' and a = 1 or b = 2 select a"))
                .singleElement().asString()
                .contains("'(m = '😀' and a = 1) or b = 2'");
    }

    /// A query that gives a parameter to param() is told apart from one that doesn't.
    @Test
    void testUsesParam() {
        assertThat(AndOrWithoutBrackets.usesParam("from param('DS') select a")).isTrue();
        assertThat(AndOrWithoutBrackets.usesParam("from x where a = PARAM('p') select a")).isTrue();
        assertThat(AndOrWithoutBrackets.usesParam("from x where a = 'param' select a")).isFalse();
        assertThat(AndOrWithoutBrackets.usesParam("from x select a")).isFalse();
        assertThat(AndOrWithoutBrackets.usesParam("from param('DS') selec a")).isFalse();
        // A data source called by another name, as a mistyped param, isn't param().
        assertThat(AndOrWithoutBrackets.usesParam("from parm('DS') select a")).isFalse();
    }

    /// What doesn't read gives nothing, as that is said elsewhere.
    @Test
    void testDoesNotRead() {
        assertThat(AndOrWithoutBrackets.inQuery("from x where and or select")).isEmpty();
        assertThat(AndOrWithoutBrackets.inExpression("if((")).isEmpty();
    }
}
