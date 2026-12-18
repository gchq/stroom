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

package stroom.planb.impl.dao.temporalstate;

import stroom.entity.shared.ExpressionCriteria;
import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.segment.Segments;
import stroom.lmdb2.KV;
import stroom.planb.impl.dao.AbstractDb;
import stroom.planb.impl.dao.Count;
import stroom.planb.impl.dao.HashClashCommitRunnable;
import stroom.planb.impl.dao.KeyLengthException;
import stroom.planb.impl.dao.LmdbWriter;
import stroom.planb.impl.dao.PlanBEnv;
import stroom.planb.impl.dao.PlanBSearchHelper;
import stroom.planb.impl.dao.PlanBSearchHelper.Context;
import stroom.planb.impl.dao.PlanBSearchHelper.Converter;
import stroom.planb.impl.dao.PlanBSearchHelper.KeyLookup;
import stroom.planb.impl.dao.PlanBSearchHelper.LazyKV;
import stroom.planb.impl.dao.PlanBSearchHelper.LazyValues;
import stroom.planb.impl.dao.PlanBSearchHelper.ValuesExtractor;
import stroom.planb.impl.dao.SchemaInfo;
import stroom.planb.impl.dao.UsedLookupsRecorder;
import stroom.planb.impl.data.value.TemporalState;
import stroom.planb.impl.serde.keyprefix.KeyPrefix;
import stroom.planb.impl.serde.temporalkey.TemporalKey;
import stroom.planb.impl.serde.temporalkey.TemporalKeySerde;
import stroom.planb.impl.serde.temporalkey.TemporalKeySerdeFactory;
import stroom.planb.impl.serde.time.DayTimeSerde;
import stroom.planb.impl.serde.time.HourTimeSerde;
import stroom.planb.impl.serde.time.MillisecondTimeSerde;
import stroom.planb.impl.serde.time.MinuteTimeSerde;
import stroom.planb.impl.serde.time.NanoTimeSerde;
import stroom.planb.impl.serde.time.SecondTimeSerde;
import stroom.planb.impl.serde.time.TimeSerde;
import stroom.planb.impl.serde.valtime.ValTime;
import stroom.planb.impl.serde.valtime.ValTimeSerde;
import stroom.planb.impl.serde.valtime.ValTimeSerdeFactory;
import stroom.planb.shared.KeyType;
import stroom.planb.shared.PlanBDocument;
import stroom.planb.shared.TemporalPrecision;
import stroom.planb.shared.TemporalStateSettings;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionUtil;
import stroom.query.common.v2.ExpressionPredicateFactory;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDate;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValString;
import stroom.query.language.functions.Values;
import stroom.query.language.functions.ValuesConsumer;
import stroom.util.concurrent.ThreadUtil;
import stroom.util.io.FileUtil;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import org.lmdbjava.CursorIterable;
import org.lmdbjava.CursorIterable.KeyVal;
import org.lmdbjava.KeyRange;
import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;

public class TemporalStateDb extends AbstractDb<TemporalKey, Val> {

    private static final int CURRENT_SCHEMA_VERSION = 1;

    private final TimeSerde timeSerde;
    private final TemporalKeySerde keySerde;
    private final ValTimeSerde valueSerde;
    private final KeyType keyType;
    private final UsedLookupsRecorder keyRecorder;
    private final UsedLookupsRecorder valueRecorder;
    private final KeyLookup keyLookup;

    private TemporalStateDb(final PlanBEnv env,
                            final PlanBDocument doc,
                            final TemporalStateSettings settings,
                            final TimeSerde timeSerde,
                            final TemporalKeySerde keySerde,
                            final ValTimeSerde valueSerde,
                            final HashClashCommitRunnable hashClashCommitRunnable) {
        super(env,
                doc,
                settings.overwrite(),
                hashClashCommitRunnable,
                new SchemaInfo(
                        CURRENT_SCHEMA_VERSION,
                        JsonUtil.writeValueAsString(settings.getKeySchema()),
                        JsonUtil.writeValueAsString(settings.getValueSchema())));
        this.timeSerde = timeSerde;
        this.keySerde = keySerde;
        this.valueSerde = valueSerde;
        this.keyType = settings.getKeySchema().getKeyType();
        this.keyRecorder = keySerde.getUsedLookupsRecorder(env);
        this.valueRecorder = valueSerde.getUsedLookupsRecorder(env);
        this.keyLookup = switch (keyType) {
            // Only keys held as strings are made from the same string the search compares.
            case STRING, TERMINATED_STRING, VARIABLE, UID_LOOKUP, HASH_LOOKUP -> new StringKeyPrefixLookup(
                    keySerde,
                    timeSerde.getSize());
            default -> null;
        };
    }

    public static TemporalStateDb create(final Path path,
                                         final PlanBDocument doc,
                                         final boolean readOnly) {
        // Ensure all settings are non null.
        final TemporalStateSettings settings;
        if (doc.getSettings() instanceof final TemporalStateSettings temporalStateSettings) {
            settings = temporalStateSettings;
        } else {
            settings = new TemporalStateSettings.Builder().build();
        }

        final HashClashCommitRunnable hashClashCommitRunnable = new HashClashCommitRunnable();
        final PlanBEnv env = new PlanBEnv(path,
                settings.getMaxStoreSize(),
                20,
                readOnly,
                hashClashCommitRunnable);
        try {
            final TimeSerde timeSerde = createTimeSerde(settings.getKeySchema().getTemporalPrecision());
            final TemporalKeySerde keySerde = TemporalKeySerdeFactory.createKeySerde(
                    doc,
                    settings.getKeySchema().getKeyType(),
                    settings.getKeySchema().getHashLength(),
                    env,
                    timeSerde,
                    hashClashCommitRunnable);
            final ValTimeSerde valueSerde = ValTimeSerdeFactory.createValueSerde(
                    settings.getValueSchema().getStateValueType(),
                    settings.getValueSchema().getHashLength(),
                    env,
                    hashClashCommitRunnable);
            return new TemporalStateDb(
                    env,
                    doc,
                    settings,
                    timeSerde,
                    keySerde,
                    valueSerde,
                    hashClashCommitRunnable);
        } catch (final RuntimeException e) {
            // Close the env if we get any exceptions to prevent them staying open.
            try {
                env.close();
            } catch (final Exception e2) {
                LOGGER.debug(LogUtil.message("store={}, message={}", doc.getName(), e.getMessage()), e);
            }
            throw e;
        }
    }

    private static TimeSerde createTimeSerde(final TemporalPrecision temporalPrecision) {
        return switch (temporalPrecision) {
            case NANOSECOND -> new NanoTimeSerde();
            case MILLISECOND -> new MillisecondTimeSerde();
            case SECOND -> new SecondTimeSerde();
            case MINUTE -> new MinuteTimeSerde();
            case HOUR -> new HourTimeSerde();
            case DAY -> new DayTimeSerde();
        };
    }

    @Override
    public void insert(final LmdbWriter writer, final KV<TemporalKey, Val> kv) {
        final Txn writeTxn = writer.getWriteTxn();
        keySerde.write(writeTxn, kv.key(), keySegment ->
                valueSerde.write(writeTxn, new ValTime(kv.val(), Instant.now()), valueSegment ->
                        dbi.put(writeTxn, keySegment, valueSegment, putFlags)));
        writer.tryCommit();
    }

    @Override
    public void merge(final Path source) {
        env.write(writer -> {
            try (final TemporalStateDb sourceDb = TemporalStateDb.create(source, doc, true)) {
                // Validate that the source DB has the same schema.
                validateSchema(schemaInfo, sourceDb.getSchemaInfo());

                // Merge.
                sourceDb.env.read(readTxn -> {
                    sourceDb.iterate(readTxn, (key, val) -> {
                        if (sourceDb.keySerde.usesLookup(key) || sourceDb.valueSerde.usesLookup(val)) {
                            // We need to do a full read and merge.
                            final TemporalKey temporalKey = sourceDb.keySerde.read(readTxn, key);
                            final Val value = sourceDb.valueSerde.read(readTxn, val).val();
                            insert(writer, new TemporalState(temporalKey, value));
                        } else {
                            // Quick merge.
                            if (dbi.put(writer.getWriteTxn(), key, val, putFlags)) {
                                writer.tryCommit();
                            }
                        }
                    });
                    return null;
                });
            }
        });

        // Delete source now we have merged.
        FileUtil.deleteDir(source);
    }

    @Override
    public Val get(final TemporalKey key) {
        return env.read(readTxn -> keySerde.toKeyForGet(readTxn, key, optionalKeySegment ->
                optionalKeySegment.map(keySegment -> {
                    final MemorySegment valueSegment = dbi.get(readTxn, keySegment);
                    if (valueSegment == null) {
                        return null;
                    }
                    return NullSafe.get(valueSerde.read(readTxn, valueSegment), ValTime::val);
                }).orElse(null)));
    }

    @Override
    public void search(final ExpressionCriteria criteria,
                       final FieldIndex fieldIndex,
                       final DateTimeSettings dateTimeSettings,
                       final ExpressionPredicateFactory expressionPredicateFactory,
                       final ValuesConsumer consumer) {
        env.read(readTxn -> {
            final ValuesExtractor valuesExtractor = createValuesExtractor(
                    fieldIndex,
                    getKeyExtractionFunction(readTxn),
                    getValExtractionFunction(readTxn));
            PlanBSearchHelper.search(
                    readTxn,
                    criteria,
                    fieldIndex,
                    dateTimeSettings,
                    expressionPredicateFactory,
                    consumer,
                    valuesExtractor,
                    dbi,
                    keyLookup);
            return null;
        });
    }

    /// Emits the newest entry at or before `asAt` for each key, ignoring keys whose newest
    /// entry in scope predates `notBefore`.
    ///
    /// **The caller states the read it wants.** Nothing here is inferred from the shape of the
    /// expression: [#search] decides nothing, and this method is reached only by a caller that
    /// asked for a snapshot and supplied the instant to take it at. That is the whole point of it
    /// being separate — a read mode guessed from whether a time term happens to be `<` rather
    /// than `>` is a guess that silently changes what a query means.
    ///
    /// **Precondition: the store's key encoding must be prefix-free.** Advancing past a key
    /// jumps beyond `prefix + 0xFF...`, which is greater than every key sharing that prefix —
    /// but **also greater than every longer key beginning with those bytes**. Where keys can
    /// extend one another, as they can under `VARIABLE` or `STRING`, the longer key is
    /// skipped and silently never emitted. `KeyType.TERMINATED_STRING` exists to satisfy this;
    /// see `TerminatedStringKeySerde`. This class also serves stores with other encodings
    /// through [#search], so the precondition belongs to the caller, not to the store.
    ///
    /// **Why seek rather than scan.** Entries are stored under `prefix + time`, so LMDB's
    /// ordering groups every entry for one key together in ascending time order. A key's answer is
    /// found by seeking straight to `prefix + asAt` and stepping back, rather than by reading
    /// the key's whole history. The scan costs O(rows in the store); this costs O(keys × log n),
    /// and the rows in between are never deserialised — so cost stops growing with retention.
    ///
    /// Two details worth knowing. **A predicate makes it a short backward walk, not a single
    /// seek**, because the contract is the newest row that *satisfies* the expression; with
    /// no predicate, the common case, it is one step. And **a coarse `TemporalPrecision` does
    /// not affect the seek**, because stored times are truncated by the same serde that encodes
    /// `asAt` here — though note `notBefore` is compared against those truncated stored
    /// times without being truncated itself, so at a coarse precision a key can fall on the wrong
    /// side of the floor by up to one tick. Moot at `MILLISECOND`.
    ///
    /// Unlike the inferred path this replaces, the expression is applied **whole**. Time terms
    /// are not stripped: with the mode explicit there is no framework-injected range to remove, so
    /// stripping could only discard a filter the user wrote themselves.
    ///
    /// @param asAt      the instant to take the snapshot at; required
    /// @param notBefore the floor below which a key is considered to have nothing in scope, or
    ///                  `null` for no floor. A key whose newest entry at or before `asAt`
    ///                  predates this is omitted rather than returned stale, which is what makes
    ///                  expiry a property of the read rather than a filter over its result
    public void searchSnapshot(final ExpressionCriteria criteria,
                               final FieldIndex fieldIndex,
                               final DateTimeSettings dateTimeSettings,
                               final ExpressionPredicateFactory expressionPredicateFactory,
                               final ValuesConsumer consumer,
                               final Instant asAt,
                               final Instant notBefore) {
        Objects.requireNonNull(asAt, "asAt is required for a snapshot read");
        // The precondition documented above, enforced: on any other encoding a key whose bytes
        // extend another's is silently skipped, so refuse rather than return an incomplete answer.
        if (keyType != KeyType.TERMINATED_STRING) {
            throw new IllegalStateException("A snapshot read needs keys of type "
                                            + KeyType.TERMINATED_STRING.getDisplayValue()
                                            + ", but this store's keys are "
                                            + NullSafe.get(keyType, KeyType::getDisplayValue));
        }

        env.read(readTxn -> {
            // Ensure we have fields for all expression criteria, and do so before the extractor
            // snapshots the field list.
            ExpressionUtil.fields(criteria.getExpression()).forEach(fieldIndex::create);

            final ValuesExtractor valuesExtractor = createValuesExtractor(
                    fieldIndex,
                    getKeyExtractionFunction(readTxn),
                    getValExtractionFunction(readTxn));
            final Predicate<Values> predicate = expressionPredicateFactory
                    .createOptional(
                            criteria.getExpression(),
                            PlanBSearchHelper.createValueFunctionFactories(fieldIndex),
                            dateTimeSettings)
                    .orElse(vals -> true);

            // Walk the distinct key prefixes, seeking each one's answer.
            MemorySegment prefix = null;
            while (true) {
                final MemorySegment next = nextPrefix(readTxn, prefix);
                if (next == null) {
                    break;
                }
                emitLatestAsAt(readTxn, next, asAt, notBefore, valuesExtractor, predicate, consumer);
                prefix = next;
            }

            return null;
        });
    }

    /// The key prefix of the first entry belonging to a key after `afterPrefix`, or
    /// `null` when none remains.
    ///
    /// A prefix followed by `0xFF` across the time field is the greatest key that prefix can
    /// take — the comparator is unsigned — so the first key beyond it belongs to another key. That
    /// avoids needing to know anything about the time encoding's range.
    ///
    /// @param afterPrefix the prefix just handled, or `null` to start at the first entry
    private MemorySegment nextPrefix(final Txn readTxn, final MemorySegment afterPrefix) {
        if (afterPrefix == null) {
            return firstPrefix(readTxn, KeyRange.all());
        }
        // A heap bound is fine: lmdbjava copies it into its own memory to seek.
        final SegmentWriter writer = new SegmentWriter(Segments.HEAP_ALLOCATOR,
                afterPrefix.byteSize() + timeSerde.getSize());
        writer.writeBytes(afterPrefix);
        for (int i = 0; i < timeSerde.getSize(); i++) {
            writer.writeByte((byte) 0xFF);
        }
        return firstPrefix(readTxn, KeyRange.builder().startExclusive(writer.toSegment()).build());
    }

    /// The key prefix of the first entry in `keyRange`, copied to the heap so it outlives the
    /// cursor, or `null` where the range is empty.
    private MemorySegment firstPrefix(final Txn readTxn, final KeyRange keyRange) {
        try (final CursorIterable iterable = dbi.iterate(readTxn, keyRange)) {
            for (final KeyVal entry : iterable) {
                final MemorySegment key = entry.key();
                return Segments.heapCopy(key.asSlice(0, key.byteSize() - timeSerde.getSize()));
            }
        }
        return null;
    }

    /// The effective time of a stored key, read from its trailing time field.
    ///
    /// Keys are `prefix + time` with the time last and of fixed width, which is what makes
    /// this a slice rather than a decode.
    private Instant timeAt(final MemorySegment key) {
        return timeSerde.read(new SegmentReader(key).offset(key.byteSize() - timeSerde.getSize()));
    }

    /// Emits the newest entry for `prefix` at or before `asAt` that satisfies
    /// `predicate`, if there is one in scope.
    private void emitLatestAsAt(final Txn readTxn,
                                final MemorySegment prefix,
                                final Instant asAt,
                                final Instant notBefore,
                                final ValuesExtractor valuesExtractor,
                                final Predicate<Values> predicate,
                                final ValuesConsumer consumer) {
        // Heap bounds are fine: lmdbjava copies them into its own memory to seek.
        final SegmentWriter seekToWriter = new SegmentWriter(Segments.HEAP_ALLOCATOR,
                prefix.byteSize() + timeSerde.getSize());
        seekToWriter.writeBytes(prefix);
        timeSerde.write(seekToWriter, asAt);
        final MemorySegment seekTo = seekToWriter.toSegment();

        // Reversed, so `start` is the upper bound: iteration begins at the greatest key at or
        // below seekTo and walks down. seekTo starts with the prefix, so every key from the
        // prefix up to seekTo starts with it too, and the range ends where the prefix does: an
        // empty range means this key had no entry at or before asAt.
        final KeyRange keyRange = KeyRange.builder()
                .reverse()
                .startInclusive(seekTo)
                .stopInclusive(prefix)
                .build();
        try (final CursorIterable iterable = dbi.iterate(readTxn, keyRange)) {
            for (final KeyVal entry : iterable) {
                ThreadUtil.checkInterrupt();
                // Below the caller's floor, and entries only get older from here, so this key
                // has nothing in scope at all. The time is sliced off the end of the key rather
                // than decoded through keySerde, which would allocate the key's value to read a
                // field that is already in hand - and this runs once per key per read.
                if (notBefore != null && timeAt(entry.key()).isBefore(notBefore)) {
                    return;
                }
                final Values values = valuesExtractor.apply(readTxn, entry.key(), entry.val());
                if (predicate.test(values)) {
                    consumer.accept(values.toArray());
                    return;
                }
            }
        }
    }

    private Function<Context, TemporalKey> getKeyExtractionFunction(final Txn readTxn) {
        return context -> keySerde.read(readTxn, context.key());
    }

    private Function<Context, Val> getValExtractionFunction(final Txn readTxn) {
        return context -> NullSafe.get(valueSerde.read(readTxn, context.val()), ValTime::val);
    }

    public TemporalState getState(final TemporalStateRequest request) {
        return env.read(readTxn ->
                keySerde.toKeyForGet(readTxn, request.key(), optionalKeySegment ->
                        optionalKeySegment.map(keySegment -> {
                            // The newest entry for this key at or before the requested time: the
                            // key starts with the prefix, so the range ends where the prefix does.
                            final MemorySegment prefix = keySegment.asSlice(0,
                                    keySegment.byteSize() - timeSerde.getSize());
                            final KeyRange keyRange = KeyRange.builder()
                                    .reverse()
                                    .startInclusive(keySegment)
                                    .stopInclusive(prefix)
                                    .build();
                            try (final CursorIterable iterable = dbi.iterate(readTxn, keyRange)) {
                                for (final KeyVal entry : iterable) {
                                    final TemporalKey key = keySerde.read(readTxn, entry.key());
                                    final Val val = valueSerde.read(readTxn, entry.val()).val();
                                    return new TemporalState(key, val);
                                }
                            }
                            return null;

                        }).orElse(null)));
    }

    public static ValuesExtractor createValuesExtractor(final FieldIndex fieldIndex,
                                                        final Function<Context, TemporalKey> keyFunction,
                                                        final Function<Context, Val> valFunction) {
        final String[] fields = fieldIndex.getFields();
        final TemporalStateConverter[] converters = new TemporalStateConverter[fields.length];
        for (int i = 0; i < fields.length; i++) {
            converters[i] = switch (fields[i]) {
                case TemporalStateFields.KEY -> kv -> ValString.create(kv.getKey().getPrefix().toString());
                case TemporalStateFields.EFFECTIVE_TIME -> kv -> ValDate.create(kv.getKey().getTime());
                case TemporalStateFields.VALUE_TYPE -> kv -> ValString.create(kv.getValue().type().toString());
                case TemporalStateFields.VALUE -> LazyKV::getValue;
                default -> kv -> ValNull.INSTANCE;
            };
        }
        return (readTxn, key, val) -> {
            final Context context = new Context(readTxn, key, val);
            final LazyKV<TemporalKey, Val> lazyKV = new LazyKV<>(context, keyFunction, valFunction);
            return new LazyValues<>(lazyKV, converters);
        };
    }

    @Override
    public long runRetention(final Instant deleteBefore, final boolean useStateTime) {
        return env.write(writer -> {
            final long count = runRetention(writer, deleteBefore, useStateTime);

            // Delete unused lookup keys.
            if (!Thread.currentThread().isInterrupted()) {
                env.read(readTxn -> {
                    keyRecorder.deleteUnused(readTxn, writer);
                    valueRecorder.deleteUnused(readTxn, writer);
                    return null;
                });
            }

            return count;
        });
    }

    private long runRetention(final LmdbWriter writer,
                               final Instant deleteBefore,
                               final boolean useStateTime) {
        return env.read(readTxn -> {
            final Count changeCount = new Count();
            iterate(readTxn, (key, val) -> {
                final TemporalKey temporalKey = keySerde.read(readTxn, key);
                final Instant time;
                if (useStateTime) {
                    time = temporalKey.getTime();
                } else {
                    final ValTime valTime = valueSerde.read(readTxn, val);
                    time = valTime.insertTime();
                }

                if (time.isBefore(deleteBefore)) {
                    // If this is data we no longer want to retain then delete it.
                    dbi.delete(writer.getWriteTxn(), key);
                    changeCount.increment();
                } else {
                    // Record used lookup keys.
                    keyRecorder.recordUsed(writer, key);
                    valueRecorder.recordUsed(writer, val);
                }
                writer.tryCommit();
            });
            writer.commit();
            return changeCount.get();
        });
    }

    @Override
    public long condense(final Instant condenseBefore) {
        return env.readAndWrite((readTxn, writer) -> {
            long changeCount = 0;
            TemporalState lastState = null;
            TemporalState newState = null;
            try (final CursorIterable iterable = dbi.iterate(readTxn)) {
                for (final KeyVal entry : iterable) {
                    ThreadUtil.checkInterrupt();
                    final TemporalKey key = keySerde.read(readTxn, entry.key());
                    final ValTime valTime = valueSerde.read(readTxn, entry.val());
                    TemporalState state = new TemporalState(key, valTime.val());
                    final Instant time = key.getTime();

                    if (lastState != null &&
                        Objects.equals(lastState.key().getPrefix(), key.getPrefix()) &&
                        Objects.equals(lastState.val(), state.val()) &&
                        time.isBefore(condenseBefore)) {

                        // Remember the last state to insert it again later.
                        if (newState == null) {
                            newState = lastState;
                        }

                        // Delete the last state.
                        deleteState(writer, lastState);
                        changeCount++;

                        // We might be forced to insert if we have reached the commit limit.
                        if (writer.shouldCommit()) {
                            deleteState(writer, state);
                            changeCount++;

                            // Insert new state.
                            insert(writer, newState);
                            newState = null;
                            state = null;
                        }

                    } else if (newState != null) {
                        // Delete the last state.
                        deleteState(writer, lastState);
                        changeCount++;

                        // Insert new state.
                        insert(writer, newState);
                        newState = null;
                    }

                    lastState = state;
                }
            }

            // Insert new state.
            if (newState != null) {
                // Delete the previous state as we are extending it.
                deleteState(writer, lastState);
                changeCount++;

                // Insert the new state.
                insert(writer, newState);
            }

            return changeCount;
        });
    }

    private void deleteState(final LmdbWriter writer, final TemporalState state) {
        keySerde.write(writer.getWriteTxn(), state.key(), keySegment -> {
            dbi.delete(writer.getWriteTxn(), keySegment);
            writer.incrementChangeCount();
        });
    }

    public interface TemporalStateConverter extends Converter<TemporalKey, Val> {

    }

    /// Makes the start of every stored key, at any time, for a string value of the key field.
    private record StringKeyPrefixLookup(TemporalKeySerde keySerde, int timeLength) implements KeyLookup {

        @Override
        public String keyField() {
            return TemporalStateFields.KEY;
        }

        @Override
        public Optional<MemorySegment> toKey(final Txn readTxn, final String keyValue) {
            try {
                // Null when the value is not in a lookup table, so no row has it.
                final Optional<MemorySegment> prefix = keySerde.toKeyForGet(
                        readTxn,
                        new TemporalKey(KeyPrefix.create(keyValue), Instant.EPOCH),
                        optionalKey -> optionalKey.map(key ->
                                Segments.heapCopy(key.asSlice(0, key.byteSize() - timeLength))));
                return Objects.requireNonNullElse(prefix, Optional.empty());
            } catch (final KeyLengthException e) {
                // Too long to be stored, so no row has it.
                return Optional.empty();
            }
        }

        @Override
        public boolean isPrefix() {
            return true;
        }
    }
}
