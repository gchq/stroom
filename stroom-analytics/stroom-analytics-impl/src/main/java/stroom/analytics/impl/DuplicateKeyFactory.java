/*
 * Copyright 2024 Crown Copyright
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

package stroom.analytics.impl;

import stroom.analytics.shared.AnalyticRuleDoc;
import stroom.lmdb.segment.Segments;
import stroom.query.api.Row;
import stroom.query.common.v2.CompiledColumns;
import stroom.query.common.v2.LmdbKV;

import com.esotericsoftware.kryo.io.Output;
import net.openhft.hashing.LongHashFunction;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;

public class DuplicateKeyFactory {

    private final long ruleUUIDHash;
    private final boolean grouped;
    private final List<Integer> groupIndexes;

    public DuplicateKeyFactory(final AnalyticRuleDoc analyticRuleDoc,
                               final CompiledColumns compiledColumns) {
        ruleUUIDHash = hashRule(analyticRuleDoc);

        groupIndexes = new ArrayList<>(compiledColumns.getCompiledColumns().length);
        boolean grouped = false;
        for (int i = 0; i < compiledColumns.getCompiledColumns().length; i++) {
            if (compiledColumns.getCompiledColumns()[i].getGroupDepth() >= 0) {
                groupIndexes.add(i);
                grouped = true;
            }
        }
        this.grouped = grouped;
    }

    private long hashRule(final AnalyticRuleDoc analyticRuleDoc) {
        final byte[] bytes;

        try (final Output output = new Output(512, -1)) {
            output.writeString(analyticRuleDoc.getUuid());
            bytes = output.toBytes();
        }
//        bufferSize = Math.max(bufferSize, bytes.length);
        return LongHashFunction.xx3().hashBytes(bytes);
    }

    public LmdbKV createRow(final Row row) {
        final byte[] bytes = rowToBytes(row);

        // Hash the value.
        final long rowHash = LongHashFunction.xx3().hashBytes(bytes);

        final MemorySegment key = Segments.HEAP_ALLOCATOR.allocate(Long.BYTES + Long.BYTES);
        key.set(Segments.BE_LONG, 0, ruleUUIDHash);
        key.set(Segments.BE_LONG, Long.BYTES, rowHash);

        // TODO : Possibly trim bytes, although should have already happened.
        return new LmdbKV(null, key, MemorySegment.ofArray(bytes));
    }

    private byte[] rowToBytes(final Row row) {
        final byte[] bytes;
        if (grouped) {
            try (final Output output = new Output(512, -1)) {
                for (final Integer index : groupIndexes) {
                    final String value = row.getValues().get(index);
                    if (value != null) {
                        output.writeString(value);
                    }
                }
                bytes = output.toBytes();
            }

        } else {
            try (final Output output = new Output(512, -1)) {
                for (final String value : row.getValues()) {
                    if (value != null) {
                        output.writeString(value);
                    }
                }
                bytes = output.toBytes();
            }
        }
        return bytes;
    }
}
