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
import stroom.ai.impl.tools.sample.SourceTypeProfiles;
import stroom.ai.impl.tools.sample.SourceTypeRows;
import stroom.ai.impl.tools.sample.SurveyDoc;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/// The source type census of an aggregated feed's build sample (decided by the user, 2026-12-04): every value of the
/// source type field counted over the whole sample, call by call, before the user chooses the build's group.
class TestSourceTypeCensus {

    private static final String FIELD = "src";
    private static final List<Long> SAMPLE = List.of(1L, 2L, 3L);

    @Test
    void streamsReadAreCountedAndTheCensusIsCompleteOnceEveryStreamIs() {
        final Map<String, Object> first = SourceTypeCensus.next(Map.of(), FIELD, Map.of(
                1L, count(Map.of("vpn", 30L, "proxy", 10L), false),
                2L, count(Map.of("vpn", 20L), false)), Set.of(), SAMPLE);

        assertThat(SourceTypeCensus.complete(first)).isFalse();
        assertThat(SourceTypeCensus.valueCounts(first)).containsEntry("vpn", 50L).containsEntry("proxy", 10L);
        assertThat(SourceTypeCensus.progressSaid(first)).isEqualTo("2 of the 3 stream(s) of the build's sample "
                                                                   + "read");

        final Map<String, Object> second = SourceTypeCensus.next(first, FIELD, Map.of(
                3L, count(Map.of("vpn", 5L, "", 2L), false)), Set.of(), SAMPLE);

        assertThat(SourceTypeCensus.complete(second)).isTrue();
        assertThat(SourceTypeCensus.valueCounts(second)).containsEntry("vpn", 55L).doesNotContainKey("");
        assertThat(SourceTypeCensus.noValueRecords(second)).isEqualTo(2);
        assertThat(map(map(second.get(SourceTypeCensus.VALUES)).get("vpn"))).containsEntry("streams", 3L)
                .containsEntry("records", 55L);
    }

    @Test
    void aStreamCutShortIsHeldApartAndReadAgainWhileCallsMakeProgress() {
        final Map<String, Object> cut = SourceTypeCensus.next(Map.of(), FIELD, Map.of(
                1L, count(Map.of("vpn", 30L), false),
                2L, count(Map.of("rare", 1L), true)), Set.of(), List.of(1L, 2L));

        // Its counts aren't the census's until it is read to the depth.
        assertThat(SourceTypeCensus.valueCounts(cut)).containsOnlyKeys("vpn");
        assertThat(SourceTypeCensus.done(cut)).containsExactly(1L);
        assertThat(SourceTypeCensus.complete(cut)).isFalse();
        assertThat(SourceTypeCensus.progressSaid(cut)).contains("stream(s) [2] cut short by a call's time");

        final Map<String, Object> read = SourceTypeCensus.next(cut, FIELD, Map.of(
                2L, count(Map.of("rare", 1L, "vpn", 9L), false)), Set.of(), List.of(1L, 2L));

        assertThat(SourceTypeCensus.complete(read)).isTrue();
        assertThat(read).doesNotContainKey(SurveyDoc.CUT_SHORT);
        assertThat(SourceTypeCensus.valueCounts(read)).containsEntry("rare", 1L).containsEntry("vpn", 39L);
    }

    @Test
    void aStreamNoCallReadsFurtherOfIsCountedAsFarAsACallCanAndCompletesTheCensus() {
        Map<String, Object> census = Map.of();
        for (int call = 0; call < 3; call++) {
            census = SourceTypeCensus.next(census, FIELD, Map.of(1L, count(Map.of("vpn", 4L), true)), Set.of(),
                    List.of(1L));
        }

        assertThat(SourceTypeCensus.complete(census)).isTrue();
        assertThat(SourceTypeCensus.valueCounts(census)).containsEntry("vpn", 4L);
        assertThat(SourceTypeCensus.progressSaid(census)).contains("stream(s) 1 (1 part(s), 4 record(s), 0 "
                                                                   + "window(s)) read as far as a call can");
    }

    @Test
    void anUnreadableStreamCompletesItAndIsSaid() {
        final Map<String, Object> census = SourceTypeCensus.next(Map.of(), FIELD, Map.of(1L, count(Map.of("vpn", 4L),
                false)), Set.of(2L), List.of(1L, 2L));

        assertThat(SourceTypeCensus.complete(census)).isTrue();
        assertThat(SourceTypeCensus.progressSaid(census)).contains("stream(s) [2] unreadable");
    }

    @Test
    void valuesSeenInFewRecordsOrInOneStreamOfManyAreRare() {
        assertThat(SourceTypeCensus.rare(19, 5, 10)).isTrue();
        assertThat(SourceTypeCensus.rare(500, 1, 5)).isTrue();
        assertThat(SourceTypeCensus.rare(500, 1, 4)).isFalse();
        assertThat(SourceTypeCensus.rare(20, 2, 10)).isFalse();
        final Map<String, Object> census = SourceTypeCensus.next(Map.of(), FIELD, Map.of(1L, count(Map.of("vpn",
                300L, "odd", 2L), false)), Set.of(), List.of(1L));

        assertThat(SourceTypeCensus.listed(census)).containsExactly(
                Map.of("value", "vpn", "records", 300L, "streams", 1L, "rare", false),
                Map.of("value", "odd", "records", 2L, "streams", 1L, "rare", true));
    }

    @Test
    void theProfilesHaveTheCensusLaidOverThemWithTheEnvelopeWhereValuesComeInSeveral() {
        final Map<String, Map<String, Long>> envelopes = Map.of("vpn", Map.of("json lines", 300L), "sap",
                Map.of("delimited", 2L));
        final Map<String, Object> census = SourceTypeCensus.next(Map.of(), FIELD, Map.of(1L,
                new SourceTypeCensus.StreamCount(Map.of("vpn", 300L, "sap", 2L), envelopes, 1, 302, 0, false)),
                Set.of(), List.of(1L));
        final List<SourceTypeRows.Row> rows = List.of(new SourceTypeRows.Row("VPN", SourceTypeRows.VALUE, "vpn"),
                new SourceTypeRows.Row("SAP", SourceTypeRows.VALUE, "sap"),
                new SourceTypeRows.Row("Never", SourceTypeRows.VALUE, "never"));
        final Map<String, Map<String, Object>> profiles = Map.of("VPN", Map.of("suggested_category", "network"));

        final Map<String, Map<String, Object>> laid = SourceTypeCensus.overlay(profiles, census, rows);

        assertThat(laid.get("VPN")).containsEntry("records_read", 300L).containsEntry("suggested_category",
                "network").containsEntry(SourceTypeProfiles.ENVELOPE, "json lines").doesNotContainKey("rare");
        assertThat(laid.get("SAP")).containsEntry("records_read", 2L).containsEntry("rare", true)
                .containsEntry(SourceTypeProfiles.ENVELOPE, "delimited");
        assertThat(laid.get("Never")).containsEntry("records_read", 0L);
        assertThat(SourceTypeCensus.envelopeByValue(census)).containsExactlyInAnyOrderEntriesOf(Map.of("vpn",
                "json lines", "sap", "delimited"));
    }

    // Decided by the user (2026-12-04): the census keeps the first few records of each value where it found them, in
    // the shape locations' form (stream, part, record), to profile a value the first look didn't see.
    @Test
    void theFirstFewRecordsOfEachValueAreLocated() {
        final List<List<Long>> many = new ArrayList<>();
        for (long record = 0; record < 7; record++) {
            many.add(List.of(1L, 0L, record));
        }
        final Map<String, Object> first = SourceTypeCensus.next(Map.of(), FIELD, Map.of(1L,
                new SourceTypeCensus.StreamCount(Map.of("vpn", 7L, "rare", 1L), Map.of(), 1, 8, 0, false,
                        Map.of("vpn", many, "rare", List.of(List.of(1L, 2L, 40L))))), Set.of(), List.of(1L, 2L));

        assertThat(JsonValues.maps(map(map(first.get(SourceTypeCensus.VALUES)).get("vpn")).get(
                SourceTypeCensus.LOCATIONS))).hasSize(SourceTypeCensus.LOCATIONS_KEPT);
        assertThat(JsonValues.maps(map(map(first.get(SourceTypeCensus.VALUES)).get("rare")).get(
                SourceTypeCensus.LOCATIONS))).containsExactly(Map.of("stream", 1L, "part", 2L, "record", 40L));

        // A later stream's records add none past the first few.
        final Map<String, Object> second = SourceTypeCensus.next(first, FIELD, Map.of(2L,
                new SourceTypeCensus.StreamCount(Map.of("rare", 1L), Map.of(), 1, 1, 0, false,
                        Map.of("rare", List.of(List.of(2L, 0L, 3L))))), Set.of(), List.of(1L, 2L));
        assertThat(JsonValues.maps(map(map(second.get(SourceTypeCensus.VALUES)).get("rare")).get(
                SourceTypeCensus.LOCATIONS))).hasSize(2);
    }

    // Each row says what its profile rests on: profiled before the group from a few records, or not at all.
    @Test
    void eachRowSaysWhatItsProfileRestsOn() {
        final Map<String, Object> census = SourceTypeCensus.next(Map.of(), FIELD, Map.of(1L, count(Map.of("vpn",
                300L, "odd", 14L), false)), Set.of(), List.of(1L));
        final List<SourceTypeRows.Row> rows = List.of(new SourceTypeRows.Row("VPN", SourceTypeRows.VALUE, "vpn"),
                new SourceTypeRows.Row("Odd", SourceTypeRows.VALUE, "odd"));
        final Map<String, Map<String, Object>> profiles = Map.of("Odd", Map.of("records_read", 5, "streams_seen",
                1, "suggested_category", "security audit"));

        final Map<String, Map<String, Object>> laid = SourceTypeCensus.overlay(profiles, census, rows);

        assertThat(laid.get("Odd")).containsEntry(SourceTypeCensus.PROFILE_BASIS, "profiled from 5 of 14 records, "
                                                                                  + "1 stream(s)");
        assertThat(laid.get("VPN")).containsEntry(SourceTypeCensus.PROFILE_BASIS, "not profiled");
    }

    @Test
    void aCensusHoldsTheSurveyBackUntilCompleteAndTheChosenGroupRead() {
        final Map<String, Object> state = new LinkedHashMap<>();
        state.put("streams_read", List.of());
        assertThat(SourceTypeCensus.holdsSurveyBack(state)).isFalse();
        assertThat(SourceTypeCensus.holdsSurveyBack(null)).isFalse();

        state.put(SurveyDoc.CENSUS, Map.of("complete", false));
        assertThat(SourceTypeCensus.holdsSurveyBack(state)).isTrue();
        state.put(SurveyDoc.CENSUS, Map.of("complete", true));
        assertThat(SourceTypeCensus.holdsSurveyBack(state)).isFalse();
        state.put(SourceTypeProfiles.STATE_KEY, Map.of("scope", Map.of("source_types", List.of("vpn"))));
        assertThat(SourceTypeCensus.holdsSurveyBack(state)).isTrue();
        // A stream find= read for one source type isn't the group's.
        state.put("streams_read", List.of(9L));
        state.put(SurveyDoc.SCOPE_READ, Map.of("9", List.of("other")));
        assertThat(SourceTypeCensus.holdsSurveyBack(state)).isTrue();
        state.put("streams_read", List.of(1L, 9L));
        assertThat(SourceTypeCensus.holdsSurveyBack(state)).isFalse();
    }

    @Test
    void aCensusOfAnotherFieldIsNone() {
        final Map<String, Object> state = Map.of(SurveyDoc.CENSUS, Map.of("field", "other"));

        assertThat(SourceTypeCensus.of(state, FIELD)).isEmpty();
        assertThat(SourceTypeCensus.of(state, "other")).isNotEmpty();
        assertThat(SourceTypeCensus.of(null, FIELD)).isEmpty();
    }

    private static SourceTypeCensus.StreamCount count(final Map<String, Long> values, final boolean cut) {
        final long records = values.values().stream().mapToLong(Long::longValue).sum();
        return new SourceTypeCensus.StreamCount(values, Map.of(), 1, records, 0, cut);
    }

    private static Map<String, Object> map(final Object value) {
        return JsonValues.mapOrEmpty(value);
    }
}
