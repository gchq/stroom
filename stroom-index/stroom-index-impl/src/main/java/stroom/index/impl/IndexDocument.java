/*
 * Copyright 2023 Crown Copyright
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

import stroom.index.shared.IndexConstants;
import stroom.search.extraction.FieldValue;

import java.util.ArrayList;
import java.util.List;

public class IndexDocument {

    private final List<FieldValue> values = new ArrayList<>();
    private Long streamId;
    private Long taskId;
    private boolean dynamicFields;

    public void add(final stroom.search.extraction.FieldValue value) {
        values.add(value);
    }

    public List<FieldValue> getValues() {
        return values;
    }

    /// Sets the processor task that indexed the document, and the stream it came from, which the writer
    /// records in the internal fields [IndexConstants#INTERNAL_STREAM_ID] and
    /// [IndexConstants#INTERNAL_TASK_ID], so that a purge can delete only what that task indexed.
    ///
    /// @param streamId The id of the stream.
    /// @param taskId   The id of the task.
    public void setIndexedBy(final long streamId, final long taskId) {
        this.streamId = streamId;
        this.taskId = taskId;
    }

    /// Gets the id of the stream the document came from, if a processor task indexed it.
    ///
    /// @return The id, or null if no task indexed it.
    public Long getStreamId() {
        return streamId;
    }

    /// Gets the id of the processor task that indexed the document.
    ///
    /// @return The id, or null if no task indexed it.
    public Long getTaskId() {
        return taskId;
    }

    /// Says that the document's fields, and their types, come from the document itself rather than from the
    /// index, as they do with dynamic indexing. Such documents can change a field's type at any time, so a
    /// clash of types is refused once the partition has as many shards as clashes may make (D6).
    ///
    /// @param dynamicFields True if the fields come from the document.
    public void setDynamicFields(final boolean dynamicFields) {
        this.dynamicFields = dynamicFields;
    }

    /// @return True if the document's fields, and their types, come from the document itself.
    public boolean hasDynamicFields() {
        return dynamicFields;
    }
}
