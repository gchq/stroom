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

package stroom.processor.impl;

import stroom.node.api.NodeService;
import stroom.processor.shared.AssignTasksRequest;

import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;
import org.mockito.AdditionalAnswers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.function.Function;

class TestProcessorTaskResourceImpl {

    private static final String MASTER_NODE = "node2";

    /// The master may create tasks before it replies. If the worker gave up first, the tasks the
    /// master assigned would stay with a worker that never got them, so this must use the long
    /// read timeout.
    @SuppressWarnings("unchecked")
    @Test
    void testAssignTasks_usesLongReadTimeout() {
        final NodeService nodeService = Mockito.mock(NodeService.class);
        Mockito.when(nodeService.withLongReadTimeout(Mockito.any()))
                .thenAnswer(AdditionalAnswers.returnsFirstArg());
        final ProcessorTaskResourceImpl processorTaskResource = new ProcessorTaskResourceImpl(
                null,
                null,
                () -> nodeService,
                null,
                null);

        processorTaskResource.assignTasks(MASTER_NODE, Mockito.mock(AssignTasksRequest.class));

        final ArgumentCaptor<Function<Invocation.Builder, Response>> callCaptor =
                ArgumentCaptor.forClass(Function.class);
        Mockito.verify(nodeService).remoteRestResult(
                Mockito.eq(MASTER_NODE),
                Mockito.any(Class.class),
                Mockito.any(),
                Mockito.any(),
                callCaptor.capture());

        final Invocation.Builder builder = Mockito.mock(Invocation.Builder.class);
        callCaptor.getValue().apply(builder);

        Mockito.verify(nodeService).withLongReadTimeout(builder);
    }
}
