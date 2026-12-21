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

package stroom.lmdb.segment;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;

/// Native memory for the keys and values a transaction writes or looks up, which LMDB needs only
/// until each call returns. A transaction wrapper opens one with its transaction and closes it with
/// it.
///
/// Memory comes from a confined [Arena], so using it from another thread, or after [#close()],
/// throws. Within that, allocation is from a reusable region in [Frame]s: open one with
/// [#frame()] in a try-with-resources block around each put or lookup, and everything allocated in
/// it is reused once it closes. Frames nest, so a range's keys can stay in an outer frame while
/// lookups inside the range use inner ones, and must close in the order they opened. Nothing checks
/// a segment kept after its frame closes: its memory will be reused, so copy anything needed for
/// longer.
///
/// The region grows when a frame needs more than is left; the old one stays allocated until the
/// scratch closes, so memory is bounded by about twice the most any one set of open frames used.
public final class Scratch implements AutoCloseable {

    /// The size of the first region, enough for most keys and values without growing.
    public static final long DEFAULT_REGION_BYTES = 64 * 1024;

    private final Arena arena;
    private MemorySegment region;
    private long top;
    private int depth;

    /// A scratch with a region of [#DEFAULT_REGION_BYTES].
    public Scratch() {
        this(DEFAULT_REGION_BYTES);
    }

    /// @param regionBytes The size of the first region.
    public Scratch(final long regionBytes) {
        if (regionBytes <= 0) {
            throw new IllegalArgumentException("regionBytes must be positive, not " + regionBytes);
        }
        this.arena = Arena.ofConfined();
        this.region = arena.allocate(regionBytes, Long.BYTES);
    }

    /// Opens a frame to allocate from. Close it, in a try-with-resources block, to reuse its memory.
    ///
    /// @return The frame.
    public Frame frame() {
        checkOpen();
        depth++;
        return new Frame(depth, region, top);
    }

    /// @return How many frames are open.
    public int openFrames() {
        return depth;
    }

    /// @return The size of the current region.
    public long regionBytes() {
        return region.byteSize();
    }

    /// Frees all the scratch's memory. Any frame still open is closed with it.
    @Override
    public void close() {
        depth = 0;
        arena.close();
    }

    private MemorySegment allocate(final long byteSize, final long byteAlignment) {
        long start = align(top, byteAlignment);
        if (start + byteSize > region.byteSize()) {
            // Earlier allocations in open frames keep the old region alive; new ones go in a larger one.
            region = arena.allocate(Math.max(region.byteSize() * 2, byteSize + byteAlignment), Long.BYTES);
            start = align(0, byteAlignment);
        }
        top = start + byteSize;
        return region.asSlice(start, byteSize);
    }

    private void closeFrame(final Frame frame) {
        if (frame.depth != depth) {
            throw new IllegalStateException("Scratch frames must close in the order they opened: closing frame "
                                            + frame.depth + " with " + depth + " open");
        }
        depth--;
        if (frame.region == region) {
            top = frame.top;
        } else if (depth == 0) {
            // The region grew in this frame and no frame is left, so all of the new one is free.
            top = 0;
        }
    }

    private void checkOpen() {
        if (!arena.scope().isAlive()) {
            throw new IllegalStateException("Scratch is closed");
        }
    }

    private static long align(final long offset, final long alignment) {
        return (offset + alignment - 1) & -alignment;
    }

    /// Memory from a [Scratch], reused once the frame closes.
    public final class Frame implements SegmentAllocator, AutoCloseable {

        private final int depth;
        private final MemorySegment region;
        private final long top;
        private boolean open = true;

        private Frame(final int depth, final MemorySegment region, final long top) {
            this.depth = depth;
            this.region = region;
            this.top = top;
        }

        @Override
        public MemorySegment allocate(final long byteSize, final long byteAlignment) {
            if (!open) {
                throw new IllegalStateException("Scratch frame is closed");
            }
            if (Scratch.this.depth != depth) {
                throw new IllegalStateException("Only the innermost scratch frame can allocate");
            }
            if (byteSize < 0 || byteAlignment <= 0 || Long.bitCount(byteAlignment) != 1) {
                throw new IllegalArgumentException("Bad size " + byteSize + " or alignment " + byteAlignment);
            }
            checkOpen();
            return Scratch.this.allocate(byteSize, byteAlignment);
        }

        /// @param byteSize How many bytes the writer allocates at first.
        /// @return A writer whose memory comes from this frame.
        public SegmentWriter writer(final long byteSize) {
            return new SegmentWriter(this, byteSize);
        }

        @Override
        public void close() {
            if (open) {
                open = false;
                if (arena.scope().isAlive()) {
                    closeFrame(this);
                }
            }
        }
    }
}
