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

import java.lang.foreign.MemorySegment;

/// Hashes bytes with xxHash3 into hashes of a fixed length.
public interface HashFactory {

    /// @param bytes The bytes to hash.
    /// @return The hash.
    Hash create(byte[] bytes);

    /// @param segment The bytes to hash.
    /// @return The hash, the same as [#create(byte[])] gives for the same bytes.
    Hash create(MemorySegment segment);

    /// @return How many bytes a hash takes.
    int hashLength();
}
