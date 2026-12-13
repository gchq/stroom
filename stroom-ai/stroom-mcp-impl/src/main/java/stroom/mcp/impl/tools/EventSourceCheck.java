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
import stroom.ai.impl.tools.generation.DumpMode;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.util.shared.NullSafe;

import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/// build_translation_xslt's EventSource check (decided by the user 2026-12-12): every EventSource element the build's
/// schema requires a value at that the mapping leaves without one (nothing in the mapping, the record fields, the
/// headers or the answers kept with the build gives it one) or writes a placeholder at, is asked in the draft's own
/// EventSource form ([EventSourceForm], [EventSourceAnswers]), only those rows. The answers are kept with the build as
/// the draft keeps them and written into the mapping; the save then goes on (no redraft, which can lose `changes=`
/// edits). A placeholder is never saved. It replaces the save's refusal of a System/Name or Environment placeholder
/// and the Generator notes of an aggregated feed's common module.
///
/// Where step_sample found a required element empty ([EventSourceAnswers#EMPTY]; step_records and step_pipeline update
/// the finding), its fallback is asked once. A fallback row left blank is refused saying a fallback is wanted, and a
/// record field or header given for it in the chat is refused before any form (decided by the user 2026-12-13).
///
/// Where no draft of the build finished its EventSource step ([EventSourceAnswers#STEP]), the save asks the draft's
/// form first ([#finishDraftStep]). An answer that can't take effect is said, a line each, never dropped silently
/// (decided by the user 2026-12-12): one for an element already written otherwise, one for an element the site's
/// shared template writes (on the call that gives it; neither form asks such an element), and a fallback for entries
/// that keep their own default.
final class EventSourceCheck {

    private final EventSourceAnswers answers;

    /// @param consent      Asks the form.
    /// @param buildRecords Keeps the answers with the build.
    EventSourceCheck(final Consent consent, final Provider<BuildRecords> buildRecords) {
        this.answers = new EventSourceAnswers(consent, buildRecords);
    }

    /// The draft's EventSource step, where a draft of the build left it unfinished (decided by the user 2026-12-12;
    /// seen in Haiku evals 01 and 56: the draft listed the stream meta headers for the agent to match, the agent
    /// never drafted again with its proposal, so no form was shown, and it asked the user Environment and the Device
    /// itself): the draft's own form, its rows worked out as the draft's ([EventSourceForm#plan]), any header not
    /// matched to an element offered on each row (no proposal of the agent's is asked for here). Elements a site's
    /// shared template writes are not asked, as the draft doesn't ask them. The answers are kept with the build as
    /// the draft keeps them and written into the mapping; the save goes on (no redraft). The draft's loop guards
    /// hold: a declined form is kept, and not asked again until the user says something new.
    ///
    /// @param call      The save's call.
    /// @param context   Its context.
    /// @param build     The build, or null (nothing to finish).
    /// @param schema    The build's schema, or null where it can't be read.
    /// @param given     The mapping as given (for a group, before the feed's common module is split from it).
    /// @param effective The mapping as it writes the Events.
    /// @param feed      An aggregated feed's EventSource values kept in its registry, or null.
    /// @param eachNamed The scope of a group of several source types whose System/Name can be each one's, or null.
    /// @param proposals A value to propose for an element, by element (e.g. the feed's System Name), where its row
    ///                  has no option of its own.
    /// @param validator Checks an answer.
    /// @param said      What the result says of answers not used, or of rows left to ask in the chat; added to.
    /// @return The given mapping with the answers written in, to plan and generate again; empty where nothing
    /// changed.
    /// @throws ToolRefusal where the user left a value the schema requires blank, or an answer was refused twice.
    @SuppressWarnings("checkstyle:ParameterNumber")
    Optional<TranslationMapping> finishDraftStep(final ToolCall call,
                                                 final ToolCallContext context,
                                                 final String build,
                                                 final EventSchema schema,
                                                 final TranslationMapping given,
                                                 final TranslationMapping effective,
                                                 final SourceTypeGroups.FeedEventSource feed,
                                                 final SourceTypeScope eachNamed,
                                                 final Map<String, String> proposals,
                                                 final EventSourceAnswers.Validator validator,
                                                 final List<String> said) {
        final Optional<EventSourceHeaders.Headers> unfinished = answers.unfinishedStep(build);
        if (unfinished.isEmpty()) {
            return Optional.empty();
        }
        final EventSourceHeaders.Headers headers = unfinished.get();
        final List<String> candidates = EventSourceForm.candidates(schema);
        final Map<String, String> matched = answers.matched(build, headers);
        final List<EventSourceHeaders.Header> offered = headers.headers().stream()
                .filter(header -> !matched.containsKey(header.name()))
                .toList();
        // The values the user gave the draft (System/Name, Environment), and the feed's Generator, as the draft
        // takes them.
        final Map<String, Object> system = answers.system(build);
        final String systemName = JsonValues.text(system.get("system_name")).strip();
        boolean namedEach = systemName.startsWith("{");
        final Map<String, String> givenValues = new LinkedHashMap<>();
        if (!systemName.isEmpty() && !namedEach && !EventSourceForm.isPlaceholder(systemName)) {
            givenValues.put(EventSourceForm.SYSTEM_NAME, systemName);
        }
        final String environment = JsonValues.text(system.get("environment")).strip();
        if (!environment.isEmpty() && !EventSourceForm.isPlaceholder(environment)) {
            givenValues.put(EventSourceForm.ENVIRONMENT, environment);
        }
        if (feed != null && NullSafe.isNonBlankString(feed.generator())) {
            givenValues.put(EventSourceForm.GENERATOR, feed.generator());
        }
        // The feed's answers, then the build's, then those given in the chat now: each later one wins.
        final Map<String, EventSourceForm.Answer> kept = new LinkedHashMap<>(feed == null
                ? Map.of()
                : feed.settled(givenValues, eachNamed != null || namedEach));
        kept.putAll(answers.kept(build));
        final Map<String, EventSourceForm.Answer> chosen = new LinkedHashMap<>(EventSourceForm.choices(
                JsonValues.mapOrEmpty(ToolArgs.raw(call, EventSourceForm.CHOICES_ARG)), candidates));
        if (eachNamed != null && chosen.containsKey(EventSourceForm.SYSTEM_NAME)
            && EventSourceAnswers.namesEach(chosen.get(EventSourceForm.SYSTEM_NAME), eachNamed).isPresent()) {
            // Each source type's System/Name: the save's check below takes it.
            chosen.remove(EventSourceForm.SYSTEM_NAME);
            namedEach = true;
        }
        kept.putAll(chosen);
        final Map<String, Object> written = effective.toJson(DumpMode.COMPACT);
        final EventSourceForm.Plan plan = EventSourceForm.plan(written, candidates, headers, matched, givenValues,
                kept, namedEach
                        ? Set.of(EventSourceForm.SYSTEM_NAME)
                        : Set.of(), offered);
        final List<EventSourceForm.Row> rows = new ArrayList<>();
        for (final EventSourceForm.Row row : plan.rows()) {
            rows.add(eachNamed != null && EventSourceForm.SYSTEM_NAME.equals(row.element())
                    ? EventSourceForm.groupNameRow(feed == null
                    ? null
                    : feed.systemName(), eachNamed.names().stream().sorted(ToolText::compare).toList())
                    : EventSourceForm.withProposal(row, proposals.get(row.element())));
        }
        // Declined before, and the user has said nothing since: not asked again.
        final Set<String> declined = answers.stillDeclined(build, context);
        final List<String> notAsked = new ArrayList<>(rows.stream()
                .map(EventSourceForm.Row::element)
                .filter(declined::contains)
                .toList());
        rows.removeIf(row -> declined.contains(row.element()));
        final List<String> unfilled = EventSourceForm.unfilled(written, EventSourceForm.required(schema)).stream()
                .map(EventSourceForm.Required::row)
                .toList();
        final Map<String, EventSourceForm.Answer> answered = new LinkedHashMap<>(chosen);
        Map<String, String> namesEach = Map.of();
        boolean finished = true;
        final List<EventSourceForm.Row> blank = new ArrayList<>();
        List<EventSourceForm.Row> toAskInChat = List.of();
        if (!rows.isEmpty()) {
            final EventSourceAnswers.Asked asked = answers.ask(call, context, BuildTranslationXsltTool.NAME, build,
                    rows, Map.of(), both(EventSourceStep.validator(eachNamed), validator));
            if (asked.declined()) {
                asked.left().forEach(row -> notAsked.add(row.element()));
            } else if (!asked.shown()) {
                // No form: the agent asks in the chat, and the next save takes event_source_choices.
                finished = false;
                toAskInChat = asked.left();
            } else {
                blank.addAll(asked.left());
            }
            for (final Map.Entry<String, EventSourceForm.Answer> answer : asked.answers().entrySet()) {
                final Optional<Map<String, String>> each = EventSourceForm.SYSTEM_NAME.equals(answer.getKey())
                        ? EventSourceAnswers.namesEach(answer.getValue(), eachNamed)
                        : Optional.empty();
                if (each.isPresent()) {
                    namesEach = each.get();
                } else {
                    answered.put(answer.getKey(), answer.getValue());
                }
            }
        }
        answers.keep(build, answered);
        if (!namesEach.isEmpty()) {
            answers.keepNamesEach(build, namesEach);
        }
        if (finished) {
            answers.stepFinished(build);
        }
        if (!notAsked.isEmpty()) {
            said.add("The user declined to give " + String.join(", ", notAsked) + " in the EventSource form: left "
                     + "as drafted.");
        }
        if (!toAskInChat.isEmpty()) {
            // Refused where the schema requires one of them (the save's check would ask it without the headers),
            // else said.
            if (toAskInChat.stream().anyMatch(row -> unfilled.contains(row.element()))) {
                throw new ToolRefusal("Nothing was saved: the schema requires a value the user hasn't given. "
                                      + EventSourceForm.chatNote(toAskInChat));
            }
            said.add(EventSourceForm.chatNote(toAskInChat));
        }
        final List<EventSourceForm.Row> stillRequired = blank.stream()
                .filter(row -> unfilled.contains(row.element()))
                .toList();
        if (!stillRequired.isEmpty()) {
            throw leftBlank(stillRequired, Map.of());
        }
        if (!blank.isEmpty()) {
            said.add("The user gave no value for " + String.join(", ", blank.stream()
                    .map(EventSourceForm.Row::element)
                    .toList()) + " in the EventSource form: left as drafted.");
        }
        // An element the site's shared template writes takes no entry of the mapping's: not written, and said by the
        // save's check ([#settle]).
        final Map<String, EventSourceForm.Answer> writable = new LinkedHashMap<>();
        answered.forEach((element, answer) -> {
            if (EventSourceForm.writtenByTemplate(written, element).isEmpty()) {
                writable.put(element, answer);
            }
        });
        if (writable.isEmpty() && namesEach.isEmpty()) {
            return Optional.empty();
        }
        final Map<String, Object> json = JsonValues.deepCopy(given.toJson(DumpMode.COMPACT));
        EventSourceForm.apply(json, writable);
        if (!namesEach.isEmpty()) {
            SourceTypeSystemNames.apply(json, eachNamed, namesEach);
        }
        return Optional.of(TranslationMapping.parse(json));
    }

    // The refusal of a save whose form the user left rows blank in: those the schema requires a value at, and those
    // asking a fallback (decided by the user 2026-12-13: a fallback row left blank was refused as wanting a value, and
    // the agent gave a record field for it, seven times).
    private static ToolRefusal leftBlank(final List<EventSourceForm.Row> rows, final Map<String, Integer> fallbacks) {
        final List<String> required = rows.stream()
                .map(EventSourceForm.Row::element)
                .filter(element -> !fallbacks.containsKey(element))
                .toList();
        final Map<String, Integer> wanted = blankFallbacks(rows, fallbacks);
        final List<String> said = new ArrayList<>();
        if (!required.isEmpty()) {
            said.add("the user gave no value for " + String.join(", ", required) + " in the EventSource form, and "
                     + "the schema requires one; their answer in the chat goes in " + EventSourceForm.CHOICES_ARG
                     + ".");
        }
        if (!wanted.isEmpty()) {
            said.add((said.isEmpty()
                    ? "the user"
                    : "The user also") + " left the fallback blank in the EventSource form. " + fallbackNote(wanted));
        }
        return new ToolRefusal("Nothing was saved: " + String.join(" ", said));
    }

    // The refusal of a save no form could be shown for, the rows to ask in the chat: a fallback row said as one.
    private static ToolRefusal toAskInChat(final List<EventSourceForm.Row> rows,
                                           final Map<String, Integer> fallbacks) {
        final List<EventSourceForm.Row> required = rows.stream()
                .filter(row -> !fallbacks.containsKey(row.element()))
                .toList();
        final Map<String, Integer> wanted = blankFallbacks(rows, fallbacks);
        final List<String> said = new ArrayList<>();
        if (!required.isEmpty()) {
            said.add("the schema requires a value the user hasn't given. " + EventSourceForm.chatNote(required));
        }
        if (!wanted.isEmpty()) {
            said.add((said.isEmpty()
                    ? "no"
                    : "No") + " form could be shown: ask the user in the chat. " + fallbackNote(wanted));
        }
        return new ToolRefusal("Nothing was saved: " + String.join(" ", said));
    }

    // The rows asking a fallback, each with the records that left its element empty.
    private static Map<String, Integer> blankFallbacks(final List<EventSourceForm.Row> rows,
                                                       final Map<String, Integer> fallbacks) {
        final Map<String, Integer> out = new LinkedHashMap<>();
        rows.stream()
                .map(EventSourceForm.Row::element)
                .filter(fallbacks::containsKey)
                .forEach(element -> out.put(element, fallbacks.get(element)));
        return out;
    }

    // What a fallback is, and how to give one.
    private static String fallbackNote(final Map<String, Integer> fallbacks) {
        final List<String> each = new ArrayList<>();
        fallbacks.forEach((element, records) -> each.add(element + " (" + records + " stepped record"
                                                         + (records == 1
                ? ""
                : "s") + " left it empty)"));
        return "A fallback is wanted for " + String.join(", ", each) + ": the value written where the records give "
               + "none. A plain value in " + EventSourceForm.CHOICES_ARG + " is that fallback, e.g. {\""
               + fallbacks.keySet().iterator().next() + "\": \"<value>\"}.";
    }

    // The refusal of a record field or header given in the chat for an element whose fallback is wanted (decided by
    // the user 2026-12-13: it was taken as the element's answer, and the fallback row asked again, seven times).
    private static ToolRefusal sourceForFallback(final Map<String, EventSourceForm.Answer> given,
                                                 final Map<String, Integer> fallbacks) {
        final List<String> each = new ArrayList<>();
        given.forEach((element, answer) -> each.add(element + " (" + answer.said() + ")"));
        return new ToolRefusal("Nothing was saved: " + String.join(", ", each) + " in "
                               + EventSourceForm.CHOICES_ARG + " can't be the fallback: a record field or header "
                               + "doesn't fill the records where it is empty. " + fallbackNote(fallbacks));
    }

    // The line saying the user's answers for elements a site's shared template writes weren't used.
    private static String byTemplate(final String template, final List<String> elements) {
        return "The site's shared template " + template + " writes " + String.join(", ", elements.stream()
                .map(element -> "EventSource/" + element)
                .toList()) + ", so the user's answer" + (elements.size() == 1
                ? " for it wasn't"
                : "s for them weren't") + " used (no entry of the mapping is written there).";
    }

    /// Settles the save's required EventSource elements: answers kept or given in the chat written in, the rest
    /// asked.
    ///
    /// @param call      The save's call.
    /// @param context   Its context.
    /// @param build     The build, or null.
    /// @param schema    The build's schema, or null where it can't be read (nothing checked).
    /// @param given     The mapping as given (for a group, before the feed's common module is split from it).
    /// @param effective The mapping as it writes the Events (a group's with what the common module writes for it).
    /// @param module    An aggregated feed's common module, or null.
    /// @param eachNamed The scope of a group of several source types whose System/Name can be each one's, or null.
    /// @param proposals A value to propose for an element, by element (e.g. the feed's System Name).
    /// @param reasons   Why an answer kept for an element was refused, by element: asked again, with the reason.
    /// @param validator Checks an answer.
    /// @param said      What the result says of answers not used; added to.
    /// @return The given mapping with the answers written in, to plan and generate again; empty where nothing
    /// changed.
    /// @throws ToolRefusal where a value is still to come from the user: no form could be shown, the user left it
    /// blank in the form, declined it (or did before and has said nothing since), or an answer was refused twice.
    @SuppressWarnings("checkstyle:ParameterNumber")
    Optional<TranslationMapping> settle(final ToolCall call,
                                        final ToolCallContext context,
                                        final String build,
                                        final EventSchema schema,
                                        final TranslationMapping given,
                                        final TranslationMapping effective,
                                        final TranslationMapping module,
                                        final SourceTypeScope eachNamed,
                                        final Map<String, String> proposals,
                                        final Map<String, String> reasons,
                                        final EventSourceAnswers.Validator validator,
                                        final List<String> said) {
        final List<EventSourceForm.Required> required = EventSourceForm.required(schema);
        if (required.isEmpty()) {
            return Optional.empty();
        }
        final EventSourceAnswers.Validator checks = both(EventSourceStep.validator(eachNamed), validator);
        final Map<String, Object> written = effective.toJson(DumpMode.COMPACT);
        final List<EventSourceForm.Required> unfilled = EventSourceForm.unfilled(written, required);
        final List<String> recordOnly = new ArrayList<>();
        if (module != null) {
            EventSourceForm.placeholders(module.toJson(DumpMode.COMPACT), required).stream()
                    .filter(one -> !unfilled.contains(one))
                    .forEach(one -> recordOnly.add(one.row()));
        }
        // An answer kept for an element and refused (the feed's name as its Generator): asked again.
        reasons.keySet().stream().filter(element -> !recordOnly.contains(element)
                                                    && unfilled.stream().noneMatch(one -> one.row().equals(element)))
                .forEach(recordOnly::add);

        // Where step_sample found a required element empty and no fallback is kept: its fallback, asked once.
        final Map<String, Integer> fallbackWanted = fallbackWanted(build, written, required, unfilled);

        // The user's answers given in the chat: a plain value for an element whose fallback is wanted is its
        // fallback (as the form's row takes it), not an answer for the element.
        final Map<String, EventSourceForm.Answer> chosen = new LinkedHashMap<>(EventSourceForm.choices(
                JsonValues.mapOrEmpty(ToolArgs.raw(call, EventSourceForm.CHOICES_ARG)),
                EventSourceForm.candidates(schema)));
        final Map<String, EventSourceForm.Answer> sourcesForFallbacks = new LinkedHashMap<>();
        chosen.forEach((element, answer) -> {
            if (fallbackWanted.containsKey(element) && (answer.field() != null || answer.header() != null)) {
                sourcesForFallbacks.put(element, answer);
            }
        });
        if (!sourcesForFallbacks.isEmpty()) {
            // Refused before any form is shown or answer kept.
            final Map<String, Integer> wanted = new LinkedHashMap<>();
            sourcesForFallbacks.keySet().forEach(element -> wanted.put(element, fallbackWanted.get(element)));
            throw sourceForFallback(sourcesForFallbacks, wanted);
        }
        final Map<String, String> chosenFallbacks = new LinkedHashMap<>();
        chosen.forEach((element, answer) -> {
            if (fallbackWanted.containsKey(element) && answer.field() == null && answer.header() == null) {
                chosenFallbacks.put(element, answer.value());
            }
        });
        chosen.keySet().removeAll(chosenFallbacks.keySet());
        answers.keepFallbacks(build, chosenFallbacks);
        Map<String, String> namesEach = Map.of();
        for (final Map.Entry<String, EventSourceForm.Answer> one : Map.copyOf(chosen).entrySet()) {
            final Optional<String> why = checks.refusal(one.getKey(), one.getValue());
            if (why.isPresent()) {
                throw new ToolRefusal("Nothing was saved: " + why.get());
            }
            if (EventSourceForm.SYSTEM_NAME.equals(one.getKey())) {
                final Optional<Map<String, String>> each = EventSourceAnswers.namesEach(one.getValue(), eachNamed);
                if (each.isPresent()) {
                    namesEach = each.get();
                    chosen.remove(one.getKey());
                }
            }
        }
        answers.keep(build, chosen);
        if (!namesEach.isEmpty()) {
            answers.keepNamesEach(build, namesEach);
        }
        notUsed(written, chosen, unfilled, recordOnly, fallbackWanted.keySet(), said);
        // Said on the call that gives them only, not at every save after (decided by the user 2026-12-12).
        final Set<String> givenNow = new LinkedHashSet<>(chosen.keySet());
        givenNow.addAll(chosenFallbacks.keySet());
        said.addAll(byTemplate(written, givenNow));
        final Map<String, EventSourceForm.Answer> kept = kept(build);
        reasons.keySet().forEach(kept::remove);
        if (namesEach.isEmpty()) {
            namesEach = keptNamesEach(build, eachNamed);
        }

        final Map<String, EventSourceForm.Answer> toApply = new LinkedHashMap<>();
        final List<EventSourceForm.Row> rows = new ArrayList<>();
        boolean namesToApply = false;
        for (final EventSourceForm.Required one : unfilled) {
            if (EventSourceForm.SYSTEM_NAME.equals(one.row()) && !namesEach.isEmpty()) {
                namesToApply = true;
            } else if (kept.containsKey(one.row())) {
                toApply.put(one.row(), kept.get(one.row()));
            } else {
                rows.add(EventSourceForm.SYSTEM_NAME.equals(one.row()) && eachNamed != null
                        ? EventSourceForm.groupNameRow(proposals.get(one.row()), eachNamed.names().stream()
                        .sorted(ToolText::compare)
                        .toList())
                        : EventSourceForm.rowFor(one.row(), proposals.get(one.row())));
            }
        }
        for (final String element : recordOnly) {
            if (!kept.containsKey(element)) {
                rows.add(EventSourceForm.rowFor(element, proposals.get(element)));
            }
        }
        final Set<String> fallbackRows = new LinkedHashSet<>();
        fallbackWanted.forEach((element, records) -> {
            if (!chosenFallbacks.containsKey(element)) {
                fallbackRows.add(element);
                rows.add(EventSourceForm.fallbackRow(element, records));
            }
        });

        // Declined, and the user has said nothing since: refused plainly, not asked again.
        final Set<String> declined = answers.stillDeclined(build, context);
        final List<String> stillDeclined = rows.stream()
                .map(EventSourceForm.Row::element)
                .filter(declined::contains)
                .toList();
        if (!stillDeclined.isEmpty()) {
            throw new ToolRefusal(EventSourceAnswers.declinedRefusal(stillDeclined));
        }
        final Map<String, EventSourceForm.Answer> recorded = new LinkedHashMap<>();
        final Map<String, String> newFallbacks = new LinkedHashMap<>();
        if (!rows.isEmpty()) {
            final Map<String, String> askedAgain = new LinkedHashMap<>();
            reasons.forEach((element, why) -> {
                if (rows.stream().anyMatch(row -> row.element().equals(element))) {
                    askedAgain.put(element, why);
                }
            });
            final EventSourceAnswers.Asked asked = answers.ask(call, context, BuildTranslationXsltTool.NAME, build,
                    rows, askedAgain, checks);
            if (asked.declined()) {
                throw new ToolRefusal(EventSourceAnswers.declinedRefusal(asked.left().stream()
                        .map(EventSourceForm.Row::element)
                        .toList()));
            }
            if (!asked.left().isEmpty()) {
                // The form shown, the user left a row blank; else no form could be shown, the rows to ask in the
                // chat.
                final Map<String, Integer> blankFallbacks = new LinkedHashMap<>();
                fallbackRows.forEach(element -> blankFallbacks.put(element, fallbackWanted.get(element)));
                throw asked.shown()
                        ? leftBlank(asked.left(), blankFallbacks)
                        : toAskInChat(asked.left(), blankFallbacks);
            }
            for (final Map.Entry<String, EventSourceForm.Answer> one : asked.answers().entrySet()) {
                final String element = one.getKey();
                final EventSourceForm.Answer answer = one.getValue();
                final Optional<Map<String, String>> each = EventSourceForm.SYSTEM_NAME.equals(element)
                        ? EventSourceAnswers.namesEach(answer, eachNamed)
                        : Optional.empty();
                if (fallbackRows.contains(element)) {
                    newFallbacks.put(element, answer.value());
                } else if (each.isPresent()) {
                    namesEach = each.get();
                    namesToApply = true;
                    answers.keepNamesEach(build, namesEach);
                } else {
                    recorded.put(element, answer);
                    if (!recordOnly.contains(element)) {
                        toApply.put(element, answer);
                    }
                }
            }
            answers.keep(build, recorded);
            answers.keepFallbacks(build, newFallbacks);
        }

        final Map<String, String> fallbacksNow = new LinkedHashMap<>(chosenFallbacks);
        fallbacksNow.putAll(newFallbacks);
        fallbacksNotUsed(written, fallbacksNow, said);
        final Map<String, Object> json = JsonValues.deepCopy(given.toJson(DumpMode.COMPACT));
        EventSourceForm.apply(json, toApply);
        if (namesToApply) {
            SourceTypeSystemNames.apply(json, eachNamed, namesEach);
        }
        final boolean fellBack = EventSourceForm.applyFallbacks(json, answers.fallbacks(build));
        // A fallback given now is planned again too: one for an element the feed's common module writes goes into
        // the module, the given mapping having no entry of its own to hold it.
        if (toApply.isEmpty() && !namesToApply && !fellBack && recorded.isEmpty() && newFallbacks.isEmpty()
            && chosenFallbacks.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(TranslationMapping.parse(json));
    }

    // The answers given in the chat now that write nothing: for an element written otherwise already (not unfilled,
    // no placeholder, no fallback wanted), or one nothing writes (one the site's shared template writes is said by
    // byTemplate). Kept with the build, as given, and said, a line each (decided by the user 2026-12-12: say so, don't
    // write).
    private static void notUsed(final Map<String, Object> written,
                                final Map<String, EventSourceForm.Answer> chosen,
                                final List<EventSourceForm.Required> unfilled,
                                final List<String> recordOnly,
                                final Set<String> fallbackWanted,
                                final List<String> said) {
        chosen.forEach((element, answer) -> {
            if (recordOnly.contains(element) || fallbackWanted.contains(element)
                || unfilled.stream().anyMatch(one -> one.row().equals(element))
                || EventSourceForm.writes(written, element, answer)
                || EventSourceForm.writtenByTemplate(written, element).isPresent()) {
                return;
            }
            final Optional<String> as = EventSourceForm.writtenAs(written, element);
            said.add(as.isPresent()
                    ? "EventSource/" + element + " is already written as " + as.get() + ": the answer "
                      + answer.said() + " wasn't used (change it with changes=)."
                    : "Nothing in the mapping writes EventSource/" + element + ", so the answer " + answer.said()
                      + " wasn't used (add it with changes=).");
        });
    }

    /// The user's answers or fallbacks given for elements the site's shared template writes: the generator writes no
    /// entry of the mapping's there, so they are used nowhere. The draft's form and the save's never ask them; one
    /// given in the chat (`event_source_choices`) is said on the call that gives it.
    ///
    /// @param written  The mapping as it writes the Events (its `shared` calls read).
    /// @param elements The elements answered, below EventSource.
    /// @return A line a template, saying the answers for the elements it writes weren't used; none where it writes
    /// none of them.
    static List<String> byTemplate(final Map<String, Object> written, final Collection<String> elements) {
        final Map<String, List<String>> byTemplate = new LinkedHashMap<>();
        new LinkedHashSet<>(elements).forEach(element -> EventSourceForm.writtenByTemplate(written, element)
                .ifPresent(template -> byTemplate.computeIfAbsent(template, ignored -> new ArrayList<>())
                        .add(element)));
        final List<String> out = new ArrayList<>();
        byTemplate.forEach((template, each) -> out.add(byTemplate(template, each)));
        return out;
    }

    // The fallbacks given now that write nothing: for an element nothing writes, or one whose entries keep their own
    // default (one the site's shared template writes is said by byTemplate). Kept, and said, a line each.
    private static void fallbacksNotUsed(final Map<String, Object> written,
                                         final Map<String, String> fallbacks,
                                         final List<String> said) {
        fallbacks.forEach((element, fallback) -> {
            if (EventSourceForm.writtenByTemplate(written, element).isPresent()) {
                return;
            }
            if (EventSourceForm.writtenAs(written, element).isEmpty()) {
                said.add("Nothing in the mapping writes EventSource/" + element + ", so the fallback '" + fallback
                         + "' wasn't used (add it with changes=).");
                return;
            }
            EventSourceForm.keptDefault(written, element).ifPresent(kept -> said.add("EventSource/" + element
                                                                                      + " keeps its own default '"
                                                                                      + kept + "': the fallback '"
                                                                                      + fallback
                                                                                      + "' wasn't used."));
        });
    }

    /// @param schema    The build's schema, or null.
    /// @param effective The mapping as it writes the Events.
    /// @param module    An aggregated feed's common module, or null.
    /// @return The required EventSource elements still without a value, or holding a placeholder, as said to the
    /// user (`EventSource/...`).
    static List<String> stillWithout(final EventSchema schema,
                                     final TranslationMapping effective,
                                     final TranslationMapping module) {
        final List<EventSourceForm.Required> required = EventSourceForm.required(schema);
        final Set<String> out = new LinkedHashSet<>();
        EventSourceForm.unfilled(effective.toJson(DumpMode.COMPACT), required)
                .forEach(one -> out.add("EventSource/" + one.element()));
        if (module != null) {
            EventSourceForm.placeholders(module.toJson(DumpMode.COMPACT), required)
                    .forEach(one -> out.add("EventSource/" + one.element()));
        }
        return List.copyOf(out);
    }

    /// @param schema  The build's schema, or null.
    /// @param mapping A mapping.
    /// @return The required EventSource elements it writes a placeholder at, as said to the user.
    static List<String> placeholders(final EventSchema schema, final TranslationMapping mapping) {
        return EventSourceForm.placeholders(mapping.toJson(DumpMode.COMPACT), EventSourceForm.required(schema))
                .stream()
                .map(one -> "EventSource/" + one.element())
                .toList();
    }

    // The elements step_sample found empty (EventSourceAnswers.EMPTY) whose fallback is still to be given, each with
    // the records that left it so: at the first common entry reading a source at it, else its row. An element nothing
    // fills is asked as such, not a fallback.
    private Map<String, Integer> fallbackWanted(final String build,
                                                final Map<String, Object> written,
                                                final List<EventSourceForm.Required> required,
                                                final List<EventSourceForm.Required> unfilled) {
        final Map<String, String> fallbacks = answers.fallbacks(build);
        final Map<String, Integer> out = new LinkedHashMap<>();
        answers.empty(build).forEach((found, records) -> required.stream()
                .filter(one -> found.equals(one.element()) || !one.isLeaf() && found.startsWith(one.element() + "/"))
                .filter(one -> !unfilled.contains(one))
                .findFirst()
                .ifPresent(one -> {
                    final String element = found.equals(one.element())
                            ? EventSourceForm.fallbackElement(written, one)
                            : found;
                    // The site's shared template writes it: a fallback would be used nowhere, so it isn't asked.
                    if (!fallbacks.containsKey(element)
                        && EventSourceForm.writtenByTemplate(written, element).isEmpty()) {
                        out.putIfAbsent(element, records);
                    }
                }));
        return out;
    }

    /// @return The answers kept with builds.
    EventSourceAnswers answers() {
        return answers;
    }

    // The answers kept with the build, and its System/Name and Environment as given to the draft (system_name,
    // environment), where no answer is kept for them.
    private Map<String, EventSourceForm.Answer> kept(final String build) {
        final Map<String, EventSourceForm.Answer> kept = new LinkedHashMap<>(answers.kept(build));
        final Map<String, Object> system = answers.system(build);
        final String name = JsonValues.text(system.get("system_name"));
        if (!name.isBlank() && !name.strip().startsWith("{") && !EventSourceForm.isPlaceholder(name)) {
            kept.putIfAbsent(EventSourceForm.SYSTEM_NAME, new EventSourceForm.Answer(null, null, name));
        }
        final String environment = JsonValues.text(system.get("environment"));
        if (!environment.isBlank() && !EventSourceForm.isPlaceholder(environment)) {
            kept.putIfAbsent(EventSourceForm.ENVIRONMENT, new EventSourceForm.Answer(null, null, environment));
        }
        return kept;
    }

    // The build's System/Name each source type's, as given to the draft (system_name as an object of them).
    private Map<String, String> keptNamesEach(final String build, final SourceTypeScope eachNamed) {
        final String name = JsonValues.text(answers.system(build).get("system_name")).strip();
        if (eachNamed == null || !name.startsWith("{")) {
            return Map.of();
        }
        try {
            return SourceTypeSystemNames.of(ToolJson.loads(name), eachNamed);
        } catch (final RuntimeException e) {
            return Map.of();
        }
    }

    private static EventSourceAnswers.Validator both(final EventSourceAnswers.Validator first,
                                                     final EventSourceAnswers.Validator second) {
        return (element, answer) -> first.refusal(element, answer)
                .or(() -> Objects.requireNonNullElse(second, EventSourceAnswers.Validator.NONE)
                        .refusal(element, answer));
    }
}
