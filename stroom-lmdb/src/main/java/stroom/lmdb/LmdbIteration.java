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

package stroom.lmdb;

import stroom.lmdb.buffer.BufferCursorIterable;
import stroom.lmdb.buffer.BufferDbi;
import stroom.lmdb.buffer.BufferKeyRange;
import stroom.lmdb.buffer.BufferKeyVal;
import stroom.util.concurrent.ThreadUtil;

import org.lmdbjava.CursorIterable;
import org.lmdbjava.CursorIterable.KeyVal;
import org.lmdbjava.Dbi;
import org.lmdbjava.EntryConsumer;
import org.lmdbjava.KeyRange;
import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.util.Iterator;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.stream.Stream;

/// Iterates over a range of an LMDB database as lmdbjava's [Dbi#forEach(Txn, KeyRange, EntryConsumer)]
/// and [Dbi#stream(Txn, KeyRange)] do, but checks for thread interruption before each entry.
///
/// lmdbjava does not check for interruption, so a long scan would otherwise run to the end after
/// its thread was interrupted. Code that loops over [Dbi#iterate(Txn, KeyRange)] itself should call
/// [ThreadUtil#checkInterrupt()] at the top of its loop body instead.
public final class LmdbIteration {

    private LmdbIteration() {
        // Static methods only.
    }

    /// Passes each entry in the range to the consumer, in range order.
    ///
    /// The key and value buffers are only valid during the call to the consumer.
    ///
    /// @param txn      The transaction to read in.
    /// @param dbi      The database to read.
    /// @param range    The range of keys to read, e.g. [KeyRange#all()].
    /// @param consumer Receives each key and value.
    /// @throws stroom.util.concurrent.UncheckedInterruptedException If the thread is interrupted
    ///                                                              before an entry. The cursor is closed.
    public static void forEach(final Txn txn,
                               final BufferDbi dbi,
                               final BufferKeyRange range,
                               final BiConsumer<ByteBuffer, ByteBuffer> consumer) {
        Objects.requireNonNull(consumer);
        dbi.forEach(txn, range, (key, val) -> {
            ThreadUtil.checkInterrupt();
            consumer.accept(key, val);
        });
    }

    /// Passes each entry in the range to the consumer, in range order.
    ///
    /// The key and value segments are LMDB's own memory: they are valid until the transaction ends
    /// or, in a write transaction, until the next put or delete.
    ///
    /// @param txn      The transaction to read in.
    /// @param dbi      The database to read.
    /// @param range    The range of keys to read, e.g. [KeyRange#all()].
    /// @param consumer Receives each key and value.
    /// @throws stroom.util.concurrent.UncheckedInterruptedException If the thread is interrupted
    ///                                                              before an entry. The cursor is closed.
    public static void forEach(final Txn txn,
                               final Dbi dbi,
                               final KeyRange range,
                               final BiConsumer<MemorySegment, MemorySegment> consumer) {
        Objects.requireNonNull(consumer);
        dbi.forEach(txn, range, (EntryConsumer) (key, val) -> {
            ThreadUtil.checkInterrupt();
            consumer.accept(key, val);
        });
    }

    /// Streams the entries in the range, in range order.
    ///
    /// The stream holds a cursor, so it must be closed, e.g. with try-with-resources, and closed
    /// before the transaction ends. Each [KeyVal] is reused for the next entry, so copy anything that
    /// must outlive the current stream element.
    ///
    /// @param txn   The transaction to read in.
    /// @param dbi   The database to read.
    /// @param range The range of keys to read, e.g. [KeyRange#all()].
    /// @return The entries. Reading an entry throws
    /// [stroom.util.concurrent.UncheckedInterruptedException] if the thread has been interrupted.
    public static Stream<KeyVal> stream(final Txn txn,
                                        final Dbi dbi,
                                        final KeyRange range) {
        return dbi.stream(txn, range)
                .peek(keyVal -> ThreadUtil.checkInterrupt());
    }

    /// An iterator over a [CursorIterable] whose [Iterator#hasNext()] checks for thread
    /// interruption first. For code that hands an iterator on rather than looping itself.
    ///
    /// [Iterator#remove()] deletes the entry [Iterator#next()] last returned, as lmdbjava's does.
    ///
    /// @param iterable The open iterable to read. Closing it is the caller's job.
    /// @return The iterator. Its [Iterator#hasNext()] throws
    /// [stroom.util.concurrent.UncheckedInterruptedException] if the thread has been interrupted.
    public static Iterator<KeyVal> iterator(final CursorIterable iterable) {
        final Iterator<KeyVal> iterator = iterable.iterator();
        return new Iterator<>() {
            @Override
            public boolean hasNext() {
                ThreadUtil.checkInterrupt();
                return iterator.hasNext();
            }

            @Override
            public KeyVal next() {
                return iterator.next();
            }

            @Override
            public void remove() {
                iterator.remove();
            }
        };
    }

    /// Streams the entries in the range, in range order.
    ///
    /// The stream holds a cursor, so it must be closed, e.g. with try-with-resources, and closed
    /// before the transaction ends. Each [KeyVal] is reused for the next entry, so copy anything that
    /// must outlive the current stream element.
    ///
    /// @param txn   The transaction to read in.
    /// @param dbi   The database to read.
    /// @param range The range of keys to read, e.g. [KeyRange#all()].
    /// @return The entries. Reading an entry throws
    /// [stroom.util.concurrent.UncheckedInterruptedException] if the thread has been interrupted.
    public static Stream<BufferKeyVal> stream(final Txn txn,
                                              final BufferDbi dbi,
                                              final BufferKeyRange range) {
        return dbi.stream(txn, range)
                .peek(keyVal -> ThreadUtil.checkInterrupt());
    }

    /// An iterator over a [CursorIterable] whose [Iterator#hasNext()] checks for thread
    /// interruption first. For code that hands an iterator on rather than looping itself.
    ///
    /// [Iterator#remove()] deletes the entry [Iterator#next()] last returned, as lmdbjava's does.
    ///
    /// @param iterable The open iterable to read. Closing it is the caller's job.
    /// @return The iterator. Its [Iterator#hasNext()] throws
    /// [stroom.util.concurrent.UncheckedInterruptedException] if the thread has been interrupted.
    public static Iterator<BufferKeyVal> iterator(final BufferCursorIterable iterable) {
        final Iterator<BufferKeyVal> iterator = iterable.iterator();
        return new Iterator<>() {
            @Override
            public boolean hasNext() {
                ThreadUtil.checkInterrupt();
                return iterator.hasNext();
            }

            @Override
            public BufferKeyVal next() {
                return iterator.next();
            }

            @Override
            public void remove() {
                iterator.remove();
            }
        };
    }
}
