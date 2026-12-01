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

import stroom.ai.impl.tools.generation.XsltStyle;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.PlannedField;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

/// An index plan drafted again once the translation mapping changed: from the build's latest plan, the user's
/// choices kept, the fields the new mapping writes added and those it no longer writes removed (decided by the user,
/// 2026-12-02).
class TestIndexPlanRedraft {

    private static final String USER = "EventSource/User/Id";
    private static final String HOST = "EventSource/Device/HostName";
    private static final String PORT = "EventDetail/Network/*/Destination/Port";
    private static final String FILE = "EventDetail/Authenticate/Outcome/Reason";
    private static final String SESSION = "EventDetail/Authenticate/Session";

    // The user's plan: their own name and type for the user, their namespace, a transform, the host left out of
    // the tool's draft, the port read, events of the test kind dropped.
    private static final FieldPlan LATEST = new FieldPlan("elasticsearch", "acme-v1", "@timestamp", List.of(
            PlannedField.of("StreamId", "id", "@StreamId"),
            PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
            PlannedField.of("acme.login_name", "text", USER),
            PlannedField.of("destination.port", "long", PORT),
            PlannedField.builder().name("event.outcome").type("keyword").source(FILE).transform("outcome").build()),
            List.of("EventDetail/TypeId = 'test'"), null, List.of(), List.of(), true, "ecs", List.of("acme"),
            XsltStyle.DEFAULT, Map.of("-", "leave_out"));

    @Test
    void theLatestPlansChoicesStandAndOnlyWhatTheMappingWritesNowChanges() {
        // The new mapping writes the session, no longer the port.
        final FieldPlan fresh = fresh(PlannedField.of("user.name", "keyword", USER),
                PlannedField.of("host.name", "keyword", HOST),
                PlannedField.of("acme.session", "keyword", SESSION));
        final Set<String> proposedBefore = Set.of("@StreamId", "EventTime/TimeCreated", USER, HOST, PORT, FILE);

        final IndexPlanRedraft.Redrafted redrafted = IndexPlanRedraft.redraft(LATEST, fresh, proposedBefore,
                readNow(USER, HOST, FILE, SESSION, "EventTime/TimeCreated"), List.of());

        final FieldPlan plan = redrafted.plan();
        assertThat(plan.fields()).extracting(PlannedField::name)
                .containsExactly("StreamId", "@timestamp", "acme.login_name", "event.outcome", "acme.session");
        assertThat(plan.fields().get(2).type()).isEqualTo("text");
        assertThat(plan.fields().get(3).transform()).isEqualTo("outcome");
        assertThat(plan.customNamespaces()).containsExactly("acme");
        assertThat(plan.dropWhen()).containsExactly("EventDetail/TypeId = 'test'");
        assertThat(plan.standIns()).containsEntry("-", "leave_out");
        assertThat(redrafted.added()).containsExactly("acme.session <- " + SESSION);
        assertThat(redrafted.removed()).containsExactly("destination.port <- " + PORT);
        // The host the user left out before stays out.
        assertThat(redrafted.leftOut()).containsExactly("host.name <- " + HOST);
        assertThat(redrafted.said()).containsEntry("added", redrafted.added())
                .containsEntry("removed", redrafted.removed())
                .containsKey("still_left_out");
    }

    @Test
    void withoutTheEarlierProposalEveryFieldTheLatestPlanLacksIsAdded() {
        // A plan kept before its proposal was: the host can't be told from a new field, so it is added, and said.
        final FieldPlan fresh = fresh(PlannedField.of("host.name", "keyword", HOST));

        final IndexPlanRedraft.Redrafted redrafted = IndexPlanRedraft.redraft(LATEST, fresh, null,
                readNow(USER, HOST, FILE, PORT, "EventTime/TimeCreated"), List.of());

        assertThat(redrafted.added()).containsExactly("host.name <- " + HOST);
        assertThat(redrafted.removed()).isEmpty();
        assertThat(redrafted.said()).doesNotContainKey("still_left_out");
    }

    @Test
    void aNewFieldWhoseNameTheLatestPlanHasIsNotAddedButSaid() {
        final FieldPlan fresh = fresh(PlannedField.of("acme.login_name", "keyword", SESSION));

        final IndexPlanRedraft.Redrafted redrafted = IndexPlanRedraft.redraft(LATEST, fresh, Set.of(),
                readNow(USER, FILE, PORT, SESSION, "EventTime/TimeCreated"), List.of());

        assertThat(redrafted.added()).isEmpty();
        assertThat(redrafted.nameTaken()).containsExactly("acme.login_name <- " + SESSION);
        assertThat(redrafted.plan().fields()).extracting(PlannedField::source).doesNotContain(SESSION);
    }

    @Test
    void fieldsWithNoSourceOfTheirOwnAreKeptWhateverTheEventsHold() {
        // Nothing read now: only the ids and constants stay (the fresh draft's time field, which this latest plan
        // lacks, added).
        final FieldPlan latest = LATEST.withFields(List.of(PlannedField.of("StreamId", "id", "@StreamId"),
                PlannedField.builder().name("labels.site").type(PlannedField.CONSTANT).constant("north").build(),
                PlannedField.of("acme.login_name", "keyword", USER)));

        final IndexPlanRedraft.Redrafted redrafted = IndexPlanRedraft.redraft(latest, fresh(), Set.of(),
                source -> false, List.of());

        assertThat(redrafted.plan().fields()).extracting(PlannedField::name)
                .containsExactly("StreamId", "labels.site", "@timestamp");
        assertThat(redrafted.removed()).containsExactly("acme.login_name <- " + USER);
    }

    @Test
    void aNamespaceGivenWithTheCallReplacesTheLatestPlansAndItsFieldsAreRenamedUnderIt() {
        // Eval case 142: the user's new custom namespace given as the plan is drafted again.
        final FieldPlan fresh = fresh(PlannedField.of("vendor.login_name", "keyword", USER))
                .withConvention("ecs", List.of("vendor"));

        final IndexPlanRedraft.Redrafted redrafted = IndexPlanRedraft.redraft(LATEST, fresh, Set.of(USER),
                readNow(USER, FILE, PORT, "EventTime/TimeCreated"), List.of("vendor"));

        assertThat(redrafted.plan().fields()).extracting(PlannedField::name).contains("vendor.login_name")
                .doesNotContain("acme.login_name");
        // Its type, the user's, kept.
        assertThat(redrafted.plan().fields()).filteredOn(field -> "vendor.login_name".equals(field.name()))
                .singleElement().extracting(PlannedField::type).isEqualTo("text");
        assertThat(redrafted.plan().customNamespaces()).containsExactly("vendor");
        assertThat(redrafted.renamed()).containsExactly("acme.login_name -> vendor.login_name");
        assertThat(redrafted.said()).containsKey("renamed");
        // The same namespace given again: nothing renamed.
        assertThat(IndexPlanRedraft.redraft(LATEST, fresh, Set.of(USER), readNow(USER, FILE, PORT,
                "EventTime/TimeCreated"), List.of("acme")).renamed()).isEmpty();
    }

    @Test
    void theSourcesADraftProposedAreItsFieldsSourcesOnce() {
        assertThat(IndexPlanRedraft.sources(LATEST))
                .containsExactly("@StreamId", "EventTime/TimeCreated", USER, PORT, FILE);
    }

    // The tool's fresh draft: StreamId, the time, and these.
    private static FieldPlan fresh(final PlannedField... fields) {
        final List<PlannedField> all = new ArrayList<>(List.of(PlannedField.of("StreamId", "id",
                "@StreamId"), PlannedField.of("@timestamp", "date", "EventTime/TimeCreated")));
        all.addAll(List.of(fields));
        return FieldPlan.of("elasticsearch", "acme-v1", "@timestamp", all).withConvention("ecs", List.of());
    }

    private static Predicate<String> readNow(final String... sources) {
        return Set.of(sources)::contains;
    }
}
