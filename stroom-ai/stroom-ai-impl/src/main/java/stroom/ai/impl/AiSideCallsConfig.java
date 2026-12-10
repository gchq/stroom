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

package stroom.ai.impl;

import stroom.docref.DocRef;
import stroom.util.shared.AbstractConfig;
import stroom.util.shared.IsStroomConfig;
import stroom.util.shared.NullSafe;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.Objects;

/// The model a chat's tools ask outside the chat's conversation (their side calls: an activity timeline's
/// characterising, naming, themes and period wording, compare_activity's categories, run_skill's judgements and the
/// like), and the reasoning effort they ask it for. Chat titles, follow-up suggestions and compaction summaries
/// still go to the chat's own model.
@JsonPropertyOrder(alphabetic = true)
public class AiSideCallsConfig extends AbstractConfig implements IsStroomConfig {

    /// The reasoning effort side calls ask for unless configured.
    public static final String DEFAULT_REASONING_EFFORT = "low";

    private final DocRef modelRef;
    private final String reasoningEffort;

    public AiSideCallsConfig() {
        modelRef = null;
        reasoningEffort = DEFAULT_REASONING_EFFORT;
    }

    /// @param modelRef        The OpenAI Model doc the side calls go to; null for the chat's own.
    /// @param reasoningEffort The reasoning effort asked for; empty for the model doc's own; null for the default.
    @JsonCreator
    public AiSideCallsConfig(@JsonProperty("modelRef") final DocRef modelRef,
                             @JsonProperty("reasoningEffort") final String reasoningEffort) {
        this.modelRef = modelRef;
        this.reasoningEffort = Objects.requireNonNullElse(reasoningEffort, DEFAULT_REASONING_EFFORT).strip();
    }

    /// @return The OpenAI Model doc every tool's side calls go to, or null for the chat's own model.
    @JsonPropertyDescription("The OpenAI Model document every tool's side calls go to (what a tool asks a model "
                             + "outside the chat's conversation: an activity timeline's characterising, naming, "
                             + "themes and period wording, compare_activity's categories, run_skill's judgements). "
                             + "The chat's user needs Use permission on it, as on a chat's model; one they can't "
                             + "read leaves the calls with the chat's own model. Its tokens count towards the run's "
                             + "usage. Empty for the chat's own model. Chat titles, follow-up suggestions and "
                             + "compaction summaries always use the chat's model.")
    @JsonProperty("modelRef")
    public DocRef getModelRef() {
        return modelRef;
    }

    /// @return The reasoning effort side calls ask for, or empty for the model doc's own.
    @JsonPropertyDescription("The reasoning effort tools' side calls ask for (a value the model's Reasoning "
                             + "Effort setting takes, e.g. low), only where the model document in use has a "
                             + "Reasoning Effort of its own: a model that doesn't reason may refuse it. Empty for "
                             + "the model document's own effort.")
    @JsonProperty("reasoningEffort")
    public String getReasoningEffort() {
        return reasoningEffort;
    }

    /// @return True if a side-call model is set.
    boolean hasModel() {
        return modelRef != null && NullSafe.isNonBlankString(modelRef.getUuid());
    }

    @Override
    public String toString() {
        return "AiSideCallsConfig{" +
               "modelRef=" + modelRef +
               ", reasoningEffort='" + reasoningEffort + '\'' +
               '}';
    }
}
