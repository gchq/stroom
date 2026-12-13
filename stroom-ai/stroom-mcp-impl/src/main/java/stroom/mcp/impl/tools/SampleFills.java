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

import stroom.ai.impl.tools.draft.CheckedRecords;
import stroom.ai.impl.tools.draft.LocalCheck;
import stroom.ai.impl.tools.draft.RuleFill;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.sample.SplitterSpec;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/// What a sample's records hold in each record field, for the EventSource form's fallbacks (decided by the user
/// 2026-12-13: a required element's fallback is asked where the sample shows its source isn't always filled): the
/// draft's form and the save's, where the draft never finished its step, read it alike.
final class SampleFills {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(SampleFills.class);

    private SampleFills() {
        // Static only.
    }

    /// The fill of the records read once, when the form first asks of a field (a form planning no required row read
    /// from a record field reads nothing). Nothing can be told where the records can't be read.
    ///
    /// @param records Reads the sample's records as the mapping reads them; may throw, or give null for none.
    /// @return The fill.
    static EventSourceForm.SampleFill readOnce(final Supplier<CheckedRecords> records) {
        final List<CheckedRecords> read = new ArrayList<>(1);
        return field -> {
            if (read.isEmpty()) {
                try {
                    read.add(records.get());
                } catch (final RuntimeException e) {
                    LOGGER.debug(() -> LogUtil.message("EventSource fill not read: {}", e.getMessage()));
                    read.add(null);
                }
            }
            return read.getFirst() == null
                    ? Optional.empty()
                    : RuleFill.values(read.getFirst(), field);
        };
    }

    /// @param mapping  The mapping.
    /// @param texts    The sample's texts (one a file).
    /// @param splitter The Data Splitter spec a data_splitter input is read with, or null.
    /// @return The sample's records as the mapping reads them.
    static CheckedRecords records(final TranslationMapping mapping,
                                  final List<String> texts,
                                  final SplitterSpec splitter) {
        return CheckedRecords.of(mapping, LocalCheck.sampleRecords(mapping, List.copyOf(texts), splitter).records());
    }
}
