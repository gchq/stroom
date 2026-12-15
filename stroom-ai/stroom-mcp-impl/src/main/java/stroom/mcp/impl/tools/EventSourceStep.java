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
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.validation.EventSchema;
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
    /// The draft result's key holding the optional values' table where no form can be shown.
    static final String OPTIONAL_TABLE_KEY = "event_source_optional";
    /// The build record's mark of the optional values' table shown: its digest, when, and the call asking its form.
    static final String SHOWN = "event_source_shown";
    private static final String DIGEST = "digest";
    private static final String AT = "at";
    private static final String ASKED_BY = "asked_by";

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
    private EventSourceHeaders.Headers headersOf(final String build, final List<Long> streamIds) {
        return EventSourceHeaders.of(sampleStreamTexts.partHeaders(streamIds))
                .without(builds.sourceTypeHeader(build).orElse(null));
    }

    // What the agent is asked for the headers: its proposal, the candidates and how to match.
    private static String proposalAsk(final List<String> candidates) {
        return "Propose which EventSource element each fills, and draft again with " + EventSourceForm.HEADERS_ARG
               + "={\"<header>\": \"<element below EventSource>\"} ({} where none fits; one of "
               + String.join(", ", candidates) + "). " + EventSourceForm.MATCHING_HINT;
    }

    /// Settles the draft's EventSource values: asks the form, or says what is left to ask. The form asks only the
    /// required elements (decided by the user 2026-12-14); the others found are shown in a table in the chat first
    /// (the draft stopping there, `needs_showing`) and put to the user in one question of the form. The agent is first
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
        given.forEach((element, value) -> {
            if (ToolArgs.raw(call, argumentOf(element)) != null && NullSafe.isNonBlankString(value)
                && !(EventSourceForm.SYSTEM_NAME.equals(element) && EventSourceForm.isValue(kept.get(element),
                    value))) {
                kept.remove(element);
            }
        });
        final Map<String, Object> choicesGiven = JsonValues.mapOrEmpty(ToolArgs.raw(call,
                EventSourceForm.CHOICES_ARG));
        final Map<String, EventSourceForm.Answer> chosen = new LinkedHashMap<>(EventSourceForm.choices(choicesGiven,
                candidates));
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
        // The agent's suggestions: given now (checked, and kept for the build), else kept from an earlier draft.
        final Object proposalsGiven = ToolArgs.raw(call, EventSourceForm.PROPOSALS_ARG);
        final EventSourceForm.Proposals proposals;
        if (proposalsGiven != null) {
            if (!(proposalsGiven instanceof Map<?, ?>)) {
                throw new ToolRefusal(EventSourceForm.PROPOSALS_ARG + " is an object of each element to your "
                                      + "suggestions, e.g. {\"Generator\": [{\"source\": \"Acme agent\", \"why\": "
                                      + "\"...\"}]} ({} for none)");
            }
            proposals = EventSourceForm.proposals(proposalsGiven, required, candidates, headers, fill, eachNamed,
                    true);
            answers.keepProposals(build, proposalsGiven);
        } else {
            proposals = EventSourceForm.proposals(answers.proposalsKept(build), required, candidates, headers, fill,
                    eachNamed, false);
        }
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
        final boolean asksAgent = NullSafe.isNonBlankString(build) && context.userQuestions().canAsk();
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
                final List<String> wanting = wanting(rows(EventSourceForm.plan(mapping, candidates, headers,
                        Map.of(), givenValues, kept, skip, List.of(), required, EventSourceForm.SampleFill.NONE),
                        eachNamed, feed, proposals, required, candidates));
                if (!wanting.isEmpty()) {
                    answers.proposalsAsked(build, true);
                    result.put(WANTED_KEY, wanting);
                    proposalAsk = " " + proposalAsk(wanting, eachNamed != null);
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
                NullSafe.map(matched), givenValues, kept, skip, List.of(), required, fill);
        final Map<String, EventSourceForm.Answer> settled = new LinkedHashMap<>(plan.settled());
        final List<EventSourceForm.Row> rows = rows(plan, eachNamed, feed, proposals, required, candidates);
        rows.removeIf(row -> EventSourceAnswers.LEFT_OUT.equals(decided.get(row.element())));
        // Declined before, and the user has said nothing since: not asked again.
        final Set<String> declined = answers.stillDeclined(build, context);
        final List<String> notAsked = new ArrayList<>(rows.stream()
                .map(EventSourceForm.Row::element)
                .filter(declined::contains)
                .toList());
        rows.removeIf(row -> declined.contains(row.element())
                             || EventSourceForm.isPerType(row) && declined.contains(EventSourceForm.SYSTEM_NAME));

        final List<String> pending = answers.optionalPending(build);
        final List<EventSourceForm.Extra> optional = new ArrayList<>(plan.optional());
        optional.removeIf(extra -> decided.containsKey(extra.element()) || chosen.containsKey(extra.element()));
        if (!pending.isEmpty() && !choicesGiven.isEmpty()) {
            // The agent's choices after the user chose to change some (or was asked in the chat): those not named are
            // taken as proposed.
            final Map<String, String> now = new LinkedHashMap<>();
            for (final EventSourceForm.Extra extra : optional) {
                if (pending.contains(extra.element())) {
                    now.put(extra.element(), EventSourceAnswers.ACCEPTED);
                    accept(extra, settled, chosen);
                }
            }
            pending.forEach(element -> {
                if (chosen.containsKey(element)) {
                    now.put(element, EventSourceAnswers.ACCEPTED);
                }
            });
            leftOutNow.forEach(element -> now.put(element, EventSourceAnswers.LEFT_OUT));
            answers.decideOptional(build, now);
            decided.putAll(now);
            answers.optionalPending(build, List.of());
            optional.removeIf(extra -> now.containsKey(extra.element()));
        } else if (!leftOutNow.isEmpty()) {
            answers.decideOptional(build, leftOutNow.stream().collect(LinkedHashMap::new, (map, element) ->
                    map.put(element, EventSourceAnswers.LEFT_OUT), Map::putAll));
        }
        EventSourceForm.remove(mapping, leftOutOf(decided));
        final boolean awaiting = !pending.isEmpty() && choicesGiven.isEmpty();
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
            result.put(WANTED_KEY, wanting);
            notes.add(proposalAsk(wanting, eachNamed != null) + " The EventSource values are then asked in forms, "
                      + "one a group.");
            return Optional.empty();
        }

        // The optional values' table, shown in the chat before the form that asks of them.
        final String table = askOptional
                ? EventSourceForm.table(optional, headers, fill)
                : null;
        if (askOptional && asksAgent) {
            final Optional<Map<String, Object>> showing = showing(call, context, build, table, startedMs);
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
                            : 0);
            asked.declined().forEach(row -> notAsked.add(row.element()));
            left.addAll(asked.left());
            if (asked.left().stream().anyMatch(row -> EventSourceForm.SYSTEM_NAME.equals(row.element()))) {
                // System/Name left for the chat: so may each source type's own be.
                rows.stream().filter(EventSourceForm::isPerType).filter(row -> !left.contains(row))
                        .forEach(left::add);
            }
            unanswered.addAll(asked.unanswered());
            refusal = asked.refusal();
            final Optional<Map<String, String>> each = asked.namesEach(asked.answers().getOrDefault(
                    EventSourceForm.SYSTEM_NAME, kept.get(EventSourceForm.SYSTEM_NAME)));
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
                // A source type's own System/Name: each written from the source type field (decided by the user
                // 2026-12-14, the tabs replacing the typed type=name box).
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
                optionalAnswered(build, asked.optional(), optional, settled, chosen, mapping, notes);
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
            // Each source type's own System/Name beside it, a tab each.
            rows.addAll(EventSourceForm.typeRows(types, proposals.namesEach()));
        }
        return withSetQuestions(rows, proposals, required, candidates);
    }

    /// @param rows       The rows asked, changed in place.
    /// @param proposals  The agent's suggestions.
    /// @param required   The required elements.
    /// @param candidates The candidate elements.
    /// @return The rows, with a set's own question after its children's where the agent suggested values for it
    /// and its children have questions of their own (suggestions get no question of their own, decided by the user
    /// 2026-12-14).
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
            if (last >= 0) {
                rows.add(last + 1, EventSourceForm.setRow(one, candidates, List.of(), true)
                        .withProposals(proposals.of(one.element())));
            }
        }
        return rows;
    }

    // The elements left out.
    private static List<String> leftOutOf(final Map<String, String> decided) {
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

    // What the agent is asked for its suggestions: the elements, the argument, and how.
    private static String proposalAsk(final List<String> wanting, final boolean group) {
        return "Suggest values for " + String.join(", ", wanting) + ": draft again with "
               + EventSourceForm.PROPOSALS_ARG + "={\"<element>\": [{\"source\": \"<a value, field:<name> or "
               + "meta:<Header>>\", \"why\": \"<short reason>\"}]} ({} for none); a record field the draft doesn't "
               + "map may be one. They are offered in the form after the values from the data; the user chooses."
               + (wanting.contains("Device")
                ? " For Device, name the element: Device/Name for a device named rather than a host (e.g. a cloud "
                  + "service), Device/HostName for a host."
                : "") + (group && wanting.contains(EventSourceForm.SYSTEM_NAME)
                ? " For System/Name, also each source type's as one source: \"<type>=<name>, ...\"."
                : "");
    }

    // An optional value accepted: a header or value written and kept; a record field alone kept as drafted.
    private static void accept(final EventSourceForm.Extra extra,
                               final Map<String, EventSourceForm.Answer> settled,
                               final Map<String, EventSourceForm.Answer> chosen) {
        if (!extra.fromRecords()) {
            settled.put(extra.element(), extra.proposed());
            chosen.put(extra.element(), extra.proposed());
        }
    }

    // What the user said of the optional values, taken.
    @SuppressWarnings("checkstyle:ParameterNumber")
    private void optionalAnswered(final String build,
                                  final EventSourceAnswers.OptionalAnswer said,
                                  final List<EventSourceForm.Extra> optional,
                                  final Map<String, EventSourceForm.Answer> settled,
                                  final Map<String, EventSourceForm.Answer> chosen,
                                  final Map<String, Object> mapping,
                                  final List<Object> notes) {
        final Map<String, String> decided = new LinkedHashMap<>();
        switch (said.choice()) {
            case ACCEPT -> optional.forEach(extra -> {
                accept(extra, settled, chosen);
                decided.put(extra.element(), EventSourceAnswers.ACCEPTED);
            });
            case LEAVE -> {
                optional.forEach(extra -> decided.put(extra.element(), EventSourceAnswers.LEFT_OUT));
                EventSourceForm.remove(mapping, decided.keySet());
            }
            case CHANGE -> {
                answers.optionalPending(build, optional.stream().map(EventSourceForm.Extra::element).toList());
                notes.add("The user chose to change some of the optional EventSource values in the table, saying: \""
                          + said.words() + "\". Draft again with " + EventSourceForm.CHOICES_ARG + " for those they "
                          + "changed (null or \"\" to leave one out; ask them first if unclear); the others are taken "
                          + "as proposed.");
            }
            default -> {
                // No other choice.
            }
        }
        answers.decideOptional(build, decided);
    }

    // The optional values' table for the chat, where the form can't be asked yet: shown, or shown longer ago than it
    // stays in view (decided by the user 2026-12-14, as the Data names' table is shown, [WrapperChoice#showing]).
    private Optional<Map<String, Object>> showing(final ToolCall call,
                                                  final ToolCallContext context,
                                                  final String build,
                                                  final String table,
                                                  final long startedMs) {
        final String digest = Consent.reviewId(build + "\n" + table);
        final Map<String, Object> mark = keptChoice(build, SHOWN);
        final boolean same = digest.equals(mark.get(DIGEST)) && mark.get(AT) instanceof Number;
        if (same) {
            final boolean inView = Objects.equals(call.id(), mark.get(ASKED_BY))
                                   || ShownAgain.quietInChat(context, mark.get(ShownAgain.CHAT),
                    mark.get(ShownAgain.PLACE), call.id()).orElseGet(() ->
                    ShownAgain.fresh(((Number) mark.get(AT)).longValue(), startedMs));
            if (inView) {
                // The call asking the form, kept with the mark: made again with the answer, the table is in view.
                final Map<String, Object> asking = new LinkedHashMap<>(mark);
                if (call.id() != null) {
                    asking.put(ASKED_BY, call.id());
                }
                remember(build, SHOWN, asking);
                return Optional.empty();
            }
        }
        final boolean shownByChat = context.session() != null && context.session().isChat();
        final String again = DraftTranslationMappingTool.NAME + " again with the same arguments";
        final String why = same
                ? ShownAgain.late(((Number) mark.get(AT)).longValue(), startedMs)
                .map(elapsed -> ShownAgain.why(elapsed, ShownAgain.SHOWN_FRESH_MS, again, shownByChat))
                .orElse(ShownAgain.movedOn())
                : "";
        final String form = again + ": a short form asks the user the required EventSource values and whether to "
                            + "accept these.";
        final Map<String, Object> showing = new LinkedHashMap<>();
        showing.put("status", "needs_showing");
        showing.put("table", table);
        showing.put("hint", why + (shownByChat
                ? "The chat shows the user this table itself, as it is: don't repeat, restyle or describe it. "
                  + ShownAgain.callNow(form)
                : "Show the table to the user in your reply, as it is, whole (Markdown: don't shorten, restyle or "
                  + "summarise it), then, in the same turn and without waiting for a reply (the form is what asks "
                  + "the user), call " + form));
        final Map<String, Object> next = new LinkedHashMap<>();
        next.put("tool", DraftTranslationMappingTool.NAME);
        next.put("arguments", JsonValues.mapOrEmpty(AbstractBuiltInTool.argsMap(call)));
        next.put("then", "asks the user in a short form");
        showing.put("next", next);
        final Map<String, Object> marked = new LinkedHashMap<>(ShownAgain.placeOf(context));
        marked.put(DIGEST, digest);
        // Marked as late as can be, right before the result goes back.
        marked.put(AT, System.currentTimeMillis());
        remember(build, SHOWN, marked);
        return Optional.of(showing);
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
