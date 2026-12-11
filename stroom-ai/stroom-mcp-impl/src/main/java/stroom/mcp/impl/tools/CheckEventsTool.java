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
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolDefinition;
import stroom.ai.impl.tools.ToolPermissions;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSchema.ObjectSchema;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.validation.EventChecks;
import stroom.ai.impl.tools.validation.EventStreams;
import stroom.ai.impl.tools.validation.XsltChecks;
import stroom.ai.shared.AiToolCategory;
import stroom.docref.DocRef;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaRow;
import stroom.pipeline.shared.PipelineDoc;
import stroom.security.shared.AppPermission;
import stroom.security.shared.DocumentPermission;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;

/// `check_events` - checks event XML both ways: against the event-logging XSD this Stroom holds, and against the
/// quality rules beyond the schema. Given Events streams that processing wrote, it reads their events itself, and when
/// they pass records the pipelines that wrote them as validated in their build's record (the plan's `validated` step),
/// with the plan's next step. Built on [EventChecks] and [EventStreams].
///
/// Read as the user: the XML schemas are those the user may view, and streams are read only where the user may
/// view their feeds and has View Data.
class CheckEventsTool extends AbstractBuiltInTool {

    static final String NAME = "check_events";
    static final String EVENTS_XML_ARG = "events_xml";
    static final String SCHEMA_VERSION_ARG = "schema_version";
    static final String STREAM_IDS_ARG = "stream_ids";
    /// The result's key for what was checked of each feed of a build of several.
    static final String BY_FEED = "feeds_checked";
    /// The most records read from the streams in all.
    static final int MAX_RECORDS = EventLocations.MAX_RECORDS;

    private final EventChecks eventChecks;
    private final EventStreams eventStreams;
    private final StreamReader streamReader;
    private final DocumentAccess documentAccess;
    private final BuildRecords buildRecords;
    private final BuildPlan plan;
    private final EventVersions eventVersions;
    // What a check covered of each feed of a build of several; none in tests that make the tool themselves.
    private Provider<FeedCoverage> coverageProvider;
    // Tells Events made before their pipeline's code last changed; none in tests that make the tool themselves.
    private Provider<EventsFreshness> freshnessProvider;
    // Names the indexing filters still running on a failed pipeline's Events; none in tests that make the tool
    // themselves.
    private Provider<IndexingHolds> holdsProvider;
    // Reads the field values of the records the Events were translated from; none in tests that make the tool
    // themselves.
    private Provider<RecordFieldValues> recordValuesProvider;

    /// @param eventChecks    Validates events against the schemas this Stroom holds.
    /// @param eventStreams   Reads the events of streams.
    /// @param streamReader   Finds the pipeline that wrote each stream.
    /// @param documentAccess Finds the pipelines.
    /// @param buildRecords   Records the pipelines' Events as validated.
    /// @param plan           Gives the plan's next step.
    /// @param eventVersions  The XML schema document the user chose, where a version is held in more than one.
    @Inject
    CheckEventsTool(final EventChecks eventChecks,
                    final EventStreams eventStreams,
                    final StreamReader streamReader,
                    final DocumentAccess documentAccess,
                    final BuildRecords buildRecords,
                    final BuildPlan plan,
                    final EventVersions eventVersions) {
        this.eventChecks = eventChecks;
        this.eventStreams = eventStreams;
        this.streamReader = streamReader;
        this.documentAccess = documentAccess;
        this.buildRecords = buildRecords;
        this.plan = plan;
        this.eventVersions = eventVersions;
    }

    /// What a check covers of each feed of a build of several (set by injection; none in tests that make the tool
    /// themselves).
    ///
    /// @param coverage Counts each feed's streams checked.
    @Inject
    void setCoverage(final Provider<FeedCoverage> coverage) {
        this.coverageProvider = coverage;
    }

    /// How Events made before their pipeline's code last changed are told (set by injection; none in tests that make
    /// the tool themselves).
    ///
    /// @param freshness Tells old Events from current ones.
    @Inject
    void setFreshness(final Provider<EventsFreshness> freshness) {
        this.freshnessProvider = freshness;
    }

    /// Where the indexing filters still reading a pipeline's Events are found (set by injection; none in tests that
    /// make the tool themselves).
    ///
    /// @param holds Names the enabled indexing filters reading a pipeline's Events.
    @Inject
    void setHolds(final Provider<IndexingHolds> holds) {
        this.holdsProvider = holds;
    }

    /// Where the field values of the records Events were translated from are read (set by injection; none in tests
    /// that make the tool themselves, whose values are judged by shape alone).
    ///
    /// @param recordValues Reads the records' field values.
    @Inject
    void setRecordValues(final Provider<RecordFieldValues> recordValues) {
        this.recordValuesProvider = recordValues;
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
                             + "Check event XML both ways: against the event-logging XSD held in this Stroom "
                             + "instance (each error with its line, element path and message), and against the "
                             + "quality rules beyond the schema (TimeCreated a full UTC timestamp; System Name, "
                             + "Environment, Generator, Device and TypeId present; exactly one action under "
                             + "EventDetail; no empty elements), per rule with the events failing it and examples. "
                             + "Give events_xml, or stream_ids for Events streams in Stroom.")
                .parameters(ObjectSchema.builder()
                        .addStringProperty(EVENTS_XML_ARG, "An <Events> document, e.g. step output. For what "
                                                           + "processing wrote, give stream_ids instead.")
                        .addStringProperty(SCHEMA_VERSION_ARG, "Event-logging version to validate against, one "
                                                               + "this Stroom holds. Defaults to the version the "
                                                               + "document declares in xsi:schemaLocation or its "
                                                               + "Version, "
                                                               + "else the newest this Stroom holds.")
                        .addProperty(STREAM_IDS_ARG, streamIdsSchema("Events streams processing wrote "
                                                                       + "(wait_for_processing lists them): the "
                                                                       + "server reads and checks their events "
                                                                       + "itself, up to " + MAX_RECORDS
                                                                       + " records in all, so they need not be "
                                                                       + "read and sent back."))
                        .build())
                .build();
    }

    @Override
    public AiToolCategory category() {
        return AiToolCategory.CONTENT;
    }

    @Override
    public boolean isReadOnly() {
        // Read-only, although Events that pass are recorded as validated in their build's record. The record is the
        // tools' own bookkeeping, kept only for pipelines in a build (WriteGuard's own), never for anything a person
        // wrote or anything that runs: it changes no data, document content or processing, and promotion, which reads
        // it, asks for its own approval. Taken as a write, every check would need approving over /mcp, and couldn't be
        // made while the user is away.
        return true;
    }

    @Override
    public boolean usesRunSlot() {
        // It reads Events streams (up to MAX_RECORDS events) and validates them against the schema.
        return true;
    }

    @Override
    public ToolPermissions permissions() {
        return ToolPermissions.builder()
                .unlockedBy(AppPermission.VIEW_DATA_PERMISSION)
                .checksDocuments(DocumentPermission.VIEW)
                .note("stream_ids are read as the user, who needs View Data and View on their feeds. Events that "
                      + "pass are recorded as validated in the build record of the pipeline that wrote them, when "
                      + "it is in a build.")
                .build();
    }

    @Override
    public ToolResult execute(final ToolCall call, final ToolCallContext context) {
        final String eventsXml = rawArg(call, EVENTS_XML_ARG);
        final String schemaVersion = stringArg(call, SCHEMA_VERSION_ARG);
        try {
            final List<Long> streamIds = StartOnboardingTool.streamIds(call, STREAM_IDS_ARG);
            if (NullSafe.isEmptyString(eventsXml) == streamIds.isEmpty()) {
                return JsonResults.refused("Give events_xml (an <Events> document) or stream_ids (Events streams), "
                                           + "not both");
            }
            return JsonResults.of(streamIds.isEmpty()
                    ? check(eventsXml, schemaVersion, eventVersions.chosenDocs(context, null))
                    : checkStreams(context, streamIds, schemaVersion));
        } catch (final ToolRefusal e) {
            return JsonResults.refused(e);
        } catch (final StreamReader.StreamReadException e) {
            return JsonResults.refused(e.getMessage());
        }
    }

    /// @param eventsXml     An `<Events>` document, as sent.
    /// @param schemaVersion The event-logging version to validate against, or null.
    /// @return `ok`, `schema` (as [EventChecks#validateEvents] gives it) and `quality` (as
    /// [EventChecks#checkEventQuality] gives it, or a note that the rules don't apply to XML that isn't Events),
    /// and `note` if it came HTML-escaped.
    /// @throws ToolRefusal if it is not well-formed, or Stroom holds no such schema.
    Map<String, Object> check(final String eventsXml, final String schemaVersion) {
        return check(eventsXml, schemaVersion, Map.of());
    }

    /// As [#check(String, String)], validating against the XML schema document the user chose where this Stroom
    /// holds the version in more than one.
    ///
    /// @param eventsXml     An `<Events>` document, as sent.
    /// @param schemaVersion The event-logging version to validate against, or null.
    /// @param chosenDocs    The UUID of the document chosen, by system id ([EventVersions#chosenDocs]).
    /// @return As [#check(String, String)] gives it.
    /// @throws ToolRefusal if it is not well-formed, or Stroom holds no such schema.
    Map<String, Object> check(final String eventsXml,
                              final String schemaVersion,
                              final Map<String, String> chosenDocs) {
        return check(eventsXml, schemaVersion, chosenDocs, Set::of);
    }

    // As check, a value that looks to run on into the next field judged by the field values of the records the
    // events were translated from, read only if one does.
    private Map<String, Object> check(final String eventsXml,
                                      final String schemaVersion,
                                      final Map<String, String> chosenDocs,
                                      final Supplier<Set<String>> wholeValues) {
        final XsltChecks.Unescaped unescaped = XsltChecks.unescaped(eventsXml);
        if (!unescaped.warnings().isEmpty()) {
            final Map<String, Object> result = new LinkedHashMap<>(check(unescaped.text(), schemaVersion,
                    chosenDocs, wholeValues));
            result.put("note", XsltChecks.ESCAPED);
            return result;
        }
        final Map<String, Object> schema = eventChecks.validateEvents(eventsXml, schemaVersion, chosenDocs);
        final boolean valid = Boolean.TRUE.equals(schema.get("valid"));
        final Object which = schema.get("schema");
        final Map<String, Object> result = new LinkedHashMap<>();
        if (which == null || String.valueOf(which).contains("records")) {
            // Not Events (records:2 records, or a source's own XML): the event quality rules don't apply.
            final Map<String, Object> quality = new LinkedHashMap<>();
            quality.put("ok", valid);
            quality.put("note", "not event-logging Events: the event quality rules don't apply");
            result.put("ok", valid);
            result.put("schema", schema);
            result.put("quality", quality);
            return result;
        }
        Map<String, Object> quality = EventChecks.checkEventQuality(eventsXml);
        if (quality.get("rules") instanceof final Map<?, ?> rules && rules.containsKey(EventChecks.OVER_CAPTURED)) {
            // Judged again by the records' own fields, read only now.
            final Set<String> whole = wholeValues.get();
            if (!whole.isEmpty()) {
                quality = EventChecks.checkEventQuality(eventsXml, whole);
            }
        }
        result.put("ok", valid && Boolean.TRUE.equals(quality.get("ok")));
        result.put("schema", schema);
        result.put("quality", quality);
        return result;
    }

    // The events of the streams, read and checked; recorded as validated when they pass, with the plan's next step.
    private Map<String, Object> checkStreams(final ToolCallContext context,
                                             final List<Long> streamIds,
                                             final String schemaVersion) {
        refuseOld(streamIds);
        final Map<String, Object> result = checkRead(streamIds, schemaVersion, MAX_RECORDS,
                eventVersions.chosenDocs(context, null));
        if (coverageProvider != null) {
            // A build of several feeds: what was checked of each, so a feed missing from it is seen (decided by the
            // user, 2026-11-25).
            final Map<Long, Long> records = new LinkedHashMap<>();
            if (result.get("read") instanceof final Map<?, ?> read) {
                read.forEach((stream, counts) -> {
                    if (stream instanceof final Long id && counts instanceof final Map<?, ?> map
                        && map.get("checked") instanceof final Number checked) {
                        records.put(id, checked.longValue());
                    }
                });
            }
            coverageProvider.get().ofStreams(streamIds, records).ifPresent(found -> result.put(BY_FEED, found));
        }
        if (!Boolean.TRUE.equals(result.get("ok"))) {
            // New indexing of these Events is refused until a check of this code passes (decided by the user,
            // 2026-12-01); an indexing filter already running on them is named, never stopped (2026-12-02).
            final List<String> held = new ArrayList<>();
            final List<String> running = new ArrayList<>();
            for (final DocRef pipeline : writers(streamIds)) {
                if (buildRecords.recordCheckFailed(pipeline, streamIds)) {
                    held.add(pipeline.getName());
                    if (holdsProvider != null) {
                        running.addAll(holdsProvider.get().runningIndexing(pipeline));
                    }
                }
            }
            if (!held.isEmpty()) {
                result.put("indexing_held", "New indexing of the Events of " + String.join(", ", held.stream()
                        .map(name -> "'" + name + "'").toList()) + " (create_processor_filter, reprocess_streams "
                                            + "of an indexing pipeline) is refused until check_events passes for "
                                            + "them: fix the translation, step it clean, reprocess_streams, then "
                                            + "check_events over the new Events.");
            }
            if (!running.isEmpty()) {
                result.put("indexing_running", "Enabled " + String.join(", ", running) + " "
                                               + (running.size() == 1
                        ? "reads"
                        : "read") + " these Events by their pipeline, not by stream id, and "
                                               + (running.size() == 1
                        ? "keeps"
                        : "keep") + " indexing them as they are written, these failing ones too: the hold "
                                               + "above stops new filters and reprocessing only.");
            }
        }
        if (Boolean.TRUE.equals(result.get("ok"))) {
            final List<DocRef> recorded = recordValidated(streamIds);
            result.put("recorded_for", recorded.stream().map(DocRef::getName).toList());
            if (!recorded.isEmpty()) {
                // The plan moves on from here too (seen in testing: the agent's checklist stayed on processing).
                return plan.nextFor(context, recorded.getFirst(), result);
            }
        }
        return result;
    }

    /// The events of Events streams, read and checked as [#check(String, String)] checks a document, and recorded
    /// nowhere.
    ///
    /// @param streamIds     Events streams.
    /// @param schemaVersion The event-logging version to validate against, or null.
    /// @param cap           The most records read in all.
    /// @return As [#check(String, String)] gives it, with `read`: each stream's records read and held.
    /// @throws ToolRefusal                      if a stream can't be read or is not Events.
    /// @throws StreamReader.StreamReadException if the user may not read a stream.
    Map<String, Object> checkRead(final List<Long> streamIds, final String schemaVersion, final int cap) {
        return checkRead(streamIds, schemaVersion, cap, Map.of());
    }

    /// As [#checkRead(List, String, int)], against the XML schema documents chosen where this Stroom holds a
    /// version in more than one.
    ///
    /// @param streamIds     Events streams.
    /// @param schemaVersion The event-logging version to validate against, or null.
    /// @param cap           The most records read in all.
    /// @param chosenDocs    The UUID of the document to validate with, by system id.
    /// @return As [#checkRead(List, String, int)] gives it.
    /// @throws ToolRefusal                      if a stream can't be read or is not Events.
    /// @throws StreamReader.StreamReadException if the user may not read a stream.
    Map<String, Object> checkRead(final List<Long> streamIds,
                                          final String schemaVersion,
                                          final int cap,
                                          final Map<String, String> chosenDocs) {
        final EventStreams.Read read = eventStreams.read(streamIds, cap);
        final Map<String, Object> result = new LinkedHashMap<>(check(read.eventsXml(), schemaVersion, chosenDocs,
                () -> recordValues(streamIds)));
        result.put("read", read.read());
        return result;
    }

    /// @param schemaGroup A pipeline's schema filter schema group, or null.
    /// @return The XML schema documents Stroom validates that pipeline's Events with, by system id, where this
    /// Stroom holds a version in more than one ([EventVersions#docsInGroup]).
    Map<String, String> docsForSchemaGroup(final String schemaGroup) {
        return eventVersions.docsInGroup(schemaGroup);
    }

    /// The pipelines that wrote these Events streams, recorded as validated (the plan's `validated` step). Only
    /// pipelines in a build are recorded.
    ///
    /// @param streamIds Events streams.
    /// @return The pipelines recorded, by UUID.
    List<DocRef> recordValidated(final List<Long> streamIds) {
        final List<DocRef> recorded = new ArrayList<>();
        for (final DocRef pipeline : writers(streamIds)) {
            if (buildRecords.recordPassed(pipeline, BuildRecords.VALIDATED, null, null).filter("recorded"::equals)
                    .isPresent()) {
                recorded.add(pipeline);
            }
        }
        return recorded;
    }

    // Events of the build's pipelines made before their code last changed are refused (decided by the user,
    // 2026-12-01): a pass would be recorded for code that never wrote them (seen in eval 142: a TextConverter
    // changed, the old Events checked and the plan went on as validated).
    private void refuseOld(final List<Long> streamIds) {
        if (freshnessProvider == null) {
            return;
        }
        final Optional<String> old = freshnessProvider.get().oldSaid(streamIds,
                "check_events over the new Events streams it lists");
        if (old.isPresent()) {
            throw new ToolRefusal("Nothing checked: " + old.get());
        }
    }

    // The field values of the records the streams' events were translated from; none without the reader.
    private Set<String> recordValues(final List<Long> streamIds) {
        return recordValuesProvider == null
                ? Set.of()
                : recordValuesProvider.get().of(streamIds);
    }

    // The pipelines that wrote these streams, by UUID.
    private List<DocRef> writers(final List<Long> streamIds) {
        final Set<String> pipelineUuids = new TreeSet<>();
        for (final Long streamId : streamIds) {
            streamReader.metaRow(streamId)
                    .map(MetaRow::getMeta)
                    .map(Meta::getPipelineUuid)
                    .filter(Objects::nonNull)
                    .ifPresent(pipelineUuids::add);
        }
        final List<DocRef> found = new ArrayList<>();
        for (final String uuid : pipelineUuids) {
            documentAccess.findDocRef(uuid)
                    .filter(docRef -> PipelineDoc.TYPE.equals(docRef.getType()))
                    .ifPresent(found::add);
        }
        return found;
    }
}
