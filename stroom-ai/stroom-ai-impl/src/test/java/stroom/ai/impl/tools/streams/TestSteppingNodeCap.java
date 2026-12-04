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

package stroom.ai.impl.tools.streams;

import stroom.ai.impl.AiConfig;
import stroom.ai.impl.AiSteppingConfig;
import stroom.ai.impl.tools.streams.SteppingNodeCap.Space;
import stroom.pipeline.stepping.store.SteppingConfig;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class TestSteppingNodeCap {

    private static final long GIB = 1024L * 1024 * 1024;

    private final AiConfig aiConfig = Mockito.mock(AiConfig.class);
    // Stroom's default: 2 GiB a stream's capture.
    private final SteppingConfig steppingConfig = new SteppingConfig();
    // The stepping store volume's space, as read now; empty where it can't be read.
    private Optional<Space> space = Optional.empty();
    private final SteppingNodeCap cap = new SteppingNodeCap(() -> steppingConfig, () -> aiConfig, () -> space);

    @Test
    void theCapIsTheFreeSpacePastTheReserveInSessionsOfTheMostAStreamsCaptureStores() {
        Mockito.when(aiConfig.getStepping()).thenReturn(new AiSteppingConfig());
        // 100 GiB volume, 31 GiB free: 20 GiB kept in reserve leaves 11 GiB, five 2 GiB captures.
        space = Optional.of(new Space(31 * GIB, 100 * GIB));

        assertThat(AiSteppingConfig.DEFAULT_TEMP_RESERVE_PERCENT).isEqualTo(20);
        assertThat(cap.get()).isEqualTo(5);
    }

    @Test
    void withTooLittleFreeSpacePastTheReserveForOneCaptureNoneIsKept() {
        Mockito.when(aiConfig.getStepping()).thenReturn(new AiSteppingConfig());
        // 21.9 GiB free on a 100 GiB volume: 1.9 GiB past the reserve, less than one capture.
        space = Optional.of(new Space(21 * GIB + 900L * 1024 * 1024, 100 * GIB));
        assertThat(cap.get()).isZero();

        // Free below the reserve itself.
        space = Optional.of(new Space(5 * GIB, 100 * GIB));
        assertThat(cap.get()).isZero();

        // Exactly one capture's room.
        space = Optional.of(new Space(22 * GIB, 100 * GIB));
        assertThat(cap.get()).isEqualTo(1);
    }

    @Test
    void theSpaceIsReadAtEachAskSoTheCapRisesAgainAsSpaceIsFreed() {
        Mockito.when(aiConfig.getStepping()).thenReturn(new AiSteppingConfig());
        space = Optional.of(new Space(10 * GIB, 100 * GIB));
        assertThat(cap.get()).isZero();

        space = Optional.of(new Space(60 * GIB, 100 * GIB));

        assertThat(cap.get()).isEqualTo(20);
    }

    @Test
    void theReserveAndTheCaptureSizeAreTheConfiguredOnes() {
        Mockito.when(aiConfig.getStepping()).thenReturn(new AiSteppingConfig(null, 0));
        final SteppingConfig smallCaptures = new SteppingConfig(null, null, GIB, null, null, null, null, null, null,
                null, null, null);
        final SteppingNodeCap small = new SteppingNodeCap(() -> smallCaptures, () -> aiConfig, () -> space);
        space = Optional.of(new Space(3 * GIB, 100 * GIB));

        assertThat(small.get()).isEqualTo(3);
    }

    @Test
    void aSetCapIsUsedWhateverTheSpace() {
        Mockito.when(aiConfig.getStepping()).thenReturn(new AiSteppingConfig(7, null));
        space = Optional.of(new Space(0, 100 * GIB));

        assertThat(cap.get()).isEqualTo(7);
    }

    @Test
    void spaceThatCannotBeReadKeepsNone() {
        Mockito.when(aiConfig.getStepping()).thenReturn(new AiSteppingConfig());

        assertThat(cap.get()).isZero();
    }

    @Test
    void anUnsetSteppingGroupIsTheDefaults() {
        space = Optional.of(new Space(31 * GIB, 100 * GIB));

        assertThat(cap.get()).isEqualTo(5);
    }

    @Test
    void outOfRangeSettingsAreBroughtInRange() {
        assertThat(new AiSteppingConfig(-3, 150).getMaxKeptSessionsOnNode()).isZero();
        assertThat(new AiSteppingConfig(-3, 150).getTempReservePercent()).isEqualTo(100);
        assertThat(new AiSteppingConfig(null, -5).getTempReservePercent()).isZero();
    }

    @Test
    void theRealVolumesSpaceIsRead() {
        // A store folder not made yet is on the volume of the nearest folder that is.
        Mockito.when(aiConfig.getStepping()).thenReturn(new AiSteppingConfig(null, 0));
        final SteppingConfig tinyCaptures = new SteppingConfig("not-made-yet/stepping", null, 1L, null, null, null,
                null, null, null, null, null, null);
        final SteppingNodeCap real = new SteppingNodeCap(() -> tinyCaptures,
                () -> Path.of(System.getProperty("java.io.tmpdir")), () -> aiConfig);

        assertThat(real.get()).isPositive();
    }
}
