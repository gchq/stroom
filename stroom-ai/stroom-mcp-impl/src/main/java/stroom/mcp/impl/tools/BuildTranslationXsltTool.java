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

import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.AiChatRunManager;
import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.CallProgress;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.LargeResults;
import stroom.ai.impl.tools.NeedsShowing;
import stroom.ai.impl.tools.ToolArgs;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.CatalogueFromMapping;
import stroom.ai.impl.tools.catalogue.WrittenFieldNameNotes;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.draft.CutHeldDrops;
import stroom.ai.impl.tools.draft.CutSourceTypes;
import stroom.ai.impl.tools.draft.DraftMapping;
import stroom.ai.impl.tools.draft.LocalCheck;
import stroom.ai.impl.tools.draft.SnapshotChanges;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.fielddoc.EventFieldDocs;
import stroom.ai.impl.tools.fielddoc.FieldDocs;
import stroom.ai.impl.tools.generation.DataNames;
import stroom.ai.impl.tools.generation.DumpMode;
import stroom.ai.impl.tools.generation.EventRule;
import stroom.ai.impl.tools.generation.FieldMapping;
import stroom.ai.impl.tools.generation.ImportClosure;
import stroom.ai.impl.tools.generation.MappingChanges;
import stroom.ai.impl.tools.generation.MappingCompaction;
import stroom.ai.impl.tools.generation.MappingFacts;
import stroom.ai.impl.tools.generation.MappingValidationException;
import stroom.ai.impl.tools.generation.SeenSourceTypes;
import stroom.ai.impl.tools.generation.SharedFunctions;
import stroom.ai.impl.tools.generation.SharedTemplate;
import stroom.ai.impl.tools.generation.SourceTypeModule;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.generation.XmlElement;
import stroom.ai.impl.tools.generation.XsltGenerator;
import stroom.ai.impl.tools.instructions.AgentInstructions;
import stroom.ai.impl.tools.instructions.InstructionRules;
import stroom.ai.impl.tools.instructions.InstructionRules.RequiredImport;
import stroom.ai.impl.tools.sample.HeldText;
import stroom.ai.impl.tools.sample.Placeholders;
import stroom.ai.impl.tools.sample.SampleTexts;
import stroom.ai.impl.tools.sample.SourceTypeRegistry;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.SplitterDryRun;
import stroom.ai.impl.tools.sample.SplitterSpec;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.time.UserTimeZones;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.HeldSchemas;
import stroom.ai.impl.workspace.PatternTimeoutException;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiToolCategory;
import stroom.pipeline.shared.XsltDoc;
import stroom.security.shared.AppPermission;
import stroom.security.shared.DocumentPermission;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/// `build_translation_xslt` - writes the event-logging translation XSLT from a field mapping instead of by hand, and
/// with build and name (or uuid) saves it with its mapping. The mapping is checked against the schema, compiled as
/// Stroom compiles it, and checked against the sample; rules kept as Unknown are agreed with the user, as is splitting
/// the domain off a user's Id whose values carry one ([DomainSplits]); an edit made by hand in Stroom since the tools
/// saved the XSLT is kept ([HandEditGate]).
class BuildTranslationXsltTool extends AbstractBuiltInTool {

    /// How the warning saying which old/new lists were written per property in the snapshots starts.
    static final String SNAPSHOT_CHANGES = "Old/new lists written as a Data per property in each Update snapshot "
                                           + "(as the change form writes them, whatever the mapping said; the mapping "
                                           + "kept says so): ";

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(BuildTranslationXsltTool.class);
    // The XSLT's switch for logging fields no rule reads (XsltGenerator.LOG_UNMAPPED), as an element's start tag; a
    // source type group's prefixed with its mode.
    private static final Pattern LOG_UNMAPPED_VARIABLE = Pattern.compile(
            "<xsl:variable\\b[^>]*\\bname=[\"'](?:[\\w.-]+_)?" + XsltGenerator.LOG_UNMAPPED + "[\"'][^>]*>");
    /// The key of the mark of the users' Ids that carry a domain shown before their form ([ShownAgain#showFirst]).
    static final String DOMAIN_SHOWN = "domain_split_shown";
    static final String MAPPING_ARG = "mapping";
    static final String SCHEMA_VERSION_ARG = "schema_version";
    static final String FEEDS_ARG = "feeds";
    static final String PIPELINE_UUID_ARG = "pipeline_uuid";
    static final String STREAM_IDS_ARG = "stream_ids";
    static final String MAX_RECORDS_ARG = "max_records";
    static final String FIELD_MAPPING_ARG = "field_mapping";
    static final String SAMPLE_ARG = "sample";
    static final String SPLITTER_ARG = "splitter";
    static final String BUILD_ARG = "build";
    static final String NAME_ARG = "name";
    static final String UUID_ARG = "uuid";
    static final String INCLUDE_XSLT_ARG = "include_xslt";
    static final String REVIEWED_ARG = "reviewed";
    static final String CHANGE_ARG = "change";
    static final String CHANGES_ARG = "changes";
    static final String DISCARD_HAND_EDIT_ARG = "discard_hand_edit";
    static final String HAND_EDIT_CHOICES_ARG = "hand_edit_choices";
    static final String GROUP_ARG = "group";
    static final String SOURCE_TYPES_ARG = "source_types";
    static final String OWN_OUTPUT_FEED_ARG = "own_output_feed";
    // The block of UnsavedChoices that keeps where a new group's Events go, by group.
    private static final String PLACEMENT_CHOSEN = "placement chosen";
    // The values naming another source type of the feed the user chose to keep, by path and value.
    private static final String OTHER_SOURCE_TYPES_KEPT = "other source types kept";
    static final String REFERENCES_ARG = "references";
    static final String DOMAIN_SPLIT_ARG = "domain_split";
    /// The argument giving an aggregated feed's own Generator, as the user said it in the chat.
    static final String FEED_GENERATOR_ARG = "feed_generator";
    // The user's answers about the feed's modules edited by hand, kept until the group is saved.
    private static final String MODULE_EDIT_CHOSEN = "module hand edit chosen";
    // How the changes held unsaved for an XSLT are said.
    private static final String HELD_UNSAVED = "Changes not saved are held for this XSLT: ";

    // The answers suggested when the mapping translates event types the user confirmed otherwise.
    private static final String KEEP_CHANGE = "Keep the mapping's change";
    private static final String FOLLOW_CONFIRMED = "Follow what I confirmed";
    // The result's key for the plain-words explanation of required elements left out when their fields are empty.
    static final String REQUIRED_EXPLAINED = "required_left_out_explained";
    // The block the user's answer to that form is kept in for the session, by the form's id (its review_id).
    private static final String CONFIRMED_ANSWERED = "confirmed event types answered";
    // The most characters of the user's words quoted back to them in a form.
    private static final int MOST_WORDS_QUOTED = 300;
    private static final int DEFAULT_RECORDS = 50;
    private static final int MAX_RECORDS = 1000;
    // The most of the build's own sample streams a save given neither sample nor stream_ids is checked against.
    private static final int MOST_BUILD_SAMPLE_STREAMS = 5;

    private final TranslationDocs translationDocs;
    private final TranslationBuilds builds;
    private final EventVersions eventVersions;
    private final RequiredImports requiredImports;
    private final Consent consent;
    private final SampleStreamTexts sampleStreamTexts;
    private final PipelineStepping stepping;
    private final AgentInstructions agentInstructions;
    private final Provider<AiAuditLog> auditLogProvider;
    private final CurrentTranslations currentTranslations;
    private final SourceTypeGroups groups;
    private final LookupKeyCounts lookupKeyCounts;
    private final BuildPlan plan;
    private final Clock clock;
    // Asks the required EventSource values the mapping leaves without one, in the draft's form.
    private final EventSourceCheck eventSource;
    // The build records: the user's choice for long JSON string values (where processing cuts them); none in tests
    // that make the tool themselves.
    private Provider<BuildRecords> buildRecords;
    // Keeps the catalogue a saved translation follows; none in tests that make the tool themselves.
    private Provider<InputDigests> inputDigests;
    // Records the translation's rules kept as Unknown in the build's catalogue; none in tests that make the tool
    // themselves.
    private Provider<CatalogueNotes> catalogueNotes;
    // Finds the filters outside the build that would take a group's Events in its feed; none in tests that make the
    // tool themselves.
    private Provider<LegacyFilters> legacyFilters;

    @Inject
    BuildTranslationXsltTool(final TranslationDocs translationDocs,
                             final TranslationBuilds builds,
                             final EventVersions eventVersions,
                             final RequiredImports requiredImports,
                             final Consent consent,
                             final SampleStreamTexts sampleStreamTexts,
                             final PipelineStepping stepping,
                             final AgentInstructions agentInstructions,
                             final Provider<AiAuditLog> auditLogProvider,
                             final CurrentTranslations currentTranslations,
                             final SourceTypeGroups groups,
                             final LookupKeyCounts lookupKeyCounts,
                             final BuildPlan plan) {
        this(translationDocs, builds, eventVersions, requiredImports, consent, sampleStreamTexts, stepping,
                agentInstructions, auditLogProvider, currentTranslations, groups, lookupKeyCounts, plan,
                Clock.systemUTC());
    }

    /// As the injected constructor, with the clock the sample check's time is read against, for tests.
    BuildTranslationXsltTool(final TranslationDocs translationDocs,
                             final TranslationBuilds builds,
                             final EventVersions eventVersions,
                             final RequiredImports requiredImports,
                             final Consent consent,
                             final SampleStreamTexts sampleStreamTexts,
                             final PipelineStepping stepping,
                             final AgentInstructions agentInstructions,
                             final Provider<AiAuditLog> auditLogProvider,
                             final CurrentTranslations currentTranslations,
                             final SourceTypeGroups groups,
                             final LookupKeyCounts lookupKeyCounts,
                             final BuildPlan plan,
                             final Clock clock) {
        super(ToolName.BUILD_TRANSLATION_XSLT);
        this.translationDocs = translationDocs;
        this.builds = builds;
        this.eventVersions = eventVersions;
        this.requiredImports = requiredImports;
        this.consent = consent;
        this.sampleStreamTexts = sampleStreamTexts;
        this.stepping = stepping;
        this.agentInstructions = agentInstructions;
        this.auditLogProvider = auditLogProvider;
        this.currentTranslations = currentTranslations;
        this.groups = groups;
        this.lookupKeyCounts = lookupKeyCounts;
        this.plan = plan;
        this.clock = clock;
        this.eventSource = new EventSourceCheck(consent, groups::records);
    }

    /// The build records (set by injection; none in tests that make the tool themselves): where processing cuts a
    /// build's long JSON string values, by the user's choice, which the check of its drop rules follows.
    ///
    /// @param buildRecords The build records.
    @Inject
    void setBuildRecords(final Provider<BuildRecords> buildRecords) {
        this.buildRecords = buildRecords;
    }

    /// Where the catalogue a saved translation follows is kept (set by injection; none in tests that make the tool
    /// themselves), so the plan reopens the translation once the catalogue is confirmed again with other content
    /// ([InputDigests]).
    ///
    /// @param inputDigests Keeps the inputs' digests.
    @Inject
    void setInputDigests(final Provider<InputDigests> inputDigests) {
        this.inputDigests = inputDigests;
    }

    /// Where the build's catalogue is kept (set by injection; none in tests that make the tool themselves), so the
    /// translation's rules kept as Unknown on purpose are recorded in it when it is saved.
    ///
    /// @param catalogueNotes The build's catalogue in its source notes.
    @Inject
    void setCatalogueNotes(final Provider<CatalogueNotes> catalogueNotes) {
        this.catalogueNotes = catalogueNotes;
    }

    /// @param legacyFilters Finds the filters outside the build that would take a new group's Events written into
    ///                      its feed: said above the form asking where they go, never changed.
    @Inject
    void setLegacyFilters(final Provider<LegacyFilters> legacyFilters) {
        this.legacyFilters = legacyFilters;
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.CONTENT;
    }

    @Override
    public boolean isReadOnly() {
        // With build and name, or uuid, it saves the XSLT.
        return false;
    }

    @Override
    public boolean changesOnlyItsBuild() {
        // Through WriteGuard, only what is in the build's folder.
        return true;
    }

    @Override
    public boolean isReadOnly(final ToolCall call) {
        // Without them nothing is saved: the code comes back.
        return stringArg(call, BUILD_ARG) == null && stringArg(call, UUID_ARG) == null;
    }

    @Override
    public boolean hasReadOnlyCalls() {
        return true;
    }

    @Override
    public boolean usesRunSlot() {
        // It checks the mapping against the whole sample, and may step it.
        return true;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .checksDocuments(DocumentPermission.VIEW, DocumentPermission.EDIT)
                .unlockedBy(AppPermission.VIEW_DATA_PERMISSION)
                .note("The XSLT is saved in the build folder, or changed, as the user, who needs Create there and "
                      + "Edit on it; sample streams are read as the user (View Data and View on their feeds), and "
                      + "the field mapping preview steps the pipeline (Stepping).")
                .build();
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder(toolName())
                .description(BuildPlan.onboardingLabel(ToolName.BUILD_TRANSLATION_XSLT.id())
                             + "Write the event-logging translation XSLT from a field mapping instead of by hand. "
                             + "Give the input kind (data_splitter, json or xml), fields every event shares (time, "
                             + "System, Device...), and one rule per way of recognising each event type, with its "
                             + "conditions and fields. "
                             + "Text fields that hold several values (a message string with a time, user and "
                             + "action) are parsed by the mapping's extract list, not a function: entries {field, "
                             + "regex, names}, whose regex groups become fields named by names, used then like any "
                             + "input field (by field=, never $name in an xpath); no substring-before/after chains. "
                             + "TypeId names the event type: in the format the standing instructions set for "
                             + "TypeIds, where they set one; else join (fields' values joined, e.g. join: [event, "
                             + "action] for User-Login) the fields that tell the event types apart. "
                             + "An input with several values (a JSON array, a tokenize()) writes one element per "
                             + "value with repeat: true; Data entries are written in a named Data with data_parent "
                             + "(data_parent 'links', data_name 'link', repeat: <Data Name=\"links\"><Data "
                             + "Name=\"link\" Value=\"...\"/>...</Data>). An element written once per item with "
                             + "fields of its own (each recipient a User with Id and Domain) is a group: {path: "
                             + "EventDetail/Send/Destination/User, for_each: {split: recipients, on: ','}, as: "
                             + "recipient, fields: [{path: Id, item: true, transform: strip_domain}, {path: Domain, "
                             + "item: true, transform: domain}]}; for_each also takes {array: <field>} and {zip: "
                             + "{name: field, ...}} (stroom://guide/mapping). "
                             + "JSON held in a string is read with an xpath using json-to-xml(). An xpath reads "
                             + "from the record (.//x, not //x: processing reads a stream's records as one "
                             + "document). Paths are checked against the schema: unknown paths come back with "
                             + "suggestions, constants are checked against allowed values, and elements are "
                             + "written in schema order with empty inputs left out; the XSLT is compiled, and one "
                             + "that doesn't compile is not saved. Fix any problems and call again with changes= "
                             + "only the rules or entries that change, not the whole mapping. With build and name "
                             + "(or uuid, to replace the XSLT saved before) the XSLT is saved with its mapping and "
                             + "the document comes back instead of the code, so step_sample steps it as saved; "
                             + "without them nothing is saved and the code comes back. Before saving, a user's Id "
                             + "whose sample values carry a domain (DOMAIN\\user, user@domain) is put to the user: "
                             + "split (the account name in the Id, the domain in the Domain beside it) or kept as "
                             + "is; changes_applied says what a split changed. The standing instructions "
                             + "(AGENTS docs) that apply come back with the result: check the mapping follows "
                             + "them, and set mapping.style from any XSLT style section in them (naming, "
                             + "variables, xsl:maps). With pipeline_uuid and stream_ids it also returns "
                             + "field_mapping, the Field mapping section of the pipeline's documentation, to read "
                             + "before writing it; the saved doc's section is generated by write_documentation "
                             + "itself from the mapping kept with the XSLT, stepped over the sample streams. "
                             + "An aggregated feed (a source type registry, record_source_types): a build makes "
                             + "one source type group, the one its scope names (group and source_types default to "
                             + "it; another group is refused, the next group being a later build's): "
                             + "the XSLT of a pipeline of its own, translating its source types' records (the "
                             + "registry's rows tried in order) in a mode of its own and passing over the rest, "
                             + "counted; it imports the feed's common module ('<feed> - Common': EventTime, System, "
                             + "Generator, Device from the wrapper's fields and the site's shared calls, made from "
                             + "this mapping's common entries for the first group, its parts called by every group; "
                             + "a rule mapping one of those elements itself writes its own), which imports the "
                             + "helpers ('<feed> - Helpers'). With build, the registry's rows are set translated. Each "
                             + "group has a pipeline of its own ('<feed> <group>', made by create_pipeline group=); "
                             + "for a new group a form asks where its Events go (the feed's Events, or an output "
                             + "feed of its own); a change to a group whose pipeline is promoted is saved in a "
                             + "new version of its XSLT, nothing asked (copy_pipeline then makes the pipeline's "
                             + "new version); group.group_next says what follows. A later build changing the "
                             + "common module or the helpers works on working copies of them, imported by the "
                             + "build's own modules. The stepping tools "
                             + "step an unsaved group as draft code for its pipeline's XSLT element, as any "
                             + "translation.")
                .parameters(ObjectSchema.builder()
                        .addProperty(MAPPING_ARG, TranslationArgs.object(
                                "The translation mapping: {input, common: [{path, field|value|...}], events: [{name, "
                                + "when, fields}]}. Start from draft_translation_mapping and edit it. A field "
                                + "inventory is not a mapping. To fix one already sent, give changes instead. "
                                + "Leave both out, with uuid=, to regenerate a saved XSLT from the mapping kept "
                                + "with it (as the generator now writes it: its current style defaults); never "
                                + "send a kept mapping back whole."))
                        .addStringProperty(SCHEMA_VERSION_ARG, "Event-logging version the translation writes: "
                                                               + "the one the user chose (as "
                                                               + "draft_translation_mapping returned it). Left out: "
                                                               + "a saved XSLT's own, else the user is asked which "
                                                               + "of the versions this Stroom holds (the newest "
                                                               + "recommended). Where it holds the version in more "
                                                               + "than one XML schema document, the UUID of the one "
                                                               + "the user chose."
                                                               + " Where it also holds the environment's fork of the "
                                                               + "event-logging schema, the schema is settled first, "
                                                               + "by namespace (event-logging:3 or the fork's), as "
                                                               + "a fork's versions are its own: give the namespace "
                                                               + "chosen (or a fork document's UUID); a version "
                                                               + "alone is read within it.")
                        .addProperty(FEEDS_ARG, stringArraySchema("Feeds the translation is for, so the standing "
                                                                  + "instructions for their folders are included."))
                        .addStringProperty(PIPELINE_UUID_ARG, "Only with field_mapping=true: the pipeline to step "
                                                              + "the generated XSLT through (nothing is saved). "
                                                              + "Without field_mapping it is not stepped.")
                        .addProperty(STREAM_IDS_ARG, streamIdsSchema("The sample streams: the mapping is checked "
                                                                     + "against them (when no sample text is "
                                                                     + "given, so the text need not be sent "
                                                                     + "again), and with pipeline_uuid stepped for "
                                                                     + "field_mapping."))
                        .addIntegerProperty(MAX_RECORDS_ARG, "Records to step for field_mapping (1 to 1000; "
                                                             + "default 50).")
                        .addBooleanProperty(FIELD_MAPPING_ARG, "Step pipeline_uuid over stream_ids for a preview of "
                                                               + "the Field mapping section (the values the events "
                                                               + "get). Slow: a Stroom step per record. Once at "
                                                               + "most, when the mapping is settled; never while "
                                                               + "fixing it. write_documentation makes the section "
                                                               + "itself.")
                        .addProperty(SAMPLE_ARG, stringArraySchema("The raw sample, or a list of sample files, to "
                                                                   + "check the mapping against before stepping: "
                                                                   + "fields no record has, and time formats the "
                                                                   + "values do not fit. For data_splitter input "
                                                                   + "the build's Data Splitter reads it, or give "
                                                                   + "splitter."))
                        .addProperty(SPLITTER_ARG, TranslationArgs.object("The Data Splitter spec "
                                                                          + "(build_data_splitter) that parses the "
                                                                          + "sample, for the check. Leave it out "
                                                                          + "when the build has its Data Splitter: "
                                                                          + "the check reads the sample with it, as "
                                                                          + "processing does."))
                        .addStringProperty(BUILD_ARG, "Save the XSLT in this build, with the mapping kept with it, "
                                                      + "and return the document instead of the code: the XSLT "
                                                      + "never has to pass through you. With name for a new XSLT.")
                        .addStringProperty(NAME_ARG, "With build: the new XSLT's name, following the environment's "
                                                     + "naming. A source type group's new XSLT is named for the "
                                                     + "group, as its pipeline is ('<feed> <group>', with ' V1.0' "
                                                     + "where neither has a version), whatever is given here.")
                        .addStringProperty(UUID_ARG, "Replace an XSLT the agent created (the one an earlier call "
                                                     + "saved) with the code generated now; build is then not "
                                                     + "needed.")
                        .addBooleanProperty(INCLUDE_XSLT_ARG, "Also return the code (to read it). Left out: its size, "
                                                              + "and when not saved, its workspace path.")
                        .addStringProperty(REVIEWED_ARG, "Only without forms: the review_id of a needs_review "
                                                         + "reply, once its show_user (the records to translate as "
                                                         + "Unknown, or the confirmed event types translated "
                                                         + "otherwise) is shown to the user and they agree. Not "
                                                         + "true: what changes gets a new id. Where forms can be "
                                                         + "shown, the call shows them right above its form "
                                                         + "itself.")
                        .addStringProperty(CHANGE_ARG, TranslationArgs.CHANGE)
                        .addProperty(CHANGES_ARG, TranslationArgs.object(
                                "Instead of mapping, to fix one: only what changes, merged into the mapping last "
                                + "sent for this XSLT (the same uuid, or build and name; else the one saved with "
                                + "it; else, for a build and name not saved yet, the build's latest draft from "
                                + "draft_translation_mapping, in any session of yours). events: rules by name, a "
                                + "new one added whole; for a rule already there, each key given replaces its own, "
                                + "and its fields change entry by entry: each entry replaces the rule's entry with "
                                + "that path (and data_name), or is added; \"replace\": true replaces the rule "
                                + "whole. common: "
                                + "entries, each replacing the one with that path (and data_name). {name or path, "
                                + "\"remove\": true} removes a rule or an entry; any other key replaces it. Send "
                                + "only the entries that change, never the whole rule again."))
                        .addBooleanProperty(DISCARD_HAND_EDIT_ARG, "Save over an edit made by hand in Stroom's "
                                                                   + "editor since the server saved the XSLT, though "
                                                                   + "the new code undoes it. Only when the user has "
                                                                   + "said to drop their edit: a save that would "
                                                                   + "undo one is refused, saying what it changed, "
                                                                   + "so it can be carried into the mapping "
                                                                   + "(rebuild_mapping) instead.")
                        .addProperty(HAND_EDIT_CHOICES_ARG, TranslationArgs.object(
                                TranslationArgs.GROUP_HAND_EDIT_CHOICES))
                        .addStringProperty(GROUP_ARG, "An aggregated feed's source type group to build, by name "
                                                      + "(e.g. 'PEGA security'): the XSLT is the group's, the "
                                                      + "XSLT of its own pipeline. Needs the build's "
                                                      + "source type registry. Default the group the build's "
                                                      + "scope names: a build makes one group, and another name "
                                                      + "is refused (the next group is a later build's). A saved "
                                                      + "group's uuid alone regenerates it as a group.")
                        .addProperty(SOURCE_TYPES_ARG, stringArraySchema("For a group: the registry's source types "
                                                                         + "it translates; default the build's "
                                                                         + "scope's, with those the group "
                                                                         + "translates already; given, it "
                                                                         + "holds every one the scope puts in "
                                                                         + "the group."))
                        .addBooleanProperty(OWN_OUTPUT_FEED_ARG, "With group, only where no form can be shown (or "
                                                                 + "the reply says its form couldn't be), for "
                                                                 + "a new group: true when the user wants its "
                                                                 + "Events in an output feed of its own, false for "
                                                                 + "the same feed. Otherwise asked in a form.")
                        .addStringProperty(FEED_GENERATOR_ARG, "With group, only where no form can be shown: the "
                                                               + "feed's own EventSource/Generator as the user "
                                                               + "gave it in the chat, when the result asks for "
                                                               + "it.")
                        .addProperty(EventSourceForm.CHOICES_ARG, TranslationArgs.object("As "
                                                                          + ToolName.DRAFT_TRANSLATION_MAPPING.id()
                                                                          + " takes it: only where no form can "
                                                                          + "be shown or the user answered in "
                                                                          + "the chat; before a required "
                                                                          + "value's form was shown, only "
                                                                          + "pre-selected in it."))
                        .addEnumProperty(DOMAIN_SPLIT_ARG, List.of(DomainSplits.SPLIT, DomainSplits.KEEP),
                                "Only on the user's word in the chat: split the domain off users' Ids, or keep them "
                                + "whole. The latest word, over an answer kept with the XSLT or the feed's groups'.")
                        .addProperty(REFERENCES_ARG, CreatePipelineTool.referencesSchema("With group: the reference "
                                                                                        + "data the group's lookups "
                                                                                        + "read (find_reference_"
                                                                                        + "data), kept in the "
                                                                                        + "registry; the pipeline "
                                                                                        + "running the group loads "
                                                                                        + "every group's (set by "
                                                                                        + "create_pipeline, and at "
                                                                                        + "promotion)."))
                        .build())
                .build();
    }

    @Override
    public ToolResult execute(final ToolCall call, final ToolCallContext context) {
        try {
            // Field separators read as the sentinels the build recorded (one per build).
            final Map<String, Object> result = new LinkedHashMap<>(SeparatorSentinels.reading(buildRecords,
                    SeparatorSentinels.buildOf(stringArg(call, BUILD_ARG), plan.currentBuild(context)),
                    () -> build(call, context)));
            // A client outside Stroom takes only so much of a result; Stroom AI's chat keeps a large result itself,
            // and gives its model the outline in the result's stub.
            final String key = LargeResults.keyOf(stringArg(call, BUILD_ARG), stringArg(call, NAME_ARG));
            xsltInWorkspace(call, context, key, result);
            final Map<String, Object> chatOutline = LargeResults.forCaller(context.caller(), result,
                    (caller, said, limit) -> {
                        // Each rule's Data counted first, then the rest outlined if still too large.
                        final boolean trimmed = BuiltRulesTrim.trimIfLarge(caller, said, limit);
                        return BuiltRulesTrim.outlineIfLarge(caller, context.workspace(), key, said, limit)
                               || trimmed;
                    });
            return JsonResults.of(result).withChatOutline(chatOutline);
        } catch (final ToolRefusal e) {
            return JsonResults.refused(e);
        } catch (final PatternTimeoutException e) {
            // A pattern of the agent's took too long on the sample: saying so is the answer, not a fault.
            return JsonResults.refused(e.getMessage());
        }
    }

    // An unsaved XSLT given by its size and its path in the session's workspace, not whole, unless asked for
    // (include_xslt): otherwise the whole XSLT is returned on each call that doesn't save, and most results are spilled
    // by the client to a file. Without a workspace (or one it can't be written to), it stays whole.
    private static void xsltInWorkspace(final ToolCall call,
                                        final ToolCallContext context,
                                        final String key,
                                        final Map<String, Object> result) {
        if (!(result.get("xslt") instanceof final String xslt) || ToolArgs.flag(call, INCLUDE_XSLT_ARG)
            || context.workspace().isEmpty()) {
            return;
        }
        final String path = LargeResults.FOLDER + ToolName.BUILD_TRANSLATION_XSLT.id() + "/" + LargeResults.plain(key)
                + ".xsl";
        try {
            context.workspace().get().write(WorkspacePath.parse(path), xslt, null);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("The XSLT wasn't saved to {}: {}", path, e.getMessage()), e);
            return;
        }
        result.remove("xslt");
        result.put("xslt_chars", xslt.length());
        result.put("xslt_path", path);
    }

    private Map<String, Object> build(final ToolCall call, final ToolCallContext context) {
        final Request request = Request.of(call, this);
        final Build b = new Build(request);
        try {
            return built(call, context, b);
        } catch (final AiChatRunManager.WaitingForUserException | NeedsShowing e) {
            // In the chat a form stops the call, which is made again with the answer and merges its changes again: kept
            // now, they would be merged twice ("changes.common removes 'EventDetail/Purpose', which the mapping does
            // not have", and the user's answer in the form lost with the call). So too a detail shown first over /mcp,
            // its form on the call made again.
            b.sent = null;
            throw e;
        } catch (final ToolRefusal e) {
            throw withChangesKept(withEventSourceSaid(e, b), b);
        } catch (final PatternTimeoutException e) {
            // A pattern of the agent's took too long on the sample: refused, as any refusal, saying what is kept.
            throw withChangesKept(new ToolRefusal(e.getMessage()), b);
        } finally {
            // Only a mapping that parses: otherwise changes that leave an entry with no source are refused, yet kept as
            // the mapping later changes merge into, so the agent's next changes (written against the mapping before
            // them) are refused as removing what "the mapping does not have".
            if (b.sent != null && b.mapping != null) {
                if (b.saved == null) {
                    // Nothing saved: its changes are what a call naming the XSLT alone starts from next.
                    SentMappings.rememberUnsaved(context, b.choicesTarget(), b.sent);
                } else {
                    SentMappings.remember(context, b.choicesTarget(), b.sent);
                }
            }
        }
    }

    // The forms come before the sample check where they can: the check of a large sample takes a minute or more (61 s
    // on 1,000 records), and a client may give up on a call after a time with nothing sent on it (Claude Code: 60 s,
    // the clock reset by a form or by progress). So:
    // - before the check: the event-logging version (settleVersion) and, for a save of a new source type group to a
    //   client that shows forms, where its Events go (placement; kept for the next call should this one save
    //   nothing);
    // - after it, as they ask about what it found: the domain split of Ids (splitDomains: the domain-qualified Ids
    //   the sample holds), the stand-ins for none (leavePlaceholdersOut: the values found), the confirmed event
    //   types translated otherwise (agreeConfirmedChanged: the check's lost ones) and the rules kept as Unknown
    //   (agreeUnknown: the records the check found they catch); and those of the save itself (a hand edit's
    //   fields, DNS lookups), on the code as the answers above leave it;
    // - while the check runs, the client is told it is still going, every few seconds (CallProgress.whileWorking),
    //   so nothing is silent for long.
    private Map<String, Object> built(final ToolCall call, final ToolCallContext context, final Build b) {
        final Request request = b.request;
        if (request.build() != null || request.uuid() != null) {
            // A save: refused first, whatever the mapping, while the build's catch-all is unconfirmed.
            refuseUnconfirmedCatchAll(buildOf(request));
        }
        // Nor over an XSLT the build's start keeps as it is (described in place, or a copy not read back yet).
        translationDocs.refuseByStart(request.build(), request.uuid());
        if (request.build() != null || request.uuid() != null) {
            // Nor into a build whose catalogue is to do, said after the gates of its start, which name their own step.
            final Optional<String> uncatalogued = plan.uncatalogued(buildOf(request));
            if (uncatalogued.isPresent()) {
                throw new ToolRefusal(uncatalogued.get());
            }
        }
        final Optional<Map<String, Object>> early = readMapping(context, b);
        if (early.isPresent()) {
            return early.get();
        }
        final Optional<Map<String, Object>> question = settleVersion(call, context, b);
        if (question.isPresent()) {
            return question.get();
        }
        keepUnmappedLoggingOff(b);
        final TranslationMapping asGiven = b.mapping;
        planGroup(call, context, b);
        // The required EventSource values the user hasn't given: asked before the generator's problems, which would
        // have the agent map a value of its own, then the group planned again with the answers.
        final Optional<Map<String, Object>> showing = settleEventSource(call, context, b, asGiven);
        if (showing.isPresent()) {
            return showing.get();
        }
        unsplitDomains(b);
        generate(context, b);
        if (!TranslationBuilds.problems(b.result).isEmpty()) {
            // Fast: what the schema says is wrong comes back before the sample is read and checked (rather than minutes
            // a call on a large sample, for a mapping that could not have generated anyway).
            sayEventSource(b);
            b.result.put("warnings", MappingCompaction.grouped(TranslationBuilds.warnings(b.result)));
            // The same problem in many rules said once, naming them, as the draft's are: problems are never outlined
            // (300 rules without EventSource/Device can give 511 problems, 48,000 characters).
            b.result.put("problems", MappingCompaction.grouped(TranslationBuilds.problems(b.result)));
            // Without what each rule writes, which is for a mapping that generates, so the problems come back whole
            // rather than in a file read in parts (otherwise 20-70 KB results each round, and their problems fixed a
            // part at a time).
            b.result.remove("events");
            b.result.put("sample_check", "not run: fix the problems first");
            b.result.put("hint", TranslationBuilds.fixHint(request.uuid(), request.build(), request.name())
                                 + " The sample is checked once they are fixed.");
            withChanges(b);
            return b.result;
        }
        askBeforeTheCheck(call, context, b);
        checkSample(context, b);
        final boolean snapshots = writeSnapshotChanges(b);
        final boolean split = splitDomains(call, context, b);
        if (b.domainShowing != null) {
            // The users' Ids that carry a domain shown first, for a client over /mcp; the form follows on the next
            // call, the same call made again, which merges its changes again: not kept now, as for a form that
            // stops the call.
            b.sent = null;
            return b.domainShowing;
        }
        final boolean leftOut = leavePlaceholdersOut(call, context, b);
        if (split || leftOut || snapshots) {
            // Changed as the user chose (or old/new lists written per property): generated and checked again, so
            // what is saved and said is the mapping as changed.
            generate(context, b);
            checkSample(context, b);
        }
        if (!b.snapshotChanges.isEmpty()) {
            TranslationBuilds.warnings(b.result).add(SNAPSHOT_CHANGES + String.join("; ", b.snapshotChanges) + ".");
        }
        dropAnswered(b);
        checkAgainstNotes(b);
        checkPlaceholders(b);
        checkOtherSourceTypes(call, context, b);
        warnBrokenProduction(b);
        checkLookups(b);
        jsonProperties(b);
        fieldMapping(context, b);
        final Optional<Map<String, Object>> round = save(call, context, b);
        if (round.isPresent()) {
            return withEventSourceSaid(round.get(), b);
        }
        withChanges(b);
        hint(b);
        final Map<String, Object> instructions = agentInstructions.applicableInstructions(context.session(),
                "Standing instructions read by the " + ToolName.BUILD_TRANSLATION_XSLT.id() + " tool",
                agentInstructions.targets(List.of(), List.of(), request.feeds(), List.of()));
        if (instructions.get("instructions") instanceof final List<?> applying && !applying.isEmpty()) {
            b.result.put("standing_instructions", applying);
            b.result.put("hint", b.result.get("hint") + " Check the mapping against standing_instructions (the "
                                 + "most specific last).");
        }
        sayEventSource(b);
        b.result.put("warnings", MappingCompaction.grouped(TranslationBuilds.warnings(b.result)));
        b.result.put("problems", MappingCompaction.grouped(TranslationBuilds.problems(b.result)));
        return b.result;
    }

    // What the EventSource check said of the user's answers not used (never dropped silently), or of rows left to ask
    // in the chat: a warning each, said once.
    private static void sayEventSource(final Build b) {
        final List<String> warnings = TranslationBuilds.warnings(b.result);
        b.eventSourceSaid.stream().distinct().filter(line -> !warnings.contains(line)).forEach(warnings::add);
    }

    // A refusal after the EventSource check, with what it said of the user's answers (never dropped silently): lost
    // with the call otherwise, where it was the call that gave them, or a form's.
    private static ToolRefusal withEventSourceSaid(final ToolRefusal refusal, final Build b) {
        final List<String> lines = b.eventSourceSaid.stream()
                .distinct()
                .filter(line -> !NullSafe.string(refusal.getMessage()).contains(line))
                .toList();
        if (lines.isEmpty()) {
            return refusal;
        }
        return new ToolRefusal(refusal.getMessage() + " Of the EventSource answers: " + String.join(" ", lines));
    }

    // A refusal of a mapping that parsed, kept unsaved all the same (build): what the next changes= apply to, as a
    // result that fails says it in next_changes_apply_to, and this call's changes kept in it, unless already said.
    private static ToolRefusal withChangesKept(final ToolRefusal refusal, final Build b) {
        if (b.sent == null || b.mapping == null || b.saved != null) {
            return refusal;
        }
        final String message = NullSafe.string(refusal.getMessage());
        final boolean listed = b.applied == null || b.applied.isEmpty() || message.contains(HELD_UNSAVED);
        return new ToolRefusal(message + (listed
                ? ""
                : " This call's changes are kept, not saved: " + String.join("; ", b.applied) + ".")
                               + " Next changes apply to: " + nextChangesBase(b.request,
                TranslationBuilds.ON_THE_DRAFT.equals(b.basedOn)));
    }

    // A question round after the EventSource check (a review, the user's answer to follow): what the check said of
    // the user's answers, in its warnings, as a result that saves says it.
    private static Map<String, Object> withEventSourceSaid(final Map<String, Object> round, final Build b) {
        if (b.eventSourceSaid.isEmpty()) {
            return round;
        }
        final List<String> warnings = new ArrayList<>(JsonValues.strings(round.get("warnings")));
        b.eventSourceSaid.stream().distinct().filter(line -> !warnings.contains(line)).forEach(warnings::add);
        final Map<String, Object> out = new LinkedHashMap<>(round);
        out.put("warnings", warnings);
        return out;
    }

    // The mapping to generate from: given whole, changes merged into the one sent or kept, or the one kept with
    // the XSLT. A list of fields given with a sample comes back as a draft instead.
    @SuppressWarnings("unchecked")
    private Optional<Map<String, Object>> readMapping(final ToolCallContext context, final Build b) {
        final Request request = b.request;
        Object given = request.mapping();
        if (request.changes() != null) {
            if (given != null) {
                throw new ToolRefusal("Give mapping (the whole one) or changes (only what changes), not both");
            }
            Object changes = request.changes();
            if (changes instanceof final String text) {
                try {
                    changes = ToolJson.loads(text);
                } catch (final ToolJson.JsonDecodeException e) {
                    throw ToolArgs.notJson("changes", ToolArgs.where(e), "pass it as an object. "
                                                                         + MappingProblems.ESCAPING);
                }
            }
            refuseStaleBase(context, request);
            b.baseUnsaved = SentMappings.unsaved(context, request.target()).isPresent();
            final TranslationBuilds.Base base = builds.mappingToChange(context, request.target(), keptFrom(request),
                    request.build(), savedName(request));
            b.basedOn = base.basedOn();
            b.fromAnEarlierSession = base.fromAnEarlierSession();
            if (changes instanceof final Map<?, ?> none && none.isEmpty()) {
                // Nothing to change: the mapping as it stands (a draft too large for a client outside Stroom to
                // take whole is built so, as drafted).
                given = base.mapping();
            } else {
                final MappingChanges.Applied applied = MappingChanges.applyChanges(base.mapping(), changes,
                        base.earlier());
                given = applied.merged();
                b.applied = applied.done();
            }
        } else if (given == null) {
            if (request.target().isEmpty()) {
                // The saved draft is the mapping itself (read back with jq ".mapping" it gives none): the refusal
                // says that changes={} builds the draft kept.
                throw new ToolRefusal("Give mapping (draft_translation_mapping drafts one), changes to fix the one "
                                      + "drafted or sent before (changes={} builds it as drafted), or uuid= a saved "
                                      + "XSLT alone to regenerate it from the mapping kept with it. A draft saved to "
                                      + "the workspace is the mapping itself: never read it back (with jq \".mapping\" "
                                      + "it gives none).");
            }
            // Regenerated from the mapping in hand, as the generator writes it now (rather than an agent asked to
            // restyle an XSLT sending its 1,400-line kept mapping back whole): the one sent last this session
            // (otherwise source_types given alone, after changes that were refused, take the saved mapping and lose the
            // rules they added), else the one kept with the XSLT, the build's working copy's for a promoted XSLT.
            final TranslationBuilds.Kept kept = builds.keptMapping(context, request.target(), keptFrom(request),
                    request.build(), savedName(request));
            given = kept.mapping();
            b.version = kept.schemaVersion();
            b.change = NullSafe.nonBlankStringElse(b.change, "Regenerated from its mapping");
        }
        if (given instanceof final String text) {
            try {
                given = ToolJson.loads(text);
            } catch (final ToolJson.JsonDecodeException e) {
                final String around = text.substring(Math.max(0, e.pos() - 30), Math.min(text.length(),
                        e.pos() + 30));
                throw ToolArgs.notJson("mapping", ToolArgs.where(e) + ", around `" + around + "`",
                        "pass the mapping as an object, not a string. " + MappingProblems.ESCAPING);
            }
        }
        final List<String> unknownKeys = new ArrayList<>();
        if (given instanceof final Map<?, ?> map) {
            // Kept as sent once the call ends (build).
            b.sent = (Map<String, Object>) map;
            final Set<String> keys = new TreeSet<>();
            map.keySet().forEach(key -> keys.add(String.valueOf(key)));
            keys.removeAll(MappingProblems.mappingKeys());
            unknownKeys.addAll(keys);
        }
        b.unknownKeys = unknownKeys;
        try {
            b.mapping = TranslationMapping.parse(given);
            return Optional.empty();
        } catch (final MappingValidationException e) {
            return Optional.of(refusedMapping(given, e, unknownKeys, request));
        }
    }

    // Changes to a saved XSLT whose mapping predates the build's catalogue or its latest draft: refused, nothing saved
    // (otherwise changes merge into the mapping saved before the catalogue was confirmed again, the redraft is never
    // sent, and the user's Generator and Device are lost).
    private void refuseStaleBase(final ToolCallContext context, final Request request) {
        final String uuid = request.uuid();
        final String build = uuid == null
                ? null
                : buildOf(request);
        if (build == null) {
            return;
        }
        String why = inputDigests == null
                ? null
                : inputDigests.get().changed(build, InputDigests.translation(uuid), null)
                        .map(changed -> "it was saved before " + changed.said())
                        .orElse(null);
        if (why == null) {
            final Optional<Instant> drafted = SentMappings.sentAt(context, SentMappings.DRAFT + build);
            final Optional<Instant> saved = builds.savedAt(uuid);
            if (drafted.isPresent() && saved.isPresent() && drafted.get().isAfter(saved.get())) {
                why = "draft_translation_mapping drafted the build's mapping again after it was saved";
            }
        }
        if (why != null) {
            throw new ToolRefusal("Nothing was saved: XSLT " + uuid + "'s mapping is out of date (" + why + "), so "
                                  + "changes= would go into the mapping saved before. Save the redraft whole: "
                                  + ToolName.BUILD_TRANSLATION_XSLT.id() + " uuid=" + uuid
                                  + " mapping=<the draft> (draft_translation_mapping build="
                                  + build + " makes it), with your changes carried into it or sent as changes= "
                                  + "after it is saved.");
        }
    }

    // The name the call's XSLT has in its build: the name given, else the group's. A source type group's XSLT is named
    // for the group's pipeline, whatever name is given, so where the build has no XSLT of the name given, the one the
    // registry names for the group is the call's.
    private String savedName(final Request request) {
        final String given = NullSafe.isNonBlankString(request.name())
                ? request.name()
                : request.group();
        if (request.uuid() != null || request.group() == null || !NullSafe.isNonBlankString(request.build())
            || groups.xsltNamed(request.build(), given).isPresent()) {
            return given;
        }
        return groups.groupXsltNameInBuild(request.build(), request.feeds(), request.group()).orElse(given);
    }

    // The XSLT whose kept mapping a call starts from: the build's working copy (or new version) of a promoted XSLT
    // given as uuid, which holds what the build changed of it; else the uuid given.
    private String keptFrom(final Request request) {
        if (request.uuid() == null || !NullSafe.isNonBlankString(request.build())) {
            return request.uuid();
        }
        return groups.buildCopyOf(request.build(), request.uuid()).orElse(request.uuid());
    }

    // A mapping that doesn't validate: a draft for a list of fields given with a sample, else what is wrong.
    private Map<String, Object> refusedMapping(final Object given,
                                               final MappingValidationException e,
                                               final List<String> unknownKeys,
                                               final Request request) {
        final List<String> problems = MappingProblems.problems(e, unknownKeys);
        final boolean inventory = given instanceof final List<?> list && !list.isEmpty()
                                  && list.stream().allMatch(item -> item instanceof final Map<?, ?> map
                                                                    && map.containsKey("field"));
        // The draft is made only for a list of fields given as the mapping (small models do), not for every
        // mistake: drafting a large sample took long, to answer what a precise error answers at once.
        if (request.samples() != null && inventory) {
            final Map<String, Object> draft = DraftMapping.draft(request.samples(), "", null, null, null, null, null);
            final Map<String, Object> result = new LinkedHashMap<>();
            result.put("status", "needs_mapping");
            result.put("ok", false);
            final List<String> all = new ArrayList<>(List.of("mapping is a list of fields, not a translation "
                                                             + "mapping"));
            all.addAll(problems);
            result.put("problems", all);
            result.put("draft_mapping", draft.get("mapping"));
            result.put("splitter", draft.get("splitter"));
            result.put("notes", draft.get("notes"));
            result.put("hint", "Edit draft_mapping (the notes say what to decide) and call build_translation_xslt "
                               + "again with it as mapping, the same sample, and the splitter if there is one.");
            return result;
        }
        // The whole shape, where the mapping's shape is what's wrong (a key missing or misplaced), not a value.
        throw new ToolRefusal("mapping is not a translation mapping: " + String.join("; ", problems) + ". Nothing "
                              + "from this call is kept: changes still apply to the mapping as it was before it. "
                              + "Fix these in the mapping you have; to start again, draft_translation_mapping "
                              + "(stream_ids=the sample streams) gives one." + (MappingProblems.structural(e)
                ? " A whole mapping looks like: " + ToolJson.dumps(MappingProblems.MAPPING_EXAMPLE)
                : ""));
    }

    // The event-logging version: a saved XSLT's own, else the one given, chosen or held alone, else the question.
    private Optional<Map<String, Object>> settleVersion(final ToolCall call,
                                                        final ToolCallContext context,
                                                        final Build b) {
        final Request request = b.request;
        if (b.version == null && request.uuid() != null && request.schemaVersion() == null) {
            // A saved XSLT keeps the version it writes; one that names none (made empty) is asked about like a new
            // one.
            final XsltDoc saved = translationDocs.readXslt(request.uuid());
            b.version = keptPayload(saved)
                    .map(KeptCode::keptVersion)
                    .orElseGet(() -> HeldSchemas.eventLoggingVersion(saved.getData()));
        }
        if (request.schemaVersion() != null || b.version == null) {
            final EventVersions.Target target = eventVersions.target(call, context, request.schemaVersion(),
                    request.build());
            if (target.version() == null) {
                return Optional.of(target.question());
            }
            b.version = target.version();
        }
        return Optional.empty();
    }

    // The logging of fields no rule reads turned off by hand in the saved XSLT (its log_unmapped_fields variable
    // false()), where the mapping kept with it had it on: kept off, as set in Stroom's editor (the switch is in the
    // XSLT, so it can be turned off there). Turned on again with the mapping's log_unmapped_fields true once the kept
    // mapping has it off.
    private void keepUnmappedLoggingOff(final Build b) {
        if (b.request.uuid() == null || b.mapping == null || !b.mapping.logUnmappedFields()) {
            return;
        }
        try {
            final XsltDoc saved = translationDocs.readXslt(b.request.uuid());
            final Matcher variable = LOG_UNMAPPED_VARIABLE.matcher(NullSafe.string(saved.getData()));
            if (!variable.find() || !variable.group().replace('\'', '"').contains("select=\"false()\"")) {
                return;
            }
            final boolean keptOn = keptPayload(saved)
                    .map(payload -> payload.get("mapping"))
                    .filter(Map.class::isInstance)
                    .map(mapping -> !Boolean.FALSE.equals(((Map<?, ?>) mapping).get("log_unmapped_fields")))
                    .orElse(true);
            if (keptOn) {
                b.mapping = b.mapping.withLogUnmappedFields(false);
                final List<String> applied = new ArrayList<>(NullSafe.list(b.applied));
                applied.add("log_unmapped_fields kept false, as set in the saved XSLT");
                b.applied = applied;
            }
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No saved XSLT read for log_unmapped_fields: {}", e.getMessage()));
        }
    }

    // The translation mapping's payload kept with a saved XSLT ({schema_version, schema_uuid, mapping}), or null.
    private Map<String, Object> keptPayload(final String uuid) {
        return keptPayload(translationDocs.readXslt(uuid)).orElse(null);
    }

    private static Optional<Map<String, Object>> keptPayload(final XsltDoc saved) {
        return KeptMapping.readMapping(saved.getDescription())
                .filter(kept -> KeptMapping.TRANSLATION.equals(kept.kind()))
                .map(KeptMapping.Kept::payload);
    }

    // A source type group's (group=, the build's scoped group by default, or a saved group regenerated or changed):
    // the mapping split from the feed's common module, which with the helpers is made where the build has none.
    private void planGroup(final ToolCall call, final ToolCallContext context, final Build b) {
        final Request request = b.request;
        final SourceTypeModule kept = b.mapping.module();
        // A build makes one source type group, the one its scope names: a new translation in it is that group's.
        final String scoped = request.group() == null && kept == null
                ? scopedGroup(request)
                : null;
        if (request.group() == null && scoped == null && (kept == null || !kept.isGroup())) {
            if (!request.sourceTypes().isEmpty()) {
                throw new ToolRefusal("source_types are a source type group's: give group (its name) too");
            }
            if (kept == null) {
                // A whole translation of a feed whose survey confirmed a source type field: the values seen kept with
                // the mapping, so the XSLT logs one it didn't see. Outside a build, the mapping's own are kept.
                final String build = buildOf(request);
                groups.seenSourceTypes(build).ifPresent(seen -> b.mapping = b.mapping.withSeenSourceTypes(seen));
            }
            return;
        }
        final String build = buildOf(request);
        if (build == null) {
            throw new ToolRefusal("A source type group is built in a build, beside the feed's registry and common "
                                  + "module: give build");
        }
        b.build = build;
        b.schema = schemaOf(context, b);
        final String group = NullSafe.nonBlankStringElse(request.group(), kept == null
                ? scoped
                : kept.name());
        // A saved group's source types are its kept mapping's, joined by the scope's where the scope names it.
        final List<String> keptTypes = kept == null
                ? List.of()
                : NullSafe.list(kept.sourceTypes());
        final SourceTypeGroups.Registry registry = recovered(build, groups.registry(build, request.feeds()), group,
                request.sourceTypes(), b);
        final TranslationMapping given = b.mapping.withModule(null).withSeenSourceTypes(null);
        final String target = "feed:" + build + "/" + registry.feed();
        // The feed's Generator: given now (where no form can be shown), else the one the user gave in the draft's
        // EventSource form (asked there, not here).
        // The feed's System Name, a fair Generator where the feed is named after its product.
        final String systemName = feedSystemName(build, registry.found(), null);
        String generator;
        if (NullSafe.isNonBlankString(request.feedGenerator())) {
            generator = request.feedGenerator().strip();
            feedNameRefusal(generator, registry.feed(), systemName).ifPresent(why -> {
                throw new ToolRefusal(why + " Tell the user so, ask them in the chat for the product or service that "
                                      + "writes the logs, and give their answer as " + FEED_GENERATOR_ARG + " (or "
                                      + EventSourceForm.CHOICES_ARG + "={\"Generator\": \"<their answer>\"}).");
            });
        } else {
            // The answer the user gave the EventSource form: one that is the feed's name is asked again, with why.
            generator = EventSourceForm.fixedValue(groups.buildEventSource(build), EventSourceForm.GENERATOR);
            final Optional<String> refused = feedNameRefusal(generator, registry.feed(), systemName);
            if (refused.isPresent()) {
                b.refusedAnswers.put(EventSourceForm.GENERATOR, refused.get());
                eventSource.answers().forget(build, EventSourceForm.GENERATOR);
                generator = null;
            }
        }
        // The user's EventSource answers and fallbacks kept with the build: those the feed's common module waits for
        // are written into it, else they would be written nowhere.
        final SourceTypeGroups.ModuleAnswers moduleAnswers = new SourceTypeGroups.ModuleAnswers(
                eventSource.answers().kept(build), eventSource.answers().fallbacks(build));
        b.group = groups.plan(build, registry, group, request.sourceTypes(), keptTypes, given, b.schema, b.version,
                generator, moduleAnswers, Map.of());
        if (saves(request)) {
            // A module the save writes, edited by hand since the tools saved it: the user decides first (keep the edit,
            // discard it, or stop), before the sample check and before anything is written. The helpers are asked
            // first: keeping them leaves the common module's import as it is.
            final String feedGenerator = b.group.generator().given();
            final Map<String, String> decided = new LinkedHashMap<>();
            while (!b.group.moduleEdits().asked().isEmpty()) {
                final ModuleEdits.Ask ask = b.group.moduleEdits().asked().getFirst();
                decided.put(ask.edit().uuid(), moduleEditChoice(call, context, request, target, ask));
                b.group = groups.plan(build, registry, group, request.sourceTypes(), keptTypes, given, b.schema,
                        b.version, feedGenerator, moduleAnswers, decided);
            }
        }
        b.mapping = b.group.groupMapping();
    }

    // The feed's System Name: the one the user gave the build (a first group's, which the registry takes at its save;
    // asked in the draft's form, not by record_source_types), else its registry's, else the one the feed's common
    // module writes; "" where none.
    private String feedSystemName(final String build,
                                  final SourceTypeRegistries.Found found,
                                  final TranslationMapping common) {
        final String given = groups.buildSystemName(build);
        if (!given.isEmpty()) {
            return given;
        }
        final String registered = HeldText.clean(JsonValues.text(NullSafe.get(found,
                SourceTypeRegistries.Found::state, state -> state.get("system_name"))));
        return NullSafe.isNonBlankString(registered)
                ? registered
                : commonSystemName(common);
    }

    // The fixed System/Name a feed's common module writes, or "" (none, a placeholder, or one read per record).
    private static String commonSystemName(final TranslationMapping common) {
        if (common == null) {
            return "";
        }
        return common.common().stream()
                .filter(entry -> "EventSource/System/Name".equals(entry.strippedPath()) && entry.value() != null
                                 && !EventSourceForm.isPlaceholder(entry.value()))
                .map(entry -> HeldText.clean(entry.value()))
                .findFirst()
                .orElse("");
    }

    // The feed's Generator given as the feed's own name is refused: the name says where the events are held, not what
    // wrote them (otherwise a form's answer of the feed's name is saved for every group). Where the feed is named after
    // its product, the name is also what was proposed or the System Name: kept.
    private static Optional<String> feedNameRefusal(final String generator,
                                                    final String feed,
                                                    final String systemName) {
        if (FeedGenerators.isFeedName(generator, feed) && !FeedGenerators.isFeedName(systemName, generator)) {
            return Optional.of("'" + generator.strip() + "' is the feed's name, not the product or service that "
                               + "writes its logs, so it isn't kept as the feed's EventSource/Generator.");
        }
        return Optional.empty();
    }

    // The required EventSource values the mapping leaves without one, or writes a placeholder at, asked in the draft's
    // EventSource form and written in, the group planned again with them. A save only: without a build there is nothing
    // to keep the answers with (checkPlaceholders says them), and the user's answers given then are said not taken,
    // never dropped silently. The result showing the optional values' table where the draft's step, finished here,
    // shows it first (the save stopping there); else empty.
    private Optional<Map<String, Object>> settleEventSource(final ToolCall call,
                                      final ToolCallContext context,
                                      final Build b,
                                      final TranslationMapping asGiven) {
        if (buildOf(b.request) == null && ToolArgs.raw(call, EventSourceForm.CHOICES_ARG) != null) {
            b.eventSourceSaid.add(EventSourceForm.CHOICES_ARG + " wasn't taken: the user's answers are kept with "
                                  + "a build, and this call names none (give build, or the uuid of an XSLT in "
                                  + "one, with them).");
        }
        if (!saves(b.request)) {
            return Optional.empty();
        }
        final EventSchema schema;
        try {
            schema = schemaOf(context, b);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("EventSource values not checked against the schema: {}",
                    e.getMessage()));
            return Optional.empty();
        }
        final String build = buildOf(b.request);
        final SourceTypeScope scope = build == null
                ? null
                : builds.scope(build).orElse(null);
        final SourceTypeScope eachNamed = SourceTypeSystemNames.canNameEach(scope)
                ? scope
                : null;
        final Map<String, String> proposals = new LinkedHashMap<>();
        EventSourceAnswers.Validator validator = EventSourceAnswers.Validator.NONE;
        if (b.group != null) {
            final String feed = b.group.feed();
            // The feed's System Name: its registry's, else the one the feed's common module writes (a first group's,
            // which the registry takes at its save; asked in the draft's form, not by record_source_types).
            final String systemName = feedSystemName(build, b.group.registry().found(), b.group.common());
            if (NullSafe.isNonBlankString(systemName)) {
                proposals.put(EventSourceForm.GENERATOR, systemName);
                proposals.put(EventSourceForm.SYSTEM_NAME, systemName);
            }
            validator = (element, answer) -> EventSourceForm.GENERATOR.equals(element) && answer.field() == null
                                             && answer.header() == null
                    ? feedNameRefusal(answer.value(), feed, systemName)
                    : Optional.empty();
        }
        // The draft's EventSource step, where no draft of the build finished it: its form asked here first.
        TranslationMapping given = asGiven;
        final TranslationMapping effective = checked(b);
        // The agent's choices for values whose form the user hasn't been shown: pre-selected, not settled, worked out
        // once for both forms below.
        final Map<String, EventSourceForm.Answer> held = eventSource.held(call, context, build, schema);
        final EventSourceCheck.Finished stepped = eventSource.finishDraftStep(call, context, build, schema,
                asGiven, effective, groups.feedEventSource(build).orElse(null), eachNamed, proposals,
                validator, sampleFill(b, effective), b.eventSourceSaid, builds.sourceTypeHeader(build).orElse(null),
                held);
        if (stepped.showing() != null) {
            return Optional.of(stepped.showing());
        }
        if (stepped.mapping() != null) {
            given = stepped.mapping();
            b.mapping = given;
            planGroup(call, context, b);
        }
        final Optional<TranslationMapping> answered = eventSource.settle(call, context, build, schema, given,
                checked(b), b.group == null
                        ? null
                        : b.group.common(), eachNamed, proposals, b.refusedAnswers, validator, b.eventSourceSaid,
                held);
        if (answered.isEmpty()) {
            return Optional.empty();
        }
        b.mapping = answered.get();
        b.refusedAnswers.clear();
        planGroup(call, context, b);
        final List<String> left = EventSourceCheck.stillWithout(schema, checked(b), b.group == null
                ? null
                : b.group.common());
        if (!left.isEmpty()) {
            throw new ToolRefusal("Nothing was saved: " + String.join(", ", left) + " still has no value after the "
                                  + "user's answers, and the schema requires one. Give it in the mapping (changes=), "
                                  + "or the user's answer as " + EventSourceForm.CHOICES_ARG + ".");
        }
        return Optional.empty();
    }

    // The user's answer about a module edited by hand: given in hand_edit_choices (by the module's name), kept from a
    // form answered for the module as it is now, else asked in a form. Stop, or no form to ask in, saves nothing.
    private String moduleEditChoice(final ToolCall call,
                                    final ToolCallContext context,
                                    final Request request,
                                    final String target,
                                    final ModuleEdits.Ask ask) {
        final ModuleEdits.Edit edit = ask.edit();
        final String question = ask.question(UserTimeZones.preference(context));
        final String given = NullSafe.map(request.handEditChoices()).get(edit.name());
        if (given != null) {
            if (ModuleEdits.KEEP_CHOICE.equals(given) && !edit.keepable()) {
                throw new ToolRefusal(ModuleEdits.refusal(edit, question));
            }
            if (ModuleEdits.KEEP_CHOICE.equals(given) || ModuleEdits.DISCARD_CHOICE.equals(given)) {
                return given;
            }
        }
        final String recalled = UnsavedChoices.recalled(context, target, MODULE_EDIT_CHOSEN).get(edit.answerKey());
        if (recalled != null) {
            return recalled;
        }
        // What changed shown in Stroom AI's chat above the form, its question short.
        final String asked = ShownAgain.message(call, context, consent, ModuleEdits.detail(edit, ask.needs(),
                UserTimeZones.preference(context)), "a short form asks the user whether to keep the module's hand "
                                                    + "edit, discard it, or stop.", ModuleEdits.shortQuestion(edit));
        final Optional<String> chosen = consent.choose(call, context.formTitled("Hand-edited module"),
                ToolName.BUILD_TRANSLATION_XSLT.id(), asked,
                ModuleEdits.options(edit),
                "'" + edit.name() + "', edited by hand: keep the edit, discard it, or stop?");
        if (chosen.isEmpty()) {
            throw new ToolRefusal(ModuleEdits.refusal(edit, question));
        }
        if (ModuleEdits.STOP.equals(chosen.get())) {
            throw new ToolRefusal("Nothing was saved: the user chose to stop, leaving '" + edit.name() + "' as "
                                  + "edited by hand. Don't save the group again unless the user asks.");
        }
        final String answer = ModuleEdits.KEEP.equals(chosen.get())
                ? ModuleEdits.KEEP_CHOICE
                : ModuleEdits.DISCARD_CHOICE;
        UnsavedChoices.remember(context, target, MODULE_EDIT_CHOSEN, Map.of(edit.answerKey(), answer));
        return answer;
    }

    // The registry with the group's placement recovered from its promoted pipeline, where the registry places none of
    // its rows but a pipeline named for the group translates the feed (found as a next version finds the pipeline it
    // follows): said in the group's notes, never asked as for a new group.
    private SourceTypeGroups.Registry recovered(final String build,
                                                final SourceTypeGroups.Registry registry,
                                                final String group,
                                                final List<String> sourceTypes,
                                                final Build b) {
        if (SourceTypeGroups.placed(registry, group)) {
            return registry;
        }
        final Optional<SourceTypeGroups.Recovered> recovered = currentTranslations
                .groupPipeline(registry.feed(), group, groups::isPromoted)
                .flatMap(found -> groups.recoveredPlacement(build, registry, group, sourceTypes, found));
        if (recovered.isEmpty()) {
            return registry;
        }
        b.placementNotes.add(recovered.get().note());
        return recovered.get().registry();
    }

    // The build the call is in: the one it names, else the one holding the saved XSLT it changes; null for neither (a
    // whole translation outside a build, or a promoted XSLT changed by its uuid). A promoted XSLT changed by its uuid
    // alone, with a sample cut short, must not fail with a NullPointerException.
    private String buildOf(final Request request) {
        if (NullSafe.isNonBlankString(request.build())) {
            return request.build();
        }
        return NullSafe.get(request.uuid(), uuid -> groups.buildOf(uuid).orElse(null));
    }

    // The source type group the build's scope names, for a new translation given no group; null for a build without
    // one (a whole translation), or without a build.
    private String scopedGroup(final Request request) {
        final String build = buildOf(request);
        return build == null
                ? null
                : groups.scopedGroup(build, request.feeds()).orElse(null);
    }

    // The event-logging schema the translation writes. A saved XSLT changed or regenerated with no version given stays
    // in the XML schema document kept with it (a fork, say). Otherwise a new session remembers no choice, so a change
    // by uuid alone falls back to event-logging's document of the version and moves the fork's translation into
    // event-logging:3.
    private EventSchema schemaOf(final ToolCallContext context, final Build b) {
        final Request request = b.request;
        return request.uuid() != null && request.schemaVersion() == null
                ? eventVersions.keptSchema(context, request.build(), keptPayload(request.uuid()), b.version)
                : eventVersions.eventSchema(context, request.build(), b.version);
    }

    // The mapping as the checks read it: a source type group's with what the feed's common module writes for it.
    private static TranslationMapping checked(final Build b) {
        return b.group == null
                ? b.mapping
                : b.group.withGroupMapping(b.mapping).effective();
    }

    // The XSLT generated, with the imports standing instructions require.
    private void generate(final ToolCallContext context, final Build b) {
        final Request request = b.request;
        b.schema = schemaOf(context, b);
        final List<RequiredImport> required = requiredImports.requiredFor(context.session(),
                InstructionRules.TRANSLATION, request.build(), request.feeds());
        // What the stylesheet will import, and what those pull in: a group's imports its feed's common module, which
        // imports the site's libraries its shared calls need (the module as it will be saved), so a required one
        // reached that way is never imported again by the group (a double import Saxon refuses).
        final List<String> hrefs = new ArrayList<>();
        if (b.group != null) {
            hrefs.add(b.group.groupMapping().module().common());
        }
        b.mapping.shared().stream().map(SharedTemplate::href).forEach(hrefs::add);
        b.mapping.functions().stream().map(SharedFunctions::href).forEach(hrefs::add);
        hrefs.addAll(b.mapping.imports());
        final Map<String, String> unsaved = b.group == null
                ? Map.of()
                : b.group.unsaved();
        final ImportClosure closure = requiredImports.closureOf(hrefs, unsaved);
        final List<String> missing = required.stream()
                .map(RequiredImport::href)
                .filter(href -> !hrefs.contains(href) && !closure.reaches(href))
                .toList();
        if (!missing.isEmpty()) {
            final List<String> imports = new ArrayList<>(b.mapping.imports());
            imports.addAll(missing);
            b.mapping = TranslationBuilds.withImports(b.mapping, imports);
        }
        b.result = b.group == null
                ? builds.generated(b.mapping, b.schema, b.version)
                : builds.generated(b.mapping, b.schema, b.version, b.group.unsaved());
        if (b.group != null) {
            if (!b.group.problems().isEmpty()) {
                TranslationBuilds.problems(b.result).addAll(b.group.problems());
                b.result.put("ok", false);
                b.result.put("xslt", null);
            }
            b.result.put("group", groupSaid(b));
        } else if (b.mapping.seenSourceTypes() != null) {
            final SeenSourceTypes seen = b.mapping.seenSourceTypes();
            b.result.put("seen_source_types", "The survey found source type field " + seen.field() + ": the "
                                              + (seen.values().size() + seen.patterns().size()
                                                 + seen.members().size()) + " value(s), pattern(s) and list "
                                              + "item(s) seen are kept with the mapping, and the XSLT logs (INFO, "
                                              + "once a stream) a value outside them, so review_coverage reports it "
                                              + "(unseen_source_types) and the user can survey the feed again.");
        }
        b.result.put("schema_version", b.version);
        // A version given still needs telling where the user chose the variant in a form the agent didn't see.
        if (request.schemaVersion() == null || eventVersions.variantChosenInForm(context, request.build())) {
            eventVersions.settled(context, request.build(), b.version)
                    .ifPresent(settled -> b.result.put("schema_version_settled", settled));
        }
        if (!required.isEmpty()) {
            b.result.put("required_imports", requiredImports.importNotes(required, true));
        }
        if (Boolean.TRUE.equals(b.result.get("ok"))) {
            // The environment's common elements written as its pipelines write them: with their shared templates.
            final TranslationMapping mapping = checked(b);
            TranslationBuilds.warnings(b.result).addAll(translationDocs.sharedWarnings(context.session(),
                    String.valueOf(b.result.get("xslt")), request.build(), "Events", at -> mapping.allEntries()
                            .stream()
                            .map(FieldMapping::path)
                            .anyMatch(path -> path.equals(at) || path.startsWith(at + "/")), unsaved, b.schema));
        }
        if (!b.unknownKeys.isEmpty()) {
            TranslationBuilds.warnings(b.result).add("mapping keys ignored, as a mapping has no such key: "
                                                     + ToolText.list(b.unknownKeys) + " (it has "
                                                     + ToolText.list(MappingProblems.mappingKeys())
                                                     + ")");
        }
    }

    // An aggregated feed's build with a scope: the mapping is checked against the scope's records alone, those of
    // other source types left out as they are read, and only the scope's records are compared with the confirmed
    // event types. A source type group's: its own source types alone, of the build's scope.
    private Optional<SourceTypeScope> checkScope(final Build b) {
        return b.group == null
                ? builds.scope(buildOf(b.request))
                : Optional.of(new SourceTypeScope(b.build, b.group.field(), SourceTypeRegistry.rows(
                        b.group.registry().found().state()), b.group.sourceTypes()));
    }

    // The texts the save's sample check reads: those given, else the streams' (the scope's records), what was read
    // said in the warnings.
    private SaveSample saveSample(final Build b, final Optional<SourceTypeScope> scope, final List<String> warnings) {
        final Request request = b.request;
        List<String> samples = request.samples();
        // A save given neither is checked against the build's own sample streams: otherwise a save with "sample": []
        // and no stream_ids checks no record, returns ok, and skips every form the check drives.
        final List<Long> streamIds = samples == null && request.streamIds().isEmpty() && saves(request)
                ? buildSampleStreams(request)
                : request.streamIds();
        if (request.streamIds().isEmpty() && !streamIds.isEmpty()) {
            warnings.add("sample: checked against the build's sample streams " + streamIds + " (neither sample "
                         + "nor stream_ids was given)");
        } else {
            noteOtherSample(request, streamIds, warnings);
        }
        Object scopeSaid = null;
        if (samples == null && !streamIds.isEmpty()) {
            final SampleStreamTexts.Texts read = sampleStreamTexts.read(streamIds);
            final SampleStreamTexts.Scoped scoped = scope.map(found -> sampleStreamTexts.scoped(read, found))
                    .orElse(null);
            final SampleStreamTexts.Texts texts = scoped == null
                    ? read
                    : scoped.texts();
            if (scoped != null) {
                scopeSaid = scoped.said();
            }
            samples = new ArrayList<>(texts.texts().values());
            texts.notes().forEach(note -> warnings.add("sample: " + note));
            if (!texts.cut().isEmpty()) {
                // The records the survey found further in than the sample is read to, checked too (the scope's).
                final SurveyExamples.Added added = SurveyExamples.added(read.texts(), texts.cut(),
                        builds.surveyStatesInBuild(buildOf(request)),
                        scope.orElse(null));
                if (!added.texts().isEmpty()) {
                    samples.addAll(added.texts());
                    warnings.add("sample: " + added.records() + " record(s) the survey found further into streams "
                                 + added.streams() + " than the sample is read to are checked too");
                }
            }
        } else if (samples != null) {
            for (final String text : samples) {
                SampleTexts.checkSample(text, SAMPLE_ARG);
            }
        }
        return new SaveSample(samples, streamIds, scopeSaid);
    }

    // The Data Splitter spec the save's sample is read with: the one given, else the build's own converter, else one
    // inferred from the sample, as build_data_splitter infers it; none for another input.
    private ReadWith readWith(final Build b, final List<String> samples, final List<String> warnings) {
        final Request request = b.request;
        SplitterSpec splitter = request.splitter();
        boolean inferred = false;
        if (samples != null && !samples.isEmpty() && "data_splitter".equals(b.mapping.input()) && splitter == null) {
            // The build's own converter, read by Stroom's parser as processing reads it, where it has one.
            final Optional<Map.Entry<String, String>> saved = builds.dataSplitter(request.build(), request.uuid());
            if (saved.isPresent()) {
                splitter = SplitterSpec.ofConverter(saved.get().getValue());
                warnings.add("sample: read with the build's Data Splitter '" + saved.get().getKey() + "', through "
                             + "Stroom's own parser");
            }
        }
        if (samples != null && !samples.isEmpty() && "data_splitter".equals(b.mapping.input()) && splitter == null) {
            // Without the spec no record could be read, so nothing was checked: the rule for the rest went to the
            // user as "no sample records checked", logoffs and all. The spec is inferred, as build_data_splitter
            // does.
            splitter = inferredSpec(samples);
            inferred = splitter != null;
            if (inferred) {
                warnings.add("sample: read with the Data Splitter spec inferred from it (as build_data_splitter "
                             + "does); give splitter if the build's converter differs");
            }
        }
        return new ReadWith(splitter, inferred);
    }

    // What the save's sample's records hold in each record field, for the EventSource form the save shows where the
    // draft never finished its step: read as the sample check reads them, once, when the form first asks of a field.
    // What reading says is not said here: the check says it.
    private EventSourceForm.SampleFill sampleFill(final Build b, final TranslationMapping mapping) {
        return SampleFills.readOnce(() -> {
            final List<String> unsaid = new ArrayList<>();
            final List<String> texts = saveSample(b, checkScope(b), unsaid).texts();
            return texts == null
                    ? null
                    : SampleFills.records(mapping, texts, readWith(b, texts, unsaid).splitter());
        });
    }

    // The mapping checked against the sample: its text, or its streams'.
    @SuppressWarnings("unchecked")
    private void checkSample(final ToolCallContext context, final Build b) {
        final Request request = b.request;
        final TranslationMapping mapping = checked(b);
        final List<String> warnings = TranslationBuilds.warnings(b.result);
        final Optional<SourceTypeScope> scope = checkScope(b);
        final SaveSample sample = saveSample(b, scope, warnings);
        if (sample.scopeSaid() != null) {
            b.result.put("scope", sample.scopeSaid());
        }
        final List<String> samples = sample.texts();
        final List<Long> streamIds = sample.streamIds();
        if (!streamIds.isEmpty()) {
            warnings.addAll(builds.metaNotSent(mapping, streamIds));
        }
        warnings.addAll(lookupKeyCounts.mismatches(mapping));
        // Data Names the mapping sent spells with leading underscores, written without them.
        NullSafe.consume(DataNames.renamedNote(b.sent), warnings::add);
        warnings.addAll(TranslationBuilds.zoneNotKept(mapping));
        warnings.addAll(TranslationBuilds.zoneUnknown(mapping));
        final ReadWith readWith = readWith(b, samples, warnings);
        if (samples == null) {
            return;
        }
        // The build's, a save naming only the XSLT's uuid too (found profiling: a uuid-only save read no catalogue,
        // so a confirmed event type translated otherwise, or its vendor's code lost, was saved unsaid).
        final String build = buildOf(request);
        final Map<String, Object> notes = build == null
                ? Map.of()
                : builds.notesInBuild(build);
        final List<String> texts = samples;
        final SplitterSpec spec = readWith.splitter();
        final boolean guessed = readWith.inferred();
        // Told as it goes, as it may take a minute or more (see built).
        final Map<String, Object> check = CallProgress.of(context).whileWorking("Checking the mapping against the "
                                                                                + "sample records", () ->
                MappingSampleCheck.check(mapping, texts, spec, b.schema, guessed, clock, SourceNotes.catalogue(notes),
                        scope.orElse(null), b.earlierCheck));
        b.earlierCheck = (MappingSampleCheck.Earlier) check.remove(MappingSampleCheck.EARLIER);
        Optional<String> sourceTypeCut = Optional.empty();
        if (b.earlierCheck != null) {
            // Drop rules on a key of a held JSON field that processing's string cut leaves unreadable: the check
            // reads the records whole.
            final int cut = LongValues.cutLengthOrDefault(buildRecords, build);
            CutHeldDrops.warnings(b.earlierCheck.checked(), cut).forEach(warning -> warnings.add("sample: "
                                                                                                 + warning));
            // The group's records whose source type the cut leaves unreadable: passed over untranslated in
            // processing, as the catalogue refuses them.
            sourceTypeCut = CutSourceTypes.problem(b.earlierCheck.checked(), scope.orElse(null), cut);
        }
        b.lost = (List<ConfirmedEventTypes.Lost>) check.remove(MappingSampleCheck.CONFIRMED_LOST);
        b.contradictions = (List<String>) check.remove(MappingSampleCheck.CATALOGUE_CONTRADICTIONS);
        b.lost.forEach(one -> warnings.add(lostWarning(one)));
        // A Data field whose name names another action element, added since the catalogue perhaps: worth a look, for
        // the agent.
        WrittenFieldNameNotes.notes(mapping, b.schema, NullSafe.get(b.earlierCheck,
                        MappingSampleCheck.Earlier::checked), SourceNotes.catalogue(notes))
                .forEach(note -> warnings.add("worth a look: " + note));
        b.qualified = (List<LocalCheck.QualifiedIds>) check.remove(MappingSampleCheck.DOMAIN_QUALIFIED);
        b.placeholders = (List<Placeholders.Found>) check.remove(MappingSampleCheck.PLACEHOLDERS);
        // What the sample's records all fill is no longer said to be maybe left out (otherwise the agent asks the user
        // about each and puts 'Unknown' in all of them).
        XsltGenerator.withoutRequiredFilled(warnings,
                (Map<String, Set<String>>) check.remove(MappingSampleCheck.REQUIRED_FILLED));
        // Still warned of: said in plain words for the agent to pass on when it asks the user (otherwise the user is
        // left to ask why a live record could have gaps).
        final List<String> explained = requiredExplained(warnings,
                (Map<String, Integer>) check.remove(MappingSampleCheck.RULE_RECORDS));
        if (!explained.isEmpty()) {
            b.result.put(REQUIRED_EXPLAINED, explained);
        }
        b.result.put("sample_check", check);
        JsonValues.strings(check.get("warnings")).forEach(warning -> warnings.add("sample: " + warning));
        final List<String> found = new ArrayList<>(JsonValues.strings(check.get("problems")));
        sourceTypeCut.ifPresent(found::add);
        if (saves(request) && !JsonValues.truthy(check.get("records"))) {
            // A check over no record says nothing of the mapping: saved on it, the forms it drives (domain split,
            // placeholders, confirmed event types, rules kept as Unknown) were all skipped.
            found.add("no sample record was checked" + (JsonValues.truthy(check.get("note"))
                    ? " (" + check.get("note") + ")"
                    : "") + ", so nothing is saved: give stream_ids (the sample streams, holding records of the "
                      + "mapping's input) or sample (their text)");
        }
        if (!found.isEmpty()) {
            // A time format no sample value fits fails every record at stepping: as good as a schema problem.
            found.forEach(problem -> TranslationBuilds.problems(b.result).add("sample: " + problem));
            b.result.put("ok", false);
            b.result.put("xslt", null);
        }
        sampleProblemsOnce(check);
    }

    // The sample check's problems are said once, in the result's problems (each starting "sample: "): otherwise a
    // long list of them is sent twice.
    private static void sampleProblemsOnce(final Map<String, Object> check) {
        if (JsonValues.strings(check.get("problems")).isEmpty()) {
            return;
        }
        check.remove("problems");
        check.put("problems_note", "The sample check's problems are in the result's problems, each starting "
                                   + "'sample: '.");
    }

    // An Update's old/new lists written as a Data per property of each snapshot whatever the mapping says of them
    // (rather than targets written as for_each groups of name and value Data, their values JSON text, or in After
    // alone): as the draft writes them, the sample's records telling the lists by shape. True if the mapping was
    // changed, which is then generated and checked again.
    private static boolean writeSnapshotChanges(final Build b) {
        if (!"json".equals(b.mapping.input()) || b.earlierCheck == null) {
            return false;
        }
        final List<Object> records = b.earlierCheck.found().records();
        final Map<String, Object> json = JsonValues.deepCopy(b.mapping.toJson(DumpMode.COMPACT));
        final List<String> written = SnapshotChanges.apply(json, field -> records.stream()
                .filter(Map.class::isInstance)
                .map(record -> ((Map<?, ?>) record).get(field))
                .filter(Objects::nonNull)
                .toList(), Map.of());
        if (written.isEmpty()) {
            return false;
        }
        b.mapping = TranslationMapping.fromJson(json);
        b.snapshotChanges = written;
        return true;
    }

    // With build and name, or uuid, the XSLT is saved.
    private static boolean saves(final Request request) {
        return request.build() != null || request.uuid() != null;
    }

    // The build's recorded sample (RecordedSample: the catalogue's streams, else the survey's covering streams, else
    // its own sample streams): what a save given neither sample nor stream_ids is checked against, the records the
    // catalogue judged. None for an XSLT in no build, which is never saved (WriteGuard refuses it, saying why).
    // Refused for a build with none.
    private List<Long> buildSampleStreams(final Request request) {
        final String build = buildOf(request);
        if (build == null) {
            return List.of();
        }
        final List<Long> streams = RecordedSample.streams(builds.catalogueNotes(build), plan, builds, build,
                MOST_BUILD_SAMPLE_STREAMS, sampleStreamTexts::costs);
        if (streams.isEmpty()) {
            throw new ToolRefusal("A saved XSLT is checked against the sample first, and none was given: build '"
                                  + build + "' has no sample streams of its own and no survey naming any. Give "
                                  + "stream_ids (the sample streams) or sample (their text)");
        }
        return streams;
    }

    // A save checked on other records than the catalogue's (stream_ids or sample text given): said, as the event
    // types were judged on the catalogue's.
    private void noteOtherSample(final Request request, final List<Long> streamIds, final List<String> warnings) {
        final String build = buildOf(request);
        if (build == null || !saves(request)) {
            return;
        }
        final List<Long> catalogued = RecordedSample.catalogueStreams(builds.catalogueNotes(build));
        if (catalogued.isEmpty() || new HashSet<>(catalogued).equals(new HashSet<>(streamIds))) {
            return;
        }
        warnings.add("sample: checked against " + (streamIds.isEmpty()
                ? "the sample text given"
                : "streams " + streamIds) + ", not the streams the catalogue was checked against " + catalogued
                     + ": its event types were judged on those (leave out stream_ids and sample to check against "
                     + "them)");
    }

    // A required EventSource element still holding the draft's placeholder, where nothing is saved (no build): never
    // saved, said as a problem; a save asks the user for it (settleEventSource). Otherwise the source's name goes in as
    // the System/Name, and the user is never asked for either.
    private void checkPlaceholders(final Build b) {
        if (saves(b.request) || b.schema == null) {
            return;
        }
        final List<String> left = EventSourceCheck.placeholders(b.schema, checked(b));
        if (!left.isEmpty()) {
            TranslationBuilds.problems(b.result).add(String.join(" and ", left) + " still a placeholder: a save "
                                                     + "(build=, name=) asks the user for "
                                                     + (left.size() == 1
                    ? "it"
                    : "them") + " in a form (unless the standing instructions give them)");
            b.result.put("ok", false);
            b.result.put("xslt", null);
        }
    }

    // The group's promoted pipeline, where its XSLTs import a module that no longer exists: it fails until the module
    // is restored, whatever this build does; said plainly for the user (production's V1.0 importing the feed's common
    // module, deleted with its folder, say, while the build makes a new one).
    private void warnBrokenProduction(final Build b) {
        if (b.group == null) {
            return;
        }
        final Map<String, Object> pipeline = SourceTypeGroups.placedPipeline(b.group);
        final String uuid = JsonValues.text(pipeline.get("uuid"));
        if (uuid.isEmpty() || !groups.isPromoted(uuid)) {
            return;
        }
        currentTranslations.brokenImports(uuid).forEach(line -> TranslationBuilds.warnings(b.result).add(
                "Production pipeline '" + JsonValues.text(pipeline.get("name")) + "': " + line + ". Tell the user."));
    }

    // A constant a group writes naming one of the feed's source types outside the group (its Device or System Name,
    // say): a group's events come only from its own source types (not a parked source type's name offered as the
    // Messaging group's Device/Name). Put to the user in a form, as placeholders are: changed, it is a problem and
    // nothing is saved; kept, it isn't asked again in the session. Without a form, a warning to check with the user.
    private void checkOtherSourceTypes(final ToolCall call, final ToolCallContext context, final Build b) {
        if (b.group == null || !ok(b)) {
            return;
        }
        final String target = placementTarget(b);
        final Map<String, String> kept = UnsavedChoices.recalled(context, target, OTHER_SOURCE_TYPES_KEPT);
        final List<SourceTypeGroups.OtherSourceType> found = SourceTypeGroups.namingOtherSourceTypes(checked(b),
                b.group).stream()
                .filter(other -> !SourceTypeGroups.KEEP_IT.equals(kept.get(other.path() + "=" + other.value())))
                .toList();
        for (final SourceTypeGroups.OtherSourceType other : found) {
            final String said = other.path() + " is '" + other.value() + "', which names " + other.sourceType()
                                + ", a source type of " + b.group.feed() + " outside group '" + b.group.group()
                                + "'. A group's events come only from its own source types";
            if (!context.userQuestions().canAsk()) {
                TranslationBuilds.warnings(b.result).add(said + ": check with the user that it belongs in this "
                                                         + "group's events, or change it.");
                continue;
            }
            // Short: form wording short and concise.
            final Optional<String> chosen = consent.choose(call, context.formTitled("Other source type"),
                    ToolName.BUILD_TRANSLATION_XSLT.id(),
                    SourceTypeGroups.OTHER_SOURCE_TYPE_QUESTION + ": " + other.path() + " is '" + other.value()
                    + "', which names " + other.sourceType() + ", outside group '" + b.group.group() + "'. Keep it, "
                    + "or change it?",
                    List.of(SourceTypeGroups.CHANGE_IT, SourceTypeGroups.KEEP_IT),
                    "Keep '" + other.value() + "' as " + other.path() + "?");
            if (chosen.filter(SourceTypeGroups.KEEP_IT::equals).isPresent()) {
                UnsavedChoices.remember(context, target, OTHER_SOURCE_TYPES_KEPT, Map.of(other.path() + "="
                                                                                         + other.value(),
                        SourceTypeGroups.KEEP_IT));
                continue;
            }
            TranslationBuilds.problems(b.result).add(said + ": the user chose to change it. Ask them for the value, "
                                                     + "then call again with it.");
            b.result.put("ok", false);
            b.result.put("xslt", null);
        }
    }

    // The translation's rules kept as Unknown on purpose (heartbeats, say), recorded in the build's catalogue as it was
    // saved with them, so a draft from the catalogue (a next version's, from the promoted notes) keeps them, and a
    // promoted heartbeat rule isn't lost from a new version's draft. Recorded before the catalogue's digest is, which
    // leaves them out. A catalogue that can't be written is left as it is.
    private void recordKeptUnknown(final ToolCallContext context,
                                   final String build,
                                   final TranslationMapping mapping) {
        if (catalogueNotes == null || build == null || mapping == null) {
            return;
        }
        try {
            catalogueNotes.get().recordKeptUnknown(context.session(), build, CatalogueFromMapping.keptUnknown(mapping));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("The rules kept as Unknown weren't recorded in build {}'s catalogue: {}",
                    build, e.getMessage()), e);
        }
    }

    // The catalogue's event types not yet confirmed (documentation's, the agent's) that a rule contradicts, compared
    // by the sampled records the rules take (checkSample): what a mapping does with confirmed ones is put to the user
    // apart (agreeConfirmedChanged).
    private void checkAgainstNotes(final Build b) {
        final String build = buildOf(b.request);
        if (build == null || b.contradictions == null || SourceNotes.catalogue(builds.notesInBuild(build)) == null) {
            return;
        }
        b.result.put("source_notes_check", b.contradictions.isEmpty()
                ? "the mapping agrees with the catalogue of event types"
                : b.contradictions);
        b.contradictions.forEach(c -> TranslationBuilds.warnings(b.result).add("catalogue: " + c));
    }

    // Unless the user chose to drop them: a next version written anew loses its predecessor's lookups silently.
    private void checkLookups(final Build b) {
        if (b.request.build() == null) {
            return;
        }
        final Map<String, Object> current = currentTranslations.current(b.request.build()).orElse(null);
        if (CurrentTranslations.lookupsOf(current) && !CurrentTranslations.lookupsKept(current, b.mapping)) {
            TranslationBuilds.warnings(b.result).add("This mapping keeps none of the current translation's "
                                                     + "lookups. " + CurrentTranslations.lookupsNote(current));
        }
    }

    // As create_pipeline takes them (set_properties), not a dict passed on as is, to a parameter of another name.
    private static void jsonProperties(final Build b) {
        if (!"json".equals(b.mapping.input())) {
            return;
        }
        final boolean lines = "lines".equals(b.mapping.jsonLayout());
        final Map<String, Object> property = new LinkedHashMap<>();
        property.put("element", "jsonParser");
        property.put("name", "addRootObject");
        property.put("value", lines);
        b.result.put("set_properties", List.of(property));
        b.result.put("set_properties_note", "For create_pipeline's set_properties (the element id as the template "
                                            + "names its JSON parser). " + (lines
                ? "JSON lines need the parser's root map (addRootObject true, the default), which the XSLT matches "
                  + "as /map/map."
                : "A JSON array is matched with or without the parser's root map; set addRootObject false on "
                  + "create_pipeline to keep the output simple, as sibling pipelines do.") + " No text converter.");
    }

    // The Field mapping section previewed by stepping the pipeline over the sample, once asked for.
    private void fieldMapping(final ToolCallContext context, final Build b) {
        if (!ok(b)) {
            return;
        }
        final Request request = b.request;
        if (request.fieldMapping() && request.pipelineUuid() != null && !request.streamIds().isEmpty()) {
            stepping.checkCanStep();
            final SteppedPipeline pipeline = stepping.load(request.pipelineUuid());
            final String element = pipeline.defaultOutputs().getFirst();
            // The documentation run steps a copy that marks each Event with its rule; the returned XSLT has no
            // marks.
            final String marked = XsltGenerator.generate(b.mapping, b.schema, b.version, true).xslt();
            final Map<String, String> code = Map.of(element, marked);
            final PipelineStepping.Outputs outputs = PipelineStepping.withinTimeLimit(context, () ->
                    stepping.outputs(context, pipeline, request.streamIds(), element, code,
                            request.maxRecords()));
            stepping.audit(context, request.streamIds(), "Stepped stream(s) through " + pipeline.name() + " with the "
                                                         + ToolName.BUILD_TRANSLATION_XSLT.id() + " tool");
            final List<XmlElement> events = EventFieldDocs.sampledEvents(new ArrayList<>(
                    outputs.outputs().values()));
            b.result.put("field_mapping", EventFieldDocs.fieldMappingMarkdown(checked(b), b.schema, events,
                    FieldDocs.BY_EVENT_TYPE, null));
            final Map<String, Object> sample = new LinkedHashMap<>();
            sample.put("records", outputs.outputs().size());
            sample.put("events", events.size());
            sample.put("element", element);
            if (events.isEmpty()) {
                sample.put("warning", "The sample produced no events, so the event types table has no values: "
                                      + "check stream_ids are the pipeline's input.");
            }
            b.result.put("field_mapping_sample", sample);
        } else {
            // A table from the mapping alone would show how values are computed, not what they are; it was being
            // copied into documentation as it was. Only a sampled run gives one.
            b.result.put("field_mapping", null);
            b.result.put("field_mapping_needs", "Not needed while fixing the mapping: write_documentation makes the "
                                                + "section. For a preview once the mapping is settled: "
                                                + "field_mapping=true with pipeline_uuid and stream_ids (it steps "
                                                + "the sample: slow).");
        }
    }

    // Saved with build and name (or uuid): rules kept as Unknown agreed with the user first.
    private Optional<Map<String, Object>> save(final ToolCall call, final ToolCallContext context, final Build b) {
        final Request request = b.request;
        if (!ok(b) || (request.build() == null && request.uuid() == null)) {
            return Optional.empty();
        }
        final Optional<Map<String, Object>> changed = agreeConfirmedChanged(call, context, b);
        if (changed.isPresent()) {
            return changed;
        }
        final Map<String, String> agreedNow = new LinkedHashMap<>();
        final Optional<Map<String, Object>> asked = agreeUnknown(call, context, b, agreedNow);
        if (asked.isPresent()) {
            return asked;
        }
        final String said = NullSafe.nonBlankStringElse(b.change, b.applied != null && !b.applied.isEmpty()
                ? "Mapping changes: " + String.join("; ", b.applied)
                : request.uuid() != null
                        ? "Saved again from its mapping"
                        : "Created from its mapping");
        String xslt = String.valueOf(b.result.get("xslt"));
        // A source type group's imports saved first, so it imports them by their UUIDs.
        SourceTypeGroups.Imports imports = null;
        String target = request.uuid();
        String name = request.name();
        SourceTypeGroups.Placement placement = null;
        String choice = null;
        // True once the group's hand edits were decided, before its imports were saved.
        boolean gated = false;
        if (b.group != null) {
            // Where a new group's Events go is the user's choice, asked before anything is saved; a change to a
            // promoted pipeline makes a new version of it.
            placement = b.placementAsked
                    ? b.placement
                    : placement(call, context, b);
            choice = pipelineChoice(b);
            // Every gate decided before anything is written: the feed's modules' when the group was planned, and the
            // group's own hand edit now, before its imports are saved.
            final String now = request.uuid() != null && groups.isInBuild(b.build, request.uuid())
                    ? request.uuid()
                    : groups.groupTargetNow(b.build, b.group, SourceTypeGroups.xsltName(b.group)).orElse(null);
            if (now != null && !request.discardHandEdit()) {
                final Optional<Map<String, Object>> handEdit = translationDocs.handEditQuestion(call, context, now,
                        xslt, TranslationDocs.Source.of(b.mapping), request.handEditChoices());
                if (handEdit.isPresent()) {
                    return handEdit;
                }
                gated = true;
            }
            imports = groups.saveImports(context, b.build, b.group.withGroupMapping(b.mapping), b.schema, b.version);
            b.mapping = imports.group();
            final XsltGenerator.Generated regenerated = XsltGenerator.generate(b.mapping, b.schema, b.version);
            if (!regenerated.ok()) {
                throw new ToolRefusal("The group's XSLT doesn't generate importing the saved modules: "
                                      + String.join("; ", regenerated.problems()));
            }
            xslt = regenerated.xslt();
            if (request.includeXslt()) {
                b.result.put("xslt", xslt);
            }
            // A group's new XSLT is named for the group, as its pipeline is, whatever name the agent passed (not under
            // the agent's own name, beside the pipeline create_pipeline named for the group).
            name = SourceTypeGroups.xsltName(b.group);
            if (target == null || !groups.isInBuild(b.build, target)) {
                // A group's promoted XSLT given as uuid is changed through the build's copy of it, never in place.
                target = groups.groupTarget(context, b.build, b.group, name).orElse(null);
            }
            if (target == null && NullSafe.isNonBlankString(request.name()) && !name.equals(request.name())) {
                b.result.put("name_note", "Saved as '" + name + "', named for source type group '"
                                          + b.group.group() + "' as its pipeline is (create_pipeline proposes the "
                                          + "same name), not '" + request.name() + "': a group's new XSLT is named "
                                          + "for the group, whatever name is passed. Use the uuid this result "
                                          + "gives from now on.");
            }
        }
        Map<String, Object> saved;
        if (target != null) {
            saved = translationDocs.updateXslt(call, context, target, xslt, null,
                    TranslationDocs.Source.of(b.mapping), said, request.discardHandEdit() || gated,
                    request.handEditChoices());
            if (!(saved.get("uuid") instanceof String)) {
                // The user is asked about fields edited by hand: nothing saved yet (a group's are asked before its
                // imports are saved, above, so never here).
                return Optional.of(saved);
            }
        } else if (name != null) {
            final String build = buildOf(request);
            if (build == null) {
                throw new ToolRefusal("A new XSLT is saved in a build: give build (the build's folder) with name");
            }
            saved = translationDocs.createXslt(call, context, build, name, xslt, TranslationDocs.Source.of(b.mapping),
                    said);
        } else {
            throw new ToolRefusal("To save the XSLT give name (a new XSLT in the build) or uuid (the one saved "
                                  + "before)");
        }
        final String savedUuid = String.valueOf(saved.get("uuid"));
        if (imports != null) {
            // The registry's rows for its source types translated, naming the group's XSLT.
            final Map<String, Object> group = groupSaid(b);
            group.put("xslt", Map.of("uuid", savedUuid, "name", String.valueOf(saved.get("name"))));
            group.putAll(imports.saved());
            final Map<String, Object> marked = new LinkedHashMap<>(groups.markTranslated(context, b.build, b.group,
                    imports, savedUuid, String.valueOf(saved.get("name")), placement, choice,
                    request.references()));
            // What placing it said joins what splitting its mapping said.
            final List<String> notes = new ArrayList<>(JsonValues.strings(group.get("notes")));
            notes.addAll(JsonValues.strings(marked.remove("notes")));
            notes.addAll(b.placementNotes);
            group.putAll(marked);
            if (!notes.isEmpty()) {
                group.put("notes", notes);
            }
            groupNext(b, placement, choice).ifPresent(next -> group.put("group_next", next));
            b.result.put("group", group);
        }
        final String uuid = savedUuid;
        if (!agreedNow.isEmpty()) {
            saved = new LinkedHashMap<>(saved);
            saved.put("version", builds.rememberUnknownAgreed(uuid, agreedNow));
        }
        if (!b.confirmedChanges.isEmpty()) {
            saved = new LinkedHashMap<>(saved);
            saved.put("version", builds.rememberAgreed(TranslationBuilds.CONFIRMED_CHANGED, uuid,
                    b.confirmedChanges));
        }
        if (!b.domainChoices.isEmpty()) {
            saved = new LinkedHashMap<>(saved);
            saved.put("version", builds.rememberAgreed(TranslationBuilds.DOMAIN_CHOSEN, uuid, b.domainChoices));
        }
        if (!b.placeholderChoices.isEmpty()) {
            saved = new LinkedHashMap<>(saved);
            saved.put("version", builds.rememberAgreed(TranslationBuilds.PLACEHOLDERS_CHOSEN, uuid,
                    b.placeholderChoices));
        }
        final Map<String, Object> summary = new LinkedHashMap<>();
        for (final String key : List.of("type", "uuid", "name", "version")) {
            summary.put(key, saved.get(key));
        }
        b.result.put("saved", summary);
        recordKeptUnknown(context, buildOf(request), b.mapping);
        if (inputDigests != null) {
            // Saved over the catalogue as it is now: confirmed again with other content, the translation reopens.
            inputDigests.get().record(buildOf(request), InputDigests.translation(uuid), null,
                    List.of(InputDigests.CATALOGUE_CONTENT));
            if (saved.containsKey("next")) {
                // The plan's next step read again over what was just recorded: read before it, a save of the redraft
                // would still be said to predate the catalogue.
                final Map<String, Object> withoutNext = new LinkedHashMap<>(saved);
                withoutNext.remove("next");
                withoutNext.remove("done");
                saved = plan.withNext(context, buildOf(request), withoutNext);
            }
        }
        SentMappings.remember(context, uuid, b.mapping.toJson(DumpMode.COMPACT));
        if (uuid.equals(request.target())) {
            // What was saved is what changes start from next, not what was sent before it.
            b.sent = null;
        } else if (request.uuid() != null) {
            // Saved in the build's copy of the promoted XSLT given: the next call naming it starts from what was
            // saved too.
            SentMappings.remember(context, request.target(), b.mapping.toJson(DumpMode.COMPACT));
            b.sent = null;
        }
        for (final String key : List.of("next", "done")) {
            if (saved.containsKey(key)) {
                b.result.put(key, saved.get(key));
            }
        }
        if (!request.includeXslt()) {
            b.result.remove("xslt");
        }
        b.saved = saved;
        return Optional.empty();
    }

    // What a save asks that doesn't depend on the sample check, asked before it (see built): where a new group's
    // Events go, when the client can show the form (one that can't is told to ask in the chat at the save, as
    // before).
    private void askBeforeTheCheck(final ToolCall call, final ToolCallContext context, final Build b) {
        if (saves(b.request) && b.group != null && context.userQuestions().canAsk()) {
            b.placement = placement(call, context, b);
            b.placementAsked = true;
        }
    }

    // Where a new group's Events go: asked in a form whenever a build makes a group, the same feed the default (its
    // index is its own either way); every group has a pipeline of its own. Where no form can be shown, the agent asks
    // in the chat and passes the answer (own_output_feed). Null for a group placed already.
    private SourceTypeGroups.Placement placement(final ToolCall call, final ToolCallContext context, final Build b) {
        final Request request = b.request;
        if (!SourceTypeGroups.needsPlacement(b.group)) {
            if (request.ownOutputFeed() != null) {
                b.placementNotes.add(OWN_OUTPUT_FEED_ARG + " was ignored: group '" + b.group.group() + "' is "
                                     + "placed already, and source types added to it join its output feed.");
            }
            return null;
        }
        // Answered in an earlier call that saved nothing (asked before its sample check, see built).
        final String chosenBefore = UnsavedChoices.recalled(context, placementTarget(b), PLACEMENT_CHOSEN)
                .get(b.group.group());
        if (chosenBefore != null) {
            return new SourceTypeGroups.Placement(Boolean.parseBoolean(chosenBefore));
        }
        final String pipeline = SourceTypeGroups.pipelineName(b.group.feed(), b.group.group());
        final List<String> feeds = List.of("Into the same feed (" + b.group.feed() + ")",
                "To an output feed of its own (made next)");
        final String question = "Where do the Events of group '" + b.group.group() + "' go?";
        // The user's answer said in the chat first, where it is theirs (no form can be shown, or this one couldn't
        // be): asked again, a form the client can't show would refuse the call every time.
        if (request.ownOutputFeed() != null && consent.takesChatAnswer(context, ToolName.BUILD_TRANSLATION_XSLT.id(),
                question)) {
            return new SourceTypeGroups.Placement(request.ownOutputFeed());
        }
        final List<String> types = b.group.sourceTypes();
        final String named = types.size() <= Consent.LINES_SHOWN
                ? String.join(", ", types)
                : String.join(", ", types.subList(0, Consent.LINES_SHOWN)) + " and " + (types.size()
                                                                                       - Consent.LINES_SHOWN)
                  + " more";
        // Filters outside the build that would take the group's Events written into the feed: said first, as the
        // user's to change or not, in Stroom (an output feed of its own is out of their reach).
        final String legacy = legacyInFeed(context, b.group.feed());
        // Short: form wording short and concise.
        final Optional<String> chosen = consent.choose(call, context.formTitled("New source type group"),
                ToolName.BUILD_TRANSLATION_XSLT.id(),
                legacy + "Source type group '" + b.group.group() + "' (" + named + ") is new, with a pipeline of its "
                + "own, '" + pipeline + "'. Where do its Events go?", feeds, question);
        if (chosen.isPresent()) {
            final boolean own = feeds.get(1).equals(chosen.get());
            UnsavedChoices.remember(context, placementTarget(b), PLACEMENT_CHOSEN, Map.of(b.group.group(),
                    String.valueOf(own)));
            return new SourceTypeGroups.Placement(own);
        }
        if (request.ownOutputFeed() == null || !consent.takesChatAnswer(context, ToolName.BUILD_TRANSLATION_XSLT.id(),
                question)) {
            throw new ToolRefusal(consent.whyInChat(context, ToolName.BUILD_TRANSLATION_XSLT.id(), question)
                    + ". Group '" + b.group.group()
                                  + "' is new: it gets a pipeline of its own ('" + pipeline + "'). " + legacy
                                  + "Ask the user where its Events go: " + String.join("; ", feeds)
                                  + ". Then call again with "
                                  + OWN_OUTPUT_FEED_ARG + "=false (the same feed) or true (an output feed of its "
                                  + "own), as they said. Nothing was saved.");
        }
        return new SourceTypeGroups.Placement(request.ownOutputFeed());
    }

    // The filters outside the build that would take Events written into the feed, said as a warning ending in a space;
    // empty for none, or where they can't be read.
    private String legacyInFeed(final ToolCallContext context, final String feed) {
        if (legacyFilters == null || NullSafe.isBlankString(feed)) {
            return "";
        }
        try {
            final List<String> said = LegacyFilters.said(legacyFilters.get().selecting(Map.of(feed,
                    Set.of(ProcessorFilters.EVENTS)), uuid -> false), context.links());
            return said.isEmpty()
                    ? ""
                    : "Warning: " + String.join(" ", said) + ". Into the same feed, it would take this group's "
                      + "Events too; an output feed of its own is out of its reach. ";
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("The filters outside the build couldn't be read: {}", e.getMessage()));
            return "";
        }
    }

    // What the user's choice of where a new group's Events go is kept under until it is saved.
    private static String placementTarget(final Build b) {
        return "group:" + b.build + "/" + b.group.group();
    }

    // What a change to a group whose pipeline is promoted makes: always a new version of it (a promoted pipeline and
    // the code it runs are never changed in place), so nothing is asked. Null for a group whose pipeline isn't
    // promoted.
    private String pipelineChoice(final Build b) {
        return groups.promotedPipeline(b.build, b.group).isPresent()
                ? SourceTypeGroups.NEW_VERSION
                : null;
    }

    // What the agent does next for a group placed now (its pipeline made, its output feed first where it has one of
    // its own), or for a change to a promoted pipeline (its working copy, or its new version, copied).
    private static Optional<String> groupNext(final Build b,
                                              final SourceTypeGroups.Placement placement,
                                              final String choice) {
        final SourceTypeGroups.Plan plan = b.group;
        if (placement != null) {
            return Optional.of((placement.ownOutputFeed()
                    ? "Make its output feed first: create_feed build=<this build> name=<a name following the feed's "
                      + "convention> stream_type=Events group='" + plan.group() + "'. Then "
                    : "") + "create_pipeline build=<this build> group='" + plan.group() + "' template=<the "
                               + "translation template>: the group's own pipeline ('"
                               + SourceTypeGroups.pipelineName(plan.feed(), plan.group()) + "' by default), its "
                               + "translationFilter.xslt the group's XSLT, translating this group's source types and "
                               + "passing over the feed's other records, counted" + (placement.ownOutputFeed()
                    ? "; its Events go to the output feed (create_pipeline sets the stream appender's feed)"
                    : "; its Events go into the feed's Events") + ".");
        }
        if (SourceTypeGroups.NEW_VERSION.equals(choice)) {
            return Optional.of("Copy the group's pipeline as its new version: copy_pipeline build=<this build> "
                               + "source_uuid=<the pipeline's uuid> new_name=<the new version's name>. It runs the "
                               + "new version of the group's XSLT saved now, and the registry's rows of the group "
                               + "move to it.");
        }
        return Optional.empty();
    }

    // What a source type group's call says of the group: its mode and source types, what its mapping left to the
    // feed's common module or kept its own, and the modules it imports.
    private static Map<String, Object> groupSaid(final Build b) {
        final Map<String, Object> said = new LinkedHashMap<>();
        said.put("name", b.group.group());
        said.put("mode", b.group.mode());
        said.put("source_types", b.group.sourceTypes());
        said.put("system_name", b.group.systemName());
        said.put("common_parts", b.mapping.module() == null
                ? List.of()
                : b.mapping.module().parts().stream().map(SourceTypeModule.CommonPart::at).toList());
        if (!b.group.notes().isEmpty()) {
            said.put("notes", b.group.notes());
        }
        return said;
    }

    // The warning for an event type the user confirmed that the mapping translates otherwise.
    private static String lostWarning(final ConfirmedEventTypes.Lost one) {
        return "confirmed event type " + one.label() + " (recognised by " + one.recognisedBy() + ", "
               + one.records() + " sample records): the user confirmed " + one.wanted() + ", but " + (one.rule()
                .isEmpty()
                ? "no rule takes it"
                : "rule '" + one.rule() + "' makes it " + one.writes()) + ". Follow what they confirmed, or, saving, "
               + "the user is asked to agree to the change";
    }

    // An event type the user confirmed (catalogue_event_types) that the mapping translates otherwise is put to them
    // before saving (otherwise confirmed logoffs may go to Unknown and a confirmed Action Other become Logon, unsaid):
    // shown in the chat, then a short form, keep the change or follow what they confirmed. What they keep is kept with
    // the XSLT, so it is asked once; without forms the review's id coming back is their agreement to keep it.
    //
    // Any other answer is the user's own words, for the agent to act on; and the same form (the same kinds, each still
    // translated as it was) is not put to them again once answered. Otherwise a user who types their own answer is
    // asked the identical form again and again, the mapping unchanged in between, until the agent writes the XSLT by
    // hand. Asked again unchanged, words that chose neither answer are put to them once as a choice of the two; an
    // answer to follow what they confirmed is a refusal saying to act on it.
    private Optional<Map<String, Object>> agreeConfirmedChanged(final ToolCall call,
                                                                final ToolCallContext context,
                                                                final Build b) {
        final Request request = b.request;
        if (b.lost.isEmpty()) {
            return Optional.empty();
        }
        final Map<String, String> before = agreedSoFar(context, b, TranslationBuilds.CONFIRMED_CHANGED);
        final List<ConfirmedEventTypes.Lost> asking = new ArrayList<>();
        for (final ConfirmedEventTypes.Lost one : b.lost) {
            if (one.writes().equals(before.get(one.key()))) {
                b.confirmedChanges.put(one.key(), one.writes());
            } else {
                asking.add(one);
            }
        }
        if (asking.isEmpty()) {
            dropAgreedLost(b);
            return Optional.empty();
        }
        final Object records = b.result.get("sample_check") instanceof final Map<?, ?> check
                ? check.get("records")
                : "?";
        final String shown = ConfirmedEventTypes.markdown(asking, records);
        final String formId = Consent.reviewId(shown);
        final String earlier = UnsavedChoices.recalled(context, b.choicesTarget(), CONFIRMED_ANSWERED).get(formId);
        final Optional<String> answer;
        if (earlier != null) {
            answer = answeredBefore(call, context, b, asking, earlier);
        } else if (!context.userQuestions().canAsk() && !Consent.wasReviewed(request.reviewed(), shown)) {
            // Without forms only: where a form can be asked, what changed is shown right above it in this call.
            final Map<String, Object> review = new LinkedHashMap<>();
            review.put("status", "needs_review");
            review.put("show_user", shown);
            review.put("review_id", formId);
            review.put("hint", showUserFirst(context) + " call build_translation_xslt again with the same "
                               + "arguments" + TranslationBuilds.CHANGES_APPLIED + " plus reviewed='" + formId
                               + "' (its review_id): a short form asks them to keep the mapping's change or follow "
                               + "what they confirmed. Without forms, the review_id given back keeps the change as "
                               + "the user's agreement: give it only once they agree."
                               + Consent.reviewNote(request.reviewed()));
            return Optional.of(review);
        } else {
            final ToolCallContext titled = context.formTitled("Confirmed event types");
            // What changed shown right above the form, in this call (one stop over /mcp).
            final String asked = ShownAgain.message(call, titled, consent, shown, "a short form asks the user to keep "
                                                                                  + "the mapping's change or follow "
                                                                                  + "what they confirmed.",
                    "This mapping translates event types you confirmed otherwise.");
            answer = consent.answer(call, titled, ToolName.BUILD_TRANSLATION_XSLT.id(), asked,
                    "Keep the mapping's change, or follow what you confirmed", List.of(KEEP_CHANGE, FOLLOW_CONFIRMED));
        }
        // No form to show: the review's id come back is the user's agreement to the change, kept as a form's answer to
        // keep it is. Kept, the next review's id (the one reviewed argument) doesn't bring this one back (or the two
        // are asked in turn round after round).
        final String given = answer.orElse(KEEP_CHANGE);
        if (startsWith(given, KEEP_CHANGE)) {
            final Map<String, String> kept = ConfirmedEventTypes.keys(asking);
            b.confirmedChanges.putAll(kept);
            UnsavedChoices.remember(context, b.choicesTarget(), TranslationBuilds.CONFIRMED_CHANGED,
                    b.confirmedChanges);
            dropAgreedLost(b);
            return Optional.empty();
        }
        UnsavedChoices.remember(context, b.choicesTarget(), CONFIRMED_ANSWERED, Map.of(formId, given));
        final Map<String, Object> result = followOrTheirWords(asking, given);
        final String held = heldChanges(b);
        if (!held.isEmpty()) {
            result.put("unsaved_changes", NullSafe.list(b.applied));
            result.put("hint", result.get("hint") + " " + held);
            result.put("next_changes_apply_to", nextChangesBase(request,
                    TranslationBuilds.ON_THE_DRAFT.equals(b.basedOn)));
        }
        return Optional.of(result);
    }

    // The changes held for the call's XSLT, as a refusal says them: listed, as it has no unsaved_changes; "" for none.
    private static String heldSaid(final Build b) {
        final String held = heldChanges(b);
        if (held.isEmpty()) {
            return "";
        }
        return " " + held.replace(" (unsaved_changes)", "") + (b.applied == null || b.applied.isEmpty()
                ? ""
                : " This call's: " + String.join("; ", b.applied) + ".");
    }

    // What is said of the changes held for the call's XSLT and not saved (this call's, listed in unsaved_changes, and
    // any an earlier call left unsaved), where there are some: a whole mapping replaces them (the user's Generator and
    // Device, held as changes, are lost when the redraft is sent whole). "" for none.
    private static String heldChanges(final Build b) {
        final boolean now = b.applied != null && !b.applied.isEmpty();
        if (!now && !b.baseUnsaved) {
            return "";
        }
        return HELD_UNSAVED + (now
                ? "this call's (unsaved_changes)" + (b.baseUnsaved
                        ? " and those an earlier call left unsaved"
                        : "")
                : "those an earlier call left unsaved") + ". A whole mapping= replaces them: carry them into it, "
               + "or send them again as changes= once it is saved.";
    }

    // The same form answered before, the mapping translating its kinds as it did then: not asked again. Words that
    // chose neither answer are put to the user once more as a choice of the two (empty without forms, refused); an
    // answer that chose to follow what they confirmed is refused, saying to act on it.
    private Optional<String> answeredBefore(final ToolCall call,
                                            final ToolCallContext context,
                                            final Build b,
                                            final List<ConfirmedEventTypes.Lost> asking,
                                            final String earlier) {
        if (!startsWith(earlier, FOLLOW_CONFIRMED)) {
            final Optional<String> chosen = consent.choose(call, context.formTitled("Event types"),
                    ToolName.BUILD_TRANSLATION_XSLT.id(),
                    "You answered: \""
                            + Consent.heading(earlier, MOST_WORDS_QUOTED) + "\". Of the event types shown in the chat "
                            + "that this mapping translates otherwise than you confirmed, which does that mean?",
                    List.of(KEEP_CHANGE, FOLLOW_CONFIRMED), "Keep the mapping's change, or follow what you confirmed");
            if (chosen.isPresent()) {
                return chosen;
            }
        }
        throw new ToolRefusal("Nothing saved, and not asked again: the user already answered this question for "
                              + "these event types (" + ToolText.list(asking.stream()
                .map(ConfirmedEventTypes.Lost::typeId)
                .distinct().toList()) + "), and the mapping still translates them as it did. Their answer: \""
                              + earlier + "\". Act on it: change the mapping so each event type's rule writes what "
                              + "they confirmed, or, where their answer leaves an event type out of this build (e.g. "
                              + "a source type parked for a later build), drop it; then call again. A changed mapping "
                              + "is checked afresh." + heldSaid(b));
    }

    // What the agent is told when the user chose to follow what they confirmed, or answered in their own words.
    private static Map<String, Object> followOrTheirWords(final List<ConfirmedEventTypes.Lost> asking,
                                                          final String given) {
        final boolean follow = startsWith(given, FOLLOW_CONFIRMED);
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", false);
        result.put("saved", null);
        if (!given.equalsIgnoreCase(FOLLOW_CONFIRMED)) {
            result.put("user_says", given);
        }
        result.put("confirmed", asking.stream()
                .map(one -> one.label() + " (recognised by " + one.recognisedBy() + "): confirmed as " + one.wanted()
                            + "; now " + one.writes() + (one.rule().isEmpty()
                        ? ""
                        : " in rule '" + one.rule() + "'"))
                .toList());
        final String again = " Called again with the mapping unchanged, this question is not put to the user again.";
        result.put("hint", "Nothing saved. " + (follow
                ? "The user wants what they confirmed followed" + (result.containsKey("user_says")
                        ? ", as they say (user_says)"
                        : "") + ": change the mapping so a rule takes each of these event types' records and writes "
                  + "what they confirmed (or, where they leave an event type out of this build, drop it), then "
                  + "build and save "
                  + "again." + again
                : "The user answered in their own words (user_says), choosing neither suggested answer. Act on "
                  + "them for each event type in confirmed: where they say how it is translated, change its rule to "
                  + "that; where they leave it out of this build (e.g. a source type parked for a later build), "
                  + "drop it. Then build and save again: a changed mapping is checked afresh. If their words don't "
                  + "change the mapping, call again with it unchanged: they are asked once more, to pick keep or "
                  + "follow."));
        return result;
    }

    private static boolean startsWith(final String text, final String prefix) {
        return text.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    // The warnings for the changes the user agreed to: answered, they are not the agent's to act on.
    private static void dropAgreedLost(final Build b) {
        final List<String> warnings = TranslationBuilds.warnings(b.result);
        b.lost.stream()
                .filter(one -> b.confirmedChanges.containsKey(one.key()))
                .forEach(one -> warnings.remove(lostWarning(one)));
    }

    // How a review's hint starts: Stroom AI's chat shows show_user itself; any other client's agent shows it.
    private static String showUserFirst(final ToolCallContext context) {
        return context.session() != null && context.session().isChat()
                ? TranslationBuilds.SHOW_USER_SHOWN
                : TranslationBuilds.SHOW_USER_FIRST;
    }

    // Unknown says what happened is not known: the user agrees to that per rule, seeing what its records hold (a form
    // when the client has them, so the model cannot agree for them). Once per rule: what the user agreed to for this
    // XSLT is kept with it, and only a rule not agreed yet, or whose conditions or reason changed since, is put to them
    // (not asked again on every save).
    private Optional<Map<String, Object>> agreeUnknown(final ToolCall call,
                                                       final ToolCallContext context,
                                                       final Build b,
                                                       final Map<String, String> agreedNow) {
        final Request request = b.request;
        List<EventRule> kept = MappingFacts.keptUnknown(b.mapping);
        final Map<String, String> agreedBefore = kept.isEmpty()
                ? Map.of()
                : builds.unknownAgreed(request.uuid(), request.build(), savedName(request));
        final String catchAllAgreed = kept.isEmpty()
                ? null
                : catchAllAgreed(buildOf(request));
        kept.forEach(rule -> {
            final String key = TranslationBuilds.unknownKey(rule);
            if (key.equals(agreedBefore.get(rule.name()))
                || (rule.catchAll() && catchAllAgreed != null && catchAllAgreed.equals(rule.allowUnknown()))) {
                agreedNow.put(rule.name(), key);
            }
        });
        kept = kept.stream().filter(rule -> !agreedNow.containsKey(rule.name())).toList();
        if (!agreedNow.isEmpty()) {
            // Not asked again, but on the record: the XSLT keeps these as Unknown on the user's earlier answer.
            auditLogProvider.get().processed(context.session(), null, "confirmation",
                    ToolName.BUILD_TRANSLATION_XSLT.id() + ": rules kept as Unknown "
                                                                                      + "on the user's earlier "
                                                                                      + "answer", "granted (earlier): "
                                                                                                  + agreedNow.keySet(),
                    true);
        }
        if (kept.isEmpty()) {
            return Optional.empty();
        }
        final Map<String, Object> check = b.result.get("sample_check") instanceof final Map<?, ?> map
                ? mapOf(map)
                : Map.of();
        if (!JsonValues.truthy(check.get("records"))) {
            // The user is asked what they agree to: which records, with which values. Without the sample the form
            // said "no sample records checked", and logoffs went to Unknown unseen.
            throw new ToolRefusal("Keeping a rule as Unknown is put to the user with the sample records it catches: "
                                  + "call again with stream_ids (the sample streams) or sample, so the check can show "
                                  + "them" + (JsonValues.truthy(check.get("note"))
                    ? " (" + check.get("note") + ")"
                    : ""));
        }
        final Map<String, Map<String, Object>> sampled = new LinkedHashMap<>();
        if (check.get("kept_unknown") instanceof final List<?> list) {
            list.stream().filter(Map.class::isInstance).map(item -> mapOf((Map<?, ?>) item))
                    .forEach(item -> sampled.put(String.valueOf(item.get("rule")), item));
        }
        // A rule keeping none of the sample Unknown (a catch-all for records the sample lacks) holds nothing to agree
        // to, so the user isn't asked to keep 'other' as Unknown for "none of the 1000" records.
        kept = kept.stream().filter(rule -> sampled.containsKey(rule.name())).toList();
        if (kept.isEmpty()) {
            return Optional.empty();
        }
        // Shown in the chat first, the form kept short ("Keep rest as Unknown (what happened is not known) in the saved
        // XSLT: rest: ..." is cryptic, and the detail too much tiny text in a form).
        final String shown = TranslationBuilds.unknownMarkdown(kept, sampled, check.get("records"), b.lost);
        if (!context.userQuestions().canAsk() && !Consent.wasReviewed(request.reviewed(), shown)) {
            // Without forms only (where a form can be asked, the records are shown right above it in this call).
            // Passed on only with this id, as promote_build's layout (not reviewed=true from the start).
            final Map<String, Object> review = new LinkedHashMap<>();
            review.put("status", "needs_review");
            review.put("show_user", shown);
            review.put("review_id", Consent.reviewId(shown));
            review.put("hint", showUserFirst(context) + " call build_translation_xslt again with the same "
                               + "arguments" + TranslationBuilds.CHANGES_APPLIED + " plus reviewed='"
                               + Consent.reviewId(shown) + "' (its review_id): a short form asks them to agree, "
                               + "or they say what to change (a rule's action instead of Unknown)."
                               + Consent.reviewNote(request.reviewed()));
            return Optional.of(review);
        }
        // The form says which records in plain words; the answer is bound to the table shown by its review id, which
        // the form doesn't show (it meant nothing to the user).
        consent.requireShown(call, context.formTitled("Unknown events"), shown,
                Consent.Request.confirmation(ToolName.BUILD_TRANSLATION_XSLT.id(),
                "Translate these records as Unknown events (what happened in them isn't known; listed in full "
                + "above)", TranslationBuilds.unknownFormDetails(kept, sampled, check.get("records")))
                .boundTo(shown));
        kept.forEach(rule -> agreedNow.put(rule.name(), TranslationBuilds.unknownKey(rule)));
        return Optional.empty();
    }

    // A catalogued build is saved only once its catalogue's catch-all is confirmed: the user agreed in its form what
    // the records no event type recognises become (otherwise, the user having declined the catch-all, the agent may
    // draft without build= and save the translation with the catch-all unconfirmed). Only a catalogue the user is taken
    // through by catalogue_event_types (its notes keep the confirmation's state): one read back from a hand-written
    // translation has no catch-all to put to them (a production pipeline's next version and a restyle would otherwise
    // be refused).
    private void refuseUnconfirmedCatchAll(final String build) {
        if (NullSafe.isBlankString(build)) {
            return;
        }
        final Catalogue catalogue = SourceNotes.catalogue(builds.notesInBuild(build));
        if (catalogue == null || catalogue.catchAll().confirmed() || !builds.catalogueConfirmedThroughTool(build)) {
            return;
        }
        throw new ToolRefusal("Nothing saved: build '" + build + "' has a catalogue of event types whose catch-all "
                              + "(what the uncatalogued records, those no event type recognises, become) the user "
                              + "hasn't confirmed. Call catalogue_event_types build=" + build + " confirm=true: a "
                              + "short form asks them. If they declined it, ask them in the chat what those records "
                              + "should become and call catalogue_event_types again with their answer. Then "
                              + "draft_translation_mapping build=" + build + ", which follows the catalogue, and "
                              + "save its mapping.");
    }

    // The agreement the user gave the catalogue's catch-all in catalogue_event_types's form (its allow_unknown), or
    // null when the build's catch-all isn't confirmed: the catch-all rule carrying it is not put to them again
    // (otherwise the same records are asked about in two forms).
    private String catchAllAgreed(final String build) {
        if (NullSafe.isBlankString(build)) {
            return null;
        }
        final Map<String, Object> notes = builds.notesInBuild(build);
        final Catalogue catalogue = SourceNotes.catalogue(notes);
        // As the draft writes it on the catch-all rule.
        return catalogue != null && catalogue.catchAll().confirmed()
                ? SourceNotes.catchAllReason(notes, catalogue)
                : null;
    }

    // A user's Id whose sample values carry a domain (domain.com\sam.lee) is put to the user, before saving: split it,
    // the account name in the Id and the domain in the Domain beside it, or keep it whole. Telling only the agent lets
    // it through (SecretServer's Ids keeping the domain, say). The choice is kept with the XSLT, so a field is asked
    // about once (again only if it goes into other Ids); without forms the warning is left for the agent.
    private boolean splitDomains(final ToolCall call, final ToolCallContext context, final Build b) {
        final Request request = b.request;
        if (b.qualified == null || b.qualified.isEmpty()) {
            return false;
        }
        final Map<String, String> before = new LinkedHashMap<>(agreedSoFar(context, b,
                TranslationBuilds.DOMAIN_CHOSEN));
        // The latest word wins: the user's answer as the call gives it, or the call's changes undoing a split
        // (otherwise, the user having said in the chat to keep the Ids whole, the "Split" kept with the XSLT splits
        // them again on every save).
        for (final LocalCheck.QualifiedIds found : b.qualified) {
            if (request.domainSplit() != null) {
                before.put(DomainSplits.key(found), request.domainSplit());
            } else if (DomainSplits.undoneIn(request.changes(), found)) {
                before.put(DomainSplits.key(found), DomainSplits.KEEP);
            }
        }
        if (!ok(b) || (request.build() == null && request.uuid() == null)) {
            // Not asked now, but what the user answered before still answers the warning (rather than asking again on
            // each round of fixing other problems).
            b.qualified.stream()
                    .filter(found -> before.containsKey(DomainSplits.key(found)))
                    .forEach(found -> b.domainChoices.put(DomainSplits.key(found),
                            before.get(DomainSplits.key(found))));
            return false;
        }
        // One question for the fields not answered before, the answer for them all (an Id written from two fields, By
        // User in some rules and Target User in others, is not asked about twice in a row).
        final List<LocalCheck.QualifiedIds> unasked = b.qualified.stream()
                .filter(found -> !before.containsKey(DomainSplits.key(found)))
                .toList();
        // An aggregated feed's groups write their users' Ids one way: the feed's answer, where its groups (and this
        // XSLT for other fields) agree, is applied unasked; the user is asked where they differ or none has answered.
        final Map<String, List<String>> feedAnswers = unasked.isEmpty()
                ? Map.of()
                : feedDomainAnswers(b, unasked, before);
        final Optional<String> answer;
        if (unasked.isEmpty()) {
            answer = Optional.empty();
        } else if (feedAnswers.size() == 1) {
            answer = Optional.of(feedAnswers.keySet().iterator().next());
            b.domainNote = "Not asked: the users' Ids are written as the feed's groups write them (" + answer.get()
                           + ", as in " + ToolText.list(feedAnswers.get(answer.get())) + "). Only if the user "
                           + "says otherwise in the chat, call again with " + DOMAIN_SPLIT_ARG + " as they say.";
        } else {
            final String differ = feedAnswers.isEmpty()
                    ? ""
                    : "The feed's groups differ: " + feedAnswers.entrySet().stream()
                            .map(entry -> entry.getKey() + " in " + ToolText.list(entry.getValue()))
                            .collect(Collectors.joining("; ")) + ".";
            // The fields shown before the form, its message short.
            final String build = buildOf(request);
            final BuildRecords records = buildRecords == null
                    ? null
                    : buildRecords.get();
            if (context.userQuestions().canAsk()) {
                final Optional<Map<String, Object>> showing = ShownAgain.showFirst(call, context, consent, records,
                        build, DOMAIN_SHOWN, DomainSplits.detail(unasked, differ), b.startedMs, "a short form asks "
                                                                                              + "the user whether to "
                                                                                              + "split the domain off "
                                                                                              + "the users' Ids.");
                if (showing.isPresent()) {
                    b.domainShowing = showing.get();
                    return false;
                }
            }
            final String question = DomainSplits.shortQuestion(unasked);
            answer = consent.choose(call, context.formTitled("Split user domains"),
                    ToolName.BUILD_TRANSLATION_XSLT.id(), question,
                    List.of(DomainSplits.SPLIT, DomainSplits.KEEP), DomainSplits.PROMPT);
        }
        TranslationMapping mapping = b.mapping;
        final List<String> done = new ArrayList<>();
        for (final LocalCheck.QualifiedIds found : b.qualified) {
            final String key = DomainSplits.key(found);
            final Optional<String> chosen = before.containsKey(key)
                    ? Optional.of(before.get(key))
                    : answer;
            if (chosen.isEmpty()) {
                // No form: the warning is the agent's.
                continue;
            }
            b.domainChoices.put(key, chosen.get());
            if (DomainSplits.KEEP.equals(chosen.get())) {
                // The user's answer: the warning to the agent is answered.
                final List<String> warnings = TranslationBuilds.warnings(b.result);
                found.paths().forEach(path -> warnings.removeIf(warning -> warning.startsWith(
                        "sample: " + path + " takes field '" + found.field() + "', whose values are "
                        + "domain-qualified")));
                continue;
            }
            final DomainSplits.Split split = DomainSplits.split(mapping, found, b.schema);
            mapping = split.mapping();
            split.done().forEach(line -> done.add("the domain split off '" + found.field() + "', as the user chose: "
                                                  + line));
        }
        // Kept now, as this call may yet fail before the XSLT is saved with them.
        UnsavedChoices.remember(context, b.choicesTarget(), TranslationBuilds.DOMAIN_CHOSEN, b.domainChoices);
        if (done.isEmpty()) {
            return false;
        }
        b.mapping = mapping;
        final List<String> applied = new ArrayList<>(NullSafe.list(b.applied));
        applied.addAll(done);
        b.applied = applied;
        return true;
    }

    // The user said in the chat to keep their Ids whole (domain_split Keep): a split the mapping has is undone, so
    // the sample check finds the Ids again and the answer is kept for them.
    private static void unsplitDomains(final Build b) {
        if (!DomainSplits.KEEP.equals(b.request.domainSplit())) {
            return;
        }
        final DomainSplits.Split unsplit = DomainSplits.unsplit(b.mapping);
        if (unsplit.done().isEmpty()) {
            return;
        }
        b.mapping = unsplit.mapping();
        final List<String> applied = new ArrayList<>(NullSafe.list(b.applied));
        unsplit.done().forEach(line -> applied.add("the users' Ids kept whole, as the user said: " + line));
        b.applied = applied;
    }

    // The answers the feed's groups give the domain question, with this XSLT's own answers for its other Ids: a
    // group's build only. Any other XSLT asks again for a field going into other Ids, as before.
    private Map<String, List<String>> feedDomainAnswers(final Build b,
                                                        final List<LocalCheck.QualifiedIds> unasked,
                                                        final Map<String, String> before) {
        final Map<String, List<String>> answers = new TreeMap<>();
        if (b.group == null) {
            return answers;
        }
        final Set<String> fields = new LinkedHashSet<>();
        b.qualified.forEach(found -> fields.add(found.field()));
        groups.domainAnswers(b.build, b.group, fields).forEach((answer, docs) ->
                answers.computeIfAbsent(answer, key -> new ArrayList<>()).addAll(docs));
        final Set<String> asked = new LinkedHashSet<>();
        unasked.forEach(found -> asked.add(DomainSplits.key(found)));
        before.forEach((key, answer) -> {
            if (!asked.contains(key) && List.of(DomainSplits.SPLIT, DomainSplits.KEEP).contains(answer)) {
                final List<String> docs = answers.computeIfAbsent(answer, k -> new ArrayList<>());
                if (!docs.contains("this XSLT")) {
                    docs.add("this XSLT");
                }
            }
        });
        return answers;
    }

    // Values in the sample that look like stand-ins for none ('-', 'N/A', ...) are put to the user, before saving, all
    // in one form: leave each out (nil_values) or keep it as written. Otherwise W3C logs' '-' for a missing address
    // goes on into an Elasticsearch ip field, which refuses the documents. The choices are kept with the XSLT, so a
    // value is asked about once; without forms the warning is left for the agent.
    private boolean leavePlaceholdersOut(final ToolCall call, final ToolCallContext context, final Build b) {
        final Request request = b.request;
        if (b.placeholders == null || b.placeholders.isEmpty()) {
            return false;
        }
        final Map<String, String> before = agreedSoFar(context, b, TranslationBuilds.PLACEHOLDERS_CHOSEN);
        if (!ok(b) || (request.build() == null && request.uuid() == null)) {
            // Not asked now, but what the user answered before still answers the warning (rather than asking again on
            // each round of fixing other problems).
            b.placeholders.stream()
                    .filter(found -> before.containsKey(found.value()))
                    .forEach(found -> b.placeholderChoices.put(found.value(), before.get(found.value())));
            return false;
        }
        // A value whose fields are the only source of an element the schema requires, left out, leaves those events
        // without it (as "Leave out" recommended for '-' in the only host field, EventSource/Device's, would). The
        // sender can stand in for a Device; nothing for another element, so such a value is kept as written, not asked
        // about.
        final Map<String, List<String>> emptied = RequiredSources.emptied(b.mapping, b.schema, b.placeholders);
        final Map<String, List<String>> device = new LinkedHashMap<>();
        final Map<String, List<String>> keptForSchema = new LinkedHashMap<>();
        emptied.forEach((value, paths) -> (List.of(RequiredSources.DEVICE).equals(paths)
                ? device
                : keptForSchema).put(value, paths));
        final List<Placeholders.Found> unasked = b.placeholders.stream()
                .filter(found -> !before.containsKey(found.value()) && !keptForSchema.containsKey(found.value()))
                .toList();
        final Map<String, String> answers = unasked.isEmpty()
                ? Map.of()
                : PlaceholderChoices.byValue(unasked, consent.chooseEach(call, context.formTitled("Stand-in values"),
                        ToolName.BUILD_TRANSLATION_XSLT.id(), PlaceholderChoices.INTRO,
                        PlaceholderChoices.questions(unasked, PlaceholderChoices.OPTIONS, device)).orElse(Map.of()));
        final List<String> leaveOut = new ArrayList<>();
        final Set<String> fallBack = new LinkedHashSet<>();
        final List<String> applied = new ArrayList<>(NullSafe.list(b.applied));
        for (final Placeholders.Found found : b.placeholders) {
            if (keptForSchema.containsKey(found.value())) {
                b.placeholderChoices.put(found.value(), PlaceholderChoices.KEEP);
                applied.add("'" + found.value() + "' kept as written: its fields are the only source of "
                            + String.join(", ", keptForSchema.get(found.value())) + ", which the schema requires, "
                            + "so left out those events would fail validation");
                continue;
            }
            final String chosen = before.containsKey(found.value())
                    ? before.get(found.value())
                    : answers.get(found.value());
            if (chosen == null) {
                // No form: the warning is the agent's.
                if (device.containsKey(found.value())) {
                    TranslationBuilds.warnings(b.result).add("sample: '" + found.value() + "' is in the only "
                                                             + "fields EventSource/Device is written from: left "
                                                             + "out alone, those events have no Device, which the "
                                                             + "schema requires. Ask the user: keep it, or leave it "
                                                             + "out (nil_values) with meta_fallback ['RemoteHost', "
                                                             + "'RemoteAddress'] on its Device entry, the sender "
                                                             + "standing in");
                }
                continue;
            }
            b.placeholderChoices.put(found.value(), chosen);
            if (PlaceholderChoices.LEAVE_OUT.equals(chosen) || PlaceholderChoices.DEVICE_FALLBACK.equals(chosen)) {
                leaveOut.add(found.value());
            }
            if (PlaceholderChoices.DEVICE_FALLBACK.equals(chosen)) {
                fallBack.addAll(found.fields());
            }
        }
        // Kept now, as this call may yet fail before the XSLT is saved with them.
        UnsavedChoices.remember(context, b.choicesTarget(), TranslationBuilds.PLACEHOLDERS_CHOSEN,
                b.placeholderChoices);
        b.applied = applied;
        if (leaveOut.isEmpty()) {
            return false;
        }
        b.mapping = PlaceholderChoices.leaveOut(b.mapping, leaveOut);
        leaveOut.forEach(value -> applied.add("'" + value + "' left out where a field holds it (nil_values), as "
                                              + "the user chose"));
        if (!fallBack.isEmpty()) {
            b.mapping = RequiredSources.withDeviceFallback(b.mapping, fallBack);
            applied.add("EventSource/Device written from the sender's name or address (meta_fallback RemoteHost, "
                        + "RemoteAddress) for a record whose " + String.join(", ", fallBack) + " holds none, as the "
                        + "user chose");
        }
        return true;
    }

    // What the user has chosen for the XSLT: what was saved with it, and what they chose since in this session, which
    // the XSLT may not have been saved with yet (see UnsavedChoices).
    private Map<String, String> agreedSoFar(final ToolCallContext context, final Build b, final String block) {
        final Request request = b.request;
        final Map<String, String> agreed = new LinkedHashMap<>(builds.agreed(block, request.uuid(), request.build(),
                savedName(request)));
        agreed.putAll(UnsavedChoices.recalled(context, b.choicesTarget(), block));
        return agreed;
    }

    // The warnings to the agent about what the user has answered (a domain kept on Ids, a stand-in for none), which the
    // sample's second check, after the mapping changed as the user chose, brings back (otherwise 'N/A' kept is warned
    // about again once '-' is left out).
    private static void dropAnswered(final Build b) {
        final List<String> warnings = TranslationBuilds.warnings(b.result);
        b.placeholderChoices.keySet().forEach(value ->
                warnings.removeIf(warning -> warning.startsWith("sample: placeholder '" + value + "' in ")));
        NullSafe.list(b.qualified).stream()
                .filter(found -> DomainSplits.KEEP.equals(b.domainChoices.get(DomainSplits.key(found))))
                .forEach(found -> found.paths().forEach(path -> warnings.removeIf(warning -> warning.startsWith(
                        "sample: " + path + " takes field '" + found.field() + "', whose values are "
                        + "domain-qualified"))));
    }

    private static void withChanges(final Build b) {
        if (b.applied != null && !b.applied.isEmpty()) {
            b.result.put("changes_applied", b.applied);
        }
        if (b.domainNote != null) {
            b.result.put(DOMAIN_SPLIT_ARG, b.domainNote);
        }
        if (b.basedOn != null) {
            b.result.put("changes_applied_to", b.basedOn);
        }
        if (b.fromAnEarlierSession != null) {
            b.result.put("changes_applied_to_one", b.fromAnEarlierSession);
        }
        if (!Boolean.TRUE.equals(b.result.get("ok"))) {
            b.result.put("next_changes_apply_to", nextChangesBase(b.request,
                    TranslationBuilds.ON_THE_DRAFT.equals(b.basedOn)));
        }
    }

    // What the next changes= start from after a build that failed: this call's mapping, kept for its XSLT, not the
    // draft or the saved XSLT (otherwise the agent can't tell, and re-sends whole mappings).
    private static String nextChangesBase(final Request request, final boolean onTheDraft) {
        if (request.target().isEmpty()) {
            return onTheDraft
                    ? "the session's draft again, as drafted: without uuid, or build and name, this call's changes "
                      + "aren't kept. Give build and name to keep them."
                    : "nothing: without uuid, or build and name, this call's mapping isn't kept. Give the whole "
                      + "mapping again, or build and name.";
        }
        return "this call's mapping (with any changes it applied), kept for " + (request.uuid() != null
                ? "XSLT " + request.uuid() + ": the next changes= with the same uuid"
                : "'" + (request.name() == null
                        ? request.group()
                        : request.name()) + "' in build "
                  + request.build() + ": the next changes= with the same build and " + (request.name() == null
                        ? "group"
                        : "name")) + " start from it, not from the draft or the saved XSLT.";
    }

    /// The plain-words explanation of each rule's required elements left out when their inputs are empty, for the
    /// agent to give the user when it asks about defaults: the event type, the elements, how many sample records the
    /// rule takes, what an empty input in a live record does, and the default that avoids it.
    ///
    /// @param warnings    The generator's warnings, as they stand after the sample check.
    /// @param ruleRecords How many sample records each rule takes, or null where the check didn't count them.
    /// @return One sentence or two per rule; none for no such warning.
    static List<String> requiredExplained(final List<String> warnings, final Map<String, Integer> ruleRecords) {
        final List<String> out = new ArrayList<>();
        XsltGenerator.requiredLeftOut(warnings).forEach((rule, paths) -> {
            final Integer taken = ruleRecords == null
                    ? null
                    : ruleRecords.getOrDefault(rule, 0);
            final String fields = paths.size() == 1
                    ? "that field is"
                    : "those fields are";
            final String sample = taken == null
                    ? "The sample wasn't checked for it"
                    : taken == 0
                            ? "The sample has no records of this event type, so it can't show whether " + fields
                              + " ever empty"
                            : "The sample has " + taken + " record(s) of this event type";
            out.add("Event type '" + rule + "': the schema requires " + String.join(", ", paths) + " in every "
                    + "event, and this translation fills " + (paths.size() == 1
                    ? "it"
                    : "them") + " from fields of the record. " + sample + ". A live record whose field is empty "
                    + "would give an event without " + (paths.size() == 1
                    ? "it"
                    : "them") + ", which fails the schema: Stroom reports an error for that record. A default value "
                    + "for each element (written when the field is empty) avoids that.");
        });
        return out;
    }

    private static void hint(final Build b) {
        final Request request = b.request;
        if (!ok(b)) {
            b.result.put("hint", TranslationBuilds.fixHint(request.uuid(), request.build(), request.name()));
        } else if (b.saved != null) {
            if (request.uuid() != null) {
                // A change to an events pipeline reaches the pipelines that read its Events.
                b.result.put("follow_on", "This changes an events pipeline: once it has written Events with the "
                                          + "change (step, or reprocess_streams in a build), review_coverage "
                                          + "pipeline_uuid=<its pipeline> events_stream_ids=<those Events> reviews "
                                          + "the pipelines that read its Events (indexing, CEF output): what each "
                                          + "lacks, their documentation, and for Elasticsearch what the cluster's "
                                          + "admin must do before streams are indexed again.");
            }
            b.result.put("hint", "Saved with its mapping as '" + b.saved.get("name") + "' (" + b.saved.get("uuid")
                                 + "). If no pipeline uses it yet, create_pipeline (it takes the build's XSLT); then "
                                 + "step_sample over every sample stream. To change it, call again with uuid='"
                                 + b.saved.get("uuid") + "' and changes= only the rules or entries that change.");
        } else {
            b.result.put("hint", "Save it by calling again with build and name (or uuid to replace the one saved "
                                 + "before): it is kept with this mapping, so write_documentation can regenerate the "
                                 + "Field mapping section from it and later changes start from the mapping, and the "
                                 + "XSLT need not pass through you. Then step_sample. To try code without saving it, "
                                 + "step_sample takes draft_code (the XSLT is at xslt_path in the workspace).");
        }
        if (b.result.containsKey(REQUIRED_EXPLAINED) && b.result.get("hint") instanceof final String hint) {
            b.result.put("hint", hint + " If you ask the user about the required elements warned of as left out "
                                 + "when their fields are empty, give them " + REQUIRED_EXPLAINED + " in plain words "
                                 + "and offer a default value per element; it stays a warning, not a form.");
        }
    }

    // Inferred over all the samples together, as build_data_splitter infers it.
    private static SplitterSpec inferredSpec(final List<String> samples) {
        try {
            return SplitterDryRun.inferSpec(samples).spec();
        } catch (final ToolRefusal | IllegalArgumentException e) {
            return null;
        }
    }

    private static boolean ok(final Build b) {
        return Boolean.TRUE.equals(b.result.get("ok"));
    }

    private static Map<String, Object> mapOf(final Map<?, ?> map) {
        final Map<String, Object> out = new LinkedHashMap<>();
        map.forEach((key, value) -> out.put(String.valueOf(key), value));
        return out;
    }


    // --------------------------------------------------------------------------------


    /// A call's arguments, read.
    ///
    /// @param mapping         The mapping as given (a map, a list or text), or null.
    /// @param changes         The changes as given, or null.
    /// @param schemaVersion   The event-logging version given, or null.
    /// @param feeds           The feeds the translation is for.
    /// @param pipelineUuid    The pipeline to step for field_mapping, or null.
    /// @param streamIds       The sample streams.
    /// @param maxRecords      The records to step for field_mapping.
    /// @param fieldMapping    True to preview the Field mapping section.
    /// @param samples         The sample's texts given, or null.
    /// @param splitter        The Data Splitter spec given, or null.
    /// @param build           The build to save in, or null.
    /// @param name            The new XSLT's name, or null.
    /// @param uuid            The XSLT to replace, or null.
    /// @param includeXslt     True to return the code when saving.
    /// @param reviewed        What was given as reviewed, or null.
    /// @param change          What this change is, or null.
    /// @param discardHandEdit True when the user said to drop their hand edit.
    /// @param handEditChoices The user's answers about fields edited by hand, or null.
    /// @param group           A source type group's name, or null.
    /// @param sourceTypes     The group's source types given (none: the build's scope's).
    /// @param pipeline        For a group whose pipeline is promoted, change or new_version as the user chose
    ///                        where no form can be shown, or null.
    /// @param ownOutputFeed   For a new group, true when the user wants its Events in a feed of its own, false for
    ///                        the feed's Events; null when not given.
    /// @param references      The reference data a group's lookups read, or null for those the registry has.
    /// @param domainSplit     The user's word in the chat on splitting the domain off users' Ids, or null.
    /// @param feedGenerator   An aggregated feed's own Generator, as the user gave it in the chat, or null.
    record Request(Object mapping,
                   Object changes,
                   String schemaVersion,
                   List<String> feeds,
                   String pipelineUuid,
                   List<Long> streamIds,
                   int maxRecords,
                   boolean fieldMapping,
                   List<String> samples,
                   SplitterSpec splitter,
                   String build,
                   String name,
                   String uuid,
                   boolean includeXslt,
                   Object reviewed,
                   String change,
                   boolean discardHandEdit,
                   Map<String, String> handEditChoices,
                   String group,
                   List<String> sourceTypes,
                   Boolean ownOutputFeed,
                   List<Map<String, Object>> references,
                   String domainSplit,
                   String feedGenerator) {

        /// Reads a call's arguments.
        ///
        /// @param call The call.
        /// @param tool The tool, to read its arguments with.
        /// @return The call's request.
        /// @throws ToolRefusal if max_records is out of range, or the splitter isn't a spec.
        static Request of(final ToolCall call, final BuildTranslationXsltTool tool) {
            final Integer max = tool.intArg(call, MAX_RECORDS_ARG);
            if (max != null && (max < 1 || max > MAX_RECORDS)) {
                throw new ToolRefusal("max_records is 1 to " + MAX_RECORDS + ", not " + max);
            }
            return new Request(ToolArgs.raw(call, MAPPING_ARG),
                    ToolArgs.raw(call, CHANGES_ARG),
                    tool.stringArg(call, SCHEMA_VERSION_ARG),
                    stringListArg(call, FEEDS_ARG),
                    tool.stringArg(call, PIPELINE_UUID_ARG),
                    StartOnboardingTool.streamIds(call, STREAM_IDS_ARG),
                    max == null
                            ? DEFAULT_RECORDS
                            : max,
                    ToolArgs.flag(call, FIELD_MAPPING_ARG),
                    samples(ToolArgs.raw(call, SAMPLE_ARG)),
                    splitter(ToolArgs.raw(call, SPLITTER_ARG)),
                    tool.stringArg(call, BUILD_ARG),
                    tool.stringArg(call, NAME_ARG),
                    tool.stringArg(call, UUID_ARG),
                    ToolArgs.flag(call, INCLUDE_XSLT_ARG),
                    ToolArgs.raw(call, REVIEWED_ARG),
                    tool.stringArg(call, CHANGE_ARG),
                    ToolArgs.flag(call, DISCARD_HAND_EDIT_ARG),
                    TranslationArgs.handEditChoices(call),
                    tool.stringArg(call, GROUP_ARG),
                    stringListArg(call, SOURCE_TYPES_ARG),
                    ToolArgs.raw(call, OWN_OUTPUT_FEED_ARG) == null
                            ? null
                            : ToolArgs.flag(call, OWN_OUTPUT_FEED_ARG),
                    references(ToolArgs.raw(call, REFERENCES_ARG)),
                    DomainSplits.answerOf(tool.stringArg(call, DOMAIN_SPLIT_ARG)).orElse(null),
                    tool.stringArg(call, FEED_GENERATOR_ARG));
        }

        // The reference data a group's lookups read, as the registry keeps them; null when none were given.
        private static List<Map<String, Object>> references(final Object given) {
            if (given == null) {
                return null;
            }
            final List<Map<String, Object>> out = new ArrayList<>();
            for (final PipelineWrites.ReferenceRequest reference : PipelineWrites.ReferenceRequest.listOf(given,
                    REFERENCES_ARG)) {
                final Map<String, Object> kept = new LinkedHashMap<>();
                kept.put("feed", reference.feed());
                if (reference.loaderPipeline() != null) {
                    kept.put("loader_pipeline", reference.loaderPipeline());
                }
                if (reference.isContext()) {
                    kept.put("stream_type", reference.streamType());
                }
                out.add(kept);
            }
            return out;
        }

        /// @return The XSLT the mapping is sent for: its uuid, `build/name`, a source type group's given no name
        /// `build/group` (its XSLT is saved under the group's pipeline's name), or "".
        String target() {
            if (uuid != null) {
                return uuid;
            }
            // A group's call with no name still has a target; otherwise the user's answer to one form is kept nowhere,
            // and two reviews are asked in turn for ever.
            final String named = NullSafe.isNonBlankString(name)
                    ? name
                    : group;
            return build != null && named != null
                    ? build + "/" + named
                    : "";
        }

        // The sample as given: one text, or a list of texts.
        private static List<String> samples(final Object given) {
            if (given == null) {
                return null;
            }
            if (given instanceof final List<?> list) {
                if (list.isEmpty()) {
                    // "sample": [] is no sample (taken as one, 0 records would be checked and the save return ok).
                    return null;
                }
                return list.stream().map(item -> item == null
                        ? ""
                        : String.valueOf(item)).toList();
            }
            return List.of(String.valueOf(given));
        }

        /// @param given The splitter argument as build_data_splitter gave it (its spec), as JSON text or a map.
        /// @return The spec, or null if none was given.
        /// @throws ToolRefusal if it isn't a Data Splitter spec.
        @SuppressWarnings("unchecked")
        static SplitterSpec splitter(final Object given) {
            if (given == null) {
                return null;
            }
            try {
                final Object value = given instanceof final String text
                        ? ToolJson.loads(text)
                        : given;
                if (value instanceof final Map<?, ?> map) {
                    return SplitterSpec.fromMap((Map<String, ?>) map);
                }
            } catch (final RuntimeException e) {
                throw new ToolRefusal("splitter is not a Data Splitter spec (build_data_splitter's spec): "
                                      + e.getMessage());
            }
            throw new ToolRefusal("splitter is not a Data Splitter spec (build_data_splitter's spec): give it as an "
                                  + "object");
        }
    }

    // What a call works out as it goes.
    private static final class Build {

        private final Request request;
        private TranslationMapping mapping;
        private List<String> unknownKeys = List.of();
        private List<LocalCheck.QualifiedIds> qualified;
        private Map<String, Object> sent;
        private final Map<String, String> domainChoices = new LinkedHashMap<>();
        private List<ConfirmedEventTypes.Lost> lost = List.of();
        // The contradictions of the catalogue's event types not yet confirmed, from the sample check; null before it.
        private List<String> contradictions;
        private final Map<String, String> confirmedChanges = new LinkedHashMap<>();
        private List<Placeholders.Found> placeholders;
        private final Map<String, String> placeholderChoices = new LinkedHashMap<>();
        // What the sample check read and worked out, for its check again once the user's answers change the mapping.
        private MappingSampleCheck.Earlier earlierCheck;
        private List<String> applied;
        // True where the mapping changes= went into was one an earlier call left unsaved.
        private boolean baseUnsaved;
        private String basedOn;
        // Where a new group's Events go, when asked before the sample check (placementAsked).
        private SourceTypeGroups.Placement placement;
        private boolean placementAsked;
        // When the mapping changes= applied to came from an earlier session of the user's, kept with the build.
        private String fromAnEarlierSession;
        private String version;
        private String change;
        private EventSchema schema;
        private Map<String, Object> result;
        private Map<String, Object> saved;
        // A source type group's: how it is built, and its build.
        private SourceTypeGroups.Plan group;
        // Why an EventSource answer kept with the build was refused (the feed's name as its Generator), by element.
        private final Map<String, String> refusedAnswers = new LinkedHashMap<>();
        // What the EventSource check said of the user's answers not used, or rows left to ask in the chat.
        private final List<String> eventSourceSaid = new ArrayList<>();
        // What placing a group said of the arguments it was given (one ignored, say).
        private final List<String> placementNotes = new ArrayList<>();
        // Said when the domain question was answered by the feed's groups, not asked.
        private String domainNote;
        // The users' Ids that carry a domain, shown before their form for a client over /mcp: the call's result.
        private Map<String, Object> domainShowing;
        // When the call started, before its own work: a table shown within ShownAgain.SHOWN_FRESH_MS of it is in
        // view for its form.
        private final long startedMs = System.currentTimeMillis();
        // The old/new lists written per property in the snapshots, in words (SnapshotChanges).
        private List<String> snapshotChanges = List.of();
        private String build;

        private Build(final Request request) {
            this.request = request;
            this.change = request.change();
        }

        // Where the user's answers in this call are kept until the XSLT is saved: the call's own target, else, for a
        // source type group the build's scope names (no name or group given), the build and the group planned
        // (otherwise kept nowhere, two reviews are asked in turn, round after round).
        private String choicesTarget() {
            final String target = request.target();
            if (NullSafe.isNonBlankString(target) || build == null || group == null
                || NullSafe.isBlankString(group.group())) {
                return target;
            }
            return build + "/" + group.group();
        }
    }


    // The texts a save's sample check reads, null for none; the streams they were read from (none where given); what
    // reading them for a scope said, or null.
    private record SaveSample(List<String> texts, List<Long> streamIds, Object scopeSaid) {

    }


    // The Data Splitter spec a save's sample is read with, or null; true where it was inferred from the sample.
    private record ReadWith(SplitterSpec splitter, boolean inferred) {

    }
}
