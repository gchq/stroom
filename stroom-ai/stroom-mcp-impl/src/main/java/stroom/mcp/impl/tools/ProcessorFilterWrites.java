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

import stroom.ai.impl.AiBuildsConfig;
import stroom.ai.impl.AiConfig;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.processing.ProcessorFilterAccess;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.docref.DocRef;
import stroom.feed.shared.FeedDoc;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaFields;
import stroom.meta.shared.MetaRow;
import stroom.meta.shared.Status;
import stroom.pipeline.shared.PipelineDoc;
import stroom.processor.api.ProcessorFilterService;
import stroom.processor.api.ProcessorService;
import stroom.processor.shared.CreateProcessFilterRequest;
import stroom.processor.shared.Processor;
import stroom.processor.shared.ProcessorFilter;
import stroom.processor.shared.ProcessorType;
import stroom.processor.shared.QueryData;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.util.shared.NullSafe;
import stroom.util.shared.ResultPage;

import jakarta.inject.Inject;
import jakarta.inject.Provider;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// How the processing write tools make and read processor filters, as the user: a filter on a pipeline in a build, what
/// a filter selects, the streams a pipeline already processed, and the bounds of a feed-wide filter, for
/// `create_processor_filter`, `reprocess_streams` and promotion (`promote_build`) to share.
///
/// Filters are made through Stroom's [ProcessorFilterService], as the Processors tab and the data browser's
/// Process action make them: the user needs the Manage Processors permission and View on the pipeline.
class ProcessorFilterWrites {

    /// The most streams reprocessed in one call.
    static final int MAX_REPROCESS_STREAMS = 10;
    /// The task limit of a feed-wide filter.
    static final int MAX_FEED_FILTER_TASKS = 2;
    /// The priority a filter is given unless the call says otherwise.
    static final int DEFAULT_PRIORITY = 10;
    /// The most streams of a feed looked at for a feed-wide filter's bounds.
    static final int FEED_STREAMS = 100;

    private static final String RAW_EVENTS = "Raw Events";
    private static final Pattern FEED_TERM = Pattern.compile("^Feed (EQUALS|IS_DOC_REF) (.*)$", Pattern.DOTALL);
    private static final Pattern DIGITS = Pattern.compile("[0-9]+");

    private final ProcessorFilterAccess processorFilterAccess;
    private final Provider<ProcessorFilterService> processorFilterServiceProvider;
    private final Provider<ProcessorService> processorServiceProvider;
    private final StreamProcessing streamProcessing;
    private final StreamReader streamReader;
    private final FeedNames feedNames;
    private final DocumentAccess documentAccess;
    private final PipelineDocs pipelineDocs;
    private final PipelineOutputs pipelineOutputs;
    private final WriteGuard guard;
    private final Provider<AiConfig> aiConfigProvider;

    /// @param processorFilterAccess          Lists a pipeline's filters as the user.
    /// @param processorFilterServiceProvider Makes filters as the user.
    /// @param processorServiceProvider       Enables a pipeline's processor as the user.
    /// @param streamProcessing               Reads what a pipeline produced from a stream.
    /// @param streamReader                   Finds streams as the user.
    /// @param feedNames                      Finds feeds by name.
    /// @param documentAccess                 Reads feeds as the user.
    /// @param pipelineDocs                   Reads pipelines as the user.
    /// @param pipelineOutputs                Says whether a pipeline indexes.
    /// @param guard                          Checks a pipeline is in a build.
    /// @param aiConfigProvider               Gives the task limit of a build's own processing.
    @Inject
    ProcessorFilterWrites(final ProcessorFilterAccess processorFilterAccess,
                          final Provider<ProcessorFilterService> processorFilterServiceProvider,
                          final Provider<ProcessorService> processorServiceProvider,
                          final StreamProcessing streamProcessing,
                          final StreamReader streamReader,
                          final FeedNames feedNames,
                          final DocumentAccess documentAccess,
                          final PipelineDocs pipelineDocs,
                          final PipelineOutputs pipelineOutputs,
                          final WriteGuard guard,
                          final Provider<AiConfig> aiConfigProvider) {
        this.aiConfigProvider = aiConfigProvider;
        this.processorFilterAccess = processorFilterAccess;
        this.processorFilterServiceProvider = processorFilterServiceProvider;
        this.processorServiceProvider = processorServiceProvider;
        this.streamProcessing = streamProcessing;
        this.streamReader = streamReader;
        this.feedNames = feedNames;
        this.documentAccess = documentAccess;
        this.pipelineDocs = pipelineDocs;
        this.pipelineOutputs = pipelineOutputs;
        this.guard = guard;
    }

    /// @return The task limit of a filter over a build's own streams (its sample, or streams reprocessed): one task a
    /// stream, up to `stroom.ai.builds.maxProcessingTasks`, so the streams are processed side by side. With a limit of
    /// 1, two sample streams of 160 and 211 MB would be processed one after the other.
    int buildMaxTasks() {
        return NullSafe.getOrElse(aiConfigProvider.get(), AiConfig::getBuilds, AiBuildsConfig::getMaxProcessingTasks,
                AiBuildsConfig.DEFAULT_MAX_PROCESSING_TASKS);
    }

    /// A pipeline the tools created, in its build: processing it may set its batch size, and keeps its agreed template.
    ///
    /// @param session The session the call is made in, for the audit log.
    /// @param uuid    The pipeline's UUID.
    /// @return The pipeline.
    /// @throws ToolRefusal if it can't be read, or it isn't the tools' own in a build folder.
    PipelineDoc managedPipeline(final ToolSession session, final String uuid) {
        final PipelineDoc doc = pipelineDocs.read(uuid);
        guard.checkInBuild(session, ref(doc));
        return doc;
    }

    /// A pipeline, read as the user, whether or not it is in a build.
    ///
    /// @param uuid The pipeline's UUID.
    /// @return The pipeline.
    /// @throws ToolRefusal if it can't be read.
    PipelineDoc pipeline(final String uuid) {
        return pipelineDocs.read(uuid);
    }

    /// Disables a processor filter, as the Processors tab does.
    ///
    /// @param filterId The filter's id.
    /// @throws ToolRefusal if Stroom refuses, saying why.
    void disable(final int filterId) {
        try {
            processorFilterServiceProvider.get().setEnabled(filterId, false);
        } catch (final RuntimeException e) {
            throw new ToolRefusal("Stroom refused to disable processor filter " + filterId + ": "
                                  + PipelineShapes.reason(e));
        }
    }

    /// Deletes a processor filter logically, as the Processors tab's delete does: it takes no more tasks, and the
    /// streams it made keep its id.
    ///
    /// @param filterId The filter's id.
    /// @return True if Stroom deleted it.
    /// @throws ToolRefusal if Stroom refuses, saying why.
    boolean delete(final int filterId) {
        try {
            return processorFilterServiceProvider.get().delete(filterId);
        } catch (final RuntimeException e) {
            throw new ToolRefusal("Stroom refused to delete processor filter " + filterId + ": "
                                  + PipelineShapes.reason(e));
        }
    }

    /// @param doc A pipeline.
    /// @return Its reference.
    static DocRef ref(final PipelineDoc doc) {
        return new DocRef(PipelineDoc.TYPE, doc.getUuid(), doc.getName());
    }

    /// @param pipeline A pipeline.
    /// @return Its processor filters, as the Processors tab lists them.
    /// @throws ToolRefusal if Stroom won't list them, saying why.
    List<ProcessorFilter> filters(final DocRef pipeline) {
        final ProcessorFilterAccess.Filters found = processorFilterAccess.filtersOf(pipeline);
        if (found.refused() != null) {
            throw new ToolRefusal("Stroom refused to list this pipeline's processor filters: " + found.refused()
                                  + ".");
        }
        return found.filters();
    }

    /// Makes a processor filter on the pipeline, selecting from the stream store.
    ///
    /// Stroom gives a pipeline's new processor its first filter's enabled flag, and a disabled processor runs none
    /// of its filters: the user enabling the filter alone saw nothing processed. A processor whose filters are all
    /// disabled runs nothing, so the one this filter made is enabled and enabling stays the filter's, the user's
    /// choice. One already there keeps its state, unless the user approved this run.
    ///
    /// @param pipeline    The pipeline.
    /// @param expression  What the filter selects.
    /// @param priority    Its priority.
    /// @param maxTasks    Its task limit (0 for none).
    /// @param minCreateMs Only streams created after this time, or null for any.
    /// @param enabled     True for a filter that runs at once, false for one the user enables.
    /// @return The filter made.
    /// @throws ToolRefusal if Stroom refuses to make it, saying why.
    ProcessorFilter createFilter(final DocRef pipeline,
                                 final ExpressionOperator expression,
                                 final int priority,
                                 final int maxTasks,
                                 final Long minCreateMs,
                                 final boolean enabled) {
        return createFilter(pipeline, expression, priority, maxTasks, minCreateMs, null, enabled);
    }

    /// As [#createFilter(DocRef, ExpressionOperator, int, int, Long, boolean)], with an upper bound on the streams'
    /// create time as well: a build's feed-wide filter processes a fixed window of the feed's streams and stops.
    ///
    /// @param pipeline    The pipeline.
    /// @param expression  What the filter selects.
    /// @param priority    Its priority.
    /// @param maxTasks    Its task limit (0 for none).
    /// @param minCreateMs Only streams created at or after this time, or null for any.
    /// @param maxCreateMs Only streams created at or before this time, or null for any.
    /// @param enabled     True for a filter that runs at once, false for one the user enables.
    /// @return The filter made.
    /// @throws ToolRefusal if Stroom refuses to make it, saying why.
    ProcessorFilter createFilter(final DocRef pipeline,
                                 final ExpressionOperator expression,
                                 final int priority,
                                 final int maxTasks,
                                 final Long minCreateMs,
                                 final Long maxCreateMs,
                                 final boolean enabled) {
        final boolean hadProcessor = !filters(pipeline).isEmpty();
        final CreateProcessFilterRequest request = CreateProcessFilterRequest.builder()
                .processorType(ProcessorType.PIPELINE)
                .pipeline(pipeline)
                .queryData(QueryData.builder()
                        .dataSource(MetaFields.STREAM_STORE_DOC_REF)
                        .expression(expression)
                        .build())
                .enabled(enabled)
                .priority(priority)
                .autoPriority(false)
                .reprocess(false)
                .export(false)
                .maxProcessingTasks(maxTasks)
                .minMetaCreateTimeMs(minCreateMs)
                .maxMetaCreateTimeMs(maxCreateMs)
                .build();
        final ProcessorFilter created;
        try {
            created = processorFilterServiceProvider.get().create(request);
        } catch (final RuntimeException e) {
            throw new ToolRefusal("Stroom refused to create the processor filter: " + PipelineShapes.reason(e));
        }
        final Processor processor = created.getProcessor();
        if (processor != null && processor.getId() != null && !processor.isEnabled()
            && (enabled || !hadProcessor)) {
            processorServiceProvider.get().setEnabled(processor.getId(), true);
        }
        return created;
    }

    /// The streams the pipeline has processed, or will: a second filter selecting them processes them twice. Besides
    /// those it has output for and those a filter of it selects by id, those an enabled filter of it selects by what
    /// they are (a feed's, a source pipeline's Events, from a time on) whether or not it has taken them yet
    /// (otherwise a stream arriving on a feed a build's feed filter runs on is processed again as a sample; an
    /// indexing pipeline writes no output, so what its feed filter indexed would be indexed twice).
    ///
    /// @param pipeline  A pipeline.
    /// @param streamIds Streams.
    /// @return Those the pipeline has output for, or that one of its filters already selects, in the order given.
    List<Long> alreadyProcessed(final DocRef pipeline, final List<Long> streamIds) {
        final List<ProcessorFilter> filters = filters(pipeline);
        final Set<Long> selected = new TreeSet<>();
        for (final ProcessorFilter filter : filters) {
            selected.addAll(selectedIds(expressionOf(filter)));
        }
        final Set<Long> running = enabledSelecting(filters, streamIds).keySet();
        return streamIds.stream()
                .filter(id -> selected.contains(id)
                              || running.contains(id)
                              || !streamProcessing.outputs(id, pipeline.getUuid(), null).isEmpty())
                .toList();
    }

    /// The streams an enabled filter of the pipeline selects by what they are rather than by id, with that filter:
    /// it processes them (or has), whatever else is asked.
    ///
    /// @param pipeline  A pipeline.
    /// @param streamIds Streams.
    /// @return Each such stream's id, with the id of the first enabled filter selecting it, in the order given.
    Map<Long, Integer> enabledSelecting(final DocRef pipeline, final List<Long> streamIds) {
        return enabledSelecting(filters(pipeline), streamIds);
    }

    // As enabledSelecting(DocRef, List), for the pipeline's filters already listed.
    private Map<Long, Integer> enabledSelecting(final List<ProcessorFilter> filters, final List<Long> streamIds) {
        final List<ProcessorFilter> byWhat = filters.stream()
                .filter(ProcessorFilter::isEnabled)
                .filter(filter -> selectedIds(expressionOf(filter)).isEmpty())
                .toList();
        final Map<Long, Integer> out = new LinkedHashMap<>();
        if (byWhat.isEmpty() || streamIds.isEmpty()) {
            return out;
        }
        for (final Meta meta : streamProcessing.metas(streamIds)) {
            byWhat.stream()
                    .filter(filter -> StreamProcessing.willProcess(filter, meta))
                    .findFirst()
                    .ifPresent(filter -> out.put(meta.getId(), filter.getId()));
        }
        return out;
    }

    /// The filter's condition on its feed, by reference (Feed IS_DOC_REF), not by name: Stroom then keeps it as a
    /// dependency of the feed, and a renamed feed is still the one selected.
    ///
    /// @param feed A feed's name.
    /// @return The condition.
    /// @throws ToolRefusal if there is no feed of exactly that name.
    ExpressionTerm feedTerm(final String feed) {
        final DocRef ref = feedNames.exact(feed)
                .filter(found -> NullSafe.isNonBlankString(found.getUuid()))
                .orElseThrow(() -> FeedNames.noFeedNamed(feed));
        return ExpressionTerm.builder()
                .field(MetaFields.FIELD_FEED)
                .condition(Condition.IS_DOC_REF)
                .docRef(new DocRef(FeedDoc.TYPE, ref.getUuid(), NullSafe.nonBlankStringElse(ref.getName(), feed)))
                .build();
    }

    /// @param feed A feed's name.
    /// @return True if a feed of exactly that name exists, so [#feedTerm] can name it.
    boolean feedExists(final String feed) {
        try {
            return feedNames.exact(feed)
                    .filter(found -> NullSafe.isNonBlankString(found.getUuid()))
                    .isPresent();
        } catch (final RuntimeException e) {
            return false;
        }
    }

    /// @param feed A feed's name.
    /// @return The stream type it receives (Raw Events, Raw Reference, ...), from the feed itself; Raw Events when
    /// it can't be read.
    String feedStreamType(final String feed) {
        try {
            return feedNames.exact(feed)
                    .flatMap(ref -> documentAccess.read(ref, FeedDoc.class))
                    .map(FeedDoc::getStreamType)
                    .filter(NullSafe::isNonBlankString)
                    .orElse(RAW_EVENTS);
        } catch (final RuntimeException e) {
            return RAW_EVENTS;
        }
    }

    /// A feed-wide filter's window, checked against the feed's streams. In a build a feed scope is a bounded window
    /// only: it processes the streams created in it, a fixed set, and stops; streams arriving later are processed once
    /// promoted, by the filters promotion makes (the only open-ended ones).
    ///
    /// An agent may guess created_after at a midnight after its sample arrived, so the filter selects nothing and the
    /// agent waits out ten minutes. A window holding none of the feed's streams is refused, naming
    /// a translation's streams that nothing has processed or will, created before it. Streams from before the feed
    /// was made (one deleted and made again) are its own: Stroom files streams by feed name and shows them in its
    /// Data tab.
    ///
    /// @param pipeline   The pipeline the filter is for.
    /// @param feed       The feed.
    /// @param streamType The stream type it selects.
    /// @param minMs      The window's start, in milliseconds (inclusive, as Stroom applies it).
    /// @param maxMs      The window's end, in milliseconds (inclusive, as Stroom applies it).
    /// @param zone       The zone its times are said in, with their offsets (the user's).
    /// @return The window, and how the scope says it.
    /// @throws ToolRefusal if the window ends before it starts, or holds none of the feed's streams.
    FeedBounds feedBounds(final DocRef pipeline,
                          final String feed,
                          final String streamType,
                          final long minMs,
                          final long maxMs,
                          final boolean untilNow,
                          final ToolTimeZone zone) {
        if (maxMs < minMs) {
            throw new ToolRefusal("created_before (" + zone.dateTime(maxMs) + ") is before created_after ("
                                  + zone.dateTime(minMs) + "): a feed scope is the window of streams created from "
                                  + "created_after to created_before (now, when left out).");
        }
        // Said without the time now, as a form's text is how its answer is found when the call is made again (with the
        // time in it, it would change on each call, so the answer would never be found and the form would ask again,
        // hundreds of times); nor the epoch, for a window from the feed's first stream.
        final String said = (minMs <= 0
                ? ""
                : "from " + zone.dateTime(minMs) + " ") + (untilNow
                ? "until now"
                : (minMs <= 0
                        ? "until "
                        : "to ") + zone.dateTime(maxMs));
        final ExpressionOperator inWindow = ExpressionOperator.builder().op(Op.AND)
                .addTextTerm(MetaFields.FEED, Condition.EQUALS, feed)
                .addTextTerm(MetaFields.TYPE, Condition.EQUALS, streamType)
                .addDateTerm(MetaFields.CREATE_TIME, Condition.GREATER_THAN_OR_EQUAL_TO, StreamProcessing.iso(minMs))
                .addDateTerm(MetaFields.CREATE_TIME, Condition.LESS_THAN_OR_EQUAL_TO, StreamProcessing.iso(maxMs))
                .build();
        final boolean anyInWindow = live(streamReader.find(inWindow, 1, true)).stream()
                .anyMatch(meta -> meta.getCreateMs() >= minMs && meta.getCreateMs() <= maxMs);
        if (anyInWindow) {
            return new FeedBounds(minMs, maxMs, said);
        }
        final ExpressionOperator ofFeed = ExpressionOperator.builder().op(Op.AND)
                .addTextTerm(MetaFields.FEED, Condition.EQUALS, feed)
                .addTextTerm(MetaFields.TYPE, Condition.EQUALS, streamType)
                .build();
        final List<Meta> own = live(streamReader.find(ofFeed, FEED_STREAMS, true));
        final List<ProcessorFilter> filters = filters(pipeline);
        final Set<Long> handled = Set.copyOf(alreadyProcessed(pipeline, own.stream().map(Meta::getId).toList()));
        final List<Meta> waiting = own.stream()
                .filter(meta -> meta.getCreateMs() < minMs)
                .filter(meta -> !handled.contains(meta.getId())
                                && filters.stream().noneMatch(filter -> StreamProcessing.willProcess(filter, meta)))
                .sorted(Comparator.comparingLong(Meta::getCreateMs))
                .toList();
        final String none = "A filter on feed " + feed + " for " + streamType + " streams created " + said
                            + " selects none of the feed's streams: none was created then. A build's feed filter "
                            + "processes the streams created in its window and stops; streams arriving later are "
                            + "processed once the build is promoted.";
        if (!waiting.isEmpty()) {
            final String listed = String.join(", ", waiting.stream()
                    .map(meta -> meta.getId() + " (" + zone.dateTime(meta.getCreateMs()) + ")")
                    .toList());
            throw new ToolRefusal(none + " The feed's streams still to process were all created before it: " + listed
                                  + ". To process the sample, give stream_ids; for the feed's history, "
                                  + "created_after at or before the earliest of them.");
        }
        throw new ToolRefusal(none + " To process the sample, give stream_ids.");
    }

    // The streams of a page, but those deleted or with no create time.
    private static List<Meta> live(final ResultPage<MetaRow> page) {
        return NullSafe.list(NullSafe.get(page, ResultPage::getValues)).stream()
                .map(MetaRow::getMeta)
                .filter(Objects::nonNull)
                .filter(meta -> meta.getStatus() != Status.DELETED)
                .filter(meta -> meta.getCreateMs() != 0)
                .toList();
    }

    /// An agent may otherwise make the same feed-wide filter twice. A feed by name (filters made before) or by
    /// reference is the same feed. Two filters of the same selection whose windows overlap would both process the
    /// streams created in the overlap.
    ///
    /// @param filters    The pipeline's filters.
    /// @param expression What the new filter selects.
    /// @param minMs      Its lower bound, or null.
    /// @param maxMs      Its upper bound, or null.
    /// @param zone       The zone its time is said in, with its offset (the user's).
    /// @throws ToolRefusal if a filter of the pipeline already selects the same, in a window overlapping this one.
    static void refuseDuplicate(final List<ProcessorFilter> filters,
                                final ExpressionOperator expression,
                                final Long minMs,
                                final Long maxMs,
                                final ToolTimeZone zone) {
        final List<String> wanted = duplicateKey(expression);
        final long start = Objects.requireNonNullElse(minMs, 0L);
        final long end = Objects.requireNonNullElse(maxMs, Long.MAX_VALUE);
        for (final ProcessorFilter filter : filters) {
            final Long earliest = filter.getMinMetaCreateTimeMs();
            final Long latest = filter.getMaxMetaCreateTimeMs();
            final long otherStart = earliest == null
                    ? 0L
                    : earliest;
            final long otherEnd = latest == null || latest == 0
                    ? Long.MAX_VALUE
                    : latest;
            if (duplicateKey(expressionOf(filter)).equals(wanted) && otherStart <= end && start <= otherEnd) {
                final List<String> window = new ArrayList<>();
                if (otherStart != 0) {
                    window.add("from " + zone.dateTime(otherStart));
                }
                if (otherEnd != Long.MAX_VALUE) {
                    window.add("to " + zone.dateTime(otherEnd));
                }
                throw new ToolRefusal("Processor filter " + filter.getId() + " on this pipeline already selects "
                                      + "these streams" + (window.isEmpty()
                        ? ""
                        : " (created " + String.join(" ", window) + ")") + ", in a window overlapping this one: "
                                      + "both would process the streams created in the overlap. processing_status "
                                      + "shows what it matched. If it matched nothing, the streams are not what it "
                                      + "selects: a new filter that selects them is needed, not the same one again"
                                      + (otherEnd != Long.MAX_VALUE
                        ? "; for streams created since, created_after later than " + zone.dateTime(otherEnd)
                        : "") + ".");
            }
        }
    }

    /// @param text An ISO time, e.g. `2026-10-09T21:30:00Z` (a time without an offset is UTC).
    /// @return It, in milliseconds since the epoch.
    /// @throws ToolRefusal if it isn't an ISO time.
    static long isoMs(final String text) {
        return isoMs(text, "created_after");
    }

    /// @param text An ISO time, e.g. `2026-10-09T21:30:00Z` (a time without an offset, or a date, is UTC).
    /// @param name The argument it was given as, for the refusal.
    /// @return It, in milliseconds since the epoch.
    /// @throws ToolRefusal if it isn't an ISO time.
    static long isoMs(final String text, final String name) {
        final String given = text.strip();
        try {
            return OffsetDateTime.parse(given).toInstant().toEpochMilli();
        } catch (final DateTimeParseException e) {
            // Not with an offset: a local time, or a date, taken as UTC.
        }
        try {
            return LocalDateTime.parse(given).toInstant(ZoneOffset.UTC).toEpochMilli();
        } catch (final DateTimeParseException e) {
            // Not a local time either.
        }
        try {
            return LocalDate.parse(given).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli();
        } catch (final DateTimeParseException e) {
            throw new ToolRefusal(name + " '" + text + "' is not an ISO time, e.g. 2026-10-09T21:30:00Z");
        }
    }

    /// @param field A stream field, e.g. `Id`.
    /// @param value Its value.
    /// @return The condition that the field equals the value.
    static ExpressionTerm term(final String field, final Object value) {
        return ExpressionTerm.builder()
                .field(field)
                .condition(Condition.EQUALS)
                .value(String.valueOf(value))
                .build();
    }

    /// @param streamIds Streams.
    /// @return The expression selecting exactly them (Id EQUALS each, OR'd).
    static ExpressionOperator anyOf(final List<Long> streamIds) {
        final ExpressionOperator.Builder builder = ExpressionOperator.builder().op(Op.OR);
        streamIds.forEach(id -> builder.addTerm(term(ProcessorFilters.ID, id)));
        return builder.build();
    }

    /// @param items Conditions.
    /// @return All of them (AND).
    static ExpressionOperator allOf(final List<? extends ExpressionItem> items) {
        final ExpressionOperator.Builder builder = ExpressionOperator.builder().op(Op.AND);
        items.forEach(builder::addItem);
        return builder.build();
    }

    /// @param source The events pipeline whose Events are meant.
    /// @return The condition selecting only its output (Pipeline IS_DOC_REF).
    static ExpressionTerm pipelineTerm(final DocRef source) {
        return ExpressionTerm.builder()
                .field(ProcessorFilters.PIPELINE)
                .condition(Condition.IS_DOC_REF)
                .docRef(new DocRef(PipelineDoc.TYPE, source.getUuid(), source.getName()))
                .build();
    }

    /// @param expression A filter's expression, or null.
    /// @return The streams it selects by id (Id EQUALS a number), at any depth.
    static Set<Long> selectedIds(final ExpressionItem expression) {
        final Set<Long> ids = new TreeSet<>();
        if (expression instanceof final ExpressionOperator operator) {
            for (final ExpressionItem child : NullSafe.list(operator.getChildren())) {
                if (child instanceof ExpressionOperator) {
                    ids.addAll(selectedIds(child));
                } else if (child instanceof final ExpressionTerm term
                           && ProcessorFilters.ID.equals(term.getField())
                           && term.getCondition() == Condition.EQUALS
                           && term.getValue() != null
                           && DIGITS.matcher(term.getValue()).matches()) {
                    ids.add(Long.parseLong(term.getValue()));
                }
            }
        }
        return ids;
    }

    /// @param expression A filter's expression, or null.
    /// @return Its Pipeline conditions, at any depth.
    static List<ExpressionTerm> pipelineTerms(final ExpressionItem expression) {
        return PipelineFeeds.filterTerms(expression).stream()
                .filter(term -> ProcessorFilters.PIPELINE.equals(term.getField()))
                .toList();
    }

    /// @param terms Conditions.
    /// @return The UUIDs of the pipelines their Pipeline conditions name.
    static List<String> pipelineUuids(final List<ExpressionTerm> terms) {
        return terms.stream()
                .filter(term -> ProcessorFilters.PIPELINE.equals(term.getField()))
                .map(term -> NullSafe.get(term.getDocRef(), DocRef::getUuid))
                .toList();
    }

    /// @param expression A filter's expression, or null.
    /// @return True if it has a Pipeline condition, at any depth.
    static boolean namesPipeline(final ExpressionItem expression) {
        return !pipelineTerms(expression).isEmpty();
    }

    /// @param filter A processor filter.
    /// @return What it selects, or null.
    static ExpressionOperator expressionOf(final ProcessorFilter filter) {
        return NullSafe.get(filter.getQueryData(), QueryData::getExpression);
    }

    // The terms of an expression as processing_status shows them, a feed by name or by reference the same.
    private static List<String> duplicateKey(final ExpressionOperator expression) {
        final List<String> key = new ArrayList<>();
        for (final String term : PipelineFeeds.terms(expression)) {
            final Matcher matcher = FEED_TERM.matcher(term);
            key.add(matcher.matches()
                    ? "Feed " + matcher.group(2).toLowerCase(Locale.ROOT)
                    : term);
        }
        key.sort(Comparator.naturalOrder());
        return key;
    }


    // --------------------------------------------------------------------------------


    /// A feed-wide filter's window.
    ///
    /// @param minMs Its start, in milliseconds.
    /// @param maxMs Its end, in milliseconds.
    /// @param said  How the scope says it, e.g. `from 2026-10-09T21:06:40.000Z to 2026-10-10T08:00:00.000Z`.
    record FeedBounds(long minMs, long maxMs, String said) {

    }
}
