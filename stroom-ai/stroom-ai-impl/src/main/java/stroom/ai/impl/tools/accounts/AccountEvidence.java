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

import stroom.ai.impl.tools.instructions.AccountRules;
import stroom.ai.impl.workspace.ToolDeadline;
import stroom.util.shared.NullSafe;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/// What the events say of another account beside a person's own: the behaviour (the two on the same host within
/// [#NEAR_MS] of each other, on [#MIN_DAYS] or more days), whether they were ever seen together (a host they share,
/// or any events near in time), and elevations (an event of one naming the other as the account it ran as). A name
/// match is never evidence of its own: `jsmith` in `jsmith1` may be someone else's account.
public final class AccountEvidence {

    /// How near in time an event of the other account is to one of the person's to be seen with it.
    public static final long NEAR_MS = 15 * 60_000L;
    /// The fewest days the two are on the same host near in time for the behaviour to confirm a link.
    public static final int MIN_DAYS = 2;

    private AccountEvidence() {
        // Static only.
    }

    /// @param own    The person's own accounts, as the events hold them.
    /// @param events Every event read: the person's and the other accounts'.
    /// @param zone   The zone the days are in.
    /// @return The evidence of each other account seen in the events, by the account as they hold it.
    public static Map<String, Evidence> of(final Collection<String> own,
                                           final List<Seen> events,
                                           final ZoneId zone) {
        final List<String> owned = own == null
                ? List.of()
                : List.copyOf(own);
        final Map<String, List<Long>> ownByHost = new HashMap<>();
        final List<Long> ownTimes = new ArrayList<>();
        final List<Seen> others = new ArrayList<>();
        for (final Seen event : NullSafe.list(events)) {
            ToolDeadline.checkStop();
            if (isOwn(owned, event.account())) {
                ownTimes.add(event.time());
                NullSafe.consume(host(event.host()), host -> ownByHost.computeIfAbsent(host, k -> new ArrayList<>())
                        .add(event.time()));
            } else if (event.account() != null) {
                others.add(event);
            }
        }
        final long[] allOwn = sorted(ownTimes);
        final Map<String, long[]> byHost = new HashMap<>();
        ownByHost.forEach((host, times) -> byHost.put(host, sorted(times)));
        final Map<String, Builder> out = new LinkedHashMap<>();
        for (final Seen event : others) {
            ToolDeadline.checkStop();
            final Builder evidence = out.computeIfAbsent(event.account(), k -> new Builder());
            evidence.events++;
            final String host = host(event.host());
            final long[] onHost = host == null
                    ? null
                    : byHost.get(host);
            if (onHost != null) {
                evidence.hosts.add(host);
                if (near(onHost, event.time())) {
                    evidence.days.add(Instant.ofEpochMilli(event.time()).atZone(zone).toLocalDate());
                }
            }
            if (near(allOwn, event.time())) {
                evidence.near = true;
            }
            if (isOwn(owned, event.runAs())) {
                evidence.elevations++;
            }
        }
        // The person's own events naming another account as the one they ran as.
        for (final Seen event : NullSafe.list(events)) {
            if (event.runAs() != null && isOwn(owned, event.account()) && !isOwn(owned, event.runAs())) {
                final String key = others.stream()
                        .map(Seen::account)
                        .filter(account -> AccountRules.sameAccount(account, event.runAs()))
                        .findFirst()
                        .orElse(event.runAs());
                out.computeIfAbsent(key, k -> new Builder()).elevations++;
            }
        }
        final Map<String, Evidence> evidence = new LinkedHashMap<>();
        out.forEach((account, built) -> evidence.put(account, built.build()));
        return evidence;
    }

    /// @param own     The person's own accounts.
    /// @param account An account, or null.
    /// @return True if it is one of them ([AccountRules#sameAccount]).
    public static boolean isOwn(final Collection<String> own, final String account) {
        return account != null && NullSafe.collection(own).stream()
                .anyMatch(one -> AccountRules.sameAccount(one, account));
    }

    private static String host(final String host) {
        return NullSafe.isBlankString(host)
                ? null
                : host.strip().toLowerCase(Locale.ROOT);
    }

    private static long[] sorted(final List<Long> times) {
        final long[] out = times.stream().mapToLong(Long::longValue).toArray();
        Arrays.sort(out);
        return out;
    }

    // True if a time in the sorted times is within NEAR_MS of the time.
    private static boolean near(final long[] times, final long time) {
        if (times.length == 0) {
            return false;
        }
        final int at = Arrays.binarySearch(times, time);
        if (at >= 0) {
            return true;
        }
        final int next = -at - 1;
        return (next < times.length && times[next] - time <= NEAR_MS)
               || (next > 0 && time - times[next - 1] <= NEAR_MS);
    }


    // --------------------------------------------------------------------------------


    /// One event as the evidence reads it.
    ///
    /// @param time    When, in epoch milliseconds.
    /// @param host    Its host, or null.
    /// @param account Whose account it is, as the event holds it.
    /// @param runAs   The account it ran as (an elevation), or null.
    public record Seen(long time, String host, String account, String runAs) {

    }


    // --------------------------------------------------------------------------------


    /// What the events say of one other account.
    ///
    /// @param events      Its events read.
    /// @param days        The days it was on a host of the person's within [#NEAR_MS] of one of their events.
    /// @param hosts       The person's hosts it was seen on, lower case.
    /// @param near        True if any of its events was within [#NEAR_MS] of one of the person's, on any host.
    /// @param elevations  The events naming both: one of the person's running as it, or it running as theirs.
    public record Evidence(long events, Set<LocalDate> days, Set<String> hosts, boolean near, long elevations) {

        /// No evidence: nothing seen.
        public static final Evidence NONE = new Evidence(0, Set.of(), Set.of(), false, 0);

        /// Copies the sets, in order.
        public Evidence {
            days = Collections.unmodifiableSet(new TreeSet<>(NullSafe.set(days)));
            hosts = Collections.unmodifiableSet(new TreeSet<>(NullSafe.set(hosts)));
        }

        /// @return True if the behaviour confirms a link: on the same host near in time on [#MIN_DAYS] or more days.
        public boolean behaviour() {
            return days.size() >= MIN_DAYS;
        }

        /// @return True if the two were ever seen together: a host they share, or events near in time.
        public boolean seenTogether() {
            return !hosts.isEmpty() || near;
        }

        /// @param elevated More elevations, counted elsewhere (e.g. by an aggregate before the events were read).
        /// @return It with the more of the two counts.
        public Evidence withElevations(final long elevated) {
            return new Evidence(events, days, hosts, near, Math.max(elevations, elevated));
        }
    }


    // --------------------------------------------------------------------------------


    private static final class Builder {

        private long events;
        private final Set<LocalDate> days = new TreeSet<>();
        private final Set<String> hosts = new TreeSet<>();
        private boolean near;
        private long elevations;

        private Evidence build() {
            return new Evidence(events, days, hosts, near, elevations);
        }
    }
}
