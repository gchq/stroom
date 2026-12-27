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

import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.pipeline.shared.PipelineDoc;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// What the processing tools ask the user: going on with an index template of their own.
class TestProcessingApprovals {

    @Test
    void theDropRequestOffersAnotherIndexNameAsTheOtherWay() {
        // A user who can't have the index dropped needs another way on, or the build stops there.
        final ProcessingWorld w = new ProcessingWorld();
        final PipelineDoc doc = w.pipeline(ProcessingWorld.P1, true, "Indexes Acme.");
        final Map<String, Object> destination = new LinkedHashMap<>();
        destination.put("index name", "ecs-acme-v1");
        destination.put("cluster", "ES_DEV");
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put(IndexingRuns.ALREADY_INDEXED, "'ecs-acme-v1' holds what this pipeline indexed before");

        final Map<String, Object> dropFirst = ProcessingApprovals.dropFirst(ProcessingWorld.context().links(), doc,
                destination, null, details, ToolName.REPROCESS_STREAMS.id());

        assertThat(dropFirst).containsEntry("status", "drop_first");
        assertThat(String.valueOf(dropFirst.get("hint")))
                .contains("index_dropped=true")
                .contains("If they can't have it dropped, the other way is another index name: rename_index, then "
                          + "propose_index_template for the new name, then reprocess_streams again");
    }

    @Test
    void theUserCanGoOnWithAnIndexTemplateOfTheirOwn() {
        // A user who has committed their template must not have the agreement still stop indexing, however they say
        // so. They confirm it in a form (the agent's word for it isn't theirs), and it is kept with the
        // pipeline.
        final ProcessingWorld w = new ProcessingWorld();
        final PipelineDoc doc = w.pipeline(ProcessingWorld.P1, true, "Indexes Acme.");
        w.elastic("p1");
        final Map<String, Object> destination = new LinkedHashMap<>();
        destination.put("index name", "ecs-acme-v1");
        destination.put("cluster", "ES_PROD");
        final ToolCall call = BuildToolCalls.call(ToolName.CREATE_PROCESSOR_FILTER.id(), "{}");
        final ToolCallContext context = ProcessingWorld.context();

        assertThatThrownBy(() -> w.approvals.committed(call, context, doc, destination,
                ToolName.CREATE_PROCESSOR_FILTER.id(), false))
                .hasMessageContaining("template_committed_by_user=true");
        // Without a form, the user can't be asked: nothing is kept, and no id is given to pass back.
        assertThatThrownBy(() -> w.approvals.committed(call, context, doc, destination,
                ToolName.CREATE_PROCESSOR_FILTER.id(), true))
                .isInstanceOf(ToolRefusal.class)
                .hasMessageStartingWith("Not done: Index into Elasticsearch index 'ecs-acme-v1' with your own index "
                                        + "template")
                .hasMessageNotContaining("confirmation_id");
        assertThat(w.pipelineDoc("p1").getDescription()).isEqualTo("Indexes Acme.");

        final ToolCallContext agreeing = BuildToolCalls.answering(Map.of("value", true));
        final ProcessingApprovals.Committed said = ShownFirst.again(() -> w.approvals.committed(call, agreeing, doc,
                destination, ToolName.CREATE_PROCESSOR_FILTER.id(), true));

        final Map<String, Object> kept = KeptMapping.readAgreedTemplate(w.pipelineDoc("p1").getDescription())
                .orElseThrow();
        assertThat(kept.get("by_user")).isEqualTo(true);
        assertThat(kept.get("index")).isEqualTo("ecs-acme-v1");
        assertThat(kept.get("xslt")).isEqualTo(XsltCode.digest());
        assertThat(said.text()).contains("the user's own index template");
        assertThat(w.pipelineDoc("p1").getDescription()).startsWith("Indexes Acme.");
        // Kept: the approval that follows, and later calls, aren't stopped again.
        assertThat(w.approvals.committed(call, context, said.pipeline(), destination, ToolName.REPROCESS_STREAMS.id(),
                false).text()).contains("the user's own");
    }

    @Test
    void anIndexTemplateOfTheUsersOwnCommittedInTheAgreedOnesPlaceIsSaidAndTheAgreedOneNotOfferedToCommit() {
        final ProcessingWorld w = new ProcessingWorld();
        final Map<String, Object> agreed = new LinkedHashMap<>();
        agreed.put("name", "ecs-acme-v1");
        agreed.put("index", "ecs-acme-v1");
        agreed.put("cluster", "ES_PROD");
        agreed.put("component_templates", List.of());
        agreed.put("agreed", "2026-12-26T00:00:00Z");
        agreed.put("dev_tools", "PUT _index_template/ecs-acme-v1\n{\"index_patterns\": [\"ecs-acme-v1*\"]}");
        IndexTemplateAgreements.putDigests(Map.of(), agreed, XsltCode.digest());
        final Map<String, Object> destination = new LinkedHashMap<>();
        destination.put("index name", "ecs-acme-v1");
        destination.put("cluster", "ES_PROD");
        final ToolCall call = BuildToolCalls.call(ToolName.CREATE_PROCESSOR_FILTER.id(), "{}");
        final PipelineDoc onlyAgreed = w.pipeline(ProcessingWorld.P1, true, KeptMapping.withAgreedTemplate(
                "Indexes Acme.", agreed));
        w.elastic("p1");
        // The agreed template: its request is offered for the cluster admin to commit.
        assertThat(ProcessingApprovals.beforeActions(null, onlyAgreed, destination, null, Map.of())).hasSize(1);

        agreed.put(TemplateReviews.COMMITTED_AS, "acme-hot");
        final PipelineDoc doc = w.pipeline(ProcessingWorld.P1, true, KeptMapping.withAgreedTemplate("Indexes Acme.",
                agreed));

        assertThat(w.approvals.committed(call, ProcessingWorld.context(), doc, destination,
                ToolName.CREATE_PROCESSOR_FILTER.id(), false).text())
                .isEqualTo("the user's own index template 'acme-hot' for Elasticsearch index 'ecs-acme-v1' is "
                           + "committed to cluster ES_PROD in place of the agreed 'ecs-acme-v1', checked to map the "
                           + "plan's fields as agreed");
        // Committed, it would clash with theirs.
        assertThat(ProcessingApprovals.beforeActions(null, doc, destination, null, Map.of())).isEmpty();
    }
}
