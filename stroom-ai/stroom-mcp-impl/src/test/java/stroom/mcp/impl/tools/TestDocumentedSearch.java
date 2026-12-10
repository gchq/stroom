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

import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.catalogue.CatalogueSample;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.catalogue.Way;
import stroom.ai.impl.tools.generation.Condition;
import stroom.ai.impl.tools.sample.RecordSplitter;
import stroom.ai.impl.tools.sample.SourceTypeRows;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.SplitterSpec;
import stroom.meta.shared.Meta;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The documented search (decided by the user 2026-12-05): a feed read newest first, a step a call, every record
/// matched whatever its source type, each documented event type's records counted by source type (those of the
/// build's located to join its sample), and the near misses of those not found.
class TestDocumentedSearch {

    private static final String FEED = "ACME-AUDIT";
    private static final DocumentedSearch.Where WHERE = new DocumentedSearch.Where(List.of(FEED), "Raw Events");
    private static final DocumentedSearch.Reading JSON = new DocumentedSearch.Reading(CatalogueSample.reading(
            "json", null, null, List.of(), null, null, null), null, 0, null);
    // An aggregated feed: a record's source is its src; this build's group is Web's.
    private static final SourceTypeScope WEB = new SourceTypeScope("b", "src", List.of(
            new SourceTypeRows.Row("Web", SourceTypeRows.VALUE, "web", null),
            new SourceTypeRows.Row("Db", SourceTypeRows.VALUE, "db", null)), List.of("Web"));
    private static final EventType RESET = type("Reset-Password", "PWRESET");
    private static final EventType EXPORT = type("Export-Report", "EXPORT");
    private static final EventType DELETE = type("Delete-Account", "ACCT_DEL");

    private final ToolCallContext context = BuildToolCalls.context();

    @Test
    void eachTypeIsFoundInTheBuildsSourceTypesElsewhereOrNotAtAll() {
        final Parts parts = new Parts(aggregated());

        final DocumentedSearch.Step step = new DocumentedSearch(parts).search(context, WHERE, JSON, WEB,
                List.of(RESET, EXPORT, DELETE), Map.of());

        final Map<String, Object> state = step.state();
        // Found in an older stream of the build's own source type, located to join its sample.
        assertThat(DocumentedSearch.inScope(state, "Reset-Password")).isEqualTo(1);
        assertThat(DocumentedSearch.locations(state, "Reset-Password")).containsExactly(List.of(3L, 0L, 1L));
        assertThat(DocumentedSearch.elsewhere(state, "Reset-Password")).isEmpty();
        // Found only under the other source type, by its registry row's name, located too.
        assertThat(DocumentedSearch.inScope(state, "Export-Report")).isZero();
        assertThat(DocumentedSearch.elsewhere(state, "Export-Report")).containsOnlyKeys("Db");
        assertThat(map(DocumentedSearch.elsewhere(state, "Export-Report").get("Db")))
                .containsEntry("records", 2L)
                .containsEntry("streams", List.of(6L))
                .containsEntry("locations", List.of(List.of(6L, 0L, 0L), List.of(6L, 0L, 1L)));
        // Not found: its near miss is the value written in another case.
        assertThat(DocumentedSearch.inScope(state, "Delete-Account")).isZero();
        assertThat(DocumentedSearch.elsewhere(state, "Delete-Account")).isEmpty();
        assertThat(String.valueOf(DocumentedSearch.findings(state, "Delete-Account").get("near_misses")))
                .contains("acct_del").contains("differs only in case");
        assertThat(step.foundNow()).containsExactlyInAnyOrder("Reset-Password", "Export-Report");
        assertThat(step.streamsRead()).isEqualTo(8);
        assertThat(step.recordsRead()).isEqualTo(13);
        assertThat(DocumentedSearch.finished(state)).isTrue();
        assertThat(state).containsEntry("left", 0L);
        // Newest first: the streams read in id order from the newest.
        assertThat(parts.read).containsExactly(8L, 7L, 6L, 5L, 4L, 3L, 2L, 1L);
    }

    @Test
    void aCallStoppedByItsTimeCarriesOnFromTheOldestStreamReadAndTheCountsAddUp() {
        final Parts parts = new Parts(aggregated());
        parts.readAtMost = 3;
        final DocumentedSearch search = new DocumentedSearch(parts);

        final DocumentedSearch.Step first = search.search(context, WHERE, JSON, WEB, List.of(RESET, DELETE),
                Map.of());

        assertThat(first.stopped()).isTrue();
        assertThat(first.streamsRead()).isEqualTo(3);
        assertThat(first.foundNow()).isEmpty();
        assertThat(DocumentedSearch.finished(first.state())).isFalse();
        // Not counted: the call's time ran out.
        assertThat(first.state()).doesNotContainKey("left");

        parts.readAtMost = Integer.MAX_VALUE;
        final DocumentedSearch.Step second = search.search(context, WHERE, JSON, WEB, List.of(RESET, DELETE),
                first.state());

        assertThat(parts.read).containsExactly(8L, 7L, 6L, 5L, 4L, 3L, 2L, 1L);
        assertThat(second.foundNow()).containsExactly("Reset-Password");
        assertThat(second.state()).containsEntry("streams_read", 8L).containsEntry("records_read", 13L);
        assertThat(DocumentedSearch.finished(second.state())).isTrue();
        // The near misses of both calls together: every record read holds a code.
        assertThat(String.valueOf(DocumentedSearch.findings(second.state(), "Delete-Account").get("near_misses")))
                .contains("records_with_field=13");
    }

    @Test
    void aCallReadsAtMostFiveHundredStreamsAndSaysHowManyAreLeft() {
        final Map<Long, String> streams = new LinkedHashMap<>();
        for (long id = 1; id <= 502; id++) {
            streams.put(id, line("web", "LOGON", "u" + id));
        }
        final Parts parts = new Parts(streams);

        final DocumentedSearch.Step step = new DocumentedSearch(parts).search(context, WHERE, JSON, WEB,
                List.of(RESET), Map.of());

        assertThat(step.streamsRead()).isEqualTo(FeedParts.STREAMS_A_CALL);
        assertThat(step.state()).containsEntry("left", 2L);
        assertThat(DocumentedSearch.finished(step.state())).isFalse();
        assertThat(map(map(step.state().get("feeds")).get(FEED))).containsEntry("below", 3L);
    }

    @Test
    void aSourceTypeValueNoRegistryRowMatchesIsSaidByItsValue() {
        final Parts parts = new Parts(Map.of(1L, line("cache", "EXPORT", "u1")));

        final DocumentedSearch.Step step = new DocumentedSearch(parts).search(context, WHERE, JSON, WEB,
                List.of(EXPORT), Map.of());

        assertThat(DocumentedSearch.elsewhere(step.state(), "Export-Report")).containsOnlyKeys("value 'cache'");
    }

    @Test
    void aDelimitedFeedOfOneSourceIsReadUnderItsHeaderAndEveryRecordIsTheBuilds() {
        final DocumentedSearch.Reading csv = new DocumentedSearch.Reading(CatalogueSample.reading("data_splitter",
                null, null, null, null, null, null), SplitterSpec.builder("delimited").delimiter(",").header(true)
                .build(), 0, null);
        final Parts parts = new Parts(Map.of(
                2L, "time,code,user\n2026-12-01T10:00:00Z,LOGON,alice\n2026-12-01T10:01:00Z,LOGOFF,alice\n",
                1L, "time,code,user\n2026-11-30T10:00:00Z,LOGON,bob\n2026-11-30T10:05:00Z,PWRESET,bob\n"));

        final DocumentedSearch.Step step = new DocumentedSearch(parts).search(context, WHERE, csv, null,
                List.of(RESET), Map.of());

        assertThat(DocumentedSearch.inScope(step.state(), "Reset-Password")).isEqualTo(1);
        assertThat(DocumentedSearch.locations(step.state(), "Reset-Password")).containsExactly(List.of(1L, 0L, 1L));
    }

    @Test
    void aFeedWithNoStreamsIsFinishedAtOnce() {
        final DocumentedSearch.Step step = new DocumentedSearch(new Parts(Map.of())).search(context, WHERE, JSON,
                WEB, List.of(RESET), Map.of());

        assertThat(step.streamsRead()).isZero();
        assertThat(DocumentedSearch.finished(step.state())).isTrue();
    }

    // Eight streams of an aggregated feed (ids 1 to 8, 8 the newest): Web's logons throughout, one password reset
    // in stream 3; Db's exports (two) in stream 6 only; account deletions nowhere, but a code written in lower case
    // in stream 5.
    static Map<Long, String> aggregated() {
        final Map<Long, String> streams = new LinkedHashMap<>();
        streams.put(8L, line("web", "LOGON", "u1") + line("web", "LOGON", "u2") + line("db", "QUERY", "svc"));
        streams.put(7L, line("web", "LOGON", "u3"));
        streams.put(6L, line("db", "EXPORT", "svc") + line("db", "EXPORT", "svc"));
        streams.put(5L, line("web", "acct_del", "u4"));
        streams.put(4L, line("web", "LOGON", "u5"));
        streams.put(3L, line("web", "LOGON", "u6") + line("web", "PWRESET", "u6"));
        streams.put(2L, line("web", "LOGON", "u7") + line("web", "LOGOFF", "u7"));
        streams.put(1L, line("web", "LOGON", "u8"));
        return streams;
    }

    static String line(final String src, final String code, final String user) {
        return "{\"src\":\"" + src + "\",\"code\":\"" + code + "\",\"user\":\"" + user + "\"}\n";
    }

    static EventType type(final String typeId, final String code) {
        return EventType.builder()
                .typeId(typeId)
                .title(typeId.replace('-', ' '))
                .eventDetail("Process")
                .recognisedBy(List.of(new Way(List.of(Condition.fromJson(Map.of("field", "code", "equals", code))),
                        List.of())))
                .basis(EventType.DOCUMENTATION)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(final Object value) {
        return (Map<String, Object>) value;
    }


    // --------------------------------------------------------------------------------


    // A feed's streams, each one part of text, split as the survey splits a part's head.
    static final class Parts implements FeedParts {

        private final Map<Long, String> streams;
        private final List<Long> read = new ArrayList<>();
        private int readAtMost = Integer.MAX_VALUE;

        Parts(final Map<Long, String> streams) {
            this.streams = streams;
        }

        List<Long> read() {
            return read;
        }

        void readAtMost(final int most) {
            readAtMost = most;
        }

        @Override
        public List<Meta> newest(final String feed, final String streamType, final Long below, final int most) {
            return streams.keySet().stream()
                    .filter(id -> below == null || id < below)
                    .sorted(Comparator.reverseOrder())
                    .limit(most)
                    .map(id -> Meta.builder().id(id).feedName(feed).typeName(streamType).build())
                    .toList();
        }

        @Override
        public Read read(final ToolCallContext context,
                         final String feed,
                         final List<Meta> metas,
                         final String sourceTypeField,
                         final Visitor visitor) {
            final List<Long> done = new ArrayList<>();
            for (final Meta meta : metas) {
                if (done.size() >= readAtMost) {
                    return new Read(done, true);
                }
                final RecordSplitter.Chunk chunk = RecordSplitter.split(streams.get(meta.getId()));
                visitor.records(new PartRecords(meta.getId(), 0, chunk, null, Map.of(), index -> index));
                done.add(meta.getId());
                read.add(meta.getId());
            }
            return new Read(done, false);
        }
    }
}
