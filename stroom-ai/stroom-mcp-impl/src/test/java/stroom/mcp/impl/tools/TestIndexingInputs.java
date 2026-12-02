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

import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.generation.FieldGroup;
import stroom.ai.impl.tools.generation.FieldMapping;
import stroom.ai.impl.tools.indexing.FieldPlan;
import stroom.ai.impl.tools.indexing.IndexingHelpers;
import stroom.ai.impl.tools.indexing.PlannedField;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.streams.StreamSummaries;
import stroom.meta.shared.Meta;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestIndexingInputs {

    // Eval case 134's StrongAuthenticationMethod, as Lane 11 writes it: a list of objects, a Data per position.
    private static final String NESTED = """
            <Events xmlns="event-logging:3"><Event><EventTime><TimeCreated>2026-11-20T08:16:49.863Z</TimeCreated>\
            </EventTime><EventDetail><TypeId>Update user</TypeId><Update><After><User>\
            <Id>ari</Id><Data Name="StrongAuthenticationMethod">\
            <Data Name="1"><Data Name="MethodType" Value="6"/><Data Name="Default" Value="true"/></Data>\
            <Data Name="2"><Data Name="MethodType" Value="7"/><Data Name="Default" Value="false"/></Data></Data>\
            <Data Name="AccountEnabled" Value="false"/></User></After></Update></EventDetail></Event></Events>""";

    @Test
    void eachNamedDataEntryIsCountedAsWellAsItsPath() {
        // Seen: every field read from EventDetail//Data[@Name='...']/@Value documented as "not in the sample", as
        // the population held the Data paths alone.
        final Map<String, Object> summary = Map.of(
                "path_population", Map.of("EventDetail/View/Data/@Value", 40.0),
                "data_names", Map.of("EventDetail/View/Data", Map.of("secret_id", 40.0, "ticket", 12.5)));

        assertThat(IndexingInputs.populationWithDataNames(summary))
                .containsEntry("EventDetail/View/Data/@Value", 40.0)
                .containsEntry("EventDetail/View/Data[@Name='secret_id']/@Value", 40.0)
                .containsEntry("EventDetail/View/Data[@Name='ticket']/@Value", 12.5);
        // The drafting's population is left as it was.
        assertThat(IndexingInputs.population(summary)).containsOnlyKeys("EventDetail/View/Data/@Value");
        assertThat(IndexingInputs.populationWithDataNames(Map.of())).isEmpty();
    }

    // Lane 11 (2026-12-02), eval case 134: StrongAuthenticationMethod's new value written as nested Data. Profiled
    // without its names, a plan reading it as it is held was said to be not populated and to miss the Data, and
    // each Data level was a populated path not mapped.
    @Test
    void aPlanReadingNestedDataAsTheEventsHoldItIsPopulatedReadAndMapped() {
        final String sam = "EventDetail/Update/After/User/Data[@Name='StrongAuthenticationMethod']";
        final Map<String, Object> summary = StreamSummaries.summariseEventRecords(List.of(NESTED), 200);
        final Map<String, Double> populated = IndexingInputs.populationWithDataNames(summary);
        final FieldPlan plan = FieldPlan.of("elasticsearch", "x", "@timestamp", List.of(
                PlannedField.of("StreamId", "id", "@StreamId"),
                PlannedField.of("EventId", "id", "@EventId"),
                PlannedField.of("@timestamp", "date", "EventTime/TimeCreated"),
                PlannedField.of("type_id", "keyword", "EventDetail/TypeId"),
                PlannedField.of("after.user.id", "keyword", "EventDetail/Update/After/User/Id"),
                PlannedField.of("after.account_enabled", "keyword",
                        "EventDetail/Update/After/User/Data[@Name='AccountEnabled']/@Value"),
                PlannedField.of("after.sam.method_type", "keyword", sam + "/Data/Data[@Name='MethodType']/@Value"),
                PlannedField.of("after.sam.default", "keyword",
                        sam + "/Data[@Name='2']/Data[@Name='Default']/@Value")));

        assertThat(IndexingHelpers.plannedNotPopulated(plan, populated)).isEmpty();
        assertThat(IndexingHelpers.dataSourceProblems(plan, populated)).isEmpty();
        // The flat Data's path is listed as ever; no level of the nested Data is.
        assertThat(IndexingHelpers.populatedNotMapped(plan, populated))
                .containsExactly("EventDetail/Update/After/User/Data");
    }

    @Test
    void theTypeIdsOfEachActionElementAreRead() {
        final Map<String, Object> summary = Map.of(StreamSummaries.TYPE_IDS_BY_ACTION,
                Map.of("View", Map.of("Secret-View", 9.2)));

        assertThat(IndexingInputs.byAction(summary).typeIds()).isEqualTo(Map.of("View", Map.of("Secret-View", 9.2)));
        assertThat(IndexingInputs.byAction(Map.of()).typeIds()).isEmpty();
    }

    @Test
    void theFieldsOfTheKeptTranslationMappingAreReadWithTheirGroups() {
        final Object mapping = ToolJson.loads("""
                {"input": "data_splitter",
                 "common": [{"path": "EventTime/TimeCreated", "field": "time"}],
                 "events": [{"name": "send", "fields": [
                   {"path": "EventDetail/TypeId", "value": "Send"},
                   {"path": "EventDetail/Send/Destination/User", "for_each": {"split": "recipients", "on": ","},
                    "as": "recipient",
                    "fields": [{"path": "Id", "item": true, "transform": "strip_domain"},
                               {"path": "Domain", "item": true, "transform": "domain"}]}]}]}""");
        final String description = KeptMapping.withMapping("Mail events", "translation", Map.of("mapping", mapping));

        final List<FieldGroup.Leaf> leaves = IndexingInputs.mappingFields(List.of(description, "No mapping",
                KeptMapping.withMapping("", "translation", Map.of("mapping", Map.of("input", "nonsense")))));

        assertThat(leaves).extracting(leaf -> leaf.entry().path()).containsExactly("EventTime/TimeCreated",
                "EventDetail/TypeId", "EventDetail/Send/Destination/User/Id",
                "EventDetail/Send/Destination/User/Domain");
        assertThat(leaves.get(2).groups()).extracting(FieldMapping::path)
                .containsExactly("EventDetail/Send/Destination/User");
        assertThat(IndexingInputs.mappingFields(List.of())).isEmpty();
    }

    @Test
    void eventsOlderThanTheirTranslationsCodeAreRefusedForATemplateAndSaidForADraft() {
        // Decided by the user (2026-12-01): refused where a verdict is recorded (the index template agreed or
        // checked over them), said where they are only read (an index plan drafted from them).
        final StreamReader streamReader = Mockito.mock(StreamReader.class);
        Mockito.when(streamReader.meta(6L)).thenReturn(Meta.builder().id(6L).typeName("Events").build());
        final IndexingInputs inputs = new IndexingInputs(streamReader, null, null, null, null);
        assertThat(inputs.oldEvents(List.of(6L), "again")).isEmpty();

        final EventsFreshness freshness = Mockito.mock(EventsFreshness.class);
        Mockito.when(freshness.oldSaid(Mockito.eq(List.of(6L)), Mockito.anyString())).thenReturn(Optional.of(
                "Events stream(s) [6] were made before its code last changed"));
        inputs.setFreshness(() -> freshness);

        assertThatThrownBy(() -> inputs.requireInput("ix", List.of(6L), null)).isInstanceOf(ToolRefusal.class)
                .hasMessageStartingWith("Events stream(s) [6] were made before its code last changed");
        assertThat(inputs.oldEvents(List.of(6L), "again")).isPresent();
        // requireEvents itself (draft_index_mapping's check of the stream type) doesn't refuse them.
        inputs.requireEvents(List.of(6L));
    }
}
