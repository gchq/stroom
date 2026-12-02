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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.PlannedField;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/// The planned fields an indexing pipeline's documents leave empty, as step_sample says them: seen in an eval, it
/// said "clean" while every document left each Data field empty.
class TestEmptyFields {

    private static final FieldPlan PLAN = FieldPlan.of("elasticsearch", "ecs-acme-v1", "@timestamp", List.of(
            PlannedField.of("StreamId", "id", "@StreamId"),
            PlannedField.of("user.name", "keyword", "EventSource/User/Id"),
            PlannedField.of("acme.nat_ip", "ip", "EventDetail/*/Data[@Name='nat_ip']/@Value"),
            PlannedField.of("acme.zone", "keyword", "EventDetail/Network/Permit/Data[@Name='zone']")));

    @Test
    void aPlannedFieldNoDocumentHoldsAValueForIsSaid() {
        final EmptyFields empty = EmptyFields.of(PLAN);

        empty.add(documents("<map><number key=\"StreamId\">1</number><map key=\"user\"><string key=\"name\">ann"
                            + "</string></map><map key=\"acme\"><string key=\"zone\"></string></map></map>"));
        empty.add(documents("<map><number key=\"StreamId\">2</number><map key=\"acme\"><string key=\"nat_ip\">"
                            + "10.0.0.1</string></map></map><map><number key=\"StreamId\">3</number></map>"));

        assertThat(empty.documents()).isEqualTo(3);
        // An empty string is no value.
        assertThat(empty.alwaysEmpty()).containsExactly(
                "acme.zone <- EventDetail/Network/Permit/Data[@Name='zone']");
    }

    @Test
    void nothingIsSaidWithoutADocumentOrAPlan() {
        final EmptyFields empty = EmptyFields.of(PLAN);
        empty.add("");
        empty.add("<Events xmlns=\"event-logging:3\"/>".substring(0, 10));

        assertThat(empty.alwaysEmpty()).isEmpty();
        assertThat(EmptyFields.of(null)).isNull();
    }

    @Test
    void anArrayOfValuesWithOneValueFillsItsField() {
        final EmptyFields empty = EmptyFields.of(FieldPlan.of("elasticsearch", "x", "@timestamp", List.of(
                PlannedField.of("tags", "keyword", "EventDetail/Data/@Value"))));

        empty.add(documents("<map><array key=\"tags\"><string>a</string></array></map>"));

        assertThat(empty.alwaysEmpty()).isEmpty();
    }

    // Nested Data with varying names (2026-12-02): a flattened field holds an object of its keys.
    @Test
    void aFlattenedFieldIsFilledByAnyKeyBelowIt() {
        final EmptyFields empty = EmptyFields.of(FieldPlan.of("elasticsearch", "x", "@timestamp", List.of(
                PlannedField.of("after.details", PlannedField.FLATTENED, "EventDetail/Update/After/User/"
                                                                         + "Data[@Name='Details']"),
                PlannedField.of("after.other", PlannedField.FLATTENED, "EventDetail/Update/After/User/"
                                                                       + "Data[@Name='Other']"))));

        empty.add(documents("<map><map key=\"after\"><map key=\"details\"><string key=\"UserType\">Member</string>"
                            + "</map></map></map>"));

        assertThat(empty.alwaysEmpty()).containsExactly(
                "after.other <- EventDetail/Update/After/User/Data[@Name='Other']");
    }

    private static String documents(final String maps) {
        return "<?xml version=\"1.1\" encoding=\"UTF-8\"?><array xmlns=\"http://www.w3.org/2005/xpath-functions\">"
               + maps + "</array>";
    }
}
