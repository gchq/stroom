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

package stroom.quickfilter.client;

import java.util.List;
import java.util.function.BiConsumer;

/// Says which of a list of texts, such as names or tags, match the text typed in a quick filter, which a component
/// is given by its controller, as it makes no requests of its own.
public interface TextFilter {

    /// Filters texts.
    ///
    /// @param filter   The text typed.
    /// @param texts    The texts.
    /// @param onResult Given the texts that match, in order, and the mistake in what is typed, or null for none.
    void filter(String filter, List<String> texts, BiConsumer<List<String>, String> onResult);
}
