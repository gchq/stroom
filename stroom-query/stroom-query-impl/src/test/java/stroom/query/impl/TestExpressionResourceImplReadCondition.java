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
import stroom.query.api.datasource.QueryField;
import stroom.query.common.v2.DataSourceFieldTypes;
import stroom.query.shared.ReadConditionRequest;
import stroom.query.shared.ReadConditionResult;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

// The read of a condition that the editor of an expression writes, for ExpressionResourceImpl.
class TestExpressionResourceImplReadCondition {

    private static final DocRef SOURCE = DocRef.builder().type("Index").uuid("u1").name("Events").build();
    private static final DocRef UNKNOWN_SOURCE = DocRef.builder().type("Query").uuid("u2").name("Q").build();

    private final ExpressionResourceImpl resource = new ExpressionResourceImpl(() -> fieldTypes());

    @Test
    void conditionGivesTheFieldsThatItUses() {
        final ReadConditionResult result = read("lowerCase(Feed) = 'x' and System != Feed");

        assertThat(result.getError()).isNull();
        assertThat(result.getFields()).containsExactly("Feed", "System");
    }

    @Test
    void conditionThatCantBeReadGivesTheReason() {
        final ReadConditionResult result = read("lowerCase(Feed = 'x'");

        assertThat(result.getFields()).isNull();
        assertThat(result.getError()).isNotBlank();
    }

    @Test
    void emptyConditionIsRefused() {
        assertThat(read(" ").getError()).startsWith("Must have a condition");
        assertThat(read(null).getError()).startsWith("Must have a condition");
    }

    @Test
    void fieldThatTheDataSourceHasntIsRefused() {
        assertThat(read("lowerCase(Feeds) = 'x'").getError())
                .isEqualTo("The condition uses the field 'Feeds', which the data source hasn't");
    }

    // A source whose fields depend on its query, or no source, takes any field; the search checks it
    @Test
    void sourceWhoseFieldsArentKnownTakesAnyField() {
        assertThat(resource.readCondition(new ReadConditionRequest("lowerCase(Feeds) = 'x'", UNKNOWN_SOURCE, null))
                .getFields()).containsExactly("Feeds");
        assertThat(resource.readCondition(new ReadConditionRequest("lowerCase(Feeds) = 'x'", null, null))
                .getFields()).containsExactly("Feeds");
    }

    // A receipt rule has no data source, but names the fields that it may use
    @Test
    void fieldNamesGivenAreTheOnlyOnesTaken() {
        final List<String> receiptFields = List.of("Feed", "Type");
        assertThat(resource.readCondition(new ReadConditionRequest("lowerCase(Feed) = 'x'", null, receiptFields))
                .getFields()).containsExactly("Feed");
        assertThat(resource.readCondition(new ReadConditionRequest("lowerCase(Fed) = 'x'", null, receiptFields))
                .getError()).isEqualTo("The condition uses the field 'Fed', which isn't one of the fields here");
        // No field may be used where none are named
        assertThat(resource.readCondition(new ReadConditionRequest("lowerCase(Feed) = 'x'", null, List.of()))
                .getError()).isEqualTo("The condition uses the field 'Feed', which isn't one of the fields here");
    }

    private ReadConditionResult read(final String expression) {
        return resource.readCondition(new ReadConditionRequest(expression, SOURCE, null));
    }

    private static DataSourceFieldTypes fieldTypes() {
        final DataSourceFieldTypes fieldTypes = Mockito.mock(DataSourceFieldTypes.class);
        Mockito.when(fieldTypes.fieldsOf(SOURCE)).thenReturn(List.of(
                QueryField.createKeyword("Feed"),
                QueryField.createKeyword("System")));
        Mockito.when(fieldTypes.fieldsOf(UNKNOWN_SOURCE)).thenReturn(List.of());
        Mockito.when(fieldTypes.fieldsOf(null)).thenReturn(List.of());
        return fieldTypes;
    }
}
