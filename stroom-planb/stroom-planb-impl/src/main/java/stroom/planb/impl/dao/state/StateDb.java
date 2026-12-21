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

package stroom.planb.impl.dao.state;

import stroom.entity.shared.ExpressionCriteria;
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
import stroom.planb.impl.data.value.State;
import stroom.planb.impl.serde.KeySerde;
import stroom.planb.impl.serde.keyprefix.KeyPrefix;
import stroom.planb.impl.serde.keyprefix.KeyPrefixSerde;
import stroom.planb.impl.serde.keyprefix.KeyPrefixSerdeFactory;
import stroom.planb.impl.serde.valtime.ValTime;
import stroom.planb.impl.serde.valtime.ValTimeSerde;
import stroom.planb.impl.serde.valtime.ValTimeSerdeFactory;
import stroom.planb.shared.KeyType;
import stroom.planb.shared.PlanBDocument;
import stroom.planb.shared.StateSettings;
import stroom.query.api.DateTimeSettings;
import stroom.query.common.v2.ExpressionPredicateFactory;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValString;
import stroom.query.language.functions.Values;
import stroom.query.language.functions.ValuesConsumer;
import stroom.util.io.FileUtil;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

public class StateDb extends AbstractDb<KeyPrefix, Val> {

    private static final int CURRENT_SCHEMA_VERSION = 1;

    private final KeySerde<KeyPrefix> keySerde;
    private final ValTimeSerde valueSerde;
    private final UsedLookupsRecorder keyRecorder;
    private final UsedLookupsRecorder valueRecorder;
    private final KeyLookup keyLookup;

    private StateDb(final PlanBEnv env,
                    final PlanBDocument doc,
                    final StateSettings settings,
                    final KeySerde<KeyPrefix> keySerde,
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
        this.keyLookup = createKeyLookup(settings.getKeySchema().getKeyType(), keySerde);
    }

    /// Searches for keys by equality become lookups only for keys held as strings, whose stored key
    /// is made from the same string the search compares.
    private static KeyLookup createKeyLookup(final KeyType keyType, final KeySerde<KeyPrefix> keySerde) {
        return switch (keyType) {
            case STRING, VARIABLE, UID_LOOKUP, HASH_LOOKUP -> new StringKeyLookup(keySerde);
            default -> null;
        };
    }

    public static StateDb create(final Path path,
                                 final PlanBDocument doc,
                                 final boolean readOnly) {
        // Ensure all settings are non null.
        final StateSettings settings;
        if (doc.getSettings() instanceof final StateSettings stateSettings) {
            settings = stateSettings;
        } else {
            settings = new StateSettings.Builder().build();
        }

        final HashClashCommitRunnable hashClashCommitRunnable = new HashClashCommitRunnable();
        final PlanBEnv env = new PlanBEnv(path,
                settings.getMaxStoreSize(),
                20,
                readOnly,
                hashClashCommitRunnable);
        try {
            final KeyPrefixSerde keySerde = KeyPrefixSerdeFactory.createKeySerde(
                    settings.getKeySchema().getKeyType(),
                    settings.getKeySchema().getHashLength(),
                    env,
                    hashClashCommitRunnable);
            final ValTimeSerde valueSerde = ValTimeSerdeFactory.createValueSerde(
                    settings.getValueSchema().getStateValueType(),
                    settings.getValueSchema().getHashLength(),
                    env,
                    hashClashCommitRunnable);
            return new StateDb(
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

    @Override
    public void insert(final LmdbWriter writer, final KV<KeyPrefix, Val> kv) {
        final Txn writeTxn = writer.getWriteTxn();
        keySerde.write(writeTxn, kv.key(), keySegment ->
                valueSerde.write(writeTxn, new ValTime(kv.val(), Instant.now()), valueSegment ->
                        dbi.put(writeTxn, keySegment, valueSegment, putFlags)));
        writer.tryCommit();
    }

    @Override
    public void merge(final Path source) {
        env.write(writer -> {
            try (final StateDb sourceDb = StateDb.create(source, doc, true)) {
                // Validate that the source DB has the same schema.
                validateSchema(schemaInfo, sourceDb.getSchemaInfo());

                // Merge.
                sourceDb.env.read(readTxn -> {
                    sourceDb.iterate(readTxn, (key, val) -> {
                        if (sourceDb.keySerde.usesLookup(key) || sourceDb.valueSerde.usesLookup(val)) {
                            // We need to do a full read and merge.
                            final KeyPrefix keyPrefix = sourceDb.keySerde.read(readTxn, key);
                            final ValTime value = sourceDb.valueSerde.read(readTxn, val);
                            insert(writer, new State(keyPrefix, value.val()));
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
    public Val get(final KeyPrefix key) {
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

    private Function<Context, KeyPrefix> getKeyExtractionFunction(final Txn readTxn) {
        return context -> keySerde.read(readTxn, context.key());
    }

    private Function<Context, Val> getValExtractionFunction(final Txn readTxn) {
        return context -> NullSafe.get(valueSerde.read(readTxn, context.val()), ValTime::val);
    }

    public State getState(final StateRequest request) {
        final Val value = get(request.key());
        if (value == null) {
            return null;
        }
        return new State(request.key(), value);
    }

    public static ValuesExtractor createValuesExtractor(final FieldIndex fieldIndex,
                                                        final Function<Context, KeyPrefix> keyFunction,
                                                        final Function<Context, Val> valFunction) {
        final String[] fields = fieldIndex.getFields();
        final StateConverter[] converters = new StateConverter[fields.length];
        for (int i = 0; i < fields.length; i++) {
            converters[i] = switch (fields[i]) {
                case StateFields.KEY -> kv -> kv.getKey().getVal();
                case StateFields.VALUE_TYPE -> kv -> ValString.create(kv.getValue().type().toString());
                case StateFields.VALUE -> LazyKV::getValue;
                default -> kv -> ValNull.INSTANCE;
            };
        }
        return (readTxn, key, val) -> {
            final Context context = new Context(readTxn, key, val);
            final LazyKV<KeyPrefix, Val> lazyKV = new LazyKV<>(context, keyFunction, valFunction);
            return new LazyValues<>(lazyKV, converters);
        };
    }

    @Override
    public long runRetention(final Instant deleteBefore, final boolean useStateTime) {
        return env.write(writer -> {
            final long count = runRetention(writer, deleteBefore);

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
                               final Instant deleteBefore) {
        return env.read(readTxn -> {
            final Count changeCount = new Count();
            iterate(readTxn, (key, val) -> {
                final ValTime value = valueSerde.read(readTxn, val);

                if (value.insertTime().isBefore(deleteBefore)) {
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
        return 0;
    }

    public interface StateConverter extends Converter<KeyPrefix, Val> {

    }

    /// Makes the stored key for a string value of the key field.
    private record StringKeyLookup(KeySerde<KeyPrefix> keySerde) implements KeyLookup {

        @Override
        public String keyField() {
            return StateFields.KEY;
        }

        @Override
        public Optional<MemorySegment> toKey(final Txn readTxn, final String keyValue) {
            try {
                // Null when the value is not in a lookup table, so no row has it.
                final Optional<MemorySegment> key = keySerde.toKeyForGet(readTxn, KeyPrefix.create(keyValue),
                        optionalKey -> optionalKey.map(Segments::heapCopy));
                return Objects.requireNonNullElse(key, Optional.empty());
            } catch (final KeyLengthException e) {
                // Too long to be stored, so no row has it.
                return Optional.empty();
            }
        }
    }
}
