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
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.sample.SplitterSpec;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/// The inputs a build's outputs and decisions were made from, by digest (decided by the user, 2026-12-01): each
/// output keeps the digests of the inputs it read when it was made, in the build's record
/// ([BuildRecords#INPUT_DIGESTS]), and one check ([#changed]) names the first input that changed since, so the plan
/// reopens only the step that makes that output again.
///
/// The outputs, and the inputs each is judged by:
///
/// * the catalogue (the event types confirmed into the source notes): the survey;
/// * a pipeline's documentation: the pipeline's code, and for an events pipeline, whose Field mapping steps the
///   survey's examples, the survey too (its mapping and XSLT are judged by the Field mapping's own mark,
///   [BuildChecks]);
/// * a pipeline's evaluation report: its code;
/// * an index plan: the build's translation mappings, which make the Events it indexes;
/// * a translation saved from a mapping (build_translation_xslt): the catalogue's content, which its rules follow
///   (decided by the user, 2026-12-02).
///
/// The user's go-ahead with a survey as it is stands with the survey itself, until reading on finds a new kind of
/// event (SurveyDoc). Outputs made before their inputs were kept are not judged.
class InputDigests {

    /// The survey: the kinds of event (shape signatures) the build's survey docs found.
    static final String SURVEY = "survey";
    /// A pipeline's code, as [EventsFreshness#codeDigest] digests it.
    static final String CODE = "code";
    /// The build's translation mappings, as their XSLTs keep them.
    static final String MAPPING = "mapping";
    /// The catalogue, as an output.
    static final String CATALOGUE = "catalogue";
    /// The catalogue's content, as an input: its event types, catch-all and scope, whatever their counts.
    static final String CATALOGUE_CONTENT = "catalogue content";
    /// Kept with the catalogue beside the survey's digest: the survey's kinds of event it was confirmed over, so the
    /// kinds found since can be told ([#catalogueReopened]). Not an input judged by [#changed].
    static final String SURVEY_KINDS = "survey kinds";

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(InputDigests.class);

    private final Provider<BuildRecords> recordsProvider;
    private final Provider<WriteGuard> guardProvider;
    private final DocumentAccess documentAccess;
    private final Provider<EventsFreshness> freshnessProvider;

    /// @param recordsProvider   The builds' records, where the digests are kept.
    /// @param guardProvider     Finds a build's documents, and the build a pipeline is in.
    /// @param documentAccess    Reads the survey docs and XSLTs, as the user.
    /// @param freshnessProvider Digests a pipeline's code.
    @Inject
    InputDigests(final Provider<BuildRecords> recordsProvider,
                 final Provider<WriteGuard> guardProvider,
                 final DocumentAccess documentAccess,
                 final Provider<EventsFreshness> freshnessProvider) {
        this.recordsProvider = recordsProvider;
        this.guardProvider = guardProvider;
        this.documentAccess = documentAccess;
        this.freshnessProvider = freshnessProvider;
    }

    /// @param pipelineUuid A pipeline.
    /// @return The output that is its documentation.
    static String documentation(final String pipelineUuid) {
        return "documentation " + pipelineUuid;
    }

    /// @param pipelineUuid A pipeline.
    /// @return The output that is its evaluation report.
    static String evaluation(final String pipelineUuid) {
        return "evaluation " + pipelineUuid;
    }

    /// @param xsltUuid A translation XSLT.
    /// @return The output that is the translation it holds.
    static String translation(final String xsltUuid) {
        return "translation " + xsltUuid;
    }

    /// @param indexName An index.
    /// @return The output that is the build's plan for it.
    static String indexPlan(final String indexName) {
        return "index plan " + indexName;
    }

    /// Keeps the digests of the inputs an output is made from now, in place of those kept before. A convenience:
    /// an output whose inputs can't be kept is still made, and is then not judged.
    ///
    /// @param build        The build, or null (nothing kept).
    /// @param output       The output ([#CATALOGUE], [#documentation], ...).
    /// @param pipelineUuid The pipeline whose code is an input, or null.
    /// @param inputs       The inputs it is made from ([#SURVEY], [#CODE], [#MAPPING]).
    void record(final String build, final String output, final String pipelineUuid, final List<String> inputs) {
        if (NullSafe.isBlankString(build)) {
            return;
        }
        try {
            final Map<String, String> now = now(build, pipelineUuid, inputs);
            if (CATALOGUE.equals(output) && now.containsKey(SURVEY)) {
                now.put(SURVEY_KINDS, String.join("\n", NewSurveyKinds.kinds(surveyStates(build))));
            }
            if (!now.isEmpty()) {
                recordsProvider.get().rememberInputDigests(build, output, now);
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Inputs of {} not kept in build {}: {}", output, build,
                    e.getMessage()), e);
        }
    }

    /// The one staleness check: which input of an output changed since it was made.
    ///
    /// @param build        The build, or null.
    /// @param output       The output.
    /// @param pipelineUuid The pipeline whose code is an input, or null.
    /// @return The first input kept with it whose digest is not what it is now; empty when none changed, none were
    /// kept, or they can't be read now.
    Optional<Changed> changed(final String build, final String output, final String pipelineUuid) {
        if (NullSafe.isBlankString(build)) {
            return Optional.empty();
        }
        try {
            final Map<String, String> kept = recordsProvider.get().inputDigests(build, output);
            if (kept.isEmpty()) {
                return Optional.empty();
            }
            return firstChanged(kept, now(build, pipelineUuid, List.copyOf(kept.keySet())))
                    .map(input -> new Changed(input, said(input)));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Inputs of {} in build {} not checked: {}", output, build,
                    e.getMessage()), e);
            return Optional.empty();
        }
    }

    /// The catalogue's staleness, as the plan reopens it (decided by the user 2026-12-07): its survey changed since it
    /// was confirmed, and the survey found new kinds of event that nothing in it recognises ([NewSurveyKinds]). New
    /// kinds an event type or a drop rule takes leave it confirmed. Where the kinds it was confirmed over weren't kept
    /// (a catalogue confirmed before they were), or it can't be read, any change of the survey reopens it, as before.
    ///
    /// @param build The build, or null.
    /// @return The change, said with the kinds nothing recognises; empty when it stands.
    Optional<Changed> catalogueReopened(final String build) {
        final Optional<Changed> changed = changed(build, CATALOGUE, null);
        if (changed.isEmpty() || !SURVEY.equals(changed.get().input())) {
            return changed;
        }
        try {
            final String keptKinds = recordsProvider.get().inputDigests(build, CATALOGUE).get(SURVEY_KINDS);
            if (keptKinds == null) {
                return changed;
            }
            final Optional<CatalogueRead> read = catalogueRead(build);
            if (read.isEmpty()) {
                return changed;
            }
            final Catalogue catalogue = read.get().catalogue();
            final Map<String, Object> readBy = read.get().reading();
            final List<Map<String, Object>> states = surveyStates(build);
            final int cut = read.get().cut();
            // Judged once while nothing it is judged from changes (a plan status is computed often).
            final String key = XsltCode.sha256(ToolJson.dumpsSortedKeys(Arrays.asList(build, surveyDigest(states),
                    catalogueDigest(catalogue), readBy, read.get().splitterText(), keptKinds, cut)));
            final List<String> unrecognised = NewSurveyKinds.unrecognisedKept(key, catalogue, states,
                    Set.copyOf(List.of(keptKinds.split("\n"))), readBy, read.get().splitter(), build, cut);
            return unrecognised.isEmpty()
                    ? Optional.empty()
                    : Optional.of(new Changed(SURVEY, "the survey found " + unrecognised.size() + " new kind(s) of "
                                                      + "event that no event type or drop rule recognises ("
                                                      + String.join(", ", unrecognised.subList(0, Math.min(5,
                            unrecognised.size()))) + (unrecognised.size() > 5
                            ? ", ..."
                            : "") + ")"));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("The new kinds of build {} weren't judged: {}", build,
                    e.getMessage()), e);
            return changed;
        }
    }

    /// The build's catalogue with how its records are read: the reading its calls were given, else that of the
    /// translation mapping kept with one of the build's XSLTs, else none (the draft's); the build's Data Splitter;
    /// and where processing cuts JSON strings.
    ///
    /// @param build The build.
    /// @return Them; empty where the build has no catalogue.
    Optional<CatalogueRead> catalogueRead(final String build) {
        final Map<String, Object> notes = TranslationBuilds.notesInBuild(guardProvider.get(), documentAccess, build);
        final Catalogue catalogue = SourceNotes.catalogue(notes);
        if (catalogue == null) {
            return Optional.empty();
        }
        final Map<String, Object> reading = JsonValues.map(CatalogueEventTypesTool.confirming(notes)
                .get(CatalogueEventTypesTool.READING));
        final String splitterText = TranslationBuilds.dataSplitterIn(guardProvider.get(), documentAccess, build)
                .map(Map.Entry::getValue)
                .orElse(null);
        return Optional.of(new CatalogueRead(catalogue, reading != null
                ? reading
                : keptReading(build), splitterText, splitterText == null
                ? null
                : SplitterSpec.ofConverter(splitterText), LongValues.cutLength(recordsProvider.get(), build)));
    }

    /// @param pipelineUuid A pipeline.
    /// @return The build it is in; empty when none.
    Optional<String> buildOf(final String pipelineUuid) {
        try {
            return guardProvider.get().buildOf(new DocRef(PipelineDoc.TYPE, pipelineUuid));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No build found for pipeline {}: {}", pipelineUuid,
                    e.getMessage()), e);
            return Optional.empty();
        }
    }

    /// @param kept The digests an output was made from, by input.
    /// @param now  The digests of those inputs now; an input missing can't be judged.
    /// @return The first input kept whose digest differs now.
    static Optional<String> firstChanged(final Map<String, String> kept, final Map<String, String> now) {
        return kept.entrySet().stream()
                .filter(entry -> now.containsKey(entry.getKey()))
                .filter(entry -> !entry.getValue().equals(now.get(entry.getKey())))
                .map(Map.Entry::getKey)
                .findFirst();
    }

    /// @param input An input.
    /// @return What changed, in words, as a staleness check says it.
    static String said(final String input) {
        return switch (input) {
            case SURVEY -> "the survey (it found new kinds of event since)";
            case CODE -> "the pipeline's current code";
            case MAPPING -> "the translation's current mapping";
            case CATALOGUE_CONTENT -> "the catalogue was confirmed again with other event types or ways";
            default -> input;
        };
    }

    /// @param states Survey states.
    /// @return The digest of the kinds of event they found, as survey_feed counts them: their shape signatures, in
    /// order, a shape whose text template widens known ones taken as those ([SurveyDoc#kindsOf]).
    static String surveyDigest(final List<Map<String, Object>> states) {
        // The kinds of event as survey_feed counts them: a known kind's template widened since is the same kind.
        return XsltCode.sha256(String.join("\n", NewSurveyKinds.kinds(states)));
    }

    /// @param catalogue A catalogue, or null.
    /// @return The digest of what it says: its event types, catch-all and scope, leaving out the counts a check
    /// keeps on it (the shapes its catch-all caught, the feeds it was checked against), which a survey read on
    /// changes; null for none.
    static String catalogueDigest(final Catalogue catalogue) {
        if (catalogue == null) {
            return null;
        }
        final Map<String, Object> json = new LinkedHashMap<>(catalogue.toJson());
        json.remove(Catalogue.CHECKED_FEEDS);
        // Read from the translation saved, so no change of the catalogue that reopens it.
        json.remove(Catalogue.KEPT_UNKNOWN);
        final Map<String, Object> catchAll = new LinkedHashMap<>(JsonValues.mapOrEmpty(json.get("catch_all")));
        catchAll.remove("caught");
        json.put("catch_all", catchAll);
        return XsltCode.sha256(ToolJson.dumpsSortedKeys(json));
    }

    // Each input's digest now; an input that can't be read is left out.
    private Map<String, String> now(final String build, final String pipelineUuid, final List<String> inputs) {
        final Map<String, String> now = new LinkedHashMap<>();
        for (final String input : inputs) {
            switch (input) {
                case SURVEY -> now.put(SURVEY, surveyDigest(surveyStates(build)));
                case MAPPING -> now.put(MAPPING, mappingDigest(build));
                case CATALOGUE_CONTENT -> NullSafe.consume(catalogueDigest(SourceNotes.catalogue(
                        TranslationBuilds.notesInBuild(guardProvider.get(), documentAccess, build))),
                        digest -> now.put(CATALOGUE_CONTENT, digest));
                case SURVEY_KINDS -> {
                    // Kept beside the survey's digest, never judged.
                }
                case CODE -> {
                    if (pipelineUuid != null) {
                        freshnessProvider.get().codeDigest(pipelineUuid).ifPresent(digest -> now.put(CODE, digest));
                    }
                }
                default -> LOGGER.debug("Unknown input {}", input);
            }
        }
        return now;
    }

    // The survey states of the build's survey docs.
    private List<Map<String, Object>> surveyStates(final String build) {
        return guardProvider.get().folderContents(build).stream()
                .filter(doc -> DocumentationDoc.TYPE.equals(doc.type())
                               && StroomBuildFacts.isSurvey(doc.name()))
                .map(doc -> documentAccess.read(doc.docRef(), DocumentationDoc.class)
                        .map(read -> SurveyDoc.readState(BuildRecords.bodyText(read)))
                        .orElse(null))
                .filter(state -> state != null)
                .toList();
    }

    // The reading keys of the translation mapping kept with one of the build's XSLTs, as the catalogue reads its
    // records by it where its calls were given no reading; null where none is kept.
    private Map<String, Object> keptReading(final String build) {
        for (final WriteGuard.BuildDoc doc : guardProvider.get().folderContents(build)) {
            if (!XsltDoc.TYPE.equals(doc.type())) {
                continue;
            }
            final Optional<Map<String, Object>> mapping = documentAccess.read(doc.docRef(), XsltDoc.class)
                    .flatMap(xslt -> KeptMapping.readMapping(xslt.getDescription()))
                    .filter(kept -> KeptMapping.TRANSLATION.equals(kept.kind()))
                    .map(kept -> JsonValues.map(kept.payload().get("mapping")));
            if (mapping.isPresent()) {
                final Map<String, Object> reading = new LinkedHashMap<>();
                TranslationMapping.READING_KEYS.forEach(key -> {
                    if (mapping.get().get(key) != null) {
                        reading.put(key, mapping.get().get(key));
                    }
                });
                return reading;
            }
        }
        return null;
    }

    // The digest of the translation mappings the build's XSLTs keep, by XSLT.
    private String mappingDigest(final String build) {
        final Map<String, String> mappings = new TreeMap<>();
        guardProvider.get().folderContents(build).stream()
                .filter(doc -> XsltDoc.TYPE.equals(doc.type()))
                .forEach(doc -> documentAccess.read(doc.docRef(), XsltDoc.class)
                        .flatMap(xslt -> KeptMapping.readMapping(xslt.getDescription()))
                        .filter(kept -> KeptMapping.TRANSLATION.equals(kept.kind()))
                        .ifPresent(kept -> mappings.put(doc.uuid(), XsltCode.sha256(ToolJson.dumpsSortedKeys(
                                kept.payload())))));
        return XsltCode.sha256(mappings.toString());
    }


    // --------------------------------------------------------------------------------


    /// An input of an output that changed since it was made.
    ///
    /// @param input The input ([#SURVEY], [#CODE], [#MAPPING]).
    /// @param said  It in words.
    record Changed(String input, String said) {

    }

    /// A build's catalogue, with how its records are read.
    ///
    /// @param catalogue    The catalogue.
    /// @param reading      Its reading keys, or null for the draft's.
    /// @param splitterText The build's Data Splitter's text, or null.
    /// @param splitter     The build's Data Splitter, or null.
    /// @param cut          Where processing cuts JSON strings.
    record CatalogueRead(Catalogue catalogue,
                         Map<String, Object> reading,
                         String splitterText,
                         SplitterSpec splitter,
                         int cut) {

    }
}
