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
import stroom.ai.impl.tools.generation.ImportClosure;
import stroom.ai.impl.tools.processing.MergedPipeline.TranslationDoc;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.docref.DocRef;
import stroom.docstore.api.DocFinder;
import stroom.docstore.shared.AbstractDoc;
import stroom.meta.shared.Meta;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.TextConverterDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/// Whether Events streams show what their pipeline's code writes now. An Events stream is current when it was made
/// after the pipeline's last code change: the latest save of any document whose code the pipeline runs (its own
/// XSLTs and text converters, those its code fingerprint covers, [BuildRecords#codeFingerprint]), of the pipeline
/// itself, and of every XSLT its XSLTs pull in through their imports and includes ([ImportClosure]). Only
/// pipelines in a build are judged: a production pipeline's Events are not the build's to make again.
///
/// The one place the build's tools tell old Events from current ones: the plan's `processed` step, check_events
/// (which refuses old Events, decided by the user 2026-12-01) and the tools that read Events for an index.
class EventsFreshness {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(EventsFreshness.class);
    // The most stream ids named in what is said.
    private static final int MAX_NAMED = 20;

    private final PipelineShapes pipelineShapes;
    private final DocumentAccess documentAccess;
    // Finds the XSLTs an import names; none where only the pipeline's own documents are read.
    private final Provider<DocFinder> docFinderProvider;
    // Says which build a pipeline is in; none where every pipeline is taken as one of a build's.
    private final Provider<WriteGuard> guardProvider;
    // Reads each stream's meta; none where only [#codeChange] is used.
    private final Provider<StreamReader> streamsProvider;

    /// @param pipelineShapes    Reads the documents a pipeline runs.
    /// @param documentAccess    Reads each document, as the user.
    /// @param docFinderProvider Finds the XSLTs an import names.
    /// @param guardProvider     Says which build a pipeline is in.
    /// @param streamsProvider   Reads each stream's meta.
    @Inject
    EventsFreshness(final PipelineShapes pipelineShapes,
                    final DocumentAccess documentAccess,
                    final Provider<DocFinder> docFinderProvider,
                    final Provider<WriteGuard> guardProvider,
                    final Provider<StreamReader> streamsProvider) {
        this.pipelineShapes = pipelineShapes;
        this.documentAccess = documentAccess;
        this.docFinderProvider = docFinderProvider;
        this.guardProvider = guardProvider;
        this.streamsProvider = streamsProvider;
    }

    /// A freshness check that reads only the pipeline's own documents and the pipeline (no imports followed), and
    /// takes every pipeline as a build's: for the plan's facts, whose pipelines are the build's.
    ///
    /// @param pipelineShapes Reads the documents a pipeline runs.
    /// @param documentAccess Reads each document, as the user.
    /// @return The check.
    static EventsFreshness ofOwnDocuments(final PipelineShapes pipelineShapes, final DocumentAccess documentAccess) {
        return new EventsFreshness(pipelineShapes, documentAccess, null, null, null);
    }

    /// The pipeline's last code change: the latest save of the documents whose code it runs (as its fingerprint
    /// covers them), of the pipeline itself, and of every XSLT those XSLTs import or include, directly or not.
    ///
    /// @param pipelineUuid A pipeline.
    /// @return When, and which document; [CodeChange#NONE] when none of them can be read (then no Events are old).
    CodeChange codeChange(final String pipelineUuid) {
        CodeChange latest = CodeChange.NONE;
        try {
            latest = later(latest, documentAccess.read(new DocRef(PipelineDoc.TYPE, pipelineUuid), PipelineDoc.class)
                    .map(doc -> CodeChange.of("pipeline", doc))
                    .orElse(CodeChange.NONE));
            final Set<String> seen = new LinkedHashSet<>();
            for (final TranslationDoc doc : pipelineShapes.merged(pipelineUuid).translationDocs(pipelineUuid)) {
                if (doc.inheritedFromTemplate() || !seen.add(doc.doc().getUuid())) {
                    continue;
                }
                final Optional<? extends AbstractDoc> read = XsltDoc.TYPE.equals(doc.doc().getType())
                        ? documentAccess.read(doc.doc(), XsltDoc.class)
                        : documentAccess.read(doc.doc(), TextConverterDoc.class);
                if (read.isEmpty()) {
                    continue;
                }
                latest = later(latest, CodeChange.of(read.get().getType(), read.get()));
                if (read.get() instanceof final XsltDoc xslt) {
                    latest = later(latest, imported(xslt, seen));
                }
            }
        } catch (final RuntimeException e) {
            // Advice for the plan, and a gate that fails open as before: Events of a pipeline that can't be read
            // aren't called old.
            LOGGER.debug(() -> LogUtil.message("Unable to read the code of pipeline {}: {}", pipelineUuid,
                    e.getMessage()), e);
        }
        return latest;
    }

    /// @param createMs      When an Events stream was made.
    /// @param codeChangedMs When its pipeline's code last changed ([CodeChange#atMs]).
    /// @return True if the stream shows what the pipeline's code writes now: made at or after that change.
    static boolean current(final long createMs, final long codeChangedMs) {
        return createMs >= codeChangedMs;
    }

    /// The Events streams among these that a build's pipeline made before its code last changed.
    ///
    /// @param streamIds Streams (any that can't be read, or that no build's pipeline made, are left out).
    /// @return Each old one, in the order given.
    List<Old> old(final Collection<Long> streamIds) {
        final List<Old> old = new ArrayList<>();
        if (streamsProvider == null || NullSafe.isEmptyCollection(streamIds)) {
            return old;
        }
        final Map<String, Optional<CodeChange>> changes = new HashMap<>();
        for (final Long streamId : new LinkedHashSet<>(streamIds)) {
            final Meta meta;
            try {
                meta = streamsProvider.get().meta(streamId);
            } catch (final RuntimeException e) {
                // Said by the tool that reads it.
                continue;
            }
            final String pipeline = NullSafe.get(meta, Meta::getPipelineUuid);
            if (pipeline == null) {
                continue;
            }
            final Optional<CodeChange> change = changes.computeIfAbsent(pipeline, this::buildsCodeChange);
            if (change.isPresent() && !current(meta.getCreateMs(), change.get().atMs())) {
                old.add(new Old(streamId, meta.getParentMetaId(), pipeline, change.get()));
            }
        }
        return old;
    }

    /// What a tool says of old Events, naming the reprocess that makes them anew.
    ///
    /// @param old  Old Events streams, from [#old].
    /// @param then What to do once they are made anew (e.g. `check_events over the new Events streams`).
    /// @return Empty when none are old.
    Optional<String> said(final List<Old> old, final String then) {
        if (NullSafe.isEmptyCollection(old)) {
            return Optional.empty();
        }
        final Map<String, List<Old>> byPipeline = old.stream()
                .collect(Collectors.groupingBy(Old::pipelineUuid, LinkedHashMap::new, Collectors.toList()));
        final List<String> parts = new ArrayList<>();
        byPipeline.forEach((pipeline, streams) -> {
            final CodeChange change = streams.getFirst().change();
            final List<Long> raw = streams.stream()
                    .map(Old::rawStream)
                    .filter(Objects::nonNull)
                    .distinct()
                    .limit(MAX_NAMED)
                    .toList();
            parts.add("Events stream(s) " + ToolText.repr(streams.stream().map(Old::stream).limit(MAX_NAMED)
                    .toList()) + " of pipeline " + pipelineName(pipeline) + " were made before its code last "
                      + "changed (" + change.said() + "), so they show what the old code wrote. Make them "
                      + "anew first: reprocess_streams pipeline_uuid=" + pipeline + " stream_ids="
                      + ToolText.repr(raw) + " (their raw streams), then wait_for_processing");
        });
        return Optional.of(String.join(". ", parts) + "; then " + then + ".");
    }

    /// @param streamIds Events streams a tool was given.
    /// @param then      What to do once they are made anew.
    /// @return What to say when any are old ([#old], [#said]); else empty.
    Optional<String> oldSaid(final Collection<Long> streamIds, final String then) {
        return said(old(streamIds), then);
    }

    // The pipeline's last code change, for a pipeline in a build; empty for any other.
    private Optional<CodeChange> buildsCodeChange(final String pipelineUuid) {
        if (guardProvider != null) {
            try {
                if (guardProvider.get().buildOf(new DocRef(PipelineDoc.TYPE, pipelineUuid)).isEmpty()) {
                    return Optional.empty();
                }
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("Unable to find the build of pipeline {}: {}", pipelineUuid,
                        e.getMessage()), e);
                return Optional.empty();
            }
        }
        final CodeChange change = codeChange(pipelineUuid);
        return change.atMs() > 0
                ? Optional.of(change)
                : Optional.empty();
    }

    // The latest save among the XSLTs an XSLT pulls in, each once.
    private CodeChange imported(final XsltDoc xslt, final Set<String> seen) {
        if (docFinderProvider == null) {
            return CodeChange.NONE;
        }
        CodeChange latest = CodeChange.NONE;
        final ImportClosure closure = XsltImports.closure(docFinderProvider.get(), documentAccess,
                NullSafe.string(xslt.getData()));
        for (final ImportClosure.Document document : closure.documents()) {
            if (!seen.add(document.uuid())) {
                continue;
            }
            latest = later(latest, documentAccess.read(new DocRef(XsltDoc.TYPE, document.uuid()), XsltDoc.class)
                    .map(doc -> CodeChange.of("imported XSLT", doc))
                    .orElse(CodeChange.NONE));
        }
        return latest;
    }

    private String pipelineName(final String pipelineUuid) {
        return documentAccess.findDocRef(pipelineUuid)
                .map(DocRef::getName)
                .map(name -> "'" + name + "'")
                .orElse(pipelineUuid);
    }

    private static CodeChange later(final CodeChange one, final CodeChange other) {
        return other.atMs() > one.atMs()
                ? other
                : one;
    }

    // --------------------------------------------------------------------------------


    /// A pipeline's last code change.
    ///
    /// @param atMs When, in milliseconds (0: none known).
    /// @param what The document saved then: its kind and name (e.g. `XSLT 'ACME-Translation'`).
    record CodeChange(long atMs, String what) {

        /// No change known.
        static final CodeChange NONE = new CodeChange(0L, null);

        static CodeChange of(final String kind, final AbstractDoc doc) {
            return new CodeChange(Objects.requireNonNullElse(doc.getUpdateTimeMs(), 0L),
                    kind + " '" + NullSafe.string(doc.getName()) + "'");
        }

        /// @return It in words: the document and when it was saved.
        String said() {
            return what + " saved " + Instant.ofEpochMilli(atMs);
        }
    }


    // --------------------------------------------------------------------------------


    /// An Events stream made before its pipeline's code last changed.
    ///
    /// @param stream       The Events stream.
    /// @param rawStream    The stream it was made from, or null.
    /// @param pipelineUuid The pipeline that made it.
    /// @param change       The pipeline's last code change.
    record Old(long stream, Long rawStream, String pipelineUuid, CodeChange change) {

    }
}
