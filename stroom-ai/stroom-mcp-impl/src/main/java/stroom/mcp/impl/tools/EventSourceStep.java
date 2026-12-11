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
import stroom.ai.impl.tools.draft.DraftMapping;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Provider;

import java.util.ArrayList;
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
/// records name no host.
final class EventSourceStep {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(EventSourceStep.class);

    /// The build record's mark that a draft returned the sample parts' headers for the agent to match
    /// ([#refuseEarlyProposal]).
    static final String HEADERS_LISTED = "event_source_headers_listed";

    // The start of DraftMapping's note asking for System/Name and Environment.
    private static final String SYSTEM_NOTE = DraftMapping.systemNote(null).substring(0, 40);

    private final Consent consent;
    private final Provider<BuildRecords> buildRecords;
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
        this.consent = consent;
        this.buildRecords = buildRecords;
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
    /// @param skipped   Elements not asked here (System/Name of a group of several source types given no name).
    /// @param mapping   The draft's mapping, its common entries changed in place.
    /// @param notes     The draft's notes, changed in place.
    /// @param result    The draft's result, given `meta_headers` and `event_source`.
    /// @return True where a note was added for the agent to act on before the save (headers to match, values to
    /// ask in the chat).
    @SuppressWarnings("checkstyle:ParameterNumber")
    boolean apply(final ToolCall call,
                  final ToolCallContext context,
                  final String build,
                  final List<Long> streamIds,
                  final EventSchema schema,
                  final Map<String, String> given,
                  final Set<String> skipped,
                  final Map<String, Object> mapping,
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
        final Map<String, EventSourceForm.Answer> kept = new LinkedHashMap<>(EventSourceForm.kept(feed
                .map(SourceTypeGroups.FeedEventSource::answers)
                .orElse(Map.of())));
        final Map<String, EventSourceForm.Answer> buildKept = EventSourceForm.kept(keptChoice(build,
                EventSourceForm.KEPT_KEY));
        kept.putAll(buildKept);
        // A System/Name or Environment given now as a value is the user's latest word for it.
        given.forEach((element, value) -> {
            if (ToolArgs.raw(call, argumentOf(element)) != null && NullSafe.isNonBlankString(value)) {
                kept.remove(element);
            }
        });
        final Map<String, EventSourceForm.Answer> chosen = EventSourceForm.choices(JsonValues.mapOrEmpty(
                ToolArgs.raw(call, EventSourceForm.CHOICES_ARG)), candidates);
        kept.putAll(chosen);
        if (!headers.headers().isEmpty() && matched == null) {
            // The agent proposes what each header fills first; the form follows on the next draft.
            result.put("meta_headers", headers.toJson());
            remember(build, HEADERS_LISTED, true);
            EventSourceForm.apply(mapping, kept);
            keep(build, buildKept, chosen);
            notes.add("The sample's parts carry stream meta headers (meta_headers) the records may not hold. "
                      + proposalAsk(candidates) + " The EventSource values are then asked in one form.");
            return true;
        }
        final EventSourceForm.Plan plan = EventSourceForm.plan(mapping, candidates, headers,
                NullSafe.map(matched), givenValues, kept, skipped);
        final Map<String, EventSourceForm.Answer> answers = new LinkedHashMap<>(plan.settled());
        final List<EventSourceForm.Row> left = new ArrayList<>(plan.rows());
        if (!left.isEmpty()) {
            final Map<String, Consent.OpenQuestion> questions = new LinkedHashMap<>();
            left.forEach(row -> questions.put(row.element(), new Consent.OpenQuestion(row.element(),
                    row.options().stream().map(EventSourceForm.Option::label).toList(), EventSourceForm.OTHER,
                    row.typedTitle())));
            final Optional<Map<String, Consent.OpenAnswer>> asked = consent.chooseAndTypeEach(call, context,
                    DraftTranslationMappingTool.NAME, EventSourceForm.INTRO, questions);
            asked.ifPresent(form -> left.removeIf(row -> {
                final Consent.OpenAnswer answer = form.get(row.element());
                final EventSourceForm.Answer written = answer == null
                        ? null
                        : EventSourceForm.answered(row, answer.chosen(), answer.typed());
                if (written != null) {
                    answers.put(row.element(), written);
                    chosen.put(row.element(), written);
                }
                return written != null;
            }));
        }
        EventSourceForm.apply(mapping, answers);
        keep(build, buildKept, chosen);
        if (!plan.fromRecords().isEmpty()) {
            notes.add("EventSource values from the records: " + String.join(", ", plan.fromRecords()) + ".");
        }
        if (!answers.isEmpty()) {
            final List<Map<String, Object>> settled = new ArrayList<>();
            answers.forEach((element, answer) -> settled.add(Map.of("element", element, "from", answer.said())));
            result.put(EventSourceForm.KEPT_KEY, settled);
        }
        if (!left.isEmpty()) {
            notes.add(EventSourceForm.chatNote(left));
            return true;
        }
        return false;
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

    // The answers given now (in the form or as event_source_choices) kept with the build, over those kept before;
    // System/Name and Environment as fixed values (or fallbacks) kept as the build's system too, as the save's guard
    // and an aggregated feed's registry read them.
    private void keep(final String build,
                      final Map<String, EventSourceForm.Answer> before,
                      final Map<String, EventSourceForm.Answer> chosen) {
        if (NullSafe.isBlankString(build) || chosen.isEmpty()) {
            return;
        }
        final Map<String, EventSourceForm.Answer> all = new LinkedHashMap<>(before);
        all.putAll(chosen);
        remember(build, EventSourceForm.KEPT_KEY, EventSourceForm.toKept(all));
        final EventSourceForm.Answer name = chosen.get(EventSourceForm.SYSTEM_NAME);
        final EventSourceForm.Answer environment = chosen.get(EventSourceForm.ENVIRONMENT);
        if ((name == null || name.value() == null) && (environment == null || environment.value() == null)) {
            return;
        }
        try {
            final Map<String, Object> system = buildRecords.get().system(build).orElse(Map.of());
            buildRecords.get().rememberSystem(build, name != null && name.value() != null
                    ? name.value()
                    : (String) system.get("system_name"), environment != null && environment.value() != null
                    ? environment.value()
                    : (String) system.get("environment"));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't keep the system in build {}'s record: {}", build,
                    e.getMessage()), e);
        }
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
