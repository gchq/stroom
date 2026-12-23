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
import stroom.ai.impl.UserActionLookup;
import stroom.ai.impl.UserActionRecord;
import stroom.ai.impl.UserActions;
import stroom.ai.impl.tools.StroomLinks;
import stroom.ai.impl.tools.ToolUserAction;
import stroom.ai.impl.tools.indexing.IndexingHelpers;
import stroom.docref.DocRef;
import stroom.pipeline.shared.PipelineDoc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/// Steps that are the user's, as buttons: enabling a filter, and a request to Elasticsearch.
class TestUserActionEntries {

    private static final long NOW = 1_000_000L;
    private static final PipelineDoc PIPELINE = PipelineDoc.builder()
            .uuid("0a1b2c3d-0000-4000-8000-000000000001")
            .name("Acme")
            .build();

    @Test
    void anEnableButtonNamesTheFilterAndItsPipeline() {
        final Map<String, Object> action = UserActionEntries.enableFilter(StroomLinks.absolute(
                        "https://stroom.example"), 9, new DocRef("Pipeline", "p-1", "Acme-Events"),
                "processes feed ACME (Raw Events)", List.of("drop-index"));

        final Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("type", "Pipeline");
        doc.put("uuid", "p-1");
        doc.put("name", "Acme-Events");
        assertThat(action.get("id")).isEqualTo("enable-9");
        assertThat(action.get("action")).isEqualTo("enable_processor_filter");
        assertThat(action.get("filter_id")).isEqualTo(9);
        assertThat(action.get("doc")).isEqualTo(doc);
        assertThat(String.valueOf(action.get("link"))).endsWith("action=open-doc&docType=Pipeline&docUuid=p-1");
        assertThat(action.get("summary")).isEqualTo("Enable filter 9 on pipeline 'Acme-Events': processes feed ACME "
                                                    + "(Raw Events)");
        assertThat(action.get("after")).isEqualTo(List.of("drop-index"));
    }

    @ParameterizedTest
    @MethodSource("requests")
    void onlyATemplateCommitOrOneIndexDroppedIsOffered(final String request, final boolean offered) {
        final Map<String, Object> action = UserActionEntries.esRequest("x", request, "why");

        assertThat(action != null).isEqualTo(offered);
        if (offered) {
            assertThat(action.get("by")).isEqualTo("cluster admin");
            assertThat(action.get("request")).isEqualTo(request);
            // Only to copy, every one: Stroom can't tell the cluster admin ran it.
            assertThat(action).containsEntry(UserActions.COPY_ONLY, true);
        }
    }

    // A promotion's drop of the build's sample was a step with a Done the user had to press or dismiss, though
    // Stroom can't tell the cluster admin ran it.
    @Test
    void aDropRequestIsOnlyToCopyLeavingNothingPending() {
        final List<Map<String, Object>> drops = IndexingRuns.dropActions("drop-acme-v1", PIPELINE, "acme-v1");
        final Map<String, Object> result = UserActionEntries.withEntries(new LinkedHashMap<>(), drops);

        assertThat(shown(result)).isNotEmpty().allSatisfy(action -> {
            assertThat(action.request()).startsWith("DELETE ");
            assertThat(action.status()).isEqualTo(UserActionRecord.Status.DONE);
            assertThat(action.outcome()).isEqualTo(UserActions.COPIED_BY_ADMIN);
        });
    }

    @Test
    void leftOutEntriesAreDropped() {
        final Map<String, Object> result = UserActionEntries.withEntries(new LinkedHashMap<>(),
                Arrays.asList(null, null));
        assertThat(result).isEmpty();
        final Map<String, Object> kept = UserActionEntries.withEntries(new LinkedHashMap<>(), Arrays.asList(
                UserActionEntries.esRequest("x", "DELETE _all", "why"),
                UserActionEntries.enableFilter(StroomLinks.CHAT, 1, new DocRef("Pipeline", "p-1", "P"), "")));
        assertThat(TestCreateProcessorFilterTool.actions(kept).getFirst().get("id")).isEqualTo("enable-1");
    }

    // The agent said "There's a `Commit the agreed index template` button below" once the template was agreed, and the
    // chat showed nothing: the entry names no pipeline, and the chat checked it as another server's request, which must
    // name one.
    @Test
    void theAgreedTemplatesCommitRequestIsShownInTheChat() {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("dev_tools", "PUT _index_template/acme-v1\n{\"index_patterns\": [\"acme-v1*\"]}");
        TemplateReviews.withCommitAction(result, PIPELINE.asDocRef(), "acme-v1", Map.of("cluster", "ES",
                "index name", "acme-v1"));

        assertThat(shown(result)).singleElement().satisfies(action -> {
            assertThat(action.request()).startsWith("PUT _index_template/acme-v1");
            assertThat(action.label()).isEqualTo("Elasticsearch request, for the cluster admin to copy");
            assertThat(action.details()).isEqualTo("Commit the agreed index template 'acme-v1' to cluster ES");
        });
    }

    // A client checking them as another server's (as the eval scorer and Stroom AI's chat reading another Stroom's
    // /mcp do) needs the pipeline named, whose index the request is for.
    @Test
    void theCommitRequestNamesItsPipelineForAClientCheckingAnotherServersRequests() {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("dev_tools", "PUT _index_template/acme-v1\n{\"index_patterns\": [\"acme-v1*\"]}");
        TemplateReviews.withCommitAction(result, PIPELINE.asDocRef(), "acme-v1", Map.of("cluster", "ES",
                "index name", "acme-v1"));
        final UserActionLookup lookup = Mockito.mock(UserActionLookup.class);
        Mockito.when(lookup.elasticIndexNames(new DocRef(PipelineDoc.TYPE, PIPELINE.getUuid())))
                .thenReturn(Set.of("acme-v1"));

        assertThat(new UserActions(lookup).check(result.get(UserActionEntries.USER_ACTIONS), NOW))
                .singleElement()
                .satisfies(action -> assertThat(action.request()).startsWith("PUT _index_template/acme-v1"));
    }

    // create_processor_filter's existing_index stop: each delete_first request is shown.
    @Test
    void anExistingIndexsDeleteFirstRequestsAreShown() {
        final Presence held = new Presence(State.PRESENT, List.of(), List.of("ecs-acme"), List.of(), 5L, null);

        final Map<String, Object> stop = ExistingIndexes.stop(PIPELINE, destination("ecs-acme"), held, false,
                "create_processor_filter");

        assertThat(shown(stop)).singleElement().satisfies(action ->
                assertThat(action.request()).isEqualTo("DELETE ecs-acme"));
    }

    // The drop_first round with no agreed template body to say whether the index is a data stream: the request was
    // "DELETE _data_stream/x (a data stream), or DELETE x (an index)", not a request, so nothing was shown, and the
    // hint still spoke of a button.
    @Test
    void dropFirstWithoutAKeptTemplateBodyShowsEachRequest() {
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put(IndexingRuns.ALREADY_INDEXED, "12 documents");

        final Map<String, Object> out = ProcessingApprovals.dropFirst(StroomLinks.CHAT, PIPELINE,
                destination("ecs-acme"), null, details, "create_processor_filter");

        assertThat(String.valueOf(out.get("hint"))).doesNotContain("button");
        assertThat(shown(out)).satisfiesExactly(
                action -> {
                    assertThat(action.request()).isEqualTo("DELETE _data_stream/ecs-acme");
                    assertThat(action.details()).isEqualTo("Drop 'ecs-acme' so it starts fresh, if it is a data "
                                                           + "stream");
                },
                action -> {
                    assertThat(action.request()).isEqualTo("DELETE ecs-acme");
                    assertThat(action.details()).isEqualTo("Drop 'ecs-acme' so it starts fresh, if it is an index");
                });
    }

    // rename_index's removal of the old name's template.
    @Test
    void aTemplateRemovalIsShown() {
        final Map<String, Object> out = UserActionEntries.withEntries(new LinkedHashMap<>(), List.of(
                UserActionEntries.esRequest("remove-old-1", "DELETE _index_template/ecs-acme-v1",
                        "No longer used: the build now writes to 'ecs-acme-v2'")));

        assertThat(shown(out)).singleElement().satisfies(action ->
                assertThat(action.request()).isEqualTo("DELETE _index_template/ecs-acme-v1"));
    }

    // An index name ending in a variable: the template is named as IndexingHelpers.templateTarget names it.
    @Test
    void theCommitForAnIndexEndingInAVariableIsShown() {
        final String name = IndexingHelpers.templateTarget("ecs-acme-v1-{year}").name();
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("dev_tools", "PUT _index_template/" + name + "\n{\"index_patterns\": [\"ecs-acme-v1-*\"]}");
        TemplateReviews.withCommitAction(result, PIPELINE.asDocRef(), name, Map.of("cluster", "ES",
                "index name", "ecs-acme-v1-{year}"));

        assertThat(name).isEqualTo("ecs-acme-v1");
        assertThat(shown(result)).singleElement().satisfies(action ->
                assertThat(action.request()).startsWith("PUT _index_template/ecs-acme-v1\n"));
    }

    static Stream<Arguments> requests() {
        return Stream.of(
                Arguments.of("PUT _index_template/ecs-acme-v1\n{\"index_patterns\": [\"ecs-acme-v1*\"]}", true),
                Arguments.of("DELETE _data_stream/ecs-acme-v1", true),
                Arguments.of("DELETE ecs-acme-v1", true),
                // Never a button: a wildcard, every index, several, or any other request.
                Arguments.of("DELETE ecs-*", false),
                Arguments.of("DELETE _all", false),
                Arguments.of("DELETE ecs-acme-v1,ecs-other-v1", false),
                Arguments.of("POST ecs-acme-v1/_delete_by_query {\"query\": {\"match_all\": {}}}", false),
                Arguments.of("PUT _cluster/settings\n{}", false));
    }

    // What the chat shows of a result's user actions, as it is given them by one of Stroom's own tools.
    private static List<UserActionRecord> shown(final Map<String, Object> result) {
        final UserActionLookup lookup = Mockito.mock(UserActionLookup.class);
        Mockito.when(lookup.elasticIndexNames(ArgumentMatchers.any())).thenReturn(Set.of());
        Mockito.when(lookup.find(ArgumentMatchers.any())).thenAnswer(call -> Optional.of(call.getArgument(0)));
        final List<Map<String, Object>> builtIn = UserActionEntries.withActions(JsonResults.of(result), result)
                .userActions()
                .stream()
                .map(ToolUserAction::toMap)
                .toList();
        return new UserActions(lookup).check(null, builtIn, NOW);
    }

    private static Map<String, Object> destination(final String index) {
        final Map<String, Object> destination = new LinkedHashMap<>();
        destination.put("index name", index);
        destination.put("cluster", "ES_DEV");
        destination.put(IndexTemplateAgreements.CLUSTER_UUID, "c");
        return destination;
    }
}
