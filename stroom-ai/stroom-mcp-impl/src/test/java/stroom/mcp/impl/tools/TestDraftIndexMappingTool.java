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

import stroom.ai.api.ElasticIndexTemplates.ReadException;
import stroom.ai.api.ElasticIndexTemplates.Reason;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.generation.FieldGroup;
import stroom.ai.impl.tools.generation.FieldMapping;
import stroom.ai.impl.tools.indexing.Discovery;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.FieldPlans;
import stroom.ai.impl.tools.indexing.PlannedField;
import stroom.ai.impl.tools.indexing.PlannedValues;
import stroom.ai.impl.tools.indexing.TemplateMappings;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.streams.StreamReader.Fetched;
import stroom.ai.impl.tools.streams.StreamReader.RawHead;
import stroom.ai.impl.tools.streams.StreamReader.Records;
import stroom.ai.impl.tools.streams.StreamSummaries;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.search.elastic.shared.ElasticIndexField;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;

/// draft_index_mapping: the names a plan's fields are given, the indexing plan and what it asks the user, and a draft
/// that replaces an existing index.
class TestDraftIndexMappingTool {

    // The user's example in a VS Code run: a Twitter index's template, nesting some names (User.Id) and not others.
    private static final String EXAMPLE = "PUT _index_template/stroom_twitter\n" + ToolJson.dumps(Map.of(
            "index_patterns", List.of("stroom-twitter*"), "priority", 1L, "template", Map.of("mappings", Map.of(
                    "properties", ordered(
                            "StreamId", Map.of("type", "long"), "EventId", Map.of("type", "long"),
                            "@timestamp", Map.of("type", "date"), "Active", Map.of("type", "boolean"),
                            "IpAddress", Map.of("type", "ip"), "Text", Map.of("type", "text"),
                            "Id", Map.of("type", "long"),
                            "User", Map.of("properties", ordered("Id", Map.of("type", "keyword"),
                                    "Name", Map.of("type", "keyword"), "Location", Map.of("type", "keyword"))))))));
    // The paths the firewall's Events populated, % of events.
    private static final Map<String, Integer> POPULATED = ordered(
            "EventTime/TimeCreated", 100, "EventSource/System/Name", 100, "EventSource/Device/HostName", 100,
            "EventDetail/TypeId", 100, "EventDetail/Description", 100,
            "EventDetail/Network/Permit/Source/Device/IPAddress", 35, "EventDetail/Network/Permit/Source/Port", 35,
            "EventDetail/Network/Deny/Source/Device/IPAddress", 35, "EventDetail/Network/Deny/Source/Port", 35,
            "EventDetail/Network/Deny/Destination/Device/IPAddress", 35, "EventDetail/Network/Permit/Data", 35,
            "EventDetail/Alert/Type", 15, "EventDetail/Alert/Severity", 15,
            "EventDetail/Authenticate/Action", 15, "EventDetail/Authenticate/User/Id", 15,
            "EventDetail/Authenticate/Outcome/Success", 10, "EventDetail/Process/Action", 5,
            "EventDetail/Process/Type", 5, "EventDetail/Process/Command", 5,
            "EventDetail/Update/After/Configuration/Type", 10);
    private static final String TWO_TIMES = "{\"ts\": \"2026-10-11T08:00:00Z\", \"received\": "
                                            + "\"2026-10-11T08:00:05Z\", \"user\": \"a\"}\n{\"ts\": "
                                            + "\"2026-10-11T08:01:00Z\", \"received\": "
                                            + "\"2026-10-11T08:01:05Z\", \"user\": \"b\"}\n";

    // A recipient's element, written once per recipient by the translation's repeated group.
    private static final String RECIPIENT = "EventDetail/Send/Destination/User";
    // A sibling mail source's index template in Stroom's flat style, its emails objects (Email.Recipient.Id), with
    // the cluster's settings and keyword style and no ecs@mappings.
    private static final String FLAT = "PUT _index_template/mail-relay-v1\n" + ToolJson.dumps(ordered(
            "index_patterns", List.of("mail-relay-v1*"), "priority", 150L, "template", ordered(
                    "settings", Map.of("index", ordered("number_of_shards", 1L, "number_of_replicas", 0L)),
                    "mappings", Map.of("properties", ordered(
                            "StreamId", Map.of("type", "long"), "EventId", Map.of("type", "long"),
                            "EventTime", Map.of("type", "date"),
                            "HostName", Map.of("type", "keyword", "ignore_above", 256L),
                            "UserId", Map.of("type", "keyword", "ignore_above", 256L),
                            "SourceIp", Map.of("type", "ip"),
                            "Email", ordered("type", "object", "properties", ordered(
                                    "Sender", ordered("type", "object", "properties", ordered(
                                            "Id", Map.of("type", "keyword", "ignore_above", 256L))),
                                    "Recipient", ordered("type", "object", "properties", ordered(
                                            "Id", Map.of("type", "keyword", "ignore_above", 256L),
                                            "Domain", Map.of("type", "keyword", "ignore_above", 256L))))))))));
    // The paths a mail gateway's Events populated, % of events.
    private static final Map<String, Integer> MAIL = ordered("EventTime/TimeCreated", 100,
            "EventSource/System/Name", 100, "EventSource/Device/HostName", 100, "EventSource/User/Id", 100,
            "EventSource/Client/IPAddress", 100, "EventDetail/TypeId", 100, "EventDetail/Description", 100,
            "EventDetail/Send/Source/User/Id", 100, RECIPIENT + "/Id", 100, RECIPIENT + "/Domain", 100);

    // ECS's event.outcome: an action's own Success, else a Network action's (two levels below EventDetail).
    private static final String OUTCOME_SOURCE = FieldPlans.orElse("EventDetail/*/Outcome/Success",
            "EventDetail/Network/*/Outcome/Success");
    private static final String DENIED = actionEvent("<Network><Deny><Outcome><Success>false</Success></Outcome>"
                                                     + "</Deny></Network>");
    private static final String ALLOWED_DENY = actionEvent("<Network><Deny><Outcome><Success>true</Success>"
                                                           + "</Outcome></Deny></Network>");
    private static final String PERMITTED = actionEvent("<Network><Permit><Outcome><Permitted>true</Permitted>"
                                                        + "</Outcome></Permit></Network>");
    private static final String LOGON_FAILED = actionEvent("<Authenticate><Action>Logon</Action><Outcome><Success>"
                                                           + "false</Success></Outcome></Authenticate>");
    private static final String LOGON = actionEvent("<Authenticate><Action>Logon</Action><Outcome><Success>true"
                                                    + "</Success></Outcome></Authenticate>");

    // A mixed sample: a failed logon with a client and a reason, a successful logon, a network deny with a
    // description and a delete with a description.
    private static final String MIXED_HEAD = "<Events xmlns=\"event-logging:3\"><Event><EventTime><TimeCreated>"
                                             + "2026-12-01T08:00:00.000Z</TimeCreated></EventTime><EventSource>"
                                             + "<System><Name>Mixed</Name></System>"
                                             + "<Device><HostName>gw1</HostName></Device>";
    private static final String MIXED_TAIL = "</Event></Events>";
    private static final List<String> MIXED = List.of(
            MIXED_HEAD + "<Client><IPAddress>10.0.0.5</IPAddress></Client></EventSource>"
            + "<EventDetail><TypeId>Logon-Failed</TypeId><Authenticate><Action>Logon</Action>"
            + "<User><Id>bob</Id></User><Data Name=\"SessionId\" Value=\"s1\"/><Outcome><Success>false</Success>"
            + "<Reason>Incorrect Password</Reason></Outcome></Authenticate></EventDetail>" + MIXED_TAIL,
            MIXED_HEAD + "<Client><IPAddress>10.0.0.6</IPAddress></Client><User><Id>alice</Id></User></EventSource>"
            + "<EventDetail><TypeId>Logon</TypeId><Authenticate><Action>Logon</Action>"
            + "<User><Id>alice</Id></User></Authenticate></EventDetail>" + MIXED_TAIL,
            MIXED_HEAD + "</EventSource><EventDetail><TypeId>Deny-TCP</TypeId><Network><Deny>"
            + "<Source><Device><IPAddress>192.168.1.10</IPAddress></Device><Port>5555</Port>"
            + "<TransportProtocol>TCP</TransportProtocol></Source>"
            + "<Destination><Device><IPAddress>8.8.8.8</IPAddress></Device><Port>53</Port></Destination>"
            + "<Outcome><Success>false</Success><Description>blocked by policy</Description></Outcome>"
            + "</Deny></Network></EventDetail>" + MIXED_TAIL,
            MIXED_HEAD + "<User><Id>carol</Id></User></EventSource>"
            + "<EventDetail><TypeId>Delete-File</TypeId><Delete><File><Path>/tmp/x</Path></File>"
            + "<Data Name=\"SessionId\" Value=\"s4\"/>"
            + "<Outcome><Success>false</Success><Description>access denied</Description></Outcome>"
            + "</Delete></EventDetail>" + MIXED_TAIL);
    // An example template in PascalCase, nesting some names, its Outcome.Success a boolean.
    private static final String PASCAL_EXAMPLE = "PUT _index_template/mixed-pascal\n" + ToolJson.dumps(ordered(
            "index_patterns", List.of("mixed-pascal*"), "priority", 150L, "template", ordered(
                    "mappings", Map.of("properties", ordered(
                            "StreamId", Map.of("type", "long"), "EventId", Map.of("type", "long"),
                            "EventTime", Map.of("type", "date"),
                            "HostName", Map.of("type", "keyword"),
                            "SourceIp", Map.of("type", "ip"),
                            "User", ordered("type", "object", "properties", ordered(
                                    "Id", Map.of("type", "keyword"))),
                            "Outcome", ordered("type", "object", "properties", ordered(
                                    "Success", Map.of("type", "boolean"))))))));

    private final IndexingWorld world = new IndexingWorld();

    @BeforeEach
    void events() {
        world.processing.stream(1, "FW", "Events", null, null);
        world.processing.stream(7, "RAW", "Raw Events", null, null);
        world.processing.stream(9, "FW", "Events", null, null);
        world.populated(POPULATED, Map.of());
    }

    // --------------------------------------------------------------------------------
    // Field names
    // --------------------------------------------------------------------------------

    @Test
    @SuppressWarnings("unchecked")
    void valueExpressionsAndIndexVariablesAreShownOverTheSampleWithThePlan() {
        world.populated(ordered("EventTime/TimeCreated", 100, "EventSource/User/Id", 100, "EventDetail/TypeId", 100),
                Map.of());
        Mockito.when(world.processing.feeds.streamReader.readRecords(anyLong(), anyLong(), anyInt(),
                        Mockito.nullable(String.class), anyInt()))
                .thenReturn(new Records(List.of(typeIdEvent("4624@Microsoft-Windows/Security@1"),
                        typeIdEvent("4634@Microsoft-Windows/Security@0"), typeIdEvent("7@Sysmon@2")),
                        new Fetched("ACME", "Events", "", true, 3L, List.of(), List.of())));
        final String code = "if (matches(., '^\\d+@')) then replace(., '^(\\d+)@.*$', '$1') else ()";

        final Map<String, Object> result = draft("windows-{_log}-v1", ordered("convention", "ecs", "without_example",
                true, "extra_fields", List.of(ordered("name", "event.code", "type", "long", "source",
                        "EventDetail/TypeId", "value", code)),
                "index_variables", List.of(ordered("name", "_log", "value",
                        "replace(EventDetail/TypeId, '^[^@]*@([^@]+)@.*$', '$1')", "otherwise", "other"))),
                agreeing());

        assertThat(field(result, "event.code").get("value")).isEqualTo(code);
        assertThat((List<Map<String, Object>>) ((Map<String, Object>) result.get("plan")).get("index_variables"))
                .singleElement().satisfies(variable -> assertThat(variable).containsEntry("name", "_log")
                        .containsEntry("otherwise", "other"));
        assertThat(result.get("index_names")).isEqualTo(Map.of("windows-microsoft-windows-security-v1", 2,
                "windows-sysmon-v1", 1));
        assertThat((List<Map<String, Object>>) result.get("sample_values")).singleElement()
                .satisfies(sample -> assertThat(sample).containsEntry("field", "event.code")
                        .containsEntry("examples", List.of("4624", "4634", "7")));
        assertThat(result).doesNotContainKey("shown_with_table");
    }

    @Test
    @SuppressWarnings("unchecked")
    void thePlansFunctionsAreTakenKeptAndCheckedWithTheExpressionsCallingThem() {
        world.populated(ordered("EventTime/TimeCreated", 100, "EventDetail/TypeId", 100), Map.of());
        Mockito.when(world.processing.feeds.streamReader.readRecords(anyLong(), anyLong(), anyInt(),
                        Mockito.nullable(String.class), anyInt()))
                .thenReturn(new Records(List.of(typeIdEvent("4624@Microsoft-Windows/Security@1"),
                        typeIdEvent("7@Sysmon@2")),
                        new Fetched("ACME", "Events", "", true, 2L, List.of(), List.of())));
        final Map<String, Object> part = ordered("name", "part", "params", List.of("t", "n"), "as", "xs:string?",
                "body", "tokenize(string($t), '@')[$n]");

        final Map<String, Object> result = draft("windows-{_log}-v1", ordered("convention", "ecs", "without_example",
                true, "extra_fields", List.of(ordered("name", "event.code", "type", "long", "source",
                        "EventDetail/TypeId", "value", "plan:part(., 1)")),
                "index_variables", List.of(ordered("name", "_log", "value", "plan:part(EventDetail/TypeId, 2)",
                        "otherwise", "other")),
                "functions", List.of(part)), agreeing());

        assertThat((List<Map<String, Object>>) ((Map<String, Object>) result.get("plan")).get("functions"))
                .containsExactly(part);
        assertThat(result.get("index_names")).isEqualTo(Map.of("windows-microsoft-windows-security-v1", 1,
                "windows-sysmon-v1", 1));

        // A call the functions don't define, and a function that doesn't compile, are refused.
        final ToolResult undefined = ShownFirst.execute(world.draftTool(), BuildToolCalls.call(
                ToolName.DRAFT_INDEX_MAPPING.id(), ToolJson.dumps(ordered("backend", "elasticsearch", "index_name",
                        "windows-v2", "events_stream_ids", List.of(1), "convention", "ecs", "without_example", true,
                        "extra_fields", List.of(ordered("name", "event.code", "type", "long", "source",
                                "EventDetail/TypeId", "value", "plan:nope(.)"))))), agreeing());
        assertThat(undefined.isError()).isTrue();
        assertThat(undefined.text()).contains("plan:nope()").contains("Nothing was kept");
        final ToolResult broken = ShownFirst.execute(world.draftTool(), BuildToolCalls.call(
                ToolName.DRAFT_INDEX_MAPPING.id(), ToolJson.dumps(ordered("backend", "elasticsearch", "index_name",
                        "windows-v3", "events_stream_ids", List.of(1), "convention", "ecs", "without_example", true,
                        "functions", List.of(ordered("name", "bad", "params", List.of("a"), "body",
                                "concat($a, "))))), agreeing());
        assertThat(broken.isError()).isTrue();
        assertThat(broken.text()).contains("function plan:bad($a) doesn't compile");
    }

    @Test
    void anIndexNameVariableWithoutItsDefinitionAndTheOldTransformAreRefused() {
        world.populated(ordered("EventTime/TimeCreated", 100, "EventDetail/TypeId", 100), Map.of());

        final ToolResult undefined = ShownFirst.execute(world.draftTool(), BuildToolCalls.call(
                ToolName.DRAFT_INDEX_MAPPING.id(), ToolJson.dumps(ordered("backend", "elasticsearch", "index_name",
                        "windows-{_log}-v1", "events_stream_ids", List.of(1), "convention", "ecs", "without_example",
                        true))), agreeing());
        assertThat(undefined.isError()).isTrue();
        assertThat(undefined.text()).contains("{_log}").contains("index_variables");

        final ToolResult transform = ShownFirst.execute(world.draftTool(), BuildToolCalls.call(
                ToolName.DRAFT_INDEX_MAPPING.id(), ToolJson.dumps(ordered("backend", "elasticsearch", "index_name",
                        "windows-v1", "events_stream_ids", List.of(1), "convention", "ecs", "without_example", true,
                        "extra_fields",
                        List.of(ordered("name", "process.pid", "type", "long", "source", "EventDetail/TypeId",
                                "transform", "hex_to_long"))))), agreeing());
        assertThat(transform.isError()).isTrue();
        assertThat(transform.text()).contains("transform");
    }

    @Test
    void theNamingFormIsNotShownForABuildWithNoFeedYetButAConventionDraftStillIs() {
        // The naming form leads to a paste, and a pasted example is kept in a doc named for the build's feed, so with
        // no feed yet it is refused before the form; a draft from a convention with no example (without_example=true,
        // confirmed) is still made.
        world.world.inBuild(IndexingWorld.BUILD, PipelineDoc.TYPE, "Acme events", "p-events");
        world.processing.stream(1, "FW", "Events", "p-events", null);

        final String refusal = refused(Map.of("backend", "elasticsearch", "index_name", "x", "events_stream_ids",
                List.of(1), "convention", "stroom-flat"));

        assertThat(refusal).contains("has no feed yet", "create_feed build=" + IndexingWorld.BUILD);
        assertThat(world.asked).isEmpty();
        draft("x", Map.of("convention", "stroom-flat", "without_example", true), agreeing());
        assertThat(world.plans.drafted()).containsKey("x");
    }

    @Test
    void anExampleForABuildWithNoFeedYetIsRefusedWithNothingMade() {
        // The example is kept in '<feed> - Example index template', so with no feed
        // yet the draft is refused, saying to make the feed first, and no doc is made with a bare name.
        world.world.inBuild(IndexingWorld.BUILD, PipelineDoc.TYPE, "Acme events", "p-events");
        world.processing.stream(1, "FW", "Events", "p-events", null);

        final String refusal = refused(Map.of("backend", "elasticsearch", "index_name", "firewall-edge-v1",
                "events_stream_ids", List.of(1), "example_template", EXAMPLE));

        assertThat(refusal).contains("has no feed yet", "create_feed build=" + IndexingWorld.BUILD);
        assertThat(world.world.created).noneMatch(made -> made.startsWith("Documentation:"));
        assertThat(world.plans.drafted()).doesNotContainKey("firewall-edge-v1");
    }

    @Test
    void whatHappenedIsPlannedAndNestedWhereFieldsBelongTogether() {
        // A plan must not leave out Alert, Authenticate, Process and Update, leaving the user to ask for Alert.Type and
        // Alert.Severity, then "the same wherever we establish nested structures", and the agent to name them
        // AuthAction, then Auth.Action.
        final Map<String, Object> result = draft(Map.of("example_template", EXAMPLE), IndexingWorld.noForms());
        final Map<String, String> names = names(result);
        assertThat(names).containsEntry("EventDetail/Alert/Type", "Alert.Type")
                .containsEntry("EventDetail/Alert/Severity", "Alert.Severity")
                .containsEntry("EventDetail/Authenticate/Action", "Authenticate.Action")
                .containsEntry("EventDetail/Authenticate/Outcome/Success", "Authenticate.Outcome.Success")
                .containsEntry("EventDetail/Process/Command", "Process.Command")
                .containsEntry("EventDetail/Network/*/Source/Device/IPAddress", "Source.IPAddress")
                .containsEntry("EventDetail/Network/*/Source/Port", "Source.Port")
                // Alone in its group: flat, as the example's own single names are.
                .containsEntry("EventDetail/Update/After/Configuration/Type", "ConfigurationType")
                .containsEntry("EventSource/Device/HostName", "HostName")
                // The example's own name for the user.
                .containsEntry("EventDetail/Authenticate/User/Id", "User.Id");
        assertThat(names.keySet()).noneMatch(source -> source.contains("/Data"));
        assertThat(field(result, "Authenticate.Outcome.Success").get("type")).isEqualTo("boolean");
    }

    // A structured old/new value written as nested Data, planned by its shape: StrongAuthenticationMethod's names
    // are the same in each event, a field each; AdditionalDetails' vary, one object Elasticsearch maps dynamically
    // (rather than a flattened field), left out of a Lucene index and said.
    @Test
    @SuppressWarnings("unchecked")
    void nestedDataIsPlannedByItsShapeAndNamedAsThePlansFieldsAre() {
        world.summarised(StreamSummaries.summariseEventRecords(List.of(nestedEvents("6", "A1"),
                nestedEvents("7", "B1"), nestedEvents("6", "C1")), 200));
        final String sam = "EventDetail/Update/After/User/Data[@Name='StrongAuthenticationMethod']";
        final String details = "EventDetail/Update/After/User/Data[@Name='AdditionalDetails']";

        final Map<String, Object> ecs = draft(Map.of("convention", "ecs", "without_example", true), agreeing());
        final Map<String, Object> flat = draft(Map.of("backend", "lucene", "convention", "stroom-flat"), agreeing());

        assertThat(field(ecs, "firewall_edge.after.strong_authentication_method.method_type").get("source"))
                .isEqualTo(sam + "/Data/Data[@Name='MethodType']/@Value");
        assertThat(field(ecs, "firewall_edge.after.additional_details"))
                .containsEntry("type", "dynamic")
                .containsEntry("source", details);
        assertThat((List<String>) ecs.get("nested_data")).hasSize(2);
        // Nothing of either is said to be unread or unmapped.
        assertThat((List<String>) ecs.get("populated_paths_not_mapped")).noneMatch(path -> path.contains("/Data"));
        assertThat(ecs).doesNotContainKeys("data_sources", "fields_not_in_sample");
        assertThat(ecs.get("problems")).isEqualTo(List.of());
        assertThat(ToolJson.dumps(ecs.get("rendered"))).contains("\"additional_details\": {\"type\": \"object\", "
                                                                 + "\"dynamic\": true, \"subobjects\": false}")
                .contains("\"ignore_dynamic_beyond_limit\": true");

        assertThat(field(flat, "AfterStrongAuthenticationMethodMethodType").get("source"))
                .isEqualTo(sam + "/Data/Data[@Name='MethodType']/@Value");
        assertThat(fieldNames(flat)).noneMatch(name -> name.contains("AdditionalDetails"));
        assertThat((List<String>) flat.get("nested_data")).anyMatch(note -> note.startsWith("left out: " + details)
                                                                            && note.contains("no dynamic mapping"));
        // Left out, so listed as not mapped: the user is to be asked.
        assertThat((List<String>) flat.get("populated_paths_not_mapped")).contains(details);
        assertThat(flat.get("problems")).isEqualTo(List.of());
    }

    @Test
    void withoutAnExampleTheProfilesStyleNamesThem() {
        final Map<String, String> flat = names(draft(Map.of("convention", "stroom-flat", "without_example", true),
                agreeing()));
        final Map<String, String> nested = names(draft(Map.of("convention", "ecs", "without_example", true),
                agreeing()));
        assertThat(flat).containsEntry("EventDetail/Alert/Type", "AlertType")
                .containsEntry("EventDetail/Network/*/Source/Port", "SourcePort");
        // ECS: an action's own element under the source's namespace (named after the index), the profile's names as
        // ECS's.
        assertThat(nested).containsEntry("EventDetail/Alert/Type", "firewall_edge.alert.type")
                .containsEntry("EventDetail/Network/*/Source/Port", "source.port");
    }

    @Test
    @SuppressWarnings("unchecked")
    void followingEcsANetworkActionsPayloadOutcomeAndAlertAreNamedAsEcsNamesThem() {
        // A web proxy's Permit and Deny with a Payload Resource, an Outcome and a port on the Device, and an
        // Alert/Network, must not draft only 21 fields, leaving the agent to name the rest by hand for 11 minutes.
        final Map<String, Integer> population = ordered("EventTime/TimeCreated", 100,
                "EventDetail/Network/Permit/Payload/Resource/URL", 60,
                "EventDetail/Network/Deny/Payload/Resource/URL", 25,
                "EventDetail/Network/Deny/Outcome/Success", 25,
                "EventDetail/Network/Permit/Destination/Device/Port", 60,
                "EventDetail/Alert/Network/Source/Device/IPAddress", 15,
                "EventDetail/Alert/Network/Payload/Resource/URL", 15,
                "EventDetail/Alert/Change/Rule", 5);
        world.populated(population, Map.of());
        final Map<String, Object> result = draft("ecs-proxy-v1", Map.of("convention", "ecs", "without_example",
                true), agreeing());
        final Map<String, String> names = names(result);
        assertThat(names).containsEntry("EventDetail/Network/*/Payload/Resource/URL", "url.original")
                .containsEntry(OUTCOME_SOURCE, "event.outcome")
                .containsEntry("EventDetail/Network/*/Destination/Device/Port", "destination.port")
                .containsEntry("EventDetail/Alert/*/Source/Device/IPAddress", "source.ip");
        // A name is planned from one path: the alert's URL, named by the profile too, is still listed for the agent
        // to add (url.original's source as a union), not taken silently.
        assertThat((List<String>) result.get("populated_paths_not_mapped"))
                .contains("EventDetail/Alert/Network/Payload/Resource/URL");
        // An Alert's Change has a Rule of its own (the rule changed): not ECS's rule.name.
        assertThat(names).doesNotContainValue("rule.name");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aDraftSaysWhichValuesOfTheSampleNoFieldHolds() {
        mixedSample();

        final Map<String, Object> result = draft("mixed-ecs-v1", Map.of("convention", "ecs", "without_example", true),
                agreeing());

        // The failed logon's reason and the delete's description (event.reason takes a network action's), and the
        // deny's source address (source.ip takes the client's), are in no field: said before anything is indexed.
        // The logon's user is an action's user, not the event's: not said.
        assertThat(notes(result)).filteredOn(note -> note.startsWith("Values no field holds: ")).singleElement()
                .satisfies(note -> assertThat(note)
                        .contains("event.reason is empty in 1 of 4 events read that have a value at "
                                  + "EventDetail/Authenticate/Outcome/Reason. No field holds it.")
                        .contains("event.reason is empty in 1 of 4 events read that have a value at "
                                  + "EventDetail/Delete/Outcome/Description. No field holds it.")
                        .contains("source.ip is empty in 1 of 4 events read that have a value at "
                                  + "EventDetail/Network/*/Source/Device/IPAddress. No field holds it.")
                        .doesNotContain("user.name")
                        .endsWith("Tell the user before indexing: each path can also feed its field where an event "
                                  + "has nothing at the field's own path, be a field of its own, or stay out "
                                  + "(changes=)."));
        assertThat((List<String>) result.get("populated_paths_not_mapped"))
                .contains("EventDetail/Authenticate/Outcome/Reason", "EventDetail/Delete/Outcome/Description");
    }

    @Test
    @SuppressWarnings("unchecked")
    void followingStroomFlatANetworkActionsOutcomeIsPlannedAsFieldsOfItsOwn() {
        // Otherwise a deny's Success and Description are in no field: stroom-flat named none for a network action's
        // outcome, and an action's own fields are planned for the other actions only.
        mixedSample();

        final Map<String, Object> result = draft("mixed-flat-v1", Map.of("convention", "stroom-flat",
                "without_example", true), agreeing());

        assertThat(field(result, "NetworkOutcomeSuccess")).containsEntry("type", "boolean")
                .containsEntry("source", "EventDetail/Network/*/Outcome/Success");
        assertThat(field(result, "NetworkOutcomeDescription")).containsEntry("type", "keyword")
                .containsEntry("source", "EventDetail/Network/*/Outcome/Description");
        final PlannedValues values = PlannedValues.of(plan(result), MIXED);
        assertThat(values.written("NetworkOutcomeSuccess").perEvent()).containsExactly(List.of(), List.of(),
                List.of("false"), List.of());
        assertThat(notes(result)).noneMatch(note -> note.startsWith("Values no field holds"));
    }

    @Test
    void aFieldNamedAfterAnExampleIsWrittenInTheTypeTheExampleGivesIt() {
        // ECS's event.outcome writes success or failure; the example's Outcome.Success, which takes its path, is a
        // boolean, which the example's index would refuse those values for.
        mixedSample();

        final Map<String, Object> result = draft("mixed-pascal-v1", Map.of("example_template", PASCAL_EXAMPLE),
                IndexingWorld.noForms());

        final PlannedField success = plan(result).leafFields().stream()
                .filter(field -> "Outcome.Success".equals(field.name()))
                .findFirst()
                .orElseThrow();
        assertThat(success.type()).isEqualTo("boolean");
        assertThat(success.hasExpression()).isFalse();
        assertThat(PlannedValues.of(plan(result), MIXED).written("Outcome.Success").perEvent())
                .containsExactly(List.of(), List.of(), List.of("false"), List.of());
        assertThat(String.valueOf(result.get("from_example"))).contains("written in the example's type, the "
                                                                        + "source's own values")
                .contains("Outcome.Success (boolean)");
    }

    @Test
    @SuppressWarnings("unchecked")
    void followingEcsEventOutcomeIsEachEventsOwnActionsSuccessElseANetworkActionsInAMixedFeed() {
        // A firewall's denied flow, a failed logon and a permitted flow with no Success: each event's own Success,
        // whichever action holds it, so the failed logon's failure is not lost to the Network action's path.
        final Map<String, Object> result = draftOutcomes(ordered("EventTime/TimeCreated", 100,
                "EventDetail/Network/Deny/Outcome/Success", 30, "EventDetail/Authenticate/Outcome/Success", 30,
                "EventDetail/Network/Permit/Outcome/Permitted", 40), DENIED, LOGON_FAILED, PERMITTED);

        assertThat(fieldNames(result).stream().filter("event.outcome"::equals)).hasSize(1);
        assertThat(field(result, "event.outcome").get("source")).isEqualTo(OUTCOME_SOURCE);
        assertThat(field(result, "event.outcome").get("value")).isEqualTo(PlannedField.OUTCOME);
        assertThat(outcomes(result, DENIED, LOGON_FAILED, PERMITTED)).containsExactly(List.of("failure"),
                List.of("failure"), List.of());
        assertThat((List<Map<String, Object>>) result.get("sample_values"))
                .filteredOn(sample -> "event.outcome".equals(sample.get("field")))
                .singleElement()
                .satisfies(sample -> assertThat(sample).containsEntry("events_with_value", 2)
                        .containsEntry("examples", List.of("failure")));
        assertThat((List<String>) result.get("populated_paths_not_mapped"))
                .noneMatch(path -> path.endsWith("Outcome/Success"));
    }

    @Test
    void followingEcsEventOutcomeOfANetworkOnlyOrAnAuthenticateOnlyFeedIsAsBefore() {
        final Map<String, Object> network = draftOutcomes(ordered("EventTime/TimeCreated", 100,
                "EventDetail/Network/Deny/Outcome/Success", 50, "EventDetail/Network/Permit/Outcome/Permitted", 50),
                DENIED, PERMITTED, ALLOWED_DENY);
        assertThat(fieldNames(network).stream().filter("event.outcome"::equals)).hasSize(1);
        assertThat(field(network, "event.outcome").get("source")).isEqualTo(OUTCOME_SOURCE);
        assertThat(outcomes(network, DENIED, PERMITTED, ALLOWED_DENY)).containsExactly(List.of("failure"), List.of(),
                List.of("success"));

        final Map<String, Object> logons = draftOutcomes(ordered("EventTime/TimeCreated", 100,
                "EventDetail/Authenticate/Outcome/Success", 100), LOGON_FAILED, LOGON);
        assertThat(fieldNames(logons).stream().filter("event.outcome"::equals)).hasSize(1);
        assertThat(field(logons, "event.outcome").get("source")).isEqualTo(OUTCOME_SOURCE);
        assertThat(outcomes(logons, LOGON_FAILED, LOGON)).containsExactly(List.of("failure"), List.of("success"));
    }

    @Test
    void followingEcsTheUrlAnActionTakesSomethingFromIsUrlOriginalButADestinationsIsNot() {
        // A download (an Import of what a URL holds) names its URL one level deeper than a View's: url.original, not
        // a field of the source's own namespace. A copy's destination URL is left out, so its two URLs never share
        // one field.
        world.populated(ordered("EventTime/TimeCreated", 100, "EventDetail/Import/Source/Resource/URL", 40,
                "EventDetail/Copy/Destination/Resource/URL", 20), Map.of());

        final Map<String, String> names = names(draft("ecs-downloads-v1", Map.of("convention", "ecs",
                "without_example", true), agreeing()));

        assertThat(names).containsEntry("EventDetail/*/Source/Resource/URL", "url.original");
        assertThat(names.entrySet()).noneMatch(entry -> entry.getKey().contains("Destination/Resource/URL")
                                                        && "url.original".equals(entry.getValue()));
    }

    @Test
    @SuppressWarnings("unchecked")
    void followingEcsEventActionIsTheTypeIdOfEventsWhoseActionHasNoActionElement() {
        // View, Send, Create and Move have no Action, so event.action would never be written, Elasticsearch would
        // never map it, and verify_index would refuse a search on it. Their TypeId is used instead.
        world.populated(ordered("EventTime/TimeCreated", 100, "EventSource/User/Id", 100, "EventDetail/TypeId", 100,
                "EventDetail/Send/Source/Device/IPAddress", 60, "EventDetail/View/Resource/URL", 40), Map.of());

        final Map<String, Object> result = draft("ecs-mail-v1", Map.of("convention", "ecs", "without_example",
                true), agreeing());

        assertThat(field(result, "event.action").get("source")).isEqualTo(FieldPlans.orElse("EventDetail/*/Action",
                "EventDetail/TypeId"));
        assertThat(field(result, "event.code").get("source")).isEqualTo("EventDetail/TypeId");
        assertThat((List<String>) result.get("convention_paths_not_in_sample")).contains("EventDetail/*/Outcome/"
                                                                                        + "Success");
        assertThat(result).doesNotContainKey("core_fields_mostly_empty");
    }

    @Test
    @SuppressWarnings("unchecked")
    void followingEcsWhatHappenedAndDataElementsAreNamedAsEcsNamesThem() {
        // The full ECS schema, not only the profile's few names.
        world.populated(POPULATED, Map.of("EventDetail/Network/Permit/Data", Map.of("user_agent_original", 35.0,
                "session_id", 35.0)));
        final Map<String, Object> result = draft("ecs-firewall-v1", Map.of("convention", "ecs", "without_example",
                true), agreeing());
        // An action's Action, else (most actions have none) the event's TypeId.
        assertThat(field(result, "event.action").get("source")).isEqualTo("EventDetail/*/Action | "
                                                                          + "EventDetail/TypeId[not(../../"
                                                                          + "EventDetail/*/Action)]");
        assertThat(field(result, "event.code").get("source")).isEqualTo("EventDetail/TypeId");
        assertThat(field(result, "event.outcome").get("value")).isEqualTo(PlannedField.OUTCOME);
        assertThat(field(result, "process.command_line").get("type")).isEqualTo("keyword");
        final List<String> names = fieldNames(result);
        assertThat(names).doesNotContain("authenticate.action", "authenticate.outcome.success", "process.action",
                "process.type", "alert.type");
        // An action's own elements go under the source's namespace, as ECS asks.
        assertThat(field(result, "firewall.process.type").get("source")).isEqualTo("EventDetail/Process/Type");
        assertThat(names).contains("firewall.alert.type");
        assertThat(((Map<String, Object>) result.get("plan")).get("custom_namespaces")).isEqualTo(List.of("firewall"));
        assertThat(field(result, "user_agent.original").get("source"))
                .isEqualTo("EventDetail/Network/Permit/Data[@Name='user_agent_original']/@Value");
        assertThat(names).noneMatch(name -> name.contains("session"));
        assertThat((List<String>) result.get("ecs_data_elements")).isNotEmpty();
        assertThat(result).doesNotContainKey("ecs_check");
        assertThat(((Map<String, Object>) result.get("plan")).get("convention")).isEqualTo("ecs");
        assertThat(((Map<String, Object>) ((Map<String, Object>) result.get("rendered")).get("body"))
                .get("composed_of")).isEqualTo(List.of("ecs@mappings"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void anExampleTemplateDeclaresItsOwnNamesNotReportedAsUnEcs() {
        // Not composing ecs@mappings, the example is no ECS template: its names are its own, not ECS's.
        final Map<String, Object> result = draft(Map.of("example_template", EXAMPLE), IndexingWorld.noForms());
        assertThat(result).doesNotContainKey("ecs_check");
        assertThat((Map<String, Object>) result.get("plan")).doesNotContainKey("convention");
        assertThat((List<String>) ((Map<String, Object>) result.get("plan")).get("custom_namespaces")).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void aFieldTheTranslationWritesIsRareNotMissingFromTheSample() {
        // A byte count the Events hold early in their stream, missed by the events read spread over it, must not be
        // said to be one the index never gets, to leave out.
        final String source = "EventDetail/Alert/Data[@Name='Ticket']/@Value";
        final Map<String, Object> drafted = draft("ecs-firewall-v1", Map.of("convention", "ecs", "without_example",
                true, "extra_fields", List.of(ordered("name", "acme.ticket", "type", "keyword", "source",
                        source))), agreeing());
        assertThat((List<String>) drafted.get("fields_not_in_sample")).contains("acme.ticket <- " + source);
        final FieldPlan plan = FieldPlan.fromJson((Map<String, Object>) drafted.get("plan"));

        final Map<String, Object> reply = world.plans.reply(plan, Map.of(), TranslationWrites.of(List.of(
                "<xsl:sequence select=\"mcp:data('Ticket', data[@name='ticket']/@value)\"/>")));

        assertThat((List<String>) reply.get("fields_rare")).containsExactly("acme.ticket <- " + source);
        assertThat((List<String>) reply.get("fields_not_in_sample")).doesNotContain("acme.ticket <- " + source);
        assertThat((String) reply.get("hint")).contains("fields_rare: the translation writes their source",
                "they stay in the plan, indexed whenever an event has it");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aPlanIsAmendedWithOnlyWhatChangesAndTheToolsTakeItFromTheSession() {
        // Otherwise, past the client's step cap, the agent loses its earlier extra_fields and spends calls recovering
        // them, and a 50-field plan goes inline time after time.
        final Map<String, Object> extra = ordered("name", "firewall.configuration", "type", "keyword", "source",
                "EventDetail//Configuration/Type");
        final Map<String, Object> drafted = draft("ecs-firewall-v1", Map.of("convention", "ecs", "without_example",
                true, "extra_fields", List.of(extra)), agreeing());
        // A // source covers the paths below it: not reported as unmapped.
        assertThat((List<String>) drafted.get("populated_paths_not_mapped"))
                .noneMatch(path -> path.contains("Configuration"));
        Mockito.clearInvocations(world.summaries);
        final Map<String, Object> changes = Map.of("fields", List.of(
                ordered("name", "firewall.alert.type", "remove", true),
                ordered("name", "firewall.configuration", "type", "keyword", "source",
                        "EventDetail/Update/After/Configuration/Type"),
                ordered("name", "acme.ticket", "type", "keyword", "source",
                        "EventDetail/Alert/Data[@Name='Ticket']/@Value")));
        final Map<String, Object> amended = call(Map.of("backend", "elasticsearch", "index_name", "ecs-firewall-v1",
                "changes", changes), IndexingWorld.noForms());
        final ToolResult other = ShownFirst.execute(world.draftTool(),
                BuildToolCalls.call(ToolName.DRAFT_INDEX_MAPPING.id(),
                ToolJson.dumps(Map.of("backend", "elasticsearch", "index_name", "ecs-other-v1", "changes",
                        Map.of("drop_when", List.of())))), IndexingWorld.noForms());
        assertThat(other.text()).contains("No plan for 'ecs-other-v1'")
                .contains("Drafted in this session: ['ecs-firewall-v1']");
        assertThat(amended.get("changed")).isEqualTo(List.of("field 'firewall.alert.type' removed",
                "field 'firewall.configuration' replaced", "field 'acme.ticket' added"));
        // No streams given: not read.
        Mockito.verify(world.summaries, Mockito.never()).summariseEvents(anyList(), anyInt());
        // Checked against what the plan was drafted from, kept for the session (e.g. a field added by changes= from a
        // path no event has).
        assertThat(amended).containsKey("populated_paths_not_mapped");
        assertThat((List<String>) amended.get("fields_not_in_sample"))
                .contains("acme.ticket <- EventDetail/Alert/Data[@Name='Ticket']/@Value");
        final List<String> names = fieldNames(amended);
        assertThat(names).doesNotContain("firewall.alert.type").contains("firewall.configuration");
        assertThat(names.getLast()).isEqualTo("acme.ticket");
        assertThat(names).hasSize(fieldNames(drafted).size());
        assertThat(((List<String>) amended.get("ecs_check")).stream().map(p -> p.split(" ")[0]).toList())
                .containsExactly("acme.*");
        assertNoAskOfItsOwn((String) amended.get("hint"));
        // The tools take the plan from the session.
        assertThat(world.plans.given(null, List.of("ecs-firewall-v1"), null).fields().getLast().name())
                .isEqualTo("acme.ticket");
        assertThat(world.plans.given(null, List.of("ecs-elsewhere-v1"), null)).isNull();
    }

    @Test
    void aChangeAddingAGroupsFieldInElasticsearchPlansItAsTheDraftDoes() {
        // A field of a translation's repeated group added by changes=: one object per item with the group's other
        // fields, as drafting with both gives, not a flat field beside it.
        assertAmendedAsDrafted(FieldPlan.ELASTICSEARCH, "ecs");
    }

    @Test
    void aChangeAddingAGroupsFieldInLucenePlansItAsTheDraftDoes() {
        // Lucene: fields of several values, each saying the pairing of an item's values is lost, as drafted.
        assertAmendedAsDrafted(FieldPlan.LUCENE, "stroom-flat");
    }

    @Test
    void aChangeMakingAValueAlsoAnObjectIsRefusedAndTheKeptPlanStillAmends() {
        // netskope.ssl.bypass beside netskope.ssl.bypass.reason must not fail to render with a NullPointerException
        // yet be kept, so every later change= fails the same way, an empty one too.
        final Map<String, Object> drafted = draft("ecs-firewall-v1", Map.of("convention", "ecs", "without_example",
                true, "extra_fields", List.of(ordered("name", "firewall.ssl.bypass", "type", "keyword", "source",
                        "EventDetail//Configuration/Type"))), agreeing());
        final ToolResult refused = ShownFirst.execute(world.draftTool(),
                BuildToolCalls.call(ToolName.DRAFT_INDEX_MAPPING.id(),
                ToolJson.dumps(Map.of("backend", "elasticsearch", "index_name", "ecs-firewall-v1", "changes",
                        Map.of("fields", List.of(ordered("name", "firewall.ssl.bypass.reason", "type", "keyword",
                                "source", "EventDetail/Alert/Data[@Name='Reason']/@Value")))))),
                IndexingWorld.noForms());

        assertThat(refused.text()).contains("'firewall.ssl.bypass' is a value and also the object holding "
                                            + "['firewall.ssl.bypass.reason']")
                .contains("Nothing was kept")
                .doesNotContain("NullPointerException");
        assertThat(world.plans.given(null, List.of("ecs-firewall-v1"), null).fields())
                .extracting(PlannedField::name).doesNotContain("firewall.ssl.bypass.reason");
        final Map<String, Object> amended = call(Map.of("backend", "elasticsearch", "index_name", "ecs-firewall-v1",
                "changes", Map.of("fields", List.of(ordered("name", "firewall.ssl.bypass_reason", "type", "keyword",
                        "source", "EventDetail/Alert/Data[@Name='Reason']/@Value")))), IndexingWorld.noForms());
        assertThat(fieldNames(amended)).hasSize(fieldNames(drafted).size() + 1)
                .contains("firewall.ssl.bypass", "firewall.ssl.bypass_reason");
    }

    @Test
    void theAgentsFieldForAnActionsPathTakesItAndOneOfAConventionsNameReplacesIt() {
        // Added after the tool's own fields, an extra field couldn't otherwise stop netscaler.authenticate.user.id,
        // nor replace one of a name already planned (ignored silently).
        final Map<String, Object> result = draft("ecs-firewall-v1", Map.of("convention", "ecs", "without_example",
                true, "extra_fields", List.of(
                        ordered("name", "user.name", "type", "keyword", "source", "EventDetail/Authenticate/User/Id"),
                        ordered("name", "event.action", "type", "keyword", "source", "EventDetail/TypeId"))),
                agreeing());

        assertThat(field(result, "user.name").get("source")).isEqualTo("EventDetail/Authenticate/User/Id");
        assertThat(fieldNames(result)).doesNotContain("firewall.authenticate.user.id");
        assertThat(field(result, "event.action").get("source")).isEqualTo("EventDetail/TypeId");
        assertThat(JsonValues.strings(result.get("draft_notes")))
                .anyMatch(note -> note.startsWith("'event.action' from extra_fields (EventDetail/TypeId) replaces"));
    }

    @Test
    void anExtraFieldForAPathTheToolWouldNameAddsOnlyItself() {
        // A Lucene index's v2 adding Success from Authenticate's Outcome must not also gain the tool's own
        // OutcomeSuccess.
        final List<String> without = fieldNames(draft(Map.of("backend", "lucene", "convention", "stroom-flat",
                "without_example", true), agreeing()));
        final List<String> with = fieldNames(draft(Map.of("backend", "lucene", "convention", "stroom-flat",
                "without_example", true, "extra_fields", List.of(ordered("name", "Success", "type", "keyword",
                        "source", "EventDetail/Authenticate/Outcome/Success"))), agreeing()));
        final List<String> added = new ArrayList<>(with);
        added.removeAll(without);
        assertThat(added).containsExactly("Success");
    }

    @Test
    void aUnionOfTheAgentsLeavesEachPathItsOwnFieldToo() {
        // user.id of every user an event names, beside a field of each.
        final Map<String, Object> result = draft("ecs-firewall-v1", Map.of("convention", "ecs", "without_example",
                true, "extra_fields", List.of(ordered("name", "related.user", "type", "keyword", "source",
                        "EventSource/User/Id | EventDetail/Authenticate/User/Id"))), agreeing());

        assertThat(fieldNames(result)).contains("related.user", "firewall.authenticate.user.id");
    }

    @Test
    void theToolsOwnFieldGivesWayWhereItClashesAndTheDraftIsKept() {
        // A clash must not refuse the whole draft, keeping nothing for changes= to amend, with no argument able to
        // rename the tool's field; the agent would loop.
        final Map<String, Object> result = draft("ecs-firewall-v1", Map.of("convention", "ecs", "without_example",
                true, "extra_fields", List.of(
                        ordered("name", "firewall.authenticate.user", "type", "keyword", "source",
                                "EventSource/User/Id"),
                        ordered("name", "firewall.alert.type.code", "type", "keyword", "source",
                                "EventDetail/Alert/Data[@Name='code']/@Value"))), agreeing());

        assertThat(fieldNames(result)).contains("firewall.authenticate.user", "firewall.authenticate.user_id",
                "firewall.alert.type.code", "firewall.alert.type.value")
                .doesNotContain("firewall.authenticate.user.id", "firewall.alert.type");
        assertThat(JsonValues.strings(result.get("draft_notes")))
                .anyMatch(note -> note.startsWith("Renamed the tool's own field 'firewall.authenticate.user.id' to "
                                                  + "'firewall.authenticate.user_id'"));
        // Kept, so a change amends it.
        final Map<String, Object> amended = call(Map.of("backend", "elasticsearch", "index_name", "ecs-firewall-v1",
                "changes", Map.of("fields", List.of(ordered("name", "firewall.auth.user_id", "type", "keyword",
                        "source", "EventDetail/Authenticate/User/Id")))), IndexingWorld.noForms());
        assertThat(fieldNames(amended)).contains("firewall.auth.user_id");
    }

    @Test
    void aClashBetweenTheAgentsOwnFieldsIsRefusedSayingWhichToChange() {
        final ToolResult result = ShownFirst.execute(world.draftTool(),
                BuildToolCalls.call(ToolName.DRAFT_INDEX_MAPPING.id(),
                ToolJson.dumps(ordered("backend", "elasticsearch", "index_name", "ecs-firewall-v1",
                        "events_stream_ids", List.of(1), "convention", "ecs", "without_example", true,
                        "extra_fields", List.of(ordered("name", "firewall.ssl.bypass", "type", "keyword", "source",
                                        "EventDetail//Configuration/Type"),
                                ordered("name", "firewall.ssl.bypass.reason", "type", "keyword", "source",
                                        "EventDetail/Alert/Data[@Name='Reason']/@Value"))))), agreeing());
        assertThat(result.isError()).isTrue();
        final String refused = result.text();

        assertThat(refused).contains("'firewall.ssl.bypass' (from extra_fields) is a value and also the object "
                                     + "holding 'firewall.ssl.bypass.reason' (from extra_fields)",
                "Nothing was kept", "Rename or leave out the one from extra_fields")
                .doesNotContain("send the change again");
    }

    @Test
    void aPathLikeOneAFieldReadsKeepsItsOwnFieldWithoutAskingTheUser() {
        final Map<String, Integer> population = new LinkedHashMap<>(POPULATED);
        population.put("EventSource/User/Id", 100);
        world.populated(population, Map.of());
        final Map<String, Object> result = draft("ecs-firewall-v1", Map.of("convention", "ecs", "without_example",
                true), agreeing());

        assertThat(field(result, "user.name").get("source")).isEqualTo("EventSource/User/Id");
        assertThat(fieldNames(result)).contains("firewall.authenticate.user.id");
        assertThat(JsonValues.strings(result.get("draft_notes"))).anyMatch(note -> note.startsWith(
                "EventDetail/Authenticate/User/Id (planned as 'firewall.authenticate.user.id') is a User/Id like "
                + "'user.name' reads"));
        // Said as what the plan does: a note asking the user about each such path made the agent put one question
        // per path to the user in a form of its own, beside the plan's form.
        assertThat(JsonValues.strings(result.get("draft_notes")))
                .filteredOn(note -> note.startsWith("EventDetail/Authenticate/User/Id (planned as"))
                .singleElement().asString()
                .contains("kept as a field of its own", "the Index plan form lets them have it also feed 'user.name'")
                .doesNotContain("ask the user whether");
    }

    // --------------------------------------------------------------------------------
    // Indexing plans
    // --------------------------------------------------------------------------------

    @Test
    @SuppressWarnings("unchecked")
    void aDiscoveryDraftReadsNothingAndIsElasticsearchOnly() {
        final Map<String, Object> draft = call(Map.of("backend", "elasticsearch", "index_name",
                "stroom-discovery-acme-v1", "discovery", Map.of("timestamp_field", "ts")), IndexingWorld.noForms());
        assertThat(((Map<String, Object>) ((Map<String, Object>) draft.get("plan")).get("discovery"))
                .get("timestamp_field")).isEqualTo("ts");
        assertThat(String.valueOf(draft.get("xslt"))).contains("json-to-xml");
        Mockito.verify(world.summaries, Mockito.never()).summariseEvents(anyList(), anyInt());
        assertThat(refused(Map.of("backend", "lucene", "index_name", "x", "discovery", Map.of("timestamp_field",
                "ts")))).startsWith("A discovery index is Elasticsearch");
        assertThat(refused(Map.of("backend", "lucene", "index_name", "x", "convention", "ecs")))
                .startsWith("Give events_stream_ids");
    }

    @Test
    @SuppressWarnings("unchecked")
    void anElasticsearchIndexIsDraftedFromTheUsersExampleOrTheirConfirmedChoice() {
        // A convention alone: not drafted; the user is to be offered their example first.
        final Map<String, Object> asked = draft("x", Map.of("convention", "stroom-flat"), IndexingWorld.noForms());
        assertThat(asked.get("drafted")).isEqualTo(false);
        assertThat(String.valueOf(((List<Map<String, Object>>) asked.get("options")).getFirst().get("option")))
                .startsWith("example index template");
        // Without an example only when the user confirms it: not without a form to confirm it in.
        assertThat(refused(Map.of("backend", "elasticsearch", "index_name", "x", "events_stream_ids", List.of(1),
                "convention", "stroom-flat", "without_example", true)))
                .startsWith("Not done: Index 'x' into Elasticsearch without an example index template.");
        draft("x", Map.of("convention", "stroom-flat", "without_example", true), agreeing());
        assertThat(world.asked).singleElement().asString().contains("without an example index template");
    }

    @Test
    @SuppressWarnings("unchecked")
    void followingAnExistingIndexIsTheUsersChoiceConfirmedInAForm() {
        // A user who chose to paste their own template must not get a draft from FortiOS-V1 anyway.
        world.elasticIndex("a96e", "FortiOS-V1", "ecs-fortios-v1", null, false);
        world.world.docs.put("a96e", ((ElasticIndexDoc) world.world.docs.get("a96e")).copy().fields(List.of(
                ElasticIndexField.builder().fldName("source.ip").nativeType("ip").build(),
                ElasticIndexField.builder().fldName("rule.id").nativeType("keyword").build())).build());
        Mockito.when(world.templates.read(any())).thenThrow(new ReadException(Reason.NOT_FOUND, "gone"));
        final Map<String, Object> arguments = Map.of("backend", "elasticsearch", "index_name",
                "fortinet-firewall-v1", "events_stream_ids", List.of(1), "like_index", "a96e");
        assertThat(refused(arguments)).startsWith("Not done: Name the fields of index 'fortinet-firewall-v1' after "
                                                  + "an existing index in Stroom.");
        final ToolResult declined = ShownFirst.execute(world.draftTool(),
                BuildToolCalls.call(ToolName.DRAFT_INDEX_MAPPING.id(),
                ToolJson.dumps(arguments)), world.forms(question -> Map.of("value", false)));
        // The fields are read first, so the user sees what they'd get; nothing is drafted before they agree.
        assertThat(declined.text()).startsWith("The user did not agree to: Name the fields of index "
                                               + "'fortinet-firewall-v1' after an existing index in Stroom");
        Mockito.verify(world.summaries, Mockito.never()).summariseEvents(anyList(), anyInt());
        assertThat(world.asked).singleElement().asString()
                .startsWith("Name the fields of index 'fortinet-firewall-v1' after an existing index in Stroom");
        // Its details shown first, over /mcp too.
        assertThat(world.shownFirst).singleElement().asString()
                .contains("- **Follow:** Elastic Index doc 'FortiOS-V1' (index ecs-fortios-v1)")
                .contains("- **Read through Stroom:** 2 fields and their types", "source.ip (ip)")
                // What Stroom can't give: the template itself, which the user may still paste.
                .contains("- **Not readable through Stroom:** ", "component templates", "paste its index template");
    }

    @Test
    @SuppressWarnings("unchecked")
    void severalTimeFieldsArePutToTheUserAndTheChoiceKept() {
        // When the records hold times in more than one field, the user picks @timestamp.
        rawHead(TWO_TIMES);
        final ToolCallContext forms = world.forms(question -> Map.of("choice", "received"));
        final Map<String, Object> result = call(discovery(Map.of("timestamp_field", "ts")), forms);
        assertThat(timestampField(result)).isEqualTo("received");
        assertThat(world.asked).hasSize(1);
        assertThat(world.asked.getFirst()).contains("@timestamp");
        // Kept for the session: drafting again doesn't ask again, whatever the agent proposes.
        final Map<String, Object> again = call(discovery(Map.of("timestamp_field", "ts")), forms);
        assertThat(world.asked).hasSize(1);
        assertThat(timestampField(again)).isEqualTo("received");
    }

    @Test
    @SuppressWarnings("unchecked")
    void withoutFormsTheCandidatesAreListedAndTheUsersAnswerGoesAhead() {
        rawHead(TWO_TIMES);
        final Map<String, Object> listed = call(discovery(Map.of("timestamp_field", "when")),
                IndexingWorld.noForms());
        assertThat(listed.get("status")).isEqualTo("needs_guidance");
        assertThat(listed.get("timestamp_candidates")).isEqualTo(List.of("ts", "received"));
        assertThat(String.valueOf(listed.get("hint"))).contains("'when' isn't one of them")
                .contains("timestamp_chosen_by_user=true");
        final Map<String, Object> answered = call(discovery(Map.of("timestamp_field", "received",
                "timestamp_chosen_by_user", true)), IndexingWorld.noForms());
        assertThat(timestampField(answered)).isEqualTo("received");
    }

    @Test
    void aRecordsStreamIsReadByDataNameAndOnlyAsDelimitedInput() {
        // A Records stream profiled as XML would offer only 'data@value' as its time, refuse 'last_seen', and leave
        // the agent indexing each record as lists of names and values.
        rawHead("<?xml version=\"1.1\" encoding=\"UTF-8\"?>\n<records xmlns=\"records:2\" version=\"2.0\">"
                + "<record><data name=\"hostname\" value=\"ws-0141\"/><data name=\"last_seen\" "
                + "value=\"2026-10-01T08:00:00Z\"/></record><record><data name=\"hostname\" value=\"ws-0142\"/>"
                + "<data name=\"last_seen\" value=\"2026-10-01T08:05:00Z\"/></record></records>\n");
        final Map<String, Object> result = call(discovery(Map.of("input", "delimited", "timestamp_field",
                "last_seen")), world.forms(question -> Map.of("choice", "x")));
        assertThat(world.asked).isEmpty();
        assertThat(timestampField(result)).isEqualTo("last_seen");
        assertThat(refused(discovery(Map.of("input", "xml", "record", "record", "timestamp_field", "last_seen"))))
                .contains("input': 'delimited'");
    }

    @Test
    @SuppressWarnings("unchecked")
    void standInsForNoneArePutToTheUserAndKeptInTheDiscovery() {
        // W3C logs' '-' for a missing address, refused by an Elasticsearch ip field.
        rawHead("""
                {"ts": "2026-10-11T08:00:00Z", "client": {"ip": "10.0.0.1"}, "user": "a"}
                {"ts": "2026-10-11T08:01:00Z", "client": {"ip": "-"}, "user": "b"}
                {"ts": "2026-10-11T08:02:00Z", "client": {"ip": "10.0.0.2"}, "user": "c"}
                {"ts": "2026-10-11T08:03:00Z", "client": {"ip": "-"}, "user": "d"}
                """);

        // Without forms, the agent is told to ask.
        final Map<String, Object> told = call(discovery(Map.of("timestamp_field", "ts")), IndexingWorld.noForms());
        assertThat((List<String>) told.get("warnings")).singleElement().asString()
                .startsWith("placeholder '-' in client.ip (2 values; the others are IP addresses)")
                .contains("discovery.stand_ins={'-': one of [leave_out, null, empty, keep]}");

        final ToolCallContext forms = world.forms(question -> Map.of("q1", PlaceholderChoices.NULL));
        final Map<String, Object> result = call(discovery(Map.of("timestamp_field", "ts")), forms);
        assertThat(world.asked).containsExactly(PlaceholderChoices.JSON_INTRO);
        assertThat(((Map<String, Object>) ((Map<String, Object>) result.get("plan")).get("discovery"))
                .get("stand_ins")).isEqualTo(Map.of("-", Discovery.NULL));
        assertThat(String.valueOf(result.get("xslt"))).contains("<null key=\"{d:key(@key)}\" />");
        assertThat(result).doesNotContainKey("warnings");

        // Kept for the session: drafting again doesn't ask again.
        final Map<String, Object> again = call(discovery(Map.of("timestamp_field", "ts")), forms);
        assertThat(world.asked).hasSize(1);
        assertThat(String.valueOf(again.get("xslt"))).contains("<null key=");
    }

    @Test
    @SuppressWarnings("unchecked")
    void standInsForNoneInTheEventsArePutToTheUserAndKeptInThePlan() {
        // W3C logs' '-' for a missing address kept in the Events, refused by an ip field.
        world.populated(POPULATED, Map.of(), Map.of("EventDetail/Network/Permit/Source/Device/IPAddress",
                List.of("10.0.0.1", "-", "10.0.0.2", "-", "10.0.0.3")));

        // Without forms, the agent is told to ask.
        final Map<String, Object> told = draft(Map.of("example_template", EXAMPLE), IndexingWorld.noForms());
        assertThat((List<Object>) told.get("warnings")).anyMatch(warning -> String.valueOf(warning).startsWith(
                "placeholder '-' in Source.IPAddress (2 values; the others are IP addresses)"));

        final Map<String, Object> result = draft(Map.of("example_template", EXAMPLE), world.forms(question ->
                PlaceholderChoices.EVENTS_INTRO.equals(question)
                        ? Map.of("q1", PlaceholderChoices.LEAVE_OUT)
                        : Map.of("value", true)));
        assertThat(world.asked).contains(PlaceholderChoices.EVENTS_INTRO);
        assertThat(((Map<String, Object>) result.get("plan")).get("stand_ins"))
                .isEqualTo(Map.of("-", Discovery.LEAVE_OUT));
        // The answer applies to the field '-' was found in and asked about, not to every field.
        assertThat((List<Map<String, Object>>) ((Map<String, Object>) result.get("plan")).get("stand_in_fields"))
                .singleElement()
                .satisfies(scope -> assertThat(scope).containsEntry("value", "-")
                        .extractingByKey("fields").asList().hasSize(1));

        // Kept for the session: drafting again doesn't ask again.
        final long asked = world.asked.stream().filter(PlaceholderChoices.EVENTS_INTRO::equals).count();
        draft(Map.of("example_template", EXAMPLE), world.forms(question -> Map.of("value", true)));
        assertThat(world.asked.stream().filter(PlaceholderChoices.EVENTS_INTRO::equals).count()).isEqualTo(asked);
    }

    @Test
    void aStandInLeftOutInTheFieldItWasAskedAboutIsKeptInTheOthers() {
        // 'Unknown' was asked about for the host name only: a catch-all event writing 'Unknown' as its code, not in
        // the sample, must still have it indexed.
        world.populated(POPULATED, Map.of(), Map.of("EventSource/Device/HostName",
                List.of("web1", "Unknown", "web2", "Unknown", "web3"), "EventDetail/TypeId",
                List.of("4624", "4625", "4634")));

        final Map<String, Object> result = draft(Map.of("example_template", EXAMPLE), world.forms(question ->
                PlaceholderChoices.EVENTS_INTRO.equals(question)
                        ? Map.of("q1", PlaceholderChoices.LEAVE_OUT)
                        : Map.of("value", true)));

        final String xslt = FieldPlan.fromJson((Map<String, Object>) result.get("plan")).xslt();
        assertThat(xslt.lines().filter(line -> line.contains("EventDetail/TypeId")).toList())
                .isNotEmpty()
                .noneMatch(line -> line.contains("Unknown") || line.contains("stand-ins-left-out"));
        assertThat(xslt.lines().filter(line -> line.contains("EventSource/Device/HostName")).toList())
                .anyMatch(line -> line.contains("Unknown") || line.contains("stand-ins-left-out"));
    }

    @Test
    void jsonRecordsValuesAreReadByFieldForStandIns() {
        assertThat(DraftIndexMappingTool.jsonValues("{\"a\": \"-\", \"b\": {\"c\": \"x\"}, \"n\": 1}\n"
                                                    + "{\"a\": \"y\"}\n{\"a\": \"cut o"))
                .isEqualTo(Map.of("a", List.of("-", "y"), "b.c", List.of("x")));
        assertThat(DraftIndexMappingTool.jsonValues("[{\"a\": \"-\"}, {\"a\": \"-\"}]"))
                .isEqualTo(Map.of("a", List.of("-", "-")));
    }

    @Test
    void oneTimeFieldAsProposedIsNotAskedAbout() {
        rawHead("{\"ts\": \"2026-10-11T08:00:00Z\", \"user\": \"a\"}\n{\"ts\": \"2026-10-11T08:01:00Z\", \"user\": "
                + "\"b\"}\n");
        final Map<String, Object> result = call(discovery(Map.of("timestamp_field", "ts")),
                world.forms(question -> Map.of("choice", "x")));
        assertThat(world.asked).isEmpty();
        assertThat(timestampField(result)).isEqualTo("ts");
    }

    @Test
    void theStreamsMustBeEvents() {
        assertThat(refused(Map.of("backend", "elasticsearch", "index_name", "x", "events_stream_ids", List.of(7),
                "example_template", EXAMPLE)))
                .startsWith("Stream 7 is 'Raw Events', not Events: the source's own data");
    }

    @Test
    void aPlanIsMarkedFromTheSchema() throws IOException {
        final EventSchema schema;
        try (final InputStream xsd = getClass().getResourceAsStream(
                "/stroom/mcp/impl/tools/event-logging-v4.1.0.xsd")) {
            schema = EventSchema.parse(new String(xsd.readAllBytes(), StandardCharsets.UTF_8));
        }
        Mockito.when(world.heldSchemas.chosenOrLatest(Mockito.any())).thenReturn("4.1.0");
        Mockito.when(world.heldSchemas.eventSchema(anyString())).thenReturn(schema);
        final FieldPlan plan = FieldPlan.of("elasticsearch", "x", "@timestamp", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"),
                PlannedField.of("user.name", "keyword", "EventSource/User/Id"),
                PlannedField.of("acme.port", "long", "EventDetail/Authenticate/Data[@Name='port']/@Value")));
        assertThat(world.plans.withCardinality(plan).fields().stream().map(PlannedField::multiple).toList())
                .containsExactly(false, false, true);
        Mockito.when(world.heldSchemas.eventSchema(anyString())).thenThrow(new RuntimeException("no schema"));
        // Unread: as before.
        assertThat(world.plans.withCardinality(plan)).isEqualTo(plan);
    }

    // --------------------------------------------------------------------------------
    // A replaced index
    // --------------------------------------------------------------------------------

    @Test
    void theDraftReadsEventsInTheNamespaceTheSampleIsIn() {
        // Events in an environment's fork of the schema would leave an indexing draft finding no populated paths, so
        // the plan takes the namespace summarise_events found.
        final String fork = "file://xml/schema/accounting/events";

        assertThat(DraftIndexMappingTool.eventsNamespace(Map.of(
                stroom.ai.impl.tools.streams.StreamSummaries.EVENTS_NAMESPACE, fork))).isEqualTo(fork);
        // Standard Events: no namespace said, none kept.
        assertThat(DraftIndexMappingTool.eventsNamespace(Map.of("events", 2))).isNull();
    }

    @Test
    @SuppressWarnings("unchecked")
    void aDraftSaysWhatTheIndexItReplacesWroteThatItDoesnt() {
        // Written by hand, as the FortiOS index was: nested maps, the field names in their keys.
        final String old = """
                <xsl:stylesheet xmlns:xsl="http://www.w3.org/1999/XSL/Transform" \
                xmlns="http://www.w3.org/2005/xpath-functions" xpath-default-namespace="event-logging:3" \
                version="3.0">
                  <xsl:template match="Event">
                    <map>
                      <number key="StreamId"><xsl:value-of select="@StreamId"/></number>
                      <xsl:variable name="dst" select="EventDetail/Network/*/Destination"/>
                      <map key="Destination">
                        <string key="IPAddress"><xsl:value-of select="$dst/Device/IPAddress"/></string>
                        <map key="Location"><string key="Country"><xsl:value-of \
                select="$dst/Device/Location/Country"/></string></map>
                      </map>
                      <string key="Rule"><xsl:value-of select="EventDetail/Network/*/Rule"/></string>
                    </map>
                  </xsl:template>
                </xsl:stylesheet>""";
        world.world.docs.put("x-old", XsltDoc.builder().uuid("x-old").name("FORTIGATE-Index-V1.0").data(old)
                .description("").version("v0").build());
        final FieldPlan plan = new FieldPlan("elasticsearch", "ecs-fortigate", "@timestamp", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"),
                PlannedField.of("destination.ip", "ip", "EventDetail/Network/*/Destination/Device/IPAddress")),
                List.of(), null, List.of(), List.of(), true, "ecs", List.of(), null, Map.of());
        final Map<String, Double> populated = Map.of("EventDetail/Network/Deny/Destination/Device/Location/Country",
                40.0);
        Map<String, Object> replaced = world.draftTool().replaced("x-old", plan, populated);
        assertThat(replaced.get("xslt")).isEqualTo("FORTIGATE-Index-V1.0");
        assertThat(((Number) replaced.get("fields")).intValue()).isEqualTo(4);
        assertThat(replaced.get("not_in_draft")).isEqualTo(List.of(
                ordered("field", "Destination.Location.Country", "source",
                        "EventDetail/Network/*/Destination/Device/Location/Country", "populated", "40%"),
                ordered("field", "Rule", "source", "EventDetail/Network/*/Rule", "populated", "not in the sample")));
        assertThat(String.valueOf(replaced.get("hint"))).contains("extra_fields");
        // Kept with a plan, the old XSLT's fields are the plan's.
        final FieldPlan kept = FieldPlan.of("elasticsearch", "old", "@timestamp", List.of(PlannedField.of("Rule",
                "keyword", "EventDetail/Network/*/Rule")));
        world.world.docs.put("x-old", XsltDoc.builder().uuid("x-old").name("Old").data("<x/>").version("v0")
                .description(KeptMapping.withMapping("", "index", kept.toJson())).build());
        replaced = world.draftTool().replaced("x-old", plan, populated);
        assertThat(((List<Map<String, Object>>) replaced.get("not_in_draft")).stream().map(m -> m.get("field"))
                .toList()).containsExactly("Rule");
    }

    // --------------------------------------------------------------------------------

    @Test
    @SuppressWarnings("unchecked")
    void aPlanDraftedAgainOnceTheMappingChangedStartsFromTheBuildsLatestPlan() {
        // The translation mapping changed reopens the index plan, and the plan drafted again keeps what the user chose
        // in it.
        final DraftIndexMappingTool tool = toolInBuild();
        translationMapping(Map.of("events", List.of("logon")));
        final Map<String, Integer> before = ordered("EventTime/TimeCreated", 100, "EventSource/Device/HostName",
                100, "EventDetail/TypeId", 100, "EventDetail/Authenticate/User/Id", 100,
                "EventDetail/Authenticate/Outcome/Reason", 50);
        world.populated(before, Map.of());
        final Map<String, Object> first = call(tool, Map.of("backend", "elasticsearch", "index_name", "acme-v1",
                "events_stream_ids", List.of(1), "convention", "ecs", "without_example", true));
        assertThat(first).doesNotContainKey("redrafted");
        // The user renamed the user's field, dropped the host's, and added a namespace of their own.
        final FieldPlan drafted = FieldPlan.fromJson((Map<String, Object>) first.get("plan"));
        final String user = "acme.authenticate.user.id";
        assertThat(field(first, user).get("source")).isEqualTo("EventDetail/Authenticate/User/Id");
        final List<PlannedField> theirs = drafted.fields().stream()
                .filter(f -> !"EventSource/Device/HostName".equals(f.source()))
                .map(f -> f.name().equals(user)
                        ? PlannedField.of("acme.login", "text", f.source())
                        : f)
                .toList();
        world.plans.keepForBuild(IndexingWorld.BUILD, drafted.withFields(theirs)
                .withConvention("ecs", List.of("acme")));
        final int kept = theirs.size();

        // Drafted again over the same mapping: afresh, as before.
        assertThat(call(tool, Map.of("backend", "elasticsearch", "index_name", "acme-v1", "events_stream_ids",
                List.of(1), "convention", "ecs", "without_example", true))).doesNotContainKey("redrafted");
        world.plans.keepForBuild(IndexingWorld.BUILD, drafted.withFields(theirs)
                .withConvention("ecs", List.of("acme")));

        // The mapping changed: the session's id written, the outcome's reason no longer.
        translationMapping(Map.of("events", List.of("logon", "session")));
        final Map<String, Integer> after = ordered("EventTime/TimeCreated", 100, "EventSource/Device/HostName", 100,
                "EventDetail/TypeId", 100, "EventDetail/Authenticate/User/Id", 100,
                "EventDetail/Authenticate/Session/Id", 80);
        world.populated(after, Map.of());
        final Map<String, Object> again = call(tool, Map.of("backend", "elasticsearch", "index_name", "acme-v1",
                "events_stream_ids", List.of(1), "convention", "ecs", "without_example", true));

        final Map<String, Object> said = (Map<String, Object>) again.get("redrafted");
        assertThat(said).as(String.valueOf(again)).isNotNull();
        assertThat(JsonValues.strings(said.get("added"))).singleElement().asString()
                .endsWith(" <- EventDetail/Authenticate/Session/Id");
        assertThat(JsonValues.strings(said.get("removed"))).singleElement().asString()
                .endsWith("/Outcome/Reason");
        assertThat(JsonValues.strings(said.get("still_left_out"))).singleElement().asString()
                .endsWith(" <- EventSource/Device/HostName");
        assertThat(field(again, "acme.login").get("type")).isEqualTo("text");
        // One added, one removed.
        assertThat(fieldNames(again)).hasSize(kept).doesNotContain(user);
        assertThat(JsonValues.strings(((Map<String, Object>) again.get("plan")).get("custom_namespaces")))
                .contains("acme");
    }

    // draft_index_mapping in the build, its records and the translation mapping's digests read.
    private DraftIndexMappingTool toolInBuild() {
        final FeedIndexDecisions feeds = Mockito.mock(FeedIndexDecisions.class);
        Mockito.when(feeds.currentBuild(any())).thenReturn(IndexingWorld.BUILD);
        Mockito.when(feeds.forPlan(any(), any(), any(), any(), any(), any())).thenAnswer(inv ->
                new FeedIndexDecisions.ForPlan(inv.getArgument(4), Map.of()));
        Mockito.when(feeds.forPlan(any(), any(), any(), any(), any(), any(), Mockito.anyBoolean())).thenAnswer(inv ->
                new FeedIndexDecisions.ForPlan(inv.getArgument(4), Map.of()));
        world.plans.setBuilds(world.world::records, world.world::guard);
        world.plans.setInputDigests(() -> new InputDigests(world.world::records, world.world::guard,
                world.world.documentAccess, () -> Mockito.mock(EventsFreshness.class)));
        final DraftIndexMappingTool tool = world.draftTool();
        tool.setFeedIndexes(() -> feeds);
        return tool;
    }

    // The build's translation XSLT, keeping this mapping.
    private void translationMapping(final Map<String, Object> mapping) {
        if (!world.world.docs.containsKey("tx")) {
            world.world.inBuild(IndexingWorld.BUILD, XsltDoc.TYPE, "ACME-Translation", "tx");
        }
        world.world.docs.put("tx", XsltDoc.builder().uuid("tx").name("ACME-Translation").version("v0")
                .description(KeptMapping.withMapping("", KeptMapping.TRANSLATION, Map.of("mapping", mapping)))
                .build());
    }

    // --------------------------------------------------------------------------------
    // Messaging Events
    // --------------------------------------------------------------------------------

    @Test
    void messagingEventsArePlannedFromTheEventLoggingStructure() {
        // An ECS plan of mail and chat Sends must not plan bodies keyword, leave ECS's email fields out for fields of
        // the plan's own, leave EventSource/EventId unindexed, take event.action from two vocabularies, or make
        // organization.id a union of each action's Data.
        final String org = "Data[@Name='OrganizationId']/@Value";
        world.populated(ordered("EventTime/TimeCreated", 100, "EventSource/EventId", 100,
                        "EventSource/User/Id", 100, "EventDetail/TypeId", 100,
                        "EventDetail/Send/Payload/Email/Id", 40, "EventDetail/Send/Payload/Email/Subject", 40,
                        "EventDetail/Send/Payload/Email/Content", 40, "EventDetail/Send/Payload/Chat/Content", 30,
                        "EventDetail/Send/Destination/User/Id", 70, "EventDetail/Authorise/Action", 10,
                        "EventDetail/Authorise/User/Id", 10),
                Map.of("EventDetail/Send/Data", Map.of("OrganizationId", 70.0),
                        "EventDetail/Authorise/Data", Map.of("OrganizationId", 10.0),
                        "EventDetail/View/Data", Map.of("OrganizationId", 20.0)));
        final Map<String, Object> result = draft("stroom-ecs-messaging-v1", Map.of("convention", "ecs",
                "without_example", true), agreeing());
        final Map<String, String> names = names(result);

        assertThat(names).containsEntry("EventSource/EventId", "event.id")
                .containsEntry("EventDetail/Send/Payload/Email/Id", "email.message_id")
                .containsEntry("EventDetail/Send/Payload/Email/Subject", "email.subject")
                .containsKey("EventDetail/TypeId");
        // Per event: its own Action where it has one (an Authorise's), else its TypeId.
        assertThat(field(result, "event.action").get("source")).isEqualTo(FieldPlans.orElse("EventDetail/*/Action",
                "EventDetail/TypeId"));
        assertThat(field(result, "event.code").get("source")).isEqualTo("EventDetail/TypeId");
        // Free text: searchable by word, indexed whatever its length.
        assertThat(names.entrySet()).filteredOn(entry -> entry.getKey().endsWith("/Content"))
                .hasSize(2)
                .allSatisfy(entry -> assertThat(field(result, entry.getValue()).get("type")).isEqualTo("text"));
        // A Data entry of every action, read under any.
        assertThat(String.valueOf(field(result, "organization.id").get("source"))).isEqualTo("EventDetail/*/" + org);
        // Recipients are the target users, never user.*.
        assertThat(names).containsEntry("EventSource/User/Id", "user.name");
        assertThat(names.keySet()).noneMatch(source -> source.contains("Destination")
                                                       && names.get(source).startsWith("user.")
                                                       && !names.get(source).startsWith("user.target."));
    }

    @Test
    void aPlanFeedingTheUserWhoActedFromASendsRecipientsIsRefused() {
        // user.name and user.domain amended to read the Send's Destination users too.
        world.populated(ordered("EventTime/TimeCreated", 100, "EventSource/User/Id", 100, "EventDetail/TypeId", 100,
                "EventDetail/Send/Destination/User/Id", 60, "EventDetail/Send/Payload/Email/Subject", 40), Map.of());
        draft("stroom-ecs-messaging-v1", Map.of("convention", "ecs", "without_example", true), agreeing());

        final String refusal = refused(Map.of("backend", "elasticsearch", "index_name", "stroom-ecs-messaging-v1",
                "changes", Map.of("fields", List.of(ordered("name", "user.name", "type", "keyword", "source",
                        "EventSource/User/Id | EventDetail/Send/Destination/User/Id")))));
        assertThat(refusal).contains("user.name (from EventDetail/Send/Destination/User/Id)", "user.target.*",
                "email.to.address");
        // Drafted with it as an extra field: refused the same (the naming chosen in the form, so not asked again).
        world.memory.chooseNaming(Map.of("convention", "ecs"));
        assertThat(refused(Map.of("backend", "elasticsearch", "index_name", "stroom-ecs-other-v1",
                "events_stream_ids", List.of(1), "convention", "ecs", "without_example", true,
                "extra_fields", List.of(ordered("name", "user.domain", "type", "keyword", "source",
                        "EventDetail/Send/Destination/User/Domain")))))
                .contains("user.domain (from EventDetail/Send/Destination/User/Domain)");
    }

    // --------------------------------------------------------------------------------
    // The plan shown and confirmed
    // --------------------------------------------------------------------------------

    @Test
    void thePlanIsShownWholeOnceAndAnAmendmentOnlyAsWhatItChanged() {
        // Not every draft and amendment returns the whole table to show.
        final Map<String, Object> first = draft(Map.of("convention", "ecs", "without_example", true), agreeing());
        assertThat(first).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(first.get("table"))).startsWith("## Index fields planned for 'firewall-edge-v1'");

        final Map<String, Object> again = draft(Map.of("convention", "ecs", "without_example", true), agreeing());
        assertThat(again).doesNotContainKeys("status", "table");

        final Map<String, Object> amended = call(Map.of("backend", "elasticsearch", "index_name", "firewall-edge-v1",
                "changes", Map.of("fields", List.of(ordered("name", "firewall_edge.alert.kind", "type", "keyword",
                        "source", "EventDetail/Alert/Type"), Map.of("name", "message", "remove", true)))),
                IndexingWorld.noForms());
        assertThat(amended).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(amended.get("table")))
                .startsWith("## Changes to the index fields planned for 'firewall-edge-v1'")
                .contains("`firewall_edge.alert.kind`", "Removed: `message`.")
                .doesNotContain("`@timestamp`");
    }

    @Test
    void aYesTypedInThePlansFormConfirmsItAsEveryFormsYesDoes() {
        draft(Map.of("convention", "ecs", "without_example", true), agreeing());
        final Map<String, Object> confirm = ordered("backend", "elasticsearch", "index_name", "firewall-edge-v1",
                "confirm", true);

        final Map<String, Object> accepted = call(confirm, world.forms(question -> question.startsWith("Index plan")
                ? Map.of("amendments", "Go ahead")
                : Map.of("value", true)));

        assertThat(accepted).containsEntry("status", "confirmed");
    }

    @Test
    void thePlanIsConfirmedInItsOwnFormAndAmendmentsComeBackToTheAgent() {
        // The plan's own form before create_index_doc, replacing the agent's own questions.
        draft(Map.of("convention", "ecs", "without_example", true), agreeing());
        final Map<String, Object> confirm = ordered("backend", "elasticsearch", "index_name", "firewall-edge-v1",
                "confirm", true);

        final Map<String, Object> amended = call(confirm, world.forms(question -> question.startsWith("Index plan")
                ? Map.of("amendments", "Drop message")
                : Map.of("value", true)));
        assertThat(amended).containsEntry("status", "amended").containsEntry("amendments", "Drop message");
        // The amendments box's example names a field of this plan (not, as the catalogue's could, an event type no
        // table showed).
        final String placeholder = String.valueOf(((Map<?, ?>) ((Map<?, ?>) world.forms.getLast().get("properties"))
                .get("amendments" + Consent.TYPED_SUFFIX)).get("x-stroom-placeholder"));
        assertThat(placeholder).startsWith("Drop '").endsWith("' (your changes)");
        assertThat(world.plans.drafted().get("firewall-edge-v1").fields()).extracting(PlannedField::name)
                .contains(placeholder.substring("Drop '".length(), placeholder.indexOf("' (")));
        assertThat(String.valueOf(amended.get("hint"))).contains("changes=", "confirm=true");
        assertThat(world.plans.confirmed(IndexingWorld.BUILD, world.plans.drafted().get("firewall-edge-v1")))
                .isFalse();

        final Map<String, Object> accepted = call(confirm, world.forms(question -> question.startsWith("Index plan")
                ? Map.of()
                : Map.of("value", true)));
        assertThat(accepted).containsEntry("status", "confirmed");
        assertThat(((Map<?, ?>) accepted.get("next")).get("tool")).isEqualTo(ToolName.CREATE_INDEX_DOC.id());
        assertThat(world.asked).anyMatch(question -> question.startsWith("Index plan for 'firewall-edge-v1'"));
        assertThat(world.plans.confirmed(null, world.plans.drafted().get("firewall-edge-v1"))).isTrue();
        // Asked again: said to be confirmed, no form.
        final int forms = world.asked.size();
        assertThat(call(confirm, agreeing())).containsEntry("status", "confirmed");
        assertThat(world.asked).hasSize(forms);
    }

    @Test
    void inTheChatADraftWithNothingToActOnFirstShowsThePlanAndAsksItsFormAtOnce() {
        // The draft is put to the user in the same call, its table right above its form, where nothing in it is the
        // agent's to act on first.
        final ChatTableUser user = ChatTableUser.suggesting();

        final ToolResult result = user.run(BuildToolCalls.call(ToolName.DRAFT_INDEX_MAPPING.id(),
                ToolJson.dumps(ordered(
                        "backend", "lucene", "index_name", "firewall-edge-v1", "events_stream_ids", List.of(1),
                        "convention", "stroom-flat"))), world.draftTool()::execute, user::context);

        assertThat(result.text()).startsWith("{").doesNotContain("needs_showing");
        assertThat(BuildToolCalls.json(result.text())).containsEntry("status", "confirmed");
        // The plan's table, its form's details under it (one message), right above its own form.
        assertThat(user.chat()).filteredOn(said -> said.startsWith(ChatTableUser.TABLE)).containsExactly(
                ChatTableUser.TABLE + "### Index fields planned for 'firewall-edge-v1'");
        assertThat(user.tables()).singleElement().asString().contains("- **Index:** firewall-edge-v1");
        assertThat(user.chat().getLast()).startsWith(ChatTableUser.FORM + "Index plan for 'firewall-edge-v1'");
        assertThat(user.chat().get(user.chat().size() - 2)).startsWith(ChatTableUser.TABLE);
        assertThat(world.plans.confirmed(null, world.plans.drafted().get("firewall-edge-v1"))).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void inTheChatADraftWithSomethingToActOnFirstGoesBackToTheAgent() {
        // A field none of the Events read has: the agent is told of it before the plan is put to the user, as what
        // the plan does, not as a question for the user.
        final String source = "EventDetail/Alert/Data[@Name='Ticket']/@Value";
        final ChatTableUser user = ChatTableUser.suggesting();

        final ToolResult result = user.run(BuildToolCalls.call(ToolName.DRAFT_INDEX_MAPPING.id(),
                ToolJson.dumps(ordered(
                "backend", "elasticsearch", "index_name", "ecs-firewall-v1", "events_stream_ids", List.of(1),
                "convention", "ecs", "without_example", true, "extra_fields", List.of(ordered("name", "acme.ticket",
                        "type", "keyword", "source", source))))), world.draftTool()::execute, user::context);
        assertThat(result.text()).startsWith("{");
        final Map<String, Object> drafted = BuildToolCalls.json(result.text());

        assertThat(drafted).containsEntry("status", "needs_showing").containsKey("fields_not_in_sample");
        assertThat((List<String>) drafted.get("fields_not_in_sample")).contains("acme.ticket <- " + source);
        assertNoAskOfItsOwn((String) drafted.get("hint"));
        assertThat(user.chat()).noneMatch(said -> said.startsWith(ChatTableUser.TABLE + "## Index fields"))
                .noneMatch(said -> said.startsWith(ChatTableUser.FORM + "Index plan"));
    }

    @Test
    void inTheChatConfirmShowsThePlanWholeRightAboveItsFormInTheSameCall() {
        // However lately the plan was shown, confirm=true shows it whole in the chat and asks its form at once, the
        // call made again with the answer as the chat makes it (an agent given a table to show can end its turn
        // before calling again for its form).
        draft(Map.of("convention", "ecs", "without_example", true), agreeing());
        final ChatTableUser user = ChatTableUser.answering(Map.of());

        final ToolResult result = user.run(BuildToolCalls.call(ToolName.DRAFT_INDEX_MAPPING.id(),
                ToolJson.dumps(ordered(
                        "backend", "elasticsearch", "index_name", "firewall-edge-v1", "confirm", true))),
                world.draftTool()::execute, user::context);

        assertThat(BuildToolCalls.json(result.text())).containsEntry("status", "confirmed");
        // The plan, its form's details under it (one message), its form.
        assertThat(user.chat()).hasSize(2);
        assertThat(user.chat().getFirst()).isEqualTo(ChatTableUser.TABLE
                                                     + "### Index fields planned for 'firewall-edge-v1'");
        assertThat(user.tables().getFirst()).contains("- **Index:** firewall-edge-v1");
        assertThat(user.forms()).singleElement().asString().startsWith("Index plan for 'firewall-edge-v1'");
        assertThat(world.plans.confirmed(null, world.plans.drafted().get("firewall-edge-v1"))).isTrue();
    }

    @Test
    void aPlanShownLongAgoIsShownWholeAgainBeforeItsForm() {
        // The intended behaviour, kept: a plan the user was shown long ago is shown whole again right before its
        // form (as catalogue_event_types does a set).
        draft(Map.of("convention", "ecs", "without_example", true), agreeing());
        world.now.addAndGet(IndexPlans.SHOWN_FRESH_MS + 1_000L);
        final int forms = world.asked.size();

        final Map<String, Object> again = call(ordered("backend", "elasticsearch", "index_name", "firewall-edge-v1",
                "confirm", true), agreeing());

        assertThat(again).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(again.get("table"))).startsWith("## Index fields planned for 'firewall-edge-v1'");
        assertThat(world.asked).hasSize(forms);
    }

    @Test
    void overMcpAPlanShownAgainStopsOnceItsFormsDetailsWithItThenAsksItsForm() {
        // One stop, as the catalogue's sets have: the plan shown again with its form's details, the call made again
        // asks the form, not stopping again for the details.
        draft(Map.of("convention", "ecs", "without_example", true), agreeing());
        world.now.addAndGet(IndexPlans.SHOWN_FRESH_MS + 1_000L);
        final int forms = world.asked.size();
        final ToolCallContext context = agreeing();
        final String arguments = ToolJson.dumps(ordered("backend", "elasticsearch", "index_name", "firewall-edge-v1",
                "confirm", true));

        final Map<String, Object> first = ShownFirst.once(world.draftTool(),
                BuildToolCalls.mcpCall(ToolName.DRAFT_INDEX_MAPPING.id(), arguments), context);
        final Map<String, Object> again = ShownFirst.once(world.draftTool(),
                BuildToolCalls.mcpCall(ToolName.DRAFT_INDEX_MAPPING.id(), arguments), context);

        assertThat(again).as("asked at once, not stopped again").containsEntry("status", "confirmed");
        assertThat(first).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(first.get("table"))).startsWith("## Index fields planned for 'firewall-edge-v1'")
                .contains("- **Index:** firewall-edge-v1");
        assertThat(world.asked).hasSize(forms + 1);
    }

    @Test
    void overMcpADraftMadeAgainWithAUserAnswerAddedAsksItsFormNotShowingItsDetailsAgain() {
        // The no-example form's details shown first; the call made again with user_answer added (ignored where a
        // form asks) still asks the form, not stopping to show them again and again.
        final ToolCallContext context = agreeing();
        final Map<String, Object> arguments = ordered("backend", "elasticsearch", "index_name", "firewall-edge-v1",
                "events_stream_ids", List.of(1), "convention", "ecs", "without_example", true);
        final Map<String, Object> answered = new LinkedHashMap<>(arguments);
        answered.put("user_answer", "yes");

        final Map<String, Object> first = ShownFirst.once(world.draftTool(),
                BuildToolCalls.mcpCall(ToolName.DRAFT_INDEX_MAPPING.id(), ToolJson.dumps(answered)), context);
        assertThat(first).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(first.get("table"))).contains("built from Elasticsearch defaults");
        // The call to make again doesn't repeat the answer.
        assertThat(String.valueOf(((Map<?, ?>) first.get("next")).get("arguments"))).doesNotContain("user_answer");
        assertThat(world.asked).isEmpty();

        // Made again with the answer added or dropped: the form is asked.
        ShownFirst.once(world.draftTool(), BuildToolCalls.mcpCall(ToolName.DRAFT_INDEX_MAPPING.id(),
                ToolJson.dumps(arguments)), context);
        assertThat(world.asked).as("the form asked, not its details shown again").singleElement().asString()
                .contains("without an example index template");
    }

    @Test
    void aUserAnswerGivenWhereAFormAsksTheUserIsRefusedWithNoFormAsked() {
        // Ignored, it made each call differ from the one whose plan was shown, so the plan was shown again and again
        // and its form never asked.
        draft(Map.of("convention", "ecs", "without_example", true), agreeing());
        final int forms = world.asked.size();

        final ToolResult result = ShownFirst.execute(world.draftTool(),
                BuildToolCalls.mcpCall(ToolName.DRAFT_INDEX_MAPPING.id(), ToolJson.dumps(ordered("backend",
                        "elasticsearch", "index_name", "firewall-edge-v1", "confirm", true, "user_answer",
                        "Accept the plan"))), agreeing());
        assertThat(result.isError()).as(result.text()).isTrue();
        final String refusal = result.text();

        assertThat(refusal).contains("Not confirmed: user_answer is only for a reply that said to ask in the chat",
                "call draft_index_mapping index_name=firewall-edge-v1 confirm=true without user_answer");
        assertThat(world.asked).hasSize(forms);
        assertThat(world.plans.confirmed(IndexingWorld.BUILD, world.plans.drafted().get("firewall-edge-v1")))
                .isFalse();
    }

    @Test
    void aPlanShownAgainForTakingTooLongSaysWhy() {
        // Otherwise the same table shown again and again is taken by the agent for forms not round-tripping in its
        // client. There is no fallback, only the reason said.
        draft(Map.of("convention", "ecs", "without_example", true), agreeing());
        world.now.addAndGet(4 * 60_000L + 10_000L);
        final int forms = world.asked.size();

        final Map<String, Object> again = overMcp(ordered("backend", "elasticsearch", "index_name",
                "firewall-edge-v1", "confirm", true), agreeing());

        assertThat(again).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(again.get("hint"))).startsWith("Shown again: 4 min 10 s passed since it was "
                                                                 + "shown, more than 90 s; show it and call "
                                                                 + "draft_index_mapping index_name=firewall-edge-v1 "
                                                                 + "confirm=true straight after, in the same turn. "
                                                                 + "Show the user the plan's fields");
        assertThat(world.asked).hasSize(forms);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aChangedPlanShownAgainIsNotSaidToBeShownAgain() {
        final FieldPlan drafted = FieldPlan.fromJson((Map<String, Object>) draft(Map.of("convention", "ecs",
                "without_example", true), agreeing()).get("plan"));
        world.now.addAndGet(5 * 60_000L);
        // Changed since it was shown (kept, not shown): shown whole as a new table, not as one shown again.
        world.plans.reply(drafted.withFields(drafted.fields().subList(1, drafted.fields().size())), Map.of());

        final Map<String, Object> changed = overMcp(ordered("backend", "elasticsearch", "index_name",
                "firewall-edge-v1", "confirm", true), agreeing());

        assertThat(changed).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(changed.get("hint"))).doesNotContain("Shown again")
                .startsWith("Show the user the plan's fields");
    }

    @Test
    void withoutFormsTheAgentAsksInTheChatAndPassesTheUsersAnswer() {
        draft(Map.of("convention", "ecs", "without_example", true), agreeing());
        final Map<String, Object> confirm = ordered("backend", "elasticsearch", "index_name", "firewall-edge-v1",
                "confirm", true, "user_answer", "true");

        // 'true' before the agent was told to ask is its own wish to go on: asked in the chat.
        final Map<String, Object> asked = call(confirm, IndexingWorld.noForms());
        assertThat(asked).containsEntry("status", "needs_user");
        assertThat(String.valueOf(asked.get("hint"))).contains("Ask the user in the chat", "user_answer=");

        assertThat(call(confirm, IndexingWorld.noForms())).containsEntry("status", "confirmed");
        // No plan for the index: refused.
        assertThat(refused(ordered("backend", "elasticsearch", "index_name", "nope", "confirm", true)))
                .contains("No plan for index 'nope' to confirm");
    }

    // --------------------------------------------------------------------------------
    // A new index name for the plan
    // --------------------------------------------------------------------------------

    @Test
    @SuppressWarnings("unchecked")
    void aNewIndexNameKeepsTheBuildsPlanWithItsChangesAndItsConfirmation() {
        // The plan amended and confirmed, then drafted under the index name the user chose, keeps its changes and its
        // confirmation (rather than coming back fresh without the fields added, to be added and confirmed again): no
        // confirmation again for the name alone.
        final DraftIndexMappingTool tool = toolInBuild();
        final Map<String, Object> drafted = ordered("backend", "elasticsearch", "index_name", "firewall-edge-v1",
                "events_stream_ids", List.of(1), "convention", "ecs", "without_example", true);
        call(tool, drafted);
        call(tool, ordered("backend", "elasticsearch", "index_name", "firewall-edge-v1", "changes",
                Map.of("fields", List.of(ordered("name", "firewall_edge.alert.kind", "type", "keyword",
                        "source", "EventDetail/Alert/Type")))));
        assertThat(call(tool, ordered("backend", "elasticsearch", "index_name", "firewall-edge-v1", "confirm", true)))
                .containsEntry("status", "confirmed");
        final int forms = world.asked.size();

        final Map<String, Object> renamedArgs = new LinkedHashMap<>(drafted);
        renamedArgs.put("index_name", "stroom-firewall-edge-v1");
        final Map<String, Object> renamed = call(tool, renamedArgs);

        assertThat(fieldNames(renamed)).contains("firewall_edge.alert.kind");
        assertThat(((Map<String, Object>) renamed.get("plan")).get("index_name")).isEqualTo("stroom-firewall-edge-v1");
        assertThat((Map<String, Object>) renamed.get("renamed_from")).containsEntry("index", "firewall-edge-v1");
        // Shown before under the old name: not shown again.
        assertThat(renamed).doesNotContainKeys("status", "table");
        assertThat(String.valueOf(renamed.get("hint"))).contains("confirmed", ToolName.CREATE_INDEX_DOC.id());
        final FieldPlan plan = world.plans.drafted().get("stroom-firewall-edge-v1");
        assertThat(world.plans.latest(IndexingWorld.BUILD, "stroom-firewall-edge-v1")).contains(plan);
        assertThat(world.plans.confirmed(IndexingWorld.BUILD, plan)).isTrue();
        // Put to the user again: confirmed already, no form.
        assertThat(call(tool, ordered("backend", "elasticsearch", "index_name", "stroom-firewall-edge-v1",
                "confirm", true))).containsEntry("status", "confirmed");
        assertThat(world.asked).hasSize(forms);
    }

    @Test
    void aNewIndexNameForAPlanNotYetConfirmedKeepsItsChangesAndIsPutToTheUserAsUsual() {
        draft(Map.of("convention", "ecs", "without_example", true), agreeing());
        call(Map.of("backend", "elasticsearch", "index_name", "firewall-edge-v1", "changes",
                Map.of("fields", List.of(ordered("name", "firewall_edge.alert.kind", "type", "keyword",
                        "source", "EventDetail/Alert/Type")))), IndexingWorld.noForms());

        final Map<String, Object> renamed = draft("stroom-firewall-edge-v1",
                Map.of("convention", "ecs", "without_example", true), agreeing());

        assertThat(fieldNames(renamed)).contains("firewall_edge.alert.kind");
        assertThat(String.valueOf(renamed.get("hint"))).contains("confirm=true");
        assertThat(world.plans.confirmed(null, world.plans.drafted().get("stroom-firewall-edge-v1"))).isFalse();
        final int forms = world.asked.size();
        assertThat(call(ordered("backend", "elasticsearch", "index_name", "stroom-firewall-edge-v1", "confirm", true),
                agreeing())).containsEntry("status", "confirmed");
        assertThat(world.asked).hasSize(forms + 1);
        assertThat(world.asked.getLast()).startsWith("Index plan for 'stroom-firewall-edge-v1'");
    }

    @Test
    void aNewIndexNameIsDraftedAfreshWhereTheStreamsBackendConventionOrDraftInputsDiffer() {
        draft(Map.of("convention", "ecs", "without_example", true), agreeing());
        call(Map.of("backend", "elasticsearch", "index_name", "firewall-edge-v1", "changes",
                Map.of("fields", List.of(ordered("name", "firewall_edge.alert.kind", "type", "keyword",
                        "source", "EventDetail/Alert/Type")))), IndexingWorld.noForms());
        final String added = "firewall_edge.alert.kind";

        // Other streams.
        final Map<String, Object> others = draft("other-streams-v1", Map.of("convention", "ecs", "without_example",
                true, "events_stream_ids", List.of(1, 9)), agreeing());
        assertThat(fieldNames(others)).doesNotContain(added);
        assertThat(others).doesNotContainKey("renamed_from");
        // Another convention.
        assertThat(fieldNames(draft("flat-v1", Map.of("convention", "stroom-flat", "without_example", true),
                agreeing()))).doesNotContain(added);
        // Another backend.
        assertThat(fieldNames(draft("lucene-v1", Map.of("backend", "lucene", "convention", "ecs",
                "without_example", true), agreeing()))).doesNotContain(added);
        // An input that shapes the draft (fields of the agent's own).
        final Map<String, Object> extra = draft("extra-v1", Map.of("convention", "ecs", "without_example", true,
                "extra_fields", List.of(ordered("name", "firewall_edge.severity", "type", "keyword", "source",
                        "EventDetail/Alert/Severity"))), agreeing());
        assertThat(fieldNames(extra)).contains("firewall_edge.severity").doesNotContain(added);
        assertThat(extra).doesNotContainKey("renamed_from");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aFlatExamplesNamesArePairedByMeaningAndItsTimeFieldFollowed() {
        // Its UserId must not be taken by the recipient (whose trailing elements, User/Id, it also is), nor its object
        // fields be said not to be in the sample when the sample has senders and recipients.
        world.populated(MAIL, Map.of());

        final Map<String, Object> result = draft("mail-v1", Map.of("example_template", FLAT), IndexingWorld.noForms());

        assertThat(names(result)).containsEntry("EventSource/User/Id", "UserId")
                .containsEntry("EventSource/Client/IPAddress", "SourceIp")
                .containsEntry("EventTime/TimeCreated", "EventTime")
                .containsEntry("EventDetail/Send/Source/User/Id", "Email.Sender.Id")
                .containsEntry(RECIPIENT + "/Id", "Email.Recipient.Id")
                .containsEntry(RECIPIENT + "/Domain", "Email.Recipient.Domain");
        assertThat(fieldNames(result)).doesNotContain("@timestamp").doesNotHaveDuplicates();
        assertThat(((Map<String, Object>) result.get("plan")).get("time_field")).isEqualTo("EventTime");
        final List<String> notes = (List<String>) result.get("from_example");
        assertThat(notes).noneMatch(note -> note.contains("not in this source's sample"))
                .anyMatch(note -> note.startsWith("paired by meaning") && note.contains("Email.Recipient.Id <- "
                                                                                       + RECIPIENT + "/Id"));
        // The preview is the example's: no ecs@mappings, its keyword style and settings, its objects.
        final Map<String, Object> body = (Map<String, Object>) ((Map<String, Object>) result.get("rendered"))
                .get("body");
        assertThat(body).doesNotContainKey("composed_of").doesNotContainKey("data_stream")
                .containsEntry("priority", 150);
        final Map<String, Map<String, Object>> mapped = TemplateMappings.readMappingFields(body);
        assertThat(mapped.get("Email.Recipient")).containsEntry("type", "object");
        assertThat(mapped.get("Email.Recipient.Id")).containsEntry("ignore_above", 256);
        assertThat(mapped.get("HostName")).containsEntry("ignore_above", 256);
        assertThat(mapped).doesNotContainKey("Email.Recipient.Id.keyword");
        // Written nested, as the example maps them.
        final String xslt = FieldPlan.fromJson((Map<String, Object>) result.get("plan")).xslt();
        assertThat(xslt).contains("<map key=\"Email\">", "<map key=\"Recipient\">");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aPathTheExampleHasNoFieldForIsNamedUnderThePrefixItsPairedNamesGive() {
        // The translation wrote the addresses to the users' EmailAddress: the example's Email.Recipient.Domain,
        // paired with the recipient's Domain, says the recipient is Email.Recipient, so the recipient's address is
        // Email.Recipient.EmailAddress, not a Send.Destination.User name unlike the example.
        final Map<String, Integer> mail = new LinkedHashMap<>(MAIL);
        mail.remove(RECIPIENT + "/Id");
        mail.put(RECIPIENT + "/EmailAddress", 100);
        mail.put("EventDetail/Send/Source/User/EmailAddress", 100);
        world.populated(mail, Map.of());

        final Map<String, Object> result = draft("mail-v1", Map.of("example_template", FLAT), IndexingWorld.noForms());

        assertThat(names(result)).containsEntry(RECIPIENT + "/Domain", "Email.Recipient.Domain")
                .containsEntry("EventDetail/Send/Source/User/Id", "Email.Sender.Id")
                .containsEntry(RECIPIENT + "/EmailAddress", "Email.Recipient.EmailAddress")
                .containsEntry("EventDetail/Send/Source/User/EmailAddress", "Email.Sender.EmailAddress");
        assertThat(fieldNames(result)).doesNotHaveDuplicates()
                .noneMatch(name -> name.startsWith("Send.Destination.User") || name.startsWith("Send.Source.User"));
        final List<String> notes = (List<String>) result.get("from_example");
        assertThat(notes).anyMatch(note -> note.startsWith("not in the example, named under the prefix")
                                           && note.contains("Email.Recipient.EmailAddress"))
                .noneMatch(note -> note.startsWith("named unlike the example"))
                // The example's name with no data in this source is still said.
                .anyMatch(note -> note.startsWith("the example's names not paired with a path")
                                  && note.contains("Email.Recipient.Id"));
        final Map<String, Object> body = (Map<String, Object>) ((Map<String, Object>) result.get("rendered"))
                .get("body");
        assertThat(TemplateMappings.readMappingFields(body).get("Email.Recipient.EmailAddress"))
                .containsEntry("type", "keyword").containsEntry("ignore_above", 256);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aPlanFromAFlatExampleIsNotAnEcsPlanNorADataStreams() {
        // Otherwise create_index_doc offers a stroom-ecs- index name, the ECS check flags the example's own names
        // (Action, Email) as un-ECS, and the plan is told a data stream needs @timestamp the example doesn't map.
        world.populated(MAIL, Map.of());

        final Map<String, Object> drafted = draft("mail-v1", Map.of("example_template", FLAT),
                IndexingWorld.noForms());
        assertThat((Map<String, Object>) drafted.get("plan")).doesNotContainKey("convention");
        assertThat(drafted).doesNotContainKey("ecs_check");
        assertThat((List<String>) drafted.get("problems")).noneMatch(problem -> problem.contains("@timestamp"));

        final Map<String, Object> amended = draft("mail-v1", Map.of("changes", Map.of("fields", List.of(
                ordered("name", "Action", "type", "keyword", "source", "EventDetail/TypeId")))),
                IndexingWorld.noForms());
        assertThat((Map<String, Object>) amended.get("plan")).doesNotContainKey("convention");
        assertThat(amended).doesNotContainKey("ecs_check");
        assertThat((List<String>) amended.get("problems")).noneMatch(problem -> problem.contains("@timestamp"));
        assertThat(ConventionalIndexNames.proposal("mail-v1", FieldPlan.fromJson((Map<String, Object>) amended
                .get("plan")).convention())).isEmpty();
    }

    @Test
    void anExampleFieldTheAgentGivesTakesOverThePathItReads() {
        // Otherwise the tool's own field for the path stays beside it (ClientIPAddress and the agent's SourceIp both
        // reading the client's address), and the path is indexed twice.
        world.populated(MAIL, Map.of());

        final Map<String, Object> result = draft("mail-v1", Map.of("example_template", FLAT, "extra_fields", List.of(
                ordered("name", "ClientAddress", "type", "ip", "source", "EventSource/Client/IPAddress"),
                ordered("name", "Email.To.Id", "type", "keyword", "source", RECIPIENT + "/Id"))),
                IndexingWorld.noForms());

        final Map<String, String> names = names(result);
        assertThat(names).containsEntry("EventSource/Client/IPAddress", "ClientAddress")
                .containsEntry(RECIPIENT + "/Id", "Email.To.Id");
        assertThat(fieldNames(result)).doesNotContain("SourceIp", "Email.Recipient.Id").doesNotHaveDuplicates();
        assertThat(sources(result)).doesNotHaveDuplicates();
    }

    @Test
    @SuppressWarnings("unchecked")
    void aChangeToAPlanFromAnExampleTakesOverThePathItReadsTypedAsTheExampleTypesIt() {
        world.populated(MAIL, Map.of());
        draft("mail-v1", Map.of("example_template", FLAT), IndexingWorld.noForms());

        // The user's UserId is the submitting account, the sender: it takes the sender's path over from
        // Email.Sender.Id; SourceIp given as a keyword stays the ip the example maps.
        final Map<String, Object> amended = draft("mail-v1", Map.of("changes", Map.of("fields", List.of(
                ordered("name", "UserId", "type", "keyword", "source", "EventDetail/Send/Source/User/Id"),
                ordered("name", "SourceIp", "type", "keyword", "source", "EventSource/Client/IPAddress")))),
                IndexingWorld.noForms());

        assertThat(names(amended)).containsEntry("EventDetail/Send/Source/User/Id", "UserId")
                .containsEntry("EventSource/Client/IPAddress", "SourceIp")
                .containsEntry(RECIPIENT + "/Id", "Email.Recipient.Id");
        assertThat(fieldNames(amended)).doesNotContain("Email.Sender.Id");
        assertThat(sources(amended)).doesNotHaveDuplicates();
        assertThat(((List<Map<String, Object>>) ((Map<String, Object>) amended.get("plan")).get("fields")))
                .filteredOn(field -> "SourceIp".equals(field.get("name")))
                .extracting(field -> field.get("type"))
                .containsExactly("ip");
        assertThat((List<String>) amended.get("draft_notes")).anyMatch(note -> note.startsWith(
                "'UserId' takes over EventDetail/Send/Source/User/Id from "));
        final Map<String, Object> body = (Map<String, Object>) ((Map<String, Object>) amended.get("rendered"))
                .get("body");
        assertThat(body).doesNotContainKey("composed_of");
        assertThat(TemplateMappings.readMappingFields(body).get("Email.Recipient")).containsEntry("type", "object");
    }

    // A plan's hint states what the plan does with each finding and leaves changes to the Index plan form: none of it
    // tells the agent to ask the user (the agent made a form of its own of one question per finding, beside the plan's
    // form).
    private static void assertNoAskOfItsOwn(final String hint) {
        assertThat(hint).contains("Don't ask the user about each", "Don't go through them with the user");
        assertThat(hint.replace("Don't ask the user", "").replace("don't ask them yourself", ""))
                .doesNotContainIgnoringCase("ask the user")
                .doesNotContainIgnoringCase("with the user;");
    }

    private Map<String, Object> draft(final Map<String, Object> arguments, final ToolCallContext context) {
        return draft("firewall-edge-v1", arguments, context);
    }

    private Map<String, Object> draft(final String indexName,
                                      final Map<String, Object> arguments,
                                      final ToolCallContext context) {
        final Map<String, Object> all = new LinkedHashMap<>();
        all.put("backend", "elasticsearch");
        all.put("index_name", indexName);
        all.put("events_stream_ids", List.of(1));
        all.putAll(arguments);
        return call(all, context);
    }

    // Drafted from Events holding a recipient's Id only, then the Domain added by changes=: the group's fields as
    // drafting from Events holding both plans them, and the amendment says so.
    @SuppressWarnings("unchecked")
    private void assertAmendedAsDrafted(final String backend, final String convention) {
        final DraftIndexMappingTool tool = toolReadingGroups();
        final Map<String, Integer> both = ordered("EventTime/TimeCreated", 100, "EventSource/System/Name", 100,
                "EventSource/Device/HostName", 100, "EventDetail/TypeId", 100, "EventDetail/Send/Source/User/Id", 100,
                RECIPIENT + "/Id", 100, RECIPIENT + "/Domain", 100);
        world.populated(both, Map.of());
        final Map<String, Object> drafted = call(tool, Map.of("backend", backend, "index_name", "mail-v2",
                "events_stream_ids", List.of(1), "convention", convention, "without_example", true));
        final List<PlannedField> expected = recipientFields(drafted);
        assertThat(expected).hasSizeGreaterThanOrEqualTo(1);
        final Map<String, Integer> idOnly = new LinkedHashMap<>(both);
        idOnly.remove(RECIPIENT + "/Domain");
        world.populated(idOnly, Map.of());
        // Other Events (another stream): from the same, the plan drafted for mail-v2 would be carried over.
        final Map<String, Object> first = call(tool, Map.of("backend", backend, "index_name", "mail-v1",
                "events_stream_ids", List.of(9), "convention", convention, "without_example", true));
        assertThat(recipientFields(first)).extracting(PlannedField::source).containsExactly(RECIPIENT + "/Id");

        final Map<String, Object> amended = call(tool, Map.of("backend", backend, "index_name", "mail-v1",
                "changes", Map.of("fields", List.of(ordered("name", domainName(expected), "type", "keyword",
                        "source", RECIPIENT + "/Domain")))));

        assertThat(recipientFields(amended)).isEqualTo(expected);
        assertThat((List<String>) amended.get("draft_notes")).singleElement().asString()
                .contains(RECIPIENT, "each recipient");
        if (FieldPlan.ELASTICSEARCH.equals(backend)) {
            assertThat(expected).singleElement().satisfies(object -> {
                assertThat(object.type()).isEqualTo(PlannedField.OBJECT);
                assertThat(object.items()).extracting(PlannedField::source).containsExactly("Domain", "Id");
            });
        } else {
            assertThat(expected).hasSize(2).allSatisfy(field -> assertThat(field.description())
                    .contains("the pairing of an item's values is lost"));
        }
        // Amended again with nothing of the group's: planned as it was, nothing said.
        final Map<String, Object> again = call(tool, Map.of("backend", backend, "index_name", "mail-v1",
                "changes", Map.of("drop_when", List.of())));
        assertThat(recipientFields(again)).isEqualTo(expected);
        assertThat(again).doesNotContainKey("draft_notes");
    }

    // draft_index_mapping reading, as the mapping kept with the translation that wrote the Events, a group writing
    // each recipient of a split list as one Destination/User with its own Id and Domain.
    private DraftIndexMappingTool toolReadingGroups() {
        final List<FieldGroup.Leaf> leaves = FieldGroup.leaves(List.of(FieldMapping.fromJson(BuildToolCalls.json("""
                {"path": "EventDetail/Send/Destination/User", "for_each": {"split": "recipients", "on": ","},
                 "as": "recipient",
                 "fields": [{"path": "Id", "item": true, "transform": "strip_domain"},
                            {"path": "Domain", "item": true, "transform": "domain"}]}"""))));
        final IndexingInputs inputs = Mockito.spy(world.inputs);
        Mockito.doReturn(leaves).when(inputs).translationFields(anyList(), anyList());
        return new DraftIndexMappingTool(world.knowledge, world.conventionsTool(), inputs, world.plans,
                world.examples, world.memory, world.processing.feeds.consent, world.processing.feeds.streamReader,
                world.pipelineIndex, world.world.pipelineShapes, world.world.documentAccess,
                new SiblingSharedCalls(world.pipelineTemplates));
    }

    private Map<String, Object> call(final DraftIndexMappingTool tool, final Map<String, Object> arguments) {
        final ToolResult result = ShownFirst.execute(tool, BuildToolCalls.call(ToolName.DRAFT_INDEX_MAPPING.id(),
                ToolJson.dumps(arguments)), agreeing());
        assertThat(result.isError()).as(result.text()).isFalse();
        return BuildToolCalls.json(result.text());
    }

    // The plan's fields read from the recipients' group (a field of objects, or fields of values), by name, an
    // object's items by name too: the order a draft and an amendment list them in differs.
    @SuppressWarnings("unchecked")
    private static List<PlannedField> recipientFields(final Map<String, Object> result) {
        return FieldPlan.fromJson((Map<String, Object>) result.get("plan")).fields().stream()
                .filter(field -> field.source() != null && field.source().startsWith(RECIPIENT))
                .map(field -> PlannedField.builder()
                        .name(field.name())
                        .type(field.type())
                        .source(field.source())
                        .description(field.description())
                        .expression(field.expression())
                        .multiple(field.multiple())
                        .items(field.items().stream()
                                .sorted(Comparator.comparing(PlannedField::name))
                                .toList())
                        .distinctBy(field.distinctBy())
                        .build())
                .sorted(Comparator.comparing(PlannedField::name))
                .toList();
    }

    // The name a plan gives the recipient's Domain.
    private static String domainName(final List<PlannedField> fields) {
        for (final PlannedField field : fields) {
            if (field.isObjects()) {
                return field.name() + "." + field.items().stream()
                        .filter(item -> "Domain".equals(item.source()))
                        .findFirst()
                        .orElseThrow()
                        .name();
            }
            if ((RECIPIENT + "/Domain").equals(field.source())) {
                return field.name();
            }
        }
        throw new AssertionError("No Domain in " + fields);
    }

    private Map<String, Object> discovery(final Map<String, Object> discovery) {
        final Map<String, Object> all = new LinkedHashMap<>();
        all.put("backend", "elasticsearch");
        all.put("index_name", "stroom-discovery-acme-v1");
        all.put("events_stream_ids", List.of(7));
        all.put("discovery", discovery);
        return all;
    }

    private Map<String, Object> call(final Map<String, Object> arguments, final ToolCallContext context) {
        final ToolResult result = ShownFirst.execute(world.draftTool(),
                BuildToolCalls.call(ToolName.DRAFT_INDEX_MAPPING.id(),
                ToolJson.dumps(arguments)), context);
        assertThat(result.isError()).as(result.text()).isFalse();
        return BuildToolCalls.json(result.text());
    }

    // As Stroom's /mcp endpoint makes it: a new call id every call.
    private Map<String, Object> overMcp(final Map<String, Object> arguments, final ToolCallContext context) {
        final ToolResult result = ShownFirst.execute(world.draftTool(),
                BuildToolCalls.mcpCall(ToolName.DRAFT_INDEX_MAPPING.id(),
                ToolJson.dumps(arguments)), context);
        assertThat(result.isError()).as(result.text()).isFalse();
        return BuildToolCalls.json(result.text());
    }

    private String refused(final Map<String, Object> arguments) {
        final ToolResult result = ShownFirst.execute(world.draftTool(),
                BuildToolCalls.call(ToolName.DRAFT_INDEX_MAPPING.id(),
                ToolJson.dumps(arguments)), IndexingWorld.noForms());
        assertThat(result.isError()).as(result.text()).isTrue();
        return result.text();
    }

    // An Update event with a structured new value as nested Data: StrongAuthenticationMethod's items, and
    // AdditionalDetails' name/value items, one of whose names differs in each event.
    private static String nestedEvents(final String methodType, final String detail) {
        return "<Events xmlns=\"event-logging:3\"><Event><EventTime><TimeCreated>2026-11-20T08:16:49.863Z"
               + "</TimeCreated></EventTime><EventSource><System><Name>Directory</Name></System></EventSource>"
               + "<EventDetail><TypeId>Update user</TypeId><Update><After><User><Id>ari</Id>"
               + "<Data Name=\"StrongAuthenticationMethod\"><Data Name=\"1\"><Data Name=\"MethodType\" Value=\""
               + methodType + "\"/><Data Name=\"Default\" Value=\"true\"/></Data></Data>"
               + "<Data Name=\"AdditionalDetails\"><Data Name=\"UserType\" Value=\"Member\"/><Data Name=\""
               + detail + "\" Value=\"x\"/><Data Name=\"" + detail + "b\" Value=\"y\"/></Data>"
               + "</User></After></Update></EventDetail></Event></Events>";
    }

    private ToolCallContext agreeing() {
        final Function<String, Map<String, Object>> yes = question -> Map.of("value", true);
        return world.forms(yes);
    }

    private void rawHead(final String text) {
        Mockito.when(world.processing.feeds.streamReader.readHead(anyLong(), anyInt(), anyInt()))
                .thenReturn(new RawHead(text, false, 1));
    }

    @SuppressWarnings("unchecked")
    // Drafted following ECS from Events populating the paths given, the records read being those given.
    private Map<String, Object> draftOutcomes(final Map<String, Integer> population, final String... records) {
        world.populated(population, Map.of());
        Mockito.when(world.processing.feeds.streamReader.readRecords(anyLong(), anyLong(), anyInt(),
                        Mockito.nullable(String.class), anyInt()))
                .thenReturn(new Records(List.of(records), new Fetched("FW", "Events", "", true,
                        (long) records.length, List.of(), List.of())));
        return draft("ecs-firewall-v1", Map.of("convention", "ecs", "without_example", true), agreeing());
    }

    // The mixed sample's Events, summarised and read as the records of its stream.
    private void mixedSample() {
        world.summarised(StreamSummaries.summariseEventRecords(MIXED, 200));
        Mockito.when(world.processing.feeds.streamReader.readRecords(anyLong(), anyLong(), anyInt(),
                        Mockito.nullable(String.class), anyInt()))
                .thenReturn(new Records(MIXED, new Fetched("FW", "Events", "", true, (long) MIXED.size(),
                        List.of(), List.of())));
    }

    @SuppressWarnings("unchecked")
    private static FieldPlan plan(final Map<String, Object> result) {
        return FieldPlan.fromJson((Map<String, Object>) result.get("plan"));
    }

    @SuppressWarnings("unchecked")
    private static List<String> notes(final Map<String, Object> result) {
        return (List<String>) result.getOrDefault("draft_notes", List.of());
    }

    // The values the drafted plan's event.outcome writes for each record, as its indexing XSLT writes them.
    @SuppressWarnings("unchecked")
    private static List<List<String>> outcomes(final Map<String, Object> result, final String... records) {
        return PlannedValues.of(FieldPlan.fromJson((Map<String, Object>) result.get("plan")), List.of(records))
                .written("event.outcome")
                .perEvent();
    }

    // An Event recording the action given as its EventDetail's.
    private static String actionEvent(final String action) {
        return "<Events xmlns=\"event-logging:3\"><Event><EventTime><TimeCreated>2026-10-11T08:00:00.000Z"
               + "</TimeCreated></EventTime><EventDetail>" + action + "</EventDetail></Event></Events>";
    }

    private static String typeIdEvent(final String typeId) {
        return "<Events xmlns=\"event-logging:3\"><Event><EventTime><TimeCreated>2026-10-11T08:00:00.000Z"
               + "</TimeCreated></EventTime><EventSource><User><Id>alice</Id></User></EventSource><EventDetail>"
               + "<TypeId>" + typeId + "</TypeId></EventDetail></Event></Events>";
    }

    private static String timestampField(final Map<String, Object> result) {
        return String.valueOf(((Map<String, Object>) ((Map<String, Object>) result.get("plan")).get("discovery"))
                .get("timestamp_field"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> names(final Map<String, Object> result) {
        final Map<String, String> names = new LinkedHashMap<>();
        for (final Map<String, Object> field : (List<Map<String, Object>>) ((Map<String, Object>) result.get("plan"))
                .get("fields")) {
            names.put(String.valueOf(field.get("source")), String.valueOf(field.get("name")));
        }
        return names;
    }

    @SuppressWarnings("unchecked")
    private static List<String> sources(final Map<String, Object> result) {
        return ((List<Map<String, Object>>) ((Map<String, Object>) result.get("plan")).get("fields")).stream()
                .map(f -> String.valueOf(f.get("source")))
                .toList();
    }

    @SuppressWarnings("unchecked")
    private static List<String> fieldNames(final Map<String, Object> result) {
        return ((List<Map<String, Object>>) ((Map<String, Object>) result.get("plan")).get("fields")).stream()
                .map(f -> String.valueOf(f.get("name")))
                .toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> field(final Map<String, Object> result, final String name) {
        return ((List<Map<String, Object>>) ((Map<String, Object>) result.get("plan")).get("fields")).stream()
                .filter(f -> name.equals(f.get("name")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No field " + name + " in " + result.get("plan")));
    }

    @SuppressWarnings("unchecked")
    private static <V> Map<String, V> ordered(final Object... pairs) {
        final Map<String, V> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put((String) pairs[i], (V) pairs[i + 1]);
        }
        return map;
    }
}
