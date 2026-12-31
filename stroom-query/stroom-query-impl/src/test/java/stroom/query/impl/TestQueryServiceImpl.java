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

import stroom.dashboard.impl.ColumnValuesFinder;
import stroom.dashboard.impl.logging.SearchEventLog;
import stroom.dashboard.shared.DashboardSearchResponse;
import stroom.dashboard.shared.DownloadSearchResultFileType;
import stroom.docref.DocRef;
import stroom.query.api.Column;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.Format;
import stroom.query.api.Query;
import stroom.query.api.QueryKey;
import stroom.query.api.ResultRequest;
import stroom.query.api.ResultRequest.ResultStyle;
import stroom.query.api.SearchRequest;
import stroom.query.api.TableSettings;
import stroom.query.api.UserTimeZone;
import stroom.query.api.datasource.QueryField;
import stroom.query.common.v2.DataStore;
import stroom.query.common.v2.ExpressionContextFactory;
import stroom.query.common.v2.ExpressionPredicateFactory;
import stroom.query.common.v2.Item;
import stroom.query.common.v2.Key;
import stroom.query.common.v2.KeyFactory;
import stroom.query.common.v2.ResultCreator;
import stroom.query.common.v2.ResultStore;
import stroom.query.common.v2.ResultStoreManager;
import stroom.query.common.v2.ResultStoreManager.RequestAndStore;
import stroom.query.language.DataSourceResolver;
import stroom.query.language.SearchRequestFactory;
import stroom.query.language.functions.ValDateTime;
import stroom.query.shared.DownloadQueryResultsRequest;
import stroom.query.shared.QueryColumnValuesRequest;
import stroom.query.shared.QueryContext;
import stroom.query.shared.QuerySearchRequest;
import stroom.resource.api.ResourceStore;
import stroom.security.api.SecurityContext;
import stroom.security.shared.AppPermission;
import stroom.util.shared.ErrorMessage;
import stroom.util.shared.ResourceKey;
import stroom.util.shared.ResultPage;
import stroom.util.shared.Severity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

class TestQueryServiceImpl {

    private static final QueryKey QUERY_KEY = new QueryKey("key");
    private static final UserTimeZone LONDON = UserTimeZone.fromId("Europe/London");
    private static final UserTimeZone TOKYO = UserTimeZone.fromId("Asia/Tokyo");
    private static final DocRef EVENTS = new DocRef("Index", "events", "events");

    private final ResultStoreManager resultStoreManager = Mockito.mock(ResultStoreManager.class);
    private final ResourceStore resourceStore = Mockito.mock(ResourceStore.class);
    private final ColumnValuesFinder columnValuesFinder = Mockito.mock(ColumnValuesFinder.class);
    private final DataStore dataStore = Mockito.mock(DataStore.class);

    // The table of a search is in the zone of the query's timezone clause, so the values that are offered for one
    // of its columns are too, and not in the zone of the user's preference, which the request carries
    @Test
    void columnValuesAreInTheZoneOfTheTimezoneClause() {
        final QueryServiceImpl service = service(realSearchRequestFactory());

        service.getColumnValues(columnValuesRequest("from events timezone 'Asia/Tokyo' select EventTime"));

        assertThat(columnValuesSettings().getTimeZone()).isEqualTo(TOKYO);
        // The rest of the settings are those of the user.
        assertThat(columnValuesSettings().getLocalZoneId()).isEqualTo("Europe/Paris");
    }

    @Test
    void columnValuesOfAQueryWithNoClauseAreInTheZoneOfTheUser() {
        final QueryServiceImpl service = service(realSearchRequestFactory());

        service.getColumnValues(columnValuesRequest("from events select EventTime"));

        assertThat(columnValuesSettings().getTimeZone()).isEqualTo(LONDON);
    }

    // A download is written in the zone of the query's timezone clause, as the table that it is a download of is
    // shown: half past midnight UTC is 09:30 in Tokyo and 01:30 in London, which is the user's preference
    @Test
    void downloadIsWrittenInTheZoneOfTheCompiledQuery(@TempDir final Path tempDir) throws IOException {
        final Path file = tempDir.resolve("download.csv");
        final String written = download(file, settings(TOKYO));

        assertThat(written).contains("2024-07-01T09:30:00.000+0900");
        assertThat(written).doesNotContain("01:30:00");
    }

    // A compiled request with no settings of its own leaves the download in the zone that the request carries
    @Test
    void downloadOfARequestWithNoCompiledSettingsIsInTheZoneOfTheUser(@TempDir final Path tempDir)
            throws IOException {
        final Path file = tempDir.resolve("download.csv");
        final String written = download(file, null);

        assertThat(written).contains("2024-07-01T01:30:00.000+0100");
    }

    @Test
    void resultSettingsAreThoseOfTheCompiledRequest() {
        final QuerySearchRequest sent = searchRequest("from events select EventTime");
        final SearchRequest compiled = SearchRequest.builder().dateTimeSettings(settings(TOKYO)).build();

        assertThat(QueryServiceImpl.resultDateTimeSettings(sent, compiled)).isEqualTo(settings(TOKYO));
        assertThat(QueryServiceImpl.resultDateTimeSettings(sent, SearchRequest.builder().build()))
                .isEqualTo(settings(LONDON));
        assertThat(QueryServiceImpl.resultDateTimeSettings(sent, null)).isEqualTo(settings(LONDON));
        assertThat(QueryServiceImpl.resultDateTimeSettings(
                QuerySearchRequest.builder().query("from events").build(), null)).isNull();
    }

    // Downloads the one row of a search whose query was compiled with the given settings, and gives what is written.
    private String download(final Path file, final DateTimeSettings compiledSettings) throws IOException {
        final Column column = Column.builder()
                .id("EventTime")
                .name("EventTime")
                .expression("${EventTime}")
                .format(Format.builder().type(Format.Type.DATE_TIME).build())
                .visible(true)
                .build();
        final SearchRequest compiled = SearchRequest.builder()
                .key(QUERY_KEY)
                .query(Query.builder().dataSource(EVENTS).expression(ExpressionOperator.builder().build()).build())
                .addResultRequests(ResultRequest.builder()
                        .componentId(SearchRequestFactory.TABLE_COMPONENT_ID)
                        .resultStyle(ResultStyle.TABLE)
                        .addMappings(TableSettings.builder().addColumns(column).build())
                        .build())
                .dateTimeSettings(compiledSettings)
                .build();
        final SearchRequestFactory searchRequestFactory = Mockito.mock(SearchRequestFactory.class);
        Mockito.when(searchRequestFactory.create(Mockito.anyString(), Mockito.any(), Mockito.any()))
                .thenReturn(compiled);

        // The store has one row, of half past midnight UTC on 1 July 2024.
        final Item item = Mockito.mock(Item.class);
        Mockito.when(item.getValue(0)).thenReturn(ValDateTime.create(Instant.parse("2024-07-01T00:30:00Z")));
        Mockito.when(item.getKey()).thenReturn(Mockito.mock(Key.class));
        Mockito.when(dataStore.getColumns()).thenReturn(List.of(column));
        Mockito.when(dataStore.getKeyFactory()).thenReturn(Mockito.mock(KeyFactory.class));
        Mockito.doAnswer(invocation -> {
            invocation.<Consumer<Item>>getArgument(5).accept(item);
            return null;
        }).when(dataStore).fetch(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any());
        // The search gives the store to what writes the download.
        Mockito.when(resultStoreManager.search(Mockito.any(RequestAndStore.class), Mockito.any()))
                .thenAnswer(invocation -> {
                    final RequestAndStore requestAndStore = invocation.getArgument(0);
                    final Map<String, ResultCreator> creators = invocation.getArgument(1);
                    final ResultRequest resultRequest = requestAndStore.searchRequest().getResultRequests().getFirst();
                    creators.get(resultRequest.getComponentId()).create(dataStore, resultRequest);
                    return null;
                });
        final ResourceKey resourceKey = new ResourceKey("download", "download.csv");
        Mockito.when(resourceStore.createTempFile(Mockito.anyString())).thenReturn(resourceKey);
        Mockito.when(resourceStore.getTempFile(resourceKey)).thenReturn(file);

        service(searchRequestFactory).downloadSearchResults(new DownloadQueryResultsRequest(
                searchRequest("from events select EventTime"), DownloadSearchResultFileType.CSV, false, 100));

        return Files.readString(file);
    }

    // The settings that the finder of a column's values was given.
    private DateTimeSettings columnValuesSettings() {
        final ArgumentCaptor<DateTimeSettings> settings = ArgumentCaptor.forClass(DateTimeSettings.class);
        Mockito.verify(columnValuesFinder).find(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), settings.capture());
        return settings.getValue();
    }

    private static QueryColumnValuesRequest columnValuesRequest(final String query) {
        return new QueryColumnValuesRequest(searchRequest(query), null, null, null, null);
    }

    // A request as a user whose preference is London sends it.
    private static QuerySearchRequest searchRequest(final String query) {
        return QuerySearchRequest.builder()
                .queryKey(QUERY_KEY)
                .query(query)
                .queryContext(QueryContext.builder().dateTimeSettings(settings(LONDON)).build())
                .build();
    }

    private static DateTimeSettings settings(final UserTimeZone timeZone) {
        return DateTimeSettings.builder()
                .timeZone(timeZone)
                .localZoneId("Europe/Paris")
                .referenceTime(1_719_835_200_000L)
                .build();
    }

    // A service whose searches have a store with the mocked data, and that lets every user do everything.
    @SuppressWarnings("unchecked")
    private QueryServiceImpl service(final SearchRequestFactory searchRequestFactory) {
        final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
        Mockito.when(securityContext.secureResult(Mockito.any(AppPermission.class), Mockito.any(Supplier.class)))
                .thenAnswer(invocation -> ((Supplier<Object>) invocation.getArgument(1)).get());
        final ResultStore resultStore = Mockito.mock(ResultStore.class);
        Mockito.when(resultStore.getData(Mockito.anyString())).thenReturn(dataStore);
        Mockito.when(resultStoreManager.getResultStore(Mockito.any()))
                .thenAnswer(invocation -> new RequestAndStore(invocation.getArgument(0), resultStore));
        return new QueryServiceImpl(
                null,
                null,
                Mockito.mock(SearchEventLog.class),
                securityContext,
                null,
                null,
                null,
                null,
                resultStoreManager,
                null,
                searchRequestFactory,
                new ExpressionContextFactory(),
                resourceStore,
                new ExpressionPredicateFactory(),
                columnValuesFinder,
                null);
    }

    // The factory of search requests, with a data source that has a date field `EventTime`.
    @SuppressWarnings("unchecked")
    private static SearchRequestFactory realSearchRequestFactory() {
        final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
        Mockito.when(securityContext.useAsReadResult(Mockito.any()))
                .thenAnswer(invocation -> ((Supplier<Object>) invocation.getArgument(0)).get());
        final DataSourceResolver dataSourceResolver = Mockito.mock(DataSourceResolver.class);
        Mockito.when(dataSourceResolver.resolveDataSourceRef(Mockito.anyString())).thenReturn(EVENTS);
        return new SearchRequestFactory(
                (show, parentTableSettings) -> parentTableSettings,
                dataSourceResolver,
                () -> criteria -> ResultPage.createUnboundedList(List.of(QueryField.createDate("EventTime"))),
                securityContext);
    }

    @Test
    void responseWithNoHintsIsAsItWas() {
        final DashboardSearchResponse response = response(List.of(new ErrorMessage(Severity.ERROR, "An error")));
        assertThat(QueryServiceImpl.withHints(response, List.of())).isSameAs(response);
        assertThat(QueryServiceImpl.withHints(null, List.of("A hint"))).isNull();
    }

    @Test
    void hintsOfCompilingAreWarningsAfterTheMessagesOfTheSearch() {
        final DashboardSearchResponse response = response(List.of(new ErrorMessage(Severity.ERROR, "An error")));

        final DashboardSearchResponse withHints = QueryServiceImpl.withHints(response,
                List.of("One hint", "Another hint"));

        assertThat(withHints.getErrorMessages()).containsExactly(
                new ErrorMessage(Severity.ERROR, "An error"),
                new ErrorMessage(Severity.WARNING, "One hint"),
                new ErrorMessage(Severity.WARNING, "Another hint"));
        // The rest of the response is kept.
        assertThat(withHints.getNode()).isEqualTo("node1");
        assertThat(withHints.getQueryKey()).isEqualTo(QUERY_KEY);
        assertThat(withHints.getHighlights()).containsExactly("word");
        assertThat(withHints.getErrors()).isEmpty();
        assertThat(withHints.getTokenError()).isNull();
        assertThat(withHints.isComplete()).isTrue();
        assertThat(withHints.getResults()).isNull();
    }

    @Test
    void responseWithNoMessagesGetsTheHints() {
        assertThat(QueryServiceImpl.withHints(response(null), List.of("A hint")).getErrorMessages())
                .containsExactly(new ErrorMessage(Severity.WARNING, "A hint"));
    }

    // The search compiles the expressions of the columns again, and has their hints among its own messages.
    @Test
    void hintThatTheSearchAlreadyHasIsNotAddedTwice() {
        final DashboardSearchResponse response = response(List.of(
                new ErrorMessage(Severity.WARNING, "A hint"),
                new ErrorMessage(Severity.WARNING, "A hint of a node", "node2"),
                new ErrorMessage(Severity.ERROR, "The text of an error")));

        assertThat(QueryServiceImpl.withHints(response, List.of("A hint", "A hint of a node"))).isSameAs(response);
        // An error with the words of a hint is not that hint.
        assertThat(QueryServiceImpl.withHints(response, List.of("A hint", "The text of an error", "New"))
                .getErrorMessages())
                .containsExactly(
                        new ErrorMessage(Severity.WARNING, "A hint"),
                        new ErrorMessage(Severity.WARNING, "A hint of a node", "node2"),
                        new ErrorMessage(Severity.ERROR, "The text of an error"),
                        new ErrorMessage(Severity.WARNING, "The text of an error"),
                        new ErrorMessage(Severity.WARNING, "New"));
    }

    private static DashboardSearchResponse response(final List<ErrorMessage> messages) {
        return new DashboardSearchResponse("node1", QUERY_KEY, Set.of("word"), null, null, true, null, messages);
    }
}
