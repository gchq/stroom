/*
 * Copyright 2025 Crown Copyright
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

package stroom.receive.rules.impl;

import stroom.docref.DocRef;
import stroom.docstore.api.DocumentStore;
import stroom.receive.rules.shared.ReceiveDataRules;

import java.util.List;

public interface ReceiveDataRuleSetStore extends DocumentStore<ReceiveDataRules> {

    ReceiveDataRules getOrCreate();

    /// Lists the receipt rules documents, of which there is one once any is asked for, without making one.
    ///
    /// @return The documents, which may be none.
    List<DocRef> list();
}
