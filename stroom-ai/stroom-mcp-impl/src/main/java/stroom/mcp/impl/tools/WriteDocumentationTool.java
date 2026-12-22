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

import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.LargeResults;
import stroom.ai.impl.tools.ToolArgs;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema.ArraySchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.fielddoc.Descriptions;
import stroom.ai.impl.tools.fielddoc.DocumentationText;
import stroom.ai.impl.tools.fielddoc.FieldDocs;
import stroom.ai.impl.tools.fielddoc.MarkdownHtml;
import stroom.ai.impl.tools.processing.AcceptedErrors;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.shared.AiToolCategory;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;
import stroom.pipeline.shared.PipelineDoc;
import stroom.security.shared.AppPermission;
import stroom.security.shared.DocumentPermission;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/// `write_documentation` - creates or updates the Documentation doc of a pipeline in a build, or of an existing index,
/// its Field mapping and Errors sections generated. The doc is made in the build as the user ([WriteGuard]), and a doc
/// already promoted is changed through a working copy that promote_build writes back.
class WriteDocumentationTool extends AbstractBuiltInTool {

    // An Open items section's only line saying there are none: "None.", "None recorded.", "- None yet" and the like.
    private static final Pattern NONE_ONLY = Pattern.compile("(?i)^(?:[-*]\\s+)?_?none(?:\\s+\\w+)?\\.?_?$");

    static final String BUILD_ARG = "build";
    static final String PIPELINE_UUID_ARG = "pipeline_uuid";
    static final String MARKDOWN_ARG = "markdown";
    /// The sections a pipeline's documentation can't be saved without.
    static final List<String> REQUIRED_SECTIONS = List.of("Conformance", "Open items");
    /// A result's key for what a call sent that was set aside.
    static final String IGNORED_KEY = "ignored";
    static final String CHANGE_ARG = "change";
    static final String STREAM_IDS_ARG = "stream_ids";
    static final String ACCEPT_ERRORS_ARG = "accept_errors";
    static final String INDEX_UUID_ARG = "index_uuid";
    static final String INDEX_ITSELF_ARG = "index_itself";
    static final String DOCUMENT_MISSING_FIELDS_ARG = "document_missing_fields";
    static final String EVALUATION_ARG = "evaluation";
    static final String FIELD_DESCRIPTIONS_ARG = "field_descriptions";
    // A path ending in a Data value without its /@Value.
    private static final Pattern DATA_NAMED = Pattern.compile("/Data\\[@Name='[^']*'\\]$");
    static final String FIELD_MAPPING_LAYOUT_ARG = "field_mapping_layout";
    /// What an evaluation report's name ends with: `<pipeline> - Evaluation`.
    static final String EVALUATION = " - Evaluation";

    private static final String FIELD_MAPPING = "Field mapping";
    private static final String REFERENCE_MAPS = "Reference maps";
    private static final String DECORATION = "Decoration";
    private static final String NOT_AN_OBJECT = "field_descriptions is an object, {field: description}";
    // A link to a document, as the chat writes one: [name](?action=open-doc&docType=<type>&docUuid=<uuid>).
    private static final Pattern DOCUMENT_LINK = Pattern.compile(
            "\\?action=open-doc&docType=([^&\\s)]+)&docUuid=([^&\\s)]+)");
    // A link to a document by its UUID alone, as the chat lets the model write one (the chat fills in the type):
    // ?action=open-doc&docUuid=<uuid>.
    private static final Pattern UNTYPED_DOCUMENT_LINK = Pattern.compile(
            "\\?action=open-doc&docUuid=([^&\\s)]+)");

    private final BuildDocumentation docs;
    private final FieldMappingSections sections;
    private final IndexDocumentation indexDocumentation;
    private final KeptMappings keptMappings;
    private final PipelineShapes pipelineShapes;
    private final GeneratedDrift mappingDrift;
    private final DocumentAccess documentAccess;
    private final DocumentPlaces places;
    private final DocumentWrites writes;
    private final WriteGuard guard;
    private final Consent consent;
    private final BuildPlan plan;
    private final PendingDocumentation pendingDocs;
    // Keeps the digests of what each documentation was made from; none in tests that make the tool themselves.
    private Provider<InputDigests> inputDigests;
    // Asks how far the documentation's sample goes past its limits; none in tests that make the tool themselves (the
    // sample then stops at them).
    private DocumentationSampling sampling;
    // Names the build's test feeds; none in tests that make the tool themselves (no test feed is then refused).
    private Provider<BuildTestFeeds> testFeeds;

    @Inject
    WriteDocumentationTool(final BuildDocumentation docs,
                           final FieldMappingSections sections,
                           final IndexDocumentation indexDocumentation,
                           final KeptMappings keptMappings,
                           final PipelineShapes pipelineShapes,
                           final GeneratedDrift mappingDrift,
                           final DocumentAccess documentAccess,
                           final DocumentPlaces places,
                           final DocumentWrites writes,
                           final WriteGuard guard,
                           final Consent consent,
                           final BuildPlan plan,
                           final PendingDocumentation pendingDocs) {
        super(ToolName.WRITE_DOCUMENTATION);
        this.docs = docs;
        this.sections = sections;
        this.indexDocumentation = indexDocumentation;
        this.keptMappings = keptMappings;
        this.pipelineShapes = pipelineShapes;
        this.mappingDrift = mappingDrift;
        this.documentAccess = documentAccess;
        this.places = places;
        this.writes = writes;
        this.guard = guard;
        this.consent = consent;
        this.plan = plan;
        this.pendingDocs = pendingDocs;
    }

    /// Where the inputs each documentation and evaluation report is made from are kept (set by injection), so the
    /// plan can tell when one is out of date ([InputDigests]).
    ///
    /// @param inputDigests Keeps the inputs' digests.
    @Inject
    void setInputDigests(final Provider<InputDigests> inputDigests) {
        this.inputDigests = inputDigests;
    }

    /// Where the user is asked how far the documentation's sample goes past its limits (set by injection;
    /// [DocumentationSampling]).
    ///
    /// @param sampling Asks, and keeps the answer with the build.
    @Inject
    void setSampling(final DocumentationSampling sampling) {
        this.sampling = sampling;
    }

    /// Where the build's test feeds are named (set by injection; [BuildTestFeeds]), so documentation naming one is
    /// refused: a test feed is never promoted, and the promoted documentation would name a feed production doesn't
    /// have.
    ///
    /// @param testFeeds Names a build's test feeds and the feeds it works from.
    @Inject
    void setTestFeeds(final Provider<BuildTestFeeds> testFeeds) {
        this.testFeeds = testFeeds;
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.CONTENT;
    }

    @Override
    public boolean isReadOnly() {
        // It writes a Documentation doc in the build.
        return false;
    }

    @Override
    public boolean changesOnlyItsBuild() {
        // Through WriteGuard, only what is in the build's folder.
        return true;
    }

    @Override
    public boolean usesRunSlot() {
        // It steps up to 200 records of the sample, or surveys an index.
        return true;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .unlockedBy(AppPermission.STEPPING_PERMISSION)
                .checksDocuments(DocumentPermission.VIEW, DocumentPermission.EDIT)
                .note("The pipeline, its XSLT and the index are read as the user; the pipeline is stepped as the "
                      + "user (Stepping) for its Field mapping section; the Documentation doc is created in the build "
                      + "folder and saved as the user (Edit).")
                .build();
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder(toolName())
                .description(BuildPlan.onboardingLabel(ToolName.WRITE_DOCUMENTATION.id())
                             + "Create or update the Documentation doc for a pipeline in the build (same name as the "
                             + "pipeline), or, with index_uuid, for an existing index (same name as its index doc; "
                             + "the user confirms which index doc first). The reply has the doc's link to give the "
                             + "user. Promotion puts it beside the pipeline or index doc of that name unless the "
                             + "user chooses another folder. The Field mapping section is not taken from the "
                             + "markdown: it is generated from the mapping (or index plan) kept with the pipeline's "
                             + "XSLT, stepped over stream_ids, and put in place of whatever the markdown has there, "
                             + "so it always agrees with the XSLT; an XSLT written or edited by hand is documented "
                             + "from the Events it writes. It lists the fields every event type has in one "
                             + "table, then a table per event type (types with roughly the same fields together); "
                             + "field_mapping_layout='compact', or an AGENTS doc's Documentation section, lays it "
                             + "out otherwise. Each field is described by what it means for this source: a "
                             + "needs_descriptions reply lists the fields not yet described, with where each comes "
                             + "from and its sample values, for the agent to describe (field_descriptions); kept "
                             + "with the doc, so an update asks only for new fields. The Errors section is "
                             + "generated too: every kind of error processing the streams produced (from their "
                             + "Error streams), with counts and an example, and the errors the user accepted as "
                             + "benign, with their reasons; those are kept with the doc, so triage does not raise "
                             + "them again. An update replaces the body and keeps the version control rows and the "
                             + "accepted errors; its change waits, with the build's others, for one row when the "
                             + "build is promoted. Promoted with the pipeline.")
                .parameters(ObjectSchema.builder()
                        .addStringProperty(BUILD_ARG, "Build name, e.g. 'acme-door-v1.3'.")
                        .addStringProperty(PIPELINE_UUID_ARG, "The pipeline documented (or index_uuid).")
                        .addStringProperty(MARKDOWN_ARG, "The full documentation, with the sections in "
                                                         + "stroom://guide/documentation (Purpose and data, "
                                                         + "Processing, Field mapping, Output, Conformance, Open "
                                                         + "items). The Field mapping section is generated here from "
                                                         + "the mapping kept with the XSLT (or the index plan). "
                                                         + "The version control block is added by the tool.")
                        .addStringProperty(CHANGE_ARG, "What changed and why, in a line, e.g. 'Created' or 'Mapped "
                                                       + "CODE_TO_TOKEN': kept pending, and with the build's other "
                                                       + "changes one row of the doc's version control when the "
                                                       + "build is promoted.")
                        .addProperty(STREAM_IDS_ARG, streamIdsSchema(
                                "The pipeline's sample streams (raw streams for an events pipeline, Events streams "
                                + "for an indexing pipeline): the Field mapping section is generated from the "
                                + "mapping kept with the XSLT, stepped over them. Required when the XSLT keeps a "
                                + "mapping."))
                        .addProperty(ACCEPT_ERRORS_ARG, ArraySchema.builder()
                                .description("Errors the user says are benign and can be ignored, each with the "
                                             + "error's element, an example message as triage showed it, and the "
                                             + "user's reason in their words. Only those the agent could not resolve "
                                             + "in its own content. Recorded after the user confirms; later reviews "
                                             + "then report them as benign, not as problems.")
                                .items(acceptedError())
                                .build())
                        .addStringProperty(INDEX_UUID_ARG, "Instead of a pipeline, an existing index to document: its "
                                                           + "Elastic Index or Lucene Index doc, confirmed with the "
                                                           + "user. The Field mapping section is generated from a "
                                                           + "survey of the index through Stroom (read_document of "
                                                           + "the index doc shows it), and the doc is named after "
                                                           + "the index doc.")
                        .addBooleanProperty(INDEX_ITSELF_ARG, "With index_uuid of an index this build made: document "
                                                              + "the index doc itself too. Only when the user asks "
                                                              + "for it: by default its documentation is its "
                                                              + "indexing pipeline's, and the call says which "
                                                              + "pipeline to document instead.")
                        .addBooleanProperty(DOCUMENT_MISSING_FIELDS_ARG, "With index_uuid: document the index though "
                                                                         + "fields its feeding pipelines write aren't "
                                                                         + "in it (listed as not in the index). Only "
                                                                         + "when the user chooses it over reindexing "
                                                                         + "or checking again: by default that is "
                                                                         + "refused, saying which fields.")
                        .addBooleanProperty(EVALUATION_ARG, "With pipeline_uuid: the markdown is an evaluation "
                                                            + "report, kept as its own doc, '<pipeline> - "
                                                            + "Evaluation', beside the pipeline once promoted; the "
                                                            + "pipeline's documentation is left as it is. Its "
                                                            + "sections are the report's, nothing generated.")
                        .addProperty(FIELD_DESCRIPTIONS_ARG, TranslationArgs.object(
                                "What each field means for this source, {field: description}, when a "
                                + "needs_descriptions reply asks, each field as the reply names it: inferred from "
                                + "its name, where it comes from and its sample values (and the user's source "
                                + "notes). A Data name (Data[@Name='x']) covers it under every element, and "
                                + "EventDetail/*/x the element under every action element the reply lists; a full "
                                + "path, that one row. Kept with the documentation, so later updates ask only for "
                                + "new fields; give one again to change it."))
                        .addStringProperty(FIELD_MAPPING_LAYOUT_ARG, "Only when the user asks for a layout: "
                                                                     + "'by_event_type' (a table of the fields "
                                                                     + "every event type has, then a section with "
                                                                     + "a table per event type) or 'compact' (the "
                                                                     + "common fields, then one table with a row "
                                                                     + "per event type). Left out: an AGENTS doc's "
                                                                     + "Documentation section decides, else "
                                                                     + "by_event_type.")
                        .addStringProperty(DocumentationSampling.ARG, DocumentationSampling.ARG_DESCRIPTION)
                        .required(BUILD_ARG)
                        .build())
                .build();
    }

    @Override
    public ToolResult execute(final ToolCall call, final ToolCallContext context) {
        try {
            final Optional<PendingDocumentation.Pending> continued = continuedPending(call, context);
            final ToolCall effective = continued
                    .map(pending -> withUuid(call, pending))
                    .orElse(call);
            final Map<String, Object> result = new LinkedHashMap<>(document(effective, context));
            continued.ifPresent(pending -> result.put("continued", "Continued the documentation of "
                                                                   + pending.label() + " (" + pending.uuid()
                                                                   + ") waiting for descriptions: "
                                                                   + uuidArg(pending) + " was left out, and "
                                                                   + "it is the only one waiting."));
            // A client outside Stroom takes only so much of a result; Stroom AI's chat keeps a large result itself,
            // and gives its model the outline in the result's stub.
            final String key = LargeResults.keyOf(stringArg(effective, BUILD_ARG),
                    stringArg(effective, PIPELINE_UUID_ARG), stringArg(effective, INDEX_UUID_ARG));
            final Map<String, Object> chatOutline = LargeResults.forCaller(context.caller(), result,
                    (caller, said, limit) -> DocumentationOutline.outlineIfLarge(caller, context.workspace(), key,
                            said, limit));
            return UserActionEntries.withActions(JsonResults.of(result).withChatOutline(chatOutline), result);
        } catch (final ToolRefusal | PipelineUnreadableException e) {
            return JsonResults.refused(e.getMessage());
        }
    }

    // A call naming neither a pipeline nor an index continues the one documentation waiting for descriptions, as if it
    // had been named (a second round giving build and field_descriptions without pipeline_uuid would otherwise be
    // refused). None waiting: refused below as before; several: refused here, naming them. Not for an evaluation
    // report, which is a doc of its own.
    private Optional<PendingDocumentation.Pending> continuedPending(final ToolCall call,
                                                                    final ToolCallContext context) {
        if (stringArg(call, PIPELINE_UUID_ARG) != null
            || stringArg(call, INDEX_UUID_ARG) != null
            || ToolArgs.flag(call, EVALUATION_ARG)) {
            return Optional.empty();
        }
        final List<PendingDocumentation.Pending> waiting = pendingDocs.of(context.session());
        if (waiting.size() > 1) {
            throw new ToolRefusal("Give " + PIPELINE_UUID_ARG + " (or " + INDEX_UUID_ARG + "): the documentation "
                                  + "of " + String.join(", ", waiting.stream()
                    .map(pending -> pending.label() + " (" + pending.uuid() + ")")
                    .toList()) + " is waiting for descriptions, so which one this call is for isn't known. "
                                  + "Nothing was written.");
        }
        return waiting.stream().findFirst();
    }

    // The call as if it had named the pending documentation's pipeline or index.
    private static ToolCall withUuid(final ToolCall call, final PendingDocumentation.Pending pending) {
        final Map<String, Object> args = new LinkedHashMap<>();
        argsMap(call).forEach((key, value) -> args.put(String.valueOf(key), value));
        args.put(uuidArg(pending), pending.uuid());
        return new ToolCall(call.id(), call.name(), ToolJson.dumpsCompact(args));
    }

    private static String uuidArg(final PendingDocumentation.Pending pending) {
        return pending.index()
                ? INDEX_UUID_ARG
                : PIPELINE_UUID_ARG;
    }

    private Map<String, Object> document(final ToolCall call, final ToolCallContext context) {
        final String build = stringArg(call, BUILD_ARG);
        if (build == null) {
            throw new ToolRefusal("Give build: the build's name, as start_onboarding or start_build named it.");
        }
        final List<Accepted> accepting = acceptedErrors(call, ACCEPT_ERRORS_ARG);
        if (accepting.stream().anyMatch(a -> (a.example() + " " + NullSafe.string(a.matches()))
                .contains("EventDetail/Unknown"))) {
            // Otherwise the user would be asked to accept "3 of 50 records come out as EventDetail/Unknown" as benign,
            // with nothing to say which events those were.
            throw new ToolRefusal("Events written as EventDetail/Unknown aren't an error to accept as benign. "
                                  + "Unknown is agreed with the user per rule in build_translation_xslt "
                                  + "(allow_unknown), whose form shows what the records hold; or map them to their "
                                  + "action element. Save the XSLT from its mapping there.");
        }
        String markdown = NullSafe.string(rawArg(call, MARKDOWN_ARG));
        // The index's, else the pipeline's; either may be left out (NullSafe.nonBlankStringElse requires a non-null
        // default, so it isn't used here: a call with neither would fail with a NullPointerException).
        final String documented = NullSafe.isNonBlankString(stringArg(call, INDEX_UUID_ARG))
                ? stringArg(call, INDEX_UUID_ARG)
                : stringArg(call, PIPELINE_UUID_ARG);
        if (markdown.isBlank() && documented == null) {
            // field_descriptions sent alone, with neither the pipeline nor the markdown.
            throw new ToolRefusal("Give " + PIPELINE_UUID_ARG + " (or " + INDEX_UUID_ARG + "): the pipeline the "
                                  + "documentation is for, as in the call that asked for the descriptions. Nothing "
                                  + "was written.");
        }
        // Markdown with no heading at all (a placeholder, 'unused', sent in a description round) while a documentation
        // waits for descriptions: the markdown held for it is kept, rather than refused for its missing sections.
        boolean placeholderIgnored = false;
        if (!markdown.isBlank() && documented != null && noHeadings(markdown)) {
            final Optional<String> held = pendingDocs.of(context.session(), documented)
                    .map(PendingDocumentation.Pending::markdown);
            if (held.isPresent()) {
                markdown = held.get();
                placeholderIgnored = true;
            }
        }
        if (markdown.isBlank()) {
            // Only descriptions given: the markdown of the call that asked for them (otherwise refused, then sent whole
            // again).
            markdown = pendingDocs.of(context.session(), documented)
                    .map(PendingDocumentation.Pending::markdown)
                    .orElse("");
        }
        final String body = typedLinks(DocumentationVersions.bodyOf(DocumentationText.sectionLevels(markdown)));
        if (body.isBlank()) {
            throw new ToolRefusal("The documentation is empty: give the full text in markdown, with the sections in "
                                  + "stroom://guide");
        }
        refuseBrokenLinks(body);
        refuseTestFeedsNamed(build, body);
        // A new doc's is 'Created'; an update needs its own line (checked below).
        final String change = NullSafe.string(rawArg(call, CHANGE_ARG)).strip();
        final String layout = stringArg(call, FIELD_MAPPING_LAYOUT_ARG);
        if (layout != null && !FieldDocs.LAYOUTS.contains(layout)) {
            throw new ToolRefusal("field_mapping_layout is one of " + ToolText.list(FieldDocs.LAYOUTS)
                                  + ", not '" + layout + "'");
        }
        final Map<String, String> descriptions = fieldDescriptions(call);
        final List<Long> streamIds = StartOnboardingTool.streamIds(call, STREAM_IDS_ARG);
        final String indexUuid = stringArg(call, INDEX_UUID_ARG);
        if (indexUuid != null) {
            if (!accepting.isEmpty()) {
                // Not ignored as stream_ids are: the user's word that errors are benign would be lost unsaid.
                throw new ToolRefusal("accept_errors are for a pipeline's documentation, whose processing made the "
                                      + "errors; an index is surveyed through Stroom instead. Accept them with "
                                      + "write_documentation pipeline_uuid= the pipeline that made them.");
            }
            final Map<String, Object> result = new LinkedHashMap<>(indexDocumentation.documentIndex(call, context,
                    new IndexDocumentation.Request(build, indexUuid, body, change.isEmpty()
                            ? "Created"
                            : change, layout,
                            ToolArgs.flag(call, DOCUMENT_MISSING_FIELDS_ARG), descriptions,
                            ToolArgs.flag(call, INDEX_ITSELF_ARG))));
            if (!streamIds.isEmpty()) {
                // They change nothing here, so they aren't refused: refused for them, an agent sends its whole markdown
                // again without them.
                result.put("ignored", Map.of(STREAM_IDS_ARG, "an index is surveyed through Stroom, not stepped over "
                                                             + "streams: they are only for a pipeline's "
                                                             + "documentation"));
            }
            return result;
        }
        final String pipelineUuid = stringArg(call, PIPELINE_UUID_ARG);
        if (pipelineUuid == null) {
            throw new ToolRefusal("Give pipeline_uuid (a pipeline to document) or index_uuid (an existing index)");
        }
        if (ToolArgs.flag(call, EVALUATION_ARG)) {
            return writeEvaluation(context, build, pipelineUuid, body, change);
        }
        final List<String> missing = missingSections(body);
        if (!missing.isEmpty()) {
            // Otherwise markdown sent again without them replaces the whole body, and what they said is lost.
            throw new ToolRefusal("The documentation has no " + String.join(" or ", missing)
                                  + " section: give the full "
                                  + "markdown with every section in stroom://guide/documentation (one with nothing "
                                  + "to say says 'None.'). Nothing was written.");
        }
        final Pipeline request = new Pipeline(build, readPipeline(pipelineUuid), body, change, streamIds, accepting,
                layout, descriptions);
        if (sampling == null) {
            return withPlaceholderSaid(documentPipeline(call, context, request), placeholderIgnored);
        }
        // Asked once for the build where the sample stops short; where no form can be shown, the result asks.
        final DocumentationSampling.Asker asker = sampling.asker(call, context, build);
        final Map<String, Object> result;
        sections.askWith(context, asker);
        try {
            result = new LinkedHashMap<>(documentPipeline(call, context, request));
        } finally {
            sections.askWith(context, null);
        }
        asker.question().ifPresent(question -> result.put(DocumentationSampling.QUESTION_KEY, question));
        return withPlaceholderSaid(result, placeholderIgnored);
    }

    // The result, saying the markdown sent was set aside for the one held, where it was.
    private static Map<String, Object> withPlaceholderSaid(final Map<String, Object> result, final boolean ignored) {
        if (!ignored) {
            return result;
        }
        final Map<String, Object> out = new LinkedHashMap<>(result);
        out.put(IGNORED_KEY, Map.of(MARKDOWN_ARG, "it had no section heading, so the markdown given before, held "
                                                  + "while the descriptions are given, was used: in a description "
                                                  + "round give field_descriptions alone"));
        return out;
    }

    private Map<String, Object> documentPipeline(final ToolCall call,
                                                 final ToolCallContext context,
                                                 final Pipeline request) {
        final PipelineDoc pipeline = request.pipeline();
        final String pipelineUuid = pipeline.getUuid();
        final DocRef pipelineRef = new DocRef(PipelineDoc.TYPE, pipelineUuid, pipeline.getName());
        final KeptMappings.KeptXslt kept = keptMappings.keptXslt(pipelineUuid).orElse(null);
        final List<String> noted = new ArrayList<>();
        final BuildDocumentation.Placed placed = docs.documentationOf(request.build(), pipeline);
        // What each field means, as the agent described it from the sample, kept with the doc.
        final DocRef previous = placed.existing() != null
                ? placed.existing()
                : placed.beside();
        final Map<String, String> given = new LinkedHashMap<>(docs.keptDescriptions(previous));
        // And those given by earlier calls that wrote nothing (otherwise lost, every field asked for again).
        final Map<String, String> pending = pendingDocs.of(context.session(), pipelineUuid)
                .map(PendingDocumentation.Pending::descriptions)
                .orElse(Map.of());
        given.putAll(pending);
        given.putAll(request.descriptions());
        // Where each kept one's field came from: one whose field comes from elsewhere now is asked for again. Those
        // given in this call, or in an earlier one of this doc not yet written, are of the fields as they are
        // (otherwise, given ten at a time, each batch's call would ask for the earlier batches' fields again, against
        // their old sources, and the list never shorten).
        final Map<String, List<String>> givenFrom = new LinkedHashMap<>(docs.keptDescriptionSources(previous));
        givenFrom.keySet().removeAll(pending.keySet());
        givenFrom.keySet().removeAll(request.descriptions().keySet());
        final Descriptions described = new Descriptions(given, givenFrom, true, docs.vendorNotes(request.build()));
        // A translation XSLT keeping no mapping (written by hand): its section is generated from the Events it writes
        // (the agent's own section for one would have no event type's fields).
        final boolean handWritten = kept == null
                                    && "translation".equals(pipelineShapes.shape(pipelineUuid).stage());
        final boolean translation = handWritten
                                    || kept != null && KeptMapping.TRANSLATION.equals(kept.kept().kind());
        if (translation) {
            // Documented once its latest XSLT has stepped clean, never before.
            docs.notSteppedClean(pipelineUuid).ifPresent(why -> {
                throw new ToolRefusal(why);
            });
        }
        List<Long> streamIds = request.streamIds();
        if (translation && !streamIds.isEmpty()) {
            // An events pipeline's own Events output, given in place of its raw sample: the raw streams they were made
            // from.
            final BuildDocumentation.Parents parents = docs.rawParents(streamIds, pipelineUuid);
            streamIds = parents.streamIds();
            noted.addAll(parents.notes());
        }
        if ((kept != null || handWritten) && streamIds.isEmpty()) {
            // The streams the pipeline's current code last stepped clean on, kept in the build's record (prompts and
            // agents leave stream_ids out, and every documentation call would otherwise be refused once first).
            streamIds = docs.steppedStreams(pipelineUuid);
            if (!streamIds.isEmpty()) {
                noted.add("Generated from the streams the pipeline last stepped clean on: " + streamIds);
            }
            if (!streamIds.isEmpty() && translation) {
                final BuildDocumentation.Parents parents = docs.rawParents(streamIds, pipelineUuid);
                streamIds = parents.streamIds();
                noted.addAll(parents.notes());
            }
        }
        String body = request.body();
        String generated = null;
        // What the call's time cut short of the records the Field mapping and Decoration sections stepped, said in
        // the result.
        final List<SteppedSamples.Sample> cutShort = new ArrayList<>();
        // The key the generated section is given as.
        String generatedAs = "field_mapping";
        // An XSLT edited since its mapping was kept is documented as it runs (its own events, by the mapping's rules,
        // with a note of the edit; by event type where most of its events are no longer the mapping's): documented from
        // the mapping, the section would say what the XSLT no longer writes (e.g. a feed's links, added with save_xslt,
        // left out, and its mentions shown joined as the mapping wrote them).
        if (kept != null || handWritten) {
            if (streamIds.isEmpty()) {
                throw new ToolRefusal(kept != null
                        ? streamsNeeded(kept)
                        : "Give stream_ids (the pipeline's sample raw streams): the Field mapping section is "
                          + "generated from the Events its XSLT writes for them, by event type, each field with the "
                          + "values the sample gave");
            }
            // Any left from an earlier call that was refused, forgotten.
            sections.takeCuts(context);
            final BuildDocumentation.Layout laid = docs.layout(context.session(), pipelineRef, request.layout());
            noted.addAll(laid.notes());
            generated = kept != null
                    ? sections.fieldMappingSection(context, request.build(), pipeline, kept, streamIds,
                    laid.layout(), described)
                    : sections.writtenEventsSection(context, request.build(), pipelineUuid, streamIds,
                            laid.layout(), described);
            cutShort.addAll(sections.takeCuts(context));
            if (!described.wanted().isEmpty()) {
                final Map<String, String> sofar = new LinkedHashMap<>(pendingDocs.of(context.session(), pipelineUuid)
                        .map(PendingDocumentation.Pending::descriptions)
                        .orElse(Map.of()));
                sofar.putAll(request.descriptions());
                pendingDocs.remember(context.session(), pipelineUuid, pipeline.getName(), request.body(), sofar);
                final List<String> unmatched = request.descriptions().keySet().stream()
                        .filter(key -> !described.matched().contains(key))
                        .toList();
                final Map<String, Object> needs = new LinkedHashMap<>(BuildDocumentation.needsDescriptions(
                        described, unmatched));
                needs.putAll(cutSaid(cutShort));
                return needs;
            }
            if (!described.given().isEmpty()) {
                generated = generated.stripTrailing() + "\n\n" + FieldDocs.descriptionsBlock(described.given());
                if (!described.sources().isEmpty()) {
                    generated += "\n\n" + FieldDocs.descriptionSourcesBlock(described.sources());
                }
            }
            if (handWritten) {
                // Its mapping lost to a save without one: said, as regenerating from it documents where each value
                // is read from.
                noted.addAll(mappingDrift.lostMappings(pipelineUuid));
            }
            if (translation) {
                // What the user's documentation says each source field holds, where the build keeps notes from it.
                final String sourceFields = sourceFieldsMarkdown(docs.notesInBuild(request.build()));
                if (!sourceFields.isEmpty()) {
                    generated = generated.stripTrailing() + "\n\n" + sourceFields;
                }
            }
            body = KeptMapping.replaceSection(body, FIELD_MAPPING, generated, false);
            if (translation) {
                // A template's decoration step after the translation: its Events are what the pipeline writes, which
                // the Field mapping (the translation's) doesn't show.
                final Optional<String> decoration = sections.decorationSection(context, request.build(), pipeline,
                        streamIds);
                if (decoration.isPresent()) {
                    body = KeptMapping.replaceSection(body, DECORATION, decoration.get(), true);
                }
                cutShort.addAll(sections.takeCuts(context));
            }
        } else {
            final String stage = pipelineShapes.shape(pipelineUuid).stage();
            if ("indexing".equals(stage) || "discovery".equals(stage)) {
                // An indexing XSLT written by hand keeps no plan: the section comes from the documents it writes.
                if (streamIds.isEmpty()) {
                    throw new ToolRefusal("Give stream_ids (" + ("discovery".equals(stage)
                            ? "the raw streams the discovery pipeline indexes"
                            : "the Events streams the pipeline indexes") + "): the Field mapping section is "
                                          + "generated from the documents it writes from them, each field with the "
                                          + "values the sample gave");
                }
                generated = sections.writtenFieldsSection(context, pipelineUuid, streamIds);
                body = KeptMapping.replaceSection(body, FIELD_MAPPING, generated, false);
            } else if ("forwarding".equals(stage)) {
                // A CEF pipeline written by hand keeps no plan: the section is the mapping its lines imply.
                if (streamIds.isEmpty()) {
                    throw new ToolRefusal("Give stream_ids (the Events streams the pipeline sends): the Field mapping "
                                          + "section is generated from the CEF lines it writes from them");
                }
                generated = sections.cefWrittenSection(context, pipelineUuid, streamIds);
                body = KeptMapping.replaceSection(body, FIELD_MAPPING, generated, false);
            } else if ("reference".equals(stage)) {
                // A reference data pipeline (build_reference_xslt keeps no mapping): its maps, from what it writes.
                if (streamIds.isEmpty()) {
                    throw new ToolRefusal("Give stream_ids (the Raw Reference streams the pipeline reads): the "
                                          + "Reference maps section is generated from the reference data it writes "
                                          + "from them");
                }
                generated = sections.referenceMapsSection(context, pipelineUuid, streamIds);
                generatedAs = "reference_maps";
                body = KeptMapping.replaceSection(body, REFERENCE_MAPS, generated, false);
            }
        }
        final String stamp = docs.today();
        // Errors already recorded as benign in the doc (the same element and kind of message) are not put to the user
        // again (as when the agent gives the same accept_errors in a later call that only widens field descriptions).
        final List<AcceptedErrors.Entry> recordedBefore = previous == null
                ? List.of()
                : AcceptedErrors.readAccepted(writes.text(previous));
        final List<Accepted> accepting = new ArrayList<>();
        final List<String> alreadyRecorded = new ArrayList<>();
        for (final Accepted a : request.accepting()) {
            if (AcceptedErrors.recorded(recordedBefore, entryOf(a, stamp))) {
                alreadyRecorded.add(acceptedSaid(a));
            } else {
                accepting.add(a);
            }
        }
        if (!accepting.isEmpty()) {
            // The user says these are benign: confirmed by them, as the agent cannot decide it for them.
            final Map<String, Object> details = new LinkedHashMap<>();
            details.put("errors", accepting.stream()
                    .map(WriteDocumentationTool::acceptedSaid)
                    .toList());
            consent.require(call, context.formTitled("Benign errors"), Consent.Request.confirmation(
                    ToolName.WRITE_DOCUMENTATION.id(), "Record " + accepting.size()
                            + " kind(s) of error as benign for pipeline '"
                          + pipeline.getName() + "', so they are not raised again", details));
        }
        final List<AcceptedErrors.Entry> newEntries = new ArrayList<>(accepting.stream()
                .map(a -> entryOf(a, stamp))
                .toList());
        // The user chose to cut long values: the JSON parser's Warning recorded as accepted, so the documentation
        // says it and it holds after promotion, and Open items is told.
        docs.longValuesAccepted(request.build())
                .filter(entry -> !AcceptedErrors.recorded(recordedBefore, entry))
                .ifPresent(newEntries::add);
        // The warnings the user accepted as expected while the build processed: kept with the documentation too.
        docs.warningsAccepted(request.build()).stream()
                .filter(entry -> !AcceptedErrors.recorded(recordedBefore, entry)
                                 && !AcceptedErrors.recorded(newEntries, entry))
                .forEach(newEntries::add);
        docs.longValuesSaid(request.build()).ifPresent(noted::add);
        final List<Map<String, Object>> errors = docs.errorGroups(pipelineUuid, streamIds);
        final DocRef existing = placed.existing();
        final DocRef beside = placed.beside();
        String change = request.change();
        if (change.isEmpty()) {
            if (existing != null || beside != null) {
                throw new ToolRefusal("This updates the pipeline's documentation: give change, one line for its "
                                      + "version control on what changed and why, e.g. 'Mapped CODE_TO_TOKEN'");
            }
            change = "Created";
        }
        // The user's choice on long values in Open items, written by the tool: the agent, asked to, dropped it when it
        // rewrote the markdown in one call.
        final String written = body;
        final String withOpenItem = docs.longValuesOpenItem(request.build())
                .map(line -> withOpenItem(written, line))
                .orElse(written);
        final Writer writer = new Writer(context, request.withBody(withOpenItem), change, kept, newEntries, errors);
        final DocumentationDoc doc;
        if (existing != null) {
            guard.checkInBuild(context.session(), existing);
            doc = writer.write(existing);
        } else if (beside != null) {
            doc = writer.write(docs.workingCopy(placed.name(), request.build(), beside,
                    pipelineShapes.role(pipelineUuid)));
        } else {
            // Beside the pipeline it documents, in the same role subfolder.
            doc = guard.createFilled(DocumentationDoc.TYPE, placed.name(), request.build(), writer::write, false,
                    pipelineShapes.role(pipelineUuid));
        }
        pendingDocs.written(context.session(), pipelineUuid);
        // An events pipeline's Field mapping steps the survey's examples too: its documentation is out of date once
        // the survey finds new kinds of event, as any pipeline's is once its code changes.
        recordInputs(request.build(), InputDigests.documentation(pipelineUuid), pipelineUuid, translation
                ? List.of(InputDigests.SURVEY, InputDigests.CODE)
                : List.of(InputDigests.CODE));
        final DocRef docRef = new DocRef(DocumentationDoc.TYPE, doc.getUuid(), doc.getName());
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("type", DocumentationDoc.TYPE);
        result.put("uuid", doc.getUuid());
        result.put("name", doc.getName());
        result.put("written", BuildDocumentation.written(existing, beside));
        result.putAll(cutSaid(cutShort));
        if (!alreadyRecorded.isEmpty()) {
            result.put("accept_errors_already_recorded", "Already recorded as benign in the documentation, so not "
                                                         + "put to the user again: " + alreadyRecorded
                                                         + ". Give accept_errors only for errors not yet accepted.");
        }
        if (placed.copyOf() == null && !BuildDocumentation.inBuild(placed.inBuild(), pipelineUuid) && beside != null) {
            // Not the build's plan (it has no pipeline of its own to make): what happens to this doc.
            final Map<String, Object> copied = new LinkedHashMap<>();
            copied.put("type", beside.getType());
            copied.put("uuid", beside.getUuid());
            copied.put("name", beside.getName());
            result.put("working_copy_of", copied);
            result.put("link", context.links().documentTarget(docRef));
            if (generated != null) {
                result.put(generatedAs, generated);
            }
            result.put("next", "Pipeline '" + pipeline.getName() + "' is promoted, so its documentation is changed "
                               + "through this working copy in build '" + request.build() + "'. Give the user the "
                               + "link to review it; promote_build build='" + request.build() + "' (approved by the "
                               + "user) writes it back over the promoted doc, after a backup.");
            return result;
        }
        result.put("link", context.links().documentTarget(docRef));
        UserActionEntries.withEntries(result, List.of(UserActionEntries.openDocument(context.links(), docRef,
                "review it")));
        if (generated != null) {
            result.put(generatedAs, generated);
        }
        if (!noted.isEmpty()) {
            result.put("note", String.join("; ", noted));
        }
        return plan.withNext(context, request.build(), result);
    }

    // What the steppings the call's time cut short say in the result: each one's note, the records Stroom's capture
    // had not reached, and how many records chosen weren't tried. Empty for none.
    private static Map<String, Object> cutSaid(final List<SteppedSamples.Sample> samples) {
        final Map<String, Object> said = new LinkedHashMap<>();
        if (samples.isEmpty()) {
            return said;
        }
        said.put("stepping_stopped", samples.stream()
                .map(sample -> sample.cutNote().strip())
                .distinct()
                .collect(Collectors.joining(" ")));
        final List<Map<String, Object>> notReached = samples.stream()
                .flatMap(sample -> sample.notReached().stream())
                .toList();
        if (!notReached.isEmpty()) {
            said.put("records_not_reached", notReached);
        }
        final int notTried = samples.stream().mapToInt(SteppedSamples.Sample::notTried).sum();
        if (notTried > 0) {
            said.put("records_not_tried", notTried);
        }
        return said;
    }

    // An evaluation report, its own doc beside the pipeline: saved as the pipeline's documentation, it would have
    // replaced that at promotion. An earlier report beside the pipeline is updated through a working copy, written back
    // at promotion after a backup.
    private Map<String, Object> writeEvaluation(final ToolCallContext context,
                                                final String build,
                                                final String pipelineUuid,
                                                final String body,
                                                final String change) {
        final PipelineDoc pipeline = readPipeline(pipelineUuid);
        final DocRef ref = new DocRef(PipelineDoc.TYPE, pipelineUuid, pipeline.getName());
        final Optional<String> copyOf = guard.copyOf(ref);
        final DocRef target = copyOf.isPresent()
                ? new DocRef(PipelineDoc.TYPE, copyOf.get(), readPipeline(copyOf.get()).getName())
                : ref;
        final String name = target.getName() + EVALUATION;
        final DocRef beside = places.documentationBeside(target, name).orElse(null);
        final DocRef existing = BuildDocumentation.named(docs.buildDocs(build), DocumentationDoc.TYPE, name);
        if ((existing != null || beside != null) && change.isEmpty()) {
            throw new ToolRefusal("This updates the pipeline's evaluation report: give change, one line on what is "
                                  + "new");
        }
        final String role = pipelineShapes.role(pipelineUuid);
        final Writer writer = new Writer(context, null, change.isEmpty()
                ? "Created"
                : change, null, null, null);
        final DocumentationDoc doc;
        if (existing != null) {
            guard.checkInBuild(context.session(), existing);
            doc = writer.writeReport(existing, body);
        } else if (beside != null) {
            doc = writer.writeReport(docs.workingCopy(name, build, beside, role), body);
        } else {
            doc = guard.createFilled(DocumentationDoc.TYPE, name, build, made -> writer.writeReport(made, body),
                    false, role);
        }
        recordInputs(build, InputDigests.evaluation(pipelineUuid), pipelineUuid, List.of(InputDigests.CODE));
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("type", DocumentationDoc.TYPE);
        result.put("uuid", doc.getUuid());
        result.put("name", doc.getName());
        result.put("written", BuildDocumentation.written(existing, beside));
        result.put("link", context.links().documentTarget(new DocRef(DocumentationDoc.TYPE, doc.getUuid())));
        result.put("hint", "Give the user the link. Once they approve, promote_build puts it beside pipeline '"
                           + target.getName() + "'" + (beside != null
                ? " (over the earlier report, after a backup)"
                : "") + ".");
        return result;
    }

    private void recordInputs(final String build,
                              final String output,
                              final String pipelineUuid,
                              final List<String> inputs) {
        if (inputDigests != null) {
            inputDigests.get().record(build, output, pipelineUuid, inputs);
        }
    }

    private PipelineDoc readPipeline(final String uuid) {
        return documentAccess.read(new DocRef(PipelineDoc.TYPE, uuid), PipelineDoc.class)
                .orElseThrow(() -> new ToolRefusal("Pipeline " + uuid + " can't be read: it doesn't exist, or you "
                                                   + "don't have permission to view it"));
    }

    // Documentation goes down to the field, with the values the sample gave: it needs the sample.
    private static String streamsNeeded(final KeptMappings.KeptXslt kept) {
        final String kind = kept.kept().kind();
        final boolean discovery = kept.kept().payload() != null
                                  && JsonValues.truthy(kept.kept().payload().get("discovery"));
        final String what = KeptMapping.TRANSLATION.equals(kind) || discovery
                ? "sample raw streams"
                : "cef".equals(kind)
                        ? "Events streams it sends"
                        : "Events streams it indexes";
        final String from = KeptMapping.TRANSLATION.equals(kind)
                ? "mapping"
                : "cef".equals(kind)
                        ? "CEF plan"
                        : "index plan";
        return "Give stream_ids (the pipeline's " + what + "): the Field mapping section is generated from the "
               + from + " kept with the XSLT by stepping them, each field with the values the sample gave";
    }

    /// 'Source fields', for the Field mapping section: each source field
    /// the documentation describes, with its meaning and codes.
    ///
    /// @param notes The build's source notes ([TranslationBuilds#notesInBuild]).
    /// @return The section, or "" when they describe no field.
    static String sourceFieldsMarkdown(final Map<String, Object> notes) {
        final List<String> lines = new ArrayList<>();
        if (notes.get("fields") instanceof final List<?> fields) {
            for (final Object item : fields) {
                if (item instanceof final Map<?, ?> field) {
                    final List<String> codes = new ArrayList<>();
                    if (field.get("values") instanceof final Map<?, ?> values) {
                        values.forEach((code, meaning) -> codes.add("`" + code + "`: " + meaning));
                    }
                    lines.add("| `" + field.get("field") + "` | " + NullSafe.string(field.get("meaning") == null
                            ? null
                            : String.valueOf(field.get("meaning"))).replace("|", "/") + " | "
                              + String.join("; ", codes).replace("|", "/") + " |");
                }
            }
        }
        if (lines.isEmpty()) {
            return "";
        }
        final List<String> out = new ArrayList<>(List.of("### Source fields", "", "What the source's documentation "
                                                                                 + "says each field holds.", "",
                "| Source field | Meaning | Codes |", "| --- | --- | --- |"));
        out.addAll(lines);
        return String.join("\n", out) + "\n";
    }

    /// @param call The call.
    /// @param name The argument's name.
    /// @return The errors the user accepts, as given: a list of objects (or one), or either as JSON text.
    /// @throws ToolRefusal if they are not given so.
    static List<Accepted> acceptedErrors(final ToolCall call, final String name) {
        Object value = argsMap(call).get(name);
        if (value instanceof final String text) {
            if (text.isBlank()) {
                return List.of();
            }
            try {
                value = ToolJson.loads(text.strip());
            } catch (final RuntimeException e) {
                throw new ToolRefusal(name + " is a list of objects, {element, example, reason, matches}");
            }
        }
        final List<Object> items = new ArrayList<>();
        if (value instanceof final Map<?, ?> one) {
            items.add(one);
        } else if (value instanceof final List<?> list) {
            items.addAll(list);
        }
        final List<Accepted> accepted = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            if (!(items.get(i) instanceof final Map<?, ?> map)) {
                throw new ToolRefusal(name + "[" + i + "] must be an object, {element, example, reason, "
                                      + "matches}");
            }
            for (final String key : List.of("example", "reason")) {
                if (map.get(key) == null) {
                    throw new ToolRefusal(name + "[" + i + "]." + key + " is required");
                }
            }
            accepted.add(new Accepted(text(map.get("element")), String.valueOf(map.get("example")),
                    String.valueOf(map.get("reason")), text(map.get("matches"))));
        }
        return accepted;
    }

    private static Map<String, String> fieldDescriptions(final ToolCall call) {
        Object value = argsMap(call).get(FIELD_DESCRIPTIONS_ARG);
        if (value == null) {
            return Map.of();
        }
        if (value instanceof final String text) {
            if (text.isBlank()) {
                return Map.of();
            }
            try {
                value = ToolJson.loads(text);
            } catch (final RuntimeException e) {
                throw new ToolRefusal(NOT_AN_OBJECT);
            }
        }
        if (!(value instanceof final Map<?, ?> map)) {
            throw new ToolRefusal(NOT_AN_OBJECT);
        }
        final Map<String, String> out = new LinkedHashMap<>();
        map.forEach((field, description) -> out.put(descriptionKey(String.valueOf(field)), description == null
                ? ""
                : String.valueOf(description)));
        return out;
    }

    // A field's key as the descriptions are matched by it: a Data value's path with its /@Value (given without it,
    // descriptions would match nothing and be asked for again), single quotes round a name.
    static String descriptionKey(final String key) {
        final String quoted = ToolText.strip(key).replaceAll("\\[@Name=\"([^\"]*)\"\\]", "[@Name='$1']");
        return quoted.contains("/") && DATA_NAMED.matcher(quoted).find()
                ? quoted + "/@Value"
                : quoted;
    }

    private static String text(final Object value) {
        return value == null
                ? null
                : String.valueOf(value);
    }

    // Links to documents by UUID alone, each given its document's type: Stroom opens a document from a link only with
    // both (a model may leave the type out, as the chat fills it in for its own answers, and the template's and the
    // XSLT's links in a pipeline's documentation would open nothing). A UUID no document the user can open has is
    // refused, as a broken link is.
    private String typedLinks(final String body) {
        final Matcher link = UNTYPED_DOCUMENT_LINK.matcher(body);
        final StringBuilder out = new StringBuilder();
        final Set<String> unknown = new LinkedHashSet<>();
        while (link.find()) {
            final String uuid = link.group(1);
            final Optional<DocRef> docRef = documentAccess.findDocRef(uuid);
            if (docRef.isEmpty()) {
                unknown.add(uuid);
            }
            link.appendReplacement(out, Matcher.quoteReplacement(docRef
                    .map(found -> "?action=open-doc&docType=" + found.getType() + "&docUuid=" + found.getUuid())
                    .orElse(link.group())));
        }
        link.appendTail(out);
        if (!unknown.isEmpty()) {
            throw new ToolRefusal("These links name no document the user can open: " + String.join(", ", unknown)
                                  + ". Copy each UUID from a tool's result (never type one), or leave the link "
                                  + "out, and call again.");
        }
        return out.toString();
    }

    // Documentation naming the build's test feed: refused, as the feed is never promoted (it is tidied up after
    // promotion) and the documentation, promoted, would name a feed production doesn't have.
    private void refuseTestFeedsNamed(final String build, final String body) {
        if (testFeeds == null) {
            return;
        }
        final BuildTestFeeds feeds = testFeeds.get();
        final List<String> named = BuildTestFeeds.named(body, feeds.names(build));
        if (!named.isEmpty()) {
            throw new ToolRefusal("The documentation names the build's test feed" + (named.size() == 1
                    ? ""
                    : "s") + " '" + String.join("', '", named) + "', which is never promoted (it is tidied up "
                                  + "after promotion), so production has no such feed. Name "
                                  + BuildTestFeeds.nameInstead(feeds.productionFeeds(build)) + " instead, then "
                                  + "call again. Nothing was written.");
        }
    }

    // Links to documents the user can't open, such as a feed's UUID typed by hand with a digit doubled, a broken link
    // in the documentation promoted to production. Each link must name a document of its type.
    private void refuseBrokenLinks(final String body) {
        final Set<String> broken = new LinkedHashSet<>();
        final Matcher link = DOCUMENT_LINK.matcher(body);
        while (link.find()) {
            final String type = link.group(1);
            final String uuid = link.group(2);
            final boolean found = documentAccess.findDocRef(uuid)
                    .filter(docRef -> type.equals(docRef.getType()))
                    .isPresent();
            if (!found) {
                broken.add(type + " " + uuid);
            }
        }
        if (!broken.isEmpty()) {
            throw new ToolRefusal("These links name no " + (broken.size() == 1
                    ? "document"
                    : "documents") + " of that type the user can open: " + String.join(", ", broken)
                                  + ". Copy each UUID from a tool's result (never type one), or leave the link "
                                  + "out, and call again.");
        }
    }

    private static String first(final String text, final int count) {
        return text.substring(0, Math.min(count, text.length()));
    }

    // An accepted error as the doc keeps it.
    /// @param accepted An error the user accepts.
    /// @param stamp    The date it is accepted.
    /// @return It as kept.
    static AcceptedErrors.Entry entryOf(final Accepted accepted, final String stamp) {
        return AcceptedErrors.entry(accepted.element(), accepted.example(), accepted.reason(), stamp,
                accepted.matches());
    }

    /// @param accepted An error the user accepts.
    /// @return It as the user is shown it: its element, the kind of message, and why it is benign.
    static String acceptedSaid(final Accepted accepted) {
        return NullSafe.nonBlankStringElse(accepted.element(), "any element") + ": "
               + (NullSafe.isNonEmptyString(accepted.matches())
                ? accepted.matches()
                : first(accepted.example(), 200)) + " -- " + accepted.reason();
    }

    /// @return The schema of an error the user accepts.
    static ObjectSchema acceptedError() {
        return ObjectSchema.builder()
                .description("An error the user says is benign, as triage showed it.")
                .addStringProperty("element", "The element it comes from, e.g. 'decorationFilter'.")
                .addStringProperty("example", "An example message, as triage showed it.")
                .addStringProperty("reason", "Why it is benign, in the user's words.")
                .addStringProperty("matches", "The kind of message it covers, with * for the parts that vary, "
                                              + "e.g. 'No HR record for user svc-*'; defaults to the example "
                                              + "(numbers and quoted values vary).")
                .required("example", "reason")
                .build();
    }


    /// The markdown with a line in its Open items section (a list item at its end), once: added where it isn't there
    /// already, and the section added at the end where there is none.
    ///
    /// @param markdown The documentation's markdown.
    /// @param line     The line.
    /// @return The markdown with it.
    static String withOpenItem(final String markdown, final String line) {
        final String text = NullSafe.string(markdown);
        if (text.contains(line)) {
            return text;
        }
        final List<String> lines = new ArrayList<>(text.lines().toList());
        int section = -1;
        int level = 0;
        for (int n = 0; n < lines.size(); n++) {
            final String stripped = lines.get(n).strip();
            if (stripped.startsWith("#") && stripped.replaceFirst("^#+", "").strip().toLowerCase(Locale.ROOT)
                    .startsWith("open items")) {
                section = n;
                level = stripped.length() - stripped.replaceFirst("^#+", "").length();
                break;
            }
        }
        if (section < 0) {
            return text.stripTrailing() + "\n\n## Open items\n\n- " + line + "\n";
        }
        int end = lines.size();
        for (int n = section + 1; n < lines.size(); n++) {
            final String stripped = lines.get(n).strip();
            if (stripped.startsWith("#")) {
                final int depth = stripped.length() - stripped.replaceFirst("^#+", "").length();
                if (depth <= level) {
                    end = n;
                    break;
                }
            }
        }
        // A section saying only that there are none (e.g. "None recorded.") has the line in place of that.
        final List<String> body = lines.subList(section + 1, end).stream().filter(one -> !one.isBlank()).toList();
        if (body.size() == 1 && NONE_ONLY.matcher(body.getFirst().strip()).matches()) {
            lines.subList(section + 1, end).clear();
        }
        final int sectionLevel = level;
        end = section + 1 + (int) lines.subList(section + 1, lines.size()).stream()
                .takeWhile(one -> !isHeadingAtOrAbove(one, sectionLevel))
                .count();
        int last = end;
        while (last > section + 1 && lines.get(last - 1).isBlank()) {
            last--;
        }
        final List<String> added = new ArrayList<>(List.of("", "- " + line));
        if (end < lines.size()) {
            added.add("");
        }
        lines.subList(last, end).clear();
        lines.addAll(last, added);
        return String.join("\n", lines) + "\n";
    }

    // Whether a line is a heading at the level given or above it.
    private static boolean isHeadingAtOrAbove(final String line, final int level) {
        final String stripped = line.strip();
        return stripped.startsWith("#") && stripped.length() - stripped.replaceFirst("^#+", "").length() <= level;
    }

    /// @param markdown Markdown given.
    /// @return True if no line of it is a heading.
    static boolean noHeadings(final String markdown) {
        return NullSafe.string(markdown).lines().map(String::strip).noneMatch(line -> line.startsWith("#"));
    }

    /// The sections of [#REQUIRED_SECTIONS] a pipeline's documentation has no heading for.
    ///
    /// @param body The documentation's markdown.
    /// @return The missing ones, in order; empty when it has them all.
    static List<String> missingSections(final String body) {
        final List<String> headings = NullSafe.string(body).lines()
                .map(String::strip)
                .filter(line -> line.startsWith("#"))
                .map(line -> line.replaceFirst("^#+", "").strip().toLowerCase(Locale.ROOT))
                .toList();
        return REQUIRED_SECTIONS.stream()
                .filter(section -> headings.stream().noneMatch(heading ->
                        heading.startsWith(section.toLowerCase(Locale.ROOT))))
                .toList();
    }

    // --------------------------------------------------------------------------------



    /// An error the user accepts as benign.
    ///
    /// @param element The element it comes from, or null for any.
    /// @param example An example message.
    /// @param reason  Why it is benign, in the user's words.
    /// @param matches The kind of message it covers, or null for the example's.
    record Accepted(String element, String example, String reason, String matches) {

    }

    /// What to document of a pipeline.
    ///
    /// @param build        The build.
    /// @param pipeline     The pipeline.
    /// @param body         The documentation, without its version control.
    /// @param change       What changed, or "".
    /// @param streamIds    The sample streams given.
    /// @param accepting    The errors the user accepts.
    /// @param layout       The Field mapping layout asked for, or null.
    /// @param descriptions The field descriptions given.
    private record Pipeline(String build,
                            PipelineDoc pipeline,
                            String body,
                            String change,
                            List<Long> streamIds,
                            List<Accepted> accepting,
                            String layout,
                            Map<String, String> descriptions) {

        private Pipeline withBody(final String newBody) {
            return new Pipeline(build, pipeline, newBody, change, streamIds, accepting, layout, descriptions);
        }
    }

    // Writes the documentation into a doc: the Errors section, the title, and the change pending in its version
    // control.
    private final class Writer {

        private final ToolCallContext context;
        private final Pipeline request;
        private final String change;
        private final KeptMappings.KeptXslt kept;
        private final List<AcceptedErrors.Entry> newEntries;
        private final List<Map<String, Object>> errors;

        private Writer(final ToolCallContext context,
                       final Pipeline request,
                       final String change,
                       final KeptMappings.KeptXslt kept,
                       final List<AcceptedErrors.Entry> newEntries,
                       final List<Map<String, Object>> errors) {
            this.context = context;
            this.request = request;
            this.change = change;
            this.kept = kept;
            this.newEntries = newEntries;
            this.errors = errors;
        }

        private DocumentationDoc write(final DocRef ref) {
            final DocumentationDoc doc = writes.documentation(ref);
            final String old = BuildRecords.bodyText(doc);
            final List<AcceptedErrors.Entry> accepted = AcceptedErrors.merge(AcceptedErrors.readAccepted(old),
                    newEntries);
            // Only the generated section: the agent's own sections on errors (an evaluation's analysis) stay as
            // written.
            final String text = KeptMapping.replaceSection(request.body(), "Errors",
                    BuildDocumentation.errorsSection(errors, accepted), true);
            return writes.write(BuildRecords.withBodyText(doc, MarkdownHtml.escapeTags(docs.withChange(
                    context.session(), DocumentationText.titled(text, doc.getName()), old, change, kept))));
        }

        private DocumentationDoc writeReport(final DocRef ref, final String body) {
            final DocumentationDoc doc = writes.documentation(ref);
            final String old = BuildRecords.bodyText(doc);
            return writes.write(BuildRecords.withBodyText(doc, MarkdownHtml.escapeTags(docs.withChange(
                    context.session(), DocumentationText.titled(body, doc.getName()), old, change, null))));
        }
    }
}
