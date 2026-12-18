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

package stroom.planb.impl.dao.temporalrangestate;

import stroom.entity.shared.ExpressionCriteria;
import stroom.lmdb2.KV;
import stroom.planb.impl.dao.AbstractDb;
import stroom.planb.impl.dao.Count;
import stroom.planb.impl.dao.HashClashCommitRunnable;
import stroom.planb.impl.dao.LmdbWriter;
import stroom.planb.impl.dao.PlanBEnv;
import stroom.planb.impl.dao.PlanBSearchHelper;
import stroom.planb.impl.dao.PlanBSearchHelper.Context;
import stroom.planb.impl.dao.PlanBSearchHelper.Converter;
import stroom.planb.impl.dao.PlanBSearchHelper.LazyKV;
import stroom.planb.impl.dao.PlanBSearchHelper.ValuesExtractor;
import stroom.planb.impl.dao.SchemaInfo;
import stroom.planb.impl.dao.UsedLookupsRecorder;
import stroom.planb.impl.data.value.TemporalRangeState;
import stroom.planb.impl.data.value.TemporalRangeState.Key;
import stroom.planb.impl.serde.temporalrangestate.ByteRangeKeySerde;
import stroom.planb.impl.serde.temporalrangestate.IntegerRangeKeySerde;
import stroom.planb.impl.serde.temporalrangestate.LongRangeKeySerde;
import stroom.planb.impl.serde.temporalrangestate.ShortRangeKeySerde;
import stroom.planb.impl.serde.temporalrangestate.TemporalRangeKeySerde;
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
import stroom.planb.shared.PlanBDocument;
import stroom.planb.shared.RangeType;
import stroom.planb.shared.TemporalPrecision;
import stroom.planb.shared.TemporalRangeStateSettings;
import stroom.query.api.DateTimeSettings;
import stroom.query.common.v2.ExpressionPredicateFactory;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDate;
import stroom.query.language.functions.ValLong;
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
import java.util.function.Function;

public class TemporalRangeStateDb extends AbstractDb<Key, Val> {

    private static final int CURRENT_SCHEMA_VERSION = 1;

    private final TemporalRangeKeySerde keySerde;
    private final ValTimeSerde valueSerde;
    private final UsedLookupsRecorder keyRecorder;
    private final UsedLookupsRecorder valueRecorder;

    private TemporalRangeStateDb(final PlanBEnv env,
                                 final PlanBDocument doc,
                                 final TemporalRangeStateSettings settings,
                                 final TemporalRangeKeySerde keySerde,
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
        this.keySerde = keySerde;
        this.valueSerde = valueSerde;
        this.keyRecorder = keySerde.getUsedLookupsRecorder(env);
        this.valueRecorder = valueSerde.getUsedLookupsRecorder(env);
    }

    public static TemporalRangeStateDb create(final Path path,
                                              final PlanBDocument doc,
                                              final boolean readOnly) {
        // Ensure all settings are non null.
        final TemporalRangeStateSettings settings;
        if (doc.getSettings() instanceof final TemporalRangeStateSettings temporalRangeStateSettings) {
            settings = temporalRangeStateSettings;
        } else {
            settings = new TemporalRangeStateSettings.Builder().build();
        }

        final HashClashCommitRunnable hashClashCommitRunnable = new HashClashCommitRunnable();
        final PlanBEnv env = new PlanBEnv(path,
                settings.getMaxStoreSize(),
                20,
                readOnly,
                hashClashCommitRunnable);
        try {
            final TimeSerde timeSerde = createTimeSerde(settings.getKeySchema().getTemporalPrecision());
            final TemporalRangeKeySerde keySerde = createKeySerde(
                    settings.getKeySchema().getRangeType(),
                    timeSerde);
            final ValTimeSerde valueSerde = ValTimeSerdeFactory.createValueSerde(
                    settings.getValueSchema().getStateValueType(),
                    settings.getValueSchema().getHashLength(),
                    env,
                    hashClashCommitRunnable);
            return new TemporalRangeStateDb(
                    env,
                    doc,
                    settings,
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

    private static TemporalRangeKeySerde createKeySerde(final RangeType rangeType,
                                                        final TimeSerde timeSerde) {
        return switch (rangeType) {
            case BYTE -> new ByteRangeKeySerde(timeSerde);
            case SHORT -> new ShortRangeKeySerde(timeSerde);
            case INT -> new IntegerRangeKeySerde(timeSerde);
            case LONG -> new LongRangeKeySerde(timeSerde);
        };
    }

    @Override
    public void insert(final LmdbWriter writer, final KV<Key, Val> kv) {
        final Txn writeTxn = writer.getWriteTxn();
        keySerde.write(writeTxn, kv.key(), keySegment ->
                valueSerde.write(writeTxn, new ValTime(kv.val(), Instant.now()), valueSegment ->
                        dbi.put(writeTxn, keySegment, valueSegment, putFlags)));
        writer.tryCommit();
    }

    @Override
    public void merge(final Path source) {
        env.write(writer -> {
            try (final TemporalRangeStateDb sourceDb = TemporalRangeStateDb.create(source,
                    doc,
                    true)) {
                // Validate that the source DB has the same schema.
                validateSchema(schemaInfo, sourceDb.getSchemaInfo());

                // Merge.
                sourceDb.env.read(readTxn -> {
                    sourceDb.iterate(readTxn, (key, val) -> {
                        if (sourceDb.keySerde.usesLookup(key) || sourceDb.valueSerde.usesLookup(val)) {
                            // We need to do a full read and merge.
                            final Key k = sourceDb.keySerde.read(readTxn, key);
                            final Val v = sourceDb.valueSerde.read(readTxn, val).val();
                            insert(writer, new TemporalRangeState(k, v));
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
    public Val get(final Key key) {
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
                    dbi);
            return null;
        });
    }

    private Function<Context, Key> getKeyExtractionFunction(final Txn readTxn) {
        return context -> keySerde.read(readTxn, context.key());
    }

    private Function<Context, Val> getValExtractionFunction(final Txn readTxn) {
        return context -> NullSafe.get(valueSerde.read(readTxn, context.val()), ValTime::val);
    }

    public TemporalRangeState getState(final TemporalRangeStateRequest request) {
        return env.read(readTxn ->
                keySerde.toKeyStart(request.key(), start -> {
                    TemporalRangeState result = null;
                    final KeyRange keyRange =
                            KeyRange.builder().reverse().startInclusive(start).build();
                    try (final CursorIterable iterable = dbi.iterate(readTxn, keyRange)) {
                        for (final KeyVal entry : iterable) {
                            ThreadUtil.checkInterrupt();
                            final Key k = keySerde.read(readTxn, entry.key());
                            if (k.getKeyEnd() < request.key()) {
                                return result;
                            } else if ((k.getTime().isBefore(request.effectiveTime()) ||
                                        k.getTime().equals(request.effectiveTime())) &&
                                       k.getKeyStart() <= request.key()) {
                                final Val value = valueSerde.read(readTxn, entry.val()).val();
                                result = new TemporalRangeState(k, value);
                            }
                        }
                    }
                    return result;
                }));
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
                final Key k = keySerde.read(readTxn, key);
                final Instant time;
                if (useStateTime) {
                    time = k.getTime();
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
            TemporalRangeState lastState = null;
            TemporalRangeState newState = null;
            try (final CursorIterable iterable = dbi.iterate(readTxn)) {
                for (final KeyVal entry : iterable) {
                    ThreadUtil.checkInterrupt();
                    final Key key = keySerde.read(readTxn, entry.key());
                    final ValTime valTime = valueSerde.read(readTxn, entry.val());
                    TemporalRangeState state = new TemporalRangeState(key, valTime.val());
                    final Instant time = key.getTime();

                    if (lastState != null &&
                        Objects.equals(lastState.key().getKeyStart(), key.getKeyStart()) &&
                        Objects.equals(lastState.key().getKeyEnd(), key.getKeyEnd()) &&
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

                // Insert the new session.
                insert(writer, newState);
            }

            return changeCount;
        });
    }

    private void deleteState(final LmdbWriter writer, final TemporalRangeState state) {
        keySerde.write(writer.getWriteTxn(), state.key(), keySegment -> {
            dbi.delete(writer.getWriteTxn(), keySegment);
            writer.incrementChangeCount();
        });
    }

    public static ValuesExtractor createValuesExtractor(final FieldIndex fieldIndex,
                                                        final Function<Context, Key> keyFunction,
                                                        final Function<Context, Val> valFunction) {
        final String[] fields = fieldIndex.getFields();
        final TemporalRangeStateConverter[] converters =
                new TemporalRangeStateConverter[fields.length];
        for (int i = 0; i < fields.length; i++) {
            converters[i] = switch (fields[i]) {
                case TemporalRangeStateFields.KEY_START -> kv -> ValLong.create(kv.getKey().getKeyStart());
                case TemporalRangeStateFields.KEY_END -> kv -> ValLong.create(kv.getKey().getKeyEnd());
                case TemporalRangeStateFields.EFFECTIVE_TIME -> kv -> ValDate.create(kv.getKey().getTime());
                case TemporalRangeStateFields.VALUE_TYPE -> kv -> ValString.create(kv.getValue().type().toString());
                case TemporalRangeStateFields.VALUE -> LazyKV::getValue;
                default -> kv -> ValNull.INSTANCE;
            };
        }
        return (readTxn, key, val) -> {
            final Context context = new Context(readTxn, key, val);
            final LazyKV<Key, Val> lazyKV = new LazyKV<>(context, keyFunction, valFunction);
            final Val[] values = new Val[fields.length];
            for (int i = 0; i < fields.length; i++) {
                values[i] = converters[i].convert(lazyKV);
            }
            return Values.of(values);
        };
    }

    public interface TemporalRangeStateConverter extends Converter<Key, Val> {

    }
}
