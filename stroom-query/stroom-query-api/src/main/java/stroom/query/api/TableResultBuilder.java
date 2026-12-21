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

package stroom.query.api;

import stroom.util.shared.ErrorMessage;
import stroom.util.shared.TokenError;

import java.util.List;
import java.util.Map;

public interface TableResultBuilder {

    TableResultBuilder componentId(String componentId);

    TableResultBuilder columns(List<Column> columns);

    TableResultBuilder addRow(Row row);

    TableResultBuilder errorMessages(List<ErrorMessage> errorMessages);

    TableResultBuilder resultRange(OffsetRange resultRange);

    TableResultBuilder totalResults(Long totalResults);

    /// Sets the mistake in the filter of each column whose filter has one, which a builder that doesn't keep them
    /// ignores.
    ///
    /// @param columnFilterErrors The mistakes by the id of the column.
    /// @return This.
    default TableResultBuilder columnFilterErrors(final Map<String, TokenError> columnFilterErrors) {
        return this;
    }

    TableResult build();
}
