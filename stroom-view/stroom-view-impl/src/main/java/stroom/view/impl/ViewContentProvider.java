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

package stroom.view.impl;

import stroom.query.check.SavedQueryContent;
import stroom.query.check.SavedQueryContentProvider;
import stroom.view.api.ViewStore;

import jakarta.inject.Inject;

import java.util.function.Consumer;

/// Gives the checker of StroomQL the filter of each view, whose terms are of the fields of the view's data source.
public class ViewContentProvider implements SavedQueryContentProvider {

    private final ViewStore viewStore;

    /// @param viewStore The views.
    @Inject
    public ViewContentProvider(final ViewStore viewStore) {
        this.viewStore = viewStore;
    }

    @Override
    public void forEach(final Consumer<SavedQueryContent> consumer) {
        SavedQueryContentProvider.forEachDoc(viewStore.list(), viewStore::readDocument, (docRef, doc) -> {
            if (doc.getFilter() != null) {
                consumer.accept(SavedQueryContent.tree(docRef, "filter", doc.getFilter(), doc.getDataSource()));
            }
        }, consumer);
    }
}
