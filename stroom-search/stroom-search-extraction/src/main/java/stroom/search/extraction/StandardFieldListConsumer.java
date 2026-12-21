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

package stroom.search.extraction;

import stroom.query.api.QueryKey;
import stroom.query.common.v2.StringFieldValue;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValuesConsumer;
import stroom.query.language.functions.ref.ErrorConsumer;

import java.util.List;
import java.util.Set;


public class StandardFieldListConsumer implements FieldListConsumer {

    private final FieldValueExtractor fieldValueExtractor;
    private final ErrorConsumer errorConsumer;
    private final Set<String> warnedFields;
    private FieldValueRows fieldValueRows;
    private QueryKey queryKey;
    private ValuesConsumer receiver;
    private FieldIndex fieldIndex;

    /// Makes a consumer of the fields of events.
    ///
    /// @param fieldValueExtractor The fields as the data source has them.
    /// @param errorConsumer       Where to warn of a field that had more than one value where it can't, or null for
    ///                            nowhere.
    /// @param warnedFields        The fields that the search has warned of, so that each is warned of once in it,
    ///                            or null for a set of this one's own.
    public StandardFieldListConsumer(final FieldValueExtractor fieldValueExtractor,
                                     final ErrorConsumer errorConsumer,
                                     final Set<String> warnedFields) {
        this.fieldValueExtractor = fieldValueExtractor;
        this.errorConsumer = errorConsumer;
        this.warnedFields = warnedFields;
    }

    @Override
    public void acceptFieldValues(final List<FieldValue> fieldValues) {
        receiver.accept(Val.of(fieldValueRows.row(fieldValues)));
    }

    @Override
    public void acceptStringValues(final List<StringFieldValue> stringFieldValues) {
        acceptFieldValues(fieldValueExtractor.convert(stringFieldValues));
    }

    public QueryKey getQueryKey() {
        return queryKey;
    }

    public void setQueryKey(final QueryKey queryKey) {
        this.queryKey = queryKey;
    }

    public void setReceiver(final ValuesConsumer receiver) {
        this.receiver = receiver;
    }

    public void setFieldIndex(final FieldIndex fieldIndex) {
        this.fieldIndex = fieldIndex;
        this.fieldValueRows = new FieldValueRows(fieldIndex,
                fieldValueExtractor,
                FieldValueRows.warningTo(errorConsumer),
                warnedFields);
    }
}
