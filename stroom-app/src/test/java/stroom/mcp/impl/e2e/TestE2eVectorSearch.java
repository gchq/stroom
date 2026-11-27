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

package stroom.mcp.impl.e2e;

import stroom.ai.api.OpenAIModelStore;
import stroom.credentials.impl.CredentialsService;
import stroom.credentials.shared.AccessTokenSecret;
import stroom.credentials.shared.Credential;
import stroom.credentials.shared.CredentialType;
import stroom.credentials.shared.PutCredentialRequest;
import stroom.data.shared.StreamTypeNames;
import stroom.docref.DocRef;
import stroom.explorer.shared.ExplorerNode;
import stroom.mcp.impl.McpTestClient;
import stroom.meta.api.MetaProperties;
import stroom.meta.api.MetaService;
import stroom.meta.shared.Status;
import stroom.openai.shared.OpenAIModelDoc;
import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.api.datasource.DenseVectorFieldConfig.VectorSimilarityFunctionType;
import stroom.search.elastic.ElasticIndexStore;
import stroom.search.elastic.ElasticTestNode;
import stroom.search.elastic.shared.ElasticDenseVectorSettings;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.search.elastic.shared.ElasticIndexFieldSettings;
import stroom.util.json.JsonUtil;

import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/// A dense vector field of an Elasticsearch index, searched through the REAL tools over `/mcp` on a real Stroom and
/// Elasticsearch (asked for by the user: a site's hand-edited indexing pipelines write embeddings, which the tools
/// don't build, but describe and search). The embedding model is [FakeEmbeddingServer], an OpenAI-compatible
/// embeddings endpoint giving each text a fixed vector, so the nearest documents are known: a StroomQL condition on
/// the field reaches Stroom's own kNN search, which finds the documents nearest the text (the field's 2 nearest), in no
/// order of similarity (seen: index order) and with no score. With a rerank model ([FakeRerankServer], a
/// Jina-compatible rerank endpoint) Stroom writes each hit's rerank score, and the tools sort the hits by it.
///
/// The node is [ElasticTestNode]'s (`STROOM_TEST_ELASTIC_URL`): skipped without one unless
/// `STROOM_TEST_ELASTIC_REQUIRED=true`. The index made there is removed after each test.
@SuppressWarnings("unchecked")
class TestE2eVectorSearch extends AbstractE2eTest {

    private static final String RERANK_KEY = "E2E rerank key";
    private static final Pattern RESULTS_PATH = Pattern.compile("The results are in (\\S+\\.md)\\.");
    // Each document: its title, and its vector (as the site's indexing XSLT would write it).
    private static final List<Map.Entry<String, List<Double>>> DOCUMENTS = List.of(
            Map.entry("Door forced", List.of(0.7, 0.3, 0.0)),
            Map.entry("Printer jam", List.of(0.0, 1.0, 0.0)),
            Map.entry("Door opened", List.of(1.0, 0.0, 0.0)),
            Map.entry("Login failed", List.of(0.0, 0.0, 1.0)),
            Map.entry("Printer offline", List.of(0.3, 0.7, 0.0)));

    @Inject
    private ElasticIndexStore elasticIndexStore;
    @Inject
    private OpenAIModelStore modelStore;
    @Inject
    private MetaService metaService;
    @Inject
    private CredentialsService credentialsService;

    private ElasticTestNode node;
    private String indexName;
    private FakeEmbeddingServer embeddings;
    private FakeRerankServer reranker;

    @BeforeEach
    void setUpNode() throws IOException {
        node = ElasticTestNode.getOrSkip();
        indexName = ElasticTestNode.createIndexName("vector-search");
        // A text's vector by the words in it: what the documents' vectors were made from.
        embeddings = FakeEmbeddingServer.start(text -> {
            final String lower = text.toLowerCase();
            if (lower.contains("door")) {
                return List.of(1.0, 0.0, 0.0);
            } else if (lower.contains("print")) {
                return List.of(0.0, 1.0, 0.0);
            }
            return List.of(0.0, 0.0, 1.0);
        });
    }

    @AfterEach
    void tearDown() {
        if (embeddings != null) {
            embeddings.close();
        }
        if (reranker != null) {
            reranker.close();
        }
        if (node != null && indexName != null) {
            node.deleteIndices(indexName);
        }
    }

    @Test
    void aConditionOnAVectorFieldFindsTheNearestDocumentsByTheFieldsModel() {
        final DocRef index = vectorIndex(null);

        // The field is described as Stroom searches it: by meaning, with its model.
        final String described = McpTestClient.text(client.call("describe_data_source", args("data_source",
                index.getUuid())));
        dump("describe_data_source", described);
        assertThat(described).contains("- message (DENSE_VECTOR)")
                .contains("dense vector (3 dims, cosine, embedding model 'E2E embeddings', 2 nearest neighbours): "
                          + "message = \"text\" is a semantic search, not a filter")
                .contains("- unset (DENSE_VECTOR)")
                .contains("no embedding model set, so it can't be searched");

        // run_stroomql: Stroom embeds the text with the field's model and finds the 2 nearest of the 5.
        final String ran = McpTestClient.text(client.call("run_stroomql", args("query",
                "from \"" + index.getName() + "\"\nwhere message = \"someone at the door\"\nselect title")));
        dump("run_stroomql", ran);
        assertThat(ran).contains("Semantic search: message is a dense vector");
        assertThat(titles(ran)).containsExactlyInAnyOrder("Door opened", "Door forced");
        assertThat(embeddings.texts()).contains("someone at the door");

        // search_events with index: the same search.
        final Map<String, Object> found = json("search_events", args("index", index.getUuid(), "where",
                List.of(Map.of("field", "message", "value", "the printer")), "fields", List.of("title")));
        dump("search_events", found);
        final List<Map<String, String>> hits = (List<Map<String, String>>) found.get("hits");
        assertThat(hits).extracting(hit -> hit.get("title")).containsExactlyInAnyOrder("Printer jam",
                "Printer offline");
        assertThat(hits).allSatisfy(hit -> assertThat(hit).doesNotContainKey("message"));
        assertThat(found.get("semantic_search")).asString().contains("message is a dense vector");

        // What Stroom can't run is refused, before any embedding is asked for.
        final int asked = embeddings.texts().size();
        assertThat(McpTestClient.text(client.call("run_stroomql", args("query",
                "from \"" + index.getName() + "\"\nwhere unset = \"door\"\nselect title"))))
                .contains("unset: a dense vector field with no embedding model set");
        assertThat(McpTestClient.text(client.call("esql_query", args("index", index.getUuid(), "pipeline",
                "| STATS n = COUNT(*)", "where", List.of(Map.of("field", "message", "value", "door"))))))
                .contains("message: a dense vector field, which esql_query can't search");
        assertThat(embeddings.texts()).hasSize(asked);
    }

    @Test
    void theHitsOfAFieldWithARerankModelAreByTheirRerankScoreHighestFirst() throws IOException {
        // The user, 2026-11-27: Stroom writes each hit's rerank score (of its title) to message_score, so the
        // tools sort by it. Index order would give Door forced and Printer jam first.
        reranker = FakeRerankServer.start(title -> switch (title) {
            case "Door opened", "Printer offline" -> 0.9;
            default -> 0.3;
        });
        final DocRef index = vectorIndex(reranker.baseUrl());

        final String ran = McpTestClient.text(client.call("run_stroomql", args("query",
                "from \"" + index.getName() + "\"\nwhere message = \"someone at the door\"\nselect title")));
        dump("run_stroomql rerank", ran);
        assertThat(titles(ran)).containsExactly("Door opened", "Door forced");
        assertThat(ran).contains("ordered by the rerank score (message_score), highest first")
                .contains("'sort by message_score desc' was added to the query")
                .doesNotContain("in no order of similarity");
        assertThat(reranker.documents()).contains("Door opened", "Door forced");

        // The query's own sort is kept.
        final String own = McpTestClient.text(client.call("run_stroomql", args("query",
                "from \"" + index.getName() + "\"\nwhere message = \"someone at the door\"\nsort by title\n"
                + "select title")));
        dump("run_stroomql own sort", own);
        assertThat(titles(own)).containsExactly("Door forced", "Door opened");
        assertThat(own).contains("The query's own sort was kept, so the rerank order wasn't applied");

        final Map<String, Object> found = json("search_events", args("index", index.getUuid(), "where",
                List.of(Map.of("field", "message", "value", "the printer")), "fields", List.of("title")));
        dump("search_events rerank", found);
        final List<Map<String, String>> hits = (List<Map<String, String>>) found.get("hits");
        assertThat(hits).extracting(hit -> hit.get("title")).containsExactly("Printer offline", "Printer jam");
        assertThat(found.get("order")).isEqualTo("The hits are ordered by the rerank score of message "
                                                 + "(message_score), highest first.");
    }

    // An index of a keyword field and two dense vector fields: message, whose embedding model is set (cosine, the
    // 2 nearest), and unset, whose isn't. With a rerank URL, message's hits are reranked by their title into
    // message_score.
    private DocRef vectorIndex(final String rerankUrl) {
        node.createIndex(indexName, """
                {"mappings": {"properties": {
                  "StreamId": {"type": "long"},
                  "EventId": {"type": "long"},
                  "EventTime": {"type": "date"},
                  "title": {"type": "keyword"},
                  "message": {"type": "dense_vector", "dims": 3, "similarity": "cosine"},
                  "unset": {"type": "dense_vector", "dims": 3, "similarity": "cosine"}}}}""");
        // Stroom shows only the hits of streams it holds.
        final long stream = asUser(admin, () -> metaService.create(MetaProperties.builder()
                .feedName("VECTOR-E2E-" + indexName.toUpperCase(Locale.ROOT))
                .typeName(StreamTypeNames.EVENTS)
                .createMs(Instant.now().toEpochMilli())
                .build(), Status.UNLOCKED).getId());
        final ArrayNode batch = JsonUtil.getMapper().createArrayNode();
        for (int i = 0; i < DOCUMENTS.size(); i++) {
            final ObjectNode document = batch.addObject();
            document.put("_id", "d" + i);
            document.put("StreamId", stream);
            document.put("EventId", i + 1);
            document.put("EventTime", "2026-11-2" + i + "T10:00:00.000Z");
            document.put("title", DOCUMENTS.get(i).getKey());
            final ArrayNode vector = document.putArray("message");
            DOCUMENTS.get(i).getValue().forEach(vector::add);
            final ArrayNode other = document.putArray("unset");
            DOCUMENTS.get(i).getValue().forEach(other::add);
        }
        node.bulkIndex(indexName, batch);
        final DocRef model = asUser(admin, () -> {
            final DocRef ref = modelStore.createDocument("E2E embeddings");
            final OpenAIModelDoc doc = modelStore.readDocument(ref).copy()
                    .baseUrl(embeddings.baseUrl())
                    .apiKey("key")
                    .modelId("fake-embeddings")
                    .build();
            modelStore.writeDocument(doc);
            return ref;
        });
        final DocRef cluster = liveElasticCluster(node, "E2E vector cluster " + indexName);
        final ExplorerNode created = create(ElasticIndexDoc.TYPE, "E2E vectors " + indexName, templateFolder());
        final DocRef rerankModel = rerankUrl == null
                ? null
                : asUser(admin, () -> {
                    // The rerank client needs a key: the credential's name is the model's.
                    credentialsService.storeCredentials(new PutCredentialRequest(new Credential(
                            UUID.randomUUID().toString(), RERANK_KEY, null, null, null, null,
                            CredentialType.ACCESS_TOKEN, null, null), new AccessTokenSecret("key")));
                    final DocRef ref = modelStore.createDocument("E2E rerank");
                    modelStore.writeDocument(modelStore.readDocument(ref).copy()
                            .baseUrl(rerankUrl)
                            .apiKey(RERANK_KEY)
                            .modelId("fake-rerank")
                            .build());
                    return ref;
                });
        // No score minimum, so every hit is kept whatever its score.
        final DenseVectorFieldConfig config = new DenseVectorFieldConfig(model, VectorSimilarityFunctionType.COSINE,
                null, null, 2, rerankModel, null, null, rerankModel == null
                ? null
                : 0F);
        asUser(admin, () -> elasticIndexStore.writeDocument(elasticIndexStore.readDocument(created.getDocRef())
                .copy()
                .clusterRef(cluster)
                .indexName(indexName)
                .timeField("EventTime")
                .fieldSettings(List.of(ElasticIndexFieldSettings.builder("message")
                        .denseVector(rerankModel == null
                                ? new ElasticDenseVectorSettings(config, null, null)
                                : new ElasticDenseVectorSettings(config, "title", "message_score"))
                        .build()))
                .build()));
        return created.getDocRef();
    }

    // The titles of run_stroomql's results, in the order of its table.
    private List<String> titles(final String ran) {
        final Matcher matcher = RESULTS_PATH.matcher(ran);
        assertThat(matcher.find()).as("run_stroomql wrote its results: %s", ran).isTrue();
        final String file = McpTestClient.text(client.call("read_file", args("path", matcher.group(1),
                "count", 100)));
        final List<String> titles = new ArrayList<>();
        boolean header = true;
        for (final String line : file.split("\n")) {
            final int tab = line.indexOf('\t');
            final String row = tab < 0
                    ? line
                    : line.substring(tab + 1);
            if (!row.startsWith("|") || row.startsWith("| ---") || row.startsWith("|---")) {
                continue;
            }
            if (header) {
                header = false;
                continue;
            }
            titles.add(row.substring(1, row.lastIndexOf('|')).split("\\|")[0].strip());
        }
        return titles;
    }
}
