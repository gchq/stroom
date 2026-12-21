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

package stroom.planb.impl.dao.trace;


import stroom.lmdb.segment.SegmentReader;

import java.lang.foreign.MemorySegment;
import java.util.function.Consumer;

public class TraceRootKeySerde {

    public void write(final TraceRootKey key,
                      final Consumer<MemorySegment> consumer) {
        consumer.accept(MemorySegment.ofArray(key.getTraceId()));
    }

    public TraceRootKey read(final MemorySegment segment) {
        return new TraceRootKey(new SegmentReader(segment).readBytes(16));
    }
}
