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

import stroom.lmdb.segment.SegmentReader;
import stroom.planb.impl.dao.Db;
import stroom.planb.impl.dao.KeyLength;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValString;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

public class LimitedStringValSerde implements ValSerde {

    private final int limit;

    public LimitedStringValSerde() {
        this.limit = Db.MAX_KEY_LENGTH;
    }

    @Override
    public Val read(final Txn txn, final MemorySegment segment) {
        return ValString.create(new SegmentReader(segment).readUtf8Rest());
    }

    @Override
    public void write(final Txn txn, final Val value, final Consumer<MemorySegment> consumer) {
        final byte[] bytes = value.toString().getBytes(StandardCharsets.UTF_8);
        KeyLength.check(bytes.length, limit);
        consumer.accept(MemorySegment.ofArray(bytes));
    }
}
