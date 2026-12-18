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


package stroom.ai.impl.tools.sample;

import stroom.ai.impl.tools.JsonValues;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// What the survey learns of each source type: counted per call, kept across calls, summed by the registry's rows.
class TestSourceTypeProfiles {

    private static final List<SourceTypeRows.Row> ROWS = List.of(
            new SourceTypeRows.Row("Security", SourceTypeRows.VALUE, "Security"),
            new SourceTypeRows.Row("Database", SourceTypeRows.VALUE, "Database"),
            new SourceTypeRows.Row("Integration", SourceTypeRows.VALUE, "Integration"),
            new SourceTypeRows.Row("Named only", SourceTypeRows.VALUE, "Nowhere"));

    @Test
    void eachSourceTypeIsProfiledFromTheRecordsRead() {
        final Map<String, Object> state = counted(TestSourceTypeFields.wrapped(60), 1);

        final Map<String, Map<String, Object>> profiles = SourceTypeProfiles.summarise(state, ROWS);

        assertThat(profiles.get("Security")).containsEntry("records_read", 20L)
                .containsEntry("share_percent", 33.3)
                .containsEntry("suggested_category", SourceTypeProfiles.SECURITY_AUDIT)
                .containsEntry("kind_field", "message.eventType")
                .containsEntry("formats", Map.of("json", 20L));
        assertThat(JsonValues.maps(profiles.get("Security").get("signals"))).extracting(signal -> signal.get("signal"))
                .contains("actor", "outcome", "access_words");
        assertThat(profiles.get("Database")).containsEntry("suggested_category", SourceTypeProfiles.OPERATIONAL);
        assertThat(JsonValues.maps(profiles.get("Database").get("signals"))).extracting(signal -> signal.get("signal"))
                .contains("no_actor", "timings");
        assertThat(profiles.get("Integration")).containsEntry("formats", Map.of("xml Envelope", 20L));
        // The wrapper's fields, every record's, are left out of each source type's.
        assertThat(JsonValues.maps(profiles.get("Database").get("fields"))).isEmpty();
        assertThat(JsonValues.listOrEmpty(profiles.get("Security").get("examples"))).hasSize(3);
        // A row the survey met no record of says so.
        assertThat(profiles.get("Named only")).containsEntry("records_read", 0L)
                .containsEntry("rests_on", "not seen in the 60 records read");
    }

    @Test
    void countsAddUpCallByCallAndTheEstimateScalesToTheStreamsRead() {
        final Map<String, Object> first = counted(TestSourceTypeFields.wrapped(30), 1);
        final Map<String, Object> both = SourceTypeProfiles.merge(first, counted(TestSourceTypeFields.wrapped(30),
                2));

        assertThat(SourceTypeProfiles.valueCounts(both)).containsEntry("Security", 20L)
                .containsEntry("Database", 20L);
        assertThat(both).containsEntry("records", 60L);
        final Map<String, Map<String, Object>> profiles = SourceTypeProfiles.summarise(both, ROWS);
        assertThat(profiles.get("Security")).containsEntry("streams_seen", 2);
        // Each stream's records read are a tenth of its size (see counted).
        assertThat((Long) profiles.get("Security").get("records_estimate")).isGreaterThan(150L);
    }

    @Test
    void aThinlySeenSourceTypeSaysWhatItRestsOn() {
        final Map<String, Object> state = counted(TestSourceTypeFields.wrapped(30).subList(0, 15), 1);

        assertThat(SourceTypeProfiles.summarise(state, ROWS).get("Security"))
                .containsEntry("rests_on", "from only 5 of the 15 records read");
    }

    @Test
    void heartbeatsAreDiagnosticNoise() {
        final SourceTypeProfiles.Category category = SourceTypeProfiles.category(Map.of("heartbeats", 95L), 100,
                Map.of("k", 100L), Map.of());
        assertThat(category).isEqualTo(new SourceTypeProfiles.Category(SourceTypeProfiles.DIAGNOSTIC_NOISE, "high"));
        assertThat(SourceTypeProfiles.category(Map.of(), 100, Map.of(), Map.of("DEBUG", 90L)).name())
                .isEqualTo(SourceTypeProfiles.DIAGNOSTIC_NOISE);
    }

    // The records counted as one stream's, its size ten times the bytes of the records read.
    @Test
    void recordsWithNoValueAreTheNoValueRowsProfile() {
        final SourceTypeProfiles profiles = new SourceTypeProfiles("event>logger_name");
        final List<Map<String, Object>> records = HeldFixtures.wrapped(24);
        for (int i = 0; i < records.size(); i++) {
            profiles.add(records.get(i), ToolJson.dumps(records.get(i)), 1, 0, i);
        }
        final Map<String, Object> state = SourceTypeProfiles.merge(null, profiles.toState(Map.of()));
        final List<SourceTypeRows.Row> rows = List.of(new SourceTypeRows.Row("Auth", SourceTypeRows.VALUE,
                "com.x.Auth"), SourceTypeRows.noValue());

        // The XML records name their logger in an attribute this reading doesn't read, and a sixth are text.
        assertThat(SourceTypeProfiles.noValueRecords(state)).isEqualTo(8);
        assertThat(SourceTypeProfiles.valueCounts(state)).containsOnlyKeys("com.x.Auth", "com.x.Db", "com.x.Mail");
        assertThat(SourceTypeProfiles.summarise(state, rows).get(SourceTypeRows.NO_VALUE))
                .containsEntry("records_read", 8L);
        assertThat(SourceTypeProfiles.noValueRecords(Map.of())).isZero();
    }

    @Test
    void aRecordObservedBeforehandCountsAsOneObservedWhenAdded() {
        // The survey's workers observe records beside their streams; the call's thread adds them in order.
        final List<Map<String, Object>> records = TestSourceTypeFields.wrapped(60);
        final SourceTypeProfiles direct = new SourceTypeProfiles("source");
        final SourceTypeProfiles observed = new SourceTypeProfiles("source");
        final Shapes.RecordObserver observer = observed.observer();
        for (int i = 0; i < records.size(); i++) {
            final String text = ToolJson.dumps(records.get(i));
            direct.add(records.get(i), text, 1, 0, i);
            observer.added(records.get(i), text, null, 1, 0, i, observer.observe(records.get(i), text));
        }

        assertThat(observed.toState(Map.of())).isEqualTo(direct.toState(Map.of()));
    }

    @Test
    void eachSourceTypesEnvelopeFormatIsKeptAndSaidOnlyWhereTheyDiffer() {
        final SourceTypeProfiles profiles = new SourceTypeProfiles("source");
        final Shapes.RecordObserver observer = profiles.observer();
        observer.added(Map.of("source", "Security"), "{}", "json array", 1, 0, 0, null);
        observer.added(Map.of("source", "Security"), "{}", "json array", 1, 0, 1, null);
        observer.added(Map.of("source", "Database"), "Database,x", "delimited", 1, 1, 0, null);
        final Map<String, Object> state = SourceTypeProfiles.merge(null, profiles.toState(Map.of()));

        assertThat(SourceTypeProfiles.mixedEnvelopes(state)).isTrue();
        assertThat(SourceTypeProfiles.envelopeByValue(state)).containsExactly(Map.entry("Security", "json array"),
                Map.entry("Database", "delimited"));
        assertThat(SourceTypeProfiles.envelopes(state, "Database"::equals)).containsExactly(
                Map.entry("delimited", 1L));
        assertThat(SourceTypeProfiles.summarise(state, ROWS).get("Security"))
                .containsEntry(SourceTypeProfiles.ENVELOPE, "json array");

        // One envelope: nothing said, as before.
        final SourceTypeProfiles one = new SourceTypeProfiles("source");
        one.observer().added(Map.of("source", "Security"), "{}", "json lines", 1, 0, 0, null);
        final Map<String, Object> oneState = SourceTypeProfiles.merge(null, one.toState(Map.of()));
        assertThat(SourceTypeProfiles.mixedEnvelopes(oneState)).isFalse();
        assertThat(SourceTypeProfiles.summarise(oneState, ROWS).get("Security"))
                .doesNotContainKey(SourceTypeProfiles.ENVELOPE)
                // Its records' own format all the same (decided by the user 2026-12-18: the table's Formats said only
                // "no message field" for JSON records with no message).
                .containsEntry("record_format", "json lines");
        // Records added with no format told keep none.
        assertThat(SourceTypeProfiles.envelopeByValue(counted(TestSourceTypeFields.wrapped(6), 1))).isEmpty();
        assertThat(SourceTypeProfiles.envelopes(Map.of(), value -> true)).isEmpty();
    }

    @Test
    void anEnvelopeWhoseRecordsSpanLinesIsSaidToBeMultiLine() {
        // XML fragments one a line share a Data Splitter with other lines; written over several lines they don't.
        final SourceTypeProfiles profiles = new SourceTypeProfiles("source");
        final Shapes.RecordObserver observer = profiles.observer();
        observer.added(Map.of("source", "Pretty"), "<Event>\n  <a>1</a>\n</Event>", "xml fragments", 1, 0, 0, null);
        observer.added(Map.of("source", "Pretty"), "<Event>\n  <a>2</a>\n</Event>", "xml fragments", 1, 0, 1, null);
        observer.added(Map.of("source", "OneLine"), "<Event><a>1</a></Event>", "xml fragments", 1, 1, 0, null);
        observer.added(Map.of("source", "Lines"), "Lines,x", "delimited", 1, 2, 0, null);
        final Map<String, Map<String, Object>> summarised = SourceTypeProfiles.summarise(SourceTypeProfiles.merge(
                null, profiles.toState(Map.of())), List.of("Pretty", "OneLine", "Lines").stream()
                .map(name -> new SourceTypeRows.Row(name, SourceTypeRows.VALUE, name))
                .toList());

        assertThat(summarised.get("Pretty")).containsEntry(SourceTypeProfiles.ENVELOPE, "xml fragments")
                .containsEntry(SourceTypeProfiles.ENVELOPE_MULTI_LINE, true);
        assertThat(summarised.get("OneLine")).containsEntry(SourceTypeProfiles.ENVELOPE, "xml fragments")
                .doesNotContainKey(SourceTypeProfiles.ENVELOPE_MULTI_LINE);
        assertThat(summarised.get("Lines")).doesNotContainKey(SourceTypeProfiles.ENVELOPE_MULTI_LINE);
    }

    private static Map<String, Object> counted(final List<Map<String, Object>> records, final long stream) {
        final SourceTypeProfiles profiles = new SourceTypeProfiles("source");
        profiles.streamCreated(stream, 1_762_732_800_000L);
        long bytes = 0;
        for (int i = 0; i < records.size(); i++) {
            final String text = ToolJson.dumps(records.get(i));
            bytes += text.length() + 1;
            profiles.add(records.get(i), text, stream, 0, i);
        }
        return SourceTypeProfiles.merge(null, profiles.toState(Map.of(stream + ":0", bytes * 10)));
    }

    // Decided by the user (2026-12-04): counts made before the group is chosen (the first look and a few located
    // records) add up with each other, and the group's own survey replaces them.
    @Test
    void countsMadeBeforeTheGroupAreReplacedByTheGroupsSurvey() {
        final Map<String, Object> before = new LinkedHashMap<>(Map.of("field", "src", "records", 10,
                "values", Map.of("rare", Map.of("records", 10)), SourceTypeProfiles.BEFORE_GROUP, true));
        final Map<String, Object> more = Map.of("records", 5, "values", Map.of("rare", Map.of("records", 5)),
                SourceTypeProfiles.BEFORE_GROUP, true);

        final Map<String, Object> added = SourceTypeProfiles.merge(before, more);
        assertThat(added).containsEntry("records", 15L);

        // A find before the group (no scope) adds up too.
        assertThat(SourceTypeProfiles.merge(added, Map.of("records", 1, "values", Map.of("vpn", Map.of("records",
                1))))).containsEntry("records", 16L);

        final Map<String, Object> group = Map.of("records", 3, "values", Map.of("vpn", Map.of("records", 3)),
                "scope", Map.of("source_types", List.of("vpn")));
        final Map<String, Object> replaced = SourceTypeProfiles.merge(added, group);
        assertThat(replaced).containsEntry("records", 3).doesNotContainKey(SourceTypeProfiles.BEFORE_GROUP)
                .containsEntry("field", "src");
        assertThat(JsonValues.mapOrEmpty(replaced.get("values"))).containsOnlyKeys("vpn");
    }
}
