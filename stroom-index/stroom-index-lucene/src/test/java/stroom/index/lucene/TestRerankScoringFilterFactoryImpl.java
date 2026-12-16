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
import stroom.ai.api.OpenAIModelStore;
import stroom.dictionary.api.WordListProvider;
import stroom.docref.DocRef;
import stroom.index.shared.LuceneIndexField;
import stroom.openai.shared.OpenAIModelDoc;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.DenseVectorFieldConfig;
import stroom.query.api.datasource.DenseVectorFieldConfig.RerankModelType;
import stroom.query.api.datasource.FieldType;
import stroom.query.common.v2.ErrorConsumerImpl;
import stroom.query.common.v2.IndexFieldCache;
import stroom.query.common.v2.RerankScoringFilter;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDouble;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValString;
import stroom.query.language.functions.ValuesConsumer;
import stroom.util.shared.ErrorMessage;
import stroom.util.shared.Severity;

import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.model.scoring.ScoringModel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TestRerankScoringFilterFactoryImpl {

    private static final String SCORE_FIELD_SUFFIX = "__rerank_score";
    private static final String VALUE_FIELD_SUFFIX = "__rerank_value";
    private static final String VECTOR_FIELD = "myVector";
    private static final DocRef INDEX_DOC_REF = DocRef.builder()
            .type("Index")
            .uuid("test-uuid")
            .name("Test Index")
            .build();
    private static final DocRef DICTIONARY = new DocRef("Dictionary", "dictionary", "dictionary");

    @Mock
    private IndexFieldCache mockIndexFieldCache;
    @Mock
    private OpenAIModelStore mockOpenAIModelStore;
    @Mock
    private AiService mockAiService;
    @Mock
    private ValuesConsumer mockValuesConsumer;
    @Mock
    private WordListProvider mockWordListProvider;

    private RerankScoringFilterFactoryImpl factory;
    private ErrorConsumerImpl errorConsumer;

    @BeforeEach
    void setUp() {
        factory = new RerankScoringFilterFactoryImpl(
                mockIndexFieldCache, mockOpenAIModelStore, mockAiService, mockWordListProvider);
        errorConsumer = new ErrorConsumerImpl();
    }

    @Test
    void testNoDenseVectorFields_noFilterAndNoError() {
        final Optional<RerankScoringFilter> result = create(fieldIndex("Feed", "EventTime"));

        assertThat(result).isEmpty();
        assertThat(errorMessages()).isEmpty();
        verifyNoInteractions(mockIndexFieldCache);
    }

    @Test
    void testValueFieldWithoutScoreField_isIgnoredSilently() {
        // The value field is populated by extraction, not by this filter, so selecting it on its
        // own needs no reranking and must not be reported as a problem.
        final Optional<RerankScoringFilter> result =
                create(fieldIndex(VECTOR_FIELD + VALUE_FIELD_SUFFIX));

        assertThat(result).isEmpty();
        assertThat(errorMessages()).isEmpty();
    }

    @Test
    void testScoreFieldWithoutValueField_reportsAUsefulError() {
        // Only this filter ever populates a score field, so without a value field to rerank the
        // column can never be filled in. Staying silent would leave the user with an empty column
        // and no explanation, which is what issue #5773 was about.
        final Optional<RerankScoringFilter> result =
                create(fieldIndex(VECTOR_FIELD + SCORE_FIELD_SUFFIX));

        assertThat(result).isEmpty();
        assertThat(errorMessages()).hasSize(1);

        final String message = errorMessages().getFirst();
        assertThat(message)
                .describedAs("The message must name both the offending field and the missing one")
                .contains(VECTOR_FIELD + SCORE_FIELD_SUFFIX)
                .contains(VECTOR_FIELD + VALUE_FIELD_SUFFIX);
        assertThat(message)
                .describedAs("The message must not be a raw NullPointerException")
                .doesNotContain("null");
    }

    @Test
    void testScoreFieldWithoutValueField_errorNamesTheRightFieldWhenOthersArePresent() {
        final Optional<RerankScoringFilter> result = create(fieldIndex(
                "Feed",
                "otherVector" + VALUE_FIELD_SUFFIX,
                VECTOR_FIELD + SCORE_FIELD_SUFFIX));

        assertThat(result).isEmpty();
        assertThat(errorMessages()).hasSize(1);
        assertThat(errorMessages().getFirst())
                .contains(VECTOR_FIELD + SCORE_FIELD_SUFFIX)
                .doesNotContain("otherVector");
    }

    @Test
    void testCompletePair_isChosenOverAnIncompleteOne() {
        // A complete pair must be chosen even when an incomplete value-only field comes first.
        // Reaching the index field lookup proves the pair was selected; the lookup returns null
        // here so we can assert on which field name it went looking for.
        final Optional<RerankScoringFilter> result = create(fieldIndex(
                "otherVector" + VALUE_FIELD_SUFFIX,
                VECTOR_FIELD + VALUE_FIELD_SUFFIX,
                VECTOR_FIELD + SCORE_FIELD_SUFFIX));

        assertThat(result).isEmpty();
        assertThat(errorMessages()).hasSize(1);
        assertThat(errorMessages().getFirst())
                .describedAs("Should have gone on to look up the complete pair's vector field")
                .contains("Unable to find dense vector field")
                .contains(VECTOR_FIELD);
    }

    @Test
    void testStrayScoreFieldDoesNotStopAValidPairBeingReranked() {
        // A leftover score-only column for one field must not disable reranking for another field
        // that is properly specified. Reaching the index field lookup proves we still went on to
        // rerank the good pair, and the stray is reported alongside it rather than aborting.
        final Optional<RerankScoringFilter> result = create(fieldIndex(
                VECTOR_FIELD + VALUE_FIELD_SUFFIX,
                VECTOR_FIELD + SCORE_FIELD_SUFFIX,
                "strayVector" + SCORE_FIELD_SUFFIX));

        assertThat(result).isEmpty();
        assertThat(errorMessages())
                .describedAs("Expected the stray to be reported and the good pair still attempted")
                .hasSize(2);
        assertThat(errorMessages())
                .anySatisfy(message -> assertThat(message)
                        .contains("strayVector" + SCORE_FIELD_SUFFIX)
                        .contains("strayVector" + VALUE_FIELD_SUFFIX));
        assertThat(errorMessages())
                .anySatisfy(message -> assertThat(message)
                        .contains("Unable to find dense vector field")
                        .contains(VECTOR_FIELD));
    }

    @Test
    void testTwoCompletePairs_firstDeclaredWinsAndTheOtherIsReported() {
        // Only one dense vector field can be reranked per query. Which one wins must not depend on
        // hash ordering, and the one that loses must be reported rather than silently left empty.
        final Optional<RerankScoringFilter> result = create(fieldIndex(
                "aaaVector" + VALUE_FIELD_SUFFIX,
                "aaaVector" + SCORE_FIELD_SUFFIX,
                "zzzVector" + VALUE_FIELD_SUFFIX,
                "zzzVector" + SCORE_FIELD_SUFFIX));

        assertThat(result).isEmpty();
        assertThat(errorMessages()).hasSize(2);
        assertThat(errorMessages())
                .describedAs("The first declared pair must be the one that is reranked")
                .anySatisfy(message -> assertThat(message)
                        .contains("Unable to find dense vector field")
                        .contains("aaaVector"));
        assertThat(errorMessages())
                .describedAs("The pair that was not used must be named")
                .anySatisfy(message -> assertThat(message)
                        .contains("zzzVector" + SCORE_FIELD_SUFFIX)
                        .contains("will not be scored"));
    }

    @Test
    void testEachRowKeepsItsHighestScoreOverEveryVectorText() {
        // v = cats OR v in dictionary (dogs, blank, cats), with a NOT and a disabled term that must
        // not be used as rerank texts.
        final ExpressionOperator expression = ExpressionOperator.builder()
                .op(Op.OR)
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "cats")
                .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, DICTIONARY)
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addTerm(VECTOR_FIELD, Condition.EQUALS, "birds")
                        .build())
                .addTerm(ExpressionTerm.builder()
                        .field(VECTOR_FIELD)
                        .condition(Condition.EQUALS)
                        .value("fish")
                        .enabled(false)
                        .build())
                .build();
        when(mockWordListProvider.getWords(DICTIONARY)).thenReturn(new String[]{"dogs", " ", "cats"});

        // Scores for each text, by query.
        final Map<String, Map<String, Double>> scores = Map.of(
                "cats", Map.of("cat pic", 0.9, "dog pic", 0.6, "fish pic", 0.1),
                "dogs", Map.of("cat pic", 0.2, "dog pic", 0.95, "fish pic", 0.3));
        final ScoringModel scoringModel = mockScoringModel(scores);

        final List<Val[]> output = new ArrayList<>();
        final FieldIndex fieldIndex = fieldIndex(VECTOR_FIELD + VALUE_FIELD_SUFFIX, VECTOR_FIELD + SCORE_FIELD_SUFFIX);
        final RerankScoringFilter filter = factory.create(INDEX_DOC_REF, expression, fieldIndex, output::add,
                errorConsumer).orElseThrow();
        for (final String value : List.of("cat pic", "dog pic", "fish pic")) {
            filter.accept(new Val[]{ValString.create(value), null});
        }
        filter.close();

        assertThat(errorMessages())
                .isEmpty();
        assertThat(output)
                .extracting(values -> values[0].toString(), values -> values[1])
                .containsExactlyInAnyOrder(
                        tuple("cat pic", ValDouble.create(0.9)),
                        tuple("dog pic", ValDouble.create(0.95)),
                        // Under the minimum score for every text.
                        tuple("fish pic", ValNull.INSTANCE));
        // One call per text, and none for the negated or disabled terms.
        verify(scoringModel, times(1)).scoreAll(anyList(), eq("cats"));
        verify(scoringModel, times(1)).scoreAll(anyList(), eq("dogs"));
        verify(scoringModel, times(2)).scoreAll(anyList(), anyString());
    }

    @Test
    void testNotEqualsInsideNotIsReranked() {
        // The two negations cancel, so it finds rows to rank. A plain `!=` does not.
        final ExpressionOperator expression = ExpressionOperator.builder()
                .op(Op.OR)
                .addOperator(ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addTerm(VECTOR_FIELD, Condition.NOT_EQUALS, "cats")
                        .build())
                .addTerm(VECTOR_FIELD, Condition.NOT_EQUALS, "dogs")
                .build();
        final ScoringModel scoringModel = mockScoringModel(Map.of(
                "cats", Map.of("cat pic", 0.9)));

        final List<Val[]> output = new ArrayList<>();
        final FieldIndex fieldIndex = fieldIndex(VECTOR_FIELD + VALUE_FIELD_SUFFIX, VECTOR_FIELD + SCORE_FIELD_SUFFIX);
        final RerankScoringFilter filter = factory.create(INDEX_DOC_REF, expression, fieldIndex, output::add,
                errorConsumer).orElseThrow();
        filter.accept(new Val[]{ValString.create("cat pic"), null});
        filter.close();

        verify(scoringModel, times(1)).scoreAll(anyList(), eq("cats"));
        verify(scoringModel, times(1)).scoreAll(anyList(), anyString());
    }

    @Test
    void testMoreTextsThanTheLimitAreNotRerankedAndTheUserIsWarned() {
        final ScoringModel scoringModel = mockScoringModel(Map.of());
        final String[] lines = IntStream.rangeClosed(0, RerankScoringFilterFactoryImpl.MAX_RERANK_TEXTS)
                .mapToObj(i -> "text " + i)
                .toArray(String[]::new);
        when(mockWordListProvider.getWords(DICTIONARY)).thenReturn(lines);
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addDocRefTerm(VECTOR_FIELD, Condition.IN_DICTIONARY, DICTIONARY)
                .build();

        final Optional<RerankScoringFilter> result = factory.create(INDEX_DOC_REF,
                expression,
                fieldIndex(VECTOR_FIELD + VALUE_FIELD_SUFFIX, VECTOR_FIELD + SCORE_FIELD_SUFFIX),
                mockValuesConsumer,
                errorConsumer);

        assertThat(result)
                .isEmpty();
        assertThat(errorMessages())
                .singleElement()
                .asString()
                .contains(lines.length + " texts")
                .contains("will not be scored");
        verifyNoInteractions(scoringModel);
    }

    @Test
    void testNoVectorTextOnFieldIsReported() {
        mockScoringModel(Map.of());
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, " ")
                .build();

        final Optional<RerankScoringFilter> result = factory.create(INDEX_DOC_REF,
                expression,
                fieldIndex(VECTOR_FIELD + VALUE_FIELD_SUFFIX, VECTOR_FIELD + SCORE_FIELD_SUFFIX),
                mockValuesConsumer,
                errorConsumer);

        assertThat(result)
                .isEmpty();
        assertThat(errorMessages())
                .singleElement()
                .asString()
                .contains("Unable to get vector query term value");
    }

    @Test
    void testEqualsStarAloneHasNoTextToRankAgainstAndTheUserIsWarned() {
        // `= *` finds every row with a vector, so ranking against "*" would send them all to the model.
        // The query is valid, so a warning rather than an error.
        final ScoringModel scoringModel = mockScoringModel(Map.of());
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "*")
                .addTerm("feed", Condition.EQUALS, "x")
                .build();

        final Optional<RerankScoringFilter> result = factory.create(INDEX_DOC_REF,
                expression,
                fieldIndex(VECTOR_FIELD + VALUE_FIELD_SUFFIX, VECTOR_FIELD + SCORE_FIELD_SUFFIX),
                mockValuesConsumer,
                errorConsumer);

        assertThat(result)
                .isEmpty();
        assertThat(errorConsumer.getErrorMessages())
                .singleElement()
                .satisfies(message -> {
                    assertThat(message.getSeverity())
                            .isEqualTo(Severity.WARNING);
                    assertThat(message.getMessage())
                            .contains("only tests whether vector field '" + VECTOR_FIELD + "' has a value");
                });
        verifyNoInteractions(scoringModel);
    }

    @Test
    void testEqualsStarBesideAVectorTermIsNotARerankText() {
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "cats")
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "*")
                .build();
        final ScoringModel scoringModel = mockScoringModel(Map.of(
                "cats", Map.of("cat pic", 0.9)));

        final List<Val[]> output = new ArrayList<>();
        final RerankScoringFilter filter = factory.create(INDEX_DOC_REF,
                expression,
                fieldIndex(VECTOR_FIELD + VALUE_FIELD_SUFFIX, VECTOR_FIELD + SCORE_FIELD_SUFFIX),
                output::add,
                errorConsumer).orElseThrow();
        filter.accept(new Val[]{ValString.create("cat pic"), null});
        filter.close();

        assertThat(output)
                .extracting(values -> values[1])
                .containsExactly(ValDouble.create(0.9));
        verify(scoringModel, times(1)).scoreAll(anyList(), anyString());
        verify(scoringModel).scoreAll(anyList(), eq("cats"));
    }

    @Test
    void testFailedCallStillPassesEveryRowOnAndTellsTheUserOnce() {
        final ScoringModel scoringModel = mockScoringModel(Map.of(), 10);
        when(scoringModel.scoreAll(anyList(), anyString())).thenThrow(new RuntimeException("model unavailable"));
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "cats")
                .build();

        final List<Val[]> output = new ArrayList<>();
        final RerankScoringFilter filter = createFilter(expression, output);
        // A full batch of 10 is scored as it fills, and the last 2 when the filter closes.
        for (int i = 0; i < 12; i++) {
            filter.accept(new Val[]{ValString.create("pic " + i), null});
        }
        filter.close();

        assertThat(output)
                .hasSize(12)
                .allSatisfy(values -> assertThat(values[1]).isEqualTo(ValNull.INSTANCE));
        assertThat(errorConsumer.getErrorMessages())
                .singleElement()
                .satisfies(message -> {
                    assertThat(message.getSeverity())
                            .isEqualTo(Severity.WARNING);
                    assertThat(message.getMessage())
                            .contains("'" + VECTOR_FIELD + SCORE_FIELD_SUFFIX + "'")
                            .contains("12 of 12 rows have no rerank score")
                            .contains("(2 of 2 calls)")
                            .contains("model unavailable");
                });
    }

    @Test
    void testInterruptedCallStopsScoringAndIsNotReportedAsAFailure() {
        final ScoringModel scoringModel = mockScoringModel(Map.of(), 10);
        when(scoringModel.scoreAll(anyList(), anyString())).thenAnswer(invocation -> {
            Thread.currentThread().interrupt();
            throw new RuntimeException("interrupted");
        });
        final ExpressionOperator expression = ExpressionOperator.builder()
                .op(Op.OR)
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "cats")
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "dogs")
                .build();

        final List<Val[]> output = new ArrayList<>();
        final RerankScoringFilter filter = createFilter(expression, output);
        filter.accept(new Val[]{ValString.create("cat pic"), null});
        try {
            assertThatThrownBy(filter::close)
                    .hasMessage("interrupted");
        } finally {
            // Clear the flag so it does not leak into other tests.
            Thread.interrupted();
        }

        // The second text is not sent, and the model is not blamed.
        verify(scoringModel, times(1)).scoreAll(anyList(), anyString());
        assertThat(errorMessages())
                .isEmpty();
    }

    @Test
    void testFailureForOneTextKeepsTheOtherTextsScores() {
        final ScoringModel scoringModel = mockScoringModel(Map.of(
                "cats", Map.of("cat pic", 0.9, "dog pic", 0.6)), 10);
        when(scoringModel.scoreAll(anyList(), eq("dogs"))).thenThrow(new RuntimeException("model unavailable"));
        final ExpressionOperator expression = ExpressionOperator.builder()
                .op(Op.OR)
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "cats")
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "dogs")
                .build();

        final List<Val[]> output = new ArrayList<>();
        final RerankScoringFilter filter = createFilter(expression, output);
        filter.accept(new Val[]{ValString.create("cat pic"), null});
        filter.accept(new Val[]{ValString.create("dog pic"), null});
        filter.accept(new Val[]{ValString.create("fish pic"), null});
        filter.close();

        assertThat(output)
                .extracting(values -> values[0].toString(), values -> values[1])
                .containsExactly(
                        tuple("cat pic", ValDouble.create(0.9)),
                        tuple("dog pic", ValDouble.create(0.6)),
                        tuple("fish pic", ValNull.INSTANCE));
        // Only the fish row has no score, and the failed call might have given it one.
        assertThat(errorMessages())
                .singleElement()
                .asString()
                .contains("1 of 3 rows have no rerank score")
                .contains("(1 of 2 calls)");
    }

    @Test
    void testRowsBelowTheMinimumAreNotAFailure() {
        mockScoringModel(Map.of("cats", Map.of("cat pic", 0.9, "fish pic", 0.1)), 10);
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "cats")
                .build();

        final List<Val[]> output = new ArrayList<>();
        final RerankScoringFilter filter = createFilter(expression, output);
        filter.accept(new Val[]{ValString.create("cat pic"), null});
        filter.accept(new Val[]{ValString.create("fish pic"), null});
        filter.close();

        assertThat(output)
                .extracting(values -> values[1])
                .containsExactly(ValDouble.create(0.9), ValNull.INSTANCE);
        assertThat(errorMessages())
                .isEmpty();
    }

    @Test
    void testRowWithNoValueToRankIsPassedOnUnscored() {
        final ScoringModel scoringModel = mockScoringModel(Map.of("cats", Map.of("cat pic", 0.9)), 10);
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "cats")
                .build();

        final List<Val[]> output = new ArrayList<>();
        final RerankScoringFilter filter = createFilter(expression, output);
        filter.accept(new Val[]{null, null});
        filter.accept(new Val[]{ValString.create("cat pic"), null});
        filter.close();

        assertThat(output)
                .extracting(values -> values[1])
                .containsExactly(ValNull.INSTANCE, ValDouble.create(0.9));
        assertThat(errorMessages())
                .isEmpty();
        verify(scoringModel, times(1)).scoreAll(anyList(), anyString());
    }

    @Test
    void testSavedBatchSizeOverTheLimitIsSentInCallsOfTheLimit() {
        final int limit = DenseVectorFieldConfig.MAX_RERANK_BATCH_SIZE;
        final ScoringModel scoringModel = mockScoringModel(Map.of("cats", Map.of()), 1000);
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "cats")
                .build();

        final List<Val[]> output = new ArrayList<>();
        final RerankScoringFilter filter = createFilter(expression, output);
        final int rowCount = limit * 2 + 50;
        for (int i = 0; i < rowCount; i++) {
            filter.accept(new Val[]{ValString.create("pic " + i), null});
        }
        filter.close();

        assertThat(output)
                .hasSize(rowCount);
        final ArgumentCaptor<List<TextSegment>> captor = ArgumentCaptor.captor();
        verify(scoringModel, times(3)).scoreAll(captor.capture(), eq("cats"));
        assertThat(captor.getAllValues())
                .extracting(List::size)
                .containsExactly(limit, limit, 50);
    }

    @Test
    void testOpenAiScoresThatWereReadAreKeptWhenOthersAreMissing() {
        final ChatModel chatModel = mockChatModel();
        // The first call scores only the first text, and the retry scores nothing.
        when(chatModel.chat(anyString()))
                .thenReturn("[{\"id\": 1, \"score\": 0.8}]")
                .thenReturn("not json");
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "cats")
                .build();

        final List<Val[]> output = new ArrayList<>();
        final RerankScoringFilter filter = createFilter(expression, output);
        filter.accept(new Val[]{ValString.create("cat pic"), null});
        filter.accept(new Val[]{ValString.create("dog pic"), null});
        filter.close();

        assertThat(output)
                .extracting(values -> values[0].toString(), values -> values[1])
                .containsExactly(
                        tuple("cat pic", ValDouble.create(0.8)),
                        tuple("dog pic", ValNull.INSTANCE));
        assertThat(errorMessages())
                .singleElement()
                .asString()
                .contains("1 of 2 rows have no rerank score")
                .contains("'the rerank model'")
                .contains("did not score 1 of 2 texts");
    }

    @Test
    void testScoreMinimumKeepsItsDecimalValue() {
        // 0.8F widened directly is 0.800000011920929, which would leave out a score of 0.8.
        assertThat(RerankScoringFilterFactoryImpl.toMinScore(0.8F))
                .isEqualTo(0.8);
        assertThat(RerankScoringFilterFactoryImpl.toMinScore(0F))
                .isEqualTo(0.0);
    }

    @Test
    void testOpenAiScoreBelowTheMinimumIsLeftEmptyAndIsNotAFailure() {
        final ChatModel chatModel = mockChatModel();
        // The field has the default minimum of 0.8.
        when(chatModel.chat(anyString()))
                .thenReturn("[{\"id\": 1, \"score\": 0.9}, {\"id\": 2, \"score\": 0.2}]");
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(VECTOR_FIELD, Condition.EQUALS, "cats")
                .build();

        final List<Val[]> output = new ArrayList<>();
        final RerankScoringFilter filter = createFilter(expression, output);
        filter.accept(new Val[]{ValString.create("cat pic"), null});
        filter.accept(new Val[]{ValString.create("fish pic"), null});
        filter.close();

        assertThat(output)
                .extracting(values -> values[0].toString(), values -> values[1])
                .containsExactly(
                        tuple("cat pic", ValDouble.create(0.9)),
                        tuple("fish pic", ValNull.INSTANCE));
        assertThat(errorMessages())
                .isEmpty();
        verify(chatModel, times(1)).chat(anyString());
    }

    private RerankScoringFilter createFilter(final ExpressionOperator expression,
                                             final List<Val[]> output) {
        return factory.create(INDEX_DOC_REF,
                expression,
                fieldIndex(VECTOR_FIELD + VALUE_FIELD_SUFFIX, VECTOR_FIELD + SCORE_FIELD_SUFFIX),
                output::add,
                errorConsumer).orElseThrow();
    }

    /// Sets up the vector field with an OpenAI rerank model named "the rerank model".
    private ChatModel mockChatModel() {
        final DocRef rerankModelRef = new DocRef(OpenAIModelDoc.TYPE, "rerank", "rerank");
        when(mockIndexFieldCache.get(INDEX_DOC_REF, VECTOR_FIELD)).thenReturn(LuceneIndexField.builder()
                .fldName(VECTOR_FIELD)
                .fldType(FieldType.DENSE_VECTOR)
                .denseVectorFieldConfig(DenseVectorFieldConfig.builder()
                        .rerankModelRef(rerankModelRef)
                        .rerankModelType(RerankModelType.OPEN_AI)
                        .rerankBatchSize(10)
                        .build())
                .build());
        final OpenAIModelDoc rerankModel = Mockito.mock(OpenAIModelDoc.class);
        when(rerankModel.getName()).thenReturn("the rerank model");
        when(mockOpenAIModelStore.readDocument(rerankModelRef)).thenReturn(rerankModel);
        final ChatModel chatModel = Mockito.mock(ChatModel.class);
        when(mockAiService.getChatModel(rerankModel)).thenReturn(chatModel);
        return chatModel;
    }

    /// Sets up the vector field with a Jina rerank model whose scores come from the map, of query
    /// text to row text to score.
    private ScoringModel mockScoringModel(final Map<String, Map<String, Double>> scores) {
        return mockScoringModel(scores, 10);
    }

    /// Sets up the vector field with a Jina rerank model whose scores come from the map, of query
    /// text to row text to score, and the batch size saved on the field.
    private ScoringModel mockScoringModel(final Map<String, Map<String, Double>> scores,
                                          final int rerankBatchSize) {
        final DocRef rerankModelRef = new DocRef(OpenAIModelDoc.TYPE, "rerank", "rerank");
        when(mockIndexFieldCache.get(INDEX_DOC_REF, VECTOR_FIELD)).thenReturn(LuceneIndexField.builder()
                .fldName(VECTOR_FIELD)
                .fldType(FieldType.DENSE_VECTOR)
                .denseVectorFieldConfig(DenseVectorFieldConfig.builder()
                        .rerankModelRef(rerankModelRef)
                        .rerankModelType(RerankModelType.JINA)
                        .rerankScoreMinimum(0.5F)
                        .rerankBatchSize(rerankBatchSize)
                        .build())
                .build());
        final OpenAIModelDoc rerankModel = Mockito.mock(OpenAIModelDoc.class);
        when(mockOpenAIModelStore.readDocument(rerankModelRef)).thenReturn(rerankModel);

        final ScoringModel scoringModel = Mockito.mock(ScoringModel.class);
        when(scoringModel.scoreAll(anyList(), anyString())).thenAnswer((final InvocationOnMock invocation) -> {
            final List<TextSegment> segments = invocation.getArgument(0);
            final Map<String, Double> queryScores = scores.getOrDefault(invocation.<String>getArgument(1), Map.of());
            return Response.from(segments.stream()
                    .map(segment -> queryScores.getOrDefault(segment.text(), 0.0))
                    .toList());
        });
        when(mockAiService.getJinaScoringModel(rerankModel)).thenReturn(scoringModel);
        return scoringModel;
    }

    private Optional<RerankScoringFilter> create(final FieldIndex fieldIndex) {
        return factory.create(
                INDEX_DOC_REF,
                ExpressionOperator.builder().build(),
                fieldIndex,
                mockValuesConsumer,
                errorConsumer);
    }

    private List<String> errorMessages() {
        return errorConsumer.getErrorMessages()
                .stream()
                .map(ErrorMessage::getMessage)
                .toList();
    }

    private static FieldIndex fieldIndex(final String... fieldNames) {
        final FieldIndex fieldIndex = new FieldIndex();
        for (final String fieldName : fieldNames) {
            fieldIndex.create(fieldName);
        }
        return fieldIndex;
    }
}
