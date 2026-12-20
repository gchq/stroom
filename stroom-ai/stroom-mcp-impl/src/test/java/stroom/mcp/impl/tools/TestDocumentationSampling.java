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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolRefusal;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

/// Asking once for the build whether the documentation's sample goes on past its limits.
class TestDocumentationSampling {

    private static final String BUILD = "acme-v1";
    private static final ToolCall CALL = BuildToolCalls.call(ToolName.WRITE_DOCUMENTATION.id(),
            "{\"build\": \"acme-v1\"}");
    // 1,000 records; 2 event types and 40 kinds of record short; 300 more records from 4 streams.
    private static final SurveySteps.Shortfall SHORT = new SurveySteps.Shortfall(1_000, 10, 2_000, 2, 40, 0,
            List.of(), 300, 4, 60_000_000L, true, true, 1_300);

    private final Consent consent = Mockito.mock(Consent.class);
    private final BuildRecords records = Mockito.mock(BuildRecords.class);
    private final Map<String, Object> kept = new HashMap<>();
    private final DocumentationSampling sampling = new DocumentationSampling(consent, () -> records);
    private final ToolCallContext context = BuildToolCalls.context();

    TestDocumentationSampling() {
        Mockito.when(records.documentationSampling(BUILD)).thenAnswer(invocation -> kept.isEmpty()
                ? Optional.empty()
                : Optional.of(Map.copyOf(kept)));
        Mockito.when(records.rememberDocumentationSampling(eq(BUILD), anyMap())).thenAnswer(invocation -> {
            kept.clear();
            kept.putAll(invocation.getArgument(1));
            return kept;
        });
    }

    @Test
    void theFormIsAskedOnceAndItsAnswerKeptForTheBuild() {
        answering(DocumentationSampling.ALL_OPTION);

        final DocumentationSampling.Asker asker = sampling.asker(CALL, context, BUILD);
        assertThat(asker.extent(SHORT)).isEqualTo(DocumentationSampling.Extent.EVERY_ONE);
        // The call's other section, and a later round of the documentation, follow the kept answer.
        assertThat(asker.extent(SHORT)).isEqualTo(DocumentationSampling.Extent.EVERY_ONE);
        assertThat(sampling.asker(CALL, context, BUILD).extent(SHORT))
                .isEqualTo(DocumentationSampling.Extent.EVERY_ONE);

        final ArgumentCaptor<String> intro = ArgumentCaptor.forClass(String.class);
        Mockito.verify(consent, Mockito.times(1)).chooseOrTypeEach(any(), any(), eq(ToolName.WRITE_DOCUMENTATION.id()),
                intro.capture(), anyMap());
        assertThat(intro.getValue()).isEqualTo("The documentation's sample is 1,000 records: every event type and "
                                               + "kind of record has at least one; 2 event types and 40 kinds of "
                                               + "record have fewer than three. "
                                               + "Going on needs about 300 more records from 4 more streams (about "
                                               + "60 MB, an estimated 7 min).");
        assertThat(kept).containsEntry("choice", "all").containsEntry("how", "form").containsEntry("more_records",
                300);
        assertThat(asker.question()).isEmpty();
    }

    @Test
    void eachOfTheFormsAnswersTakesEffect() {
        answering(DocumentationSampling.STOP_OPTION);
        assertThat(sampling.asker(CALL, context, BUILD).extent(SHORT))
                .isEqualTo(DocumentationSampling.Extent.STOP_HERE);
        assertThat(kept).containsEntry("choice", "stop");

        kept.clear();
        answering("2,500");
        final DocumentationSampling.Extent upTo = sampling.asker(CALL, context, BUILD).extent(SHORT);
        assertThat(upTo).isEqualTo(DocumentationSampling.Extent.upTo(2_500));
        assertThat(kept).containsEntry("choice", "records").containsEntry("records", 2_500);

        // Stop keeps the budget and the most records; going on drops the budget.
        final SampleCover.Costs costs = Mockito.mock(SampleCover.Costs.class);
        assertThat(DocumentationSampling.Extent.STOP_HERE.limits(costs))
                .isEqualTo(new SurveySteps.Limits(costs, SurveySteps.MOST_RECORDS, null));
        assertThat(upTo.limits(costs).costs()).isNull();
        assertThat(upTo.limits(costs).most()).isEqualTo(2_500);
        assertThat(upTo.limits(costs).said()).isEqualTo("The user chose to go on up to 2,500 records.");
        assertThat(DocumentationSampling.Extent.EVERY_ONE.limits(costs).costs()).isNull();
        assertThat(DocumentationSampling.Extent.EVERY_ONE.limits(costs).most()).isEqualTo(Integer.MAX_VALUE);
    }

    @Test
    void anAnswerNamingNoNumberIsRefused() {
        answering(DocumentationSampling.OTHER);

        assertThatThrownBy(() -> sampling.asker(CALL, context, BUILD).extent(SHORT))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("names no number of records")
                .hasMessageContaining("sampling=<records>");
        assertThat(kept).isEmpty();
    }

    @Test
    void aShortfallGrownMateriallyIsAskedAgain() {
        kept.putAll(Map.of("choice", "stop", "more_records", 300));
        answering(DocumentationSampling.ALL_OPTION);

        // Grown by 50 records: the kept answer holds.
        assertThat(sampling.asker(CALL, context, BUILD).extent(shortBy(350)))
                .isEqualTo(DocumentationSampling.Extent.STOP_HERE);
        Mockito.verifyNoInteractions(consent);

        // By more than half and by at least 100: asked again.
        assertThat(sampling.asker(CALL, context, BUILD).extent(shortBy(460)))
                .isEqualTo(DocumentationSampling.Extent.EVERY_ONE);
        assertThat(kept).containsEntry("more_records", 460);
    }

    @Test
    void withNoFormTheResultAsksAndTheSampleStops() {
        Mockito.when(consent.chooseOrTypeEach(any(), any(), anyString(), anyString(), anyMap()))
                .thenReturn(Optional.empty());

        final DocumentationSampling.Asker asker = sampling.asker(CALL, context, BUILD);

        assertThat(asker.extent(SHORT)).isEqualTo(DocumentationSampling.Extent.STOP_HERE);
        assertThat(asker.question()).hasValueSatisfying(question -> assertThat(question)
                .startsWith("Ask the user in the chat: \"The documentation's sample is 1,000 records: every")
                .contains("Continue sampling?\"")
                .contains("sampling=stop|all|<records>"));
        assertThat(kept).isEmpty();
    }

    @Test
    void theArgumentIsTheAnswerWhereNoFormCanBeShown() {
        final ToolCall given = BuildToolCalls.call(ToolName.WRITE_DOCUMENTATION.id(), "{\"build\": \"acme-v1\", "
                                                                               + "\"sampling\": \"3000\"}");

        assertThat(sampling.asker(given, context, BUILD).extent(SHORT))
                .isEqualTo(DocumentationSampling.Extent.upTo(3_000));
        Mockito.verifyNoInteractions(consent);
        assertThat(kept).containsEntry("choice", "records").containsEntry("records", 3_000)
                .containsEntry("how", "given");
        // A later round, without it, follows it.
        assertThat(sampling.asker(CALL, context, BUILD).extent(SHORT))
                .isEqualTo(DocumentationSampling.Extent.upTo(3_000));

        assertThat(DocumentationSampling.given(BuildToolCalls.call(ToolName.WRITE_DOCUMENTATION.id(),
                "{\"sampling\": \"all\"}"))).contains(DocumentationSampling.Extent.EVERY_ONE);
        assertThatThrownBy(() -> sampling.asker(BuildToolCalls.call(ToolName.WRITE_DOCUMENTATION.id(),
                "{\"sampling\": \"lots\"}"), context, BUILD))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageContaining("stop, all, or a number of records");
    }

    private void answering(final String answer) {
        Mockito.when(consent.chooseOrTypeEach(any(), any(), anyString(), anyString(), anyMap()))
                .thenReturn(Optional.of(Map.of("go_on", answer)));
    }

    private static SurveySteps.Shortfall shortBy(final int moreRecords) {
        return new SurveySteps.Shortfall(1_000, 10, 2_000, 2, 40, 0, List.of(), moreRecords, 4, 60_000_000L, true, true,
                1_000 + moreRecords);
    }
}
