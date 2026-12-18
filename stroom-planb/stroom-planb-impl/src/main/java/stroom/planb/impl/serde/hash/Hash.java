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

package stroom.planb.impl.serde.hash;

import stroom.lmdb.segment.SegmentWriter;

/// The hash of some bytes, as stored in a key.
public interface Hash {

    /// @param writer Where to write the hash, at its offset.
    void write(SegmentWriter writer);

    /// @return How many bytes the hash takes.
    int len();
}
