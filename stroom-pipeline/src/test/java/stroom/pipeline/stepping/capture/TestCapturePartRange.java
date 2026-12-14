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

package stroom.pipeline.stepping.capture;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestCapturePartRange {

    @Test
    void wholeStreamHoldsEveryPart() {
        assertThat(CapturePartRange.WHOLE_STREAM.holds(0)).isTrue();
        assertThat(CapturePartRange.WHOLE_STREAM.holds(1_000_000)).isTrue();
        assertThat(CapturePartRange.WHOLE_STREAM.isToStreamEnd()).isTrue();
    }

    @Test
    void fromPartRunsToTheEndAndHoldsNothingBelow() {
        final CapturePartRange range = CapturePartRange.fromPart(29);

        assertThat(range.isToStreamEnd()).isTrue();
        assertThat(range.holds(28)).isFalse();
        assertThat(range.holds(29)).isTrue();
        assertThat(range.holds(CapturePartRange.TO_STREAM_END)).isTrue();
        assertThat(range).hasToString("[29..end]");
    }

    @Test
    void boundedRangeIsInclusiveAtBothEnds() {
        final CapturePartRange range = new CapturePartRange(3, 5);

        assertThat(range.isToStreamEnd()).isFalse();
        assertThat(range.holds(2)).isFalse();
        assertThat(range.holds(3)).isTrue();
        assertThat(range.holds(5)).isTrue();
        assertThat(range.holds(6)).isFalse();
        assertThat(range).hasToString("[3..5]");
    }

    @Test
    void singlePartRange() {
        final CapturePartRange range = new CapturePartRange(28, 28);

        assertThat(range.holds(27)).isFalse();
        assertThat(range.holds(28)).isTrue();
        assertThat(range.holds(29)).isFalse();
    }

    @Test
    void rejectsNegativeFirstPart() {
        assertThatThrownBy(() -> new CapturePartRange(-1, 3))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("negative");
    }

    @Test
    void rejectsLastPartBeforeFirstPart() {
        assertThatThrownBy(() -> new CapturePartRange(5, 4))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("before firstPart");
    }
}
