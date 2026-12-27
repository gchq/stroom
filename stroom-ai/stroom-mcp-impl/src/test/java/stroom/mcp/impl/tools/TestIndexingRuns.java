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
import stroom.docref.DocRef;
import stroom.pipeline.shared.PipelineDoc;
import stroom.processor.shared.ProcessorFilter;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/// What indexing a build's sample needs of its index: when it is dropped first, and the batch size while the
/// pipeline is developed.
class TestIndexingRuns {

    private ProcessingWorld w;

    @BeforeEach
    void setUp() {
        w = new ProcessingWorld();
    }

    @ParameterizedTest
    @MethodSource("refusals")
    void anIndexElasticsearchRefusedEveryWriteToIsNotDropped(final String marker, final boolean dropped) {
        // On a 403 the index must not be dropped first all the same, as the account, unable to create it, is
        // refused again.
        final ProcessorFilter filter = w.idFilter("ix", 3, 6);
        w.output(6, 60, "Error", "ix", 3);
        w.errorTexts.put(60L, "[1:1 elasticIndexingFilter] ERROR: " + marker + "\n");
        final PipelineDoc pipeline = PipelineDoc.builder().uuid("ix").name("IX").build();
        final Map<String, Object> destination = new LinkedHashMap<>();
        destination.put("index name", "ecs-acme-v1");
        destination.put("cluster", "ES");

        final Map<String, String> details = w.indexingRuns.freshIndex(pipeline, destination, null, List.of(filter))
                .details();

        assertThat(details.containsKey("already indexed")).isEqualTo(dropped);
        if (dropped) {
            assertThat(details.get("already indexed")).contains("auto_configure or create_index");
        } else {
            assertThat(details.get("earlier runs")).contains("nothing is dropped").contains("Approve only once");
        }
    }

    @ParameterizedTest
    @MethodSource("clusterStates")
    void anElasticsearchIndexIsDroppedFirstOnlyWhenTheClusterMayHoldDocuments(final String indexName,
                                                                              final Presence presence,
                                                                              final boolean dropped,
                                                                              final String said) {
        // An index name nothing was written to yet (after rename_index, say) has nothing to drop: asked for a drop,
        // the user could never say it was done.
        final ProcessorFilter filter = w.idFilter("ix", 3, 6);
        final PipelineDoc pipeline = PipelineDoc.builder().uuid("ix").name("IX").build();
        final Map<String, Object> destination = new LinkedHashMap<>();
        destination.put("index name", indexName);
        destination.put("cluster", "ES_DEV");
        destination.put(IndexTemplateAgreements.CLUSTER_UUID, "c");
        w.presences.put(ExistingIndexes.lookedUp(indexName), presence);

        final IndexingRuns.FreshIndex fresh = w.indexingRuns.freshIndex(pipeline, destination, null, List.of(filter));

        assertThat(w.lookedUp).containsExactly("c:" + ExistingIndexes.lookedUp(indexName));
        assertThat(fresh.empty()).isFalse();
        if (dropped) {
            assertThat(fresh.details()).doesNotContainKey(ExistingIndexes.EXISTING_INDEX);
            assertThat(fresh.details().get(IndexingRuns.ALREADY_INDEXED)).contains(said)
                    .contains("the cluster admin drops it first");
        } else {
            assertThat(fresh.details()).doesNotContainKey(IndexingRuns.ALREADY_INDEXED);
            assertThat(fresh.details().get(ExistingIndexes.EXISTING_INDEX)).contains(said)
                    .contains("nothing to drop");
        }
    }

    @Test
    void anIndexIsDroppedAsItsAgreedTemplateMakesIt() {
        assertThat(IndexingRuns.dropRequest(doc(ProcessingWorld.agreed("PUT _index_template/x\n{\"data_stream\": {}}")),
                "x")).isEqualTo("DELETE _data_stream/x");
        assertThat(IndexingRuns.dropRequest(doc(ProcessingWorld.agreed("PUT _index_template/x\n{}")), "x"))
                .isEqualTo("DELETE x");
        assertThat(IndexingRuns.dropRequest(PipelineDoc.builder().uuid("p").build(), "x"))
                .isEqualTo("DELETE _data_stream/x (a data stream), or DELETE x (an index)");
    }

    static Stream<Arguments> refusals() {
        return Stream.of(
                Arguments.of("Elasticsearch rejected document 1 of 1 in a bulk request (security_exception): action "
                             + "[indices:admin/auto_create] is unauthorized for user [stroom]", false),
                Arguments.of("Elasticsearch rejected document 1 of 1 in a bulk request (index_not_found_exception): "
                             + "no such index", false),
                Arguments.of("Elasticsearch rejected document 2 of 3 in a bulk request (document_parsing_exception): "
                             + "failed to parse", true));
    }

    static Stream<Arguments> clusterStates() {
        return Stream.of(
                Arguments.of("ecs-acme-v3", Presence.absent(), false, "'ecs-acme-v3' isn't on cluster ES_DEV yet"),
                Arguments.of("ecs-acme-v3", present(0L), false, "holding no documents"),
                Arguments.of("ecs-acme-v3", present(5L), true, "'ecs-acme-v3' holds 5 document(s)"),
                Arguments.of("ecs-acme-v3", present(null), true, "'ecs-acme-v3' holds what this pipeline indexed"),
                Arguments.of("ecs-acme-v3", Presence.unknown("connection refused"), true,
                        "'ecs-acme-v3' holds what this pipeline indexed"),
                // A name with a variable stands for every index it could make: any of them holding documents asks.
                Arguments.of("ecs-acme-{year}", present(3L), true, "'ecs-acme-{year}' holds 3 document(s)"),
                Arguments.of("ecs-acme-{year}", Presence.absent(), false, "'ecs-acme-{year}' isn't on cluster"));
    }

    private static Presence present(final Long documents) {
        return new Presence(State.PRESENT, List.of("ecs-acme-v3"), List.of(), List.of(), documents,
                documents == null
                        ? "count refused"
                        : null);
    }

    private static PipelineDoc doc(final Map<String, Object> agreed) {
        return PipelineDoc.builder().uuid("p").description(ProcessingWorld.withAgreed(agreed)).build();
    }
}
