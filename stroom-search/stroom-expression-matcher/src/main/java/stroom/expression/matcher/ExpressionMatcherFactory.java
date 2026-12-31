/*
 * Copyright 2019 Crown Copyright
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

package stroom.expression.matcher;

import stroom.collection.api.CollectionService;
import stroom.dictionary.api.WordListProvider;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.datasource.QueryField;

import jakarta.inject.Inject;

import java.util.Map;

public class ExpressionMatcherFactory {

    private final WordListProvider wordListProvider;
    private final CollectionService collectionService;

    @Inject
    ExpressionMatcherFactory(final WordListProvider wordListProvider, final CollectionService collectionService) {
        this.wordListProvider = wordListProvider;
        this.collectionService = collectionService;
    }

    /// Creates a matcher that follows the clock, so that `now()` in a term or condition item is the time it is
    /// worked out, however long the matcher is kept.
    ///
    /// @param fieldMap The fields that can be matched, by name.
    /// @return The matcher.
    public ExpressionMatcher create(final Map<String, QueryField> fieldMap) {
        return new ExpressionMatcher(fieldMap,
                wordListProvider,
                collectionService,
                DateTimeSettings.builder().build().withoutReferenceTime());
    }
}
