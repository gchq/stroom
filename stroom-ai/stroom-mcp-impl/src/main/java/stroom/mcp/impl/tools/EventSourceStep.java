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
import java.util.List;
import java.util.Map;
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

    // The start of DraftMapping's note asking for System/Name and Environment.
    private static final String SYSTEM_NOTE = DraftMapping.systemNote(null).substring(0, 40);

    private final Provider<BuildRecords> buildRecords;
    private final EventSourceAnswers answers;
    private final SampleStreamTexts sampleStreamTexts;
    private final SourceTypeGroups groups;

    /// @param consent           Asks the form.
    /// @param buildRecords      Keeps the answers with the build.
    /// @param sampleStreamTexts Reads the sample parts' headers.
    /// @param groups            An aggregated feed's answers, kept in its registry.
    EventSourceStep(final Consent consent,
                    final Provider<BuildRecords> buildRecords,
                    final SampleStreamTexts sampleStreamTexts,
                    final SourceTypeGroups groups) {
        this.buildRecords = buildRecords;
        this.answers = new EventSourceAnswers(consent, buildRecords);
        this.sampleStreamTexts = sampleStreamTexts;
        this.groups = groups;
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
        final EventSourceHeaders.Headers headers = EventSourceHeaders.of(sampleStreamTexts.partHeaders(streamIds));
        if (headers.headers().isEmpty()) {
            return;
        }
        remember(build, HEADERS_LISTED, true);
        throw new ToolRefusal(EventSourceForm.HEADERS_ARG + " came before this build's draft listed the sample "
                              + "parts' stream meta headers, so it wasn't taken. The headers (meta_headers): "
                              + ToolJson.dumps(headers.toJson()) + ". " + proposalAsk(EventSourceForm.candidates(
                schema)));
    }

    // What the agent is asked for the headers: its proposal, the candidates and how to match.
    private static String proposalAsk(final List<String> candidates) {
        return "Propose which EventSource element each fills, and draft again with " + EventSourceForm.HEADERS_ARG
               + "={\"<header>\": \"<element below EventSource>\"} ({} where none fits; one of "
               + String.join(", ", candidates) + "). " + EventSourceForm.MATCHING_HINT;
    }

    /// Settles the draft's EventSource values: asks the form, or says what is left to ask.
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
    /// @return True where a note was added for the agent to act on before the save (headers to match, values to
    /// ask in the chat).
    /// @throws ToolRefusal where an answer given in the chat is refused (e.g. a record field given as a plain-value
    /// fallback).
    @SuppressWarnings("checkstyle:ParameterNumber")
    boolean apply(final ToolCall call,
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
                  final Map<String, Object> result) {
        // The draft's own asks are this step's now.
        notes.removeIf(note -> String.valueOf(note).startsWith(SYSTEM_NOTE)
                               || String.valueOf(note).startsWith(DraftMapping.NO_HOST_NOTE));
        final List<String> candidates = EventSourceForm.candidates(schema);
        final EventSourceHeaders.Headers headers = streamIds.isEmpty()
                ? EventSourceHeaders.of(List.of())
                : EventSourceHeaders.of(sampleStreamTexts.partHeaders(streamIds));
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
        // A System/Name or Environment given now as a value is the user's latest word for it.
        given.forEach((element, value) -> {
            if (ToolArgs.raw(call, argumentOf(element)) != null && NullSafe.isNonBlankString(value)) {
                kept.remove(element);
            }
        });
        final Map<String, EventSourceForm.Answer> chosen = new LinkedHashMap<>(EventSourceForm.choices(
                JsonValues.mapOrEmpty(ToolArgs.raw(call, EventSourceForm.CHOICES_ARG)), candidates));
        final EventSourceAnswers.Validator sourcesAsFallbacks = EventSourceCheck.sourcesAsFallbacks(mapping,
                headers.headers().stream().map(EventSourceHeaders.Header::name).toList());
        for (final Map.Entry<String, EventSourceForm.Answer> one : chosen.entrySet()) {
            sourcesAsFallbacks.refusal(one.getKey(), one.getValue()).ifPresent(why -> {
                throw new ToolRefusal(why);
            });
        }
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
            notes.add("The sample's parts carry stream meta headers (meta_headers) the records may not hold. "
                      + proposalAsk(candidates) + " The EventSource values are then asked in one form.");
            return true;
        }
        final Set<String> skip = new HashSet<>(skipped);
        if (!namesEach.isEmpty()) {
            skip.add(EventSourceForm.SYSTEM_NAME);
        }
        final EventSourceForm.Plan plan = EventSourceForm.plan(mapping, candidates, headers,
                NullSafe.map(matched), givenValues, kept, skip, List.of(), EventSourceForm.required(schema), fill);
        final Map<String, EventSourceForm.Answer> settled = new LinkedHashMap<>(plan.settled());
        final List<EventSourceForm.Row> rows = new ArrayList<>();
        for (final EventSourceForm.Row row : plan.rows()) {
            // A group of several source types: one name, or each source type's own.
            rows.add(eachNamed != null && EventSourceForm.SYSTEM_NAME.equals(row.element())
                    ? EventSourceForm.groupNameRow(feed.map(SourceTypeGroups.FeedEventSource::systemName)
                    .orElse(null), eachNamed.names().stream().sorted(ToolText::compare).toList())
                    : row);
        }
        // Declined before, and the user has said nothing since: not asked again.
        final Set<String> declined = answers.stillDeclined(build, context);
        final List<String> notAsked = new ArrayList<>(rows.stream()
                .map(EventSourceForm.Row::element)
                .filter(declined::contains)
                .toList());
        rows.removeIf(row -> declined.contains(row.element()));
        final List<EventSourceForm.Row> left = new ArrayList<>();
        if (!rows.isEmpty()) {
            final EventSourceAnswers.Asked asked = answers.ask(call, context, DraftTranslationMappingTool.NAME,
                    build, rows, Map.of(), EventSourceCheck.both(validator(eachNamed), sourcesAsFallbacks));
            if (asked.declined()) {
                asked.left().forEach(row -> notAsked.add(row.element()));
            } else {
                left.addAll(asked.left());
            }
            for (final Map.Entry<String, EventSourceForm.Answer> answer : asked.answers().entrySet()) {
                final Optional<Map<String, String>> each = EventSourceForm.SYSTEM_NAME.equals(answer.getKey())
                        ? EventSourceAnswers.namesEach(answer.getValue(), eachNamed)
                        : Optional.empty();
                if (each.isPresent()) {
                    namesEach = each.get();
                } else {
                    settled.put(answer.getKey(), answer.getValue());
                    chosen.put(answer.getKey(), answer.getValue());
                }
            }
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
        if (!left.isEmpty()) {
            answers.stepUnfinished(build, headers);
            notes.add(EventSourceForm.chatNote(left));
            return true;
        }
        answers.stepFinished(build);
        return false;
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
