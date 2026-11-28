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

import java.util.List;
import java.util.Objects;

/// The IDs of the models an AI model's endpoint lists, to suggest for its model ID, and anything to say of them.
@JsonInclude(Include.NON_NULL)
public class ListModelIdsResponse {

    @JsonProperty
    private final List<String> modelIds;
    @JsonProperty
    private final String message;

    /// @param modelIds The model IDs, sorted; empty when none could be listed.
    /// @param message  Why none could be listed, or that only some are given; null when there is nothing to say.
    @JsonCreator
    public ListModelIdsResponse(@JsonProperty("modelIds") final List<String> modelIds,
                                @JsonProperty("message") final String message) {
        this.modelIds = Objects.requireNonNullElse(modelIds, List.of());
        this.message = message;
    }

    /// @return The model IDs, sorted; empty when none could be listed.
    public List<String> getModelIds() {
        return modelIds;
    }

    /// @return Why no model IDs could be listed, or that only some are given; null when there is nothing to say.
    public String getMessage() {
        return message;
    }
}
