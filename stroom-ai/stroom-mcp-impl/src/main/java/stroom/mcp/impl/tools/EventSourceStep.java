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
import stroom.ai.impl.tools.ToolArgs;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.draft.DraftMapping;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/// draft_translation_mapping's EventSource step (decided by the user 2026-12-11): the sample parts' stream meta
/// headers collected ([EventSourceHeaders]), the agent's proposal of what each fills taken
/// ([EventSourceForm#HEADERS_ARG]), one form asking each element with a real choice once ([EventSourceForm]), and the
/// answers written into the draft and kept with the build (and, for an aggregated feed, copied into the feed's
/// registry when its group is saved).
/// It replaces the draft's notes asking the agent to ask for System/Name and Environment, and for a Device where the
/// records name no host. A required element's row asks its fallback beside its source where the sample shows the
/// source isn't always filled, or it reads a header (decided by the user 2026-12-13, [EventSourceForm#plan]).
final class EventSourceStep {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(EventSourceStep.class);

    /// The build record's mark that a draft returned the sample parts' headers for the agent to match
    /// ([#refuseEarlyProposal]).
    static final String HEADERS_LISTED = "event_source_headers_listed";

    /// The draft result's key listing the required elements the agent is asked to suggest values for.
    static final String WANTED_KEY = "event_source_proposals_wanted";
    /// The draft result's key, while suggestions are wanted for a group's System/Name ([#WANTED_KEY]), listing its
    /// source types, each one's name asked too; [#withRedraftNext] takes it out once `next` names them.
    static final String NAMES_EACH_KEY = "event_source_names_each_wanted";
    /// The draft result's key, while suggestions are wanted ([#WANTED_KEY]), listing the headers and the record fields
    /// offered for EventSource values that hold a few values each ([#severalValued]); [#withRedraftNext] takes it out
    /// once `next` names them.
    static final String SEVERAL_VALUES_KEY = "event_source_several_values";
    /// What `next`'s redraft gives an argument too long to repeat ([#withRedraftNext]).
    static final String AS_IN_THIS_CALL = "<as in this call>";
    /// The draft result's key holding the optional values' table where no form can be shown.
    static final String OPTIONAL_TABLE_KEY = "event_source_optional";

    // Where the draft's hint starts saying what to decide and save.
    private static final String DECIDE = "Decide what the notes ask";
    // The most characters of an argument's JSON that `next`'s redraft repeats.
    private static final int LONG_ARGUMENT = 200;
    // The start of DraftMapping's note asking for System/Name and Environment.
    private static final String SYSTEM_NOTE = DraftMapping.systemNote(null).substring(0, 40);

    private final Provider<BuildRecords> buildRecords;
    private final EventSourceAnswers answers;
    private final SampleStreamTexts sampleStreamTexts;
    private final SourceTypeGroups groups;
    private final TranslationBuilds builds;

    /// @param consent           Asks the form.
    /// @param buildRecords      Keeps the answers with the build.
    /// @param sampleStreamTexts Reads the sample parts' headers.
    /// @param groups            An aggregated feed's answers, kept in its registry.
    /// @param builds            The build's source type field, a header never offered.
    EventSourceStep(final Consent consent,
                    final Provider<BuildRecords> buildRecords,
                    final SampleStreamTexts sampleStreamTexts,
                    final SourceTypeGroups groups,
                    final TranslationBuilds builds) {
        this.buildRecords = buildRecords;
        this.answers = new EventSourceAnswers(consent, buildRecords);
        this.sampleStreamTexts = sampleStreamTexts;
        this.groups = groups;
        this.builds = builds;
    }

    /// Refuses, once a build, the agent's header proposal ([EventSourceForm#HEADERS_ARG]) given before a draft of the
    /// build returned the headers to match: seen in eval case 154, Haiku read the headers itself (stream_meta) and
    /// proposed on its first draft, so never saw the candidate elements or the matching hint, and left a header
    /// unmatched. The refusal carries what the draft would have returned, and is marked with the build
    /// ([#HEADERS_LISTED]), so the proposal given again is taken.
    ///
    /// @param call      The draft's call.
    /// @param build     The build, or null (no refusal outside a build: it couldn't be marked).
    /// @param streamIds The sample streams.
    /// @param schema    The build's schema, or null where it can't be read.
    /// @throws ToolRefusal the first time a proposal comes before the headers were listed.
    void refuseEarlyProposal(final ToolCall call,
                             final String build,
                             final List<Long> streamIds,
                             final EventSchema schema) {
        if (ToolArgs.raw(call, EventSourceForm.HEADERS_ARG) == null || NullSafe.isBlankString(build)
            || streamIds.isEmpty() || keptChoiceOf(build, HEADERS_LISTED).isPresent()
            || keptChoiceOf(build, EventSourceForm.HEADERS_ARG).isPresent()) {
            return;
        }
        final EventSourceHeaders.Headers headers = headersOf(build, streamIds);
        if (headers.headers().isEmpty()) {
            return;
        }
        remember(build, HEADERS_LISTED, true);
        throw new ToolRefusal(EventSourceForm.HEADERS_ARG + " came before this build's draft listed the sample "
                              + "parts' stream meta headers, so it wasn't taken. The headers (meta_headers): "
                              + ToolJson.dumps(headers.toJson()) + ". " + proposalAsk(EventSourceForm.candidates(
                schema)));
    }

    // The sample parts' headers the agent matches: the build's source type field left out, which names the source
    // type, never an EventSource value (decided by the user 2026-12-15); kept where the build's survey can't be read.
    // Read from the streams drafted, then every other stream the build's survey read (decided by the user 2026-12-16;
    // seen in chat 229: drafted from one of five surveyed streams, the others' header values were missed), the
    // parts' meta only, at most PartAttributes.MOST_PARTS parts in all.
    private EventSourceHeaders.Headers headersOf(final String build, final List<Long> streamIds) {
        final List<Map<String, String>> parts = new ArrayList<>(NullSafe.list(sampleStreamTexts.partHeaders(
                streamIds)));
        final List<Long> surveyed = surveyedStreams(build).stream()
                .filter(stream -> !streamIds.contains(stream))
                .toList();
        if (!surveyed.isEmpty() && parts.size() < PartAttributes.MOST_PARTS) {
            final List<Map<String, String>> more = NullSafe.list(sampleStreamTexts.partHeaders(surveyed));
            parts.addAll(more.subList(0, Math.min(more.size(), PartAttributes.MOST_PARTS - parts.size())));
        }
        return EventSourceHeaders.of(parts).without(builds.sourceTypeHeader(build).orElse(null));
    }

    // The streams the build's surveys read, in order; none without a build or where they can't be read.
    private List<Long> surveyedStreams(final String build) {
        if (NullSafe.isBlankString(build)) {
            return List.of();
        }
        try {
            final Set<Long> streams = new LinkedHashSet<>();
            builds.surveyStatesInBuild(build).forEach(state -> streams.addAll(SurveyDoc.streams(state)));
            return List.copyOf(streams);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Build {}'s surveyed streams can't be read: {}", build,
                    e.getMessage()));
            return List.of();
        }
    }

    // What the agent is asked for the headers: its proposal, the candidates and how to match.
    private static String proposalAsk(final List<String> candidates) {
        return "Propose which EventSource element each fills, and draft again with " + EventSourceForm.HEADERS_ARG
               + "={\"<header>\": \"<element below EventSource>\"} ({} where none fits; one of "
               + String.join(", ", candidates) + "). " + EventSourceForm.MATCHING_HINT;
    }

    /// Settles the draft's EventSource values: asks the form, or says what is left to ask. The form asks only the
    /// required elements (decided by the user 2026-12-14); the others found are shown in a table first (the draft
    /// stopping there, `needs_showing`; in Stroom AI's chat shown there right above the last form, in this call, since
    /// 2026-12-16) and put to the user in one question of the form. The agent is first
    /// asked, once a build, for its suggestions for every required element asked ([EventSourceForm#PROPOSALS_ARG]),
    /// even one the data offer values for (decided by the user 2026-12-14), in the same round as the headers to match
    /// where they are listed; the data's options come first in each row.
    ///
    /// @param call      The draft's call.
    /// @param context   Its context.
    /// @param build     The build, or null.
    /// @param streamIds The sample streams (none for pasted samples).
    /// @param schema    The build's schema, or null where it can't be read.
    /// @param given     Each element's value as the user gave it (System/Name, Environment).
    /// @param skipped   Elements not asked here (System/Name of a group named each source type's already).
    /// @param eachNamed The scope of a group of several source types given no System/Name whose source types can each
    ///                  be named, or null: its System/Name row takes one name or each source type's.
    /// @param unconfirmed The agent's own System/Name and Environment given with the call, not the user's yet: where
    ///                    forms can be shown, pre-selected in them (System/Name for each source type as typed,
    ///                    `type=name, ...`).
    /// @param mapping   The draft's mapping, its common entries changed in place.
    /// @param fill      What the sample's records hold in each record field, for the fallbacks asked.
    /// @param notes     The draft's notes, changed in place.
    /// @param result    The draft's result, given `meta_headers` and `event_source`.
    /// @param startedMs When the call started, before its own work, in epoch milliseconds.
    /// @return The result showing the optional values' table, where the draft stops there for the form to follow on
    /// the next call; else empty.
    /// @throws ToolRefusal where an answer given in the chat, or a suggestion, is refused (e.g. a record field given
    /// as a plain-value fallback).
    @SuppressWarnings({"checkstyle:ParameterNumber", "checkstyle:MethodLength"})
    Optional<Map<String, Object>> apply(final ToolCall call,
                                        final ToolCallContext context,
                                        final String build,
                                        final List<Long> streamIds,
                                        final EventSchema schema,
                                        final Map<String, String> given,
                                        final Set<String> skipped,
                                        final SourceTypeScope eachNamed,
                                        final Map<String, EventSourceForm.Answer> unconfirmed,
                                        final Map<String, Object> mapping,
                                        final EventSourceForm.SampleFill fill,
                                        final List<Object> notes,
                                        final Map<String, Object> result,
                                        final long startedMs) {
        // The draft's own asks are this step's now.
        notes.removeIf(note -> String.valueOf(note).startsWith(SYSTEM_NOTE)
                               || String.valueOf(note).startsWith(DraftMapping.NO_HOST_NOTE));
        final List<String> candidates = EventSourceForm.candidates(schema);
        final List<EventSourceForm.Required> required = EventSourceForm.required(schema);
        final EventSourceHeaders.Headers headers = streamIds.isEmpty()
                ? EventSourceHeaders.of(List.of())
                : headersOf(build, streamIds);
        final Map<String, String> matched = matched(call, build, headers, candidates);
        final Optional<SourceTypeGroups.FeedEventSource> feed = groups.feedEventSource(build);
        final Map<String, String> givenValues = new LinkedHashMap<>(given);
        feed.map(SourceTypeGroups.FeedEventSource::generator)
                .ifPresent(generator -> givenValues.put(EventSourceForm.GENERATOR, generator));
        // The feed's answers, then the build's, then those given now: each later one wins.
        final boolean groupNamed = eachNamed != null || skipped.contains(EventSourceForm.SYSTEM_NAME);
        final Map<String, EventSourceForm.Answer> kept = new LinkedHashMap<>(feed
                .map(found -> found.settled(given, groupNamed))
                .orElse(Map.of()));
        kept.putAll(answers.kept(build));
        // A System/Name or Environment given now as a value is the latest word for it: an Environment settles it; a
        // System/Name other than the one the user chose is asked again, as suggested (decided by the user
        // 2026-12-14: the agent's system_name settles nothing unasked).
        // Not on the call made again after one of its forms (Stroom AI's chat): its arguments predate the user's
        // answers (seen in the 2026-12-16 checks of chat 230's flow: an Environment given with the call, the user's
        // header answer was taken out and the System form shown again).
        final boolean madeAgain = answers.madeAgain(call, build);
        given.forEach((element, value) -> {
            if (!madeAgain && ToolArgs.raw(call, argumentOf(element)) != null && NullSafe.isNonBlankString(value)
                && !(EventSourceForm.SYSTEM_NAME.equals(element) && EventSourceForm.isValue(kept.get(element),
                    value))) {
                kept.remove(element);
            }
        });
        final Map<String, Object> choicesGiven = JsonValues.mapOrEmpty(ToolArgs.raw(call,
                EventSourceForm.CHOICES_ARG));
        final Map<String, EventSourceForm.Answer> chosen = new LinkedHashMap<>(EventSourceForm.choices(choicesGiven,
                candidates, eachNamed));
        final Set<String> leftOutNow = EventSourceForm.leftOut(choicesGiven);
        final List<String> mustHave = EventSourceForm.proposable(required, candidates);
        leftOutNow.stream().filter(mustHave::contains).findFirst().ifPresent(element -> {
            throw new ToolRefusal(EventSourceForm.CHOICES_ARG + " leaves out " + element + " (null), which the schema "
                                  + "requires: null leaves out only an optional value.");
        });
        final EventSourceAnswers.Validator sourcesAsFallbacks = EventSourceCheck.sourcesAsFallbacks(mapping,
                headers.headers().stream().map(EventSourceHeaders.Header::name).toList());
        for (final Map.Entry<String, EventSourceForm.Answer> one : chosen.entrySet()) {
            sourcesAsFallbacks.refusal(one.getKey(), one.getValue()).ifPresent(why -> {
                throw new ToolRefusal(why);
            });
        }
        final boolean asksAgent = NullSafe.isNonBlankString(build) && context.userQuestions().canAsk();
        // The agent's choices for required elements whose form the user hasn't been shown settle nothing where forms
        // can be shown: pre-selected in the forms instead (decided by the user 2026-12-16; seen in Haiku eval 154).
        final Map<String, EventSourceForm.Answer> preselected = new LinkedHashMap<>(asksAgent
                ? answers.unasked(call, build, chosen, mustHave)
                : Map.of());
        chosen.keySet().removeAll(preselected.keySet());
        // The agent's own System/Name and Environment given with the call (system_name, environment) settle nothing
        // where forms can be shown: pre-selected in the forms, as its choices are (decided by the user 2026-12-20;
        // seen in chat 248, its names for each source type taken with no System/Name form shown).
        if (asksAgent) {
            unconfirmed.forEach((element, answer) -> {
                if (!chosen.containsKey(element)) {
                    preselected.putIfAbsent(element, answer);
                }
            });
        }
        // The agent's suggestions: given now (checked, and kept for the build), else kept from an earlier draft.
        final Object proposalsGiven = ToolArgs.raw(call, EventSourceForm.PROPOSALS_ARG);
        final EventSourceForm.Proposals suggested;
        if (proposalsGiven != null) {
            if (!(proposalsGiven instanceof Map<?, ?>)) {
                throw new ToolRefusal(EventSourceForm.PROPOSALS_ARG + " is an object of each element to your "
                                      + "suggestions, e.g. {\"Generator\": [{\"source\": \"Acme agent\", \"why\": "
                                      + "\"...\"}]} ({} for none)");
            }
            suggested = EventSourceForm.proposals(proposalsGiven, required, candidates, headers, fill, eachNamed,
                    true);
            answers.keepProposals(build, proposalsGiven);
        } else {
            suggested = EventSourceForm.proposals(answers.proposalsKept(build), required, candidates, headers, fill,
                    eachNamed, false);
        }
        // A group's System/Name chosen as each source type's, pre-selected: each one's suggested in the form of their
        // names, a name for each source type the System form's default.
        EventSourceForm.Proposals withNames = suggested;
        if (eachNamed != null && preselected.containsKey(EventSourceForm.SYSTEM_NAME)) {
            final Optional<Map<String, String>> names = EventSourceAnswers.namesEach(preselected.get(
                    EventSourceForm.SYSTEM_NAME), eachNamed);
            if (names.isPresent()) {
                preselected.remove(EventSourceForm.SYSTEM_NAME);
                withNames = suggested.withNamesEach(names.get());
            }
        }
        // Each source type's product name where the agent gave none (decided by the user 2026-12-20, chat 246): offered
        // in the form of their names, the agent's own first.
        final Map<String, String> agentsNames = withNames.namesEach();
        final Map<String, String> productNames = eachNamed == null
                ? Map.of()
                : ToolDeadline.paused(() -> SourceTypeProductNames.missing(context.sideCalls(), build,
                        eachNamed.names(), agentsNames));
        final EventSourceForm.Proposals proposals = productNames.isEmpty()
                ? withNames
                : withNames.withNamesEach(productNames);
        // The agent's standardised values: given now (kept for the build, checked once the rows are worked out),
        // else kept from an earlier draft (decided by the user 2026-12-17).
        final Object standardGiven = ToolArgs.raw(call, EventSourceStandard.ARG);
        final Map<String, Map<String, String>> standard = EventSourceStandard.read(standardGiven != null
                ? standardGiven
                : answers.standardKept(build), candidates);
        if (standardGiven != null) {
            answers.keepStandard(build, standardGiven);
        }
        // Asked even where the data alone would settle them, unless the draft writes just that already; an answer
        // kept (the user's, the feed's) still settles its element.
        final Set<String> forced = new HashSet<>();
        preselected.forEach((element, answer) -> {
            if (!kept.containsKey(element) && !EventSourceForm.writes(mapping, element, answer)) {
                forced.add(element);
            }
        });
        final boolean proposalsSettled = proposalsGiven != null || answers.proposalsKept(build) != null;
        // A group's System/Name given in the chat as each source type's.
        Map<String, String> namesEach = Map.of();
        if (eachNamed != null && chosen.containsKey(EventSourceForm.SYSTEM_NAME)) {
            final Optional<Map<String, String>> each = EventSourceAnswers.namesEach(chosen.get(
                    EventSourceForm.SYSTEM_NAME), eachNamed);
            if (each.isPresent()) {
                namesEach = each.get();
                chosen.remove(EventSourceForm.SYSTEM_NAME);
            }
        }
        kept.putAll(chosen);
        // An answer given now for an element the site's shared template writes is used nowhere: said here, the call
        // that gives it, and never written (an entry below a shared call would be written twice).
        notes.addAll(EventSourceCheck.byTemplate(mapping, chosen.keySet()));
        kept.keySet().removeIf(element -> EventSourceForm.writtenByTemplate(mapping, element).isPresent());
        final Set<String> skip = new HashSet<>(skipped);
        if (!namesEach.isEmpty()) {
            skip.add(EventSourceForm.SYSTEM_NAME);
        }
        if (!headers.headers().isEmpty() && matched == null) {
            // The agent proposes what each header fills first; the form follows on the next draft.
            result.put("meta_headers", headers.toJson());
            remember(build, HEADERS_LISTED, true);
            // Unfinished until the agent drafts again with its proposal: the save asks the form where it never does
            // (seen in Haiku evals 01 and 56).
            answers.stepUnfinished(build, headers);
            EventSourceForm.apply(mapping, kept);
            answers.keep(build, chosen);
            namedEach(build, eachNamed, namesEach, mapping);
            // The suggestions asked in the same round, never a round of their own after it.
            String proposalAsk = "";
            if (asksAgent && !proposalsSettled && !answers.proposalsAsked(build)) {
                final EventSourceForm.Plan unmatched = EventSourceForm.plan(mapping, candidates, headers,
                        Map.of(), givenValues, kept, skip, List.of(), required, EventSourceForm.SampleFill.NONE,
                        forced);
                final List<EventSourceForm.Row> unmatchedRows = rows(unmatched, eachNamed, feed, proposals,
                        required, candidates);
                final List<String> wanting = wanting(unmatchedRows);
                if (!wanting.isEmpty()) {
                    answers.proposalsAsked(build, true);
                    putWanted(result, wanting, eachNamed, severalValued(headers, unmatchedRows, unmatched.optional(),
                            fill));
                    proposalAsk = " " + proposalAsk(wanting, eachNamed);
                }
            }
            notes.add("The sample's parts carry stream meta headers (meta_headers) the records may not hold. "
                      + proposalAsk(candidates) + proposalAsk + " The EventSource values are then asked in forms, "
                      + "one a group.");
            return Optional.empty();
        }
        // The optional values, and a set's values the user left out: those decided before are not asked again,
        // those left out taken out again.
        final Map<String, String> decided = new LinkedHashMap<>(answers.optionalDecided(build));
        leftOutNow.forEach(element -> decided.put(element, EventSourceAnswers.LEFT_OUT));
        EventSourceForm.remove(mapping, leftOutOf(decided));
        final EventSourceForm.Plan plan = EventSourceForm.plan(mapping, candidates, headers,
                NullSafe.map(matched), givenValues, kept, skip, List.of(), required, fill, forced);
        final Map<String, EventSourceForm.Answer> settled = new LinkedHashMap<>(plan.settled());
        final List<EventSourceForm.Row> rows = rows(plan, eachNamed, feed, proposals, required, candidates);
        final Map<String, EventSourceForm.Answer> placed = preselect(rows, preselected, forced, required,
                candidates, headers, fill);
        rows.removeIf(row -> EventSourceAnswers.LEFT_OUT.equals(decided.get(row.element())));
        // Declined before, and the user has said nothing since: not asked again.
        final Set<String> declined = new LinkedHashSet<>(answers.stillDeclined(build, context));
        // But the agent's own System/Name or Environment, new since the form was declined, is shown in it once more,
        // pre-selected: settled only by the user's answer, it has no other way in (seen in the e2e run of
        // 2026-12-20, the user naming the systems in the chat after declining the form, and the names left a
        // placeholder). Declined again with the same value pre-selected, not shown again.
        unconfirmed.forEach((element, answer) -> {
            if (asksAgent && declined.contains(element) && answers.showAgainFor(build, element, answer.text())) {
                declined.remove(element);
            }
        });
        final List<String> notAsked = new ArrayList<>(rows.stream()
                .map(EventSourceForm.Row::element)
                .filter(declined::contains)
                .toList());
        rows.removeIf(row -> declined.contains(row.element())
                             || EventSourceForm.isPerType(row) && declined.contains(EventSourceForm.SYSTEM_NAME));

        final List<String> pending = answers.optionalPending(build);
        final List<EventSourceForm.Extra> optional = new ArrayList<>(plan.optional());
        // A value pre-selected in a form is not in the optional values' table too.
        optional.removeIf(extra -> placed.containsKey(extra.element()));
        // Standardised values offered in the rows and the table: checked against the sample the first time.
        final EventSourceStandard.Offered offered;
        try {
            offered = EventSourceStandard.offer(standard, rows, optional, headers, fill,
                    standardGiven != null || !answers.standardChecked(build));
        } catch (final ToolRefusal e) {
            // Forgotten, so a draft without them is never refused for them again.
            answers.keepStandard(build, Map.of());
            throw e;
        }
        final List<EventSourceForm.Row> offeredRows = List.copyOf(offered.rows());
        final List<EventSourceForm.Extra> offeredOptional = List.copyOf(offered.optional());
        rows.clear();
        rows.addAll(offeredRows);
        optional.clear();
        optional.addAll(offeredOptional);
        if (!standard.isEmpty()) {
            answers.standardChecked(build, true);
        }
        final boolean awaiting = answers.takeOptionalChoices(build, choicesGiven, optional, decided, settled, chosen);
        EventSourceForm.remove(mapping, leftOutOf(decided));
        final boolean askOptional = !optional.isEmpty() && !awaiting
                                    && !declined.contains(EventSourceAnswers.OPTIONAL);

        // Suggestions wanted for every required element asked: asked once a build, before the form.
        final List<String> wanting = wanting(rows);
        if (asksAgent && !wanting.isEmpty() && !proposalsSettled && !answers.proposalsAsked(build)) {
            answers.proposalsAsked(build, true);
            answers.stepUnfinished(build, headers);
            EventSourceForm.apply(mapping, settled);
            answers.keep(build, chosen);
            namedEach(build, eachNamed, namesEach, mapping);
            putWanted(result, wanting, eachNamed, severalValued(headers, rows, optional, fill));
            notes.add(proposalAsk(wanting, eachNamed) + " The EventSource values are then asked in forms, "
                      + "one a group.");
            return Optional.empty();
        }

        // The optional values' table, shown in the chat before the form that asks of them.
        final String table = askOptional
                ? EventSourceForm.table(optional, headers, fill)
                : null;
        // For a client over /mcp, what a standardised option writes is shown with it (decided by the user
        // 2026-12-17: the mapping in a table before the form, not its label).
        final String shownFirst = EventSourceForm.shownFirst(rows, askOptional
                ? table
                : null);
        if (shownFirst != null && asksAgent) {
            final Optional<Map<String, Object>> showing = answers.showing(call, context, build, shownFirst, startedMs,
                    DraftTranslationMappingTool.NAME);
            if (showing.isPresent()) {
                answers.keep(build, chosen);
                return showing;
            }
        }
        final List<EventSourceForm.Row> left = new ArrayList<>();
        final List<String> unanswered = new ArrayList<>();
        String refusal = null;
        boolean optionalLeft = askOptional;
        if (!rows.isEmpty() || askOptional && asksAgent) {
            final EventSourceAnswers.Asked asked = answers.ask(call, context, DraftTranslationMappingTool.NAME,
                    build, rows, Map.of(), EventSourceCheck.both(validator(eachNamed), sourcesAsFallbacks),
                    askOptional && asksAgent
                            ? optional.size()
                            : 0, table, EventSourceForm.optionalFallbacks(optional, headers, fill));
            asked.declined().forEach(row -> notAsked.add(row.element()));
            left.addAll(asked.left());
            if (asked.left().stream().anyMatch(row -> EventSourceForm.SYSTEM_NAME.equals(row.element()))) {
                // System/Name left for the chat: so may each source type's own be.
                rows.stream().filter(EventSourceForm::isPerType).filter(row -> !left.contains(row))
                        .forEach(left::add);
            }
            unanswered.addAll(asked.unanswered());
            refusal = asked.refusal();
            answers.preselected(build, placed, asked.answered());
            final Optional<Map<String, String>> each = asked.namesEach();
            for (final Map.Entry<String, EventSourceForm.Answer> answer : asked.answers().entrySet()) {
                final Optional<Map<String, String>> typed = EventSourceForm.SYSTEM_NAME.equals(answer.getKey())
                        ? EventSourceAnswers.namesEach(answer.getValue(), eachNamed)
                        : Optional.empty();
                if (typed.isPresent()) {
                    namesEach = typed.get();
                } else if (!(EventSourceForm.SYSTEM_NAME.equals(answer.getKey()) && each.isPresent())) {
                    settled.put(answer.getKey(), answer.getValue());
                    chosen.put(answer.getKey(), answer.getValue());
                }
            }
            if (each.isPresent()) {
                // A name for each source type chosen, and each given in their form: each written from the source type
                // field (decided by the user 2026-12-16).
                namesEach = each.get();
            }
            if (!asked.leftOut().isEmpty()) {
                // A set's value the user left out: its entries taken out, not asked again.
                answers.decideOptional(build, asked.leftOut().stream().collect(LinkedHashMap::new, (map, element) ->
                        map.put(element, EventSourceAnswers.LEFT_OUT), Map::putAll));
                EventSourceForm.remove(mapping, asked.leftOut());
            }
            if (asked.optional() != null) {
                optionalLeft = false;
                EventSourceForm.remove(mapping, leftOutOf(answers.optionalAnswered(build, asked.optional(), optional,
                        settled, chosen, "Draft again", notes)));
            } else if (asked.shown()) {
                optionalLeft = false;
            }
        }
        if (!unanswered.isEmpty()) {
            // A form put aside by a message in the chat: not declined; the next call shows the forms left.
            optionalLeft = false;
            left.clear();
            notes.add(EventSourceForm.putAside(unanswered, DraftTranslationMappingTool.NAME));
        }
        EventSourceForm.apply(mapping, settled);
        answers.keep(build, chosen);
        namedEach(build, eachNamed, namesEach, mapping);
        // The fallbacks the user gave with their sources, where the mapping's entries lost them.
        EventSourceForm.applyFallbacks(mapping, answers.fallbacks(build));
        if (!plan.fromRecords().isEmpty()) {
            notes.add("EventSource values from the records: " + String.join(", ", plan.fromRecords()) + ".");
        }
        if (!settled.isEmpty()) {
            final List<Map<String, Object>> said = new ArrayList<>();
            settled.forEach((element, answer) -> said.add(Map.of("element", element, "from", answer.said())));
            result.put(EventSourceForm.KEPT_KEY, said);
        }
        if (!notAsked.isEmpty()) {
            notes.add("The user declined to give " + String.join(", ", notAsked) + " in the EventSource form: left as "
                      + "drafted.");
        }
        if (awaiting) {
            notes.add("The user chose to change some optional EventSource values: draft again with "
                      + EventSourceForm.CHOICES_ARG + " for those they changed (null or \"\" to leave one out); the "
                      + "others of " + String.join(", ", pending) + " are taken as proposed.");
        }
        if (optionalLeft && table != null) {
            // No form: the agent shows the table and asks in the chat.
            result.put(OPTIONAL_TABLE_KEY, table);
            answers.optionalPending(build, optional.stream().map(EventSourceForm.Extra::element).toList());
            notes.add("Optional EventSource values (" + OPTIONAL_TABLE_KEY + "): show the table to the user and ask "
                      + "whether to accept all, leave them all out, or change some; then draft again with "
                      + EventSourceForm.CHOICES_ARG + " for those changed (null or \"\" to leave one out), the others "
                      + "taken as proposed.");
        }
        if (refusal != null) {
            throw new ToolRefusal(refusal);
        }
        if (!unanswered.isEmpty()) {
            answers.stepUnfinished(build, headers);
            return Optional.empty();
        }
        if (!left.isEmpty()) {
            answers.stepUnfinished(build, headers);
            notes.add(EventSourceForm.chatNote(left));
            return Optional.empty();
        }
        answers.stepFinished(build);
        return Optional.empty();
    }

    // The plan's rows as asked: a group's System/Name row offering one name or each source type's, and the agent's
    // suggestions after each row's own options.
    static List<EventSourceForm.Row> rows(final EventSourceForm.Plan plan,
                                          final SourceTypeScope eachNamed,
                                          final Optional<SourceTypeGroups.FeedEventSource> feed,
                                          final EventSourceForm.Proposals proposals,
                                          final List<EventSourceForm.Required> required,
                                          final List<String> candidates) {
        final List<EventSourceForm.Row> rows = new ArrayList<>();
        for (final EventSourceForm.Row row : plan.rows()) {
            final boolean each = eachNamed != null && EventSourceForm.SYSTEM_NAME.equals(row.element());
            final List<String> types = each
                    ? eachNamed.names().stream().sorted(ToolText::compare).toList()
                    : List.of();
            final EventSourceForm.Row asked = each
                    ? EventSourceForm.groupNameRow(row, feed.map(SourceTypeGroups.FeedEventSource::systemName)
                    .orElse(null), types)
                    : row;
            rows.add(asked.withProposals(proposals.of(row.element())));
            // Each source type's own System/Name, asked in a form of its own where a name for each is chosen.
            rows.addAll(EventSourceForm.typeRows(types, proposals.namesEach(), each
                    ? SourceTypeSystemNames.written(eachNamed)
                    : Map.of()));
        }
        return withSetQuestions(rows, proposals, required, candidates);
    }

    /// Puts the agent's choices given before their forms were shown first in their rows, each the row's default for
    /// the user to confirm or change (decided by the user 2026-12-16): in the element's own row, else in its set's
    /// question (Device), else, where it was asked for it ([EventSourceForm#plan] `forced`) and its set's other
    /// values have questions of their own, in a set question added after theirs.
    ///
    /// @param rows       The rows asked, changed in place.
    /// @param chosen     The agent's choices pre-selected, by element.
    /// @param forced     The elements asked for their choice.
    /// @param required   The required elements.
    /// @param candidates The candidate elements.
    /// @return The choices put in a row, by element.
    static Map<String, EventSourceForm.Answer> preselect(final List<EventSourceForm.Row> rows,
                                                         final Map<String, EventSourceForm.Answer> chosen,
                                                         final Set<String> forced,
                                                         final List<EventSourceForm.Required> required,
                                                         final List<String> candidates) {
        return preselect(rows, chosen, forced, required, candidates, EventSourceHeaders.of(List.of()),
                EventSourceForm.SampleFill.NONE);
    }

    /// Puts the agent's choices first in their rows, each labelled and said in the table shown before the form as a
    /// suggestion of the same source is, with what its source leaves without a value (chat 240, 2026-12-18).
    ///
    /// @param rows       The rows asked, changed in place.
    /// @param chosen     The agent's choices pre-selected, by element.
    /// @param forced     The elements asked for their choice.
    /// @param required   The required elements.
    /// @param candidates The candidate elements.
    /// @param headers    The sample's parts' headers.
    /// @param fill       What the sample's records hold.
    /// @return The choices put in a row, by element.
    @SuppressWarnings("checkstyle:ParameterNumber")
    static Map<String, EventSourceForm.Answer> preselect(final List<EventSourceForm.Row> rows,
                                                         final Map<String, EventSourceForm.Answer> chosen,
                                                         final Set<String> forced,
                                                         final List<EventSourceForm.Required> required,
                                                         final List<String> candidates,
                                                         final EventSourceHeaders.Headers headers,
                                                         final EventSourceForm.SampleFill fill) {
        final Map<String, EventSourceForm.Answer> placed = new LinkedHashMap<>();
        // The last first, so a row given several keeps them in the candidates' order.
        final List<String> elements = chosen.keySet().stream()
                .sorted((one, two) -> Integer.compare(candidates.indexOf(two), candidates.indexOf(one)))
                .toList();
        for (final String element : elements) {
            final EventSourceForm.Answer answer = chosen.get(element);
            final EventSourceForm.Proposal first = EventSourceForm.chosen(element, answer, headers, fill);
            final EventSourceForm.Required set = required.stream()
                    .filter(one -> EventSourceForm.isChild(one, element))
                    .findFirst()
                    .orElse(null);
            int at = indexOf(rows, element);
            if (at < 0 && set != null) {
                at = indexOf(rows, set.element());
            }
            if (at < 0 && set != null && forced.contains(element)) {
                int last = -1;
                for (int i = 0; i < rows.size(); i++) {
                    if (set.element().equals(rows.get(i).set())) {
                        last = i;
                    }
                }
                at = last + 1;
                rows.add(at, EventSourceForm.setRow(set, candidates, List.of(), last >= 0));
            }
            if (at >= 0) {
                rows.set(at, rows.get(at).withFirst(first));
                placed.put(element, answer);
            }
        }
        return placed;
    }

    // The index of the row asking the element (not a source type's own System/Name), or -1.
    private static int indexOf(final List<EventSourceForm.Row> rows, final String element) {
        for (int i = 0; i < rows.size(); i++) {
            if (!EventSourceForm.isPerType(rows.get(i)) && rows.get(i).element().equals(element)) {
                return i;
            }
        }
        return -1;
    }

    /// @param rows       The rows asked, changed in place.
    /// @param proposals  The agent's suggestions.
    /// @param required   The required elements.
    /// @param candidates The candidate elements.
    /// @return The rows, each suggestion for a set's value with a question of its own one more option of that
    /// question (one the same as an option of its own left out), and a set's own question after its children's for
    /// the suggestions left (suggestions get no question of their own, decided by the user 2026-12-14): never one
    /// element asked in two questions (decided by the user 2026-12-16), no set question where none is left.
    static List<EventSourceForm.Row> withSetQuestions(final List<EventSourceForm.Row> rows,
                                                      final EventSourceForm.Proposals proposals,
                                                      final List<EventSourceForm.Required> required,
                                                      final List<String> candidates) {
        for (final EventSourceForm.Required one : required) {
            if (one.isLeaf() || proposals.of(one.element()).isEmpty()
                || rows.stream().anyMatch(row -> row.element().equals(one.element()))) {
                continue;
            }
            int last = -1;
            for (int i = 0; i < rows.size(); i++) {
                if (one.element().equals(rows.get(i).set())) {
                    last = i;
                }
            }
            if (last < 0) {
                continue;
            }
            // A suggestion for a value with a question of the set of its own goes there, after the data's options
            // (seen in chat 231: the Device question's "Device/HostName: 'Microsoft 365' (suggested)" beside the
            // Device/HostName tab of the header, both answered; seen in chat 230 with the same answer as the tab's
            // own option; decided by the user 2026-12-16); none left, no question of the set's own.
            final List<EventSourceForm.Proposal> own = new ArrayList<>();
            for (final EventSourceForm.Proposal proposal : proposals.of(one.element())) {
                final int at = questionOf(rows, one.element(), proposal.element());
                if (at >= 0) {
                    rows.set(at, rows.get(at).withProposals(List.of(proposal)));
                } else {
                    own.add(proposal);
                }
            }
            if (!own.isEmpty()) {
                rows.add(last + 1, EventSourceForm.setRow(one, candidates, List.of(), true).withProposals(own));
            }
        }
        return rows;
    }

    // The index of the set's question of the element, or -1.
    private static int questionOf(final List<EventSourceForm.Row> rows, final String set, final String element) {
        for (int i = 0; i < rows.size(); i++) {
            if (set.equals(rows.get(i).set()) && rows.get(i).element().equals(element)) {
                return i;
            }
        }
        return -1;
    }

    /// @param decided What was decided of each optional value, by element.
    /// @return The elements left out.
    static List<String> leftOutOf(final Map<String, String> decided) {
        return decided.entrySet().stream()
                .filter(entry -> EventSourceAnswers.LEFT_OUT.equals(entry.getValue()))
                .map(Map.Entry::getKey)
                .toList();
    }

    // The elements of the rows asked, a set's questions by their set (Device), once each: every required element is
    // put to the agent for its suggestions, not only those the data can't fill (decided by the user 2026-12-14; seen
    // in Haiku eval 154, where Environment had a header to offer, so the records' own field naming it, which the
    // draft didn't map, was never suggested).
    private static List<String> wanting(final List<EventSourceForm.Row> rows) {
        final Set<String> out = new LinkedHashSet<>();
        rows.stream()
                .filter(row -> !EventSourceForm.isPerType(row))
                .forEach(row -> out.add(row.set() != null
                        ? row.set()
                        : row.element()));
        return List.copyOf(out);
    }

    // The elements the agent's suggestions are wanted for, and, for a group's System/Name, its source types, each
    // one's name asked too.
    private static void putWanted(final Map<String, Object> result,
                                  final List<String> wanting,
                                  final SourceTypeScope eachNamed,
                                  final List<String> severalValued) {
        result.put(WANTED_KEY, wanting);
        if (!severalValued.isEmpty()) {
            result.put(SEVERAL_VALUES_KEY, severalValued);
        }
        if (eachNamed != null && wanting.contains(EventSourceForm.SYSTEM_NAME)) {
            result.put(NAMES_EACH_KEY, eachNamed.names().stream().sorted(ToolText::compare).toList());
        }
    }

    /// The sources the agent is asked to check for one value written several ways (decided by the user 2026-12-17,
    /// seen in chat 237: asked only in a note, the agent gave no `event_source_standard`): the headers, and the
    /// record fields the rows and optional values read, holding from two values to as many as a source standardised
    /// may ([EventSourceStandard#MOST_VALUES]). The agent, not the server, tells which values are one value.
    ///
    /// @param headers  The sample parts' headers.
    /// @param rows     The rows asked.
    /// @param optional The optional values.
    /// @param fill     What the sample's records hold in each record field.
    /// @return Each source, e.g. `header 'Organisation'` or `record field 'tenant'`; none where each holds one value.
    static List<String> severalValued(final EventSourceHeaders.Headers headers,
                                      final List<EventSourceForm.Row> rows,
                                      final List<EventSourceForm.Extra> optional,
                                      final EventSourceForm.SampleFill fill) {
        final List<String> out = new ArrayList<>();
        headers.headers().stream()
                .filter(header -> fewValues(header.values().size()))
                .forEach(header -> out.add("header '" + header.name() + "'"));
        final Set<String> fields = new LinkedHashSet<>();
        rows.forEach(row -> row.options().stream()
                .map(EventSourceForm.Option::answer)
                .filter(answer -> answer != null && answer.field() != null)
                .forEach(answer -> fields.add(answer.field())));
        optional.stream()
                .map(EventSourceForm.Extra::proposed)
                .filter(answer -> answer.field() != null)
                .forEach(answer -> fields.add(answer.field()));
        fields.stream()
                .filter(field -> fill.values(field)
                        .map(values -> fewValues(values.stream().filter(Objects::nonNull).distinct().count()))
                        .orElse(false))
                .forEach(field -> out.add("record field '" + field + "'"));
        return out;
    }

    private static boolean fewValues(final long count) {
        return count >= 2 && count <= EventSourceStandard.MOST_VALUES;
    }

    // Each source type's System/Name as one source gives them, e.g. `db=<name>, web=<name>`.
    private static String namesEachSource(final List<String> types) {
        return types.stream().map(type -> type + "=<name>").collect(Collectors.joining(", "));
    }

    // What the agent is asked for its suggestions: the elements, the argument, and how.
    private static String proposalAsk(final List<String> wanting, final SourceTypeScope eachNamed) {
        // Seen in chat 222: asked for its suggestions, the agent asked the user these values itself (ask_user), so
        // the server's forms, with each source type's System/Name, never ran (decided by the user 2026-12-15).
        // Seen in chat 225: one constant suggested for System/Name and Environment each, where the agent's own forms
        // had offered alternatives with reasons and per-record fields (decided by the user 2026-12-16).
        return "Suggest values for " + String.join(", ", wanting) + " (the server's forms then ask the user them: "
               + "never ask the user these yourself, by ask_user or in the chat): draft again with "
               + EventSourceForm.PROPOSALS_ARG + "={\"<element>\": [{\"source\": \"<a value, field:<name> or "
               + "meta:<Header>>\", \"why\": \"<short reason>\"}]} ({} for none). Where the data don't settle an "
               + "element, give 2-3 alternatives (e.g. Production and Test), each why saying what it rests on (the "
               + "sample, the feed's name, an existing translation, the records' fields); a record field or header "
               + "whose value varies per record, mapped or not, as field:<name> or meta:<Header>. They are offered "
               + "in the form after the values from the data, in your order; the user chooses. Where one value is "
               + "written several ways in a header or record field (in case or punctuation, e.g. Contoso Ltd, "
               + "CONTOSO LTD, Contoso Ltd., or abbreviated, e.g. Contoso Limited), also give "
               + EventSourceStandard.ARG + "={\"<element>\": {\"<written as>\": [\"<value read>\"]}}."
               // Seen in chat 230: the Generator suggested was the translation itself (decided by the user
               // 2026-12-16).
               + (wanting.contains(EventSourceForm.GENERATOR)
                ? " Generator is the software that wrote or forwarded the records (an agent, collector or API), "
                  + "never this translation, its pipeline or Stroom; a header naming such software may be one."
                : "")
               + (wanting.contains("Device")
                ? " For Device, name the element: Device/Name for a device named rather than a host (e.g. a cloud "
                  + "service), Device/HostName for a host."
                : "") + (eachNamed != null && wanting.contains(EventSourceForm.SYSTEM_NAME)
                ? " For System/Name, also each source type's name as one source: \""
                  + EventSourceForm.namesEachSource(eachNamed) + "\", not JSON."
                : "");
    }

    /// The draft's result with its `next` pointing at the redraft its EventSource step waits for, while the agent's
    /// suggestions are wanted ([#WANTED_KEY]): `draft_translation_mapping` called again with the same arguments and
    /// [EventSourceForm#PROPOSALS_ARG] (after [EventSourceForm#HEADERS_ARG] where the headers to match are listed too,
    /// the headers first), the EventSource forms following, where the plan's next step would have sent the agent on to
    /// build_translation_xslt (decided by the user 2026-12-15; seen in chat 222). Unchanged otherwise.
    ///
    /// @param call   The draft's call.
    /// @param result The draft's result, with the plan's `next` where it has one.
    /// @return The result, with `next` the redraft while suggestions are wanted.
    static Map<String, Object> withRedraftNext(final ToolCall call, final Map<String, Object> result) {
        final List<String> wanted = JsonValues.strings(result.get(WANTED_KEY));
        if (wanted.isEmpty()) {
            return result;
        }
        final Map<String, Object> planNext = JsonValues.mapOrEmpty(result.get("next"));
        final Map<String, Object> arguments = new LinkedHashMap<>();
        AbstractBuiltInTool.argsMap(call).forEach((name, value) -> arguments.put(String.valueOf(name),
                ToolJson.dumps(value).length() > LONG_ARGUMENT
                        ? AS_IN_THIS_CALL
                        : value));
        if (result.containsKey("meta_headers") && !arguments.containsKey(EventSourceForm.HEADERS_ARG)) {
            arguments.put(EventSourceForm.HEADERS_ARG, "<each meta_headers header to the element it fills>");
        }
        // A group's System/Name: each source type's name asked by its name, as next survives a stub of a result too
        // large (seen in chat 229: asked only in a note, no source type was named).
        final List<String> types = JsonValues.strings(result.get(NAMES_EACH_KEY));
        final String each = types.isEmpty()
                ? ""
                : "; for System/Name also each source type's name as one source: " + namesEachSource(types);
        arguments.remove(EventSourceForm.PROPOSALS_ARG);
        arguments.put(EventSourceForm.PROPOSALS_ARG, "<your suggestions for " + String.join(", ", wanted) + each
                                                     + ">");
        final Map<String, Object> redraft = new LinkedHashMap<>();
        redraft.put("tool", DraftTranslationMappingTool.NAME);
        redraft.put("arguments", arguments);
        final Map<String, Object> next = new LinkedHashMap<>();
        if (planNext.get("step") != null) {
            next.put("step", planNext.get("step"));
        }
        // A header or field holding a few values: checked for one value written several ways, by the agent (decided
        // by the user 2026-12-17, seen in chat 237).
        final List<String> several = JsonValues.strings(result.get(SEVERAL_VALUES_KEY));
        if (!several.isEmpty() && !arguments.containsKey(EventSourceStandard.ARG)) {
            arguments.put(EventSourceStandard.ARG, "<for each value written several ways: {\"<element>\": "
                                                   + "{\"<written as>\": [\"<value read>\", ...]}}>");
        }
        next.put("do", "Suggest values for " + String.join(", ", wanted) + " (2-3 alternatives with reasons where "
                       + "the data don't settle one" + each + ") and draft again with them; never ask the user these "
                       + "yourself" + (several.isEmpty()
                ? ""
                : ". Check " + EventSourceForm.joinedWithAnd(several) + " for one value written several ways (case, "
                  + "punctuation, abbreviation) and give " + EventSourceStandard.ARG + " for each"));
        next.put("call", redraft);
        final Object planTool = JsonValues.mapOrEmpty(planNext.get("call")).get("tool");
        next.put("then", "The server's EventSource forms ask the user these values"
                         + (planTool == null
                ? ""
                : "; then " + planTool + ", as the plan's next step says") + ".");
        if (planNext.get("progress") != null) {
            next.put("progress", planNext.get("progress"));
        }
        final Map<String, Object> out = new LinkedHashMap<>(result);
        out.remove(NAMES_EACH_KEY);
        out.remove(SEVERAL_VALUES_KEY);
        out.put("next", next);
        out.put("done", false);
        // Before what to decide and save, after what the user settled (the schema version chosen in its form).
        final String hint = ToolText.str(result.getOrDefault("hint", ""));
        final String first = "First draft again with " + EventSourceForm.PROPOSALS_ARG + " (next.call); the "
                             + "EventSource forms follow. ";
        final int decide = hint.indexOf(DECIDE);
        out.put("hint", (decide < 0
                ? first + hint
                : hint.substring(0, decide) + first + hint.substring(decide)).strip());
        return out;
    }

    /// @param eachNamed The scope of a build of a group of several source types whose System/Name can be each one's,
    ///                  or null.
    /// @return What refuses a System/Name typed as each source type's that doesn't fit the group.
    static EventSourceAnswers.Validator validator(final SourceTypeScope eachNamed) {
        if (eachNamed == null) {
            return EventSourceAnswers.Validator.NONE;
        }
        return (element, answer) -> {
            if (!EventSourceForm.SYSTEM_NAME.equals(element)) {
                return Optional.empty();
            }
            try {
                EventSourceAnswers.namesEach(answer, eachNamed);
                return Optional.empty();
            } catch (final ToolRefusal e) {
                return Optional.of(e.getMessage() + ".");
            }
        };
    }

    // A group's System/Name given each source type's: written from the source type field, and kept as the build's.
    private void namedEach(final String build,
                           final SourceTypeScope scope,
                           final Map<String, String> names,
                           final Map<String, Object> mapping) {
        if (names.isEmpty()) {
            return;
        }
        SourceTypeSystemNames.apply(mapping, scope, names);
        answers.keepNamesEach(build, names);
    }

    // The agent's proposal of what each header fills: given now (checked, and kept for the build), else kept from an
    // earlier draft of the build; null where none is given or kept.
    private Map<String, String> matched(final ToolCall call,
                                        final String build,
                                        final EventSourceHeaders.Headers headers,
                                        final List<String> candidates) {
        final Object given = ToolArgs.raw(call, EventSourceForm.HEADERS_ARG);
        if (given != null) {
            if (!(given instanceof final Map<?, ?> map)) {
                throw new ToolRefusal(EventSourceForm.HEADERS_ARG + " is an object of each header to the "
                                      + "EventSource element it fills, e.g. {\"Environment\": "
                                      + "\"System/Environment\"} ({} where none fits)");
            }
            final Map<String, String> out = EventSourceForm.matched(JsonValues.mapOrEmpty(map), headers,
                    candidates);
            remember(build, EventSourceForm.HEADERS_ARG, out);
            return out;
        }
        final Map<String, Object> kept = keptChoice(build, EventSourceForm.HEADERS_ARG);
        if (kept.isEmpty() && keptChoiceOf(build, EventSourceForm.HEADERS_ARG).isEmpty()) {
            return null;
        }
        final Map<String, String> out = new LinkedHashMap<>();
        kept.forEach((header, element) -> headers.named(header).ifPresent(found ->
                out.put(found.name(), EventSourceForm.element(JsonValues.text(element)))));
        return out;
    }

    // The draft argument a System value is given as.
    private static String argumentOf(final String element) {
        return EventSourceForm.SYSTEM_NAME.equals(element)
                ? DraftTranslationMappingTool.SYSTEM_NAME_ARG
                : DraftTranslationMappingTool.ENVIRONMENT_ARG;
    }

    private Map<String, Object> keptChoice(final String build, final String argument) {
        return keptChoiceOf(build, argument).map(JsonValues::mapOrEmpty).orElse(Map.of());
    }

    private Optional<Object> keptChoiceOf(final String build, final String argument) {
        if (NullSafe.isBlankString(build)) {
            return Optional.empty();
        }
        try {
            return buildRecords.get().draftChoice(build, argument);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't read build {}'s {}: {}", build, argument, e.getMessage()));
            return Optional.empty();
        }
    }

    private void remember(final String build, final String argument, final Object value) {
        if (NullSafe.isBlankString(build)) {
            return;
        }
        try {
            buildRecords.get().rememberDraftChoice(build, argument, value);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't keep {} in build {}'s record: {}", argument, build,
                    e.getMessage()), e);
        }
    }
}
