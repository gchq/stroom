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

import org.junit.jupiter.api.Test;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestScratch {

    @Test
    void testClosedFrameMemoryIsReused() {
        try (final Scratch scratch = new Scratch(1024)) {
            final long first;
            try (final Scratch.Frame frame = scratch.frame()) {
                first = frame.allocate(100).address();
            }
            try (final Scratch.Frame frame = scratch.frame()) {
                assertThat(frame.allocate(100).address())
                        .isEqualTo(first);
            }
        }
    }

    @Test
    void testNestedFramesKeepOuterAllocations() {
        try (final Scratch scratch = new Scratch(1024)) {
            try (final Scratch.Frame outer = scratch.frame()) {
                final MemorySegment kept = outer.allocate(8);
                kept.set(ValueLayout.JAVA_LONG_UNALIGNED, 0, 42L);

                for (int i = 0; i < 10; i++) {
                    try (final Scratch.Frame inner = scratch.frame()) {
                        inner.allocate(8).fill((byte) 0xFF);
                        assertThat(scratch.openFrames())
                                .isEqualTo(2);
                    }
                }

                assertThat(kept.get(ValueLayout.JAVA_LONG_UNALIGNED, 0))
                        .isEqualTo(42L);
                assertThat(scratch.openFrames())
                        .isEqualTo(1);
            }
            assertThat(scratch.openFrames())
                    .isZero();
        }
    }

    @Test
    void testOuterFrameCannotAllocateWhileInnerIsOpen() {
        try (final Scratch scratch = new Scratch(1024);
                final Scratch.Frame outer = scratch.frame();
                final Scratch.Frame ignored = scratch.frame()) {
            assertThatThrownBy(() -> outer.allocate(1))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("innermost");
        }
    }

    @Test
    void testFramesMustCloseInOrder() {
        try (final Scratch scratch = new Scratch(1024)) {
            final Scratch.Frame outer = scratch.frame();
            final Scratch.Frame inner = scratch.frame();

            assertThatThrownBy(outer::close)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("order");
            inner.close();
            // A closed frame cannot allocate, and closing it again does nothing
            inner.close();
            assertThatThrownBy(() -> inner.allocate(1))
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void testGrowsWhenRegionIsFull() {
        try (final Scratch scratch = new Scratch(64)) {
            try (final Scratch.Frame outer = scratch.frame()) {
                final MemorySegment small = outer.allocate(40);
                small.fill((byte) 1);
                try (final Scratch.Frame inner = scratch.frame()) {
                    final MemorySegment big = inner.allocate(1000);
                    big.fill((byte) 2);

                    assertThat(scratch.regionBytes())
                            .isGreaterThanOrEqualTo(1000);
                    // The earlier allocation is untouched by the growth
                    assertThat(small.toArray(ValueLayout.JAVA_BYTE))
                            .containsOnly(1);
                }
            }
            // With no frames open, the whole larger region is free again
            try (final Scratch.Frame frame = scratch.frame()) {
                final long start = frame.allocate(1).address();
                try (final Scratch.Frame next = scratch.frame()) {
                    assertThat(next.allocate(1).address())
                            .isEqualTo(start + 1);
                }
            }
        }
    }

    @Test
    void testAlignment() {
        try (final Scratch scratch = new Scratch(1024);
                final Scratch.Frame frame = scratch.frame()) {
            frame.allocate(3);
            assertThat(frame.allocate(8, 8).address() % 8)
                    .isZero();
            assertThatThrownBy(() -> frame.allocate(8, 3))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void testWriterUsesFrame() {
        try (final Scratch scratch = new Scratch(16);
                final Scratch.Frame frame = scratch.frame()) {
            final SegmentWriter writer = frame.writer(2);
            for (int i = 0; i < 100; i++) {
                writer.writeLong(i);
            }
            final SegmentReader reader = new SegmentReader(writer.toSegment());
            for (int i = 0; i < 100; i++) {
                assertThat(reader.readLong())
                        .isEqualTo(i);
            }
        }
    }

    @Test
    void testCloseFreesMemory() {
        final Scratch scratch = new Scratch(1024);
        final Scratch.Frame frame = scratch.frame();
        final MemorySegment segment = frame.allocate(8);
        scratch.close();

        assertThatThrownBy(() -> segment.get(ValueLayout.JAVA_BYTE, 0))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(scratch::frame)
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> frame.allocate(1))
                .isInstanceOf(IllegalStateException.class);
        // Closing the frame after the scratch does not throw
        frame.close();
    }

    @Test
    void testOtherThreadCannotUseMemory() {
        try (final Scratch scratch = new Scratch(1024);
                final Scratch.Frame frame = scratch.frame()) {
            final MemorySegment segment = frame.allocate(8);
            final AtomicReference<Throwable> thrown = new AtomicReference<>();
            CompletableFuture.runAsync(() -> {
                try {
                    segment.get(ValueLayout.JAVA_BYTE, 0);
                } catch (final Throwable t) {
                    thrown.set(t);
                }
            }).join();

            assertThat(thrown.get())
                    .isInstanceOf(WrongThreadException.class);
        }
    }

    @Test
    void testRejectsBadRegionSize() {
        assertThatThrownBy(() -> new Scratch(0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
