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

import stroom.ai.api.ElasticClusterTests.TestResult;
import stroom.ai.api.ElasticIndexPresence;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.PlannedField;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.docref.DocRef;
import stroom.index.shared.AddField;
import stroom.index.shared.IndexFieldImpl;
import stroom.index.shared.LuceneIndexDoc;
import stroom.pipeline.shared.PipelineDoc;
import stroom.query.api.datasource.FieldType;
import stroom.search.elastic.shared.ElasticClusterDoc;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;

/// create_index_doc: the build's index doc, made from a field plan or given the plan's new fields.
class TestCreateIndexDocTool {

    private final IndexingWorld world = new IndexingWorld();
    private DocRef cluster;

    @BeforeEach
    void cluster() {
        cluster = world.cluster("dev", "ES_DEV");
        Mockito.when(world.clusterTests.test(any())).thenReturn(new TestResult(true, "ES_DEV 8.15"));
    }

    @Test
    void theIndexDocReplyNamesTheIndexAsTheUserCorrectedIt() {
        // The user renames the index in the form and the doc takes it; the reply must not keep the old name, which
        // the agent would then offer back to the user as what the doc held.
        final Map<String, Object> made = call(elastic("stroom-twitter-onboard-test"), world.forms(question ->
                Map.of("name", "TWITTER-ECS", "index_name", "stroom-ecs-twitter-v1")));
        assertThat(made.get("index name")).isEqualTo("stroom-ecs-twitter-v1");
        final ElasticIndexDoc doc = (ElasticIndexDoc) world.world.docs.get(String.valueOf(made.get("uuid")));
        assertThat(doc.getIndexName()).isEqualTo("stroom-ecs-twitter-v1");
        assertThat(doc.getClusterRef().getUuid()).isEqualTo("dev");
        assertThat(made.get("test")).isEqualTo(Map.of("result", Map.of("ok", true, "message", "ES_DEV 8.15")));
    }

    @Test
    void theIndexNameOfferedIsTheNextFreeVersionWithWhy() {
        // The agent planned v1 and invented v1/v2 choices of its own; an Elastic Index doc outside the build already
        // names v1, so the form offers v2 and says why.
        world.elasticIndex("old", "Azure-Messaging-V1", "stroom-ecs-azure-messaging-v1", cluster, false);
        final CreateIndexDocTool tool = world.createTool();
        tool.setIndexVersions(() -> new IndexVersions(world.processing.productionIndexes,
                () -> (clusterRef, indexName) -> ElasticIndexPresence.Presence.absent()));

        final ToolResult result = ShownFirst.execute(tool, BuildToolCalls.call(ToolName.CREATE_INDEX_DOC.id(),
                ToolJson.dumps(elastic("stroom-ecs-azure-messaging-v1"))), world.forms(question -> null));

        assertThat(result.isError()).as(result.text()).isFalse();
        final Map<String, Object> made = BuildToolCalls.json(result.text());
        assertThat(made.get("index name")).isEqualTo("stroom-ecs-azure-messaging-v2");
        assertThat(String.valueOf(made.get("index_version"))).isEqualTo("v2, the next free version: v1 is in use "
                + "(Elastic Index doc 'Azure-Messaging-V1' names 'stroom-ecs-azure-messaging-v1'). Cluster ES_DEV "
                + "couldn't be checked for its index templates (Index templates can't be listed here)");
        assertThat(((ElasticIndexDoc) world.world.docs.get(String.valueOf(made.get("uuid")))).getIndexName())
                .isEqualTo("stroom-ecs-azure-messaging-v2");
        // Said where the user sees it, above the form.
        assertThat(world.shownFirst).singleElement().asString().contains("stroom-ecs-azure-messaging-v2",
                "v1 is in use");
    }

    @Test
    void anIndexNameNotNamedAsThePlansConventionIsOfferedTheConventionalNameWithWhy() {
        // The agent passed the build's name as the index name, and the form offered it.
        world.elasticIndex("old", "Azure-Audit-V1", "stroom-ecs-azure-audit-v1", cluster, false);
        final CreateIndexDocTool tool = world.createTool();
        tool.setIndexVersions(() -> new IndexVersions(world.processing.productionIndexes,
                () -> (clusterRef, indexName) -> ElasticIndexPresence.Presence.absent()));
        final FieldPlan plan = FieldPlan.of("elasticsearch", "azure-audit-v1.0", "@timestamp", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"))).withConvention("ecs", List.of());
        world.plans.confirm(IndexingWorld.BUILD, plan);
        final Map<String, Object> arguments = elastic("azure-audit-v1.0");
        arguments.put("plan", plan.toJson());

        final ToolResult result = ShownFirst.execute(tool, BuildToolCalls.call(ToolName.CREATE_INDEX_DOC.id(),
                ToolJson.dumps(arguments)), world.forms(question -> null));

        assertThat(result.isError()).as(result.text()).isFalse();
        final Map<String, Object> made = BuildToolCalls.json(result.text());
        assertThat(made.get("index name")).isEqualTo("stroom-ecs-azure-audit-v2");
        assertThat(String.valueOf(made.get("index naming"))).startsWith("'azure-audit-v1.0' isn't named as the ecs "
                                                                       + "convention names indexes");
        assertThat(((ElasticIndexDoc) world.world.docs.get(String.valueOf(made.get("uuid")))).getIndexName())
                .isEqualTo("stroom-ecs-azure-audit-v2");
        // Said where the user sees it, above the form.
        assertThat(world.shownFirst).singleElement().asString().contains("stroom-ecs-azure-audit-v2",
                "isn't named as the ecs convention");
    }

    @Test
    void aClusterPickedInTheFormIsCheckedAgainForTheVersionOffered() {
        // v1 was offered as free on the cluster pre-selected; the cluster the user picks already has it.
        world.cluster("prod", "ES_PROD");
        final CreateIndexDocTool tool = world.createTool();
        tool.setIndexVersions(() -> new IndexVersions(world.processing.productionIndexes,
                () -> (clusterRef, indexName) -> "prod".equals(clusterRef.getUuid())
                        ? new ElasticIndexPresence.Presence(ElasticIndexPresence.State.PRESENT, List.of(),
                        List.of("acme-v1"), List.of(), 1L, null)
                        : ElasticIndexPresence.Presence.absent()));

        final ToolResult refused = ShownFirst.execute(tool, BuildToolCalls.call(ToolName.CREATE_INDEX_DOC.id(),
                ToolJson.dumps(elastic("acme-v1"))), world.forms(question -> Map.of("cluster", "ES_PROD")));

        assertThat(world.shownFirst).singleElement().asString().contains("(on ES_DEV; another cluster picked is "
                                                                         + "checked again)");
        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).startsWith("Nothing was made: 'acme-v1' was offered as the next free version on "
                                              + "ES_DEV, but on ES_PROD, picked in the form, v2, the next free "
                                              + "version: v1 is in use")
                .endsWith("Call again with cluster_uuid=prod, and the form offers 'acme-v2'.");
        assertThat(world.world.created).isEmpty();

        // Free there too: made, with the version worked out for the cluster picked.
        final Map<String, Object> other = elastic("other-v1");
        other.put("name", "OTHER-ES");
        final ToolResult made = ShownFirst.execute(tool, BuildToolCalls.call(ToolName.CREATE_INDEX_DOC.id(),
                ToolJson.dumps(other)), world.forms(question -> Map.of("cluster", "ES_PROD")));
        assertThat(made.isError()).as(made.text()).isFalse();
        assertThat(String.valueOf(BuildToolCalls.json(made.text()).get("index_version")))
                .startsWith("v1: nothing on cluster ES_PROD");
    }

    @Test
    void theUserPicksTheClusterInTheFormWhereThereAreSeveral() {
        // The agent asked the cluster with an ask_user of its own: the tool's form puts the real clusters, the
        // agent's preferred one pre-selected, and the user's pick is the doc's.
        world.cluster("prod", "ES_PROD");
        final Map<String, Object> made = call(elastic("acme-v1"), world.forms(question -> Map.of("cluster",
                "ES_PROD")));
        assertThat(made.get("cluster")).isEqualTo("ES_PROD (chosen in the form)");
        // The cluster asked first: it decides which names are free there.
        assertThat(List.<Object>copyOf(((Map<?, ?>) world.forms.getFirst().get("properties")).keySet()))
                .containsExactly(CreateIndexDocTool.CLUSTER_ARG, "name", "index_name");
        assertThat(((ElasticIndexDoc) world.world.docs.get(String.valueOf(made.get("uuid")))).getClusterRef()
                .getUuid()).isEqualTo("prod");
        // Left as it was, the preferred cluster stands.
        final Map<String, Object> other = elastic("other-v1");
        other.put("name", "OTHER-ES");
        final Map<String, Object> kept = call(other, world.forms(question -> Map.of()));
        assertThat(kept.get("cluster")).isEqualTo("ES_DEV (chosen in the form)");
    }

    @Test
    void anIndexDocGivenAsTheClusterIsNamedWithItsCluster() {
        // The uuid of the FortiOS-V1 Elastic Index (offered as an index to follow) given as cluster_uuid must not
        // pass on Stroom's 500 "Document not found".
        world.elasticIndex("a96e", "FortiOS-V1", "ecs-fortios-v1", new DocRef("ElasticCluster", "c1", "ES_PROD"),
                false);
        final Map<String, Object> arguments = elastic("fw-v1");
        arguments.put("cluster_uuid", "a96e");
        assertThat(refused(arguments)).isEqualTo("a96e is the Elastic Index doc 'FortiOS-V1', not an Elastic "
                                                 + "Cluster: its cluster is 'ES_PROD' (cluster_uuid=c1). Give that, "
                                                 + "or another from find_elastic_clusters.");
    }

    @Test
    void aNameTheUserChangesInTheIndexDocFormGoesToThePipelineToo() {
        pipelineWriting("acme-test");
        final Map<String, Object> wrong = elastic("acme-v1");
        assertThat(refused(wrong)).contains("writes to 'acme-test', and no index doc names it yet: give "
                                            + "index_name='acme-test'");
        final Map<String, Object> made = call(elastic("acme-test"), world.forms(question ->
                Map.of("name", "ACME-ES", "index_name", "acme-prod-v1")));
        assertThat(((ElasticIndexDoc) world.world.docs.get(String.valueOf(made.get("uuid")))).getIndexName())
                .isEqualTo("acme-prod-v1");
        assertThat(String.valueOf(made.get("pipelines_renamed"))).contains("ACME-Indexing");
        assertThat(String.valueOf(PipelineDocs.addedProperties(world.processing.pipelineDoc("ix")).getLast()
                .getValue().getString())).isEqualTo("acme-prod-v1");
    }

    @Test
    void theClusterTheExistingIndexDocsUseIsTaken() {
        world.elasticIndex("k", "Keycloak", "ecs-keycloak-v1", cluster, false);
        final Map<String, Object> arguments = elastic("acme-v1");
        arguments.remove("cluster_uuid");
        call(arguments, world.forms(question -> null));
        // Shown first, over /mcp too.
        assertThat(world.shownFirst).singleElement().asString()
                .contains("\n- **Cluster:** ES_DEV (the cluster the existing Elastic Index docs use)");
    }

    @Test
    void aLuceneIndexDocGetsThePlansFields() {
        final FieldPlan plan = FieldPlan.of("lucene", "ACME-INDEX", "EventTime", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"), PlannedField.of("UserId", "keyword",
                        "EventSource/User/Id")));
        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("build", IndexingWorld.BUILD);
        arguments.put("backend", "lucene");
        arguments.put("name", "ACME-INDEX");
        arguments.put("time_field", "EventTime");
        arguments.put("plan", plan.toJson());
        // The plan is made into an index once the user confirms it.
        assertThat(refused(arguments)).startsWith("Not created: the user hasn't confirmed the index plan for "
                                                  + "'ACME-INDEX'")
                .contains("\"tool\": \"draft_index_mapping\"", "\"confirm\": true");
        world.plans.confirm(IndexingWorld.BUILD, plan);
        final Map<String, Object> made = call(arguments, world.forms(question -> Map.of("name", "ACME-INDEX")));
        final LuceneIndexDoc doc = (LuceneIndexDoc) world.world.docs.get(String.valueOf(made.get("uuid")));
        assertThat(doc.getVolumeGroupName()).isEqualTo("Default Volume Group");
        assertThat(doc.getPartitionBy()).isEqualTo(LuceneIndexDoc.PartitionBy.MONTH);
        assertThat(((Map<?, ?>) made.get("fields")).get("added")).isEqualTo(List.of("StreamId", "UserId"));
        final ArgumentCaptor<AddField> added = ArgumentCaptor.forClass(AddField.class);
        Mockito.verify(world.indexResource, Mockito.times(2)).addField(added.capture());
        assertThat(added.getAllValues().getLast().getIndexField().getAnalyzerType().name()).isEqualTo("KEYWORD");
        // The form refers to the plan's table draft_index_mapping showed, rather than listing it (otherwise the user
        // can be asked to approve an index of fields never shown to them).
        assertThat(world.shownFirst).first().asString().contains("- **Fields:** 2 field(s), as the index field "
                                                                 + "plan ");
    }

    @Test
    void theFormSaysThePlansFieldsAreAsTheChatShowedThem() {
        final FieldPlan plan = FieldPlan.of("lucene", "ACME-INDEX", "EventTime", List.of(
                PlannedField.of("StreamId", "id", "@StreamId")));
        assertThat(CreateIndexDocTool.planShown(plan, ToolCallContext.builder(
                ToolSession.chat(4)).build()))
                .isEqualTo("1 field(s), as the index field plan shown in the chat lists them");
        assertThat(CreateIndexDocTool.planShown(plan, ToolCallContext.builder(new ToolSession(
                ToolSession.Kind.MCP, "s1", new ToolCaller(
                        ToolCaller.Kind.EXTERNAL_CLIENT, "A client"))).build()))
                .isEqualTo("1 field(s), as the index field plan the agent showed you lists them");
    }

    @Test
    void theBuildsLuceneIndexDocGetsAPlansNewFieldsWhenNamedAgain() {
        // A field wanted after indexing must be addable to the build's index; otherwise the agent asks the user to add
        // it in Stroom, or makes a second index.
        final FieldPlan firstPlan = FieldPlan.of("lucene", "ACME-INDEX", "EventTime", List.of(
                PlannedField.of("StreamId", "id", "@StreamId")));
        world.plans.confirm(IndexingWorld.BUILD, firstPlan);
        final Map<String, Object> first = lucene(firstPlan);
        final String uuid = (String) call(first, world.forms(question -> Map.of("name", "ACME-INDEX"))).get("uuid");
        // The field the first call added, as Stroom's index service now lists it.
        Mockito.when(world.indexResource.findFields(any())).thenReturn(ResultPage.createUnboundedList(List.of(
                IndexFieldImpl.builder().fldName("StreamId").fldType(FieldType.ID).build())));
        final List<String> asked = new ArrayList<>();

        final Map<String, Object> again = call(lucene(FieldPlan.of("lucene", "ACME-INDEX", "EventTime", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"), PlannedField.of("Severity", "long",
                        "EventDetail/Alert/Severity")))), world.forms(question -> {
                            asked.add(question);
                            return Map.of("value", true);
                        }));

        assertThat(again.get("uuid")).isEqualTo(uuid);
        assertThat(((Map<?, ?>) again.get("fields")).get("added")).isEqualTo(List.of("Severity"));
        assertThat(((Map<?, ?>) again.get("fields")).get("already_present")).isEqualTo(List.of("StreamId"));
        assertThat(String.valueOf(again.get("hint"))).startsWith("Events indexed before have only the fields");
        assertThat(asked).singleElement().asString().startsWith("Add the plan's fields to Lucene index doc "
                                                                 + "'ACME-INDEX'");
        // Named again with no plan: nothing to add, said so.
        final Map<String, Object> noPlan = lucene(null);
        assertThat(refused(noPlan)).contains("The build already has Lucene index doc 'ACME-INDEX'")
                .contains("give plan=");
    }

    @Test
    void aClusterWhoseConnectionTestFailsIsRefusedNamingThoseThatPass() {
        // A doc made on ES_PROD whose connection test then fails ("missing authentication credentials") must not be
        // stuck there.
        world.cluster("prod", "ES_PROD");
        Mockito.when(world.clusterTests.test(any())).thenAnswer(invocation ->
                "prod".equals(invocation.<ElasticClusterDoc>getArgument(0).getUuid())
                        ? new TestResult(false, "missing authentication credentials")
                        : new TestResult(true, "ES_DEV 8.15"));
        final Map<String, Object> arguments = elastic("acme-v1");
        arguments.put("cluster_uuid", "prod");

        assertThat(refused(arguments)).isEqualTo("Stroom's connection test of cluster 'ES_PROD' failed: "
                                                 + "missing authentication credentials. Clusters whose test passes: "
                                                 + "'ES_DEV' (cluster_uuid=dev). Ask the user which cluster to use, "
                                                 + "then call again with its cluster_uuid.");
        assertThat(world.world.docs.values()).noneMatch(doc -> doc instanceof ElasticIndexDoc);
    }

    @Test
    void theBuildsOwnElasticIndexDocNamedAgainMovesToAnotherCluster() {
        // Made again on ES_DEV, it must not be refused as a name the build already has, leaving the user to edit the
        // doc's cluster by hand.
        final DocRef prod = world.cluster("prod", "ES_PROD");
        world.elasticIndex("ix-doc", "ACME-ES", "acme-v1", prod, true);
        world.processing.pipeline(new DocRef(PipelineDoc.TYPE, "ix", "ACME-Indexing"), true, "");
        world.processing.layers("ix", world.processing.layer("ix", "xsltFilter", "XSLTFilter",
                        "elasticIndexingFilter", "ElasticIndexingFilter")
                .property("elasticIndexingFilter", "indexName", "acme-v1")
                .property("elasticIndexingFilter", "cluster", prod));

        final Map<String, Object> moved = call(elastic("acme-v1"), world.forms(question -> Map.of("value", true)));

        assertThat(world.asked).singleElement().asString().startsWith("Change the cluster of Elastic Index doc "
                                                                      + "'ACME-ES' from 'ES_PROD' to 'ES_DEV'");
        assertThat(moved.get("uuid")).isEqualTo("ix-doc");
        assertThat(moved.get("changed")).isEqualTo("cluster from 'ES_PROD' to 'ES_DEV'");
        assertThat(((ElasticIndexDoc) world.world.docs.get("ix-doc")).getClusterRef().getUuid()).isEqualTo("dev");
        assertThat(String.valueOf(moved.get("pipelines_changed"))).contains("ACME-Indexing");
        assertThat(PipelineDocs.addedProperties(world.processing.pipelineDoc("ix")).getLast().getValue()
                .getEntity().getUuid()).isEqualTo("dev");
        assertThat(world.world.docs.values().stream().filter(doc -> doc instanceof ElasticIndexDoc)).hasSize(1);
    }

    private static Map<String, Object> lucene(final FieldPlan plan) {
        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("build", IndexingWorld.BUILD);
        arguments.put("backend", "lucene");
        arguments.put("name", "ACME-INDEX");
        arguments.put("time_field", "EventTime");
        if (plan != null) {
            arguments.put("plan", plan.toJson());
        }
        return arguments;
    }

    private void pipelineWriting(final String indexName) {
        world.processing.pipeline(new DocRef(PipelineDoc.TYPE, "ix", "ACME-Indexing"), true, "");
        world.processing.layers("ix", world.processing.layer("ix", "xsltFilter", "XSLTFilter",
                        "elasticIndexingFilter", "ElasticIndexingFilter")
                .property("elasticIndexingFilter", "indexName", indexName));
    }

    private static Map<String, Object> elastic(final String indexName) {
        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("build", IndexingWorld.BUILD);
        arguments.put("backend", "elasticsearch");
        arguments.put("name", "ACME-ES");
        arguments.put("index_name", indexName);
        arguments.put("cluster_uuid", "dev");
        arguments.put("time_field", "@timestamp");
        return arguments;
    }

    private Map<String, Object> call(final Map<String, Object> arguments, final ToolCallContext context) {
        final ToolResult result = ShownFirst.execute(world.createTool(),
                BuildToolCalls.call(ToolName.CREATE_INDEX_DOC.id(),
                ToolJson.dumps(arguments)), context);
        assertThat(result.isError()).as(result.text()).isFalse();
        return BuildToolCalls.json(result.text());
    }

    private String refused(final Map<String, Object> arguments) {
        final ToolResult result = ShownFirst.execute(world.createTool(),
                BuildToolCalls.call(ToolName.CREATE_INDEX_DOC.id(),
                ToolJson.dumps(arguments)), IndexingWorld.noForms());
        assertThat(result.isError()).as(result.text()).isTrue();
        return result.text();
    }
}
