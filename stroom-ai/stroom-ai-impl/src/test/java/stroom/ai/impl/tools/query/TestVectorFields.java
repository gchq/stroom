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

package stroom.ai.impl.tools.query;

import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.docref.DocRef;
import stroom.index.shared.IndexFieldImpl;
import stroom.index.shared.IndexResource;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.api.datasource.DenseVectorFieldConfig.VectorSimilarityFunctionType;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.search.elastic.shared.ElasticDenseVectorSettings;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.search.elastic.shared.ElasticIndexField;
import stroom.search.elastic.shared.ElasticIndexFieldSettings;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

/// An index's dense vector fields, as the search tools describe and check them (asked for by the user: a site's
/// hand-edited indexing pipelines write embeddings, and a condition on such a field is Stroom's semantic search).
class TestVectorFields {

    private static final DocRef ELASTIC = new DocRef(ElasticIndexDoc.TYPE, "e", "web");
    private static final DocRef LUCENE = new DocRef("Index", "l", "events");
    private static final DocRef MODEL = new DocRef("OpenAIModel", "m", "Embed");

    private final IndexResource indexResource = Mockito.mock(IndexResource.class);
    private final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
    private final VectorFields vectorFields = new VectorFields(() -> indexResource, documentAccess);

    @Test
    void anElasticVectorFieldIsDescribedWithItsDimsSimilarityModelAndNeighbours() {
        final ElasticIndexDoc doc = ElasticIndexDoc.builder().uuid("e").name("web")
                .fields(List.of(
                        ElasticIndexField.builder().fldName("message").fldType(FieldType.DENSE_VECTOR)
                                .nativeType("dense_vector")
                                .mappingParameters(Map.of("dims", "3", "similarity", "cosine")).build(),
                        ElasticIndexField.builder().fldName("unset").fldType(FieldType.DENSE_VECTOR)
                                .nativeType("dense_vector").build(),
                        ElasticIndexField.builder().fldName("user").fldType(FieldType.KEYWORD)
                                .nativeType("keyword").build()))
                .fieldSettings(List.of(ElasticIndexFieldSettings.builder("message")
                        .denseVector(new ElasticDenseVectorSettings(config(MODEL, 5, null), null, null))
                        .build()))
                .build();
        Mockito.when(documentAccess.read(eq(ELASTIC), eq(ElasticIndexDoc.class))).thenReturn(Optional.of(doc));

        final Map<String, VectorFields.VectorField> vectors = vectorFields.of(ELASTIC);

        assertThat(vectors).containsOnlyKeys("message", "unset");
        assertThat(vectors.get("message")).isEqualTo(new VectorFields.VectorField("message", 3, "cosine", "Embed", 5,
                null));
        assertThat(vectors.get("message").describe()).isEqualTo("dense vector (3 dims, cosine, embedding model "
                + "'Embed', 5 nearest neighbours): message = \"text\" is a semantic search, not a filter: it finds "
                + "the 5 documents nearest the text by the model's embeddings, in no order of similarity (Stroom "
                + "gives no similarity score)");
        assertThat(vectors.get("unset").searchable()).isFalse();
        assertThat(vectors.get("unset").describe()).isEqualTo("dense vector (no embedding model set, so it can't "
                                                              + "be searched)");
    }

    @Test
    void aLuceneVectorFieldIsDescribedWithItsSimilarityAndRerankScoreField() {
        Mockito.when(indexResource.findFields(any())).thenReturn(new ResultPage<>(List.of(
                IndexFieldImpl.builder().fldName("Dense").fldType(FieldType.DENSE_VECTOR)
                        .denseVectorFieldConfig(config(MODEL, 2, new DocRef("OpenAIModel", "r", "Rerank")))
                        .build(),
                IndexFieldImpl.builder().fldName("Text").fldType(FieldType.TEXT).build())));

        final Map<String, VectorFields.VectorField> vectors = vectorFields.of(LUCENE);

        assertThat(vectors).containsOnlyKeys("Dense");
        assertThat(vectors.get("Dense").describe()).isEqualTo("dense vector (cosine, embedding model 'Embed', 2 "
                + "nearest neighbours): Dense = \"text\" is a semantic search, not a filter: it finds the 2 "
                + "documents nearest the text by the model's embeddings, in no order of similarity (each hit's "
                + "rerank score is in Dense__rerank_score: sort by it to rank them)");
        // Not an index: none read.
        assertThat(vectorFields.of(new DocRef("View", "v", "v"))).isEmpty();
    }

    @Test
    void aFieldWithARerankModelIsRankedWhereStroomFillsItsScore() {
        final DocRef rerank = new DocRef("OpenAIModel", "r", "Rerank");
        final ElasticIndexDoc doc = ElasticIndexDoc.builder().uuid("e").name("web")
                .fields(List.of(ElasticIndexField.builder().fldName("message").fldType(FieldType.DENSE_VECTOR)
                        .nativeType("dense_vector").build()))
                .fieldSettings(List.of(ElasticIndexFieldSettings.builder("message")
                        .denseVector(new ElasticDenseVectorSettings(config(MODEL, 5, rerank), "title",
                                "message_score"))
                        .build()))
                .build();
        Mockito.when(documentAccess.read(eq(ELASTIC), eq(ElasticIndexDoc.class))).thenReturn(Optional.of(doc));

        // Elasticsearch: Stroom writes the score to the score field.
        assertThat(vectorFields.of(ELASTIC).get("message").rerankSelect()).containsExactly("message_score");
        assertThat(vectorFields.of(ELASTIC).get("message").describe(true)).endsWith("documents nearest the text "
                + "by the model's embeddings, ordered by the rerank score (message_score), highest first");

        // Lucene: only with the value field (the text the model scores) in the index too.
        final IndexFieldImpl dense = IndexFieldImpl.builder().fldName("Dense").fldType(FieldType.DENSE_VECTOR)
                .denseVectorFieldConfig(config(MODEL, 2, rerank))
                .build();
        Mockito.when(indexResource.findFields(any())).thenReturn(new ResultPage<>(List.of(dense)));
        assertThat(vectorFields.of(LUCENE).get("Dense").ranked()).isFalse();
        Mockito.when(indexResource.findFields(any())).thenReturn(new ResultPage<>(List.of(dense,
                IndexFieldImpl.builder().fldName("Dense__rerank_value").fldType(FieldType.TEXT).build())));
        assertThat(vectorFields.of(LUCENE).get("Dense").rerankSelect()).containsExactly("Dense__rerank_score",
                "Dense__rerank_value");
    }

    @Test
    void aVectorFieldIsSearchedOnlyByEqualsWithTextAndAnEmbeddingModel() {
        final Map<String, VectorFields.VectorField> vectors = Map.of(
                "message", new VectorFields.VectorField("message", 3, "cosine", "Embed", 5, null),
                "unset", new VectorFields.VectorField("unset", null, null, null, 0, null));

        assertThat(VectorFields.problems(List.of(search("message", Condition.EQUALS, "door left open"),
                search("user", Condition.CONTAINS, "x")), vectors)).isEmpty();
        assertThat(VectorFields.problems(List.of(search("message", Condition.CONTAINS, "door")), vectors))
                .containsExactly("message CONTAINS: a dense vector field is searched by meaning only, with EQUALS "
                                 + "and text (message = \"what to find\": the documents nearest it); no other "
                                 + "condition");
        assertThat(VectorFields.problems(List.of(search("message", Condition.EQUALS, "*")), vectors))
                .singleElement().asString().contains("not a wildcard (it is not a filter)");
        assertThat(VectorFields.problems(List.of(search("message", Condition.IS_NOT_NULL, null)), vectors))
                .singleElement().asString().startsWith("message IS_NOT_NULL: ");
        assertThat(VectorFields.problems(List.of(search("unset", Condition.EQUALS, "door")), vectors))
                .containsExactly("unset: a dense vector field with no embedding model set in its index's field "
                                 + "settings, so Stroom can't search it (the user can set one)");
    }

    @Test
    void aDataSourcesVectorFieldsAreNamedFromItsFieldList() {
        assertThat(VectorFields.names(List.of(QueryField.builder().fldName("message")
                .fldType(FieldType.DENSE_VECTOR).build(), QueryField.createKeyword("user"))))
                .containsExactly("message");
    }

    private static MisleadingSearches.Search search(final String field, final Condition condition, final String value) {
        return new MisleadingSearches.Search(field, condition, value);
    }

    private static DenseVectorFieldConfig config(final DocRef model, final int nearest, final DocRef rerank) {
        return new DenseVectorFieldConfig(model, VectorSimilarityFunctionType.COSINE, null, null, nearest, rerank,
                null, null, null);
    }
}
