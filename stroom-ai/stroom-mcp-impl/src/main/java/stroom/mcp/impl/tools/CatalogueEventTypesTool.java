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
import stroom.ai.impl.tools.FormPlaceholders;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.LargeResults;
import stroom.ai.impl.tools.ModelSideCalls;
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
import stroom.ai.impl.tools.ToolSchema.StringSchema;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.CatalogueCheck;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult;
import stroom.ai.impl.tools.catalogue.CatalogueDiff;
import stroom.ai.impl.tools.catalogue.CatalogueSeed;
import stroom.ai.impl.tools.catalogue.CatalogueValidation;
import stroom.ai.impl.tools.catalogue.EventMeaning;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.catalogue.Placement;
import stroom.ai.impl.tools.catalogue.TimelineRoles;
import stroom.ai.impl.tools.draft.FieldPlacements;
import stroom.ai.impl.tools.draft.GroupCatalogues;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.sample.JsonStringValues;
import stroom.ai.impl.tools.sample.KindFields;
import stroom.ai.impl.tools.sample.SourceTypeProfiles;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.ai.impl.tools.time.UserTimeZones;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiToolCategory;
import stroom.docref.DocRef;
import stroom.mcp.impl.tools.manual.ManualLookup;
import stroom.security.shared.DocumentPermission;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/// `catalogue_event_types` (replacing classify_kinds; stroom-ai/DESIGN.md, Event type catalogue): the source's
/// catalogue of event types, in its build's source notes. The agent proposes the event types; the tool gives it the
/// evidence, checks every proposal mechanically against every sampled record of the build's scope, and puts them to
/// the user to confirm.
///
/// * **No proposals**: the evidence ([CatalogueEvidence]: the fields that tell records apart, the records' shapes,
///   examples, the draft's seed) and the catalogue so far, with its check.
/// * **proposals**: `add`, `change` or `remove` event types by TypeId ([CatalogueProposals]), then the whole catalogue
///   checked ([CatalogueCheck]) against the scope's records as processing reads them: compact (counts and problems),
///   the full listing of what was recorded saved to the workspace. A proposal whose event type the check finds a
///   problem in is refused by its TypeId, the rest recorded; overlaps and event types that may be several are recorded,
///   and refuse confirmation until fixed.
/// * **confirm**: the next set put to the user, shown in the chat first (`needs_showing`), then a short form ("Accept
///   all N event types, or type your amendments, or ask about any of them"): at most three sets, then the catch-all for
///   uncatalogued records (never many forms). The high-confidence, the medium, then the low event types, however many,
///   each one set shown as a summary by action with those worth a look row by row ([CatalogueSummary]: every medium and
///   low one is, as far as the rows listed go, and every one amended since the set was shown); every row in the source
///   notes' "Event types" table, which the summary and the form refer to. A confirmation, given only in its form:
///   amendments come back for the agent to propose (`op: change`), and the set is put to the user again. A set with
///   timeline roles the agent proposed is confirmed only once those are answered too, in a form of their own after the
///   set's, their table shown first, the user's role changes typed under its answers; a change of the roles alone after
///   the set is accepted asks only the roles again. A client that can't show forms confirms through `needs_review` and
///   its `review_id`.
/// * **explain**: what the user asked about while confirming (they may ask for examples or clarification on any item
///   presented): an event type by TypeId, or a group of the summary by its action element, each its meaning, how it is
///   recognised, how it is translated, its records and a few of them as read. It changes nothing: the agent answers in
///   the chat and puts the set to the user again. A message the user types instead of answering the form is the agent's
///   to read: a question is answered so, a change proposed, and acceptance is only ever the form's.
///
/// The survey comes first: it alone finds an aggregated feed's source type field.
class CatalogueEventTypesTool extends AbstractBuiltInTool {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(CatalogueEventTypesTool.class);

    /// A result's status: the evidence listed.
    static final String LISTED = "listed";
    /// A result's status: proposals checked.
    static final String CHECKED = "checked";
    /// A result's status: a set waits for the user (amended, or its table to show first).
    static final String NEEDS_CONFIRMATION = "needs_confirmation";
    /// A result's status: a set's table for the chat to show as it is, before its form.
    static final String NEEDS_SHOWING = "needs_showing";
    /// A result's status: a set for a client without forms to show, then confirm with its review id.
    static final String NEEDS_REVIEW = "needs_review";
    /// A result's status: the next set leaves an element the schema requires empty, for the agent to place first.
    static final String NEEDS_PLACEMENTS = "needs_placements";
    /// A result's status: the user gave corrections to the suggested placements, for the agent to act on.
    static final String NEEDS_CORRECTIONS = "needs_corrections";
    /// A result's status: every event type and the catch-all confirmed.
    static final String CONFIRMED = "confirmed";
    /// The result's key saying what was dropped of a catalogue recorded under an old source type field.
    static final String DROPPED_WITH_FIELD = "dropped_with_old_field";
    /// The result's key, with a section's proposals: the section's documented messages without an event type of
    /// their own.
    static final String WITHOUT_OWN_TYPE = "messages_without_own_type";
    /// A result's status: the catalogue keeps no event type (only drop rules), and the user wants records kept.
    static final String NEEDS_EVENT_TYPES = "needs_event_types";
    /// The question put to the user when the catalogue keeps no event type.
    static final String ALL_DROPPED_QUESTION = "Should the catalogue keep no event type, as its drop rules say?";
    /// The answer that keeps records: event types to propose.
    static final String KEEP_SOME = "No: catalogue the event types to keep (recommended)";
    /// The question put to the user when no event type is catalogued.
    static final String NONE_CATALOGUED_QUESTION = "No event types are catalogued. Go on?";
    /// The answer that goes on with every record translated as the catch-all says.
    static final String ALL_TO_CATCH_ALL = "Yes: go on, every record translated as the catch-all says";
    /// The answer that drops every record, nothing translated.
    static final String DROP_ALL = "Yes: keep no event type, the records dropped as the drop rules say";
    /// A result's status: event types or groups explained, for the agent to answer the user's question with.
    static final String EXPLAINED = "explained";
    /// The most event types explained in full in one call; a group's members are listed, not explained.
    static final int MOST_EXPLAINED = 20;
    /// The most records given as examples of an event type explained.
    static final int EXAMPLES_GIVEN = 3;
    /// The confirmation's key for the reading a call gave (a source with no mapping yet), kept for the calls after
    /// it.
    static final String READING = "reading";

    private static final String BUILD_ARG = "build";
    private static final String SOURCE_ARG = "source";
    static final String STREAM_IDS_ARG = "stream_ids";
    private static final String SPLITTER_ARG = "splitter";
    static final String READING_ARG = "reading";
    private static final String PROPOSALS_ARG = "proposals";
    static final String CONFIRM_ARG = "confirm";
    /// A proposals result's key for the placements applied for the agent ([SuggestedPlacements]).
    static final String APPLIED_BY_REVIEW = "applied_by_review";
    // The look's placements the vetting doubted, not applied, by `<TypeId> <path>` ([DoubtedPlacements]): put to the
    // user in one form once every set is confirmed, and listed in the documentation as suggested, not applied.
    static final String PLACEMENTS_TO_CHECK = "placements_to_check";
    // The look's placements the vetting put to the user or rejected, by `<TypeId> <path>`: never suggested again.
    static final String VETTED_OUT = "vetted_out";
    /// A result's key for the fields the focused look places that are still open ([FocusedLooks]).
    static final String FOCUSED_LOOK = "focused_look";
    /// A result's key for the review's confident findings ([FocusedJudge]).
    static final String REVIEW = "placement_review";
    // By TypeId, the review's question whether another action element fits better: worth a look when the set is put
    // to the user, while the type is still written under the element questioned.
    static final String REVIEW_QUESTIONS = "review_questions";
    /// The result's key for what the side calls (focused look, review, vetting) couldn't give in the call.
    static final String SIDE_CALLS_UNANSWERED = "side_calls_unanswered";
    // The result's key saying the call's side checks weren't run, there being no model to ask.
    static final String SIDE_CHECKS_NOT_RUN = "side_checks_not_run";
    // Why a placement put to the user to check wasn't vetted.
    private static final String NOT_VETTED_WHY = "not vetted: the vetting couldn't be had";
    // The result's key for the placements a change of action element left no place for, dropped.
    private static final String PLACEMENTS_DROPPED = "placements_dropped";
    // The most of the placements applied for the agent said in one result.
    private static final int MOST_APPLIED_SAID = 80;
    static final String CATCH_ALL_ARG = "catch_all";
    static final String TRANSLATION = "translation";
    private static final String REVIEWED_ARG = "reviewed";
    static final String EXPLAIN_ARG = "explain";
    private static final String ANSWERED_ARG = "answered";
    private static final String ROLES_ARG = "timeline_roles";
    // The set's timeline roles question (in a form of its own, after the set's), its form's message, its answers, and
    // the no-forms argument's.
    private static final String ROLES_QUESTION = "Timeline roles for the event types above?";
    private static final String ACCEPT_ROLES = "Accept the proposed roles";
    // The roles form's message says its answers, as the set's form says its acceptance (in a client showing no buttons,
    // a message that only named the roles would leave the user typing "Unknown").
    private static final String ROLES_SUMMARY = ACCEPT_ROLES + " in the table above, leave them for the timeline to "
                                                + "decide, or type your changes";
    private static final String LEAVE_ROLES = "Leave them for the timeline to decide";
    private static final String CHANGE_ROLES = "Change them";
    // The roles form's answers, as buttons with a box under them for the user's own words, their role changes.
    private static final List<String> ROLES_ANSWERS = List.of(ACCEPT_ROLES, LEAVE_ROLES, CHANGE_ROLES);
    private static final String ROLES_ACCEPT = "accept";
    private static final String ROLES_LEAVE = "leave";
    private static final String START_FROM_ARG = "start_from";
    private static final String SET_ASIDE = "set_aside";
    private static final String ROLES_CHANGE = "roles_change";
    /// The question put to the user when a pipeline already translates what the build is to.
    static final String START_QUESTION = "How should this build start?";
    /// The key of the mark of the start form's detail shown before it ([ShownAgain#asking]).
    static final String START_SHOWN = "start_shown";
    /// The key of the mark of the drop rules shown before the form asking whether every record is dropped.
    static final String DROPS_SHOWN = "drops_shown";
    /// The key of the mark of the suggested placements' table shown before their form.
    static final String DOUBTED_SHOWN = "doubted_shown";
    // The user's corrections to the suggested placements, kept against their table (its digest) until the agent acts
    // on them: a call made again with nothing sent says them again rather than asking again.
    private static final String DOUBTED_CORRECTIONS = "doubted_corrections";
    private static final String WROTE = "wrote";
    /// The key of the mark of the feeds shown before the form asking which the survey covers.
    static final String FEEDS_SHOWN = "feeds_shown";
    /// The choice of starting from the existing pipeline.
    static final String START_EXISTING = "Start from the existing pipeline (recommended)";
    /// The choice of describing the existing pipeline in place: its XSLT read into a mapping and catalogue kept with
    /// it, no new version.
    static final String START_IN_PLACE = "Describe it in place (no new version)";
    /// The choice of drafting a new translation.
    static final String START_DRAFT = "Draft a new translation";
    /// The question put to the user when a translation described in place serves several feeds.
    static final String FEEDS_QUESTION = "Which feeds should the survey cover?";
    static final String SURVEY_FEEDS_ARG = "survey_feeds";
    // The catch-all, as explain= names it.
    private static final List<String> CATCH_ALL_NAMES = List.of("unknown", "uncatalogued records",
            "uncatalogued");
    private static final String AMENDMENTS = "amendments";
    // What the amendments box is for, after its example ([stroom.ai.impl.tools.FormPlaceholders]).
    private static final String AMENDMENTS_PURPOSE = "your changes";
    static final String STATUS = "status";
    private static final String HINT = "hint";
    /// What a reply refusing every proposal adds where one was an add of a type recorded already, once, whatever the
    /// number of such adds.
    static final String ADDED_AGAIN = "A type added again is recorded already: send op: change to amend it, or call "
                                      + "without proposals to see the check.";
    private static final String TABLE = "table";
    private static final String HIGH = "high";
    private static final List<String> CONFIDENCES = List.of(HIGH, "medium", "low");
    // The confidences defined in the proposals hint, as the refusal of an undoubted one says them.
    private static final String CONFIDENCE_SAID = "Confidence: high where a field's value plainly names what "
                                                  + "happened and you know the product; medium or low only with "
                                                  + "doubt='<briefly why you're unsure>'. ";
    // The confirmation in progress, in the notes block: the set last shown (its digest, when, and the call that
    // asked its form), a set the user amended (its digest and their words), and the streams the catalogue is of.
    private static final String SHOWN = "shown";
    // The roles table of a set the user accepted, as SHOWN is the set's (its digest, when, and the call that asked its
    // form), while the set's proposed timeline roles are still to answer.
    private static final String ROLES_SHOWN = "roles_shown";
    // The set the user accepted while its proposed timeline roles are still to answer: its digest without the roles
    // ([#acceptedDigest]), so a change of its roles alone keeps the acceptance and asks only the roles again; any other
    // change puts the set to them again. Nothing of the set is confirmed until the roles are answered.
    private static final String SET_ACCEPTED = "set_accepted";
    // What a call confirmed in Stroom AI's chat, kept while the chat makes it again with each set's answer (its id, the
    // TypeIds confirmed and those of them their acceptance settled as named otherwise): said whole in the call's
    // result.
    private static final String CONFIRMED_IN_CALL = "confirmed_in_call";
    private static final String AT = "at";
    private static final String ASKED_BY = "asked_by";
    private static final String DIGEST = "digest";
    private static final String AMENDED = "amended";
    // The proposals of the latest call that recorded nothing, and why: a decline of the catch-all's form sends the
    // agent to correct them (otherwise, with a drop proposal refused, the catch-all form shows the same records to
    // become Unknown, the user declines, and the agent is sent back to the same proposal).
    private static final String NOT_RECORDED = "proposals_not_recorded";
    // The placements applied for the agent so far, each `<TypeId> <path>`: never applied again.
    static final String APPLIED_FOR_AGENT = "applied_for_agent";
    // Where each placement applied for the agent came from, by `<TypeId> <path>` (look, review, both).
    static final String APPLIED_ORIGIN = "applied_origin";
    private static final String WHY = "why";
    // What the agent is asked of the Data fields it hasn't accounted for (typing pressure puts fields in elements
    // meaning something else, so keeping a field as Data is as good an answer as placing it, worded neutrally, and
    // nothing is refused for them).
    private static final String ACCOUNT_FOR_DATA = "Before confirm=true, account for each: place it at the element "
                                                   + "that means it, from what you know of the source, or keep it "
                                                   + "as Data, saying why (op: change, kept_as_data: {\"<field>\": "
                                                   + "\"<why>\"}); either is an answer, and nothing is refused for "
                                                   + "them. Never put a value in an element that means something "
                                                   + "else (e.g. a setting's value in a Description). ";
    static final String STREAMS = "streams";
    // The confirmation's mark that the user agreed to go on with a catalogue keeping no event type: its digest
    // ([#droppedDigest]), carried with the notes (to a new version's build, say) and so never asked again for it.
    static final String GO_ON = "go_on_agreed";
    // The conditions read inside a held field the string cut leaves unreadable, kept in the confirmation for the long
    // values' form.
    private static final String HELD_CUTS = "held_cuts";
    // What the proposals changed since the set was shown (the user's amendments, from the form or the chat), kept
    // until the set is confirmed: the amended event types are worth a look when it is shown again.
    private static final String CHANGES = "changes";
    // How long a shown set stays in view for its form: past it, the set is shown again before the form.
    private static final long SHOWN_FRESH_MS = ShownAgain.SHOWN_FRESH_MS;
    // The most of the build's own sample streams named in the refusal to catalogue before a survey.
    private static final int MOST_SURVEY_STREAMS = 20;
    private static final String LISTING_FOLDER = "/outputs/catalogue/";
    // A result's key: the proposals of a call that recorded none, saved apart from the catalogue's listing.
    private static final String PROPOSED_LISTING = "proposed_listing";
    // The most proposals each checked alone for the likely culprits of a problem none can be pinned on.
    private static final int MOST_ALONE = 10;
    private static final Pattern PLAIN = Pattern.compile("[^A-Za-z0-9._-]");

    private final RecordSourceNotesTool notes;
    private final SampleStreamTexts sampleStreamTexts;
    private final Consent consent;
    private final BuildPlan plan;
    private final TranslationBuilds builds;
    private final LongSupplier clock;
    private final Provider<BuildRecords> buildRecords;
    private final CatalogueReading recordReading;
    private final CatalogueCatchAll catchAllForms;
    // Documented event types the sample has no record of: the user's decision, the feed searched for them.
    private final DocumentedTypes documented;
    // A long manual a section at a time: the pick of its chapters, each section's text and the sections done.
    private final ManualSections manualSections;
    private Provider<CatalogueNotes> catalogueNotesProvider;
    private Provider<SourceTypeGroups> sourceTypeGroupsProvider;
    private Provider<ExistingTranslations> existingProvider;
    private Provider<InPlaceInduction> inPlaceProvider;
    // Keeps the survey the catalogue was confirmed over; none in tests that make the tool themselves.
    private Provider<InputDigests> inputDigests;

    @Inject
    CatalogueEventTypesTool(final RecordSourceNotesTool notes,
                            final SampleStreamTexts sampleStreamTexts,
                            final Consent consent,
                            final BuildPlan plan,
                            final TranslationBuilds builds,
                            final Provider<BuildRecords> buildRecords) {
        this(notes, sampleStreamTexts, consent, plan, builds, buildRecords, System::currentTimeMillis);
    }

    /// As the injected constructor, with the clock given, for tests.
    ///
    /// @param notes             The build's source notes.
    /// @param sampleStreamTexts Reads the sample streams.
    /// @param consent           Asks the user.
    /// @param plan              The build's plan.
    /// @param builds            The builds.
    /// @param buildRecords      The build records: the user's answers of which key of each old/new list holds the
    ///                          value before the change, which the check follows as the draft does.
    /// @param clock             The time now, in milliseconds.
    CatalogueEventTypesTool(final RecordSourceNotesTool notes,
                            final SampleStreamTexts sampleStreamTexts,
                            final Consent consent,
                            final BuildPlan plan,
                            final TranslationBuilds builds,
                            final Provider<BuildRecords> buildRecords,
                            final LongSupplier clock) {
        super(ToolName.CATALOGUE_EVENT_TYPES);
        this.buildRecords = buildRecords;
        this.notes = notes;
        this.sampleStreamTexts = sampleStreamTexts;
        this.consent = consent;
        this.plan = plan;
        this.builds = builds;
        this.clock = clock;
        this.recordReading = new CatalogueReading(sampleStreamTexts, plan, builds, buildRecords);
        this.catchAllForms = new CatalogueCatchAll(notes);
        this.documented = new DocumentedTypes(consent, notes, builds, plan, buildRecords, clock);
        this.manualSections = new ManualSections(notes, consent);
        documented.setManuals(manualSections);
    }

    /// How long a section's side-call extraction is waited for before the agent is given the text instead
    /// ([FocusedLooks#WAIT_SECONDS] unless set, as tests do to give up on one sooner).
    ///
    /// @param wait The wait.
    void setSectionExtractionWait(final Duration wait) {
        manualSections.setExtractionWait(wait);
    }

    /// The source type groups (set by injection; none in tests that make the tool themselves): a group build's
    /// checks take the fields its feed's common module reads as read for every event.
    ///
    /// @param sourceTypeGroups The source type groups.
    @Inject
    void setSourceTypeGroups(final Provider<SourceTypeGroups> sourceTypeGroups) {
        this.sourceTypeGroupsProvider = sourceTypeGroups;
    }

    /// Where the build's catalogue is kept across versions (set by injection; none in tests that make the tool
    /// themselves): a next version's listing and confirmation say what changed since the promoted catalogue.
    ///
    /// @param catalogueNotes The build's catalogue.
    @Inject
    void setCatalogueNotes(final Provider<CatalogueNotes> catalogueNotes) {
        this.catalogueNotesProvider = catalogueNotes;
    }

    /// Where the pipeline already translating what a build is to is described (set by injection; none in tests that
    /// make the tool themselves): the user is asked whether the build starts from it.
    ///
    /// @param existing The existing translations.
    @Inject
    void setExistingTranslations(final Provider<ExistingTranslations> existing) {
        this.existingProvider = existing;
    }

    /// Where an existing pipeline is described in place (set by injection; none in tests that make the tool
    /// themselves, which offer only the copy and the draft).
    ///
    /// @param inPlace The in-place description.
    @Inject
    void setInPlaceInduction(final Provider<InPlaceInduction> inPlace) {
        this.inPlaceProvider = inPlace;
    }

    /// Where the survey a confirmed catalogue was made over is kept (set by injection), so the plan reopens the
    /// catalogue once the survey finds new kinds of event ([InputDigests]).
    ///
    /// @param inputDigests Keeps the inputs' digests.
    @Inject
    void setInputDigests(final Provider<InputDigests> inputDigests) {
        this.inputDigests = inputDigests;
    }

    /// The scope's readings kept for the calls after, shared by every call (set by injection; tests that make the
    /// tool themselves keep the tool's own).
    ///
    /// @param readings The readings kept.
    @Inject
    void setCatalogueReadings(final CatalogueReadings readings) {
        recordReading.setReadings(readings);
    }

    /// Where a build's records are read at its translation's input (set by injection; none in tests that make the
    /// tool themselves): a pipeline described in place whose translation a pre-processor feeds.
    ///
    /// @param inputs The translation's inputs.
    @Inject
    void setTranslationInputs(final Provider<TranslationInputs> inputs) {
        recordReading.setTranslationInputs(inputs);
    }

    /// Where a feed's streams are listed and read at the survey's depth, for the documented search (set by
    /// injection; none in tests that make the tool themselves, which give their own, [#setFeedParts]).
    ///
    /// @param survey survey_feed, which reads streams so.
    @Inject
    void setSurveyFeed(final Provider<SurveyFeedTool> survey) {
        documented.setFeedParts(survey);
    }

    /// @param parts Lists and reads a feed's streams for the documented search.
    void setFeedParts(final Provider<? extends FeedParts> parts) {
        documented.setFeedParts(parts);
    }

    /// @param manuals Finds the manual a build's documented event types come from: its outline pages the documented
    ///                step and the keep-or-leave form, and its sections' differing texts are put to the user.
    void setManuals(final ManualLookup manuals) {
        documented.setManuals(manuals);
    }

    /// The feeds' source type registries (set by injection; none in tests that make the tool themselves): a
    /// documented event type found only under another source type is recorded on its row, and one recorded on a row
    /// of the build's source types is carried in.
    ///
    /// @param registries The registries.
    @Inject
    void setSourceTypeRegistries(final Provider<SourceTypeRegistries> registries) {
        documented.setRegistries(registries);
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.CONTENT;
    }

    @Override
    public boolean isReadOnly() {
        // It writes the build's source notes.
        return false;
    }

    @Override
    public boolean changesOnlyItsBuild() {
        return true;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .checksDocuments(DocumentPermission.VIEW, DocumentPermission.EDIT)
                .note("Reads the sample streams (View Data) and writes the build's source notes doc as the user.")
                .build();
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder(toolName())
                .description(BuildPlan.onboardingLabel(ToolName.CATALOGUE_EVENT_TYPES.id())
                             + "Catalogue the event types the source writes, with the user, before the translation "
                             + "is drafted (stroom://guide/mapping). Without proposals: the evidence (fields that "
                             + "tell records apart, record shapes, examples, the draft's seed) and the catalogue so "
                             + "far. With proposals: event types added, changed or removed by TypeId, each checked "
                             + "against every sampled record (counts, overlaps, uncatalogued records). Then "
                             + "confirm=true, again after each answer (Stroom AI's chat asks them all in one call): "
                             + "the user confirms the event types in short forms, a set at a time, then the "
                             + "catch-all for uncatalogued records. One event type per documented message; how "
                             + "finely to catalogue isn't a question for the user.")
                .parameters(ObjectSchema.builder()
                        .addStringProperty(BUILD_ARG, CreateFeedTool.BUILD_DESCRIPTION)
                        .addStringProperty(SOURCE_ARG, "The source's name; the build's source notes' when it has "
                                                       + "them, else the build's name.")
                        .addProperty(STREAM_IDS_ARG, streamIdsSchema(
                                "The sample streams; the build's when left out."))
                        .addProperty(SPLITTER_ARG, TranslationArgs.object("The Data Splitter spec the text is read "
                                                                          + "with; the build's saved one when left "
                                                                          + "out."))
                        .addProperty(READING_ARG, TranslationArgs.object("For a source with no mapping yet: how "
                                                                         + "its records are read, as a mapping's "
                                                                         + "reading keys (" + String.join(", ",
                                TranslationMapping.READING_KEYS) + ")."))
                        .addProperty(PROPOSALS_ARG, ArraySchema.builder()
                                .description("Changes to the catalogue: {op: add|change|remove, type_id, ...the "
                                             + "event type's keys: title, description, event_detail, action "
                                             + "(Import and Export are a file moved into or out of the system, "
                                             + "an upload or a download; Copy is duplicating within it), "
                                             + "success, actor (the name of the records' field naming who "
                                             + "acted, not a path: Stroom writes its value to "
                                             + "EventSource/User/Id), recognised_by [{when: [conditions, each "
                                             + "negated by not: true], names}], "
                                             + "placements [{path (below event_detail, or from "
                                             + "EventSource/), field or value, "
                                             + "transform, time_format, map, for_each...}: the mapping's fields "
                                             + "entries], kept_as_data, basis (user_named: the user named this "
                                             + "type in the chat), confidence, doubt (with medium or low: "
                                             + "why you're unsure), one_type_because}. change "
                                             + "gives only the keys that change, placements merged by path and "
                                             + "kept_as_data by field ({path, remove: true} or field: null "
                                             + "removes one); adopt takes another source type group's "
                                             + "event type (other_groups), with this group's recognised_by.")
                                .items(ObjectSchema.builder()
                                        .addStringProperty(CatalogueProposals.OP, "add, change, remove or adopt.")
                                        .addStringProperty(CatalogueProposals.TYPE_ID, "Verb-Object, e.g. "
                                                                                       + "Update-Password; a drop "
                                                                                       + "rule's (drop: true) a "
                                                                                       + "short label.")
                                        .addStringProperty("description", "Written into every event of the "
                                                                          + "type (EventDetail/Description): what "
                                                                          + "happened, in a sentence. Never counts "
                                                                          + "or notes about the build.")
                                        .required(CatalogueProposals.OP)
                                        .build())
                                .build())
                        .addBooleanProperty(CONFIRM_ARG, "True to put the next set to the user (its table shown "
                                                         + "in the chat first); again after each answer.")
                        .addProperty(CATCH_ALL_ARG, ObjectSchema.builder()
                                .description("With confirm: the catch-all's agreement, {allow_unknown: why the "
                                             + "uncatalogued records are kept as Unknown}, used at its turn; or, "
                                             + "where the user said in the chat they should be another event, "
                                             + "translation.")
                                .addStringProperty("allow_unknown", "Why.")
                                .addProperty(TRANSLATION, ObjectSchema.builder()
                                        .description("The event the uncatalogued records are written as instead "
                                                     + "of Unknown, as the user said: {type_id (Verb-Object), "
                                                     + "event_detail (its action element), action, description}; "
                                                     + "their fields kept as Data. Put to the user in the "
                                                     + "catch-all's form.")
                                        .addStringProperty("type_id", "Verb-Object.")
                                        .addStringProperty("event_detail", "Its action element.")
                                        .addStringProperty("action", "Its Action, or left out.")
                                        .addStringProperty("description", "Its fixed Description.")
                                        .build())
                                .build())
                        .addStringProperty(REVIEWED_ARG, "With confirm, for a client without forms: the review_id "
                                                         + "of the needs_review reply, once the user has seen it "
                                                         + "and agreed.")
                        .addEnumProperty(ROLES_ARG, List.of(ROLES_ACCEPT, ROLES_LEAVE), "With reviewed: the "
                                                                                       + "user's answer to the "
                                                                                       + "proposed timeline roles.")
                        .addEnumProperty(DoubtedPlacements.ARG, List.of(DoubtedPlacements.APPLY,
                                DoubtedPlacements.LEAVE), "With reviewed: the user's answer to the suggested "
                                                          + "placements.")
                        .addProperty(EXPLAIN_ARG, ArraySchema.builder()
                                .description("Alone: what the user asked about while confirming: TypeIds, or "
                                             + "action elements (a group of the summary). Each one's meaning, how "
                                             + "it is recognised, its records and a few examples, to answer them "
                                             + "in the chat. Changes nothing.")
                                .items(StringSchema.builder().build())
                                .build())
                        .addStringProperty(START_FROM_ARG, "Only where no form could ask it: the user's answer "
                                                           + "in the chat to how the build starts, existing, "
                                                           + "in_place or draft.")
                        .addStringProperty(DocumentedTypes.ARG, "Only where no form could ask it: the user's "
                                                                + "answer in the chat about documented (or "
                                                                + "user-named) event types "
                                                                + "with no record in the sample: search, keep, "
                                                                + "leave_out, further or stop, or "
                                                                + "'<TypeId>=keep, ...' for each.")
                        .addProperty(DocumentedTypes.ALIGNMENT_ARG, ObjectSchema.builder()
                                .description("With confirm, as its documented step asks: {same: [{documented, "
                                             + "sampled}], labels: [{label, field}], examples: [{type_id, text}], "
                                             + "descriptions: [{type_id, suggested}], conflicts: [{type_id, "
                                             + "suggested}]}.")
                                .build())
                        .addProperty(SURVEY_FEEDS_ARG, ArraySchema.builder()
                                .description("Only where no form could ask it: the feeds the user chose in the chat "
                                             + "for an in-place description's survey.")
                                .items(StringSchema.builder().build())
                                .build())
                        .addEnumProperty(LongValues.ARG, LongValues.CHOICES, "The user's answer to the long "
                                                                             + "values question, where the result "
                                                                             + "asks it without a form.")
                        // Taken as the draft takes it: a long_values answer other than the one recorded is refused
                        // without it, and the refusal tells the agent to send it.
                        .addBooleanProperty(DraftTranslationMappingTool.USER_CHANGED_ARG, "With long_values: true "
                                                                                          + "when the user has "
                                                                                          + "changed the answer they "
                                                                                          + "gave earlier for this "
                                                                                          + "build.")
                        .addStringProperty(ManualSections.SECTION_ARG, "A section of a manual read by section "
                                                                       + "(s12): alone, its text; with proposals, "
                                                                       + "its event types ([] for none), examples "
                                                                       + "as {line, lines} in it.")
                        .addProperty(ManualSections.SECTIONS_ARG, ArraySchema.builder()
                                .description("Only where no form could ask it: the manual's chapters the user "
                                             + "picked in the chat ('all', or chapter ids; '-s12' leaves one out).")
                                .items(StringSchema.builder().build())
                                .build())
                        .addProperty(ManualSections.RE_EXTRACT_ARG, ArraySchema.builder()
                                .description("Only as the user asks: a long manual's sections to extract again "
                                             + "('all' or ids).")
                                .items(StringSchema.builder().build())
                                .build())
                        .addBooleanProperty(ANSWERED_ARG, "With confirm, after the user wrote a question in the "
                                                          + "form instead of amendments: true once you've "
                                                          + "answered it; the set is put to them again as it is.")
                        .required(BUILD_ARG)
                        .build())
                .build();
    }

    @Override
    public ToolResult execute(final ToolCall call, final ToolCallContext context) {
        // When the call started, before its own work (a sample read can take minutes): a table shown within
        // SHOWN_FRESH_MS of it is still in view for its form.
        final long startedMs = clock.getAsLong();
        try {
            // Field separators read as the sentinels the build recorded (one per build).
            final Map<String, Object> result = SeparatorSentinels.reading(buildRecords, stringArg(call, BUILD_ARG),
                    () -> catalogue(call, context, startedMs));
            // A client outside Stroom takes only so much of a result; Stroom AI's chat keeps a large result itself,
            // and gives its model the outline in the result's stub.
            final String build = stringArg(call, BUILD_ARG);
            final Map<String, Object> chatOutline = LargeResults.forCaller(context.caller(), result,
                    (caller, said, limit) -> CatalogueOutline.outlineIfLarge(caller, context.workspace(), build, said,
                            limit));
            return JsonResults.of(result).withChatOutline(chatOutline);
        } catch (final ToolRefusal e) {
            return JsonResults.refused(e);
        }
    }

    private Map<String, Object> catalogue(final ToolCall call, final ToolCallContext context, final long startedMs) {
        final String build = stringArg(call, BUILD_ARG);
        if (build == null) {
            throw new ToolRefusal("Give build");
        }
        final Optional<String> unsurveyed = unsurveyed(build);
        // Before the notes are read: a catalogue recorded under another source type field than the survey keeps now
        // goes.
        final Optional<String> droppedWithField = droppedUnderAnotherField(context, build);
        final Optional<String> carried = carriedFromPromoted(build);
        final String givenSource = stringArg(call, SOURCE_ARG);
        final Map<String, Object> notesNow = notes.notesOf(build);
        // The source the notes' text is of (their doc is named for the build's feed, whatever is given).
        final String source = NullSafe.nonBlankStringElse(givenSource,
                NullSafe.nonBlankStringElse(ToolText.str(notesNow.getOrDefault("source", "")),
                        NullSafe.nonBlankStringElse(BuildDocFeed.of(plan, build), build)));
        final Calling asCalled = new Calling(call, context, build, source, notesNow, current(build, notesNow),
                startedMs, ConfirmedInCall.of(notesNow, call.id()));
        // Documented event types another group's search found under this build's source types, carried in from their
        // registry rows.
        final Optional<DocumentedTypes.Carried> carriedIn = documented.carryFromRegistry(asCalled);
        final Calling calling = carriedIn
                .map(carriedNow -> new Calling(call, context, build, source, carriedNow.notes(), current(build,
                        carriedNow.notes()), startedMs, ConfirmedInCall.of(carriedNow.notes(), call.id())))
                .orElse(asCalled);
        final List<Map<?, ?>> given = RecordSourceNotesTool.objects(call, PROPOSALS_ARG);
        final List<String> explain = CatalogueExplanations.explainArg(call);
        final List<String> reExtract = NullSafe.list(stringListArg(call, ManualSections.RE_EXTRACT_ARG));
        if (!reExtract.isEmpty()) {
            // The user asked for sections of a long manual to be extracted again: cleared, nothing else done.
            return plan.withNext(context, build, manualSections.reExtract(context, build, reExtract));
        }
        final String section = stringArg(call, ManualSections.SECTION_ARG);
        if (section == null && !NullSafe.list(stringListArg(call, ManualSections.SECTIONS_ARG)).isEmpty()) {
            throw new ToolRefusal("Nothing recorded: " + ManualSections.SECTIONS_ARG + "= (the user's pick of "
                                  + "chapters, given in the chat) goes with " + ManualSections.SECTION_ARG
                                  + "=, the section read with it.");
        }
        // A section's proposals' examples are pointers into it, kept in the manual's cache, not the catalogue.
        final Map<String, List<Map<String, Object>>> examples = section == null || given.isEmpty()
                ? Map.of()
                : manualSections.examples(build, section, given);
        final List<Map<?, ?>> proposals = section == null
                ? given
                : ManualSections.withoutExamples(given);
        if (section != null) {
            final Optional<Map<String, Object>> bySection = manualSections.beforeProposals(call, context, build,
                    section, argsMap(call).containsKey(PROPOSALS_ARG)
                            ? proposals
                            : null);
            if (bySection.isPresent()) {
                return plan.withNext(context, build, bySection.get());
            }
            // One event type per documented message: a section's documented type recognising messages only other
            // sections give is refused, whatever form its rule takes.
            manualSections.beyondSection(build, section, proposals).ifPresent(why -> {
                throw new ToolRefusal(why);
            });
        } else if (!proposals.isEmpty()) {
            // Documented types of the parts of a long manual the user left out aren't kept, however proposed.
            manualSections.leftOutDocumented(build, proposals).ifPresent(why -> {
                throw new ToolRefusal(why);
            });
        }
        if (!explain.isEmpty() && (!proposals.isEmpty() || isTrue(argsMap(call).get(CONFIRM_ARG)))) {
            throw new ToolRefusal(EXPLAIN_ARG + "= changes nothing, so it is given alone, without proposals or "
                                  + "confirm: explain first, answer the user in the chat, then call again.");
        }
        if (explain.isEmpty()) {
            // How the build starts is asked first, whatever the call (otherwise a first call of confirm=true could skip
            // it and confirm an empty catalogue); what was sent with it is set aside, and said so.
            final Optional<Map<String, Object>> asked = startChoice(calling);
            if (asked.isPresent()) {
                final Map<String, Object> out = asked.get();
                setAside(proposals, isTrue(argsMap(call).get(CONFIRM_ARG))).ifPresent(said -> out.put(SET_ASIDE,
                        said));
                return out;
            }
        }
        // Started from an existing pipeline: its catalogue is read back with the copy's XSLT, so nothing is listed,
        // proposed or confirmed before that (listed before the copy, its origin would be "0 event types", the proposals
        // refused as not Verb-Object and the catalogue never made).
        final Optional<BuildPlan.ReadBack> waiting = plan.awaitingReadBack(build);
        if (waiting.isPresent()) {
            throw new ToolRefusal("Not yet: " + waiting.get().next() + ". Then " + ToolName.CATALOGUE_EVENT_TYPES.id()
                    + " build=" + build
                                  + " lists the catalogue read back, to check and put to the user. Nothing was "
                                  + "recorded.");
        }
        final Map<String, Object> result = !explain.isEmpty()
                ? explained(calling, explain)
                : !proposals.isEmpty()
                        ? proposed(calling, proposals, section, section == null
                        ? null
                        : sectionTypes(proposals))
                        : isTrue(argsMap(call).get(CONFIRM_ARG))
                                ? confirmedInCall(calling)
                                : listed(calling);
        if (section != null && !proposals.isEmpty() && explain.isEmpty()) {
            result.put(ManualSections.PROGRESS, manualSections.done(context, build, section, proposals, examples));
            manualSections.withoutOwnType(build, section).ifPresent(said -> result.put(WITHOUT_OWN_TYPE, said));
        } else {
            manualSections.progress(build, notes.notesOf(build)).ifPresent(progress -> result.put(
                    ManualSections.PROGRESS, progress));
        }
        unsurveyed.ifPresent(why -> result.put("survey", why));
        carried.ifPresent(said -> result.put("carried", said));
        carriedIn.ifPresent(carriedNow -> result.put("carried_from_registry", carriedNow.said()));
        sincePromoted(build).ifPresent(said -> result.put("since_promoted", said));
        droppedWithField.ifPresent(said -> result.put(DROPPED_WITH_FIELD, said));
        return result;
    }

    // The catalogues of the build's notes recorded under another source type field than its survey keeps now,
    // dropped; what was dropped, said. Empty when nothing was (or the build's survey keeps no field).
    private Optional<String> droppedUnderAnotherField(final ToolCallContext context, final String build) {
        if (catalogueNotesProvider == null) {
            return Optional.empty();
        }
        final Optional<String> field = builds.surveyStatesInBuild(build).stream()
                .map(state -> JsonValues.text(JsonValues.mapOrEmpty(state.get(SourceTypeProfiles.STATE_KEY))
                        .get(SourceTypeProfiles.FIELD)))
                .filter(text -> !text.isBlank())
                .findFirst();
        return field.flatMap(now -> catalogueNotesProvider.get().dropRecordedUnderOtherFields(context.session(),
                build, now));
    }

    // A pipeline already translates what the build is to, and the user hasn't chosen how the build starts: asked in a
    // form (otherwise the plan routes to drafting from scratch, and the agent spends some ten calls copying the old
    // catalogue by hand). Empty where nothing is asked, or the user chose to draft (the listing goes on).
    private Optional<Map<String, Object>> startChoice(final Calling calling) {
        if (existingProvider == null) {
            return Optional.empty();
        }
        // Chosen to describe it in place, the feeds not yet chosen: asked again.
        final Optional<Map<String, Object>> pending = inPlacePending(calling);
        if (pending.isPresent()) {
            return pending;
        }
        final Optional<Map<String, Object>> found = plan.existingToOffer(calling.build());
        if (found.isEmpty()) {
            return Optional.empty();
        }
        final ToolTimeZone zone = UserTimeZones.preference(calling.context());
        final Map<String, Object> described = existingProvider.get().describe(found.get(), zone);
        final String said = ExistingTranslations.said(described);
        // Its translation described in place, where one can be told in it: what that covers stated first, so the user
        // can narrow the survey. Never one Stroom AI built: its generated mapping would be replaced by one read back,
        // and its confirmed notes overwritten.
        final boolean builtByTools = Boolean.TRUE.equals(described.get("built_by_tools"));
        final Optional<InPlaceInduction.Scope> scope = inPlaceProvider == null || builtByTools
                ? Optional.empty()
                : inPlaceProvider.get().scope(ToolText.str(described.get("uuid")));
        final String message = "An existing pipeline already translates " + (JsonValues.strings(
                described.get("source_types")).isEmpty()
                ? "this feed"
                : "these source types") + ": " + said + ". " + START_QUESTION + " " + START_EXISTING + ": it is "
                               + "copied as a new version and its XSLT read back into a mapping and a catalogue of "
                               + "event types; what the tools can't read stays as XSLT; the original isn't "
                               + "touched. " + scope.map(inPlace -> START_IN_PLACE + ": its XSLT read into a mapping "
                                                                     + "and a catalogue kept with it, in hidden "
                                                                     + "blocks only (its code and your text "
                                                                     + "untouched), no new version. "
                                                                     + inPlace.said(zone) + " ")
                                       .orElse("")
                               + "Or " + START_DRAFT.toLowerCase(Locale.ROOT) + " from the sample.";
        final List<String> options = scope.isPresent()
                ? List.of(START_EXISTING, START_IN_PLACE, START_DRAFT)
                : List.of(START_EXISTING, START_DRAFT);
        final ToolCall call = calling.call();
        final ToolCallContext context = calling.context();
        final String given = stringArg(call, START_FROM_ARG);
        final Optional<String> chosen;
        if (given != null && consent.takesChatAnswer(context, ToolName.CATALOGUE_EVENT_TYPES.id(), START_QUESTION)) {
            chosen = Optional.of(chatChoice(given, scope.isPresent(), builtByTools));
        } else {
            // The pipeline and each option's detail shown before the form, its message short (form wording short,
            // supporting detail in the chat before the form).
            final ShownAgain.Asking asking = ShownAgain.asking(call, context, consent, buildRecords.get(),
                    calling.build(), START_SHOWN, startDetail(said, scope.map(inPlace -> inPlace.said(zone))),
                    calling.startedMs(), "a short form asks the user how the build starts.",
                    startShortQuestion(described));
            if (asking.showsFirst()) {
                return Optional.of(asking.showing());
            }
            chosen = consent.choose(call, context.formTitled("Start the build"), ToolName.CATALOGUE_EVENT_TYPES.id(),
                    asking.message(), options,
                    START_QUESTION);
        }
        final Map<String, Object> result = new LinkedHashMap<>();
        if (chosen.isEmpty()) {
            consent.askInChat(context, ToolName.CATALOGUE_EVENT_TYPES.id(), START_QUESTION);
            result.put(STATUS, "needs_choice");
            result.put("existing", described);
            final Map<String, Object> routes = new LinkedHashMap<>();
            routes.put(ExistingTranslations.EXISTING, START_EXISTING + ": copied as a new version (copy_pipeline), "
                                                      + "its XSLT read back into a mapping and catalogue "
                                                      + "(rebuild_mapping); the original isn't touched");
            scope.ifPresent(inPlace -> routes.put(InPlaceInduction.IN_PLACE, START_IN_PLACE + ": its XSLT read into "
                                                                            + "a mapping and catalogue kept with it "
                                                                            + "(hidden blocks only), no new version. "
                                                                            + inPlace.said(zone)));
            routes.put(ExistingTranslations.DRAFT, START_DRAFT + " from the sample, the event types catalogued "
                                                   + "here");
            result.put("routes", routes);
            result.put(HINT, consent.whyInChat(context, ToolName.CATALOGUE_EVENT_TYPES.id(), START_QUESTION)
                    + ": ask the user in the chat. "
                             + message + " Then call again with " + START_FROM_ARG + "=existing"
                             + (scope.isPresent()
                    ? ", " + START_FROM_ARG + "=in_place"
                    : "") + " or " + START_FROM_ARG + "=draft, as they answer.");
            return Optional.of(result);
        }
        final String choice = START_EXISTING.equals(chosen.get())
                ? ExistingTranslations.EXISTING
                : START_IN_PLACE.equals(chosen.get())
                        ? InPlaceInduction.IN_PLACE
                        : ExistingTranslations.DRAFT;
        final Map<String, Object> startFrom = new LinkedHashMap<>();
        startFrom.put("choice", choice);
        final Map<String, Object> pipeline = new LinkedHashMap<>();
        pipeline.put("name", described.get("name"));
        pipeline.put("uuid", described.get("uuid"));
        startFrom.put("pipeline", pipeline);
        startFrom.put(AT, clock.getAsLong());
        if (ExistingTranslations.EXISTING.equals(choice) && scope.isPresent()) {
            // Copied: where its translation reads its records, which a pre-processor may feed.
            startFrom.put(InPlaceInduction.ELEMENT, scope.get().translation().element());
            startFrom.put(InPlaceInduction.PRE_PROCESSED, scope.get().preProcessed());
        }
        buildRecords.get().rememberStartFrom(calling.build(), startFrom);
        if (InPlaceInduction.IN_PLACE.equals(choice)) {
            return Optional.of(describeInPlace(calling, scope.orElseThrow()));
        }
        if (ExistingTranslations.DRAFT.equals(choice)) {
            return Optional.empty();
        }
        result.put(STATUS, "start_from_existing");
        result.put("existing", described);
        result.put(HINT, "The user chose to start from " + said + ". Next: copy it as a new version (the user "
                         + "confirms its names), then rebuild_mapping reads the copy's XSLT back into a mapping and "
                         + "this catalogue; then " + ToolName.CATALOGUE_EVENT_TYPES.id() + " build=" + calling.build()
                         + " checks the catalogue "
                         + "against the sample and puts it to the user.");
        plan.nextStep(calling.build(), null).ifPresent(next -> result.put("next", next));
        return Optional.of(result);
    }

    // What a call sent before the user chose how the build starts, set aside, said; empty where it sent nothing.
    private static Optional<String> setAside(final List<Map<?, ?>> proposals, final boolean confirm) {
        final List<String> sent = new ArrayList<>();
        if (!proposals.isEmpty()) {
            sent.add("proposals");
        }
        if (confirm) {
            sent.add(CONFIRM_ARG + "=true");
        }
        return sent.isEmpty()
                ? Optional.empty()
                : Optional.of(String.join(" and ", sent) + " set aside: how the build starts is asked first. "
                              + "Follow this result; the catalogue then comes from the route chosen.");
    }

    // The user's answer in the chat to how the build starts, as the form's choice.
    private static String chatChoice(final String given, final boolean inPlace, final boolean builtByTools) {
        final String answer = given.strip().toLowerCase(Locale.ROOT);
        if (ExistingTranslations.EXISTING.equals(answer)) {
            return START_EXISTING;
        }
        if (inPlace && InPlaceInduction.IN_PLACE.equals(answer)) {
            return START_IN_PLACE;
        }
        if (builtByTools && InPlaceInduction.IN_PLACE.equals(answer)) {
            throw new ToolRefusal("Not described in place: its translation was built by Stroom AI, so describing it "
                                  + "would replace the mapping it was generated from and its confirmed source notes. "
                                  + START_FROM_ARG + " is existing or draft.");
        }
        if (ExistingTranslations.DRAFT.equals(answer)) {
            return START_DRAFT;
        }
        throw new ToolRefusal(START_FROM_ARG + " is the user's answer: existing" + (inPlace
                ? ", in_place"
                : "") + " or draft, not '" + given + "'.");
    }

    // A build whose user chose to describe the pipeline in place, not yet described (its feeds to choose): the
    // choice of feeds asked again; empty otherwise.
    private Optional<Map<String, Object>> inPlacePending(final Calling calling) {
        if (inPlaceProvider == null) {
            return Optional.empty();
        }
        final Map<String, Object> startFrom = plan.startFrom(calling.build()).orElse(null);
        if (!InPlaceInduction.inPlace(startFrom) || startFrom.containsKey(InPlaceInduction.IN_PLACE)) {
            return Optional.empty();
        }
        final String uuid = ToolText.str(JsonValues.mapOrEmpty(startFrom.get("pipeline")).get("uuid"));
        final InPlaceInduction.Scope scope = inPlaceProvider.get().scope(uuid)
                .orElseThrow(() -> new ToolRefusal("The pipeline chosen to describe in place (" + uuid + ") has no "
                                                   + "translation the tools can tell: copy it, or draft a new one"));
        return Optional.of(describeInPlace(calling, scope));
    }

    // The pipeline described in place: the feeds to survey chosen first where its XSLT serves several (the count and
    // estimate stated), then its mapping and catalogue read back and written without asking, where the user may.
    private Map<String, Object> describeInPlace(final Calling calling, final InPlaceInduction.Scope scope) {
        final List<String> all = scope.users().feeds().isEmpty()
                ? plan.worksFrom(calling.build())
                : scope.users().feeds();
        String intro = null;
        if (all.size() > 1 && argsMap(calling.call()).get(SURVEY_FEEDS_ARG) == null) {
            // The feeds and their streams shown before the form, its message short (form wording short, supporting
            // detail in the chat before the form).
            final String said = scope.said(UserTimeZones.preference(calling.context()));
            final ShownAgain.Asking asking = ShownAgain.asking(calling.call(), calling.context(), consent,
                    buildRecords.get(), calling.build(), FEEDS_SHOWN, said, calling.startedMs(), "a short form asks "
                                                                                                + "the user which "
                                                                                                + "feeds the survey "
                                                                                                + "covers.",
                    feedsShortQuestion(all.size()));
            if (asking.showsFirst()) {
                return asking.showing();
            }
            intro = asking.message();
        }
        final Optional<List<String>> feeds = all.size() > 1
                ? feedsChosen(calling, scope, all, intro)
                : Optional.of(all);
        final Map<String, Object> result = new LinkedHashMap<>();
        if (feeds.isEmpty()) {
            consent.askInChat(calling.context(), ToolName.CATALOGUE_EVENT_TYPES.id(), FEEDS_QUESTION);
            result.put(STATUS, "needs_feeds");
            result.put("feeds", all);
            result.put(HINT, consent.whyInChat(calling.context(), ToolName.CATALOGUE_EVENT_TYPES.id(), FEEDS_QUESTION)
                    + ": ask the user in the "
                             + "chat. " + scope.said(UserTimeZones.preference(calling.context())) + " "
                             + FEEDS_QUESTION + " Then call again with "
                             + SURVEY_FEEDS_ARG + "=[the feeds they chose] (every one, unless they narrow it).");
            return result;
        }
        final Map<String, Object> described = inPlaceProvider.get().describe(calling.context(), calling.build(),
                scope, feeds.get());
        result.put(STATUS, described.remove(STATUS));
        result.putAll(described);
        if ("described_in_place".equals(result.get(STATUS))) {
            // Every feed chosen is the build's to survey: the plan works through them.
            buildRecords.get().addSourceFeeds(calling.build(), feeds.get());
            final Object notRead = result.get(InPlaceInduction.MAPPING_NOT_READ);
            result.put(HINT, notRead == null
                    ? "Described in place, without asking (hidden blocks only; nothing else changed). Next: survey "
                      + "each feed (" + String.join(", ", feeds.get()) + "), then "
                      + ToolName.CATALOGUE_EVENT_TYPES.id() + " build="
                      + calling.build() + " checks the catalogue read back against their records and puts it to the "
                      + "user to confirm; once confirmed it is written back beside the pipeline. No new version, no "
                      + "promotion."
                    : "Described in place as far as it can be: its XSLT couldn't be read back into a mapping ("
                      + notRead + "), so no mapping is kept with it, and nothing else changed. Its event types come "
                      + "from the survey instead, as for a new translation. Next: survey each feed ("
                      + String.join(", ", feeds.get()) + "), then " + ToolName.CATALOGUE_EVENT_TYPES.id() + " build="
                      + calling.build()
                      + " lists the evidence: propose the event types (proposals=), each checked against the "
                      + "records with its timeline role, then confirm=true puts them to the user; once confirmed "
                      + "the catalogue goes in source notes beside the pipeline, linked from the XSLT's description "
                      + "(the user's text kept). No new version, no promotion. Say why to the user.");
            plan.nextStep(calling.build(), null).ifPresent(next -> result.put("next", next));
        }
        return result;
    }

    // The feeds the user chose for the survey: all, or those their answer names; empty where no form can ask (the
    // agent asks in the chat).
    private Optional<List<String>> feedsChosen(final Calling calling,
                                               final InPlaceInduction.Scope scope,
                                               final List<String> all,
                                               final String intro) {
        final Object given = argsMap(calling.call()).get(SURVEY_FEEDS_ARG);
        if (given instanceof final List<?> names && consent.takesChatAnswer(calling.context(),
                ToolName.CATALOGUE_EVENT_TYPES.id(),
                FEEDS_QUESTION)) {
            final List<String> chosen = scope.users().narrowedTo(names.stream().map(String::valueOf).toList());
            if (chosen.isEmpty()) {
                throw new ToolRefusal(SURVEY_FEEDS_ARG + " names none of the feeds the XSLT serves: "
                                      + String.join(", ", all));
            }
            return Optional.of(chosen);
        }
        final String everyOne = "All " + all.size() + " feeds";
        final Optional<String> answer = consent.answer(calling.call(), calling.context().formTitled("Feeds to survey"),
                ToolName.CATALOGUE_EVENT_TYPES.id(),
                NullSafe.nonBlankStringElse(intro, scope.said(UserTimeZones.preference(calling.context()))),
                FEEDS_QUESTION, everyOne);
        if (answer.isEmpty()) {
            return Optional.empty();
        }
        if (answer.get().equalsIgnoreCase(everyOne)) {
            return Optional.of(all);
        }
        final List<String> named = scope.users().namedIn(answer.get());
        if (named.isEmpty()) {
            throw new ToolRefusal("The user's answer names none of the feeds the XSLT serves (" + String.join(", ",
                    all) + "): \"" + answer.get() + "\". Ask them which, then call again with " + SURVEY_FEEDS_ARG
                                  + "=[those feeds].");
        }
        return Optional.of(named);
    }

    /// @param drops        How many drop rules the catalogue has, at least one.
    /// @param uncatalogued How many records of the sample no drop rule takes.
    /// @param translatedAs How the catch-all writes those.
    /// @return The short message of the form asking whether every record is to be dropped, the drop rules listed
    /// before it ([#dropsDetail]).
    static String droppedShortQuestion(final int drops, final int uncatalogued, final String translatedAs) {
        return "The catalogue keeps no event type, only " + (drops == 1
                ? "a drop rule"
                : drops + " drop rules") + " (listed above), so every record is dropped" + (uncatalogued == 0
                ? " and the translation writes no events. "
                : " but the " + uncatalogued + " no drop rule takes, written as " + translatedAs + ". ")
               + ALL_DROPPED_QUESTION;
    }

    /// @param drops The catalogue's drop rules, by their TypeIds.
    /// @return The drop rules, listed in the chat before the form asking whether every record is to be dropped.
    static String dropsDetail(final List<String> drops) {
        return "The catalogue's drop rules:\n\n- " + String.join("\n- ", drops);
    }

    /// @param feeds How many feeds the XSLT serves.
    /// @return The short message of the form asking which feeds the survey covers, the feeds and their streams shown
    /// before it.
    static String feedsShortQuestion(final int feeds) {
        return "The XSLT serves " + feeds + " feeds, shown above with their streams. " + FEEDS_QUESTION;
    }

    /// @param described The existing pipeline, as described.
    /// @return The start form's short message, its detail shown before it ([#startDetail]).
    static String startShortQuestion(final Map<String, Object> described) {
        return "An existing pipeline already translates " + (JsonValues.strings(described.get("source_types")).isEmpty()
                ? "this feed"
                : "these source types") + ". " + START_QUESTION + " The options are described above.";
    }

    /// @param said    The existing pipeline, in words.
    /// @param inPlace What describing it in place covers, where it can be; else empty (no such option).
    /// @return What the start form is about, shown before it: the pipeline, and what each option does, as Markdown.
    static String startDetail(final String said, final Optional<String> inPlace) {
        final StringBuilder sb = new StringBuilder("An existing pipeline already translates what this build is to: ")
                .append(said.strip()).append(said.strip().endsWith(".")
                        ? ""
                        : ".").append("\n\n| Option | What it does |\n|---|---|\n| ").append(START_EXISTING)
                .append(" | It is copied as a new version and its XSLT read back into a mapping and a catalogue of "
                        + "event types; what the tools can't read stays as XSLT; the original isn't touched. |\n");
        inPlace.ifPresent(scopeSaid -> sb.append("| ").append(START_IN_PLACE).append(" | Its XSLT read into a "
                                                                                    + "mapping and a catalogue kept "
                                                                                    + "with it, in hidden blocks "
                                                                                    + "only (its code and your text "
                                                                                    + "untouched), no new version. ")
                .append(scopeSaid.strip().replace("|", "\\|").replace('\n', ' ')).append(" |\n"));
        sb.append("| ").append(START_DRAFT).append(" | Drafted from the sample. |");
        return sb.toString();
    }

    // The words a set's summary starts with when the build started from an existing pipeline: where its event types
    // came from; empty otherwise.
    private Optional<String> origin(final Calling calling) {
        final Map<String, Object> startFrom = plan.startFrom(calling.build()).orElse(Map.of());
        final boolean inPlace = InPlaceInduction.inPlace(startFrom);
        if (!ExistingTranslations.EXISTING.equals(startFrom.get("choice")) && !inPlace) {
            return Optional.empty();
        }
        final Optional<String> notRead = InPlaceInduction.mappingNotRead(startFrom);
        if (notRead.isPresent()) {
            // Described without a mapping: nothing read back, its event types the survey's.
            return Optional.of("'" + ToolText.str(JsonValues.mapOrEmpty(startFrom.get("pipeline")).get("name"))
                               + "', the existing pipeline this build describes in place: its XSLT couldn't be read "
                               + "back into a mapping (" + notRead.get() + "), so its event types are proposed from "
                               + "the survey's evidence, as for a new translation.");
        }
        final int count = calling.catalogue().eventTypes().size();
        // Described in place too (with no origin, the agent would take the listing's seed for the catalogue, remove the
        // types read back and re-add them, its TypeIds then refused as not Verb-Object): the event types are the
        // pipeline's, kept as it writes them.
        return Optional.of(count + " event type" + (count == 1
                ? ""
                : "s") + " from '" + ToolText.str(JsonValues.mapOrEmpty(startFrom.get("pipeline")).get("name"))
                           + "', the existing pipeline this build " + (inPlace
                ? "describes in place"
                : "started from") + " (read back from its XSLT, its TypeIds kept as it writes them; the "
                           + "evidence's seed is the draft's, not these).");
    }

    // Whether the build starts from an existing pipeline (copied, or described in place) whose XSLT was read back:
    // its mapping translates the catalogue already.
    private boolean readBackStart(final Calling calling) {
        final Map<String, Object> startFrom = plan.startFrom(calling.build()).orElse(Map.of());
        return (ExistingTranslations.EXISTING.equals(startFrom.get("choice")) || InPlaceInduction.inPlace(startFrom))
               && InPlaceInduction.mappingNotRead(startFrom).isEmpty()
               && calling.catalogue().eventTypes().stream().anyMatch(type ->
                EventType.EXISTING_PIPELINE.equals(type.basis()));
    }

    // The existing pipeline a catalogue read back from it names, where the uncatalogued records are left untranslated
    // as it leaves them: its read-back has no catch-all rule (otherwise the catch-all is put to the user as Unknown
    // events, and the agent then adds an Unknown rule the original never had); null otherwise.
    private String untranslatedBy(final Calling calling, final Catalogue catalogue) {
        if (catalogue.catchAll().confirmed() || catalogue.catchAll().translation() != null
            || !readBackStart(calling)) {
            return null;
        }
        return NullSafe.nonBlankStringElse(ToolText.str(JsonValues.mapOrEmpty(plan.startFrom(calling.build())
                .orElse(Map.of()).get("pipeline")).get("name")), "the existing pipeline");
    }

    // Whether the build's catalogue is the one read back from the existing pipeline it starts from or describes in
    // place, not yet confirmed whole (an event type or the catch-all still to confirm).
    private boolean readBack(final Calling calling) {
        final Map<String, Object> startFrom = plan.startFrom(calling.build()).orElse(Map.of());
        final boolean started = ExistingTranslations.EXISTING.equals(startFrom.get("choice"))
                                || InPlaceInduction.inPlace(startFrom);
        return started && InPlaceInduction.mappingNotRead(startFrom).isEmpty()
               && calling.catalogue().eventTypes().stream().anyMatch(type ->
                EventType.EXISTING_PIPELINE.equals(type.basis()))
               && (!calling.catalogue().catchAll().confirmed()
                   || !calling.catalogue().eventTypes().stream().allMatch(EventType::confirmed));
    }

    // A next version's build starts from the promoted catalogue beside the feed it works from, whether or not
    // copy_pipeline has run yet (otherwise, catalogued before the copy, the confirmed event types are lost): what was
    // carried, said; empty when nothing was.
    private Optional<String> carriedFromPromoted(final String build) {
        if (catalogueNotesProvider == null) {
            return Optional.empty();
        }
        try {
            return catalogueNotesProvider.get().carryBesideFeeds(build, plan.worksFrom(build));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No promoted catalogue carried into {}: {}", build, e.getMessage()),
                    e);
            return Optional.empty();
        }
    }

    // What changed in the build's catalogue since the promoted one it started from (a feed's next version), in
    // words: the event types added, changed and removed; empty for a first version, or when nothing changed.
    private Optional<List<String>> sincePromoted(final String build) {
        if (catalogueNotesProvider == null) {
            return Optional.empty();
        }
        try {
            return catalogueNotesProvider.get().changedSincePromoted(build)
                    .filter(diff -> !diff.none())
                    .map(CatalogueDiff.Diff::said);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("What changed since the promoted catalogue of {} wasn't read: {}",
                    build, e.getMessage()), e);
            return Optional.empty();
        }
    }

    // The catalogue so far, its scope the build's now; an empty one before the source is catalogued.
    private Catalogue current(final String build, final Map<String, Object> notesNow) {
        final Catalogue kept = SourceNotes.catalogue(notesNow);
        final Catalogue.Scope scope = builds.scope(build)
                .map(CatalogueEventTypesTool::scopeOf)
                .orElse(Catalogue.Scope.NONE);
        return kept == null
                ? new Catalogue(List.of(), Catalogue.CatchAll.PROPOSED, scope)
                : new Catalogue(kept.eventTypes(), kept.catchAll(), scope, kept.checkedFeeds(), kept.keptUnknown());
    }

    private static Catalogue.Scope scopeOf(final SourceTypeScope scope) {
        return new Catalogue.Scope(scope.field(), scope.names() == null
                ? List.of()
                : scope.names().stream().sorted(ToolText::compare).toList());
    }

    // A build catalogues only once survey_feed has run for it, whether it works from existing feeds or from samples of
    // its own: the survey finds an aggregated feed's source type field, which nothing else looks for (without it, a
    // feed's source types are never found, or the agent goes straight on with its own uploads and an aggregated feed is
    // never recognised). Refused until then; once a survey for the build was refused for nothing readable, it goes on,
    // and says so (returned). Empty for a build with a survey, or with no streams to survey.
    private Optional<String> unsurveyed(final String build) {
        final List<Map<String, Object>> states = builds.surveyStatesInBuild(build);
        if (!states.isEmpty()) {
            // A build of several feeds catalogues once each is surveyed: the evidence holds every feed's records
            // (otherwise one may be surveyed and another never read).
            final List<String> toSurvey = plan.feedsToSurvey(build);
            if (!toSurvey.isEmpty()) {
                throw new ToolRefusal("Survey every feed first: survey_feed feed=" + toSurvey.getFirst() + " build="
                                      + build + (toSurvey.size() > 1
                        ? ", then each of " + String.join(", ", toSurvey.subList(1, toSurvey.size()))
                        : "") + ", then compare_feeds build=" + build + ". The catalogue's evidence is every "
                                      + "feed's records.");
            }
            // A pre-processed translation described in place (or copied): a survey of the raw records, made before the
            // start was chosen, isn't what the translation reads (otherwise the catalogue is checked and confirmed
            // against it, and the plan's next step passed over).
            final Map<String, Object> startFrom = plan.startFrom(build).orElse(null);
            final List<String> stale = states.stream()
                    .filter(state -> TranslationInputs.staleSurvey(startFrom, state))
                    .map(state -> JsonValues.text(state.get("feed")))
                    .toList();
            if (!stale.isEmpty()) {
                throw new ToolRefusal("Survey again first: survey_feed feed=" + NullSafe.nonBlankStringElse(
                        stale.getFirst(), "<the feed>") + " build=" + build + ". Its translation reads what a "
                                      + "pre-processor writes, so its records are surveyed at the translation's "
                                      + "input; the survey made before the start was chosen read them as the parser "
                                      + "does, and no longer counts.");
            }
            return Optional.empty();
        }
        final List<String> sources = plan.worksFrom(build);
        final List<Long> samples = sources.isEmpty()
                ? plan.rawSampleStreams(build, MOST_SURVEY_STREAMS)
                : List.of();
        if (sources.isEmpty() && samples.isEmpty()) {
            return Optional.empty();
        }
        final Map<String, String> unreadable = plan.unreadableSurveys(build);
        if (unreadable.isEmpty()) {
            final List<String> feeds = sources.isEmpty()
                    ? plan.inputFeeds(build)
                    : sources;
            final String feed = feeds.isEmpty()
                    ? "<the feed>"
                    : feeds.getFirst();
            throw new ToolRefusal("Survey first: survey_feed feed=" + feed + " build=" + build + (samples.isEmpty()
                    ? ""
                    : " stream_ids=" + samples) + ". The survey reads the records' formats and any source type "
                                  + "field (an aggregated feed, whose source types are built a group at a time), "
                                  + "quickly on a small sample; " + ToolName.CATALOGUE_EVENT_TYPES.id()
                                  + " catalogues the event types of the "
                                  + "build's records.");
        }
        final List<String> said = new ArrayList<>();
        unreadable.forEach((feed, why) -> said.add("'" + feed + "': " + why));
        return Optional.of("survey_feed couldn't read the feed (" + String.join("; ", said) + "), so this "
                           + "catalogue comes from the sample streams alone, and source types (an aggregated feed's "
                           + "source type field) were not looked for. Tell the user, and survey again once the cause "
                           + "is fixed.");
    }


    // --------------------------------------------------------------------------------
    // The evidence


    private Map<String, Object> listed(final Calling calling) {
        // The long values answer the question says to send with the build alone is kept, as with proposals, and the
        // records read as it says.
        final CatalogueReading.Records read;
        if (ToolArgs.raw(calling.call(), LongValues.ARG) != null) {
            final LongValuesAsked asked = readAsking(calling);
            if (asked.showing() != null) {
                return asked.showing();
            }
            read = asked.read();
        } else {
            read = read(calling);
        }
        final Catalogue none = new Catalogue(List.of(), Catalogue.CatchAll.PROPOSED, calling.catalogue().scope());
        // The records as no event type recognises them, checked once over the reading kept.
        final List<Map<String, Object>> states = calling.build() == null
                ? List.of()
                : builds.surveyStatesInBuild(calling.build());
        final Set<String> surveyKinds = SurveyKindCounts.of(states).fields();
        final List<String> kindFields = List.copyOf(surveyKinds);
        final CatalogueCheckResult asIs = read.checked("as is " + catalogueDigest(none) + " " + kindFields,
                () -> CatalogueCheck.check(none, read.sample(), null, CatalogueCheck.Drafted.NONE, Set.of(),
                        kindFields));
        final List<EventType> seed = seed(read, calling.catalogue().scope().sourceTypeField());
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put(STATUS, LISTED);
        read.said(result);
        result.put("evidence", CatalogueEvidence.of(read.evidenceRecords(), asIs, seed,
                calling.catalogue().scope().sourceTypeField(), surveyKinds, states.isEmpty()
                        ? null
                        : SurveyDoc.docName(ToolText.str(states.getFirst().get("feed"))), read.commoner()));
        if (!calling.catalogue().eventTypes().isEmpty()) {
            final CatalogueCheckResult check = check(calling, calling.catalogue(), read);
            result.put("check", check.toJson());
            saved(calling, calling.catalogue(), check).ifPresent(path -> result.put("listing", path));
        }
        result.put("catalogue", compact(calling.catalogue()));
        acrossGroups(calling, calling.catalogue(), read, result);
        origin(calling).ifPresent(said -> result.put("origin", said));
        if (readBack(calling)) {
            // The catalogue read back from the existing pipeline is the proposal: put to the user next. Told to propose
            // the source's event types from the evidence, the agent would stop with the catalogue read back never
            // confirmed.
            result.put(HINT, "These event types are read back from the existing pipeline's XSLT, its TypeIds kept: "
                             + "they are the proposal, checked against the records (check). Propose changes "
                             + "(proposals=[{op: change, add or remove, ...}]) only for what is worth a look or the "
                             + "user asks for; then confirm=true puts them to the user, each event type, then the "
                             + "catch-all. Nothing is confirmed until they are.");
            result.put("next", next(calling.build(), Map.of(CONFIRM_ARG, true),
                    "puts the catalogue read back to the user in its forms, each event type, then the catch-all"));
            return result;
        }
        result.put(HINT, "Propose the source's event types (proposals=[{op: add, type_id, title, description, "
                         + "event_detail, action, actor, recognised_by, placements, basis, confidence, doubt}]) from "
                         + "this evidence and what you know of the product: a type is what happened, recognised by "
                         + "conditions on the records' fields; its placements type its fields below the action "
                         + "element (or in EventSource/), whatever is left being Data (stroom://guide/mapping). "
                         + CONFIDENCE_SAID
                         + "The seed is the draft's own rules, for you to correct: add only what you keep. A Data "
                         + "Splitter part is a line format, not an event type." + otherGroupsHint(result));
        result.put("next", next(calling.build(), Map.of(PROPOSALS_ARG, "<the event types>"),
                "checks them against every record; then confirm=true puts them to the user"));
        return result;
    }


    // The feed's other source type groups' catalogues beside this group's (offered and said, never refused): their
    // event types as candidates to adopt (op: adopt), where the same field or TypeId is placed otherwise, and where
    // each field of these records was placed by another group (offered first).
    private static void acrossGroups(final Calling calling,
                                     final Catalogue catalogue,
                                     final CatalogueReading.Records read,
                                     final Map<String, Object> result) {
        final List<GroupCatalogues.Other> others = GroupCatalogues.others(calling.notesNow());
        if (!others.isEmpty()) {
            final List<Map<String, Object>> candidates = CatalogueAcrossGroups.candidates(catalogue, others);
            if (!candidates.isEmpty()) {
                result.put("other_groups", candidates);
            }
            final List<String> notes = CatalogueAcrossGroups.notes(catalogue, others);
            if (!notes.isEmpty()) {
                result.put("across_groups", notes);
            }
        }
        if (read != null) {
            final Set<String> fields = new LinkedHashSet<>();
            read.evidenceRecords().forEach(record -> fields.addAll(record.keySet()));
            final Map<String, List<String>> placed = FieldPlacements.offered(calling.notesNow(), fields);
            if (!placed.isEmpty()) {
                result.put("placed_before", placed);
            }
        }
    }

    // What the listing says of the feed's other source type groups, where it shows them.
    private static String otherGroupsHint(final Map<String, Object> result) {
        return result.containsKey("other_groups") || result.containsKey("placed_before")
                ? " The feed's other source type groups (other_groups, placed_before): adopt their event type where "
                  + "it is the same event, and place a field where they placed it, unless it means otherwise here."
                : "";
    }

    // The seed: the draft's own rules as event types. Within a source type group the draft may tell its records
    // apart by the build's source type field, which no event type is recognised by (the group's module passes other
    // source types over already): then the seed is derived as the draft derives its rules, by the field naming what
    // happened, chosen among the records' other fields ([KindFields]), an event type a value.
    private static List<EventType> seed(final CatalogueReading.Records read, final String sourceTypeField) {
        final List<EventType> drafted = CatalogueSeed.fromDraft(read.draft());
        final boolean bySourceType = sourceTypeField != null && drafted.stream()
                .flatMap(type -> type.recognisedBy().stream())
                .flatMap(way -> way.when().stream())
                .anyMatch(c -> CatalogueValidation.onSourceTypeField(sourceTypeField, c.field()));
        if (!bySourceType) {
            return drafted;
        }
        final List<Map<String, Object>> records = new ArrayList<>();
        for (final Map<String, Object> record : read.evidenceRecords()) {
            final Map<String, Object> copy = new LinkedHashMap<>(record);
            copy.keySet().removeIf(field -> CatalogueValidation.onSourceTypeField(sourceTypeField, field));
            records.add(copy);
        }
        final List<String> fields = KindFields.choose(records).fields();
        if (fields.isEmpty()) {
            return List.of();
        }
        final String field = fields.getFirst();
        final Set<String> values = new LinkedHashSet<>();
        records.forEach(record -> {
            if (record.get(field) != null && !String.valueOf(record.get(field)).isBlank()) {
                values.add(String.valueOf(record.get(field)));
            }
        });
        final List<Map<String, Object>> rules = new ArrayList<>();
        for (final String value : values) {
            final Map<String, Object> rule = new LinkedHashMap<>();
            rule.put("name", value);
            rule.put("when", List.of(Map.of("field", field, "equals", value)));
            rule.put("fields", List.of());
            rules.add(rule);
        }
        return CatalogueSeed.fromDraft(Map.of("mapping", Map.of("events", rules)));
    }

    // --------------------------------------------------------------------------------
    // The check


    // The TypeIds a long manual's section's proposals are of: its result gives the check of those alone.
    private static Set<String> sectionTypes(final List<Map<?, ?>> proposals) {
        final Set<String> out = new LinkedHashSet<>();
        proposals.forEach(proposal -> {
            final String typeId = JsonValues.text(proposal.get(CatalogueProposals.TYPE_ID));
            if (!typeId.isBlank()) {
                out.add(typeId);
            }
        });
        return out;
    }

    // Every value of the sample's records, as the draft reads them, held values' fields among them.
    private static Set<String> sampleValues(final CatalogueReading.Records read) {
        final Set<String> out = new HashSet<>();
        NullSafe.list(read.evidenceRecords()).forEach(record -> addValues(record, out));
        return out;
    }

    private static void addValues(final Object value, final Set<String> out) {
        if (value instanceof final Map<?, ?> map) {
            map.values().forEach(each -> addValues(each, out));
        } else if (value instanceof final Collection<?> list) {
            list.forEach(each -> addValues(each, out));
        } else if (value != null) {
            out.add(String.valueOf(value));
        }
    }

    // section: the long manual's section the proposals are sent with, or null; ofTypes: its TypeIds, whose check alone
    // the result gives (with the catalogue's size, not the catalogue: some 30,000 characters a section otherwise,
    // every section of the manual); null for the whole.
    private Map<String, Object> proposed(final Calling calling,
                                         final List<Map<?, ?>> given,
                                         final String section,
                                         final Set<String> ofTypes) {
        // An Action where the action element has none is left out, said in the result, not refused; so is a
        // placement a change of action element leaves no place for.
        final EventSchema schema = notes.schemaOrNull(calling.context(), calling.build());
        final CatalogueProposals.ActionsLeftOut leftOut = CatalogueProposals.withoutActions(calling.catalogue(),
                given, schema);
        final CatalogueProposals.PlacementsDropped stale = CatalogueProposals.withoutStalePlacements(
                calling.catalogue(), leftOut.proposals(), schema);
        final List<Map<?, ?>> proposals = stale.proposals();
        // The checks that need no records first: where every proposal is refused by them, no stream is read.
        final StaticRefusals early = staticallyRefused(calling, proposals);
        if (early.all(proposals.size())) {
            return refusedStatically(calling, proposals, leftOut, early);
        }
        final LongValuesAsked asked = readAsking(calling);
        if (asked.showing() != null) {
            return asked.showing();
        }
        final CatalogueReading.Records read = asked.read();
        if (ofTypes == null) {
            // A long manual read by section gives its documented types through its sections: one proposed without a
            // section waits until its sections are read, or the user's pick leaves them out.
            manualSections.manyMessages(calling.build(), proposals).ifPresent(why -> {
                throw new ToolRefusal(why);
            });
            manualSections.unsectionedDocumented(calling.build(), proposals, sampleValues(read)).ifPresent(why -> {
                throw new ToolRefusal(why);
            });
        } else if (section != null) {
            // A section's event types are those of its own messages: one recognising none of them is refused.
            manualSections.noneOfSection(calling.build(), section, proposals, sampleValues(read)).ifPresent(why -> {
                throw new ToolRefusal(why);
            });
        }
        // Problems the proposals bring are refused, not those the catalogue had already.
        final Set<String> before = new LinkedHashSet<>();
        if (!calling.catalogue().eventTypes().isEmpty()) {
            check(calling, calling.catalogue(), read).problems().forEach(problem -> before.add(said(problem)));
        }
        // Each proposal is recorded on its own merits (otherwise event types could be refused over and over for a drop
        // rule sent with them): one whose event type the check finds a problem in is refused by its TypeId, and the
        // rest are checked again without it, until none brings one.
        final Map<Integer, List<String>> withheld = new LinkedHashMap<>(unaskedRoles(calling, proposals));
        final Attempt first = attempt(calling, proposals, read, before, Set.copyOf(withheld.keySet()));
        Attempt attempt = first;
        for (int round = 0; round < proposals.size() && !attempt.brought().isEmpty(); round++) {
            final Map<Integer, List<String>> bringing = attempt.byProposal();
            if (bringing.isEmpty()) {
                // A problem in an event type no proposal is of: which proposal brought it can't be told, so nothing
                // is recorded.
                break;
            }
            withheld.putAll(bringing);
            attempt = attempt(calling, proposals, read, before, Set.copyOf(withheld.keySet()));
        }
        // The focused look's and the review's placements applied after the agent's own (raised as advice, the agent
        // seldom acts on them).
        final List<String> appliedForAgent = new ArrayList<>();
        final List<String> heldBack = new ArrayList<>();
        final Set<String> appliedBefore = new LinkedHashSet<>(JsonValues.strings(confirming(calling.notesNow())
                .get(APPLIED_FOR_AGENT)));
        final Map<String, String> keyBySaid = new HashMap<>();
        final Map<String, String> originBySaid = new HashMap<>();
        final Set<String> setAsideBefore = new LinkedHashSet<>(JsonValues.strings(confirming(calling.notesNow())
                .get(VETTED_OUT)));
        final List<SuggestedPlacements.Doubted> toCheck = new ArrayList<>();
        final List<SuggestedPlacements.Doubted> rejected = new ArrayList<>();
        final List<SuggestedPlacements.Suggested> notVetted = new ArrayList<>();
        // The call's side calls: one answer to each question in the call, and what couldn't be had said.
        final SideCallRun sideCallRun = new SideCallRun();
        if (attempt.brought().isEmpty()) {
            final Attempt agents = attempt;
            // One applied before is never applied again (otherwise, removed by the agent or the user, the side call's
            // kept answer puts it straight back, the removal lost and nothing recorded).
            // Vetted first: one doubted is put to the user, one rejected said to the agent; neither applied, nor
            // suggested again.
            final SuggestedPlacements.Suggestions vetted = ToolDeadline.paused(() -> SuggestedPlacements.vetted(
                    calling.context().sideCalls(), calling.build(), agents.applied().catalogue(), agents.check(),
                    notes.schemaOrNull(calling.context(), calling.build()), sideCallRun));
            final List<SuggestedPlacements.Suggested> suggested = vetted.applied().stream()
                    .filter(one -> !appliedBefore.contains(one.key()) && !setAsideBefore.contains(one.key()))
                    .toList();
            vetted.toCheck().stream()
                    .filter(one -> !appliedBefore.contains(one.suggested().key())
                                   && !setAsideBefore.contains(one.suggested().key()))
                    .forEach(toCheck::add);
            vetted.rejected().stream()
                    .filter(one -> !appliedBefore.contains(one.suggested().key())
                                   && !setAsideBefore.contains(one.suggested().key()))
                    .forEach(rejected::add);
            // Not vetted: held back, never recorded as set aside, so the next check vets them again.
            vetted.notVetted().stream()
                    .filter(one -> !appliedBefore.contains(one.key()) && !setAsideBefore.contains(one.key()))
                    .forEach(notVetted::add);
            heldBack.addAll(vetted.heldBack());
            suggested.forEach(one -> {
                keyBySaid.put(one.said(), one.key());
                originBySaid.put(one.said(), one.origin());
            });
            final Optional<Attempt> withSuggested = withSuggested(calling, proposals, suggested, read, before,
                    withheld, appliedForAgent, heldBack);
            if (withSuggested.isPresent()) {
                attempt = withSuggested.get();
            }
            // One applied that alone fills an element the schema requires, but not in every record of its type, is
            // taken back out and put to the user: the records without it fail the schema.
            for (final SuggestedPlacements.Suggested one : suggested) {
                if (!appliedForAgent.contains(one.said())
                    || alwaysFilled(attempt.check(), one.typeId(), one.placement())) {
                    continue;
                }
                final List<Map<?, ?>> without = new ArrayList<>(proposals);
                suggested.stream()
                        .filter(other -> other != one && appliedForAgent.contains(other.said()))
                        .forEach(other -> without.add(other.change()));
                final Attempt tryWithout = attempt(calling, without, read, before, Set.copyOf(withheld.keySet()));
                final Set<String> ofType = Set.of(one.typeId());
                if (tryWithout.brought().isEmpty()
                    && tryWithout.check().unplacedOf(ofType).size() > attempt.check().unplacedOf(ofType).size()) {
                    toCheck.add(new SuggestedPlacements.Doubted(one,
                            partlyFilledWhy(attempt.check(), one.typeId(), one.placement()), false));
                    appliedForAgent.remove(one.said());
                    attempt = tryWithout;
                }
            }
            // Each placement to check tried on the catalogue as it now stands: one the check refuses is held back,
            // never put to the user; one that alone fills an element the schema requires is applied (left as Data,
            // every event of its type would be invalid) and still put to the user.
            final List<Map<?, ?>> base = new ArrayList<>(proposals);
            suggested.stream()
                    .filter(one -> appliedForAgent.contains(one.said()))
                    .forEach(one -> base.add(one.change()));
            final List<SuggestedPlacements.Doubted> tried = new ArrayList<>();
            for (final SuggestedPlacements.Doubted one : toCheck) {
                final List<Map<?, ?>> trial = new ArrayList<>(base);
                trial.add(one.suggested().change());
                final Attempt tryIt = attempt(calling, trial, read, before, Set.copyOf(withheld.keySet()));
                final String refusedWhy = refusedWhy(tryIt, trial.size() - 1, one.suggested().change());
                final Set<String> ofType = Set.of(one.suggested().typeId());
                if (refusedWhy != null) {
                    heldBack.add(one.suggested().said() + " (" + refusedWhy + ")");
                } else if (tryIt.check().unplacedOf(ofType).size() < attempt.check().unplacedOf(ofType).size()
                           && alwaysFilled(tryIt.check(), one.suggested().typeId(), one.suggested().placement())) {
                    base.add(one.suggested().change());
                    attempt = tryIt;
                    appliedForAgent.add(one.suggested().said());
                    keyBySaid.put(one.suggested().said(), one.suggested().key());
                    originBySaid.put(one.suggested().said(), one.suggested().origin());
                    tried.add(new SuggestedPlacements.Doubted(one.suggested(), one.why(), true));
                } else {
                    tried.add(one);
                }
            }
            // Likewise each not vetted: one that alone fills an element the schema requires is applied and put to
            // the user to check (held back, every event of its type would be invalid until the agent placed it); the
            // rest stay held back.
            for (final SuggestedPlacements.Suggested one : List.copyOf(notVetted)) {
                final List<Map<?, ?>> trial = new ArrayList<>(base);
                trial.add(one.change());
                final Attempt tryIt = attempt(calling, trial, read, before, Set.copyOf(withheld.keySet()));
                final Set<String> ofType = Set.of(one.typeId());
                if (refusedWhy(tryIt, trial.size() - 1, one.change()) == null
                    && tryIt.check().unplacedOf(ofType).size() < attempt.check().unplacedOf(ofType).size()
                    && alwaysFilled(tryIt.check(), one.typeId(), one.placement())) {
                    base.add(one.change());
                    attempt = tryIt;
                    appliedForAgent.add(one.said());
                    keyBySaid.put(one.said(), one.key());
                    originBySaid.put(one.said(), one.origin());
                    tried.add(new SuggestedPlacements.Doubted(one, NOT_VETTED_WHY, true));
                    notVetted.remove(one);
                }
            }
            toCheck.clear();
            toCheck.addAll(tried);
        }
        final CatalogueProposals.Applied applied = attempt.applied();
        final CatalogueCheckResult check = attempt.check();
        final List<String> brought = attempt.brought();
        final boolean changed = !applied.catalogue().equals(calling.catalogue());
        final boolean recorded = changed && brought.isEmpty();
        final Catalogue kept = recorded
                ? applied.catalogue()
                : calling.catalogue();
        // Only the agent's own proposals are said as refused: a suggested change refused is said in held_back.
        final List<CatalogueProposals.Refused> refused = refused(proposals, applied, withheld).stream()
                .filter(refusal -> refusal.index() < proposals.size())
                .toList();
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put(STATUS, CHECKED);
        result.put("recorded", recorded);
        if (asked.question() != null) {
            result.put(LongValues.ARG, asked.question());
        }
        if (!leftOut.said().isEmpty()) {
            result.put("actions_left_out", leftOut.said());
        }
        // Said only of the event types whose change was recorded (one refused dropped nothing).
        final List<String> droppedSaid = recorded
                ? stale.said().stream()
                        .filter(said -> applied.typeIds().values().stream()
                                .anyMatch(typeId -> typeId != null && said.startsWith(typeId + ": ")))
                        .toList()
                : List.of();
        if (!droppedSaid.isEmpty()) {
            result.put(PLACEMENTS_DROPPED, droppedSaid);
        }
        final String notRecordedWhy = notRecordedWhy(brought, withheld, applied.refused());
        // Kept for the catch-all's turn where the proposals bring problems (a proposal for the uncatalogued records
        // the check refuses, as seen): one naming no event type of the catalogue is said in refused alone.
        final boolean marked = !brought.isEmpty() || !withheld.isEmpty();
        // What changed since the set was shown (the user's amendments, from its form or the chat): listed as worth
        // a look when it is shown again.
        final Map<String, Object> confirmingNow = recorded
                ? withChanges(confirming(calling.notesNow()), calling.catalogue(), kept)
                : confirming(calling.notesNow());
        final boolean wasMarked = confirmingNow.remove(NOT_RECORDED) != null;
        // The review's questions of action elements kept for the set's confirmation (the agent may note one and not
        // act on it, the user then never asked).
        final boolean questionsChanged = withReviewQuestions(confirmingNow, ToolDeadline.paused(() ->
                FocusedJudge.actionQuestions(calling.context().sideCalls(), calling.build(), kept, check,
                        notes.schemaOrNull(calling.context(), calling.build()), sideCallRun)), kept);
        if (recorded && !appliedForAgent.isEmpty()) {
            final Set<String> appliedEver = new LinkedHashSet<>(appliedBefore);
            appliedForAgent.forEach(said -> NullSafe.consume(keyBySaid.get(said), appliedEver::add));
            confirmingNow.put(APPLIED_FOR_AGENT, List.copyOf(appliedEver));
            // Where each came from, for tuning the low-confidence flags: kept, never shown to the agent.
            final Object originsBefore = confirmingNow.get(APPLIED_ORIGIN);
            final Map<String, Object> origins = originsBefore instanceof final Map<?, ?> originsMap
                    ? new LinkedHashMap<>(JsonValues.map(originsMap))
                    : new LinkedHashMap<>();
            appliedForAgent.forEach(said -> NullSafe.consume(keyBySaid.get(said), key ->
                    origins.put(key, originBySaid.get(said))));
            confirmingNow.put(APPLIED_ORIGIN, origins);
        }
        if (!toCheck.isEmpty() || !rejected.isEmpty()) {
            final Set<String> setAside = new LinkedHashSet<>(setAsideBefore);
            toCheck.forEach(one -> setAside.add(one.suggested().key()));
            rejected.forEach(one -> setAside.add(one.suggested().key()));
            confirmingNow.put(VETTED_OUT, List.copyOf(setAside));
            // Those applied as their element is required aren't kept: applied, they show in the documentation as any
            // placement does.
            final Map<String, Object> checking = new LinkedHashMap<>(JsonValues.mapOrEmpty(
                    confirmingNow.get(PLACEMENTS_TO_CHECK)));
            toCheck.stream()
                    .filter(one -> !one.required())
                    .forEach(one -> checking.put(one.suggested().key(), DoubtedPlacements.entry(one)));
            confirmingNow.put(PLACEMENTS_TO_CHECK, checking);
        }
        if (marked) {
            // Marked, a decline of the catch-all's form says so too: proposals refused alone leave its form as it is.
            final Map<String, Object> mark = new LinkedHashMap<>();
            mark.put(WHY, notRecordedWhy);
            mark.put(DIGEST, catalogueDigest(kept));
            confirmingNow.put(NOT_RECORDED, mark);
        }
        if (recorded) {
            result.put("source_notes", notes.recordCatalogue(calling.context(), calling.build(), calling.source(),
                    kept, withRecords(withStreams(confirmingNow, read), check)));
            // Beside the feed's other source type groups: worth a look, never refused.
            final List<String> across = CatalogueAcrossGroups.notes(kept, GroupCatalogues.others(calling.notesNow()));
            if (!across.isEmpty()) {
                result.put("across_groups", across);
            }
            if (!attempt.stripped().isEmpty()) {
                result.put("source_type_conditions_stripped", attempt.stripped());
            }
            // A change's recognised_by replaces the list: the ways it dropped said.
            final List<String> dropped = CatalogueProposals.droppedWays(calling.catalogue(), kept, proposals);
            if (!dropped.isEmpty()) {
                result.put("ways_dropped", dropped);
            }
        } else if (marked || wasMarked || questionsChanged || !toCheck.isEmpty() || !rejected.isEmpty()) {
            // The vetting's placements to check and set aside kept too, where nothing else changed.
            notes.recordCatalogue(calling.context(), calling.build(), calling.source(), kept, confirmingNow);
        }
        if (notRecordedWhy != null) {
            final String culprits = brought.isEmpty()
                    ? ""
                    : culprits(calling, proposals, read, before, attempt);
            result.put("not_recorded", notRecordedSaid(recorded, refused, notRecordedWhy, marked,
                    applied.notInCatalogue()) + culprits);
        }
        final boolean amendmentSent = !changed && brought.isEmpty() && refused.isEmpty()
                                      && amendedDigest(confirming(calling.notesNow())) != null;
        if (amendmentSent) {
            // The user's amendments sent, leaving the set as it was (one the check refuses, the user then choosing the
            // rule as it was): the set is put to them again. Kept as amended, every confirm=true would replay the
            // amendment, and the build would stop.
            final Map<String, Object> marks = withStreams(confirming(calling.notesNow()), read);
            marks.remove(NOT_RECORDED);
            marks.remove(AMENDED);
            marks.put(RecordSourceNotesTool.RECORDS, CatalogueTables.recordsOf(check));
            notes.recordCatalogue(calling.context(), calling.build(), calling.source(), kept, marks);
        }
        if (!refused.isEmpty()) {
            result.put("refused", refused.stream().map(CatalogueProposals.Refused::toJson).toList());
        }
        if (ofTypes == null) {
            result.put("check", check.toJson());
        } else {
            // Not the section's: the records no event type recognises are the whole catalogue's to account for.
            final Map<String, Object> own = check.ofTypes(ofTypes).toJson();
            own.remove("uncatalogued");
            own.remove("unparsed");
            result.put("check", own);
        }
        if (!appliedForAgent.isEmpty() || !heldBack.isEmpty() || !toCheck.isEmpty() || !rejected.isEmpty()
            || !notVetted.isEmpty()) {
            final Map<String, Object> byReview = new LinkedHashMap<>();
            byReview.put("about", "Applied for you from the focused look and the review, one placement at a time "
                                  + "(as the check allowed): undo any you disagree with by a change (placements "
                                  + "[{path, remove: true}], or kept_as_data with why).");
            if (!appliedForAgent.isEmpty()) {
                byReview.put("applied", appliedForAgent.subList(0, Math.min(MOST_APPLIED_SAID,
                        appliedForAgent.size())));
            }
            if (!heldBack.isEmpty()) {
                byReview.put("held_back", heldBack.subList(0, Math.min(MOST_APPLIED_SAID, heldBack.size())));
            }
            if (!toCheck.isEmpty()) {
                // Shown to the user above the set's table: placed only if they keep one.
                byReview.put("to_check", saidWithWhy(toCheck));
            }
            if (!rejected.isEmpty()) {
                // Advice: the vetting's reason, for the agent to weigh.
                byReview.put("not_applied", saidWithWhy(rejected));
            }
            if (!notVetted.isEmpty()) {
                byReview.put("not_vetted", notVetted.stream().map(SuggestedPlacements.Suggested::said).toList());
            }
            if (!toCheck.isEmpty() || !rejected.isEmpty() || !notVetted.isEmpty()) {
                byReview.put("vetted", "to_check: doubtful, not applied (but one marked applied: the schema requires "
                                       + "its element); once every set is confirmed, one form asks the user whether "
                                       + "to apply them, so don't place or ask about them yourself. not_applied: "
                                       + "rejected, with why; place one only if you're sure "
                                       + "it is right. not_vetted: the vetting couldn't be had for them, so they "
                                       + "weren't applied; place one only if you're sure it is right (the next check "
                                       + "vets them again).");
            }
            result.put(APPLIED_BY_REVIEW, byReview);
        }
        // Those not vetted are said in not_vetted alone, not also as the look's to act on.
        final Set<String> vettedOut = new LinkedHashSet<>(JsonValues.strings(confirmingNow.get(VETTED_OUT)));
        notVetted.forEach(one -> vettedOut.add(one.key()));
        ToolDeadline.paused(() -> FocusedLooks.of(calling.context().sideCalls(), calling.build(), kept, check,
                        vettedOut, sideCallRun))
                .ifPresent(looks -> result.put(FOCUSED_LOOK, looks));
        ToolDeadline.paused(() -> FocusedJudge.of(calling.context().sideCalls(), calling.build(), kept, check,
                        notes.schemaOrNull(calling.context(), calling.build()), sideCallRun))
                .ifPresent(review -> result.put(REVIEW, review));
        final ModelSideCalls sideCalls = calling.context().sideCalls();
        if ((sideCalls == null || !sideCalls.available()) && !kept.eventTypes().isEmpty()) {
            // Otherwise the look, the review and the vetting finding nothing reads as nothing to find.
            result.put(SIDE_CHECKS_NOT_RUN, "The review, the focused look and the vetting of suggested placements "
                                            + "weren't run: " + (sideCalls == null
                    ? "there is no model to ask"
                    : sideCalls.via()) + ". Nothing was checked or added by them: each event type's Data fields "
                                            + "(check.typing.<TypeId>.to_account) are yours alone to place or keep as "
                                            + "Data with why.");
        }
        final List<String> unanswered = sideCallRun.said();
        if (!unanswered.isEmpty()) {
            // A side call that couldn't be had, or answered only in part, is said rather than read as finding nothing.
            result.put(SIDE_CALLS_UNANSWERED, unanswered);
        }
        final List<String> notInSample = CatalogueTables.notInSample(check).stream()
                .filter(typeId -> ofTypes == null || ofTypes.contains(typeId))
                .toList();
        if (!notInSample.isEmpty()) {
            result.put("not_in_sample", notInSample.stream()
                    .map(typeId -> typeId + ": not in the sample (kept, and said so in the review)")
                    .toList());
        }
        final List<EventType> documentedUnseen = DocumentedTypes.unseen(kept, check).stream()
                .filter(type -> ofTypes == null || ofTypes.contains(type.typeId()))
                .toList();
        if (!documentedUnseen.isEmpty()) {
            result.put("documented_unseen", documentedUnseen.stream()
                    .map(type -> type.typeId() + (EventType.USER_NAMED.equals(type.basis())
                            ? ": named by the user"
                            : ": from the documentation") + ", no record in the sample: once the sampled event "
                                   + "types are confirmed, confirm=true lays it beside them (its documented step)")
                    .toList());
        }
        // No table of the set the user confirms next: only confirm=true's needs_showing result carries it (otherwise a
        // model may show and restyle the check's table before confirming, and the chat then show the confirmation's
        // too). The counts, problems and typing are the agent's to judge the catalogue by.
        final List<EventType> next = nextSet(kept);
        if (ofTypes == null) {
            result.put("catalogue", compact(kept));
        } else {
            result.put("catalogue_size", kept.eventTypes().size() + " event types (the whole check and catalogue "
                                         + "in the listing)");
        }
        // The listing is of what was recorded only; proposals not recorded are saved apart, marked so (otherwise the
        // listing of a refused batch would show its event types as the catalogue).
        if (recorded) {
            saved(calling, kept, check).ifPresent(path -> result.put("listing", path));
        } else if (!first.applied().catalogue().equals(calling.catalogue())) {
            // Every proposal as sent, with its check.
            savedProposed(calling, first.applied().catalogue(), first.check(), refused)
                    .ifPresent(path -> result.put(PROPOSED_LISTING, path));
        }
        result.put(HINT, amendmentSent
                ? "These proposals leave the catalogue as it was. The user's amendments are taken as sent: "
                  + ToolName.CATALOGUE_EVENT_TYPES.id() + " confirm=true puts the set to the user again."
                : proposedHint(recorded, brought, refused, check, attempt.applied().catalogue()));
        // Never on to the user while any proposal was refused (otherwise, with event types refused as not in the
        // catalogue, the next call could put the drop rule alone to the user).
        result.put("next", (recorded || amendmentSent) && refused.isEmpty() && !check.refused()
                           && check.unplacedOf(typeIds(next)).isEmpty()
                ? next(calling.build(), Map.of(CONFIRM_ARG, true), "puts the next set of event types to the user: "
                                                                   + "its table shown in the chat, then a short form")
                : next(calling.build(), Map.of(PROPOSALS_ARG, "<corrections>"), "checks the catalogue again"));
        return result;
    }

    // The agent's proposals with the suggested changes after them: what each applied places added to applied, and each
    // held back with the problem it brings to held. A suggested change the check finds a problem in is held back, never
    // the agent's own proposal: a problem is put down to a proposal by its TypeId, so an agent's add of a type could
    // otherwise be held for what only the suggested change of that type brought (the adds held silently, the catalogue
    // never having them). Empty when no suggested change can be applied.
    /// The confirmation's marks with the review's questions of action elements as the review now asks them: each event
    /// type reviewed has its question replaced (or removed where it asks none), one no longer in the catalogue removed,
    /// and the rest kept (a review that couldn't be had leaves the last one).
    ///
    /// @param confirming The confirmation's marks, changed in place.
    /// @param review     The review's questions in this call.
    /// @param catalogue  The catalogue as kept.
    /// @return True if the questions changed.
    static boolean withReviewQuestions(final Map<String, Object> confirming,
                                       final FocusedJudge.ActionQuestions review,
                                       final Catalogue catalogue) {
        final Map<String, Object> before = JsonValues.mapOrEmpty(confirming.get(REVIEW_QUESTIONS));
        final Map<String, Object> now = new LinkedHashMap<>(before);
        now.keySet().removeIf(typeId -> catalogue.eventType(typeId) == null);
        review.reviewed().forEach(now::remove);
        review.questions().forEach((typeId, question) -> now.put(typeId, question.toJson()));
        if (now.isEmpty()) {
            confirming.remove(REVIEW_QUESTIONS);
        } else {
            confirming.put(REVIEW_QUESTIONS, now);
        }
        return !now.equals(before);
    }

    /// Whether a placement writes its element in every record of its event type, as the check measured it: a fixed
    /// value always does; a field, pair or group by its fill (`N of N`); anything the check doesn't measure (an
    /// xpath, a lookup) is taken as not. A doubted or unvetted placement filling an element the schema requires is
    /// applied only then: applied where some records leave it empty, those fail the schema, and a made-up default is
    /// the agent's way out.
    ///
    /// @param check     The check with the placement tried.
    /// @param typeId    Its event type.
    /// @param placement The placement.
    /// @return True if every record of the type fills it.
    static boolean alwaysFilled(final CatalogueCheckResult check, final String typeId,
                                final Map<String, Object> placement) {
        if (placement.get(Placement.VALUE) != null) {
            return true;
        }
        final String fill = fillOf(check, typeId, placement);
        if (fill == null) {
            return false;
        }
        final String[] parts = fill.split(" of ");
        return parts.length == 2 && parts[0].strip().equals(parts[1].strip());
    }

    /// Why a placement the vetting passed is put to the user instead of applied: it alone fills an element the schema
    /// requires, in only some of its type's records.
    ///
    /// @param check     The check with the placement applied.
    /// @param typeId    Its event type.
    /// @param placement The placement.
    /// @return E.g. `fills an element the schema requires in only 52 of 74 records: the rest would fail the schema`.
    static String partlyFilledWhy(final CatalogueCheckResult check, final String typeId,
                                  final Map<String, Object> placement) {
        final String fill = fillOf(check, typeId, placement);
        return "fills an element the schema requires in only " + (fill == null
                ? "some"
                : fill) + " records: the rest would fail the schema, so place another field every record holds "
               + "there, or this one only if the user keeps it";
    }

    // A placement's fill in its event type's records ("N of M"), or null where the check doesn't measure it.
    private static String fillOf(final CatalogueCheckResult check, final String typeId,
                                 final Map<String, Object> placement) {
        final CatalogueCheckResult.Typing typing = check == null || check.typing() == null
                ? null
                : check.typing().get(typeId);
        if (typing == null) {
            return null;
        }
        final String key;
        if (placement.get("field") instanceof final String field && !field.isBlank()) {
            key = field;
        } else if (placement.get(Placement.PAIR) instanceof final Map<?, ?> pair) {
            key = CatalogueCheckResult.Typing.pairKey(pair.get("list"), pair.get("name"));
        } else {
            key = ToolText.str(JsonValues.mapOrEmpty(placement.get(Placement.FOR_EACH)).get("array"));
        }
        return key == null
                ? null
                : typing.fill().get(key);
    }

    // Each doubted placement with the vetting's reason, at most MOST_APPLIED_SAID.
    private static List<String> saidWithWhy(final List<SuggestedPlacements.Doubted> doubted) {
        return doubted.stream()
                .limit(MOST_APPLIED_SAID)
                .map(one -> one.suggested().said() + (one.why().isBlank()
                        ? ""
                        : " (" + one.why() + ")") + (one.required()
                        ? ", applied: the schema requires its element"
                        : ""))
                .toList();
    }

    // Why the trial's last proposal (a placement to check) is refused, or brings problems; null where neither.
    private static String refusedWhy(final Attempt attempt, final int index, final Map<?, ?> change) {
        for (final CatalogueProposals.Refused refusal : attempt.applied().refused()) {
            if (refusal.index() == index) {
                return refusal.why();
            }
        }
        if (attempt.brought().isEmpty()) {
            return null;
        }
        final List<String> problems = attempt.byProposal().get(index);
        return problems == null || problems.isEmpty()
                ? problemOf(attempt.brought(), change)
                : problemOf(problems, change);
    }

    // Of the problems put down to a suggested change's event type, the one naming its placement, else the first
    // (otherwise, say, a team's Type and Id placements would be held back with its Name placement's problem).
    private static String problemOf(final List<String> problems, final Map<?, ?> change) {
        return placementPath(change)
                .map(path -> "placement '" + path + "'")
                .flatMap(said -> problems.stream().filter(problem -> problem.contains(said)).findFirst())
                .orElse(problems.getFirst());
    }

    private Optional<Attempt> withSuggested(final Calling calling,
                                            final List<Map<?, ?>> proposals,
                                            final List<SuggestedPlacements.Suggested> suggested,
                                            final CatalogueReading.Records read,
                                            final Set<String> before,
                                            final Map<Integer, List<String>> withheld,
                                            final List<String> applied,
                                            final List<String> held) {
        if (suggested.isEmpty()) {
            return Optional.empty();
        }
        final List<Map<?, ?>> combined = new ArrayList<>(proposals);
        suggested.forEach(one -> combined.add(one.change()));
        final Map<Integer, List<String>> holding = new LinkedHashMap<>(withheld);
        Attempt attempt = attempt(calling, combined, read, before, Set.copyOf(holding.keySet()));
        for (int round = 0; round < combined.size() && !attempt.brought().isEmpty(); round++) {
            boolean heldMore = false;
            for (final Map.Entry<Integer, List<String>> entry : attempt.byProposal().entrySet()) {
                for (final int index : named(entry.getValue(), suggestedFor(entry.getKey(), proposals, combined),
                        combined)) {
                    heldMore |= holding.putIfAbsent(index, entry.getValue()) == null;
                }
            }
            if (!heldMore) {
                break;
            }
            attempt = attempt(calling, combined, read, before, Set.copyOf(holding.keySet()));
        }
        if (!attempt.brought().isEmpty()) {
            return Optional.empty();
        }
        // A suggested change the proposals refuse (a path the schema hasn't, say) is held back too.
        final Map<Integer, String> refusedWhy = new HashMap<>();
        attempt.applied().refused().forEach(refusal -> refusedWhy.putIfAbsent(refusal.index(), refusal.why()));
        final List<String> appliedNow = new ArrayList<>();
        for (int index = proposals.size(); index < combined.size(); index++) {
            final String said = suggested.get(index - proposals.size()).said();
            final List<String> problems = holding.get(index);
            if (refusedWhy.containsKey(index)) {
                held.add(said + " (" + refusedWhy.get(index) + ")");
            } else if (problems == null) {
                appliedNow.add(said);
            } else {
                held.add(said + " (" + (problems.isEmpty()
                        ? "the check refused it"
                        : problemOf(problems, combined.get(index))) + ")");
            }
        }
        if (appliedNow.isEmpty()) {
            return Optional.empty();
        }
        applied.addAll(appliedNow);
        return Optional.of(attempt);
    }

    // Of the suggested changes, those whose placement the problems name (the check says a placement's problem as
    // "placement '<path>'"), else all of them. A problem is put down to a proposal by its TypeId alone, so without this
    // one bad placement would hold back every suggestion of its event type (e.g. an AuthService/Id placement the action
    // element hasn't, holding back the type's five good ones).
    private static List<Integer> named(final List<String> problems,
                                       final List<Integer> suggested,
                                       final List<Map<?, ?>> combined) {
        final List<Integer> named = suggested.stream()
                .filter(index -> placementPath(combined.get(index))
                        .map(path -> "placement '" + path + "'")
                        .filter(said -> problems.stream().anyMatch(problem -> problem.contains(said)))
                        .isPresent())
                .toList();
        return named.isEmpty()
                ? suggested
                : named;
    }

    // The path of a suggested change's one placement.
    private static Optional<String> placementPath(final Map<?, ?> change) {
        return change.get("placements") instanceof final List<?> placements
               && placements.size() == 1
               && placements.getFirst() instanceof final Map<?, ?> placement
                ? Optional.ofNullable(ToolText.str(placement.get("path")))
                : Optional.empty();
    }

    // The suggested changes a problem put down to a proposal stands for: those of the proposal's event type, whether
    // the agent's proposal or a suggested change (a problem is put down to every proposal of its TypeId).
    private static List<Integer> suggestedFor(final int index,
                                              final List<Map<?, ?>> proposals,
                                              final List<Map<?, ?>> combined) {
        final String typeId = ToolText.str(combined.get(index).get("type_id"));
        final List<Integer> out = new ArrayList<>();
        for (int other = proposals.size(); other < combined.size(); other++) {
            if (typeId != null && typeId.equals(ToolText.str(combined.get(other).get("type_id")))) {
                out.add(other);
            }
        }
        return out;
    }

    // The proposals applied over the catalogue, those left out aside, and checked: the problems they bring.
    private Attempt attempt(final Calling calling,
                            final List<Map<?, ?>> proposals,
                            final CatalogueReading.Records read,
                            final Set<String> before,
                            final Set<Integer> left) {
        return attempt(calling, calling.catalogue(), proposals, read, before, left);
    }

    // The proposals applied over the catalogue given, those left out aside, and checked.
    private Attempt attempt(final Calling calling,
                            final Catalogue base,
                            final List<Map<?, ?>> proposals,
                            final CatalogueReading.Records read,
                            final Set<String> before,
                            final Set<Integer> left) {
        final CatalogueProposals.Applied proposed = CatalogueProposals.apply(base, proposals, left,
                GroupCatalogues.others(calling.notesNow()), documentationKept(calling.notesNow()));
        // A condition on the source type field the proposed event types don't need is left out, and said.
        final CatalogueCheck.Stripped stripped = CatalogueCheck.withoutRedundantSourceTypeConditions(
                proposed.catalogue(), read.sample(), Set.copyOf(proposed.typeIds().values()));
        final CatalogueProposals.Applied reopened = new CatalogueProposals.Applied(withLeaves(stripped.catalogue(),
                notes.schemaOrNull(calling.context(), calling.build())), proposed.refused(), proposed.typeIds());
        final CatalogueCheckResult check = check(calling, reopened.catalogue(), read);
        // The catch-all the user confirmed stays confirmed where the change leaves no shape uncatalogued that it wasn't
        // confirmed for (otherwise the form is asked again and again, at 300, 119 and 28 records, as event types are
        // added); one new uncatalogued shape puts it to them again.
        final Catalogue.CatchAll was = base.catchAll();
        final CatalogueProposals.Applied applied = was.confirmed() && !reopened.catalogue().catchAll().confirmed()
                                                   && was.covers(signatures(check))
                ? new CatalogueProposals.Applied(reopened.catalogue().withCatchAll(was), reopened.refused(),
                reopened.typeIds())
                : reopened;
        final List<CatalogueValidation.Problem> brought = check.problems().stream()
                .filter(problem -> !before.contains(said(problem)))
                .toList();
        return new Attempt(applied, check, brought, stripped.said());
    }

    // The proposals checked with no records: each applied over the catalogue (its basis, its TypeId and its keys) and
    // the catalogue's own checks run (CatalogueValidation: its ways' form, its action element's meaning), the problems
    // a proposal's event type brings withholding it.
    private StaticRefusals staticallyRefused(final Calling calling, final List<Map<?, ?>> proposals) {
        final EventSchema schema = notes.schemaOrNull(calling.context(), calling.build());
        final Map<Integer, List<String>> unasked = unaskedRoles(calling, proposals);
        final CatalogueProposals.Applied applied = CatalogueProposals.apply(calling.catalogue(), proposals,
                Set.copyOf(unasked.keySet()), GroupCatalogues.others(calling.notesNow()),
                documentationKept(calling.notesNow()));
        final Set<String> before = new LinkedHashSet<>();
        CatalogueValidation.problems(withLeaves(calling.catalogue(), schema), schema)
                .forEach(problem -> before.add(said(problem)));
        final List<CatalogueValidation.Problem> brought = CatalogueValidation.problems(withLeaves(
                        applied.catalogue(), schema), schema).stream()
                .filter(problem -> !before.contains(said(problem)))
                .toList();
        final Map<Integer, List<String>> withheld = new LinkedHashMap<>(unasked);
        for (final CatalogueValidation.Problem problem : brought) {
            applied.typeIds().forEach((index, typeId) -> {
                if (typeId != null && typeId.equalsIgnoreCase(problem.typeId())) {
                    withheld.computeIfAbsent(index, key -> new ArrayList<>()).add(said(problem));
                }
            });
        }
        return new StaticRefusals(applied, withheld);
    }

    // The proposals marking a timeline role as the user's (role_said_by_user) while their latest answer on the set
    // isn't "Change them" (e.g. sent after the user had accepted the roles, one overriding the schema's Logon role),
    // withheld with why.
    private static Map<Integer, List<String>> unaskedRoles(final Calling calling, final List<Map<?, ?>> proposals) {
        final Map<Integer, List<String>> out = new LinkedHashMap<>();
        if (rolesChangeAsked(confirming(calling.notesNow()))) {
            return out;
        }
        for (int i = 0; i < proposals.size(); i++) {
            if (CatalogueProposals.roleSaidByUser(proposals.get(i))) {
                out.put(i, List.of(CatalogueProposals.ROLE_SAID_BY_USER + " is for a role the user asked for, "
                                   + "having answered the set's timeline roles question '" + CHANGE_ROLES + "'; "
                                   + "they haven't: send it without " + CatalogueProposals.ROLE_SAID_BY_USER
                                   + " (a role the schema settles is then refused)"));
            }
        }
        return out;
    }

    // Whether the user's latest answer on the set chose to change the timeline roles.
    private static boolean rolesChangeAsked(final Map<String, Object> confirming) {
        return Boolean.TRUE.equals(JsonValues.mapOrEmpty(confirming.get(AMENDED)).get(ROLES_CHANGE));
    }

    // Every proposal refused with no records read: nothing recorded, each refusal said, and what to send again.
    private Map<String, Object> refusedStatically(final Calling calling,
                                                  final List<Map<?, ?>> proposals,
                                                  final CatalogueProposals.ActionsLeftOut leftOut,
                                                  final StaticRefusals early) {
        final List<CatalogueProposals.Refused> refused = refused(proposals, early.applied(), early.withheld());
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put(STATUS, CHECKED);
        result.put("recorded", false);
        if (!leftOut.said().isEmpty()) {
            result.put("actions_left_out", leftOut.said());
        }
        final boolean marked = !early.withheld().isEmpty();
        final String why = notRecordedWhy(List.of(), early.withheld(), early.applied().refused());
        final Map<String, Object> confirmingNow = confirming(calling.notesNow());
        final boolean wasMarked = confirmingNow.remove(NOT_RECORDED) != null;
        if (marked) {
            final Map<String, Object> mark = new LinkedHashMap<>();
            mark.put(WHY, why);
            mark.put(DIGEST, catalogueDigest(calling.catalogue()));
            confirmingNow.put(NOT_RECORDED, mark);
        }
        if (marked || wasMarked) {
            notes.recordCatalogue(calling.context(), calling.build(), calling.source(), calling.catalogue(),
                    confirmingNow);
        }
        result.put("not_recorded", notRecordedSaid(false, refused, why, marked,
                early.applied().notInCatalogue()));
        result.put("refused", refused.stream().map(CatalogueProposals.Refused::toJson).toList());
        result.put("catalogue", compact(calling.catalogue()));
        // An add sent again of a type recorded already (as an agent may send one to get a check): said once.
        result.put(HINT, "Every proposal was refused before any record was read (refused says why for each): "
                         + "correct them and send them again; the records are checked once a proposal can be "
                         + "applied." + (early.applied().addedAgain()
                ? " " + ADDED_AGAIN
                : ""));
        result.put("next", next(calling.build(), Map.of(PROPOSALS_ARG, "<corrections>"), "checks the catalogue "
                                                                                          + "again"));
        return result;
    }

    // Whether the build's source notes keep or reference documentation (record_source_notes documents or
    // references), which event types of basis documentation rest on.
    private static boolean documentationKept(final Map<String, Object> notesNow) {
        return !JsonValues.strings(NullSafe.map(notesNow).get(RecordSourceNotesTool.DOCUMENTS_ARG)).isEmpty()
               || !JsonValues.strings(NullSafe.map(notesNow).get(RecordSourceNotesTool.REFERENCES_ARG)).isEmpty();
    }

    // The likely culprits of problems in event types no proposal is of: each proposal that brings one of them applied
    // alone, and how many sample records each proposal shares with the event types that have them, so the agent can
    // send the proposals again without them, or narrow them.
    private String culprits(final Calling calling,
                            final List<Map<?, ?>> proposals,
                            final CatalogueReading.Records read,
                            final Set<String> before,
                            final Attempt attempt) {
        final Set<String> problemTypes = new LinkedHashSet<>();
        attempt.broughtProblems().forEach(problem -> problemTypes.add(problem.typeId()));
        final Set<String> brought = new LinkedHashSet<>(attempt.brought());
        final Map<Integer, String> applied = attempt.applied().typeIds();
        final List<String> said = new ArrayList<>();
        final Set<String> named = new LinkedHashSet<>();
        if (applied.size() <= MOST_ALONE) {
            for (final Map.Entry<Integer, String> one : applied.entrySet()) {
                final Set<Integer> others = new LinkedHashSet<>();
                for (int i = 0; i < proposals.size(); i++) {
                    if (i != one.getKey()) {
                        others.add(i);
                    }
                }
                final Attempt alone = attempt(calling, proposals, read, before, others);
                if (alone.brought().stream().anyMatch(brought::contains)) {
                    named.add(one.getValue());
                    said.add(one.getValue() + " (alone it brings them" + sharing(one.getValue(), problemTypes,
                            attempt.check()) + ")");
                }
            }
        }
        if (said.isEmpty()) {
            // No one alone: those sharing records with the event types that have them.
            applied.values().forEach(typeId -> {
                final String shares = sharing(typeId, problemTypes, attempt.check());
                if (!shares.isEmpty() && named.add(typeId)) {
                    said.add(typeId + " (" + shares.substring(2) + ")");
                }
            });
        }
        if (said.isEmpty()) {
            return "";
        }
        return " The problems are in event types already recorded (" + String.join(", ", problemTypes) + "), so which "
               + "proposal brought them can't be told; likely: " + String.join("; ", said) + ". Send the proposals "
               + "again without them, or narrow them.";
    }

    // How many sample records an event type shares with each of others, said ("", or "; it overlaps A on N sample
    // records and B on M").
    private static String sharing(final String typeId,
                                  final Set<String> others,
                                  final CatalogueCheckResult check) {
        final List<String> said = new ArrayList<>();
        for (final CatalogueCheckResult.Overlap overlap : check.overlaps()) {
            final List<String> pair = overlap.typeIds();
            if (pair.stream().anyMatch(typeId::equalsIgnoreCase)) {
                pair.stream()
                        .filter(other -> !other.equalsIgnoreCase(typeId) && others.contains(other))
                        .forEach(other -> said.add(other + " on " + overlap.records() + (said.isEmpty()
                                ? " sample records"
                                : "")));
            }
        }
        return said.isEmpty()
                ? ""
                : "; it overlaps " + String.join(" and ", said);
    }

    // Every proposal not recorded, in the order given: those that couldn't be applied, and those refused for the
    // problems their event types bring.
    private static List<CatalogueProposals.Refused> refused(final List<Map<?, ?>> proposals,
                                                            final CatalogueProposals.Applied applied,
                                                            final Map<Integer, List<String>> withheld) {
        final List<CatalogueProposals.Refused> out = new ArrayList<>(applied.refused());
        withheld.forEach((index, problems) -> out.add(new CatalogueProposals.Refused(index,
                text(proposals.get(index).get(CatalogueProposals.TYPE_ID)), "not recorded: it brings problems (the "
                                                                            + "rest of the proposals are checked "
                                                                            + "without it): " + String.join("; ",
                problems.subList(0, Math.min(5, problems.size()))))));
        out.sort(Comparator.comparingInt(CatalogueProposals.Refused::index));
        return out;
    }

    // What a call's not_recorded says: what wasn't recorded and why, and what to do.
    private static String notRecordedSaid(final boolean recorded,
                                          final List<CatalogueProposals.Refused> refused,
                                          final String why,
                                          final boolean marked,
                                          final List<String> notInCatalogue) {
        final String absent = notInCatalogue.isEmpty()
                ? ""
                : " Not in the catalogue, so NOT recorded: " + String.join(", ", notInCatalogue) + ": send "
                  + (notInCatalogue.size() == 1
                        ? "it"
                        : "each") + " as op: add with all its keys.";
        final String catchAll = marked
                ? " Don't put the catch-all to the user over this catalogue (the records of the proposals not "
                  + "recorded would still be counted as uncatalogued)."
                : "";
        if (recorded) {
            final List<String> names = refused.stream()
                    .map(one -> NullSafe.nonBlankStringElse(one.typeId(), "proposal " + one.index()))
                    .toList();
            return "Not recorded: " + String.join(", ", names) + " (refused says why for each), as " + why
                   + "; the rest were recorded. Correct those and send them again." + absent + catchAll;
        }
        return "Nothing was recorded: " + why + ". The catalogue is as it was: correct the proposals and send them "
               + "again." + absent + catchAll;
    }

    // Why proposals weren't recorded, in plain words: the problems they bring, and why any was refused; null where
    // there is nothing to say (proposals that change nothing, with nothing refused).
    private static String notRecordedWhy(final List<String> brought,
                                         final Map<Integer, List<String>> withheld,
                                         final List<CatalogueProposals.Refused> unapplied) {
        final List<String> problems = new ArrayList<>(brought);
        withheld.values().forEach(problems::addAll);
        final List<String> said = new ArrayList<>();
        if (!problems.isEmpty()) {
            said.add("the proposals bring problems: " + String.join("; ", problems.subList(0, Math.min(5,
                    problems.size()))) + (problems.size() > 5
                    ? "; and " + (problems.size() - 5) + " more (refused)"
                    : ""));
        }
        if (!unapplied.isEmpty()) {
            said.add("the proposals were refused: " + String.join("; ", unapplied.stream()
                    .limit(5)
                    .map(one -> NullSafe.nonBlankStringElse(one.typeId(), "proposal " + one.index()) + ": "
                                + one.why())
                    .toList()) + (unapplied.size() > 5
                    ? "; and " + (unapplied.size() - 5) + " more (refused)"
                    : ""));
        }
        return said.isEmpty()
                ? null
                : String.join("; and ", said);
    }

    // The catalogue's identity, to tell whether it changed since a mark was made.
    private static String catalogueDigest(final Catalogue catalogue) {
        return Consent.reviewId(ToolJson.dumpsSortedKeys(catalogue.toJson()));
    }

    // Why the latest proposals recorded nothing, where they were sent over the catalogue as it is now; empty where
    // they were recorded, or the catalogue has changed since.
    private static Optional<Map<String, Object>> notRecorded(final Calling calling) {
        final Map<String, Object> mark = JsonValues.map(confirming(calling.notesNow()).get(NOT_RECORDED));
        return mark != null && catalogueDigest(calling.catalogue()).equals(mark.get(DIGEST))
                ? Optional.of(mark)
                : Optional.empty();
    }

    private static String proposedHint(final boolean recorded,
                                       final List<String> brought,
                                       final List<CatalogueProposals.Refused> refused,
                                       final CatalogueCheckResult check,
                                       final Catalogue checked) {
        final List<String> said = new ArrayList<>();
        if (!brought.isEmpty()) {
            said.add("Nothing recorded: the proposals bring problems (check.problems): " + String.join("; ",
                    brought.subList(0, Math.min(5, brought.size()))) + ". Correct them and send the proposals "
                     + "again (a regex short and anchored; over long values, starts_with or contains).");
        } else if (!refused.isEmpty()) {
            said.add(refused.size() + " proposal(s) NOT recorded (refused says why for each)" + (recorded
                    ? "; the rest recorded"
                    : "") + ": correct them and send them again before confirm=true (a regex short and anchored; "
                     + "over long values, starts_with or contains).");
        }
        if (!check.overlaps().isEmpty()) {
            said.add(check.overlaps().size() + " overlap(s): a record two event types recognise is refused. "
                     + "check.overlaps names the record, both TypeIds and the fields whose values tell their other "
                     + "records apart: tighten one with a condition on them (op: change); where an overlap has a "
                     + "fix, add its condition (not: true) to the broader type's ways.");
            said.addAll(dropRuleOverlaps(checked, check));
        }
        if (check.several().stream().anyMatch(CatalogueCheckResult.Several::blocking)) {
            said.add("An event type of the draft's seed may be several (check.several): split it into event types "
                     + "by the field named, or say why it is one (op: change, one_type_because).");
        }
        if (!check.notChecked().isEmpty()) {
            said.add("Some conditions can't be checked against the records here (check.not_checked): the records "
                     + "they test are counted apart (may_be); tell them by a field's value where you can.");
        }
        if (!check.unplaced().isEmpty()) {
            said.add(check.unplaced().size() + " element(s) the schema requires that nothing is placed at "
                     + "(check.unplaced), e.g. " + said(check.unplaced().getFirst()) + ": give those event types "
                     + "placements (op: change, placements) before their set is put to the user.");
        }
        final List<String> toAccount = check.typing().entrySet().stream()
                .filter(entry -> entry.getValue().toAccount() != null)
                .map(Map.Entry::getKey)
                .toList();
        if (!toAccount.isEmpty()) {
            said.add("Data fields not yet accounted for in " + String.join(", ", toAccount.subList(0,
                    Math.min(5, toAccount.size()))) + (toAccount.size() > 5
                    ? " (and " + (toAccount.size() - 5) + " more)"
                    : "") + " (check.typing.<TypeId>." + CatalogueCheckResult.TO_ACCOUNT + ": each field with its "
                     + "fill rate and an example, its event_detail, whose children are said once, one line each, "
                     + "in check." + CatalogueCheckResult.ELEMENTS_BY_DETAIL + " (the objects' own leaves said once "
                     + "in check." + CatalogueCheckResult.OBJECTS_ALL + "), EventSource's elements, the lists of "
                     + "things, the name/value lists with their pairs' names and the old/new lists with their "
                     + "properties' names; the elements every one of them has open said once, in check."
                     + CatalogueCheckResult.ELEMENTS_ALL + "). " + ACCOUNT_FOR_DATA
                     + typingExample(toAccount.getFirst()));
        }
        if (check.uncatalogued().records() > 0) {
            said.add(check.uncatalogued().records() + " record(s) no event type recognises (check.uncatalogued, by "
                     + "kind): the catch-all translates them as Unknown" + (check.uncatalogued().dropped() > 0
                    ? ", but the " + check.uncatalogued().dropped() + " the build's mapping's drop rules drop "
                      + "(check.uncatalogued.dropped_by_mapping)"
                    : "") + "; propose event types for those that are events of their own, and a drop: true rule "
                     + "for those the user says to drop.");
        }
        if (said.isEmpty() || recorded && refused.isEmpty() && !check.refused()) {
            said.add("When the catalogue is right, " + ToolName.CATALOGUE_EVENT_TYPES.id()
                    + " confirm=true puts it to the user a set at a time "
                     + "(the table above is the first set).");
        }
        return String.join(" ", said);
    }

    // The catalogue with each event type's affected_as written out to the leaf the affected field's value goes in
    // (User becomes User/Id), as the translation writes it; as given where the schema doesn't say (or is unreadable).
    private static Catalogue withLeaves(final Catalogue catalogue, final EventSchema schema) {
        if (schema == null) {
            return catalogue;
        }
        final List<EventType> types = new ArrayList<>();
        for (final EventType type : catalogue.eventTypes()) {
            if (type.affectedAs() == null || type.affectedAs().isBlank() || type.eventDetail() == null) {
                types.add(type);
                continue;
            }
            final String leaf = EventMeaning.affected(schema, "event type " + type.typeId(), type.eventDetail(),
                    type.affectedAs()).path();
            types.add(leaf == null || leaf.equals(type.affectedAs())
                    ? type
                    : type.withAffectedAs(leaf));
        }
        return catalogue.withEventTypes(types);
    }

    // The scope's records, read as processing will ([CatalogueReading#read]).
    private CatalogueReading.Records read(final Calling calling) {
        return recordReading.read(calling, rawArg(calling.call(), SPLITTER_ARG));
    }

    // The scope's records, read as processing will, the user asked first for long values where processing's string cut
    // hides some records' source type (the long values question, asked by the draft after the catalogue, would come too
    // late: those records can't be routed to any group, and the catalogue would refuse their event types). The draft's
    // own question and record of the answer ([LongValues#apply]), so the draft follows it and never asks again; once
    // kept whole, the records are read again past the cut. Without forms, the question for the agent to ask in the
    // chat, its answer sent as long_values (as the draft takes it).
    private LongValuesAsked readAsking(final Calling calling) {
        final CatalogueReading.Records read = read(calling);
        if (!CatalogueLongValues.sourceTypeCut(calling.catalogue().scope().sourceTypeField(), read.sample())) {
            return new LongValuesAsked(read, null, null);
        }
        final BuildRecords records = buildRecords.get();
        final boolean given = ToolArgs.raw(calling.call(), LongValues.ARG) != null;
        if (!given && LongValues.recorded(records, calling.build()).isPresent()) {
            // The user chose already (to cut them, as the source type is still cut): the refusal says why.
            return new LongValuesAsked(read, null, null);
        }
        final Map<String, Object> draft = JsonValues.deepCopy(read.draft());
        final Optional<Map<String, Object>> showing = LongValues.apply(calling.call(), calling.context(), consent,
                records, calling.build(), draft, calling.notesNow(), calling.startedMs());
        if (showing.isPresent()) {
            // The long fields' table shown first, for a client over /mcp; the form follows on the next call.
            return new LongValuesAsked(read, null, showing.get());
        }
        if (LongValues.recorded(records, calling.build()).isPresent()) {
            return new LongValuesAsked(read(calling), null, null);
        }
        return new LongValuesAsked(read, LongValues.askedInChat(draft, calling.notesNow(),
                ToolName.CATALOGUE_EVENT_TYPES.id() + " build="
                                                                                         + calling.build())
                .orElse(null), null);
    }

    // The catalogue's check over the scope's records.
    private CatalogueCheckResult check(final Calling calling,
                                       final Catalogue catalogue,
                                       final CatalogueReading.Records read) {
        final EventSchema schema = notes.schemaOrNull(calling.context(), calling.build());
        // What the draft writes: for every event (not an event type's Data, its user Authenticate's), and by its own
        // rules, which the translation's rules start from.
        // Old/new lists by the user's answers for the build, as the draft takes them.
        // The drop rules of the draft and of the build's latest mapping: the uncatalogued records they drop are told
        // apart from those the catch-all writes as Unknown (otherwise every record of the sample is said to become
        // Unknown, whatever the drops planned).
        // The build's own latest mapping, where it writes fields, is judged rather than a fresh draft (otherwise fields
        // the build's mapping writes at their elements are counted as Data).
        final Map<String, Object> latest = builds.latestMapping(calling.context(), calling.build()).orElse(null);
        final Map<String, Object> judged = CatalogueCheck.Drafted.writesFields(latest)
                ? latest
                : JsonValues.mapOrEmpty(read.draft().get("mapping"));
        final Map<String, String> sides = ChangeSides.kept(buildRecords.get(), calling.build());
        // The fields seen holding values past the cut: in the draft's profile of these records, and those the user's
        // long values choice was made over (a condition there that can read past the cut is worth a look).
        final Set<String> longFields = new LinkedHashSet<>();
        JsonStringValues.longStringsOf(read.draft()).forEach(entry -> longFields.add(String.valueOf(entry.get(
                "field"))));
        longFields.addAll(LongValues.longFields(buildRecords, calling.build()));
        // The same catalogue checked over the same records as before (the catalogue as it was, a proposal sent again)
        // is checked once: kept with the reading, by all it is checked with.
        final List<String> kindFields = surveyKindFields(calling);
        // A source type group's own mapping holds only its own common entries: what its feed's common module reads
        // (the event time, say) is read for every event too.
        final Set<String> moduleFields = sourceTypeGroupsProvider == null
                ? Set.of()
                : sourceTypeGroupsProvider.get().commonModuleFields(calling.build());
        final String key = Consent.reviewId(ToolJson.dumpsSortedKeys(Arrays.asList(catalogue.toJson(), judged,
                latest, sides, schema == null
                        ? null
                        : schema.version(), List.copyOf(longFields), kindFields, List.copyOf(moduleFields))));
        return read.checked(key, () -> CatalogueCheck.check(catalogue, read.sample(), schema,
                CatalogueCheck.Drafted.of(judged).withChangeSides(sides).withDropsOf(latest)
                        .withCommonFields(moduleFields), longFields, kindFields));
    }

    // The fields the build's survey told the kinds of event apart by (SurveyKindCounts#fields), the uncatalogued
    // records grouped by their values (KindGroups); none without a build.
    private List<String> surveyKindFields(final Calling calling) {
        return calling.build() == null
                ? List.of()
                : List.copyOf(SurveyKindCounts.of(builds.surveyStatesInBuild(calling.build())).fields());
    }

    // The full listing (the catalogue and its check, in full) saved to the session's workspace: its path, or empty
    // without a workspace.
    private Optional<String> saved(final Calling calling, final Catalogue catalogue, final CatalogueCheckResult check) {
        final Map<String, Object> listing = new LinkedHashMap<>();
        listing.put("build", calling.build());
        listing.put("recorded", true);
        listing.put("catalogue", catalogue.toJson());
        listing.put("check", check.toFullJson());
        return written(calling, LISTING_FOLDER + PLAIN.matcher(calling.build()).replaceAll("_") + ".json", listing);
    }

    // A listing written to the session's workspace: its path, or empty without a workspace (or when it can't be).
    private static Optional<String> written(final Calling calling,
                                            final String path,
                                            final Map<String, Object> listing) {
        final Optional<SessionWorkspace> workspace = calling.context().workspace();
        if (workspace.isEmpty()) {
            return Optional.empty();
        }
        try {
            workspace.get().write(WorkspacePath.parse(path), JsonUtil.writeValueAsString(listing, true), null);
            return Optional.of(path);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("The catalogue's listing wasn't saved for {}: {}", calling.build(),
                    e.getMessage()), e);
            return Optional.empty();
        }
    }


    // The proposals of a call that recorded none, with their check, saved apart from the catalogue's listing and
    // marked as not recorded: its path, or empty without a workspace.
    private Optional<String> savedProposed(final Calling calling,
                                           final Catalogue proposed,
                                           final CatalogueCheckResult check,
                                           final List<CatalogueProposals.Refused> refused) {
        final Map<String, Object> listing = new LinkedHashMap<>();
        listing.put("build", calling.build());
        listing.put("recorded", false);
        listing.put("note", "These proposals were NOT recorded: the catalogue is as it was (" + LISTING_FOLDER
                            + "<build>.json, and the result's catalogue). Correct them and send them again.");
        listing.put("proposed_catalogue", proposed.toJson());
        listing.put("check", check.toFullJson());
        listing.put("refused", refused.stream().map(CatalogueProposals.Refused::toJson).toList());
        return written(calling, LISTING_FOLDER + PLAIN.matcher(calling.build()).replaceAll("_") + ".proposed.json",
                listing);
    }

    // The catch-all confirmed for the shapes uncatalogued now, kept so a later change that leaves only some of them
    // uncatalogued doesn't ask again.
    private static Catalogue caught(final Catalogue confirmed, final CatalogueCheckResult check) {
        return confirmed.withCatchAll(confirmed.catchAll().caughtFor(signatures(check)));
    }

    // The records the check found uncatalogued, by their shape's signature, every shape.
    private static Map<String, Integer> signatures(final CatalogueCheckResult check) {
        final Map<String, Integer> out = new LinkedHashMap<>();
        check.uncatalogued().shapes().forEach(shape -> out.merge(shape.signature(), shape.records(), Integer::sum));
        return out;
    }


    // --------------------------------------------------------------------------------
    // Confirmation


    private Map<String, Object> confirmed(final Calling calling) {
        final Catalogue given = catchAllForms.withCatchAllTranslation(calling);
        final Map<String, Object> confirming = confirming(calling.notesNow());
        final LongValuesAsked asked = readAsking(calling);
        if (asked.showing() != null) {
            return asked.showing();
        }
        final CatalogueReading.Records read = asked.read();
        final CatalogueCheckResult check = check(calling, given, read);
        // Confirmed again once the survey found a new kind of event no event type recognises: the catch-all is put to
        // the user again, as a proposal's change puts it; more records of the kinds it was confirmed for don't ask
        // again, nor does one whose kinds weren't kept.
        final Catalogue.CatchAll was = given.catchAll();
        final Catalogue catalogue = !was.confirmed() || was.coversKinds(signatures(check))
                ? given
                : given.withCatchAll(new Catalogue.CatchAll(EventType.PROPOSED, was.allowUnknown(),
                        was.translation()));
        if (check.refused()) {
            throw new ToolRefusal(notConfirmable(catalogue, check) + (asked.question() == null
                    ? ""
                    : " " + asked.question()));
        }
        // Documented event types the sample has no record of wait until the sampled ones and the catch-all are
        // confirmed: then they are laid beside them, reconciled, searched for, kept or left out.
        final Set<String> held = DocumentedTypes.held(catalogue, check, calling.notesNow());
        if (catchAllSettles(catalogue, check, held)) {
            final Catalogue settled = caught(catalogue.withCatchAllConfirmedByUser(), check);
            notes.recordCatalogue(calling.context(), calling.build(), calling.source(), settled,
                    withoutMarks(confirming));
            if (!held.isEmpty() || DocumentedTypes.descriptionsOpen(calling.notesNow(), settled)) {
                return documented.stage(calling.with(notes.notesOf(calling.build()), settled), read, check);
            }
            return done(calling, settled, check, List.of(), true, withoutMarks(confirming));
        }
        final List<EventType> set = nextSet(catalogue, held);
        if (set.isEmpty() && catalogue.catchAll().confirmed()) {
            if (!held.isEmpty() || DocumentedTypes.descriptionsOpen(calling.notesNow(), catalogue)) {
                return documented.stage(calling.with(calling.notesNow(), catalogue), read, check);
            }
            return done(calling, catalogue, check, List.of(), false, confirming);
        }
        final List<CatalogueValidation.Problem> unplaced = check.unplacedOf(typeIds(set));
        if (!unplaced.isEmpty()) {
            throw new ToolRefusal(notPlaced(unplaced));
        }
        return putToUser(calling, catalogue, check, set, confirming);
    }

    // The set (or, none left, the catch-all) put to the user: its table shown, then its form; in Stroom AI's chat both
    // in this call, elsewhere the table first, its form on the next call (see ShownAgain).
    private Map<String, Object> putToUser(final Calling calling,
                                          final Catalogue catalogue,
                                          final CatalogueCheckResult check,
                                          final List<EventType> set,
                                          final Map<String, Object> confirming) {
        final boolean catchAll = set.isEmpty();
        // The catch-all's own translation given in this call (the user said another event for them) is theirs to
        // confirm: the form is shown.
        final Optional<Map<String, Object>> notRecorded = catchAll && catalogue.equals(calling.catalogue())
                ? notRecorded(calling)
                : Optional.empty();
        final String untranslatedBy = untranslatedBy(calling, catalogue);
        final String shown = catchAll
                ? CatalogueCatchAll.catchAllShown(check, catalogue, untranslatedBy)
                : shownSet(calling, catalogue, set, check, confirming);
        final String digest = Consent.reviewId(binding(shown, set, check, catalogue, confirming));
        if (amendedAgainst(digest, set).equals(amendedDigest(confirming))) {
            final String amendments = ToolText.str(JsonValues.map(confirming.get(AMENDED)).get(AMENDMENTS));
            if (!catchAll && !rolesChangeAsked(confirming) && Consent.acceptsAsIs(amendments)) {
                // Recorded before an accepting answer was taken as one: the user's own acceptance, typed in the set's
                // form.
                return accepted(calling, catalogue, check, set, digest, confirming);
            }
            if (!isTrue(argsMap(calling.call()).get(ANSWERED_ARG))) {
                if (!catchAll) {
                    // Called again with nothing sent: what the user wrote is said again, as when they wrote it, not
                    // refused (refused, the agent would fall back on asking the user itself).
                    final Map<String, Object> again = amendedSet(calling, catalogue, set, digest, confirming,
                            amendments, rolesChangeAsked(confirming));
                    again.put(HINT, "Called again with nothing sent, so what the user wrote stands, as below. "
                                    + again.get(HINT));
                    return again;
                }
                throw new ToolRefusal("The user wrote in this set's form: \"" + amendments + "\". If it asks "
                                      + "for changes, send them first, as proposals (op: change, or add and remove), "
                                      + "in one call; the set is then put to them again. If it is a question, answer "
                                      + "it in the chat (" + ToolName.CATALOGUE_EVENT_TYPES.id() + " build="
                                      + calling.build() + " " + EXPLAIN_ARG
                                      + "=<TypeIds or action elements>), then call confirm=true " + ANSWERED_ARG
                                      + "=true: the set is put to them again as it is. Ask them in the chat if you "
                                      + "can't tell which.");
            }
            final Map<String, Object> written = JsonValues.map(confirming.get(AMENDED));
            if (ShownAgain.notRepliedInChat(calling.context(), written.get(ShownAgain.CHAT),
                    written.get(ShownAgain.PLACE))) {
                // Nothing written to the user since they wrote in the form (otherwise the agent may explain, read
                // files, then put the set again without ever answering).
                throw new ToolRefusal("The user wrote in this set's form: \"" + amendments + "\", and nothing has "
                                      + "been said to them since. Answer their question in the chat first, then call "
                                      + ToolName.CATALOGUE_EVENT_TYPES.id() + " build=" + calling.build()
                                      + " confirm=true " + ANSWERED_ARG
                                      + "=true: the set is put to them again as it is.");
            }
            // Their question answered in the chat: the set put to them again as it is, never accepted for them.
            confirming.remove(AMENDED);
        }
        if (!calling.context().userQuestions().canAsk()) {
            return withoutForms(calling, catalogue, check, set, shown, confirming);
        }
        if (!catchAll && acceptedDigest(set).equals(confirming.get(SET_ACCEPTED))) {
            // The set accepted, unchanged since but for its timeline roles: its acceptance stands, its proposed roles
            // asked in their own form; none left to propose, it is confirmed.
            return rolesProposed(set)
                    ? rolesAnswered(calling, catalogue, check, set, digest, confirming)
                    : afterConfirming(calling, catalogue.confirmedByUser(typeIds(set)), check,
                            typeIds(set).stream().toList(), withoutMarks(confirming));
        }
        // In Stroom AI's chat the form's details under the set's table, one message.
        if (!shownInChat(calling, catalogue, check, confirming, SHOWN, digest, consent.withDetailsInChat(
                calling.call(), calling.context(), shown, formRequest(calling, catalogue, check, set, shown,
                        confirming)))) {
            if (!freshlyShown(JsonValues.map(confirming.get(SHOWN)), digest, calling)) {
                // Shown long ago, or another set: shown again, right before its form (otherwise, after a set is shown
                // and the agent drafts for some forty calls, the form would ask about a table far up the chat).
                return presented(calling, catalogue, check, set, shown, confirming,
                        whyShownAgain(JsonValues.map(confirming.get(SHOWN)), digest, calling));
            }
            asked(calling, catalogue, confirming, SHOWN, digest);
        }
        final Catalogue now;
        if (catchAll) {
            final Consent.Request request = formRequest(calling, catalogue, check, set, shown, confirming);
            try {
                consent.require(calling.call(), calling.context().formTitled("Catch-all records"), request);
            } catch (final Consent.SentInstead e) {
                throw new ToolRefusal(sentInstead(calling.build(), request.summary(), e.sent()));
            } catch (final ToolRefusal e) {
                if (Consent.notAgreed(request.summary(), ToolName.CATALOGUE_EVENT_TYPES.id(), false)
                        .equals(e.getMessage())) {
                    throw new ToolRefusal(CatalogueCatchAll.catchAllDeclined(calling.build(), catalogue, check,
                            untranslatedBy, notRecorded.map(mark -> String.valueOf(mark.get(WHY))).orElse(null)));
                }
                throw e;
            }
            // Left untranslated as the existing pipeline leaves them: no reason for Unknown kept.
            now = caught(untranslatedBy == null
                    ? catalogue.withCatchAllConfirmedByUser(catchAllForms.catchAllReason(calling))
                    : catalogue.withCatchAllConfirmedByUser(), check);
        } else {
            // A drop rule is no event type: counted apart (a user would otherwise ask how Drop-PEGAOperational is an
            // event type, when it sounds like a rule).
            // One read as one (not "Accept all 1 event type", "the 1 event type in the chat, as they are").
            final boolean one = set.size() == 1;
            final String accept = (one
                    ? "Accept the "
                    : "Accept all ") + CatalogueSummary.counted(set);
            final Consent.Request request = formRequest(calling, catalogue, check, set, shown, confirming);
            try {
                consent.require(calling.call(), calling.context().formTitled("Event types"), request);
            } catch (final Consent.SentInstead e) {
                throw new ToolRefusal(sentInstead(calling.build(), formText(accept, one), e.sent()));
            }
            final Consent.Change amended = consent.changes(calling.context()).get(AMENDMENTS);
            // Their own words accepting the set as it is (with nothing asked of the agent) accept it, as the button
            // does.
            if (amended != null && NullSafe.isNonBlankString(amended.theirs())
                && !amended.theirs().strip().equalsIgnoreCase(accept) && !Consent.acceptsAsIs(amended.theirs())) {
                return amendedSet(calling, catalogue, set, digest, confirming, amended.theirs().strip(), false);
            }
            return accepted(calling, catalogue, check, set, digest, confirming);
        }
        return afterConfirming(calling, now, check, catchAll
                ? List.of()
                : typeIds(set).stream().toList(), withoutMarks(confirming));
    }

    // The set accepted by the user (its form, or their words accepting it as it is): confirmed where it has no proposed
    // timeline roles; else nothing confirmed yet, its roles table shown for their own form, the set confirmed with
    // their answer, so nothing is recorded half-asked.
    private Map<String, Object> accepted(final Calling calling,
                                         final Catalogue catalogue,
                                         final CatalogueCheckResult check,
                                         final List<EventType> set,
                                         final String digest,
                                         final Map<String, Object> confirming) {
        if (!rolesProposed(set)) {
            return afterConfirming(calling, catalogue.confirmedByUser(typeIds(set)), check,
                    typeIds(set).stream().toList(), withoutMarks(confirming));
        }
        final Map<String, Object> marks = new LinkedHashMap<>(confirming);
        marks.remove(SHOWN);
        marks.remove(AMENDED);
        marks.put(SET_ACCEPTED, acceptedDigest(set));
        if (calling.context().userQuestions().canShow()) {
            // Stroom AI's chat: the roles table shown and its form asked in this same call.
            return rolesAnswered(calling, catalogue, check, set, digest, marks);
        }
        return rolesPresented(calling, catalogue, check, set, digest, marks, "");
    }

    // The proposed timeline roles of a set the user accepted, asked in their own form, right after their table was
    // shown (else shown again first); the set confirmed with the answer.
    private Map<String, Object> rolesAnswered(final Calling calling,
                                              final Catalogue catalogue,
                                              final CatalogueCheckResult check,
                                              final List<EventType> set,
                                              final String digest,
                                              final Map<String, Object> confirming) {
        final String rolesDigest = Consent.reviewId(rolesBinding(digest, set));
        final Map<String, Object> mark = JsonValues.map(confirming.get(ROLES_SHOWN));
        if (!shownInChat(calling, catalogue, check, confirming, ROLES_SHOWN, rolesDigest, TimelineRoles.table(set))) {
            if (!freshlyShown(mark, rolesDigest, calling)) {
                return rolesPresented(calling, catalogue, check, set, digest, confirming,
                        whyShownAgain(mark, rolesDigest, calling));
            }
            asked(calling, catalogue, confirming, ROLES_SHOWN, rolesDigest);
        }
        final String said = askRoles(calling, ROLES_SUMMARY, rolesBinding(digest, set));
        if (said.isEmpty()) {
            // No default: a form answered empty (a client not keeping to its required field) accepts nothing for them.
            return amendedSet(calling, catalogue, set, digest, confirming, "They didn't answer the timeline roles "
                                                                           + "question: ask them", false);
        }
        final String roles = rolesAnswer(said);
        if (roles == null) {
            // Their own words, typed in the box: their changes to the roles, as "Change them" with how said.
            return amendedSet(calling, catalogue, set, digest, confirming, said, true);
        }
        if (CHANGE_ROLES.equals(roles)) {
            // Their changes to the roles, as amendments: the agent asks them how.
            return amendedSet(calling, catalogue, set, digest, confirming, "Change the proposed timeline roles"
                                                                           + " (they didn't say how: ask them)",
                    true);
        }
        final Catalogue now = TimelineRoles.answered(catalogue, typeIds(set), !LEAVE_ROLES.equals(roles))
                .confirmedByUser(typeIds(set));
        return afterConfirming(calling, now, check, typeIds(set).stream().toList(), withoutMarks(confirming));
    }

    // The roles form, its message as given, bound so: the user's answer, stripped (empty for none).
    private String askRoles(final Calling calling, final String message, final String binding) {
        // The answers as buttons, a box under them for the user's own words (as a drop-down, Stroom AI's chat shows a
        // plain form).
        final Consent.Request request = Consent.Request.confirmation(ToolName.CATALOGUE_EVENT_TYPES.id(), message,
                Map.of())
                .withSuggested(ROLES_ARG, ROLES_QUESTION, ROLES_ANSWERS)
                .boundTo(binding);
        try {
            consent.require(calling.call(), calling.context().formTitled("Event type roles"), request);
        } catch (final Consent.SentInstead e) {
            throw new ToolRefusal(sentInstead(calling.build(), ROLES_SUMMARY, e.sent()));
        }
        return consent.edited(calling.context(), ROLES_ARG, "").strip();
    }

    // The roles form's answer the user gave, one of its answers, or null for their own words saying none.
    private static String rolesAnswer(final String said) {
        return ROLES_ANSWERS.stream()
                .filter(answer -> answer.equalsIgnoreCase(said))
                .findFirst()
                // Their acceptance in their own words (in a client showing no buttons, "As proposed in the table
                // above." would otherwise be taken for role changes and the roles asked again and again), read as the
                // set's form reads one.
                .or(() -> Consent.acceptsAsProposed(said)
                        ? Optional.of(ACCEPT_ROLES)
                        : Optional.empty())
                .orElse(null);
    }

    // The roles table of a set the user accepted, for the chat to show, as it is, marked as shown now: the roles
    // form follows on the next call.
    private Map<String, Object> rolesPresented(final Calling calling,
                                               final Catalogue catalogue,
                                               final CatalogueCheckResult check,
                                               final List<EventType> set,
                                               final String digest,
                                               final Map<String, Object> confirming,
                                               final String why) {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put(STATUS, NEEDS_SHOWING);
        result.put(TABLE, TimelineRoles.table(set));
        result.put("catalogue", compact(catalogue));
        final String confirm = ToolName.CATALOGUE_EVENT_TYPES.id() + " build=" + calling.build() + " confirm=true";
        final String form = confirm + ": a short form asks them to accept the proposed timeline roles, leave them "
                            + "for the timeline to decide, or change them (in their own words, if they like).";
        final String accepted = "The user accepted the " + set.size() + " event type(s); they are confirmed with "
                                + "their answer to the proposed timeline roles. ";
        // Only where nothing can be shown in the chat (Stroom AI's chat shows the table and asks the form at once).
        result.put(HINT, why + accepted + "Show the table to the user in your reply, as it is, whole, then, in the "
                         + "same turn and without waiting for a reply (the form is what asks the user), call " + form
                         + " " + ShownAgain.noFormWaiting(ToolName.CATALOGUE_EVENT_TYPES.id()));
        result.put("next", next(calling.build(), Map.of(CONFIRM_ARG, true), "asks the user in a short form"));
        // Marked as shown as late as can be, as the set's table is.
        final Map<String, Object> marks = new LinkedHashMap<>(confirming);
        final Map<String, Object> mark = new LinkedHashMap<>();
        mark.put(DIGEST, Consent.reviewId(rolesBinding(digest, set)));
        mark.put(AT, clock.getAsLong());
        marks.put(ROLES_SHOWN, mark);
        marks.put(RecordSourceNotesTool.RECORDS, CatalogueTables.recordsOf(check));
        notes.recordCatalogue(calling.context(), calling.build(), calling.source(), catalogue, marks);
        return result;
    }

    // What the roles form's answer is bound to: the accepted set (its digest, every row with its role) and the
    // roles table shown.
    private static String rolesBinding(final String digest, final List<EventType> set) {
        return digest + "\n\n" + TimelineRoles.table(set);
    }

    // What a set's acceptance is bound to while its roles are to answer: every event type of the set, whole, but its
    // timeline role (role, where from, period), so a change of the roles alone keeps it and any other change (an event
    // type's recognition, placements, title, an event type added to or taken from the set) doesn't.
    private static String acceptedDigest(final List<EventType> set) {
        return Consent.reviewId(ToolJson.dumpsSortedKeys(set.stream()
                .map(type -> type.withTimelineRole(null, null, null).toJson())
                .toList()));
    }

    // The set confirmed recorded, and the next one presented; or, every one confirmed, the catalogue done. Event
    // types the user accepted named for one action element but written as another are said settled.
    private Map<String, Object> afterConfirming(final Calling calling,
                                                final Catalogue now,
                                                final CatalogueCheckResult check,
                                                final List<String> confirmedNow,
                                                final Map<String, Object> confirming) {
        // Accepting the form settles one named otherwise: said, with every set confirmed in the call, in its result
        // (confirmedInCall).
        final Map<String, CatalogueSummary.ReviewQuestion> questions = CatalogueSummary.ReviewQuestion.allFromJson(
                confirming.get(REVIEW_QUESTIONS));
        calling.confirmedInCall().add(confirmedNow, confirmedNow.stream()
                .filter(typeId -> check.worthALookOf(typeId).stream().anyMatch(CatalogueCheck::isNamedOtherwise)
                                  || stillQuestioned(now.eventType(typeId), questions.get(typeId)))
                .toList());
        return confirmedAndNext(calling, now, check, confirmedNow, confirming);
    }

    // confirm=true's result with every set confirmed in the call (confirmed_now, in order) and the named-otherwise
    // event types their acceptance settled said; a refusal with them too. In Stroom AI's chat a call puts set after set
    // to the user and is made again with each answer, so this is what it confirmed in all of them (told only of the
    // last set, the agent would raise a settled event type again).
    private Map<String, Object> confirmedInCall(final Calling calling) {
        // A long manual read by section gives its event types through its sections: none is confirmed before they
        // are done, or the documented step would lay out only the few proposed.
        manualSections.sectionsNotDone(calling.build()).ifPresent(why -> {
            throw new ToolRefusal(why);
        });
        final Map<String, Object> result;
        try {
            result = new LinkedHashMap<>(confirmed(calling));
        } catch (final ToolRefusal e) {
            if (calling.confirmedInCall().isEmpty()) {
                throw e;
            }
            throw new ToolRefusal(e.getMessage() + " " + calling.confirmedInCall().said());
        }
        final ConfirmedInCall confirmed = calling.confirmedInCall();
        if (!confirmed.typeIds().isEmpty()) {
            result.put("confirmed_now", confirmed.typeIds());
        }
        if (!confirmed.settled().isEmpty()) {
            result.put(HINT, settledHint(confirmed.settled()) + NullSafe.string(ToolText.str(result.get(HINT))));
        }
        return result;
    }

    // Whether an event type is still written under the action element the review questioned.
    private static boolean stillQuestioned(final EventType type, final CatalogueSummary.ReviewQuestion question) {
        return type != null && question != null && question.written().equals(type.eventDetail());
    }

    // What the agent is told of event types named otherwise that the user accepted as they are.
    private static String settledHint(final List<String> settled) {
        return "The user accepted " + String.join(", ", settled) + " as they are, named for one action element but "
               + "written as another, or questioned by the review: that is their decision; don't raise it again. ";
    }

    // The set confirmed recorded, and the next one presented; or, every one confirmed, the catalogue done.
    private Map<String, Object> confirmedAndNext(final Calling calling,
                                                 final Catalogue now,
                                                 final CatalogueCheckResult check,
                                                 final List<String> confirmedNow,
                                                 final Map<String, Object> confirming) {
        final Set<String> held = DocumentedTypes.held(now, check, calling.notesNow());
        if (catchAllSettles(now, check, held)) {
            final Catalogue settled = caught(now.withCatchAllConfirmedByUser(), check);
            notes.recordCatalogue(calling.context(), calling.build(), calling.source(), settled, confirming);
            if (!held.isEmpty()) {
                return DocumentedTypes.sampledConfirmed(calling.build(), confirmedNow);
            }
            return done(calling, settled, check, confirmedNow, true, confirming);
        }
        final List<EventType> next = nextSet(now, held);
        if (next.isEmpty() && now.catchAll().confirmed()) {
            notes.recordCatalogue(calling.context(), calling.build(), calling.source(), now, confirming);
            if (!held.isEmpty()) {
                return DocumentedTypes.sampledConfirmed(calling.build(), confirmedNow);
            }
            return done(calling, now, check, confirmedNow, false, confirming);
        }
        final List<CatalogueValidation.Problem> unplaced = check.unplacedOf(typeIds(next));
        if (!unplaced.isEmpty()) {
            // The next set leaves an element the schema requires empty: not shown until it is placed.
            notes.recordCatalogue(calling.context(), calling.build(), calling.source(), now, confirming);
            final Map<String, Object> out = new LinkedHashMap<>();
            out.put(STATUS, NEEDS_PLACEMENTS);
            if (!confirmedNow.isEmpty()) {
                out.put("confirmed_now", confirmedNow);
            }
            out.put("unplaced", unplaced.stream().map(CatalogueValidation.Problem::toJson).toList());
            out.put("catalogue", compact(now));
            out.put(HINT, notPlaced(unplaced));
            out.put("next", next(calling.build(), Map.of(PROPOSALS_ARG, "<placements>"), "places them; then "
                                                                                          + "confirm=true"));
            return out;
        }
        final String shown = next.isEmpty()
                ? CatalogueCatchAll.catchAllShown(check, now, untranslatedBy(calling, now))
                : shownSet(calling, now, next, check, confirming);
        if (calling.context().userQuestions().canShow()) {
            // Stroom AI's chat: the next set (or the catch-all) put to the user in this same call, its table then its
            // form, what is confirmed so far recorded first, with what this call confirmed, for its result once the
            // chat has made it again with the next answers.
            final Map<String, Object> marks = new LinkedHashMap<>(confirming);
            calling.confirmedInCall().toJson(calling.call().id()).ifPresent(json -> marks.put(CONFIRMED_IN_CALL,
                    json));
            notes.recordCatalogue(calling.context(), calling.build(), calling.source(), now, marks);
            return putToUser(calling, now, check, next, marks);
        }
        final Map<String, Object> result;
        if (calling.context().userQuestions().canAsk()) {
            result = presented(calling, now, check, next, shown, confirming, "");
        } else {
            notes.recordCatalogue(calling.context(), calling.build(), calling.source(), now, confirming);
            result = review(calling, now, check, next, shown, confirming);
        }
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put(STATUS, result.remove(STATUS));
        if (!confirmedNow.isEmpty()) {
            out.put("confirmed_now", confirmedNow);
        }
        out.putAll(result);
        return out;
    }

    // Every event type confirmed, and the catch-all left to put to the user, with no sampled record uncatalogued: there
    // is nothing to show them, so it stands as proposed with no form (rather than a form asking them to keep 0 records
    // as Unknown).
    private static boolean catchAllSettles(final Catalogue catalogue,
                                           final CatalogueCheckResult check,
                                           final Set<String> held) {
        return nextSet(catalogue, held).isEmpty()
               && !catalogue.catchAll().confirmed()
               && check.uncatalogued().records() == 0;
    }

    // Every event type and the catch-all confirmed: the catalogue done, the plan's next step. The confirmation's
    // marks are those the notes hold with it.
    private Map<String, Object> done(final Calling calling,
                                     final Catalogue given,
                                     final CatalogueCheckResult givenCheck,
                                     final List<String> confirmedNow,
                                     final boolean catchAllSettled,
                                     final Map<String, Object> confirming) {
        final Optional<Map<String, Object>> keepsNone = keepsNoEventType(calling, given, givenCheck, confirmedNow,
                confirming);
        if (keepsNone.isPresent()) {
            return keepsNone.get();
        }
        // The suggested placements left doubted, put to the user once every set is confirmed: those applied are in
        // the catalogue that goes on.
        final Doubting doubting = doubted(calling, given, givenCheck, confirmedNow, confirming);
        if (doubting.stop() != null) {
            return doubting.stop();
        }
        final Catalogue catalogue = doubting.catalogue();
        final CatalogueCheckResult check = doubting.check();
        final Map<String, Object> result = new LinkedHashMap<>();
        if (!confirmedNow.isEmpty()) {
            result.put("confirmed_now", confirmedNow);
        }
        if (!doubting.said().isEmpty()) {
            result.put(DoubtedPlacements.ARG, doubting.said());
        }
        result.put("catalogue", compact(catalogue));
        result.put("check", check.toJson());
        result.put(HINT, (catchAllSettled
                ? "No sampled record is uncatalogued, so the catch-all stands as proposed (records no event type "
                  + "recognises, should any come, kept as "
                  + CatalogueCatchAll.translatedAs(catalogue.catchAll().translation())
                  + "), with no form: don't ask the user about it. "
                : "")
                         + (readBackStart(calling)
                ? "Every event type and the catch-all are confirmed: the catalogue is in the build's source notes. "
                  + "The copy's mapping, read back from the existing pipeline, translates it already: nothing is "
                  + "drafted; change the mapping only as the user asks (build_translation_xslt changes=). The "
                  + "uncatalogued records stay as the existing pipeline leaves them: add no catch-all rule unless "
                  + "the user asks for one."
                : "Every event type and the catch-all are confirmed: the catalogue is in the build's source "
                  + "notes, which draft_translation_mapping (build=) follows, a rule a way of recognising "
                  + "each event type."));
        if (inputDigests != null) {
            // Confirmed over the survey as it is now: a survey that finds new kinds of event later reopens it.
            inputDigests.get().record(calling.build(), InputDigests.CATALOGUE, null, List.of(InputDigests.SURVEY));
        }
        // A pipeline described in place: the confirmed catalogue written back beside it.
        final Optional<Map<String, Object>> inPlace = inPlaceProvider == null
                ? Optional.empty()
                : inPlaceProvider.get().confirmed(calling.context(), calling.build());
        inPlace.ifPresent(written -> {
            result.put(InPlaceInduction.IN_PLACE, written);
            result.put(HINT, "Every event type and the catch-all are confirmed. The pipeline was described in place: "
                             + "the catalogue is written back to the source notes beside it, where its translation "
                             + "XSLT links to it (in_place says what was written, and who can write what wasn't). No "
                             + "new version: the build is done.");
        });
        final Map<String, Object> withNext = plan.withNext(calling.context(), calling.build(), result);
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put(STATUS, CONFIRMED);
        out.putAll(withNext);
        return out;
    }

    // The suggested placements the vetting doubted that are still open, put to the user in one form once every set
    // and the catch-all are confirmed, before the translation: applied (the form's default), left as Data, or the
    // user's corrections returned to the agent. Their table is shown first, as other forms' details are. Without
    // forms, the agent asks in the chat and passes the answer back with the table's review id.
    private Doubting doubted(final Calling calling,
                             final Catalogue catalogue,
                             final CatalogueCheckResult check,
                             final List<String> confirmedNow,
                             final Map<String, Object> confirming) {
        final List<DoubtedPlacements.Doubted> open = DoubtedPlacements.open(confirming, catalogue);
        if (open.isEmpty()) {
            return new Doubting(null, catalogue, check, Map.of());
        }
        final String table = DoubtedPlacements.table(open);
        final String digest = Consent.reviewId(table);
        final Map<String, Object> corrected = JsonValues.mapOrEmpty(confirming.get(DOUBTED_CORRECTIONS));
        if (digest.equals(corrected.get(DIGEST))) {
            // Called again with nothing sent since the user gave corrections: what they wrote stands.
            return new Doubting(corrections(calling, catalogue, open, corrected.get(WROTE) instanceof final String wrote
                            ? wrote
                            : null,
                    confirmedNow, "Called again with nothing sent, so what the user wrote stands. "), catalogue,
                    check, Map.of());
        }
        final ToolCallContext context = calling.context();
        final String answer;
        if (context.userQuestions().canAsk()) {
            final ShownAgain.Asking asking = ShownAgain.asking(calling.call(), context, consent, buildRecords.get(),
                    calling.build(), DOUBTED_SHOWN, table, calling.startedMs(), "a short form asks the user whether "
                                                                               + "to apply the suggested placements "
                                                                               + "in the table.",
                    DoubtedPlacements.message(open.size()));
            if (asking.showsFirst()) {
                return new Doubting(withConfirmedNow(asking.showing(), confirmedNow), catalogue, check, Map.of());
            }
            final Consent.Request request = Consent.Request.confirmation(ToolName.CATALOGUE_EVENT_TYPES.id(),
                            asking.message(), Map.of())
                    .withSuggested(DoubtedPlacements.ARG, DoubtedPlacements.QUESTION,
                            DoubtedPlacements.answers(open.size()), DoubtedPlacements.CORRECTIONS_BOX)
                    .boundTo(table);
            try {
                consent.require(calling.call(), context.formTitled("Suggested placements"), request);
            } catch (final Consent.SentInstead e) {
                throw new ToolRefusal(sentInstead(calling.build(), asking.message(), e.sent()));
            }
            // Left empty, the answer is the default: apply them all.
            answer = consent.edited(context, DoubtedPlacements.ARG, DoubtedPlacements.applyAll(open.size())).strip();
        } else if (context.session() != null && context.session().isChat()) {
            // The user is away from the chat: never answered for them.
            throw new ToolRefusal(FormsRequired.cannotAsk(context.session(), ToolName.CATALOGUE_EVENT_TYPES.id(),
                    "the suggested placements put to the user"));
        } else {
            final Object reviewed = argsMap(calling.call()).get(REVIEWED_ARG);
            final String chosen = ToolText.str(argsMap(calling.call()).get(DoubtedPlacements.ARG));
            if (!Consent.wasReviewed(reviewed, table)
                || !DoubtedPlacements.APPLY.equals(chosen) && !DoubtedPlacements.LEAVE.equals(chosen)) {
                return new Doubting(doubtedReview(calling, catalogue, table, open.size(), confirmedNow, reviewed),
                        catalogue, check, Map.of());
            }
            answer = DoubtedPlacements.APPLY.equals(chosen)
                    ? DoubtedPlacements.applyAll(open.size())
                    : DoubtedPlacements.LEAVE_AS_DATA;
        }
        final Map<String, Object> marks = new LinkedHashMap<>(confirming);
        marks.remove(DOUBTED_CORRECTIONS);
        if (DoubtedPlacements.LEAVE_AS_DATA.equalsIgnoreCase(answer)) {
            final Map<String, Object> left = DoubtedPlacements.leftAsData(marks,
                    open.stream().map(DoubtedPlacements.Doubted::key).toList());
            notes.recordCatalogue(context, calling.build(), calling.source(), catalogue, left);
            return new Doubting(null, catalogue, check, Map.of("left_as_data", open.stream()
                    .map(CatalogueEventTypesTool::doubtedSaid)
                    .toList()));
        }
        if (answer.equalsIgnoreCase(DoubtedPlacements.applyAll(open.size()))
            || answer.toLowerCase(Locale.ROOT).startsWith("apply all") || Consent.acceptsAsIs(answer)) {
            return appliedDoubted(calling, catalogue, check, open, marks);
        }
        // Their corrections, as typed in the box "Give corrections" shows, for the agent to act on; "Give corrections"
        // with nothing typed (a client not requiring the box), or nothing, says none.
        final String wrote = answer.isEmpty() || answer.equalsIgnoreCase(DoubtedPlacements.CORRECTIONS)
                ? null
                : answer;
        final Map<String, Object> mark = new LinkedHashMap<>();
        mark.put(DIGEST, digest);
        mark.put(WROTE, wrote);
        marks.put(DOUBTED_CORRECTIONS, mark);
        notes.recordCatalogue(context, calling.build(), calling.source(), catalogue, marks);
        return new Doubting(corrections(calling, catalogue, open, wrote, confirmedNow, ""), catalogue, check,
                Map.of());
    }

    // The open doubted placements applied, one at a time, each through the check as a proposal is: one the check
    // refuses, or that would leave events of its type invalid, is not applied, kept with why (said to the agent and
    // in the documentation). The event types they change stay confirmed: the user applied them.
    private Doubting appliedDoubted(final Calling calling,
                                    final Catalogue catalogue,
                                    final CatalogueCheckResult check,
                                    final List<DoubtedPlacements.Doubted> open,
                                    final Map<String, Object> marks) {
        final CatalogueReading.Records read = read(calling);
        final Set<String> before = new LinkedHashSet<>();
        check.problems().forEach(problem -> before.add(said(problem)));
        final List<Map<?, ?>> accepted = new ArrayList<>();
        final List<String> applied = new ArrayList<>();
        final List<String> appliedSaid = new ArrayList<>();
        final Map<String, String> refused = new LinkedHashMap<>();
        final List<String> refusedSaid = new ArrayList<>();
        Attempt last = null;
        CatalogueCheckResult lastCheck = check;
        for (final DoubtedPlacements.Doubted one : open) {
            final List<Map<?, ?>> trial = new ArrayList<>(accepted);
            trial.add(one.change());
            final Attempt tryIt = attempt(calling, catalogue, trial, read, before, Set.of());
            String why = refusedWhy(tryIt, trial.size() - 1, one.change());
            if (why == null) {
                why = leavesInvalid(lastCheck, tryIt.check(), one);
            }
            if (why == null) {
                accepted.add(one.change());
                last = tryIt;
                lastCheck = tryIt.check();
                applied.add(one.key());
                appliedSaid.add(doubtedSaid(one));
            } else {
                refused.put(one.key(), why);
                refusedSaid.add(doubtedSaid(one) + " (" + why + ")");
            }
        }
        Catalogue now = catalogue;
        CatalogueCheckResult nowCheck = check;
        if (last != null) {
            final Set<String> changed = new LinkedHashSet<>();
            open.stream()
                    .filter(one -> applied.contains(one.key()))
                    .map(DoubtedPlacements.Doubted::typeId)
                    .filter(typeId -> catalogue.eventType(typeId) != null && catalogue.eventType(typeId).confirmed())
                    .forEach(changed::add);
            now = last.applied().catalogue().withCatchAll(catalogue.catchAll()).confirmedByUser(changed);
            nowCheck = last.check();
        }
        notes.recordCatalogue(calling.context(), calling.build(), calling.source(), now,
                withRecords(DoubtedPlacements.applied(marks, applied, refused), nowCheck));
        final Map<String, Object> said = new LinkedHashMap<>();
        if (!appliedSaid.isEmpty()) {
            said.put("applied", appliedSaid);
        }
        if (!refusedSaid.isEmpty()) {
            said.put("not_applied", refusedSaid);
        }
        return new Doubting(null, now, nowCheck, said);
    }

    // Why a doubted placement, applied, would leave events of its type invalid (it leaves an element the schema
    // requires empty, or alone fills one in only some records); null where it wouldn't.
    private static String leavesInvalid(final CatalogueCheckResult was,
                                        final CatalogueCheckResult now,
                                        final DoubtedPlacements.Doubted one) {
        final Set<String> ofType = Set.of(one.typeId());
        final int unplacedWas = was.unplacedOf(ofType).size();
        final int unplacedNow = now.unplacedOf(ofType).size();
        if (unplacedNow > unplacedWas) {
            return "it would leave an element the schema requires empty";
        }
        if (unplacedNow < unplacedWas && !alwaysFilled(now, one.typeId(), one.placement())) {
            return "it alone fills an element the schema requires, in only some records: the rest would fail the "
                   + "schema";
        }
        return null;
    }

    // A doubted placement as said to the agent: `<TypeId>: <field> -> <element>`.
    private static String doubtedSaid(final DoubtedPlacements.Doubted one) {
        return one.typeId() + ": " + one.field() + " -> " + one.element();
    }

    // The user's corrections to the doubted placements, for the agent to act on.
    private static Map<String, Object> corrections(final Calling calling,
                                                   final Catalogue catalogue,
                                                   final List<DoubtedPlacements.Doubted> open,
                                                   final String wrote,
                                                   final List<String> confirmedNow,
                                                   final String why) {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put(STATUS, NEEDS_CORRECTIONS);
        if (!confirmedNow.isEmpty()) {
            result.put("confirmed_now", confirmedNow);
        }
        result.put(DoubtedPlacements.ARG, open.stream().map(one -> {
            final Map<String, Object> said = new LinkedHashMap<>();
            said.put("placement", doubtedSaid(one));
            said.put("why_doubted", one.why());
            said.put("change", one.change());
            return said;
        }).toList());
        if (wrote != null) {
            result.put("user_wrote", wrote);
        }
        result.put("catalogue", compact(catalogue));
        result.put(HINT, why + (wrote == null
                ? "The user chose to give corrections to the suggested placements but didn't say which: ask them in "
                  + "the chat, in one short question (which to change, and how), not a form going through each "
                  + "placement. "
                : "The user's corrections to the suggested placements are in user_wrote. ")
                         + "Act on what they wrote, without putting the placements to them again in a form: send "
                         + "each placement they keep as its change (proposals op: change, placements, as given), and "
                         + "keep each they don't as Data with why (kept_as_data); the event types you change are put "
                         + "to them again, and any suggested placement still open is asked about again.");
        result.put("next", next(calling.build(), Map.of(PROPOSALS_ARG, "<their corrections>"), "checks them; then "
                                                                                             + "confirm=true"));
        return result;
    }

    // The doubted placements' table for a client without forms: the user agrees in the chat, the call passing back
    // the table's review id with their answer.
    private static Map<String, Object> doubtedReview(final Calling calling,
                                                     final Catalogue catalogue,
                                                     final String table,
                                                     final int count,
                                                     final List<String> confirmedNow,
                                                     final Object reviewed) {
        final String reviewId = Consent.reviewId(table);
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put(STATUS, NEEDS_REVIEW);
        if (!confirmedNow.isEmpty()) {
            result.put("confirmed_now", confirmedNow);
        }
        result.put(TABLE, table);
        result.put("review_id", reviewId);
        result.put("catalogue", compact(catalogue));
        result.put(HINT, (shownByChat(calling)
                ? "The chat shows the user this table itself, as it is: don't repeat, restyle or describe it. Ask "
                  + "them whether to "
                : "Show the user this table in your reply, as it is, whole, and ask them whether to ")
                         + "apply all " + count + " (recommended), give corrections, or leave them as Data. Then "
                         + "call " + ToolName.CATALOGUE_EVENT_TYPES.id() + " build=" + calling.build()
                         + " confirm=true reviewed='" + reviewId + "' " + DoubtedPlacements.ARG + "="
                         + DoubtedPlacements.APPLY + " (or " + DoubtedPlacements.LEAVE + "). Their corrections go "
                         + "back as proposals (op: change placements, or kept_as_data) instead."
                         + Consent.reviewNote(reviewed));
        result.put("next", next(calling.build(), Map.of(CONFIRM_ARG, true, REVIEWED_ARG, "<the review_id, once "
                                                                                          + "the user answers>",
                DoubtedPlacements.ARG, DoubtedPlacements.APPLY), "applies them, or leaves them as Data"));
        return result;
    }

    // A result with what the call confirmed before it stopped.
    private static Map<String, Object> withConfirmedNow(final Map<String, Object> result,
                                                        final List<String> confirmedNow) {
        if (confirmedNow.isEmpty()) {
            return result;
        }
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put(STATUS, result.get(STATUS));
        out.put("confirmed_now", confirmedNow);
        out.putAll(result);
        return out;
    }

    // A catalogue whose every entry is a drop rule keeps no event type: every record dropped, nothing translated. It
    // isn't sent on to the translation unless the user confirms in a form that this is intended (otherwise a lone drop
    // rule recorded could send the agent on to the translation with no event type kept), their answer kept in the build
    // record and in the notes' confirmation for this catalogue, so a changed one asks again, and a new version's build
    // that copied it unchanged doesn't. Empty where the catalogue keeps an event type, or the user confirmed dropping
    // every record.
    private Optional<Map<String, Object>> keepsNoEventType(final Calling calling,
                                                           final Catalogue catalogue,
                                                           final CatalogueCheckResult check,
                                                           final List<String> confirmedNow,
                                                           final Map<String, Object> confirming) {
        if (!keepsNoEventType(catalogue)) {
            return Optional.empty();
        }
        final String digest = droppedDigest(catalogue);
        if (digest.equals(confirming.get(GO_ON))
            || buildRecords.get().allDropped(calling.build()).filter(digest::equals).isPresent()) {
            return Optional.empty();
        }
        final List<String> drops = catalogue.eventTypes().stream().map(EventType::typeId).toList();
        final int uncatalogued = check.uncatalogued().records();
        final String translatedAs = CatalogueCatchAll.translatedAs(catalogue.catchAll().translation());
        // An empty catalogue: every record to the catch-all, asked the same way.
        final boolean empty = drops.isEmpty();
        final String question = empty
                ? NONE_CATALOGUED_QUESTION
                : ALL_DROPPED_QUESTION;
        final String goOn = empty
                ? ALL_TO_CATCH_ALL
                : DROP_ALL;
        final String message = empty
                ? "No event types are catalogued: every record would be translated as " + translatedAs + ". Go on?"
                : "The catalogue keeps no event type: only the drop rule" + (drops.size() == 1
                        ? " "
                        : "s ") + String.join(", ", drops) + (uncatalogued == 0
                        ? ", so every record is dropped and the translation writes no events. "
                        : ", so every record is dropped but the " + uncatalogued + " of the sample no drop rule "
                          + "takes, written as " + translatedAs + ". ") + question;
        final ToolCallContext context = calling.context();
        final Optional<String> chosen;
        if (context.userQuestions().canAsk()) {
            // The drop rules listed in the chat before the form, its message short (form wording short, supporting
            // detail in the chat before the form).
            final ShownAgain.Asking asking = ShownAgain.asking(calling.call(), context, consent, buildRecords.get(),
                    calling.build(), DROPS_SHOWN, empty
                            ? ""
                            : dropsDetail(drops), calling.startedMs(), "a short form asks the user whether to drop "
                                                                     + "every record.",
                    empty
                            ? message
                            : droppedShortQuestion(drops.size(), uncatalogued, translatedAs));
            if (asking.showsFirst()) {
                return Optional.of(asking.showing());
            }
            chosen = consent.choose(calling.call(), context.formTitled("Event types to keep"),
                    ToolName.CATALOGUE_EVENT_TYPES.id(), asking.message(),
                    List.of(KEEP_SOME, goOn), question);
        } else if (context.session() != null && context.session().isChat()) {
            // The user is away from the chat: never answered for them.
            throw new ToolRefusal(FormsRequired.cannotAsk(context.session(), ToolName.CATALOGUE_EVENT_TYPES.id(), empty
                    ? "translating every record as the catch-all says"
                    : "dropping every record"));
        } else {
            chosen = Consent.wasReviewed(argsMap(calling.call()).get(REVIEWED_ARG), message)
                    ? Optional.of(goOn)
                    : Optional.empty();
        }
        if (chosen.isPresent() && goOn.equals(chosen.get())) {
            buildRecords.get().rememberAllDropped(calling.build(), digest);
            final Map<String, Object> agreed = new LinkedHashMap<>(confirming);
            agreed.put(GO_ON, digest);
            notes.recordCatalogue(context, calling.build(), calling.source(), catalogue, agreed);
            return Optional.empty();
        }
        final Map<String, Object> result = new LinkedHashMap<>();
        if (!confirmedNow.isEmpty()) {
            result.put("confirmed_now", confirmedNow);
        }
        result.put("catalogue", compact(catalogue));
        if (chosen.isEmpty()) {
            // A client without forms: the user agrees in the chat, the call passing back the review id.
            final String reviewId = Consent.reviewId(message);
            result.put(STATUS, NEEDS_REVIEW);
            result.put("review_id", reviewId);
            result.put(HINT, message + " Ask the user in the chat. If they want to go on so, call "
                    + ToolName.CATALOGUE_EVENT_TYPES.id()
                             + " build=" + calling.build() + " confirm=true reviewed='" + reviewId + "'; otherwise "
                             + "propose the event types to keep (proposals=[{op: add, ...}]), changing or removing "
                             + "the drop rules that take their records. Nothing goes on to the translation until "
                             + "then.");
            result.put("next", next(calling.build(), Map.of(CONFIRM_ARG, true, REVIEWED_ARG, "<the review_id, once "
                                                                                              + "the user agrees>"),
                    "goes on with every record dropped"));
            return Optional.of(result);
        }
        result.put(STATUS, NEEDS_EVENT_TYPES);
        result.put(HINT, "The user wants records kept: the catalogue keeps no event type (none, or only drop rules), "
                         + "so nothing goes on to the translation. Propose the event types to keep (proposals=[{op: "
                         + "add, ...}]), changing or removing the drop rules that take their records; then "
                         + "confirm=true puts them to the user.");
        result.put("next", next(calling.build(), Map.of(PROPOSALS_ARG, "<the event types to keep>"),
                "checks them; then confirm=true puts them to the user"));
        return Optional.of(result);
    }

    /// @param catalogue A catalogue.
    /// @return True when it keeps no event type: it has none, or every entry is a drop rule (an empty one sends every
    /// record to the catch-all; both asked before the translation).
    static boolean keepsNoEventType(final Catalogue catalogue) {
        return catalogue != null && catalogue.eventTypes().stream().allMatch(EventType::drop);
    }

    /// @param notes A build's source notes (its source type group's view).
    /// @return The digest ([#droppedDigest]) of the catalogue keeping no event type that the user agreed to go on
    /// with, carried with the notes; null when none was.
    static String goOnAgreed(final Map<String, Object> notes) {
        return confirming(NullSafe.map(notes)).get(GO_ON) instanceof final String digest
                ? digest
                : null;
    }

    /// The identity of a catalogue's event types and drop rules, which the user's confirmation that a catalogue of
    /// drop rules alone is to drop every record is kept for ([BuildRecords#rememberAllDropped]).
    ///
    /// @param catalogue The catalogue.
    /// @return Its digest.
    static String droppedDigest(final Catalogue catalogue) {
        final Map<String, Object> kept = new LinkedHashMap<>();
        kept.put(SourceNotes.EVENT_TYPES, catalogue.eventTypes().stream().map(EventType::toJson).toList());
        kept.put(SourceNotes.CATCH_ALL, CatalogueCatchAll.translatedAs(catalogue.catchAll().translation()));
        return Consent.reviewId(ToolJson.dumpsSortedKeys(kept));
    }

    // The form putting the set (or, none left, the catch-all) to the user, bound to its table as shown: asked by
    // putToUser, its details joined to the table where a call over /mcp stops to show it (one stop).
    private Consent.Request formRequest(final Calling calling,
                                        final Catalogue catalogue,
                                        final CatalogueCheckResult check,
                                        final List<EventType> set,
                                        final String shown,
                                        final Map<String, Object> confirming) {
        if (set.isEmpty()) {
            return CatalogueCatchAll.catchAllRequest(check, catalogue, catchAllForms.catchAllReason(calling),
                    untranslatedBy(calling, catalogue)).boundTo(shown);
        }
        final boolean one = set.size() == 1;
        final String accept = (one
                ? "Accept the "
                : "Accept all ") + CatalogueSummary.counted(set);
        final Map<String, Object> details = new LinkedHashMap<>();
        // Plainly the set in the chat, its confidence aside ("the 5 medium-confidence ones summarised in the chat" is
        // unclear).
        details.put("event types", one
                ? "the " + (set.getFirst().drop()
                ? "drop rule"
                : "event type") + " in the chat, as it is"
                : "the " + CatalogueSummary.counted(set) + " in the chat, as they are");
        final DocRef notesDoc = notes.notesDoc(calling.build());
        details.put("every row", notesDoc.getName());
        // The acceptance alone (a question beside it makes Stroom AI's chat show a plain form, the acceptance a bare
        // text box); proposed timeline roles are asked in their own form once the set is accepted.
        final Consent.Request request = Consent.Request.confirmation(ToolName.CATALOGUE_EVENT_TYPES.id(),
                formText(accept, one), details)
                // The acceptance a button, the user's amendments or question typed under it (a prefilled box isn't a
                // way to accept). The field's title short, as the form's message, shown above it, asks the question.
                .withSuggested(AMENDMENTS, "Your answer", accept)
                // Its example names an event type of the set shown, never one of no table.
                .withPlaceholder(AMENDMENTS, FormPlaceholders.of("Leave out " + set.getFirst().typeId(),
                        AMENDMENTS_PURPOSE))
                .boundTo(binding(shown, set, check, catalogue, confirming))
                // Only pointers to the table, whose first line links the source notes: left out under it.
                .withShownByTable("event types", "every row");
        // The form links the source notes, where every row is, once the doc is there.
        return notesDoc.getUuid() == null
                ? request
                : request.withDocuments(notesDoc);
    }

    // The set's table for the chat to show, as it is, marked as shown now: the form follows on the next call.
    private Map<String, Object> presented(final Calling calling,
                                          final Catalogue catalogue,
                                          final CatalogueCheckResult check,
                                          final List<EventType> set,
                                          final String shown,
                                          final Map<String, Object> confirming,
                                          final String why) {
        final Map<String, Object> result = new LinkedHashMap<>();
        // Shown to the user as it is (otherwise a set's table saved to the workspace may be retyped by the agent,
        // shortened and restyled): in Stroom AI's chat, by the chat itself; elsewhere, by the agent.
        result.put(STATUS, NEEDS_SHOWING);
        // The form's details shown with the table: the call made again asks the form at once (one stop).
        result.put(TABLE, consent.withDetails(calling.call(), calling.context(), shown,
                formRequest(calling, catalogue, check, set, shown, confirming)));
        result.put("catalogue", compact(catalogue));
        final String what = set.isEmpty()
                ? "the catch-all for the uncatalogued records (the " + check.uncatalogued().records() + " records "
                  + "no event type recognises, kept as "
                  + CatalogueCatchAll.translatedAs(catalogue.catchAll().translation()) + ")"
                : "the " + set.size() + " " + confidenceOf(set) + "-confidence event type(s)" + (HIGH.equals(
                        confidenceOf(set))
                        ? " (this summary; every row in the source notes)"
                        : "");
        final String confirm = ToolName.CATALOGUE_EVENT_TYPES.id() + " build=" + calling.build() + " confirm=true";
        final String roles = rolesProposed(set)
                ? " Once they accept, the proposed timeline roles are shown and asked."
                : "";
        final String form = confirm + ": a short form asks them to accept " + what + " or type their amendments. "
                            + "They may ask about any of them instead (in the form or the chat): answer a question "
                            + "in the chat (" + EXPLAIN_ARG + "=<TypeIds or action elements> gives each one's "
                            + "meaning, recognition and example records), then confirm=true puts the set to them "
                            + "again; propose only a change they ask for; only the form accepts." + roles;
        // Only where nothing can be shown in the chat: Stroom AI's chat shows the table and asks the form at once.
        result.put(HINT, why + "Show the table to the user in your reply, as it is, whole (Markdown: don't shorten, "
                         + "restyle or summarise it), then, in the same turn and without waiting for a reply (the "
                         + "form is what asks the user), call " + form + " "
                         + ShownAgain.noFormWaiting(ToolName.CATALOGUE_EVENT_TYPES.id()));
        result.put("next", next(calling.build(), Map.of(CONFIRM_ARG, true), "asks the user in a short form"));
        // Marked as shown as late as can be, right before the result goes back: the form follows if the next call
        // starts within SHOWN_FRESH_MS of it.
        final Map<String, Object> marks = new LinkedHashMap<>(confirming);
        // Put to them again: an acceptance of the set as it was no longer stands.
        marks.remove(SET_ACCEPTED);
        final Map<String, Object> mark = new LinkedHashMap<>();
        mark.put(DIGEST, Consent.reviewId(binding(shown, set, check, catalogue, confirming)));
        mark.put(AT, clock.getAsLong());
        marks.put(SHOWN, mark);
        marks.put(RecordSourceNotesTool.RECORDS, CatalogueTables.recordsOf(check));
        notes.recordCatalogue(calling.context(), calling.build(), calling.source(), catalogue, marks);
        return result;
    }

    // A client that can't show forms: the set shown in the chat by the agent, and confirmed by the call that passes
    // back its review id once the user has agreed.
    private Map<String, Object> withoutForms(final Calling calling,
                                             final Catalogue catalogue,
                                             final CatalogueCheckResult check,
                                             final List<EventType> set,
                                             final String shown,
                                             final Map<String, Object> confirming) {
        if (calling.context().session() != null && calling.context().session().isChat()) {
            // The user is away from the chat: never confirmed for them.
            throw new ToolRefusal(FormsRequired.cannotAsk(calling.context().session(),
                    ToolName.CATALOGUE_EVENT_TYPES.id(), "the event types put "
                                                                                             + "to the user"));
        }
        final Object reviewed = argsMap(calling.call()).get(REVIEWED_ARG);
        final String bound = binding(withRoles(shown, set), set, check, catalogue, confirming);
        if (!Consent.wasReviewed(reviewed, bound)) {
            final Map<String, Object> result = review(calling, catalogue, check, set, shown, confirming);
            result.put(HINT, result.get(HINT) + Consent.reviewNote(reviewed));
            return result;
        }
        // The user's answer to the proposed timeline roles, said in the chat.
        final boolean rolesAsked = rolesProposed(set);
        final String roles = ToolText.str(argsMap(calling.call()).get(ROLES_ARG));
        if (rolesAsked && !ROLES_ACCEPT.equals(roles) && !ROLES_LEAVE.equals(roles)) {
            throw new ToolRefusal("Nothing was confirmed: the table's timeline roles need the user's answer. Call "
                                  + ToolName.CATALOGUE_EVENT_TYPES.id() + " build=" + calling.build()
                                  + " confirm=true reviewed='"
                                  + Consent.reviewId(bound) + "' " + ROLES_ARG
                                  + "="
                                  + ROLES_ACCEPT + " (they accept the proposed roles) or " + ROLES_LEAVE + " (left "
                                  + "for the timeline to decide). If they want them changed, propose their roles "
                                  + "(op: change) instead: the set is shown again.");
        }
        final Catalogue now = set.isEmpty()
                ? caught(catalogue.withCatchAllConfirmedByUser(catchAllForms.catchAllReason(calling)), check)
                : (rolesAsked
                        ? TimelineRoles.answered(catalogue, typeIds(set), ROLES_ACCEPT.equals(roles))
                        : catalogue).confirmedByUser(typeIds(set));
        return afterConfirming(calling, now, check, set.isEmpty()
                ? List.of()
                : typeIds(set).stream().toList(), withoutMarks(confirming));
    }

    private Map<String, Object> review(final Calling calling,
                                       final Catalogue catalogue,
                                       final CatalogueCheckResult check,
                                       final List<EventType> set,
                                       final String shown,
                                       final Map<String, Object> confirming) {
        // Shown with its roles table: without forms, the set and its roles are answered together.
        final String reviewed = withRoles(shown, set);
        final String reviewId = Consent.reviewId(binding(reviewed, set, check, catalogue, confirming));
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put(STATUS, NEEDS_REVIEW);
        result.put(TABLE, reviewed);
        result.put("review_id", reviewId);
        result.put("catalogue", compact(catalogue));
        // Stroom AI's chat shows a review's table itself, as it does a table to show.
        result.put(HINT, (shownByChat(calling)
                ? "The chat shows the user this table itself, as it is: don't repeat, restyle or describe it. Ask "
                  + "them to accept "
                : "Show the user this table in your reply, as it is, whole, and ask them to accept ")
                         + (set.isEmpty()
                ? "the catch-all (the uncatalogued records kept as Unknown)"
                : "all " + set.size() + " event type(s)") + " or say what to change; they may ask about any "
                         + "of them (answer from " + EXPLAIN_ARG + "=<TypeIds or action elements>, then show the "
                         + "table again). Once they accept, call "
                         + ToolName.CATALOGUE_EVENT_TYPES.id() + " build=" + calling.build()
                         + " confirm=true reviewed='" + reviewId
                         + "' (this table's review_id). Amendments they give go back as proposals (op: change), and "
                         + "the set is shown again." + (!rolesProposed(set)
                ? ""
                : " Ask too whether they accept the proposed timeline roles, leave them for the timeline to decide, "
                  + "or change them, and pass " + ROLES_ARG + "=" + ROLES_ACCEPT + " or " + ROLES_LEAVE
                  + " with reviewed; changes go back as proposals."));
        result.put("next", next(calling.build(), Map.of(CONFIRM_ARG, true, REVIEWED_ARG, "<the review_id, once "
                                                                                          + "the user agrees>"),
                "confirms the set the user agreed to"));
        return result;
    }

    // The user's amendments, for the agent to propose: nothing confirmed of the set, which is put to them again once
    // the amendments are proposed; or, for a set they accepted, only its roles, where the amendments change only those.
    private Map<String, Object> amendedSet(final Calling calling,
                                           final Catalogue catalogue,
                                           final List<EventType> set,
                                           final String digest,
                                           final Map<String, Object> confirming,
                                           final String amendments,
                                           final boolean rolesChange) {
        // The set put to them again once the amendments are proposed (shown again then), what changed so far kept.
        final Map<String, Object> marks = new LinkedHashMap<>(confirming);
        marks.remove(SHOWN);
        marks.remove(ROLES_SHOWN);
        final Map<String, Object> amended = new LinkedHashMap<>();
        amended.put(DIGEST, amendedAgainst(digest, set));
        amended.put(AMENDMENTS, amendments);
        // Where the chat stood when they wrote it, kept while it is said again: answered=true waits for a reply
        // to them after it.
        final Map<String, Object> was = JsonValues.map(confirming.get(AMENDED));
        if (was != null && amended.get(DIGEST).equals(was.get(DIGEST)) && was.get(ShownAgain.CHAT) != null
            && was.get(ShownAgain.PLACE) != null) {
            amended.put(ShownAgain.CHAT, was.get(ShownAgain.CHAT));
            amended.put(ShownAgain.PLACE, was.get(ShownAgain.PLACE));
        } else {
            amended.putAll(ShownAgain.placeOf(calling.context()));
        }
        if (rolesChange) {
            // They chose to change the timeline roles: a role the schema settles may be proposed as theirs
            // (role_said_by_user), until the set is answered otherwise.
            amended.put(ROLES_CHANGE, true);
        }
        marks.put(AMENDED, amended);
        notes.recordCatalogue(calling.context(), calling.build(), calling.source(), catalogue, marks);
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put(STATUS, NEEDS_CONFIRMATION);
        result.put(AMENDMENTS, amendments);
        result.put("amended", typeIds(set).stream().toList());
        result.put("catalogue", compact(catalogue));
        if (confirming.get(SET_ACCEPTED) != null) {
            // Their answer to the roles form of a set they accepted.
            result.put(HINT, rolesAmendedHint(set, amendments));
        } else {
            result.put(HINT, "The user wrote in the form of the " + confidenceOf(set) + "-confidence event types: \""
                             + amendments + "\". Not confirmed yet: " + String.join(", ", typeIds(set))
                             + ". Read it: changes they ask for "
                             + "you send as proposals (op: change; add or remove where they split or reject one; "
                             + "drop: true only where they said to drop one), in one call, then "
                             + ToolName.CATALOGUE_EVENT_TYPES.id()
                             + " confirm=true: the set is put to them again. A question about any of them (examples, "
                             + "what one means, how it is recognised, why they are grouped so) you answer in the chat "
                             + "(" + EXPLAIN_ARG + "=<TypeIds or action elements>), then confirm=true " + ANSWERED_ARG
                             + "=true puts the set to them again as it is; so does an answer that accepts them as "
                             + "they are, though worded so it wasn't taken for an acceptance (say, 'do not leave "
                             + "any out'), once you have replied to it in the chat. Ask them in the chat if you "
                             + "can't tell which." + (TimelineRoles.unsettled(set).isEmpty()
                    ? ""
                    : " Timeline roles they give you propose as " + EventType.TIMELINE_ROLE + " (op: change): "
                      + TimelineRoles.roleNames()));
        }
        result.put("next", next(calling.build(), Map.of(PROPOSALS_ARG, "<the user's amendments>"),
                confirming.get(SET_ACCEPTED) != null
                        ? "checks them; then confirm=true asks the user again"
                        : "checks them; then confirm=true puts the set to the user again"));
        return result;
    }

    // The agent's hint for the user's answer to the roles form of a set they accepted: the acceptance stands while only
    // timeline roles change.
    private static String rolesAmendedHint(final List<EventType> set, final String amendments) {
        return "The user answered the timeline roles form of the " + set.size() + " event type(s) they accepted: \""
               + amendments + "\". Nothing is confirmed yet. Timeline roles they give you send as proposals (op: "
               + "change, " + EventType.TIMELINE_ROLE + "; " + CatalogueProposals.ROLE_SAID_BY_USER + ": true for "
               + "one whose role the schema settles), in one call, then " + ToolName.CATALOGUE_EVENT_TYPES.id()
               + " confirm=true: where only "
               + "timeline roles changed, their acceptance of the set stands and only the roles are shown and asked "
               + "again; any other change puts the set to them again. Where their words ask for the roles as "
               + "proposed, or are a question you answer in the chat, confirm=true " + ANSWERED_ARG + "=true asks "
               + "the roles again. Ask them in the chat if you can't tell what they want. The roles: "
               + TimelineRoles.roleNames();
    }

    // The form follows its table where nothing can be shown in the chat (Stroom AI's chat shows the table and asks its
    // form in one call: shownInChat): one shown within SHOWN_FRESH_MS of this call's start, however long its own work
    // takes (otherwise, where its sample read takes minutes, every confirm shows the table again), or one this call
    // asked already.
    private boolean freshlyShown(final Map<String, Object> mark, final String digest, final Calling calling) {
        final String callId = calling.call().id();
        if (mark == null || !digest.equals(mark.get(DIGEST))) {
            return false;
        }
        if (callId != null && callId.equals(mark.get(ASKED_BY))) {
            return true;
        }
        final Object at = mark.get(AT);
        return at instanceof final Number when && ShownAgain.fresh(when.longValue(), calling.startedMs());
    }

    // Why the same table is shown again before its form (said in the result): the time since it was shown. Empty for
    // another table.
    private String whyShownAgain(final Map<String, Object> mark, final String digest, final Calling calling) {
        if (mark == null || !digest.equals(mark.get(DIGEST))) {
            return "";
        }
        if (!(mark.get(AT) instanceof final Number when)) {
            return "";
        }
        final String confirm = ToolName.CATALOGUE_EVENT_TYPES.id() + " build=" + calling.build() + " confirm=true";
        return ShownAgain.late(when.longValue(), calling.startedMs())
                .map(elapsed -> ShownAgain.why(elapsed, SHOWN_FRESH_MS, confirm))
                .orElse("");
    }

    // Whether Stroom AI's chat shows a table itself.
    private static boolean shownByChat(final Calling calling) {
        return calling.context().session() != null && calling.context().session().isChat();
    }

    // The shown table's mark (the set's, or its roles') with the call asking its form.
    private void asked(final Calling calling,
                       final Catalogue catalogue,
                       final Map<String, Object> confirming,
                       final String key,
                       final String digest) {
        final Map<String, Object> mark = new LinkedHashMap<>(NullSafe.map(JsonValues.map(confirming.get(key))));
        if (calling.call().id() == null || calling.call().id().equals(mark.get(ASKED_BY))) {
            return;
        }
        mark.put(DIGEST, digest);
        mark.put(ASKED_BY, calling.call().id());
        final Map<String, Object> marks = new LinkedHashMap<>(confirming);
        marks.put(key, mark);
        notes.recordCatalogue(calling.context(), calling.build(), calling.source(), catalogue, marks);
    }

    // In Stroom AI's chat, while the user is watching it: the table shown there now, right above the form this call
    // asks next (otherwise the agent given the table may end its turn before calling again for the form), marked as
    // shown by this call as presented marks it (so the changes proposed while it is put to the user are said with it
    // again). False elsewhere: the table goes back in the result.
    @SuppressWarnings("checkstyle:ParameterNumber")
    private boolean shownInChat(final Calling calling,
                                final Catalogue catalogue,
                                final CatalogueCheckResult check,
                                final Map<String, Object> confirming,
                                final String key,
                                final String digest,
                                final String table) {
        if (!calling.context().userQuestions().canShow()) {
            return false;
        }
        final String callId = calling.call().id();
        final Map<String, Object> was = JsonValues.map(confirming.get(key));
        if (was == null || !digest.equals(was.get(DIGEST)) || callId == null || !callId.equals(was.get(ASKED_BY))) {
            final Map<String, Object> marks = new LinkedHashMap<>(confirming);
            if (SHOWN.equals(key)) {
                // Put to them again: an acceptance of the set as it was no longer stands.
                marks.remove(SET_ACCEPTED);
            }
            final Map<String, Object> mark = new LinkedHashMap<>();
            mark.put(DIGEST, digest);
            mark.put(AT, clock.getAsLong());
            if (callId != null) {
                mark.put(ASKED_BY, callId);
            }
            marks.put(key, mark);
            marks.put(RecordSourceNotesTool.RECORDS, CatalogueTables.recordsOf(check));
            notes.recordCatalogue(calling.context(), calling.build(), calling.source(), catalogue, marks);
        }
        // Headed as its form is titled.
        ShownAgain.shownInChat(calling.call(), calling.context().formTitled(SHOWN.equals(key)
                ? "Event types"
                : "Event type roles"), table);
        return true;
    }

    // Why the catalogue can't be put to the user as it is: overlaps, event types that may be several (the seed's),
    // problems.
    // The set's event types leaving an element the schema requires empty: why the set isn't put to the user.
    private static String notPlaced(final List<CatalogueValidation.Problem> unplaced) {
        // Each said with its event type already.
        final List<String> said = unplaced.stream().limit(5).map(CatalogueValidation.Problem::problem).toList();
        return "Not put to the user: " + unplaced.size() + " element(s) the schema requires are left empty: "
               + String.join("; ", said) + (unplaced.size() > said.size()
                ? "; and " + (unplaced.size() - said.size()) + " more (check.unplaced)"
                : "") + ". Give those event types placements (op: change, placements: [{path below event_detail, "
               + "field or value}], from what you know of the source; stroom://guide/mapping), then confirm again.";
    }

    private static String notConfirmable(final Catalogue catalogue, final CatalogueCheckResult check) {
        final List<String> said = new ArrayList<>();
        check.overlaps().stream().limit(5).forEach(overlap -> said.add("record " + overlap.record() + " is "
                                                                       + "recognised by " + String.join(" and ",
                overlap.typeIds()) + " (an overlap" + (overlap.fix() == null
                ? ""
                : ": " + overlap.fix().said()) + ")"));
        check.several().stream()
                .filter(CatalogueCheckResult.Several::blocking)
                .forEach(several -> said.add(several.typeId() + " may be several event types" + (several.byField()
                                                                                                  == null
                        ? " (its records come in different shapes)"
                        : " (told apart by " + several.byField().field() + ")") + ": split it, or say why it is "
                                             + "one (op: change, one_type_because)"));
        check.problems().stream().limit(5).forEach(problem -> said.add(said(problem)));
        return "Not put to the user: the catalogue can't be confirmed as it is: " + String.join("; ", said) + ". "
               + "Correct it with proposals (op: change, add or remove), then confirm again." + String.join("",
                dropRuleOverlaps(catalogue, check).stream().map(one -> " " + one).toList());
    }

    /// The drop rules that overlap several event types, each said as the one to narrow or remove: one drop rule
    /// overlapping many event types is fixed in it, not in each of them.
    ///
    /// @param catalogue The catalogue checked.
    /// @param check     Its check.
    /// @return A sentence per such drop rule, in the catalogue's order; none where there is none.
    static List<String> dropRuleOverlaps(final Catalogue catalogue, final CatalogueCheckResult check) {
        final Map<String, Set<String>> overlapped = new LinkedHashMap<>();
        final Set<String> drops = new LinkedHashSet<>();
        catalogue.eventTypes().stream()
                .filter(EventType::drop)
                .forEach(type -> drops.add(type.typeId().toLowerCase(Locale.ROOT)));
        for (final CatalogueCheckResult.Overlap overlap : check.overlaps()) {
            for (final String one : overlap.typeIds()) {
                if (!drops.contains(one.toLowerCase(Locale.ROOT))) {
                    continue;
                }
                overlap.typeIds().stream()
                        .filter(other -> !drops.contains(other.toLowerCase(Locale.ROOT)))
                        .forEach(other -> overlapped.computeIfAbsent(one, key -> new LinkedHashSet<>()).add(other));
            }
        }
        final List<String> out = new ArrayList<>();
        overlapped.forEach((drop, types) -> {
            if (types.size() > 1) {
                out.add("Drop rule '" + drop + "' overlaps " + types.size() + " event types (" + String.join(", ",
                        types) + "): it is the one to narrow (add conditions to it, op: change) or remove (op: "
                        + "remove), in the same call as the event types you add, rather than changing each of "
                        + "them.");
            }
        });
        return out;
    }

    /// The set put to the user next (at most three sets, never many forms): the high-confidence event types not yet
    /// confirmed, all at once (the build is one source type group); else all the medium; else all the low; in the
    /// catalogue's order. A confidence with none waiting is passed over.
    ///
    /// @param catalogue The catalogue.
    /// @return The next set; empty when every event type is confirmed (the catch-all's turn).
    static List<EventType> nextSet(final Catalogue catalogue) {
        return nextSet(catalogue, Set.of());
    }

    /// @param catalogue The catalogue.
    /// @param held      The TypeIds held back from the sets (documented ones waiting for their own step).
    /// @return The next set of event types to put to the user, those held back aside; none when none is left.
    static List<EventType> nextSet(final Catalogue catalogue, final Set<String> held) {
        final List<EventType> unconfirmed = catalogue.eventTypes().stream()
                .filter(type -> !type.confirmed() && !held.contains(type.typeId()))
                .toList();
        for (final String confidence : CONFIDENCES) {
            final List<EventType> waiting = unconfirmed.stream()
                    .filter(type -> confidence.equals(type.confidence()))
                    .toList();
            if (!waiting.isEmpty()) {
                return waiting;
            }
        }
        // A confidence the catalogue doesn't know (it reads none but these): the rest together.
        return unconfirmed;
    }

    // What a set's confirmation is bound to: everything its form accepts (otherwise a placement's default changed, with
    // the set's table saying its translations without their typed placements, would be caught only by the "changed
    // since shown" note). What the chat showed, every row of the set (the summary names only some TypeIds), each event
    // type whole, its typed placements and their defaults among it, its timeline roles aside (asked in their own form
    // once the set is accepted), the catch-all's translation, and the event types removed since shown: any change puts
    // the set to the user again.
    private static String binding(final String shown,
                                  final List<EventType> set,
                                  final CatalogueCheckResult check,
                                  final Catalogue catalogue,
                                  final Map<String, Object> confirming) {
        final Map<String, Object> accepted = new LinkedHashMap<>();
        accepted.put(SourceNotes.EVENT_TYPES, set.stream()
                .map(type -> type.withTimelineRole(null, null, null).toJson())
                .toList());
        accepted.put(SourceNotes.CATCH_ALL, List.of(String.valueOf(catalogue.catchAll().allowUnknown()),
                CatalogueCatchAll.translatedAs(catalogue.catchAll().translation())));
        accepted.put("removed", CatalogueSummary.Amendments.fromJson(JsonValues.map(confirming.get(CHANGES)))
                .removed());
        final String table = set.isEmpty()
                ? shown
                : shown + "\n\n" + CatalogueTables.setTable(set, check);
        return table + "\n\n" + ToolJson.dumpsSortedKeys(accepted);
    }

    // A set as the chat shows it: a summary, whatever its number and confidence, the event types amended since it
    // was shown among those worth a look; every row in the source notes, which it names.
    private String shownSet(final Calling calling,
                            final Catalogue catalogue,
                            final List<EventType> set,
                            final CatalogueCheckResult check,
                            final Map<String, Object> confirming) {
        final String notesDoc = notesLink(calling);
        // No roles: the proposed timeline roles are shown before their own form, once the set is accepted.
        final String summary = CatalogueSummary.summary(set, check, notesDoc,
                CatalogueSummary.Amendments.fromJson(JsonValues.map(confirming.get(CHANGES))),
                alreadyConfirmed(catalogue, set),
                CatalogueSummary.ReviewQuestion.allFromJson(confirming.get(REVIEW_QUESTIONS)),
                later(catalogue, set, DocumentedTypes.held(catalogue, check, calling.notesNow())));
        return origin(calling)
                .map(said -> said + "\n\n" + summary)
                .orElse(summary);
    }

    // The TypeIds of the catalogue's event types confirmed already, none of the set, in its order: said in the set's
    // summary, so the user knows the form doesn't ask about them again.
    private static List<String> alreadyConfirmed(final Catalogue catalogue, final List<EventType> set) {
        final Set<String> inSet = typeIds(set);
        return catalogue.eventTypes().stream()
                .filter(EventType::confirmed)
                .map(EventType::typeId)
                .filter(typeId -> !inSet.contains(typeId))
                .toList();
    }

    /// How many event types (drop rules aside) later sets put to the user: unconfirmed, none of the set, and not held
    /// back for the documented step.
    ///
    /// @param catalogue The catalogue.
    /// @param set       The set put to the user now.
    /// @param held      The TypeIds held back from the sets (documented ones waiting for their own step).
    /// @return How many follow in later sets.
    static int later(final Catalogue catalogue, final List<EventType> set, final Set<String> held) {
        final Set<String> inSet = typeIds(set);
        return (int) catalogue.eventTypes().stream()
                .filter(type -> !type.confirmed() && !type.drop())
                .filter(type -> !inSet.contains(type.typeId()) && !held.contains(type.typeId()))
                .count();
    }

    // A set as shown for a client without forms: with the event types whose timeline role the schema doesn't settle or
    // the agent proposed, in plain words, where there are some; the set and its roles answered together.
    private static String withRoles(final String shown, final List<EventType> set) {
        final String roles = TimelineRoles.table(set);
        return roles.isEmpty()
                ? shown
                : shown + "\n\n" + roles;
    }

    // The source notes doc, where every row is: linked as the caller opens documents (Stroom AI's chat, or Stroom's
    // URL for a client outside it), at its top; its name quoted before it exists.
    private String notesLink(final Calling calling) {
        final DocRef notesDoc = notes.notesDoc(calling.build());
        return notesDoc.getUuid() == null
                ? "'" + notesDoc.getName() + "'"
                : calling.context().links().document(notesDoc);
    }

    // The confirmation's marks with what the proposals changed, while a set is shown or amended (the user's
    // amendments, from its form or the chat); as they are otherwise.
    private static Map<String, Object> withChanges(final Map<String, Object> confirming,
                                                   final Catalogue before,
                                                   final Catalogue after) {
        if (!confirming.containsKey(SHOWN) && !confirming.containsKey(AMENDED)
            && !confirming.containsKey(ROLES_SHOWN) && !confirming.containsKey(SET_ACCEPTED)) {
            return confirming;
        }
        final CatalogueSummary.Amendments changes = CatalogueSummary.Amendments.fromJson(
                JsonValues.map(confirming.get(CHANGES))).with(CatalogueDiff.between(before, after));
        final Map<String, Object> out = new LinkedHashMap<>(confirming);
        if (changes.none()) {
            out.remove(CHANGES);
        } else {
            out.put(CHANGES, changes.toJson());
        }
        return out;
    }

    // What the user's amendments are bound to: the set as shown and every event type of it whole, its timeline roles
    // too, which the set's table doesn't show, so proposals changing only roles are amendments sent, not the same set
    // called again (otherwise, with roles changed as the user asked in the roles form, confirm=true would say their
    // words again instead of asking the roles).
    private static String amendedAgainst(final String digest, final List<EventType> set) {
        return Consent.reviewId(digest + "\n\n" + ToolJson.dumpsSortedKeys(set.stream()
                .map(EventType::toJson)
                .toList()));
    }

    // The digest of the set the user wrote in the form of, until its amendments are sent; else null.
    private static String amendedDigest(final Map<String, Object> confirming) {
        final Map<String, Object> amended = JsonValues.map(confirming.get(AMENDED));
        return amended == null
                ? null
                : text(amended.get(DIGEST));
    }

    // The catalogue form's words: short and plain (the set is summarised in the chat).
    private static String formText(final String accept, final boolean one) {
        return accept + ", or type your amendments, or ask about " + (one
                ? "it"
                : "any of them");
    }

    // The user sent a message in the chat instead of answering the catalogue's form: the agent's to read. A question
    // about the event types is answered in the chat, the set then put to them again; a change is proposed; acceptance
    // is only ever the form's.
    private static String sentInstead(final String build, final String asked, final String sent) {
        final String quoted = NullSafe.isBlankString(sent)
                ? " (it is in the chat, just before this)"
                : ": \"" + sent.strip() + "\"";
        return "The user sent a message instead of answering '" + asked + "'" + quoted + ". Nothing was confirmed. "
               + "Read it first. A question about what was put to them (examples, what an event type means, how it "
               + "is recognised, why they are grouped so, the uncatalogued records) you answer in the chat: "
               + ToolName.CATALOGUE_EVENT_TYPES.id()
               + " build=" + build + " " + EXPLAIN_ARG + "=<TypeIds or action elements> gives what you need; then "
               + ToolName.CATALOGUE_EVENT_TYPES.id() + " build=" + build
               + " confirm=true puts the set to them again. A change they ask for you "
               + "propose (proposals: op change, or add and remove), then confirm=true. If you can't tell which, ask "
               + "them. Only the form accepts the event types: never take their message as acceptance.";
    }


    // --------------------------------------------------------------------------------
    // Explaining


    // What the user asked about while confirming, for the agent to answer them in the chat: each event type named
    // (TypeId), each group (an action element of the summary) with its members, or the uncatalogued records. Nothing
    // is changed: no catalogue, no confirmation mark, no listing written.
    private Map<String, Object> explained(final Calling calling, final List<String> wanted) {
        final Catalogue catalogue = calling.catalogue();
        final List<EventType> pending = nextSet(catalogue);
        final CatalogueReading.Records read = read(calling);
        final CatalogueCheckResult check = check(calling, catalogue, read);
        final List<EventType> types = new ArrayList<>();
        final List<CatalogueSummary.Group> groups = new ArrayList<>();
        boolean uncatalogued = false;
        final List<String> unknown = new ArrayList<>();
        for (final String name : wanted) {
            final EventType type = CatalogueExplanations.eventType(catalogue, name);
            final Optional<CatalogueSummary.Group> group = type == null
                    ? CatalogueExplanations.group(pending, catalogue, check, name)
                    : Optional.empty();
            if (type != null) {
                if (!types.contains(type)) {
                    types.add(type);
                }
            } else if (group.isPresent()) {
                groups.add(group.get());
            } else if (CATCH_ALL_NAMES.contains(name.strip().toLowerCase(Locale.ROOT))) {
                uncatalogued = true;
            } else {
                unknown.add(name);
            }
        }
        if (!unknown.isEmpty()) {
            throw new ToolRefusal(CatalogueExplanations.unknownNames(catalogue, check, unknown));
        }
        final List<EventType> explainedTypes = types.subList(0, Math.min(MOST_EXPLAINED, types.size()));
        final Map<String, List<CatalogueCheck.Example>> examples = CatalogueCheck.examples(read.sample(),
                explainedTypes, EXAMPLES_GIVEN);
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put(STATUS, EXPLAINED);
        read.said(result);
        if (!explainedTypes.isEmpty()) {
            result.put("event_types", explainedTypes.stream()
                    .map(type -> CatalogueExplanations.explainedType(type, check,
                            examples.getOrDefault(type.typeId(), List.of()), pending.contains(type)))
                    .toList());
        }
        if (types.size() > explainedTypes.size()) {
            result.put("not_explained", "The other " + (types.size() - explainedTypes.size()) + " event types "
                                        + "asked for, explained " + MOST_EXPLAINED + " at a time: "
                                        + String.join(", ", types.subList(MOST_EXPLAINED, types.size()).stream()
                    .map(EventType::typeId)
                    .toList()));
        }
        if (!groups.isEmpty()) {
            result.put("groups", groups.stream()
                    .map(group -> CatalogueExplanations.explainedGroup(group, check))
                    .toList());
        }
        if (uncatalogued) {
            final Map<String, Object> rest = new LinkedHashMap<>();
            rest.put("translated_as", CatalogueCatchAll.translatedAs(catalogue.catchAll().translation())
                                      + ", their fields kept as Data");
            rest.putAll(JsonValues.mapOrEmpty(check.toJson().get("uncatalogued")));
            result.put("uncatalogued_records", rest);
        }
        result.put("every_row", "the source notes " + notesLink(calling) + ", a section per action element");
        result.put("catalogue", compact(catalogue));
        final boolean wroteInForm = amendedDigest(confirming(calling.notesNow())) != null;
        final Map<String, Object> then = new LinkedHashMap<>();
        then.put(CONFIRM_ARG, true);
        if (wroteInForm) {
            then.put(ANSWERED_ARG, true);
        }
        result.put(HINT, "Nothing was changed. Answer the user's question in the chat from this, in their words "
                         + "(event type, record, field, recognised by), quoting a record or two as they are where "
                         + "they asked for examples. Then " + ToolName.CATALOGUE_EVENT_TYPES.id() + " build="
                         + calling.build() + " confirm=true"
                         + (wroteInForm
                ? " " + ANSWERED_ARG + "=true"
                : "") + " puts the set to them again: only its form accepts. If they asked for a change, propose "
                         + "it first (proposals).");
        result.put("next", next(calling.build(), then, "puts the set to the user again, for their answer in its "
                                                       + "form"));
        return result;
    }


    // --------------------------------------------------------------------------------
    // Helpers


    // Whether the set has timeline roles the agent proposed for the user to answer: those of event types the schema
    // doesn't settle (none proposed asks nothing: the timeline decides for them).
    private static boolean rolesProposed(final List<EventType> set) {
        return TimelineRoles.unsettled(set).stream().anyMatch(type -> type.timelineRole() != null);
    }

    // The catalogue as every result carries it: compact, each event type's TypeId, title and status, and the
    // catch-all's status.
    private static Map<String, Object> compact(final Catalogue catalogue) {
        final List<Map<String, Object>> types = new ArrayList<>();
        for (final EventType type : catalogue.eventTypes()) {
            final Map<String, Object> one = new LinkedHashMap<>();
            one.put("type_id", type.typeId());
            one.put("title", type.title());
            one.put(STATUS, type.status());
            // Its timeline role, filled in from the schema or given: listed.
            final EventType settled = TimelineRoles.settled(type);
            if (settled.timelineRole() != null) {
                one.put(EventType.TIMELINE_ROLE, settled.timelineRole());
            }
            types.add(one);
        }
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("event_types", types);
        out.put(SourceNotes.CATCH_ALL, Map.of(STATUS, catalogue.catchAll().status()));
        final List<String> asked = TimelineRoles.unsettled(catalogue.eventTypes()).stream()
                .map(EventType::typeId)
                .toList();
        final List<String> unproposed = TimelineRoles.unproposed(catalogue.eventTypes()).stream()
                .map(EventType::typeId)
                .toList();
        if (!asked.isEmpty()) {
            // The user is asked for these once they accept their set (the schema doesn't settle them, or the agent
            // proposed over it), the agent's proposals shown in plain words; the role names are for the agent only.
            out.put("timeline_roles_to_ask", asked);
            if (!unproposed.isEmpty()) {
                out.put("timeline_roles_to_propose", unproposed);
            }
        }
        if (!unproposed.isEmpty()) {
            out.put("timeline_roles_hint", TimelineRoles.agentHint());
        } else if (catalogue.eventTypes().stream().anyMatch(type -> !type.confirmed() && !type.drop())) {
            // What takes ignore, while some are to be confirmed, where the schema settles them too (otherwise alerts
            // and operational noise are left on the timeline as actions).
            out.put("timeline_roles_hint", TimelineRoles.NOT_A_USERS_ACTIVITY);
        }
        if (!catalogue.checkedFeeds().isEmpty()) {
            out.put(Catalogue.CHECKED_FEEDS, catalogue.checkedFeeds());
        }
        return out;
    }

    /// The plan's next call of this tool.
    ///
    /// @param build The build.
    /// @param more  The call's arguments besides the build.
    /// @param then  What it does, in words.
    /// @return `step` (the catalogue), `call` (`tool` and `arguments`) and `then`.
    static Map<String, Object> next(final String build, final Map<String, Object> more, final String then) {
        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put(BUILD_ARG, build);
        arguments.putAll(more);
        final Map<String, Object> call = new LinkedHashMap<>();
        call.put("tool", ToolName.CATALOGUE_EVENT_TYPES.id());
        call.put("arguments", arguments);
        final Map<String, Object> next = new LinkedHashMap<>();
        next.put("step", BuildPlan.CATALOGUE);
        next.put("call", call);
        next.put("then", then);
        return next;
    }

    /// The confirmation in progress, as the build's source notes hold it: a copy, empty when there is none.
    ///
    /// @param notesNow The build's source notes as they are.
    /// @return The confirmation in progress.
    static Map<String, Object> confirming(final Map<String, Object> notesNow) {
        return new LinkedHashMap<>(NullSafe.map(JsonValues.map(notesNow.get(RecordSourceNotesTool.CONFIRMING))));
    }

    // An example of the call accounting for fields, placed and kept as Data, for the event type named (the element and
    // field an illustration only: which field goes where is the agent's to say).
    private static String typingExample(final String typeId) {
        return "E.g. " + ToolName.CATALOGUE_EVENT_TYPES.id() + " proposals=[{\"op\": \"change\", \"type_id\": \""
                + typeId + "\", "
               + "\"placements\": [{\"path\": \"Folder/Path\", \"field\": \"<the field holding the folder's "
               + "path>\"}], \"kept_as_data\": {\"<a field no element means>\": \"<why>\"}}] (the path below "
               + "the action element, or from EventSource/ as EventSource/Client/Name, one placement per field, "
               + "at the element that means it; a name/value list's pair by its name, "
               + "{\"path\": \"Configuration/Name\", \"pair\": {\"list\": \"<the list>\", \"name\": \"<the "
               + "pair's name>\"}}; an old/new list's property by its name for an Update's Before and After, "
               + "{\"path\": \"User/Name\", \"change\": {\"list\": \"<the list>\", \"name\": \"<the "
               + "property's name>\"}}).";
    }

    // The confirmation's marks cleared (no set shown or amended), the streams kept.
    private static Map<String, Object> withoutMarks(final Map<String, Object> confirming) {
        final Map<String, Object> out = new LinkedHashMap<>(confirming);
        out.remove(SHOWN);
        out.remove(AMENDED);
        out.remove(ROLES_SHOWN);
        out.remove(SET_ACCEPTED);
        out.remove(CHANGES);
        out.remove(CONFIRMED_IN_CALL);
        return out;
    }

    // The confirmation's marks with the records of the sample each event type recognises, for the notes' table, and
    // the conditions read inside a held field the string cut leaves unreadable, for the long values' form.
    private static Map<String, Object> withRecords(final Map<String, Object> confirming,
                                                   final CatalogueCheckResult check) {
        final Map<String, Object> out = new LinkedHashMap<>(confirming);
        out.put(RecordSourceNotesTool.RECORDS, CatalogueTables.recordsOf(check));
        if (check.heldCuts().isEmpty()) {
            out.remove(HELD_CUTS);
        } else {
            out.put(HELD_CUTS, check.heldCuts().stream().map(CatalogueEventTypesTool::heldCutJson).toList());
        }
        return out;
    }

    // A condition the string cut may decide otherwise than read whole, as the notes keep it.
    private static Map<String, Object> heldCutJson(final CatalogueCheckResult.HeldCut cut) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put(CatalogueProposals.TYPE_ID, cut.typeId());
        out.put("field", cut.field());
        out.put("held", cut.held());
        out.put(RecordSourceNotesTool.RECORDS, cut.records());
        out.put("decided", cut.decided());
        out.put("drop", cut.drop());
        out.put("kind", cut.kind());
        return out;
    }

    /// The conditions of the build's catalogue that processing's string cut may decide otherwise than read whole, as
    /// the latest check recorded them (worth a look, never refused; the long values' form names them): read inside a
    /// held field it leaves unreadable, on a value it shortens, or able to read past it on a field that may hold such
    /// values ([CatalogueCheckResult.HeldCut]'s kinds).
    ///
    /// @param notesNow The build's source notes.
    /// @return Each one's `type_id`, `field`, `held` (the field cut), `records`, `decided`, `drop` and `kind`; none
    /// when none was recorded.
    static List<Map<String, Object>> heldCuts(final Map<String, Object> notesNow) {
        return JsonValues.maps(confirming(NullSafe.map(notesNow)).get(HELD_CUTS));
    }

    // The confirmation's marks with the streams read, and the reading given (kept for the calls after it).
    private static Map<String, Object> withStreams(final Map<String, Object> confirming,
                                                   final CatalogueReading.Records read) {
        final Map<String, Object> out = new LinkedHashMap<>(confirming);
        out.put(STREAMS, read.streams());
        if (read.given() != null) {
            out.put(READING, read.given());
        }
        return out;
    }

    private static Set<String> typeIds(final List<EventType> set) {
        final Set<String> out = new LinkedHashSet<>();
        set.forEach(type -> out.add(type.typeId()));
        return out;
    }

    private static String confidenceOf(final List<EventType> set) {
        return set.isEmpty()
                ? ""
                : set.getFirst().confidence();
    }

    private static String said(final CatalogueValidation.Problem problem) {
        return problem.typeId() + (problem.way() >= 0
                ? " (way " + (problem.way() + 1) + ")"
                : "") + ": " + problem.problem();
    }

    private static boolean isTrue(final Object given) {
        return Boolean.TRUE.equals(given) || "true".equalsIgnoreCase(String.valueOf(given));
    }

    /// A value as text.
    ///
    /// @param value The value, or null.
    /// @return It as text; null when it is null or blank.
    static String text(final Object value) {
        return value == null || ToolText.str(value).isBlank()
                ? null
                : ToolText.str(value);
    }


    // --------------------------------------------------------------------------------


    /// One call, and what it works on.
    ///
    /// @param call      The call.
    /// @param context   Its context.
    /// @param build     The build.
    /// @param source    The source's name.
    /// @param notesNow  The build's source notes as they are.
    /// @param catalogue The catalogue so far, its scope the build's.
    /// @param startedMs When the call started, before its own work, in milliseconds.
    /// @param confirmedInCall What the call has confirmed, in this run of it and, in Stroom AI's chat, in the runs
    ///                        before it made with earlier sets' answers.
    record Calling(ToolCall call,
                           ToolCallContext context,
                           String build,
                           String source,
                           Map<String, Object> notesNow,
                           Catalogue catalogue,
                           long startedMs,
                           ConfirmedInCall confirmedInCall) {

        /// @param notes     The build's source notes as they are now.
        /// @param catalogue The catalogue as it is now.
        /// @return The call with them.
        Calling with(final Map<String, Object> notes, final Catalogue catalogue) {
            return new Calling(call, context, build, source, notes, catalogue, startedMs, confirmedInCall);
        }
    }


    // --------------------------------------------------------------------------------


    /// The event types a confirming call confirmed, in order, and those of them the user's acceptance settled as
    /// named for another action element than they are written as. In Stroom AI's chat the call is made again with
    /// each set's answer, so what it confirmed before is kept in the confirmation's marks ([#CONFIRMED_IN_CALL],
    /// with the call's id) and read back when it is made again.
    static final class ConfirmedInCall {

        private static final String CALL = "call";
        private static final String TYPE_IDS = "type_ids";
        private static final String SETTLED = "settled";

        private final List<String> typeIds = new ArrayList<>();
        private final List<String> settled = new ArrayList<>();

        /// @param notesNow The build's source notes as the call found them.
        /// @param callId   The call's id, or null.
        /// @return What the call confirmed in its earlier runs: none for another call, or a call with no id.
        static ConfirmedInCall of(final Map<String, Object> notesNow, final String callId) {
            final ConfirmedInCall out = new ConfirmedInCall();
            final Map<String, Object> kept = JsonValues.map(confirming(NullSafe.map(notesNow))
                    .get(CONFIRMED_IN_CALL));
            if (callId != null && kept != null && callId.equals(kept.get(CALL))) {
                out.add(JsonValues.strings(kept.get(TYPE_IDS)), JsonValues.strings(kept.get(SETTLED)));
            }
            return out;
        }

        /// @param confirmedNow The TypeIds a set's confirmation confirmed.
        /// @param settledNow   Those of them settled as named otherwise.
        void add(final List<String> confirmedNow, final List<String> settledNow) {
            confirmedNow.stream().filter(typeId -> !typeIds.contains(typeId)).forEach(typeIds::add);
            settledNow.stream().filter(typeId -> !settled.contains(typeId)).forEach(settled::add);
        }

        /// @return The TypeIds confirmed, in order.
        List<String> typeIds() {
            return List.copyOf(typeIds);
        }

        /// @return The TypeIds settled as named otherwise, in order.
        List<String> settled() {
            return List.copyOf(settled);
        }

        /// @return True if nothing was confirmed.
        boolean isEmpty() {
            return typeIds.isEmpty() && settled.isEmpty();
        }

        /// @param callId The call's id, or null.
        /// @return The mark to keep in the confirmation's marks; empty for a call with no id (never made again) or
        /// nothing confirmed.
        Optional<Map<String, Object>> toJson(final String callId) {
            if (callId == null || isEmpty()) {
                return Optional.empty();
            }
            final Map<String, Object> out = new LinkedHashMap<>();
            out.put(CALL, callId);
            out.put(TYPE_IDS, typeIds());
            out.put(SETTLED, settled());
            return Optional.of(out);
        }

        /// @return What a refusal adds: what was confirmed in the call before it.
        String said() {
            return "Confirmed in this call before that: " + String.join(", ", typeIds) + "." + (settled.isEmpty()
                    ? ""
                    : " " + settledHint(settled).strip());
        }
    }


    // --------------------------------------------------------------------------------


    /// The scope's records, and the long values question for the agent to ask where no form could.
    ///
    /// @param read     The records.
    /// @param question The question, or null where none is to ask.
    /// @param showing  The result showing the long fields' table before their form, for a client over /mcp (the
    ///                 call stops there); null where none.
    private record LongValuesAsked(CatalogueReading.Records read, String question, Map<String, Object> showing) {

    }


    // --------------------------------------------------------------------------------


    /// Proposals applied with no records read, and the problems the catalogue's own checks find in them.
    ///
    /// @param applied  The proposals applied.
    /// @param withheld The problems each proposal's event type brings, by its place among the proposals.
    private record StaticRefusals(CatalogueProposals.Applied applied, Map<Integer, List<String>> withheld) {

        // Whether every one of so many proposals is refused or withheld.
        private boolean all(final int proposals) {
            if (proposals == 0) {
                return false;
            }
            final Set<Integer> out = new HashSet<>(withheld.keySet());
            applied.refused().forEach(one -> out.add(one.index()));
            return out.size() == proposals;
        }
    }


    // --------------------------------------------------------------------------------


    /// The suggested placements' form answered, or the call stopped for it.
    ///
    /// @param stop      The call's result where it stops (the table shown first, a review without forms, or the
    ///                  user's corrections); null where it goes on.
    /// @param catalogue The catalogue going on, those applied in it.
    /// @param check     Its check.
    /// @param said      What became of them, for the agent: applied, not applied with why, or left as Data.
    private record Doubting(Map<String, Object> stop,
                            Catalogue catalogue,
                            CatalogueCheckResult check,
                            Map<String, Object> said) {

    }


    // --------------------------------------------------------------------------------


    /// Proposals applied and checked.
    ///
    /// @param applied        The proposals applied (those left out aside).
    /// @param check          The check of the catalogue they make.
    /// @param broughtProblems The problems it has that the catalogue didn't have before.
    /// @param stripped        The conditions on the source type field left out of the proposed event types, said.
    private record Attempt(CatalogueProposals.Applied applied,
                           CatalogueCheckResult check,
                           List<CatalogueValidation.Problem> broughtProblems,
                           List<String> stripped) {

        // The problems brought, said.
        private List<String> brought() {
            return broughtProblems.stream().map(CatalogueEventTypesTool::said).toList();
        }

        // The problems brought, by the place of the proposal whose event type has them; a problem in an event type
        // no applied proposal is of isn't among them.
        private Map<Integer, List<String>> byProposal() {
            final Map<Integer, List<String>> out = new LinkedHashMap<>();
            for (final CatalogueValidation.Problem problem : broughtProblems) {
                applied.typeIds().forEach((index, typeId) -> {
                    if (typeId != null && typeId.equalsIgnoreCase(problem.typeId())) {
                        out.computeIfAbsent(index, key -> new ArrayList<>()).add(said(problem));
                    }
                });
            }
            return out;
        }
    }
}
