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

import stroom.docref.DocRef;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.Param;
import stroom.query.api.Query;
import stroom.query.api.QueryKey;
import stroom.query.api.ResultRequest;
import stroom.query.api.SearchRequest;
import stroom.query.api.UserTimeZone;
import stroom.query.api.datasource.QueryField;
import stroom.query.api.token.TokenException;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.UserTimeZoneUtil;
import stroom.security.mock.MockSecurityContext;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// The `timezone` clause of StroomQL, which sets the time zone that a query is in.
///
/// Every data source has a date field `EventTime` and text fields `Name`, `Team` and `timezone`.
class TestSearchRequestFactoryTimezone {

    private static final UserTimeZone TOKYO = UserTimeZone.fromId("Asia/Tokyo");
    private static final long REFERENCE_TIME = 1_719_835_200_000L;

    private final SearchRequestFactory factory = new SearchRequestFactory(
            (keywordGroup, parentTableSettings) -> null,
            MockDataSourceResolver.getInstance(),
            () -> criteria -> ResultPage.createUnboundedList(List.of(
                    QueryField.createDate("EventTime"),
                    QueryField.createText("Name"),
                    QueryField.createText("Team"),
                    QueryField.createText("timezone"))),
            MockSecurityContext.getInstance());

    @ParameterizedTest
    @ValueSource(strings = {"Europe/London", "America/Argentina/Buenos_Aires", "+05:30", "-08:00"})
    void zoneOfTheClauseIsThatOfTheSearch(final String id) {
        final String written = "'" + id + "'";
        final SearchRequest request = create("from events timezone " + written + " select Name", TOKYO);

        assertThat(request.getDateTimeSettings().getTimeZone()).isEqualTo(UserTimeZone.fromId(id));
        assertThat(UserTimeZoneUtil.getZoneId(request.getDateTimeSettings())).isEqualTo(ZoneId.of(id));
        // The rest of the settings of the search are kept.
        assertThat(request.getDateTimeSettings().getReferenceTime()).isEqualTo(REFERENCE_TIME);
        assertThat(request.getDateTimeSettings().getLocalZoneId()).isEqualTo("Europe/Paris");
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"Europe/London\"", "\"\"\"Europe/London\"\"\""})
    void zoneIsTextInAnyQuotes(final String written) {
        final SearchRequest request = create("from events timezone " + written + " select Name", TOKYO);

        assertThat(request.getDateTimeSettings().getTimeZone()).isEqualTo(UserTimeZone.fromId("Europe/London"));
    }

    @Test
    void utcIsUtc() {
        final SearchRequest request = create("from events timezone 'UTC' select Name", TOKYO);

        assertThat(request.getDateTimeSettings().getTimeZone()).isEqualTo(UserTimeZone.utc());
        assertThat(UserTimeZoneUtil.getZoneId(request.getDateTimeSettings())).isEqualTo(ZoneOffset.UTC);
    }

    // The clause comes before the preference of the user, which the request carries
    @Test
    void queryWithNoClauseIsInTheZoneOfTheRequest() {
        final SearchRequest request = create("from events select Name", TOKYO);

        assertThat(request.getDateTimeSettings().getTimeZone()).isEqualTo(TOKYO);
    }

    // What the author writes with no offset is in the zone of the clause, in every part of the query
    @Test
    void queryIsCompiledInTheZoneOfTheClause() {
        final SearchRequest request = create("""
                from events
                timezone 'Europe/London'
                eval Late = EventTime > datetime('2024-07-01 09:00')
                select Late""", TOKYO);

        assertThat(columnExpression(request)).contains("datetime('2024-07-01T08:00:00Z')");

        final SearchRequest inTokyo = create("""
                from events
                eval Late = EventTime > datetime('2024-07-01 09:00')
                select Late""", TOKYO);
        assertThat(columnExpression(inTokyo)).contains("datetime('2024-07-01T00:00:00Z')");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "from events timezone 'Europe/London' where Name = 'a' select Name",
            "from events timezone 'Europe/London' eval N = upperCase(Name) select N",
            "from events timezone 'Europe/London' where Name = 'a' group by Name having count() > 1 "
            + "limit 5 select Name, count()",
            "from events TIMEZONE 'Europe/London' select Name",
            "from events\n// The zone of the office\ntimezone 'Europe/London'\nselect Name",
            "from events as e join hr as h on e.Name = h.Name timezone 'Europe/London' select e.Name",
            "from events as e left join hr as h on e.Name = h.Name timezone 'Europe/London' where e.Team = 'a' "
            + "select e.Name"})
    void clauseIsAfterFromAndTheJoinLines(final String stroomQl) {
        assertThat(create(stroomQl, TOKYO).getDateTimeSettings().getTimeZone())
                .isEqualTo(UserTimeZone.fromId("Europe/London"));
    }

    // The word is only the clause where a zone follows it, so a field of the name is still a field
    @ParameterizedTest
    @ValueSource(strings = {
            "from events where timezone = 'Europe/London' select timezone",
            "from events eval timezone = upperCase(Name) select timezone",
            "from events sort by timezone select Name, timezone",
            "from events group by timezone select timezone, count()"})
    void fieldNamedTimezoneIsAField(final String stroomQl) {
        assertThat(create(stroomQl, TOKYO).getDateTimeSettings().getTimeZone()).isEqualTo(TOKYO);
    }

    @ParameterizedTest
    @ValueSource(strings = {"param('tz')", "param(\"tz\")", "param(tz)", "PARAM('tz')"})
    void parameterGivesTheZone(final String written) {
        final SearchRequest request = create("from events timezone " + written + " select Name", TOKYO,
                new Param("tz", "Europe/London"));

        assertThat(request.getDateTimeSettings().getTimeZone()).isEqualTo(UserTimeZone.fromId("Europe/London"));
    }

    // A parameter that is absent, or blank, leaves the clause out, so the zone is the next that there is, and the
    // search is told
    @Test
    void absentParameterLeavesTheClauseOut() {
        for (final Param[] params : new Param[][]{{}, {new Param("tz", "")}, {new Param("tz", " ")},
                {new Param("other", "Europe/London")}}) {
            final ExpressionContext expressionContext = expressionContext(TOKYO);
            final SearchRequest request = factory.create(
                    "from events timezone param('tz') select Name", request(TOKYO, params), expressionContext);

            assertThat(request.getDateTimeSettings().getTimeZone()).isEqualTo(TOKYO);
            assertThat(expressionContext.getHints().list())
                    .containsExactly("The timezone clause is left out, as the parameter 'tz' has no value, so the "
                                     + "query is not in a time zone of its own");
        }
    }

    @Test
    void clauseThatIsReadGivesNoHint() {
        final ExpressionContext expressionContext = expressionContext(TOKYO);
        factory.create("from events timezone param('tz') select Name",
                request(TOKYO, new Param("tz", "UTC")), expressionContext);

        assertThat(expressionContext.getHints().isEmpty()).isTrue();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "GMT|The parameter 'tz' gives the time zone 'GMT'. The time zone 'GMT' is written 'UTC'",
            "+0100|The parameter 'tz' gives the time zone '+0100'. The time zone '+0100' is written '+01:00'",
            "europe/london|The parameter 'tz' gives the time zone 'europe/london'. The time zone 'europe/london' is "
            + "written 'Europe/London'",
            "Mars/Base|The parameter 'tz' gives the time zone 'Mars/Base'. 'Mars/Base' is not a time zone that is "
            + "known"})
    void parameterWithAZoneThatIsNotOneIsRefused(final String value, final String message) {
        assertRefused("from events timezone param('tz') select Name", message, new Param("tz", value));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '"', value = {
            "'GMT'|The time zone 'GMT' is written 'UTC'",
            "'Z'|The time zone 'Z' is written 'UTC'",
            "'+0100'|The time zone '+0100' is written '+01:00'",
            "'Etc/GMT+1'|The time zone 'Etc/GMT+1' is written '-01:00', as the sign of an Etc id is reversed",
            "'europe/london'|The time zone 'europe/london' is written 'Europe/London'",
            "' Europe/London'|The time zone ' Europe/London' is written 'Europe/London', with no space around it",
            "'CET'|The time zone 'CET' doesn't say which place's changes of the clock it follows",
            "'+19:00'|'+19:00' is not an offset that there is",
            "'Mars/Base'|'Mars/Base' is not a time zone that is known. Write 'UTC', an offset such as '+01:00', or a "
            + "place such as 'Europe/London'",
            "''|A time zone can't be blank",
            "' '|A time zone can't be blank"})
    void zoneThatIsNotOneIsRefused(final String written, final String message) {
        assertRefused("from events timezone " + written + " select Name", message);
    }

    @Test
    void clauseOutOfItsPlaceIsRefused() {
        final String place = "A timezone clause is written after from and the join lines, and before where, as in "
                             + "timezone 'Europe/London' or timezone param('tz')";
        assertRefused("from events where Name = 'a' timezone 'UTC' select Name", place);
        assertRefused("from events eval N = Name timezone 'UTC' select N", place);
        assertRefused("from events select Name timezone 'UTC'", place);
        assertRefused("from events sort by Name timezone 'UTC' select Name", place);
        assertRefused("from events timezone 'UTC' timezone 'Europe/London' select Name",
                "The query already has a timezone clause, and has one time zone");
        assertRefused("from events timezone 'UTC' where Name = 'a' timezone 'UTC' select Name",
                "The query already has a timezone clause, and has one time zone");
    }

    // A clause that is out of its place is said to be so, whatever its zone, as its place is the first thing to
    // put right
    @Test
    void placeOfTheClauseIsCheckedBeforeTheSpellingOfItsZone() {
        final String place = "A timezone clause is written after from and the join lines, and before where";
        assertRefused("from events where Name = 'a' timezone 'GMT' select Name", place);
        assertRefused("from events select Name timezone 'Mars/Base'", place);
        assertRefused("from events where Name = 'a' timezone param('tz') select Name", place,
                new Param("tz", "GMT"));
        assertRefused("from events timezone 'GMT' timezone 'Europe/London' select Name",
                "The query already has a timezone clause, and has one time zone");
    }

    @Test
    void bracketedQueryHasNoClauseOfItsOwn() {
        final String message = "A bracketed query can't have a timezone clause, as one time zone holds for the whole "
                               + "query. Write it in the outer query, after its from and join lines";
        assertRefused("from events as e semi join (from teams timezone 'UTC' group by Team select Team) as t "
                      + "on e.Team = t.Team select e.Name", message);
        assertRefused("from events as e join (from teams timezone param('tz') select Team) as t "
                      + "on e.Team = t.Team select e.Name", message);
        assertThatThrownBy(() -> create(
                "from events where Team in (from teams timezone 'UTC' select Team) select Name", TOKYO))
                .isInstanceOf(TokenException.class);
        // The zone of the outer query holds for it.
        assertThat(create("from events timezone 'Europe/London' where Team in (from teams select Team) select Name",
                TOKYO).getDateTimeSettings().getTimeZone()).isEqualTo(UserTimeZone.fromId("Europe/London"));
        assertThat(create("from events as e join (from teams group by Team select Team) as t on e.Team = t.Team "
                          + "timezone 'Europe/London' select e.Name",
                TOKYO).getDateTimeSettings().getTimeZone()).isEqualTo(UserTimeZone.fromId("Europe/London"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "from events timezone 'UTC', 'Europe/London' select Name",
            "from events timezone 'UTC' 'Europe/London' select Name",
            "from events timezone param() select Name",
            "from events timezone param('a', 'b') select Name",
            "from events timezone upperCase('utc') select Name",
            "from events timezone select Name",
            "from events timezone Europe/London select Name",
            "timezone 'UTC' from events select Name"})
    void clauseThatIsNotOneZoneIsRefused(final String stroomQl) {
        assertThatThrownBy(() -> create(stroomQl, TOKYO))
                .as(stroomQl)
                .isInstanceOf(TokenException.class);
    }

    // The data source of a query is found for its help while it is typed, whether or not it has the clause
    @ParameterizedTest
    @ValueSource(strings = {
            "from events timezone 'Europe/London' where Name = 'a' select Name",
            "from events timezone 'Europe/London' select ",
            "from events timezone param('tz') where ",
            "from events timezone 'Europe/Lon",
            "from events timezone "})
    void dataSourceIsFoundInAQueryWithTheClause(final String stroomQl) {
        final List<DocRef> found = new ArrayList<>();
        factory.extractDataSourceOnly(stroomQl, found::add);

        assertThat(found).extracting(DocRef::getName).containsExactly("events");
    }

    @Test
    void joinedSourceAndSqlAreFoundInAQueryWithTheClause() {
        assertThat(factory.extractLastJoinDataSource(
                "from events as e join hr as h on e.Name = h.Name timezone 'Europe/London' where "))
                .map(DocRef::getName)
                .hasValue("hr");
        assertThat(factory.extractNativeQuery("from events sql \"\"\"select a from t\"\"\" timezone 'UTC' select "))
                .hasValue("select a from t");
    }

    private void assertRefused(final String stroomQl, final String message, final Param... params) {
        assertThatThrownBy(() -> create(stroomQl, TOKYO, params))
                .as(stroomQl)
                .isInstanceOf(TokenException.class)
                .hasMessageContaining(message);
    }

    private static String columnExpression(final SearchRequest request) {
        return request.getResultRequests().getFirst()
                .getMappings().getFirst()
                .getColumns().getFirst()
                .getExpression();
    }

    private SearchRequest create(final String stroomQl, final UserTimeZone timeZone, final Param... params) {
        return factory.create(stroomQl, request(timeZone, params), expressionContext(timeZone));
    }

    private static DateTimeSettings settings(final UserTimeZone timeZone) {
        return DateTimeSettings.builder()
                .timeZone(timeZone)
                .localZoneId("Europe/Paris")
                .referenceTime(REFERENCE_TIME)
                .build();
    }

    private static SearchRequest request(final UserTimeZone timeZone, final Param... params) {
        return new SearchRequest(
                null,
                new QueryKey("test"),
                Query.builder()
                        .params(params.length == 0
                                ? null
                                : List.of(params))
                        .build(),
                new ArrayList<ResultRequest>(0),
                settings(timeZone),
                false);
    }

    private static ExpressionContext expressionContext(final UserTimeZone timeZone) {
        return ExpressionContext
                .builder()
                .dateTimeSettings(settings(timeZone))
                .maxStringLength(100)
                .build();
    }
}
