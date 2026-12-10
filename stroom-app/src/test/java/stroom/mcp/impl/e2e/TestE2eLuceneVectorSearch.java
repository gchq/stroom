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
import stroom.docref.DocRef;
import stroom.index.impl.IndexFieldService;
import stroom.index.shared.IndexFieldImpl;
import stroom.index.shared.LuceneIndexDoc;
import stroom.mcp.impl.McpTestClient;
import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.api.datasource.DenseVectorFieldConfig.VectorSimilarityFunctionType;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.IndexField;

import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/// A dense vector field of a Lucene index, written by a hand-edited indexing XSLT and searched through the REAL tools
/// over `/mcp` on a real Stroom (asked for by the user: the tools don't build vector fields, but describe and search
/// them). On Lucene the pipeline writes text, and Stroom embeds it as it indexes, with the field's embedding model:
/// here [FakeEmbeddingServer], giving each user's name a fixed vector, so the nearest document is known. A StroomQL
/// condition on the field reaches Stroom's own kNN search.
@SuppressWarnings("unchecked")
class TestE2eLuceneVectorSearch extends AbstractE2eTest {

    private static final Pattern RESULTS_PATH = Pattern.compile("The results are in (\\S+\\.md)\\.");
    private static final Pattern USER_DATA = Pattern.compile("<data name=\"UserId\"[^>]*/>");

    @Inject
    private OpenAIModelStore modelStore;
    @Inject
    private IndexFieldService indexFieldService;

    private FakeEmbeddingServer embeddings;

    @BeforeEach
    void startEmbeddings() throws IOException {
        // Each user's own direction; any other text none of theirs.
        embeddings = FakeEmbeddingServer.start(text -> {
            final String lower = text.toLowerCase();
            if (lower.contains("alice")) {
                return List.of(1.0, 0.0, 0.0);
            } else if (lower.contains("bob")) {
                return List.of(0.0, 1.0, 0.0);
            } else if (lower.contains("carol")) {
                return List.of(0.0, 0.0, 1.0);
            }
            return List.of(0.5, 0.5, 0.5);
        });
    }

    @AfterEach
    void stopEmbeddings() {
        if (embeddings != null) {
            embeddings.close();
        }
    }

    @Test
    void aHandWrittenVectorFieldOfALuceneIndexIsSearchedByItsModel() {
        final Onboarded csv = onboard(CSV_CASE);
        final Map<String, Object> waited = client.json("wait_for_processing", Map.of(
                "pipeline_uuid", csv.pipelineUuid(), "stream_ids", List.of(csv.raw()), "timeout_seconds", 10));
        final List<Long> events = ((List<Number>) ((List<Map<String, Object>>) waited.get("streams")).getFirst()
                .get("events")).stream().map(Number::longValue).toList();
        client.answeringWith(McpTestClient::agree);
        client.json("get_field_conventions", Map.of("name", "stroom-flat"));
        final Map<String, Object> template = templates("indexing").stream()
                .filter(candidate -> "lucene".equals(candidate.get("backend")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No Lucene indexing template"));
        final String indexName = "E2E-CSV-VEC-INDEX-V1";
        final Map<String, Object> plan = map(client.json("draft_index_mapping", Map.of("backend", "lucene",
                "index_name", indexName, "convention", "stroom-flat", "events_stream_ids", events)), "plan");
        final Map<String, Object> index = agreed("create_index_doc", Map.of("build", csv.build(), "backend",
                "lucene", "name", indexName, "time_field", plan.get("time_field")));
        final String xsltUuid = uuidOf(client.json("save_xslt", Map.of("build", csv.build(),
                "name", indexName + "-XSLT", "index_plan", plan)));

        // The site's hand edits: a dense vector field on the index, with the embedding model, and the indexing XSLT
        // writing the user's name to it as text.
        final DocRef model = asUser(admin, () -> {
            final DocRef ref = modelStore.createDocument("E2E Lucene embeddings");
            modelStore.writeDocument(modelStore.readDocument(ref).copy()
                    .baseUrl(embeddings.baseUrl())
                    .apiKey("key")
                    .modelId("fake-embeddings")
                    .build());
            return ref;
        });
        final DocRef indexRef = new DocRef(LuceneIndexDoc.TYPE, uuidOf(index), indexName);
        asUser(admin, () -> indexFieldService.addFields(indexRef, List.<IndexField>of(IndexFieldImpl.builder()
                .fldName("Semantic")
                .fldType(FieldType.DENSE_VECTOR)
                .indexed(true)
                .stored(false)
                .denseVectorFieldConfig(new DenseVectorFieldConfig(model, VectorSimilarityFunctionType.COSINE, 100,
                        0, 1, null, null, null, null))
                .build())));
        editXslt(xsltUuid, doc -> {
            final Matcher user = USER_DATA.matcher(doc.getData());
            assertThat(user.find()).as("the indexing XSLT writes UserId: %s", doc.getData()).isTrue();
            final String data = doc.getData().substring(0, user.end())
                                + user.group().replace("name=\"UserId\"", "name=\"Semantic\"")
                                + doc.getData().substring(user.end());
            return doc.copy().data(data).build();
        });

        final String pipelineUuid = uuidOf(agreed("create_indexing_pipeline", Map.of("build", csv.build(),
                "name", indexName + " - Indexing", "template_uuid", template.get("uuid"), "xslt_uuid", xsltUuid,
                "index_uuid", uuidOf(index))));
        assertThat(client.json("step_sample", Map.of("pipeline_uuid", pipelineUuid, "stream_ids", events)))
                .containsEntry("verdict", "clean");
        agreed("create_processor_filter", Map.of("pipeline_uuid", pipelineUuid, "stream_ids", events,
                "source_pipeline_uuid", csv.pipelineUuid()));
        processAll();
        flushIndexShards();
        assertThat(client.json("wait_for_processing", Map.of("pipeline_uuid", pipelineUuid, "stream_ids", events,
                "expect_events", false, "timeout_seconds", 10))).containsEntry("gate", "pass");
        // Stroom embedded each document's text as it indexed it.
        assertThat(embeddings.texts()).contains("alice", "bob", "carol");

        final String described = replyText("describe_data_source", Map.of("data_source", uuidOf(index),
                "field", "Semantic"));
        dump("describe_data_source field=", described);
        assertThat(described).contains("Field: Semantic (DENSE_VECTOR)",
                "- dense vector (cosine, embedding model 'E2E Lucene embeddings', 1 nearest neighbours): Semantic = "
                + "\"text\" is a semantic search, not a filter");

        // The nearest document to the text, by the field's model: bob's.
        final String ran = McpTestClient.text(client.call("run_stroomql", args("query",
                "from \"" + indexName + "\"\nwhere Semantic = \"a user like bob\"\nselect UserId")));
        dump("run_stroomql", ran);
        assertThat(ran).contains("Semantic search: Semantic is a dense vector");
        assertThat(firstColumn(ran)).containsExactly("bob");
        // A condition Stroom's semantic search can't take is refused.
        assertThat(McpTestClient.text(client.call("run_stroomql", args("query",
                "from \"" + indexName + "\"\nwhere Semantic != \"bob\"\nselect UserId"))))
                .contains("Semantic NOT_EQUALS: a dense vector field is searched by meaning only");
    }

    // The first column of run_stroomql's results, in the order of its table.
    private List<String> firstColumn(final String ran) {
        final Matcher matcher = RESULTS_PATH.matcher(ran);
        assertThat(matcher.find()).as("run_stroomql wrote its results: %s", ran).isTrue();
        final String file = McpTestClient.text(client.call("read_file", args("path", matcher.group(1),
                "count", 100)));
        final List<String> values = new ArrayList<>();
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
            values.add(row.substring(1, row.lastIndexOf('|')).split("\\|")[0].strip());
        }
        return values;
    }
}
