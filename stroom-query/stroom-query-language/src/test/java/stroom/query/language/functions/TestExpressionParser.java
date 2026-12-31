/*
 * Copyright 2020 Crown Copyright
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

import io.vavr.Tuple;
import org.assertj.core.api.Assertions;
import org.assertj.core.api.Assumptions;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SuppressWarnings("checkstyle:localvariablename")
class TestExpressionParser extends AbstractExpressionParserTest {

    private static final String CASE_REFUSED = "refused";
    private static final String CASE_ERROR = "error";

    private static final ExpressionContext CASE_CONTEXT = ExpressionContext.builder()
            .dateTimeSettings(DateTimeSettings.builder()
                    .timeZone(UserTimeZone.utc())
                    .referenceTime(Instant.parse("2024-07-01T12:00:00Z").toEpochMilli())
                    .build())
            .build();

    @TestFactory
    Stream<DynamicTest> testBasic() {
        return Stream.of(
                        "1+1",
                        "-1+2",
                        "${val1}",
                        "max(${val1})",
                        "sum(${val1})",
                        "min(round(${val1}, 4))",
                        "min(round(${val1}, P1D))",
                        "min(round(${val1}, 1m))",
                        "ceiling(${val1})",
                        "floor(${val1})",
                        "ceiling(floor(min(round(${val1}, 2))))",
                        "ceiling(floor(min(round(${val1}))))",
                        "max(${val1})-min(${val1})",
                        "max(${val1})/count()",
                        "round(${val1})/(min(${val1})+max(${val1}))",
                        "concat('this is', 'it')",
                        "concat('it\\'s a string', 'with a quote')",
                        "'it\\'s a string'",
                        "50",
                        "stringLength('it\\'s a string')",
                        "shannonEntropy('it\\'s a string')",
                        "upperCase('it\\'s a string')",
                        "lowerCase('it\\'s a string')",
                        "encodeUrl('http://www.example.com')",
                        "decodeUrl('http://www.example.com')",
                        "substring('Hello', 0, 1)",
                        "equals(${val1}, ${val1})",
                        "greaterThan(1, 0)",
                        "lessThan(1, 0)",
                        "greaterThanOrEqualTo(1, 0)",
                        "lessThanOrEqualTo(1, 0)",
                        "1=0",
                        "decode('fred', 'fr.+', 'freda', 'freddy')",
                        "extractHostFromUri('http://www.example.com:1234/this/is/a/path')",
                        "link('title', 'http://www.somehost.com/somepath', 'target')",
                        "dashboard('title', 'someuuid', 'param1=value1')")
                .map(expr ->
                        DynamicTest.dynamicTest(expr, () ->
                                test(expr)));
    }

    @Test
    void testMatch1() {
        createGenerator("match('this', 'this')", (gen, storedValues) -> {
            final Val out = gen.eval(storedValues, null);
            assertThat(out.toBoolean()).isTrue();
        });
    }

    @Test
    void testMatch2() {
        createGenerator("match('this', 'that')", (gen, storedValues) -> {
            final Val out = gen.eval(storedValues, null);
            ValAssertions.valFalse().actual(out);
        });
    }

    @Test
    void testMatch3() {
        compute("match(${val1}, 'this')",
                Val.of("this"),
                ValAssertions.valTrue());
    }

    @Test
    void testMatch4() {
        compute("match(${val1}, 'that')",
                Val.of("this"),
                ValAssertions.valFalse());
    }

    @Test
    void testMatch5() {
        compute("match(${val1}, '[A-F]\\\\d+')",
                Val.of("A123456"),
                ValAssertions.valTrue());
    }

    @Test
    void testTrue() {
        compute("true()",
                ValAssertions.valTrue());
    }

    @Test
    void testFalse() {
        compute("false()",
                ValAssertions.valFalse());
    }

    @Test
    void testNull() {
        compute("null()", ValAssertions.valNull());
    }

    @Test
    void testErr() {
        compute("err()",
                ValAssertions.valErr());
    }

    @Test
    void testNotTrue() {
        compute("not(true())",
                ValAssertions.valFalse());
    }

    @Test
    void testNotFalse() {
        compute("not(false())",
                ValAssertions.valTrue());
    }

    @Test
    void testAnd1() {
        compute("and(false(), false())",
                ValAssertions.valFalse());
    }

    @Test
    void testAnd2() {
        compute("and(false(), true())",
                ValAssertions.valFalse());
    }

    @Test
    void testAnd3() {
        compute("and(true(), true())",
                ValAssertions.valTrue());
    }

    @Test
    void testOr1() {
        compute("or(false(), false())",
                ValAssertions.valFalse());
    }

    @Test
    void testOr2() {
        compute("or(false(), true())",
                ValAssertions.valTrue());
    }

    @Test
    void testOr3() {
        compute("or(true(), true())",
                ValAssertions.valTrue());
    }

    @Test
    void testIf1() {
        compute("if(true(), 'this', 'that')",
                ValAssertions.valString("this"));
    }

    @Test
    void testIf2() {
        compute("if(false(), 'this', 'that')",
                ValAssertions.valString("that"));
    }

    // Text is only read as a boolean by toBoolean().
    @Test
    void testIf3() {
        compute("if(${val1}, 'this', 'that')",
                Val.of("true"),
                out -> assertThat(out).isEqualTo(ValErr.create(
                        "if() takes a boolean, but is given a string. Cast it, as in toBoolean(x)")));
    }

    @Test
    void testIf4() {
        compute("if(toBoolean(${val1}), 'this', 'that')",
                Val.of("false"),
                ValAssertions.valString("that"));
    }

    @Test
    void testIf5() {
        compute("if(match(${val1}, 'foo'), 'this', 'that')",
                Val.of("foo"),
                ValAssertions.valString("this"));
    }

    @Test
    void testIf6() {
        compute("if(match(${val1}, 'foo'), 'this', 'that')",
                Val.of("bar"),
                ValAssertions.valString("that"));
    }

    @Test
    void testNotIf() {
        compute("if(not(${val1}), 'this', 'that')",
                Val.of(ValBoolean.FALSE),
                ValAssertions.valString("this"));
    }

    @Test
    void testIf_nullHandling() {
        // A null condition is not true, so if() gives its other value.
        compute("if(${val1}=1, true(), false())",
                Val.of(ValNull.INSTANCE),
                ValAssertions.valFalse());
    }

    @Test
    void testReplace1() {
        compute("replace('this', 'is', 'at')",
                Val.of(3D),
                ValAssertions.valString("that"));
    }

    @Test
    void testReplace2() {
        compute("replace(${val1}, 'is', 'at')",
                Val.of("this"),
                ValAssertions.valString("that"));
    }

    @Test
    void testConcat1() {
        compute("concat('this', ' is ', 'it')",
                Val.of(3D),
                ValAssertions.valString("this is it"));
    }


    @Test
    void testConcat1Plus() {
        compute("'this'+' is '+'it'",
                Val.of(3D),
                ValAssertions.valString("this is it"));
    }

    @Test
    void testConcat2() {
        compute("concat(${val1}, ' is ', 'it')",
                Val.of("this"),
                ValAssertions.valString("this is it"));
    }

    @Test
    void testConcatSingle1() {
        compute("concat(${val1})",
                Val.of("this"),
                ValAssertions.valString("this"));
    }

    @Test
    void testConcatSingle2() {
        compute("concat('hello')",
                Val.of("this"),
                ValAssertions.valString("hello"));
    }

    @Test
    void testConcatNUll() {
        compute("concat(${val1}, ${val2})",
                2,
                Val.of(ValNull.INSTANCE, ValNull.INSTANCE),
                ValAssertions.valString(""));
    }

    @Test
    void testConcatNullPlus1() {
        compute("${val1}+${val2}",
                2,
                Val.of(ValNull.INSTANCE, ValNull.INSTANCE),
                ValAssertions.valNull());
    }

    // Text joined to a null is null, as concat() is for leaving nulls out.
    @Test
    void testConcatNullPlus2() {
        compute("${val1}+${val2}+'test'",
                2,
                Val.of(ValNull.INSTANCE, ValNull.INSTANCE),
                ValAssertions.valNull());
    }

    @Test
    void testConcatNullPlus3() {
        compute("concat(${val1}, ${val2}, '')",
                2,
                Val.of(ValNull.INSTANCE, ValNull.INSTANCE),
                ValAssertions.valString(""));
    }

    @Test
    void testConcatBooleanPlus1() {
        compute("${val1}+${val2}",
                2,
                Val.of(ValBoolean.TRUE, ValBoolean.TRUE),
                out -> assertThat(out).isEqualTo(ValErr.create("Expected a number but got 'true'")));
    }

    @Test
    void testConcatBooleanPlus2() {
        compute("${val1}+${val2}+''",
                2,
                Val.of(ValBoolean.TRUE, ValBoolean.TRUE),
                out -> assertThat(out).isEqualTo(ValErr.create("Expected a number but got 'true'")));
    }

    @Test
    void testConcatBooleanPlus3() {
        compute("${val1}+${val2}+'test'",
                2,
                Val.of(ValBoolean.TRUE, ValBoolean.TRUE),
                out -> assertThat(out).isEqualTo(ValErr.create("Expected a number but got 'true'")));
    }

    @Test
    void testConcatBooleanPlus4() {
        compute("${val1}+'test'+${val2}",
                2,
                Val.of(ValBoolean.TRUE, ValBoolean.TRUE),
                out -> assertThat(out).isEqualTo(ValErr.create("'+' joins text only to text. Use concat(), which joins values of any type, or cast the text, as in toLong(x)")));
    }


    @Test
    void testStaticString1() {
        compute("'hello'",
                Val.of("this"),
                ValAssertions.valString("hello"));
    }

    @Test
    void testStaticString2() {
        compute("'[Click Here](http://www.somehost.com/somepath){DIALOG}'",
                Val.of("this"),
                ValAssertions.valString("[Click Here](http://www.somehost.com/somepath){DIALOG}"));
    }

    @Test
    void testStaticNumber() {
        compute("50",
                Val.of("this"),
                ValAssertions.valLong(50));
    }

    @Test
    void testStringLength1() {
        compute("stringLength(${val1})",
                Val.of("this"),
                ValAssertions.valInteger(4));
    }

    @Test
    void testShannonEntropy() {
        compute("shannonEntropy(${val1})",
                Val.of("password"),
                out -> assertThat(out.toDouble()).isCloseTo(2.75, Offset.offset(0.0001)));
    }

    @Test
    void testShannonEntropy_null() {
        compute("shannonEntropy(${val1})",
                Val.of(ValNull.INSTANCE),
                ValAssertions.valNull());
    }

    @Test
    void testShannonEntropy_error() {
        compute("shannonEntropy(${val1})",
                Val.of(ValErr.create("Some error")),
                ValAssertions.valErrContainsIgnoreCase("Some error"));
    }

    @Test
    void testShannonEntropy_threshold() {
        compute("shannonEntropy(lowerCase(${val1})) > 3.5",
                Val.of("aGVsbG8gd29ybGQgdGhpcyBpcyBiYXNlNjQ="),
                ValAssertions.valTrue());
        compute("shannonEntropy(lowerCase(${val1})) > 3.5",
                Val.of("google"),
                ValAssertions.valFalse());
    }

    @Test
    void testSubstring1() {
        compute("substring(${val1}, 1, 2)",
                Val.of("this"),
                ValAssertions.valString("h"));
    }

    @Test
    void testSubstring3() {
        compute("substring(${val1}, 2, 99)",
                Val.of("his"),
                ValAssertions.valString("s"));
    }

    @Test
    void testSubstring4() {
        compute("substring(${val1}, 1+1, 99-1)",
                Val.of("his"),
                ValAssertions.valString("s"));
    }

    @Test
    void testSubstring5() {
        compute("substring(${val1}, 2+5, 99-1)",
                Val.of("his"),
                ValAssertions.valStringEmpty());
    }

    @Test
    void testSubstringBefore1() {
        compute("substringBefore(${val1}, '-')",
                Val.of("aa-bb"),
                ValAssertions.valString("aa"));
    }

    @Test
    void testSubstringBefore2() {
        compute("substringBefore(${val1}, 'a')",
                Val.of("aa-bb"),
                ValAssertions.valStringEmpty());
    }

    @Test
    void testSubstringBefore3() {
        compute("substringBefore(${val1}, 'b')",
                Val.of("aa-bb"),
                ValAssertions.valString("aa-"));
    }

    @Test
    void testSubstringBefore4() {
        compute("substringBefore(${val1}, 'q')",
                Val.of("aa-bb"),
                ValAssertions.valStringEmpty());
    }

    @Test
    void testSubstringAfter1() {
        compute("substringAfter(${val1}, '-')",
                Val.of("aa-bb"),
                ValAssertions.valString("bb"));
    }

    @Test
    void testSubstringAfter2() {
        compute("substringAfter(${val1}, 'a')",
                Val.of("aa-bb"),
                ValAssertions.valString("a-bb"));
    }

    @Test
    void testSubstringAfter3() {
        compute("substringAfter(${val1}, 'b')",
                Val.of("aa-bb"),
                ValAssertions.valString("b"));
    }

    @Test
    void testSubstringAfter4() {
        compute("substringAfter(${val1}, 'q')",
                Val.of("aa-bb"),
                ValAssertions.valStringEmpty());
    }

    @Test
    void testIndexOf() {
        compute("indexOf(${val1}, '-')",
                Val.of("aa-bb"),
                ValAssertions.valInteger(2));
    }

    @Test
    void testIndexOf1() {
        compute("substring(${val1}, indexOf(${val1}, '-'), stringLength(${val1}))",
                Val.of("aa-bb"),
                ValAssertions.valString("-bb"));
    }

    @Test
    void testIndexOf2() {
        compute("substring(${val1}, indexOf(${val1}, 'a'), stringLength(${val1}))",
                Val.of("aa-bb"),
                ValAssertions.valString("aa-bb"));
    }

    @Test
    void testIndexOf3() {
        compute("substring(${val1}, indexOf(${val1}, 'b'), stringLength(${val1}))",
                Val.of("aa-bb"),
                ValAssertions.valString("bb"));
    }

    @Test
    void testIndexOf4() {
        compute("substring(${val1}, indexOf(${val1}, 'q'), stringLength(${val1}))",
                Val.of("aa-bb"),
                ValAssertions.valString(""));
    }

    @Test
    void testLastIndexOf1() {
        compute("substring(${val1}, lastIndexOf(${val1}, '-'), stringLength(${val1}))",
                Val.of("aa-bb"),
                ValAssertions.valString("-bb"));
    }

    @Test
    void testLastIndexOf2() {
        compute("substring(${val1}, lastIndexOf(${val1}, 'a'), stringLength(${val1}))",
                Val.of("aa-bb"),
                ValAssertions.valString("a-bb"));
    }

    @Test
    void testLastIndexOf3() {
        compute("substring(${val1}, lastIndexOf(${val1}, 'b'), stringLength(${val1}))",
                Val.of("aa-bb"),
                ValAssertions.valString("b"));
    }

    @Test
    void testLastIndexOf4() {
        compute("substring(${val1}, lastIndexOf(${val1}, 'q'), stringLength(${val1}))",
                Val.of("aa-bb"),
                ValAssertions.valStringEmpty());
    }

    @Test
    void testDecode1() {
        compute("decode(${val1}, 'hullo', 'hello', 'goodbye')",
                Val.of("hullo"),
                ValAssertions.valString("hello"));
    }

    @Test
    void testDecode2() {
        compute("decode(${val1}, 'h.+o', 'hello', 'goodbye')",
                Val.of("hullo"),
                ValAssertions.valString("hello"));
    }

    @Test
    void testInclude1() {
        compute("include(${val1}, 'this', 'that')",
                Val.of("this"),
                ValAssertions.valString("this"));
    }

    @Test
    void testInclude2() {
        compute("include(${val1}, 'this', 'that')",
                Val.of("that"),
                ValAssertions.valString("that"));
    }

    @Test
    void testInclude3() {
        compute("include(${val1}, 'this', 'that')",
                Val.of("other"),
                ValAssertions.valNull());
    }

    @Test
    void testExclude1() {
        compute("exclude(${val1}, 'this', 'that')",
                Val.of("this"),
                ValAssertions.valNull());
    }

    @Test
    void testExclude2() {
        compute("exclude(${val1}, 'this', 'that')",
                Val.of("that"),
                ValAssertions.valNull());
    }

    @Test
    void testExclude3() {
        compute("exclude(${val1}, 'this', 'that')",
                Val.of("other"),
                ValAssertions.valString("other"));
    }

    @Test
    void testEncodeUrl() {
        compute("encodeUrl('https://www.somesite.com:8080/this/path?query=string')",
                Val.of(""),
                ValAssertions.valString(
                        "https%3A%2F%2Fwww.somesite.com%3A8080%2Fthis%2Fpath%3Fquery%3Dstring"));
    }

    @Test
    void testDecodeUrl() {
        compute("decodeUrl('https%3A%2F%2Fwww.somesite.com%3A8080%2Fthis%2Fpath%3Fquery%3Dstring')",
                Val.of(""),
                ValAssertions.valString("https://www.somesite.com:8080/this/path?query=string"));
    }

    @Test
    void testEquals1() {
        compute("equals(${val1}, 'plop')",
                Val.of("plop"),
                ValAssertions.valTrue());
    }

    @Test
    void testEquals2() {
        compute("equals(${val1}, ${val1})",
                Val.of("plop"),
                ValAssertions.valTrue());
    }

    @Test
    void testEquals3() {
        compute("equals(${val1}, 'plip')",
                Val.of("plop"),
                ValAssertions.valFalse());
    }

    @Test
    void testEquals4() {
        compute("equals(${val1}, ${val2})", 2, Val.of("plop", "plip"),
                ValAssertions.valFalse());
    }

    @Test
    void testEquals5() {
        compute("equals(${val1}, ${val2})", 2, Val.of("plop", "plop"),
                ValAssertions.valTrue());
    }

    @Test
    void testEquals6() {
        compute("${val1}=${val2}", 2, Val.of("plop", "plop"),
                ValAssertions.valTrue());
    }

    @Test
    void testEqualsNull1() {
        // A comparison with a null value is null.
        compute("${val1}=${val2}",
                2,
                Val.of(ValNull.INSTANCE, ValString.create("plop")),
                ValAssertions.valNull());
    }

    @Test
    void testEqualsNull2() {
        compute("${val1}=${val2}",
                2,
                Val.of(ValNull.INSTANCE, ValNull.INSTANCE),
                ValAssertions.valNull());
    }

    @Test
    void testEqualsNull3() {
        // A comparison with a written null is always null, so is refused, with the test to use instead.
        assertThatThrownBy(() -> compute("${val1}=null()",
                Val.of(ValNull.INSTANCE),
                ValAssertions.valNull()))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining("Ask whether a value is null with x is null, or isNull(x)");
    }

    @Test
    void testEqualsNull4() {
        // A null condition is not true, so if() gives its other value.
        compute("if(${val1}=${val2}, true(), false())",
                2,
                Val.of(ValNull.INSTANCE, ValString.create("plop")),
                ValAssertions.valFalse());
    }

    @Test
    void testIsNull1() {
        compute("isNull(${val1})",
                Val.of(ValNull.INSTANCE),
                ValAssertions.valTrue());
    }

    @Test
    void testIsNull2() {
        compute("isNull(${val1})",
                Val.of("plop"),
                ValAssertions.valFalse());
    }

    @Test
    void testIsNull3() {
        compute("isNull(null())",
                Val.of("plop"),
                ValAssertions.valTrue());
    }

    @Test
    void testIsNull4() {
        compute("if(isNull(${val1}), true(), false())",
                Val.of(ValNull.INSTANCE),
                ValAssertions.valTrue());
    }

    @Test
    void testLessThan1() {
        compute("lessThan(1, 0)", 2, ValAssertions.valFalse());
    }

    @Test
    void testLessThan2() {
        compute("lessThan(1, 1)", 2, ValAssertions.valFalse());
    }

    @Test
    void testLessThan3() {
        compute("lessThan(${val1}, ${val2})",
                2,
                Val.of(1D, 2D),
                ValAssertions.valTrue());
    }

    @Test
    void testLessThan4() {
        compute("lessThan(${val1}, ${val2})",
                2,
                Val.of("fred", "fred"),
                ValAssertions.valFalse());
    }

    @Test
    void testLessThan5() {
        compute("lessThan(${val1}, ${val2})",
                2,
                Val.of("fred", "fred1"),
                ValAssertions.valTrue());
    }

    @Test
    void testLessThan6() {
        compute("lessThan(${val1}, ${val2})",
                2,
                Val.of("fred1", "fred"),
                ValAssertions.valFalse());
    }

    @Test
    void testLessThanOrEqualTo1() {
        compute("lessThanOrEqualTo(1, 0)",
                2,
                ValAssertions.valFalse());
    }

    @Test
    void testLessThanOrEqualTo2() {
        compute("lessThanOrEqualTo(1, 1)",
                2,
                ValAssertions.valTrue());
    }

    @Test
    void testLessThanOrEqualTo3() {
        compute("lessThanOrEqualTo(${val1}, ${val2})",
                2,
                Val.of(1D, 2D),
                ValAssertions.valTrue());
    }

    @Test
    void testLessThanOrEqualTo3_mk2() {
        compute("(${val1}<=${val2})",
                2,
                Val.of(1D, 2D),
                ValAssertions.valTrue());
    }

    @Test
    void testLessThanOrEqualTo4() {
        compute("lessThanOrEqualTo(${val1}, ${val2})",
                2,
                Val.of("fred", "fred"),
                ValAssertions.valTrue());
    }

    @Test
    void testLessThanOrEqualTo5() {
        compute("lessThanOrEqualTo(${val1}, ${val2})",
                2,
                Val.of("fred", "fred1"),
                ValAssertions.valTrue());
    }

    @Test
    void testLessThanOrEqualTo6() {
        compute("lessThanOrEqualTo(${val1}, ${val2})",
                2,
                Val.of("fred1", "fred"),
                ValAssertions.valFalse());
    }

    @Test
    void testGreaterThanOrEqualTo1() {
        compute("greaterThanOrEqualTo(${val1}, ${val2})",
                2,
                Val.of(2D, 1D),
                ValAssertions.valTrue());
    }

    @Test
    void testGreaterThanOrEqualTo1_mk2() {
        compute("(${val1}>=${val2})",
                2,
                Val.of(2D, 1D),
                ValAssertions.valTrue());
    }

    @TestFactory
    Stream<DynamicTest> testBooleanExpressions() {
        final ValBoolean vTrue = ValBoolean.TRUE;
        final ValBoolean vFals = ValBoolean.FALSE; // intentional typo to keep var name length consistent
        final ValNull vNull = ValNull.INSTANCE;
        final ValErr vEror = ValErr.create("Expecting an error"); // intentional typo to keep var name length consistent

        final ValLong vLng0 = ValLong.create(0L);
        final ValLong vLng1 = ValLong.create(1L);
        final ValLong vLng2 = ValLong.create(2L);

        final ValInteger vInt0 = ValInteger.create(0);
        final ValInteger vInt1 = ValInteger.create(1);
        final ValInteger vInt2 = ValInteger.create(2);

        final ValDouble vDbl0 = ValDouble.create(0);
        final ValDouble vDbl1 = ValDouble.create(1);
        final ValDouble vDbl2 = ValDouble.create(2);

        final ValString vStr1 = ValString.create("1");
        final ValString vStr2 = ValString.create("2");
        final ValString vStrA = ValString.create("AAA");
        final ValString vStrB = ValString.create("BBB");
        final ValString vStra = ValString.create("aaa");
        final ValString vStrT = ValString.create("true");
        final ValString vStrF = ValString.create("false");
        final ValString vStr_ = ValString.EMPTY;

        // Don't use List.of() as there are so many varargs it kills IJ performance.
        // A null gives null, values of two kinds an error, and booleans have no order.
        final QuadList<Val, String, Val, Val> testCases = new QuadList<>();

        // null/error, equals
        testCases.add(vNull, "=", vNull, vNull);
        testCases.add(vNull, "=", vEror, vEror);
        testCases.add(vEror, "=", vEror, vEror);

        // booleans, equals
        testCases.add(vTrue, "=", vTrue, vTrue);
        testCases.add(vFals, "=", vFals, vTrue);
        testCases.add(vTrue, "=", vFals, vFals);

        // longs, equals
        testCases.add(vLng1, "=", vNull, vNull);
        testCases.add(vNull, "=", vLng1, vNull);
        testCases.add(vLng1, "=", vLng1, vTrue);
        testCases.add(vLng1, "=", vLng2, vFals);
        testCases.add(vLng1, "=", vTrue, vEror);
        testCases.add(vLng1, "=", vFals, vEror);

        // integers, equals
        testCases.add(vInt1, "=", vNull, vNull);
        testCases.add(vNull, "=", vInt1, vNull);
        testCases.add(vInt1, "=", vInt1, vTrue);
        testCases.add(vInt1, "=", vInt2, vFals);
        testCases.add(vInt1, "=", vTrue, vEror);
        testCases.add(vInt1, "=", vFals, vEror);

        // doubles, equals
        testCases.add(vDbl1, "=", vNull, vNull);
        testCases.add(vNull, "=", vDbl1, vNull);
        testCases.add(vDbl1, "=", vDbl1, vTrue);
        testCases.add(vDbl1, "=", vDbl2, vFals);
        testCases.add(vDbl1, "=", vTrue, vEror);
        testCases.add(vDbl1, "=", vFals, vEror);

        // strings, equals
        testCases.add(vStrA, "=", vNull, vNull);
        testCases.add(vNull, "=", vStrA, vNull);
        testCases.add(vStrA, "=", vStrA, vTrue);
        testCases.add(vStrA, "=", vStrB, vFals);
        testCases.add(vStrA, "=", vTrue, vEror);
        testCases.add(vStrA, "=", vFals, vEror);
        testCases.add(vStrA, "=", vStra, vFals);

        // mixed types, equals
        testCases.add(vLng1, "=", vStr1, vEror);
        testCases.add(vDbl1, "=", vStr1, vEror);
        testCases.add(vLng1, "=", vTrue, vEror);
        testCases.add(vInt1, "=", vTrue, vEror);
        testCases.add(vDbl1, "=", vTrue, vEror);
        testCases.add(vLng0, "=", vFals, vEror);
        testCases.add(vInt0, "=", vFals, vEror);
        testCases.add(vDbl0, "=", vFals, vEror);
        testCases.add(vDbl1, "=", vLng1, vTrue);
        testCases.add(vStrT, "=", vTrue, vEror);
        testCases.add(vStrF, "=", vFals, vEror);

        // null/error, equals
        testCases.add(vNull, ">", vNull, vNull);
        testCases.add(vNull, ">", vEror, vEror);
        testCases.add(vEror, ">", vEror, vEror);

        // booleans, greater than
        testCases.add(vTrue, ">", vTrue, vEror);
        testCases.add(vFals, ">", vFals, vEror);
        testCases.add(vTrue, ">", vFals, vEror);

        // longs, greater than
        testCases.add(vLng1, ">", vNull, vNull);
        testCases.add(vNull, ">", vLng1, vNull);
        testCases.add(vLng1, ">", vLng1, vFals);
        testCases.add(vLng1, ">", vLng2, vFals);
        testCases.add(vLng2, ">", vLng1, vTrue);
        testCases.add(vLng1, ">", vTrue, vEror);
        testCases.add(vLng2, ">", vDbl1, vTrue);
        testCases.add(vLng2, ">", vStr1, vEror);

        // longs, greater than
        testCases.add(vInt1, ">", vNull, vNull);
        testCases.add(vNull, ">", vInt1, vNull);
        testCases.add(vInt1, ">", vInt1, vFals);
        testCases.add(vInt1, ">", vInt2, vFals);
        testCases.add(vInt2, ">", vInt1, vTrue);
        testCases.add(vInt1, ">", vTrue, vEror);
        testCases.add(vInt2, ">", vDbl1, vTrue);
        testCases.add(vInt2, ">", vStr1, vEror);

        // doubles, greater than
        testCases.add(vDbl1, ">", vNull, vNull);
        testCases.add(vNull, ">", vDbl1, vNull);
        testCases.add(vDbl1, ">", vDbl1, vFals);
        testCases.add(vDbl1, ">", vDbl2, vFals);
        testCases.add(vDbl2, ">", vDbl1, vTrue);
        testCases.add(vDbl1, ">", vTrue, vEror);
        testCases.add(vDbl2, ">", vDbl1, vTrue);
        testCases.add(vDbl2, ">", vStr1, vEror);

        // strings, greater than
        testCases.add(vStrA, ">", vStrA, vFals);
        testCases.add(vStrA, ">", vStrB, vFals);
        testCases.add(vStrB, ">", vStrA, vTrue);
        testCases.add(vStrA, ">", vStr_, vTrue);
        testCases.add(vStrA, ">", vStr1, vTrue);
        testCases.add(vStrA, ">", vNull, vNull);
        testCases.add(vStrA, ">", vStra, vFals);
        testCases.add(vStra, ">", vStrA, vTrue);

        // null/error, equals
        testCases.add(vNull, ">=", vNull, vNull);
        testCases.add(vNull, ">=", vEror, vEror);
        testCases.add(vEror, ">=", vEror, vEror);

        // booleans, greater than or equal to
        testCases.add(vNull, ">=", vNull, vNull);
        testCases.add(vTrue, ">=", vTrue, vEror);
        testCases.add(vFals, ">=", vFals, vEror);
        testCases.add(vTrue, ">=", vFals, vEror);
        testCases.add(vFals, ">=", vTrue, vEror);

        // longs, greater than or equal to
        testCases.add(vLng1, ">=", vNull, vNull);
        testCases.add(vNull, ">=", vLng1, vNull);
        testCases.add(vLng1, ">=", vLng1, vTrue);
        testCases.add(vLng1, ">=", vLng2, vFals);
        testCases.add(vLng2, ">=", vLng1, vTrue);
        testCases.add(vLng1, ">=", vTrue, vEror);
        testCases.add(vLng2, ">=", vDbl1, vTrue);
        testCases.add(vLng2, ">=", vStr1, vEror);

        // integers, greater than or equal to
        testCases.add(vInt1, ">=", vNull, vNull);
        testCases.add(vNull, ">=", vInt1, vNull);
        testCases.add(vInt1, ">=", vInt1, vTrue);
        testCases.add(vInt1, ">=", vInt2, vFals);
        testCases.add(vInt2, ">=", vInt1, vTrue);
        testCases.add(vInt1, ">=", vTrue, vEror);
        testCases.add(vInt2, ">=", vDbl1, vTrue);
        testCases.add(vInt2, ">=", vStr1, vEror);

        // doubles, greater than or equal to
        testCases.add(vDbl1, ">=", vNull, vNull);
        testCases.add(vNull, ">=", vDbl1, vNull);
        testCases.add(vDbl1, ">=", vDbl1, vTrue);
        testCases.add(vDbl1, ">=", vDbl2, vFals);
        testCases.add(vDbl2, ">=", vDbl1, vTrue);
        testCases.add(vDbl1, ">=", vTrue, vEror);
        testCases.add(vDbl2, ">=", vDbl1, vTrue);
        testCases.add(vDbl2, ">=", vStr1, vEror);

        // strings, greater than or equal to
        testCases.add(vStrA, ">=", vStrA, vTrue);
        testCases.add(vStrA, ">=", vStrB, vFals);
        testCases.add(vStrB, ">=", vStrA, vTrue);
        testCases.add(vStrA, ">=", vStr_, vTrue);
        testCases.add(vStrA, ">=", vStr1, vTrue);
        testCases.add(vStrA, ">=", vNull, vNull);

        // null/error, equals
        testCases.add(vNull, "<", vNull, vNull);
        testCases.add(vNull, "<", vEror, vEror);
        testCases.add(vEror, "<", vEror, vEror);

        // booleans, less than
        testCases.add(vTrue, "<", vTrue, vEror);
        testCases.add(vFals, "<", vFals, vEror);
        testCases.add(vTrue, "<", vFals, vEror);
        testCases.add(vFals, "<", vTrue, vEror);

        // longs, less than
        testCases.add(vLng1, "<", vNull, vNull);
        testCases.add(vNull, "<", vLng1, vNull);
        testCases.add(vLng1, "<", vLng1, vFals);
        testCases.add(vLng1, "<", vLng2, vTrue);
        testCases.add(vLng2, "<", vLng1, vFals);
        testCases.add(vLng1, "<", vTrue, vEror);
        testCases.add(vLng2, "<", vDbl1, vFals);
        testCases.add(vLng2, "<", vStr1, vEror);

        // integers, less than
        testCases.add(vInt1, "<", vNull, vNull);
        testCases.add(vNull, "<", vInt1, vNull);
        testCases.add(vInt1, "<", vInt1, vFals);
        testCases.add(vInt1, "<", vInt2, vTrue);
        testCases.add(vInt2, "<", vInt1, vFals);
        testCases.add(vInt1, "<", vTrue, vEror);
        testCases.add(vInt2, "<", vDbl1, vFals);
        testCases.add(vInt2, "<", vStr1, vEror);

        // doubles, less than
        testCases.add(vDbl1, "<", vNull, vNull);
        testCases.add(vNull, "<", vDbl1, vNull);
        testCases.add(vDbl1, "<", vDbl1, vFals);
        testCases.add(vDbl1, "<", vDbl2, vTrue);
        testCases.add(vDbl2, "<", vDbl1, vFals);
        testCases.add(vDbl1, "<", vTrue, vEror);
        testCases.add(vDbl2, "<", vDbl1, vFals);
        testCases.add(vDbl2, "<", vStr1, vEror);

        // strings, less than
        testCases.add(vStrA, "<", vStrA, vFals);
        testCases.add(vStrA, "<", vStrB, vTrue);
        testCases.add(vStrB, "<", vStrA, vFals);
        testCases.add(vStrA, "<", vStr_, vFals);
        testCases.add(vStrA, "<", vStr1, vFals);
        testCases.add(vStrA, "<", vNull, vNull);

        // null/error, equals
        testCases.add(vNull, "<=", vNull, vNull);
        testCases.add(vNull, "<=", vEror, vEror);
        testCases.add(vEror, "<=", vEror, vEror);

        // booleans, less than or equal to
        testCases.add(vTrue, "<=", vTrue, vEror);
        testCases.add(vFals, "<=", vFals, vEror);
        testCases.add(vTrue, "<=", vFals, vEror);
        testCases.add(vFals, "<=", vTrue, vEror);

        // longs, less than or equal to
        testCases.add(vLng1, "<=", vNull, vNull);
        testCases.add(vNull, "<=", vLng1, vNull);
        testCases.add(vLng1, "<=", vLng1, vTrue);
        testCases.add(vLng1, "<=", vLng2, vTrue);
        testCases.add(vLng2, "<=", vLng1, vFals);
        testCases.add(vLng1, "<=", vTrue, vEror);
        testCases.add(vLng2, "<=", vDbl1, vFals);
        testCases.add(vDbl1, "<=", vLng2, vTrue);
        testCases.add(vLng2, "<=", vStr1, vEror);

        // integers, less than or equal to
        testCases.add(vInt1, "<=", vNull, vNull);
        testCases.add(vNull, "<=", vInt1, vNull);
        testCases.add(vInt1, "<=", vInt1, vTrue);
        testCases.add(vInt1, "<=", vInt2, vTrue);
        testCases.add(vInt2, "<=", vInt1, vFals);
        testCases.add(vInt1, "<=", vTrue, vEror);
        testCases.add(vInt2, "<=", vDbl1, vFals);
        testCases.add(vInt1, "<=", vDbl2, vTrue);
        testCases.add(vInt2, "<=", vStr1, vEror);
        testCases.add(vInt1, "<=", vStr2, vEror);

        // doubles, less than or equal to
        testCases.add(vDbl1, "<=", vNull, vNull);
        testCases.add(vNull, "<=", vDbl1, vNull);
        testCases.add(vDbl1, "<=", vDbl1, vTrue);
        testCases.add(vDbl1, "<=", vDbl2, vTrue);
        testCases.add(vDbl2, "<=", vDbl1, vFals);
        testCases.add(vDbl1, "<=", vTrue, vEror);
        testCases.add(vDbl2, "<=", vStr1, vEror);
        testCases.add(vDbl1, "<=", vStr2, vEror);

        // strings, less than or equal to
        testCases.add(vStrA, "<=", vStrA, vTrue);
        testCases.add(vStrA, "<=", vStrB, vTrue);
        testCases.add(vStrB, "<=", vStrA, vFals);
        testCases.add(vStrA, "<=", vStr_, vFals);
        testCases.add(vStrA, "<=", vStr1, vFals);
        testCases.add(vStrA, "<=", vNull, vNull);

        return testCases.stream()
                .map(tuple4 -> {
                    final Val val1 = tuple4._1;
                    final String operator = tuple4._2;
                    final Val val2 = tuple4._3;
                    final Val expectedOutput = tuple4._4;

                    return DynamicTest.dynamicTest(
                            String.join(
                                    ", ",
                                    valToString(val1),
                                    operator,
                                    valToString(val2),
                                    valToString(expectedOutput)),
                            () ->
                                    assertBooleanExpression(val1, operator, val2, expectedOutput));
                });
    }

    @Test
    void testSubstring2() {
        compute("substring(${val1}, 0, 99)",
                Val.of("this"),
                ValAssertions.valString("this"));
    }

    @Test
    void testContains() {
        compute("contains(${val1}, ${val2})", Val.of("foobar", "foo"), ValAssertions.valTrue());
    }

    @Test
    void testHash_static1() {
        compute("hash('foo')",
                null,
                ValAssertions.valString(
                        "2c26b46b68ffc68ff99b453c1d30413413422d706483bfa0f98a5e886266e7ae"));
    }

    @Test
    void testHash_static2() {
        compute("hash('foo', 'MD5')",
                null,
                ValAssertions.valString(
                        "acbd18db4cc2f85cedef654fccc4a4d8"));
    }

    @Test
    void testHash_static3() {
        compute("hash('foo', 'MD5', 'some salt')",
                null,
                ValAssertions.valString(
                        "c58c215b43ef3b3480c0d0f770ec1b57"));
    }

    @Test
    void testHash1() {
        compute("hash(${val1})",
                Val.of("test"),
                ValAssertions.valString(
                        "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"));
    }

    @Test
    void testHash2() {
        compute("hash(${val1}, ${val2})",
                Val.of("test", "SHA-512"),
                ValAssertions.valString(
                        "ee26b0dd4af7e749aa1a8ee3c10ae9923f618980772e473f8819a5d4940e0db27ac185f8a0e1d5f84f88bc887fd67b143732c304cc5fa9ad8e6f57f50028a8ff"));
    }

    @Test
    void testHash3() {
        compute("hash(${val1}, ${val2}, ${val3})",
                Val.of("test", "SHA-512", "mysalt"),
                ValAssertions.valString(
                        "af2910d4d8acf3fcf9683d3ca4425327cb1b4b48bc690f566e27b0e0144c17af82066cf6af14d3a30312ed9df671e0e24b1c66ed3973d1a7836899d75c4d6bb8"));
    }

    @Test
    void testHash4() {
        compute("hash(${val1})",
                Val.of(123),
                ValAssertions.valString(
                        "a665a45920422f9d417e4867efdc4fb8a04a1f3fff1fa07e998e86f7f7a27ae3"));
    }

    @Test
    void testHash5() {
        compute("hash(${val1}, ${val2}, ${val3})",
                Val.of(ValLong.create(123), ValString.create("SHA-256"), ValLong.create(456)),
                ValAssertions.valString(
                        "c1cf024576e9c756b252bd5035efc64c72c17affe236909ded190d266a5bfdf1"));
    }

    @Test
    void testHash6() {
        compute("hash(${val1})",
                Val.of(ValErr.create("bad things happened")),
                ValAssertions.valErrContainsIgnoreCase("bad things"));
    }

    @Test
    void testHash7() {
        compute("hash(${val1}, ${val2})",
                Val.of("test", "BAD ALGO"),
                ValAssertions.valErrContainsIgnoreCase("BAD ALGO", "digest"));
    }

    @Test
    void testHash8() {
        Assertions.assertThatThrownBy(() -> {
            compute("hash()",
                    null,
                    null);
        }).isInstanceOf(TokenException.class);
    }

    @Test
    void testHash9() {
        Assertions.assertThatThrownBy(() -> {
            compute("hash(${val1}, ${val2}, ${val3}, ${val4)",
                    Val.of("test", "SHA-512", "mysalt", "BAD PARAM"),
                    null);
        }).isInstanceOf(TokenException.class);
    }

    @Test
    void testHash10() {
        compute("hash(${val1}, concat('SHA-', ${val2}))",
                Val.of(ValString.create("test"), ValLong.create(256)),
                ValAssertions.valString(
                        "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"));
    }

    @Test
    void testHash11() {
        compute("hash(${val1}, 'MD5', ${val2})",
                Val.of("test", "mysalt"),
                ValAssertions.valString(
                        "ea43fd72fb05dd2cb8e186abd56afc47"));
    }

    @Test
    void testHash12() {
        compute("hash(${val1}, ${val2}, 'mysalt')",
                Val.of("test", "MD5"),
                ValAssertions.valString(
                        "ea43fd72fb05dd2cb8e186abd56afc47"));
    }

    @Test
    void testJoining1() {
        createGenerator("joining(${val1}, ',')", (gen, storedValues) -> {
            gen.set(Val.of("one"), storedValues);
            gen.set(Val.of("two"), storedValues);
            gen.set(Val.of("three"), storedValues);

            final Val out = gen.eval(storedValues, null);
            ValAssertions.valString("one,two,three").actual(out);
        });
    }

    @Test
    void testJoining2() {
        createGenerator("joining(${val1})", (gen, storedValues) -> {
            gen.set(Val.of("one"), storedValues);
            gen.set(Val.of("two"), storedValues);
            gen.set(Val.of("three"), storedValues);

            final Val out = gen.eval(storedValues, null);
            ValAssertions.valString("onetwothree").actual(out);
        });
    }

    @Test
    void testCount() {
        createGenerator("count()", (gen, storedValues) -> {
            gen.set(Val.of(122D), storedValues);
            gen.set(Val.of(133D), storedValues);

            Val out = gen.eval(storedValues, null);
            ValAssertions.valLong(2).actual(out);

            gen.set(Val.of(11D), storedValues);
            gen.set(Val.of(122D), storedValues);

            out = gen.eval(storedValues, null);
            ValAssertions.valLong(4).actual(out);
        });
    }

    @Test
    void testCountGroups() {
        createGenerator("countGroups()", (gen, storedValues) -> {
            gen.set(Val.of(122D), storedValues);
            gen.set(Val.of(133D), storedValues);

            final Supplier<ChildData> childDataSupplier =
                    createChildDataSupplier(List.of(storedValues, storedValues));

            final Val out = gen.eval(storedValues, childDataSupplier);
            ValAssertions.valLong(2).actual(out);
        });
    }

    @Test
    void testCountUnique() {
        createGenerator("countUnique(${val1})", (gen, storedValues) -> {
            gen.set(Val.of(122D), storedValues);
            gen.set(Val.of(133D), storedValues);

            Val out = gen.eval(storedValues, null);
            ValAssertions.valInteger(2).actual(out);

            gen.set(Val.of(11D), storedValues);
            gen.set(Val.of(122D), storedValues);

            out = gen.eval(storedValues, null);
            ValAssertions.valInteger(3).actual(out);
        });
    }

    // Numbers that are equal are one value, whatever their types, as they are one group, but text is not a number.
    @Test
    void testCountUniqueEqualNumbers() {
        createGenerator("countUnique(${val1})", (gen, storedValues) -> {
            gen.set(new Val[]{ValLong.create(5)}, storedValues);
            gen.set(new Val[]{ValDouble.create(5.0)}, storedValues);
            gen.set(new Val[]{ValDecimal.create(new BigDecimal("5.00"))}, storedValues);
            gen.set(new Val[]{ValInteger.create(5)}, storedValues);
            ValAssertions.valInteger(1).actual(gen.eval(storedValues, null));

            gen.set(new Val[]{ValString.create("5")}, storedValues);
            gen.set(new Val[]{ValDouble.create(5.5)}, storedValues);
            ValAssertions.valInteger(3).actual(gen.eval(storedValues, null));
        });
    }

    @Test
    void testCountUniqueStaticValue() {
        createGenerator("countUnique('test')", (gen, storedValues) -> {
            gen.set(Val.of(122D), storedValues);
            gen.set(Val.of(133D), storedValues);

            Val out = gen.eval(storedValues, null);
            ValAssertions.valInteger(1).actual(out);

            gen.set(Val.of(11D), storedValues);
            gen.set(Val.of(122D), storedValues);

            out = gen.eval(storedValues, null);
            ValAssertions.valInteger(1).actual(out);
        });
    }

    @Test
    void testAdd1() {
        compute("3+4",
                Val.of(1D),
                ValAssertions.valLong(7));
    }

    @Test
    void testAdd2() {
        compute("3+4+5",
                Val.of(1D),
                ValAssertions.valLong(12));
    }

    @Test
    void testAdd3() {
        createGenerator("2+count()", (gen, storedValues) -> {
            gen.set(Val.of(1D), storedValues);
            gen.set(Val.of(1D), storedValues);

            Val out = gen.eval(storedValues, null);
            ValAssertions.valLong(4).actual(out);

            gen.set(Val.of(1D), storedValues);
            gen.set(Val.of(1D), storedValues);

            out = gen.eval(storedValues, null);
            ValAssertions.valLong(6).actual(out);
        });
    }

    // The value of between is worked out once for each row, so an aggregate counts each row once.
    @Test
    void testBetweenOfAnAggregate() {
        createGenerator("count() between 2 and 3", (gen, storedValues) -> {
            gen.set(Val.of(1D), storedValues);
            gen.set(Val.of(1D), storedValues);
            assertThat(gen.eval(storedValues, null)).isEqualTo(ValBoolean.TRUE);

            gen.set(Val.of(1D), storedValues);
            gen.set(Val.of(1D), storedValues);
            assertThat(gen.eval(storedValues, null)).isEqualTo(ValBoolean.FALSE);
        });
    }

    @Test
    void testSubtract1() {
        compute("3-4",
                Val.of(1D),
                ValAssertions.valLong(-1));
    }

    @Test
    void testSubtract2() {
        createGenerator("2-count()", (gen, storedValues) -> {
            gen.set(Val.of(1D), storedValues);
            gen.set(Val.of(1D), storedValues);

            Val out = gen.eval(storedValues, null);
            ValAssertions.valLong(0).actual(out);

            gen.set(Val.of(1D), storedValues);
            gen.set(Val.of(1D), storedValues);

            out = gen.eval(storedValues, null);
            ValAssertions.valLong(-2).actual(out);
        });
    }

    @Test
    void testMultiply1() {
        compute("3*4",
                Val.of(1D),
                ValAssertions.valLong(12));
    }

    @Test
    void testMultiply2() {
        createGenerator("2*count()", (gen, storedValues) -> {
            gen.set(Val.of(1D), storedValues);
            gen.set(Val.of(1D), storedValues);

            Val out = gen.eval(storedValues, null);
            ValAssertions.valLong(4).actual(out);

            gen.set(Val.of(1D), storedValues);
            gen.set(Val.of(1D), storedValues);

            out = gen.eval(storedValues, null);
            ValAssertions.valLong(8).actual(out);
        });
    }

    @Test
    void testDivide1() {
        compute("8/4",
                ValAssertions.valDouble(2D));
    }

    @Test
    void testDivide2() {
        createGenerator("8/count()", (gen, storedValues) -> {
            gen.set(Val.of(1D), storedValues);
            gen.set(Val.of(1D), storedValues);

            Val out = gen.eval(storedValues, null);
            ValAssertions.valDouble(4D).actual(out);

            gen.set(Val.of(1D), storedValues);
            gen.set(Val.of(1D), storedValues);

            out = gen.eval(storedValues, null);
            ValAssertions.valDouble(2D).actual(out);
        });
    }

    @Test
    void testDivide_byZero() {
        compute("8/0", out -> {
            assertThat(out instanceof ValErr).isTrue();
            System.out.println("Error message: " + ((ValErr) out).getMessage());
        });
    }

    @Test
    void testFloorNum1() {
        compute("floor(8.4234)",
                Val.of(1D),
                ValAssertions.valDouble(8D));
    }

    @Test
    void testFloorNum2() {
        compute("floor(8.5234)",
                Val.of(1D),
                ValAssertions.valDouble(8D));
    }

    @Test
    void testFloorNum3() {
        compute("floor(${val1})",
                Val.of(1.34D),
                ValAssertions.valDouble(1D));
    }

    @Test
    void testFloorNum4() {
        createGenerator("floor(${val1}+count())", (gen, storedValues) -> {
            gen.set(Val.of(1.34D), storedValues);
            gen.set(Val.of(1.8655D), storedValues);

            final Val out = gen.eval(storedValues, null);
            ValAssertions.valDouble(3D).actual(out);
        });
    }

    @Test
    void testFloorNum5() {
        createGenerator("floor(${val1}+count(), 1)", (gen, storedValues) -> {
            gen.set(Val.of(1.34D), storedValues);
            gen.set(Val.of(1.8655D), storedValues);

            final Val out = gen.eval(storedValues, null);
            ValAssertions.valDouble(3.8D).actual(out);
        });
    }

    @Test
    void testFloorNum6() {
        createGenerator("floor(${val1}+count(), 2)", (gen, storedValues) -> {
            gen.set(Val.of(1.34D), storedValues);
            gen.set(Val.of(1.8655D), storedValues);

            final Val out = gen.eval(storedValues, null);
            ValAssertions.valDouble(3.86D).actual(out);
        });
    }

    @Test
    void testCeilNum1() {
        compute("ceiling(8.4234)",
                Val.of(1D),
                ValAssertions.valDouble(9D));
    }

    @Test
    void testCeilNum2() {
        compute("ceiling(8.5234)",
                Val.of(1D),
                ValAssertions.valDouble(9D));
    }

    @Test
    void testCeilNum3() {
        compute("ceiling(${val1})",
                Val.of(1.34D),
                ValAssertions.valDouble(2D));
    }

    @Test
    void testCeilNum4() {
        createGenerator("ceiling(${val1}+count())", (gen, storedValues) -> {
            gen.set(Val.of(1.34D), storedValues);
            gen.set(Val.of(1.8655D), storedValues);

            final Val out = gen.eval(storedValues, null);
            ValAssertions.valDouble(4D).actual(out);
        });
    }

    @Test
    void testCeilNum5() {
        createGenerator("ceiling(${val1}+count(), 1)", (gen, storedValues) -> {
            gen.set(Val.of(1.34D), storedValues);
            gen.set(Val.of(1.8655D), storedValues);

            final Val out = gen.eval(storedValues, null);
            ValAssertions.valDouble(3.9D).actual(out);
        });
    }

    @Test
    void testCeilNum6() {
        createGenerator("ceiling(${val1}+count(), 2)", (gen, storedValues) -> {
            gen.set(Val.of(1.34D), storedValues);
            gen.set(Val.of(1.8655D), storedValues);

            final Val out = gen.eval(storedValues, null);
            ValAssertions.valDouble(3.87D).actual(out);
        });
    }

    @Test
    void testRoundNum1() {
        compute("round(8.4234)",
                Val.of(1D),
                ValAssertions.valDouble(8D));
    }

    @Test
    void testRoundNum2() {
        compute("round(8.5234)",
                Val.of(1D),
                ValAssertions.valDouble(9D));
    }

    @Test
    void testRoundNum3() {
        compute("round(${val1})",
                Val.of(1.34D),
                ValAssertions.valDouble(1D));
    }

    @Test
    void testRoundNum4() {
        createGenerator("round(${val1}+count())", (gen, storedValues) -> {
            gen.set(Val.of(1.34D), storedValues);
            gen.set(Val.of(1.8655D), storedValues);

            final Val out = gen.eval(storedValues, null);
            ValAssertions.valDouble(4D).actual(out);
        });
    }

    @Test
    void testRoundNum5() {
        createGenerator("round(${val1}+count(), 1)", (gen, storedValues) -> {
            gen.set(Val.of(1.34D), storedValues);
            gen.set(Val.of(1.8655D), storedValues);

            final Val out = gen.eval(storedValues, null);
            ValAssertions.valDouble(3.9D).actual(out);
        });
    }

    @Test
    void testRoundNum6() {
        createGenerator("round(${val1}+count(), 2)", (gen, storedValues) -> {
            gen.set(Val.of(1.34D), storedValues);
            gen.set(Val.of(1.8655D), storedValues);

            final Val out = gen.eval(storedValues, null);
            ValAssertions.valDouble(3.87D).actual(out);
        });
    }

    @Test
    void testDuration1() {
        createGenerator("datetime('2014-02-22T12:12:12.888Z')-1h", (gen, storedValues) -> {
            gen.set(Val.of(1.34D), storedValues);

            final Val out = gen.eval(storedValues, null);
            ValAssertions.valDate("2014-02-22T11:12:12.888Z")
                    .actual(out);
        });
    }

    @Test
    void testDuration2() {
        createGenerator("datetime('2014-02-22T12:12:12.888Z')+3s", (gen, storedValues) -> {
            gen.set(Val.of(1.34D), storedValues);

            final Val out = gen.eval(storedValues, null);
            ValAssertions.valDate("2014-02-22T12:12:15.888Z")
                    .actual(out);
        });
    }

    @ParameterizedTest
    // The forms that the functions that rounded to a unit are written as now, which give what they gave.
    @CsvSource(useHeadersInDisplayName = true, delimiter = '|', textBlock = """
            expr | input | expectedResult
            floor(${val1}, 1s) | 2014-02-22T12:12:12.888Z | 2014-02-22T12:12:12.000Z
            floor(${val1}, 1m) | 2014-02-22T12:12:12.888Z | 2014-02-22T12:12:00.000Z
            startOfHour(${val1}) | 2014-02-22T12:12:12.888Z | 2014-02-22T12:00:00.000Z
            floor(${val1}, P1D) | 2014-02-22T12:12:12.888Z | 2014-02-22T00:00:00.000Z
            floor(${val1}, P1M) | 2014-02-22T12:12:12.888Z | 2014-02-01T00:00:00.000Z
            floor(${val1}, P1Y) | 2014-02-22T12:12:12.888Z | 2014-01-01T00:00:00.000Z

            ceiling(${val1}, 1s) | 2014-02-22T12:12:12.888Z | 2014-02-22T12:12:13.000Z
            ceiling(${val1}, 1m) | 2014-02-22T12:12:12.888Z | 2014-02-22T12:13:00.000Z
            ceilingClock(${val1}, 1h) | 2014-02-22T12:12:12.888Z | 2014-02-22T13:00:00.000Z
            ceiling(${val1}, P1D) | 2014-02-22T12:12:12.888Z | 2014-02-23T00:00:00.000Z
            ceiling(${val1}, P1M) | 2014-02-22T12:12:12.888Z | 2014-03-01T00:00:00.000Z
            ceiling(${val1}, P1Y) | 2014-02-22T12:12:12.888Z | 2015-01-01T00:00:00.000Z

            round(${val1}, 1s) | 2014-02-22T12:12:12.888Z | 2014-02-22T12:12:13.000Z
            round(${val1}, 1m) | 2014-02-22T12:12:12.888Z | 2014-02-22T12:12:00.000Z
            round(${val1}, 1h) | 2014-02-22T12:12:12.888Z | 2014-02-22T12:00:00.000Z
            round(${val1}, P1D) | 2014-02-22T12:12:12.888Z | 2014-02-23T00:00:00.000Z
            round(${val1}, P1M) | 2014-02-22T12:12:12.888Z | 2014-03-01T00:00:00.000Z
            round(${val1}, P1Y) | 2014-02-22T12:12:12.888Z | 2014-01-01T00:00:00.000Z
            """)
    void testTime(final String expr, final String input, final String expectedResult) {
        final long expectedMs = DateUtil.parseNormalDateTimeString(expectedResult);
        compute(expr,
                Val.of(ValDateTime.create(DateUtil.parseNormalDateTimeString(input))),
                ValAssertions.valDate(expectedMs));
    }

    @TestFactory
    Stream<DynamicTest> testBODMAS() {
        return Stream.of(
                        TestCase.of("4+4/2+2", ValDouble.create(8)),
                        TestCase.of("(4+4)/2+2", ValDouble.create(6)),
                        TestCase.of("(4+4)/(2+2)", ValDouble.create(2)),
                        TestCase.of("4+4/2+2*3", ValDouble.create(12)),
                        TestCase.of("8%3", ValLong.create(2)),
                        // Addition and subtraction are worked out left to right.
                        TestCase.of("10-3+2", ValLong.create(9)),
                        TestCase.of("10+3-2", ValLong.create(11)),
                        TestCase.of("10-3-2", ValLong.create(5)),
                        TestCase.of("100-10-5+3", ValLong.create(88)),
                        TestCase.of("10-3+2-4+1", ValLong.create(6)),
                        TestCase.of("10-(3+2)", ValLong.create(5)),
                        TestCase.of("10-2*3+4", ValLong.create(8)),
                        TestCase.of("10--3+2", ValLong.create(15)),
                        TestCase.of("-10-3+2", ValLong.create(-11)),
                        // Division, multiplication and modulus are worked out left to right.
                        TestCase.of("8/4*2", ValDouble.create(4)),
                        TestCase.of("8*4/2", ValDouble.create(16)),
                        TestCase.of("10%4*3", ValLong.create(6)),
                        TestCase.of("10*4%3", ValLong.create(1)),
                        TestCase.of("10%6/2", ValDouble.create(2)),
                        TestCase.of("20/6%2", ValDouble.create(20D / 6 % 2)),
                        TestCase.of("10-7%4+2", ValLong.create(9)),
                        // Order comes before all of them and is worked out left to right.
                        TestCase.of("2^3^2", ValDouble.create(64)),
                        TestCase.of("20-2^3+1", ValDouble.create(13)),
                        TestCase.of("2*3^2", ValDouble.create(18)),
                        // The same with fields and functions.
                        TestCase.of("${val1}-${val2}+${val3}",
                                ValDouble.create(9), Val.of(10, 3, 2)),
                        TestCase.of("max(${val1})-max(${val2})+max(${val3})",
                                ValDouble.create(9), Val.of(10, 3, 2))
                )
                .map(testCase -> DynamicTest.dynamicTest(testCase.toString(), () ->
                        assertThatItEvaluatesTo(
                                testCase.expression,
                                testCase.expectedResult,
                                testCase.inputValues)));
    }

    @TestFactory
    Stream<DynamicTest> testParseDate() {
        return Stream.of(
                        TestCase.of(
                                "parseDate(${val1})",
                                ValDateTime.create(1393071132888L),
                                Val.of("2014-02-22T12:12:12.888Z")),
                        TestCase.of(
                                "parseDate(${val1}, 'yyyy MM dd')",
                                ValDateTime.create(1393027200000L),
                                Val.of("2014 02 22")),
                        TestCase.of(
                                "parseDate(${val1}, 'yyyy MM dd', '+04:00')",
                                ValDateTime.create(1393012800000L),
                                Val.of("2014 02 22"))
                )
                .map(testCase -> DynamicTest.dynamicTest(testCase.toString(), () ->
                        compute(testCase.expression,
                                testCase.inputValues,
                                out -> assertThat(out)
                                        .isEqualTo(testCase.expectedResult))));
    }

    @TestFactory
    Stream<DynamicTest> testFormatDate() {
        return Stream.of(
                        TestCase.of(
                                "formatDate(${val1})",
                                ValString.create("2014-02-22T12:12:12.888Z"),
                                ValDateTime.create(1393071132888L)),
                        TestCase.of(
                                "formatDate(${val1}, 'yyyy MM dd')",
                                ValString.create("2014 02 22"),
                                ValDateTime.create(1393071132888L)),
                        TestCase.of(
                                "formatDate(${val1}, 'yyyy MM dd', '+12:00')",
                                ValString.create("2014 02 23"),
                                ValDateTime.create(1393071132888L))
                )
                .map(testCase -> DynamicTest.dynamicTest(testCase.toString(), () ->
                        compute(testCase.expression,
                                testCase.inputValues,
                                out -> assertThat(out)
                                        .isEqualTo(testCase.expectedResult))));
    }

    @TestFactory
    Stream<DynamicTest> testCasts() {
        return Stream.of(
                        TestCase.of("toBoolean('true')", ValBoolean.TRUE),
                        TestCase.of("toBoolean(${val1})", ValBoolean.TRUE, Val.of("true")),

                        TestCase.of("toDouble('100')", ValDouble.create(100)),
                        TestCase.of("toDouble(${val1})", ValDouble.create(100), Val.of("100")),

                        TestCase.of("toInteger('100')", ValInteger.create(100)),
                        TestCase.of("toInteger(${val1})", ValInteger.create(100), Val.of("100")),

                        TestCase.of("toLong('100')", ValLong.create(100)),
                        TestCase.of("toLong(${val1})", ValLong.create(100), Val.of("100")),

                        TestCase.of("toString('100')", ValString.create("100")),
                        TestCase.of("toString(100)", ValString.create("100")),
                        TestCase.of("toString(${val1})", ValString.create("100"), Val.of("100"))
                )
                .map(testCase -> DynamicTest.dynamicTest(testCase.toString(), () ->
                        compute(testCase.expression,
                                testCase.inputValues,
                                out -> assertThat(out)
                                        .isEqualTo(testCase.expectedResult))));
    }

    @Test
    void testMappedValues1() {
        compute("param('testkey')",
                Val.of("100"),
                ValAssertions.valString("testvalue"));
    }

    @Test
    void testMappedValues2() {
        compute("params()",
                Val.of("100"),
                ValAssertions.valString("testkey=\"testvalue\""));
    }

    @TestFactory
    Stream<DynamicTest> testErrorHandling1() {
        final ValLong valLong = ValLong.create(10);
        return Stream.of(
                        "(${val1}=err())",
                        "(err()=${val1})",
                        "(err()=toLong(null()))",
                        "(toLong(null())=err())",

                        "(${val1}>=err())",
                        "(err()>=${val1})",
                        "(err()>=toLong(null()))",
                        "(toLong(null())>=err())",

                        "(${val1}>err())",
                        "(err()>${val1})",
                        "(err()>toLong(null()))",
                        "(toLong(null())>err())",

                        "(${val1}<=err())",
                        "(err()<=${val1})",
                        "(err()<=toLong(null()))",
                        "(toLong(null())<=err())",

                        "(${val1}<err())",
                        "(err()<${val1})",
                        "(err()<toLong(null()))",
                        "(toLong(null())<err())")
                .map(expr ->
                        DynamicTest.dynamicTest(expr, () ->
                                assertThatItEvaluatesToValErr(expr, valLong)));
    }

    @ParameterizedTest
    @CsvSource(useHeadersInDisplayName = true, quoteCharacter = '"', textBlock = """
            expr, expectedType
            "typeOf(err())", error
            "typeOf(null())", null
            "typeOf(true())", boolean
            "typeOf(1+2)", long
            "typeOf(concat('a', 'b'))", string
            "typeOf('xxx')", string
            "typeOf(1.234)", double
            "typeOf(2>=1)", boolean
            """)
    void testTypeOf_1(final String expr, final String expectedType) {
        assertTypeOf(expr, expectedType);
    }

    @TestFactory
    Stream<DynamicTest> testTypeOf_2() {
        return Stream.of(
                        Tuple.of(ValBoolean.TRUE, "boolean"),
                        Tuple.of(ValBoolean.FALSE, "boolean"),
                        Tuple.of(ValNull.INSTANCE, "null"),
                        Tuple.of(ValErr.create("Expecting an error"), "error"),
                        Tuple.of(ValLong.create(0L), "long"),
                        // A narrower number is only a way to store a long.
                        Tuple.of(ValInteger.create(1), "long"),
                        Tuple.of(ValDouble.create(1.1), "double"),
                        Tuple.of(ValString.create("abc"), "string"))
                .map(tuple2 -> {
                    final Val inputVal = tuple2._1;
                    final String expectedType = tuple2._2;
                    return DynamicTest.dynamicTest(
                            valToString(inputVal) + " - " + expectedType,
                            () -> assertTypeOf(inputVal, expectedType));
                });
    }

    @TestFactory
    Stream<DynamicTest> testIsExpressions() {
        final ValBoolean vTrue = ValBoolean.TRUE;
        final ValBoolean vFals = ValBoolean.FALSE; // intentional typo to keep var name length consistent
        final ValNull vNull = ValNull.INSTANCE;
        final ValErr vError = ValErr.create("Expecting an error"); // intentional typo to keep var name length consistent
        final ValLong vLong = ValLong.create(0L);
        final ValInteger vInt = ValInteger.create(0);
        final ValDouble vDbl = ValDouble.create(0);
        final ValString vString = ValString.create("1");

        final Map<String, Set<Val>> testMap = new HashMap<>();
        testMap.computeIfAbsent("isBoolean",
                k -> new HashSet<>(Arrays.asList(vFals, vTrue)));
        testMap.computeIfAbsent("isDouble",
                k -> new HashSet<>(Collections.singletonList(vDbl)));
        testMap.computeIfAbsent("isInteger",
                k -> new HashSet<>(Collections.singletonList(vInt)));
        // A narrower number is only a way to store a long.
        testMap.computeIfAbsent("isLong",
                k -> new HashSet<>(Arrays.asList(vLong, vInt)));
        testMap.computeIfAbsent("isString",
                k -> new HashSet<>(Collections.singletonList(vString)));
        testMap.computeIfAbsent("isNumber",
                k -> new HashSet<>(Arrays.asList(vDbl, vInt, vLong)));
        testMap.computeIfAbsent("isValue",
                k -> new HashSet<>(Arrays.asList(vFals,
                        vTrue,
                        vDbl,
                        vInt,
                        vLong,
                        vString)));
        testMap.computeIfAbsent("isNull",
                k -> new HashSet<>(Collections.singletonList(vNull)));
        testMap.computeIfAbsent("isError",
                k -> new HashSet<>(Collections.singletonList(vError)));

        final List<Val> types = Arrays.asList(
                vTrue,
                vFals,
                vNull,
                vError,
                vLong,
                vInt,
                vDbl,
                vString);

        return testMap.entrySet()
                .stream()
                .flatMap(entry -> {
                    final String expr = entry.getKey();
                    final Set<Val> vals = entry.getValue();
                    return types.stream()
                            .map(type ->
                                    DynamicTest.dynamicTest(
                                            String.join(", ", expr, valToString(type)),
                                            () -> assertIsExpression(
                                                    type,
                                                    expr,
                                                    ValBoolean.create(vals.contains(type)))));
                });
    }

    /**
     * Depending on context, `-X` should be turned into negate(X)
     */
    @TestFactory
    Stream<DynamicTest> testNegation() {
        final ValLong val1 = ValLong.create(10);
        final ValLong val2 = ValLong.create(5);

        return Stream.of(
                        TestCase.of("-20-10", ValLong.create(-30)),

                        TestCase.of("20-10", ValLong.create(10)),

                        TestCase.of("-20--10", ValLong.create(-10)),
                        TestCase.of("-20+-10", ValLong.create(-30)),
                        TestCase.of("-10", ValLong.create(-10)),
                        TestCase.of("${val1}", val1, val1),
                        // Longs give a long.
                        TestCase.of("-${val1}", ValLong.create(-val1.toLong()), val1),
//                        TestCase.of("-'text'", ValErr.INSTANCE),
                        TestCase.of("add(-10, 20)", ValLong.create(10)),
                        TestCase.of(
                                "add(${val1}, ${val2})",
                                ValLong.create(val1.toLong() + val2.toLong()),
                                val1, val2),
                        TestCase.of(
                                "add(${val1}, -${val2})",
                                ValLong.create(val1.toLong() - val2.toLong()),
                                val1, val2),
                        TestCase.of(
                                "-add(${val1}, ${val2})",
                                ValLong.create(-(val1.toLong() + val2.toLong())),
                                val1, val2)
                )
                .map(testCase -> DynamicTest.dynamicTest(testCase.toString(), () ->
                        assertThatItEvaluatesTo(
                                testCase.expression,
                                testCase.expectedResult,
                                testCase.inputValues)));
    }

    // A comparison of a comparison is refused, and brackets say what is meant.
    @ParameterizedTest
    @ValueSource(strings = {"2=2=true()", "true()=2=2", "3=3!=false()", "3<5=true()", "5>3=2<4", "1<2<true()",
            "3>2>=true()", "1+1=4/2=true()", "${val1}=${val2}=true()"})
    void testChainedComparisons(final String expression) {
        assertThatThrownBy(() -> createExpression(expression, exp -> {
        }))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining("A comparison of a comparison, as in a < b < c, is refused");
    }

    @TestFactory
    Stream<DynamicTest> testBracketedComparisons() {
        return Stream.of(
                        TestCase.of("(2=2)=true()", ValBoolean.TRUE),
                        TestCase.of("(3<5)=true()", ValBoolean.TRUE),
                        TestCase.of("(5>3)=(2<4)", ValBoolean.TRUE),
                        TestCase.of("(1+1=4/2)=true()", ValBoolean.TRUE),
                        TestCase.of("(${val1}=${val2})=true()", ValBoolean.TRUE, Val.of(2, 2))
                )
                .map(testCase -> DynamicTest.dynamicTest(testCase.toString(), () ->
                        assertThatItEvaluatesTo(
                                testCase.expression,
                                testCase.expectedResult,
                                testCase.inputValues)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"=1", "1=", "1=2=", "1<=", "1<>2", "1<2<"})
    void testBadComparisons(final String expression) {
        assertThatThrownBy(() -> createExpression(expression, exp -> {
        })).hasStackTraceContaining(TokenException.class.getSimpleName());
    }

    @TestFactory
    Stream<DynamicTest> testExponents() {
        return Stream.of(
                        TestCase.of("1e5", ValDouble.create(100000)),
                        TestCase.of("1E5", ValDouble.create(100000)),
                        TestCase.of("1e+5", ValDouble.create(100000)),
                        TestCase.of("1e-3", ValDouble.create(0.001)),
                        TestCase.of("1.5e3", ValDouble.create(1500)),
                        TestCase.of("1e0", ValDouble.create(1)),
                        TestCase.of("-1e5", ValDouble.create(-100000)),
                        TestCase.of("2*1e3", ValDouble.create(2000)),
                        TestCase.of("2 * 1e3", ValDouble.create(2000)),
                        TestCase.of("1e3-1", ValDouble.create(999)),
                        TestCase.of("1e3+1e-1", ValDouble.create(1000.1)),
                        TestCase.of("1-1e-1", ValDouble.create(0.9)),
                        TestCase.of("(1e3)/1e1", ValDouble.create(100)),
                        TestCase.of("add(1e1,2e1)", ValDouble.create(30)),
                        TestCase.of("1e3>=1000", ValBoolean.TRUE),
                        TestCase.of("1e3!=1000", ValBoolean.FALSE),
                        TestCase.of("${val1}/1e3", ValDouble.create(5), Val.of(5000))
                )
                .map(testCase -> DynamicTest.dynamicTest(testCase.toString(), () ->
                        assertThatItEvaluatesTo(
                                testCase.expression,
                                testCase.expectedResult,
                                testCase.inputValues)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1e", "1e+", "1ee5", "1e5x", "1e5e5", "1e5.5", "1e999"})
    void testBadExponents(final String expression) {
        assertThatThrownBy(() -> createExpression(expression, exp -> {
        })).hasStackTraceContaining(TokenException.class.getSimpleName());
    }

    @TestFactory
    Stream<DynamicTest> testNullArithmetic() {
        return Stream.of(
                        TestCase.of("null()+1", ValNull.INSTANCE),
                        TestCase.of("1+null()", ValNull.INSTANCE),
                        TestCase.of("null()+null()", ValNull.INSTANCE),
                        TestCase.of("1+null()+2", ValNull.INSTANCE),
                        TestCase.of("add(1,2,null())", ValNull.INSTANCE),
                        TestCase.of("null()-1", ValNull.INSTANCE),
                        TestCase.of("1-null()", ValNull.INSTANCE),
                        TestCase.of("null()*2", ValNull.INSTANCE),
                        TestCase.of("null()/2", ValNull.INSTANCE),
                        TestCase.of("null()%2", ValNull.INSTANCE),
                        TestCase.of("null()^2", ValNull.INSTANCE),
                        TestCase.of("-null()", ValNull.INSTANCE),
                        TestCase.of("${val1}+${val2}", ValNull.INSTANCE, Val.of(ValLong.create(1), ValNull.INSTANCE)),
                        // Null can be given a value.
                        TestCase.of("if(isNull(${val1}),0,${val1})+${val2}",
                                ValLong.create(1),
                                Val.of(ValNull.INSTANCE, ValLong.create(1))),
                        // Text joined to a null is null, as concat() is for leaving nulls out.
                        TestCase.of("'a'+null()", ValNull.INSTANCE),
                        TestCase.of("null()+'a'+'b'", ValNull.INSTANCE),
                        TestCase.of("concat('a', null())", ValString.create("a")),
                        // Sum still ignores nulls.
                        TestCase.of("sum(1,null(),2)", ValLong.create(3))
                )
                .map(testCase -> DynamicTest.dynamicTest(testCase.toString(), () ->
                        assertThatItEvaluatesTo(
                                testCase.expression,
                                testCase.expectedResult,
                                testCase.inputValues)));
    }

    // Text is only read as a number by a cast, such as toDouble(x).
    @ParameterizedTest
    @ValueSource(strings = {"'5'-3", "3-'5'", "'5'*3", "'5'/3", "'5'%3", "'5'^3", "subtract('5',3)"})
    void testTextInArithmetic(final String expression) {
        assertThatThrownBy(() -> TestCalculator.evalTyped(expression))
                .hasMessageContaining("but is given a string. Cast it, as in toDouble(x)");
    }

    @Test
    void testLongTextInArithmetic() {
        compute("${val1}-1",
                Val.of("x".repeat(1000)),
                out -> assertThat(out.toString())
                        .isEqualTo("ERR: Expected a number but got '" + "x".repeat(100) + "...'"));
    }

    // A boolean isn't a number, and text is joined only to text, so each is refused when compiled.
    @ParameterizedTest
    @CsvSource(quoteCharacter = '"', delimiter = '|', value = {
            "true()*2|'*' takes a number, a duration or a period as its 1st argument, but is given a boolean",
            "true()-1|but is given a boolean",
            "true()+1|but is given a boolean",
            "1+true()|but is given a boolean",
            "true()+true()|but is given a boolean",
            "add(1,2,true())|add() takes a number, a string, a date, a datetime, a duration, a period or a list "
            + "as its 3rd "
            + "argument, but is given a boolean",
            "true()+null()|but is given a boolean",
            "null()+true()|but is given a boolean",
            "1+true()+'a'|but is given a boolean",
            "true()+'a'|but is given a boolean",
            "'a'+1|'+' joins text only to text",
            "2=(2=true())|Can't compare a long and a boolean"})
    void testBooleanInArithmetic(final String expression, final String message) {
        assertThatThrownBy(() -> compute(expression, out -> {
        })).hasStackTraceContaining(message);
    }

    @Test
    void testXmlInArithmetic() {
        compute("${val1}+1",
                Val.of(ValXml.create("<a/>".getBytes(StandardCharsets.UTF_8))),
                out -> assertThat(out.toString()).startsWith("ERR: Expected a number but got '"));
    }

    @TestFactory
    Stream<DynamicTest> testAddValuesOtherThanPlainNumbers() {
        return Stream.of(
                        // Booleans can be counted by making them numbers.
                        TestCase.of("sum(if(true(),1,0),if(false(),1,0),toInteger(true()))", ValLong.create(2)),
                        // Dates and durations are numbers.
                        TestCase.of("${val1}+${val2}",
                                ValDateTime.create(1500),
                                Val.of(ValDateTime.create(1000), ValDuration.create(500))),
                        TestCase.of("${val1}+${val2}",
                                ValDuration.create(1500),
                                Val.of(ValDuration.create(1000), ValDuration.create(500)))
                )
                .map(testCase -> DynamicTest.dynamicTest(testCase.toString(), () ->
                        assertThatItEvaluatesTo(
                                testCase.expression,
                                testCase.expectedResult,
                                testCase.inputValues)));
    }

    @Test
    void testBadFunction() {
        Assertions.assertThatThrownBy(
                        () -> {
                            compute("foo(1)", out -> {
                            });
                        })
                .isInstanceOf(TokenException.class)
                .hasMessageContainingAll("Unknown function", "foo");
    }

    @Test
    void testUnknownTimeZoneIsReportedWithAPosition() {
        for (final String expression : new String[]{"floor(${field}, P1D)", "isWeekend(${field})", "startOfDay()"}) {
            Assertions.assertThatThrownBy(() -> DateFunctionTestUtil.eval(
                    DateFunctionTestUtil.UNKNOWN_ZONE, expression, ValNull.INSTANCE))
                    .as(expression)
                    .isInstanceOf(TokenException.class)
                    .hasMessageContaining("'Mars/Base' is not a time zone that is known")
                    .hasCauseInstanceOf(DateTimeException.class);
        }
    }

    @Test
    void testFaultInMakingAFunctionIsNotShownAsAMistake() {
        // There are no date time settings, which is not the fault of the query's author.
        Assertions.assertThatThrownBy(() -> DateFunctionTestUtil.eval(
                DateFunctionTestUtil.NO_SETTINGS.copy().dateTimeSettings(null).build(), "now()", ValNull.INSTANCE))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("dateTimeSettings not set");
    }

    /// Runs the table of cases of expressions, `expressions.md`. Each is worked out with no rows, on 2024-07-01 at
    /// 12:00, in UTC unless its table has a column of zones and it names one.
    ///
    /// @return A test for each case.
    @TestFactory
    Stream<DynamicTest> expressionCases() {
        return CaseTable.read("expressions.md")
                .stream()
                .map(c -> DynamicTest.dynamicTest(c.name(), () -> testCase(c)));
    }

    private static void testCase(final Case c) {
        Assumptions.assumeThat(c.isDue()).as(c.due()).isTrue();
        final String expression = c.get("Expression");
        final String gives = c.get("Gives");
        final String type = c.get("Type");

        final Val val;
        try {
            val = evaluateCase(expression, c.zone());
        } catch (final ParseException | TokenException e) {
            assertThat(CASE_REFUSED).as("%s: %s is refused: %s", c.where(), expression, e.getMessage()).isEqualTo(type);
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

    private static Val evaluateCase(final String expression, final ZoneId zone) throws ParseException {
        final ExpressionParser parser = new ExpressionParser(new ParamFactory(new HashMap<>()));
        final Expression exp = parser.parse(caseContext(zone), new FieldIndex(), expression);
        final ValueReferenceIndex valueReferenceIndex = new ValueReferenceIndex();
        exp.addValueReferences(valueReferenceIndex);
        final StoredValues storedValues = valueReferenceIndex.createStoredValues();
        return exp.createGenerator().eval(storedValues, null);
    }

    // The context of a case, which is that of UTC but for its zone.
    private static ExpressionContext caseContext(final ZoneId zone) {
        if (ZoneOffset.UTC.equals(zone)) {
            return CASE_CONTEXT;
        }
        return CASE_CONTEXT.copy()
                .dateTimeSettings(CASE_CONTEXT.getDateTimeSettings().copy()
                        .timeZone(UserTimeZone.fromId(zone.getId()))
                        .build())
                .build();
    }

    // The record's name of a type, where it differs from today's.
    private static String typeName(final Val val) {
        return switch (val.type()) {
            case STRING -> "text";
            case DATETIME -> "datetime";
            case ERR -> CASE_ERROR;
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
