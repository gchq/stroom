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

package stroom.openai.shared;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.Objects;

/// Asks Stroom for the IDs of the models an AI model's endpoint lists, with the settings as they are on screen.
@JsonInclude(Include.NON_NULL)
@JsonPropertyOrder(alphabetic = true)
public class ListModelIdsRequest {

    @JsonProperty
    private final OpenAIModelDoc model;
    @JsonProperty
    private final boolean apiKeyChanged;

    /// @param model         The model being edited, with the settings on screen (its UUID, base URL, API key and
    ///                      HTTP client configuration are used).
    /// @param apiKeyChanged Whether the user has changed the API key on screen. When they haven't, the API key
    ///                      saved on the model is used, whatever the screen shows (it may not have loaded).
    @JsonCreator
    public ListModelIdsRequest(@JsonProperty("model") final OpenAIModelDoc model,
                               @JsonProperty("apiKeyChanged") final Boolean apiKeyChanged) {
        this.model = model;
        this.apiKeyChanged = Objects.requireNonNullElse(apiKeyChanged, false);
    }

    /// @return The model with the settings on screen.
    public OpenAIModelDoc getModel() {
        return model;
    }

    /// @return Whether the user has changed the API key on screen.
    public boolean isApiKeyChanged() {
        return apiKeyChanged;
    }

    @Override
    public boolean equals(final Object o) {
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        final ListModelIdsRequest that = (ListModelIdsRequest) o;
        return apiKeyChanged == that.apiKeyChanged
               && Objects.equals(model, that.model);
    }

    @Override
    public int hashCode() {
        return Objects.hash(model, apiKeyChanged);
    }
}
