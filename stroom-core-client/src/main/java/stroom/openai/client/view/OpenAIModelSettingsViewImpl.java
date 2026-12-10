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

package stroom.openai.client.view;

import stroom.credentials.shared.Credential;
import stroom.entity.client.presenter.ReadOnlyChangeHandler;
import stroom.item.client.SelectionBox;
import stroom.openai.client.presenter.OpenAIModelSettingsPresenter.OpenAIModelSettingsView;
import stroom.openai.client.presenter.OpenAIModelSettingsUiHandlers;
import stroom.svg.shared.SvgImage;
import stroom.widget.button.client.Button;
import stroom.widget.tickbox.client.view.CustomCheckBox;
import stroom.widget.valuespinner.client.ValueSpinner;

import com.google.gwt.event.dom.client.ClickEvent;
import com.google.gwt.event.logical.shared.ValueChangeEvent;
import com.google.gwt.uibinder.client.UiBinder;
import com.google.gwt.uibinder.client.UiField;
import com.google.gwt.uibinder.client.UiHandler;
import com.google.gwt.user.client.ui.Label;
import com.google.gwt.user.client.ui.SuggestBox;
import com.google.gwt.user.client.ui.TextBox;
import com.google.gwt.user.client.ui.Widget;
import com.google.inject.Inject;
import com.gwtplatform.mvp.client.ViewWithUiHandlers;

import java.util.List;

public class OpenAIModelSettingsViewImpl
        extends ViewWithUiHandlers<OpenAIModelSettingsUiHandlers>
        implements OpenAIModelSettingsView, ReadOnlyChangeHandler {

    private final Widget widget;
    private final ModelIdSuggestOracle modelIdSuggestOracle = new ModelIdSuggestOracle();
    // Whether the model ID field has focus, so suggestions that arrive after the user has moved on aren't shown.
    private boolean modelIdFocused;

    @UiField
    TextBox baseUrl;
    @UiField
    SelectionBox<Credential> apiKey;
    @UiField(provided = true)
    SuggestBox modelId;
    @UiField
    Label modelIdMessage;
    @UiField
    ValueSpinner maxContextWindowTokens;
    @UiField
    TextBox reasoningEffort;
    @UiField
    ValueSpinner maxOutputTokens;
    @UiField
    Button testModel;
    @UiField
    ValueSpinner embeddingModelDimensions;
    @UiField
    Button setHttpClientConfig;
    @UiField
    CustomCheckBox toolsEnabled;
    @UiField
    CustomCheckBox keepReasoning;
    @UiField
    ValueSpinner maxToolDefinitions;

    @Inject
    public OpenAIModelSettingsViewImpl(final Binder binder) {
        modelId = new SuggestBox(modelIdSuggestOracle);
        // Styled as the form's other text fields.
        modelId.addStyleName("gwt-TextBox");
        widget = binder.createAndBindUi(this);
        // Fetching the suggestions is the presenter's, on focus, not on every keystroke; clicking an already
        // focused field shows them again.
        modelId.getValueBox().addFocusHandler(event -> {
            modelIdFocused = true;
            if (getUiHandlers() != null) {
                getUiHandlers().onModelIdFocus();
            }
        });
        modelId.getValueBox().addBlurHandler(event -> modelIdFocused = false);
        modelId.getValueBox().addClickHandler(event -> showModelIdSuggestions());
        testModel.setIcon(SvgImage.OK);

        maxContextWindowTokens.setMin(0L);
        maxContextWindowTokens.setMax(Integer.MAX_VALUE);
        maxOutputTokens.setMin(0L);
        maxOutputTokens.setMax(Integer.MAX_VALUE);
        embeddingModelDimensions.setMin(0L);
        embeddingModelDimensions.setMax(Integer.MAX_VALUE);
        maxToolDefinitions.setMin(0L);
        maxToolDefinitions.setMax(Integer.MAX_VALUE);
    }

    @Override
    public Widget asWidget() {
        return widget;
    }

    @Override
    public String getBaseUrl() {
        return baseUrl.getValue();
    }

    @Override
    public void setBaseUrl(final String baseUrl) {
        this.baseUrl.setValue(baseUrl);
    }

    @Override
    public SelectionBox<Credential> getApiKeySelectionBox() {
        return apiKey;
    }

    @Override
    public String getModelId() {
        return modelId.getValue();
    }

    @Override
    public void setModelId(final String modelId) {
        this.modelId.setValue(modelId);
    }

    @Override
    public void setModelIdSuggestions(final List<String> modelIds, final String message) {
        modelIdSuggestOracle.setModelIds(modelIds);
        modelIdMessage.setText(message == null
                ? ""
                : message);
        modelIdMessage.setVisible(message != null && !message.isEmpty());
        if (modelIdFocused) {
            showModelIdSuggestions();
        }
    }

    @Override
    public int getMaxContextWindowTokens() {
        return maxContextWindowTokens.getIntValue();
    }

    @Override
    public void setMaxContextWindowTokens(final int maxContextWindowTokens) {
        this.maxContextWindowTokens.setValue(maxContextWindowTokens);
    }

    @Override
    public String getReasoningEffort() {
        return reasoningEffort.getValue();
    }

    @Override
    public void setReasoningEffort(final String reasoningEffort) {
        this.reasoningEffort.setValue(reasoningEffort);
    }

    @Override
    public int getEmbeddingModelDimensions() {
        return embeddingModelDimensions.getIntValue();
    }

    @Override
    public void setEmbeddingModelDimensions(final int embeddingModelDimensions) {
        this.embeddingModelDimensions.setValue(embeddingModelDimensions);
    }

    @Override
    public boolean isToolsEnabled() {
        return toolsEnabled.getValue();
    }

    @Override
    public void setToolsEnabled(final boolean toolsEnabled) {
        this.toolsEnabled.setValue(toolsEnabled);
    }

    @Override
    public boolean isKeepReasoning() {
        return keepReasoning.getValue();
    }

    @Override
    public void setKeepReasoning(final boolean keepReasoning) {
        this.keepReasoning.setValue(keepReasoning);
    }

    @Override
    public int getMaxToolDefinitions() {
        return maxToolDefinitions.getIntValue();
    }

    @Override
    public void setMaxToolDefinitions(final int maxToolDefinitions) {
        this.maxToolDefinitions.setValue(maxToolDefinitions);
    }

    @Override
    public int getMaxOutputTokens() {
        return maxOutputTokens.getIntValue();
    }

    @Override
    public void setMaxOutputTokens(final int maxOutputTokens) {
        this.maxOutputTokens.setValue(maxOutputTokens);
    }

    @Override
    public void onReadOnly(final boolean readOnly) {
        baseUrl.setEnabled(!readOnly);
        apiKey.setEnabled(!readOnly);
        modelId.setEnabled(!readOnly);
        maxContextWindowTokens.setEnabled(!readOnly);
        reasoningEffort.setEnabled(!readOnly);
        maxOutputTokens.setEnabled(!readOnly);
        embeddingModelDimensions.setEnabled(!readOnly);
        toolsEnabled.setEnabled(!readOnly);
        keepReasoning.setEnabled(!readOnly);
        maxToolDefinitions.setEnabled(!readOnly);
    }

    // Shows every suggestion, whatever is in the field, filtering again as the user types.
    private void showModelIdSuggestions() {
        if (modelId.isEnabled() && !modelIdSuggestOracle.getModelIds().isEmpty()
            && !modelId.isSuggestionListShowing()) {
            modelIdSuggestOracle.showAllOnce();
            modelId.showSuggestionList();
        }
    }

    private void fireChange() {
        if (getUiHandlers() != null) {
            getUiHandlers().onChange();
        }
    }

    @UiHandler("baseUrl")
    public void onBaseUrl(final ValueChangeEvent<String> event) {
        fireChange();
    }

    @UiHandler("apiKey")
    public void onApiKeyValueChange(@SuppressWarnings("unused") final ValueChangeEvent<Credential> e) {
        if (getUiHandlers() != null) {
            getUiHandlers().onApiKeyChanged();
        }
        fireChange();
    }

    @UiHandler("modelId")
    public void onModelId(final ValueChangeEvent<String> event) {
        fireChange();
    }

    @UiHandler("maxContextWindowTokens")
    public void onMaxContextWindowTokensValueChange(final ValueChangeEvent<Long> event) {
        fireChange();
    }

    @UiHandler("reasoningEffort")
    public void onReasoningEffort(final ValueChangeEvent<String> event) {
        fireChange();
    }

    @UiHandler("embeddingModelDimensions")
    public void onEmbeddingModelDimensionsValueChange(final ValueChangeEvent<Long> event) {
        fireChange();
    }

    @UiHandler("toolsEnabled")
    public void onToolsEnabledValueChange(final ValueChangeEvent<Boolean> event) {
        fireChange();
    }

    @UiHandler("keepReasoning")
    public void onKeepReasoningValueChange(final ValueChangeEvent<Boolean> event) {
        fireChange();
    }

    @UiHandler("maxOutputTokens")
    public void onMaxOutputTokensValueChange(final ValueChangeEvent<Long> event) {
        fireChange();
    }

    @UiHandler("maxToolDefinitions")
    public void onMaxToolDefinitionsValueChange(final ValueChangeEvent<Long> event) {
        fireChange();
    }

    @UiHandler("setHttpClientConfig")
    public void onSetHttpClientConfig(final ClickEvent event) {
        if (getUiHandlers() != null) {
            getUiHandlers().onSetHttpClientConfiguration();
        }
    }

    @UiHandler("testModel")
    public void onTestModelClick(final ClickEvent event) {
        if (getUiHandlers() != null) {
            getUiHandlers().onTestModel();
        }
    }

    public interface Binder extends UiBinder<Widget, OpenAIModelSettingsViewImpl> {

    }
}
