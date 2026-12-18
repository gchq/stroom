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

import stroom.index.shared.IndexVolume;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TestIndexVolumeServiceImpl {

    private static final List<IndexVolume> VOLUMES = List.of(volume(1), volume(2), volume(3));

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

    private static IndexVolume volume(final int id) {
        return IndexVolume.builder().id(id).path("volume" + id).build();
    }

    private static List<Integer> ids(final List<IndexVolume> volumes) {
        return volumes.stream().map(IndexVolume::getId).toList();
    }
}
