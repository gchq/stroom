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

package stroom.node.impl;

import stroom.cluster.api.ClusterConfig;
import stroom.config.common.UriFactory;
import stroom.node.api.NodeInfo;
import stroom.security.api.SecurityContext;
import stroom.util.entityevent.EntityEventBus;
import stroom.util.jersey.WebTargetFactory;
import stroom.util.shared.BuildInfo;
import stroom.util.time.StroomDuration;

import jakarta.ws.rs.client.Invocation;
import org.glassfish.jersey.client.ClientProperties;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.assertj.core.api.Assertions.assertThat;

class TestNodeServiceImpl {

    @Test
    void testWithLongReadTimeout() {
        final NodeInfo nodeInfo = Mockito.mock(NodeInfo.class);
        Mockito.when(nodeInfo.getThisNodeName())
                .thenReturn("node1");
        final NodeServiceImpl nodeService = new NodeServiceImpl(
                Mockito.mock(SecurityContext.class),
                Mockito.mock(NodeDao.class),
                nodeInfo,
                Mockito.mock(UriFactory.class),
                Mockito.mock(EntityEventBus.class),
                Mockito.mock(WebTargetFactory.class),
                () -> new BuildInfo(0L, "1.2.3", 0L),
                () -> new ClusterConfig(null, null, null, null, null, StroomDuration.ofMinutes(7)));

        final Invocation.Builder builder = Mockito.mock(Invocation.Builder.class);
        Mockito.when(builder.property(Mockito.anyString(), Mockito.any()))
                .thenReturn(builder);

        assertThat(nodeService.withLongReadTimeout(builder))
                .isSameAs(builder);
        Mockito.verify(builder).property(ClientProperties.READ_TIMEOUT, 7 * 60 * 1_000);
    }
}
