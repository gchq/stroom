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

package stroom.ai.client;

import stroom.ai.client.AiConfigTableAnalysisPresenter.AiConfigTableAnalysisView;
import stroom.ai.client.AskStroomAiConfigPresenter.AskStroomAiConfigView;
import stroom.ai.shared.TableAnalysisConfig;

import com.google.gwt.junit.GWTMockUtilities;
import com.google.web.bindery.event.shared.EventBus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class TestAskStroomAiConfigPresenter {

    private AskStroomAiConfigView view;
    private AskStroomAiClient client;
    private AiConfigTableAnalysisPresenter tableAnalysisPresenter;

    @BeforeEach
    void setUp() {
        GWTMockUtilities.disarm();
        view = Mockito.mock(AskStroomAiConfigView.class);
        client = Mockito.mock(AskStroomAiClient.class);
        tableAnalysisPresenter = Mockito.mock(AiConfigTableAnalysisPresenter.class);
        Mockito.when(tableAnalysisPresenter.getView()).thenReturn(Mockito.mock(AiConfigTableAnalysisView.class));
    }

    @AfterEach
    void tearDown() {
        GWTMockUtilities.restore();
    }

    @Test
    void theDialogHasARevertToDefaultButton() throws IOException {
        final String uiXml;
        try (final InputStream inputStream = AskStroomAiConfigViewImpl.class.getResourceAsStream(
                "AskStroomAiConfigViewImpl.ui.xml")) {
            assertThat(inputStream).isNotNull();
            uiXml = new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
        }

        assertThat(uiXml).contains("ui:field=\"revertToDefault\"", "text=\"Revert To Default\"");
    }

    @Test
    void revertToDefaultShowsStroomsDefaultsWithoutSaving() {
        final ArgumentCaptor<Runnable> onRevert = ArgumentCaptor.forClass(Runnable.class);
        new AskStroomAiConfigPresenter(Mockito.mock(EventBus.class), view, client, tableAnalysisPresenter);
        Mockito.verify(view).setOnRevertToDefault(onRevert.capture());

        onRevert.getValue().run();

        final ArgumentCaptor<TableAnalysisConfig> shown = ArgumentCaptor.forClass(TableAnalysisConfig.class);
        Mockito.verify(tableAnalysisPresenter).read(shown.capture(), Mockito.isNull());
        final TableAnalysisConfig defaults = shown.getValue();
        assertThat(defaults.getMaxTotalRows()).isEqualTo(TableAnalysisConfig.DEFAULT_MAX_TOTAL_ROWS);
        assertThat(defaults.getMaxRowsWithoutTools()).isEqualTo(TableAnalysisConfig.DEFAULT_MAX_ROWS_WITHOUT_TOOLS);
        assertThat(defaults.getMaxRowsPerBatch()).isEqualTo(TableAnalysisConfig.DEFAULT_MAX_ROWS_PER_BATCH);
        assertThat(defaults.getMaxParallelBatches()).isEqualTo(TableAnalysisConfig.DEFAULT_MAX_PARALLEL_BATCHES);
        assertThat(defaults.getTableQuerySystemPrompt())
                .isEqualTo(TableAnalysisConfig.DEFAULT_TABLE_QUERY_SYSTEM_PROMPT);
        assertThat(defaults.getTableQueryUserPrompt()).isEqualTo(TableAnalysisConfig.DEFAULT_TABLE_QUERY_USER_PROMPT);
        assertThat(defaults.getMultiSummaryMergePrompt())
                .isEqualTo(TableAnalysisConfig.DEFAULT_MULTI_SUMMARY_MERGE_PROMPT);
        // Nothing is saved until OK.
        Mockito.verifyNoInteractions(client);
    }
}
