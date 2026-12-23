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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/// A plan drafted from the user's example, as fields are given for it.
class TestExamplePlans {

    private static final String RECIPIENT = "EventDetail/Send/Destination/User/Id";
    private static final Map<String, Object> EXAMPLE = Map.of("template", Map.of("mappings", Map.of("properties",
            Map.of("SourceIp", Map.of("type", "ip"), "Email", Map.of("type", "object", "properties", Map.of(
                    "Recipient", Map.of("type", "object", "properties", Map.of("Id", Map.of("type", "keyword",
                            "ignore_above", 256)))))))));

    @Test
    void aGivenFieldTakesOverItsPathFromTheToolsFieldOnly() {
        final List<PlannedField> fields = new ArrayList<>(List.of(PlannedField.of("UserId", "keyword", RECIPIENT),
                PlannedField.of("Email.Recipient.Id", "keyword", RECIPIENT),
                PlannedField.of("HostName", "keyword", "EventSource/Device/HostName")));
        final List<String> notes = new ArrayList<>();

        ExamplePlans.takeOverPaths(fields, List.of("Email.Recipient.Id", "Missing"), notes);

        assertThat(fields).extracting(PlannedField::name).containsExactly("Email.Recipient.Id", "HostName");
        assertThat(notes).containsExactly("'Email.Recipient.Id' takes over " + RECIPIENT + " from ['UserId'], so "
                                          + "the path is indexed once");
    }

    @Test
    void twoGivenFieldsReadingOnePathAreBothKept() {
        final List<PlannedField> fields = new ArrayList<>(List.of(PlannedField.of("A", "keyword", RECIPIENT),
                PlannedField.of("B", "keyword", RECIPIENT)));

        ExamplePlans.takeOverPaths(fields, List.of("A", "B"), new ArrayList<>());

        assertThat(fields).extracting(PlannedField::name).containsExactly("A", "B");
    }

    @Test
    void anAmendedFieldTheExampleMapsIsTypedAsTheExampleTypesIt() {
        final FieldPlan plan = FieldPlan.of("elasticsearch", "mail-v1", "EventTime", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"),
                PlannedField.of("SourceIp", "keyword", "EventSource/Client/IPAddress"),
                PlannedField.of("ClientIPAddress", "ip", "EventSource/Client/IPAddress"),
                PlannedField.of("Other", "keyword", "EventSource/User/Id")));
        final List<String> notes = new ArrayList<>();

        final FieldPlan paired = ExamplePlans.pairedWithExample(plan, List.of("SourceIp", "Other"), EXAMPLE, notes);

        assertThat(paired.fields()).extracting(PlannedField::name, PlannedField::type)
                .containsExactly(tuple("StreamId", "id"),
                        tuple("SourceIp", "ip"),
                        tuple("Other", "keyword"));
        assertThat(notes).contains("'SourceIp' typed ip, as the example maps it, not keyword");
    }

    @Test
    void theNamesAChangeGivesLeaveOutThoseItRemovesAndAnythingElse() {
        assertThat(ExamplePlans.changedNames(Map.of("fields", List.of(Map.of("name", "A", "source", "x"),
                Map.of("name", "B", "remove", true), "not a field")))).containsExactly("A");
        assertThat(ExamplePlans.changedNames(Map.of("drop_when", List.of("x")))).isEmpty();
        assertThat(ExamplePlans.changedNames(null)).isEmpty();
    }

    @Test
    void anExampleNeedsTimestampOnlyAsADataStreamOrMappingIt() {
        assertThat(ExamplePlans.timestamped(EXAMPLE)).isFalse();
        assertThat(ExamplePlans.timestamped(Map.of("data_stream", Map.of()))).isTrue();
        assertThat(ExamplePlans.timestamped(Map.of("template", Map.of("mappings", Map.of("properties",
                Map.of("@timestamp", Map.of("type", "date"))))))).isTrue();
    }
}
