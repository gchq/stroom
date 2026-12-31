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
import stroom.query.api.Expansion;
import stroom.query.api.Query;
import stroom.query.api.QueryKey;
import stroom.query.api.ResultRequest;
import stroom.query.api.SearchRequest;
import stroom.query.api.TableSettings;
import stroom.query.api.UserTimeZone;
import stroom.query.api.datasource.QueryField;
import stroom.query.api.token.TokenException;
import stroom.query.language.functions.ExpressionContext;
import stroom.security.mock.MockSecurityContext;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// The `expand` clause of StroomQL, as parsed into a [SearchRequest].
///
/// Every data source has a text field `UserId`, a field `Groups` and a text field `Doc`.
class TestSearchRequestFactoryExpand {

    private final SearchRequestFactory factory = new SearchRequestFactory(
            (keywordGroup, parentTableSettings) -> null,
            MockDataSourceResolver.getInstance(),
            () -> criteria -> ResultPage.createUnboundedList(List.of(
                    QueryField.createText("UserId"),
                    QueryField.createText("Groups"),
                    QueryField.createText("Doc"))),
            MockSecurityContext.getInstance());

    @Test
    void aQueryWithNoExpandHasNoExpansions() {
        assertThat(table("from events select UserId").getExpansions()).isNull();
    }

    @Test
    void expandAFieldAndTheNameIsItsOneValueAfter() {
        final TableSettings tableSettings = table("""
                from events
                expand Groups
                select UserId, Groups""");

        assertThat(tableSettings.getExpansions())
                .containsExactly(new Expansion("${Groups}", "__expand_1__", null));
        assertThat(column(tableSettings, "Groups").getExpression()).isEqualTo("${__expand_1__}");
        assertThat(column(tableSettings, "UserId").getExpression()).isEqualTo("${UserId}");
    }

    @Test
    void expandAnExpressionWithItsIndex() {
        final TableSettings tableSettings = table("""
                from events
                expand Team = parseJson(Doc)['groups'] with index i
                select Team, i""");

        assertThat(tableSettings.getExpansions()).containsExactly(new Expansion(
                "parseJson(${Doc})['groups']", "__expand_1__", "__expand_1_index__"));
        assertThat(column(tableSettings, "Team").getExpression()).isEqualTo("${__expand_1__}");
        assertThat(column(tableSettings, "i").getExpression()).isEqualTo("${__expand_1_index__}");
    }

    @Test
    void anEvalBeforeExpandReadsTheWholeListAndOneAfterReadsTheValue() {
        final TableSettings tableSettings = table("""
                from events
                eval Count = length(Groups)
                expand Groups
                eval Upper = upperCase(Groups)
                select Count, Upper""");

        assertThat(column(tableSettings, "Count").getExpression()).isEqualTo("length(${Groups})");
        assertThat(column(tableSettings, "Upper").getExpression()).isEqualTo("upperCase(${__expand_1__})");
    }

    @Test
    void anExpandOfAnEvalsNameExpandsItsExpression() {
        final TableSettings tableSettings = table("""
                from events
                eval g = parseJson(Doc)['groups']
                expand g
                select g""");

        assertThat(tableSettings.getExpansions())
                .containsExactly(new Expansion("parseJson(${Doc})['groups']", "__expand_1__", null));
    }

    @Test
    void eachExpandHasFieldsOfItsOwnAndCanReadAnEarlierOne() {
        final TableSettings tableSettings = table("""
                from events
                expand Groups
                expand Letters = concat(Groups, '!')
                select Groups, Letters""");

        assertThat(tableSettings.getExpansions()).containsExactly(
                new Expansion("${Groups}", "__expand_1__", null),
                new Expansion("concat(${__expand_1__}, '!')", "__expand_2__", null));
        assertThat(column(tableSettings, "Letters").getExpression()).isEqualTo("${__expand_2__}");
    }

    @Test
    void filterAndGroupByAfterExpandReadTheValue() {
        final TableSettings tableSettings = table("""
                from events
                expand Groups
                filter Groups = 'admin'
                group by Groups
                select Groups, count() as Users""");

        assertThat(column(tableSettings, "Groups").getExpression()).isEqualTo("${__expand_1__}");
        assertThat(column(tableSettings, "Groups").getGroup()).isZero();
        assertThat(tableSettings.getValueFilter().toString()).contains("Groups");
    }

    @Test
    void expandComesAmongTheEvalsBeforeFilter() {
        assertThat(table("from events where UserId = 'a' eval x = 1 expand Groups window EventTime by P1D "
                         + "select count() as Events").getExpansions()).hasSize(1);
        assertRefused("from events filter UserId = 'a' expand Groups select Groups", "EXPAND");
        assertRefused("from events expand Groups where UserId = 'a' select Groups", "WHERE");
    }

    @Test
    void mistakesAreRefused() {
        assertRefused("from events expand Groups with position i select Groups",
                "Expected 'index' and a name for the position of each value, as in 'expand Groups with index i'");
        assertRefused("from events expand Groups with index Groups select Groups",
                "The position of each value needs a name of its own");
        assertRefused("from events expand n = count() select n",
                "expand makes rows of each row's list, so it can't use an aggregate, such as count()");
    }

    @Test
    void aFunctionOfTheWindowIsRefusedAsTheRowsAreMadeBeforeTheyAreInWindows() {
        final String message = "expand makes rows before they are put into windows, so it can't use a function of "
                               + "the window, such as windowStart()";
        assertRefused("from events window EventTime by P1D expand d = windowStart() select d, count() as Events",
                message);
        assertRefused("from events window EventTime by P1D eval d = toList(windowEnd()) expand d "
                      + "select d, count() as Events", message);
    }

    private void assertRefused(final String stroomQl, final String message) {
        assertThatThrownBy(() -> table(stroomQl))
                .as(stroomQl)
                .isInstanceOf(TokenException.class)
                .hasMessageContaining(message);
    }

    private Column column(final TableSettings tableSettings, final String name) {
        return tableSettings
                .getColumns()
                .stream()
                .filter(column -> name.equals(column.getName()))
                .findFirst()
                .orElseThrow();
    }

    private TableSettings table(final String stroomQl) {
        final DateTimeSettings utc = DateTimeSettings.builder().timeZone(UserTimeZone.utc()).referenceTime(0L).build();
        final SearchRequest in = new SearchRequest(
                null,
                new QueryKey("test"),
                Query.builder().build(),
                new ArrayList<ResultRequest>(0),
                utc,
                false);
        final ExpressionContext expressionContext = ExpressionContext
                .builder()
                .dateTimeSettings(utc)
                .maxStringLength(100)
                .build();
        return factory.create(stroomQl, in, expressionContext).getResultRequests().getFirst().getMappings().getFirst();
    }
}
