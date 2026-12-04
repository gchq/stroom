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

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

/// The backbone of one stream under one boundary configuration, as the family of part ranges captured so far.
///
/// A backbone starts at the part a step is about rather than at part 0, and runs to the end of the stream.
/// A part before it is captured by a further range when a step needs it, and that range stops where the
/// range above it starts. So the ranges never overlap and always tile `[lowestFirstPart, end of stream]`:
/// every part from the lowest first part to the end belongs to exactly one range, and every part below it
/// has not been captured at all.
///
/// The one rule this type exists to keep: <b>a range's success is not the stream's</b>. Only a family that
/// starts at part 0 and whose every range succeeded holds the whole stream ([#isWhole]), and only then may
/// anything be planned against the whole stream - a whole-stream reprocess is cached as the authority on the
/// stream, so one run over a store missing its early parts would let a step cross silently into the
/// previous stream past records that were never captured.
///
/// An immutable snapshot of which ranges exist; the ranges' own progress is read live from their sweeps.
public final class BackboneRanges {

    private static final BackboneRanges EMPTY = new BackboneRanges(List.of());

    // Ordered by first part.
    private final List<StreamSweep> ranges;

    private BackboneRanges(final List<StreamSweep> ranges) {
        this.ranges = ranges;
    }

    /// The ranges of one backbone family among a stream's sweeps.
    ///
    /// @param sweeps      Every sweep the session holds for the stream.
    /// @param backboneKey The key of the family, or null for none (no boundary can be derived).
    /// @return The family's ranges, which may be empty.
    public static BackboneRanges of(final Collection<StreamSweep> sweeps, final String backboneKey) {
        if (backboneKey == null || sweeps == null) {
            return EMPTY;
        }
        return new BackboneRanges(sweeps.stream()
                .filter(sweep -> backboneKey.equals(sweep.getBackboneKey()) && sweep.getCaptureParts() != null)
                .sorted(Comparator.comparingLong(sweep -> sweep.getCaptureParts().firstPart()))
                .toList());
    }

    /// @param sweeps Every sweep the session holds for the stream.
    /// @return True if any backbone family among them holds the whole stream (see [#isWhole]).
    public static boolean anyWhole(final Collection<StreamSweep> sweeps) {
        if (sweeps == null) {
            return false;
        }
        final Map<String, List<StreamSweep>> families = sweeps.stream()
                .filter(sweep -> sweep.getBackboneKey() != null && sweep.getCaptureParts() != null)
                .collect(Collectors.groupingBy(StreamSweep::getBackboneKey));
        return families.keySet().stream()
                .anyMatch(key -> of(sweeps, key).isWhole());
    }

    /// @return True if no range of this family has been launched.
    public boolean isEmpty() {
        return ranges.isEmpty();
    }

    /// @return The family's ranges, ordered by first part.
    public List<StreamSweep> ranges() {
        return ranges;
    }

    /// @return The first part of the lowest range, i.e. the lowest part captured or being captured, or -1 if
    /// there are no ranges.
    public long lowestFirstPart() {
        return ranges.isEmpty()
                ? -1
                : ranges.getFirst().getCaptureParts().firstPart();
    }

    /// @param partIndex The part.
    /// @return The range the part belongs to, if any range of the family includes it.
    public Optional<StreamSweep> holding(final long partIndex) {
        return ranges.stream()
                .filter(sweep -> sweep.getCaptureParts().holds(partIndex))
                .findFirst();
    }

    /// @return True if the family holds the whole stream: it starts at part 0 and every range has finished
    /// without error. Only then is the family's extent the stream's.
    public boolean isWhole() {
        return !ranges.isEmpty()
               && lowestFirstPart() == 0
               && ranges.stream().allMatch(StreamSweep::isSuccessfullyCaptured);
    }

    /// Have all the parts before `partIndex` been captured?
    ///
    /// This is what decides whether a record at the start of a part can be the stream's first record, e.g.
    /// whether a running count started from zero there is exact. With no ranges at all the stream was not
    /// captured in ranges, so there is nothing missing to report and the answer is true.
    ///
    /// @param partIndex The part.
    /// @return True if the family starts at part 0 and every range below the part has either finished
    /// without error or also includes the part (so it captured the earlier parts before reaching it).
    public boolean lowerPartsHeld(final long partIndex) {
        if (ranges.isEmpty()) {
            return true;
        }
        if (lowestFirstPart() != 0) {
            return false;
        }
        return ranges.stream()
                .filter(sweep -> sweep.getCaptureParts().firstPart() < partIndex)
                .allMatch(sweep -> sweep.getCaptureParts().holds(partIndex) || sweep.isSuccessfullyCaptured());
    }

    /// The range a new backbone starting at a part should capture: from that part up to the part before the
    /// next range starts, or to the end of the stream if no range starts after it. This is what keeps the
    /// family's ranges from overlapping.
    ///
    /// @param firstPart The part to start at, which no range may already include.
    /// @return The range to capture.
    public CapturePartRange rangeFrom(final long firstPart) {
        if (holding(firstPart).isPresent()) {
            throw new IllegalArgumentException("Part " + firstPart + " is already in a range of " + this);
        }
        return ranges.stream()
                .map(sweep -> sweep.getCaptureParts().firstPart())
                .filter(first -> first > firstPart)
                .findFirst()
                .map(nextFirst -> new CapturePartRange(firstPart, nextFirst - 1))
                .orElseGet(() -> CapturePartRange.fromPart(firstPart));
    }

    /// @param partIndex The part to prefer.
    /// @return The range holding the part if it is still capturing, else any range still capturing.
    public Optional<StreamSweep> runningPreferring(final long partIndex) {
        final Optional<StreamSweep> holding = holding(partIndex)
                .filter(sweep -> !sweep.hasEnded());
        if (holding.isPresent()) {
            return holding;
        }
        return ranges.stream()
                .filter(sweep -> !sweep.hasEnded())
                .findFirst();
    }

    /// @param signature A fingerprint signature.
    /// @return True if every range was captured under that signature.
    public boolean allCapturedUnder(final String signature) {
        return ranges.stream()
                .allMatch(sweep -> sweep.getFingerprints() != null
                                   && Objects.equals(sweep.getFingerprints().getSignature(), signature));
    }

    @Override
    public String toString() {
        return ranges.stream()
                .map(sweep -> sweep.getCaptureParts().toString())
                .collect(Collectors.joining(", ", "BackboneRanges{", "}"));
    }
}
