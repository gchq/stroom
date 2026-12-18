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

package stroom.index.lucene;

import stroom.ai.api.AiService;
import stroom.docref.DocRef;
import stroom.index.impl.IndexShardSearchConfig;
import stroom.index.impl.IndexShardWriterCache;
import stroom.index.shared.IndexShard;
import stroom.index.shared.LuceneIndexField;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.QueryKey;
import stroom.query.api.datasource.AnalyzerType;
import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.IndexField;
import stroom.query.common.v2.ErrorConsumerImpl;
import stroom.query.common.v2.MockIndexFieldCache;
import stroom.query.language.functions.Val;
import stroom.task.api.ExecutorProvider;
import stroom.task.api.SimpleTaskContext;
import stroom.task.api.SimpleTaskContextFactory;
import stroom.util.io.PathCreator;
import stroom.util.shared.ErrorMessage;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field.Store;
import org.apache.lucene.document.KnnFloatVectorField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.Term;
import org.apache.lucene.index.VectorSimilarityFunction;
import org.apache.lucene.search.BooleanClause.Occur;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.BoostQuery;
import org.apache.lucene.search.ConstantScoreQuery;
import org.apache.lucene.search.KnnFloatVectorQuery;
import org.apache.lucene.search.MatchAllDocsQuery;
import org.apache.lucene.search.SearcherManager;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.LongAdder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

class TestLuceneShardSearcher {

    private static final String ID_FIELD = "id";
    private static final String VECTOR_FIELD = "vec";
    // Each row's feed is the first letter of its id.
    private static final String FEED_FIELD = "feed";
    private static final int NEAREST_NEIGHBOUR_COUNT = 2;

    private static final Map<String, float[]> QUERY_VECTORS = Map.of(
            "a", new float[]{1F, 0F},
            "b", new float[]{0F, 1F});

    // The rows nearest "a" are in feed "y"; feed "x" has rows further away.
    private static final Map<String, float[]> FEED_ROWS = Map.of(
            "y1", new float[]{1F, 0F},
            "y2", new float[]{0.99F, 0.1F},
            "x1", new float[]{0.9F, 0.4F},
            "x2", new float[]{0.4F, 0.9F},
            "x3", new float[]{0F, 1F});

    // An empty vector means the row has none.
    private static final Map<String, float[]> ROWS_WITH_AND_WITHOUT_VECTORS = Map.of(
            "x1", new float[]{1F, 0F},
            "x2", new float[]{},
            "y1", new float[]{0F, 1F},
            "y2", new float[]{});

    private ExecutorService executorService;

    @BeforeEach
    void beforeEach() {
        executorService = Executors.newCachedThreadPool();
    }

    @AfterEach
    void afterEach() {
        executorService.shutdownNow();
    }

    @Test
    void testHasKnnQuery() {
        final KnnFloatVectorQuery knnA = new KnnFloatVectorQuery(VECTOR_FIELD, new float[]{1F, 0F}, 2);
        final KnnFloatVectorQuery knnB = new KnnFloatVectorQuery(VECTOR_FIELD, new float[]{0F, 1F}, 2);
        final BooleanQuery orOfTwo = new BooleanQuery.Builder()
                .add(knnA, Occur.SHOULD)
                .add(knnB, Occur.SHOULD)
                .build();

        assertThat(LuceneShardSearcher.hasKnnQuery(new TermQuery(new Term(ID_FIELD, "a1"))))
                .isFalse();
        assertThat(LuceneShardSearcher.hasKnnQuery(knnA))
                .isTrue();
        // Used to throw, as more than one kNN query was refused.
        assertThat(LuceneShardSearcher.hasKnnQuery(orOfTwo))
                .isTrue();
        assertThat(LuceneShardSearcher.hasKnnQuery(new MatchAllDocsQuery()))
                .isFalse();
        // Wrapped.
        assertThat(LuceneShardSearcher.hasKnnQuery(new ConstantScoreQuery(knnA)))
                .isTrue();
        assertThat(LuceneShardSearcher.hasKnnQuery(new BoostQuery(knnA, 2F)))
                .isTrue();
        // Negated, so no hit is scored by it.
        final BooleanQuery negated = new BooleanQuery.Builder()
                .add(new MatchAllDocsQuery(), Occur.MUST)
                .add(knnA, Occur.MUST_NOT)
                .build();
        assertThat(LuceneShardSearcher.hasKnnQuery(negated))
                .isFalse();
    }

    @Test
    void testOrOfTwoVectorTerms() throws IOException {
        // Rows near "a" and rows near "b".
        final Map<String, float[]> rows = Map.of(
                "a1", new float[]{1F, 0F},
                "a2", new float[]{0.99F, 0.1F},
                "a3", new float[]{0.9F, 0.4F},
                "b1", new float[]{0F, 1F},
                "b2", new float[]{0.1F, 0.99F},
                "b3", new float[]{0.4F, 0.9F});

        final ExpressionOperator expression = ExpressionOperator.builder()
                .op(Op.OR)
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "b")
                .build();

        final ErrorConsumerImpl errorConsumer = new ErrorConsumerImpl();
        final List<String> ids = search(rows, expression, errorConsumer);

        // The nearest 2 to each.
        assertThat(errorConsumer.getErrorMessages())
                .isEmpty();
        assertThat(ids)
                .containsExactlyInAnyOrder("a1", "a2", "b1", "b2");
    }

    @Test
    void testAndFindsNearestAmongRowsThatMeetOtherConditions() throws IOException {
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .build();

        final ErrorConsumerImpl errorConsumer = new ErrorConsumerImpl();
        final List<String> ids = search(FEED_ROWS, expression, errorConsumer);

        // Used to find y1 and y2 first and then drop them, giving no rows.
        assertThat(errorConsumer.getErrorMessages())
                .isEmpty();
        assertThat(ids)
                .containsExactlyInAnyOrder("x1", "x2");
    }

    @Test
    void testAndNotFindsNearestAmongRowsThatMeetOtherConditions() throws IOException {
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addTerm(FEED_FIELD, Condition.EQUALS, "y")
                        .build())
                .build();

        final ErrorConsumerImpl errorConsumer = new ErrorConsumerImpl();
        final List<String> ids = search(FEED_ROWS, expression, errorConsumer);

        assertThat(errorConsumer.getErrorMessages())
                .isEmpty();
        assertThat(ids)
                .containsExactlyInAnyOrder("x1", "x2");
    }

    @Test
    void testNotInsideNotFindsTheInnerRows() throws IOException {
        // NOT (NOT feed = x)
        final ExpressionOperator expression = ExpressionOperator.builder()
                .op(Op.NOT)
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                        .build())
                .build();

        assertThat(search(FEED_ROWS, expression, new ErrorConsumerImpl()))
                .containsExactlyInAnyOrder("x1", "x2", "x3");
    }

    @Test
    void testOrOfNotsFindsRowsThatMeetEither() throws IOException {
        // NOT feed = x OR NOT feed = y, which every row meets.
        final ExpressionOperator expression = ExpressionOperator.builder()
                .op(Op.OR)
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                        .build())
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addTerm(FEED_FIELD, Condition.EQUALS, "y")
                        .build())
                .build();

        assertThat(search(FEED_ROWS, expression, new ErrorConsumerImpl()))
                .containsExactlyInAnyOrder("x1", "x2", "x3", "y1", "y2");
    }

    @Test
    void testNotOfSeveralChildrenExcludesOnlyRowsThatMeetOne() throws IOException {
        // NOT (feed = x AND feed = y, feed = z): no row is in both x and y, and none is in z.
        final ExpressionOperator expression = ExpressionOperator.builder()
                .op(Op.NOT)
                .addOperator(ExpressionOperator.builder()
                        .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                        .addTerm(FEED_FIELD, Condition.EQUALS, "y")
                        .build())
                .addTerm(FEED_FIELD, Condition.EQUALS, "z")
                .build();

        assertThat(search(FEED_ROWS, expression, new ErrorConsumerImpl()))
                .containsExactlyInAnyOrder("x1", "x2", "x3", "y1", "y2");
    }

    @Test
    void testEqualsStarFindsRowsThatHaveAVector() throws IOException {
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "*")
                .build();

        assertThat(search(ROWS_WITH_AND_WITHOUT_VECTORS, expression, new ErrorConsumerImpl()))
                .containsExactlyInAnyOrder("x1", "y1");
    }

    @Test
    void testNotEqualsStarFindsRowsWithoutAVector() throws IOException {
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.NOT_EQUALS, "*")
                .build();

        assertThat(search(ROWS_WITH_AND_WITHOUT_VECTORS, expression, new ErrorConsumerImpl()))
                .containsExactlyInAnyOrder("x2", "y2");
    }

    @Test
    void testNotOfEqualsStarFindsRowsWithoutAVector() throws IOException {
        // Unlike a vector search, a test for having a vector can be negated.
        final ExpressionOperator expression = ExpressionOperator.builder()
                .op(Op.NOT)
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "*")
                .build();

        final ErrorConsumerImpl errorConsumer = new ErrorConsumerImpl();
        assertThat(search(ROWS_WITH_AND_WITHOUT_VECTORS, expression, errorConsumer))
                .containsExactlyInAnyOrder("x2", "y2");
        assertThat(errorConsumer.getErrorMessages())
                .isEmpty();
    }

    @Test
    void testEqualsStarCanBeAndedWithAVectorTerm() throws IOException {
        // `= *` is not a vector search, so the AND does not hold two of them.
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "*")
                .build();

        final ErrorConsumerImpl errorConsumer = new ErrorConsumerImpl();
        assertThat(search(FEED_ROWS, expression, errorConsumer))
                .containsExactlyInAnyOrder("y1", "y2");
        assertThat(errorConsumer.getErrorMessages())
                .isEmpty();
    }

    @Test
    void testErrorDuringSearchIsReported() throws IOException {
        // The query vectors have 2 dimensions, so Lucene refuses the search of a field with 3.
        final Map<String, float[]> rows = Map.of(
                "a1", new float[]{1F, 0F, 0F});

        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                .build();

        final ErrorConsumerImpl errorConsumer = new ErrorConsumerImpl();
        final List<String> ids = search(rows, expression, errorConsumer);

        assertThat(ids)
                .isEmpty();
        assertThat(errorConsumer.getErrorMessages())
                .extracting(ErrorMessage::getMessage)
                .singleElement()
                .asString()
                .contains("dimension");
    }

    private List<String> search(final Map<String, float[]> rows,
                                final ExpressionOperator expression,
                                final ErrorConsumerImpl errorConsumer) throws IOException {
        final LuceneIndexField idField = LuceneIndexField.builder()
                .fldName(ID_FIELD)
                .fldType(FieldType.TEXT)
                .indexed(true)
                .stored(true)
                .build();
        final LuceneIndexField vectorField = LuceneIndexField.builder()
                .fldName(VECTOR_FIELD)
                .fldType(FieldType.DENSE_VECTOR)
                .indexed(true)
                .denseVectorFieldConfig(DenseVectorFieldConfig.builder()
                        .embeddingModelRef(new DocRef("OpenAIModel", "model"))
                        .nearestNeighbourCount(NEAREST_NEIGHBOUR_COUNT)
                        .build())
                .build();
        final LuceneIndexField feedField = LuceneIndexField.builder()
                .fldName(FEED_FIELD)
                .fldType(FieldType.TEXT)
                .analyzerType(AnalyzerType.KEYWORD)
                .indexed(true)
                .build();
        final MockIndexFieldCache indexFieldCache = new MockIndexFieldCache();
        indexFieldCache.put(ID_FIELD, idField);
        indexFieldCache.put(FEED_FIELD, feedField);
        indexFieldCache.put(VECTOR_FIELD, vectorField);

        final LuceneShardSearcher luceneShardSearcher = new LuceneShardSearcher(
                Mockito.mock(IndexShardWriterCache.class),
                new IndexShardSearchConfig(),
                mockExecutorProvider(),
                new SimpleTaskContextFactory(),
                Mockito.mock(PathCreator.class),
                new DocRef("Index", "index"),
                indexFieldCache,
                expression,
                null,
                DateTimeSettings.builder().build(),
                new QueryKey("test"),
                mockAiService(),
                new FieldFactory());

        try (final ByteBuffersDirectory directory = new ByteBuffersDirectory()) {
            try (final IndexWriter indexWriter = new IndexWriter(directory, new IndexWriterConfig())) {
                for (final Map.Entry<String, float[]> entry : rows.entrySet()) {
                    final Document document = new Document();
                    document.add(new StringField(ID_FIELD, entry.getKey(), Store.YES));
                    document.add(new StringField(FEED_FIELD, entry.getKey().substring(0, 1), Store.NO));
                    if (entry.getValue().length > 0) {
                        document.add(new KnnFloatVectorField(
                                VECTOR_FIELD,
                                entry.getValue(),
                                VectorSimilarityFunction.EUCLIDEAN));
                    }
                    indexWriter.addDocument(document);
                }
            }

            final SearcherManager searcherManager = new SearcherManager(directory, null);
            try {
                final List<String> ids = Collections.synchronizedList(new ArrayList<>());
                luceneShardSearcher.searchIndex(
                        new SimpleTaskContext(),
                        IndexShard.builder().id(1L).build(),
                        searcherManager,
                        new IndexField[]{idField},
                        Set.of(ID_FIELD),
                        new LongAdder(),
                        (final Val[] values) -> ids.add(values[0].toString()),
                        errorConsumer);
                return ids;
            } finally {
                searcherManager.close();
            }
        }
    }

    private ExecutorProvider mockExecutorProvider() {
        final ExecutorProvider executorProvider = Mockito.mock(ExecutorProvider.class);
        when(executorProvider.get(any())).thenReturn(executorService);
        return executorProvider;
    }

    private AiService mockAiService() {
        final EmbeddingModel embeddingModel = Mockito.mock(EmbeddingModel.class);
        QUERY_VECTORS.forEach((final String text, final float[] vector) ->
                when(embeddingModel.embed(text)).thenReturn(Response.from(Embedding.from(vector))));

        final AiService aiService = Mockito.mock(AiService.class);
        when(aiService.getEmbeddingModel(any())).thenReturn(embeddingModel);
        return aiService;
    }
}
