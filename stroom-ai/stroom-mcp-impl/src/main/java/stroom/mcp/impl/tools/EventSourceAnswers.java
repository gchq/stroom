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
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

/// The EventSource form's answers, shared by draft_translation_mapping and build_translation_xslt (decided by the user
/// 2026-12-12): one form ([EventSourceForm]) asked by either, its answers kept with the build, so an answer from
/// either settles it for both, and what stops it being asked again in a loop:
///
/// * a declined form is kept with the build, and not asked again until the user says something new in the chat
///   ([#DECLINED]);
/// * an answer refused (e.g. the feed's name as its Generator) is asked again once, the reason in the form's
///   message; refused again, the call is refused plainly and the element kept as declined;
/// * where step_sample found a required element empty ([#EMPTY]), its fallback is asked once ([#FALLBACKS]).
final class EventSourceAnswers {

    /// The build record's elements whose form the user declined, or whose answer was refused twice: each with the
    /// chat's place then (`at`, absent where it isn't known).
    static final String DECLINED = "event_source_declined";
    /// The build record's required elements step_sample found empty (step_records and step_pipeline update it): each
    /// with how many records left it so.
    static final String EMPTY = "event_source_empty";
    /// The build record's fallbacks the user gave for elements step_sample found empty: each element's value.
    static final String FALLBACKS = "event_source_fallbacks";

    /// The build record's state of the draft's EventSource step (decided by the user 2026-12-12): `done` false where
    /// a draft left it unfinished (the headers listed for the agent to match, or rows left for it to ask in the
    /// chat), with the sample parts' headers (`headers`, `parts`), so the save asks the form instead; true once the
    /// form was answered or declined, or there was nothing to ask.
    static final String STEP = "event_source_step";

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(EventSourceAnswers.class);
    private static final String AT = "at";
    private static final String DONE = "done";
    private static final String HEADERS = "headers";
    private static final String PARTS = "parts";

    private final Consent consent;
    private final Provider<BuildRecords> buildRecords;

    /// @param consent      Asks the form.
    /// @param buildRecords Keeps the answers with the build.
    EventSourceAnswers(final Consent consent, final Provider<BuildRecords> buildRecords) {
        this.consent = consent;
        this.buildRecords = buildRecords;
    }

    /// Asks the rows in the EventSource form, each answer checked: one refused is asked again once in the same call,
    /// the reason in the form's message; refused again, the call is refused.
    ///
    /// @param call      The call asking.
    /// @param context   Its context.
    /// @param action    The tool asking.
    /// @param build     The build, or null.
    /// @param rows      The rows to ask.
    /// @param reasons   Why an earlier answer to a row was refused, by element: those rows are being asked again,
    ///                  so a refusal now is the second.
    /// @param validator Checks an answer.
    /// @return The answers, the rows left unanswered, and whether a form was shown or declined.
    /// @throws ToolRefusal where an answer is refused a second time (the element kept as declined).
    Asked ask(final ToolCall call,
              final ToolCallContext context,
              final String action,
              final String build,
              final List<EventSourceForm.Row> rows,
              final Map<String, String> reasons,
              final Validator validator) {
        final Map<String, EventSourceForm.Answer> answers = new LinkedHashMap<>();
        final List<EventSourceForm.Row> left = new ArrayList<>();
        List<EventSourceForm.Row> asking = rows;
        Map<String, String> refusedBefore = NullSafe.map(reasons);
        int round = refusedBefore.isEmpty()
                ? 1
                : 2;
        while (!asking.isEmpty()) {
            final Map<String, Consent.OpenQuestion> questions = new LinkedHashMap<>();
            asking.forEach(row -> questions.put(row.element(), new Consent.OpenQuestion(row.element(),
                    row.options().stream().map(EventSourceForm.Option::label).toList(), EventSourceForm.OTHER,
                    row.typedTitle())));
            final Optional<Map<String, Consent.OpenAnswer>> form;
            try {
                form = consent.chooseAndTypeEach(call, context, action, intro(refusedBefore), questions, round);
            } catch (final Consent.Declined e) {
                declined(build, context, asking.stream().map(EventSourceForm.Row::element).toList(), null);
                left.addAll(asking);
                return new Asked(answers, left, true, true);
            }
            if (form.isEmpty()) {
                left.addAll(asking);
                return new Asked(answers, left, false, false);
            }
            final Map<String, String> refused = new LinkedHashMap<>();
            for (final EventSourceForm.Row row : asking) {
                final Consent.OpenAnswer given = form.get().get(row.element());
                final EventSourceForm.Answer answer = given == null
                        ? null
                        : EventSourceForm.answered(row, given.chosen(), given.typed());
                if (answer == null) {
                    left.add(row);
                    continue;
                }
                final Optional<String> why = validator.refusal(row.element(), answer);
                if (why.isPresent()) {
                    refused.put(row.element(), why.get());
                } else {
                    answers.put(row.element(), answer);
                }
            }
            if (refused.isEmpty()) {
                break;
            }
            if (round > 1) {
                refused.forEach((element, why) -> declined(build, context, List.of(element), why));
                throw new ToolRefusal("The user's answer was refused again: " + String.join(" ", refused.values())
                                      + " Not asked again until the user says something new; their answer in the "
                                      + "chat goes in " + EventSourceForm.CHOICES_ARG + ".");
            }
            asking = asking.stream().filter(row -> refused.containsKey(row.element())).toList();
            refusedBefore = refused;
            round++;
        }
        return new Asked(answers, left, true, false);
    }

    // The form's message, with the reasons earlier answers were refused.
    private static String intro(final Map<String, String> refused) {
        return refused.isEmpty()
                ? EventSourceForm.INTRO
                : EventSourceForm.INTRO + " Asked again: " + String.join(" ", refused.values());
    }

    /// @param build   The build, or null.
    /// @param context The call's context.
    /// @return The elements whose form the user declined (or whose answer was refused twice) and who hasn't said
    /// anything in the chat since; none outside a build.
    Set<String> stillDeclined(final String build, final ToolCallContext context) {
        final Map<String, Object> declined = choice(build, DECLINED);
        final Set<String> out = new LinkedHashSet<>();
        declined.forEach((element, what) -> {
            final Object at = JsonValues.mapOrEmpty(what).get(AT);
            if (!(at instanceof final Number place) || !context.chatPlace().userSpokeSince(place.longValue())) {
                out.add(element);
            }
        });
        return out;
    }

    /// Forgets elements declined: answered now.
    ///
    /// @param build    The build, or null.
    /// @param elements The elements.
    void undecline(final String build, final Set<String> elements) {
        final Map<String, Object> declined = new LinkedHashMap<>(choice(build, DECLINED));
        if (declined.keySet().removeAll(elements)) {
            remember(build, DECLINED, declined);
        }
    }

    // The elements declined (why: null), or whose answer was refused twice (why: the reason), kept with the chat's
    // place now.
    private void declined(final String build,
                          final ToolCallContext context,
                          final List<String> elements,
                          final String why) {
        final Map<String, Object> declined = new LinkedHashMap<>(choice(build, DECLINED));
        final OptionalLong now = context.chatPlace().now();
        for (final String element : elements) {
            final Map<String, Object> what = new LinkedHashMap<>();
            if (now.isPresent()) {
                what.put(AT, now.getAsLong());
            }
            if (why != null) {
                what.put("why", why);
            }
            declined.put(element, what);
        }
        remember(build, DECLINED, declined);
    }

    /// @param elements The elements the user declined to give.
    /// @return The save's refusal: one plain line.
    static String declinedRefusal(final List<String> elements) {
        return "Nothing was saved: the user declined to give " + String.join(", ", elements) + ", which the schema "
               + "requires; not asked again until they say something new (their answer in the chat goes in "
               + EventSourceForm.CHOICES_ARG + ").";
    }

    /// @param build The build, or null.
    /// @return Each answer kept with the build ([EventSourceForm#KEPT_KEY]).
    Map<String, EventSourceForm.Answer> kept(final String build) {
        return EventSourceForm.kept(choice(build, EventSourceForm.KEPT_KEY));
    }

    /// Keeps answers with the build, over those kept before; System/Name and Environment as fixed values (or
    /// fallbacks) also as the build's system, as the save's guard and an aggregated feed's registry read them. The
    /// elements answered are no longer declined.
    ///
    /// @param build   The build, or null.
    /// @param answers The answers given now.
    void keep(final String build, final Map<String, EventSourceForm.Answer> answers) {
        if (NullSafe.isBlankString(build) || answers.isEmpty()) {
            return;
        }
        final Map<String, EventSourceForm.Answer> all = new LinkedHashMap<>(kept(build));
        all.putAll(answers);
        remember(build, EventSourceForm.KEPT_KEY, EventSourceForm.toKept(all));
        undecline(build, answers.keySet());
        final EventSourceForm.Answer name = answers.get(EventSourceForm.SYSTEM_NAME);
        final EventSourceForm.Answer environment = answers.get(EventSourceForm.ENVIRONMENT);
        if ((name == null || name.value() == null) && (environment == null || environment.value() == null)) {
            return;
        }
        final Map<String, Object> system = system(build);
        rememberSystem(build, name != null && name.value() != null
                ? name.value()
                : (String) system.get("system_name"), environment != null && environment.value() != null
                ? environment.value()
                : (String) system.get("environment"));
    }

    /// Forgets a kept answer (one refused).
    ///
    /// @param build   The build, or null.
    /// @param element The element.
    void forget(final String build, final String element) {
        final Map<String, Object> kept = new LinkedHashMap<>(choice(build, EventSourceForm.KEPT_KEY));
        if (kept.remove(element) != null) {
            remember(build, EventSourceForm.KEPT_KEY, kept);
        }
    }

    /// Keeps a System/Name per source type as the build's system name (a JSON object of each source type's), as
    /// draft_translation_mapping's `system_name` keeps one.
    ///
    /// @param build The build, or null.
    /// @param names Each source type's name.
    void keepNamesEach(final String build, final Map<String, String> names) {
        if (NullSafe.isBlankString(build)) {
            return;
        }
        rememberSystem(build, ToolJson.dumpsSortedKeys(names), (String) system(build).get("environment"));
        undecline(build, Set.of(EventSourceForm.SYSTEM_NAME));
    }

    /// @param answer An answer to System/Name.
    /// @param scope  The build's scope, or null.
    /// @return Each source type's name, where the answer gives them (`type=name, ...`) for a group of several
    /// source types; empty for one name.
    /// @throws ToolRefusal where the names given don't fit the group ([SourceTypeSystemNames#typed]).
    static Optional<Map<String, String>> namesEach(final EventSourceForm.Answer answer, final SourceTypeScope scope) {
        if (answer.field() != null || answer.header() != null) {
            return Optional.empty();
        }
        return SourceTypeSystemNames.typed(answer.value(), scope);
    }

    /// @param build The build, or null.
    /// @return The build's System/Name and Environment as kept (`system_name`, `environment`).
    Map<String, Object> system(final String build) {
        if (NullSafe.isBlankString(build)) {
            return Map.of();
        }
        try {
            return buildRecords.get().system(build).orElse(Map.of());
        } catch (final RuntimeException e) {
            return Map.of();
        }
    }

    /// Keeps the required EventSource elements step_sample found empty (none clears them).
    ///
    /// @param build The build, or null.
    /// @param empty Each element below EventSource, with how many records left it empty.
    void keepEmpty(final String build, final Map<String, Integer> empty) {
        if (empty.isEmpty() && choice(build, EMPTY).isEmpty()) {
            return;
        }
        remember(build, EMPTY, new LinkedHashMap<>(empty));
    }

    /// @param build The build, or null.
    /// @return The required elements step_sample found empty, with how many records left each so.
    Map<String, Integer> empty(final String build) {
        final Map<String, Integer> out = new LinkedHashMap<>();
        choice(build, EMPTY).forEach((element, records) -> out.put(element, records instanceof final Number n
                ? n.intValue()
                : 0));
        return out;
    }

    /// @param build The build, or null.
    /// @return The fallbacks the user gave, by element.
    Map<String, String> fallbacks(final String build) {
        final Map<String, String> out = new LinkedHashMap<>();
        choice(build, FALLBACKS).forEach((element, value) -> out.put(element, JsonValues.text(value)));
        return out;
    }

    /// Keeps fallbacks the user gave, over those kept before.
    ///
    /// @param build     The build, or null.
    /// @param fallbacks Each element's fallback.
    void keepFallbacks(final String build, final Map<String, String> fallbacks) {
        if (fallbacks.isEmpty()) {
            return;
        }
        final Map<String, Object> all = new LinkedHashMap<>(choice(build, FALLBACKS));
        all.putAll(fallbacks);
        remember(build, FALLBACKS, all);
        undecline(build, fallbacks.keySet());
    }

    /// Keeps the draft's EventSource step as unfinished, with the sample parts' headers.
    ///
    /// @param build   The build, or null.
    /// @param headers The sample parts' headers.
    void stepUnfinished(final String build, final EventSourceHeaders.Headers headers) {
        final Map<String, Object> step = new LinkedHashMap<>();
        step.put(DONE, false);
        step.put(HEADERS, headers.toJson());
        step.put(PARTS, headers.parts());
        remember(build, STEP, step);
    }

    /// Keeps the draft's EventSource step as finished: answered, declined, or nothing to ask.
    ///
    /// @param build The build, or null.
    void stepFinished(final String build) {
        remember(build, STEP, Map.of(DONE, true));
    }

    /// @param build The build, or null.
    /// @return The sample parts' headers of the build's draft whose EventSource step was left unfinished; empty where
    /// it finished, or no draft of the build kept its state.
    Optional<EventSourceHeaders.Headers> unfinishedStep(final String build) {
        final Map<String, Object> step = choice(build, STEP);
        if (!Boolean.FALSE.equals(step.get(DONE))) {
            return Optional.empty();
        }
        return Optional.of(EventSourceHeaders.Headers.fromJson(step.get(HEADERS), step.get(PARTS)
                instanceof final Number parts
                ? parts.intValue()
                : 0));
    }

    /// @param build   The build, or null.
    /// @param headers The sample parts' headers.
    /// @return The agent's proposal of which element each header fills, kept with the build
    /// ([EventSourceForm#HEADERS_ARG]): each header the parts carry, as they spell it, to its element.
    Map<String, String> matched(final String build, final EventSourceHeaders.Headers headers) {
        final Map<String, String> out = new LinkedHashMap<>();
        choice(build, EventSourceForm.HEADERS_ARG).forEach((header, element) -> headers.named(header)
                .ifPresent(found -> out.put(found.name(), EventSourceForm.element(JsonValues.text(element)))));
        return out;
    }

    private void rememberSystem(final String build, final String name, final String environment) {
        try {
            buildRecords.get().rememberSystem(build, name, environment);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't keep the system in build {}'s record: {}", build,
                    e.getMessage()), e);
        }
    }

    private Map<String, Object> choice(final String build, final String key) {
        if (NullSafe.isBlankString(build)) {
            return Map.of();
        }
        try {
            return buildRecords.get().draftChoice(build, key).map(JsonValues::mapOrEmpty).orElse(Map.of());
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't read build {}'s {}: {}", build, key, e.getMessage()));
            return Map.of();
        }
    }

    private void remember(final String build, final String key, final Object value) {
        if (NullSafe.isBlankString(build)) {
            return;
        }
        try {
            buildRecords.get().rememberDraftChoice(build, key, value);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't keep {} in build {}'s record: {}", key, build,
                    e.getMessage()), e);
        }
    }


    // --------------------------------------------------------------------------------


    /// Checks an answer to a row.
    @FunctionalInterface
    interface Validator {

        /// Takes every answer.
        Validator NONE = (element, answer) -> Optional.empty();

        /// @param element The row's element.
        /// @param answer  The answer.
        /// @return Why it is refused, a sentence; empty where it is taken.
        Optional<String> refusal(String element, EventSourceForm.Answer answer);
    }


    /// What the form gave.
    ///
    /// @param answers  Each element's answer taken.
    /// @param left     The rows left unanswered.
    /// @param shown    False where no form could be shown (the agent asks in the chat).
    /// @param declined True where the user declined it.
    record Asked(Map<String, EventSourceForm.Answer> answers,
                 List<EventSourceForm.Row> left,
                 boolean shown,
                 boolean declined) {

    }
}
