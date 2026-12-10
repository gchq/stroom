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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.docref.DocRef;
import stroom.pipeline.shared.PipelineDoc;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/// The code an indexing pipeline last indexed with, kept in its build record entry ([#INDEXED_WITH]), so a further
/// run of Events streams new to its index adds to the index while that code is unchanged, and the index is dropped
/// first when it changed (decided by the user, 2026-12-02: a build's indexing takes stream ids only, so more Events
/// come by further runs).
///
/// The code is what the index's documents and mapping are made from: the code [EventsFreshness] digests (the
/// pipeline, its own XSLTs and text converters, and the XSLTs they import or include), the index plan kept with the
/// indexing XSLT, and, for Elasticsearch, the index template agreed for it (an index keeps the mapping it was made
/// with).
class IndexingCode {

    /// The key, in an indexing pipeline's build record entry, of the digest of the code it last indexed with
    /// (`digest`), recorded when an indexing filter of it is created.
    static final String INDEXED_WITH = "indexed_with";

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(IndexingCode.class);
    private static final String INDEX_KIND = "index";
    private static final String CODE = "its indexing code (the pipeline, its XSLT and the XSLTs it imports), the "
                                       + "index plan kept with the XSLT, or the agreed index template";

    private final EventsFreshness freshness;
    private final KeptMappings keptMappings;
    private final WriteGuard guard;
    private final BuildRecords buildRecords;

    /// @param freshness    Digests the code a pipeline runs.
    /// @param keptMappings Reads the index plan kept with the pipeline's indexing XSLT.
    /// @param guard        Says which build a pipeline is in.
    /// @param buildRecords Keeps the digest in the pipeline's build record entry.
    @Inject
    IndexingCode(final EventsFreshness freshness,
                 final KeptMappings keptMappings,
                 final WriteGuard guard,
                 final BuildRecords buildRecords) {
        this.freshness = freshness;
        this.keptMappings = keptMappings;
        this.guard = guard;
        this.buildRecords = buildRecords;
    }

    /// Whether the pipeline's indexing code is as it was when it last indexed, so a run of Events streams new to its
    /// index adds to it.
    ///
    /// @param pipeline The indexing pipeline, with its agreed template.
    /// @return Empty when unchanged; else why the index is dropped first: the code changed since, or the code it
    /// indexed with isn't recorded (it indexed before this was recorded, or the code can't be read), when the
    /// index is taken as written by other code.
    Optional<String> changedSince(final PipelineDoc pipeline) {
        final Optional<String> now = digest(pipeline);
        final Optional<String> then = recorded(pipeline);
        if (now.isEmpty() || then.isEmpty()) {
            return Optional.of("the code this pipeline indexed with before isn't known, so its index is taken as "
                               + "written by other code");
        }
        return now.equals(then)
                ? Optional.empty()
                : Optional.of(CODE + " changed since this pipeline last indexed: the index's documents (and an "
                              + "Elasticsearch index's mapping) are of the earlier code");
    }

    /// Records the pipeline's indexing code as what its index was last written with: called once an indexing filter
    /// of it is created. Nothing is recorded when the code can't be read (a later run then drops first).
    ///
    /// @param pipeline The indexing pipeline, with its agreed template.
    void record(final PipelineDoc pipeline) {
        try {
            final DocRef ref = new DocRef(PipelineDoc.TYPE, pipeline.getUuid(), pipeline.getName());
            final Optional<String> build = guard.buildOf(ref);
            final Optional<String> digest = digest(pipeline);
            if (build.isEmpty() || digest.isEmpty()) {
                return;
            }
            final Map<String, Object> indexedWith = new LinkedHashMap<>();
            indexedWith.put("digest", digest.get());
            buildRecords.update(build.get(), ref, entry -> entry.put(INDEXED_WITH, indexedWith));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to record the indexing code of pipeline {}: {}",
                    pipeline.getUuid(), e.getMessage()), e);
        }
    }

    // The digest the pipeline's build record entry keeps; empty when none is kept.
    private Optional<String> recorded(final PipelineDoc pipeline) {
        try {
            final DocRef ref = new DocRef(PipelineDoc.TYPE, pipeline.getUuid(), pipeline.getName());
            return guard.buildOf(ref)
                    .map(build -> JsonValues.mapOrEmpty(buildRecords.entry(build, pipeline.getUuid())
                            .get(INDEXED_WITH)).get("digest"))
                    .map(String::valueOf)
                    .filter(NullSafe::isNonBlankString);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to read the indexing code recorded for pipeline {}: {}",
                    pipeline.getUuid(), e.getMessage()), e);
            return Optional.empty();
        }
    }

    // The digest of the pipeline's indexing code; empty when any of it can't be read.
    private Optional<String> digest(final PipelineDoc pipeline) {
        try {
            final Optional<String> code = freshness.codeDigest(pipeline.getUuid());
            if (code.isEmpty()) {
                return Optional.empty();
            }
            final Map<String, Object> parts = new TreeMap<>();
            parts.put("code", code.get());
            keptMappings.keptMapping(pipeline.getUuid())
                    .filter(kept -> INDEX_KIND.equals(kept.kind()))
                    .ifPresent(kept -> parts.put("index plan", ToolJson.dumpsCompact(kept.payload())));
            KeptMapping.readAgreedTemplate(pipeline.getDescription()).ifPresent(agreed -> {
                // What the template makes the index with; not when it was agreed, nor the XSLT digest (above).
                final Map<String, Object> template = new TreeMap<>();
                template.put("name", agreed.get("name"));
                template.put("component_templates", agreed.get("component_templates"));
                template.put("dev_tools", agreed.get("dev_tools"));
                template.put("by_user", JsonValues.truthy(agreed.get("by_user")));
                parts.put("template", ToolJson.dumpsCompact(template));
            });
            return Optional.of(XsltCode.sha256(parts.toString()));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to read the indexing code of pipeline {}: {}",
                    pipeline.getUuid(), e.getMessage()), e);
            return Optional.empty();
        }
    }
}
