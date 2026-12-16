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

import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.common.v2.ErrorConsumerImpl;
import stroom.search.elastic.search.ElasticSearchTaskHandler.FieldScores;
import stroom.search.elastic.search.ElasticSearchTaskHandler.RerankPlan;
import stroom.search.elastic.search.ElasticSearchTaskHandler.ScoringOutcome;
import stroom.task.api.TaskTerminatedException;
import stroom.util.shared.ErrorMessage;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.model.scoring.ScoringModel;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.aggregator.ContentAggregator;
import dev.langchain4j.rag.content.aggregator.ReRankingContentAggregator;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.mockito.invocation.InvocationOnMock;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TestElasticSearchTaskHandler {

    private static final String VECTOR_FIELD = "vec";
    private static final String OTHER_VECTOR_FIELD = "other_vec";

    @Test
    void testEachHitKeepsItsHighestScoreOverEveryText() {
        // Scores for each hit, by text.
        final Map<String, Map<String, Double>> scores = Map.of(
                "cats", Map.of("cat pic", 0.9, "dog pic", 0.6, "fish pic", 0.1),
                "dogs", Map.of("cat pic", 0.2, "dog pic", 0.95, "fish pic", 0.3));
        final ScoringModel scoringModel = Mockito.mock(ScoringModel.class);
        when(scoringModel.scoreAll(anyList(), anyString())).thenAnswer((final InvocationOnMock invocation) -> {
            final List<TextSegment> segments = invocation.getArgument(0);
            final Map<String, Double> textScores = scores.get(invocation.<String>getArgument(1));
            return Response.from(segments.stream()
                    .map(segment -> textScores.get(segment.text()))
                    .toList());
        });
        final ReRankingContentAggregator aggregator = ReRankingContentAggregator.builder()
                .scoringModel(scoringModel)
                .minScore(0.5)
                .build();
        final List<Content> hits = List.of(
                hit("1", "cat pic"),
                hit("2", "dog pic"),
                hit("3", "fish pic"));

        final Map<String, Double> docIdToScoreMap = new HashMap<>();
        ElasticSearchTaskHandler.scoreAgainstEveryText(aggregator,
                new LinkedHashSet<>(List.of("cats", "dogs")),
                hits,
                docIdToScoreMap);

        // The fish hit is under the minimum for every text, so it has no score.
        assertThat(docIdToScoreMap)
                .containsOnly(entry("1", 0.9), entry("2", 0.95));
        verify(scoringModel, times(1)).scoreAll(anyList(), eq("cats"));
        verify(scoringModel, times(1)).scoreAll(anyList(), eq("dogs"));
    }

    @Test
    void testFailedCallForOneTextKeepsTheOtherTextsScores() {
        final ScoringModel scoringModel = Mockito.mock(ScoringModel.class);
        when(scoringModel.scoreAll(anyList(), eq("cats"))).thenAnswer((final InvocationOnMock invocation) -> {
            final List<TextSegment> segments = invocation.getArgument(0);
            return Response.from(segments.stream()
                    .map(segment -> segment.text().equals("cat pic")
                            ? 0.9
                            : 0.1)
                    .toList());
        });
        when(scoringModel.scoreAll(anyList(), eq("dogs"))).thenThrow(new RuntimeException("model unavailable"));
        final ReRankingContentAggregator aggregator = ReRankingContentAggregator.builder()
                .scoringModel(scoringModel)
                .minScore(0.5)
                .build();
        final List<Content> hits = List.of(
                hit("1", "cat pic"),
                hit("2", "dog pic"));

        final Map<String, Double> docIdToScoreMap = new HashMap<>();
        final ScoringOutcome outcome = ElasticSearchTaskHandler.scoreAgainstEveryText(aggregator,
                new LinkedHashSet<>(List.of("dogs", "cats")),
                hits,
                docIdToScoreMap);

        assertThat(docIdToScoreMap)
                .containsOnly(entry("1", 0.9));
        // The dog hit might have scored for "dogs", so the minimum must not cut it.
        assertThat(outcome.notScoredDocIds())
                .containsOnly("2");
        assertThat(outcome.firstProblem())
                .isEqualTo("model unavailable");
    }

    @Test
    void testNoFailureLeavesNothingUnscored() {
        final ScoringModel scoringModel = Mockito.mock(ScoringModel.class);
        when(scoringModel.scoreAll(anyList(), anyString())).thenAnswer((final InvocationOnMock invocation) -> {
            final List<TextSegment> segments = invocation.getArgument(0);
            return Response.from(segments.stream().map(segment -> 0.1).toList());
        });
        final ReRankingContentAggregator aggregator = ReRankingContentAggregator.builder()
                .scoringModel(scoringModel)
                .minScore(0.5)
                .build();

        final ScoringOutcome outcome = ElasticSearchTaskHandler.scoreAgainstEveryText(aggregator,
                Set.of("cats"),
                List.of(hit("1", "fish pic")),
                new HashMap<>());

        assertThat(outcome.notScoredDocIds())
                .isEmpty();
        assertThat(outcome.firstProblem())
                .isNull();
    }

    @Test
    void testHitsAreSentInCallsOfTheBatchLimit() {
        final int limit = DenseVectorFieldConfig.MAX_RERANK_BATCH_SIZE;
        final ScoringModel scoringModel = Mockito.mock(ScoringModel.class);
        when(scoringModel.scoreAll(anyList(), anyString())).thenAnswer((final InvocationOnMock invocation) -> {
            final List<TextSegment> segments = invocation.getArgument(0);
            return Response.from(segments.stream().map(segment -> 0.9).toList());
        });
        final ReRankingContentAggregator aggregator = ReRankingContentAggregator.builder()
                .scoringModel(scoringModel)
                .minScore(0.5)
                .build();
        final List<Content> hits = IntStream.range(0, limit + 5)
                .mapToObj(i -> hit(String.valueOf(i), "pic " + i))
                .toList();

        final Map<String, Double> docIdToScoreMap = new HashMap<>();
        ElasticSearchTaskHandler.scoreAgainstEveryText(aggregator, Set.of("cats"), hits, docIdToScoreMap);

        assertThat(docIdToScoreMap)
                .hasSize(limit + 5);
        final ArgumentCaptor<List<TextSegment>> captor = ArgumentCaptor.captor();
        verify(scoringModel, times(2)).scoreAll(captor.capture(), eq("cats"));
        assertThat(captor.getAllValues())
                .extracting(List::size)
                .containsExactly(limit, 5);
    }

    @Test
    void testScoreMinimumKeepsItsDecimalValue() {
        // 0.8F widened directly is 0.800000011920929, which would leave out a score of 0.8.
        assertThat(ElasticSearchTaskHandler.toMinScore(0.8F))
                .isEqualTo(0.8);
        assertThat(ElasticSearchTaskHandler.toMinScore(0F))
                .isEqualTo(0.0);
    }

    @Test
    void testSecondVectorFieldForTheSameScoreFieldIsLeftOut() {
        final ErrorConsumerImpl errorConsumer = new ErrorConsumerImpl();
        final Map<String, Set<String>> knnFieldQueries = new LinkedHashMap<>();
        knnFieldQueries.put("doc.vecA", Set.of("x"));
        knnFieldQueries.put("doc.vecB", Set.of("y"));
        knnFieldQueries.put("other.vec", Set.of("z"));

        final RerankPlan plan = ElasticSearchTaskHandler.planRerank(knnFieldQueries, ".text", ".score",
                errorConsumer);

        assertThat(plan.rerankTargets())
                .containsExactly(entry("doc.score", "doc.vecA"), entry("other.score", "other.vec"));
        assertThat(plan.leftOutVectorFields())
                .containsOnly("doc.vecB");
        assertThat(errorConsumer.getErrorMessages())
                .singleElement()
                .extracting(ErrorMessage::getMessage)
                .asString()
                .contains("'doc.vecB' will not be reranked")
                .contains("'doc.vecA'");
    }

    @Test
    void testVectorFieldNotInAnObjectIsLeftOut() {
        final ErrorConsumerImpl errorConsumer = new ErrorConsumerImpl();
        final Map<String, Set<String>> knnFieldQueries = new LinkedHashMap<>();
        knnFieldQueries.put("vec1", Set.of("x"));
        knnFieldQueries.put("vec2", Set.of("y"));

        final RerankPlan plan = ElasticSearchTaskHandler.planRerank(knnFieldQueries, ".text", ".score",
                errorConsumer);

        assertThat(plan.rerankTargets())
                .isEmpty();
        assertThat(plan.leftOutVectorFields())
                .containsOnly("vec1", "vec2");
        assertThat(errorConsumer.getErrorMessages())
                .extracting(ErrorMessage::getMessage)
                .hasSize(2)
                .allSatisfy(message -> assertThat(message)
                        .contains("is not inside an object")
                        .doesNotContain("null"));
    }

    @Test
    void testVectorFieldWithTooManyTextsIsLeftOut() {
        final ErrorConsumerImpl errorConsumer = new ErrorConsumerImpl();
        final Set<String> texts = IntStream.rangeClosed(1, ElasticSearchTaskHandler.MAX_RERANK_TEXTS + 1)
                .mapToObj(String::valueOf)
                .collect(Collectors.toSet());
        final Map<String, Set<String>> knnFieldQueries = new LinkedHashMap<>();
        knnFieldQueries.put("doc.vecA", texts);
        knnFieldQueries.put("doc.vecB", Set.of("y"));

        final RerankPlan plan = ElasticSearchTaskHandler.planRerank(knnFieldQueries, ".text", ".score",
                errorConsumer);

        // The left out field does not take the score field, so the other field is reranked.
        assertThat(plan.rerankTargets())
                .containsExactly(entry("doc.score", "doc.vecB"));
        assertThat(plan.leftOutVectorFields())
                .containsOnly("doc.vecA");
        assertThat(errorConsumer.getErrorMessages())
                .singleElement()
                .extracting(ErrorMessage::getMessage)
                .asString()
                .contains("At most " + ElasticSearchTaskHandler.MAX_RERANK_TEXTS);
    }

    @Test
    void testOnlyHitsInAFailedCallAreLeftUnscored() {
        final int limit = DenseVectorFieldConfig.MAX_RERANK_BATCH_SIZE;
        final ScoringModel scoringModel = Mockito.mock(ScoringModel.class);
        // The first call of 200 works, and every hit in it is below the minimum. The second fails.
        when(scoringModel.scoreAll(anyList(), anyString()))
                .thenAnswer((final InvocationOnMock invocation) -> {
                    final List<TextSegment> segments = invocation.getArgument(0);
                    return Response.from(segments.stream().map(segment -> 0.1).toList());
                })
                .thenThrow(new RuntimeException("model unavailable"));
        final ReRankingContentAggregator aggregator = ReRankingContentAggregator.builder()
                .scoringModel(scoringModel)
                .minScore(0.5)
                .build();
        final List<Content> hits = IntStream.range(0, limit + 5)
                .mapToObj(i -> hit(String.valueOf(i), "pic " + i))
                .toList();

        final ScoringOutcome outcome = ElasticSearchTaskHandler.scoreAgainstEveryText(aggregator,
                Set.of("cats"),
                hits,
                new HashMap<>());

        // The hits in the first call were scored, below the minimum, so the minimum still cuts them.
        assertThat(outcome.notScoredDocIds())
                .containsExactlyInAnyOrderElementsOf(IntStream.range(limit, limit + 5)
                        .mapToObj(String::valueOf)
                        .toList());
        assertThat(outcome.firstProblem())
                .isEqualTo("model unavailable");
    }

    @Test
    void testHitInAFailedCallForOneTextButScoredForAnotherIsNotUnscored() {
        final ScoringModel scoringModel = Mockito.mock(ScoringModel.class);
        when(scoringModel.scoreAll(anyList(), eq("cats"))).thenThrow(new RuntimeException("model unavailable"));
        when(scoringModel.scoreAll(anyList(), eq("dogs"))).thenAnswer((final InvocationOnMock invocation) -> {
            final List<TextSegment> segments = invocation.getArgument(0);
            return Response.from(segments.stream().map(segment -> 0.9).toList());
        });
        final ReRankingContentAggregator aggregator = ReRankingContentAggregator.builder()
                .scoringModel(scoringModel)
                .minScore(0.5)
                .build();

        final Map<String, Double> docIdToScoreMap = new HashMap<>();
        final ScoringOutcome outcome = ElasticSearchTaskHandler.scoreAgainstEveryText(aggregator,
                new LinkedHashSet<>(List.of("cats", "dogs")),
                List.of(hit("1", "dog pic")),
                docIdToScoreMap);

        assertThat(docIdToScoreMap)
                .containsOnly(entry("1", 0.9));
        assertThat(outcome.notScoredDocIds())
                .isEmpty();
    }

    @Test
    void testStoppedSearchIsPassedOnNotTreatedAsAFailedCall() {
        final ContentAggregator aggregator = Mockito.mock(ContentAggregator.class);
        when(aggregator.aggregate(Mockito.any())).thenThrow(new TaskTerminatedException());

        assertThatThrownBy(() -> ElasticSearchTaskHandler.scoreAgainstEveryText(aggregator,
                new LinkedHashSet<>(List.of("cats", "dogs")),
                List.of(hit("1", "cat pic")),
                new HashMap<>()))
                .isInstanceOf(TaskTerminatedException.class);
        verify(aggregator, times(1)).aggregate(Mockito.any());
    }

    @Test
    void testHitFoundByARerankedVectorAndBelowTheMinimumIsCut() {
        assertThat(isCut("1", Set.of(knnName(VECTOR_FIELD)), Set.of(), Set.of()))
                .isTrue();
    }

    @Test
    void testHitFoundByARerankedVectorAndScoredIsKept() {
        assertThat(isCut("1", Set.of(knnName(VECTOR_FIELD)), Set.of(), Map.of("1", 0.9), Set.of()))
                .isFalse();
    }

    @Test
    void testHitMatchedOnlyByAPlainTermIsKept() {
        // feed = x OR vec = cats, where the hit matched only feed = x.
        assertThat(isCut("1", Set.of(), Set.of(), Set.of()))
                .isFalse();
    }

    @Test
    void testHitFoundByALeftOutVectorIsKept() {
        // The other vector field had too many texts to rerank.
        assertThat(isCut("1", Set.of(knnName(VECTOR_FIELD), knnName(OTHER_VECTOR_FIELD)),
                Set.of(OTHER_VECTOR_FIELD), Set.of()))
                .isFalse();
    }

    @Test
    void testHitNotScoredIsKept() {
        // It had no rerank text, or a failed call left it unscored.
        assertThat(isCut("1", Set.of(knnName(VECTOR_FIELD)), Set.of(), Set.of("1")))
                .isFalse();
    }

    @Test
    void testHitWithNoTextForAnotherFieldIsStillCutByTheFieldThatFoundIt() {
        // vec = x OR other_vec = y. Only vec found the hit, and it scored below the minimum there.
        // It has no text for other_vec, but other_vec did not find it, so that does not save it.
        assertThat(ElasticSearchTaskHandler.isCutByScoreMinimum("1",
                Set.of(knnName(VECTOR_FIELD)),
                Map.of(VECTOR_FIELD, new FieldScores(Map.of(), Set.of()),
                        OTHER_VECTOR_FIELD, new FieldScores(Map.of(), Set.of("1"))),
                Set.of()))
                .isTrue();
    }

    @Test
    void testHitEitherFieldFoundIsKeptIfOneCouldNotScoreIt() {
        assertThat(ElasticSearchTaskHandler.isCutByScoreMinimum("1",
                Set.of(knnName(VECTOR_FIELD), knnName(OTHER_VECTOR_FIELD)),
                Map.of(VECTOR_FIELD, new FieldScores(Map.of(), Set.of()),
                        OTHER_VECTOR_FIELD, new FieldScores(Map.of(), Set.of("1"))),
                Set.of()))
                .isFalse();
    }

    @Test
    void testHitScoredByAnotherFieldIsKept() {
        assertThat(ElasticSearchTaskHandler.isCutByScoreMinimum("1",
                Set.of(knnName(VECTOR_FIELD)),
                Map.of(VECTOR_FIELD, new FieldScores(Map.of(), Set.of()),
                        OTHER_VECTOR_FIELD, new FieldScores(Map.of("1", 0.9), Set.of())),
                Set.of()))
                .isFalse();
    }

    @Test
    void testHitWithNoIdIsKept() {
        assertThat(isCut(null, Set.of(knnName(VECTOR_FIELD)), Set.of(), Set.of()))
                .isFalse();
    }

    @Test
    void testScrollIsClearedWhenTheSearchIsStopped() throws IOException {
        final ElasticsearchClient elasticClient = Mockito.mock(ElasticsearchClient.class);
        final AtomicBoolean interruptedDuringClear = new AtomicBoolean(true);
        when(elasticClient.clearScroll(any(Function.class))).thenAnswer(invocation -> {
            interruptedDuringClear.set(Thread.currentThread().isInterrupted());
            return null;
        });

        Thread.currentThread().interrupt();
        try {
            ElasticSearchTaskHandler.clearScrollQuietly(elasticClient, "scroll-1");

            // The stop is still seen by the code after the clear.
            assertThat(Thread.currentThread().isInterrupted())
                    .isTrue();
        } finally {
            // Clear the flag so it does not leak into other tests.
            Thread.interrupted();
        }
        verify(elasticClient).clearScroll(any(Function.class));
        // The request is sent without the interrupt, which would make the client give up at once.
        assertThat(interruptedDuringClear.get())
                .isFalse();
    }

    @Test
    void testFailedScrollClearIsNotPassedOn() throws IOException {
        final ElasticsearchClient elasticClient = Mockito.mock(ElasticsearchClient.class);
        when(elasticClient.clearScroll(any(Function.class))).thenThrow(new IOException("cluster gone"));

        ElasticSearchTaskHandler.clearScrollQuietly(elasticClient, "scroll-1");

        verify(elasticClient).clearScroll(any(Function.class));
        assertThat(Thread.currentThread().isInterrupted())
                .isFalse();
    }

    @Test
    void testNoScrollIsNotCleared() {
        final ElasticsearchClient elasticClient = Mockito.mock(ElasticsearchClient.class);

        ElasticSearchTaskHandler.clearScrollQuietly(elasticClient, null);

        Mockito.verifyNoInteractions(elasticClient);
    }

    private static boolean isCut(final String docId,
                                 final Set<String> matchedQueryNames,
                                 final Set<String> leftOutVectorFields,
                                 final Set<String> notScoredDocIds) {
        return isCut(docId, matchedQueryNames, leftOutVectorFields, Map.of(), notScoredDocIds);
    }

    private static boolean isCut(final String docId,
                                 final Set<String> matchedQueryNames,
                                 final Set<String> leftOutVectorFields,
                                 final Map<String, Double> scores,
                                 final Set<String> notScoredDocIds) {
        return ElasticSearchTaskHandler.isCutByScoreMinimum(docId,
                matchedQueryNames,
                Map.of(VECTOR_FIELD, new FieldScores(scores, notScoredDocIds)),
                leftOutVectorFields);
    }

    private static String knnName(final String vectorField) {
        return SearchExpressionQueryBuilder.getKnnQueryName(vectorField);
    }

    private static Content hit(final String id, final String text) {
        return Content.from(TextSegment.from(text, Metadata.from("id", id)));
    }
}
