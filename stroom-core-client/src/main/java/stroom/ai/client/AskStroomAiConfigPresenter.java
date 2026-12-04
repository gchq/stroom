/*
 * Copyright 2025 Crown Copyright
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

import stroom.ai.client.AskStroomAiConfigPresenter.AskStroomAiConfigView;
import stroom.ai.shared.AskStroomAiConfig;
import stroom.ai.shared.TableAnalysisConfig;
import stroom.widget.popup.client.event.ShowPopupEvent;
import stroom.widget.popup.client.presenter.PopupSize;
import stroom.widget.popup.client.presenter.PopupType;

import com.google.inject.Inject;
import com.google.web.bindery.event.shared.EventBus;
import com.gwtplatform.mvp.client.MyPresenterWidget;
import com.gwtplatform.mvp.client.View;

/// The Configure Stroom AI dialog: the settings that apply to everyone (table analysis, and how long to wait for
/// an attached table to download), for administrators only. Each user's own settings are on the Stroom AI tab of
/// User Preferences ([AiUserPreferencesTab]).
public class AskStroomAiConfigPresenter
        extends MyPresenterWidget<AskStroomAiConfigView> {

    /// The caption of the dialog.
    public static final String CAPTION = "Configure Stroom AI";

    private final AskStroomAiClient askStroomAiClient;
    private final AiConfigTableAnalysisPresenter tableAnalysisPresenter;

    // The settings as loaded, to tell whether the administrator changed them.
    private String loadedTableAnalysis;
    private long loadedAttachmentDownloadTimeoutMs;

    @Inject
    public AskStroomAiConfigPresenter(final EventBus eventBus,
                                      final AskStroomAiConfigView view,
                                      final AskStroomAiClient askStroomAiClient,
                                      final AiConfigTableAnalysisPresenter tableAnalysisPresenter) {
        super(eventBus, view);
        this.askStroomAiClient = askStroomAiClient;
        this.tableAnalysisPresenter = tableAnalysisPresenter;
        view.setContent(tableAnalysisPresenter.getView());
        view.setOnRevertToDefault(this::revertToDefault);
    }

    /// Shows Stroom's own defaults in the form, in place of the settings everyone uses now. Nothing is saved until
    /// the administrator presses OK, when the changed settings are saved as they would be after any edit; Cancel
    /// leaves the settings as they were.
    void revertToDefault() {
        tableAnalysisPresenter.read(new TableAnalysisConfig(), null);
    }

    /// Shows the dialog. Changes are saved, as the defaults everyone uses, when the administrator presses OK.
    public void show() {
        ShowPopupEvent.builder(this)
                .popupType(PopupType.OK_CANCEL_DIALOG)
                .popupSize(PopupSize.resizable(650, 840))
                .caption(CAPTION)
                .onShow(e -> {
                    read();
                    tableAnalysisPresenter.getView().focus();
                })
                .onHideRequest(e -> {
                    if (e.isOk()) {
                        saveIfChanged();
                    }
                    e.hide();
                })
                .fire();
    }

    private void read() {
        // Read again, as another administrator may have changed them since they were loaded.
        askStroomAiClient.refreshSettings(() -> askStroomAiClient.getDefaultConfig(defaults -> {
            final TableAnalysisConfig tableConfig = defaults.getTableAnalysis() != null
                    ? defaults.getTableAnalysis()
                    : new TableAnalysisConfig();
            tableAnalysisPresenter.read(tableConfig, defaults);
            loadedTableAnalysis = tableAnalysisPresenter.write().toString();
            loadedAttachmentDownloadTimeoutMs = tableAnalysisPresenter.getAttachmentDownloadTimeoutMs();
        }, this), this);
    }

    private void saveIfChanged() {
        if (loadedTableAnalysis == null) {
            // Never loaded, so there is nothing to save.
            return;
        }
        final TableAnalysisConfig tableConfig = tableAnalysisPresenter.write();
        if (!tableConfig.toString().equals(loadedTableAnalysis)) {
            askStroomAiClient.setTableAnalysisConfig(tableConfig, done -> {
            }, this);
        }
        final long timeoutMs = tableAnalysisPresenter.getAttachmentDownloadTimeoutMs();
        if (timeoutMs != loadedAttachmentDownloadTimeoutMs) {
            // Only the timeout changes: the other defaults are written back as they are.
            askStroomAiClient.getDefaultConfig(defaults -> {
                final AskStroomAiConfig config = defaults.copy()
                        .tableAnalysisConfig(null)
                        .attachmentDownloadTimeoutMs(timeoutMs)
                        .build();
                askStroomAiClient.setDefaultAskStroomAIConfig(config, done -> {
                }, this);
            }, this);
        }
    }

    // ---------------------------------------------------------------------

    public interface AskStroomAiConfigView extends View {

        /// @param view The settings to show.
        void setContent(View view);

        /// @param onRevertToDefault What the Revert To Default button does.
        void setOnRevertToDefault(Runnable onRevertToDefault);
    }
}
