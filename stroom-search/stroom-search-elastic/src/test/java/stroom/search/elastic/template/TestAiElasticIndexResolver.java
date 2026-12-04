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

package stroom.search.elastic.template;

import stroom.ai.api.ElasticIndexResolver.Resolved;
import stroom.docref.DocRef;
import stroom.docstore.api.DocumentResourceHelper;
import stroom.search.elastic.ElasticClientCache;
import stroom.search.elastic.ElasticClusterStore;
import stroom.search.elastic.ElasticIndexStore;
import stroom.search.elastic.shared.ElasticClusterDoc;
import stroom.search.elastic.shared.ElasticConnectionConfig;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.security.api.SecurityContext;
import stroom.util.shared.PermissionException;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.transport.rest5_client.Rest5ClientTransport;
import co.elastic.clients.transport.rest5_client.low_level.Rest5Client;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.net.ConnectException;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/// Resolving an Elastic Index doc's index name to its concrete indices for Stroom AI: with the doc's cluster
/// connection, READ checked on the index doc, and every failure a failed resolution rather than an exception.
@ExtendWith(MockitoExtension.class)
class TestAiElasticIndexResolver {

    private static final DocRef CLUSTER_REF = ElasticClusterDoc.buildDocRef()
            .uuid("cluster-uuid")
            .name("ES_DEV")
            .build();
    private static final DocRef INDEX_REF = ElasticIndexDoc.buildDocRef()
            .uuid("index-uuid")
            .name("Mail")
            .build();
    private static final ElasticConnectionConfig CONNECTION = new ElasticConnectionConfig();

    @Mock
    private ElasticIndexStore elasticIndexStore;
    @Mock
    private ElasticClusterStore elasticClusterStore;
    @Mock
    private DocumentResourceHelper documentResourceHelper;
    @Mock
    private SecurityContext securityContext;
    @Mock
    private ElasticClientCache elasticClientCache;
    @Mock
    private ElasticIndexTemplateService elasticIndexTemplateService;

    private AiElasticIndexResolver resolver;

    @BeforeEach
    void setUp() {
        resolver = new AiElasticIndexResolver(new ElasticIndexTemplateReader(
                () -> elasticIndexStore,
                () -> elasticClusterStore,
                () -> documentResourceHelper,
                () -> securityContext,
                () -> elasticClientCache,
                () -> elasticIndexTemplateService));
    }

    @Test
    void testResolvesTheDocsIndexNameOnItsCluster() throws IOException {
        givenIndexDoc(" x-* ");
        givenClusterDoc();
        givenClient();
        final Resolved found = Resolved.of("cluster-uuid", List.of("x-mail", "x-exchange"));
        when(elasticIndexTemplateService.concreteIndices(eq("cluster-uuid"), eq("x-*"), any())).thenReturn(found);

        final Resolved resolved = resolver.resolve(INDEX_REF);

        assertThat(resolved).isEqualTo(found);
        assertThat(resolved.indices()).containsExactly("x-exchange", "x-mail");
    }

    @Test
    void testFailedWhenTheIndexDocCantBeRead() {
        when(documentResourceHelper.read(elasticIndexStore, INDEX_REF))
                .thenThrow(new PermissionException(null, "You do not have permission"));

        final Resolved resolved = resolver.resolve(INDEX_REF);

        assertThat(resolved.resolved()).isFalse();
        assertThat(resolved.failure()).isEqualTo("The Elastic Index doc 'Mail' can't be read by this user");
        verifyNoInteractions(elasticClientCache);
    }

    @Test
    void testFailedWhenTheClusterCantBeReached() throws IOException {
        givenIndexDoc("x-mail");
        givenClusterDoc();
        givenClient();
        when(elasticIndexTemplateService.concreteIndices(eq("cluster-uuid"), eq("x-mail"), any()))
                .thenThrow(new ConnectException("Connection refused"));

        final Resolved resolved = resolver.resolve(INDEX_REF);

        assertThat(resolved.resolved()).isFalse();
        assertThat(resolved.failure()).isEqualTo("Connection refused");
        assertThat(resolved.indices()).isEmpty();
    }

    @Test
    void testFailedWhenTheDocHasNoIndexName() {
        givenIndexDoc(" ");

        assertThat(resolver.resolve(INDEX_REF).resolved()).isFalse();
        verifyNoInteractions(elasticClientCache);
    }

    @Test
    void testFailedForMissingOrOtherDocs() {
        assertThat(resolver.resolve(null).resolved()).isFalse();
        assertThat(resolver.resolve(new DocRef("Pipeline", "p")).failure())
                .isEqualTo("Not an Elastic Index doc: Pipeline");
        verifyNoInteractions(documentResourceHelper);
    }

    private void givenIndexDoc(final String indexName) {
        when(documentResourceHelper.read(elasticIndexStore, INDEX_REF)).thenReturn(ElasticIndexDoc.builder()
                .uuid(INDEX_REF.getUuid())
                .name(INDEX_REF.getName())
                .indexName(indexName)
                .clusterRef(CLUSTER_REF)
                .build());
    }

    private void givenClusterDoc() {
        when(securityContext.asProcessingUserResult(any())).thenAnswer(invocation ->
                invocation.<Supplier<?>>getArgument(0).get());
        when(elasticClusterStore.readDocument(CLUSTER_REF)).thenReturn(ElasticClusterDoc.builder()
                .uuid(CLUSTER_REF.getUuid())
                .name(CLUSTER_REF.getName())
                .connection(CONNECTION)
                .build());
    }

    private void givenClient() {
        final Rest5ClientTransport transport = mock(Rest5ClientTransport.class);
        when(transport.restClient()).thenReturn(mock(Rest5Client.class));
        final ElasticsearchClient client = mock(ElasticsearchClient.class);
        when(client._transport()).thenReturn(transport);
        when(elasticClientCache.contextResult(eq(CONNECTION), any())).thenAnswer(invocation ->
                invocation.<Function<ElasticsearchClient, ?>>getArgument(1).apply(client));
    }
}
