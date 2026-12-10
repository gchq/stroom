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
import stroom.ai.impl.tools.sample.FeedSampling;
import stroom.ai.impl.tools.sample.SourceTypeProfiles;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.meta.shared.Meta;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/// Whether a build's survey sample is read as sampled (decided by the user, 2026-12-04): the processing gate.
/// Each of the sample's streams read to the depth the survey reads it to (not read whole, nor the survey
/// saturated), or the user stopped the sample early (survey_feed accept_as_is). Nothing outside the sample counts,
/// nor undoes it: a stream deleted since it was read leaves the sample, a stream read short of the survey's depth (a
/// part skipped or not split, [SurveyDoc#SHORT_OF_SAMPLE]) never counts as read, and one Stroom couldn't read is said
/// but doesn't hold the gate shut (it can't be read). A stream a call's time cut short ([SurveyDoc#CUT_SHORT]) is
/// still to read until a later call reads it to the survey's depth; one calls in a row read no further of is read as
/// far as a call can ([SurveyDoc#AS_FAR_AS_A_CALL_CAN]): said with how far it was read, and, as an unreadable one,
/// not holding the gate shut (decided by the user, 2026-12-04). A stream read for some source types only (survey_feed
/// find=, which reads for one) isn't read as sampled for the build's group: find= changes neither the sample nor its
/// gate (decided by the user, 2026-12-04).
final class SampleGate {

    // The most stream ids a reason names.
    private static final int IDS_NAMED = 10;

    private SampleGate() {
        // Static methods only.
    }

    /// @param kept   The build's sample of a feed, as its record keeps it.
    /// @param states The feed's survey state, then any call's result read since (each as [SurveyDoc#merge] takes
    ///               it), in order; none when nothing was surveyed.
    /// @param live   The sample's streams now ([SurveySamples#streamsOf]).
    /// @return How far the sample is read.
    static Progress progress(final SurveySamples.Kept kept,
                             final List<Map<String, Object>> states,
                             final Collection<Meta> live) {
        final Set<Long> read = new TreeSet<>();
        final Set<Long> shortOf = new TreeSet<>();
        final Set<Long> unreadable = new TreeSet<>();
        final Set<Long> cutShort = new TreeSet<>();
        final Map<Long, Map<String, Object>> asFarAsCan = new TreeMap<>();
        final Map<String, Set<String>> readFor = new LinkedHashMap<>();
        List<String> scope = List.of();
        for (final Map<String, Object> state : states) {
            if (state == null) {
                continue;
            }
            final Set<Long> streams = ids(state.get("streams_read"));
            shortOf.removeAll(streams);
            shortOf.addAll(ids(state.get(SurveyDoc.SHORT_OF_SAMPLE)));
            unreadable.removeAll(streams);
            unreadable.addAll(ids(state.get(SurveyDoc.UNREADABLE)));
            cutShort.removeAll(streams);
            cutShort.addAll(byStream(state.get(SurveyDoc.CUT_SHORT)).keySet());
            asFarAsCan.keySet().removeAll(streams);
            asFarAsCan.putAll(byStream(state.get(SurveyDoc.AS_FAR_AS_A_CALL_CAN)));
            read.addAll(streams);
            JsonValues.mapOrEmpty(state.get(SurveyDoc.SCOPE_READ)).forEach((id, signed) -> readFor
                    .computeIfAbsent(id, k -> new TreeSet<>()).addAll(JsonValues.strings(signed)));
            final List<String> types = scopeTypes(state);
            if (!types.isEmpty()) {
                scope = types;
            }
        }
        final List<String> groupTypes = scope;
        read.removeIf(id -> !readForGroup(readFor.get(String.valueOf(id)), groupTypes));
        read.removeAll(shortOf);
        read.removeAll(unreadable);
        read.removeAll(cutShort);
        read.removeAll(asFarAsCan.keySet());
        final List<Long> readNow = new ArrayList<>();
        final List<Long> left = new ArrayList<>();
        final List<Long> shortNow = new ArrayList<>();
        final List<Long> unreadableNow = new ArrayList<>();
        final List<Long> beingWritten = new ArrayList<>();
        final List<Long> cutNow = new ArrayList<>();
        final Map<Long, Map<String, Object>> asFarNow = new TreeMap<>();
        for (final Meta meta : live) {
            final long id = meta.getId();
            if (read.contains(id)) {
                readNow.add(id);
            } else if (unreadable.contains(id)) {
                unreadableNow.add(id);
            } else if (asFarAsCan.containsKey(id)) {
                asFarNow.put(id, asFarAsCan.get(id));
            } else {
                left.add(id);
                if (shortOf.contains(id)) {
                    shortNow.add(id);
                }
                if (cutShort.contains(id)) {
                    cutNow.add(id);
                }
                if (!FeedSampling.isAvailable(meta)) {
                    beingWritten.add(id);
                }
            }
        }
        return new Progress(kept.said(), live.size(), readNow, left, shortNow, unreadableNow, beingWritten,
                kept.stoppedEarly(), cutNow, asFarNow);
    }

    /// @param entries A state's entries by stream id ([SurveyDoc#CUT_SHORT], [SurveyDoc#AS_FAR_AS_A_CALL_CAN]), or
    ///                null.
    /// @return Them by stream id, each how far its stream was read; those not keyed by a stream id passed over.
    static Map<Long, Map<String, Object>> byStream(final Object entries) {
        final Map<Long, Map<String, Object>> out = new TreeMap<>();
        JsonValues.mapOrEmpty(entries).forEach((id, depth) -> {
            try {
                out.put(Long.parseLong(id), JsonValues.mapOrEmpty(depth));
            } catch (final NumberFormatException e) {
                // Not a stream id.
            }
        });
        return out;
    }

    /// @param state A survey state, or a call's result.
    /// @return The source types of the build's scope it holds; empty for none.
    static List<String> scopeTypes(final Map<String, Object> state) {
        return JsonValues.strings(JsonValues.mapOrEmpty(JsonValues.mapOrEmpty(state.get(
                SourceTypeProfiles.STATE_KEY)).get(SourceTypeProfiles.SCOPE)).get("source_types"));
    }

    /// @param signed     What a stream was read for ([SurveyDoc#SCOPE_READ]'s entry), or null when it says nothing
    ///                   (read for every source type).
    /// @param groupTypes The source types of the build's scope; empty when none is chosen.
    /// @return Whether it was read for the build's group: for every source type, or for each of the scope's (a stream
    ///         find= read for one source type is not, unless the scope is that one alone).
    static boolean readForGroup(final Set<String> signed, final List<String> groupTypes) {
        if (signed == null || signed.isEmpty() || signed.contains(SourceTypeScope.ALL)) {
            return true;
        }
        return !groupTypes.isEmpty() && signed.containsAll(groupTypes);
    }

    /// @param ids Stream ids as a state keeps them, or null.
    /// @return Them.
    static Set<Long> ids(final Object ids) {
        final Set<Long> out = new TreeSet<>();
        JsonValues.listOrEmpty(ids).forEach(id -> {
            if (id instanceof final Number number) {
                out.add(number.longValue());
            }
        });
        return out;
    }

    /// @param ids Stream ids.
    /// @return The first few, and how many more, e.g. `[1, 2, 3] and 40 more`.
    static String named(final List<Long> ids) {
        return ids.size() <= IDS_NAMED
                ? ids.toString()
                : ids.subList(0, IDS_NAMED) + " and " + (ids.size() - IDS_NAMED) + " more";
    }


    // --------------------------------------------------------------------------------


    /// How far a build's sample of a feed is read.
    ///
    /// @param said         The sample in words.
    /// @param total        Its streams now.
    /// @param read         Those read as sampled.
    /// @param left         Those left to read (with those read short of it, and those still being written).
    /// @param shortOf      Those left that were read short of the survey's depth.
    /// @param unreadable   Those Stroom couldn't read: said, but not left.
    /// @param beingWritten Those left still being written.
    /// @param stoppedEarly True if the user stopped the sample early.
    /// @param cutShort     Those left that a call's time cut short: read on by a later call.
    /// @param asFarAsCan   Those read as far as a call can, each with how far: said, but not left.
    record Progress(String said,
                    int total,
                    List<Long> read,
                    List<Long> left,
                    List<Long> shortOf,
                    List<Long> unreadable,
                    List<Long> beingWritten,
                    boolean stoppedEarly,
                    List<Long> cutShort,
                    Map<Long, Map<String, Object>> asFarAsCan) {

        /// @return Whether the gate is open: every stream read as sampled (or unreadable, or read as far as a call
        /// can), or the user stopped it early.
        boolean open() {
            return stoppedEarly || left.isEmpty();
        }

        /// @return What is read of it, and what is left, in words.
        String readSaid() {
            final StringBuilder sb = new StringBuilder(String.format(Locale.ROOT,
                    "%,d of the %,d stream(s) of the build's sample (%s) read as sampled", read.size(), total, said));
            if (!left.isEmpty()) {
                sb.append(String.format(Locale.ROOT, "; %,d left: %s", left.size(), named(left)));
            }
            if (!shortOf.isEmpty()) {
                sb.append("; stream(s) ").append(named(shortOf)).append(" read short of the sample (a part skipped "
                                                                         + "or not split into records, per_stream "
                                                                         + "says which): they don't count as read");
            }
            if (!cutShort.isEmpty()) {
                sb.append("; stream(s) ").append(named(cutShort)).append(" cut short by a call's time: the next "
                                                                         + "call reads them again");
            }
            if (!beingWritten.isEmpty()) {
                sb.append("; stream(s) ").append(named(beingWritten)).append(" still being written");
            }
            if (!asFarAsCan.isEmpty()) {
                final List<String> depths = new ArrayList<>();
                asFarAsCan.entrySet().stream().limit(IDS_NAMED).forEach(entry -> depths.add(entry.getKey() + " ("
                                                                                            + CutShort.said(
                        entry.getValue()) + ")"));
                sb.append("; stream(s) ").append(String.join(", ", depths)).append(asFarAsCan.size() > IDS_NAMED
                        ? " and " + (asFarAsCan.size() - IDS_NAMED) + " more"
                        : "").append(" read as far as a call can (calls in a row read no further of them): they "
                                     + "don't hold the gate");
            }
            if (!unreadable.isEmpty()) {
                sb.append("; stream(s) ").append(named(unreadable)).append(" unreadable (Stroom couldn't read them)");
            }
            if (stoppedEarly) {
                sb.append("; the user stopped the sample early");
            }
            return sb.toString();
        }
    }

    /// Whether a build's samples open its processing.
    ///
    /// @param open True when every feed's sample is read as sampled (or stopped early); false when not; null when
    ///             it isn't told by a sample (the survey's saturation tells it, as before samples).
    /// @param why  Why not, in words (with what to do); null when open or not told.
    /// @param read The streams read as sampled, over every feed's sample.
    record Verdict(Boolean open, String why, Set<Long> read) {

        /// Not told by a sample.
        static final Verdict UNKNOWN = new Verdict(null, null, Set.of());
    }
}
