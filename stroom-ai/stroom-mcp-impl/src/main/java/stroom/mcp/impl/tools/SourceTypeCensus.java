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
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.sample.SourceTypeProfiles;
import stroom.ai.impl.tools.sample.SourceTypeRows;
import stroom.ai.impl.tools.sample.SurveyDoc;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/// The source type census of an aggregated feed (decided by the user, 2026-12-04): before the user chooses a build's
/// source type group, the whole of the build's sample is read to the survey's depth, but only far enough into each
/// record to read its source type field, counting each value's records and the streams it was seen in. No shapes,
/// kind fields or profiles: record_source_types lists every value it found (rare ones flagged), and the full survey
/// then reads the sample for the chosen group only.
///
/// Kept in the survey state under [SurveyDoc#CENSUS], call by call: the streams read to the depth, those a call's
/// time cut short (read again while calls make progress on them, [CutShort]; their counts held apart until then),
/// those read as far as a call can, and those Stroom couldn't read; complete once every stream of the sample is one
/// of them.
final class SourceTypeCensus {

    /// The field the census counts.
    static final String FIELD = "field";
    /// Each value's counts: `records`, `streams`, `stream_ids` (the first [#IDS_KEPT]) and `envelopes`.
    static final String VALUES = "values";
    /// The records counted.
    static final String RECORDS = "records";
    /// The streams read to the survey's depth.
    static final String STREAMS_READ = "streams_read";
    /// The streams Stroom couldn't read.
    static final String UNREADABLE = "unreadable";
    /// Whether every stream of the sample is read (or read as far as a call can, or unreadable).
    static final String COMPLETE = "complete";
    /// The sample's streams when last read.
    static final String OF = "of";
    /// A stream's own counts while it is cut short: held apart until it is read to the depth.
    static final String HELD = "values";
    /// The key, in the build's facts' combined survey state, saying a feed's census holds its survey back
    /// ([#holdsSurveyBack]).
    static final String HOLDS_SURVEY_BACK = "census_holds_survey_back";
    /// A value seen in fewer records is rare.
    static final int RARE_RECORDS = SourceTypeProfiles.FEW_RECORDS;
    /// A value seen in one stream of at least this many read is rare.
    static final int RARE_ONE_STREAM_OF = 5;
    /// The stream ids kept for a value.
    static final int IDS_KEPT = 50;
    /// The records of each value whose location the census keeps (`locations`: `stream`, `part`, `record`, as
    /// shape locations give them): a few of its records found again, to profile a value the first look didn't
    /// see, and for the catalogue to read a rare value's examples from later.
    static final int LOCATIONS_KEPT = 5;
    /// Each value's located records' key.
    static final String LOCATIONS = "locations";
    /// A profile's key for what it rests on, e.g. `profiled from 5 of 14 records, 1 stream(s)`.
    static final String PROFILE_BASIS = "profile_basis";
    /// The key for how many values had no profile made before the group, past the most profiled.
    static final String NOT_PROFILED = "not_profiled";
    /// The key saying the values the first look didn't see have been profiled from their located records.
    static final String LOCATED_PROFILED = "located_profiled";
    /// What a record with no value of the field is counted under.
    static final String NO_VALUE = "";

    private SourceTypeCensus() {
        // Static methods only.
    }

    /// @param surveyState A survey state, or null.
    /// @param field       The source type field.
    /// @return Its census of that field, or empty when it has none (or one of another field).
    static Map<String, Object> of(final Map<String, Object> surveyState, final String field) {
        if (surveyState == null) {
            return Map.of();
        }
        final Map<String, Object> census = JsonValues.mapOrEmpty(surveyState.get(SurveyDoc.CENSUS));
        return field != null && field.equals(census.get(FIELD))
                ? census
                : Map.of();
    }

    /// @param census A census ([#of]).
    /// @return Whether it has read the whole sample.
    static boolean complete(final Map<String, Object> census) {
        return Boolean.TRUE.equals(census.get(COMPLETE));
    }

    /// @param census A census, or empty.
    /// @return The streams it has done with: read to the depth, read as far as a call can, or unreadable.
    static Set<Long> done(final Map<String, Object> census) {
        final Set<Long> out = new TreeSet<>(SampleGate.ids(census.get(STREAMS_READ)));
        out.addAll(SampleGate.ids(census.get(UNREADABLE)));
        out.addAll(SampleGate.byStream(census.get(SurveyDoc.AS_FAR_AS_A_CALL_CAN)).keySet());
        return out;
    }

    /// The census after a call.
    ///
    /// @param before     The census before it (empty for none).
    /// @param field      The field counted.
    /// @param counted    Each stream the call read, by id, with what it counted.
    /// @param unreadable The streams the call found Stroom couldn't read.
    /// @param sample     The sample's streams now (those still being written left out: read once written).
    /// @return The census now.
    static Map<String, Object> next(final Map<String, Object> before,
                                    final String field,
                                    final Map<Long, StreamCount> counted,
                                    final Collection<Long> unreadable,
                                    final Collection<Long> sample) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put(FIELD, field);
        final Map<String, Map<String, Object>> values = new LinkedHashMap<>();
        JsonValues.mapOrEmpty(before.get(VALUES)).forEach((value, counts) -> values.put(value,
                new LinkedHashMap<>(JsonValues.mapOrEmpty(counts))));
        long records = number(before.get(RECORDS));
        final Set<Long> read = new TreeSet<>(SampleGate.ids(before.get(STREAMS_READ)));
        final Set<Long> notReadable = new TreeSet<>(SampleGate.ids(before.get(UNREADABLE)));
        final Map<String, Object> cut = new LinkedHashMap<>(JsonValues.mapOrEmpty(before.get(SurveyDoc.CUT_SHORT)));
        final Map<String, Object> asFar = new LinkedHashMap<>(JsonValues.mapOrEmpty(
                before.get(SurveyDoc.AS_FAR_AS_A_CALL_CAN)));
        for (final Map.Entry<Long, StreamCount> entry : counted.entrySet()) {
            final String id = String.valueOf(entry.getKey());
            final StreamCount count = entry.getValue();
            final Map<String, Object> depth = CutShort.depth(count.parts(), count.records(), count.windows());
            if (!count.cut()) {
                cut.remove(id);
                read.add(entry.getKey());
                records += add(values, entry.getKey(), count);
                continue;
            }
            final CutShort.Judged judged = CutShort.judge(CutShort.entry(cut.get(id)), depth);
            if (judged.asFarAsCan()) {
                // As far as a call can: its counts as read, said with its depth.
                cut.remove(id);
                asFar.put(id, judged.entry());
                records += add(values, entry.getKey(), count);
            } else {
                final Map<String, Object> held = new LinkedHashMap<>(judged.entry());
                held.put(HELD, new LinkedHashMap<>(count.values()));
                held.put(SourceTypeProfiles.ENVELOPES, envelopesKept(count.envelopes()));
                cut.put(id, held);
            }
        }
        unreadable.forEach(id -> {
            notReadable.add(id);
            cut.remove(String.valueOf(id));
        });
        out.put(VALUES, values);
        out.put(RECORDS, records);
        out.put(STREAMS_READ, new ArrayList<>(read));
        if (!cut.isEmpty()) {
            out.put(SurveyDoc.CUT_SHORT, cut);
        }
        if (!asFar.isEmpty()) {
            out.put(SurveyDoc.AS_FAR_AS_A_CALL_CAN, asFar);
        }
        if (!notReadable.isEmpty()) {
            out.put(UNREADABLE, new ArrayList<>(notReadable));
        }
        for (final String key : List.of(LOCATED_PROFILED, NOT_PROFILED)) {
            if (before.get(key) != null) {
                out.put(key, before.get(key));
            }
        }
        final Set<Long> done = done(out);
        out.put(OF, sample.size());
        out.put(COMPLETE, done.containsAll(sample));
        return out;
    }

    /// @param census A census.
    /// @return The records counted with each value of the field, the no-value records left out.
    static Map<String, Long> valueCounts(final Map<String, Object> census) {
        final Map<String, Long> out = new LinkedHashMap<>();
        JsonValues.mapOrEmpty(census.get(VALUES)).forEach((value, counts) -> {
            if (!NO_VALUE.equals(value)) {
                out.put(value, number(JsonValues.mapOrEmpty(counts).get(RECORDS)));
            }
        });
        return out;
    }

    /// @param census A census.
    /// @return The records counted with no value of the field.
    static long noValueRecords(final Map<String, Object> census) {
        return number(JsonValues.mapOrEmpty(JsonValues.mapOrEmpty(census.get(VALUES)).get(NO_VALUE)).get(RECORDS));
    }

    /// @param census A census.
    /// @return Each value's envelope format: the commonest of the parts its records were read from.
    static Map<String, String> envelopeByValue(final Map<String, Object> census) {
        final Map<String, String> out = new LinkedHashMap<>();
        JsonValues.mapOrEmpty(census.get(VALUES)).forEach((value, counts) -> JsonValues.mapOrEmpty(
                        JsonValues.mapOrEmpty(counts).get(SourceTypeProfiles.ENVELOPES)).entrySet().stream()
                .max(Comparator.comparingLong(entry -> number(entry.getValue())))
                .ifPresent(commonest -> out.put(value, commonest.getKey())));
        return out;
    }

    /// @param records The records of a value (or a source type).
    /// @param streams The streams it was seen in.
    /// @param read    The streams the census read.
    /// @return Whether it is rare: seen in fewer than [#RARE_RECORDS] records, or in one stream of at least
    /// [#RARE_ONE_STREAM_OF] read.
    static boolean rare(final long records, final long streams, final long read) {
        return records < RARE_RECORDS || streams <= 1 && read >= RARE_ONE_STREAM_OF;
    }

    /// @param census A census.
    /// @return Every value it found, commonest first, each with its `records`, `streams` and whether it is `rare`.
    static List<Map<String, Object>> listed(final Map<String, Object> census) {
        final long read = streamsCounted(census);
        final List<Map<String, Object>> out = new ArrayList<>();
        JsonValues.mapOrEmpty(census.get(VALUES)).forEach((value, counts) -> {
            final Map<String, Object> said = JsonValues.mapOrEmpty(counts);
            final Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("value", NO_VALUE.equals(value)
                    ? "(no value)"
                    : value);
            entry.put(RECORDS, number(said.get(RECORDS)));
            entry.put("streams", number(said.get("streams")));
            entry.put("rare", rare(number(said.get(RECORDS)), number(said.get("streams")), read));
            out.add(entry);
        });
        out.sort(Comparator.comparingLong((Map<String, Object> entry) -> -number(entry.get(RECORDS))));
        return out;
    }

    /// @param census A census.
    /// @return How far it has read, in words, e.g. `12 of the 40 stream(s) of the build's sample read`.
    static String progressSaid(final Map<String, Object> census) {
        final StringBuilder sb = new StringBuilder(String.format(Locale.ROOT, "%,d of the %,d stream(s) of the "
                                                                              + "build's sample read",
                done(census).size(), number(census.get(OF))));
        final Map<Long, Map<String, Object>> cut = SampleGate.byStream(census.get(SurveyDoc.CUT_SHORT));
        if (!cut.isEmpty()) {
            sb.append("; stream(s) ").append(SampleGate.named(new ArrayList<>(cut.keySet())))
                    .append(" cut short by a call's time: the next call reads them again");
        }
        final Map<Long, Map<String, Object>> asFar = SampleGate.byStream(census.get(SurveyDoc.AS_FAR_AS_A_CALL_CAN));
        if (!asFar.isEmpty()) {
            final List<String> depths = new ArrayList<>();
            asFar.forEach((id, depth) -> depths.add(id + " (" + CutShort.said(depth) + ")"));
            sb.append("; stream(s) ").append(String.join(", ", depths)).append(" read as far as a call can");
        }
        final Set<Long> unreadable = SampleGate.ids(census.get(UNREADABLE));
        if (!unreadable.isEmpty()) {
            sb.append("; stream(s) ").append(SampleGate.named(new ArrayList<>(unreadable)))
                    .append(" unreadable (Stroom couldn't read them)");
        }
        return sb.toString();
    }

    /// Each source type's profile with the census's counts laid over it: its records, share and streams from the
    /// whole sample, whether it is rare, and its envelope where the feed's values come in more than one.
    ///
    /// @param profiles Each row's profile (from the survey's counts, or the registry's), by name.
    /// @param census   A census.
    /// @param rows     The registry's rows, in order.
    /// @return The profiles, the census's counts laid over them.
    static Map<String, Map<String, Object>> overlay(final Map<String, Map<String, Object>> profiles,
                                                    final Map<String, Object> census,
                                                    final List<SourceTypeRows.Row> rows) {
        final Map<String, Long> records = new LinkedHashMap<>();
        final Map<String, Set<Long>> streams = new LinkedHashMap<>();
        final Map<String, Long> mostStreams = new LinkedHashMap<>();
        final Map<String, Map<String, Long>> envelopes = new LinkedHashMap<>();
        final Set<String> allEnvelopes = new TreeSet<>();
        JsonValues.mapOrEmpty(census.get(VALUES)).forEach((value, counts) -> {
            final Map<String, Object> said = JsonValues.mapOrEmpty(counts);
            final String name = SourceTypeRows.first(rows, value)
                    .map(SourceTypeRows.Row::name)
                    .orElse(null);
            JsonValues.mapOrEmpty(said.get(SourceTypeProfiles.ENVELOPES)).keySet().forEach(allEnvelopes::add);
            if (name == null) {
                return;
            }
            records.merge(name, number(said.get(RECORDS)), Long::sum);
            streams.computeIfAbsent(name, k -> new TreeSet<>()).addAll(SampleGate.ids(said.get("stream_ids")));
            mostStreams.merge(name, number(said.get("streams")), Math::max);
            JsonValues.mapOrEmpty(said.get(SourceTypeProfiles.ENVELOPES)).forEach((envelope, n) -> envelopes
                    .computeIfAbsent(name, k -> new LinkedHashMap<>()).merge(envelope, number(n), Long::sum));
        });
        final long total = Math.max(1, number(census.get(RECORDS)));
        final long read = streamsCounted(census);
        final Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (final SourceTypeRows.Row row : rows) {
            final Map<String, Object> profile = new LinkedHashMap<>(profiles.getOrDefault(row.name(), Map.of()));
            final long count = records.getOrDefault(row.name(), 0L);
            final long seenIn = Math.max(streams.getOrDefault(row.name(), Set.of()).size(),
                    mostStreams.getOrDefault(row.name(), 0L));
            // What the profile rests on: the records profiled (before the group, a first look and a few located
            // records) of those the census counted.
            final long profiled = number(profile.get("records_read"));
            if (count > 0) {
                profile.put(PROFILE_BASIS, profiled == 0
                        ? "not profiled"
                        : "profiled from " + Math.min(profiled, count) + " of " + count + " records, "
                          + number(profile.get("streams_seen")) + " stream(s)");
            }
            profile.put("records_read", count);
            profile.put("share_percent", ToolText.round(100.0 * count / total, 1));
            profile.put("streams_seen", seenIn);
            profile.put("census", true);
            profile.put("rests_on", count == 0
                    ? "not seen in the census of the build's sample (" + total + " records)"
                    : count + " of the " + total + " records in the census of the build's sample");
            if (count > 0 && rare(count, seenIn, read)) {
                profile.put("rare", true);
            }
            if (allEnvelopes.size() > 1 && profile.get(SourceTypeProfiles.ENVELOPE) == null
                && envelopes.containsKey(row.name())) {
                envelopes.get(row.name()).entrySet().stream()
                        .max(Map.Entry.comparingByValue())
                        .ifPresent(commonest -> profile.put(SourceTypeProfiles.ENVELOPE, commonest.getKey()));
            }
            out.put(row.name(), profile);
        }
        profiles.forEach((name, profile) -> out.putIfAbsent(name, profile));
        return out;
    }

    /// @param surveyState A feed's survey state, or null.
    /// @return Whether its census holds the survey back (BuildPlan's surveyed step): a census not complete yet, or a
    /// complete one whose group, chosen since, the survey hasn't read yet.
    static boolean holdsSurveyBack(final Map<String, Object> surveyState) {
        if (surveyState != null && Boolean.TRUE.equals(surveyState.get(HOLDS_SURVEY_BACK))) {
            // Said so by the build's facts, which combine the feeds' survey states.
            return true;
        }
        if (surveyState == null || !(surveyState.get(SurveyDoc.CENSUS) instanceof final Map<?, ?> census)) {
            return false;
        }
        if (!Boolean.TRUE.equals(census.get(COMPLETE))) {
            return true;
        }
        // The group chosen, or the whole feed (no group): the survey reads the sample for it after the census.
        final Map<String, Object> sources = JsonValues.mapOrEmpty(surveyState.get(SourceTypeProfiles.STATE_KEY));
        final boolean scoped = sources.get(SourceTypeProfiles.SCOPE) != null
                               || sources.get(SourceTypeProfiles.WHOLE_FEED) != null;
        // Read for the group: a stream find= read for one source type is not.
        final List<String> group = SampleGate.scopeTypes(surveyState);
        final Map<String, Object> readFor = JsonValues.mapOrEmpty(surveyState.get(SurveyDoc.SCOPE_READ));
        return scoped && SampleGate.ids(surveyState.get("streams_read")).stream()
                .noneMatch(id -> SampleGate.readForGroup(readFor.get(String.valueOf(id)) == null
                        ? null
                        : new TreeSet<>(JsonValues.strings(readFor.get(String.valueOf(id)))), group));
    }

    // The streams the census read (to the depth, or as far as a call can).
    private static long streamsCounted(final Map<String, Object> census) {
        return SampleGate.ids(census.get(STREAMS_READ)).size()
               + SampleGate.byStream(census.get(SurveyDoc.AS_FAR_AS_A_CALL_CAN)).size();
    }

    // A stream's counts added to the values; the records added.
    private static long add(final Map<String, Map<String, Object>> values,
                            final long stream,
                            final StreamCount count) {
        final Map<String, Map<String, Long>> envelopes = count.envelopes();
        long added = 0;
        for (final Map.Entry<String, Long> entry : count.values().entrySet()) {
            final Map<String, Object> value = values.computeIfAbsent(entry.getKey(), k -> new LinkedHashMap<>());
            value.put(RECORDS, number(value.get(RECORDS)) + entry.getValue());
            value.put("streams", number(value.get("streams")) + 1);
            final List<Object> ids = new ArrayList<>(JsonValues.listOrEmpty(value.get("stream_ids")));
            if (ids.size() < IDS_KEPT) {
                ids.add(stream);
            }
            value.put("stream_ids", ids);
            final Map<String, Object> kept = new LinkedHashMap<>(JsonValues.mapOrEmpty(value.get(
                    SourceTypeProfiles.ENVELOPES)));
            envelopes.getOrDefault(entry.getKey(), Map.of()).forEach((envelope, n) -> kept.put(envelope,
                    number(kept.get(envelope)) + n));
            value.put(SourceTypeProfiles.ENVELOPES, kept);
            final List<Object> locations = new ArrayList<>(JsonValues.listOrEmpty(value.get(LOCATIONS)));
            for (final List<Long> at : count.located().getOrDefault(entry.getKey(), List.of())) {
                if (locations.size() >= LOCATIONS_KEPT) {
                    break;
                }
                final Map<String, Object> location = new LinkedHashMap<>();
                location.put("stream", at.get(0));
                location.put("part", at.get(1));
                location.put("record", at.get(2));
                locations.add(location);
            }
            value.put(LOCATIONS, locations);
            added += entry.getValue();
        }
        return added;
    }

    private static Map<String, Object> envelopesKept(final Map<String, Map<String, Long>> envelopes) {
        final Map<String, Object> out = new LinkedHashMap<>();
        envelopes.forEach((value, counts) -> out.put(value, new LinkedHashMap<>(counts)));
        return out;
    }

    private static long number(final Object value) {
        return value instanceof final Number number
                ? number.longValue()
                : 0;
    }


    // --------------------------------------------------------------------------------


    /// What a call's census counted in one stream.
    ///
    /// @param values    The records of each value of the field (no value under [#NO_VALUE]).
    /// @param envelopes Each value's records by the envelope format of the part they were read from.
    /// @param parts     The stream's parts read.
    /// @param records   Its records counted.
    /// @param windows   The windows read further into its parts.
    /// @param cut       True when the call's time cut it short.
    /// @param located   The first few of each value's records, each `[stream, part, record in the part]`.
    record StreamCount(Map<String, Long> values,
                       Map<String, Map<String, Long>> envelopes,
                       int parts,
                       long records,
                       int windows,
                       boolean cut,
                       Map<String, List<List<Long>>> located) {

        /// A stream's counts with no records located.
        ///
        /// @param values    The records of each value.
        /// @param envelopes Each value's records by envelope.
        /// @param parts     The parts read.
        /// @param records   The records counted.
        /// @param windows   The windows read.
        /// @param cut       True when the call's time cut it short.
        StreamCount(final Map<String, Long> values,
                    final Map<String, Map<String, Long>> envelopes,
                    final int parts,
                    final long records,
                    final int windows,
                    final boolean cut) {
            this(values, envelopes, parts, records, windows, cut, Map.of());
        }
    }
}
