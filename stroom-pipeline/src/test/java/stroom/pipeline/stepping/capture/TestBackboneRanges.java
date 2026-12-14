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

import stroom.pipeline.shared.stepping.StepLocation;
import stroom.pipeline.stepping.fingerprint.ElementFingerprints;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestBackboneRanges {

    private static final long META = 7L;
    private static final String KEY = "backbone:p1";
    private static final String OTHER_KEY = "backbone:p2";
    private static final ElementFingerprints CODE = new ElementFingerprints(
            Map.of("parser", "p1", "xslt", "x1"),
            Map.of("parser", "p1", "xslt", "p1x1"));
    private static final ElementFingerprints EDITED_CODE = new ElementFingerprints(
            Map.of("parser", "p1", "xslt", "x2"),
            Map.of("parser", "p1", "xslt", "p1x2"));

    @Test
    void noKeyOrNoRangesIsEmpty() {
        final StreamSweep tail = succeeded(range(KEY, CapturePartRange.fromPart(0)));

        assertThat(BackboneRanges.of(List.of(tail), null).isEmpty()).isTrue();
        assertThat(BackboneRanges.of(List.of(), KEY).isEmpty()).isTrue();
        assertThat(BackboneRanges.of(List.of(), KEY).lowestFirstPart()).isEqualTo(-1);
        assertThat(BackboneRanges.of(List.of(), KEY).isWhole()).isFalse();
    }

    @Test
    void onlyTheFamilysRangesAreTaken() {
        final StreamSweep tail = range(KEY, CapturePartRange.fromPart(29));
        final StreamSweep otherFamily = range(OTHER_KEY, CapturePartRange.fromPart(0));
        final StreamSweep fullSweep = new StreamSweep(META, null, CODE);
        final StreamSweep plainCacheKeyed = new StreamSweep(META, null, CODE);
        plainCacheKeyed.setCacheKey(KEY);

        final BackboneRanges backbone = BackboneRanges.of(
                List.of(tail, otherFamily, fullSweep, plainCacheKeyed), KEY);

        assertThat(backbone.ranges()).containsExactly(tail);
    }

    @Test
    void rangesAreOrderedByFirstPart() {
        final StreamSweep tail = range(KEY, CapturePartRange.fromPart(29));
        final StreamSweep middle = range(KEY, new CapturePartRange(28, 28));
        final StreamSweep head = range(KEY, new CapturePartRange(0, 27));

        final BackboneRanges backbone = BackboneRanges.of(List.of(tail, head, middle), KEY);

        assertThat(backbone.ranges()).containsExactly(head, middle, tail);
        assertThat(backbone.lowestFirstPart()).isZero();
    }

    @Test
    void holdingFindsThePartsRange() {
        final StreamSweep tail = range(KEY, CapturePartRange.fromPart(29));
        final StreamSweep middle = range(KEY, new CapturePartRange(28, 28));
        final BackboneRanges backbone = BackboneRanges.of(List.of(tail, middle), KEY);

        assertThat(backbone.holding(27)).isEmpty();
        assertThat(backbone.holding(28)).contains(middle);
        assertThat(backbone.holding(29)).contains(tail);
        assertThat(backbone.holding(CapturePartRange.TO_STREAM_END)).contains(tail);
    }

    @Test
    void aRangeFromALaterPartIsNeverWholeEvenWhenItSucceeds() {
        // The regression this type exists for: the tail reached the end of the stream without error, but the
        // parts before it were never captured.
        final BackboneRanges backbone = BackboneRanges.of(
                List.of(succeeded(range(KEY, CapturePartRange.fromPart(29)))), KEY);

        assertThat(backbone.isWhole()).isFalse();
        assertThat(BackboneRanges.anyWhole(backbone.ranges())).isFalse();
    }

    @Test
    void rangesFromPartZeroThatAllSucceededAreWhole() {
        final List<StreamSweep> sweeps = List.of(
                succeeded(range(KEY, new CapturePartRange(0, 27))),
                succeeded(range(KEY, new CapturePartRange(28, 28))),
                succeeded(range(KEY, CapturePartRange.fromPart(29))));

        assertThat(BackboneRanges.of(sweeps, KEY).isWhole()).isTrue();
        assertThat(BackboneRanges.anyWhole(sweeps)).isTrue();
    }

    @Test
    void aRunningOrErroredRangeIsNotWhole() {
        final StreamSweep head = succeeded(range(KEY, new CapturePartRange(0, 28)));
        final StreamSweep runningTail = range(KEY, CapturePartRange.fromPart(29));
        assertThat(BackboneRanges.of(List.of(head, runningTail), KEY).isWhole()).isFalse();

        final StreamSweep erroredTail = range(KEY, CapturePartRange.fromPart(29));
        erroredTail.markError(new RuntimeException("byte limit"));
        assertThat(BackboneRanges.of(List.of(head, erroredTail), KEY).isWhole()).isFalse();
    }

    @Test
    void anyWholeLooksAtEveryFamily() {
        final StreamSweep partialCurrent = succeeded(range(KEY, CapturePartRange.fromPart(5)));
        final StreamSweep wholeOther = succeeded(range(OTHER_KEY, CapturePartRange.fromPart(0)));

        assertThat(BackboneRanges.anyWhole(List.of(partialCurrent))).isFalse();
        assertThat(BackboneRanges.anyWhole(List.of(partialCurrent, wholeOther))).isTrue();
        assertThat(BackboneRanges.anyWhole(null)).isFalse();
    }

    @Test
    void lowerPartsHeldWithNoRangesIsTrue() {
        // A stream captured by a full sweep has no ranges, so nothing is missing below any part.
        assertThat(BackboneRanges.of(List.of(), KEY).lowerPartsHeld(29)).isTrue();
    }

    @Test
    void lowerPartsHeldIsFalseWhenTheLowestRangeStartsAfterPartZero() {
        final BackboneRanges backbone = BackboneRanges.of(
                List.of(succeeded(range(KEY, CapturePartRange.fromPart(29)))), KEY);

        // Part 29's first record is not the stream's first record: parts 0..28 were never captured.
        assertThat(backbone.lowerPartsHeld(29)).isFalse();
        assertThat(backbone.lowerPartsHeld(30)).isFalse();
    }

    @Test
    void lowerPartsHeldNeedsEveryLowerRangeFinished() {
        final StreamSweep head = range(KEY, new CapturePartRange(0, 28));
        final StreamSweep tail = succeeded(range(KEY, CapturePartRange.fromPart(29)));
        final BackboneRanges backbone = BackboneRanges.of(List.of(head, tail), KEY);

        // The head range is still capturing parts 0..28, so whatever it has not reached may hold records.
        assertThat(backbone.lowerPartsHeld(29)).isFalse();
        // Within the head range, its own earlier parts were captured before it reached the part.
        assertThat(backbone.lowerPartsHeld(5)).isTrue();
        assertThat(backbone.lowerPartsHeld(0)).isTrue();

        head.markFullyCaptured();
        assertThat(backbone.lowerPartsHeld(29)).isTrue();
    }

    @Test
    void lowerPartsHeldIsFalseBelowAnErroredRange() {
        final StreamSweep head = range(KEY, new CapturePartRange(0, 28));
        head.markError(new RuntimeException("terminated"));
        final StreamSweep tail = succeeded(range(KEY, CapturePartRange.fromPart(29)));

        assertThat(BackboneRanges.of(List.of(head, tail), KEY).lowerPartsHeld(29)).isFalse();
    }

    @Test
    void aSingleRangeFromPartZeroHoldsEveryLowerPart() {
        // The default shape - one backbone from part 0 - behaves exactly as before ranges existed.
        final BackboneRanges backbone = BackboneRanges.of(
                List.of(range(KEY, CapturePartRange.WHOLE_STREAM)), KEY);

        assertThat(backbone.lowerPartsHeld(0)).isTrue();
        assertThat(backbone.lowerPartsHeld(40)).isTrue();
    }

    @Test
    void rangeFromStopsBeforeTheNextRange() {
        final BackboneRanges backbone = BackboneRanges.of(
                List.of(range(KEY, CapturePartRange.fromPart(29))), KEY);

        assertThat(backbone.rangeFrom(28)).isEqualTo(new CapturePartRange(28, 28));
        assertThat(backbone.rangeFrom(0)).isEqualTo(new CapturePartRange(0, 28));
    }

    @Test
    void rangeFromWithNothingAboveRunsToTheEnd() {
        assertThat(BackboneRanges.of(List.of(), KEY).rangeFrom(12))
                .isEqualTo(CapturePartRange.fromPart(12));
    }

    @Test
    void rangeFromBetweenRangesStopsAtTheNearestOneAbove() {
        final BackboneRanges backbone = BackboneRanges.of(List.of(
                range(KEY, new CapturePartRange(10, 19)),
                range(KEY, CapturePartRange.fromPart(29))), KEY);

        assertThat(backbone.rangeFrom(3)).isEqualTo(new CapturePartRange(3, 9));
    }

    @Test
    void rangeFromAPartAlreadyHeldIsRejected() {
        final BackboneRanges backbone = BackboneRanges.of(
                List.of(range(KEY, CapturePartRange.fromPart(29))), KEY);

        assertThatThrownBy(() -> backbone.rangeFrom(30))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("already");
    }

    @Test
    void runningPreferringPicksTheRangeHoldingThePart() {
        final StreamSweep head = range(KEY, new CapturePartRange(0, 28));
        final StreamSweep tail = range(KEY, CapturePartRange.fromPart(29));
        final BackboneRanges backbone = BackboneRanges.of(List.of(head, tail), KEY);

        assertThat(backbone.runningPreferring(40)).contains(tail);
        assertThat(backbone.runningPreferring(3)).contains(head);

        tail.markFullyCaptured();
        assertThat(backbone.runningPreferring(40))
                .as("falls back to any range still running")
                .contains(head);

        head.markFullyCaptured();
        assertThat(backbone.runningPreferring(40)).isEmpty();
    }

    @Test
    void allCapturedUnderComparesEveryRangesSignature() {
        final StreamSweep tail = range(KEY, CapturePartRange.fromPart(29));
        final StreamSweep earlier = new StreamSweep(META, null, EDITED_CODE);
        earlier.markBackbone(KEY, new CapturePartRange(28, 28));

        assertThat(BackboneRanges.of(List.of(tail), KEY).allCapturedUnder(CODE.getSignature())).isTrue();
        assertThat(BackboneRanges.of(List.of(tail, earlier), KEY).allCapturedUnder(CODE.getSignature()))
                .isFalse();
    }

    @Test
    void progressIsReadLive() {
        final StreamSweep tail = range(KEY, CapturePartRange.fromPart(0));
        final BackboneRanges backbone = BackboneRanges.of(List.of(tail), KEY);
        assertThat(backbone.isWhole()).isFalse();

        tail.recordCaptured(new StepLocation(META, 0L, 0L));
        tail.markFullyCaptured();

        assertThat(backbone.isWhole()).isTrue();
    }

    private static StreamSweep range(final String key, final CapturePartRange parts) {
        final StreamSweep sweep = new StreamSweep(META, null, CODE);
        sweep.markBackbone(key, parts);
        return sweep;
    }

    private static StreamSweep succeeded(final StreamSweep sweep) {
        sweep.markFullyCaptured();
        return sweep;
    }
}
