/*
 * Copyright 2026 Crown Copyright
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


package stroom.lmdb;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentSerde;
import stroom.lmdb.segment.SegmentWriter;

import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;

/// A [SegmentSerde] for an [Integer] in the platform's native byte order, as LMDB's
/// `MDB_INTEGERKEY` needs, rather than the big-endian order the other serdes use.
class NativeOrderIntegerSerde implements SegmentSerde<Integer> {

    private static final ValueLayout.OfInt NATIVE_INT = ValueLayout.JAVA_INT_UNALIGNED
            .withOrder(ByteOrder.nativeOrder());

    @Override
    public Integer read(final SegmentReader reader) {
        return reader.readSlice(Integer.BYTES).get(NATIVE_INT, 0);
    }

    @Override
    public void write(final SegmentWriter writer, final Integer value) {
        // Reverse the bytes so the big-endian write leaves them in native order
        final int nativeValue = ByteOrder.nativeOrder() == ByteOrder.BIG_ENDIAN
                ? value
                : Integer.reverseBytes(value);
        writer.writeInt(nativeValue);
    }
}
