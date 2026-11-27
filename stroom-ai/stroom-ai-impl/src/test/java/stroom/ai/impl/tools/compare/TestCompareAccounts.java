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

import stroom.ai.impl.tools.accounts.AccountLinking.Basis;
import stroom.ai.impl.tools.accounts.AccountLinksKept.By;
import stroom.ai.impl.tools.accounts.AccountLinksKept.Entry;
import stroom.ai.impl.tools.accounts.AccountLinksKept.Kept;
import stroom.ai.impl.tools.compare.AggregateRunner.Table;
import stroom.ai.impl.tools.instructions.AccountRules;
import stroom.ai.impl.tools.instructions.AccountRules.Line;
import stroom.docref.DocRef;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/// The other accounts `compare_activity` looks for, from aggregates only: the rules' shapes of the person's accounts
/// in their written form, the linked lines', the chat's links, and each found decided as a timeline decides it.
class TestCompareAccounts {

    private static final List<Line> LINES = AccountRules.parse("""
            - domain CORP: admin {user}_a
            - any domain: adm-{user}
            - linked: ops7 to CORP\\jsmith, bob_a to bob
            - never: svc_*
            """, "the AGENTS doc in /Indexes");

    @Test
    void theAccountsLookedForAreTheRulesShapesInTheirWrittenFormTheLinkedLinesAndTheChats() {
        final Kept kept = new Kept(List.of(new Entry("root7", "CORP\\jsmith", true, By.EVIDENCE, "elevation"),
                new Entry("jsmith1", "jsmith", false, By.USER, null)));

        assertThat(CompareAccounts.candidates(List.of("CORP\\jsmith"), LINES, kept)).containsExactly(
                "CORP\\jsmith_a", "CORP\\adm-jsmith", "ops7", "root7");
        // Another domain's account takes only the shapes of any domain; one written with no domain takes both.
        assertThat(CompareAccounts.candidates(List.of("LAB\\jsmith"), LINES, Kept.NONE)).containsExactly(
                "LAB\\adm-jsmith");
        assertThat(CompareAccounts.candidates(List.of("jsmith@corp.example"), LINES, Kept.NONE)).containsExactly(
                "jsmith_a@corp.example", "adm-jsmith@corp.example");
        assertThat(CompareAccounts.candidates(List.of("jsmith"), List.of(), Kept.NONE)).isEmpty();
    }

    @Test
    void eachAccountFoundWithEventsIsDecidedAsATimelineDecidesIt() {
        final Table table = new Table(List.of(
                Map.of("g0", "CORP\\jsmith_a", "events", "120"),
                Map.of("g0", "ops7", "events", "4"),
                Map.of("g0", "svc_jsmith", "events", "9"),
                Map.of("g0", "jsmith_a", "g1", "CORP", "events", "3"),
                Map.of("events", "1")), false, 1, List.of(), null);

        final List<CompareAccounts.Found> found = CompareAccounts.decide(table, List.of("CORP\\jsmith"), LINES,
                Kept.NONE);

        assertThat(found).extracting(one -> one.decision().account(), one -> one.decision().basis(),
                CompareAccounts.Found::events).containsExactly(
                tuple("CORP\\jsmith_a", Basis.DOMAIN_RULE, 120L),
                tuple("ops7", Basis.EXCEPTION, 4L),
                tuple("svc_jsmith", Basis.NEVER, 9L),
                tuple("jsmith_a", Basis.DOMAIN_RULE, 3L));
        // Its events weren't read, so nothing is said of being seen together.
        assertThat(found.getFirst().decision().worthALook()).isNull();
        assertThat(CompareAccounts.decide(null, List.of("jsmith"), LINES, Kept.NONE)).isEmpty();
    }

    @Test
    void theAggregateCountsTheAccountsEventsByAccountAndDomain() {
        final AggregateQuery.Source source = new AggregateQuery.Source(new DocRef("ElasticIndex", "u", "Endpoint"),
                "@timestamp", true);

        final AggregateQuery query = CompareAccounts.query(source, "user.name", "user.domain", List.of("jsmith_a"),
                Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-12-01T00:00:00Z"));

        assertThat(query.groups()).containsExactly("user.name", "user.domain");
        assertThat(query.filters()).containsEntry("user.name", List.of("jsmith_a"));
        assertThat(CompareAccounts.query(source, "user.name", null, List.of("x"), Instant.EPOCH, Instant.EPOCH)
                .groups()).containsExactly("user.name");
    }
}
