/*
 * Copyright 2025 Crown Copyright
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

import org.junit.jupiter.api.Test;

import java.text.ParseException;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class TestCase extends AbstractFunctionTest<Case> {
    @Override
    Class<Case> getFunctionType() {
        return Case.class;
    }

    @Override
    Stream<TestCase> getTestCases() {
        return Stream.of(
                TestCase.of(
                        "matchLong",
                        ValLong.create(200),
                        ValLong.create(2),
                        ValLong.create(1),
                        ValLong.create(100),
                        ValLong.create(2),
                        ValLong.create(200),
                        ValLong.create(-1)),
                TestCase.of(
                        "matchString",
                        ValString.create("two"),
                        ValString.create("2"),
                        ValString.create("1"),
                        ValString.create("one"),
                        ValString.create("2"),
                        ValString.create("two"),
                        ValString.create("NO MATCH FOUND")),
                TestCase.of(
                        "matchLongReturnString",
                        ValString.create("two"),
                        ValLong.create(2),
                        ValLong.create(1),
                        ValString.create("one"),
                        ValLong.create(2),
                        ValString.create("two"),
                        ValString.create("NO MATCH FOUND")),
                // A null input matches nothing, so gives what is given otherwise.
                TestCase.of(
                        "nullMatchesNothing",
                        ValString.create("NO MATCH FOUND"),
                        untypedNull(),
                        ValLong.create(1),
                        ValString.create("one"),
                        ValString.create("NO MATCH FOUND")),
                TestCase.of(
                        "matchWithChildFunctions",
                        ValBoolean.TRUE,
                        ValLong.create(1),
                        ValLong.create(1),
                        new True("true"),
                        new False("false")),
                TestCase.of(
                        "otherwiseWithChildFunctions",
                        ValNull.INSTANCE,
                        ValLong.create(2),
                        ValLong.create(1),
                        new True("true"),
                        new Null("null")),
                TestCase.of(
                        "otherwiseNoMatchFound",
                        ValString.create("NO MATCH FOUND"),
                        ValLong.create(4),
                        ValLong.create(1),
                        ValString.create("one"),
                        ValLong.create(2),
                        ValString.create("two"),
                        ValString.create("NO MATCH FOUND"))
        );
    }

    // A test is `=` with the input, so text and a number are refused when the expression is compiled.
    @Test
    void textIsNotComparedWithANumber() {
        final Case function = new Case(ExpressionContext.builder().build(), Case.NAME);
        assertThatThrownBy(() -> function.setParams(new Param[]{
                ValString.create("2"), ValLong.create(1), ValString.create("one"), ValString.create("none")}))
                .isInstanceOf(ParseException.class)
                .hasMessageContaining("Can't compare a string and a long");
    }
}
