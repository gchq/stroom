/*
 * Copyright 2020 Crown Copyright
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
import stroom.index.impl.IndexShardSearchConfig;
import stroom.index.lucene.SearchExpressionQueryBuilder.SearchExpressionQuery;
import stroom.index.shared.LuceneIndexField;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.AnalyzerType;
import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.api.datasource.DenseVectorFieldConfig.VectorSimilarityFunctionType;
import stroom.query.api.datasource.FieldType;
import stroom.query.common.v2.MockIndexFieldCache;
import stroom.search.impl.SearchException;
import stroom.task.api.TaskTerminatedException;
import stroom.util.concurrent.UncheckedInterruptedException;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import org.apache.lucene.analysis.core.KeywordAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field.Store;
import org.apache.lucene.document.KnnFloatVectorField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.index.VectorSimilarityFunction;
import org.apache.lucene.index.memory.MemoryIndex;
import org.apache.lucene.queries.function.FunctionMatchQuery;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanClause.Occur;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.KnnFloatVectorQuery;
import org.apache.lucene.search.MatchAllDocsQuery;
import org.apache.lucene.search.MatchNoDocsQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.QueryVisitor;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.mockito.invocation.InvocationOnMock;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.UncheckedIOException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

public class TestSearchExpressionQueryBuilder {

    private static final String VECTOR_FIELD = "vec";
    private static final String FEED_FIELD = "feed";
    private static final String STATUS_FIELD = "status";
    private static final String TYPE_FIELD = "type";
    private static final DocRef BLANK_DICTIONARY = new DocRef(DictionaryDoc.TYPE, "blank", "blank");
    private static final DocRef DICTIONARY = new DocRef(DictionaryDoc.TYPE, "dictionary", "dictionary");
    // A vector field with a similarity threshold, which can be negated.
    private static final String THRESHOLD_FIELD = "tvec";
    // A vector field using maximum inner product, with a threshold saved, as from an import.
    private static final String INNER_PRODUCT_FIELD = "mvec";
    // A vector field with a threshold outside 0 to 1 saved, as from an import.
    private static final String BAD_THRESHOLD_FIELD = "bvec";
    private static final float THRESHOLD = 0.8F;
    private static final String TIME_FIELD = "EventTime";
    private static final String NEGATED_MESSAGE = "Vector field 'vec' cannot be negated without a similarity "
                                                  + "threshold. Set one on the field to exclude rows similar to "
                                                  + "the text.";
    private static final String NOT_NARROWED_MESSAGE = "Vector field 'tvec' cannot be negated in a search that "
                                                       + "nothing else narrows, as the similarity of every row "
                                                       + "would be checked. AND it with another condition, such "
                                                       + "as a feed, or set a time range if the index "
                                                       + "has a time field.";
    private static final String AND_MESSAGE = "Two vector terms cannot be ANDed together. Each finds its own "
                                              + "nearest matches, so they rarely share any. Join them with OR, "
                                              + "or put both texts in one term.";

    private final EmbeddingModel embeddingModel = Mockito.mock(EmbeddingModel.class);
    private final WordListProvider wordListProvider = Mockito.mock(WordListProvider.class);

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

    @Test
    void testNotOnVectorTermIsRefused() {
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                        .build())
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessage(NEGATED_MESSAGE);
    }

    @Test
    void testNotAroundOrHoldingVectorTermIsRefused() {
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .op(Op.NOT)
                .addOperator(ExpressionOperator.builder()
                        .op(Op.OR)
                        .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                        .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                        .build())
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessage(NEGATED_MESSAGE);
    }

    @Test
    void testNotEqualsOnVectorTermIsRefused() {
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.NOT_EQUALS, "a")
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessage(NEGATED_MESSAGE);
    }

    @Test
    void testDoubleNotOnVectorTermIsANearestNeighbourSearch() {
        // The two NOTs cancel, so it needs no threshold and nothing to narrow it.
        final Query query = buildQuery(ExpressionOperator.builder()
                .op(Op.NOT)
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                        .build())
                .build());

        assertThat(getKnnQueries(query))
                .hasSize(1);
        assertThat(getSimilarityChecks(query))
                .isEmpty();
    }

    @Test
    void testNotEqualsInsideNotIsANearestNeighbourSearch() {
        final Query query = buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addTerm(VECTOR_FIELD, Condition.NOT_EQUALS, "a")
                        .build())
                .build());

        assertThat(getKnnQueries(query))
                .singleElement()
                .satisfies(knn -> assertThat(knn.getFilter()).isNotNull());
    }

    @Test
    void testNotEqualsInsideNotFindsTheNearestRows() throws IOException {
        try (final ByteBuffersDirectory directory = new ByteBuffersDirectory()) {
            index(directory,
                    row("same", "x", 1F, 0F),
                    row("at", "x", 0.6F, 0.8F),
                    row("below", "x", 0F, 1F),
                    row("none", "x", null, null));

            final Query notNotEquals = buildQuery(ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .addOperator(ExpressionOperator.builder()
                            .op(Op.NOT)
                            .addTerm(THRESHOLD_FIELD, Condition.NOT_EQUALS, "a")
                            .build())
                    .build());
            final Query equals = buildQuery(ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .addTerm(THRESHOLD_FIELD, Condition.EQUALS, "a")
                    .build());

            assertThat(search(directory, notNotEquals))
                    .containsExactlyInAnyOrder("same", "at")
                    .containsExactlyInAnyOrderElementsOf(search(directory, equals));
        }
    }

    @Test
    void testNegationsThatCancelKeepTheNearestNeighbourSearchScoring() {
        // A visitor that, like Lucene's own, skips the clauses a NOT removes, as they give no score.
        final Query doubleNot = buildQuery(ExpressionOperator.builder()
                .op(Op.NOT)
                .addOperator(not(VECTOR_FIELD, "a"))
                .build());
        final Query notNotEquals = buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addTerm(VECTOR_FIELD, Condition.NOT_EQUALS, "a")
                        .build())
                .build());

        assertThat(getScoringKnnQueries(doubleNot))
                .hasSize(1);
        assertThat(getScoringKnnQueries(notNotEquals))
                .hasSize(1);
    }

    @Test
    void testNotEqualsInsideNotRanksTheNearestRowsFirst() throws IOException {
        try (final ByteBuffersDirectory directory = new ByteBuffersDirectory()) {
            index(directory,
                    row("below", "x", 0.6F, 0.8F),
                    row("same", "x", 1F, 0F),
                    row("far", "x", 0F, 1F));

            final Query query = buildQuery(ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .addOperator(ExpressionOperator.builder()
                            .op(Op.NOT)
                            .addTerm(THRESHOLD_FIELD, Condition.NOT_EQUALS, "a")
                            .build())
                    .build());

            // Without scores the rows would come back in the order they were indexed.
            assertThat(search(directory, query))
                    .containsExactly("same", "below");
        }
    }

    @Test
    void testNegationsThatDoNotCancelAreKeptAsNegations() {
        // A NOT of two items is not one negation, so its child stays removed.
        final Query query = buildQuery(ExpressionOperator.builder()
                .op(Op.NOT)
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                        .addTerm(STATUS_FIELD, Condition.EQUALS, "y")
                        .build())
                .build());

        assertThat(query.toString())
                .isEqualTo("+*:* -(+*:* -feed:x -status:y)");
    }

    @Test
    void testSimilarityChecksOverTheMostAreStopped() throws IOException {
        try (final ByteBuffersDirectory directory = new ByteBuffersDirectory()) {
            index(directory,
                    row("same", "x", 1F, 0F),
                    row("at", "x", 0.6F, 0.8F),
                    row("below", "x", 0F, 1F));
            final ExpressionOperator expression = ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .addOperator(not(THRESHOLD_FIELD, "a"))
                    .build();

            assertThat(search(directory, buildQuery(expression, 3)))
                    .containsExactly("below");
            assertThatThrownBy(() -> search(directory, buildQuery(expression, 2)))
                    .isInstanceOf(SearchException.class)
                    .hasMessage("The search checked the similarity of more than 2 rows to vector texts, the "
                                + "most one search may check (stroom.search.shard.maxVectorSimilarityChecks). "
                                + "Narrow it with another condition, such as a shorter time range or fewer "
                                + "texts.");
        }
    }

    @Test
    void testConditionWrittenToMatchEveryValueDoesNotNarrow() {
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "**")
                .addOperator(not(THRESHOLD_FIELD, "a"))
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessage(NOT_NARROWED_MESSAGE);

        final Query query = buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "x*")
                .addOperator(not(THRESHOLD_FIELD, "a"))
                .build());
        assertThat(getSimilarityChecks(query))
                .hasSize(1);
    }

    @Test
    void testShardIndexedWithMaximumInnerProductIsRefusedWhenAThresholdIsUsed() throws IOException {
        // The field's similarity function was changed after these rows were indexed.
        try (final ByteBuffersDirectory directory = new ByteBuffersDirectory()) {
            final Document document = new Document();
            document.add(new StringField("id", "old", Store.YES));
            document.add(new StringField(FEED_FIELD, "x", Store.NO));
            document.add(new KnnFloatVectorField(THRESHOLD_FIELD, new float[]{1F, 0F},
                    VectorSimilarityFunction.MAXIMUM_INNER_PRODUCT));
            index(directory, document);

            final Query query = buildQuery(ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .addOperator(not(THRESHOLD_FIELD, "a"))
                    .build());

            assertThatThrownBy(() -> search(directory, query))
                    .isInstanceOf(SearchException.class)
                    .hasMessage("Vector field 'tvec' was indexed with maximum inner product, whose scores are "
                                + "not limited to 0 to 1, so its similarity threshold cannot be used. Rebuild "
                                + "the index after changing the similarity function, or leave the threshold "
                                + "blank.");
        }
    }

    @Test
    void testDisabledNotOnVectorTermIsIgnored() {
        final Query query = buildQuery(ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addTerm(VECTOR_FIELD, Condition.EQUALS, "b")
                        .enabled(false)
                        .build())
                .build());

        assertThat(getKnnQueries(query))
                .hasSize(1);
    }

    @Test
    void testTwoVectorTermsInAndAreRefused() {
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "b")
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessage(AND_MESSAGE);
    }

    @Test
    void testTwoVectorTermsInNestedAndsAreRefused() {
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                .addOperator(ExpressionOperator.builder()
                        .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                        .addTerm(VECTOR_FIELD, Condition.EQUALS, "b")
                        .build())
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessage(AND_MESSAGE);
    }

    @Test
    void testTwoOrsHoldingVectorTermsInAndAreRefused() {
        // (v = a OR feed = x) AND (v = b OR status = y)
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addOperator(ExpressionOperator.builder()
                        .op(Op.OR)
                        .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                        .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                        .build())
                .addOperator(ExpressionOperator.builder()
                        .op(Op.OR)
                        .addTerm(VECTOR_FIELD, Condition.EQUALS, "b")
                        .addTerm(STATUS_FIELD, Condition.EQUALS, "y")
                        .build())
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessage(AND_MESSAGE);
    }

    @Test
    void testInDictionaryOnVectorFieldIsOrOfEachLine() {
        final Query query = buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, DICTIONARY)
                .build());
        final Query feedQuery = buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .build());

        // The blank line is skipped.
        final List<KnnFloatVectorQuery> knnQueries = getKnnQueries(query);
        assertThat(knnQueries)
                .extracting(KnnFloatVectorQuery::getTargetCopy)
                .containsExactly(new float[]{1F, 0F}, new float[]{0F, 1F});
        assertThat(knnQueries)
                .extracting(KnnFloatVectorQuery::getFilter)
                .containsOnly(feedQuery);
        assertThat(((BooleanQuery) query).clauses())
                .contains(new BooleanClause(new BooleanQuery.Builder()
                        .add(knnQueries.get(0), Occur.SHOULD)
                        .add(knnQueries.get(1), Occur.SHOULD)
                        .build(), Occur.MUST));
    }

    @Test
    void testEmptyDictionaryOnVectorFieldMatchesNothing() {
        when(wordListProvider.getWords(BLANK_DICTIONARY)).thenReturn(new String[]{" ", ""});

        final Query query = buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, BLANK_DICTIONARY)
                .build());
        final Query alone = buildQuery(ExpressionOperator.builder()
                .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, BLANK_DICTIONARY)
                .build());

        assertThat(((BooleanQuery) query).clauses())
                .contains(new BooleanClause(new MatchNoDocsQuery(), Occur.MUST));
        assertThat(alone)
                .isInstanceOf(MatchNoDocsQuery.class);
    }

    @Test
    void testDictionaryAtTheLimitIsSearched() {
        when(wordListProvider.getWords(DICTIONARY))
                .thenReturn(lines("line ", SearchExpressionQueryBuilder.MAX_VECTOR_TEXTS));

        final Query query = buildQuery(ExpressionOperator.builder()
                .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, DICTIONARY)
                .build());

        assertThat(((BooleanQuery) query).clauses())
                .hasSize(SearchExpressionQueryBuilder.MAX_VECTOR_TEXTS);
    }

    @Test
    void testDictionaryLongerThanTheLimitIsRefusedBeforeEmbedding() {
        final String[] lines = lines("line ", SearchExpressionQueryBuilder.MAX_VECTOR_TEXTS + 1);
        when(wordListProvider.getWords(DICTIONARY)).thenReturn(lines);

        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, DICTIONARY)
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessageContaining("has " + lines.length + " lines");
        Mockito.verifyNoInteractions(embeddingModel);
    }

    @Test
    void testBlankVectorTermIsNotCountedInAnd() {
        final Query query = buildQuery(ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                .addTerm(VECTOR_FIELD, Condition.EQUALS, " ")
                .build());

        assertThat(getKnnQueries(query))
                .hasSize(1);
    }

    @Test
    void testStoppedEmbeddingIsNotWrapped() {
        when(embeddingModel.embed("stop")).thenThrow(new UncheckedInterruptedException(new InterruptedException()));

        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "stop")
                .build()))
                .isInstanceOf(UncheckedInterruptedException.class);
    }

    @Test
    void testRepeatedDictionaryLinesAreSearchedOnce() {
        when(wordListProvider.getWords(DICTIONARY)).thenReturn(new String[]{"a", "b", " a "});

        final Query query = buildQuery(ExpressionOperator.builder()
                .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, DICTIONARY)
                .build());

        assertThat(getKnnQueries(query))
                .extracting(KnnFloatVectorQuery::getTargetCopy)
                .containsExactly(new float[]{1F, 0F}, new float[]{0F, 1F});
    }

    @Test
    void testTooFewEmbeddingsAreRefused() {
        // A model that drops inputs would otherwise search for only some of the lines.
        when(embeddingModel.embedAll(Mockito.anyList()))
                .thenReturn(Response.from(List.of(Embedding.from(new float[]{1F, 0F}))));

        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, DICTIONARY)
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessage("The embedding model returned 1 vectors for 2 texts");
    }

    @Test
    void testVectorTextsOverTheLimitAcrossTheQueryAreRefused() {
        // Each dictionary is under the limit, but together they are over it.
        final int half = SearchExpressionQueryBuilder.MAX_VECTOR_TEXTS / 2 + 1;
        when(wordListProvider.getWords(DICTIONARY)).thenReturn(lines("a", half));
        when(wordListProvider.getWords(BLANK_DICTIONARY)).thenReturn(lines("b", half));

        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .op(Op.OR)
                .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, DICTIONARY)
                .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, BLANK_DICTIONARY)
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessage("The query searches for " + (half * 2) + " vector texts. A vector search can use at most "
                            + SearchExpressionQueryBuilder.MAX_VECTOR_TEXTS + ".");
    }

    @Test
    void testHighlightTermsNeedNoEmbedding() {
        final MockIndexFieldCache indexFieldCache = new MockIndexFieldCache();
        indexFieldCache.put(FEED_FIELD, LuceneIndexField.createField(FEED_FIELD, AnalyzerType.KEYWORD));
        indexFieldCache.put(VECTOR_FIELD, LuceneIndexField.builder()
                .fldName(VECTOR_FIELD)
                .fldType(FieldType.DENSE_VECTOR)
                .indexed(true)
                .denseVectorFieldConfig(DenseVectorFieldConfig.builder()
                        .embeddingModelRef(new DocRef("OpenAIModel", "model"))
                        .build())
                .build());

        // As the highlight provider builds it, with no AI service.
        final SearchExpressionQuery query = new SearchExpressionQueryBuilder(
                new DocRef("test", "test"),
                indexFieldCache,
                wordListProvider,
                DateTimeSettings.builder().build().withoutReferenceTime(),
                null)
                .buildQuery(ExpressionOperator.builder()
                        .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                        .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, DICTIONARY)
                        .build());

        assertThat(query.getTerms())
                .containsExactly("x");
        Mockito.verifyNoInteractions(embeddingModel);
    }

    private static String[] lines(final String prefix, final int count) {
        return IntStream.range(0, count)
                .mapToObj(i -> prefix + i)
                .toArray(String[]::new);
    }

    @Test
    void testInterruptedEmbeddingCallIsAStop() {
        // A stopped search interrupts the thread; the HTTP client then fails with an IO exception.
        when(embeddingModel.embed("stop")).thenAnswer((final InvocationOnMock invocation) -> {
            Thread.currentThread().interrupt();
            throw new UncheckedIOException(new InterruptedIOException());
        });

        try {
            assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                    .addTerm(VECTOR_FIELD, Condition.EQUALS, "stop")
                    .build()))
                    .isInstanceOf(TaskTerminatedException.class);
        } finally {
            // Clear the flag so it does not reach other tests.
            Thread.interrupted();
        }
    }

    @Test
    void testWrappedInterruptionKeepsTheThreadInterrupted() {
        // The interruption was caught and wrapped, which cleared the thread's flag.
        when(embeddingModel.embed("stop"))
                .thenThrow(new UncheckedIOException(new IOException(new InterruptedException())));

        try {
            assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                    .addTerm(VECTOR_FIELD, Condition.EQUALS, "stop")
                    .build()))
                    .isInstanceOf(TaskTerminatedException.class);
            assertThat(Thread.currentThread().isInterrupted())
                    .isTrue();
        } finally {
            // Clear the flag so it does not reach other tests.
            Thread.interrupted();
        }
    }

    @Test
    void testConnectionPoolTimeoutIsReportedNotAStop() {
        // The HTTP client's wait for a pooled connection times out with a plain InterruptedIOException,
        // with no interruption.
        when(embeddingModel.embed("busy"))
                .thenThrow(new UncheckedIOException(new InterruptedIOException("Timeout deadline")));

        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "busy")
                .build()))
                .isNotInstanceOf(TaskTerminatedException.class)
                .hasMessageStartingWith("Failed to create vector embeddings for field vec.");
    }

    @Test
    void testEmbeddingTimeoutIsReportedNotAStop() {
        // A timeout is an InterruptedIOException, but nobody stopped the search.
        when(embeddingModel.embed("slow"))
                .thenThrow(new UncheckedIOException(new SocketTimeoutException("Read timed out")));

        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "slow")
                .build()))
                .isNotInstanceOf(TaskTerminatedException.class)
                .hasMessageStartingWith("Failed to create vector embeddings for field vec.");
    }

    @Test
    void testInOnVectorFieldIsRefused() {
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.IN, "a b")
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessage("Condition 'in' cannot be used on vector field 'vec'. "
                            + "Use '=', or 'in dictionary' to search for several texts.");
    }

    @Test
    void testNotOnVectorTermWithThresholdRemovesSimilarRows() {
        final Query query = buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .addOperator(not(THRESHOLD_FIELD, "a"))
                .build());

        // An exact check, not a nearest-neighbour search.
        assertThat(getKnnQueries(query))
                .isEmpty();
        assertThat(getSimilarityChecks(query))
                .hasSize(1);
        assertThat(((BooleanQuery) query).clauses())
                .anyMatch(clause -> Occur.MUST_NOT.equals(clause.occur())
                                    && clause.query() instanceof FunctionMatchQuery);
    }

    @Test
    void testNotEqualsOnVectorTermWithThresholdRemovesSimilarRows() {
        final Query query = buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .addTerm(THRESHOLD_FIELD, Condition.NOT_EQUALS, "a")
                .build());

        assertThat(getKnnQueries(query))
                .isEmpty();
        assertThat(getSimilarityChecks(query))
                .hasSize(1);
    }

    @Test
    void testNegatedDictionaryChecksEachLine() {
        final Query query = buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addDocRefTerm(THRESHOLD_FIELD, Condition.IN_DICTIONARY, DICTIONARY)
                        .build())
                .build());

        assertThat(getSimilarityChecks(query))
                .hasSize(2);
    }

    @Test
    void testNegatedVectorTermWithNothingToNarrowIsRefused() {
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addOperator(not(THRESHOLD_FIELD, "a"))
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessage(NOT_NARROWED_MESSAGE);
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(THRESHOLD_FIELD, Condition.NOT_EQUALS, "a")
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessage(NOT_NARROWED_MESSAGE);
    }

    @Test
    void testNegatedVectorTermBesideOnlyNegatedConditionsIsRefused() {
        // `!=` and NOT keep every other row, so they do not narrow the rows to check.
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.NOT_EQUALS, "x")
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addTerm(STATUS_FIELD, Condition.EQUALS, "y")
                        .build())
                .addOperator(not(THRESHOLD_FIELD, "a"))
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessage(NOT_NARROWED_MESSAGE);
    }

    @Test
    void testNegatedVectorTermInOrWithAnUnnarrowedBranchIsRefused() {
        // The OR matches every row that is not similar, whatever the feed.
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addOperator(ExpressionOperator.builder()
                        .op(Op.OR)
                        .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                        .addOperator(not(THRESHOLD_FIELD, "a"))
                        .build())
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessage(NOT_NARROWED_MESSAGE);
    }

    @Test
    void testTimeRangeAroundTheExpressionNarrows() {
        // The dashboard time range is ANDed around the whole expression as date conditions, as
        // ResultStoreManager.addTimeRangeExpression builds it.
        final Query query = buildQuery(ExpressionOperator.builder()
                .addTerm(TIME_FIELD, Condition.GREATER_THAN_OR_EQUAL_TO, "2026-12-01T00:00:00.000Z")
                .addTerm(TIME_FIELD, Condition.LESS_THAN, "2026-12-02T00:00:00.000Z")
                .addOperator(ExpressionOperator.builder()
                        .addOperator(not(THRESHOLD_FIELD, "a"))
                        .build())
                .build());

        assertThat(getSimilarityChecks(query))
                .hasSize(1);
    }

    @Test
    void testNestedAndHoldingAVectorTermStillNarrows() {
        // The feed in the inner AND narrows the rows, whatever else the AND holds.
        final Query query = buildQuery(ExpressionOperator.builder()
                .addOperator(ExpressionOperator.builder()
                        .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                        .addTerm(VECTOR_FIELD, Condition.EQUALS, "b")
                        .build())
                .addOperator(not(THRESHOLD_FIELD, "a"))
                .build());

        assertThat(getSimilarityChecks(query))
                .hasSize(1);
    }

    @Test
    void testConditionMatchingEveryRowDoesNotNarrow() {
        // `= *` matches every row with a value, so the similarity of every row would still be worked out.
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "*")
                .addOperator(not(THRESHOLD_FIELD, "a"))
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessage(NOT_NARROWED_MESSAGE);
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(THRESHOLD_FIELD, Condition.EQUALS, "*")
                .addOperator(not(THRESHOLD_FIELD, "a"))
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessage(NOT_NARROWED_MESSAGE);
    }

    @Test
    void testBlankTermDoesNotNarrow() {
        // A term with no value is left out of the query, so it limits nothing.
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, " ")
                .addOperator(not(THRESHOLD_FIELD, "a"))
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessage(NOT_NARROWED_MESSAGE);
    }

    @Test
    void testInWithNoValuesDoesNotNarrow() {
        // It is left out of the query, so it limits nothing.
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.IN, " , ,")
                .addOperator(not(THRESHOLD_FIELD, "a"))
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessage(NOT_NARROWED_MESSAGE);

        final Query query = buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.IN, ",x")
                .addOperator(not(THRESHOLD_FIELD, "a"))
                .build());
        assertThat(getSimilarityChecks(query))
                .hasSize(1);
    }

    @Test
    void testNarrowingOrOfConditionsCounts() {
        final Query query = buildQuery(ExpressionOperator.builder()
                .addOperator(ExpressionOperator.builder()
                        .op(Op.OR)
                        .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                        .addTerm(FEED_FIELD, Condition.EQUALS, "y")
                        .build())
                .addOperator(not(THRESHOLD_FIELD, "a"))
                .build());

        assertThat(getSimilarityChecks(query))
                .hasSize(1);
    }

    @Test
    void testNegatedTermBesideNearestNeighbourSearchFiltersIt() {
        // A negated term is an exact check, so it is not a second nearest-neighbour search in the AND,
        // and the nearest neighbours are found among the rows it keeps.
        final Query query = buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "b")
                .addOperator(not(THRESHOLD_FIELD, "a"))
                .build());

        final List<KnnFloatVectorQuery> knnQueries = getKnnQueries(query);
        assertThat(knnQueries)
                .singleElement()
                .extracting(KnnFloatVectorQuery::getField)
                .isEqualTo(VECTOR_FIELD);
        assertThat(getSimilarityChecks(knnQueries.getFirst().getFilter()))
                .hasSize(1);
    }

    @Test
    void testPositiveVectorTermWithThresholdDropsWeakMatches() {
        final Query query = buildQuery(ExpressionOperator.builder()
                .addTerm(THRESHOLD_FIELD, Condition.EQUALS, "a")
                .build());

        assertThat(query)
                .isInstanceOf(BooleanQuery.class);
        assertThat(((BooleanQuery) query).clauses())
                .extracting(BooleanClause::occur)
                .containsExactlyInAnyOrder(Occur.MUST, Occur.FILTER);
        assertThat(getKnnQueries(query))
                .hasSize(1);
        assertThat(getSimilarityChecks(query))
                .hasSize(1);
    }

    @Test
    void testPositiveVectorTermWithThresholdNeedsNoNarrowing() {
        assertThat(getKnnQueries(buildQuery(ExpressionOperator.builder()
                .addTerm(THRESHOLD_FIELD, Condition.EQUALS, "a")
                .build())))
                .hasSize(1);
    }

    @Test
    void testThresholdWithMaximumInnerProductIsRefused() {
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(INNER_PRODUCT_FIELD, Condition.EQUALS, "a")
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessageStartingWith("Vector field 'mvec' has a similarity threshold that cannot be used. "
                                        + "A similarity threshold cannot be used with maximum inner product");
    }

    @Test
    void testSavedThresholdOutsideZeroToOneIsRefused() {
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                .addOperator(not(BAD_THRESHOLD_FIELD, "a"))
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessage("Vector field 'bvec' has a similarity threshold that cannot be used. "
                            + "The similarity threshold must be a number from 0 to 1, or blank for none.");
    }

    @Test
    void testNegatedTermRemovesExactlyTheRowsAtOrAboveTheThreshold() throws IOException {
        // Scores against "a" = [1, 0] with dot product: (1 + dot) / 2.
        try (final ByteBuffersDirectory directory = new ByteBuffersDirectory()) {
            index(directory,
                    row("same", "x", 1F, 0F),        // 1.0
                    row("at", "x", 0.6F, 0.8F),      // 0.8, exactly the threshold
                    row("below", "x", 0F, 1F),       // 0.5
                    row("none", "x", null, null),    // no vector
                    row("other", "y", 0F, 1F));      // another feed

            final Query query = buildQuery(ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .addOperator(not(THRESHOLD_FIELD, "a"))
                    .build());

            assertThat(search(directory, query))
                    .containsExactlyInAnyOrder("below", "none");
        }
    }

    @Test
    void testPositiveTermKeepsNearestRowsAtOrAboveTheThreshold() throws IOException {
        try (final ByteBuffersDirectory directory = new ByteBuffersDirectory()) {
            index(directory,
                    row("same", "x", 1F, 0F),
                    row("at", "x", 0.6F, 0.8F),
                    row("below", "x", 0F, 1F),
                    row("none", "x", null, null));

            final Query query = buildQuery(ExpressionOperator.builder()
                    .addTerm(THRESHOLD_FIELD, Condition.EQUALS, "a")
                    .build());

            assertThat(search(directory, query))
                    .containsExactlyInAnyOrder("same", "at");
        }
    }

    @Test
    void testNotEqualsGivesTheSameRowsAsNot() throws IOException {
        try (final ByteBuffersDirectory directory = new ByteBuffersDirectory()) {
            index(directory,
                    row("same", "x", 1F, 0F),
                    row("below", "x", 0F, 1F),
                    row("none", "x", null, null));

            final Query query = buildQuery(ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .addTerm(THRESHOLD_FIELD, Condition.NOT_EQUALS, "a")
                    .build());

            assertThat(search(directory, query))
                    .containsExactlyInAnyOrder("below", "none");
        }
    }

    @Test
    void testNegatedTermKeepsRowsInASegmentWithNoVectors() throws IOException {
        try (final ByteBuffersDirectory directory = new ByteBuffersDirectory()) {
            // Each call writes its own segment, and the first has no vector field at all.
            index(directory, row("none", "x", null, null));
            index(directory, row("same", "x", 1F, 0F), row("below", "x", 0F, 1F));

            final Query query = buildQuery(ExpressionOperator.builder()
                    .addTerm(FEED_FIELD, Condition.EQUALS, "x")
                    .addOperator(not(THRESHOLD_FIELD, "a"))
                    .build());

            assertThat(search(directory, query))
                    .containsExactlyInAnyOrder("below", "none");
        }
    }

    private static ExpressionOperator not(final String field, final String text) {
        return ExpressionOperator.builder()
                .op(Op.NOT)
                .addTerm(field, Condition.EQUALS, text)
                .build();
    }

    private static LuceneIndexField vectorField(final String name,
                                                final VectorSimilarityFunctionType function,
                                                final float threshold) {
        return LuceneIndexField.builder()
                .fldName(name)
                .fldType(FieldType.DENSE_VECTOR)
                .indexed(true)
                .denseVectorFieldConfig(DenseVectorFieldConfig.builder()
                        .embeddingModelRef(new DocRef("OpenAIModel", "model"))
                        .vectorSimilarityFunction(function)
                        .similarityThreshold(threshold)
                        .build())
                .build();
    }

    private static List<FunctionMatchQuery> getSimilarityChecks(final Query query) {
        final List<FunctionMatchQuery> checks = new ArrayList<>();
        query.visit(new QueryVisitor() {
            @Override
            public QueryVisitor getSubVisitor(final Occur occur, final Query parent) {
                // Visit the clauses a NOT removes too.
                return this;
            }

            @Override
            public void visitLeaf(final Query leaf) {
                if (leaf instanceof final FunctionMatchQuery check) {
                    checks.add(check);
                }
            }
        });
        return checks;
    }

    private static Document row(final String id,
                                final String feed,
                                final Float x,
                                final Float y) {
        final Document document = new Document();
        document.add(new StringField("id", id, Store.YES));
        document.add(new StringField(FEED_FIELD, feed, Store.NO));
        if (x != null) {
            document.add(new KnnFloatVectorField(THRESHOLD_FIELD, new float[]{x, y},
                    VectorSimilarityFunction.DOT_PRODUCT));
        }
        return document;
    }

    private static void index(final ByteBuffersDirectory directory,
                              final Document... rows) throws IOException {
        try (final IndexWriter writer = new IndexWriter(directory, new IndexWriterConfig())) {
            for (final Document row : rows) {
                writer.addDocument(row);
            }
        }
    }

    private static List<String> search(final ByteBuffersDirectory directory,
                                       final Query query) throws IOException {
        try (final DirectoryReader reader = DirectoryReader.open(directory)) {
            final IndexSearcher searcher = new IndexSearcher(reader);
            final List<String> ids = new ArrayList<>();
            final StoredFields storedFields = searcher.storedFields();
            for (final ScoreDoc scoreDoc : searcher.search(query, 100).scoreDocs) {
                ids.add(storedFields.document(scoreDoc.doc).get("id"));
            }
            return ids;
        }
    }

    @BeforeEach
    void setUp() {
        when(embeddingModel.embed(Mockito.anyString())).thenAnswer((final InvocationOnMock invocation) ->
                Response.from(embed(invocation.getArgument(0))));
        when(embeddingModel.embedAll(Mockito.anyList())).thenAnswer((final InvocationOnMock invocation) -> {
            final List<TextSegment> segments = invocation.getArgument(0);
            return Response.from(segments.stream()
                    .map(segment -> embed(segment.text()))
                    .toList());
        });
        when(wordListProvider.getWords(DICTIONARY)).thenReturn(new String[]{"a", " ", "b"});
    }

    private static Embedding embed(final String text) {
        return switch (text) {
            case "a" -> Embedding.from(new float[]{1F, 0F});
            case "b" -> Embedding.from(new float[]{0F, 1F});
            default -> Embedding.from(new float[]{0.5F, 0.5F});
        };
    }

    private Query buildQuery(final ExpressionOperator expression) {
        return buildQuery(expression, IndexShardSearchConfig.DEFAULT_MAX_VECTOR_SIMILARITY_CHECKS);
    }

    private Query buildQuery(final ExpressionOperator expression,
                             final long maxVectorSimilarityChecks) {
        final MockIndexFieldCache indexFieldCache = new MockIndexFieldCache();
        for (final String field : List.of(FEED_FIELD, STATUS_FIELD, TYPE_FIELD)) {
            indexFieldCache.put(field, LuceneIndexField.createField(field, AnalyzerType.KEYWORD));
        }
        indexFieldCache.put(TIME_FIELD, LuceneIndexField.createDateField(TIME_FIELD));
        indexFieldCache.put(VECTOR_FIELD, LuceneIndexField.builder()
                .fldName(VECTOR_FIELD)
                .fldType(FieldType.DENSE_VECTOR)
                .indexed(true)
                .denseVectorFieldConfig(DenseVectorFieldConfig.builder()
                        .embeddingModelRef(new DocRef("OpenAIModel", "model"))
                        .build())
                .build());
        indexFieldCache.put(THRESHOLD_FIELD, vectorField(THRESHOLD_FIELD, VectorSimilarityFunctionType.DOT_PRODUCT,
                THRESHOLD));
        indexFieldCache.put(INNER_PRODUCT_FIELD, vectorField(INNER_PRODUCT_FIELD,
                VectorSimilarityFunctionType.MAXIMUM_INNER_PRODUCT, THRESHOLD));
        indexFieldCache.put(BAD_THRESHOLD_FIELD, vectorField(BAD_THRESHOLD_FIELD,
                VectorSimilarityFunctionType.DOT_PRODUCT, 80F));

        final AiService aiService = Mockito.mock(AiService.class);
        when(aiService.getEmbeddingModel(any())).thenReturn(embeddingModel);

        return new SearchExpressionQueryBuilder(
                new DocRef("test", "test"),
                indexFieldCache,
                wordListProvider,
                DateTimeSettings.builder().build().withoutReferenceTime(),
                aiService)
                .maxVectorSimilarityChecks(maxVectorSimilarityChecks)
                .buildQuery(expression)
                .getQuery();
    }

    private static List<KnnFloatVectorQuery> getScoringKnnQueries(final Query query) {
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

    private List<KnnFloatVectorQuery> getKnnQueries(final Query query) {
        final List<KnnFloatVectorQuery> knnQueries = new ArrayList<>();
        query.visit(new QueryVisitor() {
            @Override
            public void visitLeaf(final Query leaf) {
                if (leaf instanceof final KnnFloatVectorQuery knnQuery) {
                    knnQueries.add(knnQuery);
                }
            }

            @Override
            public QueryVisitor getSubVisitor(final Occur occur, final Query parent) {
                // Inside NOTs too, as two NOTs around a vector term cancel.
                return this;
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

    // Every double below a value is found, the negative ones too, as the lowest double isn't Double.MIN_VALUE.
    @Test
    void lessThanFindsNegativeDoubles() {
        final String query = build(LuceneIndexField.builder().fldName("Size").fldType(FieldType.DOUBLE).build(),
                ExpressionOperator.builder()
                        .addTerm(ExpressionTerm.builder()
                                .field("Size")
                                .condition(Condition.LESS_THAN)
                                .literal("0")
                                .build())
                        .build());

        assertThat(query).contains("-Infinity");
    }

    // Not of an or, which is a query of only negated clauses, is given every row to take them from, as Lucene finds
    // nothing for such a query.
    @Test
    void notOfAnOrFindsTheRowsOfNeither() {
        final String query = build(LuceneIndexField.createField("Name", AnalyzerType.KEYWORD),
                ExpressionOperator.builder()
                        .addOperator(ExpressionOperator.builder()
                                .op(Op.NOT)
                                .addOperator(ExpressionOperator.builder()
                                        .op(Op.OR)
                                        .addTerm(ExpressionTerm.equals("Name", "a"))
                                        .addTerm(ExpressionTerm.equals("Name", "b"))
                                        .build())
                                .build())
                        .build());

        assertThat(query).contains("*:*");
    }

    // A typed = on an analysed field is narrowed by the words of its text, which Stroom then checks.
    @Test
    void typedEqualsOnAnAnalysedFieldIsSearchedByItsWords() {
        final String query = build(LuceneIndexField.createField("Name", AnalyzerType.ALPHA_NUMERIC),
                ExpressionOperator.builder()
                        .addTerm(ExpressionTerm.builder()
                                .field("Name")
                                .condition(Condition.EQUALS)
                                .literal("'apple pie'")
                                .build())
                        .build());

        assertThat(query).contains("apple").contains("pie");
    }

    // A typed != on an analysed field can't be searched by the index, as not of the rows with a word is fewer rows
    // than the right ones, so every row is found for Stroom to check.
    @Test
    void typedNotEqualsOnAnAnalysedFieldIsLeftToStroom() {
        final String query = build(LuceneIndexField.createField("Name", AnalyzerType.ALPHA_NUMERIC),
                ExpressionOperator.builder()
                        .addTerm(ExpressionTerm.builder()
                                .field("Name")
                                .condition(Condition.NOT_EQUALS)
                                .literal("'apple'")
                                .build())
                        .build());

        assertThat(query).isEqualTo("*:*");
    }

    // Not of several children is none of them, with a child that is a not unwrapped, as not of not X is X, and a
    // child that is an and negated whole.
    @Test
    void notOfSeveralChildrenIsNoneOfThem() {
        final LuceneIndexField field = LuceneIndexField.createField("Name", AnalyzerType.KEYWORD);
        // Not (not a, b) is a and not b.
        final ExpressionOperator notOfNot = ExpressionOperator.builder()
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addOperator(ExpressionOperator.builder()
                                .op(Op.NOT)
                                .addTerm(ExpressionTerm.equals("Name", "a"))
                                .build())
                        .addTerm(ExpressionTerm.equals("Name", "b"))
                        .build())
                .build();
        assertThat(matches(field, notOfNot, "a")).isTrue();
        assertThat(matches(field, notOfNot, "b")).isFalse();
        assertThat(matches(field, notOfNot, "c")).isFalse();

        // Not (a and b, c) leaves out a only with b, and c.
        final ExpressionOperator notOfAnd = ExpressionOperator.builder()
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addOperator(ExpressionOperator.builder()
                                .addTerm(ExpressionTerm.equals("Name", "a"))
                                .addTerm(ExpressionTerm.equals("Name", "b"))
                                .build())
                        .addTerm(ExpressionTerm.equals("Name", "c"))
                        .build())
                .build();
        assertThat(matches(field, notOfAnd, "a")).isTrue();
        assertThat(matches(field, notOfAnd, "a", "b")).isFalse();
        assertThat(matches(field, notOfAnd, "c")).isFalse();
        assertThat(matches(field, notOfAnd, "d")).isTrue();
    }

    // Has of an analysed field is the index's own search: every word that the analyser makes, and each phrase at
    // its positions.
    @Test
    void hasFindsEachWordAndEachPhrase() {
        final String query = build(LuceneIndexField.createField("Name", AnalyzerType.ALPHA_NUMERIC, false, false,
                        true, true),
                hasWhere("Name", Condition.HAS, "'Failed \"user login\"'"));

        assertThat(query).isEqualTo("+Name:failed +Name:\"user login\"");
    }

    // A field without positions of words finds each word of a phrase, which Stroom checks.
    @Test
    void hasOfAPhraseWithoutPositionsFindsEachWord() {
        final String query = build(LuceneIndexField.createField("Name", AnalyzerType.ALPHA_NUMERIC),
                hasWhere("Name", Condition.HAS, "'\"user login\"'"));

        assertThat(query).isEqualTo("+Name:user +Name:login");
    }

    // A word that the analyser drops is left out, but a pattern of which it keeps none is refused.
    @Test
    void hasLeavesOutWordsTheAnalyserDropsAndRefusesAPatternOfNone() {
        final LuceneIndexField field = LuceneIndexField.createField("Name", AnalyzerType.ALPHA);

        assertThat(build(field, hasWhere("Name", Condition.HAS, "'error 10'"))).isEqualTo("+Name:error");
        assertThatThrownBy(() -> build(field, hasWhere("Name", Condition.HAS, "'10 20'")))
                .isInstanceOf(SearchException.class)
                .hasMessageContaining("keeps no word of the pattern '10 20'");
    }

    // A keyword field has has checked by Stroom, so every row is found.
    // Stroom's check of has of an analysed field finds what the index does: the words of the analyser, each phrase
    // at the positions of its words, and with has_cs, has's own words with their case too.
    @Test
    void hasTestFindsTheAnalysersWords() {
        final LuceneIndexField words = LuceneIndexField.createField("Name", AnalyzerType.ALPHA_NUMERIC);
        final Predicate<String> fox = SearchExpressionQueryBuilder.hasTest(hasTerm(Condition.HAS, "'fox'"),
                LuceneIndexField.createField("Name", AnalyzerType.WHITESPACE));
        final Predicate<String> phrase = SearchExpressionQueryBuilder.hasTest(
                hasTerm(Condition.HAS, "'jumps \"quick brown fox\"'"), words);
        final Predicate<String> stopped = SearchExpressionQueryBuilder.hasTest(
                hasTerm(Condition.HAS, "'\"fox in the box\"'"),
                LuceneIndexField.createField("Name", AnalyzerType.STOP));
        final Predicate<String> cased = SearchExpressionQueryBuilder.hasTest(
                hasTerm(Condition.HAS_CASE_SENSITIVE, "'Fox'"), words);

        assertThat(fox.test("a fox jumps")).isTrue();
        assertThat(fox.test("a fox, jumps")).isFalse();
        assertThat(phrase.test("The quick brown fox jumps")).isTrue();
        assertThat(phrase.test("The brown quick fox jumps")).isFalse();
        assertThat(stopped.test("a fox on a box")).isTrue();
        assertThat(stopped.test("a fox box")).isFalse();
        assertThat(cased.test("a Fox")).isTrue();
        assertThat(cased.test("a fox")).isFalse();
        assertThatThrownBy(() -> SearchExpressionQueryBuilder.hasTest(hasTerm(Condition.HAS, "'10 20'"),
                LuceneIndexField.createField("Name", AnalyzerType.ALPHA)))
                .isInstanceOf(SearchException.class)
                .hasMessageContaining("keeps no word of the pattern '10 20'");
    }

    @Test
    void hasOfAKeywordFieldIsLeftToStroom() {
        assertThat(build(LuceneIndexField.createField("Name", AnalyzerType.KEYWORD),
                hasWhere("Name", Condition.HAS, "'apple'"))).isEqualTo("*:*");
    }

    // Options of has are only Elasticsearch's.
    @Test
    void hasWithOptionsIsRefused() {
        final ExpressionOperator where = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder()
                        .field("Name")
                        .condition(Condition.HAS)
                        .literal("'apple'")
                        .options(Map.of("fuzziness", "AUTO"))
                        .build())
                .build();

        assertThatThrownBy(() -> build(LuceneIndexField.createField("Name", AnalyzerType.ALPHA_NUMERIC), where))
                .isInstanceOf(SearchException.class)
                .hasMessageContaining("has no options of has");
    }

    private static ExpressionTerm hasTerm(final Condition condition, final String literal) {
        return ExpressionTerm.builder().field("Name").condition(condition).literal(literal).build();
    }

    private static ExpressionOperator hasWhere(final String field, final Condition condition, final String literal) {
        return ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder().field(field).condition(condition).literal(literal).build())
                .build();
    }

    // Whether a document with the given values of a field matches a where.
    private static boolean matches(final LuceneIndexField field,
                                   final ExpressionOperator where,
                                   final String... values) {
        final MockIndexFieldCache indexFieldCache = new MockIndexFieldCache();
        indexFieldCache.put(field.getFldName(), field);
        final Query query = new SearchExpressionQueryBuilder(
                new DocRef("test", "test"),
                indexFieldCache,
                null,
                DateTimeSettings.builder().build().withoutReferenceTime(),
                null)
                .buildQuery(where)
                .getQuery();
        final MemoryIndex memoryIndex = new MemoryIndex();
        for (final String value : values) {
            memoryIndex.addField(new StringField(field.getFldName(), value, Store.NO), new KeywordAnalyzer());
        }
        return memoryIndex.search(query) > 0;
    }

    // The query that a where is searched by, of an index with one field.
    private static String build(final LuceneIndexField field, final ExpressionOperator where) {
        final MockIndexFieldCache indexFieldCache = new MockIndexFieldCache();
        indexFieldCache.put(field.getFldName(), field);
        return new SearchExpressionQueryBuilder(
                new DocRef("test", "test"),
                indexFieldCache,
                null,
                DateTimeSettings.builder().build().withoutReferenceTime(),
                null)
                .buildQuery(where)
                .getQuery()
                .toString();
    }
}
