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

import stroom.ai.api.AiService;
import stroom.ai.api.ElasticAggregatePages.Bucket;
import stroom.ai.api.ElasticAggregatePages.Count;
import stroom.ai.api.ElasticAggregatePages.CountRequest;
import stroom.ai.api.ElasticAggregatePages.Group;
import stroom.ai.api.ElasticAggregatePages.Interval;
import stroom.ai.api.ElasticAggregatePages.Metric;
import stroom.ai.api.ElasticAggregatePages.MetricKind;
import stroom.ai.api.ElasticAggregatePages.Page;
import stroom.ai.api.ElasticAggregatePages.PageRequest;
import stroom.ai.api.ElasticAggregatePages.Reason;
import stroom.ai.api.ElasticAggregatePages.Refusal;
import stroom.ai.api.ElasticAggregatePages.Scope;
import stroom.ai.api.ElasticAggregatePages.TimeRange;
import stroom.dictionary.api.WordListProvider;
import stroom.docref.DocRef;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.FieldType;
import stroom.query.common.v2.MockIndexFieldCache;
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
import com.github.tomakehurst.wiremock.stubbing.Scenario;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/// Tests [ElasticAggregatePagesService] with the real Elasticsearch Java client against a WireMock server standing
/// in for an Elasticsearch cluster.
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TestElasticAggregatePagesService {

    private static final DocRef CLUSTER_REF = new DocRef(ElasticClusterDoc.TYPE, "cluster-uuid", "Cluster");
    private static final DocRef PROXY = new DocRef(ElasticIndexDoc.TYPE, "proxy-uuid", "Proxy");
    private static final DocRef USERS = new DocRef(ElasticIndexDoc.TYPE, "users-uuid", "Users");
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String PROXY_SEARCH = "/proxy/_search";
    private static final String USERS_SEARCH = "/users/_search";
    private static final Instant FROM = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant TO = Instant.parse("2026-01-08T00:00:00Z");
    private static final String PAGE_1 = """
            {"took": 3, "timed_out": false, "aggregations": {"pages": {
              "after_key": {"user": "bob"},
              "buckets": [{"key": {"user": "alice"}, "doc_count": 4}, {"key": {"user": "bob"}, "doc_count": 2}]}}}""";
    private static final String PAGE_2 = """
            {"took": 2, "timed_out": false, "aggregations": {"pages": {
              "after_key": {"user": "carol"},
              "buckets": [{"key": {"user": "carol"}, "doc_count": 5}]}}}""";
    private static final String PAGE_END = """
            {"took": 1, "timed_out": false, "aggregations": {"pages": {
              "after_key": {"user": "carol"}, "buckets": []}}}""";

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
    @Mock
    private AiService aiService;
    @Mock
    private WordListProvider wordListProvider;

    private ElasticsearchClient client;
    private MockIndexFieldCache indexFieldCache;
    private ElasticAggregatePagesService service;

    @BeforeEach
    void setUp() {
        client = ElasticWireMock.createClient(ELASTIC);
        indexFieldCache = new MockIndexFieldCache();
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
        when(elasticIndexStore.readDocument(PROXY)).thenReturn(index(PROXY, "proxy", "@timestamp",
                List.of(field("user", "keyword", FieldType.KEYWORD),
                        field("url", "keyword", FieldType.KEYWORD),
                        field("message", "text", FieldType.TEXT),
                        field("bytes", "long", FieldType.LONG),
                        field("seen", "date_nanos", FieldType.DATE),
                        field("location", "geo_point", FieldType.KEYWORD),
                        field("items", "nested", FieldType.KEYWORD),
                        field("items.name", "keyword", FieldType.KEYWORD),
                        field("@timestamp", "date", FieldType.DATE))));
        when(elasticIndexStore.readDocument(USERS)).thenReturn(index(USERS, "users", null,
                List.of(field("sAMAccountName", "keyword", FieldType.KEYWORD))));
        service = new ElasticAggregatePagesService(securityContext, elasticIndexStore, elasticClusterStore,
                elasticClientCache, () -> aiService, indexFieldCache, wordListProvider);
    }

    @AfterEach
    void tearDown() throws IOException {
        client.close();
    }

    @Test
    void aPageIsACompositeAggregationOfTheGroupsInOrderWithEachMetricAsASubAggregation() {
        stubSearch(PROXY_SEARCH, PAGE_END);
        final Map<String, Object> after = new LinkedHashMap<>();
        after.put("user", "bob");
        after.put("day", "2026-01-02");
        final PageRequest request = new PageRequest(new Scope(PROXY, null, Map.of("url", List.of("a.com", "b.com")),
                FROM, TO),
                List.of(Group.terms("user", "user"), Group.time("day", Interval.DAY)),
                List.of(Metric.of("bytes_sum", MetricKind.SUM, "bytes"),
                        Metric.of("urls", MetricKind.DISTINCT, "url"),
                        Metric.of("first_time", MetricKind.MIN, null),
                        Metric.of("last_seen", MetricKind.MAX, "seen"),
                        Metric.of("least_bytes", MetricKind.MIN, "bytes"),
                        Metric.of("centre", MetricKind.CENTROID, "location"),
                        new Metric("first", MetricKind.FIRST_EVENT, List.of("url", "message"))),
                "Australia/Sydney", after, 50_000, Duration.ofSeconds(10), null);

        service.page(request);

        final JsonNode body = onlyBody(PROXY_SEARCH);
        assertThat(body.path("size").asInt(-1)).isZero();
        assertThat(body.path("track_total_hits").asBoolean(true)).isFalse();
        final JsonNode composite = body.path("aggs").path("pages").path("composite");
        assertThat(composite.path("size").asInt()).isEqualTo(10_000);
        assertThat(composite.path("sources").toString()).isEqualTo("[{\"user\":{\"terms\":{\"field\":\"user\"}}},"
                                                                   + "{\"day\":{\"date_histogram\":{"
                                                                   + "\"field\":\"@timestamp\","
                                                                   + "\"calendar_interval\":\"1d\","
                                                                   + "\"time_zone\":\"Australia/Sydney\","
                                                                   + "\"format\":\"yyyy-MM-dd\"}}}]");
        assertThat(composite.path("after").toString()).isEqualTo("{\"user\":\"bob\",\"day\":\"2026-01-02\"}");
        final String filters = body.path("query").path("bool").path("filter").toString();
        assertThat(filters)
                .contains("{\"range\":{\"@timestamp\":{\"gte\":1767225600000,\"lt\":1767830400000,"
                          + "\"format\":\"epoch_millis\"}}}")
                .contains("{\"terms\":{\"url\":[\"a.com\",\"b.com\"]}}")
                .contains("{\"exists\":{\"field\":\"user\"}}")
                .contains("{\"exists\":{\"field\":\"@timestamp\"}}");
        final JsonNode aggs = body.path("aggs").path("pages").path("aggs");
        assertThat(aggs.path("bytes_sum").toString()).isEqualTo("{\"sum\":{\"field\":\"bytes\"}}");
        assertThat(aggs.path("urls").toString())
                .isEqualTo("{\"cardinality\":{\"field\":\"url\",\"precision_threshold\":3000}}");
        assertThat(aggs.path("first_time").toString())
                .isEqualTo("{\"min\":{\"field\":\"@timestamp\",\"format\":\"strict_date_optional_time\"}}");
        assertThat(aggs.path("last_seen").toString())
                .isEqualTo("{\"max\":{\"field\":\"seen\",\"format\":\"strict_date_optional_time\"}}");
        assertThat(aggs.path("least_bytes").toString()).isEqualTo("{\"min\":{\"field\":\"bytes\"}}");
        assertThat(aggs.path("centre").toString()).isEqualTo("{\"geo_centroid\":{\"field\":\"location\"}}");
        assertThat(aggs.path("first").toString()).isEqualTo("{\"top_hits\":{\"size\":1,\"_source\":false,"
                                                            + "\"fields\":[\"url\",\"message\"],"
                                                            + "\"sort\":[{\"@timestamp\":{\"order\":\"asc\","
                                                            + "\"numeric_type\":\"date\"}}]}}");
        assertThat(onlyRequest(PROXY_SEARCH).queryParameter("allow_partial_search_results").firstValue())
                .isEqualTo("false");
    }

    @Test
    void anHourGroupIsAFixedIntervalInUtcKeyedByMillisAndTheSizeIsAtLeastOne() {
        stubSearch(PROXY_SEARCH, PAGE_END);

        service.page(new PageRequest(scope(PROXY), List.of(Group.time("hour", Interval.HOUR)), List.of(), null,
                null, 0, null, null));

        final JsonNode body = onlyBody(PROXY_SEARCH);
        final JsonNode composite = body.path("aggs").path("pages").path("composite");
        assertThat(composite.path("size").asInt()).isEqualTo(1);
        assertThat(composite.path("sources").toString()).isEqualTo("[{\"hour\":{\"date_histogram\":{"
                                                                   + "\"field\":\"@timestamp\","
                                                                   + "\"fixed_interval\":\"1h\","
                                                                   + "\"time_zone\":\"UTC\"}}}]");
        assertThat(composite.has("after")).isFalse();
        assertThat(body.path("aggs").path("pages").has("aggs")).isFalse();
        // No time range was asked for, so none is a filter.
        assertThat(body.path("query").toString()).doesNotContain("range");
    }

    @Test
    void timesWithinTheRangeAreRangesOfTheTimeFieldOneOfWhichMustMatch() {
        stubSearch(PROXY_SEARCH, PAGE_END);
        final Instant first = Instant.parse("2026-01-01T08:00:00Z");
        final Instant second = Instant.parse("2026-01-02T17:30:00Z");

        service.page(new PageRequest(new Scope(PROXY, null, null, FROM, TO, List.of(
                new TimeRange(first, first.plusSeconds(1800)), new TimeRange(second, second.plusSeconds(1800)))),
                List.of(Group.terms("user", "user")), List.of(), null, null, 10, null, null));

        assertThat(onlyBody(PROXY_SEARCH).path("query").path("bool").path("filter").toString())
                .contains("{\"bool\":{\"should\":[{\"range\":{\"@timestamp\":{\"gte\":1767254400000,"
                          + "\"lt\":1767256200000,\"format\":\"epoch_millis\"}}},{\"range\":{\"@timestamp\":{"
                          + "\"gte\":1767375000000,\"lt\":1767376800000,\"format\":\"epoch_millis\"}}}],"
                          + "\"minimum_should_match\":1}}");
        assertRefused(() -> service.page(new PageRequest(new Scope(PROXY, null, null, FROM, TO, List.of(
                new TimeRange(second, first))), List.of(Group.terms("user", "user")), List.of(), null, null, 10,
                null, null)), Reason.INVALID);
    }

    @Test
    void theFilterIsTheSearchExpressionAsQueryDsl() {
        indexFieldCache.put("user", field("user", "keyword", FieldType.KEYWORD));
        stubSearch(PROXY_SEARCH, PAGE_END);
        final ExpressionOperator filter = ExpressionOperator.builder()
                .addTerm("user", Condition.EQUALS, "alice")
                .build();

        service.page(new PageRequest(new Scope(PROXY, filter, null, null, null),
                List.of(Group.terms("url", "url")), List.of(), null, null, 10, null, null));

        assertThat(onlyBody(PROXY_SEARCH).path("query").path("bool").path("filter").toString())
                .contains("\"user\"")
                .contains("alice")
                .contains("{\"exists\":{\"field\":\"url\"}}");
    }

    @Test
    void aPageGivesEachGroupsKeyEventsAndMetricsAndTheKeyToReadAfter() {
        stubSearch(PROXY_SEARCH, """
                {"took": 7, "aggregations": {"pages": {
                  "after_key": {"user": "bob", "hour": 1767232800000, "ok": false, "ratio": 0.5},
                  "buckets": [
                    {"key": {"user": "alice", "hour": 1767229200000, "ok": true, "ratio": 1.5}, "doc_count": 4,
                     "bytes_sum": {"value": 1024.0},
                     "urls": {"value": 3},
                     "first_time": {"value": 1767229200123, "value_as_string": "2026-01-01T01:00:00.123Z"},
                     "least_bytes": {"value": 12.0},
                     "centre": {"location": {"lat": -35.3, "lon": 149.1}, "count": 4},
                     "first": {"hits": {"total": {"value": 4}, "hits": [
                       {"_index": "proxy", "_id": "a", "fields": {"url": ["a.com", "b.com"], "bytes": [7]}}]}}},
                    {"key": {"user": "bob", "hour": 1767232800000, "ok": false, "ratio": 0.5}, "doc_count": 1,
                     "bytes_sum": {"value": 0.0},
                     "urls": {"value": 0},
                     "first_time": {"value": null},
                     "least_bytes": {"value": null},
                     "centre": {"count": 0},
                     "first": {"hits": {"hits": [{"_index": "proxy", "_id": "b", "fields": {}}]}}}]}}}""");
        final List<Metric> metrics = List.of(Metric.of("bytes_sum", MetricKind.SUM, "bytes"),
                Metric.of("urls", MetricKind.DISTINCT, "url"),
                Metric.of("first_time", MetricKind.MIN, null),
                Metric.of("least_bytes", MetricKind.MIN, "bytes"),
                Metric.of("centre", MetricKind.CENTROID, "location"),
                new Metric("first", MetricKind.FIRST_EVENT, List.of("url", "bytes", "message")));

        final Page page = service.page(new PageRequest(scope(PROXY), List.of(Group.terms("user", "user"),
                Group.time("hour", Interval.HOUR), Group.terms("ok", "user"), Group.terms("ratio", "bytes")),
                metrics, null, null, 2, null, null));

        assertThat(page.tookMs()).isEqualTo(7);
        assertThat(page.query()).contains("\"composite\"");
        assertThat(page.buckets()).hasSize(2);
        final Bucket alice = page.buckets().getFirst();
        assertThat(alice.key()).containsExactly(Map.entry("user", "alice"), Map.entry("hour", 1767229200000L),
                Map.entry("ok", true), Map.entry("ratio", 1.5));
        assertThat(alice.events()).isEqualTo(4);
        assertThat(alice.values().get("bytes_sum")).isEqualTo(1024.0);
        assertThat(alice.values().get("urls")).isEqualTo(3L);
        assertThat(alice.values().get("first_time")).isEqualTo("2026-01-01T01:00:00.123Z");
        assertThat(alice.values().get("least_bytes")).isEqualTo(12.0);
        assertThat(alice.values().get("centre")).isEqualTo(List.of(149.1, -35.3));
        assertThat(alice.values().get("first")).isEqualTo(Map.of("url", "a.com", "bytes", 7L));
        final Bucket bob = page.buckets().getLast();
        assertThat(bob.values().get("bytes_sum")).isEqualTo(0.0);
        assertThat(bob.values().get("urls")).isEqualTo(0L);
        assertThat(bob.values()).containsEntry("first_time", null)
                .containsEntry("least_bytes", null)
                .containsEntry("centre", null)
                .containsEntry("first", Map.of());
        assertThat(page.after()).containsExactly(Map.entry("user", "bob"), Map.entry("hour", 1767232800000L),
                Map.entry("ok", false), Map.entry("ratio", 0.5));
    }

    @Test
    void aPageWithoutAnAfterKeyOrWithoutGroupsIsTheLast() {
        final List<Group> groups = List.of(Group.terms("user", "user"));

        final Page noAfterKey = ElasticAggregatePagesService.page(MAPPER.readTree("""
                {"took": 1, "aggregations": {"pages": {
                  "buckets": [{"key": {"user": "alice"}, "doc_count": 4}]}}}"""), groups, List.of(), "{}");
        final Page empty = ElasticAggregatePagesService.page(MAPPER.readTree(PAGE_END), groups, List.of(), "{}");

        assertThat(noAfterKey.buckets()).hasSize(1);
        assertThat(noAfterKey.after()).isNull();
        assertThat(empty.buckets()).isEmpty();
        assertThat(empty.after()).isNull();
    }

    @Test
    void pagesAreReadOneAfterAnotherByTheAfterKeyUntilAnEmptyPage() {
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(PROXY_SEARCH))
                .inScenario("paging").whenScenarioStateIs(Scenario.STARTED)
                .willReturn(ElasticWireMock.elasticResponse(200, PAGE_1)).willSetStateTo("2"));
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(PROXY_SEARCH))
                .inScenario("paging").whenScenarioStateIs("2")
                .willReturn(ElasticWireMock.elasticResponse(200, PAGE_2)).willSetStateTo("3"));
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(PROXY_SEARCH))
                .inScenario("paging").whenScenarioStateIs("3")
                .willReturn(ElasticWireMock.elasticResponse(200, PAGE_END)));

        final List<Bucket> all = new ArrayList<>();
        Map<String, Object> after = null;
        int pages = 0;
        do {
            final Page page = service.page(new PageRequest(scope(PROXY), List.of(Group.terms("user", "user")),
                    List.of(), null, after, 2, Duration.ofSeconds(10), null));
            all.addAll(page.buckets());
            after = page.after();
            pages++;
        } while (after != null);

        assertThat(pages).isEqualTo(3);
        assertThat(all).extracting(bucket -> bucket.key().get("user")).containsExactly("alice", "bob", "carol");
        assertThat(all).extracting(Bucket::events).containsExactly(4L, 2L, 5L);
        final List<LoggedRequest> requests = ELASTIC.findAll(WireMock.postRequestedFor(
                WireMock.urlPathEqualTo(PROXY_SEARCH)));
        assertThat(requests).hasSize(3);
        assertThat(MAPPER.readTree(requests.get(0).getBodyAsString()).path("aggs").path("pages")
                .path("composite").has("after")).isFalse();
        assertThat(MAPPER.readTree(requests.get(1).getBodyAsString()).path("aggs").path("pages")
                .path("composite").path("after").toString()).isEqualTo("{\"user\":\"bob\"}");
        assertThat(MAPPER.readTree(requests.get(2).getBodyAsString()).path("aggs").path("pages")
                .path("composite").path("after").toString()).isEqualTo("{\"user\":\"carol\"}");
    }

    @Test
    void aReadStoppedByItsCallerIsCancelled() {
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(PROXY_SEARCH))
                .willReturn(ElasticWireMock.elasticResponse(200, PAGE_END).withFixedDelay(3_000)));
        final AtomicBoolean stop = new AtomicBoolean();
        new Thread(() -> {
            try {
                Thread.sleep(300);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            stop.set(true);
        }).start();

        assertRefused(() -> service.page(new PageRequest(scope(PROXY), List.of(Group.terms("user", "user")),
                List.of(), null, null, 10, Duration.ofSeconds(30), stop::get)), Reason.STOPPED);
    }

    @Test
    void aReadAlreadyStoppedIsNeverSent() {
        assertRefused(() -> service.distinct(new CountRequest(scope(PROXY), "user", null, () -> true)),
                Reason.STOPPED);
        ELASTIC.verify(0, WireMock.postRequestedFor(WireMock.anyUrl()));
    }

    @Test
    void aReadPastItsTimeLimitTimesOut() {
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(PROXY_SEARCH))
                .willReturn(ElasticWireMock.elasticResponse(200, PAGE_END).withFixedDelay(3_000)));

        assertThatThrownBy(() -> service.page(new PageRequest(scope(PROXY), List.of(Group.terms("user", "user")),
                List.of(), null, null, 10, Duration.ofMillis(400), null)))
                .isInstanceOf(Refusal.class)
                .hasMessage("The read took longer than 400 ms, so it was cancelled")
                .satisfies(e -> assertThat(((Refusal) e).reason()).isEqualTo(Reason.TIMEOUT));
    }

    @Test
    void aBreakerIsToldApartFromAnOverloadedCluster() {
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(PROXY_SEARCH))
                .willReturn(ElasticWireMock.elasticResponse(429, TestElasticEsqlService.breaker("parent",
                        "TRANSIENT", 429))));
        assertRefused(() -> service.page(termsPage("user")), Reason.CLUSTER_BUSY);

        ELASTIC.resetAll();
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(PROXY_SEARCH))
                .willReturn(ElasticWireMock.elasticResponse(400, TestElasticEsqlService.breaker("request",
                        "PERMANENT", 400))));
        assertRefused(() -> service.page(termsPage("user")), Reason.TOO_MUCH_MEMORY);
    }

    @Test
    void anotherErrorIsRefusedInElasticsearchsWords() {
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(PROXY_SEARCH))
                .willReturn(ElasticWireMock.elasticResponse(400, """
                        {"error": {"root_cause": [{"type": "illegal_argument_exception",
                          "reason": "Field [location] of type [geo_point] is not supported for aggregation [sum]"}],
                          "type": "search_phase_execution_exception", "reason": "all shards failed"},
                         "status": 400}""")));

        assertThatThrownBy(() -> service.page(termsPage("user")))
                .isInstanceOf(Refusal.class)
                .hasMessageContaining("not supported for aggregation [sum]")
                .satisfies(e -> assertThat(((Refusal) e).reason()).isEqualTo(Reason.REFUSED));
    }

    @Test
    void badGroupsAndMetricsAreRefusedBeforeAnythingIsSent() {
        final Scope scope = scope(PROXY);
        final List<Group> user = List.of(Group.terms("user", "user"));
        assertRefused(() -> service.page(new PageRequest(scope, List.of(), List.of(), null, null, 10, null, null)),
                Reason.INVALID);
        assertRefused(() -> service.page(new PageRequest(scope, List.of(Group.terms("the-user", "user")), List.of(),
                null, null, 10, null, null)), Reason.INVALID);
        assertRefused(() -> service.page(new PageRequest(scope, user, List.of(Metric.of("bad name", MetricKind.SUM,
                "bytes")), null, null, 10, null, null)), Reason.INVALID);
        assertRefused(() -> service.page(new PageRequest(scope, user, List.of(Metric.of("user", MetricKind.SUM,
                "bytes")), null, null, 10, null, null)), Reason.INVALID);
        assertRefused(() -> service.page(new PageRequest(scope, user, List.of(Metric.of("total", MetricKind.SUM,
                null)), null, null, 10, null, null)), Reason.INVALID);
        assertRefused(() -> service.page(new PageRequest(scope, user, List.of(new Metric("first",
                MetricKind.FIRST_EVENT, List.of())), null, null, 10, null, null)), Reason.INVALID);
        assertRefused(() -> service.page(new PageRequest(scope, user, List.of(new Metric("both", MetricKind.DISTINCT,
                List.of("url", "user"))), null, null, 10, null, null)), Reason.INVALID);
        assertRefused(() -> service.page(new PageRequest(scope, List.of(new Group("day", "user", Interval.DAY)),
                List.of(), null, null, 10, null, null)), Reason.INVALID);
        assertRefused(() -> service.page(new PageRequest(scope, List.of(new Group("none", null, null)), List.of(),
                null, null, 10, null, null)), Reason.INVALID);
        assertRefused(() -> service.page(new PageRequest(scope, List.of(Group.time("day", Interval.DAY)), List.of(),
                "Not/AZone", null, 10, null, null)), Reason.INVALID);
        assertRefused(() -> service.page(new PageRequest(new Scope(PROXY, null, null, TO, FROM), user, List.of(),
                null, null, 10, null, null)), Reason.INVALID);
        ELASTIC.verify(0, WireMock.postRequestedFor(WireMock.anyUrl()));
    }

    @Test
    void tooManyTermsAreRefused() {
        final List<Object> many = new ArrayList<>();
        for (int i = 0; i <= 65_536; i++) {
            many.add("u" + i);
        }
        assertThatThrownBy(() -> service.page(new PageRequest(new Scope(PROXY, null, Map.of("user", many), null,
                null), List.of(Group.terms("user", "user")), List.of(), null, null, 10, null, null)))
                .isInstanceOf(Refusal.class)
                .hasMessageContaining("at most 65536")
                .satisfies(e -> assertThat(((Refusal) e).reason()).isEqualTo(Reason.INVALID));
    }

    @Test
    void aGroupOnATextNestedOrUnknownFieldIsRefused() {
        assertThatThrownBy(() -> service.page(termsPage("message")))
                .isInstanceOf(Refusal.class)
                .hasMessageContaining("keyword subfield")
                .satisfies(e -> assertThat(((Refusal) e).reason()).isEqualTo(Reason.FIELD_NOT_USABLE))
                .satisfies(e -> assertThat(((Refusal) e).names()).containsExactly("message"));
        assertRefused(() -> service.page(termsPage("items.name")), Reason.FIELD_NOT_USABLE);
        assertRefused(() -> service.page(termsPage("nope")), Reason.UNKNOWN_FIELD);
        assertRefused(() -> service.page(new PageRequest(new Scope(PROXY, null, Map.of("nope", List.of("x")), null,
                null), List.of(Group.terms("user", "user")), List.of(), null, null, 10, null, null)),
                Reason.UNKNOWN_FIELD);
        assertRefused(() -> service.page(new PageRequest(scope(PROXY), List.of(Group.terms("user", "user")),
                List.of(Metric.of("words", MetricKind.DISTINCT, "message")), null, null, 10, null, null)),
                Reason.FIELD_NOT_USABLE);
    }

    @Test
    void aDocWithoutATimeFieldCantBeReadByTime() {
        final List<Group> account = List.of(Group.terms("account", "sAMAccountName"));
        assertRefused(() -> service.page(new PageRequest(new Scope(USERS, null, null, FROM, null), account,
                List.of(), null, null, 10, null, null)), Reason.NO_TIME_FIELD);
        assertRefused(() -> service.page(new PageRequest(scope(USERS), List.of(Group.time("day", Interval.DAY)),
                List.of(), null, null, 10, null, null)), Reason.NO_TIME_FIELD);
        assertRefused(() -> service.page(new PageRequest(scope(USERS), account, List.of(Metric.of("first",
                MetricKind.MIN, null)), null, null, 10, null, null)), Reason.NO_TIME_FIELD);
        assertRefused(() -> service.page(new PageRequest(scope(USERS), account, List.of(new Metric("first",
                MetricKind.FIRST_EVENT, List.of("sAMAccountName"))), null, null, 10, null, null)),
                Reason.NO_TIME_FIELD);

        // Without a time, it is read.
        stubSearch(USERS_SEARCH, PAGE_END);
        assertThat(service.page(new PageRequest(scope(USERS), account, List.of(), null, null, 10, null, null))
                .buckets()).isEmpty();
    }

    @Test
    void aDistinctCountIsACardinalityWithTheEventsCountedExactly() {
        stubSearch(PROXY_SEARCH, """
                {"took": 9, "hits": {"total": {"value": 123456, "relation": "eq"}, "hits": []},
                 "aggregations": {"distinct": {"value": 4321}}}""");

        final Count count = service.distinct(new CountRequest(new Scope(PROXY, null, null, FROM, TO), "user",
                Duration.ofSeconds(10), null));

        assertThat(count.distinct()).isEqualTo(4321);
        assertThat(count.events()).isEqualTo(123456);
        assertThat(count.tookMs()).isEqualTo(9);
        final JsonNode body = onlyBody(PROXY_SEARCH);
        assertThat(count.query()).isEqualTo(body.toString());
        assertThat(body.path("size").asInt(-1)).isZero();
        assertThat(body.path("track_total_hits").asBoolean(false)).isTrue();
        assertThat(body.path("aggs").toString())
                .isEqualTo("{\"distinct\":{\"cardinality\":{\"field\":\"user\",\"precision_threshold\":40000}}}");
        assertThat(body.path("query").toString()).contains("\"range\"").doesNotContain("exists");
    }

    @Test
    void aDistinctCountOfABadFieldIsRefused() {
        assertRefused(() -> service.distinct(new CountRequest(scope(PROXY), null, null, null)), Reason.INVALID);
        assertRefused(() -> service.distinct(new CountRequest(scope(PROXY), "message", null, null)),
                Reason.FIELD_NOT_USABLE);
        assertRefused(() -> service.distinct(new CountRequest(scope(PROXY), "nope", null, null)),
                Reason.UNKNOWN_FIELD);
    }

    @Test
    void aDocTheUserCantUseIsRefusedOnEveryCall() {
        when(securityContext.hasDocumentPermission(PROXY, DocumentPermission.USE)).thenReturn(false);

        assertThatThrownBy(() -> service.page(termsPage("user"))).isInstanceOf(PermissionException.class);
        assertThatThrownBy(() -> service.distinct(new CountRequest(scope(PROXY), "user", null, null)))
                .isInstanceOf(PermissionException.class);
        ELASTIC.verify(0, WireMock.postRequestedFor(WireMock.anyUrl()));
    }

    @Test
    void aMissingDocIsNotFound() {
        assertRefused(() -> service.page(termsPage(new DocRef(ElasticIndexDoc.TYPE, "gone", "Gone"), "user")),
                Reason.NOT_FOUND);
        assertRefused(() -> service.page(new PageRequest(null, List.of(Group.terms("user", "user")), List.of(), null,
                null, 10, null, null)), Reason.INVALID);
    }

    // --------------------------------------------------------------------------------

    private static Scope scope(final DocRef doc) {
        return new Scope(doc, null, null, null, null);
    }

    private static PageRequest termsPage(final String field) {
        return termsPage(PROXY, field);
    }

    private static PageRequest termsPage(final DocRef doc, final String field) {
        return new PageRequest(scope(doc), List.of(Group.terms("g", field)), List.of(), null, null, 10, null, null);
    }

    private static void assertRefused(final ThrowingCallable call, final Reason reason) {
        assertThatThrownBy(call)
                .isInstanceOf(Refusal.class)
                .satisfies(e -> assertThat(((Refusal) e).reason()).isEqualTo(reason));
    }

    private static void stubSearch(final String path, final String response) {
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(path))
                .willReturn(ElasticWireMock.elasticResponse(200, response)));
    }

    private static JsonNode onlyBody(final String path) {
        return MAPPER.readTree(onlyRequest(path).getBodyAsString());
    }

    private static LoggedRequest onlyRequest(final String path) {
        final List<LoggedRequest> requests = ELASTIC.findAll(WireMock.anyRequestedFor(WireMock.urlPathEqualTo(path)));
        assertThat(requests).hasSize(1);
        return requests.getFirst();
    }

    private static ElasticIndexField field(final String name, final String nativeType, final FieldType type) {
        return ElasticIndexField.builder()
                .fldName(name)
                .fldType(type)
                .nativeType(nativeType)
                .build();
    }

    private static ElasticIndexDoc index(final DocRef doc,
                                         final String indexName,
                                         final String timeField,
                                         final List<ElasticIndexField> fields) {
        return ElasticIndexDoc.builder()
                .uuid(doc.getUuid())
                .name(doc.getName())
                .clusterRef(CLUSTER_REF)
                .indexName(indexName)
                .timeField(timeField)
                .fields(fields)
                .build();
    }
}
