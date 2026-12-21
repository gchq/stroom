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

package stroom.query.api.datasource;

import stroom.query.api.ExpressionTerm;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TestFieldType {

    // The constant DATE is kept, as older Stroom and proxies read the type by the name of its constant.
    @Test
    void dateIsShownAsDatetime() {
        assertThat(FieldType.DATE.getDisplayValue()).isEqualTo("Datetime");
        assertThat(FieldType.DATE.getShortTypeName()).isEqualTo("datetime");
        assertThat(FieldType.DATE.name()).isEqualTo("DATE");
    }

    @Test
    void ipAddressIsAnyIpAddress() {
        assertThat(FieldType.IPV4_ADDRESS.getDisplayValue()).isEqualTo("IP address");
        assertThat(FieldType.IPV4_ADDRESS.name()).isEqualTo("IPV4_ADDRESS");
    }

    // A name saved before the types were renamed still finds them.
    @Test
    void oldNamesStillFindTheirTypes() {
        assertThat(FieldType.fromTypeName("Date")).isEqualTo(FieldType.DATE);
        assertThat(FieldType.fromTypeName("date")).isEqualTo(FieldType.DATE);
        assertThat(FieldType.fromTypeName("Datetime")).isEqualTo(FieldType.DATE);
        assertThat(FieldType.fromTypeName("IpV4Address")).isEqualTo(FieldType.IPV4_ADDRESS);
        assertThat(FieldType.fromDisplayValue("IP address")).isEqualTo(FieldType.IPV4_ADDRESS);
    }

    @Test
    void newTypesAreFoundByName() {
        assertThat(FieldType.fromTypeName("Duration")).isEqualTo(FieldType.DURATION);
        assertThat(FieldType.fromTypeName("Decimal")).isEqualTo(FieldType.DECIMAL);
        assertThat(FieldType.fromTypeName("Day")).isEqualTo(FieldType.DAY);
        assertThat(FieldType.fromTypeName("Any")).isEqualTo(FieldType.ANY);
        assertThat(FieldType.fromTypeName("Json")).isEqualTo(FieldType.JSON);
        assertThat(FieldType.fromTypeName("Nothing")).isNull();
    }

    @ParameterizedTest
    @EnumSource(FieldType.class)
    void everyTypeIsFoundByItsIdAndName(final FieldType type) {
        assertThat(FieldType.fromTypeId(type.getPrimitiveValue())).isEqualTo(type);
        assertThat(FieldType.fromTypeName(type.getTypeName())).isEqualTo(type);
    }

    @Test
    void idsAreDistinct() {
        final Set<Byte> ids = new HashSet<>();
        for (final FieldType type : FieldType.values()) {
            assertThat(ids.add(type.getPrimitiveValue())).as(type.name()).isTrue();
        }
    }

    // The new types are not numbers to the rules that compare as numbers, which would read a duration, a decimal or
    // a day as a long.
    @Test
    void newTypesAreNotNumeric() {
        assertThat(FieldType.DURATION.isNumeric()).isFalse();
        assertThat(FieldType.DECIMAL.isNumeric()).isFalse();
        assertThat(FieldType.DAY.isNumeric()).isFalse();
    }

    // JSON can't be searched by any index, so has no conditions, which is a set with none in it.
    @Test
    void jsonHasNoConditions() {
        assertThat(FieldType.JSON.isNumeric()).isFalse();
        assertThat(ConditionSet.getDefault(FieldType.JSON)).isEqualTo(ConditionSet.JSON);
        assertThat(ConditionSet.getSolr(FieldType.JSON)).isEqualTo(ConditionSet.JSON);
        assertThat(ConditionSet.getElastic(FieldType.JSON)).isEqualTo(ConditionSet.JSON);
        assertThat(ConditionSet.JSON.getConditionList()).isEmpty();
        for (final ExpressionTerm.Condition condition : ExpressionTerm.Condition.values()) {
            assertThat(ConditionSet.JSON.supportsCondition(condition)).isFalse();
        }
    }

    @Test
    void typeIsWrittenAsItsConstant() {
        assertThat(JsonUtil.writeValueAsString(FieldType.DAY, false)).isEqualTo("\"DAY\"");
        assertThat(JsonUtil.readValue("\"DATE\"", FieldType.class)).isEqualTo(FieldType.DATE);
    }
}
