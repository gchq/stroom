/*
 * Copyright 2016-2025 Crown Copyright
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
import stroom.dictionary.api.WordListProvider;
import stroom.dictionary.shared.DictionaryDoc;
import stroom.dictionary.shared.WordList;
import stroom.docref.DocRef;
import stroom.index.shared.LuceneIndexField;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.AnalyzerType;
import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.api.datasource.FieldType;
import stroom.query.common.v2.MockIndexFieldCache;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanClause.Occur;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.KnnFloatVectorQuery;
import org.apache.lucene.search.MatchAllDocsQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.QueryVisitor;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

public class TestSearchExpressionQueryBuilder {

    private static final String VECTOR_FIELD = "vec";
    private static final String FEED_FIELD = "feed";
    private static final String STATUS_FIELD = "status";
    private static final String TYPE_FIELD = "type";

    @Test
    public void testDictionaryAlphaNumeric() {
        test(AnalyzerType.ALPHA_NUMERIC);
    }

    @Test
    public void testDictionaryKeyword() {
        test(AnalyzerType.KEYWORD);
    }

    @Test
    void testVectorTermAloneHasNoFilter() {
        final Query query = buildQuery(ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                .build());

        assertThat(query)
                .isInstanceOf(KnnFloatVectorQuery.class);
        assertThat(((KnnFloatVectorQuery) query).getFilter())
                .isNull();
    }

    @Test
    void testVectorTermAndOtherTermIsFiltered() {
        final Query query = buildQuery(ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .build());
        final Query feedQuery = buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .build());

        assertThat(getKnnQueries(query))
                .singleElement()
                .extracting(KnnFloatVectorQuery::getFilter)
                .isEqualTo(feedQuery);
        // The AND keeps the other term as well.
        assertThat(((BooleanQuery) query).clauses())
                .contains(new BooleanClause(feedQuery, Occur.MUST));
    }

    @Test
    void testFilterIsPassedIntoOr() {
        final Query query = buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addTerm(STATUS_FIELD, Condition.EQUALS, "y")
                        .build())
                .addOperator(ExpressionOperator.builder()
                        .op(Op.OR)
                        .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                        .addTerm(VECTOR_FIELD, Condition.EQUALS, "b")
                        .build())
                .build());
        final Query expectedFilter = buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addTerm(STATUS_FIELD, Condition.EQUALS, "y")
                        .build())
                .build());

        assertThat(getKnnQueries(query))
                .hasSize(2)
                .extracting(KnnFloatVectorQuery::getFilter)
                .containsOnly(expectedFilter);
    }

    @Test
    void testNotOnlyFilterMatchesEverythingElse() {
        final Query query = buildQuery(ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                        .build())
                .build());

        final Query filter = getKnnQueries(query).getFirst().getFilter();
        assertThat(filter)
                .isInstanceOf(BooleanQuery.class);
        // Without the match all the filter would match nothing.
        assertThat(((BooleanQuery) filter).clauses())
                .containsExactly(
                        new BooleanClause(new MatchAllDocsQuery(), Occur.MUST),
                        new BooleanClause(buildQuery(ExpressionOperator.builder()
                                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                                .build()), Occur.MUST_NOT));
    }

    @Test
    void testNestedAndFiltersJoin() {
        // feed = x AND (status = y OR (v = a AND type = z))
        final Query query = buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .addOperator(ExpressionOperator.builder()
                        .op(Op.OR)
                        .addTerm(STATUS_FIELD, Condition.EQUALS, "y")
                        .addOperator(ExpressionOperator.builder()
                                .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                                .addTerm(TYPE_FIELD, Condition.EQUALS, "z")
                                .build())
                        .build())
                .build());
        final Query expectedFilter = buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .addTerm(TYPE_FIELD, Condition.EQUALS, "z")
                .build());

        assertThat(getKnnQueries(query))
                .singleElement()
                .extracting(KnnFloatVectorQuery::getFilter)
                .isEqualTo(expectedFilter);
    }

    @Test
    void testDisabledVectorTermIsIgnored() {
        final Query query = buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .addTerm(ExpressionTerm.builder()
                        .field(VECTOR_FIELD)
                        .condition(Condition.EQUALS)
                        .value("a")
                        .enabled(false)
                        .build())
                .build());

        assertThat(getKnnQueries(query))
                .isEmpty();
    }

    private Query buildQuery(final ExpressionOperator expression) {
        final MockIndexFieldCache indexFieldCache = new MockIndexFieldCache();
        for (final String field : List.of(FEED_FIELD, STATUS_FIELD, TYPE_FIELD)) {
            indexFieldCache.put(field, LuceneIndexField.createField(field, AnalyzerType.KEYWORD));
        }
        indexFieldCache.put(VECTOR_FIELD, LuceneIndexField.builder()
                .fldName(VECTOR_FIELD)
                .fldType(FieldType.DENSE_VECTOR)
                .indexed(true)
                .denseVectorFieldConfig(DenseVectorFieldConfig.builder()
                        .embeddingModelRef(new DocRef("OpenAIModel", "model"))
                        .build())
                .build());

        final EmbeddingModel embeddingModel = Mockito.mock(EmbeddingModel.class);
        when(embeddingModel.embed("a")).thenReturn(Response.from(Embedding.from(new float[]{1F, 0F})));
        when(embeddingModel.embed("b")).thenReturn(Response.from(Embedding.from(new float[]{0F, 1F})));
        final AiService aiService = Mockito.mock(AiService.class);
        when(aiService.getEmbeddingModel(any())).thenReturn(embeddingModel);

        return new SearchExpressionQueryBuilder(
                new DocRef("test", "test"),
                indexFieldCache,
                null,
                DateTimeSettings.builder().build().withoutReferenceTime(),
                aiService)
                .buildQuery(expression)
                .getQuery();
    }

    private List<KnnFloatVectorQuery> getKnnQueries(final Query query) {
        final List<KnnFloatVectorQuery> knnQueries = new ArrayList<>();
        query.visit(new QueryVisitor() {
            @Override
            public void visitLeaf(final Query leaf) {
                if (leaf instanceof final KnnFloatVectorQuery knnQuery) {
                    knnQueries.add(knnQuery);
                }
            }
        });
        return knnQueries;
    }

    private void test(final AnalyzerType analyzerType) {
//        final DocRef dictionaryRef = dictionaryStore.createDocument("test");
//        DictionaryDoc dictionaryDoc = dictionaryStore.readDocument(dictionaryRef);
//        dictionaryDoc.setData("1\n2\n3\n4");
//        dictionaryDoc = dictionaryStore.writeDocument(dictionaryDoc);

        final DocRef dictionaryRef = new DocRef(DictionaryDoc.TYPE, "test", "test");

        final WordListProvider wordListProvider = new WordListProvider() {
            @Override
            public List<DocRef> findByName(final String name) {
                return List.of(dictionaryRef);
            }

            @Override
            public Optional<DocRef> findByUuid(final String uuid) {
                return Optional.empty();
            }

            @Override
            public String getCombinedData(final DocRef dictionaryRef) {
                return null;
            }

            @Override
            public String[] getWords(final DocRef dictionaryRef) {
                return "1\n2\n3\n4".split("\n");
            }

            @Override
            public WordList getCombinedWordList(final DocRef dictionaryRef) {
                return WordList.builder(true)
                        .addWord("1", dictionaryRef)
                        .addWord("2", dictionaryRef)
                        .addWord("3", dictionaryRef)
                        .addWord("4", dictionaryRef)
                        .build();
            }
        };

        final MockIndexFieldCache indexFieldCache = new MockIndexFieldCache();
        indexFieldCache.put("test", LuceneIndexField.createField("test", analyzerType));

        final SearchExpressionQueryBuilder searchExpressionQueryBuilder = new SearchExpressionQueryBuilder(
                new DocRef("test", "test"),
                indexFieldCache,
                wordListProvider,
                DateTimeSettings.builder().build().withoutReferenceTime(),
                null);

        final ExpressionOperator expressionOperator = ExpressionOperator.builder()
                .addDocRefTerm(
                        "test",
                        ExpressionTerm.Condition.IN_DICTIONARY,
                        dictionaryRef)
                .build();
        final SearchExpressionQueryBuilder.SearchExpressionQuery query1 = searchExpressionQueryBuilder.buildQuery(
                expressionOperator);
        System.out.println(query1.toString());

//        dictionaryDoc.setData("1\r\n2\r\n3\r\n4\r\n");
//        dictionaryDoc = dictionaryStore.writeDocument(dictionaryDoc);

        final SearchExpressionQueryBuilder.SearchExpressionQuery query2 = searchExpressionQueryBuilder.buildQuery(
                expressionOperator);
        System.out.println(query2.toString());

        assertThat(query2.getQuery()).isEqualTo(query1.getQuery());
    }
}
