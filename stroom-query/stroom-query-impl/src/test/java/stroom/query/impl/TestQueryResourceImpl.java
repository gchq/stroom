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

package stroom.query.impl;

import stroom.node.api.NodeService;
import stroom.query.shared.DownloadQueryResultsRequest;
import stroom.query.shared.QueryColumnValuesRequest;
import stroom.query.shared.QuerySearchRequest;

import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.AdditionalAnswers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.function.Function;

/// Calls that wait for a search, or build a download, on another node must use the long read
/// timeout, or they fail after the normal one while the other node carries on.
class TestQueryResourceImpl {

    private static final String REMOTE_NODE = "node2";

    private final NodeService nodeService = Mockito.mock(NodeService.class);
    private final QueryService queryService = Mockito.mock(QueryService.class);
    private QueryResourceImpl queryResource;

    @BeforeEach
    void setUp() {
        Mockito.when(nodeService.withLongReadTimeout(Mockito.any()))
                .thenAnswer(AdditionalAnswers.returnsFirstArg());
        Mockito.when(queryService.getBestNode(Mockito.any(), Mockito.any()))
                .thenReturn(REMOTE_NODE);
        queryResource = new QueryResourceImpl(
                () -> nodeService,
                () -> queryService,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    @Test
    void testDownloadSearchResults_usesLongReadTimeout() {
        queryResource.downloadSearchResults(REMOTE_NODE, Mockito.mock(DownloadQueryResultsRequest.class));

        assertRemoteCallUsesLongReadTimeout();
    }

    @Test
    void testSearch_usesLongReadTimeout() {
        queryResource.search(REMOTE_NODE, Mockito.mock(QuerySearchRequest.class));

        assertRemoteCallUsesLongReadTimeout();
    }

    @Test
    void testGetColumnValues_usesLongReadTimeout() {
        queryResource.getColumnValues(REMOTE_NODE, Mockito.mock(QueryColumnValuesRequest.class));

        assertRemoteCallUsesLongReadTimeout();
    }

    @SuppressWarnings("unchecked")
    private void assertRemoteCallUsesLongReadTimeout() {
        final ArgumentCaptor<Function<Invocation.Builder, Response>> callCaptor =
                ArgumentCaptor.forClass(Function.class);
        Mockito.verify(nodeService).remoteRestResult(
                Mockito.eq(REMOTE_NODE),
                Mockito.any(Class.class),
                Mockito.any(),
                Mockito.any(),
                callCaptor.capture());

        final Invocation.Builder builder = Mockito.mock(Invocation.Builder.class);
        callCaptor.getValue().apply(builder);

        Mockito.verify(nodeService).withLongReadTimeout(builder);
    }
}
