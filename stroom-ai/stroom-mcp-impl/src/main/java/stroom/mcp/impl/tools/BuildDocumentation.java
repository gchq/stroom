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

import stroom.ai.impl.ToolOutputs;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.fielddoc.Descriptions;
import stroom.ai.impl.tools.fielddoc.FieldDocs;
import stroom.ai.impl.tools.instructions.AgentInstructions;
import stroom.ai.impl.tools.instructions.InstructionRules.FieldMappingLayout;
import stroom.ai.impl.tools.processing.AcceptedErrors;
import stroom.ai.impl.tools.processing.ErrorTriage;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.streams.StreamSummaries;
import stroom.data.shared.StreamTypeNames;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaFields;
import stroom.meta.shared.MetaRow;
import stroom.pipeline.shared.PipelineDoc;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;
import stroom.util.shared.ResultPage;

import jakarta.inject.Inject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/// What write_documentation reads and writes besides the Field mapping section: where a pipeline's documentation is,
/// the streams it is generated from, the user's errors accepted as benign, and the version control of the doc. Read and
/// written as the user.
class BuildDocumentation {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(BuildDocumentation.class);

    /// What a working copy of a Documentation doc takes from the doc it copies.
    static final List<String> DOC_FIELDS = List.of("data", "documentation");

    private final WriteGuard guard;
    private final BuildFacts facts;
    private final BuildRecords buildRecords;
    private final DocumentAccess documentAccess;
    private final DocumentPlaces places;
    private final DocumentWrites writes;
    private final StreamReader streamReader;
    private final StreamSummaries streamSummaries;
    private final AgentInstructions agentInstructions;
    private final TranslationBuilds translationBuilds;
    private final XsltHistory history;

    /// @param guard             Finds a document's build and working copy, and makes the doc in the build.
    /// @param facts             Lists a build's documents.
    /// @param buildRecords      Gives the streams a pipeline last stepped clean on.
    /// @param documentAccess    Reads pipelines, checking View.
    /// @param places            Finds the documentation beside a promoted pipeline.
    /// @param writes            Reads and writes Documentation docs.
    /// @param streamReader      Reads streams' meta.
    /// @param streamSummaries   Triages the errors processing the streams gave.
    /// @param agentInstructions Reads the AGENTS docs' Documentation layout.
    /// @param translationBuilds Reads the source notes kept in the build.
    /// @param history           Says who made a change, and when.
    @Inject
    BuildDocumentation(final WriteGuard guard,
                       final BuildFacts facts,
                       final BuildRecords buildRecords,
                       final DocumentAccess documentAccess,
                       final DocumentPlaces places,
                       final DocumentWrites writes,
                       final StreamReader streamReader,
                       final StreamSummaries streamSummaries,
                       final AgentInstructions agentInstructions,
                       final TranslationBuilds translationBuilds,
                       final XsltHistory history) {
        this.guard = guard;
        this.facts = facts;
        this.buildRecords = buildRecords;
        this.documentAccess = documentAccess;
        this.places = places;
        this.writes = writes;
        this.streamReader = streamReader;
        this.streamSummaries = streamSummaries;
        this.agentInstructions = agentInstructions;
        this.translationBuilds = translationBuilds;
        this.history = history;
    }

    /// @param build A build.
    /// @return Its documents, as the plan lists them.
    List<Map<String, Object>> buildDocs(final String build) {
        return facts.buildDocs(build);
    }

    /// Where a pipeline's documentation is.
    ///
    /// @param build    The build.
    /// @param pipeline The pipeline.
    /// @return Its name, the production pipeline a working copy is of, the build's docs, the doc of that name in
    /// the build, and one beside the pipeline outside it, changed through a working copy.
    /// @throws ToolRefusal if the production pipeline of a working copy can't be read.
    Placed documentationOf(final String build, final PipelineDoc pipeline) {
        final DocRef ref = new DocRef(PipelineDoc.TYPE, pipeline.getUuid(), pipeline.getName());
        String name = pipeline.getName();
        DocRef beside = null;
        final String copyOf = guard.copyOf(ref).orElse(null);
        if (copyOf != null) {
            // An in-place change (a working copy): the documentation is the production pipeline's, under its name,
            // and its existing doc beside it is changed through a working copy that promotion writes back after a
            // backup.
            final PipelineDoc original = documentAccess.read(new DocRef(PipelineDoc.TYPE, copyOf), PipelineDoc.class)
                    .orElseThrow(() -> new ToolRefusal("Pipeline " + copyOf + " can't be read: it doesn't exist, or "
                                                       + "you don't have permission to view it"));
            name = original.getName();
            beside = places.documentationBeside(new DocRef(PipelineDoc.TYPE, copyOf, name), name).orElse(null);
        }
        final List<Map<String, Object>> inBuild = buildDocs(build);
        if (copyOf == null && !inBuild(inBuild, pipeline.getUuid())) {
            // A pipeline outside the build, promoted already: its documentation beside it is changed the same way,
            // through a working copy in the build that promotion writes back (otherwise, documented after promotion, a
            // second doc of its name is made in a new workspace folder and the promoted one left as it was).
            beside = places.documentationBeside(ref, pipeline.getName()).orElse(null);
        }
        return new Placed(name, copyOf, inBuild, named(inBuild, DocumentationDoc.TYPE, name), beside);
    }

    /// Why a build's events pipeline isn't documented yet: it stepped clean before, but its current code (its latest
    /// saved XSLT) hasn't, so the documentation would describe code that may still change (otherwise, written after one
    /// clean step, then the XSLT rebuilt and stepped again, nothing marks the doc out of date). A pipeline never
    /// stepped clean is left to the build's other checks: documenting it is how the user accepts errors its steps
    /// leave, and a copy compared rather than stepped is documented before its first step.
    ///
    /// @param pipelineUuid A pipeline.
    /// @return The refusal; empty for a pipeline outside a build, one whose current code stepped clean, or one never
    /// stepped clean.
    Optional<String> notSteppedClean(final String pipelineUuid) {
        final DocRef ref = new DocRef(PipelineDoc.TYPE, pipelineUuid);
        final Optional<String> build = guard.buildOf(ref);
        if (build.isEmpty()
            || JsonValues.strings(buildRecords.entry(build.get(), pipelineUuid).get(BuildRecords.STEPPED)).isEmpty()) {
            return Optional.empty();
        }
        final BuildRecords.Passed passed = buildRecords.steppedCleanCheck(ref);
        if (passed.passed()) {
            return Optional.empty();
        }
        return Optional.of("Not written: the pipeline's XSLT was saved after its last clean step, so its current "
                           + "code hasn't stepped clean. step_sample pipeline_uuid='" + pipelineUuid + "' over the "
                           + "sample streams first, then write the documentation: it describes the XSLT as it runs."
                           + passed.said());
    }

    /// The streams the build's record says the pipeline last stepped clean on.
    ///
    /// @param pipelineUuid A pipeline.
    /// @return The streams; none outside a build or before.
    List<Long> steppedStreams(final String pipelineUuid) {
        try {
            final Optional<String> build = guard.buildOf(new DocRef(PipelineDoc.TYPE, pipelineUuid));
            if (build.isEmpty()) {
                return List.of();
            }
            final List<Long> ids = new ArrayList<>();
            if (buildRecords.entry(build.get(), pipelineUuid).get("stepped_streams") instanceof final List<?> list) {
                list.forEach(id -> ids.add(((Number) id).longValue()));
            }
            return ids;
        } catch (final RuntimeException e) {
            // A default: without it, the call says to give stream_ids.
            LOGGER.debug(() -> LogUtil.message("No stepped streams recorded for {}: {}", pipelineUuid, e.getMessage()));
            return List.of();
        }
    }

    /// An Events stream this pipeline made, in place of the raw stream it was made from.
    ///
    /// @param streamIds    The streams given.
    /// @param pipelineUuid The events pipeline.
    /// @return The streams, and a note for each replaced.
    Parents rawParents(final List<Long> streamIds, final String pipelineUuid) {
        final Set<Long> out = new LinkedHashSet<>();
        final List<String> notes = new ArrayList<>();
        for (final long streamId : streamIds) {
            Meta meta;
            try {
                meta = streamReader.meta(streamId);
            } catch (final RuntimeException e) {
                meta = null;
            }
            final Long parent = meta == null
                    ? null
                    : meta.getParentMetaId();
            if (parent != null && StreamTypeNames.EVENTS.equals(meta.getTypeName())
                && pipelineUuid.equals(meta.getPipelineUuid())) {
                out.add(parent);
                notes.add("stream " + streamId + " is this pipeline's Events output: documented from raw stream "
                          + parent + ", which it was made from");
            } else {
                out.add(streamId);
            }
        }
        return new Parents(List.copyOf(out), notes);
    }

    /// The field dictionary of the vendor documentation kept in the build (record_source_notes).
    ///
    /// @param build The build.
    /// @return Its fields; none when there are none.
    @SuppressWarnings("unchecked")
    List<Map<String, Object>> vendorNotes(final String build) {
        try {
            return NullSafe.list((List<Map<String, Object>>) translationBuilds.notesInBuild(build).get("fields"));
        } catch (final RuntimeException e) {
            // Descriptions are then the agent's and the schemas'.
            return List.of();
        }
    }

    /// @param build The build.
    /// @return The source notes kept in it, read as one.
    Map<String, Object> notesInBuild(final String build) {
        return translationBuilds.notesInBuild(build);
    }

    /// The Field mapping layout the user asked for, else the applicable AGENTS doc's, else by event type.
    ///
    /// @param session The session, for the AGENTS docs' audit.
    /// @param ref     The pipeline or index documented.
    /// @param asked   The layout asked for, or null.
    /// @return The layout, and what to tell the agent of it.
    Layout layout(final ToolSession session, final DocRef ref, final String asked) {
        if (asked != null) {
            return new Layout(asked, List.of());
        }
        // The layout the user chose for a build of several feeds whose folders' AGENTS docs differ on it
        // (compare_feeds), else the AGENTS docs where the document is.
        final Optional<FieldMappingLayout> chosen = chosenLayout(ref);
        if (chosen.isPresent()) {
            return new Layout(chosen.get().layout(), List.of("Field mapping laid out "
                                                            + chosen.get().layout().replace('_', ' ') + ", as the "
                                                            + "user chose for the build's feeds (the AGENTS docs of "
                                                            + "their folders differ; this one is in "
                                                            + chosen.get().from() + ")"));
        }
        final Optional<FieldMappingLayout> ruled = agentInstructions.layoutRuled(session, ref);
        if (ruled.isEmpty()) {
            return new Layout(FieldDocs.BY_EVENT_TYPE, List.of());
        }
        return new Layout(ruled.get().layout(), List.of("Field mapping laid out "
                                                        + ruled.get().layout().replace('_', ' ') + ", as the AGENTS "
                                                        + "doc in " + NullSafe.nonBlankStringElse(ruled.get().from(),
                "(root)") + " says"));
    }

    // The layout chosen for the build the document is in, where its feeds' AGENTS docs conflict; empty otherwise.
    private Optional<FieldMappingLayout> chosenLayout(final DocRef ref) {
        try {
            return guard.buildOf(ref).flatMap(build -> AgentsConflicts.layoutChosen(buildRecords.agentsChoices(
                    build)));
        } catch (final RuntimeException e) {
            return Optional.empty();
        }
    }

    /// @param previous The doc the documentation was written in before, or null.
    /// @return The field descriptions kept with it.
    Map<String, String> keptDescriptions(final DocRef previous) {
        return previous == null
                ? Map.of()
                : FieldDocs.readDescriptions(writes.text(previous));
    }

    /// @param previous The doc the documentation was written in before, or null.
    /// @return Where each kept description's field came from when it was described; none for a doc written before
    /// they were kept.
    Map<String, List<String>> keptDescriptionSources(final DocRef previous) {
        return previous == null
                ? Map.of()
                : FieldDocs.readDescriptionSources(writes.text(previous));
    }

    /// The JSON parser's Warning that it cut a long value, as an error accepted for the build's pipelines, where the
    /// user chose to cut long values ([LongValues]): kept with the documentation's accepted errors, it holds after
    /// promotion too.
    ///
    /// @param build The build.
    /// @return The entry; empty when the user chose no such thing.
    Optional<AcceptedErrors.Entry> longValuesAccepted(final String build) {
        return LongValues.accepted(buildRecords, build);
    }

    /// The warnings and errors the user accepted as expected while the build processed (wait_for_processing
    /// accept_warnings): kept with the documentation's accepted errors, they hold after promotion too.
    ///
    /// @param build The build.
    /// @return The entries; none when none were accepted or the record can't be read.
    List<AcceptedErrors.Entry> warningsAccepted(final String build) {
        try {
            return buildRecords.acceptedWarnings(build);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't read build {}'s accepted warnings: {}", build,
                    e.getMessage()));
            return List.of();
        }
    }

    /// @param build The build.
    /// @return What the documentation is to say of the build's long values, by the user's choice; empty when none
    /// is recorded.
    Optional<String> longValuesSaid(final String build) {
        return LongValues.documented(buildRecords, build);
    }

    /// @param build A build, or null.
    /// @return The line written in the documentation's Open items for the build's long values cut or left out; empty
    ///         where none are.
    Optional<String> longValuesOpenItem(final String build) {
        return LongValues.openItem(buildRecords, build);
    }

    /// The error groups processing the streams gave, from the Error streams this pipeline wrote for them.
    ///
    /// @param pipelineUuid The pipeline.
    /// @param streamIds    Its sample streams.
    /// @return The groups; null when no streams were given.
    @SuppressWarnings("unchecked")
    List<Map<String, Object>> errorGroups(final String pipelineUuid, final List<Long> streamIds) {
        if (streamIds.isEmpty()) {
            return null;
        }
        final List<Map<String, Object>> groups = new ArrayList<>();
        for (final long streamId : streamIds) {
            final ExpressionOperator expression = ExpressionOperator.builder().op(Op.AND)
                    .addIdTerm(MetaFields.PARENT_ID, Condition.EQUALS, streamId)
                    .addTextTerm(MetaFields.TYPE, Condition.EQUALS, StreamTypeNames.ERROR)
                    .build();
            final List<MetaRow> children = NullSafe.list(NullSafe.get(streamReader.find(expression, 20, true),
                    ResultPage::getValues));
            for (final MetaRow child : children) {
                final Meta meta = child.getMeta();
                if (meta != null && pipelineUuid.equals(NullSafe.nonBlankStringElse(meta.getPipelineUuid(),
                        pipelineUuid))) {
                    groups.addAll(NullSafe.list((List<Map<String, Object>>) streamSummaries.summariseErrors(
                            meta.getId()).get("groups")));
                }
            }
        }
        return acrossStreams(groups);
    }

    /// Error groups of several streams as one: those of the same class, element, severity and message pattern (numbers
    /// and quoted values aside, as triage groups them) merged, their counts added, the first one's example kept (rather
    /// than each kind of error once per stream, with a different example). Ordered by class (blocking first), then
    /// count.
    ///
    /// @param groups The groups, stream by stream.
    /// @return The merged groups.
    static List<Map<String, Object>> acrossStreams(final List<Map<String, Object>> groups) {
        final Map<List<String>, Map<String, Object>> merged = new LinkedHashMap<>();
        for (final Map<String, Object> group : groups) {
            final List<String> key = List.of(String.valueOf(group.get("class")), String.valueOf(group.get("element")),
                    String.valueOf(group.get("severity")), ErrorTriage.normalise(firstMessage(group.get("examples"))));
            final Map<String, Object> into = merged.get(key);
            if (into == null) {
                merged.put(key, new LinkedHashMap<>(group));
                continue;
            }
            into.put("count", count(into.get("count")) + count(group.get("count")));
            if (into.get("records_affected") != null || group.get("records_affected") != null) {
                into.put("records_affected", count(into.get("records_affected"))
                                             + count(group.get("records_affected")));
            }
            if (!Boolean.TRUE.equals(into.get("accepted")) && Boolean.TRUE.equals(group.get("accepted"))) {
                into.put("accepted", true);
                into.put("reason", group.get("reason"));
            }
        }
        final List<Map<String, Object>> out = new ArrayList<>(merged.values());
        out.sort(Comparator.<Map<String, Object>>comparingInt(g -> classOrder(g.get("class")))
                .thenComparing(g -> -count(g.get("count"))));
        return out;
    }

    private static int classOrder(final Object errorClass) {
        final int index = ErrorTriage.CLASSES.indexOf(String.valueOf(errorClass));
        return index < 0
                ? ErrorTriage.CLASSES.size()
                : index;
    }

    private static int count(final Object value) {
        return value instanceof final Number number
                ? number.intValue()
                : 0;
    }

    /// The Errors section: what processing the sample gave, and the errors the user accepted as benign.
    ///
    /// @param groups   The error groups, or null when no streams were given.
    /// @param accepted The errors accepted.
    /// @return The section's text.
    static String errorsSection(final List<Map<String, Object>> groups, final List<AcceptedErrors.Entry> accepted) {
        final List<String> lines = new ArrayList<>();
        if (groups == null) {
            lines.add("Not measured: no processed streams were given.");
        } else if (groups.isEmpty()) {
            lines.add("Processing the sample streams produced no errors.");
        } else {
            lines.addAll(List.of("Errors processing the sample streams produced, by kind:", "",
                    "| Class | Element | Severity | Count | Example | Note |",
                    "| --- | --- | --- | --- | --- | --- |"));
            for (final Map<String, Object> g : groups) {
                final String example = first(firstMessage(g.get("examples")), 160).replace("|", "\\|")
                        .replace("\n", " ");
                lines.add("| " + g.get("class") + " | `" + g.get("element") + "` | " + g.get("severity") + " | "
                          + g.get("count") + " | " + example + " | " + (Boolean.TRUE.equals(g.get("accepted"))
                        ? NullSafe.string(Objects.toString(g.get("reason"), ""))
                        : "") + " |");
            }
        }
        if (!accepted.isEmpty()) {
            lines.addAll(List.of("", "Accepted as benign by the user, so not raised again:", ""));
            for (final AcceptedErrors.Entry e : accepted) {
                lines.add("- `" + NullSafe.nonBlankStringElse(e.element(), "any element") + "`: "
                          + first(NullSafe.string(e.example()), 160) + " (" + e.accepted() + "): " + e.reason());
            }
            lines.addAll(List.of("", AcceptedErrors.block(accepted)));
        }
        return String.join("\n", lines) + "\n";
    }

    // How far the descriptions have come, as progress with the not-done signal: otherwise "NOT WRITTEN. Nothing is
    // written yet" is read as the descriptions refused, though they were kept, or the documentation called done with
    // nothing written.
    private static String progress(final int kept, final int toGo, final int inRound) {
        final String these = toGo > inRound
                ? (kept == 0
                        ? "the first "
                        : "the next ") + inRound + " below; the rest follow a round at a time"
                : "below";
        return (kept == 0
                ? toGo + (toGo == 1
                        ? " description"
                        : " descriptions") + " to give, "
                : "Kept " + kept + " of " + (kept + toGo) + " descriptions; " + toGo + " to go, ")
               + these + ". The documentation is saved once the last is given: it isn't done until then.";
    }

    /// `needs_descriptions`: the round asking the agent what each field means (the schema's generic words, or 'the x
    /// value recorded in a Data element of Send', add nothing a reader can't see for themselves).
    ///
    /// @param described The descriptions, with those wanted.
    /// @param unmatched The keys this call gave that described no field.
    /// @return The round: what to do first (it may be cut short), then the fields (up to [#DESCRIPTIONS_ROUND], and
    /// no more than come to [#DESCRIPTIONS_ROUND_CHARS] as Stroom AI's chat lists them, but always one), each with its
    /// sample values, what the schemas say cut short (e.g. 28,000 characters for 75 fields, moved to a file, its
    /// instructions cut mid-sentence where the agent read them), and where it comes from cut to its first lines past
    /// [#FROM_MOST].
    static Map<String, Object> needsDescriptions(final Descriptions described, final List<String> unmatched) {
        final List<Map<String, Object>> fields = new ArrayList<>();
        final int wanted = described.wanted().size();
        // A round at a time (otherwise, with 75 fields asked for at once, the agent tries again and again to send every
        // description, with the markdown, in one call, which its context can't hold), and no more than fit the room
        // Stroom AI's chat gives a round's fields in full (otherwise 25 fields of 7,000 to 8,000 characters are cut at
        // 4,000, and the rest read back from the saved result 30 times).
        int chars = 0;
        for (final Map<String, Object> field : described.wanted().values()) {
            if (fields.size() >= DESCRIPTIONS_ROUND) {
                break;
            }
            final Map<String, Object> compact = new LinkedHashMap<>(field);
            if (compact.get("schemas_say") instanceof final Map<?, ?> says) {
                final Map<String, Object> cut = new LinkedHashMap<>();
                says.forEach((schema, said) -> cut.put(String.valueOf(schema), ToolText.head(String.valueOf(said),
                        SAID_MOST)));
                compact.put("schemas_say", cut);
            }
            if (compact.get(FROM) instanceof final String from && from.length() > FROM_MOST) {
                compact.put(FROM, fromHead(from));
            }
            chars += listedLength(compact);
            if (!fields.isEmpty() && chars > DESCRIPTIONS_ROUND_CHARS) {
                break;
            }
            fields.add(compact);
        }
        final boolean shared = fields.stream().anyMatch(field -> JsonValues.truthy(field.get("under")));
        final Map<String, Object> round = new LinkedHashMap<>();
        round.put("status", "needs_descriptions");
        round.put("written", false);
        round.put("hint", progress(described.matched().size(), wanted, fields.size())
                          + " Call write_documentation again with field_descriptions={field: description} for "
                          + "the " + fields.size() + " field(s) below, keyed as listed, and nothing else (no "
                          + "markdown): the markdown and the descriptions already given are kept, so give only the "
                          + "new ones. Describe each in one "
                          + "short sentence for this source, for someone searching the data, from its name, from, "
                          + "values and the user's source notes; build on schemas_say (the vendor's first) without "
                          + "only repeating it; where the values don't make it clear, say so rather than guess: "
                          + "give no code a meaning (15 = Exchange) the values or source notes don't show, and say "
                          + "whose an Id is only where its name or the source notes do. Name no element or event "
                          + "type its from doesn't read. Write British English (organisation, not organization), "
                          + "field names as they are."
                          + (shared
                ? " A field with under is one description for every element it lists."
                : "")
                          + (fields.stream().anyMatch(field -> field.containsKey("was"))
                ? " was is what an earlier description said, when the field came from elsewhere: describe it as it "
                  + "is now."
                : ""));
        if (!unmatched.isEmpty()) {
            round.put("unmatched", unmatched);
            round.put("unmatched_note", "These keys describe no field, so they were not used: key each as the "
                                        + "fields list names it.");
        }
        round.put("fields", fields);
        return round;
    }

    // The most fields asked to be described in one round.
    static final int DESCRIPTIONS_ROUND = 25;
    // The most characters a round's fields come to, as Stroom AI's chat lists them in full in a large result's stub
    // (a round has one field however long it is).
    static final int DESCRIPTIONS_ROUND_CHARS = ToolOutputs.MAX_FIELDS_TO_DESCRIBE_CHARS;
    // What a listed field's line holds besides its JSON: "- " and the line's end.
    private static final int LISTED_LINE_CHARS = 3;
    // Where a field's value comes from, and the most of it shown with a field asked for: a value set by each rule lists
    // every rule (e.g. with 300 event types, a TypeId's and a Description's 300 lines each, some 23,000 characters,
    // each a round of its own once rounds were sized to fit the chat).
    private static final String FROM = "from";
    static final int FROM_MOST = 1_000;
    // The most of each schema's words shown with a field asked for.
    private static final int SAID_MOST = 160;

    // A long from's first lines within FROM_MOST (its start, where its first line is longer), saying how many more.
    private static String fromHead(final String from) {
        final List<String> lines = from.lines().toList();
        final StringBuilder head = new StringBuilder();
        int shown = 0;
        for (final String line : lines) {
            if (head.length() + line.length() + 1 > FROM_MOST) {
                break;
            }
            head.append(line).append('\n');
            shown++;
        }
        if (shown == lines.size()) {
            return from;
        }
        if (shown == 0) {
            return ToolText.head(from, FROM_MOST) + "…";
        }
        return head + "… and " + (lines.size() - shown) + " more line(s) like these";
    }

    // The characters a field to describe takes in Stroom AI's chat's stub of a large round: a line of compact JSON
    // after "- ".
    private static int listedLength(final Map<String, Object> field) {
        return JsonUtil.writeValueAsString(field, false).length() + LISTED_LINE_CHARS;
    }

    /// The doc's new text: its version control rows as they were, and this change pending until the build is promoted,
    /// when the build's changes become one row.
    ///
    /// @param session The session of the call.
    /// @param text    The doc's new text, titled.
    /// @param old     Its text before.
    /// @param change  What changed and why.
    /// @param kept    The mapping the documentation was generated from, or null.
    /// @return The text to write.
    String withChange(final ToolSession session,
                      final String text,
                      final String old,
                      final String change,
                      final KeptMappings.KeptXslt kept) {
        return DocumentationVersions.withPending(text, old, change, history.changedBy(session),
                DocumentationVersions.codeOf(kept), history.now());
    }

    /// @return Today's date in UTC, as accepted errors are dated.
    String today() {
        return history.now().toString().substring(0, 10);
    }

    /// Makes a working copy of a Documentation doc outside the build, in it: its text carries on, and promotion
    /// writes it back over the doc, after a backup.
    ///
    /// @param name   The copy's name.
    /// @param build  The build.
    /// @param beside The doc copied.
    /// @param role   The role subfolder, or null.
    /// @return The copy.
    DocRef workingCopy(final String name, final String build, final DocRef beside, final String role) {
        final DocRef made = guard.create(DocumentationDoc.TYPE, name, build, beside.getUuid(), false, role);
        writes.copyFields(beside, made, DOC_FIELDS);
        return made;
    }

    /// What became of the documentation doc, said plainly: otherwise a doc just created comes back as updated:
    /// false, and the agent spends two or three calls checking it has been written.
    ///
    /// @param existing The doc in the build that was updated, or null.
    /// @param beside   The doc outside it a working copy was made of, or null.
    /// @return What became of it.
    static String written(final DocRef existing, final DocRef beside) {
        if (existing != null) {
            return "updated";
        }
        return beside != null
                ? "created, as a working copy of the promoted doc (written back over it at promotion)"
                : "created";
    }

    /// @param docs A build's documents.
    /// @param uuid A document.
    /// @return True if it is one of them.
    static boolean inBuild(final List<Map<String, Object>> docs, final String uuid) {
        return docs.stream().anyMatch(doc -> uuid.equals(doc.get("uuid")));
    }

    /// @param docs A build's documents.
    /// @param type A type.
    /// @param name A name.
    /// @return The build's document of the type and name, or null.
    static DocRef named(final List<Map<String, Object>> docs, final String type, final String name) {
        return docs.stream()
                .filter(doc -> type.equals(doc.get("type")) && name.equals(doc.get("name")))
                .map(doc -> new DocRef(type, String.valueOf(doc.get("uuid")), name))
                .findFirst()
                .orElse(null);
    }

    private static String firstMessage(final Object examples) {
        if (examples instanceof final List<?> list && !list.isEmpty() && list.getFirst() instanceof final Map<?, ?> m
            && m.get("message") != null) {
            return String.valueOf(m.get("message"));
        }
        return "";
    }

    private static String first(final String text, final int count) {
        return text.substring(0, Math.min(count, text.length()));
    }


    // --------------------------------------------------------------------------------


    /// Where a pipeline's documentation is.
    ///
    /// @param name     Its name: the pipeline's, or for a working copy the production pipeline's.
    /// @param copyOf   The production pipeline a working copy is of, or null.
    /// @param inBuild  The build's documents.
    /// @param existing The doc of that name in the build, or null.
    /// @param beside   The doc beside the pipeline outside the build, or null.
    record Placed(String name, String copyOf, List<Map<String, Object>> inBuild, DocRef existing, DocRef beside) {

    }

    /// Streams, with the raw streams in place of an events pipeline's own Events.
    ///
    /// @param streamIds The streams.
    /// @param notes     What was replaced.
    record Parents(List<Long> streamIds, List<String> notes) {

    }

    /// The Field mapping layout.
    ///
    /// @param layout [FieldDocs#BY_EVENT_TYPE] or [FieldDocs#COMPACT].
    /// @param notes  What to tell the agent of it.
    record Layout(String layout, List<String> notes) {

    }
}
