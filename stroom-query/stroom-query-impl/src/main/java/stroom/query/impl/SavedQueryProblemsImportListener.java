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

import stroom.docref.DocRef;
import stroom.importexport.api.ImportListener;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.Set;

/// Checks the saved queries of what is imported, so that the Saved Query Problems screen shows content brought in
/// since the last check without a full check.
public class SavedQueryProblemsImportListener implements ImportListener {

    private final Provider<SavedQueryProblemsService> serviceProvider;

    /// @param serviceProvider Checks what is imported.
    @Inject
    SavedQueryProblemsImportListener(final Provider<SavedQueryProblemsService> serviceProvider) {
        this.serviceProvider = serviceProvider;
    }

    @Override
    public void imported(final Set<DocRef> docRefs) {
        serviceProvider.get().checkImported(docRefs);
    }
}
