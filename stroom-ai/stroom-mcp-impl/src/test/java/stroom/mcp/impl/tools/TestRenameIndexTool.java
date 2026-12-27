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

import stroom.ai.impl.UserActionLookup;
import stroom.ai.impl.UserActionRecord;
import stroom.ai.impl.UserActions;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.docref.DocRef;
import stroom.pipeline.shared.PipelineDoc;
import stroom.query.api.ExpressionOperator;
import stroom.search.elastic.shared.ElasticIndexDoc;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/// rename_index: one index name for the build's Elastic Index doc and its indexing pipelines, changed only in a
/// build.
class TestRenameIndexTool {

    private static final long NOW = 1_000_000L;
    // The build's indexing pipeline: a UUID, as Stroom checks one an action names.
    private static final String IX = "0a1b2c3d-0000-4000-8000-0000000000aa";

    private final IndexingWorld world = new IndexingWorld();

    @Test
    @SuppressWarnings("unchecked")
    void aNewIndexNameGoesToTheDocAndEveryPipelineWritingToIt() {
        final String agreed = KeptMapping.withAgreedTemplate(null, Map.of("name", "acme-v1", "index", "acme-v1",
                "cluster", "ES", "dev_tools", ""));
        setUp("acme-v1", "acme-v1", agreed);
        world.processing.filter(IX, 3, true, ExpressionOperator.builder().build(), null);
        final Map<String, Object> result = rename("acme-prod-v1", world.forms(question -> Map.of("value", true)));
        assertThat(((ElasticIndexDoc) world.world.docs.get("i")).getIndexName()).isEqualTo("acme-prod-v1");
        assertThat(PipelineDocs.addedProperties(world.processing.pipelineDoc(IX)).getLast().getValue().getString())
                .isEqualTo("acme-prod-v1");
        assertThat(result.get("pipelines")).isEqualTo(List.of("ACME-Indexing"));
        // What the old name left on the cluster, for the admin: its template, and the index this build wrote to.
        final List<String> removals = (List<String>) result.get("for_the_cluster_admin");
        assertThat(removals.getFirst()).isEqualTo("DELETE _index_template/acme-v1");
        assertThat(removals.get(1)).startsWith("DELETE ");
        assertThat((List<Map<String, Object>>) result.get("user_actions"))
                .anyMatch(action -> "DELETE _index_template/acme-v1".equals(action.get("request")));
        assertThat(String.valueOf(result.get("hint"))).contains("propose_index_template again")
                .contains("This build hasn't indexed into 'acme-prod-v1', so no drop is asked for unless the cluster "
                          + "shows it holds documents")
                .contains("create_processor_filter")
                .contains("reprocess_streams")
                .doesNotContain("index as before");
    }

    // What the old name left is shown to every client, as the template's commit is. Checked as another server's
    // requests (e.g. Stroom AI's chat reading another Stroom's /mcp), the removals would otherwise be dropped, as they
    // name no pipeline and the old name is no longer the pipeline's index.
    @Test
    void theOldNamesRemovalsAreShownToAClientCheckingAnotherServersRequests() {
        final String agreed = KeptMapping.withAgreedTemplate(null, Map.of("name", "acme-v1", "index", "acme-v1",
                "cluster", "ES", "dev_tools", ""));
        setUp("acme-v1", "acme-v1", agreed);
        world.processing.filter(IX, 3, true, ExpressionOperator.builder().build(), null);

        final Map<String, Object> result = rename("acme-v2", world.forms(question -> Map.of("value", true)));

        final List<UserActionRecord> shown = new UserActions(lookup()).check(result.get("user_actions"), NOW);
        assertThat(shown).extracting(UserActionRecord::request)
                .containsExactly("DELETE _index_template/acme-v1", "DELETE _data_stream/acme-v1", "DELETE acme-v1")
                .isEqualTo(result.get("for_the_cluster_admin"));
    }

    @Test
    void aNameRenamedFromStaysRemovableButNoTemplateIsCommittedForIt() {
        setUp("acme-v1", "acme-v1", "");
        rename("acme-v2", world.forms(question -> Map.of("value", true)));
        writesTo("acme-v2");
        rename("acme-v3", world.forms(question -> Map.of("value", true)));

        assertThat(KeptMapping.readFormerIndexNames(world.processing.pipelineDoc(IX).getDescription()))
                .containsExactly("acme-v1", "acme-v2");
        final UserActions userActions = new UserActions(lookup());
        assertThat(userActions.check(List.of(another("DELETE _data_stream/acme-v1"),
                another("DELETE _index_template/acme-v2"), another("DELETE acme-v3")), NOW))
                .extracting(UserActionRecord::request)
                .containsExactly("DELETE _data_stream/acme-v1", "DELETE _index_template/acme-v2", "DELETE acme-v3");
        // A new template is only for the name the pipeline writes to now, and nothing for another index.
        assertThat(userActions.check(List.of(another("PUT _index_template/acme-v1\n{}"),
                another("DELETE other-v1")), NOW)).isEmpty();
        assertThat(userActions.check(List.of(another("PUT _index_template/acme-v3\n{}")), NOW)).hasSize(1);
    }

    // Plans are kept by index name, so after the rename save_xslt would otherwise find no plan for the new name.
    @Test
    void theBuildsPlanGoesToTheNewName() {
        setUp("acme-v1", "acme-v1", "");
        final Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("backend", "elasticsearch");
        plan.put("index_name", "acme-v1");
        plan.put("time_field", "@timestamp");
        plan.put("fields", List.of(Map.of("name", "@timestamp", "type", "date", "source", "EventTime/TimeCreated")));
        world.memory.keepPlan(FieldPlan.fromJson(plan));

        final Map<String, Object> result = rename("acme-v2", world.forms(question -> Map.of("value", true)));

        assertThat(world.plans.drafted()).containsKey("acme-v2");
        assertThat(world.plans.drafted().get("acme-v2").fields())
                .isEqualTo(world.plans.drafted().get("acme-v1").fields());
        assertThat(String.valueOf(result.get("plan"))).contains("The plan for 'acme-v1'",
                "is now the plan for 'acme-v2'");
    }

    @Test
    @SuppressWarnings("unchecked")
    void theUserConfirmsWhatChangesWithTheName() {
        setUp("acme-v1", "acme-v1", "");
        assertThat(refused("acme-prod-v1")).startsWith("Not done: Use index name 'acme-prod-v1' instead of "
                                                       + "'acme-v1'.");
        assertThat(((ElasticIndexDoc) world.world.docs.get("i")).getIndexName()).isEqualTo("acme-v1");
        final ToolResult declined = ShownFirst.execute(world.renameTool(),
                BuildToolCalls.call(ToolName.RENAME_INDEX.id(),
                ToolJson.dumps(Map.of("index_uuid", "i", "index_name", "acme-prod-v1"))),
                world.forms(question -> Map.of("value", false)));
        assertThat(declined.text()).startsWith("The user did not agree to:");
        // Its details shown first, over /mcp too.
        assertThat(world.shownFirst).singleElement().asString()
                .containsPattern("- \\*\\*Indexing pipelines changed with it:\\*\\* ACME-Indexing(\n|$)");
        assertThat(((ElasticIndexDoc) world.world.docs.get("i")).getIndexName()).isEqualTo("acme-v1");
    }

    @Test
    void renamingIsRefusedOutsideABuildAndForNamesBuiltFromValues() {
        setUp("acme-2026", "acme-{_year}", "");
        assertThat(refused("acme-prod")).contains("builds its index name from values");
        assertThat(refused("Acme Prod")).contains("not an Elasticsearch index name");
        world.world.move("i", world.world.folder("System/Elsewhere").uuid);
        assertThat(refused("acme-prod")).contains("is not in a build folder");
        assertThat(((ElasticIndexDoc) world.world.docs.get("i")).getIndexName()).isEqualTo("acme-2026");
    }

    @Test
    void theSameNameChangesNothing() {
        setUp("acme-v1", "acme-v1", "");
        final Map<String, Object> result = rename("acme-v1", IndexingWorld.noForms());
        assertThat(result.get("hint")).isEqualTo("The doc already names 'acme-v1': nothing changed.");
    }

    @Test
    void aDocThatIsNotAnElasticIndexIsRefused() {
        assertThat(refused("acme-v1", "nope")).isEqualTo("nope is not an Elastic Index doc: give the build's "
                                                         + "(folder_contents name='*' types=['ElasticIndex']). A "
                                                         + "Lucene index is named by its doc: nothing to rename.");
    }

    private void setUp(final String docIndex, final String pipelineIndex, final String description) {
        world.elasticIndex("i", "ACME-ES", docIndex, new DocRef("ElasticCluster", "c", "ES"), true);
        world.processing.pipeline(new DocRef(PipelineDoc.TYPE, IX, "ACME-Indexing"), true, description);
        writesTo(pipelineIndex);
    }

    // The index name Stroom loads the pipeline with.
    private void writesTo(final String pipelineIndex) {
        world.processing.layers(IX, world.processing.layer(IX, "xsltFilter", "XSLTFilter",
                        "elasticIndexingFilter", "ElasticIndexingFilter")
                .property("elasticIndexingFilter", "indexName", pipelineIndex));
    }

    // Stroom as the user sees it after the calls: the index name the pipeline doc sets now, and those it kept as
    // written to before.
    private UserActionLookup lookup() {
        final UserActionLookup lookup = Mockito.mock(UserActionLookup.class);
        Mockito.when(lookup.elasticIndexNames(ArgumentMatchers.argThat(ref -> IX.equals(ref.getUuid()))))
                .thenAnswer(call -> Set.of(PipelineDocs.addedProperties(world.processing.pipelineDoc(IX))
                        .getLast().getValue().getString()));
        Mockito.when(lookup.formerElasticIndexNames(ArgumentMatchers.argThat(ref -> IX.equals(ref.getUuid()))))
                .thenAnswer(call -> Set.copyOf(KeptMapping.readFormerIndexNames(
                        world.processing.pipelineDoc(IX).getDescription())));
        return lookup;
    }

    // A request as another MCP server gives it, for the build's indexing pipeline.
    private static Map<String, Object> another(final String request) {
        final Map<String, Object> action = new LinkedHashMap<>();
        action.put("id", "r-" + Math.abs(request.hashCode()));
        action.put("action", UserActions.ELASTICSEARCH_REQUEST);
        action.put("request", request);
        action.put("doc", Map.of("type", PipelineDoc.TYPE, "uuid", IX, "name", "ACME-Indexing"));
        return action;
    }

    private Map<String, Object> rename(final String indexName,
                                       final ToolCallContext context) {
        final ToolResult result = ShownFirst.execute(world.renameTool(), BuildToolCalls.call(ToolName.RENAME_INDEX.id(),
                ToolJson.dumps(Map.of("index_uuid", "i", "index_name", indexName))), context);
        assertThat(result.isError()).as(result.text()).isFalse();
        return BuildToolCalls.json(result.text());
    }

    private String refused(final String indexName) {
        return refused(indexName, "i");
    }

    private String refused(final String indexName, final String uuid) {
        final ToolResult result = ShownFirst.execute(world.renameTool(), BuildToolCalls.call(ToolName.RENAME_INDEX.id(),
                ToolJson.dumps(Map.of("index_uuid", uuid, "index_name", indexName))), IndexingWorld.noForms());
        assertThat(result.isError()).as(result.text()).isTrue();
        return result.text();
    }
}
