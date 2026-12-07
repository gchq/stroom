/*
 * Copyright 2016 Crown Copyright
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

package stroom.index.shared;

public interface IndexConstants {

    String STREAM_ID = "StreamId";
    String EVENT_ID = "EventId";

    /// The internal field that every document a processor task indexes carries, holding the id of the stream
    /// it came from, whatever the index's fields say. Indexed but not stored, and never an index field, so
    /// searches can't see it. Named as the hidden search column that holds a row's stream id.
    String INTERNAL_STREAM_ID = "__stream_id__";
    /// The internal field that every document a processor task indexes carries, holding the id of that task,
    /// so that a purge deletes only what its own task indexed. Indexed but not stored, and never an index
    /// field.
    String INTERNAL_TASK_ID = "__task_id__";

    /// Says whether a name is reserved for an internal field, so may not be given to an index field.
    ///
    /// @param fieldName The name.
    /// @return True if it is reserved.
    static boolean isInternalFieldName(final String fieldName) {
        return INTERNAL_STREAM_ID.equals(fieldName) || INTERNAL_TASK_ID.equals(fieldName);
    }
}
