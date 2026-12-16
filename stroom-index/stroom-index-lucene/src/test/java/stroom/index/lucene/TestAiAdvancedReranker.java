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

import stroom.index.lucene.AiAdvancedReranker.ParsedReply;
import stroom.task.api.TaskTerminatedException;
import stroom.util.json.JsonUtil;

import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.ContentMetadata;
import dev.langchain4j.rag.query.Query;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TestAiAdvancedReranker {

    private final ChatModel chatModel = Mockito.mock(ChatModel.class);
    private final AiAdvancedReranker reranker = new AiAdvancedReranker(chatModel, 0.0);

    @Test
    void testScoresAreMatchedByIdNotByPlaceInTheReply() {
        when(chatModel.chat(anyString())).thenReturn("""
                [{"id": 3, "score": 0.3}, {"id": 1, "score": 0.1}, {"id": 2, "score": 0.2}]""");

        final Map<String, Double> scores = scores(reranker.aggregate(request("a", "b", "c")));

        assertThat(scores)
                .containsExactly(entry("a", 0.1), entry("b", 0.2), entry("c", 0.3));
        verify(chatModel, times(1)).chat(anyString());
    }

    @Test
    void testBrokenReplyKeepsTheIntactPairsAndRetriesTheRest() {
        // The faults from issue #6175: a property name with no quotes, and a missing colon.
        when(chatModel.chat(anyString()))
                .thenReturn("""
                        [{"id": 1, "score": 0.9}, {"id": 2, "score": 0.4}, {0: 1}, {"id": 3 "score": 0.7}]""")
                .thenReturn("""
                        [{"id": 1, "score": 0.7}]""");

        final Map<String, Double> scores = scores(reranker.aggregate(request("a", "b", "c")));

        assertThat(scores)
                .containsExactly(entry("a", 0.9), entry("b", 0.4), entry("c", 0.7));
        // The retry asks only about the text that was not scored, with ids from 1 again.
        final List<String> prompts = prompts(2);
        assertThat(documents(prompts.get(1)))
                .containsExactly(entry(1, "c"));
    }

    @Test
    void testTextsStillMissingAfterTheRetryAreReportedWithTheScoresFound() {
        when(chatModel.chat(anyString()))
                .thenReturn("""
                        [{"id": 1, "score": 0.9}]""")
                .thenReturn("[]");

        assertThatThrownBy(() -> reranker.aggregate(request("a", "b", "c")))
                .isInstanceOf(PartialRerankException.class)
                .hasMessageContaining("did not score 2 of 3 texts")
                .satisfies(e -> assertThat(scores(((PartialRerankException) e).getScoredContents()))
                        .containsExactly(entry("a", 0.9)));
        verify(chatModel, times(2)).chat(anyString());
    }

    @Test
    void testFailedCallIsNotRetried() {
        // A model that is down or timing out would most likely fail again, at the same cost.
        when(chatModel.chat(anyString()))
                .thenThrow(new RuntimeException("model unavailable"));

        assertThatThrownBy(() -> reranker.aggregate(request("a", "b")))
                .isInstanceOf(PartialRerankException.class)
                .hasMessageContaining("did not score 2 of 2 texts")
                .hasMessageContaining("model unavailable");
        verify(chatModel, times(1)).chat(anyString());
    }

    @Test
    void testFailedRetryCallStopsTheRetry() {
        final int count = AiAdvancedReranker.RETRY_SPLIT_SIZE + 2;
        when(chatModel.chat(anyString()))
                .thenReturn("[]")
                .thenThrow(new RuntimeException("model unavailable"));

        assertThatThrownBy(() -> reranker.aggregate(request(texts(count))))
                .isInstanceOf(PartialRerankException.class);

        // The second half is not sent after the first half's call fails.
        verify(chatModel, times(2)).chat(anyString());
    }

    @Test
    void testInterruptedCallIsPassedOn() {
        when(chatModel.chat(anyString())).thenAnswer(invocation -> {
            Thread.currentThread().interrupt();
            throw new RuntimeException("interrupted");
        });

        try {
            assertThatThrownBy(() -> reranker.aggregate(request("a")))
                    .isNotInstanceOf(PartialRerankException.class)
                    .hasMessage("interrupted");
        } finally {
            // Clear the flag so it does not leak into other tests.
            Thread.interrupted();
        }
        verify(chatModel, times(1)).chat(anyString());
    }

    @Test
    void testRetryOfMoreThanTheSplitSizeIsSentInHalves() {
        final int count = AiAdvancedReranker.RETRY_SPLIT_SIZE + 2;
        when(chatModel.chat(anyString())).thenReturn("[]");

        assertThatThrownBy(() -> reranker.aggregate(request(texts(count))))
                .isInstanceOf(PartialRerankException.class);

        final List<String> prompts = prompts(3);
        assertThat(documents(prompts.get(0)))
                .hasSize(count);
        assertThat(documents(prompts.get(1)))
                .hasSize(count / 2);
        assertThat(documents(prompts.get(2)))
                .hasSize(count - count / 2);
    }

    @Test
    void testRetryOfUpToTheSplitSizeIsOneCall() {
        final int count = AiAdvancedReranker.RETRY_SPLIT_SIZE;
        when(chatModel.chat(anyString())).thenReturn("[]");

        assertThatThrownBy(() -> reranker.aggregate(request(texts(count))))
                .isInstanceOf(PartialRerankException.class);

        verify(chatModel, times(2)).chat(anyString());
    }

    @Test
    void testStoppedSearchIsNotRetried() {
        when(chatModel.chat(anyString())).thenThrow(new TaskTerminatedException());

        assertThatThrownBy(() -> reranker.aggregate(request("a")))
                .isInstanceOf(TaskTerminatedException.class);
        verify(chatModel, times(1)).chat(anyString());
    }

    @Test
    void testPromptAsksForIdAndScoreOnlyAndGivesEachDistinctTextAnId() {
        when(chatModel.chat(anyString())).thenReturn("""
                [{"id": 1, "score": 0.5}, {"id": 2, "score": 0.6}]""");

        reranker.aggregate(request("a", "b", "a"));

        final String prompt = prompts(1).getFirst();
        final JsonNode root = JsonUtil.getNoIndentMapper().readTree(prompt);
        final List<String> exampleFields = new ArrayList<>();
        root.get("output_format").get(0).propertyNames().forEach(exampleFields::add);
        assertThat(exampleFields)
                .containsExactly("id", "score");
        assertThat(documents(prompt))
                .containsExactly(entry(1, "a"), entry(2, "b"));
        assertThat(root.get("query").asString())
                .isEqualTo("the query");
    }

    @Test
    void testNoTextsMakeNoCall() {
        assertThat(reranker.aggregate(Map.of(Query.from("the query"), List.of(List.of()))))
                .isEmpty();
        verify(chatModel, times(0)).chat(anyString());
    }

    @Test
    void testReplyInAMarkdownFenceIsRead() {
        final ParsedReply reply = AiAdvancedReranker.readReply("""
                ```json
                [{"id": 1, "score": 0.5}]
                ```""");

        assertThat(reply.scores())
                .containsExactly(entry(1, 0.5));
        assertThat(reply.problem())
                .isNull();
    }

    @Test
    void testReplyWrappedInAnObjectIsRead() {
        final ParsedReply reply = AiAdvancedReranker.readReply("""
                {"scores": [{"id": 1, "score": 0.5}, {"id": "2", "score": "0.25"}]}""");

        assertThat(reply.scores())
                .containsExactly(entry(1, 0.5), entry(2, 0.25));
    }

    @Test
    void testBadPairsAreDropped() {
        final ParsedReply reply = AiAdvancedReranker.readReply("""
                [{"id": 1, "score": 1.0},
                 {"id": 2, "score": 0.0},
                 {"id": 3, "score": "high"},
                 {"id": 4},
                 {"id": 1.5, "score": 0.5},
                 {"id": 5, "score": 0.1},
                 {"id": 5, "score": 0.9}]""");

        // The first pair for an id wins.
        assertThat(reply.scores())
                .containsExactly(entry(1, 1.0), entry(2, 0.0), entry(5, 0.1));
        assertThat(reply.problem())
                .isNull();
    }

    @Test
    void testReplyWithScoresOutsideTheRangeIsDroppedAndReported() {
        // The model has used another scale, so none of its scores can be compared with the minimum,
        // not even the one that happens to be inside 0 to 1.
        final ParsedReply reply = AiAdvancedReranker.readReply("""
                [{"id": 1, "score": 8}, {"id": 2, "score": -0.5}, {"id": 3, "score": 0.5}]""");

        assertThat(reply.scores())
                .isEmpty();
        assertThat(reply.problem())
                .isEqualTo("the reply had scores outside 0 to 1");
        assertThat(reply.wrongScale())
                .isTrue();
    }

    @Test
    void testScoreJustOutsideTheRangeDropsTheReply() {
        final ParsedReply reply = AiAdvancedReranker.readReply("""
                [{"id": 1, "score": 1.02}, {"id": 2, "score": 0.5}]""");

        assertThat(reply.scores())
                .isEmpty();
        assertThat(reply.wrongScale())
                .isTrue();
    }

    @Test
    void testScoresAtTheEndsOfTheRangeAreKept() {
        final ParsedReply reply = AiAdvancedReranker.readReply("""
                [{"id": 1, "score": 1.0}, {"id": 2, "score": 0.0}]""");

        assertThat(reply.scores())
                .containsExactly(entry(1, 1.0), entry(2, 0.0));
        assertThat(reply.wrongScale())
                .isFalse();
    }

    @Test
    void testBrokenReplyWithScoresOutsideTheRangeIsDroppedAndReported() {
        final ParsedReply reply = AiAdvancedReranker.readReply("""
                [{"id": 1, "score": 8}, {"id": 2, "score": 0.5}, {m: 3}""");

        assertThat(reply.scores())
                .isEmpty();
        assertThat(reply.problem())
                .startsWith("the reply could not be read and the reply had scores outside 0 to 1");
    }

    @Test
    void testTextsScoredOutsideTheRangeAreReportedNotRetried() {
        // The model uses another scale, which a retry would use too.
        when(chatModel.chat(anyString())).thenReturn("""
                [{"id": 1, "score": 8}, {"id": 2, "score": 0.5}]""");

        assertThatThrownBy(() -> reranker.aggregate(request("a", "b")))
                .isInstanceOf(PartialRerankException.class)
                .hasMessageContaining("did not score 2 of 2 texts")
                .hasMessageContaining("outside 0 to 1")
                .satisfies(e -> assertThat(((PartialRerankException) e).getScoredContents())
                        .isEmpty());
        verify(chatModel, times(1)).chat(anyString());
    }

    @Test
    void testRetryWithScoresOutsideTheRangeStopsTheRetryAndIsReported() {
        final int count = AiAdvancedReranker.RETRY_SPLIT_SIZE + 2;
        when(chatModel.chat(anyString()))
                .thenReturn("[{\"id\": 1, \"score\": 0.9}, {\"id\": 2, \"sc")
                .thenReturn("[{\"id\": 1, \"score\": 7}]");

        assertThatThrownBy(() -> reranker.aggregate(request(texts(count))))
                .isInstanceOf(PartialRerankException.class)
                .hasMessageContaining("did not score " + (count - 1) + " of " + count + " texts")
                .hasMessageContaining("the reply could not be read")
                .hasMessageContaining("and the retry: the reply had scores outside 0 to 1");

        // The second half is not sent after the first half's reply shows the model uses another scale.
        verify(chatModel, times(2)).chat(anyString());
    }

    @Test
    void testWrapperWithItsOwnIdAndScoreIsReadForItsArray() {
        final ParsedReply reply = AiAdvancedReranker.readReply("""
                {"id": "resp-1", "score": null, "results": [{"id": 1, "score": 0.9}, {"id": 2, "score": 0.4}]}""");

        assertThat(reply.scores())
                .containsExactly(entry(1, 0.9), entry(2, 0.4));
    }

    @Test
    void testWrapperWithANumberIdAndScoreIsReadForItsArray() {
        final ParsedReply reply = AiAdvancedReranker.readReply("""
                {"id": 1, "score": 0.1, "results": [{"id": 1, "score": 0.9}, {"id": 2, "score": 0.8}]}""");

        assertThat(reply.scores())
                .containsExactly(entry(1, 0.9), entry(2, 0.8));
    }

    @Test
    void testOneObjectReplyHoldingAnArrayIsReadAsTheItem() {
        final ParsedReply reply = AiAdvancedReranker.readReply("""
                {"id": 1, "score": 0.9, "tags": ["x"]}""");

        assertThat(reply.scores())
                .containsExactly(entry(1, 0.9));
    }

    @Test
    void testBrokenReplyIsScannedForPairsInEitherOrder() {
        final ParsedReply reply = AiAdvancedReranker.readReply("""
                [{"id": 1, "score": 0.5}, {"score": 0.25, "id": 2}, {m: 3}""");

        assertThat(reply.scores())
                .containsExactly(entry(1, 0.5), entry(2, 0.25));
        assertThat(reply.problem())
                .startsWith("the reply could not be read");
    }

    @Test
    void testTextBeforeABrokenArrayIsNotScanned() {
        // The model echoes the prompt's example before its answer.
        final ParsedReply reply = AiAdvancedReranker.readReply("""
                Using format {"id": 1, "score": 0.92}: [{"id": 1, "score": 0.1}, {"id": 2 "score": 0.3}]""");

        assertThat(reply.scores())
                .containsEntry(1, 0.1);
    }

    @Test
    void testReplyThatIsOneObjectIsRead() {
        // A model asked about one document may reply with an object rather than an array.
        final ParsedReply reply = AiAdvancedReranker.readReply("""
                {"id": 1, "score": 0.7}""");

        assertThat(reply.scores())
                .containsExactly(entry(1, 0.7));
        assertThat(reply.problem())
                .isNull();
    }

    @Test
    void testOneTextScoredWithAnObjectReplyIsNotRetried() {
        when(chatModel.chat(anyString())).thenReturn("""
                {"id": 1, "score": 0.7}""");

        assertThat(scores(reranker.aggregate(request("a"))))
                .containsExactly(entry("a", 0.7));
        verify(chatModel, times(1)).chat(anyString());
    }

    @Test
    void testTextsBelowTheMinimumScoreAreLeftOut() {
        final AiAdvancedReranker withMinimum = new AiAdvancedReranker(chatModel, 0.5);
        when(chatModel.chat(anyString())).thenReturn("""
                [{"id": 1, "score": 0.3}, {"id": 2, "score": 0.5}, {"id": 3, "score": 0.9}]""");

        assertThat(scores(withMinimum.aggregate(request("a", "b", "c"))))
                .containsExactly(entry("b", 0.5), entry("c", 0.9));
        // They were scored, so they are not retried.
        verify(chatModel, times(1)).chat(anyString());
    }

    @Test
    void testTextBelowTheMinimumIsNotReportedAsUnscored() {
        final AiAdvancedReranker withMinimum = new AiAdvancedReranker(chatModel, 0.5);
        when(chatModel.chat(anyString()))
                .thenReturn("""
                        [{"id": 1, "score": 0.3}, {"id": 2, "score": 0.9}]""")
                .thenReturn("[]");

        assertThatThrownBy(() -> withMinimum.aggregate(request("a", "b", "c")))
                .isInstanceOf(PartialRerankException.class)
                .satisfies(e -> {
                    final PartialRerankException partial = (PartialRerankException) e;
                    assertThat(scores(partial.getScoredContents()))
                            .containsExactly(entry("b", 0.9));
                    assertThat(partial.getUnscoredContents())
                            .extracting(content -> content.textSegment().text())
                            .containsExactly("c");
                });
    }

    @Test
    void testEmptyReplyIsAProblem() {
        final ParsedReply reply = AiAdvancedReranker.readReply(" ");

        assertThat(reply.scores())
                .isEmpty();
        assertThat(reply.problem())
                .isEqualTo("the reply was empty");
    }

    @Test
    void testUnknownIdsInTheReplyAreIgnored() {
        when(chatModel.chat(anyString()))
                .thenReturn("""
                        [{"id": 7, "score": 0.9}, {"id": 1, "score": 0.4}]""");

        final Map<String, Double> scores = scores(reranker.aggregate(request("a")));

        assertThat(scores)
                .containsExactly(entry("a", 0.4));
    }

    private static Map<Query, Collection<List<Content>>> request(final String... texts) {
        final List<Content> contents = new ArrayList<>();
        for (final String text : texts) {
            contents.add(Content.from(TextSegment.from(text)));
        }
        return Map.of(Query.from("the query"), List.of(contents));
    }

    private static String[] texts(final int count) {
        return IntStream.rangeClosed(1, count)
                .mapToObj(i -> "text " + i)
                .toArray(String[]::new);
    }

    private static Map<String, Double> scores(final List<Content> contents) {
        final Map<String, Double> scores = new LinkedHashMap<>();
        for (final Content content : contents) {
            scores.put(content.textSegment().text(),
                    (Double) content.metadata().get(ContentMetadata.RERANKED_SCORE));
        }
        return scores;
    }

    private List<String> prompts(final int expectedCalls) {
        final ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(chatModel, times(expectedCalls)).chat(captor.capture());
        return captor.getAllValues();
    }

    /// @return The documents in a prompt, by id.
    private static Map<Integer, String> documents(final String prompt) {
        final JsonNode root = JsonUtil.getNoIndentMapper().readTree(prompt);
        final Map<Integer, String> documents = new LinkedHashMap<>();
        for (final JsonNode document : root.get("documents")) {
            documents.put(document.get("id").asInt(), document.get("text").asString());
        }
        return documents;
    }
}
