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

import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.processing.ProcessorFilterAccess;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.validation.EventChecks;
import stroom.ai.impl.tools.validation.EventStreams;
import stroom.ai.impl.tools.validation.XsltChecks;
import stroom.docref.DocRef;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaRow;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.processor.shared.ProcessorFilter;
import stroom.processor.shared.QueryData;
import stroom.query.api.ExpressionOperator;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;

/// check_events, the tool: the schema and quality checks together, the events of streams read by the tool, and
/// Events that pass recorded as validated (the checks themselves are [EventChecks]'s, and reading the streams
/// [EventStreams]', tested with them).
class TestCheckEventsTool {

    private static final String EVENT = """
            <?xml version="1.1" encoding="UTF-8"?><Events xmlns="event-logging:3"
             xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
             xsi:schemaLocation="event-logging:3 file://event-logging-v9.9.9.xsd" Version="9.9.9"><Event>
            <EventTime><TimeCreated>2026-09-28T10:00:00.000Z</TimeCreated></EventTime>
            <EventSource><System><Name>ACME</Name><Environment>Dev</Environment></System><Generator>g</Generator>
            <Device><HostName>ws01</HostName></Device></EventSource>
            <EventDetail><TypeId>Logon</TypeId><Authenticate><Action>Logon</Action></Authenticate></EventDetail>
            </Event></Events>""";
    private static final String SYSTEM_ID = "file://event-logging-v9.9.9.xsd";
    private static final DocRef P = new DocRef(PipelineDoc.TYPE, "p", "Acme");
    private static final String NATIONALITY = "Event/EventSource/User/UserDetails/Nationality";

    private final BuildWorld world = new BuildWorld();
    private final EventChecks eventChecks = Mockito.mock(EventChecks.class);
    private final EventStreams eventStreams = Mockito.mock(EventStreams.class);
    private final StreamReader streamReader = Mockito.mock(StreamReader.class);
    private final BuildPlan plan = new BuildPlan(new FakeBuildFacts(), world.guard(),
            new Consent(() -> Mockito.mock(AiAuditLog.class)), new BuildMemory());
    private final CheckEventsTool tool = new CheckEventsTool(eventChecks, eventStreams, streamReader,
            world.documentAccess, world.records(), plan, Mockito.mock(EventVersions.class));

    @Test
    void itTakesARunSlotAsTheOtherToolsThatReadStreamsDo() {
        // Before, it read and validated Events streams over /mcp without one, unlike summarise_streams.
        assertThat(tool.usesRunSlot()).isTrue();
    }

    @Test
    void eventsArePassedOnlyWhenTheyPassTheSchemaAndTheQualityRules() {
        valid(true, SYSTEM_ID);
        assertThat(call(Map.of("events_xml", EVENT)).get("ok")).isEqualTo(true);

        // Valid against the schema, but with no Device.
        final Map<String, Object> result = call(Map.of("events_xml", EVENT.replace(
                "<Device><HostName>ws01</HostName></Device>", "")));
        assertThat(result.get("ok")).isEqualTo(false);
        assertThat(((Map<?, ?>) ((Map<?, ?>) result.get("quality")).get("rules")).keySet().stream()
                .map(String::valueOf)
                .toList()).containsExactly("device");
        assertThat(((Map<?, ?>) result.get("schema")).get("valid")).isEqualTo(true);
    }

    @Test
    void aRecordsSourceIsValidatedAsWhatItIsWithoutTheEventRules() {
        valid(true, "file://records-v2.0.xsd");

        final Map<String, Object> result = call(Map.of("events_xml",
                "<records xmlns=\"records:2\"><record/></records>"));

        assertThat(result.get("ok")).isEqualTo(true);
        assertThat(String.valueOf(((Map<?, ?>) result.get("quality")).get("note"))).contains("quality rules");
    }

    @Test
    void eventsSentHtmlEscapedAreReadUnescapedAndSaidSo() {
        valid(true, SYSTEM_ID);

        final Map<String, Object> result = call(Map.of("events_xml", EVENT.replace("&", "&amp;")
                .replace("<", "&lt;").replace(">", "&gt;")));

        assertThat(result.get("ok")).isEqualTo(true);
        assertThat(result.get("note")).isEqualTo(XsltChecks.ESCAPED);
    }

    @Test
    void checkEventsReadsTheEventsStreamsItself() {
        // Qwen in VS Code read 50 processed events back 23 at a time, 47 s a read, to send them to check_events.
        final Map<Long, Map<String, Object>> read = new LinkedHashMap<>();
        read.put(42L, Map.of("checked", 3, "records", 3));
        Mockito.when(eventStreams.read(List.of(42L), CheckEventsTool.MAX_RECORDS))
                .thenReturn(new EventStreams.Read(EVENT, read));
        Mockito.when(eventChecks.validateEvents(anyString(), any(), anyMap()))
                .thenReturn(schemaResult(false, SYSTEM_ID, 1));

        final Map<String, Object> result = call(Map.of("stream_ids", List.of(42)));

        assertThat(result.get("read")).isEqualTo(Map.of("42", Map.of("checked", 3, "records", 3)));
        assertThat(((Map<?, ?>) result.get("schema")).get("valid")).isEqualTo(false);
        assertThat(((Map<?, ?>) result.get("schema")).get("error_count")).isEqualTo(1);
        assertThat(result).doesNotContainKey("recorded_for");
    }

    @Test
    void aValueItsRecordHeldWholeIsNotSaidToRunOnAndOneItDidntIs() {
        // 2026-12-04: an audit message holding " - " and quotes, read whole from its own field, held indexing.
        final String message = "Report RS_SE38 started - variant \"DEFAULT\", 3 lines";
        final String described = EVENT.replace("<TypeId>Logon</TypeId>", "<TypeId>Logon</TypeId><Description>"
                                                                         + message + "</Description>");
        final Map<Long, Map<String, Object>> read = new LinkedHashMap<>();
        read.put(42L, Map.of("checked", 1, "records", 1));
        Mockito.when(eventStreams.read(List.of(42L), CheckEventsTool.MAX_RECORDS))
                .thenReturn(new EventStreams.Read(described, read));
        valid(true, SYSTEM_ID);
        final RecordFieldValues recordValues = Mockito.mock(RecordFieldValues.class);
        Mockito.when(recordValues.of(List.of(42L))).thenReturn(Set.of(message, "SE38"));

        final Map<String, Object> byShape = call(Map.of("stream_ids", List.of(42)));
        tool.setRecordValues(() -> recordValues);
        final Map<String, Object> byRecords = call(Map.of("stream_ids", List.of(42)));
        Mockito.when(recordValues.of(List.of(42L))).thenReturn(Set.of(message + " - Duration 5", "SE38"));
        final Map<String, Object> partOfAField = call(Map.of("stream_ids", List.of(42)));
        // events_xml has no records to judge by.
        final Map<String, Object> sent = call(Map.of("events_xml", described));

        assertThat(byShape.get("ok")).isEqualTo(false);
        assertThat(byRecords.get("ok")).isEqualTo(true);
        assertThat(partOfAField.get("ok")).isEqualTo(false);
        assertThat(sent.get("ok")).isEqualTo(false);
    }

    @Test
    void eventsXmlOrStreamIdsNotBoth() {
        for (final Map<String, Object> arguments : List.<Map<String, Object>>of(
                Map.of("events_xml", EVENT, "stream_ids", List.of(42)), Map.of())) {
            final ToolResult result = ShownFirst.execute(tool, BuildToolCalls.call(CheckEventsTool.NAME,
                    JsonUtil.writeValueAsString(arguments, false)), BuildToolCalls.context());
            assertThat(result.isError()).isTrue();
            assertThat(result.text()).isEqualTo("Give events_xml (an <Events> document) or stream_ids (Events "
                                                + "streams), not both");
        }
    }

    @Test
    void eventsThatPassAreRecordedAsValidatedWithThePlansNextStep() {
        // The plan moves on from here too (seen in testing: the agent's checklist stayed on processing).
        PipelineLayers.given(world.pipelineService, P.getUuid(), PipelineLayers.of(PipelineLayers.layer(P.getUuid())
                .chain("xsltFilter", "XSLTFilter", "streamAppender", "StreamAppender")));
        world.inBuild("acme-v1", PipelineDoc.TYPE, P.getName(), P.getUuid());
        streamsFrom(P.getUuid());
        valid(true, SYSTEM_ID);

        final Map<String, Object> result = call(Map.of("stream_ids", "42"));

        assertThat(result.get("ok")).isEqualTo(true);
        assertThat(result.get("recorded_for")).isEqualTo(List.of("Acme"));
        assertThat(world.records().validated(P)).isTrue();
        assertThat(result).containsKey("next");
        assertThat(result.get("done")).isEqualTo(false);
    }

    @Test
    void eventsOlderThanThePipelinesCodeAreRefusedNamingTheReprocess() {
        // Decided by the user (2026-12-01), seen in eval 142: the TextConverter changed after processing, and
        // check_events passed the old Events, recording the new code as validated.
        inBuildWithCode(5_000L);
        streamsFrom(P.getUuid());
        Mockito.when(streamReader.meta(42L)).thenReturn(Meta.builder().id(42L).typeName("Events").parentDataId(7L)
                .pipelineUuid(P.getUuid()).createMs(4_000L).build());
        valid(true, SYSTEM_ID);
        tool.setFreshness(() -> new EventsFreshness(world.pipelineShapes, world.documentAccess, null, world::guard,
                () -> streamReader, world::records));

        final ToolResult result = ShownFirst.execute(tool, BuildToolCalls.call(CheckEventsTool.NAME,
                JsonUtil.writeValueAsString(Map.of("stream_ids", List.of(42)), false)), BuildToolCalls.context());

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).startsWith("Nothing checked: Events stream(s) [42] of pipeline 'Acme' were made "
                                             + "before its code last changed")
                .contains("reprocess_streams pipeline_uuid=p stream_ids=[7]");
        assertThat(world.records().validated(P)).isFalse();

        // Made since the change: checked and recorded.
        Mockito.when(streamReader.meta(42L)).thenReturn(Meta.builder().id(42L).typeName("Events").parentDataId(7L)
                .pipelineUuid(P.getUuid()).createMs(6_000L).build());
        assertThat(call(Map.of("stream_ids", List.of(42))).get("ok")).isEqualTo(true);
        assertThat(world.records().validated(P)).isTrue();
    }

    @Test
    void aFailedCheckIsRecordedUntilACheckOfTheSameCodePasses() {
        inBuildWithCode(5_000L);
        streamsFrom(P.getUuid());
        valid(false, SYSTEM_ID);

        final Map<String, Object> failed = call(Map.of("stream_ids", List.of(42)));

        assertThat(failed.get("ok")).isEqualTo(false);
        assertThat(String.valueOf(failed.get("indexing_held"))).contains("'Acme'");
        assertThat(world.records().checkFailed(P)).contains(List.of(42L));

        valid(true, SYSTEM_ID);
        call(Map.of("stream_ids", List.of(42)));
        assertThat(world.records().checkFailed(P)).isEmpty();
    }

    @Test
    void aFailedCheckNamesTheIndexingFiltersStillReadingThePipelinesEventsAndStopsNone() {
        // Decided by the user (2026-12-02; L-03 in a review): the hold stops new indexing filters and reprocessing
        // only. An enabled indexing filter reading the pipeline's Events by what they are keeps indexing them, so
        // the reply names it, and says so, rather than saying indexing is refused; it is never disabled.
        inBuildWithCode(5_000L);
        streamsFrom(P.getUuid());
        valid(false, SYSTEM_ID);
        final DocRef index = new DocRef(PipelineDoc.TYPE, "ix", "Acme-Index");
        PipelineLayers.given(world.pipelineService, index.getUuid(), PipelineLayers.of(PipelineLayers.layer(
                index.getUuid()).chain("xsltFilter", "XSLTFilter", "elasticIndexingFilter", "ElasticIndexingFilter")));
        world.inBuild("acme-v1", PipelineDoc.TYPE, index.getName(), index.getUuid());
        final ProcessorFilterAccess access = Mockito.mock(ProcessorFilterAccess.class);
        final ExpressionOperator byPipeline = ProcessorFilterWrites.allOf(List.of(
                ProcessorFilterWrites.term("Type", "Events"), ProcessorFilterWrites.pipelineTerm(P)));
        final List<ProcessorFilter> filters = List.of(
                filter(31, true, byPipeline),
                filter(32, true, ProcessorFilterWrites.allOf(List.of(ProcessorFilterWrites.anyOf(List.of(42L)),
                        ProcessorFilterWrites.pipelineTerm(P)))),
                filter(33, false, byPipeline));
        Mockito.when(access.filtersOf(any())).thenAnswer(inv -> index.getUuid().equals(
                ((DocRef) inv.getArgument(0)).getUuid())
                ? new ProcessorFilterAccess.Filters(filters, null)
                : new ProcessorFilterAccess.Filters(List.of(), null));
        final IndexingHolds holds = new IndexingHolds(world.records(), streamReader, world.documentAccess,
                world.guard(), world.pipelineShapes);
        holds.setFilterAccess(access);
        tool.setHolds(() -> holds);

        final Map<String, Object> failed = call(Map.of("stream_ids", List.of(42)));

        assertThat(String.valueOf(failed.get("indexing_held"))).startsWith("New indexing of the Events of 'Acme' "
                                                                           + "(create_processor_filter, "
                                                                           + "reprocess_streams of an indexing "
                                                                           + "pipeline) is refused");
        assertThat(String.valueOf(failed.get("indexing_running")))
                .isEqualTo("Enabled filter 31 of 'Acme-Index' reads these Events by their pipeline, not by stream "
                           + "id, and keeps indexing them as they are written, these failing ones too: the hold "
                           + "above stops new filters and reprocessing only.");
        assertThat(filters).allSatisfy(filter -> assertThat(filter.isEnabled()).isEqualTo(filter.getId() != 33));

        // None running: nothing said of it.
        Mockito.doReturn(new ProcessorFilterAccess.Filters(List.of(), null)).when(access).filtersOf(any());
        assertThat(call(Map.of("stream_ids", List.of(42)))).doesNotContainKey("indexing_running");
    }

    private static ProcessorFilter filter(final int id, final boolean enabled, final ExpressionOperator expression) {
        return ProcessorFilter.builder().id(id).pipelineUuid("ix").enabled(enabled)
                .queryData(QueryData.builder().expression(expression).build()).build();
    }

    @Test
    void eventsOfAPipelineOutsideABuildAreNotRecorded() {
        PipelineLayers.given(world.pipelineService, P.getUuid(), PipelineLayers.of(PipelineLayers.layer(P.getUuid())
                .chain("xsltFilter", "XSLTFilter")));
        world.add(PipelineDoc.TYPE, P.getName(), world.folder("System/Feeds").uuid, P.getUuid());
        streamsFrom(P.getUuid());
        valid(true, SYSTEM_ID);

        final Map<String, Object> result = call(Map.of("stream_ids", List.of(42)));

        assertThat(result.get("ok")).isEqualTo(true);
        assertThat(result.get("recorded_for")).isEqualTo(List.of());
        assertThat(result).doesNotContainKey("next");
    }

    @Test
    void eventsThatCantBeCheckedAreRefusedSayingWhy() {
        Mockito.when(eventChecks.validateEvents(anyString(), any(), anyMap()))
                .thenThrow(new ToolRefusal("Events XML is not well-formed XML: oops"));

        final ToolResult result = ShownFirst.execute(tool, BuildToolCalls.call(CheckEventsTool.NAME,
                JsonUtil.writeValueAsString(Map.of("events_xml", "<Events"), false)), BuildToolCalls.context());

        assertThat(result.isError()).isTrue();
        assertThat(result.text()).isEqualTo("Events XML is not well-formed XML: oops");
    }

    @Test
    void anEmptyElementTheUserAcceptsPassesTheCheckAndIndexingGoesOn() {
        // Seen (Azure onboarding): one empty Nationality in one event of ten, schema valid, failed the check and held
        // indexing, with no way to accept it.
        azure(nationalities(3));

        final Map<String, Object> failed = call(Map.of("stream_ids", List.of(42)));

        assertThat(failed.get("ok")).isEqualTo(false);
        assertThat(rules(failed)).containsOnlyKeys("empty_element");
        assertThat(((Map<?, ?>) rules(failed).get("empty_element")).get("paths"))
                .isEqualTo(List.of(NATIONALITY));
        assertThat(String.valueOf(failed.get("indexing_held"))).contains("accept_findings=[{rule, path}]");
        assertThat(holds().held(List.of(42L))).hasValueSatisfying(said -> assertThat(said)
                .contains("check_events accept_findings=[{rule, path}] (never a schema error)"));

        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        final Map<String, Object> accepted = call(Map.of("stream_ids", List.of(42), "accept_findings",
                List.of(Map.of("rule", "empty_element", "path", NATIONALITY))), user.context());

        assertThat(user.seen()).singleElement().satisfies(form -> assertThat(form)
                .contains("Accept 1 check_events finding(s) as expected for the Events of 'Acme', so check_events "
                          + "passes with them")
                .contains("empty_element at " + NATIONALITY + " (1 event(s))"));
        assertThat(accepted.get("ok")).isEqualTo(true);
        assertThat(rules(accepted)).isEmpty();
        assertThat(((Map<?, ?>) accepted.get("quality")).get("accepted"))
                .isEqualTo(Map.of("empty_element", Map.of(NATIONALITY, 1)));
        assertThat(accepted.get("recorded_for")).isEqualTo(List.of("Acme"));
        assertThat(world.records().validated(P)).isTrue();
        assertThat(world.records().checkFailed(P)).isEmpty();
        assertThat(holds().held(List.of(42L))).isEmpty();

        // Checked again, the acceptance holds for the same code, unasked.
        final BuildToolCalls.FormUser again = BuildToolCalls.user(Map.of("value", true));
        assertThat(call(Map.of("stream_ids", List.of(42)), again.context()).get("ok")).isEqualTo(true);
        assertThat(again.shown()).isEmpty();
    }

    @Test
    void aFindingAcceptedByItsPathWithPositionsIsTheSameFinding() {
        azure(nationalities(3));
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final Map<String, Object> accepted = call(Map.of("stream_ids", List.of(42), "accept_findings",
                List.of(Map.of("rule", "empty_element",
                        "path", "/Event[4]/EventSource/User[1]/UserDetails/Nationality"))), user.context());

        assertThat(accepted.get("ok")).isEqualTo(true);
    }

    @Test
    void aDeclinedFormKeepsTheCheckFailed() {
        azure(nationalities(3));

        final Map<String, Object> result = call(Map.of("stream_ids", List.of(42), "accept_findings",
                List.of(Map.of("rule", "empty_element", "path", NATIONALITY))), BuildToolCalls.declining().context());

        assertThat(result.get("ok")).isEqualTo(false);
        assertThat(String.valueOf(result.get("not_accepted"))).contains("Accept 1 check_events finding(s)");
        assertThat(rules(result)).containsOnlyKeys("empty_element");
        assertThat(world.records().validated(P)).isFalse();
        assertThat(world.records().checkFailed(P)).contains(List.of(42L));
    }

    @Test
    void aChangeOfTheCodeAfterAnAcceptanceAsksAgain() {
        azure(nationalities(3));
        call(Map.of("stream_ids", List.of(42), "accept_findings",
                List.of(Map.of("rule", "empty_element", "path", NATIONALITY))),
                BuildToolCalls.user(Map.of("value", true)).context());

        world.docs.put("x", ((XsltDoc) world.docs.get("x")).copy()
                .data("<xsl:stylesheet><xsl:template name=\"v2\"/></xsl:stylesheet>").build());

        assertThat(call(Map.of("stream_ids", List.of(42))).get("ok")).isEqualTo(false);
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));
        assertThat(call(Map.of("stream_ids", List.of(42), "accept_findings",
                List.of(Map.of("rule", "empty_element", "path", NATIONALITY))), user.context()).get("ok"))
                .isEqualTo(true);
        assertThat(user.shown()).hasSize(1);
    }

    @Test
    void schemaErrorsAreNeverAccepted() {
        azure(nationalities(3));
        Mockito.when(eventChecks.validateEvents(anyString(), any(), anyMap()))
                .thenReturn(schemaResult(false, SYSTEM_ID, 1));
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final Map<String, Object> result = call(Map.of("stream_ids", List.of(42), "accept_findings",
                List.of(Map.of("rule", "empty_element", "path", NATIONALITY))), user.context());

        assertThat(result.get("ok")).isEqualTo(false);
        assertThat(String.valueOf(result.get("not_accepted"))).contains("schema errors, which can't be accepted");
        assertThat(user.shown()).isEmpty();
        assertThat(world.records().validated(P)).isFalse();
    }

    @Test
    void aFindingOfAnotherPathOrRuleStillFails() {
        // Nationality accepted; an empty Email in another event isn't.
        azure(nationalities(3).replace("<Id>bob1@example.com</Id>", "<Id>bob1@example.com</Id><EmailAddress/>"));
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final Map<String, Object> result = call(Map.of("stream_ids", List.of(42), "accept_findings",
                List.of(Map.of("rule", "empty_element", "path", NATIONALITY),
                        Map.of("rule", "device", "path", NATIONALITY))), user.context());

        assertThat(user.shown()).singleElement().satisfies(form -> assertThat(form)
                .contains("Accept 1 check_events finding(s)"));
        assertThat(result.get("ok")).isEqualTo(false);
        assertThat(((Map<?, ?>) rules(result).get("empty_element")).get("paths"))
                .isEqualTo(List.of("Event/EventSource/User/EmailAddress"));
        assertThat(((Map<?, ?>) result.get("quality")).get("accepted"))
                .isEqualTo(Map.of("empty_element", Map.of(NATIONALITY, 1)));
        assertThat(world.records().validated(P)).isFalse();
        assertThat(world.records().checkFailed(P)).contains(List.of(42L));
    }

    @Test
    void findingsNotFoundAreNotAskedAndAMalformedOneIsRefused() {
        azure(nationalities(3));
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("value", true));

        final Map<String, Object> result = call(Map.of("stream_ids", List.of(42), "accept_findings",
                List.of(Map.of("rule", "empty_element", "path", "Event/EventSource/Device/HostName"))),
                user.context());

        assertThat(result.get("ok")).isEqualTo(false);
        assertThat(String.valueOf(result.get("not_accepted"))).contains("none of accept_findings is among");
        assertThat(user.shown()).isEmpty();
        final ToolResult refused = ShownFirst.execute(tool, BuildToolCalls.call(CheckEventsTool.NAME,
                JsonUtil.writeValueAsString(Map.of("stream_ids", List.of(42), "accept_findings",
                        List.of("empty_element")), false)), BuildToolCalls.context());
        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).contains("accept_findings[0] must be an object with a rule and a path");
        assertThat(tool.isReadOnly(BuildToolCalls.call(CheckEventsTool.NAME, "{\"stream_ids\": [42]}"))).isTrue();
        assertThat(tool.isReadOnly(BuildToolCalls.call(CheckEventsTool.NAME,
                "{\"stream_ids\": [42], \"accept_findings\": []}"))).isFalse();
    }

    // The build's pipeline P, which wrote stream 42 holding these events, checked by a tool that reads the code and
    // asks in forms.
    private void azure(final String events) {
        inBuildWithCode(5_000L);
        final Map<Long, Map<String, Object>> read = new LinkedHashMap<>();
        read.put(42L, Map.of("checked", 10, "records", 10));
        Mockito.when(eventStreams.read(List.of(42L), CheckEventsTool.MAX_RECORDS))
                .thenReturn(new EventStreams.Read(events, read));
        Mockito.when(streamReader.metaRow(anyLong())).thenReturn(Optional.of(new MetaRow(Meta.builder().id(42)
                .typeName("Events").pipelineUuid(P.getUuid()).build(), null, Map.of())));
        // Schema valid (the schema is a mock here: Nationality is an optional string, so empty is valid).
        valid(true, SYSTEM_ID);
        tool.setFreshness(() -> new EventsFreshness(world.pipelineShapes, world.documentAccess, null, world::guard,
                () -> streamReader, world::records));
        tool.setConsent(new Consent(() -> Mockito.mock(AiAuditLog.class)));
    }

    // Ten events, the one at this index with an empty Nationality.
    private static String nationalities(final int emptyAt) {
        final StringBuilder events = new StringBuilder("<?xml version=\"1.1\" encoding=\"UTF-8\"?><Events "
                                                       + "xmlns=\"event-logging:3\" Version=\"4.0.0\">");
        for (int i = 0; i < 10; i++) {
            events.append("<Event><EventTime><TimeCreated>2026-12-01T10:00:00.000Z</TimeCreated></EventTime>"
                          + "<EventSource><System><Name>Azure AD</Name><Environment>Prod</Environment></System>"
                          + "<Generator>Azure</Generator><Device><HostName>login.example.com</HostName></Device>"
                          + "<User><Id>bob" + i + "@example.com</Id><UserDetails>")
                    .append(i == emptyAt
                            ? "<Nationality/>"
                            : "<Nationality>AU</Nationality>")
                    .append("</UserDetails></User></EventSource><EventDetail><TypeId>SignIn</TypeId><Authenticate>"
                            + "<Action>Logon</Action></Authenticate></EventDetail></Event>");
        }
        return events.append("</Events>").toString();
    }

    private IndexingHolds holds() {
        return new IndexingHolds(world.records(), streamReader, world.documentAccess, world.guard(),
                world.pipelineShapes);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> rules(final Map<String, Object> result) {
        return (Map<String, Object>) ((Map<?, ?>) result.get("quality")).get("rules");
    }

    private Map<String, Object> call(final Map<String, Object> arguments,
                                     final ToolCallContext context) {
        return BuildToolCalls.json(ShownFirst.execute(tool, BuildToolCalls.call(CheckEventsTool.NAME,
                JsonUtil.writeValueAsString(arguments, false)), context).text());
    }

    // The build's pipeline P, its XSLT saved at this time.
    private void inBuildWithCode(final long xsltSavedMs) {
        final DocRef xslt = new DocRef(XsltDoc.TYPE, "x", "Acme-Translation");
        PipelineLayers.given(world.pipelineService, P.getUuid(), PipelineLayers.of(PipelineLayers.layer(P.getUuid())
                .chain("xsltFilter", "XSLTFilter", "streamAppender", "StreamAppender")
                .property("xsltFilter", "xslt", xslt)));
        world.inBuild("acme-v1", PipelineDoc.TYPE, P.getName(), P.getUuid());
        world.docs.put("x", XsltDoc.builder().uuid("x").name(xslt.getName()).data("<xsl:stylesheet/>")
                .updateTimeMs(xsltSavedMs).build());
    }

    private void streamsFrom(final String pipelineUuid) {
        final Map<Long, Map<String, Object>> read = new LinkedHashMap<>();
        read.put(42L, Map.of("checked", 1, "records", 1));
        Mockito.when(eventStreams.read(List.of(42L), CheckEventsTool.MAX_RECORDS))
                .thenReturn(new EventStreams.Read(EVENT, read));
        Mockito.when(streamReader.metaRow(anyLong())).thenReturn(Optional.of(new MetaRow(Meta.builder().id(42)
                .typeName("Events").pipelineUuid(pipelineUuid).build(), null, Map.of())));
    }

    private void valid(final boolean valid, final String systemId) {
        Mockito.when(eventChecks.validateEvents(anyString(), any(), anyMap()))
                .thenReturn(schemaResult(valid, systemId, 0));
    }

    private static Map<String, Object> schemaResult(final boolean valid, final String systemId, final int errors) {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("valid", valid);
        result.put("schema", systemId);
        result.put("error_count", errors);
        result.put("errors", List.of());
        return result;
    }

    private Map<String, Object> call(final Map<String, Object> arguments) {
        return BuildToolCalls.json(ShownFirst.execute(tool, BuildToolCalls.call(CheckEventsTool.NAME,
                JsonUtil.writeValueAsString(arguments, false)), BuildToolCalls.context()).text());
    }
}
