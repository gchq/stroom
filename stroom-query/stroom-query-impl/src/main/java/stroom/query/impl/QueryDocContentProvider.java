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

package stroom.query.impl;

import stroom.query.check.SavedQueryContent;
import stroom.query.check.SavedQueryContentProvider;
import stroom.query.shared.QueryTablePreferences;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.util.function.Consumer;

/// Gives the checker of StroomQL the query, time range and table rules of each query document.
public class QueryDocContentProvider implements SavedQueryContentProvider {

    private final QueryStore queryStore;

    /// @param queryStore The query documents.
    @Inject
    public QueryDocContentProvider(final QueryStore queryStore) {
        this.queryStore = queryStore;
    }

    @Override
    public void forEach(final Consumer<SavedQueryContent> consumer) {
        SavedQueryContentProvider.forEachDoc(queryStore.list(), queryStore::readDocument, (docRef, doc) -> {
            final QueryTablePreferences preferences = doc.getQueryTablePreferences();
            SavedQueryContent.queryParts(docRef, null, doc.getQuery(), doc.getTimeRange(),
                    NullSafe.get(preferences, QueryTablePreferences::getColumns),
                    NullSafe.get(preferences, QueryTablePreferences::getConditionalFormattingRules),
                    NullSafe.get(preferences, QueryTablePreferences::getSelectionFilter),
                    consumer);
        }, consumer);
    }
}
