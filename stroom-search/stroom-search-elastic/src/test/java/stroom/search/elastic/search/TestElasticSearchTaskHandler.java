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

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.model.scoring.ScoringModel;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.aggregator.ReRankingContentAggregator;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.mockito.invocation.InvocationOnMock;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TestElasticSearchTaskHandler {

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

    private static Content hit(final String id, final String text) {
        return Content.from(TextSegment.from(text, Metadata.from("id", id)));
    }
}
