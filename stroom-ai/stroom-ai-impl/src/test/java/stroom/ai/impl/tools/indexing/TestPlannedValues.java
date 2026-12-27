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

import stroom.ai.impl.tools.JsonValues;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The values an index plan's XSLT writes, read from the Events themselves.
class TestPlannedValues {

    private static final String NS = "event-logging:3";

    private static String event(final String user, final String action, final String outcome) {
        return "<Events xmlns=\"" + NS + "\"><Event><EventSource><User><Id>" + user + "</Id></User></EventSource>"
               + "<EventDetail><TypeId>" + action + "</TypeId><Authenticate><Action>" + action + "</Action>"
               + (outcome == null
                ? ""
                : "<Outcome><Success>" + outcome + "</Success></Outcome>")
               + "</Authenticate></EventDetail></Event></Events>";
    }

    // An Event with an id and a time, as the indexing XSLT reads them, and an action given as its EventDetail's.
    private static String timed(final int eventId, final String action) {
        return "<Event StreamId=\"7\" EventId=\"" + eventId + "\"><EventTime><TimeCreated>2026-10-01T09:0" + eventId
               + ":00.000Z</TimeCreated></EventTime><EventDetail>" + action + "</EventDetail></Event>";
    }

    private static FieldPlan plan(final PlannedField... fields) {
        return FieldPlan.of("elasticsearch", "acme", "@timestamp", Arrays.asList(fields));
    }

    @Test
    void eachEventsValuesAreReadByTheFieldsSourcePath() {
        final PlannedValues values = PlannedValues.of(plan(PlannedField.of("user.name", "keyword",
                "EventSource/User/Id")), List.of(event("alice", "Logon", null), event("bob", "Logon", null)));

        final PlannedValues.Written written = values.written("user.name");

        assertThat(written.known()).isTrue();
        assertThat(written.source()).isEqualTo("EventSource/User/Id");
        assertThat(written.perEvent()).containsExactly(List.of("alice"), List.of("bob"));
        assertThat(values.eventsPerRecord()).containsExactly(1, 1);
    }

    @Test
    void eachIndexedEventsLeafValuesAreGivenByPathAsPlanSourcesNameThem() {
        final String record = "<Events xmlns=\"" + NS + "\"><Event><EventSource><User><Id>alice</Id></User>"
                              + "</EventSource><EventDetail><TypeId>Logon</TypeId><Authenticate><Action>Logon</Action>"
                              + "<Data Name=\"Roles\"><Data Name=\"Role\" Value=\"admin\"/>"
                              + "<Data Name=\"Role\" Value=\"user\"/></Data>"
                              + "<Data Name=\"SessionId\" Value=\"s1\"/></Authenticate></EventDetail></Event>"
                              + "</Events>";
        final FieldPlan plan = new FieldPlan("elasticsearch", "acme", "@timestamp", List.of(PlannedField.of(
                "user.name", "keyword", "EventSource/User/Id")), List.of("EventDetail/TypeId = 'Heartbeat'"),
                null, List.of(), List.of(), true, null, List.of(), null, Map.of());

        final PlannedValues values = PlannedValues.of(plan, List.of(record, event("sys", "Heartbeat", null)));

        // The dropped event has none; a Data element by its Name, nested Data below it, its values in order.
        assertThat(values.leaves()).singleElement().satisfies(leaves -> assertThat(leaves).containsExactly(
                Map.entry("EventSource/User/Id", List.of("alice")),
                Map.entry("EventDetail/TypeId", List.of("Logon")),
                Map.entry("EventDetail/Authenticate/Action", List.of("Logon")),
                Map.entry("EventDetail/Authenticate/Data[@Name='Roles']/Data[@Name='Role']/@Value",
                        List.of("admin", "user")),
                Map.entry("EventDetail/Authenticate/Data[@Name='SessionId']/@Value", List.of("s1"))));
    }

    @Test
    void dropWhenEventsAreNotIndexed() {
        final FieldPlan plan = new FieldPlan("elasticsearch", "acme", "@timestamp", List.of(PlannedField.of(
                "user.name", "keyword", "EventSource/User/Id")), List.of("EventDetail/TypeId = 'Heartbeat'"),
                null, List.of(), List.of(), true, null, List.of(), null, Map.of());

        final PlannedValues values = PlannedValues.of(plan, List.of(event("alice", "Logon", null),
                event("sys", "Heartbeat", null)));

        assertThat(values.indexed()).isEqualTo(1);
        assertThat(values.dropped()).isEqualTo(1);
        assertThat(values.written("user.name").perEvent()).containsExactly(List.of("alice"));
        // Each TypeId's events read and dropped.
        assertThat(values.dropsByType()).containsExactly(new PlannedValues.TypeDrops("Logon", 1, 0),
                new PlannedValues.TypeDrops("Heartbeat", 1, 1));
        assertThat(PlannedValues.of(FieldPlan.of("elasticsearch", "acme", "@timestamp", plan.fields()),
                List.of(event("alice", "Logon", null))).dropsByType()).isEmpty();
    }

    @Test
    void theOutcomeTransformAndStandInsAreAppliedAsTheXsltDoes() {
        final FieldPlan plan = plan(PlannedField.builder()
                .name("event.outcome")
                .type("keyword")
                .source("EventDetail/Authenticate/Outcome/Success")
                .expression(PlannedField.OUTCOME)
                .build(),
                PlannedField.of("user.name", "keyword", "EventSource/User/Id"))
                .withStandIns(Map.of("-", Discovery.LEAVE_OUT));

        final PlannedValues values = PlannedValues.of(plan, List.of(event("-", "Logon", "false"),
                event("bob", "Logon", "true"), event("carol", "Logon", null)));

        assertThat(values.written("event.outcome").perEvent())
                .containsExactly(List.of("failure"), List.of("success"), List.of());
        // The stand-in for none is left out, as the XSLT's predicate leaves it out.
        assertThat(values.written("user.name").perEvent()).containsExactly(List.of(), List.of("bob"),
                List.of("carol"));
    }

    @Test
    void aStandInChosenForSomeFieldsIsLeftOutOfThoseOnly() {
        // Left out of every field, a stand-in the user kept for event.code was expected missing from its documents.
        final FieldPlan plan = plan(PlannedField.of("event.code", "keyword", "EventDetail/TypeId"),
                PlannedField.of("user.name", "keyword", "EventSource/User/Id"))
                .withStandIns(Map.of("Unknown", Discovery.LEAVE_OUT), Map.of("Unknown", List.of("user.name")));

        final PlannedValues values = PlannedValues.of(plan, List.of(event("Unknown", "Unknown", null)));

        assertThat(values.written("event.code").perEvent()).containsExactly(List.of("Unknown"));
        assertThat(values.written("user.name").perEvent()).containsExactly(List.of());
    }

    @Test
    void aFallbacksValueGoesThroughTheValueExpressionAsTheXsltWritesIt() {
        // A source read else from another path (an action's Outcome, else a Network action's, two levels deeper):
        // the value expression is applied to whichever path gives the event its value.
        final String events = "<Events xmlns=\"" + NS + "\">"
                              + timed(1, "<Network><Deny><Outcome><Success>false</Success></Outcome></Deny></Network>")
                              + timed(2, "<Authenticate><Action>Logon</Action><Outcome><Success>false</Success>"
                                         + "</Outcome></Authenticate>")
                              + timed(3, "<Network><Permit><Outcome><Permitted>true</Permitted></Outcome></Permit>"
                                         + "</Network>")
                              + timed(4, "<Network><Deny><Outcome><Success>true</Success></Outcome></Deny></Network>")
                              + "</Events>";
        final FieldPlan plan = FieldPlan.of("elasticsearch", "ecs-acme-v1", "@timestamp", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"), PlannedField.of("EventId", "id", "@EventId"),
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                PlannedField.builder()
                        .name("event.outcome")
                        .type("keyword")
                        .source(FieldPlans.orElse("EventDetail/*/Outcome/Success",
                                "EventDetail/Network/*/Outcome/Success"))
                        .expression(PlannedField.OUTCOME)
                        .build()));

        final List<List<String>> planned = PlannedValues.of(plan, List.of(events)).written("event.outcome")
                .perEvent();
        final List<List<String>> indexed = new ArrayList<>();
        for (final Map<String, Object> document : TemplateCheck.jsonXmlDocuments(IndexingFixtures.transform(
                plan.xslt(), events))) {
            final Object outcome = JsonValues.mapOrEmpty(document.get("event")).get("outcome");
            indexed.add(outcome == null
                    ? List.of()
                    : List.of(((TemplateCheck.DocValue) outcome).text()));
        }

        assertThat(planned).containsExactly(List.of("failure"), List.of("failure"), List.of(), List.of("success"));
        assertThat(indexed).isEqualTo(planned);
    }

    @Test
    void aFieldTheEventsDoNotGiveSaysWhy() {
        final PlannedValues values = PlannedValues.of(plan(PlannedField.of("StreamId", "id", "@StreamId"),
                PlannedField.of("message", "text", "EventDetail/Description"),
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated")), List.of(event("a", "Logon", null)));

        assertThat(values.written("StreamId").unknown()).contains("is written by Stroom");
        assertThat(values.written("message").unknown()).contains("is analysed text");
        assertThat(values.written("@timestamp").unknown()).contains("is a date the index converts");
        assertThat(values.written("host.name").unknown()).contains("isn't a field of the plan");
        // Whether an event has a value at all is read for a date too.
        assertThat(values.present("@timestamp").known()).isTrue();
        assertThat(values.present("@timestamp").perEvent()).containsExactly(List.of());
    }

    @Test
    void severalValuesAreEachAValueAndOneValueFieldJoinsThem() {
        final String twoUsers = "<Events xmlns=\"" + NS + "\"><Event><EventSource><User><Id>a</Id></User>"
                                + "<User><Id>b</Id></User></EventSource></Event></Events>";
        final PlannedValues values = PlannedValues.of(plan(
                PlannedField.builder()
                        .name("related.user")
                        .type("keyword")
                        .source("EventSource/User/Id")
                        .multiple(true)
                        .build(),
                PlannedField.of("user.name", "keyword", "EventSource/User/Id")), List.of(twoUsers));

        assertThat(values.written("related.user").perEvent()).containsExactly(List.of("a", "b"));
        assertThat(values.written("user.name").perEvent()).containsExactly(List.of("a b"));
    }

    @Test
    void eventsInAnotherNamespaceAreReadInTheirOwn() {
        final String forked = "<Events xmlns=\"acme-events:1\"><Event><EventSource><User><Id>alice</Id></User>"
                              + "</EventSource></Event></Events>";
        final PlannedValues values = PlannedValues.of(plan(PlannedField.of("user.name", "keyword",
                "EventSource/User/Id")), List.of(forked, "not xml"));

        assertThat(values.written("user.name").perEvent()).containsExactly(List.of("alice"));
        assertThat(values.eventsPerRecord()).containsExactly(1, 0);
    }
}
