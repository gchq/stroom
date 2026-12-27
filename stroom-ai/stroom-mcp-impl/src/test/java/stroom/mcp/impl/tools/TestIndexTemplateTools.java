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

import stroom.ai.api.ElasticIndexPresence.Presence;
import stroom.ai.api.ElasticIndexPresence.State;
import stroom.ai.api.ElasticIndexTemplates;
import stroom.ai.api.ElasticIndexTemplates.ComponentTemplate;
import stroom.ai.impl.UserActions;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.StroomLinks;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.indexing.Discovery;
import stroom.ai.impl.tools.indexing.EcsSchema;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.IndexTemplates;
import stroom.ai.impl.tools.indexing.IndexingHelpers;
import stroom.ai.impl.tools.indexing.IndexingHelpers.TemplateTarget;
import stroom.ai.impl.tools.indexing.PlannedField;
import stroom.ai.impl.tools.indexing.TemplateCheck;
import stroom.ai.impl.tools.indexing.TemplateMappings;
import stroom.ai.impl.tools.instructions.AgentInstructions;
import stroom.ai.impl.tools.instructions.InstructionRules.ComponentRule;
import stroom.ai.impl.tools.instructions.InstructionRules.ComponentRules;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.docref.DocRef;
import stroom.mcp.impl.BundledKnowledge;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.security.api.SecurityContext;
import stroom.util.json.JsonUtil;
import stroom.util.shared.UserRef;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

/// propose_index_template and check_index_template: the pipeline's destination and the documents it writes are
/// given; the pipeline itself, its description and the user's confirmations are the in-memory world's.
class TestIndexTemplateTools {

    private static final String COMMIT_QUESTION = "Has the cluster admin committed index template";

    private static final String OUTPUT = """
            <?xml version="1.1"?><array xmlns="http://www.w3.org/2005/xpath-functions">
            <map><number key="StreamId">7</number><number key="EventId">1</number><string key="@timestamp">\
            2026-09-28T10:00:00.000Z</string>
            <string key="user.name">alice</string><string key="source.ip">10.0.0.1</string><boolean \
            key="event.outcome">false</boolean>
            <map key="host"><string key="name">ws01</string></map></map>
            <map><number key="StreamId">7</number><number key="EventId">2</number><string key="@timestamp">\
            2026-09-28T10:05:00.000Z</string>
            <string key="user.name">bob</string><string key="source.ip">unknown</string><boolean \
            key="event.outcome">true</boolean>
            <map key="host"><string key="name">ws02</string></map></map></array>""".strip();
    private static final List<Map<String, Object>> DOCS = TemplateCheck.jsonXmlDocuments(OUTPUT);
    private static final String EXAMPLE = """
            PUT _index_template/ecs-keyfob-v1
            {"index_patterns": ["ecs-keyfob-v1*"], "priority": 300, "composed_of": ["ecs-base", "ecs-source"],
             "template": {"settings": {"index": {"lifecycle": {"name": "logs-90d"}, "number_of_shards": 2}},
                          "aliases": {"keyfob": {}},
                          "mappings": {"dynamic": "strict", "date_detection": false,
                                       "properties": {"user": {"properties": {"name": {"type": "keyword", \
            "ignore_above": 256}}},
                                                      "keyfob": {"properties": {"id": {"type": "keyword"}}}}}}}""";
    private static final List<String> COMPONENTS = List.of("""
            PUT _component_template/ecs-base
            {"template": {"mappings": {"properties": {"@timestamp": {"type": "date"}, "host": {"properties": \
            {"name": {"type": "keyword"}}}}}}}""", ToolJson.dumps(Map.of("component_templates", List.of(Map.of(
            "name", "ecs-source", "component_template", Map.of("template", Map.of("mappings", Map.of("properties",
                    Map.of("source", Map.of("properties", Map.of("ip", Map.of("type", "ip"))))))))))));
    private static final DocRef P1 = ProcessingWorld.P1;

    private final ProcessingWorld world = new ProcessingWorld();
    private final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
    private final IndexingMemory memory = new IndexingMemory(securityContext);
    private final IndexPlans plans = Mockito.mock(IndexPlans.class);
    private final IndexingInputs inputs = Mockito.mock(IndexingInputs.class);
    private final BuildIndexes buildIndexes = Mockito.mock(BuildIndexes.class);
    private final TemplatePipelines pipelines = Mockito.mock(TemplatePipelines.class);
    private final IndexSurveys indexSurveys = Mockito.mock(IndexSurveys.class);
    private final BuildPlan buildPlan = Mockito.mock(BuildPlan.class);
    // Mocks keep nothing; a test that keeps the user's example sets the world's own ([#keepingExamples]).
    private IndexExamples examples = new IndexExamples(Mockito.mock(DocumentAccess.class), null, null, null,
            Mockito.mock(WriteGuard.class), buildPlan, memory, Mockito.mock(DocumentWrites.class));
    private final TemplateReviews reviews = new TemplateReviews(world.feeds.consent, memory, world.pipelineDocs,
            world.world.guard(), world.agreements, world.clusterTemplates);
    private List<Map<String, Object>> documents = DOCS;

    @BeforeEach
    void setUp() {
        user("alice");
        world.pipeline(P1, true, "Indexes Acme.");
        world.elastic(P1.getUuid());
        Mockito.when(plans.given(any(), anyList(), any())).thenAnswer(inv -> inv.getArgument(0));
        Mockito.when(plans.withConvention(any(), any())).thenAnswer(inv -> inv.getArgument(0));
        Mockito.when(plans.ecs()).thenReturn(ecs());
        destination("ecs-acme-v2");
        Mockito.when(pipelines.documents(any(), anyString(), anyList(), anyInt(), anyString())).thenAnswer(inv ->
                new TemplatePipelines.Documents(documents, documents.size(), false));
        Mockito.when(pipelines.componentChoices(any(), anyString(), anyList())).thenReturn(
                new TemplatePipelines.ComponentChoices(List.of(), List.of(), List.of()));
    }

    @Test
    @SuppressWarnings("unchecked")
    void testTheUsersOwnTemplateAlreadyApplyingOnTheClusterIsTakenAsCommittedNotOfferedAgainUnderTheIndexsName() {
        // The user's own template, committed by their cluster admin and read back from the cluster, given by its
        // body alone (as GET _index_template returns it, less its name): it is the template applying to the index,
        // so it is neither agreed again under the index's name nor offered as a request to commit (run, that request
        // clashes with the one applying, at the same priority and patterns).
        final Map<String, Object> onCluster = template(good());
        onCluster.put("priority", 300);
        onCluster.put("composed_of", List.of());
        onCluster.put("template", Map.of("settings", Map.of("index", Map.of("number_of_shards", "1")),
                "mappings", ((Map<String, Object>) onCluster.get("template")).get("mappings")));
        final Map<String, Object> read = new LinkedHashMap<>(onCluster);
        read.put("created_date_millis", 1798079189211L);
        read.put("modified_date_millis", 1798079189211L);
        world.elasticIndexDoc("ecs-acme-v2", "acme-own", ToolJson.dumps(read));
        final Map<String, Object> given = new LinkedHashMap<>(onCluster);
        // Retyped with a number where Elasticsearch returns a string: the same template.
        given.put("template", Map.of("settings", Map.of("index", Map.of("number_of_shards", 1)),
                "mappings", ((Map<String, Object>) onCluster.get("template")).get("mappings")));
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final Map<String, Object> checked = check(args("template", ToolJson.dumps(given)), user);

        assertThat(user.forms()).isEmpty();
        assertThat(checked).containsEntry("compatible", true).containsEntry("committed_template", "acme-own")
                .doesNotContainKey("status").doesNotContainKey("user_actions").doesNotContainKey("dev_tools")
                .doesNotContainKey("agreed");
        assertThat(new ArrayList<>(checked.keySet())).startsWith("on_cluster", "committed_template");
        assertThat(String.valueOf(checked.get("on_cluster"))).isEqualTo("'acme-own' is committed to cluster ES_DEV "
                                                                         + "and applies to 'ecs-acme-v2' (read "
                                                                         + "through Elastic Index 'ecs-acme-v2'): "
                                                                         + "it is the template given");
        assertThat(String.valueOf(checked.get("hint"))).contains("nothing to agree or commit")
                .contains("create_processor_filter with template_committed_by_user=true");
        assertThat(KeptMapping.readAgreedTemplate(description())).isEmpty();

        // Another template (a higher priority) is still the user's to agree, and its request to commit.
        given.put("priority", 500);
        final Map<String, Object> other = check(args("template", ToolJson.dumps(given)));
        assertThat(other).containsEntry("status", "needs_review").doesNotContainKey("committed_template");
        assertThat(String.valueOf(other.get("dev_tools"))).startsWith("PUT _index_template/ecs-acme-v2\n");
    }

    @Test
    void testProposedTemplateTargetsThePipelinesIndexAndLinksToIt() {
        final FieldPlan plan = FieldPlan.of("elasticsearch", "whatever", "@timestamp", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"), PlannedField.of("EventId", "id", "@EventId"),
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                PlannedField.of("user.name", "keyword", "EventSource/User/Id")));
        final Map<String, Object> result = propose(args("plan", plan.toJson()));
        // Without the user's example nothing is built to commit: they are asked for it first.
        assertThat(result).containsEntry("agreed", false).containsEntry("needs", "example_template")
                .doesNotContainKey("dev_tools").containsEntry("index", "ecs-acme-v2")
                .containsEntry("cluster", "ES_DEV")
                .containsEntry("pipeline_link", "https://stroom.example/?action=open-doc&docType=Pipeline"
                                                + "&docUuid=p1");
        @SuppressWarnings("unchecked") final Map<String, Object> rendered = (Map<String, Object>) plan
                .withIndexName("ecs-acme-v2").elasticTemplate("ecs-acme-v2", 200L, true, ecs()).get("body");
        assertThat(rendered.get("index_patterns")).isEqualTo(List.of("ecs-acme-v2"));
        // The plan leaves some written fields unmapped (dynamic false): noted, not blocking.
        assertThat(TemplateCheck.compare(rendered, DOCS, "ecs-acme-v2", ecs()).get("compatible")).isEqualTo(true);
    }

    @Test
    void testWithoutAnExampleTheUserIsAskedInAFormWhetherTheyHaveOne() {
        // Asked in prose "until the user says they have none", the turn would end on the question.
        final FieldPlan plan = FieldPlan.of("elasticsearch", "whatever", "@timestamp", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"), PlannedField.of("EventId", "id", "@EventId"),
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                PlannedField.of("user.name", "keyword", "EventSource/User/Id")));
        final ProposeIndexTemplateTool tool = proposeTool();
        tool.setConsent(world.feeds.consent);

        // One to paste: nothing built, and the agent is told they will paste it in the chat.
        final BuildToolCalls.FormUser paste = BuildToolCalls.user(Map.of("choice", ProposeIndexTemplateTool.PASTE));
        final Map<String, Object> waiting = run(tool, ToolName.PROPOSE_INDEX_TEMPLATE.id(), with(args("plan",
                plan.toJson()), "pipeline_uuid", "p1"), paste);
        assertThat(waiting).containsEntry("needs", "example_template").doesNotContainKey("dev_tools");
        assertThat(String.valueOf(waiting.get("hint"))).startsWith("The user will paste their example in the chat")
                .contains("a sibling source's index uses");

        // No forms: asked in the chat, as before.
        final Map<String, Object> chat = run(tool, ToolName.PROPOSE_INDEX_TEMPLATE.id(), with(args("plan",
                plan.toJson()),
                "pipeline_uuid", "p1"), UserQuestions.NONE);
        assertThat(String.valueOf(chat.get("hint"))).contains("ask the user to paste it and end your turn");

        // None: built from the field plan, as without_example=true builds it, then confirmed (last, as it agrees
        // the template).
        final BuildToolCalls.FormUser none = BuildToolCalls.user(Map.of("choice",
                ProposeIndexTemplateTool.NO_EXAMPLE, "value", true));
        final Map<String, Object> built = run(tool, ToolName.PROPOSE_INDEX_TEMPLATE.id(), with(args("plan",
                plan.toJson()), "pipeline_uuid", "p1"), none);
        assertThat(none.shown()).first().asString().startsWith(ProposeIndexTemplateTool.EXAMPLE_QUESTION);
        assertThat(built).containsKey("dev_tools").doesNotContainKey("needs");
        assertThat(((List<?>) built.get("notes")).getFirst()).isEqualTo("built from the field plan alone: the user "
                                                                       + "has no example index template");
    }

    @Test
    void testInStroomsChatOneCallShowsTheTemplateRightAboveItsConfirmationAndAgreesOnItsAnswer() {
        final FieldPlan plan = fittingPlan();
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true)).showingTables();

        final ToolResult result = ShownFirst.execute(proposeTool(), call(ToolName.PROPOSE_INDEX_TEMPLATE.id(),
                args("pipeline_uuid", "p1", "plan", plan.toJson(), "example_template", EXAMPLE,
                        "component_templates", COMPONENTS, "events_stream_ids", List.of(8))), chatContext(user));

        assertThat(result.isError()).as(result.text()).isFalse();
        final Map<String, Object> agreed = BuildToolCalls.json(result.text());
        assertThat(agreed).containsEntry("agreed", true).doesNotContainEntry("status", "needs_review")
                .doesNotContainKey("review_id");
        // The request for the cluster admin in a code block right above the one form, asked in the same call: no
        // template review of its own first.
        assertThat(beforeCommit(user.shown())).isEmpty();
        assertThat(user.chat()).hasSize(2);
        assertThat(user.chat().getFirst()).isEqualTo("table: " + TemplateReviews.commitBlock(
                String.valueOf(agreed.get("dev_tools")), "ES_DEV"));
        assertThat(user.chat().getFirst()).startsWith("table: ### Commit the index template\n\nFor the cluster admin "
                                                      + "to run in Dev Tools on cluster ES_DEV, then answer below:\n\n"
                                                      + "```\nPUT _index_template/ecs-acme-v2\n{")
                .endsWith("\n```\n\nTemplates of your own may be committed instead: the one applying to the index "
                          + "is checked against these fields.");
        assertThat(user.chat().getLast()).startsWith("form: " + COMMIT_QUESTION)
                .contains("Either of the first two answers approves the template shown above.");
        assertThat(String.valueOf(user.schemas().getFirst())).contains(TemplateReviews.COMMITTED,
                TemplateReviews.APPROVE_NOT_YET, TemplateReviews.CHANGE_IT);
        assertThat(KeptMapping.readAgreedTemplate(description())).isPresent();
    }

    @Test
    void testChangesTypedInTheCommitFormLeaveTheTemplateUnagreedForTheAgentToRedraft() {
        final FieldPlan plan = fittingPlan();
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true))
                .committing("Map user.name as text, not keyword");

        final Map<String, Object> asked = propose(args("plan", plan.toJson(), "example_template", EXAMPLE,
                "component_templates", COMPONENTS), user);

        assertThat(asked).containsEntry("status", "changes_asked").containsEntry("agreed", false)
                .containsEntry("changes", "Map user.name as text, not keyword");
        assertThat(String.valueOf(asked.get("hint"))).contains("it is not agreed")
                .contains(ToolName.DRAFT_INDEX_MAPPING.id())
                .contains("then call propose_index_template again: the changed request is shown with its form");
        // Nothing kept, and the one form asked: no check of the cluster.
        assertThat(KeptMapping.readAgreedTemplate(description())).isEmpty();
        assertThat(user.shown()).singleElement().asString().startsWith(COMMIT_QUESTION);
    }

    @Test
    void testCheckingAnAgreedTemplateByItsReviewIdShowsItsRequestAgainAndNamesItsId() {
        final Map<String, Object> agreed = propose(args("plan", fittingPlan().toJson(), "example_template", EXAMPLE,
                "component_templates", COMPONENTS), BuildToolCalls.user(Map.of("value", true)));
        final String reviewId = Consent.reviewId(String.valueOf(agreed.get("dev_tools")));
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final Map<String, Object> checked = check(args("reviewed", reviewId, "component_templates", COMPONENTS,
                "events_stream_ids", List.of(8)), user);

        assertThat(checked).containsEntry("committed", "not yet, as the user said")
                .containsEntry("dev_tools", agreed.get("dev_tools"));
        assertThat(String.valueOf(checked.get("hint"))).contains("reviewed='" + reviewId + "'");
        assertThat(user.seen()).singleElement().asString().contains("PUT _index_template/ecs-acme-v2\n{");
    }

    @Test
    void testChangeItWithNothingTypedHasTheAgentAskWhatToChange() {
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true))
                .committing(TemplateReviews.CHANGE_IT);

        final Map<String, Object> asked = propose(args("plan", fittingPlan().toJson(), "example_template", EXAMPLE,
                "component_templates", COMPONENTS), user);

        assertThat(asked).containsEntry("status", "changes_asked").doesNotContainKey("changes");
        assertThat(String.valueOf(asked.get("hint"))).contains("didn't say how")
                .contains("Ask them what to change in the chat");
        assertThat(KeptMapping.readAgreedTemplate(description())).isEmpty();
    }

    @Test
    void testChangesAskedOnceAgreedKeepTheAgreedTemplateUntilTheChangedOneIs() {
        final Map<String, Object> given = args("plan", fittingPlan().toJson(), "example_template", EXAMPLE,
                "component_templates", COMPONENTS);
        final Map<String, Object> agreed = propose(given, BuildToolCalls.user(Map.of("value", true)));
        assertThat(agreed).containsEntry("agreed", true);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true))
                .committing("Drop the lifecycle setting");

        final Map<String, Object> checked = check(args("reviewed", Consent.reviewId(String.valueOf(
                agreed.get("dev_tools"))), "component_templates", COMPONENTS, "events_stream_ids", List.of(8)), user);

        assertThat(checked).containsEntry("committed", "not yet: the user asked for changes")
                .containsEntry("changes", "Drop the lifecycle setting")
                .doesNotContainKey("status");
        assertThat(String.valueOf(checked.get("hint"))).contains("asked for changes")
                .contains("then call check_index_template again");
        // Its request, as agreed, the one shown and named.
        assertThat(checked).containsEntry("dev_tools", agreed.get("dev_tools"));
        // Asked with the request right above it, as an agreed template's commit is.
        assertThat(user.seen()).singleElement().asString().contains("### Commit the index template")
                .contains(COMMIT_QUESTION);
        assertThat(String.valueOf(user.schemas().getFirst())).contains(TemplateReviews.NOT_YET)
                .doesNotContain(TemplateReviews.APPROVE_NOT_YET);
        assertThat(KeptMapping.readAgreedTemplate(description())).hasValueSatisfying(kept -> assertThat(kept)
                .containsEntry("dev_tools", agreed.get("dev_tools")));
    }

    @Test
    void testOverMcpTheTemplateStopsTheCallOnceThenTheSameCallAsksItsConfirmation() {
        final FieldPlan plan = fittingPlan();
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        final ToolCall call = call(ToolName.PROPOSE_INDEX_TEMPLATE.id(), args("pipeline_uuid", "p1", "plan",
                plan.toJson(), "example_template", EXAMPLE, "component_templates", COMPONENTS, "events_stream_ids",
                List.of(8)));

        final Map<String, Object> stopped = ShownFirst.once(proposeTool(), call, context(user));

        assertThat(stopped).containsEntry("status", "needs_showing").doesNotContainKey("review_id");
        // The request for the cluster admin shown first, then the form asking whether it is committed.
        assertThat(user.chat()).singleElement().asString().contains("Commit the index template")
                .contains("PUT _index_template/ecs-acme-v2");
        assertThat(user.shown()).isEmpty();
        assertThat(ShownFirst.once(proposeTool(), call, context(user))).containsEntry("agreed", true);
        assertThat(user.shown()).singleElement().asString().startsWith(COMMIT_QUESTION);
    }

    @Test
    void testTheCallMadeAgainToConfirmATemplateBuiltWithoutAnExampleDoesNotAskForOneAgain() {
        // The user said they had no example, and the template built from the plan was shown first (over /mcp the call
        // stops to show it): the call made again for its confirmation must not ask them again whether they have an
        // example.
        final FieldPlan plan = FieldPlan.of("elasticsearch", "whatever", "@timestamp", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"), PlannedField.of("EventId", "id", "@EventId"),
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                PlannedField.of("user.name", "keyword", "EventSource/User/Id")));
        final ProposeIndexTemplateTool tool = proposeTool();
        tool.setConsent(world.feeds.consent);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("choice",
                ProposeIndexTemplateTool.NO_EXAMPLE, "value", true));

        final Map<String, Object> agreed = run(tool, ToolName.PROPOSE_INDEX_TEMPLATE.id(), with(args("plan",
                plan.toJson()), "pipeline_uuid", "p1"), user);

        assertThat(user.shown()).filteredOn(form -> form.startsWith(ProposeIndexTemplateTool.EXAMPLE_QUESTION))
                .hasSize(1);
        // Approved in the form asking whether it is committed, the last asked.
        assertThat(user.shown()).last().asString().startsWith(COMMIT_QUESTION);
        assertThat(agreed).containsEntry("agreed", true).doesNotContainKey("status");
    }

    @Test
    void testABuildWithNoFeedYetIsRefusedBeforeTheExampleFormAndAPlanTemplateStillBuilt() {
        // The example is kept in a doc named for the build's feed, so with no feed
        // yet the user is never asked for one to paste; refused first, as record_source_notes is. Without an
        // example (without_example=true) the template is built from the plan as before.
        Mockito.when(buildPlan.buildOf(P1)).thenReturn(Optional.of("acme-b"));
        final FieldPlan plan = FieldPlan.of("elasticsearch", "whatever", "@timestamp", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"), PlannedField.of("EventId", "id", "@EventId"),
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                PlannedField.of("user.name", "keyword", "EventSource/User/Id")));
        final ProposeIndexTemplateTool tool = proposeTool();
        tool.setConsent(world.feeds.consent);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("choice", ProposeIndexTemplateTool.PASTE));

        final ToolResult refused = ShownFirst.execute(tool, call(ToolName.PROPOSE_INDEX_TEMPLATE.id(),
                with(with(args("plan",
                plan.toJson()), "pipeline_uuid", "p1"), "events_stream_ids", List.of(7))), context(user));

        assertThat(refused.isError()).as(refused.text()).isTrue();
        assertThat(refused.text()).contains("build acme-b has no feed yet", "create_feed build=acme-b");
        assertThat(beforeCommit(user.shown())).isEmpty();
        assertThat(propose(args("plan", plan.toJson(), "without_example", true))).containsKey("dev_tools");
    }

    @Test
    void testAnExampleGivenToProposeIsKeptAndFollowedWhenACallLeavesItOut() {
        // The example given, and the call after the review leaving it out, the user must not be asked for it again.
        // Kept in the build, as draft_index_mapping keeps one, it is followed.
        keepingExamples("ACME");
        final FieldPlan plan = plan();
        final ProposeIndexTemplateTool tool = proposeTool();
        tool.setConsent(world.feeds.consent);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        // Shown and approved in one call.
        final Map<String, Object> shown = run(tool, ToolName.PROPOSE_INDEX_TEMPLATE.id(), args("pipeline_uuid", "p1",
                "plan", plan.toJson(), "example_template", EXAMPLE, "component_templates", COMPONENTS), user);

        assertThat(shown).containsEntry("agreed", true);
        // The request right above the form; its notes are in the result, not the chat's block.
        assertThat(user.seen().getFirst()).contains("Commit the index template")
                .doesNotContain("Settings from the example");
        assertThat(JsonValues.strings(shown.get("from_example")))
                .contains("settings from the example: ['lifecycle', 'number_of_shards']");
        final IndexExamples.Kept kept = examples.keptExample("p1", List.of("ecs-acme-v2")).orElseThrow();
        assertThat(kept.example()).isEqualTo(EXAMPLE);
        assertThat(kept.how()).isEqualTo(IndexExamples.PASTED);
        assertThat(kept.components()).hasSize(2).anySatisfy(component -> assertThat(component)
                .startsWith("PUT _component_template/ecs-base\n")).anySatisfy(component -> assertThat(component)
                .startsWith("PUT _component_template/ecs-source\n"));

        // Another session (its components not remembered): a call leaving the example and components out builds the
        // same template from the kept ones, agreed already.
        user("bob");
        final Map<String, Object> agreed = run(tool, ToolName.PROPOSE_INDEX_TEMPLATE.id(), args("pipeline_uuid", "p1",
                "plan", plan.toJson()), user);

        assertThat(agreed).containsEntry("agreed", true).doesNotContainKey("needs")
                .containsEntry("dev_tools", shown.get("dev_tools"));
        assertThat(JsonValues.strings(agreed.get("from_example")).getFirst())
                .isEqualTo("the example index template as the user pasted it, kept in the build");
        assertThat(user.shown()).noneMatch(form -> form.startsWith(ProposeIndexTemplateTool.EXAMPLE_QUESTION));
        // Nothing but whether it is committed asked, in either session.
        assertThat(formsBeforeCommit(user)).isEmpty();
        // Given again as it is kept: not written again.
        final String text = world.world.body(keptDocUuid());
        run(tool, ToolName.PROPOSE_INDEX_TEMPLATE.id(), args("pipeline_uuid", "p1", "plan", plan.toJson(),
                "example_template", EXAMPLE), user);
        assertThat(world.world.body(keptDocUuid())).isEqualTo(text);
    }

    @Test
    void testAnExampleGivenToProposeForABuildWithNoFeedIsRefusedAndNotKept() {
        // The same rule as draft_index_mapping's: kept in a doc named for the build's feed.
        keepingExamples();

        final ToolResult refused = ShownFirst.execute(proposeTool(), call(ToolName.PROPOSE_INDEX_TEMPLATE.id(),
                args("pipeline_uuid",
                "p1", "plan", plan().toJson(), "example_template", EXAMPLE, "component_templates", COMPONENTS,
                "events_stream_ids", List.of(8))), context(UserQuestions.NONE));

        assertThat(refused.isError()).as(refused.text()).isTrue();
        assertThat(refused.text()).contains("build acme-v1 has no feed yet", "create_feed build=acme-v1");
        assertThat(world.world.created).noneMatch(made -> made.startsWith("Documentation:"));
    }

    @Test
    void testTextThatIsNotATemplateIsNeverKeptAsTheExample() {
        keepingExamples("ACME");
        final FieldPlan plan = plan();

        // Nothing kept yet: refused as it can't be read, and nothing kept.
        final ToolResult refused = ShownFirst.execute(proposeTool(), call(ToolName.PROPOSE_INDEX_TEMPLATE.id(),
                args("pipeline_uuid",
                "p1", "plan", plan.toJson(), "example_template", "the one the VPN index uses",
                "events_stream_ids", List.of(8))), context(UserQuestions.NONE));
        assertThat(refused.isError()).as(refused.text()).isTrue();
        assertThat(examples.keptExample("p1", List.of("ecs-acme-v2"))).isEmpty();

        // With one kept: it is followed, and stays as it was.
        propose(args("plan", plan.toJson(), "example_template", EXAMPLE, "component_templates", COMPONENTS));
        final Map<String, Object> followed = propose(args("plan", plan.toJson(), "example_template",
                "the one the VPN index uses"));
        assertThat(JsonValues.strings(followed.get("from_example")).getFirst())
                .endsWith("; what was given as example_template is not an index template");
        assertThat(examples.keptExample("p1", List.of("ecs-acme-v2")).orElseThrow().example()).isEqualTo(EXAMPLE);
    }

    @Test
    void testAnExampleKeptForAnotherIndexIsNotFollowed() {
        keepingExamples("ACME");
        final FieldPlan plan = plan();
        propose(args("plan", plan.toJson(), "example_template", EXAMPLE, "component_templates", COMPONENTS));

        // The pipeline now writes to another index: its example is asked for, not the other index's taken.
        destination("ecs-acme-v3");
        final Map<String, Object> other = propose(args("plan", plan.toJson()));

        assertThat(other).containsEntry("needs", "example_template").doesNotContainKey("dev_tools");
    }

    @Test
    void testATemplateAgreedForTheIndexAnswersTheExampleQuestion() {
        // Once a template is agreed for the index, a call
        // without an example is not asked for one, in a form or a needs reply. Here none is kept (agreed from the
        // user's own template, or before examples were kept), and the build has no feed, which only an example
        // would need.
        Mockito.when(buildPlan.buildOf(P1)).thenReturn(Optional.of("acme-b"));
        final String devTools = "PUT _index_template/ecs-acme-v2\n" + ToolJson.dumps(template(good()));
        agreed("ecs-acme-v2", devTools, XsltCode.digest());
        final ProposeIndexTemplateTool tool = proposeTool();
        tool.setConsent(world.feeds.consent);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("choice", ProposeIndexTemplateTool.PASTE));

        final Map<String, Object> result = run(tool, ToolName.PROPOSE_INDEX_TEMPLATE.id(), args("pipeline_uuid", "p1",
                "plan", agreedPlan().toJson()), user);

        final String reviewId = Consent.reviewId(devTools);
        assertThat(beforeCommit(user.shown())).isEmpty();
        assertThat(result).containsEntry("status", "already_agreed").doesNotContainKey("needs")
                .doesNotContainKey("dev_tools").containsEntry("template_name", "ecs-acme-v2")
                .containsEntry("review_id", reviewId).containsEntry("agreed_at", "2026-12-06T09:00:00Z");
        assertThat(String.valueOf(result.get("hint"))).contains("already agreed for this index")
                .contains("check_index_template with reviewed='" + reviewId + "' and events_stream_ids=[8]")
                .doesNotContain("XSLT changed");
        // The review id given to check_index_template stands for the agreed template: checked, already agreed.
        final Map<String, Object> checked = check(args("reviewed", reviewId));
        assertThat(checked).containsEntry("agreed", true).doesNotContainKey("status");

        // The indexing XSLT changed since: the user confirms it again there.
        agreed("ecs-acme-v2", devTools, "older-xslt");
        assertThat(String.valueOf(propose(args("plan", agreedPlan().toJson())).get("hint")))
                .contains("The indexing XSLT changed since it was agreed: check_index_template with reviewed='"
                          + reviewId + "'");
        // Given an example, or without_example: a template is built as asked.
        assertThat(propose(args("plan", agreedPlan().toJson(), "without_example", true))).containsKey("dev_tools");
    }

    @Test
    void testCodeRevertedToAnyVersionTheTemplateWasAgreedForNeedsNoNewAgreement() {
        // Agreed for code A, then again for B; the XSLT reverted to A, the user isn't asked to agree the template for
        // it once more.
        final String devTools = "PUT _index_template/ecs-acme-v2\n" + ToolJson.dumps(template(good()));
        indexingCode("<xsl:stylesheet>A</xsl:stylesheet>");
        agreed("ecs-acme-v2", devTools, world.agreements.indexingXsltDigest(P1.getUuid()));
        assertThat(agreementProblem()).isEmpty();

        // B: confirmed again, in a form.
        indexingCode("<xsl:stylesheet>B</xsl:stylesheet>");
        assertThat(agreementProblem()).hasValueSatisfying(problem -> assertThat(problem)
                .contains("The indexing XSLT changed since index template 'ecs-acme-v2' was agreed"));
        final Map<String, Object> shown = check(args("template", devTools));
        assertThat(shown).containsEntry("status", "needs_review");
        final BuildToolCalls.FormUser confirms = BuildToolCalls.user(Map.of("value", true));
        assertThat(check(args("template", devTools, "reviewed", shown.get("review_id")), confirms))
                .containsEntry("agreed", true);
        // One form: whether it is committed, which approves it.
        assertThat(confirms.shown()).singleElement().asString().startsWith(COMMIT_QUESTION);
        assertThat(agreementProblem()).isEmpty();

        // Back to A: agreed already, nothing asked.
        indexingCode("<xsl:stylesheet>A</xsl:stylesheet>");
        assertThat(agreementProblem()).isEmpty();
        final BuildToolCalls.FormUser unasked = BuildToolCalls.user(Map.of("value", true));
        assertThat(check(args("template", devTools), unasked)).containsEntry("agreed", true)
                .doesNotContainKey("status");
        assertThat(formsBeforeCommit(unasked)).isEmpty();
        assertThat(String.valueOf(propose(args("plan", agreedPlan().toJson())).get("hint")))
                .doesNotContain("XSLT changed");

        // C, never agreed: changed since, and shown for review again.
        indexingCode("<xsl:stylesheet>C</xsl:stylesheet>");
        assertThat(agreementProblem()).hasValueSatisfying(problem -> assertThat(problem)
                .contains("The indexing XSLT changed since index template 'ecs-acme-v2' was agreed"));
        assertThat(check(args("template", devTools))).containsEntry("status", "needs_review");
        assertThat(String.valueOf(propose(args("plan", agreedPlan().toJson())).get("hint")))
                .contains("The indexing XSLT changed since it was agreed");
    }

    @Test
    void testATemplateAgreedForAnotherIndexDoesNotAnswerTheExampleQuestion() {
        // Agreed before the index was renamed: the new index's example is asked for.
        agreed("ecs-acme-v1", "PUT _index_template/ecs-acme-v1\n" + ToolJson.dumps(template(good())),
                XsltCode.digest());

        final Map<String, Object> result = propose(args("plan", plan().toJson()));

        assertThat(result).containsEntry("needs", "example_template").doesNotContainKey("status");
    }

    @Test
    void testAnExampleKeptAfterTheTemplateWasAgreedIsFollowedRatherThanTheAgreedOne() {
        // With the example kept, a later call rebuilds from it: the same template, agreed already, isn't put to the
        // user again; a plan that changed is shown for review.
        keepingExamples("ACME");
        final FieldPlan plan = plan();
        final Map<String, Object> shown = propose(args("plan", plan.toJson(), "example_template", EXAMPLE,
                "component_templates", COMPONENTS));
        propose(args("plan", plan.toJson(), "reviewed", shown.get("review_id")),
                BuildToolCalls.user(Map.of("value", true)));
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final Map<String, Object> again = propose(args("plan", plan.toJson()), user);

        assertThat(again).containsEntry("agreed", true).doesNotContainKey("status");
        assertThat(beforeCommit(user.shown())).isEmpty();
        // Built from the example, not from the plan alone: rebuilt from the example as before.
        assertThat(agreedBlock()).doesNotContainKey(IndexTemplateAgreements.FROM_PLAN);
    }

    @Test
    void testATemplateAgreedFromThePlanIsBuiltAgainOnceThePlanChanges() {
        // Agreed from the plan alone; the plan is then drafted again with the vendor's fields under another name, and
        // the indexing XSLT saved from it: the template is built again and put to the user, not the old one kept.
        indexingCode("<xsl:stylesheet>A</xsl:stylesheet>");
        final ProposeIndexTemplateTool tool = proposeTool();
        tool.setConsent(world.feeds.consent);
        final BuildToolCalls.FormUser first = BuildToolCalls.user(Map.of("value", true));
        assertThat(run(tool, ToolName.PROPOSE_INDEX_TEMPLATE.id(), args("pipeline_uuid", "p1", "plan",
                vendorPlan("netscaler").toJson(), "without_example", true), first)).containsEntry("agreed", true);
        assertThat(agreedBlock()).containsEntry(IndexTemplateAgreements.FROM_PLAN, true);

        indexingCode("<xsl:stylesheet>B</xsl:stylesheet>");
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        final Map<String, Object> rebuilt = run(tool, ToolName.PROPOSE_INDEX_TEMPLATE.id(), args("pipeline_uuid",
                "p1", "plan", vendorPlan("citrix_adc").toJson()), user);

        assertThat(rebuilt).doesNotContainKey("status").containsEntry("agreed", true);
        // Not asked again for an example: only the new template's commit form, which approves it.
        assertThat(user.shown()).singleElement().asString().startsWith(COMMIT_QUESTION);
        assertThat((List<?>) rebuilt.get("notes")).anySatisfy(note -> assertThat(String.valueOf(note))
                .startsWith("built again: the field plan changed since index template 'ecs-acme-v2' was agreed")
                .contains("plan fields it doesn't map: citrix_adc.vserver")
                .contains("fields it maps that the plan no longer has: netscaler.vserver"));
        assertThat(String.valueOf(agreedBlock().get("dev_tools"))).contains("citrix_adc").doesNotContain("netscaler");
        assertThat(agreedBlock()).containsEntry(IndexTemplateAgreements.FROM_PLAN, true);
    }

    @Test
    void testATemplateAgreedFromThePlanIsNotPutAgainWhileThePlanIsUnchanged() {
        indexingCode("<xsl:stylesheet>A</xsl:stylesheet>");
        final FieldPlan plan = vendorPlan("netscaler");
        assertThat(propose(args("plan", plan.toJson(), "without_example", true),
                BuildToolCalls.user(Map.of("value", true)))).containsEntry("agreed", true);
        final String devTools = String.valueOf(agreedBlock().get("dev_tools"));

        // The XSLT saved again with other code, from the same plan: the same template, confirmed again as today.
        indexingCode("<xsl:stylesheet>B</xsl:stylesheet>");
        final BuildToolCalls.FormUser changedCode = BuildToolCalls.user(Map.of("value", true));
        final Map<String, Object> again = propose(args("plan", plan.toJson()), changedCode);
        assertThat(again).containsEntry("status", "already_agreed");
        assertThat(String.valueOf(again.get("hint"))).contains("The indexing XSLT changed since it was agreed");
        assertThat(changedCode.shown()).isEmpty();

        // Reverted to the agreed code: agreed already, nothing asked.
        indexingCode("<xsl:stylesheet>A</xsl:stylesheet>");
        final BuildToolCalls.FormUser reverted = BuildToolCalls.user(Map.of("value", true));
        final Map<String, Object> back = propose(args("plan", plan.toJson()), reverted);
        assertThat(back).containsEntry("status", "already_agreed");
        assertThat(String.valueOf(back.get("hint"))).doesNotContain("XSLT changed");
        assertThat(reverted.shown()).isEmpty();
        assertThat(agreedBlock()).containsEntry("dev_tools", devTools);
    }

    @Test
    void testATemplateFromThePlanTheUserCommittedTheirOwnInPlaceOfIsNotBuiltAgain() {
        final Map<String, Object> extra = new LinkedHashMap<>();
        extra.put(IndexTemplateAgreements.FROM_PLAN, true);
        extra.put(TemplateReviews.COMMITTED_AS, "their-acme");
        agreed("ecs-acme-v2", vendorDevTools("netscaler"), XsltCode.digest(), extra);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final Map<String, Object> result = propose(args("plan", vendorPlan("citrix_adc").toJson()), user);

        assertThat(result).containsEntry("status", "already_agreed").doesNotContainKey("dev_tools");
        assertThat(user.shown()).isEmpty();
    }

    @Test
    void testAnAgreedTemplateThePlanNoLongerFitsIsToBeBuiltAgainNamingTheFields() {
        // Agreed with no record of how it was built: not built again, but the hint and the indexing gate name the
        // fields the plan and the template differ on, and point at propose_index_template.
        agreed("ecs-acme-v2", vendorDevTools("netscaler"), "older-xslt");
        final Map<String, Object> result = propose(args("plan", vendorPlan("citrix_adc").toJson()));

        assertThat(result).containsEntry("status", "already_agreed");
        assertThat(String.valueOf(result.get("hint")))
                .contains("the field plan changed since: plan fields it doesn't map: citrix_adc.vserver; fields it "
                          + "maps that the plan no longer has: netscaler.vserver")
                .contains(ToolName.PROPOSE_INDEX_TEMPLATE.id() + " with without_example=true")
                .doesNotContain(ToolName.CHECK_INDEX_TEMPLATE.id());

        indexingCode("<xsl:stylesheet>B</xsl:stylesheet>", vendorPlan("citrix_adc"));
        assertThat(agreementProblem()).hasValueSatisfying(problem -> assertThat(problem)
                .contains("the field plan changed since (plan fields it doesn't map: citrix_adc.vserver)")
                .contains(ToolName.PROPOSE_INDEX_TEMPLATE.id() + " pipeline_uuid=p1")
                .doesNotContain("netscaler.vserver"));
        // The plan it writes is the template's: confirmed again as before.
        indexingCode("<xsl:stylesheet>B</xsl:stylesheet>", vendorPlan("netscaler"));
        assertThat(agreementProblem()).hasValueSatisfying(problem -> assertThat(problem)
                .contains("check_index_template with it"));
    }

    @Test
    void testManyDifferingFieldsAreNamedOnlyAFew() {
        final List<String> names = IntStream.rangeClosed(1, 11).mapToObj(i -> "f" + i).toList();
        final IndexTemplateAgreements.FieldDrift drift = new IndexTemplateAgreements.FieldDrift(names, List.of());

        assertThat(drift.describe()).isEqualTo("plan fields it doesn't map: f1, f2, f3, f4, f5, f6, f7, f8 and 3 more");
        assertThat(IndexTemplateAgreements.FieldDrift.NONE.isEmpty()).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void testANewSessionChecksATemplateAgreedOnComponentsWithoutAskingForThemAgain() {
        // In a new session, where the components remembered for the session are gone, check_index_template
        // reviewed=<id> (as propose_index_template's already_agreed reply says) must not ask the
        // user for the component templates the agreed template was agreed on: kept with the agreement, they are
        // found. Here no example is kept: the user's own template, agreed through check_index_template.
        documents = withoutSourceIp();
        final String text = "PUT _index_template/ecs-acme-v2\n" + ToolJson.dumps(composedTemplate("ecs-base",
                "ecs-source"));
        final Map<String, Object> shown = check(args("template", text, "component_templates", COMPONENTS));
        assertThat(shown).containsEntry("status", "needs_review");
        assertThat(check(args("reviewed", shown.get("review_id")), BuildToolCalls.user(Map.of("value", true))))
                .containsEntry("agreed", true);
        final Map<String, Object> kept = KeptMapping.readAgreedTemplate(description()).orElseThrow();
        assertThat(JsonValues.strings(kept.get(TemplateReviews.COMPONENT_REQUESTS))).hasSize(2)
                .anySatisfy(request -> assertThat(request).startsWith("PUT _component_template/ecs-base\n"))
                .anySatisfy(request -> assertThat(request).startsWith("PUT _component_template/ecs-source\n"));

        // A new session: the example question answered by the agreed template, then the check it points at.
        user("bob");
        final Map<String, Object> answered = propose(args("plan", plan().toJson()));
        assertThat(answered).containsEntry("status", "already_agreed")
                .containsEntry("review_id", shown.get("review_id"));
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        final Map<String, Object> checked = check(args("reviewed", answered.get("review_id")), user);

        assertThat(checked).doesNotContainKey("status").doesNotContainKey("missing").containsEntry("agreed", true)
                .containsEntry("component_templates", List.of("ecs-base", "ecs-source"));
        assertThat(JsonValues.strings(checked.get("notes"))).contains("component templates ['ecs-base', "
                                                                      + "'ecs-source'] are those kept in the build "
                                                                      + "(given before): not asked for again");
        assertThat(formsBeforeCommit(user)).isEmpty();

        // Another, never shown the template: the review id of the agreed one stands for it.
        user("carol");
        assertThat(check(args("reviewed", shown.get("review_id")))).containsEntry("agreed", true)
                .doesNotContainKey("status");
        // Another id is no agreed template's: refused as before.
        assertThat(refused(checkTool(), ToolName.CHECK_INDEX_TEMPLATE.id(), args("reviewed", "0123456789ab")))
                .contains("Give template");
    }

    @Test
    void testComponentsKeptWithTheExampleAreFoundAndOnlyThoseTheTemplateComposes() {
        // Those kept with the build's example are found in a new session, by
        // check_index_template and by propose_index_template given the example again; a kept one the template
        // doesn't compose is never added, and a name kept nowhere is still asked for.
        keepingExamples("ACME");
        final FieldPlan plan = plan();
        propose(args("plan", plan.toJson(), "example_template", EXAMPLE, "component_templates", COMPONENTS));

        user("bob");
        final Map<String, Object> checked = check(args("template", "PUT _index_template/ecs-acme-v2\n"
                                                                   + ToolJson.dumps(composedTemplate("ecs-base",
                "ecs-source"))));
        assertThat(checked).doesNotContainEntry("status", "needs_components")
                .containsEntry("component_templates", List.of("ecs-base", "ecs-source"));
        user("carol");
        assertThat(propose(args("plan", plan.toJson(), "example_template", EXAMPLE)))
                .doesNotContainEntry("status", "needs_components").containsKey("dev_tools");

        // Composed of one kept and one not: only the one not kept is asked for.
        user("dave");
        final String other = "PUT _index_template/ecs-acme-v2\n" + ToolJson.dumps(composedTemplate("ecs-base",
                "ecs-other"));
        final Map<String, Object> asked = check(args("template", other));
        assertThat(asked).containsEntry("status", "needs_components").containsEntry("missing", List.of("ecs-other"))
                .containsEntry("given", List.of("ecs-base"));
        // Checked without it: ecs-source, kept but not composed, isn't added.
        final Map<String, Object> without = check(args("template", other, "without_components",
                List.of("ecs-other")));
        assertThat(without).containsEntry("component_templates", List.of("ecs-base"));
    }

    @Test
    void testWithNoExampleKeptAndAnAgreementKeepingOnlyNamesComponentsAreAskedFor() {
        // Agreed before components were kept with the agreement (names only), and no example kept: nothing to
        // find them in, so the user is asked, as before.
        documents = withoutSourceIp();
        final String devTools = "PUT _index_template/ecs-acme-v2\n" + ToolJson.dumps(composedTemplate("ecs-base",
                "ecs-source"));
        agreed("ecs-acme-v2", devTools, XsltCode.digest());

        final Map<String, Object> asked = check(args("reviewed", Consent.reviewId(devTools)));

        assertThat(asked).containsEntry("status", "needs_components")
                .containsEntry("missing", List.of("ecs-base", "ecs-source"));
    }

    @Test
    void testAnIndexFedByAnotherPipelineGetsATemplateHoldingBothPlansFields() {
        final FieldPlan plan = FieldPlan.of("elasticsearch", "whatever", "@timestamp", List.of(
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                PlannedField.of("user.name", "keyword", "EventSource/User/Id")));
        feeders(FieldPlan.of("elasticsearch", "ecs-acme-v2", "@timestamp", List.of(
                PlannedField.of("user.name", "keyword", "EventDetail/Authenticate/User/Id"),
                PlannedField.of("email.subject", "text", "EventDetail/Send/Subject"))));

        final Map<String, Object> shown = propose(args("plan", plan.toJson(), "without_example", true));

        assertThat(String.valueOf(shown.get(ProposeIndexTemplateTool.MERGED_PLANS))).contains("'Acme Mail "
                                                                                            + "indexing'");
        assertThat(String.valueOf(shown.get("dev_tools"))).contains("\"email\": {\"properties\": {\"subject\": "
                                                                    + "{\"type\": \"text\"}}}",
                "\"user\": {\"properties\": {\"name\": {\"type\": \"keyword\"}}}",
                "\"ignore_above\": 8191");
    }

    @Test
    void testAFieldTwoPipelinesPlansTypeDifferentlyIsRefusedNamingBoth() {
        final FieldPlan plan = FieldPlan.of("elasticsearch", "whatever", "@timestamp", List.of(
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                PlannedField.of("user.name", "keyword", "EventSource/User/Id")));
        feeders(FieldPlan.of("elasticsearch", "ecs-acme-v2", "@timestamp", List.of(
                PlannedField.of("user.name", "text", "EventSource/User/Id"))));

        assertThat(refused(proposeTool(), ToolName.PROPOSE_INDEX_TEMPLATE.id(), args("plan", plan.toJson(),
                "without_example", true)))
                .contains("Field 'user.name' is keyword in the index plan of 'Acme Events indexing' but text in the "
                          + "plan of 'Acme Mail indexing'", "index 'ecs-acme-v2'");
    }

    // The pipeline (Acme Events indexing) and another writing to its index with the plan given.
    private void feeders(final FieldPlan other) {
        Mockito.when(indexSurveys.feedingPipelines(any(), eq("ecs-acme-v2"))).thenReturn(List.of(
                Map.of("uuid", "p1", "name", "Acme Events indexing", "path", "/Acme"),
                Map.of("uuid", "p9", "name", "Acme Mail indexing", "path", "/Acme", "plan", other.toJson())));
    }

    @Test
    void testAProductionIndexIsNeverPutUpForDroppingWhileATemplateIsAgreed() {
        // A build's copy of a promoted indexing pipeline writing to the production index: the existing-index warning
        // must not tell the user the cluster admin drops it, or they may delete the production index.
        final FieldPlan plan = FieldPlan.of("elasticsearch", "whatever", "@timestamp", List.of(
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated")));
        world.world.add(PipelineDoc.TYPE, "Acme-V1-Indexing", world.world.folder("System/Feeds/Acme").uuid, "prod");
        world.world.docs.put("prod", PipelineDoc.builder().uuid("prod").name("Acme-V1-Indexing").version("v0")
                .pipelineData(PipelineLayers.layer("prod").chain("elasticIndexingFilter", "ElasticIndexingFilter")
                        .property("elasticIndexingFilter", "indexName", "ecs-acme-v2").data())
                .build());
        Mockito.when(world.feeds.docFinder.findByName(eq(PipelineDoc.TYPE), eq("*"), anyBoolean())).thenReturn(
                List.of(new DocRef(PipelineDoc.TYPE, "prod", "Acme-V1-Indexing"), P1));
        world.presences.put("ecs-acme-v2", new Presence(State.PRESENT, List.of("ecs-acme-v2"), List.of(),
                List.of(), 52L, null));

        final Map<String, Object> result = propose(args("plan", plan.toJson()));

        assertThat(String.valueOf(result.get(ProposeIndexTemplateTool.EXISTING_INDEX)))
                .contains("production")
                .contains("Acme-V1-Indexing")
                .doesNotContain("admin drops")
                .doesNotContain("DELETE");
    }

    @Test
    void testAnIndexNameAlreadyHoldingDocumentsIsSaidBeforeAnythingIsIndexed() {
        // So the user can choose another name while the template is agreed, not after the first run.
        final FieldPlan plan = FieldPlan.of("elasticsearch", "whatever", "@timestamp", List.of(
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated")));
        world.presences.put("ecs-acme-v2", new Presence(State.PRESENT, List.of("ecs-acme-v2"), List.of(),
                List.of(), 52L, null));

        final Map<String, Object> result = propose(args("plan", plan.toJson()));

        assertThat(result).containsEntry("needs", "example_template");
        assertThat(String.valueOf(result.get(ProposeIndexTemplateTool.EXISTING_INDEX)))
                .contains("'ecs-acme-v2' already exists on cluster ES_DEV (a data stream), holding 52 document(s)")
                .contains("rename_index");
        assertThat(world.lookedUp).containsExactly("c:ecs-acme-v2");

        // Empty, absent or unknown: nothing said.
        world.presences.put("ecs-acme-v2", new Presence(State.PRESENT, List.of("ecs-acme-v2"), List.of(),
                List.of(), 0L, null));
        assertThat(propose(args("plan", plan.toJson()))).doesNotContainKey(ProposeIndexTemplateTool.EXISTING_INDEX);
        world.presences.put("ecs-acme-v2", Presence.unknown("refused"));
        assertThat(propose(args("plan", plan.toJson()))).doesNotContainKey(ProposeIndexTemplateTool.EXISTING_INDEX);
    }

    @Test
    void testCheckReportsChangesAndUncheckedComponentTemplates() {
        final Map<String, Object> properties = new LinkedHashMap<>(good());
        properties.put("source", Map.of("properties", Map.of("ip", Map.of("type", "ip"))));
        final Map<String, Object> body = template(properties);
        body.put("composed_of", List.of("ecs-base"));
        final String text = "PUT _index_template/ecs-acme\n" + ToolJson.dumps(body);
        // The fields a template maps are its own and its components' together, so a
        // component not given is asked for before anything is checked.
        final Map<String, Object> asked = check(args("template", text));
        assertThat(asked).containsEntry("status", "needs_components").containsEntry("missing", List.of("ecs-base"))
                .containsEntry("request", "GET _component_template/ecs-base");
        // The user can't get it: checked without it, and said so.
        final Map<String, Object> result = check(args("template", text, "without_components", List.of("ecs-base")));
        assertThat(result).containsEntry("compatible", false).containsEntry("template_name", "ecs-acme");
        assertThat(String.valueOf(((List<?>) result.get("notes")).getFirst()))
                .startsWith("composed_of ['ecs-base'] not given, so not checked");
        assertThat(String.valueOf(result.get("hint"))).contains("Show the user pipeline_changes");
        // ecs-acme-v2* also covers ecs-acme-v20: warned of, not blocking.
        assertThat(String.valueOf(result.get("warnings"))).contains("index pattern 'ecs-acme-v2*' ends in a digit");
        final ToolResult bad = ShownFirst.execute(checkTool(), call(ToolName.CHECK_INDEX_TEMPLATE.id(), args("template",
                "{",
                "pipeline_uuid", "p1", "events_stream_ids", List.of(8))),
                context(UserQuestions.NONE));
        assertThat(bad.isError()).isTrue();
        assertThat(bad.text()).contains("not valid JSON");
    }

    @Test
    @SuppressWarnings("unchecked")
    void testTheUserConfirmsTheTemplateOrTheirCorrectionAndItIsKeptWithThePipeline() {
        final FieldPlan plan = FieldPlan.of("elasticsearch", "whatever", "@timestamp", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"), PlannedField.of("EventId", "id", "@EventId"),
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                PlannedField.of("user.name", "keyword", "EventSource/User/Id"),
                PlannedField.of("event.outcome", "keyword", "EventDetail/Authenticate/Outcome/Success")));
        documents = DOCS.stream().map(doc -> {
            final Map<String, Object> copy = new LinkedHashMap<>(doc);
            copy.remove("source.ip");
            return copy;
        }).toList();
        final Map<String, Object> given = args("plan", plan.toJson(), "example_template", EXAMPLE,
                "component_templates", COMPONENTS);
        // Shown first: the whole request for the chat, formatted (in a form it is one unformatted line, and an invalid
        // template can be agreed).
        final Map<String, Object> shown = propose(given);
        assertThat(shown).containsEntry("status", "needs_review");
        assertThat(KeptMapping.readAgreedTemplate(description())).isEmpty();
        assertThat(String.valueOf(shown.get("dev_tools"))).startsWith("PUT _index_template/ecs-acme-v2\n{\n  ");
        assertThat(String.valueOf(shown.get("hint"))).contains("json code block")
                .contains("reviewed='" + shown.get("review_id") + "'");
        // Then confirmed in a short form: lines, not the JSON. Without a form, it can't be.
        final Map<String, Object> reviewedArgs = with(given, "reviewed", shown.get("review_id"));
        assertThat(refused(proposeTool(), ToolName.PROPOSE_INDEX_TEMPLATE.id(), reviewedArgs))
                .startsWith("Not done: Use Elasticsearch index template 'ecs-acme-v2'");
        assertThat(KeptMapping.readAgreedTemplate(description())).isEmpty();
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        final Map<String, Object> agreed = propose(reviewedArgs, user);
        // One form, the request for the cluster admin right above it in the same call: approving the template says
        // whether it is committed yet (the tool's own form, never an agent's ask_user, which may skip the check).
        assertThat(user.forms()).hasSize(1);
        assertThat(user.forms().getFirst()).containsEntry("summary", COMMIT_QUESTION + " 'ecs-acme-v2' to cluster "
                                                                     + "ES_DEV? Either of the first two answers "
                                                                     + "approves the template shown above.");
        assertThat(user.seen().getFirst()).contains("### Commit the index template")
                .contains("```\nPUT _index_template/ecs-acme-v2\n{")
                .doesNotContain(String.valueOf(shown.get("review_id")));
        assertThat(user.shown().getFirst()).hasSizeLessThan(400);
        assertThat(String.valueOf(user.schemas().getFirst())).contains(TemplateReviews.COMMITTED,
                TemplateReviews.APPROVE_NOT_YET, TemplateReviews.CHANGE_IT);
        assertThat(agreed.get("from_example")).isNotNull();
        assertThat(agreed).containsEntry("agreed", true);
        // Answered "Approve it, not committed yet": agreed, and waiting for the user; then check_index_template reads
        // the cluster, showing the request with the question again.
        assertThat(agreed).containsEntry("committed", "not yet, as the user said");
        assertThat(String.valueOf(agreed.get("hint"))).contains("isn't committed yet")
                .contains("check_index_template with reviewed='" + shown.get("review_id") + "'")
                .contains("events_stream_ids=[")
                .contains("it shows the request again")
                .doesNotContain("ask_user")
                .doesNotContain("create_processor_filter:");
        assertThat(String.valueOf(agreed.get("on_cluster"))).startsWith("not known: ");
        // Shown with the form, the request has no copy on the steps card.
        assertThat(agreed).doesNotContainKey("user_actions");
        final Map<String, Object> kept = KeptMapping.readAgreedTemplate(description()).orElseThrow();
        assertThat(kept).containsEntry("name", "ecs-acme-v2").containsEntry("index", "ecs-acme-v2")
                .containsEntry("xslt", XsltCode.digest()).containsEntry("dev_tools", agreed.get("dev_tools"));
        assertThat(description()).startsWith("Indexes Acme.");

        // The agreed template checked again, retyped on one line: already agreed, not reviewed and confirmed again.
        final String again = "PUT _index_template/ecs-acme-v2 " + ToolJson.dumps(agreed.get("template"));
        // Committed by then: read on the cluster, so no request is shown again, and indexing is next.
        world.elasticIndexDoc("ecs-acme-v2", "ecs-acme-v2");
        final Map<String, Object> checked = check(args("template", again, "component_templates", COMPONENTS));
        assertThat(checked).containsEntry("agreed", true).doesNotContainKey("status")
                .doesNotContainKey("user_actions");
        assertThat(String.valueOf(checked.get("on_cluster"))).isEqualTo("'ecs-acme-v2' is committed to cluster "
                                                                         + "ES_DEV and applies to 'ecs-acme-v2' "
                                                                         + "(read through Elastic Index "
                                                                         + "'ecs-acme-v2')");
        assertThat(String.valueOf(checked.get("hint"))).contains("create_processor_filter next");

        // The user corrects it (a higher priority): their version is confirmed and replaces the agreed one.
        final Map<String, Object> corrected = new LinkedHashMap<>((Map<String, Object>) agreed.get("template"));
        corrected.put("priority", 500);
        final String text = "PUT _index_template/ecs-acme-v2\n" + ToolJson.dumps(corrected);
        // Reviewed only as shown: the first template's id, or true, is no review of this one.
        for (final Object reviewed : List.of(true, shown.get("review_id"))) {
            final Map<String, Object> stale = check(args("template", text, "reviewed", reviewed));
            assertThat(stale).containsEntry("status", "needs_review");
            assertThat(stale.get("review_id")).isNotEqualTo(shown.get("review_id"));
        }
        final Map<String, Object> shownAgain = check(args("template", text));
        assertThat(shownAgain).containsEntry("status", "needs_review");
        assertThat(String.valueOf(shownAgain.get("dev_tools"))).contains("\"priority\": 500");
        final BuildToolCalls.FormUser again2 = BuildToolCalls.user(Map.of("value", true));
        check(args("template", text, "reviewed", shownAgain.get("review_id")), again2);
        assertThat(again2.forms()).hasSize(1);
        assertThat(String.valueOf(again2.forms().getFirst().get("summary"))).startsWith(COMMIT_QUESTION);
        assertThat(again2.seen().getFirst()).contains("\"priority\": 500");
        final String devTools = String.valueOf(KeptMapping.readAgreedTemplate(description()).orElseThrow()
                .get("dev_tools"));
        assertThat(((Map<String, Object>) ToolJson.loads(devTools.split("\n", 2)[1])).get("priority"))
                .isEqualTo(500L);
        assertThat(description().split("<!-- stroom-mcp agreed index template: kept by the server", -1))
                .hasSize(2);
    }

    @Test
    void testAnExampleGivenAsJsonRatherThanTextIsReadTheSame() {
        // An example saved to the workspace and given as "$workspace:..." goes in as JSON, an object, which the tool
        // must not read as Java writes a map ("{index_patterns=[...") and refuse as not JSON.
        final FieldPlan plan = FieldPlan.of("elasticsearch", "whatever", "@timestamp", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"), PlannedField.of("EventId", "id", "@EventId"),
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                PlannedField.of("user.name", "keyword", "EventSource/User/Id")));
        final Object asJson = ToolJson.loads(EXAMPLE.split("\n", 2)[1]);

        final Map<String, Object> asText = propose(args("plan", plan.toJson(), "example_template", EXAMPLE,
                "component_templates", COMPONENTS));
        final Map<String, Object> asObject = propose(args("plan", plan.toJson(), "example_template", asJson,
                "component_templates", COMPONENTS));

        assertThat(asText.get("template")).as("built from the example").isNotNull();
        assertThat(asObject).containsEntry("template", asText.get("template"))
                .containsEntry("dev_tools", asText.get("dev_tools"));
    }

    @Test
    void testTheUsersOwnNominationWinsOverAnInstructionToExclude() {
        final AgentInstructions instructions = Mockito.mock(AgentInstructions.class);
        Mockito.when(instructions.componentsRuled(any(), any())).thenReturn(new ComponentRules(
                List.of(new ComponentRule("org-base", "System")),
                List.of(new ComponentRule("legacy", "System"), new ComponentRule("mine", "System"))));
        final TemplatePipelines.ComponentChoices choices = new TemplatePipelines(null, null, instructions)
                .componentChoices(context(UserQuestions.NONE), "p", List.of("mine"));
        assertThat(choices.include()).containsExactly("mine", "org-base");
        assertThat(choices.exclude()).containsExactly("legacy");
        assertThat(choices.notes()).noneMatch(note -> note.contains("'mine'"));
    }

    @Test
    void testTheComponentRulesTheUserChoseForABuildOfSeveralFeedsAreUsed() {
        // Where the build's feeds' folders' AGENTS docs differ, their answer is used.
        final AgentInstructions instructions = Mockito.mock(AgentInstructions.class);
        Mockito.when(instructions.componentsRuled(any(), any())).thenReturn(new ComponentRules(
                List.of(new ComponentRule("from-the-merge", "System")), List.of()));
        final BuildWorld world = new BuildWorld();
        final DocRef pipeline = world.inBuild("acme", PipelineDoc.TYPE, "ACME-Indexing", "ix-p");
        world.records().rememberFeedComparison("acme", Map.of("agents", Map.of(AgentsConflicts.COMPONENTS,
                Map.of("value", "include org-base; exclude legacy", "folder", "/Feeds/Acme/Site-A"))));
        final TemplatePipelines pipelines = new TemplatePipelines(null, null, instructions);
        pipelines.setBuildChoices(world::guard, world::records);

        final TemplatePipelines.ComponentChoices choices = pipelines.componentChoices(context(UserQuestions.NONE),
                pipeline.getUuid(), List.of());

        assertThat(choices.include()).containsExactly("org-base");
        assertThat(choices.exclude()).containsExactly("legacy");
        assertThat(choices.notes()).anySatisfy(note -> assertThat(note).contains("/Feeds/Acme/Site-A"));
        // A pipeline outside any build: the docs where it is, as before.
        assertThat(pipelines.componentChoices(context(UserQuestions.NONE), "prod", List.of()).include())
                .containsExactly("from-the-merge");
    }

    @Test
    void testAUsersTemplateIsCheckedAgainstTheComponentRules() {
        final Map<String, Object> body = template(good());
        body.put("composed_of", List.of("legacy-base"));
        Mockito.when(pipelines.componentChoices(any(), anyString(), anyList())).thenReturn(
                new TemplatePipelines.ComponentChoices(List.of("org-ilm"), List.of("legacy-base"), List.of()));
        final Map<String, Object> result = check(args("template", "PUT _index_template/ecs-acme\n"
                                                                  + ToolJson.dumps(body),
                "component_templates", List.of("PUT _component_template/legacy-base\n{\"template\": "
                                               + "{\"mappings\": {}}}")));
        assertThat(JsonValues.strings(result.get("notes")))
                .contains("composed_of lacks 'org-ilm', which standing instructions include",
                        "composed_of has 'legacy-base', which standing instructions exclude");
    }

    @Test
    void testComponentTemplatesGivenOnceAreKeptForTheSession() {
        final Map<String, Map<String, Object>> first = examples.givenComponents(
                List.of("PUT _component_template/ecs-base {\"template\": {}}"), List.of("ecs-base"), null);
        final Map<String, Map<String, Object>> again = examples.givenComponents(List.of(),
                List.of("ecs-base", "other"), null);
        assertThat(first).isEqualTo(again).isEqualTo(Map.of("ecs-base", Map.of("template", Map.of())));
        // Only those the template composes.
        assertThat(examples.givenComponents(List.of(), List.of("other"), null)).isEmpty();
    }

    @Test
    void testATemplateShownForReviewNeedntBeSentAgain() {
        // The agent must not retype the template (and its components) for the call after the review, as they can come
        // back corrupted.
        final String shown = "PUT _index_template/ecs-acme-v2\n{\"index_patterns\": [\"ecs-acme-v2*\"]}";
        memory.showTemplate(shown);
        assertThat(memory.shownTemplate(Consent.reviewId(shown).toUpperCase())).hasValue(shown);
        assertThat(memory.shownTemplate("abc")).isEmpty();
        // Another user's review isn't theirs.
        user("bob");
        assertThat(memory.shownTemplate(Consent.reviewId(shown))).isEmpty();
    }

    @Test
    void testADiscoveryTemplateWaitsForTheUsersExampleLikeAnyOther() {
        final FieldPlan plan = FieldPlan.forDiscovery("stroom-discovery-acme-v1", Discovery.of("json", "ts"));
        destination("stroom-discovery-acme-v1");
        final Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("StreamId", new TemplateCheck.DocValue("number", "7"));
        doc.put("EventId", new TemplateCheck.DocValue("number", "1"));
        doc.put("@timestamp", new TemplateCheck.DocValue("string", "2026-10-01T09:00:00Z"));
        doc.put("host", new TemplateCheck.DocValue("string", "web01"));
        documents = List.of(doc);
        final Map<String, Object> result = propose(args("plan", plan.toJson()));
        // Without an example there is no template to commit: one applied to the cluster unagreed would still be refused
        // at indexing.
        assertThat(result).containsEntry("agreed", false).containsEntry("needs", "example_template")
                .doesNotContainKey("template").doesNotContainKey("dev_tools");
        assertThat(String.valueOf(result.get("hint"))).contains("a sibling discovery index uses")
                .contains("without_example=true");
        // Only when the user says they have none: built from the plan, and they confirm it as shown.
        final Map<String, Object> shown = propose(args("plan", plan.toJson(), "without_example", true));
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        final Map<String, Object> asked = propose(args("plan", plan.toJson(), "without_example", true,
                "reviewed", shown.get("review_id")), user);
        assertThat(formsBeforeCommit(user)).isEmpty();
        assertThat(user.shown()).singleElement().asString().startsWith(COMMIT_QUESTION);
        assertThat(asked).containsEntry("agreed", true)
                .containsEntry("template_name", "stroom-discovery-acme-v1");
        final List<?> notes = (List<?>) asked.get("notes");
        assertThat(notes.getFirst()).isEqualTo("built from the field plan alone: the user has no example index "
                                               + "template");
        // Every sample record has its time: a data stream, as the user's indices are.
        assertThat(String.valueOf(notes.get(1))).startsWith("a data stream:");
    }

    @Test
    void testATemplateNeverTakesTheExamplesOwnName() {
        assertThatThrownBy(() -> TemplateReviews.refuseTheirName("ecs-sibling-v1", "ecs-sibling-v1",
                "ecs-sibling-v1", List.of()))
                .hasMessageContaining("the example index template's own name")
                .hasMessageContaining("Leave template_name out");
        assertThatThrownBy(() -> TemplateReviews.refuseTheirName("ecs-sibling-v1", null, "ecs-sibling-v1",
                List.of()))
                .hasMessageContaining("The index name is the example's: rename_index");
        assertThatThrownBy(() -> TemplateReviews.refuseTheirName("ecs@mappings", "ecs@mappings", "ecs-sibling-v1",
                List.of("ecs@mappings")))
                .hasMessageContaining("a component template's name");
        TemplateReviews.refuseTheirName("acme-v1", null, "ecs-sibling-v1", List.of("ecs@mappings"));
    }

    @Test
    void testATemplateForAnIndexNameBuiltFromValuesMatchesTheIndicesItMakes() {
        // Otherwise 'ecs-windows{_suffix}v1*' could be the pattern (matching no index) and the name, its commit
        // button dropped.
        assertThat(IndexingHelpers.templateTarget("acme-v1")).isEqualTo(new TemplateTarget("acme-v1", "acme-v1"));
        assertThat(IndexingHelpers.templateTarget("ecs-windows-{_suffix}-v1"))
                .isEqualTo(new TemplateTarget("ecs-windows-v1", "ecs-windows-*-v1"));
        assertThat(IndexingHelpers.templateTarget("stroom-index-{_year}"))
                .isEqualTo(new TemplateTarget("stroom-index", "stroom-index-*"));
    }

    @Test
    void testTheIndexDocAndThePipelineMustNameTheSameIndex() {
        final String build = ProcessingWorld.BUILD;
        world.world.inBuild(build, ElasticIndexDoc.TYPE, "ACME-ES", "i");
        indexDoc("acme-v1");
        final DocRef ix = new DocRef("Pipeline", "ix", "ACME-Indexing");
        world.pipeline(ix, true, null);
        writes("ix", "acme-test");
        final BuildIndexes indexes = new BuildIndexes(world.world.guard(), world.world.pipelineShapes,
                world.world.documentAccess, world.pipelineDocs, null, Mockito.mock(BuildPlan.class));
        assertThat(indexes.otherIndex(build, "acme-test", "ix")).hasValueSatisfying(said -> assertThat(said)
                .contains("writes to 'acme-test'").contains("'ACME-ES' names 'acme-v1'"));
        assertThat(indexes.otherIndex(build, "acme-v1", "ix")).isEmpty();
        // A second index of the build, its doc to come (e2e_elastic_handover): the doc there is another
        // pipeline's.
        world.pipeline(new DocRef("Pipeline", "ix2", "ACME-Flat"), true, null);
        writes("ix", "acme-v1");
        writes("ix2", "acme-v1");
        assertThat(indexes.otherIndex(build, "acme-flat-v1", "ix2")).isEmpty();
        // Outside a build: nothing to compare.
        assertThat(indexes.otherIndex(null, "acme-test", null)).isEmpty();
        // A doc naming a pattern takes each index under it; a name built from values, each it makes.
        writes("ix", "acme-test");
        writes("ix2", "acme-test");
        indexDoc("acme-*");
        assertThat(indexes.otherIndex(build, "acme-v1", null)).isEmpty();
        indexDoc("acme-2026");
        assertThat(indexes.otherIndex(build, "acme-{_year}", null)).isEmpty();
    }

    // A Stroom flat example whose emails are objects (Email.Recipient.Id): the template built from it keeps them as
    // objects, maps them as the example does, and takes the example's settings and priority, with no ecs@mappings.
    @Test
    void testAFlatExampleWithObjectFieldsKeepsThemAsObjects() {
        keepingExamples("MAIL");
        final String flat = """
                PUT _index_template/mail-relay-v1
                {"index_patterns": ["mail-relay-v1*"], "priority": 150,
                 "template": {"settings": {"index": {"number_of_shards": 1, "number_of_replicas": 0,
                                                     "refresh_interval": "5s", "codec": "best_compression"}},
                              "mappings": {"dynamic": true, "properties": {
                                "StreamId": {"type": "long"}, "EventId": {"type": "long"},
                                "EventTime": {"type": "date"},
                                "UserId": {"type": "keyword", "ignore_above": 256},
                                "SourceIp": {"type": "ip"},
                                "Email": {"type": "object", "properties": {
                                  "Sender": {"type": "object", "properties": {
                                    "Id": {"type": "keyword", "ignore_above": 256}}},
                                  "Recipient": {"type": "object", "properties": {
                                    "Id": {"type": "keyword", "ignore_above": 256},
                                    "Domain": {"type": "keyword", "ignore_above": 256}}}}}}}}}""";
        documents = TemplateCheck.jsonXmlDocuments("""
                <?xml version="1.1"?><array xmlns="http://www.w3.org/2005/xpath-functions">
                <map><number key="StreamId">7</number><number key="EventId">1</number><string key="EventTime">\
                2026-09-28T10:00:00.000Z</string><string key="UserId">alice</string>\
                <string key="SourceIp">10.0.0.1</string><string key="Verdict">clean</string>\
                <map key="Email"><map key="Sender"><string key="Id">alice@corp.example</string></map>\
                <map key="Recipient"><string key="Id">bob@partner.example</string>\
                <string key="Domain">partner.example</string></map></map></map></array>""".strip());
        final FieldPlan plan = FieldPlan.of("elasticsearch", "whatever", "EventTime", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"), PlannedField.of("EventId", "id", "@EventId"),
                PlannedField.of("EventTime", "date", "EventTime/TimeCreated"),
                PlannedField.of("UserId", "keyword", "EventSource/User/Id"),
                PlannedField.of("SourceIp", "ip", "EventSource/Client/IPAddress"),
                PlannedField.of("Verdict", "keyword", "EventDetail/Send/Data[@Name='verdict']/@Value"),
                PlannedField.of("Email.Sender.Id", "keyword", "EventDetail/Send/Source/User/Id"),
                PlannedField.of("Email.Recipient.Id", "keyword", "EventDetail/Send/Destination/User/Id"),
                PlannedField.of("Email.Recipient.Domain", "keyword", "EventDetail/Send/Destination/User/Domain")));
        final ProposeIndexTemplateTool tool = proposeTool();
        tool.setConsent(world.feeds.consent);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final Map<String, Object> shown = run(tool, ToolName.PROPOSE_INDEX_TEMPLATE.id(), args("pipeline_uuid", "p1",
                "plan", plan.toJson(), "example_template", flat), user);

        assertThat(shown).containsEntry("agreed", true);
        @SuppressWarnings("unchecked") final Map<String, Object> template = (Map<String, Object>) shown.get("template");
        assertThat(template).doesNotContainKey("composed_of").containsEntry("priority", 150);
        final Map<String, Map<String, Object>> mapped = TemplateMappings.readMappingFields(template);
        assertThat(mapped.get("Email")).containsEntry("type", "object");
        assertThat(mapped.get("Email.Recipient")).containsEntry("type", "object");
        assertThat(mapped.get("Email.Recipient.Domain")).containsEntry("type", "keyword")
                .containsEntry("ignore_above", 256);
        // New to the index, mapped as the example maps keywords.
        assertThat(mapped.get("Verdict")).containsEntry("ignore_above", 256);
        assertThat(mapped).doesNotContainKey("Email.Recipient.Id.keyword");
    }

    // The world's own examples, kept in its build, whose feeds are those given (none: a build with no feed yet).
    // The documents are those EXAMPLE's template fits (it is strict): without source.ip.
    private void keepingExamples(final String... feeds) {
        world.feeds.facts.sources = List.of(feeds);
        documents = withoutSourceIp();
        examples = new IndexExamples(world.world.documentAccess, null, null, null, world.world.guard(),
                world.feeds.plan, memory, new DocumentWrites(world.world.documentAccess));
    }

    private static List<Map<String, Object>> withoutSourceIp() {
        return DOCS.stream().map(doc -> {
            final Map<String, Object> copy = new LinkedHashMap<>(doc);
            copy.remove("source.ip");
            return copy;
        }).toList();
    }

    // The good template composed of the given component templates.
    private static Map<String, Object> composedTemplate(final String... components) {
        final Map<String, Object> body = template(good());
        body.put("composed_of", List.of(components));
        return body;
    }

    private String keptDocUuid() {
        return world.world.guard().folderContents(ProcessingWorld.BUILD).stream()
                .filter(doc -> "ACME - Example index template".equals(doc.name()))
                .findFirst()
                .orElseThrow()
                .docRef()
                .getUuid();
    }

    // A template agreed for the pipeline, as TemplateReviews keeps it.
    private void agreed(final String index, final String devTools, final String xslt) {
        agreed(index, devTools, xslt, Map.of());
    }

    // A template agreed for the pipeline, as TemplateReviews keeps it, with more kept.
    private void agreed(final String index,
                        final String devTools,
                        final String xslt,
                        final Map<String, Object> extra) {
        final Map<String, Object> agreed = new LinkedHashMap<>();
        agreed.put("name", index);
        agreed.put("index", index);
        agreed.put("cluster", "ES_DEV");
        agreed.put("component_templates", List.of());
        agreed.put("xslt", xslt);
        agreed.put("agreed", "2026-12-06T09:00:00Z");
        agreed.put("dev_tools", devTools);
        agreed.putAll(extra);
        world.world.docs.put(P1.getUuid(), world.pipelineDoc(P1.getUuid()).copy()
                .description(KeptMapping.withAgreedTemplate("Indexes Acme.", agreed)).build());
    }

    // The indexing pipeline p1 running an XSLT of this code.
    private void indexingCode(final String code) {
        indexingCode(code, null);
    }

    // The indexing pipeline p1 running an XSLT of this code, saved from this plan (null for none kept).
    private void indexingCode(final String code, final FieldPlan plan) {
        final DocRef xslt = new DocRef(XsltDoc.TYPE, "ix", "Acme indexing");
        world.world.docs.put(xslt.getUuid(), XsltDoc.builder().uuid(xslt.getUuid()).name(xslt.getName())
                .version("v0").data(code).description(plan == null
                        ? null
                        : KeptMapping.withMapping("", "index", plan.toJson())).build());
        world.layers(P1.getUuid(), world.layer(P1.getUuid(), "xsltFilter", "XSLTFilter", "elasticIndexingFilter",
                        "ElasticIndexingFilter")
                .property("xsltFilter", "xslt", xslt)
                .property("elasticIndexingFilter", "indexName", "ecs-acme-v2")
                .property("elasticIndexingFilter", "cluster", ProcessingWorld.CLUSTER));
    }

    private Optional<String> agreementProblem() {
        final Map<String, Object> destination = new LinkedHashMap<>();
        destination.put("index name", "ecs-acme-v2");
        destination.put("cluster", "ES_DEV");
        return world.agreements.agreementProblem(world.pipelineDoc(P1.getUuid()), destination);
    }

    // The template agreed from the plan, as KeptMapping keeps it.
    private Map<String, Object> agreedBlock() {
        return KeptMapping.readAgreedTemplate(description()).orElseThrow();
    }

    // A plan whose template fits the documents written, with a vendor's own field under its namespace.
    private FieldPlan vendorPlan(final String namespace) {
        documents = withoutSourceIp();
        return FieldPlan.of("elasticsearch", "whatever", "@timestamp", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"), PlannedField.of("EventId", "id", "@EventId"),
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                PlannedField.of("user.name", "keyword", "EventSource/User/Id"),
                PlannedField.of("event.outcome", "keyword", "EventDetail/Authenticate/Outcome/Success"),
                PlannedField.of(namespace + ".vserver", "keyword", "EventDetail/Data[@Name='vserver']/@Value")));
    }

    // The request of the template built from the vendor's plan alone.
    @SuppressWarnings("unchecked")
    private String vendorDevTools(final String namespace) {
        return IndexTemplates.devTools("ecs-acme-v2", (Map<String, Object>) vendorPlan(namespace)
                .withIndexName("ecs-acme-v2").elasticTemplate("ecs-acme-v2", null, true, ecs()).get("body"));
    }

    // The plan the good template maps, by name.
    private static FieldPlan agreedPlan() {
        return FieldPlan.of("elasticsearch", "whatever", "@timestamp", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"), PlannedField.of("EventId", "id", "@EventId"),
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                PlannedField.of("user.name", "keyword", "EventSource/User/Id"),
                PlannedField.of("source.ip", "keyword", "EventSource/Device/IPAddress"),
                PlannedField.of("host.name", "keyword", "EventSource/Device/HostName"),
                PlannedField.of("event.outcome", "keyword", "EventDetail/Authenticate/Outcome/Success")));
    }

    private static FieldPlan plan() {
        return FieldPlan.of("elasticsearch", "whatever", "@timestamp", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"), PlannedField.of("EventId", "id", "@EventId"),
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                PlannedField.of("user.name", "keyword", "EventSource/User/Id"),
                PlannedField.of("event.outcome", "keyword", "EventDetail/Authenticate/Outcome/Success")));
    }

    private void indexDoc(final String indexName) {
        world.world.docs.put("i", ElasticIndexDoc.builder().uuid("i").name("ACME-ES").version("v0")
                .indexName(indexName).build());
    }

    private void writes(final String uuid, final String indexName) {
        world.layers(uuid, world.layer(uuid, "xsltFilter", "XSLTFilter", "elasticIndexingFilter",
                "ElasticIndexingFilter").property("elasticIndexingFilter", "indexName", indexName));
    }

    private void destination(final String index) {
        final Map<String, Object> destination = new LinkedHashMap<>();
        destination.put("index name", index);
        destination.put("cluster", "ES_DEV");
        destination.put(IndexTemplateAgreements.CLUSTER_UUID, "c");
        Mockito.when(pipelines.destination(anyString())).thenReturn(destination);
    }

    private void user(final String uuid) {
        Mockito.when(securityContext.getUserRef()).thenReturn(UserRef.builder().uuid(uuid).build());
    }

    private String description() {
        return world.pipelineDoc(P1.getUuid()).getDescription();
    }

    @Test
    void testOnCommittedCheckItTheToolReadsTheClusterItselfAndIndexingIsNext() {
        final FieldPlan plan = fittingPlan();
        final Map<String, Object> given = args("plan", plan.toJson(), "example_template", EXAMPLE,
                "component_templates", COMPONENTS);
        final Map<String, Object> shown = propose(given);
        // The cluster admin commits it while the form is up: the tool reads the cluster again on the answer.
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true))
                .committing(TemplateReviews.COMMITTED);
        final UserQuestions committing = new UserQuestions() {
            @Override
            public boolean canAsk() {
                return user.canAsk();
            }

            @Override
            public ElicitResult ask(final String toolName,
                                    final String callId,
                                    final String intro,
                                    final Map<String, Object> form) {
                if (String.valueOf(form).contains(TemplateReviews.COMMITTED)) {
                    world.elasticIndexDoc("ecs-acme-v2", "ecs-acme-v2");
                }
                return user.ask(toolName, callId, intro, form);
            }
        };

        final Map<String, Object> agreed = propose(with(given, "reviewed", shown.get("review_id")), committing);

        assertThat(String.valueOf(agreed.get("on_cluster"))).startsWith("'ecs-acme-v2' is committed to cluster ES_DEV");
        assertThat(String.valueOf(agreed.get("hint"))).contains("create_processor_filter next");
        // Nothing left for the cluster admin to copy.
        assertThat(agreed).doesNotContainKey("user_actions");
        // Whether it is on the cluster said first: saved to a file for its size, the result's first lines say it.
        assertThat(new ArrayList<>(agreed.keySet())).startsWith("on_cluster", "agreed", "cluster");
    }

    @Test
    void testOnCommittedCheckItWithNothingOnTheClusterTheUserIsToldSo() {
        final FieldPlan plan = fittingPlan();
        final Map<String, Object> given = args("plan", plan.toJson(), "example_template", EXAMPLE,
                "component_templates", COMPONENTS);
        final Map<String, Object> shown = propose(given);
        // The cluster read, and no template matching the index on it.
        world.elasticIndexDoc("ecs-acme-v2", null);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true))
                .committing(TemplateReviews.COMMITTED);

        final Map<String, Object> agreed = propose(with(given, "reviewed", shown.get("review_id")), user);

        assertThat(agreed).containsEntry("committed", "the user said it is, but the cluster doesn't show it "
                                                      + "(on_cluster)");
        assertThat(String.valueOf(agreed.get("hint"))).contains("tell them what on_cluster says")
                .contains("Don't create_processor_filter before it is on the cluster");
        // The request was shown with the form: no copy of it on the steps card.
        assertThat(agreed).doesNotContainKey("user_actions");
        assertThat(new ArrayList<>(agreed.keySet())).startsWith("on_cluster", "committed", "agreed", "cluster");
        // Asked again in the same call whether to check again, each its own question, until the asks ran out.
        final List<String> checks = checkAgainQuestions(user);
        assertThat(checks).hasSize(TemplateReviews.MAX_COMMIT_ASKS - 1).doesNotHaveDuplicates();
        assertThat(checks.getFirst()).startsWith("Not on the cluster yet: no index template matching 'ecs-acme-v2' "
                                                 + "is on cluster ES_DEV yet. Check again");
    }

    @Test
    void testOnCommittedCheckItTheUserIsAskedToCheckAgainUntilTheTemplateIsThere() {
        final FieldPlan plan = fittingPlan();
        final Map<String, Object> given = args("plan", plan.toJson(), "example_template", EXAMPLE,
                "component_templates", COMPONENTS);
        final Map<String, Object> shown = propose(given);
        world.elasticIndexDoc("ecs-acme-v2", null);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true))
                .committing(TemplateReviews.COMMITTED);
        // The cluster admin commits it while the second question whether to check again is up.
        final UserQuestions committingLate = new UserQuestions() {
            private int checks;

            @Override
            public boolean canAsk() {
                return user.canAsk();
            }

            @Override
            public ElicitResult ask(final String toolName,
                                    final String callId,
                                    final String intro,
                                    final Map<String, Object> form) {
                if (String.valueOf(form).contains(TemplateReviews.CHECK_AGAIN) && ++checks == 2) {
                    world.elasticIndexDoc("ecs-acme-v2", "ecs-acme-v2");
                }
                return user.ask(toolName, callId, intro, form);
            }
        };

        final Map<String, Object> agreed = propose(with(given, "reviewed", shown.get("review_id")), committingLate);

        assertThat(String.valueOf(agreed.get("on_cluster"))).startsWith("'ecs-acme-v2' is committed to cluster ES_DEV");
        assertThat(String.valueOf(agreed.get("hint"))).contains("create_processor_filter next");
        assertThat(checkAgainQuestions(user)).hasSize(2);
    }

    @Test
    void testATemplateForEachIndexAnIndexNameWithVariablesWritesToIsEachCheckedAgainstTheAgreedOne() {
        // The cluster admin commits one template per retention in the agreed one's place, each composed of the
        // shared component holding the plan's mappings.
        final Map<String, Object> given = args("plan", fittingPlan().toJson(), "example_template", EXAMPLE,
                "component_templates", COMPONENTS);
        final Map<String, Object> shown = propose(given);
        propose(with(given, "reviewed", shown.get("review_id")), BuildToolCalls.user(Map.of("value", true))
                .committing(TemplateReviews.COMMITTED).checkingAgain(TemplateReviews.NOT_YET));
        assertThat(KeptMapping.readAgreedTemplate(description())).isPresent();
        final String devTools = String.valueOf(shown.get("dev_tools"));
        final Map<String, ClusterTemplates.OnCluster> each = new LinkedHashMap<>();
        each.put("ecs-acme-rs-v2", theirOwn(devTools, "acme-short", "keyword"));
        each.put("ecs-acme-std-v2", theirOwn(devTools, "acme-long", "keyword"));

        final ClusterTemplates.OnCluster fitting = ClusterTemplates.OnCluster.combined(each);
        assertThat(fitting.several()).isTrue();
        final TemplateFit.Fit fit = reviews.fitEach(fitting, "ecs-acme-v2", P1.getUuid()).orElseThrow();
        assertThat(fit.refused()).isEmpty();

        // user.name mapped as text by the long retention's template alone: refused, naming it and its index.
        each.put("ecs-acme-std-v2", theirOwn(devTools, "acme-long", "text"));
        final TemplateFit.Fit misfit = reviews.fitEach(ClusterTemplates.OnCluster.combined(each), "ecs-acme-v2",
                P1.getUuid()).orElseThrow();
        assertThat(misfit.refused()).singleElement().asString()
                .startsWith("'acme-long' ('ecs-acme-std-v2'): ")
                .contains("user.name");

        // The agreed template applying to every index leaves nothing to check.
        each.replaceAll((index, read) -> new ClusterTemplates.OnCluster(ClusterTemplates.State.APPLIES,
                "ecs-acme-v2", List.of(), null, null, read.body(), read.components()));
        assertThat(reviews.fitEach(ClusterTemplates.OnCluster.combined(each), "ecs-acme-v2", P1.getUuid()))
                .isEmpty();
    }

    @Test
    void testNotYetToCheckingAgainEndsTheCallToWaitForTheUser() {
        final FieldPlan plan = fittingPlan();
        final Map<String, Object> given = args("plan", plan.toJson(), "example_template", EXAMPLE,
                "component_templates", COMPONENTS);
        final Map<String, Object> shown = propose(given);
        world.elasticIndexDoc("ecs-acme-v2", null);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true))
                .committing(TemplateReviews.COMMITTED)
                .checkingAgain(TemplateReviews.NOT_YET);

        final Map<String, Object> agreed = propose(with(given, "reviewed", shown.get("review_id")), user);

        assertThat(agreed).containsEntry("committed", "not yet, as the user said");
        assertThat(String.valueOf(agreed.get("on_cluster"))).startsWith("no index template matching");
        assertThat(String.valueOf(agreed.get("hint"))).contains("wait for them to say it is");
        assertThat(checkAgainQuestions(user)).hasSize(1);
    }

    @Test
    void testACheckThatCannotReadTheClusterIsNotAskedAgain() {
        final FieldPlan plan = fittingPlan();
        final Map<String, Object> given = args("plan", plan.toJson(), "example_template", EXAMPLE,
                "component_templates", COMPONENTS);
        final Map<String, Object> shown = propose(given);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true))
                .committing(TemplateReviews.COMMITTED);

        final Map<String, Object> agreed = propose(with(given, "reviewed", shown.get("review_id")), user);

        assertThat(String.valueOf(agreed.get("on_cluster"))).startsWith("not known:");
        assertThat(checkAgainQuestions(user)).isEmpty();
    }

    @Test
    void testOnCommittedCheckItTheUsersOwnTemplatesApplyingByPatternAreCheckedWithTheirComponentsAndKept() {
        // The cluster admin commits templates of their own rather than the agreed one: an index template of another
        // name whose pattern covers the index, its mappings in a component template.
        final Map<String, Object> given = args("plan", fittingPlan().toJson(), "example_template", EXAMPLE,
                "component_templates", COMPONENTS);
        final Map<String, Object> shown = propose(given);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true))
                .committing(TemplateReviews.COMMITTED).showingTables();

        final Map<String, Object> agreed = propose(with(given, "reviewed", shown.get("review_id")),
                committingTheirOwn(user, String.valueOf(shown.get("dev_tools")), "keyword"));

        assertThat(String.valueOf(agreed.get("on_cluster"))).isEqualTo(
                "'acme-hot' is committed to cluster ES_DEV and applies to 'ecs-acme-v2' in place of the agreed "
                + "'ecs-acme-v2' (read through Elastic Index 'ecs-acme-v2'): it maps the plan's fields as agreed");
        assertThat(agreed).containsEntry("committed_template", "acme-hot").doesNotContainKey("user_actions");
        assertThat(String.valueOf(agreed.get("hint"))).contains("create_processor_filter next");
        // Kept with the agreed template, so the approval says it and offers nothing more to commit.
        assertThat(KeptMapping.readAgreedTemplate(description()).orElseThrow())
                .containsEntry(TemplateReviews.COMMITTED_AS, "acme-hot");
        assertThat(commitQuestions(user)).hasSize(1);
    }

    @Test
    void testOnCommittedCheckItTheUsersOwnTemplatesAreReadWithTheClusterConnectionBeforeAnyIndexDocNamesTheIndex() {
        // As builds go, the Elastic Index doc is made once the index holds documents: before then the pipeline's
        // cluster is read with its own connection.
        final Map<String, Object> given = args("plan", fittingPlan().toJson(), "example_template", EXAMPLE,
                "component_templates", COMPONENTS);
        final Map<String, Object> shown = propose(given);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true))
                .committing(TemplateReviews.COMMITTED).showingTables();

        final Map<String, Object> agreed = propose(with(given, "reviewed", shown.get("review_id")),
                committingTheirOwn(user, String.valueOf(shown.get("dev_tools")), false, "keyword"));

        assertThat(String.valueOf(agreed.get("on_cluster"))).isEqualTo(
                "'acme-hot' is committed to cluster ES_DEV and applies to 'ecs-acme-v2' in place of the agreed "
                + "'ecs-acme-v2' (read with the cluster's connection): it maps the plan's fields as agreed");
        assertThat(KeptMapping.readAgreedTemplate(description()).orElseThrow())
                .containsEntry(TemplateReviews.COMMITTED_AS, "acme-hot");
    }

    @Test
    @SuppressWarnings("unchecked")
    void testOnCommittedCheckItTheUsersOwnTemplateMappingAFieldOtherwiseIsShownAboveTheSameQuestionAskedAgain() {
        final Map<String, Object> given = args("plan", fittingPlan().toJson(), "example_template", EXAMPLE,
                "component_templates", COMPONENTS);
        final Map<String, Object> shown = propose(given);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true))
                .committing(TemplateReviews.COMMITTED).showingTables();

        final Map<String, Object> agreed = propose(with(given, "reviewed", shown.get("review_id")),
                committingTheirOwn(user, String.valueOf(shown.get("dev_tools")), "long"));

        assertThat(agreed).containsEntry("committed", "the user's own template applies, but doesn't fit the plan "
                                                      + "(template_fit)");
        assertThat((List<String>) ((Map<String, Object>) agreed.get(TemplateReviews.TEMPLATE_FIT)).get("refused"))
                .containsExactly("user.name: their template maps it as long, the plan as keyword");
        assertThat(String.valueOf(agreed.get("hint"))).contains("hold indexing until the cluster admin changes it")
                .contains("Don't create_processor_filter before it is on the cluster");
        // What doesn't fit is shown above the request each time it is asked again, each ask its own question, until
        // the asks run out.
        final List<String> askedAgain = commitQuestions(user).stream()
                .filter(question -> question.startsWith("Has the cluster admin changed their templates"))
                .toList();
        assertThat(askedAgain).hasSize(TemplateReviews.MAX_COMMIT_ASKS - 1).doesNotHaveDuplicates();
        assertThat(askedAgain.getFirst()).endsWith("(2 of " + TemplateReviews.MAX_COMMIT_ASKS + ")");
        assertThat(user.chat()).anyMatch(shownText -> shownText.contains(
                "### Index template 'acme-hot' doesn't fit the plan\n\n'acme-hot' applies to 'ecs-acme-v2' in "
                + "place of the agreed 'ecs-acme-v2', and maps these fields otherwise:\n\n- **user.name:** their "
                + "template maps it as long, the plan as keyword\n"));
        assertThat(KeptMapping.readAgreedTemplate(description()).orElseThrow())
                .doesNotContainKey(TemplateReviews.COMMITTED_AS);
    }

    @Test
    void testTheUsersOwnTemplateFixedWhileAskedAgainIsCheckedAgainAndKept() {
        final Map<String, Object> given = args("plan", fittingPlan().toJson(), "example_template", EXAMPLE,
                "component_templates", COMPONENTS);
        final Map<String, Object> shown = propose(given);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true))
                .committing(TemplateReviews.COMMITTED).showingTables();

        final Map<String, Object> agreed = propose(with(given, "reviewed", shown.get("review_id")),
                committingTheirOwn(user, String.valueOf(shown.get("dev_tools")), "long", "keyword"));

        assertThat(agreed).containsEntry("committed_template", "acme-hot");
        assertThat(commitQuestions(user)).filteredOn(question -> question.contains("(2 of ")).hasSize(1);
        assertThat(commitQuestions(user)).noneMatch(question -> question.contains("(3 of "));
        assertThat(KeptMapping.readAgreedTemplate(description()).orElseThrow())
                .containsEntry(TemplateReviews.COMMITTED_AS, "acme-hot");
    }

    // A user answering the forms whose cluster admin, each time the question whether the template is committed is
    // up, commits templates of their own in the agreed one's place (user.name typed as given, the last type for the
    // rest of the asks), read through the build's Elastic Index doc.
    private UserQuestions committingTheirOwn(final BuildToolCalls.FormUser user,
                                             final String agreedDevTools,
                                             final String... userNameTypes) {
        return committingTheirOwn(user, agreedDevTools, true, userNameTypes);
    }

    // As above, read through the build's Elastic Index doc, or with the pipeline's cluster's connection where no doc
    // names the index yet.
    private UserQuestions committingTheirOwn(final BuildToolCalls.FormUser user,
                                             final String agreedDevTools,
                                             final boolean throughIndexDoc,
                                             final String... userNameTypes) {
        return new UserQuestions() {
            private int commits;

            @Override
            public boolean canAsk() {
                return user.canAsk();
            }

            @Override
            public ElicitResult ask(final String toolName,
                                    final String callId,
                                    final String intro,
                                    final Map<String, Object> form) {
                if (String.valueOf(form).contains(TemplateReviews.COMMITTED)) {
                    theirOwnCommitted(agreedDevTools, userNameTypes[Math.min(commits++, userNameTypes.length - 1)],
                            throughIndexDoc);
                }
                return user.ask(toolName, callId, intro, form);
            }

            @Override
            public boolean canShow() {
                return user.canShow();
            }

            @Override
            public boolean show(final String toolName, final String callId, final String key, final String markdown) {
                return user.show(toolName, callId, key, markdown);
            }
        };
    }

    // The user's own templates on the cluster: 'acme-hot' (a pattern covering the index, a higher priority)
    // composed of the agreed template's components and 'acme-fields', which holds the agreed template's mappings,
    // user.name typed as given.
    private void theirOwnCommitted(final String agreedDevTools,
                                   final String userNameType,
                                   final boolean throughIndexDoc) {
        final ClusterTemplates.OnCluster theirs = theirOwn(agreedDevTools, "acme-hot", userNameType);
        if (throughIndexDoc) {
            world.elasticIndexDoc("ecs-acme-v2", "acme-hot", theirs.body());
            world.clusterComponentsRead.put("ix-ecs-acme-v2", theirs.components());
        } else {
            world.clusterTemplateFor("ecs-acme-v2", "acme-hot", theirs.body());
            world.clusterComponentsRead.put("ecs-acme-v2", theirs.components());
        }
    }

    // A template of the user's own applying, as read from the cluster: composed of the agreed template's components
    // and 'acme-fields', which holds the agreed template's mappings, user.name typed as given.
    @SuppressWarnings("unchecked")
    private static ClusterTemplates.OnCluster theirOwn(final String agreedDevTools,
                                                       final String templateName,
                                                       final String userNameType) {
        final IndexTemplates.NamedTemplate agreed = IndexTemplates.parseTemplate(agreedDevTools);
        final Map<String, Object> mappings = (Map<String, Object>) ToolJson.loads(ToolJson.dumps(JsonValues.mapAt(
                JsonValues.mapAt(agreed.body(), "template"), "mappings")));
        JsonValues.mapAt(JsonValues.mapAt(JsonValues.mapAt(mappings, "properties"), "user"), "properties")
                .put("name", Map.of("type", userNameType));
        final List<String> composedOf = new ArrayList<>(JsonValues.strings(agreed.body().get("composed_of")));
        final Map<String, Map<String, Object>> agreedComponents = IndexTemplates.parseComponentTemplates(COMPONENTS);
        final List<ComponentTemplate> components = new ArrayList<>();
        composedOf.forEach(name -> components.add(new ComponentTemplate(name, ElasticIndexTemplates.Status.OK,
                ToolJson.dumps(agreedComponents.get(name)), null)));
        components.add(new ComponentTemplate("acme-fields", ElasticIndexTemplates.Status.OK,
                ToolJson.dumps(Map.of("template", Map.of("mappings", mappings))), null));
        composedOf.add("acme-fields");
        final Map<String, Object> theirs = new LinkedHashMap<>();
        theirs.put("index_patterns", List.of("ecs-acme-*"));
        theirs.put("priority", 500);
        theirs.put("composed_of", composedOf);
        theirs.put("template", Map.of("settings", Map.of("index", Map.of("lifecycle", Map.of("name", "hot-30d")))));
        return new ClusterTemplates.OnCluster(ClusterTemplates.State.APPLIES, templateName, List.of(), null, null,
                ToolJson.dumps(theirs), components);
    }

    // The questions whether the agreed template is committed, in order.
    private static List<String> commitQuestions(final BuildToolCalls.FormUser user) {
        final List<String> questions = new ArrayList<>();
        for (int i = 0; i < user.shown().size(); i++) {
            if (String.valueOf(user.schemas().get(i)).contains(TemplateReviews.COMMITTED)) {
                questions.add(user.shown().get(i));
            }
        }
        return questions;
    }

    // The questions whether to read the cluster again, in order.
    private static List<String> checkAgainQuestions(final BuildToolCalls.FormUser user) {
        final List<String> questions = new ArrayList<>();
        for (int i = 0; i < user.shown().size(); i++) {
            if (String.valueOf(user.schemas().get(i)).contains(TemplateReviews.CHECK_AGAIN)) {
                questions.add(user.shown().get(i));
            }
        }
        return questions;
    }

    // The forms shown, but the question whether the agreed template is committed, which follows its agreement.
    private static List<String> beforeCommit(final List<String> shown) {
        return shown.stream().filter(form -> !form.startsWith(COMMIT_QUESTION)).toList();
    }

    private static List<Map<String, Object>> formsBeforeCommit(final BuildToolCalls.FormUser user) {
        return user.forms().stream()
                .filter(form -> !String.valueOf(form.get("summary")).startsWith(COMMIT_QUESTION))
                .toList();
    }

    private Map<String, Object> propose(final Map<String, Object> arguments) {
        return run(proposeTool(), ToolName.PROPOSE_INDEX_TEMPLATE.id(), with(arguments, "pipeline_uuid", "p1"),
                UserQuestions.NONE);
    }

    @Test
    void testInStroomAiTheChatShowsTheTemplateUnderReviewItself() {
        // Told to print the template and call again without waiting, the agent may call again at once, and the form
        // must not ask the user to confirm a template never shown. The chat shows dev_tools itself.
        final FieldPlan plan = FieldPlan.of("elasticsearch", "whatever", "@timestamp", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"), PlannedField.of("EventId", "id", "@EventId"),
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                PlannedField.of("user.name", "keyword", "EventSource/User/Id"),
                PlannedField.of("event.outcome", "keyword", "EventDetail/Authenticate/Outcome/Success")));
        documents = DOCS.stream().map(doc -> {
            final Map<String, Object> copy = new LinkedHashMap<>(doc);
            copy.remove("source.ip");
            return copy;
        }).toList();
        final Map<String, Object> given = with(args("plan", plan.toJson(), "example_template", EXAMPLE,
                "component_templates", COMPONENTS), "pipeline_uuid", "p1", "events_stream_ids", List.of(8));
        final ToolResult result = ShownFirst.execute(proposeTool(), call(ToolName.PROPOSE_INDEX_TEMPLATE.id(), given),
                ToolCallContext.builder(ToolSession.chat(7))
                        .userQuestions(UserQuestions.NONE)
                        .links(StroomLinks.absolute("https://stroom.example"))
                        .build());
        assertThat(result.isError()).as(result.text()).isFalse();
        final Map<String, Object> shown = BuildToolCalls.json(result.text());

        assertThat(shown).containsEntry("status", "needs_review").containsKey("dev_tools");
        assertThat(String.valueOf(shown.get("hint"))).contains("is shown to the user in the chat")
                .doesNotContain("json code block")
                .contains("reviewed='" + shown.get("review_id") + "'");
    }

    private Map<String, Object> propose(final Map<String, Object> arguments, final UserQuestions user) {
        return run(proposeTool(), ToolName.PROPOSE_INDEX_TEMPLATE.id(), with(arguments, "pipeline_uuid", "p1"), user);
    }

    private Map<String, Object> check(final Map<String, Object> arguments) {
        return check(arguments, UserQuestions.NONE);
    }

    private Map<String, Object> check(final Map<String, Object> arguments, final UserQuestions user) {
        return run(checkTool(), ToolName.CHECK_INDEX_TEMPLATE.id(), with(arguments, "pipeline_uuid", "p1"), user);
    }

    private Map<String, Object> run(final stroom.ai.impl.tools.StroomTool tool,
                                    final String name,
                                    final Map<String, Object> arguments,
                                    final UserQuestions user) {
        final Map<String, Object> withStreams = with(arguments, "events_stream_ids", List.of(8));
        final ToolResult result = ShownFirst.execute(tool, call(name, withStreams), context(user));
        assertThat(result.isError()).as(result.text()).isFalse();
        return BuildToolCalls.json(result.text());
    }

    // The refusal of a call without forms.
    private String refused(final stroom.ai.impl.tools.StroomTool tool,
                           final String name,
                           final Map<String, Object> arguments) {
        final ToolResult result = ShownFirst.execute(tool, call(name, with(with(arguments, "pipeline_uuid", "p1"),
                "events_stream_ids", List.of(8))), context(UserQuestions.NONE));
        assertThat(result.isError()).as(result.text()).isTrue();
        return result.text();
    }

    private ProposeIndexTemplateTool proposeTool() {
        return new ProposeIndexTemplateTool(plans, examples, inputs, buildIndexes, pipelines, reviews,
                world.existingIndexes, world.productionIndexes, new FeedingPlanMerges(indexSurveys));
    }

    private CheckIndexTemplateTool checkTool() {
        return new CheckIndexTemplateTool(plans, examples, inputs, buildIndexes, pipelines, reviews, memory,
                new TemplateOverlaps(new PipelineIndex(() -> world.feeds.docFinder, world.world.documentAccess),
                        world.world.documentAccess));
    }

    private static ToolCall call(final String name, final Map<String, Object> arguments) {
        return BuildToolCalls.call(name, JsonUtil.writeValueAsString(arguments, false));
    }

    // A plan whose template fits the documents the pipeline writes (those without source.ip).
    private FieldPlan fittingPlan() {
        documents = DOCS.stream().map(doc -> {
            final Map<String, Object> copy = new LinkedHashMap<>(doc);
            copy.remove("source.ip");
            return copy;
        }).toList();
        return FieldPlan.of("elasticsearch", "whatever", "@timestamp", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"), PlannedField.of("EventId", "id", "@EventId"),
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                PlannedField.of("user.name", "keyword", "EventSource/User/Id"),
                PlannedField.of("event.outcome", "keyword", "EventDetail/Authenticate/Outcome/Success")));
    }

    // A call in Stroom AI's chat, whose forms the user answers.
    private static ToolCallContext chatContext(final UserQuestions user) {
        return ToolCallContext.builder(ToolSession.chat(1))
                .userQuestions(user)
                .links(StroomLinks.absolute("https://stroom.example"))
                .build();
    }

    private static ToolCallContext context(final UserQuestions user) {
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-session-1",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                .userQuestions(user)
                .links(StroomLinks.absolute("https://stroom.example"))
                .build();
    }

    private static Map<String, Object> args(final Object... pairs) {
        final Map<String, Object> arguments = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            arguments.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return arguments;
    }

    private static Map<String, Object> with(final Map<String, Object> arguments, final Object... pairs) {
        final Map<String, Object> out = new LinkedHashMap<>(arguments);
        out.putAll(args(pairs));
        return out;
    }

    private static Map<String, Object> good() {
        final Map<String, Object> good = new LinkedHashMap<>();
        good.put("StreamId", Map.of("type", "long"));
        good.put("EventId", Map.of("type", "long"));
        good.put("@timestamp", Map.of("type", "date"));
        good.put("user", Map.of("properties", Map.of("name", Map.of("type", "keyword"))));
        good.put("source", Map.of("properties", Map.of("ip", Map.of("type", "keyword"))));
        good.put("event", Map.of("properties", Map.of("outcome", Map.of("type", "boolean"))));
        good.put("host", Map.of("properties", Map.of("name", Map.of("type", "keyword"))));
        return good;
    }

    private static Map<String, Object> template(final Map<String, Object> properties) {
        final Map<String, Object> mappings = new LinkedHashMap<>();
        mappings.put("dynamic", false);
        mappings.put("properties", properties);
        final Map<String, Object> body = new LinkedHashMap<>();
        body.put("index_patterns", new ArrayList<>(List.of("ecs-acme-v2*")));
        body.put("template", Map.of("mappings", mappings));
        return body;
    }

    private static EcsSchema ecs() {
        return EcsSchema.from(new BundledKnowledge()).orElseThrow();
    }
}
