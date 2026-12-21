/*
 * Copyright 2020 Crown Copyright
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

package stroom.pipeline.refdata.store;

import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

public interface ValueStoreHashAlgorithm {

    /// @param bytes The bytes to hash, which are not changed.
    /// @return Their hash.
    long hash(final MemorySegment bytes);

    /// @param value The text to hash, as UTF-8.
    /// @return Its hash.
    default long hash(final String value) {
        Objects.requireNonNull(value);
        return hash(MemorySegment.ofArray(value.getBytes(StandardCharsets.UTF_8)));
    }
}
