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

package stroom.ai.impl.tools.indexing;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/// What a plan's sources say about the Events: Data read under any action, recipients never the actor, and types
/// from the values read.
class TestPlanSources {

    private static final String ORG = "Data[@Name='OrganizationId']/@Value";

    @Test
    void aDataEntryReadUnderSeveralActionsIsReadUnderAny() {
        // Seen in chat 211: organization.id a union of five actions' Data.
        assertThat(PlanSources.anyActionData("EventDetail/Authorise/" + ORG + " | EventDetail/Send/" + ORG
                                             + " | EventDetail/View/" + ORG))
                .isEqualTo("EventDetail/*/" + ORG);
        // One branch, other Data, or an action's own elements: as they are.
        assertThat(PlanSources.anyActionData("EventDetail/Send/" + ORG)).isEqualTo("EventDetail/Send/" + ORG);
        final String twoNames = "EventDetail/Send/" + ORG + " | EventDetail/View/Data[@Name='Other']/@Value";
        assertThat(PlanSources.anyActionData(twoNames)).isEqualTo(twoNames);
        final String users = "EventDetail/Authorise/User/Id | EventDetail/Create/User/Id";
        assertThat(PlanSources.anyActionData(users)).isEqualTo(users);
        final String withSource = "EventSource/" + ORG + " | EventDetail/Send/" + ORG;
        assertThat(PlanSources.anyActionData(withSource)).isEqualTo(withSource);
        assertThat(PlanSources.anyActionData((String) null)).isNull();

        final PlanSources.Collapsed collapsed = PlanSources.anyActionData(List.of(
                PlannedField.of("organization.id", "keyword", "EventDetail/Create/" + ORG + " | EventDetail/Move/"
                                                              + ORG),
                PlannedField.of("user.name", "keyword", "EventSource/User/Id")));
        assertThat(collapsed.fields().getFirst().source()).isEqualTo("EventDetail/*/" + ORG);
        assertThat(collapsed.fields().get(1).source()).isEqualTo("EventSource/User/Id");
        assertThat(collapsed.notes()).singleElement().asString().startsWith("'organization.id' reads EventDetail/*/");
    }

    @Test
    void aSendsRecipientsNeverFeedTheUserWhoActed() {
        // Decided by the user (2026-12-05); seen in chat 211: user.name and user.domain fed from the Destination.
        final FieldPlan plan = ecs(PlannedField.of("user.name", "keyword", "EventSource/User/Id | "
                                                                           + "EventDetail/Send/Destination/User/Id"),
                PlannedField.of("user.domain", "keyword", "EventDetail/Send/Source/User/Domain"),
                PlannedField.of("user.target.name", "keyword", "EventDetail/Send/Destination/User/Id"));
        assertThat(PlanSources.recipientsAsActor(plan)).containsExactly(
                "user.name (from EventDetail/Send/Destination/User/Id)");
        // An object of recipients named under user.*: its items read below the object's source.
        final PlannedField recipients = PlannedField.builder().name("user.recipient").type(PlannedField.OBJECT)
                .source("EventDetail/Send/Destination/User").multiple(true)
                .items(List.of(PlannedField.of("id", "keyword", "Id"))).build();
        assertThat(PlanSources.recipientsAsActor(ecs(recipients))).singleElement().asString()
                .startsWith("user.recipient.id (from EventDetail/Send/Destination/User/Id");
        // Not ECS: none.
        assertThat(PlanSources.recipientsAsActor(FieldPlan.of("elasticsearch", "x", "@timestamp",
                plan.fields()))).isEmpty();

        assertThat(PlanSources.recipientsRefusal(List.of("user.name (from x)"), true))
                .contains("user.target.*", "email.to.address");
        assertThat(PlanSources.recipientsRefusal(List.of("user.name (from x)"), false))
                .contains("user.target.*").doesNotContain("email.to.address");
    }

    @Test
    void freeTextAndMeasuresAreTypedByWhatTheEventsHold() {
        final String body = "EventDetail/Send/Payload/Chat/Content";
        final String note = "EventDetail/Send/Payload/Note";
        final String size = "EventDetail/Send/Data[@Name='Attachment']/Data[@Name='Size']/@Value";
        final String code = "EventDetail/Send/Data[@Name='RecordType']/@Value";
        final Map<String, List<String>> values = Map.of(
                note, List.of("x".repeat(PlanSources.FREE_TEXT_FROM + 1)),
                size, IntStream.range(0, 6).mapToObj(i -> String.valueOf(1000 + i)).toList(),
                code, List.of("25", "6", "25", "2"));
        final PlannedField attachment = PlannedField.builder().name("ns.attachment").type(PlannedField.OBJECT)
                .source("EventDetail/Send/Data[@Name='Attachment']").multiple(true)
                .items(List.of(PlannedField.of("size", "keyword", "Data[@Name='Size']/@Value"))).build();

        final List<PlannedField> typed = PlanSources.typedByValues(List.of(
                PlannedField.of("ns.body", "keyword", body), PlannedField.of("ns.note", "keyword", note),
                PlannedField.of("ns.code", "keyword", code), attachment,
                PlannedField.of("message", "keyword", body)), values, name -> !"message".equals(name));

        assertThat(typed).extracting(PlannedField::type)
                .containsExactly("text", "text", "keyword", PlannedField.OBJECT, "keyword");
        assertThat(typed.get(3).items().getFirst().type()).isEqualTo("long");
    }

    private static FieldPlan ecs(final PlannedField... fields) {
        return FieldPlan.of("elasticsearch", "x", "@timestamp", List.of(fields)).withConvention("ecs", List.of());
    }
}
