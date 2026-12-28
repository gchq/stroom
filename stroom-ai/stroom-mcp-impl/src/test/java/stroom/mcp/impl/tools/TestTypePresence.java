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

package stroom.mcp.impl.tools;

import stroom.ai.api.ElasticEsql;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.PlannedField;
import stroom.ai.impl.tools.indexing.PlannedValues;
import stroom.ai.impl.tools.query.IndexSearches;
import stroom.docref.DocRef;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;

/// verify_index's planned fields filled in by event type: the presence check over the events read and the table of
/// every document of the streams.
class TestTypePresence {

    private static final FieldPlan PLAN = FieldPlan.of("elasticsearch", "acme", "@timestamp", List.of(
            PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
            PlannedField.of("event.code", "keyword", "EventDetail/TypeId"),
            PlannedField.of("user.name", "keyword", "EventSource/User/Id"),
            PlannedField.of("source.ip", "ip", "EventSource/Client/IPAddress"),
            PlannedField.of("message", "text", "EventDetail/Description"),
            PlannedField.constant("event.module", "acme", "The source")));
    private static final IndexChecks.Dashboard DASHBOARD = new IndexChecks.Dashboard("d", "ACME-VERIFY",
            new DocRef("Index", "i"), List.of(), 1000);
    private static final DocRef ELASTIC = new DocRef("ElasticIndex", "e");

    private final IndexSearches searches = Mockito.mock(IndexSearches.class);
    private final FakeIndex index = new FakeIndex();

    TestTypePresence() {
        index.answer(searches);
    }

    @Test
    void theTypeFieldIsThePlansFieldReadFromTheTypeId() {
        assertThat(TypePresence.typeField(PLAN)).isEqualTo("event.code");
        assertThat(TypePresence.typeField(FieldPlan.of("lucene", "acme", "EventTime", List.of(
                PlannedField.of("EventTime", "date", "EventTime/TimeCreated"))))).isNull();
    }

    @Test
    void constantsAndFieldsTheIndexDoesntListOrCantReadAreNotSearched() {
        final TypePresence.Fields fields = TypePresence.fields(PLAN, List.of("@timestamp", "event.code",
                "user.name", "message", "event.module"), List.of("message"));

        assertThat(fields.queried()).containsExactly("@timestamp", "event.code", "user.name");
        assertThat(fields.unlisted()).containsExactly("source.ip");
        assertThat(fields.unreadable()).containsExactly("message");
    }

    @Test
    void anIndexHoldingTheFieldsAsTheEventsGiveThemPassesTypeByType() {
        // Dates and text compared too, as the Events hold them.
        final EventsExpectations.Sample sample = sample(mixed());
        index.indexAsPlanned(PLAN, 6L, mixed(), id -> true);

        final Map<String, Object> check = check(sample, Set.of());

        assertThat(check).containsEntry("check", TypePresence.CHECK).containsEntry("pass", true)
                .containsEntry("counted", "by Stroom").containsEntry("types", 4).containsEntry("fields", 5);
    }

    @Test
    void aFieldMissingFromSomeOfATypesDocumentsFailsNamingTheTypeAndField() {
        // The ECS-only core check passed over a field missing from one event type when the others held it.
        index.indexAsPlanned(PLAN, 6L, mixed(), id -> true);
        index.docs.stream().filter(doc -> List.of("4625").equals(doc.get("event.code")))
                .forEach(doc -> doc.remove("source.ip"));

        final Map<String, Object> failed = check(sample(mixed()), Set.of());

        assertThat(failed).containsEntry("pass", false);
        assertThat(failed.get("mismatches")).isEqualTo(List.of("event.code 4625, source.ip: 0 documents hold it, 1 "
                                                               + "events read do"));
        // A field Elasticsearch dropped from some documents is noted, not failed.
        final Map<String, Object> noted = check(sample(mixed()), Set.of("source.ip"));
        assertThat(noted).containsEntry("pass", true).doesNotContainKey("mismatches");
        assertThat(noted.get("noted")).asList().singleElement().asString().startsWith("event.code 4625, source.ip");
    }

    @Test
    void aMissingTypeIsSaidByItsDocuments() {
        index.indexAsPlanned(PLAN, 6L, mixed(), id -> id != 4);

        final Map<String, Object> failed = check(sample(mixed()), Set.of());

        assertThat(failed).containsEntry("pass", false);
        assertThat((List<?>) failed.get("mismatches")).first().asString()
                .isEqualTo("event.code 4660: 0 documents, the Events give 1");
    }

    @Test
    void theTableShowsEachTypesFieldsAndFlagsOnlyEmptyFieldsAndTypesNotRead() {
        // A rare type past the events read, in one document of the stream, is never dropped from the table.
        index.indexAsPlanned(PLAN, 6L, mixed(), id -> true);
        index.indexAsPlanned(PLAN, 7L, List.of(event("4740", "carol", null, null)), id -> true);
        final TypePresence.Fields fields = TypePresence.fields(PLAN, null, List.of());

        final Map<String, Object> table = new TypePresence(searches, null).table(BuildToolCalls.context(), DASHBOARD,
                null, List.of(6L, 7L), "event.code", fields, Set.of("4625", "4624", "5157", "4660"));

        assertThat(table).containsEntry("type_field", "event.code")
                .containsEntry("counted", "by Stroom, every document of streams [6, 7]")
                .containsEntry("filled_in_every_type", List.of("@timestamp", "event.code", "user.name"))
                .doesNotContainKey("types_not_shown");
        assertThat(table.get("table")).isEqualTo("""
                | field | 4624 | 4625 | 4660 | 4740 | 5157 |
                |---|---|---|---|---|---|
                | (documents) | 1 | 1 | 1 | 1 | 1 |
                | source.ip | - | all | - | - | all |
                | message | all | all | all | - | all |""");
        assertThat(table.get("flags")).isEqualTo(List.of("Event types not among the events read, so their fields "
                                                         + "weren't checked against the Events: 4740 (1)"));
        assertThat(String.valueOf(table.get("next"))).startsWith("Show the user this table under a heading");
    }

    @Test
    void aFieldEmptyInEveryDocumentIsFlagged() {
        final List<String> records = List.of(event("4624", "alice", null, null), event("4624", "bob", null, null));
        index.indexAsPlanned(PLAN, 6L, records, id -> true);

        final Map<String, Object> table = new TypePresence(searches, null).table(BuildToolCalls.context(), DASHBOARD,
                null, List.of(6L), "event.code", TypePresence.fields(PLAN, List.of("@timestamp", "event.code",
                        "user.name", "message"), List.of()), Set.of("4624"));

        assertThat(table.get("flags")).isEqualTo(List.of("Empty in every document: message, source.ip (source.ip "
                                                         + "not listed by the index: no document gave a value)"));
    }

    @Test
    void theCommonestTypesAreShownWithEveryTypeNotAmongTheEventsRead() {
        final Map<String, TypePresence.Row> types = new LinkedHashMap<>();
        IntStream.rangeClosed(1, 12).forEach(n -> types.put("t" + n, new TypePresence.Row(100L - n, Map.of())));
        types.put("rare", new TypePresence.Row(1L, Map.of()));

        final List<String> shown = TypePresence.shown(types, Set.of("t1", "t2", "t3", "t9", "t10", "t11", "t12"));

        assertThat(shown).containsExactly("t1", "t2", "t3", "t4", "t5", "t6", "t7", "t8", "rare");
        assertThat(TypePresence.shown(types, null)).hasSize(TypePresence.TOP_TYPES);
    }

    @Test
    void elasticsearchCountsByEsqlStatsAndFallsBackToStroomWhenRefused() {
        assertThat(TypePresence.esqlPipeline("event.code", List.of("user.name", "source.ip"), List.of("4625",
                "(none)")))
                .isEqualTo("| EVAL type = `event.code` | WHERE type IN (\"4625\") OR type IS NULL | STATS docs = "
                           + "COUNT(*), c0 = COUNT(*) WHERE `user.name` IS NOT NULL, c1 = COUNT(*) WHERE "
                           + "`source.ip` IS NOT NULL BY type");
        assertThat(TypePresence.esqlPipeline(null, List.of(), null)).isEqualTo("| STATS docs = COUNT(*)");

        final ElasticEsql esql = Mockito.mock(ElasticEsql.class);
        Mockito.when(esql.query(any())).thenReturn(ElasticEsql.Result.builder()
                .columns(List.of(new ElasticEsql.Column("docs", "long"), new ElasticEsql.Column("type", "keyword")))
                .rows(List.of(List.of(5L, "4625"), new ArrayList<>(java.util.Arrays.asList(2L, null))))
                .build());
        final Map<String, Object> table = new TypePresence(searches, esql).table(BuildToolCalls.context(),
                DASHBOARD, ELASTIC, List.of(6L), "event.code", new TypePresence.Fields(List.of(), List.of(),
                        List.of()), null);
        assertThat(table).containsEntry("counted", "by Elasticsearch (ES|QL), every document of streams [6]");
        assertThat(String.valueOf(table.get("table"))).contains("| field | 4625 | (none) |")
                .contains("| (documents) | 5 | 2 |");

        Mockito.when(esql.query(any())).thenThrow(new ElasticEsql.Refusal(ElasticEsql.Reason.TEXT_GROUPING,
                "a text field", List.of("event.code")));
        index.indexAsPlanned(PLAN, 6L, mixed(), id -> true);
        assertThat(new TypePresence(searches, esql).table(BuildToolCalls.context(), DASHBOARD, ELASTIC, List.of(6L),
                "event.code", TypePresence.fields(PLAN, null, List.of()), null))
                .containsEntry("counted", "by Stroom, every document of streams [6]");
    }

    @Test
    void oneSearchGroupedByStreamGivesTheTableAndEachStreamsDocuments() {
        // Counted type by type, then each long stream on its own, Lucene read every document of the streams a dozen
        // times over.
        final List<String> many = new ArrayList<>();
        IntStream.rangeClosed(1, 10).forEach(n -> IntStream.rangeClosed(1, n).forEach(i -> many.add(event("T" + n,
                "user" + i, i % 2 == 0
                        ? "10.0.0." + i
                        : null, null))));
        index.indexAsPlanned(PLAN, 6L, many, id -> true);
        index.indexAsPlanned(PLAN, 7L, mixed(), id -> true);
        final TypePresence.Fields fields = TypePresence.fields(PLAN, null, List.of());
        final TypePresence presence = new TypePresence(searches, null);
        final Set<String> read = Set.of("T2", "T3", "T4", "T5", "T6", "T7", "T8", "T9", "T10", "4625");

        final TypePresence.StreamCounts counted = presence.byStream(BuildToolCalls.context(), DASHBOARD,
                List.of(6L, 7L, 8L), "event.code", fields.queried(), 59L);
        final Map<String, Object> table = presence.table(BuildToolCalls.context(), DASHBOARD, null,
                List.of(6L, 7L, 8L), "event.code", fields, read, counted);

        assertThat(counted.counted()).isTrue();
        // Stream 8 has no documents, so no group.
        assertThat(counted.documents()).containsExactlyInAnyOrderEntriesOf(Map.of(6L, 55L, 7L, 4L));
        assertThat(index.searched).hasSize(1);
        assertThat(table).containsEntry("counted", "by Stroom, every document of streams [6, 7, 8]");
        // The same table as its own searches give.
        final Map<String, Object> searched = presence.table(BuildToolCalls.context(), DASHBOARD, null,
                List.of(6L, 7L, 8L), "event.code", fields, read);
        assertThat(index.searched).hasSizeGreaterThan(2);
        assertThat(table.get("table")).isEqualTo(searched.get("table"));
        for (final String key : List.of("filled_in_every_type", "types_not_shown", "flags", "next")) {
            assertThat(table.get(key)).as(key).isEqualTo(searched.get(key));
        }
        assertThat(table.get("types_not_shown")).isEqualTo(2);
    }

    @Test
    void groupsTooManyForOneSearchAreCountedAsBefore() {
        final IndexSearches wide = Mockito.mock(IndexSearches.class);
        final List<Map<String, String>> rows = new ArrayList<>();
        IntStream.range(0, TypePresence.MOST_TYPES).forEach(n -> rows.add(Map.of("type", "t" + n, "stream", "6",
                "docs", "1")));
        Mockito.when(wide.search(any(), any(), Mockito.anyInt(), any())).thenReturn(new IndexSearches.Found(rows,
                List.of(), true));

        assertThat(new TypePresence(wide, null).byStream(BuildToolCalls.context(), DASHBOARD, List.of(6L),
                "event.code", List.of(), 10L)).isNull();
    }

    @Test
    void aCountStroomCantFinishWithinASearchsWaitIsSaidTooLongNotCallAgain() {
        // Cut off at a search's wait, the table said "call again" on every call, and no call could finish it.
        final IndexSearches slow = Mockito.mock(IndexSearches.class);
        final long[] now = {0L};
        final long[] takes = {IndexSearches.SEARCH_WAIT.toNanos()};
        Mockito.when(slow.search(any(), any(), Mockito.anyInt(), any())).thenAnswer(inv -> {
            now[0] += takes[0];
            return new IndexSearches.Found(List.of(), List.of(), false);
        });
        final TypePresence presence = new TypePresence(slow, null, () -> now[0]);
        final TypePresence.Fields fields = new TypePresence.Fields(List.of("user.name"), List.of(), List.of());

        final TypePresence.StreamCounts tooLong = presence.byStream(BuildToolCalls.context(), DASHBOARD,
                List.of(6L), "event.code", fields.queried(), 1_000_000L);

        assertThat(tooLong.counted()).isFalse();
        assertThat(tooLong.unproven()).isNull();
        assertThat(tooLong.tooLong()).contains("1,000,000 expected").contains("60 s")
                .contains("calling again won't finish it");
        assertThat(presence.table(BuildToolCalls.context(), DASHBOARD, null, List.of(6L), "event.code", fields, null,
                tooLong)).containsKey("too_long").doesNotContainKeys("unproven", "table");
        // Cut short by the call's own time: a call made again has the time.
        takes[0] = IndexSearches.SEARCH_WAIT.toNanos() / 3;
        final TypePresence.StreamCounts cut = presence.byStream(BuildToolCalls.context(), DASHBOARD, List.of(6L),
                "event.code", fields.queried(), 1_000_000L);
        assertThat(cut.tooLong()).isNull();
        assertThat(cut.unproven()).contains("call again");
        assertThat(presence.table(BuildToolCalls.context(), DASHBOARD, null, List.of(6L), "event.code", fields, null,
                cut)).containsKey("unproven").doesNotContainKey("too_long");
    }

    @Test
    void stroomCuttingALongStringInItsResultsIsNotAnError() {
        // Taken for an error, a long text field left the whole count unproven.
        final IndexSearches cutting = Mockito.mock(IndexSearches.class);
        Mockito.when(cutting.search(any(), any(), Mockito.anyInt(), any())).thenReturn(new IndexSearches.Found(
                List.of(Map.of("type", "all", "docs", "2", "c0", "2")),
                List.of("Truncating string to 1000 characters: LLLL"), true));

        final Map<String, Object> table = new TypePresence(cutting, null).table(BuildToolCalls.context(), DASHBOARD,
                null, List.of(6L), null, new TypePresence.Fields(List.of("message"), List.of(), List.of()), null);

        assertThat(table).doesNotContainKey("unproven").containsEntry("filled_in_every_type", List.of("message"));
    }

    @Test
    void aValueOfSpacesIsHeldOnElasticsearchOnlyAndAnEmptyOneOnNeither() {
        // Stroom's Lucene indexing trims each value and leaves out one left empty; Elasticsearch's leaves out only an
        // empty value, so a value of spaces is held there and counted by IS NOT NULL. Counted as blank on both, the
        // Elasticsearch presence check failed on a value the index rightly held.
        final EventsExpectations.Sample sample = sample(List.of(event("4624", "  ", null, null),
                event("4624", "", null, null), event("4624", "alice", null, null)));

        final TypePresence.Row elastic = TypePresence.expected(sample, "event.code", List.of("user.name"), true)
                .rows().get("4624");
        final TypePresence.Row lucene = TypePresence.expected(sample, "event.code", List.of("user.name"), false)
                .rows().get("4624");

        assertThat(elastic.documents()).isEqualTo(3L);
        assertThat(elastic.present("user.name")).isEqualTo(2L);
        assertThat(lucene.present("user.name")).isEqualTo(1L);
    }

    private Map<String, Object> check(final EventsExpectations.Sample sample, final Set<String> dropped) {
        return new TypePresence(searches, null).check(BuildToolCalls.context(), DASHBOARD, null, sample,
                "event.code", TypePresence.fields(PLAN, null, List.of()), dropped);
    }

    private static EventsExpectations.Sample sample(final List<String> records) {
        return new EventsExpectations.Sample(PLAN, List.of(new EventsExpectations.Part(6L, records.size(), true,
                PlannedValues.of(PLAN, records))), List.of());
    }

    // A failed logon with its client, a successful one without, a network deny, and a delete.
    private static List<String> mixed() {
        return List.of(event("4625", "alice", "10.0.0.1", "Failed logon"), event("4624", "bob", null, "Logon"),
                event("5157", "svc", "10.0.0.9", "Connection blocked"), event("4660", "carol", null, "Deleted"));
    }

    private static String event(final String type, final String user, final String ip, final String description) {
        return "<Events xmlns=\"event-logging:3\"><Event><EventTime><TimeCreated>2026-11-10T00:00:00.000Z"
               + "</TimeCreated></EventTime><EventSource><User><Id>" + user + "</Id></User>" + (ip == null
                ? ""
                : "<Client><IPAddress>" + ip + "</IPAddress></Client>") + "</EventSource><EventDetail><TypeId>"
               + type + "</TypeId>" + (description == null
                ? ""
                : "<Description>" + description + "</Description>") + "</EventDetail></Event></Events>";
    }
}
