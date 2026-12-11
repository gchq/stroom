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
import stroom.index.lucene.SearchExpressionQueryBuilder.SearchExpressionQuery;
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
import stroom.search.impl.SearchException;
import stroom.task.api.TaskTerminatedException;
import stroom.util.concurrent.UncheckedInterruptedException;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanClause.Occur;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.KnnFloatVectorQuery;
import org.apache.lucene.search.MatchAllDocsQuery;
import org.apache.lucene.search.MatchNoDocsQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.QueryVisitor;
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
import java.util.Optional;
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
    private static final String NEGATED_MESSAGE = "Vector field 'vec' cannot be negated. A vector search finds "
                                                  + "the nearest matches; it cannot find everything except them.";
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
    void testDoubleNotOnVectorTermIsRefused() {
        // Any NOT above a vector term is refused, even one that a second NOT cancels.
        assertThatThrownBy(() -> buildQuery(ExpressionOperator.builder()
                .op(Op.NOT)
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addTerm(VECTOR_FIELD, Condition.EQUALS, "a")
                        .build())
                .build()))
                .isInstanceOf(SearchException.class)
                .hasMessage(NEGATED_MESSAGE);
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

        final AiService aiService = Mockito.mock(AiService.class);
        when(aiService.getEmbeddingModel(any())).thenReturn(embeddingModel);

        return new SearchExpressionQueryBuilder(
                new DocRef("test", "test"),
                indexFieldCache,
                wordListProvider,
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
