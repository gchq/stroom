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

package stroom.ai.impl.tools.streams;

import stroom.ai.impl.AiConfig;
import stroom.ai.impl.ErrorTriageConfig;
import stroom.ai.impl.ErrorTriageRuleConfig;
import stroom.ai.impl.tools.ToolTestFixture;
import stroom.ai.impl.tools.processing.AcceptedErrors;
import stroom.data.shared.StreamTypeNames;
import stroom.docref.DocRef;
import stroom.meta.shared.Meta;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.data.PipelineDataBuilder;
import stroom.pipeline.shared.data.PipelineElement;
import stroom.util.shared.Severity;
import stroom.util.shared.StoredError;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class TestStreamSummaries {

    private static final String EVENTS = "<Events xmlns=\"event-logging:3\">"
                                          + "<Event><EventDetail><TypeId>logon</TypeId><Authenticate>"
                                          + "<Action>Logon</Action><User><Id>alice</Id></User></Authenticate>"
                                          + "</EventDetail><Data Name=\"host\" Value=\"ws01\"/></Event>"
                                          + "<Event><EventDetail><TypeId>logon</TypeId><Authenticate>"
                                          + "<Action>Logoff</Action></Authenticate></EventDetail></Event>"
                                          + "</Events>";
    // Eval case 134's StrongAuthenticationMethod, as Lane 11 writes it: a list of objects, a Data per position.
    private static final String NESTED = """
            <Events xmlns="event-logging:3"><Event><EventDetail><TypeId>Update user</TypeId><Update><After><User>\
            <Id>ari</Id><Data Name="StrongAuthenticationMethod">\
            <Data Name="1"><Data Name="MethodType" Value="6"/><Data Name="Default" Value="true"/></Data>\
            <Data Name="2"><Data Name="MethodType" Value="7"/><Data Name="Default" Value="false"/></Data></Data>\
            <Data Name="AccountEnabled" Value="false"/></User></After></Update></EventDetail></Event></Events>""";

    @TempDir
    Path tempDir;

    private final StreamWorld world = new StreamWorld();
    private ToolTestFixture fixture;
    private AiConfig aiConfig = new AiConfig();
    private StreamSummaries summaries;

    @BeforeEach
    void setUp() {
        fixture = new ToolTestFixture(tempDir);
        fixture.feedAccess();
        summaries = new StreamSummaries(world.streamReader(), fixture.documentAccess(),
                new AcceptedErrors(() -> fixture.docFinder, fixture.documentAccess()), () -> aiConfig);
    }

    @Test
    void pastTheCapAStreamsWarningsAreKeptBeforeItsInfoLines() {
        // Seen in testing: a stream's first 1,000 markers were all INFO (a kept-Unknown line a record), and the one
        // warning further in, a field no rule read, was never reported.
        final List<StoredError> stored = new ArrayList<>();
        for (int n = 0; n < 5; n++) {
            stored.add(new StoredError(Severity.INFO, null, null, "info " + n));
        }
        stored.add(new StoredError(Severity.WARNING, null, null, "warn"));

        stored.add(new StoredError(Severity.INFO, null, null, "No rule reads field size"));

        // The warning, then the first of each kind of INFO line ("info #", then the field's), in order.
        assertThat(StreamSummaries.firstMarkers(stored, 3)).extracting(StoredError::getMessage)
                .containsExactly("info 0", "warn", "No rule reads field size");
        assertThat(StreamSummaries.firstMarkers(stored, 10)).hasSize(7);
    }

    @Test
    void theErrorChildrenOfARawStreamAreTriagedTheirPipelinesOwnElementsToldApart() {
        final PipelineDoc pipeline = pipeline("p", "Acme-Events", "translationFilter");
        world.addRaw(5, "raw");
        world.add(9, StreamTypeNames.ERROR, 5L, pipeline.getUuid(), Map.of());
        world.bytes.put(9L, ("[2:14 translationFilter] ERROR: Unknown element 'Foo'\n"
                             + "[3:1 schemaFilter] ERROR: The value 'x' of element 'Id' is not valid.\n")
                .getBytes(StandardCharsets.UTF_8));

        final Map<String, Object> result = summaries.summariseErrors(5);

        assertThat(result.get("error_streams")).isEqualTo(List.of(9L));
        assertThat(result.get("verdict")).isEqualTo("blocking");
        final List<Map<String, Object>> groups = groups(result);
        assertThat(groups).extracting(g -> g.get("element"), g -> g.get("own_element"))
                .containsExactlyInAnyOrder(
                        tuple("translationFilter", true),
                        tuple("schemaFilter", false));
    }

    @Test
    void errorStreamsFromAPipelineStroomCantLoadAreStillTriaged() {
        // Production streams: an Error stream Stroom can't read (its volume gone), or written by a pipeline it can
        // no longer load, is said; the rest are still summarised.
        world.addRaw(5, "raw");
        world.add(9, StreamTypeNames.ERROR, 5L, "bad", Map.of());
        world.add(10, StreamTypeNames.ERROR, 5L, "bad", Map.of());
        world.bytes.put(9L, new byte[0]);
        Mockito.doThrow(new IllegalStateException("500 volume gone")).when(world.store).openSource(10L);

        final Map<String, Object> out = summaries.summariseErrors(5);

        assertThat(out.get("error_streams")).isEqualTo(List.of(10L, 9L));
        assertThat(out.get("unread")).isEqualTo(List.of("Error stream 10: 500 volume gone"));
        assertThat(groups(out)).isEmpty();
        // Not clean, with one not read (seen in testing: an Error stream still being written, said to be clean).
        assertThat(out.get("verdict")).isEqualTo(StreamSummaries.UNREAD);
        assertThat((String) out.get("hint")).contains("doesn't say they are clean").contains("wait_for_processing");
    }

    @Test
    void severalErrorStreamsAreTriagedTogether() {
        // evaluate_pipeline's processing summary: a pipeline's newest Error streams, each of a different raw stream.
        final PipelineDoc pipeline = pipeline("p", "Acme-Events", "translationFilter");
        final Meta first = world.add(9, StreamTypeNames.ERROR, 5L, pipeline.getUuid(), Map.of());
        final Meta second = world.add(10, StreamTypeNames.ERROR, 6L, pipeline.getUuid(), Map.of());
        for (final long id : List.of(9L, 10L)) {
            world.bytes.put(id, "[2:14 translationFilter] ERROR: Unknown element 'Foo'\n"
                    .getBytes(StandardCharsets.UTF_8));
        }

        final Map<String, Object> result = summaries.summariseErrorStreams(List.of(second, first));

        assertThat(result.get("error_streams")).isEqualTo(List.of(10L, 9L));
        assertThat(result.get("verdict")).isEqualTo("blocking");
        assertThat(groups(result)).singleElement()
                .satisfies(group -> {
                    assertThat(group.get("count")).isEqualTo(2);
                    assertThat(group.get("own_element")).isEqualTo(true);
                });
        assertThat(summaries.summariseErrorStreams(List.of()).get("verdict")).isEqualTo("clean");
    }

    @Test
    void anErrorStreamIsTriagedItself() {
        world.add(9, StreamTypeNames.ERROR, null, null, Map.of());
        world.bytes.put(9L, "[1:1 decorationFilter] WARN: No user found for \"a\"\n".getBytes(StandardCharsets.UTF_8));

        final Map<String, Object> result = summaries.summariseErrors(9);

        assertThat(result.get("error_streams")).isEqualTo(List.of(9L));
        assertThat(groups(result).getFirst().get("class")).isEqualTo("benign");
    }

    @Test
    void theEnvironmentsOwnRulesComeFirst() {
        final ErrorTriageRuleConfig rule = new ErrorTriageRuleConfig(null, "decorationFilter", null, null,
                "blocking", "Decoration must not fail here", null);
        aiConfig = new AiConfig(null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, new ErrorTriageConfig(List.of(rule)), null, null, null);
        world.add(9, StreamTypeNames.ERROR, null, null, Map.of());
        world.bytes.put(9L, "[1:1 decorationFilter] WARN: No user found for \"a\"\n".getBytes(StandardCharsets.UTF_8));

        assertThat(groups(summaries.summariseErrors(9)).getFirst().get("reason"))
                .isEqualTo("Decoration must not fail here");
    }

    @Test
    void aStreamWithNoErrorChildrenIsClean() {
        world.addRaw(5, "raw");

        final Map<String, Object> result = summaries.summariseErrors(5);

        assertThat(result.get("error_streams")).isEqualTo(List.of());
        assertThat(result.get("verdict")).isEqualTo("clean");
    }

    @Test
    void eventsAreProfiledByTypeTypeIdActionAndPath() {
        world.addSegmented(8, StreamTypeNames.EVENTS, null, null, List.of(EVENTS));

        final Map<String, Object> profile = summaries.summariseEvents(List.of(8L), 200);

        assertThat(profile.get("events")).isEqualTo(2);
        assertThat(profile.get("event_types")).isEqualTo(Map.of("Authenticate", 2));
        assertThat(profile.get("type_ids")).isEqualTo(Map.of("logon", 2));
        assertThat(profile.get("actions")).isEqualTo(Map.of("Authenticate/Logon", 1, "Authenticate/Logoff", 1));
        assertThat(population(profile))
                .containsEntry("EventDetail/Authenticate/User/Id", 50.0)
                .containsEntry("EventDetail/TypeId", 100.0);
        // Which Data elements each Data path holds, by Name.
        assertThat(profile.get("data_names")).isEqualTo(Map.of("Data", Map.of("host", 50.0)));
        assertThat(profile.get("hint")).isNull();
    }

    @Test
    @SuppressWarnings("unchecked")
    void eachPathIsAlsoCountedByTheActionElementOfItsEvents() {
        // For documenting a field only some kinds of event have under each (seen: source.ip, from EventSource, in
        // 40% of the events, under no event type): shares of all the events, named Data entries too.
        world.addSegmented(8, StreamTypeNames.EVENTS, null, null, List.of(EVENTS));

        final Map<String, Object> profile = summaries.summariseEvents(List.of(8L), 200);

        final Map<String, Map<String, Double>> byAction =
                (Map<String, Map<String, Double>>) profile.get(StreamSummaries.POPULATION_BY_ACTION);
        assertThat(byAction).containsOnlyKeys("Authenticate");
        assertThat(byAction.get("Authenticate"))
                .containsEntry("EventDetail/TypeId", 100.0)
                .containsEntry("EventDetail/Authenticate/User/Id", 50.0)
                .containsEntry("Data[@Name='host']/@Value", 50.0);
        // And which TypeIds each action element's events have.
        assertThat((Map<String, Map<String, Double>>) profile.get(StreamSummaries.TYPE_IDS_BY_ACTION))
                .isEqualTo(Map.of("Authenticate", Map.of("logon", 100.0)));
    }

    @Test
    void eventsInAnEnvironmentsForkedNamespaceAreProfiledAndTheNamespaceIsSaid() {
        // Seen in testing: Events in an environment's fork of the schema were profiled as no events, so an index
        // plan found no populated paths.
        final String forked = EVENTS.replace("event-logging:3", "file://xml/schema/accounting/events");
        world.addSegmented(8, StreamTypeNames.EVENTS, null, null, List.of(forked));

        final Map<String, Object> profile = summaries.summariseEvents(List.of(8L), 200);

        assertThat(profile.get("events")).isEqualTo(2);
        assertThat(profile.get("event_types")).isEqualTo(Map.of("Authenticate", 2));
        assertThat(profile.get("type_ids")).isEqualTo(Map.of("logon", 2));
        assertThat(population(profile))
                .containsEntry("EventDetail/Authenticate/User/Id", 50.0)
                .containsEntry("EventDetail/TypeId", 100.0);
        assertThat(profile.get("data_names")).isEqualTo(Map.of("Data", Map.of("host", 50.0)));
        assertThat(profile.get(StreamSummaries.EVENTS_NAMESPACE)).isEqualTo("file://xml/schema/accounting/events");
        assertThat((String) profile.get("namespace_note"))
                .contains("xpath-default-namespace")
                .contains("needs no change to the schema filter");
    }

    @Test
    void standardEventsSayNoNamespace() {
        world.addSegmented(8, StreamTypeNames.EVENTS, null, null, List.of(EVENTS));

        final Map<String, Object> profile = summaries.summariseEvents(List.of(8L), 200);

        assertThat(profile).doesNotContainKeys(StreamSummaries.EVENTS_NAMESPACE, "namespace_note");
    }

    @Test
    void elementsOutsideTheEventsNamespaceAreNotTakenForEventElements() {
        // A Data element in another namespace is not one of the event's Data entries.
        final String mixed = "<Events xmlns=\"event-logging:3\" xmlns:o=\"other\"><Event><EventDetail>"
                             + "<TypeId>t</TypeId><o:Data Name=\"x\" Value=\"1\"/></EventDetail></Event></Events>";
        world.addSegmented(8, StreamTypeNames.EVENTS, null, null, List.of(mixed));

        final Map<String, Object> profile = summaries.summariseEvents(List.of(8L), 200);

        assertThat(profile.get("events")).isEqualTo(1);
        assertThat(profile.get("data_names")).isEqualTo(Map.of());
    }

    // Lane 11 (2026-12-02): a structured old/new value is nested Data, a list's items a Data per position. Seen in
    // eval case 134: profiled as .../User/Data/Data/Data holding MethodType and Default, the property's name and
    // the positions lost, and every Data level a populated path of its own.
    @Test
    void nestedDataIsProfiledByItsNamesThePositionsPooled() {
        final Map<String, Object> profile = StreamSummaries.summariseEventRecords(List.of(NESTED), 200);

        final String after = "EventDetail/Update/After/User/";
        assertThat(profile.get("data_names")).isEqualTo(Map.of(
                after + "Data", Map.of("AccountEnabled", 100.0),
                after + "Data[@Name='StrongAuthenticationMethod']/Data/Data", Map.of("MethodType", 100.0,
                        "Default", 100.0)));
        assertThat(population(profile))
                .containsEntry(after + "Data", 100.0)
                .containsEntry(after + "Data[@Name='StrongAuthenticationMethod']/Data/Data", 100.0)
                .doesNotContainKeys(after + "Data/Data", after + "Data/Data/Data",
                        after + "Data[@Name='StrongAuthenticationMethod']/Data");
        assertThat(valuesByPath(profile).get(after + "Data[@Name='StrongAuthenticationMethod']/Data/"
                                             + "Data[@Name='MethodType']/@Value"))
                .containsExactly("6", "7");
    }

    @Test
    void aSampledProfileSaysSo() {
        world.addSegmented(8, StreamTypeNames.EVENTS, null, null, List.of(EVENTS, EVENTS));

        final Map<String, Object> profile = summaries.summariseEvents(List.of(8L), 1);

        assertThat((String) profile.get("hint")).contains("raise max_events");
    }

    @Test
    void aRecordThatIsntXmlIsPassedOver() {
        world.addSegmented(8, StreamTypeNames.EVENTS, null, null, List.of("<Events><Event>cut", EVENTS));

        assertThat(summaries.summariseEvents(List.of(8L), 200).get("events")).isEqualTo(2);
    }

    @Test
    void eventRecordsAlreadyReadAreProfiledAsAStreamOfThemIs() {
        // An indexing pipeline's documentation counts the Events its XSLT got for the records stepped, so the
        // share and the values are of the same records.
        world.addSegmented(8, StreamTypeNames.EVENTS, null, null, List.of(EVENTS));
        final Map<String, Object> fromStream = summaries.summariseEvents(List.of(8L), 200);

        final List<String> records = new ArrayList<>(List.of(EVENTS, "<Events><Event>cut"));
        records.add(null);
        final Map<String, Object> fromRecords = StreamSummaries.summariseEventRecords(records, 200);

        // Nulls and records that aren't XML passed over.
        assertThat(fromRecords).isEqualTo(fromStream);
        assertThat(StreamSummaries.summariseEventRecords(null, 200).get("events")).isEqualTo(0);
        assertThat((String) StreamSummaries.summariseEventRecords(List.of(EVENTS), 2).get("hint"))
                .contains("raise max_events");
    }

    private PipelineDoc pipeline(final String uuid, final String name, final String element) {
        final PipelineDataBuilder data = new PipelineDataBuilder();
        data.addElement(new PipelineElement(element, "XSLTFilter"));
        final PipelineDoc doc = PipelineDoc.builder().uuid(uuid).name(name).pipelineData(data.build()).build();
        fixture.add(new DocRef(PipelineDoc.TYPE, uuid, name), doc, true);
        return doc;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Double> population(final Map<String, Object> profile) {
        return (Map<String, Double>) profile.get("path_population");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, List<String>> valuesByPath(final Map<String, Object> profile) {
        return (Map<String, List<String>>) profile.get(StreamSummaries.VALUES_BY_PATH);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> groups(final Map<String, Object> result) {
        return (List<Map<String, Object>>) result.get("groups");
    }
}
