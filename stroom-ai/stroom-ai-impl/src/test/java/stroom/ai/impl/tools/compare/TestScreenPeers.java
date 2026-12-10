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

package stroom.ai.impl.tools.compare;

import stroom.ai.impl.tools.compare.ActivityScoring.PeerData;
import stroom.ai.impl.tools.compare.AggregateRunner.Context;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// A population screen's peers from an indexed group field ([ScreenPeers]): each person's group the value on most of
/// their events, a sample of each group (the same each run) read once, each person compared with their group's
/// sample, themselves left out.
class TestScreenPeers {

    private static final ZoneId ZONE = ZoneId.of("UTC");
    private static final LocalDate FROM = LocalDate.of(2026, 3, 2);
    private static final LocalDate TO = LocalDate.of(2026, 3, 16);

    @Test
    void eachPersonIsComparedWithTheirGroupsSampleThemselvesLeftOut() {
        final CompareFixtures fixtures = new CompareFixtures(ZONE);
        for (int i = 0; i < 4; i++) {
            fixtures.workdays("f" + i, FROM, TO, 9, 10, date -> 3, date -> Map.of("org", "Finance"));
        }
        fixtures.workdays("s0", FROM, TO, 9, 10, date -> 1, date -> Map.of("org", "Sales"));
        // Mostly Finance, once Sales: their group is Finance.
        fixtures.workdays("f4", FROM, TO, 9, 10, date -> 2, date -> Map.of("org", "Finance"));
        fixtures.add("f4", FROM.atTime(12, 0).atZone(ZONE).toInstant(), Map.of("org", "Sales"));
        fixtures.aggregates().pageSize(3);

        final ScreenPeers peers = ScreenPeers.read(fixtures.aggregates(), CompareFixtures.SOURCE,
                CompareFixtures.PERSON_FIELD, "org", Map.of(), FROM.atStartOfDay(ZONE).toInstant(),
                TO.atStartOfDay(ZONE).toInstant(), new Context(ZONE, Duration.ofMinutes(1), 1, () -> false));

        assertThat(peers.people()).isEqualTo(6);
        assertThat(peers.groups()).isEqualTo(2);
        final PeerData f0 = peers.of("f0");
        assertThat(f0.group()).isEqualTo("org 'Finance'");
        assertThat(f0.days().get(FROM)).containsOnlyKeys("f1", "f2", "f3", "f4");
        // Alone in their group: no peers.
        assertThat(peers.of("s0")).isNull();
        assertThat(peers.of("nobody")).isNull();
    }

    @Test
    void aGroupsSampleIsTheSameEachRunAndCapped() {
        final Map<String, String> groupOf = new LinkedHashMap<>();
        for (int i = 0; i < 200; i++) {
            groupOf.put("p" + i, "Big");
        }
        final Map<String, String> reversed = new LinkedHashMap<>();
        for (int i = 199; i >= 0; i--) {
            reversed.put("p" + i, "Big");
        }

        final List<String> sample = ScreenPeers.sample(groupOf, ScreenPeers.SAMPLE + 1).get("Big");

        assertThat(sample).hasSize(ScreenPeers.SAMPLE + 1).doesNotHaveDuplicates();
        assertThat(ScreenPeers.sample(reversed, ScreenPeers.SAMPLE + 1).get("Big")).isEqualTo(sample);
    }
}
