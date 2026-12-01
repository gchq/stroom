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

import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.processing.ProcessorFilterAccess;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.docref.DocRef;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaRow;
import stroom.pipeline.shared.PipelineDoc;
import stroom.processor.shared.ProcessorFilter;
import stroom.query.api.ExpressionOperator;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/// Indexing held while check_events reports `ok: false` for the Events it would index (decided by the user,
/// 2026-12-01; seen in eval 140: the agent went on to index after two failed checks). What a check failed for is
/// kept in the build's record ([BuildRecords#CHECK_FAILED]), for the code saved when it ran.
class IndexingHolds {

    private final BuildRecords buildRecords;
    private final StreamReader streamReader;
    private final DocumentAccess documentAccess;
    private final WriteGuard guard;
    private final PipelineShapes pipelineShapes;
    // Lists the build's indexing pipelines' filters; none in tests that make this themselves.
    private ProcessorFilterAccess filterAccess;

    /// @param buildRecords   Keeps the failed checks.
    /// @param streamReader   Finds the pipeline that wrote each Events stream.
    /// @param documentAccess Finds the pipelines.
    /// @param guard          Finds a pipeline's build, and lists its pipelines.
    /// @param pipelineShapes Says whether a pipeline indexes.
    @Inject
    IndexingHolds(final BuildRecords buildRecords,
                  final StreamReader streamReader,
                  final DocumentAccess documentAccess,
                  final WriteGuard guard,
                  final PipelineShapes pipelineShapes) {
        this.buildRecords = buildRecords;
        this.streamReader = streamReader;
        this.documentAccess = documentAccess;
        this.guard = guard;
        this.pipelineShapes = pipelineShapes;
    }

    /// @param filterAccess Lists a pipeline's processor filters as the user, for the indexing filters still running.
    @Inject
    void setFilterAccess(final ProcessorFilterAccess filterAccess) {
        this.filterAccess = filterAccess;
    }

    /// The enabled filters of the build's indexing pipelines that read an events pipeline's Events by what they are
    /// (its Pipeline condition, not stream ids): each indexes the Events the pipeline writes as they are written,
    /// whatever check_events said of them. A hold ([#held]) refuses new filters and reprocessing only; these are
    /// named, never disabled (decided by the user, 2026-12-02).
    ///
    /// @param eventsPipeline An events pipeline of a build.
    /// @return Each such filter, e.g. `filter 31 of 'Acme-Index'`; none outside a build, or when they can't be read.
    List<String> runningIndexing(final DocRef eventsPipeline) {
        final String build = guard.buildOf(eventsPipeline).orElse(null);
        if (filterAccess == null || !NullSafe.isNonBlankString(build)) {
            return List.of();
        }
        final List<String> out = new ArrayList<>();
        for (final WriteGuard.BuildDoc doc : guard.folderContents(build)) {
            if (!PipelineDoc.TYPE.equals(doc.type()) || !indexing(doc.uuid())) {
                continue;
            }
            final DocRef pipeline = new DocRef(PipelineDoc.TYPE, doc.uuid(), doc.name());
            final ProcessorFilterAccess.Filters filters = filterAccess.filtersOf(pipeline);
            for (final ProcessorFilter filter : NullSafe.list(filters.filters())) {
                final ExpressionOperator expression = ProcessorFilterWrites.expressionOf(filter);
                if (filter.isEnabled()
                    && ProcessorFilterWrites.selectedIds(expression).isEmpty()
                    && ProcessorFilterWrites.pipelineUuids(ProcessorFilterWrites.pipelineTerms(expression))
                            .contains(eventsPipeline.getUuid())) {
                    out.add("filter " + filter.getId() + " of '" + NullSafe.nonBlankStringElse(doc.name(), doc.uuid())
                            + "'");
                }
            }
        }
        return out;
    }

    // Whether the pipeline indexes; false when it can't be read.
    private boolean indexing(final String uuid) {
        try {
            return "indexing".equals(pipelineShapes.shape(uuid).stage());
        } catch (final RuntimeException e) {
            return false;
        }
    }

    /// Why a run of this pipeline is refused, when it is an indexing pipeline and check_events last reported
    /// `ok: false` for the Events it would index ([#held]).
    ///
    /// @param pipeline  The pipeline a processor filter or reprocess is for.
    /// @param streamIds The streams it would process; none for a feed-wide run.
    /// @return The refusal; empty for any other pipeline, or when no such check is recorded.
    Optional<String> heldRun(final DocRef pipeline, final List<Long> streamIds) {
        try {
            if (!"indexing".equals(pipelineShapes.shape(pipeline.getUuid()).stage())) {
                return Optional.empty();
            }
        } catch (final RuntimeException e) {
            // Said by the tool's own checks of the pipeline.
            return Optional.empty();
        }
        return held(guard.buildOf(pipeline).orElse(null), streamIds);
    }

    /// Why indexing these Events is refused, when check_events last reported `ok: false` for Events the current
    /// code of the pipeline that wrote them made.
    ///
    /// @param build     The indexing pipeline's build, or null.
    /// @param streamIds The Events streams to index; none for a feed-wide run, which indexes what every pipeline
    ///                  of the build writes.
    /// @return The refusal; empty when no such check is recorded.
    Optional<String> held(final String build, final List<Long> streamIds) {
        final Map<String, List<Long>> failed = new LinkedHashMap<>();
        for (final DocRef pipeline : writers(build, streamIds)) {
            buildRecords.checkFailed(pipeline).ifPresent(streams -> failed.put(
                    NullSafe.nonBlankStringElse(pipeline.getName(), pipeline.getUuid()), streams));
        }
        if (failed.isEmpty()) {
            return Optional.empty();
        }
        final List<String> said = new ArrayList<>();
        failed.forEach((name, streams) -> said.add("'" + name + "' (check_events over " + ToolText.repr(streams)
                                                   + ")"));
        return Optional.of("Nothing indexed: check_events reported ok: false for the Events of "
                           + String.join(", ", said) + ", and their code is unchanged since. Fix the translation "
                           + "(build_translation_xslt uuid=<its XSLT> changes=), step it clean, reprocess_streams, "
                           + "then check_events over the new Events: indexing is refused until it passes.");
    }

    // The pipelines whose Events these are: each stream's, or every pipeline of the build for a feed-wide run.
    private List<DocRef> writers(final String build, final List<Long> streamIds) {
        final List<DocRef> found = new ArrayList<>();
        if (NullSafe.isEmptyCollection(streamIds)) {
            if (NullSafe.isNonBlankString(build)) {
                guard.folderContents(build).stream()
                        .filter(doc -> PipelineDoc.TYPE.equals(doc.type()))
                        .forEach(doc -> found.add(new DocRef(PipelineDoc.TYPE, doc.uuid(), doc.name())));
            }
            return found;
        }
        final Set<String> uuids = new TreeSet<>();
        for (final Long streamId : streamIds) {
            streamReader.metaRow(streamId)
                    .map(MetaRow::getMeta)
                    .map(Meta::getPipelineUuid)
                    .filter(Objects::nonNull)
                    .ifPresent(uuids::add);
        }
        for (final String uuid : uuids) {
            documentAccess.findDocRef(uuid)
                    .filter(docRef -> PipelineDoc.TYPE.equals(docRef.getType()))
                    .ifPresent(found::add);
        }
        return found;
    }
}
