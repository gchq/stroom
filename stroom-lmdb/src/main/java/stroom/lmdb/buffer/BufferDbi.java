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

import org.lmdbjava.Cursor;
import org.lmdbjava.Dbi;
import org.lmdbjava.EntryConsumer;
import org.lmdbjava.PutFlagSet;
import org.lmdbjava.Stat;
import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.stream.Stream;

/// lmdbjava's [Dbi], taking and returning [ByteBuffer]s, with the same method names. Keys and values
/// passed in are their buffers' remaining bytes. Buffers returned point into LMDB's memory map, are
/// read-only and are valid until the transaction ends. Nothing is copied either way (see
/// [LmdbBuffers]).
///
/// [#dbi()] gives the lmdbjava database underneath, for code that works with [MemorySegment]s.
public final class BufferDbi {

    private final Dbi dbi;

    /// @param dbi The lmdbjava database.
    public BufferDbi(final Dbi dbi) {
        this.dbi = Objects.requireNonNull(dbi);
    }

    /// @return The lmdbjava database.
    public Dbi dbi() {
        return dbi;
    }

    /// @return The database's name, or null for the unnamed database.
    public byte[] name() {
        return dbi.name();
    }

    /// @param txn The transaction.
    /// @param key The key.
    /// @return The key's value, or null if there is none.
    public ByteBuffer get(final Txn txn, final ByteBuffer key) {
        return LmdbBuffers.buffer(dbi.get(txn, LmdbBuffers.segment(key)));
    }

    /// Puts an entry in its own write transaction.
    ///
    /// @param key The key.
    /// @param val The value.
    public void put(final ByteBuffer key, final ByteBuffer val) {
        dbi.put(LmdbBuffers.segment(key), LmdbBuffers.segment(val));
    }

    /// @param txn The write transaction.
    /// @param key The key.
    /// @param val The value.
    /// @return True, as there are no flags to stop the put.
    public boolean put(final Txn txn, final ByteBuffer key, final ByteBuffer val) {
        return dbi.put(txn, LmdbBuffers.segment(key), LmdbBuffers.segment(val));
    }

    /// @param txn   The write transaction.
    /// @param key   The key.
    /// @param val   The value.
    /// @param flags The put flags, a [PutFlagSet] or a single [org.lmdbjava.PutFlags], or null.
    /// @return False if `MDB_NOOVERWRITE` or `MDB_NODUPDATA` stopped the put, else true.
    public boolean put(final Txn txn, final ByteBuffer key, final ByteBuffer val, final PutFlagSet flags) {
        return dbi.put(txn, LmdbBuffers.segment(key), LmdbBuffers.segment(val), flags);
    }

    /// Reserves space for a value, for the caller to write it.
    ///
    /// @param txn   The write transaction.
    /// @param key   The key.
    /// @param size  The value's size.
    /// @param flags The put flags, or null.
    /// @return A writable buffer of the value's space, valid until the transaction ends.
    public ByteBuffer reserve(final Txn txn, final ByteBuffer key, final int size, final PutFlagSet flags) {
        return LmdbBuffers.buffer(dbi.reserve(txn, LmdbBuffers.segment(key), size, flags));
    }

    /// Deletes a key in its own write transaction.
    ///
    /// @param key The key.
    /// @return Whether the key was found.
    public boolean delete(final ByteBuffer key) {
        return dbi.delete(LmdbBuffers.segment(key));
    }

    /// @param txn The write transaction.
    /// @param key The key.
    /// @return Whether the key was found.
    public boolean delete(final Txn txn, final ByteBuffer key) {
        return dbi.delete(txn, LmdbBuffers.segment(key));
    }

    /// @param txn The write transaction.
    /// @param key The key.
    /// @param val The value, for a database with duplicates, or null for every value.
    /// @return Whether the entry was found.
    public boolean delete(final Txn txn, final ByteBuffer key, final ByteBuffer val) {
        return dbi.delete(txn, LmdbBuffers.segment(key), val == null
                ? null
                : LmdbBuffers.segment(val));
    }

    /// @param txn The transaction.
    /// @return Every entry, first to last. Close it to close its cursor.
    public BufferCursorIterable iterate(final Txn txn) {
        return new BufferCursorIterable(dbi.iterate(txn));
    }

    /// @param txn   The transaction.
    /// @param range The range.
    /// @return The entries in the range. Close it to close its cursor.
    public BufferCursorIterable iterate(final Txn txn, final BufferKeyRange range) {
        return new BufferCursorIterable(dbi.iterate(txn, range.keyRange()));
    }

    /// Passes every entry, first to last, to the consumer. The buffers are only valid during the
    /// call.
    ///
    /// @param txn      The transaction.
    /// @param consumer Receives each key and value.
    public void forEach(final Txn txn, final BiConsumer<ByteBuffer, ByteBuffer> consumer) {
        forEach(txn, BufferKeyRange.all(), consumer);
    }

    /// Passes each entry in the range to the consumer. The buffers are only valid during the call.
    ///
    /// @param txn      The transaction.
    /// @param range    The range.
    /// @param consumer Receives each key and value.
    public void forEach(final Txn txn,
                        final BufferKeyRange range,
                        final BiConsumer<ByteBuffer, ByteBuffer> consumer) {
        Objects.requireNonNull(consumer);
        dbi.forEach(txn, range.keyRange(), (EntryConsumer) (key, val) ->
                consumer.accept(key.asByteBuffer(), val.asByteBuffer()));
    }

    /// @param txn The transaction.
    /// @return Every entry, first to last. Close it to close its cursor.
    public Stream<BufferKeyVal> stream(final Txn txn) {
        return stream(txn, BufferKeyRange.all());
    }

    /// @param txn   The transaction.
    /// @param range The range.
    /// @return The entries in the range. Close it to close its cursor.
    public Stream<BufferKeyVal> stream(final Txn txn, final BufferKeyRange range) {
        return dbi.stream(txn, range.keyRange())
                .map(keyVal -> new BufferKeyVal(keyVal.key(), keyVal.val()));
    }

    /// @param txn The transaction.
    /// @return A cursor on the database, for the caller to close.
    public Cursor openCursor(final Txn txn) {
        return dbi.openCursor(txn);
    }

    /// @param txn The transaction.
    /// @return The database's statistics.
    public Stat stat(final Txn txn) {
        return dbi.stat(txn);
    }

    /// Deletes every entry, keeping the database.
    ///
    /// @param txn The write transaction.
    public void drop(final Txn txn) {
        dbi.drop(txn);
    }

    /// @param txn    The write transaction.
    /// @param delete Whether to delete the database as well as its entries.
    public void drop(final Txn txn, final boolean delete) {
        dbi.drop(txn, delete);
    }

    /// Closes the database handle.
    public void close() {
        dbi.close();
    }

    @Override
    public String toString() {
        return dbi.toString();
    }
}
