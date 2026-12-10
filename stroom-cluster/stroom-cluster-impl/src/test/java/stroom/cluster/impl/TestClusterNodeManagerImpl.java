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

package stroom.cluster.impl;

import stroom.cluster.api.ClusterConfig;
import stroom.cluster.api.ClusterState;
import stroom.node.api.NodeInfo;
import stroom.node.api.NodeService;
import stroom.node.shared.NodeResource;
import stroom.security.api.SecurityContext;
import stroom.task.api.SimpleTaskContextFactory;
import stroom.util.shared.BuildInfo;
import stroom.util.time.StroomDuration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.Mockito;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

class TestClusterNodeManagerImpl {

    private static final String THIS_NODE = "node1";
    private static final String OTHER_NODE = "node2";

    private final NodeResource nodeResource = Mockito.mock(NodeResource.class);
    private ExecutorService executorService;
    private ClusterConfig clusterConfig = new ClusterConfig();
    private ClusterNodeManagerImpl clusterNodeManager;

    @BeforeEach
    void setUp() {
        executorService = Executors.newCachedThreadPool();

        final NodeInfo nodeInfo = Mockito.mock(NodeInfo.class);
        Mockito.when(nodeInfo.getThisNodeName())
                .thenReturn(THIS_NODE);

        // node2 has the higher priority, so it is master while it answers its pings
        final NodeService nodeService = Mockito.mock(NodeService.class);
        Mockito.when(nodeService.findNodeNames(Mockito.any()))
                .thenReturn(List.of(OTHER_NODE, THIS_NODE));
        Mockito.when(nodeService.getEnabledNodesByPriority())
                .thenReturn(List.of(OTHER_NODE, THIS_NODE));

        final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
        Mockito.doAnswer(invocation -> {
            invocation.getArgument(0, Runnable.class).run();
            return null;
        }).when(securityContext).secure(Mockito.any(Runnable.class));
        Mockito.doAnswer(invocation -> {
            invocation.getArgument(0, Runnable.class).run();
            return null;
        }).when(securityContext).asProcessingUser(Mockito.any(Runnable.class));

        clusterNodeManager = new ClusterNodeManagerImpl(
                nodeInfo,
                () -> nodeService,
                securityContext,
                new BuildInfo(0L, "1.2.3", 0L),
                nodeResource,
                executorService,
                new SimpleTaskContextFactory(),
                () -> clusterConfig);
    }

    @AfterEach
    void tearDown() {
        executorService.shutdownNow();
    }

    @Test
    @Timeout(10)
    void testBlockedPingNotStartedAgain() throws InterruptedException {
        final CountDownLatch pingStarted = new CountDownLatch(1);
        final CountDownLatch releasePing = new CountDownLatch(1);
        Mockito.when(nodeResource.ping(OTHER_NODE))
                .thenAnswer(invocation -> {
                    pingStarted.countDown();
                    releasePing.await();
                    return 1L;
                });

        final ClusterState clusterState = clusterNodeManager.getQuickClusterState();

        clusterNodeManager.exec(clusterState, 0, true);
        assertThat(pingStarted.await(5, TimeUnit.SECONDS))
                .isTrue();

        // The first ping is still blocked, so these refreshes must not start more
        clusterNodeManager.exec(clusterState, 0, true);
        clusterNodeManager.exec(clusterState, 0, true);
        Mockito.verify(nodeResource, Mockito.times(1))
                .ping(OTHER_NODE);

        // Once it finishes, the next refresh pings again
        releasePing.countDown();
        waitFor(() -> clusterState.isEnabledAndActive(OTHER_NODE));
        waitForNoPingInFlight();

        clusterNodeManager.exec(clusterState, 0, true);
        Mockito.verify(nodeResource, Mockito.timeout(5_000).times(2))
                .ping(OTHER_NODE);
    }

    @Test
    @Timeout(10)
    void testFailedPingRemovesNodeAndMovesMaster() throws InterruptedException {
        Mockito.when(nodeResource.ping(OTHER_NODE))
                .thenReturn(1L);

        final ClusterState clusterState = clusterNodeManager.getQuickClusterState();

        clusterNodeManager.exec(clusterState, 0, true);
        waitFor(() -> OTHER_NODE.equals(clusterState.getMasterNodeName()));
        assertThat(clusterState.getEnabledActiveNodes())
                .containsExactlyInAnyOrder(OTHER_NODE, THIS_NODE);
        waitForNoPingInFlight();

        // node2 now times out
        Mockito.when(nodeResource.ping(OTHER_NODE))
                .thenThrow(new RuntimeException("Timed out calling node 'node2'"));

        clusterNodeManager.exec(clusterState, 0, true);
        waitFor(() -> THIS_NODE.equals(clusterState.getMasterNodeName()));
        assertThat(clusterState.getEnabledActiveNodes())
                .containsExactly(THIS_NODE);
    }

    @Test
    @Timeout(10)
    void testPingPastItsLimitMarksNodeInactive() throws InterruptedException {
        Mockito.when(nodeResource.ping(OTHER_NODE))
                .thenReturn(1L);

        final ClusterState clusterState = clusterNodeManager.getQuickClusterState();

        clusterNodeManager.exec(clusterState, 0, true);
        waitFor(() -> OTHER_NODE.equals(clusterState.getMasterNodeName()));
        waitForNoPingInFlight();

        // node2 now hangs in a way the request timeouts do not cover, e.g. a TLS handshake
        clusterConfig = new ClusterConfig(null, null, null, null, StroomDuration.ofMillis(200), null);
        final CountDownLatch releasePing = new CountDownLatch(1);
        Mockito.when(nodeResource.ping(OTHER_NODE))
                .thenAnswer(invocation -> {
                    releasePing.await();
                    return 1L;
                });

        clusterNodeManager.exec(clusterState, 0, true);
        waitFor(() -> THIS_NODE.equals(clusterState.getMasterNodeName()));
        assertThat(clusterState.getEnabledActiveNodes())
                .containsExactly(THIS_NODE);

        // The next refresh pings node2 again, so it is not left inactive for good
        waitForNoPingInFlight();
        clusterNodeManager.exec(clusterState, 0, true);
        Mockito.verify(nodeResource, Mockito.timeout(5_000).times(3))
                .ping(OTHER_NODE);

        // If node2 does answer in the end, it is active again
        releasePing.countDown();
        waitFor(() -> OTHER_NODE.equals(clusterState.getMasterNodeName()));
    }

    private void waitForNoPingInFlight() throws InterruptedException {
        // The in-flight mark is cleared just after the ping task ends
        waitFor(() -> !clusterNodeManager.isPingInFlight(OTHER_NODE));
    }

    private static void waitFor(final Supplier<Boolean> condition) throws InterruptedException {
        final long deadline = System.currentTimeMillis() + 5_000;
        while (!condition.get() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertThat(condition.get())
                .isTrue();
    }
}
