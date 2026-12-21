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

package stroom.planb.impl.dao;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.util.function.Function;

public class UsedLookupsRecorderProxy implements UsedLookupsRecorder {

    private final UsedLookupsRecorder usedLookupsRecorder;
    private final Function<MemorySegment, MemorySegment> keyExtractionFunction;

    public UsedLookupsRecorderProxy(final UsedLookupsRecorder usedLookupsRecorder,
                                    final Function<MemorySegment, MemorySegment> keyExtractionFunction) {
        this.usedLookupsRecorder = usedLookupsRecorder;
        this.keyExtractionFunction = keyExtractionFunction;
    }

    @Override
    public void recordUsed(final LmdbWriter writer, final MemorySegment segment) {
        usedLookupsRecorder.recordUsed(writer, keyExtractionFunction.apply(segment));
    }

    @Override
    public void deleteUnused(final Txn readTxn, final LmdbWriter writer) {
        usedLookupsRecorder.deleteUnused(readTxn, writer);
    }
}
