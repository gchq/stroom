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
import stroom.ai.impl.tools.ToolSchema.AnyOfSchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.ToolSchema.StringSchema;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.draft.DetailCheck;
import stroom.ai.impl.tools.draft.DraftMapping;
import stroom.ai.impl.tools.draft.NameClashes;
import stroom.ai.impl.tools.draft.PairMatches;
import stroom.ai.impl.tools.draft.RuleFill;
import stroom.ai.impl.tools.draft.SavedNotInRedraft;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.generation.DataNameJoin;
import stroom.ai.impl.tools.generation.MappingCompaction;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.generation.XsltGenerator;
import stroom.ai.impl.tools.instructions.InstructionRules;
import stroom.ai.impl.tools.sample.JsonStringValues;
import stroom.ai.impl.tools.sample.SampleProfiler;
import stroom.ai.impl.tools.sample.SampleTexts;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.SplitterSpec;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.workspace.PatternTimeoutException;
import stroom.ai.shared.AiToolCategory;
import stroom.security.shared.AppPermission;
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
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// `draft_translation_mapping` - a starting translation mapping drafted from the sample, to edit rather than write from
/// nothing (on [DraftMapping]). The user chooses the event-logging version it writes ([EventVersions]), and the draft
/// is kept in the session's workspace ([SentMappings]) so the first save sends only what changes.
class DraftTranslationMappingTool extends AbstractBuiltInTool {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(DraftTranslationMappingTool.class);

    static final String SAMPLES_ARG = "samples";
    static final String SOURCE_NAME_ARG = "source_name";
    static final String SYSTEM_NAME_ARG = "system_name";
    static final String ENVIRONMENT_ARG = "environment";
    static final String USER_CHANGED_ARG = "user_changed";
    static final String STREAM_IDS_ARG = "stream_ids";
    static final String SPLITTER_ARG = "splitter";
    static final String BUILD_ARG = "build";
    /// The note beside data_placement. Worded neutrally: keeping a field as Data is as good an answer as placing it.
    static final String DATA_PLACEMENT_NOTE = "Some fields are carried as Data (data_placement lists them, rules "
                                              + "keeping the same fields together, beside the elements EventSource "
                                              + "and each action element have): before build_translation_xslt, "
                                              + "place each at the element that means it, or keep it as Data, "
                                              + "saying why; either is an answer. Never put a value in an element "
                                              + "that means something else.";
    static final String SCHEMA_VERSION_ARG = "schema_version";
    static final String CONTINUATION_LINES_ARG = "continuation_lines";
    // The arguments only a draft uses: not used where a build started from an existing pipeline records only its
    // long values choice.
    private static final List<String> DRAFT_ONLY_ARGS = List.of(SOURCE_NAME_ARG, SYSTEM_NAME_ARG, ENVIRONMENT_ARG,
            SPLITTER_ARG, SCHEMA_VERSION_ARG, TimeSources.TIME_SOURCE_ARG, TimeSources.DATE_SOURCE_ARG,
            TimeSources.TIME_ZONE_ARG, CONTINUATION_LINES_ARG);
    // The formats Stroom's JSON parser reads.
    private static final Set<Object> JSON_FORMATS = Set.of(SampleProfiler.JSON_ARRAY, SampleProfiler.JSON_LINES,
            SampleProfiler.JSON_OBJECT);
    /// The question put to the user when records carry stack traces.
    static final String TRACE_QUESTION = "Records carry stack traces. How much of each should its Event keep?";
    /// The answers, by the lines of each trace they keep (0: all of it).
    static final Map<String, Integer> TRACE_ANSWERS = traceAnswers();

    /// What `stream_ids` is, for the tools that read sample streams in place of their text.
    static final String SAMPLE_STREAMS = "Sample streams to read the data from, in place of its text (e.g. after "
                                         + "upload_sample), so the text need not be sent again; the server reads "
                                         + "them itself.";

    private static final Pattern SENTENCE_END = Pattern.compile("(?<=\\.) ");
    // A grouped problem's leading rule list (MappingCompaction.grouped).
    private static final Pattern RULES_FIRST = Pattern.compile("^\\[([^\\]]+)\\] (.*)$", Pattern.DOTALL);
    private static final int MAX_RULES_SHOWN = 3;

    private final EventVersions eventVersions;
    private final SampleStreamTexts sampleStreamTexts;
    private final TranslationBuilds builds;
    private final SampleProfiling sampleProfiling;
    private final CurrentTranslations currentTranslations;
    private final SiblingSharedCalls siblingSharedCalls;
    private final RequiredImports requiredImports;
    private final Consent consent;
    private final Provider<BuildRecords> buildRecords;
    private final BuildPlan plan;
    private final SourceTypeGroups groups;
    private final EventSourceStep eventSource;

    @Inject
    DraftTranslationMappingTool(final EventVersions eventVersions,
                                final SampleStreamTexts sampleStreamTexts,
                                final TranslationBuilds builds,
                                final SampleProfiling sampleProfiling,
                                final CurrentTranslations currentTranslations,
                                final SiblingSharedCalls siblingSharedCalls,
                                final RequiredImports requiredImports,
                                final Consent consent,
                                final Provider<BuildRecords> buildRecords,
                                final BuildPlan plan,
                                final SourceTypeGroups groups) {
        super(ToolName.DRAFT_TRANSLATION_MAPPING);
        this.eventVersions = eventVersions;
        this.sampleStreamTexts = sampleStreamTexts;
        this.builds = builds;
        this.sampleProfiling = sampleProfiling;
        this.currentTranslations = currentTranslations;
        this.siblingSharedCalls = siblingSharedCalls;
        this.requiredImports = requiredImports;
        this.consent = consent;
        this.buildRecords = buildRecords;
        this.plan = plan;
        this.groups = groups;
        this.eventSource = new EventSourceStep(consent, buildRecords, sampleStreamTexts, groups, builds);
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.CONTENT;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .unlockedBy(AppPermission.VIEW_DATA_PERMISSION)
                .checksDocuments(DocumentPermission.VIEW)
                .note("Sample text is drafted from as it is given; sample streams (stream_ids) and the build's "
                      + "source notes are read as the user.")
                .build();
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder(toolName())
                .description(BuildPlan.onboardingLabel(ToolName.DRAFT_TRANSLATION_MAPPING.id())
                             + "A starting translation mapping drafted from the sample, to edit rather than write "
                             + "from nothing: the input kind and layout from the profile, the obvious event-logging "
                             + "homes for fields by name (time with its pattern, host, client and server addresses "
                             + "and ports, user, message), and, with a build whose event types are catalogued "
                             + "(catalogue_event_types), one rule per event type and way it is recognised, in the "
                             + "catalogue's order (its TypeId, action element, the vendor's code and the fields its "
                             + "records hold as Data), then the catch-all for uncatalogued records. Drafted before "
                             + "cataloguing, the rules are the draft's own guesses, to catalogue before building. A "
                             + "text of key/value pairs (Key: value, Key: [value], key=value) is read as one extract "
                             + "entry a key, its keys then fields like any other, with notes on what is left to "
                             + "decide. For text formats the Data Splitter spec comes with it. Then "
                             + "build_translation_xslt with the edited mapping, the sample and the splitter. The user "
                             + "chooses the event-logging version it writes (a form, or needs_guidance), from those "
                             + "this Stroom holds.")
                .parameters(ObjectSchema.builder()
                        .addProperty(SAMPLES_ARG, stringArraySchema("Only for samples that are not files (pasted "
                                                                    + "text): their text, by name or as a list, to "
                                                                    + "tell the format and fields from: "
                                                                    + SampleTexts.SAMPLE_GUIDE + ". Uploaded "
                                                                    + "samples are read from their streams "
                                                                    + "(stream_ids)."))
                        .addStringProperty(SOURCE_NAME_ARG, "The source, e.g. 'Acme door controller': names the "
                                                            + "generator. The system's name and environment are the "
                                                            + "user's to give (system_name, environment).")
                        .addProperty(EventSourceForm.HEADERS_ARG, TranslationArgs.object("Your proposal of which "
                                                                          + "EventSource element each stream "
                                                                          + "meta header of meta_headers fills, "
                                                                          + "e.g. {\"Environment\": "
                                                                          + "\"System/Environment\"} ({} where "
                                                                          + "none fits), when the result asks "
                                                                          + "for it. "
                                                                          + EventSourceForm.MATCHING_HINT))
                        .addProperty(EventSourceForm.CHOICES_ARG, TranslationArgs.object("Only where no form "
                                                                          + "can be shown or the user answered in "
                                                                          + "the chat: their answer for each "
                                                                          + "EventSource value asked, by element, "
                                                                          + "e.g. "
                                                                          + "{\"System/Environment\": "
                                                                          + "\"meta:Environment|Production\"}: "
                                                                          + "field:<name>, meta:<Header> or a "
                                                                          + "value, joined with | in the order "
                                                                          + "tried, a last plain value the "
                                                                          + "fallback; null or \"\" leaves "
                                                                          + "out an optional value. Given for a "
                                                                          + "required value before its form was "
                                                                          + "shown, it is only pre-selected in "
                                                                          + "the form, for the user to confirm "
                                                                          + "or change."))
                        .addProperty(EventSourceForm.PROPOSALS_ARG, TranslationArgs.object("When the result "
                                                                          + "asks: your suggested values for the "
                                                                          + "required EventSource elements, e.g. "
                                                                          + "{\"System/Environment\": "
                                                                          + "[{\"source\": \"Production\", "
                                                                          + "\"why\": \"...\"}, {\"source\": "
                                                                          + "\"Test\", \"why\": \"...\"}]} "
                                                                          + "({} for none): 2-3 alternatives where "
                                                                          + "the data don't settle one, each why "
                                                                          + "what it rests on; field:<name> or "
                                                                          + "meta:<Header> for a value varying per "
                                                                          + "record. Offered in the form, the user "
                                                                          + "chooses."))
                        .addProperty(EventSourceStandard.ARG, TranslationArgs.object("When one EventSource "
                                                                          + "value is written several ways in the "
                                                                          + "sample: each element's value written "
                                                                          + "to the values read written as it, "
                                                                          + "e.g. {\"System/Organisation\": "
                                                                          + "{\"Contoso Ltd\": [\"Contoso "
                                                                          + "Limited\"]}}. Offered in the forms; "
                                                                          + "others are written as read."))
                        .addProperty(FieldNameClashes.ARG, TranslationArgs.object("Only where the draft was refused "
                                                                          + "for record fields that are one name "
                                                                          + "once spaces are tidied, and the user "
                                                                          + "answered in the chat: each field's "
                                                                          + "own spelling to the new name they "
                                                                          + "gave it, e.g. {\" user \": "
                                                                          + "\"user_2\"}. Kept for the build."))
                        .addProperty(SYSTEM_NAME_ARG, AnyOfSchema.of("EventSource/System/Name, if the user has "
                                                                     + "said: one name, or for a stream of several "
                                                                     + "products an object (not JSON text) of each "
                                                                     + "variant's, e.g. {\"cef\": \"SecureGate\"}, "
                                                                     + "or for a build's group of source types each "
                                                                     + "source type's.",
                                StringSchema.builder().build(), ObjectSchema.builder().build()))
                        .addStringProperty(ENVIRONMENT_ARG, "EventSource/System/Environment, if the user has said, "
                                                            + "e.g. Prod.")
                        .addBooleanProperty(USER_CHANGED_ARG, "True when the user has changed the system_name, "
                                                              + "environment or long_values they "
                                                              + "gave earlier for this build (the draft keeps what "
                                                              + "they first gave, and refuses others).")
                        .addProperty(STREAM_IDS_ARG, streamIdsSchema(SAMPLE_STREAMS))
                        .addProperty(SPLITTER_ARG, TranslationArgs.object("The Data Splitter spec the text is read "
                                                                          + "with (build_data_splitter's spec), "
                                                                          + "when you settled on one, e.g. named "
                                                                          + "columns for a file with no header: the "
                                                                          + "draft then uses its field names. "
                                                                          + "Inferred from the sample when left "
                                                                          + "out."))
                        .addStringProperty(BUILD_ARG, "The build holding the source notes: the draft then "
                                                      + "follows the user's documentation and the catalogue of "
                                                      + "event types.")
                        .addProperty(DraftPages.ARG, stringArraySchema("Only these event types' rules, in full, "
                                                                       + "from the draft the server holds (names "
                                                                       + "as mapping_outline's event_types lists "
                                                                       + "them): nothing drafted again; only "
                                                                       + "build and schema_version are read."))
                        .addStringProperty(SCHEMA_VERSION_ARG, "Event-logging version the translation writes, "
                                                               + "if the user has chosen one of those this Stroom "
                                                               + "holds. Left out, the user "
                                                               + "is asked which of the versions this Stroom holds "
                                                               + "(the newest recommended). Where it holds the "
                                                               + "version in more than one XML schema document, "
                                                               + "the UUID of the one the user chose."
                                                               + " Where it also holds the environment's fork of the "
                                                               + "event-logging schema, the schema is settled first, "
                                                               + "by namespace (event-logging:3 or the fork's), as "
                                                               + "a fork's versions are its own: give the namespace "
                                                               + "chosen (or a fork document's UUID); a version "
                                                               + "alone is read within it.")
                        .addStringProperty(TimeSources.TIME_SOURCE_ARG, "Records with no time: received or created "
                                                                        + "(the stream's, an approximation) or none, "
                                                                        + "as the user chose; asked in a form when "
                                                                        + "left out.")
                        .addStringProperty(TimeSources.DATE_SOURCE_ARG, "Times with no date and no header giving "
                                                                        + "it: received, created, file_name or none, "
                                                                        + "as the user chose; asked in a form when "
                                                                        + "left out.")
                        .addStringProperty(TimeSources.TIME_ZONE_ARG, "Times with no zone or offset: the zone the "
                                                                     + "source writes them in, as the user said (an "
                                                                     + "IANA name or +10:00), or field:NAME / "
                                                                     + "meta:NAME for each record's own (|ZONE the "
                                                                     + "default); asked in a form when left out, "
                                                                     + "once a build (a redraft reuses it).")
                        .addEnumProperty(LongValues.ARG, LongValues.CHOICES, "JSON string values longer than "
                                                             + "Stroom's JSON parser keeps (10,000 characters): "
                                                             + "whole (its stringTruncateLength raised past them), "
                                                             + "cut, or leave_out (binary data written as its media "
                                                             + "type and length), as the user chose; recorded for "
                                                             + "the build (stepping and processing follow it; in "
                                                             + "a build started from an existing pipeline, only "
                                                             + "recorded, nothing drafted); asked in a form when "
                                                             + "left out.")
                        .addIntegerProperty(CONTINUATION_LINES_ARG, "Records with stack traces: the most lines of "
                                                                    + "each its Event keeps, as the user chose (0: "
                                                                    + "all of it); asked in a form when left out.")
                        .build())
                .build();
    }

    private static Map<String, Integer> traceAnswers() {
        final Map<String, Integer> answers = new LinkedHashMap<>();
        answers.put("All of it (recommended)", 0);
        answers.put("Its first 20 lines", 20);
        answers.put("Only its first line (the exception)", 1);
        return answers;
    }

    @Override
    public ToolResult execute(final ToolCall call, final ToolCallContext context) {
        try {
            if (ToolArgs.raw(call, DraftPages.ARG) != null) {
                return page(call, context);
            }
            // Field separators read as the sentinels the build recorded (one per build).
            return SeparatorSentinels.reading(buildRecords, SeparatorSentinels.buildOf(stringArg(call, BUILD_ARG),
                    plan.currentBuild(context)), () -> draft(call, context));
        } catch (final ToolRefusal e) {
            return JsonResults.refused(e);
        } catch (final PatternTimeoutException e) {
            // A pattern of the agent's took too long on the sample: saying so is the answer, not a fault.
            return JsonResults.refused(e.getMessage());
        }
    }

    // Only the named event types' rules, in full, from the draft the server holds: nothing drafted or saved again
    // ([DraftPages]). The common entries are given whole, as every event type's.
    private ToolResult page(final ToolCall call, final ToolCallContext context) {
        final List<String> asked = DraftPages.names(ToolArgs.strings(call, DraftPages.ARG));
        if (asked.isEmpty()) {
            throw new ToolRefusal(DraftPages.ARG + " names no event type: give them as mapping_outline's "
                                  + DraftPages.ARG + " lists them.");
        }
        // The build named, else the session's, else the draft made with no build.
        final String given = stringArg(call, BUILD_ARG);
        final String current = given == null
                ? plan.currentBuild(context).orElse(null)
                : given;
        final String build = given == null && current != null
                             && SentMappings.sent(context, SentMappings.DRAFT + current).isEmpty()
                             && SentMappings.sent(context, SentMappings.DRAFT).isPresent()
                ? null
                : current;
        final Map<String, Object> mapping = SentMappings.sent(context, SentMappings.DRAFT + NullSafe.string(build))
                .orElseThrow(() -> new ToolRefusal(DraftPages.noDraft(build)));
        final List<Map<String, Object>> rules = DraftPages.rulesOf(mapping, asked, build);
        final List<Map<String, Object>> common = JsonValues.maps(mapping.get("common"));
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put(DraftPages.ARG, asked);
        result.put("rules_given", rules.size() + " of the draft's " + JsonValues.maps(mapping.get("events")).size()
                                  + " rules");
        result.put("common", common);
        result.put("rules", rules);
        final Map<String, Object> pageMapping = new LinkedHashMap<>();
        pageMapping.put("common", common);
        pageMapping.put("events", rules);
        pagePlacement(call, context, build, pageMapping, result);
        final List<String> notUsed = argsMap(call).entrySet().stream()
                .filter(arg -> arg.getValue() != null)
                .map(arg -> String.valueOf(arg.getKey()))
                .filter(arg -> !Set.of(DraftPages.ARG, BUILD_ARG, SCHEMA_VERSION_ARG).contains(arg))
                .toList();
        if (!notUsed.isEmpty()) {
            result.put("not_used", notUsed);
        }
        result.put("hint", "Only these event types' rules, in full, from the draft the server holds (nothing "
                           + "drafted or saved again); common is every event type's. Change them with "
                           + "build_translation_xslt changes= (rules by name); never send them as the whole "
                           + "mapping.");
        // Given whole to Stroom AI's chat, as its stub's outline, where it is past the chat's inline limit: a page is
        // what the agent asked to read.
        final Map<String, Object> chatOutline = context.caller().isStroomAiChat()
                                                && LargeResults.length(result) > ToolOutputs.MAX_INLINE_CHARS
                ? JsonValues.deepCopy(new LinkedHashMap<>(result))
                : null;
        return JsonResults.of(result).withChatOutline(chatOutline);
    }

    // The Data placement of a page's rules, where the schema the draft writes can be read: without EventSource's
    // elements, the same for every event type and listed in the draft's own (otherwise they take up to two thirds of a
    // page).
    private void pagePlacement(final ToolCall call,
                               final ToolCallContext context,
                               final String build,
                               final Map<String, Object> pageMapping,
                               final Map<String, Object> result) {
        final String version = NullSafe.nonBlankStringElse(stringArg(call, SCHEMA_VERSION_ARG),
                eventVersions.chosen(context, build).orElse(null));
        if (version == null) {
            return;
        }
        try {
            final Map<String, Object> placement = DataPlacements.withoutEventSource(DataPlacements.of(pageMapping,
                    eventVersions.eventSchema(context, build, version)));
            if (placement.get(DataPlacements.RULES) instanceof final List<?> entries && !entries.isEmpty()) {
                result.put("data_placement", placement);
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("A page's data placement not given: {}", e.getMessage()));
        }
    }

    private ToolResult draft(final ToolCall call, final ToolCallContext context) {
        // When the call started, before its own work: a table shown within ShownAgain.SHOWN_FRESH_MS of it is in view
        // for its form.
        final long startedMs = System.currentTimeMillis();
        final Object given = ToolArgs.raw(call, SAMPLES_ARG);
        final List<Long> streamIds = StartOnboardingTool.streamIds(call, STREAM_IDS_ARG);
        final String build = stringArg(call, BUILD_ARG);
        final Optional<String> existingStart = existingStartRefusal(build);
        if (existingStart.isPresent()) {
            if (ToolArgs.raw(call, LongValues.ARG) == null) {
                throw new ToolRefusal(existingStart.get());
            }
            return longValuesOnly(call, context, build, given, streamIds, startedMs);
        }
        if (given == null && streamIds.isEmpty()) {
            throw new ToolRefusal("Give the samples' text, or stream_ids of the uploaded sample streams");
        }
        // Asked first: the schema the draft is checked against, and nothing read before the user answers.
        final EventVersions.Target target = eventVersions.target(call, context, stringArg(call, SCHEMA_VERSION_ARG),
                build);
        if (target.version() == null) {
            return JsonResults.of(target.question());
        }
        final String version = target.version();
        // A header proposal before the draft listed the headers: refused once, with them.
        eventSource.refuseEarlyProposal(call, build, streamIds, eventSchemaOrNull(context, build, version));
        // An aggregated feed's build with a scope: its source types, which the System/Name may be given for each.
        final SourceTypeScope groupScope = build == null
                ? null
                : builds.scope(build).orElse(null);
        // Sample streams of an aggregated feed's build with a scope: read through it, so the rules drafted are the
        // scope's (records of other source types left out as they are read).
        final SampleStreamTexts.Texts read = given == null
                ? sampleStreamTexts.read(streamIds)
                : null;
        final SampleStreamTexts.Scoped scoped = read != null && groupScope != null
                ? sampleStreamTexts.scoped(read, groupScope)
                : null;
        final Map<String, String> samples = scoped != null
                ? scoped.texts().texts()
                : read != null
                        ? read.texts()
                        : SampleTexts.asNamedSamples(given, null);
        if (samples.isEmpty()) {
            throw new ToolRefusal("Give the samples' text, or stream_ids of the uploaded sample streams");
        }
        final Map<String, Object> notesInBuild = build == null
                ? null
                : builds.notesInBuild(build);
        awaitingConfirmation(notesInBuild);
        // Drafted again from the catalogue, the rules the build already has keep their names in its existing mapping
        // (and so their templates' and documentation's); only rules new to the build are named afresh. The records the
        // draft's own drop rules drop are counted as processing cuts them, as the catalogue's check counts them (its
        // catch-all form).
        final Map<String, Object> documentedNotes = SourceNotes.catalogue(notesInBuild) == null
                ? notesInBuild
                : SourceNotes.withSharedValues(SourceNotes.withFixedDescriptions(SourceNotes.withDocumented(
                        SourceNotes.withDocumentTexts(
                        SourceNotes.withStringCut(SourceNotes.withExistingRules(notesInBuild, builds.latestMapping(
                                context, build).orElse(null)), LongValues.cutLengthOrDefault(buildRecords, build)),
                        builds.referenceTexts(build)), DocumentedTypes.labelFields(notesInBuild),
                        DocumentedTypes.pristineExamples(notesInBuild)),
                        DocumentedTypes.fixedDescriptions(notesInBuild)), DocumentedTypes.sharedValues(notesInBuild));
        // Once the documentation was aligned, a field an event type kept from it reads is checked against the records
        // and the pristine examples (SourceNotes.DOCUMENTED_EXAMPLE_FIELDS).
        final Map<String, Object> sourceNotes = SourceNotes.withDocumentedExampleFields(documentedNotes,
                SourceNotes.catalogue(notesInBuild) == null
                        ? null
                        : DocumentedTypes.pristineFields(notesInBuild));
        final SystemGiven system = system(call, context, build, groupScope);
        final Map<String, String> bySourceType = SourceTypeSystemNames.of(system.systemName(), groupScope);
        // The spec given, else the build's saved Data Splitter, as catalogue_event_types and the sample check read the
        // records (otherwise the draft infers a splitter of its own, and the agent drafts again with the saved one's
        // spec).
        SplitterSpec splitter = BuildTranslationXsltTool.Request.splitter(ToolArgs.raw(call, SPLITTER_ARG));
        String readWith = null;
        if (splitter == null && build != null) {
            final Optional<Map.Entry<String, String>> saved = builds.dataSplitter(build, null);
            if (saved.isPresent()) {
                splitter = SplitterSpec.ofConverter(saved.get().getValue());
                readWith = saved.get().getKey();
            }
        }
        // Drafted per item where the catalogue reads the items inside records as its records.
        final String forEach = SourceNotes.catalogue(sourceNotes) == null
                ? null
                : builds.catalogueForEach(context, build).orElse(null);
        // Named per source type: drafted with one of the names, then written from the source type field. The agent's
        // own name or environment, not yet the user's, is not drafted in: only pre-selected in the EventSource forms,
        // so a form's option never takes it as the draft's own value.
        final String draftName = system.nameUnconfirmed()
                ? null
                : bySourceType.isEmpty()
                        ? SystemNames.single(system.systemName())
                        : bySourceType.values().iterator().next();
        final String draftEnvironment = system.environmentUnconfirmed()
                ? null
                : system.environment();
        // An old/new list's old key as the user said for the build, else asked (with forms) and drafted again where the
        // answer isn't the items' key order.
        final Map<String, String> sides = ChangeSides.kept(build == null
                ? null
                : buildRecords.get(), build);
        final DetailCheck detailCheck = detailCheck(context, build, sourceNotes, version);
        // Objects only wrapping the source's own fields, as the user said for the build (asked below, once: not again
        // on user_changed, which is for system_name, environment and long_values, or a redraft for the System Names
        // asks it again), and the build's join of a JSON path's keys into a Data Name.
        final Map<String, Object> latest = build == null
                ? null
                : builds.latestMapping(context, build).orElse(null);
        final Map<String, Boolean> keptWrappers = WrapperChoice.kept(build == null
                ? null
                : buildRecords.get(), build);
        final List<String> wrappers = new ArrayList<>(WrapperChoice.wrappers(keptWrappers, latest));
        final DataNameJoin join = latest == null
                ? null
                : DataNameJoin.of(latest.get(DataNameJoin.KEY));
        // Record fields whose names are one name once white space is normalised: each read under the name the user gave
        // it (kept for the build, or given in field_renames), else asked below.
        final Map<String, String> renames = new LinkedHashMap<>(FieldNameClashes.given(call, build == null
                ? null
                : buildRecords.get(), build));
        final Map<String, Object> first = drafted(samples, call, draftName, draftEnvironment,
                NameClashes.withRenames(ChangeSides.withSides(sourceNotes, sides), renames), detailCheck, splitter,
                forEach, wrappers, join);
        final Map<String, String> renamed = FieldNameClashes.ask(call, context, consent,
                ToolName.DRAFT_TRANSLATION_MAPPING.id(), build == null
                ? null
                : buildRecords.get(), build, first);
        renames.putAll(renamed);
        final Map<String, String> answered = ChangeSides.ask(call, context, consent,
                ToolName.DRAFT_TRANSLATION_MAPPING.id(), build == null
                ? null
                : buildRecords.get(), build, first);
        final Map<String, String> all = new LinkedHashMap<>(sides);
        all.putAll(answered);
        final Set<String> wrappersAnswered = new LinkedHashSet<>(keptWrappers.keySet());
        wrappersAnswered.addAll(wrappers);
        final BuildRecords records = build == null
                ? null
                : buildRecords.get();
        // The table of the wrapper chain's keys named with each choice is shown first, the draft stopping there (its
        // Data names depend on the answer), the next call asking the form; in Stroom AI's chat, shown there right above
        // the form, in this call.
        final Optional<Map<String, Object>> wrapperTable = WrapperChoice.showing(call, context,
                ToolName.DRAFT_TRANSLATION_MAPPING.id(), records, build,
                first, wrappersAnswered, startedMs);
        if (wrapperTable.isPresent()) {
            return JsonResults.of(wrapperTable.get());
        }
        final Optional<Map<String, Boolean>> wrapperAnswer = WrapperChoice.ask(call, context, consent,
                ToolName.DRAFT_TRANSLATION_MAPPING.id(),
                records, build, first, wrappersAnswered);
        wrapperAnswer.ifPresent(answer -> answer.forEach((object, wraps) -> {
            wrappersAnswered.add(object);
            if (wraps) {
                wrappers.add(object);
            }
        }));
        final boolean wrapped = wrapperAnswer.map(answer -> answer.containsValue(true)).orElse(false);
        final Map<String, Object> result = answered.isEmpty() && !wrapped && renamed.isEmpty()
                ? first
                : drafted(samples, call, draftName, draftEnvironment, NameClashes.withRenames(
                        ChangeSides.withSides(sourceNotes, all), renames), detailCheck, splitter, forEach, wrappers,
                        join);
        ChangeSides.noted(result, sides);
        WrapperChoice.noted(result, wrappersAnswered);
        DraftMapping.withSchemaSays(result, schemaSays(context, build, version));
        if (readWith != null) {
            result.put("read_with", "the build's Data Splitter '" + readWith + "'");
        }
        if (scoped != null) {
            result.put("scope", scoped.said());
        }
        @SuppressWarnings("unchecked") final Map<String, Object> mapping = MappingCompaction.compactRules(
                (Map<String, Object>) result.get("mapping"));
        result.put("mapping", mapping);
        if ("xml_fragments".equals(mapping.get("input"))) {
            // Read in the namespace of the wrapper the environment uses, which need not be records:2.
            fragmentNamespace(context, build, samples.values().iterator().next())
                    .ifPresent(namespace -> mapping.put("xml_namespace", namespace));
        }
        // The environment's common elements written as its event pipelines write them, with their shared templates:
        // in the draft, not found at the pipeline step after the XSLT was generated without them.
        final List<String> sharedNotes = new ArrayList<>(SiblingSharedCalls.intoMapping(
                siblingSharedCalls.forStage(InstructionRules.TRANSLATION), mapping));
        // And the templates of the imports standing instructions require, where no pipeline's call placed them.
        sharedNotes.addAll(requiredCalls(context, build, version, mapping));
        if (!sharedNotes.isEmpty()) {
            final List<Object> notes = new ArrayList<>(NullSafe.list((List<?>) result.get("notes")));
            notes.addAll(sharedNotes);
            result.put("notes", notes);
        }
        traceLines(call, context, build, result, mapping);
        if (read != null) {
            skippedLongStrings(result, mapping, read.skipped());
        }
        // Values longer than the JSON parser keeps: kept whole or cut, as the user chooses, recorded for the build
        // (otherwise "Cut them", said in the chat, is kept nowhere).
        if ("json".equals(mapping.get("input")) || ToolArgs.raw(call, LongValues.ARG) != null) {
            final Optional<Map<String, Object>> longTable = LongValues.apply(call, context, consent,
                    buildRecords.get(), build, result, build == null
                            ? Map.of()
                            : builds.catalogueNotes(build), startedMs);
            if (longTable.isPresent()) {
                // The long fields' table shown first, for a client over /mcp; the form follows on the next call.
                return JsonResults.of(longTable.get());
            }
        }
        // Records with no time, or times with no date: where they come from is the user's to say.
        final List<Map<String, String>> headers = streamIds.stream().map(sampleStreamTexts::receiptHeaders).toList();
        TimeSources.apply(call, context, consent, ToolName.DRAFT_TRANSLATION_MAPPING.id(), buildRecords.get(), build,
                result, mapping,
                headerValues(headers, "RemoteFile"), headerValues(headers, "ReceivedTime"));
        // Several formats, each its own rules: a System/Name each, unless one was given (rather than one name for five
        // products).
        final List<Object> systemNotes = new ArrayList<>(JsonValues.listOrEmpty(result.get("notes")));
        if (bySourceType.isEmpty()) {
            final String variantField = variantFieldOf(splitter, result.get("splitter"));
            SystemNames.apply(mapping, variantField, system.nameUnconfirmed()
                    ? null
                    : system.systemName(), systemNotes);
        } else if (!system.nameUnconfirmed()) {
            // Not the agent's own names, pre-selected in the forms: written from the user's answer.
            // Kept on the registry's rows when the group is saved (build_translation_xslt): the draft writes nothing.
            SourceTypeSystemNames.apply(mapping, groupScope, bySourceType);
        }
        // The Generator and Device the feed's common module holds already: drafted in from it, not afresh (otherwise a
        // redraft writes 'TODO generator' and no Device, and the feed's own, saved before, are lost).
        // Before the EventSource form, which then finds the module's Device and Generator in the draft.
        groups.commonSeeds(build).ifPresent(seeds -> {
            final List<String> seeded = SourceTypeGroups.seed(mapping, seeds);
            if (seeded.isEmpty()) {
                return;
            }
            if (seeded.contains("EventSource/Device")) {
                systemNotes.removeIf(note -> String.valueOf(note).startsWith(DraftMapping.NO_HOST_NOTE));
            }
            systemNotes.add(ToolText.list(seeded) + ": as the feed's common module (" + seeds.feed() + ") writes "
                            + "them for every group writing none of its own, taken from it rather than drafted "
                            + "afresh. Keep them as they are to leave them to the module; a value of this group's own "
                            + "is written by this group alone.");
        });
        final Optional<Map<String, Object>> eventSourceTable = eventSourceValues(call, context, build, streamIds,
                version, system, bySourceType, groupScope, mapping, sampleFill(samples, splitter, result, mapping),
                systemNotes, result, startedMs);
        if (eventSourceTable.isPresent()) {
            // The optional EventSource values' table shown in the chat first; the form follows on the next call.
            return JsonResults.of(eventSourceTable.get());
        }
        result.put("notes", systemNotes);
        ruleFill(samples, splitter, result, mapping);
        matchTextHeld(samples, splitter, result, mapping, SourceNotes.catalogue(notesInBuild), groupScope);
        result.put("schema_check", schemaCheck(context, build, mapping, version));
        dataPlacement(context, build, mapping, version, result);
        result.put("schema_version", version);
        final Optional<String> settled = eventVersions.settled(context, build, version);
        settled.ifPresent(text -> result.put("schema_version_settled", text));
        currentTranslation(build, result);
        // What the build's saved mapping has that this redraft lacks (a pairs key, an extract, a field or rule the
        // agent added to it): listed, since saving the redraft whole replaces the saved mapping.
        SavedNotInRedraft.of(build == null
                        ? null
                        : builds.savedMapping(context, build).orElse(null), mapping,
                SourceNotes.catalogue(notesInBuild) != null)
                .ifPresent(section -> result.put(SavedNotInRedraft.KEY, section));
        // Kept (with the build, for the user's later sessions too), so the first save sends only what changes (a 50 KB
        // draft, written out whole in one call, may never reach the server).
        SentMappings.remember(context, SentMappings.DRAFT + NullSafe.string(build), mapping);
        if (build != null) {
            SentMappings.remember(context, SentMappings.DRAFT, mapping);
        }
        result.put("hint", settled.map(text -> text + " ").orElse("")
                           + "Decide what the notes ask (e.g. the action element per event type), then "
                           + "build_translation_xslt(build=, name= to save it, "
                           + "changes= only the rules and entries you change, schema_version=this schema_version, "
                           + "stream_ids=the sample streams (or sample=the texts), splitter=this splitter). "
                           + DraftOutline.keptFor(build) + ", so it needn't be sent whole. A rule's data "
                           + "lists the fields it carries as Data of its action element; keep it when you change the "
                           + "element. get_instructions guide=mapping lists every key a mapping and its entries take, "
                           + "the time formats, and how changes= merges.");
        // The plan's next step, as every write tool's result has it: otherwise a chat can stop after the long values
        // form, the draft's result giving no cue to go on to build_translation_xslt. While the agent's EventSource
        // suggestions are wanted, the redraft that takes them.
        final Map<String, Object> withNext = EventSourceStep.withRedraftNext(call, plan.withNext(context, build,
                result));
        // A client outside Stroom takes only so much of a result; Stroom AI's chat keeps a large result itself, and
        // gives its model the outline in the result's stub.
        final Catalogue catalogue = SourceNotes.catalogue(sourceNotes);
        final Map<String, Object> chatOutline = LargeResults.forCaller(context.caller(), withNext,
                (caller, said, limit) -> DraftOutline.outlineIfLarge(caller, said, context.workspace(), build,
                        catalogue, limit));
        return JsonResults.of(withNext).withChatOutline(chatOutline);
    }

    // EventSource's values in one form: the sample parts' stream meta headers, the record fields the draft writes, and
    // the values the user gave, each element asked once ([EventSourceStep]). System/Name of a group of several source
    // types given no name is its row too: one name, or each source type's own (e.g. "as per source type").
    @SuppressWarnings("checkstyle:ParameterNumber")
    private Optional<Map<String, Object>> eventSourceValues(final ToolCall call,
                                   final ToolCallContext context,
                                   final String build,
                                   final List<Long> streamIds,
                                   final String version,
                                   final SystemGiven system,
                                   final Map<String, String> bySourceType,
                                   final SourceTypeScope groupScope,
                                   final Map<String, Object> mapping,
                                   final EventSourceForm.SampleFill fill,
                                   final List<Object> notes,
                                   final Map<String, Object> result,
                                   final long startedMs) {
        final EventSchema schema = eventSchemaOrNull(context, build, version);
        final String single = SystemNames.single(system.systemName());
        final Map<String, String> given = new LinkedHashMap<>();
        // The System/Name and Environment given with the call that the user hasn't given the build: the agent's word
        // (even where it says the user's), pre-selected in the forms, never settled unasked.
        final Map<String, EventSourceForm.Answer> unconfirmed = new LinkedHashMap<>();
        if (single != null) {
            if (system.nameUnconfirmed()) {
                // A placeholder given is no value: asked as though none were.
                if (!EventSourceForm.isPlaceholder(single)) {
                    unconfirmed.put(EventSourceForm.SYSTEM_NAME, new EventSourceForm.Answer(null, null, single));
                }
            } else {
                given.put(EventSourceForm.SYSTEM_NAME, single);
            }
        }
        if (NullSafe.isNonBlankString(system.environment())) {
            if (system.environmentUnconfirmed()) {
                if (!EventSourceForm.isPlaceholder(system.environment())) {
                    unconfirmed.put(EventSourceForm.ENVIRONMENT, new EventSourceForm.Answer(null, null,
                            system.environment()));
                }
            } else {
                given.put(EventSourceForm.ENVIRONMENT, system.environment());
            }
        }
        final boolean namesUnconfirmed = !bySourceType.isEmpty() && system.nameUnconfirmed();
        if (namesUnconfirmed) {
            unconfirmed.put(EventSourceForm.SYSTEM_NAME, new EventSourceForm.Answer(null, null,
                    SourceTypeSystemNames.typedText(bySourceType)));
        }
        // A group's one name given (the agent's word) is suggested in the group's row, a name for each source type
        // still offered after it.
        final boolean namesAsked = bySourceType.isEmpty() || namesUnconfirmed;
        final SourceTypeScope eachNamed = namesAsked && SourceTypeSystemNames.canNameEach(groupScope)
                ? groupScope
                : null;
        final Set<String> skipped = namesAsked
                ? Set.of()
                : Set.of(EventSourceForm.SYSTEM_NAME);
        return eventSource.apply(call, context, build, streamIds, schema, given, skipped, eachNamed, unconfirmed,
                mapping, fill, notes, result, startedMs);
    }

    // The build's schema, or null where it can't be read: the EventSource candidates are then not checked against it.
    private EventSchema eventSchemaOrNull(final ToolCallContext context, final String build, final String version) {
        try {
            return eventVersions.eventSchema(context, build, version);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("EventSource candidates not checked against the schema: {}",
                    e.getMessage()));
            return null;
        }
    }

    // Records with stack traces: how much of each the Events keep, as the user chooses (the whole trace by default).
    private void traceLines(final ToolCall call,
                            final ToolCallContext context,
                            final String build,
                            final Map<String, Object> result,
                            final Map<String, Object> mapping) {
        if (!NullSafe.list((List<?>) result.get("fields_seen")).contains(SplitterSpec.CONTINUATION)) {
            return;
        }
        // As given, else as the user chose for the build in an earlier draft, else asked; kept for its later drafts
        // (rather than a redraft asking again what the user had answered, as with the zone).
        Integer lines = intArg(call, CONTINUATION_LINES_ARG);
        boolean earlier = false;
        if (lines == null) {
            lines = keptTraceLines(build);
            earlier = lines != null;
        }
        if (lines == null) {
            lines = consent.choose(call, context.formTitled("Stack traces"), ToolName.DRAFT_TRANSLATION_MAPPING.id(),
                    TRACE_QUESTION,
                    List.copyOf(TRACE_ANSWERS.keySet()), null)
                    .map(TRACE_ANSWERS::get)
                    .orElse(null);
        }
        if (lines != null && !earlier) {
            keepTraceLines(build, lines);
        }
        final List<Object> notes = new ArrayList<>(NullSafe.list((List<?>) result.get("notes")));
        if (lines == null) {
            notes.add("Each record's stack trace is kept whole as Data '" + SplitterSpec.CONTINUATION + "'. Ask the "
                      + "user whether its Events should keep less, and draft again with continuation_lines= the "
                      + "most lines to keep.");
        } else if (DraftMapping.withContinuationLines(mapping, lines) > 0) {
            notes.add("Each record's stack trace is cut to its first " + lines + " line(s), as the user chose"
                      + (earlier
                    ? " earlier for this build (" + CONTINUATION_LINES_ARG + "= changes it)"
                    : "") + ".");
        }
        result.put("notes", notes);
    }

    // The most lines of a stack trace the user chose for the build in an earlier draft, or null.
    private Integer keptTraceLines(final String build) {
        try {
            return buildRecords.get().draftChoice(build, CONTINUATION_LINES_ARG)
                    .filter(Number.class::isInstance)
                    .map(value -> ((Number) value).intValue())
                    .orElse(null);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't read build {}'s {}: {}", build, CONTINUATION_LINES_ARG,
                    e.getMessage()));
            return null;
        }
    }

    private void keepTraceLines(final String build, final int lines) {
        if (NullSafe.isBlankString(build) || Objects.equals(keptTraceLines(build), lines)) {
            return;
        }
        try {
            buildRecords.get().rememberDraftChoice(build, CONTINUATION_LINES_ARG, lines);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't keep {} in build {}'s record: {}", CONTINUATION_LINES_ARG,
                    build, e.getMessage()), e);
        }
    }

    // The field an alternatives splitter writes each record's variant in, or null for one of one format.
    private static String variantFieldOf(final SplitterSpec given, final Object splitter) {
        // A saved converter's formats, from its XML.
        final Optional<String> saved = given == null
                ? Optional.empty()
                : given.converterVariants().map(SplitterSpec.ConverterVariants::field);
        if (saved.isPresent()) {
            return saved.get();
        }
        if (splitter instanceof final Map<?, ?> spec && SplitterSpec.ALTERNATIVES.equals(spec.get("kind"))) {
            return spec.get("variant_field") == null
                    ? SplitterSpec.VARIANT
                    : String.valueOf(spec.get("variant_field"));
        }
        return null;
    }

    // A receipt header's values across the sample streams, those they carry.
    // A value the JSONParser would cut in an event too long to sample, said as the draft's own long values are
    // (the draft reads only the events sampled).
    private static void skippedLongStrings(final Map<String, Object> result,
                                           final Map<String, Object> mapping,
                                           final List<SampleStreamTexts.Skipped> skipped) {
        if (skipped.isEmpty() || !"json".equals(mapping.get("input"))) {
            return;
        }
        final Map<String, Object> left = new LinkedHashMap<>(Map.of("format", SampleProfiler.JSON_ARRAY));
        if (result.get(JsonStringValues.LONG_STRINGS) != null) {
            left.put(JsonStringValues.LONG_STRINGS, result.get(JsonStringValues.LONG_STRINGS));
        }
        skipped.forEach(part -> JsonStringValues.addSkipped(left, part.name(), part.events()));
        if (!(left.get(JsonStringValues.LONG_STRINGS_NOTE) instanceof final String note)) {
            return;
        }
        // The draft's own long values and those of the events left out, for the user's choice.
        result.put(JsonStringValues.LONG_STRINGS, left.get(JsonStringValues.LONG_STRINGS));
        final List<Object> notes = new ArrayList<>(JsonValues.listOrEmpty(result.get("notes")));
        if (notes.stream().noneMatch(said -> String.valueOf(said).contains("stringTruncateLength"))) {
            notes.add(note);
            result.put("notes", notes);
        }
    }

    private static List<String> headerValues(final List<Map<String, String>> headers, final String name) {
        return headers.stream()
                .map(header -> header.get(name))
                .filter(value -> value != null && !value.isBlank())
                .toList();
    }

    // A next version drafted from the sample: what the current XSLT looks up is in neither (e.g. V1.3 drafted for a
    // feed V1.2 translates loses its IP lookups, though the user meant to keep them).
    private void currentTranslation(final String build, final Map<String, Object> result) {
        final Map<String, Object> current = build == null
                ? null
                : currentTranslations.current(build).orElse(null);
        if (CurrentTranslations.lookupsOf(current)) {
            result.put("current_translation", current);
            final List<Object> notes = new ArrayList<>(NullSafe.list((List<?>) result.get("notes")));
            notes.add(CurrentTranslations.lookupsNote(current));
            result.put("notes", notes);
        }
    }

    @SuppressWarnings("checkstyle:ParameterNumber")
    private Map<String, Object> drafted(final Map<String, String> samples,
                                        final ToolCall call,
                                        final String systemName,
                                        final String environment,
                                        final Map<String, Object> sourceNotes,
                                        final DetailCheck detailCheck,
                                        final SplitterSpec splitter,
                                        final String forEach,
                                        final List<String> wrappers,
                                        final DataNameJoin join) {
        final String sourceName = NullSafe.string(rawArg(call, SOURCE_NAME_ARG));
        // Read already (from their streams, or taken from the call): never unescaped again.
        final Map<String, String> named = SampleTexts.asNamedSamples(SampleTexts.asRead(samples), null);
        return new LinkedHashMap<>(DraftMapping.draft(named, DraftMapping.records(named, splitter, forEach),
                sourceName, systemName, environment, sourceNotes, detailCheck, PairMatches.create(),
                SourceNotes.columnNames(sourceNotes), wrappers, join));
    }

    // A build the user chose to start from an existing pipeline (copied, or described in place) is never drafted anew,
    // unless rebuild_mapping couldn't read the copy's XSLT back: its mapping is the one read back from that pipeline's
    // XSLT. Otherwise a draft after the copy was read back replaces its mapping, and the records it doesn't cover
    // become Unknown events. The refusal; empty where the build is drafted.
    private Optional<String> existingStartRefusal(final String build) {
        final Optional<Map<String, Object>> startFrom = existingStart(build);
        if (startFrom.isEmpty()) {
            return Optional.empty();
        }
        final boolean inPlace = InPlaceInduction.inPlace(startFrom.get());
        final String pipeline = existingPipeline(startFrom.get());
        final Optional<String> notRead = InPlaceInduction.mappingNotRead(startFrom.get());
        return Optional.of(notRead.isPresent()
                ? "Build '" + build + "' describes '" + pipeline + "' in place, as the user chose: its XSLT "
                  + "couldn't be read back into a mapping (" + notRead.get() + "), so none is kept with it, and "
                  + "nothing is drafted in place. A translation drafted anew is a new version, in a build the user "
                  + "starts for it. Its event types are catalogued from the survey in catalogue_event_types build="
                  + build + ". Nothing drafted."
                : inPlace
                ? "Build '" + build + "' describes '" + pipeline + "' in place, as the user chose: its mapping is "
                  + "read from its XSLT, and nothing is drafted. Its event types change in catalogue_event_types "
                  + "build=" + build + ". Nothing drafted."
                : "Build '" + build + "' starts from '" + pipeline + "', as the user chose: its copy's XSLT is read "
                  + "back into the mapping (rebuild_mapping), and nothing is drafted anew, which would replace "
                  + "what it translates. Change the copy's mapping with build_translation_xslt uuid=<the copy's "
                  + "XSLT> changes=..., and its event types in catalogue_event_types build=" + build + ". Nothing "
                  + "drafted.");
    }

    // The build's start from an existing pipeline (copied, or described in place), where it is never drafted anew;
    // empty for a build drafted (no such start, or a copy whose XSLT rebuild_mapping couldn't read back).
    private Optional<Map<String, Object>> existingStart(final String build) {
        if (build == null || buildRecords == null) {
            return Optional.empty();
        }
        final Map<String, Object> startFrom = buildRecords.get().startFrom(build).orElse(null);
        final boolean inPlace = InPlaceInduction.inPlace(startFrom);
        if (!inPlace && (startFrom == null || !ExistingTranslations.EXISTING.equals(startFrom.get("choice")))) {
            return Optional.empty();
        }
        if (!inPlace && buildRecords.get().readBackFailed(build).isPresent()) {
            // rebuild_mapping couldn't read the copy's XSLT back: drafted anew instead.
            return Optional.empty();
        }
        return Optional.of(startFrom);
    }

    private static String existingPipeline(final Map<String, Object> startFrom) {
        return ToolText.str(JsonValues.mapOrEmpty(startFrom.get("pipeline")).get("name"));
    }

    // A build started from an existing pipeline is never drafted, but the user's choice for long values is kept for it
    // as a draft keeps it ([LongValues#apply]): its stepping's review of the JSON parser's cut says to record the
    // choice with this call. Refused as a draft, the choice could never be kept, and the agent would step hand-picked
    // records without long values to get a clean step. The sample (stream_ids or samples), where given, is read only to
    // measure its long values (the limit kept whole); the other draft arguments are not used.
    private ToolResult longValuesOnly(final ToolCall call,
                                      final ToolCallContext context,
                                      final String build,
                                      final Object given,
                                      final List<Long> streamIds,
                                      final long startedMs) {
        final Map<String, Object> startFrom = existingStart(build).orElseThrow();
        final Map<String, Object> result = sampleLongStrings(given, streamIds);
        final Optional<Map<String, Object>> longTable = LongValues.apply(call, context, consent, buildRecords.get(),
                build, result, builds.catalogueNotes(build), startedMs);
        if (longTable.isPresent()) {
            return JsonResults.of(longTable.get());
        }
        final String choice = String.valueOf(JsonValues.mapOrEmpty(result.get(LongValues.ARG)).get("choice"));
        final List<Object> notes = new ArrayList<>(JsonValues.listOrEmpty(result.get("notes")));
        final boolean readsWhole = LongValues.WHOLE.equals(choice) || LongValues.LEAVE_OUT.equals(choice);
        final boolean noLimit = LongValues.cutLength(buildRecords.get(), build)
                                <= JsonStringValues.DEFAULT_TRUNCATE_LENGTH;
        if (readsWhole && noLimit) {
            notes.add("No value longer than the JSON parser keeps was measured (no sample given, and none recorded "
                      + "for the build), so no " + LongValues.PARSER_PROPERTY + " is recorded: call again with "
                      + "stream_ids of the sample streams to measure them, or set it on the pipeline past the "
                      + "longest value with update_pipeline set_properties.");
        }
        final String pipeline = existingPipeline(startFrom);
        if (LongValues.LEAVE_OUT.equals(choice)) {
            notes.add("The mapping read from '" + pipeline + "' is not changed: its entries reading the binary "
                      + "fields write the value as it is until each is given transform leave_out.");
        }
        result.put("notes", notes);
        final List<String> notUsed = DRAFT_ONLY_ARGS.stream()
                .filter(arg -> ToolArgs.raw(call, arg) != null)
                .toList();
        if (!notUsed.isEmpty()) {
            result.put("not_used", notUsed);
        }
        final String start = InPlaceInduction.inPlace(startFrom)
                ? "describes '" + pipeline + "' in place"
                : "starts from '" + pipeline + "'";
        final String unused = notUsed.isEmpty()
                ? ""
                : "; " + String.join(", ", notUsed) + " were not used";
        final String then = readsWhole
                ? "Raise its pipeline's JSON parser past the longest value (update_pipeline on it sets the "
                  + LongValues.PARSER_PROPERTY + " recorded), then step it again (step_sample)."
                : "Step its pipeline again (step_sample): the JSON parser's cut is benign for the build now.";
        result.put("drafted", "Nothing: build '" + build + "' " + start + ", as the user chose, so it is never "
                              + "drafted anew. Only the long values choice was recorded for the build" + unused
                              + ". " + then);
        return JsonResults.of(plan.withNext(context, build, result));
    }

    // The long values of the sample given, measured as a draft measures them (its own records, and the events too
    // long to sample); none where no sample is given, or it isn't JSON.
    private Map<String, Object> sampleLongStrings(final Object given, final List<Long> streamIds) {
        final Map<String, Object> result = new LinkedHashMap<>();
        if (given == null && streamIds.isEmpty()) {
            return result;
        }
        final SampleStreamTexts.Texts read = given == null
                ? sampleStreamTexts.read(streamIds)
                : null;
        final Map<String, String> samples = read != null
                ? read.texts()
                : SampleTexts.asNamedSamples(given, null);
        if (samples.isEmpty()) {
            return result;
        }
        final Map<String, String> named = SampleTexts.asNamedSamples(SampleTexts.asRead(samples), null);
        final Map<String, Object> info = DraftMapping.records(named, null).info();
        if (!JSON_FORMATS.contains(info.get("format"))) {
            return result;
        }
        final List<Map<String, Object>> longest = JsonStringValues.longStringsOf(info);
        if (!longest.isEmpty()) {
            result.put(JsonStringValues.LONG_STRINGS, longest);
        }
        if (read != null) {
            skippedLongStrings(result, Map.of("input", "json"), read.skipped());
        }
        return result;
    }

    // A catalogue of event types still to confirm: the translation follows the catalogue, so the draft waits for it
    // (otherwise the agent can draft with kinds still to confirm, then search its own history for many calls to find
    // why the plan said classify). A build with no catalogue yet, or one with no event type yet, is drafted from the
    // draft's own guesses, to be catalogued before building (otherwise, with the proposals refused for the JSON cut
    // saying to draft with long_values=whole, the draft would be refused for the empty catalogue's catch-all, and the
    // user asked to keep every record as Unknown before any event type was catalogued). The save still waits for the
    // catch-all.
    static void awaitingConfirmation(final Map<String, Object> sourceNotes) {
        final Catalogue catalogue = SourceNotes.catalogue(sourceNotes);
        if (catalogue == null || catalogue.eventTypes().isEmpty()) {
            return;
        }
        final long waiting = catalogue.eventTypes().stream().filter(type -> !type.confirmed()).count();
        final boolean catchAll = !catalogue.catchAll().confirmed();
        if (waiting > 0 || catchAll) {
            // The catch-all alone is one thing to confirm (not "The catalogue's the catch-all ... are still to
            // confirm").
            final String said;
            if (waiting == 0) {
                said = "catch-all for uncatalogued records is";
            } else if (catchAll) {
                said = waiting + " event type(s) and the catch-all for uncatalogued records are";
            } else {
                said = waiting + " event type(s) are";
            }
            throw new ToolRefusal("The catalogue's " + said + " still to confirm: call "
                                  + ToolName.CATALOGUE_EVENT_TYPES.id() + " build=... confirm=true (a short form "
                                  + "asks the user), then draft. "
                                  + ShownAgain.noFormWaiting(ToolName.CATALOGUE_EVENT_TYPES.id()));
        }
    }

    // The System/Name and Environment the draft writes: those the user gave, as the build's record keeps them
    // (otherwise the user can answer Test, and the second draft be given Prod). Given first, they are recorded; left
    // out later, the recorded ones are used; given otherwise, the call is refused, unless the user changed them
    // (user_changed).
    // A System/Name for each of a group's source types is checked before it is recorded, so a refused one is never
    // kept.
    private SystemGiven system(final ToolCall call,
                               final ToolCallContext context,
                               final String build,
                               final SourceTypeScope scope) {
        final Object givenName = ToolArgs.raw(call, SYSTEM_NAME_ARG);
        jsonTextRefusal(givenName, scope).ifPresent(why -> {
            throw new ToolRefusal(SYSTEM_NAME_ARG + ": " + why);
        });
        final String givenEnvironment = stringArg(call, ENVIRONMENT_ARG);
        if (NullSafe.isBlankString(build)) {
            return new SystemGiven(givenName, givenEnvironment, false, false);
        }
        // Where forms can be shown, a value given now that the build doesn't keep is the agent's word, pre-selected in
        // the EventSource forms and kept only once the user answers.
        final boolean asksUser = context.userQuestions().canAsk();
        final String nameText = nameText(givenName);
        final Map<String, Object> recorded = recordedSystem(build);
        final String recordedName = (String) recorded.get("system_name");
        final String recordedEnvironment = (String) recorded.get("environment");
        final boolean changed = ToolArgs.flag(call, USER_CHANGED_ARG);
        // The call made again after one of its EventSource forms recorded the user's answer (Stroom AI's chat): its
        // arguments, the agent's, predate the answer, so the user's stand (otherwise the call is refused for the
        // agent's own system_name).
        if (EventSourceAnswers.madeAgain(call, buildRecords.get(), build)
            && (recordedName != null || recordedEnvironment != null)) {
            final String keptName = recordedName != null
                    ? recordedName
                    : nameText;
            return new SystemGiven(keptName != null && keptName.startsWith("{")
                    ? ToolJson.loads(keptName)
                    : keptName, recordedEnvironment != null
                    ? recordedEnvironment
                    : givenEnvironment, asksUser && recordedName == null && nameText != null,
                    asksUser && recordedEnvironment == null && givenEnvironment != null);
        }
        final boolean otherName = nameText != null && recordedName != null && !nameText.equals(recordedName);
        final boolean otherEnvironment = givenEnvironment != null && recordedEnvironment != null
                                         && !givenEnvironment.equals(recordedEnvironment);
        if ((otherName || otherEnvironment) && !changed) {
            final List<String> differences = new ArrayList<>();
            if (otherName) {
                differences.add("system_name " + recordedName + " (not " + nameText + ")");
            }
            if (otherEnvironment) {
                differences.add("environment " + recordedEnvironment + " (not " + givenEnvironment + ")");
            }
            throw new ToolRefusal("The user gave this build " + String.join(" and ", differences)
                                  + ": leave them out to use the user's, or, if the user has changed them, call again "
                                  + "with user_changed=true and the new ones.");
        }
        final String name = nameText != null
                ? nameText
                : recordedName;
        final String environment = givenEnvironment != null
                ? givenEnvironment
                : recordedEnvironment;
        final Object nameGiven = name != null && name.startsWith("{")
                ? ToolJson.loads(name)
                : name;
        final Map<String, String> eachType = SourceTypeSystemNames.of(nameGiven, scope);
        // A name for each of several products in one stream (variants) has no form of its own: taken as before.
        final boolean nameAskable = !(nameGiven instanceof Map<?, ?>) || !eachType.isEmpty();
        final boolean nameUnconfirmed = asksUser && nameAskable && nameText != null && !nameText.equals(recordedName);
        final boolean environmentUnconfirmed = asksUser && givenEnvironment != null
                                               && !givenEnvironment.equals(recordedEnvironment);
        final String keptName = nameUnconfirmed
                ? recordedName
                : name;
        final String keptEnvironment = environmentUnconfirmed
                ? recordedEnvironment
                : environment;
        if ((nameText != null || givenEnvironment != null)
            && (!Objects.equals(keptName, recordedName) || !Objects.equals(keptEnvironment, recordedEnvironment))) {
            try {
                buildRecords.get().rememberSystem(build, keptName, keptEnvironment);
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("Couldn't keep the system in build {}'s record: {}", build,
                        e.getMessage()), e);
            }
        }
        return new SystemGiven(nameGiven, environment, nameUnconfirmed, environmentUnconfirmed);
    }

    /// Refuses a `system_name` given as JSON text (as an EventSource suggestion or choice given as JSON,
    /// [EventSourceForm#jsonRefusal]): a string starting with `{` or `[` that parses as a JSON object or array. Each
    /// variant's or source type's name is given as an object, not its text; a plain value, one only starting with a
    /// bracket included, is unaffected.
    ///
    /// @param given The `system_name` argument as given, or null.
    /// @param scope The build's scope, or null: where it is a group of several source types that can each be
    ///              named, the hint shows the `type=<name>, ...` form with its source types.
    /// @return Why it is refused, with the form expected; empty where it isn't JSON text.
    static Optional<String> jsonTextRefusal(final Object given, final SourceTypeScope scope) {
        if (!EventSourceForm.isJsonText(given)) {
            return Optional.empty();
        }
        if (SourceTypeSystemNames.canNameEach(scope)) {
            return EventSourceForm.jsonRefusal(EventSourceForm.SYSTEM_NAME, given, scope);
        }
        return Optional.of(EventSourceForm.SYSTEM_NAME + " is one plain value, not JSON.");
    }

    // The System/Name as the build's record keeps it: a name, or a JSON object written with its keys sorted, so the
    // same names given again are the same.
    private static String nameText(final Object given) {
        if (given == null) {
            return null;
        }
        if (given instanceof final String text) {
            if (!ToolText.strip(text).startsWith("{")) {
                return text;
            }
            try {
                return ToolJson.dumpsSortedKeys(ToolJson.loads(text));
            } catch (final RuntimeException e) {
                throw new ToolRefusal("system_name is a name, or a JSON object of each variant's or source type's "
                                      + "name, e.g. {\"cef\": \"SecureGate\"}");
            }
        }
        return ToolJson.dumpsSortedKeys(given);
    }

    // The System/Name and Environment the build's record keeps; none when it keeps none or can't be read.
    private Map<String, Object> recordedSystem(final String build) {
        try {
            return buildRecords.get().system(build).orElse(Map.of());
        } catch (final RuntimeException e) {
            return Map.of();
        }
    }

    // Which elements the build's schema has, so a field is placed by its name only where its version has the element;
    // and, for a catalogue's notes, why a catalogued event can't be its action element and which elements take Data
    // (their event_types: checked for the notes' old `events`, which record_source_notes no longer keeps, it was
    // never made, leaving an item's other keys at the action element though its element takes Data). Nothing is
    // checked, and the notes are followed unchecked, when the schema can't be read.
    private DetailCheck detailCheck(final ToolCallContext context,
                                    final String build,
                                    final Map<String, Object> sourceNotes,
                                    final String version) {
        try {
            final EventSchema schema = eventVersions.eventSchema(context, build, version);
            // Without a catalogue, only which elements the schema has: a field is placed by its name only where
            // the build's version has the element.
            return SourceNotes.catalogue(sourceNotes) == null
                    ? DetailCheck.elementsOf(schema)
                    : DetailCheck.of(schema);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("The draft's elements not checked against the schema: {}",
                    e.getMessage()));
            return null;
        }
    }

    // What the build's schema says of a path below Event, as write_documentation's schemas_say gives it; "" where
    // it says nothing, or the schema can't be read.
    private Function<String, String> schemaSays(final ToolCallContext context,
                                                final String build,
                                                final String version) {
        final EventSchema schema;
        try {
            schema = eventVersions.eventSchema(context, build, version);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("The schema's descriptions not read: {}", e.getMessage()));
            return path -> "";
        }
        return path -> {
            try {
                return schema.describe(schema.resolve(path));
            } catch (final RuntimeException e) {
                return "";
            }
        };
    }

    // The required imports' templates added to the draft as shared calls, with notes on those left to the agent;
    // none when the instructions or the schema can't be read.
    private List<String> requiredCalls(final ToolCallContext context,
                                       final String build,
                                       final String version,
                                       final Map<String, Object> mapping) {
        try {
            final EventSchema schema = eventVersions.eventSchema(context, build, version);
            final List<String> notes = new ArrayList<>();
            final List<SiblingSharedCalls.Call> calls = requiredImports.draftCalls(context.session(),
                    InstructionRules.TRANSLATION, build, schema, notes);
            final List<String> out = new ArrayList<>(SiblingSharedCalls.intoMapping(calls, mapping));
            out.addAll(notes);
            return out;
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("The required imports' calls not drafted: {}", e.getMessage()), e);
            return List.of();
        }
    }

    private Optional<String> fragmentNamespace(final ToolCallContext context, final String build, final String text) {
        final Map<String, Object> profile = sampleProfiling.profile(text);
        final Optional<String> saved = builds.fragmentWrapper(build);
        if (saved.isPresent() && SampleProfiler.XML_FRAGMENTS.equals(profile.get("format"))) {
            // The build's own wrapper, as its XMLFragmentParser reads the fragments: in the namespaces it declares
            // (e.g. a wrapper declaring log4j's undeclared prefix).
            final Map<String, String> undeclared = new LinkedHashMap<>();
            if (profile.get(SampleProfiler.UNDECLARED_PREFIXES) instanceof final Map<?, ?> prefixes) {
                prefixes.forEach((prefix, uri) -> undeclared.put(String.valueOf(prefix), String.valueOf(uri)));
            }
            final Map<String, Object> setup = SampleProfiler.xmlFragmentSetup(
                    profile.get("namespace") instanceof final String namespace
                            ? namespace
                            : null, String.valueOf(profile.get("record_element")), Map.of("code", saved.get()),
                    List.of(), undeclared);
            return setup.get("xslt_input") instanceof final Map<?, ?> input && input.get("namespace") != null
                    ? Optional.of(String.valueOf(input.get("namespace")))
                    : Optional.empty();
        }
        final Map<String, Object> setup = sampleProfiling.withFragmentSetup(profile,
                eventVersions.chosen(context, build).orElse(null),
                eventVersions.chosenFork(context, build).orElse(null));
        return setup.get("xslt_input") instanceof final Map<?, ?> input && input.get("namespace") != null
                ? Optional.of(String.valueOf(input.get("namespace")))
                : Optional.empty();
    }

    // The mapping without choose_from on any entry (a copy).
    @SuppressWarnings("unchecked")
    static Map<String, Object> withoutChoices(final Map<String, Object> mapping) {
        final Map<String, Object> copy = new LinkedHashMap<>(mapping);
        copy.put("common", JsonValues.maps(mapping.get("common")).stream().map(DraftTranslationMappingTool::unmarked)
                .toList());
        copy.put("events", JsonValues.maps(mapping.get("events")).stream().map(rule -> {
            final Map<String, Object> out = new LinkedHashMap<>(rule);
            if (rule.get("fields") != null) {
                out.put("fields", JsonValues.maps(rule.get("fields")).stream()
                        .map(DraftTranslationMappingTool::unmarked)
                        .toList());
            }
            return out;
        }).toList());
        return copy;
    }

    private static Map<String, Object> unmarked(final Map<String, Object> entry) {
        final Map<String, Object> out = new LinkedHashMap<>(entry);
        out.remove(DraftMapping.CHOOSE_FROM);
        return out;
    }

    // The fields the draft carries as Data, beside the elements EventSource and each rule's action element have, for
    // the agent to place each where one means it (otherwise a city, a latitude, a URL, an HTTP method and a status code
    // are left as Data until the user asks for them to be mapped).
    private void dataPlacement(final ToolCallContext context,
                               final String build,
                               final Map<String, Object> mapping,
                               final String version,
                               final Map<String, Object> result) {
        final Map<String, Object> placement;
        try {
            placement = DataPlacements.of(mapping, eventVersions.eventSchema(context, build, version));
        } catch (final ToolRefusal e) {
            return;
        }
        if (placement.isEmpty()) {
            return;
        }
        result.put("data_placement", placement);
        final List<Object> notes = new ArrayList<>(JsonValues.listOrEmpty(result.get("notes")));
        notes.add(DATA_PLACEMENT_NOTE);
        result.put("notes", notes);
    }

    // Each problem's first sentence: build_translation_xslt gives them whole, and the draft's notes say the rest.
    private Map<String, Object> schemaCheck(final ToolCallContext context,
                                            final String build,
                                            final Map<String, Object> mapping,
                                            final String version) {
        final Map<String, Object> check = new LinkedHashMap<>();
        try {
            // Checked as the agent's choices will be: without the marks on times it must choose between.
            final XsltGenerator.Generated checked = XsltGenerator.generate(TranslationMapping.parse(
                            withoutChoices(mapping)),
                    eventVersions.eventSchema(context, build, version), version);
            check.put("ok", checked.ok());
            check.put("problems", MappingCompaction.grouped(checked.problems()).stream()
                    .map(DraftTranslationMappingTool::firstSentence)
                    .toList());
            if (checked.problems().stream().anyMatch(p -> p.contains(" needs one of ")
                                                          || p.contains("is required by the schema"))) {
                // What a rule's element still needs is said at the draft, not found by a
                // refused build.
                check.put("unfilled", "Some rules' action elements need parts the draft couldn't fill (problems "
                                      + "says which): fill each before build_translation_xslt. The user or object "
                                      + "an event type acts on goes in its affected and affected_as "
                                      + "(catalogue_event_types), or straight into the rule's fields.");
            }
            final List<String> warnings = MappingCompaction.grouped(checked.warnings());
            check.put("warnings", warnings.subList(0, Math.min(6, warnings.size())));
        } catch (final ToolRefusal e) {
            check.put("ok", null);
            check.put("note", e.getMessage());
        }
        return check;
    }

    // What the sample's records hold in each record field, as the mapping reads them (the build's Data Splitter, else
    // the draft's): read once, when the EventSource form first asks (a required element's fallback is asked where the
    // sample shows its source isn't always filled).
    private static EventSourceForm.SampleFill sampleFill(final Map<String, String> samples,
                                                         final SplitterSpec splitter,
                                                         final Map<String, Object> result,
                                                         final Map<String, Object> mapping) {
        return SampleFills.readOnce(() -> SampleFills.records(TranslationMapping.parse(withoutChoices(mapping)),
                List.copyOf(samples.values()), readWith(splitter, result)));
    }

    // The Data Splitter spec the sample's records are read with: the build's, else the draft's, else none.
    @SuppressWarnings("unchecked")
    private static SplitterSpec readWith(final SplitterSpec splitter, final Map<String, Object> result) {
        if (splitter != null) {
            return splitter;
        }
        return result.get("splitter") instanceof final Map<?, ?> drafted
                ? SplitterSpec.fromMap((Map<String, ?>) drafted)
                : null;
    }

    // Each rule's fill over the sample records it takes ([RuleFill]), as the mapping reads them: the build's Data
    // Splitter, else the draft's.
    private static void ruleFill(final Map<String, String> samples,
                                 final SplitterSpec splitter,
                                 final Map<String, Object> result,
                                 final Map<String, Object> mapping) {
        try {
            final TranslationMapping parsed = TranslationMapping.parse(withoutChoices(mapping));
            final List<String> lines = RuleFill.lines(SampleFills.records(parsed, List.copyOf(samples.values()),
                    readWith(splitter, result)));
            if (!lines.isEmpty()) {
                result.put(RuleFill.KEY, lines);
            }
        } catch (final RuntimeException e) {
            // Only the fill goes unsaid: never fail the draft over it.
            LOGGER.debug(() -> LogUtil.message("Rule fill not counted: {}", e.getMessage()));
        }
    }

    // The codes the catalogue recognises records by within a text that no event of them holds (a vendor header left
    // unread), said at the draft as build_translation_xslt will refuse the mapping for them.
    private static void matchTextHeld(final Map<String, String> samples,
                                      final SplitterSpec splitter,
                                      final Map<String, Object> result,
                                      final Map<String, Object> mapping,
                                      final Catalogue catalogue,
                                      final SourceTypeScope scope) {
        if (catalogue == null) {
            return;
        }
        try {
            final List<String> problems = MatchTextHeld.problems(SampleFills.records(TranslationMapping.parse(
                    withoutChoices(mapping)), List.copyOf(samples.values()), readWith(splitter, result)), catalogue,
                    scope);
            if (!problems.isEmpty()) {
                result.put(MatchTextHeld.KEY, problems.stream()
                        .map(problem -> problem + " (build_translation_xslt refuses the mapping until then)")
                        .toList());
            }
        } catch (final RuntimeException e) {
            // Said at the build instead: never fail the draft over it.
            LOGGER.debug(() -> LogUtil.message("Match text not checked: {}", e.getMessage()));
        }
    }

    /// The problem's own first sentence is never cut: eight rules' names could fill a 200-character cut, and
    /// "Event/EventSource/Device is required by the schema; map it" be lost. A long rule list is shortened to its first
    /// names and how many more instead.
    ///
    /// @param text A problem, perhaps led by the rules it is for (`[rule1, rule2] ...`).
    /// @return Its first sentence, with a rule list over four names shortened to the first three and "and N more".
    static String firstSentence(final String text) {
        final Matcher ruled = RULES_FIRST.matcher(text);
        if (!ruled.matches()) {
            return SENTENCE_END.split(text, 2)[0];
        }
        final List<String> rules = List.of(ruled.group(1).split(", "));
        final String shownRules = rules.size() <= MAX_RULES_SHOWN + 1
                ? ruled.group(1)
                : String.join(", ", rules.subList(0, MAX_RULES_SHOWN)) + " and "
                  + (rules.size() - MAX_RULES_SHOWN) + " more";
        return "[" + shownRules + "] " + SENTENCE_END.split(ruled.group(2), 2)[0];
    }


    // --------------------------------------------------------------------------------


    // The System/Name (one name, or a map of each variant's or source type's) and Environment the draft writes, and
    // whether each is the agent's word, given now and not yet the user's (pre-selected in the forms).
    private record SystemGiven(Object systemName,
                               String environment,
                               boolean nameUnconfirmed,
                               boolean environmentUnconfirmed) {

    }
}
