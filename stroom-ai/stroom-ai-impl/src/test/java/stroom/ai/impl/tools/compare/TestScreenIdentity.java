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

import stroom.ai.impl.tools.accounts.Identity;
import stroom.ai.impl.tools.accounts.Identity.Row;
import stroom.ai.impl.tools.compare.ActivityScoring.Finding;
import stroom.ai.impl.tools.compare.AggregateRunner.Table;
import stroom.ai.impl.tools.instructions.AccountRules;
import stroom.ai.impl.tools.instructions.AccountRules.Line;
import stroom.ai.impl.tools.instructions.IdentityLine;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// A population screen with an identity source: a person's accounts grouped under them, each keeping its own
/// baseline; orphan privileged accounts by the source (not in it, or held only by leavers), never a service account.
class TestScreenIdentity {

    private static final IdentityLine LINE = IdentityLine.parse("- identity: Elastic Index People, person Id, "
                                                                + "accounts Login, privileged Admin, status Status",
            "the AGENTS doc in /").orElseThrow();
    private static final Identity IDENTITY = Identity.of(LINE, "Elastic Index People {u}", List.of(
            new Row("P1", "jsmith", null, "Active", null),
            new Row("P1", "jsmith_a", true, "Active", null),
            new Row("P2", "adoe", null, "Active", null),
            new Row("P3", "gone", null, "Terminated", null),
            new Row("P3", "gone_ops", true, "Terminated", null),
            new Row("P3", "gone_view", null, "Terminated", null)), List.of());
    private static final List<Line> LINES = AccountRules.parse("- any domain: admin {user}_a\n- never: svc_*",
            "the AGENTS doc in /");
    private static final Instant WINDOW = Instant.parse("2026-05-04T00:00:00Z");

    @Test
    void aPersonsAccountsAreGroupedUnderThemEachFindingNamingItsAccount() {
        final Map<String, List<Finding>> findings = new LinkedHashMap<>();
        findings.put("jsmith", new ArrayList<>(List.of(finding("Proxy", "volume"))));
        findings.put("jsmith_a", new ArrayList<>(List.of(finding("Proxy", "novelty"))));
        findings.put("adoe", new ArrayList<>(List.of(finding("Proxy", "volume"))));
        findings.put("stranger", new ArrayList<>(List.of(finding("Proxy", "volume"))));
        final Map<String, Map<String, PopulationScreen.Hours>> hours = new LinkedHashMap<>();
        hours.put("jsmith", Map.of("Proxy", new PopulationScreen.Hours(8, 17)));
        hours.put("adoe", Map.of("Proxy", new PopulationScreen.Hours(9, 18)));

        final ScreenIdentity.Grouped grouped = ScreenIdentity.group(findings, hours, IDENTITY);

        assertThat(grouped.findings()).containsOnlyKeys("P1", "adoe", "stranger");
        assertThat(grouped.findings().get("P1")).extracting(Finding::source)
                .containsExactly("Proxy (jsmith)", "Proxy (jsmith_a)");
        assertThat(grouped.findings().get("adoe")).extracting(Finding::source).containsExactly("Proxy");
        assertThat(grouped.hours().get("P1")).containsOnlyKeys("Proxy (jsmith)");
        assertThat(grouped.hours().get("adoe")).containsOnlyKeys("Proxy");
        assertThat(grouped.grouped()).containsExactly("P1 (jsmith, jsmith_a)");
    }

    @Test
    void anOrphanIsAPrivilegedShapeNotInTheSourceOrAPrivilegedAccountOfALeaver() {
        final List<Map<String, String>> rows = new ArrayList<>();
        for (final String account : List.of("jsmith", "jsmith_a", "nobody_a", "gone_ops", "gone_view", "svc_x_a",
                "adoe")) {
            rows.add(row(account, "ws-1", "2026-05-05"));
            rows.add(row(account, "ws-1", "2026-05-07"));
        }
        final Map<String, Instant> first = Map.of("jsmith", Instant.parse("2026-01-05T00:00:00Z"),
                "gone", Instant.parse("2026-01-05T00:00:00Z"), "nobody_a", Instant.parse("2026-05-05T00:00:00Z"));

        final Map<String, Finding> orphans = ScreenIdentity.orphans("Endpoint", new Table(rows, false, 1, List.of(),
                null), LINES, IDENTITY, first, WINDOW, "2026-05-04 to 2026-05-29");

        // jsmith_a is P1's (current); gone_view isn't privileged; svc_x_a matches a never line; adoe is ordinary.
        assertThat(orphans).containsOnlyKeys("nobody_a", "gone_ops");
        assertThat(orphans.get("nobody_a").feature()).isEqualTo(ScreenAccounts.ORPHAN);
        assertThat(orphans.get("nobody_a").evidence()).contains("by the line '- any domain: admin {user}_a'",
                "doesn't hold", "last used on 2026-05-07", "its owner (nobody) wasn't seen in the baseline");
        assertThat(orphans.get("gone_ops").evidence()).contains("holds only for P3, who has left (their status is "
                                                                + "'Terminated')", "active on 2 days",
                "its owner (gone, gone_view, P3) was seen in the baseline");
    }

    @Test
    void aLeaverInAnEarlierDumpButNotTheLatestHoldsAnOrphan() {
        final IdentityLine dumps = IdentityLine.parse("- identity: Elastic Index Directory, person Id, accounts "
                                                      + "Login, privileged Admin, time DumpTime", null).orElseThrow();
        final Instant may1 = Instant.parse("2026-05-01T00:00:00Z");
        final Instant may2 = Instant.parse("2026-05-02T00:00:00Z");
        final Identity identity = Identity.of(dumps, "Directory", List.of(new Row("P1", "jsmith", null, null, may2),
                new Row("P9", "left_ops", true, null, may1)), List.of());

        final Map<String, Finding> orphans = ScreenIdentity.orphans("Endpoint", new Table(List.of(row("left_ops",
                "srv-1", "2026-05-06")), false, 1, List.of(), null), List.of(), identity, Map.of(), WINDOW, "w");

        assertThat(orphans).containsOnlyKeys("left_ops");
        assertThat(orphans.get("left_ops").evidence()).contains("in the dump of " + may1 + " but not the latest ("
                                                                + may2 + ")", "from srv-1");
    }

    private static Map<String, String> row(final String account, final String host, final String day) {
        final Map<String, String> row = new LinkedHashMap<>();
        row.put(AggregateQuery.groupColumn(0), account);
        row.put(AggregateQuery.groupColumn(1), host);
        row.put(AggregateQuery.BUCKET_COLUMN, day);
        return row;
    }

    private static Finding finding(final String source, final String feature) {
        return new Finding(source, feature, "2026-05-05", 1, 10, 5, "evidence", "alternative",
                ActivityScoring.Kind.DAY);
    }
}
