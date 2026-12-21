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

package stroom.importexport.api;

import stroom.docref.DocRef;

import java.util.Set;

/// Is told of the documents that an import has written, after it has written them, such as to check what they
/// hold. Bound with `GuiceUtil.buildMultiBinder(binder(), ImportListener.class)`.
public interface ImportListener {

    /// Called after an import that wrote documents, not after one that only listed what it would write. It must
    /// return quickly, so anything slow is done on another thread, and anything it throws is logged and ignored.
    ///
    /// @param docRefs The documents the import read, which may include folders and some it left as they were.
    void imported(Set<DocRef> docRefs);
}
