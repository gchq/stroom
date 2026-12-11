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
import stroom.ai.impl.tools.ToolArgs;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.shared.AiToolCategory;
import stroom.docref.DocRef;
import stroom.mcp.impl.tools.PipelineWrites.Layout;
import stroom.mcp.impl.tools.PipelineWrites.ReferenceRequest;
import stroom.pipeline.shared.PipelineDoc;
import stroom.security.shared.DocumentPermission;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/// `update_pipeline` - changes a pipeline the tools created, in its build: sets element properties, attaches
/// reference data, and makes the named structural changes ([PipelineStructure]: readers before the parser, a reader
/// the build added removed, the SplitFilter set or added), which the user confirms first. It asks nothing itself for
/// the rest.
class UpdatePipelineTool extends AbstractBuiltInTool {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(UpdatePipelineTool.class);

    static final String NAME = "update_pipeline";
    static final String PIPELINE_UUID_ARG = "pipeline_uuid";
    static final String SET_PROPERTIES_ARG = "set_properties";
    static final String REFERENCES_ARG = "references";

    private final PipelineWrites writes;
    private final BuildPlan plan;
    private final Provider<BuildRecords> records;
    private final Consent consent;

    @Inject
    UpdatePipelineTool(final PipelineWrites writes,
                       final BuildPlan plan,
                       final Provider<BuildRecords> records,
                       final Consent consent) {
        this.writes = writes;
        this.plan = plan;
        this.records = records;
        this.consent = consent;
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.CONTENT;
    }

    @Override
    public boolean isReadOnly() {
        // It changes a pipeline of the build.
        return false;
    }

    @Override
    public boolean changesOnlyItsBuild() {
        // Through WriteGuard, only what is in the build's folder.
        return true;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .checksDocuments(DocumentPermission.VIEW, DocumentPermission.EDIT)
                .note("Only a pipeline the tools created, in its build folder, is changed, as the user, who needs "
                      + "Edit on it.")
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
                .description("Change a pipeline the agent created: set element properties, attach "
                             + "reference data (feed and loader pipeline, from find_reference_data) so its XSLT's "
                             + "lookups find the maps, put readers before its parser (or remove those the build "
                             + "added), and set or add its SplitFilter (split). The user confirms a structural "
                             + "change; any other insert or relink is the user's, on the pipeline's canvas.")
                .parameters(ObjectSchema.builder()
                        .addStringProperty(PIPELINE_UUID_ARG, "A pipeline the agent created.")
                        .addProperty(SET_PROPERTIES_ARG, CreatePipelineTool.propertiesSchema(
                                "Element properties to set, as objects: " + PropertyValue.EXAMPLE + ", or an "
                                + "element's together: {\"element\": \"jsonParser\", \"properties\": "
                                + "{\"addRootObject\": false}}."))
                        .addProperty(PipelineStructure.READERS_ARG, PipelineStructure.readersSchema())
                        .addProperty(PipelineStructure.REMOVE_READERS_ARG, stringArraySchema(
                                "Element ids of readers the build added (readers=) to remove; what fed each then "
                                + "feeds what it fed."))
                        .addProperty(PipelineStructure.SPLIT_ARG, PipelineStructure.splitSchema())
                        .addProperty(REFERENCES_ARG, CreatePipelineTool.referencesSchema(
                                "Reference data to attach (added to any the pipeline already has), for "
                                + "stroom:lookup()."))
                        .required(PIPELINE_UUID_ARG)
                        .build())
                .build();
    }

    @Override
    public ToolResult execute(final ToolCall call, final ToolCallContext context) {
        try {
            return JsonResults.of(update(call, context));
        } catch (final ToolRefusal e) {
            return JsonResults.refused(e);
        } catch (final PipelineUnreadableException e) {
            return JsonResults.refused("Stroom can't load the pipeline: " + e.getMessage());
        }
    }

    private Map<String, Object> update(final ToolCall call, final ToolCallContext context) {
        final String pipelineUuid = stringArg(call, PIPELINE_UUID_ARG);
        if (pipelineUuid == null) {
            throw new ToolRefusal("Give " + PIPELINE_UUID_ARG);
        }
        final List<PropertyValue> properties = PropertyValue.listOf(argsMap(call).get(SET_PROPERTIES_ARG),
                SET_PROPERTIES_ARG);
        final List<ReferenceRequest> references = ReferenceRequest.listOf(argsMap(call).get(REFERENCES_ARG),
                REFERENCES_ARG);
        final List<PipelineStructure.ReaderRequest> readers = PipelineStructure.ReaderRequest.listOf(
                argsMap(call).get(PipelineStructure.READERS_ARG), PipelineStructure.READERS_ARG);
        final List<String> remove = ToolArgs.strings(call, PipelineStructure.REMOVE_READERS_ARG);
        final PipelineStructure.SplitRequest split = PipelineStructure.SplitRequest.of(
                argsMap(call).get(PipelineStructure.SPLIT_ARG), PipelineStructure.SPLIT_ARG);
        final boolean structure = !readers.isEmpty() || !remove.isEmpty() || split != null;
        if (properties.isEmpty() && references.isEmpty() && !structure) {
            throw new ToolRefusal("Give set_properties, references, or both (or readers, remove_readers, split)");
        }
        if (!structure) {
            // Every update of a pipeline reading the build's sample text: one lacking the readers its separators
            // need (seen in a SAP onboarding test, 2026-12-11: checked only on a change of its readers) is put
            // right first, readers= in this call (changeStructure checks those).
            writes.refuseMissingReaders(plan.buildOf(new DocRef(PipelineDoc.TYPE, pipelineUuid, null)).orElse(null),
                    pipelineUuid, properties);
        }
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("uuid", pipelineUuid);
        final List<String> set = new ArrayList<>();
        result.put("set", set);
        result.put("reference_data", null);
        if (structure) {
            // Asked first, before anything is set: the structure is the one change the user confirms.
            final Map<String, Object> changed = writes.changeStructure(context, pipelineUuid, readers, remove, split,
                    (summary, details) -> consent.require(call, context, Consent.Request.confirmation(NAME,
                            summary, details)));
            result.put("name", changed.get("name"));
            result.put("type", PipelineDoc.TYPE);
            List.of("removed", "readers", "split", "warnings").forEach(key -> {
                if (changed.containsKey(key)) {
                    result.put(key, changed.get(key));
                }
            });
        }
        for (final PropertyValue property : properties) {
            final Map<String, Object> outcome = writes.setPipelineProperty(context, pipelineUuid, property);
            result.put("name", outcome.get("name"));
            result.put("type", PipelineDoc.TYPE);
            set.add(String.valueOf(outcome.get("set")));
        }
        separatorWarnings(pipelineUuid, result, properties);
        if (!references.isEmpty()) {
            final String build = plan.buildOf(new DocRef(PipelineDoc.TYPE, pipelineUuid, null)).orElse(null);
            final Map<String, Object> outcome = writes.setPipelineReferences(context, pipelineUuid,
                    ReferenceRequest.contextFeedsFilled(references, plan.inputFeeds(build)));
            result.put("name", outcome.get("name"));
            result.put("type", PipelineDoc.TYPE);
            result.put("reference_data", outcome.get("reference_data"));
        }
        // A pipeline made before its XSLT (or with one written by hand) never had the JSON parser set for an array.
        final Optional<PropertyValue> array = arrayParser(pipelineUuid, result, properties);
        if (array.isPresent()) {
            final Map<String, Object> outcome = writes.setPipelineProperty(context, pipelineUuid, array.get());
            set.add(String.valueOf(outcome.get("set")));
            result.put("note", "Also set " + array.get().element() + ".addRootObject false: the build's sample is "
                               + "a JSON array, so each item is a record (with the parser's root map, the whole "
                               + "array was one).");
        }
        // A pipeline made before the user chose to keep long values whole: its JSON parser raised to keep them.
        final Optional<PropertyValue> limit = parserLimit(pipelineUuid, result, properties);
        if (limit.isPresent()) {
            final Map<String, Object> outcome = writes.setPipelineProperty(context, pipelineUuid, limit.get());
            set.add(String.valueOf(outcome.get("set")));
            result.put("long_values", "Also set " + limit.get().dotted() + " " + limit.get().value() + ": the user "
                                      + "chose to keep string values longer than the JSON parser's default limit "
                                      + "whole.");
        }
        // The plan's next step, as every write tool's result has it (seen in testing: a chat stopped after setting
        // the JSON parser's stringTruncateLength, the build half done).
        return plan.nextFor(context, new DocRef(PipelineDoc.TYPE, pipelineUuid, (String) result.get("name")),
                result);
    }

    // What the properties set would do to a field separator of the build's sample (fixInvalidChars true, a
    // replacement of white space): said as warnings. A convenience on top: never fail the update over it.
    private void separatorWarnings(final String pipelineUuid,
                                   final Map<String, Object> result,
                                   final List<PropertyValue> properties) {
        if (properties.isEmpty()) {
            return;
        }
        try {
            final String build = plan.buildOf(new DocRef(PipelineDoc.TYPE, pipelineUuid,
                    (String) result.get("name"))).orElse(null);
            final List<String> warnings = PipelineStructure.separatorWarnings(writes.sampleReaders(build), Map.of(),
                    properties, writes.layout(pipelineUuid));
            if (!warnings.isEmpty()) {
                final List<String> all = new ArrayList<>();
                if (result.get("warnings") instanceof final List<?> already) {
                    already.forEach(warning -> all.add(String.valueOf(warning)));
                }
                warnings.stream().filter(warning -> !all.contains(warning)).forEach(all::add);
                result.put("warnings", all);
            }
        } catch (final RuntimeException e) {
            LOGGER.warn(() -> LogUtil.message(
                    "Couldn't check pipeline {}'s properties against the sample's separators: {}",
                    pipelineUuid,
                    e.getMessage()));
        }
    }

    // The JSON parser's stringTruncateLength, raised where the user chose to keep long values whole and this call
    // doesn't set it; a convenience on top of what was asked: never fail the update over it.
    private Optional<PropertyValue> parserLimit(final String pipelineUuid,
                                                final Map<String, Object> result,
                                                final List<PropertyValue> properties) {
        try {
            final String build = plan.buildOf(new DocRef(PipelineDoc.TYPE, pipelineUuid,
                    (String) result.get("name"))).orElse(null);
            if (build == null) {
                return Optional.empty();
            }
            final Layout merged = writes.layout(pipelineUuid);
            return LongValues.parserLimit(records.get(), build, merged.elements(), merged.properties())
                    .filter(limit -> properties.stream().noneMatch(property ->
                            property.element().equals(limit.element()) && property.name().equals(limit.name())));
        } catch (final RuntimeException e) {
            LOGGER.warn(() -> LogUtil.message(
                    "Couldn't check pipeline {}'s JSON parser limit: {}",
                    pipelineUuid,
                    e.getMessage()));
            return Optional.empty();
        }
    }

    // The JSON parser's addRootObject, false, when the build's sample is a JSON array or the XSLT's mapping reads
    // one; a convenience on top of what was asked: never fail the update over it.
    private Optional<PropertyValue> arrayParser(final String pipelineUuid,
                                                final Map<String, Object> result,
                                                final List<PropertyValue> properties) {
        try {
            final Layout merged = writes.layout(pipelineUuid);
            final List<PropertyValue> have = new ArrayList<>();
            merged.properties().forEach((key, value) -> {
                if ("addRootObject".equals(key.name())) {
                    have.add(PropertyValue.plain(key.element(), key.name(), value));
                }
            });
            have.addAll(properties);
            final String build = plan.buildOf(new DocRef(PipelineDoc.TYPE, pipelineUuid,
                    (String) result.get("name"))).orElse(null);
            return writes.jsonArrayParser(merged.elements(), have, writes.sampleIsArray(build));
        } catch (final RuntimeException e) {
            LOGGER.warn(() -> LogUtil.message(
                    "Couldn't check pipeline {}'s JSON parser: {}",
                    pipelineUuid,
                    e.getMessage()));
            return Optional.empty();
        }
    }
}
