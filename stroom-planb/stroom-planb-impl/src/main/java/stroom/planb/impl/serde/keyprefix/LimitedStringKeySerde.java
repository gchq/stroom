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

import stroom.lmdb.segment.SegmentReader;
import stroom.planb.impl.dao.Db;
import stroom.planb.impl.dao.KeyLength;
import stroom.planb.impl.serde.val.ValSerdeUtil;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValString;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

public class LimitedStringKeySerde implements KeyPrefixSerde {

    private final int limit;

    public LimitedStringKeySerde() {
        this.limit = Db.MAX_KEY_LENGTH;
    }

    @Override
    public KeyPrefix read(final Txn txn, final MemorySegment segment) {
        final Val val = ValString.create(new SegmentReader(segment).readUtf8Rest());
        return KeyPrefix.create(val);
    }

    @Override
    public void write(final Txn txn, final KeyPrefix key, final Consumer<MemorySegment> consumer) {
        consumer.accept(toSegment(key));
    }

    @Override
    public <R> R toKeyForGet(final Txn txn,
                             final KeyPrefix key,
                             final Function<Optional<MemorySegment>, R> function) {
        return function.apply(Optional.of(toSegment(key)));
    }

    private MemorySegment toSegment(final KeyPrefix key) {
        final byte[] bytes = ValSerdeUtil.getBytes(key.getVal());
        KeyLength.check(bytes.length, limit);
        return MemorySegment.ofArray(bytes);
    }
}
