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

import stroom.query.api.Column;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.ExpressionUtil;
import stroom.query.api.Param;
import stroom.query.api.Query;
import stroom.query.api.QueryKey;
import stroom.query.api.SearchRequest;
import stroom.query.api.TableSettings;
import stroom.query.api.token.TokenException;
import stroom.query.common.v2.DateExpressionParser;
import stroom.query.common.v2.TypedTerms;
import stroom.query.language.functions.ExpressionContext;
import stroom.security.mock.MockSecurityContext;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// The conditions of where, filter and having, read by the grammar of StroomQL.
class TestConditionReader {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "UserId = 'a'                     | AND {UserId = 'a'}",
            "UserId != 'a'                    | AND {UserId != 'a'}",
            "Size >= 2                        | AND {Size >= 2}",
            "UserId in ('a', 'b')             | AND {UserId in ('a', 'b')}",
            "UserId not in ('a', 'b')         | NOT {UserId in ('a', 'b')}",
            "UserId !in ('a', 'b')            | NOT {UserId in ('a', 'b')}",
            "Size between 1 and 5             | AND {Size between (1, 5)}",
            "Size not between 1 and 5         | NOT {Size between (1, 5)}",
            "UserId is null                   | AND {UserId is null}",
            "UserId is not null               | AND {UserId is not null}",
            "${Event Id} = 'a'                | AND {Event Id = 'a'}",
            "${select} = 'a'                  | AND {select = 'a'}",
            "not UserId = 'a'                 | NOT {UserId = 'a'}",
            "UserId = 'a' or UserId = 'b'     | OR {UserId = 'a', UserId = 'b'}",
            "UserId = 'a' and (Size = 1)      | AND {UserId = 'a', Size = 1}"})
    void whereTerms(final String condition, final String expected) {
        assertThat(where(condition)).isEqualTo(expected);
    }

    @Test
    void inDictionary() {
        assertThat(where("UserId in dictionary \"my_dictionary\""))
                .isEqualTo("AND {UserId in dictionary my_dictionary}");
    }

    @Test
    void dateTermIsKeptAsWritten() {
        assertThat(where("EventTime > startOfDay() - P1D")).isEqualTo("AND {EventTime > startOfDay() - P1D}");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Elapsed > 1h            | AND {Elapsed > 1h}",
            "Elapsed > 1h + 30m      | AND {Elapsed > 1h30m}",
            "Elapsed > 24h           | AND {Elapsed > 1d}",
            "Elapsed > 2d            | AND {Elapsed > 2d}",
            "Elapsed > 1w            | AND {Elapsed > 7d}",
            "Elapsed > 1d2h30m       | AND {Elapsed > 1d2h30m}",
            "Elapsed > duration(1, 30) | AND {Elapsed > 1h30m}",
            "Elapsed between 1h and 90m | AND {Elapsed between (1h, 1h30m)}"})
    void durationIsWrittenInUnits(final String condition, final String expected) {
        assertThat(where(condition)).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Elapsed > P1M", "Elapsed > P1Y", "Elapsed > P1D + P1M", "Elapsed > P1D", "Elapsed = P1W",
            "Elapsed between P1D and P2D"})
    void periodIsRefused(final String condition) {
        assertThatThrownBy(() -> where(condition))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining("A period has no fixed length, so can't be compared with a field")
                .hasMessageContaining("Write a duration, as in 30d or 24h");
    }

    @Test
    void dateIsATerm() {
        assertThat(where("EventTime > date('2024-07-03')")).isEqualTo("AND {EventTime > date('2024-07-03')}");
        assertThat(where("EventTime > datetime('2024-07-03T09:00')"))
                .isEqualTo("AND {EventTime > datetime('2024-07-03T09:00')}");
        assertThatThrownBy(() -> where("EventTime > 2024-07-03"))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining("There is no literal of a date, so '2024-07-03' is refused");
    }

    // What a condition works out when the query is read is in the zone of the query's timezone clause, unless a
    // function is given a zone of its own.
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "'UTC'            | parseDate(param('local'), \"yyyy-MM-dd'T'HH:mm:ss\") | 2024-01-01T09:00:00Z",
            "'Asia/Tokyo'     | parseDate(param('local'), \"yyyy-MM-dd'T'HH:mm:ss\") | 2024-01-01T00:00:00Z",
            "param('tz')      | parseDate(param('local'), \"yyyy-MM-dd'T'HH:mm:ss\") | 2024-01-01T14:00:00Z",
            "param('none')    | parseDate(param('local'), \"yyyy-MM-dd'T'HH:mm:ss\") | 2024-01-01T09:00:00Z",
            "'Asia/Tokyo'     | parseDate(param('local'), \"yyyy-MM-dd'T'HH:mm:ss\", 'Europe/Paris') "
            + "| 2024-01-01T08:00:00Z",
            "'Europe/London'  | toDateTime(param('from'))                               | 2024-07-01T09:00:00Z",
            "'Europe/London'  | toDateTime(param('local'))                              | 2024-01-01T09:00:00Z",
            "'Asia/Tokyo'     | toDateTime(param('local'))                              | 2024-01-01T00:00:00Z"})
    void timezone(final String zone, final String value, final String expected) {
        final SearchRequest request = create(
                "from index_view timezone " + zone + " where EventTime > " + value + " select UserId",
                List.of(new Param("tz", "America/New_York"),
                        new Param("from", "2024-07-01T09:00:00Z"),
                        new Param("local", "2024-01-01T09:00:00")));

        assertThat(request.getQuery().getExpression().toString())
                .isEqualTo("AND {EventTime > datetime('" + expected + "')}");
    }

    // A date that is kept as it is written is read when the search runs, in the zone that the request then has,
    // which is that of the clause.
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "'UTC'            | parseDate('2024-07-01 09:00', 'yyyy-MM-dd HH:mm')        | 2024-07-01T09:00:00Z",
            "'Europe/London'  | parseDate('2024-07-01 09:00', 'yyyy-MM-dd HH:mm')        | 2024-07-01T08:00:00Z",
            "'Asia/Tokyo'     | parseDate('2024-07-01 09:00', 'yyyy-MM-dd HH:mm')        | 2024-07-01T00:00:00Z",
            "'+05:30'         | parseDate('2024-07-01 09:00', 'yyyy-MM-dd HH:mm')        | 2024-07-01T03:30:00Z",
            "'-08:00'         | parseDate('2024-07-01 09:00', 'yyyy-MM-dd HH:mm')        | 2024-07-01T17:00:00Z",
            "param('tz')      | parseDate('2024-07-01 09:00', 'yyyy-MM-dd HH:mm')        | 2024-07-01T13:00:00Z",
            "param('none')    | parseDate('2024-07-01 09:00', 'yyyy-MM-dd HH:mm')        | 2024-07-01T09:00:00Z",
            "'Europe/London'  | parseDate('2024-07-01 09:00', 'yyyy-MM-dd HH:mm', 'Asia/Tokyo') "
            + "| 2024-07-01T00:00:00Z",
            "'Europe/London'  | parseDate('2024-07-01 09:00+02:00', 'yyyy-MM-dd HH:mmxxx') | 2024-07-01T07:00:00Z",
            "'Europe/London'  | datetime('2024-07-01T09:00')  | 2024-07-01T08:00:00Z",
            "'Asia/Tokyo'     | datetime('2024-07-01T09:00')  | 2024-07-01T00:00:00Z",
            "'Asia/Tokyo'     | datetime('2024-07-01T09:00Z') | 2024-07-01T09:00:00Z",
            "'Europe/London'  | date('2024-07-01')            | 2024-06-30T23:00:00Z",
            "'-08:00'         | date('2024-07-01')            | 2024-07-01T08:00:00Z",
            "param('tz')      | date('2024-07-01')            | 2024-07-01T04:00:00Z"})
    void timezoneOfATermThatIsKept(final String zone, final String value, final String expected) {
        final SearchRequest request = create(
                "from index_view timezone " + zone + " where EventTime > " + value + " select UserId",
                List.of(new Param("tz", "America/New_York")));

        final ExpressionTerm term = (ExpressionTerm) request.getQuery().getExpression().getChildren().getFirst();
        assertThat(term.getValue()).isEqualTo(value);
        assertThat(DateExpressionParser.getMs("EventTime", term.getValue(), request.getDateTimeSettings()))
                .isEqualTo(Instant.parse(expected).toEpochMilli());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Feed = param('env')                       | AND {Feed = PROD}",
            "Feed = concat(param('env'), '-EVENTS')    | AND {Feed = 'PROD-EVENTS'}",
            "Feed = lowerCase(param('env'))            | AND {Feed = 'prod'}",
            "EventTime > parseDate(param('from'))      | AND {EventTime > datetime('2024-07-01T09:00:00Z')}",
            "Feed in (param('list'))                   | AND {Feed in a, b}"})
    void paramIsItsValueAnywhereInAValue(final String condition, final String expected) {
        assertThat(whereWithParams(condition)).isEqualTo(expected);
    }

    @Test
    void paramWithNoValueInAValueIsRefused() {
        assertThatThrownBy(() -> whereWithParams("Feed = concat(param('none'), '-EVENTS')"))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining("The value uses the parameter 'none', which has no value");
    }

    @Test
    void loneParamWithNoValueIsRefused() {
        assertThatThrownBy(() -> whereWithParams("Feed = param('none')"))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining("The value uses the parameter 'none', which has no value");
    }

    @Test
    void currentUserInWhereIsTheParameterTheSearchIsGiven() {
        assertThat(where("UserId = currentUser()")).isEqualTo("AND {UserId = ${currentUser()}}");
        assertThat(where("UserId = CurrentUserUuid()")).isEqualTo("AND {UserId = ${currentUserUuid()}}");
    }

    @Test
    void currentUserInFilterIsWorkedOutForEachRow() {
        final TableSettings table = table("from index_view filter UserId = currentUser() select UserId");
        assertThat(table.getValueFilter().toString()).isEqualTo("AND {filter_1 = true}");
        assertThat(column(table, "filter_1").getExpression()).isEqualTo("${UserId}=currentUser()");
    }

    @Test
    void randomInFilterIsWorkedOutForEachRow() {
        final TableSettings table = table("from index_view filter Size > random() select UserId");
        assertThat(table.getValueFilter().toString()).isEqualTo("AND {filter_1 = true}");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Size > 1e20 * 100 | AND {Size > 10000000000000000000000}",
            "Size > 1.5 * 2    | AND {Size > 3}",
            "Size > 0.25 / 10  | AND {Size > 0.025}"})
    void doubleWorkedOutIsWrittenInFull(final String condition, final String expected) {
        assertThat(where(condition)).isEqualTo(expected);
    }

    @Test
    void infiniteDoubleIsRefused() {
        assertThatThrownBy(() -> where("Size > 1e308 * 10"))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining("The result is out of the range of a double");
    }

    @Test
    void wildcardSelectCanNotHaveAName() {
        assertThatThrownBy(() -> table("from index_view select ${Event*} as Events"))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining("can't be given a name with as");
    }

    @Test
    void valueWorkedOutFromConstantsIsItsResult() {
        assertThat(where("UserId = concat('a', 'b')")).isEqualTo("AND {UserId = 'ab'}");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "UserId = user5               | UserId, user5",
            "UserId = ${Other}            | UserId, Other",
            "lowerCase(UserId) = 'a'      | UserId",
            "UserId in~ ('A', 'B')        | UserId",
            "UserId like 'a%'             | UserId"})
    void whereConditionThatIsNotATermIsAConditionItemAsItIsWritten(final String condition, final String fields) {
        final ExpressionOperator expression = whereWithParamsExpression(condition);

        assertThat(expression.getChildren()).hasSize(1);
        final ExpressionCondition item = (ExpressionCondition) expression.getChildren().getFirst();
        // Its parameters are given to it when the query runs.
        assertThat(item.getExpression()).isEqualTo(condition);
        assertThat(item.getFields()).containsExactly(fields.split(", "));
    }

    // Text with ${ in it is a term that takes no parameters, so that the index searches it and a dashboard's
    // parameters are never written into it.
    @Test
    void textWithAParameterInItIsATermThatTakesNoParameters() {
        final ExpressionOperator expression = whereWithParamsExpression("UserId = '${env}' and UserId = 'a'");

        final ExpressionTerm marked = (ExpressionTerm) expression.getChildren().getFirst();
        assertThat(marked.getLiteral()).isEqualTo("'${env}'");
        assertThat(marked.takesParams()).isFalse();
        assertThat(((ExpressionTerm) expression.getChildren().get(1)).takesParams()).isTrue();
        assertThat(ExpressionUtil.replaceExpressionParameters(expression, List.of(new Param("env", "PROD"))))
                .isEqualTo(expression);
    }

    @Test
    void whereConditionItemIsInTheLogicAroundIt() {
        assertThat(where("UserId = 'a' or lowerCase(UserId) = 'b'"))
                .isEqualTo("OR {UserId = 'a', lowerCase(UserId) = 'b'}");
    }

    // Not stays an operator over the terms and condition items in it, so that each term keeps what it means, as a
    // wildcard. Until stage 4 sets the rules of null, not of a condition item that is null for a row is true.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "not lowerCase(UserId) = 'b'                 | NOT {lowerCase(UserId) = 'b'}",
            "not (UserId = 'test*' and isWeekend(Time))  | NOT {AND {UserId = 'test*', isWeekend(Time)}}",
            "not not lowerCase(UserId) = 'b'             | AND {lowerCase(UserId) = 'b'}",
            "not not UserId = 'a'                        | AND {UserId = 'a'}"})
    void notOfAConditionItemIsAnOperator(final String condition, final String expected) {
        assertThat(where(condition)).isEqualTo(expected);
    }

    @Test
    void paramOfAConditionItemIsWrittenInWhenTheQueryIsRead() {
        final ExpressionOperator expression = whereWithParamsExpression(
                "lowerCase(UserId) = param('env') and UserId != currentUser()");

        final ExpressionCondition first = (ExpressionCondition) expression.getChildren().getFirst();
        assertThat(first.getExpression()).isEqualTo("lowerCase(UserId) = 'PROD'");
        assertThat(first.getFields()).containsExactly("UserId");
    }

    @Test
    void notOfLogicWithADictionaryIsStillAnOperator() {
        assertThat(where("not (UserId in dictionary \"my_dictionary\" or lowerCase(UserId) = 'b')"))
                .isEqualTo("NOT {OR {UserId in dictionary my_dictionary, lowerCase(UserId) = 'b'}}");
    }

    @Test
    void notOfTermsIsStillAnOperator() {
        assertThat(where("not (UserId = 'a' or Size = 1)")).isEqualTo("NOT {OR {UserId = 'a', Size = 1}}");
    }

    @Test
    void betweenOfTextIsAListThatReadsAsTwoValues() {
        final ExpressionOperator expression = whereWithParamsExpression("UserId between 'a' and 'm'");

        final ExpressionTerm term = (ExpressionTerm) expression.getChildren().getFirst();
        assertThat(term.getLiteral()).isEqualTo("('a', 'm')");
        assertThat(term.getValues()).containsExactly("a", "m");
        assertThat(term.getValue()).isEqualTo("a,m");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Size > 10 / 4          | AND {Size > 2.5}",
            "Size > toDecimal(1e3)  | AND {Size > 1000.0}",
            "Size > toDecimal(1.5) * 2 | AND {Size > 3.0}"})
    void everyKindOfNumberIsANumber(final String condition, final String expected) {
        assertThat(where(condition)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(quoteCharacter = '"', delimiter = '|', value = {
            "'UserId' = 'a'        | 'UserId' is text, as quotes only make a name after from, join, as",
            "count() > 1           | where is worked out for each row, so it can't have an aggregate",
            "lowerCase(param('none')) = UserId | The condition uses the parameter 'none', which has no value",
            "UserId = null         | Nothing is equal to null",
            "UserId in ('a b')     | Text in the values of in can't yet be empty, or have a comma or a space",
            "UserId in ('a,b')     | Text in the values of in can't yet be empty, or have a comma or a space",
            "UserId in ('')        | Text in the values of in can't yet be empty, or have a comma or a space",
            "UserId between 'a,b' and 'c' | Text in a value of between can't yet have a comma",
            "UserId in 'a'         | values are written in brackets, as in x in ('a', 'b')",
            "UserId in (concat('a', ', b')) | Text in the values of in can't yet be empty, or have a comma or a space",
            "UserId in (concat('a', ' b'))  | Text in the values of in can't yet be empty, or have a comma or a space",
            "UserId between concat('a', ',') and 'c' | Text in a value of between can't yet have a comma",
            "UserId = param()      | Expected the name of one parameter"})
    void whereRefuses(final String condition, final String message) {
        assertThatThrownBy(() -> where(condition))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining(message);
    }

    // Has of a field is a term, which a source that analyses the field searches itself.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "UserId has 'failed login'          | AND {UserId has 'failed login'}",
            "UserId has_cs 'Failed'             | AND {UserId has (CS) 'Failed'}",
            "UserId !has 'a'                    | NOT {UserId has 'a'}",
            "UserId not has_cs 'a'              | NOT {UserId has (CS) 'a'}",
            "UserId !has_cs 'a'                 | NOT {UserId has (CS) 'a'}",
            "has(UserId, 'a b')                 | AND {UserId has 'a b'}",
            "has_cs(UserId, 'A')                | AND {UserId has (CS) 'A'}",
            "not has(UserId, 'a')               | NOT {UserId has 'a'}",
            "lowerCase(UserId) has 'a'          | AND {lowerCase(UserId) has 'a'}",
            "UserId has UserName                | AND {UserId has UserName}",
            "has(lowerCase(UserId), 'a')        | AND {has(lowerCase(UserId), 'a')}",
            "similar(UserId, 'failed login')    | AND {UserId = failed login}"})
    void hasAndSimilarOfAFieldAreTerms(final String condition, final String expected) {
        assertThat(where(condition)).isEqualTo(expected);
    }

    @Test
    void hasTermIsTypedText() {
        final ExpressionTerm term = (ExpressionTerm) whereWithParamsExpression("UserId has '\"failed login\"'")
                .getChildren()
                .getFirst();
        assertThat(term.getCondition()).isEqualTo(Condition.HAS);
        assertThat(term.getLiteral()).isEqualTo("'\"failed login\"'");
        assertThat(term.getOptions()).isNull();
    }

    // The options of has() are those of a source's own search, as names and values in turn.
    @Test
    void hasOptionsAreTheTermsOptions() {
        final ExpressionTerm term = (ExpressionTerm) whereWithParamsExpression(
                "has(UserId, 'login', 'fuzziness', 'AUTO', 'fuzzyPrefixLength', 2)")
                .getChildren()
                .getFirst();
        assertThat(term.getCondition()).isEqualTo(Condition.HAS);
        assertThat(term.getLiteral()).isEqualTo("'login'");
        assertThat(term.getOptions()).containsExactly(
                Map.entry("fuzziness", "AUTO"),
                Map.entry("fuzzyPrefixLength", "2"));
    }

    // Similar() is the untyped term of a field of vectors that a search of one has always had.
    @Test
    void similarIsTheUntypedTermOfAFieldOfVectors() {
        final ExpressionTerm term = (ExpressionTerm) whereWithParamsExpression("similar(UserId, 'failed login')")
                .getChildren()
                .getFirst();
        assertThat(term.getCondition()).isEqualTo(Condition.EQUALS);
        assertThat(term.getLiteral()).isNull();
        assertThat(term.getValue()).isEqualTo("failed login");
        // Marked, so that a source refuses it of a field that isn't of vectors.
        assertThat(TypedTerms.isSimilar(term)).isTrue();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "UserId has '!'                         | The pattern of has has no word",
            "UserId has '\"a'                       | a double quote with no other to end its phrase",
            "has(UserId, 'a', 'fuzziness')          | The options of has() are names and values in turn",
            "has(UserId, 'a', 'fuzziness', 'AUTO', 'fuzziness', 1) | The option 'fuzziness' of has() is given more",
            "has(UserId, 'a', 1 + UserId, 'AUTO')   | The name of an option of has() is text",
            "has(UserId, UserName, 'fuzziness', 'AUTO') | The pattern of has() with options is a value of text",
            "has(lowerCase(UserId), 'a', 'fuzziness', 'AUTO') | The first argument of has() with options is a field",
            "similar(UserId, 'a', 'b')              | similar() takes a field of vectors and text",
            "similar(UserId)                        | similar() takes a field of vectors and text",
            "similar(UserId, 1)                     | The text of similar() is a value of text",
            "similar(lowerCase(UserId), 'a')        | similar() takes a field of vectors and text"})
    void hasAndSimilarRefuse(final String condition, final String message) {
        assertThatThrownBy(() -> where(condition))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining(message);
    }

    // Outside where, has of a field is a term too, which Stroom works out, and has() with options and similar() are
    // refused, as only a source's own search has them.
    @Test
    void filterHasIsATermAndOptionsAreRefused() {
        assertThat(table("from index_view filter UserId has 'a' select UserId").getValueFilter().toString())
                .isEqualTo("AND {UserId has 'a'}");
        assertThatThrownBy(() -> table("from index_view filter has(UserId, 'a', 'fuzziness', 'AUTO') select UserId"))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining("they are only given in a where");
        assertThatThrownBy(() -> table("from index_view filter similar(UserId, 'a') select UserId"))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining("only written in a where");
    }

    @Test
    void filterComparesAColumnWithAValue() {
        final TableSettings table = table("from index_view filter UserId = 'a' select UserId");
        assertThat(table.getValueFilter().toString()).isEqualTo("AND {UserId = 'a'}");
    }

    @Test
    void filterExpressionOnTheLeftIsAHiddenColumn() {
        final TableSettings table = table("from index_view filter lowerCase(UserId) = 'a' select UserId");
        assertThat(table.getValueFilter().toString()).isEqualTo("AND {filter_1 = 'a'}");
        final Column column = column(table, "filter_1");
        assertThat(column.getExpression()).isEqualTo("lowerCase(${UserId})");
        assertThat(column.isVisible()).isFalse();
    }

    @Test
    void filterNameOnTheRightMakesTheConditionAHiddenColumn() {
        final TableSettings table = table("from index_view filter UserId = UserName select UserId");
        assertThat(table.getValueFilter().toString()).isEqualTo("AND {filter_1 = true}");
        assertThat(column(table, "filter_1").getExpression()).isEqualTo("${UserId}=${UserName}");
    }

    @Test
    void filterUsesOneColumnForTheSameExpression() {
        final TableSettings table = table("""
                from index_view
                filter lowerCase(UserId) = 'a' or lowerCase(UserId) = 'b'
                select UserId""");
        assertThat(table.getValueFilter().toString()).isEqualTo("OR {filter_1 = 'a', filter_1 = 'b'}");
        assertThat(table.getColumns())
                .extracting(Column::getName)
                .filteredOn(name -> name.startsWith(ConditionColumns.FILTER_PREFIX))
                .containsExactly("filter_1");
    }

    @Test
    void filterOnAFieldThatIsNotSelectedHasAHiddenColumn() {
        final TableSettings table = table("from index_view filter Count is not null select UserId");
        assertThat(table.getValueFilter().toString()).isEqualTo("AND {Count is not null}");
        final Column column = column(table, "Count");
        assertThat(column.getExpression()).isEqualTo("${Count}");
        assertThat(column.isVisible()).isFalse();
    }

    @Test
    void expressionsThatDifferOnlyBySpacesAreTwoColumns() {
        final TableSettings table = table("""
                from index_view
                filter if(not Done, 1, 0) = 1 and if(notDone, 1, 0) = 1
                select UserId""");
        assertThat(table.getValueFilter().toString()).isEqualTo("AND {filter_1 = 1, filter_2 = 1}");
    }

    @Test
    void expressionsWrittenWithOtherSpacesAreOneColumn() {
        final TableSettings table = table("""
                from index_view
                filter lowerCase( UserId ) = 'a' or lowerCase(UserId /* the user */) = 'b'
                select UserId""");
        assertThat(table.getValueFilter().toString()).isEqualTo("OR {filter_1 = 'a', filter_1 = 'b'}");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "from index_view filter 'UserId' = 'a' select UserId",
            "from index_view group by UserId having \"UserId\" = 'a' select UserId"})
    void quotedNameOnTheLeftIsRefusedInEveryClause(final String query) {
        assertThatThrownBy(() -> table(query))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining("is text, as quotes only make a name");
    }

    @Test
    void quotedNameSelectedIsRefused() {
        assertThatThrownBy(() -> table("from index_view select \"Event Time\", UserId"))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining("\"Event Time\" is text, as quotes only make a name")
                .hasMessageContaining("${Event Time}");
    }

    @Test
    void quotedNameSelectedWithANameIsRefused() {
        assertThatThrownBy(() -> table("from index_view select \"annotation:Status\" as Status"))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining("\"annotation:Status\" is text, as quotes only make a name")
                .hasMessageContaining("A column of fixed text is written with a function, as concat('text')");
    }

    @Test
    void fixedTextIsSelectedWithAFunction() {
        final TableSettings table = table("from index_view select concat('x') as Label");
        assertThat(column(table, "Label").getExpression()).isEqualTo("concat('x')");
    }

    @Test
    void filterCanNotHaveAnAggregate() {
        assertThatThrownBy(() -> table("from index_view filter count() > 1 select UserId"))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining("filter is worked out for each row, before any grouping");
    }

    @Test
    void columnCanNotHaveTheNameOfAFilterColumn() {
        assertThatThrownBy(() -> table("""
                from index_view
                filter lowerCase(UserId) = 'a'
                select UserId as filter_1"""))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining("uses the name 'filter_1', so a column can't be called it");
    }

    @ParameterizedTest
    @CsvSource(quoteCharacter = '"', delimiter = '|', value = {
            "from index_view select UserId where UserId = 'a' | Unexpected token WHERE after SELECT",
            "where UserId = 'a' select UserId                 | Required token FROM before WHERE",
            "from index_view sort UserId select UserId        | 'UserId' is not expected here",
            "from index_view select UserId sql 'x'            | Unexpected token SQL after SELECT",
            "from index_view where UserId = 'a' sql 'x'       | Unexpected token SQL after WHERE",
            "from index_view join t on UserId = t.U sql 'x'   | A sql clause must come straight after the data source",
            "from index_view bob 'x' select UserId            | 'bob 'x'' is not expected here",
            "from index_view select from                      | 'from' is a keyword"})
    void clausesAreChecked(final String query, final String message) {
        assertThatThrownBy(() -> create(query))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining(message);
    }

    @Test
    void evalNameInQuotesIsRefused() {
        assertThatThrownBy(() -> table("from index_view eval \"Total Bytes\" = sum(Bytes) select UserId"))
                .isInstanceOf(TokenException.class)
                .hasMessageContaining("Total Bytes");
    }

    @Test
    void evalNameInBracesIsTaken() {
        final TableSettings table = table("from index_view eval ${Total Bytes} = sum(Bytes) select ${Total Bytes}");
        assertThat(table.getColumns().getFirst().getExpression()).isEqualTo("sum(${Bytes})");
    }

    @ParameterizedTest
    @ValueSource(strings = {"join", "on", "starts", "ends", "like", "in", "is"})
    void reservedWordIsANameInBraces(final String word) {
        final TableSettings table = table("from index_view select ${" + word + "}");
        assertThat(table.getColumns().getFirst().getExpression()).isEqualTo("${" + word + "}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"join", "on", "starts", "ends", "like", "in", "is"})
    void reservedWordIsNotABareName(final String word) {
        assertThatThrownBy(() -> table("from index_view select " + word))
                .isInstanceOf(TokenException.class);
    }

    private String whereWithParams(final String condition) {
        return whereWithParamsExpression(condition).toString();
    }

    private ExpressionOperator whereWithParamsExpression(final String condition) {
        return create("from index_view where " + condition + " select UserId",
                List.of(new Param("env", "PROD"), new Param("from", "2024-07-01T09:00:00Z"), new Param("list", "a, b")))
                .getQuery()
                .getExpression();
    }

    private String where(final String condition) {
        return create("from index_view where " + condition + " select UserId")
                .getQuery()
                .getExpression()
                .toString();
    }

    private TableSettings table(final String query) {
        return create(query).getResultRequests().getFirst().getMappings().getFirst();
    }

    private static Column column(final TableSettings table, final String name) {
        final List<Column> columns = table.getColumns()
                .stream()
                .filter(column -> name.equals(column.getName()))
                .toList();
        assertThat(columns).hasSize(1);
        return columns.getFirst();
    }

    private SearchRequest create(final String query) {
        return create(query, List.of());
    }

    private SearchRequest create(final String query, final List<Param> params) {
        final DateTimeSettings dateTimeSettings = DateTimeSettings.builder().referenceTime(0L).build();
        final SearchRequest in = new SearchRequest(
                null,
                new QueryKey("test"),
                Query.builder().params(params).build(),
                new ArrayList<>(0),
                dateTimeSettings,
                false);
        final ExpressionContext expressionContext = ExpressionContext
                .builder()
                .dateTimeSettings(dateTimeSettings)
                .maxStringLength(100)
                .build();
        return new SearchRequestFactory(
                (keywordGroup, parentTableSettings) -> null,
                MockDataSourceResolver.getInstance(),
                () -> criteria -> null,
                MockSecurityContext.getInstance())
                .create(query, in, expressionContext);
    }
}
