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

package stroom.index.impl;

import stroom.index.shared.IndexException;

/// Thrown when Lucene will not take a document because of what is in it, while its writer stays usable. Every
/// shard would refuse it, so it is not tried in another. The document is skipped, and the rest of the stream
/// is indexed without it.
public class DocumentRefusedException extends IndexException {

    /// Creates the exception.
    ///
    /// @param message What happened.
    /// @param cause   What Lucene threw.
    public DocumentRefusedException(final String message, final Throwable cause) {
        super(message, cause);
    }
}
