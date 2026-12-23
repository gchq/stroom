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
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.CatalogueCheck;
import stroom.ai.impl.tools.catalogue.CatalogueCheckResult;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.catalogue.Way;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.generation.Condition;
import stroom.ai.impl.tools.generation.FieldMapping;
import stroom.ai.impl.tools.processing.AcceptedErrors;
import stroom.ai.impl.tools.processing.MergedPipeline.ElementProperty;
import stroom.ai.impl.tools.sample.BinaryText;
import stroom.ai.impl.tools.sample.JsonStringValues;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Provider;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// The user's choice for JSON string values longer than Stroom's JSONParser keeps (its `stringTruncateLength`,
/// 10,000 characters by default; it cuts a longer one there and logs a Warning): kept whole, cut, or, where they are
/// binary data (an image's data URI, say: [BinaryText]), left out. A build's
/// choice is asked by `draft_translation_mapping` in a short form when its sample holds such values (or given as
/// `long_values`), and kept in the build's record ([BuildRecords#rememberLongValues]), so the tools follow it:
///
/// * **whole**: `create_pipeline` (and `update_pipeline`, on a pipeline made before) sets the build's JSON parser's
///   `stringTruncateLength` past the longest value ([#parserLimit]);
/// * **cut**: the parser's Warning is benign in triage for the build's pipelines ([#accepted]), so a step can be
///   clean and processing go ahead, and `write_documentation` records it with the errors the user accepted;
/// * **leave_out** (recommended where a long field's values are binary data): each
///   entry reading a binary field is given `transform: leave_out`, which writes a long value's media type and length
///   (`[left out: image/png, 6370070 characters]`), not the value; the parser's limit is raised as for whole, so
///   the lengths are true and the rest is read whole, and the local check and stepping read it as processing does.
///
/// With no choice recorded, the Warning stays for review, its reason naming `long_values`; a choice said only in the
/// chat ("Cut them") is not kept, and `create_processor_filter` is refused for want of a clean step.
final class LongValues {

    /// The draft's argument giving the user's choice: [#WHOLE], [#CUT] or [#LEAVE_OUT].
    static final String ARG = "long_values";
    /// Keep the values whole: the JSON parser's limit raised past them.
    static final String WHOLE = "whole";
    /// Cut the values at the JSON parser's limit.
    static final String CUT = "cut";
    /// Leave binary values out: each written as its media type and length, the JSON parser's limit raised past them.
    static final String LEAVE_OUT = "leave_out";
    /// The choices, in the order the argument lists them.
    static final List<String> CHOICES = List.of(WHOLE, CUT, LEAVE_OUT);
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
    // inside a held field cut.
    private static final String CUT_LOSES = "cut_loses";
    // The binary fields left out, kept with a choice to leave them out.
    private static final String LEFT_OUT = "left_out";
    private static final String JSON_PARSER = "JSONParser";
    private static final String RECOMMENDED = " (recommended)";
    // The key of the mark of the long fields' table shown before the form ([ShownAgain#showFirst]).
    private static final String SHOWN = "long_values_shown";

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
    /// @param result  The draft's result (its `long_strings`, `mapping` and `notes`), changed in place: `long_values`
    ///                says the choice.
    /// @param notesNow The build's source notes (its catalogue, its reading, and the conditions its check found read
    ///                 inside a field the cut leaves unreadable), or empty: a field holding JSON, XML or pairs that is
    ///                 cut can't be read at all on those records, so the form names every condition and mapped field
    ///                 read inside it, and after a cut the documentation names what fails.
    /// @param startedMs When the call started, before its own work, in epoch milliseconds: the long fields' table
    ///                  shown before the form ([ShownAgain#showFirst]) is in view for it if shown within
    ///                  [ShownAgain#SHOWN_FRESH_MS] of it.
    /// @return The result showing the long fields' table before the form, for a client over /mcp: the call stops
    /// there, the form follows on the next call; empty otherwise.
    /// @throws ToolRefusal if `long_values` isn't one of the choices, is given without a build, or differs from the
    ///                     choice recorded without `user_changed`.
    @SuppressWarnings("checkstyle:ParameterNumber")
    static Optional<Map<String, Object>> apply(final ToolCall call,
                                               final ToolCallContext context,
                                               final Consent consent,
                                               final BuildRecords records,
                                               final String build,
                                               final Map<String, Object> result,
                                               final Map<String, Object> notesNow,
                                               final long startedMs) {
        final String given = given(call);
        final List<Map<String, Object>> longest = JsonStringValues.longStringsOf(result);
        if (given != null && NullSafe.isBlankString(build)) {
            throw new ToolRefusal("long_values is kept with a build: give build= too");
        }
        if (NullSafe.isBlankString(build) || (longest.isEmpty() && given == null)) {
            return Optional.empty();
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
        if (choice == null && !longest.isEmpty() && context.userQuestions().canAsk()) {
            // The long fields shown before the form, its message short.
            final Optional<Map<String, Object>> showing = ShownAgain.showFirst(call, context, consent, records,
                    build, SHOWN, detail(longest, fields), startedMs, "a short form asks the user whether to keep "
                                                                      + "the long values whole or cut them.");
            if (showing.isPresent()) {
                return showing;
            }
            choice = asked(call, context, consent, longest, fields).orElse(null);
            how = "form";
        }
        if (choice == null) {
            // No form here: the agent asks, and records the answer with long_values.
            replaceNote(result, JsonStringValues.askNote(longest));
            return Optional.empty();
        }
        // The longest value seen, in this sample or one drafted before.
        final int recordedLength = recorded != null && recorded.get(LONGEST) instanceof final Number number
                ? number.intValue()
                : 0;
        final int length = Math.max(JsonStringValues.longestLength(longest), recordedLength);
        final Integer limit = readsWhole(choice) && length > JsonStringValues.DEFAULT_TRUNCATE_LENGTH
                ? JsonStringValues.wholeLimit(length)
                : null;
        final List<String> binary = longest.isEmpty() && recorded != null
                ? JsonValues.strings(recorded.get(LEFT_OUT))
                : fields.stream().filter(LongField::isBinary).map(LongField::field).toList();
        if (recorded == null || !choice.equals(recordedChoice) || !sameLimit(recorded, limit)
            || LEAVE_OUT.equals(choice) && !binary.equals(JsonValues.strings(recorded.get(LEFT_OUT)))) {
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
            if (LEAVE_OUT.equals(choice)) {
                kept.put(LEFT_OUT, binary);
            }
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
        if (LEAVE_OUT.equals(choice)) {
            chosen.put(LEFT_OUT, binary);
            leaveOut(JsonValues.mapOrEmpty(result.get("mapping")), binary, result);
        }
        result.put(ARG, chosen);
        if (!longest.isEmpty()) {
            replaceNote(result, switch (choice) {
                case WHOLE -> JsonStringValues.wholeNote(longest, limit);
                case LEAVE_OUT -> JsonStringValues.leaveOutNote(longest, limit);
                default -> JsonStringValues.cutNote(longest);
            });
        }
        return Optional.empty();
    }

    // A choice that reads the values whole: kept whole, or binary values left out (their lengths written).
    private static boolean readsWhole(final String choice) {
        return WHOLE.equals(choice) || LEAVE_OUT.equals(choice);
    }

    /// Gives each entry of the draft's mapping reading a field left out the transform `leave_out` (a long value
    /// written as its media type and length: [BinaryText#leftOut]), unless it has another, and says in the draft's
    /// notes which were given it, and which fields no entry reads (to give it where one is mapped). An entry in a
    /// group (`for_each`) reads its field below the group's array: `messages[].files[].url`, as
    /// [JsonStringValues#longStrings] names it.
    ///
    /// @param mapping The draft's mapping, changed in place.
    /// @param fields  The binary fields left out.
    /// @param result  The draft's result: its notes added to.
    static void leaveOut(final Map<String, Object> mapping,
                         final List<String> fields,
                         final Map<String, Object> result) {
        if (fields.isEmpty()) {
            return;
        }
        final Set<String> read = new LinkedHashSet<>();
        final Set<String> kept = new LinkedHashSet<>();
        final List<Map<String, Object>> entries = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        JsonValues.maps(mapping.get("events")).forEach(rule -> entries.addAll(JsonValues.maps(rule.get("fields"))));
        entries.forEach(entry -> leaveOut(entry, "", fields, read, kept));
        final List<Object> notes = new ArrayList<>(JsonValues.listOrEmpty(result.get("notes")));
        if (!read.isEmpty()) {
            notes.add("The user chose to leave binary data out: the entries reading " + quoted(read) + " have "
                      + "transform " + FieldMapping.LEAVE_OUT + ", writing a long value as its media type and length "
                      + "('[left out: image/png, 6370070 characters]'), not the value.");
        }
        if (!kept.isEmpty()) {
            notes.add(quoted(kept) + " read with another transform: the binary data is written as it is there.");
        }
        final List<String> unmapped = fields.stream().filter(field -> !read.contains(field) && !kept.contains(field))
                .toList();
        if (!unmapped.isEmpty()) {
            notes.add(quoted(unmapped) + " (binary data the user chose to leave out) is read by no entry: where one is "
                      + "mapped, give its entry transform " + FieldMapping.LEAVE_OUT + ".");
        }
        result.put("notes", notes);
    }

    // An entry, or a group's entries, given leave_out where it reads a field left out; prefix the group's path.
    private static void leaveOut(final Map<String, Object> entry,
                                 final String prefix,
                                 final List<String> fields,
                                 final Set<String> read,
                                 final Set<String> kept) {
        if (entry.get("for_each") instanceof final Map<?, ?> forEach) {
            final String array = ToolText.str(forEach.get("array"));
            final String inner = NullSafe.isBlankString(array)
                    ? prefix
                    : prefix + array + "[].";
            JsonValues.maps(entry.get("fields")).forEach(field -> leaveOut(field, inner, fields, read, kept));
            return;
        }
        if (!(entry.get("field") instanceof final String field)) {
            return;
        }
        final String path = "record".equals(entry.get("scope"))
                ? field
                : prefix + field;
        if (!fields.contains(path)) {
            return;
        }
        final Object transform = entry.get("transform");
        if (transform == null || FieldMapping.LEAVE_OUT.equals(transform)) {
            entry.put("transform", FieldMapping.LEAVE_OUT);
            read.add(path);
        } else {
            kept.add(path);
        }
    }

    private static String quoted(final Collection<String> fields) {
        return String.join(", ", fields.stream().map(field -> "'" + field + "'").toList());
    }

    /// @param records The build records.
    /// @param build   A build, or null.
    /// @return The choice recorded for the build: `choice`, `limit` (kept whole), `longest`, `fields`, `how` and
    /// `recorded` (its date); empty when none is, or it can't be read.
    static Optional<Map<String, Object>> recorded(final BuildRecords records, final String build) {
        try {
            return records.longValues(build)
                    .filter(kept -> CHOICES.contains(String.valueOf(kept.get(CHOICE))));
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
                .filter(kept -> readsWhole(String.valueOf(kept.get(CHOICE))) && kept.get(LIMIT) instanceof Number)
                .map(kept -> (int) Math.min(Integer.MAX_VALUE, ((Number) kept.get(LIMIT)).longValue()))
                .orElse(JsonStringValues.DEFAULT_TRUNCATE_LENGTH);
    }

    /// @param records The build records, or null.
    /// @param build   The build, or null.
    /// @return The fields the user's choice for long values was made over (their values seen past the parser's
    /// cut); none when no choice is recorded, or the records can't be read.
    static List<String> longFields(final Provider<BuildRecords> records, final String build) {
        if (records == null || NullSafe.isBlankString(build)) {
            return List.of();
        }
        try {
            return recorded(records.get(), build)
                    .map(kept -> JsonValues.strings(kept.get(FIELDS)))
                    .orElse(List.of());
        } catch (final RuntimeException e) {
            LOGGER.debug(() -> LogUtil.message("No long values fields read for {}: {}", build, e.getMessage()));
            return List.of();
        }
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
                .filter(kept -> readsWhole(String.valueOf(kept.get(CHOICE))) && kept.get(LIMIT) instanceof Number);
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
                .filter(kept -> readsWhole(String.valueOf(kept.get(CHOICE))))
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
        final String choice = String.valueOf(kept.get(CHOICE));
        return "Build '" + build + "' " + (LEAVE_OUT.equals(choice)
                ? "leaves binary values longer than the JSON parser's default limit out (each written as its media "
                  + "type and length, which reads them whole)"
                : "keeps string values longer than the JSON parser's default limit whole") + ", by the user's choice "
               + "(draft_translation_mapping long_values=" + choice + ", recorded " + kept.get(RECORDED) + "): "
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
        return recorded(records, build).map(kept -> switch (String.valueOf(kept.get(CHOICE))) {
            case CUT -> "String values longer than the JSON parser keeps" + fieldsSaid(kept) + " are cut at "
                        + JsonStringValues.DEFAULT_TRUNCATE_LENGTH + " characters, by the user's choice (recorded "
                        + kept.get(RECORDED) + "); the parser's Warning is recorded under Errors as accepted."
                        + lostSaid(kept) + " The tool writes it in Open items.";
            case LEAVE_OUT -> "Binary data longer than the JSON parser's default limit" + leftOutSaid(kept) + " is "
                              + "left out of the Events, by the user's choice (recorded " + kept.get(RECORDED)
                              + "): each value is written as its media type and length ('[left out: image/png, "
                              + "6370070 characters]'), not the value; the parser's " + PARSER_PROPERTY + " is set "
                              + "to " + kept.getOrDefault(LIMIT, "past the longest value") + " so the lengths are "
                              + "true. The tool writes it in Open items.";
            default -> "String values longer than the JSON parser's default limit" + fieldsSaid(kept) + " are kept "
                       + "whole, by the user's choice (recorded " + kept.get(RECORDED) + "), its " + PARSER_PROPERTY
                       + " set to " + kept.getOrDefault(LIMIT, "past the longest value") + ".";
        });
    }

    /// @param records The build records.
    /// @param build   A build, or null.
    /// @return The line the tool writes in the pipeline documentation's Open items for the build's long values: those
    ///         cut or left out, as the user chose; empty where none are (kept whole, or no choice recorded).
    static Optional<String> openItem(final BuildRecords records, final String build) {
        return recorded(records, build).flatMap(kept -> switch (String.valueOf(kept.get(CHOICE))) {
            case CUT -> Optional.of("String values longer than the JSON parser keeps" + fieldsSaid(kept) + " are cut "
                                    + "at " + grouped(JsonStringValues.DEFAULT_TRUNCATE_LENGTH) + " characters, by "
                                    + "the user's choice (recorded " + kept.get(RECORDED) + ")." + lostSaid(kept));
            case LEAVE_OUT -> Optional.of("Binary data longer than the JSON parser's default limit" + leftOutSaid(kept)
                                          + " is left out of the Events, by the user's choice (recorded "
                                          + kept.get(RECORDED) + "): each value is written as its media type and "
                                          + "length, not the value.");
            default -> Optional.empty();
        });
    }

    private static String leftOutSaid(final Map<String, Object> kept) {
        final List<String> fields = JsonValues.strings(kept.get(LEFT_OUT));
        return fields.isEmpty()
                ? fieldsSaid(kept)
                : " (" + String.join(", ", fields) + ")";
    }

    // The choice given as long_values, or null.
    private static String given(final ToolCall call) {
        final Object raw = ToolArgs.raw(call, ARG);
        if (raw == null) {
            return null;
        }
        final String value = String.valueOf(raw).strip().toLowerCase(Locale.ENGLISH);
        if (!CHOICES.contains(value)) {
            throw new ToolRefusal("long_values is whole (raise the JSON parser's stringTruncateLength past the "
                                  + "longest value), cut (the parser cuts each at its limit) or leave_out (binary "
                                  + "data written as its media type and length), as the user chose");
        }
        return value;
    }

    // The user's answer in a short form; empty when no form can be shown. The recommended answer is listed first
    // and marked: binary data left out, else kept whole where cutting leaves a held field unreadable that something
    // reads inside, else cut. What cutting does to each long field (or that it is binary data) is shown before the
    // form, its message short, for every client.
    private static Optional<String> asked(final ToolCall call,
                                          final ToolCallContext context,
                                          final Consent consent,
                                          final List<Map<String, Object>> longest,
                                          final List<LongField> fields) {
        final Map<String, String> answers = answers(longest, fields);
        return consent.choose(call, context.formTitled("Long values"), ToolName.DRAFT_TRANSLATION_MAPPING.id(),
                        shortQuestion(longest, fields),
                        List.copyOf(answers.keySet()), "Values longer than the JSON parser keeps")
                .map(answers::get);
    }

    /// The form's answers, each to the choice it stands for, the recommended one first and marked so (as the other
    /// forms mark theirs, e.g. `All of it (recommended)`): leave binary data out where
    /// a long field's values are binary (only then offered), else keep them whole where cutting leaves a held field
    /// unreadable that something reads inside, else cut them. The limit offered is [JsonStringValues#wholeLimit] of
    /// the longest value.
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
        if (fields.stream().anyMatch(LongField::isBinary)) {
            byChoice.put(LEAVE_OUT, "Leave the binary data out (write each value's media type and length)");
        }
        final String recommended = recommended(fields);
        final Map<String, String> answers = new LinkedHashMap<>();
        answers.put(byChoice.get(recommended) + RECOMMENDED, recommended);
        byChoice.forEach((choice, answer) -> {
            if (!choice.equals(recommended)) {
                answers.put(answer, choice);
            }
        });
        return answers;
    }

    /// The form's question, for the agent to ask in the chat where no form can (a client without forms): the
    /// question, its answers, and the call that keeps the user's answer.
    ///
    /// @param result   A draft's result (its `long_strings` and `mapping`).
    /// @param notesNow The build's source notes, or empty.
    /// @param keptBy   The call that keeps the answer, given `long_values=<choice>`.
    /// @return The question to ask; empty where the draft holds no long values.
    static Optional<String> askedInChat(final Map<String, Object> result,
                                        final Map<String, Object> notesNow,
                                        final String keptBy) {
        final List<Map<String, Object>> longest = JsonStringValues.longStringsOf(result);
        if (longest.isEmpty()) {
            return Optional.empty();
        }
        final List<LongField> fields = LongField.of(longest, JsonValues.mapOrEmpty(result.get("mapping")),
                NullSafe.map(notesNow));
        final Map<String, String> answers = answers(longest, fields);
        final String choices = String.join("|", new LinkedHashSet<>(answers.values()));
        return Optional.of("Ask the user in the chat: \"" + question(longest, fields) + "\" ("
                           + String.join("; ", answers.keySet()) + "), then call " + keptBy + " with " + ARG + "="
                           + choices + ": their answer is kept for the build, and the draft follows it.");
    }

    /// The form's short message, the long fields shown before it ([#detail]: form wording short, supporting detail in
    /// the chat before the form).
    ///
    /// @param longest The longest values, as [JsonStringValues#longStrings] gives them.
    /// @param fields  What cutting does to each long field ([LongField#of]).
    /// @return The message, e.g. `Some values are longer than Stroom's JSON parser keeps (10,000 characters; the
    /// longest 52,113). Keep them whole or cut them? The fields are listed above.`
    static String shortQuestion(final List<Map<String, Object>> longest, final List<LongField> fields) {
        return "Some values are longer than Stroom's JSON parser keeps ("
               + grouped(JsonStringValues.DEFAULT_TRUNCATE_LENGTH) + " characters; the longest "
               + grouped(JsonStringValues.longestLength(longest)) + "). " + (fields.stream().anyMatch(
                LongField::isBinary)
                ? "Keep them whole, cut them, or leave the binary data out?"
                : "Keep them whole or cut them?") + " The fields are listed above.";
    }

    /// What the form is about, shown before it: each long field, its sample records and what cutting does to it, as a
    /// table, and why the recommended answer is recommended under it.
    ///
    /// @param longest The longest values, as [JsonStringValues#longStrings] gives them.
    /// @param fields  What cutting does to each long field ([LongField#of]).
    /// @return The detail, as Markdown.
    static String detail(final List<Map<String, Object>> longest, final List<LongField> fields) {
        final StringBuilder out = new StringBuilder("### Values longer than Stroom's JSON parser keeps ("
                                                    + grouped(JsonStringValues.DEFAULT_TRUNCATE_LENGTH)
                                                    + " characters)\n\n| Field | Sample records | If cut |\n"
                                                    + "|---|---|---|\n");
        fields.forEach(field -> out.append("| ").append(CatalogueTables.cell(field.field())).append(" | ")
                .append(field.records()).append(" | ").append(CatalogueTables.cell(field.cutEffect()))
                .append(" |\n"));
        out.append('\n').append(recommendation(fields));
        return out.toString();
    }

    /// The question the agent asks in the chat where no form can be shown ([#askedInChat]): the long fields, what
    /// cutting does to each, and the recommendation.
    ///
    /// @param longest The longest values, as [JsonStringValues#longStrings] gives them.
    /// @param fields  What cutting does to each long field ([LongField#of]).
    /// @return The question.
    static String question(final List<Map<String, Object>> longest, final List<LongField> fields) {
        final String names = String.join(", ", fields.stream().map(LongField::field).toList());
        final List<String> said = new ArrayList<>();
        final boolean binary = fields.stream().anyMatch(LongField::isBinary);
        said.add("Some values are longer than Stroom's JSON parser keeps ("
                 + grouped(JsonStringValues.DEFAULT_TRUNCATE_LENGTH) + " characters): " + names + ", the longest "
                 + grouped(JsonStringValues.longestLength(longest)) + " characters. Keep them whole, " + (binary
                ? "cut them, or leave the binary data out?"
                : "or cut them?"));
        fields.forEach(field -> said.add(field.cutSaid()));
        said.add(recommendation(fields));
        return String.join("\n", said);
    }

    // Why the recommended answer is recommended.
    private static String recommendation(final List<LongField> fields) {
        final List<String> read = fields.stream()
                .filter(LongField::decisive)
                .map(field -> "'" + field.field() + "'")
                .toList();
        return LEAVE_OUT.equals(recommended(fields))
                ? "Recommended: leave the binary data out: each value written as its media type and length, not the "
                  + "value, the rest read whole."
                : WHOLE.equals(recommended(fields))
                ? "Recommended: keep them whole, as what reads " + String.join(", ", read) + " goes otherwise on "
                  + "the records where it is cut."
                : fields.stream().anyMatch(LongField::hasDependants)
                        ? "Recommended: cut them, as no sampled record goes otherwise as cut; keep them whole if "
                          + "what may lie past the cut matters."
                        : "Recommended: cut them, as nothing reads inside them or past the cut.";
    }

    // Leave out where a long field is binary data (the rest is read whole, so nothing read inside is lost); else
    // keep whole where cutting leaves a held field unreadable that something reads inside; else cut.
    private static String recommended(final List<LongField> fields) {
        if (fields.stream().anyMatch(LongField::isBinary)) {
            return LEAVE_OUT;
        }
        return fields.stream().anyMatch(LongField::decisive)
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
        return switch (choice) {
            case WHOLE -> "keep long values whole";
            case LEAVE_OUT -> "leave binary data out";
            default -> "cut long values";
        };
    }


    // --------------------------------------------------------------------------------


    /// A field whose values are longer than the JSON parser keeps, and what cutting them does: a free-text field
    /// loses only its end, which a condition reading its end may need; a field holding JSON, XML or pairs (the
    /// mapping's or the catalogue's reading says so) can't be read at all where it is cut, so every catalogue
    /// condition and mapped field read inside it fails there.
    ///
    /// @param field      The field (its dotted path in the record).
    /// @param records    How many sample records hold a value of it that long.
    /// @param heldAs     What it holds, read field by field (`JSON`, `XML` or `pairs`), or null for free text.
    /// @param dependants What the cut decides, said: each condition by its event type or drop rule and field (on the
    ///                   field itself, how), each mapped field read inside it by its rule.
    /// @param decisive   True when cutting surely changes what is read: something reads inside a held field, or a
    ///                   condition on the field went otherwise as cut on a sampled record.
    /// @param binary     What binary data its longest value is (`image/png, 4.6 MB`: [BinaryText#binarySaid]), or
    ///                   null where it is none.
    record LongField(String field, int records, String heldAs, List<String> dependants, boolean decisive,
                     String binary) {

        // The most of what the cut decides said in the form; the rest counted.
        private static final int MOST_SAID = 10;
        // What separates a held field's name from the names inside it, in any of their spellings.
        private static final String INSIDE = "./>@[";
        private static final String KIND = "kind";
        private static final String HELD = "held";

        /// Copies the list.
        LongField {
            dependants = List.copyOf(dependants);
        }

        /// @param longest  The longest values, as [JsonStringValues#longStrings] gives them.
        /// @param mapping  The draft's mapping (its held fields, pairs and rules).
        /// @param notesNow The build's source notes (its catalogue, its reading, and the conditions its check found
        ///                 the cut may decide), or empty.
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
            final List<Map<String, Object>> cuts = CatalogueEventTypesTool.heldCuts(notesNow);
            cuts.stream()
                    .filter(cut -> CatalogueCheckResult.HeldCut.HELD.equals(cut.getOrDefault(KIND,
                            CatalogueCheckResult.HeldCut.HELD)))
                    .forEach(cut -> held.putIfAbsent(String.valueOf(cut.get(HELD)), "JSON"));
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
                final Map<String, String> found = new LinkedHashMap<>();
                final boolean decided = dependants(field, heldAs, pairNames.getOrDefault(field, List.of()),
                        catalogue, cuts, mapping, found);
                out.add(new LongField(field, records, heldAs, List.copyOf(found.values()),
                        decided || heldAs != null && !found.isEmpty(), entry.get(JsonStringValues.BINARY) instanceof
                        final String said
                        ? said
                        : null));
            }
            return out;
        }

        /// @return True when the field's values are binary data.
        boolean isBinary() {
            return binary != null;
        }

        /// @return True when something reads inside the field or past its cut.
        boolean hasDependants() {
            return !dependants.isEmpty();
        }

        /// @return What cutting does to the field, said for the question asked in the chat (where no form can be).
        String cutSaid() {
            final String where = "'" + field + "' (" + records + " sample record" + (records == 1
                    ? ""
                    : "s") + ")";
            if (binary != null) {
                return where + " holds binary data (" + binary + "): leave out recommended.";
            }
            return where + (heldAs == null
                    ? " is "
                    : " holds ") + cutEffect();
        }

        /// @return What cutting does to the field, for the table shown before the form, e.g. `free text: cut, only
        /// its end is lost.`
        String cutEffect() {
            if (binary != null) {
                return "binary data (" + binary + "): leave out recommended.";
            }
            if (heldAs == null) {
                return "free text: cut, only its end is lost" + (dependants.isEmpty()
                        ? "."
                        : ", which these read: " + listed() + ".");
            }
            return heldAs + " read field by field: cut, it can't be read at all on those records"
                   + (dependants.isEmpty()
                    ? ", though nothing here reads inside it."
                    : ", so these fail there: " + listed() + ".");
        }

        /// @return What fails where the field is cut, said for the documentation; empty when nothing reads inside it
        /// or past its cut.
        Optional<String> lostWhenCut() {
            return dependants.isEmpty()
                    ? Optional.empty()
                    : Optional.of((heldAs == null
                    ? "'"
                    : "inside '") + field + "' (" + records + " sample record" + (records == 1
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

        // What the cut decides of a long field, into found by what it is of: inside a held field, the catalogue's
        // conditions and the mapping's fields; on the field itself, the catalogue's conditions that read past the
        // cut ([CatalogueCheck#readsPastCut]) and those the check found go otherwise as cut. True when one went
        // otherwise as cut on a sampled record.
        private static boolean dependants(final String field,
                                          final String heldAs,
                                          final List<String> pairNames,
                                          final Catalogue catalogue,
                                          final List<Map<String, Object>> cuts,
                                          final Map<String, Object> mapping,
                                          final Map<String, String> found) {
            if (catalogue != null) {
                for (final EventType type : catalogue.eventTypes()) {
                    for (final Way way : type.recognisedBy()) {
                        for (final Condition condition : way.when()) {
                            final String on = condition.field();
                            if (heldAs != null && readsInside(field, pairNames, on)) {
                                found.putIfAbsent(type.typeId() + "|" + on, conditionSaid(type.drop(),
                                        type.typeId(), on));
                            } else if (field.equals(on) && CatalogueCheck.readsPastCut(condition,
                                    JsonStringValues.DEFAULT_TRUNCATE_LENGTH)) {
                                found.putIfAbsent(type.typeId() + "|" + on, conditionSaid(type.drop(),
                                        type.typeId(), on) + " (may depend on what lies past the cut)");
                            }
                        }
                    }
                }
            }
            boolean decided = false;
            for (final Map<String, Object> cut : cuts) {
                if (!field.equals(String.valueOf(cut.get(HELD)))) {
                    continue;
                }
                final String kind = String.valueOf(cut.getOrDefault(KIND, CatalogueCheckResult.HeldCut.HELD));
                final String typeId = String.valueOf(cut.get(CatalogueProposals.TYPE_ID));
                final String on = String.valueOf(cut.get("field"));
                final String said = conditionSaid(Boolean.TRUE.equals(cut.get("drop")), typeId, on);
                if (CatalogueCheckResult.HeldCut.CUT.equals(kind)) {
                    decided = true;
                    found.put(typeId + "|" + on, said + " (goes otherwise as cut on " + cut.get("decided")
                                                 + " sample record(s))");
                } else if (CatalogueCheckResult.HeldCut.MAY.equals(kind)) {
                    found.putIfAbsent(typeId + "|" + on, said + " (may depend on what lies past the cut)");
                } else {
                    found.putIfAbsent(typeId + "|" + on, said);
                }
            }
            if (heldAs != null) {
                for (final Map<String, Object> rule : JsonValues.maps(mapping.get("events"))) {
                    for (final Map<String, Object> entry : JsonValues.maps(rule.get("fields"))) {
                        final String read = ToolText.str(entry.get("field"));
                        if (readsInside(field, pairNames, read)) {
                            found.putIfAbsent("mapped|" + read, "the mapped field " + read + " (rule '"
                                                                + ToolText.str(rule.get("name")) + "')");
                        }
                    }
                }
            }
            return decided;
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
