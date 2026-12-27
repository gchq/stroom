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

import stroom.ai.impl.tools.instructions.AgentKnowledge;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/// The values the Events hold that an index plan leaves out, over a mixed sample: a failed logon with a client and a
/// reason, a successful logon, a network deny with a description and a delete with a description.
class TestUnreadValues {

    private static final String HEAD = "<Events xmlns=\"event-logging:3\"><Event><EventTime><TimeCreated>"
                                       + "2026-12-01T08:00:00.000Z</TimeCreated></EventTime>";
    private static final String TAIL = "</Event></Events>";
    private static final String DEVICE = "<System><Name>Mixed</Name></System><Device><HostName>gw1</HostName></Device>";
    private static final List<String> MIXED = List.of(
            HEAD + "<EventSource>" + DEVICE + "<Client><IPAddress>10.0.0.5</IPAddress></Client></EventSource>"
            + "<EventDetail><TypeId>Logon-Failed</TypeId><Authenticate><Action>Logon</Action>"
            + "<User><Id>bob</Id></User><Data Name=\"SessionId\" Value=\"s1\"/><Outcome><Success>false</Success>"
            + "<Reason>Incorrect Password</Reason></Outcome></Authenticate></EventDetail>" + TAIL,
            HEAD + "<EventSource>" + DEVICE + "<Client><IPAddress>10.0.0.6</IPAddress></Client>"
            + "<User><Id>alice</Id></User></EventSource><EventDetail><TypeId>Logon</TypeId><Authenticate>"
            + "<Action>Logon</Action><User><Id>alice</Id></User></Authenticate></EventDetail>" + TAIL,
            HEAD + "<EventSource>" + DEVICE + "</EventSource><EventDetail><TypeId>Deny-TCP</TypeId><Network><Deny>"
            + "<Source><Device><IPAddress>192.168.1.10</IPAddress></Device><Port>5555</Port>"
            + "<TransportProtocol>TCP</TransportProtocol></Source>"
            + "<Destination><Device><IPAddress>8.8.8.8</IPAddress></Device><Port>53</Port></Destination>"
            + "<Outcome><Success>false</Success><Description>blocked by policy</Description></Outcome>"
            + "</Deny></Network></EventDetail>" + TAIL,
            HEAD + "<EventSource>" + DEVICE + "<User><Id>carol</Id></User></EventSource>"
            + "<EventDetail><TypeId>Delete-File</TypeId><Delete><File><Path>/tmp/x</Path></File>"
            + "<Data Name=\"SessionId\" Value=\"s4\"/>"
            + "<Outcome><Success>false</Success><Description>access denied</Description></Outcome>"
            + "</Delete></EventDetail>" + TAIL);
    private static final String OUTCOME = FieldPlans.orElse("EventDetail/*/Outcome/Success",
            "EventDetail/Network/*/Outcome/Success");

    @Test
    void anEcsPlanLeavesOutTheValuesItsFirstPopulatedEntriesShadow() {
        final FieldPlan plan = FieldPlan.of("elasticsearch", "mixed-ecs-v1", "@timestamp", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"),
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                PlannedField.of("host.name", "keyword", "EventSource/Device/HostName"),
                PlannedField.of("source.ip", "ip", "EventSource/Client/IPAddress"),
                PlannedField.of("user.name", "keyword", "EventSource/User/Id"),
                PlannedField.of("event.action", "keyword", FieldPlans.orElse("EventDetail/*/Action",
                        "EventDetail/TypeId")),
                PlannedField.builder().name("event.outcome").type("keyword").source(OUTCOME)
                        .expression(PlannedField.OUTCOME).build(),
                PlannedField.of("event.reason", "keyword", "EventDetail/Network/*/Outcome/Description"),
                PlannedField.of("destination.ip", "ip", "EventDetail/Network/*/Destination/Device/IPAddress"),
                PlannedField.of("mixed.authenticate.user.id", "keyword", "EventDetail/Authenticate/User/Id")))
                .withConvention("ecs", List.of());

        final UnreadValues.Result result = check(plan);

        assertThat(result.events()).isEqualTo(4);
        // The failed logon's reason and the delete's description are in no field, nor the deny's source address
        // (source.ip takes the client's). The logon's user (an action's user, not the event's) is not one.
        assertThat(result.lost()).containsExactlyInAnyOrder(
                new UnreadValues.Lost("event.reason", "EventDetail/Authenticate/Outcome/Reason", 1),
                new UnreadValues.Lost("event.reason", "EventDetail/Delete/Outcome/Description", 1),
                new UnreadValues.Lost("source.ip", "EventDetail/Network/*/Source/Device/IPAddress", 1));
        assertThat(result.lostSaid()).contains("event.reason is empty in 1 of 4 events read that have a value at "
                                               + "EventDetail/Authenticate/Outcome/Reason. No field holds it.");
        // Every path no field reads, counted by events, most first.
        assertThat(result.unread().entrySet().iterator().next()).isEqualTo(Map.entry("EventSource/System/Name", 4));
        assertThat(result.unread()).containsEntry("EventDetail/Authenticate/Data[@Name='SessionId']/@Value", 1)
                .containsEntry("EventDetail/Network/*/Source/Port", 1)
                .doesNotContainKey("EventDetail/Authenticate/User/Id")
                .doesNotContainKey("EventDetail/TypeId");
        assertThat(result.unreadSaid()).first().isEqualTo("EventSource/System/Name: 4 of 4 events read");
    }

    @Test
    void anEcsPlanWhoseFieldsReadEveryPathLeavesNothingOut() {
        final FieldPlan plan = FieldPlan.of("elasticsearch", "mixed-ecs-v2", "@timestamp", List.of(
                PlannedField.of("source.ip", "ip", FieldPlans.orElse("EventSource/Client/IPAddress",
                        "EventDetail/Network/*/Source/Device/IPAddress")),
                PlannedField.of("event.reason", "keyword", "EventDetail/Network/*/Outcome/Description | "
                                                           + "EventDetail/*/Outcome/Description | "
                                                           + "EventDetail/*/Outcome/Reason")))
                .withConvention("ecs", List.of());

        assertThat(check(plan).lost()).isEmpty();
    }

    @Test
    void aStroomFlatPlanWithoutANetworkOutcomeLeavesTheDenysOutcomeOut() {
        final List<PlannedField> fields = new ArrayList<>(flatFields());

        final UnreadValues.Result before = check(FieldPlan.of("elasticsearch", "mixed-flat-v1", "EventTime", fields)
                .withConvention("stroom-flat", List.of()));

        // Each action's own fields can't hold the deny's outcome, and no field does.
        assertThat(before.lost()).containsExactlyInAnyOrder(
                new UnreadValues.Lost("OutcomeSuccess", "EventDetail/Network/*/Outcome/Success", 1),
                new UnreadValues.Lost("DeleteOutcomeSuccess", "EventDetail/Network/*/Outcome/Success", 1),
                new UnreadValues.Lost("OutcomeDescription", "EventDetail/Network/*/Outcome/Description", 1));
        // The client's and the network source's addresses are different fields by design: not compared, as
        // stroom-flat gives them different names.
        assertThat(before.lost()).noneMatch(lost -> lost.field().equals("SourceIPAddress"));

        fields.add(PlannedField.of("NetworkOutcomeSuccess", "boolean", "EventDetail/Network/*/Outcome/Success"));
        fields.add(PlannedField.of("NetworkOutcomeDescription", "keyword",
                "EventDetail/Network/*/Outcome/Description"));
        final UnreadValues.Result after = check(FieldPlan.of("elasticsearch", "mixed-flat-v2", "EventTime", fields)
                .withConvention("stroom-flat", List.of()));

        assertThat(after.lost()).isEmpty();
        // A path that could feed several fields is said once, naming each.
        assertThat(before.lostSaid()).contains("OutcomeSuccess is empty in 1 and DeleteOutcomeSuccess in 1 of 4 "
                                               + "events read that have a value at "
                                               + "EventDetail/Network/*/Outcome/Success. No field holds it.");
        assertThat(before.lostSaid()).hasSize(2);
    }

    @Test
    void thePathsOfFieldsTheUserTookOutOfThePlanAreLeftOut() {
        final FieldPlan plan = FieldPlan.of("elasticsearch", "mixed-flat-v1", "EventTime", flatFields())
                .withConvention("stroom-flat", List.of());

        final UnreadValues.Result result = UnreadValues.check(plan, List.of(PlannedValues.of(plan, MIXED)),
                profiles(), Set.of("EventDetail/Network/*/Outcome/Success", "EventSource/System/Name"));

        assertThat(result.lost()).containsExactly(
                new UnreadValues.Lost("OutcomeDescription", "EventDetail/Network/*/Outcome/Description", 1));
        assertThat(result.unread()).doesNotContainKey("EventSource/System/Name")
                .doesNotContainKey("EventDetail/Network/*/Outcome/Success")
                .containsKey("EventDetail/Network/*/Outcome/Description");
    }

    @Test
    void thePathsNoFieldReadsCanBeCutToTheMostFilled() {
        final UnreadValues.Result result = check(FieldPlan.of("elasticsearch", "mixed-flat-v1", "EventTime",
                flatFields()).withConvention("stroom-flat", List.of()));
        final int all = result.unread().size();

        final List<String> cut = result.unreadSaid(2);

        assertThat(all).isGreaterThan(3);
        assertThat(cut).hasSize(3);
        assertThat(cut.subList(0, 2)).isEqualTo(result.unreadSaid().subList(0, 2));
        assertThat(cut.getLast()).isEqualTo("(" + (all - 2) + " more)");
        assertThat(result.unreadSaid(all)).isEqualTo(result.unreadSaid());
    }

    @Test
    void aPlanNamedAfterAnExampleIsCheckedByItsSourcesInEveryConvention() {
        // No convention of its own: the example's SourceIp reads the client's address, which ECS names source.ip
        // with the network source's, found by its source path though renamed.
        final FieldPlan plan = FieldPlan.of("elasticsearch", "mixed-pascal-v1", "EventTime", List.of(
                PlannedField.of("EventTime", "date", "EventTime/TimeCreated"),
                PlannedField.of("SourceIp", "ip", "EventSource/Client/IPAddress"),
                PlannedField.of("User.Id", "keyword", "EventSource/User/Id"),
                PlannedField.of("Outcome.Success", "boolean", "EventDetail/Network/*/Outcome/Success"),
                PlannedField.of("Authenticate.Outcome.Success", "boolean",
                        "EventDetail/Authenticate/Outcome/Success"),
                PlannedField.of("Delete.Outcome.Success", "boolean", "EventDetail/Delete/Outcome/Success")));

        final UnreadValues.Result result = check(plan);

        // The logons' and the delete's successes are in fields of their own (another name, but held).
        assertThat(result.lost()).containsExactly(
                new UnreadValues.Lost("SourceIp", "EventDetail/Network/*/Source/Device/IPAddress", 1));
    }

    @Test
    void pairsTheEventSchemaGivesDifferentMeaningsAreNeverFlagged() {
        // A convention naming each pair the same: only the pair of the same meaning (Description and Reason) is
        // flagged.
        final Map<String, Object> profile = Map.of("field_map", Map.ofEntries(
                entry("EventSource/User/Id", "who"), entry("EventDetail/Authenticate/User/Id", "who"),
                entry("EventSource/RunAs/Id", "who"),
                entry("EventSource/Device/IPAddress", "device"),
                entry("EventDetail/Network/*/Destination/Device/IPAddress", "device"),
                entry("EventDetail/Network/*/Source/Port", "port"),
                entry("EventDetail/Network/*/Destination/Port", "port"),
                entry("EventDetail/Update/Before/User/Id", "changed"),
                entry("EventDetail/Update/After/User/Id", "changed"),
                entry("EventSource/Client/HostName", "host"), entry("EventSource/Server/HostName", "host"),
                entry("EventDetail/*/Outcome/Success", "result"), entry("EventDetail/*/Outcome/Permitted", "result"),
                entry("EventDetail/*/Outcome/Description", "why"), entry("EventDetail/*/Outcome/Reason", "why")));
        final Map<String, Map<String, Object>> pairs = Map.of("pairs", profile);
        final FieldPlan plan = FieldPlan.of("elasticsearch", "pairs-v1", "EventTime", List.of(
                PlannedField.of("who", "keyword", "EventSource/User/Id"),
                PlannedField.of("device", "ip", "EventSource/Device/IPAddress"),
                PlannedField.of("port", "long", "EventDetail/Network/*/Source/Port"),
                PlannedField.of("changed", "keyword", "EventDetail/Update/Before/User/Id"),
                PlannedField.of("host", "keyword", "EventSource/Client/HostName"),
                PlannedField.of("result", "boolean", "EventDetail/*/Outcome/Success"),
                PlannedField.of("why", "keyword", "EventDetail/*/Outcome/Description")))
                .withConvention("pairs", List.of());
        final String event = HEAD + "<EventSource><Device><IPAddress>10.1.1.1</IPAddress></Device>"
                             + "<Server><HostName>srv</HostName></Server><RunAs><Id>root</Id></RunAs></EventSource>"
                             + "<EventDetail><Update><After><User><Id>new</Id></User></After>"
                             + "<Outcome><Permitted>false</Permitted><Reason>Other</Reason></Outcome></Update>"
                             + "</EventDetail>" + TAIL;
        final String network = HEAD + "<EventSource><System><Name>FW</Name></System></EventSource>"
                               + "<EventDetail><Network><Deny><Destination><Device><IPAddress>8.8.8.8</IPAddress>"
                               + "</Device><Port>53</Port></Destination></Deny></Network></EventDetail>" + TAIL;
        final String logon = HEAD + "<EventSource><Device><IPAddress>10.1.1.3</IPAddress></Device></EventSource>"
                             + "<EventDetail><Authenticate><User><Id>bob</Id></User></Authenticate></EventDetail>"
                             + TAIL;

        final UnreadValues.Result result = UnreadValues.check(plan, List.of(PlannedValues.of(plan,
                List.of(event, network, logon))), pairs);

        assertThat(result.lost()).containsExactly(new UnreadValues.Lost("why", "EventDetail/Update/Outcome/Reason",
                1));
    }

    @Test
    void eachPairOfDifferentMeaningsIsNeverComparedEitherWay() {
        final List<List<String>> never = List.of(
                List.of("EventSource/User/Id", "EventDetail/Authorise/User/Id"),
                List.of("EventSource/Device/IPAddress", "EventDetail/Network/Permit/Source/Device/IPAddress"),
                List.of("EventDetail/Network/Deny/Source/Port", "EventDetail/Network/Deny/Destination/Port"),
                List.of("EventDetail/Update/Before/User/Id", "EventDetail/Update/After/User/Id"),
                List.of("EventSource/Client/IPAddress", "EventSource/Server/IPAddress"),
                List.of("EventSource/User/Id", "EventSource/RunAs/Id"),
                List.of("EventDetail/View/Outcome/Success", "EventDetail/View/Outcome/Permitted"));
        for (final List<String> pair : never) {
            assertThat(UnreadValues.neverCompared(pair.get(0), pair.get(1))).as(pair.toString()).isTrue();
            assertThat(UnreadValues.neverCompared(pair.get(1), pair.get(0))).as(pair.toString()).isTrue();
        }
        // The same meaning under another element, or a convention's client and network source, are compared.
        assertThat(UnreadValues.neverCompared("EventDetail/*/Outcome/Description",
                "EventDetail/Authenticate/Outcome/Reason")).isFalse();
        assertThat(UnreadValues.neverCompared("EventSource/Client/IPAddress",
                "EventDetail/Network/Deny/Source/Device/IPAddress")).isFalse();
    }

    @Test
    void theOtherPathsOfANameAreTheConventionsAndTheSameNonPartyPathUnderOtherActions() {
        assertThat(UnreadValues.candidates("EventDetail/Authenticate/Outcome/Reason", Map.of()))
                .containsExactly("EventDetail/*/Outcome/Reason", "EventDetail/Network/*/Outcome/Reason");
        // A party's path (a user, a side) is another person's or side's under each action.
        assertThat(UnreadValues.candidates("EventDetail/Authenticate/User/Id", Map.of())).isEmpty();
        assertThat(UnreadValues.candidates("EventDetail/Network/*/Source/Port", Map.of())).isEmpty();
        assertThat(UnreadValues.candidates("EventDetail/Delete/Data[@Name='SessionId']/@Value", Map.of()))
                .isEmpty();
        // A chain's own branches are its own.
        assertThat(UnreadValues.candidates(OUTCOME, Map.of())).isEmpty();
    }

    private static UnreadValues.Result check(final FieldPlan plan) {
        return UnreadValues.check(plan, List.of(PlannedValues.of(plan, MIXED)), profiles());
    }

    private static List<PlannedField> flatFields() {
        return List.of(
                PlannedField.of("StreamId", "id", "@StreamId"),
                PlannedField.of("EventTime", "date", "EventTime/TimeCreated"),
                PlannedField.of("HostName", "keyword", "EventSource/Device/HostName"),
                PlannedField.of("UserId", "keyword", "EventSource/User/Id"),
                PlannedField.of("ClientIPAddress", "ip", "EventSource/Client/IPAddress"),
                PlannedField.of("SourceIPAddress", "ip", "EventDetail/Network/*/Source/Device/IPAddress"),
                PlannedField.of("TypeId", "keyword", "EventDetail/TypeId"),
                PlannedField.of("OutcomeSuccess", "boolean", "EventDetail/Authenticate/Outcome/Success"),
                PlannedField.of("DeleteOutcomeSuccess", "boolean", "EventDetail/Delete/Outcome/Success"),
                PlannedField.of("OutcomeDescription", "keyword", "EventDetail/Delete/Outcome/Description"),
                PlannedField.of("OutcomeReason", "keyword", "EventDetail/Authenticate/Outcome/Reason"));
    }

    private static Map<String, Map<String, Object>> profiles() {
        final AgentKnowledge knowledge = Mockito.mock(AgentKnowledge.class);
        Mockito.when(knowledge.conventionNames()).thenReturn(List.of("ecs", "stroom-flat"));
        Mockito.when(knowledge.convention("ecs")).thenReturn(Optional.of(IndexingFixtures.bundled("ecs.yaml")));
        Mockito.when(knowledge.convention("stroom-flat"))
                .thenReturn(Optional.of(IndexingFixtures.bundled("stroom-flat.yaml")));
        return IndexingHelpers.conventions(knowledge);
    }

    private static Map.Entry<String, Object> entry(final String path, final String name) {
        return Map.entry(path, Map.of("name", name, "type", "keyword"));
    }
}
