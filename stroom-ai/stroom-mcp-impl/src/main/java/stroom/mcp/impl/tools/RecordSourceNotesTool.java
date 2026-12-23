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

import stroom.ai.impl.AiCompactionConfig;
import stroom.ai.impl.AiConfig;
import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.FeedDocNames;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema;
import stroom.ai.impl.tools.ToolSchema.ArraySchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.TimelineRoles;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.draft.FieldPlacements;
import stroom.ai.impl.tools.draft.GroupCatalogues;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.shared.AiToolCategory;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;
import stroom.explorer.shared.ExplorerNode;
import stroom.security.shared.DocumentPermission;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;

/// `record_source_notes` - keeps the user's vendor or event reference documentation in Stroom, and the notes condensed
/// from it, as Documentation docs in the build, named for the build's feed: each document verbatim
/// (`<feed> - Reference - <title>`), and `<feed> - Source notes` with the field dictionary and the catalogue of event
/// types, carried as a block the tools read back ([SourceNotes]). It keeps fields and documents only: the event types,
/// documented ones among them (basis documentation), are proposed and confirmed through `catalogue_event_types`, which
/// keeps the catalogue in the same notes doc ([#recordCatalogue]). Called again for the same source, the notes doc is
/// updated: what earlier calls recorded stays unless given again.
class RecordSourceNotesTool extends AbstractBuiltInTool {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(RecordSourceNotesTool.class);

    static final String BUILD_ARG = "build";
    static final String SOURCE_ARG = "source";
    static final String SUMMARY_ARG = "summary";
    static final String FIELDS_ARG = "fields";
    static final String REFERENCES_ARG = "references";
    static final String DOCUMENTS_ARG = "documents";
    static final String CONTEXT_TOKENS_ARG = "context_tokens";
    // A document's workspace file, and the numbered part of it a text is.
    private static final String PATH = "path";
    private static final String PART = "part";
    private static final String PARTS = "parts";
    // The argument event types were once given in: they go through catalogue_event_types now.
    private static final String EVENTS = "events";

    // A note's keys, in the order the notes keep them; the first required key names the note.
    private static final List<String> FIELD_KEYS = List.of("field", "meaning", "type", "example",
            "event_logging_path", "values", "column", "basis", "confidence");
    private static final List<String> FIELD_REQUIRED = List.of("field", "meaning");
    private static final int MAX_NAME = 200;
    // Where a note came from: the user's documentation (the default), or the agent's own knowledge of the source.
    private static final String DOCUMENTATION = "documentation";
    /// A note from the agent's own knowledge of the source, not the user's documentation.
    static final String AGENT_KNOWLEDGE = "agent_knowledge";
    /// A catalogue entry the agent proposed and the user confirmed in a form.
    static final String USER_CONFIRMED = "user_confirmed";
    private static final List<String> CONFIDENCES = List.of("high", "medium", "low");
    /// The notes block's key for the catalogue's confirmation in progress (`catalogue_event_types`): the set last
    /// shown the user and when, and a set the user amended, until the agent sends the amendments.
    static final String CONFIRMING = GroupCatalogues.CONFIRMING;
    /// The confirmation's key for the records of the sample each event type recognises, as last checked (by TypeId),
    /// which the notes' "Event types" table shows.
    static final String RECORDS = "records";
    /// The notes block's key for where the catalogue came from: [#MADE_BY_TOOL] or [#MADE_BY_READ_BACK].
    static final String MADE_BY = GroupCatalogues.MADE_BY;
    /// A catalogue made by catalogue_event_types, which takes the user through it (its catch-all among it): kept
    /// so when a hand edit is read back into it.
    static final String MADE_BY_TOOL = ToolName.CATALOGUE_EVENT_TYPES.id();
    /// A catalogue read back from a hand-written translation (rebuild_mapping), never one the tool made.
    static final String MADE_BY_READ_BACK = "read back from a hand-written translation";
    // The block keys the catalogue_event_types tool keeps, carried from one write of the notes to the next: the
    // build's group's catalogue entry, with the other groups' entries kept as they are.
    private static final List<String> CATALOGUE_KEYS = GroupCatalogues.ENTRY_KEYS;
    private final WriteGuard guard;
    private final DocumentAccess documentAccess;
    private final DocumentWrites documentWrites;
    private final EventVersions eventVersions;
    private final BuildPlan plan;
    // Carries the feed's promoted notes into a build that has none yet; none in tests that make the tool themselves.
    private Provider<CatalogueNotes> catalogueNotes;
    // The compaction settings a long manual's threshold is worked out with; the defaults where none is set.
    private Provider<AiConfig> aiConfig;

    @Inject
    RecordSourceNotesTool(final WriteGuard guard,
                          final DocumentAccess documentAccess,
                          final DocumentWrites documentWrites,
                          final EventVersions eventVersions,
                          final BuildPlan plan) {
        super(ToolName.RECORD_SOURCE_NOTES);
        this.guard = guard;
        this.documentAccess = documentAccess;
        this.documentWrites = documentWrites;
        this.eventVersions = eventVersions;
        this.plan = plan;
    }

    /// The feed's promoted notes carried into a build before its first notes are recorded (set by injection), so a
    /// later source type group's build adds to the feed's one notes doc, its source-wide notes shared.
    ///
    /// @param catalogueNotes The build's catalogue and notes.
    @Inject
    void setCatalogueNotes(final Provider<CatalogueNotes> catalogueNotes) {
        this.catalogueNotes = catalogueNotes;
    }

    /// The compaction settings a manual's threshold for reading it whole is worked out with (set by injection).
    ///
    /// @param aiConfig Stroom AI's settings.
    @Inject
    void setAiConfig(final Provider<AiConfig> aiConfig) {
        this.aiConfig = aiConfig;
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.CONTENT;
    }

    @Override
    public boolean isReadOnly() {
        // It writes Documentation docs in the build.
        return false;
    }

    @Override
    public boolean changesOnlyItsBuild() {
        // Through WriteGuard, only what is in the build's folder.
        return true;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .checksDocuments(DocumentPermission.VIEW, DocumentPermission.EDIT)
                .note("The Documentation docs are created in the build folder, and changed, as the user; a "
                      + "document given by uuid is read as the user, who needs View on it.")
                .build();
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder(toolName())
                .description(BuildPlan.onboardingLabel(ToolName.RECORD_SOURCE_NOTES.id())
                             + "Keep the user's vendor or event reference documentation in Stroom, and the notes "
                             + "condensed from it, as Documentation docs in the build: each document verbatim "
                             + "('<feed> - Reference - <title>'), and '<feed> - Source notes' with the field "
                             + "dictionary. Needs the build's feed (create_feed first). The notes are read back "
                             + "by the tools: draft_translation_mapping (build=) drafts from them (fields where "
                             + "the dictionary puts them), and "
                             + "write_documentation lists the source fields with their meanings. Promotion puts them "
                             + "beside the feed. The event types the documentation describes are proposed through "
                             + ToolName.CATALOGUE_EVENT_TYPES.id()
                             + " (basis documentation), which keeps the catalogue "
                             + "in the same notes. A manual already in Stroom goes in by its uuid "
                             + "(documents=[{uuid}]): Stroom reads it whole and gives you its sections, so never "
                             + "read or condense it yourself. Only short text the user has to hand goes as text, in "
                             + "numbered parts if long.\n\n"
                             + "For documentation the user gave (pasted, attached, or already in Stroom), and for "
                             + "what you know of a source yourself (a vendor's published fields), each such note "
                             + "marked basis=agent_knowledge with a confidence. Never notes guessed from the "
                             + "sample's values: the draft would follow them over the sample "
                             + "(draft_translation_mapping reads those itself). The result's to_review lists your "
                             + "notes of low confidence: put those to the user first.")
                .parameters(ObjectSchema.builder()
                        .addStringProperty(BUILD_ARG, CreateFeedTool.BUILD_DESCRIPTION)
                        .addStringProperty(SOURCE_ARG, "Source name, e.g. 'Acme door controller'.")
                        .addStringProperty(SUMMARY_ARG, "What the documentation says about the source, in a few "
                                                        + "lines.")
                        .addProperty(FIELDS_ARG, list("Field dictionary condensed from the documentation.",
                                fieldNote()))
                        .addProperty(REFERENCES_ARG, stringArraySchema("Titles or links of the documents used."))
                        .addProperty(DOCUMENTS_ARG, list("The user's documents themselves, kept verbatim in Stroom "
                                                         + "as Documentation docs '<feed> - Reference - <title>', "
                                                         + "to read and search later (find_in_content pattern=an "
                                                         + "event id).", referenceDocument()))
                        .addIntegerProperty(CONTEXT_TOKENS_ARG, "Over /mcp: your context window in tokens, if "
                                                                + "not ~131k.")
                        .required(BUILD_ARG, SOURCE_ARG, SUMMARY_ARG)
                        .build())
                .build();
    }

    @Override
    public ToolResult execute(final ToolCall call, final ToolCallContext context) {
        try {
            return JsonResults.of(record(call, context));
        } catch (final ToolRefusal e) {
            return JsonResults.refused(e);
        }
    }

    private Map<String, Object> record(final ToolCall call, final ToolCallContext context) {
        final String build = required(call, BUILD_ARG);
        final String source = required(call, SOURCE_ARG);
        if (!objects(call, EVENTS).isEmpty()) {
            // The event types go through the catalogue, checked against every sampled record and confirmed by the
            // user; recorded here, they were never checked.
            throw new ToolRefusal("Nothing recorded: record_source_notes keeps fields and documents only. Propose "
                                  + "the event types the documentation describes through "
                                  + ToolName.CATALOGUE_EVENT_TYPES.id() + " build=" + build + " proposals=[{op: add, "
                                  + "type_id, title, description, event_detail, recognised_by, basis: "
                                  + "documentation}], which checks them against the records; send the fields and "
                                  + "documents here without events.");
        }
        // Named for the build's feed, never the source's free text; a build with no feed yet is refused, so no notes or
        // reference doc is made with a bare name.
        final String feed = BuildDocFeed.of(plan, build);
        if (NullSafe.isBlankString(feed)) {
            throw new ToolRefusal(noFeed(build));
        }
        final String givenSummary = NullSafe.string(rawArg(call, SUMMARY_ARG));
        final List<Map<String, Object>> givenFields = notes(call, FIELDS_ARG, FIELD_KEYS, FIELD_REQUIRED);
        final List<Map<String, Object>> pathProblems = unknownPaths(context, build, givenFields);
        final List<Map<String, Object>> documents = documents(call);
        // One call's read-add-write of the build's notes (and the Reference docs whose parts they track) at a time:
        // clients send tool calls in parallel, and two parts of a manual each read the notes before the other wrote
        // them, one part lost.
        // Across nodes, where the lock doesn't reach, a save another came between is refused and made again.
        final Map<String, Object> result = StaleSaves.retried("Source notes of " + build, () -> {
            synchronized (notesLock(build)) {
                return recorded(call, context, build, source, feed, givenSummary, givenFields, pathProblems,
                        documents);
            }
        });
        return plan.withNext(context, build, result);
    }

    // The notes and documents recorded, read from and written to the build: under the notes' lock.
    private Map<String, Object> recorded(final ToolCall call,
                                         final ToolCallContext context,
                                         final String build,
                                         final String source,
                                         final String feed,
                                         final String givenSummary,
                                         final List<Map<String, Object>> givenFields,
                                         final List<Map<String, Object>> pathProblems,
                                         final List<Map<String, Object>> documents) {
        // A build working from a feed with notes beside it adds to them: carried in first, as catalogue_event_types
        // carries them.
        carryBesideFeeds(build);
        // Called again for the same source (a manual sent a part at a time), the build's docs are updated, not made
        // twice: the build refuses a second doc of one name.
        final Map<String, WriteGuard.BuildDoc> contents = contents(build);
        final String notesName = notesName(contents, feed);
        final Map<String, Object> earlier = earlierNotes(contents, notesName, build);
        final KeptDocs kept = keep(context, contents, build, feed, documents,
                JsonValues.mapOrEmpty(earlier.get(KeptManuals.DOCUMENT_PARTS)), intArg(call, CONTEXT_TOKENS_ARG));
        final List<Map<String, Object>> keptDocs = kept.docs();
        final String summary = NullSafe.isBlankString(givenSummary)
                ? text(earlier.get("summary"))
                : givenSummary;
        // What earlier calls recorded stays, unless this one gives the same field again.
        final List<Map<String, Object>> fields = merged(earlier.get("fields"), givenFields, FIELD_KEYS,
                FIELD_REQUIRED);
        final Set<String> references = new LinkedHashSet<>(JsonValues.strings(earlier.get("references")));
        references.addAll(stringListArg(call, REFERENCES_ARG));
        final Set<String> keptNames = new LinkedHashSet<>(JsonValues.strings(earlier.get("documents")));
        keptDocs.forEach(doc -> keptNames.add(text(doc.get("name"))));

        final DocumentationDoc notesDoc = written(context.session(), contents, build, notesName,
                notesText(source, summary, fields, List.copyOf(references), List.copyOf(keptNames),
                        catalogueKept(earlier, keptManuals(earlier, kept))));
        // Each manual read by section noted in its parsed-documentation cache, its pick and sections done kept.
        kept.bySection().forEach((name, manual) -> cache(context, build, name, manual));
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("type", DocumentationDoc.TYPE);
        result.put("uuid", notesDoc.getUuid());
        result.put("name", notesDoc.getName());
        result.put("fields", fields.size());
        result.put("documents_kept", keptDocs);
        if (!kept.manuals().isEmpty()) {
            // How each manual Stroom now holds whole is read: whole, or past the model's threshold by section.
            result.put("manuals", kept.manuals());
        }
        final List<String> review = toReview(fields, "field");
        if (!review.isEmpty()) {
            // The agent's own notes it is least sure of: for the user to confirm or correct first.
            result.put("to_review", review);
        }
        if (!pathProblems.isEmpty()) {
            result.put("path_problems", pathProblems);
        }
        result.put("hint", manualsHint(kept) + (pathProblems.isEmpty()
                ? ""
                : pathProblems.size() + " event_logging_path(s) aren't in the event-logging schema and were left "
                  + "out (path_problems says what is allowed where each stops): call again with just those fields "
                  + "and corrected paths; the rest is kept. ")
                           + "draft_translation_mapping with build= drafts from these notes. The event types the "
                           + "documentation describes go through " + ToolName.CATALOGUE_EVENT_TYPES.id() + " (basis "
                           + "documentation): checked against the records and confirmed by the user.");
        return result;
    }

    // Why nothing is recorded for a build with no feed yet: its notes and kept documents are named for its feed.
    private static String noFeed(final String build) {
        return "Nothing recorded: build " + build + " has no feed yet, and its source notes and kept documents are "
               + "named for its feed ('<feed> - Source notes', '<feed> - Reference - <title>'). Make the feed "
               + "first (" + ToolName.CREATE_FEED.id() + " build=" + build
               + "), or for a feed already in Stroom name it ("
               + ToolName.START_BUILD.id() + " build=" + build + " feeds=[<feed>]), then record the notes.";
    }

    // The notes beside the feeds the build works from carried in, where the build has none yet.
    private void carryBesideFeeds(final String build) {
        if (catalogueNotes == null) {
            return;
        }
        try {
            catalogueNotes.get().carryBesideFeeds(build, plan.worksFrom(build));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No promoted notes carried into {}: {}", build, e.getMessage()), e);
        }
    }

    // The user's documents: those already in Stroom named; a workspace file read by its path; text kept whole, or put
    // together from its numbered parts, each part sent once. Each manual, once whole, is said to be read whole or,
    // past the model's threshold, by section.
    private KeptDocs keep(final ToolCallContext context,
                          final Map<String, WriteGuard.BuildDoc> contents,
                          final String build,
                          final String feed,
                          final List<Map<String, Object>> documents,
                          final Map<String, Object> earlierParts,
                          final Integer contextTokens) {
        final KeptManuals.Threshold threshold = KeptManuals.threshold(context, contextTokens, compactionConfig());
        final SessionWorkspace workspace = context.workspace().orElse(null);
        final List<Map<String, Object>> keptDocs = new ArrayList<>();
        final List<Map<String, Object>> manuals = new ArrayList<>();
        final Map<String, Object> parts = new LinkedHashMap<>(earlierParts);
        // The manuals read by section, for catalogue_event_types to give a section at a time.
        final Map<String, ManualSections.Kept> bySection = new LinkedHashMap<>();
        for (final Map<String, Object> document : documents) {
            final String uuid = text(document.get("uuid"));
            if (NullSafe.isNonEmptyString(uuid)) {
                // Already in Stroom (uploaded by the user): kept where it is, and named in the notes.
                final DocumentationDoc existing = documentAccess.read(new DocRef(DocumentationDoc.TYPE, uuid),
                                DocumentationDoc.class)
                        .orElseThrow(() -> new ToolRefusal(FeedNames.notFound("No Documentation doc '" + uuid
                                                                              + "'")));
                final Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("uuid", uuid);
                entry.put("name", existing.getName());
                entry.put("already_in_stroom", true);
                keptDocs.add(entry);
                final String body = BuildRecords.bodyText(existing);
                manuals.add(sectioned(KeptManuals.reading(existing.getName(), uuid, body, threshold, workspace), 0,
                        body, bySection));
            }
        }
        // A document sent in parts: each of its parts in this call added in turn, the doc written once.
        final Map<String, KeptManuals.Assembled> assembled = new LinkedHashMap<>();
        final Set<String> changed = new LinkedHashSet<>();
        for (int i = 0; i < documents.size(); i++) {
            final Map<String, Object> document = documents.get(i);
            if (NullSafe.isNonEmptyString(text(document.get("uuid")))) {
                continue;
            }
            final String title = text(document.get("title"));
            final String name = cut(FeedDocNames.reference(feed, title));
            final String origin = text(document.get("source"));
            final String header = "# " + title + "\n\n" + (origin.isEmpty()
                    ? ""
                    : "Source: " + origin + "\n\n");
            final String where = DOCUMENTS_ARG + "[" + i + "]";
            if (document.get(PARTS) instanceof final Integer total) {
                final KeptManuals.Assembled before = assembled.get(name);
                final String existing = before == null
                        ? bodyOf(contents, name)
                        : before.body();
                final Map<String, Object> entry = before == null
                        ? JsonValues.map(parts.get(name))
                        : before.entry();
                final KeptManuals.Assembled after = KeptManuals.withPart(existing, existing == null
                                ? null
                                : entry, header, (Integer) document.get(PART), total, text(document.get("text")),
                        where);
                assembled.put(name, after);
                if (!after.already()) {
                    changed.add(name);
                }
            } else {
                final String path = text(document.get(PATH));
                final String manual = path.isEmpty()
                        ? text(document.get("text")).strip()
                        : KeptManuals.workspaceText(context, path, where + "." + PATH);
                final DocumentationDoc kept = written(context.session(), contents, build, name, header + manual
                                                                                              + (manual.endsWith("\n")
                        ? ""
                        : "\n"));
                keptDocs.add(Map.of("uuid", kept.getUuid(), "name", kept.getName()));
                manuals.add(sectioned(KeptManuals.reading(kept.getName(), kept.getUuid(), manual, threshold,
                        workspace), header.length(), manual, bySection));
            }
        }
        assembled.forEach((name, after) -> {
            final String uuid = changed.contains(name)
                    ? written(context.session(), contents, build, name, after.body()).getUuid()
                    : contents.get(DocumentationDoc.TYPE + "\n" + name).uuid();
            parts.put(name, after.entry());
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("uuid", uuid);
            entry.put("name", name);
            entry.put(PARTS, after.entry().get(PARTS));
            if (!after.missing().isEmpty()) {
                entry.put("missing_parts", after.missing());
            }
            if (!changed.contains(name)) {
                entry.put("already_kept", true);
            }
            keptDocs.add(entry);
            if (after.manual() != null) {
                manuals.add(sectioned(KeptManuals.reading(name, uuid, after.manual(), threshold, workspace),
                        ManualSections.number(after.entry().get(KeptManuals.HEADER_CHARS)), after.manual(),
                        bySection));
            }
        });
        return new KeptDocs(keptDocs, parts, manuals, bySection);
    }

    // A manual's reading, noted as read by section where it is: its doc, and where the manual starts in the doc.
    private static Map<String, Object> sectioned(final Map<String, Object> reading,
                                                 final int headerChars,
                                                 final String manual,
                                                 final Map<String, ManualSections.Kept> bySection) {
        if ("by section".equals(reading.get("read"))) {
            bySection.put(text(reading.get("name")), new ManualSections.Kept(text(reading.get("uuid")), headerChars,
                    ManualSections.number(reading.get("threshold_chars")), manual));
        }
        return reading;
    }

    // The notes block's keys of the manuals kept in this call: those sent in parts, and those read by section (each
    // one's pick and sections done kept while it is the same doc).
    private static Map<String, Object> keptManuals(final Map<String, Object> earlier, final KeptDocs kept) {
        final Map<String, Object> out = new LinkedHashMap<>();
        if (!kept.parts().isEmpty()) {
            out.put(KeptManuals.DOCUMENT_PARTS, kept.parts());
        }
        if (!kept.bySection().isEmpty()) {
            final Map<String, Object> listed = new LinkedHashMap<>(JsonValues.mapOrEmpty(earlier.get(
                    ManualSections.KEY)));
            kept.bySection().forEach((name, manual) -> listed.put(name, Map.of(ManualSections.UUID,
                    manual.uuid())));
            out.put(ManualSections.KEY, listed);
        }
        return out;
    }

    // What the hint says first of the manuals: parts still to send, then how to read each whole one.
    private static String manualsHint(final KeptDocs kept) {
        final List<String> says = new ArrayList<>();
        kept.docs().stream()
                .filter(doc -> doc.get("missing_parts") != null)
                .forEach(doc -> says.add("Send the missing parts " + doc.get("missing_parts") + " of '"
                                         + doc.get("name") + "', each once: Stroom keeps the parts sent."));
        if (kept.manuals().stream().anyMatch(manual -> "whole".equals(manual.get("read")))) {
            says.add("Stroom holds each manual: read one marked read=whole once, whole (read_document uuid=), and "
                     + "never send its text again.");
        }
        if (kept.manuals().stream().anyMatch(manual -> "by section".equals(manual.get("read")))) {
            says.add("A manual marked read='by section' is too long to read whole here: its 'how' says how to read "
                     + "it.");
        }
        return says.isEmpty()
                ? ""
                : String.join(" ", says) + " ";
    }

    // The text of the build's Documentation doc of a name, or null when there is none.
    private String bodyOf(final Map<String, WriteGuard.BuildDoc> contents, final String name) {
        final WriteGuard.BuildDoc there = contents.get(DocumentationDoc.TYPE + "\n" + name);
        return there == null
                ? null
                : documentAccess.read(there.docRef(), DocumentationDoc.class)
                        .map(StaleSaves::seen)
                        .map(BuildRecords::bodyText)
                        .orElse(null);
    }

    private AiCompactionConfig compactionConfig() {
        return aiConfig == null
                ? new AiCompactionConfig()
                : NullSafe.getOrElse(aiConfig.get(), AiConfig::getCompaction, new AiCompactionConfig());
    }

    // The given fields' paths the build's event-logging schema doesn't have, each left out of its note; none when
    // the schema is unreadable (the paths are then kept, as before).
    private List<Map<String, Object>> unknownPaths(final ToolCallContext context,
                                                   final String build,
                                                   final List<Map<String, Object>> fields) {
        final EventSchema schema;
        try {
            schema = eventVersions.eventSchema(context, build, eventVersions.chosenOrLatest(context, build));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No event-logging schema to check the paths against: {}",
                    e.getMessage()), e);
            return List.of();
        }
        return SourceNotes.withoutUnknownPaths(schema, fields);
    }

    /// Records the build's catalogue of event types ([Catalogue]) in its source notes, as `catalogue_event_types`
    /// keeps it: the JSON block's `event_types`, `catch_all` and `scope` (replaced whole), and the confirmation in
    /// progress; the field dictionary, documents and references stay as earlier calls recorded them.
    ///
    /// @param context    The call's context.
    /// @param build      The build.
    /// @param source     The source's name, for the notes' text (the doc is named for the build's feed,
    ///                   [#notesName]).
    /// @param catalogue  The catalogue.
    /// @param confirming The confirmation in progress ([#CONFIRMING]), or null for none.
    /// @return The notes doc's `uuid` and `name`.
    Map<String, Object> recordCatalogue(final ToolCallContext context,
                                        final String build,
                                        final String source,
                                        final Catalogue catalogue,
                                        final Map<String, Object> confirming) {
        return StaleSaves.retried("Source notes of " + build, () -> {
            synchronized (notesLock(build)) {
                return recordedCatalogue(context, build, source, catalogue, confirming);
            }
        });
    }

    // A manual read by section noted in its parsed-documentation cache: its doc, where the manual starts in it, its
    // text's hash and the threshold; what the cache held kept.
    private void cache(final ToolCallContext context,
                       final String build,
                       final String name,
                       final ManualSections.Kept manual) {
        final String cacheName = ManualSections.cacheName(name);
        synchronized (docLock(build, cacheName)) {
            final Optional<Parsed> earlier = parsed(build, manual.uuid(), cacheName);
            writeParsed(context, build, cacheName, ManualSections.cacheText(name, ManualSections.cached(
                    earlier.map(Parsed::json).orElse(Map.of()), manual)), earlier.map(Parsed::copyOf).orElse(null));
        }
    }

    /// @param build A build.
    /// @param name  The name of one of its docs.
    /// @return The lock a read-add-write of the build's doc of that name is made under.
    Object docLock(final String build, final String name) {
        return guard.buildDocLock(build, name);
    }

    /// A parsed-documentation cache ([ManualSections#cacheName]): the build's doc of the name, else, for a manual
    /// kept beside its feed (promoted), the one beside its Reference doc.
    ///
    /// @param build         The build.
    /// @param referenceUuid The Reference doc's UUID.
    /// @param name          The cache's name.
    /// @return The cache's JSON block, and the UUID of the doc beside the feed it would be a working copy of (null
    /// for the build's own); empty where there is none.
    Optional<Parsed> parsed(final String build, final String referenceUuid, final String name) {
        final WriteGuard.BuildDoc there = contents(build).get(DocumentationDoc.TYPE + "\n" + name);
        if (there != null) {
            return documentAccess.read(there.docRef(), DocumentationDoc.class)
                    .map(StaleSaves::seen)
                    .map(doc -> new Parsed(NullSafe.map(SourceNotes.readNotes(BuildRecords.bodyText(doc))), null));
        }
        if (NullSafe.isBlankString(referenceUuid)) {
            return Optional.empty();
        }
        try {
            return documentAccess.parent(new DocRef(DocumentationDoc.TYPE, referenceUuid))
                    .flatMap(folder -> documentAccess.children(folder).stream()
                            .map(ExplorerNode::getDocRef)
                            .filter(ref -> ref != null && DocumentationDoc.TYPE.equals(ref.getType())
                                           && name.equals(ref.getName()))
                            .findFirst())
                    .flatMap(ref -> documentAccess.read(ref, DocumentationDoc.class)
                            .map(doc -> new Parsed(NullSafe.map(SourceNotes.readNotes(BuildRecords.bodyText(doc))),
                                    ref.getUuid())));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No parsed documentation beside {}: {}", referenceUuid,
                    e.getMessage()), e);
            return Optional.empty();
        }
    }

    /// Writes a parsed-documentation cache in the build: its doc there, else a new one (a working copy of the one
    /// beside the feed, written back at promotion, where `copyOf` is given).
    ///
    /// @param context The call's context.
    /// @param build   The build.
    /// @param name    The cache's name.
    /// @param text    Its text.
    /// @param copyOf  The UUID of the cache beside the feed it is a working copy of, or null.
    void writeParsed(final ToolCallContext context,
                     final String build,
                     final String name,
                     final String text,
                     final String copyOf) {
        final Map<String, WriteGuard.BuildDoc> contents = contents(build);
        if (copyOf != null && !contents.containsKey(DocumentationDoc.TYPE + "\n" + name)) {
            documentWrites.writeText(guard.create(DocumentationDoc.TYPE, name, build, copyOf, false, null), text);
            return;
        }
        written(NullSafe.get(context, ToolCallContext::session), contents, build, name, text);
    }

    /// @param uuid A Documentation doc's UUID.
    /// @return Its text, where it exists and the user can read it.
    Optional<String> documentationText(final String uuid) {
        return documentAccess.read(new DocRef(DocumentationDoc.TYPE, uuid), DocumentationDoc.class)
                .map(BuildRecords::bodyText);
    }

    // The lock a read-add-write of the build's source notes is made under.
    private Object notesLock(final String build) {
        return guard.notesLock(build);
    }

    private Map<String, Object> recordedCatalogue(final ToolCallContext context,
                                                  final String build,
                                                  final String source,
                                                  final Catalogue catalogue,
                                                  final Map<String, Object> confirming) {
        final Map<String, WriteGuard.BuildDoc> contents = contents(build);
        final String notesName = notesName(contents, BuildDocFeed.of(plan, build));
        final Map<String, Object> earlier = earlierNotes(contents, notesName, build);
        // Each event type's timeline role settled as it is written: the schema's filled in (again, should its element
        // or Action have changed), a given one kept.
        final Map<String, Object> kept = new LinkedHashMap<>(TimelineRoles.filled(catalogue).toJson());
        kept.put(CONFIRMING, NullSafe.map(confirming));
        kept.put(MADE_BY, MADE_BY_TOOL);
        final DocumentationDoc doc = written(context.session(), contents, build, notesName,
                textWithCatalogue(source, earlier, kept));
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("uuid", doc.getUuid());
        out.put("name", doc.getName());
        return out;
    }

    /// @param notes A source notes doc's notes ([SourceNotes#readNotes]).
    /// @return True if its catalogue was made by catalogue_event_types ([#MADE_BY]); notes written before the origin
    /// was kept are taken so when they keep the confirmation's state ([#CONFIRMING]), which only that tool writes.
    static boolean madeByTheTool(final Map<String, Object> notes) {
        final Object madeBy = NullSafe.map(notes).get(MADE_BY);
        return madeBy == null
                ? NullSafe.map(notes).containsKey(CONFIRMING)
                : MADE_BY_TOOL.equals(madeBy);
    }

    /// The build's source notes doc, as [#recordCatalogue] writes it.
    ///
    /// @param build The build.
    /// @return The doc: its name always (`<feed> - Source notes` when the build has none yet), its UUID once it
    /// exists (else null).
    DocRef notesDoc(final String build) {
        final Map<String, WriteGuard.BuildDoc> contents = contents(build);
        final String name = notesName(contents, BuildDocFeed.of(plan, build));
        final WriteGuard.BuildDoc there = contents.get(DocumentationDoc.TYPE + "\n" + name);
        return there == null
                ? new DocRef(DocumentationDoc.TYPE, null, name)
                : there.docRef();
    }

    /// The one place a source notes doc's text is made with its catalogue (for `catalogue_event_types`, and for
    /// [CatalogueNotes#write], a hand edit read back): the JSON block's catalogue keys and the "Event types" table
    /// written together, so the table never goes stale; the field dictionary, documents and references as the notes
    /// hold them.
    ///
    /// @param source  The source's name.
    /// @param earlier The notes as they are ([SourceNotes#readNotes]), or empty for none.
    /// @param given   The catalogue's keys to write (`event_types`, `catch_all`, `scope`, [#CONFIRMING]); those not
    ///                given are kept as the notes have them.
    /// @return The doc's text.
    static String textWithCatalogue(final String source,
                                    final Map<String, Object> earlier,
                                    final Map<String, Object> given) {
        final List<Map<String, Object>> fields = merged(earlier.get("fields"), List.of(), FIELD_KEYS,
                FIELD_REQUIRED);
        final String summary = NullSafe.nonBlankStringElse(text(earlier.get("summary")),
                "The source's event types, as the agent proposed them and the user confirmed them.");
        final Map<String, Object> written = new LinkedHashMap<>(given);
        if (given.get(SourceNotes.EVENT_TYPES) instanceof List<?>) {
            // Where the group's confirmed event types place each field, kept for later groups to offer first.
            written.put(FieldPlacements.KEY, FieldPlacements.updated(earlier.get(FieldPlacements.KEY),
                    JsonValues.text(earlier.get(GroupCatalogues.VIEW_GROUP)), SourceNotes.catalogue(given)));
        }
        return notesText(source, summary, fields, JsonValues.strings(earlier.get("references")),
                JsonValues.strings(earlier.get("documents")), catalogueKept(earlier, written));
    }

    // The catalogue's keys of the earlier notes, with those given in their place; an empty value removes one.
    private static Map<String, Object> catalogueKept(final Map<String, Object> earlier,
                                                     final Map<String, Object> given) {
        final Map<String, Object> out = new LinkedHashMap<>();
        // The other groups' entries, and the group the build's is for.
        for (final String key : List.of(GroupCatalogues.CATALOGUES, GroupCatalogues.VIEW_GROUP,
                FieldPlacements.KEY, KeptManuals.DOCUMENT_PARTS, ManualSections.KEY)) {
            final Object value = given.containsKey(key)
                    ? given.get(key)
                    : earlier.get(key);
            if (value != null && !(value instanceof final List<?> list && list.isEmpty())) {
                out.put(key, value);
            }
        }
        for (final String key : CATALOGUE_KEYS) {
            final Object value = given.containsKey(key)
                    ? given.get(key)
                    : earlier.get(key);
            if (SourceNotes.EVENT_TYPES.equals(key) && value instanceof List<?>
                || (Catalogue.CHECKED_FEEDS.equals(key) || Catalogue.KEPT_UNKNOWN.equals(key))
                   && value instanceof final List<?> list && !list.isEmpty()
                || value instanceof final Map<?, ?> map && !map.isEmpty()
                || value instanceof final String text && !text.isBlank()) {
                out.put(key, value);
            }
        }
        return out;
    }

    private Map<String, WriteGuard.BuildDoc> contents(final String build) {
        final Map<String, WriteGuard.BuildDoc> contents = new LinkedHashMap<>();
        guard.folderContents(build).forEach(doc -> contents.putIfAbsent(doc.type() + "\n" + doc.name(), doc));
        return contents;
    }

    /// @param build The build.
    /// @return The build's source notes (the doc [#notesName] picks), or empty without any.
    Map<String, Object> notesOf(final String build) {
        final Map<String, WriteGuard.BuildDoc> contents = contents(build);
        return earlierNotes(contents, notesName(contents, BuildDocFeed.of(plan, build)), build);
    }

    /// The name of the build's source notes doc: `<feed> - Source notes` ([FeedDocNames]); else the notes doc the
    /// build has already (made before the build had a feed); else a new one's. A build keeps one notes doc. A kept
    /// reference document is never taken for it, whatever its title ends with.
    ///
    /// @param contents The build folder's docs, keyed by type and name.
    /// @param feed     The build's feed ([BuildDocFeed]; blank when it has none yet).
    /// @return The notes doc's name.
    static String notesName(final Map<String, WriteGuard.BuildDoc> contents, final String feed) {
        final String named = FeedDocNames.name(feed, FeedDocNames.SOURCE_NOTES);
        final List<String> existing = contents.values().stream()
                .filter(doc -> DocumentationDoc.TYPE.equals(doc.type())
                               && FeedDocNames.isNamed(doc.name(), FeedDocNames.SOURCE_NOTES))
                .map(WriteGuard.BuildDoc::name)
                .toList();
        if (existing.contains(named)) {
            return named;
        }
        return existing.stream()
                .findFirst()
                .orElse(named);
    }

    /// @param context The call's context.
    /// @param build   The build.
    /// @return The event-logging schema of the build's version (else the newest held), or null when unreadable.
    EventSchema schemaOrNull(final ToolCallContext context, final String build) {
        try {
            return eventVersions.eventSchema(context, build, eventVersions.chosenOrLatest(context, build));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No event-logging schema to check affected_as against: {}",
                    e.getMessage()), e);
            return null;
        }
    }

    // The build's Documentation doc of the name written with the text: the one already there, else a new one.
    private DocumentationDoc written(final ToolSession session,
                                     final Map<String, WriteGuard.BuildDoc> contents,
                                     final String build,
                                     final String name,
                                     final String text) {
        final WriteGuard.BuildDoc there = contents.get(DocumentationDoc.TYPE + "\n" + name);
        if (there != null) {
            guard.checkInBuild(session, there.docRef());
            return documentWrites.writeText(there.docRef(), text);
        }
        final DocumentationDoc made = guard.createFilled(DocumentationDoc.TYPE, name, build,
                ref -> documentWrites.writeText(ref, text), false, null);
        if (FeedDocNames.isNamed(name, FeedDocNames.SOURCE_NOTES)) {
            // Notes made after the translation was written: its XSLT links to them now.
            SourceNotesLinks.linkTranslations(guard, documentAccess, build);
        }
        return made;
    }

    // The build's notes as it reads them: its source type group's catalogue lifted to the top ([GroupCatalogues]);
    // a new doc's notes name the group, so the catalogue is written to its entry.
    private Map<String, Object> earlierNotes(final Map<String, WriteGuard.BuildDoc> contents,
                                             final String name,
                                             final String build) {
        final WriteGuard.BuildDoc there = contents.get(DocumentationDoc.TYPE + "\n" + name);
        final Map<String, Object> stored = there == null
                ? Map.of()
                : NullSafe.map(documentAccess.read(there.docRef(), DocumentationDoc.class)
                        .map(StaleSaves::seen)
                        .map(doc -> SourceNotes.readNotes(BuildRecords.bodyText(doc)))
                        .orElse(null));
        return BuildCatalogueGroup.view(guard, documentAccess, build, stored);
    }

    /// The text of a source notes document: a markdown field dictionary, the catalogue's "Event types" table (the
    /// catch-all's row last) and sources, then the notes as a block the tools read back.
    ///
    /// @param source     The log source the notes are of.
    /// @param summary    What the source is.
    /// @param fields     The field dictionary's rows.
    /// @param references Where the notes came from, e.g. vendor documentation.
    /// @param keptNames  The names of the source documents kept in the build.
    /// @param catalogue  The catalogue's keys ([SourceNotes#CATALOGUE_KEYS]) and the confirmation in progress; none
    ///                   before the source is catalogued.
    /// @return The document's text.
    static String notesText(final String source,
                            final String summary,
                            final List<Map<String, Object>> fields,
                            final List<String> references,
                            final List<String> keptNames,
                            final Map<String, Object> catalogue) {
        final List<String> lines = new ArrayList<>(List.of("# " + source + " source notes", "", summary.strip(), ""));
        if (!fields.isEmpty()) {
            lines.addAll(List.of("## Field dictionary", "", "| Field | Meaning | Type | Example | Event-logging path "
                                                            + "| Basis |",
                    "| --- | --- | --- | --- | --- | --- |"));
            fields.forEach(field -> lines.add("| " + text(field.get("field")) + " | " + text(field.get("meaning"))
                                              + " | " + text(field.get("type")) + " | " + text(field.get("example"))
                                              + " | " + text(field.get("event_logging_path")) + " | "
                                              + basisText(field) + " |"));
            lines.add("");
        }
        lines.addAll(FieldPlacements.table(catalogue));
        // Each group's catalogue (a feed's one catalogue names none), as the doc keeps them.
        final Map<String, Object> stored = GroupCatalogues.stored(catalogue);
        for (final Map<String, Object> entry : GroupCatalogues.entries(stored)) {
            final Catalogue read = SourceNotes.catalogue(entry);
            if (read != null) {
                final Map<String, Object> confirming = NullSafe.map(JsonValues.map(entry.get(CONFIRMING)));
                lines.addAll(CatalogueTables.notesTable(read, NullSafe.map(JsonValues.map(confirming.get(RECORDS))),
                        JsonValues.text(entry.get(GroupCatalogues.GROUP))));
            }
        }
        if (!references.isEmpty() || !keptNames.isEmpty()) {
            lines.addAll(List.of("## Sources", ""));
            references.forEach(reference -> lines.add("- " + reference));
            keptNames.forEach(name -> lines.add("- `" + name + "` (kept in Stroom)"));
        }
        final Map<String, Object> block = new LinkedHashMap<>();
        block.put("source", source);
        if (!summary.isBlank()) {
            block.put("summary", summary.strip());
        }
        block.putAll(stored);
        block.put("fields", fields);
        block.put("documents", keptNames);
        if (!references.isEmpty()) {
            block.put("references", references);
        }
        lines.add("");
        lines.add(SourceNotes.block(block));
        return String.join("\n", lines) + "\n";
    }

    // Earlier notes, less those given again, then the ones given now.
    private static List<Map<String, Object>> merged(final Object earlier,
                                                    final List<Map<String, Object>> given,
                                                    final List<String> keys,
                                                    final List<String> required) {
        final String key = required.getFirst();
        return merged(earlier, given, keys, required, note -> text(note.get(key)));
    }

    // The earlier notes, those the same as one given (by identity) replaced by it.
    private static List<Map<String, Object>> merged(final Object earlier,
                                                    final List<Map<String, Object>> given,
                                                    final List<String> keys,
                                                    final List<String> required,
                                                    final Function<Map<String, Object>, String> identity) {
        final Set<String> again = new LinkedHashSet<>();
        given.forEach(note -> again.add(identity.apply(note)));
        final List<Map<String, Object>> out = new ArrayList<>();
        if (earlier instanceof final List<?> list) {
            for (final Object item : list) {
                if (item instanceof final Map<?, ?> note) {
                    final Map<String, Object> normalised = normalised(note, keys, required);
                    if (!again.contains(identity.apply(normalised))) {
                        out.add(normalised);
                    }
                }
            }
        }
        out.addAll(given);
        return out;
    }

    // The notes given for an argument: each a JSON object, with its required keys.
    private static List<Map<String, Object>> notes(final ToolCall call,
                                                   final String name,
                                                   final List<String> keys,
                                                   final List<String> needed) {
        final List<Map<String, Object>> notes = new ArrayList<>();
        final List<Map<?, ?>> given = objects(call, name);
        for (int i = 0; i < given.size(); i++) {
            for (final String key : needed) {
                if (given.get(i).get(key) == null) {
                    throw new ToolRefusal(name + "[" + i + "]." + key + " is required");
                }
            }
            final Object column = given.get(i).get(SourceNotes.COLUMN);
            if (column != null && SourceNotes.column(column) == null) {
                throw new ToolRefusal(name + "[" + i + "].column is the field's column, a whole number from 1, not '"
                                      + text(column) + "'");
            }
            final Map<String, Object> note = normalised(given.get(i), keys, needed);
            basisChecked(note, name + "[" + i + "]");
            notes.add(note);
        }
        return notes;
    }

    // A note's basis and confidence: documentation unless said, a confidence only (and always) for the agent's own
    // knowledge.
    private static void basisChecked(final Map<String, Object> note, final String where) {
        final String basis = text(note.getOrDefault("basis", DOCUMENTATION));
        if (!List.of(DOCUMENTATION, AGENT_KNOWLEDGE, USER_CONFIRMED).contains(basis)) {
            throw new ToolRefusal(where + ".basis is 'documentation' or 'agent_knowledge', not '" + basis + "'");
        }
        final String confidence = text(note.get("confidence"));
        if (AGENT_KNOWLEDGE.equals(basis) && !CONFIDENCES.contains(confidence)) {
            throw new ToolRefusal(where + ": a note from your own knowledge needs confidence 'high', 'medium' or "
                                  + "'low'");
        }
        if (DOCUMENTATION.equals(basis)) {
            note.remove("basis");
            note.remove("confidence");
        }
        if (USER_CONFIRMED.equals(basis)) {
            note.remove("confidence");
        }
    }

    /// @param notes Field or event notes.
    /// @param key   The key naming each (field or event).
    /// @return The names of those from the agent's own knowledge at low confidence, for the user to review first.
    static List<String> toReview(final List<Map<String, Object>> notes, final String key) {
        return notes.stream()
                .filter(note -> AGENT_KNOWLEDGE.equals(note.get("basis")) && "low".equals(note.get("confidence")))
                .map(note -> text(note.get(key)))
                .toList();
    }

    // How a note's basis reads in the notes document.
    private static String basisText(final Map<String, Object> note) {
        if (USER_CONFIRMED.equals(note.get("basis"))) {
            return "agent's proposal, confirmed by the user";
        }
        return AGENT_KNOWLEDGE.equals(note.get("basis"))
                ? "agent knowledge (" + text(note.get("confidence")) + ")"
                : DOCUMENTATION;
    }

    private static List<Map<String, Object>> documents(final ToolCall call) {
        final List<Map<String, Object>> documents = new ArrayList<>();
        final List<Map<?, ?>> given = objects(call, DOCUMENTS_ARG);
        for (int i = 0; i < given.size(); i++) {
            final Map<?, ?> document = given.get(i);
            if (NullSafe.isEmptyString(text(document.get("title")))) {
                throw new ToolRefusal(DOCUMENTS_ARG + "[" + i + "].title is required");
            }
            final String where = DOCUMENTS_ARG + "[" + i + "]";
            final long ways = Stream.of("text", "uuid", PATH)
                    .filter(key -> !text(document.get(key)).isBlank())
                    .count();
            if (ways != 1) {
                throw new ToolRefusal(where + ": give one of the document's path (a file in this session's "
                                      + "workspace, e.g. an attachment), its text, or the uuid of the Documentation "
                                      + "doc holding it");
            }
            final Integer part = whole(document.get(PART), where + "." + PART);
            final Integer parts = whole(document.get(PARTS), where + "." + PARTS);
            if ((part == null) != (parts == null)) {
                throw new ToolRefusal(where + ": give part and parts together: this text's part, from 1, and how "
                                      + "many parts there are");
            }
            if (parts != null && text(document.get("text")).isBlank()) {
                throw new ToolRefusal(where + ": part and parts go with text, the part's own text");
            }
            if (parts != null && (part < 1 || part > parts)) {
                throw new ToolRefusal(where + ".part is from 1 to parts (" + parts + "), not " + part);
            }
            final Map<String, Object> kept = new LinkedHashMap<>();
            for (final String key : List.of("title", "text", "uuid", "source", PATH)) {
                kept.put(key, text(document.get(key)));
            }
            if (parts != null) {
                kept.put(PART, part);
                kept.put(PARTS, parts);
            }
            documents.add(kept);
        }
        return documents;
    }

    // A whole number given as a number or its digits; null when not given.
    private static Integer whole(final Object value, final String where) {
        if (value == null || value instanceof final String text && text.isBlank()) {
            return null;
        }
        if (value instanceof final Number number && number.doubleValue() == number.intValue()) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value).strip());
        } catch (final NumberFormatException e) {
            throw new ToolRefusal(where + " is a whole number, not '" + value + "'");
        }
    }

    // An argument's JSON objects: a list of them, or one alone, or either as JSON text.
    static List<Map<?, ?>> objects(final ToolCall call, final String name) {
        Object value = argsMap(call).get(name);
        if (value instanceof final String text && !text.isBlank()) {
            try {
                value = ToolJson.loads(text.strip());
            } catch (final RuntimeException e) {
                throw new ToolRefusal(name + " must be a list of objects, not text");
            }
        }
        final List<Map<?, ?>> objects = new ArrayList<>();
        if (value instanceof final Map<?, ?> one) {
            objects.add(one);
        } else if (value instanceof final List<?> list) {
            for (int i = 0; i < list.size(); i++) {
                if (!(list.get(i) instanceof final Map<?, ?> item)) {
                    throw new ToolRefusal(name + "[" + i + "] must be an object");
                }
                objects.add(item);
            }
        }
        return objects;
    }

    // A note with only the keys it may have, in their order, each left out at its default; the required keys have no
    // default.
    private static Map<String, Object> normalised(final Map<?, ?> note,
                                                  final List<String> keys,
                                                  final List<String> required) {
        final Map<String, Object> out = new LinkedHashMap<>();
        for (final String key : keys) {
            final Object value = note.get(key);
            if ("values".equals(key)) {
                if (value instanceof final Map<?, ?> codes && !codes.isEmpty()) {
                    final Map<String, Object> strings = new LinkedHashMap<>();
                    codes.forEach((code, meaning) -> strings.put(String.valueOf(code), text(meaning)));
                    out.put(key, strings);
                }
            } else if (SourceNotes.NAMES.equals(key)) {
                if (value instanceof final List<?> names && !names.isEmpty()) {
                    out.put(key, names.stream().map(RecordSourceNotesTool::text).toList());
                }
            } else if (SourceNotes.COLUMN.equals(key)) {
                final Integer column = SourceNotes.column(value);
                if (column != null) {
                    out.put(key, column);
                }
            } else if ("success".equals(key)) {
                if (value instanceof final Boolean bool) {
                    out.put(key, bool);
                } else if (value instanceof final String text && !text.isBlank()) {
                    out.put(key, Boolean.parseBoolean(text.strip()));
                }
            } else if (value != null && (!text(value).isEmpty() || required.contains(key))) {
                out.put(key, text(value));
            }
        }
        return out;
    }

    private static String text(final Object value) {
        return value == null
                ? ""
                : String.valueOf(value);
    }

    private static String cut(final String name) {
        return name.length() <= MAX_NAME
                ? name
                : name.substring(0, MAX_NAME);
    }

    private static ArraySchema list(final String description, final ToolSchema items) {
        return ArraySchema.builder().description(description).items(items).build();
    }

    private static ObjectSchema.Builder withBasis(final ObjectSchema.Builder builder) {
        return builder
                .addStringProperty("basis", "Where the note comes from: 'documentation' (the user's; the default) "
                                            + "or 'agent_knowledge' (what you know of the source, said as such).")
                .addStringProperty("confidence", "With basis agent_knowledge: 'high', 'medium' or 'low', how sure "
                                                 + "you are; low ones are put to the user first.");
    }

    private static ObjectSchema fieldNote() {
        return withBasis(ObjectSchema.builder())
                .addStringProperty("field", "The field's name as the sample has it (a column, key or element).")
                .addStringProperty("meaning", "What the field holds.")
                .addStringProperty("type", "Its type.")
                .addStringProperty("example", "An example value.")
                .addStringProperty("event_logging_path", "The event-logging element it belongs in, e.g. "
                                                         + "EventSource/User/Id; the draft maps the field there.")
                .addProperty("values", ObjectSchema.builder()
                        .description("The field's codes and what each means, from the documentation, e.g. {'0x0': "
                                     + "'success'}.")
                        .build())
                .addIntegerProperty(SourceNotes.COLUMN, "Where the columns are read by position (a Data Splitter "
                                                        + "with positional: true): the field's column, from 1; the "
                                                        + "draft names that column by the field.")
                .required("field", "meaning")
                .build();
    }

    private static ObjectSchema referenceDocument() {
        return ObjectSchema.builder()
                .addStringProperty("title", "The document's title, e.g. 'Acme door controller event reference "
                                            + "v3'.")
                .addStringProperty("text", "Its text, verbatim, as Markdown or plain text, as the user gave it. "
                                           + "Too long for one call: numbered parts (part, parts), a call each, "
                                           + "each sent once; Stroom keeps them.")
                .addStringProperty(PATH, "Instead of text: a workspace file (an attachment, e.g. "
                                         + "'/attachments/12.md'), read by Stroom, never sent by you.")
                .addIntegerProperty(PART, "Its part number, from 1.")
                .addIntegerProperty(PARTS, "Its number of parts.")
                .addStringProperty("uuid", "Instead of text: a Documentation doc already in Stroom holding it (one "
                                           + "the user made in the Stroom UI, say).")
                .addStringProperty("source", "Where it came from: a URL or file name.")
                .required("title")
                .build();
    }

    private String required(final ToolCall call, final String name) {
        final String value = stringArg(call, name);
        if (value == null) {
            throw new ToolRefusal("Give " + name);
        }
        return value;
    }

    /// A parsed-documentation cache as read.
    ///
    /// @param json   Its JSON block.
    /// @param copyOf The UUID of the doc beside the feed it was read from, or null for the build's own.
    record Parsed(Map<String, Object> json, String copyOf) {

    }

    /// What a call kept of the user's documents.
    ///
    /// @param docs    Each doc kept or named, as the result lists it.
    /// @param parts   The manuals sent in parts, as the notes block keeps them ([KeptManuals#DOCUMENT_PARTS]).
    /// @param manuals How each manual held whole is read ([KeptManuals#reading]).
    /// @param bySection The manuals read by section, by name.
    private record KeptDocs(List<Map<String, Object>> docs,
                            Map<String, Object> parts,
                            List<Map<String, Object>> manuals,
                            Map<String, ManualSections.Kept> bySection) {

    }
}
