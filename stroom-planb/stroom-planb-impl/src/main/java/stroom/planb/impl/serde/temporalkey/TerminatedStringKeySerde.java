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

package stroom.planb.impl.serde.temporalkey;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.segment.Segments;
import stroom.planb.impl.dao.Db;
import stroom.planb.impl.dao.KeyLength;
import stroom.planb.impl.serde.keyprefix.KeyPrefix;
import stroom.planb.impl.serde.time.TimeSerde;
import stroom.planb.impl.serde.val.ValSerdeUtil;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValString;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

/// A string key stored as `bytes ‖ 0x00 ‖ time`.
///
/// **The terminator is what makes the encoding prefix-free**, and prefix-freeness is what lets
/// a reader seek to one key's answer rather than scanning the store. Without it the bytes of
/// `door1` are a prefix of those of `door10`, the two keys' entries interleave, and a
/// reader stepping past a key by jumping beyond `prefix‖0xFF…` jumps over the longer key
/// entirely — silently dropping it. Terminating every key removes that: no key's bytes can extend
/// another's, because every key ends in a byte no key may contain.
///
/// **Order is preserved.** `0x00` sorts below every other byte under LMDB's unsigned
/// comparator, so `door1` still sorts before `door10` exactly as the raw bytes would.
/// That is the advantage over a length prefix, which would be equally prefix-free but would sort
/// length-major and foreclose any future key-range scan.
///
/// **The one constraint is on key content:** a key may not contain an embedded `0x00`.
/// That is free for text arriving through a pipeline — XML cannot carry a NUL character — and is
/// rejected on write rather than silently corrupting the ordering.
///
/// Compare [LimitedStringKeySerde], which is the same encoding without the terminator.
public class TerminatedStringKeySerde implements TemporalKeySerde {

    /// Sorts below every other byte, so appending it preserves the raw byte ordering.
    private static final byte TERMINATOR = 0x00;

    private final TimeSerde timeSerde;
    private final int limit;

    public TerminatedStringKeySerde(final TimeSerde timeSerde) {
        this.timeSerde = timeSerde;
        // One byte of the key budget goes to the terminator.
        this.limit = Db.MAX_KEY_LENGTH - timeSerde.getSize() - 1;
    }

    @Override
    public TemporalKey read(final Txn txn, final MemorySegment segment) {
        // The time is at the end.
        final long timeOffset = segment.byteSize() - timeSerde.getSize();
        final Instant time = timeSerde.read(new SegmentReader(segment).offset(timeOffset));

        // Slice off the name, dropping the terminator that separates it from the time.
        final MemorySegment nameSlice = segment.asSlice(0, timeOffset - 1);

        final Val val = ValString.create(new SegmentReader(nameSlice).readUtf8Rest());
        return new TemporalKey(KeyPrefix.create(val), time);
    }

    @Override
    public void write(final Txn txn, final TemporalKey key, final Consumer<MemorySegment> consumer) {
        consumer.accept(toSegment(key));
    }

    @Override
    public <R> R toKeyForGet(final Txn txn,
                             final TemporalKey key,
                             final Function<Optional<MemorySegment>, R> function) {
        return function.apply(Optional.of(toSegment(key)));
    }

    private MemorySegment toSegment(final TemporalKey key) {
        final byte[] bytes = keyBytes(key);
        final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR,
                bytes.length + 1 + timeSerde.getSize());
        writer.writeBytes(bytes);
        writer.writeByte(TERMINATOR);
        timeSerde.write(writer, key.getTime());
        return writer.toSegment();
    }

    /// The key's bytes, checked for length and for the one thing the encoding cannot represent.
    ///
    /// An embedded `0x00` would make the key indistinguishable from a shorter key followed
    /// by its terminator, which is precisely the ambiguity the terminator exists to remove. Rejecting
    /// it here keeps the failure at the point of writing rather than as a key that cannot be read
    /// back.
    private byte[] keyBytes(final TemporalKey key) {
        final byte[] bytes = ValSerdeUtil.getBytes(key.getPrefix().getVal());
        KeyLength.check(bytes.length, limit);
        for (final byte b : bytes) {
            if (b == TERMINATOR) {
                throw new IllegalArgumentException(
                        "Key contains an embedded null byte, which a terminated string key cannot " +
                        "represent: " + key.getPrefix().getVal());
            }
        }
        return bytes;
    }
}
