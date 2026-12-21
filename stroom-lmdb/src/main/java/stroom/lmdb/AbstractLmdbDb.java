/*
 * Copyright 2018 Crown Copyright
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

import stroom.lmdb.segment.Scratch;
import stroom.lmdb.segment.SegmentSerde;
import stroom.lmdb.segment.Segments;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import com.google.common.base.Preconditions;
import org.lmdbjava.Cursor;
import org.lmdbjava.CursorIterable;
import org.lmdbjava.CursorIterable.KeyVal;
import org.lmdbjava.Dbi;
import org.lmdbjava.DbiFlagSet;
import org.lmdbjava.DbiFlags;
import org.lmdbjava.GetOp;
import org.lmdbjava.KeyRange;
import org.lmdbjava.PutFlagSet;
import org.lmdbjava.PutFlags;

import java.lang.foreign.MemorySegment;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Optional;
import java.util.SequencedMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/// An LMDB database whose keys and values are converted by [SegmentSerde]s, with helpers to work with
/// it above the level of raw bytes.
///
/// Keys and values to write or look up are serialised into the transaction's [Scratch], in a frame
/// that closes when the call returns. Segments LMDB returns, from a get or an iteration, belong to
/// LMDB: read them only inside the transaction, and inside an iteration only until the next entry.
/// Copy, or deserialise, anything needed for longer. Reads are checked, so a segment used after its
/// transaction ends throws rather than reading freed or remapped memory.
///
/// Do not open a transaction while inside one, e.g. by calling [#get(Object)] inside a read
/// transaction.
///
/// See [here](https://github.com/lmdbjava/lmdbjava/issues/119) for tips on improving performance,
/// and [the LMDBJava wiki](https://github.com/lmdbjava/lmdbjava/wiki) for usage recommendations.
///
/// @param <K> The class of the database keys
/// @param <V> The class of the database values
public abstract class AbstractLmdbDb<K, V>
        implements LmdbDb {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(AbstractLmdbDb.class);
    private static final PutFlagSet NO_OVERWRITE = PutFlags.MDB_NOOVERWRITE;
    private static final PutFlagSet NO_OVERWRITE_AND_APPEND = PutFlagSet.of(
            PutFlags.MDB_NOOVERWRITE,
            PutFlags.MDB_APPEND);

    private final SegmentSerde<K> keySerde;
    private final SegmentSerde<V> valueSerde;
    private final String dbName;
    private final Dbi lmdbDbi;
    private final LmdbEnv lmdbEnvironment;
    private final int maxKeySize;

    /// Opens the DB, creating it if it doesn't exist.
    ///
    /// @param lmdbEnvironment The LMDB environment to add this DB to.
    /// @param keySerde        The [SegmentSerde] to use for the keys.
    /// @param valueSerde      The [SegmentSerde] to use for the values.
    /// @param dbName          The name of the database.
    public AbstractLmdbDb(final LmdbEnv lmdbEnvironment,
                          final SegmentSerde<K> keySerde,
                          final SegmentSerde<V> valueSerde,
                          final String dbName) {
        this(lmdbEnvironment, keySerde, valueSerde, dbName, DbiFlags.MDB_CREATE);
    }

    /// Opens the DB with the supplied flags.
    ///
    /// @param lmdbEnvironment The LMDB environment to add this DB to.
    /// @param keySerde        The [SegmentSerde] to use for the keys.
    /// @param valueSerde      The [SegmentSerde] to use for the values.
    /// @param dbName          The name of the database.
    /// @param dbiFlags        The dbi flags to use when initialising the DB.
    public AbstractLmdbDb(final LmdbEnv lmdbEnvironment,
                          final SegmentSerde<K> keySerde,
                          final SegmentSerde<V> valueSerde,
                          final String dbName,
                          final DbiFlagSet dbiFlags) {
        this.keySerde = Objects.requireNonNull(keySerde);
        this.valueSerde = Objects.requireNonNull(valueSerde);
        this.dbName = dbName;
        this.lmdbEnvironment = lmdbEnvironment;
        this.lmdbDbi = lmdbEnvironment.openDbi(dbName, dbiFlags);
        this.maxKeySize = lmdbEnvironment.getMaxKeySize();
    }

    @Override
    public String getDbName() {
        return dbName;
    }

    /// @return The lmdbjava database.
    public Dbi getLmdbDbi() {
        return lmdbDbi;
    }

    /// @return The environment the database is in.
    public LmdbEnv getLmdbEnvironment() {
        return lmdbEnvironment;
    }

    /// @return The [SegmentSerde] for this database's keys.
    public SegmentSerde<K> getKeySerde() {
        return keySerde;
    }

    /// @return The [SegmentSerde] for this database's values.
    public SegmentSerde<V> getValueSerde() {
        return valueSerde;
    }

    /// @param txn The transaction.
    /// @param key The key.
    /// @return The deserialised value for the key, if there is one.
    public Optional<V> get(final LmdbTxn txn, final K key) {
        try (final Scratch.Frame frame = txn.frame()) {
            return getAsBytes(txn, serializeKey(frame, key))
                    .map(this::deserializeValue);
        } catch (final RuntimeException e) {
            throw new RuntimeException(LogUtil.message("Error getting key {}", key), e);
        }
    }

    /// Gets the value in a new read transaction. Fails if called inside a transaction.
    ///
    /// @param key The key.
    /// @return The deserialised value for the key, if there is one.
    public Optional<V> get(final K key) {
        return lmdbEnvironment.getWithReadTxn(txn ->
                get(txn, key));
    }

    /// @param txn The transaction.
    /// @param key The key.
    /// @return The bytes of the value for the key, if there is one. They belong to LMDB, so read them
    /// only inside the transaction.
    public Optional<MemorySegment> getAsBytes(final LmdbTxn txn, final K key) {
        try (final Scratch.Frame frame = txn.frame()) {
            return getAsBytes(txn, serializeKey(frame, key));
        }
    }

    /// @param txn      The transaction.
    /// @param keyBytes The key's bytes.
    /// @return The bytes of the value for the key, if there is one. They belong to LMDB, so read them
    /// only inside the transaction.
    public Optional<MemorySegment> getAsBytes(final LmdbTxn txn, final MemorySegment keyBytes) {
        try {
            final MemorySegment valueBytes = lmdbDbi.get(txn.txn(), keyBytes);
            if (LOGGER.isTraceEnabled()) {
                LOGGER.trace("Get returned value [{}] for key [{}]",
                        Segments.info(valueBytes),
                        Segments.info(keyBytes));
            }
            return Optional.ofNullable(valueBytes);
        } catch (final RuntimeException e) {
            throw new RuntimeException(LogUtil.message("Error getting value for key [{}]",
                    Segments.info(keyBytes)), e);
        }
    }

    /// Streams all entries in the key range, deserialised, in the range's order.
    ///
    /// @param txn            The transaction.
    /// @param keyRange       The keys to visit.
    /// @param streamFunction Maps the stream to a result. The stream is closed afterwards.
    /// @param <T>            The type of the result.
    /// @return The result of the stream function.
    public <T> T streamEntries(final LmdbTxn txn,
                               final KeyRange keyRange,
                               final Function<Stream<Entry<K, V>>, T> streamFunction) {

        return streamEntriesAsBytes(txn, keyRange, entryStream ->
                streamFunction.apply(entryStream.map(this::deserializeKeyVal)));
    }

    /// @param txn      The transaction.
    /// @param keyRange The keys to visit.
    /// @return All entries in the key range, deserialised, in the range's order.
    public SequencedMap<K, V> asSequencedMap(final LmdbTxn txn,
                                             final KeyRange keyRange) {
        return streamEntries(txn, keyRange, stream -> stream
                .collect(Collectors.toMap(
                        Entry::getKey,
                        Entry::getValue,
                        (o, o2) -> o, // Merge shouldn't be an issue as the db is essentially a map
                        LinkedHashMap::new)));
    }

    /// Finds the first entry in the key range whose key matches. Deserialises every key it passes,
    /// so it is not efficient; values are deserialised only for the match.
    ///
    /// @param txn          The transaction.
    /// @param keyRange     The keys to search.
    /// @param keyPredicate Tests each deserialised key.
    /// @return The first matching entry, if any.
    public Optional<Entry<K, V>> findFirstMatchingKey(final LmdbTxn txn,
                                                      final KeyRange keyRange,
                                                      final Predicate<K> keyPredicate) {

        return streamEntriesAsBytes(txn, keyRange, entryStream ->
                entryStream
                        .map(keyVal -> Map.entry(deserializeKey(keyVal.key()), keyVal.val()))
                        .filter(entry -> keyPredicate.test(entry.getKey()))
                        .map(entry -> Map.entry(entry.getKey(), deserializeValue(entry.getValue())))
                        .findFirst());
    }

    /// Finds the first entry in the key range whose key bytes match. Only the match is deserialised.
    ///
    /// @param txn          The transaction.
    /// @param keyRange     The keys to search.
    /// @param keyPredicate Tests each key's bytes, which are only valid during the call.
    /// @return The first matching entry, if any.
    public Optional<Entry<K, V>> findFirstMatchingKeyBytes(final LmdbTxn txn,
                                                           final KeyRange keyRange,
                                                           final Predicate<MemorySegment> keyPredicate) {

        return streamEntriesAsBytes(txn, keyRange, entryStream ->
                entryStream
                        .filter(keyVal -> keyPredicate.test(keyVal.key()))
                        .map(this::deserializeKeyVal)
                        .findFirst());
    }

    /// Streams the raw entries in the key range, in the range's order.
    ///
    /// @param txn            The transaction.
    /// @param keyRange       The keys to visit.
    /// @param streamFunction Maps the stream to a result. Each [KeyVal] is the same instance, holding
    ///                       only the current entry, so use or copy it before the next.
    /// @param <T>            The type of the result.
    /// @return The result of the stream function.
    public <T> T streamEntriesAsBytes(final LmdbTxn txn,
                                      final KeyRange keyRange,
                                      final Function<Stream<KeyVal>, T> streamFunction) {

        try (final Stream<KeyVal> stream = lmdbDbi.stream(txn.txn(), keyRange)) {
            return streamFunction.apply(stream);
        }
    }

    /// Passes each entry in the key range, deserialised, to the consumer.
    ///
    /// @param txn                   The transaction.
    /// @param keyRange              The keys to visit.
    /// @param keyValueTupleConsumer Receives each entry.
    public void forEachEntry(final LmdbTxn txn,
                             final KeyRange keyRange,
                             final Consumer<Entry<K, V>> keyValueTupleConsumer) {

        forEachEntryAsBytes(txn, keyRange, (key, val) ->
                keyValueTupleConsumer.accept(Map.entry(deserializeKey(key), deserializeValue(val))));
    }

    /// Passes every entry, deserialised, to the consumer, in key order.
    ///
    /// @param txn                   The transaction.
    /// @param keyValueTupleConsumer Receives each entry.
    public void forEachEntry(final LmdbTxn txn,
                             final Consumer<Entry<K, V>> keyValueTupleConsumer) {
        forEachEntry(txn, KeyRange.all(), keyValueTupleConsumer);
    }

    /// Passes the raw bytes of each entry in the key range, in the range's order, to the consumer.
    ///
    /// @param txn           The transaction to read in.
    /// @param keyRange      The keys to visit.
    /// @param entryConsumer Receives each key and value. They belong to LMDB and are only valid
    ///                      during the call, so copy them to keep them.
    public void forEachEntryAsBytes(final LmdbTxn txn,
                                    final KeyRange keyRange,
                                    final BiConsumer<MemorySegment, MemorySegment> entryConsumer) {
        lmdbDbi.forEach(txn.txn(), keyRange, keyVal -> entryConsumer.accept(keyVal.key(), keyVal.val()));
    }

    /// Passes the raw bytes of every entry, in key order, to the consumer.
    ///
    /// @param txn           The transaction to read in.
    /// @param entryConsumer Receives each key and value. They belong to LMDB and are only valid
    ///                      during the call, so copy them to keep them.
    public void forEachEntryAsBytes(final LmdbTxn txn,
                                    final BiConsumer<MemorySegment, MemorySegment> entryConsumer) {
        forEachEntryAsBytes(txn, KeyRange.all(), entryConsumer);
    }

    /// Checks for the key in a new read transaction. Fails if called inside a transaction.
    ///
    /// @param key The key.
    /// @return True if any entry exists with the key.
    public boolean exists(final K key) {
        return lmdbEnvironment.getWithReadTxn(txn ->
                exists(txn, key));
    }

    /// @param txn The transaction.
    /// @param key The key.
    /// @return True if any entry exists with the key.
    public boolean exists(final LmdbTxn txn, final K key) {
        try (final Scratch.Frame frame = txn.frame()) {
            return exists(txn, serializeKey(frame, key));
        }
    }

    /// Scans entries, last first, until a key matches, deserialising each key as it goes, so it is
    /// not for big databases. For keys that cannot be tested without deserialising, e.g. those of
    /// variable width.
    ///
    /// @param txn          The transaction.
    /// @param keyPredicate Tests each deserialised key.
    /// @return True if any key matches.
    public boolean exists(final LmdbTxn txn, final Predicate<K> keyPredicate) {
        Objects.requireNonNull(keyPredicate);
        try (final CursorIterable iterable = lmdbDbi.iterate(txn.txn(), KeyRange.allBackward())) {
            for (final KeyVal keyVal : iterable) {
                if (keyPredicate.test(deserializeKey(keyVal.key()))) {
                    return true;
                }
            }
        }
        return false;
    }

    /// @param txn      The transaction.
    /// @param keyBytes The key's bytes.
    /// @return True if any entry exists with the key.
    public boolean exists(final LmdbTxn txn, final MemorySegment keyBytes) {
        return lmdbDbi.get(txn.txn(), keyBytes) != null;
    }

    /// Maps the value for the key in a new read transaction. Fails if called inside a transaction.
    ///
    /// @param key         The key, which must exist.
    /// @param valueMapper Maps the deserialised value.
    /// @param <T>         The type of the result.
    /// @return The mapped value.
    public <T> T mapValue(final K key, final Function<V, T> valueMapper) {
        return lmdbEnvironment.getWithReadTxn(txn ->
                valueMapper.apply(getExisting(txn, key)));
    }

    /// Passes the value for the key, in a new read transaction, to the consumer. Fails if called
    /// inside a transaction.
    ///
    /// @param key           The key, which must exist.
    /// @param valueConsumer Receives the deserialised value.
    public void consumeValue(final K key, final Consumer<V> valueConsumer) {
        lmdbEnvironment.doWithReadTxn(txn ->
                valueConsumer.accept(getExisting(txn, key)));
    }

    /// Puts the entry, as [#put(LmdbTxn, Object, Object, boolean, boolean)] without appending.
    ///
    /// @param writeTxn          The write transaction.
    /// @param key               The key.
    /// @param value             The value.
    /// @param overwriteExisting Whether to replace an existing entry with the same key.
    /// @return What happened.
    public PutOutcome put(final LmdbTxn writeTxn,
                          final K key,
                          final V value,
                          final boolean overwriteExisting) {
        return put(writeTxn, key, value, overwriteExisting, false);
    }

    /// Puts the entry.
    ///
    /// @param writeTxn          The write transaction.
    /// @param key               The key.
    /// @param value             The value.
    /// @param overwriteExisting If true it will overwrite an existing entry with the same key. If
    ///                          false will not do anything if an existing entry exists. If the
    ///                          database has [DbiFlags#MDB_DUPSORT] set then you need to set this to
    ///                          true to put multiple values for the same key.
    /// @param isAppending       Set this to true if you are sure the key is going on the end of the
    ///                          DB. Speeds up the put. If the key turns out not to be after the last
    ///                          key it is treated as a normal put, just without the speed up.
    /// @return What happened.
    public PutOutcome put(final LmdbTxn writeTxn,
                          final K key,
                          final V value,
                          final boolean overwriteExisting,
                          final boolean isAppending) {
        try (final Scratch.Frame frame = writeTxn.frame()) {
            return put(
                    writeTxn,
                    serializeKey(frame, key),
                    serializeValue(frame, value),
                    overwriteExisting,
                    isAppending);
        } catch (final RuntimeException e) {
            throw new RuntimeException(LogUtil.message("Error putting key {}, value {}", key, value), e);
        }
    }

    /// Puts the entry in a new write transaction. Fails if called inside a transaction.
    ///
    /// @param key               The key.
    /// @param value             The value.
    /// @param overwriteExisting Whether to replace an existing entry with the same key.
    /// @return What happened.
    public PutOutcome put(final K key,
                          final V value,
                          final boolean overwriteExisting) {
        return put(key, value, overwriteExisting, false);
    }

    /// Puts the entry in a new write transaction. Fails if called inside a transaction.
    ///
    /// @param key               The key.
    /// @param value             The value.
    /// @param overwriteExisting Whether to replace an existing entry with the same key.
    /// @param isAppending       Whether the key is known to go after every other.
    /// @return What happened.
    public PutOutcome put(final K key,
                          final V value,
                          final boolean overwriteExisting,
                          final boolean isAppending) {
        return lmdbEnvironment.getWithWriteTxn(writeTxn ->
                put(writeTxn, key, value, overwriteExisting, isAppending));
    }

    /// Puts the entry's bytes, without appending.
    ///
    /// @param writeTxn          The write transaction.
    /// @param keyBytes          The key's bytes.
    /// @param valueBytes        The value's bytes.
    /// @param overwriteExisting Whether to replace an existing entry with the same key.
    /// @return What happened.
    public PutOutcome put(final LmdbTxn writeTxn,
                          final MemorySegment keyBytes,
                          final MemorySegment valueBytes,
                          final boolean overwriteExisting) {
        return put(writeTxn, keyBytes, valueBytes, overwriteExisting, false);
    }

    /// Puts the entry's bytes.
    ///
    /// @param writeTxn          The write transaction.
    /// @param keyBytes          The key's bytes.
    /// @param valueBytes        The value's bytes.
    /// @param overwriteExisting Whether to replace an existing entry with the same key.
    /// @param isAppending       Whether the key is known to go after every other.
    /// @return What happened.
    public PutOutcome put(final LmdbTxn writeTxn,
                          final MemorySegment keyBytes,
                          final MemorySegment valueBytes,
                          final boolean overwriteExisting,
                          final boolean isAppending) {
        try {
            // First try with nooverwrite flag so the put will fail if the key exists
            // For use cases with heavy updates to existing entries this two-step put is not ideal,
            // we would need some kind of flag to indicate if we care about what was there before or not.
            // If we know the puts are in key order then using MDB_APPEND speeds up the puts a lot.
            final PutFlagSet initialPutFlags = isAppending
                    ? NO_OVERWRITE_AND_APPEND
                    : NO_OVERWRITE;
            boolean didPutSucceed = lmdbDbi.put(writeTxn.txn(), keyBytes, valueBytes, initialPutFlags);

            if (!didPutSucceed && isAppending) {
                // LMDB refuses an MDB_APPEND put of a key that is not after the last key in the
                // DB with the same result as for an existing key, so we can't tell which it was.
                // Try again without MDB_APPEND so a key that is merely out of order is still put.
                LOGGER.debug("Append put refused, retrying without MDB_APPEND");
                didPutSucceed = lmdbDbi.put(writeTxn.txn(), keyBytes, valueBytes, NO_OVERWRITE);
            }

            final PutOutcome putOutcome;
            if (didPutSucceed) {
                putOutcome = PutOutcome.newEntry();
            } else if (overwriteExisting) {
                // Already have an entry for this key, so try again without the no-overwrite flag.
                // Can't use MDB_APPEND here as we know there is an existing value, which would make lmdb barf
                putOutcome = lmdbDbi.put(writeTxn.txn(), keyBytes, valueBytes)
                        ? PutOutcome.replacedEntry()
                        : PutOutcome.failed();
            } else {
                putOutcome = PutOutcome.failed();
            }

            if (LOGGER.isTraceEnabled()) {
                LOGGER.trace("PutOutcome {} for key [{}], value [{}]",
                        putOutcome,
                        Segments.info(keyBytes),
                        Segments.info(valueBytes));
            }
            return putOutcome;
        } catch (final RuntimeException e) {
            throw new RuntimeException(LogUtil.message("Error putting key {}, value {}",
                    Segments.info(keyBytes), Segments.info(valueBytes)), e);
        }
    }

    /// Puts all the entries, replacing any with the same keys, in a new write transaction. Fails if
    /// called inside a transaction.
    ///
    /// @param entries The entries.
    public void putAll(final Map<K, V> entries) {
        lmdbEnvironment.doWithWriteTxn(writeTxn ->
                entries.forEach((key, value) -> {
                    try (final Scratch.Frame frame = writeTxn.frame()) {
                        lmdbDbi.put(writeTxn.txn(), serializeKey(frame, key), serializeValue(frame, value));
                    } catch (final RuntimeException e) {
                        throw new RuntimeException(LogUtil.message("Error putting key {}, value {}", key, value), e);
                    }
                }));
    }

    /// Updates the value for the key in place of deserialising and serialising all of it: the
    /// consumer is given a writable copy of the current value to change, which is put only if it
    /// differs. The value's size does not change.
    ///
    /// @param writeTxn      The write transaction.
    /// @param key           The key, which must exist.
    /// @param valueConsumer Changes the copy of the value.
    public void updateValue(final LmdbTxn writeTxn,
                            final K key,
                            final Consumer<MemorySegment> valueConsumer) {

        try (final Scratch.Frame frame = writeTxn.frame()) {
            updateValue(writeTxn, serializeKey(frame, key), valueConsumer);
        }
    }

    /// Updates the value for the key in place of deserialising and serialising all of it: the
    /// consumer is given a writable copy of the current value to change, which is put only if it
    /// differs. The value's size does not change.
    ///
    /// @param writeTxn      The write transaction.
    /// @param keyBytes      The key's bytes, which must exist.
    /// @param valueConsumer Changes the copy of the value.
    public void updateValue(final LmdbTxn writeTxn,
                            final MemorySegment keyBytes,
                            final Consumer<MemorySegment> valueConsumer) {
        Preconditions.checkArgument(!writeTxn.isReadOnly());

        try (final Cursor cursor = lmdbDbi.openCursor(writeTxn.txn());
                final Scratch.Frame frame = writeTxn.frame()) {

            if (!cursor.get(keyBytes, GetOp.MDB_SET_KEY)) {
                throw new RuntimeException(LogUtil.message(
                        "Expecting to find entry for {}", Segments.info(keyBytes)));
            }
            final MemorySegment currentValue = cursor.val();

            // We run LMDB in its default mode of read only mmaps so we cannot mutate the value in
            // place. Instead we copy it, let the consumer change the copy and put that.
            final MemorySegment newValue = frame.allocate(currentValue.byteSize());
            MemorySegment.copy(currentValue, 0, newValue, 0, currentValue.byteSize());

            valueConsumer.accept(newValue);

            // Only put if the value has changed
            if (currentValue.mismatch(newValue) != -1) {
                cursor.put(cursor.key(), newValue, PutFlags.MDB_CURRENT);
            } else {
                LOGGER.trace("put call skipped as values are the same");
            }
        }
    }

    /// Updates the value for the key, as [#updateValue(LmdbTxn, Object, Consumer)], in a new write
    /// transaction. Fails if called inside a transaction.
    ///
    /// @param key           The key, which must exist.
    /// @param valueConsumer Changes the copy of the value.
    public void updateValue(final K key, final Consumer<MemorySegment> valueConsumer) {
        lmdbEnvironment.doWithWriteTxn(writeTxn ->
                updateValue(writeTxn, key, valueConsumer));
    }

    /// Deletes the entry in a new write transaction. Fails if called inside a transaction.
    ///
    /// @param key The key.
    /// @return True if the entry was found and deleted.
    public boolean delete(final K key) {
        return lmdbEnvironment.getWithWriteTxn(writeTxn ->
                delete(writeTxn, key));
    }

    /// @param writeTxn The write transaction.
    /// @param key      The key.
    /// @return True if the entry was found and deleted.
    public boolean delete(final LmdbTxn writeTxn, final K key) {
        try (final Scratch.Frame frame = writeTxn.frame()) {
            final boolean result = lmdbDbi.delete(writeTxn.txn(), serializeKey(frame, key));
            LOGGER.trace("delete({}) returned {}", key, result);
            return result;
        } catch (final RuntimeException e) {
            throw new RuntimeException(LogUtil.message("Error deleting key {}", key), e);
        }
    }

    /// Deletes the entry in a new write transaction. Fails if called inside a transaction.
    ///
    /// @param keyBytes The key's bytes.
    /// @return True if the entry was found and deleted.
    public boolean delete(final MemorySegment keyBytes) {
        return lmdbEnvironment.getWithWriteTxn(writeTxn ->
                delete(writeTxn, keyBytes));
    }

    /// @param writeTxn The write transaction.
    /// @param keyBytes The key's bytes.
    /// @return True if the entry was found and deleted.
    public boolean delete(final LmdbTxn writeTxn, final MemorySegment keyBytes) {
        try {
            final boolean result = lmdbDbi.delete(writeTxn.txn(), keyBytes);
            if (LOGGER.isTraceEnabled()) {
                LOGGER.trace("delete(txn, {}) returned {}", Segments.info(keyBytes), result);
            }
            return result;
        } catch (final RuntimeException e) {
            throw new RuntimeException(LogUtil.message("Error deleting key {}",
                    Segments.info(keyBytes)), e);
        }
    }

    /// Drops all data in the database, in a new write transaction.
    public void drop() {
        lmdbEnvironment.doWithWriteTxn(this::drop);
    }

    /// Drops all data in the database.
    ///
    /// @param writeTxn The write transaction.
    public void drop(final LmdbTxn writeTxn) {
        LOGGER.debug("Dropping all data in database {}", dbName);
        lmdbDbi.drop(writeTxn.txn());
    }

    /// Deletes the entries in a new write transaction. Fails if called inside a transaction.
    ///
    /// @param keys The keys.
    public void deleteAll(final Collection<K> keys) {
        lmdbEnvironment.doWithWriteTxn(writeTxn ->
                keys.forEach(key -> delete(writeTxn, key)));
    }

    @Override
    public Map<String, String> getDbInfo() {
        return lmdbEnvironment.getDbInfo(lmdbDbi);
    }

    @Override
    public long getEntryCount(final LmdbTxn txn) {
        return lmdbDbi.stat(txn.txn()).entries();
    }

    @Override
    public long getEntryCount() {
        return lmdbEnvironment.getWithReadTxn(this::getEntryCount);
    }

    /// Dumps the contents of this database using the key and value serdes. Only for small databases,
    /// in tests.
    @Override
    public void logDatabaseContents(final LmdbTxn txn, final Consumer<String> logEntryConsumer) {
        LmdbUtils.logDatabaseContents(
                lmdbEnvironment,
                lmdbDbi,
                txn,
                keyBytes -> deserializeKey(keyBytes).toString(),
                valueBytes -> deserializeValue(valueBytes).toString(),
                logEntryConsumer);
    }

    @Override
    public void logDatabaseContents(final LmdbTxn txn) {
        logRawDatabaseContents(txn, LOGGER::debug);
    }

    /// Dumps all entries in the database to a single logger entry with one line per database entry,
    /// deserialised and converted with `toString()`, in key order. Only for small databases, in
    /// tests.
    @Override
    public void logDatabaseContents(final Consumer<String> logEntryConsumer) {
        LmdbUtils.logDatabaseContents(
                lmdbEnvironment,
                lmdbDbi,
                keyBytes -> deserializeKey(keyBytes).toString(),
                valueBytes -> deserializeValue(valueBytes).toString(),
                logEntryConsumer);
    }

    @Override
    public void logDatabaseContents() {
        logDatabaseContents(LOGGER::info);
    }

    @Override
    public void logRawDatabaseContents(final LmdbTxn txn, final Consumer<String> logEntryConsumer) {
        LmdbUtils.logRawDatabaseContents(
                lmdbEnvironment,
                lmdbDbi,
                txn,
                logEntryConsumer);
    }

    @Override
    public void logRawDatabaseContents(final LmdbTxn txn) {
        logRawDatabaseContents(txn, LOGGER::info);
    }

    /// Dumps all entries in the database to a single logger entry with one line per database entry,
    /// as hex, in key order. Only for small databases, in tests.
    @Override
    public void logRawDatabaseContents(final Consumer<String> logEntryConsumer) {
        LmdbUtils.logRawDatabaseContents(
                lmdbEnvironment,
                lmdbDbi,
                logEntryConsumer);
    }

    @Override
    public void logRawDatabaseContents() {
        logRawDatabaseContents(LOGGER::info);
    }

    /// @param keyBytes The key's bytes.
    /// @return The key.
    public K deserializeKey(final MemorySegment keyBytes) {
        try {
            return keySerde.read(keyBytes);
        } catch (final RuntimeException e) {
            throw new RuntimeException(LogUtil.message("Error de-serialising key [{}]: {}",
                    Segments.info(keyBytes), e.getMessage()), e);
        }
    }

    /// @param valueBytes The value's bytes.
    /// @return The value.
    public V deserializeValue(final MemorySegment valueBytes) {
        try {
            return valueSerde.read(valueBytes);
        } catch (final RuntimeException e) {
            throw new RuntimeException(LogUtil.message("Error de-serialising value [{}]: {}",
                    Segments.info(valueBytes), e.getMessage()), e);
        }
    }

    /// @param keyVal An entry from an iteration.
    /// @return The entry, deserialised.
    public Entry<K, V> deserializeKeyVal(final KeyVal keyVal) {
        return Map.entry(deserializeKey(keyVal.key()), deserializeValue(keyVal.val()));
    }

    /// @param frame Where the bytes go.
    /// @param key   The key.
    /// @return The key's bytes.
    public MemorySegment serializeKey(final Scratch.Frame frame, final K key) {
        final MemorySegment keyBytes;
        try {
            keyBytes = keySerde.write(frame, key);
        } catch (final RuntimeException e) {
            throw new RuntimeException(LogUtil.message("Error serialising key [{}]: {}",
                    key, e.getMessage()), e);
        }
        if (keyBytes.byteSize() > maxKeySize) {
            throw new RuntimeException(LogUtil.message(
                    "The serialised form of key {} is {} bytes, more than LMDB's maximum of {}",
                    key, keyBytes.byteSize(), maxKeySize));
        }
        return keyBytes;
    }

    /// @param frame Where the bytes go.
    /// @param value The value.
    /// @return The value's bytes.
    public MemorySegment serializeValue(final Scratch.Frame frame, final V value) {
        try {
            return valueSerde.write(frame, value);
        } catch (final RuntimeException e) {
            throw new RuntimeException(LogUtil.message("Error serialising value [{}]: {}",
                    value, e.getMessage()), e);
        }
    }

    /// @param txn The transaction.
    /// @return An iteration over every entry, to close after use.
    public CursorIterable iterate(final LmdbTxn txn) {
        return lmdbDbi.iterate(txn.txn());
    }

    /// @param txn   The transaction.
    /// @param range The keys to visit.
    /// @return An iteration over the range, to close after use.
    public CursorIterable iterate(final LmdbTxn txn, final KeyRange range) {
        return lmdbDbi.iterate(txn.txn(), range);
    }

    private V getExisting(final LmdbTxn txn, final K key) {
        return get(txn, key).orElseThrow(() ->
                new RuntimeException(LogUtil.message("No value found for key {}", key)));
    }
}
