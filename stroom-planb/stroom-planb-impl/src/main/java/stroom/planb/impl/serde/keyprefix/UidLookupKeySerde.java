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

package stroom.planb.impl.serde.keyprefix;

import stroom.lmdb.segment.Segments;
import stroom.planb.impl.dao.Db;
import stroom.planb.impl.dao.KeyLength;
import stroom.planb.impl.dao.PlanBEnv;
import stroom.planb.impl.dao.UidLookupDb;
import stroom.planb.impl.dao.UidLookupRecorder;
import stroom.planb.impl.dao.UsedLookupsRecorder;
import stroom.planb.impl.serde.val.ValSerdeUtil;
import stroom.query.language.functions.Val;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

public class UidLookupKeySerde implements KeyPrefixSerde {

    private final UidLookupDb uidLookupDb;

    public UidLookupKeySerde(final UidLookupDb uidLookupDb) {
        this.uidLookupDb = uidLookupDb;
    }

    @Override
    public KeyPrefix read(final Txn txn, final MemorySegment segment) {
        // Read via lookup.
        final MemorySegment value = uidLookupDb.getValue(txn, segment);
        final Val val = ValSerdeUtil.read(value);
        return KeyPrefix.create(val);
    }

    @Override
    public void write(final Txn txn, final KeyPrefix key, final Consumer<MemorySegment> consumer) {
        ValSerdeUtil.write(key.getVal(), value -> {
            KeyLength.check(value, Db.MAX_KEY_LENGTH);

            uidLookupDb.put(txn, value, id -> {
                consumer.accept(id);
                return null;
            });
            return null;
        });
    }

    @Override
    public <R> R toKeyForGet(final Txn txn,
                             final KeyPrefix key,
                             final Function<Optional<MemorySegment>, R> function) {
        return ValSerdeUtil.write(key.getVal(), value -> {
            KeyLength.check(value, Db.MAX_KEY_LENGTH);

            // A value with no UID gives null, without calling the function.
            return uidLookupDb.get(txn, value, optionalId ->
                    optionalId
                            .map(id -> function.apply(Optional.of(Segments.heapCopy(id))))
                            .orElse(null));
        });
    }

    @Override
    public boolean usesLookup(final MemorySegment segment) {
        return true;
    }

    @Override
    public UsedLookupsRecorder getUsedLookupsRecorder(final PlanBEnv env) {
        return new UidLookupRecorder(env, uidLookupDb);
    }
}
