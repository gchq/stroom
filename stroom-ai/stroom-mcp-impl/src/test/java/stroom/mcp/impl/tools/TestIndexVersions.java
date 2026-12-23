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

import stroom.ai.api.ElasticIndexPresence;
import stroom.ai.api.ElasticIndexPresence.Presence;
import stroom.ai.api.ElasticIndexPresence.State;
import stroom.ai.api.ElasticIndexPresence.Template;
import stroom.ai.api.ElasticIndexPresence.Templates;
import stroom.docref.DocRef;
import stroom.search.elastic.shared.ElasticIndexDoc;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/// The next free version of a new index's name.
class TestIndexVersions {

    private static final DocRef CLUSTER = new DocRef("ElasticCluster", "dev", "ES_DEV");

    @Test
    void aNameIsVersionedByItsTrailingVersionOnly() {
        assertThat(IndexVersions.base("stroom-ecs-azure-messaging-v1")).isEqualTo("stroom-ecs-azure-messaging-");
        // A name with no version is left as it is: an index named without one isn't given one.
        assertThat(IndexVersions.base("acme")).isNull();
        assertThat(IndexVersions.base("stroom-{feed}-events-v3")).isEqualTo("stroom-{feed}-events-");
        // A version not at the end, or variables with none, is left as it is.
        assertThat(IndexVersions.base("stroom-ecs-twitter-v1.1")).isNull();
        assertThat(IndexVersions.base("{feed}-events")).isNull();
        assertThat(IndexVersions.base(" ")).isNull();
    }

    @Test
    void theVersionANameInUseHoldsIsRead() {
        assertThat(IndexVersions.version("acme-events-", "acme-events-v2")).contains(2);
        assertThat(IndexVersions.version("acme-events-", "acme-events-v2*")).contains(2);
        assertThat(IndexVersions.version("acme-events-", "ACME-events-v10-000001")).contains(10);
        assertThat(IndexVersions.version("acme-events-", "acme-events-archive-v3")).isEmpty();
        assertThat(IndexVersions.version("acme-events-", "acme-events-v20261117093000")).isEmpty();
        assertThat(IndexVersions.version("stroom-{feed}-events-", "stroom-azure-events-v5")).contains(5);
    }

    @Test
    void theNextVersionFollowsTheHighestInUseAnywhere() {
        // The Elastic Index doc of v1, an index of v2 on the cluster, and a template already made for v3.
        final ProductionIndexes production = Mockito.mock(ProductionIndexes.class);
        Mockito.when(production.claimsOutside("b")).thenReturn(List.of(new ProductionIndexes.Claim(
                new DocRef(ElasticIndexDoc.TYPE, "x", "Azure V1"), "stroom-ecs-azure-messaging-v1")));
        final IndexVersions versions = new IndexVersions(production, () -> presence(
                Map.of("stroom-ecs-azure-messaging-v*", new Presence(State.PRESENT, List.of(),
                        List.of("stroom-ecs-azure-messaging-v2"), List.of(), 10L, null)),
                Templates.of(List.of(new Template("azure-v3", List.of("stroom-ecs-azure-messaging-v3*")),
                        new Template("ecs", List.of("stroom-ecs-*"))))));

        final Optional<IndexVersions.Proposal> next = versions.next("b", CLUSTER, "ES_DEV",
                "stroom-ecs-azure-messaging-v1");

        assertThat(next).get().extracting(IndexVersions.Proposal::name).isEqualTo("stroom-ecs-azure-messaging-v4");
        assertThat(next.get().why()).isEqualTo("v4, the next free version: v3 is in use (index template "
                                               + "'azure-v3')");
    }

    @Test
    void v1IsProposedWhereNoneIsInUseAndAnUncheckedClusterIsSaid() {
        final ProductionIndexes production = Mockito.mock(ProductionIndexes.class);
        Mockito.when(production.claimsOutside("b")).thenReturn(List.of());
        final IndexVersions versions = new IndexVersions(production, () -> presence(Map.of(),
                Templates.unknown("HTTP 401")));

        final IndexVersions.Proposal next = versions.next("b", CLUSTER, "ES_DEV", "acme-events-v3").orElseThrow();

        assertThat(next.name()).isEqualTo("acme-events-v1");
        assertThat(next.why()).isEqualTo("v1: nothing on cluster ES_DEV or in Stroom has a version of "
                                         + "'acme-events-v*'. Cluster ES_DEV couldn't be checked for its index "
                                         + "templates (HTTP 401)");
    }

    private static ElasticIndexPresence presence(final Map<String, Presence> byName, final Templates templates) {
        return new ElasticIndexPresence() {
            @Override
            public Presence check(final DocRef cluster, final String indexName) {
                return byName.getOrDefault(indexName, Presence.absent());
            }

            @Override
            public Templates templates(final DocRef cluster) {
                return templates;
            }
        };
    }

    @Test
    void aNameBelowTheNextFreeVersionIsTaken() {
        assertThat(IndexVersions.taken("acme-v1", "acme-v2")).isTrue();
        assertThat(IndexVersions.taken("acme-v2", "acme-v2")).isFalse();
        // The user's own later version, or a name without one, isn't.
        assertThat(IndexVersions.taken("acme-v5", "acme-v2")).isFalse();
        assertThat(IndexVersions.taken("acme", "acme-v2")).isFalse();
    }
}
