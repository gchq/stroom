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

package stroom.mcp.impl.e2e;

import stroom.ai.impl.UserActionLookup;
import stroom.docref.DocRef;
import stroom.mcp.impl.McpTestClient;
import stroom.pipeline.shared.PipelineDoc;

import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/// Seen in Haiku's run 3 of eval 142 (2026-12-02): the build's index renamed twice (to `-v2`, back, then to `-v3`),
/// and every request made for an earlier name (the template commits, the drops before indexing) scored as not shown,
/// checked against the index the pipeline wrote to at the end rather than when the request was made.
class TestEvalElasticRequests {

    private static final DocRef PIPELINE = new DocRef(PipelineDoc.TYPE, "9ea903f1-a800-439d-8d2b-2800346bc86c",
            "Indexing");

    @Test
    void aTemplateCommitIsCheckedAgainstTheIndexWhenItWasMade() {
        final List<McpTestClient.Called> calls = List.of(
                commit("acme"),
                rename("acme", "acme-v2"),
                commit("acme-v2"));

        assertThat(EvalElasticRequests.notShown(calls, writingTo("acme-v2", "acme"), 0L)).isEmpty();
    }

    @Test
    void aDropBeforeIndexingIsCheckedAgainstTheIndexWhenItWasMade() {
        final List<McpTestClient.Called> calls = List.of(
                drop("acme"),
                rename("acme", "acme-v2"),
                drop("acme-v2"));

        assertThat(EvalElasticRequests.notShown(calls, writingTo("acme-v2", "acme"), 0L)).isEmpty();
    }

    // As in the run: renamed, renamed back, then renamed again, each name's requests made while it was the
    // pipeline's.
    @Test
    void renamesBackAndOnAreUndoneInTurn() {
        final List<McpTestClient.Called> calls = List.of(
                commit("acme"),
                drop("acme"),
                rename("acme", "acme-v2"),
                commit("acme-v2"),
                drop("acme-v2"),
                rename("acme-v2", "acme"),
                commit("acme"),
                rename("acme", "acme-v3"),
                commit("acme-v3"),
                drop("acme-v3"));

        assertThat(EvalElasticRequests.notShown(calls, writingTo("acme-v3", "acme", "acme-v2"), 0L)).isEmpty();
    }

    // Decided by the user (2026-12-03): rename_index's removals are shown to every client, as the pipeline keeps the
    // names it wrote to before; without them kept (a build renamed before), they are not.
    @Test
    void aRenamesRemovalsAreShownWhileThePipelineKeepsTheOldName() {
        final List<McpTestClient.Called> calls = List.of(rename("acme", "acme-v2"));

        assertThat(EvalElasticRequests.notShown(calls, writingTo("acme-v2", "acme"), 0L)).isEmpty();
        assertThat(EvalElasticRequests.notShown(calls, writingTo("acme-v2"), 0L))
                .containsExactly("rename_index: DELETE _index_template/acme",
                        "rename_index: DELETE _data_stream/acme");
    }

    // Still strict: a request for an index the pipeline never wrote to, or one with no pipeline named, isn't shown;
    // a refused rename or one whose result doesn't say both names changes nothing.
    @Test
    void requestsForAnotherIndexAreStillNotShown() {
        final List<McpTestClient.Called> calls = List.of(
                commit("other"),
                drop("acme-old"),
                called("propose_index_template", Map.of("user_actions", List.of(Map.of("id", "commit-template",
                        "action", "elasticsearch_request", "request", "PUT _index_template/acme\n{}")))),
                new McpTestClient.Called("rename_index", Map.of(), CallToolResult.builder()
                        .structuredContent(Map.of("was", "acme-old", "index name", "acme"))
                        .isError(true)
                        .build(), 0L),
                called("rename_index", Map.of("index name", "acme")));

        assertThat(EvalElasticRequests.notShown(calls, writingTo("acme"), 0L))
                .containsExactly("propose_index_template: PUT _index_template/other",
                        "create_processor_filter: DELETE _data_stream/acme-old",
                        "propose_index_template: PUT _index_template/acme");
    }

    // Decided by the user (2026-12-03): a template of the same name already on the cluster counts as committed,
    // whatever its body (the user may have tweaked its settings by hand), so no commit is offered and its PUT, still
    // in dev_tools to read, is not one the user should have been shown (seen in Haiku's rerun of eval 142). A
    // template not yet on the cluster is still judged.
    @Test
    void aTemplateAlreadyCommittedIsNotJudged() {
        final List<McpTestClient.Called> calls = List.of(
                called("propose_index_template", Map.of("dev_tools", "PUT _index_template/acme\n{}",
                        "on_cluster", "'acme' is committed to cluster es1 and applies to 'acme' (read through "
                                      + "Elastic Index 'Acme')")),
                called("propose_index_template", Map.of("dev_tools", "PUT _index_template/other\n{}",
                        "on_cluster", "'other' is not on cluster es1 yet: 'acme' applies to 'other'")));

        assertThat(EvalElasticRequests.notShown(calls, writingTo("acme"), 0L))
                .containsExactly("propose_index_template: PUT _index_template/other");
    }

    @Test
    void aReviewRoundAndAResultWithNoRequestsAreNotJudged() {
        final List<McpTestClient.Called> calls = List.of(
                called("propose_index_template", Map.of("status", "needs_review", "dev_tools",
                        "PUT _index_template/other\n{}")),
                called("build_status", Map.of("done", false)));

        assertThat(EvalElasticRequests.notShown(calls, writingTo("acme"), 0L)).isEmpty();
    }

    // Stroom's state: the pipeline writes to the index named, and keeps the names it wrote to before.
    private static UserActionLookup writingTo(final String index, final String... former) {
        final UserActionLookup lookup = Mockito.mock(UserActionLookup.class);
        Mockito.when(lookup.elasticIndexNames(new DocRef(PipelineDoc.TYPE, PIPELINE.getUuid())))
                .thenReturn(Set.of(index));
        Mockito.when(lookup.formerElasticIndexNames(new DocRef(PipelineDoc.TYPE, PIPELINE.getUuid())))
                .thenReturn(Set.of(former));
        return lookup;
    }

    // propose_index_template's result once agreed: the commit, naming the pipeline.
    private static McpTestClient.Called commit(final String index) {
        return called("propose_index_template", Map.of("dev_tools", "PUT _index_template/" + index + "\n{}",
                "user_actions", List.of(action("commit-template", "PUT _index_template/" + index + "\n{}"))));
    }

    // create_processor_filter's drop_first result: the drop of the index it wrote to, naming the pipeline.
    private static McpTestClient.Called drop(final String index) {
        return called("create_processor_filter", Map.of("status", "drop_first", "user_actions",
                List.of(action("drop-index", "DELETE _data_stream/" + index))));
    }

    // rename_index's result: the old name's template and data stream to remove, naming the pipeline.
    private static McpTestClient.Called rename(final String was, final String now) {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("index name", now);
        result.put("was", was);
        result.put("user_actions", List.of(action("remove-old-1", "DELETE _index_template/" + was),
                action("remove-old-2", "DELETE _data_stream/" + was)));
        return called("rename_index", result);
    }

    private static Map<String, Object> action(final String id, final String request) {
        return Map.of("id", id, "action", "elasticsearch_request", "request", request, "doc",
                Map.of("type", PipelineDoc.TYPE, "uuid", PIPELINE.getUuid(), "name", PIPELINE.getName()));
    }

    private static McpTestClient.Called called(final String tool, final Map<String, Object> result) {
        return new McpTestClient.Called(tool, Map.of(), CallToolResult.builder()
                .structuredContent(result)
                .isError(false)
                .build(), 0L);
    }
}
