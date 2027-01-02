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

package stroom.search.elastic.search;

import stroom.openai.shared.OpenAIModelDoc;
import stroom.query.common.v2.Coprocessors;
import stroom.query.common.v2.ResultStore;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValString;
import stroom.query.language.functions.ValuesConsumer;
import stroom.query.language.functions.ref.ErrorConsumer;
import stroom.search.elastic.ElasticWireMock;
import stroom.search.elastic.search.ElasticSearchTaskHandler.RerankTarget;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.task.api.TaskContext;
import stroom.util.concurrent.UncheckedInterruptedException;
import stroom.util.shared.Severity;
import stroom.util.time.StroomDuration;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.search.Highlight;
import co.elastic.clients.elasticsearch.core.search.HighlightField;
import co.elastic.clients.util.NamedValue;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.http.RequestMethod;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/// Tests [ElasticSearchTaskHandler#searchSlice] using the real Elasticsearch Java client against a WireMock
/// server standing in for an Elasticsearch cluster, so that the scroll request flow is exercised over HTTP.
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TestElasticSearchTaskHandlerWireMock {

    private static final String INDEX_NAME = "test-index";
    private static final String SEARCH_PATH = "/" + INDEX_NAME + "/_search";
    private static final String SCROLL_PATH = "/_search/scroll";
    private static final String SCROLL_ID = "scroll-id-1";
    private static final String SCROLL_SCENARIO = "scroll";
    private static final JsonMapper JSON_MAPPER = JsonMapper.builder().build();

    @RegisterExtension
    static final WireMockExtension ELASTIC = ElasticWireMock.createExtension();

    @Mock
    private TaskContext taskContext;
    @Mock
    private Coprocessors coprocessors;
    @Mock
    private ResultStore resultStore;
    @Mock
    private ValuesConsumer valuesConsumer;
    @Mock
    private ErrorConsumer errorConsumer;

    private ElasticsearchClient client;
    private FieldIndex fieldIndex;
    private boolean highlight;

    @BeforeEach
    void setUp() {
        highlight = false;
        fieldIndex = new FieldIndex();
        fieldIndex.create("host");
        fieldIndex.create("user.name");
        fieldIndex.create("count");
        when(coprocessors.getFieldIndex()).thenReturn(fieldIndex);
        when(taskContext.isTerminated()).thenReturn(false);

        client = ElasticWireMock.createClient(ELASTIC);

        ELASTIC.stubFor(WireMock.delete(WireMock.urlPathEqualTo(SCROLL_PATH))
                .willReturn(ElasticWireMock.elasticResponse(200, """
                        {"succeeded": true, "num_freed": 1}""")));
    }

    @AfterEach
    void tearDown() throws IOException {
        if (client != null) {
            client.close();
        }
    }

    @Test
    void testSearchRequest_singleSlice() throws IOException {
        stubSearch(ElasticWireMock.elasticResponse(200, searchResponse("")));

        searchSlice(index(1, 250), 0);

        final JsonNode body = singleRequestBody(RequestMethod.POST, SEARCH_PATH);
        assertThat(body.get("_source").asBoolean())
                .isFalse();
        assertThat(body.get("size").asInt())
                .isEqualTo(250);
        assertThat(body.has("slice"))
                .as("No slice should be requested for a single slice search")
                .isFalse();
        assertThat(body.has("highlight"))
                .isFalse();
        assertThat(requestedFields(body))
                .containsExactlyInAnyOrder("host", "user.name", "count");
        assertThat(body.at("/query/match_all").isObject())
                .isTrue();
        assertThat(singleRequest(RequestMethod.POST, SEARCH_PATH).queryParameter("scroll").firstValue())
                .isEqualTo("60s");
        verify(errorConsumer, never()).add(any(Throwable.class));
    }

    @Test
    void testSearchRequest_multipleSlices() throws IOException {
        stubSearch(ElasticWireMock.elasticResponse(200, searchResponse("")));

        searchSlice(index(3, 100), 1);

        final JsonNode body = singleRequestBody(RequestMethod.POST, SEARCH_PATH);
        assertThat(body.at("/slice/id").asText())
                .isEqualTo("1");
        assertThat(body.at("/slice/max").asInt())
                .isEqualTo(3);
        assertThat(body.get("size").asInt())
                .isEqualTo(100);
    }

    @Test
    void testSearchRequest_highlight() throws IOException {
        highlight = true;
        stubSearch(ElasticWireMock.elasticResponse(200, searchResponse("""
                {"_index": "test-index", "_id": "1", "fields": {"host": ["web01"]},
                 "highlight": {"host": ["<em>web01</em>"]}}""")));
        stubScrollPages(searchResponse(""));

        searchSlice(index(1, 10), 0);

        final JsonNode body = singleRequestBody(RequestMethod.POST, SEARCH_PATH);
        assertThat(body.get("highlight").toString())
                .contains("\"host\"");
        verify(resultStore).addHighlights(Set.of("<em>web01</em>"));
    }

    @Test
    void testScrollsUntilEmptyPage() throws IOException {
        stubSearch(ElasticWireMock.elasticResponse(200, searchResponse("""
                {"_index": "test-index", "_id": "1",
                 "fields": {"host": ["web01"], "user": [{"name": ["Alice"]}], "count": [1]}},
                {"_index": "test-index", "_id": "2",
                 "fields": {"host": ["web02"], "count": [2]}}""")));
        stubScrollPages(
                searchResponse("""
                        {"_index": "test-index", "_id": "3",
                         "fields": {"user": [{"name": ["Bob"]}, {"name": ["Carol"]}], "count": [3]}}"""),
                searchResponse("""
                        {"_index": "test-index", "_id": "4", "fields": {"host": ["web04"]}}"""),
                searchResponse(""));

        final AtomicLong hitCount = searchSlice(index(1, 2), 0);

        assertThat(captureRows(4))
                .containsExactly(
                        new Val[]{ValString.create("web01"), ValString.create("Alice"), ValLong.create(1)},
                        new Val[]{ValString.create("web02"), null, ValLong.create(2)},
                        new Val[]{null, ValString.create("Bob, Carol"), ValLong.create(3)},
                        new Val[]{ValString.create("web04"), null, null});
        assertThat(hitCount)
                .hasValue(4);

        final List<LoggedRequest> scrollRequests = requests(RequestMethod.POST, SCROLL_PATH);
        assertThat(scrollRequests)
                .hasSize(3);
        for (final LoggedRequest scrollRequest : scrollRequests) {
            final JsonNode body = JSON_MAPPER.readTree(scrollRequest.getBodyAsString());
            assertThat(body.get("scroll_id").asText())
                    .isEqualTo(SCROLL_ID);
            assertThat(body.get("scroll").asText())
                    .isEqualTo("60s");
        }
        assertScrollCleared();
        verify(errorConsumer, never()).add(any(Throwable.class));
    }

    @Test
    void testFailedShardsAreAnErrorOnceEachWithTheOtherShardsHitsKept() {
        // One index's shard fails a nested query (the path is an object there); the other index's shards answer.
        final String failedShards = """
                {"total": 3, "successful": 2, "skipped": 0, "failed": 1, "failures": [
                  {"shard": 0, "index": "logs-b", "node": "n1", "reason": {"type": "query_shard_exception",
                   "reason": "[nested] failed to find nested object under path [user.roles]", "index": "logs-b"}}]}""";
        stubSearch(ElasticWireMock.elasticResponse(200, searchResponse("""
                {"_index": "logs-a", "_id": "1", "fields": {"host": ["web01"]}}""", failedShards)));
        // A later page saying the same failure again is not said twice.
        stubScrollPages(searchResponse("""
                {"_index": "logs-a", "_id": "2", "fields": {"host": ["web02"]}}""", failedShards), searchResponse(""));

        final AtomicLong hitCount = searchSlice(index(1, 10), 0);

        assertThat(hitCount)
                .hasValue(2);
        final ArgumentCaptor<Supplier<String>> captor = ArgumentCaptor.captor();
        verify(errorConsumer, times(1)).add(eq(Severity.ERROR), captor.capture());
        assertThat(captor.getValue().get())
                .isEqualTo("Elasticsearch couldn't search 1 of 3 shards, so the results leave out their documents: "
                           + "index 'logs-b': [nested] failed to find nested object under path [user.roles]");
        verify(errorConsumer, never()).add(any(Throwable.class));
        assertScrollCleared();
    }

    @Test
    void testShardFailureOnAScrollPageIsAnError() {
        stubSearch(ElasticWireMock.elasticResponse(200, searchResponse("""
                {"_index": "logs-a", "_id": "1", "fields": {"host": ["web01"]}}""")));
        stubScrollPages(searchResponse("""
                {"_index": "logs-a", "_id": "2", "fields": {"host": ["web02"]}}""", """
                {"total": 2, "successful": 1, "skipped": 0, "failed": 1, "failures": [
                  {"shard": 1, "index": "logs-a", "node": "n1",
                   "reason": {"type": "circuit_breaking_exception", "reason": "[parent] Data too large"}}]}"""),
                searchResponse(""));

        final AtomicLong hitCount = searchSlice(index(1, 10), 0);

        assertThat(hitCount)
                .hasValue(2);
        final ArgumentCaptor<Supplier<String>> captor = ArgumentCaptor.captor();
        verify(errorConsumer, times(1)).add(eq(Severity.ERROR), captor.capture());
        assertThat(captor.getValue().get())
                .isEqualTo("Elasticsearch couldn't search 1 of 2 shards, so the results leave out their documents: "
                           + "index 'logs-a': [parent] Data too large");
    }

    @Test
    void testNoErrorWhenNoShardFailed() {
        stubSearch(ElasticWireMock.elasticResponse(200, searchResponse("""
                {"_index": "test-index", "_id": "1", "fields": {"host": ["web01"]}}""")));
        stubScrollPages(searchResponse(""));

        searchSlice(index(1, 10), 0);

        verify(errorConsumer, never()).add(eq(Severity.ERROR), any());
    }

    @Test
    void testEmptyInitialPage() {
        stubSearch(ElasticWireMock.elasticResponse(200, searchResponse("")));

        final AtomicLong hitCount = searchSlice(index(1, 10), 0);

        verify(valuesConsumer, never()).accept(any());
        assertThat(hitCount)
                .hasValue(0);
        assertThat(requests(RequestMethod.POST, SCROLL_PATH))
                .isEmpty();
        assertScrollCleared();
    }

    @Test
    void testSearchErrorResponse_badRequest() {
        stubSearch(ElasticWireMock.elasticResponse(400, """
                {
                  "error": {
                    "root_cause": [{"type": "query_shard_exception", "reason": "bad query"}],
                    "type": "search_phase_execution_exception",
                    "reason": "all shards failed"
                  },
                  "status": 400
                }"""));

        searchSlice(index(1, 10), 0);

        final Throwable error = captureError();
        assertThat(error)
                .hasMessageContaining("search_phase_execution_exception");
        verify(valuesConsumer, never()).accept(any());
        assertThat(requests(RequestMethod.POST, SCROLL_PATH))
                .isEmpty();
    }

    @Test
    void testSearchErrorResponse_serverError() {
        // A non-Elasticsearch error body, e.g. from a proxy in front of the cluster
        stubSearch(WireMock.aResponse()
                .withStatus(500)
                .withHeader("Content-Type", "text/plain")
                .withBody("Internal Server Error"));

        searchSlice(index(1, 10), 0);

        assertThat(captureError())
                .isNotNull();
        verify(valuesConsumer, never()).accept(any());
    }

    @Test
    void testScrollErrorResponse() {
        stubSearch(ElasticWireMock.elasticResponse(200, searchResponse("""
                {"_index": "test-index", "_id": "1", "fields": {"host": ["web01"]}}""")));
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(SCROLL_PATH))
                .willReturn(ElasticWireMock.elasticResponse(500, """
                        {"error": {"type": "search_context_missing_exception", "reason": "No search context"},
                         "status": 500}""")));

        searchSlice(index(1, 10), 0);

        // The first page is still delivered before the scroll fails
        assertThat(captureRows(1))
                .hasSize(1);
        assertThat(captureError())
                .hasMessageContaining("search_context_missing_exception");
    }

    @Test
    void testScrollErrorResponse_scrollCleared() {
        stubSearch(ElasticWireMock.elasticResponse(200, searchResponse("""
                {"_index": "test-index", "_id": "1", "fields": {"host": ["web01"]}}""")));
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(SCROLL_PATH))
                .willReturn(ElasticWireMock.elasticResponse(500, """
                        {"error": {"type": "exception", "reason": "failed"}, "status": 500}""")));

        searchSlice(index(1, 10), 0);

        assertScrollCleared();
    }

    @Test
    void testInterrupted_scrollClearedAndRethrown() {
        final UncheckedInterruptedException exception = new UncheckedInterruptedException(
                new InterruptedException("interrupted"));
        doThrow(exception).when(valuesConsumer).accept(any());
        stubSearch(ElasticWireMock.elasticResponse(200, searchResponse("""
                {"_index": "test-index", "_id": "1", "fields": {"host": ["web01"]}}""")));
        stubScrollPages(searchResponse(""));

        assertThatThrownBy(() -> searchSlice(index(1, 10), 0))
                .isSameAs(exception);

        assertThat(requests(RequestMethod.POST, SCROLL_PATH))
                .isEmpty();
        assertScrollCleared();
        verify(errorConsumer, never()).add(any(Throwable.class));
    }

    @Test
    void testClearScrollFailure_notReportedAsSearchError() {
        ELASTIC.stubFor(WireMock.delete(WireMock.urlPathEqualTo(SCROLL_PATH))
                .willReturn(ElasticWireMock.elasticResponse(500, """
                        {"error": {"type": "exception", "reason": "clear failed"}, "status": 500}""")));
        stubSearch(ElasticWireMock.elasticResponse(200, searchResponse("""
                {"_index": "test-index", "_id": "1", "fields": {"host": ["web01"]}}""")));
        stubScrollPages(searchResponse(""));

        final AtomicLong hitCount = searchSlice(index(1, 10), 0);

        assertThat(captureRows(1))
                .containsExactly(new Val[]{ValString.create("web01"), null, null});
        assertThat(hitCount)
                .hasValue(1);
        assertScrollCleared();
        verify(errorConsumer, never()).add(any(Throwable.class));
    }

    @Test
    void testClearScrollFailure_doesNotMaskScrollError() {
        ELASTIC.stubFor(WireMock.delete(WireMock.urlPathEqualTo(SCROLL_PATH))
                .willReturn(ElasticWireMock.elasticResponse(500, """
                        {"error": {"type": "exception", "reason": "clear failed"}, "status": 500}""")));
        stubSearch(ElasticWireMock.elasticResponse(200, searchResponse("""
                {"_index": "test-index", "_id": "1", "fields": {"host": ["web01"]}}""")));
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(SCROLL_PATH))
                .willReturn(ElasticWireMock.elasticResponse(500, """
                        {"error": {"type": "search_context_missing_exception", "reason": "No search context"},
                         "status": 500}""")));

        searchSlice(index(1, 10), 0);

        // Only the original scroll failure is reported
        assertThat(captureError())
                .hasMessageContaining("search_context_missing_exception");
        assertScrollCleared();
    }

    @Test
    void testTerminatedBeforeFirstPage() {
        when(taskContext.isTerminated()).thenReturn(true);
        stubSearch(ElasticWireMock.elasticResponse(200, searchResponse("""
                {"_index": "test-index", "_id": "1", "fields": {"host": ["web01"]}}""")));
        stubScrollPages(searchResponse(""));

        final AtomicLong hitCount = searchSlice(index(1, 10), 0);

        verify(valuesConsumer, never()).accept(any());
        assertThat(hitCount)
                .hasValue(0);
        assertThat(requests(RequestMethod.POST, SCROLL_PATH))
                .isEmpty();
        assertScrollCleared();
    }

    @Test
    void testTerminatedAfterFirstPage() {
        when(taskContext.isTerminated()).thenReturn(false, true);
        stubSearch(ElasticWireMock.elasticResponse(200, searchResponse("""
                {"_index": "test-index", "_id": "1", "fields": {"host": ["web01"]}}""")));
        stubScrollPages(
                searchResponse("""
                        {"_index": "test-index", "_id": "2", "fields": {"host": ["web02"]}}"""),
                searchResponse("""
                        {"_index": "test-index", "_id": "3", "fields": {"host": ["web03"]}}"""),
                searchResponse(""));

        final AtomicLong hitCount = searchSlice(index(1, 10), 0);

        // The page fetched before termination was noticed is discarded, and no further pages are requested
        assertThat(captureRows(1))
                .containsExactly(new Val[]{ValString.create("web01"), null, null});
        assertThat(hitCount)
                .hasValue(1);
        assertThat(requests(RequestMethod.POST, SCROLL_PATH))
                .hasSize(1);
        assertScrollCleared();
    }

    @Test
    void testMissingRerankScoreField() {
        final OpenAIModelDoc rerankModel = OpenAIModelDoc.builder()
                .uuid("model-uuid")
                .name("model")
                .build();
        final ElasticQueryParams queryParams = queryParams();
        queryParams.addKnnFieldQuery("content.vector", "some text");
        final List<RerankTarget> rerankTargets = List.of(new RerankTarget(
                "content.vector", "content.text", "content.score", rerankModel, 0.8F, 1000));

        handler().searchSlice(index(1, 10), rerankTargets, Set.of(), queryParams, null, coprocessors, resultStore,
                valuesConsumer, errorConsumer, new AtomicLong(), client, 0, taskContext, new HashSet<>());

        assertThat(captureError())
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("content.score");
        assertThat(ELASTIC.getAllServeEvents())
                .as("No request should be made")
                .isEmpty();
    }

    private AtomicLong searchSlice(final ElasticIndexDoc index, final int slice) {
        final AtomicLong hitCount = new AtomicLong();
        final Highlight highlightBuilder = Highlight.of(h -> h
                .fields(NamedValue.of("host", HighlightField.of(f -> f))));
        handler().searchSlice(index, List.of(), Set.of(), queryParams(), highlightBuilder, coprocessors, resultStore,
                valuesConsumer, errorConsumer, hitCount, client, slice, taskContext, new HashSet<>());
        return hitCount;
    }

    private ElasticSearchTaskHandler handler() {
        final ElasticSearchConfig config = new ElasticSearchConfig(
                highlight, StroomDuration.ofMinutes(1), null, null, null, null);
        return new ElasticSearchTaskHandler(() -> config, null, null, null, null, null, null);
    }

    private static ElasticQueryParams queryParams() {
        final ElasticQueryParams queryParams = new ElasticQueryParams();
        queryParams.setQuery(Query.of(q -> q.matchAll(m -> m)));
        return queryParams;
    }

    private static ElasticIndexDoc index(final int searchSlices, final int searchScrollSize) {
        return ElasticIndexDoc.builder()
                .uuid("index-uuid")
                .name("test")
                .indexName(INDEX_NAME)
                .searchSlices(searchSlices)
                .searchScrollSize(searchScrollSize)
                .build();
    }

    private static void stubSearch(final ResponseDefinitionBuilder response) {
        ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(SEARCH_PATH))
                .withQueryParam("scroll", WireMock.matching(".+"))
                .willReturn(response));
    }

    /// Stubs successive responses to scroll requests. Once the pages run out, the last page is repeated.
    private static void stubScrollPages(final String... pages) {
        String state = Scenario.STARTED;
        for (int i = 0; i < pages.length; i++) {
            final boolean last = i == pages.length - 1;
            final String nextState = last
                    ? state
                    : "page" + (i + 2);
            ELASTIC.stubFor(WireMock.post(WireMock.urlPathEqualTo(SCROLL_PATH))
                    .inScenario(SCROLL_SCENARIO)
                    .whenScenarioStateIs(state)
                    .willSetStateTo(nextState)
                    .willReturn(ElasticWireMock.elasticResponse(200, pages[i])));
            state = nextState;
        }
    }

    private static String searchResponse(final String hits) {
        return searchResponse(hits, """
                {"total": 1, "successful": 1, "skipped": 0, "failed": 0}""");
    }

    private static String searchResponse(final String hits, final String shards) {
        return """
                {
                  "_scroll_id": "%s",
                  "took": 1,
                  "timed_out": false,
                  "_shards": %s,
                  "hits": {
                    "total": {"value": 0, "relation": "eq"},
                    "max_score": 1.0,
                    "hits": [%s]
                  }
                }""".formatted(SCROLL_ID, shards, hits);
    }

    private static List<LoggedRequest> requests(final RequestMethod method, final String path) {
        final List<LoggedRequest> requests = new ArrayList<>();
        for (final ServeEvent serveEvent : ELASTIC.getAllServeEvents()) {
            final LoggedRequest request = serveEvent.getRequest();
            if (method.equals(request.getMethod()) && request.getUrl().split("\\?")[0].equals(path)) {
                requests.add(request);
            }
        }
        return requests;
    }

    private static LoggedRequest singleRequest(final RequestMethod method, final String path) {
        final List<LoggedRequest> requests = requests(method, path);
        assertThat(requests)
                .hasSize(1);
        return requests.getFirst();
    }

    private static JsonNode singleRequestBody(final RequestMethod method, final String path) throws IOException {
        return JSON_MAPPER.readTree(singleRequest(method, path).getBodyAsString());
    }

    private static List<String> requestedFields(final JsonNode body) {
        final List<String> fields = new ArrayList<>();
        for (final JsonNode field : body.get("fields")) {
            fields.add(field.get("field").asText());
        }
        return fields;
    }

    private static void assertScrollCleared() {
        final LoggedRequest request = singleRequest(RequestMethod.DELETE, SCROLL_PATH);
        assertThat(request.getBodyAsString())
                .contains(SCROLL_ID);
    }

    private List<Val[]> captureRows(final int expectedCount) {
        final ArgumentCaptor<Val[]> captor = ArgumentCaptor.forClass(Val[].class);
        verify(valuesConsumer, times(expectedCount)).accept(captor.capture());
        return captor.getAllValues();
    }

    private Throwable captureError() {
        final ArgumentCaptor<Throwable> captor = ArgumentCaptor.forClass(Throwable.class);
        verify(errorConsumer).add(captor.capture());
        return captor.getValue();
    }
}
