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

import stroom.planb.impl.dao.HashLookupDb;
import stroom.planb.impl.dao.HashLookupRecorder;
import stroom.planb.impl.dao.PlanBEnv;
import stroom.planb.impl.dao.UsedLookupsRecorder;
import stroom.planb.impl.serde.val.ValSerdeUtil;
import stroom.query.language.functions.Val;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

public class HashLookupKeySerde implements KeyPrefixSerde {

    private final HashLookupDb hashLookupDb;

    public HashLookupKeySerde(final HashLookupDb hashLookupDb) {
        this.hashLookupDb = hashLookupDb;
    }

    @Override
    public KeyPrefix read(final Txn txn, final MemorySegment segment) {
        // Read via lookup.
        final MemorySegment value = hashLookupDb.getValue(txn, segment);
        final Val val = ValSerdeUtil.read(value);
        return KeyPrefix.create(val);
    }

    @Override
    public void write(final Txn txn, final KeyPrefix key, final Consumer<MemorySegment> consumer) {
        ValSerdeUtil.write(key.getVal(), value -> {
            hashLookupDb.put(txn, value, id -> {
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
        return ValSerdeUtil.write(key.getVal(), value ->
                hashLookupDb.get(txn, value, function));
    }

    @Override
    public boolean usesLookup(final MemorySegment segment) {
        return true;
    }

    @Override
    public UsedLookupsRecorder getUsedLookupsRecorder(final PlanBEnv env) {
        return new HashLookupRecorder(env, hashLookupDb);
    }
}
