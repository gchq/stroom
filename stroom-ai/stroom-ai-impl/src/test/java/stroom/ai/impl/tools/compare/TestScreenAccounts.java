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

import stroom.ai.impl.tools.accounts.AccountLinksKept.By;
import stroom.ai.impl.tools.accounts.AccountLinksKept.Entry;
import stroom.ai.impl.tools.accounts.AccountLinksKept.Kept;
import stroom.ai.impl.tools.compare.ActivityScoring.Finding;
import stroom.ai.impl.tools.compare.AggregateRunner.Table;
import stroom.ai.impl.tools.compare.ScreenAccounts.Identity;
import stroom.ai.impl.tools.instructions.AccountRules;
import stroom.ai.impl.tools.instructions.AccountRules.Line;
import stroom.docref.DocRef;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/// The accounts of no one person in a population screen: a shared account used the same days from several people's
/// hosts, an orphan privileged account with no person and no link, and the accounts that are neither.
class TestScreenAccounts {

    private static final ScreenAccounts.Window WINDOW = new ScreenAccounts.Window(LocalDate.of(2026, 11, 1),
            "2026-11-01 to 2026-11-30");
    // Active in the window.
    private static final LocalDate ACTIVE = LocalDate.of(2026, 11, 20);
    // Seen only in the baseline.
    private static final LocalDate BASELINE = LocalDate.of(2026, 9, 14);
    private static final List<Line> LINES = AccountRules.parse("""
            - any domain: admin {user}_a
            - never: svc_*
            - linked: ops7_a to adoe
            """, "the AGENTS doc in /Indexes");

    @Test
    void anAccountUsedTheSameDaysFromSeveralPeoplesHostsIsShared() {
        final List<Map<String, String>> rows = new ArrayList<>();
        // Each person on their own host every day; the duty account on two of their hosts the same days.
        for (final String day : List.of("2026-11-02", "2026-11-03", "2026-11-04", "2026-11-05")) {
            rows.add(row(day, "adoe", "ws-01"));
            rows.add(row(day, "bkim", "WS-02"));
            rows.add(row(day, "cli", "ws-03"));
        }
        rows.add(row("2026-11-03", "duty", "ws-01"));
        rows.add(row("2026-11-03", "duty", "ws-02"));
        rows.add(row("2026-11-04", "duty", "ws-01"));
        rows.add(row("2026-11-04", "duty", "ws-03"));
        // Once only: not enough days.
        rows.add(row("2026-11-05", "temp", "ws-01"));
        rows.add(row("2026-11-05", "temp", "ws-02"));
        // A person visiting others' desks owns a host of their own: never shared.
        rows.add(row("2026-11-03", "adoe", "ws-02"));
        rows.add(row("2026-11-04", "adoe", "ws-03"));
        rows.add(row("2026-11-04", "adoe", "ws-02"));

        final Map<String, Finding> found = ScreenAccounts.find("Endpoint", new Table(rows, false, 1, List.of(),
                null), active("adoe", "bkim", "cli", "duty", "temp"), LINES, Kept.NONE, WINDOW, Identity.NONE);

        assertThat(found).containsOnlyKeys("duty");
        final Finding duty = found.get("duty");
        assertThat(duty.feature()).isEqualTo(ScreenAccounts.SHARED);
        assertThat(duty.kind()).isEqualTo(ActivityScoring.Kind.ACCOUNT);
        assertThat(duty.value()).isEqualTo(2);
        assertThat(duty.evidence()).isEqualTo("Used on the same day from the hosts of 3 people (adoe, bkim, cli) on "
                                              + "2 days in the window, from ws-01, ws-02, ws-03: a shared account, "
                                              + "linked to no one person.");
        assertThat(ActivityScoring.label(duty.feature())).isEqualTo("A shared account");
    }

    @Test
    void aPrivilegedRulesAccountWhoseOwnerIsntActiveAndThatNoLinkNamesIsAnOrphan() {
        final List<Map<String, String>> rows = List.of(
                row("2026-11-02", "jsmith_a", "srv-01"),
                row("2026-11-02", "gone_a", "srv-01"),
                row("2026-11-03", "gone_a", "srv-02"),
                row("2026-11-02", "left_a", "srv-01"),
                row("2026-11-02", "svc_backup", "srv-01"),
                row("2026-11-02", "ops7_a", "srv-01"),
                row("2026-11-02", "alice", "ws-09"));
        final Map<String, LocalDate> screened = new LinkedHashMap<>(active("jsmith", "adoe", "alice"));
        // Seen in the baseline only: a leaver whose admin account is still in use.
        screened.put("left", BASELINE);

        final Map<String, Finding> found = ScreenAccounts.find("Endpoint", new Table(rows, false, 1, List.of(),
                null), screened, LINES, Kept.NONE, WINDOW, Identity.NONE);

        // jsmith_a's owner is active; ops7_a has a link; alice no privileged shape; svc_backup is a never line's,
        // a service's account: never an orphan.
        assertThat(found).containsOnlyKeys("gone_a", "left_a");
        assertThat(found.get("gone_a").feature()).isEqualTo(ScreenAccounts.ORPHAN);
        assertThat(found.get("gone_a").evidence()).isEqualTo("A privileged account by the line '- any domain: admin "
                                                             + "{user}_a' (the AGENTS doc in /Indexes), active on 2 "
                                                             + "days in the window from srv-01, srv-02, last used on "
                                                             + "2026-11-03, with no person active (its owner gone "
                                                             + "wasn't seen in the screen's period) and no link.");
        assertThat(found.get("left_a").evidence()).contains("last used on 2026-11-02", "(its owner left was seen "
                                                            + "in the baseline, last on 2026-09-14, not in the "
                                                            + "window)");
        assertThat(ActivityScoring.label(ScreenAccounts.ORPHAN)).isEqualTo("A privileged account with no person");
        // A link kept in the chat is a link: the account isn't an orphan.
        assertThat(ScreenAccounts.find("Endpoint", new Table(rows, false, 1, List.of(), null), screened, LINES,
                new Kept(List.of(new Entry("gone_a", "gdoe", true, By.USER, null))), WINDOW, Identity.NONE))
                .containsOnlyKeys("left_a");
    }

    @Test
    void anIdentitySourcesHolderIsAnAccountsOwnerWhereItNamesOne() {
        final List<Map<String, String>> rows = List.of(row("2026-11-02", "gone_a", "srv-01"),
                row("2026-11-02", "left_a", "srv-01"));
        final Identity identity = account -> "gone_a".equals(account)
                ? Optional.of("CORP\\adoe")
                : Optional.empty();

        // gone_a is held by adoe, who is active; left_a's holder isn't known, nor its owner seen.
        assertThat(ScreenAccounts.find("Endpoint", new Table(rows, false, 1, List.of(), null), active("adoe"),
                LINES, Kept.NONE, WINDOW, identity)).containsOnlyKeys("left_a");
    }

    @Test
    void withNoRowsOrNoLinesNothingIsFound() {
        assertThat(ScreenAccounts.find("Endpoint", null, Map.of(), LINES, Kept.NONE, WINDOW, Identity.NONE))
                .isEmpty();
        assertThat(ScreenAccounts.find("Endpoint", new Table(List.of(row("2026-11-02", "gone_a", "srv-01"),
                Map.of("g0", "x")), false, 1, List.of(), null), Map.of(), List.of(), null, WINDOW, null)).isEmpty();
    }

    @Test
    void theAggregateIsEachAccountsEventsByHostAndDayInTheWindow() {
        final AggregateQuery.Source source = new AggregateQuery.Source(new DocRef("ElasticIndex", "u", "Endpoint"),
                "@timestamp", true);
        final AggregateQuery query = ScreenAccounts.query(source, Map.of("org", List.of("Finance")), "user.name",
                "host.name", Instant.parse("2026-11-01T00:00:00Z"), Instant.parse("2026-12-01T00:00:00Z"));

        assertThat(query.bucket()).isEqualTo(AggregateQuery.Bucket.DAY);
        assertThat(query.groups()).containsExactly("user.name", "host.name");
        assertThat(query.filters()).containsOnlyKeys("org");
    }

    // Each account active in the window.
    private static Map<String, LocalDate> active(final String... accounts) {
        final Map<String, LocalDate> out = new LinkedHashMap<>();
        for (final String account : accounts) {
            out.put(account, ACTIVE);
        }
        return out;
    }

    private static Map<String, String> row(final String day, final String account, final String host) {
        return Map.of(AggregateQuery.BUCKET_COLUMN, day, AggregateQuery.groupColumn(0), account,
                AggregateQuery.groupColumn(1), host, "events", "5");
    }
}
