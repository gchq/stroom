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

import stroom.ai.impl.tools.FeedDocNames;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.draft.GroupCatalogues;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;
import stroom.pipeline.shared.PipelineDoc;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// What a build's pipelines still lack before promotion: a clean step of their current code (recorded in the build's
/// record), a Documentation doc (for new pipelines), an Elasticsearch index template agreed and the sample indexed and
/// verified (for indexing pipelines), a Field mapping section that matches the current mapping and XSLT, an XSLT
/// that is what its mapping generates ([GeneratedDrift]), and an aggregated feed's modules it imports not edited by
/// hand since the tools saved them (each said once, not holding promotion up); and the vendor documentation the
/// catalogue's event types rest on kept with the source ([#documentationNotKept]), which promotion waits for.
class BuildChecks {

    /// Said of a check promotion waits for, rather than one shown in the approval: documentation left behind by the
    /// build's own change to a mapping or XSLT (asked for by the user, after an agent promoted with it stale and then
    /// made a second doc trying to fix it). Not when the XSLT was changed by hand: that stays a warning, so a user's
    /// own edits never hold a promotion up.
    static final String BLOCKS = " (promotion waits for this)";

    /// How a check says a pipeline's documentation is older than an input it was made from: followed by the input.
    static final String DOCUMENTATION_PREDATES = "the documentation predates ";

    private static final Pattern DOC_MARK = Pattern.compile("<!-- stroom-mcp field-mapping ([0-9a-f]{16}) -->");

    private final BuildRecords buildRecords;
    private final PipelineShapes pipelineShapes;
    private final IndexTemplateAgreements agreements;
    private final KeptMappings keptMappings;
    private final DocumentAccess documentAccess;
    private final GeneratedDrift mappingDrift;
    // Each build's latest index plan; none in tests that make the checks themselves.
    private Provider<IndexPlans> plansProvider;
    // What each output was made from; none in tests that make the checks themselves.
    private Provider<InputDigests> inputsProvider;

    @Inject
    BuildChecks(final BuildRecords buildRecords,
                final PipelineShapes pipelineShapes,
                final IndexTemplateAgreements agreements,
                final KeptMappings keptMappings,
                final DocumentAccess documentAccess,
                final GeneratedDrift mappingDrift) {
        this.buildRecords = buildRecords;
        this.pipelineShapes = pipelineShapes;
        this.agreements = agreements;
        this.keptMappings = keptMappings;
        this.documentAccess = documentAccess;
        this.mappingDrift = mappingDrift;
    }

    /// @param plans Says where an indexing XSLT is behind the build's latest plan for its index (set by injection).
    @Inject
    void setPlans(final Provider<IndexPlans> plans) {
        this.plansProvider = plans;
    }

    /// @param inputs Says which input of a pipeline's documentation or evaluation report changed since it was
    ///               written (set by injection).
    @Inject
    void setInputs(final Provider<InputDigests> inputs) {
        this.inputsProvider = inputs;
    }

    /// @param docs A build's documents, as the plan lists them (`type`, `uuid`, `name`, `working_copy_of`).
    /// @return What its pipelines still lack, each as a line naming the pipeline.
    List<String> checks(final List<Map<String, Object>> docs) {
        final Map<String, Map<String, Object>> documented = new LinkedHashMap<>();
        docs.stream()
                .filter(doc -> DocumentationDoc.TYPE.equals(doc.get("type")))
                .forEach(doc -> documented.put(String.valueOf(doc.get("name")), doc));
        final List<String> problems = new ArrayList<>();
        final Set<String> modulesSaid = new HashSet<>();
        for (final Map<String, Object> doc : docs) {
            if (PipelineDoc.TYPE.equals(doc.get("type"))) {
                check(doc, documented, problems, modulesSaid);
            }
        }
        documentationNotKept(docs).ifPresent(problems::add);
        return problems;
    }

    /// The vendor documentation a build's catalogue rests on, not kept with the source: event types proposed from
    /// documentation (basis `documentation`) while the source notes neither keep a document (record_source_notes
    /// `documents`, the text the user pasted or attached, kept verbatim beside the feed) nor reference one (a Stroom
    /// doc or web link the user named). The basis is the signal that documentation was given: recorded with each
    /// event type as it is proposed, kept in the notes whatever the chat (a client of /mcp included), and set only
    /// when the agent says the event type comes from documentation. Seen in eval case 152 (2026-12-05): the user
    /// attached the vendor's event reference, the new event types were proposed from it, and it was never kept.
    ///
    /// @param docs A build's documents, as the plan lists them (`type`, `uuid`, `name`).
    /// @return What to do, said as a check promotion waits for; empty when no event type rests on documentation, or
    /// the notes keep or reference some.
    Optional<String> documentationNotKept(final List<Map<String, Object>> docs) {
        for (final Map<String, Object> doc : docs) {
            final String name = String.valueOf(doc.get("name"));
            if (!DocumentationDoc.TYPE.equals(doc.get("type"))
                || !FeedDocNames.isNamed(name, FeedDocNames.SOURCE_NOTES)) {
                continue;
            }
            final Map<String, Object> notes = documentAccess.read(new DocRef(DocumentationDoc.TYPE,
                            String.valueOf(doc.get("uuid"))), DocumentationDoc.class)
                    .map(found -> SourceNotes.readNotes(NullSafe.string(found.getData())))
                    .orElse(null);
            if (notes == null || !JsonValues.strings(notes.get("documents")).isEmpty()
                || !JsonValues.strings(notes.get("references")).isEmpty()) {
                continue;
            }
            final List<String> fromDocumentation = fromDocumentation(notes);
            if (!fromDocumentation.isEmpty()) {
                return Optional.of("Source notes '" + name + "': event type(s) "
                                   + String.join(", ", fromDocumentation) + " rest on vendor documentation (basis "
                                   + "documentation) the notes neither keep nor reference: record_source_notes "
                                   + "build=<this build> with documents=[{title, "
                                   + "text}] for text the user pasted or attached (kept verbatim beside the feed), or "
                                   + "references=[...] for a Stroom doc or web link they named" + BLOCKS);
            }
        }
        return Optional.empty();
    }

    // The TypeIds of the notes' event types proposed from documentation: the notes' own catalogue's, and each source
    // type group's.
    private static List<String> fromDocumentation(final Map<String, Object> notes) {
        final List<Map<String, Object>> types = new ArrayList<>(JsonValues.maps(notes.get(SourceNotes.EVENT_TYPES)));
        JsonValues.maps(notes.get(GroupCatalogues.CATALOGUES))
                .forEach(entry -> types.addAll(JsonValues.maps(entry.get(SourceNotes.EVENT_TYPES))));
        return types.stream()
                .filter(type -> EventType.DOCUMENTATION.equals(type.get(EventType.BASIS)))
                .map(type -> ToolText.str(type.get("type_id")))
                .distinct()
                .toList();
    }

    private void check(final Map<String, Object> doc,
                       final Map<String, Map<String, Object>> documented,
                       final List<String> problems,
                       final Set<String> modulesSaid) {
        final String name = String.valueOf(doc.get("name"));
        final String uuid = String.valueOf(doc.get("uuid"));
        final DocRef ref = new DocRef(PipelineDoc.TYPE, uuid, name);
        final String said = "Pipeline '" + name + "': ";
        if (!steppedClean(ref)) {
            problems.add(said + "no clean step_sample or step_records of its current code is recorded");
        }
        if (doc.get("working_copy_of") == null && !documented.containsKey(name)) {
            problems.add(said + "no documentation (write_documentation)");
        }
        brokenPredecessor(doc, name, problems);
        try {
            final String stage = pipelineShapes.shape(uuid).stage();
            if ("indexing".equals(stage) || "discovery".equals(stage)) {
                final Optional<Map<String, Object>> destination = agreements.elasticDestination(uuid);
                if (destination.isPresent() && agreements.pipeline(uuid)
                        .flatMap(pipeline -> agreements.agreementProblem(pipeline, destination.get()))
                        .isPresent()) {
                    problems.add(said + "no Elasticsearch index template agreed with the user for its current code "
                                 + "(propose_index_template with their example)");
                }
                if (!buildRecords.verified(ref)) {
                    problems.add(said + "the sample has not been indexed and verified with its current code "
                                 + "(create_processor_filter, wait_for_processing, verify_index)");
                }
            }
            final Optional<KeptMappings.KeptXslt> kept = keptMappings.keptXslt(uuid);
            if (kept.isEmpty()) {
                mappingDrift.lostMappings(uuid).forEach(lost -> problems.add(said + lost));
                inputsChanged(name, uuid, documented, problems, false);
                return;
            }
            final Optional<String> drift = "translation".equals(kept.get().kept().kind())
                    ? mappingDrift.drift(kept.get())
                    : mappingDrift.planDrift(kept.get());
            drift.ifPresent(why -> problems.add(said + why));
            if (plansProvider != null && "index".equals(kept.get().kept().kind())) {
                // Saved from an earlier plan than the build's latest for its index (an amendment since).
                plansProvider.get().behind(uuid).ifPresent(behind -> problems.add(said + behind));
                // Made before the translation last changed: the Events may hold fields it doesn't place.
                plansProvider.get().staleInputs(uuid).ifPresent(stale -> problems.add(said + stale));
            }
            // The feed's modules its XSLT imports, edited by hand: each said once, a warning (decided by the user,
            // 2026-11-24: promotion checks include the imported modules' drift).
            mappingDrift.moduleEdits(NullSafe.string(kept.get().xslt().getData())).forEach((module, why) -> {
                if (modulesSaid.add(module)) {
                    problems.add(said + why);
                }
            });
            if (documented.containsKey(name)) {
                final String body = documentAccess.read(new DocRef(DocumentationDoc.TYPE,
                                String.valueOf(documented.get(name).get("uuid"))), DocumentationDoc.class)
                        .map(BuildRecords::bodyText)
                        .orElse("");
                if (mappingDigest(kept.get()).equals(docDigest(body))) {
                    inputsChanged(name, uuid, documented, problems, false);
                } else {
                    // The build's own change (the XSLT is what its mapping generates) blocks; a hand edit only warns.
                    final boolean blocks = "translation".equals(kept.get().kept().kind()) && drift.isEmpty();
                    problems.add(said + "the documentation's Field mapping predates the current mapping or XSLT "
                                 + "(write_documentation build=<this build> pipeline_uuid='" + uuid + "' "
                                 + "stream_ids=<its sample streams> change=<what changed>)" + (blocks
                            ? BLOCKS
                            : ""));
                    inputsChanged(name, uuid, documented, problems, true);
                }
            } else {
                inputsChanged(name, uuid, documented, problems, false);
            }
        } catch (final PipelineUnreadableException e) {
            // A pipeline Stroom can't load (a working copy of a production one with a property its element type
            // lost): one problem said, the build's other checks still made.
            problems.add(said + "Stroom can't load it: " + e.getMessage());
        }
    }

    // Where the pipeline's documentation, or its evaluation report, was written before an input it was made from
    // changed (InputDigests): the survey's kinds of event (an events pipeline's), or the pipeline's code. Said once
    // the Field mapping's own mark matches, as that names the mapping or XSLT. The documentation left behind by a
    // survey that read on is the build's own change, and holds promotion up; one by a change of code (by hand, say)
    // only warns, as the Field mapping's mark does for a hand edit. markSaid: the mark said the documentation is out
    // of date already.
    private void inputsChanged(final String name,
                               final String uuid,
                               final Map<String, Map<String, Object>> documented,
                               final List<String> problems,
                               final boolean markSaid) {
        if (inputsProvider == null) {
            return;
        }
        final InputDigests inputs = inputsProvider.get();
        final String build = inputs.buildOf(uuid).orElse(null);
        final String said = "Pipeline '" + name + "': ";
        if (documented.containsKey(name) && !markSaid) {
            inputs.changed(build, InputDigests.documentation(uuid), uuid).ifPresent(changed -> problems.add(said
                    + DOCUMENTATION_PREDATES + changed.said() + " (write_documentation build=<this build> "
                    + "pipeline_uuid='" + uuid + "' stream_ids=<its sample streams> change=<what changed>)"
                    + (InputDigests.SURVEY.equals(changed.input())
                    ? BLOCKS
                    : "")));
        }
        if (documented.containsKey(name + WriteDocumentationTool.EVALUATION)) {
            inputs.changed(build, InputDigests.evaluation(uuid), uuid).ifPresent(changed -> problems.add(said
                    + "the evaluation report predates " + changed.said() + " (evaluate_pipeline pipeline_uuid='"
                    + uuid + "' again, then write_documentation evaluation=true with what it finds, if the user "
                    + "wants it kept)"));
        }
    }

    // The production pipeline a new version replaces, where its XSLTs import a module that no longer exists: it
    // fails until the module is restored, whatever the build does (seen in chat 192: production's V1.0 imported the
    // feed's common module, deleted with its folder, and nothing said so).
    private void brokenPredecessor(final Map<String, Object> doc, final String name, final List<String> problems) {
        if (doc.get("version_of") == null) {
            return;
        }
        final String previous = String.valueOf(doc.get("version_of"));
        final String previousName = documentAccess.findDocRef(previous)
                .map(DocRef::getName)
                .orElse(previous);
        pipelineShapes.brokenImports(previous).forEach(line -> problems.add("Production pipeline '" + previousName
                                                                            + "', which '" + name + "' replaces: "
                                                                            + line));
    }

    private boolean steppedClean(final DocRef ref) {
        try {
            return buildRecords.steppedClean(ref);
        } catch (final PipelineUnreadableException e) {
            // Said below, as Stroom can't load it.
            return false;
        }
    }

    /// @param kept A mapping kept with its XSLT.
    /// @return The digest of the mapping and the XSLT the documentation's Field mapping is generated from.
    static String mappingDigest(final KeptMappings.KeptXslt kept) {
        return XsltCode.digest(ToolJson.dumpsSortedKeys(kept.kept().payload()),
                XsltCode.normalise(kept.xslt().getData()));
    }

    /// @param markdown A Documentation doc's text.
    /// @return The digest its Field mapping section was generated from, or null if it has none.
    static String docDigest(final String markdown) {
        final Matcher matcher = DOC_MARK.matcher(NullSafe.string(markdown));
        return matcher.find()
                ? matcher.group(1)
                : null;
    }
}
