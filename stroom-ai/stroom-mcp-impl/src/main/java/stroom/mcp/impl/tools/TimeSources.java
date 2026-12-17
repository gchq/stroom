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
import stroom.ai.impl.tools.generation.ZoneSource;
import stroom.ai.impl.tools.sample.FieldNames;
import stroom.ai.impl.tools.sample.TimePatterns;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/// Where the time of records that give none, or the date of times that have none, comes from: the user's choice,
/// asked in a form (or given as `time_source` / `date_source`), never assumed. The stream's received or created time
/// is an approximation of when its events happened, so it is offered, not defaulted; a date in the file's name is
/// offered when the sample streams' `RemoteFile` holds one.
///
/// A date joined with each record's time of day is rolled over midnight (`rollover`), as a log's lines cross it. A
/// time read with no zone or offset is read in the zone the user says (`time_zone`), never assumed to be UTC. A
/// build's zone is kept in its record ([BuildRecords#rememberTimeZone]), so a redraft of the build reads its times in
/// the zone chosen before rather than asking again; `time_zone=` given changes it.
final class TimeSources {

    /// The question put when records give no time.
    static final String TIME_QUESTION = "Some records have no time of their own. What should their Events' time be?";
    /// The question put when records' times have no date.
    static final String DATE_QUESTION = "Some records' times have no date. Where does their date come from?";
    /// The argument giving the answer to [#TIME_QUESTION]: `received`, `created` or `none`.
    static final String TIME_SOURCE_ARG = "time_source";
    /// The argument giving the answer to [#DATE_QUESTION]: `received`, `created`, `file_name` or `none`.
    static final String DATE_SOURCE_ARG = "date_source";
    /// The question put when times have no zone.
    static final String ZONE_QUESTION = "Some times have no time zone or offset. Which zone does the source write "
                                        + "them in?";
    /// The argument giving the answer to [#ZONE_QUESTION]: an IANA name or an offset, or `field:NAME` or
    /// `meta:NAME` (`|ZONE` the default, UTC when none) for each record's own zone.
    static final String TIME_ZONE_ARG = "time_zone";
    /// The zone form's last option, which shows the box to type another zone in.
    static final String OTHER_ZONE = "Another zone (type it)";
    /// The title of the zone form's box for another zone.
    static final String TYPED_ZONE = "The zone (an IANA name, e.g. Australia/Sydney, or an offset, e.g. +10:00)";
    /// The typed zone's placeholder ([stroom.ai.impl.tools.FormPlaceholders]).
    static final String ZONE_PLACEHOLDER = "Australia/Sydney (the zone the source writes its times in)";
    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TimeSources.class);
    // How many times a zone typed that Stroom doesn't read is asked in one call.
    private static final int MAX_ZONE_ASKS = 3;

    // The stream meta attribute holding a stream's feed name.
    private static final String FEED_META = "Feed";
    private static final String FIELD_SOURCE = "field:";
    private static final String META_SOURCE = "meta:";

    private static final String TIME_CREATED = "EventTime/TimeCreated";
    private static final String RECEIVED = "received";
    private static final String CREATED = "created";
    private static final String FILE_NAME = "file_name";
    private static final String NONE = "none";
    private static final Pattern ISO_DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final Map<String, String> STREAM_TIMES = Map.of(RECEIVED, "ReceivedTime", CREATED,
            "CreatedTime");

    private TimeSources() {
        // Static only.
    }

    /// Asks where missing times and dates come from, and writes the answers into the draft's rules.
    ///
    /// @param call      The draft's call (its `time_source` and `date_source`).
    /// @param context   The call's context.
    /// @param consent   Asks the user in a form.
    /// @param action    The tool asking.
    /// @param records   The build records, keeping the zone the user chose for the build.
    /// @param build     The draft's build, or null (the zone then kept for no later draft).
    /// @param result    The draft's result (its `dateless_times` and `notes`).
    /// @param mapping   The draft's mapping, changed in place.
    /// @param fileNames The sample streams' `RemoteFile` headers.
    /// @param received  The sample streams' `ReceivedTime` headers.
    @SuppressWarnings("unchecked")
    static void apply(final ToolCall call,
                      final ToolCallContext context,
                      final Consent consent,
                      final String action,
                      final BuildRecords records,
                      final String build,
                      final Map<String, Object> result,
                      final Map<String, Object> mapping,
                      final List<String> fileNames,
                      final List<String> received) {
        final List<Object> notes = new ArrayList<>(JsonValues.listOrEmpty(result.get("notes")));
        final Map<String, Object> dateless = result.get(DraftMapping.DATELESS_TIMES) instanceof final Map<?, ?> map
                ? (Map<String, Object>) map
                : Map.of();
        final List<Map<String, Object>> datelessRules = dateless.isEmpty()
                ? List.of()
                : rulesOf(mapping, String.valueOf(dateless.get("variant_field")),
                        ((Map<String, String>) dateless.get("variants")).keySet().stream().toList());
        final DraftChoices kept = new DraftChoices(records, build);
        if (!datelessRules.isEmpty()) {
            dates(call, context, consent, action, kept, dateless, datelessRules, fileNames, notes);
        }
        final List<Map<String, Object>> timeless = new ArrayList<>(withoutTime(mapping));
        timeless.removeAll(datelessRules);
        if (!timeless.isEmpty()) {
            times(call, context, consent, action, kept, mapping, timeless, notes);
        }
        zones(call, context, consent, action, new ZoneRecord(records, build), result, mapping, received, notes);
        result.put("notes", notes);
    }

    // The zone of times read with no zone or offset: the user's to say (asked for by the user), never assumed. A
    // zone a field names, and an offset guessed from when Stroom received the sample, are offered. The zone the user
    // chose for the build before is used without asking.
    @SuppressWarnings("unchecked")
    private static void zones(final ToolCall call,
                              final ToolCallContext context,
                              final Consent consent,
                              final String action,
                              final ZoneRecord kept,
                              final Map<String, Object> result,
                              final Map<String, Object> mapping,
                              final List<String> received,
                              final List<Object> notes) {
        final List<Map<String, Object>> zoneless = zoneless(mapping);
        if (zoneless.isEmpty()) {
            return;
        }
        final Map<String, Object> found = result.get(DraftMapping.TIME_ZONES) instanceof final Map<?, ?> map
                ? (Map<String, Object>) map
                : Map.of();
        final Map<String, String> answers = new LinkedHashMap<>();
        answers.put("UTC", "UTC");
        if (found.get("zone_field") instanceof final String field) {
            // Asked for by the user: each record's zone read from it, not one zone for all.
            answers.put("Each record's own zone, from '" + field + "' (UTC where a record gives none)",
                    FIELD_SOURCE + field);
        }
        for (final Object zone : JsonValues.listOrEmpty(found.get("zone_names"))) {
            answers.putIfAbsent("The zone the records name: " + zone, String.valueOf(zone));
        }
        TimeZones.guess(zoneless, (Map<String, List<String>>) found.getOrDefault("examples", Map.of()), received)
                .ifPresent(guess -> answers.putIfAbsent(guess.label(), guess.offset()));
        final String where = String.join(", ", zoneless.stream().map(entry -> "'" + TimeZones.readFrom(entry) + "'")
                .distinct()
                .toList());
        if (ToolArgs.raw(call, TIME_ZONE_ARG) == null && byFeed(kept.feedZones(), zoneless, where, notes)) {
            return;
        }
        final ChosenZone choice = chosenZone(call, context, consent, action, kept, answers);
        final String chosen = choice.zone();
        if (chosen == null) {
            notes.add("The times read from " + where + " have no time zone or offset: ask the user which zone the "
                      + "source writes them in (never assume UTC), and draft again with time_zone= its IANA name "
                      + "(e.g. Australia/Sydney) or offset (+10:00). Until then Stroom reads them as UTC.");
            return;
        }
        // Chosen: the draft's notes no longer say the zone is the user's to say (seen in chat 182: the note did, and
        // the agent asked the user again in the chat).
        answeredZone(notes);
        final String asChosen = choice.earlier()
                ? ", the zone the user chose earlier for this build (time_zone= changes it)"
                : ", as the user chose";
        final Map<String, Object> source = zoneSource(chosen);
        if (source != null) {
            zoneless.forEach(entry -> entry.put("timezone", new LinkedHashMap<>(source)));
            notes.add("The times read from " + where + " are read in each record's own zone, from "
                      + (source.containsKey("field")
                    ? "field '" + source.get("field") + "'"
                    : "stream meta '" + source.get("meta") + "'") + " (" + source.get("default") + " where it gives "
                      + "none)" + asChosen + ". build_translation_xslt names the sample's zones Stroom doesn't "
                      + "read (abbreviations such as AEST): ask the user what each is and add it to the timezone's "
                      + "map; never guess one that names more than one zone (IST, CST).");
            return;
        }
        zoneless.forEach(entry -> entry.put("timezone", chosen));
        notes.add("The times read from " + where + " are read in " + chosen + asChosen + ".");
    }

    // A build of several feeds whose zones the user gave a feed at a time (compare_feeds, decided by the user
    // 2026-11-25): each record's time read in its own feed's zone, from the stream's Feed meta, the zone most feeds
    // have where a feed isn't listed; every feed in one zone, that zone. True when the zones kept settle it; false
    // when none were kept, which the build's own zone question settles.
    private static boolean byFeed(final Map<String, String> feedZones,
                                  final List<Map<String, Object>> zoneless,
                                  final String where,
                                  final List<Object> notes) {
        if (feedZones.isEmpty()) {
            return false;
        }
        if (new HashSet<>(feedZones.values()).size() == 1) {
            // Every feed in one zone, as the user said for each: that zone, asked no more.
            final String zone = feedZones.values().iterator().next();
            zoneless.forEach(entry -> entry.put("timezone", zone));
            answeredZone(notes);
            notes.add("The times read from " + where + " are read in " + zone + ", the zone the user gave each of "
                      + "this build's feeds (compare_feeds).");
            return true;
        }
        final Map<String, Long> counts = new LinkedHashMap<>();
        feedZones.values().forEach(zone -> counts.merge(zone, 1L, Long::sum));
        final String most = counts.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey)
                .orElse("UTC");
        final Map<String, Object> source = new LinkedHashMap<>();
        source.put("meta", FEED_META);
        source.put("map", new LinkedHashMap<>(feedZones));
        source.put("default", most);
        zoneless.forEach(entry -> entry.put("timezone", new LinkedHashMap<>(source)));
        answeredZone(notes);
        final List<String> each = new ArrayList<>();
        feedZones.forEach((feed, zone) -> each.add(feed + ": " + zone));
        notes.add("The times read from " + where + " are read in each feed's own zone, as the user said for this "
                  + "build (compare_feeds): " + String.join("; ", each) + " (from the stream's " + FEED_META
                  + " meta; " + most + " for a feed not listed).");
        return true;
    }

    // The draft's notes once the zone is chosen: a time's note saying only that it has none dropped, and the rest
    // kept without what says the zone is the user's to say.
    private static void answeredZone(final List<Object> notes) {
        final String asked = " " + DraftMapping.NO_ZONE;
        final List<Object> kept = new ArrayList<>();
        for (final Object note : notes) {
            if (note instanceof final String text && text.contains(asked)) {
                final String rest = text.replace(asked, "");
                if (!rest.endsWith("has no time zone or offset.")) {
                    kept.add(rest);
                }
            } else {
                kept.add(note);
            }
        }
        notes.clear();
        notes.addAll(kept);
    }

    // The answer given as time_zone= (it wins, and is kept for the build), else the zone kept for the build, else
    // asked in a form (the answer kept for the build); no zone when none of them (no forms).
    private static ChosenZone chosenZone(final ToolCall call,
                                         final ToolCallContext context,
                                         final Consent consent,
                                         final String action,
                                         final ZoneRecord kept,
                                         final Map<String, String> answers) {
        final Object given = ToolArgs.raw(call, TIME_ZONE_ARG);
        if (given != null) {
            final String zone = givenZone(String.valueOf(given).strip());
            kept.remember(zone, "given");
            return new ChosenZone(zone, false);
        }
        final Optional<String> earlier = kept.zone();
        if (earlier.isPresent()) {
            return new ChosenZone(earlier.get(), true);
        }
        return new ChosenZone(askedZone(call, context, consent, action, kept, answers), false);
    }

    // The zone asked in a form: one of the options, or another typed in the box the other-zone option shows (decided
    // by the user 2026-12-15; seen in chat 222: "Another zone: I'll name it" chose nothing, and the agent asked the
    // user again in a form of its own). A typed zone Stroom doesn't read is asked again, saying why, and after
    // MAX_ZONE_ASKS the call is refused naming it; null when no form can be shown, or the user declined it.
    private static String askedZone(final ToolCall call,
                                    final ToolCallContext context,
                                    final Consent consent,
                                    final String action,
                                    final ZoneRecord kept,
                                    final Map<String, String> answers) {
        final Map<String, Consent.OpenQuestion> questions = Map.of(TIME_ZONE_ARG, new Consent.OpenQuestion(
                ZONE_QUESTION, List.copyOf(answers.keySet()), OTHER_ZONE, TYPED_ZONE)
                .withPlaceholder(ZONE_PLACEHOLDER));
        String intro = ZONE_QUESTION;
        for (int round = 1; round <= MAX_ZONE_ASKS; round++) {
            final Optional<Map<String, String>> answered;
            try {
                // Each round a form of its own: the same question, only the intro changed, would be the same form,
                // given the answer just refused again.
                answered = consent.chooseOrTypeEach(call, context.formTitled("Time zone"), action, intro, questions,
                        round);
            } catch (final Consent.Declined e) {
                // Declined: no zone, the draft's note saying the user is to be asked, as when no form is shown.
                return null;
            }
            if (answered.isEmpty()) {
                return null;
            }
            final String answer = answered.get().get(TIME_ZONE_ARG);
            final String offered = answers.get(answer);
            if (offered != null) {
                kept.remember(offered, "form");
                return offered;
            }
            final String problem = typedZoneProblem(answer);
            if (problem == null) {
                final String typed = answer.strip();
                kept.remember(typed, "form");
                return typed;
            }
            LOGGER.debug("Time zone typed in the form not read: {}", problem);
            if (round == MAX_ZONE_ASKS) {
                throw new ToolRefusal(problem + ", so the times with no zone weren't read in it: draft again to ask "
                                      + "the user again, or with time_zone= the zone they give.");
            }
            intro = problem + ". " + ZONE_QUESTION + " (Asked again: " + (round + 1) + " of " + MAX_ZONE_ASKS + ".)";
        }
        return null;
    }

    // Why a zone typed in the form can't be used, or null if it can: an IANA name or an offset Stroom reads, or a
    // field's or meta's as time_zone= takes them.
    private static String typedZoneProblem(final String typed) {
        if (NullSafe.isBlankString(typed) || OTHER_ZONE.equals(typed)) {
            return "'" + OTHER_ZONE + "' was chosen, but no zone was typed";
        }
        try {
            givenZone(typed.strip());
            return null;
        } catch (final ToolRefusal e) {
            return "'" + typed.strip() + "' is not a time zone Stroom reads (an IANA name such as Australia/Sydney, "
                   + "or an offset such as +10:00)";
        }
    }

    // A zone given as time_zone=, checked: a fixed zone Stroom reads, or a field's or meta's.
    private static String givenZone(final String zone) {
        if (zone.startsWith(FIELD_SOURCE) || zone.startsWith(META_SOURCE)) {
            zoneSource(zone);
            return zone;
        }
        if (ZoneSource.unreadable(zone)) {
            throw new ToolRefusal("time_zone '" + zone + "' is not a time zone Stroom reads: give an IANA name "
                                  + "(e.g. Australia/Sydney, UTC), an offset (+10:00), or field:NAME or "
                                  + "meta:NAME for each record's own zone (field:tz|UTC for a default other "
                                  + "than UTC)");
        }
        return zone;
    }

    // A zone read record by record, as time_zone= or the form gives it (field:NAME or meta:NAME, `|ZONE` the default,
    // UTC when none): the mapping's timezone object; null for a fixed zone.
    private static Map<String, Object> zoneSource(final String chosen) {
        final boolean field = chosen.startsWith(FIELD_SOURCE);
        if (!field && !chosen.startsWith(META_SOURCE)) {
            return null;
        }
        final String rest = chosen.substring((field
                ? FIELD_SOURCE
                : META_SOURCE).length());
        // A record field named as the tools name it: white space normalised (FieldNames).
        final String read = rest.contains("|")
                ? rest.substring(0, rest.indexOf('|'))
                : rest;
        final String name = field
                ? FieldNames.normalise(read)
                : ToolText.strip(read);
        final String defaultZone = rest.contains("|")
                ? ToolText.strip(rest.substring(rest.indexOf('|') + 1))
                : "UTC";
        if (name.isEmpty() || ZoneSource.unreadable(defaultZone)) {
            throw new ToolRefusal("time_zone " + chosen + ": give field:NAME or meta:NAME, with |ZONE for a default "
                                  + "Stroom reads (e.g. field:tz|Australia/Sydney)");
        }
        final Map<String, Object> source = new LinkedHashMap<>();
        source.put(field
                ? "field"
                : "meta", name);
        source.put("default", defaultZone);
        return source;
    }

    // The TimeCreated entries read with a pattern that has no zone, and no timezone given.
    private static List<Map<String, Object>> zoneless(final Map<String, Object> mapping) {
        final List<Map<String, Object>> entries = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        JsonValues.maps(mapping.get("events")).forEach(rule -> entries.addAll(JsonValues.maps(rule.get("fields"))));
        return entries.stream()
                .filter(entry -> TIME_CREATED.equals(entry.get("path")))
                .filter(entry -> entry.get("time_format") instanceof final String format
                                 && TimePatterns.zoneless(format))
                .filter(entry -> entry.get("timezone") == null)
                .toList();
    }

    // The date for times that have none: joined with each, rolled over midnight.
    @SuppressWarnings("unchecked")
    private static void dates(final ToolCall call,
                              final ToolCallContext context,
                              final Consent consent,
                              final String action,
                              final DraftChoices kept,
                              final Map<String, Object> dateless,
                              final List<Map<String, Object>> rules,
                              final List<String> fileNames,
                              final List<Object> notes) {
        final Optional<String> named = fileNames.stream().filter(name -> ISO_DATE.matcher(name).find()).findFirst();
        final Map<String, String> answers = new LinkedHashMap<>();
        answers.put("The date Stroom received the stream", RECEIVED);
        answers.put("The date the stream was created in Stroom", CREATED);
        named.ifPresent(name -> answers.put("The date in the file's name (e.g. " + name + ")", FILE_NAME));
        answers.put("Leave it: I'll say where", NONE);
        final String chosen = chosen(call, context, consent, action, kept, DATE_SOURCE_ARG, DATE_QUESTION, answers);
        if (chosen == null || NONE.equals(chosen)) {
            notes.add("The times of " + names(rules) + " have no date and no header gives it: ask the user where it "
                      + "comes from (the date Stroom received or created the stream" + (named.isPresent()
                    ? ", the date in the file's name"
                    : "") + "), and draft again with date_source=received|created" + (named.isPresent()
                    ? "|file_name"
                    : "") + ", or map EventTime/TimeCreated yourself.");
            return;
        }
        final String date = switch (chosen) {
            case FILE_NAME -> "replace(stroom:meta('RemoteFile'), '^.*?(\\d{4}-\\d{2}-\\d{2}).*$', '$1')";
            default -> "substring(stroom:meta('" + STREAM_TIMES.get(chosen) + "'), 1, 10)";
        };
        final String field = String.valueOf(dateless.get("field"));
        final Map<String, String> formats = (Map<String, String>) dateless.get("variants");
        for (final Map<String, Object> rule : rules) {
            final String format = formats.getOrDefault(variantOf(rule, String.valueOf(dateless.get(
                    "variant_field"))), "HH:mm:ss");
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("path", TIME_CREATED);
            entry.put("xpath", "concat(" + date + ", ' ', data[@name='" + field + "']/@value)");
            entry.put("time_format", "yyyy-MM-dd " + format);
            entry.put("rollover", true);
            setTime(rule, entry);
        }
        notes.add("The times of " + names(rules) + " are joined with " + switch (chosen) {
            case FILE_NAME -> "the date in the file's name (RemoteFile)";
            case CREATED -> "the date the stream was created in Stroom";
            default -> "the date Stroom received the stream";
        } + ", as the user chose" + kept.earlierNote(DATE_SOURCE_ARG) + ", a day added past midnight (rollover).");
    }

    // The time of records that give none: the stream's received or created time, an approximation.
    @SuppressWarnings("unchecked")
    private static void times(final ToolCall call,
                              final ToolCallContext context,
                              final Consent consent,
                              final String action,
                              final DraftChoices kept,
                              final Map<String, Object> mapping,
                              final List<Map<String, Object>> rules,
                              final List<Object> notes) {
        final Map<String, String> answers = new LinkedHashMap<>();
        answers.put("When Stroom received the stream (an approximation)", RECEIVED);
        answers.put("When the stream was created in Stroom (an approximation)", CREATED);
        answers.put("Leave it: I'll say which field", NONE);
        final String chosen = chosen(call, context, consent, action, kept, TIME_SOURCE_ARG, TIME_QUESTION, answers);
        if (chosen == null || NONE.equals(chosen)) {
            notes.add(names(rules) + " write no EventTime/TimeCreated: ask the user what it should be (when Stroom "
                      + "received or created the stream, both approximations, or a field of their own), and draft "
                      + "again with time_source=received|created, or map it yourself. Never the processing time.");
            return;
        }
        final Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("path", TIME_CREATED);
        entry.put("meta", STREAM_TIMES.get(chosen));
        if (rules.size() == JsonValues.maps(mapping.get("events")).size()) {
            // Every rule's: once, in common.
            final List<Object> common = new ArrayList<>(JsonValues.listOrEmpty(mapping.get("common")));
            common.addFirst(entry);
            mapping.put("common", common);
        } else {
            rules.forEach(rule -> setTime(rule, new LinkedHashMap<>(entry)));
        }
        notes.add(names(rules) + " take the time " + (CREATED.equals(chosen)
                ? "the stream was created in Stroom"
                : "Stroom received the stream") + ", as the user chose" + kept.earlierNote(TIME_SOURCE_ARG)
                  + ": an approximation of when the events happened.");
    }

    // The answer given as the argument, else asked in a form; null when neither (no forms).
    // As given, else as the user chose for the build in an earlier draft (seen: a redraft asked again what the
    // user had answered, as the zone was), else asked in a form; given or answered, kept for the build's later drafts.
    private static String chosen(final ToolCall call,
                                 final ToolCallContext context,
                                 final Consent consent,
                                 final String action,
                                 final DraftChoices kept,
                                 final String argument,
                                 final String question,
                                 final Map<String, String> answers) {
        final Object given = ToolArgs.raw(call, argument);
        if (given != null) {
            final String value = String.valueOf(given).strip();
            if (!answers.containsValue(value)) {
                throw new ToolRefusal(argument + " is one of " + String.join(", ", answers.values()));
            }
            kept.remember(argument, value);
            return value;
        }
        final Optional<String> earlier = kept.get(argument).filter(answers::containsValue);
        if (earlier.isPresent()) {
            kept.usedEarlier(argument);
            return earlier.get();
        }
        final String answered = consent.choose(call, context.formTitled("Record time"), action, question,
                List.copyOf(answers.keySet()), null)
                .map(answers::get)
                .orElse(null);
        if (answered != null && !NONE.equals(answered)) {
            kept.remember(argument, answered);
        }
        return answered;
    }

    // The rules that write no TimeCreated, where common doesn't either.
    private static List<Map<String, Object>> withoutTime(final Map<String, Object> mapping) {
        if (writesTime(JsonValues.maps(mapping.get("common")))) {
            return List.of();
        }
        return JsonValues.maps(mapping.get("events")).stream()
                .filter(rule -> !writesTime(JsonValues.maps(rule.get("fields"))))
                .toList();
    }

    private static boolean writesTime(final List<Map<String, Object>> entries) {
        return entries.stream().anyMatch(entry -> TIME_CREATED.equals(entry.get("path")));
    }

    // The rules for records of these variants (when the variant field equals one of them).
    private static List<Map<String, Object>> rulesOf(final Map<String, Object> mapping,
                                                     final String field,
                                                     final List<String> variants) {
        return JsonValues.maps(mapping.get("events")).stream()
                .filter(rule -> variants.contains(variantOf(rule, field)))
                .toList();
    }

    private static String variantOf(final Map<String, Object> rule, final String field) {
        for (final Map<String, Object> condition : JsonValues.maps(rule.get("when"))) {
            if (field.equals(condition.get("field")) && condition.get("equals") != null) {
                return String.valueOf(condition.get("equals"));
            }
        }
        return null;
    }

    // The rule's TimeCreated, first among its fields, in place of any it had.
    @SuppressWarnings("unchecked")
    private static void setTime(final Map<String, Object> rule, final Map<String, Object> entry) {
        final List<Object> fields = new ArrayList<>((List<Object>) rule.get("fields"));
        fields.removeIf(field -> field instanceof final Map<?, ?> map && TIME_CREATED.equals(map.get("path")));
        fields.addFirst(entry);
        rule.put("fields", fields);
    }

    private static String names(final List<Map<String, Object>> rules) {
        return "rule" + (rules.size() == 1
                ? " "
                : "s ") + String.join(", ", rules.stream().map(rule -> "'" + rule.get("name") + "'").toList());
    }


    // --------------------------------------------------------------------------------


    // The zone for times with none: the user's (given, kept for the build, or answered in the form), null when not
    // chosen; earlier when it is the one kept for the build from a draft before.
    private record ChosenZone(String zone, boolean earlier) {

    }

    // The zone kept in a build's record: read and written there, nothing for a draft with no build (or one whose
    // record can't be read or written).
    private record ZoneRecord(BuildRecords records, String build) {

        private static final String ZONE = "zone";

        private Optional<String> zone() {
            if (records == null || NullSafe.isBlankString(build)) {
                return Optional.empty();
            }
            try {
                return records.timeZone(build)
                        .map(kept -> kept.get(ZONE))
                        .filter(zone -> zone instanceof final String text && !text.isBlank())
                        .map(String::valueOf);
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("Couldn't read build {}'s time zone: {}", build, e.getMessage()));
                return Optional.empty();
            }
        }

        // Each feed's zone, where the user gave a build of several feeds different ones (compare_feeds); none
        // otherwise, or when the record can't be read.
        private Map<String, String> feedZones() {
            if (records == null || NullSafe.isBlankString(build)) {
                return Map.of();
            }
            try {
                return records.feedTimeZones(build);
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("Couldn't read build {}'s feed zones: {}", build, e.getMessage()));
                return Map.of();
            }
        }

        private void remember(final String zone, final String how) {
            if (records == null || NullSafe.isBlankString(build) || zone().filter(zone::equals).isPresent()) {
                return;
            }
            final Map<String, Object> kept = new LinkedHashMap<>();
            kept.put(ZONE, zone);
            kept.put("how", how);
            kept.put("recorded", LocalDate.now(ZoneOffset.UTC).toString());
            try {
                records.rememberTimeZone(build, kept);
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("Couldn't keep the time zone in build {}'s record: {}", build,
                        e.getMessage()), e);
            }
        }
    }

    // The other answers kept in a build's record for its later drafts (where records with no time or date take it
    // from): read and written there, nothing for a draft with no build (or one whose record can't be read or
    // written).
    private static final class DraftChoices {

        private final BuildRecords records;
        private final String build;
        private final Set<String> usedEarlier = new HashSet<>();

        private DraftChoices(final BuildRecords records, final String build) {
            this.records = records;
            this.build = build;
        }

        private Optional<String> get(final String argument) {
            if (records == null || NullSafe.isBlankString(build)) {
                return Optional.empty();
            }
            try {
                return records.draftChoice(build, argument)
                        .filter(value -> value instanceof final String text && !text.isBlank())
                        .map(String::valueOf);
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("Couldn't read build {}'s {}: {}", build, argument,
                        e.getMessage()));
                return Optional.empty();
            }
        }

        private void remember(final String argument, final String value) {
            if (records == null || NullSafe.isBlankString(build) || get(argument).filter(value::equals).isPresent()) {
                return;
            }
            try {
                records.rememberDraftChoice(build, argument, value);
            } catch (final RuntimeException e) {
                LOGGER.debug(() -> LogUtil.message("Couldn't keep {} in build {}'s record: {}", argument, build,
                        e.getMessage()), e);
            }
        }

        private void usedEarlier(final String argument) {
            usedEarlier.add(argument);
        }

        // How a note says the choice was the user's for the build before, if it was.
        private String earlierNote(final String argument) {
            return usedEarlier.contains(argument)
                    ? " earlier for this build (" + argument + "= changes it)"
                    : "";
        }
    }
}
