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

/// Thrown when adding a document left the writer it was added to unusable, a tragic error in Lucene. The
/// writer's uncommitted documents are lost with it, so unlike a document that is only refused, it is not
/// skipped: a task put back for its lost documents would meet it again and break the writer again for ever.
/// Nor is it tried in another shard, which it would break in turn.
public class DocumentBrokeWriterException extends IndexException {

    /// Creates the exception.
    ///
    /// @param indexShardId The shard whose writer it broke.
    /// @param cause        What Lucene threw.
    public DocumentBrokeWriterException(final long indexShardId, final RuntimeException cause) {
        super("Adding a document broke the writer of index shard " + indexShardId + ": "
              + cause.getMessage(), cause);
    }
}
