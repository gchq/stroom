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
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.catalogue.Way;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.generation.Condition;
import stroom.ai.impl.tools.processing.AcceptedErrors;
import stroom.ai.impl.tools.processing.MergedPipeline.ElementProperty;
import stroom.ai.impl.tools.sample.JsonStringValues;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Provider;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// The user's choice for JSON string values longer than Stroom's JSONParser keeps (its `stringTruncateLength`,
/// 10,000 characters by default; it cuts a longer one there and logs a Warning): kept whole, or cut. A build's
/// choice is asked by `draft_translation_mapping` in a short form when its sample holds such values (or given as
/// `long_values`), and kept in the build's record ([BuildRecords#rememberLongValues]), so the tools follow it:
///
/// * **whole**: `create_pipeline` (and `update_pipeline`, on a pipeline made before) sets the build's JSON parser's
///   `stringTruncateLength` past the longest value ([#parserLimit]);
/// * **cut**: the parser's Warning is benign in triage for the build's pipelines ([#accepted]), so a step can be
///   clean and processing go ahead, and `write_documentation` records it with the errors the user accepted.
///
/// With no choice recorded, the Warning stays for review, its reason naming `long_values`. Seen in user test chat
/// 182: the user said "Cut them" in the chat, nothing kept it, and `create_processor_filter` was refused for want of
/// a clean step.
final class LongValues {

    /// The draft's argument giving the user's choice: [#WHOLE] or [#CUT].
    static final String ARG = "long_values";
    /// Keep the values whole: the JSON parser's limit raised past them.
    static final String WHOLE = "whole";
    /// Cut the values at the JSON parser's limit.
    static final String CUT = "cut";
    /// The JSON parser's property that cuts long values.
    static final String PARSER_PROPERTY = "stringTruncateLength";
    /// The start of the JSON parser's Warning when it cuts a value.
    static final String CUT_WARNING = "String value truncated to length";

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(LongValues.class);

    private static final String CHOICE = "choice";
    private static final String LIMIT = "limit";
    private static final String LONGEST = "longest";
    private static final String FIELDS = "fields";
    private static final String HOW = "how";
    private static final String RECORDED = "recorded";
    // What fails where the values are cut, kept with a choice to cut them: the conditions and mapped fields read
    // inside a held field cut (decided by the user 2026-12-03).
    private static final String CUT_LOSES = "cut_loses";
    private static final String JSON_PARSER = "JSONParser";

    private LongValues() {
        // Static only.
    }

    /// Settles the user's choice for the draft's long values and says it in the draft's notes: given as
    /// `long_values`, else the build's recorded choice, else asked in a short form (only with a build, where the
    /// answer is kept). The choice is recorded in the build's record; once made, the notes no longer say to ask.
    ///
    /// @param call    The draft's call (its `long_values` and `user_changed`).
    /// @param context The call's context.
    /// @param consent Asks the user in a form.
    /// @param records The build records.
    /// @param build   The draft's build, or null.
    /// @param result  The draft's result (its `long_strings` and `notes`), changed in place: `long_values` says the
    ///                choice.
    /// @throws ToolRefusal if `long_values` isn't one of the choices, is given without a build, or differs from the
    ///                     choice recorded without `user_changed`.
    static void apply(final ToolCall call,
                      final ToolCallContext context,
                      final Consent consent,
                      final BuildRecords records,
                      final String build,
                      final Map<String, Object> result) {
        apply(call, context, consent, records, build, result, Map.of());
    }

    /// As [#apply(ToolCall, ToolCallContext, Consent, BuildRecords, String, Map)], the build's catalogue read for
    /// what reads inside each long field: a field holding JSON, XML or pairs that is cut can't be read at all on
    /// those records, so its form names every condition and mapped field that reads inside it (decided by the user
    /// 2026-12-03), and after a cut the documentation names what fails.
    ///
    /// @param call      The draft's call (its `long_values` and `user_changed`).
    /// @param context   The call's context.
    /// @param consent   Asks the user in a form.
    /// @param records   The build records.
    /// @param build     The draft's build, or null.
    /// @param result    The draft's result (its `long_strings`, `mapping` and `notes`), changed in place.
    /// @param notesNow  The build's source notes (its catalogue, and the conditions its check found read inside a
    ///                  field the cut leaves unreadable), or empty.
    static void apply(final ToolCall call,
                      final ToolCallContext context,
                      final Consent consent,
                      final BuildRecords records,
                      final String build,
                      final Map<String, Object> result,
                      final Map<String, Object> notesNow) {
        final String given = given(call);
        final List<Map<String, Object>> longest = JsonStringValues.longStringsOf(result);
        if (given != null && NullSafe.isBlankString(build)) {
            throw new ToolRefusal("long_values is kept with a build: give build= too");
        }
        if (NullSafe.isBlankString(build) || (longest.isEmpty() && given == null)) {
            return;
        }
        final Map<String, Object> recorded = recorded(records, build).orElse(null);
        final String recordedChoice = recorded == null
                ? null
                : String.valueOf(recorded.get(CHOICE));
        if (given != null && recordedChoice != null && !given.equals(recordedChoice)
            && !ToolArgs.flag(call, DraftTranslationMappingTool.USER_CHANGED_ARG)) {
            throw new ToolRefusal("The user chose to " + said(recordedChoice) + " for this build (recorded "
                                  + recorded.get(RECORDED) + "): leave long_values out to follow it, "
                                  + "or, if the user has changed their mind, call again with user_changed=true and "
                                  + "long_values=" + given + ".");
        }
        String how = given != null
                ? "given"
                : null;
        String choice = given != null
                ? given
                : recordedChoice;
        final List<LongField> fields = LongField.of(longest, JsonValues.mapOrEmpty(result.get("mapping")),
                NullSafe.map(notesNow));
        if (choice == null) {
            choice = asked(call, context, consent, longest, fields).orElse(null);
            how = "form";
        }
        if (choice == null) {
            // No form here: the agent asks, and records the answer with long_values.
            replaceNote(result, JsonStringValues.askNote(longest));
            return;
        }
        // The longest value seen, in this sample or one drafted before.
        final int recordedLength = recorded != null && recorded.get(LONGEST) instanceof final Number number
                ? number.intValue()
                : 0;
        final int length = Math.max(JsonStringValues.longestLength(longest), recordedLength);
        final Integer limit = WHOLE.equals(choice) && length > JsonStringValues.DEFAULT_TRUNCATE_LENGTH
                ? JsonStringValues.wholeLimit(length)
                : null;
        if (recorded == null || !choice.equals(recordedChoice) || !sameLimit(recorded, limit)) {
            final Map<String, Object> kept = new LinkedHashMap<>();
            kept.put(CHOICE, choice);
            if (limit != null) {
                kept.put(LIMIT, limit);
            }
            if (length > 0) {
                kept.put(LONGEST, length);
            }
            kept.put(FIELDS, longest.isEmpty() && recorded != null
                    ? recorded.getOrDefault(FIELDS, List.of())
                    : longest.stream().map(entry -> String.valueOf(entry.get("field"))).distinct().toList());
            kept.put(HOW, how != null
                    ? how
                    : recorded.getOrDefault(HOW, "form"));
            final List<String> lost = fields.stream().map(LongField::lostWhenCut).flatMap(Optional::stream).toList();
            if (CUT.equals(choice) && !lost.isEmpty()) {
                kept.put(CUT_LOSES, lost);
            } else if (CUT.equals(choice) && recorded != null && longest.isEmpty()) {
                kept.put(CUT_LOSES, recorded.getOrDefault(CUT_LOSES, List.of()));
            }
            kept.put(RECORDED, LocalDate.now(ZoneOffset.UTC).toString());
            try {
                records.rememberLongValues(build, kept);
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("Couldn't keep the long values choice in build {}'s record: {}",
                        build, e.getMessage()), e);
            }
        }
        final Map<String, Object> chosen = new LinkedHashMap<>();
        chosen.put(CHOICE, choice);
        if (limit != null) {
            chosen.put("json_parser_" + PARSER_PROPERTY, limit);
        }
        chosen.put("kept", "in the build's record: step_sample, processing and write_documentation follow it");
        result.put(ARG, chosen);
        if (!longest.isEmpty()) {
            replaceNote(result, WHOLE.equals(choice)
                    ? JsonStringValues.wholeNote(longest, limit)
                    : JsonStringValues.cutNote(longest));
        }
    }

    /// @param records The build records.
    /// @param build   A build, or null.
    /// @return The choice recorded for the build: `choice`, `limit` (kept whole), `longest`, `fields`, `how` and
    /// `recorded` (its date); empty when none is, or it can't be read.
    static Optional<Map<String, Object>> recorded(final BuildRecords records, final String build) {
        try {
            return records.longValues(build)
                    .filter(kept -> WHOLE.equals(kept.get(CHOICE)) || CUT.equals(kept.get(CHOICE)));
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("Couldn't read build {}'s long values choice: {}", build,
                    e.getMessage()));
            return Optional.empty();
        }
    }

    /// As [#cutLength(BuildRecords, String)], where the build records may not be read (they are got from a provider,
    /// and the user's choice read from them): the parser's default where they can't be, so a check of the records as
    /// processing cuts them never fails the call it is part of.
    ///
    /// @param records The build records, or null.
    /// @param build   The build, or null.
    /// @return The length.
    static int cutLengthOrDefault(final Provider<BuildRecords> records, final String build) {
        try {
            return cutLength(records == null
                    ? null
                    : records.get(), build);
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No long values choice read for {}: {}", build, e.getMessage()));
            return JsonStringValues.DEFAULT_TRUNCATE_LENGTH;
        }
    }

    /// The length processing cuts a build's JSON string values at: the limit its pipeline's parser is raised to where
    /// the user chose to keep long values whole, else the parser's default
    /// ([JsonStringValues#DEFAULT_TRUNCATE_LENGTH]).
    ///
    /// @param records The build records.
    /// @param build   The build, or null.
    /// @return The length.
    static int cutLength(final BuildRecords records, final String build) {
        if (records == null || build == null) {
            return JsonStringValues.DEFAULT_TRUNCATE_LENGTH;
        }
        return recorded(records, build)
                .filter(kept -> WHOLE.equals(kept.get(CHOICE)) && kept.get(LIMIT) instanceof Number)
                .map(kept -> (int) Math.min(Integer.MAX_VALUE, ((Number) kept.get(LIMIT)).longValue()))
                .orElse(JsonStringValues.DEFAULT_TRUNCATE_LENGTH);
    }

    /// The JSON parser's `stringTruncateLength` for a build whose user chose to keep long values whole, where the
    /// pipeline's parser keeps less: the parser's limit raised past the longest value.
    ///
    /// @param records  The build records.
    /// @param build    The pipeline's build, or null.
    /// @param elements The pipeline's elements, id to type.
    /// @param have     The pipeline's properties set (its own and inherited, and those about to be set), each by
    ///                 its element and name.
    /// @return The property to set; empty when the user chose no such thing, the pipeline has no JSON parser, or
    /// its limit is high enough already.
    static Optional<PropertyValue> parserLimit(final BuildRecords records,
                                               final String build,
                                               final Map<String, String> elements,
                                               final Map<ElementProperty, Object> have) {
        final Optional<Map<String, Object>> chosen = recorded(records, build)
                .filter(kept -> WHOLE.equals(kept.get(CHOICE)) && kept.get(LIMIT) instanceof Number);
        if (chosen.isEmpty()) {
            return Optional.empty();
        }
        final long limit = ((Number) chosen.get().get(LIMIT)).longValue();
        return elements.entrySet().stream()
                .filter(element -> JSON_PARSER.equals(element.getValue()))
                .map(Map.Entry::getKey)
                .filter(parser -> lower(have.get(new ElementProperty(parser, PARSER_PROPERTY)), limit))
                .findFirst()
                .map(parser -> PropertyValue.plain(parser, PARSER_PROPERTY, limit));
    }

    /// The JSON parser's Warning as an error the user accepted, for a build whose user chose to cut long values:
    /// triage then classes it benign for the build's pipelines, saying why, so a step can be clean.
    ///
    /// @param records The build records.
    /// @param build   The pipeline's build, or null.
    /// @return The entry; empty when the user chose no such thing (or the pipeline is in no build).
    static Optional<AcceptedErrors.Entry> accepted(final BuildRecords records, final String build) {
        return recorded(records, build)
                .filter(kept -> CUT.equals(kept.get(CHOICE)))
                .map(kept -> AcceptedErrors.entry(null, CUT_WARNING + " " + JsonStringValues.DEFAULT_TRUNCATE_LENGTH
                                                        + ", original length: " + kept.getOrDefault(LONGEST, "N"),
                        "the user chose to cut string values longer than the JSON parser keeps (its "
                        + PARSER_PROPERTY + ")" + fieldsSaid(kept) + ", recorded for build '" + build
                        + "' by draft_translation_mapping (long_values=cut): their Events hold each value's first "
                        + JsonStringValues.DEFAULT_TRUNCATE_LENGTH + " characters",
                        String.valueOf(kept.get(RECORDED)), CUT_WARNING + " *"));
    }

    /// The JSON parser's Warning that it cut a value, explained for a build whose user chose to keep long values
    /// whole: the parser still cut one, so it is still for review, but the reason says the build keeps them whole,
    /// the limit recorded for it (if any), the longest value seen, and how to raise the pipeline's limit.
    ///
    /// @param records The build records.
    /// @param build   The pipeline's build, or null.
    /// @return The entry; empty when the user chose no such thing (or the pipeline is in no build).
    static Optional<AcceptedErrors.Entry> stillCut(final BuildRecords records, final String build) {
        return recorded(records, build)
                .filter(kept -> WHOLE.equals(kept.get(CHOICE)))
                .map(kept -> AcceptedErrors.entry(null, CUT_WARNING + " " + JsonStringValues.DEFAULT_TRUNCATE_LENGTH
                                                        + ", original length: " + kept.getOrDefault(LONGEST, "N"),
                        stillCutReason(build, kept), String.valueOf(kept.get(RECORDED)), CUT_WARNING + " *"));
    }

    // Why the parser still cuts a value the user chose to keep whole, and what to do.
    private static String stillCutReason(final String build, final Map<String, Object> kept) {
        final String limit = kept.get(LIMIT) instanceof final Number number
                ? "the limit recorded for it is " + grouped(number.intValue()) + " characters (create_pipeline sets "
                  + "it)"
                : "no limit is recorded for it (the longest value seen was within the parser's default)";
        final String longest = kept.get(LONGEST) instanceof final Number number
                ? ", and the longest value seen in its samples was " + grouped(number.intValue()) + " characters"
                : "";
        return "Build '" + build + "' keeps string values longer than the JSON parser's default limit whole, by the "
               + "user's choice (draft_translation_mapping long_values=whole, recorded " + kept.get(RECORDED) + "): "
               + limit + longest + ". The parser still cut this value: it is longer than the pipeline's "
               + PARSER_PROPERTY + " (its message gives both lengths), or that limit was never set on this pipeline "
               + "(one made before the choice, or set back). Raise it past this value's original length with "
               + "update_pipeline set_properties [{element: <the JSON parser>, name: " + PARSER_PROPERTY + ", value: "
               + "<a size>}], then step and process the streams again. draft_translation_mapping raises the "
               + "recorded limit when its sample holds a longer value, and update_pipeline then sets it.";
    }

    /// @param records The build records.
    /// @param build   A build, or null.
    /// @return What the documentation says of the build's long values, for its Open items; empty when no choice is
    /// recorded.
    static Optional<String> documented(final BuildRecords records, final String build) {
        return recorded(records, build).map(kept -> CUT.equals(kept.get(CHOICE))
                ? "String values longer than the JSON parser keeps" + fieldsSaid(kept) + " are cut at "
                  + JsonStringValues.DEFAULT_TRUNCATE_LENGTH + " characters, by the user's choice (recorded "
                  + kept.get(RECORDED) + "); the parser's Warning is recorded under Errors as accepted." + lostSaid(
                        kept) + " Say so in Open items."
                : "String values longer than the JSON parser's default limit" + fieldsSaid(kept) + " are kept whole, "
                  + "by the user's choice (recorded " + kept.get(RECORDED) + "), its " + PARSER_PROPERTY + " set to "
                  + kept.getOrDefault(LIMIT, "past the longest value") + ".");
    }

    // The choice given as long_values, or null.
    private static String given(final ToolCall call) {
        final Object raw = ToolArgs.raw(call, ARG);
        if (raw == null) {
            return null;
        }
        final String value = String.valueOf(raw).strip().toLowerCase(Locale.ENGLISH);
        if (!WHOLE.equals(value) && !CUT.equals(value)) {
            throw new ToolRefusal("long_values is whole (raise the JSON parser's stringTruncateLength past the "
                                  + "longest value) or cut (the parser cuts each at its limit), as the user chose");
        }
        return value;
    }

    // The user's answer in a short form; empty when no form can be shown.
    // The user's answer in a short form; empty when no form can be shown. Each long field says what cutting does to
    // it, and the recommended answer is listed first: kept whole where cutting leaves a held field unreadable that
    // something reads inside, else cut (decided by the user 2026-12-03).
    private static Optional<String> asked(final ToolCall call,
                                          final ToolCallContext context,
                                          final Consent consent,
                                          final List<Map<String, Object>> longest,
                                          final List<LongField> fields) {
        final Map<String, String> answers = answers(longest, fields);
        return consent.choose(call, context, DraftTranslationMappingTool.NAME, question(longest, fields),
                        List.copyOf(answers.keySet()), "Values longer than the JSON parser keeps")
                .map(answers::get);
    }

    /// The form's answers, each to the choice it stands for, the recommended one first: keep them whole where
    /// cutting leaves a held field unreadable that something reads inside, else cut them. The limit offered is
    /// [JsonStringValues#wholeLimit] of the longest value.
    ///
    /// @param longest The longest values, as [JsonStringValues#longStrings] gives them.
    /// @param fields  What cutting does to each long field ([LongField#of]).
    /// @return The answers, in the order shown.
    static Map<String, String> answers(final List<Map<String, Object>> longest, final List<LongField> fields) {
        final Map<String, String> byChoice = new LinkedHashMap<>();
        byChoice.put(WHOLE, "Keep them whole (raise the JSON parser's limit to "
                            + grouped(JsonStringValues.wholeLimit(JsonStringValues.longestLength(longest)))
                            + " characters)");
        byChoice.put(CUT, "Cut them at " + grouped(JsonStringValues.DEFAULT_TRUNCATE_LENGTH) + " characters");
        final String recommended = recommended(fields);
        final Map<String, String> answers = new LinkedHashMap<>();
        answers.put(byChoice.get(recommended), recommended);
        byChoice.forEach((choice, answer) -> answers.putIfAbsent(answer, choice));
        return answers;
    }

    /// The form's question: the long fields, what cutting does to each, and the recommendation.
    ///
    /// @param longest The longest values, as [JsonStringValues#longStrings] gives them.
    /// @param fields  What cutting does to each long field ([LongField#of]).
    /// @return The question.
    static String question(final List<Map<String, Object>> longest, final List<LongField> fields) {
        final String names = String.join(", ", fields.stream().map(LongField::field).toList());
        final List<String> said = new ArrayList<>();
        said.add("Some values are longer than Stroom's JSON parser keeps ("
                 + grouped(JsonStringValues.DEFAULT_TRUNCATE_LENGTH) + " characters): " + names + ", the longest "
                 + grouped(JsonStringValues.longestLength(longest)) + " characters. Keep them whole, or cut them?");
        fields.forEach(field -> said.add(field.cutSaid()));
        final List<String> read = fields.stream()
                .filter(LongField::hasDependants)
                .map(field -> "'" + field.field() + "'")
                .toList();
        said.add(WHOLE.equals(recommended(fields))
                ? "Recommended: keep them whole, as what reads inside " + String.join(", ", read) + " fails on the "
                  + "records where it is cut."
                : "Recommended: cut them, as nothing reads inside them.");
        return String.join("\n", said);
    }

    // Keep whole where cutting leaves a held field unreadable that something reads inside; else cut.
    private static String recommended(final List<LongField> fields) {
        return fields.stream().anyMatch(LongField::hasDependants)
                ? WHOLE
                : CUT;
    }

    // What the documentation adds of a cut: what can't be read on the records where values are cut.
    private static String lostSaid(final Map<String, Object> kept) {
        final List<String> lost = JsonValues.strings(kept.get(CUT_LOSES));
        return lost.isEmpty()
                ? ""
                : " On the records where they are cut, these can't be read: " + String.join("; ", lost) + ".";
    }

    // The draft's note on long values replaced (or added, for an argument given with none in this sample).
    private static void replaceNote(final Map<String, Object> result, final String note) {
        final List<Object> notes = new ArrayList<>(JsonValues.listOrEmpty(result.get("notes")));
        final int at = indexOfLongNote(notes);
        if (at >= 0) {
            notes.set(at, note);
        } else {
            notes.add(note);
        }
        result.put("notes", notes);
    }

    private static int indexOfLongNote(final List<Object> notes) {
        for (int i = 0; i < notes.size(); i++) {
            if (JsonStringValues.isLongStringsNote(notes.get(i))) {
                return i;
            }
        }
        return -1;
    }

    private static boolean sameLimit(final Map<String, Object> recorded, final Integer limit) {
        final Object kept = recorded.get(LIMIT);
        return limit == null
                ? kept == null
                : kept instanceof final Number number && number.intValue() == limit;
    }

    // True when a limit set (a number, or its text) is below the one wanted, or none is set.
    private static boolean lower(final Object set, final long wanted) {
        if (set == null) {
            return true;
        }
        try {
            return Long.parseLong(String.valueOf(set).strip()) < wanted;
        } catch (final NumberFormatException e) {
            return true;
        }
    }

    private static String fieldsSaid(final Map<String, Object> kept) {
        final List<Object> fields = JsonValues.listOrEmpty(kept.get(FIELDS));
        return fields.isEmpty()
                ? ""
                : " (" + String.join(", ", fields.stream().map(String::valueOf).toList()) + ")";
    }

    // A number with its thousands grouped, e.g. 10,000.
    private static String grouped(final int number) {
        return String.format(Locale.ENGLISH, "%,d", number);
    }

    private static String said(final String choice) {
        return WHOLE.equals(choice)
                ? "keep long values whole"
                : "cut long values";
    }


    // --------------------------------------------------------------------------------


    /// A field whose values are longer than the JSON parser keeps, and what cutting them does: a free-text field
    /// loses only its end; a field holding JSON, XML or pairs (the mapping's or the catalogue's reading says so) can't
    /// be read at all where it is cut, so every catalogue condition and mapped field read inside it fails there.
    ///
    /// @param field      The field (its dotted path in the record).
    /// @param records    How many sample records hold a value of it that long.
    /// @param heldAs     What it holds, read field by field (`JSON`, `XML` or `pairs`), or null for free text.
    /// @param dependants What reads inside it, said: each condition by its event type or drop rule and field, each
    ///                   mapped field by its rule.
    record LongField(String field, int records, String heldAs, List<String> dependants) {

        // The most of what reads inside a field said in the form; the rest counted.
        private static final int MOST_SAID = 10;
        // What separates a held field's name from the names inside it, in any of their spellings.
        private static final String INSIDE = "./>@[";

        /// Copies the list.
        LongField {
            dependants = List.copyOf(dependants);
        }

        /// @param longest  The longest values, as [JsonStringValues#longStrings] gives them.
        /// @param mapping  The draft's mapping (its held fields, pairs and rules).
        /// @param notesNow The build's source notes (its catalogue, its reading, and the conditions its check found
        ///                 read inside a field the cut leaves unreadable), or empty.
        /// @return Each long field once, as first listed.
        static List<LongField> of(final List<Map<String, Object>> longest,
                                  final Map<String, Object> mapping,
                                  final Map<String, Object> notesNow) {
            final Map<String, String> held = new LinkedHashMap<>();
            final Map<String, List<String>> pairNames = new LinkedHashMap<>();
            heldFields(mapping, held, pairNames);
            final Map<String, Object> reading = JsonValues.mapOrEmpty(CatalogueEventTypesTool.confirming(notesNow)
                    .get(CatalogueEventTypesTool.READING));
            heldFields(reading, held, pairNames);
            CatalogueEventTypesTool.heldCuts(notesNow)
                    .forEach(cut -> held.putIfAbsent(String.valueOf(cut.get("held")), "JSON"));
            final Catalogue catalogue = SourceNotes.catalogue(notesNow);
            final List<LongField> out = new ArrayList<>();
            final Set<String> seen = new LinkedHashSet<>();
            for (final Map<String, Object> entry : longest) {
                final String field = String.valueOf(entry.get("field"));
                if (!seen.add(field)) {
                    continue;
                }
                final int records = entry.get(JsonStringValues.RECORDS) instanceof final Number number
                        ? number.intValue()
                        : 1;
                final String heldAs = held.get(field);
                out.add(new LongField(field, records, heldAs, heldAs == null
                        ? List.of()
                        : dependants(field, pairNames.getOrDefault(field, List.of()), catalogue, notesNow,
                                mapping)));
            }
            return out;
        }

        /// @return True when something reads inside the field, so cutting it fails there.
        boolean hasDependants() {
            return !dependants.isEmpty();
        }

        /// @return What cutting does to the field, said for the form.
        String cutSaid() {
            final String where = "'" + field + "' (" + records + " sample record" + (records == 1
                    ? ""
                    : "s") + ")";
            if (heldAs == null) {
                return where + " is free text: cut, only its end is lost.";
            }
            return where + " holds " + heldAs + " read field by field: cut, it can't be read at all on those "
                   + "records" + (dependants.isEmpty()
                    ? ", though nothing here reads inside it."
                    : ", so these fail there: " + listed() + ".");
        }

        /// @return What fails where the field is cut, said for the documentation; empty when nothing reads inside it.
        Optional<String> lostWhenCut() {
            return dependants.isEmpty()
                    ? Optional.empty()
                    : Optional.of("inside '" + field + "' (" + records + " sample record" + (records == 1
                    ? ""
                    : "s") + "): " + listed());
        }

        private String listed() {
            final List<String> said = dependants.subList(0, Math.min(MOST_SAID, dependants.size()));
            return String.join("; ", said) + (dependants.size() > said.size()
                    ? "; and " + (dependants.size() - said.size()) + " more"
                    : "");
        }

        // The held fields a mapping or reading names: JSON, XML, and the fields pairs are read from (with the pairs'
        // names, which name what is read inside them).
        private static void heldFields(final Map<String, Object> reading,
                                       final Map<String, String> held,
                                       final Map<String, List<String>> pairNames) {
            JsonValues.strings(reading.get("json_fields")).forEach(name -> held.putIfAbsent(name, "JSON"));
            JsonValues.strings(reading.get("xml_fields")).forEach(name -> held.putIfAbsent(name, "XML"));
            for (final Map<String, Object> pairs : JsonValues.maps(reading.get("pairs"))) {
                final String name = ToolText.str(pairs.get("field"));
                if (NullSafe.isBlankString(name)) {
                    continue;
                }
                held.putIfAbsent(name, "pairs");
                final List<String> names = pairNames.computeIfAbsent(name, key -> new ArrayList<>());
                names.addAll(JsonValues.strings(pairs.get("keys")));
                JsonValues.mapOrEmpty(pairs.get("names")).values().forEach(value -> names.add(String.valueOf(value)));
            }
        }

        // What reads inside a held field: the catalogue's conditions (and those its check found read inside a field
        // the cut leaves unreadable), and the mapping's fields.
        private static List<String> dependants(final String field,
                                               final List<String> pairNames,
                                               final Catalogue catalogue,
                                               final Map<String, Object> notesNow,
                                               final Map<String, Object> mapping) {
            final Set<String> out = new LinkedHashSet<>();
            if (catalogue != null) {
                for (final EventType type : catalogue.eventTypes()) {
                    for (final Way way : type.recognisedBy()) {
                        for (final Condition condition : way.when()) {
                            if (readsInside(field, pairNames, condition.field())) {
                                out.add(conditionSaid(type.drop(), type.typeId(), condition.field()));
                            }
                        }
                    }
                }
            }
            for (final Map<String, Object> cut : CatalogueEventTypesTool.heldCuts(notesNow)) {
                if (field.equals(String.valueOf(cut.get("held")))) {
                    out.add(conditionSaid(Boolean.TRUE.equals(cut.get("drop")), String.valueOf(cut.get(
                            CatalogueProposals.TYPE_ID)), String.valueOf(cut.get("field"))));
                }
            }
            for (final Map<String, Object> rule : JsonValues.maps(mapping.get("events"))) {
                for (final Map<String, Object> entry : JsonValues.maps(rule.get("fields"))) {
                    final String read = ToolText.str(entry.get("field"));
                    if (readsInside(field, pairNames, read)) {
                        out.add("the mapped field " + read + " (rule '" + ToolText.str(rule.get("name")) + "')");
                    }
                }
            }
            return List.copyOf(out);
        }

        private static String conditionSaid(final boolean drop, final String typeId, final String field) {
            return (drop
                    ? "drop rule "
                    : "event type ") + typeId + "'s condition on " + field;
        }

        // Whether a field name reads inside a held field: below it in any spelling, or a pair read from it.
        private static boolean readsInside(final String held, final List<String> pairNames, final String name) {
            if (NullSafe.isBlankString(name)) {
                return false;
            }
            return name.length() > held.length() && name.startsWith(held)
                   && INSIDE.indexOf(name.charAt(held.length())) >= 0
                   || pairNames.contains(name);
        }
    }
}
