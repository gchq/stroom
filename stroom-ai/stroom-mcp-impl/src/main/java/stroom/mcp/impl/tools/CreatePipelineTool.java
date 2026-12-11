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

import stroom.ai.impl.tools.AbstractBuiltInTool;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ToolArgs;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema;
import stroom.ai.impl.tools.ToolSchema.ArraySchema;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.ToolText;
import stroom.ai.impl.tools.generation.ModuleChecks;
import stroom.ai.impl.tools.generation.SourceTypeModule;
import stroom.ai.impl.tools.processing.MergedPipeline;
import stroom.ai.impl.tools.processing.MergedPipeline.ElementProperty;
import stroom.ai.shared.AiToolCategory;
import stroom.docref.DocRef;
import stroom.feed.shared.FeedDoc;
import stroom.mcp.impl.tools.PipelineWrites.Filled;
import stroom.mcp.impl.tools.PipelineWrites.Layout;
import stroom.mcp.impl.tools.PipelineWrites.ReferenceRequest;
import stroom.mcp.impl.tools.PipelineWrites.Swap;
import stroom.mcp.impl.tools.PipelineWrites.Typed;
import stroom.pipeline.shared.PipelineDoc;
import stroom.pipeline.shared.TextConverterDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.pipeline.shared.data.PipelineDataBuilder;
import stroom.pipeline.shared.data.PipelineElement;
import stroom.pipeline.shared.data.PipelinePropertyValue;
import stroom.pipeline.shared.data.PipelineReference;
import stroom.security.shared.DocumentPermission;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/// `create_pipeline` - creates a pipeline in the build as a child of a template, setting only what the child supplies
/// (or a pipeline of its own sending Events to Kafka where no template exists). The user confirms the template and name
/// first.
class CreatePipelineTool extends AbstractBuiltInTool {

    static final String NAME = "create_pipeline";
    static final String NAME_ARG = "name";
    static final String TEMPLATE_UUID_ARG = "template_uuid";
    static final String SET_PROPERTIES_ARG = "set_properties";
    static final String BUILD_ARG = "build";
    static final String TEMPLATE_ARG = "template";
    static final String DESCRIPTION_ARG = "description";
    static final String REPLACE_PARSER_ARG = "replace_parser";
    static final String REFERENCES_ARG = "references";
    static final String REUSE_EXISTING_DOCS_ARG = "reuse_existing_docs";
    static final String ACCEPT_PARSER_MISMATCH_ARG = "accept_parser_mismatch";
    static final String STANDALONE_ARG = "standalone";
    static final String VERSION_OF_ARG = "version_of";
    static final String KEEP_REFERENCES_ARG = "keep_references";
    static final String GROUP_ARG = "group";
    // The element a translation template's XSLT is set on.
    private static final String TRANSLATION_FILTER = "translationFilter";
    private static final String STREAM_APPENDER = "StreamAppender";
    /// The chain of a pipeline of its own sending Events to Kafka: element ids and types, in order.
    static final List<Map.Entry<String, String>> KAFKA_CHAIN = List.of(Map.entry("Source", "Source"),
            Map.entry("xmlParser", "XMLParser"), Map.entry("splitFilter", "SplitFilter"),
            Map.entry("xsltFilter", "XSLTFilter"), Map.entry("schemaFilter", "SchemaFilter"),
            Map.entry("standardKafkaProducer", "StandardKafkaProducer"));
    /// The chain of an events pipeline of its own after its parser, as Stroom's standard Event Data templates are
    /// made: element ids and types, in order.
    static final List<Map.Entry<String, String>> EVENTS_CHAIN = List.of(
            Map.entry("readRecordCountFilter", "RecordCountFilter"), Map.entry("splitFilter", "SplitFilter"),
            Map.entry("translationFilter", "XSLTFilter"), Map.entry("schemaFilter", "SchemaFilter"),
            Map.entry("recordOutputFilter", "RecordOutputFilter"),
            Map.entry("writeRecordCountFilter", "RecordCountFilter"), Map.entry("streamAppender", "StreamAppender"));
    // The parsers that read through a text converter.
    private static final Set<String> CONVERTER_PARSERS = Set.of("DSParser", "XMLFragmentParser", "CombinedParser");

    private final PipelineWrites writes;
    private final PipelineDocs pipelineDocs;
    private final PipelineShapes pipelineShapes;
    private final WriteGuard guard;
    private final Consent consent;
    private final BuildPlan plan;
    private final BuildRecords records;
    private final PipelineTemplates templates;
    private final EventVersions eventVersions;
    // An aggregated feed's source type groups; none in tests that make the tool themselves.
    private Provider<SourceTypeGroups> groupsProvider;
    // The build's catalogue of event types; none in tests that make the tool themselves.
    private Provider<CatalogueNotes> catalogueNotesProvider;
    // The pipelines' inheritance; none in tests that make the tool themselves.
    private Provider<PipelineInheritance> inheritanceProvider;

    @Inject
    CreatePipelineTool(final PipelineWrites writes,
                       final PipelineDocs pipelineDocs,
                       final PipelineShapes pipelineShapes,
                       final WriteGuard guard,
                       final Consent consent,
                       final BuildPlan plan,
                       final BuildRecords records,
                       final PipelineTemplates templates,
                       final EventVersions eventVersions) {
        this.writes = writes;
        this.pipelineDocs = pipelineDocs;
        this.pipelineShapes = pipelineShapes;
        this.guard = guard;
        this.consent = consent;
        this.plan = plan;
        this.records = records;
        this.templates = templates;
        this.eventVersions = eventVersions;
    }

    /// Where an aggregated feed's source type groups are found (set by injection; none in tests that make the tool
    /// themselves).
    ///
    /// @param groups The feed's source type groups.
    @Inject
    void setGroups(final Provider<SourceTypeGroups> groups) {
        this.groupsProvider = groups;
    }

    /// Where the build's catalogue of event types is kept (set by injection; none in tests that make the tool
    /// themselves): a next version of a promoted pipeline starts from the promoted catalogue.
    ///
    /// @param catalogueNotes The build's catalogue.
    @Inject
    void setCatalogueNotes(final Provider<CatalogueNotes> catalogueNotes) {
        this.catalogueNotesProvider = catalogueNotes;
    }

    /// Says which template a pipeline inherits from and flags where that differs from its predecessor's or its
    /// siblings', or where it sets an XSLT its template supplies (set by injection; none in tests that make the tool
    /// themselves).
    ///
    /// @param inheritance The pipelines' inheritance.
    @Inject
    void setInheritance(final Provider<PipelineInheritance> inheritance) {
        this.inheritanceProvider = inheritance;
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.CONTENT;
    }

    @Override
    public boolean isReadOnly() {
        // It creates a pipeline.
        return false;
    }

    @Override
    public boolean confirmsItself() {
        // The user confirms the template and name (or corrects the name) in a form before it is made.
        return true;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .checksDocuments(DocumentPermission.VIEW, DocumentPermission.EDIT)
                .note("The pipeline is created in the build folder as the user, who needs Create there, Edit on "
                      + "the pipeline, and View (or Use) on the template and the documents it names.")
                .build();
    }

    @Override
    public boolean asksConsent() {
        // Its calls may ask the user's consent (Consent), so its definition offers shown_id.
        return true;
    }

    @Override
    public ToolDefinition definition() {
        return ToolDefinition.builder()
                .name(NAME)
                .description(BuildPlan.onboardingLabel(NAME)
                             + "Create a new pipeline as a child of a template, setting only what the child "
                             + "supplies. It keeps the template's structure and defaults (including any optional "
                             + "steps such as an empty decoration XSLT), unless replace_parser swaps the parser, "
                             + "readers puts readers before it or split sets (or adds) its SplitFilter. "
                             + "References attach reference data for stroom:lookup(). It refuses an XSLT or text "
                             + "converter from outside the build (a new source gets its own, from "
                             + "build_translation_xslt and build_data_splitter) and a template whose parser cannot "
                             + "read the build's sample streams. A production pipeline's next version, with the "
                             + "build's XSLT: version_of= it, a child of its template, with its reference data if "
                             + "the user keeps them. An aggregated feed's source type group has a pipeline of its "
                             + "own: group= names it ('<feed> <group>' by default) and sets translationFilter.xslt "
                             + "to the group's XSLT (refused when another pipeline of the build runs it); its "
                             + "stream appender writes to the group's output feed where it has one of its own "
                             + "(refused until create_feed group= has made it), its reference data is the group's "
                             + "unless references are given, and the registry then names the pipeline for the "
                             + "group. The feed's common module and helpers are imported, never a pipeline's XSLT. "
                             + "The user confirms the template and name first.")
                .parameters(ObjectSchema.builder()
                        .addStringProperty(NAME_ARG, "Pipeline name following the environment's convention, with "
                                                     + "its version (e.g. 'Acme-V1.0-Events': promotion files it "
                                                     + "under that version). A source type group's new "
                                                     + "pipeline is proposed with the group's pipeline name, as "
                                                     + "build_translation_xslt named it, whatever is given here.")
                        .addStringProperty(GROUP_ARG, "An aggregated feed's source type group whose pipeline this "
                                                      + "is (build_translation_xslt group= saved it): its XSLT is "
                                                      + "the pipeline's.")
                        .addStringProperty(TEMPLATE_UUID_ARG, "Parent template, from find_pipeline_templates (its "
                                                              + "UUID; `template` takes a UUID or a name too).")
                        .addProperty(SET_PROPERTIES_ARG, propertiesSchema("What the child supplies "
                                                                          + "(translationFilter.xslt, "
                                                                          + "dsParser.textConverter), as objects: "
                                                                          + PropertyValue.EXAMPLE + ". May be left "
                                                                          + "for update_pipeline once the XSLT and "
                                                                          + "converter are saved."))
                        .addStringProperty(BUILD_ARG, "The build this pipeline belongs to; defaults to the build "
                                                      + "this session is working on (start_onboarding / "
                                                      + "start_build).")
                        .addStringProperty(TEMPLATE_ARG, "The template's UUID or exact name, instead of "
                                                         + "template_uuid.")
                        .addStringProperty(DESCRIPTION_ARG, "What the pipeline does, kept on the pipeline doc.")
                        .addStringProperty(REPLACE_PARSER_ARG, "Parser element type to use instead of the "
                                                               + "template's, e.g. 'XMLFragmentParser' for XML "
                                                               + "fragments (several root elements) when no "
                                                               + "template has one. It takes the template's "
                                                               + "parser's place and links, with the id of its "
                                                               + "type (xmlFragmentParser), which set_properties "
                                                               + "may address (xmlFragmentParser.textConverter).")
                        .addProperty(PipelineStructure.READERS_ARG, PipelineStructure.readersSchema())
                        .addProperty(PipelineStructure.SPLIT_ARG, PipelineStructure.splitSchema())
                        .addProperty(REFERENCES_ARG, referencesSchema("Reference data the translation looks up "
                                                                      + "(the mapping's lookup entries): the feed "
                                                                      + "and its loader pipeline, from "
                                                                      + "find_reference_data."))
                        .addBooleanProperty(REUSE_EXISTING_DOCS_ARG, "Only when the user says an XSLT or text "
                                                                     + "converter that already exists outside "
                                                                     + "this build is the right one for this "
                                                                     + "pipeline. Otherwise the child's documents "
                                                                     + "must be ones this build made.")
                        .addBooleanProperty(ACCEPT_PARSER_MISMATCH_ARG, "Only when the user says to use this "
                                                                        + "template although the build's sample "
                                                                        + "is not in a format its parser reads.")
                        .addEnumProperty(STANDALONE_ARG, List.of("kafka", "events"), "events: a last resort, only "
                                                                          + "when this Stroom has no translation "
                                                                          + "template at all and the user has no "
                                                                          + "pipeline to base it on: an events "
                                                                          + "pipeline of its own, as Stroom's "
                                                                          + "standard Event Data templates are "
                                                                          + "made, its parser read from the "
                                                                          + "build's sample; set_properties gives "
                                                                          + "translationFilter.xslt (and the "
                                                                          + "parser's textConverter where it has "
                                                                          + "one). kafka: only when no forwarding "
                                                                          + "template "
                                                                          + "exists (find_pipeline_templates "
                                                                          + "stage=forwarding, and the standing "
                                                                          + "instructions name none): a pipeline "
                                                                          + "of its own sending Events to Kafka, "
                                                                          + "Source -> xmlParser -> splitFilter "
                                                                          + "(one Event a record) -> xsltFilter "
                                                                          + "-> schemaFilter (kafka-records:1) -> "
                                                                          + "standardKafkaProducer; "
                                                                          + "set_properties gives xsltFilter.xslt "
                                                                          + "and standardKafkaProducer.kafkaConfig."
                                                                          + " The user confirms the chain.")
                        .addStringProperty(VERSION_OF_ARG, "The pipeline this one is the next version of (V1.2's, "
                                                           + "for a V1.3 with the build's new XSLT): its template "
                                                           + "is the parent, unless template is given, and "
                                                           + "promotion puts the new version beside it. To keep its "
                                                           + "XSLT as it is and change only parts, copy_pipeline "
                                                           + "instead.")
                        .addBooleanProperty(KEEP_REFERENCES_ARG, "With version_of: whether the new version loads "
                                                                 + "the reference data that pipeline loads (for its "
                                                                 + "lookups), as the user chooses. Asked for when it "
                                                                 + "loads any.")
                        .build())
                .build();
    }

    @Override
    public ToolResult execute(final ToolCall call, final ToolCallContext context) {
        try {
            return JsonResults.of(create(call, context));
        } catch (final ToolRefusal e) {
            return JsonResults.refused(e);
        } catch (final PipelineUnreadableException e) {
            return JsonResults.refused("Stroom can't load the pipeline: " + e.getMessage());
        }
    }

    private Map<String, Object> create(final ToolCall call, final ToolCallContext context) {
        final String build = plan.resolveBuild(context, stringArg(call, BUILD_ARG), NAME);
        final List<PropertyValue> given = new ArrayList<>(PropertyValue.listOf(argsMap(call).get(SET_PROPERTIES_ARG),
                SET_PROPERTIES_ARG));
        // A source type group's pipeline: its XSLT the group's, named for it unless a name is given.
        final Optional<SourceTypeGroups.GroupRun> group = groupGiven(build, stringArg(call, GROUP_ARG), given);
        final String proposed = NullSafe.nonBlankStringElse(stringArg(call, NAME_ARG), group
                .map(run -> SourceTypeGroups.pipelineName(run.feed(), run.group()))
                .orElse(null));
        if (proposed == null) {
            throw new ToolRefusal("Give name");
        }
        final String description = NullSafe.string(rawArg(call, DESCRIPTION_ARG));
        final boolean reuse = ToolArgs.flag(call, REUSE_EXISTING_DOCS_ARG);
        final String templateGiven = stringArg(call, TEMPLATE_UUID_ARG) != null
                ? stringArg(call, TEMPLATE_UUID_ARG)
                : stringArg(call, TEMPLATE_ARG);
        final String versionOf = stringArg(call, VERSION_OF_ARG);
        if (stringArg(call, STANDALONE_ARG) != null) {
            if (templateGiven != null || versionOf != null) {
                throw new ToolRefusal("standalone is for when there is no template: give it, or a template, not "
                                      + "both");
            }
            if (!"events".equals(stringArg(call, STANDALONE_ARG))) {
                return standaloneKafka(call, context, build, proposed, description, given, reuse);
            }
            // A group's Events pipeline of its own is named for the group too, as one from a template is.
            final Optional<String> groupName = group.flatMap(SourceTypeGroups.GroupRun::pipelineToMake)
                    .filter(named -> !named.equals(proposed));
            return standaloneEvents(call, context, build, groupName.orElse(proposed), description, given, reuse,
                    groupName.map(named -> groupNameNote(group.get(), named, proposed)).orElse(null));
        }
        final Object keeping = ToolArgs.raw(call, KEEP_REFERENCES_ARG);
        final Boolean keepReferences = keeping == null
                ? null
                : ToolArgs.flag(keeping);
        if (keepReferences != null && versionOf == null) {
            throw new ToolRefusal("keep_references is for a new version (version_of=): other reference data go in "
                                  + "references");
        }
        return fromTemplate(call, context, new FromTemplate(build, proposed, templateGiven, given, description,
                stringArg(call, REPLACE_PARSER_ARG),
                ReferenceRequest.listOf(argsMap(call).get(REFERENCES_ARG), REFERENCES_ARG), reuse,
                ToolArgs.flag(call, ACCEPT_PARSER_MISMATCH_ARG), versionOf, keepReferences,
                PipelineStructure.ReaderRequest.listOf(argsMap(call).get(PipelineStructure.READERS_ARG),
                        PipelineStructure.READERS_ARG),
                PipelineStructure.SplitRequest.of(argsMap(call).get(PipelineStructure.SPLIT_ARG),
                        PipelineStructure.SPLIT_ARG)));
    }

    /// Creates a pipeline as a child of a template, setting only what the child supplies: create_pipeline's path,
    /// for a tool that gives its arguments itself (create_indexing_pipeline). The user confirms the template and
    /// name (or corrects the name) first.
    ///
    /// @param call    The call asking, whose id tells its forms apart in a chat.
    /// @param context The call's context.
    /// @param request What the pipeline is made from.
    /// @return create_pipeline's result: the pipeline made, with `next`; or the confirmation round to return.
    /// @throws ToolRefusal if the template, its properties or the user's answer don't allow it.
    /// @throws PipelineUnreadableException if Stroom can't load the template.
    Map<String, Object> fromTemplate(final ToolCall call,
                                     final ToolCallContext context,
                                     final FromTemplate request) {
        final String build = request.build();
        final List<PropertyValue> given = request.properties();
        final String description = request.description();
        final String replaceParser = request.replaceParser();
        final Version version = version(request);
        final PipelineDoc previous = version.previous();
        final String templateUuid = writes.templateUuid(version.template());
        final PipelineDoc template = pipelineDocs.read(templateUuid);
        final Layout merged = writes.layout(templateUuid);
        final Set<String> elements = new LinkedHashSet<>(merged.elements().keySet());
        final PipelineDataBuilder data = new PipelineDataBuilder();
        final Map<String, String> elementTypes = new LinkedHashMap<>(merged.elements());
        Swap swap = null;
        if (replaceParser != null) {
            swap = PipelineWrites.swapParser(merged, replaceParser);
            swap.applyTo(data);
            elements.remove(swap.removed().getId());
            elements.add(swap.newId());
            elementTypes.put(swap.newId(), replaceParser);
        }
        // The readers before the parser and the SplitFilter after it, in the child only: given, or, for a new
        // version, those the version it follows added.
        final PipelineStructure.Delta delta = new PipelineStructure.Delta(data);
        final List<PipelineStructure.ReaderRequest> readers = new ArrayList<>(request.readers());
        PipelineStructure.SplitRequest split = request.split();
        if (previous != null) {
            final Layout before = writes.layout(previous.getUuid());
            if (readers.isEmpty()) {
                readers.addAll(PipelineStructure.addedReaders(before, previous.getPipelineData(), "as "
                                                                                                 + previous.getName()
                                                                                                 + " has it"));
            }
            if (split == null) {
                split = PipelineStructure.addedSplit(before, previous.getPipelineData());
            }
        }
        final PipelineStructure.Change readerChange = PipelineStructure.insertReaders(merged.withLayer(data.build()),
                delta, readers, "the pipeline once it is made");
        final PipelineStructure.Change splitChange = PipelineStructure.split(merged.withLayer(data.build()), delta,
                split, "the pipeline once it is made");
        final Layout planned = merged.withLayer(data.build());
        planned.elements().forEach((id, type) -> {
            elements.add(id);
            elementTypes.put(id, type);
        });
        final Set<String> unknown = new HashSet<>();
        given.forEach(property -> unknown.add(property.element()));
        unknown.removeAll(elements);
        PipelineWrites.oneParser(unknown, elementTypes);
        PipelineStructure.refuseUnknownElements(unknown, writes.elementTypes(), elementTypes,
                "the pipeline once it is made (create it without it first)");
        if (!unknown.isEmpty()) {
            throw new ToolRefusal("The pipeline has no element(s) " + ToolText.list(
                    PipelineWrites.sorted(unknown)) + "; its elements are " + ToolText.list(
                    PipelineWrites.sorted(elements)));
        }
        PipelineWrites.keepValidation(merged.elements(), given);
        PipelineStructure.checkFindReplace(elementTypes, given);
        final List<PropertyValue> withStructure = new ArrayList<>(given);
        readerChange.properties().stream()
                .filter(property -> given.stream().noneMatch(set -> set.dotted().equals(property.dotted())))
                .forEach(withStructure::add);
        splitChange.properties().stream()
                .filter(property -> given.stream().noneMatch(set -> set.dotted().equals(property.dotted())))
                .forEach(withStructure::add);
        final Typed typed = writes.typedProperties(elementTypes, withStructure);
        // The parser first: a template whose parser can't read the sample is the wrong one, whatever else it lacks
        // (seen: an XML source refused the Data Splitter template for want of a text converter, not for its
        // parser).
        // A pipeline fed the build's Events (a CEF pipeline, say) doesn't read the raw sample.
        writes.parserReadsSample(build, merged, replaceParser, request.acceptParserMismatch()
                                                               || writes.readsEvents(typed.properties(),
                eventVersions.eventsNamespaces()), typed.properties());
        // A sample whose fields a control character separates needs its reader (the splitter was built from the text
        // as that reads it); warned of what would take the separator out instead.
        final List<String> warnings = new ArrayList<>();
        if (!writes.readsEvents(typed.properties(), eventVersions.eventsNamespaces())) {
            final List<Map<String, Object>> sampleReaders = writes.neededReaders(build, planned,
                    merged.properties(), typed.properties());
            if (!request.acceptParserMismatch()) {
                // Not for a pipeline said not to read the sample (an indexing pipeline reads Events).
                PipelineStructure.refuseMissingReaders(sampleReaders, merged.properties(), typed.properties(),
                        planned);
            }
            warnings.addAll(PipelineStructure.separatorWarnings(sampleReaders, merged.properties(),
                    typed.properties(), planned));
        }
        final Filled slots = writes.fillOpenSlots(build, merged, replaceParser, typed.properties(), previous);
        final List<PropertyValue> properties = new ArrayList<>(slots.properties());
        final List<String> filled = new ArrayList<>(slots.filled());
        if (previous != null) {
            final List<PropertyValue> kept = PipelineWrites.plainSettings(previous, elementTypes, properties);
            properties.addAll(kept);
            kept.forEach(property -> filled.add(property.dotted() + " = " + ToolText.str(property.value()) + " (as "
                                                + previous.getName() + " has it)"));
        }
        if (WriteGuard.STAGE_ROLES.get("translation").equals(pipelineShapes.role(templateUuid))) {
            schemaGroupProperties(context, build, merged.elements()).forEach(property -> {
                properties.add(property);
                filled.add(property.dotted() + " = " + property.value() + " (the schema group of the event-logging "
                           + "XML schema document the user chose)");
            });
        }
        final Optional<PropertyValue> array = writes.jsonArrayParser(merged.elements(), properties,
                writes.sampleIsArray(build));
        array.ifPresent(property -> {
            properties.add(property);
            filled.add(property.element() + ".addRootObject = false (the sample is a JSON array: each item is a "
                       + "record)");
        });
        // The user chose to keep long values whole: the JSON parser keeps them (unless set here already).
        LongValues.parserLimit(records, build, elementTypes, setProperties(merged, properties))
                .filter(limit -> properties.stream().noneMatch(property -> property.element().equals(limit.element())
                                                                           && property.name().equals(limit.name())))
                .ifPresent(limit -> {
                    properties.add(limit);
                    filled.add(limit.dotted() + " = " + limit.value() + " (the user chose to keep string values "
                               + "longer than the JSON parser's default limit whole)");
                });
        writes.ownDocuments(build, properties, request.reuseExistingDocs(), previous);
        // An aggregated feed's common module or helpers is never a pipeline's XSLT.
        refuseImportedModules(properties);
        // A source type group's pipeline: its output feed and the reference data the group looks up.
        final Optional<SourceTypeGroups.GroupRun> group = groupRun(build, properties);
        // A group's new pipeline is named as build_translation_xslt named it, whatever name the agent passed (seen
        // in chat 184: the agent's own name was kept); the user can still change it in the form.
        final Optional<String> groupName = previous == null
                ? group.flatMap(SourceTypeGroups.GroupRun::pipelineToMake)
                : Optional.empty();
        final String proposed = groupName.orElse(request.name());
        final String replaced = groupName.isPresent() && !groupName.get().equals(request.name())
                ? request.name()
                : null;
        final List<ReferenceRequest> requested = new ArrayList<>(ReferenceRequest.contextFeedsFilled(
                request.references(), group.map(run -> List.of(run.feed())).orElseGet(() -> plan.inputFeeds(build))));
        if (group.isPresent()) {
            refuseRunElsewhere(build, group.get());
            properties.addAll(groupFeed(group.get(), merged, properties, filled));
            if (requested.isEmpty()) {
                group.get().references().forEach(reference -> requested.add(ReferenceRequest.kept(reference, null,
                        group.get().feed())));
            }
        }
        final List<PipelineReference> references = new ArrayList<>(writes.referenceEntries(merged, requested));
        references.addAll(PipelineWrites.carriedReferences(merged, version.carried(), references));
        final List<String> left = previous == null
                ? List.of()
                : PipelineWrites.notCarried(previous, properties).stream()
                        .filter(line -> readerChange.ids().stream().noneMatch(id -> line.startsWith("element " + id
                                                                                                     + " "))
                                        && splitChange.ids().stream().noneMatch(id -> line.startsWith("element " + id
                                                                                                      + " ")))
                        .toList();
        final List<String> sets = properties.stream().map(PropertyValue::dotted).toList();
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put("build", build);
        details.put("pipeline name", replaced == null
                ? proposed
                : proposed + " (group '" + group.get().group() + "''s pipeline name, in place of '" + replaced
                  + "')");
        details.put("template", template.getName());
        if (previous != null) {
            details.put("new version of", previous.getName());
        }
        if (!left.isEmpty()) {
            details.put("set in " + previous.getName() + ", not here", left);
        }
        details.put("sets", sets);
        if (!filled.isEmpty()) {
            details.put("filled from the build", filled);
        }
        if (!slots.stillOpen().isEmpty()) {
            details.put("still to set", slots.stillOpen());
        }
        if (swap != null) {
            details.put("parser", replaceParser + " in place of the template's " + swap.oldType());
        }
        if (!readerChange.shown().isEmpty()) {
            details.put("readers before the parser", readerChange.shown());
        }
        if (!splitChange.shown().isEmpty()) {
            details.put("split", splitChange.shown());
        }
        if (!warnings.isEmpty()) {
            details.put("warning", warnings);
        }
        if (!references.isEmpty()) {
            details.put("reference data", references.stream().map(PipelineWrites::describe).toList());
        }
        consent.require(call, context, Consent.Request.confirmation(NAME,
                        "Create pipeline '" + proposed + "' from template '" + template.getName() + "'", details)
                .withEditable(NAME_ARG, "Pipeline name", proposed));
        // The user may have corrected it in the form.
        final String name = consent.edited(context, NAME_ARG, proposed);
        final String role = pipelineShapes.role(templateUuid);
        final Map<String, String> keys = new LinkedHashMap<>(typed.keys());
        final List<PropertyValue> added = properties.subList(typed.properties().size(), properties.size());
        final Typed addedTyped = writes.typedProperties(elementTypes, added);
        keys.putAll(addedTyped.keys());
        final List<PropertyValue> toSet = new ArrayList<>(typed.properties());
        toSet.addAll(addedTyped.properties());
        references.forEach(data::addPipelineReference);
        // Not the previous version's converter, which a new version runs where it is, in production.
        final Set<String> theirs = new HashSet<>();
        if (previous != null) {
            PipelineDocs.addedProperties(previous).forEach(property -> theirs.add(NullSafe.get(property.getValue(),
                    PipelinePropertyValue::getEntity, DocRef::getUuid)));
        }
        final PipelineDoc doc = guard.createFilled(PipelineDoc.TYPE, name, build, ref -> {
            if (role != null && WriteGuard.SOURCE_ROLES.contains(role)) {
                // The build's text converter and XSLT it runs, made before it, go where it went: Events or Records.
                for (final PropertyValue property : toSet) {
                    if ((TextConverterDoc.TYPE.equals(property.docType()) || XsltDoc.TYPE.equals(property.docType()))
                        && property.docUuid() != null && !theirs.contains(property.docUuid())) {
                        guard.moveToRole(build, new DocRef(property.docType(), property.docUuid()), role);
                    }
                }
            }
            PipelineDoc child = described(pipelineDocs.read(ref.getUuid()), description).copy()
                    .parentPipeline(new DocRef(PipelineDoc.TYPE, templateUuid, template.getName()))
                    .pipelineData(data.build())
                    .build();
            for (final PropertyValue property : toSet) {
                child = PipelineDocs.withProperty(child, property.element(), property.name(),
                        writes.value(property, keys.get(property.dotted())));
            }
            return pipelineDocs.write(child);
        }, false, role);
        final Map<String, DocRef> renamed = previous == null
                ? Map.of()
                : recordVersion(build, doc.asDocRef(), previous, toSet, group);
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("type", PipelineDoc.TYPE);
        result.put("uuid", doc.getUuid());
        result.put("name", doc.getName());
        result.put("template", template.getName());
        if (group.isPresent()) {
            // The registry names the pipeline for the group.
            result.put("group", group.get().group());
            result.put("source_types", groupsProvider.get().pipelineMade(context, build, group.get().group(),
                    new DocRef(PipelineDoc.TYPE, doc.getUuid(), doc.getName()), renamed));
            if (replaced != null && proposed.equals(name)) {
                result.put("name_note", groupNameNote(group.get(), proposed, replaced));
            }
        }
        if (!renamed.isEmpty()) {
            result.put("renamed", renamed.values().stream()
                    .map(named -> named.getType() + " now '" + named.getName() + "', named for this version as "
                                  + "the pipeline is")
                    .toList());
        }
        if (previous != null) {
            result.put("version_of", previous.getName());
            // Which template the new version inherits, flagged where it isn't its predecessor's or its siblings'
            // (where the predecessor lives), as a fact (decided with the user, 2026-11-25).
            if (inheritanceProvider != null) {
                inheritanceProvider.get().facts(doc.getUuid(), previous.getUuid(), null)
                        .ifPresent(facts -> result.put("inheritance", facts.toMap()));
            }
            // Said plainly: a production version importing a module that no longer exists fails, whatever this
            // build does (seen in chat 192).
            final List<String> broken = pipelineShapes.brokenImports(previous.getUuid()).stream()
                    .map(line -> "Production pipeline '" + previous.getName() + "': " + line + ". Tell the user.")
                    .toList();
            if (!broken.isEmpty()) {
                result.put("production_imports_broken", broken);
            }
            if (catalogueNotesProvider != null && guard.buildOf(previous.asDocRef()).isEmpty()) {
                // A next version of a promoted pipeline starts from the promoted catalogue of event types.
                catalogueNotesProvider.get().carryInto(build, previous.asDocRef())
                        .ifPresent(said -> result.put("source_notes", said));
            }
        }
        if (!left.isEmpty()) {
            result.put("set_in_" + previous.getName() + "_not_here", left);
        }
        result.put("sets", sets);
        if (!filled.isEmpty()) {
            result.put("filled_from_build", filled);
        }
        if (!slots.stillOpen().isEmpty()) {
            result.put("still_to_set", slots.stillOpen());
            result.put("hint", "The pipeline cannot run until " + ToolText.list(slots.stillOpen())
                               + " is set: save the translation XSLT (build_translation_xslt build=, name=) and "
                               + "update_pipeline with set_properties=[{element, name: 'xslt', doc_uuid, "
                               + "doc_type: 'XSLT'}]");
        }
        if (!references.isEmpty()) {
            result.put("reference_data", references.stream().map(MergedPipeline::describe).toList());
        }
        if (!readerChange.shown().isEmpty()) {
            result.put("readers", readerChange.shown());
        }
        if (!splitChange.shown().isEmpty()) {
            result.put("split", splitChange.shown());
        }
        if (!warnings.isEmpty()) {
            result.put("warnings", warnings);
        }
        return plan.withNext(context, build, result);
    }

    // The properties the template sets and those about to be set, each by its element and name.
    private static Map<ElementProperty, Object> setProperties(final Layout merged,
                                                              final List<PropertyValue> properties) {
        return setProperties(merged.properties(), properties);
    }

    // The properties already set (a template's; none for a pipeline of its own) and those about to be set, each by
    // its element and name.
    private static Map<ElementProperty, Object> setProperties(final Map<ElementProperty, Object> already,
                                                              final List<PropertyValue> properties) {
        final Map<ElementProperty, Object> set = new LinkedHashMap<>(already);
        properties.forEach(property -> set.put(new ElementProperty(property.element(), property.name()),
                property.value()));
        return set;
    }

    /// The schema group each schema filter of a translation pipeline needs, so that Stroom validates with the
    /// event-logging XML schema document the user chose where it holds the version in more than one: its schema
    /// filter otherwise takes whichever it lists first. Set by the tool, never by the agent (keepValidation).
    ///
    /// @param context  The call's context.
    /// @param build    The build.
    /// @param elements The pipeline's elements, id to type.
    /// @return `schemaGroup` for each SchemaFilter; empty when there is nothing to tell apart.
    /// @throws ToolRefusal if the documents can't be told apart by schema group ([EventVersions#schemaGroupFor]).
    List<PropertyValue> schemaGroupProperties(final ToolCallContext context,
                                              final String build,
                                              final Map<String, String> elements) {
        final Optional<String> group = eventVersions.schemaGroupFor(context, build);
        if (group.isEmpty()) {
            return List.of();
        }
        return elements.entrySet().stream()
                .filter(element -> PipelineWrites.VALIDATION.contains(element.getValue()))
                .map(element -> PropertyValue.plain(element.getKey(), "schemaGroup", group.get()))
                .toList();
    }

    /// A pipeline of its own sending Events to Kafka, where the environment has no template for one.
    ///
    /// Built as the environment's own Kafka pipeline is (live: XMLParser, SplitFilter, XSLTFilter, SchemaFilter on
    /// kafka-records:1, StandardKafkaProducer), but one Event a record: kafka-records v1.1 takes a single
    /// kafkaRecord a document, so a split of 100 (that pipeline's) fails the schema filter whenever a chunk holds
    /// more than one.
    private Map<String, Object> standaloneKafka(final ToolCall call,
                                                final ToolCallContext context,
                                                final String build,
                                                final String proposed,
                                                final String description,
                                                final List<PropertyValue> given,
                                                final boolean reuse) {
        final Map<String, String> types = new LinkedHashMap<>();
        KAFKA_CHAIN.forEach(entry -> types.put(entry.getKey(), entry.getValue()));
        final Set<String> givenKeys = new HashSet<>();
        given.forEach(property -> givenKeys.add(property.dotted()));
        final Set<String> unknown = new HashSet<>();
        given.forEach(property -> unknown.add(property.element()));
        unknown.removeAll(types.keySet());
        if (!unknown.isEmpty()) {
            throw new ToolRefusal("The Kafka pipeline has no element(s) " + ToolText.list(
                    PipelineWrites.sorted(unknown)) + "; its elements are " + ToolText.list(
                    List.copyOf(types.keySet())));
        }
        final List<String> missing = List.of("xsltFilter.xslt", "standardKafkaProducer.kafkaConfig").stream()
                .filter(key -> !givenKeys.contains(key))
                .toList();
        if (!missing.isEmpty()) {
            throw new ToolRefusal("set_properties needs " + ToolText.list(missing) + ": the CEF XSLT "
                                  + "draft_cef_mapping saved, and the KafkaConfig the user picks "
                                  + "(draft_cef_mapping lists them as kafka_configs)");
        }
        final Set<String> fixed = Set.of("splitFilter.splitCount", "schemaFilter.namespaceURI");
        final List<PropertyValue> properties = new ArrayList<>();
        properties.add(PropertyValue.plain("splitFilter", "splitCount", 1L));
        properties.add(PropertyValue.plain("schemaFilter", "namespaceURI", "kafka-records:1"));
        given.stream()
                .filter(property -> !fixed.contains(property.dotted()))
                .forEach(properties::add);
        writes.ownDocuments(build, properties, reuse);
        final Typed typed = writes.typedProperties(types, properties);
        final String chain = String.join(" -> ", types.keySet());
        final List<String> sets = typed.properties().stream().map(PropertyValue::dotted).toList();
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put("build", build);
        details.put("pipeline name", proposed);
        details.put("template", "none: a pipeline of its own");
        details.put("chain", chain);
        details.put("sets", sets);
        details.put("sends", "each Event, once processed, as a Kafka record through the KafkaConfig set here "
                             + "(stepping sends nothing)");
        consent.require(call, context, Consent.Request.confirmation(NAME,
                        "Create pipeline '" + proposed + "' with no template: " + chain, details)
                .withEditable(NAME_ARG, "Pipeline name", proposed));
        final String name = consent.edited(context, NAME_ARG, proposed);
        final PipelineDataBuilder data = new PipelineDataBuilder();
        String previous = null;
        for (final Map.Entry<String, String> element : KAFKA_CHAIN) {
            data.addElement(new PipelineElement(element.getKey(), element.getValue()));
            if (previous != null) {
                data.addLink(previous, element.getKey());
            }
            previous = element.getKey();
        }
        final PipelineDoc doc = guard.createFilled(PipelineDoc.TYPE, name, build, ref -> {
            PipelineDoc made = described(pipelineDocs.read(ref.getUuid()), description).copy()
                    .pipelineData(data.build())
                    .build();
            for (final PropertyValue property : typed.properties()) {
                made = PipelineDocs.withProperty(made, property.element(), property.name(),
                        writes.value(property, typed.keys().get(property.dotted())));
            }
            return pipelineDocs.write(made);
        }, false, "CEF");
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("type", PipelineDoc.TYPE);
        result.put("uuid", doc.getUuid());
        result.put("name", doc.getName());
        result.put("template", null);
        result.put("chain", chain);
        result.put("sets", sets);
        return plan.withNext(context, build, result);
    }

    /// An events pipeline of its own, the last resort where this Stroom has no translation template at all (seen
    /// asked in testing: what if there are none?). Built as Stroom's standard Event Data templates are: the parser
    /// the build's sample needs, a record count, one Event a split, the translation XSLT, the schema filter on the
    /// EVENTS group (validation is kept), and Events written to the stream's feed.
    private Map<String, Object> standaloneEvents(final ToolCall call,
                                                 final ToolCallContext context,
                                                 final String build,
                                                 final String proposed,
                                                 final String description,
                                                 final List<PropertyValue> given,
                                                 final boolean reuse,
                                                 final String nameNote) {
        final List<String> existing = templateNames("translation");
        if (!existing.isEmpty()) {
            throw new ToolRefusal("standalone='events' is only for a Stroom with no translation template, and this "
                                  + "one has " + ToolText.list(existing) + ": inherit one (create_pipeline "
                                  + "template=...), with replace_parser= if its parser doesn't read the sample.");
        }
        final Map<String, Object> sample = plan.sampleFormat(build)
                .orElseThrow(() -> new ToolRefusal("standalone='events' reads its parser from the build's sample: "
                                                   + "upload it first (upload_sample), or survey the feed"));
        final String parser = BuildPlan.PARSER_FOR_FORMAT.getOrDefault(String.valueOf(sample.get("format")),
                List.of("DSParser")).getFirst();
        final String parserId = PipelineWrites.elementId(parser);
        final Map<String, String> types = new LinkedHashMap<>();
        types.put("Source", "Source");
        types.put(parserId, parser);
        EVENTS_CHAIN.forEach(entry -> types.put(entry.getKey(), entry.getValue()));
        final Set<String> unknown = new HashSet<>();
        given.forEach(property -> unknown.add(property.element()));
        unknown.removeAll(types.keySet());
        PipelineWrites.oneParser(unknown, types);
        if (!unknown.isEmpty()) {
            throw new ToolRefusal("The events pipeline has no element(s) " + ToolText.list(
                    PipelineWrites.sorted(unknown)) + "; its elements are " + ToolText.list(
                    List.copyOf(types.keySet())));
        }
        final Set<String> givenKeys = new HashSet<>();
        given.forEach(property -> givenKeys.add(property.dotted()));
        final List<String> needed = new ArrayList<>(List.of("translationFilter.xslt"));
        if (CONVERTER_PARSERS.contains(parser)) {
            needed.add(parserId + ".textConverter");
        }
        final List<String> missing = needed.stream().filter(key -> !givenKeys.contains(key)).toList();
        if (!missing.isEmpty()) {
            throw new ToolRefusal("set_properties needs " + ToolText.list(missing) + ": the build's translation XSLT "
                                  + "(build_translation_xslt saved it)" + (CONVERTER_PARSERS.contains(parser)
                    ? " and its text converter (build_data_splitter save_as=, or save_text_converter)"
                    : ""));
        }
        final Set<String> fixed = Set.of("readRecordCountFilter.countRead", "writeRecordCountFilter.countRead",
                "splitFilter.splitDepth", "splitFilter.splitCount", "schemaFilter.schemaGroup",
                "streamAppender.streamType");
        final List<PropertyValue> properties = new ArrayList<>();
        properties.add(PropertyValue.plain("readRecordCountFilter", "countRead", true));
        properties.add(PropertyValue.plain("writeRecordCountFilter", "countRead", false));
        properties.add(PropertyValue.plain("splitFilter", "splitDepth", 1L));
        properties.add(PropertyValue.plain("splitFilter", "splitCount", 100L));
        // The schema group of the event-logging document the user chose, where there are several of the version.
        properties.add(PropertyValue.plain("schemaFilter", "schemaGroup", eventVersions.schemaGroupFor(context, build)
                .orElse("EVENTS")));
        properties.add(PropertyValue.plain("streamAppender", "streamType", "Events"));
        given.stream()
                .filter(property -> !fixed.contains(property.dotted()))
                .forEach(properties::add);
        writes.jsonArrayParser(types, properties, writes.sampleIsArray(build)).ifPresent(properties::add);
        // The user chose to keep long values whole: the JSON parser keeps them, as one from a template does (unless
        // set here already).
        LongValues.parserLimit(records, build, types, setProperties(Map.of(), properties))
                .filter(limit -> properties.stream().noneMatch(property -> property.element().equals(limit.element())
                                                                           && property.name().equals(limit.name())))
                .ifPresent(properties::add);
        writes.ownDocuments(build, properties, reuse);
        return withoutTemplate(call, context, new OwnPipeline(build, proposed, description, types, properties,
                "none: this Stroom has no translation template, so a pipeline of its own (a last resort), made as "
                + "Stroom's standard Event Data templates are", "translation",
                "A pipeline of its own: it inherits nothing, so a change to the environment's templates never "
                + "reaches it. Tell the user, and if a translation template is added later, a next version can "
                + "inherit it." + (nameNote == null
                        ? ""
                        : " " + nameNote)));
    }

    /// @param stage A stage (translation, discovery, ...).
    /// @return The names of this Stroom's templates for it (find_pipeline_templates' candidates).
    List<String> templateNames(final String stage) {
        return templates.find(stage).get("candidates") instanceof final List<?> list
                ? list.stream().map(candidate -> String.valueOf(JsonValues.map(candidate).get("name"))).toList()
                : List.of();
    }

    /// Creates a pipeline of its own, inheriting from no template: each element linked to the next in the order
    /// given, with the properties set. The user confirms it (and its name) in a form first. The last resort where
    /// this Stroom has no template for the work (create_pipeline standalone=, create_indexing_pipeline
    /// standalone=).
    ///
    /// @param call    The call asking, whose id tells its forms apart in a chat.
    /// @param context The call's context.
    /// @param own     What the pipeline is made of.
    /// @return The pipeline made, with `next`; or the confirmation round to return.
    /// @throws ToolRefusal if a property doesn't fit its element or the user's answer doesn't allow it.
    Map<String, Object> withoutTemplate(final ToolCall call, final ToolCallContext context, final OwnPipeline own) {
        final String build = own.build();
        final String proposed = own.name();
        final Map<String, String> types = own.types();
        final Typed typed = writes.typedProperties(types, own.properties());
        final String chain = String.join(" -> ", types.keySet());
        final List<String> sets = typed.properties().stream().map(PropertyValue::dotted).toList();
        final Map<String, Object> details = new LinkedHashMap<>();
        details.put("build", build);
        details.put("pipeline name", proposed);
        details.put("template", own.template());
        details.put("chain", chain);
        details.put("sets", sets);
        consent.require(call, context, Consent.Request.confirmation(NAME,
                        "Create pipeline '" + proposed + "' with no template: " + chain, details)
                .withEditable(NAME_ARG, "Pipeline name", proposed));
        final String name = consent.edited(context, NAME_ARG, proposed);
        final PipelineDataBuilder data = new PipelineDataBuilder();
        String previous = null;
        for (final Map.Entry<String, String> element : types.entrySet()) {
            data.addElement(new PipelineElement(element.getKey(), element.getValue()));
            if (previous != null) {
                data.addLink(previous, element.getKey());
            }
            previous = element.getKey();
        }
        final PipelineDoc doc = guard.createFilled(PipelineDoc.TYPE, name, build, ref -> {
            PipelineDoc made = described(pipelineDocs.read(ref.getUuid()), own.description()).copy()
                    .pipelineData(data.build())
                    .build();
            for (final PropertyValue property : typed.properties()) {
                made = PipelineDocs.withProperty(made, property.element(), property.name(),
                        writes.value(property, typed.keys().get(property.dotted())));
            }
            return pipelineDocs.write(made);
        }, false, PipelineShapes.STAGE_ROLES.get(own.stage()));
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("type", PipelineDoc.TYPE);
        result.put("uuid", doc.getUuid());
        result.put("name", doc.getName());
        result.put("template", null);
        result.put("chain", chain);
        result.put("sets", sets);
        result.put("note", own.note());
        return plan.withNext(context, build, result);
    }

    // The group given (group=), its XSLT added as translationFilter's where set_properties sets no XSLT; else the
    // group whose XSLT set_properties sets, if any.
    private Optional<SourceTypeGroups.GroupRun> groupGiven(final String build,
                                                           final String group,
                                                           final List<PropertyValue> given) {
        if (group == null) {
            return groupRun(build, given);
        }
        if (groupsProvider == null) {
            throw new ToolRefusal("group= is an aggregated feed's: this server has no source type groups");
        }
        final SourceTypeGroups.GroupRun run = groupsProvider.get().groupNamed(build, group);
        final Optional<PropertyValue> xslt = given.stream()
                .filter(property -> XsltDoc.TYPE.equals(property.docType()) && property.docUuid() != null)
                .findFirst();
        if (xslt.isEmpty()) {
            given.add(PropertyValue.document(TRANSLATION_FILTER, "xslt", run.xslt(), XsltDoc.TYPE));
        } else if (!run.xslt().equals(xslt.get().docUuid())) {
            throw new ToolRefusal(xslt.get().dotted() + " is not group '" + group + "''s XSLT (" + run.xslt()
                                  + "): leave it out of set_properties, and group= sets it");
        }
        return Optional.of(run);
    }

    // What the result says of a group's pipeline named for the group in place of the name the agent passed.
    private static String groupNameNote(final SourceTypeGroups.GroupRun group,
                                        final String named,
                                        final String given) {
        return "Proposed as '" + named + "', the pipeline name of source type group '" + group.group() + "' (as "
               + BuildTranslationXsltTool.NAME + " named it), not '" + given + "': a group's pipeline is named for "
               + "the group, whatever name is passed (the user can change it in the form). Use the name this "
               + "result gives from now on.";
    }

    // The source type group whose XSLT the properties set, if any.
    private Optional<SourceTypeGroups.GroupRun> groupRun(final String build, final List<PropertyValue> properties) {
        if (groupsProvider == null) {
            return Optional.empty();
        }
        for (final PropertyValue property : properties) {
            if (XsltDoc.TYPE.equals(property.docType()) && property.docUuid() != null) {
                final Optional<SourceTypeGroups.GroupRun> run = groupsProvider.get().groupOf(build,
                        property.docUuid());
                if (run.isPresent()) {
                    return run;
                }
            }
        }
        return Optional.empty();
    }

    // One pipeline per group: a group's XSLT another pipeline of the build runs already is refused.
    private void refuseRunElsewhere(final String build, final SourceTypeGroups.GroupRun group) {
        for (final WriteGuard.BuildDoc doc : guard.folderContents(build)) {
            if (!PipelineDoc.TYPE.equals(doc.type())) {
                continue;
            }
            final boolean runs = PipelineDocs.addedProperties(pipelineDocs.read(doc.uuid())).stream()
                    .map(property -> NullSafe.get(property.getValue(), PipelinePropertyValue::getEntity))
                    .anyMatch(entity -> entity != null && group.xslt().equals(entity.getUuid()));
            if (runs) {
                throw new ToolRefusal("Pipeline '" + doc.name() + "' (" + doc.uuid() + ") of the build runs group '"
                                      + group.group() + "''s XSLT already: a group has one pipeline. Carry on with "
                                      + "that one (update_pipeline), or delete it first.");
            }
        }
    }

    // The stream appenders' feed for a group whose Events go to an output feed of its own, where the properties
    // don't set it; none for one whose Events go into the feed's.
    private List<PropertyValue> groupFeed(final SourceTypeGroups.GroupRun group,
                                          final Layout merged,
                                          final List<PropertyValue> properties,
                                          final List<String> filled) {
        final Optional<String> feed = group.outputFeed();
        if (feed.isEmpty()) {
            return List.of();
        }
        if (feed.get().isBlank()) {
            throw new ToolRefusal("Group '" + group.group() + "''s Events go to an output feed of its own, not made "
                                  + "yet: create_feed name=<its name> stream_type=Events group='" + group.group()
                                  + "' first");
        }
        final Set<String> set = new HashSet<>();
        properties.forEach(property -> set.add(property.dotted()));
        final DocRef ref = writes.docRefByName(FeedDoc.TYPE, feed.get());
        final List<PropertyValue> out = new ArrayList<>();
        merged.elements().forEach((id, type) -> {
            if (STREAM_APPENDER.equals(type) && !set.contains(id + ".feed")) {
                out.add(PropertyValue.document(id, "feed", ref.getUuid(), FeedDoc.TYPE));
                filled.add(id + ".feed = " + ref.getName() + " (the output feed of group '" + group.group() + "')");
            }
        });
        return out;
    }

    // An aggregated feed's common module or helpers set as a pipeline's XSLT is refused: a source type group imports
    // them, and the group's XSLT is its own pipeline's.
    private void refuseImportedModules(final List<PropertyValue> properties) {
        for (final PropertyValue property : properties) {
            if (!XsltDoc.TYPE.equals(property.docType()) || property.docUuid() == null) {
                continue;
            }
            final Optional<ModuleChecks.Marker> marker = writes.xsltData(property.docUuid())
                    .flatMap(ModuleChecks::marker);
            if (marker.isPresent() && !SourceTypeModule.GROUP.equals(marker.get().kind())) {
                throw new ToolRefusal(property.dotted() + " is an aggregated feed's " + marker.get().kind()
                                      + " module, which its source type groups import: set it to a group's XSLT (each "
                                      + "group has a pipeline of its own)");
            }
        }
    }

    // The template a new pipeline is a child of, and for a next version (version_of), the pipeline it follows and
    // the reference data it keeps of that one's: whether to keep them is the user's, so a version of a pipeline
    // that loads any is refused until keep_references says.
    private Version version(final FromTemplate request) {
        if (request.versionOf() == null) {
            return new Version(request.template(), null, List.of());
        }
        final PipelineDoc previous = pipelineDocs.read(request.versionOf());
        String template = request.template();
        if (template == null) {
            final String parent = NullSafe.get(previous.getParentPipeline(), DocRef::getUuid);
            if (parent == null) {
                throw new ToolRefusal("'" + previous.getName() + "' inherits from no template, so a new version "
                                      + "can't be its template's child: copy_pipeline source_uuid='"
                                      + request.versionOf() + "' copies it as it is (with set_properties for the "
                                      + "build's XSLT), or give template.");
            }
            template = parent;
        }
        final List<PipelineReference> carried = CurrentTranslations.ownReferences(previous);
        if (!carried.isEmpty() && request.keepReferences() == null) {
            throw new ToolRefusal("'" + previous.getName() + "' loads reference data for its lookups: "
                                  + ToolText.list(carried.stream().map(CurrentTranslations::referenceText).toList())
                                  + ". Ask the user whether the new version keeps them (its XSLT looks them up only "
                                  + "if its mapping does), then call again with keep_references=true or false.");
        }
        return new Version(template, previous, Boolean.TRUE.equals(request.keepReferences())
                ? carried
                : List.of());
    }

    // The new pipeline as the next version of the previous one, and each build document it runs in the place of
    // one the previous version runs (its XSLT for V1.2's), so promotion puts them beside their predecessors. Such a
    // document named for the previous version is renamed for this one (seen in chat 192: a group's XSLT saved as
    // 'Messaging V1.0', production's name, ran in 'Messaging V1.1' and was promoted into its V1.1 folder so named).
    // Returns the documents renamed, by UUID.
    private Map<String, DocRef> recordVersion(final String build,
                                              final DocRef ref,
                                              final PipelineDoc previous,
                                              final List<PropertyValue> properties,
                                              final Optional<SourceTypeGroups.GroupRun> group) {
        records.update(build, ref, entry -> entry.put("version_of", previous.getUuid()));
        // A version token of a feed's or the group's own name is theirs, never the pipeline's.
        final List<String> held = new ArrayList<>(JsonValues.strings(records.load(build).get(
                BuildRecords.SOURCE_FEEDS)));
        group.ifPresent(run -> {
            held.add(run.feed());
            held.add(run.group());
        });
        final String from = VersionNames.token(previous.getName(), held).orElse(null);
        final String to = VersionNames.token(ref.getName(), held).orElse(null);
        final Map<String, DocRef> renamed = new LinkedHashMap<>();
        final Map<String, DocRef> before = new LinkedHashMap<>();
        PipelineDocs.addedProperties(previous).forEach(property -> {
            final DocRef entity = NullSafe.get(property.getValue(), PipelinePropertyValue::getEntity);
            if (entity != null) {
                before.put(property.getElement() + "." + property.getName(), entity);
            }
        });
        for (final PropertyValue property : properties) {
            final DocRef was = before.get(property.dotted());
            if (property.docUuid() != null && was != null && was.getUuid() != null
                && was.getType().equals(property.docType()) && !was.getUuid().equals(property.docUuid())) {
                records.update(build, new DocRef(property.docType(), property.docUuid()),
                        entry -> entry.put("version_of", was.getUuid()));
                renameForVersion(build, property, from, to, held).ifPresent(named ->
                        renamed.put(named.getUuid(), named));
            }
        }
        return renamed;
    }

    // A build document named for the previous version (its token `from`), renamed for the new one (`to`); empty for
    // one named otherwise, or whose new name the build has for its type already.
    private Optional<DocRef> renameForVersion(final String build,
                                              final PropertyValue property,
                                              final String from,
                                              final String to,
                                              final List<String> held) {
        final DocRef doc = new DocRef(property.docType(), property.docUuid());
        final Optional<WriteGuard.BuildDoc> inBuild = guard.folderContents(build).stream()
                .filter(each -> each.uuid().equals(property.docUuid()))
                .findFirst();
        if (inBuild.isEmpty()) {
            return Optional.empty();
        }
        final Optional<String> name = VersionNames.retokened(inBuild.get().name(), from, to, held);
        if (name.isEmpty() || guard.folderContents(build).stream()
                .anyMatch(each -> each.type().equals(property.docType()) && each.name().equals(name.get()))) {
            return Optional.empty();
        }
        guard.rename(doc, name.get());
        return Optional.of(new DocRef(property.docType(), property.docUuid(), name.get()));
    }

    // The new pipeline with the description given, if one was.
    private static PipelineDoc described(final PipelineDoc doc, final String description) {
        return NullSafe.isNonBlankString(description)
                ? doc.copy().description(description).build()
                : doc;
    }

    /// @param description What the properties are.
    /// @return The schema of a list of properties ([PropertyValue]).
    static ArraySchema propertiesSchema(final String description) {
        return ArraySchema.builder()
                .description(description)
                .items(ObjectSchema.builder()
                        .addStringProperty("element", "Element id, e.g. 'translationFilter'.")
                        .addStringProperty("name", "Property name, e.g. 'xslt', 'textConverter', 'index', "
                                                   + "'indexName'.")
                        .addStringProperty("doc_uuid", "For document properties: the document's UUID.")
                        .addStringProperty("doc_type", "For document properties: e.g. 'XSLT', 'TextConverter', "
                                                       + "'Index'.")
                        .addStringProperty("value", "For plain properties: the value, written as the type Stroom "
                                                    + "declares for it (true/false, a number, text).")
                        .required("element", "name")
                        .build())
                .build();
    }

    /// @param description What the references are.
    /// @return The schema of a list of references ([ReferenceRequest]).
    static ToolSchema referencesSchema(final String description) {
        return ArraySchema.builder()
                .description(description)
                .items(ObjectSchema.builder()
                        .description("Reference data an XSLT step reads with stroom:lookup(): a feed of Reference "
                                     + "streams, loaded by a loader pipeline (find_reference_data lists the "
                                     + "environment's loaders); or, with stream_type 'Context', each stream's own "
                                     + "context data.")
                        .addStringProperty("feed", ReferenceRequest.FEED)
                        .addStringProperty("loader_pipeline", ReferenceRequest.LOADER_PIPELINE)
                        .addStringProperty("element", ReferenceRequest.ELEMENT)
                        .addStringProperty("stream_type", ReferenceRequest.STREAM_TYPE)
                        .build())
                .build();
    }

    /// What a pipeline is made from a template with: create_pipeline's arguments, read.
    ///
    /// @param build                The build it belongs to.
    /// @param name                 The name proposed for it.
    /// @param template             The template's UUID or exact name.
    /// @param properties           What the child supplies.
    /// @param description          What it does, or empty.
    /// @param replaceParser        The parser type to use instead of the template's, or null.
    /// @param references           The reference data its translation looks up.
    /// @param reuseExistingDocs    Whether documents from outside the build may be used.
    /// @param acceptParserMismatch Whether a template whose parser can't read the build's sample may be used.
    /// @param versionOf            The pipeline this one is the next version of, or null.
    /// @param keepReferences       With versionOf: whether the new version loads its reference data; null when the
    ///                             user hasn't said.
    /// @param readers              Readers to put before the parser, in order (none: the template's chain).
    /// @param split                The SplitFilter's depth and count, or null.
    record FromTemplate(String build,
                        String name,
                        String template,
                        List<PropertyValue> properties,
                        String description,
                        String replaceParser,
                        List<ReferenceRequest> references,
                        boolean reuseExistingDocs,
                        boolean acceptParserMismatch,
                        String versionOf,
                        Boolean keepReferences,
                        List<PipelineStructure.ReaderRequest> readers,
                        PipelineStructure.SplitRequest split) {

        /// What a pipeline is made from a template with, its structure the template's (no readers, no split).
        ///
        /// @param build                The build it belongs to.
        /// @param name                 The name proposed for it.
        /// @param template             The template's UUID or exact name.
        /// @param properties           What the child supplies.
        /// @param description          What it does, or empty.
        /// @param replaceParser        The parser type to use instead of the template's, or null.
        /// @param references           The reference data its translation looks up.
        /// @param reuseExistingDocs    Whether documents from outside the build may be used.
        /// @param acceptParserMismatch Whether a template whose parser can't read the build's sample may be used.
        /// @param versionOf            The pipeline this one is the next version of, or null.
        /// @param keepReferences       With versionOf: whether the new version loads its reference data.
        FromTemplate(final String build,
                     final String name,
                     final String template,
                     final List<PropertyValue> properties,
                     final String description,
                     final String replaceParser,
                     final List<ReferenceRequest> references,
                     final boolean reuseExistingDocs,
                     final boolean acceptParserMismatch,
                     final String versionOf,
                     final Boolean keepReferences) {
            this(build, name, template, properties, description, replaceParser, references, reuseExistingDocs,
                    acceptParserMismatch, versionOf, keepReferences, List.of(), null);
        }
    }

    /// A pipeline of its own, made with no template.
    ///
    /// @param build       The build it is made in.
    /// @param name        The name proposed, which the user may correct.
    /// @param description What it does, or empty.
    /// @param types       Each element's type, by its id, in the order they are linked (Source first).
    /// @param properties  The properties to set.
    /// @param template    What the confirmation says of its template: why it has none.
    /// @param stage       Its stage (translation, discovery), which names its role in the build.
    /// @param note        What the result tells the agent to tell the user.
    record OwnPipeline(String build,
                       String name,
                       String description,
                       Map<String, String> types,
                       List<PropertyValue> properties,
                       String template,
                       String stage,
                       String note) {

    }

    // The template a pipeline is made from; for a next version, the pipeline it follows and the reference data it
    // keeps of that one's.
    private record Version(String template, PipelineDoc previous, List<PipelineReference> carried) {

    }
}
