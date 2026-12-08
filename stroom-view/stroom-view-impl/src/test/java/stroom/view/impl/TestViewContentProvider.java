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

import stroom.docref.DocRef;
import stroom.query.api.ExpressionOperator;
import stroom.query.check.SavedQueryContent;
import stroom.view.api.ViewStore;
import stroom.view.shared.ViewDoc;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestViewContentProvider {

    /// The filter of each view is given with the view's data source; a view with no filter gives nothing.
    @Test
    void testViews() {
        final DocRef withFilter = new DocRef(ViewDoc.TYPE, "v1", "With filter");
        final DocRef withoutFilter = new DocRef(ViewDoc.TYPE, "v2", "Without filter");
        final DocRef index = new DocRef("Index", "i1", "Events");
        final ExpressionOperator filter = ExpressionOperator.builder().build();

        final ViewStore store = Mockito.mock(ViewStore.class);
        Mockito.when(store.list()).thenReturn(List.of(withFilter, withoutFilter));
        Mockito.when(store.readDocument(withFilter))
                .thenReturn(ViewDoc.builder().uuid("v1").dataSource(index).filter(filter).build());
        Mockito.when(store.readDocument(withoutFilter))
                .thenReturn(ViewDoc.builder().uuid("v2").dataSource(index).build());

        final List<SavedQueryContent> contents = new ArrayList<>();
        new ViewContentProvider(store).forEach(contents::add);

        assertThat(contents).containsExactly(SavedQueryContent.tree(withFilter, "filter", filter, index));
    }
}
