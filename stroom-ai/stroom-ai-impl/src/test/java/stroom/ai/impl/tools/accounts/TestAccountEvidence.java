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

package stroom.ai.impl.tools.accounts;

import stroom.ai.impl.tools.accounts.AccountEvidence.Evidence;
import stroom.ai.impl.tools.accounts.AccountEvidence.Seen;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// What the events say of another account beside a person's: the days on the same host near in time, the hosts
/// shared, whether ever near in time, and the elevations naming both.
class TestAccountEvidence {

    @Test
    void anAccountOnThePersonsHostNearInTimeOnTwoDaysIsBehaviourAndOnOneDayIsNot() {
        final List<Seen> events = List.of(
                seen("2026-11-10T09:00:00Z", "ws-01", "jsmith"),
                seen("2026-11-10T09:10:00Z", "ws-01", "jsmith_a"),
                seen("2026-11-11T14:00:00Z", "WS-01", "jsmith"),
                seen("2026-11-11T14:14:00Z", "ws-01", "jsmith_a"),
                // Another host, near in time: seen together, but not on the person's host.
                seen("2026-11-11T14:05:00Z", "srv-09", "jsmith1"),
                // The person's host, but hours away.
                seen("2026-11-12T20:00:00Z", "ws-01", "jsmith1"));

        final Map<String, Evidence> evidence = AccountEvidence.of(List.of("jsmith"), events, ZoneOffset.UTC);

        assertThat(evidence).containsOnlyKeys("jsmith_a", "jsmith1");
        final Evidence admin = evidence.get("jsmith_a");
        assertThat(admin.days()).containsExactly(LocalDate.of(2026, 11, 10), LocalDate.of(2026, 11, 11));
        assertThat(admin.behaviour()).isTrue();
        assertThat(admin.hosts()).containsExactly("ws-01");
        assertThat(admin.events()).isEqualTo(2);
        final Evidence other = evidence.get("jsmith1");
        assertThat(other.days()).isEmpty();
        assertThat(other.behaviour()).isFalse();
        assertThat(other.near()).isTrue();
        assertThat(other.hosts()).containsExactly("ws-01");
        assertThat(other.seenTogether()).isTrue();
    }

    @Test
    void justPastTheNearWindowIsNotNearAndOneDayIsNotEnough() {
        final long past = AccountEvidence.NEAR_MS / 60_000 + 1;
        final List<Seen> events = List.of(
                seen("2026-11-10T09:00:00Z", "ws-01", "jsmith"),
                seen("2026-11-10T09:" + past + ":00Z", "ws-01", "jsmith_a"),
                seen("2026-11-11T09:00:00Z", "ws-01", "jsmith"),
                seen("2026-11-11T09:15:00Z", "ws-01", "jsmith_a"));

        final Evidence admin = AccountEvidence.of(List.of("jsmith"), events, ZoneOffset.UTC).get("jsmith_a");

        assertThat(admin.days()).containsExactly(LocalDate.of(2026, 11, 11));
        assertThat(admin.behaviour()).isFalse();
    }

    @Test
    void anAccountNeverOnTheirHostsNorNearInTimeIsNeverSeenTogether() {
        final Evidence never = AccountEvidence.of(List.of("jsmith"), List.of(
                seen("2026-11-10T09:00:00Z", "ws-01", "jsmith"),
                seen("2026-11-12T09:00:00Z", "srv-02", "adm-jsmith"),
                seen("2026-11-12T10:00:00Z", null, "adm-jsmith")), ZoneOffset.UTC).get("adm-jsmith");

        assertThat(never.seenTogether()).isFalse();
        assertThat(never.events()).isEqualTo(2);
        assertThat(Evidence.NONE.seenTogether()).isFalse();
    }

    @Test
    void anElevationNamingBothIsCountedEitherWayAndThePersonsOwnFormsAreNoCandidate() {
        final List<Seen> events = List.of(
                new Seen(at("2026-11-10T09:00:00Z"), "ws-01", "jsmith", "root_js"),
                new Seen(at("2026-11-10T09:01:00Z"), "ws-01", "jsmith", "JSMITH"),
                new Seen(at("2026-11-10T09:02:00Z"), "srv-01", "ops7", "CORP\\jsmith"),
                seen("2026-11-10T09:03:00Z", "ws-01", "CORP\\jsmith"));

        final Map<String, Evidence> evidence = AccountEvidence.of(List.of("jsmith"), events, ZoneOffset.UTC);

        assertThat(evidence).containsOnlyKeys("root_js", "ops7");
        assertThat(evidence.get("root_js").elevations()).isEqualTo(1);
        assertThat(evidence.get("root_js").events()).isZero();
        assertThat(evidence.get("ops7").elevations()).isEqualTo(1);
        assertThat(evidence.get("ops7").withElevations(4).elevations()).isEqualTo(4);
        assertThat(evidence.get("ops7").withElevations(0).elevations()).isEqualTo(1);
        assertThat(AccountEvidence.isOwn(List.of("jsmith"), "CORP\\JSmith")).isTrue();
        assertThat(AccountEvidence.isOwn(List.of("jsmith"), null)).isFalse();
    }

    private static Seen seen(final String time, final String host, final String account) {
        return new Seen(at(time), host, account, null);
    }

    private static long at(final String time) {
        return Instant.parse(time).toEpochMilli();
    }
}
