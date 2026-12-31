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

package stroom.search;

import stroom.dataconnection.impl.DataConnectionStore;
import stroom.dataconnection.shared.CsvSettings;
import stroom.dataconnection.shared.DataColumn;
import stroom.dataconnection.shared.DataColumnType;
import stroom.dataconnection.shared.DataConnectionType;
import stroom.docref.DocRef;
import stroom.index.impl.IndexStore;
import stroom.index.shared.LuceneIndexDoc;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.DestroyReason;
import stroom.query.api.Result;
import stroom.query.api.ResultRequest;
import stroom.query.api.Row;
import stroom.query.api.SearchRequest;
import stroom.query.api.SearchResponse;
import stroom.query.api.TableResult;
import stroom.query.api.TableSettings;
import stroom.query.common.v2.ExpressionContextFactory;
import stroom.query.common.v2.JoinPushdown;
import stroom.query.common.v2.ResultStoreManager;
import stroom.query.language.SearchRequestFactory;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.GroupValues;
import stroom.query.language.functions.ValLong;
import stroom.test.AbstractCoreIntegrationTest;
import stroom.util.date.DateUtil;

import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/// StroomQL joins whose first source is a Lucene index, searched on this node with extraction, joined
/// to a CSV Data Connection. The index's `UserId` is indexed for searching; the extraction pipeline
/// gives the same value as `User`, which is what the joins use.
class TestLuceneSearchProviderJoinIntegration extends AbstractCoreIntegrationTest {

    private static final String UNKNOWN_STREAM_ID = "999999";

    private static boolean indexed;

    @Inject
    private CommonIndexingTestHelper commonIndexingTestHelper;
    @Inject
    private DataConnectionStore dataConnectionStore;
    @Inject
    private ResultStoreManager resultStoreManager;
    @Inject
    private SearchRequestFactory searchRequestFactory;
    @Inject
    private ExpressionContextFactory expressionContextFactory;
    @Inject
    private JoinPushdown joinPushdown;
    @Inject
    private IndexStore indexStore;

    private String users;

    @BeforeEach
    void setUp() {
        if (!indexed) {
            commonIndexingTestHelper.setup();
            indexed = true;
        }
        users = createCsv(
                List.of(new DataColumn("Name", DataColumnType.TEXT), new DataColumn("Team", DataColumnType.TEXT)),
                "Name,Team\nuser5,Red\nuser6,Blue\n");
    }

    @Override
    protected boolean cleanupBetweenTests() {
        return false;
    }

    @Test
    void indexEventsLeftJoinedToACsv() {
        final List<List<String>> rows = search("""
                from "Test index"
                left join "%s" as u on User = u.Name
                where UserId = 'user5' and Description contains 'e0567'
                  and EventTime >= datetime('2000-01-01T00:00:00.000Z')
                  and EventTime <= datetime('2016-01-02T00:00:00.000Z')
                select User, u.Team""".formatted(users), 2);

        assertThat(rows).hasSize(5).allSatisfy(row -> assertThat(row).containsExactly("user5", "Red"));
    }

    @Test
    void indexEventsRightJoinedToACsvGiveTheUserWithNoEventsToo() {
        final String withGhost = createCsv(
                List.of(new DataColumn("Name", DataColumnType.TEXT), new DataColumn("Team", DataColumnType.TEXT)),
                "Name,Team\nuser5,Red\nghost,Green\n");
        final List<List<String>> rows = search("""
                from "Test index"
                right join "%s" as u on User = u.Name
                group by u.Name, u.Team
                sort by u.Name
                select u.Name, u.Team, count() as Events""".formatted(withGhost), 3);

        // The ghost has no events, so its one row comes from the join once the index is searched.
        assertThat(rows).hasSize(2);
        assertThat(rows.getFirst()).containsExactly("ghost", "Green", "1");
        assertThat(rows.get(1).subList(0, 2)).containsExactly("user5", "Red");
        assertThat(Long.parseLong(rows.get(1).get(2))).isGreaterThan(1);
    }

    @Test
    void indexEventsKeptOnlyForUsersInTheCsvAndGrouped() {
        final List<List<String>> rows = search("""
                from "Test index"
                semi join "%s" as u on User = u.Name
                where EventTime >= datetime('2000-01-01T00:00:00.000Z')
                  and EventTime <= datetime('2016-01-02T00:00:00.000Z')
                group by User
                select User, count() as Events""".formatted(users), 2);

        assertThat(rows).isNotEmpty();
        assertThat(rows).extracting(row -> row.getFirst()).containsAnyOf("user5", "user6");
        assertThat(rows).extracting(row -> row.getFirst()).isSubsetOf("user5", "user6");
    }

    @Test
    void semiJoinOnAnIdFieldIsPushedDownToTheIndex() {
        // The CSV's columns are text, which never matches a number, so its ids are cast.
        final Map<String, Long> all = eventsPerStream("");
        assertThat(all).as("streams indexed").isNotEmpty();
        final String streamId = all.keySet().iterator().next();
        final String kept = "semi join \"" + createStreamsCsv(streamId) + "\" as s on StreamId = toLong(s.Id)";
        final String noneKept = "semi join \"" + createStreamsCsv(UNKNOWN_STREAM_ID)
                                + "\" as s on StreamId = toLong(s.Id)";

        assertThat(getPushedDownTerms(kept, streamId)).contains("StreamId in " + streamId);
        assertThat(eventsPerStream(kept)).containsExactlyEntriesOf(Map.of(streamId, all.get(streamId)));
        assertThat(eventsPerStream(noneKept)).isEmpty();
    }

    @Test
    void antiJoinOnAnIdFieldIsPushedDownToTheIndex() {
        final Map<String, Long> all = eventsPerStream("");
        assertThat(all).as("streams indexed").isNotEmpty();
        final String streamId = all.keySet().iterator().next();
        final String dropped = "anti join \"" + createStreamsCsv(streamId) + "\" as s on StreamId = toLong(s.Id)";
        final String noneDropped = "anti join \"" + createStreamsCsv(UNKNOWN_STREAM_ID)
                                   + "\" as s on StreamId = toLong(s.Id)";

        assertThat(getPushedDownTerms(dropped, streamId)).contains("NOT {StreamId in " + streamId + "}");
        final Map<String, Long> expected = new HashMap<>(all);
        expected.remove(streamId);
        assertThat(eventsPerStream(dropped)).containsExactlyInAnyOrderEntriesOf(expected);
        assertThat(eventsPerStream(noneDropped)).containsExactlyInAnyOrderEntriesOf(all);
    }

    @Test
    void indexEventsJoinedToTheSameUsersLaterEventsWithinADay() {
        // Joining the index's events to its later events needs its time field, and its default
        // extraction pipeline for the later events' fields. The index is put back afterwards.
        final DocRef index = indexStore.list()
                .stream()
                .filter(docRef -> "Test index".equals(docRef.getName()))
                .findFirst()
                .orElseThrow();
        final LuceneIndexDoc original = indexStore.readDocument(index);
        indexStore.writeDocument(original.copy()
                .timeField("EventTime")
                .defaultExtractionPipeline(commonIndexingTestHelper.getSearchResultPipeline())
                .build());
        try {
            checkEventsJoinedToTheSameUsersLaterEventsWithinADay();
        } finally {
            indexStore.writeDocument(indexStore.readDocument(index).copy()
                    .timeField(original.getTimeField())
                    .defaultExtractionPipeline(original.getDefaultExtractionPipeline())
                    .build());
        }
    }

    private void checkEventsJoinedToTheSameUsersLaterEventsWithinADay() {
        final String eventTimes = """
                  and first.EventTime >= datetime('2000-01-01T00:00:00.000Z')
                  and first.EventTime <= datetime('2016-01-02T00:00:00.000Z')""";
        final List<List<String>> rows = search("""
                from "Test index" as first
                join "Test index" as later on first.User = later.User within P1D after first.EventTime
                where first.UserId = 'user5' and first.Description contains 'e0567'
                %s
                select first.User, first.EventTime, later.EventTime""".formatted(eventTimes), 3);

        // Every event of the user, to work out what the join should give.
        final List<Long> userEventTimes = search("""
                from "Test index"
                where UserId = 'user5'
                select EventTime""", 1)
                .stream()
                .map(row -> DateUtil.parseNormalDateTimeString(row.getFirst()))
                .toList();
        final List<List<String>> anchors = search("""
                from "Test index" as first
                where first.UserId = 'user5' and first.Description contains 'e0567'
                %s
                select first.User, first.EventTime""".formatted(eventTimes), 2);
        final List<List<String>> expected = new ArrayList<>();
        for (final List<String> anchor : anchors) {
            final long anchorTime = DateUtil.parseNormalDateTimeString(anchor.get(1));
            userEventTimes.stream()
                    .filter(time -> time >= anchorTime && time <= anchorTime + Duration.ofDays(1).toMillis())
                    .forEach(time -> expected.add(List.of(
                            anchor.get(0), anchor.get(1), DateUtil.createNormalDateTimeString(time))));
        }

        assertThat(anchors).hasSize(5);
        assertThat(rows).isNotEmpty().containsExactlyInAnyOrderElementsOf(expected);
    }

    private String createStreamsCsv(final String streamId) {
        return createCsv(List.of(new DataColumn("Id", DataColumnType.TEXT)), "Id\n" + streamId + "\n");
    }

    // The number of events in the time range of each stream, through the given join line.
    private Map<String, Long> eventsPerStream(final String joinLine) {
        final List<List<String>> rows = search("""
                from "Test index"
                %s
                where EventTime >= datetime('2000-01-01T00:00:00.000Z')
                  and EventTime <= datetime('2016-01-02T00:00:00.000Z')
                group by StreamId
                select StreamId, count() as Events""".formatted(joinLine), 2);
        final Map<String, Long> eventsPerStream = new LinkedHashMap<>();
        rows.forEach(row -> eventsPerStream.put(row.get(0), Long.parseLong(row.get(1))));
        return eventsPerStream;
    }

    // The where of the index search once a join line with one key is pushed down, as the join search
    // runner pushes it down, using the index's real fields.
    private String getPushedDownTerms(final String joinLine, final String key) {
        final SearchRequest request = createRequest("""
                from "Test index"
                %s
                select StreamId""".formatted(joinLine));
        final JoinPushdown.Keys keys = JoinPushdown.Keys.forJoin(request.getQuery().getJoins().getFirst());
        keys.add(GroupValues.joinKey(ValLong.create(Long.parseLong(key))));
        return joinPushdown.apply(request.getQuery(), List.of(keys), Map.of()).getExpression().toString();
    }

    private String createCsv(final List<DataColumn> columns, final String data) {
        final DocRef docRef = dataConnectionStore.createDocument("CSV " + UUID.randomUUID());
        dataConnectionStore.writeDocument(dataConnectionStore.readDocument(docRef).copy()
                .sourceType(DataConnectionType.CSV)
                .csv(CsvSettings.builder()
                        .columns(columns)
                        .data(data)
                        .build())
                .build());
        return docRef.getName();
    }

    private SearchRequest createRequest(final String stroomQl) {
        final SearchRequest sampleRequest = new SearchRequest(
                null, null, null, null, DateTimeSettings.builder().build(), false);
        final ExpressionContext expressionContext = expressionContextFactory.createContext(sampleRequest);
        return searchRequestFactory.create(stroomQl, sampleRequest, expressionContext);
    }

    // Runs a query with the search result extraction pipeline, as the index's own tests do, and
    // returns the values of the selected fields, failing on any error or warning.
    private List<List<String>> search(final String stroomQl, final int selectedFields) {
        final SearchRequest parsed = createRequest(stroomQl);
        final ResultRequest resultRequest = parsed.getResultRequests().getFirst();
        final TableSettings tableSettings = resultRequest.getMappings().getFirst().copy()
                .extractionPipeline(commonIndexingTestHelper.getSearchResultPipeline())
                .build();
        final SearchRequest request = parsed.copy()
                .resultRequests(List.of(resultRequest.copy().mappings(List.of(tableSettings)).build()))
                .build();

        final SearchResponse response = resultStoreManager.search(request);
        resultStoreManager.destroy(response.getKey(), DestroyReason.NO_LONGER_NEEDED);
        assertThat(response.getErrorMessages()).as("errors and warnings").isNullOrEmpty();
        assertThat(response.complete()).as("search is complete").isTrue();

        final List<List<String>> rows = new ArrayList<>();
        for (final Result result : response.getResults()) {
            for (final Row row : ((TableResult) result).getRows()) {
                final List<String> values = new ArrayList<>();
                for (final String value : row.getValues().subList(0, selectedFields)) {
                    values.add(value == null
                            ? ""
                            : value);
                }
                rows.add(values);
            }
        }
        return rows;
    }
}
