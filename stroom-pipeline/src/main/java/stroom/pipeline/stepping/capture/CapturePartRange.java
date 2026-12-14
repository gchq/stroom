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

/// The parts of a stream a capture from source runs over, inclusive at both ends.
///
/// A backbone no longer has to start at part 0: it starts at the part the step is about and captures the
/// parts after it, and a part before it is captured by a further range when a step needs it. The parts of
/// a stream are independent as far as a backbone is concerned - each is a separate `startStream`/`endStream`
/// for the elements at and above the record boundary, with its own record numbering - so a range starting
/// at part N captures part N exactly as a capture from part 0 would.
///
/// @param firstPart The first part captured.
/// @param lastPart  The last part captured, or [#TO_STREAM_END] to capture to the end of the stream.
public record CapturePartRange(long firstPart, long lastPart) {

    /// The `lastPart` of a range that runs to the end of the stream, however many parts it has.
    public static final long TO_STREAM_END = Long.MAX_VALUE;

    /// Every part of the stream - what a capture from source covered before ranges existed.
    public static final CapturePartRange WHOLE_STREAM = new CapturePartRange(0, TO_STREAM_END);

    public CapturePartRange {
        if (firstPart < 0) {
            throw new IllegalArgumentException("firstPart must not be negative: " + firstPart);
        }
        if (lastPart < firstPart) {
            throw new IllegalArgumentException(
                    "lastPart " + lastPart + " must not be before firstPart " + firstPart);
        }
    }

    /// A range from a part to the end of the stream.
    ///
    /// @param firstPart The first part to capture.
    /// @return The range.
    public static CapturePartRange fromPart(final long firstPart) {
        return new CapturePartRange(firstPart, TO_STREAM_END);
    }

    /// @param partIndex The part to test.
    /// @return True if this range includes the part.
    public boolean holds(final long partIndex) {
        return partIndex >= firstPart && partIndex <= lastPart;
    }

    /// @return True if this range runs to the end of the stream.
    public boolean isToStreamEnd() {
        return lastPart == TO_STREAM_END;
    }

    @Override
    public String toString() {
        return "[" + firstPart + ".." + (isToStreamEnd() ? "end" : String.valueOf(lastPart)) + "]";
    }
}
