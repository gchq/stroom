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
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolName;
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
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

/// The EventSource form's answers, shared by draft_translation_mapping and build_translation_xslt: one form
/// ([EventSourceForm]) asked by either, its answers kept with the build, so an answer from either settles it for both,
/// and what stops it being asked again in a loop:
///
/// * a declined form is kept with the build, and not asked again until the user says something new in the chat
///   ([#DECLINED]);
/// * an answer refused (e.g. the feed's name as its Generator) is asked again once, the reason in the form's
///   message; refused again, the call is refused plainly and the element kept as declined;
/// * a fallback given with a source (asked at the draft beside it) is kept with the answer and as the element's
///   fallback ([#FALLBACKS]), which the save writes again where the mapping lost it. A build's note of the elements
///   stepping found empty (`event_source_empty`, kept by earlier builds) is never read.
final class EventSourceAnswers {

    /// The build record's elements whose form the user declined, or whose answer was refused twice: each with the
    /// chat's place then (`at`, absent where it isn't known).
    static final String DECLINED = "event_source_declined";
    /// The build record's declined elements whose form was shown once more for the agent's own value of them: each
    /// element's value ([#showAgainFor]).
    static final String SHOWN_AGAIN = "event_source_shown_again";
    /// The build record's fallbacks the user gave with an element's source: each element's value.
    static final String FALLBACKS = "event_source_fallbacks";

    /// The build record's state of the draft's EventSource step: `done` false where a draft left it unfinished (the
    /// headers listed for the agent to match, or rows left for it to ask in the chat), with the sample parts' headers
    /// (`headers`, `parts`), so the save asks the form instead; true once the form was answered or declined, or there
    /// was nothing to ask.
    static final String STEP = "event_source_step";

    /// The key of the form's question of the optional values (and of its decline, kept as an element's).
    static final String OPTIONAL = "optional";
    /// The build record's mark of the optional values' table shown: its digest, when, and the call asking its form.
    static final String SHOWN = "event_source_shown";
    // The key the required values' sources table is shown under in the chat, once for the call.
    private static final String SOURCES_SHOWN = "event-source-sources";
    private static final String DIGEST = "digest";
    private static final String ASKED_BY = "asked_by";
    /// The build record's optional values the user decided on: each element's `accepted` or `left out`.
    static final String OPTIONAL_DECIDED = "event_source_optional";
    /// The build record's optional values waiting for the agent's choices.
    static final String OPTIONAL_PENDING = "event_source_optional_pending";
    // The optional values' form's key of a value's fallback question, before its element.
    private static final String FALLBACK_OF = "fallback:";
    /// The build record's mark that a draft asked the agent for suggestions.
    static final String PROPOSALS_ASKED = "event_source_proposals_asked";
    /// Whether the agent's standardised values kept were checked against the sample ([EventSourceStandard]).
    static final String STANDARD_CHECKED = "event_source_standard_checked";
    /// The build record's groups (`System`, `Generator`, `Device`) whose form of required values the user was shown
    /// (answered, declined or put aside), each with the id of the call that first showed it: an agent's
    /// [EventSourceForm#CHOICES_ARG] for their elements settles them.
    static final String ASKED = "event_source_asked";
    /// The build record's agent's [EventSourceForm#CHOICES_ARG] pre-selected in a form shown and not answered there:
    /// each element's answer, as the argument gives it.
    static final String PRESELECTED = "event_source_preselected";
    /// The build record's agent's own System/Name and Environment, given with a draft (`system_name`,
    /// `environment`) where forms can be shown and not answered by the user yet: each element's value, as the forms
    /// pre-select it. Kept so the form that asks the element later pre-selects it wherever the step goes on (a later
    /// draft not given it again, or the save finishing the step after a draft stopped before its forms).
    static final String AGENT_SYSTEM = "event_source_agent_system";
    /// The build record's mark that the user chose a name for each source type ([EventSourceForm#EACH_SOURCE_TYPE]) in
    /// the System form and put the form of each one's name aside: the next forms ask the names, not System/Name again.
    static final String NAMES_EACH_CHOSEN = "event_source_names_each_chosen";
    /// The build record's mark of the call asking the EventSource forms, its id (`call`), kept while it is stopped for
    /// a form (in Stroom AI's chat, made again with each form's answer), so the call made again is known
    /// ([#madeAgain]). Forgotten once a call asks every form without stopping. The forms carry no "n of m": a choice
    /// can add a form (a name for each source type), so the count would change as the user went (e.g. "1 of 4" then
    /// "3 of 5").
    static final String ASKING_CALL = "event_source_call";
    /// An optional value accepted.
    static final String ACCEPTED = "accepted";
    /// An optional value left out.
    static final String LEFT_OUT = "left out";

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(EventSourceAnswers.class);
    private static final String AT = "at";
    private static final String DONE = "done";
    private static final String HEADERS = "headers";
    private static final String PARTS = "parts";
    private static final String CALL = "call";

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
        return ask(call, context, action, build, rows, reasons, validator, 0, null);
    }

    /// As [#ask(ToolCall, ToolCallContext, String, String, List, Map, Validator)], one form a group: the rows of each
    /// element directly below EventSource (System, Generator, Device), in the rows' order, one after another in the
    /// call, then a last form of the optional values shown in the chat's table (accept all, leave them all out, or
    /// change some, typed). A group's System/Name, given rows of each source type's ([EventSourceForm#typeRows]),
    /// offers [EventSourceForm#EACH_SOURCE_TYPE]; chosen, each source type's name is asked in a form of its own right
    /// after the System form. A declined form leaves only its group unanswered (kept as declined) and the next forms
    /// are still shown; an answer refused is asked again once in its group's form, refused again its rows are kept as
    /// declined and the call is refused once every form was shown.
    ///
    /// @param call      The call asking.
    /// @param context   Its context.
    /// @param action    The tool asking.
    /// @param build     The build, or null.
    /// @param rows      The rows to ask.
    /// @param reasons   Why an earlier answer to a row was refused, by element.
    /// @param validator Checks an answer.
    /// @param optional  How many optional values the table shows: 0 for no such form.
    /// @param table     The optional values' table, or null: in Stroom AI's chat, shown there right above their form,
    ///                  in this call; elsewhere [#showing] gave it back first.
    /// @return The answers (each by the element it is written at), the rows left unanswered or declined, the names
    /// typed for each source type, and what the user said of the optional values.
    @SuppressWarnings("checkstyle:ParameterNumber")
    Asked ask(final ToolCall call,
              final ToolCallContext context,
              final String action,
              final String build,
              final List<EventSourceForm.Row> rows,
              final Map<String, String> reasons,
              final Validator validator,
              final int optional,
              final String table) {
        return ask(call, context, action, build, rows, reasons, validator, optional, table, Map.of());
    }

    /// As [#ask(ToolCall, ToolCallContext, String, String, List, Map, Validator, int, String)], the optional values'
    /// form also asking a fallback for each value whose source some parts or records lack: a value typed, written where
    /// the source is missing, or none (the element left out there, as before).
    ///
    /// @param call         The call asking.
    /// @param context      Its context.
    /// @param action       The tool asking.
    /// @param build        The build, or null.
    /// @param rows         The rows to ask.
    /// @param reasons      Why an earlier answer to a row was refused, by element.
    /// @param validator    Checks an answer.
    /// @param optional     How many optional values the table shows: 0 for no such form.
    /// @param table        The optional values' table, or null.
    /// @param optionalFallbacks Each optional value whose source some parts or records lack, by element, with its
    ///                          fallback box's placeholder ([EventSourceForm#optionalFallbacks]).
    /// @return As [#ask(ToolCall, ToolCallContext, String, String, List, Map, Validator, int, String)] does, with the
    /// fallbacks typed.
    @SuppressWarnings("checkstyle:ParameterNumber")
    Asked ask(final ToolCall call,
              final ToolCallContext context,
              final String action,
              final String build,
              final List<EventSourceForm.Row> rows,
              final Map<String, String> reasons,
              final Validator validator,
              final int optional,
              final String table,
              final Map<String, String> optionalFallbacks) {
        final Map<String, List<EventSourceForm.Row>> groups = new LinkedHashMap<>();
        rows.forEach(row -> groups.computeIfAbsent(EventSourceForm.group(row.element()), ignored -> new ArrayList<>())
                .add(row));
        markCall(call, build);
        if (context.userQuestions().canShow() && !groups.isEmpty()) {
            // What the sample shows of the required values' sources, right above their first form (the form's wording
            // kept short, the evidence in the chat before the form).
            // Once for the call, as its forms go by: the chat makes it again with each form's answer.
            EventSourceForm.sourcesTable(rows).ifPresent(sources -> context.userQuestions().show(call.name(),
                    call.id(), SOURCES_SHOWN, sources));
        }
        final Asking asking = new Asking();
        for (final Map.Entry<String, List<EventSourceForm.Row>> group : groups.entrySet()) {
            if (!asking.shown || asking.cancelled) {
                asking.left.addAll(group.getValue());
                if (asking.cancelled) {
                    asking.unanswered.add(group.getKey());
                }
                continue;
            }
            final Set<String> before = new LinkedHashSet<>(asking.answers.keySet());
            askGroup(call, context, action, build, group.getKey(), group.getValue(), reasons, validator, asking);
            if (asking.shown) {
                markAsked(call, build, group.getKey());
            }
            if (asking.cancelled) {
                asking.unanswered.add(group.getKey());
                continue;
            }
            // Kept as soon as its form is submitted: a later form put aside loses none of it.
            final Map<String, EventSourceForm.Answer> given = new LinkedHashMap<>(asking.answers);
            given.keySet().removeAll(before);
            keepSubmitted(build, given, asking);
            if (asking.namesEach != null) {
                // A name for each source type chosen: each one's asked next.
                askNamesEach(call, context, action, build, asking);
                if (asking.cancelled) {
                    asking.unanswered.add(EventSourceForm.NAMES_EACH);
                }
            }
        }
        OptionalAnswer optionalAnswer = null;
        if (optional > 0 && asking.cancelled) {
            asking.unanswered.add("Optional values");
        } else if (optional > 0 && asking.shown) {
            final Map<String, Consent.OpenQuestion> questions = new LinkedHashMap<>();
            questions.put(OPTIONAL, new Consent.OpenQuestion("Optional values", EventSourceForm.optionalOptions(
                    optional), EventSourceForm.CHANGE_SOME, EventSourceForm.CHANGE_TITLE, Map.of(), List.of(),
                    EventSourceForm.optionalDescription(optional), null).withPlaceholder(FormPlaceholders.of(null,
                    "what to change in the table above")));
            // A source some parts or records lack: a fallback for it, or none.
            optionalFallbacks.forEach((element, placeholder) -> questions.put(FALLBACK_OF + element,
                    fallbackQuestion(element).withPlaceholder(placeholder)));
            if (table != null) {
                ShownAgain.shownInChat(call, context.formTitled(EventSourceForm.OPTIONAL_FORM_TITLE), table);
            }
            optionalAnswer = askOptional(call, context.formTitled(EventSourceForm.OPTIONAL_FORM_TITLE), action, build,
                    EventSourceForm.OPTIONAL_INTRO, questions, asking);
        }
        // Every form answered, declined or put aside in this call: the next call is a call of its own.
        forgetCall(build);
        return new Asked(asking.answers, asking.left, asking.shown, asking.declined, asking.perType, optionalAnswer,
                Set.copyOf(asking.leftOut), asking.refusal(), List.copyOf(asking.unanswered));
    }

    // A group's answers kept with the build as soon as its form is submitted, with what it left out.
    private void keepSubmitted(final String build,
                               final Map<String, EventSourceForm.Answer> given,
                               final Asking asking) {
        keep(build, given);
        if (!asking.leftOut.isEmpty()) {
            decideOptional(build, asking.leftOut.stream().collect(LinkedHashMap::new, (map, element) ->
                    map.put(element, LEFT_OUT), Map::putAll));
        }
    }

    // One group's form, its answers added to what the forms gave: a group's System/Name offering a name for each
    // source type where rows of each one's are among the rows (their form asked after it, [#askNamesEach]), or, where
    // the user chose that before and put the names' form aside ([#NAMES_EACH_CHOSEN]), not asked again.
    @SuppressWarnings({"checkstyle:ParameterNumber", "checkstyle:MethodLength"})
    private void askGroup(final ToolCall call,
                          final ToolCallContext context,
                          final String action,
                          final String build,
                          final String group,
                          final List<EventSourceForm.Row> rows,
                          final Map<String, String> reasons,
                          final Validator validator,
                          final Asking asking) {
        final List<EventSourceForm.Row> typeRows = rows.stream().filter(EventSourceForm::isPerType).toList();
        final EventSourceForm.Row nameRow = rows.stream()
                .filter(row -> EventSourceForm.SYSTEM_NAME.equals(row.element()))
                .findFirst()
                .orElse(null);
        final boolean offersEach = !typeRows.isEmpty() && nameRow != null;
        final boolean chosenBefore = offersEach && Boolean.TRUE.equals(rawChoice(build, NAMES_EACH_CHOSEN));
        List<EventSourceForm.Row> askingNow = rows.stream()
                .filter(row -> !EventSourceForm.isPerType(row))
                .filter(row -> !(chosenBefore && row == nameRow))
                .map(row -> offersEach && row == nameRow
                        ? EventSourceForm.withEachSourceType(row, typeRows)
                        : row)
                .toList();
        if (chosenBefore) {
            asking.namesEach = new NamesEach(nameRow, typeRows);
        }
        if (askingNow.isEmpty()) {
            return;
        }
        final Map<String, String> earlier = new LinkedHashMap<>();
        NullSafe.map(reasons).forEach((element, why) -> {
            if (rows.stream().anyMatch(row -> row.element().equals(element))) {
                earlier.put(element, why);
            }
        });
        Map<String, String> refusedBefore = earlier;
        int round = refusedBefore.isEmpty()
                ? 1
                : 2;
        while (!askingNow.isEmpty()) {
            final Map<String, Consent.OpenQuestion> questions = new LinkedHashMap<>();
            askingNow.forEach(row -> questions.put(row.element(), question(row)));
            final Optional<Map<String, Consent.OpenAnswer>> form;
            try {
                form = consent.chooseAndTypeEach(call, context.formTitled(EventSourceForm.title(group)), action,
                        intro(group, setsOf(askingNow), refusedBefore), questions,
                        round);
            } catch (final Consent.Declined e) {
                declined(build, context, askingNow.stream().map(EventSourceForm.Row::element).toList(), null);
                asking.declined.addAll(askingNow);
                asking.namesEach = null;
                return;
            } catch (final Consent.Cancelled e) {
                // Put aside (a message in the chat): not declined, so asked again on the next call.
                asking.cancelled = true;
                asking.left.addAll(askingNow);
                asking.namesEach = null;
                return;
            }
            if (form.isEmpty()) {
                asking.left.addAll(askingNow);
                if (offersEach) {
                    // No form: each source type's name may be given in the chat with System/Name.
                    asking.left.addAll(typeRows);
                }
                asking.shown = false;
                asking.namesEach = null;
                return;
            }
            final Map<String, String> refused = new LinkedHashMap<>();
            final Set<String> leftOut = new LinkedHashSet<>();
            for (final EventSourceForm.Row row : askingNow) {
                final Consent.OpenAnswer given = form.get().get(row.element());
                // An option needing typed text chosen with none typed (a client not checking the box): refused at once
                // with the reason, as any other answer refused.
                final Optional<String> blank = nothingTyped(row.other(), given);
                if (blank.isPresent()) {
                    refused.put(row.element(), row.element() + ": " + blank.get());
                    continue;
                }
                // A required value's source some parts or records lack, chosen with no fallback typed: refused
                // likewise.
                final Optional<String> noFallback = fallbackMissing(row, given);
                if (noFallback.isPresent()) {
                    refused.put(row.element(), noFallback.get());
                    continue;
                }
                if (offersEach && row.element().equals(nameRow.element()) && given != null
                    && EventSourceForm.EACH_SOURCE_TYPE.equals(given.chosen())) {
                    // Each source type's name asked in the next form; the choice kept at once, so the System form
                    // changed on the call made again (its other answers kept) asks the names alone.
                    asking.namesEach = new NamesEach(nameRow, typeRows);
                    namesEachChosen(build, true);
                    continue;
                }
                if (given != null && Consent.LEAVE_OUT.equals(given.chosen())) {
                    leftOut.add(row.element());
                    continue;
                }
                final EventSourceForm.Answer answer = given == null
                        ? null
                        : EventSourceForm.answered(row, given.chosen(), given.typed());
                if (answer == null) {
                    asking.left.add(row);
                    continue;
                }
                final String at = row.at(given.chosen(), given.target());
                final Optional<String> why = validator.refusal(at, answer);
                if (why.isPresent()) {
                    refused.put(row.element(), why.get());
                } else {
                    asking.answers.put(at, answer);
                }
            }
            // A set every question of which was left out: the schema needs one of its values, so asked again, the
            // reason said.
            final Map<String, List<String>> bySet = new LinkedHashMap<>();
            askingNow.stream().filter(row -> row.set() != null).forEach(row -> bySet.computeIfAbsent(row.set(),
                    ignored -> new ArrayList<>()).add(row.element()));
            bySet.forEach((set, elements) -> {
                final boolean answeredBefore = asking.answers.keySet().stream()
                        .anyMatch(element -> element.equals(set) || element.startsWith(set + "/"));
                if (!answeredBefore && leftOut.containsAll(elements)) {
                    elements.forEach(element -> refused.put(element, set + ": at least one of its values is "
                                                                     + "required, so not every " + set + " question "
                                                                     + "can be left out."));
                }
            });
            leftOut.stream().filter(element -> !refused.containsKey(element)).forEach(asking.leftOut::add);
            if (refused.isEmpty()) {
                return;
            }
            if (round > 1) {
                // Refused again: kept as declined, the call refused once every form was shown.
                refused.forEach((element, why) -> declined(build, context, List.of(element), why));
                asking.refused.addAll(refused.values());
                asking.declined.addAll(askingNow.stream().filter(row -> refused.containsKey(row.element()))
                        .toList());
                return;
            }
            askingNow = askingNow.stream().filter(row -> refused.containsKey(row.element())).toList();
            refusedBefore = refused;
            round++;
        }
    }

    // The form of each source type's System/Name, asked where a name for each was chosen in the System form: a question
    // each, the agent's suggestion or another value, typed. Every name given, they are kept as the build's System/Name
    // per source type. Declined (or a blank name given twice), System/Name is kept as declined, as declining its row
    // is; put aside, the choice is kept so the next call asks the names alone.
    private void askNamesEach(final ToolCall call,
                              final ToolCallContext context,
                              final String action,
                              final String build,
                              final Asking asking) {
        final NamesEach each = asking.namesEach;
        asking.namesEach = null;
        List<EventSourceForm.Row> askingNow = each.typeRows();
        final Map<String, String> names = new LinkedHashMap<>();
        String refusedBefore = null;
        for (int round = 1; ; round++) {
            final Map<String, Consent.OpenQuestion> questions = new LinkedHashMap<>();
            askingNow.forEach(row -> questions.put(row.element(), question(row)));
            final String intro = EventSourceForm.NAMES_EACH_INTRO;
            final Optional<Map<String, Consent.OpenAnswer>> form;
            try {
                form = consent.chooseAndTypeEach(call, context.formTitled(EventSourceForm.title(
                        EventSourceForm.NAMES_EACH)), action, refusedBefore == null
                        ? intro
                        : intro + " Asked again: " + refusedBefore, questions, round);
            } catch (final Consent.Declined e) {
                namesEachChosen(build, false);
                declined(build, context, List.of(EventSourceForm.SYSTEM_NAME), null);
                asking.declined.add(each.nameRow());
                return;
            } catch (final Consent.Cancelled e) {
                namesEachChosen(build, true);
                asking.cancelled = true;
                asking.left.add(each.nameRow());
                asking.left.addAll(each.typeRows());
                return;
            }
            if (form.isEmpty()) {
                asking.left.add(each.nameRow());
                asking.left.addAll(each.typeRows());
                asking.shown = false;
                return;
            }
            final Map<String, String> refused = new LinkedHashMap<>();
            for (final EventSourceForm.Row row : askingNow) {
                final Consent.OpenAnswer given = form.get().get(row.element());
                final Optional<String> blank = nothingTyped(row.other(), given);
                final Optional<String> name = blank.isPresent()
                        ? Optional.empty()
                        : nameGiven(row, given);
                if (name.isPresent()) {
                    names.put(EventSourceForm.typeOf(row), name.get());
                } else {
                    refused.put(row.element(), row.element() + ": " + blank.orElse("no name was given."));
                }
            }
            if (refused.isEmpty()) {
                // In the group's order, whichever round gave each.
                final Map<String, String> ordered = new LinkedHashMap<>();
                each.typeRows().forEach(row -> ordered.put(EventSourceForm.typeOf(row),
                        names.get(EventSourceForm.typeOf(row))));
                asking.perType.putAll(ordered);
                namesEachChosen(build, false);
                keepNamesEach(build, ordered);
                return;
            }
            final String why = String.join(" ", refused.values());
            if (round > 1) {
                // Refused again: System/Name kept as declined, the call refused once every form was shown.
                namesEachChosen(build, false);
                declined(build, context, List.of(EventSourceForm.SYSTEM_NAME), why);
                asking.refused.add(why);
                asking.declined.add(each.nameRow());
                return;
            }
            askingNow = askingNow.stream().filter(row -> refused.containsKey(row.element())).toList();
            refusedBefore = why;
        }
    }

    // Keeps (or forgets) that a name for each source type was chosen with its names still to give.
    private void namesEachChosen(final String build, final boolean chosen) {
        if (chosen || Boolean.TRUE.equals(rawChoice(build, NAMES_EACH_CHOSEN))) {
            remember(build, NAMES_EACH_CHOSEN, chosen);
        }
    }

    // The optional values' form, its answer: one choosing to change some with nothing typed is asked again once in the
    // same call, the reason said; given so again, kept as declined and the call refused. Null where nothing was said.
    @SuppressWarnings("checkstyle:ParameterNumber")
    private OptionalAnswer askOptional(final ToolCall call,
                                       final ToolCallContext context,
                                       final String action,
                                       final String build,
                                       final String intro,
                                       final Map<String, Consent.OpenQuestion> questions,
                                       final Asking asking) {
        String asked = intro;
        for (int round = 1; ; round++) {
            final Optional<Map<String, Consent.OpenAnswer>> form;
            try {
                form = consent.chooseAndTypeEach(call, context, action, asked, questions, round);
            } catch (final Consent.Declined e) {
                declined(build, context, List.of(OPTIONAL), null);
                return null;
            } catch (final Consent.Cancelled e) {
                asking.cancelled = true;
                asking.unanswered.add("Optional values");
                return null;
            }
            if (form.isEmpty()) {
                asking.shown = false;
                return null;
            }
            final Consent.OpenAnswer given = form.get().get(OPTIONAL);
            final Optional<String> blank = nothingTyped(EventSourceForm.CHANGE_SOME, given);
            if (blank.isEmpty()) {
                return optionalAnswer(given, form.get());
            }
            if (round > 1) {
                declined(build, context, List.of(OPTIONAL), blank.get());
                asking.refused.add(blank.get());
                return null;
            }
            asked = intro + " Asked again: " + blank.get();
        }
    }

    // Why an answer is refused where it chose the option needing typed text (e.g. EventSourceForm.OTHER) with nothing
    // typed, e.g. `'Another value' was chosen, but nothing was typed.`; else empty.
    private static Optional<String> nothingTyped(final String needing, final Consent.OpenAnswer given) {
        if (given == null || needing == null || !needing.equals(given.chosen())
            || NullSafe.isNonBlankString(given.typed())) {
            return Optional.empty();
        }
        return Optional.of("'" + needing + "' was chosen, but nothing was typed.");
    }

    // Why an answer is refused where it chose an option whose fallback is needed (EventSourceForm.Row#fallbacksNeeded)
    // with none typed, e.g. `System/Environment: 'Header 'Environment': ...' leaves 1 part without a value: type one
    // for them.`; else empty.
    private static Optional<String> fallbackMissing(final EventSourceForm.Row row, final Consent.OpenAnswer given) {
        if (given == null || NullSafe.isNonBlankString(given.typed())) {
            return Optional.empty();
        }
        final String lacking = row.fallbacksNeeded().get(given.chosen());
        return lacking == null
                ? Optional.empty()
                : Optional.of(row.at(given.chosen()) + ": '" + given.chosen() + "' " + lacking + ": type one for "
                              + "them.");
    }

    // The name a source type's System/Name question gave: the suggestion chosen, or the name typed; empty for none.
    private static Optional<String> nameGiven(final EventSourceForm.Row row, final Consent.OpenAnswer given) {
        final EventSourceForm.Answer answer = given == null
                ? null
                : EventSourceForm.answered(row, given.chosen(), given.typed());
        return answer == null || NullSafe.isBlankString(answer.value())
                ? Optional.empty()
                : Optional.of(answer.value().strip());
    }

    // A row as the form asks it: a short tab label, the fuller question, each option's note, the options whose typed
    // text is their fallback, and for a set's own question which of its values a typed one is.
    private static Consent.OpenQuestion question(final EventSourceForm.Row row) {
        final Map<String, Consent.OptionNote> notes = new LinkedHashMap<>();
        final Map<String, String> needed = row.fallbacksNeeded();
        row.options().forEach(option -> {
            if (option.why() != null || option.source() != null || option.value() != null
                || needed.containsKey(option.label())) {
                // A required value's source some parts or records lack: its fallback needed, so the form requires the
                // typed box for it.
                notes.put(option.label(), new Consent.OptionNote(option.why(), option.source(), option.value(),
                        needed.containsKey(option.label())));
            }
        });
        return new Consent.OpenQuestion(EventSourceForm.title(row),
                row.options().stream().map(EventSourceForm.Option::label).toList(), row.other(),
                row.typedTitle(), notes, row.revealing(), EventSourceForm.description(row), row.set(),
                EventSourceForm.targets(row)).withPlaceholder(EventSourceForm.placeholder(row));
    }

    // What the user said of the optional values, with the fallbacks typed; null where nothing.
    private static OptionalAnswer optionalAnswer(final Consent.OpenAnswer given,
                                                 final Map<String, Consent.OpenAnswer> form) {
        if (given == null) {
            return null;
        }
        // A fallback chosen with nothing typed is none: the element left out where its source is missing.
        final Map<String, String> fallbacks = new LinkedHashMap<>();
        form.forEach((key, answer) -> {
            if (key.startsWith(FALLBACK_OF) && answer != null
                && EventSourceForm.TYPE_FALLBACK.equals(answer.chosen()) && NullSafe.isNonBlankString(answer.typed())) {
                fallbacks.put(key.substring(FALLBACK_OF.length()), answer.typed().strip());
            }
        });
        if (EventSourceForm.LEAVE_ALL.equals(given.chosen())) {
            return new OptionalAnswer(OptionalChoice.LEAVE, null, Map.of());
        }
        if (EventSourceForm.CHANGE_SOME.equals(given.chosen()) || NullSafe.isNonBlankString(given.typed())) {
            return NullSafe.isBlankString(given.typed())
                    ? null
                    : new OptionalAnswer(OptionalChoice.CHANGE, given.typed(), fallbacks);
        }
        return new OptionalAnswer(OptionalChoice.ACCEPT, null, fallbacks);
    }

    // An optional value's fallback question: none, the default, or a value typed; what its source lacks is said in the
    // table shown first.
    private static Consent.OpenQuestion fallbackQuestion(final String element) {
        return new Consent.OpenQuestion(element, List.of(EventSourceForm.NO_FALLBACK), EventSourceForm.TYPE_FALLBACK,
                EventSourceForm.FALLBACK_TYPED_TITLE, Map.of(), List.of(), "What to write where its source is "
                                                                           + "missing (see the table above). With no "
                                                                           + "value, it is left out there.", null);
    }

    /// @param build The build, or null.
    /// @return The agent's suggestions kept with the build ([EventSourceForm#PROPOSALS_ARG]), as given; null where
    /// none were given.
    Object proposalsKept(final String build) {
        return rawChoice(build, EventSourceForm.PROPOSALS_ARG);
    }

    /// Keeps the agent's suggestions with the build, as given.
    ///
    /// @param build The build, or null.
    /// @param given The argument.
    void keepProposals(final String build, final Object given) {
        remember(build, EventSourceForm.PROPOSALS_ARG, given);
    }

    /// @param build The build, or null.
    /// @return The agent's standardised values ([EventSourceStandard#ARG]) kept with the build, or null.
    Object standardKept(final String build) {
        return rawChoice(build, EventSourceStandard.ARG);
    }

    /// Keeps the agent's standardised values with the build, unchecked against the sample until the forms' rows
    /// are worked out ([#standardChecked]).
    ///
    /// @param build The build, or null.
    /// @param given The argument as given; an empty object forgets them.
    void keepStandard(final String build, final Object given) {
        remember(build, EventSourceStandard.ARG, given);
        remember(build, STANDARD_CHECKED, false);
    }

    /// @param build The build, or null.
    /// @return True where the standardised values kept were checked against the sample's values.
    boolean standardChecked(final String build) {
        return Boolean.TRUE.equals(rawChoice(build, STANDARD_CHECKED));
    }

    /// @param build The build, or null.
    void standardChecked(final String build, final boolean checked) {
        remember(build, STANDARD_CHECKED, checked);
    }

    /// @param build The build, or null.
    /// @return True where a draft of the build asked the agent for suggestions already (asked once a build).
    boolean proposalsAsked(final String build) {
        return Boolean.TRUE.equals(rawChoice(build, PROPOSALS_ASKED));
    }

    /// Marks the agent asked for suggestions for the build.
    ///
    /// @param build The build, or null.
    void proposalsAsked(final String build, final boolean asked) {
        remember(build, PROPOSALS_ASKED, asked);
    }

    /// The agent's choices ([EventSourceForm#CHOICES_ARG]) not settled, where forms can be shown (otherwise the agent's
    /// own choices, given before any form, would settle System, Generator and Device unasked): those for a required
    /// element whose group's form the user hasn't been shown for the build ([#ASKED]), or the same answer as was
    /// pre-selected in a form shown and not answered there ([#PRESELECTED], the agent calling again with the same
    /// arguments). They are pre-selected in the forms instead, for the user to confirm or change. An optional value
    /// waiting for the agent's choices is never among them.
    ///
    /// @param call     The call.
    /// @param build    The build, or null.
    /// @param chosen   The agent's choices, by element.
    /// @param required The required elements the agent may suggest values for ([EventSourceForm#proposable]).
    /// @return The choices not settled, by element: on a call made again after it stopped for a form
    /// ([#madeAgain]), every one for a required element.
    Map<String, EventSourceForm.Answer> unasked(final ToolCall call,
                                                final String build,
                                                final Map<String, EventSourceForm.Answer> chosen,
                                                final List<String> required) {
        // The call made again with a form's answer (Stroom AI's chat): the forms first shown in it are not yet "shown"
        // to the agent, which gave its choices before them (otherwise the agent's choice would settle the element on
        // the call made again, over the user's answer to its form). Those shown in an earlier call still are, as on the
        // call's first pass (otherwise a choice settled there is asked again on the next).
        final boolean madeAgain = madeAgain(call, build);
        final Set<String> asked = new LinkedHashSet<>();
        choice(build, ASKED).forEach((group, by) -> {
            if (!madeAgain || !Objects.equals(call.id(), JsonValues.text(by))) {
                asked.add(group);
            }
        });
        final Map<String, Object> preselected = choice(build, PRESELECTED);
        final List<String> pending = optionalPending(build);
        final Map<String, EventSourceForm.Answer> out = new LinkedHashMap<>();
        chosen.forEach((element, answer) -> {
            if (required.contains(element) && !pending.contains(element)
                && (!asked.contains(EventSourceForm.group(element))
                    || answer.text().equals(JsonValues.text(preselected.get(element))))) {
                out.put(element, answer);
            }
        });
        return out;
    }

    /// Keeps the agent's choices pre-selected in the forms shown and not answered there ([#PRESELECTED]); those
    /// answered now are forgotten.
    ///
    /// @param build    The build, or null.
    /// @param shown    The choices pre-selected, by element.
    /// @param answered The elements the user answered now.
    void preselected(final String build,
                     final Map<String, EventSourceForm.Answer> shown,
                     final Set<String> answered) {
        final Map<String, Object> before = choice(build, PRESELECTED);
        final Map<String, Object> all = new LinkedHashMap<>(before);
        shown.forEach((element, answer) -> all.put(element, answer.text()));
        all.keySet().removeAll(answered);
        if (!all.equals(before)) {
            remember(build, PRESELECTED, all);
        }
    }

    /// @param build The build, or null.
    /// @return The agent's own System/Name and Environment kept for the build ([#AGENT_SYSTEM]), by element, as the
    /// forms pre-select them; none without a build.
    Map<String, EventSourceForm.Answer> agentSystem(final String build) {
        final Map<String, EventSourceForm.Answer> out = new LinkedHashMap<>();
        choice(build, AGENT_SYSTEM).forEach((element, value) -> {
            final String text = JsonValues.text(value);
            if (!text.isBlank()) {
                out.put(element, new EventSourceForm.Answer(null, null, text));
            }
        });
        return out;
    }

    /// Keeps the agent's own System/Name and Environment ([#AGENT_SYSTEM]): those given now replace those kept, and
    /// an element the user has answered is forgotten.
    ///
    /// @param build    The build, or null.
    /// @param given    The agent's values now, by element.
    /// @param answered The elements the user has answered.
    void keepAgentSystem(final String build,
                         final Map<String, EventSourceForm.Answer> given,
                         final Set<String> answered) {
        final Map<String, Object> before = choice(build, AGENT_SYSTEM);
        final Map<String, Object> all = new LinkedHashMap<>(before);
        given.forEach((element, answer) -> all.put(element, answer.text()));
        all.keySet().removeAll(answered);
        if (!all.equals(before)) {
            remember(build, AGENT_SYSTEM, all);
        }
    }

    /// Whether a declined element's form is shown once more for the agent's own value of it (its System/Name or
    /// Environment, given after the user declined the form): only for a value it wasn't shown again for before, so
    /// declining it again ends it ([#SHOWN_AGAIN]). Kept as shown again for it.
    ///
    /// @param build   The build, or null.
    /// @param element An element below EventSource.
    /// @param value   The agent's value, as the form pre-selects it.
    /// @return True if the form is to be shown again for it.
    boolean showAgainFor(final String build, final String element, final String value) {
        final Map<String, Object> before = choice(build, SHOWN_AGAIN);
        if (value == null || value.equals(JsonValues.text(before.get(element)))) {
            return false;
        }
        final Map<String, Object> all = new LinkedHashMap<>(before);
        all.put(element, value);
        remember(build, SHOWN_AGAIN, all);
        return true;
    }

    /// @param build   The build, or null.
    /// @param element An element below EventSource.
    /// @return True where the agent's choice for it was pre-selected in a form shown and not answered there
    /// ([#PRESELECTED]).
    boolean wasPreselected(final String build, final String element) {
        return choice(build, PRESELECTED).containsKey(element);
    }

    /// Marks a group's form of required values shown to the user ([#ASKED]), with the call that first showed it: a
    /// group shown before keeps its first call.
    ///
    /// @param call  The call showing the form.
    /// @param build The build, or null.
    /// @param group The group (`System`, `Generator`, `Device`).
    void markAsked(final ToolCall call, final String build, final String group) {
        final Map<String, Object> asked = new LinkedHashMap<>(choice(build, ASKED));
        if (!asked.containsKey(group)) {
            asked.put(group, Objects.requireNonNullElse(call.id(), ""));
            remember(build, ASKED, asked);
        }
    }

    /// @param build The build, or null.
    /// @return Each optional value the user decided on for the build: `accepted` or `left out`, by element.
    Map<String, String> optionalDecided(final String build) {
        final Map<String, String> out = new LinkedHashMap<>();
        choice(build, OPTIONAL_DECIDED).forEach((element, said) -> out.put(element, JsonValues.text(said)));
        return out;
    }

    /// Keeps what the user decided of optional values, over what was kept before.
    ///
    /// @param build   The build, or null.
    /// @param decided Each element's decision, `accepted` or `left out`.
    void decideOptional(final String build, final Map<String, String> decided) {
        if (decided.isEmpty()) {
            return;
        }
        final Map<String, Object> all = new LinkedHashMap<>(choice(build, OPTIONAL_DECIDED));
        all.putAll(decided);
        remember(build, OPTIONAL_DECIDED, all);
    }

    /// @param build The build, or null.
    /// @return The optional values waiting for the agent's [EventSourceForm#CHOICES_ARG] (the user chose to change
    /// some, or no form could be shown): their elements; none where none wait.
    List<String> optionalPending(final String build) {
        return JsonValues.strings(rawChoice(build, OPTIONAL_PENDING));
    }

    /// Keeps the optional values waiting for the agent's choices.
    ///
    /// @param build    The build, or null.
    /// @param elements Their elements; none to clear.
    void optionalPending(final String build, final List<String> elements) {
        remember(build, OPTIONAL_PENDING, List.copyOf(elements));
    }

    /// The optional values left to ask, and the agent's choices given after the user chose to change some (or was
    /// asked in the chat), as the draft and the save both take them: those decided before, or chosen now, are not
    /// asked again; with choices given for values waiting, those not named are taken as proposed; a value left out
    /// now is kept as left out.
    ///
    /// @param build        The build, or null.
    /// @param choicesGiven The call's [EventSourceForm#CHOICES_ARG].
    /// @param optional     The optional values found, changed in place to those left to ask.
    /// @param decided      What was decided of each, changed in place with what is decided now.
    /// @param settled      The answers to write, given those accepted now.
    /// @param chosen       The answers to keep with the build, given those accepted now.
    /// @return True where values wait for the agent's choices, which this call didn't give: nothing to ask yet.
    @SuppressWarnings("checkstyle:ParameterNumber")
    boolean takeOptionalChoices(final String build,
                                final Map<String, Object> choicesGiven,
                                final List<EventSourceForm.Extra> optional,
                                final Map<String, String> decided,
                                final Map<String, EventSourceForm.Answer> settled,
                                final Map<String, EventSourceForm.Answer> chosen) {
        final Set<String> leftOutNow = EventSourceForm.leftOut(choicesGiven);
        final List<String> pending = optionalPending(build);
        optional.removeIf(extra -> decided.containsKey(extra.element()) || chosen.containsKey(extra.element()));
        if (!pending.isEmpty() && !choicesGiven.isEmpty()) {
            final Map<String, String> now = new LinkedHashMap<>();
            for (final EventSourceForm.Extra extra : optional) {
                if (pending.contains(extra.element())) {
                    now.put(extra.element(), ACCEPTED);
                    accept(withFallback(extra, fallbacks(build).get(extra.element())), settled, chosen);
                }
            }
            pending.forEach(element -> {
                if (chosen.containsKey(element)) {
                    now.put(element, ACCEPTED);
                }
            });
            leftOutNow.forEach(element -> now.put(element, LEFT_OUT));
            decideOptional(build, now);
            decided.putAll(now);
            optionalPending(build, List.of());
            optional.removeIf(extra -> now.containsKey(extra.element()));
        } else if (!leftOutNow.isEmpty()) {
            decideOptional(build, leftOutNow.stream().collect(LinkedHashMap::new, (map, element) ->
                    map.put(element, LEFT_OUT), Map::putAll));
        }
        return !pending.isEmpty() && choicesGiven.isEmpty();
    }

    /// Takes what the user said of the optional values in their form: all accepted (written and kept), all left out,
    /// or some to change (waiting for the agent's choices, asked for in the notes).
    ///
    /// @param build    The build, or null.
    /// @param said     What the user said.
    /// @param optional The optional values the table showed.
    /// @param settled  The answers to write, given those accepted.
    /// @param chosen   The answers to keep with the build, given those accepted.
    /// @param again    The call the agent makes with its choices, e.g. "Draft again".
    /// @param notes    What the result says, added to where the user chose to change some.
    /// @return What was decided of each value now: `accepted` or `left out`, by element (none for a change).
    @SuppressWarnings("checkstyle:ParameterNumber")
    Map<String, String> optionalAnswered(final String build,
                                         final OptionalAnswer said,
                                         final List<EventSourceForm.Extra> optional,
                                         final Map<String, EventSourceForm.Answer> settled,
                                         final Map<String, EventSourceForm.Answer> chosen,
                                         final String again,
                                         final List<? super String> notes) {
        final Map<String, String> decided = new LinkedHashMap<>();
        if (said.choice() != OptionalChoice.LEAVE) {
            // Kept as their elements' fallbacks: a record field kept as drafted gets its own where it is written, and
            // a value accepted once the agent's choices come takes it then.
            keepFallbacks(build, said.fallbacks());
        }
        switch (said.choice()) {
            case ACCEPT -> optional.forEach(extra -> {
                accept(withFallback(extra, said.fallbacks().get(extra.element())), settled, chosen);
                decided.put(extra.element(), ACCEPTED);
            });
            case LEAVE -> optional.forEach(extra -> decided.put(extra.element(), LEFT_OUT));
            case CHANGE -> {
                optionalPending(build, optional.stream().map(EventSourceForm.Extra::element).toList());
                notes.add("The user chose to change some of the optional EventSource values in the table, saying: \""
                          + said.words() + "\". " + again + " with " + EventSourceForm.CHOICES_ARG + " for those "
                          + "they changed (null or \"\" to leave one out; ask them first if unclear); the others are "
                          + "taken as proposed.");
            }
            default -> {
                // No other choice.
            }
        }
        decideOptional(build, decided);
        return decided;
    }

    // An optional value with the fallback the user typed for where its source is missing, if any.
    private static EventSourceForm.Extra withFallback(final EventSourceForm.Extra extra, final String fallback) {
        if (fallback == null) {
            return extra;
        }
        final EventSourceForm.Answer answer = extra.proposed();
        return new EventSourceForm.Extra(extra.element(), new EventSourceForm.Answer(answer.field(),
                answer.header(), fallback, answer.orFields(), answer.written()), extra.fromRecords());
    }

    // Keeps fallbacks given as their elements' ([#FALLBACKS]), over those kept before.
    private void keepFallbacks(final String build, final Map<String, String> given) {
        if (NullSafe.isBlankString(build) || given.isEmpty()) {
            return;
        }
        final Map<String, Object> fallbacks = new LinkedHashMap<>(choice(build, FALLBACKS));
        fallbacks.putAll(given);
        remember(build, FALLBACKS, fallbacks);
    }

    // An optional value accepted: a header or value written and kept; a record field alone kept as drafted.
    private static void accept(final EventSourceForm.Extra extra,
                               final Map<String, EventSourceForm.Answer> settled,
                               final Map<String, EventSourceForm.Answer> chosen) {
        // A record field standardised is written with its variants' values, not kept as drafted.
        if (!extra.fromRecords() || !extra.proposed().written().isEmpty()) {
            settled.put(extra.element(), extra.proposed());
            chosen.put(extra.element(), extra.proposed());
        }
    }

    /// The optional values' table for the agent to show, where the form can't be asked yet: shown, or shown longer ago
    /// than it stays in view (as the Data names' table is shown, [WrapperChoice#showing]). The draft and the save show
    /// it alike, each naming itself as the call to make again. Nothing in Stroom AI's chat, which shows the table
    /// itself right above its form, in the same call ([#ask]).
    ///
    /// @param call      The call.
    /// @param context   Its context.
    /// @param build     The build.
    /// @param table     The table.
    /// @param startedMs When the call started, in epoch milliseconds.
    /// @param tool      The tool to call again with the same arguments.
    /// @return The result showing the table; empty where it is in view, so the form follows now.
    @SuppressWarnings("checkstyle:ParameterNumber")
    Optional<Map<String, Object>> showing(final ToolCall call,
                                          final ToolCallContext context,
                                          final String build,
                                          final String table,
                                          final long startedMs,
                                          final String tool) {
        if (context.userQuestions().canShow()) {
            return Optional.empty();
        }
        final String digest = Consent.reviewId(build + "\n" + table);
        final Map<String, Object> mark = choice(build, SHOWN);
        final boolean same = digest.equals(mark.get(DIGEST)) && mark.get(AT) instanceof Number;
        if (same) {
            final boolean inView = Objects.equals(call.id(), mark.get(ASKED_BY))
                                   || ShownAgain.fresh(((Number) mark.get(AT)).longValue(), startedMs);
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
        final String again = tool + " again with the same arguments";
        final String why = same
                ? ShownAgain.late(((Number) mark.get(AT)).longValue(), startedMs)
                .map(elapsed -> ShownAgain.why(elapsed, ShownAgain.SHOWN_FRESH_MS, again))
                .orElse("")
                : "";
        final String form = again + ": a short form asks the user the required EventSource values and whether to "
                            + "accept these.";
        final Map<String, Object> showing = new LinkedHashMap<>();
        showing.put("status", "needs_showing");
        showing.put("table", table);
        showing.put("hint", why + "Show the table to the user in your reply, as it is, whole (Markdown: don't "
                            + "shorten, restyle or summarise it), then, in the same turn and without waiting for a "
                            + "reply (the form is what asks the user), call " + form);
        final Map<String, Object> next = new LinkedHashMap<>();
        next.put("tool", tool);
        next.put("arguments", JsonValues.mapOrEmpty(AbstractBuiltInTool.argsMap(call)));
        next.put("then", "asks the user in a short form");
        showing.put("next", next);
        final Map<String, Object> marked = new LinkedHashMap<>();
        marked.put(DIGEST, digest);
        // Marked as late as can be, right before the result goes back.
        marked.put(AT, System.currentTimeMillis());
        remember(build, SHOWN, marked);
        // The call stops here: the forms it asked are taken on the call made again, not asked again.
        consent.keepAnswers(call, context);
        return Optional.of(showing);
    }

    /// @param call  The call.
    /// @param build The build, or null.
    /// @return True where the call is being made again after it stopped for one of its EventSource forms (in Stroom
    /// AI's chat, made again with the form's answer): the build keeps its id ([#ASKING_CALL]).
    boolean madeAgain(final ToolCall call, final String build) {
        return madeAgain(call, choice(build, ASKING_CALL));
    }

    /// @param call    The call.
    /// @param records The build records.
    /// @param build   The build, or null.
    /// @return As [#madeAgain(ToolCall, String)], read from the build records given.
    static boolean madeAgain(final ToolCall call, final BuildRecords records, final String build) {
        if (NullSafe.isBlankString(build)) {
            return false;
        }
        try {
            return madeAgain(call, records.draftChoice(build, ASKING_CALL).map(JsonValues::mapOrEmpty)
                    .orElse(Map.of()));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't read build {}'s {}: {}", build, ASKING_CALL,
                    e.getMessage()));
            return false;
        }
    }

    private static boolean madeAgain(final ToolCall call, final Map<String, Object> asking) {
        return call != null && call.id() != null && call.id().equals(JsonValues.text(asking.get(CALL)));
    }

    // Marks the call as the one asking the EventSource forms ([#ASKING_CALL]), where it isn't yet.
    private void markCall(final ToolCall call, final String build) {
        if (call.id() == null || call.id().equals(JsonValues.text(choice(build, ASKING_CALL).get(CALL)))) {
            return;
        }
        remember(build, ASKING_CALL, Map.of(CALL, call.id()));
    }

    // Forgets the call marked as asking the EventSource forms.
    private void forgetCall(final String build) {
        if (!choice(build, ASKING_CALL).isEmpty()) {
            remember(build, ASKING_CALL, Map.of());
        }
    }

    private Object rawChoice(final String build, final String key) {
        if (NullSafe.isBlankString(build)) {
            return null;
        }
        try {
            return buildRecords.get().draftChoice(build, key).orElse(null);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't read build {}'s {}: {}", build, key, e.getMessage()));
            return null;
        }
    }

    // The sets of values the rows asked belong to, at least one value of each needed (e.g. Device).
    private static Set<String> setsOf(final List<EventSourceForm.Row> rows) {
        final Set<String> sets = new LinkedHashSet<>();
        rows.stream().map(EventSourceForm.Row::set).filter(Objects::nonNull).forEach(sets::add);
        return sets;
    }

    // A group's form's message, with the reasons earlier answers were refused.
    private static String intro(final String group, final Set<String> sets, final Map<String, String> refused) {
        final String intro = EventSourceForm.intro(group) + EventSourceForm.keepOneOf(sets);
        return refused.isEmpty()
                ? intro
                : intro + " Asked again: " + String.join(" ", new LinkedHashSet<>(refused.values()));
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

    /// How the agent has the values the user declined in an EventSource form: asked in the chat, so the tool's own
    /// form comes back with the answer chosen (an ask_user form of the agent's own would stand in for it).
    static final String HOW_TO_ASK_AGAIN = "To have them, ask them in the chat, as a reply, not with "
                                           + ToolName.ASK_USER.id() + ": once they answer, call again with their "
                                           + "answer in " + EventSourceForm.CHOICES_ARG + ", and this tool's own "
                                           + "form is shown again with it chosen.";

    /// @param elements The elements the user declined to give.
    /// @return The save's refusal: one plain line.
    static String declinedRefusal(final List<String> elements) {
        return "Nothing was saved: the user declined to give " + String.join(", ", elements) + ", which the schema "
               + "requires; not asked again until they say something new. " + HOW_TO_ASK_AGAIN;
    }

    /// @param build The build, or null.
    /// @return Each answer kept with the build ([EventSourceForm#KEPT_KEY]).
    Map<String, EventSourceForm.Answer> kept(final String build) {
        return EventSourceForm.kept(choice(build, EventSourceForm.KEPT_KEY));
    }

    /// Keeps answers with the build, over those kept before; System/Name and Environment as fixed values (or
    /// fallbacks) also as the build's system, as the save's guard and an aggregated feed's registry read them. An
    /// answer's fallback is kept as its element's ([#FALLBACKS]), and an answer with none forgets one kept before (the
    /// user's latest word). The elements answered are no longer declined.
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
        if (answers.containsKey(EventSourceForm.SYSTEM_NAME)) {
            namesEachChosen(build, false);
        }
        final Map<String, Object> fallbacks = new LinkedHashMap<>(choice(build, FALLBACKS));
        final Map<String, Object> before = new LinkedHashMap<>(fallbacks);
        answers.forEach((element, answer) -> {
            if (answer.fallback() == null) {
                fallbacks.remove(element);
            } else {
                fallbacks.put(element, answer.fallback());
            }
        });
        if (!fallbacks.equals(before)) {
            remember(build, FALLBACKS, fallbacks);
        }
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
        namesEachChosen(build, false);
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

    /// @param build The build, or null.
    /// @return The fallbacks the user gave, by element.
    Map<String, String> fallbacks(final String build) {
        final Map<String, String> out = new LinkedHashMap<>();
        choice(build, FALLBACKS).forEach((element, value) -> out.put(element, JsonValues.text(value)));
        return out;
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

    /// @param build The build, or null.
    /// @return True where a draft of the build kept the agent's answer to [EventSourceForm#HEADERS_ARG] (`{}` is an
    /// answer); false without a build.
    boolean headersAnswered(final String build) {
        if (NullSafe.isBlankString(build)) {
            return false;
        }
        try {
            return buildRecords.get().draftChoice(build, EventSourceForm.HEADERS_ARG).isPresent();
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't read build {}'s {}: {}", build,
                    EventSourceForm.HEADERS_ARG, e.getMessage()));
            return false;
        }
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


    /// What the forms gave.
    ///
    /// @param answers  Each element's answer taken.
    /// @param left     The rows left unanswered in a form shown, or not shown (no form could be).
    /// @param shown    False where a form couldn't be shown (the agent asks in the chat).
    /// @param declined The rows of the forms the user declined, or whose answer was refused twice.
    /// @param perType  Each source type's System/Name given in the form of each one's name, by source type, in the
    ///                 group's order; none where a name for each source type wasn't chosen, or not every name given.
    /// @param optional What the user said of the optional values, or null where nothing.
    /// @param leftOut  The questions of a set the user left out ([Consent#LEAVE_OUT]), by element.
    /// @param refusal    The call's refusal where an answer was refused twice, or null.
    /// @param unanswered The groups whose forms weren't answered as a form was put aside (a message in the chat), by
    ///                   their short names, from the one put aside; none where none was.
    record Asked(Map<String, EventSourceForm.Answer> answers,
                 List<EventSourceForm.Row> left,
                 boolean shown,
                 List<EventSourceForm.Row> declined,
                 Map<String, String> perType,
                 OptionalAnswer optional,
                 Set<String> leftOut,
                 String refusal,
                 List<String> unanswered) {

        /// @return True where the user declined a form (or an answer was refused twice).
        boolean anyDeclined() {
            return !declined.isEmpty();
        }

        /// @return Each source type's System/Name, where a name for each was chosen and every one given; else empty.
        Optional<Map<String, String>> namesEach() {
            return perType.isEmpty()
                    ? Optional.empty()
                    : Optional.of(perType);
        }

        /// @return The elements the user answered: those of [#answers], and System/Name where each source type's
        /// name was given.
        Set<String> answered() {
            final Set<String> out = new LinkedHashSet<>(answers.keySet());
            if (!perType.isEmpty()) {
                out.add(EventSourceForm.SYSTEM_NAME);
            }
            return out;
        }
    }


    // What the forms of a call have given so far.
    private static final class Asking {

        private final Map<String, EventSourceForm.Answer> answers = new LinkedHashMap<>();
        private final List<EventSourceForm.Row> left = new ArrayList<>();
        private final List<EventSourceForm.Row> declined = new ArrayList<>();
        private final Map<String, String> perType = new LinkedHashMap<>();
        private final Set<String> leftOut = new LinkedHashSet<>();
        private final List<String> refused = new ArrayList<>();
        private final List<String> unanswered = new ArrayList<>();
        private boolean shown = true;
        private boolean cancelled;
        // A name for each source type chosen in the System form, the form of each one's name still to ask; else null.
        private NamesEach namesEach;

        private String refusal() {
            return refused.isEmpty()
                    ? null
                    : "The user's answer was refused again: " + String.join(" ", new LinkedHashSet<>(refused))
                      + " Not asked again until the user says something new; their answer in the chat goes in "
                      + EventSourceForm.CHOICES_ARG + ".";
        }
    }


    // A group's System/Name row and the rows of each of its source types' name, asked in a form of their own.
    private record NamesEach(EventSourceForm.Row nameRow, List<EventSourceForm.Row> typeRows) {

    }


    /// What the user chose for the optional values.
    enum OptionalChoice {
        ACCEPT,
        LEAVE,
        CHANGE
    }


    /// What the user said of the optional values.
    ///
    /// @param choice    Accept all, leave them all out, or change some.
    /// @param words     What the user typed to change, for [OptionalChoice#CHANGE]; else null.
    /// @param fallbacks The fallbacks typed for where an optional value's source is missing, by element.
    record OptionalAnswer(OptionalChoice choice, String words, Map<String, String> fallbacks) {

        /// @param choice    Accept all, leave them all out, or change some.
        /// @param words     What the user typed to change, or null.
        /// @param fallbacks The fallbacks typed, by element, or null for none.
        OptionalAnswer {
            fallbacks = NullSafe.map(fallbacks);
        }

        /// What the user said of the optional values, no fallback typed.
        ///
        /// @param choice Accept all, leave them all out, or change some.
        /// @param words  What the user typed to change, or null.
        OptionalAnswer(final OptionalChoice choice, final String words) {
            this(choice, words, Map.of());
        }
    }

}
