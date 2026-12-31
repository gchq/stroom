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

package stroom.index.impl;

import stroom.cache.impl.CacheManagerImpl;
import stroom.cluster.task.api.TargetNodeSetFactory;
import stroom.docref.DocRef;
import stroom.index.api.IndexVolumeGroupService;
import stroom.index.impl.selection.VolumeConfig;
import stroom.index.shared.IndexVolume;
import stroom.index.shared.IndexVolume.VolumeType;
import stroom.index.shared.IndexVolume.VolumeUseState;
import stroom.node.mock.MockNodeInfo;
import stroom.security.mock.MockSecurityContext;
import stroom.statistics.api.InternalStatisticsReceiver;
import stroom.task.api.SimpleTaskContextFactory;
import stroom.util.entityevent.EntityAction;
import stroom.util.entityevent.EntityEvent;
import stroom.util.io.SimplePathCreator;
import stroom.util.io.capacity.HasCapacitySelectorFactory;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;

class TestIndexVolumeServiceImpl {

    private static final List<IndexVolume> VOLUMES = List.of(volume(1), volume(2), volume(3));
    private static final String GROUP = "group";
    private static final Duration WAIT = Duration.ofSeconds(10);

    private final IndexVolumeDao indexVolumeDao = Mockito.mock(IndexVolumeDao.class);
    private final CountDownLatch scanReleased = new CountDownLatch(1);
    private final CountDownLatch scanStarted = new CountDownLatch(1);
    private final String nodeName = new MockNodeInfo().getThisNodeName();
    private IndexVolumeServiceImpl indexVolumeService;

    @BeforeEach
    void setUp(@TempDir final Path tempDir) {
        indexVolumeService = new IndexVolumeServiceImpl(
                indexVolumeDao,
                MockSecurityContext.getInstance(),
                new MockNodeInfo(),
                Mockito.mock(InternalStatisticsReceiver.class),
                new SimpleTaskContextFactory(),
                () -> null,
                VolumeConfig::new,
                Mockito.mock(IndexVolumeGroupService.class),
                new CacheManagerImpl(),
                new HasCapacitySelectorFactory(),
                new SimplePathCreator(() -> tempDir, () -> tempDir),
                () -> Mockito.mock(TargetNodeSetFactory.class));
    }

    @AfterEach
    void tearDown() {
        scanReleased.countDown();
    }

    @Test
    void testSelectVolume_noRescanWaitedFor_evenOneThatHasHung() {
        givenHungRescan();
        Mockito.when(indexVolumeDao.getVolumesInGroupOnNode(GROUP, nodeName)).thenReturn(List.of(activeVolume(1)));

        final CompletableFuture<Void> scan = CompletableFuture.runAsync(indexVolumeService::rescan);
        await(scanStarted);

        // Making a shard, and the operator's changes to volumes, go on while a volume holds the scan up (D6).
        assertThat(CompletableFuture.supplyAsync(() -> indexVolumeService.selectVolume(GROUP, nodeName)))
                .succeedsWithin(WAIT)
                .extracting(IndexVolume::getId)
                .isEqualTo(1);
        assertThat(CompletableFuture.runAsync(() -> indexVolumeService.onChange(
                new EntityEvent(new DocRef(IndexVolumeServiceImpl.ENTITY_TYPE, "volume"), EntityAction.UPDATE))))
                .succeedsWithin(WAIT);
        // Another rescan skips rather than queue behind it.
        assertThat(CompletableFuture.runAsync(indexVolumeService::rescan)).succeedsWithin(WAIT);
        Mockito.verify(indexVolumeDao, Mockito.times(1)).getVolumesOnNodeGrouped(nodeName);

        scanReleased.countDown();
        assertThat(scan).succeedsWithin(WAIT);
    }

    @Test
    void testSelectVolume_volumeChangedSinceTheLastSelection_seenWithoutARescanOrEvent() {
        Mockito.when(indexVolumeDao.getVolumesOnNodeGrouped(nodeName))
                .thenReturn(Map.of(GROUP, List.of(activeVolume(1))));
        Mockito.when(indexVolumeDao.getVolumesInGroupOnNode(GROUP, nodeName)).thenReturn(List.of(activeVolume(1)));
        assertThat(indexVolumeService.selectVolume(GROUP, nodeName).getId()).isEqualTo(1);

        // E.g. the operator made volume 1 inactive and added volume 2, as seen by another node.
        Mockito.when(indexVolumeDao.getVolumesInGroupOnNode(GROUP, nodeName)).thenReturn(List.of(activeVolume(2)));

        assertThat(indexVolumeService.selectVolume(GROUP, nodeName).getId()).isEqualTo(2);
    }

    @Test
    void testSelectVolume_noFileIoOnTheVolumes() {
        Mockito.when(indexVolumeDao.getVolumesInGroupOnNode(GROUP, nodeName)).thenReturn(List.of(activeVolume(1)));

        assertThat(indexVolumeService.selectVolume(GROUP, nodeName).getId()).isEqualTo(1);

        // The scan, which measures each volume on disk, is not run to choose one.
        Mockito.verify(indexVolumeDao, Mockito.never()).getVolumesOnNodeGrouped(any());
        Mockito.verify(indexVolumeDao, Mockito.never()).updateVolumeState(anyInt(), any(), any(), any(), any());
    }

    @Test
    void testNothingSuspectOrAvoided_allKept() {
        assertThat(ids(IndexVolumeServiceImpl.keepOffSuspectAndAvoided(VOLUMES, Set.of(), Set.of())))
                .containsExactly(1, 2, 3);
    }

    @Test
    void testSuspectVolumes_leftOut() {
        assertThat(ids(IndexVolumeServiceImpl.keepOffSuspectAndAvoided(VOLUMES, Set.of(1, 3), Set.of())))
                .containsExactly(2);
    }

    @Test
    void testEveryVolumeSuspect_noneLeft() {
        // So the shard fails as a node error, rather than go to volumes of another kind.
        assertThat(IndexVolumeServiceImpl.keepOffSuspectAndAvoided(VOLUMES, Set.of(1, 2, 3), Set.of())).isEmpty();
    }

    @Test
    void testAvoidedVolumes_leftOutWhileAnotherIsLeft() {
        assertThat(ids(IndexVolumeServiceImpl.keepOffSuspectAndAvoided(VOLUMES, Set.of(), Set.of(1, 2))))
                .containsExactly(3);
    }

    @Test
    void testOnlyAvoidedVolumesLeft_used() {
        // Lately found corrupt, but the only volumes that can take the shard.
        assertThat(ids(IndexVolumeServiceImpl.keepOffSuspectAndAvoided(VOLUMES, Set.of(3), Set.of(1, 2))))
                .containsExactly(1, 2);
    }

    // The scan's first read of the volumes hangs until released, as a scan held up by a hung volume would.
    private void givenHungRescan() {
        Mockito.when(indexVolumeDao.getVolumesOnNodeGrouped(nodeName)).thenAnswer(invocation -> {
            scanStarted.countDown();
            await(scanReleased);
            return Map.of();
        });
    }

    private static void await(final CountDownLatch latch) {
        try {
            assertThat(latch.await(WAIT.toMillis(), TimeUnit.MILLISECONDS)).isTrue();
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        }
    }

    private static IndexVolume activeVolume(final int id) {
        return IndexVolume.builder()
                .id(id)
                .path("volume" + id)
                .nodeName(new MockNodeInfo().getThisNodeName())
                .state(VolumeUseState.ACTIVE)
                .volumeType(VolumeType.LOCAL)
                .build();
    }

    private static IndexVolume volume(final int id) {
        return IndexVolume.builder().id(id).path("volume" + id).build();
    }

    private static List<Integer> ids(final List<IndexVolume> volumes) {
        return volumes.stream().map(IndexVolume::getId).toList();
    }
}
