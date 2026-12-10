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

import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;
import org.mockito.AdditionalAnswers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.function.Function;

/// A CSV search on another node waits for its results before replying, so it must use the long
/// read timeout.
class TestCsvSearchService {

    private static final String REMOTE_NODE = "node2";

    @SuppressWarnings("unchecked")
    @Test
    void testRemoteSearch_usesLongReadTimeout() {
        final NodeService nodeService = Mockito.mock(NodeService.class);
        Mockito.when(nodeService.withLongReadTimeout(Mockito.any()))
                .thenAnswer(AdditionalAnswers.returnsFirstArg());
        final QueryService queryService = Mockito.mock(QueryService.class);
        Mockito.when(queryService.getBestNode(Mockito.any(), Mockito.any()))
                .thenReturn(REMOTE_NODE);
        final CsvSearchService csvSearchService = new CsvSearchService(() -> queryService, () -> nodeService);

        // The mocked remote call returns no response, which is reported as no results
        csvSearchService.search("from \"Example Index\"", 0, 10, false, null);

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
