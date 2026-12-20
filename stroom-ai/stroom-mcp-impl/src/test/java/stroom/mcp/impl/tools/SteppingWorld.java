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
import stroom.ai.impl.AiWorkspaceConfig;
import stroom.ai.impl.tools.SessionLimits;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.generation.DumpMode;
import stroom.ai.impl.tools.generation.SourceTypeModule;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.generation.XsltGenerator;
import stroom.ai.impl.tools.processing.AcceptedErrors;
import stroom.ai.impl.tools.processing.ErrorTriage;
import stroom.ai.impl.tools.sample.SourceTypeRows;
import stroom.ai.impl.tools.streams.SteppingWalks;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.streams.StreamSummaries;
import stroom.ai.impl.tools.validation.OutputSchemas;
import stroom.ai.impl.tools.validation.SchemaErrors;
import stroom.docref.DocRef;
import stroom.pipeline.factory.ElementRegistry;
import stroom.pipeline.factory.ElementRegistryFactory;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.SharedElementData;
import stroom.pipeline.shared.XsltDoc;
import stroom.pipeline.shared.data.PipelineDataBuilder;
import stroom.pipeline.shared.data.PipelineElement;
import stroom.pipeline.shared.data.PipelineProperty;
import stroom.pipeline.shared.data.PipelinePropertyValue;
import stroom.pipeline.shared.data.PipelineReference;
import stroom.pipeline.shared.stepping.SharedStepData;
import stroom.pipeline.shared.stepping.StepLocation;
import stroom.pipeline.shared.stepping.SteppingResult;
import stroom.security.api.SecurityContext;
import stroom.security.shared.AppPermission;
import stroom.util.shared.DefaultLocation;
import stroom.util.shared.ElementId;
import stroom.util.shared.Indicators;
import stroom.util.shared.ResultPage;
import stroom.util.shared.Severity;
import stroom.util.shared.StoredError;
import stroom.util.time.StroomDuration;

import org.mockito.Mockito;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;

/// The stepping tools' tests' Stroom: the pipeline ACME, `p-1`, whose template `t` adds a Data Splitter, a
/// translation XSLT and a schema filter and which sets the XSLT itself; streams stepped by a function of the stream
/// and the step; and the build layer as mocks.
final class SteppingWorld {

    static final String UUID = "p-1";
    static final String TEMPLATE = "t";
    static final DocRef REF = new DocRef(PipelineDoc.TYPE, UUID, "ACME");

    final SteppingWalks steppingWalks = Mockito.mock(SteppingWalks.class);
    final DocumentAccess documentAccess = Mockito.mock(DocumentAccess.class);
    final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
    final ElementRegistryFactory elementRegistryFactory = Mockito.mock(ElementRegistryFactory.class);
    final StreamSummaries streamSummaries = Mockito.mock(StreamSummaries.class);
    final AcceptedErrors acceptedErrors = Mockito.mock(AcceptedErrors.class);
    final CheckXsltTool checkXslt = Mockito.mock(CheckXsltTool.class);
    final StreamReader streamReader = Mockito.mock(StreamReader.class);
    final SampleStreamTexts sampleStreamTexts = Mockito.mock(SampleStreamTexts.class);
    final WriteGuard guard = Mockito.mock(WriteGuard.class);
    final KeptMappings keptMappings = Mockito.mock(KeptMappings.class);
    final BuildRecords buildRecords = Mockito.mock(BuildRecords.class);
    final BuildPlan plan = Mockito.mock(BuildPlan.class);
    final AiAuditLog auditLog = Mockito.mock(AiAuditLog.class);
    final Consent consent = new Consent(() -> auditLog);
    final LookupAgreements lookups = new LookupAgreements(consent);
    /// Checks output no schema filter checks: finds nothing wrong unless a test says otherwise.
    final OutputSchemas outputSchemas = Mockito.mock(OutputSchemas.class);
    /// The build's catalogue of event types: none unless a test keeps one ([#keepsACatalogue]).
    final CatalogueNotes catalogueNotes = Mockito.mock(CatalogueNotes.class);
    final List<String> said = new ArrayList<>();
    /// Each walk opened: the stream, and the code it was opened with.
    final List<Map.Entry<Long, Map<String, String>>> opened = new ArrayList<>();
    /// The child stream each walk opened stepped in place of the data (`data` for none), in order.
    final List<String> openedChildTypes = new ArrayList<>();
    /// Each walk's steps, in the order made: `FIRST`, `LAST`, `FORWARD <record>` or `REFRESH <part>:<record>`.
    final List<String> steps = new ArrayList<>();
    final List<SteppingWalks.Walk> walks = new ArrayList<>();
    /// The chat or MCP session each walk opened to keep its stepping session for was opened for, in order.
    final List<ToolSession> keptFor = new ArrayList<>();
    /// Whether each walk keeps its stepping session when it ends ([SteppingWalks.Walk#keepsSession()]).
    boolean keepsSessions;
    /// How far each walk says Stroom's capture had got ([SteppingWalks.Walk#progress()]), or null.
    StepLocation captureProgress;
    final Map<String, PipelineDoc> pipelines = new HashMap<>();

    /// What a step gives: of the stream, for the step type and the record index it steps to; null for no record.
    BiFunction<Long, StepLocation, SteppingResult> stepper = (stream, at) -> null;

    SteppingWorld() {
        pipeline(UUID, "ACME", TEMPLATE, new PipelineDataBuilder()
                .addProperty(new PipelineProperty("translationFilter", "xslt",
                        new PipelinePropertyValue(new DocRef(XsltDoc.TYPE, "x", "ACME")))));
        pipeline(TEMPLATE, "Event Data (Text)", null, new PipelineDataBuilder()
                .addElement(new PipelineElement("dsParser", "DSParser"))
                .addElement(new PipelineElement("translationFilter", "XSLTFilter"))
                .addElement(new PipelineElement("schemaFilter", "SchemaFilter"))
                .addLink("dsParser", "translationFilter")
                .addLink("translationFilter", "schemaFilter"));
        Mockito.when(documentAccess.findDocRef(anyString())).thenAnswer(inv -> Optional.ofNullable(
                pipelines.get((String) inv.getArgument(0))).map(PipelineDoc::asDocRef));
        Mockito.when(documentAccess.read(any(DocRef.class), Mockito.eq(PipelineDoc.class))).thenAnswer(inv ->
                Optional.ofNullable(pipelines.get(((DocRef) inv.getArgument(0)).getUuid())));
        Mockito.when(documentAccess.canViewData()).thenReturn(true);
        Mockito.when(securityContext.hasAppPermission(AppPermission.STEPPING_PERMISSION)).thenReturn(true);
        // A registry that declares no property types.
        Mockito.when(elementRegistryFactory.get()).thenReturn(Mockito.mock(ElementRegistry.class));
        Mockito.when(streamSummaries.errorTriage()).thenReturn(ErrorTriage.bundled());
        Mockito.when(acceptedErrors.acceptedFor(anyString())).thenReturn(List.of());
        Mockito.when(streamReader.find(any(), anyInt(), Mockito.anyBoolean())).thenReturn(ResultPage.empty());
        Mockito.when(guard.tags(any())).thenReturn(Set.of());
        Mockito.when(guard.copyOf(any())).thenReturn(Optional.empty());
        Mockito.when(keptMappings.keptMapping(anyString())).thenReturn(Optional.empty());
        Mockito.when(buildRecords.recordPassed(any(), anyString(), any(), any())).thenReturn(Optional.empty());
        Mockito.when(plan.buildOf(any())).thenReturn(Optional.empty());
        Mockito.when(catalogueNotes.catalogue(anyString())).thenReturn(Optional.empty());
        Mockito.when(plan.withNext(any(), any(), any())).thenAnswer(inv -> inv.getArgument(2));
        Mockito.when(steppingWalks.open(any(), anyLong(), any(), any())).thenAnswer(inv -> walk(
                inv.getArgument(1), inv.getArgument(2)));
        Mockito.when(steppingWalks.open(any(), anyLong(), any(), any(), any())).thenAnswer(inv -> {
            final String childType = inv.getArgument(4);
            openedChildTypes.add(childType == null
                    ? "data"
                    : childType);
            return walk(inv.getArgument(1), inv.getArgument(2));
        });
        Mockito.when(steppingWalks.open(any(), anyLong(), any(), any(), any(), any())).thenAnswer(inv -> {
            final String childType = inv.getArgument(4);
            openedChildTypes.add(childType == null
                    ? "data"
                    : childType);
            keptFor.add(inv.getArgument(5));
            return walk(inv.getArgument(1), inv.getArgument(2));
        });
    }

    /// Makes the template an indexing one with no schema filter, as Stroom's own Indexing template is: its XSLT
    /// writes records:2 straight to the IndexingFilter.
    void withoutSchemaFilter() {
        pipeline(TEMPLATE, "Indexing", null, new PipelineDataBuilder()
                .addElement(new PipelineElement("dsParser", "DSParser"))
                .addElement(new PipelineElement("translationFilter", "XSLTFilter"))
                .addElement(new PipelineElement("indexingFilter", "IndexingFilter"))
                .addLink("dsParser", "translationFilter")
                .addLink("translationFilter", "indexingFilter"));
    }

    /// Makes the template an events one with no schema filter, as a hand-written pipeline may be: its translation
    /// writes Events straight to the XML writer.
    void eventsWithoutSchemaFilter() {
        pipeline(TEMPLATE, "Events", null, new PipelineDataBuilder()
                .addElement(new PipelineElement("dsParser", "DSParser"))
                .addElement(new PipelineElement("translationFilter", "XSLTFilter"))
                .addElement(new PipelineElement("xmlWriter", "XMLWriter"))
                .addLink("dsParser", "translationFilter")
                .addLink("translationFilter", "xmlWriter"));
    }

    /// Makes the template an events one whose decoration step, an XSLT the template sets (`Site Decoration`), follows
    /// the translation, as a site's templates may have: then a schema filter, or none (an XML writer).
    ///
    /// @param schemaFilter True for a schema filter after the decoration step.
    void withTemplateDecorator(final boolean schemaFilter) {
        final String last = schemaFilter
                ? "schemaFilter"
                : "xmlWriter";
        pipeline(TEMPLATE, "Event Data (Decorated)", null, new PipelineDataBuilder()
                .addElement(new PipelineElement("dsParser", "DSParser"))
                .addElement(new PipelineElement("translationFilter", "XSLTFilter"))
                .addElement(new PipelineElement("decorationFilter", "XSLTFilter"))
                .addElement(new PipelineElement(last, schemaFilter
                        ? "SchemaFilter"
                        : "XMLWriter"))
                .addProperty(new PipelineProperty("decorationFilter", "xslt",
                        new PipelinePropertyValue(new DocRef(XsltDoc.TYPE, "dec", "Site Decoration"))))
                .addLink("dsParser", "translationFilter")
                .addLink("translationFilter", "decorationFilter")
                .addLink("decorationFilter", last));
    }

    /// @return A step that found the record, the translation filter giving the first output and the template's
    /// decoration step, reading it, the second.
    static SteppingResult decorated(final long stream,
                                    final long part,
                                    final long record,
                                    final String translated,
                                    final String decorated) {
        final Map<String, SharedElementData> elements = new LinkedHashMap<>();
        elements.put("translationFilter", new SharedElementData("<records/>", translated, null, false, false, true));
        elements.put("decorationFilter", new SharedElementData(translated, decorated, null, false, false, true));
        return new SteppingResult("s", null, null, new StepLocation(stream, part, record),
                new SharedStepData(null, elements), null, true, null, false, true);
    }

    /// Makes [#outputSchemas] check every record's Events against event-logging 4.1.0, failing them where said.
    ///
    /// @param fails True to fail every record's Events, at /Events/Event/EventDetail.
    void eventsChecked(final boolean fails) {
        Mockito.when(outputSchemas.checkEvents(any())).thenReturn(Optional.of(new OutputSchemas.Checked(
                "event-logging:3", "file://event-logging-v4.1.0.xsd", fails
                ? List.of(new SchemaErrors.SchemaError(3, "/Events/Event/EventDetail",
                        "Invalid content was found starting with element 'Junk'"))
                : List.of())));
    }

    /// Makes [#outputSchemas] find every record's output in the wrong shape for records:2.
    void outputFailsItsSchema() {
        Mockito.when(outputSchemas.check(any())).thenReturn(Optional.of(new OutputSchemas.Failed("records:2",
                "file://records-v2.0.xsd", List.of(new SchemaErrors.SchemaError(2, "/records/record/entry",
                        "Invalid content was found starting with element 'entry'")))));
    }

    /// @return The stepping the tools share, on this world.
    PipelineStepping stepping() {
        return new PipelineStepping(steppingWalks, documentAccess, () -> securityContext,
                () -> elementRegistryFactory, streamSummaries, acceptedErrors, checkXslt, streamReader,
                sampleStreamTexts, guard, keptMappings, buildRecords, plan, auditLog, lookups, outputSchemas);
    }

    /// @return A call's context from an MCP client, with its progress said to [#said].
    ToolCallContext context() {
        return contextBuilder().build();
    }

    /// @return A builder for a call's context from an MCP client, with its progress said to [#said].
    ToolCallContext.Builder contextBuilder() {
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-session-1",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                .userQuestions(UserQuestions.NONE)
                .progress(said::add);
    }

    /// Adds a pipeline.
    void pipeline(final String uuid, final String name, final String parent, final PipelineDataBuilder data) {
        pipelines.put(uuid, PipelineDoc.builder()
                .uuid(uuid)
                .name(name)
                .parentPipeline(parent == null
                        ? null
                        : new DocRef(PipelineDoc.TYPE, parent))
                .pipelineData(data.build())
                .build());
    }

    /// Gives the template a reference loader for the feed.
    void reference(final String feed) {
        pipelines.computeIfPresent(TEMPLATE, (uuid, doc) -> doc.copy().pipelineData(new PipelineDataBuilder(
                        doc.getPipelineData())
                        .addPipelineReference(new PipelineReference("translationFilter", "pipelineReference",
                                new DocRef(PipelineDoc.TYPE, "loader", "Reference Loader"),
                                new DocRef("Feed", "f", feed), "Reference"))
                        .build())
                .build());
    }

    /// Streams of `count` records each, every record giving the output from the translation filter.
    void records(final int count, final String output) {
        stepper = (stream, at) -> at.getRecordIndex() < count
                ? step(stream, at.getPartIndex(), at.getRecordIndex(), output)
                : null;
    }

    /// Records whose translation's templates match nothing, so XSLT's built-in rules copy the input's text through.
    void copiedThrough(final int count, final String text) {
        stepper = (stream, at) -> at.getRecordIndex() < count
                ? stepFrom(stream, at.getPartIndex(), at.getRecordIndex(),
                "<records><record><data>" + text + "</data></record></records>", text)
                : null;
    }

    private SteppingWalks.Walk walk(final long streamId, final Map<String, String> code) {
        opened.add(Map.entry(streamId, code == null
                ? Map.of()
                : code));
        final SteppingWalks.Walk walk = Mockito.mock(SteppingWalks.Walk.class);
        Mockito.when(walk.keepsSession()).thenAnswer(inv -> keepsSessions);
        Mockito.when(walk.progress()).thenAnswer(inv -> Optional.ofNullable(captureProgress));
        Mockito.when(walk.first()).thenAnswer(inv -> {
            steps.add("FIRST");
            return orNone(stepper.apply(streamId, new StepLocation(streamId, 0L, 0L)));
        });
        Mockito.when(walk.last()).thenAnswer(inv -> {
            steps.add("LAST");
            return orNone(stepper.apply(streamId, new StepLocation(streamId, 0L, 9L)));
        });
        Mockito.when(walk.forward(any())).thenAnswer(inv -> {
            final StepLocation from = inv.getArgument(0);
            steps.add("FORWARD " + from.getRecordIndex());
            return orNone(stepper.apply(streamId, new StepLocation(streamId, from.getPartIndex(),
                    from.getRecordIndex() + 1)));
        });
        Mockito.when(walk.refresh(any())).thenAnswer(inv -> {
            final StepLocation at = inv.getArgument(0);
            steps.add("REFRESH " + at.getPartIndex() + ":" + at.getRecordIndex());
            return orNone(stepper.apply(streamId, at));
        });
        walks.add(walk);
        return walk;
    }

    /// @return A step that found the record, its translation filter giving the output.
    static SteppingResult step(final long stream, final long part, final long record, final String output) {
        return step(stream, part, record, output, null);
    }

    /// @return A step that found the record, its translation filter giving the output, and the schema filter
    /// meeting the error (when not null).
    static SteppingResult step(final long stream,
                               final long part,
                               final long record,
                               final String output,
                               final String schemaError) {
        return stepFrom(stream, part, record, "<records/>", output, schemaError);
    }

    /// @return A step that found the record, its translation filter giving the output, and another element logging
    /// a Warning.
    static SteppingResult stepWarned(final long stream,
                                     final long part,
                                     final long record,
                                     final String output,
                                     final String element,
                                     final String warning) {
        final Map<String, SharedElementData> elements = new LinkedHashMap<>();
        final Indicators indicators = new Indicators();
        indicators.add(new StoredError(Severity.WARNING, new DefaultLocation(1, 1), new ElementId(element),
                warning));
        elements.put(element, new SharedElementData(null, null, indicators, false, false, false));
        elements.put("translationFilter", new SharedElementData("<records/>", output, null, false, false, true));
        return new SteppingResult("s", null, null, new StepLocation(stream, part, record),
                new SharedStepData(null, elements), null, true, null, false, true);
    }

    /// @return A step that found the record, its translation filter reading the input and giving the output.
    static SteppingResult stepFrom(final long stream,
                                   final long part,
                                   final long record,
                                   final String input,
                                   final String output) {
        return stepFrom(stream, part, record, input, output, null);
    }

    private static SteppingResult stepFrom(final long stream,
                                           final long part,
                                           final long record,
                                           final String input,
                                           final String output,
                                           final String schemaError) {
        final Map<String, SharedElementData> elements = new LinkedHashMap<>();
        elements.put("translationFilter", new SharedElementData(input, output, null, false, false, true));
        if (schemaError != null) {
            final Indicators indicators = new Indicators();
            indicators.add(new StoredError(Severity.ERROR, new DefaultLocation(5, 6), new ElementId("schemaFilter"),
                    schemaError));
            elements.put("schemaFilter", new SharedElementData(null, null, indicators, false, false, false));
        }
        return new SteppingResult("s", null, null, new StepLocation(stream, part, record),
                new SharedStepData(null, elements), null, true, null, false, true);
    }

    /// @return A step that found the record, a source type group's translation filter reading the input and
    /// passing the record over: an empty Events, nothing logged (as a group's XSLT is generated now).
    static SteppingResult passedOver(final long stream, final long part, final long record, final String input) {
        return passedOver(stream, part, record, input, new Indicators());
    }

    /// @return A step that found the record, a group's translation filter as older builds generated it reading the
    /// input and passing the record over: an empty Events, and its INFO line of the records passed over.
    static SteppingResult passedOverLogged(final long stream,
                                           final long part,
                                           final long record,
                                           final String input) {
        final Indicators indicators = new Indicators();
        indicators.add(new StoredError(Severity.INFO, new DefaultLocation(1, 1), new ElementId("translationFilter"),
                XsltGenerator.PASSED_OVER + 1 + XsltGenerator.PASSED_OVER_END));
        return passedOver(stream, part, record, input, indicators);
    }

    private static SteppingResult passedOver(final long stream,
                                             final long part,
                                             final long record,
                                             final String input,
                                             final Indicators indicators) {
        final Map<String, SharedElementData> elements = new LinkedHashMap<>();
        elements.put("translationFilter", new SharedElementData(input,
                "<Events xmlns=\"event-logging:3\" Version=\"4.1.0\"/>", indicators, false, false, true));
        return new SteppingResult("s", null, null, new StepLocation(stream, part, record),
                new SharedStepData(null, elements), null, true, null, false, true);
    }

    /// Keeps a source type group's mapping with the pipeline's XSLT: the group `M365 Messaging`, translating
    /// ExchangeOnline and MicrosoftTeams of a feed whose source type field is `Workload`, the feed's other source
    /// type SharePoint.
    void keepsAGroupMapping() {
        final List<SourceTypeModule.Row> rows = List.of(
                new SourceTypeModule.Row("ExchangeOnline", SourceTypeRows.VALUE, "ExchangeOnline"),
                new SourceTypeModule.Row("MicrosoftTeams", SourceTypeRows.VALUE, "MicrosoftTeams"),
                new SourceTypeModule.Row("SharePoint", SourceTypeRows.VALUE, "SharePoint"));
        final TranslationMapping mapping = TranslationMapping.parse(Map.of("input", "json", "events",
                List.of(Map.of("name", "x")))).withModule(new SourceTypeModule(SourceTypeModule.GROUP,
                "M365 Messaging", "m365_messaging", List.of("ExchangeOnline", "MicrosoftTeams"), null, null, null,
                null, "Workload", rows));
        Mockito.when(keptMappings.keptMapping(anyString())).thenReturn(Optional.of(new KeptMapping.Kept(
                XsltSaves.TRANSLATION, Map.of("mapping", mapping.toJson(DumpMode.COMPACT)))));
    }

    /// Puts the pipeline in the build `acme`, whose source notes keep a catalogue of the event types: each
    /// recognised by nothing here, as the steps' outputs say which event type a record is of.
    ///
    /// @param types The event types: a TypeId each, or `!TypeId` for one whose records are dropped.
    void keepsACatalogue(final String... types) {
        final List<EventType> eventTypes = new ArrayList<>();
        for (final String type : types) {
            final boolean drop = type.startsWith("!");
            final String typeId = drop
                    ? type.substring(1)
                    : type;
            eventTypes.add(EventType.builder()
                    .typeId(typeId)
                    .title(typeId + " title")
                    .eventDetail("Authenticate")
                    .drop(drop)
                    .basis(EventType.USER_CONFIRMED)
                    .confidence("high")
                    .status(EventType.CONFIRMED)
                    .build());
        }
        Mockito.when(plan.buildOf(any())).thenReturn(Optional.of("acme"));
        Mockito.when(catalogueNotes.catalogue("acme")).thenReturn(Optional.of(new Catalogue(eventTypes,
                Catalogue.CatchAll.CONFIRMED, null)));
    }

    /// @return An event-logging Events of one event of the TypeId, as a catalogued translation writes it.
    static String eventOf(final String typeId) {
        return "<Events xmlns=\"event-logging:3\" Version=\"4.1.0\"><Event><EventDetail><TypeId>" + typeId
               + "</TypeId><Authenticate/></EventDetail></Event></Events>";
    }

    /// @return A JSON record as Stroom's JSON parser gives it to the XSLT, of the source type (its `Workload`).
    static String azureRecord(final String workload) {
        return "<?xml version=\"1.1\" encoding=\"UTF-8\"?><map xmlns=\"http://www.w3.org/2013/XSL/json\">"
               + "<string key=\"Workload\">" + workload + "</string><string key=\"ClientIP\">10.0.0.1</string>"
               + "</map>";
    }

    /// @return A step that found no record, with the error on the translation filter (when not null).
    static SteppingResult none(final String fatal) {
        final Map<String, SharedElementData> elements = new LinkedHashMap<>();
        if (fatal != null) {
            final Indicators indicators = new Indicators();
            indicators.add(new StoredError(Severity.FATAL_ERROR, new DefaultLocation(61, 5),
                    new ElementId("translationFilter"), fatal));
            elements.put("translationFilter", new SharedElementData(null, null, indicators, false, false, false));
        }
        return new SteppingResult("s", null, null, null, new SharedStepData(null, elements), null, false, null,
                false, true);
    }

    private static SteppingResult orNone(final SteppingResult result) {
        return result == null
                ? none(null)
                : result;
    }

    /// @return The session's limits with a query time limit, for a long call.
    static SessionLimits queryTimeLimit(final Duration limit) {
        final AiWorkspaceConfig config = Mockito.mock(AiWorkspaceConfig.class);
        Mockito.when(config.getQueryTimeLimit()).thenReturn(StroomDuration.of(limit));
        return SessionLimits.of(config);
    }
}
