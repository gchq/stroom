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

package stroom.mcp.impl.tools.manual;

import stroom.ai.impl.AiCompactionConfig;
import stroom.ai.impl.ChatCompactor;
import stroom.ai.impl.ContextBudget;

/// When a manual is too long for the model to read whole, so it is read and extracted a section at a time: past a
/// share ([#PERCENT_OF_BUDGET]) of the model's budget, the context window less the reply reserve, as compaction
/// (idle compaction among it) works it out ([ChatCompactor#budget(int, AiCompactionConfig)]). No setting of its
/// own: a larger model reads more whole. Stroom holds every manual whatever its size; this only decides how the
/// model reads it.
public final class ManualThreshold {

    /// The share of the model's whole budget, as a percentage, a manual may take to be read whole: about 20,000
    /// characters on a 131k-token model, kept small as the prompt and tools already take much of a small model's
    /// budget.
    public static final int PERCENT_OF_BUDGET = 4;
    /// The characters a token is taken for, Stroom's simple estimate.
    public static final int CHARS_PER_TOKEN = 4;
    /// The context window taken where the model's isn't known: over /mcp, where Stroom doesn't know the client's
    /// model and the client doesn't say, or a chat model whose window isn't set.
    public static final int DEFAULT_WINDOW_TOKENS = 131_072;

    private ManualThreshold() {
        // Static only.
    }

    /// @param budget The model's budget ([ChatCompactor#budget(int, AiCompactionConfig)]); one not known is taken
    ///               as [#DEFAULT_WINDOW_TOKENS]'s under the default compaction settings.
    /// @return The most characters a manual may have to be read whole.
    public static int longManualChars(final ContextBudget budget) {
        final ContextBudget known = budget != null && budget.isKnown()
                ? budget
                : ChatCompactor.budget(DEFAULT_WINDOW_TOKENS, new AiCompactionConfig());
        return Math.toIntExact(known.budgetTokens() * PERCENT_OF_BUDGET / 100 * CHARS_PER_TOKEN);
    }

    /// @param windowTokens The model's context window in tokens, or 0 or less if not known ([#DEFAULT_WINDOW_TOKENS]
    ///                     is then taken).
    /// @param config       The compaction settings (the reply reserve).
    /// @return The most characters a manual may have to be read whole.
    public static int longManualChars(final int windowTokens, final AiCompactionConfig config) {
        return longManualChars(ChatCompactor.budget(windowTokens > 0
                ? windowTokens
                : DEFAULT_WINDOW_TOKENS, config));
    }

    /// @param chars          A manual's length in characters.
    /// @param thresholdChars The threshold ([#longManualChars(ContextBudget)]).
    /// @return True if it is read a section at a time.
    public static boolean isLong(final int chars, final int thresholdChars) {
        return chars > thresholdChars;
    }
}
