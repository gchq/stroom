/*
 * Copyright 2016 Crown Copyright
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

package stroom.query.api.datasource;

import com.fasterxml.jackson.annotation.JsonIgnore;

public interface IndexField extends Field {

    default AnalyzerType getAnalyzerType() {
        return AnalyzerType.KEYWORD;
    }

    default boolean isCaseSensitive() {
        return true;
    }

    default boolean isIndexed() {
        return true;
    }

    default boolean isStored() {
        return false;
    }

    default boolean isTermPositions() {
        return false;
    }

    /// Whether a document can have more than one value of the field, which a search then gives as a list. A field
    /// that can't gives its first value, and the search warns where a document has more.
    ///
    /// @return True if it can.
    // Not a property of the JSON: a field that holds the setting writes it itself, and only when it is set, so that
    // a field without it is exported as it was before there was one.
    @JsonIgnore
    default boolean isManyValues() {
        return false;
    }

    DenseVectorFieldConfig getDenseVectorFieldConfig();
}
