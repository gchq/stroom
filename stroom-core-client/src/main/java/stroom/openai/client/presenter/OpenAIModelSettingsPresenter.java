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

package stroom.openai.client.presenter;

import stroom.alert.client.event.AlertEvent;
import stroom.credentials.client.presenter.CredentialClient;
import stroom.credentials.client.presenter.CredentialListModel;
import stroom.credentials.shared.Credential;
import stroom.credentials.shared.CredentialType;
import stroom.dispatch.client.RestFactory;
import stroom.docref.DocRef;
import stroom.entity.client.presenter.DocPresenter;
import stroom.entity.client.presenter.ReadOnlyChangeHandler;
import stroom.http.client.presenter.HttpClientConfigPresenter;
import stroom.item.client.SelectionBox;
import stroom.openai.client.presenter.OpenAIModelSettingsPresenter.OpenAIModelSettingsView;
import stroom.openai.shared.ListModelIdsRequest;
import stroom.openai.shared.OpenAIModelDoc;
import stroom.openai.shared.OpenAIModelResource;
import stroom.util.shared.NullSafe;
import stroom.util.shared.http.HttpClientConfig;

import com.google.gwt.core.client.GWT;
import com.google.inject.Inject;
import com.google.inject.Provider;
import com.google.web.bindery.event.shared.EventBus;
import com.gwtplatform.mvp.client.HasUiHandlers;
import com.gwtplatform.mvp.client.View;

import java.util.List;
import java.util.Objects;
import java.util.Set;

public class OpenAIModelSettingsPresenter extends DocPresenter<OpenAIModelSettingsView, OpenAIModelDoc>
        implements OpenAIModelSettingsUiHandlers {

    private static final OpenAIModelResource OPEN_AI_MODEL_RESOURCE = GWT.create(OpenAIModelResource.class);

    private final RestFactory restFactory;
    private final CredentialClient credentialClient;
    private final Provider<HttpClientConfigPresenter> httpClientSettingsPresenterProvider;
    private HttpClientConfig httpClientConfiguration;
    // Whether the user has chosen an API key since the model was read: until they have, the server lists the
    // models with the saved key, which the screen may not show (or not yet).
    private boolean apiKeyChanged;
    // The latest request for the model IDs, so an earlier one answering late is ignored.
    private int modelIdsRequest;

    @Inject
    public OpenAIModelSettingsPresenter(
            final EventBus eventBus,
            final OpenAIModelSettingsView view,
            final RestFactory restFactory,
            final CredentialClient credentialClient,
            final Provider<HttpClientConfigPresenter> httpClientSettingsPresenterProvider) {
        super(eventBus, view);
        this.restFactory = restFactory;
        this.credentialClient = credentialClient;
        this.httpClientSettingsPresenterProvider = httpClientSettingsPresenterProvider;
        final CredentialListModel credentialListModel = new CredentialListModel(
                eventBus,
                credentialClient,
                Set.of(CredentialType.ACCESS_TOKEN));
        credentialListModel.setTaskMonitorFactory(this);
        view.getApiKeySelectionBox().setModel(credentialListModel);
        view.setUiHandlers(this);
    }

    @Override
    public void onTestModel() {
        // The model being edited, with the settings as they are on screen: the server checks the user may edit
        // this model before connecting with them.
        final OpenAIModelDoc model = onWrite(getEntity());
        restFactory
                .create(OPEN_AI_MODEL_RESOURCE)
                .method(res -> res.validateModel(model))
                .onSuccess(result -> {
                    if (result.isOk()) {
                        AlertEvent.fireInfo(this, "Model Validation Successful", result.getMessage(), null);
                    } else if (result.getDetail() != null) {
                        // What failed, with more in the detail (the models the endpoint serves, say).
                        AlertEvent.fireError(this, "Model Validation Failed: " + result.getMessage(),
                                result.getDetail(), null);
                    } else {
                        AlertEvent.fireError(this, "Model Validation Failed", result.getMessage(), null);
                    }
                })
                .taskMonitorFactory(this)
                .exec();
    }

    @Override
    public void onApiKeyChanged() {
        apiKeyChanged = true;
    }

    @Override
    public void onModelIdFocus() {
        // Only someone who can edit the model may have Stroom ask its endpoint, and only they need suggestions.
        if (isReadOnly() || getEntity() == null) {
            return;
        }
        final ListModelIdsRequest request = new ListModelIdsRequest(onWrite(getEntity()), apiKeyChanged);
        final int thisRequest = ++modelIdsRequest;
        restFactory
                .create(OPEN_AI_MODEL_RESOURCE)
                .method(res -> res.listModelIds(request))
                .onSuccess(response -> {
                    if (thisRequest == modelIdsRequest) {
                        getView().setModelIdSuggestions(response.getModelIds(),
                                describe(response.getModelIds(), response.getMessage()));
                    }
                })
                .onFailure(error -> {
                    if (thisRequest == modelIdsRequest) {
                        getView().setModelIdSuggestions(List.of(), describe(List.of(), error.getMessage()));
                    }
                })
                .taskMonitorFactory(this)
                .exec();
    }

    // What to show under the model ID field: why no models are suggested, or what was said of those that are.
    private static String describe(final List<String> modelIds, final String message) {
        if (NullSafe.isBlankString(message)) {
            return null;
        }
        return NullSafe.isEmptyCollection(modelIds)
                ? "No models suggested: " + message
                : message;
    }

    @Override
    protected void onRead(final DocRef docRef, final OpenAIModelDoc model, final boolean readOnly) {
        apiKeyChanged = false;
        modelIdsRequest++;
        getView().setModelIdSuggestions(List.of(), null);
        getView().setBaseUrl(model.getBaseUrl());
        if (model.getApiKeyName() != null) {
            credentialClient.getCredentialByName(model.getApiKeyName(), credential ->
                    getView().getApiKeySelectionBox().setValue(credential), this);
        } else {
            getView().getApiKeySelectionBox().setValue(null);
        }
        getView().setModelId(model.getModelId());
        getView().setMaxContextWindowTokens(model.getMaxContextWindowTokens());
        getView().setReasoningEffort(model.getReasoningEffort());
        getView().setMaxOutputTokens(model.getMaxOutputTokens());
        getView().setEmbeddingModelDimensions(model.getEmbeddingModelDimensions());
        getView().setToolsEnabled(model.isToolsEnabled());
        getView().setKeepReasoning(model.isShowReasoning());
        getView().setMaxToolDefinitions(model.getMaxToolDefinitions());

        httpClientConfiguration = model.getHttpClientConfiguration();
        if (httpClientConfiguration == null) {
            restFactory
                    .create(OPEN_AI_MODEL_RESOURCE)
                    .method(OpenAIModelResource::getDefaultHttpClientConfig)
                    .onSuccess(result -> httpClientConfiguration = result)
                    .taskMonitorFactory(this)
                    .exec();
        }
    }

    @Override
    protected OpenAIModelDoc onWrite(final OpenAIModelDoc model) {
        return model
                .copy()
                .baseUrl(getView().getBaseUrl())
                .apiKey(NullSafe.get(
                        getView(),
                        OpenAIModelSettingsView::getApiKeySelectionBox,
                        SelectionBox::getValue,
                        Credential::getName))
                .modelId(getView().getModelId())
                .maxContextWindowTokens(getView().getMaxContextWindowTokens())
                .reasoningEffort(getView().getReasoningEffort())
                .maxOutputTokens(getView().getMaxOutputTokens())
                .embeddingModelDimensions(getView().getEmbeddingModelDimensions())
                .toolsEnabled(getView().isToolsEnabled())
                .showReasoning(getView().isKeepReasoning())
                .maxToolDefinitions(getView().getMaxToolDefinitions())
                .httpClientConfiguration(httpClientConfiguration)
                .build();
    }

    @Override
    public void onSetHttpClientConfiguration() {
        httpClientSettingsPresenterProvider.get().show(httpClientConfiguration, isReadOnly(), updated -> {
            if (!Objects.equals(httpClientConfiguration, updated)) {
                httpClientConfiguration = updated;
                onChange();
            }
        });
    }

    public interface OpenAIModelSettingsView
            extends View, ReadOnlyChangeHandler, HasUiHandlers<OpenAIModelSettingsUiHandlers> {

        String getBaseUrl();

        void setBaseUrl(String baseUrl);

        SelectionBox<Credential> getApiKeySelectionBox();

        String getModelId();

        void setModelId(String modelId);

        /// Sets the model IDs to suggest for the model ID field, and anything to say of them under it.
        ///
        /// @param modelIds The model IDs, in the order to suggest them; empty for none.
        /// @param message  Why none (or only some) are suggested, or null to say nothing.
        void setModelIdSuggestions(List<String> modelIds, String message);

        int getMaxContextWindowTokens();

        void setMaxContextWindowTokens(int maxContextWindowTokens);

        String getReasoningEffort();

        void setReasoningEffort(String reasoningEffort);

        /// @return The most tokens the model may write in one reply, or 0 for no limit.
        int getMaxOutputTokens();

        /// @param maxOutputTokens The most tokens the model may write in one reply, or 0 for no limit.
        void setMaxOutputTokens(int maxOutputTokens);

        int getEmbeddingModelDimensions();

        void setEmbeddingModelDimensions(int embeddingModelDimensions);

        boolean isToolsEnabled();

        void setToolsEnabled(boolean toolsEnabled);

        boolean isKeepReasoning();

        void setKeepReasoning(boolean keepReasoning);

        int getMaxToolDefinitions();

        void setMaxToolDefinitions(int maxToolDefinitions);
    }
}
