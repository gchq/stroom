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

import stroom.ai.api.ElasticIgnoredFields;
import stroom.ai.api.ElasticIndexPresence.Presence;
import stroom.ai.api.ElasticIndexPresence.State;
import stroom.ai.api.ElasticIndexTemplates;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.indexing.TemplateMappings;
import stroom.ai.impl.tools.query.IndexSearches;
import stroom.ai.impl.tools.query.IndexSearches.Found;
import stroom.ai.impl.tools.query.IndexSearches.Probe;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.streams.StreamReader.Fetched;
import stroom.dashboard.shared.DashboardDoc;
import stroom.dashboard.shared.TableComponentSettings;
import stroom.docref.DocRef;
import stroom.query.api.Column;
import stroom.query.api.Sort.SortDirection;
import stroom.query.api.datasource.QueryField;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;

/// verify_index: the build's verification dashboard, confirmed by the user, and the test searches through it (the
/// checks themselves are [TestIndexChecks]').
class TestVerifyIndexTool {

    private static final DocRef INDEX = new DocRef(ElasticIndexDoc.TYPE, "i");

    private final IndexingWorld world = new IndexingWorld();
    private final IndexSearches indexSearches = Mockito.mock(IndexSearches.class);
    private final VerifyIndexTool tool = new VerifyIndexTool(
            new IndexChecks(indexSearches, Mockito.mock(PipelineStepping.class), world.processing.feeds.streamReader,
                    world.memory, world.processing.agreements, wait -> {
            }),
            world.indexFields, indexSearches, world.plans, world.world.documentAccess, world.world.guard(),
            world.processing.feeds.consent, world.processing.feeds.plan, world.world.records(),
            world.world.pipelineShapes, new EventsExpectations(world.processing.feeds.streamReader));

    TestVerifyIndexTool() {
        Mockito.when(world.queryService.findFields(any())).thenReturn(new ResultPage<>(List.of(
                QueryField.createId("StreamId"), QueryField.createId("EventId"), QueryField.createDate("@timestamp"),
                QueryField.createKeyword("user.name"))));
        Mockito.when(world.processing.feeds.streamReader.fetch(anyLong(), anyLong(), Mockito.nullable(String.class)))
                .thenReturn(new Fetched("ACME", "Events", "", true, 3L, List.of(), List.of()));
        Mockito.when(indexSearches.search(any(), any(), anyInt(), any())).thenAnswer(inv -> {
            final Probe probe = inv.getArgument(1);
            if (probe.columns().stream().map(Column::getName).toList().equals(List.of("All", "Count"))) {
                return new Found(List.of(Map.of("All", "all", "Count", "3")), List.of(), true);
            }
            return new Found(List.of(Map.of("StreamId", "6", "EventId", "1", "user.name", "alice", "@timestamp",
                    "2026-10-11T08:00:00.000Z")), List.of(), true);
        });
        Mockito.when(indexSearches.count(any(), any(), any())).thenCallRealMethod();
    }

    private void index(final boolean inBuild) {
        world.elasticIndex("i", "ACME-ES", "ecs-acme-v1", null, inBuild);
        world.world.docs.put("i", ((ElasticIndexDoc) world.world.docs.get("i")).copy().timeField("@timestamp")
                .build());
    }

    // The build's index, ecs-acme-v1 on cluster ES_DEV.
    private void onCluster() {
        world.elasticIndex("i", "ACME-ES", "ecs-acme-v1", world.cluster("c", "ES_DEV"), true);
        world.world.docs.put("i", ((ElasticIndexDoc) world.world.docs.get("i")).copy().timeField("@timestamp")
                .build());
    }

    private static String args(final String more) {
        return "{\"build\": \"" + IndexingWorld.BUILD + "\", \"index_uuid\": \"i\", \"backend\": \"elasticsearch\", "
               + "\"stream_ids\": [6], \"expected_documents\": 3, \"fields\": [\"@timestamp\", \"user.name\"], "
               + "\"exact\": [{\"field\": \"user.name\", \"value\": \"alice\"}]" + more + "}";
    }

    private Map<String, Object> call(final String arguments) {
        return call(arguments, IndexingWorld.noForms());
    }

    private Map<String, Object> call(final String arguments, final ToolCallContext context) {
        final ToolResult result = ShownFirst.execute(tool, BuildToolCalls.call(ToolName.VERIFY_INDEX.id(), arguments),
                context);
        assertThat(result.isError()).as(result.text()).isFalse();
        return BuildToolCalls.json(result.text());
    }

    // A user who agrees in every form.
    private ToolCallContext agreeing() {
        return world.forms(question -> Map.of("value", true));
    }

    @Test
    void aFieldTheEventsHoldButNoIndexedDocumentDoesIsSaidToCheckTheXslt() {
        // Under dynamic true, Elasticsearch maps a field once a document holding a value for it is indexed: one no
        // document holds, even unindexed, is one the indexing XSLT didn't write, which reindexing or waiting doesn't
        // change.
        final String said = VerifyIndexTool.lackingSaid(Map.of("ACME - Indexing", List.of("user.role")),
                "ecs-acme-v1", VerifyIndexTool.heldUnindexed(noneIgnored(), INDEX, List.of(6L)),
                mapping("{\"dynamic\": true, \"properties\": {}}"));

        assertThat(said).startsWith("The index ecs-acme-v1 has no field user.role (written by 'ACME - Indexing'): "
                                    + "the Events hold values for them, but no indexed document does")
                .contains("Check the indexing XSLT's source")
                .doesNotContain("minute or two");
    }

    @Test
    void aFieldUnderDynamicFalseIsSaidToBeAddedToTheTemplateNotToCheckTheXslt() {
        // Under dynamic false (a plan's template without the ECS component) a written field is kept in _source, not
        // mapped, and _ignored doesn't name it: the XSLT may well write it.
        for (final String dynamic : List.of("false", "\"runtime\"", "\"strict\"")) {
            final String said = VerifyIndexTool.lackingSaid(Map.of("ACME - Indexing", List.of("user.role")),
                    "ecs-acme-v1", VerifyIndexTool.heldUnindexed(noneIgnored(), INDEX, List.of(6L)),
                    mapping("{\"dynamic\": " + dynamic + ", \"properties\": {}}"));

            assertThat(said).as(dynamic).contains("the index template doesn't map them")
                    .contains("add them to the index template")
                    .doesNotContain("indexing XSLT's source");
        }
    }

    @Test
    void aFieldUnderADynamicObjectFollowsTheObjectNotTheRoot() {
        // The root dynamic false, user.changes mapped dynamically: a name below it is mapped as it arrives.
        final TemplateMappings.Mapping mapping = mapping("{\"dynamic\": false, \"properties\": {\"user\": "
                                                          + "{\"properties\": {\"changes\": {\"type\": \"object\", "
                                                          + "\"dynamic\": true, \"properties\": {}}}}}}");
        final Map<String, List<String>> lacking = new LinkedHashMap<>();
        lacking.put("ACME - Indexing", List.of("user.changes.Mail", "user.role"));

        final String said = VerifyIndexTool.lackingSaid(lacking, "ecs-acme-v1",
                VerifyIndexTool.heldUnindexed(noneIgnored(), INDEX, List.of(6L)), mapping);

        assertThat(said).startsWith("The index ecs-acme-v1 has no field user.changes.Mail (written by 'ACME - "
                                    + "Indexing'): the Events hold values for them, but no indexed document does")
                .contains("has no field user.role (written by 'ACME - Indexing'): the index template doesn't map "
                          + "them");
    }

    @Test
    void aFieldDocumentsHoldUnindexedKeepsTheReindexAdvice() {
        final ElasticIgnoredFields reader = Mockito.mock(ElasticIgnoredFields.class);
        Mockito.when(reader.read(any())).thenReturn(new ElasticIgnoredFields.Result(3, 3, List.of(
                new ElasticIgnoredFields.Field("user.role", 3, ElasticIgnoredFields.Cause.PAST_FIELD_LIMIT, null)),
                false, "{}"));
        final Map<String, List<String>> lacking = new LinkedHashMap<>();
        lacking.put("ACME - Indexing", List.of("user.role", "user.team"));

        final String said = VerifyIndexTool.lackingSaid(lacking, "ecs-acme-v1",
                VerifyIndexTool.heldUnindexed(reader, INDEX, List.of(6L)), mapping("{\"properties\": {}}"));

        // user.team, held by no document under dynamic mapping (the default), is the XSLT's to write; user.role,
        // held unindexed, needs the reindex.
        assertThat(said).startsWith("The index ecs-acme-v1 has no field user.team (written by 'ACME - Indexing'): "
                                    + "the Events hold values for them, but no indexed document does")
                .contains("has no field user.role (written by 'ACME - Indexing'): Stroom doesn't list them")
                .contains("reindex");
    }

    @Test
    void whereTheDocumentsOrTheTemplateCantBeReadTheAdviceCoversBoth() {
        // No reader, a read that fails or names too many, or no template known: as before.
        final ElasticIgnoredFields failing = Mockito.mock(ElasticIgnoredFields.class);
        Mockito.when(failing.read(any())).thenThrow(new ElasticIgnoredFields.Refusal(
                ElasticIgnoredFields.Reason.FAILED, "unreachable"));
        final ElasticIgnoredFields many = Mockito.mock(ElasticIgnoredFields.class);
        Mockito.when(many.read(any())).thenReturn(new ElasticIgnoredFields.Result(3, 3, List.of(), true, "{}"));
        final Map<String, List<String>> lacking = Map.of("ACME - Indexing", List.of("user.role"));
        final String before = IndexFields.missingFieldsSaid(lacking, "ecs-acme-v1");

        assertThat(VerifyIndexTool.heldUnindexed(failing, INDEX, List.of(6L))).isNull();
        assertThat(VerifyIndexTool.heldUnindexed(many, INDEX, List.of(6L))).isNull();
        assertThat(VerifyIndexTool.heldUnindexed(null, INDEX, List.of(6L))).isNull();
        assertThat(VerifyIndexTool.lackingSaid(lacking, "ecs-acme-v1", null, mapping("{\"dynamic\": true}")))
                .isEqualTo(before)
                .contains("check again in a minute or two");
        assertThat(VerifyIndexTool.lackingSaid(lacking, "ecs-acme-v1", Set.of(), null)).isEqualTo(before);
    }

    @Test
    void theTemplatesMappingIsReadFromTheClusterWithItsComponents() {
        final ElasticIndexTemplates reader = Mockito.mock(ElasticIndexTemplates.class);
        Mockito.when(reader.read(INDEX)).thenReturn(new ElasticIndexTemplates.IndexTemplates("ecs-acme-v1", null,
                null, new ElasticIndexTemplates.IndexTemplate(ElasticIndexTemplates.Status.OK, "acme",
                "{\"index_patterns\": [\"ecs-acme-v1*\"], \"composed_of\": [\"acme@settings\"], \"template\": "
                + "{\"mappings\": {\"properties\": {}}}}", List.of(), null),
                List.of(new ElasticIndexTemplates.ComponentTemplate("acme@settings", ElasticIndexTemplates.Status.OK,
                        "{\"template\": {\"mappings\": {\"dynamic\": false}}}", null))));

        assertThat(VerifyIndexTool.clusterMapping(reader, INDEX).dynamicFor("user.role")).isEqualTo("false");
        // A component not read: its dynamic setting isn't known.
        Mockito.when(reader.read(INDEX)).thenReturn(new ElasticIndexTemplates.IndexTemplates("ecs-acme-v1", null,
                null, new ElasticIndexTemplates.IndexTemplate(ElasticIndexTemplates.Status.OK, "acme",
                "{\"composed_of\": [\"acme@settings\"], \"template\": {\"mappings\": {}}}", List.of(), null),
                List.of(new ElasticIndexTemplates.ComponentTemplate("acme@settings",
                        ElasticIndexTemplates.Status.FORBIDDEN, null, "no privilege"))));
        assertThat(VerifyIndexTool.clusterMapping(reader, INDEX)).isNull();
        assertThat(VerifyIndexTool.clusterMapping(null, INDEX)).isNull();
    }

    @Test
    void theAgreedTemplatesMappingIsReadFromWhatTheUserAgreed() {
        final Map<String, Object> agreed = Map.of("dev_tools", "PUT _index_template/acme\n{\"index_patterns\": "
                                                               + "[\"ecs-acme-v1*\"], \"template\": {\"mappings\": "
                                                               + "{\"dynamic\": \"strict\"}}}");

        assertThat(VerifyIndexTool.agreedMapping(agreed).dynamicFor("user.role")).isEqualTo("strict");
        assertThat(VerifyIndexTool.agreedMapping(Map.of("dev_tools", "not a template"))).isNull();
    }

    private static ElasticIgnoredFields noneIgnored() {
        final ElasticIgnoredFields reader = Mockito.mock(ElasticIgnoredFields.class);
        Mockito.when(reader.read(any())).thenReturn(new ElasticIgnoredFields.Result(3, 0, List.of(), false, "{}"));
        return reader;
    }

    @SuppressWarnings("unchecked")
    private static TemplateMappings.Mapping mapping(final String mappings) {
        return TemplateMappings.readMapping((Map<String, Object>) ToolJson.loads(mappings));
    }

    @Test
    void eventsOlderThanTheirTranslationsCodeAreRefusedAndNothingRecorded() {
        // A verification is recorded for the indexing pipeline, so never over Events the translation's code no longer
        // writes.
        index(true);
        final EventsFreshness freshness = Mockito.mock(EventsFreshness.class);
        Mockito.when(freshness.oldSaid(Mockito.eq(List.of(6L)), Mockito.anyString())).thenReturn(Optional.of(
                "Events stream(s) [6] of pipeline 'ACME-Events' were made before its code last changed"));
        tool.setFreshness(() -> freshness);

        final ToolResult result = ShownFirst.execute(tool, BuildToolCalls.call(ToolName.VERIFY_INDEX.id(), args("")),
                IndexingWorld.noForms());

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).startsWith("Nothing verified: Events stream(s) [6]");
        Mockito.verifyNoInteractions(indexSearches);
    }

    @Test
    void aFailedVerificationGivesItsFailedChecksWithoutTheirSamples() {
        // The failures of ten checks must not have to be found by reading 130 lines of the saved result.
        final Map<String, Object> passing = Map.of("check", "events with EventId 1", "expected", 1, "returned", 1,
                "pass", true, "sample", List.of(Map.of("id", "1")));
        final Map<String, Object> failing = Map.of("check", "events with source.ip 10.0.0.1", "expected", 4,
                "returned", 0, "pass", false, "errors", List.of("e1", "e2", "e3", "e4", "e5"),
                "sample", List.of(), "trace", Map.of("record", 1));
        final Map<String, Object> independent = Map.of("check", "every field is in the index", "pass", false,
                "missing", List.of("host.name"));

        assertThat(VerifyIndexTool.failedChecks(List.of(passing, failing, independent)))
                .containsExactly(Map.of("check", "events with source.ip 10.0.0.1", "expected", 4, "returned", 0,
                                "pass", false, "errors", List.of("e1", "e2", "e3", "... 2 more (in checks)")),
                        independent);
    }

    @Test
    void theDashboardsWindowStartsAtTheSamplesEarliestEvent() {
        // Read from the dashboard's own table, newest first, the start would be the earliest of the 100 newest events
        // (2026-10-04), hiding a third of a sample reaching back to 2026-08-08.
        index(true);
        Mockito.doAnswer(inv -> {
            final Probe probe = inv.getArgument(1);
            if (probe.columns().stream().map(Column::getName).toList().equals(List.of("All", "Count"))) {
                return new Found(List.of(Map.of("All", "all", "Count", "3")), List.of(), true);
            }
            final boolean oldestFirst = probe.columns().stream()
                    .anyMatch(column -> "@timestamp".equals(column.getName()) && column.getSort() != null
                                        && column.getSort().getDirection() == SortDirection.ASCENDING);
            return new Found(List.of(Map.of("StreamId", "6", "EventId", "1", "user.name", "alice", "@timestamp",
                    oldestFirst
                            ? "2026-08-08T10:00:00.000Z"
                            : "2026-10-11T08:00:00.000Z")), List.of(), true);
        }).when(indexSearches).search(any(), any(), anyInt(), any());

        call(args(""), agreeing());

        final String start = IndexChecks.windowStart(List.of("2026-08-08T10:00:00.000Z"));
        assertThat(start).isEqualTo("2026-08-05T00:00:00.000Z");
        assertThat(world.shownFirst).singleElement().asString()
                .contains("- **Initial query:** @timestamp from " + start + " through today");
    }

    @Test
    void theBuildsDashboardIsMadeOnceTheUserConfirmsItsColumns() {
        index(true);

        // Without a form the user can't confirm it: nothing is made.
        final ToolResult refused = ShownFirst.execute(tool, BuildToolCalls.call(ToolName.VERIFY_INDEX.id(), args("")),
                IndexingWorld.noForms());
        assertThat(refused.text()).startsWith("Not done: Create the verification dashboard 'ACME-ES-VERIFY' on "
                                              + "index 'ACME-ES'.");
        assertThat(world.world.created).isEmpty();

        final Map<String, Object> verified = call(args(""), agreeing());
        assertThat(world.asked).singleElement().asString()
                .startsWith("Create the verification dashboard 'ACME-ES-VERIFY' on index 'ACME-ES'");
        assertThat(world.shownFirst).singleElement().asString()
                .contains("- **Initial query:** @timestamp from 2026-10-04T00:00:00.000Z through today");
        // The build record keeps the columns chosen.
        assertThat(world.world.created).containsExactly("Documentation:Build record", "Folder:Indexing",
                "Dashboard:ACME-ES-VERIFY");
        final Map<?, ?> dashboard = (Map<?, ?>) verified.get("dashboard");
        assertThat(dashboard.get("saved")).isEqualTo(true);
        assertThat((String) dashboard.get("link")).contains("docType=Dashboard");
        // Among the user's steps (made, but not offered to open).
        assertThat((List<?>) verified.get("user_actions")).singleElement().satisfies(step -> {
            final Map<?, ?> open = (Map<?, ?>) step;
            assertThat(open.get("action")).isEqualTo("open_document");
            assertThat(String.valueOf(open.get("summary"))).startsWith("Open Dashboard 'ACME-ES-VERIFY'");
        });
        assertThat(verified.get("passed")).isEqualTo(true);
        final DashboardDoc made = (DashboardDoc) world.world.docs.get(String.valueOf(dashboard.get("uuid")));
        final TableComponentSettings table = (TableComponentSettings) made.getDashboardConfig().getComponents()
                .get(1).getSettings();
        assertThat(table.getColumns().stream().map(Column::getName))
                .containsExactly("@timestamp", "user.name", "StreamId", "EventId");
        assertThat(world.world.nodes.get(made.getUuid()).parent)
                .isEqualTo(world.world.folder("System/" + BuildWorld.WORKSPACE + "/" + IndexingWorld.BUILD
                                              + "/Indexing").uuid);
    }

    @Test
    void theBuildsVerificationDashboardOfTheIndexIsReusedWhateverItWasNamed() {
        // Otherwise the dashboard may be named "<base> -VERIFY" by the agent, then "<base> V1-VERIFY" by the index
        // doc's name, and the first's columns changed again and again.
        index(true);
        final DocRef made = world.world.inBuild(IndexingWorld.BUILD, DashboardDoc.TYPE, "ACME -VERIFY", "dash");
        world.world.docs.put(made.getUuid(), DashboardDoc.builder().uuid("dash").name("ACME -VERIFY").version("v0")
                .dashboardConfig(IndexChecks.dashboardConfig(new DocRef(ElasticIndexDoc.TYPE, "i", "ACME-ES"),
                        List.of("@timestamp"), "@timestamp", null))
                .build());

        final Map<String, Object> verified = call(args(", \"dashboard_name\": \"ACME V1-VERIFY\""), agreeing());

        assertThat(world.asked).singleElement().asString().startsWith("Change the columns of dashboard 'ACME -VERIFY'");
        assertThat(world.shownFirst).singleElement().asString()
                // Every column, never cut, on one line separated by commas.
                .contains("- **Columns (newest first):** @timestamp, user.name")
                .doesNotContain("\n  - @timestamp");
        assertThat(world.world.created).containsExactly("Documentation:Build record");
        assertThat(((Map<?, ?>) verified.get("dashboard")).get("uuid")).isEqualTo("dash");
        assertThat(String.valueOf(verified.get("dashboard_name_ignored"))).startsWith("'ACME V1-VERIFY' not used");
    }

    @Test
    void anIndexNotOnItsClusterYetIsRefusedSayingNothingWasIndexedIntoIt() {
        // Called before anything is indexed, verify_index's search would otherwise fail with Elasticsearch's
        // own "no such index"; the indexing pipeline writing to another name is said too.
        onCluster();
        world.processing.elastic("p1");
        final List<String> lookedUp = new ArrayList<>();
        tool.setIndexPresence((cluster, name) -> {
            lookedUp.add(cluster.getUuid() + ":" + name);
            return Presence.absent();
        });

        final ToolResult result = ShownFirst.execute(tool, BuildToolCalls.call(ToolName.VERIFY_INDEX.id(),
                args(", \"pipeline_uuid\": \"p1\"")), IndexingWorld.noForms());

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).isEqualTo("Nothing verified: index 'ecs-acme-v1' (Elastic Index 'ACME-ES') "
                                            + "doesn't exist on cluster ES_DEV, so nothing has been indexed into "
                                            + "it: Elasticsearch makes an index with its first document. The "
                                            + "indexing pipeline writes to 'ecs-acme-v2', not to 'ecs-acme-v1', the "
                                            + "index Elastic Index 'ACME-ES' names. Why none was indexed is in the "
                                            + "indexing pipeline's Error streams (summarise_streams kind=errors).");
        assertThat(lookedUp).containsExactly("c:ecs-acme-v1");
        Mockito.verifyNoInteractions(indexSearches);
    }

    @Test
    void anIndexOnItsClusterOrNotKnownToBeAbsentIsSearched() {
        onCluster();
        for (final State state : List.of(State.PRESENT, State.UNKNOWN)) {
            tool.setIndexPresence((cluster, name) -> new Presence(state, List.of(), List.of(name), List.of(), 3L,
                    null));

            assertThat(call(args(""), agreeing()).get("passed")).as(state.name()).isEqualTo(true);
        }
    }

    @Test
    void anIndexFromElsewhereIsSearchedThroughAnUnsavedDashboard() {
        index(false);

        final Map<String, Object> verified = call(args(""));

        final Map<?, ?> dashboard = (Map<?, ?>) verified.get("dashboard");
        assertThat(dashboard.get("saved")).isEqualTo(false);
        assertThat(dashboard.containsKey("link")).isFalse();
        assertThat(verified.get("passed")).isEqualTo(true);
        assertThat(world.world.created).isEmpty();
    }

    @Test
    void checksFalseMakesTheDashboardAndGivesItsLinkWithNoSearches() {
        index(true);
        final Map<String, Object> skipped = call(args(", \"checks\": false"), agreeing());

        assertThat(skipped.get("checks_skipped")).isEqualTo("as the user asked");
        assertThat(skipped).doesNotContainKey("checks");
        assertThat((String) ((Map<?, ?>) skipped.get("dashboard")).get("link")).contains("docType=Dashboard");
        // Not the build's index: nothing to give without the checks.
        world.world.docs.remove("i");
        final TestVerifyIndexTool other = new TestVerifyIndexTool();
        other.index(false);
        final ToolResult refused = ShownFirst.execute(other.tool, BuildToolCalls.call(ToolName.VERIFY_INDEX.id(),
                args(", \"checks\": false")), IndexingWorld.noForms());
        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).contains("so no dashboard is saved for it");
    }

    @Test
    void columnsNotInTheIndexAreCorrectedOrDroppedAndSaid() {
        // The agent asked the columns with an ask_user of its own; the tool checks its suggestion against the
        // index's fields and puts it to the user in the dashboard's form.
        index(true);

        final Map<String, Object> verified = call(args("").replace("\"fields\": [\"@timestamp\", \"user.name\"]",
                "\"fields\": [\"@timestamp\", \"User.Name\", \"EventSource.User.Id\"]"), agreeing());

        assertThat(((Map<?, ?>) verified.get("dashboard")).get("columns")).isEqualTo(List.of("@timestamp",
                "user.name"));
        assertThat(world.shownFirst).singleElement().asString()
                .contains("User.Name -> user.name", "EventSource.User.Id dropped (not a field of the index)");
    }

    @Test
    void theUserTicksTheColumnsInTheDashboardsFormAndARerunKeepsThem() {
        index(true);

        // The agent's set ticked, the index's other fields offered unticked, in one tick list (not a question for
        // each column): the user adds user.name.
        final Map<String, Object> verified = call(args("").replace("\"fields\": [\"@timestamp\", \"user.name\"]",
                "\"fields\": [\"@timestamp\"], \"fields_reason\": \"the time is enough\""),
                world.forms(question -> Map.of("value", true, VerifyIndexTool.COLUMNS_KEY, List.of("user.name",
                        "@timestamp"))));

        final Map<?, ?> properties = (Map<?, ?>) world.forms.getLast().get("properties");
        assertThat(List.<Object>copyOf(properties.keySet())).containsExactly("value", VerifyIndexTool.COLUMNS_KEY);
        final Map<?, ?> columns = (Map<?, ?>) properties.get(VerifyIndexTool.COLUMNS_KEY);
        assertThat(columns.get("type")).isEqualTo("array");
        assertThat(columns.get("title")).isEqualTo("Columns");
        assertThat(columns.get("default")).isEqualTo(List.of("@timestamp"));
        assertThat(List.<Object>copyOf((List<?>) ((Map<?, ?>) columns.get("items")).get("enum")))
                .startsWith("@timestamp").contains("user.name");
        // In the order offered, whatever order the client sent them in.
        assertThat(((Map<?, ?>) verified.get("dashboard")).get("columns")).isEqualTo(List.of("@timestamp",
                "user.name"));
        assertThat(world.shownFirst).singleElement().asString().contains("the time is enough");
        assertThat(world.world.records().indexingChoices(IndexingWorld.BUILD))
                .containsEntry(VerifyIndexTool.DASHBOARD_COLUMNS, Map.of("ACME-ES", List.of("@timestamp",
                        "user.name")));
        // Run again with no columns given: the dashboard's are kept, nothing asked again.
        final int asked = world.asked.size();
        final Map<String, Object> again = call(args("").replace("\"fields\": [\"@timestamp\", \"user.name\"], ",
                ""), agreeing());
        assertThat(((Map<?, ?>) again.get("dashboard")).get("columns")).isEqualTo(List.of("@timestamp",
                "user.name"));
        assertThat(world.asked).hasSize(asked);
    }

    @Test
    void withNoColumnsGivenTheDefaultIsTheIndexsOwnCoreFields() {
        index(true);

        final Map<String, Object> verified = call(args("").replace("\"fields\": [\"@timestamp\", \"user.name\"], ",
                ""), agreeing());

        assertThat(((Map<?, ?>) verified.get("dashboard")).get("columns")).isEqualTo(List.of("@timestamp",
                "user.name"));
    }

    @Test
    void aSearchThatWouldMisleadIsRefusedBeforeAnythingIsMade() {
        index(true);

        final ToolResult refused = ShownFirst.execute(tool, BuildToolCalls.call(ToolName.VERIFY_INDEX.id(), args(
                ", \"searches\": [{\"field\": \"user.name\", \"condition\": \"STARTS_WITH\", \"value\": \"al\"}]")),
                IndexingWorld.noForms());

        assertThat(refused.text()).contains("These searches would give a misleading answer")
                .contains("use EQUALS 'al*'");
        assertThat(world.world.created).isEmpty();
    }
}
