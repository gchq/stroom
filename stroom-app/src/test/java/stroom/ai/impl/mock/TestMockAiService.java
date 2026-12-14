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

package stroom.ai.impl.mock;

import stroom.ai.impl.AiServiceImpl;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

class TestMockAiService {

    // Texts already in the embedding cache, so the test never writes to it.
    private static final String CACHED_TEXT_1 = "E0567";
    private static final String CACHED_TEXT_2 = "e0567";

    @Test
    void testEveryTextGetsItsOwnEmbedding() {
        final EmbeddingModel realModel = Mockito.mock(EmbeddingModel.class);
        final AiServiceImpl aiService = Mockito.mock(AiServiceImpl.class);
        when(aiService.getEmbeddingModel(any())).thenReturn(realModel);
        final EmbeddingModel embeddingModel = new MockAiService(aiService).getEmbeddingModel(null);

        final Embedding first = embeddingModel.embed(CACHED_TEXT_1).content();
        final Embedding second = embeddingModel.embed(CACHED_TEXT_2).content();
        final List<Embedding> both = embeddingModel.embedAll(List.of(
                        TextSegment.from(CACHED_TEXT_2),
                        TextSegment.from(CACHED_TEXT_1)))
                .content();

        assertThat(first)
                .isNotEqualTo(second);
        // One embedding for each text, in the order asked for.
        assertThat(both)
                .containsExactly(second, first);
        Mockito.verifyNoInteractions(realModel);
    }
}
