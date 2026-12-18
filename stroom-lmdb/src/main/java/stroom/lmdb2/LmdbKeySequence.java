/*
 * Copyright 2025 Crown Copyright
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

package stroom.lmdb2;

import stroom.lmdb.LmdbIteration;
import stroom.lmdb.segment.Segments;
import stroom.lmdb.serde.UnsignedBytesInstances;
import stroom.util.concurrent.ThreadUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import org.lmdbjava.CursorIterable;
import org.lmdbjava.CursorIterable.KeyVal;
import org.lmdbjava.Dbi;
import org.lmdbjava.KeyRange;
import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentAllocator;
import java.util.Iterator;
import java.util.function.Function;
import java.util.function.Predicate;

/// Finds and deletes values stored under a hash key, where values whose hashes clash are stored under
/// the hash followed by an unsigned big-endian sequence number of 1 to 8 bytes.
public class LmdbKeySequence {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(LmdbKeySequence.class);

    /// Looks for a value under a hash key and the keys that extend it with a sequence number.
    ///
    /// @param dbi            The database.
    /// @param writeTxn       The write transaction to read in.
    /// @param rowKey         The hash key.
    /// @param rowValue       The value, for logging.
    /// @param matchPredicate Tests whether a stored value is the one sought.
    /// @param matchConsumer  Receives the key found, or the next free sequence number if there is
    ///                       none. A found key may be LMDB's own memory, which is valid only until
    ///                       the next put or delete.
    /// @param <R>            The type of the result.
    /// @return What the match consumer returns.
    public <R> R find(final Dbi dbi,
                      final Txn writeTxn,
                      final MemorySegment rowKey,
                      final MemorySegment rowValue,
                      final Predicate<MemorySegment> matchPredicate,
                      final Function<Match, R> matchConsumer) {
        long nextNo = 0;

        // Just try to find without a cursor.
        final MemorySegment value = dbi.get(writeTxn, rowKey);
        if (value != null) {
            nextNo = 1;
            if (matchPredicate.test(value)) {
                // Found our value, job done
                LOGGER.debug(() -> LogUtil.message("Found row directly {}", Segments.info(rowValue)));
                return matchConsumer.apply(new Match(rowKey, null));
            }
        }

        // Look forward from the provided row key across all subsequent sequence numbers.
        // Iterate over all entries with the same hash. Will only be one unless
        // we get a hash clash. Have to use a cursor as entries can be deleted, thus leaving
        // gaps in the seq numbers.
        final int hashLength = Math.toIntExact(rowKey.byteSize());
        try (final CursorIterable iterable = dbi.iterate(writeTxn, KeyRange.prefix(rowKey))) {
            for (final KeyVal entry : iterable) {
                ThreadUtil.checkInterrupt();
                final MemorySegment key = entry.key();
                final MemorySegment val = entry.val();

                // See if the value is the same as ours
                if (matchPredicate.test(val)) {
                    // Found our value, job done
                    LOGGER.debug(() -> LogUtil.message("Found row with cursor {}", Segments.info(val)));
                    return matchConsumer.apply(new Match(key, null));
                }

                final long seqNo = extractSequenceNumber(key, hashLength);
                LOGGER.debug(() -> LogUtil.message("Same hash different value, sequenceNo: {}, key {}, val {}",
                        seqNo,
                        Segments.info(key),
                        Segments.info(val)));

                // Figure out the next sequence number.
                if (seqNo >= nextNo) {
                    nextNo = seqNo + 1;
                }
            }

            return matchConsumer.apply(new Match(null, nextNo));
        }
    }

    /// Deletes the first entry under a hash key, or the keys that extend it, whose value matches.
    ///
    /// @param dbi                 The database.
    /// @param writeTxn            The write transaction.
    /// @param rowKey              The hash key.
    /// @param valueMatchPredicate Tests whether a stored value is the one to delete.
    public void delete(final Dbi dbi,
                       final Txn writeTxn,
                       final MemorySegment rowKey,
                       final Predicate<MemorySegment> valueMatchPredicate) {
        // Iterate forward from the key onwards until we find a match to delete.
        try (final CursorIterable iterable = dbi.iterate(writeTxn, KeyRange.prefix(rowKey))) {
            // Iterate over all entries with the same hash. Will only be one unless
            // we get a hash clash. Have to use a cursor as entries can be deleted, thus leaving
            // gaps in the seq numbers.
            final Iterator<KeyVal> iterator = LmdbIteration.iterator(iterable);
            while (iterator.hasNext()) {
                final KeyVal cursorKeyVal = iterator.next();

                // See if the value is the same as ours
                if (valueMatchPredicate.test(cursorKeyVal.val())) {
                    // Found our value, delete it
                    LOGGER.debug(() -> LogUtil.message("Deleting via iterator {}",
                            Segments.info(cursorKeyVal.key())));
                    iterator.remove();
                    return;
                }
            }
        }
    }

    /// Reads the sequence number that follows the hash in a key.
    ///
    /// @param key    The key.
    /// @param offset The length of the hash, where the sequence number starts.
    /// @return The sequence number, or 0 if the key has none.
    public long extractSequenceNumber(final MemorySegment key, final int offset) {
        final int len = Math.toIntExact(key.byteSize() - offset);
        if (len == 0) {
            return 0;
        }
        return Segments.getUnsigned(key, offset, len);
    }

    /// Makes a key from the hash at the start of a key and a sequence number, in as few bytes as
    /// the number needs.
    ///
    /// @param key            The key whose first `offset` bytes are the hash.
    /// @param offset         The length of the hash.
    /// @param sequenceNumber The sequence number, not negative.
    /// @param allocator      Where to put the new key.
    /// @return The new key.
    public MemorySegment addSequenceNumber(final MemorySegment key,
                                           final int offset,
                                           final long sequenceNumber,
                                           final SegmentAllocator allocator) {
        final int length = UnsignedBytesInstances.forValue(sequenceNumber).length();
        final MemorySegment sequenceKey = allocator.allocate(offset + length);
        MemorySegment.copy(key, 0, sequenceKey, 0, offset);
        Segments.putUnsigned(sequenceKey, offset, length, sequenceNumber);
        return sequenceKey;
    }

    /// The result of [#find].
    ///
    /// @param foundKey           The key of the matching value, or null if there is none.
    /// @param nextSequenceNumber The next free sequence number, if no value matched.
    public record Match(MemorySegment foundKey, Long nextSequenceNumber) {

    }
}
