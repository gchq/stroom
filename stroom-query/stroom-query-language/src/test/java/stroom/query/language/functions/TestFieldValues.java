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

package stroom.query.language.functions;

import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestFieldValues {

    @Test
    void aFieldWithManyValuesGivesAList() {
        assertThat(FieldValues.of(List.of(ValLong.create(1), ValLong.create(2)), true))
                .isEqualTo(ValList.ofAny(List.of(ValLong.create(1), ValLong.create(2))));
        assertThat(FieldValues.of(List.of(ValLong.create(1)), true))
                .isEqualTo(ValList.ofAny(List.of(ValLong.create(1))));
    }

    @Test
    void anotherFieldGivesItsFirstValue() {
        assertThat(FieldValues.of(List.of(ValString.create("a"), ValString.create("b")), false))
                .isEqualTo(ValString.create("a"));
    }

    @Test
    void noValuesAreNull() {
        assertThat(FieldValues.of(List.of(), true)).isEqualTo(ValNull.INSTANCE);
        assertThat(FieldValues.of(null, false)).isEqualTo(ValNull.INSTANCE);
    }

    // A list can't hold an error, so the error is given instead.
    @Test
    void anErrorAmongTheValuesOfAListIsGiven() {
        final Val error = ValErr.create("bad");
        assertThat(FieldValues.of(List.of(ValLong.create(1), error), true)).isEqualTo(error);
    }

    @Test
    void aFieldWithManyValuesIsAListWhenCompiled() {
        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.setFieldTypes(List.of(
                QueryField.builder().fldName("Groups").fldType(FieldType.TEXT).manyValues(true).build(),
                QueryField.builder().fldName("User").fldType(FieldType.TEXT).build()));

        assertThat(fieldIndex.getType("Groups")).isEqualTo(Type.LIST);
        assertThat(fieldIndex.getType("User")).isEqualTo(Type.STRING);
    }

    // The query's types decide where they have the field, as its expressions were checked against them.
    @Test
    void theFieldIndexsTypesDecideWhetherAFieldGivesAList() {
        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.setFieldTypes(List.of(
                QueryField.createText("Groups").copy().manyValues(true).build(),
                QueryField.createText("User")));

        assertThat(FieldValues.isManyValues(fieldIndex, "Groups", false)).isTrue();
        assertThat(FieldValues.isManyValues(fieldIndex, "User", true)).isFalse();
        assertThat(FieldValues.isManyValues(fieldIndex, "Other", true)).isTrue();
        assertThat(FieldValues.isManyValues(fieldIndex, "Other", false)).isFalse();
        assertThat(FieldValues.isManyValues(null, "Groups", true)).isTrue();
        assertThat(FieldValues.isManyValues(fieldIndex, null, false)).isFalse();
    }

    @Test
    void tooManyMessageSaysToSetTheFieldOrToRunTheQueryAgain() {
        assertThat(FieldValues.tooManyMessage("Host"))
                .isEqualTo(FieldValues.tooManyMessage("Host", false))
                .isEqualTo("The field 'Host' had more than one value, but only its first is used. Set the field as "
                           + "having many values to have them all as a list");
        assertThat(FieldValues.tooManyMessage("Host", true))
                .isEqualTo("The field 'Host' had more than one value, but only its first is used. The field was set "
                           + "as having many values after the query's field types were read, so run the query again "
                           + "to have them all as a list");
    }
}
