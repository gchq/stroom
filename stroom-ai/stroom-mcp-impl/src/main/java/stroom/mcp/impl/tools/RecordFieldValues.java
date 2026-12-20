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

import stroom.ai.impl.tools.draft.DraftMapping;
import stroom.ai.impl.tools.sample.SplitterSpec;
import stroom.ai.impl.tools.sample.StroomInput;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.meta.shared.Meta;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// The field values of the raw records Events streams were translated from, as their pipeline's parser reads them: its
/// own Data Splitter, else the records' own format (JSON, XML), each separator read as the pipeline's reader writes it.
/// check_events judges a value that looks to run on into the next field by them: one a record held whole is as the
/// record held it (e.g. an audit message holding " - " and quotes, read whole from its own NUL-separated field, which
/// would otherwise hold up indexing).
class RecordFieldValues {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(RecordFieldValues.class);

    private final StreamReader streamReader;
    private final SampleStreamTexts sampleStreamTexts;
    private final KeptMappings keptMappings;

    /// @param streamReader      Finds each Events stream's raw stream and pipeline.
    /// @param sampleStreamTexts Reads the raw streams, as the sample is read.
    /// @param keptMappings      Reads a pipeline's own Data Splitter.
    @Inject
    RecordFieldValues(final StreamReader streamReader,
                      final SampleStreamTexts sampleStreamTexts,
                      final KeptMappings keptMappings) {
        this.streamReader = streamReader;
        this.sampleStreamTexts = sampleStreamTexts;
        this.keptMappings = keptMappings;
    }

    /// @param eventsStreamIds Events streams.
    /// @return The field values (stripped, none blank) of the records of the raw streams they were translated
    /// from, read as far as a sample is read; none where they can't be read (the values are then judged by shape
    /// alone).
    Set<String> of(final List<Long> eventsStreamIds) {
        // The raw streams, by the pipeline that translated them.
        final Map<String, List<Long>> rawByPipeline = new LinkedHashMap<>();
        for (final long streamId : eventsStreamIds) {
            streamReader.metaRow(streamId)
                    .map(row -> row.getMeta())
                    .filter(meta -> meta.getParentMetaId() != null && meta.getPipelineUuid() != null)
                    .ifPresent(meta -> addRaw(rawByPipeline, meta));
        }
        final Set<String> values = new HashSet<>();
        rawByPipeline.forEach((pipeline, raw) -> values.addAll(valuesOf(pipeline, raw)));
        return values;
    }

    private static void addRaw(final Map<String, List<Long>> rawByPipeline, final Meta meta) {
        final List<Long> raw = rawByPipeline.computeIfAbsent(meta.getPipelineUuid(), k -> new ArrayList<>());
        if (!raw.contains(meta.getParentMetaId())) {
            raw.add(meta.getParentMetaId());
        }
    }

    // The field values of the raw streams' records, as the pipeline's parser reads them.
    private Set<String> valuesOf(final String pipelineUuid, final List<Long> raw) {
        try {
            final Map<String, String> texts = sampleStreamTexts.read(raw).texts();
            final Optional<String> converter = keptMappings.dataSplitter(pipelineUuid);
            final SplitterSpec spec = converter.map(SplitterSpec::ofConverter).orElse(null);
            final List<Map<String, Object>> records = StroomInput.together(List.copyOf(texts.values()), () ->
                    DraftMapping.records(texts, spec).records());
            final Set<String> values = new HashSet<>();
            for (final Map<String, Object> record : records) {
                record.values().forEach(value -> {
                    final String text = value == null
                            ? null
                            : String.valueOf(value).strip();
                    if (NullSafe.isNonBlankString(text)) {
                        values.add(text);
                    }
                });
            }
            return values;
        } catch (final RuntimeException e) {
            // Only a help to the check: without the records, values are judged by their shape.
            LOGGER.debug(() -> LogUtil.message("The records of {} (pipeline {}) weren't read: {}", raw, pipelineUuid,
                    e.getMessage()), e);
            return Set.of();
        }
    }
}
