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

package stroom.lmdb.buffer;

import org.lmdbjava.KeyRange;

import java.nio.ByteBuffer;

/// lmdbjava's [KeyRange], built from [ByteBuffer]s. Each key is taken as its buffer's remaining
/// bytes when it is given to the builder (see [LmdbBuffers#segment(ByteBuffer)]): the range shares
/// the buffer's memory, so the buffer must not be reused until the range has been read.
public final class BufferKeyRange {

    private static final BufferKeyRange ALL = new BufferKeyRange(KeyRange.all());
    private static final BufferKeyRange ALL_BACKWARD = new BufferKeyRange(KeyRange.allBackward());

    private final KeyRange keyRange;

    private BufferKeyRange(final KeyRange keyRange) {
        this.keyRange = keyRange;
    }

    /// @return Every key, first to last.
    public static BufferKeyRange all() {
        return ALL;
    }

    /// @return Every key, last to first.
    public static BufferKeyRange allBackward() {
        return ALL_BACKWARD;
    }

    /// @param prefix The prefix, not null.
    /// @return Every key starting with the prefix, first to last.
    public static BufferKeyRange prefix(final ByteBuffer prefix) {
        return new BufferKeyRange(KeyRange.prefix(LmdbBuffers.segment(prefix)));
    }

    /// @param prefix The prefix, not null.
    /// @return Every key starting with the prefix, last to first.
    public static BufferKeyRange prefixBackward(final ByteBuffer prefix) {
        return new BufferKeyRange(KeyRange.prefixBackward(LmdbBuffers.segment(prefix)));
    }

    /// @param keyRange An lmdbjava range.
    /// @return The same range, for methods that take a [BufferKeyRange].
    public static BufferKeyRange of(final KeyRange keyRange) {
        return new BufferKeyRange(keyRange);
    }

    /// @return A builder for a range with a start, a stop or both, or a prefix.
    public static Builder builder() {
        return new Builder(KeyRange.builder());
    }

    /// @return The lmdbjava range.
    public KeyRange keyRange() {
        return keyRange;
    }

    @Override
    public String toString() {
        return keyRange.toString();
    }

    /// As [KeyRange.Builder], taking [ByteBuffer]s.
    public static final class Builder {

        private final KeyRange.Builder builder;

        private Builder(final KeyRange.Builder builder) {
            this.builder = builder;
        }

        /// @return This builder, for a range read last to first.
        public Builder reverse() {
            builder.reverse();
            return this;
        }

        /// @param reverse Whether to read the range last to first.
        /// @return This builder.
        public Builder reverse(final boolean reverse) {
            builder.reverse(reverse);
            return this;
        }

        /// @param start The first key, included.
        /// @return A range builder.
        public RangeBuilder startInclusive(final ByteBuffer start) {
            return new RangeBuilder(builder.startInclusive(LmdbBuffers.segment(start)));
        }

        /// @param start The key before the first, not included.
        /// @return A range builder.
        public RangeBuilder startExclusive(final ByteBuffer start) {
            return new RangeBuilder(builder.startExclusive(LmdbBuffers.segment(start)));
        }

        /// @param start     The start key.
        /// @param inclusive Whether the start key is included.
        /// @return A range builder.
        public RangeBuilder start(final ByteBuffer start, final boolean inclusive) {
            return new RangeBuilder(builder.start(LmdbBuffers.segment(start), inclusive));
        }

        /// @param stop The last key, included.
        /// @return A range builder.
        public RangeBuilder stopInclusive(final ByteBuffer stop) {
            return new RangeBuilder(builder.stopInclusive(LmdbBuffers.segment(stop)));
        }

        /// @param stop The key after the last, not included.
        /// @return A range builder.
        public RangeBuilder stopExclusive(final ByteBuffer stop) {
            return new RangeBuilder(builder.stopExclusive(LmdbBuffers.segment(stop)));
        }

        /// @param stop      The stop key.
        /// @param inclusive Whether the stop key is included.
        /// @return A range builder.
        public RangeBuilder stop(final ByteBuffer stop, final boolean inclusive) {
            return new RangeBuilder(builder.stop(LmdbBuffers.segment(stop), inclusive));
        }

        /// @param prefix The prefix every key starts with.
        /// @return A prefix range builder.
        public PrefixBuilder prefix(final ByteBuffer prefix) {
            return new PrefixBuilder(builder.prefix(LmdbBuffers.segment(prefix)));
        }

        /// @return The range of every key, in the order chosen.
        public BufferKeyRange build() {
            return new BufferKeyRange(builder.build());
        }
    }

    /// As [KeyRange.RangeBuilder], taking [ByteBuffer]s.
    public static final class RangeBuilder {

        private final KeyRange.RangeBuilder builder;

        private RangeBuilder(final KeyRange.RangeBuilder builder) {
            this.builder = builder;
        }

        /// @return This builder, for a range read last to first.
        public RangeBuilder reverse() {
            builder.reverse();
            return this;
        }

        /// @param reverse Whether to read the range last to first.
        /// @return This builder.
        public RangeBuilder reverse(final boolean reverse) {
            builder.reverse(reverse);
            return this;
        }

        /// @param start The first key, included.
        /// @return This builder.
        public RangeBuilder startInclusive(final ByteBuffer start) {
            builder.startInclusive(LmdbBuffers.segment(start));
            return this;
        }

        /// @param start The key before the first, not included.
        /// @return This builder.
        public RangeBuilder startExclusive(final ByteBuffer start) {
            builder.startExclusive(LmdbBuffers.segment(start));
            return this;
        }

        /// @param start     The start key.
        /// @param inclusive Whether the start key is included.
        /// @return This builder.
        public RangeBuilder start(final ByteBuffer start, final boolean inclusive) {
            builder.start(LmdbBuffers.segment(start), inclusive);
            return this;
        }

        /// @param stop The last key, included.
        /// @return This builder.
        public RangeBuilder stopInclusive(final ByteBuffer stop) {
            builder.stopInclusive(LmdbBuffers.segment(stop));
            return this;
        }

        /// @param stop The key after the last, not included.
        /// @return This builder.
        public RangeBuilder stopExclusive(final ByteBuffer stop) {
            builder.stopExclusive(LmdbBuffers.segment(stop));
            return this;
        }

        /// @param stop      The stop key.
        /// @param inclusive Whether the stop key is included.
        /// @return This builder.
        public RangeBuilder stop(final ByteBuffer stop, final boolean inclusive) {
            builder.stop(LmdbBuffers.segment(stop), inclusive);
            return this;
        }

        /// @param entries How many entries to compare with the stop key before ending the range by key
        ///                address, or 0 never to.
        /// @return This builder.
        public RangeBuilder addressThreshold(final int entries) {
            builder.addressThreshold(entries);
            return this;
        }

        /// @return The range.
        public BufferKeyRange build() {
            return new BufferKeyRange(builder.build());
        }
    }

    /// As [KeyRange.PrefixBuilder].
    public static final class PrefixBuilder {

        private final KeyRange.PrefixBuilder builder;

        private PrefixBuilder(final KeyRange.PrefixBuilder builder) {
            this.builder = builder;
        }

        /// @return This builder, for a range read last to first.
        public PrefixBuilder reverse() {
            builder.reverse();
            return this;
        }

        /// @param reverse Whether to read the range last to first.
        /// @return This builder.
        public PrefixBuilder reverse(final boolean reverse) {
            builder.reverse(reverse);
            return this;
        }

        /// @param entries How many entries to test for the prefix before ending the range by key
        ///                address, or 0 never to.
        /// @return This builder.
        public PrefixBuilder addressThreshold(final int entries) {
            builder.addressThreshold(entries);
            return this;
        }

        /// @return The range.
        public BufferKeyRange build() {
            return new BufferKeyRange(builder.build());
        }
    }
}
