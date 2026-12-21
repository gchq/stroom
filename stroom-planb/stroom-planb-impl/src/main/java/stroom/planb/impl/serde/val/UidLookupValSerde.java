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

import stroom.planb.impl.dao.Db;
import stroom.planb.impl.dao.KeyLength;
import stroom.planb.impl.dao.PlanBEnv;
import stroom.planb.impl.dao.UidLookupDb;
import stroom.planb.impl.dao.UidLookupRecorder;
import stroom.planb.impl.dao.UsedLookupsRecorder;
import stroom.query.language.functions.Val;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.util.function.Consumer;

public class UidLookupValSerde implements ValSerde {

    private final UidLookupDb uidLookupDb;

    public UidLookupValSerde(final UidLookupDb uidLookupDb) {
        this.uidLookupDb = uidLookupDb;
    }

    @Override
    public Val read(final Txn txn, final MemorySegment segment) {
        return ValSerdeUtil.read(uidLookupDb.getValue(txn, segment));
    }

    @Override
    public void write(final Txn txn, final Val value, final Consumer<MemorySegment> consumer) {
        ValSerdeUtil.write(value, valueSegment -> {
            KeyLength.check(valueSegment, Db.MAX_KEY_LENGTH);

            uidLookupDb.put(txn, valueSegment, id -> {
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
        return new UidLookupRecorder(env, uidLookupDb);
    }
}
