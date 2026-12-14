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

import stroom.ai.impl.AiSamplingConfig;
import stroom.ai.impl.tools.sample.FeedSampling;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.meta.api.MetaService;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaFields;
import stroom.meta.shared.Status;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.util.shared.NullSafe;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// A build's survey sample: its recommended cap, how its streams are spread, the user's own answer, and how it is
/// kept and said.
class TestSurveySamples {

    private static final long START = Instant.parse("2026-12-01T00:00:00Z").toEpochMilli();

    @Test
    void theCapIsTheBudgetOverTheCostOfAStreamAtLeastTheFloorAndNoMoreThanTheScopeOrCeiling() {
        // 1,000 MB at 2 MB a stream: 500.
        assertThat(SurveySamples.cap(10_000, 2_000_000L, 2_000_000, 1_000, 1_000)).isEqualTo(500);
        // Small streams: the budget holds far more than the ceiling.
        assertThat(SurveySamples.cap(10_000, 5_000L, 2_000_000, 1_000, 1_000)).isEqualTo(1_000);
        // Streams bigger than a stream's read cost only what is read of them.
        assertThat(SurveySamples.cap(10_000, 50_000_000L, 2_000_000, 1_000, 1_000)).isEqualTo(500);
        // A tight budget still reads the floor.
        assertThat(SurveySamples.cap(10_000, 2_000_000L, 2_000_000, 1, 1_000)).isEqualTo(SurveySamples.FLOOR);
        // No more than the scope holds, even under the floor.
        assertThat(SurveySamples.cap(12, 2_000_000L, 2_000_000, 1, 1_000)).isEqualTo(12);
        assertThat(SurveySamples.cap(0, 2_000_000L, 2_000_000, 1_000, 1_000)).isZero();
    }

    @Test
    void aScopeOfUnknownSizeCostsTheMostReadOfAStream() {
        assertThat(SurveySamples.cap(10_000, null, 2_000_000, 1_000, 1_000)).isEqualTo(500);
        assertThat(SurveySamples.cap(10_000, null, 2_000_000, 10, 1_000)).isEqualTo(SurveySamples.FLOOR);
    }

    @Test
    void noMoreThanTheMostAreKeptAllWhenFewer() {
        final List<Meta> streams = hourly(10);

        assertThat(SurveySamples.spread(streams, 10)).isEqualTo(streams);
        assertThat(SurveySamples.spread(streams, 20)).isEqualTo(streams);
        assertThat(SurveySamples.spread(streams, 0)).isEmpty();
    }

    @Test
    void theStreamsKeptAreSpreadEvenlyOverTheirTimeTheOldestAndNewestAmongThem() {
        final List<Long> kept = SurveySamples.spread(hourly(48), 12).stream().map(Meta::getId).toList();

        // One every four hours, the newest in place of the first of the last four.
        assertThat(kept).containsExactly(1L, 5L, 9L, 13L, 17L, 21L, 25L, 29L, 33L, 37L, 41L, 48L);
    }

    @Test
    void quietHoursLeaveTheirShareToTheBusyOnes() {
        // 40 streams in the first hour, one in the last: 10 kept, spread over the busy hour too.
        final List<Meta> streams = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            streams.add(meta(i + 1, START + Duration.ofSeconds(i * 60L).toMillis()));
        }
        streams.add(meta(41, START + Duration.ofHours(23).toMillis()));

        final List<Meta> kept = SurveySamples.spread(streams, 10);

        assertThat(kept).hasSize(10).extracting(Meta::getId).contains(1L, 41L).doesNotHaveDuplicates();
        // Oldest first.
        assertThat(kept).isSortedAccordingTo((a, b) -> Long.compare(a.getCreateMs(), b.getCreateMs()));
    }

    @Test
    void theSameStreamsAreKeptEachTime() {
        final List<Meta> streams = hourly(100);

        assertThat(SurveySamples.spread(streams, 30)).isEqualTo(SurveySamples.spread(new ArrayList<>(streams)
                .reversed(), 30));
    }

    @Test
    void aScopeOfMoreStreamsThanAPageIsListedPageByPageAndSpreadInMemory() {
        // Review #17 (2026-12-04): a scope of more than a page was searched again for each slice of its time.
        final List<Meta> many = new ArrayList<>();
        for (int i = 0; i < SurveySamples.MOST_LISTED * 2 + 500; i++) {
            // Two streams a second: a page ends part-way through a second's streams.
            many.add(meta(i + 1, START + i / 2 * 1_000L));
        }
        final List<Integer> limits = new ArrayList<>();
        final List<Meta> picked = SurveySamples.pick((expression, limit, newestFirst) -> {
            limits.add(limit);
            final long from = createdFrom(expression);
            return many.stream().filter(meta -> meta.getCreateMs() >= from).limit(limit).toList();
        }, ExpressionOperator.builder().build(), 5, said -> {
        });

        // Three pages, each a search, and no search a slice.
        assertThat(limits).containsExactly(SurveySamples.MOST_LISTED, SurveySamples.MOST_LISTED,
                SurveySamples.MOST_LISTED);
        assertThat(picked).hasSize(5).isEqualTo(SurveySamples.spread(many, 5));
        assertThat(picked.getLast()).isEqualTo(many.getLast());
    }

    // The time a page's search starts from: its create time term's, or none.
    private static long createdFrom(final ExpressionOperator expression) {
        for (final ExpressionItem item : NullSafe.list(expression.getChildren())) {
            if (item instanceof final ExpressionTerm term && MetaFields.CREATE_TIME.getFldName().equals(
                    term.getField())) {
                return Instant.parse(term.getValue()).toEpochMilli();
            }
        }
        return Long.MIN_VALUE;
    }

    @Test
    void theUsersOwnAnswerNamesStreamsHoursOrDays() {
        assertThat(SurveySamples.parse("800 streams")).contains(new SurveySamples.Choice(SurveySamples.STREAMS, 800,
                null));
        assertThat(SurveySamples.parse("1,500 Streams please")).contains(new SurveySamples.Choice(
                SurveySamples.STREAMS, 1_500, null));
        assertThat(SurveySamples.parse("the last 48 hours")).contains(new SurveySamples.Choice(SurveySamples.PERIOD,
                null, 48));
        assertThat(SurveySamples.parse("72h")).contains(new SurveySamples.Choice(SurveySamples.PERIOD, null, 72));
        assertThat(SurveySamples.parse("2 days")).contains(new SurveySamples.Choice(SurveySamples.PERIOD, null, 48));
    }

    // Seen in user testing (2026-12-04): "100 streams over the last 24 hours" read as 100 streams over the feed's
    // life, its hours lost.
    @Test
    void anAnswerNamingStreamsAndHoursIsThatManyStreamsOverThePeriod() {
        assertThat(SurveySamples.parse("100 streams over the last 24 hours")).contains(new SurveySamples.Choice(
                SurveySamples.PERIOD, 100, 24));
        assertThat(SurveySamples.parse("the last 2 days, 300 streams")).contains(new SurveySamples.Choice(
                SurveySamples.PERIOD, 300, 48));
        // The first of each is taken.
        assertThat(SurveySamples.parse("50 streams, 12 hours, or 80 streams over 6 hours")).contains(
                new SurveySamples.Choice(SurveySamples.PERIOD, 50, 12));
        assertThat(SurveySamples.parse("0 streams over 24 hours")).contains(new SurveySamples.Choice(
                SurveySamples.PERIOD, null, 24));
    }

    // Review #14 (2026-12-04): a stream of several parts was costed as one, so a multi-part feed's cap and time were
    // too low by as many times as the parts read.
    @Test
    void aStreamCostsEachPartReadUpToItsSize() {
        // 20 parts of 3 MB (60 MB): 20 parts read up to 2 MB each, 40 MB.
        assertThat(SurveySamples.perStream(new SurveySamples.Scope(100, 60_000_000L, false, 20), 2_000_000))
                .isEqualTo(40_000_000L);
        // Small parts: their size.
        assertThat(SurveySamples.perStream(new SurveySamples.Scope(100, 600_000L, false, 3), 2_000_000))
                .isEqualTo(600_000L);
        // Past the most parts read (20), only those read cost.
        assertThat(SurveySamples.perStream(new SurveySamples.Scope(100, null, false, 787), 2_000_000))
                .isEqualTo(40_000_000L);
        // A size not known, of one part: the most read of it.
        assertThat(SurveySamples.perStream(new SurveySamples.Scope(100, null, false), 2_000_000))
                .isEqualTo(2_000_000L);
        // 1,000 MB at 40 MB a stream: 25.
        assertThat(SurveySamples.cap(new SurveySamples.Scope(10_000, 60_000_000L, false, 20), 2_000_000, 1_000,
                1_000)).isEqualTo(25);
    }

    @Test
    void aMultiPartFeedsCostSaysEveryPartRead() {
        final SurveySamples samples = new SurveySamples(() -> Mockito.mock(MetaService.class),
                Mockito.mock(StreamReader.class));

        assertThat(samples.cost(10, new SurveySamples.Scope(100, 9_000_000L, false, 3), new AiSamplingConfig()))
                .isEqualTo("about 60 MB");
    }

    @Test
    void aKeptSampleIsNamedAgainOnlyByTheSameKindCountAndPeriod() {
        final Map<String, Object> period = new LinkedHashMap<>();
        period.put(SurveySamples.KIND, SurveySamples.PERIOD);
        period.put(SurveySamples.HOURS, 24);
        period.put(SurveySamples.COUNT, 500);
        period.put(SurveySamples.WINDOW_KEY, "latest_hours=24");
        final SurveySamples.Kept kept = SurveySamples.Kept.of(period);

        assertThat(kept.sameAs(new SurveySamples.Choice(SurveySamples.PERIOD, null, 24))).isTrue();
        assertThat(kept.sameAs(new SurveySamples.Choice(SurveySamples.PERIOD, 500, 24))).isTrue();
        assertThat(kept.sameAs(new SurveySamples.Choice(SurveySamples.PERIOD, 100, 24))).isFalse();
        assertThat(kept.sameAs(new SurveySamples.Choice(SurveySamples.PERIOD, null, 48))).isFalse();
        assertThat(kept.sameAs(new SurveySamples.Choice(SurveySamples.STREAMS, 500, null))).isFalse();

        final Map<String, Object> streams = new LinkedHashMap<>();
        streams.put(SurveySamples.KIND, SurveySamples.STREAMS);
        streams.put(SurveySamples.COUNT, 1_000);
        streams.put(SurveySamples.ASKED, 5_000);
        final SurveySamples.Kept cut = SurveySamples.Kept.of(streams);

        // Asked for 5,000 and cut to 1,000: named again as 5,000.
        assertThat(cut.sameAs(new SurveySamples.Choice(SurveySamples.STREAMS, 5_000, null))).isTrue();
        assertThat(cut.sameAs(new SurveySamples.Choice(SurveySamples.STREAMS, 1_000, null))).isFalse();
    }

    @Test
    void aSampleOfEveryStreamIsTheFeedsStreamsNowAndAnotherThoseItPicked() {
        final List<ExpressionOperator> searches = new ArrayList<>();
        final List<Meta> feed = hourly(6);
        final FeedSampling.StreamFinder finder = (expression, limit, newestFirst) -> {
            searches.add(expression);
            return feed;
        };
        final SurveySamples.Kept all = SurveySamples.Kept.of(Map.of(SurveySamples.KIND, SurveySamples.ALL));

        assertThat(SurveySamples.streamsOf(finder, "FEED", all)).hasSize(6);
        assertThat(all.streamType()).isEqualTo("Raw Events");
        assertThat(all.reply()).containsEntry("chosen", "").doesNotContainKey("reading");

        final SurveySamples.Kept picked = SurveySamples.Kept.of(Map.of(SurveySamples.KIND, SurveySamples.STREAMS,
                SurveySamples.IDS, List.of(2, 4)));

        SurveySamples.streamsOf(finder, "FEED", picked);

        // One search for the ids, as OR terms.
        assertThat(searches).hasSize(2);
        assertThat(searches.getLast().toString()).contains("Id = 2", "Id = 4");
    }

    @Test
    void anAnswerNamingNoNumberOfStreamsOrHoursIsNone() {
        assertThat(SurveySamples.parse("lots")).isEmpty();
        assertThat(SurveySamples.parse("0 streams")).isEmpty();
        assertThat(SurveySamples.parse("500")).isEmpty();
        assertThat(SurveySamples.parse(null)).isEmpty();
    }

    @Test
    void aKeptPeriodIsSaidWithItsEndsAndHowManyOfItsStreamsAreRead() {
        final Map<String, Object> kept = new LinkedHashMap<>();
        kept.put(SurveySamples.KIND, SurveySamples.PERIOD);
        kept.put(SurveySamples.HOW, SurveySamples.CHOSEN);
        kept.put(SurveySamples.HOURS, 24);
        kept.put(SurveySamples.COUNT, 1_000);
        kept.put(SurveySamples.IN_SCOPE, 2_345);
        kept.put(SurveySamples.RECOMMENDED, 500);
        kept.put(SurveySamples.SAID, "the 24 hours to the newest stream (2026-12-02T00:00:00.000Z)");
        kept.put(SurveySamples.ENDS, Map.of("from", "2026-12-01T00:00:00.000Z", "from_exclusive", true,
                "to", "2026-12-02T00:00:00.000Z", "said", "the 24 hours to the newest stream"));

        final SurveySamples.Kept sample = SurveySamples.Kept.of(kept);

        assertThat(sample.window().fromMs()).isEqualTo(START);
        assertThat(sample.window().fromExclusive()).isTrue();
        assertThat(sample.window().latestHours()).isEqualTo(24);
        assertThat(sample.reply()).containsEntry("chosen", "the 24 hours to the newest stream "
                                                           + "(2026-12-02T00:00:00.000Z)")
                .containsEntry("reading", 1_000)
                .containsEntry("recommended", 500)
                .containsEntry("time_from", "2026-12-01T00:00:00.000Z")
                .containsEntry("note", "2,345 streams in the period; 1,000 read, spread over them");
    }

    @Test
    void aKeptNumberOfStreamsKeepsTheirIdsButTheReplyDoesNotSayThem() {
        final Map<String, Object> kept = new LinkedHashMap<>();
        kept.put(SurveySamples.KIND, SurveySamples.STREAMS);
        kept.put(SurveySamples.COUNT, 3);
        kept.put(SurveySamples.IN_SCOPE, 3);
        kept.put(SurveySamples.SAID, "3 streams spread over the feed's life");
        kept.put(SurveySamples.IDS, List.of(4, 9, 12));

        final SurveySamples.Kept sample = SurveySamples.Kept.of(kept);

        assertThat(sample.ids()).containsExactly(4L, 9L, 12L);
        assertThat(sample.window()).isNull();
        assertThat(sample.reply()).doesNotContainKey(SurveySamples.IDS).doesNotContainKey("note");
    }

    @Test
    void theCostIsEstimatedFromTheNodesPaceOnceItHasRead() {
        final SurveySamples samples = new SurveySamples(() -> Mockito.mock(MetaService.class),
                Mockito.mock(StreamReader.class));
        final SurveySamples.Scope scope = new SurveySamples.Scope(1_000, 1_000_000L, false);
        final AiSamplingConfig sampling = new AiSamplingConfig();

        assertThat(samples.cost(100, scope, sampling)).isEqualTo("about 100 MB");
        assertThat(samples.msPerMb()).isEmpty();

        // 50 MB read in a minute: 100 MB in two.
        samples.paced(50_000_000L, 60_000L);

        assertThat(samples.cost(100, scope, sampling)).isEqualTo("about 100 MB, an estimated 2 min");
        assertThat(samples.cost(100, new SurveySamples.Scope(1_000, null, false), sampling))
                .startsWith("up to 200 MB");
    }

    private static List<Meta> hourly(final int count) {
        final List<Meta> streams = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            streams.add(meta(i + 1, START + Duration.ofHours(i).toMillis()));
        }
        return streams;
    }

    private static Meta meta(final long id, final long createMs) {
        return Meta.builder().id(id).feedName("F").typeName("Raw Events").status(Status.UNLOCKED).createMs(createMs)
                .build();
    }

    // Decided by the user (2026-12-04): the first source type form's candidates are read from as many of the
    // sample's streams as 5% of its reading budget holds, at least 3, no more than it has.
    @Test
    void theCandidatesStreamsAreAShareOfTheSamplesBudget() {
        // 1,000 MB: 50 MB at 2 MB a head.
        assertThat(SurveySamples.candidateStreams(2_000_000, 1_000, 1_000)).isEqualTo(25);
        assertThat(SurveySamples.candidateStreams(2_000_000, 1_000, 10)).isEqualTo(10);
        // Large heads, a small budget: never fewer than 3.
        assertThat(SurveySamples.candidateStreams(2_000_000, 5, 50)).isEqualTo(3);
        assertThat(SurveySamples.candidateStreams(2_000_000, 5, 2)).isEqualTo(2);
        // A head size that can't be told is taken as 1 byte, not divided by.
        assertThat(SurveySamples.candidateStreams(0, 1, 40)).isEqualTo(40);
    }
}
