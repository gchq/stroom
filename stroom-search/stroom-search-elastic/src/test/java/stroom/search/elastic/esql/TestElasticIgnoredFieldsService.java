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

package stroom.search.elastic.esql;

import stroom.ai.api.ElasticIgnoredFields.Cause;
import stroom.ai.api.ElasticIgnoredFields.Field;
import stroom.ai.api.ElasticIgnoredFields.Reason;
import stroom.ai.api.ElasticIgnoredFields.Refusal;
import stroom.ai.api.ElasticIgnoredFields.Request;
import stroom.ai.api.ElasticIgnoredFields.Result;
import stroom.docref.DocRef;
import stroom.search.elastic.ElasticClientCache;
import stroom.search.elastic.ElasticClusterStore;
import stroom.search.elastic.ElasticIndexStore;
import stroom.search.elastic.ElasticWireMock;
import stroom.search.elastic.shared.ElasticClusterDoc;
import stroom.search.elastic.shared.ElasticConnectionConfig;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.security.api.SecurityContext;
import stroom.security.shared.DocumentPermission;
import stroom.util.shared.PermissionException;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/// Tests [ElasticIgnoredFieldsService] with the real Elasticsearch Java client against a WireMock server standing in
/// for an Elasticsearch cluster.
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TestElasticIgnoredFieldsService {

    private static final DocRef CLUSTER_REF = new DocRef(ElasticClusterDoc.TYPE, "cluster-uuid", "Cluster");
    private static final DocRef EVENTS = new DocRef(ElasticIndexDoc.TYPE, "events-uuid", "Events");
    private static final DocRef UNTIMED = new DocRef(ElasticIndexDoc.TYPE, "untimed-uuid", "Untimed");
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String SEARCH = "/events/_search";
    private static final String MAPPING = "/events/_mapping/field/.*";
    private static final Instant FROM = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-01-08T00:00:00Z");
    private static final String COUNTED = """
            {"took": 3, "timed_out": false, "hits": {"total": {"value": 50, "relation": "eq"}, "hits": []},
             "aggregations": {
               "fields": {"doc_count_error_upper_bound": 0, "sum_other_doc_count": 0, "buckets": [
                 {"key": "changes.BrowserVersion", "doc_count": 4},
                 {"key": "message.keyword", "doc_count": 2},
                 {"key": "changes.Extra", "doc_count": 1}]},
               "any": {"doc_count": 5}}}""";
    private static final String MAPPED = """
            {".ds-events-2026.01.01-000001": {"mappings": {
               "changes.BrowserVersion": {"full_name": "changes.BrowserVersion",
                 "mapping": {"BrowserVersion": {"type": "long"}}},
               "message.keyword": {"full_name": "message.keyword",
                 "mapping": {"keyword": {"type": "keyword", "ignore_above": 1024}}}}},
             ".ds-events-2026.01.02-000002": {"mappings": {
               "changes.BrowserVersion": {"full_name": "changes.BrowserVersion",
                 "mapping": {"BrowserVersion": {"type": "long"}}}}}}""";

    @RegisterExtension
    static final WireMockExtension ELASTIC = ElasticWireMock.createExtension();

    @Mock
    private SecurityContext securityContext;
    @Mock
    private ElasticIndexStore elasticIndexStore;
    @Mock
    private ElasticClusterStore elasticClusterStore;
    @Mock
    private ElasticClientCache elasticClientCache;

    private ElasticsearchClient client;
    private ElasticIgnoredFieldsService service;

    @BeforeEach
    void setUp() {
        client = ElasticWireMock.createClient(ELASTIC);
        final ElasticClusterDoc cluster = ElasticClusterDoc.builder()
                .uuid(CLUSTER_REF.getUuid())
                .connection(new ElasticConnectionConfig(List.of("http://localhost:9200"), null, null, null))
                .build();
        when(elasticClusterStore.readDocument(CLUSTER_REF)).thenReturn(cluster);
        when(elasticClientCache.contextResult(eq(cluster.getConnection()), any()))
                .thenAnswer(invocation -> invocation
                        .<Function<ElasticsearchClient, ?>>getArgument(1)
                        .apply(client));
        when(securityContext.hasDocumentPermission(any(DocRef.class), eq(DocumentPermission.USE))).thenReturn(true);
        when(securityContext.useAsReadResult(any()))
                .thenAnswer(invocation -> invocation.<Supplier<?>>getArgument(0).get());
        when(elasticIndexStore.readDocument(EVENTS)).thenReturn(index(EVENTS, "events", "@timestamp"));
        when(elasticIndexStore.readDocument(UNTIMED)).thenReturn(index(UNTIMED, "untimed", " "));
        service = new ElasticIgnoredFieldsService(securityContext, elasticIndexStore, elasticClusterStore,
                elasticClientCache);
    }

    @AfterEach
    void tearDown() throws IOException {
        client.close();
    }

    @Test
    void theSearchCountsTheIgnoredFieldsOfTheStreamsInTheTimeRange() {
        stubSearch(COUNTED);
        stubMapping(200, MAPPED);

        service.read(new Request(EVENTS, List.of(7L, 9L, 7L), FROM, TO, null));

        final JsonNode body = MAPPER.readTree(onlyRequest(SEARCH).getBodyAsString());
        assertThat(body.path("size").asInt(-1)).isZero();
        assertThat(body.path("track_total_hits").asBoolean(false)).isTrue();
        assertThat(body.path("query").path("bool").path("filter").toString())
                .isEqualTo("[{\"terms\":{\"StreamId\":[7,9]}},"
                           + "{\"range\":{\"@timestamp\":{\"gte\":1767225600000,\"lt\":1767830400000,"
                           + "\"format\":\"epoch_millis\"}}}]");
        assertThat(body.path("aggs").toString())
                .isEqualTo("{\"fields\":{\"terms\":{\"field\":\"_ignored\",\"size\":100}},"
                           + "\"any\":{\"filter\":{\"exists\":{\"field\":\"_ignored\"}}}}");
    }

    @Test
    void everyDocumentIsReadWhenNoStreamOrTimeIsGiven() {
        stubSearch(COUNTED);
        stubMapping(200, MAPPED);

        service.read(Request.ofStreams(UNTIMED, null));

        final JsonNode body = MAPPER.readTree(onlyRequest("/untimed/_search").getBodyAsString());
        assertThat(body.path("query").path("bool").path("filter").toString()).isEqualTo("[]");
    }

    @Test
    void eachFieldIsCountedWithWhyFromItsMappingTheCommonestFirst() {
        stubSearch(COUNTED);
        stubMapping(200, MAPPED);

        final Result result = service.read(Request.ofStreams(EVENTS, List.of(7L)));

        assertThat(result.documents()).isEqualTo(50);
        assertThat(result.ignoredDocuments()).isEqualTo(5);
        assertThat(result.more()).isFalse();
        assertThat(result.fields()).containsExactly(
                new Field("changes.BrowserVersion", 4, Cause.MALFORMED, "long"),
                new Field("message.keyword", 2, Cause.TOO_LONG, "keyword"),
                new Field("changes.Extra", 1, Cause.PAST_FIELD_LIMIT, null));
        assertThat(result.query()).contains("_ignored");
        final List<LoggedRequest> mappings = ELASTIC.findAll(WireMock.getRequestedFor(
                WireMock.urlPathMatching(MAPPING)));
        assertThat(mappings).hasSize(1);
        assertThat(mappings.getFirst().getUrl())
                .contains("changes.BrowserVersion")
                .contains("message.keyword")
                .contains("changes.Extra");
    }

    @Test
    void aMappingThatCantBeReadLeavesTheCauseUnknownAndTheCountsGiven() {
        stubSearch(COUNTED);
        stubMapping(500, "{\"error\": {\"type\": \"exception\", \"reason\": \"boom\"}, \"status\": 500}");

        final Result result = service.read(Request.ofStreams(EVENTS, List.of()));

        assertThat(result.ignoredDocuments()).isEqualTo(5);
        assertThat(result.fields()).extracting(Field::cause).containsOnly(Cause.UNKNOWN);
        assertThat(result.fields()).extracting(Field::documents).containsExactly(4L, 2L, 1L);
    }

    @Test
    void noFieldIgnoredReadsNoMapping() {
        stubSearch("""
                {"took": 1, "timed_out": false, "hits": {"total": {"value": 12, "relation": "eq"}, "hits": []},
                 "aggregations": {"fields": {"sum_other_doc_count": 0, "buckets": []}, "any": {"doc_count": 0}}}""");

        final Result result = service.read(Request.ofStreams(EVENTS, List.of(1L)));

        assertThat(result.documents()).isEqualTo(12);
        assertThat(result.ignoredDocuments()).isZero();
        assertThat(result.fields()).isEmpty();
        assertThat(ELASTIC.findAll(WireMock.getRequestedFor(WireMock.urlPathMatching(MAPPING)))).isEmpty();
    }

    @Test
    void moreFieldsThanGivenAreSaid() {
        stubSearch("""
                {"took": 1, "timed_out": false, "hits": {"total": {"value": 12, "relation": "eq"}, "hits": []},
                 "aggregations": {"fields": {"sum_other_doc_count": 3, "buckets": [{"key": "a", "doc_count": 9}]},
                 "any": {"doc_count": 9}}}""");
        stubMapping(200, "{}");

        final Result result = service.read(Request.ofStreams(EVENTS, List.of()));

        assertThat(result.more()).isTrue();
        assertThat(result.fields()).containsExactly(new Field("a", 9, Cause.PAST_FIELD_LIMIT, null));
    }

    @Test
    void aSearchElasticsearchRefusesIsRefusedInItsWords() {
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(SEARCH))
                .willReturn(ElasticWireMock.elasticResponse(400, """
                        {"error": {"root_cause": [{"type": "illegal_argument_exception",
                         "reason": "Field [_ignored] is not aggregatable"}],
                         "type": "search_phase_execution_exception", "reason": "all shards failed"},
                         "status": 400}""")));

        assertRefused(() -> service.read(Request.ofStreams(EVENTS, List.of())), Reason.FAILED,
                "Field [_ignored] is not aggregatable");
    }

    @Test
    void theUserMustBeAbleToUseTheIndex() {
        when(securityContext.hasDocumentPermission(any(DocRef.class), eq(DocumentPermission.USE))).thenReturn(false);

        assertThatThrownBy(() -> service.read(Request.ofStreams(EVENTS, List.of())))
                .isInstanceOf(PermissionException.class);
        assertThat(ELASTIC.findAll(WireMock.anyRequestedFor(WireMock.anyUrl()))).isEmpty();
    }

    @Test
    void invalidRequestsAreRefused() {
        assertRefused(() -> service.read(Request.ofStreams(null, List.of())), Reason.NOT_FOUND, "No Elastic Index");
        assertRefused(() -> service.read(Request.ofStreams(new DocRef(ElasticIndexDoc.TYPE, "gone"), List.of())),
                Reason.NOT_FOUND, "was not found");
        assertRefused(() -> service.read(new Request(EVENTS, List.of(), TO, FROM, null)), Reason.INVALID,
                "is not before its end");
        assertRefused(() -> service.read(new Request(UNTIMED, List.of(), FROM, null, null)), Reason.NO_TIME_FIELD,
                "has no time field");
        assertThat(ELASTIC.findAll(WireMock.anyRequestedFor(WireMock.anyUrl()))).isEmpty();
    }

    private static void assertRefused(final ThrowingCallable call, final Reason reason, final String message) {
        assertThatThrownBy(call)
                .isInstanceOf(Refusal.class)
                .hasMessageContaining(message)
                .satisfies(e -> assertThat(((Refusal) e).reason()).isEqualTo(reason));
    }

    private static void stubSearch(final String response) {
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathMatching("/[a-z]+/_search"))
                .willReturn(ElasticWireMock.elasticResponse(200, response)));
    }

    private static void stubMapping(final int status, final String response) {
        ELASTIC.stubFor(WireMock.get(WireMock.urlPathMatching(MAPPING))
                .willReturn(ElasticWireMock.elasticResponse(status, response)));
    }

    private static LoggedRequest onlyRequest(final String path) {
        final List<LoggedRequest> requests = ELASTIC.findAll(WireMock.anyRequestedFor(WireMock.urlPathEqualTo(path)));
        assertThat(requests).hasSize(1);
        return requests.getFirst();
    }

    private static ElasticIndexDoc index(final DocRef doc, final String indexName, final String timeField) {
        return ElasticIndexDoc.builder()
                .uuid(doc.getUuid())
                .name(doc.getName())
                .clusterRef(CLUSTER_REF)
                .indexName(indexName)
                .timeField(timeField)
                .build();
    }
}
