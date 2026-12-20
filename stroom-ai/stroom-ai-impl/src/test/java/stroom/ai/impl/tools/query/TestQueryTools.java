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

package stroom.ai.impl.tools.query;

import stroom.ai.api.ElasticDocumentPages;
import stroom.ai.api.ElasticEsql;
import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.AiWorkspaceConfig;
import stroom.ai.impl.ToolGrants;
import stroom.ai.impl.UserActions;
import stroom.ai.impl.tools.BuiltInTools;
import stroom.ai.impl.tools.StroomTool;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolCalls;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolRunContext;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.instructions.AgentInstructions;
import stroom.ai.impl.tools.processing.XsltStages;
import stroom.ai.impl.tools.propose.ProposeQueryTool;
import stroom.ai.impl.tools.streams.SteppingWalks;
import stroom.ai.impl.tools.validation.HeldSchemas;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.shared.AiToolCategory;
import stroom.dashboard.shared.ValidateExpressionResult;
import stroom.docref.DocRef;
import stroom.docstore.api.DocDependencyService;
import stroom.docstore.api.DocFinder;
import stroom.documentation.shared.DocumentationDoc;
import stroom.explorer.shared.ExplorerNode;
import stroom.importexport.shared.Dependency;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.pipeline.shared.data.PipelineDataBuilder;
import stroom.pipeline.shared.data.PipelineElement;
import stroom.pipeline.shared.data.PipelineProperty;
import stroom.pipeline.shared.data.PipelinePropertyValue;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.ConditionSet;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.query.common.v2.DataSourceProviderRegistry;
import stroom.query.impl.QueryService;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.security.api.SecurityContext;
import stroom.security.shared.DocumentPermission;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/// The query tools: list_data_sources, describe_data_source, validate_stroomql and propose_query. Each checks Use
/// on the data source as the user, treats one they can't use as one that doesn't exist, and logs what it did.
class TestQueryTools {

    private static final int CHAT = 1;
    private static final DocRef WINDOWS = new DocRef("View", "windows-uuid", "Windows events");
    private static final DocRef SECRET = new DocRef("Index", "secret-uuid", "Secret events");
    private static final DocRef LINUX = new DocRef("Index", "linux-uuid", "Linux events");
    private static final DocRef MAIL = new DocRef(ElasticIndexDoc.TYPE, "mail-uuid", "Mail");

    private IndexDataCheck indexDataCheck = IndexDataChecks.allHoldData();
    private static final String QUERY = "from \"Windows events\" select User";

    private final DataSourceProviderRegistry registry = Mockito.mock(DataSourceProviderRegistry.class);
    private final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
    private final QueryService queryService = Mockito.mock(QueryService.class);
    private final StroomQlSources stroomQlSources = Mockito.mock(StroomQlSources.class);
    private final AiAuditLog auditLog = Mockito.mock(AiAuditLog.class);
    private final ChatWorkspace workspace = Mockito.mock(ChatWorkspace.class);
    private final DocFinder docFinder = Mockito.mock(DocFinder.class);
    private final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
    private final AgentInstructions agentInstructions = new AgentInstructions(() -> docFinder, documentAccess);
    private final DocDependencyService dependencyService = Mockito.mock(DocDependencyService.class);
    private final Set<String> usable = new HashSet<>();
    private final List<Map<String, Object>> offered = new ArrayList<>();
    private DataSourceAccess dataSourceAccess;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        dataSourceAccess = new DataSourceAccess(() -> registry, securityContext);
        Mockito.when(workspace.limits()).thenReturn(new AiWorkspaceConfig());
        Mockito.when(workspace.withTimeLimit(Mockito.any(Duration.class), Mockito.any()))
                .thenAnswer(invocation -> ((Supplier<?>) invocation.getArgument(1)).get());
        Mockito.when(registry.getDataSourceDocRefs()).thenReturn(List.of(WINDOWS, SECRET, LINUX, MAIL));
        Mockito.when(registry.findDataSourceByUuid(Mockito.anyString())).thenAnswer(invocation ->
                List.of(WINDOWS, SECRET, LINUX, MAIL).stream()
                        .filter(docRef -> docRef.getUuid().equals(invocation.getArgument(0)))
                        .findFirst());
        Mockito.when(registry.fetchDocumentation(Mockito.any())).thenReturn(Optional.empty());
        Mockito.when(registry.getDataSourceProvider(Mockito.anyString())).thenReturn(Optional.empty());
        Mockito.when(securityContext.hasDocumentPermission(Mockito.any(), Mockito.eq(DocumentPermission.USE)))
                .thenAnswer(invocation -> usable.contains(((DocRef) invocation.getArgument(0)).getUuid()));
        Mockito.when(securityContext.useAsReadResult(Mockito.any(Supplier.class)))
                .thenAnswer(invocation -> ((Supplier<?>) invocation.getArgument(0)).get());
        usable.add(WINDOWS.getUuid());
        usable.add(LINUX.getUuid());
    }

    @Test
    void listDataSourcesGivesOnlyThoseTheUserCanUse() {
        final String result = run(listTool(), "{}");

        assertThat(result)
                .contains("Data sources you can use (2)")
                .contains("Index 'Linux events' (uuid linux-uuid)")
                .contains("View 'Windows events' (uuid windows-uuid)")
                // With more than one, the model is reminded to ask the user which to use.
                .endsWith(ListDataSourcesTool.CHOOSE_NOTE)
                .doesNotContain("Secret");
        final ArgumentCaptor<List<DocRef>> logged = listCaptor();
        Mockito.verify(auditLog).documentsViewed(Mockito.eq(ToolSession.chat(CHAT)), logged.capture(),
                Mockito.contains(ToolName.LIST_DATA_SOURCES.id()));
        assertThat(logged.getValue()).containsExactly(LINUX, WINDOWS);
    }

    @Test
    void anIndexHoldingNoDataIsLeftOutOfTheListSayingWhy() {
        // An empty index must not be offered or chosen from this list.
        indexDataCheck = IndexDataChecks.holding(Map.of(LINUX, "no shards"));

        assertThat(run(listTool(), "{}"))
                .contains("Data sources you can use (1)", "View 'Windows events'",
                        "1 index(es) holding no data were left out: Linux events (no shards).")
                .doesNotContain("Index 'Linux events'")
                .doesNotContain(ListDataSourcesTool.CHOOSE_NOTE);
        assertThat(run(listTool(), "{\"filter\":\"linux\"}"))
                .isEqualTo("There are no data sources you can use matching 'linux'.\n1 index(es) holding no data "
                           + "were left out: Linux events (no shards).");
    }

    @Test
    void listDataSourcesCanBeFiltered() {
        assertThat(run(listTool(), "{\"filter\":\"WIN\"}"))
                .contains("Windows events")
                .doesNotContain("Linux")
                // Just one fits, so there is nothing to ask.
                .doesNotContain(ListDataSourcesTool.CHOOSE_NOTE);
        assertThat(run(listTool(), "{\"filter\":\"secret\"}"))
                .isEqualTo("There are no data sources you can use matching 'secret'.");
    }

    @Test
    void describeDataSourceGivesItsFieldsAndLogsAView() {
        Mockito.when(queryService.findFields(Mockito.any())).thenReturn(new ResultPage<>(List.of(
                QueryField.builder().fldName("User").fldType(FieldType.TEXT)
                        .conditionSet(ConditionSet.DEFAULT_TEXT).queryable(true).build(),
                QueryField.builder().fldName("Raw").fldType(FieldType.TEXT).queryable(false).build())));

        final String result = run(describeTool(), "{\"data_source\":\"Windows events\"}");

        assertThat(result)
                .startsWith("View 'Windows events' (uuid windows-uuid)")
                .contains("Fields (2):")
                .contains("- User (")
                .contains("- Raw (")
                .contains("not queryable");
        Mockito.verify(auditLog).documentViewed(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(WINDOWS),
                Mockito.contains(ToolName.DESCRIBE_DATA_SOURCE.id()));
    }

    @Test
    void describeDataSourceSaysAVectorFieldIsASemanticSearchByItsModel() {
        // A site's dense vector field (written by its own indexing XSLT) is searched by
        // meaning, nearest first, not as a filter.
        Mockito.when(queryService.findFields(Mockito.any())).thenReturn(new ResultPage<>(List.of(
                QueryField.builder().fldName("Dense").fldType(FieldType.DENSE_VECTOR)
                        .conditionSet(ConditionSet.DEFAULT_DENSE_VECTOR).queryable(true).build(),
                QueryField.createText("UserId"))));
        final VectorFields vectorFields = Mockito.mock(VectorFields.class);
        Mockito.when(vectorFields.of(LINUX)).thenReturn(Map.of("Dense", new VectorFields.VectorField("Dense", null,
                "cosine", "Embed", 4, null)));
        final DescribeDataSourceTool tool = describeTool();
        tool.setVectorFields(vectorFields);

        final String vector = "dense vector (cosine, embedding model 'Embed', 4 nearest neighbours): Dense = \"text\" "
                              + "is a semantic search, not a filter";
        assertThat(run(tool, "{\"data_source\":\"linux-uuid\"}")).contains("- Dense (DENSE_VECTOR)")
                .contains(vector);
        assertThat(run(tool, "{\"data_source\":\"linux-uuid\", \"field\": \"Dense\"}"))
                .contains("Field: Dense (DENSE_VECTOR)")
                .contains("- " + vector);
        // No vector field: none read.
        Mockito.when(queryService.findFields(Mockito.any())).thenReturn(new ResultPage<>(List.of(
                QueryField.createText("UserId"))));
        assertThat(run(tool, "{\"data_source\":\"linux-uuid\"}")).doesNotContain("dense vector");
        Mockito.verify(vectorFields, Mockito.times(2)).of(LINUX);
    }

    @Test
    void describeDataSourceGroupsAnElasticIndexsArraysOfObjectsSayingWhetherEachKeepsItsPairing() {
        usable.add(MAIL.getUuid());
        Mockito.when(queryService.findFields(Mockito.any())).thenReturn(new ResultPage<>(List.of(
                QueryField.createKeyword("Recipients.Name"), QueryField.createKeyword("Recipients.Type"),
                QueryField.createKeyword("Grants.Role"), QueryField.createKeyword("Grants.User"),
                QueryField.createKeyword("Subject"))));
        final ElasticDocumentPages documents = Mockito.mock(ElasticDocumentPages.class);
        Mockito.when(documents.nestedFields(MAIL)).thenReturn(Set.of("Recipients"));
        Mockito.when(documents.page(Mockito.any())).thenReturn(new ElasticDocumentPages.Page(List.of(
                new ElasticDocumentPages.Hit("1", Map.of("Grants", List.of(Map.of("Role", "admin"))))), null, "{}",
                1));
        final DescribeDataSourceTool tool = describeTool();
        tool.setObjectArrays(new ObjectArrays(() -> documents));

        assertThat(run(tool, "{\"data_source\":\"mail-uuid\"}"))
                .contains("Arrays of objects (from the mapping's nested fields and a sample of 1 documents)")
                .contains("- Recipients: nested (conditions on its leaves joined by AND match within one object): "
                          + "Name, Type")
                .contains("- Grants: an ordinary object array, flattened (conditions on two of its leaves may "
                          + "match different objects; Events XML keeps each object whole): Role, User");
        // Not an Elastic Index: nothing read, nothing said.
        Mockito.clearInvocations(documents);
        assertThat(run(tool, "{\"data_source\":\"linux-uuid\"}")).doesNotContain("Arrays of objects");
        Mockito.verifyNoInteractions(documents);
    }

    @Test
    void describeDataSourceNamesActivityTimelineOnlyWhereTheCallerIsOfferedIt() {
        usable.add(MAIL.getUuid());
        Mockito.when(queryService.findFields(Mockito.any())).thenReturn(new ResultPage<>(List.of(
                QueryField.createKeyword("user.name"))));
        final ElasticEsql esql = Mockito.mock(ElasticEsql.class);
        Mockito.when(esql.esqlVersion(MAIL)).thenReturn(Optional.of("9.5.3"));
        final StroomTool timeline = Mockito.mock(StroomTool.class);
        Mockito.when(timeline.category()).thenReturn(AiToolCategory.SEARCH);
        Mockito.when(timeline.isReadOnly()).thenReturn(true);
        Mockito.when(timeline.isUsable()).thenReturn(true);
        final BuiltInTools builtInTools = Mockito.mock(BuiltInTools.class);
        Mockito.when(builtInTools.tool(DescribeDataSourceTool.TIMELINE_TOOL)).thenReturn(Optional.of(timeline));
        final AtomicReference<ToolGrants> grants = new AtomicReference<>(ToolGrants.all());
        final DescribeDataSourceTool tool = describeTool();
        tool.setElasticEsql(() -> esql);
        tool.setTimelineOffer(() -> builtInTools, grants::get);
        final String arguments = "{\"data_source\":\"mail-uuid\"}";

        // In the chat, with its group, so the model can turn the group on.
        assertThat(run(tool, arguments)).contains("; one person's activity over time: activity_timeline "
                                                  + "(timelines group).");
        // Over /mcp, without one.
        assertThat(tool.execute(new ToolCall("c1", ToolName.DESCRIBE_DATA_SOURCE.id(), arguments), overMcp())
                .text()).contains("; one person's activity over time: activity_timeline.");
        // A chat-only tool isn't offered over /mcp.
        Mockito.when(timeline.isChatOnly()).thenReturn(true);
        assertThat(tool.execute(new ToolCall("c1", ToolName.DESCRIBE_DATA_SOURCE.id(), arguments), overMcp())
                .text()).contains("Aggregations on this index").doesNotContain("activity_timeline");
        Mockito.when(timeline.isChatOnly()).thenReturn(false);
        // Not offered: not granted by the user's policies, or not usable by them.
        grants.set(ToolGrants.NONE);
        assertThat(run(tool, arguments)).contains("Aggregations on this index").doesNotContain("activity_timeline");
        grants.set(ToolGrants.all());
        Mockito.when(timeline.isUsable()).thenReturn(false);
        assertThat(run(tool, arguments)).contains("Aggregations on this index").doesNotContain("activity_timeline");
        // No such tool.
        Mockito.when(builtInTools.tool(DescribeDataSourceTool.TIMELINE_TOOL)).thenReturn(Optional.empty());
        assertThat(run(tool, arguments)).doesNotContain("activity_timeline");
    }

    @Test
    void describeDataSourceSaysWhichSearchesOfAnIndexWouldMislead() {
        // As search_events refuses them.
        Mockito.when(queryService.findFields(Mockito.any())).thenReturn(new ResultPage<>(List.of(
                QueryField.createText("UserId"))));

        assertThat(run(describeTool(), "{\"data_source\":\"linux-uuid\"}"))
                .contains("Searching it through Stroom (Lucene): STARTS_WITH and ENDS_WITH find nothing")
                .contains("IN takes values separated by commas.");
        // Not an index: nothing said.
        assertThat(run(describeTool(), "{\"data_source\":\"windows-uuid\"}"))
                .doesNotContain("Searching it through Stroom");
        assertThat(DescribeDataSourceTool.searchingNote(MisleadingSearches.ELASTICSEARCH, List.of(
                QueryField.createIpV4Address("source.ip"), QueryField.createText("message"))))
                .contains("Elasticsearch): STARTS_WITH and CONTAINS find nothing")
                .contains("IS_NULL and IS_NOT_NULL match every document")
                .contains("EQUALS '*' finds any document holding the field, an empty string included")
                .contains("MATCHES_REGEX '.+' a non-empty value on a string field")
                .doesNotContain("for any value")
                .contains("on an ip field (source.ip) a wildcard finds nothing: use a CIDR range");
    }

    @Test
    void dataSourcesInFoldersAnAgentsDocIgnoresAreNotListedUnlessAskedFor() {
        agents("## Ignore\n- folders: Archive\n");
        Mockito.when(documentAccess.path(LINUX)).thenReturn("/Archive/2020");
        Mockito.when(documentAccess.path(WINDOWS)).thenReturn("/Views");

        assertThat(run(listTool(), "{}"))
                .contains("Data sources you can use (1)")
                .contains("Windows events")
                .doesNotContain("Linux events")
                .contains("1 data source(s) in folders an AGENTS doc says to ignore were left out: /Archive "
                          + "(ignored by the AGENTS doc in /). Pass include_ignored only if the user asks for those.")
                .contains(AgentInstructions.FOLLOW);
        assertThat(run(listTool(),
                "{\"include_ignored\":true}"))
                .contains("Linux events")
                .doesNotContain("were left out");
    }

    @Test
    void describeDataSourceGivesTheDocumentationOfThePipelinesThatFeedItAndItsAgentsDocs() {
        // As write_documentation documents a pipeline: a Documentation doc beside it, with its name.
        final DocRef pipeline = new DocRef("Pipeline", "pipe-uuid", "Linux indexing");
        final DocRef pipelineDoc = new DocRef(DocumentationDoc.TYPE, "pipe-doc-uuid", "Linux indexing");
        final DocRef hidden = new DocRef("Pipeline", "hidden-pipe-uuid", "Hidden indexing");
        Mockito.when(dependencyService.fetchDependencies(Mockito.argThat(criteria ->
                        criteria != null && "touuid:=linux-uuid".equals(criteria.getPartialName())), Mockito.any()))
                .thenReturn(ResultPage.createUnboundedList(List.of(new Dependency(pipeline, LINUX, true),
                        new Dependency(hidden, LINUX, true))));
        Mockito.when(documentAccess.canView(pipeline)).thenReturn(true);
        Mockito.when(documentAccess.path(pipeline)).thenReturn("/Pipelines");
        Mockito.when(documentAccess.path(pipelineDoc)).thenReturn("/Pipelines");
        Mockito.when(docFinder.findByName(DocumentationDoc.TYPE, "Linux indexing", false))
                .thenReturn(List.of(pipelineDoc));
        Mockito.when(documentAccess.read(pipelineDoc, DocumentationDoc.class)).thenReturn(Optional.of(
                documentation("pipe-doc-uuid", "| document.description | The tweet's text |")));
        agents("## Fields\n- Use Initiator.Id for the actioning user.\n");
        Mockito.when(queryService.findFields(Mockito.any())).thenReturn(new ResultPage<>(List.of(
                QueryField.builder().fldName("document.description").fldType(FieldType.TEXT).queryable(true)
                        .build())));

        final String result = run(describeTool(), "{\"data_source\":\"linux-uuid\"}");

        assertThat(result)
                .contains("- document.description (")
                .contains("Documentation (what its fields hold")
                .contains("### [Linux indexing](?action=open-doc&docType=Documentation&docUuid=pipe-doc-uuid) "
                          + "(Documentation): the Documentation doc beside a pipeline that writes to it of Pipeline "
                          + "'Linux indexing'")
                .contains("| document.description | The tweet's text |")
                .doesNotContain("Hidden indexing")
                .contains("Use Initiator.Id for the actioning user.");
        // The documentation read is logged.
        Mockito.verify(documentAccess).logViews(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(List.of(pipelineDoc)),
                Mockito.contains(ToolName.DESCRIBE_DATA_SOURCE.id()));
    }

    @Test
    void anElasticIndexIsDocumentedByThePipelineThatWritesToItByNameAndTheDocsInItsFolder() {
        // As an MCP build leaves it: the indexing pipeline names the Elasticsearch index and its cluster, not the
        // index doc, so the dependency graph has no link from the pipeline to the index doc. The pipeline's
        // documentation is in the index doc's folder, named after the pipeline.
        final DocRef cluster = new DocRef("ElasticCluster", "cluster-uuid", "ES_DEV");
        final DocRef index = new DocRef(ElasticIndexDoc.TYPE, "ecs-uuid", "TWITTER-ECS-v1");
        final DocRef folder = new DocRef("Folder", "indexing-uuid", "Indexing");
        final DocRef pipeline = new DocRef("Pipeline", "pipe-uuid", "Twitter-Indexing-Onboard-v1");
        final DocRef other = new DocRef("Pipeline", "other-pipe-uuid", "Other indexing");
        final DocRef pipelineDoc = new DocRef(DocumentationDoc.TYPE, "pipe-doc-uuid", "Twitter-Indexing-Onboard-v1");
        final DocRef survey = new DocRef(DocumentationDoc.TYPE, "survey-uuid", "Unrelated - Survey");
        Mockito.when(registry.getDataSourceDocRefs()).thenReturn(List.of(index));
        Mockito.when(registry.findDataSourceByUuid("ecs-uuid")).thenReturn(Optional.of(index));
        usable.add(index.getUuid());
        Mockito.when(documentAccess.read(index, ElasticIndexDoc.class)).thenReturn(Optional.of(ElasticIndexDoc.builder()
                .uuid("ecs-uuid").name("TWITTER-ECS-v1").indexName("stroom-ecs-twitter-v1").clusterRef(cluster)
                .build()));
        Mockito.when(dependencyService.fetchDependencies(Mockito.argThat(criteria ->
                        criteria != null && "touuid:=cluster-uuid".equals(criteria.getPartialName())), Mockito.any()))
                .thenReturn(ResultPage.createUnboundedList(List.of(new Dependency(pipeline, cluster, true),
                        new Dependency(other, cluster, true))));
        Mockito.when(documentAccess.canView(Mockito.argThat(docRef -> docRef != null
                                                                    && docRef.getUuid().contains("pipe"))))
                .thenReturn(true);
        Mockito.when(documentAccess.findDocRef(pipeline.getUuid())).thenReturn(Optional.of(pipeline));
        Mockito.when(documentAccess.read(pipeline, PipelineDoc.class))
                .thenReturn(Optional.of(writingTo(pipeline, "stroom-ecs-twitter-v1")));
        Mockito.when(documentAccess.findDocRef(other.getUuid())).thenReturn(Optional.of(other));
        Mockito.when(documentAccess.read(other, PipelineDoc.class))
                .thenReturn(Optional.of(writingTo(other, "some-other-index")));
        Mockito.when(documentAccess.parent(index)).thenReturn(Optional.of(folder));
        Mockito.when(documentAccess.children(folder)).thenReturn(List.of(
                ExplorerNode.builder().docRef(pipelineDoc).build(), ExplorerNode.builder().docRef(survey).build(),
                ExplorerNode.builder().docRef(index).build()));
        Mockito.when(documentAccess.read(pipelineDoc, DocumentationDoc.class)).thenReturn(Optional.of(documentation(
                "pipe-doc-uuid", "| `create.document.description` | The tweet's text |\n\n<!-- stroom-mcp field "
                                 + "descriptions\n{\"hidden\": \"state\"}\n-->")));
        // A pipeline whose Documentation tab holds nothing but what the MCP server keeps hidden.
        Mockito.when(documentAccess.read(pipeline)).thenReturn(Optional.of(PipelineDoc.builder().uuid("pipe-uuid")
                .name("Twitter-Indexing-Onboard-v1").description("<!-- stroom-mcp agreed index template -->")
                .build()));
        Mockito.when(documentAccess.read(survey, DocumentationDoc.class))
                .thenReturn(Optional.of(documentation("survey-uuid", "Nothing about this index.")));
        Mockito.when(queryService.findFields(Mockito.any())).thenReturn(new ResultPage<>(List.of(
                QueryField.builder().fldName("create.document.description").fldType(FieldType.KEYWORD)
                        .queryable(true).build())));

        final String result = run(describeTool(), "{\"data_source\":\"ecs-uuid\"}");

        assertThat(result)
                .contains("### [Twitter-Indexing-Onboard-v1](?action=open-doc&docType=Documentation&docUuid="
                          + "pipe-doc-uuid) (Documentation): the Documentation doc beside it")
                .contains("| `create.document.description` | The tweet's text |")
                .doesNotContain("Unrelated - Survey")
                // What the MCP server keeps hidden is left out.
                .doesNotContain("stroom-mcp")
                .doesNotContain("hidden")
                .doesNotContain("the Documentation tab of a pipeline that writes to it");
        // Given once, though both the folder and the pipeline lead to it.
        assertThat(result.split("The tweet's text", -1)).hasSize(2);
    }

    @Test
    void anElasticIndexNameWithWildCardsCoversTheIndexesAPipelineWritesTo() {
        final DocRef cluster = new DocRef("ElasticCluster", "cluster-uuid", "ES_DEV");
        final DocRef index = new DocRef(ElasticIndexDoc.TYPE, "ecs-uuid", "TWITTER-ECS");
        final DocRef pipeline = new DocRef("Pipeline", "pipe-uuid", "Twitter indexing");
        Mockito.when(registry.getDataSourceDocRefs()).thenReturn(List.of(index));
        Mockito.when(registry.findDataSourceByUuid("ecs-uuid")).thenReturn(Optional.of(index));
        usable.add(index.getUuid());
        Mockito.when(documentAccess.read(index, ElasticIndexDoc.class)).thenReturn(Optional.of(ElasticIndexDoc.builder()
                .uuid("ecs-uuid").name("TWITTER-ECS").indexName("stroom-ecs-twitter-*").clusterRef(cluster).build()));
        Mockito.when(dependencyService.fetchDependencies(Mockito.argThat(criteria ->
                        criteria != null && "touuid:=cluster-uuid".equals(criteria.getPartialName())), Mockito.any()))
                .thenReturn(ResultPage.createUnboundedList(List.of(new Dependency(pipeline, cluster, true))));
        Mockito.when(documentAccess.canView(pipeline)).thenReturn(true);
        Mockito.when(documentAccess.findDocRef(pipeline.getUuid())).thenReturn(Optional.of(pipeline));
        Mockito.when(documentAccess.read(pipeline, PipelineDoc.class))
                .thenReturn(Optional.of(writingTo(pipeline, "STROOM-ECS-TWITTER-V2")));
        Mockito.when(documentAccess.read(pipeline)).thenReturn(Optional.of(PipelineDoc.builder().uuid("pipe-uuid")
                .name("Twitter indexing").description("Writes tweets: Text is the tweet's text.").build()));
        Mockito.when(queryService.findFields(Mockito.any())).thenReturn(new ResultPage<>(List.of()));

        assertThat(run(describeTool(), "{\"data_source\":\"ecs-uuid\"}"))
                .contains("(Pipeline): the Documentation tab of a pipeline that writes to it")
                .contains("Writes tweets: Text is the tweet's text.");
    }

    @Test
    void describeDataSourceRefusesOneTheUserCantUseWithoutSayingIfItExists() {
        assertThat(run(describeTool(), "{\"data_source\":\"secret-uuid\"}")).isEqualTo(DataSourceAccess.NOT_FOUND);
        assertThat(run(describeTool(), "{\"data_source\":\"Secret events\"}")).isEqualTo(DataSourceAccess.NOT_FOUND);
        assertThat(run(describeTool(), "{\"data_source\":\"no-such\"}")).isEqualTo(DataSourceAccess.NOT_FOUND);
        Mockito.verifyNoInteractions(queryService, auditLog);
    }

    @Test
    void validateStroomQlChecksTheQueryAndLogsAProcessEvent() {
        Mockito.when(queryService.getReferencedDataSource(QUERY)).thenReturn(Optional.of(WINDOWS));
        Mockito.when(queryService.validateQuery(QUERY)).thenReturn(new ValidateExpressionResult(true, QUERY, false));

        assertThat(run(validateTool(), "{\"query\":\"" + QUERY.replace("\"", "\\\"") + "\"}"))
                .startsWith("OK. The query is valid and reads View 'Windows events'");
        Mockito.verify(auditLog).processedDocuments(ToolSession.chat(CHAT), List.of(WINDOWS),
                ToolName.VALIDATE_STROOMQL.id(), QUERY, "OK", true);
    }

    @Test
    void validateStroomQlSaysAFieldInDoubleQuotesInSelectIsText() {
        final String quoted = "from \"Windows events\" select \"User Id\"";
        Mockito.when(queryService.getReferencedDataSource(quoted)).thenReturn(Optional.of(WINDOWS));
        Mockito.when(queryService.validateQuery(quoted)).thenReturn(new ValidateExpressionResult(true, quoted, false));
        Mockito.when(queryService.findFields(Mockito.any())).thenReturn(new ResultPage<>(List.of(
                QueryField.createText("User Id"))));

        assertThat(run(validateTool(), "{\"query\":\"" + quoted.replace("\"", "\\\"") + "\"}"))
                .startsWith("OK. The query is valid")
                .contains("In select, \"User Id\" is that text in every row, not the field: write ${User Id}");
    }

    @Test
    void validateStroomQlSaysADictionaryOverTheLuceneClauseLimitWouldFailWhenRun() {
        final String query = "from \"Linux events\" where Host in dictionary \"Hosts\" select Host";
        final DocRef hosts = new DocRef("Dictionary", "hosts-uuid", "Hosts");
        Mockito.when(queryService.getReferencedDataSource(query)).thenReturn(Optional.of(LINUX));
        Mockito.when(queryService.validateQuery(query)).thenReturn(new ValidateExpressionResult(true, query, false));
        Mockito.when(stroomQlSources.of(query)).thenReturn(List.of(new StroomQlSources.Source(LINUX,
                ExpressionOperator.builder().addTerm(ExpressionTerm.builder().field("Host")
                        .condition(Condition.IN_DICTIONARY).docRef(hosts).build()).build(), false)));
        final LuceneClauseLimit limit = Mockito.mock(LuceneClauseLimit.class);
        Mockito.when(limit.refusal(Mockito.anyList())).thenReturn(Optional.of(LuceneClauseLimit.REFUSAL + "Host"));
        final ValidateStroomQlTool tool = validateTool();
        tool.setLuceneClauseLimit(limit, () -> stroomQlSources);

        assertThat(run(tool, "{\"query\":\"" + query.replace("\"", "\\\"") + "\"}"))
                .isEqualTo("The query parses, but is not valid to run. " + LuceneClauseLimit.REFUSAL + "Host");
    }

    @Test
    void validateStroomQlGivesTheParsersError() {
        final String bad = "from \"Windows events\" selectt User";
        Mockito.when(queryService.getReferencedDataSource(bad)).thenReturn(Optional.of(WINDOWS));
        Mockito.when(queryService.validateQuery(bad))
                .thenReturn(new ValidateExpressionResult(false, "Unexpected token 'selectt' at line 1:24", false));

        assertThat(run(validateTool(), "{\"query\":\"" + bad.replace("\"", "\\\"") + "\"}"))
                .contains("not valid: Unexpected token 'selectt' at line 1:24");
    }

    @Test
    void validateStroomQlRefusesADataSourceTheUserCantUse() {
        final String secret = "from \"Secret events\" select User";
        Mockito.when(queryService.getReferencedDataSource(secret)).thenReturn(Optional.of(SECRET));

        assertThat(run(validateTool(), "{\"query\":\"" + secret.replace("\"", "\\\"") + "\"}"))
                .isEqualTo(ValidateStroomQlTool.NO_DATA_SOURCE);
        Mockito.verify(queryService, Mockito.never()).validateQuery(Mockito.anyString());
        Mockito.verify(auditLog).processedDocuments(Mockito.eq(ToolSession.chat(CHAT)),
                Mockito.eq(List.<DocRef>of()), Mockito.eq(ToolName.VALIDATE_STROOMQL.id()),
                Mockito.eq(secret), Mockito.anyString(), Mockito.eq(false));
    }

    @Test
    void validateStroomQlRefusesAJoinedDataSourceTheUserCantUse() {
        // StroomQL joins: every source is checked, not only the from source.
        final String joined = "from \"Windows events\" join \"Secret events\" as s on User = s.User select User";
        Mockito.when(queryService.getReferencedDataSource(joined)).thenReturn(Optional.of(WINDOWS));
        Mockito.when(stroomQlSources.of(joined)).thenReturn(List.of(
                new StroomQlSources.Source(WINDOWS, null, false),
                new StroomQlSources.Source(SECRET, null, true)));

        assertThat(run(validateTool(), "{\"query\":\"" + joined.replace("\"", "\\\"") + "\"}"))
                .isEqualTo(ValidateStroomQlTool.NO_JOINED_DATA_SOURCE);
        Mockito.verify(queryService, Mockito.never()).validateQuery(Mockito.anyString());
        Mockito.verify(auditLog).processedDocuments(Mockito.eq(ToolSession.chat(CHAT)),
                Mockito.eq(List.of(WINDOWS)), Mockito.eq(ToolName.VALIDATE_STROOMQL.id()), Mockito.eq(joined),
                Mockito.anyString(), Mockito.eq(false));
    }

    @Test
    void validateStroomQlLogsEveryDataSourceAJoinReads() {
        final String joined = "from \"Windows events\" where User in (from \"Linux events\" select User) "
                              + "select User";
        Mockito.when(queryService.getReferencedDataSource(joined)).thenReturn(Optional.of(WINDOWS));
        Mockito.when(stroomQlSources.of(joined)).thenReturn(List.of(
                new StroomQlSources.Source(WINDOWS, null, false),
                new StroomQlSources.Source(LINUX, null, true)));
        Mockito.when(queryService.validateQuery(joined)).thenReturn(new ValidateExpressionResult(true, joined, false));

        assertThat(run(validateTool(), "{\"query\":\"" + joined.replace("\"", "\\\"") + "\"}"))
                .startsWith("OK. The query is valid and reads View 'Windows events' (uuid windows-uuid), joined "
                            + "with Index 'Linux events' (uuid linux-uuid).");
        Mockito.verify(auditLog).processedDocuments(ToolSession.chat(CHAT), List.of(WINDOWS, LINUX),
                ToolName.VALIDATE_STROOMQL.id(), joined, "OK", true);
    }

    @Test
    void proposeQueryOffersACreateQueryButton() {
        // The query is laid out a clause a line, as the new Query document will hold it, and checked as it is.
        final String formatted = "from \"Windows events\"\nselect User";
        Mockito.when(queryService.getReferencedDataSource(formatted)).thenReturn(Optional.of(WINDOWS));
        Mockito.when(queryService.validateQuery(formatted))
                .thenReturn(new ValidateExpressionResult(true, formatted, false));
        final ToolRunContext context = new ToolRunContext(null, null, () -> false);

        final String result = context.run(() -> run(proposeTool(), "{\"name\":\"Windows users\",\"query\":\""
                                                                   + QUERY.replace("\"", "\\\"")
                                                                   + "\",\"description\":\"Who logged on\"}"));

        assertThat(result).contains("offered a 'Create query…' button for 'Windows users'")
                .contains("Nothing is created until they click it");
        assertThat(takeUserActions()).singleElement().satisfies(action -> {
            assertThat(action).containsEntry("action", UserActions.CREATE_QUERY)
                    .containsEntry("name", "Windows users")
                    .containsEntry("query", formatted)
                    .containsEntry("description", "Who logged on");
        });
        // Taken once only.
        assertThat(takeUserActions()).isEmpty();
    }

    @Test
    void proposeQueryRefusesAnInvalidQueryOrOneTheUserCantRun() {
        final String bad = "from \"Windows events\" selectt";
        Mockito.when(queryService.getReferencedDataSource(bad)).thenReturn(Optional.of(WINDOWS));
        Mockito.when(queryService.validateQuery(bad)).thenReturn(new ValidateExpressionResult(false, "Bad", false));
        final String secret = "from \"Secret events\" select User";
        Mockito.when(queryService.getReferencedDataSource(StroomQlFormatter.format(secret)))
                .thenReturn(Optional.of(SECRET));
        final ToolRunContext context = new ToolRunContext(null, null, () -> false);

        assertThat(context.run(() -> run(proposeTool(), "{\"name\":\"n\",\"query\":\""
                                                         + bad.replace("\"", "\\\"") + "\"}")))
                .contains("not valid, so no button was offered");
        assertThat(context.run(() -> run(proposeTool(), "{\"name\":\"n\",\"query\":\""
                                                         + secret.replace("\"", "\\\"") + "\"}")))
                .isEqualTo(ValidateStroomQlTool.NO_DATA_SOURCE);
        assertThat(takeUserActions()).isEmpty();
    }

    @Test
    void proposeQueryRefusesAJoinedDataSourceTheUserCantUseAndLogsWhatItOffers() {
        // The checks before a query is offered cover every data source it names.
        final String joined = "from \"Windows events\" join \"Secret events\" as s on User = s.User select User";
        final String formatted = StroomQlFormatter.format(joined);
        Mockito.when(queryService.getReferencedDataSource(formatted)).thenReturn(Optional.of(WINDOWS));
        Mockito.when(stroomQlSources.of(formatted)).thenReturn(List.of(
                new StroomQlSources.Source(WINDOWS, null, false),
                new StroomQlSources.Source(SECRET, null, true)));
        final ToolRunContext context = new ToolRunContext(null, null, () -> false);

        assertThat(context.run(() -> run(proposeTool(), "{\"name\":\"n\",\"query\":\""
                                                         + joined.replace("\"", "\\\"") + "\"}")))
                .isEqualTo(StroomQlUseCheck.NO_JOINED_DATA_SOURCE);
        assertThat(takeUserActions()).isEmpty();
        Mockito.verify(auditLog).processedDocuments(Mockito.eq(ToolSession.chat(CHAT)), Mockito.eq(List.of(WINDOWS)),
                Mockito.eq(ToolName.PROPOSE_QUERY.id()), Mockito.eq(formatted), Mockito.anyString(), Mockito.eq(false));

        // With a data source the user can use, the button is offered, and logged naming both.
        Mockito.when(stroomQlSources.of(formatted)).thenReturn(List.of(
                new StroomQlSources.Source(WINDOWS, null, false),
                new StroomQlSources.Source(LINUX, null, true)));
        Mockito.when(queryService.validateQuery(formatted))
                .thenReturn(new ValidateExpressionResult(true, formatted, false));
        assertThat(context.run(() -> run(proposeTool(), "{\"name\":\"n\",\"query\":\""
                                                         + joined.replace("\"", "\\\"") + "\"}")))
                .contains("offered a 'Create query…' button");
        Mockito.verify(auditLog).processedDocuments(Mockito.eq(ToolSession.chat(CHAT)),
                Mockito.eq(List.of(WINDOWS, LINUX)), Mockito.eq(ToolName.PROPOSE_QUERY.id()), Mockito.eq(formatted),
                Mockito.anyString(), Mockito.eq(true));
    }

    // The context of a call from an MCP client, with a workspace of its own.
    private ToolCallContext overMcp() {
        final SessionWorkspace sessionWorkspace = Mockito.mock(SessionWorkspace.class);
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-session-1",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                .workspace(sessionWorkspace)
                .userQuestions(UserQuestions.NONE)
                .build();
    }

    private ListDataSourcesTool listTool() {
        return new ListDataSourcesTool(workspace, dataSourceAccess, agentInstructions, auditLog, indexDataCheck);
    }

    private DescribeDataSourceTool describeTool() {
        return new DescribeDataSourceTool(workspace, dataSourceAccess, () -> queryService, agentInstructions,
                new DataSourceDocumentation(documentAccess, dataSourceAccess, () -> docFinder,
                        () -> dependencyService, new XsltStages(documentAccess, Mockito.mock(HeldSchemas.class),
                        Mockito.mock(SteppingWalks.class))), auditLog);
    }

    private ValidateStroomQlTool validateTool() {
        return new ValidateStroomQlTool(workspace, useCheck(), () -> queryService, auditLog);
    }

    private ProposeQueryTool proposeTool() {
        return new ProposeQueryTool(workspace, useCheck(), () -> queryService, auditLog);
    }

    private StroomQlUseCheck useCheck() {
        return new StroomQlUseCheck(dataSourceAccess, () -> queryService, () -> stroomQlSources);
    }

    // Runs a call, keeping the user actions its result offers for takeUserActions.
    private String run(final StroomTool tool, final String arguments) {
        final ToolResult result = tool.execute(new ToolCall("c1", tool.definition().name(), arguments),
                ToolCalls.inChat(CHAT, workspace));
        result.userActions().forEach(action -> offered.add(action.toMap()));
        return result.text();
    }

    // The user actions offered by the calls since this was last called, as the chat shows them.
    private List<Map<String, Object>> takeUserActions() {
        final List<Map<String, Object>> taken = List.copyOf(offered);
        offered.clear();
        return taken;
    }

    @SuppressWarnings("unchecked")
    private static ArgumentCaptor<List<DocRef>> listCaptor() {
        return ArgumentCaptor.forClass((Class<List<DocRef>>) (Class<?>) List.class);
    }

    // An AGENTS doc at the top of the tree, which the user can view.
    private void agents(final String text) {
        final DocRef agents = new DocRef(DocumentationDoc.TYPE, "agents-uuid", AgentInstructions.DOC_NAME);
        Mockito.when(docFinder.findByName(DocumentationDoc.TYPE, AgentInstructions.DOC_NAME, true))
                .thenReturn(List.of(agents));
        Mockito.when(documentAccess.read(agents, DocumentationDoc.class))
                .thenReturn(Optional.of(documentation("agents-uuid", text)));
        Mockito.when(documentAccess.path(agents)).thenReturn("/");
    }

    private static DocumentationDoc documentation(final String uuid, final String text) {
        return new DocumentationDoc(uuid, "doc", null, null, null, null, null, null, text);
    }

    @Test
    void htmlCommentsAreLeftOutOfDocumentation() {
        assertThat(DataSourceDocumentation.withoutComments("a\n<!-- one -->\n\n\n\nb <!-- two\nlines --> c"))
                .isEqualTo("a\n\nb  c");
        assertThat(DataSourceDocumentation.withoutComments("a <!-- never closed")).isEqualTo("a");
        assertThat(DataSourceDocumentation.withoutComments(null)).isEmpty();
    }

    // A pipeline whose Elastic indexing filter writes to an Elasticsearch index by name.
    @Test
    void describeDataSourceGivesOneFieldTheUserNamesLooselyWithAllThatIsKnownOfIt() {
        // As write_documentation documents a pipeline, and as save_xslt keeps the index plan with its XSLT.
        final DocRef pipeline = new DocRef("Pipeline", "pipe-uuid", "Mail indexing");
        final DocRef pipelineDoc = new DocRef(DocumentationDoc.TYPE, "pipe-doc-uuid", "Mail indexing");
        final DocRef xslt = new DocRef(XsltDoc.TYPE, "xslt-uuid", "Mail indexing XSLT");
        Mockito.when(dependencyService.fetchDependencies(Mockito.argThat(criteria ->
                        criteria != null && "touuid:=linux-uuid".equals(criteria.getPartialName())), Mockito.any()))
                .thenReturn(ResultPage.createUnboundedList(List.of(new Dependency(pipeline, LINUX, true))));
        Mockito.when(documentAccess.canView(pipeline)).thenReturn(true);
        Mockito.when(documentAccess.path(pipeline)).thenReturn("/Pipelines");
        Mockito.when(documentAccess.path(pipelineDoc)).thenReturn("/Pipelines");
        Mockito.when(docFinder.findByName(DocumentationDoc.TYPE, "Mail indexing", false))
                .thenReturn(List.of(pipelineDoc));
        Mockito.when(documentAccess.read(pipelineDoc, DocumentationDoc.class)).thenReturn(Optional.of(documentation(
                "pipe-doc-uuid", """
                        | Index field | Description | Type | From (event-logging path) | Sample values |
                        | --- | --- | --- | --- | --- |
                        | `Email/Sender/Id` | The user who sent the email. | keyword | `EventSource/User/Id` \
                        | `alice` |
                        | `Email/Recipient/Id` | The user who received the email. | keyword \
                        | `EventDetail/Send/Destination/User/Id` | `bob`, `carol` |
                        | `Email/Recipient/Name` | The recipient's display name. | keyword | `x` | `Bob B` |
                        """)));
        Mockito.when(documentAccess.findDocRef(pipeline.getUuid())).thenReturn(Optional.of(pipeline));
        Mockito.when(documentAccess.read(pipeline, PipelineDoc.class)).thenReturn(Optional.of(PipelineDoc.builder()
                .uuid("pipe-uuid").name("Mail indexing")
                .pipelineData(new PipelineDataBuilder()
                        .addElement(new PipelineElement("xsltFilter", "XSLTFilter"))
                        .addProperty(new PipelineProperty("xsltFilter", "xslt", new PipelinePropertyValue(xslt)))
                        .build())
                .build()));
        final Map<String, Object> plan = Map.of("backend", "lucene", "index_name", "Linux events",
                "time_field", "EventTime", "fields", List.of(
                        Map.of("name", "Email/Recipient/Id", "type", "keyword",
                                "source", "EventDetail/Send/Destination/User/Id"),
                        Map.of("name", "Email/Sender/Id", "type", "keyword", "source", "EventSource/User/Id")));
        Mockito.when(documentAccess.read(xslt, XsltDoc.class)).thenReturn(Optional.of(XsltDoc.builder()
                .uuid("xslt-uuid").name("Mail indexing XSLT")
                .description(KeptMapping.withMapping("", "index", plan)).build()));
        agents("## Fields\n- Email.Recipient.Id is the mailbox the message was delivered to.\n"
               + "- Use Email/Sender/Id for the actioning user.\n");
        Mockito.when(queryService.findFields(Mockito.any())).thenReturn(new ResultPage<>(List.of(
                QueryField.builder().fldName("Email/Sender/Id").fldType(FieldType.TEXT)
                        .conditionSet(ConditionSet.DEFAULT_TEXT).queryable(true).build(),
                QueryField.builder().fldName("Email/Recipient/Id").fldType(FieldType.TEXT)
                        .conditionSet(ConditionSet.DEFAULT_TEXT).queryable(true).build(),
                QueryField.builder().fldName("Email/Recipient/Name").fldType(FieldType.TEXT)
                        .conditionSet(ConditionSet.DEFAULT_TEXT).queryable(true).build())));

        final String one = run(describeTool(), "{\"data_source\":\"linux-uuid\",\"field\":\"Recipient ID\"}");

        assertThat(one)
                .startsWith("Index 'Linux events' (uuid linux-uuid)")
                .contains("Field: Email/Recipient/Id (")
                .contains("matched as its name has every word (recipient, id)")
                .contains("- conditions: ")
                .contains("- source: EventDetail/Send/Destination/User/Id (the index plan kept with pipeline "
                          + "[Mail indexing]")
                .contains("- description: The user who received the email.")
                .contains("- sample values: `bob`, `carol`")
                .contains("- AGENTS lines naming it (follow them):")
                .contains("Email.Recipient.Id is the mailbox the message was delivered to.")
                .doesNotContain("actioning user")
                // Only the field: not every field, nor the whole documentation.
                .doesNotContain("Fields (3)")
                .doesNotContain("Email/Recipient/Name");

        // Named by what its description says.
        assertThat(run(describeTool(), "{\"data_source\":\"linux-uuid\",\"field\":\"who received it\"}"))
                .contains("Field: Email/Recipient/Id (")
                .contains("matched as its description has received");

        // Several as close: all listed, with why, for the user to choose.
        assertThat(run(describeTool(), "{\"data_source\":\"linux-uuid\",\"field\":\"recipient\"}"))
                .contains("Several fields could be 'recipient'. Ask the user which they mean (don't pick one "
                          + "yourself)")
                .contains("1. Email/Recipient/Id (")
                .contains("2. Email/Recipient/Name (")
                .contains("its name has every word (recipient)")
                .contains("The recipient's display name.")
                .doesNotContain("Field: ");

        // None: the closest by name.
        assertThat(run(describeTool(), "{\"data_source\":\"linux-uuid\",\"field\":\"Hostname\"}"))
                .contains("No field matches 'Hostname'. The closest by name: ")
                .contains("call without field= for every field");
    }

    private static PipelineDoc writingTo(final DocRef pipeline, final String indexName) {
        return PipelineDoc.builder()
                .uuid(pipeline.getUuid())
                .name(pipeline.getName())
                .pipelineData(new PipelineDataBuilder()
                        .addElement(new PipelineElement("elasticIndexingFilter", "ElasticIndexingFilter"))
                        .addProperty(new PipelineProperty("elasticIndexingFilter",
                                DataSourceDocumentation.INDEX_NAME_PROPERTY, new PipelinePropertyValue(indexName)))
                        .build())
                .build();
    }
}
