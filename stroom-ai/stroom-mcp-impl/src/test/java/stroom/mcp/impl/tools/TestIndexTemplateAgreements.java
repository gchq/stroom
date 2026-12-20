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

import stroom.pipeline.shared.PipelineDoc;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/// The digests of the code an index template was agreed for, kept with it: every version agreed, up to a cap.
class TestIndexTemplateAgreements {

    private static final String DEV_TOOLS = "PUT _index_template/ecs-acme-v2\n{\"index_patterns\": [\"ecs-acme-v2*\"], "
                                            + "\"priority\": 300}";

    @Test
    void testASingleDigestKeptBeforeIsReadAsTheOnlyOne() {
        final Map<String, Object> kept = agreement(DEV_TOOLS);
        kept.put(IndexTemplateAgreements.XSLT, "a");

        assertThat(IndexTemplateAgreements.agreedDigests(kept)).containsExactly("a");
        assertThat(IndexTemplateAgreements.agreedDigests(Map.of())).isEmpty();
    }

    @Test
    void testTheSameTemplateAgreedAgainKeepsTheEarlierCodeOnceEach() {
        final Map<String, Object> kept = agreement(DEV_TOOLS);
        IndexTemplateAgreements.putDigests(Map.of(), kept, "a");
        // The same template, laid out differently: still the same.
        final Map<String, Object> again = agreement("PUT _index_template/ecs-acme-v2 {\"priority\": 300, "
                                                    + "\"index_patterns\": [\"ecs-acme-v2*\"]}");
        IndexTemplateAgreements.putDigests(kept, again, "b");
        final Map<String, Object> back = agreement(DEV_TOOLS);
        IndexTemplateAgreements.putDigests(again, back, "a");

        assertThat(again).containsEntry(IndexTemplateAgreements.XSLT, "b");
        assertThat(IndexTemplateAgreements.agreedDigests(again)).containsExactly("a", "b");
        // Agreed for a again: last, not twice.
        assertThat(IndexTemplateAgreements.agreedDigests(back)).containsExactly("b", "a");
    }

    @Test
    void testOnlyTheLastAgreedDigestsAreKept() {
        Map<String, Object> kept = Map.of();
        for (final int version : IntStream.rangeClosed(1, 14).toArray()) {
            final Map<String, Object> agreed = agreement(DEV_TOOLS);
            IndexTemplateAgreements.putDigests(kept, agreed, "v" + version);
            kept = agreed;
        }

        assertThat(IndexTemplateAgreements.agreedDigests(kept))
                .hasSize(IndexTemplateAgreements.KEPT_DIGESTS)
                .containsExactlyElementsOf(IntStream.rangeClosed(5, 14).mapToObj(version -> "v" + version).toList());
    }

    @Test
    void testAnotherTemplateIsNotAgreedForTheEarlierCode() {
        final Map<String, Object> kept = agreement(DEV_TOOLS);
        IndexTemplateAgreements.putDigests(Map.of(), kept, "a");
        final Map<String, Object> otherBody = agreement("PUT _index_template/ecs-acme-v2\n{\"index_patterns\": "
                                                        + "[\"ecs-acme-v2*\"], \"priority\": 500}");
        IndexTemplateAgreements.putDigests(kept, otherBody, "b");
        final Map<String, Object> otherIndex = agreement(DEV_TOOLS);
        otherIndex.put("index", "ecs-acme-v3");
        IndexTemplateAgreements.putDigests(kept, otherIndex, "b");
        final Map<String, Object> usersOwn = agreement("");
        usersOwn.put("by_user", true);
        IndexTemplateAgreements.putDigests(kept, usersOwn, "b");

        assertThat(IndexTemplateAgreements.agreedDigests(otherBody)).containsExactly("b");
        assertThat(otherBody).doesNotContainKey(IndexTemplateAgreements.EARLIER_XSLTS);
        assertThat(IndexTemplateAgreements.agreedDigests(otherIndex)).containsExactly("b");
        assertThat(IndexTemplateAgreements.agreedDigests(usersOwn)).containsExactly("b");
    }

    // An agreement as TemplateReviews keeps it, without its digests.
    private static Map<String, Object> agreement(final String devTools) {
        final Map<String, Object> agreed = new LinkedHashMap<>();
        agreed.put("name", "ecs-acme-v2");
        agreed.put("index", "ecs-acme-v2");
        agreed.put("cluster", "ES_DEV");
        agreed.put("component_templates", List.of());
        agreed.put("agreed", "2026-12-15T09:00:00Z");
        agreed.put("dev_tools", devTools);
        return agreed;
    }

    @Test
    void testGoingOnWithTheUsersOwnTemplateNamesTheToolsThatTakeIt() {
        // Seen in the tool-argument audit of 2026-12-20: "call again with template_committed_by_user=true" reached
        // evaluate_pipeline's result, a tool that doesn't take it. Only the processing tools take it, so they are
        // named.
        final ProcessingWorld w = new ProcessingWorld();
        final PipelineDoc doc = w.pipeline(ProcessingWorld.P1, true, "Indexes Acme.");
        final Map<String, Object> destination = new LinkedHashMap<>();
        destination.put("index name", "ecs-acme-v1");
        destination.put("cluster", "ES_PROD");

        assertThat(w.agreements.agreementProblem(doc, destination)).hasValueSatisfying(problem -> assertThat(problem)
                .contains(CreateProcessorFilterTool.NAME + " or " + ReprocessStreamsTool.NAME + " with "
                          + CreateProcessorFilterTool.TEMPLATE_COMMITTED_BY_USER_ARG + "=true")
                .doesNotContain("call again with"));
    }
}
