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

/// The verification dashboard's columns, checked and defaulted.
class TestDashboardColumns {

    private static final FieldPlan PLAN = FieldPlan.of("elasticsearch", "x", "@timestamp", List.of(
            PlannedField.of("StreamId", "id", "@StreamId"),
            PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
            PlannedField.of("observer.product", "keyword", "EventSource/System/Name"),
            PlannedField.of("user.name", "keyword", "EventSource/User/Id"),
            PlannedField.of("event.code", "keyword", "EventDetail/TypeId"),
            PlannedField.of("event.action", "keyword", "EventDetail/TypeId"),
            PlannedField.of("host.name", "keyword", "EventSource/Device/HostName"),
            PlannedField.of("message", "text", "EventDetail/Description"),
            PlannedField.of("source.ip", "ip", "EventSource/Client/IPAddress")));
    private static final List<String> LISTED = List.of("@timestamp", "EventId", "StreamId", "event.action",
            "event.code", "host.name", "message", "observer.product", "source.ip", "user.name");

    @Test
    void aSuggestionIsCheckedAgainstTheIndexsFields() {
        final DashboardColumns.Checked checked = DashboardColumns.check(List.of("@timestamp", "Event.Code",
                "EventSource/User/Id", "ip", "name", "event.type"), LISTED, PLAN.leafFields());

        // Another case, an Events path, the one field a last part names; 'name' ends two fields, event.type none.
        assertThat(checked.columns()).containsExactly("@timestamp", "event.code", "user.name", "source.ip");
        assertThat(checked.said()).containsExactly("Event.Code -> event.code", "EventSource/User/Id -> user.name",
                "ip -> source.ip", "name dropped (not a field of the index)",
                "event.type dropped (not a field of the index)");
        // Fields not known: taken as given.
        assertThat(DashboardColumns.check(List.of("x"), List.of(), List.of()).columns()).containsExactly("x");
    }

    @Test
    void theDefaultIsTheTimeEventCodeAndActionUserHostAndMessage() {
        assertThat(DashboardColumns.defaults(PLAN, "@timestamp", LISTED)).containsExactly("@timestamp", "event.code",
                "event.action", "user.name", "host.name", "message");
        // With no plan, by name.
        assertThat(DashboardColumns.defaults(null, "@timestamp", LISTED)).containsExactly("@timestamp",
                "event.code", "event.action", "user.name", "host.name", "message");
    }

    @Test
    void theIndexsOtherFieldsAreOfferedToAdd() {
        assertThat(DashboardColumns.others(List.of("@timestamp", "user.name"), PLAN, LISTED))
                .containsExactly("observer.product", "event.code", "event.action", "host.name", "message",
                        "source.ip");
    }
}
