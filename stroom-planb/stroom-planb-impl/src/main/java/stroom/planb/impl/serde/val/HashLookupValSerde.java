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

package stroom.planb.impl.serde.val;

import stroom.planb.impl.dao.HashLookupDb;
import stroom.planb.impl.dao.HashLookupRecorder;
import stroom.planb.impl.dao.PlanBEnv;
import stroom.planb.impl.dao.UsedLookupsRecorder;
import stroom.query.language.functions.Val;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.util.function.Consumer;

public class HashLookupValSerde implements ValSerde {

    private final HashLookupDb hashLookupDb;

    public HashLookupValSerde(final HashLookupDb hashLookupDb) {
        this.hashLookupDb = hashLookupDb;
    }

    @Override
    public Val read(final Txn txn, final MemorySegment segment) {
        return ValSerdeUtil.read(hashLookupDb.getValue(txn, segment));
    }

    @Override
    public void write(final Txn txn, final Val value, final Consumer<MemorySegment> consumer) {
        ValSerdeUtil.write(value, valueSegment -> {
            hashLookupDb.put(txn, valueSegment, id -> {
                consumer.accept(id);
                return null;
            });
            return null;
        });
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
