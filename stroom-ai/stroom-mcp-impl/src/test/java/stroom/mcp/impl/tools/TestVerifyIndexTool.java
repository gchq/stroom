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
import stroom.ai.api.ElasticIndexPresence;
import stroom.ai.api.ElasticIndexPresence.Presence;
import stroom.ai.api.ElasticIndexPresence.State;
import stroom.ai.api.ElasticIndexTemplates;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.PlannedField;
import stroom.ai.impl.tools.indexing.TemplateMappings;
import stroom.ai.impl.tools.query.IndexSearches;
import stroom.ai.impl.tools.query.IndexSearches.Found;
import stroom.ai.impl.tools.query.IndexSearches.Probe;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.streams.StreamReader.Fetched;
import stroom.ai.impl.tools.streams.StreamReader.Records;
import stroom.dashboard.shared.DashboardDoc;
import stroom.dashboard.shared.TableComponentSettings;
import stroom.docref.DocRef;
import stroom.pipeline.shared.PipelineDoc;
import stroom.query.api.Column;
import stroom.query.api.Sort.SortDirection;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.search.elastic.shared.ElasticIndexField;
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
    // The plans of the verify_index made by withPlanKept.
    private IndexPlans staleAs;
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
    void aCallIsFinishedWithNoCheckLeftAndNoByTypeTableLeftForACallMadeAgain() {
        // What a call carries to the next is forgotten only once a call finished: forgotten after a call that ran
        // out of time, the next started again from the start, and never finished.
        assertThat(VerifyIndexTool.finished(Map.of("passed", true))).isTrue();
        assertThat(VerifyIndexTool.finished(Map.of("unfinished", List.of("exact user.name=alice")))).isFalse();
        assertThat(VerifyIndexTool.finished(Map.of(TypePresence.KEY, Map.of("unproven", "call again")))).isFalse();
        // Too long for a search's wait: a call made again won't finish it either.
        assertThat(VerifyIndexTool.finished(Map.of(TypePresence.KEY, Map.of("too_long", "left out")))).isTrue();
    }

    @Test
    void documentsBeyondTheDashboardsRowsAreSaid() {
        // The user, sent to the dashboard to check 2,457 documents, saw 1,000 rows.
        final Map<String, Object> searched = Map.of("checks", List.of(
                Map.of("check", "documents for streams [6, 7]", "returned", 2457L),
                Map.of("check", "exact EventId=1", "returned", 1L)));

        assertThat(VerifyIndexTool.rowsShown(searched, 1000)).hasValueSatisfying(note -> assertThat(note)
                .startsWith("The dashboard's table shows at most 1000 rows, of the 2457 documents searched"));
        assertThat(VerifyIndexTool.rowsShown(searched, 5000)).isEmpty();
        assertThat(VerifyIndexTool.rowsShown(Map.of(), 1000)).isEmpty();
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
    void aFieldTheIndexMapsAsATypeOfAnotherFamilyThanThePlanFailsVerification() {
        final Map<String, Object> agreed = new LinkedHashMap<>(Map.of("dev_tools", """
                PUT _index_template/acme
                {"index_patterns": ["ecs-acme-v1*"], "template": {"mappings": {"properties": {
                 "user": {"properties": {"name": {"type": "keyword"}}}, "event": {"properties": {
                 "duration": {"type": "long"}, "code": {"type": "keyword"}}}, "message": {"type": "text"}}}}}"""));
        // As the index maps them, read with the doc: by the template applying, or the cluster's dynamic rules.
        final ElasticIndexDoc doc = ElasticIndexDoc.builder().uuid("e").name("acme").indexName("ecs-acme-v1")
                .fields(List.of(
                        ElasticIndexField.builder().fldName("user.name").fldType(FieldType.TEXT).nativeType("text")
                                .build(),
                        ElasticIndexField.builder().fldName("event.duration").fldType(FieldType.INTEGER)
                                .nativeType("integer").build(),
                        ElasticIndexField.builder().fldName("event.code").fldType(FieldType.KEYWORD)
                                .nativeType("keyword").build()))
                .build();

        final Map<String, Object> check = VerifyIndexTool.mistypedCheck(agreed, doc).orElseThrow();

        assertThat(check).containsEntry("pass", false)
                .containsEntry("mistyped", List.of("user.name: mapped text in the index, the plan maps keyword"))
                .containsEntry("noted", List.of("event.duration: mapped integer where the plan maps long (both whole "
                                                + "number types: searched the same way)"));
        assertThat(String.valueOf(check.get("next"))).contains("has the index dropped and reindexed");

        // All as planned: no check said, unless the user's own template was committed in the agreed one's place.
        final ElasticIndexDoc right = doc.copy().fields(List.of(ElasticIndexField.builder().fldName("user.name")
                .fldType(FieldType.KEYWORD).nativeType("keyword").build())).build();
        assertThat(VerifyIndexTool.mistypedCheck(agreed, right)).isEmpty();
        agreed.put(TemplateReviews.COMMITTED_AS, "acme-hot");
        assertThat(VerifyIndexTool.mistypedCheck(agreed, right).orElseThrow()).containsEntry("pass", true)
                .doesNotContainKey("mistyped");
        // Nothing to compare: no agreed template, or no types read.
        assertThat(VerifyIndexTool.mistypedCheck(Map.of(), doc)).isEmpty();
        assertThat(VerifyIndexTool.mistypedCheck(agreed, doc.copy().fields(List.of()).build())).isEmpty();
    }

    @Test
    void eachIndexAnIndexNameWithVariablesWroteToHoldsTheDocumentsTheEventsGiveIt() {
        final ElasticIndexPresence.Indices read = ElasticIndexPresence.Indices.of(List.of(
                new ElasticIndexPresence.ConcreteIndex("w-security-v1", 2L, "{}", null),
                new ElasticIndexPresence.ConcreteIndex("w-sysmon-v1", 1L, "{}", null),
                // Matched by the pattern, holding none of the streams' documents: not listed.
                new ElasticIndexPresence.ConcreteIndex("w-old-v1", 0L, "{}", null)), false);

        final Map<String, Object> passed = VerifyIndexTool.documentsByIndexCheck(read,
                new EventsExpectations.ExpectedPerIndex(Map.of("w-security-v1", 2L, "w-sysmon-v1", 1L), "counted"),
                "w*-v1");

        assertThat(passed).containsEntry("pass", true)
                .containsEntry("check", "documents of each index the index name's variables give ('w*-v1')")
                .containsEntry("indices", List.of(
                        Map.of("index", "w-security-v1", "documents", 2L, "expected", 2L),
                        Map.of("index", "w-sysmon-v1", "documents", 1L, "expected", 1L)))
                .doesNotContainKey("unproven");

        // A document in the wrong index, and an index the Events give documents to that has none: failed.
        final Map<String, Object> failed = VerifyIndexTool.documentsByIndexCheck(read,
                new EventsExpectations.ExpectedPerIndex(Map.of("w-security-v1", 3L, "w-rs-v1", 0L), "counted"),
                "w*-v1");
        assertThat(failed).containsEntry("pass", false).containsKey("next").doesNotContainKey("unproven");
        assertThat(failed.get("indices")).isEqualTo(List.of(
                Map.of("index", "w-rs-v1", "documents", 0L, "expected", 0L),
                Map.of("index", "w-security-v1", "documents", 2L, "expected", 3L),
                Map.of("index", "w-sysmon-v1", "documents", 1L, "expected", 0L)));
    }

    @Test
    void theDocumentsExpectedOfEachIndexAreNamedAsTheDocsPatternNamesThem() {
        // A copied pipeline's kept plan may still name the version it was copied from.
        final EventsExpectations.ExpectedPerIndex expected = new EventsExpectations.ExpectedPerIndex(Map.of(
                "w-security-v1", 2L, "w-sysmon-v1", 1L), "counted");

        assertThat(VerifyIndexTool.renamed(expected, "w*-v1", "w*-v2").counts())
                .isEqualTo(Map.of("w-security-v2", 2L, "w-sysmon-v2", 1L));
        assertThat(VerifyIndexTool.renamed(expected, "w*-v1", "w*-v1")).isSameAs(expected);
        final EventsExpectations.ExpectedPerIndex other = VerifyIndexTool.renamed(expected, "w*-v1", "w*-*-v2");
        assertThat(other.counts()).isNull();
        assertThat(other.said()).isEqualTo("not counted from the Events: the Elastic Index doc's pattern 'w*-*-v2' "
                                           + "isn't the kept plan's 'w*-v1'");
    }

    @Test
    void eachIndexsDocumentsAreUnprovenWhereTheEventsOrTheClusterCantSay() {
        final ElasticIndexPresence.Indices read = ElasticIndexPresence.Indices.of(List.of(
                new ElasticIndexPresence.ConcreteIndex("w-security-v1", 2L, "{}", null)), false);

        final Map<String, Object> longer = VerifyIndexTool.documentsByIndexCheck(read,
                new EventsExpectations.ExpectedPerIndex(null, "not counted from the Events: stream 6 (longer)"),
                "w*-v1");
        assertThat(longer).containsEntry("pass", false).containsEntry("independent", false)
                .containsEntry("unproven", "not counted from the Events: stream 6 (longer)")
                .containsEntry("indices", List.of(Map.of("index", "w-security-v1", "documents", 2L)));

        final Map<String, Object> uncounted = VerifyIndexTool.documentsByIndexCheck(
                ElasticIndexPresence.Indices.of(List.of(new ElasticIndexPresence.ConcreteIndex("w-sysmon-v1", null,
                        null, "refused")), true),
                new EventsExpectations.ExpectedPerIndex(Map.of("w-sysmon-v1", 1L), "counted"), "w*-v1");
        assertThat(uncounted).containsEntry("pass", false)
                .containsEntry("unproven", "not counted on the cluster: 'w-sysmon-v1' (refused); 'w*-v1' stands for "
                                           + "more indices than were read");
    }

    @Test
    void eachIndexIsCheckedForFieldsMappedOtherwiseThanThePlan() {
        final Map<String, Object> agreed = Map.of("dev_tools", """
                PUT _index_template/acme
                {"index_patterns": ["w*-v1"], "template": {"mappings": {"properties": {
                 "user": {"properties": {"name": {"type": "keyword"}}}}}}}""");
        final Map<String, Map<String, String>> byIndex = new LinkedHashMap<>();
        byIndex.put("w-security-v1", Map.of("user.name", "keyword"));
        byIndex.put("w-sysmon-v1", Map.of("user.name", "text"));

        final Map<String, Object> check = VerifyIndexTool.mistypedCheck(agreed, byIndex, true).orElseThrow();

        assertThat(check).containsEntry("pass", false)
                .containsEntry("check", "each field the agreed index template maps is mapped in each index as the "
                                        + "plan types it")
                .containsEntry("mistyped", List.of("'w-sysmon-v1' user.name: mapped text in the index, the plan "
                                                   + "maps keyword"));
        assertThat(String.valueOf(check.get("next"))).startsWith("The index template applying to 'w-security-v1', "
                                                                 + "'w-sysmon-v1' left these fields");
        byIndex.put("w-sysmon-v1", Map.of("user.name", "keyword"));
        assertThat(VerifyIndexTool.mistypedCheck(agreed, byIndex, true)).isEmpty();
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

    @Test
    void withAPlanKeptStroomCountsTheDocumentsExpectedAndIgnoresADifferentCountGiven() {
        // The agent gave the 500 events check_events read for streams of more records: taken as the truth, the
        // build went off chasing documents that were never missing.
        onCluster();
        final VerifyIndexTool planned = withPlanKept();
        Mockito.when(world.processing.feeds.streamReader.readRecords(anyLong(), anyLong(), anyInt(),
                        Mockito.nullable(String.class), anyInt()))
                .thenReturn(new Records(List.of(event("alice"), event("alice"), event("bob")), new Fetched("ACME",
                        "Events", "", true, 3L, List.of(), List.of())));

        final Map<String, Object> verified = callWith(planned, args(", \"pipeline_uuid\": \"p1\"")
                .replace("\"expected_documents\": 3", "\"expected_documents\": 500"), agreeing());

        assertThat(String.valueOf(verified.get("expected_documents")))
                .startsWith("counted from the Events: stream 6 3 (3 in all)")
                .contains("The expected_documents given (500) differed and was ignored");
        final Map<?, ?> documents = (Map<?, ?>) ((List<?>) verified.get("checks")).getFirst();
        assertThat(documents.get("expected")).isEqualTo(3);
        // As many found as Stroom counted (the hit's trace fails here, stepping being off).
        assertThat(documents.get("returned")).isEqualTo(3);
    }

    @Test
    void withAPlanKeptNoCountNeedBeGiven() {
        onCluster();
        final VerifyIndexTool planned = withPlanKept();
        Mockito.when(world.processing.feeds.streamReader.readRecords(anyLong(), anyLong(), anyInt(),
                        Mockito.nullable(String.class), anyInt()))
                .thenReturn(new Records(List.of(event("alice"), event("alice"), event("bob")), new Fetched("ACME",
                        "Events", "", true, 3L, List.of(), List.of())));

        final Map<String, Object> verified = callWith(planned, args(", \"pipeline_uuid\": \"p1\"")
                .replace("\"expected_documents\": 3, ", ""), agreeing());

        assertThat(String.valueOf(verified.get("expected_documents"))).isEqualTo("counted from the Events: stream 6 "
                                                                                 + "3 (3 in all)");
        assertThat(((Map<?, ?>) ((List<?>) verified.get("checks")).getFirst()).get("returned")).isEqualTo(3);
    }

    @Test
    void thePlannedFieldsAreCheckedByPresenceAndTabledForEveryDocumentOfTheStreams() {
        // A field missing from most documents was found only for an ECS core field, from the Events alone.
        onCluster();
        final VerifyIndexTool planned = withPlanKept();
        Mockito.when(world.processing.feeds.streamReader.readRecords(anyLong(), anyLong(), anyInt(),
                        Mockito.nullable(String.class), anyInt()))
                .thenReturn(new Records(List.of(event("alice"), event(""), event("")), new Fetched("ACME",
                        "Events", "", true, 3L, List.of(), List.of())));

        final Map<String, Object> verified = callWith(planned, args(", \"pipeline_uuid\": \"p1\"")
                .replace("\"expected_documents\": 3, ", ""), agreeing());

        assertThat(verified).doesNotContainKey("findings");
        final Map<?, ?> presence = ((List<?>) verified.get("checks")).stream()
                .map(check -> (Map<?, ?>) check)
                .filter(check -> TypePresence.CHECK.equals(check.get("check")))
                .findFirst()
                .orElseThrow();
        assertThat(presence.get("counted")).isEqualTo("by Stroom");
        final Map<?, ?> table = (Map<?, ?>) verified.get(TypePresence.KEY);
        assertThat(String.valueOf(table.get("counted"))).isEqualTo("by Stroom, every document of streams [6]");
        assertThat(String.valueOf(table.get("table"))).startsWith("| field | all |");
    }

    @Test
    void valuesTheEventsHoldThatNoFieldHoldsAreAFindingNotAFailure() {
        onCluster();
        final VerifyIndexTool planned = withPlanKept(FieldPlan.of("elasticsearch", "ecs-acme-v1", "@timestamp",
                List.of(PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                        PlannedField.of("user.name", "keyword", "EventSource/User/Id"),
                        PlannedField.of("event.reason", "keyword", "EventDetail/Network/*/Outcome/Description")))
                .withConvention("ecs", List.of()));
        Mockito.when(world.processing.feeds.streamReader.readRecords(anyLong(), anyLong(), anyInt(),
                        Mockito.nullable(String.class), anyInt()))
                .thenReturn(new Records(List.of(event("alice", "<Authenticate><Outcome><Success>false</Success>"
                                                               + "<Reason>Incorrect Password</Reason></Outcome>"
                                                               + "</Authenticate>"),
                        event("alice", "<Network><Deny><Outcome><Description>blocked</Description></Outcome></Deny>"
                                       + "</Network>"), event("bob")), new Fetched("ACME", "Events", "", true, 3L,
                        List.of(), List.of())));

        final Map<String, Object> verified = callWith(planned, args(", \"pipeline_uuid\": \"p1\"")
                .replace("\"expected_documents\": 3, ", ""), agreeing());

        final Map<?, ?> findings = (Map<?, ?>) verified.get("findings");
        assertThat(findings.get("values_no_field_holds")).isEqualTo(List.of("event.reason is empty in 1 of 3 events "
                                                                            + "read that have a value at "
                                                                            + "EventDetail/Authenticate/Outcome/Reason."
                                                                            + " No field holds it."));
        assertThat(String.valueOf(findings.get("values_next"))).contains("saying a change now means indexing again");
        assertThat(findings.get("paths_no_field_reads")).isEqualTo(List.of(
                "EventDetail/Authenticate/Outcome/Reason: 1 of 3 events read",
                "EventDetail/Authenticate/Outcome/Success: 1 of 3 events read"));
        assertThat(findings.containsKey("core_fields_mostly_empty")).isFalse();

        // A path whose field the user took out of the plan is left out of the findings.
        Mockito.doReturn(Set.of("EventDetail/Authenticate/Outcome/Reason")).when(staleAs)
                .removedSources(Mockito.any(), Mockito.any());
        final Map<?, ?> without = (Map<?, ?>) callWith(planned, args(", \"pipeline_uuid\": \"p1\"")
                .replace("\"expected_documents\": 3, ", ""), agreeing()).get("findings");
        assertThat(without.containsKey("values_no_field_holds")).isFalse();
        assertThat(without.get("paths_no_field_reads")).isEqualTo(List.of(
                "EventDetail/Authenticate/Outcome/Success: 1 of 3 events read"));
    }

    @Test
    void thePathsNoFieldReadsAreCutToTheMostFilled() {
        // A wide source has hundreds of paths no field reads: the result listed every one.
        onCluster();
        final VerifyIndexTool planned = withPlanKept(FieldPlan.of("elasticsearch", "ecs-acme-v1", "@timestamp",
                List.of(PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                        PlannedField.of("user.name", "keyword", "EventSource/User/Id")))
                .withConvention("ecs", List.of()));
        final StringBuilder data = new StringBuilder("<Authenticate>");
        for (int i = 0; i < VerifyIndexTool.MOST_UNREAD_PATHS + 5; i++) {
            data.append("<Data Name=\"k").append(i).append("\" Value=\"v\"/>");
        }
        data.append("</Authenticate>");
        Mockito.when(world.processing.feeds.streamReader.readRecords(anyLong(), anyLong(), anyInt(),
                        Mockito.nullable(String.class), anyInt()))
                .thenReturn(new Records(List.of(event("alice", data.toString()), event("bob"), event("carol")),
                        new Fetched("ACME", "Events", "", true, 3L, List.of(), List.of())));

        final Map<?, ?> findings = (Map<?, ?>) callWith(planned, args(", \"pipeline_uuid\": \"p1\"")
                .replace("\"expected_documents\": 3, ", ""), agreeing()).get("findings");

        final List<?> paths = (List<?>) findings.get("paths_no_field_reads");
        assertThat(paths).hasSize(VerifyIndexTool.MOST_UNREAD_PATHS + 1);
        assertThat(paths.getLast()).isEqualTo("(5 more)");
    }

    @Test
    void withNoPlanKeptTheCountMustStillBeGiven() {
        onCluster();

        final ToolResult refused = ShownFirst.execute(tool, BuildToolCalls.call(ToolName.VERIFY_INDEX.id(),
                args("").replace("\"expected_documents\": 3, ", "")), agreeing());

        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).startsWith("Give expected_documents: the Events records in those streams. No "
                                              + "plan is kept with the indexing XSLT");
        assertThat(world.world.created).isEmpty();
        // Given, it is used as given.
        assertThat(String.valueOf(call(args(""), agreeing()).get("expected_documents"))).isEqualTo("given: 3");
    }

    @Test
    void withNoPipelineGivenTheBuildsPipelineWritingToTheIndexWithAPlanIsTaken() {
        // Without pipeline_uuid the kept plan wasn't found: the documents went uncounted from the Events, and the
        // fields written, their types, the hits' tracing and the cache's code key were all skipped in silence.
        onCluster();
        world.processing.pipeline(new DocRef(PipelineDoc.TYPE, "p1", "ACME-Indexing"), true, "");
        world.processing.layers("p1", world.processing.layer("p1", "xsltFilter", "XSLTFilter",
                        "elasticIndexingFilter", "ElasticIndexingFilter")
                .property("elasticIndexingFilter", "indexName", "ecs-acme-v1")
                .property("elasticIndexingFilter", "cluster", ProcessingWorld.CLUSTER));
        final VerifyIndexTool planned = withPlanKept();
        Mockito.when(world.processing.feeds.streamReader.readRecords(anyLong(), anyLong(), anyInt(),
                        Mockito.nullable(String.class), anyInt()))
                .thenReturn(new Records(List.of(event("alice"), event("alice"), event("bob")), new Fetched("ACME",
                        "Events", "", true, 3L, List.of(), List.of())));

        final Map<String, Object> verified = callWith(planned, args("").replace("\"expected_documents\": 3, ", ""),
                agreeing());

        assertThat(String.valueOf(verified.get("expected_documents"))).isEqualTo("counted from the Events: stream 6 "
                                                                                 + "3 (3 in all)");
        assertThat(verified).doesNotContainKey("not_checked");
    }

    @Test
    void withNoPipelineGivenOrFoundTheChecksSkippedAreSaid() {
        onCluster();

        final Map<String, Object> verified = call(args(""), agreeing());

        assertThat(String.valueOf(verified.get("not_checked"))).startsWith("No indexing pipeline was given")
                .contains("each hit traced back to its record");
    }

    @Test
    void aPlanWhoseXsltWasEditedByHandIsLeftOutOfTheCounts() {
        // The plan, no longer what the XSLT writes, gave the documents and values expected: a hand edit's documents
        // failed as missing, or its missing ones passed as planned.
        onCluster();
        final VerifyIndexTool planned = withPlanKept();
        Mockito.doReturn(Optional.of("its indexing XSLT 'ACME-INDEX' was edited by hand")).when(staleAs)
                .handEdited("p1");

        final ToolResult refused = ShownFirst.execute(planned, BuildToolCalls.call(ToolName.VERIFY_INDEX.id(),
                args(", \"pipeline_uuid\": \"p1\"").replace("\"expected_documents\": 3, ", "")), agreeing());
        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).contains("The plan kept with the indexing XSLT is left out: its indexing XSLT "
                                            + "'ACME-INDEX' was edited by hand")
                .contains("draft_index_mapping changes=");

        final Map<String, Object> verified = callWith(planned, args(", \"pipeline_uuid\": \"p1\""), agreeing());
        assertThat(verified.get("expected_documents")).isEqualTo("given: 3");
        assertThat(String.valueOf(verified.get("plan_left_out"))).contains("was edited by hand");
    }

    @Test
    void checksThatAllPassButNoneCouldFailOnItsOwnArePartialNotPassed() {
        // A drop_when stream counted only up to the events read, and a time range, passed alone: the index could be
        // missing almost everything and still be recorded as verified.
        final Map<String, Object> found = new LinkedHashMap<>();
        found.put("passed", true);
        found.put("checks", List.of(Map.of("check", IndexChecks.DOCUMENTS_CHECK + " [6]", "pass", true),
                Map.of("check", "@timestamp between a and b", "pass", true),
                Map.of("check", "user.name = alice", "pass", true, "independent", false)));

        VerifyIndexTool.partial(found);

        assertThat(found).containsEntry("passed", false);
        assertThat(String.valueOf(found.get("partial"))).startsWith("Every check passed, but none could fail on its "
                                                                    + "own");
        // One independent pass is enough.
        final Map<String, Object> passed = new LinkedHashMap<>(Map.of("passed", true, "checks", List.of(
                Map.of("check", IndexChecks.DOCUMENTS_CHECK + " [6]", "pass", true),
                Map.of("check", "user.name = alice", "pass", true))));
        VerifyIndexTool.partial(passed);
        assertThat(passed).containsEntry("passed", true).doesNotContainKey("partial");
    }

    @Test
    void theCountIsNoLongerARequiredArgument() {
        assertThat(tool.definition().parameters().required()).doesNotContain(VerifyIndexTool.EXPECTED_ARG)
                .contains("stream_ids");
    }

    // verify_index with a plan kept for p1, its stepping refused so no hit is traced.
    private VerifyIndexTool withPlanKept() {
        return withPlanKept(FieldPlan.of("elasticsearch", "ecs-acme-v1", "@timestamp", List.of(
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                PlannedField.of("user.name", "keyword", "EventSource/User/Id"))).withConvention("ecs", List.of()));
    }

    private VerifyIndexTool withPlanKept(final FieldPlan plan) {
        final IndexPlans plans = Mockito.spy(world.plans);
        Mockito.doReturn(Optional.of(plan)).when(plans).kept("p1");
        staleAs = plans;
        final PipelineStepping stepping = Mockito.mock(PipelineStepping.class);
        Mockito.doThrow(new ToolRefusal("stepping is off here")).when(stepping).checkCanStep();
        return new VerifyIndexTool(
                new IndexChecks(indexSearches, stepping, world.processing.feeds.streamReader, world.memory,
                        world.processing.agreements, wait -> {
                }),
                world.indexFields, indexSearches, plans, world.world.documentAccess, world.world.guard(),
                world.processing.feeds.consent, world.processing.feeds.plan, world.world.records(),
                world.world.pipelineShapes, new EventsExpectations(world.processing.feeds.streamReader));
    }

    private static String event(final String user) {
        return event(user, null);
    }

    // An Event of the user given, recording the action given as its EventDetail's, if any.
    private static String event(final String user, final String action) {
        return "<Events xmlns=\"event-logging:3\"><Event><EventTime><TimeCreated>2026-10-11T08:00:00.000Z"
               + "</TimeCreated></EventTime><EventSource><User><Id>" + user + "</Id></User></EventSource>"
               + (action == null
                ? ""
                : "<EventDetail>" + action + "</EventDetail>")
               + "</Event></Events>";
    }

    private static Map<String, Object> callWith(final VerifyIndexTool verifier,
                                                final String arguments,
                                                final ToolCallContext context) {
        final ToolResult result = ShownFirst.execute(verifier, BuildToolCalls.call(ToolName.VERIFY_INDEX.id(),
                arguments), context);
        assertThat(result.isError()).as(result.text()).isFalse();
        return BuildToolCalls.json(result.text());
    }
}
