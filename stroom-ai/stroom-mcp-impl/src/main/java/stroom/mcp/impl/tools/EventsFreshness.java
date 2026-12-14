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
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.generation.ImportClosure;
import stroom.ai.impl.tools.processing.MergedPipeline;
import stroom.ai.impl.tools.processing.MergedPipeline.TranslationDoc;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.docref.DocRef;
import stroom.docstore.api.DocFinder;
import stroom.docstore.shared.AbstractDoc;
import stroom.meta.shared.Meta;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.TextConverterDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.pipeline.shared.data.PipelineElementType;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.HasData;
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
import java.util.TreeMap;
import java.util.stream.Collectors;

/// Whether Events streams show what their pipeline's code writes now. An Events stream is current when it was made
/// after the pipeline's code last changed: the code of its own XSLTs and text converters (those its code fingerprint
/// covers, [BuildRecords#codeFingerprint]), of the XSLTs it inherits from its templates and runs (a template's
/// decoration step), of the pipeline itself, and of every XSLT those XSLTs pull in through their imports and includes
/// ([ImportClosure]); a save that changes no code is no change ([#codeChange]). Code is compared as it bears on what
/// the pipeline writes: XSLTs and Data Splitters without comments, the XML declaration or whitespace between tags
/// ([SignificantCode]), and of the pipeline's settings only those that bear on its output (a Writer's or
/// Destination's settings only where they name a document). Only pipelines in a build are judged: a production
/// pipeline's Events are not the build's to make again.
///
/// The one place the build's tools tell old Events from current ones: the plan's `processed` step, check_events
/// (which refuses old Events, decided by the user 2026-12-01) and the tools that read Events for an index.
class EventsFreshness {

    /// The key, in a pipeline's build record entry, of its code's digest (`digest`) and when that code was first
    /// seen (`at`, milliseconds, and `what`, the document saved then).
    static final String CODE_SINCE = "code_since";

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(EventsFreshness.class);
    // The most stream ids named in what is said.
    private static final int MAX_NAMED = 20;
    // The element categories whose settings change only how and where the output is kept, not what it is.
    private static final Set<PipelineElementType.Category> OUTPUT_ONLY_CATEGORIES = Set.of(
            PipelineElementType.Category.WRITER, PipelineElementType.Category.DESTINATION);

    private final PipelineShapes pipelineShapes;
    private final DocumentAccess documentAccess;
    // Finds the XSLTs an import names; none where only the pipeline's own documents are read.
    private final Provider<DocFinder> docFinderProvider;
    // Says which build a pipeline is in; none where every pipeline is taken as one of a build's.
    private final Provider<WriteGuard> guardProvider;
    // Reads each stream's meta; none where only [#codeChange] is used.
    private final Provider<StreamReader> streamsProvider;
    // Keeps when each pipeline's code was first seen as it is now; none where the latest save is taken instead.
    private final Provider<BuildRecords> recordsProvider;
    // The category of each pipeline element type; none where every setting is taken to bear on the output.
    private PipelinePropertyTypes propertyTypes;

    /// @param pipelineShapes    Reads the documents a pipeline runs.
    /// @param documentAccess    Reads each document, as the user.
    /// @param docFinderProvider Finds the XSLTs an import names.
    /// @param guardProvider     Says which build a pipeline is in.
    /// @param streamsProvider   Reads each stream's meta.
    /// @param recordsProvider   Keeps when each pipeline's code was first seen as it is now.
    @Inject
    EventsFreshness(final PipelineShapes pipelineShapes,
                    final DocumentAccess documentAccess,
                    final Provider<DocFinder> docFinderProvider,
                    final Provider<WriteGuard> guardProvider,
                    final Provider<StreamReader> streamsProvider,
                    final Provider<BuildRecords> recordsProvider) {
        this.pipelineShapes = pipelineShapes;
        this.documentAccess = documentAccess;
        this.docFinderProvider = docFinderProvider;
        this.guardProvider = guardProvider;
        this.streamsProvider = streamsProvider;
        this.recordsProvider = recordsProvider;
    }

    /// How the pipeline element types are told apart (set by injection; none in tests that make the check
    /// themselves, where every element's settings are taken to bear on what the pipeline writes).
    ///
    /// @param propertyTypes Gives each element type's category.
    @Inject
    void setPropertyTypes(final PipelinePropertyTypes propertyTypes) {
        this.propertyTypes = propertyTypes;
    }

    /// A freshness check that reads only the documents the pipeline runs and the pipeline (no imports followed), and
    /// takes every pipeline as a build's: for the plan's facts, whose pipelines are the build's.
    ///
    /// @param pipelineShapes Reads the documents a pipeline runs.
    /// @param documentAccess Reads each document, as the user.
    /// @return The check.
    static EventsFreshness ofOwnDocuments(final PipelineShapes pipelineShapes, final DocumentAccess documentAccess) {
        return new EventsFreshness(pipelineShapes, documentAccess, null, null, null, null);
    }

    /// The pipeline's last code change: when the code it runs last changed (the documents its fingerprint covers,
    /// the XSLTs it inherits from its templates, the pipeline's own elements and properties, and every XSLT those
    /// XSLTs import or include, directly or not).
    /// A save that changes no code (an XSLT's description, its version history comment, a source notes link) is no
    /// change: for a pipeline in a build, the digest of the code it was last processed with is kept in its record
    /// entry with the time that code was first seen ([#CODE_SINCE], recorded by [#recordCodeChange]), and that time
    /// is used while the code stays the same. Code changed since, or never processed, is dated by the latest save of
    /// those documents. Without the build's record, the latest save is used. Nothing is written: this is for read
    /// paths (build_status, check_events and the tools that read Events for an index).
    ///
    /// @param pipelineUuid A pipeline.
    /// @return When, and which document; [CodeChange#NONE] when none of them can be read (then no Events are old).
    CodeChange codeChange(final String pipelineUuid) {
        final Code code = code(pipelineUuid);
        return code.digest() == null
                ? code.latest()
                : sinceCodeChanged(pipelineUuid, code.digest(), code.latest(), false);
    }

    /// As [#codeChange], recording the code in the pipeline's build record entry ([#CODE_SINCE]) where it is new or
    /// changed: for the processing calls (create_processor_filter, reprocess_streams), before they process, so the
    /// Events they make are current while the code stays the same, whatever is saved later that changes no code.
    /// Events made before the change stay old.
    ///
    /// @param pipelineUuid A pipeline.
    /// @return When its code last changed, as [#codeChange] says it.
    CodeChange recordCodeChange(final String pipelineUuid) {
        final Code code = code(pipelineUuid);
        return code.digest() == null
                ? code.latest()
                : sinceCodeChanged(pipelineUuid, code.digest(), code.latest(), true);
    }

    /// The digest of the code a pipeline runs, as [#codeChange] judges it (the code its build record entry keeps
    /// in [#CODE_SINCE]): an input of the outputs made from it, such as its documentation ([InputDigests]).
    ///
    /// @param pipelineUuid A pipeline.
    /// @return The digest; empty when its code can't be read.
    Optional<String> codeDigest(final String pipelineUuid) {
        return Optional.ofNullable(code(pipelineUuid).digest());
    }

    // The code the pipeline runs: its latest save, and the digest of it all (null when it can't be read).
    private Code code(final String pipelineUuid) {
        CodeChange latest = CodeChange.NONE;
        final Map<String, String> code = new TreeMap<>();
        try {
            final Optional<PipelineDoc> pipeline = documentAccess.read(new DocRef(PipelineDoc.TYPE, pipelineUuid),
                    PipelineDoc.class);
            final MergedPipeline merged = pipelineShapes.merged(pipelineUuid);
            if (pipeline.isPresent()) {
                latest = later(latest, CodeChange.of("pipeline", pipeline.get()));
                code.put("pipeline", XsltCode.sha256(settingsThatBearOnOutput(merged)));
            }
            // A template's elements and settings are the pipeline's too.
            for (final DocRef template : merged.templateChain()) {
                if (template != null && !pipelineUuid.equals(template.getUuid())) {
                    latest = later(latest, documentAccess.read(template, PipelineDoc.class)
                            .map(doc -> CodeChange.of("template pipeline", doc))
                            .orElse(CodeChange.NONE));
                }
            }
            final Set<String> seen = new LinkedHashSet<>();
            for (final TranslationDoc doc : merged.translationDocs(pipelineUuid)) {
                // A template's XSLT (a decoration step after the translation, say) runs as the pipeline's own do, so
                // a change of it changes what the pipeline writes; a template's text converter is left to the
                // pipeline, which sets its own.
                final boolean inheritedCode = doc.inheritedFromTemplate()
                                              && !XsltDoc.TYPE.equals(doc.doc().getType());
                if (inheritedCode || !seen.add(doc.doc().getUuid())) {
                    continue;
                }
                final Optional<? extends AbstractDoc> read = XsltDoc.TYPE.equals(doc.doc().getType())
                        ? documentAccess.read(doc.doc(), XsltDoc.class)
                        : documentAccess.read(doc.doc(), TextConverterDoc.class);
                if (read.isEmpty()) {
                    continue;
                }
                latest = later(latest, CodeChange.of(read.get().getType(), read.get()));
                code.put(read.get().getUuid(), documentDigest(read.get()));
                if (read.get() instanceof final XsltDoc xslt) {
                    latest = later(latest, imported(xslt, seen, code));
                }
            }
        } catch (final RuntimeException e) {
            // Advice for the plan, and a gate that fails open as before: Events of a pipeline that can't be read
            // aren't called old.
            LOGGER.debug(() -> LogUtil.message("Unable to read the code of pipeline {}: {}", pipelineUuid,
                    e.getMessage()), e);
            return new Code(latest, null);
        }
        return new Code(latest, XsltCode.sha256(code.toString()));
    }

    // When the code was first seen as it is now, as the pipeline's record entry keeps it; where the code is new or
    // changed, its latest save, recorded when asked to (processing). The latest save for a pipeline outside a build
    // or without its record.
    private CodeChange sinceCodeChanged(final String pipelineUuid,
                                        final String digest,
                                        final CodeChange latest,
                                        final boolean record) {
        if (recordsProvider == null || guardProvider == null || latest.atMs() == 0) {
            return latest;
        }
        try {
            final DocRef ref = new DocRef(PipelineDoc.TYPE, pipelineUuid);
            final String build = guardProvider.get().buildOf(ref).orElse(null);
            if (NullSafe.isBlankString(build)) {
                return latest;
            }
            final Map<String, Object> since = JsonValues.mapOrEmpty(recordsProvider.get().entry(build, pipelineUuid)
                    .get(CODE_SINCE));
            if (digest.equals(since.get("digest")) && since.get("at") instanceof final Number at) {
                return new CodeChange(at.longValue(), JsonValues.text(since.get("what")));
            }
            if (!record) {
                return latest;
            }
            final Map<String, Object> now = new LinkedHashMap<>();
            now.put("digest", digest);
            now.put("at", latest.atMs());
            now.put("what", latest.what());
            recordsProvider.get().update(build, ref, entry -> entry.put(CODE_SINCE, now));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Unable to keep when pipeline {}'s code changed: {}", pipelineUuid,
                    e.getMessage()), e);
        }
        return latest;
    }

    // The digest of a document's code, as it bears on what is written ([SignificantCode]): an XSLT's, or a Data
    // Splitter's. Any other text converter (an XML Fragment's wrapper, whose comments and whitespace are part of the
    // XML the translation reads) only without the version history comment.
    private static String documentDigest(final AbstractDoc doc) {
        final String data = doc instanceof final HasData hasData
                ? NullSafe.string(hasData.getData())
                : "";
        final boolean significantOnly = doc instanceof XsltDoc
                                        || (doc instanceof final TextConverterDoc converter
                                            && converter.getConverterType()
                                               == TextConverterDoc.TextConverterType.DATA_SPLITTER);
        return XsltCode.sha256(significantOnly
                ? SignificantCode.of(data)
                : XsltCode.strip(data));
    }

    // The pipeline's settings that bear on what it writes, as text to digest: its elements and their types, the
    // links between them, its reference loaders, and its elements' properties, all with what it inherits. A Writer's
    // or Destination's properties (how its output is encoded, rolled, named or stored, e.g. a stream appender's roll
    // size) are left out but for those naming a document. Where an element's type isn't known, its properties all
    // count. A document is digested by its type and UUID, so a rename is no change.
    private String settingsThatBearOnOutput(final MergedPipeline merged) {
        final Map<String, PipelineElementType.Category> categories = propertyTypes == null
                ? Map.of()
                : propertyTypes.categories();
        final Map<String, Object> properties = new TreeMap<>();
        merged.properties().forEach((property, value) -> {
            final PipelineElementType.Category category = categories.get(merged.elements()
                    .get(property.element()));
            final boolean document = value instanceof Map;
            final boolean outputOnly = category != null && OUTPUT_ONLY_CATEGORIES.contains(category);
            if (document || !outputOnly) {
                properties.put(property.element() + "." + property.name(), document
                        ? documentKey((Map<?, ?>) value)
                        : value);
            }
        });
        final Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("elements", new TreeMap<>(merged.elements()));
        settings.put("links", new TreeMap<>(merged.links()));
        settings.put("properties", properties);
        settings.put("references", merged.references().stream()
                .map(reference -> String.join("|", NullSafe.string(reference.getElement()),
                        NullSafe.string(reference.getName()),
                        NullSafe.get(reference.getPipeline(), DocRef::getUuid),
                        NullSafe.get(reference.getFeed(), DocRef::getUuid),
                        NullSafe.string(reference.getStreamType())))
                .sorted()
                .toList());
        return NullSafe.string(JsonUtil.writeValueAsString(settings, false));
    }

    private static String documentKey(final Map<?, ?> document) {
        return document.get("type") + ":" + document.get("uuid");
    }

    /// @param createMs      When an Events stream was made.
    /// @param codeChangedMs When its pipeline's code last changed ([CodeChange#atMs]).
    /// @return True if the stream shows what the pipeline's code writes now: made at or after that change.
    static boolean current(final long createMs, final long codeChangedMs) {
        return createMs >= codeChangedMs;
    }

    /// The Events streams among these that a build's pipeline made before its code last changed. The code that made
    /// the newest current one of each pipeline is noted ([#noteMade]).
    ///
    /// @param streamIds Streams (any that can't be read, or that no build's pipeline made, are left out).
    /// @return Each old one, in the order given.
    List<Old> old(final Collection<Long> streamIds) {
        final List<Old> old = new ArrayList<>();
        if (streamsProvider == null || NullSafe.isEmptyCollection(streamIds)) {
            return old;
        }
        final Map<String, Optional<Judged>> judged = new HashMap<>();
        // The newest current stream of each pipeline, to note the code that made it.
        final Map<String, Long> newestCurrent = new HashMap<>();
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
            final Optional<Judged> pipelineCode = judged.computeIfAbsent(pipeline, this::buildsCode);
            if (pipelineCode.isEmpty()) {
                continue;
            }
            final CodeChange change = pipelineCode.get().change();
            if (!current(meta.getCreateMs(), change.atMs())) {
                old.add(new Old(streamId, meta.getParentMetaId(), pipeline, change));
            } else {
                newestCurrent.merge(pipeline, meta.getCreateMs(), Math::max);
            }
        }
        newestCurrent.forEach((pipeline, createMs) -> judged.get(pipeline)
                .ifPresent(pipelineCode -> noteCurrent(pipeline, pipelineCode.code(), createMs)));
        return old;
    }

    /// Notes that a pipeline made a stream (Events, say) at a time: if that was at or after the latest save of the
    /// code it runs, the stream was made by the code as it is now, so that code is recorded in the pipeline's build
    /// record entry ([#CODE_SINCE]), as [#recordCodeChange] does, where it isn't yet. A later save that changes no
    /// code then leaves the stream current, though it was made without a processing call recording the code (e.g. a
    /// filter enabled in Stroom). A stream made before the latest save records nothing: the code then may not be the
    /// code that made it. Only a pipeline in a build is recorded.
    ///
    /// @param pipelineUuid The pipeline that made the stream.
    /// @param createMs     When the stream was made.
    void noteMade(final String pipelineUuid, final long createMs) {
        if (recordsProvider == null || guardProvider == null || pipelineUuid == null) {
            return;
        }
        noteCurrent(pipelineUuid, code(pipelineUuid), createMs);
    }

    // Records the code, as noteMade says, when the stream was made at or after its latest save.
    private void noteCurrent(final String pipelineUuid, final Code code, final long createMs) {
        if (code.digest() == null || code.latest().atMs() == 0 || createMs < code.latest().atMs()) {
            return;
        }
        sinceCodeChanged(pipelineUuid, code.digest(), code.latest(), true);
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

    // The pipeline's code and its last change, for a pipeline in a build; empty for any other, or when no change is
    // known.
    private Optional<Judged> buildsCode(final String pipelineUuid) {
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
        final Code code = code(pipelineUuid);
        final CodeChange change = code.digest() == null
                ? code.latest()
                : sinceCodeChanged(pipelineUuid, code.digest(), code.latest(), false);
        return change.atMs() > 0
                ? Optional.of(new Judged(code, change))
                : Optional.empty();
    }

    // The latest save among the XSLTs an XSLT pulls in, each once.
    private CodeChange imported(final XsltDoc xslt, final Set<String> seen, final Map<String, String> code) {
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
            final Optional<XsltDoc> read = documentAccess.read(new DocRef(XsltDoc.TYPE, document.uuid()),
                    XsltDoc.class);
            if (read.isPresent()) {
                latest = later(latest, CodeChange.of("imported XSLT", read.get()));
                code.put(document.uuid(), documentDigest(read.get()));
            }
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


    // --------------------------------------------------------------------------------


    // The code a pipeline runs: its latest save, and the digest of it all (null when it couldn't be read).
    private record Code(CodeChange latest, String digest) {

    }


    // --------------------------------------------------------------------------------


    // A pipeline's code, and when it last changed as [#codeChange] says it.
    private record Judged(Code code, CodeChange change) {

    }
}
