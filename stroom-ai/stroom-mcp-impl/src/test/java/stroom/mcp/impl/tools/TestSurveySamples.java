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
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.meta.api.MetaService;
import stroom.meta.shared.Meta;
import stroom.meta.shared.Status;
import stroom.query.api.ExpressionOperator;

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
    void aScopeTooBigToListHasOneStreamFoundInEachSliceOfItsTime() {
        final List<Meta> many = new ArrayList<>();
        for (int i = 0; i <= SurveySamples.MOST_LISTED; i++) {
            many.add(meta(i + 1, START + i * 1_000L));
        }
        final List<String> searches = new ArrayList<>();
        final List<Meta> picked = SurveySamples.pick((expression, limit, newestFirst) -> {
            searches.add(String.valueOf(limit));
            if (limit > 1) {
                return many;
            }
            // A slice's search, or the newest: a stream of its own.
            return List.of(many.get(Math.min(many.size() - 1, searches.size() * 10)));
        }, ExpressionOperator.builder().build(), 5, START, START + 100_000L, said -> {
        });

        assertThat(picked).hasSize(5);
        // The listing, the newest, then a search a slice.
        assertThat(searches).hasSize(2 + 5);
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
                .containsEntry("from", "2026-12-01T00:00:00.000Z")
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
}
