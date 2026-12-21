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

package stroom.index.impl;

import stroom.index.shared.IndexFieldImpl;
import stroom.query.language.functions.ValString;
import stroom.search.extraction.FieldValue;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestDynamicIndexingFilter {

    // A field that a document gives more than once is found, so that it is marked as having many values.
    @Test
    void theFieldsADocumentRepeatsAreFound() {
        assertThat(DynamicIndexingFilter.repeatedNames(List.of(
                value("Groups"),
                value("User"),
                value("Groups"),
                value("Groups"))))
                .containsExactly("Groups");
    }

    @Test
    void aDocumentThatRepeatsNoFieldHasNone() {
        assertThat(DynamicIndexingFilter.repeatedNames(List.of(value("Groups"), value("User")))).isEmpty();
        assertThat(DynamicIndexingFilter.repeatedNames(List.of())).isEmpty();
    }

    private static FieldValue value(final String name) {
        return new FieldValue(IndexFieldImpl.builder().fldName(name).build(), ValString.create("x"));
    }
}
