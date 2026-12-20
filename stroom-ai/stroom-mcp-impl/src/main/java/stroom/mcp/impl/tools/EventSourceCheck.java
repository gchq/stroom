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
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.generation.DumpMode;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.sample.FieldNames;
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
import java.util.stream.Stream;

/// build_translation_xslt's EventSource check: every EventSource element the build's schema requires a value at that
/// the mapping leaves without one (nothing in the mapping, the record fields, the headers or the answers kept with the
/// build gives it one) or writes a placeholder at, is asked in the draft's own EventSource form ([EventSourceForm],
/// [EventSourceAnswers]), only those rows. The answers are kept with the build as the draft keeps them and written into
/// the mapping; the save then goes on (no redraft, which can lose `changes=` edits). A placeholder is never saved. It
/// replaces the save's refusal of a System/Name or Environment placeholder and the Generator notes of an aggregated
/// feed's common module.
///
/// No fallback is asked here: the draft asks a required element's fallback beside its source, and the save writes the
/// fallbacks kept with the build ([EventSourceAnswers#FALLBACKS]) where the mapping's entries lost them; nothing
/// depends on what stepping found. A source with a fallback given in the chat (`field:host|unknown`) is taken; a record
/// field or header given as a plain-value fallback is refused ([#sourcesAsFallbacks]).
///
/// Where no draft of the build finished its EventSource step ([EventSourceAnswers#STEP]), the save asks the draft's
/// form first ([#finishDraftStep]). An answer that can't take effect is said, a line each, never dropped silently:
/// one for an element already written otherwise, one for an element the site's shared template writes (on the call
/// that gives it; neither form asks such an element), and a fallback for entries that keep their own default.
final class EventSourceCheck {

    private final EventSourceAnswers answers;

    /// @param consent      Asks the form.
    /// @param buildRecords Keeps the answers with the build.
    EventSourceCheck(final Consent consent, final Provider<BuildRecords> buildRecords) {
        this.answers = new EventSourceAnswers(consent, buildRecords);
    }

    /// The agent's [EventSourceForm#CHOICES_ARG] the save doesn't settle (as the draft doesn't,
    /// [EventSourceAnswers#unasked]): where forms can be shown, those for a required element whose group's form the
    /// user hasn't been shown for the build. They are pre-selected in the save's forms instead. Worked out once a save,
    /// before any of its forms, so an answer the user gives in the draft step's form is not then overwritten by the
    /// same call's choice in the save's own check.
    ///
    /// @param call    The save's call.
    /// @param context Its context.
    /// @param build   The build, or null.
    /// @param schema  The build's schema, or null where it can't be read.
    /// @return The choices held back, by element; none without a build, a schema's required elements or forms.
    /// @throws ToolRefusal for a choice naming an element that isn't a candidate, or an answer that can't be read.
    Map<String, EventSourceForm.Answer> held(final ToolCall call,
                                             final ToolCallContext context,
                                             final String build,
                                             final EventSchema schema) {
        final List<EventSourceForm.Required> required = EventSourceForm.required(schema);
        if (NullSafe.isBlankString(build) || required.isEmpty() || !context.userQuestions().canAsk()) {
            return Map.of();
        }
        final List<String> candidates = EventSourceForm.candidates(schema);
        return answers.unasked(call, build, EventSourceForm.choices(JsonValues.mapOrEmpty(ToolArgs.raw(call,
                EventSourceForm.CHOICES_ARG)), candidates), EventSourceForm.proposable(required, candidates));
    }

    /// The draft's EventSource step, where a draft of the build left it unfinished (otherwise, where the draft lists
    /// the stream meta headers for the agent to match and the agent never drafts again with its proposal, no form is
    /// shown, and the agent asks the user Environment and the Device itself): the draft's own form, its rows worked
    /// out as the draft's ([EventSourceForm#plan]), any header not matched to an element offered on each row (no
    /// proposal of the agent's is asked for here). The optional values are asked as the draft asks them: their table
    /// shown first (the save stopping there, `needs_showing`, to be called again; in Stroom AI's chat shown there
    /// right above the last form, in this call), then a last form after the required ones; those decided before, or
    /// declined, are not asked again; without forms the table goes in a warning for the chat. Elements a site's
    /// shared template writes are not asked, as the draft doesn't ask them. The answers are kept with the build as
    /// the draft keeps them and written into the mapping; the save goes on (no redraft). The draft's loop guards
    /// hold: a declined form is kept, and not asked again until the user says something new. Where the parts carry
    /// headers and no draft of the build has the agent's answer to which element each fills, nothing is asked and
    /// nothing saved until a draft has it ([#refuseUnmatchedHeaders]).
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
    /// @param fill      What the save's sample records hold in each record field, read only where a row needs it,
    ///                  as the draft reads its own ([EventSourceForm.SampleFill#NONE] where they can't be read).
    /// @param said      What the result says of answers not used, or of rows left to ask in the chat; added to.
    /// @param typeField The stream meta header the build's source types are read from, or null: never offered, nor
    ///                  held for.
    /// @param held      The agent's choices pre-selected in the form rather than settled ([#held]).
    /// @return The given mapping with the answers written in, to plan and generate again (none where nothing
    /// changed); or the result showing the optional values' table, the save stopping there.
    /// @throws ToolRefusal where the user left a value the schema requires blank, or an answer was refused twice; or
    /// where the parts carry headers no draft of the build has had the agent's answer to ([#refuseUnmatchedHeaders]).
    @SuppressWarnings("checkstyle:ParameterNumber")
    Finished finishDraftStep(final ToolCall call,
                                                 final ToolCallContext context,
                                                 final String build,
                                                 final EventSchema schema,
                                                 final TranslationMapping given,
                                                 final TranslationMapping effective,
                                                 final SourceTypeGroups.FeedEventSource feed,
                                                 final SourceTypeScope eachNamed,
                                                 final Map<String, String> proposals,
                                                 final EventSourceAnswers.Validator validator,
                                                 final EventSourceForm.SampleFill fill,
                                                 final List<String> said,
                                                 final String typeField,
                                                 final Map<String, EventSourceForm.Answer> held) {
        final long startedMs = System.currentTimeMillis();
        final Optional<EventSourceHeaders.Headers> unfinished = answers.unfinishedStep(build);
        if (unfinished.isEmpty()) {
            return Finished.NOTHING;
        }
        final EventSourceHeaders.Headers headers = unfinished.get().without(typeField);
        refuseUnmatchedHeaders(build, headers);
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
                JsonValues.mapOrEmpty(ToolArgs.raw(call, EventSourceForm.CHOICES_ARG)), candidates, eachNamed));
        final Map<String, Object> written = effective.toJson(DumpMode.COMPACT);
        final EventSourceAnswers.Validator sourcesAsFallbacks = sourcesAsFallbacks(written, headers.headers().stream()
                .map(EventSourceHeaders.Header::name)
                .toList());
        refuseAny(chosen, sourcesAsFallbacks);
        final Map<String, EventSourceForm.Answer> preselected = new LinkedHashMap<>(held);
        chosen.keySet().removeAll(preselected.keySet());
        // The agent's own System/Name and Environment, given with a draft that stopped before its forms: pre-selected
        // as that draft's forms would have, unless the user has answered the element or the save chose it.
        answers.agentSystem(build).forEach((element, answer) -> {
            if (!kept.containsKey(element) && !chosen.containsKey(element)) {
                preselected.putIfAbsent(element, answer);
            }
        });
        if (eachNamed != null && chosen.containsKey(EventSourceForm.SYSTEM_NAME)
            && EventSourceAnswers.namesEach(chosen.get(EventSourceForm.SYSTEM_NAME), eachNamed).isPresent()) {
            // Each source type's System/Name: the save's check below takes it.
            chosen.remove(EventSourceForm.SYSTEM_NAME);
            namedEach = true;
        }
        kept.putAll(chosen);
        final EventSourceForm.Proposals suggested = withNamesEach(suggested(build, schema, headers, fill,
                eachNamed), preselected, eachNamed);
        final Set<String> forced = forced(preselected, kept, written);
        // The fallbacks asked with their sources: a header's, and a record field's where the save's sample shows it
        // empty in some records, as the draft asks them.
        final EventSourceForm.Plan plan = EventSourceForm.plan(written, candidates, headers, matched, givenValues,
                kept, namedEach
                        ? Set.of(EventSourceForm.SYSTEM_NAME)
                        : Set.of(), offered, EventSourceForm.required(schema), fill, forced);
        final List<EventSourceForm.Row> rows = new ArrayList<>();
        for (final EventSourceForm.Row row : plan.rows()) {
            final boolean each = eachNamed != null && EventSourceForm.SYSTEM_NAME.equals(row.element());
            final List<String> types = each
                    ? eachNamed.names().stream().sorted(ToolText::compare).toList()
                    : List.of();
            rows.add((each
                    ? EventSourceForm.groupNameRow(row, feed == null
                    ? null
                    : feed.systemName(), types)
                    : EventSourceForm.withProposal(row, proposals.get(row.element())))
                    .withProposals(suggested.of(row.element())));
            rows.addAll(EventSourceForm.typeRows(types, suggested.namesEach(), each
                    ? SourceTypeSystemNames.written(eachNamed)
                    : Map.of()));
        }
        EventSourceStep.withSetQuestions(rows, suggested, EventSourceForm.required(schema), candidates);
        final Map<String, EventSourceForm.Answer> placed = EventSourceStep.preselect(rows, preselected, forced,
                EventSourceForm.required(schema), candidates, headers, fill);
        // Declined before, and the user has said nothing since: not asked again.
        final Set<String> declined = answers.stillDeclined(build, context);
        final List<String> notAsked = new ArrayList<>(rows.stream()
                .map(EventSourceForm.Row::element)
                .filter(declined::contains)
                .toList());
        rows.removeIf(row -> declined.contains(row.element())
                             || EventSourceForm.isPerType(row) && declined.contains(EventSourceForm.SYSTEM_NAME));
        // Each by its row's child and by itself (Device's row is Device's own).
        final List<String> unfilled = EventSourceForm.unfilled(written, EventSourceForm.required(schema)).stream()
                .flatMap(one -> Stream.of(one.row(), one.element()))
                .toList();
        final Map<String, EventSourceForm.Answer> answered = new LinkedHashMap<>(chosen);
        // The optional values, as the draft asks them (otherwise a header the agent matched to
        // System/Classification/Text is lost where the save finishes the step): those decided before not asked again,
        // their table shown in the chat first, then the last form asks of them all.
        final Map<String, String> decided = new LinkedHashMap<>(answers.optionalDecided(build));
        final List<EventSourceForm.Extra> optional = new ArrayList<>(plan.optional());
        // A value pre-selected in a form is not in the optional values' table too.
        optional.removeIf(extra -> placed.containsKey(extra.element()));
        final boolean awaiting = answers.takeOptionalChoices(build, JsonValues.mapOrEmpty(ToolArgs.raw(call,
                EventSourceForm.CHOICES_ARG)), optional, decided, answered, answered);
        final boolean askOptional = !optional.isEmpty() && !awaiting
                                    && !declined.contains(EventSourceAnswers.OPTIONAL);
        final boolean asksAgent = NullSafe.isNonBlankString(build) && context.userQuestions().canAsk();
        final String table = askOptional
                ? EventSourceForm.table(optional, headers, fill)
                : null;
        // For a client over /mcp, what a standardised option writes is shown with it (the mapping in a table before the
        // form, not its label).
        final String shownFirst = EventSourceForm.shownFirst(rows, table);
        if (shownFirst != null && asksAgent) {
            final Optional<Map<String, Object>> showing = answers.showing(call, context, build, shownFirst, startedMs,
                    ToolName.BUILD_TRANSLATION_XSLT.id());
            if (showing.isPresent()) {
                answers.keep(build, answered);
                return new Finished(null, showing.get());
            }
        }
        Map<String, String> namesEach = Map.of();
        boolean finished = true;
        boolean optionalLeft = askOptional;
        String refusal = null;
        final Set<String> leftOut = new LinkedHashSet<>(EventSourceStep.leftOutOf(decided));
        final List<EventSourceForm.Row> blank = new ArrayList<>();
        List<EventSourceForm.Row> toAskInChat = List.of();
        if (!rows.isEmpty() || askOptional && asksAgent) {
            final EventSourceAnswers.Asked asked = answers.ask(call, context, ToolName.BUILD_TRANSLATION_XSLT.id(),
                    build,
                    rows, Map.of(), both(both(EventSourceStep.validator(eachNamed), validator), sourcesAsFallbacks),
                    askOptional && asksAgent
                            ? optional.size()
                            : 0, table, EventSourceForm.optionalFallbacks(optional, headers, fill));
            answers.preselected(build, placed, asked.answered());
            asked.declined().forEach(row -> notAsked.add(row.element()));
            if (!asked.unanswered().isEmpty()) {
                // A form put aside by a message in the chat: nothing saved, the next save shows the forms left.
                answers.keep(build, asked.answers());
                throw new ToolRefusal("Nothing was saved. " + EventSourceForm.putAside(asked.unanswered(),
                        ToolName.BUILD_TRANSLATION_XSLT.id()));
            }
            if (!asked.shown()) {
                // No form: the agent asks in the chat, and the next save takes event_source_choices.
                finished = false;
                toAskInChat = asked.left();
            } else {
                blank.addAll(asked.left());
            }
            refusal = asked.refusal();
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
            final Optional<Map<String, String>> each = asked.namesEach();
            if (each.isPresent()) {
                namesEach = each.get();
                answered.remove(EventSourceForm.SYSTEM_NAME);
            }
            leftOut.addAll(asked.leftOut());
            if (asked.optional() != null) {
                optionalLeft = false;
                final List<String> changing = new ArrayList<>();
                leftOut.addAll(EventSourceStep.leftOutOf(answers.optionalAnswered(build, asked.optional(), optional,
                        answered, answered, "Save again", changing)));
                if (!changing.isEmpty()) {
                    // The agent's choices taken by the next save, which finishes the step.
                    finished = false;
                    said.addAll(changing);
                }
            } else if (asked.shown()) {
                optionalLeft = false;
            }
        }
        if (optionalLeft && table != null) {
            // No form: the agent shows the table and asks in the chat; the next save takes its choices.
            finished = false;
            answers.optionalPending(build, optional.stream().map(EventSourceForm.Extra::element).toList());
            said.add("Optional EventSource values: show this table to the user and ask whether to accept all, leave "
                     + "them all out, or change some; then save again with " + EventSourceForm.CHOICES_ARG + " for "
                     + "those changed (null or \"\" to leave one out), the others taken as proposed.\n\n" + table);
        }
        if (!leftOut.isEmpty()) {
            answers.decideOptional(build, leftOut.stream().collect(LinkedHashMap::new, (map, element) ->
                    map.put(element, EventSourceAnswers.LEFT_OUT), Map::putAll));
        }
        if (refusal != null) {
            throw new ToolRefusal(refusal);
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
            throw leftBlank(stillRequired);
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
        if (writable.isEmpty() && namesEach.isEmpty() && leftOut.isEmpty()) {
            return Finished.NOTHING;
        }
        final Map<String, Object> json = JsonValues.deepCopy(given.toJson(DumpMode.COMPACT));
        EventSourceForm.remove(json, leftOut);
        EventSourceForm.apply(json, writable);
        if (!namesEach.isEmpty()) {
            SourceTypeSystemNames.apply(json, eachNamed, namesEach);
        }
        return new Finished(TranslationMapping.parse(json), null);
    }

    // The suggestions with a group's System/Name pre-selected as each source type's suggested in their form, the
    // choice then taken out of those pre-selected (as the draft does).
    private static EventSourceForm.Proposals withNamesEach(final EventSourceForm.Proposals suggested,
                                                           final Map<String, EventSourceForm.Answer> preselected,
                                                           final SourceTypeScope eachNamed) {
        if (eachNamed == null || !preselected.containsKey(EventSourceForm.SYSTEM_NAME)) {
            return suggested;
        }
        final Optional<Map<String, String>> names = EventSourceAnswers.namesEach(preselected.get(
                EventSourceForm.SYSTEM_NAME), eachNamed);
        if (names.isEmpty()) {
            return suggested;
        }
        preselected.remove(EventSourceForm.SYSTEM_NAME);
        return suggested.withNamesEach(names.get());
    }

    // The elements pre-selected that are asked for their choice (as the draft asks them): not kept already, and not
    // written just so already.
    private static Set<String> forced(final Map<String, EventSourceForm.Answer> preselected,
                                      final Map<String, EventSourceForm.Answer> kept,
                                      final Map<String, Object> written) {
        final Set<String> out = new LinkedHashSet<>();
        preselected.forEach((element, answer) -> {
            if (!kept.containsKey(element) && !EventSourceForm.writes(written, element, answer)) {
                out.add(element);
            }
        });
        return out;
    }

    // The agent's suggestions kept with the build, read as the draft reads them (a field's or header's checks only
    // where the sample is at hand).
    private EventSourceForm.Proposals suggested(final String build,
                                                final EventSchema schema,
                                                final EventSourceHeaders.Headers headers,
                                                final EventSourceForm.SampleFill fill,
                                                final SourceTypeScope eachNamed) {
        return EventSourceForm.proposals(answers.proposalsKept(build), EventSourceForm.required(schema),
                EventSourceForm.candidates(schema), headers, fill, eachNamed, false);
    }

    // Holds the save while the parts carry headers no draft of the build has the agent's answer to (otherwise, where
    // the agent saves after the draft lists them, the save's form goes on without a header's element, and the header
    // is never written). Nothing is asked: the draft takes the answer, and its forms follow.
    private void refuseUnmatchedHeaders(final String build, final EventSourceHeaders.Headers headers) {
        if (headers.headers().isEmpty() || answers.headersAnswered(build)) {
            return;
        }
        throw new ToolRefusal("Nothing was saved: the sample's parts carry stream meta headers ("
                              + String.join(", ", headers.headers().stream()
                .map(EventSourceHeaders.Header::name)
                .toList()) + ") and no draft of the build has your " + EventSourceForm.HEADERS_ARG + ". Draft "
                              + "again (" + ToolName.DRAFT_TRANSLATION_MAPPING.id() + ", build=) with "
                              + EventSourceForm.HEADERS_ARG + "={\"<header>\": \"<element below EventSource>\"} ({} "
                              + "where none fits): its EventSource forms follow, then save.");
    }

    // The answer kept for a required element: at it, or for one any one of whose children will do, at a child.
    private static Optional<Map.Entry<String, EventSourceForm.Answer>> keptFor(
            final Map<String, EventSourceForm.Answer> kept,
            final EventSourceForm.Required one) {
        return kept.entrySet().stream()
                .filter(entry -> entry.getKey().equals(one.row()) || EventSourceForm.isChild(one, entry.getKey()))
                .findFirst();
    }

    // The refusal of a save whose form the user left rows blank in that the schema requires a value at.
    private static ToolRefusal leftBlank(final List<EventSourceForm.Row> rows) {
        return new ToolRefusal("Nothing was saved: the user gave no value for " + String.join(", ", rows.stream()
                .map(EventSourceForm.Row::element)
                .toList()) + " in the EventSource form, and the schema requires one; their answer in the chat "
                               + "goes in " + EventSourceForm.CHOICES_ARG + ".");
    }

    /// The check kept from the save's fallback refusals: a record field or header doesn't fill the records where it is
    /// empty, so it is no plain-value fallback. A source with a fallback (`field:host|unknown`) is taken; one whose
    /// fallback names a record field the mapping reads, or a header the sample's parts carry, is refused, saying how to
    /// fall back to it.
    ///
    /// @param mapping A mapping, as JSON (the record fields its entries read).
    /// @param headers The headers the sample's parts carry, as they spell them.
    /// @return The check of an answer.
    static EventSourceAnswers.Validator sourcesAsFallbacks(final Map<String, Object> mapping,
                                                          final Collection<String> headers) {
        final Set<String> fields = new LinkedHashSet<>();
        final List<Map<String, Object>> entries = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        JsonValues.maps(mapping.get("events")).forEach(rule -> entries.addAll(JsonValues.maps(rule.get("fields"))));
        entries.forEach(entry -> {
            // Each named as the tools read it, as an answer's fallback is: white space normalised (FieldNames).
            final String field = FieldNames.normalise(JsonValues.text(entry.get("field")));
            if (!field.isEmpty()) {
                fields.add(field);
            }
            JsonValues.strings(entry.get("any_of")).forEach(each -> fields.add(FieldNames.normalise(each)));
        });
        return (element, answer) -> {
            final String fallback = FieldNames.normalise(NullSafe.string(answer.fallback()));
            if (fallback.isEmpty()) {
                return Optional.empty();
            }
            final boolean field = fields.contains(fallback);
            if (!field && !headers.contains(fallback)) {
                return Optional.empty();
            }
            final String instead;
            if (field && answer.header() == null) {
                instead = new EventSourceForm.Answer(answer.field(), null, null, appended(answer.orFields(),
                        fallback)).text();
            } else if (!field && answer.header() == null) {
                instead = new EventSourceForm.Answer(answer.field(), fallback, null, answer.orFields()).text();
            } else {
                instead = null;
            }
            return Optional.of(element + ": '" + fallback + "' is " + (field
                    ? "a record field"
                    : "a header") + ", so it is no plain-value fallback (it doesn't fill the records where the "
                               + "source is empty)" + (instead == null
                    ? ""
                    : "; to fall back to it give \"" + instead + "\"") + ", or give a plain value.");
        };
    }

    private static List<String> appended(final List<String> list, final String one) {
        final List<String> out = new ArrayList<>(list);
        out.add(one);
        return out;
    }

    // Refuses the call where an answer given in the chat is refused.
    private static void refuseAny(final Map<String, EventSourceForm.Answer> chosen,
                                  final EventSourceAnswers.Validator validator) {
        for (final Map.Entry<String, EventSourceForm.Answer> one : chosen.entrySet()) {
            final Optional<String> why = validator.refusal(one.getKey(), one.getValue());
            if (why.isPresent()) {
                throw new ToolRefusal("Nothing was saved: " + why.get());
            }
        }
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
    /// @param held      The agent's choices pre-selected in the form rather than settled ([#held]).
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
                                        final List<String> said,
                                        final Map<String, EventSourceForm.Answer> held) {
        final List<EventSourceForm.Required> required = EventSourceForm.required(schema);
        if (required.isEmpty()) {
            return Optional.empty();
        }
        final Map<String, Object> written = effective.toJson(DumpMode.COMPACT);
        final EventSourceAnswers.Validator checks = both(both(EventSourceStep.validator(eachNamed), validator),
                sourcesAsFallbacks(written, List.of()));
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

        // The user's answers given in the chat: a source with a fallback is taken, its fallback kept as the
        // element's.
        final Map<String, EventSourceForm.Answer> chosen = new LinkedHashMap<>(EventSourceForm.choices(
                JsonValues.mapOrEmpty(ToolArgs.raw(call, EventSourceForm.CHOICES_ARG)),
                EventSourceForm.candidates(schema)));
        refuseAny(chosen, checks);
        // The choices held back ([#held]) are said not used as any answer is, but neither kept nor written:
        // pre-selected in this form where it asks their element; one the draft step's form showed or the user
        // answered (kept) already is left to that. One no form of the save shows (its element written already) is
        // taken as before.
        final Set<String> givenNow = Set.copyOf(chosen.keySet());
        final Map<String, EventSourceForm.Answer> allChosen = new LinkedHashMap<>(chosen);
        final Map<String, EventSourceForm.Answer> keptBefore = answers.kept(build);
        final Map<String, EventSourceForm.Answer> preselected = new LinkedHashMap<>();
        held.forEach((element, answer) -> {
            final boolean askedHere = recordOnly.contains(element) || unfilled.stream()
                    .anyMatch(one -> one.element().equals(element) || one.row().equals(element)
                                     || EventSourceForm.isChild(one, element));
            if (askedHere || keptBefore.containsKey(element) || answers.wasPreselected(build, element)) {
                preselected.put(element, answer);
            }
        });
        chosen.keySet().removeAll(preselected.keySet());
        Map<String, String> namesEach = Map.of();
        if (chosen.containsKey(EventSourceForm.SYSTEM_NAME)) {
            final Optional<Map<String, String>> each = EventSourceAnswers.namesEach(chosen.get(
                    EventSourceForm.SYSTEM_NAME), eachNamed);
            if (each.isPresent()) {
                namesEach = each.get();
                chosen.remove(EventSourceForm.SYSTEM_NAME);
            }
        }
        answers.keep(build, chosen);
        if (!namesEach.isEmpty()) {
            answers.keepNamesEach(build, namesEach);
        }
        notUsed(written, allChosen, unfilled, recordOnly, said);
        // Said on the call that gives them only, not at every save after.
        said.addAll(byTemplate(written, givenNow));
        final Map<String, EventSourceForm.Answer> kept = kept(build);
        reasons.keySet().forEach(kept::remove);
        if (namesEach.isEmpty()) {
            namesEach = keptNamesEach(build, eachNamed);
        }

        final EventSourceForm.Proposals suggested = withNamesEach(suggested(build, schema,
                EventSourceHeaders.of(List.of()), EventSourceForm.SampleFill.NONE, eachNamed), preselected, eachNamed);
        final Map<String, EventSourceForm.Answer> toApply = new LinkedHashMap<>();
        final List<EventSourceForm.Row> rows = new ArrayList<>();
        boolean namesToApply = false;
        for (final EventSourceForm.Required one : unfilled) {
            final Optional<Map.Entry<String, EventSourceForm.Answer>> keptFor = keptFor(kept, one);
            if (EventSourceForm.SYSTEM_NAME.equals(one.row()) && !namesEach.isEmpty()) {
                namesToApply = true;
            } else if (keptFor.isPresent()) {
                toApply.put(keptFor.get().getKey(), keptFor.get().getValue());
            } else {
                final boolean each = EventSourceForm.SYSTEM_NAME.equals(one.row()) && eachNamed != null;
                final List<String> types = each
                        ? eachNamed.names().stream().sorted(ToolText::compare).toList()
                        : List.of();
                rows.add((each
                        ? EventSourceForm.groupNameRow(proposals.get(one.row()), types)
                        : EventSourceForm.rowFor(one, EventSourceForm.candidates(schema), proposals.get(one.row())))
                        .withProposals(suggested.of(one.element())));
                rows.addAll(EventSourceForm.typeRows(types, suggested.namesEach(), each
                        ? SourceTypeSystemNames.written(eachNamed)
                        : Map.of()));
            }
        }
        for (final String element : recordOnly) {
            if (!kept.containsKey(element)) {
                final Optional<EventSourceForm.Required> owner = required.stream()
                        .filter(one -> one.row().equals(element) && !one.isLeaf())
                        .findFirst();
                final EventSourceForm.Row row = owner.isPresent()
                        ? EventSourceForm.rowFor(owner.get(), EventSourceForm.candidates(schema),
                        proposals.get(element))
                        : EventSourceForm.rowFor(element, proposals.get(element));
                rows.add(row.withProposals(suggested.of(row.element())));
            }
        }

        final Map<String, EventSourceForm.Answer> placed = EventSourceStep.preselect(rows, preselected, Set.of(),
                required, EventSourceForm.candidates(schema));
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
        if (!rows.isEmpty()) {
            final Map<String, String> askedAgain = new LinkedHashMap<>();
            reasons.forEach((element, why) -> {
                if (rows.stream().anyMatch(row -> row.element().equals(element))) {
                    askedAgain.put(element, why);
                }
            });
            final EventSourceAnswers.Asked asked = answers.ask(call, context, ToolName.BUILD_TRANSLATION_XSLT.id(),
                    build,
                    rows, askedAgain, checks);
            answers.preselected(build, placed, asked.answered());
            if (!asked.unanswered().isEmpty()) {
                // A form put aside by a message in the chat: the answers of the forms submitted are kept already.
                throw new ToolRefusal("Nothing was saved. " + EventSourceForm.putAside(asked.unanswered(),
                        ToolName.BUILD_TRANSLATION_XSLT.id()));
            }
            if (asked.refusal() != null) {
                throw new ToolRefusal(asked.refusal());
            }
            if (asked.anyDeclined()) {
                throw new ToolRefusal(EventSourceAnswers.declinedRefusal(asked.declined().stream()
                        .map(EventSourceForm.Row::element)
                        .toList()));
            }
            if (!asked.left().isEmpty()) {
                // The form shown, the user left a row blank; else no form could be shown, the rows to ask in the
                // chat.
                throw asked.shown()
                        ? leftBlank(asked.left())
                        : new ToolRefusal("Nothing was saved: the schema requires a value the user hasn't given. "
                                          + EventSourceForm.chatNote(asked.left()));
            }
            final Optional<Map<String, String>> typedEach = asked.namesEach();
            if (typedEach.isPresent()) {
                namesEach = typedEach.get();
                namesToApply = true;
                answers.keepNamesEach(build, namesEach);
            }
            for (final Map.Entry<String, EventSourceForm.Answer> one : asked.answers().entrySet()) {
                final String element = one.getKey();
                final EventSourceForm.Answer answer = one.getValue();
                final Optional<Map<String, String>> each = EventSourceForm.SYSTEM_NAME.equals(element)
                        ? EventSourceAnswers.namesEach(answer, eachNamed)
                        : Optional.empty();
                if (each.isPresent()) {
                    namesEach = each.get();
                    namesToApply = true;
                    answers.keepNamesEach(build, namesEach);
                } else if (!(typedEach.isPresent() && EventSourceForm.SYSTEM_NAME.equals(element))) {
                    recorded.put(element, answer);
                    if (!recordOnly.contains(element)) {
                        toApply.put(element, answer);
                    }
                }
            }
            answers.keep(build, recorded);
        }

        final Map<String, Object> json = JsonValues.deepCopy(given.toJson(DumpMode.COMPACT));
        EventSourceForm.apply(json, toApply);
        if (namesToApply) {
            SourceTypeSystemNames.apply(json, eachNamed, namesEach);
        }
        // The fallbacks kept with the build (given with their sources at the draft, or in the chat), written where
        // the entries lost them: one for an element the feed's common module writes goes into the module, the given
        // mapping having no entry of its own to hold it.
        final boolean fellBack = EventSourceForm.applyFallbacks(json, answers.fallbacks(build));
        final boolean fallbackGiven = chosen.values().stream().anyMatch(answer -> answer.fallback() != null);
        if (toApply.isEmpty() && !namesToApply && !fellBack && recorded.isEmpty() && !fallbackGiven) {
            return Optional.empty();
        }
        return Optional.of(TranslationMapping.parse(json));
    }

    // The answers given in the chat now that write nothing: for an element written otherwise already (not unfilled, no
    // placeholder), or one nothing writes (one the site's shared template writes is said by byTemplate). Kept with the
    // build, as given, and said, a line each (say so, don't write). A fallback given with the source the mapping reads
    // is written where the entries have none, else said not used.
    private static void notUsed(final Map<String, Object> written,
                                final Map<String, EventSourceForm.Answer> chosen,
                                final List<EventSourceForm.Required> unfilled,
                                final List<String> recordOnly,
                                final List<String> said) {
        chosen.forEach((element, answer) -> {
            if (recordOnly.contains(element)
                || unfilled.stream().anyMatch(one -> one.row().equals(element))
                || EventSourceForm.writes(written, element, answer)
                || EventSourceForm.writtenByTemplate(written, element).isPresent()) {
                return;
            }
            final Optional<String> as = EventSourceForm.writtenAs(written, element);
            if (as.isEmpty()) {
                said.add("Nothing in the mapping writes EventSource/" + element + ", so the answer " + answer.said()
                         + " wasn't used (add it with changes=).");
                return;
            }
            final String fallback = answer.fallback();
            final Optional<String> ownDefault = fallback == null
                    ? Optional.empty()
                    : EventSourceForm.keptDefault(written, element);
            if (ownDefault.isPresent()) {
                said.add("EventSource/" + element + " keeps its own default '" + ownDefault.get() + "': the "
                         + "fallback '" + fallback + "' wasn't used.");
                return;
            }
            if (fallback != null && EventSourceForm.writes(written, element, answer.withoutFallback())) {
                // Written as the mapping reads it, with the fallback.
                return;
            }
            said.add("EventSource/" + element + " is already written as " + as.get() + ": the answer "
                     + answer.said() + " wasn't used (change it with changes=)" + (fallback == null
                    ? "."
                    : "; its fallback '" + fallback + "' is written where the entries have none."));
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

    /// @param first  A check of an answer.
    /// @param second Another, or null.
    /// @return Both checks, the first's refusal first.
    static EventSourceAnswers.Validator both(final EventSourceAnswers.Validator first,
                                             final EventSourceAnswers.Validator second) {
        return (element, answer) -> first.refusal(element, answer)
                .or(() -> Objects.requireNonNullElse(second, EventSourceAnswers.Validator.NONE)
                        .refusal(element, answer));
    }


    // --------------------------------------------------------------------------------


    /// What the save's finishing of the draft's EventSource step gave.
    ///
    /// @param mapping The given mapping with the answers written in, to plan and generate again; null where nothing
    ///                changed.
    /// @param showing The result showing the optional values' table in the chat, the save stopping there for the form
    ///                to follow on the next call; null where none is shown.
    record Finished(TranslationMapping mapping, Map<String, Object> showing) {

        /// Nothing changed, nothing shown.
        static final Finished NOTHING = new Finished(null, null);
    }
}
