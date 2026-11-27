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

import stroom.ai.api.ElasticDocumentPages;
import stroom.ai.api.ElasticDocumentPages.Hit;
import stroom.ai.api.ElasticDocumentPages.Match;
import stroom.ai.api.ElasticDocumentPages.Page;
import stroom.ai.api.ElasticDocumentPages.PageRequest;
import stroom.ai.api.ElasticDocumentPages.Range;
import stroom.ai.api.ElasticDocumentPages.Reason;
import stroom.ai.api.ElasticDocumentPages.Refusal;
import stroom.ai.api.ElasticDocumentPages.Sort;
import stroom.ai.api.ElasticEql;
import stroom.docref.DocRef;
import stroom.query.api.datasource.FieldType;
import stroom.search.elastic.ElasticClientCache;
import stroom.search.elastic.ElasticClusterStore;
import stroom.search.elastic.ElasticIndexStore;
import stroom.search.elastic.ElasticWireMock;
import stroom.search.elastic.shared.ElasticClusterDoc;
import stroom.search.elastic.shared.ElasticConnectionConfig;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.search.elastic.shared.ElasticIndexField;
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
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/// Tests [ElasticDocumentPagesService] with the real Elasticsearch Java client against a WireMock server standing
/// in for an Elasticsearch cluster.
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TestElasticDocumentPagesService {

    private static final DocRef CLUSTER_REF = new DocRef(ElasticClusterDoc.TYPE, "cluster-uuid", "Cluster");
    private static final DocRef PEOPLE = new DocRef(ElasticIndexDoc.TYPE, "people-uuid", "People");
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String PEOPLE_SEARCH = "/people/_search";
    private static final String EMPTY = """
            {"took": 1, "hits": {"hits": []}}""";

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
    private ElasticDocumentPagesService service;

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
        when(elasticIndexStore.readDocument(PEOPLE)).thenReturn(ElasticIndexDoc.builder()
                .uuid(PEOPLE.getUuid())
                .name(PEOPLE.getName())
                .clusterRef(CLUSTER_REF)
                .indexName("people")
                .timeField("DumpTime")
                .fields(List.of(field("DumpTime", "date", FieldType.DATE),
                        field("Persona", "nested", FieldType.KEYWORD),
                        field("Persona.Id", "keyword", FieldType.KEYWORD),
                        field("Persona.Accounts", "nested", FieldType.KEYWORD),
                        field("Persona.Accounts.Name", "keyword", FieldType.KEYWORD),
                        field("Status", "keyword", FieldType.KEYWORD)))
                .build());
        service = new ElasticDocumentPagesService(securityContext, elasticIndexStore, elasticClusterStore,
                elasticClientCache);
    }

    @AfterEach
    void tearDown() throws IOException {
        client.close();
    }

    @Test
    void aMatchInsideANestedFieldIsANestedQueryOnItsInnermostPathEachValueCaseInsensitive() {
        stubSearch(EMPTY);

        service.page(PageRequest.builder()
                .index(PEOPLE)
                .matches(List.of(new Match("Persona.Accounts.Name", List.of("jsmith", "CORP\\jsmith")),
                        new Match("Status", List.of("active"))))
                .fields(List.of("Persona"))
                .sort(List.of(new Sort("Persona.Id", false)))
                .size(50)
                .timeLimit(Duration.ofSeconds(5))
                .build());

        final JsonNode body = onlyBody();
        final JsonNode filters = body.path("query").path("bool").path("filter");
        assertThat(filters.get(0).toString()).isEqualTo("{\"nested\":{\"path\":\"Persona.Accounts\",\"query\":"
                                                        + "{\"bool\":{\"should\":["
                                                        + "{\"term\":{\"Persona.Accounts.Name\":{\"value\":"
                                                        + "\"jsmith\",\"case_insensitive\":true}}},"
                                                        + "{\"term\":{\"Persona.Accounts.Name\":{\"value\":"
                                                        + "\"CORP\\\\jsmith\",\"case_insensitive\":true}}}],"
                                                        + "\"minimum_should_match\":1}}}}");
        // Not in a nested field: a plain term.
        assertThat(filters.get(1).toString()).startsWith("{\"bool\":{\"should\":[{\"term\":{\"Status\"");
        assertThat(body.path("_source").path("includes").toString()).isEqualTo("[\"Persona\"]");
        assertThat(body.path("sort").toString()).isEqualTo("[{\"Persona.Id\":{\"order\":\"asc\"}}]");
        assertThat(body.path("size").asInt()).isEqualTo(50);
        assertThat(body.path("track_total_hits").asBoolean(true)).isFalse();
        assertThat(body.has("search_after")).isFalse();
    }

    @Test
    void aRangeOnTheTimeFieldSortedLatestFirstAfterAPosition() {
        stubSearch(EMPTY);
        final Instant to = Instant.parse("2026-05-30T00:00:00Z");

        service.page(PageRequest.builder()
                .index(PEOPLE)
                .range(new Range(null, null, to))
                .fields(List.of("Persona", "DumpTime"))
                .sort(List.of(new Sort(null, true)))
                .after(List.of(1780000000000L))
                .size(5_000)
                .build());

        final JsonNode body = onlyBody();
        assertThat(body.path("query").path("bool").path("filter").toString()).isEqualTo(
                "[{\"range\":{\"DumpTime\":{\"lt\":" + to.toEpochMilli() + ",\"format\":\"epoch_millis\"}}}]");
        assertThat(body.path("sort").toString()).isEqualTo("[{\"DumpTime\":{\"order\":\"desc\"}}]");
        assertThat(body.path("search_after").toString()).isEqualTo("[1780000000000]");
        // At most a thousand a page.
        assertThat(body.path("size").asInt()).isEqualTo(1_000);
    }

    @Test
    void thePageCanBeLimitedToDocumentIdsInTheOrderTheyAreHeld() {
        stubSearch("""
                {"took": 1, "hits": {"hits": [
                  {"_index": "people-2026", "_id": "a", "_source": {"Persona": {"Id": "P1"}}, "sort": [0]}]}}""");

        final Page page = service.page(PageRequest.builder()
                .index(PEOPLE)
                .fields(List.of("Persona"))
                .sort(List.of(new Sort(ElasticDocumentPages.DOC_ORDER, false)))
                .size(10)
                .ids(List.of("a", "b", "a", " "))
                .build());

        final JsonNode body = onlyBody();
        assertThat(body.path("query").path("bool").path("filter").toString())
                .isEqualTo("[{\"ids\":{\"values\":[\"a\",\"b\"]}}]");
        assertThat(body.path("sort").toString()).isEqualTo("[{\"_doc\":{\"order\":\"asc\"}}]");
        assertThat(page.hits()).extracting(Hit::index).containsExactly("people-2026");
    }

    @Test
    void tooManyOrOnlyBlankIdsAreRefused() {
        assertRefused(() -> service.page(PageRequest.builder()
                .index(PEOPLE)
                .fields(List.of("Persona"))
                .sort(List.of(new Sort(null, false)))
                .size(10)
                .ids(List.of(" "))
                .build()), Reason.INVALID);
        assertRefused(() -> service.page(PageRequest.builder()
                .index(PEOPLE)
                .fields(List.of("Persona"))
                .sort(List.of(new Sort(null, false)))
                .size(10)
                .ids(IntStream.range(0, 1_001).mapToObj(String::valueOf).toList())
                .build()), Reason.INVALID);
        ELASTIC.verify(0, WireMock.postRequestedFor(WireMock.anyUrl()));
    }

    @Test
    void aPageGivesEachDocumentsSourceAsHeldAndTheLastSortValuesWhenFull() {
        stubSearch("""
                {"took": 4, "hits": {"hits": [
                  {"_id": "a", "_source": {"Persona": {"Id": "P1", "Accounts": [{"Name": "jsmith"},
                    {"Name": "jsmith_a", "Privileged": true}]}}, "sort": ["P1"]},
                  {"_id": "b", "_source": {"Persona": {"Id": "P2", "Accounts": [{"Name": "adoe"}]}, "Status": "active"},
                   "sort": ["P2"]}]}}""");

        final Page full = service.page(request(2));

        assertThat(full.tookMs()).isEqualTo(4);
        assertThat(full.hits()).extracting(Hit::id).containsExactly("a", "b");
        assertThat(full.hits().getFirst().source()).isEqualTo(Map.of("Persona", Map.of("Id", "P1", "Accounts",
                List.of(Map.of("Name", "jsmith"), Map.of("Name", "jsmith_a", "Privileged", true)))));
        assertThat(full.hits().getLast().source()).containsEntry("Status", "active");
        assertThat(full.after()).containsExactly("P2");
        assertThat(full.query()).contains("\"_source\"");

        // Fewer than asked for: the last page.
        final Page last = ElasticDocumentPagesService.page(MAPPER.readTree("""
                {"took": 1, "hits": {"hits": [{"_id": "c", "_source": {}, "sort": ["P3"]}]}}"""), 2, "{}");
        assertThat(last.after()).isNull();
    }

    @Test
    void theNestedPathIsTheInnermostNestedFieldHoldingTheField() {
        final Map<String, ElasticEql.Field> mapping = ElasticEqlService.fields(
                elasticIndexStore.readDocument(PEOPLE));

        assertThat(ElasticDocumentPagesService.nestedPath(mapping, "Persona.Accounts.Name"))
                .isEqualTo("Persona.Accounts");
        assertThat(ElasticDocumentPagesService.nestedPath(mapping, "Persona.Id")).isEqualTo("Persona");
        assertThat(ElasticDocumentPagesService.nestedPath(mapping, "Status")).isNull();
    }

    @Test
    void theNestedFieldsAreThoseOfTheMapping() {
        assertThat(service.nestedFields(PEOPLE)).containsExactly("Persona", "Persona.Accounts");

        when(securityContext.hasDocumentPermission(PEOPLE, DocumentPermission.USE)).thenReturn(false);
        assertThatThrownBy(() -> service.nestedFields(PEOPLE)).isInstanceOf(PermissionException.class);
    }

    @Test
    void theUnmappedFieldsAreThoseWhoseTypeStroomDoesntMapWithAnAliasGivenItsTargetsType() {
        final JsonNode answer = MAPPER.readTree("""
                {
                  "people-1": {"mappings": {"properties": {
                    "Status": {"type": "keyword"},
                    "Location": {"type": "geo_point"},
                    "Labels": {"type": "flattened"},
                    "Blob": {"type": "binary"},
                    "Where": {"type": "alias", "path": "Location"},
                    "StatusAlias": {"type": "alias", "path": "Status"},
                    "Dangling": {"type": "alias", "path": "Gone"},
                    "Title": {"type": "text", "fields": {
                      "keyword": {"type": "keyword"},
                      "suggest": {"type": "search_as_you_type"}}},
                    "Host": {"properties": {
                      "Name": {"type": "keyword"},
                      "Area": {"type": "geo_shape"}}},
                    "Persona": {"type": "nested", "properties": {
                      "Id": {"type": "keyword"},
                      "Span": {"type": "date_range"}}},
                    "Attributes": {"type": "passthrough", "priority": 10, "properties": {
                      "Weight": {"type": "rank_feature"}}},
                    "Raw": {"type": "object", "enabled": false}
                  }}},
                  "people-2": {"mappings": {"properties": {
                    "Location": {"type": "keyword"},
                    "Shape": {"type": "shape"}
                  }}}
                }""");

        assertThat(ElasticDocumentPagesService.unmappedOf(answer)).containsExactly(
                Map.entry("Attributes.Weight", "rank_feature"),
                Map.entry("Blob", "binary"),
                Map.entry("Host.Area", "geo_shape"),
                Map.entry("Labels", "flattened"),
                // The first definition is kept, as Stroom keeps it.
                Map.entry("Location", "geo_point"),
                Map.entry("Persona.Span", "date_range"),
                Map.entry("Shape", "shape"),
                Map.entry("Title.suggest", "search_as_you_type"),
                Map.entry("Where", "geo_point"));
        // All mapped, or not a mapping: none.
        assertThat(ElasticDocumentPagesService.unmappedOf(MAPPER.readTree("""
                {"people": {"mappings": {"properties": {"Status": {"type": "keyword"}}}}}"""))).isEmpty();
        assertThat(ElasticDocumentPagesService.unmappedOf(MAPPER.readTree("[1]"))).isEmpty();
        assertThat(ElasticDocumentPagesService.unmappedOf(MAPPER.readTree("{\"people\": 1}"))).isEmpty();
        assertThat(ElasticDocumentPagesService.unmappedOf(null)).isEmpty();
    }

    @Test
    void theUnmappedFieldsAreReadWithTheGetMappingApiAsTheUser() {
        ELASTIC.stubFor(WireMock.get(WireMock.urlPathEqualTo("/people/_mapping"))
                .willReturn(ElasticWireMock.elasticResponse(200, """
                        {"people": {"mappings": {"properties": {
                          "Status": {"type": "keyword"},
                          "Location": {"type": "geo_point"}}}}}""")));

        assertThat(service.unmappedFields(PEOPLE)).containsExactly(Map.entry("Location", "geo_point"));
        ELASTIC.verify(1, WireMock.getRequestedFor(WireMock.urlPathEqualTo("/people/_mapping")));

        ELASTIC.resetAll();
        ELASTIC.stubFor(WireMock.get(WireMock.urlPathEqualTo("/people/_mapping"))
                .willReturn(ElasticWireMock.elasticResponse(404, """
                        {"error": {"type": "index_not_found_exception", "reason": "no such index [people]"},
                         "status": 404}""")));
        assertRefused(() -> service.unmappedFields(PEOPLE), Reason.REFUSED);

        assertRefused(() -> service.unmappedFields(null), Reason.INVALID);
        when(securityContext.hasDocumentPermission(PEOPLE, DocumentPermission.USE)).thenReturn(false);
        assertThatThrownBy(() -> service.unmappedFields(PEOPLE)).isInstanceOf(PermissionException.class);
    }

    @Test
    void badRequestsAreRefusedBeforeAnythingIsSent() {
        assertRefused(() -> service.page(PageRequest.builder()
                .index(PEOPLE)
                .sort(List.of(new Sort("Persona.Id", false)))
                .size(10)
                .build()), Reason.INVALID);
        assertRefused(() -> service.page(PageRequest.builder()
                .index(PEOPLE)
                .fields(List.of("Persona"))
                .size(10)
                .build()), Reason.INVALID);
        assertRefused(() -> service.page(PageRequest.builder()
                .index(PEOPLE)
                .matches(List.of(new Match("Persona.Id", List.of())))
                .fields(List.of("Persona"))
                .sort(List.of(new Sort("Persona.Id", false)))
                .size(10)
                .build()), Reason.INVALID);
        assertRefused(() -> service.page(PageRequest.builder()
                .index(PEOPLE)
                .matches(List.of(new Match("Persona.Id", IntStream.range(0, 1_001).mapToObj(String::valueOf).toList())))
                .fields(List.of("Persona"))
                .sort(List.of(new Sort("Persona.Id", false)))
                .size(10)
                .build()), Reason.INVALID);
        assertRefused(() -> service.page(PageRequest.builder()
                .index(PEOPLE)
                .matches(List.of(new Match("Nope", List.of("x"))))
                .fields(List.of("Persona"))
                .sort(List.of(new Sort("Persona.Id", false)))
                .size(10)
                .build()),
                Reason.UNKNOWN_FIELD);
        assertRefused(() -> service.page(PageRequest.builder()
                .index(PEOPLE)
                .fields(List.of("Nope"))
                .sort(List.of(new Sort("Persona.Id", false)))
                .size(10)
                .build()), Reason.UNKNOWN_FIELD);
        assertRefused(() -> service.page(PageRequest.builder()
                .index(PEOPLE)
                .fields(List.of("Persona"))
                .sort(List.of(new Sort("Persona.Id", false)))
                .after(List.of("a", "b"))
                .size(10)
                .build()), Reason.INVALID);
        assertRefused(() -> service.page(PageRequest.builder()
                .index(null)
                .fields(List.of("Persona"))
                .sort(List.of(new Sort("Persona.Id", false)))
                .size(10)
                .build()), Reason.INVALID);
        ELASTIC.verify(0, WireMock.postRequestedFor(WireMock.anyUrl()));
    }

    @Test
    void aReadStoppedByItsCallerIsCancelledAndOneAlreadyStoppedIsNeverSent() {
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(PEOPLE_SEARCH))
                .willReturn(ElasticWireMock.elasticResponse(200, EMPTY).withFixedDelay(3_000)));
        final AtomicBoolean stop = new AtomicBoolean();
        new Thread(() -> {
            try {
                Thread.sleep(300);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            stop.set(true);
        }).start();

        assertRefused(() -> service.page(PageRequest.builder()
                .index(PEOPLE)
                .fields(List.of("Persona"))
                .sort(List.of(new Sort("Persona.Id", false)))
                .size(10)
                .timeLimit(Duration.ofSeconds(30))
                .stopped(stop::get)
                .build()),
                Reason.STOPPED);

        ELASTIC.resetRequests();
        assertRefused(() -> service.page(PageRequest.builder()
                .index(PEOPLE)
                .fields(List.of("Persona"))
                .sort(List.of(new Sort("Persona.Id", false)))
                .size(10)
                .stopped(() -> true)
                .build()), Reason.STOPPED);
        ELASTIC.verify(0, WireMock.postRequestedFor(WireMock.anyUrl()));
    }

    @Test
    void aReadPastItsTimeLimitTimesOutAndElasticsearchsRefusalIsInItsWords() {
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(PEOPLE_SEARCH))
                .willReturn(ElasticWireMock.elasticResponse(200, EMPTY).withFixedDelay(3_000)));
        assertRefused(() -> service.page(PageRequest.builder()
                .index(PEOPLE)
                .fields(List.of("Persona"))
                .sort(List.of(new Sort("Persona.Id", false)))
                .size(10)
                .timeLimit(Duration.ofMillis(400))
                .build()), Reason.TIMEOUT);

        ELASTIC.resetAll();
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(PEOPLE_SEARCH))
                .willReturn(ElasticWireMock.elasticResponse(429, TestElasticEsqlService.breaker("parent",
                        "TRANSIENT", 429))));
        assertRefused(() -> service.page(request(10)), Reason.CLUSTER_BUSY);
    }

    @Test
    void aDocTheUserCantUseIsRefusedAndAMissingOneIsNotFound() {
        when(securityContext.hasDocumentPermission(PEOPLE, DocumentPermission.USE)).thenReturn(false);
        assertThatThrownBy(() -> service.page(request(10))).isInstanceOf(PermissionException.class);

        assertRefused(() -> service.page(PageRequest.builder()
                .index(new DocRef(ElasticIndexDoc.TYPE, "gone", "Gone"))
                .fields(List.of("Persona"))
                .sort(List.of(new Sort("Persona.Id", false)))
                .size(10)
                .build()),
                Reason.NOT_FOUND);
        ELASTIC.verify(0, WireMock.postRequestedFor(WireMock.anyUrl()));
    }

    // --------------------------------------------------------------------------------

    private static PageRequest request(final int size) {
        return PageRequest.builder()
                .index(PEOPLE)
                .fields(List.of("Persona", "Status"))
                .sort(List.of(new Sort("Persona.Id", false)))
                .size(size)
                .build();
    }

    private static void assertRefused(final ThrowingCallable call, final Reason reason) {
        assertThatThrownBy(call)
                .isInstanceOf(Refusal.class)
                .satisfies(e -> assertThat(((Refusal) e).reason()).isEqualTo(reason));
    }

    private static void stubSearch(final String response) {
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(PEOPLE_SEARCH))
                .willReturn(ElasticWireMock.elasticResponse(200, response)));
    }

    private static JsonNode onlyBody() {
        final List<LoggedRequest> requests = ELASTIC.findAll(WireMock.anyRequestedFor(
                WireMock.urlPathEqualTo(PEOPLE_SEARCH)));
        assertThat(requests).hasSize(1);
        return MAPPER.readTree(requests.getFirst().getBodyAsString());
    }

    private static ElasticIndexField field(final String name, final String nativeType, final FieldType type) {
        return ElasticIndexField.builder()
                .fldName(name)
                .fldType(type)
                .nativeType(nativeType)
                .build();
    }
}
