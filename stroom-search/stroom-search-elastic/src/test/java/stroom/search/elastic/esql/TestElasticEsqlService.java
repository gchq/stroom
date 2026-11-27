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

import stroom.ai.api.ElasticEsql.Column;
import stroom.ai.api.ElasticEsql.Reason;
import stroom.ai.api.ElasticEsql.Refusal;
import stroom.ai.api.ElasticEsql.Request;
import stroom.ai.api.ElasticEsql.Result;
import stroom.docref.DocRef;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.TimeRange;
import stroom.query.api.datasource.FieldType;
import stroom.query.common.v2.MockIndexFieldCache;
import stroom.search.elastic.ElasticClientCache;
import stroom.search.elastic.ElasticClusterStore;
import stroom.search.elastic.ElasticIndexStore;
import stroom.search.elastic.ElasticWireMock;
import stroom.search.elastic.search.ElasticSearchConfig;
import stroom.search.elastic.shared.ElasticClusterDoc;
import stroom.search.elastic.shared.ElasticConnectionConfig;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.search.elastic.shared.ElasticIndexField;
import stroom.security.api.SecurityContext;
import stroom.security.shared.DocumentPermission;
import stroom.util.shared.PermissionException;
import stroom.util.time.StroomDuration;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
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
import java.math.BigInteger;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/// Tests [ElasticEsqlService] with the real Elasticsearch Java client against a WireMock server standing in for an
/// Elasticsearch cluster.
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TestElasticEsqlService {

    private static final String INDEX_NAME = "proxy-logs";
    private static final String QUERY_PATH = "/_query";
    private static final DocRef INDEX_REF = new DocRef(ElasticIndexDoc.TYPE, "index-uuid", "Proxy Logs");
    private static final DocRef CLUSTER_REF = new DocRef(ElasticClusterDoc.TYPE, "cluster-uuid", "Cluster");
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String WARNING_AGENT = "299 Elasticsearch-9.5.3-367ec317ec5f668dd864d41be06052a567102fec ";
    private static final String GROUPED = """
            {"took": 12, "is_partial": false,
             "columns": [{"name": "total", "type": "long"}, {"name": "user", "type": "keyword"}],
             "values": [[300, "alice"], [200, "bob"]]}""";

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
    private MockIndexFieldCache indexFieldCache;
    private ElasticSearchConfig config;
    private ElasticEsqlService service;

    @BeforeEach
    void setUp() {
        client = ElasticWireMock.createClient(ELASTIC);
        indexFieldCache = new MockIndexFieldCache();
        config = new ElasticSearchConfig();
        final ElasticClusterDoc cluster = ElasticClusterDoc.builder()
                .uuid(CLUSTER_REF.getUuid())
                .connection(new ElasticConnectionConfig(List.of("http://localhost:9200"), null, null, null))
                .build();
        when(elasticClusterStore.readDocument(CLUSTER_REF)).thenReturn(cluster);
        when(elasticClientCache.contextResult(eq(cluster.getConnection()), any()))
                .thenAnswer(invocation -> invocation
                        .<Function<ElasticsearchClient, ?>>getArgument(1)
                        .apply(client));
        when(securityContext.hasDocumentPermission(INDEX_REF, DocumentPermission.USE)).thenReturn(true);
        when(securityContext.useAsReadResult(any()))
                .thenAnswer(invocation -> invocation.<Supplier<?>>getArgument(0).get());
        when(elasticIndexStore.readDocument(INDEX_REF)).thenReturn(createIndex(INDEX_NAME));
        service = new ElasticEsqlService(
                securityContext,
                elasticIndexStore,
                elasticClusterStore,
                elasticClientCache,
                () -> config,
                null,
                indexFieldCache,
                null);
        stubVersion("9.5.3");
    }

    @AfterEach
    void tearDown() throws IOException {
        client.close();
    }

    @Test
    void testGroupedQuery() {
        stubQuery(GROUPED);

        final Result result = service.query(request("| STATS total = SUM(bytes) BY user | SORT total DESC"));

        assertThat(result.columns()).containsExactly(new Column("total", "long"), new Column("user", "keyword"));
        assertThat(result.rows()).containsExactly(List.of(300L, "alice"), List.of(200L, "bob"));
        assertThat(result.tookMs()).isEqualTo(12);
        assertThat(result.limit()).isEqualTo(1000);
        assertThat(result.truncated()).isFalse();
        assertThat(result.totalRows()).isNull();
        assertThat(result.version()).isEqualTo("9.5.3");
        assertThat(result.limitNote()).contains("had no LIMIT");
        assertThat(result.missingFields()).isEmpty();
        assertThat(result.query()).isEqualTo("""
                FROM proxy-logs
                | STATS total = SUM(bytes) BY user
                | SORT total DESC
                | LIMIT 1000""");

        // Sent reading only the fields the doc lists (decided by the user 2026-11-28), the KEEP on the first line so
        // the caller's commands keep their line numbers, and not shown in the result.
        final JsonNode body = onlyQueryBody();
        assertThat(body.path("query").asString()).isEqualTo("""
                FROM proxy-logs | KEEP `@timestamp`, `bytes`, `message`, `message.keyword`, `title`, `user`
                | STATS total = SUM(bytes) BY user
                | SORT total DESC
                | LIMIT 1000""");
        assertThat(body.has("filter")).isFalse();
        // Partial results are refused, so a failed shard fails the query.
        assertThat(onlyQueryRequest().queryParameter("allow_partial_results").firstValue()).isEqualTo("false");
    }

    @Test
    void testTruncatedGroupsAreCounted() {
        stubQuery(GROUPED);
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(QUERY_PATH))
                .withRequestBody(WireMock.containing("stroom_total_rows"))
                .atPriority(1)
                .willReturn(ElasticWireMock.elasticResponse(200, """
                        {"took": 3, "columns": [{"name": "stroom_total_rows", "type": "long"}], "values": [[42]]}""")));

        final Result result = service.query(Request.builder()
                .index(INDEX_REF)
                .pipeline("| STATS total = SUM(bytes) BY user | SORT total DESC | LIMIT 2")
                .countTotal(true)
                .build());

        assertThat(result.limit()).isEqualTo(2);
        assertThat(result.limitNote()).isNull();
        assertThat(result.truncated()).isTrue();
        assertThat(result.grouped()).isTrue();
        assertThat(result.totalRows()).isEqualTo(42);
        final List<LoggedRequest> requests = ELASTIC.findAll(WireMock.postRequestedFor(
                WireMock.urlPathEqualTo(QUERY_PATH)));
        assertThat(requests).hasSize(2);
        assertThat(json(requests.get(1).getBodyAsString()).path("query").asString()).isEqualTo("""
                FROM proxy-logs | KEEP `@timestamp`, `bytes`, `message`, `message.keyword`, `title`, `user`
                | STATS total = SUM(bytes) BY user
                | STATS stroom_total_rows = COUNT(*)""");
    }

    @Test
    void testTotalNotCountedUnlessTruncated() {
        stubQuery(GROUPED);

        final Result result = service.query(Request.builder()
                .index(INDEX_REF)
                .pipeline("| STATS total = SUM(bytes) BY user")
                .countTotal(true)
                .build());

        assertThat(result.truncated()).isFalse();
        assertThat(result.totalRows()).isNull();
        assertThat(ELASTIC.findAll(WireMock.postRequestedFor(WireMock.urlPathEqualTo(QUERY_PATH)))).hasSize(1);
    }

    @Test
    void testLimitCapped() {
        stubQuery(GROUPED);

        final Result result = service.query(Request.builder()
                .index(INDEX_REF)
                .pipeline("| SORT bytes DESC")
                .limit(50_000)
                .build());

        assertThat(result.limit()).isEqualTo(10_000);
        assertThat(result.limitNote()).contains("over 10000").contains("had no LIMIT");
        assertThat(result.query()).endsWith("| LIMIT 10000");
    }

    @Test
    void testConfiguredDefaultLimit() {
        config = new ElasticSearchConfig(null, null, null, null, null, null, 25, null);
        stubQuery(GROUPED);

        assertThat(service.query(request("")).query()).isEqualTo("FROM proxy-logs\n| LIMIT 25");
    }

    @Test
    void testFilterAndTimeRangeAreTheRequestFilter() {
        indexFieldCache.put("user", ElasticIndexField.builder().fldName("user").fldType(FieldType.KEYWORD)
                .nativeType("keyword").build());
        stubQuery(GROUPED);
        final ExpressionOperator filter = ExpressionOperator.builder()
                .addTerm("user", Condition.EQUALS, "alice")
                .build();

        service.query(Request.builder()
                .index(INDEX_REF)
                .pipeline("| STATS c = COUNT(*)")
                .filter(filter)
                .timeRange(new TimeRange("Two days", null, "2026-01-02T00:00:00.000Z", "2026-01-04T00:00:00.000Z"))
                .build());

        final JsonNode body = onlyQueryBody();
        // Only the KEEP on the first line names the time field.
        assertThat(body.path("query").asString()).doesNotContain("alice");
        assertThat(body.path("query").asString().lines().skip(1).toList())
                .noneMatch(line -> line.contains("@timestamp"));
        final String filterJson = body.path("filter").toString();
        assertThat(filterJson)
                .contains("\"user\"")
                .contains("alice")
                .contains("\"@timestamp\"")
                .contains("\"gte\":1767312000000")
                .contains("\"lt\":1767484800000");
    }

    @Test
    void testBadTimeIsRefused() {
        assertThatThrownBy(() -> service.query(Request.builder()
                .index(INDEX_REF)
                .pipeline("")
                .timeRange(new TimeRange(null, null, "last tuesday", null))
                .build()))
                .isInstanceOf(Refusal.class)
                .hasMessageContaining("can't be read");
    }

    @Test
    void testFromInjectionIsRefusedBeforeAnythingIsSent() {
        assertThatThrownBy(() -> service.query(request("| FROM secret-index | STATS c = COUNT(*)")))
                .isInstanceOf(Refusal.class)
                .satisfies(e -> assertThat(((Refusal) e).reason()).isEqualTo(Reason.COMMAND_NOT_ALLOWED));
        assertThatThrownBy(() -> service.query(request("| WHERE a == \"x\" /* | FROM secret-index")))
                .isInstanceOf(Refusal.class)
                .satisfies(e -> assertThat(((Refusal) e).reason()).isEqualTo(Reason.INVALID));

        assertThat(ELASTIC.findAll(WireMock.postRequestedFor(WireMock.urlPathEqualTo(QUERY_PATH)))).isEmpty();
    }

    @Test
    void testPermissionChecked() {
        when(securityContext.hasDocumentPermission(INDEX_REF, DocumentPermission.USE)).thenReturn(false);

        assertThatThrownBy(() -> service.query(request("")))
                .isInstanceOf(PermissionException.class);
        assertThat(ELASTIC.findAll(WireMock.anyRequestedFor(WireMock.anyUrl()))).isEmpty();
    }

    @Test
    void testOldClusterRefused() {
        stubVersion("8.13.4");

        assertThatThrownBy(() -> service.query(request("| STATS c = COUNT(*)")))
                .isInstanceOf(Refusal.class)
                .satisfies(e -> assertThat(((Refusal) e).reason()).isEqualTo(Reason.CLUSTER_TOO_OLD))
                .hasMessageContaining("8.13.4")
                .hasMessageContaining("8.14 or later");
        assertThat(ELASTIC.findAll(WireMock.postRequestedFor(WireMock.urlPathEqualTo(QUERY_PATH)))).isEmpty();
    }

    @Test
    void testPartialResultsNotAskedOfANineNoughtCluster() {
        // 9.0 came out beside 8.18, before allow_partial_results (8.19, 9.1), and refuses it.
        stubVersion("9.0.8");
        stubQuery(GROUPED);

        service.query(request(""));

        assertThat(onlyQueryRequest().queryParameter("allow_partial_results").isPresent()).isFalse();
    }

    @Test
    void testPartialResultsAskedOfANineOneCluster() {
        stubVersion("9.1.0");
        stubQuery(GROUPED);

        service.query(request(""));

        assertThat(onlyQueryRequest().queryParameter("allow_partial_results").isPresent()).isTrue();
    }

    @Test
    void testPartialResultsNotAskedOfOlderClusters() {
        stubVersion("8.14.0");
        stubQuery(GROUPED);

        service.query(request(""));

        assertThat(onlyQueryRequest().queryParameter("allow_partial_results").isPresent()).isFalse();
    }

    @Test
    void testTheTimeZoneIsSentAndSaidInTheResult() {
        stubQuery(GROUPED);

        final Result result = service.query(Request.builder()
                .index(INDEX_REF)
                .pipeline("")
                .timeZone("Australia/Canberra")
                .build());

        assertThat(onlyQueryBody().get("time_zone").asString()).isEqualTo("Australia/Canberra");
        assertThat(result.timeZone()).isEqualTo("Australia/Canberra");
    }

    @Test
    void testNoTimeZoneIsSentForUtc() {
        stubQuery(GROUPED);

        final Result result = service.query(request(""));

        assertThat(onlyQueryBody().has("time_zone")).isFalse();
        assertThat(result.timeZone()).isNull();
    }

    @Test
    void testAClusterThatRefusesTheTimeZoneRunsTheQueryInUtc() {
        stubQuery(GROUPED);
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(QUERY_PATH))
                .atPriority(1)
                .withRequestBody(WireMock.containing("time_zone"))
                .willReturn(ElasticWireMock.elasticResponse(400, """
                        {"error": {"type": "x_content_parse_exception",
                         "reason": "[1:40] [esql/query] unknown field [time_zone]"}, "status": 400}""")));

        final Result result = service.query(Request.builder()
                .index(INDEX_REF)
                .pipeline("")
                .timeZone("+11:00")
                .build());

        final List<LoggedRequest> requests = ELASTIC.findAll(WireMock.postRequestedFor(
                WireMock.urlPathEqualTo(QUERY_PATH)));
        assertThat(requests).hasSize(2);
        assertThat(json(requests.getLast().getBodyAsString()).has("time_zone")).isFalse();
        assertThat(result.timeZone()).isNull();
        assertThat(result.rows()).isNotEmpty();
    }

    @Test
    void testEsqlVersion() {
        assertThat(service.esqlVersion(INDEX_REF)).contains("9.5.3");
        stubVersion("8.13.0");
        assertThat(service.esqlVersion(INDEX_REF)).isEmpty();
        when(securityContext.hasDocumentPermission(INDEX_REF, DocumentPermission.USE)).thenReturn(false);
        stubVersion("9.5.3");
        assertThat(service.esqlVersion(INDEX_REF)).isEmpty();
        assertThat(service.esqlVersion(null)).isEmpty();
    }

    @Test
    void testVersions() {
        assertThat(ElasticEsqlService.atLeast("8.14.0", ElasticEsqlService.MIN_VERSION)).isTrue();
        assertThat(ElasticEsqlService.atLeast("8.14.0-SNAPSHOT", ElasticEsqlService.MIN_VERSION)).isTrue();
        assertThat(ElasticEsqlService.atLeast("9.0.0", ElasticEsqlService.MIN_VERSION)).isTrue();
        assertThat(ElasticEsqlService.atLeast("8.13.9", ElasticEsqlService.MIN_VERSION)).isFalse();
        assertThat(ElasticEsqlService.atLeast("7.17.0", ElasticEsqlService.MIN_VERSION)).isFalse();
        assertThat(ElasticEsqlService.atLeast("unknown", ElasticEsqlService.MIN_VERSION)).isFalse();
        assertThat(ElasticEsqlService.atLeast(null, ElasticEsqlService.MIN_VERSION)).isFalse();
    }

    @Test
    void testUnknownColumn() {
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(QUERY_PATH))
                .willReturn(ElasticWireMock.elasticResponse(400, """
                        {"error": {"root_cause": [{"type": "verification_exception",
                         "reason": "Found 1 problem\\nline 2:28: Unknown column [usr]"}],
                         "type": "verification_exception",
                         "reason": "Found 1 problem\\nline 2:28: Unknown column [usr]"}, "status": 400}""")));

        assertThatThrownBy(() -> service.query(request("| STATS c = COUNT(*) BY usr")))
                .isInstanceOf(Refusal.class)
                .satisfies(e -> {
                    final Refusal refusal = (Refusal) e;
                    assertThat(refusal.reason()).isEqualTo(Reason.UNKNOWN_FIELD);
                    assertThat(refusal.names()).containsExactly("usr");
                })
                .hasMessage("'usr' isn't a field Stroom lists for Elastic Index 'Proxy Logs', so ES|QL can't read it "
                            + "here (a type Stroom doesn't support, or the index doc's fields need refreshing from "
                            + "the index). Elasticsearch said: line 2:28: Unknown column [usr]");
    }

    @Test
    void testAFieldTheDocDoesntListIsRefusedSayingSo() {
        // E.g. a geo_point field, of a type Stroom doesn't support: the KEEP leaves it out, so Elasticsearch doesn't
        // know it, and the refusal says why, naming every such column.
        stubError(400, """
                {"error": {"type": "verification_exception",
                 "reason": "Found 2 problems\\nline 2:8: Unknown column [loc]\\nline 2:13: Unknown column [lab]"},
                 "status": 400}""");

        assertThatThrownBy(() -> service.query(request("| KEEP loc, lab")))
                .isInstanceOf(Refusal.class)
                .satisfies(e -> assertThat(((Refusal) e).names()).containsExactly("loc", "lab"))
                .hasMessageStartingWith("'loc', 'lab' aren't fields Stroom lists for Elastic Index 'Proxy "
                                        + "Logs', so ES|QL can't read them here");
        assertThat(onlyQueryBody().path("query").asString()).startsWith("FROM proxy-logs | KEEP `@timestamp`, ");
    }

    @Test
    void testAFieldTheDocListsButTheIndexDoesntHaveIsLeftOutAndTheQueryRunAgain() {
        // The doc's fields not refreshed since title was dropped from the mapping: Elasticsearch names it on the
        // first line, the KEEP's.
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(QUERY_PATH))
                .withRequestBody(WireMock.containing("`title`"))
                .atPriority(1)
                .willReturn(ElasticWireMock.elasticResponse(400, """
                        {"error": {"type": "verification_exception",
                         "reason": "Found 1 problem\\nline 1:70: Unknown column [title]"}, "status": 400}""")));
        stubQuery(GROUPED);

        final Result result = service.query(request("| STATS total = SUM(bytes) BY user"));

        assertThat(result.rows()).hasSize(2);
        // Named in the result, so the user can refresh the doc's fields (decided by the user 2026-11-28).
        assertThat(result.missingFields()).containsExactly("title");
        final List<LoggedRequest> sent = ELASTIC.findAll(WireMock.postRequestedFor(
                WireMock.urlPathEqualTo(QUERY_PATH)));
        assertThat(sent).hasSize(2);
        assertThat(json(sent.get(1).getBodyAsString()).path("query").asString()).startsWith(
                "FROM proxy-logs | KEEP `@timestamp`, `bytes`, `message`, `message.keyword`, `user`\n");
    }

    @Test
    void testTheTotalIsCountedOnTheSameFields() {
        stubQuery(GROUPED);
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(QUERY_PATH))
                .withRequestBody(WireMock.containing("stroom_total_rows"))
                .atPriority(1)
                .willReturn(ElasticWireMock.elasticResponse(200, """
                        {"took": 3, "columns": [{"name": "stroom_total_rows", "type": "long"}], "values": [[42]]}""")));

        service.query(Request.builder()
                .index(INDEX_REF)
                .pipeline("| STATS total = SUM(bytes) BY user | LIMIT 2")
                .countTotal(true)
                .build());

        assertThat(ELASTIC.findAll(WireMock.postRequestedFor(WireMock.urlPathEqualTo(QUERY_PATH))))
                .hasSize(2)
                .allSatisfy(sent -> assertThat(json(sent.getBodyAsString()).path("query").asString())
                        .startsWith("FROM proxy-logs | KEEP `@timestamp`, `bytes`, "));
    }

    @Test
    void testANestedFieldAndTheFieldsInsideItAreNotKept() {
        // ES|QL reads neither, so naming them in the KEEP would fail every query.
        final ElasticIndexDoc doc = createIndex(INDEX_NAME);
        final List<ElasticIndexField> fields = new ArrayList<>(doc.getFields());
        fields.add(ElasticIndexField.builder().fldName("recipients").fldType(FieldType.NESTED).nativeType("nested")
                .build());
        fields.add(ElasticIndexField.builder().fldName("recipients.name").fldType(FieldType.KEYWORD)
                .nativeType("keyword").build());
        fields.add(ElasticIndexField.builder().fldName("recipientsCount").fldType(FieldType.LONG).nativeType("long")
                .build());
        when(elasticIndexStore.readDocument(INDEX_REF)).thenReturn(doc.copy().fields(fields).build());
        stubQuery(GROUPED);

        service.query(request(""));

        assertThat(onlyQueryBody().path("query").asString()).startsWith(
                "FROM proxy-logs | KEEP `@timestamp`, `bytes`, `message`, `message.keyword`, `recipientsCount`, "
                + "`title`, `user`\n");
    }

    @Test
    void testANameIsQuotedWithAnyBackquoteDoubled() {
        assertThat(EsqlPipeline.quoted("weird`name")).isEqualTo("`weird``name`");
        assertThat(EsqlPipeline.parse("| LIMIT 1").query("logs", List.of("a", "b.c")))
                .isEqualTo("FROM logs | KEEP `a`, `b.c`\n| LIMIT 1");
    }

    @Test
    void testADocListingNoFieldsIsRefusedBeforeAnythingIsSent() {
        when(elasticIndexStore.readDocument(INDEX_REF)).thenReturn(createIndex(INDEX_NAME).copy()
                .fields(List.of())
                .build());

        assertThatThrownBy(() -> service.query(request("| STATS c = COUNT(*)")))
                .isInstanceOf(Refusal.class)
                .satisfies(e -> assertThat(((Refusal) e).reason()).isEqualTo(Reason.NOT_QUERYABLE))
                .hasMessageStartingWith("Elastic Index 'Proxy Logs' lists no fields, so ES|QL has none to read: "
                                        + "refresh its fields from the index");
        assertThat(ELASTIC.findAll(WireMock.postRequestedFor(WireMock.urlPathEqualTo(QUERY_PATH)))).isEmpty();
    }

    @Test
    void testOtherErrorsInElasticsearchsWords() {
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(QUERY_PATH))
                .willReturn(ElasticWireMock.elasticResponse(400, """
                        {"error": {"type": "parsing_exception", "reason": "line 2:3: mismatched input 'STATZ'"},
                         "status": 400}""")));

        assertThatThrownBy(() -> service.query(request("| STATS c = COUNT(*) BY user")))
                .isInstanceOf(Refusal.class)
                .satisfies(e -> assertThat(((Refusal) e).reason()).isEqualTo(Reason.REFUSED))
                .hasMessageContaining("mismatched input 'STATZ'");
    }

    @Test
    void testTimeout() {
        config = new ElasticSearchConfig(null, null, null, null, null, null, null, StroomDuration.ofMillis(300));
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(QUERY_PATH))
                .willReturn(ElasticWireMock.elasticResponse(200, GROUPED).withFixedDelay(3_000)));

        assertThatThrownBy(() -> service.query(request("| STATS c = COUNT(*)")))
                .isInstanceOf(Refusal.class)
                .satisfies(e -> assertThat(((Refusal) e).reason()).isEqualTo(Reason.TIMEOUT))
                .hasMessageContaining("cancelled");
    }

    @Test
    void testStopCancelsARunningQueryPromptly() {
        // Before, a stop was seen only once the query ended or reached its time limit (2 minutes by default), while
        // Elasticsearch kept working.
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(QUERY_PATH))
                .willReturn(ElasticWireMock.elasticResponse(200, GROUPED).withFixedDelay(20_000)));
        final long startNs = System.nanoTime();
        final BooleanSupplier stopped = () -> System.nanoTime() - startNs > Duration.ofMillis(300).toNanos();

        assertThatThrownBy(() -> service.query(Request.builder()
                .index(INDEX_REF)
                .pipeline("| STATS c = COUNT(*)")
                .stopped(stopped)
                .build()))
                .isInstanceOf(Refusal.class)
                .satisfies(e -> assertThat(((Refusal) e).reason()).isEqualTo(Reason.STOPPED))
                .hasMessage("The query was stopped, so it was cancelled in Elasticsearch");

        assertThat(Duration.ofNanos(System.nanoTime() - startNs)).isLessThan(Duration.ofSeconds(3));
        assertThat(ELASTIC.findAll(WireMock.postRequestedFor(WireMock.urlPathEqualTo(QUERY_PATH)))).hasSize(1);
    }

    @Test
    void testAQueryStoppedBeforeItStartsIsNotSent() {
        stubQuery(GROUPED);

        assertThatThrownBy(() -> service.query(Request.builder()
                .index(INDEX_REF)
                .pipeline("| STATS c = COUNT(*)")
                .stopped(() -> true)
                .build()))
                .isInstanceOf(Refusal.class)
                .satisfies(e -> assertThat(((Refusal) e).reason()).isEqualTo(Reason.STOPPED));
        assertThat(ELASTIC.findAll(WireMock.postRequestedFor(WireMock.urlPathEqualTo(QUERY_PATH)))).isEmpty();
    }

    @Test
    void testAQueryThatIsNeverStoppedStillEndsAtItsTimeLimit() {
        config = new ElasticSearchConfig(null, null, null, null, null, null, null, StroomDuration.ofMillis(600));
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(QUERY_PATH))
                .willReturn(ElasticWireMock.elasticResponse(200, GROUPED).withFixedDelay(20_000)));
        final long startNs = System.nanoTime();

        assertThatThrownBy(() -> service.query(Request.builder()
                .index(INDEX_REF)
                .pipeline("| STATS c = COUNT(*)")
                .stopped(() -> false)
                .build()))
                .isInstanceOf(Refusal.class)
                .satisfies(e -> assertThat(((Refusal) e).reason()).isEqualTo(Reason.TIMEOUT));
        assertThat(Duration.ofNanos(System.nanoTime() - startNs))
                .isGreaterThanOrEqualTo(Duration.ofMillis(600))
                .isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void testATransientCircuitBreakerSaysToTryAgainShortly() {
        stubError(429, breaker("parent", "TRANSIENT", 429));

        assertThatThrownBy(() -> service.query(request("| STATS c = COUNT(*) BY user")))
                .isInstanceOf(Refusal.class)
                .satisfies(e -> assertThat(((Refusal) e).reason()).isEqualTo(Reason.CLUSTER_BUSY))
                .hasMessage("Elasticsearch is short of memory right now, so it refused the query: try again "
                            + "shortly. Elasticsearch said: [parent] Data too large, data for [<http_request>] "
                            + "would be [1030000000/982.2mb], which is larger than the limit of "
                            + "[1020054732/972.7mb]");
    }

    @Test
    void testAPermanentCircuitBreakerSaysToAskForLess() {
        stubError(500, breaker("parent", "PERMANENT", 500));

        assertThatThrownBy(() -> service.query(request("| STATS c = COUNT(*) BY user")))
                .isInstanceOf(Refusal.class)
                .satisfies(e -> assertThat(((Refusal) e).reason()).isEqualTo(Reason.TOO_MUCH_MEMORY))
                .hasMessageStartingWith("The query needs more memory than Elasticsearch allows it: narrow the time "
                                        + "range, group by fewer high-cardinality fields, avoid MV_EXPAND on large "
                                        + "multi-value fields, or lower the LIMIT. Elasticsearch said: [parent] Data "
                                        + "too large");
    }

    @Test
    void testTheRequestBreakerIsTheQueryNeedingTooMuchMemoryWhateverItsDurability() {
        // The request breaker counts the query's own memory: trying it again as it is won't help.
        stubError(429, breaker("request", "TRANSIENT", 429));

        assertThatThrownBy(() -> service.query(request("| STATS c = COUNT(*) BY user")))
                .isInstanceOf(Refusal.class)
                .satisfies(e -> assertThat(((Refusal) e).reason()).isEqualTo(Reason.TOO_MUCH_MEMORY))
                .hasMessageContaining("Elasticsearch said: [request] Data too large");
    }

    @Test
    void testARejectedExecutionSaysTheClusterIsOverloaded() {
        stubError(429, """
                {"error": {"root_cause": [{"type": "es_rejected_execution_exception",
                  "reason": "rejected execution of TimedRunnable on QueueResizingEsThreadPoolExecutor[name = \
                node/search, queue capacity = 1000]"}],
                 "type": "search_phase_execution_exception", "reason": "all shards failed", "phase": "query",
                 "grouped": true,
                 "caused_by": {"type": "es_rejected_execution_exception",
                  "reason": "rejected execution of TimedRunnable on QueueResizingEsThreadPoolExecutor[name = \
                node/search, queue capacity = 1000]"}},
                 "status": 429}""");

        assertThatThrownBy(() -> service.query(request("| STATS c = COUNT(*) BY user")))
                .isInstanceOf(Refusal.class)
                .satisfies(e -> assertThat(((Refusal) e).reason()).isEqualTo(Reason.CLUSTER_BUSY))
                .hasMessage("Elasticsearch is overloaded right now, so it refused the query: try again shortly. "
                            + "Elasticsearch said: rejected execution of TimedRunnable on "
                            + "QueueResizingEsThreadPoolExecutor[name = node/search, queue capacity = 1000]");
    }

    @Test
    void testAnyOther429IsTheClusterOverloaded() {
        stubError(429, """
                {"error": {"type": "status_exception", "reason": "too many concurrent queries"}, "status": 429}""");

        assertThatThrownBy(() -> service.query(request("| STATS c = COUNT(*) BY user")))
                .isInstanceOf(Refusal.class)
                .satisfies(e -> assertThat(((Refusal) e).reason()).isEqualTo(Reason.CLUSTER_BUSY))
                .hasMessageEndingWith("Elasticsearch said: too many concurrent queries");
    }

    @Test
    void testRequestedTimeLimitIsNeverLongerThanConfigured() {
        config = new ElasticSearchConfig(null, null, null, null, null, null, null, StroomDuration.ofMillis(300));
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(QUERY_PATH))
                .willReturn(ElasticWireMock.elasticResponse(200, GROUPED).withFixedDelay(3_000)));

        assertThatThrownBy(() -> service.query(Request.builder()
                .index(INDEX_REF)
                .pipeline("")
                .timeLimit(Duration.ofMinutes(10))
                .build()))
                .isInstanceOf(Refusal.class)
                .satisfies(e -> assertThat(((Refusal) e).reason()).isEqualTo(Reason.TIMEOUT));
    }

    @Test
    void testTextGroupingRefusedWithKeywordSubField() {
        assertThatThrownBy(() -> service.query(request("| STATS c = COUNT(*) BY message")))
                .isInstanceOf(Refusal.class)
                .satisfies(e -> {
                    final Refusal refusal = (Refusal) e;
                    assertThat(refusal.reason()).isEqualTo(Reason.TEXT_GROUPING);
                    assertThat(refusal.names()).containsExactly("message", "message.keyword");
                })
                .hasMessageContaining("group by its keyword sub-field 'message.keyword'");
        // Without a keyword sub-field there is nothing better to group by.
        stubQuery(GROUPED);
        assertThat(service.query(request("| STATS c = COUNT(*) BY title")).rows()).hasSize(2);
    }

    @Test
    void testIndexNameThatFromCantRead() {
        when(elasticIndexStore.readDocument(INDEX_REF)).thenReturn(createIndex("logs | FROM secret"));

        assertThatThrownBy(() -> service.query(request("")))
                .isInstanceOf(Refusal.class)
                .satisfies(e -> assertThat(((Refusal) e).reason()).isEqualTo(Reason.NOT_QUERYABLE));
    }

    @Test
    void testIndexPatternsAndListsAreRead() {
        when(elasticIndexStore.readDocument(INDEX_REF)).thenReturn(createIndex("logs-*,archive-2026.*"));
        stubQuery(GROUPED);

        assertThat(service.query(request("")).query()).startsWith("FROM logs-*,archive-2026.*\n");
    }

    @Test
    void testMissingIndexDoc() {
        when(elasticIndexStore.readDocument(INDEX_REF)).thenReturn(null);

        assertThatThrownBy(() -> service.query(request("")))
                .isInstanceOf(Refusal.class)
                .satisfies(e -> assertThat(((Refusal) e).reason()).isEqualTo(Reason.NOT_FOUND));
    }

    @Test
    void testStreamsAreNotLookedUp() {
        // For speed, the documents' streams aren't looked up, even when the index has StreamId: the ES|QL query is
        // the only request, with no filter added to it.
        when(elasticIndexStore.readDocument(INDEX_REF)).thenReturn(withStreamIds(createIndex(INDEX_NAME)));
        stubQuery(GROUPED);

        service.query(request("| STATS c = COUNT(*)"));

        assertThat(onlyQueryBody().has("filter")).isFalse();
        assertThat(ELASTIC.findAll(WireMock.postRequestedFor(WireMock.urlPathEqualTo("/" + INDEX_NAME
                                                                                      + "/_search")))).isEmpty();
    }

    @Test
    void testTypedValues() {
        final ElasticEsqlService.Response response = ElasticEsqlService.parse(json("""
                {"took": 1, "columns": [
                  {"name": "l", "type": "long"}, {"name": "d", "type": "double"}, {"name": "b", "type": "boolean"},
                  {"name": "u", "type": "unsigned_long"}, {"name": "m", "type": "keyword"},
                  {"name": "n", "type": "keyword"}, {"name": "t", "type": "date"}],
                 "values": [[1, 2.5, true, 18446744073709551615, ["a", "b"], null, "2026-01-01T00:00:00.000Z"]]}"""));

        assertThat(response.rows().getFirst()).containsExactly(1L, 2.5, true,
                new BigInteger("18446744073709551615"), List.of("a", "b"), null, "2026-01-01T00:00:00.000Z");
    }

    @Test
    void testWarningsPassedOn() {
        // As Elasticsearch 9.5.3 answers a comparison on a multi-valued field: the row is dropped, with warnings.
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(QUERY_PATH))
                .atPriority(5)
                .willReturn(ElasticWireMock.elasticResponse(200, GROUPED).withHeader("Warning",
                        WARNING_AGENT + "\"No limit defined, adding default limit of [1000]\"",
                        WARNING_AGENT + "\"Line 2:9: evaluation of [t == \\\"a@x\\\"] failed, treating result as "
                        + "null. Only first 20 failures recorded.\"",
                        WARNING_AGENT + "\"Line 2:9: java.lang.IllegalArgumentException: single-value function "
                        + "encountered multi-value\"")));

        final Result result = service.query(request("| WHERE t == \"a@x\" | STATS total = COUNT(*) BY user"));

        assertThat(result.warnings()).containsExactly(
                "Line 2:9: evaluation of [t == \"a@x\"] failed, treating result as null. Only first 20 failures "
                + "recorded.",
                "Line 2:9: java.lang.IllegalArgumentException: single-value function encountered multi-value");
    }

    @Test
    void testNoWarnings() {
        stubQuery(GROUPED);

        final Result result = service.query(request("| STATS total = COUNT(*) BY user"));

        assertThat(result.warnings()).isEmpty();
    }

    @Test
    void testWarningsCleanedUp() {
        final List<String> headers = new ArrayList<>();
        headers.add(WARNING_AGENT + "\"No limit defined, adding default limit of [1000]\"");
        headers.add("text alone");
        headers.add("text alone");
        headers.add("taken out, still escaped: [t == \\\"x\\\"]");
        headers.add(WARNING_AGENT + "\"with a date\" \"Sat, 15 Nov 2026 12:00:00 GMT\"");
        headers.add("  ");
        for (int i = 0; i < 20; i++) {
            headers.add("warning " + i);
        }

        assertThat(ElasticEsqlService.warnings(headers))
                .hasSize(ElasticEsqlService.MAX_WARNINGS)
                .startsWith("text alone", "taken out, still escaped: [t == \"x\"]", "with a date", "warning 0");
        assertThat(ElasticEsqlService.warnings(null)).isEmpty();
    }

    @Test
    void testPartialResultsRefused() {
        assertThatThrownBy(() -> ElasticEsqlService.parse(json("""
                {"took": 1, "is_partial": true, "columns": [], "values": []}""")))
                .isInstanceOf(Refusal.class)
                .hasMessageContaining("only part of the results");
    }

    /// A circuit breaker's error, as Elasticsearch gives it: the breaker's name starts its reason, and its
    /// durability says whether it may pass.
    ///
    /// @param name       The breaker, e.g. `parent` or `request`.
    /// @param durability `TRANSIENT` or `PERMANENT`.
    /// @param status     The HTTP status Elasticsearch answers with.
    /// @return The error body.
    static String breaker(final String name, final String durability, final int status) {
        final String reason = "[" + name + "] Data too large, data for [<http_request>] would be "
                              + "[1030000000/982.2mb], which is larger than the limit of [1020054732/972.7mb]";
        return """
                {"error": {"root_cause": [{"type": "circuit_breaking_exception", "reason": "%1$s",
                  "bytes_wanted": 1030000000, "bytes_limit": 1020054732, "durability": "%2$s"}],
                 "type": "circuit_breaking_exception", "reason": "%1$s",
                 "bytes_wanted": 1030000000, "bytes_limit": 1020054732, "durability": "%2$s"},
                 "status": %3$d}""".formatted(reason, durability, status);
    }

    private void stubError(final int status, final String body) {
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(QUERY_PATH))
                .willReturn(ElasticWireMock.elasticResponse(status, body)));
    }

    private static Request request(final String pipeline) {
        return Request.builder()
                .index(INDEX_REF)
                .pipeline(pipeline)
                .build();
    }

    private void stubVersion(final String version) {
        ELASTIC.stubFor(WireMock.get(WireMock.urlPathEqualTo("/"))
                .willReturn(ElasticWireMock.elasticResponse(200, """
                        {"name": "node", "cluster_name": "c", "cluster_uuid": "u",
                         "version": {"number": "%s", "build_flavor": "default", "build_type": "docker",
                          "build_hash": "h", "build_date": "2026-01-01T00:00:00Z", "build_snapshot": false,
                          "lucene_version": "10", "minimum_wire_compatibility_version": "8.0.0",
                          "minimum_index_compatibility_version": "8.0.0"},
                         "tagline": "You Know, for Search"}""".formatted(version))));
    }

    private void stubQuery(final String body) {
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(QUERY_PATH))
                .atPriority(5)
                .willReturn(ElasticWireMock.elasticResponse(200, body)));
    }

    private LoggedRequest onlyQueryRequest() {
        final List<LoggedRequest> requests = ELASTIC.findAll(WireMock.postRequestedFor(
                WireMock.urlPathEqualTo(QUERY_PATH)));
        assertThat(requests).hasSize(1);
        return requests.getFirst();
    }

    private JsonNode onlyQueryBody() {
        return json(onlyQueryRequest().getBodyAsString());
    }

    private static JsonNode json(final String text) {
        return MAPPER.readTree(text);
    }

    private static ElasticIndexDoc withStreamIds(final ElasticIndexDoc doc) {
        final List<ElasticIndexField> fields = new ArrayList<>(doc.getFields());
        fields.add(ElasticIndexField.builder().fldName("StreamId").fldType(FieldType.ID).nativeType("long").build());
        return doc.copy().fields(fields).build();
    }

    private static ElasticIndexDoc createIndex(final String indexName) {
        return ElasticIndexDoc.builder()
                .uuid(INDEX_REF.getUuid())
                .name(INDEX_REF.getName())
                .clusterRef(CLUSTER_REF)
                .indexName(indexName)
                .timeField("@timestamp")
                .fields(List.of(
                        ElasticIndexField.builder().fldName("user").fldType(FieldType.KEYWORD).nativeType("keyword")
                                .build(),
                        ElasticIndexField.builder().fldName("bytes").fldType(FieldType.LONG).nativeType("long")
                                .build(),
                        ElasticIndexField.builder().fldName("message").fldType(FieldType.TEXT).nativeType("text")
                                .build(),
                        ElasticIndexField.builder().fldName("message.keyword").fldType(FieldType.KEYWORD)
                                .nativeType("keyword").multiFieldParent("message").build(),
                        ElasticIndexField.builder().fldName("title").fldType(FieldType.TEXT).nativeType("text")
                                .build(),
                        ElasticIndexField.builder().fldName("@timestamp").fldType(FieldType.DATE).nativeType("date")
                                .build()))
                .build();
    }
}
