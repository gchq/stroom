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

import stroom.ai.client.AskStroomAiPresenter.DockBehaviour;
import stroom.ai.shared.AskStroomAiConfig;
import stroom.docref.DocRef;
import stroom.preferences.client.UserPreferencesTab;
import stroom.task.client.TaskMonitorFactory;
import stroom.ui.config.shared.UserPreferences;
import stroom.ui.config.shared.UserPreferencesSection;
import stroom.util.shared.NullSafe;
import stroom.widget.tab.client.presenter.TabData;
import stroom.widget.tab.client.presenter.TabDataImpl;

import com.google.inject.Inject;
import com.gwtplatform.mvp.client.Layer;

/// The Stroom AI tab of the User Preferences dialog: the user's own Stroom AI settings (model, dock, prompts and
/// what each turn shows). Saved with the rest of the preferences on OK. A user who changes nothing here keeps
/// following the defaults, so opening the dialog for another tab never makes the defaults of the time their own.
/// The dialog's buttons act on these settings as they do on its other tabs; the defaults are kept in the Stroom AI
/// configuration, so Set As Default sets them there.
public class AiUserPreferencesTab implements UserPreferencesTab {

    /// The name of the tab.
    public static final String TAB_NAME = "Stroom AI";

    private final AiConfigGeneralPresenter generalPresenter;
    private final AskStroomAiClient askStroomAiClient;
    private final TabData tabData = new TabDataImpl(TAB_NAME);

    // The defaults, as read when the settings were last shown.
    private AskStroomAiConfig defaults;
    // The user's own settings as the server holds them, or null if they follow the defaults.
    private AskStroomAiConfig ownConfig;
    // What the settings shown would be saved as, when they were last read, to tell whether the user changed them.
    private String shownKey;
    // Where the chat was shown when the dialog opened, to put it back on Cancel.
    private DockBehaviour openingDock;

    /// @param generalPresenter  Shows the settings.
    /// @param askStroomAiClient Reads and changes the settings and the defaults.
    @Inject
    public AiUserPreferencesTab(final AiConfigGeneralPresenter generalPresenter,
                                final AskStroomAiClient askStroomAiClient) {
        this.generalPresenter = generalPresenter;
        this.askStroomAiClient = askStroomAiClient;
        // A dock chosen here is previewed at once, and put back on Cancel.
        generalPresenter.setDockBehaviourChangeHandler(dockBehaviour ->
                AiSettingsChangeEvent.fire(generalPresenter, dockBehaviour, false));
    }

    @Override
    public TabData getTabData() {
        return tabData;
    }

    @Override
    public UserPreferencesSection getSection() {
        return UserPreferencesSection.STROOM_AI;
    }

    @Override
    public Layer getLayer() {
        return generalPresenter;
    }

    @Override
    public void focus() {
        generalPresenter.getView().focus();
    }

    @Override
    public void read(final UserPreferences userPreferences) {
        final AskStroomAiConfig held = NullSafe.get(userPreferences, UserPreferences::getAskStroomAiConfig);
        // The defaults are read again, as an administrator may have changed them since Stroom was loaded.
        askStroomAiClient.refreshSettings(() -> askStroomAiClient.getDefaultConfig(
                defaultConfig -> show(held, defaultConfig), generalPresenter), generalPresenter);
    }

    @Override
    public void write(final UserPreferences.Builder builder) {
        if (shownKey == null) {
            // Not read yet, so what the server holds is kept.
            return;
        }
        final AskStroomAiConfig shown = toSave();
        // Unchanged settings are left as they were, so a user who follows the defaults keeps following them.
        builder.askStroomAiConfig(shownKey.equals(key(shown))
                ? ownConfig
                : shown);
    }

    @Override
    public void onHide(final boolean ok) {
        if (ok && shownKey != null) {
            AiSettingsChangeEvent.fire(generalPresenter, generalPresenter.getDockBehaviour(), true);
        } else if (!ok && openingDock != null) {
            AiSettingsChangeEvent.fire(generalPresenter, openingDock, false);
        }
    }

    @Override
    public void setAsDefault(final TaskMonitorFactory taskMonitorFactory, final Runnable onDone) {
        if (shownKey == null) {
            return;
        }
        askStroomAiClient.getDefaultConfig(previous -> {
            // The model shown, even if it is the default, and the settings not shown here as they were.
            final AskStroomAiConfig config = shownWithModel().copy()
                    .tableAnalysisConfig(null)
                    .attachmentDownloadTimeoutMs(previous.getAttachmentDownloadTimeoutMs())
                    .maxHistorySafetyCapMessages(previous.getMaxHistorySafetyCapMessages())
                    .build();
            askStroomAiClient.setDefaultAskStroomAIConfig(config, success -> onDone.run(), taskMonitorFactory);
        }, taskMonitorFactory);
    }

    @Override
    public void showDefaults(final TaskMonitorFactory taskMonitorFactory) {
        askStroomAiClient.getDefaultConfig(defaultConfig -> {
            // Shown as following the defaults, so that OK saves no settings of the user's own.
            show(null, defaultConfig);
            AiSettingsChangeEvent.fire(generalPresenter, generalPresenter.getDockBehaviour(), false);
        }, taskMonitorFactory);
    }

    @Override
    public void onReset(final UserPreferences userPreferences) {
        final AskStroomAiConfig held = NullSafe.get(userPreferences, UserPreferences::getAskStroomAiConfig);
        askStroomAiClient.getDefaultConfig(defaultConfig -> {
            // What is shown now is held, so it is kept on Cancel.
            openingDock = null;
            show(held, defaultConfig);
            AiSettingsChangeEvent.fire(generalPresenter, generalPresenter.getDockBehaviour(), true);
        }, generalPresenter);
    }

    // Shows the settings: the user's own, or the defaults if they have none.
    private void show(final AskStroomAiConfig own, final AskStroomAiConfig defaultConfig) {
        defaults = defaultConfig;
        ownConfig = own;
        final AskStroomAiConfig base = baseConfig();
        // The model shown is the default one when the user follows it.
        final AskStroomAiConfig shown = base.getModelRef() != null
                ? base
                : base.copy().modelRef(defaultConfig.getModelRef()).build();
        final DockBehaviour dockBehaviour = new DockBehaviour(base.getDockType(), base.getDockLocation());
        if (openingDock == null) {
            openingDock = dockBehaviour;
        }
        generalPresenter.read(shown, dockBehaviour);
        shownKey = key(toSave());
    }

    // The user's own settings, or the defaults with no model of their own.
    private AskStroomAiConfig baseConfig() {
        return ownConfig != null
                ? ownConfig
                : defaults.copy().modelRef(null).build();
    }

    // The settings shown, with the model shown.
    private AskStroomAiConfig shownWithModel() {
        final AskStroomAiConfig.Builder builder = baseConfig().copy();
        generalPresenter.write(builder);
        return builder.build();
    }

    // The settings shown, as they are saved for the user: the default model as no model, and no table analysis
    // settings, which apply to everyone.
    private AskStroomAiConfig toSave() {
        return AskStroomAiClient.ownChoices(shownWithModel().copy()
                .tableAnalysisConfig(null)
                .build(), defaults);
    }

    // The settings, to compare: the model by its UUID alone, as its name may be filled in later.
    private static String key(final AskStroomAiConfig config) {
        return NullSafe.get(config, AskStroomAiConfig::getModelRef, DocRef::getUuid) + "|"
               + config.copy().modelRef(null).build();
    }
}
