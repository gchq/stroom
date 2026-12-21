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

package stroom.planb.impl.serde.session;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentWriter;
import stroom.planb.impl.serde.time.TimeSerde;
import stroom.planb.impl.serde.val.ValSerdeUtil;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValInteger;

import org.lmdbjava.Txn;


public class IntegerSessionSerde extends SimpleSessionSerde {

    public IntegerSessionSerde(final TimeSerde timeSerde) {
        super(timeSerde, Integer.BYTES);
    }

    @Override
    Val readPrefix(final Txn txn, final SegmentReader reader) {
        final int i = reader.readInt();
        return ValInteger.create(i);
    }

    @Override
    void writePrefix(final Val val, final SegmentWriter writer) {
        ValSerdeUtil.writeInteger(val, writer);
    }
}
